package com.protopool.booking.service;

import com.protopool.booking.dto.BookingDtos.BookingItemView;
import com.protopool.booking.dto.BookingDtos.BookingResponse;
import com.protopool.booking.dto.HandoverDtos.AssetReturnDecisionRequest;
import com.protopool.booking.dto.HandoverDtos.AssignedAssetView;
import com.protopool.booking.dto.HandoverDtos.CustodyDetailResponse;
import com.protopool.booking.dto.HandoverDtos.CustodyEventView;
import com.protopool.booking.dto.HandoverDtos.EligibleAssetOption;
import com.protopool.booking.dto.HandoverDtos.HandoverTokenResponse;
import com.protopool.booking.dto.HandoverDtos.HandoverTokenSummary;
import com.protopool.booking.dto.HandoverDtos.HandoverWorkspaceCounts;
import com.protopool.booking.dto.HandoverDtos.IssueBookingRequest;
import com.protopool.booking.dto.HandoverDtos.OverdueRentalSummary;
import com.protopool.booking.dto.HandoverDtos.OwnerHandoverWorkspaceResponse;
import com.protopool.booking.dto.HandoverDtos.ReturnBookingRequest;
import com.protopool.booking.dto.HandoverDtos.ReturnInspectionView;
import com.protopool.booking.dto.HandoverDtos.VerifiedHandoverPreviewResponse;
import com.protopool.booking.dto.HandoverDtos.VerifyHandoverTokenRequest;
import com.protopool.booking.model.Booking;
import com.protopool.booking.model.BookingAssetAssignment;
import com.protopool.booking.model.BookingHandoverToken;
import com.protopool.booking.model.BookingItem;
import com.protopool.booking.model.BookingLifecycle;
import com.protopool.booking.model.BookingReturnInspection;
import com.protopool.booking.model.BookingStatus;
import com.protopool.booking.model.CustodyEventType;
import com.protopool.booking.model.EquipmentCustodyEvent;
import com.protopool.booking.model.HandoverTokenPurpose;
import com.protopool.booking.model.HandoverTokenStatus;
import com.protopool.booking.model.ReturnCondition;
import com.protopool.booking.repository.BookingAssetAssignmentRepository;
import com.protopool.booking.repository.BookingHandoverTokenRepository;
import com.protopool.booking.repository.BookingItemRepository;
import com.protopool.booking.repository.BookingRepository;
import com.protopool.booking.repository.BookingReturnInspectionRepository;
import com.protopool.booking.repository.EquipmentCustodyEventRepository;
import com.protopool.common.exception.BadRequestException;
import com.protopool.common.exception.DuplicateResourceException;
import com.protopool.common.exception.ForbiddenOperationException;
import com.protopool.common.exception.ResourceNotFoundException;
import com.protopool.equipment.EquipmentListing;
import com.protopool.equipment.EquipmentListing.Condition;
import com.protopool.inventory.dto.InventoryDtos.AssetView;
import com.protopool.inventory.model.EquipmentAsset;
import com.protopool.inventory.model.EquipmentInventory;
import com.protopool.inventory.model.InventoryStatus;
import com.protopool.inventory.model.MaintenanceRecord;
import com.protopool.inventory.model.TrackingMode;
import com.protopool.inventory.repository.EquipmentInventoryRepository;
import com.protopool.inventory.service.InventoryService;
import com.protopool.inventory.service.MaintenanceService;
import com.protopool.user.model.AccountStatus;
import com.protopool.user.model.Role;
import com.protopool.user.model.User;
import com.protopool.user.service.UserService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Concurrency-safe QR token handover, atomic equipment issue, mandatory return inspection,
 * serialized asset tracking, overdue detection, and custody audit service.
 */
@Service
public class BookingHandoverService {

    private static final Logger log = LoggerFactory.getLogger(BookingHandoverService.class);

    private final BookingRepository bookingRepository;
    private final BookingItemRepository bookingItemRepository;
    private final BookingHandoverTokenRepository tokenRepository;
    private final BookingAssetAssignmentRepository assignmentRepository;
    private final BookingReturnInspectionRepository returnInspectionRepository;
    private final EquipmentCustodyEventRepository custodyEventRepository;
    private final EquipmentInventoryRepository inventoryRepository;
    private final InventoryService inventoryService;
    private final MaintenanceService maintenanceService;
    private final BookingAvailabilityService availabilityService;
    private final QrCodeService qrCodeService;
    private final UserService userService;
    private final EntityManager entityManager;
    private final ApplicationEventPublisher eventPublisher;
    private final Clock clock;
    private final Duration pickupQrExpiryDuration;
    private final Duration returnQrExpiryDuration;

    @Autowired
    public BookingHandoverService(
            BookingRepository bookingRepository,
            BookingItemRepository bookingItemRepository,
            BookingHandoverTokenRepository tokenRepository,
            BookingAssetAssignmentRepository assignmentRepository,
            BookingReturnInspectionRepository returnInspectionRepository,
            EquipmentCustodyEventRepository custodyEventRepository,
            EquipmentInventoryRepository inventoryRepository,
            InventoryService inventoryService,
            MaintenanceService maintenanceService,
            BookingAvailabilityService availabilityService,
            QrCodeService qrCodeService,
            UserService userService,
            EntityManager entityManager,
            ApplicationEventPublisher eventPublisher,
            Clock clock,
            @Value("${protopool.booking.pickup-qr-expiry-minutes:15}") long pickupQrExpiryMinutes,
            @Value("${protopool.booking.return-qr-expiry-minutes:15}") long returnQrExpiryMinutes
    ) {
        if (pickupQrExpiryMinutes < 1 || returnQrExpiryMinutes < 1) {
            throw new IllegalArgumentException("QR expiry minutes must be >= 1");
        }
        this.bookingRepository = bookingRepository;
        this.bookingItemRepository = bookingItemRepository;
        this.tokenRepository = tokenRepository;
        this.assignmentRepository = assignmentRepository;
        this.returnInspectionRepository = returnInspectionRepository;
        this.custodyEventRepository = custodyEventRepository;
        this.inventoryRepository = inventoryRepository;
        this.inventoryService = inventoryService;
        this.maintenanceService = maintenanceService;
        this.availabilityService = availabilityService;
        this.qrCodeService = qrCodeService;
        this.userService = userService;
        this.entityManager = entityManager;
        this.eventPublisher = eventPublisher;
        this.clock = clock;
        this.pickupQrExpiryDuration = Duration.ofMinutes(pickupQrExpiryMinutes);
        this.returnQrExpiryDuration = Duration.ofMinutes(returnQrExpiryMinutes);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public HandoverTokenResponse generatePickupToken(Long bookingId, String studentEmail) {
        return generateTokenInternal(bookingId, studentEmail, HandoverTokenPurpose.PICKUP);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public HandoverTokenResponse generateReturnToken(Long bookingId, String studentEmail) {
        return generateTokenInternal(bookingId, studentEmail, HandoverTokenPurpose.RETURN);
    }

    private HandoverTokenResponse generateTokenInternal(
            Long bookingId,
            String studentEmail,
            HandoverTokenPurpose purpose
    ) {
        if (bookingId == null || bookingId < 1) {
            throw new BadRequestException("Booking id must be positive.");
        }
        User student = requireActiveStudent(studentEmail);
        Long equipmentId = bookingRepository.findEquipmentIdByIdAndStudentId(bookingId, student.getId())
                .orElseThrow(BookingHandoverService::bookingNotFound);

        // Canonical lock order: EquipmentListing -> Booking -> BookingHandoverToken
        EquipmentListing listing = lockListing(equipmentId);
        Booking booking = bookingRepository.findLockedById(bookingId)
                .orElseThrow(BookingHandoverService::bookingNotFound);

        if (!booking.getStudent().getId().equals(student.getId())) {
            throw bookingNotFound();
        }

        LocalDate today = availabilityService.currentBusinessDate();
        if (purpose == HandoverTokenPurpose.PICKUP) {
            if (booking.getStatus() != BookingStatus.CONFIRMED) {
                throw new BadRequestException(
                        "Pickup QR tokens are only available for CONFIRMED bookings (current: " + booking.getStatus() + ")."
                );
            }
            if (!today.isBefore(booking.getEndDate())) {
                throw new BadRequestException("Confirmed booking rental window has ended; pickup token cannot be generated.");
            }
        } else {
            if (booking.getStatus() != BookingStatus.ISSUED) {
                throw new BadRequestException(
                        "Return QR tokens are only available for ISSUED rentals (current: " + booking.getStatus() + ")."
                );
            }
        }

        Instant now = clock.instant();
        // Revoke any previous ACTIVE tokens for this (booking, purpose) atomically
        List<BookingHandoverToken> existing = tokenRepository.findLockedByBookingAndPurposeAndStatus(
                booking.getId(), purpose, HandoverTokenStatus.ACTIVE);
        for (BookingHandoverToken old : existing) {
            old.setStatus(HandoverTokenStatus.REVOKED);
            old.setRevokedAt(now);
            tokenRepository.saveAndFlush(old);
        }

        String rawToken = qrCodeService.generateSecureToken();
        String tokenHash = qrCodeService.sha256Hex(rawToken);
        String hint = qrCodeService.buildHint(rawToken);
        Duration ttl = purpose == HandoverTokenPurpose.PICKUP ? pickupQrExpiryDuration : returnQrExpiryDuration;
        Instant expiresAt = now.plus(ttl);

        BookingHandoverToken created = new BookingHandoverToken();
        created.setBooking(booking);
        created.setGeneratedFor(student);
        created.setPurpose(purpose);
        created.setTokenHash(tokenHash);
        created.setTokenHint(hint);
        created.setStatus(HandoverTokenStatus.ACTIVE);
        created.setIssuedAt(now);
        created.setExpiresAt(expiresAt);
        BookingHandoverToken saved = tokenRepository.saveAndFlush(created);

        recordCustodyEvent(
                booking,
                listing,
                student,
                purpose == HandoverTokenPurpose.PICKUP
                        ? CustodyEventType.PICKUP_TOKEN_GENERATED
                        : CustodyEventType.RETURN_TOKEN_GENERATED,
                booking.getStatus(),
                booking.getStatus(),
                booking.getRequestedQuantity(),
                "Generated single-use " + purpose + " QR token (" + hint + ") expiring at " + expiresAt
        );

        log.info("HANDOVER_AUDIT action=TOKEN_GENERATE purpose={} bookingId={} hint={}",
                purpose, booking.getId(), hint);

        String dataUrl = qrCodeService.renderQrPngDataUrl(rawToken);
        long remainingSeconds = Math.max(0L, Duration.between(now, expiresAt).getSeconds());
        return new HandoverTokenResponse(
                booking.getId(),
                booking.getBookingReference(),
                purpose,
                rawToken,
                hint,
                saved.getIssuedAt(),
                saved.getExpiresAt(),
                remainingSeconds,
                dataUrl
        );
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public VerifiedHandoverPreviewResponse verifyTokenForOwner(
            String ownerEmail,
            VerifyHandoverTokenRequest request
    ) {
        User owner = requireVerifiedOwnerOrClubAdmin(ownerEmail);
        String normalizedToken = request.token().strip();
        String hash = qrCodeService.sha256Hex(normalizedToken);

        BookingHandoverToken preloaded = tokenRepository.findByTokenHash(hash)
                .orElseThrow(() -> new ResourceNotFoundException("QR verification token was not recognized."));
        Booking booking = preloaded.getBooking();
        if (!booking.getOwner().getId().equals(owner.getId())) {
            throw new ResourceNotFoundException("QR verification token was not recognized.");
        }

        Instant now = clock.instant();
        validateTokenState(preloaded, request.expectedPurpose(), now);

        LocalDate today = availabilityService.currentBusinessDate();
        validateBookingHandoverEligibility(booking, preloaded.getPurpose(), today);

        EquipmentListing listing = booking.getEquipment();
        EquipmentInventory inv = inventoryRepository.findById(listing.getId()).orElse(null);
        TrackingMode mode = inv != null ? inv.getTrackingMode() : TrackingMode.BULK;

        List<EligibleAssetOption> eligibleAssets = preloaded.getPurpose() == HandoverTokenPurpose.PICKUP
                ? inventoryService.getEligibleAvailableAssets(listing.getId(), owner.getId()).stream()
                        .map(this::toEligibleOption)
                        .toList()
                : List.of();

        List<AssignedAssetView> assignedAssets = preloaded.getPurpose() == HandoverTokenPurpose.RETURN
                ? assignmentRepository.findByBookingIdOrderByIdAsc(booking.getId()).stream()
                        .map(AssignedAssetView::from)
                        .toList()
                : List.of();

        recordCustodyEvent(
                booking,
                listing,
                owner,
                CustodyEventType.TOKEN_VERIFIED,
                booking.getStatus(),
                booking.getStatus(),
                booking.getRequestedQuantity(),
                "Owner verified " + preloaded.getPurpose() + " token (" + preloaded.getTokenHint() + ") prior to confirmation"
        );

        BookingResponse bookingView = toBookingResponse(booking);
        boolean overdue = isBookingOverdue(booking, today);
        long daysOverdue = overdue ? ChronoUnit.DAYS.between(booking.getEndDate(), today) : 0L;

        return new VerifiedHandoverPreviewResponse(
                preloaded.getPurpose(),
                preloaded.getTokenHint(),
                preloaded.getExpiresAt(),
                bookingView,
                mode,
                overdue,
                daysOverdue,
                eligibleAssets,
                assignedAssets
        );
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public CustodyDetailResponse issueEquipment(
            Long bookingId,
            String ownerEmail,
            IssueBookingRequest request
    ) {
        if (bookingId == null || bookingId < 1) {
            throw new BadRequestException("Booking id must be positive.");
        }
        User owner = requireVerifiedOwnerOrClubAdmin(ownerEmail);
        Long equipmentId = bookingRepository.findEquipmentIdByIdAndOwnerId(bookingId, owner.getId())
                .orElseThrow(BookingHandoverService::bookingNotFound);

        // Canonical lock order:
        // EquipmentListing -> EquipmentInventory -> EquipmentAsset (sorted) -> Booking -> BookingHandoverToken
        EquipmentListing listing = lockListing(equipmentId);
        Booking precheck = bookingRepository.findById(bookingId)
                .orElseThrow(BookingHandoverService::bookingNotFound);
        if (!precheck.getOwner().getId().equals(owner.getId())) {
            throw bookingNotFound();
        }
        if (precheck.getStatus() == BookingStatus.ISSUED) {
            throw new DuplicateResourceException("Equipment has already been issued for this booking.");
        }
        checkBookingVersion(precheck, request.version(), "issuing equipment");
        if (!BookingLifecycle.isTransitionAllowed(precheck.getStatus(), BookingStatus.ISSUED)) {
            throw new BadRequestException(
                    "Only CONFIRMED bookings can be issued (current status: " + precheck.getStatus() + ")."
            );
        }
        if (listing.getStatus() != EquipmentListing.Status.ACTIVE) {
            throw new BadRequestException("Cannot issue equipment because listing is INACTIVE.");
        }
        LocalDate todayPre = availabilityService.currentBusinessDate();
        validatePickupWindow(precheck, todayPre);

        Instant nowPre = clock.instant();
        String preHash = qrCodeService.sha256Hex(request.token().strip());
        BookingHandoverToken preToken = tokenRepository.findByTokenHash(preHash)
                .orElseThrow(() -> new BadRequestException("Invalid pickup verification token."));
        if (!preToken.getBooking().getId().equals(precheck.getId())) {
            throw new BadRequestException("Pickup token does not belong to this booking.");
        }
        validateTokenState(preToken, HandoverTokenPurpose.PICKUP, nowPre);

        int issueQty = precheck.getRequestedQuantity();

        List<EquipmentAsset> assignedPhysicalAssets = inventoryService.issueStockUnderLock(
                listing,
                issueQty,
                request.assetIds(),
                owner,
                precheck.getBookingReference()
        );

        Booking booking = bookingRepository.findLockedById(bookingId)
                .orElseThrow(BookingHandoverService::bookingNotFound);
        if (!booking.getOwner().getId().equals(owner.getId())) {
            throw bookingNotFound();
        }
        if (booking.getStatus() == BookingStatus.ISSUED) {
            throw new DuplicateResourceException("Equipment has already been issued for this booking.");
        }
        checkBookingVersion(booking, request.version(), "issuing equipment");
        if (!BookingLifecycle.isTransitionAllowed(booking.getStatus(), BookingStatus.ISSUED)) {
            throw new BadRequestException(
                    "Only CONFIRMED bookings can be issued (current status: " + booking.getStatus() + ")."
            );
        }
        if (listing.getStatus() != EquipmentListing.Status.ACTIVE) {
            throw new BadRequestException("Cannot issue equipment because listing is INACTIVE.");
        }

        LocalDate today = availabilityService.currentBusinessDate();
        validatePickupWindow(booking, today);

        Instant now = clock.instant();
        String tokenHash = qrCodeService.sha256Hex(request.token().strip());
        BookingHandoverToken token = tokenRepository.findLockedByTokenHash(tokenHash)
                .orElseThrow(() -> new BadRequestException("Invalid pickup verification token."));
        if (!token.getBooking().getId().equals(booking.getId())) {
            throw new BadRequestException("Pickup token does not belong to this booking.");
        }
        validateTokenState(token, HandoverTokenPurpose.PICKUP, now);

        token.setStatus(HandoverTokenStatus.CONSUMED);
        token.setConsumedAt(now);
        token.setConsumedBy(owner);
        tokenRepository.saveAndFlush(token);

        booking.setStatus(BookingStatus.ISSUED);
        booking.setIssuedAt(now);
        Booking savedBooking = bookingRepository.saveAndFlush(booking);

        for (EquipmentAsset asset : assignedPhysicalAssets) {
            BookingAssetAssignment assign = new BookingAssetAssignment();
            assign.setBooking(savedBooking);
            assign.setEquipment(listing);
            assign.setAsset(asset);
            assign.setAssignedBy(owner);
            assign.setAssignedAt(now);
            assignmentRepository.saveAndFlush(assign);
        }

        if (assignedPhysicalAssets.size() == 1) {
            List<BookingItem> items = bookingItemRepository.findByBookingIdOrderByIdAsc(savedBooking.getId());
            if (!items.isEmpty()) {
                items.get(0).setAsset(assignedPhysicalAssets.get(0));
                bookingItemRepository.saveAndFlush(items.get(0));
            }
        }

        String noteSuffix = trimToNull(request.notes());
        String details = "Issued " + savedBooking.getRequestedQuantity() + " unit(s) via QR token "
                + token.getTokenHint()
                + (assignedPhysicalAssets.isEmpty() ? "" : " · Assets: " + assignedPhysicalAssets.stream()
                        .map(EquipmentAsset::getAssetCode).collect(Collectors.joining(", ")))
                + (noteSuffix != null ? " · Notes: " + noteSuffix : "");

        recordCustodyEvent(
                savedBooking,
                listing,
                owner,
                CustodyEventType.EQUIPMENT_ISSUED,
                BookingStatus.CONFIRMED,
                BookingStatus.ISSUED,
                savedBooking.getRequestedQuantity(),
                details
        );

        log.info("HANDOVER_AUDIT action=ISSUE bookingId={} ref={} actorUserId={} qty={}",
                savedBooking.getId(), savedBooking.getBookingReference(), owner.getId(), savedBooking.getRequestedQuantity());

        return getCustodyDetails(savedBooking.getId(), owner.getEmail());
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public CustodyDetailResponse returnEquipment(
            Long bookingId,
            String ownerEmail,
            ReturnBookingRequest request
    ) {
        if (bookingId == null || bookingId < 1) {
            throw new BadRequestException("Booking id must be positive.");
        }
        User owner = requireVerifiedOwnerOrClubAdmin(ownerEmail);
        Long equipmentId = bookingRepository.findEquipmentIdByIdAndOwnerId(bookingId, owner.getId())
                .orElseThrow(BookingHandoverService::bookingNotFound);

        String inspectionNotes = trimToNull(request.inspectionNotes());
        if (inspectionNotes == null || inspectionNotes.length() < 3) {
            throw new BadRequestException("Mandatory return inspection notes must be at least 3 characters.");
        }

        // Canonical lock order:
        // EquipmentListing -> EquipmentInventory -> EquipmentAsset (sorted) -> MaintenanceRecord -> Booking -> Token
        EquipmentListing listing = lockListing(equipmentId);
        Booking precheck = bookingRepository.findById(bookingId)
                .orElseThrow(BookingHandoverService::bookingNotFound);
        if (!precheck.getOwner().getId().equals(owner.getId())) {
            throw bookingNotFound();
        }
        if (precheck.getStatus() == BookingStatus.RETURNED || returnInspectionRepository.existsByBookingId(bookingId)) {
            throw new DuplicateResourceException("This booking has already been returned and inspected.");
        }
        checkBookingVersion(precheck, request.version(), "returning equipment");
        if (!BookingLifecycle.isTransitionAllowed(precheck.getStatus(), BookingStatus.RETURNED)) {
            throw new BadRequestException(
                    "Only ISSUED bookings can be returned (current status: " + precheck.getStatus() + ")."
            );
        }
        Instant nowPre = clock.instant();
        String preHash = qrCodeService.sha256Hex(request.token().strip());
        BookingHandoverToken preToken = tokenRepository.findByTokenHash(preHash)
                .orElseThrow(() -> new BadRequestException("Invalid return verification token."));
        if (!preToken.getBooking().getId().equals(precheck.getId())) {
            throw new BadRequestException("Return token does not belong to this booking.");
        }
        validateTokenState(preToken, HandoverTokenPurpose.RETURN, nowPre);

        int totalQty = precheck.getRequestedQuantity();

        ReturnBreakdown breakdown = resolveReturnBreakdown(request, totalQty);
        List<BookingAssetAssignment> activeAssignments = assignmentRepository.findLockedActiveByBookingId(bookingId);
        List<Long> assignedAssetIds = activeAssignments.stream()
                .map(a -> a.getAsset().getId())
                .toList();

        boolean autoCreateMaint = request.createMaintenanceTicket() == null || request.createMaintenanceTicket();
        InventoryStatus faultTarget = breakdown.faultQty() == 0
                ? InventoryStatus.AVAILABLE
                : (autoCreateMaint ? InventoryStatus.MAINTENANCE : InventoryStatus.DAMAGED);

        Map<Long, Condition> assetConditions = new HashMap<>();
        Set<Long> damagedAssetIds = new HashSet<>();
        if (request.assetOutcomes() != null) {
            for (AssetReturnDecisionRequest outcome : request.assetOutcomes()) {
                if (outcome.damaged()) {
                    damagedAssetIds.add(outcome.assetId());
                }
                if (outcome.condition() != null) {
                    assetConditions.put(outcome.assetId(), outcome.condition());
                }
            }
        }
        if (request.condition() == ReturnCondition.FAIR && damagedAssetIds.isEmpty()) {
            for (Long assetId : assignedAssetIds) {
                assetConditions.putIfAbsent(assetId, Condition.FAIR);
            }
        }

        List<EquipmentAsset> faultAssets = inventoryService.returnStockUnderLock(
                listing,
                assignedAssetIds,
                totalQty,
                breakdown.goodQty(),
                breakdown.faultQty(),
                faultTarget,
                damagedAssetIds,
                assetConditions,
                owner,
                precheck.getBookingReference(),
                inspectionNotes
        );

        MaintenanceRecord createdMaint = null;
        if (breakdown.faultQty() > 0 && faultTarget == InventoryStatus.MAINTENANCE) {
            createdMaint = maintenanceService.openDamagedReturnMaintenance(
                    listing,
                    faultAssets,
                    breakdown.faultQty(),
                    owner,
                    precheck.getBookingReference(),
                    breakdown.damageDetails()
            );
        }

        Booking booking = bookingRepository.findLockedById(bookingId)
                .orElseThrow(BookingHandoverService::bookingNotFound);
        if (!booking.getOwner().getId().equals(owner.getId())) {
            throw bookingNotFound();
        }
        if (booking.getStatus() == BookingStatus.RETURNED || returnInspectionRepository.existsByBookingId(booking.getId())) {
            throw new DuplicateResourceException("This booking has already been returned and inspected.");
        }
        checkBookingVersion(booking, request.version(), "returning equipment");
        if (!BookingLifecycle.isTransitionAllowed(booking.getStatus(), BookingStatus.RETURNED)) {
            throw new BadRequestException(
                    "Only ISSUED bookings can be returned (current status: " + booking.getStatus() + ")."
            );
        }

        Instant now = clock.instant();
        String tokenHash = qrCodeService.sha256Hex(request.token().strip());
        BookingHandoverToken token = tokenRepository.findLockedByTokenHash(tokenHash)
                .orElseThrow(() -> new BadRequestException("Invalid return verification token."));
        if (!token.getBooking().getId().equals(booking.getId())) {
            throw new BadRequestException("Return token does not belong to this booking.");
        }
        validateTokenState(token, HandoverTokenPurpose.RETURN, now);

        token.setStatus(HandoverTokenStatus.CONSUMED);
        token.setConsumedAt(now);
        token.setConsumedBy(owner);
        tokenRepository.saveAndFlush(token);

        booking.setStatus(BookingStatus.RETURNED);
        booking.setReturnedAt(now);
        Booking savedBooking = bookingRepository.saveAndFlush(booking);

        Set<Long> faultSet = faultAssets.stream().map(EquipmentAsset::getId).collect(Collectors.toSet());
        Map<Long, String> assetNoteMap = new HashMap<>();
        if (request.assetOutcomes() != null) {
            for (AssetReturnDecisionRequest o : request.assetOutcomes()) {
                if (trimToNull(o.notes()) != null) {
                    assetNoteMap.put(o.assetId(), trimToNull(o.notes()));
                }
            }
        }
        for (BookingAssetAssignment assign : activeAssignments) {
            boolean isFaultAsset = faultSet.contains(assign.getAsset().getId())
                    || (faultSet.isEmpty() && damagedAssetIds.contains(assign.getAsset().getId()));
            assign.setReturnedAt(now);
            assign.setReturnStatus(isFaultAsset ? faultTarget : InventoryStatus.AVAILABLE);
            assign.setReturnCondition(isFaultAsset ? "DAMAGED"
                    : (request.condition() == ReturnCondition.FAIR ? "FAIR" : "GOOD"));
            assign.setInspectionNotes(assetNoteMap.getOrDefault(assign.getAsset().getId(), inspectionNotes));
            assignmentRepository.saveAndFlush(assign);
        }

        BookingReturnInspection inspection = new BookingReturnInspection();
        inspection.setBooking(savedBooking);
        inspection.setEquipment(listing);
        inspection.setInspectedBy(owner);
        inspection.setReturnedQuantity(totalQty);
        inspection.setGoodQuantity(breakdown.goodQty());
        inspection.setDamagedQuantity(faultTarget == InventoryStatus.DAMAGED ? breakdown.faultQty() : 0);
        inspection.setMaintenanceQuantity(faultTarget == InventoryStatus.MAINTENANCE ? breakdown.faultQty() : 0);
        inspection.setOverallCondition(request.condition());
        inspection.setTargetInventoryStatus(breakdown.faultQty() == totalQty ? faultTarget : InventoryStatus.AVAILABLE);
        inspection.setInspectionNotes(inspectionNotes);
        inspection.setDamageDetails(breakdown.damageDetails());
        inspection.setMaintenanceRecord(createdMaint);
        inspection.setInspectedAt(now);
        returnInspectionRepository.saveAndFlush(inspection);

        recordCustodyEvent(
                savedBooking,
                listing,
                owner,
                CustodyEventType.EQUIPMENT_RETURNED,
                BookingStatus.ISSUED,
                BookingStatus.RETURNED,
                totalQty,
                "Returned " + totalQty + " unit(s) via QR token " + token.getTokenHint()
                        + " · Condition: " + request.condition()
                        + " · Good: " + breakdown.goodQty()
                        + ", Fault/Maintenance: " + breakdown.faultQty()
        );
        if (breakdown.faultQty() > 0) {
            recordCustodyEvent(
                    savedBooking,
                    listing,
                    owner,
                    CustodyEventType.RETURN_INSPECTION_DAMAGED,
                    BookingStatus.ISSUED,
                    BookingStatus.RETURNED,
                    breakdown.faultQty(),
                    "Damaged units routed to " + faultTarget + ": " + breakdown.damageDetails()
            );
            if (createdMaint != null) {
                recordCustodyEvent(
                        savedBooking,
                        listing,
                        owner,
                        CustodyEventType.MAINTENANCE_AUTO_CREATED,
                        BookingStatus.RETURNED,
                        BookingStatus.RETURNED,
                        breakdown.faultQty(),
                        "Created maintenance ticket #" + createdMaint.getId()
                );
            }
        }

        // Safely triggers FIFO waitlist reevaluation AFTER commit only for actually available future capacity
        eventPublisher.publishEvent(new EquipmentAvailabilityChangedEvent(listing.getId()));

        log.info("HANDOVER_AUDIT action=RETURN bookingId={} ref={} good={} fault={} maintId={}",
                savedBooking.getId(), savedBooking.getBookingReference(),
                breakdown.goodQty(), breakdown.faultQty(),
                createdMaint != null ? createdMaint.getId() : null);

        return getCustodyDetails(savedBooking.getId(), owner.getEmail());
    }

    @Transactional(readOnly = true)
    public CustodyDetailResponse getCustodyDetails(Long bookingId, String viewerEmail) {
        if (bookingId == null || bookingId < 1) {
            throw new BadRequestException("Booking id must be positive.");
        }
        User viewer = userService.getUserByEmail(viewerEmail);
        Booking booking = bookingRepository.findDetailedById(bookingId)
                .orElseThrow(BookingHandoverService::bookingNotFound);

        boolean isStudent = booking.getStudent().getId().equals(viewer.getId());
        boolean isOwner = booking.getOwner().getId().equals(viewer.getId());
        if (!isStudent && !isOwner) {
            throw bookingNotFound();
        }
        if (viewer.getAccountStatus() != AccountStatus.ACTIVE) {
            throw new ForbiddenOperationException("Your account is suspended.");
        }
        if (isOwner && !viewer.isPrivilegedAccessUnlocked()) {
            throw new ForbiddenOperationException("Verified custodian access required.");
        }

        LocalDate today = availabilityService.currentBusinessDate();
        boolean overdue = isBookingOverdue(booking, today);
        long daysOverdue = overdue ? ChronoUnit.DAYS.between(booking.getEndDate(), today) : 0L;

        EquipmentInventory inv = inventoryRepository.findById(booking.getEquipment().getId()).orElse(null);
        TrackingMode mode = inv != null ? inv.getTrackingMode() : TrackingMode.BULK;

        HandoverTokenSummary latestPickup = tokenRepository
                .findFirstByBookingIdAndPurposeAndStatusOrderByIdDesc(
                        booking.getId(), HandoverTokenPurpose.PICKUP, HandoverTokenStatus.ACTIVE)
                .map(HandoverTokenSummary::from)
                .orElse(null);

        HandoverTokenSummary latestReturn = tokenRepository
                .findFirstByBookingIdAndPurposeAndStatusOrderByIdDesc(
                        booking.getId(), HandoverTokenPurpose.RETURN, HandoverTokenStatus.ACTIVE)
                .map(HandoverTokenSummary::from)
                .orElse(null);

        List<AssignedAssetView> assignedAssets = assignmentRepository.findByBookingIdOrderByIdAsc(booking.getId())
                .stream()
                .map(AssignedAssetView::from)
                .toList();

        ReturnInspectionView inspection = returnInspectionRepository.findByBookingId(booking.getId())
                .map(ReturnInspectionView::from)
                .orElse(null);

        List<CustodyEventView> events = custodyEventRepository.findByBookingIdOrderByCreatedAtAscIdAsc(booking.getId())
                .stream()
                .map(CustodyEventView::from)
                .toList();

        return new CustodyDetailResponse(
                toBookingResponse(booking),
                overdue,
                daysOverdue,
                mode,
                latestPickup,
                latestReturn,
                assignedAssets,
                inspection,
                events
        );
    }

    @Transactional(readOnly = true)
    public List<OverdueRentalSummary> listOwnerOverdueRentals(String ownerEmail) {
        User owner = requireVerifiedOwnerOrClubAdmin(ownerEmail);
        LocalDate today = availabilityService.currentBusinessDate();
        return mapOverdueSummaries(bookingRepository.findOverdueIssuedByOwnerId(owner.getId(), today), today);
    }

    @Transactional(readOnly = true)
    public OwnerHandoverWorkspaceResponse getOwnerHandoverWorkspace(String ownerEmail) {
        User owner = requireVerifiedOwnerOrClubAdmin(ownerEmail);
        LocalDate today = availabilityService.currentBusinessDate();

        List<Booking> allActiveOrReturned = bookingRepository.findByOwnerIdAndStatusInOrderByStartDateAsc(
                owner.getId(),
                List.of(BookingStatus.CONFIRMED, BookingStatus.ISSUED, BookingStatus.RETURNED)
        );

        List<BookingResponse> upcomingPickups = allActiveOrReturned.stream()
                .filter(b -> b.getStatus() == BookingStatus.CONFIRMED && b.getEndDate().isAfter(today))
                .map(this::toBookingResponse)
                .toList();

        List<BookingResponse> activeIssued = allActiveOrReturned.stream()
                .filter(b -> b.getStatus() == BookingStatus.ISSUED)
                .map(this::toBookingResponse)
                .toList();

        List<Booking> overdueBookings = allActiveOrReturned.stream()
                .filter(b -> isBookingOverdue(b, today))
                .toList();
        List<OverdueRentalSummary> overdueRentals = mapOverdueSummaries(overdueBookings, today);

        List<BookingResponse> recentReturned = allActiveOrReturned.stream()
                .filter(b -> b.getStatus() == BookingStatus.RETURNED)
                .sorted((a, b) -> {
                    Instant ra = a.getReturnedAt() != null ? a.getReturnedAt() : a.getUpdatedAt();
                    Instant rb = b.getReturnedAt() != null ? b.getReturnedAt() : b.getUpdatedAt();
                    return rb.compareTo(ra);
                })
                .limit(20)
                .map(this::toBookingResponse)
                .toList();

        List<CustodyEventView> recentEvents = custodyEventRepository
                .findRecentByOwnerId(owner.getId(), PageRequest.of(0, 25))
                .stream()
                .map(CustodyEventView::from)
                .toList();

        HandoverWorkspaceCounts counts = new HandoverWorkspaceCounts(
                upcomingPickups.size(),
                activeIssued.size(),
                overdueRentals.size(),
                recentReturned.size()
        );

        return new OwnerHandoverWorkspaceResponse(
                counts,
                upcomingPickups,
                activeIssued,
                overdueRentals,
                recentReturned,
                recentEvents
        );
    }

    @Transactional(readOnly = true)
    public List<AssetView> listEligibleAssetsForBooking(Long bookingId, String ownerEmail) {
        User owner = requireVerifiedOwnerOrClubAdmin(ownerEmail);
        Booking booking = bookingRepository.findDetailedById(bookingId)
                .orElseThrow(BookingHandoverService::bookingNotFound);
        if (!booking.getOwner().getId().equals(owner.getId())) {
            throw bookingNotFound();
        }
        return inventoryService.getEligibleAvailableAssets(booking.getEquipment().getId(), owner.getId());
    }

    @Transactional(readOnly = true)
    public long countStudentOverdueRentals(String studentEmail) {
        User student = requireActiveStudent(studentEmail);
        LocalDate today = availabilityService.currentBusinessDate();
        return bookingRepository.countOverdueIssuedByStudentId(student.getId(), today);
    }

    private List<OverdueRentalSummary> mapOverdueSummaries(List<Booking> bookings, LocalDate today) {
        return bookings.stream().map(b -> {
            long days = ChronoUnit.DAYS.between(b.getEndDate(), today);
            List<String> codes = assignmentRepository.findByBookingIdOrderByIdAsc(b.getId()).stream()
                    .map(a -> a.getAsset().getAssetCode())
                    .toList();
            return new OverdueRentalSummary(
                    b.getId(),
                    b.getBookingReference(),
                    b.getEquipment().getId(),
                    b.getEquipment().getName(),
                    b.getStudent().getId(),
                    b.getStudent().getFullName(),
                    b.getStudent().getInstitutionName(),
                    b.getRequestedQuantity(),
                    b.getStartDate(),
                    b.getEndDate(),
                    days,
                    b.getIssuedAt(),
                    codes
            );
        }).toList();
    }

    private ReturnBreakdown resolveReturnBreakdown(ReturnBookingRequest request, int totalQty) {
        ReturnCondition cond = request.condition();
        String dmgDetails = trimToNull(request.damageDetails());
        int damagedQty;

        if (cond == ReturnCondition.GOOD || cond == ReturnCondition.FAIR) {
            damagedQty = request.damagedQuantity() != null ? request.damagedQuantity() : 0;
            if (damagedQty > 0) {
                throw new BadRequestException("Good/Fair condition cannot report non-zero damagedQuantity; choose DAMAGED or PARTIAL_DAMAGE.");
            }
        } else if (cond == ReturnCondition.DAMAGED) {
            damagedQty = request.damagedQuantity() != null ? request.damagedQuantity() : totalQty;
            if (damagedQty < 1 || damagedQty > totalQty) {
                throw new BadRequestException("damagedQuantity must be between 1 and " + totalQty + ".");
            }
            if (dmgDetails == null || dmgDetails.length() < 3) {
                throw new BadRequestException("Damage details are required (minimum 3 characters) when reporting damaged returns.");
            }
        } else { // PARTIAL_DAMAGE
            if (request.damagedQuantity() == null || request.damagedQuantity() < 1 || request.damagedQuantity() >= totalQty) {
                throw new BadRequestException(
                        "PARTIAL_DAMAGE requires damagedQuantity between 1 and " + Math.max(1, totalQty - 1) + "."
                );
            }
            damagedQty = request.damagedQuantity();
            if (dmgDetails == null || dmgDetails.length() < 3) {
                throw new BadRequestException("Damage details are required (minimum 3 characters) for partial damage.");
            }
        }

        int goodQty = totalQty - damagedQty;
        return new ReturnBreakdown(goodQty, damagedQty, dmgDetails);
    }

    private void validateTokenState(
            BookingHandoverToken token,
            HandoverTokenPurpose expectedPurpose,
            Instant now
    ) {
        if (expectedPurpose != null && token.getPurpose() != expectedPurpose) {
            throw new BadRequestException(
                    "QR token purpose mismatch: token is for " + token.getPurpose() + ", expected " + expectedPurpose + "."
            );
        }
        if (token.getStatus() == HandoverTokenStatus.CONSUMED) {
            throw new DuplicateResourceException("This QR verification token has already been redeemed.");
        }
        if (token.getStatus() == HandoverTokenStatus.REVOKED) {
            throw new BadRequestException("This QR verification token has been revoked. Generate a fresh token.");
        }
        if (token.getStatus() == HandoverTokenStatus.EXPIRED || !token.getExpiresAt().isAfter(now)) {
            throw new BadRequestException("This QR verification token has expired. Ask the student to regenerate it.");
        }
    }

    private void validateBookingHandoverEligibility(Booking booking, HandoverTokenPurpose purpose, LocalDate today) {
        if (purpose == HandoverTokenPurpose.PICKUP) {
            if (booking.getStatus() != BookingStatus.CONFIRMED) {
                throw new BadRequestException(
                        "Booking must be CONFIRMED before pickup issue (current: " + booking.getStatus() + ")."
                );
            }
            validatePickupWindow(booking, today);
        } else {
            if (booking.getStatus() != BookingStatus.ISSUED) {
                throw new BadRequestException(
                        "Booking must be ISSUED before return inspection (current: " + booking.getStatus() + ")."
                );
            }
        }
    }

    private void validatePickupWindow(Booking booking, LocalDate today) {
        if (today.isBefore(booking.getStartDate())) {
            throw new BadRequestException(
                    "Pickup window has not opened yet (rental starts on " + booking.getStartDate() + ")."
            );
        }
        if (!today.isBefore(booking.getEndDate())) {
            throw new BadRequestException(
                    "Pickup window expired on " + booking.getEndDate() + "; equipment can no longer be issued."
            );
        }
    }

    private BookingResponse toBookingResponse(Booking booking) {
        List<BookingItem> items = bookingItemRepository.findByBookingIdOrderByIdAsc(booking.getId());
        return BookingResponse.from(booking, items);
    }

    private EligibleAssetOption toEligibleOption(AssetView av) {
        return new EligibleAssetOption(
                av.id(),
                av.assetCode(),
                av.serialNumber(),
                av.condition(),
                av.notes(),
                av.status()
        );
    }

    private void recordCustodyEvent(
            Booking booking,
            EquipmentListing listing,
            User actor,
            CustodyEventType type,
            BookingStatus prevStatus,
            BookingStatus nextStatus,
            int quantity,
            String details
    ) {
        EquipmentCustodyEvent event = new EquipmentCustodyEvent();
        event.setBooking(booking);
        event.setEquipment(listing);
        event.setActor(actor);
        event.setEventType(type);
        event.setPreviousBookingStatus(prevStatus);
        event.setNewBookingStatus(nextStatus);
        event.setQuantity(quantity);
        event.setDetails(details.length() > 990 ? details.substring(0, 990) : details);
        custodyEventRepository.save(event);
    }

    private boolean isBookingOverdue(Booking booking, LocalDate today) {
        return booking.getStatus() == BookingStatus.ISSUED && booking.getEndDate().isBefore(today);
    }

    private void checkBookingVersion(Booking booking, Long expectedVersion, String action) {
        if (expectedVersion != null && booking.getVersion() != expectedVersion) {
            throw new DuplicateResourceException("Booking was modified concurrently. Reload before " + action + ".");
        }
    }

    private User requireActiveStudent(String email) {
        User user = userService.getUserByEmail(email);
        if (user.getRole() != Role.STUDENT) {
            throw new ForbiddenOperationException("Only student accounts can generate student handover QR tokens.");
        }
        if (user.getAccountStatus() != AccountStatus.ACTIVE) {
            throw new ForbiddenOperationException("Your account is suspended.");
        }
        return user;
    }

    private User requireVerifiedOwnerOrClubAdmin(String email) {
        User user = userService.requirePrivilegedVerifiedUser(email);
        if (!user.requiresAdminVerification()) {
            throw new ForbiddenOperationException("An approved owner or club admin account is required.");
        }
        return user;
    }

    private EquipmentListing lockListing(Long equipmentId) {
        List<EquipmentListing> matches = entityManager.createQuery(
                        "SELECT e FROM EquipmentListing e WHERE e.id = :equipmentId",
                        EquipmentListing.class
                )
                .setParameter("equipmentId", equipmentId)
                .setLockMode(LockModeType.PESSIMISTIC_WRITE)
                .getResultList();
        if (matches.isEmpty()) {
            throw new ResourceNotFoundException("Equipment listing not found.");
        }
        return matches.get(0);
    }

    private static String trimToNull(String value) {
        if (value == null) return null;
        String trimmed = value.strip();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static ResourceNotFoundException bookingNotFound() {
        return new ResourceNotFoundException("Booking not found.");
    }

    private record ReturnBreakdown(int goodQty, int faultQty, String damageDetails) {
    }
}

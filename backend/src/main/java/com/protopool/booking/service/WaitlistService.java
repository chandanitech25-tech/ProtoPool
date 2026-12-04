package com.protopool.booking.service;

import com.protopool.booking.dto.BookingDtos.AvailabilityResponse;
import com.protopool.booking.dto.BookingDtos.BookingResponse;
import com.protopool.booking.dto.BookingDtos.CreateBookingRequest;
import com.protopool.booking.dto.BookingDtos.RentalQuoteResponse;
import com.protopool.booking.dto.WaitlistDtos.EquipmentWaitlistBreakdown;
import com.protopool.booking.dto.WaitlistDtos.JoinWaitlistRequest;
import com.protopool.booking.dto.WaitlistDtos.OwnerWaitlistSummaryResponse;
import com.protopool.booking.dto.WaitlistDtos.WaitlistActionRequest;
import com.protopool.booking.dto.WaitlistDtos.WaitlistConversionResponse;
import com.protopool.booking.dto.WaitlistDtos.WaitlistEntryResponse;
import com.protopool.booking.dto.WaitlistDtos.WaitlistNotificationView;
import com.protopool.booking.dto.WaitlistDtos.WaitlistPageResponse;
import com.protopool.booking.model.BookingStatus;
import com.protopool.booking.model.WaitlistEntry;
import com.protopool.booking.model.WaitlistLifecycle;
import com.protopool.booking.model.WaitlistStatus;
import com.protopool.booking.repository.BookingRepository;
import com.protopool.booking.repository.WaitlistQueueRepository;
import com.protopool.common.exception.BadRequestException;
import com.protopool.common.exception.DuplicateResourceException;
import com.protopool.common.exception.ForbiddenOperationException;
import com.protopool.common.exception.ResourceNotFoundException;
import com.protopool.equipment.EquipmentListing;
import com.protopool.inventory.model.EquipmentInventory;
import com.protopool.inventory.repository.EquipmentInventoryRepository;
import com.protopool.user.model.AccountStatus;
import com.protopool.user.model.Role;
import com.protopool.user.model.User;
import com.protopool.user.service.UserService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.criteria.Predicate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Transactional FIFO waitlist membership, notification lookup, and booking conversion service.
 */
@Service
public class WaitlistService {

    private static final Logger log = LoggerFactory.getLogger(WaitlistService.class);
    private static final int MAX_PAGE_SIZE = 50;
    private static final List<WaitlistStatus> ACTIVE_WAITLIST_STATUSES = List.of(
            WaitlistStatus.WAITING,
            WaitlistStatus.NOTIFIED
    );
    private static final List<BookingStatus> ACTIVE_BOOKING_STATUSES = List.of(
            BookingStatus.PENDING,
            BookingStatus.CONFIRMED,
            BookingStatus.ISSUED
    );

    private final WaitlistQueueRepository waitlistRepository;
    private final BookingRepository bookingRepository;
    private final EquipmentInventoryRepository inventoryRepository;
    private final BookingAvailabilityService availabilityService;
    private final RentalQuotationService quotationService;
    private final BookingService bookingService;
    private final UserService userService;
    private final EntityManager entityManager;
    private final ApplicationEventPublisher eventPublisher;
    private final Clock clock;

    @Autowired
    public WaitlistService(
            WaitlistQueueRepository waitlistRepository,
            BookingRepository bookingRepository,
            EquipmentInventoryRepository inventoryRepository,
            BookingAvailabilityService availabilityService,
            RentalQuotationService quotationService,
            BookingService bookingService,
            UserService userService,
            EntityManager entityManager,
            ApplicationEventPublisher eventPublisher,
            Clock clock
    ) {
        this.waitlistRepository = waitlistRepository;
        this.bookingRepository = bookingRepository;
        this.inventoryRepository = inventoryRepository;
        this.availabilityService = availabilityService;
        this.quotationService = quotationService;
        this.bookingService = bookingService;
        this.userService = userService;
        this.entityManager = entityManager;
        this.eventPublisher = eventPublisher;
        this.clock = clock;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public WaitlistEntryResponse joinWaitlist(String studentEmail, JoinWaitlistRequest request) {
        User student = requireEligibleStudent(studentEmail);
        LocalDate today = availabilityService.currentBusinessDate();
        Instant now = clock.instant();

        availabilityService.validateWindowAndQuantity(
                request.startDate(),
                request.endDate(),
                request.requestedQuantity(),
                today
        );

        // Canonical lock order: EquipmentListing -> EquipmentInventory -> Booking -> WaitlistEntry
        EquipmentListing listing = lockListing(request.equipmentId());
        validateWaitlistableListing(listing, student);

        EquipmentInventory inv = inventoryRepository.findLockedForOwner(
                listing.getId(), listing.getOwner().getId()).orElse(null);
        int feasibleCapacity = inv != null ? inv.getTotalActiveQuantity() : listing.getQuantity();
        if (request.requestedQuantity() > feasibleCapacity) {
            throw new BadRequestException(
                    "Requested quantity (" + request.requestedQuantity()
                            + ") exceeds maximum physical equipment capacity (" + feasibleCapacity + ")."
            );
        }

        if (waitlistRepository.existsByStudentIdAndEquipmentIdAndStartDateAndEndDateAndStatusIn(
                student.getId(),
                listing.getId(),
                request.startDate(),
                request.endDate(),
                ACTIVE_WAITLIST_STATUSES
        )) {
            throw new DuplicateResourceException(
                    "You already have an active waitlist request for this equipment and date window."
            );
        }
        if (bookingRepository.existsActiveDuplicateForWindow(
                student.getId(),
                listing.getId(),
                request.startDate(),
                request.endDate(),
                ACTIVE_BOOKING_STATUSES
        )) {
            throw new DuplicateResourceException(
                    "You already have an active or pending booking for this equipment and date window."
            );
        }

        AvailabilityResponse availability = availabilityService.computeAvailability(
                listing,
                request.startDate(),
                request.endDate(),
                request.requestedQuantity(),
                today
        );
        if (availability.fulfillable()) {
            throw new BadRequestException(
                    "Equipment is currently available for your requested dates (available: "
                            + availability.availableQuantity() + "). Please submit a booking request directly."
            );
        }

        WaitlistEntry entry = new WaitlistEntry();
        entry.setStudent(student);
        entry.setEquipment(listing);
        entry.setStartDate(request.startDate());
        entry.setEndDate(request.endDate());
        entry.setRequestedQuantity(request.requestedQuantity());
        entry.setStatus(WaitlistStatus.WAITING);
        entry.setJoinedAt(now);

        WaitlistEntry saved = waitlistRepository.saveAndFlush(entry);
        int position = (int) waitlistRepository.countWaitingPosition(
                listing.getId(), saved.getJoinedAt(), saved.getId());
        log.info("WAITLIST_AUDIT action=JOIN waitlistId={} equipmentId={} studentId={} position={}",
                saved.getId(), listing.getId(), student.getId(), position);
        return WaitlistEntryResponse.from(saved, position);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public WaitlistEntryResponse leaveWaitlist(
            Long waitlistId,
            String studentEmail,
            WaitlistActionRequest request
    ) {
        if (waitlistId == null || waitlistId < 1) {
            throw new BadRequestException("Waitlist id must be positive.");
        }
        User student = requireEligibleStudent(studentEmail);
        Long equipmentId = waitlistRepository.findEquipmentIdByIdAndStudentId(waitlistId, student.getId())
                .orElseThrow(WaitlistService::waitlistNotFound);

        EquipmentListing listing = lockListing(equipmentId);
        inventoryRepository.findLockedForOwner(equipmentId, listing.getOwner().getId());
        WaitlistEntry entry = waitlistRepository.findLockedById(waitlistId)
                .orElseThrow(WaitlistService::waitlistNotFound);

        if (!entry.getStudent().getId().equals(student.getId())) {
            throw waitlistNotFound();
        }
        if (entry.getStatus() == WaitlistStatus.CANCELLED) {
            return WaitlistEntryResponse.from(entry, null);
        }
        checkExpectedVersion(entry, request != null ? request.version() : null, "leaving");
        if (!WaitlistLifecycle.isTransitionAllowed(entry.getStatus(), WaitlistStatus.CANCELLED)) {
            throw new BadRequestException(
                    "Cannot cancel waitlist entry in terminal status " + entry.getStatus() + "."
            );
        }

        WaitlistStatus previousStatus = entry.getStatus();
        entry.setStatus(WaitlistStatus.CANCELLED);
        WaitlistEntry saved = waitlistRepository.saveAndFlush(entry);
        log.info("WAITLIST_AUDIT action=CANCEL waitlistId={} previousStatus={} equipmentId={} studentId={}",
                saved.getId(), previousStatus, equipmentId, student.getId());

        if (previousStatus == WaitlistStatus.NOTIFIED) {
            eventPublisher.publishEvent(new EquipmentAvailabilityChangedEvent(equipmentId));
        }
        return WaitlistEntryResponse.from(saved, null);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public WaitlistConversionResponse convertToBooking(
            Long waitlistId,
            String studentEmail,
            WaitlistActionRequest request
    ) {
        if (waitlistId == null || waitlistId < 1) {
            throw new BadRequestException("Waitlist id must be positive.");
        }
        User student = requireEligibleStudent(studentEmail);
        Long equipmentId = waitlistRepository.findEquipmentIdByIdAndStudentId(waitlistId, student.getId())
                .orElseThrow(WaitlistService::waitlistNotFound);

        // Canonical lock order: EquipmentListing -> EquipmentInventory -> Booking -> WaitlistEntry
        EquipmentListing listing = lockListing(equipmentId);
        inventoryRepository.findLockedForOwner(equipmentId, listing.getOwner().getId());
        WaitlistEntry entry = waitlistRepository.findLockedById(waitlistId)
                .orElseThrow(WaitlistService::waitlistNotFound);

        if (!entry.getStudent().getId().equals(student.getId())) {
            throw waitlistNotFound();
        }
        if (entry.getStatus() == WaitlistStatus.CONVERTED) {
            throw new DuplicateResourceException("This waitlist entry has already been converted into a booking.");
        }
        if (entry.getStatus() == WaitlistStatus.EXPIRED) {
            throw new DuplicateResourceException("Waitlist notification has expired and cannot be converted.");
        }
        checkExpectedVersion(entry, request != null ? request.version() : null, "converting");
        if (!WaitlistLifecycle.isTransitionAllowed(entry.getStatus(), WaitlistStatus.CONVERTED)) {
            throw new BadRequestException(
                    "Only NOTIFIED waitlist entries can be converted to bookings (current status: "
                            + entry.getStatus() + ")."
            );
        }

        Instant now = clock.instant();
        LocalDate today = availabilityService.currentBusinessDate();
        if ((entry.getExpiresAt() != null && !entry.getExpiresAt().isAfter(now))
                || entry.getStartDate().isBefore(today)) {
            throw new DuplicateResourceException("Waitlist notification window has expired and cannot be converted.");
        }

        BookingResponse booking = bookingService.createPendingBookingUnderLock(
                student,
                listing,
                new CreateBookingRequest(
                        listing.getId(),
                        entry.getStartDate(),
                        entry.getEndDate(),
                        entry.getRequestedQuantity(),
                        "Converted from waitlist #" + entry.getId()
                ),
                today,
                now
        );

        entry.setStatus(WaitlistStatus.CONVERTED);
        WaitlistEntry savedEntry = waitlistRepository.saveAndFlush(entry);
        log.info("WAITLIST_AUDIT action=CONVERT waitlistId={} bookingId={} equipmentId={} studentId={}",
                savedEntry.getId(), booking.id(), equipmentId, student.getId());

        // Frees notification slot on equipmentId so the next waiting FIFO student can be evaluated cleanly after commit
        eventPublisher.publishEvent(new EquipmentAvailabilityChangedEvent(equipmentId));
        return new WaitlistConversionResponse(WaitlistEntryResponse.from(savedEntry, null), booking);
    }

    @Transactional(readOnly = true)
    public WaitlistEntryResponse getWaitlistEntry(Long waitlistId, String viewerEmail) {
        if (waitlistId == null || waitlistId < 1) {
            throw new BadRequestException("Waitlist id must be positive.");
        }
        User viewer = userService.getUserByEmail(viewerEmail);
        WaitlistEntry entry = waitlistRepository.findDetailedById(waitlistId)
                .orElseThrow(WaitlistService::waitlistNotFound);

        boolean isStudentOwner = entry.getStudent().getId().equals(viewer.getId());
        boolean isEquipmentOwner = entry.getEquipment().getOwner().getId().equals(viewer.getId());
        if (!isStudentOwner && !isEquipmentOwner) {
            throw waitlistNotFound();
        }
        if (viewer.getAccountStatus() != AccountStatus.ACTIVE) {
            throw new ForbiddenOperationException("Your account is suspended.");
        }
        if (isEquipmentOwner && !viewer.isPrivilegedAccessUnlocked()) {
            throw new ForbiddenOperationException("Account verification required before viewing equipment waitlist.");
        }
        return mapWithPosition(entry);
    }

    @Transactional(readOnly = true)
    public WaitlistPageResponse listStudentWaitlist(
            String studentEmail,
            WaitlistStatus status,
            Long equipmentId,
            LocalDate startDateFrom,
            LocalDate endDateTo,
            String sort,
            int page,
            int size
    ) {
        User student = requireEligibleStudent(studentEmail);
        if (equipmentId != null && equipmentId < 1) {
            throw new BadRequestException("equipmentId must be positive.");
        }
        validateFilterParams(startDateFrom, endDateTo, page, size);
        Sort resolvedSort = resolveSort(sort, true);

        Specification<WaitlistEntry> spec = buildSpecification(
                student.getId(), null, equipmentId, status, startDateFrom, endDateTo);
        Page<WaitlistEntry> result = waitlistRepository.findAll(spec, PageRequest.of(page, size, resolvedSort));
        return toPageResponse(result, page, size);
    }

    @Transactional(readOnly = true)
    public List<WaitlistNotificationView> listStudentNotifications(String studentEmail, boolean includeExpired) {
        User student = requireEligibleStudent(studentEmail);
        Instant now = clock.instant();
        LocalDate today = availabilityService.currentBusinessDate();

        List<WaitlistEntry> entries = waitlistRepository.findNotifiedByStudentId(student.getId());
        List<WaitlistNotificationView> views = new ArrayList<>();
        for (WaitlistEntry w : entries) {
            boolean windowOpen = (w.getExpiresAt() == null || w.getExpiresAt().isAfter(now))
                    && !w.getStartDate().isBefore(today);
            if (!windowOpen && !includeExpired) {
                continue;
            }
            long remainingSeconds = w.getExpiresAt() != null
                    ? Math.max(0L, Duration.between(now, w.getExpiresAt()).getSeconds())
                    : 0L;

            boolean fulfillable = false;
            int availableQty = 0;
            var estimatedTotal = java.math.BigDecimal.ZERO.setScale(2);
            if (!w.getStartDate().isBefore(today)) {
                AvailabilityResponse avail = availabilityService.computeAvailability(
                        w.getEquipment(), w.getStartDate(), w.getEndDate(), w.getRequestedQuantity(), today);
                fulfillable = avail.fulfillable();
                availableQty = avail.availableQuantity();
                RentalQuoteResponse quote = quotationService.calculateQuoteForAvailability(w.getEquipment(), avail);
                estimatedTotal = quote.totalEstimatedAmount();
            }

            String message = windowOpen
                    ? (fulfillable
                    ? "Slot available for " + w.getEquipment().getName() + ". Submit your booking request before the window expires."
                    : "Your notification is open, though current capacity dropped below requested quantity.")
                    : "Notification response window expired.";

            views.add(new WaitlistNotificationView(
                    w.getId(),
                    w.getEquipment().getId(),
                    w.getEquipment().getName(),
                    w.getEquipment().getLocation(),
                    w.getStartDate(),
                    w.getEndDate(),
                    w.getRequestedQuantity(),
                    w.getStatus(),
                    w.getNotifiedAt(),
                    w.getExpiresAt(),
                    remainingSeconds,
                    fulfillable,
                    availableQty,
                    estimatedTotal,
                    "INR",
                    message
            ));
        }
        return views;
    }

    @Transactional(readOnly = true)
    public WaitlistPageResponse listOwnerWaitlist(
            String ownerEmail,
            WaitlistStatus status,
            Long equipmentId,
            LocalDate startDateFrom,
            LocalDate endDateTo,
            int page,
            int size
    ) {
        User owner = requireVerifiedOwnerOrClubAdmin(ownerEmail);
        if (equipmentId != null && equipmentId < 1) {
            throw new BadRequestException("equipmentId must be positive.");
        }
        validateFilterParams(startDateFrom, endDateTo, page, size);
        Sort resolvedSort = Sort.by(Sort.Order.asc("joinedAt"), Sort.Order.asc("id"));

        Specification<WaitlistEntry> spec = buildSpecification(
                null, owner.getId(), equipmentId, status, startDateFrom, endDateTo);
        Page<WaitlistEntry> result = waitlistRepository.findAll(spec, PageRequest.of(page, size, resolvedSort));
        return toPageResponse(result, page, size);
    }

    @Transactional(readOnly = true)
    public OwnerWaitlistSummaryResponse getOwnerWaitlistSummary(String ownerEmail) {
        User owner = requireVerifiedOwnerOrClubAdmin(ownerEmail);
        long waiting = 0L;
        long notified = 0L;
        long converted = 0L;
        long cancelled = 0L;
        long expired = 0L;

        Map<Long, long[]> perEquip = new LinkedHashMap<>();
        Map<Long, String> equipNames = new LinkedHashMap<>();

        for (Object[] row : waitlistRepository.summarizeByOwnerId(owner.getId())) {
            Long eqId = ((Number) row[0]).longValue();
            String eqName = (String) row[1];
            WaitlistStatus st = (WaitlistStatus) row[2];
            long count = ((Number) row[3]).longValue();

            equipNames.put(eqId, eqName);
            long[] counts = perEquip.computeIfAbsent(eqId, ignored -> new long[3]);
            switch (st) {
                case WAITING -> {
                    waiting += count;
                    counts[0] += count;
                }
                case NOTIFIED -> {
                    notified += count;
                    counts[1] += count;
                }
                case CONVERTED -> {
                    converted += count;
                    counts[2] += count;
                }
                case CANCELLED -> cancelled += count;
                case EXPIRED -> expired += count;
            }
        }

        List<EquipmentWaitlistBreakdown> breakdown = perEquip.entrySet().stream()
                .map(e -> new EquipmentWaitlistBreakdown(
                        e.getKey(),
                        equipNames.get(e.getKey()),
                        e.getValue()[0],
                        e.getValue()[1],
                        e.getValue()[2]
                ))
                .toList();

        return new OwnerWaitlistSummaryResponse(waiting, notified, converted, cancelled, expired, breakdown);
    }

    private WaitlistPageResponse toPageResponse(Page<WaitlistEntry> pageResult, int page, int size) {
        List<WaitlistEntryResponse> mapped = pageResult.getContent().stream()
                .map(this::mapWithPosition)
                .toList();
        return new WaitlistPageResponse(mapped, page, size, pageResult.getTotalPages(), pageResult.getTotalElements());
    }

    private WaitlistEntryResponse mapWithPosition(WaitlistEntry entry) {
        Integer position = entry.getStatus() == WaitlistStatus.WAITING
                ? (int) waitlistRepository.countWaitingPosition(
                entry.getEquipment().getId(), entry.getJoinedAt(), entry.getId())
                : null;
        return WaitlistEntryResponse.from(entry, position);
    }

    private Specification<WaitlistEntry> buildSpecification(
            Long studentId,
            Long ownerId,
            Long equipmentId,
            WaitlistStatus status,
            LocalDate startDateFrom,
            LocalDate endDateTo
    ) {
        return (root, query, cb) -> {
            List<Predicate> filters = new ArrayList<>();
            if (studentId != null) {
                filters.add(cb.equal(root.get("student").get("id"), studentId));
            }
            if (ownerId != null) {
                filters.add(cb.equal(root.get("equipment").get("owner").get("id"), ownerId));
            }
            if (equipmentId != null) {
                filters.add(cb.equal(root.get("equipment").get("id"), equipmentId));
            }
            if (status != null) {
                filters.add(cb.equal(root.get("status"), status));
            }
            if (startDateFrom != null) {
                filters.add(cb.greaterThanOrEqualTo(root.get("startDate"), startDateFrom));
            }
            if (endDateTo != null) {
                filters.add(cb.lessThanOrEqualTo(root.get("endDate"), endDateTo));
            }
            return cb.and(filters.toArray(Predicate[]::new));
        };
    }

    private void validateFilterParams(LocalDate startDateFrom, LocalDate endDateTo, int page, int size) {
        if (startDateFrom != null && endDateTo != null && startDateFrom.isAfter(endDateTo)) {
            throw new BadRequestException("startDateFrom cannot be after endDateTo.");
        }
        if (page < 0 || size < 1 || size > MAX_PAGE_SIZE || (long) page * size > Integer.MAX_VALUE) {
            throw new BadRequestException("Invalid page or size parameter.");
        }
    }

    private Sort resolveSort(String sort, boolean defaultNewest) {
        String key = sort == null || sort.isBlank() ? (defaultNewest ? "newest" : "fifo") : sort.strip();
        return switch (key) {
            case "fifo" -> Sort.by(Sort.Order.asc("joinedAt"), Sort.Order.asc("id"));
            case "newest" -> Sort.by(Sort.Order.desc("joinedAt"), Sort.Order.desc("id"));
            default -> throw new BadRequestException("Unsupported sort parameter. Allowed values: fifo, newest.");
        };
    }

    private User requireEligibleStudent(String email) {
        User user = userService.getUserByEmail(email);
        if (user.getRole() != Role.STUDENT) {
            throw new ForbiddenOperationException("Only student accounts can join or manage waitlist entries.");
        }
        if (user.getAccountStatus() != AccountStatus.ACTIVE) {
            throw new ForbiddenOperationException("Your account is suspended and cannot access waitlists.");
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

    private void validateWaitlistableListing(EquipmentListing listing, User student) {
        User owner = listing.getOwner();
        if (owner.getId().equals(student.getId())) {
            throw new BadRequestException("Owners cannot join waitlist for their own equipment.");
        }
        if (listing.getStatus() != EquipmentListing.Status.ACTIVE) {
            throw new BadRequestException("Equipment listing is currently inactive and cannot accept waitlist joins.");
        }
        if (!owner.requiresAdminVerification() || !owner.isPrivilegedAccessUnlocked()) {
            throw new BadRequestException("Equipment owner is not currently active and verified.");
        }
    }

    private void checkExpectedVersion(WaitlistEntry entry, Long expectedVersion, String action) {
        if (expectedVersion != null && entry.getVersion() != expectedVersion) {
            throw new DuplicateResourceException(
                    "Waitlist entry was modified concurrently. Reload before " + action + "."
            );
        }
    }

    private static ResourceNotFoundException waitlistNotFound() {
        return new ResourceNotFoundException("Waitlist entry not found.");
    }
}

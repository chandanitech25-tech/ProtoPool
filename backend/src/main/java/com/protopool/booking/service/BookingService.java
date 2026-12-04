package com.protopool.booking.service;

import com.protopool.booking.dto.BookingDtos.ApproveBookingRequest;
import com.protopool.booking.dto.BookingDtos.AvailabilityResponse;
import com.protopool.booking.dto.BookingDtos.BookingConflictView;
import com.protopool.booking.dto.BookingDtos.BookingPageResponse;
import com.protopool.booking.dto.BookingDtos.BookingResponse;
import com.protopool.booking.dto.BookingDtos.CancelBookingRequest;
import com.protopool.booking.dto.BookingDtos.ConflictSeverity;
import com.protopool.booking.dto.BookingDtos.CreateBookingRequest;
import com.protopool.booking.dto.BookingDtos.OwnerBookingSummaryResponse;
import com.protopool.booking.dto.BookingDtos.OwnerCalendarEquipmentCapacity;
import com.protopool.booking.dto.BookingDtos.OwnerCalendarResponse;
import com.protopool.booking.dto.BookingDtos.OwnerConflictAlert;
import com.protopool.booking.dto.BookingDtos.OwnerConflictReportResponse;
import com.protopool.booking.dto.BookingDtos.RejectBookingRequest;
import com.protopool.booking.dto.BookingDtos.RentalQuoteResponse;
import com.protopool.booking.model.Booking;
import com.protopool.booking.model.BookingItem;
import com.protopool.booking.model.BookingLifecycle;
import com.protopool.booking.model.BookingStatus;
import com.protopool.booking.repository.BookingItemRepository;
import com.protopool.booking.repository.BookingRepository;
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
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Core rental booking creation, owner decision, cancellation, conflict inspection,
 * and retrieval service for students and verified equipment owners.
 */
@Service
public class BookingService {

    private static final Logger log = LoggerFactory.getLogger(BookingService.class);
    private static final int MAX_PAGE_SIZE = 50;
    private static final int MAX_SEARCH_LENGTH = 120;
    private static final char[] REF_ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ".toCharArray();
    private static final DateTimeFormatter REF_DATE_FORMAT = DateTimeFormatter.BASIC_ISO_DATE;
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final List<BookingStatus> ACTIVE_REQUEST_STATUSES = List.of(
            BookingStatus.PENDING,
            BookingStatus.CONFIRMED,
            BookingStatus.ISSUED
    );
    private static final List<BookingStatus> CAPACITY_STATUSES = List.of(
            BookingStatus.CONFIRMED,
            BookingStatus.ISSUED
    );

    private final BookingRepository bookingRepository;
    private final BookingItemRepository bookingItemRepository;
    private final BookingAvailabilityService availabilityService;
    private final RentalQuotationService quotationService;
    private final EquipmentInventoryRepository inventoryRepository;
    private final UserService userService;
    private final EntityManager entityManager;
    private final ApplicationEventPublisher eventPublisher;
    private final Clock clock;
    private final Duration pendingExpiryDuration;

    @Autowired
    public BookingService(
            BookingRepository bookingRepository,
            BookingItemRepository bookingItemRepository,
            BookingAvailabilityService availabilityService,
            RentalQuotationService quotationService,
            EquipmentInventoryRepository inventoryRepository,
            UserService userService,
            EntityManager entityManager,
            ApplicationEventPublisher eventPublisher,
            Clock clock,
            @Value("${protopool.booking.pending-expiry-hours:48}") long pendingExpiryHours
    ) {
        if (pendingExpiryHours < 1) {
            throw new IllegalArgumentException("protopool.booking.pending-expiry-hours must be >= 1");
        }
        this.bookingRepository = bookingRepository;
        this.bookingItemRepository = bookingItemRepository;
        this.availabilityService = availabilityService;
        this.quotationService = quotationService;
        this.inventoryRepository = inventoryRepository;
        this.userService = userService;
        this.entityManager = entityManager;
        this.eventPublisher = eventPublisher;
        this.clock = clock;
        this.pendingExpiryDuration = Duration.ofHours(pendingExpiryHours);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public BookingResponse createBooking(String studentEmail, CreateBookingRequest request) {
        User student = requireEligibleStudent(studentEmail);
        LocalDate today = availabilityService.currentBusinessDate();
        Instant now = clock.instant();
        // Canonical lock order: EquipmentListing -> EquipmentInventory -> EquipmentAsset -> MaintenanceRecord -> Booking
        EquipmentListing listing = lockListingForBooking(request.equipmentId());
        return createPendingBookingUnderLock(student, listing, request, today, now);
    }

    public BookingResponse createPendingBookingUnderLock(
            User student,
            EquipmentListing listing,
            CreateBookingRequest request,
            LocalDate today,
            Instant now
    ) {
        int rentalDays = availabilityService.validateWindowAndQuantity(
                request.startDate(),
                request.endDate(),
                request.requestedQuantity(),
                today
        );
        validateBookableListing(listing, student);

        if (bookingRepository.existsActiveDuplicateForWindow(
                student.getId(),
                listing.getId(),
                request.startDate(),
                request.endDate(),
                ACTIVE_REQUEST_STATUSES
        )) {
            throw new DuplicateResourceException(
                    "An active or pending booking request already exists for this equipment and date window."
            );
        }

        AvailabilityResponse availability = availabilityService.computeAvailability(
                listing,
                request.startDate(),
                request.endDate(),
                request.requestedQuantity(),
                today
        );
        if (!availability.fulfillable()) {
            throw new DuplicateResourceException(
                    "Insufficient available equipment capacity for the selected dates. Available: "
                            + availability.availableQuantity() + ", requested: " + request.requestedQuantity() + "."
            );
        }

        RentalQuoteResponse quote = quotationService.calculateQuoteForAvailability(listing, availability);

        Booking booking = new Booking();
        booking.setBookingReference(generateUniqueReference(today));
        booking.setStudent(student);
        booking.setOwner(listing.getOwner());
        booking.setEquipment(listing);
        booking.setRequestedQuantity(request.requestedQuantity());
        booking.setStartDate(request.startDate());
        booking.setEndDate(request.endDate());
        booking.setRentalDays(rentalDays);
        booking.setStatus(BookingStatus.PENDING);
        booking.setDailyRateSnapshot(quote.dailyRate());
        booking.setRentalSubtotal(quote.rentalSubtotal());
        booking.setRefundableDepositSnapshot(quote.refundableDeposit());
        booking.setTotalEstimatedAmount(quote.totalEstimatedAmount());
        booking.setPurposeNotes(trimToNull(request.purposeNotes()));
        booking.setRequestedAt(now);
        booking.setExpiresAt(now.plus(pendingExpiryDuration));

        Booking savedBooking = bookingRepository.save(booking);

        BookingItem item = new BookingItem();
        item.setBooking(savedBooking);
        item.setEquipment(listing);
        item.setQuantity(request.requestedQuantity());
        item.setDailyRateSnapshot(quote.dailyRate());
        item.setDepositSnapshot(quote.refundableDeposit());
        item.setLineSubtotal(quote.rentalSubtotal());

        BookingItem savedItem = bookingItemRepository.save(item);
        log.info("BOOKING_AUDIT action=CREATE bookingId={} ref={} actorUserId={} equipmentId={}",
                savedBooking.getId(), savedBooking.getBookingReference(), student.getId(), listing.getId());
        return BookingResponse.from(savedBooking, List.of(savedItem));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public BookingResponse approveBooking(Long bookingId, String ownerEmail, ApproveBookingRequest request) {
        if (bookingId == null || bookingId < 1) {
            throw new BadRequestException("Booking id must be positive.");
        }
        User owner = requireVerifiedOwnerOrClubAdmin(ownerEmail);
        Long equipmentId = bookingRepository.findEquipmentIdByIdAndOwnerId(bookingId, owner.getId())
                .orElseThrow(BookingService::bookingNotFound);

        // Canonical lock order: EquipmentListing -> EquipmentInventory -> Booking
        EquipmentListing listing = lockListingForBooking(equipmentId);
        inventoryRepository.findLockedForOwner(equipmentId, owner.getId());
        Booking booking = bookingRepository.findLockedById(bookingId)
                .orElseThrow(BookingService::bookingNotFound);

        if (!booking.getOwner().getId().equals(owner.getId())) {
            throw bookingNotFound();
        }
        if (booking.getStatus() == BookingStatus.CONFIRMED) {
            throw new DuplicateResourceException("Booking request is already confirmed.");
        }
        if (booking.getStatus() == BookingStatus.EXPIRED) {
            throw new DuplicateResourceException("Booking request has expired and cannot be confirmed.");
        }
        checkExpectedVersion(booking, request != null ? request.version() : null, "approving");
        if (!BookingLifecycle.isTransitionAllowed(booking.getStatus(), BookingStatus.CONFIRMED)) {
            throw new BadRequestException(
                    "Only PENDING booking requests can be approved (current status: " + booking.getStatus() + ")."
            );
        }

        Instant now = clock.instant();
        if (isPendingExpired(booking, now)) {
            throw new DuplicateResourceException("Booking request has expired and cannot be confirmed.");
        }
        if (listing.getStatus() != EquipmentListing.Status.ACTIVE) {
            throw new BadRequestException("Cannot confirm booking because equipment listing is INACTIVE.");
        }

        LocalDate today = availabilityService.currentBusinessDate();
        if (booking.getStartDate().isBefore(today)) {
            throw new BadRequestException(
                    "Cannot confirm booking whose start date (" + booking.getStartDate() + ") has passed."
            );
        }

        AvailabilityResponse availability = availabilityService.computeAvailability(
                listing,
                booking.getStartDate(),
                booking.getEndDate(),
                booking.getRequestedQuantity(),
                today
        );
        if (!availability.fulfillable()) {
            throw new DuplicateResourceException(
                    "Insufficient available equipment capacity for [" + booking.getStartDate() + ", "
                            + booking.getEndDate() + "). Available: " + availability.availableQuantity()
                            + ", requested: " + booking.getRequestedQuantity() + "."
            );
        }

        booking.setStatus(BookingStatus.CONFIRMED);
        booking.setApprovedAt(now);
        booking.setExpiresAt(null);

        Booking saved = bookingRepository.saveAndFlush(booking);
        List<BookingItem> items = bookingItemRepository.findByBookingIdOrderByIdAsc(saved.getId());
        log.info("BOOKING_AUDIT action=APPROVE bookingId={} ref={} actorUserId={} equipmentId={}",
                saved.getId(), saved.getBookingReference(), owner.getId(), equipmentId);
        return BookingResponse.from(saved, items);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public BookingResponse rejectBooking(Long bookingId, String ownerEmail, RejectBookingRequest request) {
        if (bookingId == null || bookingId < 1) {
            throw new BadRequestException("Booking id must be positive.");
        }
        String reason = request != null ? trimToNull(request.reason()) : null;
        if (reason == null || reason.length() < 3) {
            throw new BadRequestException("Rejection reason is required (minimum 3 characters).");
        }
        User owner = requireVerifiedOwnerOrClubAdmin(ownerEmail);
        Long equipmentId = bookingRepository.findEquipmentIdByIdAndOwnerId(bookingId, owner.getId())
                .orElseThrow(BookingService::bookingNotFound);

        lockListingForBooking(equipmentId);
        Booking booking = bookingRepository.findLockedById(bookingId)
                .orElseThrow(BookingService::bookingNotFound);

        if (!booking.getOwner().getId().equals(owner.getId())) {
            throw bookingNotFound();
        }
        if (booking.getStatus() == BookingStatus.EXPIRED) {
            throw new DuplicateResourceException("Booking request has already expired.");
        }
        checkExpectedVersion(booking, request.version(), "rejecting");
        if (!BookingLifecycle.isTransitionAllowed(booking.getStatus(), BookingStatus.REJECTED)) {
            throw new BadRequestException(
                    "Only PENDING booking requests can be rejected (current status: " + booking.getStatus() + ")."
            );
        }
        if (isPendingExpired(booking, clock.instant())) {
            throw new DuplicateResourceException("Booking request has expired and cannot be rejected.");
        }

        booking.setStatus(BookingStatus.REJECTED);
        booking.setCancellationReason(reason);
        booking.setExpiresAt(null);

        Booking saved = bookingRepository.saveAndFlush(booking);
        List<BookingItem> items = bookingItemRepository.findByBookingIdOrderByIdAsc(saved.getId());
        log.info("BOOKING_AUDIT action=REJECT bookingId={} ref={} actorUserId={} equipmentId={}",
                saved.getId(), saved.getBookingReference(), owner.getId(), equipmentId);
        return BookingResponse.from(saved, items);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public BookingResponse cancelByStudent(Long bookingId, String studentEmail, CancelBookingRequest request) {
        User student = requireEligibleStudent(studentEmail);
        return cancelBookingInternal(bookingId, student, false, request);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public BookingResponse cancelByOwner(Long bookingId, String ownerEmail, CancelBookingRequest request) {
        User owner = requireVerifiedOwnerOrClubAdmin(ownerEmail);
        return cancelBookingInternal(bookingId, owner, true, request);
    }

    private BookingResponse cancelBookingInternal(
            Long bookingId,
            User actor,
            boolean byOwner,
            CancelBookingRequest request
    ) {
        if (bookingId == null || bookingId < 1) {
            throw new BadRequestException("Booking id must be positive.");
        }
        String trimmedReason = request != null ? trimToNull(request.reason()) : null;
        if (byOwner && (trimmedReason == null || trimmedReason.length() < 3)) {
            throw new BadRequestException("Cancellation reason is required for owner-initiated cancellations.");
        }

        Long equipmentId = (byOwner
                ? bookingRepository.findEquipmentIdByIdAndOwnerId(bookingId, actor.getId())
                : bookingRepository.findEquipmentIdByIdAndStudentId(bookingId, actor.getId()))
                .orElseThrow(BookingService::bookingNotFound);

        // Canonical lock order: EquipmentListing -> EquipmentInventory -> Booking
        EquipmentListing listing = lockListingForBooking(equipmentId);
        inventoryRepository.findLockedForOwner(equipmentId, listing.getOwner().getId());
        Booking booking = bookingRepository.findLockedById(bookingId)
                .orElseThrow(BookingService::bookingNotFound);

        boolean ownedByActor = byOwner
                ? booking.getOwner().getId().equals(actor.getId())
                : booking.getStudent().getId().equals(actor.getId());
        if (!ownedByActor) {
            throw bookingNotFound();
        }

        List<BookingItem> items = bookingItemRepository.findByBookingIdOrderByIdAsc(booking.getId());
        if (booking.getStatus() == BookingStatus.CANCELLED) {
            // Atomic & idempotent repeat cancel returns existing cancelled representation without mutation
            return BookingResponse.from(booking, items);
        }

        checkExpectedVersion(booking, request != null ? request.version() : null, "cancelling");

        if (booking.getStatus() == BookingStatus.ISSUED || booking.getStatus() == BookingStatus.RETURNED) {
            throw new BadRequestException(
                    "Cannot cancel a booking that is already " + booking.getStatus() + "."
            );
        }
        if (!BookingLifecycle.isTransitionAllowed(booking.getStatus(), BookingStatus.CANCELLED)) {
            throw new BadRequestException(
                    "Cannot cancel booking in status " + booking.getStatus() + "."
            );
        }

        LocalDate today = availabilityService.currentBusinessDate();
        if (!byOwner && booking.getStatus() == BookingStatus.CONFIRMED && !today.isBefore(booking.getStartDate())) {
            throw new BadRequestException(
                    "Confirmed bookings cannot be self-cancelled once the rental period has started ("
                            + booking.getStartDate() + "). Contact the equipment owner."
            );
        }

        booking.setStatus(BookingStatus.CANCELLED);
        booking.setExpiresAt(null);
        String formattedReason = byOwner
                ? "Cancelled by owner: " + trimmedReason
                : (trimmedReason != null ? "Cancelled by student: " + trimmedReason : "Cancelled by student");
        booking.setCancellationReason(formattedReason.length() > 500
                ? formattedReason.substring(0, 500)
                : formattedReason);

        Booking saved = bookingRepository.saveAndFlush(booking);
        log.info("BOOKING_AUDIT action=CANCEL bookingId={} ref={} actorUserId={} actorRole={} equipmentId={}",
                saved.getId(), saved.getBookingReference(), actor.getId(), actor.getRole(), equipmentId);
        eventPublisher.publishEvent(new EquipmentAvailabilityChangedEvent(equipmentId));
        return BookingResponse.from(saved, items);
    }

    @Transactional(readOnly = true)
    public List<BookingConflictView> listOwnerBookingConflicts(String ownerEmail) {
        User owner = requireVerifiedOwnerOrClubAdmin(ownerEmail);
        return detectUpcomingOwnerConflicts(owner.getId());
    }

    @Transactional(readOnly = true)
    public OwnerConflictReportResponse getOwnerConflictReport(String ownerEmail) {
        User owner = requireVerifiedOwnerOrClubAdmin(ownerEmail);
        LocalDate today = availabilityService.currentBusinessDate();
        Instant now = clock.instant();
        List<OwnerConflictAlert> alerts = new ArrayList<>();

        List<Booking> upcomingConfirmed = bookingRepository.findUpcomingConfirmedByOwnerId(owner.getId(), today);
        if (!upcomingConfirmed.isEmpty()) {
            Map<Long, List<Booking>> confirmedByEquip = upcomingConfirmed.stream()
                    .collect(Collectors.groupingBy(b -> b.getEquipment().getId()));
            for (Map.Entry<Long, List<Booking>> entry : confirmedByEquip.entrySet()) {
                Long eqId = entry.getKey();
                List<Booking> list = entry.getValue();
                EquipmentListing listing = list.get(0).getEquipment();
                EquipmentInventory inv = inventoryRepository.findById(eqId).orElse(null);
                int workingCapacity = resolveWorkingCapacity(listing, inv);

                LocalDate minStart = list.stream().map(Booking::getStartDate).min(LocalDate::compareTo).orElse(today);
                LocalDate maxEnd = list.stream().map(Booking::getEndDate).max(LocalDate::compareTo).orElse(today.plusDays(1));
                List<Booking> commitments = bookingRepository.findRelevantCapacityBookings(
                        eqId, CAPACITY_STATUSES, minStart, maxEnd, today);
                List<AvailabilityCalculator.IntervalDemand> demands = commitments.stream()
                        .map(b -> new AvailabilityCalculator.IntervalDemand(
                                b.getStartDate(), b.getEndDate(), b.getRequestedQuantity(), b.getStatus()))
                        .toList();

                long issuedInBookings = bookingRepository.sumIssuedQuantityByEquipmentId(eqId);
                int untrackedIssued = inv != null ? (int) Math.max(0L, inv.getIssuedQuantity() - issuedInBookings) : 0;
                int effectiveCapacity = Math.max(0, workingCapacity - untrackedIssued);

                for (Booking b : list) {
                    AvailabilityCalculator.SweepResult sweep = AvailabilityCalculator.computePeakDemand(
                            demands, b.getStartDate(), b.getEndDate(), today);
                    int shortfall = sweep.peakConcurrent() - effectiveCapacity;
                    if (shortfall > 0) {
                        List<String> causes = classifyConflictCauses(listing, inv, sweep, untrackedIssued, false);
                        alerts.add(new OwnerConflictAlert(
                                ConflictSeverity.CONFIRMED_SHORTFALL,
                                b.getId(),
                                b.getBookingReference(),
                                eqId,
                                listing.getName(),
                                b.getStudent().getId(),
                                b.getStudent().getFullName(),
                                b.getStudent().getInstitutionName(),
                                b.getStartDate(),
                                b.getEndDate(),
                                b.getRequestedQuantity(),
                                b.getStatus(),
                                b.getVersion(),
                                effectiveCapacity,
                                listing.getQuantity(),
                                inv != null ? inv.getDamagedQuantity() : 0,
                                inv != null ? inv.getMaintenanceQuantity() : 0,
                                inv != null ? inv.getRetiredQuantity() : 0,
                                sweep.peakConcurrent(),
                                Math.max(0, effectiveCapacity - sweep.peakConcurrent()),
                                shortfall,
                                sweep.confirmedOverlappingCount(),
                                sweep.issuedOverlappingCount(),
                                causes,
                                "Confirmed reservation exceeds healthy available capacity by "
                                        + shortfall + " unit(s)."
                        ));
                    }
                }
            }
        }

        List<Booking> upcomingPending = bookingRepository.findUpcomingPendingByOwnerId(owner.getId(), today);
        for (Booking b : upcomingPending) {
            if (isPendingExpired(b, now)) {
                continue;
            }
            EquipmentListing listing = b.getEquipment();
            EquipmentInventory inv = inventoryRepository.findById(listing.getId()).orElse(null);
            AvailabilityResponse avail = availabilityService.computeAvailability(
                    listing, b.getStartDate(), b.getEndDate(), b.getRequestedQuantity(), today);
            boolean inactive = listing.getStatus() != EquipmentListing.Status.ACTIVE;
            if (inactive || !avail.fulfillable()) {
                int shortfall = Math.max(0, b.getRequestedQuantity() - avail.availableQuantity());
                Set<String> causeSet = new LinkedHashSet<>();
                if (inactive) {
                    causeSet.add("INACTIVE_LISTING");
                }
                if (avail.overlappingConfirmedCount() + avail.overlappingIssuedCount() > 0) {
                    causeSet.add("OVERLAPPING_CONFIRMED");
                }
                if (avail.damagedQuantity() > 0) {
                    causeSet.add("DAMAGED_EQUIPMENT");
                }
                if (avail.maintenanceQuantity() > 0) {
                    causeSet.add("UNDER_MAINTENANCE");
                }
                if (avail.retiredQuantity() > 0) {
                    causeSet.add("RETIRED_UNITS");
                }
                if (avail.overdueIssuedQuantity() > 0) {
                    causeSet.add("OVERDUE_ISSUED");
                }
                if (avail.untrackedIssuedQuantity() > 0) {
                    causeSet.add("UNTRACKED_ISSUED");
                }
                if (causeSet.isEmpty() || !avail.fulfillable()) {
                    causeSet.add("INSUFFICIENT_CAPACITY");
                }
                String summary = inactive
                        ? "Equipment listing is INACTIVE and cannot be approved while inactive."
                        : "Pending request requires " + b.getRequestedQuantity()
                        + " unit(s), but only " + avail.availableQuantity() + " healthy unit(s) remain open.";

                alerts.add(new OwnerConflictAlert(
                        ConflictSeverity.PENDING_CAPACITY_BLOCK,
                        b.getId(),
                        b.getBookingReference(),
                        listing.getId(),
                        listing.getName(),
                        b.getStudent().getId(),
                        b.getStudent().getFullName(),
                        b.getStudent().getInstitutionName(),
                        b.getStartDate(),
                        b.getEndDate(),
                        b.getRequestedQuantity(),
                        b.getStatus(),
                        b.getVersion(),
                        avail.workingCapacity(),
                        listing.getQuantity(),
                        inv != null ? inv.getDamagedQuantity() : avail.damagedQuantity(),
                        inv != null ? inv.getMaintenanceQuantity() : avail.maintenanceQuantity(),
                        inv != null ? inv.getRetiredQuantity() : avail.retiredQuantity(),
                        avail.peakConcurrentReservedQuantity(),
                        avail.availableQuantity(),
                        shortfall,
                        avail.overlappingConfirmedCount(),
                        avail.overlappingIssuedCount(),
                        List.copyOf(causeSet),
                        summary
                ));
            }
        }

        long confirmedCount = alerts.stream()
                .filter(a -> a.severity() == ConflictSeverity.CONFIRMED_SHORTFALL)
                .count();
        long pendingBlockedCount = alerts.stream()
                .filter(a -> a.severity() == ConflictSeverity.PENDING_CAPACITY_BLOCK)
                .count();
        return new OwnerConflictReportResponse(confirmedCount, pendingBlockedCount, alerts);
    }

    @Transactional(readOnly = true)
    public OwnerCalendarResponse getOwnerCalendar(
            String ownerEmail,
            LocalDate fromDate,
            LocalDate toDate,
            Long equipmentId
    ) {
        User owner = requireVerifiedOwnerOrClubAdmin(ownerEmail);
        LocalDate today = availabilityService.currentBusinessDate();
        LocalDate from = fromDate != null ? fromDate : today.withDayOfMonth(1);
        LocalDate to = toDate != null ? toDate : from.plusMonths(1);
        if (!to.isAfter(from)) {
            throw new BadRequestException("Calendar to date must be strictly after from date.");
        }
        if (ChronoUnit.DAYS.between(from, to) > 62) {
            throw new BadRequestException("Calendar range cannot exceed 62 days per query.");
        }

        List<EquipmentListing> ownerListings;
        if (equipmentId != null) {
            if (equipmentId < 1) {
                throw new BadRequestException("equipmentId must be positive.");
            }
            List<EquipmentListing> match = entityManager.createQuery(
                            "SELECT e FROM EquipmentListing e WHERE e.id = :id AND e.owner.id = :ownerId",
                            EquipmentListing.class
                    )
                    .setParameter("id", equipmentId)
                    .setParameter("ownerId", owner.getId())
                    .getResultList();
            if (match.isEmpty()) {
                throw new ResourceNotFoundException("Equipment listing not found.");
            }
            ownerListings = match;
        } else {
            ownerListings = entityManager.createQuery(
                            "SELECT e FROM EquipmentListing e WHERE e.owner.id = :ownerId ORDER BY e.id DESC",
                            EquipmentListing.class
                    )
                    .setParameter("ownerId", owner.getId())
                    .getResultList();
        }

        List<Booking> rawBookings = bookingRepository.findOwnerCalendarBookings(
                owner.getId(), equipmentId, ACTIVE_REQUEST_STATUSES, from, to);
        List<Long> bookingIds = rawBookings.stream().map(Booking::getId).toList();
        Map<Long, List<BookingItem>> itemsByBookingId = bookingIds.isEmpty()
                ? Map.of()
                : bookingItemRepository.findByBookingIdInOrderByBookingIdAscIdAsc(bookingIds)
                        .stream()
                        .collect(Collectors.groupingBy(item -> item.getBooking().getId()));

        List<BookingResponse> mappedBookings = rawBookings.stream()
                .map(b -> {
                    int shortfall = b.getStatus() == BookingStatus.CONFIRMED ? computeConfirmedShortfall(b) : 0;
                    return BookingResponse.from(
                            b, itemsByBookingId.getOrDefault(b.getId(), List.of()), shortfall > 0, shortfall);
                })
                .toList();

        List<Long> eqIds = ownerListings.stream().map(EquipmentListing::getId).toList();
        Map<Long, EquipmentInventory> invById = eqIds.isEmpty()
                ? Map.of()
                : inventoryRepository.findAllById(eqIds).stream()
                        .collect(Collectors.toMap(EquipmentInventory::getEquipmentId, i -> i));

        List<OwnerCalendarEquipmentCapacity> capacities = ownerListings.stream()
                .map(listing -> {
                    EquipmentInventory inv = invById.get(listing.getId());
                    int working = resolveWorkingCapacity(listing, inv);
                    return new OwnerCalendarEquipmentCapacity(
                            listing.getId(),
                            listing.getName(),
                            listing.getStatus().name(),
                            listing.getQuantity(),
                            working,
                            inv != null ? inv.getDamagedQuantity() : 0,
                            inv != null ? inv.getMaintenanceQuantity() : 0,
                            inv != null ? inv.getRetiredQuantity() : 0
                    );
                })
                .toList();

        return new OwnerCalendarResponse(
                availabilityService.getBusinessZone().getId(),
                from,
                to,
                mappedBookings,
                capacities
        );
    }

    private List<String> classifyConflictCauses(
            EquipmentListing listing,
            EquipmentInventory inv,
            AvailabilityCalculator.SweepResult sweep,
            int untrackedIssued,
            boolean isPending
    ) {
        Set<String> causes = new LinkedHashSet<>();
        if (listing.getStatus() != EquipmentListing.Status.ACTIVE) {
            causes.add("INACTIVE_LISTING");
        }
        if (inv != null) {
            if (inv.getDamagedQuantity() > 0) causes.add("DAMAGED_EQUIPMENT");
            if (inv.getMaintenanceQuantity() > 0) causes.add("UNDER_MAINTENANCE");
            if (inv.getRetiredQuantity() > 0) causes.add("RETIRED_UNITS");
        }
        if (sweep.overdueIssuedQuantity() > 0) {
            causes.add("OVERDUE_ISSUED");
        }
        if (untrackedIssued > 0) {
            causes.add("UNTRACKED_ISSUED");
        }
        int distinctCommitments = sweep.confirmedOverlappingCount() + sweep.issuedOverlappingCount();
        if (distinctCommitments > (isPending ? 0 : 1)) {
            causes.add("OVERLAPPING_CONFIRMED");
        }
        if (causes.isEmpty()) {
            causes.add(isPending ? "INSUFFICIENT_CAPACITY" : "STOCK_REDUCTION");
        } else if (!isPending && !causes.contains("DAMAGED_EQUIPMENT") && !causes.contains("UNDER_MAINTENANCE")) {
            causes.add("STOCK_REDUCTION");
        }
        return List.copyOf(causes);
    }

    @Transactional(readOnly = true)
    public BookingResponse getBookingById(Long bookingId, String viewerEmail) {
        if (bookingId == null || bookingId < 1) {
            throw new BadRequestException("Booking id must be positive.");
        }
        User viewer = userService.getUserByEmail(viewerEmail);
        Booking booking = bookingRepository.findDetailedById(bookingId)
                .orElseThrow(BookingService::bookingNotFound);
        return authorizeAndMapDetail(booking, viewer);
    }

    @Transactional(readOnly = true)
    public BookingResponse getBookingByReference(String bookingReference, String viewerEmail) {
        String normalizedRef = trimToNull(bookingReference);
        if (normalizedRef == null || normalizedRef.length() > 32) {
            throw new BadRequestException("Invalid booking reference.");
        }
        User viewer = userService.getUserByEmail(viewerEmail);
        Booking booking = bookingRepository.findDetailedByBookingReference(normalizedRef)
                .orElseThrow(BookingService::bookingNotFound);
        return authorizeAndMapDetail(booking, viewer);
    }

    @Transactional(readOnly = true)
    public BookingPageResponse listStudentBookings(
            String studentEmail,
            BookingStatus status,
            LocalDate startDateFrom,
            LocalDate endDateTo,
            String q,
            String sort,
            int page,
            int size
    ) {
        User student = requireEligibleStudent(studentEmail);
        validateFilterParams(startDateFrom, endDateTo, q, page, size);
        Sort resolvedSort = resolveSort(sort);

        Specification<Booking> spec = buildScopedSpecification(
                student.getId(),
                null,
                null,
                status,
                startDateFrom,
                endDateTo,
                q,
                false
        );

        Page<Booking> result = bookingRepository.findAll(spec, PageRequest.of(page, size, resolvedSort));
        return toBookingPageResponse(result, page, size);
    }

    @Transactional(readOnly = true)
    public BookingPageResponse listOwnerIncomingBookings(
            String ownerEmail,
            BookingStatus status,
            Long equipmentId,
            LocalDate startDateFrom,
            LocalDate endDateTo,
            String q,
            String sort,
            int page,
            int size
    ) {
        User owner = requireVerifiedOwnerOrClubAdmin(ownerEmail);
        if (equipmentId != null && equipmentId < 1) {
            throw new BadRequestException("equipmentId must be positive.");
        }
        validateFilterParams(startDateFrom, endDateTo, q, page, size);
        Sort resolvedSort = resolveSort(sort);

        Specification<Booking> spec = buildScopedSpecification(
                null,
                owner.getId(),
                equipmentId,
                status,
                startDateFrom,
                endDateTo,
                q,
                true
        );

        Page<Booking> result = bookingRepository.findAll(spec, PageRequest.of(page, size, resolvedSort));
        return toBookingPageResponse(result, page, size);
    }

    @Transactional(readOnly = true)
    public OwnerBookingSummaryResponse getOwnerBookingSummary(String ownerEmail) {
        User owner = requireVerifiedOwnerOrClubAdmin(ownerEmail);
        Map<BookingStatus, Long> counts = new EnumMap<>(BookingStatus.class);
        Map<BookingStatus, BigDecimal> totals = new EnumMap<>(BookingStatus.class);
        for (BookingStatus s : BookingStatus.values()) {
            counts.put(s, 0L);
            totals.put(s, BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP));
        }

        for (Object[] row : bookingRepository.summarizeByOwnerId(owner.getId())) {
            BookingStatus st = (BookingStatus) row[0];
            long count = ((Number) row[1]).longValue();
            BigDecimal sum;
            if (row[2] instanceof BigDecimal bd) {
                sum = bd.setScale(2, RoundingMode.HALF_UP);
            } else if (row[2] instanceof Number n) {
                sum = BigDecimal.valueOf(n.doubleValue()).setScale(2, RoundingMode.HALF_UP);
            } else {
                sum = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
            }
            counts.put(st, count);
            totals.put(st, sum);
        }

        long totalBookings = counts.values().stream().mapToLong(Long::longValue).sum();
        BigDecimal pendingEstimatedTotal = totals.get(BookingStatus.PENDING);
        BigDecimal activeCommittedTotal = totals.get(BookingStatus.CONFIRMED)
                .add(totals.get(BookingStatus.ISSUED));
        long capacityConflictCount = detectUpcomingOwnerConflicts(owner.getId()).size();

        return new OwnerBookingSummaryResponse(
                totalBookings,
                counts.get(BookingStatus.PENDING),
                counts.get(BookingStatus.CONFIRMED),
                counts.get(BookingStatus.ISSUED),
                counts.get(BookingStatus.RETURNED),
                counts.get(BookingStatus.CANCELLED),
                counts.get(BookingStatus.REJECTED),
                counts.get(BookingStatus.EXPIRED),
                pendingEstimatedTotal,
                activeCommittedTotal,
                capacityConflictCount
        );
    }

    private List<BookingConflictView> detectUpcomingOwnerConflicts(Long ownerId) {
        LocalDate today = availabilityService.currentBusinessDate();
        List<Booking> upcoming = bookingRepository.findUpcomingConfirmedByOwnerId(ownerId, today);
        if (upcoming.isEmpty()) {
            return List.of();
        }
        Map<Long, List<Booking>> byEquipment = upcoming.stream()
                .collect(Collectors.groupingBy(b -> b.getEquipment().getId()));
        List<BookingConflictView> conflicts = new ArrayList<>();

        for (Map.Entry<Long, List<Booking>> entry : byEquipment.entrySet()) {
            Long eqId = entry.getKey();
            List<Booking> confirmedList = entry.getValue();
            EquipmentListing listing = confirmedList.get(0).getEquipment();
            EquipmentInventory inv = inventoryRepository.findById(eqId).orElse(null);
            int workingCapacity = resolveWorkingCapacity(listing, inv);

            LocalDate minStart = confirmedList.stream().map(Booking::getStartDate).min(LocalDate::compareTo).orElse(today);
            LocalDate maxEnd = confirmedList.stream().map(Booking::getEndDate).max(LocalDate::compareTo).orElse(today.plusDays(1));
            List<Booking> relevantCommitments = bookingRepository.findRelevantCapacityBookings(
                    eqId, CAPACITY_STATUSES, minStart, maxEnd, today);
            List<AvailabilityCalculator.IntervalDemand> demands = relevantCommitments.stream()
                    .map(b -> new AvailabilityCalculator.IntervalDemand(
                            b.getStartDate(), b.getEndDate(), b.getRequestedQuantity(), b.getStatus()))
                    .toList();

            for (Booking b : confirmedList) {
                int peakCommitted = AvailabilityCalculator
                        .computePeakDemand(demands, b.getStartDate(), b.getEndDate(), today)
                        .peakConcurrent();
                int untrackedIssued = 0;
                if (inv != null) {
                    long issuedInBookings = bookingRepository.sumIssuedQuantityByEquipmentId(eqId);
                    untrackedIssued = (int) Math.max(0L, inv.getIssuedQuantity() - issuedInBookings);
                }
                int effectiveCapacity = Math.max(0, workingCapacity - untrackedIssued);
                int shortfall = peakCommitted - effectiveCapacity;
                if (shortfall > 0) {
                    conflicts.add(new BookingConflictView(
                            b.getId(),
                            b.getBookingReference(),
                            eqId,
                            listing.getName(),
                            b.getStudent().getId(),
                            b.getStudent().getFullName(),
                            b.getStartDate(),
                            b.getEndDate(),
                            b.getRequestedQuantity(),
                            effectiveCapacity,
                            peakCommitted,
                            shortfall,
                            b.getStatus()
                    ));
                }
            }
        }
        return conflicts;
    }

    private int resolveWorkingCapacity(EquipmentListing listing, EquipmentInventory inv) {
        if (inv != null) {
            return inv.getAvailableQuantity() + inv.getReservedQuantity() + inv.getIssuedQuantity();
        }
        return listing.getQuantity();
    }

    private void checkExpectedVersion(Booking booking, Long expectedVersion, String action) {
        if (expectedVersion != null && booking.getVersion() != expectedVersion) {
            throw new DuplicateResourceException(
                    "Booking was modified concurrently. Reload before " + action + "."
            );
        }
    }

    private boolean isPendingExpired(Booking booking, Instant now) {
        if (booking.getExpiresAt() != null) {
            return !booking.getExpiresAt().isAfter(now);
        }
        Instant fallbackDeadline = booking.getRequestedAt().plus(pendingExpiryDuration);
        return !fallbackDeadline.isAfter(now);
    }

    private User requireEligibleStudent(String email) {
        User user = userService.getUserByEmail(email);
        if (user.getRole() != Role.STUDENT) {
            throw new ForbiddenOperationException("Only student accounts can submit or manage student bookings.");
        }
        if (user.getAccountStatus() != AccountStatus.ACTIVE) {
            throw new ForbiddenOperationException("Your account is suspended and cannot create or access bookings.");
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

    private EquipmentListing lockListingForBooking(Long equipmentId) {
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

    private void validateBookableListing(EquipmentListing listing, User student) {
        User owner = listing.getOwner();
        if (owner.getId().equals(student.getId())) {
            throw new BadRequestException("Owners cannot book their own equipment.");
        }
        if (listing.getStatus() != EquipmentListing.Status.ACTIVE) {
            throw new BadRequestException("Equipment listing is currently inactive and cannot be booked.");
        }
        if (!owner.requiresAdminVerification() || !owner.isPrivilegedAccessUnlocked()) {
            throw new BadRequestException("Equipment owner is not currently active and verified for rentals.");
        }
    }

    private BookingResponse authorizeAndMapDetail(Booking booking, User viewer) {
        boolean isStudentOwner = booking.getStudent().getId().equals(viewer.getId());
        boolean isEquipmentOwner = booking.getOwner().getId().equals(viewer.getId());
        if (!isStudentOwner && !isEquipmentOwner) {
            throw bookingNotFound();
        }
        if (viewer.getAccountStatus() != AccountStatus.ACTIVE) {
            throw new ForbiddenOperationException("Your account is suspended and cannot access bookings.");
        }
        if (isEquipmentOwner && !viewer.isPrivilegedAccessUnlocked()) {
            throw new ForbiddenOperationException("Account verification required before accessing owner bookings.");
        }
        List<BookingItem> items = bookingItemRepository.findByBookingIdOrderByIdAsc(booking.getId());
        int shortfall = computeConfirmedShortfall(booking);
        return BookingResponse.from(booking, items, shortfall > 0, shortfall);
    }

    private int computeConfirmedShortfall(Booking booking) {
        if (booking.getStatus() != BookingStatus.CONFIRMED) {
            return 0;
        }
        LocalDate today = availabilityService.currentBusinessDate();
        if (!booking.getEndDate().isAfter(today)) {
            return 0;
        }
        LocalDate effectiveStart = booking.getStartDate().isBefore(today) ? today : booking.getStartDate();
        AvailabilityResponse avail = availabilityService.computeAvailability(
                booking.getEquipment(), effectiveStart, booking.getEndDate(), 1, today);
        int effectiveCapacity = Math.max(0, avail.workingCapacity() - avail.untrackedIssuedQuantity());
        return Math.max(0, avail.peakConcurrentReservedQuantity() - effectiveCapacity);
    }

    private BookingPageResponse toBookingPageResponse(Page<Booking> pageResult, int page, int size) {
        List<Booking> bookings = pageResult.getContent();
        if (bookings.isEmpty()) {
            return new BookingPageResponse(List.of(), page, size, pageResult.getTotalPages(), pageResult.getTotalElements());
        }
        List<Long> bookingIds = bookings.stream().map(Booking::getId).toList();
        Map<Long, List<BookingItem>> itemsByBookingId = bookingItemRepository
                .findByBookingIdInOrderByBookingIdAscIdAsc(bookingIds)
                .stream()
                .collect(Collectors.groupingBy(item -> item.getBooking().getId()));

        Map<Long, Integer> shortfalls = new HashMap<>();
        for (Booking b : bookings) {
            if (b.getStatus() == BookingStatus.CONFIRMED) {
                int s = computeConfirmedShortfall(b);
                if (s > 0) {
                    shortfalls.put(b.getId(), s);
                }
            }
        }

        List<BookingResponse> mapped = bookings.stream()
                .map(b -> {
                    int s = shortfalls.getOrDefault(b.getId(), 0);
                    return BookingResponse.from(b, itemsByBookingId.getOrDefault(b.getId(), List.of()), s > 0, s);
                })
                .toList();
        return new BookingPageResponse(mapped, page, size, pageResult.getTotalPages(), pageResult.getTotalElements());
    }

    private Specification<Booking> buildScopedSpecification(
            Long studentId,
            Long ownerId,
            Long equipmentId,
            BookingStatus status,
            LocalDate startDateFrom,
            LocalDate endDateTo,
            String q,
            boolean includeStudentNameInSearch
    ) {
        return (root, query, cb) -> {
            List<Predicate> filters = new ArrayList<>();
            if (studentId != null) {
                filters.add(cb.equal(root.get("student").get("id"), studentId));
            }
            if (ownerId != null) {
                filters.add(cb.equal(root.get("owner").get("id"), ownerId));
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
            String search = trimToNull(q);
            if (search != null) {
                String pattern = likePattern(search);
                Predicate byRef = cb.like(cb.lower(root.get("bookingReference")), pattern, '!');
                Predicate byEquipment = cb.like(cb.lower(root.get("equipment").get("name")), pattern, '!');
                if (includeStudentNameInSearch) {
                    Predicate byStudent = cb.like(cb.lower(root.get("student").get("fullName")), pattern, '!');
                    filters.add(cb.or(byRef, byEquipment, byStudent));
                } else {
                    filters.add(cb.or(byRef, byEquipment));
                }
            }
            return cb.and(filters.toArray(Predicate[]::new));
        };
    }

    private void validateFilterParams(LocalDate startDateFrom, LocalDate endDateTo, String q, int page, int size) {
        if (startDateFrom != null && endDateTo != null && startDateFrom.isAfter(endDateTo)) {
            throw new BadRequestException("startDateFrom cannot be after endDateTo.");
        }
        if (q != null && q.length() > MAX_SEARCH_LENGTH) {
            throw new BadRequestException("Search query cannot exceed " + MAX_SEARCH_LENGTH + " characters.");
        }
        if (page < 0 || size < 1 || size > MAX_PAGE_SIZE || (long) page * size > Integer.MAX_VALUE) {
            throw new BadRequestException("Invalid page or size parameter.");
        }
    }

    private Sort resolveSort(String sort) {
        String key = sort == null || sort.isBlank() ? "newest" : sort.strip();
        return switch (key) {
            case "newest" -> Sort.by(Sort.Order.desc("requestedAt"), Sort.Order.desc("id"));
            case "startDateAsc" -> Sort.by(Sort.Order.asc("startDate"), Sort.Order.asc("id"));
            case "startDateDesc" -> Sort.by(Sort.Order.desc("startDate"), Sort.Order.desc("id"));
            default -> throw new BadRequestException(
                    "Unsupported sort parameter. Allowed values: newest, startDateAsc, startDateDesc."
            );
        };
    }

    private String generateUniqueReference(LocalDate businessDate) {
        String prefix = "PP-" + businessDate.format(REF_DATE_FORMAT) + "-";
        for (int attempt = 0; attempt < 8; attempt++) {
            StringBuilder suffix = new StringBuilder(8);
            for (int i = 0; i < 8; i++) {
                suffix.append(REF_ALPHABET[SECURE_RANDOM.nextInt(REF_ALPHABET.length)]);
            }
            String candidate = prefix + suffix;
            if (!bookingRepository.existsByBookingReference(candidate)) {
                return candidate;
            }
        }
        throw new IllegalStateException("Unable to allocate unique booking reference.");
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.strip();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String likePattern(String term) {
        return "%" + term.toLowerCase(Locale.ROOT)
                .replace("!", "!!")
                .replace("%", "!%")
                .replace("_", "!_") + "%";
    }

    private static ResourceNotFoundException bookingNotFound() {
        return new ResourceNotFoundException("Booking not found.");
    }
}

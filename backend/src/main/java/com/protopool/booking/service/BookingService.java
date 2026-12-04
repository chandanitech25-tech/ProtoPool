package com.protopool.booking.service;

import com.protopool.booking.dto.BookingDtos.AvailabilityResponse;
import com.protopool.booking.dto.BookingDtos.BookingPageResponse;
import com.protopool.booking.dto.BookingDtos.BookingResponse;
import com.protopool.booking.dto.BookingDtos.CreateBookingRequest;
import com.protopool.booking.dto.BookingDtos.OwnerBookingSummaryResponse;
import com.protopool.booking.dto.BookingDtos.RentalQuoteResponse;
import com.protopool.booking.model.Booking;
import com.protopool.booking.model.BookingItem;
import com.protopool.booking.model.BookingStatus;
import com.protopool.booking.repository.BookingItemRepository;
import com.protopool.booking.repository.BookingRepository;
import com.protopool.common.exception.BadRequestException;
import com.protopool.common.exception.DuplicateResourceException;
import com.protopool.common.exception.ForbiddenOperationException;
import com.protopool.common.exception.ResourceNotFoundException;
import com.protopool.equipment.EquipmentListing;
import com.protopool.user.model.AccountStatus;
import com.protopool.user.model.Role;
import com.protopool.user.model.User;
import com.protopool.user.service.UserService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.security.SecureRandom;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Core rental booking creation and retrieval service for students and verified equipment owners.
 * Phase 5B handles PENDING booking submission, server-side monetary snapshots, duplicate prevention,
 * and isolated retrieval queries while keeping physical EquipmentInventory unchanged.
 */
@Service
public class BookingService {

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

    private final BookingRepository bookingRepository;
    private final BookingItemRepository bookingItemRepository;
    private final BookingAvailabilityService availabilityService;
    private final RentalQuotationService quotationService;
    private final UserService userService;
    private final EntityManager entityManager;

    public BookingService(
            BookingRepository bookingRepository,
            BookingItemRepository bookingItemRepository,
            BookingAvailabilityService availabilityService,
            RentalQuotationService quotationService,
            UserService userService,
            EntityManager entityManager
    ) {
        this.bookingRepository = bookingRepository;
        this.bookingItemRepository = bookingItemRepository;
        this.availabilityService = availabilityService;
        this.quotationService = quotationService;
        this.userService = userService;
        this.entityManager = entityManager;
    }

    @Transactional
    public BookingResponse createBooking(String studentEmail, CreateBookingRequest request) {
        User student = requireEligibleStudent(studentEmail);
        LocalDate today = availabilityService.currentBusinessDate();
        int rentalDays = availabilityService.validateWindowAndQuantity(
                request.startDate(),
                request.endDate(),
                request.requestedQuantity(),
                today
        );

        // Canonical lock order: EquipmentListing -> EquipmentInventory -> EquipmentAsset -> MaintenanceRecord -> Booking
        EquipmentListing listing = lockListingForBooking(request.equipmentId());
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

        Booking savedBooking = bookingRepository.save(booking);

        BookingItem item = new BookingItem();
        item.setBooking(savedBooking);
        item.setEquipment(listing);
        item.setQuantity(request.requestedQuantity());
        item.setDailyRateSnapshot(quote.dailyRate());
        item.setDepositSnapshot(quote.refundableDeposit());
        item.setLineSubtotal(quote.rentalSubtotal());

        BookingItem savedItem = bookingItemRepository.save(item);
        return BookingResponse.from(savedBooking, List.of(savedItem));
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
                activeCommittedTotal
        );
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
        return BookingResponse.from(booking, items);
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

        List<BookingResponse> mapped = bookings.stream()
                .map(b -> BookingResponse.from(b, itemsByBookingId.getOrDefault(b.getId(), List.of())))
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

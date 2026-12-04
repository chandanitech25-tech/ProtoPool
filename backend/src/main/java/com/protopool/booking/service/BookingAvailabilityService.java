package com.protopool.booking.service;

import com.protopool.booking.dto.BookingDtos.AvailabilityResponse;
import com.protopool.booking.model.Booking;
import com.protopool.booking.model.BookingStatus;
import com.protopool.booking.repository.BookingRepository;
import com.protopool.booking.service.AvailabilityCalculator.IntervalDemand;
import com.protopool.booking.service.AvailabilityCalculator.SweepResult;
import com.protopool.common.exception.BadRequestException;
import com.protopool.equipment.EquipmentListing;
import com.protopool.equipment.EquipmentService;
import com.protopool.inventory.model.EquipmentInventory;
import com.protopool.inventory.repository.EquipmentInventoryRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;

/**
 * Authoritative read-only date-based availability service.
 * Combines physical healthy capacity from EquipmentInventory (excluding damaged, maintenance, retired)
 * with an O(n log n) sweep-line peak concurrent booking calculation over CONFIRMED and ISSUED bookings.
 */
@Service
@Transactional(readOnly = true)
public class BookingAvailabilityService {

    private static final int MAX_RENTAL_DAYS = 365;
    private static final List<BookingStatus> CAPACITY_STATUSES =
            List.of(BookingStatus.CONFIRMED, BookingStatus.ISSUED);

    private final EquipmentService equipmentService;
    private final EquipmentInventoryRepository inventoryRepository;
    private final BookingRepository bookingRepository;
    private final ZoneId businessZone;
    private final Clock clock;

    @Autowired
    public BookingAvailabilityService(
            EquipmentService equipmentService,
            EquipmentInventoryRepository inventoryRepository,
            BookingRepository bookingRepository,
            @Value("${protopool.booking.timezone:Asia/Kolkata}") String timezoneId,
            Clock clock
    ) {
        this(
                equipmentService,
                inventoryRepository,
                bookingRepository,
                ZoneId.of(timezoneId),
                clock
        );
    }

    BookingAvailabilityService(
            EquipmentService equipmentService,
            EquipmentInventoryRepository inventoryRepository,
            BookingRepository bookingRepository,
            ZoneId businessZone,
            Clock clock
    ) {
        this.equipmentService = equipmentService;
        this.inventoryRepository = inventoryRepository;
        this.bookingRepository = bookingRepository;
        this.businessZone = businessZone;
        this.clock = clock;
    }

    public LocalDate currentBusinessDate() {
        return LocalDate.now(clock.withZone(businessZone));
    }

    public java.time.Instant currentInstant() {
        return clock.instant();
    }

    public AvailabilityResponse checkAvailability(
            Long equipmentId,
            LocalDate startDate,
            LocalDate endDate,
            int requestedQuantity,
            String viewerEmail
    ) {
        LocalDate today = currentBusinessDate();
        validateWindowAndQuantity(startDate, endDate, requestedQuantity, today);
        EquipmentListing listing = equipmentService.findVisibleListing(equipmentId, viewerEmail);
        return computeAvailability(listing, startDate, endDate, requestedQuantity, today);
    }

    public AvailabilityResponse computeAvailability(
            EquipmentListing listing,
            LocalDate startDate,
            LocalDate endDate,
            int requestedQuantity,
            LocalDate today
    ) {
        int rentalDays = validateWindowAndQuantity(startDate, endDate, requestedQuantity, today);
        Long equipmentId = listing.getId();
        EquipmentInventory inv = inventoryRepository.findById(equipmentId).orElse(null);

        int workingCapacity;
        int damagedQty = 0;
        int maintenanceQty = 0;
        int retiredQty = 0;
        int untrackedIssuedQty = 0;

        if (inv != null) {
            workingCapacity = inv.getAvailableQuantity() + inv.getReservedQuantity() + inv.getIssuedQuantity();
            damagedQty = inv.getDamagedQuantity();
            maintenanceQty = inv.getMaintenanceQuantity();
            retiredQty = inv.getRetiredQuantity();
            long issuedInBookings = bookingRepository.sumIssuedQuantityByEquipmentId(equipmentId);
            untrackedIssuedQty = (int) Math.max(0L, inv.getIssuedQuantity() - issuedInBookings);
        } else {
            workingCapacity = listing.getQuantity();
        }

        List<Booking> relevantBookings = bookingRepository.findRelevantCapacityBookings(
                equipmentId, CAPACITY_STATUSES, startDate, endDate, today);

        List<IntervalDemand> demands = relevantBookings.stream()
                .map(b -> new IntervalDemand(b.getStartDate(), b.getEndDate(), b.getRequestedQuantity(), b.getStatus()))
                .toList();

        SweepResult sweep = AvailabilityCalculator.computePeakDemand(demands, startDate, endDate, today);
        int effectiveCapacity = Math.max(0, workingCapacity - untrackedIssuedQty);
        int availableForPeriod = Math.max(0, effectiveCapacity - sweep.peakConcurrent());
        boolean fulfillable = availableForPeriod >= requestedQuantity;

        return new AvailabilityResponse(
                listing.getId(),
                listing.getName(),
                businessZone.getId(),
                startDate,
                endDate,
                rentalDays,
                requestedQuantity,
                workingCapacity,
                damagedQty,
                maintenanceQty,
                retiredQty,
                sweep.peakConcurrent(),
                sweep.overdueIssuedQuantity(),
                untrackedIssuedQty,
                availableForPeriod,
                fulfillable,
                sweep.confirmedOverlappingCount(),
                sweep.issuedOverlappingCount()
        );
    }

    public int validateWindowAndQuantity(LocalDate startDate, LocalDate endDate, int quantity, LocalDate today) {
        if (startDate == null || endDate == null) {
            throw new BadRequestException("Both startDate and endDate are required.");
        }
        if (startDate.isBefore(today)) {
            throw new BadRequestException("Rental startDate cannot be in the past (" + today + ").");
        }
        if (!endDate.isAfter(startDate)) {
            throw new BadRequestException("Rental endDate must be strictly after startDate (minimum 1 rental day).");
        }
        long days = ChronoUnit.DAYS.between(startDate, endDate);
        if (days > MAX_RENTAL_DAYS) {
            throw new BadRequestException("Rental duration cannot exceed " + MAX_RENTAL_DAYS + " days.");
        }
        if (quantity < 1) {
            throw new BadRequestException("Requested quantity must be at least 1.");
        }
        return (int) days;
    }

    public ZoneId getBusinessZone() {
        return businessZone;
    }
}

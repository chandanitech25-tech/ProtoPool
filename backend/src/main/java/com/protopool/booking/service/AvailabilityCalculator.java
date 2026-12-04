package com.protopool.booking.service;

import com.protopool.booking.model.BookingStatus;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * Pure sweep-line interval demand calculator.
 * Time complexity: O(n log n) for sorting 2n events; Space complexity: O(n).
 */
public final class AvailabilityCalculator {

    private AvailabilityCalculator() {
    }

    /**
     * Start-inclusive, end-exclusive interval overlap check:
     * [aStart, aEnd) overlaps [bStart, bEnd) iff aStart < bEnd && bStart < aEnd.
     * Back-to-back intervals (e.g., [10, 13) and [13, 15)) do NOT overlap.
     */
    public static boolean intervalsOverlap(LocalDate aStart, LocalDate aEnd, LocalDate bStart, LocalDate bEnd) {
        return aStart.isBefore(bEnd) && bStart.isBefore(aEnd);
    }

    public static SweepResult computePeakDemand(
            List<IntervalDemand> bookings,
            LocalDate reqStart,
            LocalDate reqEnd,
            LocalDate today
    ) {
        Objects.requireNonNull(reqStart, "Requested startDate is required");
        Objects.requireNonNull(reqEnd, "Requested endDate is required");
        Objects.requireNonNull(today, "Business today date is required");
        if (!reqEnd.isAfter(reqStart)) {
            throw new IllegalArgumentException("endDate must be strictly after startDate");
        }
        if (bookings == null || bookings.isEmpty()) {
            return new SweepResult(0, 0, 0, 0);
        }

        List<SweepEvent> events = new ArrayList<>(bookings.size() * 2);
        int confirmedCount = 0;
        int issuedCount = 0;
        int overdueIssuedQty = 0;

        for (IntervalDemand item : bookings) {
            if (item == null || item.status() == null || !item.status().consumesBookingCapacity() || item.quantity() < 1) {
                continue;
            }

            boolean isOverdueIssued = item.status() == BookingStatus.ISSUED && item.endDate().isBefore(today);
            if (isOverdueIssued) {
                // Overdue unreturned hardware cannot be assumed back on any future date until RETURNED.
                overdueIssuedQty += item.quantity();
                issuedCount++;
                events.add(new SweepEvent(reqStart, item.quantity()));
                events.add(new SweepEvent(reqEnd, -item.quantity()));
                continue;
            }

            if (!intervalsOverlap(item.startDate(), item.endDate(), reqStart, reqEnd)) {
                continue;
            }

            if (item.status() == BookingStatus.CONFIRMED) {
                confirmedCount++;
            } else {
                issuedCount++;
            }

            LocalDate clippedStart = item.startDate().isBefore(reqStart) ? reqStart : item.startDate();
            LocalDate clippedEnd = item.endDate().isAfter(reqEnd) ? reqEnd : item.endDate();
            if (clippedEnd.isAfter(clippedStart)) {
                events.add(new SweepEvent(clippedStart, item.quantity()));
                events.add(new SweepEvent(clippedEnd, -item.quantity()));
            }
        }

        if (events.isEmpty()) {
            return new SweepResult(0, 0, 0, 0);
        }

        // Release events (-qty) precede acquire events (+qty) on shared boundary dates.
        events.sort(Comparator.comparing(SweepEvent::date).thenComparingInt(SweepEvent::delta));

        int current = 0;
        int peak = 0;
        for (SweepEvent event : events) {
            current += event.delta();
            if (current > peak) {
                peak = current;
            }
        }

        return new SweepResult(peak, confirmedCount, issuedCount, overdueIssuedQty);
    }

    public record IntervalDemand(LocalDate startDate, LocalDate endDate, int quantity, BookingStatus status) {
    }

    public record SweepResult(
            int peakConcurrent,
            int confirmedOverlappingCount,
            int issuedOverlappingCount,
            int overdueIssuedQuantity
    ) {
    }

    private record SweepEvent(LocalDate date, int delta) {
    }
}

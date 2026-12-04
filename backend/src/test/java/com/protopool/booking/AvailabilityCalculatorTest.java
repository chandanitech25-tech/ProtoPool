package com.protopool.booking;

import com.protopool.booking.model.BookingLifecycle;
import com.protopool.booking.model.BookingStatus;
import com.protopool.booking.service.AvailabilityCalculator;
import com.protopool.booking.service.AvailabilityCalculator.IntervalDemand;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AvailabilityCalculatorTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 4);

    @Test
    void backToBackIntervalsDoNotOverlapAndReuseFullCapacity() {
        LocalDate d10 = LocalDate.of(2026, 12, 10);
        LocalDate d13 = LocalDate.of(2026, 12, 13);
        LocalDate d16 = LocalDate.of(2026, 12, 16);

        assertThat(AvailabilityCalculator.intervalsOverlap(d10, d13, d13, d16)).isFalse();

        List<IntervalDemand> bookings = List.of(
                new IntervalDemand(d10, d13, 3, BookingStatus.CONFIRMED),
                new IntervalDemand(d13, d16, 3, BookingStatus.CONFIRMED)
        );
        // Querying [10, 16): naive sum = 6, true peak simultaneous demand = 3
        var result = AvailabilityCalculator.computePeakDemand(bookings, d10, d16, TODAY);
        assertThat(result.peakConcurrent()).isEqualTo(3);
        assertThat(result.confirmedOverlappingCount()).isEqualTo(2);
    }

    @Test
    void peakConcurrentDemandHandlesPartialFullAndMultipleOverlapsAccurately() {
        LocalDate reqStart = LocalDate.of(2026, 12, 10);
        LocalDate reqEnd = LocalDate.of(2026, 12, 20);

        List<IntervalDemand> bookings = List.of(
                // Two non-overlapping bookings of 2 units each -> contribute 2 max
                new IntervalDemand(LocalDate.of(2026, 12, 8), LocalDate.of(2026, 12, 12), 2, BookingStatus.CONFIRMED),
                new IntervalDemand(LocalDate.of(2026, 12, 15), LocalDate.of(2026, 12, 22), 2, BookingStatus.CONFIRMED),
                // Partial overlap crossing Dec 11-16 (3 units) -> overlaps first on Dec 11-12 (2+3=5!) and second on Dec 15-16 (2+3=5!)
                new IntervalDemand(LocalDate.of(2026, 12, 11), LocalDate.of(2026, 12, 16), 3, BookingStatus.CONFIRMED),
                // Full overlap inside peak [11, 12) (+1 -> peak reaches 6!)
                new IntervalDemand(LocalDate.of(2026, 12, 11), LocalDate.of(2026, 12, 12), 1, BookingStatus.ISSUED)
        );

        var result = AvailabilityCalculator.computePeakDemand(bookings, reqStart, reqEnd, TODAY);
        // Naive sum would be 8, true peak concurrent demand is 6 (on Dec 11-12)
        assertThat(result.peakConcurrent()).isEqualTo(6);
        assertThat(result.confirmedOverlappingCount()).isEqualTo(3);
        assertThat(result.issuedOverlappingCount()).isEqualTo(1);
    }

    @Test
    void pendingCancelledRejectedExpiredAndReturnedDoNotConsumeCapacity() {
        LocalDate reqStart = LocalDate.of(2026, 12, 10);
        LocalDate reqEnd = LocalDate.of(2026, 12, 14);

        List<IntervalDemand> bookings = List.of(
                new IntervalDemand(reqStart, reqEnd, 5, BookingStatus.PENDING),
                new IntervalDemand(reqStart, reqEnd, 5, BookingStatus.CANCELLED),
                new IntervalDemand(reqStart, reqEnd, 5, BookingStatus.REJECTED),
                new IntervalDemand(reqStart, reqEnd, 5, BookingStatus.EXPIRED),
                new IntervalDemand(reqStart, reqEnd, 5, BookingStatus.RETURNED)
        );

        var result = AvailabilityCalculator.computePeakDemand(bookings, reqStart, reqEnd, TODAY);
        assertThat(result.peakConcurrent()).isZero();
        assertThat(result.confirmedOverlappingCount()).isZero();
        assertThat(result.issuedOverlappingCount()).isZero();
    }

    @Test
    void overdueIssuedBookingConservativelyBlocksCapacityForFutureDates() {
        LocalDate today = LocalDate.of(2026, 12, 10);
        LocalDate futureStart = LocalDate.of(2026, 12, 15);
        LocalDate futureEnd = LocalDate.of(2026, 12, 18);

        List<IntervalDemand> bookings = List.of(
                // Ended Dec 08, which is < today (Dec 10) -> overdue!
                new IntervalDemand(LocalDate.of(2026, 12, 5), LocalDate.of(2026, 12, 8), 2, BookingStatus.ISSUED)
        );

        var result = AvailabilityCalculator.computePeakDemand(bookings, futureStart, futureEnd, today);
        assertThat(result.peakConcurrent()).isEqualTo(2);
        assertThat(result.overdueIssuedQuantity()).isEqualTo(2);
        assertThat(result.issuedOverlappingCount()).isEqualTo(1);
    }

    @Test
    void invalidSweepWindowRejectedAndLifecycleRulesEnforced() {
        assertThatThrownBy(() -> AvailabilityCalculator.computePeakDemand(
                List.of(), TODAY, TODAY, TODAY))
                .isInstanceOf(IllegalArgumentException.class);

        assertThat(BookingLifecycle.isTransitionAllowed(BookingStatus.PENDING, BookingStatus.CONFIRMED)).isTrue();
        assertThat(BookingLifecycle.isTransitionAllowed(BookingStatus.PENDING, BookingStatus.ISSUED)).isFalse();
        assertThat(BookingLifecycle.isTransitionAllowed(BookingStatus.CONFIRMED, BookingStatus.ISSUED)).isTrue();
        assertThat(BookingLifecycle.isTransitionAllowed(BookingStatus.ISSUED, BookingStatus.RETURNED)).isTrue();
        assertThat(BookingLifecycle.isTransitionAllowed(BookingStatus.ISSUED, BookingStatus.CANCELLED)).isFalse();
        assertThat(BookingLifecycle.isTransitionAllowed(BookingStatus.RETURNED, BookingStatus.CONFIRMED)).isFalse();
        assertThat(BookingLifecycle.isTransitionAllowed(BookingStatus.CANCELLED, BookingStatus.CONFIRMED)).isFalse();
    }
}

package com.protopool.booking.model;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * Authoritative booking state machine rules defining allowed lifecycle transitions.
 */
public final class BookingLifecycle {

    private static final Map<BookingStatus, Set<BookingStatus>> ALLOWED_TRANSITIONS;

    static {
        Map<BookingStatus, Set<BookingStatus>> map = new EnumMap<>(BookingStatus.class);
        map.put(BookingStatus.PENDING, EnumSet.of(
                BookingStatus.CONFIRMED,
                BookingStatus.REJECTED,
                BookingStatus.CANCELLED,
                BookingStatus.EXPIRED
        ));
        map.put(BookingStatus.CONFIRMED, EnumSet.of(
                BookingStatus.ISSUED,
                BookingStatus.CANCELLED,
                BookingStatus.EXPIRED
        ));
        map.put(BookingStatus.ISSUED, EnumSet.of(
                BookingStatus.RETURNED
        ));
        ALLOWED_TRANSITIONS = Map.copyOf(map);
    }

    private BookingLifecycle() {
    }

    public static boolean isTransitionAllowed(BookingStatus from, BookingStatus to) {
        if (from == null || to == null) {
            return false;
        }
        Set<BookingStatus> allowed = ALLOWED_TRANSITIONS.get(from);
        return allowed != null && allowed.contains(to);
    }

    public static Set<BookingStatus> allowedNextStates(BookingStatus current) {
        return ALLOWED_TRANSITIONS.getOrDefault(current, Set.of());
    }
}

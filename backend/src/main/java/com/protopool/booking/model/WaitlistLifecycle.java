package com.protopool.booking.model;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * Authoritative FIFO waitlist state machine defining legal lifecycle transitions.
 */
public final class WaitlistLifecycle {

    private static final Map<WaitlistStatus, Set<WaitlistStatus>> ALLOWED_TRANSITIONS;

    static {
        Map<WaitlistStatus, Set<WaitlistStatus>> map = new EnumMap<>(WaitlistStatus.class);
        map.put(WaitlistStatus.WAITING, EnumSet.of(
                WaitlistStatus.NOTIFIED,
                WaitlistStatus.CANCELLED,
                WaitlistStatus.EXPIRED
        ));
        map.put(WaitlistStatus.NOTIFIED, EnumSet.of(
                WaitlistStatus.CONVERTED,
                WaitlistStatus.CANCELLED,
                WaitlistStatus.EXPIRED
        ));
        ALLOWED_TRANSITIONS = Map.copyOf(map);
    }

    private WaitlistLifecycle() {
    }

    public static boolean isTransitionAllowed(WaitlistStatus from, WaitlistStatus to) {
        if (from == null || to == null) {
            return false;
        }
        Set<WaitlistStatus> allowed = ALLOWED_TRANSITIONS.get(from);
        return allowed != null && allowed.contains(to);
    }

    public static Set<WaitlistStatus> allowedNextStates(WaitlistStatus current) {
        return ALLOWED_TRANSITIONS.getOrDefault(current, Set.of());
    }
}

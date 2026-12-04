package com.protopool.booking.model;

/**
 * Lifecycle state of a student's FIFO waitlist entry.
 */
public enum WaitlistStatus {
    WAITING,
    NOTIFIED,
    CONVERTED,
    CANCELLED,
    EXPIRED;

    public boolean isTerminal() {
        return this == CONVERTED || this == CANCELLED || this == EXPIRED;
    }

    public boolean isActiveQueueEntry() {
        return this == WAITING || this == NOTIFIED;
    }
}

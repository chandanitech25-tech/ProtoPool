package com.protopool.booking.model;

/**
 * Lifecycle state of a student's FIFO waitlist entry.
 */
public enum WaitlistStatus {
    WAITING,
    NOTIFIED,
    CONVERTED,
    CANCELLED,
    EXPIRED
}

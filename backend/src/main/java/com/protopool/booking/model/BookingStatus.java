package com.protopool.booking.model;

/**
 * Lifecycle state of a ProtoPool equipment rental booking.
 */
public enum BookingStatus {
    PENDING,
    CONFIRMED,
    REJECTED,
    CANCELLED,
    EXPIRED,
    ISSUED,
    RETURNED;

    public boolean consumesBookingCapacity() {
        return this == CONFIRMED || this == ISSUED;
    }

    public boolean isTerminal() {
        return this == REJECTED || this == CANCELLED || this == EXPIRED || this == RETURNED;
    }
}

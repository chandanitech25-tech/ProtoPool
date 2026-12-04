package com.protopool.booking.service;

/**
 * Domain event published inside mutating transactions whenever equipment availability
 * may have increased (cancellation, expiry, maintenance completion, stock increase)
 * so AFTER_COMMIT listeners safely evaluate the FIFO waitlist.
 */
public record EquipmentAvailabilityChangedEvent(Long equipmentId) {
}

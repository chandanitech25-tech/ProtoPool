package com.protopool.booking.model;

/**
 * Append-only custody audit categories linking QR tokens, physical handovers, inspections, and repairs.
 */
public enum CustodyEventType {
    PICKUP_TOKEN_GENERATED,
    RETURN_TOKEN_GENERATED,
    TOKEN_VERIFIED,
    EQUIPMENT_ISSUED,
    EQUIPMENT_RETURNED,
    RETURN_INSPECTION_DAMAGED,
    MAINTENANCE_AUTO_CREATED
}

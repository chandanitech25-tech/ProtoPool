package com.protopool.inventory.model;

/**
 * Immutable audit categories for every stock or serialized asset change.
 */
public enum MovementType {
    INITIALIZE,
    STOCK_ADD,
    STOCK_ADJUST,
    ASSET_REGISTER,
    MARK_DAMAGED,
    MAINTENANCE_START,
    MAINTENANCE_COMPLETE,
    RETIRE,
    RESERVE,
    RELEASE_RESERVATION,
    ISSUE,
    RETURN
}

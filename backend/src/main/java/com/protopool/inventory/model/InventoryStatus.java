package com.protopool.inventory.model;

/**
 * Unified lifecycle states for both bulk stock counters and individual serialized assets.
 * RESERVED and ISSUED are modeled now for Phase 5+ rental booking integration.
 */
public enum InventoryStatus {
    AVAILABLE,
    RESERVED,
    ISSUED,
    DAMAGED,
    MAINTENANCE,
    RETIRED
}

package com.protopool.inventory.model;

/**
 * Defines whether a listing is tracked as bulk stock, serialized individual assets, or both.
 */
public enum TrackingMode {
    BULK,
    SERIALIZED,
    HYBRID
}

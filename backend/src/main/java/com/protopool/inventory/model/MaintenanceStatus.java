package com.protopool.inventory.model;

/**
 * Lifecycle state of an equipment maintenance request.
 */
public enum MaintenanceStatus {
    OPEN,
    IN_PROGRESS,
    COMPLETED,
    RETIRED,
    CANCELLED
}

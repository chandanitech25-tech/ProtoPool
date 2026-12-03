-- ============================================================================
-- ProtoPool Phase 4A Migration: Advanced Inventory & Maintenance Management
-- Pure SQL (no nested SOURCE commands). Additive & non-destructive.
-- Run with a MySQL administrator/DBA account; keep protopool_app DML-only.
-- ============================================================================

USE protopool;

-- 1. Authoritative per-listing stock breakdown (1:1 with equipment_listings)
CREATE TABLE IF NOT EXISTS equipment_inventory (
    equipment_id BIGINT NOT NULL PRIMARY KEY,
    available_quantity INT NOT NULL DEFAULT 0,
    reserved_quantity INT NOT NULL DEFAULT 0,
    issued_quantity INT NOT NULL DEFAULT 0,
    damaged_quantity INT NOT NULL DEFAULT 0,
    maintenance_quantity INT NOT NULL DEFAULT 0,
    retired_quantity INT NOT NULL DEFAULT 0,
    low_stock_threshold INT NOT NULL DEFAULT 1,
    tracking_mode VARCHAR(16) NOT NULL DEFAULT 'BULK',
    version BIGINT NOT NULL DEFAULT 0,
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    CONSTRAINT fk_inventory_equipment FOREIGN KEY (equipment_id) REFERENCES equipment_listings(id) ON DELETE CASCADE,
    CONSTRAINT chk_inv_available CHECK (available_quantity >= 0),
    CONSTRAINT chk_inv_reserved CHECK (reserved_quantity >= 0),
    CONSTRAINT chk_inv_issued CHECK (issued_quantity >= 0),
    CONSTRAINT chk_inv_damaged CHECK (damaged_quantity >= 0),
    CONSTRAINT chk_inv_maintenance CHECK (maintenance_quantity >= 0),
    CONSTRAINT chk_inv_retired CHECK (retired_quantity >= 0),
    CONSTRAINT chk_inv_threshold CHECK (low_stock_threshold >= 0),
    CONSTRAINT chk_inv_tracking_mode CHECK (tracking_mode IN ('BULK', 'SERIALIZED', 'HYBRID')),
    INDEX idx_inv_low_stock (available_quantity, low_stock_threshold)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 2. Individual serialized hardware assets (optional per-unit tracking)
CREATE TABLE IF NOT EXISTS equipment_assets (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    equipment_id BIGINT NOT NULL,
    asset_code VARCHAR(64) NOT NULL,
    serial_number VARCHAR(100) NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'AVAILABLE',
    condition_grade VARCHAR(8) NOT NULL DEFAULT 'GOOD',
    notes VARCHAR(500) NULL,
    version BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    CONSTRAINT uq_asset_code UNIQUE (asset_code),
    CONSTRAINT fk_asset_equipment FOREIGN KEY (equipment_id) REFERENCES equipment_listings(id) ON DELETE CASCADE,
    CONSTRAINT chk_asset_status CHECK (status IN ('AVAILABLE', 'RESERVED', 'ISSUED', 'DAMAGED', 'MAINTENANCE', 'RETIRED')),
    CONSTRAINT chk_asset_condition CHECK (condition_grade IN ('NEW', 'GOOD', 'FAIR')),
    INDEX idx_asset_equipment_status (equipment_id, status),
    INDEX idx_asset_serial (serial_number)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 3. Immutable inventory movement audit ledger
CREATE TABLE IF NOT EXISTS inventory_movements (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    equipment_id BIGINT NOT NULL,
    asset_id BIGINT NULL,
    movement_type VARCHAR(32) NOT NULL,
    previous_status VARCHAR(20) NULL,
    new_status VARCHAR(20) NOT NULL,
    quantity_delta INT NOT NULL,
    available_after INT NOT NULL,
    reason VARCHAR(400) NOT NULL,
    performed_by_user_id BIGINT NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT fk_movement_equipment FOREIGN KEY (equipment_id) REFERENCES equipment_listings(id) ON DELETE CASCADE,
    CONSTRAINT fk_movement_asset FOREIGN KEY (asset_id) REFERENCES equipment_assets(id) ON DELETE SET NULL,
    CONSTRAINT fk_movement_actor FOREIGN KEY (performed_by_user_id) REFERENCES users(id),
    CONSTRAINT chk_movement_type CHECK (movement_type IN (
        'INITIALIZE', 'STOCK_ADD', 'STOCK_ADJUST', 'ASSET_REGISTER',
        'MARK_DAMAGED', 'MAINTENANCE_START', 'MAINTENANCE_COMPLETE',
        'RETIRE', 'RESERVE', 'RELEASE_RESERVATION', 'ISSUE', 'RETURN'
    )),
    CONSTRAINT chk_movement_prev_status CHECK (previous_status IS NULL OR previous_status IN (
        'AVAILABLE', 'RESERVED', 'ISSUED', 'DAMAGED', 'MAINTENANCE', 'RETIRED'
    )),
    CONSTRAINT chk_movement_new_status CHECK (new_status IN (
        'AVAILABLE', 'RESERVED', 'ISSUED', 'DAMAGED', 'MAINTENANCE', 'RETIRED'
    )),
    CONSTRAINT chk_movement_avail_after CHECK (available_after >= 0),
    INDEX idx_movement_equipment_time (equipment_id, created_at, id),
    INDEX idx_movement_actor (performed_by_user_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 4. Equipment maintenance & repair history
CREATE TABLE IF NOT EXISTS maintenance_records (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    equipment_id BIGINT NOT NULL,
    asset_id BIGINT NULL,
    reported_by_user_id BIGINT NOT NULL,
    completed_by_user_id BIGINT NULL,
    quantity INT NOT NULL DEFAULT 1,
    source_status VARCHAR(20) NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'OPEN',
    issue_description VARCHAR(1000) NOT NULL,
    resolution_notes VARCHAR(1000) NULL,
    maintenance_cost DECIMAL(12, 2) NULL,
    version BIGINT NOT NULL DEFAULT 0,
    reported_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    started_at TIMESTAMP(6) NULL,
    completed_at TIMESTAMP(6) NULL,
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    CONSTRAINT fk_maint_equipment FOREIGN KEY (equipment_id) REFERENCES equipment_listings(id) ON DELETE CASCADE,
    CONSTRAINT fk_maint_asset FOREIGN KEY (asset_id) REFERENCES equipment_assets(id) ON DELETE SET NULL,
    CONSTRAINT fk_maint_reporter FOREIGN KEY (reported_by_user_id) REFERENCES users(id),
    CONSTRAINT fk_maint_completer FOREIGN KEY (completed_by_user_id) REFERENCES users(id) ON DELETE SET NULL,
    CONSTRAINT chk_maint_qty CHECK (quantity > 0),
    CONSTRAINT chk_maint_source CHECK (source_status IN ('AVAILABLE', 'DAMAGED')),
    CONSTRAINT chk_maint_status CHECK (status IN ('OPEN', 'IN_PROGRESS', 'COMPLETED', 'RETIRED', 'CANCELLED')),
    CONSTRAINT chk_maint_cost CHECK (maintenance_cost IS NULL OR maintenance_cost >= 0),
    INDEX idx_maint_equipment_status (equipment_id, status, reported_at),
    INDEX idx_maint_status (status, reported_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 5. Idempotent backfill for any existing equipment_listings without deleting or altering records
INSERT INTO equipment_inventory (
    equipment_id,
    available_quantity,
    reserved_quantity,
    issued_quantity,
    damaged_quantity,
    maintenance_quantity,
    retired_quantity,
    low_stock_threshold,
    tracking_mode,
    version,
    updated_at
)
SELECT
    el.id,
    el.quantity,
    0,
    0,
    0,
    0,
    0,
    1,
    'BULK',
    0,
    el.updated_at
FROM equipment_listings el
WHERE NOT EXISTS (
    SELECT 1 FROM equipment_inventory ei WHERE ei.equipment_id = el.id
);

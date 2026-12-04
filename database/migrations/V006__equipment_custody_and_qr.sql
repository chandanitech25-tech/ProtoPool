-- ============================================================================
-- ProtoPool Phase 5G Migration: QR Handover Tokens, Asset Assignments,
-- Return Condition Inspections & Immutable Equipment Custody Audit Trail
-- Pure SQL (no nested SOURCE commands). Additive & non-destructive.
-- Run manually with a MySQL administrator/DBA account; keep protopool_app DML-only.
-- ============================================================================

USE protopool;

-- 1. Single-use cryptographic pickup/return QR verification tokens (hashed at rest)
CREATE TABLE IF NOT EXISTS booking_handover_tokens (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    booking_id BIGINT NOT NULL,
    generated_for_user_id BIGINT NOT NULL,
    purpose VARCHAR(16) NOT NULL,
    token_hash VARCHAR(64) NOT NULL,
    token_hint VARCHAR(24) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    issued_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    expires_at TIMESTAMP(6) NOT NULL,
    consumed_at TIMESTAMP(6) NULL,
    consumed_by_user_id BIGINT NULL,
    revoked_at TIMESTAMP(6) NULL,
    version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT uq_handover_token_hash UNIQUE (token_hash),
    CONSTRAINT fk_bht_booking FOREIGN KEY (booking_id) REFERENCES bookings(id) ON DELETE CASCADE,
    CONSTRAINT fk_bht_student FOREIGN KEY (generated_for_user_id) REFERENCES users(id),
    CONSTRAINT fk_bht_consumer FOREIGN KEY (consumed_by_user_id) REFERENCES users(id) ON DELETE SET NULL,
    CONSTRAINT chk_bht_purpose CHECK (purpose IN ('PICKUP', 'RETURN')),
    CONSTRAINT chk_bht_status CHECK (status IN ('ACTIVE', 'CONSUMED', 'REVOKED', 'EXPIRED')),
    INDEX idx_bht_booking_purpose_status (booking_id, purpose, status),
    INDEX idx_bht_expiry (status, expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 2. Per-unit serialized hardware asset custody links for ISSUED/RETURNED bookings
CREATE TABLE IF NOT EXISTS booking_asset_assignments (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    booking_id BIGINT NOT NULL,
    equipment_id BIGINT NOT NULL,
    asset_id BIGINT NOT NULL,
    assigned_by_user_id BIGINT NOT NULL,
    assigned_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    returned_at TIMESTAMP(6) NULL,
    return_status VARCHAR(20) NULL,
    return_condition VARCHAR(16) NULL,
    inspection_notes VARCHAR(500) NULL,
    version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT uq_baa_booking_asset UNIQUE (booking_id, asset_id),
    CONSTRAINT fk_baa_booking FOREIGN KEY (booking_id) REFERENCES bookings(id) ON DELETE CASCADE,
    CONSTRAINT fk_baa_equipment FOREIGN KEY (equipment_id) REFERENCES equipment_listings(id),
    CONSTRAINT fk_baa_asset FOREIGN KEY (asset_id) REFERENCES equipment_assets(id),
    CONSTRAINT fk_baa_actor FOREIGN KEY (assigned_by_user_id) REFERENCES users(id),
    CONSTRAINT chk_baa_return_status CHECK (return_status IS NULL OR return_status IN ('AVAILABLE', 'DAMAGED', 'MAINTENANCE')),
    CONSTRAINT chk_baa_return_condition CHECK (return_condition IS NULL OR return_condition IN ('NEW', 'GOOD', 'FAIR', 'DAMAGED')),
    INDEX idx_baa_asset_active (asset_id, returned_at),
    INDEX idx_baa_booking (booking_id, returned_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 3. Mandatory return inspection record (1:1 unique booking_id prevents duplicate returns)
CREATE TABLE IF NOT EXISTS booking_return_inspections (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    booking_id BIGINT NOT NULL,
    equipment_id BIGINT NOT NULL,
    inspected_by_user_id BIGINT NOT NULL,
    returned_quantity INT NOT NULL,
    good_quantity INT NOT NULL DEFAULT 0,
    damaged_quantity INT NOT NULL DEFAULT 0,
    maintenance_quantity INT NOT NULL DEFAULT 0,
    overall_condition VARCHAR(20) NOT NULL,
    target_inventory_status VARCHAR(20) NOT NULL,
    inspection_notes VARCHAR(1000) NOT NULL,
    damage_details VARCHAR(1000) NULL,
    maintenance_record_id BIGINT NULL,
    inspected_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT uq_bri_booking UNIQUE (booking_id),
    CONSTRAINT fk_bri_booking FOREIGN KEY (booking_id) REFERENCES bookings(id) ON DELETE CASCADE,
    CONSTRAINT fk_bri_equipment FOREIGN KEY (equipment_id) REFERENCES equipment_listings(id),
    CONSTRAINT fk_bri_inspector FOREIGN KEY (inspected_by_user_id) REFERENCES users(id),
    CONSTRAINT fk_bri_maintenance FOREIGN KEY (maintenance_record_id) REFERENCES maintenance_records(id) ON DELETE SET NULL,
    CONSTRAINT chk_bri_quantities CHECK (
        returned_quantity > 0
        AND good_quantity >= 0
        AND damaged_quantity >= 0
        AND maintenance_quantity >= 0
        AND (good_quantity + damaged_quantity + maintenance_quantity) = returned_quantity
    ),
    CONSTRAINT chk_bri_condition CHECK (overall_condition IN ('GOOD', 'FAIR', 'DAMAGED', 'PARTIAL_DAMAGE')),
    CONSTRAINT chk_bri_target_status CHECK (target_inventory_status IN ('AVAILABLE', 'DAMAGED', 'MAINTENANCE')),
    INDEX idx_bri_equipment_time (equipment_id, inspected_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 4. Append-only equipment custody & QR handover audit trail
CREATE TABLE IF NOT EXISTS equipment_custody_events (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    booking_id BIGINT NOT NULL,
    equipment_id BIGINT NOT NULL,
    actor_user_id BIGINT NOT NULL,
    event_type VARCHAR(32) NOT NULL,
    previous_booking_status VARCHAR(20) NULL,
    new_booking_status VARCHAR(20) NULL,
    quantity INT NOT NULL DEFAULT 0,
    details VARCHAR(1000) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT fk_ece_booking FOREIGN KEY (booking_id) REFERENCES bookings(id) ON DELETE CASCADE,
    CONSTRAINT fk_ece_equipment FOREIGN KEY (equipment_id) REFERENCES equipment_listings(id),
    CONSTRAINT fk_ece_actor FOREIGN KEY (actor_user_id) REFERENCES users(id),
    CONSTRAINT chk_ece_event_type CHECK (event_type IN (
        'PICKUP_TOKEN_GENERATED',
        'RETURN_TOKEN_GENERATED',
        'TOKEN_VERIFIED',
        'EQUIPMENT_ISSUED',
        'EQUIPMENT_RETURNED',
        'RETURN_INSPECTION_DAMAGED',
        'MAINTENANCE_AUTO_CREATED'
    )),
    INDEX idx_ece_booking_time (booking_id, created_at, id),
    INDEX idx_ece_equipment_time (equipment_id, created_at, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

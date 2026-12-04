-- ============================================================================
-- ProtoPool Phase 5A Migration: Rental Booking, Booking Items & Waitlist Foundation
-- Pure SQL (no nested SOURCE commands). Additive & non-destructive.
-- Run manually with a MySQL administrator/DBA account; keep protopool_app DML-only.
-- ============================================================================

USE protopool;

-- 1. Rental booking requests and confirmed/issued lifecycle state
CREATE TABLE IF NOT EXISTS bookings (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    booking_reference VARCHAR(32) NOT NULL,
    student_id BIGINT NOT NULL,
    owner_id BIGINT NOT NULL,
    equipment_id BIGINT NOT NULL,
    requested_quantity INT NOT NULL DEFAULT 1,
    start_date DATE NOT NULL,
    end_date DATE NOT NULL,
    rental_days INT NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'PENDING',
    daily_rate_snapshot DECIMAL(12, 2) NOT NULL,
    rental_subtotal DECIMAL(12, 2) NOT NULL,
    refundable_deposit_snapshot DECIMAL(12, 2) NOT NULL DEFAULT 0.00,
    total_estimated_amount DECIMAL(12, 2) NOT NULL,
    purpose_notes VARCHAR(600) NULL,
    cancellation_reason VARCHAR(500) NULL,
    requested_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    approved_at TIMESTAMP(6) NULL,
    expires_at TIMESTAMP(6) NULL,
    issued_at TIMESTAMP(6) NULL,
    returned_at TIMESTAMP(6) NULL,
    version BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    CONSTRAINT uq_booking_reference UNIQUE (booking_reference),
    CONSTRAINT fk_booking_student FOREIGN KEY (student_id) REFERENCES users(id),
    CONSTRAINT fk_booking_owner FOREIGN KEY (owner_id) REFERENCES users(id),
    CONSTRAINT fk_booking_equipment FOREIGN KEY (equipment_id) REFERENCES equipment_listings(id),
    CONSTRAINT chk_booking_qty CHECK (requested_quantity > 0),
    CONSTRAINT chk_booking_dates CHECK (end_date > start_date),
    CONSTRAINT chk_booking_days CHECK (rental_days > 0),
    CONSTRAINT chk_booking_status CHECK (status IN (
        'PENDING', 'CONFIRMED', 'REJECTED', 'CANCELLED', 'EXPIRED', 'ISSUED', 'RETURNED'
    )),
    CONSTRAINT chk_booking_amounts CHECK (
        daily_rate_snapshot >= 0
        AND rental_subtotal >= 0
        AND refundable_deposit_snapshot >= 0
        AND total_estimated_amount >= 0
    ),
    INDEX idx_booking_avail (equipment_id, status, start_date, end_date),
    INDEX idx_booking_student (student_id, status, start_date),
    INDEX idx_booking_owner (owner_id, status, requested_at),
    INDEX idx_booking_expiry (status, expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 2. Extensible per-booking equipment line items (MVP: 1 line item per booking)
CREATE TABLE IF NOT EXISTS booking_items (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    booking_id BIGINT NOT NULL,
    equipment_id BIGINT NOT NULL,
    asset_id BIGINT NULL,
    quantity INT NOT NULL DEFAULT 1,
    daily_rate_snapshot DECIMAL(12, 2) NOT NULL,
    deposit_snapshot DECIMAL(12, 2) NOT NULL DEFAULT 0.00,
    line_subtotal DECIMAL(12, 2) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT fk_bitem_booking FOREIGN KEY (booking_id) REFERENCES bookings(id) ON DELETE CASCADE,
    CONSTRAINT fk_bitem_equipment FOREIGN KEY (equipment_id) REFERENCES equipment_listings(id),
    CONSTRAINT fk_bitem_asset FOREIGN KEY (asset_id) REFERENCES equipment_assets(id) ON DELETE SET NULL,
    CONSTRAINT chk_bitem_qty CHECK (quantity > 0),
    CONSTRAINT chk_bitem_amounts CHECK (
        daily_rate_snapshot >= 0
        AND deposit_snapshot >= 0
        AND line_subtotal >= 0
    ),
    INDEX idx_bitem_booking (booking_id),
    INDEX idx_bitem_equip (equipment_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 3. FIFO waitlist queue for future date-compatible promotion
CREATE TABLE IF NOT EXISTS waitlist_queue (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    student_id BIGINT NOT NULL,
    equipment_id BIGINT NOT NULL,
    start_date DATE NOT NULL,
    end_date DATE NOT NULL,
    requested_quantity INT NOT NULL DEFAULT 1,
    status VARCHAR(20) NOT NULL DEFAULT 'WAITING',
    joined_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    notified_at TIMESTAMP(6) NULL,
    expires_at TIMESTAMP(6) NULL,
    version BIGINT NOT NULL DEFAULT 0,
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    CONSTRAINT fk_waitlist_student FOREIGN KEY (student_id) REFERENCES users(id),
    CONSTRAINT fk_waitlist_equipment FOREIGN KEY (equipment_id) REFERENCES equipment_listings(id),
    CONSTRAINT chk_waitlist_dates CHECK (end_date > start_date),
    CONSTRAINT chk_waitlist_qty CHECK (requested_quantity > 0),
    CONSTRAINT chk_waitlist_status CHECK (status IN (
        'WAITING', 'NOTIFIED', 'CONVERTED', 'CANCELLED', 'EXPIRED'
    )),
    INDEX idx_waitlist_fifo (equipment_id, status, joined_at, id),
    INDEX idx_waitlist_student (student_id, status, joined_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

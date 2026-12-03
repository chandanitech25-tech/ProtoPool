-- Design reference only. Excluded from Phase 2 initialization.
-- 3. Equipment & Inventory Catalog (Phase 3 Blueprint)
CREATE TABLE IF NOT EXISTS equipment_items (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    owner_id BIGINT NOT NULL,
    sku_code VARCHAR(64) NOT NULL UNIQUE,
    qr_token VARCHAR(128) NOT NULL UNIQUE,
    name VARCHAR(160) NOT NULL,
    category ENUM('MICROCONTROLLER', 'SENSOR', 'ACTUATOR', 'POWER', 'LAB_INSTRUMENT', 'ROBOTICS_KIT', 'TOOL') NOT NULL,
    description TEXT NULL,
    daily_rate DECIMAL(10, 2) NOT NULL DEFAULT 0.00,
    security_deposit DECIMAL(10, 2) NOT NULL DEFAULT 0.00,
    quantity_total INT NOT NULL DEFAULT 1,
    quantity_available INT NOT NULL DEFAULT 1,
    condition_grade ENUM('NEW', 'GOOD', 'FAIR', 'MAINTENANCE', 'RETIRED') NOT NULL DEFAULT 'GOOD',
    campus_location VARCHAR(160) NOT NULL,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    CONSTRAINT fk_equipment_owner FOREIGN KEY (owner_id) REFERENCES users(id)
) ENGINE=InnoDB;

-- 4. COA Hardware Specifications for Compatibility Checking (Phase 5 Blueprint)
CREATE TABLE IF NOT EXISTS equipment_specs (
    equipment_id BIGINT PRIMARY KEY,
    logic_voltage_v DECIMAL(4, 2) NULL,
    supply_voltage_min_v DECIMAL(5, 2) NULL,
    supply_voltage_max_v DECIMAL(5, 2) NULL,
    max_current_ma INT NULL,
    bus_interfaces VARCHAR(160) NULL,
    architecture_family VARCHAR(64) NULL,
    CONSTRAINT fk_specs_equipment FOREIGN KEY (equipment_id) REFERENCES equipment_items(id) ON DELETE CASCADE
) ENGINE=InnoDB;

-- 5. Concurrency-Safe Bookings & QR Issue/Return Lifecycle (Phase 4 Blueprint)
CREATE TABLE IF NOT EXISTS bookings (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    equipment_id BIGINT NOT NULL,
    borrower_id BIGINT NOT NULL,
    quantity INT NOT NULL DEFAULT 1,
    start_date DATE NOT NULL,
    end_date DATE NOT NULL,
    status ENUM('PENDING', 'CONFIRMED', 'ISSUED', 'RETURNED', 'CANCELLED') NOT NULL DEFAULT 'PENDING',
    total_fee DECIMAL(10, 2) NOT NULL DEFAULT 0.00,
    issue_qr_verified_at TIMESTAMP NULL,
    return_qr_verified_at TIMESTAMP NULL,
    version BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_booking_equipment FOREIGN KEY (equipment_id) REFERENCES equipment_items(id),
    CONSTRAINT fk_booking_borrower FOREIGN KEY (borrower_id) REFERENCES users(id),
    INDEX idx_booking_slot (equipment_id, start_date, end_date, status)
) ENGINE=InnoDB;

-- 6. Equipment Condition Inspection Logs (Phase 3/4 Blueprint)
CREATE TABLE IF NOT EXISTS condition_logs (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    equipment_id BIGINT NOT NULL,
    booking_id BIGINT NULL,
    inspector_id BIGINT NOT NULL,
    inspection_stage ENUM('LISTING', 'ISSUE', 'RETURN', 'AUDIT') NOT NULL,
    condition_grade ENUM('NEW', 'GOOD', 'FAIR', 'MAINTENANCE', 'RETIRED') NOT NULL,
    notes VARCHAR(500) NULL,
    logged_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_cond_equipment FOREIGN KEY (equipment_id) REFERENCES equipment_items(id),
    CONSTRAINT fk_cond_booking FOREIGN KEY (booking_id) REFERENCES bookings(id),
    CONSTRAINT fk_cond_inspector FOREIGN KEY (inspector_id) REFERENCES users(id)
) ENGINE=InnoDB;

-- 7. FIFO / Priority Waiting List (Phase 4 Blueprint)
CREATE TABLE IF NOT EXISTS waitlist_entries (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    equipment_id BIGINT NOT NULL,
    student_id BIGINT NOT NULL,
    desired_start DATE NOT NULL,
    desired_end DATE NOT NULL,
    priority_score INT NOT NULL DEFAULT 0,
    status ENUM('WAITING', 'NOTIFIED', 'CONVERTED', 'EXPIRED') NOT NULL DEFAULT 'WAITING',
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_waitlist_equipment FOREIGN KEY (equipment_id) REFERENCES equipment_items(id),
    CONSTRAINT fk_waitlist_student FOREIGN KEY (student_id) REFERENCES users(id),
    INDEX idx_waitlist_queue (equipment_id, status, priority_score DESC, created_at ASC)
) ENGINE=InnoDB;

-- 8. Smart Project Builder BOMs (Phase 5 Blueprint)
CREATE TABLE IF NOT EXISTS project_boms (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    student_id BIGINT NOT NULL,
    project_title VARCHAR(160) NOT NULL,
    budget_limit DECIMAL(10, 2) NOT NULL,
    estimated_cost DECIMAL(10, 2) NOT NULL DEFAULT 0.00,
    compatibility_passed BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_bom_student FOREIGN KEY (student_id) REFERENCES users(id)
) ENGINE=InnoDB;

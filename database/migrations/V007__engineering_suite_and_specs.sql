-- ============================================================================
-- ProtoPool Phase 6 Migration: COA Hardware Specs & Smart Project Plans
-- Pure SQL (no nested SOURCE commands). Additive & non-destructive.
-- Run manually with a MySQL administrator/DBA account; keep protopool_app DML-only.
-- ============================================================================

USE protopool;

-- 1. Optional Computer Organization & Architecture (COA) / Electrical Specs per Listing
CREATE TABLE IF NOT EXISTS equipment_coa_specs (
    equipment_id BIGINT NOT NULL PRIMARY KEY,
    controller_family VARCHAR(64) NULL,
    operating_voltage_v DECIMAL(5, 2) NULL,
    supply_voltage_min_v DECIMAL(5, 2) NULL,
    supply_voltage_max_v DECIMAL(5, 2) NULL,
    logic_level_v DECIMAL(4, 2) NULL,
    current_draw_ma INT NULL,
    max_output_current_ma INT NULL,
    communication_interfaces VARCHAR(200) NULL,
    gpio_pins_required INT NULL,
    gpio_pins_available INT NULL,
    power_source_type VARCHAR(48) NULL,
    motor_type VARCHAR(48) NULL,
    driver_max_voltage_v DECIMAL(5, 2) NULL,
    driver_max_current_a DECIMAL(6, 2) NULL,
    connector_type VARCHAR(80) NULL,
    reference_purchase_price_inr DECIMAL(12, 2) NULL,
    purchase_price_source VARCHAR(160) NULL,
    coa_notes VARCHAR(500) NULL,
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    CONSTRAINT fk_coa_equipment FOREIGN KEY (equipment_id) REFERENCES equipment_listings(id) ON DELETE CASCADE,
    CONSTRAINT chk_coa_voltages CHECK (
        (operating_voltage_v IS NULL OR operating_voltage_v >= 0)
        AND (supply_voltage_min_v IS NULL OR supply_voltage_min_v >= 0)
        AND (supply_voltage_max_v IS NULL OR supply_voltage_max_v >= 0)
        AND (logic_level_v IS NULL OR logic_level_v >= 0)
        AND (driver_max_voltage_v IS NULL OR driver_max_voltage_v >= 0)
    ),
    CONSTRAINT chk_coa_currents CHECK (
        (current_draw_ma IS NULL OR current_draw_ma >= 0)
        AND (max_output_current_ma IS NULL OR max_output_current_ma >= 0)
        AND (gpio_pins_required IS NULL OR gpio_pins_required >= 0)
        AND (gpio_pins_available IS NULL OR gpio_pins_available >= 0)
        AND (driver_max_current_a IS NULL OR driver_max_current_a >= 0)
        AND (reference_purchase_price_inr IS NULL OR reference_purchase_price_inr >= 0)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 2. Saved Student Robotics / IoT Smart Project Plans
CREATE TABLE IF NOT EXISTS project_plans (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    student_id BIGINT NOT NULL,
    title VARCHAR(160) NOT NULL,
    template_key VARCHAR(64) NULL,
    project_category VARCHAR(64) NOT NULL,
    requirements_notes VARCHAR(1000) NULL,
    target_budget_inr DECIMAL(12, 2) NOT NULL,
    rental_days INT NOT NULL DEFAULT 7,
    planned_start_date DATE NULL,
    planned_end_date DATE NULL,
    estimated_rental_subtotal DECIMAL(12, 2) NOT NULL DEFAULT 0.00,
    estimated_deposit_total DECIMAL(12, 2) NOT NULL DEFAULT 0.00,
    estimated_purchase_total DECIMAL(12, 2) NULL,
    estimated_savings_inr DECIMAL(12, 2) NULL,
    optimizer_mode VARCHAR(32) NOT NULL DEFAULT 'MANUAL',
    compatibility_status VARCHAR(24) NOT NULL DEFAULT 'NOT_CHECKED',
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    CONSTRAINT fk_pplan_student FOREIGN KEY (student_id) REFERENCES users(id),
    CONSTRAINT chk_pplan_budget CHECK (target_budget_inr >= 0),
    CONSTRAINT chk_pplan_days CHECK (rental_days > 0),
    CONSTRAINT chk_pplan_optimizer CHECK (optimizer_mode IN ('MANUAL', 'GREEDY', 'DP_KNAPSACK')),
    CONSTRAINT chk_pplan_compat CHECK (compatibility_status IN ('COMPATIBLE', 'INCOMPATIBLE', 'INSUFFICIENT_INFO', 'NOT_CHECKED')),
    INDEX idx_pplan_student (student_id, updated_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 3. Line Items / BOM Components for Saved Project Plans
CREATE TABLE IF NOT EXISTS project_plan_items (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    project_plan_id BIGINT NOT NULL,
    component_slot VARCHAR(120) NOT NULL,
    equipment_id BIGINT NULL,
    custom_item_name VARCHAR(160) NULL,
    quantity INT NOT NULL DEFAULT 1,
    required_item BOOLEAN NOT NULL DEFAULT TRUE,
    unit_daily_rate_snapshot DECIMAL(12, 2) NOT NULL DEFAULT 0.00,
    unit_deposit_snapshot DECIMAL(12, 2) NOT NULL DEFAULT 0.00,
    reference_purchase_price_snapshot DECIMAL(12, 2) NULL,
    notes VARCHAR(300) NULL,
    CONSTRAINT fk_pplan_item_plan FOREIGN KEY (project_plan_id) REFERENCES project_plans(id) ON DELETE CASCADE,
    CONSTRAINT fk_pplan_item_equip FOREIGN KEY (equipment_id) REFERENCES equipment_listings(id) ON DELETE SET NULL,
    CONSTRAINT chk_pplan_item_qty CHECK (quantity > 0),
    CONSTRAINT chk_pplan_item_rates CHECK (
        unit_daily_rate_snapshot >= 0
        AND unit_deposit_snapshot >= 0
        AND (reference_purchase_price_snapshot IS NULL OR reference_purchase_price_snapshot >= 0)
    ),
    INDEX idx_pplan_item_plan (project_plan_id),
    INDEX idx_pplan_item_equip (equipment_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

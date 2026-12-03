-- Run with mysql from any directory. Additive, idempotent Phase 3 migration.
USE protopool;

CREATE TABLE IF NOT EXISTS equipment_categories (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    name VARCHAR(100) NOT NULL UNIQUE
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS equipment_listings (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    owner_id BIGINT NOT NULL,
    category_id BIGINT NOT NULL,
    name VARCHAR(160) NOT NULL,
    brand VARCHAR(100),
    model VARCHAR(100),
    description VARCHAR(3000) NOT NULL,
    location VARCHAR(160) NOT NULL,
    quantity INT NOT NULL CHECK (quantity > 0),
    condition_grade VARCHAR(8) NOT NULL CHECK (condition_grade IN ('NEW','GOOD','FAIR')),
    daily_rate DECIMAL(12,2) NOT NULL CHECK (daily_rate >= 0),
    deposit DECIMAL(12,2) CHECK (deposit >= 0),
    replacement_cost DECIMAL(12,2) CHECK (replacement_cost >= 0),
    image_key VARCHAR(100),
    status VARCHAR(8) NOT NULL CHECK (status IN ('ACTIVE','INACTIVE')),
    sample BOOLEAN NOT NULL DEFAULT FALSE,
    version BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMP(6) NOT NULL,
    updated_at TIMESTAMP(6) NOT NULL,
    FOREIGN KEY (owner_id) REFERENCES users(id),
    FOREIGN KEY (category_id) REFERENCES equipment_categories(id),
    INDEX idx_listing_latest (status, created_at, id),
    INDEX idx_listing_price (status, daily_rate, id),
    INDEX idx_listing_category (category_id, status, created_at),
    INDEX idx_listing_owner (owner_id, id)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS equipment_specifications (
    equipment_id BIGINT NOT NULL,
    spec_key VARCHAR(80) NOT NULL,
    spec_value VARCHAR(240) NOT NULL,
    PRIMARY KEY (equipment_id, spec_key),
    FOREIGN KEY (equipment_id) REFERENCES equipment_listings(id)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS equipment_wishlist (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    equipment_id BIGINT NOT NULL,
    UNIQUE (user_id, equipment_id),
    FOREIGN KEY (user_id) REFERENCES users(id),
    FOREIGN KEY (equipment_id) REFERENCES equipment_listings(id)
) ENGINE=InnoDB;

-- Seed default robotics & prototyping categories idempotently (no nested SOURCE command)
INSERT INTO equipment_categories (name)
SELECT seed.name FROM (
    SELECT 'Microcontrollers' AS name
    UNION ALL SELECT 'Single Board Computers' AS name
    UNION ALL SELECT 'Sensors' AS name
    UNION ALL SELECT 'Motors and Motor Drivers' AS name
    UNION ALL SELECT 'Robotics Kits' AS name
    UNION ALL SELECT 'IoT Modules' AS name
    UNION ALL SELECT '3D Printers' AS name
    UNION ALL SELECT 'Laboratory Equipment' AS name
    UNION ALL SELECT 'Prototyping Tools' AS name
    UNION ALL SELECT 'Power Supply and Batteries' AS name
    UNION ALL SELECT 'Communication Modules' AS name
    UNION ALL SELECT 'Other Equipment' AS name
) seed
WHERE NOT EXISTS (
    SELECT 1 FROM equipment_categories existing WHERE existing.name = seed.name
);

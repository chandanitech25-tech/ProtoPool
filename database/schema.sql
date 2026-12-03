-- ============================================================================
-- ProtoPool MySQL Database Schema (Phase 2 baseline)
-- Target Engine: MySQL 8.0+ / InnoDB (utf8mb4)
-- ============================================================================

CREATE DATABASE IF NOT EXISTS protopool
  CHARACTER SET utf8mb4
  COLLATE utf8mb4_unicode_ci;

USE protopool;

-- 1. Users & Role-Based Identity (Phase 2)
CREATE TABLE IF NOT EXISTS users (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    full_name VARCHAR(120) NOT NULL,
    email VARCHAR(160) NOT NULL UNIQUE,
    password_hash VARCHAR(255) NOT NULL,
    role VARCHAR(32) NOT NULL,
    account_status VARCHAR(32) NOT NULL DEFAULT 'ACTIVE',
    verification_status VARCHAR(32) NOT NULL DEFAULT 'PENDING',
    institution_name VARCHAR(160) NULL,
    phone_number VARCHAR(30) NULL,
    bio VARCHAR(500) NULL,
    trust_score DECIMAL(4, 2) NOT NULL DEFAULT 5.00,
    verified_at TIMESTAMP(6) NULL,
    verified_by_user_id BIGINT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    CONSTRAINT fk_users_verifier FOREIGN KEY (verified_by_user_id) REFERENCES users(id) ON DELETE SET NULL,
    INDEX idx_users_role_verif (role, verification_status),
    INDEX idx_users_account_status (account_status)
) ENGINE=InnoDB;

-- 2. Normalized Account Verification Requests (Phase 2)
CREATE TABLE IF NOT EXISTS verification_requests (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    requested_role VARCHAR(32) NOT NULL,
    organization_name VARCHAR(160) NOT NULL,
    document_reference VARCHAR(255) NULL,
    justification_notes VARCHAR(600) NOT NULL,
    status VARCHAR(32) NOT NULL DEFAULT 'PENDING',
    admin_remarks VARCHAR(500) NULL,
    reviewed_by_user_id BIGINT NULL,
    submitted_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    reviewed_at TIMESTAMP(6) NULL,
    CONSTRAINT fk_verif_user FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE,
    CONSTRAINT fk_verif_reviewer FOREIGN KEY (reviewed_by_user_id) REFERENCES users(id) ON DELETE SET NULL,
    INDEX idx_verif_user_submitted (user_id, submitted_at),
    INDEX idx_verif_status_submitted (status, submitted_at)
) ENGINE=InnoDB;

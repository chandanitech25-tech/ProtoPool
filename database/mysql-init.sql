-- ============================================================================
-- ProtoPool MySQL Provisioning Script (Run privately as MySQL admin/root)
-- Creates the dedicated `protopool` database and a least-privilege app user.
-- IMPORTANT: Replace `REPLACE_WITH_STRONG_APP_PASSWORD` locally before running.
-- Never commit real credentials to Git.
-- ============================================================================

CREATE DATABASE IF NOT EXISTS protopool
  CHARACTER SET utf8mb4
  COLLATE utf8mb4_unicode_ci;

CREATE USER IF NOT EXISTS 'protopool_app'@'localhost'
  IDENTIFIED BY 'REPLACE_WITH_STRONG_APP_PASSWORD';

GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, INDEX, REFERENCES
  ON protopool.* TO 'protopool_app'@'localhost';

FLUSH PRIVILEGES;

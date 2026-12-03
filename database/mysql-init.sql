-- Run via setup_mysql.py after the Phase 2 schema and local account exist.
-- Grant only operations used by the current services, on their two tables.
GRANT SELECT, INSERT, UPDATE ON protopool.users TO 'protopool_app'@'localhost';
GRANT SELECT, INSERT, UPDATE ON protopool.verification_requests TO 'protopool_app'@'localhost';

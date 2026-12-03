-- Empty result means the Phase 2 keys, lookup indexes and engine match.
-- Hibernate's validate mode separately checks mapped columns and JDBC types.
WITH wanted_fk AS (
    SELECT 'users' tbl, 'verified_by_user_id' col, 'SET NULL' on_delete_rule
    UNION ALL SELECT 'verification_requests', 'reviewed_by_user_id', 'SET NULL'
    UNION ALL SELECT 'verification_requests', 'user_id', 'CASCADE'
), wanted_columns AS (
    SELECT 'users' tbl, 'id' col, 'bigint' typ, 'NO' nullable
    UNION ALL SELECT 'users' tbl, 'full_name' col, 'varchar(120)' typ, 'NO' nullable
    UNION ALL SELECT 'users' tbl, 'email' col, 'varchar(160)' typ, 'NO' nullable
    UNION ALL SELECT 'users' tbl, 'password_hash' col, 'varchar(255)' typ, 'NO' nullable
    UNION ALL SELECT 'users' tbl, 'role' col, 'varchar(32)' typ, 'NO' nullable
    UNION ALL SELECT 'users' tbl, 'account_status' col, 'varchar(32)' typ, 'NO' nullable
    UNION ALL SELECT 'users' tbl, 'verification_status' col, 'varchar(32)' typ, 'NO' nullable
    UNION ALL SELECT 'users' tbl, 'institution_name' col, 'varchar(160)' typ, 'YES' nullable
    UNION ALL SELECT 'users' tbl, 'phone_number' col, 'varchar(30)' typ, 'YES' nullable
    UNION ALL SELECT 'users' tbl, 'bio' col, 'varchar(500)' typ, 'YES' nullable
    UNION ALL SELECT 'users' tbl, 'trust_score' col, 'decimal(4,2)' typ, 'NO' nullable
    UNION ALL SELECT 'users' tbl, 'verified_at' col, 'timestamp(6)' typ, 'YES' nullable
    UNION ALL SELECT 'users' tbl, 'verified_by_user_id' col, 'bigint' typ, 'YES' nullable
    UNION ALL SELECT 'users' tbl, 'created_at' col, 'timestamp(6)' typ, 'NO' nullable
    UNION ALL SELECT 'users' tbl, 'updated_at' col, 'timestamp(6)' typ, 'NO' nullable
    UNION ALL SELECT 'verification_requests' tbl, 'id' col, 'bigint' typ, 'NO' nullable
    UNION ALL SELECT 'verification_requests' tbl, 'user_id' col, 'bigint' typ, 'NO' nullable
    UNION ALL SELECT 'verification_requests' tbl, 'requested_role' col, 'varchar(32)' typ, 'NO' nullable
    UNION ALL SELECT 'verification_requests' tbl, 'organization_name' col, 'varchar(160)' typ, 'NO' nullable
    UNION ALL SELECT 'verification_requests' tbl, 'document_reference' col, 'varchar(255)' typ, 'YES' nullable
    UNION ALL SELECT 'verification_requests' tbl, 'justification_notes' col, 'varchar(600)' typ, 'NO' nullable
    UNION ALL SELECT 'verification_requests' tbl, 'status' col, 'varchar(32)' typ, 'NO' nullable
    UNION ALL SELECT 'verification_requests' tbl, 'admin_remarks' col, 'varchar(500)' typ, 'YES' nullable
    UNION ALL SELECT 'verification_requests' tbl, 'reviewed_by_user_id' col, 'bigint' typ, 'YES' nullable
    UNION ALL SELECT 'verification_requests' tbl, 'submitted_at' col, 'timestamp(6)' typ, 'NO' nullable
    UNION ALL SELECT 'verification_requests' tbl, 'reviewed_at' col, 'timestamp(6)' typ, 'YES' nullable
), actual_fk AS (
    SELECT k.TABLE_NAME tbl, k.COLUMN_NAME col, r.DELETE_RULE on_delete_rule
    FROM information_schema.KEY_COLUMN_USAGE k
    JOIN information_schema.REFERENTIAL_CONSTRAINTS r
      ON r.CONSTRAINT_SCHEMA=k.CONSTRAINT_SCHEMA AND r.CONSTRAINT_NAME=k.CONSTRAINT_NAME
      AND r.TABLE_NAME=k.TABLE_NAME
    WHERE k.CONSTRAINT_SCHEMA='protopool' AND k.REFERENCED_TABLE_SCHEMA='protopool'
      AND k.REFERENCED_TABLE_NAME='users' AND k.REFERENCED_COLUMN_NAME='id'
), actual_indexes AS (
    SELECT TABLE_NAME tbl, INDEX_NAME idx, NON_UNIQUE nonunique,
           GROUP_CONCAT(COLUMN_NAME ORDER BY SEQ_IN_INDEX) cols,
           COUNT(SUB_PART) prefix_parts
    FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA='protopool'
    GROUP BY TABLE_NAME, INDEX_NAME, NON_UNIQUE
), wanted_index AS (
    SELECT 'users' tbl, 'role,verification_status' cols
    UNION ALL SELECT 'users','account_status'
    UNION ALL SELECT 'verification_requests','user_id,submitted_at'
    UNION ALL SELECT 'verification_requests','status,submitted_at'
)
SELECT CONCAT('Foreign key: ', w.tbl, '.', w.col) AS discrepancy
FROM wanted_fk w LEFT JOIN actual_fk a USING (tbl,col,on_delete_rule) WHERE a.col IS NULL
UNION ALL
SELECT CONCAT('Column: ', w.tbl, '.', w.col, ' expects ', w.typ, ', nullable=', w.nullable)
FROM wanted_columns w WHERE NOT EXISTS (
    SELECT 1 FROM information_schema.COLUMNS c WHERE c.TABLE_SCHEMA='protopool'
    AND c.TABLE_NAME=w.tbl AND c.COLUMN_NAME=w.col AND c.COLUMN_TYPE=w.typ AND c.IS_NULLABLE=w.nullable
)
UNION ALL
SELECT CONCAT('Index: ', w.tbl, '(', w.cols, ')')
FROM wanted_index w WHERE NOT EXISTS
    (SELECT 1 FROM actual_indexes a WHERE a.tbl=w.tbl AND a.cols=w.cols AND a.prefix_parts=0)
UNION ALL
SELECT 'Unique email' WHERE NOT EXISTS
    (SELECT 1 FROM actual_indexes WHERE tbl='users' AND cols='email' AND nonunique=0 AND prefix_parts=0)
UNION ALL
SELECT CONCAT('Identity primary key: ', t.TABLE_NAME) FROM information_schema.TABLES t
WHERE t.TABLE_SCHEMA='protopool' AND t.TABLE_NAME IN ('users','verification_requests')
AND NOT EXISTS (
    SELECT 1 FROM actual_indexes a JOIN information_schema.COLUMNS c
      ON c.TABLE_SCHEMA='protopool' AND c.TABLE_NAME=a.tbl AND c.COLUMN_NAME='id'
    WHERE a.tbl=t.TABLE_NAME AND a.idx='PRIMARY' AND a.cols='id'
      AND c.DATA_TYPE='bigint' AND c.EXTRA LIKE '%auto_increment%'
)
UNION ALL
SELECT CONCAT('Engine or collation: ', TABLE_NAME) FROM information_schema.TABLES
WHERE TABLE_SCHEMA='protopool' AND TABLE_NAME IN ('users','verification_requests')
AND (ENGINE <> 'InnoDB' OR TABLE_COLLATION NOT LIKE 'utf8mb4%')
UNION ALL
SELECT 'Email must be case-insensitive and required' WHERE NOT EXISTS (
    SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA='protopool' AND TABLE_NAME='users'
    AND COLUMN_NAME='email' AND RIGHT(COLLATION_NAME,3)='_ci' AND IS_NULLABLE='NO'
);

-- AUD-P0-007: in-flight uniqueness for edi_850_attempt. Run in a maintenance window
-- after audit query 1 returns 0. Do not let the application process ALTER this column.
--
-- Audit before apply (read-only):
-- 1. In-flight duplicates (must be 0 before UNIQUE):
--    SELECT partner_code, idempotency_key, COUNT(*) c
--    FROM edi_850_attempt WHERE status = 'DISPATCHING'
--    GROUP BY partner_code, idempotency_key HAVING c > 1;
-- 2. Historical same-key rows are allowed:
--    SELECT partner_code, idempotency_key, COUNT(*) c
--    FROM edi_850_attempt GROUP BY partner_code, idempotency_key HAVING c > 1;
-- 3. Empty keys:
--    SELECT COUNT(*) FROM edi_850_attempt WHERE idempotency_key = '';
--
-- Rollback:
--    ALTER TABLE edi_850_attempt DROP INDEX uk_850_attempt_inflight;
--    ALTER TABLE edi_850_attempt DROP COLUMN inflight_idempotency;

-- 可重复执行（幂等）：MySQL 8.0 不支持 ADD COLUMN IF NOT EXISTS，
-- 用 information_schema 预建会话变量判断列/索引是否已存在，
-- 已应用过则两条 ALTER 均不执行。首次应用行为与原脚本完全一致。
SET @col_exists := (SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE table_schema = DATABASE() AND table_name = 'edi_850_attempt'
    AND column_name = 'inflight_idempotency');
SET @ddl := IF(@col_exists = 0,
  'ALTER TABLE edi_850_attempt ADD COLUMN inflight_idempotency VARCHAR(192) GENERATED ALWAYS AS (CASE WHEN status = ''DISPATCHING'' THEN CONCAT(partner_code, 0x1f, idempotency_key) ELSE NULL END) STORED',
  'SELECT ''inflight_idempotency column already present'' AS note');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @idx_exists := (SELECT COUNT(*) FROM information_schema.STATISTICS
  WHERE table_schema = DATABASE() AND table_name = 'edi_850_attempt'
    AND index_name = 'uk_850_attempt_inflight');
SET @ddl := IF(@idx_exists = 0,
  'ALTER TABLE edi_850_attempt ADD UNIQUE KEY uk_850_attempt_inflight (inflight_idempotency)',
  'SELECT ''uk_850_attempt_inflight already present'' AS note');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

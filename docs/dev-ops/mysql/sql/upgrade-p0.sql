-- P0 增量升级脚本（MySQL 8.0 可重复/幂等执行）
-- 适用对象：已部署存量 ai_edi MySQL 8.0 数据库升级至 P0 收口版本（PR #1-#4）
-- 执行方式：先运行全量建表脚本或 scripts/apply-mysql-schema.sh，再应用本脚本；生产禁止应用启动期自动 DDL。
-- 注意：执行第 1 节前请先只读确认 edi_850_attempt 中不存在重复 DISPATCHING 记录：
--   SELECT partner_code, idempotency_key, COUNT(*) c FROM edi_850_attempt
--   WHERE status = 'DISPATCHING' GROUP BY partner_code, idempotency_key HAVING c > 1;

-- 1. edi_850_attempt 在途幂等生成列与唯一索引（与 order850_inflight_idempotency.sql 对齐）
SET @col_exists := (SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE table_schema = DATABASE() AND table_name = 'edi_850_attempt'
    AND column_name = 'inflight_idempotency');
SET @ddl := IF(@col_exists = 0,
  'ALTER TABLE edi_850_attempt ADD COLUMN inflight_idempotency VARCHAR(192) GENERATED ALWAYS AS (CASE WHEN status = ''DISPATCHING'' THEN CONCAT(partner_code, 0x1f, idempotency_key) ELSE NULL END) STORED',
  'SELECT ''edi_850_attempt.inflight_idempotency already present'' AS note');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @idx_exists := (SELECT COUNT(*) FROM information_schema.STATISTICS
  WHERE table_schema = DATABASE() AND table_name = 'edi_850_attempt'
    AND index_name = 'uk_850_attempt_inflight');
SET @ddl := IF(@idx_exists = 0,
  'ALTER TABLE edi_850_attempt ADD UNIQUE KEY uk_850_attempt_inflight (inflight_idempotency)',
  'SELECT ''uk_850_attempt_inflight already present'' AS note');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 2. edi_inventory846_job 分布式租约与 fencing_token 字段（OPT-007）
SET @col_exists := (SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE table_schema = DATABASE() AND table_name = 'edi_inventory846_job'
    AND column_name = 'owner');
SET @ddl := IF(@col_exists = 0,
  'ALTER TABLE edi_inventory846_job ADD COLUMN owner VARCHAR(64) AFTER event_id',
  'SELECT ''edi_inventory846_job.owner already present'' AS note');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @col_exists := (SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE table_schema = DATABASE() AND table_name = 'edi_inventory846_job'
    AND column_name = 'lease_until');
SET @ddl := IF(@col_exists = 0,
  'ALTER TABLE edi_inventory846_job ADD COLUMN lease_until BIGINT AFTER owner',
  'SELECT ''edi_inventory846_job.lease_until already present'' AS note');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @col_exists := (SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE table_schema = DATABASE() AND table_name = 'edi_inventory846_job'
    AND column_name = 'fencing_token');
SET @ddl := IF(@col_exists = 0,
  'ALTER TABLE edi_inventory846_job ADD COLUMN fencing_token BIGINT NOT NULL DEFAULT 0 AFTER lease_until',
  'SELECT ''edi_inventory846_job.fencing_token already present'' AS note');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @idx_exists := (SELECT COUNT(*) FROM information_schema.STATISTICS
  WHERE table_schema = DATABASE() AND table_name = 'edi_inventory846_job'
    AND index_name = 'idx_inventory846_lease');
SET @ddl := IF(@idx_exists = 0,
  'CREATE INDEX idx_inventory846_lease ON edi_inventory846_job(status, lease_until)',
  'SELECT ''idx_inventory846_lease already present'' AS note');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

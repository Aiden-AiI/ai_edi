-- M-B2a 增量升级脚本（MySQL 8.0 可重复/幂等执行）
-- 适用对象：已部署存量 ai_edi MySQL 8.0 数据库升级至 M-B2a 协议租约代次防覆盖版本。
-- 执行方式：统一经由 scripts/apply-mysql-schema.sh 执行；
-- 生产环境严禁在应用启动期执行自动 DDL。

-- 1. edi_x12_ack_task 补充 owner 与 generation（lease_until 已存在于存量基线）
SET @col_exists := (SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE table_schema = DATABASE() AND table_name = 'edi_x12_ack_task'
    AND column_name = 'owner');
SET @ddl := IF(@col_exists = 0,
  'ALTER TABLE edi_x12_ack_task ADD COLUMN owner VARCHAR(64) AFTER lease_until',
  'SELECT ''edi_x12_ack_task.owner already present'' AS note');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @col_exists := (SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE table_schema = DATABASE() AND table_name = 'edi_x12_ack_task'
    AND column_name = 'generation');
SET @ddl := IF(@col_exists = 0,
  'ALTER TABLE edi_x12_ack_task ADD COLUMN generation BIGINT NOT NULL DEFAULT 0 AFTER owner',
  'SELECT ''edi_x12_ack_task.generation already present'' AS note');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 2. edi_as2_mdn_outbox 补充 owner、generation 与 lease_until
SET @col_exists := (SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE table_schema = DATABASE() AND table_name = 'edi_as2_mdn_outbox'
    AND column_name = 'owner');
SET @ddl := IF(@col_exists = 0,
  'ALTER TABLE edi_as2_mdn_outbox ADD COLUMN owner VARCHAR(64) AFTER last_error',
  'SELECT ''edi_as2_mdn_outbox.owner already present'' AS note');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @col_exists := (SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE table_schema = DATABASE() AND table_name = 'edi_as2_mdn_outbox'
    AND column_name = 'generation');
SET @ddl := IF(@col_exists = 0,
  'ALTER TABLE edi_as2_mdn_outbox ADD COLUMN generation BIGINT NOT NULL DEFAULT 0 AFTER owner',
  'SELECT ''edi_as2_mdn_outbox.generation already present'' AS note');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @col_exists := (SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE table_schema = DATABASE() AND table_name = 'edi_as2_mdn_outbox'
    AND column_name = 'lease_until');
SET @ddl := IF(@col_exists = 0,
  'ALTER TABLE edi_as2_mdn_outbox ADD COLUMN lease_until BIGINT AFTER generation',
  'SELECT ''edi_as2_mdn_outbox.lease_until already present'' AS note');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- M-A1 增量升级脚本（MySQL 8.0 可重复/幂等执行）
-- 适用对象：已部署存量 ai_edi MySQL 8.0 数据库升级至 M-A1 基础契约版本。
-- 执行方式：统一经由 scripts/apply-mysql-schema.sh 执行（先应用 ma1-foundation.sql 建迁移台账，再依次幂等执行）；
-- 生产环境严禁在应用启动期执行自动 DDL。

-- 1. edi_850_job 账号归属与三类独立时间字段（先扩展、不破坏存量数据）
SET @col_exists := (SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE table_schema = DATABASE() AND table_name = 'edi_850_job'
    AND column_name = 'account_code');
SET @ddl := IF(@col_exists = 0,
  'ALTER TABLE edi_850_job ADD COLUMN account_code VARCHAR(64) NOT NULL DEFAULT '''' AFTER lease_until',
  'SELECT ''edi_850_job.account_code already present'' AS note');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @col_exists := (SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE table_schema = DATABASE() AND table_name = 'edi_850_job'
    AND column_name = 'business_key_hash');
SET @ddl := IF(@col_exists = 0,
  'ALTER TABLE edi_850_job ADD COLUMN business_key_hash VARCHAR(64) AFTER account_code',
  'SELECT ''edi_850_job.business_key_hash already present'' AS note');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @col_exists := (SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE table_schema = DATABASE() AND table_name = 'edi_850_job'
    AND column_name = 'received_at');
SET @ddl := IF(@col_exists = 0,
  'ALTER TABLE edi_850_job ADD COLUMN received_at BIGINT AFTER business_key_hash',
  'SELECT ''edi_850_job.received_at already present'' AS note');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @col_exists := (SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE table_schema = DATABASE() AND table_name = 'edi_850_job'
    AND column_name = 'business_created_at');
SET @ddl := IF(@col_exists = 0,
  'ALTER TABLE edi_850_job ADD COLUMN business_created_at BIGINT AFTER received_at',
  'SELECT ''edi_850_job.business_created_at already present'' AS note');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @col_exists := (SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE table_schema = DATABASE() AND table_name = 'edi_850_job'
    AND column_name = 'oms_created_at');
SET @ddl := IF(@col_exists = 0,
  'ALTER TABLE edi_850_job ADD COLUMN oms_created_at BIGINT AFTER business_created_at',
  'SELECT ''edi_850_job.oms_created_at already present'' AS note');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 2. 不可变 (received_at, id) 二元游标专用扫描索引
SET @idx_exists := (SELECT COUNT(*) FROM information_schema.STATISTICS
  WHERE table_schema = DATABASE() AND table_name = 'edi_850_job'
    AND index_name = 'idx_850_job_recv_cursor');
SET @ddl := IF(@idx_exists = 0,
  'CREATE INDEX idx_850_job_recv_cursor ON edi_850_job(partner_code, usage_indicator, received_at, id)',
  'SELECT ''idx_850_job_recv_cursor already present'' AS note');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 3. 存量 received_at 回填审计参考（仅只读注释，严禁自动执行，严禁使用 updated_at 冒充 received_at！）
-- 回填红线：
--   历史 edi_850_job.received_at 仅允许在匹配到唯一一条入站 edi_as2_event_index(direction = 'IN')
--   且 usage_indicator 与订单一致时才能回填；无法唯一证明的记录必须保留 NULL 并在对账报告中单列「待补齐范围」。
--   以下只读查询用于上线前盘点可唯一回填与待补齐行数：
--
-- SELECT
--   j.id AS job_id,
--   j.partner_code,
--   j.usage_indicator,
--   j.order_id,
--   COUNT(DISTINCT e.id) AS matched_inbound_events,
--   MIN(e.event_time) AS candidate_received_at
-- FROM edi_850_job j
-- LEFT JOIN edi_850_source s
--   ON s.id = j.source_id AND s.partner_code = j.partner_code
-- LEFT JOIN edi_as2_event_index e
--   ON e.partner_code = j.partner_code
--  AND e.direction = 'IN'
--  AND e.message_id = s.message_id
--  AND JSON_UNQUOTE(JSON_EXTRACT(e.event_json, '$.usageIndicator')) = j.usage_indicator
-- WHERE j.received_at IS NULL
-- GROUP BY j.id, j.partner_code, j.usage_indicator, j.order_id;

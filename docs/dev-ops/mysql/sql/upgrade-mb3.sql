-- M-B3 增量升级脚本（MySQL 8.0 可重复/幂等执行）
-- 适用对象：已部署存量 ai_edi MySQL 8.0 数据库升级至 M-B3 无界游标对账检查点版本。
-- 执行方式：统一经由 scripts/apply-mysql-schema.sh 执行；
-- 生产环境严禁在应用启动期执行自动 DDL。

CREATE TABLE IF NOT EXISTS edi_doc_reconcile_checkpoint (
  job_key VARCHAR(64) PRIMARY KEY,
  org_id VARCHAR(64) NOT NULL DEFAULT 'default',
  window_start BIGINT NOT NULL,
  window_end BIGINT NOT NULL,
  cursor_received_at BIGINT,
  cursor_id VARCHAR(128) NOT NULL DEFAULT '',
  processed_orders BIGINT NOT NULL DEFAULT 0,
  processed_997 BIGINT NOT NULL DEFAULT 0,
  status VARCHAR(16) NOT NULL,
  updated_at BIGINT NOT NULL,
  INDEX idx_reconcile_ckpt_org_status (org_id, status, updated_at)
);

-- CR-MB3-002：为全局无界 (received_at, id) 扫描补充匹配索引，避免跨伙伴扫描触发 filesort
SET @idx_exists := (SELECT COUNT(*) FROM information_schema.statistics
  WHERE table_schema = DATABASE() AND table_name = 'edi_850_job'
    AND index_name = 'idx_850_job_received_id');
SET @ddl := IF(@idx_exists = 0,
  'CREATE INDEX idx_850_job_received_id ON edi_850_job(received_at, id)',
  'SELECT ''idx_850_job_received_id already present'' AS note');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

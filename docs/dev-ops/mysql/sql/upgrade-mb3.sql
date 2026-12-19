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

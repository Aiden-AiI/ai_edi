-- M-A1 迁移历史台账、账号身份绑定、统一待办投影与幂等命令基线表。
-- 所有索引均采用 CREATE TABLE 内联写法，确保 MySQL 8.0 与 H2 (MODE=MySQL) 语法一致且可幂等重复执行。

CREATE TABLE IF NOT EXISTS edi_schema_migration (
 version VARCHAR(64) PRIMARY KEY,
 script_name VARCHAR(128) NOT NULL,
 checksum_sha256 VARCHAR(64) NOT NULL,
 status VARCHAR(16) NOT NULL,
 applied_by VARCHAR(64),
 started_at BIGINT NOT NULL,
 finished_at BIGINT,
 error_summary VARCHAR(512),
 INDEX idx_schema_mig_status(status, started_at)
);

CREATE TABLE IF NOT EXISTS edi_partner_account_binding (
 id VARCHAR(64) PRIMARY KEY,
 org_id VARCHAR(64) NOT NULL,
 partner_code VARCHAR(64) NOT NULL,
 usage_indicator VARCHAR(1) NOT NULL,
 local_account_code VARCHAR(64) NOT NULL,
 external_system VARCHAR(64) NOT NULL,
 external_account_code VARCHAR(128) NOT NULL,
 po_uniqueness_scope VARCHAR(32) NOT NULL,
 enabled TINYINT UNSIGNED NOT NULL DEFAULT 1,
 created_at BIGINT NOT NULL,
 updated_at BIGINT NOT NULL,
 UNIQUE uk_pab_local(org_id, partner_code, usage_indicator, local_account_code),
 INDEX idx_pab_ext(org_id, external_system, external_account_code)
);

CREATE TABLE IF NOT EXISTS edi_ops_work_item (
 work_item_id VARCHAR(64) PRIMARY KEY,
 org_id VARCHAR(64) NOT NULL,
 partner_code VARCHAR(64) NOT NULL,
 environment VARCHAR(16) NOT NULL,
 source_type VARCHAR(32) NOT NULL,
 source_id VARCHAR(128) NOT NULL,
 business_ref VARCHAR(128),
 doc_type VARCHAR(16),
 risk_rank TINYINT NOT NULL,
 status VARCHAR(24) NOT NULL,
 assignee VARCHAR(64),
 due_at BIGINT,
 first_seen_at BIGINT NOT NULL,
 last_evidence_at BIGINT,
 source_version BIGINT NOT NULL DEFAULT 0,
 summary VARCHAR(512) NOT NULL,
 updated_at BIGINT NOT NULL,
 UNIQUE uk_ops_wi_source(org_id, source_type, source_id),
 INDEX idx_ops_wi_queue(org_id, status, risk_rank, due_at, first_seen_at, work_item_id),
 INDEX idx_ops_wi_partner(org_id, partner_code, status, updated_at)
);

CREATE TABLE IF NOT EXISTS edi_ops_command (
 id VARCHAR(64) PRIMARY KEY,
 org_id VARCHAR(64) NOT NULL,
 command_type VARCHAR(32) NOT NULL,
 idempotency_key VARCHAR(128) NOT NULL,
 request_hash VARCHAR(64) NOT NULL,
 work_item_id VARCHAR(64) NOT NULL,
 actor_account VARCHAR(64) NOT NULL,
 status VARCHAR(24) NOT NULL,
 result_code VARCHAR(32),
 result_json LONGTEXT,
 created_at BIGINT NOT NULL,
 finished_at BIGINT,
 UNIQUE uk_ops_cmd_idem(org_id, command_type, idempotency_key),
 INDEX idx_ops_cmd_wi(org_id, work_item_id, created_at)
);

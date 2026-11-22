CREATE TABLE IF NOT EXISTS edi_alert_channel (
 id VARCHAR(64) PRIMARY KEY,
 org_id VARCHAR(64) NOT NULL DEFAULT 'default',
 name VARCHAR(128) NOT NULL,
 channel_type VARCHAR(32) NOT NULL,
 enabled BOOLEAN NOT NULL DEFAULT TRUE,
 config_encrypted TEXT NOT NULL,
 updated_by VARCHAR(128) NOT NULL,
 updated_at BIGINT NOT NULL,
 INDEX idx_ops_channel_org (org_id, updated_at)
);
CREATE TABLE IF NOT EXISTS edi_alert_rule (
 id VARCHAR(64) PRIMARY KEY,
 org_id VARCHAR(64) NOT NULL DEFAULT 'default',
 name VARCHAR(128) NOT NULL,
 partner_code VARCHAR(64) NOT NULL DEFAULT '*',
 doc_type VARCHAR(32) NOT NULL DEFAULT '*',
 event_category VARCHAR(32) NOT NULL,
 min_severity VARCHAR(16) NOT NULL,
 channel_id VARCHAR(64) NOT NULL,
 dedup_window_seconds INT NOT NULL DEFAULT 600,
 enabled BOOLEAN NOT NULL DEFAULT TRUE,
 updated_at BIGINT NOT NULL,
 INDEX idx_ops_rule_org (org_id, enabled)
);
CREATE TABLE IF NOT EXISTS edi_alert_delivery (
 id BIGINT AUTO_INCREMENT PRIMARY KEY,
 org_id VARCHAR(64) NOT NULL DEFAULT 'default',
 rule_id VARCHAR(64) NOT NULL,
 channel_id VARCHAR(64) NOT NULL,
 dedup_key VARCHAR(256) NOT NULL,
 severity VARCHAR(16) NOT NULL,
 title VARCHAR(256) NOT NULL,
 body TEXT NOT NULL,
 suppressed_count INT NOT NULL DEFAULT 0,
 status VARCHAR(16) NOT NULL,
 error_detail VARCHAR(512) NOT NULL DEFAULT '',
 created_at BIGINT NOT NULL,
 INDEX idx_ops_alert_dedup (dedup_key, created_at),
 INDEX idx_ops_alert_time (org_id, created_at)
);
CREATE TABLE IF NOT EXISTS edi_exception_case (
 id VARCHAR(64) PRIMARY KEY,
 org_id VARCHAR(64) NOT NULL DEFAULT 'default',
 partner_code VARCHAR(64) NOT NULL,
 doc_type VARCHAR(32) NOT NULL,
 source_stage VARCHAR(32) NOT NULL,
 source_ref_id VARCHAR(128) NOT NULL,
 order_number VARCHAR(128) NOT NULL DEFAULT '',
 error_code VARCHAR(64) NOT NULL,
 severity VARCHAR(16) NOT NULL,
 summary VARCHAR(512) NOT NULL,
 status VARCHAR(24) NOT NULL DEFAULT 'OPEN',
 assignee VARCHAR(128) NOT NULL DEFAULT '',
 resolution_note VARCHAR(512) NOT NULL DEFAULT '',
 created_at BIGINT NOT NULL,
 updated_at BIGINT NOT NULL,
 INDEX idx_ops_exc_status_time (org_id, status, created_at),
 INDEX idx_ops_exc_partner_doc (org_id, partner_code, doc_type, created_at),
 UNIQUE KEY uk_ops_exc_source (org_id, source_stage, source_ref_id, error_code)
);
CREATE TABLE IF NOT EXISTS edi_replay_audit (
 id BIGINT AUTO_INCREMENT PRIMARY KEY,
 org_id VARCHAR(64) NOT NULL DEFAULT 'default',
 idempotency_key VARCHAR(128) NOT NULL,
 exception_id VARCHAR(64) NOT NULL,
 partner_code VARCHAR(64) NOT NULL,
 source_stage VARCHAR(32) NOT NULL,
 source_ref_id VARCHAR(128) NOT NULL,
 operator_account VARCHAR(128) NOT NULL,
 confirm_reason VARCHAR(512) NOT NULL,
 status VARCHAR(24) NOT NULL,
 result_detail TEXT,
 created_at BIGINT NOT NULL,
 completed_at BIGINT,
 UNIQUE KEY uk_ops_replay_idem (org_id, idempotency_key),
 INDEX idx_ops_replay_exc (exception_id, created_at)
);

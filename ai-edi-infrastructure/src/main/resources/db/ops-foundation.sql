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
CREATE TABLE IF NOT EXISTS edi_inventory846_gate_config (
 org_id VARCHAR(64) NOT NULL DEFAULT 'default',
 partner_code VARCHAR(64) NOT NULL,
 mode VARCHAR(16) NOT NULL DEFAULT 'BLOCK',
 sku_drop_pct DOUBLE NOT NULL DEFAULT 30.0,
 qty_change_pct DOUBLE NOT NULL DEFAULT 50.0,
 zero_ratio_pct DOUBLE NOT NULL DEFAULT 80.0,
 updated_by VARCHAR(128) NOT NULL DEFAULT 'system',
 updated_at BIGINT NOT NULL,
 PRIMARY KEY (org_id, partner_code)
);
CREATE TABLE IF NOT EXISTS edi_inventory846_gate_record (
 id VARCHAR(64) PRIMARY KEY,
 org_id VARCHAR(64) NOT NULL DEFAULT 'default',
 partner_code VARCHAR(64) NOT NULL,
 batch_id VARCHAR(128) NOT NULL,
 mode VARCHAR(16) NOT NULL,
 status VARCHAR(24) NOT NULL,
 sku_count INT NOT NULL,
 prev_sku_count INT,
 total_qty BIGINT NOT NULL,
 prev_total_qty BIGINT,
 zero_sku_count INT NOT NULL DEFAULT 0,
 zero_sku_ratio DOUBLE NOT NULL,
 violations_json TEXT NOT NULL,
 decided_by VARCHAR(128) NOT NULL DEFAULT '',
 decision_note VARCHAR(512) NOT NULL DEFAULT '',
 created_at BIGINT NOT NULL,
 decided_at BIGINT,
 UNIQUE KEY uk_gate846_batch (batch_id),
 INDEX idx_gate846_partner (partner_code, created_at),
 INDEX idx_gate846_status (org_id, status, created_at)
);
CREATE TABLE IF NOT EXISTS edi_data_governance_policy (
 org_id VARCHAR(64) NOT NULL PRIMARY KEY,
 revision INT NOT NULL DEFAULT 1,
 hot_retention_days INT NOT NULL DEFAULT 90,
 cold_archive_days INT NOT NULL DEFAULT 365,
 audit_retention_days INT NOT NULL DEFAULT 730,
 ai_outbound_mode VARCHAR(32) NOT NULL DEFAULT 'REDACTED_ONLY',
 mask_email BOOLEAN NOT NULL DEFAULT TRUE,
 mask_phone BOOLEAN NOT NULL DEFAULT TRUE,
 mask_tax_id BOOLEAN NOT NULL DEFAULT TRUE,
 mask_bank_account BOOLEAN NOT NULL DEFAULT TRUE,
 allow_raw_payload_to_ai BOOLEAN NOT NULL DEFAULT FALSE,
 allow_external_web_search BOOLEAN NOT NULL DEFAULT FALSE,
 allowed_ai_fields_json TEXT NOT NULL,
 updated_by VARCHAR(128) NOT NULL DEFAULT 'system',
 updated_at BIGINT NOT NULL
);

CREATE TABLE IF NOT EXISTS edi_partner_guide (
 org_id VARCHAR(64) NOT NULL,
 partner_code VARCHAR(64) NOT NULL,
 doc_type VARCHAR(16) NOT NULL,
 direction VARCHAR(16) NOT NULL DEFAULT 'INBOUND',
 version INT NOT NULL DEFAULT 1,
 locked BOOLEAN NOT NULL DEFAULT FALSE,
 on_violation VARCHAR(16) NOT NULL DEFAULT 'REJECT',
 required_segments_json TEXT NOT NULL,
 element_rules_json TEXT NOT NULL,
 updated_by VARCHAR(128) NOT NULL DEFAULT 'system',
 updated_at BIGINT NOT NULL,
 PRIMARY KEY (org_id, partner_code, doc_type, direction),
 KEY idx_partner_guide_partner (partner_code, doc_type)
);

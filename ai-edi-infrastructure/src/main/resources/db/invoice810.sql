CREATE TABLE IF NOT EXISTS edi_invoice810_config (
 partner_code VARCHAR(128) PRIMARY KEY,
 enabled BOOLEAN NOT NULL DEFAULT FALSE,
 auto_send BOOLEAN NOT NULL DEFAULT FALSE,
 token_hash VARCHAR(64) NOT NULL DEFAULT '',
 require_order_match BOOLEAN NOT NULL DEFAULT FALSE,
 amount_tolerance DECIMAL(18,4) NOT NULL DEFAULT 0.0100,
 updated_at BIGINT NOT NULL DEFAULT 0
);
CREATE TABLE IF NOT EXISTS edi_invoice810_workflow (
 partner_code VARCHAR(128) PRIMARY KEY,
 enabled BOOLEAN NOT NULL DEFAULT TRUE,
 revision INT NOT NULL DEFAULT 1,
 updated_at BIGINT NOT NULL DEFAULT 0
);
CREATE TABLE IF NOT EXISTS edi_invoice810_job (
 id VARCHAR(36) PRIMARY KEY,
 partner_code VARCHAR(128) NOT NULL,
 invoice_no VARCHAR(64) NOT NULL,
 po_number VARCHAR(128) NOT NULL DEFAULT '',
 asn_number VARCHAR(64) NOT NULL DEFAULT '',
 idempotency_key VARCHAR(128) NOT NULL,
 environment CHAR(1) NOT NULL DEFAULT 'P',
 payload_hash VARCHAR(64) NOT NULL,
 payload_json LONGTEXT NOT NULL,
 x12_body LONGTEXT NOT NULL,
 status VARCHAR(24) NOT NULL,
 event_id VARCHAR(36),
 total_amount DECIMAL(18,2) NOT NULL DEFAULT 0.00,
 currency_code VARCHAR(8) NOT NULL DEFAULT 'USD',
 line_count INT NOT NULL DEFAULT 0,
 mapping_profile VARCHAR(64) NOT NULL DEFAULT '',
 detail VARCHAR(1000) NOT NULL DEFAULT '',
 owner VARCHAR(36),
 lease_until BIGINT,
 created_at BIGINT NOT NULL,
 updated_at BIGINT NOT NULL,
 UNIQUE KEY uk_invoice810_env_no (partner_code, environment, invoice_no),
 UNIQUE KEY uk_invoice810_idem (partner_code, idempotency_key),
 INDEX idx_invoice810_po (partner_code, po_number, updated_at),
 INDEX idx_invoice810_status (status, created_at),
 INDEX idx_invoice810_event (partner_code, event_id, id)
);
CREATE TABLE IF NOT EXISTS edi_invoice810_attempt (
 id VARCHAR(36) PRIMARY KEY,
 job_id VARCHAR(36) NOT NULL,
 status VARCHAR(24) NOT NULL,
 event_id VARCHAR(36),
 detail VARCHAR(1000) NOT NULL,
 review_note VARCHAR(1000) NOT NULL,
 started_at BIGINT NOT NULL,
 finished_at BIGINT,
 INDEX idx_invoice810_attempt_job (job_id, started_at),
 INDEX idx_invoice810_attempt_event (event_id, job_id)
);

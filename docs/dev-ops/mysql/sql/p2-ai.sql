CREATE TABLE IF NOT EXISTS edi_sku_mapping (
 org_id VARCHAR(64) NOT NULL,
 partner_code VARCHAR(128) NOT NULL,
 external_sku VARCHAR(128) NOT NULL,
 upc VARCHAR(64) NOT NULL DEFAULT '',
 internal_sku VARCHAR(128) NOT NULL DEFAULT '',
 item_name VARCHAR(255) NOT NULL DEFAULT '',
 status VARCHAR(24) NOT NULL,
 confidence DOUBLE NOT NULL DEFAULT 0,
 confirmed_by VARCHAR(128) NOT NULL DEFAULT '',
 updated_at BIGINT NOT NULL,
 PRIMARY KEY (org_id, partner_code, external_sku),
 INDEX idx_sku_mapping_partner_status (org_id, partner_code, status)
);
CREATE TABLE IF NOT EXISTS edi_order850_risk_gate (
 id VARCHAR(64) NOT NULL,
 org_id VARCHAR(64) NOT NULL,
 job_id VARCHAR(128) NOT NULL,
 partner_code VARCHAR(128) NOT NULL,
 order_id VARCHAR(128) NOT NULL,
 status VARCHAR(24) NOT NULL,
 violations_json TEXT NOT NULL,
 ai_explanation TEXT NOT NULL,
 decided_by VARCHAR(128) NOT NULL DEFAULT '',
 decided_note VARCHAR(512) NOT NULL DEFAULT '',
 created_at BIGINT NOT NULL,
 decided_at BIGINT NULL,
 PRIMARY KEY (id),
 INDEX idx_850_risk_partner_job (org_id, partner_code, job_id),
 INDEX idx_850_risk_status (org_id, status, created_at)
);

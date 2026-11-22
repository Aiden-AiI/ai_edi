CREATE TABLE IF NOT EXISTS edi_rbac_user_role (
 id BIGINT AUTO_INCREMENT PRIMARY KEY,
 org_id VARCHAR(64) NOT NULL DEFAULT 'default',
 account VARCHAR(128) NOT NULL,
 role_code VARCHAR(32) NOT NULL,
 partner_scope VARCHAR(1024) NOT NULL DEFAULT '*',
 updated_by VARCHAR(128) NOT NULL,
 updated_at BIGINT NOT NULL,
 UNIQUE KEY uk_rbac_org_account (org_id, account)
);
CREATE TABLE IF NOT EXISTS edi_audit_log (
 id BIGINT AUTO_INCREMENT PRIMARY KEY,
 org_id VARCHAR(64) NOT NULL DEFAULT 'default',
 actor_account VARCHAR(128) NOT NULL,
 actor_role VARCHAR(32) NOT NULL,
 action VARCHAR(64) NOT NULL,
 resource_type VARCHAR(64) NOT NULL,
 resource_id VARCHAR(128) NOT NULL,
 partner_code VARCHAR(64) NOT NULL DEFAULT '',
 before_summary TEXT,
 after_summary TEXT,
 result VARCHAR(16) NOT NULL,
 trace_id VARCHAR(64) NOT NULL DEFAULT '',
 created_at BIGINT NOT NULL,
 INDEX idx_edi_audit_time (created_at),
 INDEX idx_edi_audit_actor (actor_account, created_at),
 INDEX idx_edi_audit_partner (partner_code, created_at)
);
CREATE TABLE IF NOT EXISTS edi_ai_usage_daily (
 usage_date VARCHAR(10) NOT NULL,
 org_id VARCHAR(64) NOT NULL DEFAULT 'default',
 provider_id VARCHAR(64) NOT NULL,
 capability_id VARCHAR(64) NOT NULL,
 prompt_tokens BIGINT NOT NULL DEFAULT 0,
 completion_tokens BIGINT NOT NULL DEFAULT 0,
 request_count BIGINT NOT NULL DEFAULT 0,
 updated_at BIGINT NOT NULL,
 PRIMARY KEY (usage_date, org_id, provider_id, capability_id),
 INDEX idx_ai_usage_org_date (org_id, usage_date)
);

CREATE TABLE IF NOT EXISTS edi_auth_user (
 id VARCHAR(64) PRIMARY KEY,
 org_id VARCHAR(64) NOT NULL DEFAULT 'default',
 account VARCHAR(128) NOT NULL,
 auth_source VARCHAR(16) NOT NULL DEFAULT 'LOCAL',
 display_name VARCHAR(128) NOT NULL,
 email VARCHAR(255) NOT NULL DEFAULT '',
 password_hash VARCHAR(255) NOT NULL DEFAULT '',
 status VARCHAR(24) NOT NULL DEFAULT 'PENDING',
 must_change_password BOOLEAN NOT NULL DEFAULT FALSE,
 failed_attempts INT NOT NULL DEFAULT 0,
 locked_until BIGINT NOT NULL DEFAULT 0,
 approved_by VARCHAR(128) NOT NULL DEFAULT '',
 approved_at BIGINT,
 last_login_at BIGINT,
 created_at BIGINT NOT NULL,
 updated_at BIGINT NOT NULL,
 UNIQUE KEY uk_auth_user_account_src (org_id, auth_source, account),
 INDEX idx_auth_user_status (org_id, status, updated_at)
);
CREATE TABLE IF NOT EXISTS edi_auth_invite (
 id VARCHAR(64) PRIMARY KEY,
 org_id VARCHAR(64) NOT NULL DEFAULT 'default',
 code_hash VARCHAR(128) NOT NULL,
 preset_role VARCHAR(32) NOT NULL DEFAULT 'OPERATOR',
 partner_scopes TEXT NOT NULL,
 max_uses INT NOT NULL DEFAULT 1,
 used_count INT NOT NULL DEFAULT 0,
 expires_at BIGINT NOT NULL,
 created_by VARCHAR(128) NOT NULL,
 created_at BIGINT NOT NULL,
 UNIQUE KEY uk_auth_invite_code (org_id, code_hash)
);
CREATE TABLE IF NOT EXISTS edi_auth_session (
 token_hash VARCHAR(128) PRIMARY KEY,
 org_id VARCHAR(64) NOT NULL DEFAULT 'default',
 account VARCHAR(128) NOT NULL,
 auth_source VARCHAR(16) NOT NULL DEFAULT 'LOCAL',
 display_name VARCHAR(128) NOT NULL,
 created_at BIGINT NOT NULL,
 expires_at BIGINT NOT NULL,
 sequence_no BIGINT NOT NULL DEFAULT 0,
 INDEX idx_auth_session_account (org_id, account),
 INDEX idx_auth_session_expires (expires_at)
);
CREATE TABLE IF NOT EXISTS edi_as2_inbound_dedup (
 partner_code VARCHAR(128) NOT NULL,
 message_id VARCHAR(255) NOT NULL,
 event_id VARCHAR(64) NOT NULL,
 payload_hash VARCHAR(128) NOT NULL,
 status VARCHAR(32) NOT NULL DEFAULT 'PROCESSING',
 reply_blob_key VARCHAR(255) NOT NULL DEFAULT '',
 created_at BIGINT NOT NULL,
 updated_at BIGINT NOT NULL,
 PRIMARY KEY (partner_code, message_id),
 INDEX idx_as2_dedup_event (event_id)
);
CREATE TABLE IF NOT EXISTS edi_ai_incident_playbook (
 id VARCHAR(64) PRIMARY KEY,
 org_id VARCHAR(64) NOT NULL DEFAULT 'default',
 automatic BOOLEAN NOT NULL DEFAULT TRUE,
 playbooks_json LONGTEXT NOT NULL,
 updated_at BIGINT NOT NULL
);
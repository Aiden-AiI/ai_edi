CREATE TABLE IF NOT EXISTS edi_workflow_webhook (
 partner_code VARCHAR(128) NOT NULL, workflow_code VARCHAR(64) NOT NULL, node_id VARCHAR(64) NOT NULL,
 authentication_required BOOLEAN NOT NULL, ip_restricted BOOLEAN NOT NULL, allowed_ips LONGTEXT NOT NULL,
 token_hash VARCHAR(64) NOT NULL, legacy_token BOOLEAN NOT NULL, public_base_url VARCHAR(500) NOT NULL,
 PRIMARY KEY(partner_code,workflow_code,node_id)
);

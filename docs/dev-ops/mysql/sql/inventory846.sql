CREATE TABLE IF NOT EXISTS edi_inventory846_config (
 partner_code VARCHAR(64) NOT NULL PRIMARY KEY,
 document_json LONGTEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS edi_inventory846_job (
 id VARCHAR(64) NOT NULL PRIMARY KEY,
 partner_code VARCHAR(64) NOT NULL,
 request_key VARCHAR(128) NOT NULL,
 filename VARCHAR(160) NOT NULL,
 sha256 VARCHAR(64) NOT NULL,
 body_bytes BIGINT NOT NULL,
 status VARCHAR(32) NOT NULL,
 item_count BIGINT NOT NULL,
 detail VARCHAR(1024) NOT NULL,
 event_id VARCHAR(64),
 owner VARCHAR(64),
 lease_until BIGINT,
 fencing_token BIGINT NOT NULL DEFAULT 0,
 created_at BIGINT NOT NULL,
 updated_at BIGINT NOT NULL,
 snapshot_json LONGTEXT NOT NULL,
 UNIQUE(partner_code,request_key),
 INDEX idx_inventory846_pending(status,created_at),
 INDEX idx_inventory846_event(partner_code,event_id),
 INDEX idx_inventory846_lease(status,lease_until)
);

CREATE TABLE IF NOT EXISTS edi_inventory846_artifact (
 id VARCHAR(64) NOT NULL PRIMARY KEY,
 partner_code VARCHAR(64) NOT NULL,
 job_id VARCHAR(64) NOT NULL,
 stage VARCHAR(32) NOT NULL,
 relative_path VARCHAR(256) NOT NULL,
 filename VARCHAR(160) NOT NULL,
 body_bytes BIGINT NOT NULL,
 sha256 VARCHAR(64) NOT NULL,
 UNIQUE(partner_code,job_id,stage)
);
CREATE TABLE IF NOT EXISTS edi_inventory846_file_link (
 log_id VARCHAR(64) NOT NULL PRIMARY KEY,
 artifact_id VARCHAR(64) NOT NULL
);

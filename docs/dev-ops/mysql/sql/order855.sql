CREATE TABLE IF NOT EXISTS edi_order855_config (
 partner_code VARCHAR(128) PRIMARY KEY, enabled BOOLEAN NOT NULL, auto_send BOOLEAN NOT NULL, token_hash VARCHAR(64) NOT NULL
);
CREATE TABLE IF NOT EXISTS edi_order855_job (
 id VARCHAR(36) PRIMARY KEY, partner_code VARCHAR(128) NOT NULL, order_id VARCHAR(50) NOT NULL,
 purchase_order VARCHAR(22) NOT NULL, payload_hash VARCHAR(64) NOT NULL,
 json_body LONGTEXT NOT NULL, x12_body LONGTEXT NOT NULL, status VARCHAR(24) NOT NULL,
 event_id VARCHAR(36), detail VARCHAR(1000) NOT NULL, owner VARCHAR(36), lease_until BIGINT,
 created_at BIGINT NOT NULL, updated_at BIGINT NOT NULL,
 environment CHAR(1) GENERATED ALWAYS AS (SUBSTRING(x12_body,103,1)),
 INDEX idx_archive_855_event (partner_code,event_id,id),
 CONSTRAINT uq_order855_environment UNIQUE (partner_code, environment, order_id)
);
CREATE TABLE IF NOT EXISTS edi_order855_attempt (
 id VARCHAR(36) PRIMARY KEY, job_id VARCHAR(36) NOT NULL, status VARCHAR(24) NOT NULL,
 event_id VARCHAR(36), detail VARCHAR(1000) NOT NULL, review_note VARCHAR(1000) NOT NULL, started_at BIGINT NOT NULL, finished_at BIGINT,
 INDEX idx_archive_855_attempt_event(event_id,job_id)
);

CREATE TABLE IF NOT EXISTS edi_order855_workflow (
 partner_code VARCHAR(128) PRIMARY KEY, enabled BOOLEAN NOT NULL, revision INT NOT NULL
);

INSERT INTO edi_order855_workflow(partner_code,enabled,revision) SELECT c.partner_code,TRUE,1 FROM edi_order855_config c WHERE NOT EXISTS (SELECT 1 FROM edi_order855_workflow w WHERE w.partner_code=c.partner_code);

SET @ddl := IF(NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='edi_order855_job' AND index_name='idx_archive_855_event'),'CREATE INDEX idx_archive_855_event ON edi_order855_job(partner_code,event_id,id)','SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl := IF(NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='edi_order855_attempt' AND index_name='idx_archive_855_attempt_event'),'CREATE INDEX idx_archive_855_attempt_event ON edi_order855_attempt(event_id,job_id)','SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

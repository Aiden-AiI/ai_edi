-- 850 concurrency tables; apply before disabling automatic schema initialization.
CREATE TABLE IF NOT EXISTS edi_850_job (
 id VARCHAR(64) PRIMARY KEY, source_id VARCHAR(64) NOT NULL, partner_code VARCHAR(64) NOT NULL,
 order_id VARCHAR(128) NOT NULL, usage_indicator VARCHAR(1) NOT NULL, payload_hash VARCHAR(64) NOT NULL,
 body_json LONGTEXT NOT NULL, status VARCHAR(32) NOT NULL, detail LONGTEXT NOT NULL, updated_at BIGINT NOT NULL,
 owner VARCHAR(64), lease_until BIGINT NOT NULL DEFAULT 0,
 CONSTRAINT uk_850_order UNIQUE(partner_code,usage_indicator,order_id),
 INDEX idx_850_job_partner_time(partner_code,updated_at,id),
 INDEX idx_850_job_status_time(status,updated_at,id),
 INDEX idx_850_job_source(source_id),
 INDEX idx_850_job_partner_status(partner_code,status,updated_at,id),
 INDEX idx_850_job_lease(status,lease_until)
);
CREATE TABLE IF NOT EXISTS edi_850_source (
 id VARCHAR(64) PRIMARY KEY, partner_code VARCHAR(64) NOT NULL, message_id VARCHAR(512) NOT NULL,
 status VARCHAR(32) NOT NULL, detail LONGTEXT NOT NULL, xml_data LONGTEXT, updated_at BIGINT NOT NULL,
 INDEX idx_850_source_partner_time(partner_code,updated_at,id)
);
CREATE TABLE IF NOT EXISTS edi_850_run (
 id VARCHAR(64) PRIMARY KEY, partner_code VARCHAR(64) NOT NULL, message_id VARCHAR(512) NOT NULL,
 revision INT NOT NULL, steps_json LONGTEXT NOT NULL, updated_at BIGINT NOT NULL,
 INDEX idx_850_run_partner_time(partner_code,updated_at,id)
);
CREATE TABLE IF NOT EXISTS edi_850_inbox (
 id VARCHAR(64) PRIMARY KEY, partner_code VARCHAR(64) NOT NULL, message_id VARCHAR(512) NOT NULL,
 status VARCHAR(32) NOT NULL, owner VARCHAR(64), lease_until BIGINT NOT NULL DEFAULT 0,
 available_at BIGINT NOT NULL DEFAULT 0, detail VARCHAR(1024), updated_at BIGINT NOT NULL,
 INDEX idx_850_inbox_queue(status,available_at,updated_at),
 INDEX idx_850_inbox_lease(status,lease_until)
);
CREATE TABLE IF NOT EXISTS edi_850_attempt (
 id VARCHAR(64) PRIMARY KEY, partner_code VARCHAR(64) NOT NULL, job_ids LONGTEXT NOT NULL,
 idempotency_key VARCHAR(64) NOT NULL, request_hash VARCHAR(64) NOT NULL,
 status VARCHAR(32) NOT NULL, detail LONGTEXT, started_at BIGINT NOT NULL, finished_at BIGINT,
 inflight_idempotency VARCHAR(192) GENERATED ALWAYS AS (
  CASE WHEN status = 'DISPATCHING' THEN CONCAT(partner_code, 0x1f, idempotency_key) ELSE NULL END
 ) STORED,
 UNIQUE KEY uk_850_attempt_inflight (inflight_idempotency),
 INDEX idx_850_attempt_partner_time(partner_code,started_at)
);
CREATE TABLE IF NOT EXISTS edi_850_migration (id VARCHAR(64) PRIMARY KEY, completed_at BIGINT NOT NULL);
CREATE TABLE IF NOT EXISTS edi_850_dispatch_slot (
 slot_key VARCHAR(128) PRIMARY KEY, owner VARCHAR(64), lease_until BIGINT NOT NULL DEFAULT 0,
 INDEX idx_850_slot_owner(owner)
);


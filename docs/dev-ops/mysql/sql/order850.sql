CREATE TABLE IF NOT EXISTS edi_850_job (
 id VARCHAR(64) PRIMARY KEY, source_id VARCHAR(64) NOT NULL, partner_code VARCHAR(64) NOT NULL,
 order_id VARCHAR(128) NOT NULL, usage_indicator VARCHAR(1) NOT NULL, payload_hash VARCHAR(64) NOT NULL,
 body_json LONGTEXT NOT NULL, status VARCHAR(32) NOT NULL, detail LONGTEXT NOT NULL, updated_at BIGINT NOT NULL,
 owner VARCHAR(64), lease_until BIGINT NOT NULL DEFAULT 0,
 account_code VARCHAR(64) NOT NULL DEFAULT '', business_key_hash VARCHAR(64),
 received_at BIGINT, business_created_at BIGINT, oms_created_at BIGINT,
 CONSTRAINT uk_850_order UNIQUE(partner_code,usage_indicator,order_id)
);
SET @ddl := IF(NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='edi_850_job' AND index_name='idx_850_job_partner_time'),'CREATE INDEX idx_850_job_partner_time ON edi_850_job(partner_code,updated_at,id)','SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl := IF(NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='edi_850_job' AND index_name='idx_850_job_status_time'),'CREATE INDEX idx_850_job_status_time ON edi_850_job(status,updated_at,id)','SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl := IF(NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='edi_850_job' AND index_name='idx_850_job_recv_cursor'),'CREATE INDEX idx_850_job_recv_cursor ON edi_850_job(partner_code,usage_indicator,received_at,id)','SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl := IF(NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='edi_850_job' AND index_name='idx_850_job_received_id'),'CREATE INDEX idx_850_job_received_id ON edi_850_job(received_at,id)','SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl := IF(NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='edi_850_job' AND index_name='idx_850_job_source'),'CREATE INDEX idx_850_job_source ON edi_850_job(source_id)','SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
CREATE TABLE IF NOT EXISTS edi_850_source (
 id VARCHAR(64) PRIMARY KEY, partner_code VARCHAR(64) NOT NULL, message_id VARCHAR(512) NOT NULL,
 status VARCHAR(32) NOT NULL, detail LONGTEXT NOT NULL, xml_data LONGTEXT, updated_at BIGINT NOT NULL
);
SET @ddl := IF(NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='edi_850_source' AND index_name='idx_850_source_partner_time'),'CREATE INDEX idx_850_source_partner_time ON edi_850_source(partner_code,updated_at,id)','SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
CREATE TABLE IF NOT EXISTS edi_850_run (
 id VARCHAR(64) PRIMARY KEY, partner_code VARCHAR(64) NOT NULL, message_id VARCHAR(512) NOT NULL,
 revision INT NOT NULL, steps_json LONGTEXT NOT NULL, updated_at BIGINT NOT NULL
);
SET @ddl := IF(NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='edi_850_run' AND index_name='idx_850_run_partner_time'),'CREATE INDEX idx_850_run_partner_time ON edi_850_run(partner_code,updated_at,id)','SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
CREATE TABLE IF NOT EXISTS edi_850_inbox (
 id VARCHAR(64) PRIMARY KEY, partner_code VARCHAR(64) NOT NULL, message_id VARCHAR(512) NOT NULL,
 status VARCHAR(32) NOT NULL, owner VARCHAR(64), lease_until BIGINT NOT NULL DEFAULT 0,
 available_at BIGINT NOT NULL DEFAULT 0, detail VARCHAR(1024), updated_at BIGINT NOT NULL
);
SET @ddl := IF(NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='edi_850_inbox' AND index_name='idx_850_inbox_queue'),'CREATE INDEX idx_850_inbox_queue ON edi_850_inbox(status,available_at,updated_at)','SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
CREATE TABLE IF NOT EXISTS edi_850_attempt (
 id VARCHAR(64) PRIMARY KEY, partner_code VARCHAR(64) NOT NULL, job_ids LONGTEXT NOT NULL,
 idempotency_key VARCHAR(64) NOT NULL, request_hash VARCHAR(64) NOT NULL,
 status VARCHAR(32) NOT NULL, detail LONGTEXT, started_at BIGINT NOT NULL, finished_at BIGINT,
 inflight_idempotency VARCHAR(192) GENERATED ALWAYS AS (
  CASE WHEN status = 'DISPATCHING' THEN CONCAT(partner_code, CHAR(31), idempotency_key) ELSE NULL END
 ),
 CONSTRAINT uk_850_attempt_inflight UNIQUE (inflight_idempotency)
);
SET @ddl := IF(NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='edi_850_attempt' AND index_name='idx_850_attempt_partner_time'),'CREATE INDEX idx_850_attempt_partner_time ON edi_850_attempt(partner_code,started_at)','SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
CREATE TABLE IF NOT EXISTS edi_850_migration (id VARCHAR(64) PRIMARY KEY, completed_at BIGINT NOT NULL);
CREATE TABLE IF NOT EXISTS edi_850_dispatch_slot (
 slot_key VARCHAR(128) PRIMARY KEY, owner VARCHAR(64), lease_until BIGINT NOT NULL DEFAULT 0
);

SET @ddl := IF(NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='edi_850_dispatch_slot' AND index_name='idx_850_slot_owner'),'CREATE INDEX idx_850_slot_owner ON edi_850_dispatch_slot(owner)','SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl := IF(NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='edi_850_job' AND index_name='idx_850_job_partner_status'),'CREATE INDEX idx_850_job_partner_status ON edi_850_job(partner_code,status,updated_at,id)','SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl := IF(NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='edi_850_job' AND index_name='idx_850_job_lease'),'CREATE INDEX idx_850_job_lease ON edi_850_job(status,lease_until)','SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl := IF(NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='edi_850_inbox' AND index_name='idx_850_inbox_lease'),'CREATE INDEX idx_850_inbox_lease ON edi_850_inbox(status,lease_until)','SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
CREATE TABLE IF NOT EXISTS edi_x12_config (partner_code VARCHAR(64) PRIMARY KEY, auto_reply_997 BOOLEAN NOT NULL, require_997 BOOLEAN NOT NULL, ack_timeout_minutes INT NOT NULL);
CREATE TABLE IF NOT EXISTS edi_x12_ack_task (id VARCHAR(64) PRIMARY KEY, partner_code VARCHAR(64) NOT NULL, source_id VARCHAR(64) NOT NULL, auto_reply BOOLEAN NOT NULL, status VARCHAR(32) NOT NULL, detail LONGTEXT, updated_at BIGINT NOT NULL, lease_until BIGINT NOT NULL DEFAULT 0, owner VARCHAR(64), generation BIGINT NOT NULL DEFAULT 0);
SET @ddl := IF(NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='edi_x12_ack_task' AND index_name='idx_x12_ack_queue'),'CREATE INDEX idx_x12_ack_queue ON edi_x12_ack_task(status,updated_at)','SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
CREATE TABLE IF NOT EXISTS edi_x12_ack_expected (id VARCHAR(64) PRIMARY KEY, partner_code VARCHAR(64) NOT NULL, event_id VARCHAR(64) NOT NULL, functional_id VARCHAR(8) NOT NULL, group_control VARCHAR(32) NOT NULL, usage_indicator VARCHAR(1) NOT NULL, status VARCHAR(32) NOT NULL, detail LONGTEXT, due_at BIGINT NOT NULL, updated_at BIGINT NOT NULL, transactions_json LONGTEXT);
SET @ddl := IF(NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='edi_x12_ack_expected' AND index_name='idx_x12_ack_expected_partner'),'CREATE INDEX idx_x12_ack_expected_partner ON edi_x12_ack_expected(partner_code,updated_at)','SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl := IF(NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='edi_x12_ack_expected' AND index_name='idx_x12_ack_expected_match'),'CREATE INDEX idx_x12_ack_expected_match ON edi_x12_ack_expected(partner_code,functional_id,group_control,status)','SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl := IF(NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='edi_x12_ack_expected' AND index_name='idx_x12_ack_expected_event'),'CREATE INDEX idx_x12_ack_expected_event ON edi_x12_ack_expected(event_id)','SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

CREATE TABLE IF NOT EXISTS edi_as2_event_index (
 id VARCHAR(64) PRIMARY KEY, partner_code VARCHAR(64) NOT NULL, direction VARCHAR(8) NOT NULL,
 message_id VARCHAR(512), payload_hash VARCHAR(64), status VARCHAR(40) NOT NULL,
 event_time BIGINT NOT NULL, doc_types VARCHAR(128) NOT NULL, event_json LONGTEXT NOT NULL
);
SET @ddl := IF(NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='edi_as2_event_index' AND index_name='idx_ai_event_time'),'CREATE INDEX idx_ai_event_time ON edi_as2_event_index(partner_code,event_time,id)','SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl := IF(NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='edi_as2_event_index' AND index_name='idx_ai_event_message'),'CREATE INDEX idx_ai_event_message ON edi_as2_event_index(partner_code,direction,message_id)','SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl := IF(NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='edi_as2_event_index' AND index_name='idx_ai_event_hash'),'CREATE INDEX idx_ai_event_hash ON edi_as2_event_index(partner_code,payload_hash)','SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
CREATE TABLE IF NOT EXISTS edi_event_order_link (
 event_id VARCHAR(64) NOT NULL, partner_code VARCHAR(64) NOT NULL, order_id VARCHAR(128) NOT NULL,
 PRIMARY KEY(event_id,order_id)
);
SET @ddl := IF(NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='edi_event_order_link' AND index_name='idx_ai_event_order'),'CREATE INDEX idx_ai_event_order ON edi_event_order_link(partner_code,order_id,event_id)','SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
CREATE TABLE IF NOT EXISTS edi_ai_record (
 id VARCHAR(64) PRIMARY KEY, kind VARCHAR(32) NOT NULL, partner_code VARCHAR(64) NOT NULL,
 revision INT NOT NULL DEFAULT 0, updated_at BIGINT NOT NULL, document_json LONGTEXT NOT NULL
);
SET @ddl := IF(NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='edi_ai_record' AND index_name='idx_ai_record_scope'),'CREATE INDEX idx_ai_record_scope ON edi_ai_record(kind,partner_code,updated_at)','SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
CREATE TABLE IF NOT EXISTS edi_ai_agent_execution_slot (
 task_id VARCHAR(64) PRIMARY KEY, conversation_id VARCHAR(64) NOT NULL, expires_at BIGINT NOT NULL
);
SET @ddl := IF(NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='edi_ai_agent_execution_slot' AND index_name='idx_ai_agent_execution_expiry'),'CREATE INDEX idx_ai_agent_execution_expiry ON edi_ai_agent_execution_slot(expires_at)','SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
CREATE TABLE IF NOT EXISTS edi_ai_record_archive (
 id VARCHAR(64) PRIMARY KEY, kind VARCHAR(32) NOT NULL, partner_code VARCHAR(64) NOT NULL,
 revision INT NOT NULL, updated_at BIGINT NOT NULL, document_json LONGTEXT NOT NULL,
 archived_at BIGINT NOT NULL, batch_id VARCHAR(64) NOT NULL,
 integrity_version INT NOT NULL DEFAULT 0
);
SET @ddl := IF(NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='edi_ai_record_archive' AND index_name='idx_ai_archive_scope'),'CREATE INDEX idx_ai_archive_scope ON edi_ai_record_archive(kind,partner_code,updated_at)','SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl := IF(NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='edi_ai_record_archive' AND index_name='idx_ai_archive_batch'),'CREATE INDEX idx_ai_archive_batch ON edi_ai_record_archive(batch_id)','SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
CREATE TABLE IF NOT EXISTS edi_ai_archive_digest (
 id VARCHAR(64) PRIMARY KEY, kind VARCHAR(32) NOT NULL, batch_id VARCHAR(64) NOT NULL,
 sha256 CHAR(64) NOT NULL, recorded_at BIGINT NOT NULL
);
SET @ddl := IF(NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='edi_ai_archive_digest' AND index_name='idx_ai_archive_digest_batch'),'CREATE INDEX idx_ai_archive_digest_batch ON edi_ai_archive_digest(batch_id,id)','SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

CREATE TABLE IF NOT EXISTS edi_as2_index_bootstrap (archive_key VARCHAR(64) PRIMARY KEY, projection_version INT NOT NULL, completed BOOLEAN NOT NULL);

CREATE TABLE IF NOT EXISTS edi_as2_event_type (event_id VARCHAR(64) NOT NULL,partner_code VARCHAR(64) NOT NULL,doc_type VARCHAR(3) NOT NULL,event_time BIGINT NOT NULL,PRIMARY KEY(event_id,doc_type));
SET @ddl := IF(NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='edi_as2_event_type' AND index_name='idx_event_type_page'),'CREATE INDEX idx_event_type_page ON edi_as2_event_type(partner_code,doc_type,event_time,event_id)','SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl := IF(NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='edi_as2_event_index' AND index_name='idx_event_direction_page'),'CREATE INDEX idx_event_direction_page ON edi_as2_event_index(partner_code,direction,event_time,id)','SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl := IF(NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='edi_as2_event_index' AND index_name='idx_event_status_page'),'CREATE INDEX idx_event_status_page ON edi_as2_event_index(partner_code,status,event_time,id)','SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

CREATE TABLE IF NOT EXISTS edi_as2_event_history (
 id VARCHAR(64) PRIMARY KEY, partner_code VARCHAR(64) NOT NULL, direction VARCHAR(8) NOT NULL,
 message_id VARCHAR(512), payload_hash VARCHAR(64), status VARCHAR(40) NOT NULL,
 event_time BIGINT NOT NULL, doc_types VARCHAR(128) NOT NULL, event_json LONGTEXT NOT NULL, archived_at BIGINT NOT NULL
);
SET @ddl := IF(NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='edi_as2_event_history' AND index_name='idx_hist_event_time'),'CREATE INDEX idx_hist_event_time ON edi_as2_event_history(partner_code,event_time,id)','SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl := IF(NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='edi_as2_event_history' AND index_name='idx_hist_event_message'),'CREATE INDEX idx_hist_event_message ON edi_as2_event_history(partner_code,direction,message_id)','SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl := IF(NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='edi_as2_event_history' AND index_name='idx_hist_event_hash'),'CREATE INDEX idx_hist_event_hash ON edi_as2_event_history(partner_code,payload_hash)','SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
CREATE TABLE IF NOT EXISTS edi_event_order_link_history (
 event_id VARCHAR(64) NOT NULL, partner_code VARCHAR(64) NOT NULL, order_id VARCHAR(128) NOT NULL,
 PRIMARY KEY(event_id,order_id)
);
SET @ddl := IF(NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='edi_event_order_link_history' AND index_name='idx_hist_event_order'),'CREATE INDEX idx_hist_event_order ON edi_event_order_link_history(partner_code,order_id,event_id)','SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
CREATE TABLE IF NOT EXISTS edi_as2_event_type_history(event_id VARCHAR(64) NOT NULL,partner_code VARCHAR(64) NOT NULL,doc_type VARCHAR(3) NOT NULL,event_time BIGINT NOT NULL,PRIMARY KEY(event_id,doc_type));
SET @ddl := IF(NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='edi_as2_event_type_history' AND index_name='idx_hist_type_page'),'CREATE INDEX idx_hist_type_page ON edi_as2_event_type_history(partner_code,doc_type,event_time,event_id)','SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl := IF(NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='edi_as2_event_history' AND index_name='idx_hist_direction_page'),'CREATE INDEX idx_hist_direction_page ON edi_as2_event_history(partner_code,direction,event_time,id)','SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl := IF(NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='edi_as2_event_history' AND index_name='idx_hist_status_page'),'CREATE INDEX idx_hist_status_page ON edi_as2_event_history(partner_code,status,event_time,id)','SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl := IF(NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='edi_as2_event_index' AND index_name='idx_archive_event_scan'),'CREATE INDEX idx_archive_event_scan ON edi_as2_event_index(event_time,id)','SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
CREATE TABLE IF NOT EXISTS edi_archive_control(id VARCHAR(16) PRIMARY KEY,enabled BOOLEAN NOT NULL,hot_days INT NOT NULL,batch_size INT NOT NULL,interval_ms BIGINT NOT NULL,preview_days INT NOT NULL,revision BIGINT NOT NULL,owner VARCHAR(64),lease_until BIGINT NOT NULL DEFAULT 0,last_run BIGINT NOT NULL DEFAULT 0,last_events INT NOT NULL DEFAULT 0,last_ports INT NOT NULL DEFAULT 0,last_scanned INT NOT NULL DEFAULT 0,last_skipped INT NOT NULL DEFAULT 0,last_error VARCHAR(512) NOT NULL DEFAULT '');
CREATE TABLE IF NOT EXISTS edi_archive_scan(kind VARCHAR(16) PRIMARY KEY,event_time BIGINT,id VARCHAR(64));

SET @ddl := IF(NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='edi_850_job' AND index_name='idx_850_archive_order'),'CREATE INDEX idx_850_archive_order ON edi_850_job(partner_code,order_id,id)','SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

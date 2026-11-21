CREATE TABLE IF NOT EXISTS edi_workflow_port_log (
 id VARCHAR(64) PRIMARY KEY,
 partner_code VARCHAR(64) NOT NULL,
 workflow_code VARCHAR(32) NOT NULL,
 node_id VARCHAR(64) NOT NULL,
 port VARCHAR(16) NOT NULL,
 side VARCHAR(8) NOT NULL,
 execution_id VARCHAR(128) NOT NULL,
 reference_value VARCHAR(256) NOT NULL,
 format VARCHAR(16) NOT NULL,
 status VARCHAR(32) NOT NULL,
 event_time BIGINT NOT NULL,
 revision INT NOT NULL,
 origin VARCHAR(16) NOT NULL,
 detail VARCHAR(1024) NOT NULL,
 body_bytes INT NOT NULL,
 sha256 VARCHAR(64) NOT NULL,
 body LONGTEXT,
 payload_base64 LONGTEXT,
 INDEX idx_port_log_page (partner_code, workflow_code, port, side, event_time),
 INDEX idx_port_node_page (partner_code,workflow_code,port,side,node_id,event_time,id),
 INDEX idx_port_reference (partner_code,workflow_code,reference_value,execution_id),
 INDEX idx_port_log_execution (partner_code, workflow_code, port, side, execution_id, origin)
);
CREATE TABLE IF NOT EXISTS edi_workflow_port_execution_link (
 partner_code VARCHAR(64) NOT NULL,
 workflow_code VARCHAR(32) NOT NULL,
 execution_id VARCHAR(128) NOT NULL,
 related_execution_id VARCHAR(128) NOT NULL,
 PRIMARY KEY (partner_code, workflow_code, execution_id, related_execution_id)
);

CREATE TABLE IF NOT EXISTS edi_workflow_port_payload (log_id VARCHAR(64) PRIMARY KEY, payload_hash VARCHAR(64) NOT NULL, INDEX idx_port_payload_hash(payload_hash));

SET @ddl := IF(NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='edi_workflow_port_log' AND index_name='idx_port_node_page'),'CREATE INDEX idx_port_node_page ON edi_workflow_port_log(partner_code,workflow_code,port,side,node_id,event_time,id)','SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl := IF(NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='edi_workflow_port_log' AND index_name='idx_port_reference'),'CREATE INDEX idx_port_reference ON edi_workflow_port_log(partner_code,workflow_code,reference_value,execution_id)','SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

CREATE TABLE IF NOT EXISTS edi_workflow_history_state(partner_code VARCHAR(64) NOT NULL,workflow_code VARCHAR(32) NOT NULL,completed BOOLEAN NOT NULL,PRIMARY KEY(partner_code,workflow_code));

CREATE TABLE IF NOT EXISTS edi_workflow_port_log_history (
 id VARCHAR(64) PRIMARY KEY,
 partner_code VARCHAR(64) NOT NULL,
 workflow_code VARCHAR(32) NOT NULL,
 node_id VARCHAR(64) NOT NULL,
 port VARCHAR(16) NOT NULL,
 side VARCHAR(8) NOT NULL,
 execution_id VARCHAR(128) NOT NULL,
 reference_value VARCHAR(256) NOT NULL,
 format VARCHAR(16) NOT NULL,
 status VARCHAR(32) NOT NULL,
 event_time BIGINT NOT NULL,
 revision INT NOT NULL,
 origin VARCHAR(16) NOT NULL,
 detail VARCHAR(1024) NOT NULL,
 body_bytes INT NOT NULL,
 sha256 VARCHAR(64) NOT NULL,
 body LONGTEXT,
 payload_base64 LONGTEXT,
 archived_at BIGINT NOT NULL,
 INDEX idx_hist_port_log_page (partner_code, workflow_code, port, side, event_time),
 INDEX idx_hist_port_node_page (partner_code,workflow_code,port,side,node_id,event_time,id),
 INDEX idx_hist_port_reference (partner_code,workflow_code,reference_value,execution_id),
 INDEX idx_hist_port_log_execution (partner_code, workflow_code, port, side, execution_id, origin)
);

SET @ddl := IF(NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='edi_workflow_port_log' AND index_name='idx_archive_port_scan'),'CREATE INDEX idx_archive_port_scan ON edi_workflow_port_log(event_time,id)','SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

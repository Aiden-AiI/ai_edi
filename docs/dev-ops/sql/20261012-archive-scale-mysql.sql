-- MySQL additive migration. Select the intended database and back it up before execution.
-- Existing AS2/port tables must already exist. Does not migrate files or remove original bodies.
CREATE TABLE IF NOT EXISTS edi_as2_index_bootstrap (archive_key VARCHAR(64) PRIMARY KEY, projection_version INT NOT NULL, completed BOOLEAN NOT NULL);
CREATE TABLE IF NOT EXISTS edi_as2_event_type (event_id VARCHAR(64) NOT NULL,partner_code VARCHAR(64) NOT NULL,doc_type VARCHAR(3) NOT NULL,event_time BIGINT NOT NULL,PRIMARY KEY(event_id,doc_type));
CREATE TABLE IF NOT EXISTS edi_workflow_port_payload (log_id VARCHAR(64) PRIMARY KEY,payload_hash VARCHAR(64) NOT NULL,INDEX idx_port_payload_hash(payload_hash));
CREATE TABLE IF NOT EXISTS edi_workflow_history_state (partner_code VARCHAR(64) NOT NULL,workflow_code VARCHAR(32) NOT NULL,completed BOOLEAN NOT NULL,PRIMARY KEY(partner_code,workflow_code));

-- MySQL has no CREATE INDEX IF NOT EXISTS. Check each index name before adding it.
-- Large-table DDL can wait on metadata locks and consume IO; schedule and monitor separately.
SET @edi_scale_ddl = IF((SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='edi_as2_event_type' AND index_name='idx_event_type_page')=0, 'CREATE INDEX idx_event_type_page ON edi_as2_event_type(partner_code,doc_type,event_time,event_id)', 'SELECT 1');
PREPARE edi_scale_stmt FROM @edi_scale_ddl;
EXECUTE edi_scale_stmt;
DEALLOCATE PREPARE edi_scale_stmt;

SET @edi_scale_ddl = IF((SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='edi_as2_event_index' AND index_name='idx_event_direction_page')=0, 'CREATE INDEX idx_event_direction_page ON edi_as2_event_index(partner_code,direction,event_time,id)', 'SELECT 1');
PREPARE edi_scale_stmt FROM @edi_scale_ddl;
EXECUTE edi_scale_stmt;
DEALLOCATE PREPARE edi_scale_stmt;

SET @edi_scale_ddl = IF((SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='edi_as2_event_index' AND index_name='idx_event_status_page')=0, 'CREATE INDEX idx_event_status_page ON edi_as2_event_index(partner_code,status,event_time,id)', 'SELECT 1');
PREPARE edi_scale_stmt FROM @edi_scale_ddl;
EXECUTE edi_scale_stmt;
DEALLOCATE PREPARE edi_scale_stmt;

SET @edi_scale_ddl = IF((SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='edi_workflow_port_log' AND index_name='idx_port_node_page')=0, 'CREATE INDEX idx_port_node_page ON edi_workflow_port_log(partner_code,workflow_code,port,side,node_id,event_time,id)', 'SELECT 1');
PREPARE edi_scale_stmt FROM @edi_scale_ddl;
EXECUTE edi_scale_stmt;
DEALLOCATE PREPARE edi_scale_stmt;

SET @edi_scale_ddl = IF((SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='edi_workflow_port_log' AND index_name='idx_port_reference')=0, 'CREATE INDEX idx_port_reference ON edi_workflow_port_log(partner_code,workflow_code,reference_value,execution_id)', 'SELECT 1');
PREPARE edi_scale_stmt FROM @edi_scale_ddl;
EXECUTE edi_scale_stmt;
DEALLOCATE PREPARE edi_scale_stmt;


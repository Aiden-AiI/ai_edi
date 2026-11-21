-- Generated from resource/db/order850.sql by scripts/check-schema-baseline.py --write.
-- MySQL-native inline indexes preserve repeatable CREATE TABLE IF NOT EXISTS.
CREATE TABLE IF NOT EXISTS edi_as2_event_index (
 id VARCHAR(64) PRIMARY KEY, partner_code VARCHAR(64) NOT NULL, direction VARCHAR(8) NOT NULL,
 message_id VARCHAR(512), payload_hash VARCHAR(64), status VARCHAR(40) NOT NULL,
 event_time BIGINT NOT NULL, doc_types VARCHAR(128) NOT NULL, event_json LONGTEXT NOT NULL,
 INDEX idx_ai_event_time(partner_code,event_time,id),
 INDEX idx_ai_event_message(partner_code,direction,message_id),
 INDEX idx_ai_event_hash(partner_code,payload_hash),
 INDEX idx_event_direction_page(partner_code,direction,event_time,id),
 INDEX idx_event_status_page(partner_code,status,event_time,id),
 INDEX idx_archive_event_scan(event_time,id)
);
CREATE TABLE IF NOT EXISTS edi_event_order_link (
 event_id VARCHAR(64) NOT NULL, partner_code VARCHAR(64) NOT NULL, order_id VARCHAR(128) NOT NULL,
 PRIMARY KEY(event_id,order_id),
 INDEX idx_ai_event_order(partner_code,order_id,event_id)
);
CREATE TABLE IF NOT EXISTS edi_ai_record (
 id VARCHAR(64) PRIMARY KEY, kind VARCHAR(32) NOT NULL, partner_code VARCHAR(64) NOT NULL,
 revision INT NOT NULL DEFAULT 0, updated_at BIGINT NOT NULL, document_json LONGTEXT NOT NULL,
 INDEX idx_ai_record_scope(kind,partner_code,updated_at)
);

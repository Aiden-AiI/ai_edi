-- Explicit opt-in migration; never included by legacy bootstrap.
-- New namespace avoids MIG-005 and the earlier proposed schema.
CREATE TABLE IF NOT EXISTS gw_v1_definition (
 workflow_key VARCHAR(65) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
 draft_version INT NOT NULL, draft_json JSON NOT NULL, published_version INT NULL,
 enabled BOOLEAN NOT NULL DEFAULT FALSE, CHECK(draft_version > 0)
) ENGINE=InnoDB COMMENT='GW_V1_ISOLATED_TEST';
CREATE TABLE IF NOT EXISTS gw_v1_revision (
 workflow_key VARCHAR(65) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 revision INT NOT NULL, definition_json JSON NOT NULL, digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 PRIMARY KEY(workflow_key,revision), FOREIGN KEY(workflow_key) REFERENCES gw_v1_definition(workflow_key), CHECK(revision>0)
) ENGINE=InnoDB COMMENT='GW_V1_ISOLATED_TEST';
CREATE TABLE IF NOT EXISTS gw_v1_schema (
 schema_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL, revision INT NOT NULL,
 document_json JSON NOT NULL, PRIMARY KEY(schema_id,revision), CHECK(revision>0)
) ENGINE=InnoDB COMMENT='GW_V1_ISOLATED_TEST';
CREATE TABLE IF NOT EXISTS gw_v1_artifact (
 digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
 media_type VARCHAR(64) NOT NULL, byte_count INT NOT NULL, CHECK(byte_count>=0 AND byte_count<=1048576)
) ENGINE=InnoDB COMMENT='GW_V1_ISOLATED_TEST';
CREATE TABLE IF NOT EXISTS gw_v1_execution (
 execution_id CHAR(64) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
 workflow_key VARCHAR(65) CHARACTER SET ascii COLLATE ascii_bin NOT NULL, revision INT NOT NULL,
 idempotency_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 input_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 trigger_ref JSON NOT NULL, state VARCHAR(24) NOT NULL, version BIGINT NOT NULL DEFAULT 0,
 created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 UNIQUE KEY uk_gw_v1_idempotency(workflow_key,revision,idempotency_digest),
 FOREIGN KEY(workflow_key,revision) REFERENCES gw_v1_revision(workflow_key,revision),
 CHECK(state IN ('RUNNING','SUCCESS','FAILED','RETRYABLE','WAITING_EXTERNAL','UNCONFIRMED')),
 KEY ix_gw_v1_recovery(state,created_at,execution_id)
) ENGINE=InnoDB COMMENT='GW_V1_ISOLATED_TEST';
CREATE TABLE IF NOT EXISTS gw_v1_attempt (
 execution_id CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 node_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL, attempt_no INT NOT NULL,
 operation_id CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 state VARCHAR(24) NOT NULL, effectful BOOLEAN NOT NULL, input_ref JSON NOT NULL,
 result_json JSON NULL, evidence_ref JSON NULL,
 PRIMARY KEY(execution_id,node_id,attempt_no), FOREIGN KEY(execution_id) REFERENCES gw_v1_execution(execution_id),
 CHECK(attempt_no>0), CHECK(state IN ('RUNNING','SUCCESS','FAILED','RETRYABLE','WAITING_EXTERNAL','UNCONFIRMED','SKIPPED'))
) ENGINE=InnoDB COMMENT='GW_V1_ISOLATED_TEST';
CREATE TABLE IF NOT EXISTS gw_v1_audit (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY, execution_id CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 node_id VARCHAR(64) NULL, action VARCHAR(64) NOT NULL, detail_json JSON NOT NULL,
 created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 FOREIGN KEY(execution_id) REFERENCES gw_v1_execution(execution_id)
) ENGINE=InnoDB COMMENT='GW_V1_ISOLATED_TEST';
CREATE TABLE IF NOT EXISTS gw_v1_counter (
 counter_id VARCHAR(32) PRIMARY KEY, next_value BIGINT NOT NULL, CHECK(next_value>0 AND next_value<=1000000000)
) ENGINE=InnoDB COMMENT='GW_V1_ISOLATED_TEST';
INSERT IGNORE INTO gw_v1_counter VALUES ('test-x12',1);

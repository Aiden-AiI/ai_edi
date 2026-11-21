-- DESIGN ONLY. Not wired into database bootstrap or runtime.
-- Must pass isolated native MySQL 8 DDL/transaction/claim tests before adoption.
-- No Invoice810 table; existing specialized queues remain unchanged.
CREATE TABLE generic_workflow_definition (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  partner_code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  workflow_code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  draft_revision INT UNSIGNED NOT NULL DEFAULT 0,
  published_revision INT UNSIGNED NULL,
  state VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  draft_json JSON NOT NULL,
  updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  PRIMARY KEY (id), UNIQUE KEY uk_workflow_partner_code (partner_code, workflow_code),
  CONSTRAINT ck_workflow_state CHECK (state IN ('DRAFT','VALIDATED','PUBLISHED','DISABLED'))
) ENGINE=InnoDB;
CREATE TABLE generic_workflow_revision (
  workflow_id BIGINT UNSIGNED NOT NULL,
  revision INT UNSIGNED NOT NULL,
  definition_json JSON NOT NULL,
  content_sha256 BINARY(32) NOT NULL,
  published_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  PRIMARY KEY (workflow_id, revision),
  CONSTRAINT fk_generic_revision_definition FOREIGN KEY (workflow_id) REFERENCES generic_workflow_definition(id)
) ENGINE=InnoDB;
-- Published definition/schema rows are insert-only at repository and database permission boundaries.
CREATE TABLE generic_transaction_schema_revision (
  schema_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  revision INT UNSIGNED NOT NULL,
  layer VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  document_json JSON NOT NULL,
  content_sha256 BINARY(32) NOT NULL,
  PRIMARY KEY (schema_id, revision),
  CONSTRAINT ck_generic_schema_layer CHECK (layer IN ('STANDARD','PARTNER_IG','INTERNAL_JSON'))
) ENGINE=InnoDB;
CREATE TABLE generic_workflow_execution (
  execution_id BINARY(32) NOT NULL,
  workflow_id BIGINT UNSIGNED NOT NULL,
  revision INT UNSIGNED NOT NULL,
  idempotency_sha256 BINARY(32) NOT NULL,
  input_sha256 BINARY(32) NOT NULL,
  state VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  trigger_artifact_sha256 BINARY(32) NOT NULL,
  owner VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
  lease_until TIMESTAMP(6) NULL,
  started_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  ended_at TIMESTAMP(6) NULL,
  error_evidence_json JSON NULL,
  PRIMARY KEY (execution_id),
  UNIQUE KEY uk_generic_execution_idempotency (workflow_id, revision, idempotency_sha256),
  KEY ix_generic_execution_history (workflow_id, started_at, execution_id),
  CONSTRAINT fk_generic_execution_revision FOREIGN KEY (workflow_id, revision) REFERENCES generic_workflow_revision(workflow_id, revision),
  CONSTRAINT ck_generic_execution_state CHECK (state IN ('RUNNING','SUCCESS','FAILED','RETRYABLE','WAITING_EXTERNAL','UNCONFIRMED'))
) ENGINE=InnoDB;
CREATE TABLE generic_node_attempt (
  execution_id BINARY(32) NOT NULL,
  node_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  attempt_no INT UNSIGNED NOT NULL,
  state VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  input_artifact_sha256 BINARY(32) NULL,
  output_artifact_sha256 BINARY(32) NULL,
  evidence_json JSON NULL,
  started_at TIMESTAMP(6) NULL,
  ended_at TIMESTAMP(6) NULL,
  PRIMARY KEY (execution_id, node_id, attempt_no),
  CONSTRAINT fk_generic_node_execution FOREIGN KEY (execution_id) REFERENCES generic_workflow_execution(execution_id)
) ENGINE=InnoDB;
-- Artifact contents stay in controlled file/object storage. Shared store integration TBD.
CREATE TABLE generic_execution_artifact (
  content_sha256 BINARY(32) NOT NULL,
  storage_key VARCHAR(255) NOT NULL,
  media_type VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  byte_count BIGINT UNSIGNED NOT NULL,
  PRIMARY KEY (content_sha256)
) ENGINE=InnoDB;
-- Future claims/terminal CAS must follow existing owner/lease patterns.
-- UNCONFIRMED must never be selected by retry/claim queries.

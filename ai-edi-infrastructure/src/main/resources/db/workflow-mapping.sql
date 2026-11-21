CREATE TABLE IF NOT EXISTS edi_workflow_mapping (
  partner_code VARCHAR(64) NOT NULL,
  workflow_code VARCHAR(16) NOT NULL,
  revision INT NOT NULL,
  config_json LONGTEXT NOT NULL,
  updated_at BIGINT NOT NULL,
  PRIMARY KEY (partner_code, workflow_code)
);

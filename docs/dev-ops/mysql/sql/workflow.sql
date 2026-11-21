CREATE TABLE IF NOT EXISTS edi_workflow_design (
 partner_code VARCHAR(64) NOT NULL, workflow_code VARCHAR(32) NOT NULL,
 revision INT NOT NULL, draft_json LONGTEXT NOT NULL, published_json LONGTEXT,
 updated_at BIGINT NOT NULL,
 PRIMARY KEY(partner_code,workflow_code)
);

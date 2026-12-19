-- M-B4 自定义业务对账基线表（6 张）。
-- 所有索引均采用 CREATE TABLE 内联写法，确保 MySQL 8.0 与 H2 (MODE=MySQL) 语法一致且可幂等重复执行。

CREATE TABLE IF NOT EXISTS edi_reconcile_scheme (
 id VARCHAR(64) PRIMARY KEY,
 org_id VARCHAR(64) NOT NULL,
 partner_code VARCHAR(64) NOT NULL,
 environment VARCHAR(16) NOT NULL,
 name VARCHAR(128) NOT NULL,
 dataset_type VARCHAR(32) NOT NULL,
 enabled TINYINT UNSIGNED NOT NULL DEFAULT 1,
 active_version INT NOT NULL DEFAULT 0,
 created_by VARCHAR(64) NOT NULL,
 created_at BIGINT NOT NULL,
 updated_at BIGINT NOT NULL,
 UNIQUE uk_rec_scheme_name(org_id, partner_code, environment, name),
 INDEX idx_rec_scheme_partner(org_id, partner_code, enabled)
);

CREATE TABLE IF NOT EXISTS edi_reconcile_scheme_version (
 id VARCHAR(64) PRIMARY KEY,
 scheme_id VARCHAR(64) NOT NULL,
 org_id VARCHAR(64) NOT NULL,
 version INT NOT NULL,
 status VARCHAR(16) NOT NULL,
 content_hash VARCHAR(64) NOT NULL,
 account_binding_ids_json LONGTEXT NOT NULL,
 time_field VARCHAR(32) NOT NULL,
 overlap_minutes INT NOT NULL DEFAULT 0,
 connection_ref_json LONGTEXT NOT NULL,
 external_query_json LONGTEXT NOT NULL,
 pagination_trust_tier VARCHAR(32) NOT NULL,
 key_rules_json LONGTEXT NOT NULL,
 field_rules_json LONGTEXT NOT NULL,
 created_by VARCHAR(64) NOT NULL,
 created_at BIGINT NOT NULL,
 published_at BIGINT,
 UNIQUE uk_rec_sv(scheme_id, version),
 INDEX idx_rec_sv_org(org_id, scheme_id, status)
);

CREATE TABLE IF NOT EXISTS edi_reconcile_run (
 id VARCHAR(64) PRIMARY KEY,
 org_id VARCHAR(64) NOT NULL,
 scheme_id VARCHAR(64) NOT NULL,
 scheme_version INT NOT NULL,
 partner_code VARCHAR(64) NOT NULL,
 environment VARCHAR(16) NOT NULL,
 account_code VARCHAR(64) NOT NULL DEFAULT '',
 window_start BIGINT NOT NULL,
 window_end BIGINT NOT NULL,
 time_field VARCHAR(32) NOT NULL,
 run_key VARCHAR(128) NOT NULL,
 revision INT NOT NULL DEFAULT 1,
 status VARCHAR(24) NOT NULL,
 completeness_status VARCHAR(32) NOT NULL,
 local_count BIGINT NOT NULL DEFAULT 0,
 external_count BIGINT NOT NULL DEFAULT 0,
 matched_count BIGINT NOT NULL DEFAULT 0,
 diff_count BIGINT NOT NULL DEFAULT 0,
 legacy_gap_count BIGINT NOT NULL DEFAULT 0,
 missing_order_allowed TINYINT UNSIGNED NOT NULL DEFAULT 0,
 error_summary VARCHAR(512) NOT NULL DEFAULT '',
 started_by VARCHAR(64) NOT NULL,
 started_at BIGINT NOT NULL,
 finished_at BIGINT,
 updated_at BIGINT NOT NULL,
 INDEX idx_rec_run_scope(org_id, partner_code, scheme_id, started_at),
 INDEX idx_rec_run_dedup(org_id, run_key, status)
);

CREATE TABLE IF NOT EXISTS edi_reconcile_checkpoint (
 id VARCHAR(64) PRIMARY KEY,
 run_id VARCHAR(64) NOT NULL,
 side VARCHAR(16) NOT NULL,
 cursor_token VARCHAR(512),
 page_num INT NOT NULL DEFAULT 0,
 snapshot_token VARCHAR(256),
 fetched_count BIGINT NOT NULL DEFAULT 0,
 last_key VARCHAR(256),
 status VARCHAR(16) NOT NULL,
 updated_at BIGINT NOT NULL,
 UNIQUE uk_rec_cp(run_id, side)
);

-- 故意不对 (run_id, side, biz_key) 建唯一约束，确保多条重复 PO 候选记录完整保留以识别 MULTI_CANDIDATE。
CREATE TABLE IF NOT EXISTS edi_reconcile_staged_record (
 id VARCHAR(64) PRIMARY KEY,
 run_id VARCHAR(64) NOT NULL,
 org_id VARCHAR(64) NOT NULL,
 side VARCHAR(16) NOT NULL,
 account_code VARCHAR(64) NOT NULL DEFAULT '',
 source_record_id VARCHAR(128) NOT NULL,
 biz_key VARCHAR(256) NOT NULL,
 record_time BIGINT,
 content_hash VARCHAR(64) NOT NULL,
 normalized_json LONGTEXT NOT NULL,
 raw_summary_json LONGTEXT,
 expires_at BIGINT NOT NULL,
 created_at BIGINT NOT NULL,
 UNIQUE uk_rec_stage_src(run_id, side, source_record_id),
 INDEX idx_rec_stage_key(run_id, biz_key, side),
 INDEX idx_rec_stage_ttl(expires_at)
);

CREATE TABLE IF NOT EXISTS edi_reconcile_diff (
 id VARCHAR(64) PRIMARY KEY,
 run_id VARCHAR(64) NOT NULL,
 org_id VARCHAR(64) NOT NULL,
 partner_code VARCHAR(64) NOT NULL,
 environment VARCHAR(16) NOT NULL,
 account_code VARCHAR(64) NOT NULL DEFAULT '',
 biz_key VARCHAR(256) NOT NULL,
 diff_type VARCHAR(32) NOT NULL,
 severity VARCHAR(16) NOT NULL,
 status VARCHAR(24) NOT NULL,
 version BIGINT NOT NULL DEFAULT 1,
 local_snapshot_json LONGTEXT,
 external_snapshot_json LONGTEXT,
 field_diffs_json LONGTEXT NOT NULL,
 exception_case_id VARCHAR(64),
 note VARCHAR(512),
 resolved_by VARCHAR(64),
 resolved_at BIGINT,
 created_at BIGINT NOT NULL,
 updated_at BIGINT NOT NULL,
 INDEX idx_rec_diff_run(org_id, run_id, status, diff_type),
 INDEX idx_rec_diff_partner(org_id, partner_code, status, updated_at)
);

CREATE TABLE IF NOT EXISTS edi_metrics_rollup (
 granularity VARCHAR(8) NOT NULL,
 bucket_start BIGINT NOT NULL,
 partner_code VARCHAR(128) NOT NULL,
 doc_type VARCHAR(16) NOT NULL,
 direction VARCHAR(16) NOT NULL,
 total_count BIGINT NOT NULL DEFAULT 0,
 success_count BIGINT NOT NULL DEFAULT 0,
 failed_count BIGINT NOT NULL DEFAULT 0,
 unconfirmed_count BIGINT NOT NULL DEFAULT 0,
 updated_at BIGINT NOT NULL,
 PRIMARY KEY (granularity, bucket_start, partner_code, doc_type, direction),
 INDEX idx_metrics_rollup_bucket (granularity, bucket_start)
);
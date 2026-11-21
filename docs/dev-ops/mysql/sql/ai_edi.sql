-- 库由 docker-compose 的 MYSQL_DATABASE 创建；本脚本同时被 infrastructure 模块的 H2（MySQL 模式）测试加载，
-- 只能使用两边都支持的语法，索引名需全库唯一。

-- ---------------------------------------------------------------
-- partner：交易伙伴、证书、单据规则
-- ---------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `edi_partner` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `partner_code` VARCHAR(32) NOT NULL COMMENT '伙伴编码，如 NWD',
  `partner_name` VARCHAR(128) NOT NULL,
  `status` TINYINT NOT NULL DEFAULT 1 COMMENT '0 停用 1 启用',
  `mode` VARCHAR(16) NOT NULL DEFAULT 'SHADOW' COMMENT 'SHADOW / LIVE',
  `as2_id` VARCHAR(128) NOT NULL COMMENT '伙伴 AS2 ID',
  `self_as2_id` VARCHAR(128) NOT NULL COMMENT '本方 AS2 ID',
  `as2_url` VARCHAR(512) NOT NULL COMMENT '伙伴接收 URL',
  `sign_algorithm` VARCHAR(32) NOT NULL DEFAULT 'SHA-256',
  `encrypt_algorithm` VARCHAR(32) NOT NULL DEFAULT 'AES256_CBC',
  `compress` TINYINT NOT NULL DEFAULT 0,
  `mdn_mode` VARCHAR(16) NOT NULL DEFAULT 'SYNC' COMMENT 'NONE / SYNC / ASYNC',
  `mdn_signed` TINYINT NOT NULL DEFAULT 1,
  `connect_timeout_ms` INT NOT NULL DEFAULT 30000,
  `read_timeout_ms` INT NOT NULL DEFAULT 120000,
  `isa_qualifier` VARCHAR(2) NOT NULL COMMENT '伙伴 ISA 限定符',
  `isa_id` VARCHAR(15) NOT NULL COMMENT '伙伴 ISA ID',
  `self_isa_qualifier` VARCHAR(2) NOT NULL,
  `self_isa_id` VARCHAR(15) NOT NULL,
  `gs_id` VARCHAR(15) NOT NULL COMMENT '伙伴 GS ID',
  `self_gs_id` VARCHAR(15) NOT NULL,
  `x12_version` VARCHAR(12) NOT NULL DEFAULT '00401',
  `gs_version` VARCHAR(12) NOT NULL DEFAULT '004010',
  `usage_indicator` CHAR(1) NOT NULL DEFAULT 'P' COMMENT 'P 生产 / T 测试',
  `element_separator` CHAR(1) NOT NULL DEFAULT '*',
  `segment_terminator` CHAR(1) NOT NULL DEFAULT '~',
  `component_separator` CHAR(1) NOT NULL DEFAULT '>',
  `platform_channel` VARCHAR(64) DEFAULT NULL COMMENT '分销平台渠道编码',
  `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_partner_code` (`partner_code`),
  UNIQUE KEY `uk_as2_pair` (`as2_id`, `self_as2_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='交易伙伴';

CREATE TABLE IF NOT EXISTS `edi_certificate` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `partner_code` VARCHAR(32) DEFAULT NULL COMMENT '本方私钥为空',
  `usage_type` VARCHAR(32) NOT NULL COMMENT 'PARTNER_PUBLIC / SELF_PRIVATE',
  `status` VARCHAR(16) NOT NULL COMMENT 'ACTIVE / PARALLEL / RETIRED',
  `subject_dn` VARCHAR(512) NOT NULL,
  `issuer_dn` VARCHAR(512) NOT NULL,
  `serial_number` VARCHAR(128) NOT NULL,
  `fingerprint_sha256` CHAR(64) NOT NULL,
  `not_before` DATETIME NOT NULL,
  `not_after` DATETIME NOT NULL,
  `cert_pem` TEXT DEFAULT NULL COMMENT '公钥证书 PEM；私钥不入库',
  `keystore_alias` VARCHAR(128) DEFAULT NULL COMMENT '本方私钥在 keystore 中的别名',
  `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_fingerprint_usage` (`fingerprint_sha256`, `usage_type`, `partner_code`),
  KEY `idx_cert_partner_status` (`partner_code`, `status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='证书';

CREATE TABLE IF NOT EXISTS `edi_doc_rule` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `partner_code` VARCHAR(32) NOT NULL,
  `doc_type` VARCHAR(8) NOT NULL COMMENT '850 / 855 / 856 / 846 / 810',
  `rule_key` VARCHAR(64) NOT NULL COMMENT '如 ACK_DEADLINE_HOURS、ZERO_SKU_RATIO_MAX',
  `rule_value` VARCHAR(512) NOT NULL,
  `remark` VARCHAR(256) DEFAULT NULL,
  `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_rule` (`partner_code`, `doc_type`, `rule_key`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='单据规则';

-- ---------------------------------------------------------------
-- translation：控制号
-- ---------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `edi_control_number` (
  `partner_code` VARCHAR(32) NOT NULL,
  `direction` VARCHAR(16) NOT NULL COMMENT '只有 OUTBOUND 需要分配',
  `number_type` VARCHAR(8) NOT NULL COMMENT 'ISA / GS / ST',
  `next_value` BIGINT NOT NULL DEFAULT 1,
  `update_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`partner_code`, `direction`, `number_type`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='控制号计数器';

-- ---------------------------------------------------------------
-- monitor：报文、交换、处理日志
-- ---------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `edi_message` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `message_no` VARCHAR(32) NOT NULL COMMENT '业务编号，如 M-260930-10482',
  `partner_code` VARCHAR(32) NOT NULL,
  `direction` VARCHAR(16) NOT NULL,
  `as2_message_id` VARCHAR(256) DEFAULT NULL,
  `raw_path` VARCHAR(512) DEFAULT NULL COMMENT 'AS2 原始报文（加密态）存储路径',
  `payload_path` VARCHAR(512) DEFAULT NULL COMMENT '解密后的 X12 存储路径',
  `payload_size` BIGINT NOT NULL DEFAULT 0,
  `payload_sha256` CHAR(64) DEFAULT NULL,
  `status` VARCHAR(32) NOT NULL,
  `mdn_status` VARCHAR(32) DEFAULT NULL,
  `mdn_mic` VARCHAR(256) DEFAULT NULL,
  `error_code` VARCHAR(16) DEFAULT NULL,
  `error_message` VARCHAR(1024) DEFAULT NULL,
  `shadow` TINYINT NOT NULL DEFAULT 0 COMMENT '1 为影子运行产生',
  `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_message_no` (`message_no`),
  UNIQUE KEY `uk_as2_message_id` (`partner_code`, `direction`, `as2_message_id`),
  KEY `idx_msg_partner_time` (`partner_code`, `create_time`),
  KEY `idx_msg_status_time` (`status`, `create_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='AS2 报文';

CREATE TABLE IF NOT EXISTS `edi_interchange` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `message_id` BIGINT NOT NULL,
  `partner_code` VARCHAR(32) NOT NULL,
  `direction` VARCHAR(16) NOT NULL,
  `isa_control` VARCHAR(9) NOT NULL,
  `gs_control` VARCHAR(9) NOT NULL,
  `st_control` VARCHAR(9) NOT NULL,
  `doc_type` VARCHAR(8) NOT NULL,
  `po_number` VARCHAR(64) DEFAULT NULL,
  `status` VARCHAR(32) NOT NULL,
  `ack_status` VARCHAR(16) DEFAULT NULL COMMENT '997 结果：A / E / R / 空为未回',
  `ack_interchange_id` BIGINT DEFAULT NULL COMMENT '对应 997 所在的交换记录',
  `error_detail` TEXT DEFAULT NULL COMMENT '校验错误或 997 AK3/AK4 明细，JSON',
  `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_transaction` (`partner_code`, `direction`, `isa_control`, `gs_control`, `st_control`),
  KEY `idx_ic_message` (`message_id`),
  KEY `idx_ic_po` (`partner_code`, `po_number`),
  KEY `idx_ic_ack` (`direction`, `ack_status`, `create_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='X12 事务集（按 ISA/GS/ST 展开）';

CREATE TABLE IF NOT EXISTS `edi_process_log` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `message_id` BIGINT NOT NULL,
  `step` VARCHAR(64) NOT NULL COMMENT '如 AS2_RECEIVED、X12_PARSED、PLATFORM_PUSHED',
  `result` VARCHAR(16) NOT NULL COMMENT 'OK / FAIL',
  `detail` VARCHAR(2048) DEFAULT NULL,
  `create_time` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  KEY `idx_log_message` (`message_id`, `create_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='报文处理日志';

-- ---------------------------------------------------------------
-- mapping：映射与回归用例
-- ---------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `edi_mapping` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `partner_code` VARCHAR(32) NOT NULL,
  `doc_type` VARCHAR(8) NOT NULL,
  `direction` VARCHAR(16) NOT NULL,
  `published_version` INT DEFAULT NULL,
  `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_mapping` (`partner_code`, `doc_type`, `direction`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='映射';

CREATE TABLE IF NOT EXISTS `edi_mapping_version` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `mapping_id` BIGINT NOT NULL,
  `version` INT NOT NULL,
  `status` VARCHAR(16) NOT NULL COMMENT 'DRAFT / PUBLISHED / RETIRED',
  `rules_json` MEDIUMTEXT NOT NULL,
  `remark` VARCHAR(512) DEFAULT NULL,
  `created_by` VARCHAR(64) DEFAULT NULL,
  `published_by` VARCHAR(64) DEFAULT NULL,
  `published_time` DATETIME DEFAULT NULL,
  `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_version` (`mapping_id`, `version`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='映射版本';

CREATE TABLE IF NOT EXISTS `edi_mapping_testcase` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `mapping_id` BIGINT NOT NULL,
  `name` VARCHAR(128) NOT NULL,
  `input_content` MEDIUMTEXT NOT NULL,
  `expected_output` MEDIUMTEXT NOT NULL,
  `source` VARCHAR(16) NOT NULL DEFAULT 'MANUAL' COMMENT 'MANUAL / SHADOW',
  `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_tc_mapping` (`mapping_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='映射回归用例';

-- ---------------------------------------------------------------
-- document：标准单据
-- ---------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `edi_document` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `partner_code` VARCHAR(32) NOT NULL,
  `po_number` VARCHAR(64) NOT NULL,
  `doc_type` VARCHAR(8) NOT NULL,
  `direction` VARCHAR(16) NOT NULL,
  `interchange_id` BIGINT DEFAULT NULL,
  `platform_ref` VARCHAR(64) DEFAULT NULL COMMENT '分销平台单号',
  `status` VARCHAR(32) NOT NULL,
  `line_count` INT NOT NULL DEFAULT 0,
  `total_qty` DECIMAL(18, 4) DEFAULT NULL,
  `total_amount` DECIMAL(18, 4) DEFAULT NULL,
  `content_json` MEDIUMTEXT DEFAULT NULL COMMENT '标准单据模型 JSON',
  `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_doc_po` (`partner_code`, `po_number`, `doc_type`),
  KEY `idx_doc_status` (`doc_type`, `status`, `create_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='标准单据';

-- ---------------------------------------------------------------
-- 任务、分销平台事件、定时任务锁
-- ---------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `edi_task` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `task_type` VARCHAR(32) NOT NULL,
  `biz_key` VARCHAR(191) NOT NULL COMMENT '业务幂等键',
  `payload` TEXT DEFAULT NULL COMMENT 'JSON',
  `status` VARCHAR(16) NOT NULL COMMENT 'PENDING / RUNNING / SUCCESS / FAILED / DEAD',
  `retry_count` INT NOT NULL DEFAULT 0,
  `max_retry` INT NOT NULL DEFAULT 5,
  `next_run_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `owner` VARCHAR(64) DEFAULT NULL,
  `lease_until` DATETIME DEFAULT NULL,
  `last_error` VARCHAR(2048) DEFAULT NULL,
  `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_task` (`task_type`, `biz_key`),
  KEY `idx_task_poll` (`status`, `next_run_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='异步任务';

CREATE TABLE IF NOT EXISTS `edi_job_lock` (
  `lock_name` VARCHAR(64) NOT NULL,
  `owner` VARCHAR(64) DEFAULT NULL,
  `lock_until` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`lock_name`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='定时任务锁';

CREATE TABLE IF NOT EXISTS `edi_platform_event` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `event_id` VARCHAR(128) NOT NULL,
  `event_type` VARCHAR(64) NOT NULL,
  `partner_code` VARCHAR(32) DEFAULT NULL,
  `ref_no` VARCHAR(64) DEFAULT NULL COMMENT 'PO 号或发货单号',
  `payload` TEXT DEFAULT NULL,
  `status` VARCHAR(16) NOT NULL,
  `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_event` (`event_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='分销平台事件';

-- ---------------------------------------------------------------
-- inventory：846 批次与 SKU 快照
-- ---------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `edi_inventory_batch` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `batch_no` VARCHAR(32) NOT NULL,
  `partner_code` VARCHAR(32) NOT NULL,
  `status` VARCHAR(32) NOT NULL,
  `stage` VARCHAR(32) NOT NULL COMMENT 'FETCH / BUILD / CHECK / SEND / MDN',
  `sku_count` INT NOT NULL DEFAULT 0,
  `total_qty` DECIMAL(20, 4) NOT NULL DEFAULT 0,
  `zero_sku_count` INT NOT NULL DEFAULT 0,
  `file_path` VARCHAR(512) DEFAULT NULL,
  `file_size` BIGINT NOT NULL DEFAULT 0,
  `message_id` BIGINT DEFAULT NULL,
  `check_result_json` TEXT DEFAULT NULL,
  `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_batch_no` (`batch_no`),
  KEY `idx_inv_partner_time` (`partner_code`, `create_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='846 库存批次';

CREATE TABLE IF NOT EXISTS `edi_inventory_snapshot` (
  `batch_id` BIGINT NOT NULL,
  `sku` VARCHAR(64) NOT NULL,
  `warehouse` VARCHAR(32) NOT NULL,
  `qty` DECIMAL(18, 4) NOT NULL,
  PRIMARY KEY (`batch_id`, `sku`, `warehouse`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='846 SKU 快照，保留 7 天';

-- ---------------------------------------------------------------
-- assist：AI
-- ---------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `ai_finding` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `kind` VARCHAR(32) NOT NULL COMMENT 'DIAGNOSIS / RECONCILE / ORDER_CHECK / INVENTORY_CHECK / CERT / SKU_MATCH',
  `level` VARCHAR(16) NOT NULL COMMENT 'DANGER / WARN / INFO',
  `partner_code` VARCHAR(32) DEFAULT NULL,
  `ref_type` VARCHAR(32) NOT NULL COMMENT 'MESSAGE / ORDER / INVENTORY_BATCH / PARTNER',
  `ref_id` VARCHAR(64) NOT NULL,
  `title` VARCHAR(256) NOT NULL,
  `content_json` TEXT NOT NULL COMMENT '原因、依据、建议动作',
  `status` VARCHAR(16) NOT NULL DEFAULT 'OPEN' COMMENT 'OPEN / ACCEPTED / REJECTED / CLOSED',
  `handled_by` VARCHAR(64) DEFAULT NULL,
  `handled_time` DATETIME DEFAULT NULL,
  `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_finding_status_time` (`status`, `create_time`),
  KEY `idx_finding_ref` (`ref_type`, `ref_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='AI 发现';

CREATE TABLE IF NOT EXISTS `ai_call_log` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `capability` VARCHAR(32) NOT NULL,
  `prompt_version` VARCHAR(16) NOT NULL,
  `model` VARCHAR(64) NOT NULL,
  `input_hash` CHAR(64) NOT NULL,
  `latency_ms` INT NOT NULL,
  `prompt_tokens` INT DEFAULT NULL,
  `completion_tokens` INT DEFAULT NULL,
  `success` TINYINT NOT NULL,
  `error_message` VARCHAR(1024) DEFAULT NULL,
  `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_ai_call_capability_time` (`capability`, `create_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='大模型调用记录';

-- ---------------------------------------------------------------
-- 用户与审计
-- ---------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `sys_user` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `username` VARCHAR(64) NOT NULL,
  `display_name` VARCHAR(64) NOT NULL,
  `password_hash` VARCHAR(128) DEFAULT NULL,
  `role` VARCHAR(16) NOT NULL COMMENT 'ADMIN / OPERATOR / VIEWER',
  `status` TINYINT NOT NULL DEFAULT 1,
  `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_username` (`username`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户';

CREATE TABLE IF NOT EXISTS `sys_audit_log` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `operator` VARCHAR(64) NOT NULL,
  `action` VARCHAR(64) NOT NULL,
  `target_type` VARCHAR(32) NOT NULL,
  `target_id` VARCHAR(64) NOT NULL,
  `before_json` TEXT DEFAULT NULL,
  `after_json` TEXT DEFAULT NULL,
  `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_audit_target` (`target_type`, `target_id`),
  KEY `idx_audit_time` (`create_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='操作审计';

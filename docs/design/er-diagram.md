# AI-EDI 当前数据库 ER 图

> 来源：`docs/dev-ops/mysql/sql/ai_edi.sql` · 2026-10-01 · 当前 SQL 共 20 张表。未查询运行中的数据库。

## 设计说明

数据库按伙伴配置、AS2 报文、X12 事务、映射、标准业务单据、任务、库存、AI 和审计划分。报文文件只存路径、大小和哈希；私钥只存 keystore 引用。订单链路由伙伴编码和 PO 号关联，不单独存一张链路表。

**SQL 没有声明 FOREIGN KEY。图中所有连线均为按字段语义推导的逻辑关联，基数表示设计意图，数据库不保证引用完整性。** PK 表示实际主键，UK 表示实际单字段唯一键；未将普通关联字段标为物理 FK。组合唯一键另列在下方。

## 核心链路

```mermaid
erDiagram
    edi_partner ||..o{ edi_certificate : "partner_code（伙伴证书）"
    edi_partner ||..o{ edi_doc_rule : "partner_code"
    edi_partner ||..o{ edi_control_number : "partner_code"
    edi_partner ||..o{ edi_message : "partner_code"
    edi_partner ||..o{ edi_interchange : "partner_code"
    edi_partner ||..o{ edi_mapping : "partner_code"
    edi_partner ||..o{ edi_document : "partner_code"
    edi_partner |o..o{ edi_platform_event : "partner_code 可空"
    edi_partner ||..o{ edi_inventory_batch : "partner_code"
    edi_partner |o..o{ ai_finding : "partner_code 可空"
    edi_message ||..o{ edi_interchange : "message_id"
    edi_message ||..o{ edi_process_log : "message_id"
    edi_message |o..o{ edi_inventory_batch : "message_id 可空"
    edi_interchange |o..o{ edi_document : "interchange_id 可空"
    edi_interchange |o..o{ edi_interchange : "ack_interchange_id 指向997记录"
    edi_mapping ||..o{ edi_mapping_version : "mapping_id"
    edi_mapping ||..o{ edi_mapping_testcase : "mapping_id"
    edi_inventory_batch ||..o{ edi_inventory_snapshot : "batch_id"
```

## 全部表与字段

类型去掉括号参数以兼容 Mermaid；实际长度与精度以 SQL 为准。日期等公共字段仍保留，方便与建表脚本核对。

```mermaid
erDiagram
    edi_partner ||..o{ edi_certificate : "partner_code（伙伴证书）"
    edi_partner ||..o{ edi_doc_rule : "partner_code"
    edi_partner ||..o{ edi_control_number : "partner_code"
    edi_partner ||..o{ edi_message : "partner_code"
    edi_partner ||..o{ edi_interchange : "partner_code"
    edi_partner ||..o{ edi_mapping : "partner_code"
    edi_partner ||..o{ edi_document : "partner_code"
    edi_partner |o..o{ edi_platform_event : "partner_code 可空"
    edi_partner ||..o{ edi_inventory_batch : "partner_code"
    edi_partner |o..o{ ai_finding : "partner_code 可空"
    edi_message ||..o{ edi_interchange : "message_id"
    edi_message ||..o{ edi_process_log : "message_id"
    edi_message |o..o{ edi_inventory_batch : "message_id 可空"
    edi_interchange |o..o{ edi_document : "interchange_id 可空"
    edi_interchange |o..o{ edi_interchange : "ack_interchange_id 指向997记录"
    edi_mapping ||..o{ edi_mapping_version : "mapping_id"
    edi_mapping ||..o{ edi_mapping_testcase : "mapping_id"
    edi_inventory_batch ||..o{ edi_inventory_snapshot : "batch_id"
    edi_partner {
        bigint id PK
        varchar partner_code UK
        varchar partner_name
        tinyint status
        varchar mode
        varchar as2_id
        varchar self_as2_id
        varchar as2_url
        varchar sign_algorithm
        varchar encrypt_algorithm
        tinyint compress
        varchar mdn_mode
        tinyint mdn_signed
        int connect_timeout_ms
        int read_timeout_ms
        varchar isa_qualifier
        varchar isa_id
        varchar self_isa_qualifier
        varchar self_isa_id
        varchar gs_id
        varchar self_gs_id
        varchar x12_version
        varchar gs_version
        char usage_indicator
        char element_separator
        char segment_terminator
        char component_separator
        varchar platform_channel
        datetime create_time
        datetime update_time
    }
    edi_certificate {
        bigint id PK
        varchar partner_code
        varchar usage_type
        varchar status
        varchar subject_dn
        varchar issuer_dn
        varchar serial_number
        char fingerprint_sha256
        datetime not_before
        datetime not_after
        text cert_pem
        varchar keystore_alias
        datetime create_time
        datetime update_time
    }
    edi_doc_rule {
        bigint id PK
        varchar partner_code
        varchar doc_type
        varchar rule_key
        varchar rule_value
        varchar remark
        datetime create_time
        datetime update_time
    }
    edi_control_number {
        varchar partner_code PK
        varchar direction PK
        varchar number_type PK
        bigint next_value
        datetime update_time
    }
    edi_message {
        bigint id PK
        varchar message_no UK
        varchar partner_code
        varchar direction
        varchar as2_message_id
        varchar raw_path
        varchar payload_path
        bigint payload_size
        char payload_sha256
        varchar status
        varchar mdn_status
        varchar mdn_mic
        varchar error_code
        varchar error_message
        tinyint shadow
        datetime create_time
        datetime update_time
    }
    edi_interchange {
        bigint id PK
        bigint message_id
        varchar partner_code
        varchar direction
        varchar isa_control
        varchar gs_control
        varchar st_control
        varchar doc_type
        varchar po_number
        varchar status
        varchar ack_status
        bigint ack_interchange_id
        text error_detail
        datetime create_time
        datetime update_time
    }
    edi_process_log {
        bigint id PK
        bigint message_id
        varchar step
        varchar result
        varchar detail
        datetime create_time
    }
    edi_mapping {
        bigint id PK
        varchar partner_code
        varchar doc_type
        varchar direction
        int published_version
        datetime create_time
        datetime update_time
    }
    edi_mapping_version {
        bigint id PK
        bigint mapping_id
        int version
        varchar status
        mediumtext rules_json
        varchar remark
        varchar created_by
        varchar published_by
        datetime published_time
        datetime create_time
    }
    edi_mapping_testcase {
        bigint id PK
        bigint mapping_id
        varchar name
        mediumtext input_content
        mediumtext expected_output
        varchar source
        datetime create_time
    }
    edi_document {
        bigint id PK
        varchar partner_code
        varchar po_number
        varchar doc_type
        varchar direction
        bigint interchange_id
        varchar platform_ref
        varchar status
        int line_count
        decimal total_qty
        decimal total_amount
        mediumtext content_json
        datetime create_time
        datetime update_time
    }
    edi_task {
        bigint id PK
        varchar task_type
        varchar biz_key
        text payload
        varchar status
        int retry_count
        int max_retry
        datetime next_run_at
        varchar owner
        datetime lease_until
        varchar last_error
        datetime create_time
        datetime update_time
    }
    edi_job_lock {
        varchar lock_name PK
        varchar owner
        datetime lock_until
    }
    edi_platform_event {
        bigint id PK
        varchar event_id UK
        varchar event_type
        varchar partner_code
        varchar ref_no
        text payload
        varchar status
        datetime create_time
    }
    edi_inventory_batch {
        bigint id PK
        varchar batch_no UK
        varchar partner_code
        varchar status
        varchar stage
        int sku_count
        decimal total_qty
        int zero_sku_count
        varchar file_path
        bigint file_size
        bigint message_id
        text check_result_json
        datetime create_time
        datetime update_time
    }
    edi_inventory_snapshot {
        bigint batch_id PK
        varchar sku PK
        varchar warehouse PK
        decimal qty
    }
    ai_finding {
        bigint id PK
        varchar kind
        varchar level
        varchar partner_code
        varchar ref_type
        varchar ref_id
        varchar title
        text content_json
        varchar status
        varchar handled_by
        datetime handled_time
        datetime create_time
    }
    ai_call_log {
        bigint id PK
        varchar capability
        varchar prompt_version
        varchar model
        char input_hash
        int latency_ms
        int prompt_tokens
        int completion_tokens
        tinyint success
        varchar error_message
        datetime create_time
    }
    sys_user {
        bigint id PK
        varchar username UK
        varchar display_name
        varchar password_hash
        varchar role
        tinyint status
        datetime create_time
    }
    sys_audit_log {
        bigint id PK
        varchar operator
        varchar action
        varchar target_type
        varchar target_id
        text before_json
        text after_json
        datetime create_time
    }
```

## 各组职责

- **伙伴与协议配置**：`edi_partner`、`edi_certificate`、`edi_doc_rule`、`edi_control_number`。伙伴档案和 AS2 / X12 参数、证书、单据规则、出站控制号计数器。
- **通信与追踪**：`edi_message`、`edi_interchange`、`edi_process_log`。一个 AS2 报文可承载多个 X12 事务集；日志按报文记录。edi_interchange 当前实际一行对应一个 ST，并非仅一行一个 ISA。
- **映射与业务单据**：`edi_mapping`、`edi_mapping_version`、`edi_mapping_testcase`、`edi_document`。映射按伙伴 / 单据 / 方向组织；版本和回归用例关联映射。标准单据保存订单号、平台单号、状态与 JSON 内容。
- **可靠性**：`edi_task`、`edi_job_lock`、`edi_platform_event`。异步重试、租约、定时锁及平台事件去重。任务通过 biz_key / payload 关联业务对象，没有固定实体外键。
- **库存**：`edi_inventory_batch`、`edi_inventory_snapshot`。一个 846 批次包含多个 SKU / 仓库快照；发送后可关联 AS2 报文。快照主键为 batch_id + sku + warehouse。
- **AI**：`ai_finding`、`ai_call_log`。AI 发现与模型调用记录。发现通过 ref_type + ref_id 引用报文、订单、批次或伙伴，属于多态逻辑引用，不能画成固定外键。
- **用户与审计**：`sys_user`、`sys_audit_log`。用户角色与操作前后内容。operator / created_by / handled_by 等为字符串，SQL 未保证其关联 sys_user.username。

## 实际唯一约束

- `edi_partner.uk_partner_code`：`partner_code`。
- `edi_partner.uk_as2_pair`：`as2_id + self_as2_id`。
- `edi_certificate.uk_fingerprint_usage`：`fingerprint_sha256 + usage_type + partner_code`。
- `edi_doc_rule.uk_rule`：`partner_code + doc_type + rule_key`。
- `edi_message.uk_message_no`：`message_no`。
- `edi_message.uk_as2_message_id`：`partner_code + direction + as2_message_id`。
- `edi_interchange.uk_transaction`：`partner_code + direction + isa_control + gs_control + st_control`。
- `edi_mapping.uk_mapping`：`partner_code + doc_type + direction`。
- `edi_mapping_version.uk_version`：`mapping_id + version`。
- `edi_task.uk_task`：`task_type + biz_key`。
- `edi_platform_event.uk_event`：`event_id`。
- `edi_inventory_batch.uk_batch_no`：`batch_no`。
- `sys_user.uk_username`：`username`。

`edi_mapping.published_version` 是版本数字，需与 mapping_id 一起解析到对应版本；SQL 未约束它一定存在。`edi_document` 的伙伴 + PO + 单据类型只有查询索引，并非唯一键，允许一个订单多次确认、分批发货或多张发票；具体业务幂等尚需实现。

`edi_certificate.partner_code` 可空，本方私钥记录不归属伙伴。含 NULL 的唯一键不能保证本方身份唯一。伙伴证书的条件归属在图中只展示伙伴证书分支。

## v0.2 尚未落到 SQL 的部分

对话式接入方案中的配置草稿、不可变配置版本、接入会话、工具调用、通信测试、测试步骤、生产发布和操作授权等表尚未建表，本图没有将它们混入当前结构。后续应独立提交数据库迁移。当前也未拆分 ISA / GS / ST 层级，交换级去重需按技术方案补充。

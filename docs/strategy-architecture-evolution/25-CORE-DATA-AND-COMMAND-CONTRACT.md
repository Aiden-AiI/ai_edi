# 25 · 核心数据模型、迁移台账与命令契约（M-A1 / M-B1 / M-B2）

2026-12-20 · 合并原计划 25/26/27 为单一工程事实源，消除跨文档字段漂移。[重构复审](19-REFACTOR-REVIEW.md) · [运营交互](20-OPERATIONS-DESIGN.md) · [自定义业务对账](23-CUSTOM-RECONCILIATION.md) · [UI 设计规范](24-CONSOLE-UI-DESIGN-SPEC.md)

---

## 1. 数据库迁移机制定案（`OPT-013`）

结合本机离线 Maven 仓库现状（无 Flyway JAR）与生产只读启动红线，一阶段正式定案：**以 [scripts/apply-mysql-schema.sh](../../scripts/apply-mysql-schema.sh) + 版本化增量 SQL + 迁移历史台账表作为唯一数据库写入口**（应用进程继续保持 `schema-init-enabled=false`、`schema-guard-enabled=true` 只读启动）：

- **新增台账表 `edi_schema_migration`**（双份 DDL 基线 + `SchemaGuard` 纳入校验）：
  - 字段：`version VARCHAR(64) PRIMARY KEY`、`script_name VARCHAR(128) NOT NULL`、`checksum_sha256 VARCHAR(64) NOT NULL`、`status VARCHAR(16) NOT NULL`（`RUNNING`/`APPLIED`/`FAILED`）、`applied_by VARCHAR(64)`、`started_at BIGINT NOT NULL`、`finished_at BIGINT`、`error_summary VARCHAR(512)`。
- **执行与保护语义**：
  1. **迁移互斥锁**：执行脚本先通过 MySQL `GET_LOCK('ai_edi_schema_migration', 10)` 抢占会话级排他锁，防止双运维终端并发跑迁移。
  2. **校验和防篡改**：已 `APPLIED` 的脚本按 `sha256` 比对，若历史脚本被篡改则 Fail-Closed 中止；新增增量脚本按版本号字典序（如 `V20261220_01__*.sql`）单向追加。
  3. **失败恢复**：单脚本执行失败写入 `FAILED` 与错误摘要并立即退出；幂等修复后重跑仅重试 `FAILED` 或未执行版本。
  4. **应用启动校验**：`SchemaGuard` 除校验全量表与关键列外，增加校验 `edi_schema_migration` 要求最低基线版本已 `APPLIED` 且无 `RUNNING`/`FAILED` 记录。
  - *(注：未来若在联网 CI 切入 Flyway，可基于本台账表平滑 `baselineOnMigrate`，不推翻现有脚本规范。)*

---

## 2. 账号身份模型与三类时间语义（自定义对账前置基座）

### 2.1 解决同一伙伴下多账号 PO 冲突
实测 [order850.sql:6](../../docs/dev-ops/mysql/sql/order850.sql#L6) 的 `UNIQUE(partner_code, usage_indicator, order_id)` 与 [OrderInboxProcessor.java:198,608](../../ai-edi-app/src/main/java/com/yt/ai/as2/OrderInboxProcessor.java#L198-L209) 的 `jobId` 计算不含账号维度。新增伙伴级账号身份配置与绑定表：
- **`edi_partner_account_binding`**：`(id, org_id, partner_code, usage_indicator, local_account_code, external_system, external_account_code, po_uniqueness_scope, enabled, created_at, updated_at)`
  - `po_uniqueness_scope` 枚举：`PARTNER_GLOBAL`（伙伴内 PO 全局唯一，默认兼容现有伙伴）或 `PER_ACCOUNT`（PO 仅在账号内唯一）。
- **对 `edi_850_job` 的演进策略（先扩展、再切写、不破坏老数据）**：
  1. 扩展不可变归属列：`account_code VARCHAR(64) NOT NULL DEFAULT ''` 与 `business_key_hash VARCHAR(64)`；
  2. `PARTNER_GLOBAL` 伙伴：继续沿用 `(partner_code, usage_indicator, order_id)` 防重，同时落库解析出的不可变 `account_code`（供对账按账号过滤）；
  3. `PER_ACCOUNT` 伙伴：必须由映射/报文可靠提取非空 `account_code`，纳入 `jobId` 与唯一防重范围（缺失账号直接进入人工异常队列，严禁落默认空串）；
  4. 历史存量无账号归属记录保持 `account_code = ''`，对账报告显式标注「历史未绑定账号覆盖缺口」，严禁事后猜测归属。

### 2.2 三类独立时间字段与不可变游标
修复 [Order850Mapper.java:294](../../ai-edi-infrastructure/src/main/java/com/yt/ai/infrastructure/dao/Order850Mapper.java#L294) 依赖可变 `updated_at` 排序及关联缺 `usage_indicator` 的缺陷，为 `edi_850_job` 增加不可变时间列与专用扫描索引：
- `received_at BIGINT NULL`：AI EDI 首次接收 850 原文的不可变 UTC 毫秒时间戳（新单写入即固定，永不随重试/核对更新）；
- `business_created_at BIGINT NULL`：X12 报文业务订单日期时间（如 `BEG05` 按伙伴时区规范化后的 UTC 毫秒值）；
- `oms_created_at BIGINT NULL`：仅在 OMS 权威查询或带时间依据的人工核对/对账确认后回填；
- **历史回填红线**：存量数据仅可从关联的唯一入站 `edi_as2_event_index(direction='IN', usage_indicator匹配)` 回填 `received_at`；无法唯一证明者保留 `NULL` 并单列「待补齐范围」，**严禁拿 `updated_at` 冒充 `received_at`**；
- **专用扫描索引**：`INDEX idx_850_job_recv_cursor(partner_code, usage_indicator, received_at, id)`，跨单据与自定义对账一律按不可变 `(received_at, id)` 二元游标正序翻页。

---

## 3. 统一待办投影与幂等命令契约

### 3.1 四表职责分离
| 表 | 职责 | 写入时机 |
|---|---|---|
| `edi_850_job` 等业务表 | 维护真实业务单据与尝试状态 | 协议/单据主流程与核对命令 |
| `edi_exception_case` | 异常工单生命周期与指派 | 异常产生与人工/自动关闭 |
| `edi_ops_work_item` | **统一待办投影表**（汇总异常、850 风控、846 质量门禁、迟到回执、证书到期、对账差异） | 源表变更**同事务同步 upsert**；支持按源表离线全量重建 |
| `edi_ops_command` | **统一幂等命令与审计存根** | 命令执行短事务内原子占位并记录结果 |

### 3.2 `edi_ops_work_item` 关键字段与防分页漂移
- 核心字段：`work_item_id (PK)`、`org_id`、`partner_code`、`environment`、`source_type`（`EXCEPTION`/`RISK_850`/`GATE_846`/`LATE_RECEIPT`/`RECONCILE_DIFF`/`CERT_EXPIRY`）、`source_id`（`UNIQUE(org_id, source_type, source_id)`）、`business_ref`（PO/ASN/Batch）、`doc_type`、`risk_rank TINYINT`、`status`（`OPEN`/`IN_PROGRESS`/`RESOLVED`/`IGNORED`）、`assignee`、`due_at BIGINT`、`first_seen_at BIGINT`、`last_evidence_at BIGINT`、`source_version BIGINT`、`summary VARCHAR(512)`。
- **防交互队列游标漂移方案（轻量务实）**：
  - 列表接口 `GET /api/admin/ops/work-items` 固定使用复合排序 `(risk_rank ASC, due_at ASC, first_seen_at ASC, work_item_id ASC)`；
  - 不为交互队列建重型快照表；前端翻页时按 `work_item_id` 本地去重，并在响应头/体返回 `asOfMs`，若后台检测到页内条目版本变化则弹出温和「有新变动，点击刷新」提示条。

### 3.3 统一命令 `POST /api/admin/ops/work-items/{id}/resolutions` 与状态转换契约
- 请求头：`Idempotency-Key`（必填）、`If-Match`（期望 `source_version`）。
- 幂等表 `edi_ops_command` 唯一键：`UNIQUE(org_id, command_type, idempotency_key)`；同键同摘要直接返回首次已保存结果（不受首次成功后版本递增影响），同键异摘要返回 `409`；不同键竞争由源表 `WHERE id=? AND version=?` 乐观锁裁决，败方返回 `412`。
- **标准动作与 7 层事实映射表**（旧核对页与新接口共用同一 `case` 层用例）：

| 对象 | 允许前置状态 | 人工动作（`outcome`） | 底层状态更新 | 7 层事实变化 | 是否外发 |
|---|---|---|---|---|---|
| 850 | `UNCONFIRMED` | `DELIVERED`（复用 `OrderResolution`） | `edi_850_job → SYNCED`；关闭关联推送异常 | OMS 实际建单 → 已核实 | **否** |
| 850 | `UNCONFIRMED` | `NOT_DELIVERED` | `edi_850_job → ERROR`；保留原尝试 | OMS 实际建单 → 已确认未入库 | **否** |
| 850 | `ERROR` | `AUTHORIZE_RESEND`（须先走预览短时引用） | 写唯一投递意图与新 Attempt | 新增投递尝试 | **是** |
| 856 / AS2 | `MDN_TIMEOUT` | `ACCEPT_LATE_MDN` | 仅核销传输超时；保留原超时与迟到证据 | MDN → 迟到有效（不改 997 状态） | **否** |
| 846 | `GATE_BLOCKED` | `APPROVE_GATE` | 绑定当前文件 SHA-256 与阈值版本放行 | 允许后续独立投递 | **否** |
| 997 | `PARTIAL_REJECT` | `ACKNOWLEDGE_REJECT` | 登记受影响 GS/ST，不改整批成功状态 | 997 → 部分拒绝已确认 | **否** |
| 对账差异 | `OPEN` | `CONFIRM_DIFF` / `DISMISS_DIFF` | 仅更新 `edi_reconcile_diff` 与可选建异常单 | **绝不修改业务交付状态** | **否** |

---

## 4. ACK / MDN 代次租约与存量代码缺陷修复清单（M-B2）

### 4.1 协议异步任务租约代次（防双节点迟到覆盖）
为 `edi_x12_ack_task`（[X12ProtocolMapper.java:57-62](../../ai-edi-infrastructure/src/main/java/com/yt/ai/infrastructure/dao/X12ProtocolMapper.java#L57-L62)）与 `edi_as2_mdn_outbox`（[As2AsyncMdnMapper.java:185-219](../../ai-edi-infrastructure/src/main/java/com/yt/ai/infrastructure/dao/As2AsyncMdnMapper.java#L185-L219)）补充 `owner VARCHAR(64)`、`generation BIGINT NOT NULL DEFAULT 0`、`lease_until BIGINT`：
- **原子领取**：`UPDATE ... SET status=?, owner=?, generation=generation+1, lease_until=?, updated_at=? WHERE id=? AND status=?`（返回影响行数 1 方可继续）。
- **续约与完成**：必须带 `WHERE id=? AND status=? AND owner=? AND generation=? AND lease_until >= ?`；影响 0 行立即终止推进，任何迟到网络结果只追加只读证据，禁止覆盖已交接状态。
- **发送边界与重投区别**：
  - 997 任务越过外发边界失联 → `expire()` 按旧 `generation` 转 `UNCONFIRMED` 交人工核对，禁止自动重发；
  - 异步 MDN Outbox 仅在伙伴约定允许且原始已签 MDN 字节不可变时，允许按 `generation+1` 幂等重投（遇到对端 HTTP 4xx 明确拒收立即转 `FAILED` 停止重试）。

### 4.2 已核实的 4 处存量代码缺陷（纳入 M-B2 / M-B3 一并关闭）
1. **[SafeReplayService.java:247](../../ai-edi-app/src/main/java/com/yt/ai/ops/SafeReplayService.java#L247)**：将 `!"ERROR" && !"UNCONFIRMED"` 改为严格成功白名单 `"SYNCED".equalsIgnoreCase(job.status())`；
2. **[Order850Runtime.java:474,627](../../ai-edi-app/src/main/java/com/yt/ai/as2/Order850Runtime.java#L474)**：批量推送入口与 `dispatchBatch` 尾部结果回读消除循环/Stream 逐条查库，改为去重 `IN` 分批（≤1000）查询并按原顺序还原；
3. **[Order850Repository.java:218](../../ai-edi-infrastructure/src/main/java/com/yt/ai/infrastructure/adapter/repository/Order850Repository.java#L218)**：批量完成更新改造为保留事务与 `owner` 校验的批更新，确保单条归属失配可观测；
4. **[DocumentReconcileService.java:156,262](../../ai-edi-app/src/main/java/com/yt/ai/ops/DocumentReconcileService.java#L156)**：扫描与日报消除 500 条硬上限，改用第 2.2 节不可变 `(received_at, id)` 二元游标分批计算与检查点续跑。

---

## 5. 前置跨阶段轻量接口与工作流四条硬红线

为避免 M-B4 自定义对账与 M-C 共享存储在 M-D 通用引擎落地时返工，从 M-A1 起在领域层先锁定 3 个轻量值对象引用（不提前引入重框架）：
- `BlobRef(storageBackend, objectKey, sha256, byteSize, contentType)`：所有大文件/报文/快照的不可变引用；
- `ConnectionRef(connectionId, protocol, authMode, secretKeyRef, allowedPolicyVersion)`：外部 OMS/WMS/ERP 连接的统一只读/推送引用；
- `RuleVersionRef(ruleType, ruleId, version, contentHash)`：Schema / Mapping / ReconcileScheme / Workflow 的不可变版本锁定引用。

**未来 M-D 通用报文、映射与自由工作流必须严守的四条红线**：
1. **大文件流式引用**：节点间只传递不可变 `BlobRef` + 元数据，严禁把 187–500 MB 报文整包序列化为内存 JSON 在节点间传递；
2. **声明式安全映射**：禁止引入 Groovy/SpEL/JS `eval`，仅支持受控函数白名单与有界循环深度/步数解释器；
3. **节点级可靠恢复语义**：显式区分可重算（解析/转换）、有界重试（只读查询）、幂等暂停（OMS 写入）、独立尝试（AS2 外发）与版本锁定人工审批；
4. **生产全量版本化**：草稿 → 离线黄金样例测试 → 审批发布 → 在途单锁定旧版 → 秒级回退（当前 [WorkflowGraphPolicy.java:38](../../ai-edi-domain/src/main/java/com/yt/ai/domain/workflow/service/WorkflowGraphPolicy.java#L38) 仍限制分支与合并，自由编排严格留在 M-D）。

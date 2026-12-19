# 06 — 目标领域模型设计（Domain Model）

> **2026-12-17 复审** · 本文保留原审计基线与初版设想。当前建议见 [26 项复审与优先级](19-REFACTOR-REVIEW.md)、[交互与后端契约](20-OPERATIONS-DESIGN.md)和[交互原型](21-OPERATIONS-PROTOTYPE.html)。切换与回退按 [16 修订稿](16-MIGRATION-REPLACEMENT-PLAN.md) 评估。

> **设计原则**：以真实 B2B/EDI 业务不变量驱动领域边界，拒绝“一个候选域一个微服务”的机械拆分，也拒绝将业务交易、传输消息、原始报文、发送尝试与确认报文混为一谈。采用 **DDD 限界上下文（Bounded Context）+ 模块化单体** 映射。

---

## 1. 限界上下文划分（6 大核心业务上下文 + 2 个支撑上下文）

相比当前 `ai-edi` 将所有能力堆砌进 `ai-edi-app` 且存在两套平行模型（`ai-edi-case` 旧模型 vs `ai-edi-app` 生产表）的现状，目标领域按**高内聚、独立变更频率与清晰事务边界**收拢为 8 个限界上下文：

| 限界上下文 | 类型 | 核心职责 | 对应的现状资产与收敛方向 |
|---|---|---|---|
| **1. Partner & Agreement（伙伴与协议）** | 核心域 | `TradingPartner`、`PartnerIdentity`、`ConnectionProfile`、`TradingAgreement`、`Certificate`、`ControlNumberSequence` 生命周期与不可变版本发布 | 合并 `edi_partner`、`edi_certificate`、`edi_doc_rule`、`edi_x12_config`、`edi_workflow_webhook` 与 `As2FileStore` 下的 `policies/*.json`、`identity.json` |
| **2. Protocol Gateway（统一协议网关）** | 通用/核心接口 | 传输信封抽象、`TransportMessage`、AS2 同步/异步 MDN、HTTP/Webhook/IMAP/SFTP 适配器、入站幂等去重、流式 `BlobRef` 落盘 | 合并 `StreamingAs2Channel`（淘汰 `SynchronousAs2Channel`）、`As2AsyncMdnCoordinator`、`WebhookNodeService`、`JakartaImapMailClient` |
| **3. Document & Schema（报文与规范引擎）** | 核心域 | `EdiDocument`、`Interchange`、`FunctionalGroup`、`TransactionSet`、`SchemaVersion`、`PartnerGuideVersion`、流式解析/生成/校验与人话渲染 | 以 `StAEDI` 统一替换手写 `Order850Translator.parseEnvelope()`；升级 `PartnerGuideSpec` 为版本化 Schema Registry |
| **4. Mapping & Pipeline（映射与编排引擎）** | 核心域 | `MappingVersion`（声明式 DSL + 回归套件）、`PipelineVersion`（声明式 DAG）、`ExecutionRun`、`StepAttempt` | 收敛 4 套 Mapping 引擎 + 收敛 `WorkflowAdapters` 与 `GenericWorkflow V1` |
| **5. Transaction & Reconciliation（交易与对账）** | 核心域 | `BusinessTransaction`（850/855/856/810/846 业务主线）、`DeliveryTask`、`DeliveryAttempt`、跨单据核对（`ReconciliationCase`）、质量/风控门禁 | 统一各单据分散状态模型，保持按单据类型扩展插件，消除每加一个单据复制一套 `Service+Mapper+Controller` |
| **6. Acknowledgment（独立确认域）** | 核心域 | `AcknowledgmentExpectation`、`AcknowledgmentEvent`（MDN / TA1 / 997 / 999 / CONTRL），独立生命周期与超期/冲突检测 | 从 `X12Runtime` 与 `As2AsyncMdnCoordinator` 抽象为统一确认事件模型，与业务流量物理隔离 |
| **7. Security, Governance & Audit（安全治理）** | 支撑域 | `Organization/Tenant`、`Principal`、`RoleBinding`、`DataGovernancePolicy`、`SecretRef`、`AuditRecord`、`AlertRule` | 统一全站 `PartnerScope` Fail-closed 守卫与不可篡改审计 |
| **8. AI Assistance（受控 AI 辅助域）** | 支撑域 | `AiInvocationPolicy`、`AgentSession`、`ActionPlanDraft`、`KnowledgeEntry`、`McpToolPolicy` | 收敛为只读证据消费者 + 草稿生产者，严禁直接引用或篡改业务领域仓储 |

---

## 2. 核心领域对象关系（ER / 聚合边界）

```mermaid
erDiagram
    ORGANIZATION ||--o{ TRADING_PARTNER : owns
    TRADING_PARTNER ||--o{ PARTNER_IDENTITY : has
    TRADING_PARTNER ||--o{ CONNECTION_PROFILE : configures
    TRADING_PARTNER ||--o{ TRADING_AGREEMENT : governs
    CONNECTION_PROFILE ||--o{ CERTIFICATE : binds
    TRADING_AGREEMENT }o--|| SCHEMA_VERSION : locks_immutable
    TRADING_AGREEMENT }o--|| MAPPING_VERSION : locks_immutable
    TRADING_AGREEMENT }o--|| PIPELINE_VERSION : locks_immutable

    TRANSPORT_MESSAGE ||--o{ EDI_INTERCHANGE : carries
    TRANSPORT_MESSAGE ||--o{ ACKNOWLEDGMENT_EVENT : verified_by_MDN
    EDI_INTERCHANGE ||--o{ BUSINESS_TRANSACTION : splits_into
    EDI_INTERCHANGE ||--o{ ACKNOWLEDGMENT_EVENT : confirmed_by_997_999_TA1

    BUSINESS_TRANSACTION ||--o{ DELIVERY_TASK : schedules
    DELIVERY_TASK ||--o{ DELIVERY_ATTEMPT : executes
    BUSINESS_TRANSACTION ||--o{ PROCESSING_EVENT : appends_timeline
    BUSINESS_TRANSACTION }o--o{ RECONCILIATION_ISSUE : audited_by
```

### 关键概念强区分（杜绝语义混淆）

| 对象 | 明确语义 | 唯一标识 / 幂等键 | 为什么绝不能合并 |
|---|---|---|---|
| **`RawPayloadBlob`** | 不可变原始字节流（存对象存储/共享卷，仅存 SHA-256 + URI + 字节数） | `sha256` | 187MB+ 文件禁止进数据库；同一物理文件可被重处理但原文永不覆写 |
| **`TransportMessage`** | 一次物理通信传输（AS2 POST / IMAP 附件 / Webhook 请求 / SFTP 文件） | `(org_id, protocol, direction, partner_id, external_message_id)` | 一个 AS2 文件可能包含多个 X12 Interchange/PO；传输层重复重传须原样回放 MDN |
| **`EdiInterchange`** | 一份 X12 ISA..IEA 或 EDIFACT UNB..UNZ 信封 | `(org_id, partner_id, direction, isa_control, gs_control)` | 997/999 确认粒度在 Functional Group (GS06) 与 Transaction Set (ST02)，而非传输消息 |
| **`BusinessTransaction`** | 一笔独立业务单据（如一张 850 采购订单 `PO-12345`、一张 856 ASN、一批 846 库存） | `(org_id, partner_id, env, doc_type, business_doc_no)` | 业务去重、850→855→856→810 对账与运营排查围绕业务单号，而非底层报文 ID |
| **`DeliveryTask`** | 面向下游 OMS 或对端伙伴的一次投递指令（带租约与 Fencing Token） | `(org_id, transaction_id, target_endpoint, delivery_purpose)` | 区分“首次正常投递”与“人工批准后的显式重发”，控制并发与退避调度 |
| **`DeliveryAttempt`** | `DeliveryTask` 的单次不可变执行尝试（记录请求摘要、HTTP/AS2 响应、耗时、错误码） | `(delivery_task_id, attempt_no)` + 在途唯一约束 | **重试永远新增一条 Attempt，绝不覆盖历史尝试证据**；通过 DB 在途唯一约束防止并发双发 |
| **`AcknowledgmentEvent`** | 独立的确认证据事件（同步/异步 MDN、TA1、997、999、CONTRL） | `(org_id, ack_type, correlation_key, ack_message_id)` | 应对乱序、重复、迟到、冲突 ACK，形成完整合规不可抵赖审计链 |
| **`ProcessingEvent`** | 仅追加（Append-Only）的全链路事件时间轴 | `event_id` (ULID/Snowflake) | 支撑统一交易抽屉秒级还原端到端血缘与排障时间轴 |

---

## 3. 多维正交状态机设计（禁止单一 `status` 表达全链路）

### 3.1 `TransportMessage`（传输与协议安全状态机）

```mermaid
stateDiagram-v2
    [*] --> RECEIVING : 入站流式落盘
    RECEIVING --> CRYPTO_FAILED : 签名/解密/解压炸弹/CIDR拒绝
    RECEIVING --> PERSISTED : 验签解密落盘 + 幂等锁定
    PERSISTED --> MDN_OUTBOXED : 需异步MDN(仅在业务入队事务提交后!)
    PERSISTED --> ACCEPTED : 同步MDN已回或无需MDN
    MDN_OUTBOXED --> ACCEPTED : 异步MDN送达对端
    MDN_OUTBOXED --> MDN_DELIVERY_FAILED : 超过最大退避次数(转人工告警)

    [*] --> OUTBOUND_PREPARING : 出站打包签名加密
    OUTBOUND_PREPARING --> SENDING : 获得租约与Fencing Token
    SENDING --> WAITING_MDN : HTTP 2xx 等待异步MDN
    SENDING --> MDN_VERIFIED : 同步MDN验签+MIC+MsgID通过
    SENDING --> MDN_NEGATIVE : 对端返回否定MDN
    SENDING --> TRANSPORT_FAILED : 明确连接拒绝/4xx(未发包前失败)
    SENDING --> UNCONFIRMED : 超时/断连/节点崩溃(禁止自动重发!)
    WAITING_MDN --> MDN_VERIFIED : 收到合法异步MDN
    WAITING_MDN --> MDN_NEGATIVE : 收到否定异步MDN
    WAITING_MDN --> MDN_TIMEOUT : 超过截止时间(禁止自动重发)
    MDN_TIMEOUT --> LATE_MDN_RECORDED : 收到迟到合法MDN(落库审计+待人工核销)
```

### 3.2 `DeliveryTask` & `BusinessTransaction`（下游投递与不确定态保护状态机）

```mermaid
stateDiagram-v2
    [*] --> CREATED
    CREATED --> VALIDATED : StAEDI + IG 校验通过
    CREATED --> VALIDATION_REJECTED : 语法/IG拒收(触发997=R)
    VALIDATED --> RISK_BLOCKED : 850风险/846质量门禁拦截
    RISK_BLOCKED --> READY_TO_DELIVER : 人工核验放行(审计+理由)
    RISK_BLOCKED --> REJECTED_BY_OPERATOR : 人工驳回(终态)
    VALIDATED --> READY_TO_DELIVER : 门禁通过

    READY_TO_DELIVER --> DISPATCHING : CAS抢占(owner + fencing_token + lease_until)
    DISPATCHING --> DELIVERED : 明确收到业务成功码(非仅HTTP 200)
    DISPATCHING --> RETRY_WAIT : 确定未生效的瞬时错误(未发包/503明确拒收)
    DISPATCHING --> FAILED : 确定业务/参数错误(4xx不可重试)
    DISPATCHING --> UNCONFIRMED : 发送后超时/响应丢失/租约过期/节点宕机

    RETRY_WAIT --> DISPATCHING : 指数退避+Jitter到期
    RETRY_WAIT --> DEAD_LETTER : 达最大重试上限

    UNCONFIRMED --> DELIVERED : 外部只读对账/人工核实确认已生效(留痕)
    UNCONFIRMED --> READY_TO_DELIVER : 人工核实未生效并显式授权重投(新Idempotency-Key)
    UNCONFIRMED --> TERMINATED : 人工终止处理
```

### 核心不变量（Domain Invariants，必须由代码 + DB 约束双重强制）
1. **不可逆终态守卫**：`DELIVERED`、`MDN_VERIFIED`、`REJECTED_BY_OPERATOR`、`TERMINATED` 严禁被并发任务或迟到事件回滚覆写。
2. **`UNCONFIRMED` 隔离铁律**：任何处于 `UNCONFIRMED` 或 `MDN_TIMEOUT` 的任务，**绝对禁止自动调度器重发**，只能通过“只读外部查询核销”或“人工审核确认（带理由、幂等键与新 Attempt）”流转。
3. **版本锁定不变量**：每笔 `BusinessTransaction` 在创建瞬间将 `agreement_version_id`、`schema_version_id`、`mapping_version_id` 写入不可变快照字段；控制面更新配置永远产生新版本，正在执行或历史重放的交易绝不受新版本污染。
4. **Fencing Token 强校验**：所有状态回写 SQL 均必须携带 `WHERE id = ? AND status = 'DISPATCHING' AND owner = ? AND fencing_token = ?`，彻底杜绝 GC 暂停或租约过期后的脑裂写覆盖。
5. **多租户预留边界**：所有新表与核心查询统一携带 `org_id`（Phase 1 默认企业租户或事业部隔离，Phase 4 平滑升级多租户 SaaS 无需推翻主外键结构）。

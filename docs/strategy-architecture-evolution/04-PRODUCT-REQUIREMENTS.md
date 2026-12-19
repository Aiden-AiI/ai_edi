# 04 — 产品需求规格与功能体系设计（Product Requirements）

> **设计原则**：以用户真实业务痛点与行业最佳实践为起点构建完整产品功能地图，不局限于当前已有页面或表结构；所有需求均标明阶段归属（Phase 1–4）与可验证验收标准。

---

## 1. 全景产品功能地图（12 大能力域）

```mermaid
flowchart TB
    subgraph CP["控制面 Control Plane（配置、治理与开发体验）"]
        TP["1. Trading Partner & Agreement"]
        SR["4. Schema & IG Registry"]
        MP["5. Mapping & Transformation Designer"]
        WF["8. Declarative Workflow & Routing"]
        SEC["10. Security, RBAC & Multi-Tenant"]
        DX["11. Developer Experience & Sandbox"]
    end

    subgraph DP["数据面 Data Plane（确定性高可靠执行）"]
        PG["2. Unified Protocol Gateway\n(AS2 / SFTP / HTTP / Webhook / IMAP / S3)"]
        DE["3. Streaming EDI Document Engine\n(X12 / EDIFACT / CSV / JSON / XML)"]
        TX["6. End-to-End Transaction Engine"]
        ACK["7. Independent ACK & MDN Engine"]
    end

    subgraph OPS["运营与智能面 Operations & AI-Native"]
        OC["9. Operations Center & Reconcile"]
        AI["12. Controlled AI Copilot & Agents\n(Mapping / Onboarding / Diagnosis / MCP)"]
    end

    CP -->|"不可变配置版本发布"| DP
    DP -->|"实时状态 / 事件 / 证据"| OPS
    AI -.->|"只读证据检索 / 草稿生成(HITL)"| CP
    AI -.->|"只读诊断 / 建议(零直接写生产)"| OPS
```

---

## 2. 12 大功能域详细需求与验收标准

### 2.1 Trading Partner Management（交易伙伴与协议管理）
- **核心设计决策 `[PROPOSED]`**：**不把所有配置堆进一张扁平 `edi_partner` 表**。拆分为四层解耦模型：
  1. `TradingPartner`（企业/组织与业务主体，如 CarParts vs CarParts-AISIN）；
  2. `PartnerIdentity`（ISA/GS/AS2/GLN 等身份标识，支持 `TEST` / `PROD` 双环境隔离）；
  3. `ConnectionProfile`（协议连接配置：AS2 / SFTP / HTTP / Webhook / IMAP、端点、认证、IP/CIDR、证书引用、并发/限流配额）；
  4. `TradingAgreement`（伙伴级单据协议：单据类型、方向、Schema/IG 版本锁定、Mapping 版本锁定、ACK/MDN 策略、超期 SLA、风控规则）。
- **核心功能**：
  - `[Phase 1]` 本方与伙伴双证书管理（`ACTIVE` + `PARALLEL` 平滑轮换）、到期自动扫描告警、配置变更审计日志；
  - `[Phase 1]` 一键接入向导覆盖“身份 → 证书 → 连通测试 → IG/Mapping 绑定 → 试跑验收”完整闭环；
  - `[Phase 2]` 协议配置不可变版本（Draft → Tested → Published → Deprecated），配置变更使旧连通验收态自动失效；伙伴健康度评分（成功率、MDN/997 准时率、证书剩余天数）。
- **验收标准**：新增同分销商下第二个独立业务身份无需复制代码；测试环境配置绝对无法向生产 AS2 URL 发包；证书轮换期间零中断。

### 2.2 Unified Protocol Gateway（统一协议网关）
- **核心设计**：定义统一 `TransportAdapter` 抽象（`sendStream`、`receiveStream`、`healthCheck`、`capabilities`），业务逻辑与具体传输协议完全解耦；所有协议统一错误分类（`AUTH_FAIL` / `CRYPTO_FAIL` / `TIMEOUT` / `TRANSPORT_UNKNOWN` / `REJECTED`）、有界流式读写、并发与速率限制、统一审计证据。
- **支持范围**：
  - `[Phase 1]` **AS2**（RFC 4130/5402/8098，同步/异步 MDN、全流式入出站、修复出站 HTTP Auth、支持代理可信 CIDR、支持 RSA & ECDSA、支持 mTLS）；**HTTP/REST**（带 SSRF 防护与出站策略）；**Webhook**（Bearer + HMAC 签名 + 防重放 + 幂等键）；**IMAP/IMAPS**（全流式落盘附件，禁用 `PLAIN` 明文默认）。
  - `[Phase 2]` **SFTP / FTPS**（密钥/密码、原子临时文件名、去重游标）；**对象存储适配器**（S3 / OSS / MinIO 统一 `BlobStoragePort`，彻底摆脱本地盘单点）。
  - `[Phase 3–4]` **消息队列（Kafka）**、**AS4 / Peppol**（按欧洲业务真实触发）。
- **验收标准**：所有大文件（>= 500MB）全程流式落盘对象存储/临时卷，JVM 堆增量可控；任意协议超时均落入 `UNCONFIRMED` 而非静默成功或无条件自动重发。

### 2.3 Streaming EDI Document Engine（流式 EDI 报文引擎）
- **核心功能**：
  - `[Phase 1]` **彻底淘汰手写 `String.split` 解析器**，统一使用 `StAEDI` 流式读写 X12；修复 8–64MB 及 >64MB 入站报文流式解析与 997 生成；解除 `004010` 硬编码，支持 `004010` / `005010` 及动态分隔符；解除 855 `BAK02=AC` 单一枚举限制。
  - `[Phase 2]` 自动识别报文格式与版本（X12 ISA12/GS08、EDIFACT UNB/UNH）；支持多 Interchange / 多 Functional Group / 多 Transaction Set 拆分与合并；支持 StAEDI 标准事务集 Schema 校验 + 伙伴 IG 校验（含 Segment 顺序、Loop 层级、最大重复次数、元素数据类型、限定符条件规则）；错误精确输出 `(interchange, group, transaction, loopPath, segmentPos, elementPos, code, humanMessage)`。
  - `[Phase 3]` 扩展 **860 / 865 / 832 / 999 / TA1** 与 **UN/EDIFACT (ORDERS/ORDRSP/DESADV/INVOIC/INVRPT/CONTRL)**。
- **验收标准**：同一 187MB 846 与 64MB+ 入站 X12 均可在 < 256MB 堆增量下完成解析、校验、转换与生成；非法报文 100% 精确定位到段与元素。

### 2.4 Schema & Implementation Guide Registry（规范注册中心）
- **核心功能**：
  - `[Phase 2]` 分层管理：**Base Standard Schema**（只读基线，注意 X12 版权合规，不内置受许可全文） + **Partner Implementation Guide Overlay**（伙伴级覆盖约束：必填段、顺序、基数、枚举、业务校验规则）；
  - **不可变版本化**：已发布的 `SchemaVersion` 严禁原地篡改，历史报文重放始终锁定原始 `schema_version_id`；
  - 变更影响分析（Schema Diff + 关联 Mapping 与伙伴清单检查）+ 兼容性校验（Breaking vs Non-Breaking）。
- **验收标准**：修改某伙伴 IG 后生成新版本 `v2`，回放 30 天前历史报文仍使用 `v1` 准确还原。

### 2.5 Mapping & Transformation Engine（统一映射与转换引擎）
- **设计选型 `[PROPOSED]`**：**收敛当前 4 套映射实现为 1 套“结构化声明式 Mapping DSL + 可视化编辑器 + 流式执行器”**，采用 **轻量化核心单据标准模型（Lightweight Canonical Model，而非大而全的万能模型）** 辅助 850/855/856/810/846 核心单据复用，同时保留 Direct Mapping（EDI ↔ JSON/XML/CSV）逃生舱应对伙伴特殊字段。
- **核心功能**：
  - `[Phase 2]` 完整算子集：条件分支、嵌套 Loop、算术/高精度 `BigDecimal`、字符串处理（拼接/截取/正则/裁剪）、日期与时区转换、码表 Lookup（如 SKU/单位/承运商映射）、聚合（SUM/COUNT）；
  - 版本生命周期：`DRAFT -> TESTED -> PUBLISHED -> ARCHIVED`，内置 Golden Sample 回归门禁（发布前必须全量通过历史测试样本）；
  - 严禁任意脚本执行（无 SpEL/Groovy/JS 注入风险）；大文件（846）走 StAX 流式映射通道，小报文走树模型映射通道。
- **验收标准**：新增伙伴或变更字段映射无需改 Java 代码；历史回归测试一键运行且阻断破坏性发布。

### 2.6 Transaction Management（端到端交易生命周期管理）
- **强制六层状态解耦**（禁止单 `status` 字段混淆）：
  1. **Transport State**（HTTP/AS2/SFTP 传输层：`RECEIVED` / `SENDING` / `TRANSPORT_OK` / `TRANSPORT_FAILED` / `TRANSPORT_UNKNOWN`）
  2. **Protocol Security & MDN State**（`CRYPTO_VERIFIED` / `WAITING_MDN` / `MDN_VERIFIED` / `MDN_NEGATIVE` / `MDN_TIMEOUT`）
  3. **Syntax & IG Validation State**（`SYNTAX_OK` / `SYNTAX_ERROR` / `GUIDE_WARN` / `GUIDE_REJECTED`）
  4. **Functional ACK State**（`NOT_REQUIRED` / `WAITING_997` / `ACK_ACCEPTED` / `ACK_ACCEPTED_WITH_ERRORS` / `ACK_PARTIAL` / `ACK_REJECTED` / `ACK_TIMEOUT`）
  5. **Downstream Delivery State**（`PENDING` / `DISPATCHING` / `DELIVERED` / `DELIVERY_FAILED` / `UNCONFIRMED`）
  6. **Business Reconciliation State**（`OPEN` / `PARTIALLY_FULFILLED` / `FULFILLED` / `DISCREPANCY` / `CANCELLED`）
- **核心不变量**：HTTP 200 ≠ 业务成功；AS2 MDN ≠ 订单入库；997/999 ≠ 订单被分销商接受；`UNCONFIRMED` 必须经人工或外部查询对账核实，严禁自动重发或误标 `SYNCED`。

### 2.7 Independent ACK Management（独立确认管理引擎）
- **核心功能**：
  - `[Phase 1]` 修复 `FunctionalAck997Builder`（严格按事务集归属错误、使用标准 ANSI X12 AK304/AK403 数字错误码、禁止中文写入标准元素）；**997 发送与业务流量物理隔离调度线程池与并发槽位**；迟到异步 MDN 落库审计并触发人工确认告警而非静默丢弃；入站异步 MDN 必须在入队事务提交后才入 Outbox；
  - `[Phase 2]` 支持 997/999/TA1/MDN 全事件溯源；处理重复 ACK、乱序 ACK、迟到 ACK 与冲突 ACK（冲突立即升级异常案例）。

### 2.8 Workflow & Integration（声明式编排与集成）
- **核心决策 `[PROPOSED]`**：**不引入重型 BPMN（Flowable）**。EDI 交易本质是有向无环流水线（DAG），将当前测试态的 `GenericWorkflow V1` 抽象内核与生产态的固定链路收敛为**一套轻量化、声明式、版本化的 Pipeline/DAG 引擎**（支持：接收 → 校验 → 映射 → 风控门禁 → 路由/拆分 → 下游投递 → 确认关联），复用统一数据库 Outbox/Lease 机制。

### 2.9 Operations Center（统一运营与运维中心）
- **核心功能**：
  - 实时总览看板（交易量、SLA 达标率、积压、未确认队列、证书到期、对账异常）；
  - 统一交易中心（按 PO / 运单 / 发票 / AS2 Message-ID / ISA 控制号跨表秒级检索，单页展示六层状态 Timeline、原文/人话 X12/映射前后对比、关联 MDN/997 与下游回执）；
  - 异常中心 & 安全恢复：明确区分 **Retry Step（重试失败步骤）**、**Reprocess Raw（原始报文重跑）**、**Redeliver Downstream（下游重投）**、**Resend Partner（向伙伴重发）**；修复 `SafeReplayService` 使其支持生产 `AS2_TX` 且仅在异步任务终态后更新审计与异常关闭状态；
  - 跨单据三单/四单核对（850↔855↔856↔810↔997）突破 500 单上限并支持分页游标全量核对。

### 2.10 Security, Governance & Administration
- **核心功能**：
  - `[Phase 1]` 修复全部 7 处跨伙伴 IDOR；未绑定 RBAC 的 OA 用户默认 Fail-Closed（无任何伙伴权限，须显式授权）；消除硬编码密钥、修复出站 SSRF、AS2 代理可信 IP、登录/注册限流与审计全覆盖；`DataGovernancePolicy` 集中落地于唯一 LLM 出口；
  - `[Phase 2]` 主密钥版本化与在线轮换（PBKDF2/HKDF + KMS 对接）、本方 AS2 证书双活轮换、Webhook HMAC 签名 + 时间窗防重放；
  - `[Phase 4]` 真·多租户隔离（全表 `tenant_id`、独立存储前缀、独立队列/限流/AI 上下文）。

### 2.11 Developer Experience（开发者体验与测试工具）
- `[Phase 2]` 统一 OpenAPI 3.1 契约文档；内置 **Partner Simulator / AS2 & Webhook Mock Sandbox**；在线 X12 校验器、Mapping 单步调试器、AS2 连通性诊断工具；本地一键启动 + Golden Message 回归 CLI。

### 2.12 AI-Native Capabilities（受控 AI 赋能，详见 `12-AI-NATIVE-ARCHITECTURE.md`）
- 覆盖：AI Mapping Assistant、AI Partner Onboarding、AI EDI Copilot、AI Troubleshooting Agent、结构化 EDI Knowledge Base、统一分层权限 MCP 网关，全量受 `DataGovernancePolicy`、真实 Token 预算与 HITL 审批约束。

---

## 3. 核心 User Stories & 非功能性需求（NFR）

### 关键 User Stories（精选高优先级）
- **US-01（运维安全替换）**：作为 SRE，我希望在不停机的情况下将知行之桥的 AS2 流量切换至 `ai_edi` 多实例集群，即使某个节点发生崩溃重启，在途的 850/855/856/810/846 也不会丢失、不会被其他节点误杀、也不会产生重复建单。
- **US-02（大文件无忧库存）**：作为供应链运营，我希望通过邮箱附件发送 187MB–500MB 的 846 库存 CSV 时，系统能流式转换、执行质量门禁拦截异常清零批次，并在发送期间不拖慢 850 订单与 997 确认。
- **US-03（分钟级异常排障）**：作为 EDI 工程师，当分销商返回 997 拒收或异步 MDN 失败时，我希望在一张交易详情页中同时看到原 X12、人话解析、精确报错段位、伙伴 IG 规则与 AI 根因解释，并能用带幂等键的受控重放安全恢复。
- **US-04（严格安全与权限隔离）**：作为安全管理员，我希望限定某运营人员仅可查看 `CARPARTS` 伙伴数据时，无论其调用 Web API、AI 助手、活动分析还是 MCP 工具，都绝对无法越权读取 `TURN5` 的任何订单或日志，且原始 X12 敏感报文在开启禁止外发策略时绝不离开企业内网。

### 非功能性需求（NFR 基线，待 Phase 1 压测实证）

| 类别 | 指标 | Phase 1 目标（内部生产） | Phase 2–3 目标（企业平台） |
|---|---|---|---|
| **可靠性** | 报文零丢失 / 零误标成功 | 0 丢失、0 `UNCONFIRMED→SYNCED` 误标 | 同左 + 自动对账告警 |
| **可用性** | 核心 EDI 收发可用率 | >= 99.9%（支持双实例滚动升级无中断） | >= 99.95% |
| **吞吐量** | 日均与峰值处理能力 | 稳定支撑 **50,000 份/日**（当前 11k 的 4.5x）、峰值 **20 TPS** | **200,000 份/日**、峰值 **100 TPS** |
| **大文件** | 846 端到端流式处理 | **500MB** 单文件全流式，峰值堆增量 **< 256MB** | 支持 GB 级对象存储分片流式 |
| **延迟** | 997 生成与普通报文处理 | 850 解析映射 P95 < 1s；997 生成 P95 < 5s（不受 846/IMAP 阻塞） | P95 < 500ms；997 P95 < 2s |
| **容灾** | RPO / RTO | RPO <= 1 分钟（MySQL 主从 + 共享/对象存储），RTO <= 15 分钟 | RPO = 0（同步复制），RTO <= 5 分钟 |
| **安全** | 默认安全与越权防线 | Fail-closed 默认值、零高危 SSRF/IDOR、全量操作审计 | 通过渗透测试、密钥在线轮换、可选多租户隔离 |

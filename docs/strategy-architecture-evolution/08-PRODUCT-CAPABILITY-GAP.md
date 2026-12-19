# 08 — 目标产品与现有能力差距分析（Product Capability Gap Matrix）

> **状态标记定义**：`IMPLEMENTED`（生产级可用）、`PARTIAL`（核心已建但存在缺口或边界限制）、`DEFECTIVE`（存在可复现/源码核实的功能或安全缺陷）、`MISSING`（尚未实现）、`REDUNDANT`（存在多套重叠实现）、`DEPRECATED`（已废弃但未清理）。  
> 对应机器可读文件见同目录 [`product-capability-matrix.json`](./product-capability-matrix.json)。

---

## 1. 全域能力差距对照总表（32 项核心能力）

| ID | 产品域 | 目标能力 | 当前状态 | 现有代码位置与行为实证 `[VERIFIED]` | 核心差距与业务影响 | 推荐处置 | 优先级 |
|---|---|---|---|---|---|---|---|
| **CAP-01** | Trading Partner | 伙伴档案、身份与业务主体管理 | `PARTIAL` | `PartnerEntity` / `PartnerConfigurationService` (`edi_partner`) | 扁平单表混合伙伴+连接+协议；策略 JSON 与自证书散落在本地 `data/as2/` | `REFACTOR` | P1 |
| **CAP-02** | Trading Partner | 交易伙伴与本方证书生命周期与双活轮换 | `DEFECTIVE` | `edi_certificate` 支持伙伴 `ACTIVE/PARALLEL`；`As2Runtime.java:371,410` | **本方 PKCS12 证书严禁覆盖/轮换且仅支持 RSA**；到期前需停机手工换证 | `ENHANCE` | **P0** |
| **CAP-03** | Trading Partner | 伙伴一键接入向导与互操作自检 | `PARTIAL` | `PartnerOnboardingWizard.tsx`、`As2Runtime.readiness()` | 仅涵盖基础 AS2 连通，完整生产 850 仍需跨 3 页 10–12 步；测试/生产环境未抽象为独立 Profile | `ENHANCE` | P2 |
| **CAP-04** | Protocol Gateway | AS2 同步/异步 MDN、签名加密与流式收发 | `DEFECTIVE` | `StreamingAs2Channel.java`、`As2Runtime.java`、`As2AsyncMdnCoordinator.java` | ① **`As2Runtime.java:608` 传脱敏 `outboundHttpAuth` 致出站认证必崩**；② `receiveAsyncMdn` 跳过入站 HTTP Auth；③ `As2Controller` 缺 `trusted-proxies` 致反代后 CIDR 失效；④ 无 mTLS；⑤ 迟到异步 MDN 静默丢弃；⑥ 入站异步 MDN 先于入队入 Outbox | `REFACTOR` | **P0** |
| **CAP-05** | Protocol Gateway | 846 邮箱 IMAP 拉取与附件路由 | `DEFECTIVE` | `JakartaImapMailClient.java`、`Inventory846ImapService.java` | ① **`readNBytes(256MiB)` 整块读入堆内存，187MB 极易 OOM**；② 缺密钥时回退硬编码 `"dev-local-imap-cipher-key-only"`；③ 在单线程 `@Scheduled` 阻塞全局 | `REFACTOR` | **P0** |
| **CAP-06** | Protocol Gateway | Webhook 与出站 HTTP 网关 | `DEFECTIVE` | `WebhookNodeService.java`、`OrderHttpGateway.java`、`OrderConfigurationStore.java` | ① **严重出站 SSRF**（`authType=NONE` 放行 `169.254.169.254`/内网）；② Webhook 缺 HMAC 签名与时间窗防重放 | `ENHANCE` | **P0** |
| **CAP-07** | Protocol Gateway | SFTP / FTPS 协议接入 | `MISSING` | 源码与 `pom.xml` 均无实现 | 无法对接仅支持 SFTP 的分销商/零售商或 3PL 仓库 | `BUILD` | P2 |
| **CAP-08** | Protocol Gateway | 对象存储抽象 (`BlobStoragePort` S3/OSS/MinIO) | `MISSING` | 仅 `LocalFileStoragePort` 与本地 `As2FileStore` | 阻塞真正多实例无状态高可用与大文件归档清理 | `BUILD` | **P1** |
| **CAP-09** | Protocol Gateway | 统一协议适配层（解耦业务与传输） | `MISSING` | 各单据服务直接调用 `As2Runtime` / `OrderHttpGateway` | 新增 SFTP/AS4 需改动每个业务单据服务 | `BUILD` | P2 |
| **CAP-10** | EDI Engine | 流式 X12 解析、多版本支持与大文件处理 | `DEFECTIVE` | `StaediTranslationService.java` + 手写 `Order850Translator.java` | ① `Order850Translator` 与 `PartnerConfigurationService` **硬编码仅 `004010`**；② `OrderInboxProcessor:119` 整块 `Files.readAllBytes` 读大文件；③ `8–64MB` 入站 997 必败（读空 JSON），`>64MB` 静默跳过 X12/997 | `REFACTOR` | **P0** |
| **CAP-11** | EDI Engine | 核心单据覆盖（850/855/856/846/810） | `PARTIAL` | 5 类单据全有独立实现 | 855 仅允 `BAK02=AC`（拒收 `AD/RD/RJ`）；856 硬编码 4 层 SOPI 与限定符；846 硬编码单一厂商段布局 | `REFACTOR` | P1 |
| **CAP-12** | EDI Engine | 扩展单据与国际标准（860/865/832/999/TA1/EDIFACT） | `MISSING` | 无实现（仅 AI 意图正则提及） | 制约欧洲渠道与订单变更/目录场景扩展 | `BUILD` | P2 |
| **CAP-13** | Schema Registry | 标准 Schema + 伙伴 IG 分层版本化校验 | `PARTIAL` | `PartnerGuideSpec`、`PartnerGuideEvaluator` | 仅检查扁平段存在与元素长度/枚举；**缺顺序、Loop、基数、数据类型与条件规则校验**；无 StAEDI 事务集 Schema 加载；无不可变版本历史 | `ENHANCE` | P2 |
| **CAP-14** | Mapping Engine | 统一 Mapping 引擎、版本管理与回归测试 | `REDUNDANT` | 4 套引擎共存；`OrderMappingEngine` 存 `edi_workflow_mapping` | 缺算术/字符串/码表/聚合算子；缺 Draft/Published 隔离与历史版本回滚；大文件仅靠硬编码 846 转换器；`GenericXmlMappingEngine` 预览硬编码分隔符 | `REFACTOR` | P2 |
| **CAP-15** | Transaction Mgmt | 端到端多维状态机、幂等与 `UNCONFIRMED` 保护 | `PARTIAL` | `Order850Runtime`、`OutboundSendPolicy`、`Order850Mapper` | `UNCONFIRMED` 防自动重发较好；但存在 **`Order850Runtime:610-611` 跨事务 `edi_850_attempt` 永久毒化重试**、预览消耗真实控制号、控制号无 9 位回绕保护 | `ENHANCE` | **P0** |
| **CAP-16** | ACK Management | 997 生成合规性与独立并发通道 | `DEFECTIVE` | `FunctionalAck997Builder.java:25-58`、`X12Runtime.java:246` | ① **`FunctionalAck997Builder` 写入非标错误码和中文到 `AK304`/`AK403`/`AK404`** 且多 ST 错误串写；② **997 与业务流量共用 `edi_850_dispatch_slot` 及单线程调度器**；③ 无 999/TA1 | `REFACTOR` | **P0** |
| **CAP-17** | Workflow Engine | 可配置声明式流水线 / DAG 编排 | `REDUNDANT` | `WorkflowAdapters`（固定链） + `GenericWorkflow V1`（测试专供） | 生产无法无代码新增单据或自定义路由；V1 硬锁 `127.0.0.1:13316/gw_v1_test` | `REFACTOR` | P2 |
| **CAP-18** | Operations Center | 统一交易检索、跨单据对账与异常安全重放 | `DEFECTIVE` | `UnifiedMessageController`、`DocumentReconcileService`、`SafeReplayService` | ① **`SafeReplayService` 生产 `AS2_TX` 重放必败**（调测试专用 `as2.send()`）；② 异步重放仅 `QUEUED` 即标 `SUCCEEDED/RESOLVED`；③ 对账上限 500 单且共享 owner 释放锁串台 | `ENHANCE` | **P0** |
| **CAP-19** | Security & RBAC | 认证、RBAC 与 Partner-Scope 强隔离 | `DEFECTIVE` | `AdminAccessFilter`、`RbacInterceptor`、`RbacPolicy`、`PartnerScopeFilter` | ① **7 处跨伙伴 IDOR / Scope 绕过**；② 未绑定 OA 用户默认 `Set.of("*")` 全伙伴可读；③ 本地注册无开关无限流且与 OA 账号命名空间冲突；④ 登录事件不写审计；⑤ 缺 Bean Validation 实现 | `REFACTOR` | **P0** |
| **CAP-20** | Security & Secrets | 主密钥 KDF、凭证加密与安全扫描 | `DEFECTIVE` | `CredentialCipher.java`、`Inventory846ImapService.java:116`、`check-database-secrets.py` | 单轮无盐 SHA-256 KDF 无密钥版本无法轮换；IMAP 回退硬编码密钥；历史凭证轮换 Runbook S1–S11 未 `RELEASE_VERIFIED`；`dev` 默认连公网明文 MySQL | `REFACTOR` | **P0** |
| **CAP-21** | Multi-Tenancy | 真·多租户数据/存储/AI 隔离 | `MISSING` | 全站硬编码 `orgId = "default"` | 当前严禁作为对外多租户 SaaS 商用 | `DEFER` | P4 |
| **CAP-22** | Perf & HA | 调度隔离、连接池配比与多实例 HA | `DEFECTIVE` | `Application.java`、`Inventory846Service.java:115`、`application-prod.yml` | ① **26 个 `@Scheduled` 共用 1 线程**；② **HikariCP `max=10`** 严重偏小；③ **`Inventory846Mapper.recover()` 启动误杀集群同行在途任务**；④ prod 开启无锁 `ShadowInboxService`；⑤ 每次 AS2 入站全表查 `partners.list()` 2–3 次 | `REFACTOR` | **P0** |
| **CAP-23** | DevOps & DB | 数据库迁移、容器优雅停机与 CI 门禁 | `DEFECTIVE` | `start.sh:54`、`docker-compose-app.yml`、`SchemaGuard.java`、`.github/workflows/ci.yml` | ① `start.sh` 用 `docker rm -f` 绕过 65s 优雅停机且漏挂 `/data/edi`；② 无 Flyway；`SchemaGuard` 仅查 39/74 表；③ GitHub CI 漏跑 `AiOffRegressionTest` | `ENHANCE` | **P0** |
| **CAP-24** | Frontend UX | 控制面交互体验与高危操作二次确认 | `PARTIAL` | `frontend/ai-edi-frontend/apps/web/` | 3 处删除/撤权单击无弹窗、850 风险放行预填备注、首页跳转丢参数、`OrderTracePanel` 缺人话 X12、双 MCP 面板重叠、硬编码旧系统文案 | `ENHANCE` | P1 |
| **CAP-25** | AI Governance | AI 数据最小化脱敏、端点限制与 Token 预算 | `DEFECTIVE` | `DataGovernanceService`、`DataGovernanceRedactor`、`MappingAiController`、`EdiAgentService` | ① `sanitizeText()` 零调用；② `redact()` 仅打标签不剥离原始 EDI；③ `fromSample()` 直传 256KiB 原始 XML/X12；④ `LOCAL_ONLY` 未在 `AiGatewayService` 生效；⑤ Agent Chat 上报 `0` Token 绕过日预算 | `REFACTOR` | **P0** |
| **CAP-26** | AI Copilot & Agent | 持久 Agent 运行时、自然语言运维与故障诊断 | `PARTIAL` | `AgentRuntimeService` (P3–P22)、`EdiAgentService`、`ExceptionHubService` | 运行时底座扎实且 `AiOffRegressionTest` 通过；但存在 Partner-Scope 越权、后台调度丢失 Principal、`slowToolCannotExceedTotalDeadline` 脆弱单测、P2 Prompt 未入 `PromptCatalog` | `ENHANCE` | P1 |
| **CAP-27** | AI Mapping & Onboarding | 样例生成映射、指南 Diff 与智能接入 | `PARTIAL` | `MappingAiController`、`PartnerGuideService.diffAndAssist()` | 已有雏形；缺脱敏保护、缺自动化回归套件与完整 PDF/邮件解析接入 | `ENHANCE` | P3 |
| **CAP-28** | AI Knowledge Base | 结构化 EDI 知识库（带版本/权限/溯源） | `PARTIAL` | `AgentMemoryService`（仅 API KV 存储） | 无前端管理界面、无过期治理、无标准/案例结构化知识体系 | `ENHANCE` | P3 |
| **CAP-29** | MCP Integration | 统一 `ai_mcp` 分层权限工具网关 | `DEFECTIVE` | `McpReadToolsService` + `ExternalMcpService` + `EdiReadToolController` | 两套客户端重叠；URL 传 `?api_key=`；回呼丢失调用者 Partner-Scope；缺少四级权限模型与审计落库 | `REFACTOR` | **P0** |
| **CAP-30** | Developer Experience | OpenAPI、沙箱模拟器与 Golden 回归工具 | `MISSING` | 无 OpenAPI 导出、无内置 Partner Simulator CLI | 联调与回归高度依赖手工造包与外部测试环境 | `BUILD` | P2 |
| **CAP-31** | Observability | OpenTelemetry 全链路 Trace 与压测基线 | `PARTIAL` | OpenObserve 查询 + `edi_metrics_rollup`；`loadgen.mjs` 仅 GET | 缺 OTel TraceID 贯通；缺真实 MySQL + 187MB 846 + 故障注入压测基线 | `ENHANCE` | P1 |
| **CAP-32** | Legacy Cleanup | 旧 DDD 闲置栈与僵尸表/依赖清理 | `DEPRECATED` | `ai-edi-case`、`As2ReceiveController`、`SynchronousAs2Channel`、11 张闲置表、9 个未使用依赖、`OnboardingPage.tsx` | 长期增加理解、维护与安全审计面负担 | `REMOVE` | P2 |

---

## 2. 差距分布统计汇总 `[VERIFIED]`

- **`DEFECTIVE`（存在核实缺陷，需优先止血）**：**12 项**（其中 11 项定级 **P0**）
- **`PARTIAL`（部分实现，需演进增强）**：**10 项**
- **`MISSING`（完全缺失，按路线分期补齐）**：**6 项**
- **`REDUNDANT`（多套重叠，需收敛统一）**：**2 项**
- **`DEPRECATED`（废弃残留，需计划退场）**：**1 项**
- **`IMPLEMENTED`（无重大缺口直接保留）**：**1 项**（`AiOffRegressionTest` 所保障的离线降级骨架，其余细项多归属 `PARTIAL`/`DEFECTIVE`）

> **核心结论**：`ai_edi` 并不缺“功能广度”（它已经写了很多前沿特性），它最迫切需要的是 **“把已建核心链路的 P0 安全/可靠/性能漏洞彻底封死，并把多套重复与单机耦合的实现收敛为干净、稳健的企业级内核”**。

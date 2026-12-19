# 00 — 执行摘要与 Go/No-Go 战略决策报告（Executive Summary）

> **2026-12-20 复审收敛** · 本文保留原审计基线与初版设想。当前正式方案见 [19 · 重构复审与里程碑](19-REFACTOR-REVIEW.md)、[20 · 运营交互与后端契约](20-OPERATIONS-DESIGN.md)、[23 · 自定义业务对账](23-CUSTOM-RECONCILIATION.md)、[24 · 控制台 UI 设计规范](24-CONSOLE-UI-DESIGN-SPEC.md)、[25 · 核心数据与命令契约](25-CORE-DATA-AND-COMMAND-CONTRACT.md)及[16 · 切流与回退修订稿](16-MIGRATION-REPLACEMENT-PLAN.md)。

> **研究日期**：2026-12-01  
> **审计代码基线**：`feat/20261129-p2-ai-closed-loop`（`HEAD = 3b239fa`，Java 52,970 LOC + 前端 41,090 LOC + SQL 102 表）  
> **本地验证基线 `[VERIFIED / REPRODUCED]`**：`bash scripts/ci.sh` 全绿（Java 1,196 运行 / 0 失败 / 47 跳过；前端 67 文件 236 项全过；`AiOffRegressionTest` & `PersistenceLayerArchitectureTest` 通过）；`./scripts/test-java.sh protocol` AS2 协议联调测试全过，同时复现 1 项脆弱超时单测（`AgentRuntimeServiceTest.slowToolCannotExceedTotalDeadline:111`）及全站缺少 Bean Validation 实现日志告警。

---

## 1. 核心裁决：上线 Go/No-Go 判断

| 评估维度 | 当前裁决 | 核心依据（均经源码/配置/运行实证） |
|---|---|---|
| **直接替换知行之桥（生产切流）** | **🔴 NO-GO（条件放行：须先清零 13 项 P0）** | 存在多个经源码核实的生产阻断级漏洞：AS2 出站 HTTP Auth 因脱敏必崩、846 IMAP 整块 256MiB 进堆 OOM、8–64MB 入站 997 必败且 >64MB 静默丢 997、26 个定时任务共用单线程且 997 与业务抢槽、入站异步 MDN 先于入队入 Outbox、850 跨事务毒化重试、多实例启动误杀 846 在途任务、7 处跨伙伴 IDOR、严重出站 SSRF、AI 数据治理出口形同虚设、`start.sh` 强杀容器绕过优雅停机。 |
| **多实例集群高可用部署** | **🔴 NO-GO** | `edi.as2.cluster-mode=true` 仅跳过本地文件锁；`As2FileStore` 本地盘强耦合（无对象存储 `BlobStoragePort`）、`Inventory846Mapper.recover()` 节点启动全局重置、内存下载票据、本方证书无法在线轮换、生产强制开启无锁 `ShadowInboxService`。 |
| **对外多租户 SaaS 商业化** | **🔴 NO-GO（战略暂缓至 Phase 4）** | 全站硬编码 `orgId="default"`，无租户级数据/存储/队列/密钥/AI 隔离，且外部付费市场假设未经验证（`[UNKNOWN]`）。 |
| **工程资产与演进基础评估** | **🟢 STRONG FOUNDATION（不应推倒重来）** | 核心协议库选型正确（`phase2-lib` + `StAEDI`，均商用友好）、850/855/856/846/810/997 业务主干与跨单据对账已跑通、`UNCONFIRMED` 禁自动重发原则落地较好、`AiOffRegressionTest` 守住了确定性底线、测试基数大（1,432 项自动化测试）。**通过 4–5 周精准 P0 止血 + 6–7 周 HA 与 Shadow 切流即可安全替换知行之桥。** |

---

## 2. 产品战略重新定位结论（详见 `01`–`03`）

- **拒绝陷阱**：明确**不做通用低代码 iPaaS**（不与 Boomi/MuleSoft 拼连接器数量），**不做重人力全托管网络**（SPS Commerce 模式），**不让 AI 接管确定性主链路**，**不在内部稳定前过早建设多租户 SaaS 与跨洲多 Region**。
- **确立三步走核心定位**：
  1. **近期（Phase 1，0–3 个月）**：**内部生产级企业 EDI 平台** — 清零 13 项 P0，实现日均 11k–50k 报文与 187MB–500MB 846 零丢失、真流式、真双实例 HA，**分销商零感知平滑替换知行之桥**；
  2. **中期（Phase 2，3–8 个月）**：**标准化企业 B2B/EDI 集成平台** — 统一协议网关（新增 SFTP/FTPS）、对象存储解耦、Schema Registry + 统一版本化 Mapping DSL + 声明式 DAG 流水线，使新伙伴接入周期降至 **<= 3–5 天**、无需改 Java 代码；
  3. **差异化终极定位（Phase 3，8–14 个月）**：**AI-Native B2B 集成平台** — 建立在 100% 确定性数据面之上的受控 AI 副驾驶（异常中文根因诊断、850/846 风险解释、IG 变更 Diff 与映射草稿回归、四级权限 `ai_mcp` 网关与结构化 EDI 知识库），并保持 `AI_OFF` 100% 离线可用。

---

## 3. Top 10 经源码核实的最高优先级风险摘要（P0）

1. **AS2 出站认证崩溃与入站异步 MDN 鉴权/事务漏洞**（`OPT-001`、`OPT-002`）：`As2Runtime.java:608` 传脱敏 `policy()` 导致出站认证必抛解密异常；`As2Runtime.java:965-1007` 先提交异步 MDN Outbox 再写订单队列，入队失败仍会向伙伴发正面 MDN 致丢单。
2. **大文件流式 3 处 OOM/丢 ACK 破坏**（`OPT-004`、`OPT-005`）：`JakartaImapMailClient.java:132` 整块 `readNBytes(256MiB)` 进堆；`OrderInboxProcessor.java:119` 整块 `Files.readAllBytes`；`As2Runtime.java:854-890` 与 `X12Runtime.java:148` 脱节导致 8–64MB 997 必败、>64MB 静默丢 997。
3. **单线程调度雪崩与 ACK 零隔离**（`OPT-006`）：26 个 `@Scheduled` 共用 Spring 默认 1 线程（IMAP/Async MDN 直接冻结全站 997 与业务派发）；997 与业务共享 `edi_850_dispatch_slot`；prod HikariCP `max=10` 严重倒挂；每次 AS2 入站全表查 `partners.list()` 2–3 次。
4. **7 处跨伙伴 IDOR 与 Fail-Open 权限**（`OPT-008`）：`EdiReadToolController`、`AiWorkbenchController`、`EdiAgentService`（含后台 `@Scheduled` 丢失 Principal 触发全放行）、`FunctionalAckController`、`IncidentAiController`、`PartnerConfigurationController.create`、`Inventory846ImapController.listChannels` 存在跨伙伴越权；未绑定 OA 用户默认获 `Set.of("*")` 全伙伴可读。
5. **多条严重出站 SSRF 与 AS2 边缘失防**（`OPT-009`）：`OrderConfigurationStore` 无鉴权模式放行 `http://169.254.169.254`/内网，AS2/MCP/AI/钉钉均无私网隔离；`As2Controller` 缺 `trusted-proxies` 致反代后 CIDR 失效；未知 AS2 头 Fail-Open 允许匿名 8MiB 磁盘洪泛。
6. **AI 数据治理形同虚设与 MCP 越权**（`OPT-010`）：`DataGovernanceService.sanitizeText()` 零调用；`DataGovernanceRedactor` 不实际剥离原始 EDI；`MappingAiController.fromSample()` 直传 256KiB 原始 XML/X12；`LOCAL_ONLY` 仅覆盖局部；Agent Chat 上报 `0` Token 绕过日预算；旧 MCP `?api_key=` 走 URL 查询串。
7. **多实例启动误杀 846 与本地盘耦合**（`OPT-007`、`OPT-014`）：`Inventory846Mapper.recover()` 启动全局重置在途任务杀害健康节点；prod 硬编码开启无锁 `ShadowInboxService`；`As2FileStore` 本地文件阻塞无状态扩容。
8. **850 跨事务毒化、生产重放失效与 997 非标中文**（`OPT-003`、`OPT-005`、`OPT-011`）：`Order850Runtime:610-611` 跨事务失败可永久锁死 `uk_850_attempt_inflight`；`SafeReplayService` 生产 `AS2_TX` 必败且异步任务 `QUEUED` 即误标 `SUCCEEDED/RESOLVED`；`FunctionalAck997Builder` 向标准元素写入中文与非标字符串。
9. **密钥管理与本方证书无法轮换**（`OPT-012`）：`Inventory846ImapService:116` 硬编码回退 AES 密钥；`CredentialCipher` 单轮无盐 SHA-256 无法轮换主密钥；本方 AS2 证书严禁轮换且仅支持 RSA；历史凭证轮换 Runbook 未 `RELEASE_VERIFIED`。
10. **生产发布强杀进程与迁移门禁缺口**（`OPT-013`）：`start.sh:54` 使用 `docker rm -f` 绕过 65s 优雅停机且漏挂 `/data/edi`；`docker-compose-app.yml` 缺 prod 配置；无 Flyway 且 `SchemaGuard` 仅检 39/74 活跃表；GitHub CI 漏跑 `AiOffRegressionTest`。

---

## 4. 完整交付物导航索引（19 份报告 + 4 份机器可读 JSON）

| 文档 / 文件 | 核心主题 |
|---|---|
| [`01-PRODUCT-STRATEGY.md`](./01-PRODUCT-STRATEGY.md) | 十问战略回答、10 种定位评估、用户 JTBD 模型、核心价值与产品边界红线 |
| [`02-MARKET-COMPETITIVE-RESEARCH.md`](./02-MARKET-COMPETITIVE-RESEARCH.md) | 12 款商业产品 21 维度深度对比与竞争启示 |
| [`03-GITHUB-TECHNICAL-RESEARCH.md`](./03-GITHUB-TECHNICAL-RESEARCH.md) | EDI/协议/集成/AI 开源项目源码、许可、国际标准合规与取舍论证 |
| [`04-PRODUCT-REQUIREMENTS.md`](./04-PRODUCT-REQUIREMENTS.md) | 12 大功能域完整规格、核心 User Stories 与量化 NFR |
| [`05-PRODUCT-UX-DESIGN.md`](./05-PRODUCT-UX-DESIGN.md) | 前端 41k LOC 体验审计、目标信息架构、用户旅程、高危二次确认规范与低保真原型 |
| [`06-DOMAIN-MODEL.md`](./06-DOMAIN-MODEL.md) | 8 大限界上下文、ER 聚合边界、核心概念强区分与多维正交状态机 |
| [`07-CURRENT-ARCHITECTURE-AUDIT.md`](./07-CURRENT-ARCHITECTURE-AUDIT.md) | 现有真实代码拓扑、模块膨胀与重复引擎实证、JDK 17 本地 CI 与协议实测基线 |
| [`08-PRODUCT-CAPABILITY-GAP.md`](./08-PRODUCT-CAPABILITY-GAP.md) | 32 项产品能力对照差距矩阵（`DEFECTIVE`/`PARTIAL`/`MISSING`/`REDUNDANT`） |
| [`09-RELIABILITY-AUDIT.md`](./09-RELIABILITY-AUDIT.md) | 20 项故障一致性分析、幂等键体系与 13 项历史审计议题逐条代码复核 |
| [`10-SECURITY-AUDIT.md`](./10-SECURITY-AUDIT.md) | 7 处 IDOR、SSRF、密钥/证书、AS2 边缘安全与三级部署多租户隔离要求 |
| [`11-PERFORMANCE-HA-AUDIT.md`](./11-PERFORMANCE-HA-AUDIT.md) | 3 处大文件流式破坏、单线程调度与连接池瓶颈、舱壁隔离设计与 HA 阻断清单 |
| [`12-AI-NATIVE-ARCHITECTURE.md`](./12-AI-NATIVE-ARCHITECTURE.md) | AI 与确定性边界、6 项 P0 治理漏洞、六大 AI-Native 能力与 `ai_mcp` 四级权限设计 |
| [`13-TARGET-ARCHITECTURE.md`](./13-TARGET-ARCHITECTURE.md) | 模块化单体 + 逻辑/物理可选 Control/Data Plane 分离、Maven 模块重整与部署拓扑 |
| [`14-OPTIMIZATION-BACKLOG.md`](./14-OPTIMIZATION-BACKLOG.md) | 26 项优化决策完整证据链（13 项 P0 + 6 项 P1 + 4 项 P2 + 2 项 P3 + 1 项 P4） |
| [`15-TEST-EVALUATION-FRAMEWORK.md`](./15-TEST-EVALUATION-FRAMEWORK.md) | 五层验证金字塔、协议/业务/安全负向矩阵、Golden Dataset、12 项故障注入与 SLO |
| [`16-MIGRATION-REPLACEMENT-PLAN.md`](./16-MIGRATION-REPLACEMENT-PLAN.md) | 知行之桥四维迁移清单、控制号 $N+100000$ 衔接、5 阶段 Shadow→灰度切流与 3 分钟回滚 |
| [`17-PRODUCT-ROADMAP.md`](./17-PRODUCT-ROADMAP.md) | Phase 1A → Phase 4 里程碑、人力估算、硬退出门禁与关键路径风险 |
| [`18-RESEARCH-EVIDENCE-INDEX.md`](./18-RESEARCH-EVIDENCE-INDEX.md) | 全部商业/开源/标准/代码/实测证据总索引及 Blocked/Unknown 限制声明 |
| **机器可读 JSON 资产** | [`product-capability-matrix.json`](./product-capability-matrix.json) · [`optimization-backlog.json`](./optimization-backlog.json) · [`architecture-decisions.json`](./architecture-decisions.json) · [`acceptance-test-matrix.json`](./acceptance-test-matrix.json) |

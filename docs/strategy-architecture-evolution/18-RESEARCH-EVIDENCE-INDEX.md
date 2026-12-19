# 18 — 研究来源、代码实证与限制索引（Research Evidence Index）

> **研究基准日期**：2026-12-01  
> **代码仓库 Commit**：`3b239fa`（分支 `feat/20261129-p2-ai-closed-loop`）  
> 本文件汇总全部外部商业产品资料、GitHub 开源项目参考、国际标准、内部源码/测试实证及研究限制声明，确保所有重要结论可追溯、可复验。

---

## 1. 商业产品外部调研索引（2026-12-01 联网核实）

| 产品名称 | 参考来源域名 / 官方入口 | 核实要点 | 研究限制 `[UNKNOWN]` |
|---|---|---|---|
| **CData Arc**（知行之桥同源架构） | `cdata.com` / AWS & Azure Marketplace 公开资料 | 轻量级可视化 B2B/EDI+MFT、支持 X12/EDIFACT/AS2/AS4/SFTP、按版本订阅（Arc MFT Unlimited ~\$35,000/年，不按报文抽成） | 内部并发调度与存储引擎源码未公开 |
| **IBM Sterling B2B Integrator & webMethods B2B** | `ibm.com` / 官方产品与 SaaS 资料 | Sterling BPML、高可用集群与 AI 异常搜索；webMethods B2B 自助伙伴接入 Portal、IBM VAN 与混合云部署 | 内部持久化细节与大客户定制合同价未公开 |
| **AWS B2B Data Interchange & Transfer Family** | `aws.amazon.com` / `repost.aws` | Serverless S3+EventBridge 架构、Drummond 认证托管 AS2/SFTP、Bedrock **GenAI 样例生成确定性映射代码**、按活跃伙伴与转换步数计费 | 内部 GenAI Prompt 与评测集未公开 |
| **Orderful** | `orderful.com` / 公开定价与 API 资料 | API-first（Mosaic JSON API）、实时伙伴指南校验引擎、透明月费（Web EDI \$99–\$189/伙伴/月，Integrated \$399+/月） | 内部规则引擎实现细节未公开 |
| **Cleo Integration Cloud / SPS Commerce / TrueCommerce / Seeburger BIS / Boomi / MuleSoft** | `cleo.com`、`truecommerce.com`、`mulesoft.com`、Gartner/G2/行业公开对比 | 托管零售网络 vs 混合生态编排 vs 企业 iPaaS（Boomi 控制面/Atom 分离、MuleSoft Anypoint Partner Manager + DataWeave） | 专有核心源码及未公开 SLA 条款 |

---

## 2. GitHub 开源项目与框架技术索引（2026-12-01 联网核实）

| 项目 | 官方仓库 / 链接 | 最新稳定版（调研日） | 许可证 | 关键源码参考组件 | 在 `ai_edi` 中的核实状态与决策 |
|---|---|---|---|---|---|
| **phax/phase2** | https://github.com/phax/phase2 | `v6.3.2` | BSD / Apache 2.0 | `AS2SenderModule`, `AS2ReceiverHandler`, `BCCryptoHelper`, `MIC` | `pom.xml:40` 当前使用 **`6.2.0`** `[VERIFIED]`；`KEEP & UPGRADE` |
| **xlate/staedi** | https://github.com/xlate/staedi | `v1.26.4`（Maven Central `1.26.7`） | Apache 2.0 | `EDIInputFactory`, `EDIStreamReader`, `EDIStreamWriter`, `SchemaFactory`, `EDISchema` | `pom.xml:41` 当前使用 **`1.26.3`** `[VERIFIED]`；`KEEP & EXPAND` |
| **OpenAS2** | https://github.com/OpenAS2/OpenAs2App | `v4.15.0` | **GPLv3** | `AS2ReceiverHandler`, `AS2SenderModule`, `DbTrackingModule`, `ResenderModule` | 不引入代码（GPLv3 传染风险）；借鉴 MDN 关联追踪设计 |
| **mendelson AS2** | https://github.com/robertjchristian/as2 | 社区版 / 商业版 | 双许可（集群商业） | AS2 服务端与互操作验证 | 不引入代码；可作为本地互操作测试对端 |
| **Smooks** | https://github.com/smooks/smooks | `2.x` | Apache 2.0 / LGPL v3 | SAX 流式过滤器 + DFDL/XSD EDI Cartridge | 不引入（与 StAEDI 重叠且 DFDL 过重） |
| **Bots EDI** | https://bots-edi.org | Python 3 社区分支 | **GPLv3** | Django 翻译台 + 语法/脚本分离 | 不引入（GPLv3 且技术栈异构） |
| **Apache Camel / Spring Integration / Apache NiFi** | `apache.org` / `spring.io` | 活跃主线 | Apache 2.0 | EIP 路由、JDBC Store、Content/FlowFile/Provenance 分层 | 不整体引入重型框架；借鉴 EIP 语义与 NiFi 内容/元数据/血缘分层 |
| **Temporal / Kestra / Flowable / n8n / Debezium** | GitHub 官方库 | 活跃主线 | MIT / Apache 2.0 / **n8n SUL Fair-Code** | Durable Execution、Outbox CDC、YAML DAG、BPMN | Phase 1–2 不引入重中间件；借鉴 Attempt History 与 Fencing；n8n SUL 禁商用 SaaS |
| **OpenTelemetry** | CNCF / `opentelemetry.io` | 活跃标准 | Apache 2.0 | Trace/Metrics/Logs 厂商中立规范 | Phase 1B/2 优先引入对接 OpenObserve |
| **Spring AI / LangChain4j / LangGraph / OpenAI Agents SDK / MCP** | `spring.io` / GitHub / `modelcontextprotocol.io` | Spring AI `1.0.0` 等 | Apache 2.0 / MIT | Advisors、Structured Output、HITL Checkpoint、MCP JSON-RPC Streamable HTTP | `ai_edi` 声明 `spring-ai-bom:1.0.0` 但零导入 `[VERIFIED]`；借鉴 Advisors 理念强化统一 `AiGatewayService` |

---

## 3. 国际标准与规范索引

| 标准 | 权威标识 | 类型与授权要点 |
|---|---|---|
| **AS2 传输** | IETF **RFC 4130** (+ Errata) | 正式标准，IETF BCP 78/79 自由实现 |
| **AS2 压缩** | IETF **RFC 5402** | 正式标准（ZLIB），须落实防压缩炸弹有界解压 |
| **AS2 多附件** | IETF **RFC 6362** | 正式标准，按需扩展 |
| **MDN 回执** | IETF **RFC 8098**（替代 RFC 3798） | 正式标准，强校验签名 + MIC + `Original-Message-ID` |
| **S/MIME 4.0** | IETF **RFC 8551** | 正式标准，优先 SHA-256/384/512 + AES-128/256 |
| **ANSI X12** | ASC X12 (`004010`/`005010`/`008010`) | 正式标准；**受 ASC X12 版权保护，严禁未经授权复制分发官方标准字典或商业 IG 原文** |
| **UN/EDIFACT & GS1 EANCOM** | UNECE / GS1 | UNECE 国际标准公开目录 / GS1 零售实施指南 |
| **AS4 / ebMS 3.0 / Peppol** | OASIS / OpenPeppol AISBL | OASIS 免版税实现；Peppol 需官方 Access Point 注册 |

---

## 4. 内部代码与运行测试一手证据索引 `[VERIFIED / REPRODUCED]`

### 4.1 本地实测运行证据（2026-12-01，JDK `17.0.20`，Maven `3.9.16`，Node `v26.7.0`）
1. **代码规模统计**：
   - 后端 Java：499 主文件 / **52,970 LOC**（`ai-edi-app`: 27,157 [51.3%]，`ai-edi-infrastructure`: 12,579，`ai-edi-domain`: 10,277，`ai-edi-trigger`: 1,227，`ai-edi-case`: 945，`ai-edi-types`: 490，`ai-edi-api`: 295）；189 个 Java 测试文件。
   - 前端 TS/TSX：**41,090 LOC**；67 个 Vitest 测试文件。
   - 数据库表：**102 张独立表**（`ai_edi.sql`: 20 [11 未用]，`resources/db/*.sql`: 74，`generic-workflow/v1.sql`: 8）。
2. **统一门禁 `bash scripts/ci.sh`**：退出码 `0`（PASS）
   - `scripts/check-database-secrets.py`：`0 findings`
   - `scripts/check-schema-baseline.py`：`PASS`
   - Maven 单元测试总计：**1,196 运行 / 0 失败 / 0 错误 / 47 跳过**
   - 前端 `typecheck + lint + test`：**67 test files / 236 tests passed**
   - `AiOffRegressionTest` + `PersistenceLayerArchitectureTest`：**2/2 passed**
   - 附带发现：运行日志高频输出 `OptionalValidatorFactoryBean - NoProviderFoundException`（缺少 Bean Validation 实现）。
3. **协议联调 `MAVEN_OFFLINE=true ./scripts/test-java.sh protocol`**：退出码 `1`
   - AS2 真实协议测试（`SynchronousAs2ChannelTest` 7/8 运行 1 跳、`As2MimeProtocolTest` 4/4、`As2ReceiveConcurrencyTest` 6/6、`As2AsyncMdnAndStreamingTest` 4/4、`As2ApiTest` 14/15 运行 1 跳）**全部通过**；
   - **复现脆弱测试 `[REPRODUCED]`**：`AgentRuntimeServiceTest.slowToolCannotExceedTotalDeadline:111 expected: <TIMEOUT> but was: <LIMIT_REACHED>`。

### 4.2 关键缺陷源码锚点速查
- **AS2 & 协议**：`As2Runtime.java:371,410,448-456,577,608,667,854-890,908,965-1007,1260-1276,1313-1315,1360-1390`；`As2Controller.java:177,186,203,217,229`；`StreamingAs2Channel.java:222,255,381,487-507`
- **大文件流式与 IMAP**：`JakartaImapMailClient.java:69-70,85-99,132-140`；`Inventory846ImapService.java:115-118,211,463-490`；`OrderInboxProcessor.java:119-126`；`X12Runtime.java:148-155,246,285`
- **X12 & 997 & Mapping**：`Order850Translator.java:56-143`；`Order855Translator.java:31-32`；`FunctionalAck997Builder.java:25-58`；`PartnerConfigurationService.java:60-74,101-102`；`GenericXmlMappingEngine.java:69,109`
- **可靠性 & 重放 & HA**：`Order850Runtime.java:610-611`；`Order850Mapper.java:87-99,375,402`；`Inventory846Service.java:115-123,290`；`Inventory846Mapper.java:218-229`；`SafeReplayService.java:167-252`；`DocumentReconcileService.java:76,124,139`；`ConfigurationWriterLease.java:21-24`；`SchemaGuard.java:11-27`；`application-prod.yml:27-36,53-70`
- **安全 & IDOR & SSRF**：`RbacPolicy.java:40-41`；`AdminAccessFilter.java:82-90,101-109,137-158`；`RbacInterceptor.java:126-133,179-197`；`PartnerScopeFilter.java:16,29,35`；`EdiReadToolController.java:43-62`；`AiWorkbenchController.java:24-60`；`EdiAgentController.java:39-82`；`EdiAgentService.java:438-471,786,892-1201`；`FunctionalAckController.java:13-15`；`IncidentAiController.java:16-33`；`PartnerConfigurationController.java:45-50`；`Inventory846ImapController.java:32-36`；`OrderConfigurationStore.java:82-138`；`CredentialCipher.java:17-21`
- **AI 治理 & MCP**：`DataGovernanceService.java:148`；`DataGovernanceRedactor.java:146-148`；`MappingAiController.java:141-158`；`McpReadToolsService.java:77`
- **DevOps & 前端**：`docs/dev-ops/app/start.sh:54,68-69`；`docs/dev-ops/docker-compose-app.yml`；`docs/dev-ops/credential-rotation-runbook.md:3,163-180`；`.github/workflows/ci.yml`；`AlertsPage.tsx:134,172,502,627`；`GovernancePage.tsx:104,178`；`OrderSyncPage.tsx:100,620-644`；`MonitoringPage.tsx:86-93`；`MessagesPage.tsx:138`；`AiSettingsPage.tsx:30-58`；`As2Panel.tsx:544`

---

## 5. 研究限制与未验证项声明（Blocked / Unknown）

1. **`[BLOCKED]` 真实 MySQL 8 与外部联调测试**：本机未启动测试 MySQL 8 实例且遵守约束未连接外部生产/测试分销商或公司 OA，因此 29 项 `*MySqlTest`、2 项 `Oa*LiveTest` 及 4 项压测/大文件测试处于跳过状态，需在独立预发环境运行补齐。
2. **`[UNKNOWN]` 外部商业市场定价与客户访谈**：缺少真实外部客户访谈数据，所有面向外部 SaaS 商业化的假设与用户需求模型均明确标记为 `[INFERRED]` 或 `[UNKNOWN]`，不得视作商业立项依据。
3. **`[UNKNOWN]` 生产真实性能 SLO**：尚未在真实 MySQL 8 + 对象存储双实例环境完成 50k/日与 500MB 846 满载压测，所有 SLO 当前均为待验证目标值。
4. **`[BLOCKED]` 完整分销商私有实施指南**：CarParts / CarParts-AISIN / Turn5 等分销商完整正式 IG PDF 与历史知行之桥生产故障工单未纳入仓库，迁移前须由业务与实施团队提供以补齐 Golden Message Dataset。

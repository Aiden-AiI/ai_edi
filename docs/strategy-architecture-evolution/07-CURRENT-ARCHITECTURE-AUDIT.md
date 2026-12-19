# 07 — 现有系统真实架构深度审计（Current Architecture Audit）

> **审计声明**：以下全部结论均基于对 `ai_edi` 仓库实际源码、POM 配置、SQL 脚本、YAML 配置及运行测试日志的直接检查（`HEAD = 3b239fa`），**不采信 README 或历史设计文档中的理想描述**。

---

## 1. 真实技术栈与依赖清单 `[VERIFIED]`

| 层级 | 实际依赖与版本（`pom.xml`） | 现状实证备注 |
|---|---|---|
| **语言与运行时** | Java 17 (`ms-17.0.20` 本地验证) | **必须锁定 JDK 17**（本机默认 JDK 26 会导致 Mockito/ByteBuddy 失败） |
| **后端框架** | Spring Boot `3.4.3` | **无 Spring Security**（自定义 `AdminAccessFilter` + `RbacInterceptor`）；**无 Jakarta Bean Validation 实现**（运行日志频繁报错 `NoProviderFoundException`，`@Valid` 实际未生效！） |
| **AS2 协议栈** | `com.helger.phase2:phase2-lib:6.2.0` | 传递引入 `jakarta.mail`/Angus Mail（也被用于 846 IMAP）与 BouncyCastle |
| **X12 协议栈** | `io.xlate:staedi:1.26.3` | 用于写入、控制段校验、IG 校验和可读渲染；但生产 850 入站仍混用手写 `Order850Translator.parseEnvelope()` |
| **数据访问** | MyBatis `3.0.4` + **29 个手写 `JdbcTemplate` `*Mapper.java`** + MySQL Driver `8.0.28` | **无 Flyway / Liquibase**；无 Redis、无 Kafka、无 SFTP/FTP 库、无 S3/OSS SDK |
| **AI 集成** | `spring-ai-bom:1.0.0`（仅声明于根 POM） | **零 Java 类导入 `org.springframework.ai.*`**；实际全通过 JDK `java.net.http.HttpClient` 在 `AiModelService.java` 直连 OpenAI 兼容接口 |
| **僵尸依赖管理** | `fastjson:2.0.28`、`guava:32.1.3`、`dom4j:1.6.1`、`xstream:1.4.10`、`retrofit:2.9.0`、`okhttp:4.9.3` 等 9 项 | 仅声明在根 `<dependencyManagement>`，各子模块均未使用 |
| **前端** | React `19.2.8` + TypeScript `~6.0.2` + Vite `8` + Tailwind `v4` + TurboRepo（`frontend/ai-edi-frontend/`） | Maven 打包时复制进 Spring Boot `static/`，与后端同端口 `8091` 部署 |

---

## 2. 真实模块拓扑与代码分布（“倒金字塔”膨胀真相）`[VERIFIED]`

理想 DDD 规范要求 `trigger → case → domain → types` 且 `app` 仅作组装启动层；**但实际代码呈现严重的“双栈并行 + `ai-edi-app` 超级巨无霸”形态**：

| Maven 模块 | 主代码文件数 | 主代码行数 (LOC) | 占比 | 测试文件数 | 真实角色现状 |
|---|---:|---:|---:|---:|---|
| `ai-edi-app` | 194 | **27,157** | **51.3%** | 148 | **实际主业务运行层**：几乎全部生产 Controller、Service、AS2/850/855/856/846/810/AI/Ops/Auth 运行时均直接写在此模块 |
| `ai-edi-infrastructure` | 103 | 12,579 | 23.7% | 14 | 9 个 MyBatis XML DAO + **29 个 JDBC `*Mapper.java`** + `StreamingAs2Channel`/`SynchronousAs2Channel` + `StaediTranslationService` + 本地文件存储 |
| `ai-edi-domain` | 146 | 10,277 | 19.4% | 18 | 领域策略与模型（`OrderMappingEngine`、`Invoice810Validator`、`DocumentReconcilePolicy`、`RbacPolicy`、未投产的 `genericworkflow`） |
| `ai-edi-trigger` | 20 | 1,227 | 2.3% | 5 | 仅 `PartnerConfigurationController` 活跃；`As2ReceiveController` 与 `TaskPoller` 默认关闭；`ShadowInboxJob` 却在 prod 默认开启 |
| `ai-edi-case` | 11 | 945 | 1.8% | 4 | 基本闲置的旧入站用例骨架（`InboundMessageService` → `LoggingDistributionPlatformPort` 仅打日志） |
| `ai-edi-types` | 12 | 490 | 0.9% | 0 | **违背依赖红线**：`ai-edi-types/pom.xml:13-16` 引入 `spring-boot-starter-web`，将 Tomcat/Spring MVC 传递污染至 `ai-edi-domain` 类路径 |
| `ai-edi-api` | 13 | 295 | 0.6% | 0 | 仅服务少量伙伴 DTO 与响应包装 |
| **合计 (Java)** | **499** | **52,970** | **100%** | **189** | 前端另含 **41,090 LOC** TS/TSX（67 个测试文件） |

### 真实运行时数据流与架构拓扑

```mermaid
flowchart LR
    subgraph EXT["外部交易伙伴 / 邮箱 / 内部系统"]
        P_AS2["分销商 AS2"]
        P_IMAP["内部邮箱 IMAP (846)"]
        INT_WH["内部系统 Webhook\n(855/856/810/846)"]
        INT_OMS["分销平台 REST API\n(850下游)"]
    end

    subgraph APP["ai-edi-app 单体运行时 (51.3% 代码, 8091端口)"]
        AS2_CTRL["As2Controller\n/api/as2/receive & /mdn"]
        AS2_RT["As2Runtime (1,694行 God Class)"]
        O850["Order850Runtime (653行)"]
        X12_RT["X12Runtime (997)"]
        DOC_OUT["855 / 856 / 810 / 846 Services\n(各一套独立 Service+Mapper)"]
        IMAP_SVC["Inventory846ImapService (527行)"]
        AI_RT["EdiAgentService (1,622行)\n+ AiModelService (813行)"]
        SCHED["单线程 Spring @Scheduled\n(26个定时任务共用1线程!)"]
    end

    subgraph STORAGE["混合持久化（单机强耦合）"]
        MYSQL[("MySQL 8\n102张表 / 3套命名空间\n无Flyway / 无Redis / 无MQ")]
        DISK[("本地磁盘 data/as2/\nidentity.json / policies/*.json\ninbox / inbox-large / events\n无 S3/OSS")]
    end

    P_AS2 <-->|"HTTPS S/MIME"| AS2_CTRL --> AS2_RT
    AS2_RT -->|"850入站"| O850 -->|"HTTP REST"| INT_OMS
    AS2_RT -->|"997生成/关联"| X12_RT
    INT_WH --> DOC_OUT --> AS2_RT
    P_IMAP -->|"整块读入堆内存!"| IMAP_SVC --> DOC_OUT
    AS2_RT <--> MYSQL
    AS2_RT <--> DISK
    DOC_OUT <--> MYSQL
    DOC_OUT <--> DISK
    AI_RT <--> MYSQL
    AI_RT <--> DISK
```

---

## 3. 核心源码质量与结构性技术债 `[VERIFIED]`

### 3.1 巨型类（God Classes > 500 LOC）
1. **`As2Runtime.java`（1,694 行）**：集本方 PKCS12 管理、本地策略文件读写、HTTP 认证加解密、CIDR 校验、同步/异步 AS2 收发、去重、异步 MDN 回调验签与上游通知、事件索引扫描、X12 正则分类于一身。
2. **`EdiAgentService.java`（1,622 行）**：集对话编排、17 个内置工具分发、草稿生成与发布、SSE 流式输出、权限校验于一身。
3. **`StreamingAs2Channel.java`（924 行）**：与 `SynchronousAs2Channel.java`（397 行）存在 ~400 行重复的 KeyStore/加密/接收样板代码。
4. **`StaediTranslationService.java`（913 行）**、**`AiModelService.java`（813 行）**、**`Order850Runtime.java`（653 行）**、**`OrderMappingEngine.java`（643 行）**、**`Invoice810Service.java`（620 行）**、**`Invoice810Validator.java`（617 行）**、**`DocumentReconcileService.java`（531 行）**、**`Inventory846ImapService.java`（527 行）**、**`Inventory846Service.java`（524 行）**。

### 3.2 多套重复引擎并存（维护成本成倍放大）
- **2 套 AS2 通道**：`StreamingAs2Channel`（活跃） vs `SynchronousAs2Channel`（`As2Runtime.channel()` 实际已零调用方，属死代码，但仍在维护）。
- **2 套 X12 解析器**：`StaediTranslationService`（流式） vs `Order850Translator.parseEnvelope()`（手写 `String.split`，硬编码 `004010`，仍在生产 850/997 路径运行）。
- **4 套映射引擎**：`DefaultPurchaseOrderMapping`（旧）、`OrderMappingEngine` + `GenericXmlMappingEngine`（DOM/XPath 生产用）、`Inventory846Converter`（846 专用硬编码 StAX）、`genericworkflow.MappingEngine`（JSON Pointer AST，仅测试）。
- **2 套工作流系统**：`WorkflowAdapters`（仅固定线性链路校验与开关） vs `GenericWorkflow V1`（功能完整的 DAG + 可靠执行引擎，但写死了 `127.0.0.1:13316/gw_v1_test`、`TESTSELF`、`004010`、`127.0.0.1/as2`，无法投产）。
- **2 套 MCP 客户端栈**：`McpReadToolsService`（旧 `?api_key=`） vs `ExternalMcpService`（通用 Streamable HTTP）。
- **2 套持久化风格 + 3 套表命名空间**：102 张表横跨 `ai_edi.sql`（20 张，其中 11 张在 Java 中完全未使用）、`resources/db/*.sql`（74 张活跃表）、`generic-workflow/v1.sql`（8 张测试表）；9 个 MyBatis XML + 29 个 `JdbcTemplate` Mapper；`PersistenceLayerArchitectureTest` 仅扫描 `ai-edi-app/.../as2/`，遗漏了 `ops/`、`inventory846/`、`workflow/`、`genericworkflow/` 及 `ai-edi-case`。

### 3.3 实证运行质量基线 `[VERIFIED / REPRODUCED]`

于 `2026-12-01` 锁定 JDK 17 (`ms-17.0.20`) 真实执行两项验证：

| 验证命令 | 退出码 | 实测统计与关键发现 | 证据状态 |
|---|---:|---|---|
| `bash scripts/ci.sh` | **0** | • 口令扫描：`0 findings`（仅扫配置 YAML，未扫 Java 源码硬编码）<br>• 建表基线：`PASS`<br>• Java 单测合计：**1,196 运行 / 0 失败 / 0 错误 / 47 跳过**（`domain:62`, `case:20`, `trigger:46`, `infra:50(skip 10)`, `app:1018(skip 37)`）<br>• 前端 `typecheck + lint + test`：**67 文件 / 236 测试全过**<br>• `AiOffRegressionTest` + `PersistenceLayerArchitectureTest`：**2/2 通过**<br>• 日志暴露真实环境缺陷：多次出现 `OptionalValidatorFactoryBean - NoProviderFoundException`（缺少 Hibernate Validator 导致 Bean Validation 未激活） | `[VERIFIED]` |
| `MAVEN_OFFLINE=true ./scripts/test-java.sh protocol` | **1** | • AS2 协议真实联调测试（`SynchronousAs2ChannelTest` 7/7 跑通 1 跳过、`As2MimeProtocolTest` 4/4、`As2ReceiveConcurrencyTest` 6/6、`As2AsyncMdnAndStreamingTest` 4/4、`As2ApiTest` 14/14 1 跳过）**全部通过**<br>• **复现 1 例时间敏感脆弱单测失败**：`AgentRuntimeServiceTest.slowToolCannotExceedTotalDeadline:111 expected: <TIMEOUT> but was: <LIMIT_REACHED>` | `[REPRODUCED]` |

### 3.4 与历史优化计划（`docs/architecture/optimization-plan/*`）核对摘要 `[VERIFIED]`
- **已落地较好**：P0-2（810 发票）、P0-4（跨单据对账）、P1-4（本地认证与基础 `PartnerScopeFilter`）、P2-1（统一消息与指标聚合）、P2-3（AI 业务闭环框架）。
- **存在严重隐蔽缺陷或未闭环**：
  - **P0-1（AS2 异步 MDN 与流式）**：存在 `outboundHttpAuth` 脱敏崩溃、`>64MiB` 静默跳过 997、`8–64MiB` 997 必败、ECDSA 写入硬编码 RSA 等缺陷；
  - **P0-3（846 IMAP）**：`JakartaImapMailClient` 整块 `readNBytes(256MiB)` 进堆内存，未兑现流式红线；
  - **P1-1（多实例 HA）**：仍强依赖本地 `As2FileStore`，无对象存储 `BlobStoragePort`，且 `Inventory846Mapper.recover()` 在节点重启时会误杀集群其他节点的在途任务；
  - **P1-2（Generic Workflow V1 投产）**：完全未产品化，仍硬锁本地测试库；
  - **P1-3（通信安全与证书轮换）**：mTLS 未实现，本方证书轮换被代码显式禁止。

# 13 — 目标系统架构与渐进演进设计（Target Architecture）

> **2026-12-17 复审** · 本文保留原审计基线与初版设想。当前建议见 [26 项复审与优先级](19-REFACTOR-REVIEW.md)、[交互与后端契约](20-OPERATIONS-DESIGN.md)和[交互原型](21-OPERATIONS-PROTOTYPE.html)。切换与回退按 [16 修订稿](16-MIGRATION-REPLACEMENT-PLAN.md) 评估。

> **架构哲学**：**坚决反对为了追求“技术先进”而盲目拆微服务或堆砌重型中间件**。基于当前团队规模、日均 11k–50k 份报文体量、强事务一致性要求与快速替换知行之桥的现实目标，确立 **“DDD 六边形模块化单体（Modular Monolith）+ 逻辑分离 Control Plane / Data Plane + 无状态水平扩展 + 对象存储解耦”** 作为 Phase 1–3 的目标架构。

---

## 1. 架构模式客观对比与最终选型

| 架构模式 | 一致性与事务 | 运维与开发成本 | 扩展能力 | 适合当前 `ai_edi` 吗？ | 决策结论 |
|---|---|---|---|---|---|
| **现状大泥球（51% 堆进 `ai-edi-app`）** | 尚可但易跨层破坏 | 高（改一处牵全局，巨型类 >1600 行） | 单机受限 | 不可持续 | **淘汰** |
| **DDD + 六边形模块化单体（Modular Monolith）** | **极强**（单 MySQL 本地事务保证 Outbox/状态/幂等原子性） | **最低**（单 JAR + 多实例无状态部署，低心智负担） | **良好**（无状态多实例 + 独立线程池舱壁，轻松支撑 200k 报文/日） | **最匹配 Phase 1–3** | **✅ 采用（核心基座）** |
| **微服务架构（每个限界上下文独立服务）** | 差（引入分布式事务、跨服务链路追踪与版本兼容地狱） | **极高**（K8s/网关/配置中心/服务治理开销吞噬核心研发精力） | 高（但当前无此瓶颈） | **严重过度设计** | **❌ 明确否决（Phase 1–3）** |
| **Control Plane / Data Plane 逻辑分离（可按需物理部署）** | 强（共享控制库读只读缓存 + 不可变版本快照） | 中低（同一代码库，支持按 Spring Profile 启动为 `control`、`data` 或 `all` 角色！） | **极佳**（管理端与数据面可独立伸缩、故障隔离） | **完美契合企业级演进** | **✅ 采用（逻辑先行，按需物理分角色部署）** |
| **重型事件流/工作流（Kafka + Temporal）** | 强（但运维栈翻倍） | 高 | 极高 | Phase 1–2 过重；仅在日报文 >20 万或需复杂多方长编排时引入 | **DEFER 至 Phase 3+ 条件触发** |

---

## 2. Control Plane vs. Data Plane 分层目标架构

通过 **单一代码库 + 双角色启动模式（`edi.runtime.role=ALL | CONTROL | DATA`）**，Phase 1–2 即可零微服务成本获得控制面与数据面的故障隔离与独立扩缩容能力：

```mermaid
flowchart TB
    subgraph EDGE["边缘接入与路由层 (Nginx / ALB, 透传可信代理 CIDR)"]
        E_AS2["AS2 入口\n/api/as2/receive & /mdn"]
        E_WH["Webhook / API 入口\n/api/webhooks/**"]
        E_UI["管理控制台与 AI 入口\n/ & /api/admin/**"]
    end

    subgraph CP["Control Plane 控制面 (可独立部署, 故障不影响收发)"]
        CP_PARTNER["Partner & Agreement\n档案 / 身份 / 连接 / 双证书轮换"]
        CP_SCHEMA["Schema & IG Registry\n不可变版本管理 & Diff"]
        CP_MAP["Mapping & Pipeline Studio\nDSL 编辑 / 回归门禁 / 版本发布"]
        CP_SEC["Security & Governance\nRBAC / Fail-Closed / Audit / DLP"]
        CP_AI["Controlled AI & MCP Hub\n统一出口 / Copilot / 诊断 / 草稿"]
    end

    subgraph DP["Data Plane 数据面 (无状态水平多实例, 锁定不可变版本)"]
        DP_GW["Unified Protocol Gateway\nAS2(phase2) / IMAP(流式) / HTTP(SSRF守卫) / SFTP"]
        DP_EDI["Streaming EDI Engine\nStAEDI 多版本解析/校验/生成"]
        DP_TX["Transaction & Pipeline Runner\n六层状态机 / Outbox / Lease+Fencing"]
        DP_ACK["Isolated ACK Engine\n独立线程池 & 独立槽位 (MDN/997/999/TA1)"]
        DP_REC["Reconcile & Quality Gate\n850风控 / 846门禁 / 跨单据全量对账"]
    end

    subgraph INFRA["共享无单点基础设施层"]
        MYSQL[("MySQL 8 主从\nFlyway 版本管理\n全量配置 + 状态 + 租约 + Outbox")]
        OBJ[("对象存储 BlobStoragePort\nS3 / OSS / MinIO\n不可变原始报文 + 大文件暂存 + TTL清理")]
        OTEL["OpenTelemetry + OpenObserve\nTraceID 贯通 + SLA 指标告警"]
    end

    E_UI --> CP
    E_AS2 & E_WH --> DP
    CP -->|"发布不可变 Version(v1,v2...)\n写库 + 版本号广播/30s热缓存"| MYSQL
    DP -->|"只读拉取锁定版本配置"| MYSQL
    DP <-->|"流式读写大文件与原始报文"| OBJ
    CP & DP --> OTEL
```

### 控制面与数据面的三大安全契约
1. **不可变版本发布（Immutable Config Versioning）**：控制面修改伙伴策略、Schema/IG、Mapping、Pipeline 时，**永不覆写历史版本**，仅生成 `version = N+1` 并在通过回归校验后切换 `active_version`。
2. **在途交易版本锁定**：数据面收到报文创建 `BusinessTransaction` 瞬间锁定 `(agreement_ver, schema_ver, mapping_ver, pipeline_ver)`；正在跑的交易与历史重放均使用锁定版本，绝不受线上改配置干扰。
3. **故障隔离与读缓存兜底**：数据面通过本地短 TTL 缓存（30s + 版本号增量刷新）读取控制面配置；即使控制面 UI、AI 服务或 OpenObserve 全部宕机，数据面核心 AS2/X12/997/OMS 推送 100% 持续运行。

---

## 3. Maven 模块边界重整方案（治本 `ai-edi-app` 膨胀）

不推倒重来现有 7 个 Maven 模块，按 **“消除依赖污染 → 迁回业务归属 → 清理死栈”** 分步重构：

| 模块 | 目标严格职责 | 必须执行的边界修正 |
|---|---|---|
| `ai-edi-types` | 纯 Java 值对象、错误码、枚举、基础异常 | **立即移除 `spring-boot-starter-web` 依赖**，保证纯 JDK 零 Web 污染 |
| `ai-edi-api` | 对外 OpenAPI DTO、统一响应契约、MCP 工具契约 | 收口所有管理与 Webhook 请求/响应 DTO，引入 `spring-boot-starter-validation` 激活 `@Valid` |
| `ai-edi-domain` | 8 大限界上下文聚合、状态机、不变量、Repository/Port 接口（含 `BlobStoragePort`、`TransportAdapter`、`LlmGatewayPort`） | 保持零基础设施依赖；整合单一 `MappingDslEngine` 与 `PartnerGuideValidator` |
| `ai-edi-case` | 用例编排服务（入站流水线、出站流水线、安全重放、跨单据对账、伙伴接入、AI 编排） | **将 `ai-edi-app` 中 27,000 行核心业务编排分期回迁至此**；清理已闲置的旧 `LoggingDistributionPlatformPort` 骨架 |
| `ai-edi-trigger` | 协议与入口层（AS2/Webhook/Admin Controllers、独立线程池 Schedulers、IMAP Poller、MCP Endpoints） | 统一挂接 `PartnerScope` / `Rbac` / `TrustedProxy` 拦截器，消除分散在 `ai-edi-app` 的 Controller 绕过 |
| `ai-edi-infrastructure` | MyBatis/Flyway 持久化、`StreamingAs2Channel`、`StaediEngine`、`S3/MinIO BlobStoragePort`、`OutboundUrlSecurityGuard`、`AiGatewayAdapter` | **收口持久层风格（统一 MyBatis 或明确标注的单一 Repository 规范）**；淘汰 `SynchronousAs2Channel` 与本地 `As2FileStore` 配置 JSON；将 `PersistenceLayerArchitectureTest` 升级为 **ArchUnit 全模块强门禁** |
| `ai-edi-app` | 纯 Spring Boot 启动入口、装配配置、Profile 与前端静态资源打包（目标压回 < 2,000 LOC） | 成为干净的装配壳，支持 `--edi.runtime.role=ALL|CONTROL|DATA` |

---

## 4. 部署拓扑与全球化/跨境演进边界

- **Phase 1–2 推荐生产部署拓扑（低成本真高可用）**：
  - **2 台无状态应用节点**（Docker/K8s，4C8G，JDK 17，`-XX:MaxRAMPercentage=75 -XX:+UseG1GC`），前置 Nginx/ALB（配置可信代理 CIDR 与 `/readyz` 健康探针，停机优雅排空 `stop_grace_period: 75s`）；
  - **1 套高可用 MySQL 8**（主从自动切换 + 每日快照 + Binlog 归档，HikariCP `max=32–40`）；
  - **1 套对象存储**（阿里云 OSS / AWS S3 / 内网 MinIO 集群）承载全部 `BlobStoragePort` 原始报文、846 附件与归档（配置对象生命周期策略自动转冷/清理）；
  - **1 套可观测栈**（现有 OpenObserve + OTel Collector + 钉钉告警）。
- **Phase 4 全球化与跨境架构（严格按业务触发，现阶段不早建）`[PROPOSED]`**：
  - 当前北美 3 家分销商经 HTTPS AS2 直连公网延迟在百毫秒级，完全在 AS2 同步/异步 MDN 容忍窗口内，**现阶段严禁过早建设昂贵的多 Region 跨洲双活数据库**；
  - 当未来拓展欧洲（Peppol/AS4 + GDPR 数据驻留）或美东/美西大流量伙伴时，仅需采用 **“中心 Control Plane + 区域无状态边缘 Data Plane（Edge Protocol Gateway）”** 架构，按伙伴 `region_code` 就近终止 TLS/AS2/SFTP 并在区域桶落盘，异步汇总脱敏元数据至全局控制面。

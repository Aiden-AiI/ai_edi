# 17 — 分阶段产品路线图与实施计划（Product Roadmap）

> **2026-12-17 复审** · 本文保留原审计基线与初版设想。当前建议见 [26 项复审与优先级](19-REFACTOR-REVIEW.md)、[交互与后端契约](20-OPERATIONS-DESIGN.md)和[交互原型](21-OPERATIONS-PROTOTYPE.html)。切换与回退按 [16 修订稿](16-MIGRATION-REPLACEMENT-PLAN.md) 评估。

> **规划原则**：严格遵循“先清零 P0 替换旧系统、再做平台化收敛、再做 AI 深化、最后按真实商业信号决策多租户全球化”的务实节奏。**严禁为了长期愿景阻塞近期生产替换。**

---

## 1. 全景演进路线图（Phase 0 → Phase 4）

```mermaid
flowchart LR
    P0["Phase 0 (已完成)\n战略重构与深度审计\n19份文档+4份JSON\nGo/No-Go基线明确"]
    P1A["Phase 1A (第1-5周)\nP0全量清零与安全可靠止血\nOPT-001 ~ OPT-013\n安全/流式/隔离/优雅停机"]
    P1B["Phase 1B (第6-12周)\n真HA与知行之桥平滑替换\nOPT-014 ~ OPT-019\nBlobStorage / OTel压测 / Shadow切流"]
    P2["Phase 2 (第4-8个月)\n企业级标准平台收敛\nOPT-020 ~ OPT-023\nDDD收口 / SFTP / Schema+Mapping统一 / 沙箱"]
    P3["Phase 3 (第9-14个月)\nAI-Native 能力深化\nOPT-024 ~ OPT-025\n结构化知识库 / 智能Onboarding / 四级MCP / Eval"]
    P4["Phase 4 (14个月+, 条件触发)\n多租户商用与全球化\nOPT-026\n真多租户 / 多Region Edge / AS4-Peppol / 计量计费"]

    P0 --> P1A -->|"门禁G1: 13项P0清零+负向安全通过"| P1B
    P1B -->|"门禁G2: 3家分销商100%切流稳定30天"| P2
    P2 -->|"门禁G3: 新伙伴<=3天无代码上线"| P3
    P3 -.->|"门禁G4: 外部商业需求验证+多租户审计通过"| P4
```

---

## 2. 分阶段里程碑、交付范围、资源估算与退出门禁

### Phase 1A：P0 止血与生产准入基线（预计 4–5 周；建议投入 2–3 名后端 + 1 名前端/QA）
- **核心目标**：清零全部 13 项生产阻断级缺陷（`OPT-001` ~ `OPT-013`），消除丢单、OOM、IDOR、SSRF、AI 数据泄露与停机误杀风险。
- **关键交付物**：
  - **W1–W2（协议与可靠性止血）**：修复 `As2Runtime` 脱敏认证 Bug、合入异步 MDN Outbox 事务、合入 850 `finishJobs+finishAttempt` 事务、修复 846 IMAP 全流式 + 租约续期 + 去硬编码密钥、修复大文件 997 流式解析与标准错误码、关闭 prod `edi.shadow.enabled`。
  - **W2–W3（安全、AI 治理与并发隔离）**：修补全部 7 处 IDOR + 未绑定 OA Fail-Closed + 后台 Agent 安全上下文；上线全局 `OutboundUrlSecurityGuard` + AS2 `trusted-proxies`；`AiGatewayService` 唯一强制出口落实真实脱敏/`LOCAL_ONLY`/Token 计量；配置 8 线程调度器 + 997 独立槽位 + HikariCP 32–40 + 伙伴缓存。
  - **W4–W5（证书轮换、重放与 DevOps）**：上线本方双证书轮换 + 版本化 `CredentialCipher`；修复 `SafeReplayService` 生产重放；修复 `start.sh` 优雅停机 + `docker-compose-app.yml` + 引入 Flyway & 全表 `SchemaGuard`；完成历史凭证轮换 Runbook S1–S11 签核。
- **硬退出门禁（Gate G1）**：
  - `bash scripts/ci.sh` 与 `./scripts/test-java.sh protocol`（含夜间 29 项 MySQL 真实库测试）100% 全绿零跳过；
  - 7 项 IDOR、SSRF、DLP 自动化负向测试套件 100% 通过；
  - 200MB 模拟 IMAP + AS2 846 堆增量 < 256MB。

### Phase 1B：真高可用、压测验收与知行之桥平滑替换（预计 6–7 周；建议投入 2 后端 + 1 前端 + 1 SRE/QA）
- **核心目标**：落地 `OPT-014` ~ `OPT-019`，具备真正无状态双实例 HA 与可量化 SLO，按 `16-MIGRATION-REPLACEMENT-PLAN.md` 完成 3 家分销商无感切流。
- **关键交付物**：
  - 上线 `BlobStoragePort`（S3/OSS/MinIO）并将 `As2FileStore` 配置/证书/下载票据迁离本地盘；
  - 补齐 ACK/MDN `owner` Fencing、迟到 MDN 审计、对账全量分页、855 `AD/RD/RJ`、005010 兼容与控制号回绕；
  - 完成前端高危操作二次确认弹窗、首页订单深链修复、`OrderTracePanel` 嵌 `ReadableX12View` 与 MCP 面板收敛；
  - 接入 OpenTelemetry TraceID；完成 50k/日稳态压测、500MB 846 压测与 12 项混沌故障注入验收；
  - 执行 **M1 Shadow 对账（7–14 天） → M2 846 试点 → M3 首家全单据切流 → M4 全量 3 家切流**。
- **硬退出门禁（Gate G2）**：
  - 3 家分销商 100% 流量由 `ai_edi` 稳定承载连续 **30 天**，达成零丢单、零重复建单、零误标成功、997/MDN SLA >= 99.9%，知行之桥许可具备安全退场条件。

### Phase 2：企业级标准化 EDI 平台收敛（第 4–8 个月；建议投入 3 后端 + 1 前端）
- **核心目标**：偿还结构性架构债，完成 `OPT-020` ~ `OPT-023`，把 `ai_edi` 从“为 3 家分销商定制的成功替换系统”升级为“标准化、可配置、多协议的企业级 B2B/EDI 平台”。
- **关键交付物**：
  - **架构瘦身**：移除 `ai-edi-types` Web 依赖，将 `ai-edi-app` 核心业务回迁 `ai-edi-case`/`ai-edi-trigger`，升级 ArchUnit 全模块门禁，清理旧 `ai-edi-case` 闲置栈、11 张僵尸表、`SynchronousAs2Channel` 与前端孤儿代码；支持 `--edi.runtime.role=ALL|CONTROL|DATA` 逻辑/物理分离部署；
  - **伙伴与协议扩展**：升级四层伙伴领域模型（`Partner/Identity/Connection/Agreement`），上线统一 `TransportAdapter` 并新增 **SFTP / FTPS**；
  - **Schema + Mapping + Pipeline 三合一收敛**：升级 `PartnerGuideSpec` 为支持 Loop/顺序/基数/不可变版本的 Schema Registry；将 4 套 Mapping 引擎收敛为单一版本化声明式 DSL（带 Golden Sample 回归发布门禁）；产品化 `GenericWorkflow V1` 内核取代 `WorkflowAdapters` 固定链；消除 856/846 业务结构硬编码；
  - **开发者体验与标准扩展**：发布 OpenAPI 3.1 文档、内置 Partner Simulator 沙箱与 CLI；按业务优先级扩展 **999 / TA1 / 860 / 865 / 832** 与 **UN/EDIFACT**。
- **硬退出门禁（Gate G3）**：
  - 新增一家标准分销商或新单据变体实现 **零 Java 代码改动**，端到端接入周期压缩至 **<= 3–5 个工作日**；`ai-edi-app` 回落至 < 2,000 LOC 装配壳。

### Phase 3：AI-Native 能力深化与生态协同（第 9–14 个月；建议投入 2 后端/AI 工程 + 1 前端）
- **核心目标**：在稳固平台底座上兑现 `OPT-024` ~ `OPT-025`，形成难以被传统 EDI 厂商复制的智能运维与接入壁垒。
- **关键交付物**：
  - 升级 `AgentMemoryService` 为带版本/权限/生效期/引用溯源与审核 UI 的**结构化 EDI 知识库**；
  - 深化 **AI Mapping Assistant**（IG Diff + 脱敏样本 → DSL 草稿 → 自动跑通回归测试套件）与 **AI Partner Onboarding**（文档提取非机密参数 → 自动生成接入 Checklist 与测试场景）；
  - 统一 `ai_mcp` **四级权限网关（`READ/SIMULATE/WRITE/HIGH_RISK`）**与全量审计；
  - 建立 **AI 离线评测集（Agent Eval Suite）**，持续量化诊断准确率、幻觉率、Token 成本与人工采纳率。
- **硬退出门禁（Gate G4）**：
  - AI 异常诊断人工采纳率 >= 70%；伙伴 IG 升级映射准备周期缩短 >= 60%；DLP 防泄露与越权拦截保持 100%；`AI_OFF` 降级持续 100% 通过。

### Phase 4：对外商业化与全球化扩展（14 个月+，严格条件触发）
- **触发条件**（须同时满足）：① 内部运行稳定满 6 个月且已有明确外部付费客户或集团多地区合规强需求；② 完成独立商业化立项与安全评审。
- **候选建设内容（`OPT-026`）**：真·多租户强隔离（Repository 级 `tenant_id` 强制 + 独立 KMS CMK + 租户级限流/AI 隔离）、多 Region 边缘协议网关（欧洲 AS4/Peppol 与 GDPR 数据驻留）、第三方伙伴自助门户、用量计量与企业级 SLA 支撑。

---

## 3. 依赖关系与关键路径风险提示

1. **最大关键路径**：`OPT-001~013 (P0 清零)` → `OPT-014 (BlobStoragePort)` + `OPT-019 (真实压测)` → `M1 Shadow 对账` → `知行之桥切流`。任何在 Phase 1 期间提前开工 SFTP/EDIFACT/微服务拆分/多租户的行为都会直接拖延切流并引入回归风险，必须严禁。
2. **组织协同依赖**：`OPT-012`（历史凭证轮换 S1–S11 签核）与 `M1–M4`（代理层切流、分销商测试区交换公钥）强依赖运维/DBA 与业务对接人协同，建议在 Phase 1A 第 1 周即同步排期，避免技术就绪但外部联调阻塞。

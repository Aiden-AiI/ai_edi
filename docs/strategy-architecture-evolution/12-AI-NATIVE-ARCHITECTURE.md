# 12 — AI-Native 产品能力与确定性边界架构（AI-Native Architecture）

> **核心信条**：AI 在 EDI 领域不是“替代确定性引擎的黑盒魔法”，而是**建立在工业级确定性数据面之上的“专业人员认知杠杆”**。即使所有 LLM 服务彻底断网或停机（`AI_OFF`），核心 AS2 / X12 / Mapping / ACK / 850–810 交易主链路必须 **100% 确定性正常运行**（已由 `AiOffRegressionTest` 守卫 `[VERIFIED]`）。

---

## 1. 不可逾越的职责边界（Deterministic Core vs. Controlled AI）

| 能力类别 | 100% 确定性程序负责（禁止交由 LLM） | 受控 AI 负责（辅助认知与提效） | 衔接门禁（Guardrail） |
|---|---|---|---|
| **协议与加密** | AS2 签名/加密/解密/压缩/MIC/MDN、SFTP/HTTP/IMAP 传输、CIDR 与证书校验 | 解释 AS2/TLS/MDN 报错原因、生成连通性排查清单 | 私钥/密码永不进入 Prompt；仅传脱敏错误码与头部摘要 |
| **报文解析与校验** | StAEDI 流式解析/生成、控制号递增、标准 Schema 与伙伴 IG 校验 | 将晦涩 X12 段与 AK3/AK4 报错翻译成中文业务诊断、对比新旧 IG 差异 | 所有结构结论附带 `(segmentPos, elementPos, guideRuleId)` 确定性证据 |
| **映射与转换** | 正式生产 Mapping DSL 执行、数值 `BigDecimal` 计算、码表转换 | 根据实施指南与脱敏样本生成 **Mapping 草稿**、推荐 SKU 候选与回归测试用例 | 草稿必须通过 Schema 校验 + Golden Sample 测试 + 人工发布才生效 |
| **交易状态与恢复** | 状态机迁移、DB 唯一幂等约束、租约与 Fencing Token、安全重放执行 | 自然语言检索订单/ACK/积压、日志聚合归因、生成修复建议与 Runbook 卡片 | **严禁 AI 直接修改交易状态或自动重发外部报文**；写入动作止步于 `PLAN(DRAFT)` 须人工确认 |
| **风控与对账** | 850 规则门禁、846 阈值统计拦截、850↔855↔856↔810 精确数量金额对账 | 为被规则标记的疑似异常生成可读业务解释与日报总结 | 规则一票否决明确错误；人工审核放行（必填理由、无默认预填） |

---

## 2. 现有 AI 体系深度诊断与 6 项 P0 治理漏洞 `[VERIFIED]`

`ai_edi` 在 AI 工程化上已有非常超前且扎实的积累：`AgentRuntimeService`（P3–P22：DB 租约、事件日志、意图契约、安全重规划、只读断点续跑、冷归档校验）、`PromptCatalog`（31 份启动强校验模板）、`AiCapabilityRegistry`（强制降级声明）、`AiOffRegressionTest` 以及 17 个内置工具（写入全止步于 `DRAFT` 计划）。

**但源码审计核实出 6 个必须立即在 Phase 1 堵死的 P0 治理漏洞**：

| # | 漏洞等级 | 源码实证位置 | 真实问题 | 修复方案 |
|---|---|---|---|---|
| **1** | **P0（数据泄露）** | `DataGovernanceService.java:148`、`DataGovernanceRedactor.java:146-148` | `sanitizeText()` 在 `src/main` **零调用**；`redact()` 检测到原始 EDI 时**仅向日志列表追加 `"STRIP_RAW_EDI_HINT"`，从未真正剥离或阻断原始 EDI 内容！** | 在 `DataGovernanceRedactor` 中真正实现正则/段级原始 EDI 剥离与 `allowRawPayloadToAi=false` 硬拦截（直接抛 `DataGovernanceViolationException`） |
| **2** | **P0（绕过治理）** | `MappingAiController.java:141-158`、`Order850RiskService:292`、`ExceptionHubService:209`、`PartnerGuideService:339` | `fromSample()` 直接把高达 **256 KiB 原始 XML/X12 和 64 KiB JSON** 发送给外部模型，完全绕过 `DataGovernanceRedactor` 与 `isModelEndpointAllowed()`；三个 P2 服务硬编码使用 `DataGovernancePolicy.defaults()` 而忽略管理员配置的策略 | 所有 LLM 调用统一经 **`AiGatewayService` 唯一强制出口**（废除旁路直调 `AiModelService`），统一读取动态 `DataGovernanceService.currentPolicy()`，并在出口强制执行 `LOCAL_ONLY` 端点检查 + 脱敏/拦截 |
| **3** | **P0（预算失效）** | `EdiAgentService.java:786` | Agent 对话每次调用 `aiGateway.recordSuccess(..., 0L, 0L)` 传硬编码 `0` Token，导致最耗 Token 的 Agent Chat 完全绕过 `dailyTokenBudget`（默认 200 万） | 解析真实 `usage.prompt_tokens` / `completion_tokens`（缺失时按字节估算下限）真实记账并纳入日预算熔断 |
| **4** | **P0（跨伙伴越权）** | `EdiAgentService.java:438-471, 892-1201`、`EdiReadToolController.java:52-62` | ① 6 个旧内置工具未校验 `PartnerScopeFilter`；② 后台 `@Scheduled` 派发时 `AdminPrincipalContext == null` 触发 `PartnerScopeFilter` 默认全放行；③ `Conversation`/`Plan`/`Memory` 无用户与伙伴归属隔离；④ MCP 桥接 `/tools/order` & `/tools/order-logs` 存在 IDOR | 为 `Conversation`/`Task` 持久化创建者 `principal_account` 与 `partner_scopes` 快照，后台恢复时显式重建受限安全上下文；`PartnerScopeFilter` 遇到 `null` 时对用户域工具 **Fail-Closed 拒绝**；补齐全部工具与 MCP 端点的 Scope 校验 |
| **5** | **P1（依赖/Prompt 漂移）** | Root `pom.xml:39,59-65`、`Order850RiskService:296-312`、`PartnerGuideService:346` | 声明了 `spring-ai-bom:1.0.0` 却零导入；3 个 P2 闭环服务绕过 `PromptCatalog` 在 Java 里硬编码中文 Prompt | 删除无用的 `spring-ai-bom`（避免误导团队）保持轻量可控 `HttpClient`；全部 P2 Prompt 迁入 `PromptCatalog` 统一校验版本化 |
| **6** | **P1（测试脆弱）** | `AgentRuntimeServiceTest.slowToolCannotExceedTotalDeadline:111` | 本地运行协议回归时复现 `expected: <TIMEOUT> but was: <LIMIT_REACHED>` `[REPRODUCED]` | 引入可注入 `Clock` 消除真实线程睡眠竞态 |

---

## 3. 六大目标 AI-Native 产品能力蓝图

```mermaid
flowchart TB
    subgraph CALLERS["调用入口"]
        UI_CHAT["AI EDI Copilot\n(运营/运维自然语言台)"]
        UI_MAP["AI Mapping & Onboarding\n(实施工程师工坊)"]
        OPS_AUTO["AI Troubleshooting\n(异常中心上下文诊断)"]
        MCP_EXT["外部 Agent / IDE\n(经由 ai_mcp 网关)"]
    end

    subgraph GOV["统一 AI 治理与权限网关 (单一出口, 不可绕过)"]
        AUTH["用户身份 & Partner-Scope 强校验"]
        DLP["DataGovernance 强制拦截与脱敏\n(禁原始EDI / 脱敏PII / LOCAL_ONLY)"]
        BUDGET["Token 真实计量 / 熔断 / 缓存 / 审计"]
        MCP_TIER["MCP 四级能力权限分级\nREAD / SIMULATE / WRITE / HIGH_RISK"]
    end

    subgraph ENGINE["确定性证据与执行层 (ai_edi 本体)"]
        EVID["只读证据服务\n(DB状态 / ReadableX12 / IG / 对账 / 日志)"]
        DRAFT["草稿与模拟服务\n(Mapping Draft / 指南Diff / 沙箱回归)"]
        KB["结构化 EDI 知识库\n(版本 / 权限 / 生效期 / 证据引用)"]
        HITL["人工审核与确认发布\n(PLAN DRAFT -> HUMAN APPLY)"]
    end

    UI_CHAT & UI_MAP & OPS_AUTO --> AUTH
    MCP_EXT --> MCP_TIER --> AUTH
    AUTH --> DLP --> BUDGET
    BUDGET --> EVID & DRAFT & KB
    DRAFT --> HITL
```

### 3.1 AI EDI Copilot（自然语言只读运维与运营助手）
- **典型提问**：“为什么 PO-20261201-0098 没同步到 OMS？”、“CARPARTS 本周有哪些 997 拒收或未回 855？”、“哪些证书 30 天内到期？”、“修改 `CARPARTS` 的 850 映射会影响哪些流水线？”
- **硬性防幻觉契约**：回答结构强制分段为 **`[已验证事实]`**（每条必须绑定真实 `eventId` / `jobId` / `reconcileId` 可点击链接）、**`[高置信度推断]`**、**`[待验证假设]`** 与 **`[建议操作（需人工确认）]`**；证据缺失时必须显式声明“无法确认”，严禁猜测状态。

### 3.2 AI Troubleshooting Agent（上下文根因诊断）
- 结合 `ErrorCodePlaybookCatalog` + 精确 StAEDI/AK3/AK4 错误位置 + `PartnerGuideVersion` + 脱敏日志摘要 + 历史同类已解决案例，输出可读中文根因、字段定位与推荐 Runbook。
- **阶段目标**：Phase 1 完成治理补洞与 Prompt 纳管；Phase 3 引入基于历史已审核案例的结构化相似度检索（仅检索审核通过的脱敏故障摘要，禁止全量日志无差别入库）。

### 3.3 AI Mapping Assistant & Partner Onboarding
- **Mapping Assistant**（借鉴 AWS B2B Data Interchange）：输入脱敏后的伙伴 IG 约束 + 脱敏样本，输出**标准结构化 Mapping DSL 草稿**与**边界测试样本**；自动触发确定性引擎执行验证与 Golden Sample 回归对比，展示差异报告，由 EDI 工程师确认发布不可变新版本。
- **Partner Onboarding**：解析伙伴对接文档/邮件（仅提取非机密协议参数：AS2 ID、URL、算法、单据清单、IG 约束），生成接入 Checklist 与 `PartnerOnboardingDraft`（禁用态），自动编排测试报文，绝不触碰私钥与密码。

### 3.4 结构化 EDI 知识库（取代无差别向量库）
- **反对反模式**：严禁把原始 X12 报文、全量系统日志和未经审核的临时对话倾倒进向量数据库（极易跨伙伴串数据与放大幻觉）。
- **目标模型**：在现有 `AgentMemoryService` 基础上升级为 `EdiKnowledgeEntry`：强制字段包含 `source_type`（标准规范/企业实施规范/伙伴指南/已验证故障 Runbook）、`org_id`、`partner_scope`（`GLOBAL` 或具体伙伴）、`version`、`review_status`（`DRAFT/APPROVED/DEPRECATED`）、`effective_from`、`effective_to`、`evidence_refs`；补齐前端审核与生命周期管理 UI。

### 3.5 `ai_mcp` 协同架构重构（清晰主权边界）
- **主权原则**：**`ai_edi` 是唯一业务数据与能力所有者；`ai_mcp` 仅是受控协议暴露网关；AI Agent 仅是受限调用者**。任何 MCP 调用绝不允许绕过 `ai_edi` 的 RBAC、Partner-Scope、业务校验、幂等控制与操作审计。
- **收敛与改造**：
  1. **废除双栈**：下线旧 `McpReadToolsService`（消除 `?api_key=` URL 泄露），统一收口到标准 Streamable HTTP MCP 适配层（Bearer/OAuth2 Token 透传终端用户主体与 `partner_scopes`，禁止以全局 `ADMIN` Token 覆盖调用者身份）；
  2. **建立四级工具权限矩阵**：
     - `READ`（查交易/订单/ACK/证书/对账/指标）：按用户 `partner_scopes` 过滤，自动放行并记审计；
     - `SIMULATE`（报文校验、Mapping 沙箱测试、IG Diff、影响分析）：无副作用，记审计；
     - `WRITE`（生成伙伴/映射/接入草稿 `DRAFT`）：仅写草稿表，不触达生产配置；
     - `HIGH_RISK`（生产配置启用、风险放行、安全重放）：**MCP 通道默认禁止直接执行**，仅允许创建待审批任务并返回控制台审批链接，必须经人工在控制面二次确认后执行；
  3. **全量审计**：每次 MCP 工具调用写入 `edi_audit_log`（调用方主体、工具名、能力等级、参数哈希、涉及伙伴、结果码、耗时）。

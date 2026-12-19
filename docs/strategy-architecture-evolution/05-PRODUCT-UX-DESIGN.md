# 05 — 产品信息架构、用户旅程与交互设计（Product UX Design）

> **2026-12-17 复审** · 本文保留原审计基线与初版设想。当前建议见 [26 项复审与优先级](19-REFACTOR-REVIEW.md)、[交互与后端契约](20-OPERATIONS-DESIGN.md)和[交互原型](21-OPERATIONS-PROTOTYPE.html)。切换与回退按 [16 修订稿](16-MIGRATION-REPLACEMENT-PLAN.md) 评估。

> **审计基准**：`frontend/ai-edi-frontend/apps/web/`（41,090 LOC TS/TSX，17 个侧边栏路由，67 个 Vitest 测试文件 / 236 项测试全过 `[VERIFIED]`）。  
> **目标**：从真实高频任务视角重构控制台信息架构、缩短关键路径步骤、消除重复配置入口与危险的无确认操作，将 `ai_edi` 打造为“运营看得懂业务、运维找得到证据、工程师配得顺手”的 B2B 集成控制面。

---

## 1. 现状 UX 审计诊断 `[VERIFIED]`

通过逐页审阅前端源码（`AppShell.tsx`、`MonitoringPage.tsx`、`MessagesPage.tsx`、`OrderSyncPage.tsx`、`PartnersPage.tsx`、`WorkflowPage.tsx`、`ExceptionsPage.tsx`、`AlertsPage.tsx`、`AiSettingsPage.tsx`、`GovernancePage.tsx`），核实以下六大核心体验问题：

| 痛点类别 | 源码实证位置 | 对用户的实际摩擦与风险 |
|---|---|---|
| **1. 伙伴接入路径碎片化（10–12 步跨 3 页）** | `PartnerOnboardingWizard.tsx`、`PartnerConfigurationTabs.tsx:39-45`、`WorkflowPage.tsx` | “一键接入向导”仅完成基础 AS2 连通；要跑通生产 850 仍需跳回 `#/partners` 配本方 AS2 与 IG，再跳 `#/flows` 配 MAP/HTTP/发布。更反直觉的是 `AS2`/`X12` 配置标签页仅在伙伴已有已安装工作流节点时才显示。 |
| **2. 故障排查链路断裂** | `MonitoringPage.tsx:86-93`、`OrderTracePanel.tsx:74-141`、`MessagesPage.tsx:138` | ① 首页点击订单号跳转 `#/order-sync?partner=<code>` **丢失 `&query=<orderId>`**，用户须再次手动搜索；② `OrderTracePanel` 用 `JsonViewer` 展示 Raw X12，**未嵌入 `ReadableX12View`**；③ `MessagesPage` 默认 `unified` 标签页点开抽屉时未自动加载 `acks`（仅 `tab === "as2"` 时拉取）。 |
| **3. 高风险操作缺少二次确认弹窗** | `AlertsPage.tsx:134,172,502,627`、`GovernancePage.tsx:104,178`、`OrderSyncPage.tsx:100,620-644`、`WorkflowEditor.tsx:434,514,528` | 删除钉钉告警渠道、删除路由规则、撤销用户 RBAC 角色均**单击即执行**无弹窗确认；`BLOCKED` 850 风险订单的放行按钮预填了 `"人工核对商品、价格与地址无误"` 备注，单击即可放行高风险单据；工作流丢弃/清空使用原生 `window.confirm()`。 |
| **4. 配置入口重复与陈旧展示** | `AiSettingsPage.tsx:30-58`、`PartnersPage.tsx`、`OrderSyncPage.tsx`、`AlertsPage.tsx` | ① `AiSettingsPage` 堆叠了两套 MCP 面板（`ExternalMcpPanel` + 旧 `McpConnectorPanel`），且静态硬编码仅列出 6 个旧内置工具（遗漏 11 个真实工具）；② 证书信息分散在伙伴页、本方 AS2 弹窗与仅管理员可见的告警页；③ 850 映射测试同时存在于 `#/flows` 和 `#/order-sync`；④ 残留孤儿代码 `OnboardingPage.tsx` 与 `demo.ts`。 |
| **5. 暴露底层技术术语与旧系统痕迹** | `MessagesPage.tsx:445,585,637`、`As2Panel.tsx:544`、`WorkflowPage.tsx:114`、`Order850RiskPolicy.java:54` | 界面直接暴露数据库表名 `edi_message`、`edi_sku_mapping`、`ST01`、按钮文案 `"上下文根因诊断（IG + AK3/AK4）"`、测试工作流 `"generic-invoice"`，甚至在 `As2Panel.tsx:544` 硬编码旧商业软件名 `"已在知行之桥配置本方 ID..."`。 |
| **6. 设计规范与实现漂移** | `design-system/ai-edi-admin/MASTER.md` vs `design-system.css` / `enterprise.css` | `MASTER.md` 仍写着 Glassmorphism + 橙色 `#EA580C`，而代码已在 `1098926` 重构为高密度扁平精密控制面，规范文档未同步更新。 |

---

## 2. 重构后的目标信息架构（IA & Navigation）

将现有分散的 17 个侧边栏页面收拢为 **6 大角色导向一级域（12 个核心路由）**，保持 `⌘K` 全局命令面板与全局环境/伙伴上下文切换器（支持一键识别 `PROD` / `TEST` 环境，防误操作）：

```mermaid
flowchart LR
    ROOT["ai_edi 精密控制面\n(顶部: 全局搜索 ⌘K / 环境徽标 / 伙伴过滤 / AI 状态胶囊)"]
    ROOT --> G1["1. 总览 Overview\n• 运营与 SLA 驾驶舱 (#/dashboard)"]
    ROOT --> G2["2. 交易与单据 Transactions\n• 统一交易中心 (#/transactions)\n• 订单履约全链路 (#/orders: 850/855/856/810)\n• 库存同步中心 (#/inventory: 846 Webhook+IMAP)"]
    ROOT --> G3["3. 运维与核对 Operations\n• 异常与安全重放中心 (#/exceptions)\n• 跨单据对账中心 (#/reconcile)\n• 告警与证书巡检 (#/alerts)"]
    ROOT --> G4["4. 接入与编排 Integration\n• 交易伙伴与协议 (#/partners)\n• 规范与映射工坊 (#/studio: Schema/IG + Mapping)\n• 流水线编排 (#/pipelines)"]
    ROOT --> G5["5. AI 副驾驶 Copilot\n• 对话与诊断工作台 (#/copilot)\n• AI 模型、MCP 与知识库 (#/ai-admin)"]
    ROOT --> G6["6. 系统与治理 Governance\n• 权限、审计与数据治理 (#/governance)\n• 运行时与归档设置 (#/settings)"]
```

### 核心页面重构清单与交互原则

| 页面 | 目标用户 | 核心能力与交互升级 | 必须消除的现有缺陷 |
|---|---|---|---|
| **运营与 SLA 驾驶舱** | 管理者 / 运维 / 运营 | 顶部 4 枚核心 KPI（今日交易量、997/MDN 准时率、待处理异常/未确认数、30 天内到期证书）；SLA 趋势图；待办队列（风险 850、拦截 846、未确认交易）一键直达对应详情 | 修复点击订单号丢失 `&query=` 过滤参数 |
| **统一交易中心（核心高频页）** | 运维 / EDI 工程师 | 单一检索栏支持 PO / AS2 Message-ID / ISA 控制号 / 运单号 / 发票号；右侧 **统一交易抽屉（Unified Transaction Drawer）** 固定 5 个标签页：`① 六层状态 Timeline`、`② 人话报文与结构差异（ReadableX12View）`、`③ 原始与映射对比（Diff）`、`④ MDN 与 997/999 证据`、`⑤ 下游回执与安全操作` | 合并旧 `MessagesPage` 三页签冗余视图；保证从任意入口打开均自动加载关联 MDN 与 997；剔除 `edi_message` 表名文案 |
| **订单履约全链路** | 供应链 / 电商运营 | 以 **PO（采购订单）** 为主轴展示 `850 → 855 → 856 → 810` 横向进度条；内置 850 风险审核队列与 SKU 映射确认；详情内直接嵌入 `ReadableX12View` | 移除风险审批默认预填备注，改为**显式二次确认弹窗 + 必填核对理由** |
| **交易伙伴与接入中心** | 实施工程师 / 接入人员 | 单一 **6 步端到端上线向导**：`① 基础身份(TEST/PROD)` → `② 协议连接与证书` → `③ 连通性自动互检` → `④ 绑定 Schema/IG` → `⑤ 映射与样例回归测试` → `⑥ 签核发布上线`；伙伴详情统一聚合“档案 / 连接 / 证书轮换 / 协议约定 / 健康度” | 取消“需先装工作流才显示 AS2/X12 标签”的反直觉逻辑；统一本方与伙伴证书生命周期视图 |
| **规范与映射工坊** | EDI 工程师 | 左侧 Schema/IG 版本树 + 右侧可视化 Mapping 与 DSL 双模编辑器 + 底部 Golden Sample 实时测试与 Diff 面板；内置“AI 生成草稿 / 指南 Diff”侧滑栏；发布前自动跑通回归样本 | 合并分散在 `#/order-sync` 的重复转换预览；发布升级为不可变版本号 + 一键回滚 |
| **异常与安全重放中心** | SRE / 运维 | 按错误类别（协议/安全/语法/IG/下游/不确定态）分桶；内置四类操作显式区分卡片：**步骤重试 / 原文重跑 / 下游重投 / 伙伴重发**；所有重放弹窗展示**影响范围预览 + 幂等键 + 原因必填 + 勾选确认** | 修复生产 `AS2_TX` 重放失败与异步任务提前标“已解决”的误导反馈 |
| **AI 副驾驶与治理后台** | 运营 / 运维 / 管理员 | Copilot 对话自动绑定当前选中伙伴与用户权限边界，回答强制附带“已验证证据徽章（DB/日志引用链接）”；`AI 管理` 统一合并一套 MCP 面板，动态从 `/api/admin/ai/agent/tools` 拉取全部工具清单，并新增 `AgentMemory` 可视化审核 CRUD | 移除旧 `McpConnectorPanel` 重复面板与硬编码 6 工具列表；移除孤儿 `OnboardingPage.tsx` |

---

## 3. 核心端到端用户旅程（User Journey）

### 旅程 A：排查一笔“997 拒收 / 订单未同步”异常（目标 <= 3 步 / < 5 分钟）

```mermaid
sequenceDiagram
    actor Ops as 运营/运维人员
    participant UI as 控制台(异常中心/交易中心)
    participant API as 确定性证据 API
    participant AI as 受控 AI 诊断(可选)

    Ops->>UI: 1. 点击告警/首页异常卡片(携带精确 orderId/eventId)
    UI->>API: 自动并行拉取六层状态 + ReadableX12 + IG违规 + MDN/997 + 下游回执
    API-->>UI: 返回结构化证据时间轴(红标精确定位段位如 PO1*03)
    Ops->>UI: 2. 一键点击“中文根因解释”(仅发送脱敏结构化摘要)
    UI->>AI: 结合伙伴 IG + 错误码 Playbook 生成人话解释与修复建议
    AI-->>UI: 返回 [已验证事实] + [建议动作卡片(预览态)]
    Ops->>UI: 3. 选择“修正后重处理”或“下游重投” -> 预览影响 + 填理由 + 二次确认
    UI->>API: 提交带 Idempotency-Key 的安全重放，跟踪至真实终态
```

### 旅程 B：新交易伙伴接入上线（目标从 10–12 步跨 3 页压缩至 1 条线性向导 6 步）

1. **创建主体与环境身份**：选择或新建 `TradingPartner`，设置 `TEST` 环境 ISA/GS/AS2 ID（强校验不与 `PROD` 冲突）。
2. **配置连接与证书**：填写对端 AS2 URL/IP 白名单/加密签名策略，上传伙伴 X.509 公钥（自动解析 DN/有效期/指纹），一键下载本方交接包（本方 AS2 ID、接收 URL、公钥、测试清单）。
3. **互操作自动连通测试**：点击“执行双向连通测试”，确定性校验签名、加密、MIC 与同步/异步 MDN，通过后解锁下一步。
4. **绑定标准 Schema 与伙伴 IG**：选择标准版本（如 X12 `004010` / `005010`），导入或用 AI 辅助提取伙伴 IG 约束并人工确认。
5. **配置并回归验证 Mapping**：可视化/DSL 配置映射，至少通过 3 组 Golden Samples（正常/边界/异常）自动校验。
6. **发布到生产环境**：生成不可变 `AgreementVersion v1`，由具备 `PARTNER_APPROVE` 权限者核对 Diff 摘要并二次确认后生效。

---

## 4. 高危操作交互防护统一规范（Safety UX Contract）

所有涉及**外部资金/交易副作用、权限变更、配置删除或不确定状态人工裁决**的操作，前端必须统一使用受控 `<DangerConfirmDialog />`（彻底淘汰原生 `window.confirm()` 与单击即执行）：

| 操作类别 | 涉及页面 | 强制交互要求 |
|---|---|---|
| **删除类**（告警渠道、告警规则、证书、伙伴、MCP 服务） | `AlertsPage`、`PartnersPage`、`AiSettingsPage` | 弹窗明确列出受影响伙伴/规则数量 + 必须输入目标名称或勾选风险声明才可激活确认按钮 |
| **权限与安全策略变更**（撤销角色、修改数据治理策略、修改白名单） | `GovernancePage`、`PartnersPage` | 弹窗展示变更前后 Diff + 必填变更原因（写入 `edi_audit_log`） |
| **高风险业务放行**（850 Risk `BLOCKED` 放行、846 异常库存放行、`UNCONFIRMED` 人工裁决） | `OrderSyncPage`、`InventoryPage`、`ExceptionsPage` | **严禁预填默认通过理由**；展示完整风险明细、核对清单勾选 + >= 5 字人工理由 + 幂等键 |
| **报文重放 / 重发**（下游重投 / 伙伴重发） | `ExceptionsPage`、`MessagesPage` | 明确区分图标与警示色（“仅重跑内部”用蓝色，“向外部伙伴重发”用红色强警示），展示历史尝试次数与去重幂等键 |

---

## 5. 低保真核心页面布局示意（Unified Transaction Drawer）

```text
+---------------------------------------------------------------------------------------------------+
| [PO-20261201-0098]  CARPARTS (PROD)   850 Purchase Order                        [安全操作 ▾] [✕]  |
|---------------------------------------------------------------------------------------------------|
| 六层状态条:                                                                                         |
| [✓ 传输 AS2 OK] -> [✓ 加密/MDN 已验签] -> [✓ X12 语法通过] -> [✓ 997 已发(A)] -> [⚠ 下游 UNCONFIRMED] |
|---------------------------------------------------------------------------------------------------|
| (•) 全链路时间轴 | ( ) 人话报文(X12) | ( ) 映射前后对比 | ( ) MDN & 997 证据 | ( ) AI 根因诊断         |
|---------------------------------------------------------------------------------------------------|
| 14:02:11.120  AS2 入站接收完成        MsgID=<abc@cp> | MIC=sha256:9f2a... | 验签证书: cp-2026.cer   |
| 14:02:11.450  StAEDI 校验 + IG 通过   ISA13=000048291 | GS06=48291 | ST02=0001 | 耗时 42ms         |
| 14:02:11.890  997 功能确认入队并发送   AK9=A (1/1/1)  | 独立 ACK 通道 | 对端 MDN 已验证              |
| 14:02:12.100  Mapping v3 转换完成     规则版本: map-850-v3 | 3 条明细 | BigDecimal 校验通过          |
| 14:02:42.105  ⚠ 下游 OMS 推送超时      HTTP ReadTimeout(30s) -> 已锁定 UNCONFIRMED (禁止自动重推)    |
|---------------------------------------------------------------------------------------------------|
| 推荐操作: [1. 查询 OMS 是否已建单(只读)]   [2. 人工核实后裁决状态]   [3. AI 生成中文排查摘要]           |
+---------------------------------------------------------------------------------------------------+
```

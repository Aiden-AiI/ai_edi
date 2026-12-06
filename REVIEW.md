# ai_edi 代码审查总纲（REVIEW.md）

本文件是 `ai_edi` 生产级 Code Review Engineering 体系的统一入口，适用于人工审查与独立上下文 AI Reviewer。
核心目标：**在代码进入生产环境前发现并纠正真实缺陷**，而非证明有人读过代码。

优先级：**真实缺陷检出能力 > 生产安全性 > 审查准确性 > 审查收敛性 > 人工时间成本 > 自动化程度**。

## 1. 项目级不可接受的失败（Project Failure Summary）

任何可能导致以下五类失败的改动必须阻断合并（完整不变量、真实类与表约束见 [DOMAIN-INVARIANTS.md](docs/code-review/DOMAIN-INVARIANTS.md) 与 [SECURITY-REVIEW.md](docs/code-review/SECURITY-REVIEW.md)）：

1. **业务失败**：EDI 报文丢失、重复建单/重复发报/重复下游交付、交易伙伴或环境（`T`/`P`）路由错误、Mapping 错配或截断、MDN 与 997 混淆、`UNCONFIRMED` / `MDN_TIMEOUT` 被错误标为成功或自动重发、失败交易无法恢复或无法追溯。
2. **协议失败**：ANSI X12（850/855/856/846/810/997）信封/循环/段/元素或控制号错误、对 997 再次回复 997、AS2 验签/加密/解密/MIC/双证轮换回退错误、同步/异步 MDN 关联错误、合法伙伴报文被误拒。
3. **工程失败**：多实例并发竞态（缺少分布式租约/条件更新/旧拥有者保护）、数据库事务内发起 HTTP/AS2 网络请求、幂等失效、状态机非法跳转、异常吞噬、无界队列/无限制重试、大文件整份载入内存（846 OOM）、连接/句柄/线程泄漏、重启无法恢复。
4. **安全失败**：管理接口/Webhook 鉴权绕过、`mustChangePassword` 绕过、RBAC 或 `PartnerScopeFilter` 越权/跨伙伴泄漏、私钥/密码/Token 泄露或硬编码、AS2 异步 MDN 回调 SSRF / HTTP 重定向绕过、XXE / SQL 拼接 / 路径穿越 / 解压炸弹、外部 MCP 越权调用、大模型数据泄露（绕过 `DataGovernanceRedactor` / `AiGatewayService`）。
5. **产品与架构失败**：破坏 DDD 模块边界或持久化分层（Mapper 外出现 SQL/`JdbcTemplate`）、破坏 `AI_OFF` 确定性降级、破坏 MySQL 8 / H2 双份 DDL 基线或 `SchemaGuard`、破坏已有 API/伙伴契约、引入无业务价值的复杂度、虚报验证结果。

## 2. 风险分级与专项审查路由

每次审查必须基于**实际触及路径与变更行为**判定风险等级（严禁仅按代码行数或作者身份判定；一行改动即可触发 R4），可使用 `python3 scripts/code-review/classify-risk.py` 自动判定并附判定理由。详见 [RISK-POLICY.md](docs/code-review/RISK-POLICY.md)：

| 风险等级 | 模式 | 典型触发范围 | 必选审查角色 | 自动收敛上限 | 人工审批要求 |
| --- | --- | --- | --- | --- | --- |
| **R1** | Quick | 纯文档、非核心前端样式/文案、纯单测补充 | 基础独立 Reviewer（1 轮） | 1 轮（有真实问题时复审修复） | 标准 Owner 审批 |
| **R2** | Standard | 一般业务编排、前端交互、非敏感配置、可观测性/查询 | Business + Architecture + Test | 最多 3 轮 | 对应模块 Owner |
| **R3** | Deep | 850/855/856/846/810/997 核心链路、MAP、状态机、多实例并发、AI/MCP、Mapper/SQL | Business + Protocol/Reliability + Performance/DB + Test（含 AI/MCP 按需） | 最多 3 轮，未收敛重评方案 | Core Owner 必审 |
| **R4** | Critical | AS2 传输/加解密/证书/MDN、鉴权/RBAC/PartnerScope、Webhook 安全、生产配置、DDL 迁移、安全重放、CI/门禁 | 全相关专项 + **强制 Security Reviewer** + **独立 Finding Validator** | 前 3 轮自动，未收敛升级人工决策 | **强制核心负责人人工批准**（AI APPROVE 不可替代） |

## 3. 问题严重程度与验证状态

### 严重程度（按高到低排序）

- **`P0`（Critical，必拦）**：可能导致报文丢失、重复交易、错误成功状态、严重安全漏洞、凭证泄露、跨伙伴越权、数据破坏或重大生产事故。
- **`P1`（High，必拦）**：核心业务逻辑错误、重要协议/双证不兼容、多实例并发/可靠性缺陷、重要安全问题或严重功能回归。
- **`P2`（Medium，默认需修复）**：明确功能缺陷、边界条件错误、可触发性能问题、CI/基线失效或重要维护风险。
- **`P3`（Low，不阻塞）**：有实际价值但不影响本次安全交付的改善建议。
- **`NIT`（默认不输出）**：纯格式、命名偏好或低价值建议，交由 linter/formatter 处理。
- **`PRE_EXISTING`（标签，可与 P0–P3 共存）**：基线已存在的历史缺陷。默认进入独立 Backlog 不阻塞本次 PR；但若本次变更**扩大其影响面、依赖该缺陷路径、或该缺陷对本次发布构成不可接受风险**，则升级为阻塞项。

### Finding 验证状态（所有候选问题须经独立验证）

- `CONFIRMED`：代码与调用链证据充分；
- `REPRODUCED`：已通过单测或最小实验复现；
- `FALSE_POSITIVE`：核实为误报（不进入阻断列表，留痕供评测）；
- `UNVERIFIED`：证据不足，**禁止作为确定性缺陷汇报**；但若涉及报文丢失、重复发送或高危安全（P0/P1），必须单独列入 `Unverified High-Risk Watchlist`，不得静默忽略；
- `PRE_EXISTING`：确认为基线既有问题；
- `OUT_OF_SCOPE`：与本次变更无关。

## 4. 强制输出格式

所有审查输出（Markdown 报告及结构化 JSON，规范见 [REVIEW-PROCESS.md](docs/code-review/REVIEW-PROCESS.md)）必须包含：

1. **顶层摘要**：风险等级 + 判定理由 + 审查角色 + 轮次 + 计数（如 `Summary: Risk=R4 | Round=1/3 | 1 P0, 1 P1, 0 P2, 0 P3 | 0 Unverified High-Risk | 0 Pre-existing`）；无问题时明确写出 `No confirmed issues found`。
2. **稳定 Finding ID**：如 `CR-001`（或 `F-<8位哈希>`），跨轮次跟踪保持不变。
3. **精确代码证据**：每条问题必须给出真实存在的 **`文件路径:行号`**、触发条件、调用链/约束证据、业务影响与最小修复建议，严禁猜测或编造文件名/行号。
4. **按类别归并**：同类根因问题合并为单条 Finding 并列出全部受影响位置，禁止逐行挤牙膏。
5. **独立性声明**：明确声明本次审查是否使用独立上下文 Subagent；若受环境限制使用分阶段单会话审查，必须如实标明限制，严禁伪称“真正独立多智能体审查”。

## 5. 审查收敛规则（防止无限循环）

- **第 1 轮**：审查完整变更 Diff、上下游调用链、数据库约束、测试与历史缺陷边界。
- **第 2 轮起仅审增量**：只审查上一轮之后的增量 Diff、已确认 Finding 的修复有效性、修复直接影响的调用链与回归风险、以及未关闭 Finding。
- **禁止行为**：禁止重复报告已解决或已附有效理由关闭的问题；禁止每轮随机扩大审查范围；禁止反复提出无业务影响的历史问题；禁止为迎合 Reviewer 做无价值修改。
- **收敛上限**：R1 为 1 轮（有真实问题时复审修复）；R2/R3 最多 3 轮；R4 前 3 轮自动审查后升级人工决策。超过上限仍有阻断问题必须标记 **`BLOCKED`**，重新评估设计或实现路径；**达到轮次上限绝不等于允许合并**。

## 6. 忽略路径（不审查生成物与大体积产物）

- `**/target/**`
- `frontend/ai-edi-frontend/node_modules/**`
- `frontend/ai-edi-frontend/package-lock.json`
- `data/**`
- `ai-edi-app/data/**`
- `ai-edi-app/src/main/resources/static/**`

## 7. 体系文档与工具导航

- 流程与独立性：[docs/code-review/REVIEW-PROCESS.md](docs/code-review/REVIEW-PROCESS.md)
- 风险与敏感路径：[docs/code-review/RISK-POLICY.md](docs/code-review/RISK-POLICY.md)
- 失败条件与不变量：[docs/code-review/DOMAIN-INVARIANTS.md](docs/code-review/DOMAIN-INVARIANTS.md)
- 安全与 AI/MCP 审查：[docs/code-review/SECURITY-REVIEW.md](docs/code-review/SECURITY-REVIEW.md)
- 合并与发布门禁：[docs/code-review/MERGE-AND-RELEASE-GATES.md](docs/code-review/MERGE-AND-RELEASE-GATES.md)
- 回滚与业务补偿：[docs/code-review/ROLLBACK-POLICY.md](docs/code-review/ROLLBACK-POLICY.md)
- Reviewer 评测与闭环：[docs/code-review/REVIEW-EVALUATION.md](docs/code-review/REVIEW-EVALUATION.md)
- 可复用提示词：[prompts/code-review/review.md](prompts/code-review/review.md) | [security-review.md](prompts/code-review/security-review.md) | [finding-validator.md](prompts/code-review/finding-validator.md) | [re-review.md](prompts/code-review/re-review.md)
- 自动化脚本：`scripts/code-review/classify-risk.py`、`pre-pr-verify.py`、`finding-tracker.py`、`eval-reviewer.py`

# ai_edi — Iteration Code Review 主提示词（prompts/code-review/review.md）

> 对应 Skill：`.agents/skills/edi-code-review/SKILL.md`（第二套提示词）。建议在**独立上下文会话或独立 Subagent** 中执行，本次任务以审查和验证为主，**不直接修改业务代码**。

## 一、确认审查上下文

首先读取 `CLAUDE.md` / `GEMINI.md`、`REVIEW.md`、`docs/code-review/DOMAIN-INVARIANTS.md`、`docs/code-review/RISK-POLICY.md`（R4 或安全变更必读 `SECURITY-REVIEW.md`）、相关设计文档、需求验收标准与历史回归测试。

必须通过真实 Git 命令明确以下信息（**不得默认 `HEAD~1` 或 `master` 是正确审查基线**）：
- 当前分支、目标分支、`Base SHA`、`Head SHA`、`Merge Base`；
- 已提交、暂存、未暂存与未跟踪变更清单；
- 本次迭代的预期目标、变更范围与不属于本次任务的修改。

如目标基线或需求不明确，必须如实记录审查限制，不得自行假定后宣称完成全面审查；同时明确标注 `ExecutionMode`（`INDEPENDENT_SUBAGENT` | `INDEPENDENT_SESSION` | `SINGLE_CONTEXT_STAGED`）。

## 二、风险分类（R1–R4）

运行 `python3 scripts/code-review/classify-risk.py --base <BASE_SHA> --head <HEAD_SHA> --format markdown` 并结合单行高危行为复核，输出 R1/R2/R3/R4 等级、判定依据与需要执行的专项审查项。

## 三、变更正确性审查（8 项必查）

结合 Git Diff 与完整上下游调用链，检查：
1. 是否真正实现本次需求；
2. 是否修复问题根本原因；
3. 是否存在遗漏的业务场景；
4. 是否存在与需求无关的修改；
5. 是否违反现有领域模型和 DDD/持久化架构决策；
6. 是否重复建设已有功能；
7. 是否破坏现有功能和历史兼容性；
8. 是否引入不必要的复杂度。

禁止仅根据 Diff 表面、注释或开发智能体的自述判断实现正确。

## 四、专项审查

按变更内容启用对应专项视角：EDI 标准与协议（X12/AS2/MDN/997/控制号/双证轮换）、伙伴与 `T`/`P` 路由、解析与生成、Schema 与 Mapping、状态机、幂等、并发租约、事务边界（事务外网络 I/O）、数据一致性、消息可靠性、重试与重放、故障恢复、DDL 迁移与双份基线、安全/RBAC/`PartnerScopeFilter`/凭据/防 SSRF、846 大文件流式与性能/资源泄漏、配置兼容性、AI 脱敏/`AI_OFF`/MCP 授权边界、测试覆盖、发布与回滚风险。

高风险变更必须同时分析**正常路径、失败路径、并发路径及进程异常退出后的恢复路径**；特别关注**外部系统执行成功但本地无法确认时，是否可能发生错误重试、重复发送或错误成功状态**（`UNCONFIRMED` / `MDN_TIMEOUT` 铁律）。

## 五、真实验证

运行与本次变更相关的安全测试与自动化检查（禁止仅采信开发者报告；禁止访问生产或发送真实 EDI 报文），如实记录：实际命令、Exit Code、通过/失败/跳过数、测试环境、日志位置、覆盖范围与尚未验证的风险；无法执行的标记 `NOT_RUN` 或 `BLOCKED`。

## 六、Finding 独立验证（15 字段规范）

逐条核对真实代码与调用链，合并同根因问题，过滤 `NIT`（纯风格/格式/主观偏好），历史问题独立记录（除非扩大影响或风险不可接受）。每条有效 Finding 必须包含：
`Finding ID` | `Severity (P0/P1/P2/P3)` | `Origin (INTRODUCED/PRE_EXISTING/AMPLIFIED)` | `Evidence Status` | `文件路径:行号` | `相关调用链` | `缺陷描述` | `触发条件` | `根本原因` | `业务影响` | `现有保护机制是否有效` | `最小复现方式` | `推荐修复方向` | `回归测试要求` | `是否阻断合并`。

## 七、强制 8 段式输出格式 + 结构化 JSON

### 1. Review Summary
Review Base / Review Head / Risk Level / Review Mode / Review Scope / 变更目标 / 变更文件数量 / 已确认 P0 / 已确认 P1 / 已确认 P2 / 已确认 P3 / 历史问题 / 已排除误报 / 未验证风险 / 最终结论。

### 2. Blocking Findings
按 P0 → P1 → P2 排列；无确认阻断项时明确输出 `No confirmed blocking findings`。

### 3. Non-blocking Findings
仅记录具明确实际价值的改善事项（P3）。

### 4. Pre-existing Findings
与本次变更有关的历史缺陷及是否需要独立处理。

### 5. Verification Evidence
实际测试与验证证据表。

### 6. Residual Risks
尚未验证的场景、测试限制、可能遗漏的问题与需人工确认事项。

### 7. Merge & Release Assessment
结论取 `APPROVE` / `REQUEST_CHANGES` / `BLOCKED`；明确说明 **`APPROVE` 仅代表自动化审查结论，不代表已获得人工发布授权**。

### 8. Change Explainer
简明解释改了什么、为什么改、涉及哪些业务流程、关键设计决策及开发者需要理解的内容。

末尾附符合 `docs/code-review/REVIEW-PROCESS.md` 第 5 节的结构化 JSON 块，供 `scripts/code-review/finding-tracker.py` 与 `quality-gate.py` 消费。

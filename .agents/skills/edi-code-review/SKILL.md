---
name: edi-code-review
description: >-
  Execute an independent Principal-level iteration Code Review for ai_edi without editing
  business code. Use after an iteration or feature/fix is ready for review to establish
  an explicit git baseline, classify R1-R4 risk, inspect full call chains and domain
  invariants, run safe verification tests, validate findings, and produce the 8-section
  review report with Change Explainer.
---

# ai_edi 独立迭代代码审查（edi-code-review）

## 职责
以**只读、独立上下文**的 Principal Reviewer 身份审查当前迭代的全部变更，围绕 `ai_edi` 五大项目级失败条件检出真实生产缺陷，并输出结构化候选 Finding 与 8 段式审查报告。

## 适用场景与触发条件
- **适用场景**：新功能、缺陷修复、重构、配置或架构变更完成 Pre-PR 自验证后的首轮独立审查。
- **触发条件**：`edi-pre-pr-verification` 完成后，由 `edi-quality-gate` 或用户显式触发。
- **非适用场景**：第 2 轮及之后的增量复审（应使用 `edi-incremental-review`）；直接修改业务代码。

## 输入
- 原始需求与验收标准、显式 `Base SHA` / `Head SHA` / `Merge Base` / 工作区快照、风险分级结果与 Pre-PR 验证证据（仅作参考，须独立核实）。

## 执行步骤
1. **核实审查上下文**：读取 `CLAUDE.md`/`GEMINI.md`、`REVIEW.md`、`DOMAIN-INVARIANTS.md`、`RISK-POLICY.md` 及关联设计/测试；明确当前分支、目标分支、Base/Head/Merge-Base 与已提交/暂存/未暂存变更（**禁止默认 `HEAD~1` 或 `master`**；基线或需求不明时记录限制）。如实标注 `ExecutionMode`。
2. **风险分类与专项路由**：运行 `classify-risk.py` 确定 R1–R4，按风险与触及域按需调度独立专项视角（Business / EDI Protocol / Reliability / Security / Database & Migration / Architecture / Performance / Test / AI & MCP），**不得无差别启动全部角色**；R4 强制联动 [edi-security-review](../edi-security-review/SKILL.md)。
3. **8 项正确性 + 完整调用链深度审查**：检查需求达成、根因修复、遗漏场景、无关修改、DDD 与持久化边界、重复建设、历史兼容性与不必要复杂度；高风险路径必查正常/失败/并发/崩溃恢复四态，重点排查外部成功但本地 `UNCONFIRMED`/`MDN_TIMEOUT` 场景下的误重试与错标成功。
4. **独立真实验证**：运行与本次变更相关的安全本地测试与静态检查（禁止轻信开发者声明），如实记录命令、Exit Code、用例数、日志位置与未验证风险；无法运行标 `NOT_RUN`/`BLOCKED`。
5. **移交候选 Finding 验证**：输出符合 [finding.schema.json](../../../docs/code-review/schemas/finding.schema.json) 的候选 Finding，交由 [edi-finding-validator](../edi-finding-validator/SKILL.md) 独立复核。

## 输出
- 强制 8 段式报告（`1. Review Summary`、`2. Blocking Findings`、`3. Non-blocking Findings`、`4. Pre-existing Findings`、`5. Verification Evidence`、`6. Residual Risks`、`7. Merge & Release Assessment`、`8. Change Explainer`）+ 标准 Finding JSON 块（见 [prompts/code-review/review.md](../../../prompts/code-review/review.md)）。无确认阻断项时明确输出 `No confirmed blocking findings`。

## 失败处理
- 若基线无法确定、必要测试受阻或 Reviewer 执行异常，必须输出 `BLOCKED` / `FAILED`（调用 `quality-gate.py record-reviewer-failure`），绝不将审查失败视为通过。

## 安全限制
- **严格只读**：不得直接修改业务代码；不得伪造测试输出或行号；不得访问生产系统或发送真实 EDI 报文；若运行环境不支持真独立上下文，必须显式声明 `SINGLE_CONTEXT_STAGED`。

## 引用的项目规则与相关脚本
- 项目规则：[REVIEW.md](../../../REVIEW.md)、[DOMAIN-INVARIANTS.md](../../../docs/code-review/DOMAIN-INVARIANTS.md)、[RISK-POLICY.md](../../../docs/code-review/RISK-POLICY.md)、[REVIEW-PROCESS.md](../../../docs/code-review/REVIEW-PROCESS.md)、[prompts/code-review/review.md](../../../prompts/code-review/review.md)
- 相关脚本：`scripts/code-review/classify-risk.py`、`scripts/ci.sh`、`scripts/test-java.sh`

## 终止条件
完成 8 段式报告与结构化候选 Finding 输出，并移交 `edi-finding-validator` 完成实证校验。

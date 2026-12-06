---
name: edi-quality-gate
description: >-
  Master orchestrator for ai_edi's skill-driven automated Code Review pipeline.
  Use when an iteration, feature, bugfix, or refactor is complete and needs end-to-end
  Pre-PR self-verification, R1-R4 risk classification, independent code and security review,
  finding validation, structured remediation, incremental re-review, and a final quality gate verdict.
---

# ai_edi Quality Gate（总控编排 Skill）

## 职责
编排整个 Code Review 流水线、维护 13 态质量门禁状态机与独立迭代快照、调度各专项 Skill、执行收敛上限并输出最终自动化质量门禁结论（不重复实现其他 Skill 的业务逻辑）。

## 适用场景与触发条件
- **适用场景**：任何涉及业务/测试代码、数据库迁移、运行配置、安全配置或实际业务行为的开发迭代完成后。
- **触发条件**：开发任务完成准备结束（`Stop` 钩子核验）、准备提交/创建 PR（`PreToolUse` 钩子核验），或用户显式调用 `edi-quality-gate`。
- **非适用场景**：纯技术问答、只读代码调研、未产生任何代码/配置/DDL 变更的任务。

## 输入
- 本次迭代目标与验收标准、`--iteration-id`（用于并发隔离）、显式基线 `--base <SHA|REF>`、目标分支 `--target`、`--head HEAD`。

## 执行步骤
1. **初始化快照与风险分级**（`PENDING`）：运行 `quality-gate.py --iteration-id <ID> init --base <BASE> --head HEAD --target <TARGET> --goal "<目标>"`。
2. **调度 Pre-PR 自验证**（`PRE_VERIFYING`）：调用 [edi-pre-pr-verification](../edi-pre-pr-verification/SKILL.md) 产出验证 JSON，执行 `quality-gate.py --iteration-id <ID> record-verify --input <json>`。未通过进入 `PRE_VERIFICATION_FAILED` / `BLOCKED`。
3. **路由独立上下文审查**（`REVIEWING`）：
   - 必须使用与开发隔离的独立上下文（`INDEPENDENT_SUBAGENT` / `INDEPENDENT_SESSION`；受限环境如实标 `SINGLE_CONTEXT_STAGED`）；
   - 按 `risk_level` 调度 [edi-code-review](../edi-code-review/SKILL.md)，R4 或触及安全路径时**强制**并行调度 [edi-security-review](../edi-security-review/SKILL.md)。
4. **调度 Finding 独立验证**（`VALIDATING_FINDINGS`）：调用 [edi-finding-validator](../edi-finding-validator/SKILL.md) 验证候选 Finding，执行 `quality-gate.py --iteration-id <ID> record-review --input <json>`。
5. **修复与增量收敛循环**（`FIX_REQUIRED` → `FIXING` → `RE_REVIEWING`）：
   - 存在阻断项且未超轮次上限时，交由开发智能体按 [edi-fix-findings](../edi-fix-findings/SKILL.md) 修复，再由独立 Reviewer 按 [edi-incremental-review](../edi-incremental-review/SKILL.md) 增量复审；
   - 默认上限：R1 为 1 轮（有真实问题时复审修复）；R2/R3/R4 最多 3 轮自动审查。
6. **最终门禁判定**：运行 `quality-gate.py --iteration-id <ID> status` 校验快照新鲜度（`diff_fingerprint`、`working_tree_fingerprint`、`review_policy_version`）并输出最终状态。

## 输出
- 符合 [review-result.schema.json](../../../docs/code-review/schemas/review-result.schema.json) 的迭代快照 JSON 与可读门禁报告（`WAITING_HUMAN_APPROVAL` / `PASS` / `REQUEST_CHANGES` / `BLOCKED` / `FAILED` / `STALE`）。

## 失败处理
- 必要测试失败/受阻、基线不明、Reviewer 执行失败（调用 `record-reviewer-failure`）、高危 `UNVERIFIED` 未决、达到 3 轮上限仍未收敛、或代码/规则变化导致 `STALE` 时，立即阻断并明确升级人工处理，绝不降级放行。

## 安全限制
- 严禁修改生产环境、生产数据库或发送真实 EDI 报文；
- 严禁未经用户明确授权自动 `git commit`、`git push`、合并或部署；
- `APPROVE_AUTOMATED_ONLY`（`WAITING_HUMAN_APPROVAL`）绝不替代必需的人工 Code Owner / Security Owner 审批。

## 引用的项目规则与相关脚本
- 项目规则：[REVIEW.md](../../../REVIEW.md)、[DOMAIN-INVARIANTS.md](../../../docs/code-review/DOMAIN-INVARIANTS.md)、[RISK-POLICY.md](../../../docs/code-review/RISK-POLICY.md)、[REVIEW-PROCESS.md](../../../docs/code-review/REVIEW-PROCESS.md)、[PIPELINE-GUIDE.md](../../../docs/code-review/PIPELINE-GUIDE.md)
- 相关脚本：`scripts/code-review/quality-gate.py`、`classify-risk.py`、`pre-pr-verify.py`、`finding-tracker.py`

## 终止条件
到达 `WAITING_HUMAN_APPROVAL`（全部自动化门禁通过且快照新鲜，等待人工审批）、`PASS`（已登记必需人工审批）或 `BLOCKED`/`FAILED`（停止自动循环并明确给出升级原因）。

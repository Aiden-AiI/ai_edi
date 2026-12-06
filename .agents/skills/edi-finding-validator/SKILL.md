---
name: edi-finding-validator
description: >-
  Independently validate candidate Code Review findings against real code, call chains,
  database constraints, and tests to eliminate false positives, deduplicate shared root
  causes, classify origin (INTRODUCED/PRE_EXISTING/AMPLIFIED), and preserve unverified
  high-risk issues. Use after edi-code-review or edi-security-review emits candidate findings.
---

# ai_edi Finding 独立验证器（edi-finding-validator）

## 职责
对上游 Reviewer 提出的每一条候选 Finding 执行独立代码实证核查，消除误报、归并同根因项、独立维护验证状态/来源/严重度字段，并保留未验证高危风险。

## 适用场景与触发条件
- **适用场景**：R3/R4 变更强制执行，R2 变更存在候选 P0/P1/P2 Finding 时执行。
- **触发条件**：`edi-code-review` 或 `edi-security-review` 产出候选 Finding 列表后，由 `edi-quality-gate` 调度。
- **非适用场景**：无任何候选 Finding 且无未决高危风险的场景；直接修改业务代码。

## 输入
- `Base SHA..Head SHA` 区间、候选 Finding JSON 列表、仓库真实源码、SQL 约束与现有测试。

## 执行步骤
1. **逐条实证核对**：打开真实文件确认 `file:line`；从真实入口追踪完整调用链；检查上层 Filter、唯一约束（`db/*.sql`）、事务边界、行锁/CAS 与既有测试是否已拦截。
2. **独立三维度定级**（符合 [finding.schema.json](../../../docs/code-review/schemas/finding.schema.json)）：
   - `status`（验证状态）：`CONFIRMED` | `REPRODUCED` | `FALSE_POSITIVE` | `UNVERIFIED`；
   - `origin`（缺陷来源）：`INTRODUCED` | `PRE_EXISTING` | `AMPLIFIED`；
   - `severity`（严重程度）：`P0` | `P1` | `P2` | `P3`（过滤 `NIT`）。
3. **归并去噪**：同根因问题合并为单条并保留稳定 `Finding ID`；列出全部受影响位置；剔除重复、错误推断与无关历史问题。
4. **高危保底**：对 `P0`/`P1` 但证据不足的 `UNVERIFIED` 项，保留在 `Unverified High-Risk Watchlist` 交人工核实，绝不直接忽略。
5. **结构与门禁校验**：运行 `python3 scripts/code-review/finding-tracker.py evaluate --input <json> --format markdown`。

## 输出
- 校验后的完整 Finding JSON（全部 15 项字段齐备）+ 验证对照表（原级别 / 校准级别 / 验证状态 / 来源 / 是否阻断 / 核心代码或证伪依据）。

## 失败处理
- 若 JSON Schema 不合法或行号/文件无法核实，判定验证失败并退回补齐证据，不得把未核实猜测冒充 `CONFIRMED`。

## 安全限制
- 严格只读不修改业务代码；禁止以“多智能体多数投票”替代真实代码证据；禁止访问生产环境复现问题。

## 引用的项目规则与相关脚本
- 项目规则：[REVIEW.md](../../../REVIEW.md)、[REVIEW-PROCESS.md](../../../docs/code-review/REVIEW-PROCESS.md)、[finding.schema.json](../../../docs/code-review/schemas/finding.schema.json)、[prompts/code-review/finding-validator.md](../../../prompts/code-review/finding-validator.md)
- 相关脚本：`scripts/code-review/finding-tracker.py`、`scripts/code-review/quality-gate.py`

## 终止条件
全部候选 Finding 完成独立验证、同根因归并并通过 `finding-tracker.py` 结构校验后交回 `edi-quality-gate`。

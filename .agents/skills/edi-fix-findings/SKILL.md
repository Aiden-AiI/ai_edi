---
name: edi-fix-findings
description: >-
  Remediate Code Review findings for ai_edi with independent developer verification,
  root-cause minimal fixes, reproducible regression tests, and a structured Finding
  Disposition Matrix. Use after edi-code-review or edi-incremental-review reports
  blocking or actionable findings before handing back for incremental re-review.
---

# ai_edi 缺陷修复与处置矩阵（edi-fix-findings）

## 职责
针对审查报告中的 Finding，先独立核实真伪再实施最小根因修复，补充可复现回归测试，并输出可验证的 Finding 处理矩阵移交增量复审。

## 适用场景与触发条件
- **适用场景**：`edi-quality-gate` 进入 `FIX_REQUIRED` 状态或收到人工/AI 审查阻断项时。
- **触发条件**：独立审查报告存在 `OPEN` 的阻断或可操作 Finding。
- **非适用场景**：无待修 Finding；要求借机进行无关大规模重构。

## 输入
- 最新审查报告及结构化 Finding JSON（稳定 Finding ID）、当前迭代代码与上一轮 `Prev Review Head SHA`。

## 执行步骤
1. **独立分类核实**（绝不默认 Reviewer 全对）：逐条归类为 `CONFIRMED`、`FALSE_POSITIVE`、`PRE_EXISTING`、`OUT_OF_SCOPE`、`NEEDS_HUMAN_DECISION`；非 `CONFIRMED` 项须附真实代码或测试反证。
2. **根因最小完整修复**（仅对 `CONFIRMED` 项）：定位根本原因、横向排查同影响面其他同类表现、实施最小完整修复、保持既有业务与 API/伙伴兼容。
3. **补充回归测试与门禁复跑**：为每个缺陷新增可复现回归测试（尽可能先证修复前失败、修复后通过），运行针对性测试及风险匹配门禁（`scripts/ci.sh`、`./scripts/test-java.sh protocol`、前端门禁），确认未引入新的并发/事务/安全回归。
4. **生成增量基线交接**：记录修复前后基线，移交独立上下文的 [edi-incremental-review](../edi-incremental-review/SKILL.md)。

## 输出
- 强制输出 **Finding 处理矩阵**：`Finding ID | 原始问题 | 验证结果 | 修复方案 / 驳回理由 | 修改文件 | 测试证据 | 当前状态`，以及本轮增量 Diff 基线。

## 失败处理
- 若遇需产品/架构拍板的 `NEEDS_HUMAN_DECISION` 或无法在当前方案下安全修复的根因，立即停止盲目修补并升级人工决策。

## 安全限制
- **7 条红线禁令**：禁止无价值重构、禁止修改测试预期掩盖业务缺陷、禁止删除/跳过失败测试、禁止吞掉异常、禁止硬编码通过测试、禁止无限扩大修改范围、禁止未经实证关闭 Finding；未经授权不得自动提交/合并/部署。

## 引用的项目规则与相关脚本
- 项目规则：[REVIEW.md](../../../REVIEW.md)、[DOMAIN-INVARIANTS.md](../../../docs/code-review/DOMAIN-INVARIANTS.md)、[prompts/code-review/fix-findings.md](../../../prompts/code-review/fix-findings.md)
- 相关脚本：`scripts/code-review/pre-pr-verify.py`、`scripts/ci.sh`、`scripts/test-java.sh`

## 终止条件
所有 `CONFIRMED` 阻断项完成根因修复与真实回归验证，非采纳项附可核验证据，产出完整处理矩阵并移交 `edi-incremental-review`。

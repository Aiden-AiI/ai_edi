---
name: edi-incremental-review
description: >-
  Perform an incremental delta Re-review and convergence check after findings are fixed
  in ai_edi. Use from review round 2 onward to verify open finding fixes, audit only the
  delta diff and directly affected call chains, maintain stable Finding IDs, and enforce
  the max-3-round convergence cap without lowering quality gates.
---

# ai_edi 增量复审与审查收敛（edi-incremental-review）

## 职责
在第 2 轮及之后以**只读、独立上下文**仅审查增量 Diff 与修复影响面，验证根因修复、沿用稳定 Finding ID 并强制执行有限轮次收敛上限。

## 适用场景与触发条件
- **适用场景**：开发智能体完成 [edi-fix-findings](../edi-fix-findings/SKILL.md) 后进入 `RE_REVIEWING` 阶段。
- **触发条件**：存在上一轮审查快照且已产生修复 Diff，由 `edi-quality-gate` 调度。
- **非适用场景**：首轮完整变更审查（应使用 `edi-code-review`）；已达到最大轮次上限且仍存在阻断问题（必须直接 `BLOCKED` 升级人工）。

## 输入
- 上一轮审查 JSON 与报告、原始 `Base SHA`、上一轮 `Prev Review Head SHA`、当前 `Current Head SHA`、Finding 处理矩阵、本轮增量 Diff 与新增回归测试。

## 执行步骤
1. **严格限定审查范围**（禁止无差别全量重审）：仅核查上一轮 `OPEN` Finding 修复、开发反证、本轮新增 Diff、修复直接影响的调用链、新引入风险及原始迭代中遗漏的重大缺陷。
2. **稳定 ID 与禁止重开**：沿用原 Finding ID 更新为 `FIXED` / `OPEN` / `DISMISSED_FALSE_POSITIVE` / `WONT_FIX_ACCEPTED`；已关闭项除存在回归证据外严禁重复报告。
3. **新问题四维来源标注**：对新发现问题须明确：是否由本轮修复引入 / 是否为原迭代遗漏 / 是否为无关历史缺陷 / 是否阻断合并。
4. **合并状态并执行收敛门禁**：
   ```bash
   python3 scripts/code-review/finding-tracker.py merge \
     --previous docs/code-review/local-reports/review-round<N-1>.json \
     --current docs/code-review/local-reports/review-round<N>.json \
     --output docs/code-review/local-reports/review-merged.json --format markdown
   python3 scripts/code-review/quality-gate.py --iteration-id <ID> record-review \
     --input docs/code-review/local-reports/review-round<N>.json --format markdown
   ```

## 输出
- 强制 10 项最终输出：`Current Review Round`、`Current Head SHA`、`已关闭 Finding`、`未关闭 Finding`、`新增 Finding`、`已排除误报`、`测试证据`、`剩余风险`、`是否需要人工决策`、最终结论（`APPROVE` / `REQUEST_CHANGES` / `BLOCKED`）+ 合并 JSON 块。

## 失败处理
- 默认自动审查最多 **3 轮**（R1 为 1 轮，有真实问题时复审修复）；达到上限仍存在阻断项或未决高危 `UNVERIFIED` 风险时停止自动循环，标记 **`BLOCKED`** 并升级人工决策，**绝不因达上限而绕过阻断项**。

## 安全限制
- 严格只读不修改业务代码；禁止降低测试或安全标准换取通过；`APPROVE` 仅代表自动化审查结论，不替代人工发布授权。

## 引用的项目规则与相关脚本
- 项目规则：[REVIEW.md](../../../REVIEW.md)、[REVIEW-PROCESS.md](../../../docs/code-review/REVIEW-PROCESS.md)、[prompts/code-review/re-review.md](../../../prompts/code-review/re-review.md)
- 相关脚本：`scripts/code-review/finding-tracker.py`、`scripts/code-review/quality-gate.py`

## 终止条件
输出 10 项增量复审报告并通过 `quality-gate.py record-review` 更新状态为 `WAITING_HUMAN_APPROVAL`、`FIX_REQUIRED` 或 `BLOCKED`。

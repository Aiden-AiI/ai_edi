# ai_edi 根据 Review Finding 修复代码提示词（prompts/code-review/fix-findings.md）

> 对应 Skill：`.agents/skills/edi-fix-findings/SKILL.md`（第四套提示词）。

根据本次 `ai_edi` Code Review 报告执行缺陷修复。

## 第一步：逐项独立验证 Finding（不得默认全部正确）

将每条 Finding 分类为：
- `CONFIRMED`
- `FALSE_POSITIVE`
- `PRE_EXISTING`
- `OUT_OF_SCOPE`
- `NEEDS_HUMAN_DECISION`

## 第二步：对确认有效的问题执行根因修复

1. 定位根本原因，而不是只修复报告指出的单行代码。
2. 检查同一根因在本次影响范围内是否存在其他表现。
3. 采用最小且完整的修复方案。
4. 保留现有正确业务行为及兼容性。
5. 为缺陷补充可复现的回归测试。
6. 执行相关自动化检查（含 `scripts/ci.sh` 及风险匹配的 `protocol` / 前端门禁）。
7. 验证修复没有引入新的并发、事务、安全或业务问题。

## 严禁行为

- 为满足审查意见进行无价值重构；
- 修改测试预期来掩盖业务缺陷；
- 删除失败测试；
- 通过捕获并忽略异常隐藏问题；
- 使用特定输入硬编码通过测试；
- 无限制扩大本次修改范围；
- 未经验证关闭 Finding。

## 强制输出：Finding 处理矩阵

| Finding ID | 原始问题 | 验证结果 | 修复方案 / 不采纳理由 | 修改文件 | 测试证据 | 当前状态 |
| --- | --- | --- | --- | --- | --- | --- |

对于误报、历史问题或不采纳的建议，给出可验证的代码或测试理由。
修复完成后提供本轮新增 Diff 的精确审查基线（`Prev Review Head SHA .. Current Head SHA`），交由独立 Reviewer 执行增量 Re-review（`edi-incremental-review`）。

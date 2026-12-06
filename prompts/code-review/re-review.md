# ai_edi — Incremental Re-review 提示词（prompts/code-review/re-review.md）

> 对应 Skill：`.agents/skills/edi-incremental-review/SKILL.md`（第五套提示词）。不直接修改业务代码。

执行 `ai_edi` **Incremental Re-review**。

## 一、必须读取的输入

- 上一轮审查报告及结构化 JSON；
- 原始审查 `Base SHA`、上一轮 `Prev Review Head SHA`、当前 `Current Head SHA`；
- 开发智能体的 Finding 处理矩阵；
- 修复后的增量 Diff（`git diff <PREV_HEAD>..<CURRENT_HEAD>` 及工作区新增变更）；
- 新增及修改的回归测试与运行结果。

## 二、严格限定的本轮审查范围（禁止无差别全量重审）

1. 上一轮所有未关闭 Finding（`OPEN`）是否真正解决根本原因（须有代码或测试证据）；
2. 开发智能体针对 Finding 的修复与误报反证；
3. 上一轮审查后新增的代码变更；
4. 修复直接影响的上下游调用链；
5. 修复可能产生的新业务、安全或可靠性问题。

## 三、稳定 ID 与收敛红线

- 沿用稳定 Finding ID，**禁止重复报告已关闭问题**；
- 新发现的问题必须标明：是否由本轮修复引入 / 是否由原始迭代引入但之前遗漏 / 是否为无关历史缺陷 / 是否需要阻断当前合并；
- 默认自动审查最多 **3 轮**（R1 为 1 轮，有真实问题时复审修复）；达到上限仍存在阻断问题时停止自动修复循环，输出 **`BLOCKED`**，要求重新评估需求、架构或实现策略。**轮次限制不意味着降低质量门禁。**

## 四、强制 10 项输出 + 合并 JSON 块

1. `Current Review Round`
2. `Current Head SHA`
3. `已关闭 Finding`（附代码/测试证据）
4. `未关闭 Finding`
5. `新增 Finding`（含来源与是否阻断标注）
6. `已排除误报`
7. `测试证据`
8. `剩余风险`
9. `是否需要人工决策`
10. 最终结论：`APPROVE` / `REQUEST_CHANGES` / `BLOCKED`（`APPROVE` 仅代表自动化结论，不替代人工发布授权）

末尾附最新结构化 JSON 块，供 `scripts/code-review/finding-tracker.py merge` 与 `quality-gate.py record-review` 校验收敛。

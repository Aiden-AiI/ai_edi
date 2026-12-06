---
name: edi-pre-pr-verification
description: >-
  Run ai_edi's 10-point Pre-PR developer self-verification before opening a PR or handing
  off to an independent reviewer. Use after finishing an implementation, bugfix, or
  refactor to check requirements, diff hygiene, reliability/security invariants, real test
  execution, and rollback readiness without fabricating results.
---

# ai_edi Pre-PR 自验证（edi-pre-pr-verification）

## 职责
在提交代码或移交独立审查前，执行开发侧 10 项强制自检并产出真实、可核验的测试与风险证据。

## 适用场景与触发条件
- **适用场景**：功能开发、Bug 修复、代码重构、架构优化或配置变更完成后。
- **触发条件**：准备提交代码、准备创建 PR，或由 `edi-quality-gate` 主动调度。
- **非适用场景**：纯问答、只读调研、尚未完成基本实现的半成品探索阶段。

## 输入
- 原始需求与验收标准、显式审查基线 `--base <BASE>` 与 `--head HEAD`（含已提交、暂存与未暂存变更）。

## 执行步骤
1. 对照原始需求与验收标准逐项核实实现完整性。
2. 检查 `git status` 与 `git diff`，清除无关修改、顺手重构与禁止提交路径（根目录 `AGENTS.md`/`apps/`/`package.json`、`.env.local`、`data/as2/`、`target/classes/static/`）。
3. 核查正常路径、失败路径、边界条件与历史 API/报文/伙伴兼容性。
4. 运行风险分级并对照 [DOMAIN-INVARIANTS.md](../../../docs/code-review/DOMAIN-INVARIANTS.md) 与 [SECURITY-REVIEW.md](../../../docs/code-review/SECURITY-REVIEW.md) 核查事务边界、并发租约、幂等、`UNCONFIRMED`/`MDN_TIMEOUT` 零自动重发、MDN/997 隔离、大文件流式与安全隔离。
5. 运行风险匹配验证命令（JDK 17）：
   ```bash
   python3 scripts/code-review/classify-risk.py --base <BASE> --head HEAD --format markdown
   python3 scripts/code-review/pre-pr-verify.py --base <BASE> --head HEAD --offline \
     --output-json docs/code-review/local-reports/pre-pr-verify.json --format markdown
   ```
6. 缺陷修复须补充覆盖原缺陷的回归测试（尽可能证明修复前失败、修复后通过）。
7. 检查测试断言真实性，杜绝用 Mock 掩盖核心缺陷或静默跳过失败用例。
8. 核对配置、双份 DDL 与 `SchemaGuard`、API 契约及文档同步更新。
9. 按 [ROLLBACK-POLICY.md](../../../docs/code-review/ROLLBACK-POLICY.md) 明确影响范围、风险等级、发布顺序与四层回滚/外部 EDI 补偿方案。
10. 如实记录未执行项（`NOT_RUN`/`BLOCKED`）、跳过测试原因与剩余风险。

## 输出
- 结构化 JSON 验证证据（`docs/code-review/local-reports/pre-pr-verify.json`）及 Markdown 证据表（含真实命令、Exit Code、通过/失败/跳过计数、环境与剩余风险）。

## 失败处理
- 任意必要测试失败或环境受阻时，必须保持 `FAIL` / `BLOCKED` 状态，禁止标记验证通过，立即修复或升级环境阻塞。

## 安全限制
- 禁止虚构测试结果；禁止连接生产系统或向真实分销商发送 EDI 报文；未经授权不得自动提交、合并或部署。

## 引用的项目规则与相关脚本
- 项目规则：[REVIEW.md](../../../REVIEW.md)、[DOMAIN-INVARIANTS.md](../../../docs/code-review/DOMAIN-INVARIANTS.md)、[RISK-POLICY.md](../../../docs/code-review/RISK-POLICY.md)、[ROLLBACK-POLICY.md](../../../docs/code-review/ROLLBACK-POLICY.md)、[pre-pr-verify.md](../../../prompts/code-review/pre-pr-verify.md)
- 相关脚本：`scripts/code-review/pre-pr-verify.py`、`classify-risk.py`、`scripts/ci.sh`、`scripts/test-java.sh`

## 终止条件
`pre-pr-verify.py` 生成完整真实证据并登记至 `quality-gate.py record-verify`，然后交由独立上下文的 [edi-code-review](../edi-code-review/SKILL.md) 审查。

# ai_edi 开发智能体提交前自验证提示词（prompts/code-review/pre-pr-verify.md）

> 对应 Skill：`.agents/skills/edi-pre-pr-verification/SKILL.md`（第三套提示词）。

执行 `ai_edi` 本次迭代的 **Pre-PR Verification**。

在提交任何代码之前，逐项完成以下 10 项验证：

1. 对照原始需求及验收标准，逐项检查实现是否完整。
2. 检查 Git Diff，移除与本次任务无关的修改及不必要的重构（确保不含根目录禁止提交文件与 `target/classes/static/`）。
3. 检查正常路径、失败路径、边界条件及历史兼容性。
4. 根据变更风险（先跑 `python3 scripts/code-review/classify-risk.py` 确定 R1–R4）检查事务边界（事务外网络 I/O）、并发租约、幂等、状态机、`UNCONFIRMED`/`MDN_TIMEOUT` 零自动重发、ACK/MDN 隔离、重试、重放、安全（鉴权/RBAC/`PartnerScopeFilter`/防 SSRF/凭据）及故障恢复。
5. 执行必要的编译、单元测试、集成测试、回归测试及静态检查（推荐 `python3 scripts/code-review/pre-pr-verify.py --base <BASE> --head HEAD --offline` 与 `bash scripts/ci.sh`；R3/R4 必跑 `./scripts/test-java.sh protocol`）。
6. 如果修复历史缺陷，新增能够覆盖原始缺陷的回归测试；尽可能证明该测试在修复前失败、修复后通过。
7. 检查测试是否包含有效业务断言，避免通过 Mock 掩盖真正问题或静默跳过失败用例。
8. 检查配置、数据库迁移（双份 SQL + `SchemaGuard`）、API 契约及文档是否同步更新。
9. 明确本次变更的影响范围、风险等级、发布顺序及四层回滚/补偿方式（见 `docs/code-review/ROLLBACK-POLICY.md`）。
10. 记录尚未验证的场景、跳过测试（`NOT_RUN`/`BLOCKED`）及剩余风险。

输出实际执行命令、Exit Code、测试结果（通过/失败/跳过）、变更摘要及验证证据。
不得虚构测试结果，不得因为代码成功编译就宣布任务完成。
完成后，将当前变更及精确基线交给具有独立上下文的 Reviewer 审查（`edi-code-review` / `edi-quality-gate`）。
未经授权，不得自动提交、合并或部署。

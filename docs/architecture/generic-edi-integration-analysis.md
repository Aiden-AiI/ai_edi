# 通用工作流 V1 合并前兼容性分析

观察窗口：2026-10-10T05:53:27Z 至 2026-10-10T06:02:00Z。主工作区与 V1 worktree 都没有被本轮改写。整合发生在第三个 detached worktree：`/Users/xuling/.codex/worktrees/generic-edi-integration/ai-edi`。

## 结论

相对基线提交 `b1a373de9b64b4fcfae8fe25f17a5613bc856a43`，V1 与主工作区**没有代码冲突，也没有 SQL 冲突**。`260a601..b1a373d` 的 80 个整改文件在整合候选中与主工作区逐字节一致，其中包含 SQL-002、SQL-003、MIG-005 和 R001–R020 的已提交修复。

已验收的 V1 能力不等于分支尖端 `a6a9b72`。该提交只包含 Phase 0–5。可靠执行、HTTP/AS2 连接器、`v1.sql`、Secret 回显修复和迟到回调绑定都在 worktree 的未提交内容里。只合并该提交会得到一份没有这些修复的引擎。

## 两个工作区

| 项 | 主工作区 | V1 worktree |
|---|---|---|
| 路径 | `/Users/xuling/ytproject/aiproject/ai-edi` | `/Users/xuling/.codex/worktrees/generic-edi-workflow/ai-edi` |
| 观察开始时 HEAD | `b1a373d`，分支 `codex/edi-security-sql-remediation` | `a6a9b72`，分支 `feat/2026-10-10-generic-edi-workflow` |
| 与基线关系 | 基线本身 | `merge-base` 等于 `b1a373d`，提交可快进 |
| 观察开始时工作区 | tracked/untracked 均为 0 | 4 个已修改文件，624 个未跟踪路径 |
| 源码清单 SHA256 | `0ce6a0c4171a3ec86ea98e3b42c86a5b8271fc55f47c0921de02e275bc3b8ca6` | `12bdfa3bbf9bf9eaea48fa85cba9df4e803bc184f3ae4fd8ff1209284b39a3b4` |

清单算法：`git ls-files` 的已跟踪文件加未忽略未跟踪文件，按路径排序的 `path => SHA256` 紧凑 JSON，再对 JSON 做 SHA256。证据目录见 `docs/architecture/evidence/generic-edi-integration/`。

V1 未跟踪内容里，603 项是 `docs/architecture/evidence/` 下的历史证据。其余是 V1 运行时、测试、两份设计文档和 `scripts/generic-workflow-v1-evidence.py`。未提交修改是 `WorkflowEngine.java`、`SynchronousAs2Channel.java` 和两份进度文档。

## 整改状态（只读，本轮未改状态文件）

OpenCodeReview 口径来自主工作区忽略目录 `docs/code-review/`，冻结点仍是更早的 `260a601`，不是本轮重跑：

- R001–R012、R014、R019、R020：历史 DEV_VERIFIED。
- R013：多实例延期。R015、R016–R018、B002：BLOCKED。R021：代码 FIXED，验收 BLOCKED（非删除）。R022：TODO。
- SQL-002、SQL-003、MIG-005：各自 DEV_VERIFIED。SQL 专项另有 18 项没有关闭记录，专项整体在 `docs/code-review/integrated-dev-acceptance.md` 中仍是 BLOCKED。

这些状态描述的是主工作区已提交源码。本轮整合回归在候选上重跑了 R007/SQL-002、R019、R020 和 R021 工具测试，见验收报告。

## 重叠与 SQL

V1 相对基线的非证据差异是 57 个路径：54 个新文件，3 个已有文件。3 个已有文件都不在上述 80 个整改文件中：

- `SynchronousAs2Channel.java`：只在 V1 worktree 中修改，提交 `a6a9b72` 不含此差异。
- `WorkflowPage.tsx`、`docs/frontend-migration.md`：在 `a6a9b72` 中。

`v1.sql` 使用 `gw_v1_*` 表，由 `JdbcWorkflowRepository.initialize()` 在专用 DataSource 上显式执行，不进入 `docs/dev-ops/mysql/sql/`，也不进入各 Mapper 的 `/db/*.sql` 启动脚本。`docs/architecture/sql/generic-workflow-proposed.sql` 只是文档。MIG-005 断言的手工基线文件集合没有变化。

V1 DataSource 不注册为 Spring Bean。`V1RuntimeConfiguration` 要求 URL 精确为 `jdbc:mysql://127.0.0.1:13316/gw_v1_test` 且用户为 `gw_v1`，属性 `edi.generic-workflow.v1.enabled` 默认不出现在 `application*.yml`。文件型测试引擎使用另一个默认关闭的开关 `edi.generic-workflow.enabled`。

## 观察结束时的主工作区

整合复制完成时主工作区是干净的。报告落盘前，主工作区被并行编辑持续改写：先观察到 12 个 Logger 改动，最终观察为 58 个已跟踪文件未提交（235 增、134 删）。这些路径与 V1 的 57 个路径不相交，其中不包括 `SynchronousAs2Channel.java`。本轮没有读取它们作为基线，也没有覆盖它们。候选对应提交 `b1a373d` 加 V1 全量工作区，不包含这些后续编辑。主工作区仍在变化，最终合并前需要重新做一次路径交集检查。

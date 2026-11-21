# 通用工作流 V1 隔离整合预演

候选位置：`/Users/xuling/.codex/worktrees/generic-edi-integration/ai-edi`（detached HEAD `b1a373d`）。没有创建分支，没有提交，没有推送，没有写回主工作区源码。

候选清单 SHA256：`12bdfa3bbf9bf9eaea48fa85cba9df4e803bc184f3ae4fd8ff1209284b39a3b4`（1806 个源码路径，排除本轮 `docs/architecture/evidence/generic-edi-integration/` 自身）。该清单与 V1 worktree 清单相同，差异文件列表为空。复制后每个文件都重新计算 SHA256，并与 V1 源文件比对。

## 整合方式

以主工作区提交 `b1a373d` 为基线逐文件复制 V1 工作区版本。脚本 `docs/architecture/evidence/generic-edi-integration/integrate.py` 在复制前检查：主工作区干净、V1 的 merge-base 是该基线、V1 没有删除文件、主工作区没有在分叉后改写同一文件。任一条件失败则不复制。

80 个整改文件全部保持与主工作区相同。主工作区中 V1 未触及的 705 个文件全部保持相同。

## 冲突矩阵

只有 3 个已有文件被 V1 改动。其余 54 个非证据路径是新增文件，冲突类型为“无：新增”。

| 文件 | 主工作区 | V1 | 冲突类型 | 合并方式 | 回归 |
|---|---|---|---|---|---|
| `ai-edi-infrastructure/.../as2/SynchronousAs2Channel.java` | `b1a373d` 原发送路径 | worktree 增加 `sendFrozen`；原 `sendRequest` 在冻结 ID 为空时行为不变 | 可自动合并的追加方法。不在整改文件集 | 采用 V1 工作区版本。不能只 cherry-pick `a6a9b72` | AS2 wire、`As2ConnectorMySqlTest`、`SynchronousAs2ChannelTest` |
| `frontend/.../Workflow/WorkflowPage.tsx` | 正式工作流页 | 增加“通用工作流测试”按钮；`generic-*` 编码进入新设计器 | 追加分支。编码前缀 `generic-` 会离开旧编辑器 | 采用 V1。现有正式编码未见 `generic-` 前缀 | 前端 113 项、`generic-workflow.test.tsx` |
| `docs/frontend-migration.md` | 迁移记录 | 追加隔离测试说明 | 文档追加 | 采用 V1 | 无运行时测试 |

新增能力与现有链路的装配关系：

| 关注点 | 候选中的事实 | 对正式交易集的影响 |
|---|---|---|
| Spring Bean | 两个 `@Configuration` 都要求对应 feature flag 为 `true`。V1 DataSource 是局部 `DriverManagerDataSource`，不进入 MyBatis | 默认不注册 Bean，不替换现有 DataSource |
| Workflow Registry | V1 `WorkflowEngine` 在 `V1Runtime` 内单独 `register`。文件型引擎是另一个 Bean | 不写入 850/855/856/846 的工作流注册表 |
| Workflow Revision | `gw_v1_revision` 发布后由触发器拒绝 UPDATE/DELETE；发布用草稿版本 CAS | 不修改 `workflow.sql` 及现有 revision 表 |
| 数据库迁移 | `v1.sql` 仅在 V1 `initialize()` 调用时执行，且要求 MySQL 8.0.32 | 启动初始化与 MIG-005 三路径脚本不变 |
| MyBatis Mapper | 无新 Mapper 接口。V1 使用 `JdbcTemplate` | 850/855/856/846/997 Mapper 字节未变 |
| HTTP Connector | 只接受登记的字面 IPv4；非本地测试必须 HTTPS；禁止重定向、代理、主机名；未派发前失败可重试，派发后不确定 | 不走现有出站 HTTP 节点 |
| AS2 | 只允许 `http://127.0.0.1:<port>/as2`；签名、加密、压缩和证书摘要钉死；同步 MDN 沿用现有 MIC 校验；失败返回 `UNCONFIRMED` | 现有 855/856 发送仍走原 `send` 路径 |
| 850/855/856/846/997 | V1 生成器固定 `T/004010` 测试身份，控制号来自 `gw_v1_counter` | 正式控制号序列和入站处理器未改 |
| 旧链路开关 | 无 R019 配置差异 | `legacyIntakeRemainsDisabledInFullApplication` 在本轮通过 |
| OutboundSendPolicy | V1 不调用该类 | `OutboundSendPolicyTest` 9 项通过 |
| React | 新设计器调用 `/generic-workflows` 文件型 API，不调用 `/v1` | 旧工作流 API 与编辑器保留；flag 关闭时新 API 不存在 |

没有需要业务裁决才能继续复制的冲突。`generic-*` 前缀占用是已记录的残留约束：以后的正式工作流编码应避开该前缀，本轮不猜测改名。

## 默认关闭与未改配置

`application.yml`、`application-dev.yml`、`application-prod.yml`、`application-test.yml` 都不在 V1 差异中。两个 flag 缺省即关闭。本轮没有执行会删除或重建业务表的迁移；一次性 MySQL 使用 `/tmp/edi-integ-mysql` 的新数据目录，监听 `127.0.0.1:13307` 与 `127.0.0.1:13316`，回归结束后已 `SHUTDOWN`。

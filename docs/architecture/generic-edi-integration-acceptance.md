# 通用工作流 V1 隔离整合验收

**合并建议：BLOCKED。** 阻塞原因是交付形态，不是未解决的代码或 SQL 冲突。

测试期间候选源码清单 SHA256（每条命令前后一致）：`12bdfa3bbf9bf9eaea48fa85cba9df4e803bc184f3ae4fd8ff1209284b39a3b4`。本文件与另外两份整合报告是测试结束后写入的，不在该清单内。Java 17.0.20（`/Users/xuling/Library/Java/JavaVirtualMachines/ms-17.0.20/Contents/Home`）。证据目录：`/Users/xuling/.codex/worktrees/generic-edi-integration/ai-edi/docs/architecture/evidence/generic-edi-integration/`。

以下数字全部来自这一份候选上的命令，没有把 V1 worktree 的历史 737/113 加进来。

## 同一候选上的回归

| 命令 | UTC | 退出码 | 结果 |
|---|---|---|---|
| `mvn -o -B -DskipFrontend=true -DskipTests=false -Das2.wire-tests=true -Dedi.load-tests=false -Dspring.config.import= test` | 05:56:34.908695Z–05:58:00.668124Z | 0 | 771 项，766 通过，5 跳过，0 失败，0 错误，109 个套件 |
| `python3 scripts/test-storage-dry-run.py` | 05:59:07.837902Z–05:59:09.649699Z | 0 | 20 通过 |
| `npm ci --no-audit --no-fund`（`frontend/ai-edi-frontend`，lockfile 与主工作区 blob `1f82755` 相同） | 至 06:01:09Z | 0 | 安装 676 个包 |
| `npm run typecheck --workspace web` | 06:01:15.399696Z–06:01:18.495084Z | 0 | 通过 |
| `npm run lint --workspace web` | 06:01:18.802997Z–06:01:22.358494Z | 0 | 通过 |
| `npm run test --workspace web` | 06:01:22.639993Z–06:01:38.448308Z | 0 | 39 个文件，113 通过 |
| `npm run build --workspace web` | 06:01:38.741558Z–06:01:42.705030Z | 0 | 通过 |

5 个跳过都是既有条件，不算通过：`edi.load-tests=false` 的 AS2 与 850 负载各 1 项；缺少 `inventory846.large-test` 的 100MiB 流式与 AS2 各 1 项；缺少 `inventory846.samples` 的样本比对 1 项。

模块合计：ai-edi-app 620（跳过 2），ai-edi-infrastructure 43（跳过 3），ai-edi-trigger 46，ai-edi-domain 42，ai-edi-case 20。

### 定向结果（包含在上面的 771 内）

- V1 包 43 项全部执行通过：HTTP 13、Repository 10、可靠恢复 9、AS2 连接器 7、V1 API 4。其中 30 项连接原生 MySQL 8.0.32。
- 文件型通用工作流 16 项通过（API 4、集成 12）；领域引擎/映射 9 项通过。
- 原生 MySQL：SQL-002 `LegacyInboundReplayMySqlTest` 14，SQL-003 `X12AckCasMySqlTest` 7，MIG-005 `Mig005SchemaMySqlTest` 8，加上 V1 的 30，共 59 项执行通过。实例 A 开启 binlog，监听 `127.0.0.1:13307`；实例 B 按 V1 既有合同 `--skip-log-bin`，监听 `127.0.0.1:13316`。V1 在开启 binlog 的服务器上仍未单测，沿用其验收里的未验证项。
- AS2/HTTP 本地：`As2ApiTest` 12 通过、1 项负载跳过，包含 855/856 签名加密与校验 MDN、997 经同一端点回写 856、应用内发送校验 MDN。`SynchronousAs2ChannelTest` 7 通过、1 项大文件跳过。`HttpConnectorTest` 13 通过。
- 850：运行时 24、数据库 7、收件箱事务 3、调度 5，加上上面的入站重放与负载跳过。
- 855：服务 34、Webhook 4。856：服务 26、Webhook 4。846：服务 15；流式 2 通过、2 跳过。997/X12：`X12RuntimeTest` 9，`X12AckCasTest` 19，`FunctionalAckPolicyTest` 4。
- R007/SQL-002：14 项原生重放加上 `LegacyInboundReplayTest` 8 项通过。
- R019：`legacyIntakeRemainsDisabledInFullApplication` 通过，本轮无该配置差异。
- R020：`OutboundSendPolicyTest` 9 项通过。
- R021：Python 20 项通过。工具仍是只读 Dry Run，本轮没有扫描业务目录，也没有删除文件。

## OCR 增量复审

工具：本机 `open-code-review v1.12.13 (fabbdb29)`。模式：`ocr delegate preview` 与 `ocr delegate rule`。没有执行 `ocr review`，没有把源码送到外部服务。

- `preview` 退出码 0。workspace 模式，1112 个路径，可审查 37，排除 1075（含证据目录）。
- 第一次 `rule` 因 shell 未拆分参数，把 49 个路径收成一个参数，退出码仍为 0，结果无效，保留为 `ocr/rules-attempt1-unsplit-args.json`。
- 第二次以 NUL 分隔参数执行，退出码 0，49 个文件进入 5 个规则组：Java 37、前端 3、JSON 4、默认 4、Python 1。

Codex 按这些规则阅读了整合风险文件：`HttpConnector`、`As2Connector`、`ReliableWorkflowRunner`、`JdbcWorkflowRepository`、`v1.sql`、`V1Runtime`、`V1WorkflowController`、`DurableArtifacts`、`BuiltinNodes`、`GenericFileStore`、两个限流过滤器、`SynchronousAs2Channel` 的发送增量、`WorkflowPage` 分支，并核对 V1 对 `com.yt.ai` 的 import 只到达 translation 值对象/服务、`SynchronousAs2Channel` 和通用工作流域。

复审结论：

- 新旧代码：正式 Mapper、出站策略、旧链路开关和启动 SQL 没有被 V1 改写。唯一的既有传输类增量是可选的 `sendFrozen`。
- Secret：解析结果写入审计前按键名和字面量做替换；Header 拒绝 CR/LF。V1 运行时密码不在仓库清单中。
- 执行状态与迟到回调：审计在派发前绑定当前 RUNNING Attempt，回写带 `state='RUNNING'` 条件；对不上则抛错，连接器得到 `UNCONFIRMED`。
- CAS/事务：草稿、发布、占用、Attempt 完成使用条件更新。`initialize()` 的 DDL 按代码注释不是事务，且不在应用启动路径。
- HTTP SSRF：登记的字面 IP、禁止主机名/重定向/代理；非本地目标拒绝环回、链路本地、站点和保留地址。
- AS2：本地 `/as2`、钉死证书与算法、沿用 MIC 与签名 MDN 校验；异常路径不自动再发。
- 不确定结果：派发后的超时、中断、超限和未约定状态进入 `UNCONFIRMED` 或 `WAITING_EXTERNAL`，恢复循环不自动重发这两类。
- SQL：`gw_v1_*` 与 MIG-005 基线分离；本轮三路径初始化测试 8 项通过。
- 已验证修复：80 个整改文件哈希未变。R007、R019、R020、SQL-002、SQL-003、MIG-005 的本轮定向测试通过。

没有新的、需要在合并前修改代码的 High/Critical 发现。这不是生产批准，也没有把规则匹配本身当成语义通过。

## 是否保留原修复

保留。`260a601..b1a373d` 的 80 个文件在候选中与主工作区逐字节一致。V1 没有回写这些文件。

## 未关闭风险

- 分支 `a6a9b72` 不是已验收树。合并该提交会缺少未跟踪的 V1 运行时和 `SynchronousAs2Channel`/`WorkflowEngine` 的未提交修复。
- 主工作区在复制完成后被并行编辑改写，最终观察为 58 个已跟踪文件未提交，路径仍不与 V1 相交。候选不包含它们。合并前需重新做路径交集检查。
- V1 仍是单实例、专用本地库、默认关闭。binlog/复制、多实例租约、伙伴实施指南、997 业务接受和生产配置都未验收。
- SQL 专项里 18 项历史发现、R013/R015/R016–R018/R022/B002 维持原状态。
- React 设计器连接的是文件型 Mock API。V1 持久化 API 没有对应页面。
- `generic-*` 工作流编码会进入新设计器。

## 合并建议

**BLOCKED。** 代码和 SQL 可以按候选整树放到 `b1a373d` 之上，且当时不需要手工冲突解决。当前不能合并，因为已验收内容还不是一个提交，主工作区工作树已有 58 个无关未提交文件，本轮授权禁止提交和写回主工作区源码。

解除阻塞的顺序：先停下或单独提交主工作区的并行编辑，并重新确认它与 V1 路径不相交；再在授权下把候选中的 V1 源码（含未跟踪文件和两处源码修改）做成一个提交；确认该提交的树包含 `sendFrozen`、`runRestoring` 和 `v1.sql` 后，再快进到主分支。生产发布、伙伴请求和数据库破坏性迁移继续不在该步骤内。

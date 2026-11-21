# 通用 EDI 工作流 V1 整合完成报告

状态：**INTEGRATED_VERIFIED**

未执行 push、生产部署、真实伙伴调用或生产数据库迁移。

## 1. 主工作区 HEAD

| 时点 | SHA |
| --- | --- |
| 整合前 | `b1a373de9b64b4fcfae8fe25f17a5613bc856a43` |
| 整合后 | `e131466655892acd8865c757efe5f59039813b08` |

## 2. 完整 V1 提交

`e131466655892acd8865c757efe5f59039813b08`

说明：`feat(edi): deliver verified generic workflow v1`

父提交 `a6a9b72bcc585dcd374a27ec2968979afbe77b2c` 已包含 58 个交付路径中的 33 个，且工作区内容与已验收清单字节一致。本次只追加其余 25 个已验收增量（21 个新文件，4 个已跟踪文件的后续修改）。提交后索引为空。V1 worktree 中未纳入提交的内容只剩 `docs/architecture/evidence/generic-workflow-v1/`。

## 3. 合并方式

`git merge --ff-only e131466655892acd8865c757efe5f59039813b08`

合并前检查：

- `git merge-base` = `b1a373de9b64b4fcfae8fe25f17a5613bc856a43`
- `git merge-base --is-ancestor b1a373d e131466` 退出码 0
- 主工作区 HEAD 仍为 `b1a373d`
- 交付路径与主工作区原有 58 个未提交路径没有交集

## 4. 交付文件与 Manifest

清单：`docs/architecture/generic-edi-delivery-manifest.json`（隔离验收树）

- 交付路径 58 个，清单摘要 `b25b04cd00f93b19565e349bcb8e0d822ea7a9672722f5ba4f2e37074932adb7`
- 提交树 `e131466` 中 58 个路径全部存在，SHA256 与清单逐项一致
- 快进后主工作区工作副本同样 58/58 一致，差异列表为空
- 候选源码清单哈希 `83818c63057f764ae1fb5c79ca3fec9aab8e1c2229be83fa1e9fe3b240aa91d2` 是整合前隔离树的路径摘要，不是 Git commit，也不是本次整合后的身份

## 5. 主工作区原有本地修改

快进前记录了 58 个已跟踪本地修改的 SHA256。快进后逐字节对比，漂移列表为空。

当前 `git status --untracked-files=all`：58 个 `M`，以及整合前就存在的 3 个未跟踪报告：

- `docs/architecture/generic-edi-integration-acceptance.md`
- `docs/architecture/generic-edi-integration-analysis.md`
- `docs/architecture/generic-edi-merge-preview.md`

本报告是整合后新写入的文件，不属于上述 58 个路径，也未提交。

## 6. 历史安全与 SQL 修复

`260a601192b2092802e6531a8c0ea524d68a9cdf..b1a373d` 的 80 个文件，在 `b1a373d` 与当前 `HEAD` 的 Git blob 完全一致，漂移列表为空。

## 7. Feature Flag

两个开关仍要求显式 `true`，配置文件中没有 `generic-workflow`：

- `edi.generic-workflow.enabled`，`havingValue="true"`
- `edi.generic-workflow.v1.enabled`，`havingValue="true"`

工作副本中仍可定位：`runRestoring`、`sendFrozen`、`[REDACTED]`、`Budget expired before dispatch`，以及恢复路径上的 `UNCONFIRMED` 与原 Attempt `bind`。

## 8. 本次测试与 OCR

命令均在整合后的主工作区执行。第一次 Java 运行因本机未设置 `MIG005_EVIDENCE_DIR` 失败，不能当作产品回归失败；补上该目录后重跑通过。

| 命令 | 退出码 | 结果 |
| --- | --- | --- |
| `mvn -o -B -DskipFrontend=true -DskipTests=false -Das2.wire-tests=true -Dedi.load-tests=false -Dspring.config.import= test`（未设 `MIG005_EVIDENCE_DIR`） | 1 | `ai-edi-app` 在 `Mig005SchemaMySqlTest.manualAndApplicationDefinitionsProduceIdenticalSchema` 处因 `Path.of(null)` 中止。该次 620 项里 1 个错误，后续模块未执行 |
| 同一 Maven 命令，并设置 `MIG005_EVIDENCE_DIR=/tmp/edi-merge-verify/mig005`，`JAVA_HOME` 为 Microsoft OpenJDK 17.0.20 | 0 | `BUILD SUCCESS`。109 个测试类，771 项，失败 0，错误 0，跳过 5，通过 766。耗时 73.7 秒 |
| `npm run typecheck --workspace web` | 0 | 通过 |
| `npm run lint --workspace web` | 0 | 通过 |
| `npm run test --workspace web` | 0 | 39 个测试文件，113 项通过 |
| `npm run build --workspace web` | 0 | 通过 |
| `python3 scripts/test-storage-dry-run.py` | 0 | `Ran 20 tests`，`OK` |

### Maven 原生 MySQL 测试环境准备

启用 `MIG005_MYSQL_URL` 时，`Mig005SchemaMySqlTest` 还需要非空、可写的绝对路径 `MIG005_EVIDENCE_DIR`。测试在该目录保存 metadata 和 SHOW CREATE 快照；目录变量缺失会在 `Path.of(null)` 处失败。设置 JDBC 环境变量本身不足以完成测试准备。

在运行 Maven 的同一终端或 CI 测试进程中准备独立证据目录：

```sh
# 使用 Java 17，并先按 SQL 专项说明准备隔离 MySQL 与所需 JDBC 环境变量。
export MIG005_EVIDENCE_DIR="$(mktemp -d "${TMPDIR:-/tmp}/ai-edi-mig005-evidence.XXXXXX")"
test -n "$MIG005_EVIDENCE_DIR" && test -d "$MIG005_EVIDENCE_DIR" && test -w "$MIG005_EVIDENCE_DIR"
mvn -o -B -DskipFrontend=true -DskipTests=false -Das2.wire-tests=true -Dedi.load-tests=false -Dspring.config.import= test
```

CI 若分步骤执行，需将该变量显式传递到 Maven 步骤；无论测试成功或失败，都应归档此目录以及 Maven 日志、退出码和本次 Surefire 报告。日志与报告归档前应脱敏，不归档数据库密码或私有环境文件。该变量只指定本地证据输出位置，不配置数据库连接，也不能绕过已有隔离数据库检查。

首次失败与成功重跑分别保留，不能用重跑覆盖首次记录：

- 首次：`/tmp/edi-merge-verify/java-full.log`，exit 1；SHA256 `3fa23db2fcbc5501a77f4b0b36eefe3066b32856eee70d9ce4d1cda4ac620d63`。
- 重跑：`/tmp/edi-merge-verify/java-full-rerun.log`，exit 0；SHA256 `8eb8f73f2259ae1fed5ad936f2ec0507376b7b746f6db5ff2d53ebf0011ec649`。

以上 `/tmp` 是此次本机证据位置，并非持久 CI 制品目录。首次失败反映测试环境准备缺口；只有补齐环境后的完整重跑用于本次产品回归结论。

重跑中的 MySQL 8.0.32 为一次性本机实例：13307 开启 binlog，13316 关闭 binlog。V1 套件包含 `HttpConnectorTest` 13、`ReliableWorkflowMySqlTest` 9、`JdbcWorkflowRepositoryMySqlTest` 10、`V1WorkflowApiMySqlTest` 4、`As2ConnectorMySqlTest` 7。SQL 套件包含 `LegacyInboundReplayMySqlTest` 14、`X12AckCasMySqlTest` 7、`Mig005SchemaMySqlTest` 8。验证结束后两个实例已关闭。

OpenCodeReview 1.12.13，仅 delegation，未把源码发给外部模型：

- `ocr delegate preview --from b1a373d --to HEAD --exclude docs/architecture/evidence/**`：退出码 0。498 个文件，37 个可审，461 个排除，merge-base 仍是 `b1a373d`
- `ocr delegate preview`（工作区）：退出码 0。61 个文件，50 个可审，11 个排除
- `ocr delegate rule` 覆盖上述 87 个可审路径：退出码 0，5 个规则组（Java、JSON、默认正确性、前端、Python）

按这些规则复查最终差异：已提交增量是验收过的 V1 交付；工作区 58 个差异仍是 import 与 `@Slf4j`。没有发现需要在本次整合中再改代码的高优先级问题。

## 9. 未关闭风险

- 两个 Feature Flag 仍可被部署配置显式打开。当前默认关闭。
- `v1.sql` 只随代码入库，没有对生产库执行。
- `a6a9b72` 带入的历史证据日志已在提交历史中；本次新增提交没有再加入证据目录或密钥值。测试代码只引用环境变量名 `GW_V1_MYSQL_PASSWORD`。
- 本报告和 3 份整合前报告仍未提交。
- 未 push。

## 10. 最终状态

**INTEGRATED_VERIFIED**

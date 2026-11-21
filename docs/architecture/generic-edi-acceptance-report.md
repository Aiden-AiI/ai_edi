# 通用工作流测试验收

**当前 V1 后端：DEV_VERIFIED（隔离、单实例开发验收）；生产条件未验收。**

以下 Phase 0–5 为历史 TEST_ONLY 记录，当前 V1 结论见后文。

## 可复跑

Java17，工作目录为独立 worktree：

```sh
JAVA_HOME=$(/usr/libexec/java_home -v 17) mvn -o -am -pl ai-edi-app -DskipFrontend=true -DskipTests=false -Das2.wire-tests=false -Dedi.load-tests=false -Dspring.config.import= test
npm --prefix frontend/ai-edi-frontend ci --offline --no-audit --no-fund
npm --prefix frontend/ai-edi-frontend run typecheck --workspace web
npm --prefix frontend/ai-edi-frontend run build --workspace web
npm --prefix frontend/ai-edi-frontend run lint --workspace web
npm --prefix frontend/ai-edi-frontend run test --workspace web
```

有效冻结结果：Java 728/684通过/44跳过，前端113通过。不是所有原生 MySQL/负载条件均执行。命令、开始/结束 UTC、退出码与详细结果见 `evidence/generic-workflow/*-verified*.json`。

本机开发验证（两个终端，仅 test server，不启动正式 Application）：

```sh
scripts/generic-workflow-qa.sh
# 第二个终端
cd frontend/ai-edi-frontend/apps/web
EDI_API_TARGET=http://127.0.0.1:18092 npm run dev -- --host 127.0.0.1 --port 15173 --strictPort
```

打开 `http://127.0.0.1:15173/#/flows?partner=test&workflow=generic-invoice`。测试 server 不扫描正式应用、不加载 DataSource、scheduler 或 As2Runtime；文件存储在 /tmp 测试目录。请用隔离实例验证，不借用现有正式后端。

默认正式应用不会注册此引擎。必须显式设置 `edi.generic-workflow.enabled=true` 才注册测试 API/文件 store；功能即使启用仍只有 T/004010/Mock，不具备真实网络连接器。

## 证据

- `java-verified-summary.json` 与 `java-verified-surefire/`：最终完整回归；25 个新增测试全部通过。
- `as2-wire-verified-summary.json`：21/19通过/2跳过；既有 AS2 localhost 签名/加密/MDN/MIC 保护，不是伙伴联调。
- `frontend-verified-{typecheck,build,lint,tests}.json/log`：最终前端。
- `ui-validation.json`、`ui-execution.json`、`generated-810.edi`、4 张 UI 截图：真实界面闭环。
- `ocr-rules-final.json`、`ocr-host-review.json`：官方规则驱动宿主增量审查；源码 review scope 29 文件，无已知未处置的新高风险问题（仅 admitted test scope）。
- `source-manifest.json`、`implementation.patch`：源码和基线证据。

## 最低功能逐项

保存/发布、多个 handler、真实 DAG、配置 Mapping/validation、Schema 生成新 810、受控 Mock 发送、节点结果查询、前端创建调试发布：均在测试范围实现。

revision 冻结、版本绑定、下游失败阻断、幂等冲突、未知发送不重试、中断 fail closed、disabled 编辑不重新启用：已有测试。

恢复仅标记中断 UNKNOWN/UNCONFIRMED 并保留证据，不是断点续跑。传输 Mock 结果、functionalAck 与 businessAck 分开；未实现 OMS/997/999 业务状态派生。Schema 只声明测试子集，金额字段映射不等于完整发票财务对账。

## Phase 0–5 历史未通过门槛

原生 MySQL8 迁移/事务验收、生产 HTTP/AS2/Secret、伙伴实施指南、可靠恢复/多实例、完整 Schema/映射可视化仍未完成。本轮不得标记整个 Phase1–5 的生产目标完成；下一步详见 implementation-progress。

## V1 backend reliability acceptance (2026-10-10)

**DEV_VERIFIED for the authorized isolated, single-instance V1 development scope after local OpenCodeReview Delegation semantic review and regression. Production readiness is not granted.** The earlier TEST_ONLY 810 result remains historical and does not imply production conformance.

Final latest-source Maven execution: **771 total / 737 passed / 34 conditional skips / 0 failures / 0 errors**, exit 0. All **43 newly added V1 tests passed** with no skips, including **30 actual native MySQL tests**. React remains **113/113**; typecheck, build and lint exit 0. See `evidence/generic-workflow-v1/delegate-java-final.json`, its fresh sanitized XML and `delegation-review/conclusions.json`. Frontend files were unchanged in this review; 113/113 and static checks reuse the preceding Phase 10 evidence. Archived suites are selected by classes actually logged in that run; stale reports are not treated as current acceptance.

Supported real development capabilities: immutable published DAG execution backed by MySQL; schema revision storage; canonical idempotent reservation; transactional CAS/rollback; durable node Attempts/artifacts/audit; pure checkpoint recovery; stable side-effect identity; manual confirmation and bounded safe resume; real controlled JSON HTTP Connector; real local signed/encrypted AS2 Connector and validated signed synchronous MDN. Configured six-node 810 now has an actual MySQL/local-AS2 integration test.

Mock-only capabilities: the original CONNECTOR mock-as2-* registry remains a simulation. Existing React test/designer routes still use the previous file-store Mock service. V1 WEBHOOK is a controlled administrative test trigger, not a production inbound AS2 dispatch integration. Dynamic X12 generation remains T/004010, with test envelope identities and the previously documented schema/mapping subset. No partner IG, financial contract, 997 business acceptance, production control numbers or formal queue migration is implied.

Database proof: native MySQL 8.0.32 / Connector-J 8.0.28 / InnoDB, fresh dedicated local schema and restricted principal. Repository suite checks fresh/repeat initialization, additive upgrade preserving all 20 original baseline tables and old task data, revision/schema immutability, execution/Attempt durability, real transactions and rollback, unique/input idempotency and concurrent CAS, and fresh-repository reads. No H2 claim is used. Tests verify server UUID/port/schema/user/grants; cleanup checks owned table comments. The temporary instance uses binlog disabled; binlog/replication, DBA trigger-installation privileges and full deployment variations are not yet validated. SQL-specialist Mappers/bootstrap/migrations remain untouched.

Recovery proof: actual abruptly terminated child JVM during pure computation and after local HTTP remote commit. Restart reads authoritative database Attempts, reuses successful checkpoints, recomputes safe interrupted pure work, and marks external uncertainty UNCONFIRMED. UNCONFIRMED and WAITING_EXTERNAL are excluded from automatic recovery. Operator confirmation of accepted SUCCESS does not invoke the sender again. A confirmed no-commit retry remains limited to three Attempts. Corrupt/missing referenced files block execution; file-first publication may leave diagnosable orphans after rollback. No garbage collector, background retry timer, distributed owner/fencing or R013 changes exist.

Skip disclosure: 29 existing SQL-002/SQL-003/MIG-005 native conditions intentionally lack their separate environment credentials in this isolated V1 run; the other five are existing AS2/order load, AS2/846 large-file and external 846 sample conditions. These are not passed tests. New V1 MySQL cases all executed. Latest core EDI/AS2 class results are in delegate-java-final.json and exact current skip reasons in delegation-review/conclusions.json; prior final-summary.json remains historical.

Review gate: **local official Delegation Mode completed** using installed `ocr v1.12.13 (fabbdb29)`. OCR selected workspace changes and resolved rules; Codex performed the actual per-file semantic review. The baseline is HEAD `a6a9b72bcc585dcd374a27ec2968979afbe77b2c`, containing Phase 0–5; tracked changes are compared with HEAD and untracked source is read in full. No range-only comparison or staging was used. `preview-scope.stdout` identifies 15 implementation files after excluding generated evidence; all 15 were reviewed. The six default-excluded tests and four Markdown documents also received explicit `delegate rule` matching and host review: **25/25 substantive files covered, 21 code/config/test/script files plus four documents; zero reviewable files skipped**. Generated evidence is excluded from semantic code scope and separately inventoried/hashed. Matching rules alone is not a semantic pass.

Three reproduced findings were closed: **High/P1** resolved Bearer Secret echo under arbitrary JSON keys/values could enter evidence/output; **High/P1** delayed worker callbacks could attach old evidence to a newer RUNNING Attempt; **Medium/P2** synchronous Secret resolution escaped the total HTTP budget. Fixes redact resolved secret text in audit/output, bind audit callbacks to the original Attempt and rely on exact-number CAS, and include secret/mapping/audit/network work in the bounded worker deadline with cancellation checks before dispatch. Red tests failed exactly three assertions; fix-targeted 25 tests passed; final whole Java regression passed. Additional coverage verifies blocked redirects and private/reserved destinations, header injection rejection, 202/undeclared-error uncertainty, and tampered signed MDN after receiver commit with retained raw evidence and no resend. File locations, trigger/impact/severity/minimal fix, before/after hashes, coverage and actual re-review conclusions are in `evidence/generic-workflow-v1/delegation-review/review.md` and `conclusions.json`. No known unclosed High/Critical finding remains in this admitted scope.

Historical correction: prior `ocr-external-blocked.json`, `phase10-host-review.json` and `final-summary.json` remain immutable historical evidence. Their external-review prerequisite is superseded by this authorized local Delegation Mode result. The official [Delegation Mode documentation](https://github.com/alibaba/open-code-review/blob/main/pages/src/content/docs/en/integrations/delegate.md) specifies host-model review without an OCR LLM endpoint. No `ocr review`, external OCR service, third-party LLM API or external source/Diff transfer was used in this review.

Reproduction: use Java 17 and private dedicated native MySQL environment. `scripts/generic-workflow-v1-evidence.py <label> mvn ...` records command, UTC bounds, log, exit code and sanitized fresh XML. The private environment file used in this session is `/tmp/generic-edi-v1-mysql/env.json` (credentials not checked in). Required test variables: GW_V1_MYSQL_URL, GW_V1_MYSQL_USER, GW_V1_MYSQL_PASSWORD, GW_V1_MYSQL_ISOLATED and GW_V1_MYSQL_SERVER_UUID. Canonical URL is jdbc:mysql://127.0.0.1:13316/gw_v1_test; all native tests require exact 8.0.32 and ownership/grant guards. Latest actual command is in delegate-java-final.json. Independent frontend command records are provided alongside it.

Before rollout: separate migration/runtime principals and trigger permissions; validate target binlog/replication and storage durability/backup/capacity; define versioned secret-provider lifecycle and administrative reconciliation audit identity; agree HTTP key retention/rejection/commit semantics and AS2 duplicate/MDN/997/partner IG contracts; separately authorize partner staging/deployment work. V1 development runtime stays off by default, limited to the dedicated local schema and trusted registry. Nothing was committed, pushed, merged or applied to production during this V1 task.

Design details: `generic-edi-reliability-design.md` and `generic-edi-connector-design.md`.

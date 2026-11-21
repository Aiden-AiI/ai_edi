# 通用 EDI 工作流实施进度

日期：2026-10-10（Asia/Shanghai）。基线 b1a373de9b64b4fcfae8fe25f17a5613bc856a43。
工作区：`/Users/xuling/.codex/worktrees/generic-edi-workflow/ai-edi`；原工作区不合并、不 push、不修改生产配置或数据库。

## Phase 0–5 历史结论

**已证明配置接入 810 的隔离测试闭环；完整生产目标尚未完成。** 没有新增 Invoice810Service、Invoice810Mapper 或专属 810 任务表；生产 850/855/856/846 未迁移。

Phase 0：完成源码调查、能力矩阵、节点复用、时序、模型、安全边界、测试策略。现有引擎为 B/C 能力，专用适配器与单链模型。
Phase 1：完成不可变模型、注册表、DAG 防环、拓扑顺序、条件分支和合并、错误传播、revision 绑定。6 项内核测试通过。
Phase 2：完成本验证所需的 Mapping DSL、JSON 校验子集、精确 Schema Revision、X12 测试结构、StAEDI 生成/解析/验证。并不覆盖完整 JSON Schema、X12 composite/qualifier dispatch 和伙伴 IG。
Phase 3：**部分完成**。独立默认关闭 admin/Webhook 测试入口、受控 Mock connector、artifact 与节点证据、单实例文件存储、幂等和中断不确定分类完成。真实 HTTP/AS2、secret references、SQL owner/lease/CAS 与恢复端口未接入。禁止把此部分称生产执行框架。
Phase 4：完成现有 React 工程内的最小通用设计器：节点库按钮/拖入、XYFlow 拖动/连线、属性与 JSON Mapping/Schema 配置、保存/校验/发布/停用、发布版本测试、历史与节点输入输出、原始 X12 制品。配置表单仍为高级 JSON 编辑器，非完整可视化字段映射产品。
Phase 5：完成 **810 + Mock** 闭环；多行、金额、税费、自建测试 Schema、真实 StAEDI、Mock SUCCESS/FAILED/UNCONFIRMED。不声明符合 CarParts、Turn5 或其他伙伴合同。

## 实际源码

- `ai-edi-domain/src/main/java/com/yt/ai/domain/genericworkflow/`：WorkflowModel、WorkflowEngine、NodeHandler、SchemaRegistry、MappingEngine、JsonRules、EdiSchema、BuiltinNodes、ArtifactStore。
- `ai-edi-app/src/main/java/com/yt/ai/genericworkflow/`：测试文件 store、生命周期 service、配置、Controller、请求体限制。
- `ai-edi-app/src/main/resources/generic-workflow/`：4 个 invoice JSON schema/transaction schema/workflow/sample 配置。
- 新增 domain/app 测试与 QA server；`scripts/generic-workflow-qa.sh`。
- `frontend/ai-edi-frontend/apps/web/src/pages/Workflow/GenericWorkflowDesigner.tsx`、`src/services/genericWorkflows.ts`、`tests/generic-workflow.test.tsx`；WorkflowPage 只添加隔离入口。
- `docs/architecture/sql/generic-workflow-proposed.sql`：通用表迁移草案，**没有执行或接入初始化**。
- 3 个设计文件、本进度、验收报告与 evidence；更新 frontend-migration 功能清单。

完整文件清单、SHA256、base HEAD 和包含未跟踪文件的 patch 见 `evidence/generic-workflow/source-manifest.json` 与 `implementation.patch`。

## 测试与复审

- 最终 Java 全模块：728 项，684 通过、0 失败/错误、44 条件跳过，Maven exit 0。新模块 25 项全部通过。原生 MySQL 共 29 条、AS2 wire 默认 12 条、负载/大文件 3 条按原条件跳过；逐项原因在 java-verified-summary.json。
- AS2 localhost wire 补验：21 项，19 通过、0 失败/错误、2 负载/大文件条件跳过，exit 0；未使用真实伙伴端点。
- 前端 typecheck / build / lint 均 exit 0；39 个测试文件、113 项全部通过。
- 真实本机浏览器：保存→校验→发布 r1→运行六节点 SUCCESS→查看生成 339 字节 810；375/1440/1920px 无横向溢出且 6 个节点可见。截图、执行 JSON、原始 EDI 均保存。
- OpenCodeReview CLI delegate 获取 29 个代码/配置/测试/脚本文件的官方规则，exit 0；宿主按规则增量复审，问题及修复记录在 ocr-host-review.json。不是 OCR 自主 LLM 或独立子代理报告；测试默认被 preview 排除但显式取规则并人工审查。

## 失败记录与限制

初始 Maven 实际 JDK26，引起既有 Lombok 编译错误；使用 Java17后重跑。Phase1 缺实现的真实编译红基线保留，6 项绿测试通过。Phase2 初次测试文本块编译错误、3 项日期生成行为失败均保留，修复后通过。

前端首次共享依赖检查缺少子 workspace 包，随后隔离 npm ci --offline 完成；错误选择器与缺失 toHaveValue matcher 的失败日志保留。最终全部通过。

QA harness 首轮被正式扫描，最终 java-final 出现 19 项上下文错误。第一次修复又因配置类与 @TestConfiguration 同名产生编译失败；java-accepted 拷贝的 XML 是旧报告，summary 明确标记 STALE，不作为测试验收。最终 java-verified 完整执行通过；as2-wire-verified 为有效补验，旧 as2-local-wire 编译失败不作为协议验收。

SQL 专项文件、旧租约与 OutboundSendPolicy 没有修改。原生 MySQL8 夹具未提供，Docker daemon 未运行；mysql-environment exit1 保存。没有用 H2 证明新增 DDL。已存在整改 issue 状态保持原状。

## Phase 0–5 历史下一阶段与风险

1. 提供隔离 MySQL8 后验证新迁移、不可变 revision、幂等插入及 owner/CAS/lease 中断恢复，再确定复用当前任务持久化的具体端口；当前文件 store 只有单实例 lock + 原子 rename，未实现 fsync、容量治理与分布式 claim。
2. 获得目标伙伴 IG 与控制号/MDN/997 合同后，接入既有受控 AS2 适配器。生产 HTTP connector 的白名单/Secret/SSRF/超时/审计需独立验证；本轮不提供任意 URL 网络请求。
3. 完整标准/伙伴 Schema、复合元素契约与 qualifier 选择、金额/税费重算校验、完整 UI 字段映射、input/output schema 面板、调度/AS2 入站 dispatch。
4. 安全自动重试、WAITING_EXTERNAL 恢复、人工对账动作未实现。当前 UNCONFIRMED 只保留证据并禁止自动重跑。
5. Phase2/3 并非全部按严格先失败测试再实现；本轮主要是行为保护与迭代复现，Phase1 为真实红绿基线，不能声称完成整个任务的严格 TDD 门槛。

任何正式交易集切换、部署与生产级验收均不在本轮已完成范围。

## V1 Phase 6-10 final record (2026-10-10)

Current Phase 6–10 development status: **DEV_VERIFIED in the isolated single-instance TEST scope**, following final cumulative local OpenCodeReview Delegation semantic review and latest regression. This supersedes the historical BLOCKED_EXTERNAL_OCR prerequisite; official Delegation needs no external LLM endpoint. Production/partner/multi-instance gates remain separate.

- Phase 6: native MySQL 8.0.32, real JDBC Repository, eight additive gw_v1_* tables, immutable revision/schema triggers, CAS, rollback, unique/idempotency enforcement, restart reads, and upgrade preserving all 20 actual old baseline tables and an existing task row. Repository suite 10/10 passes. SQL/Repository lives in infrastructure DAO/resources, exposed through a domain port. The earlier SQL draft, MIG-005, existing Mappers and task ownership code are unchanged.
- Phase 7: real controlled HTTP Connector, frozen version/fingerprint, fixed origins, path and Mapping DSL, versioned Secret References, bounded connect/read/total budgets, redacted audit, contracted business rejection and 202 waiting. HTTP suite 13/13 passes, including continuous chunked reads proving total budget. Native runtime test verifies durable callback audit from a worker thread. No arbitrary URL, proxy or redirect support.
- Phase 8: real local AS2 Connector reusing existing phase2 channel, stable Message-ID, frozen identities/versions/certificates/algorithms, durable request and raw MDN references, validated signed MIC/MDN. New AS2 suite 7/7 passes; includes complete configured six-node 810/MySQL/AS2 loop, lost/negative MDN, key drift and X12 version drift. Existing send/sendFile behavior is preserved. No production peer access.
- Phase 9: database authority, immutable revision binding, durable node Attempts/checkpoints, artifact fsync and atomic publish, exclusive root lock, bounded explicit safe retries, crash classification and manual reconciliation. Recovery suite 9/9 and native API suite 4/4 pass. Actual child JVM halt at pure computation resumes safely; real remote HTTP commit then halt becomes UNCONFIRMED without resend. Confirmed successful results are reused. Recovery never claims UNCONFIRMED/WAITING_EXTERNAL by lease expiry.
- Phase 10: final complete Maven run 771 tests: **737 passed, 34 conditional skips, 0 failures/errors**, exit 0. All **43 new V1 tests passed**, including **30 native MySQL tests**. Existing 810/DAG/Mapping/API and 850/855/856/846/997/AS2/architecture regressions included. Frontend **113 passed**, typecheck/build/lint exit 0. The 34 skips are 29 existing SQL-specialist native tests whose separate credentials were not supplied, plus 5 existing load/large-file/external-sample conditions. Every latest-run skip is enumerated in delegation-review/conclusions.json; prior final-summary.json remains historical.

Evidence: `evidence/generic-workflow-v1/delegate-java-final.*`, sanitized Surefire XML, frontend command logs/exit codes, per-Phase patches/manifests, original/worktree hashes, OCR rules/host review and final isolation report. Commands include actual native Repository calls, not SQL-script-only or H2 substitutions.

Failures retained: initial missing REFERENCES privilege; binlog-trigger privilege restriction; AS2 test compilation type; first pure-crash test index; first full regression's persistence-layer architecture violation and AUTO_INCREMENT fixture baseline mismatch. Fixes preserve original architecture/assertions; final reruns pass. The temporary MySQL alone used skip-log-bin instead of granting global SUPER. Deployment binlog/replication and migration principal permissions remain unverified.

Final source: domain WorkflowRepository/CanonicalJson and engine checkpoint overload; infrastructure JDBC DAO and explicit v1.sql; app V1 connectors/artifacts/runner/composition/admin API/body limit; six new test files including real crash process. V1 private DataSource is not exposed as a Spring bean. Default feature flags and legacy formal processing chains remain unchanged. Existing React editor still targets the earlier Mock TEST_ONLY API.

Next dependencies: separately validate deployment principals/binlog/filesystem/backup/capacity and partner HTTP idempotency/AS2/997 contracts. R013 multi-instance ownership is explicitly deferred. No new commit, push, reset, cleanup of user changes or automatic merge occurred.


Local Delegation re-review: installed OCR 1.12.13 preview/rule exits 0; all 15 previewed implementation files plus six tests and four documents were semantically reviewed by Codex against HEAD a6a9b72 (untracked included). Two High and one Medium findings were reproduced, fixed, tested and re-reviewed. Audit binds exact Attempt before dispatch; secret-value echoes are redacted; the HTTP deadline includes provider/mapping/audit work and prevents late dispatch after preparation cancellation. Red run 19 tests/3 failures; focused green 25/25; final 771/737/34, zero failures/errors. New red/green commands, raw OCR outputs, per-file coverage and before/final/repair Diff SHA-256 are under `evidence/generic-workflow-v1/delegation-review/`. Historical external-block records are retained and superseded, not represented as external review results. Frontend source unchanged; preceding 113-test/build/lint/typecheck evidence reused. No external source transfer, commit, push, merge or original-workspace change.

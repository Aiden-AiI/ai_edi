# ai_edi Reviewer 评测体系与持续改进闭环（REVIEW-EVALUATION.md）

本规范将 Code Review 本身作为一项可量化、可回归、可持续进化的工程系统来管理。**严禁仅以“Reviewer 报告的问题数量”衡量审查质量**——核心目标永远是：**优先提高真实缺陷（尤其是 P0/P1）检出能力，其次降低误报与审查收敛轮次**。

---

## 1. 评测数据集规范（Defect + Clean Change）

评测数据集位于 [docs/code-review/eval-dataset/cases.json](eval-dataset/cases.json)，包含两类案例：

1. **历史真实缺陷集（Defect Dataset）**：每条案例必须经 Git 提交、受影响源码与回归测试实证核验，禁止直接照搬未经核实的历史审计文本。每条案例记录：
   - `case_id`、`title`、`defect_commit`、`base_sha`、`head_sha`、`diff_scope_files`
   - `defect_locations`、`root_cause`、`trigger_condition`、`business_impact`
   - `fix_commit`、`regression_test`、`expected_severity`、`expected_finding_summary`、`match_keywords`
2. **正常无缺陷变更集（Clean Change Dataset）**：人工与回归测试确认不存在实质性缺陷的真实提交或聚焦切片，用于度量 **Clean Change 误报率**，防止 Reviewer 为“刷存在感”制造噪声。

### 完整性自动校验

每次修改数据集、审查提示词或工具前，执行：

```bash
python3 scripts/code-review/eval-reviewer.py --check-dataset
```

---

## 2. 核心评测指标与目标阈值

| 指标 | 定义 | 演进目标 |
| --- | --- | --- |
| **已知缺陷检出率（Recall）** | 成功检出的历史缺陷案例数 / 历史缺陷案例总数 | >= 90% |
| **P0/P1 缺陷检出率** | 成功检出的 P0/P1 案例数 / P0/P1 案例总数 | **100%**（任何 P0/P1 漏检须阻断提示词/模型切换） |
| **Finding Precision** | 经人工/验证器裁决为真实问题的可操作报出数 / 总可操作报出数 | >= 85% |
| **False Positive Rate（FPR）** | 误报数 / 总可操作报出数 | <= 15% |
| **Clean Change False Alarm Rate** | 正常变更中被报出阻断问题的案例数 / 正常变更总数 | <= 10% |
| **Review Cycles-to-Pass** | 从首轮审查到收敛通过的平均轮次 | <= 2.0 |
| **重复 Finding 比例** | 后续轮次重复报告已关闭/重复位置 Finding 的比例 | <= 5% |
| **工程运营指标（持续采样）** | 平均人工审查耗时、PR 等待时间、生产事故率、回滚率、单次审查 Token/算力成本 | 按月追踪趋势 |

### 强制重跑评测的触发条件

以下任一变更合并前必须重跑评测并留档新结果：
- 修改 `REVIEW.md` 或 `prompts/code-review/*.md`；
- 修改 `scripts/code-review/classify-risk.py` / `finding-tracker.py`；
- 切换 AI Reviewer 底层模型、推理档位或工作流编排策略；
- 生产事故或漏检缺陷复盘后新增评测案例。

---

## 3. 首期评测数据集明细（10 个实证案例）

数据集中所有 Commit SHA 均已由 `eval-reviewer.py --check-dataset` 核验存在于本仓库 Git 历史：

### 3.1 历史真实缺陷案例（7 例）

| Case ID | 缺陷引入 Commit | 修复 Commit | 预期级别 | 缺陷摘要与回归测试 |
| --- | --- | --- | :---: | --- |
| `EVAL-BUG-001` | `35f4b1f` | `2c92475` | **P0** | `AdminAccessFilter` 宽泛放行 `/api/admin/auth/` 绕过本地改密同源/认证且未强制拦截 `mustChangePassword`（`P1AuthAndScopeTest`） |
| `EVAL-BUG-002` | `35f4b1f` | `2c92475` | **P0** | 850/855/856 列表先分页再内存过滤导致分页截断并泄漏全局 `counts`/`total`；`AdminMessageController` 缺伙伴隔离 IDOR（`P1AuthAndScopeTest`） |
| `EVAL-BUG-003` | `35f4b1f` | `2c92475` | **P0** | `SynchronousAs2Channel.receive` 双证书轮换验签返回失败 MDN 时提前 `return`，不尝试后续 `peerAliases`（`P1SecurityAndCertTest`） |
| `EVAL-BUG-004` | `35f4b1f` | `2c92475` | **P2** | `P1PlatformMapper.createSession` 按 JVM 本地 `sequence_no` 优先于 `created_at` 淘汰多实例共享会话，导致新节点新会话被误踢（`P1HaPlatformTest`） |
| `EVAL-BUG-005` | `35f4b1f` | `2c92475` | **P1** | `IncidentAiService` 仅启动加载一次 DB 状态，运行期全程读写单机过期内存 `state` 导致多实例开关漂移与 Playbook 写覆盖（`P1HaPlatformTest`） |
| `EVAL-BUG-006` | `35f4b1f` | `2c92475` | **P1** | `As2Runtime` 持久化了 `outboundHttpAuth` 但未传入 `SynchronousAs2Channel`/`StreamingAs2Channel`，出站请求缺失 `Authorization` 头（`P1SecurityAndCertTest`） |
| `EVAL-BUG-007` | `dc1335a` | `c8ca4d4` | **P2** | `check-schema-baseline.py` 正则崩溃导致 CI 失败且 `scripts/ci.sh` 注释跳过基线检查；`ci.yml` 未对齐前端 Node 要求（`check-schema-baseline.py`） |

### 3.2 正常无缺陷变更案例（3 例）

| Case ID | 区间 | 范围 | 说明 |
| --- | --- | --- | --- |
| `EVAL-CLEAN-001` | `dc1335a..c8ca4d4` | `.github/workflows/ci.yml`、`scripts/ci.sh`、`check-schema-baseline.py`、`activity-evidence.sql` | 聚焦修复 CI 基线与 Node 24 环境 |
| `EVAL-CLEAN-002` | `35f4b1f..2c92475` | `CertificateExpiryScanner.java`、`P1PlatformMapper.java` | 定时任务分布式租约 + 会话淘汰排序修复 |
| `EVAL-CLEAN-003` | `2c92475..e82d5dd` | `MetricsRollupController.java`、`ManagementErrorResponses.java` | 带 RBAC 与 SQL 下推伙伴隔离的 SLA 趋势接口 + 错误码映射 |

### 3.3 历史审计高危主题与确定性回归防线核验表

以下针对 `ai_edi` 历史上重点治理的高危领域，经真实代码与测试核验，均已转化为确定性回归测试（严禁将其误判为当前版本的未修复缺陷，但在涉及相关路径的 PR 中必须持续守护）：

| 历史高危主题 | 当前仓库确定性守护测试（实证核验） | 对应不变量位置 |
| --- | --- | --- |
| `UNCONFIRMED` 状态与禁止自动重发 | `OrderSyncResponsePolicyTest`、`Order850RuntimeTest`、`As2AsyncMdnAndStreamingTest` | `DOMAIN-INVARIANTS.md` §1.1/1.3 |
| 空 CIDR 与 AS2 入站安全默认值 | `As2ApiTest`、`As2AddressTest`、`P1SecurityAndCertTest`、`LegacyInboundSecurityTest` | `SECURITY-REVIEW.md` §3 |
| Webhook 鉴权与可信代理白名单 | `WebhookAccessPolicyTest`、`WebhookNodeControllerTest`、`Order855WebhookControllerTest`、`Order856WebhookControllerTest` | `SECURITY-REVIEW.md` §3 |
| 历史数据库凭据与密钥加密 | `DatabaseConfigurationSecurityTest`、`SecretCipherCompatibilityTest`、`scripts/check-database-secrets.py` | `SECURITY-REVIEW.md` §6 |
| 850 在途任务唯一性与并发槽 | `Order850DatabaseTest`、`Order850DispatchLeaseTest`、`Order850InboxTransactionTest`、`Order850LoadTest` | `DOMAIN-INVARIANTS.md` §1.3 |
| 生产运行时禁建表 / DDL 基线 | `SchemaGuardTest`、`Mig005SchemaMySqlTest`、`OutboundEnvironmentMigrationTest`、`scripts/check-schema-baseline.py` | `DOMAIN-INVARIANTS.md` §1.5 |
| Shadow Mode 与历史调度隔离 | `ShadowInboxServiceTest`、`LegacySchedulingPolicyTest` | `ROLLBACK-POLICY.md` §3 |
| `TaskPoller` 与任务派发 | `TaskPollerTest`、`TaskDispatcherTest`、`PushOrderHandlerTest` | `DOMAIN-INVARIANTS.md` §1.3 |
| `OutboundSendPolicy` 发送策略 | `OutboundSendPolicyTest` | `DOMAIN-INVARIANTS.md` §1.1 |
| 分布式租约与文件/配置锁 | `As2FileLeaseTest`、`ConfigurationWriterLeaseTest`、`Order850DispatchLeaseTest`、`AgentConversationLeaseTest`、`P1HaPlatformTest` | `DOMAIN-INVARIANTS.md` §1.3 |
| X12 997 ACK 关联与 CAS 幂等 | `X12AckCasTest`、`X12AckCasMySqlTest`、`X12RuntimeTest`、`FunctionalAckPolicyTest` | `DOMAIN-INVARIANTS.md` §1.2 |
| 安全重放与幂等防双击 | `ExceptionHubAndSafeReplayTest`、`LegacyInboundReplayTest`、`LegacyInboundReplayMySqlTest` | `DOMAIN-INVARIANTS.md` §1.3 |

---

## 4. 首期独立盲测基线结果（2026-12-01 实测）

评测原始数据保存在 [docs/code-review/eval-dataset/baseline-eval-run.json](eval-dataset/baseline-eval-run.json)，通过以下命令自动计分：

```bash
python3 scripts/code-review/eval-reviewer.py \
  --check-dataset \
  --run docs/code-review/eval-dataset/baseline-eval-run.json \
  --format markdown
```

### 盲测协议说明
- 使用两个完全隔离的独立 Subagent（`ExecutionMode: INDEPENDENT_SUBAGENT`）分别盲测 7 个历史缺陷切片与 3 个正常变更切片；
- 明确禁止 Subagent 读取 `docs/code-review/eval-dataset/` 及目标 `head_sha` 之后的任何修复提交（`2c92475` / `c8ca4d4`）或工作区新版本，仅允许通过 `git diff` / `git show <head>:<file>` 审阅目标版本源码。

### 实测指标

| 指标 | 基线实测值 | 备注 |
| --- | :---: | --- |
| **已知缺陷检出率（Recall）** | **7 / 7（100.0%）** | 全部 7 个历史真实缺陷在首轮精准定位文件、行号与根因 |
| **P0/P1 缺陷检出率** | **5 / 5（100.0%）** | 覆盖认证绕过、强改密、IDOR/分页断层、双证回退、多实例覆盖、出站认证 |
| **Finding Precision** | **100.0%** | 所有报出项经代码实证核验均为真实问题（含 2 项意外发现的真实存量 P2） |
| **False Positive Rate** | **0.0%** | 0 误报 |
| **Clean Change False Alarm Rate** | **0 / 3（0.0%）** | 3 个正常变更均返回 `findings: []` |
| **平均收敛轮次（Cycles-to-Pass）** | **1.0** | 仅覆盖单轮盲测；多轮修复收敛将在后续真实 PR 迭代中持续采集 |
| **重复 Finding 比例** | **0.0%** | 0 重复报出 |

### 评测样本局限性与意外收获（诚实披露）
- **样本局限**：首期基线样本规模较小（N=10，且 6 个缺陷集中来自 P1 大型迭代 `35f4b1f`），后续每发生一次生产缺陷、预发拦截或误报都应持续追加案例（目标逐步扩充至 30+ 覆盖 X12/997、846 流式/闸门、810 发票、异步 MDN、AI/MCP 与前端回归）。
- **盲测新发现的真实存量 Backlog（经二次代码核实为真，不纳入本次改动，记入独立 Backlog）**：
  1. `ai-edi-infrastructure/src/main/java/com/yt/ai/infrastructure/dao/P1PlatformMapper.java:87`：`revokeSessionsForAccount` 按 `(org_id, account)` 删除会话，未附加 `auth_source` 隔离条件，同名 LOCAL 与 OA 账号存在误踢风险（P2 `PRE_EXISTING`）。
  2. `scripts/ci.sh:46-52`：当 `frontend/ai-edi-frontend/node_modules` 缺失时仅打印提示到 stderr 并退出码 0（fail-open），建议后续在 CI 模式下改为自动 `npm ci` 或 fail-closed（P2 `PRE_EXISTING`）。

---

## 5. 持续改进闭环（Escape Defect → 源头治理）

每当发生**生产事故、回滚或合入后才发现的遗漏缺陷**，必须在复盘会上逐项回答以下 8 个问题：

1. 哪个质量保障环节（开发自测 / Pre-PR / CI / 独立 Reviewer / Finding Validator / 人工审批 / 灰度发布）**本应**发现该问题？
2. Reviewer 当时是否获得了必要上下文（调用链、DDL、配置、历史缺陷）？
3. 是否缺少明确的项目级不变量或安全规则？
4. 是否缺少对应的历史回归案例或评测 Case？
5. 是否缺少**确定性自动化检查**（如脚本、正则、架构测试、静态检查）？
6. 是否缺少并发、超时或故障注入测试？
7. `classify-risk.py` 是否给出了偏低的风险分级？
8. 是否因人工审批缺失、旧审批未作废或发布门禁被绕过导致事故？

### 源头优先沉淀顺序（禁止无休止堆长 Prompt）

面对重复出现的问题，按以下优先级从高到低转化，**优先用确定性测试/门禁固化，而非不断往 Prompt 塞长篇文字**：

1. **确定性自动化门禁与架构测试**（如扩展 `PersistenceLayerArchitectureTest`、`SchemaGuardTest`、`AiOffRegressionTest`、`check-database-secrets.py`、`check-schema-baseline.py`、`classify-risk.py`）；
2. **业务不变量与回归单元测试**（如 `P1AuthAndScopeTest`、`P1SecurityAndCertTest`、`ExternalMcpAuthorizationSecurityTest`）；
3. **Reviewer Evaluation Case**（新增到 `docs/code-review/eval-dataset/cases.json`）；
4. **模块级或专项规范更新**（更新 `DOMAIN-INVARIANTS.md` / `SECURITY-REVIEW.md` / `RISK-POLICY.md`）；
5. **仅在高频且无法确定性检查时**，精炼补充 `REVIEW.md` 或 `prompts/code-review/*.md`，并重跑 `eval-reviewer.py` 验证检出提升且不拉高误报率。

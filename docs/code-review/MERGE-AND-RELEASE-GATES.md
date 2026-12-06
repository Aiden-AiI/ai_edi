# ai_edi 合并与发布门禁规范（MERGE-AND-RELEASE-GATES.md）

本规范定义 `ai_edi` 在 GitHub（当前远程 `origin`）及 Gitee Go 镜像流水线下的自动化门禁、审批策略、合并结果验证及按 R1–R4 风险分级的发布策略。

---

## 1. 平台能力现状与复用策略

当前仓库已具备：
- 统一本地与 CI 门禁入口：[scripts/ci.sh](../../scripts/ci.sh)
- Java 分层回归入口：[scripts/test-java.sh](../../scripts/test-java.sh)（`functional` / `protocol` / `load`）
- 凭据与双份 DDL 基线检查：[scripts/check-database-secrets.py](../../scripts/check-database-secrets.py)、[scripts/check-schema-baseline.py](../../scripts/check-schema-baseline.py)
- 本地提交拦截：[scripts/git-pre-commit.sh](../../scripts/git-pre-commit.sh)
- GitHub Actions 工作流：[.github/workflows/ci.yml](../../.github/workflows/ci.yml)
- 敏感路径责任人：[.github/CODEOWNERS](../../.github/CODEOWNERS)
- 本体系新增自动化工具：`scripts/code-review/classify-risk.py`、`pre-pr-verify.py`、`finding-tracker.py`、`eval-reviewer.py`

> **原则**：Gitee Go 与 GitHub Actions 复用同一套 `scripts/` 命令，避免两套门禁漂移。

---

## 2. 合并门禁矩阵（按 R1–R4 风险分级）

| 门禁检查项 | 对应命令 / 机制 | R1 | R2 | R3 | R4 |
| --- | --- | :---: | :---: | :---: | :---: |
| **风险自动分级** | `python3 scripts/code-review/classify-risk.py` | 必跑 | 必跑 | 必跑 | 必跑 |
| **凭据与秘密扫描** | `python3 scripts/check-database-secrets.py` + 审查人工扫私钥/Token | 必跑 | 必跑 | 必跑 | 必跑 |
| **双份 DDL 基线与 SchemaGuard** | `python3 scripts/check-schema-baseline.py` + `SchemaGuardTest` / `Mig005SchemaMySqlTest` | 必跑 | 必跑 | 必跑 | 必跑 |
| **后端编译与功能单测** | `bash scripts/ci.sh`（JDK 17） | 必跑 | 必跑 | 必跑 | 必跑 |
| **架构与 AI-off 回归** | `PersistenceLayerArchitectureTest` + `AiOffRegressionTest` | 必跑 | 必跑 | 必跑 | 必跑 |
| **前端静态检查与单测** | `npm --prefix frontend/ai-edi-frontend run typecheck && lint && test` | 前端改动必跑 | 必跑 | 必跑 | 必跑 |
| **Code Review 工具自测** | `python3 scripts/code-review/test-code-review-tools.py` | 必跑 | 必跑 | 必跑 | 必跑 |
| **真实本地 AS2/X12 协议回归** | `./scripts/test-java.sh protocol` | 可选 | 按需 | **必跑** | **必跑** |
| **并发/负载压测** | `./scripts/test-java.sh load` | — | — | 并发/846/连接池改动必跑 | 高并发/AS2/队列改动必跑 |
| **数据库迁移隔离演练** | 本地隔离 MySQL 8 备份还原 + 重复幂等执行 SQL | — | — | DDL 改动必跑 | **DDL 改动必跑** |
| **独立 AI / 专项 Code Review** | 独立上下文审查 + Finding Validator + `finding-tracker.py` | 1 轮 | ≤3 轮 | ≤3 轮 + Validator | ≤3 轮 + Security + Validator |
| **Review Thread 全解决** | 所有确认 Finding 已修复验证或附证据关闭 | 必满足 | 必满足 | 必满足 | 必满足 |
| **强制人工审批（Code Owners）** | GitHub CODEOWNERS / Gitee 评审规则 | 1 Owner | 模块 Owner | Core Owner | **Core Owner + Security Owner** |

---

## 3. 分支保护与合并前硬规则

在目标主干分支（`main` 及生产发布分支）必须配置并长期保持以下保护规则：

1. **验证合并结果，而非仅验证孤立功能分支**：
   - GitHub Actions `pull_request` 事件默认检出临时合成提交 `refs/pull/<n>/merge`（即 PR 与目标分支合并后的代码结果），确保能够提前捕获合并冲突或跨 PR 语义冲突；
   - 开启 **Require branches to be up to date before merging**（或启用 GitHub **Merge Queue**）；
   - **Merge Queue 适用性结论**：当团队并发 PR 达到 >=3 个/天、或 CI 耗时 >10 分钟且频繁因滞后 `main` 重跑时，建议在 GitHub 开启 Merge Queue（配合 `merge_group` 触发器，批量验证合并队列结果）；在当前小团队中低频提交阶段，采用「`pull_request` 合成提交验证 + 合并前强制 rebase/update 至最新 `main`」即可获得等价安全性且零额外队列等待开销。
2. **新提交自动使旧审查失效（Dismiss Stale Approvals）**：
   - 开启 **Dismiss stale pull request approvals when new commits are pushed**；
   - 本地与 AI 审查同样遵循：`review_meta.head_sha` 必须等于当前待合并提交 SHA；任何新 Commit 必须触发对应风险等级的重新验证与增量复审。
3. **AI Reviewer 的 APPROVE 绝不替代人工审批**：
   - 严禁把机器人账号或 AI Review 工具加入必需 Code Owner 审批人白名单；
   - AI 审查用于缺陷检出与证据校验，最终生产合并责任由人类审批人承担。
4. **禁止绕过门禁强推或静默降级**：
   - 禁止 `git push --force` 到受保护分支；
   - 禁止通过 `-DskipTests`、注释测试或关闭 `check-schema-baseline.py` 换取绿灯。

---

## 4. 按风险等级的发布策略（Release Strategy）

发布过程禁止“一刀切全量上线”，按 R1–R4 匹配以下发布控制：

### 4.1 R1（Quick）
- 常规打包部署（`mvn package` 含前端静态资源），观察应用启动健康检查（`/api/admin/partners` 与前端静态资源 HTTP 200）。

### 4.2 R2（Standard）
- 正常窗口发布，遵循优雅停机（`server.shutdown=graceful`、`timeout-per-shutdown-phase: 65s`）；
- 发布后 15 分钟内巡检应用日志、`edi_exception_case`、前端关键页面及 Hikari 连接池状态。

### 4.3 R3（Deep）— 受控灰度发布
- **开关与隔离先行**：
  - 新单据/新工作流默认以**未发布草稿**、**接收关闭**、**自动发送关闭**或 **Shadow Mode**（`edi.shadow.enabled` / 伙伴 `TEST` 环境 `ISA15=T`）上线；
  - 通用工作流 V1 保持 Feature Flag 关闭，除非已完成专项验收。
- **单伙伴灰度（Partner Canary）**：先在测试工作区（知行之桥测试伙伴）或单个低流量伙伴验证完整链路（AS2 → MDN → X12 → MAP → 997/OMS），再逐步放开至其余分销商。
- **前向兼容发布顺序**：涉及新表/新字段时，必须遵守 **Expand → Deploy → Migrate → Contract**（详见 [ROLLBACK-POLICY.md](ROLLBACK-POLICY.md)），生产保持 `EDI_ORDER850_SCHEMA_INIT_ENABLED=false`、`EDI_ORDER850_SCHEMA_GUARD_ENABLED=true`，由 DBA 先完成 DDL 变更并校验后再启动新版本应用。

### 4.4 R4（Critical）— 最高级别变更窗口与发布后监控
- 必须在低流量维护窗口执行，发布前完成：
  1. 数据库与 `EDI_AS2_DATA_DIR` 一致性快照备份；
  2. 多实例配置核对（统一数据库、共享持久化卷、一致的 `EDI_AS2_KEYSTORE_PASSWORD` 与时钟同步）；
  3. 回滚与外部 EDI 业务补偿预案双人复核（见 [ROLLBACK-POLICY.md](ROLLBACK-POLICY.md)）。
- **证书与路由切换**：
  - 证书轮换必须采用**双证并存过渡期**（先追加新验证证书，确认双向收发成功后再退役旧证书）；
  - 伙伴切流通过我方代理层灰度切换，保留即时切回旧路由（如知行之桥）的能力。
- **发布后强制观察指标（至少 30–60 分钟 + 首个业务高峰）**：
  - AS2 入站成功率、验签/解密失败数、`503 Retry-After` 限流数、异步 MDN 超时数（`MDN_TIMEOUT`）；
  - 850 队列积压与最旧待处理时长、`UNCONFIRMED` 新增数（正常应为 0）；
  - 855/856/810/846 出站发送成功率、997 拒收/超时率、846 质量闸门拦截记录；
  - 管理接口 `403` 异常飙升（排除鉴权/伙伴范围误伤）、Hikari 借连接超时与堆内存/RSS 趋势。

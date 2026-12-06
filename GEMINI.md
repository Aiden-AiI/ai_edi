# ai-edi 项目开发与协作规范

本文件为 Gemini CLI 与 Google Antigravity 的项目级常驻上下文，保持精简；详细设计见下方索引文档。

## 1. 项目概况与技术栈

- **定位**：自研 AS2 + ANSI X12 EDI 平台，处理 850 / 855 / 856 / 846 / 810 / 997 报文。
- **后端**：Java 17（**必须锁定 JDK 17**，其他版本会导致 Mockito/ByteBuddy 插桩失败）、Spring Boot 3.4.3、MyBatis、MySQL 8、phase2-lib（AS2）、StAEDI（X12）、Spring AI。
- **前端**：`frontend/ai-edi-frontend/`（React + TypeScript + TurboRepo，Node >= 20.19），构建时由 Maven 复制进 Spring Boot 静态资源，与后端共用 `8091` 端口。

## 2. 架构与工程硬性红线

- **DDD 模块依赖方向**：`app → trigger / infrastructure`，`trigger → case → domain → types`，`infrastructure → domain`。禁止领域层依赖基础设施层或应用运行时。
- **持久化分层**：应用层编排用例，领域层定义 Repository 接口与状态规则，基础设施层实现，Mapper 统一管理 SQL。禁止在 Mapper 外写 SQL 或使用 `JdbcTemplate`，禁止在数据库事务内发起网络请求（详见 `docs/persistence-layering.md`）。
- **主流程确定性**：AS2 收发、X12 解析/生成、MAP 映射、控制号管理必须完全确定性执行，不依赖 AI；`AiOffRegressionTest` 必须持续通过。
- **大文件流式与数据最小化**：单份 846 库存文件可达 ~187MB，签名/加密/压缩/X12 读写/取数必须全程流式处理，禁止整份载入内存，禁止将整份原始报文或敏感明文传给大模型。
- **前端与仓库边界**：前端源码只改 `frontend/ai-edi-frontend/`，禁止修改 `ai-edi-app/target/classes/static/`；禁止在仓库根目录提交 `apps/`、`package.json`、`package-lock.json`、`AGENTS.md`（`scripts/git-pre-commit.sh` 会拦截）。
- **安全与配置**：严禁提交 `.env.local`、`data/as2/`、私钥或明文密码；Hikari 连接池配置必须放在 `spring.datasource.hikari` 下（不可写成 `spring.hikari`）。

## 3. 自动化 Quality Gate 强制触发与提交前验证

**强制工作流规则**：任何涉及代码、数据库迁移、运行配置、安全配置或实际业务行为的开发任务，**在宣布完成前必须执行 `edi-quality-gate`**（Pre-PR 自验证 → 独立 Code Review / Security Review → Finding 验证 → 必要修复与增量复审 → 质量门禁），不得仅凭编码完成或测试通过宣称完成。纯问答、只读研究、未产生实际代码变更的任务不触发完整质量保障流程。

- **自动风险分级**：`python3 scripts/code-review/classify-risk.py --base origin/main --head HEAD`
- **风险驱动 Pre-PR 验证**：`python3 scripts/code-review/pre-pr-verify.py --base origin/main --head HEAD`
- **技能驱动审查流水线**：触发总控 Skill `edi-quality-gate`（`.agents/skills/edi-*`，同步适配 `.claude/skills/` 与 `.agents/hooks.json` / `.claude/settings.json` `PreToolUse` + `Stop` 守卫）并配合 `scripts/code-review/quality-gate.py`（使用说明见 `docs/code-review/PIPELINE-GUIDE.md`）
- **统一快速门禁（必跑）**：`bash scripts/ci.sh`（含口令扫描、建表基线、JDK 17 后端单测、前端 typecheck/lint/test、`AiOffRegressionTest` 与 `PersistenceLayerArchitectureTest`）
- **核心协议回归（R3/R4 或 AS2 / X12 / 单据链路改动必跑）**：`./scripts/test-java.sh protocol`
- **前端专项验证**：`npm --prefix frontend/ai-edi-frontend run typecheck && npm --prefix frontend/ai-edi-frontend run lint && npm --prefix frontend/ai-edi-frontend run test`

## 4. 代码审查与文档索引

- **项目级审查总入口**：`REVIEW.md`（与 `CLAUDE.md` 保持红线一致）
- **Code Review 工程体系**：`docs/code-review/REVIEW-PROCESS.md`、`RISK-POLICY.md`、`DOMAIN-INVARIANTS.md`、`SECURITY-REVIEW.md`、`MERGE-AND-RELEASE-GATES.md`、`ROLLBACK-POLICY.md`、`REVIEW-EVALUATION.md`
- **可复用审查提示词**：`prompts/code-review/review.md`、`security-review.md`、`finding-validator.md`、`re-review.md`
- **项目总览与启动方式**：`README.md`
- **技术方案与接口契约**：`docs/design/tech-design.md`、`docs/design/ui-design.md`
- **持久化分层与并发恢复**：`docs/persistence-layering.md`
- **Java 测试门禁说明**：`docs/dev-ops/java-test-gates.md`
- **提示词管理与优化**：`docs/prompt-management.md`

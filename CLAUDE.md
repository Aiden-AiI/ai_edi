# CLAUDE.md — ai_edi 项目级协作与工程规范

本文件为 Claude Code 及兼容编码智能体的项目级常驻上下文，保持精简；详细规则与操作手册见下方索引。

> 说明：仓库根目录 `scripts/git-pre-commit.sh` 明确禁止提交根目录 `AGENTS.md`、`apps/`、`package.json`、`package-lock.json`；本文件与 [GEMINI.md](GEMINI.md)、[REVIEW.md](REVIEW.md) 共同作为项目级入口文档。

## 1. 项目概况与运行环境

- **定位**：自研 AS2 + ANSI X12 企业级 EDI 平台（替代知行之桥），核心处理 850 / 855 / 856 / 846 / 810 / 997 报文。
- **后端**：Java 17（**必须锁定 JDK 17**，高版本 JDK 会导致 Mockito/ByteBuddy 插桩失败）、Spring Boot 3.4.3、MyBatis + 专用 JDBC Mapper、MySQL 8（测试兼容 H2 `MODE=MySQL`）、phase2-lib（AS2）、StAEDI（X12）、Spring AI。
- **前端**：`frontend/ai-edi-frontend/`（React 19 + TypeScript + TurboRepo + Vitest 5，Node >= 20.19，CI 使用 Node 24），Maven 构建时打包进 `ai-edi-app` 静态资源，与后端共用 `8091` 端口。

## 2. 不可妥协的工程红线

1. **DDD 与持久化边界**：`app → trigger / infrastructure`，`trigger → case → domain → types`，`infrastructure → domain`。禁止在 `infrastructure/dao/` 之外写 SQL 或使用 `JdbcTemplate`；禁止领域层依赖基础设施或应用运行时；禁止在数据库事务内发起外部 HTTP / AS2 网络请求（详见 [持久化分层规范](docs/persistence-layering.md)）。
2. **主流程确定性**：AS2 收发、MDN、X12 解析/生成、MAP 映射、控制号、997、安全重放必须 100% 确定性执行，不依赖 AI；`AiOffRegressionTest` 与 `PersistenceLayerArchitectureTest` 必须持续通过。
3. **禁止自动重发 `UNCONFIRMED`**：外部 HTTP 推送或 AS2 发送在 commit 后响应不明、超时或租约过期时，必须落盘为 `UNCONFIRMED` 或 `MDN_TIMEOUT`，交由人工核对，严禁调度器自动重发。
4. **大文件流式与数据最小化**：846 库存文件可达 187MB–256MiB，签名/加密/压缩/解压/X12 读写必须全程流式并设置体积上限防解压炸弹；禁止把整份原始报文或未脱敏敏感字段传给大模型（须经 `AiGatewayService` 与 `DataGovernanceRedactor`）。
5. **双份 DDL 基线与只读启动门禁**：新增/修改表结构必须同步更新 `ai-edi-infrastructure/src/main/resources/db/*.sql`、`docs/dev-ops/mysql/sql/*.sql` 与 `SchemaGuard.java`，保持 MySQL 8 与 H2 双兼容并通过 `python3 scripts/check-schema-baseline.py`。
6. **安全与仓库边界**：严禁提交 `.env.local`、`data/as2/`、私钥或明文口令；Hikari 连接池配置必须写在 `spring.datasource.hikari` 下；前端只改 `frontend/ai-edi-frontend/`，禁止修改 `ai-edi-app/target/classes/static/`；管理接口写操作必须受 `AdminAccessFilter` + `RbacInterceptor` + `PartnerScopeFilter` 保护。

## 3. 自动化 Quality Gate 强制触发与提交前验证

**强制工作流规则**：任何涉及业务/测试代码、数据库迁移、运行配置、安全配置或实际业务行为的开发任务，**在宣布完成前必须执行 `edi-quality-gate` 完整流水线**（Pre-PR 自验证 → 独立 Code Review / Security Review → Finding 验证 → 必要修复与增量复审 → 质量门禁），严禁仅凭“编码完成”或“测试通过”即宣称完成。纯问答、只读研究、未产生实际代码变更的任务不触发完整质量保障流程。

- **自动风险分级**：`python3 scripts/code-review/classify-risk.py --base origin/main --head HEAD`
- **风险驱动 Pre-PR 验证**：`python3 scripts/code-review/pre-pr-verify.py --base origin/main --head HEAD`
- **质量门禁总控流水线**：`python3 scripts/code-review/quality-gate.py init --base origin/main --head HEAD`（配合 Skill `edi-quality-gate` 串联 `edi-pre-pr-verification` → `edi-code-review` / `edi-security-review` → `edi-finding-validator` → `edi-fix-findings` → `edi-incremental-review`）
- **统一快速门禁**：`bash scripts/ci.sh`
- **核心协议回归（R3/R4 或 AS2/X12/单据链路改动必跑）**：`./scripts/test-java.sh protocol`
- **独立审查**：使用与开发隔离的独立上下文，严格遵循 [REVIEW.md](REVIEW.md)、[.agents/skills/](.agents/skills/edi-quality-gate/SKILL.md)（Claude Code 同步映射在 `.claude/skills/` 与 `.claude/agents/`）、[PIPELINE-GUIDE.md](docs/code-review/PIPELINE-GUIDE.md) 及 [prompts/code-review/](prompts/code-review/review.md)。

## 4. 专项文档索引

- **代码审查总入口**：[REVIEW.md](REVIEW.md)
- **审查流程与独立性规范**：[docs/code-review/REVIEW-PROCESS.md](docs/code-review/REVIEW-PROCESS.md)
- **R1–R4 风险分级与敏感路径策略**：[docs/code-review/RISK-POLICY.md](docs/code-review/RISK-POLICY.md)
- **项目级失败条件与领域不变量**：[docs/code-review/DOMAIN-INVARIANTS.md](docs/code-review/DOMAIN-INVARIANTS.md)
- **安全与 AI/MCP 专项审查清单**：[docs/code-review/SECURITY-REVIEW.md](docs/code-review/SECURITY-REVIEW.md)
- **合并与发布门禁**：[docs/code-review/MERGE-AND-RELEASE-GATES.md](docs/code-review/MERGE-AND-RELEASE-GATES.md)
- **回滚与外部 EDI 业务补偿策略**：[docs/code-review/ROLLBACK-POLICY.md](docs/code-review/ROLLBACK-POLICY.md)
- **Reviewer 评测体系与持续改进**：[docs/code-review/REVIEW-EVALUATION.md](docs/code-review/REVIEW-EVALUATION.md)
- **架构与运维参考**：[README.md](README.md)、[docs/persistence-layering.md](docs/persistence-layering.md)、[docs/dev-ops/java-test-gates.md](docs/dev-ops/java-test-gates.md)、[docs/dev-ops/order850-concurrency.md](docs/dev-ops/order850-concurrency.md)

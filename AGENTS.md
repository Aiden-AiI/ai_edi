# AI EDI Platform Agent Rules

Spring Boot 3.4.3 + Java 17 + MyBatis + AS2 (phase2-lib) + X12 (StAEDI) + Spring AI + React 19 企业级 EDI 平台。

本文件是跨工具 Agent 入口，只放长期有效、代码里不容易直接推断、猜错会影响结果的规则。更细的目录规则放在 `.claude/rules/`，多步骤专项操作指南放在 `.agents/skills/`，按需读取。

## Tech Stack

- Backend: Spring Boot 3.4.3 / **Java 17（强制锁定）** / Maven 多模块（DDD 7 模块）
- Database: MySQL 8（dev/prod，连接池 `spring.datasource.hikari`）+ H2（单测/协议测试）/ MyBatis 3.0.4 + 专用 JDBC Mapper
- EDI Core: `phase2-lib` 6.2.0（AS2 收发与加密签名）+ `StAEDI` 1.26.3（X12 流式解析与生成）
- AI: Spring AI 1.0.0（OpenAI 兼容接口）+ `PromptCatalog` + ReAct Agent / MCP 工具
- Frontend: React 19 / TypeScript / Vite 8 / TailwindCSS 4 / Turborepo / Vitest，源码在 `frontend/ai-edi-frontend/`

## Commands

```bash
# 锁定 JDK 17（机器默认高版本 JDK 会导致 Mockito/ByteBuddy 失败）
export JAVA_HOME=$(/usr/libexec/java_home -v 17)

# 统一门禁（口令扫描 + 建表基线检查 + 后端单测 + 前端 typecheck/lint/test）
bash scripts/ci.sh
bash scripts/ci.sh --wire

# Java 分级回归（functional / protocol / load，离线可加 MAVEN_OFFLINE=true）
./scripts/test-java.sh functional
./scripts/test-java.sh protocol

# 一键构建前后端并启动（前后端共用 8091 端口）
bash scripts/dev.sh
bash scripts/dev.sh restart
bash scripts/dev.sh status
bash scripts/dev.sh stop
```

```bash
# 前端独立开发与验证（目录固定在 frontend/ai-edi-frontend）
cd frontend/ai-edi-frontend
npm run typecheck
npm run lint
npm run test
npm run build
```

## Project Structure

- `ai-edi-types/`: 公共常量、枚举（`ResponseCode`、`OrderJobState`、`EdiEnum`）、异常（`AppException`）、分页游标。
- `ai-edi-api/`: 对外 DTO（`XxxDTO` / `XxxView` / `XxxRequest`）与统一响应 `Response<T>` / `ResponsePage<T>`。
- `ai-edi-domain/`: 领域模型、状态规则（如 `AiTaskRecoveryPolicy`、`OrderReviewPolicy`）、领域服务与仓储接口（`I*Repository`）。
- `ai-edi-case/`: 应用编排层，串联多个领域完成业务用例。
- `ai-edi-infrastructure/`: 持久化实现（`adapter/repository`、`dao/` MyBatis/JDBC Mapper）、建表资源（`resources/db/*.sql`）、安全、存储与外部传输网关。
- `ai-edi-trigger/`: 触发层（HTTP Controller、定时 Job）。
- `ai-edi-app/`: 启动入口（`com.yt.ai.Application`）、配置类、YAML、`resources/prompts/`、`resources/agent-skills/` 以及 AS2/工作流/单据运行时装配与集成测试。
- `frontend/ai-edi-frontend/`: 唯一前端源码入口（`apps/web` 业务页面，`packages/ui` 共享组件）；Maven 打包时自动打入 JAR 的 `static/`。
- `docs/dev-ops/mysql/sql/`: 运维/Docker MySQL 建表基线（必须与 `ai-edi-infrastructure/src/main/resources/db/` 保持一致）。

## Architecture

- 模块依赖方向：`app -> trigger / infrastructure`，`trigger -> case -> domain -> types`，`infrastructure -> domain`。
- 持久化分层：`应用编排 -> 领域 Repository 接口/状态规则 -> 基础设施 Repository -> Mapper`（由 `PersistenceLayerArchitectureTest` 强制校验）。
- 业务主流程（AS2 收发、X12 解析生成、MAP 映射、控制号、997/MDN）必须保持确定性，不依赖 AI；AI 仅用于接入辅助、异常诊断、核对摘要、受限只读查询与草稿生成。
- 生产配置启用、草稿保存与业务报文重发必须人工确认，由确定性服务执行。

## Backend Rules

- 业务异常使用 `AppException(code, message)`；对外接口统一返回 `Response<T>` 或 `ResponsePage<T>`，禁止直接暴露持久化 PO。
- SQL、`JdbcTemplate` 只能出现在 `ai-edi-infrastructure` 的 Mapper 中；应用服务不得持有 `JdbcTemplate`、拼接 SQL 或直接构造 Mapper。
- 建表 SQL 变更须同步维护 `ai-edi-infrastructure/src/main/resources/db/` 与 `docs/dev-ops/mysql/sql/`，并运行 `python3 scripts/check-schema-baseline.py`。
- 事务保持最小范围，外部 HTTP、AS2 收发、大文件解析、LLM 调用严禁放入数据库事务内。
- 日志使用 SLF4J 占位符，异常对象作为最后一个参数传入；禁止吞异常。

## EDI And AI Rules

- **大文件流式处理**：单份 846 可达 187MB+（默认上传上限 256MiB），AS2 加解密/签名/压缩、X12 读写与 CSV/MAP 处理必须流式执行，报文存磁盘/归档目录，数据库只存元数据与索引。
- **MDN 与 997 严格分离**：MDN 是传输层回执，997 是 X12 功能确认；不得把 MDN 当作 997，且不对 997 再回 997。
- **提示词集中管理**：运行时提示词放在 `ai-edi-app/src/main/resources/prompts/`，统一经 `com.yt.ai.prompt.PromptCatalog` 注册和 `render(Map)` 渲染；变量使用 `{{camelCase}}`，禁止在 Java 代码中硬编码大段提示词。
- **数据最小化与安全**：禁止把整份原始报文（尤其 846）或密钥/密码/令牌发送给大模型；业务 Skill（`resources/agent-skills/`）不得授予权限或绕过执行合同。
- **Webhook 与管理安全**：`server.forward-headers-strategy=none`，源 IP 先取 Socket 地址再按 `edi.webhook.trusted-proxies` 判定；密钥密码与管理令牌不入库、不返回前端。

## Config And Data

- 本地默认端口：EDI 前后端共用 `8091`；前端独立热更新 Vite 端口 `5173`（代理到 `8091`）；配套 MCP 网关 `18091`/`18093`。
- 敏感配置放 `.env.local` 或环境变量（`EDI_AS2_KEYSTORE_PASSWORD`、`EDI_AS2_ADMIN_TOKEN`、`DB_PASSWORD`、`OPENAI_API_KEY`），严禁提交 Git（`scripts/check-database-secrets.py` 强制扫描）。
- 连接池配置必须放在 `spring.datasource.hikari` 下（`DataSourcePoolBindingTest` 校验），不要写成 `spring.hikari`。
- 数据持久化目录默认 `data/as2/`（由 `EDI_AS2_DATA_DIR` 指定）。

## Frontend Rules

- 唯一前端源码目录为 `frontend/ai-edi-frontend/`，禁止修改 `ai-edi-app/target/classes/static/` 构建副本，禁止在仓库根目录放置 `apps/` 或 `package.json`。
- 业务页面在 `apps/web/src/pages/`，API 客户端集中在 `apps/web/src/services/` 并复用 `services/api.ts`（统一带 `authHeaders()` 与 `ApiError` 处理）。
- 管理令牌只存 `sessionStorage`（经 `authStore`），不落 `localStorage`。
- 延续 React 19 + TailwindCSS 4 + `@workspace/ui` + `@hugeicons/react` + `@xyflow/react` 体系，不引入新的 UI 框架。

## Testing And Gates

- 后端测试使用 JUnit 5 + Mockito + H2，协议测试使用本地端口与临时证书，**严禁向真实分销商发送报文**。
- 日常改动至少运行 `bash scripts/ci.sh`；涉及 AS2/X12/工作流核心链路改动至少运行 `./scripts/test-java.sh protocol`。
- 涉及提示词或 Agent 改动必须运行 `PromptCatalogTest`、`PromptWiringTest` 及相关 Agent 回归测试。
- 前端改动必须运行 `npm --prefix frontend/ai-edi-frontend run typecheck`、`lint`、`test`；打包发布前执行 `build`。

## Never Do

- 不要使用非 JDK 17 编译或跑测试。
- 不要在 `ai-edi-infrastructure` Mapper 之外编写 SQL 或注入 `JdbcTemplate`。
- 不要把 846 等大报文整份读入内存，或把原始大报文/密钥发送给大模型。
- 不要在数据库事务内调用 AS2、外部 HTTP、OMS 接口或大模型。
- 不要硬编码数据库密码、AS2 私钥密码、Admin Token、Webhook Token 或 API Key。
- 不要直接修改 `ai-edi-app/target/classes/static/` 或在仓库根目录生成前端文件。
- 不要在未同步 `docs/dev-ops/mysql/sql/` 的情况下修改 `ai-edi-infrastructure/src/main/resources/db/*.sql`。
- 不要跳过测试失败或将 skipped 用例统计为通过。

## More Rules And Skills

- 后端与持久化细则：`.claude/rules/backend.md`
- EDI 协议、安全与 AI 细则：`.claude/rules/edi-and-ai.md`
- 前端细则：`.claude/rules/frontend.md`
- 专项操作 Skills（`.agents/skills/`）：
  - `edi-persistence-and-schema`：数据库表、Mapper、Repository 变更与建表基线同步
  - `edi-prompt-iteration`：提示词与 Agent Skill 修改、约束校验与回归验证
  - `edi-verification-gates`：CI 门禁、分级测试（functional/protocol/load）与本地联调
  - `edi-workflow-doc-integration`：850/855/856/846/997 工作流与端口扩展排障

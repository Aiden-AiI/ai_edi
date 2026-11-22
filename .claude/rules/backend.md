---
paths:
  - "ai-edi-types/src/**/*.java"
  - "ai-edi-api/src/**/*.java"
  - "ai-edi-domain/src/**/*.java"
  - "ai-edi-case/src/**/*.java"
  - "ai-edi-infrastructure/src/**/*.java"
  - "ai-edi-infrastructure/src/main/resources/db/**/*.sql"
  - "ai-edi-infrastructure/src/main/resources/mybatis/**/*.xml"
  - "ai-edi-trigger/src/**/*.java"
  - "ai-edi-app/src/**/*.java"
  - "ai-edi-app/src/main/resources/**/*.yml"
  - "docs/dev-ops/mysql/sql/**/*.sql"
---

# Backend & Persistence Rules

## DDD Module Boundaries

- 模块依赖严格遵循：`app -> trigger / infrastructure`，`trigger -> case -> domain -> types`，`infrastructure -> domain`。
- `ai-edi-domain` 不得依赖 `ai-edi-infrastructure` 或 `ai-edi-app` 运行时。
- 新增数据库访问时，先在 `ai-edi-domain` 定义 Repository 接口与领域状态规则，再在 `ai-edi-infrastructure/adapter/repository` 实现并调用 `infrastructure/dao` 的具名 Mapper 方法。
- `PersistenceLayerArchitectureTest` 会扫描生产源码，禁止 SQL / `JdbcTemplate` 出现在 Mapper 之外，禁止应用服务直接依赖 Mapper 或基础设施 Repository。

## Persistence & Schema Baseline

- SQL、参数绑定和行映射统一由 `ai-edi-infrastructure` 的 MyBatis Mapper 或专用 JDBC Mapper 管理。
- 业务数据值一律使用参数绑定；动态统计仅允许 Mapper 内的固定列白名单；`INSERT` 显式列出字段。
- 建表资源在 `ai-edi-infrastructure/src/main/resources/db/*.sql`，运维基线在 `docs/dev-ops/mysql/sql/*.sql`。
- 注意 MySQL 8 不支持 `CREATE INDEX IF NOT EXISTS`；修改建表 SQL 后必须运行 `python3 scripts/check-schema-baseline.py` 验证一致性（必要时用 `--write` 同步生成的 `activity-evidence.sql` / `inventory846.sql`）。
- 连接池配置必须写在 `spring.datasource.hikari` 下，不要使用 `spring.hikari`（由 `DataSourcePoolBindingTest` 校验）。

## Exceptions & Responses

- 业务异常使用 `com.yt.ai.types.exception.AppException(code, message)`，配合 `ResponseCode`。
- 对外 HTTP 响应统一使用 `com.yt.ai.api.response.Response<T>` 或 `ResponsePage<T>`，禁止直接返回数据库 PO。
- 禁止吞异常；记录日志使用 SLF4J 占位符并把异常对象作为最后一个参数。

## Concurrency & Transactions

- 事务边界尽量小，严禁在数据库事务内调用 AS2 收发、外部 HTTP、OMS 接口、大文件 IO 或 LLM。
- 并发恢复、状态流转和幂等控制优先采用主键游标分批、租约/行锁与乐观更新（例如重启恢复按主键游标每批 200 条、比较原始状态防并发覆盖）。
- 避免同类内部调用 `@Transactional` 方法。

## Build & Runtime

- 必须锁定 JDK 17（`export JAVA_HOME=$(/usr/libexec/java_home -v 17)`）。
- 修改后端后按改动范围运行 `bash scripts/ci.sh` 或 `./scripts/test-java.sh protocol`。

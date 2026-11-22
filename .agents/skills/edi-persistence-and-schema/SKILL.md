---
name: edi-persistence-and-schema
description: >-
  Guide for adding or modifying database tables, MyBatis/JDBC Mappers, domain repositories,
  and MySQL deployment schema baselines in ai-edi. Use when changing SQL DDL, adding queries,
  modifying datasource/Hikari config, or fixing PersistenceLayerArchitectureTest /
  check-schema-baseline.py failures.
---

# EDI 持久化分层与建表基线变更指南

本 Skill 用于在 `ai-edi` 中安全地新增或修改持久化逻辑、SQL 建表资源与数据库连接池配置。详细背景参见 [docs/persistence-layering.md](../../../docs/persistence-layering.md)。

## 1. 严格遵循持久化分层方向

```
应用编排 (ai-edi-app / ai-edi-case)
  -> 领域 Repository 接口 & 状态规则 (ai-edi-domain)
    -> 基础设施 Repository 实现 (ai-edi-infrastructure/adapter/repository)
      -> 具名 Mapper (ai-edi-infrastructure/dao)
```

执行步骤：
1. 在 `ai-edi-domain` 定义或扩展领域模型、状态规则（如 `AiTaskRecoveryPolicy`、`OrderReviewPolicy`）及 `I*Repository` 接口。
2. 在 `ai-edi-infrastructure/src/main/java/com/yt/ai/infrastructure/dao/` 编写具名 MyBatis Mapper 或专用 JDBC Mapper 方法：
   - 业务数据值一律使用参数绑定；
   - 动态统计仅允许 Mapper 内部固定列白名单；
   - `INSERT` 显式列出字段；
   - 禁止提供“传入任意 SQL”的通用方法。
3. 在 `ai-edi-infrastructure/src/main/java/com/yt/ai/infrastructure/adapter/repository/` 实现领域接口并调用 Mapper。
4. 在应用服务中仅依赖领域 Repository 接口，**严禁**在应用层注入 `JdbcTemplate`、拼接 SQL 或直接构造 Mapper / 基础设施 Repository。
5. 如需在测试中手动构建 H2 数据源/Mapper，仅放在测试目录的 `PersistenceTestSupport` 中。

## 2. 同步应用建表资源与 MySQL 运维基线

- 应用建表资源目录：`ai-edi-infrastructure/src/main/resources/db/`
- 运维/Docker MySQL 基线目录：`docs/dev-ops/mysql/sql/`

修改或新增 DDL 时：
1. 更新 `ai-edi-infrastructure/src/main/resources/db/*.sql`。
2. 同步更新 `docs/dev-ops/mysql/sql/` 中对应脚本：
   - 注意 **MySQL 8 不支持 `CREATE INDEX IF NOT EXISTS`**；
   - `activity-evidence.sql` 和 `inventory846.sql` 可通过 `python3 scripts/check-schema-baseline.py --write` 自动生成；
   - 共享脚本（`order855.sql`、`order856.sql`、`workflow.sql`、`workflow-mapping.sql`、`workflow-port-log.sql`、`workflow-webhook.sql`）需手工同步，并按 `scripts/check-schema-baseline.py` 规则在运维脚本中使用 `information_schema.statistics` 动态创建索引。
3. 运行校验命令确认通过：
   ```bash
   python3 scripts/check-schema-baseline.py
   python3 scripts/check-database-secrets.py
   ```

## 3. 并发、恢复与连接池约束

- 批量恢复任务按主键游标分批读取（如每批 200 条），使用乐观更新避免覆盖并发已完成状态。
- 外部网络请求（AS2、OMS、Webhook、LLM）绝不放入数据库事务。
- 连接池配置必须写在 `spring.datasource.hikari.*` 下，不要写在 `spring.hikari.*`。

## 4. 必跑回归验证

锁定 JDK 17 后运行：

```bash
export JAVA_HOME=$(/usr/libexec/java_home -v 17)
python3 scripts/check-schema-baseline.py
python3 scripts/check-database-secrets.py
mvn -pl ai-edi-app -am -DskipFrontend=true \
  -Dtest=PersistenceLayerArchitectureTest,DataSourcePoolBindingTest,AiTaskRecoveryServiceTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

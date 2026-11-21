# 持久化分层规范

应用层编排用例，领域层定义模型、状态规则和 Repository 接口，基础设施 Repository 实现接口并协调持久化操作，Mapper 管理 SQL、参数绑定和行映射。应用服务不持有 `JdbcTemplate`，不拼接 SQL，也不直接构造 Mapper 或基础设施 Repository。

本次整理覆盖 AI 记录、业务活动证据、AS2 事件索引、850 队列及 X12 回执的数据库访问；OpenObserve 的远程查询语句也统一放入专门的 Mapper。现有 MyBatis DAO 保持原有实现。原 JDBC 路径以专用 JDBC Mapper 承接，保留原有事务管理器及 H2/MySQL 行为，没有新增通用“传入任意 SQL”的接口。

## 职责与入口

- 领域接口：`IAiRecordRepository`、`IActivityEvidenceRepository`、`IEventIndexRepository`、`IOrder850Repository`、`IX12ProtocolRepository`、`IReadOnlyLogQuery`。
- 领域状态规则：`AiTaskRecoveryPolicy` 处理重启、超时和配置草稿的复核状态；`OrderReviewPolicy` 检查人工核对与响应重新判定的业务前提。
- 应用编排：`AiTaskRecoveryService` 分批恢复记录，`AiEvidenceRepository` 保留现有查询 API 与 JSON 编解码，`As2EventIndex` 管理文件回填与就绪状态，`Order850Database` 是兼容既有调用的应用门面，X12 服务管理解析和发送。
- 基础设施：`infrastructure/adapter/repository` 下的实现依赖 `infrastructure/dao` 的具名 Mapper 方法。条件查询、统计、租约和乐观更新语句由 Mapper 管理。
- 装配：`PersistenceConfiguration` 创建带显式初始化开关的850 Mapper；其余适配器通过 Spring 构造器注入。H2 手动构建仅在测试目录的 `PersistenceTestSupport` 中进行。
- 建表资源：`ai-edi-infrastructure/src/main/resources/db/order850.sql`。移动资源不改变已有表结构、数据或启动开关。

## 并发与恢复约束

重启恢复按主键游标每批200条读取，遍历所有批次。查询只筛选候选记录，领域规则检查顶层状态，完成消息不会因为嵌套步骤或正文出现 RUNNING 而被中断。解析支持带空白的 JSON。乐观更新比较数据库原始 JSON，避免重序列化格式导致恢复写入失效；并发完成时更新不覆盖新状态。

消息恢复同时关闭执行轨迹中的运行步骤。超时草稿转为 REVIEW_REQUIRED，不自动保存；重启不重放工具或业务发送。850 与 X12 保留原有归属检查、租约、行锁和防重复发送语义，网络请求仍不放入数据库事务。

业务数据值使用参数绑定；少量固定字段动态统计仅采用 Mapper 内的固定列白名单。INSERT 显式列出字段。OpenObserve API 没有 SQL 参数绑定，因此 Mapper 单独校验标识符并转义查询字面量。

## 回归与架构检查

`PersistenceLayerArchitectureTest` 扫描生产源码，阻止 SQL/JdbcTemplate 出现在 Mapper 之外，阻止领域依赖基础设施或应用运行时，并阻止 AS2 应用服务直接依赖 Mapper/基础设施 Repository。新增数据库访问时先增加领域接口，再实现 Repository 和 Mapper，不在应用服务中临时写 SQL。

`AiTaskRecoveryServiceTest` 验证超过200条的恢复、格式化 JSON、终态保护、并发完成防覆盖和超时草稿复核。现有订单回滚、租约、跨实例并发、AS2 索引和 X12 回执测试继续验证实际行为。

验证命令（JDK 17）：`mvn -pl ai-edi-app -am test -DskipFrontend=true`。受限环境如禁止 Mockito 动态附加，可通过 `-DargLine=-javaagent:/本地路径/byte-buddy-agent.jar` 指定已安装的测试代理。

## 远程数据库连接与页面延迟

开发/生产连接池配置均放在 `spring.datasource.hikari` 下；`spring.hikari` 不会绑定到 Spring Boot 创建的 Hikari 数据源。当前最大连接数10、最小空闲2，空闲回收60秒、最大生命周期5分钟、空闲连接保活60秒、借连接等待上限10秒、校验上限3秒。使用 JDBC4 校验，没有额外指定 connection-test-query。

排查页面卡顿时先分别测静态页面与业务接口，再检查 Hikari 的连接失效/等待日志。本次排查的远程数据库往返约34～74毫秒，订单页含总数、分页、状态统计等多条查询，所以正常接口耗时会高于一次数据库往返。连接已关闭的警告说明客户端观察到失效连接，不足以单独判断是哪一段网络或数据库关闭了它；本次测得数据库会话空闲超时为8小时。

`DataSourcePoolBindingTest` 加载实际dev/prod YAML，用本地H2验证这些设置能绑定到Boot创建的数据源，避免配置层级错误再次出现。保活与生命周期的约束参见 [HikariCP官方配置说明](https://github.com/brettwooldridge/HikariCP#configuration-knobs-baby)。

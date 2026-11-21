# 2026-10-10 启动阻塞修复（已授权、已验证）

当前数据库连接已成功；启动在 OutboundEnvironmentSchema 的只读结构核验处失败。不是通用工作流 V1 开关问题。

目标为 application-dev 配置的远程 `ai_edi`，MySQL 8.0.32。实际只读预检查：edi_order855_job 0 行、edi_order856_job 2 行；environment 列缺失；旧唯一键均名为 partner_code，字段分别为 partner_code/order_id 与 partner_code/asn_number。非法冻结报文 0，跨环境目标唯一键重复组 0。

用户明确授权仅迁移远程开发库 `193.112.200.12:13306/ai_edi` 并继续验证启动。已成功执行以下两个 ALTER（各 exit 0），未删除或重写记录：

```sql
ALTER TABLE edi_order855_job
 ADD COLUMN environment CHAR(1) GENERATED ALWAYS AS (SUBSTRING(x12_body,103,1)) VIRTUAL,
 DROP INDEX partner_code,
 ADD CONSTRAINT uq_order855_environment UNIQUE(partner_code,environment,order_id);
ALTER TABLE edi_order856_job
 ADD COLUMN environment CHAR(1) GENERATED ALWAYS AS (SUBSTRING(x12_body,103,1)) VIRTUAL,
 DROP INDEX partner_code,
 ADD CONSTRAINT uq_order856_environment UNIQUE(partner_code,environment,asn_number);
```

这与既有 r008-environment.sql 在上述实际结构下生成的 ALTER 相同。执行前必须停止队列写入、重新核对只读预检查和备份。两表 DDL 不是跨表原子事务，也不能用普通 ROLLBACK 撤销；部分失败后只检查并恢复未完成表，不盲目执行第二遍 ALTER。保留启动保护检查。

本机私有证据目录：`/tmp/ai-edi-startup-preflight/`。readonly.txt 保存原结构、行数和冻结行摘要；outbound-before.sql 为 0600 私有备份，backup-manifest.json 保存哈希；repair.sql 为上述实际 DDL；local-verification.json 保存原生验证结果。备份含业务数据，禁止提交 Git 或传至外部服务。临时目录不是长期归档方案。

已在全新本地 MySQL 8.0.32/127.0.0.1:13327 的 repair_test 中还原备份，执行未经修改的既有 r008-environment.sql：首次和重复执行 exit 0；冻结 id/json_body/x12_body/payload_hash 摘要不变；新唯一键正确；不同环境同业务编号允许，同环境重复被 MySQL 1062 拒绝。探针数据仅写入本地测试库并删除。此隔离验证没有向远程库执行 DDL/DML；随后才按用户授权执行上述远程两表 ALTER。

迁移完成后需重新读回结构与冻结行摘要，核对生成环境与 ISA15，再验证实际 Mapper 启动 guard，并重启后端查看健康接口。若 T/P 同编号已共存，则不能恢复旧唯一键或运行旧版本查询。生产伙伴调用、队列重放及生产迁移不包含在本方案中。


## 实际执行与启动结果

- 执行前重新只读核对，与备份时的结构、行数和冻结行摘要完全一致；备份 SHA256：`6940d5b881395720346007e2bbc2bbd09b024c871faad1bb7a471e1c4ca1ac3f`。
- 两表 environment 生成列及新唯一键已读回确认，旧 partner_code 唯一键已不存在。855 仍为 0 行，856 仍为 2 行；冻结 id/json_body/x12_body/payload_hash 摘要未变。
- 本次使用现有 JAR 启动，没有修改源代码、关闭迁移保护、修改原有未提交文件、提交或推送。
- 启动前后队列状态一致：850 inbox DONE=8；850 job SYNCED=6、UNCONFIRMED=1；846 SENT=1；856 SENT=2；855 无任务。未调用发送/重放接口。
- Spring 实际创建 855/856 Mapper 并通过 OutboundEnvironmentSchema 核验；日志显示 `Started Application in 3.253 seconds`、Tomcat 8091 就绪，本次没有 Application run failed。
- `/api/admin/partners` HTTP 200 且 code=0000；React 首页及 HTML 引用的 JS/CSS 资源全部 HTTP 200。此检查验证资源可访问，未代替浏览器交互回归。
- 页面：`http://127.0.0.1:8091/#/partners`。进程 PID 68743，本次完成时保持运行。

本次验证关闭自动 schema 初始化及旧文件导入，未修改持久化配置；队列恢复仍按既有逻辑运行，启动前后状态已核对一致。复用现有构建的命令：

```bash
EDI_ORDER850_SCHEMA_INIT_ENABLED=false \
EDI_ORDER850_LEGACY_FILE_IMPORT_ENABLED=false \
bash scripts/dev.sh --no-build --no-open
```

如修改过源码需要重新构建，去掉 `--no-build`。前端已打包进 JAR，由后端 8091 提供服务，无需另启前端进程。

新增私有证据：readonly-before-apply.txt、apply-result.json、apply-1/2.stdout/stderr、readonly-after-apply.txt、post-migration-result.json、queue-preflight.txt、startup-launcher.log、startup-success.log、http-startup-verification.json、queue-after-startup.txt、readonly-after-startup.txt、evidence-manifest.json。原失败日志保留在 data/dev/backend.log，没有清空。开发数据库迁移与启动验证通过，不扩大通用工作流 V1 的生产验收范围。

# R008 855/856 环境隔离迁移

仅开发源码交付；本任务未连接或迁移任何现有数据库。本文件与 SQL 不位于 Docker 自动初始化目录，禁止自动执行。

新鲜数据库使用 resource/db 与 docs/dev-ops/mysql/sql 的同名建表脚本；environment 是冻结 X12 ISA15（固定位置103）的 generated 列，唯一键包含 partner_code/environment/order_id 或 asn_number。索引保存计算结果；旧 X12/JSON/任务 ID 不改写。身份版本仍由冻结报文完整 ISA/GS 与内容哈希表示，不根据当前伙伴配置重建历史身份。未迁移旧唯一键的现有库在启动只读元数据核验时明确拒绝，不做破坏性自动 DDL。

## 预检查与执行顺序

1. 授权数据库管理员先备份两张任务表/attempt/配置、核验恢复能力，暂停队列写入；列出 SHOW CREATE TABLE/SHOW INDEX，确认 MySQL8 方言与目标环境。本阶段不由代理执行。
2. 盘点所有冻结报文完整性（ISA、长度、ISA15 T/P），核对带非标准前缀/编码的历史数据；非法或缺失报文必须按原业务证据恢复，不能猜测填 T 或 P。
3. 分别以 partner_code + 冻结 ISA15 + 业务编号 GROUP BY/HAVING COUNT(*)>1 预查重复；人工核验，不删行、不自动选最新值。
4. 审查 r008-environment.sql 的读检查、旧索引实际名称与 generated 列表达式。SQL 在任何该表 DDL 前拒绝非法报文/重复键/局部迁移；每张表单条 ALTER 增加 generated 列、更换唯一键。两表不是一个跨表原子事务，中断后检查元数据并仅重跑未完成表；不得声称 DDL 可由普通事务 rollback。
5. 执行后比较每行 id/json_body/x12_body/payload_hash 的哈希及数量，环境列与原 ISA15 对齐；重复执行已完成目标为 no-op。启用新版本前跑 T/P 同编号、同环境重试和列表/状态隔离回归。

## 回滚条件

暂停写入并备份；先按 partner_code + 业务编号（不含 environment）检查 COUNT(*)>1。如果 T/P 同编号已共存，旧版本/旧唯一键不能安全回滚，必须保留新模式和补丁，不删除数据或把环境合并。只在确认没有碰撞且可恢复完整备份时，由管理员按实际约束名恢复旧唯一键；generated 列可先保留以避免丢失可追溯环境证据。旧版本查询不带环境，存在跨环境记录时绝不作为回滚候选。

## 当前验证边界

隔离 H2 MySQL mode 测试实际完成旧行计算回填、原文不变、唯一键替换、T/P 同编号、同环境重复拒绝及回滚碰撞预检查；MySQL8 native 引擎执行本环境 NOT_RUN（未发现可用 mysql/docker 工具）。不能以 H2 代替 MySQL 方言证明。准备使用持久 MySQL 开发库或上线时，需在新临时 MySQL8 中验证 SQL/中断重跑/回滚预检查；不要求为了继续独立开发执行生产发布。

## 列表 API 合同（用户确认）

伙伴工作流 /order855/jobs 与 /order856/jobs 限定当前伙伴 T/P。历史 /api/admin/confirmations、/api/admin/shipments 默认保留所有环境；新增可选 environment=T 或 P，缺失保持旧行为，非法值400。旧调用方法保留；EDI报文字段没有扩展。所有按850关联的当前状态/发货聚合仍按冻结环境匹配。

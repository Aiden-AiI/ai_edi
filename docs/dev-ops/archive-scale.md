# EDI 存储与分页规模改造（2026-10-12）

完成启动增量巡检、AS2/端口游标查询、新原文共享存储、NAS分片布局和本地验证。没有对现有MySQL/NAS执行迁移，没有发送业务报文，没有重启现有后端。资源隔离和真实NAS规模压测待独立环境提供后进行。

## 启动巡检

- AS2索引持久化完成检查点；发布事件前保存补偿意图，成功提交SQL后清除。首次每批2000条回填，完成后只处理未完成记录。详见 [事件索引](as2-event-index.md)。
- 850队列使用 `queue-bootstrap.json` 首次巡检完成标记。发布receipt前写 `queue-pending/<id>.json`，SQL入队后清除；崩溃留下的receipt后台补偿。首次流式巡检inbox，每批最多2000条，后续每30秒继续；完成后仅巡检意图，不直接发送订单。未发布receipt的意图保留，避免竞争删除。
- 工作流历史端口按伙伴/工作流持久化完成状态，完成后重启不重新导入。首次导入仍按已有业务分页在单后台线程执行，中断后重新开始并幂等去重；尚未实现所有业务库的游标回填。实时执行直接保存端口快照。

首次完整巡检中断后会重新遍历，尚未持久化部分目录位置。该限制影响首次升级/手工重建；完成后的常规启动无需扫描全部历史。其他工具补入的历史文件需显式重新建立派生索引。

## 分页与搜索

AS2通信事件、工作流节点输入/输出改用位置游标，默认近期日期，每次最多31天/100条（界面20条），不算精确总数、不跳任意深页。支持前后翻页、日期和标识前缀；条件改变回第一页。原文仅在打开详情时按需读取。

- GET `/api/admin/as2/partners/{code}/events-cursor`
- GET `/api/admin/workflows/partners/{partner}/{workflow}/ports/{node}/logs/cursor`

前缀包含Message-ID、订单号、执行编号及真实关联执行的订单引用，`%/_/!` 作为字面字符。新交互列表不支持正文全文关键词。旧 `/events-page`、`/logs` 保留COUNT/OFFSET及旧搜索语义；订单、库存和其他业务列表未全部迁移，不能理解为所有API的千万级保证。

新增类型、方向、状态、节点和引用索引。前缀OR、历史节点兼容、跨执行关联仍可能在日期范围检查较多记录，需真实MySQL EXPLAIN及低命中搜索验证；日期限制不保证任意条件常数延时。游标不是数据库快照，期间变化的记录应刷新第一页查看。

## 原文与NAS布局

新JSON类别使用 `.v2/aa/bb/` 哈希桶，逻辑编号不变、读取兼容原平铺目录：inbox、receipts、events、metadata、x12-ack、exchanges/outbound、mdn、replies、received-acks，以及order850/maps、requests、responses。关联目录和生成997按源事件编号分桶；旧平铺997仍需扫描，离线迁移后消除此成本。身份、策略、租约、少量伙伴配置保持原路径。

AS2入站payload、返回receipt、出站payload、MDN、生成997与普通端口新原文按字节SHA-256共用：

```text
<AS2根>/port-payloads/aa/bb/<sha256>.bin
<AS2根>/events/.v2/aa/bb/<eventId>.json
<AS2根>/inbox/.v2/aa/bb/<eventId>.json
<AS2根>/inventory846/v2/aa/bb/<uuid>.bin
```

同样字节仅保留一个二进制原文。SQL端口表只保留最多64KiB文本预览、元数据和独立引用。普通原文限制16MiB，AS2接收保留原8MiB上限；846大文件沿用独立流式存储，不受普通端口16MiB限制。新846文件分两级目录，旧UUID相对路径仍可读。

管理详情接口发放120秒、单次随机下载链接（最多128个在途），下载校验长度/哈希并流式输出。复制/格式化针对预览，下载获取完整原文，不能把预览当完整报文重发。

持久化顺序：临时文件、文件刷盘、原子重命名、目录刷盘，随后提交SQL引用。已存在共享文件会核对长度和哈希。拒绝存储内部符号链接。NAS必须支持所需原子重命名、目录刷盘和文件锁；设置页检查只能验证本进程能力，真实NAS故障恢复另行验收。

旧AS2 JSON内联Base64不会自动清除，目录迁移不改写内容；新写入开始共享存储。旧端口SQL有显式小批迁移。文件成功/SQL失败可能产生孤儿，本轮保留；未实现所有引用的安全垃圾回收或自动保留期，不能直接按文件年龄删除共享原文。

## 部署与数据库升级

1. 备份MySQL及完整AS2/业务根目录，记录旧版本和路径，预留首次回填窗口。
2. 关闭自动建表时，先执行 [MySQL增量结构脚本](sql/20261012-archive-scale-mysql.sql)：新增四张小表和五个索引，不删除原文。脚本使用当前数据库，检查已有索引名称才创建；执行前核对同名索引列。新类型表由后台回填。
3. 在隔离实例验证MySQL版本、排序规则、DDL耗时、元数据锁与查询计划。大型旧表建索引会消耗IO/临时空间或等待锁，安排运维窗口；本地H2不证明MySQL DDL成功。
4. 暂停共享根的全部写入并部署。核对有效路径、NAS能力、身份、原文下载、索引恢复和队列，再恢复业务。

自动建表开启时Mapper对新增索引使用元数据检查，兼容H2/MySQL；正式环境仍建议先审查升级。不要将H2的 CREATE INDEX IF NOT EXISTS 原样复制到MySQL，使用专用脚本。

### 旧NAS目录迁移

默认仅预览，填写真实绝对目录；先用独立副本验证：

```bash
python3 scripts/migrate-as2-layout.py --as2-root /mnt/nas/ai-edi/as2 --max-files 100000
```

迁移需停止所有实例并备份，再加 `--apply --confirm-offline`。脚本获取与应用相同的配置写锁；符号链接/目标碰撞会终止，不覆盖、不改payload、不改SQL引用。每次处理上限可指定，complete=false时重复运行继续；失败可能已有部分完成，兼容读允许安全重试。跨机器/NAS锁仍需环境验收，不能仅依赖单机结果。

### 旧SQL原文迁移

POST `/api/admin/workflow-storage/migrate-payloads`（沿用管理令牌和同源校验）：

```json
{"after":"","limit":20,"confirmed":true}
```

每批1至20条，先查ID，再逐条读取Base64、核对字节数/哈希、持久化文件，最后事务更新预览/引用、清除重复Base64。失败时该条旧原文保留，前面已成功记录不回滚。返回after/migrated/skipped/hasMore；保存位置继续，失败从上个记录位置幂等重试。skipped必须核对，异常/超限原文不会静默删除。未在现有数据库调用。

## 备份、恢复与回退

MySQL/NAS配套备份，含共享payload、身份、receipt和补偿意图。恢复到不同时间点需核对引用并显式重建事件索引。850可在停机后移走queue-bootstrap.json，启动后重新分批巡检。重导入端口历史需在停任务窗口将edi_workflow_history_state对应completed置false，并重启清除进程缓存。恢复不自动重发不确定订单。

新版本读旧布局，旧JAR不能读取新分片JSON、共享引用和SQL预览。产生新数据后不能直接换回旧JAR；需恢复配套旧应用/数据库/文件备份，或先实现并验证格式转换。删新增表、改配置路径不足以回退。

## 本地验证

临时H2各生成10万条AS2/端口元数据，JVM最大堆768MiB。35轮第一页/下一页查询、前5轮预热；统计每轮两次查询平均到单页的30个样本：端口p50约30.9ms/p95约34.0ms，AS2 p50约56.0ms/p95约61.0ms。采集143条SQL，断言无COUNT/OFFSET/正文搜索/Base64投影，验证稳定位置、前缀、页间无重复和从十万条中间位置继续翻页。证据 [JSON](../performance/2026-10-12-archive-cursor-local.json)。

复现仅使用临时H2，无NAS业务文件：

```bash
mvn -q -pl ai-edi-app -am -DskipFrontend=true -Dtest=ArchiveCursorLocalScaleTest -Dsurefire.failIfNoSpecifiedTests=false -Dedi.scale.local=true -DargLine=-Xmx768m test
python3 scripts/test-migrate-as2-layout.py
python3 scripts/test-storage-dry-run.py
```

功能回归覆盖增量恢复、分批队列、兼容布局、去重/原文一致性、迁移失败保留、范围/伙伴/节点隔离。前端覆盖前后翻页、末页禁用、筛选重置、懒加载。独立模拟API现场核对1440、1920和390视口，数据明确标为本地验证；验证截图仅保存在本地。

前端typecheck/lint/build和136项测试通过。Python离线布局迁移10项、存储清理预览20项通过。Java全量运行应用模块612项，35项跳过，仅1项已有失败：DatabaseConfigurationSecurityTest.devDatabasePasswordRequiresExplicitInjection；开发数据库配置与HEAD一致，但未满足测试要求的显式密码环境占位符。本次未修改或输出该配置的秘密值。改造相关功能测试及最后的布局/原文迁移追加回归均通过；尚未得到全量零失败结果。

探针只有单机H2热缓存元数据，没有NAS IO、MySQL计划、并发混合负载、断网/满盘/杀进程或百万至千万容量验收。后续验证低命中搜索、历史回填与实时接收竞争、故障恢复，然后做资源隔离与规模压测。

## 后续冷热归档（2026-10-12）

开发阶段继续实现了AS2/端口物理冷热分表、策略与后台批次、历史游标查询和清理预览，详见 [第二阶段方案及验收](../architecture/edi-archive-phase2-20261012.md)。新开发库用最新schema初始化，无需把历史迁移作为本地验收前置；默认不启用自动归档，不自动删除NAS文件。

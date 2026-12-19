# 09 — 交易可靠性专项深度审计（Reliability Audit）

> **最高优先级工程审计声明**：本报告逐一核实端到端一致性、幂等约束、状态机、ACK/MDN、重试/重放/重发及 13 项历史审计议题的真实源码现状（`HEAD = 3b239fa`）。**绝不宣称跨系统交易天然具备 Exactly-once**——目标架构采用 **At-least-once Delivery + DB-Backed Idempotent Processing + Explicit `UNCONFIRMED` Reconciliation**。

---

## 1. 端到端故障场景一致性矩阵（20 项关键场景逐一核实）`[VERIFIED]`

| # | 故障 / 边界场景 | 当前系统真实表现与代码证据 | 丢失风险 | 重复风险 | 误标成功 | 自动恢复 | 整改结论 |
|---|---|---|---|---|---|---|---|
| **1** | AS2 入站验签落盘成功，但 `orderQueue.enqueue` 写 DB 失败（同步 MDN） | `As2Runtime.receiveAcceptedStream` 抛异常返回 HTTP 500，不返回成功 MDN（`SynchronousAs2ChannelTest.storageFailureNeverReportsSuccessfulMdn` 通过） | 无（对端重传） | 低 | 无 | 对端重传 | `KEEP` |
| **2** | AS2 入站验签成功 + **异步 MDN**，但 `orderQueue.enqueue` 写 DB 失败 | **`As2Runtime.java:965-1007` [P0 缺陷]**：`asyncMdnRepo.enqueueOutbox(...)` 在 `orderQueue.enqueue(...)` 之前已独立提交！HTTP 返回 500 后，异步协程仍会向伙伴发送**正面 MDN**，导致对端认为已收妥而我方未入库 | **高（丢失订单）** | 无 | **高（对端误以为成功）** | 否 | **P0 修复**：`orderQueue.enqueue` 与 `mdnOutbox.enqueue` 纳入同一 DB 事务 |
| **3** | 850 下游 HTTP 推送已达 OMS，但读超时 / 断连 / 响应丢失 | `Order850Runtime` 将 Job 标记 `UNCONFIRMED`，排除出自动重试集合 | 无 | 无（禁自动重发） | 无 | 需人工/对账 | `KEEP` + 增只读对账接口 |
| **4** | 850 `finishJobs(ERROR)` 成功，但紧接着 `finishAttempt` 失败（崩溃/DB 抖动） | **`Order850Runtime.java:610-611` + `Order850Mapper.java:375` [P0 缺陷]**：两步不在同一事务；`edi_850_attempt` 滞留 `DISPATCHING` 且 `recoverExpired` 仅查 `edi_850_job='DISPATCHING'`，导致 `uk_850_attempt_inflight` 永久锁死后续所有重试 | 卡死不可重推 | 无 | 无 | **否（永久毒化）** | **P0 修复**：合并同一 DB 事务 + `recoverExpired` 覆盖孤立 `DISPATCHING` attempt |
| **5** | 855 / 856 / 810 出站发送中途节点宕机 | `OutboundSendPolicy` 75 分钟租约过期后 `recover()` 转 `UNCONFIRMED`，禁止自动重发 | 无 | 无 | 无 | 需人工确认 | `KEEP` |
| **6** | **846 处理/发送中途，集群另一节点启动重启** | **`Inventory846Service.java:115-118` + `Inventory846Mapper.java:218-229` [P0 缺陷]**：`@PostConstruct recover()` 无 `owner`/`lease` 条件全局改写所有 `PROCESSING→ERROR`、`SENDING→UNCONFIRMED`，直接杀掉健康节点在途任务 | 中 | **高（触发重跑/重发）** | 否 | 否 | **P0 修复**：为 `edi_inventory846_job` 增 `owner`、`lease_until`、`fencing_token` 及心跳续租 |
| **7** | 出站 AS2 开启 HTTP Basic/Bearer 认证 | **`As2Runtime.java:577,608,667` [P0 缺陷]**：调用脱敏 `policy()` 导致 `vault.open("[REDACTED]")` 必抛异常，**出站发送与入站加载通道全部失败** | 全部阻断 | 无 | 无 | 否 | **P0 修复**：改用 `rawPolicy(code)` |
| **8** | 入站异步 MDN 回调未携带合法 HTTP Auth | **`As2Runtime.java:1260-1276` [P1 缺陷]**：`receiveAsyncMdn()` 跳过 `verifyInboundHttpAuth()` | 无 | 低 | 中 | — | **P1 修复**：补齐 `verifyInboundHttpAuth()` |
| **9** | 入站大文件（8MB–64MB 与 >64MB）的 997 处理 | **`As2Runtime.java:854-890` vs `X12Runtime.java:148-155` [P0 缺陷]**：8–64MB 在 `inbox/{key}.json` 写空 `byte[0]`，而 `X12Runtime` 只读 `inbox/*.json` 不读 `inbox-large/*.x12` 导致必报 `ACK_ERROR`；>64MB 静默跳过 `x12.inbound()` | **997 丢失** | 无 | **无感知丢 ACK** | 否 | **P0 修复**：`X12Runtime` 统一流式读取 `BlobStoragePort`/`inbox-large` |
| **10** | 异步 MDN 超期（`MDN_TIMEOUT`）后收到迟到合法 MDN | **`As2Runtime.java:1313-1315` [P1 缺陷]**：直接返回 200 OK 静默丢弃，不留痕不通知运维 | 证据丢失 | 高（人工误以为未到而重发） | 无 | 否 | **P1 修复**：落库 `LATE_MDN_RECORDED` 事件并触发对账告警 |
| **11** | 997 迟到 / 重复 / 冲突 ACK | 迟到可由 `ACK_TIMEOUT→ACK_*`（`X12ProtocolMapper:79`）；冲突 997 被检测拦截（`X12Runtime:189-200`） | 无 | 无 | 无 | 是 | `KEEP`（补告警） |
| **12** | 重复 AS2 `Message-ID`（同内容 vs 篡改内容） | `edi_as2_inbound_dedup` + 本地 `receipts/{sha256}`：同内容重放原 MDN 不入业务，异内容拒收返回否定 MDN。**但 `handleExistingDedup:754-757` 对超 120s 僵死 `PROCESSING` 未刷新 `updated_at`** | 无 | 极低（120s 并发窗口） | 无 | 是 | **P1 修复**：僵死接管用原子 CAS 刷新 `updated_at` 与 `owner` |
| **13** | 多实例共享存储下 `ShadowInboxService` 扫描 | **`application-prod.yml:67-68` [P1 缺陷]**：生产强制开启 `edi.shadow.enabled=true`，无锁扫描 `./data/edi/inbox` 且写入的 `edi_task` 因 `TaskPoller` 默认关闭而永久堆积 | 堆积不消费 | **双节点双读** | 无 | 否 | **P0 修复**：prod 默认关闭 `edi.shadow.enabled=false` |
| **14** | 跨单据对账扫描任务与日报任务并发执行 | **`DocumentReconcileService.java:76,124,139` [P1 缺陷]**：两任务共用同一 `instanceOwner`，一结束调用 `releaseSlots(owner)` 释放全部槽位导致锁串台；且 `MAX_ORDERS_PER_SCAN=500` 漏扫 | **漏对账** | 并发重复扫 | 无 | — | **P1 修复**：独立锁 owner + 游标分页全量扫描 |
| **15** | 运维在异常中心对生产 `AS2_TX` 或 855/856/810/846 执行安全重放 | **`SafeReplayService.java:167-252` [P0 缺陷]**：`AS2_TX` 调测试专用 `as2.send()` 必抛异常；855/856/810/846 仅入队 `QUEUED` 即标 `ReplayAudit=SUCCEEDED` & `Exception=RESOLVED` | 无 | 低 | **高（伪成功关闭异常）** | 否 | **P0 修复**：区分生产重放通道 + 引入 `DISPATCHED` 中间态由终态回调关闭 |
| **16** | `edi_x12_ack_task` / `edi_as2_mdn_outbox` 并发抢占与 GC 暂停 | **`X12ProtocolMapper:57-62` & `As2AsyncMdnMapper:185-220` [P1 缺陷]**：缺少 `owner` 与 `fencing_token` 校验 | 低 | **高（重复发 997/MDN）** | 低 | — | **P1 修复**：增加 `owner` + `lease_until` + CAS 回写 |
| **17** | 预览 855 / 856 / 810 报文 | **`Order855/856/Invoice810Service.preview()` [P2 缺陷]**：调用 `ControlNumberRepository.next()` 消耗真实数据库控制号，且无 999999999 回绕保护 | 无 | 控制号跳号/超长 | 无 | — | **P1 修复**：预览使用虚构控制号 `000000001`，正式递增增模 999999999 回绕 |
| **18** | 运行中修改伙伴 Mapping / Schema 配置 | `edi_workflow_mapping` 原地覆写 `revision`；在途/重放报文读最新配置，历史回放不可复现 | 无 | 转换结果漂移 | 低 | — | **P2 修复**：不可变 `MappingVersion` + 交易快照锁定版本 |
| **19** | 容器发布/重启（`docs/dev-ops/app/start.sh`） | **`start.sh:54` [P0 缺陷]**：执行 `docker rm -f`（`SIGKILL`）直接杀进程，完全绕过 65s 优雅停机；且 `X12Runtime`/`ArchiveService`/`EdiAgentService` 调 `shutdownNow()` | **中断在途 MDN/850/846** | **高** | 无 | 留大量 `UNCONFIRMED` | **P0 修复**：`docker stop -t 70` + 全员 `awaitTermination` |
| **20** | MySQL 连接池耗尽 / Redis/Kafka 故障 | **无 Redis/Kafka（单依赖 MySQL）**；但 prod HikariCP `max=10` 远小于 100+ 并发线程，高并发下引发大规模连接超时 | 无 | 中 | 无 | 恢复慢 | **P0 修复**：调优 HikariCP 至 30–50 + 背压限流 |

---

## 2. 幂等键体系全景设计（目标 vs 现状）

| 幂等层级 | 唯一范围与 DB 约束 | 现状核实 `[VERIFIED]` | 重复消息行为 | 合法显式重发策略 |
|---|---|---|---|---|
| **入站 AS2 传输** | `edi_as2_inbound_dedup(partner_code, message_id)` + `payload_hash` | 已建表；缺僵死接管 CAS 刷新 | 同哈希原样重放 MDN；异哈希回否定 MDN | 对端须换新 `Message-ID` |
| **入站 X12 事务** | `(org_id, partner_code, direction, isa_control, gs_control, st_control)` | 仅旧表 `edi_interchange` 有；主链路依赖业务单号去重 | 记录重复告警，不重复入业务 | 人工确认后以新处理单重跑 |
| **850 下游在途发送** | `edi_850_attempt.uk_850_attempt_inflight(inflight_idempotency)` | **已建但受跨事务毒化缺陷影响** | 阻断并发双发 | 人工核销 `UNCONFIRMED` 后新 Attempt |
| **855/856/810 业务单据** | `UNIQUE(partner_code, environment, order_id / asn_number / invoice_no)` + 810 `uk_invoice810_idem` | **已完整实现（含 R008 环境隔离）** | 返回已受理幂等响应 | 修正数据后走人工确认的重发流程 |
| **846 库存批次** | `edi_inventory846_job(partner_code, request_key)` + IMAP `(channel_id, folder, uid_validity, mail_uid, attachment_index)` | **已实现** | 幂等跳过 | 新批次或人工显式重放 |
| **安全重放操作** | `edi_replay_audit.uk_ops_replay_idem(org_id, idempotency_key)` | **已实现，但终态语义错位** | 命中返回历史重放结果 | 须新 `Idempotency-Key` |

---

## 3. 13 项历史审计议题逐条复核结果 `[VERIFIED]`

严格遵循“不得沿用旧审计结论”，重新基于 `HEAD = 3b239fa` 源码与配置逐项核实：

| # | 历史审计议题 | 复核结论 | 精确代码/配置证据 | 剩余未闭环风险 |
|---|---|---|---|---|
| **1** | 启动状态错误同步 | **PARTIALLY FIXED** | 850 (`Order850Mapper:402` no-op) 与 Agent (`AiTaskRecoveryService:31-54`) 已修；**846 未修** (`Inventory846Service:115`) | 集群扩容/滚动重启 Node B 会杀掉 Node A 在途 846 任务 |
| **2** | `UNCONFIRMED` 误标 `SYNCED` | **FIXED** | `Order850Mapper:399-403` 已清空；`OrderJobState.DISPATCHABLE` 排除 `UNCONFIRMED`；仅人工 `resolve()` 或完整响应 `refreshResponse()` 可迁出 | 需防 `Order850Runtime:610-611` 跨事务毒化影响重试 |
| **3** | 空 CIDR 配置 | **FIXED（Prod Fail-Closed）** | `As2Settings.allowEmptyCidr=false`（`application-prod.yml:62`）；`As2Runtime:526,926,1264,1378` 全拒绝空 CIDR | `As2Controller` 缺 `trusted-proxies`，反代后真实 IP 失效；未知 AS2 头时 `isRemoteAddressAllowed` 误放行（见 `10-SECURITY-AUDIT.md`） |
| **4** | Webhook 鉴权 | **FIXED（有补充项）** | `edi.webhook.allow-anonymous=false`；`WebhookNodeService` 强校验 SHA-256 Bearer + IP 白名单 + 可信代理 | 缺 HMAC 防篡改与时间窗防重放；AS2 出站 HTTP Auth 被脱敏破坏 |
| **5** | 历史凭证安全（AUD-P0-003） | **PARTIALLY FIXED（非 `RELEASE_VERIFIED`）** | 配置文件已改环境变量注入且 CI 扫描通过 | ① `credential-rotation-runbook.md:163-180` 签核 S1–S11 空白；② `dev` 默认连公网明文 MySQL；③ `application.yml:35` 硬编码 OA `crypt-key`；④ `Inventory846ImapService:116` 硬编码回退加密密钥 |
| **6** | 在途发送任务唯一性（AUD-P0-007） | **FIXED（含跨事务缺陷）** | `edi_850_attempt` 存储生成列 + `uk_850_attempt_inflight` 生效 | `Order850Runtime:610-611` 跨事务失败可永久毒化唯一键 |
| **7** | 运行时 DDL | **PARTIALLY FIXED** | `application-prod.yml:59` 已设 `schema-init-enabled=false` | `application.yml:57` 默认仍 `true`；`Order850Mapper`/`Order856Mapper` 含运行时 `ALTER TABLE`；**`SchemaGuard` 仅校验 39/74 活跃表，遗漏 35 张表及全部 20 张 `ai_edi.sql` 表** |
| **8** | 数据库迁移（MIG-005/R008） | **PARTIALLY FIXED** | 有 `check-schema-baseline.py` 与手工迁移脚本 + `OutboundEnvironmentSchema` 启动守卫 | **无 Flyway/Liquibase 自动化版本迁移表**，易发生环境漂移 |
| **9** | Outbound Send Policy（R020） | **FIXED** | `OutboundSendPolicy`（75 分钟租约）+ `OutboundDocumentPolicy` 已覆盖 855/856/810 | 846 尚未纳入统一 `OutboundSendPolicy` 租约体系 |
| **10** | TaskPoller（R019） | **DISABLED（如启用不安全）** | 默认关闭（`edi.legacy-task-poller.enabled=false`） | 若重新启用：混用 JVM 时间与 MySQL `NOW()`；超时 `RUNNING` 任务会直接重跑而非转 `UNCONFIRMED` |
| **11** | Shadow Mode | **REGRESSION / 生产误开** | `application-prod.yml:67-70` 硬编码 `edi.shadow.enabled: true` | 无锁扫描本地目录，写入无人消费的 `edi_task` 造成静默堆积 |
| **12** | 分布式任务租约（R013） | **PARTIALLY FIXED** | 850/855/856/810/Agent 有较好 DB 租约 | `X12ProtocolMapper`、`As2AsyncMdnMapper` 缺 `owner` Fencing；846 无单任务租约且锁仅 60s 无续期；`DocumentReconcileService` 共享 owner；`As2FileStore` 仍单机锁 |
| **13** | 消息重试与恢复 | **PARTIALLY FIXED** | 严禁不确定态自动重发已守住底线 | `SafeReplayService` 生产 `AS2_TX` 必败 + 异步重放伪成功；8–64MB 997 必败；迟到异步 MDN 丢失 |

---

## 4. 可靠性 P0 止血优先级清单

1. **修复 `As2Runtime.streamingChannel()` 脱敏 bug**（`rawPolicy`）与 **`receiveAsyncMdn` 补齐 HTTP 鉴权 + 迟到 MDN 审计落库**；
2. **合并入站 `orderQueue.enqueue` 与 `asyncMdnRepo.enqueueOutbox` 至同一事务**，杜绝“未入库先发正面 MDN”；
3. **合并 `Order850Runtime.finishJobs` 与 `finishAttempt` 至同一事务**并修复 `recoverExpired` 覆盖孤立 `DISPATCHING` attempt；
4. **为 `edi_inventory846_job` 补齐 `owner` / `lease_until` / `fencing_token` 与租约续期**，移除 `Inventory846Mapper.recover()` 全局无条件重置；
5. **修复 `SafeReplayService`**（支持生产 `AS2_TX` 受控重发、异步重放引入 `DISPATCHED` 中间态）；
6. **修复 `X12Runtime` 读取 `inbox-large` 与 `FunctionalAck997Builder` 标准错误码**，并为 `edi_x12_ack_task` / `edi_as2_mdn_outbox` 补齐 `owner` Fencing；
7. **生产关闭 `edi.shadow.enabled=false`**，补齐 `SchemaGuard` 全表覆盖并引入 **Flyway**。

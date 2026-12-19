# 11 — 性能、高并发稳定性与高可用深度审计（Performance & HA Audit）

> **业务规模基线 `[VERIFIED]`**：当前 3 家分销商日均 **~11,185 份报文**，单份 **846 库存文件约 187MB**（目标容量基线需支撑 **500MB 单文件** 与 **50,000 份/日** 峰谷波动）。本报告逐项核实大文件内存风险、线程池/调度隔离、数据库瓶颈及多实例高可用阻塞点。

---

## 1. 大文件流式红线审计（3 处已核实 OOM / 功能破坏）`[VERIFIED]`

虽已验证 **846 Webhook HTTP 上传路径**（`Inventory846Files` → `Inventory846Converter` StAX → `StaediTranslationService.writeBusinessXml` → `StreamingAs2Channel.sendFile`）是**真正全流式**的，但其余 **3 条关键路径明确违背 187MB 流式红线**：

| # | 路径与源码位置 | 真实行为 `[VERIFIED]` | 内存 / 业务后果 | 修复方案 |
|---|---|---|---|---|
| **1** | **846 IMAP 邮箱拉取** (`JakartaImapMailClient.java:69-70, 132-140`) | `part.getInputStream().readNBytes(maxBufferBytes + 1)`（上限 **256 MiB**）整块读入堆 `byte[]`，并在一次拉取中收集最多 20 附件 × `maxMessages` 封邮件进 `List<FetchedMail>` | 单封 187MB 846 附件即占 ≥ 187MB 连续堆（含 Base64 解码缓冲区常超 400MB），**并发 2 封即可触发 JVM OOM 崩溃** | 改造 `JakartaImapMailClient` 直接将 `InputStream` 流式写入受控持久暂存文件/对象存储（边写边算 SHA-256 与字节上限截断），返回 `BlobRef` 而非 `byte[]` |
| **2** | **入站大文件 850 解析** (`OrderInboxProcessor.java:119-126`) | 对 `>8 MiB` 存于 `inbox-large/{id}.x12` 的文件调用 `Files.readAllBytes(largeBlob)` + `new String(rawBytes, UTF_8)` | 187MB 文件瞬间在堆中膨胀 ~3 倍（~560MB），且仅为了 `startsWith("ISA")` 和整串切割 | 淘汰 `Files.readAllBytes`，改用 `BufferedInputStream` 探头 + `StAEDI EDIStreamReader` 按事务集逐单流式拆分落库 |
| **3** | **入站大文件 997 确认** (`As2Runtime.java:854-890` + `X12Runtime.java:148-155`) | `8–64 MiB` 整块 `Files.readAllBytes` 进堆且 `inbox/{key}.json` 写空 `byte[0]` 致 `X12Runtime` 必报 `ACK_ERROR`；**`>64 MiB` 直接跳过 `x12.inbound()`** | 8–64MB 997 全失败 + 堆峰值飙升；>64MB 静默丢失 997 确认 | `X12Runtime` 改为从 `BlobStoragePort` 流式打开 `EDIStreamReader` 校验并生成 997，取消 64MB 硬截断 |
| **4** | **AS2 入站临时缓冲盘** (`As2Controller.java:186`, `StreamingAs2Channel.java:381`) | `Files.createTempFile("as2-rx-", ".wire")` 写系统 `/tmp` 而非持久卷 `/data/as2` | 8 路并发大文件易打爆容器 rootfs `/tmp` | 显式指定专用暂存目录（位于挂载数据卷下）并配置定时孤儿临时文件清理 |

---

## 2. 并发调度、ACK 隔离与数据库瓶颈审计 `[VERIFIED]`

回顾历史生产教训（“ACK 集中处理致 CPU 飙升、文件积压、慢 SQL 与并发配置失衡”），核查 `ai_edi` 现状发现**同类风险正在发生**：

### 2.1 [CRITICAL / P0] 26 个 `@Scheduled` 共享 Spring 默认单线程！
- **证据**：`Application.java:11` 仅声明 `@EnableScheduling`，全局**未配置 `spring.task.scheduling.pool.size` 或 `SchedulingConfigurer`**。全项目共 **26 个 `@Scheduled` 方法**挤在 **1 条线程**上排队执行！
- **雪崩链条**：
  - `As2AsyncMdnCoordinator.deliverOutboundAsyncMdns()`（`lines 110-163`）单轮最多同步发 **25 个 HTTP 请求 × 20s 超时 = 500 秒**；
  - `Inventory846ImapService`（`line 211`）在调度线程上同步连 IMAP（30s 超时）并拉取高达 256MB 附件；
  - 一旦对端异步 MDN 慢或 IMAP 抖动，**所有 997 ACK 轮询（`X12Runtime.poll`）、850/855/856/810/846 派发、异步 MDN 超期扫描、对账与告警全部假死数分钟**！

### 2.2 [CRITICAL / P0] 997 ACK 与业务流量完全未隔离
- **证据**：`X12Runtime.java:246` 与 850/855/856/810 共同抢占同一张 `edi_850_dispatch_slot` 并发槽位表（全局上限 8、单伙伴上限 2）。
- **后果**：若某分销商 OMS HTTP 接口变慢或 856 高峰积压，**997 功能确认被直接饿死超时**，触发分销商合规扣款告警。

### 2.3 [HIGH / P0] HikariCP 连接池严重倒挂与热路径慢查询
- **连接池倒挂**：`application-prod.yml:27-36` 配置 `spring.datasource.hikari.maximum-pool-size: 10`（超时 10s），但应用内同时开启：`ThreadPoolConfig`（50 线程）+ `WebMvcConfig` 异步池（50 线程）+ `As2Controller`（8+8 信号量）+ `Order850Workers`（8）+ 855/856/810/X12 工作线程 + 26 个定时任务。高峰期 **10 条 DB 连接瞬间打满**，导致事务排队超时级联失败。
- **热路径 N+1 与全表扫描**：
  1. `As2Runtime.java:908,920,1043,1248,1364`：**每收到 1 份 AS2 报文或异步 MDN，无缓存全表查询 `partners.list()` 2–3 次**（日均 11k 报文 = 33k 次无意义全表读，大并发下直接放大 DB CPU）；
  2. `P1PlatformMapper.java:42-53`：每次登录全表查最多 5,000 条 `edi_auth_session` 并循环逐条 `DELETE` 溢出记录；
  3. `As2Runtime.allEvents()`（`line 627 / 1627`）：仍保留全目录文件扫描路径；
  4. `ArchiveService` 仅归档 DB 元数据，**从不清理 NAS/磁盘上的载荷文件**（`docs/dev-ops/archive-scale.md:43,100`），磁盘必然随时间无界增长直至写满宕机。

---

## 3. 目标高并发隔离与背压架构设计 `[PROPOSED]`

```mermaid
flowchart TB
    subgraph INGRESS["入口限流与隔离（有界信号量 + 伙伴配额）"]
        I_AS2["AS2 业务入站池\n(独立配额 + 伙伴限流)"]
        I_MDN["AS2 异步 MDN 回调池\n(最高优先级, 与业务隔离)"]
        I_WH["Webhook 入站池\n(令牌桶 + 载荷上限)"]
    end

    subgraph EXEC["执行舱壁隔离 Bulkhead（严禁共用单线程/单槽位）"]
        P_SCHED["调度触发线程池 (8线程)\n仅轻量拉取/触发, 严禁同步网络I/O"]
        P_ACK["ACK 专用执行池 & 独立槽位\n(997 / 999 / Async MDN 优先级最高)"]
        P_BIZ["小报文业务池\n(850 / 855 / 856 / 810, 伙伴公平调度)"]
        P_LARGE["大文件流式专用池\n(846 Webhook/IMAP, 并发<=2, 独立临时卷)"]
        P_AI["AI & 对账后台低优先级池\n(独立舱壁, 永不影响交易通道)"]
    end

    subgraph DATA["优化存储与连接"]
        CACHE["伙伴/证书本地缓存\n(30s TTL + 变更事件主动失效)"]
        DB[("MySQL 8 主从\nHikariCP max=32~40\n按(partner,status,lease)联合索引")]
        OBJ[("对象存储 S3/OSS/MinIO\n(BlobStoragePort + 生命周期TTL自动清理)")]
    end

    I_AS2 --> P_BIZ & P_LARGE
    I_MDN --> P_ACK
    I_WH --> P_BIZ & P_LARGE
    P_SCHED --> P_ACK & P_BIZ & P_LARGE & P_AI
    P_ACK & P_BIZ & P_LARGE --> CACHE & DB & OBJ
```

---

## 4. 高可用（HA）与多实例部署阻断清单 `[VERIFIED]`

**当前真实判定：`单机架构，绝不可直接开启多实例部署（即使设置 edi.as2.cluster-mode=true）`**。

| 阻断项 | 当前源码实证 | 多实例故障后果 | 改造方案 |
|---|---|---|---|
| **1. `Inventory846Mapper.recover()` 全局误杀** | `Inventory846Service:115-118` 启动无条件重置全部 `PROCESSING`/`SENDING` | 节点 B 滚动发布或扩容瞬间杀掉节点 A 正在转换/发送的 187MB 846 | 引入 `owner`、`lease_until`、`fencing_token` 与 30s 心跳续租；移除全局启动重置 |
| **2. 本地磁盘配置与状态耦合** | `As2FileStore` 存 `identity.json`、`policies/*.json`、`order850/http/*.json`、`ai/*.json`、`events/`、`inbox/`，仅用 JVM `ReentrantLock` | `clusterMode=true` 仅关闭文件锁，多节点并发修改配置直接数据损坏；无共享存储时证书/策略分裂 | **配置与证书 100% 迁入 MySQL（带乐观锁 CAS）**；大报文/附件迁入 **`BlobStoragePort`（S3/OSS/MinIO）** |
| **3. 内存态组件跨节点失灵** | `InventoryFileDownloads`、`WorkflowPayloadDownloads`（内存 `HashMap` 下载票据）；`AiGatewayService`（内存熔断器/缓存）；`IncidentAiService`（内存故障列表） | 负载均衡到节点 B 出现 404 下载失败、AI 日预算与熔断各节点分裂 | 下载票据改签短效 HMAC 签名 URL（无状态）或存 DB；AI 熔断与预算读共享 DB 聚合 |
| **4. 停机优雅退出被破坏** | `start.sh:54` 用 `docker rm -f`（`SIGKILL`）；`X12Runtime:285`、`ArchiveService:39`、`EdiAgentService:1620` 调 `shutdownNow()`；`Inventory846Service:120` 无 `awaitTermination` | 每次发布强行掐断在途 AS2/HTTP/846 写入，制造大量 `UNCONFIRMED` | `start.sh` 改 `docker stop -t 70`；所有 Worker 统一注册至 Spring `SmartLifecycle` 优雅排空（60s 等待） |
| **5. 生产误开无锁 `ShadowInboxService`** | `application-prod.yml:67-68` 硬编码 `edi.shadow.enabled: true` | 多节点共享目录双读重复入库并无限堆积 `edi_task` | 生产默认 `false` |
| **6. 部署脚本与 Compose 配置严重失真** | `start.sh` 漏挂 `/data/edi` 且未透传 RBAC/代理/AI 环境变量；`docker-compose-app.yml` 缺 `prod` profile、DB 环境变量与 `/data/as2` 卷；`dev`/`prod` 环境变量名不统一（`SPRING_DATASOURCE_*` vs `DB_*`） | 按现有 Compose 直接启生产会默认连 `dev` 公网库且重建容器即丢全部证书/报文 | 统一环境变量契约；修复 `start.sh` 与 `docker-compose-app.yml` 并纳入启动自检 |

---

## 5. 压测基线缺口与必须建立的性能验收基准 `[UNKNOWN / PROPOSED]`

- **现状核实**：`docs/performance/loadgen.mjs` 仅执行只读 `GET` 请求循环，**尚未建立任何覆盖“MySQL 并发写入 + AS2 签名加密 + 187MB 846 全流式 + 故障注入”的真实压测基线**（所有生产 SLO 当前状态均为 `[UNKNOWN]`，严禁宣称已达标）。
- **Phase 1 上线前必跑压测清单**：
  1. **常规吞吐稳态测试**：2 实例集群 + 真实 MySQL 8，持续 2 小时 **50,000 份/日等效速率 + 峰值 20 TPS**（850+855+856+810+997 混合），验证 P95 < 1s、997 P95 < 5s、HikariCP 等待 < 50ms、零 `DuplicateKey`/`Deadlock` 异常丢失；
  2. **187MB & 500MB 846 极限流式测试**（Webhook + IMAP 双通道）：同步伴随 10 TPS 850+997 流量，验证 JVM 堆增量 < 256MB、Full GC = 0、997 延迟波动 < 20%；
  3. **滚动重启 + 强杀（Chaos）测试**：发送高峰期交替重启节点 A/B，验证零丢失、零双发、在途任务正确流转 `UNCONFIRMED` 或平滑接管。

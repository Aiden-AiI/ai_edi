# ai_edi 项目级失败条件与领域不变量（DOMAIN-INVARIANTS.md）

本文件定义 `ai_edi` 的 **Project Failure Definition** 及与真实代码/数据库强绑定的领域不变量。所有 Reviewer 必须优先围绕这些失败条件审查变更，而非仅停留在语法或表面风格。

---

## 1. 五大项目级失败条件（Project Failure Definition）

### 1.1 业务失败（Business Failure）

| 失败类型 | 具体表现与 `ai_edi` 场景 | 核心守护点（真实代码/表） |
| --- | --- | --- |
| **EDI 报文丢失** | AS2 验签解密后未落盘或未写入 `edi_850_inbox` / `edi_as2_event_index` 即返回成功 MDN；异步处理异常后任务既无重试也无异常单 | `As2Runtime`、`Order850Runtime`、`edi_850_inbox`、`edi_as2_event_index` |
| **重复业务订单 / 重复下游交付** | 同伙伴同环境同订单号被二次推送到分销平台（OMS）；`UNCONFIRMED` 任务被调度器自动重发；批量组合变化绕过幂等键 | `Order850Database`、`edi_850_job`、`edi_850_attempt`、`OrderSyncResponsePolicy` |
| **重复发送出站报文** | 855/856/810/846 在双击、多实例并发或租约过期后向分销商发送两份内容相同或冲突的 X12 报文 | `Order855Service`、`Order856Service`、`Invoice810Service`、`Inventory846Service`、`SafeReplayService`（`(org_id, idempotency_key)` 唯一键） |
| **交易伙伴或环境路由错误** | 测试（`T`）与生产（`P`）环境混用或覆盖；AS2-From/AS2-To 或 ISA/GS 标识错配导致报文路由到错误伙伴；846 IMAP 邮件主题零匹配或多匹配误发 | `OutboundSendPolicy`、`edi_order855_job` / `edi_order856_job` 唯一键 `(partner_code, environment, ...)`、`Inventory846ImapService` |
| **错误报文版本或 Mapping** | 错误 X12 版本（如 `00401`/`004010` 混用）、使用未发布草稿 MAP、覆盖历史已冻结报文（frozen X12）、810 金额/税费重算误差或与 850/856 核对失效 | `WorkflowDesignService`、`WorkflowMappingService`、`edi_workflow_mapping`、`PartnerGuideEvaluator`、`Invoice810Service` |
| **报文内容截断或篡改** | 846 大文件读取截断、字符编码转换破坏定界符、静默丢弃明细行（PO1/HL/IT1/LIN） | `Inventory846Converter`、`Inventory846Service`、`StaediTranslationService` |
| **ACK/MDN 与原始交易错配** | 997 的 AK1/AK2/AK9 控制号或组号错误关联到其他伙伴/单据；异步 MDN `Original-Message-ID` 匹配错误；将传输层 MDN 误判为业务层 997 | `X12Runtime`、`FunctionalAckPolicy`、`As2AsyncMdnCoordinator`、`edi_as2_async_mdn` |
| **通信成功误视为业务成功** | HTTP 200 或同步/异步 MDN `processed` 被直接标为订单已确认/发票已结算；997 拒收（R）或部分接受（E/P）被吞掉 | `OrderSyncResponsePolicy`、`FunctionalAckPolicy`、`DocumentReconcileService` |
| **无法确认的交易被误标成功** | 网络超时、响应体异常、HTTP 5xx 或租约过期后标记为 `SYNCED` / `SENT`，或直接允许自动重发 | `Order850Runtime`、`As2AsyncMdnCoordinator`（`UNCONFIRMED` / `MDN_TIMEOUT` 铁律） |
| **失败交易无法恢复或追溯** | 未落盘原始字节/MDN/997 存档；异常未入 `edi_exception_case`；缺少人工核对审计（`evidence`）或重放审计（`edi_replay_audit`） | `ExceptionHubService`、`SafeReplayService`、`WorkflowPortArchive`、`As2TraceService` |

### 1.2 协议失败（EDI Protocol Failure）

- **ANSI X12 解析与生成**：ISA 定长 106 字节结构、ISA11/ISA15（`T`/`P`）/ISA16 分隔符、GS/ST/SE/GE/IEA 段计数与控制号一一对应；不破坏伙伴自定义元素分隔符（`*`）、段结束符（`~`）与子元素分隔符（`>`）。
- **997 协议边界**：严格按伙伴协议生成与追踪 997；**绝对禁止对收到的 997 再次回复 997**（防无限风暴）；区分 MDN（AS2 传输回执）与 997（X12 功能确认）。
- **AS2 密码学与互操作**：
  - 签名算法（SHA-256 / RSA / ECDSA）与加密算法（AES128_CBC 等）、压缩先后顺序（`compressBeforeSigning`）与伙伴配置严格一致；
  - 严格校验 MIC 与 `Original-Message-ID`；
  - **双证书轮换回退（历史 P0 缺陷教训）**：`SynchronousAs2Channel` 与 `StreamingAs2Channel` 在多验证证书（`peerAliases`）遍历验签时，若某证书返回失败 MDN 且未落盘（`!persisted.get()`），必须继续尝试下一验证证书，严禁首证书失败即提前返回；
  - 伙伴出站 HTTP `Authorization` 头（Basic/Bearer）在同步与流式通道均须一致传递；
  - 重复 `Message-ID` 须基于共享存储（`edi_as2_inbound_dedup`）重放原始 MDN 回执，不得重复入队业务单据；
  - 异步 MDN 的 `Receipt-Delivery-Option` 仅在白名单内回推，超时进入 `MDN_TIMEOUT` 且不自动重发。
- **字符编码与大文件流式协议**：X12 使用 ASCII/UTF-8 明确编码；846（187MB–256MiB）入站/出站与 MIME 签密/压缩/解压全程流式，并强制校验 `maxInboundBytes` 与 `maxDecompressedBytes`（防解压炸弹）。
- **未来协议扩展边界**：当前主线已落地 AS2 + ANSI X12 + IMAP（846 附件）+ HTTP Webhook/REST；若后续引入 EDIFACT / FTP / SFTP 通道，须沿用同一套流式、幂等、MDN/ACK 隔离与 `UNCONFIRMED` 铁律。

### 1.3 工程可靠性失败（Engineering Reliability Failure）

- **多实例并发竞态（HA）**：
  - 定时任务（`CertificateExpiryScanner`、`DocumentReconcileService`、`As2AsyncMdnCoordinator`、`Order850Runtime` 调度等）在多副本部署时必须通过数据库租约/条件抢占（如 `acquireReceive` / `claimOutbox` / `edi_850_dispatch_slot`）互斥执行，并在 `finally` 中释放；
  - 共享配置或运行态（如 `IncidentAiService` Playbook、会话、AS2 去重）严禁仅缓存于单机内存而不回源刷新（防多实例写覆盖或状态漂移）；
  - 并发更新须带 CAS / 拥有者校验（`owner` + `lease`），旧执行者在租约过期后严禁回写覆盖新状态。
- **事务边界铁律**：**严禁在数据库事务内发起外部 HTTP、AS2、IMAP、DingTalk 或大模型网络调用**。标准模式为「事务内抢占租约/并发槽 → 提交事务 → 事务外执行网络 I/O → 独立短事务带拥有者条件回写」。
- **状态机合法性**：
  - 850：`QUEUED/PENDING → IN_FLIGHT → SYNCED | ERROR | UNCONFIRMED`；`UNCONFIRMED` 只能经人工核对（5–1024 字 `evidence` + `confirmed=true`）转为 `SYNCED` 或 `ERROR` 后再由人工触发重试；
  - 异步 MDN：`WAITING_MDN → MDN_CONFIRMED | MDN_FAILED | MDN_TIMEOUT`；`MDN_TIMEOUT` 严禁自动重发；
  - 846 质量闸门：`BLOCKED` 状态严禁被自动重试绕过，必须经授权人工放行并留审计记录；
  - 安全重放：仅 `ErrorCodePlaybookCatalog` 明确标注 `replayable=true` 的错误码允许重放，且必须先抢占 `edi_replay_audit(org_id, idempotency_key)` 唯一键。
- **有界资源与防泄漏**：
  - 线程池与队列必须有界（如 `EDI_ORDER850_GLOBAL_CONCURRENCY=8`、`PER_PARTNER=2`、`QUEUE_CAPACITY=64`、`RECEIVE_CONCURRENCY=8`，满载返回 `503 + Retry-After`）；
  - 所有文件流、HTTP 响应流、JDBC 连接、KeyStore/Zip 流必须 `try-with-resources` 关闭；
  - 数据库分页必须限制 `page` / `size` 上限（如 `size <= 100`），列表查询禁止拉取 `LONGTEXT` 原始报文正文；
  - Hikari 连接池必须挂在 `spring.datasource.hikari` 下（`DataSourcePoolBindingTest` 持续守护）；
  - 重启恢复必须支持游标分批（如 `AiTaskRecoveryService` 每批 200 条）且优雅停机窗口（`timeout-per-shutdown-phase: 65s`）与 HTTP 超时（60s）匹配。

### 1.4 安全失败（Security Failure）

完整安全基线见 [SECURITY-REVIEW.md](SECURITY-REVIEW.md)，核心必拦不变量包括：

- **管理接口鉴权闭合**：`AdminAccessFilter.shouldNotFilter` 仅允许精确枚举匿名登录/注册/登出/自查端点，严禁宽泛前缀放行（防止 `/api/admin/auth/local/change-password` 等写端点绕过认证与同源校验）；
- **强制改密闭合**：本地账号 `mustChangePassword=true` 时，除改密接口外一律 `403 (8006)`；
- **全链路伙伴隔离（多租户/防 IDOR）**：`PartnerScopeFilter` 必须下推到 SQL 分页与统计层（严禁先分页再内存过滤导致分页断层或泄露 `total`/`counts`），并且所有列表、详情、trace、reconcile、下载、重放接口均须校验 `partnerScopes`（空集合 fail-closed）；
- **防 SSRF 与防重定向**：AS2 异步 MDN 回调（`As2CallbackUrlPolicy`）、Webhook/REST 外部调用、外部 MCP 地址必须校验协议/主机/私网与云元数据网段（`169.254.169.254`、`100.64.0.0/10`、`fc00::/7`、环回/私网 DNS），且 `HttpClient` 强制 `Redirect.NEVER`；
- **AI 与 MCP 最小权限**：外部 MCP 服务端自报 `readOnlyHint=true` 不得直接授权；写工具必须同时满足可信配置白名单 + `WRITE_AUTHORIZED` 调用上下文；所有发往大模型的内容必须经 `AiGatewayService` 与 `DataGovernanceRedactor` 脱敏且严禁发送整份原始报文或密钥。

### 1.5 产品与架构失败（Product & Architecture Failure）

- **DDD 依赖方向**：`ai-edi-app → trigger / infrastructure`，`trigger → case → domain → types`，`infrastructure → domain`。`PersistenceLayerArchitectureTest` 必须 100% 通过。
- **SQL 归属边界**：所有 SQL 语句与 `JdbcTemplate` 仅允许出现在 `ai-edi-infrastructure/src/main/java/com/yt/ai/infrastructure/dao/` 及 MyBatis XML 中。
- **主流程去 AI 依赖**：AS2 / X12 / MAP / 控制号 / 997 / 846 闸门 / 850 风控默认规则 / 对账在 `edi.ai.enabled=false` 时 100% 确定性可用（`AiOffRegressionTest` 必须通过）。
- **双份 DDL 基线一致**：`ai-edi-infrastructure/src/main/resources/db/*.sql`、`docs/dev-ops/mysql/sql/*.sql`、`SchemaGuard.REQUIRED_TABLES` 三处同步，保持 MySQL 8 与 H2（`MODE=MySQL`）兼容，且通过 `scripts/check-schema-baseline.py`。生产环境 `schema-init-enabled=false`、`schema-guard-enabled=true`（缺失表 fail-closed）。
- **前端与仓库边界**：前端只改 `frontend/ai-edi-frontend/`；禁止提交 `ai-edi-app/target/classes/static/` 及根目录 `apps/`、`package.json`、`package-lock.json`、`AGENTS.md`。
- **通用工作流 V1 隔离边界**：`gw_v1_*` / `genericworkflow/v1` 未经明确授权与完整验收前保持 Feature Flag 隔离，不得无意接管或破坏现有 850/855/856/846/810 生产链路。

---

## 2. 审查核对速查表（按核心模块）

| 修改触及模块 | 必查不变量 |
| --- | --- |
| `as2/`、`transport/as2/`、`As2AsyncMdnCoordinator` | 签名/加密/MIC/双证回退、重复 Message-ID 回执重放、异步 MDN 防 SSRF + `Redirect.NEVER`、`MDN_TIMEOUT` 不自动重发、流式体积/解压上限 |
| `x12/`、`translation/` | 信封控制号唯一与一致、997 不回 997、MDN 与 997 分离、伙伴实施指南（IG）校验确定性 |
| `order850` / `order855` / `order856` / `invoice810` | `(partner_code, environment, biz_key)` 唯一约束、事务外网络调用、租约与旧拥有者防覆盖、`UNCONFIRMED` 人工核对、810 金额/数量三单核对 |
| `inventory846/` | <=256MiB 全程流式、质量闸门不可绕过、IMAP 主题唯一匹配与异常隔离（quarantine） |
| `auth/`、`governance/`、`webhook/`、`AdminAccessFilter` | 精确匿名白名单、`mustChangePassword`、RBAC 权限点 + 审计落库、SQL 下推 `partnerScopes`、Webhook Bearer + 可信代理 + CIDR 白名单 |
| `ops/`（`SafeReplayService`、`DocumentReconcileService`、`CertificateExpiryScanner`） | `replayable=true` 门禁、`(org_id, idempotency_key)` 防双击、定时任务分布式租约、告警去重 |
| `ai/`、`EdiAgent*`、`ExternalMcp*`、`IncidentAiService` | `AI_OFF` 降级、`AiGatewayService` 限流/熔断/预算、`DataGovernanceRedactor` 脱敏、MCP 不可信自报权限防护、ActionCard 需人工确认执行 |
| `infrastructure/dao/`、`db/*.sql`、`docs/dev-ops/mysql/sql/` | 参数绑定/列名白名单、MySQL 8 与 H2 兼容（禁止 MySQL 8 不支持的 `CREATE INDEX IF NOT EXISTS` 直接落入运维 SQL）、双份基线 + `SchemaGuard` |

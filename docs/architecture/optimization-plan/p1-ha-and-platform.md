# P1 优化设计：多实例高可用、通用工作流产品化与安全隔离

> 目标：将 `ai_edi` 从单实例文件耦合架构演进为支持水平扩展、配置化扩展新单据、通信证书可平滑轮换、权限数据严格隔离的企业级平台。

---

## P1-1：多实例高可用与无状态化（R013 完整解耦）

### 1. 代码现状调研（6 处单实例硬耦合点）

| 序号 | 现状组件与文件 | 单实例耦合点 | 多实例并发故障风险 |
| --- | --- | --- | --- |
| 1 | [ConfigurationWriterLease.java](../../../ai-edi-app/src/main/java/com/yt/ai/as2/ConfigurationWriterLease.java) | 启动时通过 `As2FileStore.tryLease("config-writer.json")` 对本地目录加独占文件锁（第 24–27 行） | 第二个应用实例直接启动失败（设计上显式禁止共享目录多写） |
| 2 | [AdminSessionStore.java](../../../ai-edi-app/src/main/java/com/yt/ai/auth/AdminSessionStore.java) | `ConcurrentHashMap<String, Session>` 仅存于单机 JVM 内存（第 30 行） | 多副本负载均衡下用户请求被踢出（403）；重启全员掉线 |
| 3 | [As2Runtime.java](../../../ai-edi-app/src/main/java/com/yt/ai/as2/As2Runtime.java) | JVM 内 `receiveLocks[256]`（第 122 行）、`synchronized event(...)`（第 640 行）、本地磁盘 `As2FileStore` | 双实例同时收到同 `Message-ID` 重传无法互斥；节点 A 落盘的原文节点 B 读不到 |
| 4 | [Inventory846Service.java](../../../ai-edi-app/src/main/java/com/yt/ai/inventory846/Inventory846Service.java) | 单机 `AtomicBoolean busy` + `Executors.newSingleThreadExecutor()`（第 79–81 行）+ 本地 `Inventory846Files` | 两实例同时捞取同一 `RECEIVED/QUEUED` 846 任务并发转换/发送 |
| 5 | [IncidentAiService.java](../../../ai-edi-app/src/main/java/com/yt/ai/as2/IncidentAiService.java) | `ai/incident-playbooks.json` 本地 JSON 文件与 `volatile List<Incident>` 内存快照（第 70、87 行） | 多实例诊断结果不一致、覆盖写丢失 |
| 6 | [WorkflowRepository.java](../../../ai-edi-domain/src/main/java/com/yt/ai/domain/genericworkflow/WorkflowRepository.java) | V1 注释明确声明单实例独占锁，无分布式 `owner/lease`（第 8 行） | 多实例触发 V1 恢复（`recover`）冲突 |

### 2. 分布式无状态改造设计

```mermaid
flowchart LR
    LB["负载均衡器 (Nginx / Ingress)"] --> N1["ai-edi 实例 1 (无状态)"]
    LB --> N2["ai-edi 实例 2 (无状态)"]
    N1 --> DB["MySQL 8 (会话/租约/幂等锁/索引/审计)"]
    N2 --> DB
    N1 --> BLOB["BlobStoragePort (LocalFS / S3-OSS)"]
    N2 --> BLOB
```

1. **分布式租约与任务抢占统一底座（基于 `edi_job_lock`）**：
   - 新增通用 `DistributedLeaseService`（复用/增强现有 `edi_job_lock` 表与 CAS 更新），提供 `tryAcquire(lockName, ownerId, ttlMs)`、`renew(lockName, ownerId, ttlMs)`、`release(lockName, ownerId)`。
   - **846 / 855 / 856 / 810 轮询器**：统一引入 `owner` 与 `lease_until` 字段，调度拉取采用 `UPDATE ... WHERE status='RECEIVED' AND (lease_until IS NULL OR lease_until < now) LIMIT 1` 抢占，消除 `AtomicBoolean` 单机锁。
   - **AS2 入站去重互斥**：在数据库新增 `edi_as2_inbound_dedup(partner_code, message_id PK, event_id, payload_hash, status, reply_blob_key, updated_at)`，以唯一键插入作为分布式互斥锁；重复 `Message-ID` 直接从共享存储读取原 MDN 重放，冲突内容返回否定 MDN。
   - **废弃启动独占写锁**：移除对本地 `config-writer.json` 的全局启动阻塞（当配置模式切换为 `cluster` 时允许多个无状态节点并发启动，配置写操作改用数据库乐观锁 `revision` 校验）。
2. **统一二进制与大文件对象存储端口（`BlobStoragePort`）**：
   - 在 `ai-edi-domain` 定义 `BlobStoragePort`：`put(key, InputStream, contentLength)`、`open(key)`、`exists(key)`、`delete(key)`、`stat(key)`；默认提供 `LocalFsBlobStore`（保持单机零外部依赖开发体验），生产可选启用 `S3OssBlobStore`（兼容阿里云 OSS / MinIO / AWS S3，流式分片上传大 846 文件）。
   - **平滑迁移三步走**：
     1. **阶段 A（双读单写）**：新文件写入 OSS/S3，读取时先查 OSS 再回落本地 `data/as2`；
     2. **阶段 B（后台补齐）**：运行一次性 CLI/任务将历史文件同步至 OSS 并校验 SHA-256；
     3. **阶段 C（切主无状态）**：关闭本地磁盘读取回落，多副本滚动上线。
3. **会话与 AI 诊断记录下沉 MySQL**：
   - `AdminSessionStore` 抽象为接口，提供 `JdbcAdminSessionStore` 实现（对应 `edi_auth_session` 表，支持集群共享登录态、过期清理与管理员强制踢人）；
   - `IncidentAiService` 的播放手册 `edi_ai_incident_playbook` 与事件快照下沉 MySQL 表，淘汰 `ai/incident-playbooks.json` 整文件覆盖写。

---

## P1-2：通用 EDI 工作流（Generic Workflow V1）前后端贯通与产品化

### 1. 代码现状定位
- [V1WorkflowController.java](../../../ai-edi-app/src/main/java/com/yt/ai/genericworkflow/v1/V1WorkflowController.java) 已在 `/api/admin/generic-workflows/v1` 实现基于 MySQL `gw_v1_*` 表的发布、停用、运行、执行历史、尝试明细、断点恢复（`resume`）、人工对账（`reconcile`）与故障恢复（`recover`），但受开关 `edi.generic-workflow.v1.enabled` 控制（默认关闭），且异常处理器未返回统一的 `Response<T>` 信封。
- 前端 [genericWorkflows.ts](../../../frontend/ai-edi-frontend/apps/web/src/services/genericWorkflows.ts) 仍指向旧版基于本地文件的 `/generic-workflows/**` Mock 测试接口，设计器属性面板仍需手写 JSON。

### 2. 产品化演进规划
1. **API 契约对齐与补齐**：
   - 统一 `V1WorkflowController` 返回 `Response<T>` 标准信封；
   - 补齐 V1 缺失端点：`GET /v1/workflows`（按伙伴列出流程与发布版本）、`GET /v1/templates`（810/850/855/856/846/860/865 标准模板）、`GET /v1/executions/{id}/artifacts/{artifactId}`（受 `DataGovernanceRedactor` 脱敏与 `partnerScopes` 校验的制品读取）。
2. **前端工作流设计器升级**：
   - 将 `GenericWorkflowDesigner.tsx` 切换至 V1 后端，与现有专用工作流在「工作流」页面统一视图展示（标明引擎版本 `固定引擎` / `V1 编排引擎`）；
   - 为 MAP 节点直接嵌入现有 `VisualMappingEditor.tsx`（拖拉连线 + 模板预览），替代纯文本 JSON 输入；
   - 新增「执行审计与人工对账抽屉」：当流程停在 `UNCONFIRMED` 或 `WAITING_EXTERNAL` 时，展示已落盘请求/尝试日志，支持运维填写核对凭证后点击「确认成功并继续（`reconcile -> resume`）」或「确认失败终止」。
3. **新业务单据准入标准**：明确后续新增单据（如 `860` 订单变更、`865` 变更确认、`940/945` 仓储单据）全部基于 Generic Workflow V1 配置实现，不再新增独立的硬编码 `*Service` + `*Mapper`。

---

## P1-3：伙伴通信安全与证书运维闭环

### 1. 现状缺口
- `SynchronousAs2Channel` 仅基于对端 AS2 ID + 公钥 + IP 白名单校验，暂不支持 HTTP 出入站 Basic/Bearer Auth 与客户端证书（mTLS）；
- [SynchronousAs2Channel.java](../../../ai-edi-infrastructure/src/main/java/com/yt/ai/infrastructure/transport/as2/SynchronousAs2Channel.java) 第 85 行固定使用 `SHA256withRSA` 校验证书与私钥匹配，若引入 ECDSA 证书会失败；且一次只向 `KeyStore` 写入单个 `peer` 公钥（第 101 行），缺少对数据库 `edi_certificate` 中 `PARALLEL`（并行期）证书的双轨加载；
- 出站推送内部系统 HTTP 接口时仅保存请求快照，未归档脱敏后的真实 HTTP 响应体，导致排障与 `refresh-result` 依据受限。

### 2. 优化方案
1. **双轨证书无感轮换（Zero-Downtime Cert Rotation）**：
   - 改造 `SynchronousAs2Channel` 与 `As2Runtime.channel(partner)`：读取伙伴全部 `ACTIVE` 与 `PARALLEL` 状态公钥；
   - 入站验签按 `peer-active` / `peer-parallel` 依次验证（允许伙伴提前切换新证或延迟切换）；出站加密优先使用 `ACTIVE` 公钥；
   - 私钥校对支持按证书公钥算法自适应选择签名算法（`RSA` → `SHA256withRSA`，`EC` → `SHA256withECDSA`）；
   - 前端「告警与证书」页支持一键发起「上传并行新证 → 测试验签 → 切换主证 → 退役旧证」四步向导。
2. **AS2 HTTP 层认证与 mTLS 支持**：
   - 伙伴通信策略扩展 `outbound_http_auth`（`NONE` / `BASIC` / `BEARER` / `MTLS`，秘密凭据加密引用存储）与 `inbound_http_auth` 校验，满足严苛分销商网关准入。
3. **出站 HTTP 响应原文留痕**：
   - 在 850 推送网关（`OrderHttpGateway`）及 V1 `HttpConnector` 收到 HTTP 响应后，经脱敏规则处理并截断至 64KB 存入尝试快照表，打通 `Order850OperationsController.refreshResult` 的完整依据链路。

---

## P1-4：独立账号体系与全链路 `partnerScopes` 数据隔离（解耦 OA）

> 说明：遵照当前优先级安排，本项**暂不对接企业 OA**，优先补齐 `ai_edi` 自有账号管理与既存 RBAC 接口的数据越权防线；同时按之前设计的双模隔离规范预留 `auth_source`，确保未来零返工接入 OA。

### 1. 现状代码安全隐患（调研实证）
- **列表接口伙伴越权缺口**：目前仅 [PartnerConfigurationController.java](../../../ai-edi-trigger/src/main/java/com/yt/ai/trigger/http/PartnerConfigurationController.java)（第 31–35 行）和 [ExceptionHubService.java](../../../ai-edi-app/src/main/java/com/yt/ai/ops/ExceptionHubService.java)（第 141–143 行）对列表查询应用了 `partnerScopes` 过滤；其余高频列表接口在未传 `partner` 参数时均会返回全量伙伴数据：
  - `Order850OperationsController.jobs` / `sources`
  - `ConfirmationRecordsController.page`
  - `ShipmentRecordsController.page`
  - `Inventory846Service.page`
  - `AdminQueryService.listMessages`
- **空集合归一为 `*` 的隐藏风险**：[RbacPolicy.java](../../../ai-edi-domain/src/main/java/com/yt/ai/domain/governance/service/RbacPolicy.java) 第 44–60 行 `normalizeScopes(List<String> scopes)` 在传入空集合 `[]` 时返回 `Set.of("*")`（全量权限），未来对接外部权限或创建未授权用户时极易引发越权。

### 2. 优化设计
1. **全链路强制 `partnerScopes` 过滤**：
   - 统一抽出 `PartnerScopeFilter.allowedPartners(AdminPrincipal, String requestedPartner)`：
     - 若用户指定了 `partner` 参数但不在 `principal.partnerScopes()` 内 → 立即抛 `OpsForbiddenException`（返回 `8005`）；
     - 若未指定 `partner` 且非 `*` 权限 → 将 `principal.partnerScopes()` 下推到 MyBatis / JDBC `IN (...)` 条件；**若范围为空集合 → 直接返回空页，绝不回退全量查询**。
   - 修复 `RbacPolicy.normalizeScopes`：区分「显式通配符 `["*"]`」与「空集合 `[]`」（默认拒绝所有伙伴 `Set.of()`）。
2. **EDI 独立注册/登录与账号治理先行落地**：
   - 新增 `edi_auth_user`（含 `auth_source='LOCAL'`）、`edi_auth_invite`、`edi_auth_session` 三张表（DDL 见 `dual-auth-oa-design`）；
   - 实现 `PasswordHasher`（JDK 17 `PBKDF2WithHmacSHA256` + 210,000 次迭代 + 防枚举虚拟耗时）、`LocalAuthService`（支持自助注册+管理员审批 / 邀请码注册、5 次失败锁定 15 分钟、首启管理员初始化、强制改密与踢下线）；
   - 在 `LoginPage.tsx` 与 `GovernancePage.tsx` 新增独立登录/注册页与用户审批/邀请码管理标签页。当未来需要接入企业 OA 时，仅需打开 `edi.auth.mode=HYBRID` 或 `OA`，底层模型无需改动。

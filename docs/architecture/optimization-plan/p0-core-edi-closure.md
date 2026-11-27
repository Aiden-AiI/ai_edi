# P0 优化设计：替代知行之桥核心闭环

> 目标：补齐自研 EDI 平台全面替代商业软件（知行之桥）所需的协议完整性、全单据闭环、自动化接入与跨单据对账防线。

---

## P0-1：异步 MDN（Async MDN）与大文件流式入站防护

### 1. 代码现状定位
- [SynchronousAs2Channel.java](../../../ai-edi-infrastructure/src/main/java/com/yt/ai/infrastructure/transport/as2/SynchronousAs2Channel.java)：
  - 第 49 行硬编码 `MAX_BYTES = 8 * 1024 * 1024`（8 MiB）。
  - 第 155–156 行对携带 `Receipt-Delivery-Option` 的入站异步 MDN 请求直接抛出 `UnsupportedOperationException("Async MDN is not implemented by this adapter")`。
  - 第 246–253 行 `sendFile` 已通过 `FileDataSource` 支持最大 2 GiB 出站流式加密签名发送，但第 275–324 行 `sendRequest` 仍固定走 `client.sendSynchronous(...)` 等待同步 HTTP 响应中的 MDN，大文件或慢伙伴场景极易 HTTP 超时落入 `UNCONFIRMED`。
- [As2Controller.java](../../../ai-edi-app/src/main/java/com/yt/ai/as2/As2Controller.java)：
  - 第 169–183 行 `/api/as2/receive` 使用 `request.getInputStream().readNBytes(MAX_BYTES + 1)` 将整包报文直接读入 JVM 堆内存，无流式临时文件落盘与解压后字节上限保护。
- [As2Runtime.java](../../../ai-edi-app/src/main/java/com/yt/ai/as2/As2Runtime.java)：
  - `sendInventoryFile`（第 540–550 行）与 `dispatch`（第 554–597 行）仅处理同步 MDN 回调，缺少异步等待态（`WAITING_MDN`）及独立的 MDN 异步回调接收端点。

### 2. 目标架构与状态流转

```mermaid
sequenceDiagram
    participant Partner as "交易伙伴 AS2 网关"
    participant Ctrl as "As2Controller (/api/as2/*)"
    participant Chan as "As2ProtocolChannel (流式 + 同步/异步)"
    participant DB as "MySQL (edi_as2_async_mdn / 业务Job)"
    participant Ops as "ExceptionHub & AlertDispatch"

    Note over Chan,Partner: 场景 A：我方出站请求异步 MDN
    Chan->>DB: "写入发送意图 + 记录 expected_mic & due_at"
    Chan->>Partner: "POST AS2 (Header: Receipt-Delivery-Option = selfPublicBaseUrl/api/as2/mdn)"
    Partner-->>Chan: "HTTP 200/202 空响应体"
    Chan->>DB: "状态置为 WAITING_MDN (严禁自动重发)"
    Partner->>Ctrl: "异步回推 POST /api/as2/mdn (multipart/report)"
    Ctrl->>Chan: "校验签名 / Original-Message-ID / MIC / Disposition"
    alt "校验通过且 processed"
        Chan->>DB: "更新事件 MDN_VERIFIED，推进 846/855/856 为 SENT"
    else "负向 MDN / MIC 不匹配 / 伪造"
        Chan->>DB: "标记 MDN_NEGATIVE 或 MDN_VERIFY_FAILED"
        Chan->>Ops: "写入异常中心 + 触发告警"
    end
```

```mermaid
stateDiagram-v2
    [*] --> SENDING
    SENDING --> MDN_VERIFIED: "同步 MDN 校验通过"
    SENDING --> WAITING_MDN: "异步模式收到 HTTP 200/202"
    SENDING --> UNCONFIRMED: "网络/响应异常 (禁止重发)"
    WAITING_MDN --> MDN_VERIFIED: "收到有效正向异步 MDN"
    WAITING_MDN --> MDN_NEGATIVE: "收到负向 MDN 或 MIC 不匹配"
    WAITING_MDN --> MDN_TIMEOUT: "超过 deadline 未收到回执"
```

### 3. 核心设计细则
1. **出站异步 MDN（Out -> Waiting -> Async Callback）**：
   - 当伙伴配置 `mdnMode = ASYNC` 时，要求本方 `As2Runtime.self()` 已配置合法 HTTPS/HTTP `publicBaseUrl`，出站请求自动附带 `Receipt-Delivery-Option: {publicBaseUrl}/api/as2/mdn`。
   - 新增持久化表 `edi_as2_async_mdn`，记录 `(id, org_id, partner_code, event_id, doc_type, job_id, message_id, expected_mic, require_signed_mdn, due_at, status, receipt_event_id, detail, created_at, updated_at)`；唯一键 `(partner_code, message_id)`。
   - 新增匿名协议入口 `POST /api/as2/mdn`（独立并发信号量与来源 IP 白名单校验，与 `/api/as2/receive` 共享安全基线）：
     - 解析 `multipart/report`（或经 `phase2` MDN 处理器验签），强制校核：`AS2-From / AS2-To` 匹配、`Original-Message-ID` 命中 `WAITING_MDN` 记录、签名证书匹配伙伴公钥（支持 `ACTIVE`/`PARALLEL`）、`Received-Content-MIC` 与发出的 `expected_mic` 一致。
     - 幂等防重放：若同一 `message_id` 已处于 `MDN_VERIFIED`，对重复到达的异步 MDN 直接返回 `200 OK` 并记录审计。
     - 同步驱动上游业务状态：更新 `edi_as2_event_index`、`edi_inventory846_job`、`edi_order855_job`、`edi_order856_job` 状态。
   - 超时巡检：`As2AsyncMdnTimeoutScanner` 定时扫描 `status='WAITING_MDN' AND due_at < now`，流转为 `MDN_TIMEOUT`，并调用 `ExceptionHubService.recordFailure(...)` 与 `AlertDispatchService`。
2. **入站异步 MDN 与防 SSRF 回调白名单**：
   - 伙伴表/策略配置显式字段 `allowed_async_mdn_urls`（或受限于 `partner.as2Url` 同源域名/白名单前缀）。
   - 入站请求携带 `Receipt-Delivery-Option` 时，**严禁无条件向请求头提供的任意 URL 回传 MDN**；必须在白名单内才接受，否则以 `RECEIVE_REJECTED`（HTTP 400/403）拒绝。
   - 校验通过并完成解密/验签/业务报文持久化后，向伙伴返回 `HTTP 200/202` 响应，同时事务性写入异步 MDN 投递任务表 `edi_as2_mdn_outbox`，由后台工作线程可靠投递并保留重试上限与 MDN 原文存档。
3. **大文件流式入站与解压炸弹防护**：
   - 抽取流式通道接口 `As2TransportChannel`（`SynchronousAs2Channel` 保留小文件/同步兼容，新增 `StreamingAs2Channel` 基于临时文件 `Path` 与 `BufferedInputStream`/`MimeBodyPart` 流式解析）。
   - `/api/as2/receive` 取消固定 `readNBytes(8MiB + 1)` 内存读取，改为按伙伴配置的 `max_inbound_bytes`（默认 8 MiB，大文件伙伴如 846/自定义可配置至 256 MiB / 512 MiB）流式写入受限临时文件并实时统计密文字节数。
   - **压缩炸弹防护**：包装 `ZLIB` 解压流 `BoundedInputStream`，严格限制解压后最大字节数（例如 `max_decompressed_bytes`，默认 512 MiB）与膨胀比阈值，超限立即中止流并清理临时文件。

### 4. 配置与验收门禁
- **配置项**：`edi.as2.async-mdn-timeout-minutes`（默认 30）、`edi.as2.max-inbound-bytes`（默认 8MiB，可按伙伴覆盖）、`edi.as2.max-decompressed-bytes`（默认 512MiB）。
- **验收**：1) 异步双向收发（含知行之桥联调模式）完整通过；2) 伪造 `Original-Message-ID`、篡改 MIC、未签名回执、非法 `Receipt-Delivery-Option`（SSRF 拦截）全部失败关闭；3) 200MB–500MB 文件入站/出站压测下 JVM 堆内存峰值平稳、无 OOM。

---

## P0-2：EDI 810 发票正式生产闭环

### 1. 代码现状定位
- [WorkflowMappingService.java](../../../ai-edi-app/src/main/java/com/yt/ai/workflow/WorkflowMappingService.java) 第 40–46 行限制 810 仅可在存在草稿 MAP 节点时做本地预览，「不能发布或发送」。
- [PartnerGuideSpec.java](../../../ai-edi-domain/src/main/java/com/yt/ai/domain/translation/model/valobj/PartnerGuideSpec.java)（第 113 行）与 `X12DictionaryCatalog.java`（第 22 行）已支持 `BIG/IT1/TDS` 等 810 核心段字典与指南校验骨架。
- 通用工作流 V1 已在隔离环境中验证 810 节点执行与本地 AS2 发送，但尚未与生产 Webhook、正式控制号、`997` 预期跟踪及前端页面打通。

### 2. 架构选型与落地设计
在实现路径上存在两条策略，规划采用**「双轨平滑收敛」**：
- **核心引擎共享**：直接复用 855/856 已验证可靠的 Webhook 鉴权（Bearer + IP/CIDR + 幂等键 `Idempotency-Key`）、`OutboundX12Envelope` 控制号分配、`997` 期望登记（`X12Runtime.outgoingEnvelope`）及 P0-1 的同步/异步 AS2 投递通道。
- **表结构与模块设计**：
  1. **表模型**（新增 `invoice810.sql`）：
     - `edi_invoice810_workflow(partner_code PK, enabled, revision, updated_at)`
     - `edi_invoice810_config(partner_code PK, enabled, auto_send, token_hash, require_order_match, amount_tolerance, updated_at)`
     - `edi_invoice810_job(id PK, partner_code, invoice_no, po_number, asn_number, idempotency_key, status, payload_json, x12_path, event_id, total_amount, line_count, detail, created_at, updated_at)`，唯一键 `(partner_code, invoice_no)` 与 `(partner_code, idempotency_key)`。
  2. **发票领域校验规则（`Invoice810Validator`）**：
     - 金额精确计算：统一采用 `BigDecimal`（禁止 `double`/`float`），校验 `sum(IT1_qty * IT1_unit_price) + sum(SAC_charges/allowances) + tax == TDS01`（总金额以分为单位整数输出或遵循伙伴小数精度）。
     - 跨单据业务防呆（按伙伴开关控制）：当配置 `require_order_match = true` 时，自动关联 `edi_order850_job` 与 `edi_order856_job`，拦截「未关联 PO」「开票数量大于已发货数量」「单价超出 850 订单容差」的错单，防止向客户错发账单。
     - X12 结构生成：支持 `BIG`（发票日期/号/PO 号）、`CUR`（币种）、`N1/N3/N4`（Remit-To / Bill-To / Ship-To）、`ITD`（账期）、`IT1/PID`（明细与商品描述）、`TDS`、`CAD`、`SAC`、`CTT`（行数校验）。
  3. **工作流解除限制**：修改 `WorkflowMappingService` 放开 810 正式发布，支持配置「Webhook → MAP → X12 → AS2」节点与端口输入/输出归档（`WorkflowPortArchive`）。
  4. **前端控制台**：在 `AppShell.tsx`「业务」分组新增 **发票记录（`#/invoices`）**（`InvoicesPage.tsx`），展示按伙伴/发票号/PO 号/状态/997 结果分页筛选、行明细与金额核对摘要、人工确认发送及安全重试（仅限 `SEND_FAILED`）。

### 3. API 契约清单
- `POST /api/webhooks/partners/{partnerCode}/invoice810`：内部 ERP 推送标准 `InvoiceDocument` JSON（幂等返回 202）。
- `GET /api/admin/invoices`：跨伙伴发票记录分页查询（受 `partnerScopes` 过滤）。
- `GET/PUT /api/admin/as2/partners/{code}/invoice810/config`：810 Webhook 配置与自动/手动发送开关。
- `POST /api/admin/as2/partners/{code}/invoice810/jobs/{id}/send`：人工确认发送（`UNCONFIRMED` 禁发）。

---

## P0-3：846 邮箱附件（IMAP）自动接入通道

### 1. 代码现状定位
- [Inventory846Service.java](../../../ai-edi-app/src/main/java/com/yt/ai/inventory846/Inventory846Service.java) 与 [Inventory846GateService.java](../../../ai-edi-app/src/main/java/com/yt/ai/inventory846/Inventory846GateService.java) 已完成 846 流式转换、`edi_inventory846_job` 状态机与发送前质量闸门，但入口仅有 `POST /api/webhooks/partners/{code}/inventory846`。
- 实际生产环境（见 `business-requirements.md` §5）存在内部系统通过邮件附件发送库存文件的传统流程，需要独立 IMAP 接入通道无缝复用现有管道。

### 2. 核心设计方案

```mermaid
flowchart TD
    IMAP["定时 IMAP 轮询 (持 DB 分布式锁)"] --> Auth["校验发件人白名单 & 文件夹"]
    Auth --> Filter["过滤正文/签名图/非 CSV 或 Excel 附件 & 大小上限"]
    Filter --> Route["按邮件 Subject 正则规则匹配伙伴"]
    Route -->|"匹配数 == 1"| Receive["流式落盘并调用 Inventory846Service.receive() (幂等键=mailbox+uidValidity+uid+attIdx)"]
    Receive --> Commit["DB 事务提交成功后推进 IMAP 游标"]
    Route -->|"0 匹配 或 多重匹配"| Quarantine["写入 edi_846_imap_quarantine 隔离区 + 异常中心 + 钉钉告警 (绝不猜测伙伴)"]
```

1. **数据表设计（`inventory846_imap.sql`）**：
   - `edi_846_imap_channel`：邮箱服务器（`host, port, ssl_mode, username, encrypted_password, folder, poll_cron, allowed_senders, allowed_extensions, max_attachment_bytes, subject_rules_json, enabled`）。密码通过现有 `CredentialCipher` 加密入库，前端脱敏展示。
   - `edi_846_imap_cursor`：`(channel_id, folder, uid_validity, last_uid, updated_at)`，仅在附件成功转存且 `Inventory846Service.receive()` 成功落库后更新游标；若中途失败，下次拉取仍可基于确定性幂等键安全补收。
   - `edi_846_imap_quarantine`：记录无法唯一路由或格式非法的邮件元数据（发件人、主题、附件名、原因码 `ZERO_MATCH` / `MULTI_MATCH` / `UNTRUSTED_SENDER` / `INVALID_ATTACHMENT`、`status: OPEN/ASSIGNED/DISCARDED`），管理员可在页面手动指派归属伙伴重新投递或丢弃。
2. **格式兼容与复用**：若附件为 `.xlsx`/`.xls`，流式或按行转换为标准 CSV 后复用 `Inventory846Service.receive()`，天然经过质量闸门（SKU 骤降/总库存波动/零库存占比拦截）与 P0-1 大文件异步 MDN 管道。
3. **前端交互**：在「库存同步」（`#/inventory`）页新增「邮箱接入与隔离区」标签页，支持维护 IMAP 通道、测试连通性（不暴露明文密码）、查看与处置隔离邮件。

---

## P0-4：跨单据全链路自动对账引擎（850 ↔ 855 ↔ 856 ↔ 810 ↔ 997）

### 1. 代码现状定位
- 目前 [Order850OperationsController.java](../../../ai-edi-app/src/main/java/com/yt/ai/as2/Order850OperationsController.java) 第 56–62 行仅在前端分页查看 `jobs` 时即时查询 `confirmations.currentStates(...)` 与 `shipments.currentStates(...)` 做展示，缺少：
  1. 定时全量对账任务；
  2. 基于伙伴 SLA（如 850 接收后 N 小时内未回 855、M 小时内未发 856）的超时预警；
  3. 跨单据数量/金额/品项一致性核对。

### 2. 对账规则矩阵与处理流程
新增 `DocumentReconcileService` 与表 `edi_doc_reconcile_issue`、`edi_doc_reconcile_report`：

| 规则码 | 触发条件（全部确定性计算） | 严重级别 | 联动动作 |
| --- | --- | --- | --- |
| `ACK855_OVERDUE` | `850` 已 `SYNCED` 超过伙伴 `doc_rule(855.ACK_DEADLINE_HOURS)` 且无有效 `855` 发送记录 | `WARN` / `CRITICAL` | 幂等写入 `ExceptionHubService` + 钉钉告警 |
| `ASN856_OVERDUE` | `850` 已确认接受且超过伙伴发货时限（或 `ship_no_later`），仍无 `856` 记录 | `WARN` | 写入对账异常 + 日报汇总 |
| `ASN856_QTY_MISMATCH` | 同一 PO 下累计 `856` 实发数量 > `850` 订购数量，或超过允差 | `CRITICAL` | 标红阻断异常 + 通知运维 |
| `INV810_AMOUNT_MISMATCH` | `810` 发票金额与 `850/856` 核算金额偏差超出 `amount_tolerance` | `CRITICAL` | 拦截开票/标红对账单 |
| `X12_997_OVERDUE_OR_REJECTED` | 出站 `855/856/846/810` 超过 `997` 时限未回或收到 `E/R` 拒收 | `CRITICAL` | 触发异常单与诊断提示 |

- **每日自动对账日报**：每日固定 Cron（如 `0 30 8 * * ?`）汇总前 24 小时各伙伴单据吞吐量、各阶段异常分布、超期未闭环清单存入 `edi_doc_reconcile_report` 并推送钉钉群（当 `AI_ON` 时可附加 1 段脱敏统计摘要，当 `AI_OFF` 时保留完整结构化报表）。
- **前端入口**：在「运行概览」与「订单同步」页展示对账状态徽标（`对齐` / `存在差异` / `超时未回`），点击直达差异明细与关联异常单。

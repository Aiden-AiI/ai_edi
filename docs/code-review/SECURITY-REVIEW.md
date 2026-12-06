# ai_edi 安全与 AI/MCP 专项审查规范（SECURITY-REVIEW.md）

本规范针对 `ai_edi` 的真实攻击面与历史安全修复经验制定，是 **R4 变更的强制审查清单**，也是 Security Reviewer 与 AI & MCP Reviewer 的直接依据。

---

## 1. 管理接口认证、会话与强改密边界

对应真实模块：`AdminAccessFilter.java`、`AdminAuthController.java`、`LocalAuthController.java`、`LocalAuthService.java`、`AdminSessionStore.java`、`OaAuthClient.java`、`PasswordHasher.java`。

必须逐项核对：
1. **生产环境零裸奔（Fail-Closed）**：`prod` profile 下若既未配置 `EDI_OA_BASE_URL` 也未配置 >=24 字符的 `EDI_AS2_ADMIN_TOKEN`，应用必须拒绝启动（`AdminAccessFilter` 构造器强制校验）。
2. **精确匿名放行清单（历史 P0 教训）**：`AdminAccessFilter.shouldNotFilter` **禁止**使用 `/api/admin/auth/` 宽泛前缀匹配；只能逐条显式放行真正需要匿名的端点（如 `login`、`logout`、`me`、`local/login`、`local/register`、`local/register-invite`、`dingtalk/` 回调），修改密码（`local/change-password`）和账号管理端点必须经过会话与同源校验。
3. **强制改密闭环**：`localAuth.mustChangePassword(account)` 为 true 时，会话访问除改密接口外的任何 `/api/admin/**` 必须返回 `403 (8006)`。
4. **抗时序攻击与防 CSRF/DNS Rebinding**：
   - Bearer Token 比对必须使用常量时间 `MessageDigest.isEqual`；
   - `sameOrigin(r)` 校验 `Origin` 与 `Host`；
   - 本地免登逃生舱仅在无 OA 且无 Token 时开放，且必须同时满足环回 IP + 无 `Forwarded`/`X-Forwarded-For` 头 + 环回 `Host` 头；
   - 生产会话 Cookie 必须 `HttpOnly` 且 `cookie-secure=true`。
5. **会话存储与密码学**：会话令牌落库仅存哈希（`token_hash`），绝不明文存储会话令牌或口令；密码哈希使用强加盐慢哈希（`PasswordHasher`）；OA 与本地账号通过 `auth_source` 隔离命名空间防抢注。

---

## 2. RBAC、多伙伴隔离（多租户防 IDOR）与审计日志

对应真实模块：`RbacInterceptor.java`、`RbacPolicy.java`、`RbacService.java`、`PartnerScopeFilter.java`、`AuditLogService.java`、`AdminMessageController.java`、`Order850OperationsController.java` 等所有业务 Controller。

必须逐项核对：
1. **默认最小权限**：未显式标注 `@RequirePermission` 的接口必须走 `RbacInterceptor.defaultPermission`，不得默认放行写操作；默认角色为 `VIEWER`。
2. **全链路伙伴隔离（历史 P0 教训）**：
   - 空 `partnerScopes` 必须 fail-closed（拒绝访问，不得退化为“全部伙伴”）；
   - 列表/分页/统计查询必须将 `allowedPartners` **下推到 SQL 层**，严禁先分页查 20 条再在内存中过滤（会造成分页丢失合法数据并泄露全局 `total`/`counts`）；
   - 按 ID / `messageNo` / `jobId` / `sourceId` / `exceptionId` 访问单条详情、trace、下载文件、人工核对（reconcile）或安全重放（replay）时，必须先查出目标记录的 `partnerCode` 并调用 `PartnerScopeFilter.requirePartner` 或 `RbacPolicy.canAccess` 校验，防止 IDOR 越权。
3. **高风险写操作审计不可绕过**：所有管理端 `POST`/`PUT`/`PATCH`/`DELETE` 操作必须写入 `edi_audit_log`（含 `DENIED` 与 `FAILED`），关键重放写入 `edi_replay_audit`。

---

## 3. AS2 传输、证书、Webhook 与防 SSRF

对应真实模块：`As2Runtime.java`、`SynchronousAs2Channel.java`、`StreamingAs2Channel.java`、`As2CallbackUrlPolicy.java`、`As2AsyncMdnCoordinator.java`、`WebhookNodeService.java`、`WebhookAccessPolicy.java`、`LegacyInboundAccess.java`、`CredentialCipher.java`。

必须逐项核对：
1. **生产入站安全默认值**：`allow-empty-cidr=false`、`allow-unsigned-inbound=false`、`allow-unencrypted-inbound=false`、`webhook.allow-anonymous=false`、`server.forward-headers-strategy=none`。禁止任何变更把生产默认值放宽为 true。
2. **Webhook 鉴权与 IP/CIDR 白名单**：
   - 来源 IP 先取真实 Socket 地址，仅当 Socket 对端命中显式配置的 `EDI_WEBHOOK_TRUSTED_PROXIES` 时才信任 `X-Forwarded-For`；
   - Token 校验走常量时间比对；未绑定或未发布的 Webhook 节点不得接受流量。
3. **AS2 异步 MDN 防 SSRF 与防重定向**：
   - 绝不无条件回调报文头 `Receipt-Delivery-Option` 指定的任意 URL，必须经 `As2CallbackUrlPolicy.validateAllowedCallback` 核对伙伴白名单（origin + path prefix）并拦截 `169.254.169.254`、`metadata.google.internal`、`0.0.0.0`、`100.64.0.0/10`、`fc00::/7`、环回及内网 DNS 解析、非标准数字 IP 与路径跳转（`..`/`%2e`/`\`）；
   - 发起异步 MDN 或外部回调的 `HttpClient` 必须强制 `HttpClient.Redirect.NEVER`（防止 302 跳转绕过白名单）。
4. **私钥、证书与凭据加密**：
   - `EDI_AS2_KEYSTORE_PASSWORD`、`EDI_AS2_ADMIN_TOKEN`、`DB_PASSWORD`、Webhook Token、IMAP 密码、AI API Key、钉钉签名密钥严禁硬编码、落明文日志或返回前端 API 响应；
   - 凭据落库必须走 `CredentialCipher` / `AiSecretVault` 加密；
   - 公钥证书上传须限制体积（<=64KB）并校验为有效单张 X.509 证书。

---

## 4. 注入、恶意报文与资源耗尽防护

1. **SQL 注入**：
   - MyBatis XML 严禁使用 `${...}` 拼接用户输入，统一使用 `#{...}`；
   - 专用 JDBC Mapper（`infrastructure/dao/`）业务值一律使用 `?` 参数绑定；动态统计列名/排序字段必须使用封闭静态白名单；
   - OpenObserve 等外部查询语言必须经独立标识符校验与字面量转义。
2. **XXE 与 XML 实体炸弹**：所有 XML 解析器（850/846/MAP 样本/模板解析）必须禁用外部实体、DTD 与外部 Schema（`disallow-doctype-decl=true`），严禁解析含 `<!DOCTYPE` / `<!ENTITY` 的输入。
3. **路径穿越与任意文件访问**：所有文件存储与下载（AS2 归档、846 CSV/X12 下载、工作流端口日志下载）必须对最终路径执行 `normalize()` 并断言 `resolved.startsWith(baseDir)`，严禁将用户传入的 `partnerCode`/`filename`/`id` 直接拼入文件路径。
4. **解压炸弹与超大报文 DoS**：
   - 846 上传严格执行 `max-upload-bytes`（默认 256MiB）与全程流式处理；
   - AS2 入站强制执行 `receive-concurrency` 信号量（满载 `503 + Retry-After`）、`maxInboundBytes` 与 `maxDecompressedBytes`，防止压缩比攻击耗尽堆内存或磁盘。

---

## 5. AI 安全、Prompt Injection 与 MCP 工具权限边界

对应真实模块：`AiGatewayService.java`、`DataGovernanceRedactor.java`、`DataGovernanceService.java`、`EdiAgentService.java`、`EdiAgentToolCatalog.java`、`AgentActionCardPolicy.java`、`ExternalMcpService.java`、`McpToolAuthorization.java`。

必须逐项核对：
1. **数据最小化与强制脱敏**：
   - 发往外部大模型前必须经过 `DataGovernanceRedactor`（默认 `REDACTED_ONLY`），屏蔽邮箱、手机号、密钥/令牌、客户敏感信息及价格明文；
   - 严禁把整份原始 X12/CSV（尤其 187MB 846）直接塞入 Prompt；只传递解析后的结构化摘要、差异与错误片段；
   - 严禁将密钥、私钥或 `Authorization` 头传入日志（`AiLogSanitizer` 守护）或模型上下文。
2. **MCP 工具最小权限与防自报欺骗（`ExternalMcpAuthorizationSecurityTest` 守护）**：
   - 远端 MCP 服务端自报 `annotations.readOnlyHint=true`（或字符串 `"true"`）**绝不能**单独授予 Agent 调用权限；
   - 所有可调用工具必须命中服务端受控配置的 `McpToolAuthorization` 白名单且与当前绑定 URL 一致（更换 URL 自动失效）；
   - 写工具必须同时具备白名单 `writeTools` 授权 **与** 服务端可信调用上下文 `AccessMode.WRITE_AUTHORIZED`；Agent 传入的参数（如 `{"accessMode":"WRITE_AUTHORIZED"}`）绝不能提升权限；
   - 权限被撤销后，在派发 `tools/call` 前必须重检配置（fail-closed）；读写分类重叠必须启动校验失败。
3. **防 Prompt Injection 导致越权写或误发报文**：
   - 来自交易伙伴的 X12 报文内容、邮件主题、异常堆栈和外部网页均属于**不可信输入**，绝不能直接触发配置修改、交易伙伴启用、846 闸门放行或业务报文重发；
   - AI 生成的任何状态变更建议（如配置草稿、映射修改、异常处理卡片 `AgentActionCard`）必须经由确定性校验 + 人工显式确认后，由确定性后端服务执行。
4. **预算、熔断与确定性降级**：所有 AI 调用必须经 `AiGatewayService` 计入 `daily-token-budget` 与熔断窗口；禁用或熔断时必须优雅退化到规则逻辑，不阻塞主链路。

---

## 6. 凭据与秘密扫描门禁

- 自动化扫描：`python3 scripts/check-database-secrets.py`（已接入 `scripts/ci.sh` 与 GitHub Actions）；
- 审查人工补充扫描：检查 Diff 中是否意外引入私钥块（`BEGIN PRIVATE KEY` / `BEGIN RSA PRIVATE KEY`）、Bearer/API Key 字面量、真实分销商生产 URL/AS2 ID/证书、或 `.env.local` / `data/as2/` 内容；
- 若发现真实密钥进入 Git 历史，立即判定 **P0 阻断** 并按 [docs/dev-ops/credential-rotation-runbook.md](../dev-ops/credential-rotation-runbook.md) 轮换凭据。

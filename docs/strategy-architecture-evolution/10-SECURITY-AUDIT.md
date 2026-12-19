# 10 — 安全性、权限隔离与多租户专项深度审计（Security Audit）

> **审计立场**：严格遵循 **Secure by Default（默认安全）** 与 **Fail-Closed（失败关闭）** 原则。所有安全缺陷均经源码静态核实（未向生产/外部系统执行攻击载荷），并区分 **内部单租户部署**、**集团多组织部署** 与 **对外多租户 SaaS** 三级安全基线。

---

## 1. 认证、授权与 7 处已核实跨伙伴 IDOR 漏洞 `[VERIFIED]`

当前系统**未引入 Spring Security**，而是通过自定义 `AdminAccessFilter` + `RbacInterceptor`（覆盖 `/api/admin/**`，排除 `/api/admin/auth/**`）实现鉴权与伙伴范围隔离。经逐端点审计，发现 **9 项严重越权与认证缺陷**：

### 1.1 7 处已核实跨伙伴 IDOR / Partner-Scope 绕过（P0）

| 编号 | 风险等级 | 漏洞接口与代码位置 | 绕过机制 `[VERIFIED]` | 业务危害 |
|---|---|---|---|---|
| **SEC-IDOR-01** | **CRITICAL (P0)** | `EdiReadToolController.java:43-62` (`POST /api/admin/ai/tools/order`, `/tools/order-logs`, `/connectors/mcp/order-logs`) | `RbacInterceptor:126-133` 将两 POST 降级为 `VIEW`，且 `extractPartner()` 只查 URL 路径与 Query，不读 JSON Body；控制器未调用 `PartnerScopeFilter` | 受限单伙伴 `VIEWER` 可通过 Body 传入任意 `partner` 窃取其他分销商订单与日志 |
| **SEC-IDOR-02** | **CRITICAL (P0)** | `AiWorkbenchController.java:24-60` (`GET/POST /api/admin/ai/activity`, `/analyses`, `/analyses/{id}`, `/order-logs`) | 省略 `partner` 参数或 Body 传入其他 `partner` 时，全链路零 `PartnerScopeFilter` 校验 | 跨伙伴泄露 AS2 事件、重复消息组、850 订单与 OpenObserve 日志 |
| **SEC-IDOR-03** | **CRITICAL (P0)** | `EdiAgentController.java:39-82`、`AgentRuntimeController.java:40-64`、`EdiAgentService.java:438-471, 892-1201`、`AgentMemoryService.java:47-89` | ① `Conversation` 无归属用户字段，任意用户可读写他人对话、SSE、Evidence、Plan；② 旧内置工具（`list_partners`, `get_partner_config`, `search_orders`, `search_order`, `get_order_status`, `check_partner_connectivity`）未校验 `PartnerScopeFilter`；③ `AgentMemory` 可任意查 `scope=PARTNER:<other>`；④ **`@Scheduled` 后台派发 `dispatchPending()` 时 `AdminPrincipalContext.current() == null`，而 `PartnerScopeFilter:16,29,35` 对 `null` 默认放行全部伙伴！** | 任意登录用户可借 AI 对话、记忆接口或异步任务恢复横向读取全平台所有交易伙伴敏感数据 |
| **SEC-IDOR-04** | **HIGH (P0)** | `FunctionalAckController.java:13-15` (`GET /api/admin/x12/acks?events=...`) | 无 `partner` 参数校验，无 `PartnerScopeFilter` | 跨伙伴枚举任意 997 确认明细与报错字段 |
| **SEC-IDOR-05** | **HIGH (P0)** | `IncidentAiController.java:16-33` (`GET /api/admin/ai/incidents`, `POST /scan`) | 不传 `partner` 时返回全部伙伴故障单 | 跨伙伴泄露故障诊断与历史报文异常摘要 |
| **SEC-IDOR-06** | **MEDIUM (P1)** | `PartnerConfigurationController.java:45-50` (`POST /api/admin/partners`) | `partnerCode` 在 JSON Body 中，`RbacInterceptor.extractPartner()` 返回空串 | 仅授权单伙伴的 `IMPLEMENTER` 可越权创建作用域之外的新伙伴 |
| **SEC-IDOR-07** | **MEDIUM (P1)** | `Inventory846ImapController.java:32-36` (`GET /api/admin/inventory846/imap/channels`) | 同类其余接口均调用 `requireAllPartners`，唯独列表接口遗漏 | 向受限 `VIEWER` 泄露所有伙伴 IMAP 服务器、账号、发件人与路由规则 |

### 1.2 认证、会话与默认权限 Fail-Open 缺陷
1. **[HIGH / P0] 未绑定 RBAC 的 OA 用户默认全伙伴可见（Fail-Open）**：`RbacPolicy.java:40-41` 对未配置角色绑定的 OA 员工返回 `ResolvedRole(VIEWER, Set.of("*"))`！全公司任意 OA 员工登录即可浏览全部交易伙伴的订单、发票与库存。**修复**：默认返回 `Set.of()`（零伙伴权限，须管理员显式分配）。
2. **[HIGH / P0] 本地认证在生产始终暴露 + 无开关无限流 + OA/Local 账号命名空间冲突**：
   - `AdminAccessFilter.java:82-90` 无条件放行 `/api/admin/auth/local/login|register|register-invite`，无生产禁用开关，无注册限流（匿名攻击者可无限灌爆 `edi_auth_user`）；
   - `AdminSessionStore.java:57-59` 对 OA 登录也硬编码 `authSource="LOCAL"`；`RbacService.java:31-45` 仅按 `account` 查角色，未区分 `authSource`，导致本地注册账号可与 OA 管理员命名空间碰撞。
3. **[MEDIUM / P1] OA 登录无防爆破限流（账号锁定 DoS）+ 静态盐 MD5**：`AdminAuthController.java:88-113` 无 IP/账号频控，攻击者发 5 次错密即可锁死公司 OA 管理员账号；`application.yml:35` 仓库内硬编码默认 `crypt-key: %^&*f1l5ds%3#cx`（OA 上游 MD5 协议限制，但密钥绝不应写死在默认配置中）。
4. **[MEDIUM / P1] 认证事件无审计 + 缺少 Bean Validation 实现**：`/api/admin/auth/**` 被 `RbacInterceptor` 排除，登录/失败/注册/改密完全不入 `edi_audit_log`；且缺少 `spring-boot-starter-validation` 导致全站 `@Valid` 注解静默失效（已在 CI 日志复现 `NoProviderFoundException`）。

---

## 2. 边界协议、注入与 SSRF 漏洞全量扫描 `[VERIFIED]`

| 攻击面 | 审计结果 | 精确源码证据与危害分析 | 修复方案 |
|---|---|---|---|
| **出站 SSRF** | **VULNERABLE (CRITICAL / P0)** | ① **`OrderConfigurationStore.java:82-138`**：`authType="NONE"` 时放行任意 `http://`/`https://`（含 `http://169.254.169.254/latest/meta-data/` 云元数据、内网 RFC1918、`127.0.0.1:8091`）；有鉴权时仍放行任意内网 `https://` 与 `http://127.0.0.1`。<br>② **AS2 出站**（`PartnerConfigurationService:60-68`、`StreamingAs2Channel:583-588`）：仅检 `http/https` 协议头，无私网/回环/元数据/DNS Rebinding 拦截。<br>③ **MCP / OpenObserve / AI Model / DingTalk**（`ExternalMcpService:65`、`McpReadToolsService:66`、`OpenObserveLogService:101`、`DingTalkRobotSender:85`）：均未阻断内网 `https://`（钉钉未锁定 `oapi.dingtalk.com`）。<br>④ **DNS Rebinding TOCTOU**：`Inventory846ImapService:463-490` 与 `As2CallbackUrlPolicy:127-165` 预解析检查后由客户端二次解析连接。 | 建设统一 `OutboundUrlSecurityGuard`：强制禁重定向、按策略白名单域名/CIDR、阻断回环/RFC1918/Link-Local/ULA/100.64/云元数据，对非显式内网白名单目标采用自定义 `DnsResolver`/直连固定解析 IP 防 TOCTOU（复用 `genericworkflow/v1/HttpConnector` 理念） |
| **AS2 边缘 CIDR 与预认证 DoS** | **VULNERABLE (HIGH / P0)** | ① **`As2Controller.java:177,203,217,229`** + `application.yml:88`：`server.forward-headers-strategy: none` 且未引入 `trusted-proxies`，在 Nginx/ALB 反向代理后所有伙伴源 IP 均变成代理内网 IP，导致 CIDR 白名单完全失灵！<br>② **`As2Runtime.java:1360-1390`**：当 `AS2-From/To` 未匹配任何伙伴或异常时 `isRemoteAddressAllowed()` 返回 `true`（Fail-Open），互联网匿名请求可流式写满 `/tmp/as2-rx-*.wire`（单次 8MiB）并刷爆 `RECEIVE_FAILED` 事件。 | 为 `As2Controller` 复用 `WebhookAccessPolicy` 的可信代理 CIDR 解析；`isRemoteAddressAllowed()` 对未知伙伴 Fail-Closed（或走全局入口 IP 限流 + 小体量熔断）；临时缓冲改至持久卷配额目录 |
| **AI 数据外泄与越权** | **VULNERABLE (CRITICAL / P0)** | ① `DataGovernanceService.sanitizeText()` **0 处调用**；② `DataGovernanceRedactor:146-148` 遇到原始 EDI 只打标签 `"STRIP_RAW_EDI_HINT"` **不剥离内容**；③ `MappingAiController.fromSample:141-158` 直传 256KiB 原始 XML/X12；④ `LOCAL_ONLY` 未在 `AiGatewayService`/`AiModelService` 全局强制；⑤ `McpReadToolsService:77` 把 `?api_key=` 放进 URL 查询参数；⑥ `ai-mcp-gateway` 回呼用全局 Admin Token 丢失原用户 Scope | 详见 `12-AI-NATIVE-ARCHITECTURE.md`：全部 LLM 出口统一收敛至 `AiGatewayService` 强制脱敏+阻断+端点校验 |
| **Webhook 防篡改与重放** | **PARTIAL (MEDIUM / P1)** | `WebhookNodeService:145-167` 已有 Bearer + IP 白名单 + 有界读体，但缺 HMAC-SHA256 载荷签名与 `X-Timestamp` 5 分钟防重放窗口 | Phase 1–2 增可选强制 HMAC 签名 + 时间窗校验 |
| **XXE / SQLi / Path Traversal / Zip Slip / Expr Injection** | **SAFE / LOW** | • XXE：全部 XML 解析器禁用 DTD 与外部实体 (`disallow-doctype-decl`)<br>• SQLi：MyBatis 零 `${}`，JDBC 全 `?` 占位符<br>• Path Traversal / Zip Slip：无解压 ZIP 逻辑；路径均经正则+`normalize()`+`startsWith`+禁符号链接校验<br>• 表达式注入：无 SpEL/Groovy/JS；`QuickTunnelService` 的 `ProcessBuilder` 仅在 `dev` 启用 | 保持现状；CI 增静态安全扫描防回归 |

---

## 3. 密钥、密码学与证书安全审计 `[VERIFIED]`

1. **[HIGH / P0] 硬编码回退 AES 密钥**：`Inventory846ImapService.java:115-118` 在 `EDI_AS2_KEYSTORE_PASSWORD` 为空时静默回退 `"dev-local-imap-cipher-key-only"`（Fail-Open），任何知晓源码者可离线解密 IMAP 邮箱密码。**立即改为 Fail-Closed 抛异常**。
2. **[HIGH / P0] 弱 KDF、主密钥复用与无法在线轮换**：`CredentialCipher.java:17-21` 直接对 `EDI_AS2_KEYSTORE_PASSWORD`（与 AS2 PKCS12 密钥库共用同一主口令！）做单轮无盐 `SHA-256` 派生 AES 密钥，且密文格式 `iv:ciphertext` 无密钥版本前缀（`v1:iv:ct`），导致无法零停机轮换主密钥。
3. **[HIGH / P0] 本方 AS2 证书严禁轮换**：`As2Runtime.java:371-372` 硬编码禁止覆盖/轮换本方 PKCS12，且 `410` 行仅支持 RSA。证书临期前无法平滑双活切换。
4. **[MEDIUM / P1] 历史凭证泄露收尾未签核 + 弱协议分支残留**：
   - `docs/dev-ops/credential-rotation-runbook.md` 中 S1–S11 生产轮换签核空白（仍非 `RELEASE_VERIFIED`）；
   - `application-dev.yml:21` 默认连公网明文 MySQL (`193.112.200.12:13306`, `useSSL=false`)；
   - `StreamingAs2Channel:255` 仍保留 `3DES` 分支、`JakartaImapMailClient:85-99` 允许 `SslMode.PLAIN`；
   - `scripts/check-database-secrets.py` 仅扫描 YAML/Properties 的 DB 密码字段，未扫 Java 源码中的硬编码密钥、API Key 与 Token。

---

## 4. 三级部署形态差异化安全与多租户要求

**当前多租户真实评级：`NOT READY（完全不具备对外商用多租户 SaaS 条件）` `[VERIFIED]`**。全站 102 张表与文件目录几乎硬编码 `orgId = "default"`，缺少租户级数据/存储/队列/限流/AI 隔离。

| 安全与隔离维度 | 级别 A：内部单租户生产（Phase 1 必达） | 级别 B：集团多组织/多事业部（Phase 2–3） | 级别 C：对外多租户 SaaS（Phase 4 条件触发） |
|---|---|---|---|
| **身份与认证** | 企业 OA / SSO + 可关闭本地账号 + 防爆破限流 + 登录全审计 | OIDC/SAML SSO + 组织归属强绑定 | 独立租户 IdP / SSO + MFA + 独立 API Key 签发 |
| **权限隔离** | **零跨伙伴 IDOR**；未绑定用户 Fail-Closed (`Set.of()`)；高危操作二次确认 + 审计 | `org_id` + `partner_scope` 双重隔离；业务主体独立配置 | 强制租户上下文拦截器（Repository 层防漏传 `tenant_id`）+ ABAC |
| **数据与存储隔离** | MySQL 独立账号 + TLS 加密连接；`BlobStoragePort` 桶加密 | 表级 `org_id` + 对象存储 `/{org_id}/` 前缀隔离 | 独立逻辑库/Schema 或 MySQL 强校验中间件 + 租户级 KMS CMK 加密 |
| **凭证与证书** | 独立主密钥（PBKDF2/HKDF 版本化）+ 本方/伙伴双证书在线轮换 | 组织级独立 PKCS12 密钥库与秘钥命名空间 | HSM / 云 KMS 按租户独立信封加密，严格隔离私钥 |
| **网络与协议** | 统一出站 SSRF 防护 + AS2 可信代理 CIDR + Webhook HMAC + 禁 `PLAIN` IMAP | 组织级出站白名单与独立并发配额 | 独立租户出口 IP/NAT + 租户级速率限制与防吵闹邻居（Noisy Neighbor） |
| **AI 与 MCP** | 集中 `DataGovernancePolicy`（真剥离原始 EDI + `LOCAL_ONLY` 全局生效 + 真实 Token 预算）+ MCP 透传用户 Scope | 知识库与对话按 `org_id + partner_scope` 严格过滤 | 禁止跨租户共享模型微调/缓存/向量索引；独立租户 Token 计量计费 |

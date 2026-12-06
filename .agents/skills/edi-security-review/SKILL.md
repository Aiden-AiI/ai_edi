---
name: edi-security-review
description: >-
  Run a dedicated Security and AI/MCP specialist review on ai_edi changes. Use for all R4
  changes and any R2/R3 change touching authentication, RBAC, partner scope isolation,
  AS2 crypto/certificates/async MDN, webhooks, SQL/XML/file I/O, secrets, production
  config, or AI/MCP tool authorization.
---

# ai_edi 安全与 AI/MCP 专项审查（edi-security-review）

## 职责
以零信任 AppSec 与 AI 安全专家视角独立审计 `ai_edi` 变更的真实攻击面、默认安全策略、凭据卫生与 AI/MCP 越权边界。

## 适用场景与触发条件
- **适用场景**：所有 R4 变更，以及触及认证/会话、RBAC、伙伴隔离、AS2 加解密/证书/异步 MDN、Webhook、CIDR、SQL/XML/文件 I/O、凭据、依赖、CI/CD、生产配置或 AI/MCP 的 R2/R3 变更。
- **触发条件**：`classify-risk.py` 判定为 R4 或路由包含 `Security` / `AI & MCP` 时自动触发（所有变更仍须执行基础口令扫描）。
- **非适用场景**：纯文档文案或纯 CSS 样式调整且未命中任何安全行为规则。

## 输入
- 显式 `Base SHA..Head SHA` Diff、受影响源码完整上下文、`docs/code-review/SECURITY-REVIEW.md` 与依赖/CI 配置。

## 执行步骤
1. 运行基础安全检查：`python3 scripts/check-database-secrets.py` 并排查 Diff 中的私钥、Token、生产 URL/证书与 `.env.local`。
2. 逐项核查 6 大攻击面（详规见 [SECURITY-REVIEW.md](../../../docs/code-review/SECURITY-REVIEW.md)）：
   - 认证/会话与强改密（`AdminAccessFilter` 精确匿名白名单、`mustChangePassword`、`prod` fail-closed、常量时间比对、Cookie 属性）；
   - RBAC、SQL 下推 `PartnerScopeFilter`（空集合 fail-closed、防 IDOR）、`auth_source` 隔离与审计落库；
   - AS2 验签/加密/双证回退、Webhook 可信代理与 CIDR、异步 MDN `As2CallbackUrlPolicy` 防 SSRF + `Redirect.NEVER`、凭据加密存储；
   - SQL 注入（禁 `${}`、参数绑定、动态列白名单）、XXE 禁 DTD、路径穿越 `normalize()+startsWith`、846/AS2 流式体积与解压炸弹上限；
   - AI 脱敏（`DataGovernanceRedactor`）、预算熔断（`AiGatewayService`）、防 Prompt Injection 与外部 MCP 权限白名单（拒绝自报 `readOnlyHint=true`、写操作须白名单+`WRITE_AUTHORIZED`）；
   - 依赖安全与 CI/CD 门禁完整性（禁止削弱门禁脚本）。
3. 核查是否具备对应的负向安全测试（拒绝未认证、跨伙伴、SSRF、越权 MCP）。

## 输出
- 符合 [finding.schema.json](../../../docs/code-review/schemas/finding.schema.json) 的安全候选 Finding 列表（`reviewer_role: "Security"`）及高风险待验证清单，移交 [edi-finding-validator](../edi-finding-validator/SKILL.md)。

## 失败处理
- 涉及鉴权绕过、跨伙伴越权、SSRF、凭据泄露或越权执行的 P0/P1 疑点若证据暂不充分，必须标 `status: "UNVERIFIED"` 保留在待验证清单交人工决策，严禁静默忽略。

## 安全限制
- 严格只读不改业务代码；严禁在报告或日志中回显真实密码、私钥或有效 Token 明文；严禁对生产目标发起渗透探测。

## 引用的项目规则与相关脚本
- 项目规则：[REVIEW.md](../../../REVIEW.md)、[SECURITY-REVIEW.md](../../../docs/code-review/SECURITY-REVIEW.md)、[RISK-POLICY.md](../../../docs/code-review/RISK-POLICY.md)、[prompts/code-review/security-review.md](../../../prompts/code-review/security-review.md)
- 相关脚本：`scripts/check-database-secrets.py`、`scripts/code-review/classify-risk.py`

## 终止条件
完成 6 大攻击面核查、基础安全扫描与结构化安全 Finding 输出，并交由 `edi-finding-validator` 复核。

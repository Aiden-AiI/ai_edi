# ai_edi 风险分类与敏感路径策略（RISK-POLICY.md）

## 1. 核心原则

1. **风险由变更内容、副作用、数据风险与可回滚性决定**，绝不单独依据作者身份（人类或 AI）、代码行数或修改文件数决定。
2. **一行代码即可触发 R4**：例如在 `AdminAccessFilter.shouldNotFilter` 扩大放行前缀、在 `Order850Runtime` 对 `UNCONFIRMED` 开放自动重试、在 `application-prod.yml` 关闭安全开关或改动唯一键。
3. **取最高风险原则（Max-Risk Wins）**：一次变更同时触及多类路径或行为时，整体风险等级取最高级。
4. **规则基于真实仓库路径**：所有路径规则均对应本仓库实际目录结构，可通过 `python3 scripts/code-review/classify-risk.py` 确定性计算并复现。

---

## 2. 风险等级定义（R1–R4）

| 等级 | 名称 | 定义与风险特征 | 默认审查轮次上限 | 人工审批与门禁要求 |
| --- | --- | --- | --- | --- |
| **R1** | Quick | 无运行时业务副作用、易 `git revert`、不影响交易/协议/安全/数据库 | 1 轮独立审查（发现真实问题时复审修复） | 标准 Owner 审批 + 快速 CI（`scripts/ci.sh`） |
| **R2** | Standard | 影响常规业务查询、前端交互、非核心编排或运维报表，故障影响可控且无不可逆外部报文副作用 | 最多 3 轮自动审查 | 模块 Owner 审批 + `scripts/ci.sh` + 相关单测 |
| **R3** | Deep | 影响 850/855/856/846/810/997 核心单据链路、MAP、状态机、并发租约、AI/MCP 或数据库查询层，缺陷可能导致业务错单、重复/丢失或性能退化 | 最多 3 轮自动审查，未收敛须重评方案 | Core Owner 必审 + `scripts/ci.sh` + `./scripts/test-java.sh protocol` + 专项测试 |
| **R4** | Critical | 影响 AS2 传输/加解密/证书/异步 MDN、鉴权/RBAC/伙伴隔离、Webhook 安全、安全重放、DDL 迁移、生产配置或 CI/安全门禁，缺陷可直接引发生产事故、安全漏洞、数据破坏或不可逆误发报文 | 前 3 轮自动审查，未收敛升级人工决策 | **强制核心负责人 + 安全负责人人工批准**（AI APPROVE 不可替代）+ `protocol` 回归 + 独立 Finding Validator + 明确四层回滚/补偿方案 |

---

## 3. 真实仓库敏感路径映射表

以下路径与 `scripts/code-review/classify-risk.py` 和 `.github/CODEOWNERS` 保持严格同步：

### 3.1 R4 — Critical 路径（任一命中即至少 R4）

| 类别 | 真实仓库路径 | 风险说明 |
| --- | --- | --- |
| **AS2 传输、密码学与异步 MDN** | `ai-edi-infrastructure/src/main/java/com/yt/ai/infrastructure/transport/as2/`<br>`ai-edi-domain/src/main/java/com/yt/ai/domain/as2/`<br>`ai-edi-app/src/main/java/com/yt/ai/as2/As2*.java`<br>`ai-edi-app/src/main/java/com/yt/ai/ops/As2AsyncMdnCoordinator.java` | 签名/加密/MIC/双证轮换、防 SSRF 回调、重复 Message-ID 幂等、大文件流式传输 |
| **鉴权、会话、RBAC、伙伴隔离与加密** | `ai-edi-app/src/main/java/com/yt/ai/auth/`<br>`ai-edi-app/src/main/java/com/yt/ai/governance/`<br>`ai-edi-app/src/main/java/com/yt/ai/as2/AdminAccessFilter.java`<br>`ai-edi-app/src/main/java/com/yt/ai/as2/AiSecretVault.java`<br>`ai-edi-domain/src/main/java/com/yt/ai/domain/governance/`<br>`ai-edi-infrastructure/src/main/java/com/yt/ai/infrastructure/security/` | 管理接口访问控制、OA/本地登录、强制改密、4 角色权限、多伙伴数据隔离、密钥加密 |
| **外部入站入口与 Webhook 安全** | `ai-edi-app/src/main/java/com/yt/ai/webhook/`<br>`ai-edi-trigger/src/main/java/com/yt/ai/trigger/http/` | AS2 接收入口、Legacy 入站鉴权、Webhook Bearer/IP 白名单/可信代理 |
| **不可逆业务重放与 MCP 授权边界** | `ai-edi-app/src/main/java/com/yt/ai/ops/SafeReplayService.java`<br>`ai-edi-app/src/main/java/com/yt/ai/as2/ExternalMcpService.java`<br>`ai-edi-app/src/main/java/com/yt/ai/as2/McpToolAuthorization.java` | 防重复外部投递重放、外部 MCP 工具权限边界（防 AI 越权写） |
| **数据库建表、迁移与部署基线** | `ai-edi-infrastructure/src/main/resources/db/`<br>`docs/dev-ops/mysql/`<br>`docs/dev-ops/sql/`<br>`ai-edi-infrastructure/src/main/java/com/yt/ai/infrastructure/dao/SchemaGuard.java` | DDL 变更、唯一约束、MySQL 8 / H2 双兼容、只读启动门禁 |
| **生产与全局运行配置** | `ai-edi-app/src/main/resources/application*.yml`<br>`docs/dev-ops/docker-compose*.yml`<br>`docs/dev-ops/app/` | 生产开关、连接池、优雅停机、鉴权默认值、存储与环境隔离 |
| **CI/CD、质量门禁与审批规则** | `.github/`<br>`scripts/ci.sh`<br>`scripts/test-java.sh`<br>`scripts/check-database-secrets.py`<br>`scripts/check-schema-baseline.py`<br>`scripts/git-pre-commit.sh` | 修改门禁本身可能静默削弱整个仓库的防护能力 |

### 3.2 R3 — Deep 路径（未命中 R4 且任一命中即至少 R3）

| 类别 | 真实仓库路径 |
| --- | --- |
| **核心业务单据链路（850/855/856/846/810）** | `ai-edi-app/src/main/java/com/yt/ai/as2/Order850*.java`、`OrderInboxProcessor.java`、`OrderSync*.java`<br>`ai-edi-app/src/main/java/com/yt/ai/order855/`、`order856/`、`inventory846/`、`invoice810/`、`outbound/`<br>`ai-edi-domain/src/main/java/com/yt/ai/domain/order/`、`order855/`、`order856/`、`inventory846/`、`invoice810/`、`reconcile/` |
| **X12 协议、997、伙伴指南与 MAP** | `ai-edi-app/src/main/java/com/yt/ai/as2/X12*.java`、`PartnerGuide*.java`、`Mapping*.java`<br>`ai-edi-app/src/main/java/com/yt/ai/workflow/`、`genericworkflow/`<br>`ai-edi-domain/src/main/java/com/yt/ai/domain/x12/`、`translation/`、`mapping/`、`workflow/`、`genericworkflow/`<br>`ai-edi-infrastructure/src/main/java/com/yt/ai/infrastructure/translation/` |
| **持久化 Mapper、仓储、并发装配与调度** | `ai-edi-infrastructure/src/main/java/com/yt/ai/infrastructure/dao/`<br>`ai-edi-infrastructure/src/main/java/com/yt/ai/infrastructure/adapter/`<br>`ai-edi-infrastructure/src/main/resources/mybatis/`<br>`ai-edi-app/src/main/resources/mybatis/`<br>`ai-edi-app/src/main/java/com/yt/ai/config/`<br>`ai-edi-case/src/main/java/com/yt/ai/cases/`<br>`ai-edi-trigger/src/main/java/com/yt/ai/trigger/job/` |
| **运维对账、告警、证书巡检与 AI 运行时** | `ai-edi-app/src/main/java/com/yt/ai/ops/`<br>`ai-edi-app/src/main/java/com/yt/ai/as2/Ai*.java`、`EdiAgent*.java`、`Agent*.java`、`IncidentAiService.java`<br>`ai-edi-app/src/main/java/com/yt/ai/as2/intent/`、`runtime/`<br>`ai-edi-domain/src/main/java/com/yt/ai/domain/ai/`、`alert/`、`ops/`、`platform/`、`task/` |
| **核心公共契约与依赖管理** | `ai-edi-api/`、`ai-edi-types/`、`pom.xml` |

### 3.3 R2 — Standard 路径（未命中 R3/R4）

- `frontend/ai-edi-frontend/apps/web/src/`（涉及状态逻辑、服务调用、路由、权限控制的前端改动；若仅纯 CSS/静态文案可标 R1 并说明理由）
- `ai-edi-app/src/main/resources/prompts/`、`agent-skills/`、`generic-workflow/`
- `ai-edi-app/src/main/java/com/yt/ai/archive/`、`health/`、`prompt/`
- `scripts/` 下的非门禁脚本（如 `dev.py`、`storage-dry-run.py`、`scripts/code-review/`）
- `docs/code-review/`、`prompts/code-review/`、`REVIEW.md`、`CLAUDE.md`、`GEMINI.md`（审查规则与提示词变更需复跑 Reviewer Evaluation，故不归入 R1）

### 3.4 R1 — Quick 路径（仅命中以下路径且未触发行为升级规则）

- 普通文档（`README.md`、`docs/` 除 `docs/dev-ops/` 与 `docs/code-review/` 之外的纯文档）
- 纯测试文件（`**/src/test/**`、`frontend/ai-edi-frontend/apps/web/tests/**`）
- 前端纯样式/静态文案文件（`*.css`、`*.svg`）

---

## 4. 行为/Diff 内容自动升级规则（防止低路径掩盖高风险）

即使改动文件本身位于 R1/R2 路径，只要 Diff 内容命中以下任一模式，**自动升级**到对应风险等级：

| 升级目标 | Diff 行为模式 | 典型原因 |
| --- | --- | --- |
| **升至 R4** | 出现 DDL 语句（`CREATE TABLE`、`ALTER TABLE`、`DROP TABLE`、`DROP INDEX`、`ADD CONSTRAINT`） | 不可逆或高风险数据库结构变更 |
| **升至 R4** | 修改鉴权/绕过逻辑（`shouldNotFilter`、`permitAll`、`allowAnonymous`、`allowEmptyCidr`、`allowUnsigned`、`allowUnencrypted`、`Redirect.ALWAYS`、`Redirect.NORMAL`、`TrustManager`、`X509TrustManager`） | 安全默认策略被削弱或引入 SSRF/TLS 绕过 |
| **升至 R4** | 修改密钥/证书/密码处理（`PrivateKey`、`KeyStore`、`SecretKey`、`PasswordHasher`、`CredentialCipher`、`EDI_AS2_ADMIN_TOKEN`、`DB_PASSWORD`） | 凭据与密码学高危路径 |
| **升至 R3** | 修改核心状态/幂等/重试语义（`UNCONFIRMED`、`MDN_TIMEOUT`、`Idempotency-Key`、`acquireReceive`、`releaseSlots`、`@Transactional`、`@Scheduled`、`synchronized`、`Lock`） | 并发竞态、重复发报或事务内 I/O 风险 |
| **升至 R3** | 修改外部网络调用或 AI 出站（`HttpClient`、`sendSynchronous`、`sendAsync`、`WebClient`、`RestTemplate`、`OkHttp`、`AiGatewayService`、`DataGovernanceRedactor`、`WRITE_AUTHORIZED`） | 外部副作用、数据泄露或确定性边界风险 |
| **升至 R3** | 在非 Mapper 代码中出现 `JdbcTemplate` 或原始 SQL 字面量 | 违反持久化分层红线 |

---

## 5. 风险等级与专项 Reviewer 路由矩阵

| 专项 Reviewer | R1 | R2 | R3 | R4 | 额外按需触发条件 |
| --- | :---: | :---: | :---: | :---: | --- |
| **General / Business Correctness Reviewer** | 必选 | 必选 | 必选 | 必选 | 所有变更 |
| **Architecture Reviewer** | — | 必选 | 必选 | 必选 | 跨模块、DDD 边界、新表/新依赖 |
| **Test Reviewer** | 按需 | 必选 | 必选 | 必选 | 所有代码变更 |
| **EDI Protocol Reviewer** | — | — | 按需（触及 AS2/X12/997/单据时必选） | 必选（触及协议路径） | 850/855/856/846/810/997/AS2/MAP |
| **Reliability Reviewer** | — | — | 必选 | 必选 | 并发、租约、事务、队列、重试、重放、调度 |
| **Security Reviewer** | — | 按需 | 按需（触及输入/外部调用/权限时必选） | **强制必选** | 鉴权、RBAC、伙伴隔离、Webhook、AS2、凭据、配置 |
| **Performance Reviewer** | — | — | 必选（触及 846/查询/分页/批处理） | 按需 | SQL、索引、846 大文件、线程池、缓存 |
| **Database & Migration Reviewer** | — | — | 必选（触及 Mapper/SQL） | **强制必选（触及 DDL）** | `db/*.sql`、`docs/dev-ops/mysql/`、Mapper、`SchemaGuard` |
| **AI & MCP Reviewer** | — | 按需 | 必选（触及 `ai/`/`EdiAgent*`/`prompts/`） | **强制必选（触及 MCP/脱敏）** | `AiGatewayService`、`DataGovernanceRedactor`、`ExternalMcp*` |
| **Independent Finding Validator** | 按需 | 建议 | **强制必选** | **强制必选** | 验证所有候选 P0/P1/P2 Finding |

---

## 6. 自动化调用示例

```bash
# 对当前分支相对 origin/main 的变更进行风险分级（JSON 输出）
python3 scripts/code-review/classify-risk.py --base origin/main --head HEAD --format json

# 对已暂存（staged）变更输出 Markdown 摘要（可直接粘贴到 PR 模板）
python3 scripts/code-review/classify-risk.py --staged --format markdown

# 对指定提交区间（如历史审计或评测）执行风险分级
python3 scripts/code-review/classify-risk.py --base 35f4b1f --head 2c92475 --format markdown
```

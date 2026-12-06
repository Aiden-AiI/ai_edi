## 1. 变更摘要（What & Why）

<!-- 简述本次 PR 解决的业务/工程问题、根本原因、影响范围及关联单据（850 / 855 / 856 / 846 / 810 / 997 / AS2 / AI / 前端） -->

- **变更目的 / 关联需求或缺陷**：
- **影响模块与调用链**：
- **是否存在无关 Diff（已自查清理）**：[ ] 是，仅包含本任务必需变更

## 2. 风险分级（R1–R4，由变更内容与行为决定）

<!-- 运行 `python3 scripts/code-review/classify-risk.py --base origin/main --head HEAD` 获取自动判定，不得仅凭代码行数或作者身份降级 -->

- [ ] **R1 — Quick**：仅普通文档、非核心前端样式/文案或纯单测补充
- [ ] **R2 — Standard**：常规业务编排、前端交互、非敏感配置、查询与可观测性
- [ ] **R3 — Deep**：850/855/856/846/810/997 核心链路、MAP、状态机、多实例并发、Mapper/SQL、AI/MCP
- [ ] **R4 — Critical**：AS2 传输/加解密/证书/异步 MDN、鉴权/RBAC/PartnerScope、Webhook 安全、DDL 迁移、生产配置、`SafeReplayService`、CI/门禁脚本

**风险判定理由（粘贴 `classify-risk.py` 摘要或人工补充升级原因）：**
- 

## 3. Pre-PR 自验证证据（严禁虚构，未跑项标 `NOT_RUN` / `BLOCKED`）

<!-- 建议直接运行 `python3 scripts/code-review/pre-pr-verify.py --base origin/main --head HEAD` 并粘贴生成的证据表 -->

| 检查项 | 实际执行命令 | 状态 (`PASS`/`FAIL`/`NOT_RUN`/`BLOCKED`) | Exit Code | 通过 / 失败 / 跳过 | 环境与说明 |
| --- | --- | --- | --- | --- | --- |
| 风险分级 | `python3 scripts/code-review/classify-risk.py` | | | | |
| 凭据与 DDL 基线 | `python3 scripts/check-database-secrets.py && python3 scripts/check-schema-baseline.py` | | | | |
| 后端门禁 | `bash scripts/ci.sh` | | | | JDK 17 |
| 协议回归（R3/R4 必填） | `./scripts/test-java.sh protocol` | | | | 本地临时证书 + H2 |
| 前端检查（前端改动必填） | `npm --prefix frontend/ai-edi-frontend run typecheck && lint && test` | | | | Node 24+ |
| 专项测试（并发/迁移/安全/负载） | | | | | |

**跳过测试原因（如有）：**
- 

**自动化测试无法覆盖的风险点：**
<!-- 如果说不清楚测试漏掉什么，说明本次变更需要更深入的人工审查 -->
- 

## 4. `ai_edi` 核心红线与失败条件自查

- [ ] **主流程确定性**：AS2 / X12 / MAP / 控制号 / 997 未引入 AI 强依赖，`AiOffRegressionTest` 通过
- [ ] **零自动重发 `UNCONFIRMED`**：外部 HTTP / AS2 提交后响应不明未自动重发，MDN 与 997 严格区分
- [ ] **大文件与数据最小化**：846 等大报文全程流式并有体积上限，未将整份原始报文或未脱敏敏感字段传给大模型
- [ ] **分层与基线**：`PersistenceLayerArchitectureTest` 通过；双份 SQL 与 `SchemaGuard` 同步且 MySQL 8 / H2 兼容；未直接修改 `ai-edi-app/target/classes/static/`
- [ ] **安全与隔离**：鉴权、RBAC、`PartnerScopeFilter`、Webhook 鉴权/白名单、AS2 回调防 SSRF 未被削弱；无硬编码密钥/密码

## 5. 独立审查与收敛记录

- **审查方式**：[ ] 独立上下文 Subagent  [ ] 独立人工审查  [ ] 分阶段单会话（须说明限制）
- **审查轮次**：Round ___ / ___（R1: 1 轮；R2/R3: ≤3 轮；R4: ≤3 轮后转人工决策）
- **Finding 汇总**：`P0: __ | P1: __ | P2: __ | P3: __ | Unverified High-Risk: __ | Pre-existing: __`
- [ ] 所有阻断项（P0/P1 及适用 P2）已修复并经增量复审验证，或已附充分证据关闭为 `FALSE_POSITIVE`
- [ ] 所有 `UNVERIFIED` 高风险项已明确列为待验证风险并交人工决策
- [ ] AI Reviewer 的 APPROVE 未替代必需的人工 Code Owner 审批

## 6. 发布与四层回滚/补偿方案

> 注意：**`git revert` 无法撤销已经发往交易伙伴的真实 EDI 报文**，请明确区分以下四层回滚与补偿边界（详见 `docs/code-review/ROLLBACK-POLICY.md`）。

- [ ] **代码回滚**：可直接 `git revert <commit>`（或说明兼容性限制）
- [ ] **配置 / 开关回滚**：可通过工作流发布状态、接收/自动发送开关、Shadow Mode 或 Feature Flag 即时止损
- [ ] **数据库恢复**：无破坏性 DDL（若有 DDL 迁移，写明前向/后向兼容性与恢复脚本；`T`/`P` 唯一键共存后不可直接回退旧索引）
- [ ] **外部业务副作用补偿**：若涉及真实出站报文（855/856/810/846）或下游 OMS 推送，写明对账、人工确认与伙伴通知/更正报文（如 855/810 冲正）预案

**具体发布策略（R3/R4 必填：Shadow / Canary / 单伙伴灰度 / 发布后观察指标）与回滚步骤：**
- 

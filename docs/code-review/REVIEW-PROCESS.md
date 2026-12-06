# ai_edi 生产级 Code Review 流程规范（REVIEW-PROCESS.md）

本规范将 Code Review 定义为一条**可复现、上下文隔离、证据驱动、可收敛**的工程流水线，贯穿「Pre-PR 自验证 → 风险分级 → 独立专项审查 → Finding 独立验证 → 增量收敛复审 → 合并与持续改进」。

```mermaid
flowchart TD
    A["1. 开发完成 & 清理无关 Diff"] --> B["2. 风险自动分级 (classify-risk.py -> R1-R4)"]
    B --> C["3. Pre-PR 自验证 (pre-pr-verify.py + 真实命令证据)"]
    C --> D["4. 独立上下文专项审查 (按 R1-R4 路由 Reviewer)"]
    D --> E["5. Finding 独立验证 (Finding Validator)"]
    E --> F{"存在阻断 Finding\n(CONFIRMED/REPRODUCED P0/P1/P2)\n或未验证高危风险?"}
    F -- "否" --> G["6. 人工审批 & 合并/发布门禁"]
    F -- "是" --> H{"是否超过轮次上限?\n(R1:1, R2/R3:3, R4:3->人工)"}
    H -- "否" --> I["7. 开发修复 + 增量回归测试"]
    I --> J["8. 增量复审 (re-review.md + finding-tracker.py)"]
    J --> E
    H -- "是" --> K["标记 BLOCKED\n重评需求/设计或升级人工决策\n(绝不自动放行合并)"]
```

---

## 1. 阶段一：Pre-PR 自验证（Developer / Coding Agent 责任）

开发智能体或工程师在发起审查前，**禁止仅凭“代码已写完”“IDE 无红线”或“编译通过”宣称完成**，必须先完成：

1. **Diff 卫生自查**：检查 `git status` 与 `git diff`，移除与当前任务无关的格式化、临时日志、遗留调试代码及禁止提交的根目录文件（`apps/`、`package.json`、`AGENTS.md`、`.env.local`、`data/as2/`）。
2. **自动风险分级**：运行 `python3 scripts/code-review/classify-risk.py`，明确本次变更等级（R1–R4）与触发理由。
3. **风险匹配验证**：运行 `python3 scripts/code-review/pre-pr-verify.py`（自动按 R1–R4 调度仓库已有脚本，不重复造轮子）：
   - **所有等级**：`check-database-secrets.py`、`check-schema-baseline.py`、`PersistenceLayerArchitectureTest`、`AiOffRegressionTest`；
   - **前端改动**：`npm --prefix frontend/ai-edi-frontend run typecheck && lint && test`；
   - **R1/R2 后端改动**：`scripts/test-java.sh functional`（或 `bash scripts/ci.sh`）；
   - **R3/R4 改动**：`./scripts/test-java.sh protocol`（真实本地 AS2/MDN/X12 协议回路）+ 对应并发/迁移/安全/故障注入专项测试；
   - **846/高并发/连接池改动**：按需追加 `./scripts/test-java.sh load`。
4. **真实证据记录（严禁虚构）**：每项检查必须记录：
   - 实际执行命令；
   - 实际结果状态（`PASS` / `FAIL` / `NOT_RUN` / `BLOCKED`）；
   - 真实 Exit Code；
   - 通过 / 失败 / 跳过用例数量及跳过原因（从 Surefire XML / Vitest 输出解析）；
   - 测试环境（JDK 17、H2 vs MySQL 8、本地临时证书等）；
   - 测试覆盖范围与**测试无法覆盖的风险点**（例如真实分销商联调、多机器共享卷、生产 MySQL 锁等待）。

---

## 2. 阶段二：独立上下文审查（Independent Reviewer 体系）

### 2.1 上下文隔离硬规则

- **独立上下文**：Reviewer（含 AI Reviewer）不得直接复用开发智能体的对话历史，更不得直接继承开发智能体关于“已修复/无副作用/测试充分”的自我声明。
- **诚实声明执行模式**：
  - **真独立多智能体模式**：通过独立 Subagent（独立 conversation context）或独立会话启动 Reviewer，并在报告头部标注 `ExecutionMode: INDEPENDENT_SUBAGENT` 或 `INDEPENDENT_SESSION`。
  - **受限环境降级模式**：如果工具环境不支持独立 Subagent，可采用分阶段独立审查（清点原始 Diff 与真实文件，禁止引用前序结论），但必须在报告头部如实标注 `ExecutionMode: SINGLE_CONTEXT_STAGED (LIMITED_INDEPENDENCE)`，**严禁伪称为真正独立的多智能体审查**。

### 2.2 Reviewer 必须独立读取的最小完整上下文

审查**不要求每次通读全仓库无关代码**，但**绝不能只看 Diff 片段本身**，必须按变更影响面独立核查：

1. 原始需求、验收标准、相关设计文档（`docs/design/`、`docs/architecture/`）与 `REVIEW.md`；
2. 完整 Git Diff（含新增/删除/重命名文件）；
3. 受影响源文件的完整关键方法及上下游直接调用链（调用方、被调方、拦截器、过滤器、定时任务）；
4. 相关数据库建表 SQL（`ai-edi-infrastructure/src/main/resources/db/*.sql` 与 `docs/dev-ops/mysql/sql/*.sql`）、唯一索引与 `SchemaGuard.java`；
5. 相关单元测试、集成测试与历史类似缺陷（`docs/code-review/eval-dataset/cases.json`）。

### 2.3 六个必答根本性问题

每次 R2–R4 审查必须在内部核查并体现在结论中：
1. 当前变更是否**真正解决原始问题**？
2. 是否**修复根本原因**，而非掩盖症状？
3. 是否与 `ai_edi` 整体架构、DDD 边界及已有 ADR/文档一致？
4. 是否破坏其他功能、伙伴兼容性或既有 API/数据库契约？
5. 是否引入新的并发、事务、安全、性能、大文件 OOM 或重启恢复问题？
6. 现有及新增测试是否**真实证明实现正确**（断言有效、无假阳性、无静默跳过）？

---

## 3. 阶段三：专项 Reviewer 职责定义

按 [RISK-POLICY.md](RISK-POLICY.md) 第 5 节矩阵按需并行或分角色启用：

1. **Business Correctness Reviewer**：核查产品需求、850/855/856/846/810/997 业务规则、交易伙伴差异、`T`/`P` 环境隔离、对账与兼容性。
2. **EDI Protocol Reviewer**：核查 ANSI X12 信封/循环/段/元素/控制号/定界符、997 不回 997、AS2 签密/MIC/双证轮换/同步与异步 MDN 互操作。
3. **Reliability Reviewer**：核查事务边界（事务外网络 I/O）、分布式租约与并发抢占、幂等键、状态机合法迁移、`UNCONFIRMED`/`MDN_TIMEOUT` 零自动重发、重试/重放、异常恢复与重启续跑。
4. **Security Reviewer**：核查 `AdminAccessFilter`、`RbacInterceptor`、`PartnerScopeFilter`、本地认证/OA 认证、Webhook 鉴权与可信代理、AS2 防 SSRF / `Redirect.NEVER`、SQL 绑定、XXE/解压炸弹/路径穿越、凭据与安全默认值（详见 [SECURITY-REVIEW.md](SECURITY-REVIEW.md)）。
5. **Architecture Reviewer**：核查 DDD 分层方向、Mapper SQL 边界、抽象克制（拒绝无业务价值的复杂度与重复建设）、配置层级（`spring.datasource.hikari`）及文档与代码一致性。
6. **Performance Reviewer**：核查 SQL 索引与 N+1/循环 I/O、分页下推与避免拉取 `LONGTEXT`、846 大文件流式内存占用、线程池有界队列与锁粒度（避免粗粒度 `synchronized` 阻塞）。
7. **Database & Migration Reviewer**：核查唯一约束、DDL 向前/向后兼容、MySQL 8 与 H2 双兼容、双份 SQL 与 `SchemaGuard` 一致性、发布顺序与不可逆迁移风险。
8. **Test Reviewer**：核查测试真实性（是否真的测到根因而非 mock 掉核心逻辑）、断言强度、边界/异常/并发覆盖、无静默跳过与测试缺口。
9. **AI & MCP Reviewer**：核查 `AI_OFF` 确定性降级、`AiGatewayService` 限流/熔断/预算、`DataGovernanceRedactor` 脱敏、防 Prompt Injection、外部 MCP 工具权限白名单与写操作审批边界。

---

## 4. 阶段四：Finding 独立验证（Finding Validator）

**所有候选问题在正式汇报给作者或阻断 PR 前，必须经过独立 Finding Validation**（提示词见 [prompts/code-review/finding-validator.md](../../prompts/code-review/finding-validator.md)）：

1. 重新打开对应文件，核对精确文件路径与行号；
2. 追踪真实调用链（入口 Controller/Filter/Job → Service → Domain → Repository → Mapper/SQL）；
3. 核实触发条件是否真实可达（排除已被上层 Filter/约束/事务拦截的假阳性）；
4. 核实数据库唯一约束、行锁、事务边界和已有保护机制；
5. 核实是否为本次变更引入（vs 基线已存在的 `PRE_EXISTING`）；
6. 尽可能用最小单元测试或确定性推导复现问题。

> **技术证据优先原则**：在多智能体并行审查中，最终判定以代码与复现证据为准，**严禁仅凭“多数投票”采信未经验证的 Finding**。

### 问题状态流转表

| 状态 | 含义 | 是否阻断合并 | 处理动作 |
| --- | --- | --- | --- |
| `REPRODUCED` | 已通过测试或最小实验复现 | P0/P1 必拦；P2 默认拦 | 必须修复并新增回归测试 |
| `CONFIRMED` | 代码、调用链与约束证据充分 | P0/P1 必拦；P2 默认拦 | 必须修复并验证 |
| `UNVERIFIED` | 当前证据不足，无法证实或证伪 | P0/P1 须人工确认后方可放行；P2/P3 不作为确定性缺陷汇报 | **涉及报文丢失、重复发送或高危安全（P0/P1）的未验证项必须单列在 `Unverified High-Risk Watchlist`，禁止静默丢弃** |
| `FALSE_POSITIVE` | 已证伪（已有保护或路径不可达） | 否 | 记录证伪依据供评测，不干扰作者 |
| `PRE_EXISTING` | 确认为基线既有问题 | 默认否（进 Backlog）；**但若本次变更扩大其影响面、依赖该缺陷路径或构成当前发布不可接受风险，则升级阻断** | 标记 `PRE_EXISTING` + 真实严重度 |
| `OUT_OF_SCOPE` | 与本次变更目标无关 | 否 | 不在本次 PR 要求顺手重构 |

---

## 5. 阶段五：结构化输出与 Finding 状态跟踪

每次审查产出两份等价载体：可读 Markdown 摘要 + 结构化 JSON（可由 `scripts/code-review/finding-tracker.py` 校验、合并跨轮次状态并判定收敛门禁）。

### 标准 Finding JSON 字段

```json
{
  "review_meta": {
    "pr_or_ref": "feat/example",
    "base_sha": "abc1234",
    "head_sha": "def5678",
    "risk_level": "R4",
    "risk_reasons": ["R4 path: ai-edi-app/src/main/java/com/yt/ai/as2/AdminAccessFilter.java"],
    "round": 1,
    "execution_mode": "INDEPENDENT_SUBAGENT",
    "reviewers": ["Security", "Reliability", "Business", "FindingValidator"]
  },
  "findings": [
    {
      "id": "CR-001",
      "title": "AdminAccessFilter 宽泛前缀绕过导致本地改密接口缺少认证与同源校验",
      "category": "SECURITY_AUTH_BYPASS",
      "severity": "P0",
      "status": "CONFIRMED",
      "pre_existing": false,
      "pre_existing_blocking": false,
      "reviewer_role": "Security",
      "locations": [
        {"file": "ai-edi-app/src/main/java/com/yt/ai/as2/AdminAccessFilter.java", "line": 76}
      ],
      "trigger_condition": "任意匿名客户端直接 POST /api/admin/auth/local/change-password",
      "evidence": "shouldNotFilter 对 /api/admin/auth/ 整段放行，跳过 sameOrigin 与 authenticate",
      "business_impact": "未认证/跨站请求触达敏感账号写端点，破坏管理口鉴权边界",
      "fix_suggestion": "改为精确枚举匿名放行列表，改密端点须经过会话与同源校验",
      "resolution_status": "OPEN",
      "introduced_in_round": 1,
      "closed_in_round": null,
      "closure_reason": null
    }
  ]
}
```

---

## 6. 阶段六：审查收敛与增量复审（Convergence）

1. **稳定 Finding ID**：每个确认的问题分配稳定 ID（`CR-001` 等），后续轮次必须沿用同一 ID 更新 `resolution_status`（`OPEN` / `FIXED` / `DISMISSED_FALSE_POSITIVE` / `WONT_FIX_ACCEPTED`）。
2. **第 2 轮起严格增量审查**（使用 [prompts/code-review/re-review.md](../../prompts/code-review/re-review.md)）：
   - 仅审查上一轮之后的增量 Diff；
   - 逐条核验所有 `OPEN` Finding 是否已彻底修复；
   - 追踪修复点直接影响的上下游调用链是否引入新回归；
   - **禁止**重复报告已关闭问题、随机扩大到无关旧代码、或为迎合风格做无价值改动。
3. **收敛上限与升级**：
   - **R1**：1 轮独立审查；仅在存在真实问题时对修复做增量复审；
   - **R2**：最多 3 轮自动审查；
   - **R3**：最多 3 轮自动审查，未收敛必须停下来重评设计方案；
   - **R4**：前 3 轮自动审查，未收敛立即标记 `BLOCKED` 并升级核心负责人/安全负责人人工决策，禁止无限自动循环。
4. **达到上限 ≠ 允许合并**：`scripts/code-review/finding-tracker.py` 在达到轮次上限且仍有未解决阻断项时返回非零退出码并输出 `GATE_DECISION: BLOCKED`。

---

## 7. 自动化辅助命令

```bash
# 校验单轮审查 JSON 并输出收敛判定与 Markdown 报告
python3 scripts/code-review/finding-tracker.py evaluate --input review-round1.json --format markdown

# 合并上一轮与新一轮复审结果，检查是否出现重复打开已关闭项或超出轮次上限
python3 scripts/code-review/finding-tracker.py merge \
  --previous review-round1.json \
  --current review-round2.json \
  --output review-merged.json \
  --format markdown
```

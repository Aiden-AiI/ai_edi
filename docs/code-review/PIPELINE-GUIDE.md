# ai_edi Skill-driven Automated Code Review Pipeline 使用与维护指南（PIPELINE-GUIDE.md）

本指南说明 `ai_edi` 自动化代码审查流水线的真实运行机制、三层架构、13 态状态机、多工具兼容边界与日常运维方式。

---

## 1. 当前环境实测能力与兼容边界

| 工具 / 平台 | 实测版本 / 状态 | 支持能力 | 已知边界与处理方式 |
| --- | --- | --- | --- |
| **Antigravity (`agy`)** | `1.5.19`（本机已安装） | 原生发现 `.agents/skills/*/SKILL.md`、支持 `.agents/hooks.json`（`PreToolUse` + `Stop`）、支持 `invoke_subagent` 真独立上下文 | Hook 仅支持同步 `command`；`Stop` 钩子通过 `executionNum > 1` + 会话计数器防止死循环 |
| **Claude Code (`claude`)** | `2.1.227`（本机已安装） | 原生发现 `.claude/skills/`（相对符号链接指向 `.agents/skills/`）、`.claude/agents/` 独立 Subagent、`.claude/settings.json`（`PreToolUse` + `Stop`） | `Stop` 钩子强制检查 `stop_hook_active=true` + `SubagentStop` 豁免，防递归循环 |
| **Codex CLI (`codex`)** | 本机未安装（兼容规范已就绪） | 遵循 Open Agent Skills 标准，自动扫描仓库 `.agents/skills/`，支持 `codex exec` 非交互执行 | 根目录未创建 `AGENTS.md`（因 [scripts/git-pre-commit.sh](../../scripts/git-pre-commit.sh#L10) 明确拦截根目录 `AGENTS.md`）；Codex/Claude/Antigravity 共用 `CLAUDE.md` / `GEMINI.md` / `REVIEW.md` / `.agents/skills/` |
| **GitHub Actions + Gitee Go** | 远程 CI 门禁 | 独立执行 `test-code-review-tools.py`、`test-pipeline-acceptance.py`、`eval-reviewer.py --check-dataset`、`quality-gate.py ci-check`、`scripts/ci.sh` 与 R3/R4 `protocol` 回归 | 绝不信任开发者提交的本地 PASS 文件；远程分支保护需由管理员在 GitHub/Gitee 手工配置 |

---

## 2. 13 态 Quality Gate 状态机

```mermaid
stateDiagram-v2
    [*] --> PENDING: quality-gate.py init
    PENDING --> PRE_VERIFYING: record-verify
    PRE_VERIFYING --> REVIEWING: Pre-PR PASS
    PRE_VERIFYING --> PRE_VERIFICATION_FAILED: Pre-PR FAIL
    PRE_VERIFYING --> BLOCKED: Pre-PR BLOCKED / INCOMPLETE
    PRE_VERIFICATION_FAILED --> PRE_VERIFYING: fix & re-verify
    REVIEWING --> VALIDATING_FINDINGS: record-review
    REVIEWING --> FAILED: record-reviewer-failure
    VALIDATING_FINDINGS --> WAITING_HUMAN_APPROVAL: 0 blocking & 0 unverified P0/P1
    VALIDATING_FINDINGS --> FIX_REQUIRED: blocking findings (round < max)
    VALIDATING_FINDINGS --> BLOCKED: round >= max or missing R4 Security
    FIX_REQUIRED --> FIXING: edi-fix-findings
    FIXING --> RE_REVIEWING: edi-incremental-review
    RE_REVIEWING --> VALIDATING_FINDINGS: record-review (merge)
    RE_REVIEWING --> FAILED: record-reviewer-failure
    WAITING_HUMAN_APPROVAL --> PASS: record-human-approval (all required owners)
    WAITING_HUMAN_APPROVAL --> STALE: code / base / policy changed
    PASS --> STALE: code / base / policy changed
    STALE --> PRE_VERIFYING: re-verify new snapshot
```

### 快照可信度与隔离保证
- **工作区内容指纹（`working_tree_fingerprint`）**：对已暂存 diff、未暂存 diff 与未跟踪文件**真实内容**做 SHA-256，即使未产生新 commit 或文件大小未变，只要内容改动立即触发 `STALE`。
- **规则版本指纹（`review_policy_version`）**：对 `REVIEW.md`、`DOMAIN-INVARIANTS.md`、`RISK-POLICY.md`、`SECURITY-REVIEW.md` 计算 SHA-256，规则变更自动使旧 PASS 失效。
- **并发迭代隔离**：支持 `--iteration-id <id>` 独立存储至 `docs/code-review/local-reports/iterations/<id>.json`（原子写 `tempfile + os.replace`），并发分支/任务绝不复用其他迭代的门禁结果。
- **人机审批分离**：自动化全部通过仅到达 `WAITING_HUMAN_APPROVAL`（`APPROVE_AUTOMATED_ONLY`），必须由人类 Code Owner（R4 须 Core Owner + Security Owner）完成审批后方可进入 `PASS`。

---

## 3. 多层触发与防递归保护

1. **Agent Workflow 层**：`CLAUDE.md` 与 `GEMINI.md` 规定任何产生代码/配置/DDL 变更的任务在宣布完成前必须执行 `edi-quality-gate`；纯问答或只读任务豁免。
2. **Agent Lifecycle Hooks 层**（`.agents/hooks.json` 与 `.claude/settings.json` 共用 [quality-gate-hook.py](../../scripts/code-review/quality-gate-hook.py)）：
   - `PreToolUse`：仅在 `git commit`/`git push` 时检查；命中敏感凭据或根目录禁止文件直接 `deny`；缺少或失效门禁快照时 `ask` 人工确认。
   - `Stop`：仅在存在真实代码/配置/DDL 变更且缺少有效门禁快照时拦截一次；**五重防递归保护**：
     1. 环境变量 `AI_EDI_REVIEW_IN_PROGRESS=1` 直接放行（独立 Reviewer/Subagent 运行期不自拦）；
     2. Claude Code `stop_hook_active=true` 或 `SubagentStop`/`agent_id` 直接放行；
     3. Antigravity `executionNum > 1` 或非 `NO_TOOL_CALL` 直接放行；
     4. 纯问答/无代码变更直接放行；
     5. 每会话磁盘计数上限 1 次（`docs/code-review/local-reports/hook-counters/<session>.json`），彻底杜绝死循环。
3. **本地 Git Hooks 层**（可选启用，不自动改 `.git/hooks`）：运行 `bash scripts/code-review/install-git-hooks.sh` 即可链接 `pre-commit`（[scripts/git-pre-commit.sh](../../scripts/git-pre-commit.sh)）与轻量 `pre-push`（[git-pre-push.sh](../../scripts/code-review/git-pre-push.sh)，<2s 扫描口令、双份 DDL 基线与快照新鲜度）。
4. **远程 CI/CD 层**（[.github/workflows/ci.yml](../../.github/workflows/ci.yml)）：独立运行 `quality-gate.py ci-check`、风险分级、工具与 16 项验收测试、`check-database-secrets.py`、`check-schema-baseline.py`、`scripts/ci.sh` 与 R3/R4 协议测试，完全忽略本地 `PASS` 文件。

---

## 4. 常用操作命令速查

```bash
# 1. 初始化本次迭代独立门禁快照（显式指定基线）
python3 scripts/code-review/quality-gate.py --iteration-id feat-x init \
  --base origin/main --head HEAD --target origin/main --goal "本次迭代目标"

# 2. 执行风险驱动 Pre-PR 自验证并登记证据
python3 scripts/code-review/pre-pr-verify.py --base origin/main --head HEAD --offline \
  --output-json docs/code-review/local-reports/pre-pr-verify.json
python3 scripts/code-review/quality-gate.py --iteration-id feat-x record-verify \
  --input docs/code-review/local-reports/pre-pr-verify.json

# 3. 登记独立 Reviewer + Finding Validator 校验后的结构化 JSON
python3 scripts/code-review/quality-gate.py --iteration-id feat-x record-review \
  --input docs/code-review/local-reports/review-round1.json

# 4. 查看最新门禁与新鲜度（任何代码修改自动判定 STALE）
python3 scripts/code-review/quality-gate.py --iteration-id feat-x status

# 5. 运行全部自动化自测 + 16 项流程验收测试
python3 scripts/code-review/test-code-review-tools.py
python3 scripts/code-review/test-pipeline-acceptance.py
```

---

## 5. 维护规范

- 修改任意 Skill、Hook、状态机或评审规则后，必须执行：
  1. `python3 scripts/code-review/test-code-review-tools.py`
  2. `python3 scripts/code-review/test-pipeline-acceptance.py`
  3. `python3 scripts/code-review/eval-reviewer.py --check-dataset`（变更审查提示词/模型后须重跑盲测评测）
- 新增业务缺陷应优先沉淀为确定性 Java/Python 测试或静态规则，其次追加到 `docs/code-review/eval-dataset/cases.json`，严禁把 `SKILL.md` 写成冗长规则堆砌文件。

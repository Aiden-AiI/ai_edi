#!/usr/bin/env python3
"""Deterministic R1-R4 risk classifier for ai_edi based on real repo paths and diff behavior."""

from __future__ import annotations

import argparse
import json
import re
import subprocess
import sys
from pathlib import Path
from typing import Any

REPO_ROOT = Path(__file__).resolve().parents[2]

RISK_ORDER = {"R1": 1, "R2": 2, "R3": 3, "R4": 4}
RISK_LABELS = {
    "R1": "Quick",
    "R2": "Standard",
    "R3": "Deep",
    "R4": "Critical",
}
MAX_ROUNDS = {"R1": 1, "R2": 3, "R3": 3, "R4": 3}

IGNORE_PREFIXES = (
    "frontend/ai-edi-frontend/node_modules/",
    "data/",
    "ai-edi-app/data/",
    "ai-edi-app/src/main/resources/static/",
)
IGNORE_EXACT = {
    "frontend/ai-edi-frontend/package-lock.json",
}

FORBIDDEN_PATH_RULES: list[tuple[re.Pattern[str], str]] = [
    (re.compile(r"^(apps/.*|package\.json|package-lock\.json|AGENTS\.md)$"), "禁止提交根目录受限路径"),
    (re.compile(r"^(?:.*/)?\.env(?:\..+)?$"), "禁止提交本地环境凭据文件（仅允许 .env.example）"),
    (re.compile(r"^(data/|ai-edi-app/data/)"), "禁止提交本地运行数据与 AS2 密钥目录"),
    (re.compile(r"^(?:.*/)?edi-runtime\.properties"), "禁止提交部署期运行配置"),
    (re.compile(r"^ai-edi-app/(target/classes|src/main/resources)/static/"), "禁止直接提交或修改后端静态产物目录"),
]


def normalize_rel_path(raw: str) -> str:
    return re.sub(r"^(?:\./)+", "", raw.strip())


def find_forbidden_paths(files: list[str]) -> list[str]:
    violations: list[str] = []
    for raw in sorted(set(normalize_rel_path(f) for f in files if f.strip())):
        if raw == ".env.example" or raw.endswith("/.env.example"):
            continue
        for pat, reason in FORBIDDEN_PATH_RULES:
            if pat.search(raw):
                violations.append(f"{reason}: {raw}")
                break
    return violations


def resolve_diff_base(base_ref: str, head_ref: str, cwd: Path = REPO_ROOT) -> str:
    """Resolve merge-base when comparing a base branch/ref to head to avoid unrelated base-branch drift."""
    proc = subprocess.run(
        ["git", "merge-base", base_ref, head_ref],
        cwd=cwd,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        text=True,
        check=False,
    )
    if proc.returncode == 0 and proc.stdout.strip():
        return proc.stdout.strip()
    return base_ref

R4_PATH_RULES: list[tuple[str, str, list[str]]] = [
    (r"^ai-edi-infrastructure/src/main/java/com/yt/ai/infrastructure/transport/as2/", "AS2 传输/加解密/流式通道", ["EDI Protocol", "Security", "Reliability"]),
    (r"^ai-edi-domain/src/main/java/com/yt/ai/domain/as2/", "AS2 领域规则与防 SSRF 回调策略", ["EDI Protocol", "Security"]),
    (r"^ai-edi-app/src/main/java/com/yt/ai/as2/As2.*\.java$", "AS2 运行时、证书、身份与接收入口", ["EDI Protocol", "Security", "Reliability"]),
    (r"^ai-edi-app/src/main/java/com/yt/ai/ops/As2AsyncMdnCoordinator\.java$", "异步 MDN 超时巡检与回调投递", ["EDI Protocol", "Security", "Reliability"]),
    (r"^ai-edi-app/src/main/java/com/yt/ai/auth/", "管理端 OA/本地认证与会话管理", ["Security", "Reliability"]),
    (r"^ai-edi-app/src/main/java/com/yt/ai/governance/", "RBAC 权限拦截、伙伴隔离与审计治理", ["Security", "Business Correctness"]),
    (r"^ai-edi-domain/src/main/java/com/yt/ai/domain/governance/", "RBAC 策略、伙伴范围与数据脱敏领域模型", ["Security", "AI & MCP"]),
    (r"^ai-edi-app/src/main/java/com/yt/ai/as2/AdminAccessFilter\.java$", "管理接口访问控制与同源/强改密拦截", ["Security"]),
    (r"^ai-edi-app/src/main/java/com/yt/ai/as2/AiSecretVault\.java$", "AI 凭据加密保险箱", ["Security", "AI & MCP"]),
    (r"^ai-edi-infrastructure/src/main/java/com/yt/ai/infrastructure/security/", "基础设施凭据加密实现", ["Security"]),
    (r"^ai-edi-app/src/main/java/com/yt/ai/webhook/", "Webhook 节点鉴权与可信代理白名单", ["Security", "Reliability"]),
    (r"^ai-edi-trigger/src/main/java/com/yt/ai/trigger/http/", "HTTP/AS2/Legacy 入站与管理入口", ["Security", "EDI Protocol", "Business Correctness"]),
    (r"^ai-edi-app/src/main/java/com/yt/ai/ops/SafeReplayService\.java$", "幂等安全重放编排（防重复外部投递）", ["Reliability", "Security", "Business Correctness"]),
    (r"^ai-edi-app/src/main/java/com/yt/ai/as2/(ExternalMcpService|McpToolAuthorization)\.java$", "外部 MCP 工具授权与写操作安全边界", ["Security", "AI & MCP"]),
    (r"^ai-edi-infrastructure/src/main/resources/db/", "应用建表 SQL 基线", ["Database & Migration", "Reliability"]),
    (r"^docs/dev-ops/(mysql|sql)/", "运维 MySQL 建表与迁移 SQL", ["Database & Migration", "Reliability"]),
    (r"^ai-edi-infrastructure/src/main/java/com/yt/ai/infrastructure/dao/SchemaGuard\.java$", "只读启动表结构守卫", ["Database & Migration", "Reliability"]),
    (r"^ai-edi-app/src/main/resources/application.*\.yml$", "环境与生产核心配置（安全默认值/连接池/优雅停机）", ["Security", "Reliability", "Architecture"]),
    (r"^docs/dev-ops/(docker-compose.*\.yml|app/)", "容器与部署启动配置", ["Security", "Reliability"]),
    (r"^\.github/", "CI 工作流、CODEOWNERS 与 PR 门禁配置", ["Security", "Architecture"]),
    (r"^(\.agents/hooks\.json|\.claude/settings\.json|scripts/code-review/quality-gate-hook\.py)$", "智能体生命周期 Hook 与提交安全拦截配置", ["Security", "Architecture"]),
    (r"^scripts/(ci\.sh|test-java\.sh|check-database-secrets\.py|check-schema-baseline\.py|git-pre-commit\.sh)$", "核心质量与安全门禁脚本", ["Security", "Test"]),
]

R3_PATH_RULES: list[tuple[str, str, list[str]]] = [
    (r"^ai-edi-app/src/main/java/com/yt/ai/as2/(Order850|OrderInbox|OrderSync).*\.java$", "850 订单入站解析、队列与下游推送", ["Business Correctness", "Reliability", "Performance"]),
    (r"^ai-edi-app/src/main/java/com/yt/ai/(order855|order856|invoice810|outbound)/", "855/856/810 出站单据链路与发送策略", ["Business Correctness", "EDI Protocol", "Reliability"]),
    (r"^ai-edi-app/src/main/java/com/yt/ai/inventory846/", "846 大文件库存流式处理、质量闸门与 IMAP", ["Business Correctness", "EDI Protocol", "Performance", "Reliability"]),
    (r"^ai-edi-app/src/main/java/com/yt/ai/as2/(X12|PartnerGuide|Mapping).*\.java$", "X12/997 协议、伙伴实施指南与映射", ["EDI Protocol", "Business Correctness"]),
    (r"^ai-edi-app/src/main/java/com/yt/ai/(workflow|genericworkflow)/", "工作流编排、MAP 配置与通用工作流 V1", ["Business Correctness", "Architecture", "Reliability"]),
    (r"^ai-edi-app/src/main/java/com/yt/ai/ops/", "异常中心、全链路对账、告警、证书巡检与 850 风控", ["Business Correctness", "Reliability", "AI & MCP"]),
    (r"^ai-edi-app/src/main/java/com/yt/ai/as2/(Ai|EdiAgent|Agent|IncidentAi).*\.java$", "AI 网关、Agent 运行时与异常诊断", ["AI & MCP", "Reliability"]),
    (r"^ai-edi-app/src/main/java/com/yt/ai/as2/(intent|runtime)/", "Agent 意图识别与企业运行时", ["AI & MCP", "Reliability"]),
    (r"^ai-edi-app/src/main/java/com/yt/ai/config/", "Spring 配置与持久化装配", ["Architecture", "Reliability"]),
    (r"^ai-edi-domain/src/main/java/com/yt/ai/domain/(order|order855|order856|inventory846|invoice810|reconcile|mapping|workflow|genericworkflow)/", "核心单据、对账与工作流领域规则", ["Business Correctness", "Architecture"]),
    (r"^ai-edi-domain/src/main/java/com/yt/ai/domain/(x12|translation)/", "X12/997 与翻译领域规则", ["EDI Protocol", "Architecture"]),
    (r"^ai-edi-domain/src/main/java/com/yt/ai/domain/(ai|alert|ops|platform|task|partner)/", "AI 熔断、告警、平台与伙伴领域规则", ["Business Correctness", "Reliability", "AI & MCP"]),
    (r"^ai-edi-infrastructure/src/main/java/com/yt/ai/infrastructure/translation/", "StAEDI X12 翻译与可读化实现", ["EDI Protocol", "Performance"]),
    (r"^ai-edi-infrastructure/src/main/java/com/yt/ai/infrastructure/(dao|adapter)/", "Mapper SQL 与仓储/端口基础设施实现", ["Database & Migration", "Reliability", "Performance"]),
    (r"^(ai-edi-infrastructure|ai-edi-app)/src/main/resources/mybatis/", "MyBatis SQL Mapper 配置", ["Database & Migration", "Security"]),
    (r"^ai-edi-case/src/main/java/com/yt/ai/cases/", "应用用例编排与任务调度处理器", ["Business Correctness", "Reliability", "Architecture"]),
    (r"^ai-edi-trigger/src/main/java/com/yt/ai/trigger/job/", "定时轮询与调度触发器", ["Reliability", "Performance"]),
    (r"^(ai-edi-api|ai-edi-types)/src/main/java/", "对外 API 契约与公共枚举/异常类型", ["Architecture", "Business Correctness"]),
    (r"^pom\.xml$", "Maven 依赖与构建配置", ["Architecture", "Security"]),
]

R2_PATH_RULES: list[tuple[str, str, list[str]]] = [
    (r"^frontend/ai-edi-frontend/apps/web/src/.*\.(ts|tsx|js|jsx)$", "前端控制台业务逻辑与 API 交互", ["Business Correctness", "Test"]),
    (r"^frontend/ai-edi-frontend/packages/", "前端公共组件库", ["Architecture", "Test"]),
    (r"^ai-edi-app/src/main/resources/(prompts|agent-skills|generic-workflow)/", "AI 提示词模板、Agent 技能与工作流定义", ["AI & MCP", "Business Correctness"]),
    (r"^ai-edi-app/src/main/java/com/yt/ai/(archive|health|prompt)/", "归档、健康检查与提示词目录服务", ["Architecture", "Reliability"]),
    (r"^(docs/code-review/|prompts/code-review/|scripts/code-review/|\.agents/skills/|\.claude/(skills|agents)/|REVIEW\.md$|CLAUDE\.md$|GEMINI\.md$)", "Code Review 规范、Skills、提示词与自动化工具", ["Architecture", "Test"]),
    (r"^scripts/", "开发与运维辅助脚本", ["Architecture", "Reliability"]),
    (r"^docs/dev-ops/", "运维文档与部署参考", ["Architecture"]),
]

R1_PATH_RULES: list[tuple[str, str]] = [
    (r".*/src/test/.*", "后端测试文件"),
    (r"^frontend/ai-edi-frontend/apps/web/tests/.*", "前端测试文件"),
    (r"^frontend/ai-edi-frontend/.*\.(css|svg|png|ico)$", "前端静态样式或图标"),
    (r"^(README\.md|docs/.*)$", "项目普通文档"),
]

# Diff behavior escalation rules: (target_risk, regex, description, extra_reviewers)
DIFF_BEHAVIOR_RULES: list[tuple[str, re.Pattern[str], str, list[str]]] = [
    (
        "R4",
        re.compile(r"\b(CREATE\s+TABLE|ALTER\s+TABLE|DROP\s+TABLE|DROP\s+INDEX|ADD\s+CONSTRAINT)\b", re.I),
        "Diff 包含 DDL 数据库结构变更语句",
        ["Database & Migration", "Reliability"],
    ),
    (
        "R4",
        re.compile(r"\b(shouldNotFilter|permitAll|allowAnonymous|allow-anonymous|allowEmptyCidr|allow-empty-cidr|allowUnsigned|allow-unsigned-inbound|allowUnencrypted|allow-unencrypted-inbound|Redirect\.ALWAYS|Redirect\.NORMAL|X509TrustManager|TrustManager)\b"),
        "Diff 触及鉴权放行、安全默认值、TLS 或 HTTP 重定向策略",
        ["Security"],
    ),
    (
        "R4",
        re.compile(r"\b(PrivateKey|KeyStore|SecretKey|PasswordHasher|CredentialCipher|AiSecretVault|EDI_AS2_ADMIN_TOKEN|EDI_AS2_KEYSTORE_PASSWORD|DB_PASSWORD|BEGIN\s+(?:RSA\s+)?PRIVATE\s+KEY)\b"),
        "Diff 触及私钥、密钥库、密码哈希或高敏凭据处理",
        ["Security"],
    ),
    (
        "R3",
        re.compile(r"\b(UNCONFIRMED|MDN_TIMEOUT|Idempotency-Key|acquireReceive|releaseSlots|claimOutbox|@Transactional|@Scheduled|ReentrantReadWriteLock|synchronized)\b"),
        "Diff 触及不可自动重发状态、分布式租约、事务边界或并发锁",
        ["Reliability"],
    ),
    (
        "R3",
        re.compile(r"\b(HttpClient|sendSynchronous|sendAsync|WebClient|RestTemplate|OkHttpClient|AiGatewayService|DataGovernanceRedactor|WRITE_AUTHORIZED|McpToolAuthorization)\b"),
        "Diff 触及外部网络调用、AI 出站脱敏或 MCP 写权限边界",
        ["Security", "AI & MCP", "Reliability"],
    ),
]

NON_MAPPER_SQL_RE = re.compile(
    r'"\s*(SELECT\s|INSERT\s+INTO\s|UPDATE\s+[^"]*SET\s|DELETE\s+FROM\s)|\bJdbcTemplate\b',
    re.I,
)


def is_ignored(path: str) -> bool:
    if path in IGNORE_EXACT:
        return True
    if "/target/" in f"/{path}" or path.startswith("target/"):
        return True
    return any(path.startswith(prefix) for prefix in IGNORE_PREFIXES)


def max_risk(a: str, b: str) -> str:
    return a if RISK_ORDER[a] >= RISK_ORDER[b] else b


def git_run(args: list[str], cwd: Path = REPO_ROOT) -> str:
    proc = subprocess.run(
        ["git", *args],
        cwd=cwd,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        text=True,
        check=False,
    )
    if proc.returncode != 0:
        raise RuntimeError(f"git {' '.join(args)} failed ({proc.returncode}): {proc.stderr.strip()}")
    return proc.stdout


def parse_diff_added_lines(diff_text: str) -> dict[str, list[str]]:
    """Return added/modified lines per file from a unified git diff."""
    per_file: dict[str, list[str]] = {}
    current_file: str | None = None
    for line in diff_text.splitlines():
        if line.startswith("+++ b/"):
            current_file = line[6:].strip()
            per_file.setdefault(current_file, [])
        elif line.startswith("+++ /dev/null"):
            current_file = None
        elif current_file and line.startswith("+") and not line.startswith("+++"):
            per_file[current_file].append(line[1:])
    return per_file


def classify(files: list[str], diff_text: str = "") -> dict[str, Any]:
    active_files: list[str] = []
    ignored_files: list[str] = []
    for raw in sorted(set(f.strip() for f in files if f.strip())):
        # 仅去除相对路径前缀 "./"，不得使用 lstrip("./") 以免误删 .github/ 或 .env.local 的前导点号。
        f = re.sub(r"^(?:\./)+", "", raw)
        if is_ignored(f):
            ignored_files.append(f)
        else:
            active_files.append(f)

    level = "R1"
    reasons: list[dict[str, str]] = []
    reviewers: set[str] = {"Business Correctness"}
    touched_areas: set[str] = set()

    for path in active_files:
        matched = False
        for pattern, desc, roles in R4_PATH_RULES:
            if re.search(pattern, path):
                level = max_risk(level, "R4")
                reasons.append({"risk": "R4", "source": "path", "target": path, "reason": desc})
                reviewers.update(roles)
                matched = True
                break
        if matched:
            continue

        for pattern, desc, roles in R3_PATH_RULES:
            if re.search(pattern, path):
                level = max_risk(level, "R3")
                reasons.append({"risk": "R3", "source": "path", "target": path, "reason": desc})
                reviewers.update(roles)
                matched = True
                break
        if matched:
            continue

        for pattern, desc, roles in R2_PATH_RULES:
            if re.search(pattern, path):
                level = max_risk(level, "R2")
                reasons.append({"risk": "R2", "source": "path", "target": path, "reason": desc})
                reviewers.update(roles)
                matched = True
                break
        if matched:
            continue

        for pattern, desc in R1_PATH_RULES:
            if re.search(pattern, path):
                reasons.append({"risk": "R1", "source": "path", "target": path, "reason": desc})
                matched = True
                break

        if not matched:
            # Unknown non-ignored file defaults conservatively to R2
            level = max_risk(level, "R2")
            reasons.append({"risk": "R2", "source": "path", "target": path, "reason": "未归入 R1 的源码或配置文件（保守归入 R2）"})
            reviewers.update(["Architecture", "Test"])

    # Scan diff content for behavior escalation
    added_by_file = parse_diff_added_lines(diff_text)
    for path, lines in added_by_file.items():
        if is_ignored(path) or "/src/test/" in path or path.startswith("docs/code-review/") or path.startswith("prompts/code-review/"):
            continue
        blob = "\n".join(lines)
        for target_risk, regex, desc, extra_roles in DIFF_BEHAVIOR_RULES:
            if regex.search(blob):
                level = max_risk(level, target_risk)
                reasons.append({"risk": target_risk, "source": "diff_behavior", "target": path, "reason": desc})
                reviewers.update(extra_roles)
        if (
            path.endswith(".java")
            and "/infrastructure/dao/" not in path
            and "/src/test/" not in path
            and NON_MAPPER_SQL_RE.search(blob)
        ):
            level = max_risk(level, "R3")
            reasons.append({
                "risk": "R3",
                "source": "diff_behavior",
                "target": path,
                "reason": "非 Mapper Java 文件中出现 SQL 字面量或 JdbcTemplate（疑似违反持久化分层红线）",
            })
            reviewers.update(["Architecture", "Database & Migration"])

    # Touch flags for verification planning
    for path in active_files:
        if path.startswith("frontend/ai-edi-frontend/"):
            touched_areas.add("frontend")
        if any(path.startswith(m) for m in ("ai-edi-", "pom.xml")):
            touched_areas.add("backend")
        if "/resources/db/" in path or path.startswith("docs/dev-ops/mysql/") or path.startswith("docs/dev-ops/sql/"):
            touched_areas.add("ddl")
        if path.startswith("scripts/code-review/") or path.startswith("docs/code-review/") or path.startswith("prompts/code-review/"):
            touched_areas.add("code_review_system")

    # Baseline specialist requirements by risk tier
    if level in ("R2", "R3", "R4"):
        reviewers.update(["Architecture", "Test"])
    if level in ("R3", "R4"):
        reviewers.update(["Reliability", "Finding Validator"])
    if level == "R4":
        reviewers.add("Security")

    required_gates = ["secret_scan", "schema_baseline", "code_review_tools_test"]
    if "backend" in touched_areas or level in ("R3", "R4"):
        required_gates.append("ai_off_and_arch")
        if level in ("R3", "R4"):
            required_gates.append("java_protocol_tests")
        else:
            required_gates.append("java_functional_tests")
    if "frontend" in touched_areas:
        required_gates.append("frontend_gates")
    if "ddl" in touched_areas:
        required_gates.append("mysql8_migration_dry_run")

    human_approval = {
        "R1": "标准 Owner 审批",
        "R2": "对应模块 Owner 审批",
        "R3": "Core Owner 必审批准",
        "R4": "强制 Core Owner + Security Owner 双签批准（AI APPROVE 不可替代）",
    }[level]

    # Sort reasons highest risk first, deduplicating exact duplicates
    seen_reasons: set[tuple[str, str, str, str]] = set()
    unique_reasons: list[dict[str, str]] = []
    for r in sorted(reasons, key=lambda x: (-RISK_ORDER[x["risk"]], x["source"], x["target"], x["reason"])):
        key = (r["risk"], r["source"], r["target"], r["reason"])
        if key not in seen_reasons:
            seen_reasons.add(key)
            unique_reasons.append(r)

    return {
        "risk_level": level,
        "risk_label": RISK_LABELS[level],
        "max_auto_review_rounds": MAX_ROUNDS[level],
        "escalate_human_after_cap": level == "R4",
        "human_approval_requirement": human_approval,
        "required_reviewers": sorted(reviewers),
        "required_gates": required_gates,
        "touched_areas": sorted(touched_areas),
        "active_file_count": len(active_files),
        "ignored_file_count": len(ignored_files),
        "active_files": active_files,
        "ignored_files": ignored_files,
        "reasons": unique_reasons,
    }


def format_markdown(result: dict[str, Any]) -> str:
    lines = [
        f"### 风险分级结果：`{result['risk_level']} — {result['risk_label']}`",
        "",
        f"- **有效变更文件数**：{result['active_file_count']}（已忽略生成物/锁文件：{result['ignored_file_count']}）",
        f"- **自动审查轮次上限**：{result['max_auto_review_rounds']} 轮"
        + ("（未收敛立即升级人工决策）" if result["escalate_human_after_cap"] else ""),
        f"- **人工审批要求**：{result['human_approval_requirement']}",
        f"- **必选专项 Reviewer**：{', '.join(result['required_reviewers'])}",
        f"- **必跑门禁**：{', '.join(result['required_gates'])}",
        "",
        "#### 判定依据（按风险从高到低）",
    ]
    if not result["reasons"]:
        lines.append("- 无有效变更文件，默认 `R1`。")
    else:
        for item in result["reasons"][:25]:
            lines.append(f"- **[{item['risk']} / {item['source']}]** `{item['target']}` — {item['reason']}")
        if len(result["reasons"]) > 25:
            lines.append(f"- *（另有 {len(result['reasons']) - 25} 条较低风险依据省略，完整见 JSON 输出）*")
    return "\n".join(lines)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Classify ai_edi changes into R1-R4 risk tiers.")
    parser.add_argument("--base", help="Base git ref/SHA (used with --head)")
    parser.add_argument("--head", default="HEAD", help="Head git ref/SHA (default: HEAD)")
    parser.add_argument("--staged", action="store_true", help="Inspect staged git changes")
    parser.add_argument("--working-tree", action="store_true", help="Inspect unstaged + staged git changes")
    parser.add_argument("--files", nargs="*", help="Explicit file paths instead of querying git")
    parser.add_argument("--diff-file", help="Optional unified diff file to inspect alongside --files")
    parser.add_argument("--format", choices=["json", "markdown"], default="json")
    args = parser.parse_args(argv)

    diff_text = ""
    if args.files is not None:
        files = args.files
        if args.diff_file:
            diff_text = Path(args.diff_file).read_text(encoding="utf-8", errors="replace")
    elif args.staged:
        files = git_run(["diff", "--cached", "--name-only"]).splitlines()
        diff_text = git_run(["diff", "--cached", "-U0"])
    elif args.working_tree:
        files = (
            git_run(["diff", "--name-only"]).splitlines()
            + git_run(["diff", "--cached", "--name-only"]).splitlines()
            + git_run(["ls-files", "--others", "--exclude-standard"]).splitlines()
        )
        diff_text = git_run(["diff", "-U0"]) + "\n" + git_run(["diff", "--cached", "-U0"])
    elif args.base:
        diff_base = resolve_diff_base(args.base, args.head)
        files = git_run(["diff", "--name-only", f"{diff_base}..{args.head}"]).splitlines()
        diff_text = git_run(["diff", "-U0", f"{diff_base}..{args.head}"])
    else:
        # Default: compare HEAD~1..HEAD if available, else staged + working tree
        try:
            files = git_run(["diff", "--name-only", "HEAD~1..HEAD"]).splitlines()
            diff_text = git_run(["diff", "-U0", "HEAD~1..HEAD"])
        except RuntimeError:
            files = git_run(["diff", "--name-only"]).splitlines()
            diff_text = git_run(["diff", "-U0"])

    result = classify(files, diff_text)
    if args.format == "markdown":
        print(format_markdown(result))
    else:
        print(json.dumps(result, ensure_ascii=False, indent=2))
    return 0


if __name__ == "__main__":
    sys.exit(main())

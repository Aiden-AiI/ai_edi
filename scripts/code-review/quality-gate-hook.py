#!/usr/bin/env python3
"""Lifecycle Hook handler shared by Antigravity (.agents/hooks.json) and Claude Code (.claude/settings.json).

Supports two lifecycle events:
1. `pre-tool-use`: Tokenizes shell segments accurately to catch `git` / `*/git` with global options
   (`-C`, `-c`, `--git-dir`, etc.) before `commit`/`push`; hard-denies forbidden files or secrets;
   checks both `gate-state.json` and `iterations/*.json` for a fresh automated gate pass.
2. `stop`: Runs when an agent attempts to finish a turn.
   - Immediately allows pure Q&A / read-only tasks (no actionable code/config/DDL changes).
   - Strict anti-recursion & subagent protection: honors AI_EDI_REVIEW_IN_PROGRESS, Claude's
     stop_hook_active/SubagentStop/agent_id, Antigravity's executionNum > 1 / non-NO_TOOL_CALL,
     active REVIEWING/VALIDATING_FINDINGS/RE_REVIEWING snapshots, read-only reviewer prompts,
     and per-session block cap (max 1).
"""

from __future__ import annotations

import argparse
import importlib.util
import json
import os
import re
import shlex
import subprocess
import sys
from pathlib import Path
from typing import Any

REPO_ROOT = Path(__file__).resolve().parents[2]
TOOLS_DIR = Path(__file__).resolve().parent
LOCAL_REPORTS = REPO_ROOT / "docs/code-review/local-reports"
STATE_PATH = LOCAL_REPORTS / "gate-state.json"
COUNTERS_DIR = LOCAL_REPORTS / "hook-counters"

CODE_OR_CONFIG_RE = re.compile(
    r"^(ai-edi-|frontend/ai-edi-frontend/apps/web/src/|frontend/ai-edi-frontend/packages/|scripts/|docs/dev-ops/|\.github/|\.agents/hooks\.json|\.claude/settings\.json|pom\.xml)"
)

GIT_FLAGS_WITH_ARG = {
    "-C",
    "-c",
    "--git-dir",
    "--work-tree",
    "--namespace",
    "--super-prefix",
    "--config-env",
    "--exec-path",
    "--list-cmds",
}
SHELL_SEPARATORS = {";", "&&", "||", "|", "&", "\n", "(", ")"}
SHELL_KEYWORDS = {"if", "then", "else", "elif", "fi", "do", "done", "while", "until", "!"}
WRAPPER_FLAGS_WITH_ARG = {"-u", "--unset", "-C", "--chdir", "-S"}


def load_tool(name: str, filename: str) -> Any:
    spec = importlib.util.spec_from_file_location(name, TOOLS_DIR / filename)
    assert spec and spec.loader
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


def is_git_commit_or_push(cmd: str) -> bool:
    """Detect git commit/push across chained commands, global flags with args, and path-qualified git."""
    if not cmd or "git" not in cmd:
        return False
    # Split shell control operators cleanly while preserving quoted arguments
    try:
        lexer = shlex.shlex(cmd, posix=True, punctuation_chars=";&|\n()")
        lexer.whitespace_split = True
        tokens = list(lexer)
    except ValueError:
        # Unbalanced quotes fallback: conservative regex check
        return bool(re.search(r"(?:^|[\s;&|/(])git\b.*\b(commit|push)\b", cmd))

    segments: list[list[str]] = []
    current: list[str] = []
    for tok in tokens:
        if tok in SHELL_SEPARATORS or set(tok) <= {";", "&", "|", "\n", "(", ")"}:
            if current:
                segments.append(current)
                current = []
        else:
            current.append(tok)
    if current:
        segments.append(current)

    for seg in segments:
        idx = 0
        # Skip leading shell keywords, env assignments, and env/command/sudo wrappers (including their flags)
        while idx < len(seg):
            t = seg[idx]
            if t in SHELL_KEYWORDS or re.match(r"^[A-Za-z_][A-Za-z0-9_]*=", t):
                idx += 1
                continue
            if t in ("env", "command", "sudo"):
                idx += 1
                while idx < len(seg) and seg[idx].startswith("-"):
                    if seg[idx] in WRAPPER_FLAGS_WITH_ARG:
                        idx += 2
                    else:
                        idx += 1
                continue
            break
        if idx >= len(seg):
            continue
        binary = Path(seg[idx]).name
        if binary != "git":
            continue
        idx += 1
        while idx < len(seg):
            t = seg[idx]
            if t in GIT_FLAGS_WITH_ARG:
                idx += 2
                continue
            if t.startswith("-"):
                idx += 1
                continue
            if t in ("commit", "push"):
                return True
            break
    return False


def extract_command(payload: dict[str, Any], platform: str) -> str:
    if platform == "claude":
        return str((payload.get("tool_input") or {}).get("command", ""))
    args = (payload.get("toolCall") or {}).get("args") or {}
    return str(args.get("CommandLine") or args.get("command") or "")


def emit_pre_tool_use(platform: str, decision: str, reason: str = "") -> int:
    if platform == "claude":
        out: dict[str, Any] = {
            "hookSpecificOutput": {
                "hookEventName": "PreToolUse",
                "permissionDecision": decision,
            }
        }
        if reason:
            out["hookSpecificOutput"]["permissionDecisionReason"] = reason
        print(json.dumps(out, ensure_ascii=False))
        return 0
    out = {"decision": decision}
    if reason:
        out["reason"] = reason
    print(json.dumps(out, ensure_ascii=False))
    return 0


def emit_stop(platform: str, block: bool, reason: str = "") -> int:
    if platform == "claude":
        if block:
            print(reason, file=sys.stderr)
            return 2
        return 0
    if block:
        print(json.dumps({"decision": "continue", "reason": reason}, ensure_ascii=False))
    else:
        print(json.dumps({"decision": "allow"}, ensure_ascii=False))
    return 0


def check_staged_forbidden(repo_root: Path = REPO_ROOT) -> list[str]:
    proc = subprocess.run(
        ["git", "diff", "--cached", "--name-only"],
        cwd=repo_root,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        text=True,
        check=False,
    )
    if proc.returncode != 0:
        return []
    classifier = load_tool("classify_risk", "classify-risk.py")
    return classifier.find_forbidden_paths(proc.stdout.splitlines())


def run_secret_scan(repo_root: Path = REPO_ROOT) -> tuple[bool, str]:
    script = repo_root / "scripts/check-database-secrets.py"
    if not script.is_file():
        return True, ""
    proc = subprocess.run(
        [sys.executable, str(script)],
        cwd=repo_root,
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        text=True,
        check=False,
    )
    return proc.returncode == 0, proc.stdout.strip()


def has_actionable_working_changes(repo_root: Path = REPO_ROOT) -> list[str]:
    changed: set[str] = set()
    for args in (["diff", "--name-only"], ["diff", "--cached", "--name-only"], ["ls-files", "--others", "--exclude-standard"]):
        proc = subprocess.run(["git", *args], cwd=repo_root, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True, check=False)
        if proc.returncode == 0:
            for line in proc.stdout.splitlines():
                f = line.strip()
                if f and not f.startswith("docs/code-review/local-reports/") and CODE_OR_CONFIG_RE.match(f):
                    changed.add(f)
    return sorted(changed)


def inspect_gate_state(
    state_path: Path = STATE_PATH,
    repo_root: Path = REPO_ROOT,
) -> tuple[bool, str, dict[str, Any] | None]:
    """Check gate-state.json AND iterations/*.json for a fresh matching snapshot."""
    try:
        qg = load_tool("quality_gate", "quality-gate.py")
        _, state, gate = qg.find_matching_snapshot(repo_root=repo_root, default_state_path=state_path)
        if state is None or gate is None:
            return False, "缺少 edi-quality-gate 状态快照", None
        if gate["automated_gate_passed"]:
            return True, "", gate
        return (
            False,
            f"当前状态={gate['final_decision']}，下一步={gate['next_skill']}（{'; '.join(gate['reasons'][:2])}）",
            gate,
        )
    except Exception as ex:
        return False, f"门禁状态核验异常: {ex}", None


def check_gate_freshness(state_path: Path = STATE_PATH, repo_root: Path = REPO_ROOT) -> tuple[bool, str]:
    ok, detail, _ = inspect_gate_state(state_path, repo_root)
    return ok, detail


def evaluate_command(cmd: str, state_path: Path = STATE_PATH, repo_root: Path = REPO_ROOT) -> tuple[str, str]:
    if not is_git_commit_or_push(cmd):
        return "allow", ""
    forbidden = check_staged_forbidden(repo_root)
    if forbidden:
        return "deny", f"禁止提交敏感或受限文件: {'; '.join(forbidden)}"
    ok_secret, scan_out = run_secret_scan(repo_root)
    if not ok_secret:
        return "deny", f"数据库口令扫描未通过，阻止提交/推送: {scan_out[:240]}"
    fresh_ok, detail = check_gate_freshness(state_path, repo_root)
    if fresh_ok:
        return "allow", ""
    return (
        "ask",
        f"edi-quality-gate 尚未就绪（{detail}）。建议先运行 edi-quality-gate 完成自验证与独立审查，确认是否仍要继续？",
    )


def _looks_like_reviewer_subagent(payload: dict[str, Any]) -> bool:
    if payload.get("isSubagent") is True or payload.get("agent_id") or payload.get("hook_event_name") == "SubagentStop":
        return True
    # Antigravity 兜底：仅当提示词明确同时具备严格只读且独立审查子智能体角色定义时豁免，绝不凭裸 Skill 名放行普通开发提示词（CR-008）。
    last_input = str(payload.get("lastUserInput") or "").strip().lower()
    if not last_input:
        return False
    return "strictly read-only" in last_input and "independent" in last_input


def evaluate_stop(
    payload: dict[str, Any],
    platform: str,
    *,
    state_path: Path = STATE_PATH,
    repo_root: Path = REPO_ROOT,
    counters_dir: Path = COUNTERS_DIR,
    env: dict[str, str] | None = None,
) -> tuple[bool, str]:
    """Return (should_block, reason). Strictly guarded against recursion, subagent stalls, and infinite loops."""
    run_env = os.environ if env is None else env
    if run_env.get("AI_EDI_REVIEW_IN_PROGRESS") == "1" or run_env.get("AI_EDI_STOP_HOOK_DISABLED") == "1":
        return False, ""

    if _looks_like_reviewer_subagent(payload):
        return False, ""

    if platform == "claude":
        if payload.get("stop_hook_active") is True:
            return False, ""
    else:
        if payload.get("terminationReason") not in (None, "", "NO_TOOL_CALL"):
            return False, ""
        if int(payload.get("executionNum", 1) or 1) > 1:
            return False, ""

    changed_files = has_actionable_working_changes(repo_root)
    if not changed_files:
        return False, ""

    fresh_ok, detail, _ = inspect_gate_state(state_path, repo_root)
    if fresh_ok:
        return False, ""

    session_id = str(payload.get("session_id") or payload.get("conversationId") or "default")
    safe_sid = re.sub(r"[^A-Za-z0-9._-]", "_", session_id)[:64]
    counters_dir.mkdir(parents=True, exist_ok=True)
    counter_file = counters_dir / f"{safe_sid}.json"
    count = 0
    if counter_file.is_file():
        try:
            count = int(json.loads(counter_file.read_text(encoding="utf-8")).get("blocks", 0))
        except Exception:
            count = 0
    if count >= 1:
        return False, ""

    counter_file.write_text(json.dumps({"blocks": count + 1}, ensure_ascii=False), encoding="utf-8")
    return (
        True,
        f"检测到 {len(changed_files)} 个代码/配置/DDL 变更文件尚未通过最新 edi-quality-gate（{detail}）。"
        f"请先按 edi-quality-gate 流程完成 Pre-PR 自验证与独立 Code Review 后再结束任务（为防死循环，本会话最多自动拦截 1 次）。",
    )


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="PreToolUse & Stop quality-gate hook for Antigravity and Claude Code.")
    parser.add_argument("--platform", choices=["antigravity", "claude"], default="antigravity")
    parser.add_argument("--event", choices=["pre-tool-use", "stop"], default="pre-tool-use")
    args = parser.parse_args(argv)

    raw = sys.stdin.read().strip()
    payload: dict[str, Any] = {}
    if raw:
        try:
            payload = json.loads(raw)
        except json.JSONDecodeError:
            payload = {}

    if args.event == "stop":
        block, reason = evaluate_stop(payload, args.platform)
        return emit_stop(args.platform, block, reason)

    cmd = extract_command(payload, args.platform)
    decision, reason = evaluate_command(cmd)
    return emit_pre_tool_use(args.platform, decision, reason)


if __name__ == "__main__":
    sys.exit(main())

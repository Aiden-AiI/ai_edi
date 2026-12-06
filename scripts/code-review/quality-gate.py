#!/usr/bin/env python3
"""Skill-driven Automated Code Review Quality Gate state machine for ai_edi.

Implements:
- Explicit 13-state machine with legal transition enforcement
- Per-iteration isolated storage (prevents concurrent iteration cross-contamination)
- Content-hashed working_tree_fingerprint + diff_fingerprint + review_policy_version
- Distinction between automated approval (WAITING_HUMAN_APPROVAL) and final PASS (with human approvals)
- Independent remote CI verification (`ci-check`) that never trusts local developer PASS files
"""

from __future__ import annotations

import argparse
import hashlib
import importlib.util
import json
import os
import re
import subprocess
import sys
import tempfile
import uuid
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

REPO_ROOT = Path(__file__).resolve().parents[2]
TOOLS_DIR = Path(__file__).resolve().parent
LOCAL_REPORTS_DIR = REPO_ROOT / "docs/code-review/local-reports"
ITERATIONS_DIR = LOCAL_REPORTS_DIR / "iterations"
DEFAULT_STATE_PATH = LOCAL_REPORTS_DIR / "gate-state.json"
SKILL_VERSION = "edi-quality-gate@2.0.0"

STATES = {
    "PENDING",
    "PRE_VERIFYING",
    "PRE_VERIFICATION_FAILED",
    "REVIEWING",
    "VALIDATING_FINDINGS",
    "FIX_REQUIRED",
    "FIXING",
    "RE_REVIEWING",
    "WAITING_HUMAN_APPROVAL",
    "PASS",
    "FAILED",
    "BLOCKED",
    "STALE",
}

ALLOWED_TRANSITIONS: dict[str, set[str]] = {
    "PENDING": {"PRE_VERIFYING", "BLOCKED", "STALE"},
    "PRE_VERIFYING": {"REVIEWING", "PRE_VERIFICATION_FAILED", "BLOCKED", "STALE"},
    "PRE_VERIFICATION_FAILED": {"PRE_VERIFYING", "FIXING", "BLOCKED", "STALE"},
    "REVIEWING": {"PRE_VERIFYING", "VALIDATING_FINDINGS", "WAITING_HUMAN_APPROVAL", "FIX_REQUIRED", "FAILED", "BLOCKED", "STALE"},
    "VALIDATING_FINDINGS": {"PRE_VERIFYING", "WAITING_HUMAN_APPROVAL", "FIX_REQUIRED", "BLOCKED", "FAILED", "STALE"},
    "FIX_REQUIRED": {"PRE_VERIFYING", "FIXING", "RE_REVIEWING", "FAILED", "BLOCKED", "STALE"},
    "FIXING": {"PRE_VERIFYING", "RE_REVIEWING", "FAILED", "BLOCKED", "STALE"},
    "RE_REVIEWING": {"PRE_VERIFYING", "VALIDATING_FINDINGS", "WAITING_HUMAN_APPROVAL", "FIX_REQUIRED", "FAILED", "BLOCKED", "STALE"},
    "WAITING_HUMAN_APPROVAL": {"PASS", "STALE", "BLOCKED", "PRE_VERIFYING"},
    "PASS": {"STALE", "PRE_VERIFYING"},
    "FAILED": {"REVIEWING", "RE_REVIEWING", "PRE_VERIFYING", "BLOCKED", "STALE"},
    "BLOCKED": {"REVIEWING", "RE_REVIEWING", "PRE_VERIFYING", "FIXING", "FAILED", "STALE"},
    "STALE": {"PRE_VERIFYING", "PENDING", "BLOCKED"},
}

POLICY_FILES = [
    "REVIEW.md",
    "docs/code-review/DOMAIN-INVARIANTS.md",
    "docs/code-review/RISK-POLICY.md",
    "docs/code-review/SECURITY-REVIEW.md",
]

HUMAN_APPROVAL_ROLES = {
    "R1": ["CODE_OWNER"],
    "R2": ["MODULE_OWNER"],
    "R3": ["CORE_OWNER"],
    "R4": ["CORE_OWNER", "SECURITY_OWNER"],
}


def load_tool(name: str, filename: str) -> Any:
    spec = importlib.util.spec_from_file_location(name, TOOLS_DIR / filename)
    assert spec and spec.loader
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


def git_cmd(args: list[str], cwd: Path = REPO_ROOT, allow_fail: bool = False) -> tuple[int, str]:
    proc = subprocess.run(
        ["git", *args],
        cwd=cwd,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        text=True,
        check=False,
    )
    if proc.returncode != 0 and not allow_fail:
        raise RuntimeError(f"git {' '.join(args)} failed: {proc.stderr.strip()}")
    return proc.returncode, proc.stdout.strip()


def compute_policy_version(repo_root: Path = REPO_ROOT) -> str:
    h = hashlib.sha256()
    for rel in POLICY_FILES:
        p = repo_root / rel
        if p.is_file():
            h.update(rel.encode("utf-8"))
            h.update(p.read_bytes())
    return h.hexdigest()[:16]


def compute_working_tree_fingerprint(repo_root: Path, staged_files: list[str], unstaged_files: list[str], untracked_files: list[str]) -> str:
    """Content-based hash of uncommitted working tree state so even same-size edits invalidate stale snapshots."""
    h = hashlib.sha256()
    _, staged_diff = git_cmd(["diff", "--cached"], cwd=repo_root, allow_fail=True)
    _, unstaged_diff = git_cmd(["diff"], cwd=repo_root, allow_fail=True)
    h.update(b"STAGED\n")
    h.update(staged_diff.encode("utf-8", errors="replace"))
    h.update(b"\nUNSTAGED\n")
    h.update(unstaged_diff.encode("utf-8", errors="replace"))
    h.update(b"\nUNTRACKED\n")
    for uf in sorted(set(untracked_files)):
        if uf.startswith("docs/code-review/local-reports/"):
            continue
        p = repo_root / uf
        h.update(f"FILE:{uf}\n".encode("utf-8"))
        if p.is_file():
            # Bound large binary reads safely while hashing full text files
            data = p.read_bytes()
            h.update(hashlib.sha256(data).digest())
    return h.hexdigest()[:16]


def resolve_git_context(
    base_ref: str | None,
    head_ref: str = "HEAD",
    target_branch: str | None = None,
    repo_root: Path = REPO_ROOT,
) -> dict[str, Any]:
    _, current_branch = git_cmd(["rev-parse", "--abbrev-ref", "HEAD"], cwd=repo_root)
    _, head_sha = git_cmd(["rev-parse", head_ref], cwd=repo_root)

    limitations: list[str] = []
    resolved_target = target_branch
    if not resolved_target:
        for candidate in ("origin/main", "main"):
            rc, _ = git_cmd(["rev-parse", "--verify", candidate], cwd=repo_root, allow_fail=True)
            if rc == 0:
                resolved_target = candidate
                break

    if base_ref:
        _, base_sha = git_cmd(["rev-parse", base_ref], cwd=repo_root)
        rc_mb, merge_base = git_cmd(["merge-base", base_sha, head_sha], cwd=repo_root, allow_fail=True)
        merge_base = merge_base if rc_mb == 0 else base_sha
    elif resolved_target:
        _, target_sha = git_cmd(["rev-parse", resolved_target], cwd=repo_root)
        rc_mb, merge_base = git_cmd(["merge-base", target_sha, head_sha], cwd=repo_root, allow_fail=True)
        base_sha = merge_base if rc_mb == 0 else target_sha
        if base_sha == head_sha:
            limitations.append(
                f"当前 HEAD 与目标分支 {resolved_target} 的 merge-base 相同，仅存在工作区/暂存区变更或需显式指定 --base。"
            )
    else:
        base_sha = ""
        merge_base = ""
        limitations.append("未显式指定 --base 且未找到 origin/main 或 main，无法确定提交基线，请显式传入 --base。")

    diff_base = merge_base or base_sha
    _, committed_out = git_cmd(["diff", "--name-only", f"{diff_base}..{head_sha}"], cwd=repo_root, allow_fail=True) if diff_base else (0, "")
    _, staged_out = git_cmd(["diff", "--cached", "--name-only"], cwd=repo_root, allow_fail=True)
    _, unstaged_out = git_cmd(["diff", "--name-only"], cwd=repo_root, allow_fail=True)
    _, untracked_out = git_cmd(["ls-files", "--others", "--exclude-standard"], cwd=repo_root, allow_fail=True)

    committed_files = [f for f in committed_out.splitlines() if f.strip()]
    staged_files = [f for f in staged_out.splitlines() if f.strip()]
    unstaged_files = [f for f in unstaged_out.splitlines() if f.strip()]
    untracked_files = [
        f for f in untracked_out.splitlines()
        if f.strip() and not f.startswith("docs/code-review/local-reports/")
    ]
    all_files = sorted(set(committed_files + staged_files + unstaged_files + untracked_files))

    wt_fp = compute_working_tree_fingerprint(repo_root, staged_files, unstaged_files, untracked_files)
    diff_hasher = hashlib.sha256()
    diff_hasher.update(f"base={diff_base}\nhead={head_sha}\nwt={wt_fp}\n".encode("utf-8"))
    if diff_base and diff_base != head_sha:
        _, committed_diff = git_cmd(["diff", f"{diff_base}..{head_sha}"], cwd=repo_root, allow_fail=True)
        diff_hasher.update(committed_diff.encode("utf-8", errors="replace"))
    diff_fp = diff_hasher.hexdigest()[:16]

    return {
        "repository": repo_root.name,
        "current_branch": current_branch,
        "target_branch": resolved_target or "UNSPECIFIED",
        "base_sha": base_sha,
        "head_sha": head_sha,
        "merge_base": merge_base,
        "committed_files": committed_files,
        "staged_files": staged_files,
        "unstaged_files": unstaged_files,
        "untracked_files": untracked_files,
        "all_changed_files": all_files,
        "working_tree_fingerprint": wt_fp,
        "diff_fingerprint": diff_fp,
        "baseline_limitations": limitations,
    }


def collect_diff_text(ctx: dict[str, Any], repo_root: Path = REPO_ROOT) -> str:
    chunks: list[str] = []
    diff_base = ctx.get("merge_base") or ctx.get("base_sha")
    if diff_base and diff_base != ctx["head_sha"]:
        _, out = git_cmd(["diff", "-U0", f"{diff_base}..{ctx['head_sha']}"], cwd=repo_root, allow_fail=True)
        chunks.append(out)
    _, staged = git_cmd(["diff", "--cached", "-U0"], cwd=repo_root, allow_fail=True)
    _, unstaged = git_cmd(["diff", "-U0"], cwd=repo_root, allow_fail=True)
    chunks.extend([staged, unstaged])
    return "\n".join(c for c in chunks if c)


def transition_state(state: dict[str, Any], target_state: str, note: str = "") -> None:
    if target_state not in STATES:
        raise ValueError(f"Unknown quality gate state: {target_state}")
    current = state.get("state", "PENDING")
    if current != target_state and target_state not in ALLOWED_TRANSITIONS.get(current, set()):
        raise ValueError(f"Illegal state transition: {current} -> {target_state}")
    state["state"] = target_state
    history = state.setdefault("state_history", [])
    history.append({
        "from": current,
        "to": target_state,
        "at": datetime.now(timezone.utc).isoformat(),
        "note": note,
    })


def compute_gate_verdict(
    state: dict[str, Any],
    current_diff_fp: str | None = None,
    current_wt_fp: str | None = None,
    current_policy_ver: str | None = None,
) -> dict[str, Any]:
    reasons: list[str] = []
    stale = False
    if current_diff_fp and current_diff_fp != state.get("diff_fingerprint"):
        stale = True
        reasons.append("代码或审查基线自上次门禁快照后已变化（diff_fingerprint 不一致），旧结果已失效（STALE）。")
    if current_wt_fp and current_wt_fp != state.get("working_tree_fingerprint"):
        stale = True
        reasons.append("未提交工作区内容已变化（working_tree_fingerprint 不一致），旧结果已失效（STALE）。")
    if current_policy_ver and current_policy_ver != state.get("review_policy_version"):
        stale = True
        reasons.append("审查规则文档版本已变更（review_policy_version 不一致），需按新规则重新验证（STALE）。")

    risk = state.get("risk", {})
    risk_level = state.get("risk_level") or risk.get("risk_level", "R4")
    verify = state.get("test_evidence")
    review = state.get("latest_review_eval")
    rev_exec = state.get("reviewer_execution_status", "NOT_RUN")
    req_humans = state.get("required_human_approvals", HUMAN_APPROVAL_ROLES.get(risk_level, ["CORE_OWNER"]))
    recorded_roles = set()
    for a in state.get("human_approvals_recorded", []):
        a_diff = a.get("approved_diff_fingerprint")
        a_wt = a.get("approved_working_tree_fingerprint")
        if a_diff and current_diff_fp and a_diff != current_diff_fp:
            continue
        if a_wt and current_wt_fp and a_wt != current_wt_fp:
            continue
        recorded_roles.add(a.get("role"))
    missing_humans = [r for r in req_humans if r not in recorded_roles]

    if state.get("baseline_limitations") and not state.get("base_sha"):
        reasons.append("审查基线无法确定（base_sha 为空）。")

    if not verify:
        reasons.append("缺少 Pre-PR 自验证证据（需执行 edi-pre-pr-verification）。")
    elif verify.get("overall_status") != "PASS":
        reasons.append(f"Pre-PR 自验证未通过（status={verify.get('overall_status')}）。")
    else:
        # 强绑定 test_evidence 的快照指纹，防止 record-verify 之后改代码却直接 record-review 绕过验证。
        v_diff = verify.get("verified_diff_fingerprint")
        v_wt = verify.get("verified_working_tree_fingerprint")
        if v_diff and current_diff_fp and v_diff != current_diff_fp:
            stale = True
            reasons.append("Pre-PR 自验证证据已过期（代码在 record-verify 后发生了变更），必须重新运行 pre-pr-verify 与 record-verify。")
        if v_wt and current_wt_fp and v_wt != current_wt_fp:
            stale = True
            reasons.append("Pre-PR 自验证工作区快照已过期，必须重新运行 pre-pr-verify 与 record-verify。")

    if rev_exec == "FAILED":
        reasons.append(f"Reviewer 执行失败（{state.get('reviewer_failure_reason', 'unknown error')}），严禁视为审查通过。")
    elif not review:
        reasons.append("缺少独立 Code Review 结论（需执行 edi-code-review + edi-finding-validator）。")
    else:
        # 强绑定 review 结论与当前快照/规则版本，防止代码变更后仅重跑 record-verify 绕过独立审查（CR-009）。
        r_diff = review.get("reviewed_diff_fingerprint")
        r_wt = review.get("reviewed_working_tree_fingerprint")
        r_pol = review.get("reviewed_policy_version")
        if (r_diff and current_diff_fp and r_diff != current_diff_fp) or (r_wt and current_wt_fp and r_wt != current_wt_fp) or (r_pol and current_policy_ver and r_pol != current_policy_ver):
            stale = True
            reasons.append("独立 Code Review 结论已过期（代码或审查规则在最近一次审查后发生变化），必须重新执行独立增量复审。")
        gate = review.get("gate_decision")
        if gate == "NEEDS_FIX":
            reasons.append(
                f"存在未解决阻断项或高危未验证风险（blocking={review.get('open_blocking_ids')}, "
                f"unverified_high={review.get('unverified_high_risk_ids')}），需执行 edi-fix-findings 与 edi-incremental-review。"
            )
        elif gate in ("BLOCKED", "ESCALATE_HUMAN", "INVALID_SCHEMA"):
            reasons.append(f"审查收敛门禁为 {gate}（已达轮次上限或需人工决策，绝不自动放行）。")

    if risk_level == "R4" and review and not any(
        r.lower() == "security" for r in state.get("completed_reviewers", [])
    ):
        reasons.append("R4 关键风险变更必须完成独立 Security Review（edi-security-review）。")

    if stale:
        derived_state = "STALE"
        final_decision = "STALE"
        exit_code = 2
    elif rev_exec == "FAILED":
        derived_state = "FAILED"
        final_decision = "FAILED"
        exit_code = 2
    elif not verify:
        derived_state = "PENDING"
        final_decision = "BLOCKED"
        exit_code = 2
    elif verify.get("overall_status") == "FAIL":
        derived_state = "PRE_VERIFICATION_FAILED"
        final_decision = "REQUEST_CHANGES"
        exit_code = 1
    elif verify.get("overall_status") in ("BLOCKED", "INCOMPLETE"):
        derived_state = "BLOCKED"
        final_decision = "BLOCKED"
        exit_code = 2
    elif not review:
        derived_state = "REVIEWING"
        final_decision = "BLOCKED"
        exit_code = 2
    elif review.get("gate_decision") in ("BLOCKED", "ESCALATE_HUMAN", "INVALID_SCHEMA"):
        derived_state = "BLOCKED"
        final_decision = "BLOCKED"
        exit_code = 2
    elif review.get("gate_decision") == "NEEDS_FIX":
        derived_state = "FIX_REQUIRED"
        final_decision = "REQUEST_CHANGES"
        exit_code = 1
    elif reasons:
        derived_state = "BLOCKED"
        final_decision = "BLOCKED"
        exit_code = 2
    elif missing_humans:
        derived_state = "WAITING_HUMAN_APPROVAL"
        final_decision = "APPROVE_AUTOMATED_ONLY"
        exit_code = 0
    else:
        derived_state = "PASS"
        final_decision = "PASS"
        exit_code = 0

    next_skill_map = {
        "PASS": "NONE (All automated gates & required human approvals satisfied)",
        "APPROVE_AUTOMATED_ONLY": f"HUMAN_APPROVAL_REQUIRED ({', '.join(missing_humans)}) — AI 结果不能替代必需人工审批",
        "REQUEST_CHANGES": "edi-fix-findings -> edi-incremental-review" if verify and verify.get("overall_status") == "PASS" else "edi-pre-pr-verification",
        "STALE": "edi-pre-pr-verification -> edi-code-review (refresh stale snapshot)",
        "FAILED": "edi-code-review (retry failed reviewer or escalate to human)",
    }
    next_skill = next_skill_map.get(final_decision)
    if not next_skill:
        if not verify:
            next_skill = "edi-pre-pr-verification"
        elif not review:
            next_skill = "edi-code-review (+ edi-security-review for R4) -> edi-finding-validator"
        elif risk_level == "R4" and not any(r.lower() == "security" for r in state.get("completed_reviewers", [])):
            next_skill = "edi-security-review -> edi-finding-validator"
        else:
            next_skill = "HUMAN_ESCALATION (re-evaluate design/requirements or obtain Core/Security Owner decision)"

    return {
        "state": derived_state,
        "verdict": "APPROVE" if final_decision in ("PASS", "APPROVE_AUTOMATED_ONLY") else final_decision,
        "final_decision": final_decision,
        "automated_gate_passed": final_decision in ("PASS", "APPROVE_AUTOMATED_ONLY"),
        "human_approval_satisfied": not missing_humans,
        "missing_human_approvals": missing_humans,
        "exit_code": exit_code,
        "stale": stale,
        "risk_level": risk_level,
        "round": state.get("review_round", 0),
        "max_rounds": risk.get("max_auto_review_rounds", 3),
        "next_skill": next_skill,
        "reasons": reasons,
        "human_approval_notice": "APPROVE_AUTOMATED_ONLY 仅代表自动化门禁通过，绝不替代必需的人工 Code Owner / Security Owner 审批或发布授权。",
    }


def save_state_atomic(path: Path, state: dict[str, Any]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    fd, tmp_name = tempfile.mkstemp(prefix=".gate-", suffix=".tmp", dir=str(path.parent))
    try:
        with os.fdopen(fd, "w", encoding="utf-8") as fh:
            fh.write(json.dumps(state, ensure_ascii=False, indent=2) + "\n")
        os.replace(tmp_name, path)
    finally:
        if os.path.exists(tmp_name):
            os.unlink(tmp_name)


def resolve_state_path(state_arg: str | None, iteration_id: str | None) -> Path:
    if state_arg:
        return Path(state_arg)
    if iteration_id:
        safe = re.sub(r"[^A-Za-z0-9._-]", "_", iteration_id)
        return ITERATIONS_DIR / f"{safe}.json"
    return DEFAULT_STATE_PATH


def load_state(path: Path) -> dict[str, Any]:
    if not path.is_file():
        raise FileNotFoundError(f"Quality gate state not found at {path}. Run `quality-gate.py init` first.")
    return json.loads(path.read_text(encoding="utf-8"))


def run_ci_independent_check(base_ref: str, head_ref: str, repo_root: Path = REPO_ROOT) -> dict[str, Any]:
    """Independent remote CI check: ignores local PASS files and re-evaluates diff + deterministic guards."""
    classifier = load_tool("classify_risk", "classify-risk.py")
    diff_base = classifier.resolve_diff_base(base_ref, head_ref, cwd=repo_root)
    _, files_out = git_cmd(["diff", "--name-only", f"{diff_base}..{head_ref}"], cwd=repo_root)
    _, diff_out = git_cmd(["diff", "-U0", f"{diff_base}..{head_ref}"], cwd=repo_root)
    files = [f for f in files_out.splitlines() if f.strip()]
    risk = classifier.classify(files, diff_out)

    failures: list[str] = list(classifier.find_forbidden_paths(files))

    # Independently execute secret scan & schema baseline
    for script_rel in ("scripts/check-database-secrets.py", "scripts/check-schema-baseline.py"):
        script_path = repo_root / script_rel
        if script_path.is_file():
            proc = subprocess.run([sys.executable, str(script_path)], cwd=repo_root, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
            if proc.returncode != 0:
                failures.append(f"{script_rel} failed (exit {proc.returncode}): {proc.stdout.strip()[:200]}")

    return {
        "ci_independent_gate": "PASS_DETERMINISTIC" if not failures else "FAIL",
        "exit_code": 0 if not failures else 1,
        "local_pass_file_trusted": False,
        "diff_base": diff_base,
        "risk_level": risk["risk_level"],
        "required_human_approvals": HUMAN_APPROVAL_ROLES[risk["risk_level"]],
        "changed_files": len(files),
        "failures": failures,
    }


def list_candidate_state_files(default_state_path: Path = DEFAULT_STATE_PATH, iterations_dir: Path | None = None) -> list[Path]:
    """Return gate-state.json plus iterations/*.json ordered newest mtime first."""
    candidates: list[Path] = []
    if default_state_path.is_file():
        candidates.append(default_state_path)
    iter_dir = iterations_dir if iterations_dir is not None else default_state_path.parent / "iterations"
    if iter_dir.is_dir():
        candidates.extend(p for p in iter_dir.glob("*.json") if p.is_file())
    candidates.sort(key=lambda p: p.stat().st_mtime, reverse=True)
    return candidates


def find_matching_snapshot(
    repo_root: Path = REPO_ROOT,
    default_state_path: Path = DEFAULT_STATE_PATH,
    iterations_dir: Path | None = None,
) -> tuple[Path | None, dict[str, Any] | None, dict[str, Any] | None]:
    """Scan default gate-state.json and iterations/*.json for the freshest valid snapshot matching current tree."""
    candidates = list_candidate_state_files(default_state_path, iterations_dir)
    if not candidates:
        return None, None, None
    policy_ver = compute_policy_version(repo_root)
    best_fresh: tuple[Path, dict[str, Any], dict[str, Any]] | None = None
    best_stale: tuple[Path, dict[str, Any], dict[str, Any]] | None = None
    for path in candidates:
        try:
            state = load_state(path)
            ctx = resolve_git_context(
                state.get("base_sha") or None,
                "HEAD",
                None if state.get("target_branch") == "UNSPECIFIED" else state.get("target_branch"),
                repo_root=repo_root,
            )
            gate = compute_gate_verdict(state, ctx["diff_fingerprint"], ctx["working_tree_fingerprint"], policy_ver)
            if gate["automated_gate_passed"]:
                return path, state, gate
            if not gate["stale"] and best_fresh is None:
                best_fresh = (path, state, gate)
            elif gate["stale"] and best_stale is None:
                best_stale = (path, state, gate)
        except Exception:
            continue
    return best_fresh or best_stale or (None, None, None)


def format_status_md(state: dict[str, Any], gate: dict[str, Any]) -> str:
    lines = [
        f"## ai_edi Quality Gate：`{gate['final_decision']}`（State=`{gate['state']}`）",
        "",
        f"- **Review ID / Iteration ID**：`{state['review_id']}` / `{state['iteration_id']}`",
        f"- **分支 / 目标分支**：`{state['branch']}` → `{state['target_branch']}`",
        f"- **Base / Head / Merge-Base**：`{state['base_sha'][:12] or 'N/A'}` / `{state['head_sha'][:12]}` / `{state['merge_base'][:12] or 'N/A'}`",
        f"- **快照指纹**：`diff={state['diff_fingerprint']}` | `wt={state['working_tree_fingerprint']}` | `policy={state['review_policy_version']}`（失效：`{gate['stale']}`）",
        f"- **风险等级**：`{gate['risk_level']}`（轮次 {gate['round']}/{gate['max_rounds']}）",
        f"- **所需人工审批**：{', '.join(state.get('required_human_approvals', []))}（待签：{', '.join(gate['missing_human_approvals']) or '已完成'}）",
        f"- **下一步建议 Skill**：`{gate['next_skill']}`",
        f"- **人工审批声明**：{gate['human_approval_notice']}",
    ]
    if gate["reasons"]:
        lines.append("")
        lines.append("### 阻断 / 待处理项")
        for r in gate["reasons"]:
            lines.append(f"- {r}")
    return "\n".join(lines)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Orchestrate ai_edi 13-state Code Review Quality Gate.")
    parser.add_argument("--state", help="Explicit path to gate state JSON")
    parser.add_argument("--iteration-id", help="Isolated iteration ID (stored under iterations/<id>.json)")
    sub = parser.add_subparsers(dest="cmd", required=True)

    p_init = sub.add_parser("init", help="Initialize isolated quality gate snapshot")
    p_init.add_argument("--base", help="Explicit base git ref/SHA")
    p_init.add_argument("--head", default="HEAD", help="Head git ref/SHA")
    p_init.add_argument("--target", help="Target branch name")
    p_init.add_argument("--goal", default="", help="Iteration goal")
    p_init.add_argument("--format", choices=["json", "markdown"], default="markdown")

    p_ver = sub.add_parser("record-verify", help="Record Pre-PR verification evidence")
    p_ver.add_argument("--input", required=True)
    p_ver.add_argument("--format", choices=["json", "markdown"], default="markdown")

    p_rev = sub.add_parser("record-review", help="Validate & merge structured review JSON")
    p_rev.add_argument("--input", required=True)
    p_rev.add_argument("--reviewer-model", default="unspecified")
    p_rev.add_argument("--reviewer-version", default="prompts/code-review@v2.0.0")
    p_rev.add_argument("--format", choices=["json", "markdown"], default="markdown")

    p_fail = sub.add_parser("record-reviewer-failure", help="Mark Reviewer failure (never allows PASS)")
    p_fail.add_argument("--reason", required=True)
    p_fail.add_argument("--format", choices=["json", "markdown"], default="markdown")

    p_human = sub.add_parser("record-human-approval", help="Record explicit human Code Owner approval")
    p_human.add_argument("--approver", required=True)
    p_human.add_argument("--role", required=True, choices=["CODE_OWNER", "MODULE_OWNER", "CORE_OWNER", "SECURITY_OWNER"])
    p_human.add_argument("--format", choices=["json", "markdown"], default="markdown")

    p_stat = sub.add_parser("status", help="Evaluate snapshot freshness & gate verdict")
    p_stat.add_argument("--no-freshness-check", action="store_true")
    p_stat.add_argument("--auto", action="store_true", help="Scan gate-state.json and iterations/*.json for matching snapshot")
    p_stat.add_argument("--format", choices=["json", "markdown"], default="markdown")

    p_ci = sub.add_parser("ci-check", help="Independent remote CI deterministic gate (ignores local PASS)")
    p_ci.add_argument("--base", required=True)
    p_ci.add_argument("--head", default="HEAD")
    p_ci.add_argument("--format", choices=["json", "markdown"], default="json")

    args = parser.parse_args(argv)
    if args.cmd == "ci-check":
        res = run_ci_independent_check(args.base, args.head)
        print(json.dumps(res, ensure_ascii=False, indent=2))
        return res["exit_code"]

    state_path = resolve_state_path(args.state, args.iteration_id)

    if args.cmd == "init":
        classifier = load_tool("classify_risk", "classify-risk.py")
        ctx = resolve_git_context(args.base, args.head, args.target)
        diff_text = collect_diff_text(ctx)
        risk = classifier.classify(ctx["all_changed_files"], diff_text)
        policy_ver = compute_policy_version()
        iter_id = args.iteration_id or f"iter-{datetime.now(timezone.utc).strftime('%Y%m%d%H%M%S')}-{uuid.uuid4().hex[:6]}"
        state: dict[str, Any] = {
            "review_id": f"rev-{uuid.uuid4().hex[:10]}",
            "iteration_id": iter_id,
            "repository": ctx["repository"],
            "branch": ctx["current_branch"],
            "target_branch": ctx["target_branch"],
            "base_sha": ctx["base_sha"],
            "head_sha": ctx["head_sha"],
            "merge_base": ctx["merge_base"],
            "working_tree_fingerprint": ctx["working_tree_fingerprint"],
            "diff_fingerprint": ctx["diff_fingerprint"],
            "baseline_limitations": ctx["baseline_limitations"],
            "iteration_goal": args.goal,
            "risk_level": risk["risk_level"],
            "risk": risk,
            "review_round": 0,
            "reviewer_model": "pending",
            "reviewer_version": "prompts/code-review@v2.0.0",
            "skill_version": SKILL_VERSION,
            "review_policy_version": policy_ver,
            "execution_mode": "UNSPECIFIED",
            "state": "PENDING",
            "state_history": [],
            "validation_status": "NOT_STARTED",
            "reviewer_execution_status": "NOT_RUN",
            "completed_reviewers": [],
            "findings": [],
            "test_evidence": None,
            "residual_risks": [],
            "required_human_approvals": HUMAN_APPROVAL_ROLES[risk["risk_level"]],
            "human_approvals_recorded": [],
            "review_payload": None,
            "latest_review_eval": None,
            "final_decision": "PENDING",
            "updated_at": datetime.now(timezone.utc).isoformat(),
        }
        save_state_atomic(state_path, state)
        gate = compute_gate_verdict(state, ctx["diff_fingerprint"], ctx["working_tree_fingerprint"], policy_ver)
        print(format_status_md(state, gate) if args.format == "markdown" else json.dumps({"state_path": str(state_path), "state": state, "gate": gate}, ensure_ascii=False, indent=2))
        return 0

    if args.cmd == "record-verify":
        classifier = load_tool("classify_risk", "classify-risk.py")
        state = load_state(state_path)
        transition_state(state, "PRE_VERIFYING", "Ingesting pre-pr verification evidence")
        verify_data = json.loads(Path(args.input).read_text(encoding="utf-8"))
        # 刷新当前代码快照指纹与风险分级；若代码/规则已变更，必须作废旧审查结论与旧人工审批（CR-009），同时保留 review_payload 供增量复审追踪 Finding ID。
        ctx = resolve_git_context(
            state["base_sha"] or None,
            "HEAD",
            None if state["target_branch"] == "UNSPECIFIED" else state["target_branch"],
        )
        live_policy = compute_policy_version()
        snapshot_changed = (
            ctx["diff_fingerprint"] != state.get("diff_fingerprint")
            or ctx["working_tree_fingerprint"] != state.get("working_tree_fingerprint")
            or live_policy != state.get("review_policy_version")
        )
        diff_text = collect_diff_text(ctx)
        risk = classifier.classify(ctx["all_changed_files"], diff_text)
        state["head_sha"] = ctx["head_sha"]
        state["merge_base"] = ctx["merge_base"]
        state["working_tree_fingerprint"] = ctx["working_tree_fingerprint"]
        state["diff_fingerprint"] = ctx["diff_fingerprint"]
        state["review_policy_version"] = live_policy
        state["risk_level"] = risk["risk_level"]
        state["risk"] = risk
        state["required_human_approvals"] = HUMAN_APPROVAL_ROLES[risk["risk_level"]]
        if snapshot_changed:
            state["latest_review_eval"] = None
            state["reviewer_execution_status"] = "NOT_RUN"
            state["validation_status"] = "NOT_STARTED"
            state["completed_reviewers"] = []
            state["human_approvals_recorded"] = []
        state["test_evidence"] = {
            "overall_status": verify_data.get("overall_status", "BLOCKED"),
            "environment": verify_data.get("environment", {}),
            "steps": verify_data.get("steps", []),
            "verified_diff_fingerprint": ctx["diff_fingerprint"],
            "verified_working_tree_fingerprint": ctx["working_tree_fingerprint"],
            "verified_risk_level": risk["risk_level"],
        }
        state["residual_risks"] = verify_data.get("uncovered_risks", [])
        if verify_data.get("overall_status") == "PASS":
            transition_state(state, "REVIEWING", "Pre-PR verification passed")
        elif verify_data.get("overall_status") == "FAIL":
            transition_state(state, "PRE_VERIFICATION_FAILED", "Pre-PR verification failed")
        else:
            transition_state(state, "BLOCKED", f"Pre-PR status={verify_data.get('overall_status')}")
        state["updated_at"] = datetime.now(timezone.utc).isoformat()
        gate = compute_gate_verdict(state, ctx["diff_fingerprint"], ctx["working_tree_fingerprint"], state["review_policy_version"])
        state["final_decision"] = gate["final_decision"]
        save_state_atomic(state_path, state)
        print(format_status_md(state, gate) if args.format == "markdown" else json.dumps(gate, ensure_ascii=False, indent=2))
        return 0 if verify_data.get("overall_status") == "PASS" else 1

    if args.cmd == "record-reviewer-failure":
        state = load_state(state_path)
        state["reviewer_execution_status"] = "FAILED"
        state["reviewer_failure_reason"] = args.reason
        state["validation_status"] = "FAILED"
        if state["state"] in ("PENDING", "PRE_VERIFYING"):
            transition_state(state, "BLOCKED", args.reason)
        else:
            transition_state(state, "FAILED", args.reason)
        gate = compute_gate_verdict(state, state["diff_fingerprint"], state["working_tree_fingerprint"], state["review_policy_version"])
        state["final_decision"] = gate["final_decision"]
        state["updated_at"] = datetime.now(timezone.utc).isoformat()
        save_state_atomic(state_path, state)
        print(format_status_md(state, gate) if args.format == "markdown" else json.dumps(gate, ensure_ascii=False, indent=2))
        return 2

    if args.cmd == "record-review":
        classifier = load_tool("classify_risk", "classify-risk.py")
        tracker = load_tool("finding_tracker", "finding-tracker.py")
        state = load_state(state_path)
        incoming = json.loads(Path(args.input).read_text(encoding="utf-8"))
        had_previous_review = bool(state.get("review_payload"))
        if had_previous_review:
            if state["state"] in ("FIX_REQUIRED", "FIXING", "FAILED", "BLOCKED"):
                transition_state(state, "RE_REVIEWING", "Incremental re-review or recovery round")
            merged, eval_res = tracker.merge_rounds(state["review_payload"], incoming)
            if eval_res.get("valid"):
                state["review_payload"] = merged
        else:
            if state["state"] in ("FAILED", "BLOCKED"):
                transition_state(state, "REVIEWING", "Retrying review after failure/block")
            eval_res = tracker.evaluate(incoming)
            if eval_res.get("valid"):
                state["review_payload"] = incoming

        meta = incoming.get("review_meta", {}) if isinstance(incoming, dict) and isinstance(incoming.get("review_meta"), dict) else {}
        ctx = resolve_git_context(
            state["base_sha"] or None,
            "HEAD",
            None if state["target_branch"] == "UNSPECIFIED" else state["target_branch"],
        )
        live_policy = compute_policy_version()
        if eval_res.get("valid"):
            eval_res["reviewed_diff_fingerprint"] = ctx["diff_fingerprint"]
            eval_res["reviewed_working_tree_fingerprint"] = ctx["working_tree_fingerprint"]
            eval_res["reviewed_policy_version"] = live_policy
            state["review_round"] = meta.get("round", state.get("review_round", 0) + 1)
            state["reviewer_model"] = meta.get("reviewer_model", args.reviewer_model)
            state["reviewer_version"] = meta.get("reviewer_version", args.reviewer_version)
            state["execution_mode"] = meta.get("execution_mode", "UNSPECIFIED")
            state["reviewer_execution_status"] = "SUCCESS"
            state["validation_status"] = "VALIDATED"
            state["findings"] = state["review_payload"].get("findings", [])
            reviewers = set(state.get("completed_reviewers", []))
            for r in meta.get("reviewers", []):
                reviewers.add(r)
            for f in incoming.get("findings", []):
                if isinstance(f, dict) and f.get("reviewer_role"):
                    reviewers.add(f["reviewer_role"])
            state["completed_reviewers"] = sorted(reviewers)
        else:
            state["validation_status"] = "FAILED"
        state["latest_review_eval"] = eval_res

        # 重新计算当前工作区指纹与风险等级，但不覆盖未重新验证的 test_evidence 绑定指纹（CR-001 防绕过）。
        live_risk = classifier.classify(ctx["all_changed_files"], collect_diff_text(ctx))
        state["risk_level"] = live_risk["risk_level"]
        state["risk"] = live_risk
        state["required_human_approvals"] = HUMAN_APPROVAL_ROLES[live_risk["risk_level"]]

        gate = compute_gate_verdict(state, ctx["diff_fingerprint"], ctx["working_tree_fingerprint"], live_policy)
        if state["state"] in ("REVIEWING", "RE_REVIEWING"):
            transition_state(state, "VALIDATING_FINDINGS", "Validated candidate findings")
        if gate["state"] != state["state"]:
            transition_state(state, gate["state"], f"Gate evaluated to {gate['final_decision']}")
        state["final_decision"] = gate["final_decision"]
        state["updated_at"] = datetime.now(timezone.utc).isoformat()
        save_state_atomic(state_path, state)
        print(format_status_md(state, gate) if args.format == "markdown" else json.dumps(gate, ensure_ascii=False, indent=2))
        return gate["exit_code"]

    if args.cmd == "record-human-approval":
        state = load_state(state_path)
        approvals = state.setdefault("human_approvals_recorded", [])
        approvals.append({
            "approver": args.approver,
            "role": args.role,
            "approved_at": datetime.now(timezone.utc).isoformat(),
            "approved_diff_fingerprint": state.get("diff_fingerprint"),
            "approved_working_tree_fingerprint": state.get("working_tree_fingerprint"),
        })
        gate = compute_gate_verdict(state, state["diff_fingerprint"], state["working_tree_fingerprint"], state["review_policy_version"])
        if gate["state"] == "PASS" and state["state"] == "WAITING_HUMAN_APPROVAL":
            transition_state(state, "PASS", f"Human approval recorded by {args.approver} ({args.role})")
        state["final_decision"] = gate["final_decision"]
        state["updated_at"] = datetime.now(timezone.utc).isoformat()
        save_state_atomic(state_path, state)
        print(format_status_md(state, gate) if args.format == "markdown" else json.dumps(gate, ensure_ascii=False, indent=2))
        return gate["exit_code"]

    # status
    if getattr(args, "auto", False):
        matched_path, state, gate = find_matching_snapshot(REPO_ROOT, state_path)
        if state is None or gate is None:
            print("未找到任何本地 Quality Gate 状态快照。", file=sys.stderr)
            return 2
        print(format_status_md(state, gate) if args.format == "markdown" else json.dumps(gate, ensure_ascii=False, indent=2))
        return gate["exit_code"]

    state = load_state(state_path)
    cur_diff_fp = None
    cur_wt_fp = None
    cur_pol = None
    if not args.no_freshness_check:
        ctx = resolve_git_context(
            state["base_sha"] or None,
            "HEAD",
            None if state["target_branch"] == "UNSPECIFIED" else state["target_branch"],
        )
        cur_diff_fp = ctx["diff_fingerprint"]
        cur_wt_fp = ctx["working_tree_fingerprint"]
        cur_pol = compute_policy_version()
    gate = compute_gate_verdict(state, cur_diff_fp, cur_wt_fp, cur_pol)
    print(format_status_md(state, gate) if args.format == "markdown" else json.dumps(gate, ensure_ascii=False, indent=2))
    return gate["exit_code"]


if __name__ == "__main__":
    sys.exit(main())

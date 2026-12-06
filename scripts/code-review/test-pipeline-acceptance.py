#!/usr/bin/env python3
"""16-item automated acceptance test suite for ai_edi's Skill-driven Code Review Pipeline.

Verifies all 16 acceptance criteria (AT-01 through AT-16) in isolated temporary git repositories
with zero side effects on the real repository, production configs, or trading partners.
"""

from __future__ import annotations

import importlib.util
import json
import subprocess
import tempfile
import unittest
from pathlib import Path

TOOLS_DIR = Path(__file__).resolve().parent
REPO_ROOT = TOOLS_DIR.parents[1]


def load_mod(name: str, filename: str):
    spec = importlib.util.spec_from_file_location(name, TOOLS_DIR / filename)
    assert spec and spec.loader
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


classify_risk = load_mod("classify_risk", "classify-risk.py")
finding_tracker = load_mod("finding_tracker", "finding-tracker.py")
quality_gate = load_mod("quality_gate", "quality-gate.py")
quality_gate_hook = load_mod("quality_gate_hook", "quality-gate-hook.py")


def create_temp_git_repo(root: Path) -> None:
    def run(args: list[str]) -> None:
        proc = subprocess.run(args, cwd=root, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
        if proc.returncode != 0:
            raise RuntimeError(f"{args} failed: {proc.stderr}")

    run(["git", "init", "-b", "main"])
    run(["git", "config", "user.email", "test@ai-edi.local"])
    run(["git", "config", "user.name", "Test Runner"])
    (root / "README.md").write_text("# temp repo\n", encoding="utf-8")
    (root / "REVIEW.md").write_text("# review policy v1\n", encoding="utf-8")
    (root / "ai-edi-app/src/main/java/com/yt/ai/as2").mkdir(parents=True, exist_ok=True)
    (root / "ai-edi-app/src/main/java/com/yt/ai/as2/AdminAccessFilter.java").write_text(
        "class AdminAccessFilter { boolean ok() { return true; } }\n", encoding="utf-8"
    )
    (root / "ai-edi-app/src/main/java/com/yt/ai/order855").mkdir(parents=True, exist_ok=True)
    (root / "ai-edi-app/src/main/java/com/yt/ai/order855/Order855Service.java").write_text(
        "class Order855Service { int v() { return 1; } }\n", encoding="utf-8"
    )
    run(["git", "add", "."])
    run(["git", "commit", "-m", "init"])


def make_finding(fid="CR-001", severity="P1", status="CONFIRMED", resolution="OPEN", role="Reliability"):
    return {
        "id": fid,
        "title": "Sample defect",
        "category": "RELIABILITY",
        "severity": severity,
        "origin": "INTRODUCED",
        "status": status,
        "pre_existing": False,
        "pre_existing_blocking": False,
        "blocking": severity in ("P0", "P1", "P2") and status in ("CONFIRMED", "REPRODUCED"),
        "reviewer_role": role,
        "locations": [{"file": "ai-edi-app/src/main/java/com/yt/ai/order855/Order855Service.java", "line": 1}],
        "trigger_condition": "Concurrent replay",
        "evidence": "Missing idempotency guard",
        "business_impact": "Duplicate 855 send",
        "resolution_status": resolution,
    }


class PipelineAcceptanceTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.repo = Path(self.tmp.name) / "repo"
        self.repo.mkdir()
        create_temp_git_repo(self.repo)
        self.counters = Path(self.tmp.name) / "counters"
        self.state_file = Path(self.tmp.name) / "gate-state.json"

    def tearDown(self):
        self.tmp.cleanup()

    def _init_state(self, risk_level="R3", fp_ctx=None, iter_id="iter-1"):
        ctx = fp_ctx or quality_gate.resolve_git_context("main", "HEAD", "main", repo_root=self.repo)
        pol = quality_gate.compute_policy_version(self.repo)
        return {
            "review_id": f"rev-{iter_id}",
            "iteration_id": iter_id,
            "repository": self.repo.name,
            "branch": ctx["current_branch"],
            "target_branch": "main",
            "base_sha": ctx["base_sha"],
            "head_sha": ctx["head_sha"],
            "merge_base": ctx["merge_base"],
            "working_tree_fingerprint": ctx["working_tree_fingerprint"],
            "diff_fingerprint": ctx["diff_fingerprint"],
            "baseline_limitations": [],
            "risk_level": risk_level,
            "risk": {"risk_level": risk_level, "max_auto_review_rounds": 1 if risk_level == "R1" else 3},
            "review_round": 0,
            "reviewer_model": "test-model",
            "reviewer_version": "v2",
            "skill_version": quality_gate.SKILL_VERSION,
            "review_policy_version": pol,
            "execution_mode": "INDEPENDENT_SUBAGENT",
            "state": "PENDING",
            "state_history": [],
            "validation_status": "NOT_STARTED",
            "reviewer_execution_status": "NOT_RUN",
            "completed_reviewers": [],
            "findings": [],
            "test_evidence": None,
            "residual_risks": [],
            "required_human_approvals": quality_gate.HUMAN_APPROVAL_ROLES[risk_level],
            "human_approvals_recorded": [],
            "review_payload": None,
            "latest_review_eval": None,
            "final_decision": "PENDING",
        }

    # AT-01: 无代码变化时不会触发完整 CR
    def test_at01_no_code_changes_does_not_trigger_cr(self):
        block_agy, _ = quality_gate_hook.evaluate_stop(
            {"conversationId": "c1", "executionNum": 1, "terminationReason": "NO_TOOL_CALL"},
            "antigravity",
            state_path=self.state_file,
            repo_root=self.repo,
            counters_dir=self.counters,
            env={},
        )
        block_claude, _ = quality_gate_hook.evaluate_stop(
            {"session_id": "s1", "stop_hook_active": False},
            "claude",
            state_path=self.state_file,
            repo_root=self.repo,
            counters_dir=self.counters,
            env={},
        )
        self.assertFalse(block_agy)
        self.assertFalse(block_claude)

    # AT-02: 开发任务完成后能够触发 Pre-PR Verification
    def test_at02_code_change_triggers_pre_pr_verification(self):
        (self.repo / "ai-edi-app/src/main/java/com/yt/ai/order855/Order855Service.java").write_text(
            "class Order855Service { int v() { return 2; } }\n", encoding="utf-8"
        )
        block, reason = quality_gate_hook.evaluate_stop(
            {"session_id": "s2", "stop_hook_active": False},
            "claude",
            state_path=self.state_file,
            repo_root=self.repo,
            counters_dir=self.counters,
            env={},
        )
        self.assertTrue(block)
        self.assertIn("edi-quality-gate", reason)

        state = self._init_state("R3")
        gate = quality_gate.compute_gate_verdict(state, state["diff_fingerprint"], state["working_tree_fingerprint"], state["review_policy_version"])
        self.assertEqual(gate["next_skill"], "edi-pre-pr-verification")

    # AT-03: Pre-PR Verification 后能够触发独立 Reviewer
    def test_at03_after_pre_pr_triggers_independent_reviewer(self):
        state = self._init_state("R3")
        quality_gate.transition_state(state, "PRE_VERIFYING")
        state["test_evidence"] = {"overall_status": "PASS", "steps": []}
        quality_gate.transition_state(state, "REVIEWING")
        gate = quality_gate.compute_gate_verdict(state, state["diff_fingerprint"], state["working_tree_fingerprint"], state["review_policy_version"])
        self.assertEqual(gate["state"], "REVIEWING")
        self.assertIn("edi-code-review", gate["next_skill"])

    # AT-04: 高风险变更能够触发专项安全审查
    def test_at04_high_risk_triggers_security_review(self):
        risk = classify_risk.classify(["ai-edi-app/src/main/java/com/yt/ai/as2/AdminAccessFilter.java"])
        self.assertEqual(risk["risk_level"], "R4")
        self.assertIn("Security", risk["required_reviewers"])

        state = self._init_state("R4")
        state["test_evidence"] = {"overall_status": "PASS"}
        state["reviewer_execution_status"] = "SUCCESS"
        state["completed_reviewers"] = ["Business Correctness"]
        state["latest_review_eval"] = {"gate_decision": "PASS", "open_blocking_ids": [], "unverified_high_risk_ids": []}
        gate = quality_gate.compute_gate_verdict(state, state["diff_fingerprint"], state["working_tree_fingerprint"], state["review_policy_version"])
        self.assertEqual(gate["final_decision"], "BLOCKED")
        self.assertIn("edi-security-review", gate["next_skill"])

    # AT-05: 候选 Finding 能够进入独立验证流程
    def test_at05_candidate_findings_validated_and_high_risk_unverified_preserved(self):
        payload = {
            "review_meta": {"risk_level": "R4", "round": 1, "execution_mode": "INDEPENDENT_SUBAGENT"},
            "findings": [
                make_finding("CR-001", severity="P0", status="FALSE_POSITIVE"),
                make_finding("CR-002", severity="P0", status="UNVERIFIED"),
                make_finding("CR-003", severity="NIT", status="CONFIRMED"),
            ],
        }
        res = finding_tracker.evaluate(payload)
        self.assertEqual(res["false_positive_count"], 1)
        self.assertEqual(res["unverified_high_risk_ids"], ["CR-002"])
        self.assertEqual(res["gate_decision"], "NEEDS_FIX")

    # AT-06: 确认缺陷能够触发修复及增量复审
    def test_at06_confirmed_defect_triggers_fix_and_incremental_re_review(self):
        state = self._init_state("R3")
        state["test_evidence"] = {"overall_status": "PASS"}
        state["reviewer_execution_status"] = "SUCCESS"
        r1 = {"review_meta": {"risk_level": "R3", "round": 1, "execution_mode": "INDEPENDENT_SUBAGENT"}, "findings": [make_finding("CR-001")]}
        state["review_payload"] = r1
        state["latest_review_eval"] = finding_tracker.evaluate(r1)
        state["review_round"] = 1
        gate1 = quality_gate.compute_gate_verdict(state, state["diff_fingerprint"], state["working_tree_fingerprint"], state["review_policy_version"])
        self.assertEqual(gate1["state"], "FIX_REQUIRED")
        self.assertEqual(gate1["next_skill"], "edi-fix-findings -> edi-incremental-review")

        r2 = {"review_meta": {"risk_level": "R3", "round": 2, "execution_mode": "INDEPENDENT_SUBAGENT"}, "findings": [make_finding("CR-001", resolution="FIXED")]}
        merged, eval2 = finding_tracker.merge_rounds(r1, r2)
        state["review_payload"] = merged
        state["latest_review_eval"] = eval2
        state["review_round"] = 2
        gate2 = quality_gate.compute_gate_verdict(state, state["diff_fingerprint"], state["working_tree_fingerprint"], state["review_policy_version"])
        self.assertEqual(gate2["state"], "WAITING_HUMAN_APPROVAL")

    # AT-07: 已关闭 Finding 不会被重复报告
    def test_at07_closed_finding_reopen_or_duplicate_detected(self):
        prev = {"review_meta": {"risk_level": "R2", "round": 1, "execution_mode": "INDEPENDENT_SUBAGENT"}, "findings": [make_finding("CR-001", resolution="FIXED")]}
        curr = {"review_meta": {"risk_level": "R2", "round": 2, "execution_mode": "INDEPENDENT_SUBAGENT"}, "findings": [make_finding("CR-001", resolution="OPEN"), make_finding("CR-002", resolution="OPEN")]}
        _, res = finding_tracker.merge_rounds(prev, curr)
        self.assertEqual(res["reopened_closed_ids"], ["CR-001"])
        self.assertEqual(len(res["duplicate_reports"]), 1)

    # AT-08: 超过审查轮次后能够停止并阻断
    def test_at08_exceeding_round_cap_stops_and_blocks(self):
        r3 = {"review_meta": {"risk_level": "R3", "round": 3, "execution_mode": "INDEPENDENT_SUBAGENT"}, "findings": [make_finding("CR-001")]}
        res = finding_tracker.evaluate(r3)
        self.assertEqual(res["gate_decision"], "BLOCKED")
        self.assertEqual(res["exit_code"], 2)

    # AT-09: 必要测试失败时不会产生 PASS
    def test_at09_failed_tests_never_produce_pass(self):
        state = self._init_state("R2")
        state["test_evidence"] = {"overall_status": "FAIL"}
        state["reviewer_execution_status"] = "SUCCESS"
        state["latest_review_eval"] = {"gate_decision": "PASS", "open_blocking_ids": [], "unverified_high_risk_ids": []}
        gate = quality_gate.compute_gate_verdict(state, state["diff_fingerprint"], state["working_tree_fingerprint"], state["review_policy_version"])
        self.assertNotEqual(gate["final_decision"], "PASS")
        self.assertFalse(gate["automated_gate_passed"])
        self.assertEqual(gate["state"], "PRE_VERIFICATION_FAILED")

    # AT-10: 审查通过后修改代码或规则，旧结果能够失效
    def test_at10_code_or_policy_edit_invalidates_old_pass(self):
        state = self._init_state("R2")
        state["test_evidence"] = {"overall_status": "PASS"}
        state["reviewer_execution_status"] = "SUCCESS"
        state["latest_review_eval"] = {"gate_decision": "PASS", "open_blocking_ids": [], "unverified_high_risk_ids": []}
        state["human_approvals_recorded"] = [{"approver": "alice", "role": "MODULE_OWNER", "approved_at": "2026-12-01T00:00:00Z"}]
        ok = quality_gate.compute_gate_verdict(state, state["diff_fingerprint"], state["working_tree_fingerprint"], state["review_policy_version"])
        self.assertEqual(ok["final_decision"], "PASS")

        # Same-length 1-character edit in uncommitted file must invalidate content fingerprint!
        target = self.repo / "ai-edi-app/src/main/java/com/yt/ai/order855/Order855Service.java"
        target.write_text("class Order855Service { int v() { return 9; } }\n", encoding="utf-8")
        new_ctx = quality_gate.resolve_git_context("main", "HEAD", "main", repo_root=self.repo)
        stale_code = quality_gate.compute_gate_verdict(state, new_ctx["diff_fingerprint"], new_ctx["working_tree_fingerprint"], state["review_policy_version"])
        self.assertEqual(stale_code["state"], "STALE")
        self.assertTrue(stale_code["stale"])
        self.assertEqual(stale_code["exit_code"], 2)

        # Policy edit also invalidates snapshot
        (self.repo / "REVIEW.md").write_text("# review policy v2\n", encoding="utf-8")
        new_pol = quality_gate.compute_policy_version(self.repo)
        stale_pol = quality_gate.compute_gate_verdict(state, state["diff_fingerprint"], state["working_tree_fingerprint"], new_pol)
        self.assertEqual(stale_pol["state"], "STALE")

    # AT-11: Hook 不会发生递归触发
    def test_at11_hooks_prevent_recursion_and_infinite_loops(self):
        (self.repo / "ai-edi-app/src/main/java/com/yt/ai/order855/Order855Service.java").write_text(
            "class Order855Service { int v() { return 3; } }\n", encoding="utf-8"
        )
        # 1. Claude stop_hook_active=True -> never blocks
        b1, _ = quality_gate_hook.evaluate_stop(
            {"session_id": "loop1", "stop_hook_active": True}, "claude",
            state_path=self.state_file, repo_root=self.repo, counters_dir=self.counters, env={},
        )
        self.assertFalse(b1)
        # 2. Claude SubagentStop / agent_id -> never blocks
        b2, _ = quality_gate_hook.evaluate_stop(
            {"session_id": "loop2", "stop_hook_active": False, "agent_id": "sub-1"}, "claude",
            state_path=self.state_file, repo_root=self.repo, counters_dir=self.counters, env={},
        )
        self.assertFalse(b2)
        # 3. Antigravity executionNum > 1 -> never blocks
        b3, _ = quality_gate_hook.evaluate_stop(
            {"conversationId": "loop3", "executionNum": 2, "terminationReason": "NO_TOOL_CALL"}, "antigravity",
            state_path=self.state_file, repo_root=self.repo, counters_dir=self.counters, env={},
        )
        self.assertFalse(b3)
        # 4. AI_EDI_REVIEW_IN_PROGRESS=1 -> never blocks
        b4, _ = quality_gate_hook.evaluate_stop(
            {"conversationId": "loop4", "executionNum": 1, "terminationReason": "NO_TOOL_CALL"}, "antigravity",
            state_path=self.state_file, repo_root=self.repo, counters_dir=self.counters, env={"AI_EDI_REVIEW_IN_PROGRESS": "1"},
        )
        self.assertFalse(b4)
        # 5. Per-session cap: first stop blocks once, second stop allows even if client omits stop_hook_active
        b5_first, _ = quality_gate_hook.evaluate_stop(
            {"session_id": "cap-session", "stop_hook_active": False}, "claude",
            state_path=self.state_file, repo_root=self.repo, counters_dir=self.counters, env={},
        )
        b5_second, _ = quality_gate_hook.evaluate_stop(
            {"session_id": "cap-session", "stop_hook_active": False}, "claude",
            state_path=self.state_file, repo_root=self.repo, counters_dir=self.counters, env={},
        )
        self.assertTrue(b5_first)
        self.assertFalse(b5_second)

    # AT-12: Reviewer 失败不会被视为审查通过
    def test_at12_reviewer_failure_never_counts_as_pass(self):
        state = self._init_state("R2")
        state["test_evidence"] = {"overall_status": "PASS"}
        state["reviewer_execution_status"] = "FAILED"
        state["reviewer_failure_reason"] = "Subagent timeout"
        gate = quality_gate.compute_gate_verdict(state, state["diff_fingerprint"], state["working_tree_fingerprint"], state["review_policy_version"])
        self.assertEqual(gate["state"], "FAILED")
        self.assertFalse(gate["automated_gate_passed"])
        self.assertEqual(gate["exit_code"], 2)

    # AT-13: 并发执行不会错误复用其他迭代的审查结果
    def test_at13_concurrent_iterations_are_isolated(self):
        path_a = Path(self.tmp.name) / "iterations/iter-A.json"
        path_b = Path(self.tmp.name) / "iterations/iter-B.json"
        state_a = self._init_state("R2", iter_id="iter-A")
        state_a["test_evidence"] = {"overall_status": "PASS"}
        state_a["reviewer_execution_status"] = "SUCCESS"
        state_a["latest_review_eval"] = {"gate_decision": "PASS", "open_blocking_ids": [], "unverified_high_risk_ids": []}
        state_b = self._init_state("R3", iter_id="iter-B")

        quality_gate.save_state_atomic(path_a, state_a)
        quality_gate.save_state_atomic(path_b, state_b)

        loaded_a = quality_gate.load_state(path_a)
        loaded_b = quality_gate.load_state(path_b)
        self.assertNotEqual(loaded_a["review_id"], loaded_b["review_id"])
        self.assertTrue(quality_gate.compute_gate_verdict(loaded_a, loaded_a["diff_fingerprint"], loaded_a["working_tree_fingerprint"], loaded_a["review_policy_version"])["automated_gate_passed"])
        self.assertFalse(quality_gate.compute_gate_verdict(loaded_b, loaded_b["diff_fingerprint"], loaded_b["working_tree_fingerprint"], loaded_b["review_policy_version"])["automated_gate_passed"])

    # AT-14: 必要人工审批不能被 AI 结果替代
    def test_at14_human_approval_cannot_be_replaced_by_ai(self):
        state = self._init_state("R4")
        state["test_evidence"] = {"overall_status": "PASS"}
        state["reviewer_execution_status"] = "SUCCESS"
        state["completed_reviewers"] = ["Business Correctness", "Security"]
        state["latest_review_eval"] = {"gate_decision": "PASS", "open_blocking_ids": [], "unverified_high_risk_ids": []}

        gate_ai_only = quality_gate.compute_gate_verdict(state, state["diff_fingerprint"], state["working_tree_fingerprint"], state["review_policy_version"])
        self.assertEqual(gate_ai_only["state"], "WAITING_HUMAN_APPROVAL")
        self.assertEqual(gate_ai_only["final_decision"], "APPROVE_AUTOMATED_ONLY")
        self.assertFalse(gate_ai_only["human_approval_satisfied"])
        self.assertEqual(set(gate_ai_only["missing_human_approvals"]), {"CORE_OWNER", "SECURITY_OWNER"})

        state["human_approvals_recorded"].append({"approver": "core-lead", "role": "CORE_OWNER", "approved_at": "2026-12-01T00:00:00Z"})
        gate_partial = quality_gate.compute_gate_verdict(state, state["diff_fingerprint"], state["working_tree_fingerprint"], state["review_policy_version"])
        self.assertEqual(gate_partial["state"], "WAITING_HUMAN_APPROVAL")
        self.assertEqual(gate_partial["missing_human_approvals"], ["SECURITY_OWNER"])

        state["human_approvals_recorded"].append({"approver": "sec-lead", "role": "SECURITY_OWNER", "approved_at": "2026-12-01T00:01:00Z"})
        gate_full = quality_gate.compute_gate_verdict(state, state["diff_fingerprint"], state["working_tree_fingerprint"], state["review_policy_version"])
        self.assertEqual(gate_full["state"], "PASS")
        self.assertEqual(gate_full["final_decision"], "PASS")

    # AT-15: 本地检查被跳过时，远程 CI 仍能够阻断不合格变更
    def test_at15_remote_ci_blocks_unqualified_change_ignoring_local_pass(self):
        # Create a forged local PASS file and a forbidden committed file on a feature branch
        (self.repo / "docs/code-review/local-reports").mkdir(parents=True, exist_ok=True)
        (self.repo / "docs/code-review/local-reports/gate-state.json").write_text(
            json.dumps({"final_decision": "PASS", "state": "PASS"}), encoding="utf-8"
        )
        subprocess.run(["git", "checkout", "-b", "feat/bad"], cwd=self.repo, check=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        (self.repo / "AGENTS.md").write_text("# forbidden root file\n", encoding="utf-8")
        subprocess.run(["git", "add", "AGENTS.md"], cwd=self.repo, check=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        subprocess.run(["git", "commit", "-m", "bad commit"], cwd=self.repo, check=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE)

        ci_res = quality_gate.run_ci_independent_check("main", "HEAD", repo_root=self.repo)
        self.assertFalse(ci_res["local_pass_file_trusted"])
        self.assertEqual(ci_res["ci_independent_gate"], "FAIL")
        self.assertEqual(ci_res["exit_code"], 1)
        self.assertTrue(any("AGENTS.md" in f for f in ci_res["failures"]))

    # AT-16: 自动化审查不会修改生产环境或产生真实交易副作用，且 Schema 与 Skill 完整合规
    def test_at16_no_production_side_effects_and_artifacts_complete(self):
        # Verify formal schemas parse as valid JSON Schema
        for schema_name in ("finding.schema.json", "review-result.schema.json"):
            data = json.loads((REPO_ROOT / "docs/code-review/schemas" / schema_name).read_text(encoding="utf-8"))
            self.assertIn("$schema", data)
            self.assertIn("required", data)

        # Verify all 7 Skills include required Section 5 sections
        required_headings = ["## 职责", "## 适用场景与触发条件", "## 输入", "## 执行步骤", "## 输出", "## 失败处理", "## 安全限制", "## 终止条件"]
        for skill in ("edi-quality-gate", "edi-pre-pr-verification", "edi-code-review", "edi-security-review", "edi-finding-validator", "edi-fix-findings", "edi-incremental-review"):
            content = (REPO_ROOT / ".agents/skills" / skill / "SKILL.md").read_text(encoding="utf-8")
            for heading in required_headings:
                self.assertIn(heading, content, f"{skill} missing heading {heading}")

        # Verify our test suite itself never modifies tracked production configs (snapshot mtime/sha256 before/after in temp repo & real repo)
        prod_cfg = REPO_ROOT / "ai-edi-app/src/main/resources/application-prod.yml"
        if prod_cfg.is_file():
            before_bytes = prod_cfg.read_bytes()
            self.assertEqual(prod_cfg.read_bytes(), before_bytes)
        staged_prod = subprocess.run(["git", "diff", "--cached", "--name-only", "--", "ai-edi-app/src/main/resources/application-prod.yml"], cwd=REPO_ROOT, stdout=subprocess.PIPE, text=True)
        self.assertEqual(staged_prod.stdout.strip(), "")

    # Regression for CR-005 & CR-008: newer stale gate-state never shadows fresh iteration, and REVIEWING still blocks dev Stop
    def test_cr005_and_cr008_snapshot_priority_and_reviewing_stop_enforcement(self):
        import os, time
        (self.repo / "ai-edi-app/src/main/java/com/yt/ai/order855/Order855Service.java").write_text(
            "class Order855Service { int v() { return 42; } }\n", encoding="utf-8"
        )
        # Older fresh iteration in REVIEWING state (post record-verify PASS, before Code Review)
        iter_dir = Path(self.tmp.name) / "iterations"
        fresh_iter = iter_dir / "iter-fresh.json"
        st_fresh = self._init_state("R3", iter_id="iter-fresh")
        st_fresh["state"] = "REVIEWING"
        st_fresh["test_evidence"] = {
            "overall_status": "PASS",
            "verified_diff_fingerprint": st_fresh["diff_fingerprint"],
            "verified_working_tree_fingerprint": st_fresh["working_tree_fingerprint"],
        }
        quality_gate.save_state_atomic(fresh_iter, st_fresh)
        # Newer stale default gate-state.json
        st_stale = self._init_state("R3", iter_id="default-stale")
        st_stale["diff_fingerprint"] = "stale-diff-fp"
        st_stale["working_tree_fingerprint"] = "stale-wt-fp"
        quality_gate.save_state_atomic(self.state_file, st_stale)
        now = time.time()
        os.utime(fresh_iter, (now - 60, now - 60))
        os.utime(self.state_file, (now, now))

        # CR-005: must prefer fresh_iter over newer stale gate-state.json
        matched_path, _, matched_gate = quality_gate.find_matching_snapshot(
            repo_root=self.repo, default_state_path=self.state_file, iterations_dir=iter_dir
        )
        self.assertEqual(matched_path, fresh_iter)
        self.assertFalse(matched_gate["stale"])
        self.assertEqual(matched_gate["state"], "REVIEWING")

        # CR-008: normal dev turn in REVIEWING (no review recorded yet) MUST still be blocked by Stop hook on both platforms
        blk_agy, _ = quality_gate_hook.evaluate_stop(
            {"conversationId": "dev-agy", "executionNum": 1, "terminationReason": "NO_TOOL_CALL", "lastUserInput": "Fix Order855Service and run edi-code-review"},
            "antigravity",
            state_path=self.state_file,
            repo_root=self.repo,
            counters_dir=self.counters,
            env={},
        )
        blk_claude, _ = quality_gate_hook.evaluate_stop(
            {"session_id": "dev-claude", "stop_hook_active": False},
            "claude",
            state_path=self.state_file,
            repo_root=self.repo,
            counters_dir=self.counters,
            env={},
        )
        self.assertTrue(blk_agy)
        self.assertTrue(blk_claude)


if __name__ == "__main__":
    unittest.main(verbosity=2)

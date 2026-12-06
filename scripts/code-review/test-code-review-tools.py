#!/usr/bin/env python3
"""Unit tests for ai_edi Code Review Engineering automation scripts."""

from __future__ import annotations

import importlib.util
import json
import sys
import tempfile
import unittest
from pathlib import Path

TOOLS_DIR = Path(__file__).resolve().parent
REPO_ROOT = TOOLS_DIR.parents[1]


def load_module(name: str, filename: str):
    spec = importlib.util.spec_from_file_location(name, TOOLS_DIR / filename)
    assert spec and spec.loader
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


classify_risk = load_module("classify_risk", "classify-risk.py")
finding_tracker = load_module("finding_tracker", "finding-tracker.py")
eval_reviewer = load_module("eval_reviewer", "eval-reviewer.py")
pre_pr_verify = load_module("pre_pr_verify", "pre-pr-verify.py")
quality_gate = load_module("quality_gate", "quality-gate.py")
quality_gate_hook = load_module("quality_gate_hook", "quality-gate-hook.py")


class ClassifyRiskTests(unittest.TestCase):
    def test_r1_docs_and_tests_only(self):
        res = classify_risk.classify([
            "README.md",
            "ai-edi-app/src/test/java/com/yt/ai/as2/As2ApiTest.java",
            "frontend/ai-edi-frontend/apps/web/tests/partners.test.tsx",
        ])
        self.assertEqual(res["risk_level"], "R1")
        self.assertEqual(res["max_auto_review_rounds"], 1)

    def test_r2_frontend_ts_logic(self):
        res = classify_risk.classify([
            "frontend/ai-edi-frontend/apps/web/src/pages/Partners/PartnersPage.tsx",
        ])
        self.assertEqual(res["risk_level"], "R2")
        self.assertIn("frontend_gates", res["required_gates"])

    def test_r3_core_order_and_mapper(self):
        res = classify_risk.classify([
            "ai-edi-app/src/main/java/com/yt/ai/order855/Order855Service.java",
            "ai-edi-infrastructure/src/main/java/com/yt/ai/infrastructure/dao/Order855Mapper.java",
        ])
        self.assertEqual(res["risk_level"], "R3")
        self.assertIn("java_protocol_tests", res["required_gates"])
        self.assertIn("Finding Validator", res["required_reviewers"])

    def test_r4_security_and_as2_and_ddl(self):
        for path in (
            "ai-edi-app/src/main/java/com/yt/ai/as2/AdminAccessFilter.java",
            "ai-edi-infrastructure/src/main/java/com/yt/ai/infrastructure/transport/as2/SynchronousAs2Channel.java",
            "ai-edi-infrastructure/src/main/resources/db/p1-platform.sql",
            "ai-edi-app/src/main/resources/application-prod.yml",
            "ai-edi-app/src/main/java/com/yt/ai/ops/SafeReplayService.java",
            "scripts/ci.sh",
            ".github/workflows/ci.yml",
            "./.github/CODEOWNERS",
        ):
            res = classify_risk.classify([path])
            self.assertEqual(res["risk_level"], "R4", f"Expected R4 for {path}")
            self.assertTrue(res["escalate_human_after_cap"])
            self.assertIn("Security", res["required_reviewers"])

    def test_one_line_diff_behavior_escalates_low_risk_path(self):
        diff = """+++ b/ai-edi-app/src/main/java/com/yt/ai/health/HealthHelper.java
+        if (allowAnonymous) { return true; }
"""
        res = classify_risk.classify(["ai-edi-app/src/main/java/com/yt/ai/health/HealthHelper.java"], diff)
        self.assertEqual(res["risk_level"], "R4")
        self.assertTrue(any(r["source"] == "diff_behavior" for r in res["reasons"]))

    def test_non_mapper_sql_escalates_to_r3(self):
        diff = """+++ b/ai-edi-app/src/main/java/com/yt/ai/health/BadService.java
+        String q = "SELECT id FROM edi_850_job";
"""
        res = classify_risk.classify(["ai-edi-app/src/main/java/com/yt/ai/health/BadService.java"], diff)
        self.assertEqual(res["risk_level"], "R3")

    def test_ignored_paths_do_not_trigger_risk(self):
        res = classify_risk.classify([
            "frontend/ai-edi-frontend/package-lock.json",
            "ai-edi-app/target/classes/static/index.html",
            "data/as2/identity.json",
        ])
        self.assertEqual(res["active_file_count"], 0)
        self.assertEqual(res["ignored_file_count"], 3)
        self.assertEqual(res["risk_level"], "R1")


class FindingTrackerTests(unittest.TestCase):
    def _sample_finding(self, fid="CR-001", severity="P0", status="CONFIRMED", resolution="OPEN", pre_existing=False, pre_blocking=False):
        return {
            "id": fid,
            "title": "Sample issue",
            "category": "SECURITY_AUTH_BYPASS",
            "severity": severity,
            "status": status,
            "pre_existing": pre_existing,
            "pre_existing_blocking": pre_blocking,
            "locations": [{"file": "ai-edi-app/src/main/java/com/yt/ai/as2/AdminAccessFilter.java", "line": 76}],
            "evidence": "Observed bypass in shouldNotFilter",
            "resolution_status": resolution,
        }

    def test_r4_escalates_human_at_round_cap(self):
        payload = {
            "review_meta": {"risk_level": "R4", "round": 3, "execution_mode": "INDEPENDENT_SUBAGENT"},
            "findings": [self._sample_finding()],
        }
        res = finding_tracker.evaluate(payload)
        self.assertEqual(res["gate_decision"], "ESCALATE_HUMAN")
        self.assertEqual(res["exit_code"], 2)

    def test_r3_blocks_at_round_cap_never_auto_passes(self):
        payload = {
            "review_meta": {"risk_level": "R3", "round": 3, "execution_mode": "INDEPENDENT_SUBAGENT"},
            "findings": [self._sample_finding(severity="P1")],
        }
        res = finding_tracker.evaluate(payload)
        self.assertEqual(res["gate_decision"], "BLOCKED")
        self.assertEqual(res["exit_code"], 2)

    def test_unverified_p0_blocks_and_is_tracked(self):
        payload = {
            "review_meta": {"risk_level": "R4", "round": 1, "execution_mode": "INDEPENDENT_SUBAGENT"},
            "findings": [self._sample_finding(severity="P0", status="UNVERIFIED")],
        }
        res = finding_tracker.evaluate(payload)
        self.assertEqual(res["gate_decision"], "NEEDS_FIX")
        self.assertEqual(res["unverified_high_risk_ids"], ["CR-001"])

    def test_non_blocking_pre_existing_and_false_positive_pass(self):
        payload = {
            "review_meta": {"risk_level": "R2", "round": 1, "execution_mode": "INDEPENDENT_SUBAGENT"},
            "findings": [
                self._sample_finding(fid="CR-001", severity="P1", status="PRE_EXISTING", pre_existing=True, pre_blocking=False),
                self._sample_finding(fid="CR-002", severity="P0", status="FALSE_POSITIVE"),
            ],
        }
        res = finding_tracker.evaluate(payload)
        self.assertEqual(res["gate_decision"], "PASS")
        self.assertEqual(res["exit_code"], 0)

    def test_blocking_pre_existing_still_blocks(self):
        payload = {
            "review_meta": {"risk_level": "R3", "round": 1, "execution_mode": "INDEPENDENT_SUBAGENT"},
            "findings": [
                self._sample_finding(fid="CR-001", severity="P0", status="PRE_EXISTING", pre_existing=True, pre_blocking=True),
            ],
        }
        res = finding_tracker.evaluate(payload)
        self.assertEqual(res["gate_decision"], "NEEDS_FIX")

    def test_merge_detects_reopened_closed_and_duplicates(self):
        prev = {
            "review_meta": {"risk_level": "R2", "round": 1, "execution_mode": "INDEPENDENT_SUBAGENT"},
            "findings": [self._sample_finding(fid="CR-001", resolution="FIXED")],
        }
        curr = {
            "review_meta": {"risk_level": "R2", "round": 2, "execution_mode": "INDEPENDENT_SUBAGENT"},
            "findings": [
                self._sample_finding(fid="CR-001", resolution="OPEN"),
                self._sample_finding(fid="CR-002", resolution="OPEN"),
            ],
        }
        _, res = finding_tracker.merge_rounds(prev, curr)
        self.assertEqual(res["reopened_closed_ids"], ["CR-001"])
        self.assertEqual(len(res["duplicate_reports"]), 1)


class PrePrVerifyTests(unittest.TestCase):
    def test_diff_hygiene_blocks_root_agents_and_static_artifacts(self):
        bad = pre_pr_verify.check_diff_hygiene(["AGENTS.md", "ai-edi-app/target/classes/static/a.js"])
        self.assertEqual(bad["status"], "FAIL")
        self.assertEqual(bad["exit_code"], 1)

        good = pre_pr_verify.check_diff_hygiene(["CLAUDE.md", "REVIEW.md"])
        self.assertEqual(good["status"], "PASS")
        self.assertEqual(good["exit_code"], 0)

    def test_parse_vitest_summary(self):
        out = " Test Files  12 passed (12)\n      Tests  135 passed | 2 skipped (137)\n"
        parsed = pre_pr_verify.parse_vitest_summary(out)
        self.assertEqual(parsed, {"tests": 137, "failures": 0, "errors": 0, "skipped": 2})


class EvalDatasetAndScoringTests(unittest.TestCase):
    def test_real_dataset_integrity_against_git_history(self):
        dataset = json.loads((REPO_ROOT / "docs/code-review/eval-dataset/cases.json").read_text(encoding="utf-8"))
        errors = eval_reviewer.check_dataset_integrity(dataset)
        self.assertEqual(errors, [], f"Dataset integrity errors: {errors}")

    def test_scoring_metrics_computation(self):
        dataset = {
            "cases": [
                {
                    "case_id": "BUG-1",
                    "case_type": "DEFECT",
                    "expected_severity": "P0",
                    "expected_files": ["a.java"],
                    "match_keywords": ["bypass"],
                },
                {
                    "case_id": "CLEAN-1",
                    "case_type": "CLEAN",
                    "expected_files": [],
                },
            ]
        }
        run = {
            "run_id": "test-run",
            "reviewer_version": "v1",
            "execution_mode": "INDEPENDENT_SUBAGENT",
            "case_results": [
                {
                    "case_id": "BUG-1",
                    "cycles_to_pass": 1,
                    "findings": [
                        {
                            "id": "CR-001",
                            "title": "Auth bypass found",
                            "severity": "P0",
                            "status": "CONFIRMED",
                            "locations": [{"file": "a.java", "line": 10}],
                            "evidence": "bypass in filter",
                        }
                    ],
                },
                {
                    "case_id": "CLEAN-1",
                    "cycles_to_pass": 1,
                    "findings": [],
                },
            ],
        }
        scored = eval_reviewer.score_run(dataset, run)
        m = scored["metrics"]
        self.assertEqual(m["defect_recall"], 1.0)
        self.assertEqual(m["p0_p1_recall"], 1.0)
        self.assertEqual(m["finding_precision"], 1.0)
        self.assertEqual(m["clean_change_false_alarm_rate"], 0.0)


class QualityGatePipelineTests(unittest.TestCase):
    def test_gate_blocks_when_stale_or_missing_r4_security_review(self):
        state = {
            "diff_fingerprint": "aaa111",
            "working_tree_fingerprint": "wt111",
            "review_policy_version": "pol111",
            "risk_level": "R4",
            "risk": {"risk_level": "R4", "max_auto_review_rounds": 3},
            "review_round": 1,
            "reviewer_execution_status": "SUCCESS",
            "completed_reviewers": ["Business Correctness"],
            "test_evidence": {"overall_status": "PASS"},
            "latest_review_eval": {"gate_decision": "PASS", "open_blocking_ids": [], "unverified_high_risk_ids": []},
            "required_human_approvals": ["CORE_OWNER", "SECURITY_OWNER"],
            "human_approvals_recorded": [],
        }
        # Missing Security reviewer on R4 -> BLOCKED
        gate_no_sec = quality_gate.compute_gate_verdict(state, "aaa111", "wt111", "pol111")
        self.assertEqual(gate_no_sec["final_decision"], "BLOCKED")
        self.assertIn("Security", " ".join(gate_no_sec["reasons"]))

        # Add Security reviewer -> WAITING_HUMAN_APPROVAL (AI cannot replace human approval)
        state["completed_reviewers"].append("Security")
        gate_ok = quality_gate.compute_gate_verdict(state, "aaa111", "wt111", "pol111")
        self.assertEqual(gate_ok["state"], "WAITING_HUMAN_APPROVAL")
        self.assertEqual(gate_ok["final_decision"], "APPROVE_AUTOMATED_ONLY")
        self.assertEqual(gate_ok["exit_code"], 0)

        # Fingerprint changed after new edit -> STALE
        gate_stale = quality_gate.compute_gate_verdict(state, "bbb222", "wt111", "pol111")
        self.assertEqual(gate_stale["state"], "STALE")
        self.assertTrue(gate_stale["stale"])

    def test_gate_returns_request_changes_and_blocks_at_round_cap(self):
        state = {
            "diff_fingerprint": "fp1",
            "working_tree_fingerprint": "wt1",
            "review_policy_version": "pol1",
            "risk_level": "R3",
            "risk": {"risk_level": "R3", "max_auto_review_rounds": 3},
            "review_round": 1,
            "reviewer_execution_status": "SUCCESS",
            "completed_reviewers": ["Business Correctness", "Reliability"],
            "test_evidence": {"overall_status": "PASS"},
            "latest_review_eval": {"gate_decision": "NEEDS_FIX", "open_blocking_ids": ["CR-001"], "unverified_high_risk_ids": []},
            "required_human_approvals": ["CORE_OWNER"],
            "human_approvals_recorded": [],
        }
        res = quality_gate.compute_gate_verdict(state, "fp1", "wt1", "pol1")
        self.assertEqual(res["final_decision"], "REQUEST_CHANGES")
        self.assertEqual(res["exit_code"], 1)

        state["review_round"] = 3
        state["latest_review_eval"]["gate_decision"] = "BLOCKED"
        res_cap = quality_gate.compute_gate_verdict(state, "fp1", "wt1", "pol1")
        self.assertEqual(res_cap["final_decision"], "BLOCKED")
        self.assertEqual(res_cap["exit_code"], 2)


class HookAndSkillsIntegrityTests(unittest.TestCase):
    EXPECTED_SKILLS = [
        "edi-quality-gate",
        "edi-pre-pr-verification",
        "edi-code-review",
        "edi-security-review",
        "edi-finding-validator",
        "edi-fix-findings",
        "edi-incremental-review",
    ]

    def test_hook_allows_non_commit_commands_for_both_platforms(self):
        agy_cmd = quality_gate_hook.extract_command(
            {"toolCall": {"name": "run_command", "args": {"CommandLine": "git status"}}},
            "antigravity",
        )
        claude_cmd = quality_gate_hook.extract_command(
            {"tool_input": {"command": "mvn test"}},
            "claude",
        )
        self.assertEqual(quality_gate_hook.evaluate_command(agy_cmd)[0], "allow")
        self.assertEqual(quality_gate_hook.evaluate_command(claude_cmd)[0], "allow")
        # CR-004 regression: global flags with args & path-qualified git binaries must all be detected
        for cmd in (
            "git commit -m 'test'",
            "git push origin main",
            "git -C /tmp/repo commit -m 'x'",
            "git -c user.name=bot commit -m 'x'",
            "git --git-dir /tmp/.git push origin main",
            "/usr/bin/git commit -m 'x'",
            "FOO=1 /opt/homebrew/bin/git -C . push",
            "(git push origin main)",
            "env -u FOO git commit -m 'x'",
            "command -p git push",
            "if true; then git commit -m 'x'; fi",
        ):
            self.assertTrue(quality_gate_hook.is_git_commit_or_push(cmd), f"Missed git commit/push: {cmd}")
        for safe_cmd in ("git status", "git -C /tmp diff", "echo 'git commit'", "mvn test"):
            self.assertFalse(quality_gate_hook.is_git_commit_or_push(safe_cmd), f"False trigger: {safe_cmd}")

    def test_cr002_forbidden_paths_catch_data_static_and_env(self):
        # CR-002 & CR-010 regression: data/as2, static artifacts, .env*, root apps/*, and edi-runtime.properties must fail
        bad_files = [
            "apps/web/src/App.tsx",
            "edi-runtime.properties",
            "data/as2/private.p12",
            "ai-edi-app/data/log/app.log",
            "ai-edi-app/target/classes/static/index.html",
            "ai-edi-app/src/main/resources/static/app.js",
            ".env.production",
            "AGENTS.md",
        ]
        res = pre_pr_verify.check_diff_hygiene(bad_files, classify_risk)
        self.assertEqual(res["status"], "FAIL")
        self.assertEqual(res["exit_code"], 1)
        for bad in bad_files:
            self.assertEqual(len(classify_risk.find_forbidden_paths([bad])), 1, f"Expected forbidden: {bad}")
        # .env.example remains allowed
        ok = pre_pr_verify.check_diff_hygiene([".env.example", "CLAUDE.md"], classify_risk)
        self.assertEqual(ok["status"], "PASS")

    def test_cr007_needs_human_decision_and_malformed_merge_safe(self):
        # CR-007 regression: NEEDS_HUMAN_DECISION is valid and escalates; malformed merge/non-dict returns INVALID_SCHEMA
        self.assertTrue(len(finding_tracker.validate_payload([])) > 0)
        payload = {
            "review_meta": {"risk_level": "R2", "round": 1, "execution_mode": "INDEPENDENT_SUBAGENT"},
            "findings": [{
                "id": "CR-010",
                "title": "Needs architecture decision",
                "category": "ARCHITECTURE",
                "severity": "P2",
                "status": "CONFIRMED",
                "locations": [{"file": "CLAUDE.md", "line": 1}],
                "evidence": "Tradeoff requires human choice",
                "resolution_status": "NEEDS_HUMAN_DECISION",
            }],
        }
        res = finding_tracker.evaluate(payload)
        self.assertTrue(res["valid"])
        self.assertEqual(res["gate_decision"], "ESCALATE_HUMAN")
        self.assertEqual(res["exit_code"], 2)
        self.assertIn("NEEDS_HUMAN_DECISION", finding_tracker.format_markdown(payload, res))

        _, bad_merge = finding_tracker.merge_rounds(payload, {"review_meta": {"risk_level": "R2", "round": 2, "execution_mode": "INDEPENDENT_SUBAGENT"}, "findings": [{"title": "broken"}]})
        self.assertFalse(bad_merge["valid"])
        self.assertEqual(bad_merge["gate_decision"], "INVALID_SCHEMA")

    def test_cr001_cr003_cr005_cr008_cr009_gate_and_hook_regressions(self):
        # CR-001 regression: stale test_evidence fingerprints must force STALE even if state fingerprints match
        state = {
            "diff_fingerprint": "new-fp",
            "working_tree_fingerprint": "new-wt",
            "review_policy_version": "pol1",
            "risk_level": "R2",
            "risk": {"risk_level": "R2", "max_auto_review_rounds": 3},
            "review_round": 1,
            "reviewer_execution_status": "SUCCESS",
            "completed_reviewers": ["Business Correctness"],
            "test_evidence": {
                "overall_status": "PASS",
                "verified_diff_fingerprint": "old-fp",
                "verified_working_tree_fingerprint": "old-wt",
            },
            "latest_review_eval": {"gate_decision": "PASS", "open_blocking_ids": [], "unverified_high_risk_ids": []},
            "required_human_approvals": ["MODULE_OWNER"],
            "human_approvals_recorded": [],
        }
        verdict = quality_gate.compute_gate_verdict(state, "new-fp", "new-wt", "pol1")
        self.assertEqual(verdict["state"], "STALE")
        self.assertTrue(verdict["stale"])

        # CR-009 regression: stale review/human fingerprints must force STALE even after test_evidence refreshes
        state_cr009 = dict(state)
        state_cr009["test_evidence"] = {
            "overall_status": "PASS",
            "verified_diff_fingerprint": "new-fp",
            "verified_working_tree_fingerprint": "new-wt",
        }
        state_cr009["latest_review_eval"] = {
            "gate_decision": "PASS",
            "open_blocking_ids": [],
            "unverified_high_risk_ids": [],
            "reviewed_diff_fingerprint": "old-fp",
            "reviewed_working_tree_fingerprint": "old-wt",
            "reviewed_policy_version": "pol1",
        }
        state_cr009["human_approvals_recorded"] = [{
            "approver": "lead",
            "role": "MODULE_OWNER",
            "approved_at": "2026-12-06T00:00:00Z",
            "approved_diff_fingerprint": "old-fp",
            "approved_working_tree_fingerprint": "old-wt",
        }]
        v_cr009 = quality_gate.compute_gate_verdict(state_cr009, "new-fp", "new-wt", "pol1")
        self.assertEqual(v_cr009["state"], "STALE")
        self.assertFalse(v_cr009["automated_gate_passed"])
        self.assertFalse(v_cr009["human_approval_satisfied"])

        # CR-003 regression: legal recovery transitions including BLOCKED/FIX_REQUIRED -> FAILED
        for src, dst in (
            ("FIX_REQUIRED", "PRE_VERIFYING"),
            ("FIX_REQUIRED", "FAILED"),
            ("BLOCKED", "REVIEWING"),
            ("BLOCKED", "FAILED"),
            ("FAILED", "REVIEWING"),
        ):
            s = {"state": src}
            quality_gate.transition_state(s, dst)
            self.assertEqual(s["state"], dst)

        # CR-008 regression: strict read-only reviewer subagent is exempted, but bare skill name in dev prompt is NOT
        self.assertTrue(quality_gate_hook._looks_like_reviewer_subagent({
            "lastUserInput": "You are an INDEPENDENT Principal Code & Security Reviewer (STRICTLY READ-ONLY)"
        }))
        self.assertFalse(quality_gate_hook._looks_like_reviewer_subagent({
            "lastUserInput": "Modify AdminAccessFilter.java and run edi-code-review afterwards"
        }))

    def test_hooks_configs_are_valid_json(self):
        agy_hooks = json.loads((REPO_ROOT / ".agents/hooks.json").read_text(encoding="utf-8"))
        self.assertIn("edi-quality-gate-commit-guard", agy_hooks)
        claude_cfg = json.loads((REPO_ROOT / ".claude/settings.json").read_text(encoding="utf-8"))
        self.assertIn("PreToolUse", claude_cfg["hooks"])

    def test_all_skills_exist_with_valid_frontmatter_and_claude_symlinks(self):
        for skill in self.EXPECTED_SKILLS:
            canonical = REPO_ROOT / ".agents/skills" / skill / "SKILL.md"
            self.assertTrue(canonical.is_file(), f"Missing canonical skill: {canonical}")
            text = canonical.read_text(encoding="utf-8")
            self.assertTrue(text.startswith("---\n"), f"{skill}: missing YAML frontmatter")
            self.assertIn(f"name: {skill}", text, f"{skill}: frontmatter name mismatch")
            self.assertIn("description:", text, f"{skill}: frontmatter missing description")

            claude_link = REPO_ROOT / ".claude/skills" / skill
            self.assertTrue(claude_link.is_symlink(), f"Missing Claude Code symlink: {claude_link}")
            self.assertTrue((claude_link / "SKILL.md").is_file(), f"Broken symlink target for {skill}")


if __name__ == "__main__":
    unittest.main(verbosity=2)

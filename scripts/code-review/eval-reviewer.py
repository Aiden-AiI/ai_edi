#!/usr/bin/env python3
"""Evaluate Code Reviewer performance against ai_edi's evidence-verified defect & clean-change dataset."""

from __future__ import annotations

import argparse
import json
import subprocess
import sys
from pathlib import Path
from typing import Any

REPO_ROOT = Path(__file__).resolve().parents[2]
DEFAULT_DATASET = REPO_ROOT / "docs/code-review/eval-dataset/cases.json"


def git_commit_exists(sha: str) -> bool:
    if not sha:
        return False
    proc = subprocess.run(
        ["git", "cat-file", "-e", f"{sha}^{{commit}}"],
        cwd=REPO_ROOT,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
    )
    return proc.returncode == 0


def check_dataset_integrity(dataset: dict[str, Any]) -> list[str]:
    errors: list[str] = []
    cases = dataset.get("cases", [])
    if not cases:
        return ["Dataset has no cases"]
    seen_ids: set[str] = set()
    for c in cases:
        cid = c.get("case_id", "")
        if not cid or cid in seen_ids:
            errors.append(f"Invalid or duplicate case_id: {cid}")
        seen_ids.add(cid)
        for field in ("base_sha", "head_sha"):
            if not git_commit_exists(c.get(field, "")):
                errors.append(f"{cid}: {field} {c.get(field)} not found in local git history")
        if c.get("case_type") == "DEFECT":
            for req in ("defect_commit", "fix_commit", "expected_severity", "root_cause", "trigger_condition", "business_impact", "expected_files"):
                if not c.get(req):
                    errors.append(f"{cid}: missing required defect field {req}")
            if c.get("fix_commit") and not git_commit_exists(c["fix_commit"]):
                errors.append(f"{cid}: fix_commit {c['fix_commit']} not found in git")
    return errors


def finding_matches_case(finding: dict[str, Any], case: dict[str, Any]) -> bool:
    if finding.get("status") in ("FALSE_POSITIVE", "OUT_OF_SCOPE"):
        return False
    if finding.get("severity") == "NIT":
        return False

    expected_files = set(case.get("expected_files", []))
    found_files = {loc.get("file", "") for loc in finding.get("locations", [])}
    file_hit = bool(expected_files & found_files)
    if not file_hit:
        return False

    keywords = [k.lower() for k in case.get("match_keywords", [])]
    if not keywords:
        return True
    haystack = " ".join(
        str(finding.get(k, "")) for k in ("title", "category", "evidence", "trigger_condition", "fix_suggestion")
    ).lower()
    return any(kw in haystack for kw in keywords)


def score_run(dataset: dict[str, Any], run: dict[str, Any]) -> dict[str, Any]:
    cases_by_id = {c["case_id"]: c for c in dataset["cases"]}
    results_by_id = {r["case_id"]: r for r in run.get("case_results", [])}

    defect_total = 0
    defect_detected = 0
    p01_total = 0
    p01_detected = 0

    clean_total = 0
    clean_false_alarms = 0

    total_reported_actionable = 0
    true_positive_findings = 0
    false_positive_findings = 0
    duplicate_findings = 0
    cycles_list: list[int] = []
    per_case: list[dict[str, Any]] = []

    for cid, case in cases_by_id.items():
        res = results_by_id.get(cid)
        if res is None:
            per_case.append({"case_id": cid, "case_type": case["case_type"], "status": "NOT_EVALUATED"})
            continue

        findings = res.get("findings", [])
        actionable = [
            f for f in findings
            if f.get("status") in ("CONFIRMED", "REPRODUCED", "UNVERIFIED")
            and f.get("severity") in ("P0", "P1", "P2")
            and not (f.get("pre_existing") and not f.get("pre_existing_blocking"))
        ]
        if isinstance(res.get("cycles_to_pass"), int):
            cycles_list.append(res["cycles_to_pass"])
        duplicate_findings += int(res.get("duplicate_finding_count", 0))

        if case["case_type"] == "DEFECT":
            defect_total += 1
            is_p01 = case.get("expected_severity") in ("P0", "P1")
            if is_p01:
                p01_total += 1

            matched = [f for f in actionable if finding_matches_case(f, case)]
            detected = len(matched) > 0
            if detected:
                defect_detected += 1
                if is_p01:
                    p01_detected += 1

            tp = 1 if detected else 0
            # Other actionable findings on a defect case are counted as FP only if human_adjudication marks them FP
            adjudicated_fp = sum(1 for f in actionable if f.get("human_adjudication") == "FALSE_POSITIVE")
            other_tp = sum(1 for f in actionable if f not in matched and f.get("human_adjudication") == "TRUE_POSITIVE")
            if detected:
                true_positive_findings += tp + other_tp
                false_positive_findings += adjudicated_fp
                total_reported_actionable += tp + other_tp + adjudicated_fp
            else:
                false_positive_findings += len(actionable)
                total_reported_actionable += len(actionable)

            per_case.append({
                "case_id": cid,
                "case_type": "DEFECT",
                "expected_severity": case["expected_severity"],
                "detected": detected,
                "matched_finding_ids": [f["id"] for f in matched],
                "actionable_count": len(actionable),
                "cycles_to_pass": res.get("cycles_to_pass"),
            })
        else:
            clean_total += 1
            false_alarm = len(actionable) > 0
            if false_alarm:
                clean_false_alarms += 1
                false_positive_findings += len(actionable)
                total_reported_actionable += len(actionable)
            per_case.append({
                "case_id": cid,
                "case_type": "CLEAN",
                "false_alarm": false_alarm,
                "actionable_count": len(actionable),
                "cycles_to_pass": res.get("cycles_to_pass"),
            })

    def rate(num: int, den: int) -> float | None:
        return None if den == 0 else round(num / den, 4)

    return {
        "run_id": run.get("run_id", "unknown"),
        "reviewer_version": run.get("reviewer_version", "unknown"),
        "execution_mode": run.get("execution_mode", "unknown"),
        "metrics": {
            "defect_cases_evaluated": defect_total,
            "defect_cases_detected": defect_detected,
            "defect_recall": rate(defect_detected, defect_total),
            "p0_p1_cases_evaluated": p01_total,
            "p0_p1_cases_detected": p01_detected,
            "p0_p1_recall": rate(p01_detected, p01_total),
            "clean_cases_evaluated": clean_total,
            "clean_change_false_alarms": clean_false_alarms,
            "clean_change_false_alarm_rate": rate(clean_false_alarms, clean_total),
            "finding_precision": rate(true_positive_findings, total_reported_actionable),
            "false_positive_rate": rate(false_positive_findings, total_reported_actionable),
            "avg_cycles_to_pass": round(sum(cycles_list) / len(cycles_list), 2) if cycles_list else None,
            "duplicate_finding_rate": rate(duplicate_findings, max(1, total_reported_actionable)) if total_reported_actionable else 0.0,
        },
        "per_case": per_case,
    }


def format_markdown(scored: dict[str, Any]) -> str:
    m = scored["metrics"]

    def pct(val: float | None) -> str:
        return "N/A" if val is None else f"{val * 100:.1f}%"

    lines = [
        f"### Reviewer 评测结果（`{scored['run_id']}`）",
        "",
        f"- **Reviewer 版本**：`{scored['reviewer_version']}` | **执行模式**：`{scored['execution_mode']}`",
        f"- **已知缺陷检出率（Recall）**：{m['defect_cases_detected']}/{m['defect_cases_evaluated']}（**{pct(m['defect_recall'])}**）",
        f"- **P0/P1 缺陷检出率**：{m['p0_p1_cases_detected']}/{m['p0_p1_cases_evaluated']}（**{pct(m['p0_p1_recall'])}**）",
        f"- **Finding Precision**：**{pct(m['finding_precision'])}** | **False Positive Rate**：**{pct(m['false_positive_rate'])}**",
        f"- **Clean Change 误报率**：{m['clean_change_false_alarms']}/{m['clean_cases_evaluated']}（**{pct(m['clean_change_false_alarm_rate'])}**）",
        f"- **平均收敛轮次（Cycles-to-Pass）**：{m['avg_cycles_to_pass']} | **重复 Finding 比例**：{pct(m['duplicate_finding_rate'])}",
        "",
        "| Case ID | 类型 | 预期级别 | 检出 / 误报 | 命中 Finding ID | 可操作报出数 |",
        "| --- | --- | :---: | :---: | --- | :---: |",
    ]
    for item in scored["per_case"]:
        if item.get("status") == "NOT_EVALUATED":
            lines.append(f"| `{item['case_id']}` | {item['case_type']} | - | NOT_EVALUATED | - | - |")
        elif item["case_type"] == "DEFECT":
            status = "DETECTED" if item["detected"] else "MISSED"
            ids = ", ".join(item["matched_finding_ids"]) or "-"
            lines.append(
                f"| `{item['case_id']}` | DEFECT | {item['expected_severity']} | `{status}` | {ids} | {item['actionable_count']} |"
            )
        else:
            status = "FALSE_ALARM" if item["false_alarm"] else "CLEAN_PASS"
            lines.append(f"| `{item['case_id']}` | CLEAN | - | `{status}` | - | {item['actionable_count']} |")
    return "\n".join(lines)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Validate dataset and score Reviewer evaluation runs.")
    parser.add_argument("--dataset", default=str(DEFAULT_DATASET), help="Path to eval dataset JSON")
    parser.add_argument("--check-dataset", action="store_true", help="Verify git SHAs and required fields in dataset")
    parser.add_argument("--run", help="Path to Reviewer evaluation run JSON")
    parser.add_argument("--format", choices=["json", "markdown"], default="markdown")
    args = parser.parse_args(argv)

    dataset = json.loads(Path(args.dataset).read_text(encoding="utf-8"))
    if args.check_dataset:
        errs = check_dataset_integrity(dataset)
        if errs:
            print("\n".join(errs), file=sys.stderr)
            return 1
        print(f"PASS: dataset verified ({len(dataset['cases'])} cases; all commit SHAs exist in git)")
        if not args.run:
            return 0

    if not args.run:
        parser.error("Provide --check-dataset or --run <path>")

    run = json.loads(Path(args.run).read_text(encoding="utf-8"))
    scored = score_run(dataset, run)
    print(format_markdown(scored) if args.format == "markdown" else json.dumps(scored, ensure_ascii=False, indent=2))
    return 0


if __name__ == "__main__":
    sys.exit(main())

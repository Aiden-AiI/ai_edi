#!/usr/bin/env python3
"""Validate structured Code Review findings, track state across rounds, and enforce convergence gates."""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path
from typing import Any

VALID_RISKS = {"R1", "R2", "R3", "R4"}
MAX_ROUNDS = {"R1": 1, "R2": 3, "R3": 3, "R4": 3}
VALID_SEVERITIES = {"P0", "P1", "P2", "P3", "NIT"}
VALID_STATUSES = {
    "CONFIRMED",
    "REPRODUCED",
    "FALSE_POSITIVE",
    "UNVERIFIED",
    "PRE_EXISTING",
    "OUT_OF_SCOPE",
}
VALID_RESOLUTIONS = {"OPEN", "FIXED", "DISMISSED_FALSE_POSITIVE", "WONT_FIX_ACCEPTED", "NEEDS_HUMAN_DECISION"}
VALID_EXECUTION_MODES = {
    "INDEPENDENT_SUBAGENT",
    "INDEPENDENT_SESSION",
    "HUMAN_INDEPENDENT",
    "SINGLE_CONTEXT_STAGED",
}


def validate_payload(payload: Any) -> list[str]:
    if not isinstance(payload, dict):
        return ["Payload root must be a JSON object"]
    errors: list[str] = []
    meta = payload.get("review_meta")
    if not isinstance(meta, dict):
        return ["Missing object: review_meta"]
    if meta.get("risk_level") not in VALID_RISKS:
        errors.append(f"Invalid review_meta.risk_level: {meta.get('risk_level')}")
    if not isinstance(meta.get("round"), int) or meta["round"] < 1:
        errors.append(f"Invalid review_meta.round: {meta.get('round')}")
    if meta.get("execution_mode") not in VALID_EXECUTION_MODES:
        errors.append(f"Invalid review_meta.execution_mode: {meta.get('execution_mode')}")

    findings = payload.get("findings")
    if not isinstance(findings, list):
        errors.append("Missing list: findings")
        return errors

    seen_ids: set[str] = set()
    for idx, f in enumerate(findings):
        if not isinstance(f, dict):
            errors.append(f"findings[{idx}] must be an object")
            continue
        fid = f.get("id")
        if not fid or not isinstance(fid, str):
            errors.append(f"findings[{idx}] missing string id")
        elif fid in seen_ids:
            errors.append(f"Duplicate finding id in single payload: {fid}")
        else:
            seen_ids.add(fid)

        if f.get("severity") not in VALID_SEVERITIES:
            errors.append(f"{fid}: invalid severity {f.get('severity')}")
        if f.get("status") not in VALID_STATUSES:
            errors.append(f"{fid}: invalid status {f.get('status')}")
        res = f.get("resolution_status", "OPEN")
        if res not in VALID_RESOLUTIONS:
            errors.append(f"{fid}: invalid resolution_status {res}")
        locs = f.get("locations")
        if not isinstance(locs, list) or not locs:
            errors.append(f"{fid}: locations must be a non-empty list of {{file, line}}")
        else:
            for loc in locs:
                if not isinstance(loc, dict) or not loc.get("file") or not isinstance(loc.get("line"), int) or loc["line"] < 1:
                    errors.append(f"{fid}: invalid location entry {loc}")
        for req in ("title", "evidence"):
            if not f.get(req):
                errors.append(f"{fid}: missing required field {req}")
    return errors


def is_blocking(finding: dict[str, Any]) -> bool:
    resolution = finding.get("resolution_status", "OPEN")
    if resolution != "OPEN":
        return False
    status = finding["status"]
    sev = finding["severity"]
    if status in ("FALSE_POSITIVE", "OUT_OF_SCOPE"):
        return False
    if finding.get("pre_existing") or status == "PRE_EXISTING":
        return bool(finding.get("pre_existing_blocking", False)) and sev in ("P0", "P1", "P2")
    if status in ("CONFIRMED", "REPRODUCED"):
        return sev in ("P0", "P1", "P2")
    return False


def is_unverified_high_risk(finding: dict[str, Any]) -> bool:
    return (
        finding.get("resolution_status", "OPEN") == "OPEN"
        and finding["status"] == "UNVERIFIED"
        and finding["severity"] in ("P0", "P1")
    )


def evaluate(payload: dict[str, Any]) -> dict[str, Any]:
    schema_errors = validate_payload(payload)
    if schema_errors:
        return {
            "valid": False,
            "schema_errors": schema_errors,
            "gate_decision": "INVALID_SCHEMA",
            "exit_code": 2,
        }

    meta = payload["review_meta"]
    risk = meta["risk_level"]
    round_no = meta["round"]
    max_rounds = MAX_ROUNDS[risk]
    findings = payload["findings"]

    # Suppress NIT from primary counts while tracking if any leaked in
    nit_count = sum(1 for f in findings if f["severity"] == "NIT")
    open_blocking = [f for f in findings if is_blocking(f)]
    unverified_high = [f for f in findings if is_unverified_high_risk(f)]
    needs_human_decision = [
        f for f in findings
        if f.get("resolution_status") == "NEEDS_HUMAN_DECISION"
        and f["status"] not in ("FALSE_POSITIVE", "OUT_OF_SCOPE")
    ]
    pre_existing_open = [
        f for f in findings
        if f.get("resolution_status", "OPEN") == "OPEN"
        and (f.get("pre_existing") or f["status"] == "PRE_EXISTING")
    ]
    false_positives = [f for f in findings if f["status"] == "FALSE_POSITIVE"]

    counts = {sev: 0 for sev in ("P0", "P1", "P2", "P3")}
    for f in findings:
        if (
            f.get("resolution_status", "OPEN") in ("OPEN", "NEEDS_HUMAN_DECISION")
            and f["status"] in ("CONFIRMED", "REPRODUCED")
            and not f.get("pre_existing")
            and f["severity"] in counts
        ):
            counts[f["severity"]] += 1

    has_unresolved_blocker = bool(open_blocking or unverified_high)
    if needs_human_decision:
        decision = "ESCALATE_HUMAN"
        exit_code = 2
    elif not has_unresolved_blocker:
        decision = "PASS"
        exit_code = 0
    elif round_no >= max_rounds:
        decision = "ESCALATE_HUMAN" if risk == "R4" else "BLOCKED"
        exit_code = 2
    else:
        decision = "NEEDS_FIX"
        exit_code = 1

    return {
        "valid": True,
        "schema_errors": [],
        "risk_level": risk,
        "round": round_no,
        "max_rounds": max_rounds,
        "execution_mode": meta["execution_mode"],
        "counts": counts,
        "open_blocking_ids": [f["id"] for f in open_blocking],
        "unverified_high_risk_ids": [f["id"] for f in unverified_high],
        "needs_human_decision_ids": [f["id"] for f in needs_human_decision],
        "pre_existing_count": len(pre_existing_open),
        "false_positive_count": len(false_positives),
        "nit_leaked_count": nit_count,
        "gate_decision": decision,
        "exit_code": exit_code,
    }


def merge_rounds(previous: dict[str, Any], current: dict[str, Any]) -> tuple[dict[str, Any], dict[str, Any]]:
    prev_errors = validate_payload(previous)
    cur_errors = validate_payload(current)
    if prev_errors or cur_errors:
        all_errors = [f"previous: {e}" for e in prev_errors] + [f"current: {e}" for e in cur_errors]
        return current, {
            "valid": False,
            "schema_errors": all_errors,
            "gate_decision": "INVALID_SCHEMA",
            "exit_code": 2,
        }

    prev_by_id = {f["id"]: f for f in previous.get("findings", [])}
    merged_by_id = {fid: dict(f) for fid, f in prev_by_id.items()}

    reopened_closed: list[str] = []
    duplicate_reports: list[str] = []
    prev_signatures = {
        (f["locations"][0]["file"], f["locations"][0]["line"], f.get("category", "")): f
        for f in previous.get("findings", [])
        if f.get("locations")
    }

    for f in current.get("findings", []):
        fid = f["id"]
        if fid in prev_by_id:
            prev_res = prev_by_id[fid].get("resolution_status", "OPEN")
            cur_res = f.get("resolution_status", "OPEN")
            if prev_res in ("FIXED", "DISMISSED_FALSE_POSITIVE", "WONT_FIX_ACCEPTED") and cur_res == "OPEN":
                reopened_closed.append(fid)
            merged_by_id[fid] = dict(f)
        else:
            sig = (f["locations"][0]["file"], f["locations"][0]["line"], f.get("category", "")) if f.get("locations") else None
            if sig and sig in prev_signatures:
                duplicate_reports.append(f"{fid} duplicates {prev_signatures[sig]['id']}")
            merged_by_id[fid] = dict(f)

    merged_payload = {
        "review_meta": dict(current.get("review_meta", {})),
        "findings": list(merged_by_id.values()),
    }
    eval_result = evaluate(merged_payload)
    eval_result["reopened_closed_ids"] = reopened_closed
    eval_result["duplicate_reports"] = duplicate_reports
    eval_result["duplicate_rate"] = round(
        len(duplicate_reports) / max(1, len(current.get("findings", []))), 4
    )
    return merged_payload, eval_result


def format_markdown(payload: dict[str, Any], eval_result: dict[str, Any]) -> str:
    if not eval_result["valid"]:
        return "Schema Validation Failed:\n" + "\n".join(f"- {e}" for e in eval_result["schema_errors"])

    c = eval_result["counts"]
    summary_line = (
        f"Summary: Risk={eval_result['risk_level']} | Round={eval_result['round']}/{eval_result['max_rounds']} | "
        f"ExecutionMode={eval_result['execution_mode']} | "
        f"{c['P0']} P0, {c['P1']} P1, {c['P2']} P2, {c['P3']} P3 | "
        f"{len(eval_result['unverified_high_risk_ids'])} Unverified High-Risk | "
        f"{eval_result['pre_existing_count']} Pre-existing | Gate={eval_result['gate_decision']}"
    )
    lines = [summary_line, ""]
    if sum(c.values()) == 0 and not eval_result["unverified_high_risk_ids"]:
        lines.append("No confirmed issues found.")
    else:
        severity_rank = {"P0": 0, "P1": 1, "P2": 2, "P3": 3, "NIT": 4}
        open_items = sorted(
            [
                f for f in payload["findings"]
                if f.get("resolution_status", "OPEN") in ("OPEN", "NEEDS_HUMAN_DECISION")
                and f["status"] not in ("FALSE_POSITIVE", "OUT_OF_SCOPE")
                and f["severity"] != "NIT"
            ],
            key=lambda x: (severity_rank[x["severity"]], x["id"]),
        )
        for f in open_items:
            locs = ", ".join(f"`{l['file']}:{l['line']}`" for l in f["locations"])
            tag = " `[PRE_EXISTING]`" if f.get("pre_existing") or f["status"] == "PRE_EXISTING" else ""
            res_tag = " `[NEEDS_HUMAN_DECISION]`" if f.get("resolution_status") == "NEEDS_HUMAN_DECISION" else ""
            lines.append(f"- **[{f['id']}][{f['severity']}][{f['status']}]{tag}{res_tag} {f['title']}**")
            lines.append(f"  - 位置：{locs}")
            lines.append(f"  - 证据：{f['evidence']}")
            if f.get("fix_suggestion"):
                lines.append(f"  - 修复建议：{f['fix_suggestion']}")
    if eval_result.get("duplicate_reports"):
        lines.append("")
        lines.append(f"- 警告：检测到重复报告 {eval_result['duplicate_reports']}")
    if eval_result.get("reopened_closed_ids"):
        lines.append(f"- 警告：重新打开了已关闭 Finding {eval_result['reopened_closed_ids']}")
    return "\n".join(lines)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Validate and track ai_edi code review findings.")
    sub = parser.add_subparsers(dest="cmd", required=True)

    p_eval = sub.add_parser("evaluate", help="Validate and evaluate a single review JSON")
    p_eval.add_argument("--input", required=True)
    p_eval.add_argument("--format", choices=["json", "markdown"], default="markdown")

    p_merge = sub.add_parser("merge", help="Merge previous and current round review JSONs")
    p_merge.add_argument("--previous", required=True)
    p_merge.add_argument("--current", required=True)
    p_merge.add_argument("--output", help="Write merged JSON to path")
    p_merge.add_argument("--format", choices=["json", "markdown"], default="markdown")

    args = parser.parse_args(argv)
    if args.cmd == "evaluate":
        payload = json.loads(Path(args.input).read_text(encoding="utf-8"))
        res = evaluate(payload)
        print(format_markdown(payload, res) if args.format == "markdown" else json.dumps(res, ensure_ascii=False, indent=2))
        return res["exit_code"]

    prev = json.loads(Path(args.previous).read_text(encoding="utf-8"))
    curr = json.loads(Path(args.current).read_text(encoding="utf-8"))
    merged, res = merge_rounds(prev, curr)
    if args.output:
        Path(args.output).write_text(json.dumps(merged, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(format_markdown(merged, res) if args.format == "markdown" else json.dumps(res, ensure_ascii=False, indent=2))
    return res["exit_code"]


if __name__ == "__main__":
    sys.exit(main())

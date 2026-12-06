#!/usr/bin/env python3
"""Risk-aware Pre-PR verification runner for ai_edi.

Reuses existing repository gates (check-database-secrets.py, check-schema-baseline.py,
test-java.sh, AiOffRegressionTest, PersistenceLayerArchitectureTest, frontend npm gates)
and emits verifiable, non-fabricated evidence with exact exit codes and test counts.
"""

from __future__ import annotations

import argparse
import importlib.util
import json
import os
import re
import shutil
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path
from typing import Any

REPO_ROOT = Path(__file__).resolve().parents[2]
FORBIDDEN_ROOT_RE = re.compile(r"^(apps/|package\.json|package-lock\.json|AGENTS\.md)$")


def load_classifier() -> Any:
    spec = importlib.util.spec_from_file_location("classify_risk", Path(__file__).with_name("classify-risk.py"))
    assert spec and spec.loader
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


def resolve_java17_env() -> tuple[dict[str, str], str]:
    env = os.environ.copy()
    brew_bin = "/opt/homebrew/bin"
    if Path(brew_bin).is_dir() and brew_bin not in env.get("PATH", ""):
        env["PATH"] = f"{brew_bin}:{env.get('PATH', '')}"

    java_home = env.get("JAVA_HOME", "")
    if not java_home and shutil.which("/usr/libexec/java_home"):
        proc = subprocess.run(["/usr/libexec/java_home", "-v", "17"], stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
        if proc.returncode == 0 and proc.stdout.strip():
            java_home = proc.stdout.strip()
            env["JAVA_HOME"] = java_home
            env["PATH"] = f"{java_home}/bin:{env['PATH']}"

    java_bin = shutil.which("java", path=env.get("PATH"))
    if not java_bin:
        return env, "MISSING_JAVA"
    ver = subprocess.run([java_bin, "-version"], stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
    first_line = (ver.stderr or ver.stdout).splitlines()[0] if (ver.stderr or ver.stdout) else "UNKNOWN"
    return env, first_line


def parse_surefire_reports(since_ts: float) -> dict[str, int]:
    totals = {"tests": 0, "failures": 0, "errors": 0, "skipped": 0, "report_files": 0}
    for xml_path in REPO_ROOT.glob("ai-edi-*/target/surefire-reports/TEST-*.xml"):
        try:
            if xml_path.stat().st_mtime + 1.0 < since_ts:
                continue
            root = ET.parse(xml_path).getroot()
            totals["tests"] += int(root.attrib.get("tests", "0"))
            totals["failures"] += int(root.attrib.get("failures", "0"))
            totals["errors"] += int(root.attrib.get("errors", "0"))
            totals["skipped"] += int(root.attrib.get("skipped", "0"))
            totals["report_files"] += 1
        except Exception:
            continue
    return totals


def parse_vitest_summary(output: str) -> dict[str, int] | None:
    clean = re.sub(r"\x1b\[[0-9;]*m", "", output)
    m = re.search(r"Tests\s+(?:(\d+)\s+failed\s*\|\s*)?(\d+)\s+passed(?:\s*\|\s*(\d+)\s+skipped)?\s*\((\d+)\)", clean)
    if not m:
        return None
    return {
        "tests": int(m.group(4)),
        "failures": int(m.group(1) or 0),
        "errors": 0,
        "skipped": int(m.group(3) or 0),
    }


def check_diff_hygiene(files: list[str], classifier: Any = None) -> dict[str, Any]:
    clf = classifier or load_classifier()
    normalized = sorted(set(clf.normalize_rel_path(f) for f in files if f.strip()))
    violations = clf.find_forbidden_paths(normalized)
    return {
        "name": "diff_hygiene",
        "command": "internal:check-diff-hygiene",
        "status": "FAIL" if violations else "PASS",
        "exit_code": 1 if violations else 0,
        "summary": "; ".join(violations) if violations else f"checked {len(normalized)} file(s), 0 forbidden paths",
        "counts": None,
    }


def run_step(
    name: str,
    cmd: list[str],
    env: dict[str, str],
    *,
    dry_run: bool = False,
    skip_reason: str | None = None,
    surefire: bool = False,
    vitest: bool = False,
) -> dict[str, Any]:
    cmd_str = " ".join(cmd)
    if skip_reason:
        return {
            "name": name,
            "command": cmd_str,
            "status": "NOT_RUN",
            "exit_code": None,
            "summary": f"Skipped: {skip_reason}",
            "counts": None,
            "duration_sec": 0.0,
        }
    if dry_run:
        return {
            "name": name,
            "command": cmd_str,
            "status": "NOT_RUN",
            "exit_code": None,
            "summary": "Dry-run mode (not executed)",
            "counts": None,
            "duration_sec": 0.0,
        }

    started = time.time()
    proc = subprocess.run(
        cmd,
        cwd=REPO_ROOT,
        env=env,
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        text=True,
    )
    elapsed = round(time.time() - started, 2)
    counts = None
    if surefire:
        counts = parse_surefire_reports(started)
    elif vitest:
        counts = parse_vitest_summary(proc.stdout)

    tail = [line.strip() for line in proc.stdout.splitlines() if line.strip()][-3:]
    return {
        "name": name,
        "command": cmd_str,
        "status": "PASS" if proc.returncode == 0 else "FAIL",
        "exit_code": proc.returncode,
        "summary": " | ".join(tail)[:300] if tail else "(no output)",
        "counts": counts,
        "duration_sec": elapsed,
    }


def build_uncovered_risks(risk_report: dict[str, Any], steps: list[dict[str, Any]]) -> list[str]:
    risks = [
        "自动化门禁使用 H2/本地临时证书，不代表已验证真实分销商 AS2 联调、真实 OMS/Agnes 或公网代理转发。",
    ]
    if "ddl" in risk_report.get("touched_areas", []):
        risks.append("涉及 DDL 变更：须在隔离 MySQL 8 实例完成备份还原及两次重复幂等迁移验证。")
    if risk_report["risk_level"] in ("R3", "R4"):
        risks.append("多实例共享卷、生产 MySQL 行锁等待及长时间稳态内存/GC 需在预发或专项压测环境验证。")
    for s in steps:
        if s["status"] in ("NOT_RUN", "BLOCKED"):
            risks.append(f"检查项 `{s['name']}` 未执行（{s['status']}）：{s['summary']}")
    return risks


def format_markdown(report: dict[str, Any]) -> str:
    risk = report["risk"]
    env = report["environment"]
    lines = [
        f"## Pre-PR 验证报告（`{risk['risk_level']} — {risk['risk_label']}`）",
        "",
        f"- **整体结论**：`{report['overall_status']}`",
        f"- **环境**：Java=`{env['java']}` | Python=`{env['python']}` | Node=`{env['node']}`",
        f"- **有效变更文件**：{risk['active_file_count']} 个（领域：`{', '.join(risk['touched_areas']) or 'general'}`）",
        "",
        "| 检查项 | 执行命令 | 状态 | Exit Code | 通过 / 失败 / 错误 / 跳过 | 耗时(s) | 摘要 |",
        "| --- | --- | --- | :---: | :---: | :---: | --- |",
    ]
    for step in report["steps"]:
        c = step.get("counts")
        if c:
            passed = c["tests"] - c["failures"] - c["errors"] - c["skipped"]
            counts_str = f"{passed} / {c['failures']} / {c['errors']} / {c['skipped']}"
        else:
            counts_str = "-"
        ec = "-" if step["exit_code"] is None else str(step["exit_code"])
        dur = "-" if "duration_sec" not in step else str(step["duration_sec"])
        summary = str(step["summary"]).replace("|", "\\|")
        lines.append(
            f"| `{step['name']}` | `{step['command']}` | `{step['status']}` | {ec} | {counts_str} | {dur} | {summary} |"
        )
    lines.append("")
    lines.append("### 测试无法覆盖的风险点")
    for r in report["uncovered_risks"]:
        lines.append(f"- {r}")
    return "\n".join(lines)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Run risk-driven Pre-PR verification for ai_edi.")
    parser.add_argument("--base", help="Base git ref/SHA")
    parser.add_argument("--head", default="HEAD", help="Head git ref/SHA")
    parser.add_argument("--staged", action="store_true", help="Verify staged changes")
    parser.add_argument("--working-tree", action="store_true", help="Verify working tree changes")
    parser.add_argument("--offline", action="store_true", help="Pass MAVEN_OFFLINE=true / -o to Maven")
    parser.add_argument("--dry-run", action="store_true", help="Plan required checks without executing commands")
    parser.add_argument("--skip", action="append", default=[], help="Skip named check (explicitly marked NOT_RUN)")
    parser.add_argument("--skip-reason", default="Caller requested skip", help="Reason recorded for --skip checks")
    parser.add_argument("--format", choices=["json", "markdown"], default="markdown")
    parser.add_argument("--output-json", help="Write JSON evidence report to file")
    parser.add_argument("--output-md", help="Write Markdown evidence report to file")
    args = parser.parse_args(argv)

    classifier = load_classifier()
    if args.staged:
        files = classifier.git_run(["diff", "--cached", "--name-only"]).splitlines()
        diff_text = classifier.git_run(["diff", "--cached", "-U0"])
    elif args.working_tree:
        files = (
            classifier.git_run(["diff", "--name-only"]).splitlines()
            + classifier.git_run(["diff", "--cached", "--name-only"]).splitlines()
            + classifier.git_run(["ls-files", "--others", "--exclude-standard"]).splitlines()
        )
        diff_text = classifier.git_run(["diff", "-U0"]) + "\n" + classifier.git_run(["diff", "--cached", "-U0"])
    elif args.base:
        diff_base = classifier.resolve_diff_base(args.base, args.head)
        files = classifier.git_run(["diff", "--name-only", f"{diff_base}..{args.head}"]).splitlines()
        diff_text = classifier.git_run(["diff", "-U0", f"{diff_base}..{args.head}"])
    else:
        files = classifier.git_run(["diff", "--name-only", "HEAD~1..HEAD"]).splitlines()
        diff_text = classifier.git_run(["diff", "-U0", "HEAD~1..HEAD"])

    risk = classifier.classify(files, diff_text)
    env, java_version = resolve_java17_env()
    if args.offline:
        env["MAVEN_OFFLINE"] = "true"

    node_bin = shutil.which("node", path=env.get("PATH"))
    node_ver = "MISSING_NODE"
    if node_bin:
        nv = subprocess.run([node_bin, "--version"], stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
        node_ver = nv.stdout.strip() or "UNKNOWN"

    skips = set(args.skip)
    steps: list[dict[str, Any]] = []
    # 必须传入过滤 ignored_files 之前的全量文件列表，避免 data/as2 或静态产物被静默跳过。
    steps.append(check_diff_hygiene(files, classifier))

    steps.append(run_step(
        "secret_scan",
        [sys.executable, "scripts/check-database-secrets.py"],
        env,
        dry_run=args.dry_run,
        skip_reason=args.skip_reason if "secret_scan" in skips else None,
    ))
    steps.append(run_step(
        "schema_baseline",
        [sys.executable, "scripts/check-schema-baseline.py"],
        env,
        dry_run=args.dry_run,
        skip_reason=args.skip_reason if "schema_baseline" in skips else None,
    ))
    steps.append(run_step(
        "code_review_tools_test",
        [sys.executable, "scripts/code-review/test-code-review-tools.py"],
        env,
        dry_run=args.dry_run,
        skip_reason=args.skip_reason if "code_review_tools_test" in skips else None,
    ))

    need_java = "backend" in risk["touched_areas"] or risk["risk_level"] in ("R3", "R4")
    if need_java:
        is_jdk17 = '"17.' in java_version
        java_mode = "protocol" if risk["risk_level"] in ("R3", "R4") else "functional"
        java_step_name = f"java_{java_mode}_tests"
        if not is_jdk17 and not args.dry_run and java_step_name not in skips:
            steps.append({
                "name": java_step_name,
                "command": f"./scripts/test-java.sh {java_mode}",
                "status": "BLOCKED",
                "exit_code": None,
                "summary": f"需要 JDK 17，当前检测到: {java_version}",
                "counts": None,
                "duration_sec": 0.0,
            })
        else:
            steps.append(run_step(
                java_step_name,
                ["./scripts/test-java.sh", java_mode],
                env,
                dry_run=args.dry_run,
                skip_reason=args.skip_reason if java_step_name in skips else None,
                surefire=True,
            ))

        mvn_cmd = ["mvn"]
        if args.offline:
            mvn_cmd.append("-o")
        mvn_cmd.extend([
            "-B", "-pl", "ai-edi-infrastructure,ai-edi-app", "-am",
            "-DskipFrontend=true", "-DskipTests=false", "-Dmaven.test.skip=false",
            "-Dmaven.test.failure.ignore=false", "-Dsurefire.failIfNoSpecifiedTests=false",
            "-Dtest=AiOffRegressionTest,PersistenceLayerArchitectureTest",
            "-Dedi.ai.enabled=false", "-Dedi.ai.base-url=http://127.0.0.1:1", "test",
        ])
        if not is_jdk17 and not args.dry_run and "ai_off_and_arch" not in skips:
            steps.append({
                "name": "ai_off_and_arch",
                "command": " ".join(mvn_cmd),
                "status": "BLOCKED",
                "exit_code": None,
                "summary": f"需要 JDK 17，当前检测到: {java_version}",
                "counts": None,
                "duration_sec": 0.0,
            })
        else:
            steps.append(run_step(
                "ai_off_and_arch",
                mvn_cmd,
                env,
                dry_run=args.dry_run,
                skip_reason=args.skip_reason if "ai_off_and_arch" in skips else None,
                surefire=True,
            ))

    if "frontend" in risk["touched_areas"]:
        fe_dir = REPO_ROOT / "frontend/ai-edi-frontend"
        npm_bin = shutil.which("npm", path=env.get("PATH"))
        for fe_script in ("typecheck", "lint", "test"):
            step_name = f"frontend_{fe_script}"
            if (not npm_bin or not (fe_dir / "node_modules").is_dir()) and not args.dry_run and step_name not in skips:
                steps.append({
                    "name": step_name,
                    "command": f"npm --prefix frontend/ai-edi-frontend run {fe_script}",
                    "status": "BLOCKED",
                    "exit_code": None,
                    "summary": "缺少 npm 或 frontend/ai-edi-frontend/node_modules",
                    "counts": None,
                    "duration_sec": 0.0,
                })
            else:
                steps.append(run_step(
                    step_name,
                    [npm_bin or "npm", "--prefix", "frontend/ai-edi-frontend", "run", fe_script],
                    env,
                    dry_run=args.dry_run,
                    skip_reason=args.skip_reason if step_name in skips else None,
                    vitest=(fe_script == "test"),
                ))

    statuses = {s["status"] for s in steps}
    if "FAIL" in statuses:
        overall = "FAIL"
        exit_code = 1
    elif "BLOCKED" in statuses:
        overall = "BLOCKED"
        exit_code = 2
    elif "NOT_RUN" in statuses:
        overall = "INCOMPLETE"
        exit_code = 0 if args.dry_run else 3
    else:
        overall = "PASS"
        exit_code = 0

    report = {
        "overall_status": overall,
        "risk": risk,
        "environment": {
            "java": java_version,
            "python": sys.version.split()[0],
            "node": node_ver,
            "offline_maven": args.offline,
        },
        "steps": steps,
        "uncovered_risks": build_uncovered_risks(risk, steps),
    }

    md = format_markdown(report)
    if args.output_json:
        Path(args.output_json).write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    if args.output_md:
        Path(args.output_md).write_text(md + "\n", encoding="utf-8")

    print(md if args.format == "markdown" else json.dumps(report, ensure_ascii=False, indent=2))
    return exit_code


if __name__ == "__main__":
    sys.exit(main())

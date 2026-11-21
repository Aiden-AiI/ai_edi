"""Offline R021 regression tests; all inputs are synthetic temporary directories."""
import csv
import datetime as dt
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

TOOL = Path(__file__).with_name("storage-dry-run.py")
A = "00000000-0000-0000-0000-000000000001"
B = "00000000-0000-0000-0000-000000000002"


class StorageDryRunTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.base = Path(self.temp.name)
        self.as2 = self.base / "as2"
        self.as2.mkdir()
        self.storage = self.base / "edi"
        self.storage.mkdir()
        self.report = self.base / "report"

    def file(self, name, body=b"fixture", root=None):
        p = (root or self.as2) / name
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_bytes(body)
        os.utime(p, (1577836800, 1577836800))
        return p

    def snapshot(self, paths=(), complete=True):
        ref = self.base / "refs.csv"
        with ref.open("w", newline="") as out:
            writer = csv.writer(out)
            writer.writerow(["relative_path", "artifact_id", "job_status", "audit_reference"])
            for path in paths:
                writer.writerow([path, A, "UNCONFIRMED", "manual-hold"])
        meta = self.base / "snapshot.json"
        meta.write_text(json.dumps({"schema_version": 1, "scope": "inventory846-artifact-and-audit-links",
            "as2_root": str(self.as2), "complete": complete,
            "captured_at": dt.datetime.now(dt.timezone.utc).isoformat(),
            "references_sha256": hashlib.sha256(ref.read_bytes()).hexdigest()}))
        return ["--references", str(ref), "--snapshot", str(meta)]

    def run_tool(self, *args):
        return subprocess.run([sys.executable, "-I", str(TOOL), "--as2-root", str(self.as2),
            "--storage-root", str(self.storage), "--output-dir", str(self.report), *args],
            capture_output=True, text=True, timeout=20)

    def rows(self):
        return [json.loads(line) for line in (self.report / "files.jsonl").read_text().splitlines()]

    def test_capacity_and_inventory_preserve_bytes_and_mtime(self):
        p = self.file("inbox/event.json", b"secret-original")
        q = self.file("x12/in/20200101/message.x12", b"850", self.storage)
        before = [(f.read_bytes(), f.stat().st_mtime_ns) for f in [p, q]]
        result = self.run_tool()
        self.assertEqual(0, result.returncode, result.stderr)
        summary = json.loads((self.report / "summary.json").read_text())
        self.assertEqual(2, summary["regular_files"])
        self.assertEqual(18, summary["apparent_bytes"])
        self.assertEqual(before, [(f.read_bytes(), f.stat().st_mtime_ns) for f in [p, q]])
        self.assertTrue(all(not row["delete_eligible"] for row in self.rows()))
        self.assertNotIn("secret-original", (self.report / "files.jsonl").read_text())

    def test_missing_snapshot_never_marks_old_inventory_unreferenced(self):
        self.file(f"inventory846/{A}.bin")
        result = self.run_tool()
        self.assertEqual(0, result.returncode, result.stderr)
        row = self.rows()[0]
        self.assertFalse(row["review_candidate"])
        self.assertEqual("UNKNOWN", row["reference_status"])
        self.assertEqual("ACTIVE", row["lifecycle"])

    def test_referenced_and_unconfirmed_files_protected_but_orphan_is_review_only(self):
        self.file(f"inventory846/{A}.bin")
        self.file(f"inventory846/{B}.bin")
        args = self.snapshot([A + ".bin"])
        result = self.run_tool(*args)
        self.assertEqual(0, result.returncode, result.stderr)
        rows = {r["path"]: r for r in self.rows()}
        self.assertEqual("REFERENCED", rows[f"inventory846/{A}.bin"]["reference_status"])
        self.assertFalse(rows[f"inventory846/{A}.bin"]["review_candidate"])
        self.assertTrue(rows[f"inventory846/{B}.bin"]["review_candidate"])
        self.assertFalse(rows[f"inventory846/{B}.bin"]["delete_eligible"])
        self.assertEqual("ACTIVE", rows[f"inventory846/{B}.bin"]["lifecycle"])

    def test_symlink_target_not_scanned(self):
        outside = self.base / "outside"
        outside.mkdir()
        (outside / "private.bin").write_bytes(b"private")
        (self.as2 / "alias").symlink_to(outside, target_is_directory=True)
        result = self.run_tool()
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertFalse(any("private.bin" in row["path"] for row in self.rows()))
        self.assertEqual(1, json.loads((self.report / "summary.json").read_text())["symlinks"])

    def test_incomplete_reference_snapshot_suppresses_candidates(self):
        self.file(f"inventory846/{B}.bin")
        result = self.run_tool(*self.snapshot(complete=False))
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertFalse(self.rows()[0]["review_candidate"])

    def test_new_file_after_snapshot_is_not_an_orphan_candidate(self):
        args = self.snapshot()
        p = self.file(f"inventory846/{B}.bin")
        now = dt.datetime.now(dt.timezone.utc).timestamp() + 60
        os.utime(p, (now, now))
        result = self.run_tool(*args)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertFalse(self.rows()[0]["review_candidate"])

    def test_pending_files_and_legacy_evidence_always_protected(self):
        for name in [f"inventory846/{B}.part", "exchanges/mdn/event.json", "x12-ack/ack.json",
                     "identity.json", "order850/jobs/old.json", "inbox/.pending-123.json"]:
            self.file(name)
        self.file("tmp/x12-in.tmp", root=self.storage)
        result = self.run_tool(*self.snapshot())
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertFalse(any(r["review_candidate"] or r["delete_eligible"] for r in self.rows()))

    def test_hash_mismatch_refuses_candidate_analysis(self):
        args = self.snapshot()
        (self.base / "refs.csv").write_text("changed input")
        result = self.run_tool(*args)
        self.assertEqual(2, result.returncode)
        self.assertFalse(self.report.exists())

    def test_invalid_reference_path_is_rejected(self):
        result = self.run_tool(*self.snapshot(["../secret.bin"]))
        self.assertEqual(2, result.returncode)
        self.assertFalse(self.report.exists())

    def test_dangling_audit_link_protects_artifact_id_file(self):
        self.file(f"inventory846/{A}.bin")
        result = self.run_tool(*self.snapshot([""]))
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual("REFERENCED", self.rows()[0]["reference_status"])

    def test_no_existing_report_is_overwritten(self):
        self.report.mkdir()
        audit = self.report / "audit.jsonl"
        audit.write_text("prior audit")
        result = self.run_tool()
        self.assertEqual(2, result.returncode)
        self.assertEqual("prior audit", audit.read_text())

    def test_output_inside_storage_rejected_before_mutation(self):
        self.report = self.as2 / "report"
        self.assertEqual(2, self.run_tool().returncode)
        self.assertFalse(self.report.exists())

    def test_scan_limit_reports_incomplete_instead_of_false_total(self):
        for i in range(4):
            self.file(f"{i}.bin")
        result = self.run_tool("--max-entries", "2")
        self.assertEqual(1, result.returncode, result.stderr)
        summary = json.loads((self.report / "summary.json").read_text())
        self.assertEqual("INCOMPLETE", summary["status"])
        self.assertEqual(2, summary["regular_files"])

    def test_sparse_file_stats_do_not_read_or_allocate_the_payload(self):
        p = self.file("large.bin", b"")
        with p.open("wb") as stream:
            stream.truncate(128 * 1024 * 1024)
        result = self.run_tool()
        self.assertEqual(0, result.returncode, result.stderr)
        summary = json.loads((self.report / "summary.json").read_text())
        self.assertEqual(128 * 1024 * 1024, summary["apparent_bytes"])
        self.assertEqual(p.stat().st_blocks * 512, summary["allocated_bytes_estimate"])

    def test_report_permissions_and_audit_are_private(self):
        self.file("events/id.json")
        result = self.run_tool()
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(0o700, self.report.stat().st_mode & 0o777)
        for name in ["files.jsonl", "summary.json", "audit.jsonl"]:
            self.assertEqual(0o600, (self.report / name).stat().st_mode & 0o777)
        audit = [json.loads(line) for line in (self.report / "audit.jsonl").read_text().splitlines()]
        self.assertEqual(["SCAN_STARTED", "SCAN_COMPLETED"], [r["event"] for r in audit])
        self.assertEqual(0, audit[-1]["deleted"])

    def test_delete_option_does_not_exist(self):
        p = self.file(f"inventory846/{B}.bin")
        result = self.run_tool("--delete")
        self.assertEqual(2, result.returncode)
        self.assertTrue(p.exists())

    def test_wrong_root_snapshot_is_rejected(self):
        args = self.snapshot()
        meta = self.base / "snapshot.json"
        data = json.loads(meta.read_text())
        data["as2_root"] = str(self.storage)
        meta.write_text(json.dumps(data))
        self.assertEqual(2, self.run_tool(*args).returncode)

    def test_malformed_snapshot_returns_sanitized_error(self):
        args = self.snapshot()
        (self.base / "snapshot.json").write_text("[]")
        result = self.run_tool(*args)
        self.assertEqual(2, result.returncode)
        self.assertEqual("FAIL", json.loads(result.stderr)["status"])
        self.assertNotIn("Traceback", result.stderr)

    def test_symlink_root_is_rejected(self):
        alias = self.base / "root-alias"
        alias.symlink_to(self.as2, target_is_directory=True)
        self.as2 = alias
        self.assertEqual(2, self.run_tool().returncode)

    def test_exact_entry_limit_is_a_complete_scan(self):
        self.file("one.bin")
        result = self.run_tool("--max-entries", "1")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertTrue(json.loads((self.report / "summary.json").read_text())["complete"])


if __name__ == "__main__":
    unittest.main()

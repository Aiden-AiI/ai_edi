"""R021 offline storage inventory. Never opens payloads, connects to a DB or deletes files.

Only an explicitly complete, hashed inventory846 artifact/audit-reference snapshot
can identify REVIEW candidates. It cannot grant deletion authorization.
"""
import argparse
import collections
import contextlib
import csv
import datetime as dt
import hashlib
import json
import os
from pathlib import Path
import re
import stat
import sys
import uuid

ARTIFACT_PATH = re.compile(r"(?:v2/[a-f0-9]{2}/[a-f0-9]{2}/)?[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}\.bin")
BIN = re.compile(r"[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}\.bin")
MAX_REFERENCES = 100000


def digest(path):
    value = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(65536), b""):
            value.update(block)
    return value.hexdigest()


def references(args, as2_root, started):
    if not args.references and not args.snapshot:
        return {}, False, None
    if not args.references or not args.snapshot:
        raise ValueError("references and snapshot must be supplied together")
    ref, meta = Path(args.references), Path(args.snapshot)
    if ref.stat().st_size > 50 * 1024 * 1024 or meta.stat().st_size > 16384:
        raise ValueError("reference input exceeds bounded snapshot limits")
    data = json.loads(meta.read_text())
    if (not isinstance(data, dict)
            or type(data.get("schema_version")) is not int or data.get("schema_version") != 1
            or data.get("scope") != "inventory846-artifact-and-audit-links"
            or not isinstance(data.get("as2_root"), str)
            or not isinstance(data.get("captured_at"), str)
            or not isinstance(data.get("complete"), bool)
            or Path(data.get("as2_root", "")).resolve() != as2_root):
        raise ValueError("snapshot scope/root/completeness declaration is invalid")
    captured = dt.datetime.fromisoformat(data["captured_at"])
    if captured.tzinfo is None or captured > started:
        raise ValueError("snapshot must have a timezone and must not be in the future")
    expected = data.get("references_sha256")
    if not isinstance(expected, str) or not re.fullmatch(r"[a-f0-9]{64}", expected) or digest(ref) != expected:
        raise ValueError("reference snapshot checksum mismatch")
    result = collections.Counter()
    with ref.open(newline="") as stream:
        reader = csv.DictReader(stream)
        if not reader.fieldnames or not {"relative_path", "artifact_id"}.issubset(reader.fieldnames):
            raise ValueError("reference CSV must include relative_path and artifact_id")
        for count, row in enumerate(reader, 1):
            if count > MAX_REFERENCES:
                raise ValueError("reference snapshot exceeds 100000 rows; no partial candidate analysis")
            # Missing artifact metadata with an audit link must still protect its UUID file.
            name = row.get("relative_path") or (row.get("artifact_id", "") + ".bin")
            if not ARTIFACT_PATH.fullmatch(name):
                raise ValueError("reference snapshot contains an invalid artifact path")
            result[name] += 1
            result[Path(name).name] += 1 if "/" in name else 0
    if digest(ref) != expected:
        raise ValueError("reference snapshot changed during reading")
    return result, data["complete"], captured.timestamp()


def category(kind, path):
    parts = path.split("/")
    name = parts[-1]
    if name.startswith(".pending-") or name.endswith((".part", ".tmp")):
        return "TEMPORARY_ACTIVE"
    if kind == "storage":
        return "LEGACY_X12" if parts[0] == "x12" else "LEGACY_STORAGE_UNKNOWN"
    if parts[0] == "inventory846" and ARTIFACT_PATH.fullmatch("/".join(parts[1:])):
        return "INVENTORY846_ARTIFACT"
    known = {"inbox": "AS2_INBOX", "receipts": "LEGACY_MDN", "events": "AS2_EVENT",
             "metadata": "AS2_METADATA", "exchanges": "AS2_EVIDENCE", "x12-ack": "GENERATED_997",
             "order850": "ORDER850_HISTORY_OR_CONFIGURATION"}
    return known.get(parts[0], "CONFIGURATION_OR_UNKNOWN")


def write_json(stream, value):
    stream.write(json.dumps(value, ensure_ascii=True, separators=(",", ":")) + "\n")


def exclusive(path):
    descriptor = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o600)
    return os.fdopen(descriptor, "w", encoding="utf-8")


def walk(fd, failed, prefix="", depth=0):
    # scandir streams directory entries; do not materialize huge inventory directories.
    if depth > 64:
        failed(OSError(40, "maximum scan depth reached"))
        return
    try:
        with os.scandir(fd) as entries:
            for entry in entries:
                relative = prefix + entry.name
                try:
                    info = os.stat(entry.name, dir_fd=fd, follow_symlinks=False)
                except OSError as error:
                    failed(error)
                    continue
                yield relative, info
                if stat.S_ISDIR(info.st_mode):
                    try:
                        child = os.open(entry.name, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW, dir_fd=fd)
                    except OSError as error:
                        failed(error)
                        continue
                    try:
                        yield from walk(child, failed, relative + "/", depth + 1)
                    finally:
                        os.close(child)
    except OSError as error:
        failed(error)


def run(args):
    started = dt.datetime.now(dt.timezone.utc)
    roots = {}
    for kind, value in [("as2", args.as2_root), ("storage", args.storage_root)]:
        if value:
            original = Path(value)
            if original.is_symlink():
                raise ValueError("storage root must not be a symbolic link")
            root = original.resolve(strict=True)
            if not root.is_dir():
                raise ValueError("storage root must be an existing directory")
            roots[kind] = root
    output = Path(args.output_dir).resolve()
    paths = [*roots.values(), output]
    if any(a == b or a in b.parents or b in a.parents for i, a in enumerate(paths) for b in paths[i + 1:]):
        raise ValueError("roots and output directory must be separate, non-overlapping paths")
    refs, complete_refs, captured = references(args, roots["as2"], started)
    output.mkdir(mode=0o700)  # Refuse existing output; never overwrite an earlier audit.
    summary = {"scan_id": str(uuid.uuid4()), "started_at": started.isoformat(), "dry_run": True,
               "regular_files": 0, "apparent_bytes": 0, "allocated_bytes_estimate": 0,
               "symlinks": 0, "review_candidates": 0, "errors": 0, "complete": True,
               "reference_snapshot_complete": complete_refs, "by_type": {}, "by_directory": {}, "by_extension": {},
               "roots": {}, "retention_policy": "NOT_CONFIRMED", "delete_eligible": 0,
               "allocation_note": "Per-path st_blocks; hard links may double count. Filesystem free space is per root, not additive."}
    entries = 0
    with exclusive(output / "files.jsonl") as inventory, exclusive(output / "audit.jsonl") as audit:
        write_json(audit, {"event": "SCAN_STARTED", "scan_id": summary["scan_id"], "at": started.isoformat(), "dry_run": True})
        for kind, root in roots.items():
            fd = os.open(root, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
            try:
                space = os.fstatvfs(fd)
                summary["roots"][kind] = {"path": str(root), "available_bytes": space.f_bavail * space.f_frsize}
                def failed(error):
                    summary["errors"] += 1
                    summary["complete"] = False
                    # Record only errno, never payloads or exception text with sensitive paths.
                    write_json(audit, {"event": "READ_ERROR", "root": kind, "errno": error.errno})
                with contextlib.closing(walk(fd, failed)) as entries_iterator:
                    for relative, info in entries_iterator:
                        if entries >= args.max_entries:
                            summary["complete"] = False
                            break
                        entries += 1
                        name = relative.rsplit("/", 1)[-1]
                        if stat.S_ISDIR(info.st_mode):
                            continue
                        symlink = stat.S_ISLNK(info.st_mode)
                        regular = stat.S_ISREG(info.st_mode)
                        typ = category(kind, relative)
                        reference = "UNKNOWN"
                        candidate = False
                        if kind == "as2" and typ == "INVENTORY846_ARTIFACT" and regular:
                            if refs.get(name):
                                reference = "REFERENCED"
                            elif complete_refs and info.st_mtime <= captured:
                                reference = "NO_REFERENCE_IN_SUPPLIED_SNAPSHOT"
                                candidate = True
                        row = {"root": kind, "path": relative, "type": typ, "bytes": info.st_size,
                               "modified_at_ns": info.st_mtime_ns, "symlink": symlink,
                               "reference_status": reference, "review_candidate": candidate,
                               "lifecycle": "ACTIVE", "delete_eligible": False,
                               "reason": "REVIEW_ONLY: retention, holds, live writers and complete references require confirmation"}
                        write_json(inventory, row)
                        if symlink:
                            summary["symlinks"] += 1
                        if regular:
                            summary["regular_files"] += 1
                            summary["apparent_bytes"] += info.st_size
                            summary["allocated_bytes_estimate"] += info.st_blocks * 512
                            summary["review_candidates"] += int(candidate)
                            for group, key in [("by_type", typ), ("by_directory", kind + "/" + relative.split("/")[0]),
                                               ("by_extension", Path(name).suffix.lower() or "NO_EXTENSION")]:
                                # Unknown directories are coalesced once group count is bounded.
                                if key not in summary[group] and len(summary[group]) >= 256:
                                    key = "OTHER"
                                bucket = summary[group].setdefault(key, {"files": 0, "bytes": 0})
                                bucket["files"] += 1
                                bucket["bytes"] += info.st_size
                if not summary["complete"] and entries >= args.max_entries:
                    break
            finally:
                os.close(fd)
        summary["finished_at"] = dt.datetime.now(dt.timezone.utc).isoformat()
        summary["status"] = "PASS" if summary["complete"] else "INCOMPLETE"
        write_json(audit, {"event": "SCAN_COMPLETED", "scan_id": summary["scan_id"],
                          "status": summary["status"], "files": summary["regular_files"],
                          "bytes": summary["apparent_bytes"], "review_candidates": summary["review_candidates"], "deleted": 0})
    with exclusive(output / "summary.json") as stream:
        write_json(stream, summary)
    print(json.dumps({"status": summary["status"], "files": summary["regular_files"],
                      "bytes": summary["apparent_bytes"], "review_candidates": summary["review_candidates"], "deleted": 0}))
    return 0 if summary["complete"] else 1


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--as2-root", required=True)
    parser.add_argument("--storage-root")
    parser.add_argument("--output-dir", required=True)
    parser.add_argument("--references", help="CSV with relative_path and artifact_id; all artifacts plus dangling audit links")
    parser.add_argument("--snapshot", help="Scoped, root-bound, SHA256-checked completeness declaration; never deletion authority")
    parser.add_argument("--max-entries", type=int, default=100000)
    args = parser.parse_args()
    if not 1 <= args.max_entries <= 1000000:
        parser.error("max-entries must be between 1 and 1000000")
    try:
        return run(args)
    except (OSError, ValueError, KeyError, csv.Error) as error:
        # Error classes/errno are sufficient for audit; omit raw content/credentials/filenames.
        print(json.dumps({"status": "FAIL", "error_type": type(error).__name__, "errno": getattr(error, "errno", None)}), file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())

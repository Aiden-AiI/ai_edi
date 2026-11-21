#!/usr/bin/env python3
"""Reject literal database credentials without printing credential values."""
from pathlib import Path
import re, subprocess, sys
root=Path(__file__).resolve().parent.parent
files=subprocess.check_output(["git","ls-files","-z"],cwd=root).decode().split("\0")
findings=[]
pattern=re.compile(r"^\s*(?:-\s*)?(password|MYSQL_ROOT_PASSWORD|MYSQL_PASSWORD|PMA_PASSWORD|SPRING_DATASOURCE_PASSWORD)\s*[:=]\s*(.*?)\s*$",re.I)
placeholder=re.compile(r"^\$\{[A-Z][A-Z0-9_]*(?::(?:\?[^}]+)?)?\}$")
for name in files:
 p=root/name
 if not p.is_file() or p.suffix not in {".yml",".yaml",".properties"} or name.startswith("docs/code-review/"): continue
 text=p.read_text();h2_test="/src/test/" in name and "jdbc:h2:" in text
 for line_no,line in enumerate(text.splitlines(),1):
  if re.search(r"jdbc:(?:mysql|mariadb):.*(?:password=|://[^/@]+:[^/@]+@)",line,re.I):
   findings.append(f"{name}:{line_no}: embedded database credential (value redacted)")
  match=pattern.match(line)
  if not match: continue
  value=match.group(2).strip().strip("\"'")
  if not placeholder.fullmatch(value) and not (h2_test and not value):
   findings.append(f"{name}:{line_no}: database credential must use injection (value redacted)")

for finding in findings: print(finding)
print(f"Database credential scan: {len(findings)} findings; tracked configuration only, historical/build/evidence files excluded")
sys.exit(1 if findings else 0)

#!/usr/bin/env python3
"""MIG-005: derive only the two missing mysql-client baselines; default mode is read-only."""
from pathlib import Path
import argparse,re,sys
root=Path(__file__).resolve().parents[1]
resources=root/'ai-edi-infrastructure/src/main/resources/db'
docs=root/'docs/dev-ops/mysql/sql'

def activity_sql():
    source=(resources/'order850.sql').read_text()
    source=source[source.index('CREATE TABLE IF NOT EXISTS edi_as2_event_index'):]
    statements=[s.strip() for s in source.split(';') if s.strip()]
    indexes={}
    for s in statements:
        m=re.fullmatch(r'CREATE INDEX IF NOT EXISTS (\w+) ON (\w+)\((.+)\)',s,re.S)
        if m:indexes.setdefault(m[2],[]).append(' INDEX '+m[1]+'('+m[3]+')')
        elif not re.match(r'CREATE TABLE IF NOT EXISTS \w+ \(',s):
            raise ValueError('Unsupported activity baseline statement; review generator before changing SQL')
    result=[]
    for s in statements:
        m=re.match(r'CREATE TABLE IF NOT EXISTS (\w+) \(',s)
        if not m:continue
        additions=indexes.get(m[1],[])
        if additions:
            pos=s.rfind(')');s=s[:pos].rstrip()+',\n'+',\n'.join(additions)+'\n'+s[pos:]
        result.append(s+';\n')
    return '-- Generated from resource/db/order850.sql by scripts/check-schema-baseline.py --write.\n-- MySQL-native inline indexes preserve repeatable CREATE TABLE IF NOT EXISTS.\n'+''.join(result)

parser=argparse.ArgumentParser(description=__doc__);parser.add_argument('--write',action='store_true',help='Regenerate only activity-evidence.sql and inventory846.sql');args=parser.parse_args()
expected={'inventory846.sql':(resources/'inventory846.sql').read_text(),'activity-evidence.sql':activity_sql()}
failures=[]
for name,text in expected.items():
    target=docs/name
    if args.write:target.write_text(text)
    if not target.exists() or target.read_text()!=text:failures.append(name+' missing or differs from generated source')
for name in ['order855.sql','order856.sql','workflow.sql','workflow-mapping.sql','workflow-port-log.sql','workflow-webhook.sql']:
    if (docs/name).read_bytes()!=(resources/name).read_bytes():failures.append(name+' shared definition differs (not automatically rewritten)')
pattern=re.compile(r'CREATE\s+TABLE\s+(?:IF\s+NOT\s+EXISTS\s+)?`?(\w+)`?\s*\(',re.I)
def tables(directory):return {m[1] for p in directory.glob('*.sql') for m in pattern.finditer(p.read_text())}
missing=tables(resources)-tables(docs)
if missing:failures.append('Application tables missing from manual/Docker baseline: '+', '.join(sorted(missing)))
if failures:
    print('\n'.join(failures));sys.exit(1)
print('PASS: generated baseline sources match; all application tables covered; common DDL copies match.')

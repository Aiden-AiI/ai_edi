#!/usr/bin/env python3
"""MIG-005: check MySQL deployment baselines against application schema resources."""
from pathlib import Path
import argparse,re,sys
root=Path(__file__).resolve().parents[1]
resources=root/'ai-edi-infrastructure/src/main/resources/db'
docs=root/'docs/dev-ops/mysql/sql'

index_definition = re.compile(r'CREATE INDEX IF NOT EXISTS (\w+) ON (\w+)\s*\(([^;\n]+)\);')
table_definition = re.compile(r'CREATE TABLE IF NOT EXISTS (\w+)\s*\(')
activity_tables = ('edi_as2_event_index', 'edi_event_order_link', 'edi_ai_record')


def activity_sql():
    # 兼容脚本只生成原有三张活动证据表，后续新增的表由运维 order850.sql 提供。
    source = (resources / 'order850.sql').read_text()
    tables = {}
    for statement in source.split(';'):
        statement = statement.strip()
        match = table_definition.match(statement)
        if match and match[1] in activity_tables:
            tables[match[1]] = statement
    indexes = {table: [] for table in activity_tables}
    for name, table, columns in index_definition.findall(source):
        if table in indexes:
            indexes[table].append(f' INDEX {name}({columns})')
    result = []
    for table in activity_tables:
        statement = tables[table]
        additions = indexes[table]
        if additions:
            closing = statement.rfind(')')
            statement = statement[:closing].rstrip() + ',\n' + ',\n'.join(additions) + '\n' + statement[closing:]
        result.append(statement + ';\n')
    return '-- Generated from resource/db/order850.sql by scripts/check-schema-baseline.py --write.\n-- MySQL-native inline indexes preserve repeatable CREATE TABLE IF NOT EXISTS.\n'+''.join(result)


def mysql_index_statement(match):
    # MySQL 8 不支持 CREATE INDEX IF NOT EXISTS，运维脚本查元数据后执行等价索引定义。
    name, table, columns = match.groups()
    return (
        'SET @ddl := IF(NOT EXISTS(SELECT 1 FROM information_schema.statistics '
        f"WHERE table_schema=DATABASE() AND table_name='{table}' AND index_name='{name}'),"
        f"'CREATE INDEX {name} ON {table}({columns})','SELECT 1');\n"
        'PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;'
    )


parser=argparse.ArgumentParser(description=__doc__);parser.add_argument('--write',action='store_true',help='Regenerate only activity-evidence.sql and inventory846.sql');args=parser.parse_args()
expected={'inventory846.sql':(resources/'inventory846.sql').read_text(),'activity-evidence.sql':activity_sql()}
failures=[]
for name,text in expected.items():
    target=docs/name
    if args.write:target.write_text(text)
    if not target.exists() or target.read_text()!=text:failures.append(name+' missing or differs from generated source')
for name in ['order855.sql','order856.sql','invoice810.sql','as2-async-mdn.sql','inventory846-imap.sql','reconcile.sql','custom-reconcile.sql','p1-platform.sql','p2-observability.sql','p2-ai.sql','workflow.sql','workflow-mapping.sql','workflow-port-log.sql','workflow-webhook.sql','governance.sql','ops-foundation.sql','ma1-foundation.sql']:
    source = (resources / name).read_text()
    if name in {'order855.sql', 'order856.sql', 'workflow-port-log.sql'}:
        source = index_definition.sub(mysql_index_statement, source)
    target = docs / name
    if not target.exists() or target.read_text() != source:
        failures.append(name + ' shared definition differs (not automatically rewritten)')
pattern=re.compile(r'CREATE\s+TABLE\s+(?:IF\s+NOT\s+EXISTS\s+)?`?(\w+)`?\s*\(',re.I)
def tables(directory):return {m[1] for p in directory.glob('*.sql') for m in pattern.finditer(p.read_text())}
missing=tables(resources)-tables(docs)
if missing:failures.append('Application tables missing from manual/Docker baseline: '+', '.join(sorted(missing)))
if failures:
    print('\n'.join(failures));sys.exit(1)
print('PASS: generated baseline sources match; all application tables covered; common DDL copies match.')

#!/usr/bin/env python3
"""Run commands with private local MySQL environment; archive fresh results without credentials."""
import sys,os,json,subprocess,datetime,re,xml.etree.ElementTree as ET,hashlib
from pathlib import Path
root=Path(__file__).resolve().parent.parent
out=root/'docs/architecture/evidence/generic-workflow-v1';out.mkdir(parents=True,exist_ok=True)
label=sys.argv[1];args=sys.argv[2:]
env=os.environ.copy();private=Path('/tmp/generic-edi-v1-mysql/env.json')
if private.exists() and args and args[0]=="mvn":env.update(json.loads(private.read_text()))
env['JAVA_HOME']='/Users/xuling/Library/Java/JavaVirtualMachines/ms-17.0.20/Contents/Home'
env['PATH']=env['JAVA_HOME']+'/bin:'+env['PATH']
start=datetime.datetime.now(datetime.timezone.utc).isoformat()
with (out/(label+'.log')).open('w') as log:code=subprocess.run(args,cwd=root,env=env,stdout=log,stderr=subprocess.STDOUT).returncode
secret=env.get('GW_V1_MYSQL_PASSWORD','');p=out/(label+'.log');s=p.read_text(errors='replace');p.write_text(s.replace(secret,'[REDACTED]') if secret else s)
result={'command':args,'startedUTC':start,'finishedUTC':datetime.datetime.now(datetime.timezone.utc).isoformat(),'exitCode':code,'mysqlCredential':'private temporary file injected; value omitted'}
if args and args[0]=='mvn':
 names=set(re.findall(r'Running ([\w.]+)',s));suites=[];dest=out/(label+'-surefire');dest.mkdir(exist_ok=True)
 for xml in root.glob('*/target/surefire-reports/TEST-*.xml'):
  tree=ET.parse(xml);r=tree.getroot()
  if r.get('name') not in names:continue
  suites.append({k:r.get(k) for k in ('name','tests','failures','errors','skipped')})
  props=r.find('properties')
  if props is not None:r.remove(props)
  tree.write(dest/xml.name,encoding='utf-8',xml_declaration=True)
 result['suites']=suites;result['totals']={k:sum(int(x[k]) for x in suites) for k in ('tests','failures','errors','skipped')}
(resultfile:=out/(label+'.json')).write_text(json.dumps(result,indent=2));(out/(label+'.exit')).write_text(str(code)+'\n')
print(json.dumps(result if 'totals' not in result else {k:v for k,v in result.items() if k!='suites'},indent=2));sys.exit(code)

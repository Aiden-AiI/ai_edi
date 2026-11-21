#!/usr/bin/env bash
# Isolated localhost-only test server: no application scan, SQL, production schedulers or real AS2.
set -euo pipefail
task_repo_root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$task_repo_root"
if [[ -z "${JAVA_HOME:-}" ]] && [[ -x /usr/libexec/java_home ]]; then
  export JAVA_HOME="$(/usr/libexec/java_home -v 17)"
fi
mvn -o -am -pl ai-edi-app -DskipFrontend=true -Dtest=GenericWorkflowApiTest \
  -Dsurefire.failIfNoSpecifiedTests=false -Dspring.config.import= test
exec python3 - <<'PY'
import os,xml.etree.ElementTree as ET
report='ai-edi-app/target/surefire-reports/TEST-com.yt.ai.genericworkflow.GenericWorkflowApiTest.xml'
classpath=next(p.attrib['value'] for p in ET.parse(report).getroot().find('properties') if p.attrib.get('name')=='java.class.path')
java=os.path.join(os.environ['JAVA_HOME'],'bin','java') if os.environ.get('JAVA_HOME') else '/usr/bin/java'
os.execv(java,[java,'-cp',classpath,'-Dgeneric.qa.store='+os.environ.get('GENERIC_QA_STORE','/tmp/ai-edi-generic-workflow-qa'),'com.yt.ai.genericworkflow.GenericWorkflowTestServer'])
PY

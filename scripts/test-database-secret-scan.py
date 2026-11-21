#!/usr/bin/env python3
"""Test the credential rule using isolated, staged fixtures; never real credentials."""
from pathlib import Path
import unittest, tempfile, shutil, subprocess, sys
class DatabaseSecretScanTest(unittest.TestCase):
 def scan(self,text,path='sample/src/main/resources/application-dev.yml'):
  with tempfile.TemporaryDirectory(prefix='db-rule-test-') as tmp:
   root=Path(tmp);(root/'scripts').mkdir();shutil.copy2(Path(__file__).with_name('check-database-secrets.py'),root/'scripts/check-database-secrets.py')
   file=root/path;file.parent.mkdir(parents=True);file.write_text(text)
   subprocess.run(['git','init','-q'],cwd=root,check=True,capture_output=True);subprocess.run(['git','add',path],cwd=root,check=True,capture_output=True)
   return subprocess.run([sys.executable,str(root/'scripts/check-database-secrets.py')],cwd=root,capture_output=True,text=True)
 def test_literal_and_literal_fallback_are_rejected_without_values(self):
  for value in ['fake-fixture-only-secret','${DB_PASSWORD:fake-fixture-only-secret}']:
   r=self.scan('password: '+value+'\n');self.assertEqual(1,r.returncode);self.assertNotIn('fake-fixture-only-secret',r.stdout+r.stderr)
 def test_required_injection_and_explicit_h2_empty_password_are_allowed(self):
  self.assertEqual(0,self.scan('password: ${SPRING_DATASOURCE_PASSWORD}\n').returncode)
  self.assertEqual(0,self.scan('url: jdbc:h2:mem:test\npassword:\n',path='sample/src/test/resources/application.yml').returncode)
 def test_compose_array_and_embedded_jdbc_credentials_are_rejected(self):
  for text in ['- MYSQL_ROOT_PASSWORD=fake-fixture-only-secret\n','url: jdbc:mysql://localhost/db?password=fake-fixture-only-secret\n']:
   r=self.scan(text);self.assertEqual(1,r.returncode);self.assertNotIn('fake-fixture-only-secret',r.stdout+r.stderr)
if __name__=='__main__': unittest.main()

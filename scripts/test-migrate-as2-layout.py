#!/usr/bin/env python3
"""Exercise offline migration using disposable files; never touches the configured EDI root."""
import hashlib, json, subprocess, sys, tempfile, unittest, fcntl
from pathlib import Path

SCRIPT=Path(__file__).with_name('migrate-as2-layout.py')
class LayoutMigrationTest(unittest.TestCase):
    def setUp(self):
        self.temp=tempfile.TemporaryDirectory();self.addCleanup(self.temp.cleanup)
        self.root=Path(self.temp.name).resolve()
    def put(self,name,data=b'{"bytes":"unchanged"}'):
        p=self.root/name;p.parent.mkdir(parents=True,exist_ok=True);p.write_bytes(data);return p
    def run_tool(self,*args):
        return subprocess.run([sys.executable,str(SCRIPT),'--as2-root',str(self.root),*args],capture_output=True,text=True)
    def modern(self,category,suffix,key=None):
        digest=hashlib.sha256((key or suffix).encode()).hexdigest()
        return self.root/category/'.v2'/digest[:2]/digest[2:4]/suffix
    def test_preview_does_not_create_or_move_files(self):
        old=self.put('inbox/a.json');result=self.run_tool()
        self.assertEqual(0,result.returncode);self.assertEqual(1,json.loads(result.stdout)['processed'])
        self.assertTrue(old.exists());self.assertFalse((self.root/'config-writer.json').exists())
        self.assertFalse(self.modern('inbox','a.json').exists())
    def test_apply_and_rerun_preserve_bytes(self):
        old=self.put('inbox/a.json');expected=old.read_bytes()
        self.assertEqual(0,self.run_tool('--apply','--confirm-offline').returncode)
        self.assertEqual(expected,self.modern('inbox','a.json').read_bytes());self.assertFalse(old.exists())
        self.assertEqual(0,json.loads(self.run_tool('--apply','--confirm-offline').stdout)['moved'])
    def test_associated_and_ack_files_use_source_bucket(self):
        suffix='source/'+('a'*64)+'.json';ack='source-'+('b'*64)+'.json'
        self.put('exchanges/replies/'+suffix);self.put('x12-ack/'+ack)
        self.assertEqual(0,self.run_tool('--apply','--confirm-offline').returncode)
        self.assertTrue(self.modern('exchanges/replies',suffix,'source').exists())
        self.assertTrue(self.modern('x12-ack',ack,'source').exists())
    def test_order_mapping_and_http_snapshots_are_sharded(self):
        for category in ['order850/maps','order850/requests','order850/responses']:self.put(category+'/saved.json')
        self.assertEqual(0,self.run_tool('--apply','--confirm-offline').returncode)
        for category in ['order850/maps','order850/requests','order850/responses']:self.assertTrue(self.modern(category,'saved.json').exists())
    def test_bounded_apply_can_resume(self):
        for i in range(3):self.put(f'events/event-{i}.json')
        first=self.run_tool('--apply','--confirm-offline','--max-files','1')
        self.assertEqual(1,first.returncode);self.assertFalse(json.loads(first.stdout)['complete'])
        second=self.run_tool('--apply','--confirm-offline')
        self.assertEqual(0,second.returncode);self.assertEqual(2,json.loads(second.stdout)['moved'])
    def test_collision_never_overwrites(self):
        old=self.put('inbox/a.json',b'original');modern=self.modern('inbox','a.json')
        modern.parent.mkdir(parents=True);modern.write_bytes(b'different')
        self.assertEqual(2,self.run_tool('--apply','--confirm-offline').returncode)
        self.assertEqual(b'original',old.read_bytes());self.assertEqual(b'different',modern.read_bytes())
    def test_apply_requires_offline_confirmation(self):
        old=self.put('events/a.json');self.assertEqual(2,self.run_tool('--apply').returncode);self.assertTrue(old.exists())
    def test_symlinks_are_rejected(self):
        (self.root/'inbox').symlink_to(self.root,target_is_directory=True)
        self.assertEqual(2,self.run_tool('--apply','--confirm-offline').returncode)
    def test_active_writer_lock_prevents_apply(self):
        old=self.put('inbox/a.json')
        with (self.root/'config-writer.json').open('w') as lock:
            fcntl.lockf(lock,fcntl.LOCK_EX|fcntl.LOCK_NB)
            self.assertEqual(2,self.run_tool('--apply','--confirm-offline').returncode)
        self.assertTrue(old.exists())
    def test_crash_temporary_files_are_not_migrated(self):
        pending=self.put('events/.pending-123.json');self.put('events/a.json')
        result=self.run_tool('--apply','--confirm-offline');self.assertEqual(0,result.returncode)
        self.assertEqual(1,json.loads(result.stdout)['moved']);self.assertTrue(pending.exists())
if __name__=='__main__':unittest.main()

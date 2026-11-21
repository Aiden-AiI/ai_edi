#!/usr/bin/env python3
"""Offline, bounded, resumable migration of JSON logical names. Default: dry run. No payload changes."""
import argparse, hashlib, json, os, re, fcntl, contextlib
from pathlib import Path
CATEGORIES = ['exchanges/received-acks','exchanges/outbound','exchanges/replies','exchanges/mdn','order850/maps','order850/requests','order850/responses','x12-ack','metadata','receipts','events','inbox']
ACK = re.compile(r'[A-Za-z0-9_-]+-[a-f0-9]{64}\.json')
def scan(directory):
    if any(part.is_symlink() for part in [directory,*directory.parents]): raise ValueError("Symbolic links are not supported")
    if not directory.exists(): return
    with os.scandir(directory) as entries:
        for entry in entries:
            if entry.name == '.v2' and entry.is_dir(follow_symlinks=False): continue
            if entry.name.startswith('.pending-'): continue
            if entry.is_symlink(): raise ValueError('Symbolic links are not supported')
            if entry.is_dir(follow_symlinks=False): yield from scan(Path(entry.path))
            elif entry.is_file(follow_symlinks=False) and entry.name.endswith('.json'): yield Path(entry.path)
def target(root, category, source):
    suffix=source.relative_to(root/category).as_posix()
    key=suffix.rsplit('/',1)[0] if '/' in suffix else suffix
    if category=='x12-ack' and ACK.fullmatch(suffix): key=suffix[:-70]
    digest=hashlib.sha256(key.encode()).hexdigest()
    return root/category/'.v2'/digest[:2]/digest[2:4]/suffix
@contextlib.contextmanager
def writer_lock(root, apply):
    if not apply:
        yield; return
    fd=os.open(root/'config-writer.json',os.O_WRONLY|os.O_CREAT|os.O_NOFOLLOW,0o600)
    try:
        fcntl.lockf(fd,fcntl.LOCK_EX|fcntl.LOCK_NB)
        yield
    finally: os.close(fd)
def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('--as2-root',required=True);p.add_argument('--apply',action='store_true')
    p.add_argument('--confirm-offline',action='store_true',help='Confirm all writers are stopped and a backup exists')
    p.add_argument('--max-files',type=int,default=100000)
    args=p.parse_args();root=Path(args.as2_root)
    if not root.is_absolute() or not root.is_dir() or root.parent==root: p.error('An existing absolute AS2 root is required')
    if any(part.is_symlink() for part in [root,*root.parents]):p.error('Root cannot contain symbolic links')
    if not 1<=args.max_files<=1000000:p.error('max-files must be between 1 and 1000000')
    if args.apply and not args.confirm_offline:p.error('Apply requires --confirm-offline; never run with active writers')
    report={'mode':'APPLY' if args.apply else 'DRY_RUN','processed':0,'moved':0,'complete':True,'by_category':{}}
    try:
        with writer_lock(root,args.apply):
            for category in CATEGORIES:
                for source in scan(root/category):
                    if report['processed']>=args.max_files:report['complete']=False;break
                    destination=target(root,category,source)
                    if not re.fullmatch(r'[A-Za-z0-9_/-]+\.json',source.relative_to(root).as_posix()):raise ValueError('Unexpected logical filename')
                    if destination.exists():raise ValueError('Destination collision: compare archives manually; nothing overwritten')
                    report['processed']+=1;report['by_category'][category]=report['by_category'].get(category,0)+1
                    if args.apply:
                        if any(parent.is_symlink() for parent in [destination.parent,*destination.parent.parents]):raise ValueError('Destination cannot contain symbolic links')
                        destination.parent.mkdir(parents=True,exist_ok=True)
                        os.rename(source,destination)
                        for directory in {source.parent,destination.parent}:
                            fd=os.open(directory,os.O_RDONLY)
                            try:os.fsync(fd)
                            finally:os.close(fd)
                        report['moved']+=1
                if not report['complete']:break
    except Exception as error:
        report['complete']=False;report['error']=type(error).__name__
        print(json.dumps(report));return 2
    print(json.dumps(report));return 0 if report['complete'] else 1
if __name__=='__main__':raise SystemExit(main())

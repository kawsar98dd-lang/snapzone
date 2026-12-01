"""Re-audit a published encrypted backup against receipt and staged restore.
No live writes or automatic deletion; a private owner directory is required.
"""
import argparse, hashlib, json, os, pathlib, re, sqlite3, stat, tempfile
from backup_restore import MAX, SCHEMA, restore, schema_version
from verified_backup import private_directory, read_key


def read_private(path, limit):
    with os.fdopen(os.open(path,os.O_RDONLY|os.O_NOFOLLOW|os.O_NONBLOCK),'rb') as f:
        info=os.fstat(f.fileno())
        if not stat.S_ISREG(info.st_mode) or info.st_uid!=os.getuid() or info.st_mode&0o077 or info.st_size>limit:
            raise ValueError('Unsafe backup file')
        data=f.read(limit+1)
        if len(data)!=info.st_size:raise ValueError('File size changed')
        return data


def audit_backup(root, backup_id, deployment, key):
    if not re.fullmatch(r'backup-[0-9]{8}T[0-9]{6}Z-[0-9a-f]{32}',backup_id):raise ValueError('Invalid backup ID')
    root=private_directory(root);folder=root/backup_id
    if not folder.exists():raise ValueError('Backup not found')
    folder=private_directory(folder)
    receipt=json.loads(read_private(folder/'receipt.json',16384));blob=read_private(folder/'archive.napbackup',MAX+64)
    if receipt.get('verified_restore') is not True or receipt.get('bytes')!=len(blob) or receipt.get('sha256')!=hashlib.sha256(blob).hexdigest():raise ValueError('Receipt mismatch')
    with tempfile.TemporaryDirectory(prefix='.reaudit-',dir=root) as td:
        stage=pathlib.Path(td);archive=stage/'archive'
        with os.fdopen(os.open(archive,os.O_WRONLY|os.O_CREAT|os.O_EXCL,0o600),'wb') as f:f.write(blob)
        out=stage/'restore';restore(archive,out,deployment,key)
        with sqlite3.connect(out/'database.sqlite') as db:
            if db.execute('SELECT id,paused FROM deployment').fetchall()!=[(deployment,1)]:raise ValueError('Restore is not isolated')
            checks=("SELECT count(*) FROM devices WHERE revoked_at IS NULL OR refresh_hash IS NOT NULL OR access_hash IS NOT NULL","SELECT count(*) FROM vault","SELECT count(*) FROM auth_flows","SELECT count(*) FROM enrollment","SELECT count(*) FROM used_refresh_tokens","SELECT count(*) FROM idempotency","SELECT count(*) FROM entitlement_cache","SELECT count(*) FROM groups WHERE enabled=1","SELECT count(*) FROM schedules WHERE state='active'","SELECT count(*) FROM jobs WHERE state IN ('queued','leased','sending','retry_wait')")
            if any(db.execute(q).fetchone()[0] for q in checks):raise ValueError('Restored authority found')
        if schema_version(out/'database.sqlite')!=SCHEMA:raise ValueError('Restored schema mismatch')
    return {'backup_id':backup_id,'verified_restore':True,'sha256':receipt['sha256'],'restored_schema':SCHEMA,'bytes':len(blob),'live_restore':False}


def main():
    p=argparse.ArgumentParser(description=__doc__);p.add_argument('root');p.add_argument('backup_id');p.add_argument('--deployment',required=True);p.add_argument('--key',required=True);a=p.parse_args()
    try:print(json.dumps(audit_backup(a.root,a.backup_id,a.deployment,read_key(a.key)),sort_keys=True))
    except Exception:raise SystemExit('Backup audit failed; preserve the original and inspect private configuration.') from None

if __name__=='__main__':main()

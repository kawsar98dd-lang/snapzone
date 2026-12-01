"""One-shot, timer-friendly backup of an existing consistent offline export.
Never fetches cloud data, uploads credentials or changes a running deployment.
Only publishes an encrypted archive after a complete staging restore succeeds.
"""
import argparse, fcntl, json, os, pathlib, stat, tempfile, time, uuid
from backup_restore import backup, restore, schema_version, digest, MAX


def private_directory(path):
    p=pathlib.Path(path)
    p.mkdir(mode=0o700, parents=True, exist_ok=True)
    info=p.lstat()
    if not stat.S_ISDIR(info.st_mode) or info.st_mode & 0o077 or info.st_uid!=os.getuid():
        raise ValueError('Backup destination must be a private owner directory')
    return p.resolve()


def read_key(path):
    with os.fdopen(os.open(path,os.O_RDONLY|os.O_NOFOLLOW|os.O_NONBLOCK),'rb') as f:
        info=os.fstat(f.fileno())
        if not stat.S_ISREG(info.st_mode) or info.st_mode & 0o077 or info.st_uid!=os.getuid() or info.st_size!=32:
            raise ValueError('Private 32-byte key file required')
        key=f.read(33)
    if len(key)!=32:raise ValueError('Invalid backup key')
    return key


def sync_dir(p):
    fd=os.open(p,os.O_RDONLY|os.O_DIRECTORY)
    try:os.fsync(fd)
    finally:os.close(fd)


def verified_backup(database,media_root,destination,deployment,key,*,export_source="offline"):
    if export_source not in ("offline","cloudflare-d1-r2"):raise ValueError("Invalid export source")
    root=private_directory(destination)
    fd=os.open(root/'.backup.lock',os.O_CREAT|os.O_RDWR|os.O_NOFOLLOW|os.O_NONBLOCK,0o600)
    try:
        st=os.fstat(fd)
        if not stat.S_ISREG(st.st_mode) or st.st_mode & 0o077 or st.st_uid!=os.getuid():raise ValueError('Invalid backup lock')
        fcntl.flock(fd,fcntl.LOCK_EX|fcntl.LOCK_NB)
        with tempfile.TemporaryDirectory(prefix='.verify-',dir=root) as td:
            stage=pathlib.Path(td);archive=stage/'archive.napbackup'
            backup(database,media_root,archive,deployment,key)
            restored=stage/'restore'
            restore(archive,restored,deployment,key)
            import sqlite3
            with sqlite3.connect(restored/'database.sqlite') as db:
                if db.execute('SELECT id,paused FROM deployment').fetchall()!=[(deployment,1)]:raise ValueError('Restore not paused')
                if any(db.execute(sql).fetchone()[0] for sql in ("SELECT count(*) FROM devices WHERE revoked_at IS NULL","SELECT count(*) FROM groups WHERE enabled=1","SELECT count(*) FROM schedules WHERE state='active'","SELECT count(*) FROM jobs WHERE state IN ('queued','leased','sending','retry_wait')","SELECT count(*) FROM vault","SELECT count(*) FROM entitlement_cache","SELECT count(*) FROM devices WHERE refresh_hash IS NOT NULL OR access_hash IS NOT NULL","SELECT count(*) FROM used_refresh_tokens","SELECT count(*) FROM idempotency")):raise ValueError('Restore retained active authority')
            # Retain the original encrypted archive, never plaintext staging files.
            result={'created_at':int(time.time()),'sha256':digest(archive.read_bytes()),'bytes':archive.stat().st_size,'restored_schema':schema_version(restored/'database.sqlite'),'verified_restore':True,'cloud_export_verified':False,'export_source':export_source}
            if result['bytes']>MAX+64:raise ValueError('Archive too large')
            name='backup-'+time.strftime('%Y%m%dT%H%M%SZ',time.gmtime(result['created_at']))+'-'+uuid.uuid4().hex
            final=root/name
            publish=stage/'publish';publish.mkdir(mode=0o700)
            os.rename(archive,publish/'archive.napbackup')
            with os.fdopen(os.open(publish/'receipt.json',os.O_WRONLY|os.O_CREAT|os.O_EXCL,0o600),'w') as f:
                json.dump(result,f,sort_keys=True);f.write('\n');f.flush();os.fsync(f.fileno())
            with open(publish/'archive.napbackup','rb') as f:os.fsync(f.fileno())
            sync_dir(publish)
            if final.exists():raise FileExistsError(final)
            os.rename(publish,final);sync_dir(root)
            return {'backup_id':name,**result}
    finally:os.close(fd)


def main():
    p=argparse.ArgumentParser(description=__doc__)
    for name in ('database','media_root','destination'):p.add_argument(name)
    p.add_argument('--deployment',required=True);p.add_argument('--key',required=True)
    a=p.parse_args()
    try:print(json.dumps(verified_backup(a.database,a.media_root,a.destination,a.deployment,read_key(a.key)),sort_keys=True))
    except Exception:raise SystemExit('Backup operation failed. Review local export, permissions, free space and key; inspect any published receipt before reuse.') from None

if __name__=='__main__':main()

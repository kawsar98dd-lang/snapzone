"""Audit and copy one encrypted backup to a separate private, mounted destination.
Never delete a source, overwrite a replica, upload a key, or contact a provider.
"""
import argparse, fcntl, hashlib, json, os, pathlib, re, stat, tempfile
from audit_backup import audit_backup, read_private
from backup_restore import MAX, write_private
from verified_backup import private_directory, read_key, sync_dir

ID = re.compile(r'backup-[0-9]{8}T[0-9]{6}Z-[0-9a-f]{32}')


def replicate(source, destination, backup_id, deployment, key, *, require_distinct_device=True):
    if not ID.fullmatch(backup_id):
        raise ValueError('Invalid backup ID')
    source = private_directory(source)
    # A missing mount must not silently create an ordinary directory on root storage.
    destination = pathlib.Path(destination)
    if not destination.is_dir():
        raise ValueError('Replica directory must already exist')
    destination = private_directory(destination)
    if source == destination or source in destination.parents or destination in source.parents:
        raise ValueError('Replica must be in a separate directory tree')
    if require_distinct_device and source.stat().st_dev == destination.stat().st_dev:
        raise ValueError('Replica must use a distinct mounted filesystem')
    fd = os.open(destination/'.replication.lock', os.O_RDWR|os.O_CREAT|os.O_NOFOLLOW|os.O_NONBLOCK, 0o600)
    try:
        st = os.fstat(fd)
        if not stat.S_ISREG(st.st_mode) or st.st_uid != os.getuid() or st.st_mode & 0o077:
            raise ValueError('Unsafe replica lock')
        fcntl.flock(fd, fcntl.LOCK_EX|fcntl.LOCK_NB)
        original = audit_backup(source, backup_id, deployment, key)
        folder = private_directory(source/backup_id)
        blob = read_private(folder/'archive.napbackup', MAX+64)
        receipt = read_private(folder/'receipt.json', 16384)
        if hashlib.sha256(blob).hexdigest() != original['sha256']:
            raise ValueError('Source changed after audit')
        final = destination/backup_id
        if final.exists() or final.is_symlink():
            copy = audit_backup(destination, backup_id, deployment, key)
            if copy['sha256'] != original['sha256']:
                raise ValueError('Replica ID collision; no overwrite')
            return {**copy, 'replicated':True, 'already_present':True, 'distinct_filesystem':source.stat().st_dev != destination.stat().st_dev}
        with tempfile.TemporaryDirectory(prefix='.replica-', dir=destination) as tmp:
            stage = pathlib.Path(tmp)/backup_id
            stage.mkdir(mode=0o700)
            for name,data in [('archive.napbackup',blob),('receipt.json',receipt)]:
                path = stage/name
                write_private(path,data)
                with path.open('rb') as handle:os.fsync(handle.fileno())
            copy = audit_backup(pathlib.Path(tmp), backup_id, deployment, key)
            if copy['sha256'] != original['sha256']:
                raise ValueError('Replica verification mismatch')
            sync_dir(stage)
            if final.exists() or final.is_symlink():raise FileExistsError('Replica already exists')
            os.rename(stage,final)
            sync_dir(destination)
        return {**copy,'replicated':True,'already_present':False,'distinct_filesystem':source.stat().st_dev != destination.stat().st_dev}
    finally:os.close(fd)


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('source');parser.add_argument('destination');parser.add_argument('backup_id')
    parser.add_argument('--deployment',required=True);parser.add_argument('--key',required=True)
    args=parser.parse_args()
    try:
        print(json.dumps(replicate(args.source,args.destination,args.backup_id,args.deployment,read_key(args.key)),sort_keys=True))
    except Exception:raise SystemExit('Replication failed; preserve source and verify destination mount, permissions, key and archive integrity.') from None

if __name__=='__main__':main()

"""Offline encrypted SQLite + media backup; restore into NEW paused staging only.
Requires an already consistent offline export. Never calls providers.
"""
import argparse, hashlib, io, json, os, pathlib, re, sqlite3, tempfile, time, zipfile
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
MAGIC=b'NAPBACKUP\x01'; MAX=128*1024*1024
SCHEMA=14

def digest(b):return hashlib.sha256(b).hexdigest()
def check_key(key):
    if not isinstance(key,bytes) or len(key)!=32:raise ValueError('32-byte backup key required')
def checked_db(path,deployment):
    db=sqlite3.connect(pathlib.Path(path).resolve().as_uri()+'?mode=ro',uri=True)
    try:
        if db.execute('PRAGMA integrity_check').fetchall()!=[('ok',)] or db.execute('PRAGMA foreign_key_check').fetchone():raise ValueError('Invalid database')
        if db.execute('SELECT id FROM deployment').fetchall()!=[(deployment,)]:raise ValueError('Wrong deployment')
        if not db.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name='entitlement_versions'").fetchone():raise ValueError('Apply migration 0007 first')
        rows=db.execute('SELECT object_key,sha256,size_bytes,state FROM media').fetchall()
        return rows
    finally:db.close()
def schema_version(path):
    db=sqlite3.connect(pathlib.Path(path).resolve().as_uri()+'?mode=ro',uri=True)
    try:
        if db.execute("SELECT 1 FROM sqlite_master WHERE type='index' AND name='one_active_owner_personal'").fetchone():return 14
        if db.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name='owner_personal_status'").fetchone():return 13
        if any(row[1]=='delivery_message_ids' for row in db.execute("PRAGMA table_info(jobs)")):return 12
        if db.execute("SELECT 1 FROM sqlite_master WHERE type='trigger' AND name='pilot_receipt_disable_target'").fetchone():return 11
        if db.execute("SELECT 1 FROM sqlite_master WHERE type='trigger' AND name='pilot_attempt_cooldown'").fetchone():return 10
        if db.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name='auth_throttle'").fetchone():return 9
        return 8 if db.execute("SELECT 1 FROM sqlite_master WHERE type='trigger' AND name='deployment_single_insert'").fetchone() else 7
    finally:db.close()
def media_entries(rows,deployment):
    for key,sha,size,state in rows:
        if state!='ready':raise ValueError('Resolve unfinished media before backup')
        if not re.fullmatch(re.escape(deployment)+r'/media/[a-f0-9-]{36}',key) or not re.fullmatch(r'[a-f0-9]{64}',sha or '') or not 0<size<=8*1024*1024:raise ValueError('Invalid media metadata')
        yield key,sha,size

def write_private(path,data):
    with os.fdopen(os.open(path,os.O_CREAT|os.O_EXCL|os.O_WRONLY,0o600),'wb') as f:f.write(data)
def backup(db_path,media_root,out,deployment,key):
    check_key(key)
    if not re.fullmatch(r'[a-z][a-z0-9-]{2,30}',deployment):raise ValueError('Invalid deployment')
    with tempfile.TemporaryDirectory() as td:
        snap=pathlib.Path(td)/'snapshot.sqlite';src=sqlite3.connect(pathlib.Path(db_path).resolve().as_uri()+'?mode=ro',uri=True);dst=sqlite3.connect(snap)
        try:src.backup(dst)
        finally:dst.close();src.close()
        rows=checked_db(snap,deployment);entries={};total=0
        def add(name,path,sha=None,size=None):
            nonlocal total
            n=path.stat().st_size
            if n>MAX-total or (size is not None and n!=size):raise ValueError('Backup size mismatch/limit')
            b=path.read_bytes();total+=len(b)
            if len(b)!=n or (sha is not None and digest(b)!=sha):raise ValueError('Media checksum mismatch')
            entries[name]=b
        add('database.sqlite',snap)
        for name,sha,size in media_entries(rows,deployment):add('objects/'+name,pathlib.Path(media_root)/name,sha,size)
        manifest=dict(format=1,schema=schema_version(snap),deployment=deployment,created=int(time.time()),files={n:dict(sha256=digest(b),size=len(b)) for n,b in entries.items()})
        stream=io.BytesIO()
        with zipfile.ZipFile(stream,'w',zipfile.ZIP_DEFLATED) as z:
            z.writestr('manifest.json',json.dumps(manifest,sort_keys=True));[z.writestr(n,b) for n,b in entries.items()]
        if stream.tell()>MAX:raise ValueError('Archive too large')
        nonce=os.urandom(12);write_private(out,MAGIC+nonce+AESGCM(key).encrypt(nonce,stream.getvalue(),MAGIC))
def restore(src,out,deployment,key):
    check_key(key);src=pathlib.Path(src);out=pathlib.Path(out)
    if not re.fullmatch(r'[a-z][a-z0-9-]{2,30}',deployment):raise ValueError('Invalid deployment')
    if src.stat().st_size>MAX+64 or out.exists():raise ValueError('Invalid archive or destination exists')
    blob=src.read_bytes()
    if not blob.startswith(MAGIC):raise ValueError('Invalid archive')
    data=AESGCM(key).decrypt(blob[len(MAGIC):len(MAGIC)+12],blob[len(MAGIC)+12:],MAGIC)
    with zipfile.ZipFile(io.BytesIO(data)) as z:
        infos=z.infolist();names=[i.filename for i in infos]
        if len(names)!=len(set(names)) or sum(i.file_size for i in infos)>MAX+1024*1024 or len(names)>502:raise ValueError('Invalid archive entries')
        m=json.loads(z.read('manifest.json'))
        if m['format']!=1 or m['schema'] not in (7,8,9,10,11,12,13,SCHEMA) or m['deployment']!=deployment or set(names)!=set(m['files'])|{'manifest.json'}:raise ValueError('Wrong manifest')
        out.parent.mkdir(parents=True,exist_ok=True)
        with tempfile.TemporaryDirectory(dir=out.parent) as td:
            stage=pathlib.Path(td)/'staging';stage.mkdir(mode=0o700)
            for name,meta in m['files'].items():
                if name!='database.sqlite' and not re.fullmatch('objects/'+re.escape(deployment)+r'/media/[a-f0-9-]{36}',name):raise ValueError('Invalid archive path')
                b=z.read(name)
                if len(b)!=meta['size'] or digest(b)!=meta['sha256']:raise ValueError('Checksum mismatch')
                path=stage/name;path.parent.mkdir(parents=True,exist_ok=True);write_private(path,b)
            dbpath=stage/'database.sqlite';rows=checked_db(dbpath,deployment)
            if schema_version(dbpath)!=m['schema']:raise ValueError('Schema manifest mismatch')
            expected={'database.sqlite'}|{'objects/'+n for n,_,_ in media_entries(rows,deployment)}
            if expected!=set(m['files']):raise ValueError('Missing/unexpected object')
            for n,sha,size in media_entries(rows,deployment):
                b=(stage/'objects'/n).read_bytes()
                if len(b)!=size or digest(b)!=sha:raise ValueError('Database media mismatch')
            db=sqlite3.connect(dbpath)
            try:
                if m['schema']==7:
                    db.executescript((pathlib.Path(__file__).resolve().parents[1]/'migrations'/'0008_integration_guards.sql').read_text())
                if m['schema']<9:
                    db.executescript((pathlib.Path(__file__).resolve().parents[1]/'migrations'/'0009_auth_throttle.sql').read_text())
                if m['schema']<10:
                    db.executescript((pathlib.Path(__file__).resolve().parents[1]/'migrations'/'0010_bot_pilot.sql').read_text())
                if m['schema']<11:
                    db.executescript((pathlib.Path(__file__).resolve().parents[1]/'migrations'/'0011_pilot_receipt_safety.sql').read_text())
                if m['schema']<12:
                    db.executescript((pathlib.Path(__file__).resolve().parents[1]/'migrations'/'0012_media_receipts.sql').read_text())
                if m['schema']<13:
                    db.executescript((pathlib.Path(__file__).resolve().parents[1]/'migrations'/'0013_personal_status.sql').read_text())
                if m['schema']<14:
                    db.executescript((pathlib.Path(__file__).resolve().parents[1]/'migrations'/'0014_owner_delivery.sql').read_text())
                with db:
                    db.execute('DELETE FROM owner_personal_status')
                    db.execute('DELETE FROM auth_throttle')
                    db.execute('PRAGMA foreign_keys=ON');db.execute('PRAGMA secure_delete=ON');t=int(time.time())
                    db.execute('UPDATE deployment SET paused=1');db.execute('DELETE FROM enrollment');db.execute('UPDATE devices SET revoked_at=COALESCE(revoked_at,?),refresh_hash=NULL,access_hash=NULL,access_expires_at=NULL', (t,));db.execute('DELETE FROM auth_flows');db.execute('DELETE FROM used_refresh_tokens');db.execute('DELETE FROM idempotency');db.execute('DELETE FROM entitlement_cache');db.execute('DELETE FROM vault');db.execute('UPDATE worker_lease SET generation=generation+1,expires_at=0');db.execute("UPDATE jobs SET state='uncertain',safe_error='RESTORE_UNCERTAIN',updated_at=? WHERE state='sending'",(t,));db.execute("UPDATE jobs SET state='cancelled',safe_error='RESTORE_REVIEW',updated_at=? WHERE state IN ('queued','leased','retry_wait')",(t,));db.execute("UPDATE schedules SET state='paused',version=version+1 WHERE state='active'");db.execute('UPDATE groups SET enabled=0');db.execute('INSERT INTO audit_logs VALUES(?,?,?,?,?)',(os.urandom(16).hex(),'owner','staging_restore',deployment,t))
                db.execute('VACUUM')
            finally:db.close()
            checked_db(dbpath,deployment)
            if out.exists():raise FileExistsError(out)
            stage.rename(out)

def main():
    p=argparse.ArgumentParser(description=__doc__);s=p.add_subparsers(dest='action',required=True);g=s.add_parser('keygen');g.add_argument('output');b=s.add_parser('backup');b.add_argument('database');b.add_argument('media_root');b.add_argument('output');r=s.add_parser('restore');r.add_argument('archive');r.add_argument('output')
    for x in [b,r]:x.add_argument('--deployment',required=True);x.add_argument('--key',required=True)
    a=p.parse_args()
    if a.action=='keygen':write_private(a.output,os.urandom(32));return
    key=pathlib.Path(a.key).read_bytes()
    if a.action=='backup':backup(a.database,a.media_root,a.output,a.deployment,key)
    else:restore(a.archive,a.output,a.deployment,key)
if __name__=='__main__':main()

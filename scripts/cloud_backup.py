"""Read-only Cloudflare D1/R2 snapshot -> verified encrypted local archive.
Run on a private owner-controlled Linux backup host, not in the Android app.
D1 exports can temporarily block queries; maintenance window required.
"""
import argparse
import hashlib
import json
import os
import pathlib
import re
import sqlite3
import tempfile
import time
import urllib.parse
import urllib.request
import uuid
import fcntl

from backup_restore import MAX, SCHEMA, checked_db, media_entries, schema_version, write_private
from verified_backup import private_directory, read_key, verified_backup

ROOT = pathlib.Path(__file__).resolve().parents[1]
API = 'https://api.cloudflare.com/client/v4/accounts/'
MAX_SQL = 64 * 1024 * 1024
MAX_MEDIA_OBJECTS = 500


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


class Transport:
    """Do not forward authorization to signed download URLs or redirects."""
    def __init__(self):
        self.opener = urllib.request.build_opener(urllib.request.ProxyHandler({}), NoRedirect())

    def fetch(self, url, *, token=None, body=None, limit):
        p = urllib.parse.urlsplit(url)
        if p.scheme != 'https' or not p.hostname or p.username or p.password or p.port not in (None, 443) or p.fragment:
            raise ValueError('HTTPS endpoint required')
        if token is not None and p.hostname != 'api.cloudflare.com':
            raise ValueError('Token destination not authorized')
        headers = {'Accept-Encoding': 'identity'}
        if token is not None:
            headers['Authorization'] = 'Bearer ' + token
        data = None
        if body is not None:
            headers['Content-Type'] = 'application/json'
            data = json.dumps(body).encode()
        req = urllib.request.Request(url, data=data, headers=headers)
        with self.opener.open(req, timeout=30) as response:
            if response.status != 200:
                raise ValueError('Unexpected HTTP status')
            size = response.headers.get('Content-Length')
            if size is not None and (int(size) < 0 or int(size) > limit):
                raise ValueError('Response exceeds limit')
            result = response.read(limit + 1)
            if len(result) > limit or (size is not None and len(result) != int(size)):
                raise ValueError('Response size mismatch')
            return result


def canonical_schema():
    """Build schema exclusively from checked-in migrations, not remote SQL."""
    with sqlite3.connect(':memory:') as db:
        for path in sorted((ROOT / 'migrations').glob('*.sql')):
            db.executescript(path.read_text())
        rows = db.execute("SELECT type,name,sql FROM sqlite_master WHERE sql IS NOT NULL AND name NOT LIKE 'sqlite_%' ORDER BY type,name").fetchall()
    tables = {name: sql for kind, name, sql in rows if kind == 'table'}
    extras = [sql for kind, name, sql in rows if kind in ('index', 'trigger', 'view')]
    return tables, extras


def import_data_only(dump, path):
    if not isinstance(dump, bytes) or not dump or len(dump) > MAX_SQL:
        raise ValueError('Invalid export size')
    if pathlib.Path(path).exists():
        raise ValueError('Destination already exists')
    tables, extras = canonical_schema()
    db = sqlite3.connect(path)
    try:
        db.execute('PRAGMA trusted_schema=OFF')
        db.execute('PRAGMA foreign_keys=OFF')
        db.execute('PRAGMA max_page_count=32768')
        db.setlimit(sqlite3.SQLITE_LIMIT_LENGTH, 16 * 1024 * 1024)
        db.setlimit(sqlite3.SQLITE_LIMIT_SQL_LENGTH, MAX_SQL)
        for sql in tables.values():
            db.execute(sql)
        # Remote input is data-only. No DDL, reads, file operations, updates, or arbitrary functions.
        def authorize(action, arg1, arg2, database, source):
            if source is not None:
                return sqlite3.SQLITE_DENY
            if action == sqlite3.SQLITE_INSERT and database == 'main' and arg1 in tables:
                return sqlite3.SQLITE_OK
            if action == sqlite3.SQLITE_TRANSACTION and arg1 in ('BEGIN', 'COMMIT', 'ROLLBACK'):
                return sqlite3.SQLITE_OK
            if action == sqlite3.SQLITE_PRAGMA and arg1 in ('foreign_keys', 'defer_foreign_keys') and str(arg2).lower() in ('on', 'off', 'true', 'false', '0', '1'):
                return sqlite3.SQLITE_OK
            return sqlite3.SQLITE_DENY
        db.set_authorizer(authorize)
        deadline = time.monotonic() + 90
        db.set_progress_handler(lambda: int(time.monotonic() > deadline), 10000)
        try:
            db.executescript(dump.decode('utf-8', errors='strict'))
            if db.in_transaction:
                raise ValueError('Incomplete SQL transaction')
        finally:
            db.set_authorizer(None)
        for sql in extras:
            db.execute(sql)
        db.commit()
        db.execute('PRAGMA foreign_keys=ON')
        if db.execute('PRAGMA integrity_check').fetchall() != [('ok',)] or db.execute('PRAGMA foreign_key_check').fetchone():
            raise ValueError('Inconsistent export')
    finally:
        db.close()


class Cloudflare:
    def __init__(self, account, database, bucket, d1_token, r2_token, download_host, transport=None):
        if not re.fullmatch(r'[0-9a-f]{32}', account):
            raise ValueError('Invalid account ID')
        if str(uuid.UUID(database)) != database:
            raise ValueError('Invalid D1 ID')
        if not re.fullmatch(r'[a-z0-9][a-z0-9-]{1,62}[a-z0-9]', bucket):
            raise ValueError('Invalid bucket')
        if not re.fullmatch(r'[a-z0-9](?:[a-z0-9.-]{1,251}[a-z0-9])?', download_host) or '.' not in download_host:
            raise ValueError('Explicit signed download hostname required')
        if not d1_token or not r2_token or any(not re.fullmatch(r'[A-Za-z0-9_-]{10,256}', t) for t in (d1_token,r2_token)):
            raise ValueError('Invalid API token configuration')
        self.base = API + account
        self.database, self.bucket = database, bucket
        self.d1_token, self.r2_token = d1_token, r2_token
        self.download_host = download_host
        self.transport = transport or Transport()

    def export(self, *, sleep=time.sleep, max_polls=60):
        tables, _ = canonical_schema()
        request = {'output_format': 'polling', 'dump_options': {'no_schema': True, 'tables': sorted(tables)}}
        bookmark = None
        for _ in range(max_polls):
            if bookmark is not None:
                request['current_bookmark'] = bookmark
            raw = self.transport.fetch(self.base + '/d1/database/' + self.database + '/export', token=self.d1_token, body=request, limit=1024*1024)
            envelope = json.loads(raw)
            if envelope.get('success') is not True:
                raise ValueError('D1 export API rejected request')
            result = envelope['result']
            if result.get('success') is False or result.get('status') == 'error':
                raise ValueError('D1 export failed')
            current = result.get('at_bookmark')
            if not isinstance(current,str) or not current or len(current)>4096 or (bookmark is not None and current != bookmark):
                raise ValueError('Invalid export bookmark')
            bookmark = current
            if result.get('status') == 'complete':
                url = result['result']['signed_url']
                p = urllib.parse.urlsplit(url)
                if p.scheme != 'https' or p.hostname != self.download_host or p.username or p.password or p.port not in (None,443) or p.fragment:
                    raise ValueError('Unexpected signed download origin')
                # Signed URL never receives API tokens.
                return self.transport.fetch(url, limit=MAX_SQL)
            if result.get('status') not in (None, 'pending', 'running', 'in_progress'):
                raise ValueError('Unknown export state')
            sleep(2)
        raise TimeoutError('D1 export polling exhausted')

    def object(self, name, size):
        return self.transport.fetch(self.base + '/r2/buckets/' + self.bucket + '/objects/' + urllib.parse.quote(name, safe='/'), token=self.r2_token, limit=size)


def run_cloud_backup(client, destination, deployment, key, *, sleep=time.sleep, require_paused=False):
    if not re.fullmatch(r'[a-z][a-z0-9-]{2,30}', deployment):
        raise ValueError('Invalid deployment')
    root = private_directory(destination)
    # Cover export + object download + verified publication; no concurrent cloud snapshots.
    fd = os.open(root / '.cloud-export.lock', os.O_CREAT | os.O_RDWR | os.O_NOFOLLOW | os.O_NONBLOCK, 0o600)
    try:
        import stat
        st=os.fstat(fd)
        if not stat.S_ISREG(st.st_mode) or st.st_mode & 0o077 or st.st_uid != os.getuid():
            raise ValueError('Invalid cloud backup lock')
        fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
        with tempfile.TemporaryDirectory(prefix='.cloud-export-', dir=root) as work:
            stage = pathlib.Path(work)
            db = stage/'database.sqlite'
            import_data_only(client.export(sleep=sleep), db)
            rows = checked_db(db, deployment)
            if require_paused:
                with sqlite3.connect(db) as conn:
                    if conn.execute('SELECT id,paused FROM deployment').fetchall()!=[(deployment,1)]:
                        raise ValueError('Export did not capture a paused deployment')
            if schema_version(db) != SCHEMA:
                raise ValueError('Schema mismatch')
            entries = list(media_entries(rows, deployment))
            if len(entries)>MAX_MEDIA_OBJECTS or db.stat().st_size+sum(size for _,_,size in entries)>MAX:
                raise ValueError('Snapshot exceeds backup limits')
            media = stage/'objects'; media.mkdir(mode=0o700)
            for name, sha, size in entries:
                data = client.object(name,size)
                if len(data)!=size or hashlib.sha256(data).hexdigest()!=sha:
                    raise ValueError('R2 object mismatch; retry during maintenance window')
                path = media/name; path.parent.mkdir(mode=0o700, parents=True, exist_ok=True)
                write_private(path,data)
            return verified_backup(db, media, root, deployment, key, export_source='cloudflare-d1-r2')
    finally:
        os.close(fd)


def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('--destination', required=True);p.add_argument('--deployment', required=True);p.add_argument('--key', required=True)
    p.add_argument('--maintenance-window-confirmed', action='store_true', required=True)
    a=p.parse_args()
    try:
        e=os.environ
        client=Cloudflare(e['CF_BACKUP_ACCOUNT_ID'], e['CF_BACKUP_DATABASE_ID'], e['CF_BACKUP_BUCKET'], e['CF_BACKUP_D1_TOKEN'], e['CF_BACKUP_R2_TOKEN'], e['CF_BACKUP_DOWNLOAD_HOST'])
        print(json.dumps(run_cloud_backup(client,a.destination,a.deployment,read_key(a.key)),sort_keys=True))
    except Exception:
        raise SystemExit('Cloud backup failed; inspect maintenance window, private configuration, export schema, permissions and object integrity. No raw provider response is logged.') from None


if __name__=='__main__':main()

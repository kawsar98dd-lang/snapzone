import copy, hashlib, json, pathlib, sqlite3, sys, tempfile, unittest, uuid
ROOT=pathlib.Path(__file__).resolve().parents[1];sys.path.insert(0,str(ROOT/'scripts'))
from cloud_backup import Cloudflare, import_data_only, run_cloud_backup, canonical_schema, Transport
from audit_backup import audit_backup
from backup_restore import restore

class FakeTransport:
    def __init__(self, dump, media):self.dump=dump;self.media=media;self.calls=[];self.bad_url=False;self.bad_bookmark=False;self.error=False
    def fetch(self,url,**kwargs):
        self.calls.append((url,copy.deepcopy(kwargs)))
        if url.endswith('/export'):
            if self.error:return b'{"success":false}'
            current=kwargs['body'].get('current_bookmark')
            data={'at_bookmark':'bookmark-a' if not self.bad_bookmark or current is None else 'bookmark-b'}
            if current is not None:data.update(status='complete',result={'signed_url':'https://evil.example/a' if self.bad_url else 'https://download.example/a?signature=test'})
            return json.dumps({'success':True,'result':data}).encode()
        if url.startswith('https://download.example/'):return self.dump
        if '/objects/' in url:return self.media
        raise AssertionError('Unexpected URL')

class CloudBackupTests(unittest.TestCase):
    def setUp(self):
        self.temp=tempfile.TemporaryDirectory();self.addCleanup(self.temp.cleanup);self.p=pathlib.Path(self.temp.name)
        self.key='customer-a/media/'+str(uuid.uuid4());self.media=b'local-fixture'
        self.dump=("BEGIN TRANSACTION; INSERT INTO deployment VALUES('customer-a','personal',0,1);"+
          "INSERT INTO devices(id,refresh_hash,access_hash,created_at) VALUES('d','refresh-hash','access-hash',1);"+
          "INSERT INTO used_refresh_tokens VALUES('old-hash','d',1); INSERT INTO idempotency VALUES('scope','key','hash','{}',123);"+
          "INSERT INTO posts(id,body,created_at) VALUES('p','saved',1);"+
          f"INSERT INTO media(id,object_key,sha256,size_bytes,mime,state,created_at) VALUES('m','{self.key}','{hashlib.sha256(self.media).hexdigest()}',{len(self.media)},'image/png','ready',1); COMMIT;").encode()
        self.transport=FakeTransport(self.dump,self.media)
        self.client=Cloudflare('a'*32,'12345678-1234-1234-1234-123456789abc','test-bucket','test-D1-token','test-R2-token','download.example',self.transport)
    def run_backup(self):return run_cloud_backup(self.client,self.p/'backups','customer-a',b'k'*32,sleep=lambda _:None)
    def test_roundtrip_cloud_snapshot_and_read_only_audit(self):
        r=self.run_backup();self.assertEqual(r['export_source'],'cloudflare-d1-r2');self.assertTrue(r['verified_restore']);self.assertFalse(r['cloud_export_verified'])
        calls=self.transport.calls;self.assertEqual(len(calls),4);self.assertTrue(calls[0][1]['body']['dump_options']['no_schema']);self.assertEqual(set(calls[0][1]['body']['dump_options']['tables']),set(canonical_schema()[0]));self.assertEqual(calls[1][1]['body']['current_bookmark'],'bookmark-a');self.assertNotIn('token',calls[2][1]);self.assertEqual(calls[3][1]['token'],'test-R2-token');self.assertTrue(calls[3][0].endswith(self.key));
        audit=audit_backup(self.p/'backups',r['backup_id'],'customer-a',b'k'*32);self.assertTrue(audit['verified_restore']);self.assertEqual(audit['sha256'],r['sha256'])
        out=self.p/'restored';restore(self.p/'backups'/r['backup_id']/'archive.napbackup',out,'customer-a',b'k'*32)
        with sqlite3.connect(out/'database.sqlite') as db:
            self.assertEqual(db.execute('SELECT body FROM posts').fetchone(),('saved',));self.assertEqual(db.execute('SELECT refresh_hash,access_hash FROM devices').fetchone(),(None,None));self.assertEqual(db.execute('SELECT count(*) FROM used_refresh_tokens').fetchone(),(0,));self.assertEqual(db.execute('SELECT count(*) FROM idempotency').fetchone(),(0,))
        self.assertEqual((out/'objects'/self.key).read_bytes(),self.media)
    def test_wrong_r2_checksum_never_publishes(self):
        self.transport.media=b'!'*len(self.media)
        with self.assertRaises(ValueError):self.run_backup()
        self.assertFalse(list((self.p/'backups').glob('backup-*')))
    def test_signed_url_origin_and_bookmark_rejected(self):
        self.transport.bad_url=True
        with self.assertRaises(ValueError):self.client.export(sleep=lambda _:None)
        self.assertEqual(len(self.transport.calls),2)
        self.transport.bad_url=False;self.transport.bad_bookmark=True
        with self.assertRaises(ValueError):self.client.export(sleep=lambda _:None)
    def test_export_error_and_poll_bound(self):
        self.transport.error=True
        with self.assertRaises(ValueError):self.client.export(sleep=lambda _:None)
        self.transport.error=False
        with self.assertRaises(TimeoutError):self.client.export(sleep=lambda _:None,max_polls=1)
    def test_sql_rejects_schema_mutation_attach_and_reads(self):
        for i,sql in enumerate([b'CREATE TABLE rogue(x);',b'ATTACH DATABASE ":memory:" AS other;',b'DELETE FROM deployment;',b'SELECT 1;',b'INSERT INTO deployment SELECT * FROM deployment;',b'PRAGMA writable_schema=ON;',b'INSERT INTO deployment VALUES(randomblob(1),"personal",0,1);']):
            with self.subTest(sql=sql),self.assertRaises(sqlite3.DatabaseError):import_data_only(sql,self.p/f'x{i}')
    def test_foreign_key_validation_rejects_missing_parent(self):
        with self.assertRaises(ValueError):import_data_only(b"INSERT INTO templates(id,name,post_id,created_at) VALUES('t','t','missing',1);",self.p/'bad')
    def test_wrong_deployment_rejected(self):
        with self.assertRaises(ValueError):run_cloud_backup(self.client,self.p/'backups','different-owner',b'k'*32,sleep=lambda _:None)
    def test_audit_detects_tampered_receipt_and_wrong_key(self):
        r=self.run_backup();root=self.p/'backups'
        with self.assertRaises(Exception):audit_backup(root,r['backup_id'],'customer-a',b'z'*32)
        receipt=root/r['backup_id']/'receipt.json';data=json.loads(receipt.read_text());data['sha256']='0'*64;receipt.write_text(json.dumps(data))
        with self.assertRaises(ValueError):audit_backup(root,r['backup_id'],'customer-a',b'k'*32)
    def test_transport_rejects_http_and_cross_origin_tokens_before_network(self):
        t=Transport()
        with self.assertRaises(ValueError):t.fetch('http://api.cloudflare.com/test',token='secret',limit=4)
        with self.assertRaises(ValueError):t.fetch('https://evil.example/test',token='secret',limit=4)
    def test_incomplete_sql_transaction(self):
        with self.assertRaises(ValueError):import_data_only(b"BEGIN; INSERT INTO deployment VALUES('customer-a','personal',0,1);",self.p/'bad')

if __name__=='__main__':unittest.main()

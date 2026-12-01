import base64,hashlib,json,pathlib,sqlite3,sys,tempfile,time,unittest,uuid
from cryptography.exceptions import InvalidTag
from cryptography.hazmat.primitives import hashes,serialization
from cryptography.hazmat.primitives.asymmetric import ec,utils
ROOT=pathlib.Path(__file__).resolve().parents[1];sys.path.insert(0,str(ROOT/'scripts'))
from license_admin import Ledger,generate_key,load_key
from backup_restore import backup,restore
class CommercialBackupTests(unittest.TestCase):
    def setUp(self):self.tmp=tempfile.TemporaryDirectory();self.addCleanup(self.tmp.cleanup);self.p=pathlib.Path(self.tmp.name)
    def test_ledger_renewal_duplicate_cross_customer(self):
        l=Ledger(self.p/'ledger');self.addCleanup(l.close);l.register('customer-a','monthly');l.register('customer-b','monthly');self.assertEqual(l.credit('customer-a','test','ref1',5000,30,now=100),100+30*86400)
        with self.assertRaises(sqlite3.IntegrityError):l.credit('customer-b','test','ref1',5000,30,now=100)
        self.assertEqual(l.credit('customer-a','test','ref2',5000,30,now=200),100+60*86400);self.assertEqual(l.db.execute('SELECT expires FROM customers WHERE id=?',('customer-b',)).fetchone()[0],0)
    def test_signing_key_and_token_and_revocation(self):
        p=self.p/'key.pem';pw=b'a-long-test-password';public=generate_key(p,pw);k=load_key(p,pw);l=Ledger(self.p/'ledger');self.addCleanup(l.close);l.register('customer-a','monthly')
        with self.assertRaises(ValueError):l.issue('customer-a',k,now=100)
        l.credit('customer-a','test','r',1,1,now=100);raw=l.issue('customer-a',k,now=200);payload,sig=raw.split('.');decode=lambda x:base64.urlsafe_b64decode(x+'='*((-len(x))%4));d=json.loads(decode(payload));self.assertEqual(d['expires_at'],86500);self.assertEqual(d['version'],1);s=decode(sig);serialization.load_der_public_key(decode(public)).verify(utils.encode_dss_signature(int.from_bytes(s[:32],'big'),int.from_bytes(s[32:],'big')),payload.encode(),ec.ECDSA(hashes.SHA256()));self.assertEqual(l.revoke('customer-a'),2)
        with self.assertRaises(ValueError):l.issue('customer-a',k,now=201)
        with self.assertRaises(FileExistsError):generate_key(p,pw)
    def fixture(self,version=9):
        dbpath=self.p/'source.sqlite';db=sqlite3.connect(dbpath)
        for f in sorted((ROOT/'migrations').glob('*.sql'))[:version]:db.executescript(f.read_text())
        db.execute("INSERT INTO deployment VALUES('customer-a','personal',0,1)");db.execute("INSERT INTO accounts(id,status,created_at) VALUES('a','mock',1)");db.execute("INSERT INTO groups(id,account_id,peer_type,peer_id,title,permission,enabled,synced_at) VALUES('g','a','channel','-1001','Demo','allowed',1,1)");db.execute("INSERT INTO posts(id,body,created_at) VALUES('p','preserved',1)");db.execute("INSERT INTO devices(id,refresh_hash,created_at) VALUES('d','hash',1)");db.execute("INSERT INTO schedules(id,post_id,rule_json,timezone,next_due,state) VALUES('s','p','{}','Asia/Dhaka',123,'active')");db.execute("INSERT INTO jobs(id,post_id,account_id,group_id,occurrence_at,due_at,state,idempotency_key,updated_at) VALUES('j','p','a','g',1,1,'sending','k',1)")
        key='customer-a/media/'+str(uuid.uuid4());data=b'test-media';obj=self.p/'media'/key;obj.parent.mkdir(parents=True);obj.write_bytes(data);db.execute("INSERT INTO media(id,object_key,sha256,size_bytes,mime,state,created_at) VALUES(?,?,?,?,?,'ready',1)",('m',key,hashlib.sha256(data).hexdigest(),len(data),'image/png'));db.commit();db.close();return dbpath,obj,key
    def test_encrypted_roundtrip_staging_disabled(self):
        db,obj,key=self.fixture();archive=self.p/'backup';out=self.p/'restored';k=b'x'*32;backup(db,self.p/'media',archive,'customer-a',k);self.assertNotIn(b'preserved',archive.read_bytes());restore(archive,out,'customer-a',k);d=sqlite3.connect(out/'database.sqlite');self.addCleanup(d.close);self.assertEqual(d.execute('SELECT body FROM posts').fetchone()[0],'preserved');self.assertEqual(d.execute('SELECT paused FROM deployment').fetchone()[0],1);self.assertEqual(d.execute('SELECT state FROM jobs').fetchone()[0],'uncertain');self.assertEqual(d.execute('SELECT state FROM schedules').fetchone()[0],'paused');self.assertEqual(d.execute('SELECT enabled FROM groups').fetchone()[0],0);self.assertIsNotNone(d.execute('SELECT revoked_at FROM devices').fetchone()[0]);self.assertEqual((out/'objects'/key).read_bytes(),obj.read_bytes());original=sqlite3.connect(db);self.addCleanup(original.close);self.assertEqual(original.execute('SELECT paused FROM deployment').fetchone()[0],0)
        with self.assertRaises(ValueError):restore(archive,out,'customer-a',k)
    def test_wrong_key_tamper_wrong_deployment_and_media_mismatch(self):
        db,obj,key=self.fixture();archive=self.p/'backup';k=b'x'*32;backup(db,self.p/'media',archive,'customer-a',k)
        with self.assertRaises(InvalidTag):restore(archive,self.p/'wrong','customer-a',b'y'*32)
        with self.assertRaises(ValueError):restore(archive,self.p/'wrong','customer-b',k)
        b=bytearray(archive.read_bytes());b[-1]^=1;archive.write_bytes(b)
        with self.assertRaises(InvalidTag):restore(archive,self.p/'wrong','customer-a',k)
        self.assertFalse((self.p/'wrong').exists());obj.write_bytes(b'evil-media')
        with self.assertRaises(ValueError):backup(db,self.p/'media',self.p/'bad','customer-a',k)

    def test_previous_schema_backup_upgrades_to_guarded_paused_staging(self):
        db,obj,key=self.fixture(version=7);archive=self.p/'backup';out=self.p/'restored';k=b'x'*32
        backup(db,self.p/'media',archive,'customer-a',k);restore(archive,out,'customer-a',k)
        with sqlite3.connect(out/'database.sqlite') as d:
            self.assertEqual(d.execute('SELECT paused FROM deployment').fetchone(),(1,))
            self.assertEqual(d.execute('SELECT body FROM posts').fetchone(),('preserved',))
            self.assertIsNotNone(d.execute("SELECT name FROM sqlite_master WHERE name='deployment_single_insert'").fetchone())
            with self.assertRaises(sqlite3.IntegrityError):d.execute("INSERT INTO deployment VALUES('another','personal',0,1)")

    def test_schema8_backup_upgrade_to_schema9(self):
        db,obj,key=self.fixture(version=8);archive=self.p/'backup';out=self.p/'restored';k=b'x'*32
        backup(db,self.p/'media',archive,'customer-a',k);restore(archive,out,'customer-a',k)
        with sqlite3.connect(out/'database.sqlite') as d:
            self.assertEqual(d.execute('SELECT count(*) FROM auth_throttle').fetchone(),(0,))
            self.assertEqual(d.execute('SELECT paused FROM deployment').fetchone(),(1,))
            self.assertEqual(d.execute('SELECT body FROM posts').fetchone(),('preserved',))

    def test_schema10_restore_disables_pilot_groups(self):
        db,obj,key=self.fixture(version=10);archive=self.p/'backup';out=self.p/'restored';k=b'x'*32
        with sqlite3.connect(db) as d:
            d.execute("INSERT INTO accounts(id,telegram_user_id,status,created_at) VALUES('pilot','bot:123456','bot',1)")
            d.execute("INSERT INTO groups(id,account_id,peer_type,peer_id,title,permission,enabled,synced_at) VALUES('pilot-group','pilot','channel','-1001234567890','fixture','allowed',1,1)")
        backup(db,self.p/'media',archive,'customer-a',k);restore(archive,out,'customer-a',k)
        with sqlite3.connect(out/'database.sqlite') as d:
            self.assertEqual(d.execute("SELECT enabled FROM groups WHERE id='pilot-group'").fetchone(),(0,));self.assertEqual(d.execute('SELECT paused FROM deployment').fetchone(),(1,));self.assertIsNotNone(d.execute("SELECT name FROM sqlite_master WHERE name='pilot_attempt_cooldown'").fetchone());self.assertIsNotNone(d.execute("SELECT name FROM sqlite_master WHERE name='pilot_receipt_disable_target'").fetchone())

    def test_schema11_upgrade_and_schema12_receipt_roundtrip(self):
        from backup_restore import schema_version
        db,obj,key=self.fixture(version=11);archive=self.p/'old';out=self.p/'restored';k=b'x'*32
        backup(db,self.p/'media',archive,'customer-a',k);restore(archive,out,'customer-a',k);path=out/'database.sqlite';self.assertEqual(schema_version(path),14)
        with sqlite3.connect(path) as d:
            self.assertEqual(d.execute('SELECT body FROM posts').fetchone(),('preserved',));d.execute('UPDATE jobs SET delivery_message_ids=? WHERE id=?',('["42","43"]','j'))
        new=self.p/'new';backup(path,out/'objects',new,'customer-a',k);restore(new,self.p/'restored2','customer-a',k)
        with sqlite3.connect(self.p/'restored2'/'database.sqlite') as d:self.assertEqual(d.execute('SELECT delivery_message_ids FROM jobs').fetchone(),('["42","43"]',))

    def test_schema13_restore_discards_stale_personal_health(self):
        from backup_restore import schema_version
        db,obj,key=self.fixture(version=13);archive=self.p/'old';out=self.p/'restored';k=b'x'*32
        with sqlite3.connect(db) as d:
            d.execute("INSERT INTO owner_personal_status VALUES('customer-a',1,123,'verified','owned')")
        backup(db,self.p/'media',archive,'customer-a',k);restore(archive,out,'customer-a',k)
        path=out/'database.sqlite';self.assertEqual(schema_version(path),14)
        with sqlite3.connect(path) as d:
            self.assertEqual(d.execute('SELECT count(*) FROM owner_personal_status').fetchone(),(0,))
            self.assertEqual(d.execute('SELECT paused FROM deployment').fetchone(),(1,))
            self.assertEqual(d.execute('SELECT body FROM posts').fetchone(),('preserved',))

    def test_verified_backup_publishes_only_after_restore(self):
        from verified_backup import verified_backup
        db,obj,key=self.fixture(version=14);dest=self.p/'verified';k=b'x'*32
        r=verified_backup(db,self.p/'media',dest,'customer-a',k)
        folder=dest/r['backup_id'];archive=folder/'archive.napbackup'
        self.assertTrue(r['verified_restore']);self.assertFalse(r['cloud_export_verified']);self.assertEqual(r['restored_schema'],14)
        self.assertEqual(hashlib.sha256(archive.read_bytes()).hexdigest(),r['sha256']);self.assertEqual(json.loads((folder/'receipt.json').read_text())['sha256'],r['sha256'])
        self.assertEqual(folder.stat().st_mode&0o077,0);self.assertEqual(archive.stat().st_mode&0o077,0)
        obj.write_bytes(b'corrupt')
        with self.assertRaises(ValueError):verified_backup(db,self.p/'media',dest,'customer-a',k)
        self.assertEqual([x.name for x in dest.iterdir() if x.is_dir()],[r['backup_id']])

    def test_verified_backup_rejects_shared_destination_and_concurrent_run(self):
        import fcntl,os
        from verified_backup import verified_backup,read_key
        db,obj,key=self.fixture(version=14);dest=self.p/'shared';dest.mkdir(mode=0o755)
        with self.assertRaises(ValueError):verified_backup(db,self.p/'media',dest,'customer-a',b'x'*32)
        dest.chmod(0o700)
        with os.fdopen(os.open(dest/'.backup.lock',os.O_CREAT|os.O_RDWR,0o600),'wb') as f:
            fcntl.flock(f,fcntl.LOCK_EX|fcntl.LOCK_NB)
            with self.assertRaises(BlockingIOError):verified_backup(db,self.p/'media',dest,'customer-a',b'x'*32)
        keyfile=self.p/'key';keyfile.write_bytes(b'x'*32);keyfile.chmod(0o644)
        with self.assertRaises(ValueError):read_key(keyfile)
        keyfile.chmod(0o600);self.assertEqual(read_key(keyfile),b'x'*32)
        link=self.p/'link';link.symlink_to(keyfile)
        with self.assertRaises(OSError):read_key(link)

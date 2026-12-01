import pathlib, tempfile, unittest, sys, json, sqlite3
from unittest.mock import patch
ROOT=pathlib.Path(__file__).resolve().parents[1];sys.path.insert(0,str(ROOT/'scripts'))
from verified_backup import verified_backup
from replicate_backup import replicate
from backup_cycle import cycle
from test_cloud_backup import FakeTransport
from cloud_backup import Cloudflare

class ReplicaTests(unittest.TestCase):
    def setUp(self):
        t=tempfile.TemporaryDirectory();self.addCleanup(t.cleanup);self.p=pathlib.Path(t.name)
        self.source=self.p/'source';self.dest=self.p/'replica';self.dest.mkdir(mode=0o700);self.key=b'z'*32
        db=self.p/'db.sqlite'
        with sqlite3.connect(db) as c:
            for f in sorted((ROOT/'migrations').glob('*.sql')):c.executescript(f.read_text())
            c.execute("INSERT INTO deployment VALUES('owner-test','personal',0,1)")
        self.id=verified_backup(db,self.p/'media',self.source,'owner-test',self.key)['backup_id']
    def copy(self,**kwargs):return replicate(self.source,self.dest,self.id,'owner-test',self.key,require_distinct_device=False,**kwargs)
    def test_verified_copy_and_idempotence(self):
        result=self.copy();self.assertTrue(result['replicated']);self.assertFalse(result['already_present']);self.assertFalse(result['live_restore']);self.assertFalse(result['distinct_filesystem'])
        self.assertEqual((self.dest/self.id/'archive.napbackup').read_bytes(),(self.source/self.id/'archive.napbackup').read_bytes());self.assertTrue(self.copy()['already_present'])
    def test_reject_same_filesystem_default_and_overlap(self):
        with self.assertRaises(ValueError):replicate(self.source,self.dest,self.id,'owner-test',self.key)
        with self.assertRaises(ValueError):replicate(self.source,self.source,self.id,'owner-test',self.key,require_distinct_device=False)
    def test_missing_mount_not_created(self):
        self.dest.rmdir()
        with self.assertRaises(ValueError):self.copy()
        self.assertFalse(self.dest.exists())
    def test_corrupted_replica_never_overwritten(self):
        self.copy();p=self.dest/self.id/'archive.napbackup';p.write_bytes(b'corrupt')
        with self.assertRaises(Exception):self.copy()
        self.assertEqual(p.read_bytes(),b'corrupt')
    def test_tampered_source_rejected(self):
        (self.source/self.id/'archive.napbackup').write_bytes(b'corrupt')
        with self.assertRaises(Exception):self.copy()
        self.assertFalse((self.dest/self.id).exists())
    def test_replica_symlink_rejected(self):
        (self.dest/self.id).symlink_to(self.source/self.id,target_is_directory=True)
        with self.assertRaises(ValueError):self.copy()
    def client(self):
        t=FakeTransport(b"INSERT INTO deployment VALUES('owner-test','personal',1,1);",b'');return Cloudflare('a'*32,'12345678-1234-1234-1234-123456789abc','test-bucket','test-D1-token','test-R2-token','download.example',t)
    def test_combined_cycle(self):
        r=cycle(self.client(),self.source,self.dest,'owner-test',self.key,sleep=lambda _:None,require_distinct_device=False)
        self.assertTrue(r['cycle_complete']);self.assertTrue((self.dest/r['backup_id']).is_dir())
    def test_replication_failure_preserves_local(self):
        with patch('backup_cycle.replicate',side_effect=ValueError('fixture')):
            r=cycle(self.client(),self.source,self.dest,'owner-test',self.key,sleep=lambda _:None,require_distinct_device=False)
        self.assertFalse(r['cycle_complete']);self.assertTrue(r['local_verified']);self.assertTrue((self.source/r['backup_id']).is_dir());self.assertFalse((self.dest/r['backup_id']).exists())
    def test_mount_failure_precedes_export(self):
        c=self.client()
        with self.assertRaises(ValueError):cycle(c,self.source,self.dest,'owner-test',self.key)
        self.assertEqual(c.transport.calls,[])
    def test_cycle_rejects_running_snapshot(self):
        c=self.client();c.transport.dump=b"INSERT INTO deployment VALUES('owner-test','personal',0,1);"
        before=set(self.source.glob('backup-*'))
        with self.assertRaises(ValueError):cycle(c,self.source,self.dest,'owner-test',self.key,sleep=lambda _:None,require_distinct_device=False)
        self.assertEqual(set(self.source.glob('backup-*')),before)

"""Focused 0008 SQLite fixture tests; not full migration or live D1."""
import pathlib, sqlite3, tempfile, time, unittest, uuid, concurrent.futures
ROOT=pathlib.Path(__file__).parent
NOW=int(time.time())
uid=lambda:str(uuid.uuid4())
BASE='''CREATE TABLE commercial_project_customers(project_id TEXT,customer_id TEXT,license_id TEXT,PRIMARY KEY(project_id,customer_id,license_id));
CREATE TABLE commercial_devices(customer_id TEXT,license_id TEXT,device_id TEXT,key_fingerprint TEXT,revoked_at INTEGER,PRIMARY KEY(customer_id,license_id,device_id));
CREATE TABLE entitlements(project_id TEXT,customer_id TEXT,license_id TEXT,license_state TEXT,expires_at INTEGER,account_limit INTEGER,PRIMARY KEY(project_id,customer_id,license_id));
CREATE VIEW commercial_project_customer_summary AS SELECT * FROM entitlements;
CREATE TABLE commercial_project_slots(project_id TEXT,customer_id TEXT,license_id TEXT,device_id TEXT,slot_id TEXT,PRIMARY KEY(project_id,customer_id,license_id,slot_id));
CREATE TRIGGER fixture_slot_cap BEFORE INSERT ON commercial_project_slots WHEN (SELECT count(*) FROM commercial_project_slots s WHERE s.project_id=NEW.project_id AND s.customer_id=NEW.customer_id AND s.license_id=NEW.license_id)>=(SELECT account_limit FROM entitlements e WHERE e.project_id=NEW.project_id AND e.customer_id=NEW.customer_id AND e.license_id=NEW.license_id) BEGIN SELECT RAISE(ABORT,'cap'); END;
CREATE VIEW commercial_project_authorized_slots AS SELECT s.* FROM commercial_project_slots s JOIN entitlements e USING(project_id,customer_id,license_id) JOIN commercial_devices d USING(customer_id,license_id,device_id) WHERE e.license_state='active' AND e.expires_at>unixepoch() AND d.revoked_at IS NULL AND (SELECT count(*) FROM commercial_project_slots t WHERE t.project_id=s.project_id AND t.customer_id=s.customer_id AND t.license_id=s.license_id)<=e.account_limit;
CREATE TABLE commercial_v2_proof_receipts(sequence INTEGER PRIMARY KEY,issued_at INTEGER);'''
def connect(path):
 db=sqlite3.connect(path,timeout=10);db.execute('PRAGMA foreign_keys=ON');return db
def command(db,action,slot,p='one',c='c1',l='l1',d='d1',nonce=None,created=NOW):
 db.execute('INSERT INTO commercial_v2_slot_commands(project_id,customer_id,license_id,device_id,fingerprint,nonce,action,slot_id,created_at) VALUES(?,?,?,?,?,?,?,?,?)',(p,c,l,d,'f'*64,nonce or uuid.uuid4().hex+'a'*11,action,slot,created))
class Tests(unittest.TestCase):
 def setUp(self):
  self.tmp=tempfile.TemporaryDirectory();self.path=str(pathlib.Path(self.tmp.name)/'test.sqlite');self.db=connect(self.path)
  self.db.executescript(BASE);self.db.executescript((ROOT/'0008_project_slots.sql').read_text())
  for p,c,l,d in [('one','c1','l1','d1'),('two','c2','l2','d2')]:
   self.db.execute('INSERT INTO commercial_project_customers VALUES(?,?,?)',(p,c,l));self.db.execute('INSERT INTO commercial_devices VALUES(?,?,?,?,NULL)',(c,l,d,'f'*64));self.db.execute('INSERT INTO entitlements VALUES(?,?,?,?,?,5)',(p,c,l,'active',NOW+3600))
  self.db.commit();self.slot=uid()
 def tearDown(self):self.db.close();self.tmp.cleanup()
 def allocate(self):command(self.db,'allocate',self.slot)
 def release(self,p='one'):self.db.execute('INSERT INTO commercial_v2_slot_releases VALUES(?,?,?,?,?,?,?)',(uid(),p,'c1','l1','d1',self.slot,NOW))
 def test_allocate_and_check(self):self.allocate();command(self.db,'check',self.slot);self.assertEqual(self.db.execute('SELECT count(*) FROM commercial_project_slots').fetchone()[0],1)
 def test_wrong_project(self):
  with self.assertRaises(sqlite3.IntegrityError):command(self.db,'allocate',self.slot,p='two')
 def test_wrong_device(self):
  with self.assertRaises(sqlite3.IntegrityError):command(self.db,'allocate',self.slot,d='d2')
 def test_nonce_replay(self):
  n='a'*43;command(self.db,'allocate',self.slot,nonce=n)
  with self.assertRaises(sqlite3.IntegrityError):command(self.db,'check',self.slot,nonce=n)
 def test_pending_blocks_but_counts(self):
  self.allocate();command(self.db,'release-request',self.slot)
  with self.assertRaises(sqlite3.IntegrityError):command(self.db,'check',self.slot)
  self.assertEqual(self.db.execute('SELECT count(*) FROM commercial_project_slots').fetchone()[0],1)
 def test_release_and_no_reuse(self):
  self.allocate();self.release();self.assertEqual(self.db.execute('SELECT count(*) FROM commercial_project_slots').fetchone()[0],0)
  with self.assertRaises(sqlite3.IntegrityError):self.allocate()
 def test_wrong_release_project(self):
  self.allocate()
  with self.assertRaises(sqlite3.IntegrityError):self.release('two')
 def test_revoked_device(self):
  self.allocate();self.db.execute('UPDATE commercial_devices SET revoked_at=? WHERE device_id=?',(NOW,'d1'))
  with self.assertRaises(sqlite3.IntegrityError):command(self.db,'check',self.slot)
 def test_disabled_license(self):
  self.allocate();self.db.execute("UPDATE entitlements SET license_state='inactive' WHERE project_id='one'")
  with self.assertRaises(sqlite3.IntegrityError):command(self.db,'check',self.slot)
 def test_expiry(self):
  self.db.execute('UPDATE entitlements SET expires_at=?',(NOW,))
  with self.assertRaises(sqlite3.IntegrityError):self.allocate()
 def test_retention(self):
  self.allocate();command(self.db,'list','-',created=NOW-90000);self.db.execute("DELETE FROM commercial_v2_slot_commands WHERE action='list'")
  with self.assertRaises(sqlite3.IntegrityError):self.db.execute('DELETE FROM commercial_v2_slot_commands')
  self.db.execute('INSERT INTO commercial_v2_proof_receipts VALUES(1,?)',(NOW,))
  with self.assertRaises(sqlite3.IntegrityError):self.db.execute('DELETE FROM commercial_v2_proof_receipts')
 def test_concurrent_cap(self):
  def attempt(_):
   with connect(self.path) as db:
    try:command(db,'allocate',uid());db.commit();return True
    except sqlite3.IntegrityError:return False
  with concurrent.futures.ThreadPoolExecutor(max_workers=12) as ex:results=list(ex.map(attempt,range(12)))
  self.assertEqual(sum(results),5);self.assertEqual(self.db.execute('SELECT count(*) FROM commercial_project_slots').fetchone()[0],5)
  self.assertEqual(self.db.execute('SELECT count(*) FROM commercial_v2_slot_commands').fetchone()[0],5)
if __name__=='__main__':unittest.main(verbosity=2)

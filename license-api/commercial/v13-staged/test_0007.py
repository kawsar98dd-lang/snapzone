"""Focused 0007 checks using a minimal baseline fixture, not full migration regression."""
import pathlib, sqlite3, unittest, uuid
uid=lambda: str(uuid.uuid4())
ROOT=pathlib.Path(__file__).parent
class Tests(unittest.TestCase):
 def setUp(self):
  self.db=sqlite3.connect(':memory:'); self.db.execute('PRAGMA foreign_keys=ON')
  self.db.executescript('''CREATE TABLE commercial_projects(project_id TEXT PRIMARY KEY,status TEXT,created_at INTEGER); CREATE TABLE commercial_licenses(customer_id TEXT PRIMARY KEY,license_id TEXT,revision INTEGER,account_limit INTEGER,feature_mask INTEGER,expires_at INTEGER,state TEXT); CREATE TABLE commercial_project_customers(project_id TEXT REFERENCES commercial_projects,customer_id TEXT,license_id TEXT,UNIQUE(project_id,customer_id,license_id)); CREATE TABLE commercial_devices(customer_id TEXT,license_id TEXT,device_id TEXT,key_fingerprint TEXT UNIQUE,enrolled_at INTEGER,revoked_at INTEGER,PRIMARY KEY(customer_id,license_id,device_id)); CREATE UNIQUE INDEX active_device ON commercial_devices(customer_id,license_id) WHERE revoked_at IS NULL; CREATE TABLE commercial_audit(customer_id TEXT,event_id TEXT,action TEXT,created_at INTEGER,PRIMARY KEY(customer_id,event_id)); CREATE VIEW commercial_project_customer_summary AS SELECT m.project_id,m.customer_id,m.license_id,l.revision,l.account_limit,l.feature_mask,l.expires_at,CASE WHEN p.status='active' THEN l.state ELSE 'inactive' END AS license_state FROM commercial_project_customers m JOIN commercial_projects p USING(project_id) JOIN commercial_licenses l USING(customer_id,license_id);''')
  self.db.executescript((ROOT/'0006_project_admin.sql').read_text())
  self.db.executescript((ROOT/'0007_project_activation.sql').read_text())
  for p,c,l in [('one','c1','l1'),('two','c2','l2')]:
   self.db.execute('INSERT INTO commercial_projects VALUES(?,?,?)',(p,'active',10)); self.db.execute('INSERT INTO commercial_licenses VALUES(?,?,1,5,31,1000,?)',(c,l,'active'));self.db.execute('INSERT INTO commercial_project_customers VALUES(?,?,?)',(p,c,l))
  self.r=uid(); self.d=uid()
 def tearDown(self): self.db.close()
 def grant(self,p='one',c='c1',l='l1',r=None,digest='a'*64,rev=1):
  r=r or self.r; self.db.execute('INSERT INTO commercial_v2_grants VALUES(?,?,?,?,?,?,10,100)',(r,p,c,l,digest,rev));return r
 def redeem(self,p='one',c='c1',l='l1',at=20):
  self.db.execute('INSERT INTO commercial_v2_redemptions VALUES(?,?,?,?,?,?,?,?,?)',(self.r,p,c,l,self.d,'b'*64,at,uid(),uid()))
 def proof(self,p='one',c='c1',l='l1',nonce='a'*43,purpose='renew',rev=1,limit=5):
  self.db.execute('INSERT INTO commercial_v2_proof_receipts(project_id,customer_id,license_id,device_id,fingerprint,nonce,purpose,revision,account_limit,feature_mask,issued_at,expires_at) VALUES(?,?,?,?,?,?,?,?,?,31,20,320)',(p,c,l,self.d,'b'*64,nonce,purpose,rev,limit))
 def test_grant_tracking_atomic(self):
  self.grant();self.assertEqual(self.db.execute('SELECT reference_id FROM commercial_project_activation_tracking').fetchone()[0],self.r);self.assertEqual(self.db.execute('SELECT action FROM commercial_audit').fetchone()[0],'activation_issued')
 def test_wrong_project_grant(self):
  with self.assertRaises(sqlite3.IntegrityError):self.grant(p='two')
 def test_duplicate_open_grant(self):
  self.grant()
  with self.assertRaises(sqlite3.IntegrityError):self.grant(r=uid(),digest='c'*64)
 def test_redemption_and_replay(self):
  self.grant();self.redeem();self.assertEqual(self.db.execute('SELECT redeemed_at FROM commercial_project_activation_tracking').fetchone()[0],20)
  with self.assertRaises(sqlite3.IntegrityError):self.redeem()
 def test_wrong_project_redeem(self):
  self.grant()
  with self.assertRaises(sqlite3.IntegrityError):self.redeem('two','c2','l2')
 def test_expired(self):
  self.grant()
  with self.assertRaises(sqlite3.IntegrityError):self.redeem(at=100)
 def test_revoked_grant(self):
  self.grant();self.db.execute('UPDATE commercial_project_activation_tracking SET revoked_at=15')
  with self.assertRaises(sqlite3.IntegrityError):self.redeem()
 def test_project_revision(self):
  self.grant();self.db.execute("UPDATE commercial_projects SET status='disabled' WHERE project_id='one'");self.db.execute("UPDATE commercial_projects SET status='active' WHERE project_id='one'")
  with self.assertRaises(sqlite3.IntegrityError):self.redeem()
  self.assertEqual(self.db.execute("SELECT revision FROM commercial_licenses WHERE customer_id='c2'").fetchone()[0],1)
 def test_nonce_replay_cross_purpose(self):
  self.grant();self.redeem();self.proof()
  with self.assertRaises(sqlite3.IntegrityError):self.proof(purpose='recover')
 def test_wrong_project_proof(self):
  self.grant();self.redeem()
  with self.assertRaises(sqlite3.IntegrityError):self.proof('two','c2','l2')
 def test_revoked_device(self):
  self.grant();self.redeem();self.db.execute('UPDATE commercial_devices SET revoked_at=21')
  with self.assertRaises(sqlite3.IntegrityError):self.proof()
 def test_package_mismatch(self):
  self.grant();self.redeem()
  with self.assertRaises(sqlite3.IntegrityError):self.proof(limit=30)
 def test_registration_audit(self):
  self.assertEqual(self.db.execute('SELECT count(*) FROM commercial_project_registration_audit').fetchone()[0],2)
  with self.assertRaises(sqlite3.IntegrityError):self.db.execute('DELETE FROM commercial_project_registration_audit')
if __name__=='__main__':unittest.main(verbosity=2)

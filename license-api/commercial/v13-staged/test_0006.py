"""V13.2 focused fixture tests. NOT full baseline migration regression."""
import sqlite3, pathlib, unittest, uuid
uid=lambda:str(uuid.uuid4())
class T(unittest.TestCase):
 def setUp(self):
  self.db=sqlite3.connect(':memory:'); self.db.execute('PRAGMA foreign_keys=ON')
  self.db.executescript('''CREATE TABLE commercial_projects(project_id TEXT PRIMARY KEY,status TEXT); CREATE TABLE commercial_project_customers(project_id TEXT REFERENCES commercial_projects,customer_id TEXT,license_id TEXT,UNIQUE(project_id,customer_id,license_id)); INSERT INTO commercial_projects VALUES('one','disabled'),('two','active'); INSERT INTO commercial_project_customers VALUES('one','c1','l1'),('two','c2','l2');''')
  self.db.executescript(pathlib.Path(__file__).with_name('0006_project_admin.sql').read_text())
 def tearDown(self): self.db.close()
 def status(self,old,new,p='one'):
  self.db.execute('INSERT INTO commercial_project_status_commands VALUES(?,?,?,?,?)',(uid(),p,old,new,10))
 def track(self,p='one',c='c1',l='l1',expiry=100):
  self.db.execute('INSERT INTO commercial_project_activation_tracking VALUES(?,?,?,?,?,?,NULL,NULL)',(uid(),p,c,l,10,expiry))
 def test_status(self):
  self.status('disabled','active'); self.assertEqual(self.db.execute("SELECT status FROM commercial_projects WHERE project_id='one'").fetchone()[0],'active')
 def test_stale(self):
  with self.assertRaises(sqlite3.IntegrityError): self.status('active','disabled')
 def test_receipt_immutable(self):
  self.status('disabled','active')
  with self.assertRaises(sqlite3.IntegrityError): self.db.execute('DELETE FROM commercial_project_status_commands')
 def test_other_project(self):
  self.status('disabled','active'); self.status('active','disabled'); self.assertEqual(self.db.execute("SELECT status FROM commercial_projects WHERE project_id='two'").fetchone()[0],'active')
 def test_tracking(self):
  self.track(); self.db.execute('UPDATE commercial_project_activation_tracking SET redeemed_at=20'); self.assertEqual(self.db.execute('SELECT redeemed_at FROM commercial_project_activation_tracking').fetchone()[0],20)
 def test_wrong_project(self):
  with self.assertRaises(sqlite3.IntegrityError): self.track('two')
 def test_expiry_limit(self):
  with self.assertRaises(sqlite3.IntegrityError): self.track(expiry=911)
 def test_redeem_after_expiry(self):
  self.track()
  with self.assertRaises(sqlite3.IntegrityError): self.db.execute('UPDATE commercial_project_activation_tracking SET redeemed_at=100')
 def test_tracking_immutable(self):
  self.track(); self.db.execute('UPDATE commercial_project_activation_tracking SET redeemed_at=20')
  with self.assertRaises(sqlite3.IntegrityError): self.db.execute('UPDATE commercial_project_activation_tracking SET redeemed_at=NULL')
 def test_tracking_no_delete(self):
  self.track()
  with self.assertRaises(sqlite3.IntegrityError): self.db.execute('DELETE FROM commercial_project_activation_tracking')
if __name__=='__main__':unittest.main(verbosity=2)

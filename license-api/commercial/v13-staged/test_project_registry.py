"""SQLite foundation tests; run with Python 3, never against production."""
import pathlib, sqlite3, unittest, uuid
ROOT = pathlib.Path(__file__).resolve().parent

def uid(): return str(uuid.uuid4())

class RegistryTests(unittest.TestCase):
    def setUp(self):
        self.db=sqlite3.connect(':memory:')
        self.db.execute('PRAGMA foreign_keys=ON')
        for path in sorted((ROOT.parent/'migrations').glob('000[1-4]_*.sql')):
            self.db.executescript(path.read_text())
        self.c,self.l,self.d=uid(),uid(),uid()
        self.db.execute("INSERT INTO commercial_customers VALUES (?,?,'active',1)",(self.c,'test'))
        self.db.execute("INSERT INTO commercial_licenses VALUES (?,?,5,31,'active',1,1,4102444800)",(self.c,self.l))
        self.db.execute("INSERT INTO commercial_devices VALUES (?,?,?, ?,1,NULL)",(self.c,self.l,self.d,'a'*64))
        self.db.executescript((ROOT/'0005_project_registry.sql').read_text())
        for p in ('one','two','unassigned'):
            self.db.execute("INSERT INTO commercial_projects VALUES (?,?,'active')",(p,p))
        for p in ('one','two'):
            self.db.execute("INSERT INTO commercial_project_assignments VALUES (?,?,?,'active')",(self.c,self.l,p))
    def tearDown(self): self.db.close()
    def add(self,p='one',device=None):
        self.db.execute('INSERT INTO commercial_global_slots VALUES (?,?,?,?,?)',(self.c,self.l,p,device or self.d,uid()))
    def allowed(self): return self.db.execute('SELECT count(*) FROM commercial_authorized_slots').fetchone()[0]
    def test_preserve_legacy(self):
        self.assertEqual(self.db.execute('SELECT account_limit,revision FROM commercial_licenses').fetchone(),(5,1))
    def test_global_limit(self):
        for i in range(5): self.add('one' if i%2 else 'two')
        with self.assertRaises(sqlite3.IntegrityError): self.add('two')
        self.assertEqual(self.allowed(),5)
    def test_unassigned(self):
        with self.assertRaises(sqlite3.IntegrityError): self.add('unassigned')
    def test_wrong_device(self):
        with self.assertRaises(sqlite3.IntegrityError): self.add(device=uid())
    def test_disable_project(self):
        self.add(); self.add('two')
        self.db.execute("UPDATE commercial_projects SET status='disabled' WHERE project_id='one'")
        self.assertEqual(self.allowed(),1)
        with self.assertRaises(sqlite3.IntegrityError): self.add()
    def test_downgrade(self):
        self.db.execute('UPDATE commercial_licenses SET account_limit=10, revision=2')
        for i in range(6): self.add()
        self.db.execute('UPDATE commercial_licenses SET account_limit=5, revision=3')
        self.assertEqual(self.allowed(),0)
        self.db.execute('DELETE FROM commercial_global_slots WHERE slot_id=(SELECT min(slot_id) FROM commercial_global_slots)')
        self.assertEqual(self.allowed(),5)
    def test_suspend_and_revoke(self):
        self.add(); self.db.execute("UPDATE commercial_customers SET status='suspended'")
        self.assertEqual(self.allowed(),0)
        self.db.execute("UPDATE commercial_customers SET status='active'")
        self.assertEqual(self.allowed(),1)
        self.db.execute("UPDATE commercial_licenses SET status='revoked', revision=2")
        self.assertEqual(self.allowed(),0)
    def test_device_revocation(self):
        self.add(); self.db.execute('UPDATE commercial_devices SET revoked_at=2')
        self.assertEqual(self.allowed(),0)
        with self.assertRaises(sqlite3.IntegrityError): self.add()
    def test_expiry(self):
        self.add(); self.db.execute('UPDATE commercial_licenses SET expires_at=2,revision=2')
        self.assertEqual(self.allowed(),0)
    def test_assignment_disable(self):
        self.add(); self.db.execute("UPDATE commercial_project_assignments SET status='disabled' WHERE project_id='one'")
        self.assertEqual(self.allowed(),0)
    def test_slot_immutable(self):
        self.add()
        with self.assertRaises(sqlite3.IntegrityError): self.db.execute("UPDATE commercial_global_slots SET project_id='two'")
if __name__=='__main__': unittest.main()

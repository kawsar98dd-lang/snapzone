"""Run against actual 0001–0004 in repository; in-memory SQLite, not live D1."""
import pathlib, sqlite3, unittest, uuid
ROOT=pathlib.Path(__file__).resolve().parent

def uid(): return str(uuid.uuid4())

class ProjectTests(unittest.TestCase):
    def setUp(self):
        self.db=sqlite3.connect(':memory:')
        self.db.execute('PRAGMA foreign_keys=ON')
        paths=sorted((ROOT.parent/'migrations').glob('000[1-4]_*.sql'))
        if len(paths)!=4: raise RuntimeError('Missing baseline migrations')
        for path in paths: self.db.executescript(path.read_text())
        self.db.executescript((ROOT/'0005_project_registry.sql').read_text())
        for p in ('one','two'):
            self.db.execute('INSERT INTO commercial_projects VALUES (?,?,?,?,?,?,?,?)',(p,p,p,'owner/'+p,'https://'+p+'.example','approved','active',1))
        self.a=self.create('one'); self.b=self.create('two')
    def tearDown(self): self.db.close()
    def create(self,p):
        c,l,d=uid(),uid(),uid()
        self.db.execute('INSERT INTO commercial_project_customer_commands VALUES (?,?,?,?,?,?,?,?,?,?)',(uid(),p,c,l,'customer',5,31,1,4102444800,uid()))
        self.db.execute('INSERT INTO commercial_devices VALUES (?,?,?,?,1,NULL)',(c,l,d,uuid.uuid4().hex*2))
        return c,l,d
    def add(self,p,ident): self.db.execute('INSERT INTO commercial_project_slots VALUES (?,?,?,?,?)',(p,*ident,uid()))
    def count(self,p): return self.db.execute('SELECT count(*) FROM commercial_project_authorized_slots WHERE project_id=?',(p,)).fetchone()[0]
    def test_independent_packages(self):
        for _ in range(5): self.add('one',self.a); self.add('two',self.b)
        self.assertEqual((self.count('one'),self.count('two')),(5,5))
        with self.assertRaises(sqlite3.IntegrityError): self.add('one',self.a)
    def test_wrong_project(self):
        with self.assertRaises(sqlite3.IntegrityError): self.add('two',self.a)
    def test_wrong_device(self):
        with self.assertRaises(sqlite3.IntegrityError): self.add('one',(*self.a[:2],self.b[2]))
    def test_membership_immutable(self):
        with self.assertRaises(sqlite3.IntegrityError): self.db.execute("UPDATE commercial_project_customers SET project_id='two' WHERE project_id='one'")
        with self.assertRaises(sqlite3.IntegrityError): self.db.execute("DELETE FROM commercial_project_customers WHERE project_id='one'")
    def test_project_disable(self):
        self.add('one',self.a); self.add('two',self.b)
        self.db.execute("UPDATE commercial_projects SET status='disabled' WHERE project_id='one'")
        self.assertEqual((self.count('one'),self.count('two')),(0,1))
        with self.assertRaises(sqlite3.IntegrityError): self.add('one',self.a)
    def test_downgrade(self):
        self.db.execute('UPDATE commercial_licenses SET account_limit=10,revision=2 WHERE customer_id=?',(self.a[0],))
        for _ in range(6): self.add('one',self.a)
        self.db.execute('UPDATE commercial_licenses SET account_limit=5,revision=3 WHERE customer_id=?',(self.a[0],))
        self.add('two',self.b)
        self.assertEqual((self.count('one'),self.count('two')),(0,1))
    def test_revoke(self):
        self.add('one',self.a); self.add('two',self.b)
        self.db.execute("UPDATE commercial_licenses SET status='revoked',revision=2 WHERE customer_id=?",(self.a[0],))
        self.assertEqual((self.count('one'),self.count('two')),(0,1))
    def test_device_revocation(self):
        self.add('one',self.a); self.db.execute('UPDATE commercial_devices SET revoked_at=2 WHERE device_id=?',(self.a[2],))
        self.assertEqual(self.count('one'),0)
        with self.assertRaises(sqlite3.IntegrityError): self.add('one',self.a)
    def test_expiry(self):
        self.add('one',self.a); self.db.execute('UPDATE commercial_licenses SET expires_at=2,revision=2 WHERE customer_id=?',(self.a[0],))
        self.assertEqual(self.count('one'),0)
    def test_legacy_grant_unchanged(self):
        c,l=uid(),uid()
        self.db.execute("INSERT INTO commercial_customers VALUES (?,?,'active',1)",(c,'legacy'))
        self.db.execute("INSERT INTO commercial_licenses VALUES (?,?,5,31,'active',1,1,4102444800)",(c,l))
        self.db.execute('INSERT INTO commercial_activation_grants VALUES (?,?,?,?,?,?,?)',('a'*64,c,l,1,1,100,uid()))
        self.assertEqual(self.db.execute('SELECT count(*) FROM commercial_activation_codes WHERE customer_id=?',(c,)).fetchone()[0],1)
    def test_scoped_v1_grant_denied(self):
        c,l=uid(),uid()
        self.db.execute('INSERT INTO commercial_project_customer_commands VALUES (?,?,?,?,?,?,?,?,?,?)',(uid(),'one',c,l,'customer',5,31,1,4102444800,uid()))
        with self.assertRaisesRegex(sqlite3.IntegrityError,'project-scoped activation required'):
            self.db.execute('INSERT INTO commercial_activation_grants VALUES (?,?,?,?,?,?,?)',('b'*64,c,l,1,1,100,uid()))
    def test_scoped_v1_lease_denied(self):
        c,l,d=self.a
        fingerprint=self.db.execute('SELECT key_fingerprint FROM commercial_devices WHERE device_id=?',(d,)).fetchone()[0]
        with self.assertRaisesRegex(sqlite3.IntegrityError,'project-scoped lease required'):
            self.db.execute('INSERT INTO commercial_lease_issuances(customer_id,license_id,device_id,nonce,fingerprint,account_limit,feature_mask,entitlement_revision,issued_at,expires_at) VALUES (?,?,?,?,?,5,31,1,2,3)',(c,l,d,'a'*43,fingerprint))
    def test_missing_project_atomic(self):
        c,l=uid(),uid()
        with self.assertRaises(sqlite3.IntegrityError): self.db.execute('INSERT INTO commercial_project_customer_commands VALUES (?,?,?,?,?,?,?,?,?,?)',(uid(),'missing',c,l,'customer',5,31,1,4102444800,uid()))
        self.assertIsNone(self.db.execute('SELECT customer_id FROM commercial_customers WHERE customer_id=?',(c,)).fetchone())
if __name__=='__main__': unittest.main()

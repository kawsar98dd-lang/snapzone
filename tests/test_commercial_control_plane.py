"""Synthetic commercial schema regression; no Telegram credentials or traffic."""
import sqlite3
import unittest
import uuid
from pathlib import Path

SCHEMA = Path(__file__).resolve().parents[1] / "license-api/commercial/migrations/0001_control_plane.sql"
NOW = 1800000000


def uid():
    return str(uuid.uuid4())


class CommercialSchemaTests(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(":memory:")
        self.db.execute("PRAGMA foreign_keys=ON")
        self.db.executescript(SCHEMA.read_text())
        self.a = self.customer(5)
        self.b = self.customer(30)

    def tearDown(self):
        self.db.close()

    def customer(self, limit):
        c, l = uid(), uid()
        self.db.execute("INSERT INTO commercial_customers VALUES(?,?,?,?)", (c, "fixture", "active", NOW))
        self.db.execute("INSERT INTO commercial_licenses VALUES(?,?,?,?,?,?,?,?)", (c,l,limit,31,"active",1,NOW,NOW+86400))
        return c,l

    def device(self, tenant, fingerprint):
        d = uid()
        self.db.execute("INSERT INTO commercial_devices VALUES(?,?,?,?,?,NULL)", (*tenant,d,fingerprint,NOW))
        return d

    def code(self, tenant, digest):
        self.db.execute("INSERT INTO commercial_activation_codes VALUES(?,?,?,?,?,NULL,NULL)", (digest,*tenant,NOW,NOW+600))

    def test_100_customers_3000_slot_target(self):
        # Existing two fixtures include a 5-slot package; isolate this scenario.
        for _ in range(98):
            self.customer(30)
        self.assertEqual(self.db.execute("SELECT count(*) FROM commercial_customers").fetchone()[0],100)
        self.assertEqual(self.db.execute("SELECT sum(account_limit) FROM commercial_licenses").fetchone()[0],2975)
        self.db.execute("UPDATE commercial_licenses SET account_limit=30,revision=revision+1 WHERE customer_id=?", (self.a[0],))
        self.assertEqual(self.db.execute("SELECT sum(account_limit) FROM commercial_licenses").fetchone()[0],3000)

    def test_all_five_packages(self):
        for n in (5,10,15,20,30):
            c,l = self.customer(n)
            self.assertEqual(self.db.execute("SELECT account_limit FROM commercial_licenses WHERE customer_id=? AND license_id=?", (c,l)).fetchone()[0],n)

    def test_invalid_packages_and_feature_bits(self):
        for n in (0,1,6,29,31,100):
            with self.assertRaises(sqlite3.IntegrityError):
                self.db.execute("UPDATE commercial_licenses SET account_limit=?,revision=2 WHERE customer_id=?", (n,self.a[0]))
        with self.assertRaises(sqlite3.IntegrityError):
            self.db.execute("UPDATE commercial_licenses SET feature_mask=32,revision=2 WHERE customer_id=?", (self.a[0],))

    def test_cross_tenant_device_reference(self):
        with self.assertRaises(sqlite3.IntegrityError):
            self.device((self.a[0],self.b[1]),"a"*64)

    def test_cross_tenant_activation_reference(self):
        with self.assertRaises(sqlite3.IntegrityError):
            self.code((self.a[0],self.b[1]),"b"*64)

    def test_cross_tenant_consumed_device(self):
        d = self.device(self.b,"c"*64)
        self.code(self.a,"d"*64)
        with self.assertRaises(sqlite3.IntegrityError):
            self.db.execute("UPDATE commercial_activation_codes SET consumed_at=?,consumed_device_id=? WHERE code_digest=?", (NOW+1,d,"d"*64))

    def test_one_active_device_then_replacement(self):
        d = self.device(self.a,"a"*64)
        with self.assertRaises(sqlite3.IntegrityError):
            self.device(self.a,"b"*64)
        self.db.execute("UPDATE commercial_devices SET revoked_at=? WHERE customer_id=? AND license_id=? AND device_id=?", (NOW+1,*self.a,d))
        self.device(self.a,"b"*64)
        self.assertEqual(self.db.execute("SELECT count(*) FROM commercial_devices WHERE customer_id=? AND revoked_at IS NULL",(self.a[0],)).fetchone()[0],1)

    def test_activation_replay_guard(self):
        d = self.device(self.a,"a"*64)
        self.code(self.a,"b"*64)
        self.db.execute("UPDATE commercial_activation_codes SET consumed_at=?,consumed_device_id=? WHERE code_digest=?", (NOW+1,d,"b"*64))
        with self.assertRaises(sqlite3.IntegrityError):
            self.db.execute("UPDATE commercial_activation_codes SET consumed_at=NULL,consumed_device_id=NULL WHERE code_digest=?", ("b"*64,))
        with self.assertRaises(sqlite3.IntegrityError):
            self.code(self.b,"b"*64)

    def test_expired_activation_rejected(self):
        d = self.device(self.a,"a"*64)
        self.code(self.a,"b"*64)
        with self.assertRaises(sqlite3.IntegrityError):
            self.db.execute("UPDATE commercial_activation_codes SET consumed_at=?,consumed_device_id=? WHERE code_digest=?", (NOW+600,d,"b"*64))

    def test_revision_guard_and_revocation(self):
        with self.assertRaises(sqlite3.IntegrityError):
            self.db.execute("UPDATE commercial_licenses SET account_limit=10 WHERE customer_id=?", (self.a[0],))
        self.db.execute("UPDATE commercial_licenses SET status='revoked',revision=2 WHERE customer_id=?", (self.a[0],))
        with self.assertRaises(sqlite3.IntegrityError):
            self.db.execute("UPDATE commercial_licenses SET status='active',revision=3 WHERE customer_id=?", (self.a[0],))

    def test_downgrade_preserves_device_and_other_tenant(self):
        self.device(self.b,"a"*64)
        self.db.execute("UPDATE commercial_licenses SET account_limit=10,revision=2 WHERE customer_id=?", (self.b[0],))
        self.assertEqual(self.db.execute("SELECT count(*) FROM commercial_devices WHERE customer_id=?", (self.b[0],)).fetchone()[0],1)
        self.assertEqual(self.db.execute("SELECT account_limit FROM commercial_licenses WHERE customer_id=?", (self.a[0],)).fetchone()[0],5)

    def test_only_tenant_scoped_query_returns_its_license(self):
        self.assertIsNone(self.db.execute("SELECT license_id FROM commercial_licenses WHERE customer_id=? AND license_id=?", (self.a[0],self.b[1])).fetchone())
        self.assertEqual(self.db.execute("SELECT license_id FROM commercial_licenses WHERE customer_id=? AND license_id=?", self.a).fetchone()[0],self.a[1])


if __name__ == "__main__":
    unittest.main()

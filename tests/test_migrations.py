import pathlib,sqlite3,unittest
ROOT=pathlib.Path(__file__).resolve().parents[1]
class MigrationTests(unittest.TestCase):
    def test_additive_upgrade(self):
        db=sqlite3.connect(':memory:')
        try:
            paths=sorted((ROOT/'migrations').glob('*.sql'))
            for p in paths[:3]: db.executescript(p.read_text())
            db.execute("INSERT INTO accounts(id,status,created_at) VALUES('a','mock',1)")
            db.execute("INSERT INTO posts(id,body,created_at) VALUES('p','preserved',1)")
            db.execute("INSERT INTO groups(id,account_id,peer_type,peer_id,title,permission,enabled,synced_at) VALUES('g','a','channel','-100123','Group','allowed',1,1)")
            db.commit()
            for p in paths[3:]:db.executescript(p.read_text())
            self.assertEqual(db.execute('SELECT body FROM posts').fetchone()[0],'preserved')
            self.assertEqual(db.execute('SELECT peer_id,enabled FROM groups').fetchone(),('-100123',1))
            self.assertEqual(db.execute('PRAGMA foreign_key_check').fetchall(),[])
        finally:db.close()

    def test_phase_three_preserves_existing_job_and_schedule(self):
        db=sqlite3.connect(':memory:')
        try:
            paths=sorted((ROOT/'migrations').glob('*.sql'))
            for p in paths[:5]:db.executescript(p.read_text())
            db.execute("INSERT INTO accounts(id,status,created_at) VALUES('a','mock',1)")
            db.execute("INSERT INTO groups(id,account_id,peer_type,peer_id,title,permission,enabled,synced_at) VALUES('g','a','channel','-100123','Group','allowed',1,1)")
            db.execute("INSERT INTO posts(id,body,created_at) VALUES('p','preserved',1)")
            db.execute("INSERT INTO schedules(id,post_id,rule_json,timezone,next_due,state) VALUES('s','p','{}','Asia/Dhaka',123,'active')")
            db.execute("INSERT INTO jobs(id,schedule_id,schedule_version,post_id,account_id,group_id,occurrence_at,due_at,state,idempotency_key,updated_at) VALUES('j','s',1,'p','a','g',123,123,'queued','k',1)")
            db.commit();db.executescript(paths[5].read_text())
            self.assertEqual(db.execute('SELECT state,idempotency_key FROM jobs').fetchone(),('queued','k'))
            self.assertEqual(db.execute('SELECT next_due FROM schedules').fetchone(),(123,))
            self.assertEqual(db.execute('PRAGMA foreign_key_check').fetchall(),[])
        finally:db.close()

    def test_phase_four_preserves_old_payment_and_audit(self):
        db=sqlite3.connect(':memory:')
        try:
            paths=sorted((ROOT/'migrations').glob('*.sql'))
            for p in paths[:6]:db.executescript(p.read_text())
            db.execute("INSERT INTO payment_requests VALUES('p','test','ref',500,1)");db.commit();db.executescript(paths[6].read_text())
            self.assertEqual(db.execute('SELECT reference,amount_minor,status FROM payment_requests').fetchone(),('ref',500,'pending'))
            db.execute("UPDATE payment_requests SET status='approved',reviewed_at=2,review_reason='test' WHERE id='p'")
            self.assertEqual(db.execute("SELECT action,target_id FROM audit_logs").fetchone(),('payment_approved','p'))
            with self.assertRaises(sqlite3.IntegrityError):db.execute("UPDATE payment_requests SET status='rejected' WHERE id='p'")
            self.assertEqual(db.execute('PRAGMA foreign_key_check').fetchall(),[])
        finally:db.close()

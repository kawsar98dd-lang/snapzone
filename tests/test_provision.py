import sys,os,unittest,sqlite3,pathlib
sys.path.insert(0,os.path.join(os.path.dirname(__file__),'../scripts'))
from generate_deployment import generate,worker_profile,bootstrap_sql
class ProvisionTests(unittest.TestCase):
    def test_deterministic_safe_config(self):
        d='00000000-0000-0000-0000-000000000001'; a=generate('personal-test',d);self.assertEqual(a,generate('personal-test',d));self.assertEqual(a['vars']['DEV_MOCK'],'false');self.assertNotIn('r2_buckets',a)
    def test_bad_inputs(self):
        for slug,db in [('../escape','00000000-0000-0000-0000-000000000001'),('personal-test','bad')]:
            with self.assertRaises(ValueError):generate(slug,db)

    def test_worker_profile_is_not_verified(self):
        p=worker_profile(768);self.assertEqual(p["ram_mib"],768);self.assertFalse(p["verified"]);self.assertFalse(p["dev_mock"])
        with self.assertRaises(ValueError):worker_profile(128)

    def test_bootstrap_is_paused_idempotent_and_rejects_other_deployment(self):
        with sqlite3.connect(':memory:') as db:
            for p in sorted((pathlib.Path(__file__).resolve().parents[1]/'migrations').glob('*.sql')):db.executescript(p.read_text())
            sql=bootstrap_sql('personal-test');db.executescript(sql);db.executescript(sql)
            self.assertEqual(db.execute('SELECT id,mode,paused FROM deployment').fetchall(),[('personal-test','personal',1)])
            with self.assertRaises(sqlite3.IntegrityError):db.executescript(bootstrap_sql('another-test'))
            db.execute('UPDATE deployment SET paused=0');db.executescript(sql)
            self.assertEqual(db.execute('SELECT paused FROM deployment').fetchone(),(0,))

    def test_pilot_config_public_ids_only(self):
        d='00000000-0000-0000-0000-000000000001';a=generate('pilot-test',d,bot_id='123456',chat_id='-1001234567890');self.assertEqual(a['vars']['LIVE_BOT_PILOT'],'true');self.assertEqual(a['vars']['DEV_MOCK'],'false');self.assertNotIn('TELEGRAM_BOT_TOKEN',a['vars'])
        with self.assertRaises(ValueError):generate('pilot-test',d,bot_id='123456')
        with self.assertRaises(ValueError):generate('pilot-test',d,bot_id='123456',chat_id='@channel')

    def test_media_opt_in_requires_pinned_channel_and_bucket(self):
        d='00000000-0000-0000-0000-000000000001';args=dict(bot_id='123456',chat_id='-1001234567890')
        self.assertEqual(generate('pilot-test',d,**args)['vars']['LIVE_BOT_MEDIA'],'false')
        with self.assertRaises(ValueError):generate('pilot-test',d,media=True,**args)
        self.assertEqual(generate('pilot-test',d,bucket='private-pilot',media=True,**args)['vars']['LIVE_BOT_MEDIA'],'true')

    def test_owner_pilot_requires_both_ids_and_excludes_bot(self):
        d='00000000-0000-0000-0000-000000000001';a=generate('owner-test',d,owner_user='123456',owner_chat='-1001234567890');self.assertEqual(a['vars']['OWNER_PERSONAL_DELIVERY'],'true');self.assertEqual(a['vars']['LIVE_BOT_PILOT'],'false');self.assertNotIn('OWNER_VAULT_KEY',a['vars'])
        with self.assertRaises(ValueError):generate('owner-test',d,owner_user='123456')
        with self.assertRaises(ValueError):generate('owner-test',d,owner_user='123456',owner_chat='-1001234567890',bot_id='123456',chat_id='-1001234567890')

    def test_owner_media_explicit_and_exclusive(self):
        d='00000000-0000-0000-0000-000000000001';args=dict(owner_user='123456',owner_chat='-1001234567890')
        self.assertEqual(generate('owner-test',d,**args)['vars']['OWNER_PERSONAL_MEDIA'],'false')
        with self.assertRaises(ValueError):generate('owner-test',d,owner_media=True,**args)
        with self.assertRaises(ValueError):generate('owner-test',d,bucket='private-media',owner_media=True)
        a=generate('owner-test',d,bucket='private-media',owner_media=True,**args)
        self.assertEqual(a['vars']['OWNER_PERSONAL_MEDIA'],'true');self.assertEqual(a['vars']['LIVE_BOT_MEDIA'],'false')

    def test_customer_workspace_bootstrap_never_unpauses_or_changes_existing_mode(self):
        with sqlite3.connect(':memory:') as db:
            for p in sorted((pathlib.Path(__file__).resolve().parents[1]/'migrations').glob('*.sql')):db.executescript(p.read_text())
            db.executescript(bootstrap_sql('customer-test','customer'));db.executescript(bootstrap_sql('customer-test'))
            self.assertEqual(db.execute('SELECT mode,paused FROM deployment').fetchall(),[('customer',1)])
            with self.assertRaises(ValueError):bootstrap_sql('customer-test','invalid')

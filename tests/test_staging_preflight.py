import pathlib,sys,unittest,uuid
ROOT=pathlib.Path(__file__).resolve().parents[1];sys.path.insert(0,str(ROOT/'scripts'))
from staging_preflight import Client,inspect
class StagingTests(unittest.TestCase):
    def fixture(self):
        job=str(uuid.uuid4());chat='-1001234567890'
        class Fake:
            def __init__(self):self.data={'/health':{'bot_pilot_enabled':True},'/system/health':{'bot_pilot_enabled':True,'demo_enabled':False,'worker_online':True},'/accounts':{'items':[{'id':'a','status':'bot'}]},'/groups':{'items':[{'id':'g','account_id':'a','peer_id':chat,'peer_type':'channel','permission':'allowed','enabled':1}]},'/system/readiness':{'configuration_checks_passed':True,'mode':'bot_pilot'},'/jobs/'+job+'/detail':{'job':{'id':job,'account_id':'a','group_id':'g','state':'sent','delivery_message_id':'42'},'attempts':[{'finished_at':1,'outcome':'sent','telegram_message_id':'42'}]}}
            def get(self,path):return self.data[path]
        return Fake(),chat,job
    def test_matching_receipt_does_not_certify_production(self):
        f,c,j=self.fixture();r=inspect(f,c,j);self.assertTrue(r['checks_passed']);self.assertEqual(r['stored_message_id'],'42');self.assertFalse(r['production_ready']);self.assertFalse(r['independent_telegram_delivery_verified'])
    def test_wrong_target_or_missing_receipt_fails(self):
        f,c,j=self.fixture();self.assertFalse(inspect(f,'-1009999999999',j)['checks_passed']);f.data['/jobs/'+j+'/detail']['attempts'][0]['telegram_message_id']='43';self.assertFalse(inspect(f,c,j)['checks_passed'])
    def test_unsafe_origin_or_bad_token_rejected(self):
        for url in ('http://example.test','https://u:p@example.test','https://example.test/path','https://example.test/?x=y'):
            with self.assertRaises(ValueError):Client(url,'a'*64)
        with self.assertRaises(ValueError):Client('https://example.test','bad')
    def test_personal_album_verification_requires_all_receipts(self):
        f,c,j=self.fixture();f.data['/health']={'owner_personal_delivery_enabled':True};f.data['/system/health'].update(owner_personal_delivery_enabled=True,bot_pilot_enabled=False);f.data['/accounts']['items'][0]['status']='owner_personal';f.data['/system/readiness']['mode']='owner_personal';f.data['/jobs/'+j+'/detail']['job']['delivery_message_ids']='["42","43"]'
        self.assertFalse(inspect(f,c,j)['checks_passed']);r=inspect(f,c,j,'personal',2);self.assertTrue(r['checks_passed']);self.assertEqual(r['stored_message_ids'],['42','43']);self.assertFalse(r['independent_telegram_delivery_verified']);self.assertFalse(r['personal_account_login_verified'])
        for value in ('["42","42"]','["43","42"]','["42"]','invalid'):
            f.data['/jobs/'+j+'/detail']['job']['delivery_message_ids']=value;self.assertFalse(inspect(f,c,j,'personal',2)['checks_passed'])
    def test_expected_receipts_requires_job(self):
        f,c,j=self.fixture()
        with self.assertRaises(ValueError):inspect(f,c,mode='personal',expected_receipts=2)

    def test_readiness_failure_does_not_pass_with_receipt(self):
        f,c,j=self.fixture();f.data['/system/readiness']['configuration_checks_passed']=False
        r=inspect(f,c,j);self.assertFalse(r['checks_passed']);self.assertEqual(r['stored_message_id'],'42')
    def test_exact_job_is_required_not_latest_list(self):
        f,c,j=self.fixture();self.assertNotIn('/jobs',f.data);self.assertTrue(inspect(f,c,j)['checks_passed'])
        f.data['/jobs/'+j+'/detail']['job']['id']=str(uuid.uuid4());self.assertFalse(inspect(f,c,j)['checks_passed'])

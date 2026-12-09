import os,sys,unittest,uuid
from unittest.mock import patch
sys.path.insert(0,os.path.join(os.path.dirname(__file__),'../worker-engine'))
from worker_engine.__main__ import Config,MockAdapter,process
from worker_engine.vault import encrypt,decrypt
from cryptography.exceptions import InvalidTag
class WorkerTests(unittest.IsolatedAsyncioTestCase):
    def test_defaults_refuse_live(self):
        with patch.dict(os.environ,{},clear=True):
            with self.assertRaises(ValueError): Config.from_env()
    def test_reject_insecure_url(self):
        with patch.dict(os.environ,{'DEV_MOCK':'true','API_BASE_URL':'http://host','WORKER_AUTH_SECRET':'a'*64},clear=True):
            with self.assertRaises(ValueError): Config.from_env()
    async def test_mock_no_live(self):
        self.assertEqual(await MockAdapter().execute({'adapter':'mock'}),'simulated')
        with self.assertRaises(ValueError): await MockAdapter().execute({'adapter':'telegram'})
    async def test_fenced_sequence(self):
        class Api:
            calls=[]
            async def post(self,path,body):
                self.calls.append((path,body)); return {'adapter':'mock'}
        api=Api(); jid=str(uuid.uuid4()); await process(api,MockAdapter(),{'instance_id':'i','fence':3},{'id':jid,'attempt_id':'attempt'})
        self.assertEqual(api.calls[0][0],f'/jobs/{jid}/start');self.assertEqual(api.calls[1][1]['outcome'],'simulated');self.assertEqual(api.calls[1][1]['fence'],3)
    def test_vault_isolation_tampering(self):
        k=os.urandom(32);n,c=encrypt(k,'d','a',b'mock');self.assertEqual(decrypt(k,'d','a',n,c),b'mock')
        for d,a in [('other','a'),('d','other')]:
            with self.assertRaises(InvalidTag): decrypt(k,d,a,n,c)
        with self.assertRaises(InvalidTag): decrypt(k,'d','a',n,c[:-1]+bytes([c[-1]^1]))
        self.assertNotEqual(n,encrypt(k,'d','a',b'mock')[0])

class VersionedVaultTests(unittest.TestCase):
    def test_rotation_and_old_key_retirement(self):
        from worker_engine.vault import Keyring
        k1,k2=os.urandom(32),os.urandom(32)
        old=Keyring({'old':k1},'old').seal('d','a',b'fixture')
        next_ring=Keyring({'old':k1,'new':k2},'new')
        new=next_ring.rotate('d','a',old)
        self.assertEqual(new.key_id,'new');self.assertNotEqual(old.nonce,new.nonce)
        retired=Keyring({'new':k2},'new')
        self.assertEqual(retired.open('d','a',new),b'fixture')
        with self.assertRaises(ValueError):retired.open('d','a',old)
    def test_context_tamper_and_revocation(self):
        from worker_engine.vault import Keyring
        from dataclasses import replace
        ring=Keyring({'a':os.urandom(32),'b':os.urandom(32)},'a')
        envelope=ring.seal('d','account',b'fixture')
        for altered in [replace(envelope,key_id='b'),replace(envelope,ciphertext=envelope.ciphertext[:-1]+bytes([envelope.ciphertext[-1]^1]))]:
            with self.assertRaises(InvalidTag):ring.open('d','account',altered)
        with self.assertRaises(InvalidTag):ring.open('d','other',envelope)
        with self.assertRaises(ValueError):ring.rotate('d','account',envelope,revoked=True)
        with self.assertRaises(ValueError):ring.seal('d','account',b'fixture',revoked=True)
    def test_invalid_keys_and_bounds(self):
        from worker_engine.vault import Keyring
        key=os.urandom(32)
        with self.assertRaises(ValueError):Keyring({'a':key,'b':key},'a')
        with self.assertRaises(ValueError):Keyring({'a':b'x'},'a')
        ring=Keyring({'a':key},'a')
        with self.assertRaises(ValueError):ring.seal('d','a',b'x'*65537)

class DeliveryReliabilityTests(unittest.IsolatedAsyncioTestCase):
    async def test_retry_result_only_after_lost_response(self):
        from unittest.mock import AsyncMock
        class Api:
            def __init__(self): self.calls=[]
            async def post(self,path,body):
                self.calls.append((path,dict(body)))
                if path.endswith('/start'):return {'adapter':'mock'}
                if len(self.calls)==2:raise OSError('lost response')
                return {'state':'failed','safe_error':'MOCK_ONLY'}
        api=Api();adapter=MockAdapter();adapter.execute=AsyncMock(return_value='simulated')
        with patch('worker_engine.__main__.asyncio.sleep',new=AsyncMock()):
            await process(api,adapter,{'instance_id':'i','fence':1},{'id':str(uuid.uuid4()),'attempt_id':'a'})
        self.assertEqual(len(api.calls),3);self.assertEqual(api.calls[1],api.calls[2]);adapter.execute.assert_awaited_once()
    async def test_conflict_is_never_retried(self):
        import urllib.error
        from worker_engine.__main__ import acknowledge
        from unittest.mock import AsyncMock
        api=type('Api',(),{})();api.post=AsyncMock(side_effect=urllib.error.HTTPError('https://example.test',409,'conflict',None,None))
        with self.assertRaises(urllib.error.HTTPError):await acknowledge(api,'/result',{})
        api.post.assert_awaited_once()
    async def test_uncertain_start_never_reexecuted(self):
        from unittest.mock import AsyncMock
        api=type('Api',(),{})();api.post=AsyncMock(side_effect=OSError('lost start response'));adapter=MockAdapter();adapter.execute=AsyncMock()
        with self.assertRaises(OSError):await process(api,adapter,{'instance_id':'i','fence':1},{'id':str(uuid.uuid4()),'attempt_id':'a'})
        api.post.assert_awaited_once();adapter.execute.assert_not_awaited()

class PollDeadlineTests(unittest.TestCase):
    def test_sync_deadline_caps_idle(self):
        from worker_engine.__main__ import next_poll_delay
        self.assertEqual(next_poll_delay(300,100,[140]),40)
        self.assertEqual(next_poll_delay(10,100,[140]),10)
        self.assertEqual(next_poll_delay(300,100,[140,115]),15)
        self.assertEqual(next_poll_delay(60,100,[]),60)
    def test_due_refresh_never_busy_spins(self):
        from worker_engine.__main__ import next_poll_delay
        self.assertEqual(next_poll_delay(300,100,[90]),0.1)


class CloudflareClientIdentityTests(unittest.IsolatedAsyncioTestCase):
    async def test_json_and_media_requests_identify_application(self):
        from worker_engine.__main__ import Api
        from unittest.mock import MagicMock
        api=Api(Config('https://example.invalid','a'*64))
        response=MagicMock()
        response.__enter__.return_value=response
        response.read.return_value=b'{"ok":true}'
        api.opener=MagicMock()
        api.opener.open.return_value=response
        self.assertEqual(await api.post('/heartbeat',{}),{'ok':True})
        response.read.return_value=b'abc'
        response.headers={'Content-Type':'image/png'}
        self.assertEqual(await api.media('/jobs/test/media',{}, {'mime':'image/png','size_bytes':3}),b'abc')
        self.assertEqual(api.opener.open.call_count,2)
        for call in api.opener.open.call_args_list:
            req=call.args[0]
            self.assertEqual(req.get_header('User-agent'),'NativeAutoPoster-Worker/10.2')
            self.assertEqual(req.get_header('Authorization'),'Bearer '+'a'*64)
            self.assertEqual(req.get_header('Content-type'),'application/json')
            self.assertEqual(req.get_method(),'POST')
            self.assertEqual(call.kwargs['timeout'],15)

import os,sys,tempfile,unittest,json,base64
from pathlib import Path
sys.path.insert(0,str(Path(__file__).resolve().parents[1]/'worker-engine'))
from worker_engine.personal_auth import OwnerAuth,LocalVault,AuthError
from cryptography.exceptions import InvalidTag

class Adapter:
    def __init__(self, password=False, fail=False):self.needs_password=password;self.fail=fail;self.calls=[]
    async def begin(self,phone):self.calls.append('begin')
    async def code(self,code):
        self.calls.append('code')
        if self.fail:raise ValueError('private diagnostic')
        return 'password' if self.needs_password else 'authorized'
    async def password(self,password):self.calls.append('password');return 'authorized'
    async def identity(self):return '12345','mock-session-fixture'
    async def close(self):self.calls.append('close')
    async def revoke(self):self.calls.append('revoke')

class PersonalAuthTests(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        self.temp=tempfile.TemporaryDirectory();self.addCleanup(self.temp.cleanup)
        self.key=os.urandom(32);self.vault=LocalVault(self.temp.name,'deployment',self.key)
        self.now=1;self.invite='A'*43;self.phone='+15555550123'
    def make(self,**kw):
        self.adapter=Adapter(**kw);return OwnerAuth(self.adapter,self.vault,self.phone,self.invite,clock=lambda:self.now)
    async def begin(self,a):return (await a.dispatch('begin',self.invite,{'phone':self.phone,'consent':True}))['challenge']
    async def test_code_only_encrypted_session(self):
        a=self.make();token=await self.begin(a);r=await a.dispatch('code',token,{'code':'12345'})
        self.assertEqual(r,{'state':'connected','account_id':'12345','posting_enabled':False})
        self.assertEqual(self.vault.load(),('12345','mock-session-fixture'))
        self.assertNotIn('mock-session-fixture',self.vault.path.read_text());self.assertEqual(self.vault.path.stat().st_mode & 0o777,0o600)
        self.assertEqual(a.token,'');self.assertEqual(a.phone,'')
    async def test_2fa_state_and_one_time_invite(self):
        a=self.make(password=True);token=await self.begin(a)
        with self.assertRaises(AuthError):await self.begin(a)
        with self.assertRaises(AuthError):await a.dispatch('password',token,{'password':'fixture'})
        self.assertEqual(await a.dispatch('code',token,{'code':'12345'}),{'state':'password'})
        self.assertFalse(self.vault.path.exists());r=await a.dispatch('password',token,{'password':'fixture'})
        self.assertEqual(r['state'],'connected');self.assertNotIn('fixture',self.vault.path.read_text())
        self.assertEqual(self.adapter.calls,['begin','code','password','close'])
    async def test_wrong_owner_or_no_consent(self):
        a=self.make()
        for token,body in [('B'*43,{'phone':self.phone,'consent':True}),(self.invite,{'phone':'+15555550124','consent':True}),(self.invite,{'phone':self.phone,'consent':False})]:
            with self.assertRaises(AuthError):await a.dispatch('begin',token,body)
        self.assertEqual(self.adapter.calls,[])
    async def test_challenge_binding_and_expiry(self):
        a=self.make();token=await self.begin(a)
        with self.assertRaises(AuthError):await a.dispatch('code','bad',{'code':'12345'})
        self.now=302
        with self.assertRaisesRegex(AuthError,'EXPIRED'):await a.dispatch('code',token,{'code':'12345'})
        self.assertEqual(self.adapter.calls,['begin','revoke','close']);self.assertFalse(self.vault.path.exists())
    async def test_rejection_no_retry_or_private_error(self):
        a=self.make(fail=True);token=await self.begin(a)
        with self.assertRaisesRegex(AuthError,'CODE_REJECTED_OR_UNAVAILABLE'):await a.dispatch('code',token,{'code':'12345'})
        with self.assertRaises(AuthError):await a.dispatch('code',token,{'code':'12345'})
        self.assertEqual(self.adapter.calls.count('code'),1);self.assertFalse(self.vault.path.exists())
    async def test_expiry_during_code_request_never_issues_challenge(self):
        a=self.make()
        async def late(phone):self.now=302
        self.adapter.begin=late
        with self.assertRaisesRegex(AuthError,'EXPIRED'):await self.begin(a)
        self.assertEqual(a.stage,'cancelled');self.assertEqual(a.token,'');self.assertFalse(self.vault.path.exists())
    async def test_expiry_during_identity_does_not_save_session(self):
        a=self.make();token=await self.begin(a)
        async def late():self.now=302;return '12345','fixture'
        self.adapter.identity=late
        with self.assertRaisesRegex(AuthError,'SESSION_SAVE_FAILED_REVOKE_IN_TELEGRAM'):await a.dispatch('code',token,{'code':'12345'})
        self.assertFalse(self.vault.path.exists());self.assertIn('revoke',self.adapter.calls)
    async def test_cancel(self):
        a=self.make();token=await self.begin(a);self.assertEqual(await a.dispatch('cancel',token,{}),{'state':'cancelled'})
        self.assertFalse(self.vault.path.exists());self.assertEqual(a.token,'');self.assertIn('revoke',self.adapter.calls)
    async def test_vault_no_overwrite_and_wrong_context(self):
        self.vault.save('12345','mock');
        with self.assertRaises(AuthError):self.vault.save('12345','other')
        other=LocalVault(self.temp.name,'other',self.key)
        with self.assertRaises(InvalidTag):other.load()
        self.assertEqual(self.vault.load(),('12345','mock'))
        a=self.make()
        with self.assertRaisesRegex(AuthError,'ACCOUNT_ALREADY_CONNECTED'):await self.begin(a)
        self.assertEqual(self.adapter.calls,[])

    async def test_direct_tls_transport_with_mock(self):
        import asyncio,ssl,subprocess,socket
        from worker_engine.personal_auth import serve
        cert=Path(self.temp.name)/'cert.pem';key=Path(self.temp.name)/'key.pem'
        subprocess.run(['openssl','req','-x509','-newkey','rsa:2048','-nodes','-days','1','-subj','/CN=localhost','-addext','subjectAltName=DNS:localhost','-keyout',str(key),'-out',str(cert)],check=True,capture_output=True)
        server=ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER);server.minimum_version=ssl.TLSVersion.TLSv1_2;server.load_cert_chain(cert,key)
        client=ssl.create_default_context(cafile=str(cert))
        with socket.socket() as sock:
            sock.bind(('127.0.0.1',0));port=sock.getsockname()[1]
        a=self.make(password=True);task=asyncio.create_task(serve(a,'127.0.0.1',port,server))
        async def request(path,token,body):
            for _ in range(30):
                try:r,w=await asyncio.open_connection('127.0.0.1',port,ssl=client,server_hostname='localhost');break
                except ConnectionRefusedError:await asyncio.sleep(.02)
            else:raise RuntimeError('Test TLS server did not start')
            payload=json.dumps(body).encode();w.write(f'POST /{path} HTTP/1.1\r\nHost: localhost\r\nContent-Type: application/json\r\nAuthorization: Bearer {token}\r\nContent-Length: {len(payload)}\r\n\r\n'.encode()+payload);await w.drain()
            result=await asyncio.wait_for(r.read(),5);w.close();await w.wait_closed();head,raw=result.split(b'\r\n\r\n',1);return head,json.loads(raw)
        try:
            head,body=await request('begin',self.invite,{'phone':self.phone,'consent':True});self.assertIn(b'200',head);token=body['challenge']
            _,body=await request('code',token,{'code':'12345'});self.assertEqual(body['state'],'password')
            _,body=await request('password',token,{'password':'fixture'});self.assertEqual(body['state'],'connected')
            self.assertEqual(self.vault.load(),('12345','mock-session-fixture'))
            await asyncio.wait_for(task,5)
        finally:
            if not task.done():task.cancel();await asyncio.gather(task,return_exceptions=True)

import os,sys,tempfile,unittest,uuid
from pathlib import Path
from unittest.mock import patch
sys.path.insert(0,str(Path(__file__).resolve().parents[1]/'worker-engine'))
from worker_engine.personal_auth import LocalVault
from worker_engine.personal_delivery import OwnerDelivery
from worker_engine.__main__ import Config,process

class Client:
    def __init__(self,identity='123456',owned=True,receipt=('-1001234567890',42),error=None):self.user=identity;self.owned=owned;self.receipt=receipt;self.error=error;self.sent=[];self.closed=False
    async def identity(self):return self.user
    async def resolve_owned(self,target):return ('entity','Owned fixture') if self.owned else None
    async def send_text(self,entity,text):
        self.sent.append((entity,text))
        if self.error:raise self.error
        return self.receipt
    async def close(self):self.closed=True

class OwnerDeliveryTests(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        tmp=tempfile.TemporaryDirectory();self.addCleanup(tmp.cleanup);self.v=LocalVault(tmp.name,'test',b'k'*32);self.v.save('123456','fixture');self.job={'adapter':'owner_personal','user_id':'123456','chat_id':'-1001234567890','body':'Hello','media':[]}
    def adapter(self,c):return OwnerDelivery(self.v,lambda s:c,'123456','-1001234567890')
    async def yes(self):return True
    async def no(self):return False
    async def test_success_and_receipt(self):
        c=Client();r=await self.adapter(c).execute(self.job,self.yes);self.assertEqual((r.outcome,r.message_id),('sent','42'));self.assertEqual(c.sent,[('entity','Hello')]);self.assertTrue(c.closed)
    async def test_no_consent_or_ownership(self):
        for owned,authorize in [(True,self.no),(False,self.yes)]:
            c=Client(owned=owned);r=await self.adapter(c).execute(self.job,authorize);self.assertEqual(r.outcome,'failed');self.assertEqual(c.sent,[]);self.assertTrue(c.closed)
    async def test_mismatch_quarantines(self):
        c=Client(identity='other');r=await self.adapter(c).execute(self.job,self.yes);self.assertTrue(r.disable);self.assertEqual(c.sent,[]);self.assertTrue((self.v.root/'personal-session.quarantine').exists())
    async def test_uncertain_no_retry(self):
        c=Client(error=TimeoutError());r=await self.adapter(c).execute(self.job,self.yes);self.assertEqual(r.outcome,'uncertain');self.assertTrue(r.disable);self.assertEqual(len(c.sent),1)
    async def test_invalid_receipt(self):
        c=Client(receipt=('-100999999',42));r=await self.adapter(c).execute(self.job,self.yes);self.assertEqual(r.outcome,'uncertain');self.assertTrue(r.disable)
    async def test_media_and_mock_refused(self):
        c=Client();a=self.adapter(c);self.assertEqual((await a.execute({**self.job,'media':[{}]},self.yes)).outcome,'failed');self.assertEqual(c.sent,[])
        with self.assertRaises(ValueError):await a.execute({**self.job,'adapter':'mock'},self.yes)
    async def test_worker_processing_sequence(self):
        c=Client();a=self.adapter(c);calls=[];job_id=str(uuid.uuid4());fixture=self.job
        class Api:
            async def post(self,path,body):
                calls.append((path,body));return fixture if path.endswith('/start') else {'authorized':True}
        await process(Api(),a,{'instance_id':'i','fence':1},{'id':job_id,'attempt_id':'x'})
        self.assertEqual([x[0].split('/')[-1] for x in calls],['start','authorize-send','result']);self.assertEqual(calls[-1][1]['message_id'],'42')
    async def test_flood_wait_and_sync_scope(self):
        err=RuntimeError();err.seconds=60;c=Client(error=err);a=self.adapter(c);r=await a.execute(self.job,self.yes);self.assertEqual(r.retry_after,60);self.assertEqual(r.outcome,'uncertain');await a.execute(self.job,self.yes);self.assertEqual(len(c.sent),1)
    def test_modes(self):
        env={'OWNER_PERSONAL_DELIVERY':'explicit-owner-channel-test','API_BASE_URL':'https://example.test','WORKER_AUTH_SECRET':'a'*64}
        with patch.dict(os.environ,env,clear=True):self.assertTrue(Config.from_env().personal)
        with patch.dict(os.environ,{**env,'DEV_MOCK':'true'},clear=True):
            with self.assertRaises(ValueError):Config.from_env()

class OwnerMediaTests(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        import hashlib
        tmp=tempfile.TemporaryDirectory();self.addCleanup(tmp.cleanup);self.v=LocalVault(tmp.name,'test',b'k'*32);self.v.save('123456','fixture')
        self.data=b'fixture bytes'; self.item={'id':str(uuid.uuid4()),'mime':'image/png','size_bytes':len(self.data),'sha256':hashlib.sha256(self.data).hexdigest(),'state':'ready'}
        self.job={'adapter':'owner_personal','user_id':'123456','chat_id':'-1001234567890','body':'caption','media':[self.item],'media_enabled':True}
        self.calls=[]
        self.client=Client()
        async def send_media(entity,files,text):
            self.calls.append(('send',entity,files,text));return [('-1001234567890',42+i) for i in range(len(files))]
        self.client.send_media=send_media
    def adapter(self,enabled=True):return OwnerDelivery(self.v,lambda s:self.client,'123456','-1001234567890',enabled)
    async def yes(self):self.calls.append('authorize');return True
    async def no(self):self.calls.append('authorize');return False
    async def fetch(self,item):self.calls.append('fetch');return self.data
    async def test_photo_video_and_album(self):
        for items in ([self.item],[{**self.item,'mime':'video/mp4'}],[self.item,{**self.item,'id':str(uuid.uuid4()),'mime':'video/mp4'}]):
            self.calls.clear();r=await self.adapter().execute({**self.job,'media':items},self.yes,self.fetch)
            self.assertEqual(r.outcome,'sent');self.assertEqual(r.message_ids,tuple(str(42+i) for i in range(len(items))));self.assertEqual(self.calls[:len(items)+1],['fetch']*len(items)+['authorize']);self.assertTrue(self.client.closed)
    async def test_requires_both_opt_ins(self):
        for a,j in [(self.adapter(False),self.job),(self.adapter(),{**self.job,'media_enabled':False})]:
            self.assertEqual((await a.execute(j,self.yes,self.fetch)).outcome,'failed');self.assertEqual(self.calls,[])
    async def test_bad_attachment_refused_before_fetch(self):
        for items in ([{**self.item,'id':'../bad'}],[{**self.item,'mime':[]}],[{**self.item,'state':'reserved'}],[self.item,self.item],[{**self.item,'size_bytes':8388609}], [self.item]*5):
            self.assertEqual((await self.adapter().execute({**self.job,'media':items},self.yes,self.fetch)).outcome,'failed');self.assertEqual(self.calls,[])
    async def test_checksum_mismatch_and_denied_authorization(self):
        async def bad(item):return b'bad'
        self.assertEqual((await self.adapter().execute(self.job,self.yes,bad)).outcome,'failed');self.assertEqual(self.calls,[])
        self.assertEqual((await self.adapter().execute(self.job,self.no,self.fetch)).outcome,'failed');self.assertEqual(self.calls,['fetch','authorize'])
    async def test_permission_loss_after_download(self):
        self.client.owned=False;r=await self.adapter().execute(self.job,self.yes,self.fetch);self.assertEqual(r.outcome,'failed');self.assertTrue(r.disable);self.assertEqual(self.calls,['fetch'])
    async def test_partial_or_duplicate_receipts_quarantine_delivery(self):
        items=[self.item,{**self.item,'id':str(uuid.uuid4())}]
        for rows in ([('-1001234567890',42)],[('-1001234567890',42),('-1001234567890',42)],[('-1001234567890',42),('-1009999999999',43)]):
            async def send(entity,files,text):return rows
            self.client.send_media=send;r=await self.adapter().execute({**self.job,'media':items},self.yes,self.fetch);self.assertEqual(r.outcome,'uncertain');self.assertTrue(r.disable)
    async def test_utf16_caption_and_empty_caption(self):
        self.assertEqual((await self.adapter().execute({**self.job,'body':'😀'*513},self.yes,self.fetch)).outcome,'failed');self.assertEqual(self.calls,[])
        self.assertEqual((await self.adapter().execute({**self.job,'body':''},self.yes,self.fetch)).outcome,'sent')
    async def test_worker_passes_media_and_receipts(self):
        calls=[];job_id=str(uuid.uuid4());fixture=self.job
        class Api:
            async def post(s,path,body):
                calls.append((path,body));return fixture if path.endswith('/start') else {'authorized':True}
            async def media(s,path,body,item):calls.append((path,body));return self.data
        await process(Api(),self.adapter(),{'instance_id':'i','fence':1},{'id':job_id,'attempt_id':'x'})
        self.assertEqual([x[0].split('/')[-1] for x in calls],['start','media','authorize-send','result']);self.assertEqual(calls[-1][1]['message_ids'],['42'])

class OwnerMediaAdapterContractTests(unittest.IsolatedAsyncioTestCase):
    async def test_named_streams_caption_and_receipt_conversion(self):
        import types
        from worker_engine.personal_delivery import OwnedChannelTelegram
        # Exercise real wrapper logic without network or importing uninstalled Telethon.
        fake_module=types.ModuleType('telethon');fake_module.utils=types.SimpleNamespace(get_peer_id=lambda p:p)
        sent=[]
        class FakeTelegram:
            async def send_file(self,entity,files,**kwargs):
                streams=files if isinstance(files,list) else [files]
                sent.append((entity,[(s.name,s.read()) for s in streams],kwargs,streams))
                rows=[types.SimpleNamespace(peer_id=-1001234567890,id=51+i) for i in range(len(streams))]
                return rows if isinstance(files,list) else rows[0]
        adapter=OwnedChannelTelegram.__new__(OwnedChannelTelegram);adapter.client=FakeTelegram()
        with patch.dict(sys.modules,{'telethon':fake_module}):
            self.assertEqual(await adapter.send_media('owned',[('image/jpeg',b'jpg')],'one'),[('-1001234567890',51)])
            self.assertEqual(await adapter.send_media('owned',[('image/png',b'png'),('video/mp4',b'mp4')],'album'),[('-1001234567890',51),('-1001234567890',52)])
        self.assertEqual(sent[0][1],[('attachment-0.jpg',b'jpg')]);self.assertEqual(sent[0][2]['caption'],'one');self.assertEqual(sent[1][1],[('attachment-0.png',b'png'),('attachment-1.mp4',b'mp4')]);self.assertEqual(sent[1][2]['caption'],['album','']);self.assertIsNone(sent[1][2]['parse_mode']);self.assertTrue(all(s.closed for row in sent for s in row[3]))

import sys,pathlib,unittest,asyncio,urllib.error,io,json,uuid
from unittest.mock import AsyncMock,Mock
ROOT=pathlib.Path(__file__).resolve().parents[1];sys.path.insert(0,str(ROOT/'worker-engine'))
from worker_engine.bot_pilot import BotPilot,TelegramRejected,Receipt
from worker_engine.__main__ import process,NoRedirect
BOT='123456';CHAT='-1001234567890';TOKEN=BOT+':'+('x'*30)
JOB={'adapter':'bot_pilot','bot_id':BOT,'chat_id':CHAT,'body':'test fixture','media':[]}
class PilotTests(unittest.IsolatedAsyncioTestCase):
 def setup_adapter(self):
  a=BotPilot(TOKEN,BOT,CHAT,Mock());a.call=AsyncMock(side_effect=[{'id':int(BOT),'is_bot':True},{'id':int(CHAT),'type':'channel','title':'fixture'},{'status':'administrator','can_post_messages':True,'user':{'id':int(BOT)}},{'chat':{'id':int(CHAT)},'message_id':9}]);return a
 async def test_success_identity_permission_and_final_authorization(self):
  a=self.setup_adapter();auth=AsyncMock(return_value=True);r=await a.execute(JOB,auth);self.assertEqual(r,Receipt('sent','9'));auth.assert_awaited_once();self.assertEqual([x.args[0] for x in a.call.await_args_list],['getMe','getChat','getChatMember','sendMessage']);self.assertEqual(a.call.await_args.args[1]['chat_id'],CHAT)
 async def test_wrong_target_media_and_emergency_stop_never_send(self):
  a=self.setup_adapter();auth=AsyncMock(return_value=False)
  for job in [{**JOB,'chat_id':'-1009999999999'},{**JOB,'media':[{}]},{**JOB,'adapter':'mock'}]:
   with self.assertRaises(ValueError):await a.execute(job,auth)
  a.call.assert_not_awaited();self.assertEqual((await a.execute(JOB,auth)).outcome,'failed');self.assertEqual(a.call.await_count,3)
 async def test_permission_denial_and_no_retry_of_uncertain_send(self):
  a=self.setup_adapter();a.inspect=AsyncMock(return_value={'allowed':False});auth=AsyncMock(return_value=True);self.assertEqual(await a.execute(JOB,auth),Receipt('failed',disable=True));auth.assert_not_awaited();a.call.assert_not_awaited()
  a.inspect=AsyncMock(return_value={'allowed':True});a.call=AsyncMock(side_effect=OSError('lost reply'));self.assertEqual(await a.execute(JOB,auth),Receipt('uncertain',disable=True));a.call.assert_awaited_once()
 async def test_rate_limit_and_status_skip(self):
  a=self.setup_adapter();a.inspect=AsyncMock(return_value={'allowed':True});a.call=AsyncMock(side_effect=TelegramRejected(429,7200));self.assertEqual(await a.execute(JOB,AsyncMock(return_value=True)),Receipt('failed',disable=True,retry_after=7200));a.call.assert_awaited_once();api=Mock();api.post=AsyncMock(return_value={'retry_after':7200});self.assertEqual(await a.sync(api,{}),{'registered':False});self.assertEqual(a.inspect.await_count,1)
 async def test_process_posts_receipt_not_resend(self):
  a=self.setup_adapter();api=Mock();api.post=AsyncMock(side_effect=[JOB,{'authorized':True},{'state':'sent'}]);jid=str(uuid.uuid4());await process(api,a,{'instance_id':'fixture','fence':1},{'id':jid,'attempt_id':'a'});self.assertEqual([x.args[0] for x in api.post.await_args_list],[f'/jobs/{jid}/start',f'/jobs/{jid}/authorize-send',f'/jobs/{jid}/result']);self.assertEqual(api.post.await_args.args[1]['message_id'],'9')
 async def test_actual_https_request_shape_and_no_token_in_error(self):
  op=Mock();a=BotPilot(TOKEN,BOT,CHAT,op);error=urllib.error.HTTPError('https://api.telegram.org/bot'+TOKEN+'/sendMessage',429,'test',{},io.BytesIO(b'{"parameters":{"retry_after":3600}}'));op.open.side_effect=error
  with self.assertRaises(TelegramRejected) as e:await a.call('sendMessage',{'chat_id':CHAT,'text':'fixture'})
  self.assertEqual(e.exception.retry_after,3600);self.assertNotIn(TOKEN,str(e.exception));req=op.open.call_args.args[0];self.assertEqual(req.host,'api.telegram.org');self.assertEqual(json.loads(req.data)['chat_id'],CHAT)

class MediaPilotTests(unittest.IsolatedAsyncioTestCase):
 def setup_media(self,n=2):
  import hashlib
  data=b'fixture media';a=BotPilot(TOKEN,BOT,CHAT,Mock(),True);a.inspect=AsyncMock(return_value={'allowed':True});items=[{'id':str(uuid.uuid4()),'mime':('image/png' if i==0 else 'video/mp4'),'size_bytes':len(data),'sha256':hashlib.sha256(data).hexdigest(),'state':'ready'} for i in range(n)];return a,{**JOB,'media_enabled':True,'media':items},AsyncMock(return_value=data)
 async def test_album_and_complete_receipts(self):
  a,j,fetch=self.setup_media();a.call=AsyncMock(return_value=[{'chat':{'id':int(CHAT)},'message_id':9},{'chat':{'id':int(CHAT)},'message_id':10}]);auth=AsyncMock(return_value=True)
  r=await a.execute(j,auth,fetch);self.assertEqual(r,Receipt('sent','9',message_ids=('9','10')));self.assertEqual(fetch.await_count,2);auth.assert_awaited_once();self.assertEqual(a.call.await_args.args[0],'sendMediaGroup');self.assertEqual(a.call.await_args.args[1]['media'][0]['caption'],JOB['body']);self.assertNotIn('caption',a.call.await_args.args[1]['media'][1]);a.call.assert_awaited_once()
 async def test_single_photo_and_video(self):
  for mime,method in [('image/png','sendPhoto'),('video/mp4','sendVideo')]:
   a,j,fetch=self.setup_media(1);j['media'][0]['mime']=mime;a.call=AsyncMock(return_value={'chat':{'id':int(CHAT)},'message_id':9});self.assertEqual((await a.execute(j,AsyncMock(return_value=True),fetch)).message_ids,('9',));self.assertEqual(a.call.await_args.args[0],method)
 async def test_corrupt_attachment_and_revocation_prevent_send(self):
  a,j,fetch=self.setup_media();a.call=AsyncMock();auth=AsyncMock(return_value=True);self.assertEqual((await a.execute(j,auth,AsyncMock(return_value=b'bad'))).outcome,'failed');auth.assert_not_awaited();a.call.assert_not_awaited();self.assertEqual((await a.execute(j,AsyncMock(return_value=False),fetch)).outcome,'failed');a.call.assert_not_awaited()
 async def test_partial_or_wrong_album_receipt_uncertain_no_retry(self):
  a,j,fetch=self.setup_media();a.call=AsyncMock(return_value=[{'chat':{'id':int(CHAT)},'message_id':9}]);self.assertEqual(await a.execute(j,AsyncMock(return_value=True),fetch),Receipt('uncertain',disable=True));a.call.assert_awaited_once()
 async def test_multipart_wire_format(self):
  from email.parser import BytesParser
  from email.policy import default
  from worker_engine.bot_pilot import multipart
  data,ctype=multipart({'chat_id':CHAT,'caption':'বাংলা'},[('f0','image/png',b'fixture')]);msg=BytesParser(policy=default).parsebytes(('Content-Type: '+ctype+'\r\nMIME-Version: 1.0\r\n\r\n').encode()+data);parts=list(msg.iter_parts());self.assertEqual(parts[1].get_payload(decode=True).decode(),'বাংলা');self.assertEqual(parts[2].get_filename(),'f0.png');self.assertEqual(parts[2].get_payload(decode=True),b'fixture')

"""Explicit owner-only, single owned broadcast channel, text/media pilot.
No group discovery exports, joining, credential handling or customer sessions.
"""
import asyncio, base64, hashlib, io, os, re, time, uuid
from .personal_auth import LocalVault
from .personal_status import ReadOnlyTelegram
from .bot_pilot import Receipt, MIME

class OwnedChannelTelegram(ReadOnlyTelegram):
    async def resolve_owned(self, target):
        from telethon.tl.types import Channel
        async for dialog in self.client.iter_dialogs(limit=100):
            if str(dialog.id)==target:
                entity=dialog.entity
                if isinstance(entity,Channel) and entity.broadcast is True and entity.creator is True:
                    return (entity, str(dialog.name or 'Owner channel')[:255])
        return None
    async def send_text(self, entity, text):
        from telethon import utils
        message=await self.client.send_message(entity,text,parse_mode=None,link_preview=False)
        return str(utils.get_peer_id(message.peer_id)), message.id
    async def send_media(self, entity, files, text):
        from telethon import utils
        # Named memory streams preserve the actual extension without writing plaintext to disk.
        streams=[]
        try:
            for i,(mime,data) in enumerate(files):
                stream=io.BytesIO(data); stream.name=f'attachment-{i}.{MIME[mime][1]}'
                streams.append(stream)
            result=await self.client.send_file(entity,streams[0] if len(streams)==1 else streams,
                caption=text if len(streams)==1 else [text]+['']*(len(streams)-1),
                parse_mode=None,force_document=False)
            rows=result if isinstance(result,list) else [result]
            return [(str(utils.get_peer_id(m.peer_id)),m.id) for m in rows]
        finally:
            for stream in streams:stream.close()

class OwnerDelivery:
    owner_delivery=True
    def __init__(self,vault,factory,user,chat,media_enabled=False):
        if not re.fullmatch(r'[1-9][0-9]{0,15}',user) or not re.fullmatch(r'-100[0-9]{3,13}',chat) or int(user)>2**53-1 or abs(int(chat))>2**53-1:
            raise ValueError('Invalid owner/channel identity')
        self.vault=vault; self.factory=factory; self.user=user; self.chat=chat; self.cooldown_until=0; self.media_enabled=media_enabled is True
    @classmethod
    def from_env(cls):
        e=os.environ
        if e.get('OWNER_PERSONAL_DELIVERY')!='explicit-owner-channel-test':raise ValueError('Owner delivery disabled')
        v=LocalVault(e['OWNER_VAULT_DIR'],e['DEPLOYMENT_ID'],base64.b64decode(e['OWNER_VAULT_KEY'],validate=True))
        aid=int(e['TELEGRAM_API_ID']); ah=e['TELEGRAM_API_HASH']
        if aid<=0 or not re.fullmatch(r'[a-fA-F0-9]{32}',ah):raise ValueError('Invalid Telegram application configuration')
        return cls(v,lambda s:OwnedChannelTelegram(s,aid,ah),e['OWNER_PERSONAL_USER_ID'],e['OWNER_PERSONAL_CHANNEL_ID'],e.get('OWNER_PERSONAL_MEDIA')=='true')
    def open(self):
        account,session=self.vault.load()
        if account!=self.user:raise ValueError('Configured owner does not match vault')
        return self.factory(session)
    async def inspect(self,client):
        actual=await asyncio.wait_for(client.identity(),15)
        if actual!=self.user:
            self.vault.quarantine();return None
        return await asyncio.wait_for(client.resolve_owned(self.chat),20)
    def delay(self,exc):
        n=getattr(exc,'seconds',None)
        if type(n) is int and n>0:
            self.cooldown_until=time.monotonic()+n
            return min(n,31536000)
        return 0
    async def close(self,client):
        if client is not None:
            try:await asyncio.wait_for(client.close(),5)
            except Exception:pass
    async def sync(self,api,context):
        state=await api.post('/personal/delivery-status',context)
        if state.get('revoked') or state.get('retry_after',0)>0 or self.cooldown_until>time.monotonic():return {'registered':False}
        client=None; data={'user_id':self.user,'chat_id':self.chat,'allowed':False}
        try:
            client=self.open();owned=await self.inspect(client)
            if owned:data.update(allowed=True,title=owned[1])
        except Exception as exc:data['retry_after']=self.delay(exc)
        finally:await self.close(client)
        return await api.post('/personal/sync-owned-channel',{**context,**data})
    async def execute(self,job,authorize,fetch_media=None):
        if job.get('adapter')!='owner_personal' or job.get('user_id')!=self.user or job.get('chat_id')!=self.chat:raise ValueError('Personal target mismatch')
        text=job.get('body'); media=job.get('media')
        if not isinstance(media,list) or len(media)>4 or (media and (not self.media_enabled or job.get('media_enabled') is not True or fetch_media is None)):return Receipt('failed')
        if not isinstance(text,str) or (not media and not text.strip()):return Receipt('failed')
        try:
            if len(text.encode('utf-16-le'))//2>(1024 if media else 4096):return Receipt('failed')
        except UnicodeError:return Receipt('failed')
        if self.cooldown_until>time.monotonic():return Receipt('failed',disable=True,retry_after=max(1,min(31536000,int(self.cooldown_until-time.monotonic()+1))))
        # Bound total fetch time so there is room for permission check, authorization and receipt.
        files=[];seen=set();total=0
        for item in media:
            if not isinstance(item,dict):return Receipt('failed')
            mid=item.get('id');mime=item.get('mime');size=item.get('size_bytes');sha=item.get('sha256')
            try:valid_id=isinstance(mid,str) and str(uuid.UUID(mid))==mid
            except ValueError:valid_id=False
            if not valid_id or mid in seen or not isinstance(mime,str) or mime not in MIME or type(size) is not int or not 1<=size<=8388608 or not isinstance(sha,str) or not re.fullmatch(r'[a-f0-9]{64}',sha) or item.get('state')!='ready':return Receipt('failed')
            seen.add(mid);total+=size
            if total>16777216:return Receipt('failed')
        async def download():
            for item in media:
                data=await fetch_media(item)
                if not isinstance(data,bytes) or len(data)!=item['size_bytes'] or hashlib.sha256(data).hexdigest()!=item['sha256']:raise ValueError('Attachment mismatch')
                files.append((item['mime'],data))
        if media:
            try:await asyncio.wait_for(download(),25)
            except (OSError,ValueError):return Receipt('failed')
        client=None;attempted=False
        try:
            client=self.open();owned=await self.inspect(client)
            if not owned:return Receipt('failed',disable=True)
            if not await authorize():return Receipt('failed')
            attempted=True
            rows=await asyncio.wait_for(client.send_media(owned[0],files,text),30) if files else [await asyncio.wait_for(client.send_text(owned[0],text),20)]
            if not isinstance(rows,list) or len(rows)!=max(1,len(files)):return Receipt('uncertain',disable=True)
            ids=[]
            for peer,mid in rows:
                if peer!=self.chat or type(mid) is not int or not 1<=mid<=2**53-1 or str(mid) in ids:return Receipt('uncertain',disable=True)
                ids.append(str(mid))
            return Receipt('sent',ids[0],message_ids=tuple(ids) if files else ())
        except Exception as exc:
            delay=self.delay(exc)
            # Never automatically retry an irreversible request, even on a provider exception.
            return Receipt('uncertain' if attempted else 'failed',disable=True,retry_after=delay)
        finally:await self.close(client)

"""Opt-in single-channel delivery via official Bot API; never a user session.
Only a channel explicitly configured by its operator can receive posts. No discovery,
private messages, invitations, joining, or automatic retries of a send.
"""
import asyncio,json,re,urllib.request,urllib.error,hashlib,uuid
from dataclasses import dataclass

@dataclass(frozen=True)
class Receipt:
    outcome:str
    message_id:str|None=None
    disable:bool=False
    retry_after:int=0
    message_ids:tuple[str,...]=()

class TelegramRejected(Exception):
    def __init__(self,code,retry_after=0): self.code=code;self.retry_after=retry_after;super().__init__('Telegram request rejected')

def cooldown(data):
    params=data.get('parameters') if isinstance(data,dict) else None
    n=params.get('retry_after') if isinstance(params,dict) else None
    return n if type(n) is int and 1<=n<=31536000 else 86400

class BotPilot:
    def __init__(self,token,bot_id,chat_id,opener,media_enabled=False):
        if not re.fullmatch(r'[1-9][0-9]{0,15}:[A-Za-z0-9_-]{20,100}',token) or token.split(':')[0]!=bot_id or int(bot_id)>2**53-1:raise ValueError('Invalid pilot bot credential')
        if not re.fullmatch(r'-100[0-9]{3,13}',chat_id) or abs(int(chat_id))>2**53-1:raise ValueError('Invalid channel ID')
        self._token=token;self.bot_id=bot_id;self.chat_id=chat_id;self.opener=opener;self.media_enabled=media_enabled
    async def call(self,method,body,files=None):
        if method not in {'getMe','getChat','getChatMember','sendMessage','sendPhoto','sendVideo','sendMediaGroup'}:raise ValueError('Unsupported method')
        def sync():
            payload,content_type=multipart(body,files) if files else (json.dumps(body).encode(),'application/json')
            req=urllib.request.Request('https://api.telegram.org/bot'+self._token+'/'+method,data=payload,headers={'Content-Type':content_type},method='POST')
            try:
                with self.opener.open(req,timeout=15) as r:raw=r.read(262145)
            except urllib.error.HTTPError as exc:
                # Never expose the token-bearing request URL or provider error content.
                if exc.code==429:
                    try:delay=cooldown(json.loads(exc.read(16384)))
                    except (OSError,ValueError):delay=86400
                    raise TelegramRejected(429,delay) from None
                if exc.code in (400,401,403,404):raise TelegramRejected(exc.code) from None
                raise OSError('Telegram transport uncertain') from None
            except (OSError,ValueError):raise OSError('Telegram transport unavailable') from None
            if len(raw)>262144:raise OSError('Telegram response exceeds bound')
            try:result=json.loads(raw)
            except (ValueError,UnicodeError):raise OSError('Telegram response invalid') from None
            if not isinstance(result,dict):raise OSError('Telegram response invalid')
            if result.get('ok') is not True:
                code=result.get('error_code');
                if code in (400,401,403,404,429):raise TelegramRejected(code,cooldown(result) if code==429 else 0)
                raise OSError('Telegram response uncertain')
            return result.get('result')
        return await asyncio.to_thread(sync)
    async def inspect(self):
        me=await self.call('getMe',{})
        if not isinstance(me,dict) or me.get('is_bot') is not True or str(me.get('id'))!=self.bot_id:raise ValueError('Bot identity mismatch')
        chat=await self.call('getChat',{'chat_id':self.chat_id})
        if not isinstance(chat,dict) or str(chat.get('id'))!=self.chat_id or chat.get('type')!='channel':raise ValueError('Only configured channel is permitted')
        member=await self.call('getChatMember',{'chat_id':self.chat_id,'user_id':int(self.bot_id)})
        if not isinstance(member,dict) or not isinstance(member.get('user'),dict) or str(member['user'].get('id'))!=self.bot_id:raise ValueError('Membership identity mismatch')
        allowed=member.get('status')=='administrator' and member.get('can_post_messages') is True
        return {'bot_id':self.bot_id,'chat_id':self.chat_id,'title':str(chat.get('title') or 'Authorized channel')[:255],'allowed':allowed}
    async def sync(self,api,context):
        state=await api.post('/bot/status',context)
        if state.get('revoked') or state.get('retry_after',0)>0:return {'registered':False}
        try: data=await self.inspect()
        except TelegramRejected as exc:data={'bot_id':self.bot_id,'chat_id':self.chat_id,'allowed':False,'retry_after':exc.retry_after}
        except (ValueError,OSError):data={'bot_id':self.bot_id,'chat_id':self.chat_id,'allowed':False}
        return await api.post('/bot/sync',{**context,**data})
    async def execute(self,job,authorize,fetch_media=None):
        if job.get('adapter')!='bot_pilot' or job.get('bot_id')!=self.bot_id or job.get('chat_id')!=self.chat_id:raise ValueError('Pilot target or payload mismatch')
        text=job.get('body');media=job.get('media')
        if not isinstance(media,list) or len(media)>4 or (media and (not self.media_enabled or job.get('media_enabled') is not True or fetch_media is None)):raise ValueError('Media unavailable')
        if not isinstance(text,str) or (not media and not text.strip()) or len(text.encode('utf-16-le'))//2>(1024 if media else 4096):raise ValueError('Invalid post body')
        files=[];total=0;seen=set()
        for item in media:
            if not isinstance(item,dict):raise ValueError('Invalid attachment')
            mid=item.get('id');mime=item.get('mime');size=item.get('size_bytes');sha=item.get('sha256')
            if not isinstance(mid,str) or str(uuid.UUID(mid))!=mid or mid in seen or mime not in MIME or type(size) is not int or not 1<=size<=8388608 or not isinstance(sha,str) or not re.fullmatch(r'[a-f0-9]{64}',sha) or item.get('state')!='ready':raise ValueError('Invalid attachment')
            seen.add(mid);total+=size
            if total>16777216:raise ValueError('Attachment budget exceeded')
        try:
            for i,item in enumerate(media):
                data=await fetch_media(item)
                if not isinstance(data,bytes) or len(data)!=item['size_bytes'] or hashlib.sha256(data).hexdigest()!=item['sha256']:return Receipt('failed')
                files.append((f'f{i}',item['mime'],data))
        except (OSError,ValueError):return Receipt('failed')
        try:
            if not (await self.inspect())['allowed']:return Receipt('failed',disable=True)
        except TelegramRejected as exc:return Receipt('failed',disable=True,retry_after=exc.retry_after)
        except (ValueError,OSError):return Receipt('failed',disable=True)
        if not await authorize():return Receipt('failed')
        try:
            if not files:response=await self.call('sendMessage',{'chat_id':self.chat_id,'text':text,'link_preview_options':{'is_disabled':True}})
            elif len(files)==1:
                kind=MIME[files[0][1]][0];response=await self.call('sendPhoto' if kind=='photo' else 'sendVideo',{'chat_id':self.chat_id,kind:'attach://f0','caption':text},files)
            else:
                album=[{'type':MIME[mime][0],'media':'attach://'+name,**({'caption':text} if i==0 else {})} for i,(name,mime,_) in enumerate(files)]
                response=await self.call('sendMediaGroup',{'chat_id':self.chat_id,'media':album},files)
        except TelegramRejected as exc:return Receipt('failed',disable=exc.code in (401,403,404,429),retry_after=exc.retry_after)
        except OSError:return Receipt('uncertain',disable=True)
        rows=response if len(files)>1 else [response]
        if not isinstance(rows,list) or len(rows)!=max(1,len(files)):return Receipt('uncertain',disable=True)
        ids=[]
        for row in rows:
            if not isinstance(row,dict) or not isinstance(row.get('chat'),dict) or str(row['chat'].get('id'))!=self.chat_id:return Receipt('uncertain',disable=True)
            mid=row.get('message_id')
            if type(mid) is not int or not 1<=mid<=2**53-1 or str(mid) in ids:return Receipt('uncertain',disable=True)
            ids.append(str(mid))
        return Receipt('sent',ids[0],message_ids=tuple(ids) if files else ())

MIME={'image/jpeg':('photo','jpg'),'image/png':('photo','png'),'video/mp4':('video','mp4')}
def multipart(fields,files):
    boundary='nap'+uuid.uuid4().hex;parts=[]
    for name,value in fields.items():
        value=value if isinstance(value,str) else json.dumps(value,ensure_ascii=False)
        parts.extend([f'--{boundary}\r\nContent-Disposition: form-data; name="{name}"\r\n\r\n'.encode(),value.encode(),b'\r\n'])
    for name,mime,data in files:
        parts.extend([f'--{boundary}\r\nContent-Disposition: form-data; name="{name}"; filename="{name}.{MIME[mime][1]}"\r\nContent-Type: {mime}\r\n\r\n'.encode(),data,b'\r\n'])
    parts.append(f'--{boundary}--\r\n'.encode());return b''.join(parts),'multipart/form-data; boundary='+boundary

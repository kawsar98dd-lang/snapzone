"""Owner-only single-account authorization experiment. No edge/relay credentials.
Not part of the posting worker. Disabled until explicitly launched with TLS.
"""
import asyncio, base64, hmac, json, os, re, secrets, ssl, time, stat
from pathlib import Path
from .vault import Keyring, Envelope

class AuthError(Exception):
    pass

class LocalVault:
    def __init__(self, root, deployment, key):
        self.root=Path(root); self.root.mkdir(mode=0o700,parents=True,exist_ok=True)
        if self.root.is_symlink() or self.root.stat().st_mode & 0o077 or self.root.stat().st_uid!=os.getuid():
            raise ValueError('Vault directory must be private')
        self.path=self.root/'personal-session.json'; self.deployment=deployment
        self.ring=Keyring({'owner-v1':key},'owner-v1')
    def sync_directory(self):
        fd=os.open(self.root,os.O_RDONLY|os.O_DIRECTORY|os.O_NOFOLLOW)
        try:os.fsync(fd)
        finally:os.close(fd)
    def save(self, account, session):
        if (self.root/'personal-session.quarantine').exists():raise AuthError('ACCOUNT_QUARANTINED')
        if self.path.exists(): raise AuthError('ACCOUNT_ALREADY_CONNECTED')
        env=self.ring.seal(self.deployment,account,session.encode())
        record={'account':account,'key_id':env.key_id,'nonce':base64.b64encode(env.nonce).decode(),'ciphertext':base64.b64encode(env.ciphertext).decode()}
        tmp=self.root/('.'+secrets.token_hex(16))
        try:
            with os.fdopen(os.open(tmp,os.O_WRONLY|os.O_CREAT|os.O_EXCL,0o600),'w') as f:
                json.dump(record,f);f.flush();os.fsync(f.fileno())
            os.link(tmp,self.path) # no overwrite
            self.sync_directory()
        finally:
            tmp.unlink(missing_ok=True)
    def load(self):
        if (self.root/'personal-session.quarantine').exists():raise AuthError('ACCOUNT_QUARANTINED')
        with os.fdopen(os.open(self.path,os.O_RDONLY|os.O_NOFOLLOW|os.O_NONBLOCK),'rb') as f:
            info=os.fstat(f.fileno())
            if not stat.S_ISREG(info.st_mode) or info.st_uid!=os.getuid() or info.st_mode & 0o077 or info.st_size>100000:raise AuthError('INVALID_VAULT_FILE')
            raw=f.read(100001)
            if len(raw)>100000:raise AuthError('INVALID_VAULT_FILE')
        r=json.loads(raw);env=Envelope(r['key_id'],base64.b64decode(r['nonce'],validate=True),base64.b64decode(r['ciphertext'],validate=True))
        return r['account'],self.ring.open(self.deployment,r['account'],env).decode()
    def quarantine(self):
        marker=self.root/'personal-session.quarantine'
        try:
            with os.fdopen(os.open(marker,os.O_WRONLY|os.O_CREAT|os.O_EXCL,0o600),'w') as f:
                f.write('Local session quarantined; verify Telegram Devices before recovery.\n');f.flush();os.fsync(f.fileno())
        except FileExistsError:pass
        self.sync_directory()
    def delete(self):
        self.path.unlink(missing_ok=True)
        self.sync_directory()

class OwnerAuth:
    def __init__(self, adapter, vault, expected_phone, invitation, *, clock=time.monotonic):
        if not re.fullmatch(r'\+[1-9]\d{6,14}',expected_phone) or not re.fullmatch(r'[A-Za-z0-9_-]{43,128}',invitation): raise ValueError('Invalid owner configuration')
        self.adapter=adapter;self.vault=vault;self.phone=expected_phone;self.invite=invitation;self.clock=clock
        self.expires=clock()+300;self.stage='new';self.token='';self.lock=asyncio.Lock()
    async def dispatch(self, action, token, body):
        async with self.lock:
            if self.clock()>=self.expires:
                await self.abort();raise AuthError('EXPIRED')
            if action=='begin':
                if self.stage!='new' or not hmac.compare_digest(token,self.invite):raise AuthError('DENIED')
                if body.get('consent') is not True or body.get('phone')!=self.phone:raise AuthError('DENIED')
                if (self.vault.root/'personal-session.quarantine').exists():raise AuthError('ACCOUNT_QUARANTINED')
                if self.vault.path.exists():raise AuthError('ACCOUNT_ALREADY_CONNECTED')
                self.invite='';self.stage='starting'
                try: await asyncio.wait_for(self.adapter.begin(self.phone),30)
                except Exception:
                    await self.abort();raise AuthError('TELEGRAM_CODE_UNAVAILABLE') from None
                if self.clock()>=self.expires:
                    await self.abort();raise AuthError('EXPIRED')
                self.token=secrets.token_urlsafe(32);self.stage='code'
                return {'state':'code','challenge':self.token,'expires_in':max(0,int(self.expires-self.clock()))}
            if not self.token or not hmac.compare_digest(token,self.token):raise AuthError('DENIED')
            if action=='cancel':await self.abort();return {'state':'cancelled'}
            if action=='code' and self.stage=='code' and isinstance(body.get('code'),str) and re.fullmatch(r'[0-9]{4,8}',body['code']):
                self.stage='verifying'
                try: result=await asyncio.wait_for(self.adapter.code(body['code']),30)
                except Exception:
                    await self.abort();raise AuthError('CODE_REJECTED_OR_UNAVAILABLE') from None
                if result=='password':
                    if self.clock()>=self.expires:
                        await self.abort();raise AuthError('EXPIRED')
                    self.stage='password';return {'state':'password'}
            elif action=='password' and self.stage=='password' and isinstance(body.get('password'),str) and 0<len(body['password'])<=256:
                self.stage='verifying'
                try: result=await asyncio.wait_for(self.adapter.password(body['password']),30)
                except Exception:
                    await self.abort();raise AuthError('PASSWORD_REJECTED_OR_UNAVAILABLE') from None
            else: raise AuthError('INVALID_STATE')
            if result!='authorized' or self.clock()>=self.expires:
                await self.abort();raise AuthError('AUTHORIZATION_NOT_CONFIRMED')
            try:
                account,session=await asyncio.wait_for(self.adapter.identity(),15)
                if self.clock()>=self.expires:raise AuthError('EXPIRED')
                self.vault.save(account,session)
            except Exception:
                await self.abort();raise AuthError('SESSION_SAVE_FAILED_REVOKE_IN_TELEGRAM') from None
            self.stage='connected';self.token='';self.phone=''
            try:await self.adapter.close()
            except Exception:pass
            return {'state':'connected','account_id':account,'posting_enabled':False}
    async def abort(self):
        if self.stage not in ('connected','cancelled'):
            self.stage='cancelled';self.token='';self.invite='';self.phone=''
            try:await asyncio.wait_for(self.adapter.revoke(),10)
            except Exception:pass
            try:await self.adapter.close()
            except Exception:pass

class TelethonAdapter:
    def __init__(self, api_id, api_hash):
        from telethon import TelegramClient
        from telethon.sessions import StringSession
        self.client=TelegramClient(StringSession(),api_id,api_hash,request_retries=0,connection_retries=0,flood_sleep_threshold=0,receive_updates=False)
        self.phone=None;self.hash=None;self.expected=None
    async def begin(self,phone):
        self.phone=phone;self.expected=phone;await self.client.connect()
        response=await self.client.send_code_request(phone)
        self.hash=response.phone_code_hash
    async def code(self,code):
        from telethon.errors import SessionPasswordNeededError
        try:await self.client.sign_in(phone=self.phone,code=code,phone_code_hash=self.hash)
        except SessionPasswordNeededError:return 'password'
        finally:self.hash=None;self.phone=None
        return 'authorized'
    async def password(self,password):
        await self.client.sign_in(password=password);return 'authorized'
    async def identity(self):
        me=await self.client.get_me()
        if not me or me.bot or '+'+str(me.phone)!=self.expected:raise AuthError('PERSONAL_ACCOUNT_REQUIRED')
        return str(me.id),self.client.session.save()
    async def close(self):
        self.phone=None;self.hash=None;self.expected=None;await self.client.disconnect()
    async def revoke(self):
        if self.client.is_connected() and await self.client.is_user_authorized():await self.client.log_out()

async def serve(auth, host, port, context):
    # Bounded, one-request HTTP/1.1 over direct TLS, no redirects, no CORS or access logs.
    async def handle(reader,writer):
        async def respond(status,body):
            raw=json.dumps(body,separators=(',',':')).encode()
            writer.write(f'HTTP/1.1 {status} Response\r\nContent-Type: application/json\r\nCache-Control: no-store\r\nContent-Length: {len(raw)}\r\nConnection: close\r\n\r\n'.encode()+raw);await writer.drain()
        try:
            header=await asyncio.wait_for(reader.readuntil(b'\r\n\r\n'),5)
            if len(header)>4096:raise ValueError()
            lines=header.decode('ascii').split('\r\n');method,path,version=lines[0].split(' ')
            if method!='POST' or version!='HTTP/1.1' or path not in ('/begin','/code','/password','/cancel'):raise ValueError()
            headers={}
            for line in lines[1:]:
                if not line:continue
                k,v=line.split(':',1);k=k.lower()
                if k in headers:raise ValueError()
                headers[k]=v.strip()
            if 'transfer-encoding' in headers or 'origin' in headers or headers.get('content-type')!='application/json':raise ValueError()
            n=int(headers.get('content-length','0'))
            if not 0<n<=4096:raise ValueError()
            raw=await asyncio.wait_for(reader.readexactly(n),5);body=json.loads(raw)
            token=headers.get('authorization','')
            if not isinstance(body,dict) or not token.startswith('Bearer ') or len(token)>140:raise ValueError()
            result=await auth.dispatch(path[1:],token[7:],body);await respond(200,result)
        except AuthError as exc:await respond(403,{'error':str(exc)})
        except Exception:
            try:await respond(400,{'error':'INVALID_OR_UNAVAILABLE'})
            except Exception:pass
        finally:
            writer.close()
            try:await writer.wait_closed()
            except Exception:pass
    server=await asyncio.start_server(handle,host,port,ssl=context,limit=4096,ssl_handshake_timeout=5)
    async with server:
        while auth.stage not in ('connected','cancelled') and auth.clock()<auth.expires:await asyncio.sleep(.5)
        async with auth.lock:await auth.abort()
        await asyncio.sleep(1)

async def main():
    if os.environ.get('OWNER_PERSONAL_AUTH')!='explicit-owner-test':raise SystemExit('Disabled: owner-only staging authorization')
    env=os.environ;context=ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER);context.minimum_version=ssl.TLSVersion.TLSv1_2
    context.load_cert_chain(env['OWNER_TLS_CERT'],env['OWNER_TLS_KEY'])
    vault=LocalVault(env['OWNER_VAULT_DIR'],env['DEPLOYMENT_ID'],base64.b64decode(env['OWNER_VAULT_KEY'],validate=True))
    if vault.path.exists():raise SystemExit('Existing account: revoke via Telegram Devices before replacing')
    auth=OwnerAuth(TelethonAdapter(int(env['TELEGRAM_API_ID']),env['TELEGRAM_API_HASH']),vault,env['OWNER_PHONE'],env['OWNER_INVITATION'])
    try:await serve(auth,env.get('OWNER_BIND','127.0.0.1'),int(env.get('OWNER_PORT','8443')),context)
    finally:await auth.abort()

if __name__=='__main__':asyncio.run(main())

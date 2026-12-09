import asyncio, os, signal, uuid, json, urllib.request, urllib.error, random, logging, time
from urllib.parse import urlsplit
from dataclasses import dataclass
from .bot_pilot import BotPilot,Receipt
logging.basicConfig(level=logging.INFO, format='%(levelname)s %(message)s')
log=logging.getLogger('worker')
@dataclass(frozen=True)
class Config:
    url:str; secret:str; busy:int=10; idle:int=60; pilot:bool=False; personal:bool=False
    @classmethod
    def from_env(cls):
        mock=os.environ.get('DEV_MOCK')=='true'; pilot=os.environ.get('LIVE_BOT_PILOT')=='true'
        personal=os.environ.get('OWNER_PERSONAL_DELIVERY')=='explicit-owner-channel-test'
        if sum((mock,pilot,personal))!=1: raise ValueError('Choose exactly one explicit runtime mode')
        if personal and os.environ.get('OWNER_PERSONAL_MONITOR')=='explicit-owner-readonly-test':raise ValueError('Do not run two session clients')
        url=os.environ.get('API_BASE_URL','').rstrip('/'); u=urlsplit(url)
        if u.scheme!='https' or not u.hostname or u.username or u.password or u.query or u.fragment or u.path: raise ValueError('HTTPS API origin required')
        secret=os.environ.get('WORKER_AUTH_SECRET','')
        if len(secret)!=64 or any(c not in '0123456789abcdef' for c in secret): raise ValueError('Missing scoped worker secret')
        busy=int(os.environ.get('POLL_BUSY_SECONDS','10')); idle=int(os.environ.get('POLL_IDLE_SECONDS','60'))
        if not 10<=busy<=60 or not busy<=idle<=300: raise ValueError('Invalid polling limits')
        return cls(url,secret,busy,idle,pilot,personal)
class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self,*args,**kwargs): return None
class Api:
    def __init__(self,c): self.c=c; self.opener=urllib.request.build_opener(urllib.request.ProxyHandler({}),NoRedirect())
    async def post(self,path,body):
        def sync():
            r=urllib.request.Request(self.c.url+'/v1/internal'+path,data=json.dumps(body).encode(),headers={'Authorization':'Bearer '+self.c.secret,'Content-Type':'application/json','User-Agent':'NativeAutoPoster-Worker/10.2'},method='POST')
            with self.opener.open(r,timeout=15) as response:
                raw=response.read(256*1024+1)
                if len(raw)>256*1024: raise ValueError('API response exceeds limit')
                data=json.loads(raw)
                if not isinstance(data,dict): raise ValueError('Invalid API response')
                return data
        return await asyncio.to_thread(sync)
    async def media(self,path,body,item):
        def sync():
            r=urllib.request.Request(self.c.url+'/v1/internal'+path,data=json.dumps(body).encode(),headers={'Authorization':'Bearer '+self.c.secret,'Content-Type':'application/json','User-Agent':'NativeAutoPoster-Worker/10.2'},method='POST')
            with self.opener.open(r,timeout=15) as response:
                if response.headers.get('Content-Type')!=item['mime']:raise ValueError('Attachment type mismatch')
                raw=response.read(item['size_bytes']+1)
                if len(raw)!=item['size_bytes']:raise ValueError('Attachment length mismatch')
                return raw
        return await asyncio.to_thread(sync)
class MockAdapter:
    async def execute(self,job):
        if job.get('adapter')!='mock': raise ValueError('Non-mock delivery refused')
        return 'simulated'
async def process(api,adapter,context,job):
    jid=str(uuid.UUID(job['id'])); payload={**context,'attempt_id':job['attempt_id']}
    data=await api.post(f'/jobs/{jid}/start',payload)
    if isinstance(adapter,BotPilot) or getattr(adapter,'owner_delivery',False):
        async def authorize():
            return (await api.post(f'/jobs/{jid}/authorize-send',payload)).get('authorized') is True
        async def fetch_media(item):return await api.media(f'/jobs/{jid}/media',{**payload,'media_id':item['id']},item)
        outcome=await adapter.execute(data,authorize,fetch_media)
        if not isinstance(outcome,Receipt):raise ValueError('Invalid live receipt')
        await acknowledge(api,f'/jobs/{jid}/result',{**payload,'outcome':outcome.outcome,'message_id':outcome.message_id,'retry_after':outcome.retry_after,'disable_target':outcome.disable,**({'message_ids':list(outcome.message_ids)} if outcome.message_ids else {})})
        return
    outcome=await adapter.execute(data)
    if outcome!='simulated': raise ValueError('Only simulated outcome allowed')
    # Retry only the idempotent result acknowledgement, never start or execute again.
    await acknowledge(api,f'/jobs/{jid}/result',{**payload,'outcome':outcome})
async def acknowledge(api,path,payload):
    for attempt in range(2):
        try: return await api.post(path,payload)
        except urllib.error.HTTPError as exc:
            if exc.code not in (500,502,503,504) or attempt: raise
        except OSError:
            if attempt: raise
        await asyncio.sleep(1)
async def wait_with_heartbeat(api,context,stop,seconds):
    # Honor the configured idle interval while keeping lease heartbeat bounded.
    end=time.monotonic()+seconds
    while not stop.is_set():
        remaining=end-time.monotonic()
        if remaining<=0: return
        try: await asyncio.wait_for(stop.wait(),timeout=min(45,remaining))
        except TimeoutError:
            if end-time.monotonic()>0: await api.post('/heartbeat',context)
def next_poll_delay(base,now_monotonic,deadlines):
    # Wake for permission refresh even when idle polling is configured for 300s.
    # A minimum delay avoids spinning if a refresh already became due.
    return max(0.1,min([base]+[d-now_monotonic for d in deadlines]))
async def run(config,stop):
    monitor=None
    if os.environ.get('OWNER_PERSONAL_MONITOR')=='explicit-owner-readonly-test':
        from .personal_status import PersonalMonitor
        monitor=PersonalMonitor.from_env()
    if config.personal:
        from .personal_delivery import OwnerDelivery
    api=Api(config); adapter=BotPilot(os.environ.get('TELEGRAM_BOT_TOKEN',''),os.environ.get('LIVE_BOT_ID',''),os.environ.get('LIVE_BOT_CHAT_ID',''),api.opener,os.environ.get('LIVE_BOT_MEDIA')=='true') if config.pilot else OwnerDelivery.from_env() if config.personal else MockAdapter(); instance=str(uuid.uuid4()); context={'instance_id':instance}
    while not stop.is_set():
        try:
            lease=await api.post('/lease/acquire',context); context['fence']=lease['generation']; log.info('Worker lease acquired (%s)', 'single-channel bot pilot' if config.pilot else 'owner personal pilot' if config.personal else 'mock'); next_sync=0; next_monitor=0
            while not stop.is_set():
                await api.post('/heartbeat',context)
                if monitor is not None and time.monotonic()>=next_monitor:
                    report=await monitor.check()
                    await api.post('/personal/status',{**context,**report});next_monitor=time.monotonic()+300
                if (config.pilot or config.personal) and time.monotonic()>=next_sync:
                    await adapter.sync(api,context);next_sync=time.monotonic()+300
                    await api.post('/heartbeat',context)
                jobs=(await api.post('/jobs/claim',{**context,'limit':1}))['items']
                for job in jobs:
                    if stop.is_set(): break
                    await process(api,adapter,context,job)
                deadlines=([next_sync] if config.pilot or config.personal else [])+([next_monitor] if monitor is not None else [])
                await wait_with_heartbeat(api,context,stop,next_poll_delay((config.busy if jobs else config.idle)+random.random(),time.monotonic(),deadlines))
        except (OSError,ValueError,KeyError,TypeError):
            log.warning('Worker unavailable or lease lost; backing off')
            try: await asyncio.wait_for(stop.wait(),timeout=60)
            except TimeoutError: pass
async def main():
    try: config=Config.from_env()
    except ValueError as e: log.error('%s',e); return 2
    stop=asyncio.Event(); loop=asyncio.get_running_loop()
    for sig in (signal.SIGINT,signal.SIGTERM):
        try: loop.add_signal_handler(sig,stop.set)
        except NotImplementedError: pass
    try:await run(config,stop)
    except (ValueError,KeyError,ImportError):log.error('Invalid or unavailable worker configuration');return 2
    return 0
if __name__=='__main__': raise SystemExit(asyncio.run(main()))

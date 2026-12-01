"""Owner-only read-only session verification. No login, discovery export or sends.
The edge receives only coarse health status, never identity, session or chat metadata.
"""
import asyncio, base64, os, re
from .personal_auth import LocalVault

STATES={'missing','verified','unauthorized','identity_mismatch','unavailable','quarantined'}
TARGETS={'not_checked','owned','not_confirmed'}

class ReadOnlyTelegram:
    def __init__(self, session, api_id, api_hash):
        from telethon import TelegramClient
        from telethon.sessions import StringSession
        self.client=TelegramClient(StringSession(session),api_id,api_hash,request_retries=0,connection_retries=0,auto_reconnect=False,flood_sleep_threshold=0,receive_updates=False)
    async def identity(self):
        await self.client.connect()
        if not await self.client.is_user_authorized():return None
        me=await self.client.get_me()
        if not me or me.bot:return None
        return str(me.id)
    async def owns_target(self,target):
        # Only inspect a configured channel; never export the dialog list.
        from telethon.tl.types import Channel
        async for dialog in self.client.iter_dialogs(limit=100):
            if str(dialog.id)==target:
                entity=dialog.entity
                return isinstance(entity,Channel) and entity.broadcast is True and entity.creator is True
        return False
    async def close(self):await self.client.disconnect()

class PersonalMonitor:
    def __init__(self,vault,factory,target=None):
        if target is not None and not re.fullmatch(r'-100[0-9]{3,13}',target):raise ValueError('Invalid owned channel ID')
        self.vault=vault;self.factory=factory;self.target=target
        self.cooldown_until=0
    async def check(self):
        import time
        if self.cooldown_until>time.monotonic():return self.report('unavailable')
        client=None
        try:
            if (self.vault.root/'personal-session.quarantine').exists():return self.report('quarantined')
            if not self.vault.path.exists():return self.report('missing')
            account,session=self.vault.load()
            if not re.fullmatch(r'[1-9][0-9]{0,19}',account):return self.report('identity_mismatch')
            client=self.factory(session)
            actual=await asyncio.wait_for(client.identity(),15)
            if actual is None:
                self.vault.quarantine();return self.report('unauthorized')
            if actual!=account:
                self.vault.quarantine();return self.report('identity_mismatch')
            if not self.target:return self.report('verified')
            owned=await asyncio.wait_for(client.owns_target(self.target),20)
            return self.report('verified','owned' if owned is True else 'not_confirmed')
        except Exception as exc:
            # Never log raw Telegram errors/session values; honor flood wait conservatively.
            delay=getattr(exc,'seconds',None)
            if type(delay) is int and delay>0:self.cooldown_until=time.monotonic()+delay
            return self.report('unavailable')
        finally:
            if client is not None:
                try:await asyncio.wait_for(client.close(),5)
                except Exception:pass
    @staticmethod
    def report(state,target='not_checked'):
        return {'state':state,'target_state':target}
    @classmethod
    def from_env(cls):
        if os.environ.get('OWNER_PERSONAL_MONITOR')!='explicit-owner-readonly-test':return None
        e=os.environ
        vault=LocalVault(e['OWNER_VAULT_DIR'],e['DEPLOYMENT_ID'],base64.b64decode(e['OWNER_VAULT_KEY'],validate=True))
        api_id=int(e['TELEGRAM_API_ID']);api_hash=e['TELEGRAM_API_HASH']
        if api_id<=0 or not re.fullmatch(r'[a-fA-F0-9]{32}',api_hash):raise ValueError('Invalid Telegram application configuration')
        return cls(vault,lambda session:ReadOnlyTelegram(session,api_id,api_hash),e.get('OWNER_MONITOR_CHANNEL_ID') or None)

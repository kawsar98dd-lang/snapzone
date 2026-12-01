"""Owner-only explicit session revocation. Stop auth and posting processes first.
No login or account discovery. On any uncertainty leave the vault quarantined.
"""
import argparse, asyncio, base64, json, os, re
from .personal_auth import LocalVault


class TelegramLogout:
    def __init__(self, session, api_id, api_hash):
        from telethon import TelegramClient
        from telethon.sessions import StringSession
        self.client=TelegramClient(StringSession(session),api_id,api_hash,request_retries=0,connection_retries=0,auto_reconnect=False,flood_sleep_threshold=0,receive_updates=False)
    async def identity(self):
        await self.client.connect()
        if not await self.client.is_user_authorized():return None
        me=await self.client.get_me()
        if not me or me.bot:raise ValueError('Unexpected identity')
        return str(me.id)
    async def logout(self):return await self.client.log_out()
    async def close(self):await self.client.disconnect()


async def disconnect(vault, expected_user, factory):
    if not isinstance(expected_user,str) or not re.fullmatch(r'[1-9][0-9]{0,19}',expected_user):raise ValueError('Expected owner ID required')
    result={'state':'manual_review','remote_acknowledged':False,'local_session_removed':False,'quarantined':True,'edge_revocation_required':True}
    client=None
    try:
        if (vault.root/'personal-session.quarantine').exists():return result
        if not vault.path.exists():
            vault.quarantine();return {**result,'state':'no_local_session'}
        account,session=vault.load()
        vault.quarantine() # durable gate before opening a network connection
        if account!=expected_user:return {**result,'state':'identity_mismatch'}
        client=factory(session)
        actual=await asyncio.wait_for(client.identity(),20)
        if actual is not None and actual!=expected_user:return {**result,'state':'identity_mismatch'}
        if actual is None:
            # Unauthorized response is not independent Telegram Devices verification.
            state='already_unauthorized'
        else:
            if await asyncio.wait_for(client.logout(),20) is not True:return result
            state='logout_acknowledged'
            result['remote_acknowledged']=True
        vault.delete()
        return {**result,'state':state,'local_session_removed':True}
    except Exception:
        # Preserve the encrypted vault on uncertain failure. Do not retry automatically.
        try:vault.quarantine()
        except Exception:return {**result,'state':'local_quarantine_failed','quarantined':False}
        return result
    finally:
        if client is not None:
            try:await asyncio.wait_for(client.close(),5)
            except Exception:pass


def main():
    p=argparse.ArgumentParser(description=__doc__);p.add_argument('--worker-stopped-confirmed',action='store_true',required=True);p.add_argument('--owner-user-id',required=True);a=p.parse_args()
    try:
        e=os.environ;api_id=int(e['TELEGRAM_API_ID']);api_hash=e['TELEGRAM_API_HASH']
        if api_id<=0 or not re.fullmatch(r'[a-fA-F0-9]{32}',api_hash):raise ValueError()
        vault=LocalVault(e['OWNER_VAULT_DIR'],e['DEPLOYMENT_ID'],base64.b64decode(e['OWNER_VAULT_KEY'],validate=True))
        result=asyncio.run(disconnect(vault,a.owner_user_id,lambda session:TelegramLogout(session,api_id,api_hash)))
        print(json.dumps(result,sort_keys=True))
        return 0 if result['state'] in ('already_unauthorized','logout_acknowledged','no_local_session') else 1
    except Exception:
        print('Disconnect failed; keep worker stopped and review Telegram Devices.');return 1

if __name__=='__main__':raise SystemExit(main())

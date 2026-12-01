"""Offline-only, deterministic development manifest generator. No provider calls."""
import argparse,json,re,pathlib,uuid

def generate(slug,dbid,ram=512,bucket=None,bot_id=None,chat_id=None,media=False,owner_user=None,owner_chat=None,owner_media=False):
    if not re.fullmatch(r'[a-z][a-z0-9-]{2,30}',slug) or slug.endswith('-'): raise ValueError('Invalid deployment slug')
    if not 256<=ram<=4096: raise ValueError('RAM out of range')
    dbid=str(uuid.UUID(dbid))
    result={'name':f'ap-{slug}-api','main':'../edge-api/src/index.ts','compatibility_date':'2026-11-30','d1_databases':[{'binding':'DB','database_name':f'ap-{slug}-db','database_id':dbid,'migrations_dir':'../migrations'}],'vars':{'DEPLOYMENT_ID':slug,'DEV_MOCK':'false','LIVE_BOT_MEDIA':'false','OWNER_PERSONAL_MONITOR':'false','OWNER_PERSONAL_DELIVERY':'false','OWNER_PERSONAL_MEDIA':'false'},'triggers':{'crons':['* * * * *']}}

    if bot_id is not None or chat_id is not None:
        if not isinstance(bot_id,str) or not isinstance(chat_id,str) or not re.fullmatch(r'[1-9][0-9]{0,15}',bot_id) or not re.fullmatch(r'-100[0-9]{3,13}',chat_id) or int(bot_id)>2**53-1 or abs(int(chat_id))>2**53-1:raise ValueError('Both valid public pilot IDs required')
        result['vars'].update({'LIVE_BOT_PILOT':'true','LIVE_BOT_ID':bot_id,'LIVE_BOT_CHAT_ID':chat_id})
    else:result['vars']['LIVE_BOT_PILOT']='false'
    if owner_user is not None or owner_chat is not None:
        if bot_id is not None or chat_id is not None or media:raise ValueError('Personal pilot is mutually exclusive')
        if not isinstance(owner_user,str) or not isinstance(owner_chat,str) or not re.fullmatch(r'[1-9][0-9]{0,15}',owner_user) or not re.fullmatch(r'-100[0-9]{3,13}',owner_chat) or int(owner_user)>2**53-1 or abs(int(owner_chat))>2**53-1:raise ValueError('Both valid owner pilot IDs required')
        result['vars'].update({'OWNER_PERSONAL_DELIVERY':'true','OWNER_PERSONAL_USER_ID':owner_user,'OWNER_PERSONAL_CHANNEL_ID':owner_chat})
    if bucket is not None:
        if not re.fullmatch(r'[a-z0-9][a-z0-9-]{1,61}[a-z0-9]',bucket): raise ValueError('Invalid R2 bucket name')
        result['r2_buckets']=[{'binding':'MEDIA','bucket_name':bucket}]
    if owner_media:
        if not bucket or not owner_user or not owner_chat or media:raise ValueError('Owner media requires private bucket and pinned owner/channel')
        result['vars']['OWNER_PERSONAL_MEDIA']='true'
    if media:
        if not bucket or not bot_id or not chat_id:raise ValueError('Media pilot requires bucket and pinned channel')
        result['vars']['LIVE_BOT_MEDIA']='true'
    return result

def bootstrap_sql(slug,mode="personal"):
    # This does not create a cloud resource. The single deployment starts paused.
    if not re.fullmatch(r'[a-z][a-z0-9-]{2,30}',slug) or slug.endswith('-'): raise ValueError('Invalid deployment slug')
    if mode not in ("personal","customer"):raise ValueError("Invalid deployment mode")
    return f"INSERT INTO deployment(id,mode,paused,created_at) VALUES('{slug}','{mode}',1,CAST(strftime('%s','now') AS INTEGER)) ON CONFLICT(id) DO NOTHING;\n"

def worker_profile(ram):
    if type(ram)!=int or not 256<=ram<=4096:raise ValueError('RAM out of range')
    return {'ram_mib':ram,'cpu_limit':0.75,'architectures':['linux/amd64','linux/arm64'],'verified':False,'dev_mock':False}

def main():
    p=argparse.ArgumentParser();p.add_argument('--slug',required=True);p.add_argument('--customer-workspace',action='store_true',help='Offline licensed workspace only; no live delivery');p.add_argument('--database-id',required=True);p.add_argument('--ram',type=int,default=512);p.add_argument('--bucket');p.add_argument('--output',default='generated');p.add_argument('--pilot-bot-id');p.add_argument('--pilot-chat-id');p.add_argument('--pilot-media',action='store_true');p.add_argument('--owner-user-id');p.add_argument('--owner-channel-id');p.add_argument('--owner-media',action='store_true');a=p.parse_args();config=generate(a.slug,a.database_id,a.ram,a.bucket,a.pilot_bot_id,a.pilot_chat_id,a.pilot_media,a.owner_user_id,a.owner_channel_id,a.owner_media)
    if a.customer_workspace and (a.pilot_bot_id or a.pilot_chat_id or a.owner_user_id or a.owner_channel_id or a.pilot_media or a.owner_media):p.error('Customer workspace cannot enable delivery pilots')
    out=pathlib.Path(a.output);out.mkdir(parents=True,exist_ok=True)
    path=out/'wrangler.json';content=json.dumps(config,indent=2)+'\n'
    # Generated config is for review; main and migration paths relative to generated config directory (default generated/ under repo root).
    if path.exists() and path.read_text()!=content: raise SystemExit('Existing config differs; choose a fresh output directory')
    profile=out/'worker-profile.json';profile_data=worker_profile(a.ram);profile_data['workspace_mode']='customer' if a.customer_workspace else 'personal';profile_data.update({'live_bot_pilot':bool(a.pilot_bot_id),'pilot_bot_id':a.pilot_bot_id,'pilot_chat_id':a.pilot_chat_id,'live_bot_media':a.pilot_media,'owner_personal_pilot':bool(a.owner_user_id),'owner_user_id':a.owner_user_id,'owner_channel_id':a.owner_channel_id,'owner_personal_media':a.owner_media});profile_content=json.dumps(profile_data,indent=2)+'\n'
    if profile.exists() and profile.read_text()!=profile_content:raise SystemExit('Existing worker profile differs; choose a fresh output directory')
    seed=out/'bootstrap.sql';seed_content=bootstrap_sql(a.slug,"customer" if a.customer_workspace else "personal")
    if seed.exists() and seed.read_text()!=seed_content:raise SystemExit('Existing bootstrap differs; choose a fresh output directory')
    path.write_text(content);profile.write_text(profile_content);seed.write_text(seed_content);print('Offline manifest and paused bootstrap generated; no deploy or credentials created.')
if __name__=='__main__':main()

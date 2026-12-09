"""First staging deployment only. No credentials printed, no deletion or live flags."""
import json, os, pathlib, re, sqlite3, sys, time, urllib.error, urllib.request
ROOT = pathlib.Path(__file__).resolve().parents[1]

def require(ok, msg):
    if not ok:
        raise SystemExit(msg)

def config():
    c = json.loads((ROOT/'generated/wrangler.json').read_text())
    require(c['name']=='ap-native-staging-api' and c['vars']['DEPLOYMENT_ID']=='native-staging', 'Wrong staging target')
    require(set(c['vars'])=={'DEPLOYMENT_ID','DEV_MOCK','LIVE_BOT_MEDIA','OWNER_PERSONAL_MONITOR','OWNER_PERSONAL_DELIVERY','OWNER_PERSONAL_MEDIA','LIVE_BOT_PILOT'} and all(v=='false' for k,v in c['vars'].items() if k!='DEPLOYMENT_ID'), 'Live or mock flags forbidden')
    require('r2_buckets' not in c and len(c['d1_databases'])==1, 'Unexpected bindings')
    db=c['d1_databases'][0]
    require(db['binding']=='DB' and db['database_name']=='ap-native-staging-db', 'Wrong database target')
    return c,db

def local():
    config()
    with sqlite3.connect(':memory:') as db:
        paths=sorted((ROOT/'migrations').glob('*.sql'))
        require(len(paths)==14, 'Unexpected migration count')
        for p in paths: db.executescript(p.read_text())
        seed=(ROOT/'generated/bootstrap.sql').read_text()
        db.executescript(seed); db.executescript(seed)
        require(db.execute('SELECT id,mode,paused FROM deployment').fetchall()==[('native-staging','personal',1)], 'Bootstrap not paused or not idempotent')
        require(not db.execute('PRAGMA foreign_key_check').fetchall(), 'Foreign key check failed')
    print('Local SQLite: 14 migrations, paused bootstrap and repeat seed verified.')

def request(path, data=None):
    aid=os.getenv('CLOUDFLARE_ACCOUNT_ID','')
    token=os.getenv('CLOUDFLARE_API_TOKEN','')
    require(re.fullmatch(r'[0-9a-fA-F]{32}',aid) and token, 'Cloudflare secrets missing or invalid')
    req=urllib.request.Request('https://api.cloudflare.com/client/v4/accounts/'+aid+path, data=None if data is None else json.dumps(data).encode(), headers={'Authorization':'Bearer '+token,'Content-Type':'application/json'})
    try:
        with urllib.request.urlopen(req,timeout=30) as r: obj=json.load(r)
    except urllib.error.HTTPError as e:
        raise SystemExit(f'Cloudflare API request failed: HTTP {e.code}; inspect dashboard and permissions.') from None
    require(obj.get('success') is True, 'Cloudflare API returned failure')
    if path=='/workers/scripts':
        meta=obj.get('result_info') or {}
        require(meta.get('total_pages',1)<=1 and not meta.get('cursor') and meta.get('total_count',len(obj['result']))==len(obj['result']), 'Worker list is incomplete; manual review required')
    return obj['result']

def query(db,sql):
    result=request('/d1/database/'+db['database_id']+'/query',{'sql':sql})
    require(isinstance(result,list) and len(result)==1 and result[0].get('success') is True, 'D1 query failed')
    return result[0]['results']

def subdomain():
    s=os.getenv('WORKERS_SUBDOMAIN','')
    require(re.fullmatch(r'[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?',s), 'Set the workers.dev account subdomain in workflow input')
    return s

def preflight():
    c,db=config(); subdomain()
    info=request('/d1/database/'+db['database_id'])
    require(info.get('uuid')==db['database_id'] and info.get('name')==db['database_name'], 'D1 identity mismatch')
    # List scripts before writing; require a complete unpaginated response or fail closed.
    scripts=request('/workers/scripts')
    require(isinstance(scripts,list) and len(scripts)<100, 'Cannot safely verify existing Worker list')
    require(not any(x.get('id')==c['name'] for x in scripts), 'Worker already exists. Stop for manual review; do not overwrite.')
    rows=query(db,"SELECT name FROM sqlite_master WHERE type IN ('table','view','trigger') AND substr(name,1,7)<>'sqlite_' AND substr(name,1,4)<>'_cf_'")
    require(not rows,'D1 is not empty. Stop for manual review; no changes made by this preflight.')
    print('Remote preflight verified expected database, no application schema and no matching Worker.')

def database():
    _,db=config()
    require(query(db,'SELECT id,mode,paused FROM deployment')==[{'id':'native-staging','mode':'personal','paused':1}], 'Remote deployment is not exactly one paused personal workspace')
    require(query(db,'SELECT count(*) AS n FROM d1_migrations')==[{'n':14}], 'Remote migration count is not 14')
    print('Remote database: 14 recorded migrations and one paused workspace.')

def health():
    c,_=config(); url='https://'+c['name']+'.'+subdomain()+'.workers.dev'
    for _ in range(6):
        try:
            with urllib.request.urlopen(url+'/v1/health',timeout=10) as r: h=json.load(r)
            require(h.get('version')=='10.2.0-ui-review-dev' and h.get('production_ready') is False and h.get('live_telegram') is False and h.get('bot_pilot_enabled') is False and h.get('owner_personal_delivery_enabled') is False,'Unexpected health status')
            print('Staging public health passed: '+url)
            return
        except (OSError, ValueError): time.sleep(5)
    raise SystemExit('Health check failed; inspect Worker URL/subdomain and dashboard. Do not retry first deployment blindly.')

if __name__=='__main__':
    actions={'local':local,'preflight':preflight,'database':database,'health':health}
    require(len(sys.argv)==2 and sys.argv[1] in actions,'Invalid action')
    actions[sys.argv[1]]()

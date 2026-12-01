"""Read-only verification of a deployed single-channel staging pilot.
No send, login, enrollment, deployment, or secret output. It does not certify production.
"""
import argparse,json,os,re,sys,urllib.request,urllib.error,uuid
from urllib.parse import urlsplit

class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self,*args,**kwargs):return None

class Client:
    def __init__(self,origin,token):
        u=urlsplit(origin)
        if u.scheme!='https' or not u.hostname or u.username or u.password or u.path not in ('','/') or u.query or u.fragment:raise ValueError('HTTPS API origin required')
        if not re.fullmatch('[a-f0-9]{64}',token):raise ValueError('Temporary enrolled device access token required')
        self.origin=origin.rstrip('/');self.token=token;self.opener=urllib.request.build_opener(urllib.request.ProxyHandler({}),NoRedirect())
    def get(self,path):
        req=urllib.request.Request(self.origin+'/v1'+path,headers={'Authorization':'Bearer '+self.token,'Accept':'application/json'},method='GET')
        try:
            with self.opener.open(req,timeout=15) as response:raw=response.read(262145)
            if len(raw)>262144:raise ValueError('Response exceeds limit')
            data=json.loads(raw)
            if not isinstance(data,dict):raise ValueError('Invalid response')
            return data
        except (OSError,ValueError):raise ValueError('Read-only API check failed') from None

def inspect(client,chat_id,job_id=None,mode="bot",expected_receipts=None):
    if mode not in ("bot","personal") or (expected_receipts is not None and (job_id is None or type(expected_receipts) is not int or not 1<=expected_receipts<=4)):raise ValueError("Invalid verification mode or receipt count")
    if not re.fullmatch(r'-100[0-9]{3,13}',chat_id) or abs(int(chat_id))>2**53-1:raise ValueError('Invalid authorized channel ID')
    if job_id is not None:job_id=str(uuid.UUID(job_id))
    health=client.get('/health');runtime=client.get('/system/health');readiness=client.get('/system/readiness');accounts=client.get('/accounts');groups=client.get('/groups')
    account_type='bot' if mode=='bot' else 'owner_personal'
    flag='bot_pilot_enabled' if mode=='bot' else 'owner_personal_delivery_enabled'
    bots=[a for a in accounts.get('items',[]) if a.get('status')==account_type]
    targets=[g for g in groups.get('items',[]) if g.get('peer_id')==chat_id and g.get('peer_type')=='channel' and g.get('permission')=='allowed' and g.get('enabled')==1 and g.get('removed_at') is None and any(a.get('id')==g.get('account_id') for a in bots)]
    checks={'pilot_configured':health.get(flag) is True and runtime.get(flag) is True,'demo_disabled':runtime.get('demo_enabled') is False,'worker_online':runtime.get('worker_online') is True,'authorized_channel_enabled':len(targets)==1,'configuration_ready':readiness.get('configuration_checks_passed') is True and readiness.get('mode')==('bot_pilot' if mode=='bot' else 'owner_personal')}
    receipt=None;receipt_ids=[]
    if job_id:
        detail=client.get('/jobs/'+job_id+'/detail');jobs=[detail['job']];attempts=detail['attempts']
        for j in jobs:
            if j.get('id')!=job_id or j.get('state')!='sent' or not any(g.get('id')==j.get('group_id') and g.get('account_id')==j.get('account_id') for g in targets):continue
            mid=j.get('delivery_message_id')
            if isinstance(mid,str) and re.fullmatch('[1-9][0-9]{0,15}',mid) and any(a.get('telegram_message_id')==mid and a.get('finished_at') is not None and a.get('outcome')=='sent' for a in attempts):
                raw=j.get('delivery_message_ids')
                try:ids=json.loads(raw) if isinstance(raw,str) else ([mid] if raw is None else raw)
                except ValueError:continue
                if not isinstance(ids,list) or not 1<=len(ids)<=4 or ids[0]!=mid or any(not isinstance(x,str) or not re.fullmatch('[1-9][0-9]{0,15}',x) for x in ids) or len(set(ids))!=len(ids):continue
                if expected_receipts is not None and len(ids)!=expected_receipts:continue
                receipt=mid;receipt_ids=ids
        checks['matching_stored_receipt']=receipt is not None
    return {'scope':'single_authorized_channel_bot_pilot' if mode=='bot' else 'single_owned_channel_personal_pilot','checks':checks,'checks_passed':all(checks.values()),'stored_message_id':receipt,'stored_message_ids':receipt_ids,'independent_telegram_delivery_verified':False,'personal_account_login_verified':False,'production_ready':False}

def main():
    p=argparse.ArgumentParser(description=__doc__);p.add_argument('--origin',required=True);p.add_argument('--chat-id',required=True);p.add_argument('--job-id');p.add_argument('--mode',choices=['bot','personal'],default='bot');p.add_argument('--expected-receipts',type=int);a=p.parse_args()
    try:r=inspect(Client(a.origin,os.environ.get('STAGING_ACCESS_TOKEN','')),a.chat_id,a.job_id,a.mode,a.expected_receipts)
    except (ValueError,KeyError,TypeError,AttributeError):print(json.dumps({'checks_passed':False,'production_ready':False,'error':'Invalid configuration or unavailable staging API'}));return 2
    print(json.dumps(r,indent=2));return 0 if r['checks_passed'] else 1
if __name__=='__main__':sys.exit(main())

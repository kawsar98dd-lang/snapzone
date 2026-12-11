import {readFileSync} from 'node:fs';
import {pathToFileURL} from 'node:url';
import {verifyFirstRuntime} from './runtime-readiness.mjs';
import {prepareRuntimeCandidate,metadata} from './prepare-runtime-candidate.mjs';
const uuid=/^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/;
const names=['nap-commercial-admin','nap-commercial-customer'];
export function singleActiveVersion(result){
 const v=result?.deployments?.[0]?.versions;
 if(!Array.isArray(v)||v.length!==1||v[0].percentage!==100||!uuid.test(v[0].version_id??''))throw Error('ACTIVE_VERSION');
 return v[0].version_id;
}
export function uploadMetadata(config){
 if(!names.includes(config.name)||config.workers_dev!==false||config.preview_urls!==false||Object.hasOwn(config,'routes')||config.vars[config.name.endsWith('-admin')?'ADMIN_ENABLED':'CUSTOMER_ENABLED']!=='false')throw Error('CONFIG');
 const db=config.d1_databases[0];
 return {main_module:'worker.mjs',compatibility_date:config.compatibility_date,bindings:[
 ...Object.entries(config.vars).map(([name,text])=>({name,text,type:'plain_text'})),
 {name:db.binding,type:'d1',id:db.database_id},
 ...config.secrets.required.map(name=>({name,type:'inherit',version_id:'latest'})),
 ...(config.ratelimits??[]).map(b=>({...b,type:'ratelimit'}))
 ],annotations:{'workers/message':'TGPostOne disabled runtime candidate; no traffic deployment'}};
}
export function verifyBindings(actual,expected){
 if(!Array.isArray(actual)||actual.length!==expected.length||new Set(actual.map(b=>b.name)).size!==expected.length)throw Error('VERSION_BINDINGS');
 for(const e of expected){
  const a=actual.find(b=>b.name===e.name);
  if(!a||a.type!==(e.type==='inherit'?'secret_text':e.type))throw Error('VERSION_BINDINGS');
  if(e.type==='plain_text'&&a.text!==e.text)throw Error('VERSION_VAR');
  if(e.type==='d1'&&(a.id??a.database_id)!==e.id)throw Error('VERSION_D1');
  if(e.type==='ratelimit'&&(String(a.namespace_id)!==e.namespace_id||a.simple?.limit!==e.simple.limit||a.simple?.period!==e.simple.period))throw Error('VERSION_RATE');
 }
 return true;
}
export async function uploadDisabledVersions(input,bundles,request=fetch,preflight=verifyFirstRuntime){
 if(!/^[a-f0-9]{32}$/.test(input.accountId??'')||!input.token||/\s/.test(input.token))throw Error('CONFIG');
 let stage='PLAN';
 const plan=await prepareRuntimeCandidate(input);
 const root='https://api.cloudflare.com/client/v4/accounts/'+input.accountId+'/workers/scripts';
 async function call(path,form){
  const r=await request(root+path,{method:form?'POST':'GET',headers:{Authorization:'Bearer '+input.token},...(form?{body:form}:{}),redirect:'error',signal:AbortSignal.timeout(30000)});
  if(!r.ok)throw Error('HTTP_'+r.status);
  const j=await r.json();if(j.success!==true||j.result==null)throw Error('API');
  if(path===''&&(j.result_info?.total_pages>1||j.result_info?.total_count>j.result.length))throw Error('INCOMPLETE_LIST');
  return j.result;
 }
 const active=async name=>singleActiveVersion(await call('/'+name+'/deployments'));
 const latest=async name=>{const id=(await call('/'+name+'/versions')).items?.[0]?.id;if(!uuid.test(id??''))throw Error('LATEST_VERSION');return id;};
 const detail=async(name,id)=>{const v=await call('/'+name+'/versions/'+id);if(v.id!==id)throw Error('VERSION_ID');return v.resources?.bindings;};
 try{
  stage='LIVE_PREFLIGHT';await preflight(input,request,undefined,'provisioned');
  stage='NAMESPACE_SCAN';
  const scripts=await call('');
  if(!Array.isArray(scripts)||scripts.some(x=>typeof x.id!=='string'||!/^[a-z0-9_-]+$/.test(x.id))||new Set(scripts.map(x=>x.id)).size!==scripts.length||names.some(n=>!scripts.some(s=>s.id===n)))throw Error('SCRIPT_LIST');
  for(const {id} of scripts){
   const settings=await call('/'+id+'/settings');
   if(!Array.isArray(settings.bindings))throw Error('BINDING_LIST');
   if(settings.bindings.some(b=>b.type==='ratelimit'&&(b.namespace_id==null||String(b.namespace_id)===metadata.rateLimitNamespace)))throw Error('RATE_NAMESPACE');
  }
  const before={},expected={},source={};
  for(const role of ['admin','customer']){
   stage=role.toUpperCase()+'_BASELINE';
   const cfg=plan[role],name=cfg.name;
   before[role]=await active(name);
   if(await latest(name)!==before[role])throw Error('UNDEPLOYED_VERSION');
   expected[role]=uploadMetadata(cfg);
   const old=expected[role].bindings.filter(b=>b.type!=='ratelimit'&&b.name!=='LEASE_KEY_ID');
   verifyBindings(await detail(name,before[role]),old);
   source[role]=bundles[role];
   if(typeof source[role]!=='string'||source[role].length<100||source[role].length>3000000)throw Error('BUNDLE');
  }
  const receipt={};
  for(const role of ['admin','customer']){
   stage=role.toUpperCase()+'_UPLOAD';
   const name=plan[role].name;
   if(await active(name)!==before[role]||await latest(name)!==before[role])throw Error('VERSION_DRIFT');
   const form=new FormData();
   form.append('metadata',new Blob([JSON.stringify(expected[role])],{type:'application/json'}));
   form.append('worker.mjs',new Blob([source[role]],{type:'application/javascript+module'}),'worker.mjs');
   const created=await call('/'+name+'/versions?bindings_inherit=strict',form);
   if(!uuid.test(created.id??'')||created.id===before[role])throw Error('UPLOAD_ID');
   receipt[role]={activeVersion:before[role],uploadedVersion:created.id};
   stage=role.toUpperCase()+'_READBACK';
   verifyBindings(await detail(name,created.id),expected[role].bindings);
   if(await active(name)!==before[role]||await latest(name)!==created.id)throw Error('TRAFFIC_OR_VERSION_DRIFT');
  }
  stage='FINAL_REVIEW';
  for(const role of ['admin','customer']){
   const name=plan[role].name;
   if(await active(name)!==before[role]||await latest(name)!==receipt[role].uploadedVersion)throw Error('TRAFFIC_OR_VERSION_DRIFT');
   const sub=await call('/'+name+'/subdomain');
   if(sub.enabled!==false||sub.previews_enabled!==false)throw Error('PREVIEW_STATE');
  }
  return receipt;
 }catch(e){
  const raw=e?.message;
  const safe=typeof raw==='string'&&/^(?:[A-Z_]{3,48}|HTTP_[45][0-9]{2})$/.test(raw)?raw:'CHECK_FAILED';
  throw Error(stage+':'+safe);
 }
}
if(process.argv[1]&&import.meta.url===pathToFileURL(process.argv[1]).href){
 try{
  if(process.argv.length!==4)throw Error('INPUT');
  const input={accountId:process.env.CLOUDFLARE_ACCOUNT_ID,token:process.env.CLOUDFLARE_API_TOKEN,databaseId:process.env.COMMERCIAL_D1_ID,audience:process.env.COMMERCIAL_ADMIN_AUD,ownerEmail:process.env.COMMERCIAL_ADMIN_EMAIL};
  const receipt=await uploadDisabledVersions(input,{admin:readFileSync(process.argv[2],'utf8'),customer:readFileSync(process.argv[3],'utf8')});
  console.log('DISABLED_VERSIONS_UPLOADED_NO_TRAFFIC_CHANGE');
  console.log(JSON.stringify(receipt));
 }catch(e){
  const msg=e?.message;console.error('VERSION_UPLOAD_STOP_REVIEW_BEFORE_RETRY '+(typeof msg==='string'&&/^[A-Z_]+:[A-Z_0-9]+$/.test(msg)?msg:'CHECK_FAILED'));process.exitCode=1;
 }
}

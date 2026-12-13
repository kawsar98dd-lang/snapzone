// Owner-approved V14.3: only the two existing primary workers, no new routes or D1 writes.
import {readFileSync,writeFileSync} from 'node:fs';
import {pathToFileURL} from 'node:url';
import {randomBytes,generateKeyPairSync,createHash,sign,verify} from 'node:crypto';
import assert from 'node:assert/strict';
import {prepareRuntimeCandidate} from './prepare-runtime-candidate.mjs';
import {singleActiveVersion,uploadMetadata,verifyBindings} from './upload-disabled-versions.mjs';
import {check as checkMigration} from './v14-migration-guard.mjs';
const roles=['admin','customer'],order=['customer','admin'],uuid=/^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/;
const plain=(name,text)=>({name,text,type:'plain_text'}),secret=(name,text)=>({name,text,type:'secret_text'});
function fail(code){throw Error(code);}
export function makeTrust(){
 const {privateKey,publicKey}=generateKeyPairSync('ec',{namedCurve:'prime256v1'}),spki=publicKey.export({format:'der',type:'spki'}),pkcs8=privateKey.export({format:'der',type:'pkcs8'});
 const challenge=randomBytes(32),sig=sign('sha256',challenge,privateKey);
 if(!verify('sha256',challenge,publicKey,sig)||pkcs8.length>256)fail('KEY_SELFTEST');
 const trust={origin:'https://api.tgautopost.eu.cc',kid:'tgp2-'+createHash('sha256').update(spki).digest('hex').slice(0,24),publicSpki:spki.toString('base64url')};
 const keys={grant:randomBytes(32).toString('hex'),identity:randomBytes(32).toString('hex'),signer:pkcs8.toString('base64url')};pkcs8.fill(0);
 return {trust,keys};
}
export function buildBindings(role,base,trust,keys){
 const shared=[plain('PROJECT_COEXISTENCE_READY','true'),plain('PROJECT_LEGACY_ISOLATION','true'),plain('PROJECT_ACTIVATION_READY','true'),secret('PROJECT_GRANT_HMAC_HEX',keys.grant)];
 const extra=role==='admin'?[plain('PROJECT_ADMIN_ENABLED','true')]:[plain('PROJECT_LICENSE_ENABLED','true'),plain('PROJECT_LICENSE_ORIGIN',trust.origin),plain('PROJECT_IDENTITY_READY','true'),plain('PROJECT_NONCE_CLEANUP_ENABLED','false'),plain('PROJECT_LEASE_KEY_ID',trust.kid),secret('PROJECT_IDENTITY_HMAC_HEX',keys.identity),secret('PROJECT_LEASE_SIGNER_PKCS8_B64URL',keys.signer)];
 const bindings=[...base,...shared,...extra];
 if(new Set(bindings.map(b=>b.name)).size!==bindings.length)fail('DUPLICATE_BINDING');
 return bindings;
}
const expectedBindings=bindings=>bindings.map(b=>b.type==='secret_text'?{name:b.name,type:'inherit',version_id:'latest'}:b);
function legacyBindings(cfg,role){
 return uploadMetadata(cfg).bindings.map(b=>b.name===(role==='admin'?'ADMIN_ENABLED':'CUSTOMER_ENABLED')?{...b,text:'true'}:b);
}
function safeError(e){return /^[A-Z_]{3,64}$|^HTTP_[45][0-9]{2}$/.test(e?.message??'')?e.message:'CHECK_FAILED';}
export async function deploy(input,bundles,trustPath,request=fetch,publicRequest=fetch){
 if(!/^[a-f0-9]{32}$/.test(input.accountId??'')||!uuid.test(input.databaseId??'')||!input.token||/\s/.test(input.token))fail('CONFIG');
 const plan=await prepareRuntimeCandidate(input),root='https://api.cloudflare.com/client/v4/accounts/'+input.accountId;
 let stage='MIGRATION';const old={},fresh={},configs={},base={},runtime={};
 async function call(path,payload){
  const form=payload instanceof FormData;
  const r=await request(root+path,{method:payload?'POST':'GET',headers:{Authorization:'Bearer '+input.token,...(payload&&!form?{'Content-Type':'application/json'}:{})},...(payload?{body:form?payload:JSON.stringify(payload)}:{}),redirect:'error',signal:AbortSignal.timeout(30000)});
  if(!r.ok)fail('HTTP_'+r.status);const d=await r.json();if(d.success!==true||d.result==null||d.result_info?.total_pages>1)fail('API');
  return d.result;
 }
 const path=r=>'/workers/scripts/'+plan[r].name;
 const active=async r=>singleActiveVersion(await call(path(r)+'/deployments'));
 const latest=async r=>(await call(path(r)+'/versions')).items?.[0]?.id;
 async function version(r,id){const v=await call(path(r)+'/versions/'+id);if(v.id!==id)fail('VERSION_ID');return v;}
 async function assertVersion(r,id,bindings){
  const v=await version(r,id);verifyBindings(v.resources?.bindings,expectedBindings(bindings));
  const s=v.resources?.script_runtime;if(!s||s.compatibility_date!==runtime[r].compatibility_date||JSON.stringify(s.compatibility_flags??[])!==JSON.stringify(runtime[r].compatibility_flags??[]))fail('RUNTIME_DRIFT');
 }
 async function domains(){
  const d=await call('/workers/domains');if(!Array.isArray(d))fail('DOMAIN_LIST');
  for(const r of roles){
   const name=plan[r].name,host=new URL(plan[r].vars.ADMIN_ORIGIN??plan[r].vars.CUSTOMER_ORIGIN).hostname;
   const matches=d.filter(x=>x.service===name||x.hostname===host);
   if(matches.length!==1||matches[0].service!==name||matches[0].hostname!==host||matches[0].enabled!==true||matches[0].previews_enabled!==false)fail('DOMAIN_STATE');
   const sub=await call(path(r)+'/subdomain');if(sub.enabled!==false||sub.previews_enabled!==false)fail('PREVIEW_STATE');
  }
 }
 async function adminDenied(route){
  const res=await publicRequest(plan.admin.vars.ADMIN_ORIGIN+route,{redirect:'manual',cache:'no-store',signal:AbortSignal.timeout(15000)});
  if([401,403].includes(res.status))return;
  if([302,303,307,308].includes(res.status)){
   const u=new URL(res.headers.get('Location')??'');
   if(u.protocol==='https:'&&u.hostname==='polished-forest-5926.cloudflareaccess.com'&&!u.username&&!u.password)return;
  }
  fail('ADMIN_ACCESS_GATE');
 }
 async function customerSmoke(v2){
  const origin=plan.customer.vars.CUSTOMER_ORIGIN;
  for(const route of ['/','/admin/v2/overview']){
   const res=await publicRequest(origin+route,{redirect:'manual',signal:AbortSignal.timeout(15000)});
   if(res.status!==404)fail('CUSTOMER_ROUTE');
  }
  for(const route of ['/v1/activate',...(v2?['/v2/activate']:[])]){
   const res=await publicRequest(origin+route,{method:'POST',headers:{'Content-Type':'application/json'},body:'{',redirect:'manual',signal:AbortSignal.timeout(15000)});
   if(res.status!==400)fail('CUSTOMER_INVALID_BODY');
  }
 }
 try{
  await checkMigration('after',input,request);
  const q=await call('/d1/database/'+input.databaseId+'/query',{sql:'SELECT count(*) AS n FROM commercial_projects',params:[]});
  if(q?.length!==1||q[0]?.success!==true||q[0].results?.[0]?.n!==0)fail('EXISTING_PROJECTS');
  stage='DOMAINS';await domains();await adminDenied('/admin/v1/session');await customerSmoke(false);
  for(const r of roles){
   stage=r.toUpperCase()+'_BASELINE';
   old[r]=await active(r);if(await latest(r)!==old[r])fail('VERSION_DRIFT');
   const v=await version(r,old[r]);base[r]=legacyBindings(plan[r],r);verifyBindings(v.resources?.bindings,base[r]);
   const s=v.resources?.script_runtime;
   if(!s||s.compatibility_date!==plan[r].compatibility_date||!Array.isArray(s.compatibility_flags??[])||(s.compatibility_flags??[]).length!==0||s.migration_tag||s.limits&&Object.keys(s.limits).length)fail('RUNTIME_REVIEW_REQUIRED');
   runtime[r]=s;
   if(typeof bundles[r]!=='string'||bundles[r].length<100||bundles[r].length>3000000)fail('BUNDLE');
  }
  const {trust,keys}=makeTrust();
  // Public trust only. Private material is never printed or written to the filesystem.
  writeFileSync(trustPath,JSON.stringify({state:'candidate',...trust},null,2)+'\n',{mode:0o600,flag:'wx'});
  console.log('V14_PREVIOUS_VERSIONS '+JSON.stringify(old));
  for(const r of roles){
   stage=r.toUpperCase()+'_UPLOAD';
   if(await active(r)!==old[r]||await latest(r)!==old[r])fail('VERSION_DRIFT');
   configs[r]=buildBindings(r,base[r],trust,keys);
   const form=new FormData(),m={main_module:'worker.mjs',compatibility_date:runtime[r].compatibility_date,compatibility_flags:runtime[r].compatibility_flags??[],...(runtime[r].usage_model?{usage_model:runtime[r].usage_model}:{}),bindings:configs[r],annotations:{'workers/message':'V14.3 owner-approved central license coexistence'}};
   form.append('metadata',new Blob([JSON.stringify(m)],{type:'application/json'}));
   form.append('worker.mjs',new Blob([bundles[r]],{type:'application/javascript+module'}),'worker.mjs');
   const v=await call(path(r)+'/versions?bindings_inherit=strict',form);
   if(!uuid.test(v.id??'')||v.id===old[r])fail('UPLOAD_ID');
   fresh[r]=v.id;console.log(r.toUpperCase()+'_V14_UPLOADED '+v.id);
   await assertVersion(r,v.id,configs[r]);
   if(await active(r)!==old[r]||await latest(r)!==v.id)fail('VERSION_DRIFT');
  }
  // Both uploads must pass before moving any traffic. Never auto-rollback to a pre-isolation version.
  for(const r of order){
   stage=r.toUpperCase()+'_DEPLOY';await domains();
   if(await active(r)!==old[r]||await latest(r)!==fresh[r])fail('VERSION_DRIFT');
   if(r==='admin'){
    if(await active('customer')!==fresh.customer)fail('CUSTOMER_NOT_READY');
    await customerSmoke(true);await adminDenied('/admin/v1/session');
   }
   await assertVersion(r,fresh[r],configs[r]);
   await call(path(r)+'/deployments',{strategy:'percentage',versions:[{version_id:fresh[r],percentage:100}],annotations:{'workers/message':'V14.3 central license coexistence'}});
   stage=r.toUpperCase()+'_READBACK';
   let confirmed=false;
   for(let i=0;i<5;i++){const a=await active(r);if(a===fresh[r]){confirmed=true;break;}if(a!==old[r])fail('VERSION_DRIFT');await new Promise(x=>setTimeout(x,1000));}
   if(!confirmed)fail('TRAFFIC_NOT_CONFIRMED');
   await assertVersion(r,fresh[r],configs[r]);
  }
  stage='FINAL';await domains();await checkMigration('after',input,request);
  await adminDenied('/admin/v1/session');await adminDenied('/admin/v2/overview');await customerSmoke(true);
  for(const r of roles)if(await active(r)!==fresh[r]||await latest(r)!==fresh[r])fail('VERSION_DRIFT');
  const receipt={state:'deployed_public_smoke_only',...trust,old,fresh};
  writeFileSync(trustPath,JSON.stringify(receipt,null,2)+'\n',{mode:0o600});
  console.log('V14_DEPLOYMENT_PUBLIC_SMOKE_OK '+JSON.stringify(receipt));
  return receipt;
 }catch(e){console.error('V14_STOP_INSPECT_BEFORE_RETRY '+stage+':'+safeError(e));throw Error('DEPLOYMENT_UNCONFIRMED');}
}
async function selfTest(){
 const plan=await prepareRuntimeCandidate({databaseId:'12345678-1234-1234-1234-123456789abc',audience:'a'.repeat(64),ownerEmail:'owner@example.test'});
 const {trust,keys}=makeTrust();assert.match(trust.kid,/^tgp2-[a-f0-9]{24}$/);assert.match(keys.grant,/^[a-f0-9]{64}$/);assert.notEqual(keys.grant,keys.identity);
 const a=buildBindings('admin',legacyBindings(plan.admin,'admin'),trust,keys),c=buildBindings('customer',legacyBindings(plan.customer,'customer'),trust,keys);
 for(const r of [a,c]){assert.equal(r.find(b=>b.name==='COMMERCIAL_DB').id,'12345678-1234-1234-1234-123456789abc');assert.equal(r.find(b=>b.name==='ACTIVATION_HMAC_HEX').type,'inherit');assert.equal(r.find(b=>b.name==='PROJECT_LEGACY_ISOLATION').text,'true');}
 assert.equal(a.find(b=>b.name==='PROJECT_GRANT_HMAC_HEX').text,c.find(b=>b.name==='PROJECT_GRANT_HMAC_HEX').text);
 assert.equal(c.find(b=>b.name==='LEASE_SIGNER_PKCS8_B64URL').type,'inherit');assert.equal(c.find(b=>b.name==='CUSTOMER_RATE_LIMIT').simple.limit,15);
 assert.ok(!a.some(b=>b.name==='PROJECT_LEASE_SIGNER_PKCS8_B64URL'));assert.ok(!c.some(b=>b.name==='ADMIN_EMAIL'));
 console.log('V14_DEPLOYMENT_METADATA_SELFTEST_PASS');
}
if(process.argv[1]&&import.meta.url===pathToFileURL(process.argv[1]).href){
 try{if(process.argv[2]==='--self-test')await selfTest();else{
  const input={accountId:process.env.CLOUDFLARE_ACCOUNT_ID,token:process.env.CLOUDFLARE_API_TOKEN,databaseId:process.env.COMMERCIAL_D1_ID,audience:process.env.COMMERCIAL_ADMIN_AUD,ownerEmail:process.env.COMMERCIAL_ADMIN_EMAIL};
  await deploy(input,{admin:readFileSync(process.argv[2],'utf8'),customer:readFileSync(process.argv[3],'utf8')},process.argv[4]);
 }}catch{process.exitCode=1;}
}

import {pathToFileURL} from 'node:url';
import {prepareRuntimeCandidate} from './prepare-runtime-candidate.mjs';
import {verifyMigration,expectedSchema} from './migration-verification.mjs';
import {verifyEmptyCommercialTables} from './commercial-empty-check.mjs';
import {singleActiveVersion,uploadMetadata,verifyBindings} from './upload-disabled-versions.mjs';
export const approved=Object.freeze({"admin":{"activeVersion":"e73c29d2-d9c4-4f17-92e5-59fce25824b6","uploadedVersion":"c50b8e85-f557-4d15-9cfc-93f8e670f06b"},"customer":{"activeVersion":"df9fc325-684a-4517-87b9-47703a459af2","uploadedVersion":"28c25417-d90d-4480-be56-8caad3396c22"}});
const roles=['admin','customer'];
export async function deployReviewedVersions(input,request=fetch,migrationCheck=verifyMigration){
 if(!/^[a-f0-9]{32}$/.test(input.accountId??'')||typeof input.token!=='string'||!input.token||/\s/.test(input.token))throw Error('CONFIG');
 const plan=await prepareRuntimeCandidate(input);
 const root='https://api.cloudflare.com/client/v4/accounts/'+input.accountId;
 let stage='PREFLIGHT';
 async function call(path,payload){
  const r=await request(root+path,{method:payload?'POST':'GET',headers:{Authorization:'Bearer '+input.token,...(payload?{'Content-Type':'application/json'}:{})},...(payload?{body:JSON.stringify(payload)}:{}),redirect:'error',signal:AbortSignal.timeout(30000)});
  if(!r.ok)throw Error('HTTP_'+r.status);
  const j=await r.json();if(j.success!==true||j.result==null||j.result_info?.total_pages>1||(Array.isArray(j.result)&&j.result_info?.total_count>j.result.length))throw Error('API');
  return j.result;
 }
 const path=role=>'/workers/scripts/'+plan[role].name;
 const active=async role=>singleActiveVersion(await call(path(role)+'/deployments'));
 const latest=async role=>(await call(path(role)+'/versions')).items?.[0]?.id;
 async function verifyVersion(role,version,bindings){
  const v=await call(path(role)+'/versions/'+version);
  if(v.id!==version)throw Error('VERSION_ID');
  verifyBindings(v.resources?.bindings,bindings);
 }
 async function verifyDomains(){
  const list=await call('/workers/domains');
  if(!Array.isArray(list)||list.some(d=>typeof d?.service!=='string'||typeof d?.hostname!=='string'))throw Error('DOMAIN_LIST');
  for(const role of roles){
   const name=plan[role].name,host=new URL(plan[role].vars.ADMIN_ORIGIN??plan[role].vars.CUSTOMER_ORIGIN).hostname;
   const d=list.filter(x=>x.service===name||x.hostname===host);
   if(d.length!==1||d[0].service!==name||d[0].hostname!==host||d[0].enabled!==true||d[0].previews_enabled!==false)throw Error('DOMAIN_STATE');
   const sub=await call(path(role)+'/subdomain');
   if(sub.enabled!==false||sub.previews_enabled!==false)throw Error('PREVIEW_STATE');
  }
 }
 async function verifyData(){
  await migrationCheck('after',input,request);
  await verifyEmptyCommercialTables(expectedSchema().filter(x=>x.startsWith('table:')).map(x=>x.slice(6)),sql=>call('/d1/database/'+input.databaseId+'/query',{sql,params:[]}));
 }
 async function verifyState(role,expectedActive){
  const rec=approved[role],bindings=uploadMetadata(plan[role]).bindings;
  if(await active(role)!==expectedActive||await latest(role)!==rec.uploadedVersion)throw Error('VERSION_DRIFT');
  await verifyVersion(role,rec.activeVersion,bindings.filter(b=>b.type!=='ratelimit'&&b.name!=='LEASE_KEY_ID'));
  await verifyVersion(role,rec.uploadedVersion,bindings);
  const secretList=await call(path(role)+'/secrets'),required=plan[role].secrets.required;
  if(!Array.isArray(secretList)||secretList.length!==required.length||new Set(secretList.map(s=>s.name)).size!==required.length||secretList.some(s=>s.type!=='secret_text'||!required.includes(s.name)))throw Error('SECRET_SET');
 }
 // Reconcile live state, not the shape of the create-deployment response.
 // Only the two exact previously reviewed versions are permitted.
 async function reconcile(role){
  const current=await active(role),rec=approved[role];
  if(current!==rec.activeVersion&&current!==rec.uploadedVersion)throw Error('VERSION_DRIFT');
  await verifyState(role,current);
  return current;
 }
 async function confirmActive(role,id){
  const previous=approved[role].activeVersion;
  for(let i=0;i<5;i++){
   const current=await active(role);
   if(current===id)return;
   if(current!==previous)throw Error('VERSION_DRIFT');
   if(i<4)await new Promise(resolve=>setTimeout(resolve,1000));
  }
  throw Error('DEPLOYMENT_NOT_CONFIRMED');
 }
 try{
  await verifyDomains();await verifyData();
  const initial={};
  for(const role of roles){stage=role.toUpperCase()+'_BASELINE';initial[role]=await reconcile(role);}
  if(initial.admin===approved.admin.activeVersion&&initial.customer===approved.customer.uploadedVersion)throw Error('UNEXPECTED_DEPLOYMENT_ORDER');
  for(const role of roles){
   stage=role.toUpperCase()+'_RECONCILE';
   await verifyDomains();
   if(role==='customer')await verifyState('admin',approved.admin.uploadedVersion);
   const current=await reconcile(role),id=approved[role].uploadedVersion;
   if(current===id){
    console.log(role.toUpperCase()+'_ALREADY_DEPLOYED_SKIP_WRITE');
    continue;
   }
   stage=role.toUpperCase()+'_DEPLOY';
   // Send exactly once. A successful response acknowledges the request;
   // actual traffic state must be proven independently using GET.
   await call(path(role)+'/deployments',{strategy:'percentage',versions:[{version_id:id,percentage:100}],annotations:{'workers/message':'TGPostOne owner-approved disabled runtime deployment'}});
   stage=role.toUpperCase()+'_POSTFLIGHT';
   await confirmActive(role,id);
   await verifyState(role,id);
   console.log(role.toUpperCase()+'_DEPLOYMENT_READBACK_OK');
  }
  stage='FINAL';await verifyDomains();await verifyData();
  for(const role of roles)await verifyState(role,approved[role].uploadedVersion);
  return true;
 }catch(e){
  const reason=e?.message;
  throw Error(stage+':'+(typeof reason==='string'&&/^(?:[A-Z_]{3,48}|HTTP_[45][0-9]{2})$/.test(reason)?reason:'CHECK_FAILED'));
 }
}
if(process.argv[1]&&import.meta.url===pathToFileURL(process.argv[1]).href){
 try{
  await deployReviewedVersions({accountId:process.env.CLOUDFLARE_ACCOUNT_ID,token:process.env.CLOUDFLARE_API_TOKEN,databaseId:process.env.COMMERCIAL_D1_ID,audience:process.env.COMMERCIAL_ADMIN_AUD,ownerEmail:process.env.COMMERCIAL_ADMIN_EMAIL});
  console.log('REVIEWED_DISABLED_VERSIONS_DEPLOYED_NO_DATA_WRITES');
 }catch(e){const s=e?.message;console.error('DEPLOYMENT_STOP_INSPECT_BEFORE_RETRY '+(typeof s==='string'&&/^[A-Z_]+:[A-Z_0-9]+$/.test(s)?s:'CHECK_FAILED'));process.exitCode=1;}
}

import {readFileSync} from 'node:fs';
import {pathToFileURL} from 'node:url';
import {prepareRuntimeCandidate} from './prepare-runtime-candidate.mjs';
import {verifyMigration,expectedSchema} from './migration-verification.mjs';
import {verifyEmptyCommercialTables} from './commercial-empty-check.mjs';
import {singleActiveVersion,uploadMetadata,verifyBindings} from './upload-disabled-versions.mjs';
export const proofBaseline=Object.freeze({admin:'bba48184-46f5-4071-add5-e4c54674a6d4',customer:'1ac0cb26-ff9b-4c67-864f-7a6293f1fa6d'});
export const proofService=Object.freeze({type:'service',name:'CUSTOMER_PROOF_SERVICE',service:'nap-commercial-customer',environment:'production'});
const roles=['admin','customer'];
const uuid=/^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/;
export async function deployProofVersions(input,bundles,request=fetch,migrationCheck=verifyMigration){
 if(!/^[a-f0-9]{32}$/.test(input.accountId??'')||typeof input.token!=='string'||!input.token||/\s/.test(input.token))throw Error('CONFIG');
 const plan=await prepareRuntimeCandidate(input),root='https://api.cloudflare.com/client/v4/accounts/'+input.accountId;
 let stage='PREFLIGHT';
 async function call(path,payload){
  const isForm=payload instanceof FormData;
  const r=await request(root+path,{method:payload?'POST':'GET',headers:{Authorization:'Bearer '+input.token,...(payload&&!isForm?{'Content-Type':'application/json'}:{})},...(payload?{body:isForm?payload:JSON.stringify(payload)}:{}),redirect:'error',signal:AbortSignal.timeout(30000)});
  if(!r.ok)throw Error('HTTP_'+r.status);
  const j=await r.json();if(j.success!==true||j.result==null||j.result_info?.total_pages>1||(Array.isArray(j.result)&&j.result_info?.total_count>j.result.length))throw Error('API');
  return j.result;
 }
 const path=r=>'/workers/scripts/'+plan[r].name;
 const active=async r=>singleActiveVersion(await call(path(r)+'/deployments'));
 const latest=async r=>(await call(path(r)+'/versions')).items?.[0]?.id;
 const configs=Object.fromEntries(roles.map(r=>[r,uploadMetadata(plan[r])]));
 async function checkVersion(r,id){
  const v=await call(path(r)+'/versions/'+id);
  if(v.id!==id)throw Error('VERSION_ID');
  const expected=[...configs[r].bindings,...(r==='admin'&&id!==proofBaseline.admin?[proofService]:[])];
  verifyBindings(v.resources?.bindings,expected);
  if(r==='admin'&&id!==proofBaseline.admin){
   const b=v.resources.bindings.find(x=>x.name===proofService.name);
   if(b.service!==proofService.service||b.environment!=='production'||b.entrypoint!=null)throw Error('SERVICE_TARGET');
  }
 }
 async function checkState(r,a,l){
  if(await active(r)!==a||await latest(r)!==l)throw Error('VERSION_DRIFT');
  await checkVersion(r,a);if(a!==l)await checkVersion(r,l);
  const s=await call(path(r)+'/secrets'),required=plan[r].secrets.required;
  if(!Array.isArray(s)||s.length!==required.length||new Set(s.map(x=>x.name)).size!==required.length||s.some(x=>x.type!=='secret_text'||!required.includes(x.name)))throw Error('SECRET_SET');
 }
 async function checkDomains(){
  const d=await call('/workers/domains');
  if(!Array.isArray(d)||d.some(x=>typeof x?.service!=='string'||typeof x?.hostname!=='string'))throw Error('DOMAIN_LIST');
  for(const r of roles){
   const name=plan[r].name,host=new URL(plan[r].vars.ADMIN_ORIGIN??plan[r].vars.CUSTOMER_ORIGIN).hostname;
   const own=d.filter(x=>x.service===name||x.hostname===host);
   if(own.length!==1||own[0].service!==name||own[0].hostname!==host||own[0].enabled!==true||own[0].previews_enabled!==false)throw Error('DOMAIN_STATE');
   const sub=await call(path(r)+'/subdomain');
   if(sub.enabled!==false||sub.previews_enabled!==false)throw Error('PREVIEW_STATE');
  }
 }
 async function checkData(){
  await migrationCheck('after',input,request);
  await verifyEmptyCommercialTables(expectedSchema().filter(x=>x.startsWith('table:')).map(x=>x.slice(6)),sql=>call('/d1/database/'+input.databaseId+'/query',{sql,params:[]}));
 }
 const old={...proofBaseline},fresh={};
 try{
  await checkDomains();await checkData();
  for(const r of roles){
   stage=r.toUpperCase()+'_BASELINE';await checkState(r,old[r],old[r]);
   if(r==='admin'&&(typeof bundles[r]!=='string'||bundles[r].length<100||bundles[r].length>3000000))throw Error('BUNDLE');
  }
  for(const r of ['admin']){
   stage=r.toUpperCase()+'_UPLOAD';await checkState(r,old[r],old[r]);
   const form=new FormData(),m={...configs[r],bindings:[...configs[r].bindings,proofService],annotations:{'workers/message':'TGPostOne disabled owner proof diagnostics candidate'}};
   form.append('metadata',new Blob([JSON.stringify(m)],{type:'application/json'}));
   form.append('worker.mjs',new Blob([bundles[r]],{type:'application/javascript+module'}),'worker.mjs');
   const v=await call(path(r)+'/versions?bindings_inherit=strict',form);
   if(!uuid.test(v.id??'')||v.id===old[r])throw Error('UPLOAD_ID');
   fresh[r]=v.id;console.log(r.toUpperCase()+'_PROOF_UPLOADED '+v.id);
   await checkState(r,old[r],fresh[r]);
  }
  // Only Admin changes; Customer remains on its verified version.
  fresh.customer=old.customer;
  for(const r of ['admin']){
   stage=r.toUpperCase()+'_DEPLOY';await checkDomains();await checkState(r,old[r],fresh[r]);
   if(r==='admin')await checkState('customer',fresh.customer,fresh.customer);
   await call(path(r)+'/deployments',{strategy:'percentage',versions:[{version_id:fresh[r],percentage:100}],annotations:{'workers/message':'TGPostOne owner-approved disabled cryptographic proof diagnostics'}});
   stage=r.toUpperCase()+'_READBACK';
   let confirmed=false;
   for(let i=0;i<5;i++){
    const a=await active(r);if(a===fresh[r]){confirmed=true;break;}
    if(a!==old[r])throw Error('VERSION_DRIFT');
    if(i<4)await new Promise(resolve=>setTimeout(resolve,1000));
   }
   if(!confirmed)throw Error('DEPLOYMENT_NOT_CONFIRMED');
   await checkState(r,fresh[r],fresh[r]);
  }
  stage='FINAL';await checkDomains();await checkData();
  for(const r of roles)await checkState(r,fresh[r],fresh[r]);
  return {old,fresh};
 }catch(e){
  const s=e?.message;throw Error(stage+':'+(typeof s==='string'&&/^(?:[A-Z_]{3,48}|HTTP_[45][0-9]{2})$/.test(s)?s:'CHECK_FAILED'));
 }
}
if(process.argv[1]&&import.meta.url===pathToFileURL(process.argv[1]).href){
 try{
  if(process.argv.length!==3)throw Error('INPUT');
  const input={accountId:process.env.CLOUDFLARE_ACCOUNT_ID,token:process.env.CLOUDFLARE_API_TOKEN,databaseId:process.env.COMMERCIAL_D1_ID,audience:process.env.COMMERCIAL_ADMIN_AUD,ownerEmail:process.env.COMMERCIAL_ADMIN_EMAIL};
  const rec=await deployProofVersions(input,{admin:readFileSync(process.argv[2],'utf8')});
  console.log('INTERNAL_PROOF_TRANSPORT_DEPLOYED_NO_DATA_WRITES');console.log(JSON.stringify(rec));
 }catch(e){const s=e?.message;console.error('PROOF_DEPLOY_STOP_INSPECT_BEFORE_RETRY '+(typeof s==='string'&&/^[A-Z_]+:[A-Z_0-9]+$/.test(s)?s:'CHECK_FAILED'));process.exitCode=1;}
}

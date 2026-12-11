import {test} from 'node:test';
import assert from 'node:assert/strict';
import {prepareRuntimeCandidate} from '../scripts/prepare-runtime-candidate.mjs';
import {uploadMetadata} from '../scripts/upload-disabled-versions.mjs';
import {approved} from '../scripts/deploy-reviewed-versions.mjs';
import {deployProofVersions} from '../scripts/deploy-proof-versions.mjs';
const input={accountId:'a'.repeat(32),token:'fixture',databaseId:'12345678-1234-1234-1234-123456789abc',audience:'a'.repeat(64),ownerEmail:'owner@nap-fixture.org'};
const plan=await prepareRuntimeCandidate(input),roles=['admin','customer'];
const old=Object.fromEntries(roles.map(r=>[r,approved[r].uploadedVersion]));
const fresh={admin:'11111111-1111-4111-8111-111111111111',customer:'22222222-2222-4222-8222-222222222222'};
const bundles={admin:'a'.repeat(120),customer:'b'.repeat(120)};
function fixture({drift=false,failCustomer=false,badUpload=false}={}){
 const active={...old},latest={...old},writes=[];
 if(drift)latest.admin=fresh.admin;
 const request=async(url,o)=>{
  const p=new URL(url).pathname.split('/accounts/'+input.accountId)[1],r=p.includes('-admin')?'admin':'customer',cfg=plan[r];
  const expected=uploadMetadata(cfg),bindings=expected.bindings.map(b=>b.type==='inherit'?{name:b.name,type:'secret_text'}:b);
  let result;
  if(p==='/workers/domains')result=roles.map(x=>({service:plan[x].name,hostname:new URL(plan[x].vars.ADMIN_ORIGIN??plan[x].vars.CUSTOMER_ORIGIN).hostname,enabled:true,previews_enabled:false}));
  else if(p.endsWith('/subdomain'))result={enabled:false,previews_enabled:false};
  else if(p.endsWith('/query')){assert.match(JSON.parse(o.body).sql,/^SELECT 1 AS present FROM commercial_[a-z0-9_]+ LIMIT 1$/);result=[{success:true,results:[]}];}
  else if(p.endsWith('/secrets'))result=cfg.secrets.required.map(name=>({name,type:'secret_text'}));
  else if(p.endsWith('/deployments')&&o.method==='GET')result={deployments:[{versions:[{version_id:active[r],percentage:100}]}]};
  else if(p.endsWith('/deployments')){
   writes.push('deploy:'+r);assert.deepEqual(JSON.parse(o.body).versions,[{version_id:fresh[r],percentage:100}]);
   if(failCustomer&&r==='customer')return {ok:false,status:409};
   active[r]=fresh[r];result={id:'33333333-3333-4333-8333-333333333333'};
  }else if(p.endsWith('/versions')&&o.method==='GET')result={items:[{id:latest[r]}]};
  else if(p.endsWith('/versions')){
   writes.push('upload:'+r);assert.equal(new URL(url).search,'?bindings_inherit=strict');
   const m=JSON.parse(await o.body.get('metadata').text());assert.deepEqual(m.bindings,expected.bindings);
   latest[r]=fresh[r];result={id:fresh[r]};
  }else if(p.endsWith('/versions/'+old[r]))result={id:old[r],resources:{bindings}};
  else if(p.endsWith('/versions/'+fresh[r]))result={id:fresh[r],resources:{bindings:badUpload?[]:bindings}};
  else throw Error('UNKNOWN_PATH');
  return {ok:true,json:async()=>({success:true,result})};
 };
 return {request,writes,active};
}
test('both disabled proof versions uploaded before deployment, customer first, no data writes',async()=>{
 const f=fixture();assert.deepEqual(await deployProofVersions(input,bundles,f.request,async()=>true),{old,fresh});
 assert.deepEqual(f.writes,['upload:admin','upload:customer','deploy:customer','deploy:admin']);
});
test('drift and wrong upload bindings stop before deployment',async()=>{
 for(const opts of [{drift:true},{badUpload:true}]){
  const f=fixture(opts);await assert.rejects(deployProofVersions(input,bundles,f.request,async()=>true));
  assert.ok(f.writes.every(x=>x.startsWith('upload:')));
 }
});
test('customer deployment rejection stops before admin deployment',async()=>{
 const f=fixture({failCustomer:true});await assert.rejects(deployProofVersions(input,bundles,f.request,async()=>true),{message:'CUSTOMER_DEPLOY:HTTP_409'});
 assert.equal(f.active.admin,old.admin);assert.deepEqual(f.writes,['upload:admin','upload:customer','deploy:customer']);
});

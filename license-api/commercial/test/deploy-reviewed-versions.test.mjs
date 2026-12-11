import {test} from 'node:test';
import assert from 'node:assert/strict';
import {prepareRuntimeCandidate} from '../scripts/prepare-runtime-candidate.mjs';
import {uploadMetadata} from '../scripts/upload-disabled-versions.mjs';
import {deployReviewedVersions,approved} from '../scripts/deploy-reviewed-versions.mjs';
const input={accountId:'a'.repeat(32),token:'fixture',databaseId:'12345678-1234-1234-1234-123456789abc',audience:'a'.repeat(64),ownerEmail:'owner@nap-fixture.org'};
const plan=await prepareRuntimeCandidate(input);
function fixture({drift=false,unsafe=false,partial=false,initialAdmin,initialCustomer,idOnly=false,unconfirmed=false,otherVersion=false}={}){
 const calls=[],active={admin:initialAdmin??approved.admin.activeVersion,customer:initialCustomer??approved.customer.activeVersion};
 if(otherVersion)active.admin='11111111-1111-4111-8111-111111111111';
 const request=async(url,o)=>{
  const p=new URL(url).pathname.split('/accounts/'+input.accountId)[1];calls.push({p,method:o.method});
  const role=p.includes('-admin')?'admin':'customer',cfg=plan[role],rec=approved[role];
  const bindings=uploadMetadata(cfg).bindings.map(b=>b.type==='inherit'?{name:b.name,type:'secret_text'}:b);
  let result;
  if(p==='/workers/domains')result=['admin','customer'].map(r=>({service:plan[r].name,hostname:new URL(plan[r].vars.ADMIN_ORIGIN??plan[r].vars.CUSTOMER_ORIGIN).hostname,enabled:true,previews_enabled:false}));
  else if(p.endsWith('/subdomain'))result={enabled:false,previews_enabled:false};
  else if(p.endsWith('/query')){assert.match(JSON.parse(o.body).sql,/^SELECT 1 AS present FROM commercial_[a-z0-9_]+ LIMIT 1$/);result=[{success:true,results:[]}];}
  else if(p.endsWith('/deployments')&&o.method==='GET')result={deployments:[{versions:[{version_id:active[role],percentage:100}]}]};
  else if(p.endsWith('/deployments')&&o.method==='POST'){
   const body=JSON.parse(o.body);assert.deepEqual(body.versions,[{version_id:rec.uploadedVersion,percentage:100}]);assert.equal(body.strategy,'percentage');assert.ok(!Object.hasOwn(body,'force'));
   if(partial&&role==='customer')return {ok:false,status:409};
   if(!unconfirmed)active[role]=rec.uploadedVersion;result=idOnly?{id:'11111111-1111-4111-8111-111111111111'}:{versions:body.versions};
  }else if(p.endsWith('/versions'))result={items:[{id:drift?rec.activeVersion:rec.uploadedVersion}]};
  else if(p.endsWith('/versions/'+rec.activeVersion))result={id:rec.activeVersion,resources:{bindings:bindings.filter(b=>b.type!=='ratelimit'&&b.name!=='LEASE_KEY_ID')}};
  else if(p.endsWith('/versions/'+rec.uploadedVersion))result={id:rec.uploadedVersion,resources:{bindings:unsafe&&role==='customer'?bindings.map(b=>b.name==='CUSTOMER_ENABLED'?{...b,text:'true'}:b):bindings}};
  else if(p.endsWith('/secrets'))result=cfg.secrets.required.map(name=>({name,type:'secret_text'}));
  else throw Error('UNKNOWN_PATH');
  return {ok:true,json:async()=>({success:true,result})};
 };
 return {request,calls,active};
}
test('deploys only the two reviewed disabled version IDs with no data writes',async()=>{
 const f=fixture();assert.equal(await deployReviewedVersions(input,f.request,async()=>true),true);
 assert.equal(f.calls.filter(c=>c.method==='POST'&&c.p.endsWith('/deployments')).length,2);
 assert.ok(f.calls.filter(c=>c.method==='POST').every(c=>c.p.endsWith('/deployments')||c.p.endsWith('/query')));
 assert.equal(f.active.customer,approved.customer.uploadedVersion);
});
test('version drift or unsafe candidate stops before either deployment',async()=>{
 for(const options of [{drift:true},{unsafe:true}]){const f=fixture(options);await assert.rejects(deployReviewedVersions(input,f.request,async()=>true));assert.equal(f.calls.filter(c=>c.method==='POST'&&c.p.endsWith('/deployments')).length,0);}
});
test('partial failure stops without automatic rollback or forced retry',async()=>{
 const f=fixture({partial:true});await assert.rejects(deployReviewedVersions(input,f.request,async()=>true),{message:'CUSTOMER_DEPLOY:HTTP_409'});assert.equal(f.active.admin,approved.admin.uploadedVersion);assert.equal(f.active.customer,approved.customer.activeVersion);assert.equal(f.calls.filter(c=>c.method==='POST'&&c.p.endsWith('/deployments')).length,2);
});

const deploymentWrites=f=>f.calls.filter(c=>c.method==='POST'&&c.p.endsWith('/deployments'));
test('successful create acknowledgement without versions is followed by actual active readback',async()=>{
 const f=fixture({idOnly:true});
 assert.equal(await deployReviewedVersions(input,f.request,async()=>true),true);
 assert.equal(deploymentWrites(f).length,2);
});
test('resume after admin already deployed only writes customer; both deployed is read-only',async()=>{
 const partial=fixture({initialAdmin:approved.admin.uploadedVersion,idOnly:true});
 assert.equal(await deployReviewedVersions(input,partial.request,async()=>true),true);
 assert.equal(deploymentWrites(partial).length,1);
 assert.match(deploymentWrites(partial)[0].p,/customer\/deployments$/);
 const both=fixture({initialAdmin:approved.admin.uploadedVersion,initialCustomer:approved.customer.uploadedVersion});
 assert.equal(await deployReviewedVersions(input,both.request,async()=>true),true);
 assert.equal(deploymentWrites(both).length,0);
});
test('unexpected version or reversed deployment order stops without deployment writes',async()=>{
 for(const options of [{otherVersion:true},{initialCustomer:approved.customer.uploadedVersion}]){
  const f=fixture(options);
  await assert.rejects(deployReviewedVersions(input,f.request,async()=>true));
  assert.equal(deploymentWrites(f).length,0);
 }
});
test('acknowledged but unconfirmed deployment stops without duplicate POST or customer deploy',async()=>{
 const f=fixture({unconfirmed:true,idOnly:true});
 await assert.rejects(deployReviewedVersions(input,f.request,async()=>true),{message:'ADMIN_POSTFLIGHT:DEPLOYMENT_NOT_CONFIRMED'});
 assert.equal(deploymentWrites(f).length,1);
 assert.equal(f.active.customer,approved.customer.activeVersion);
});

import {test} from 'node:test';
import assert from 'node:assert/strict';
import {prepareRuntimeCandidate} from '../scripts/prepare-runtime-candidate.mjs';
import {uploadMetadata} from '../scripts/upload-disabled-versions.mjs';
import {deployCommercialActivation,activationBaseline,retiredProofService} from '../scripts/deploy-commercial-activation.mjs';
const input={accountId:'a'.repeat(32),token:'fixture',databaseId:'12345678-1234-1234-1234-123456789abc',audience:'a'.repeat(64),ownerEmail:'owner@nap-fixture.org'};
const plan=await prepareRuntimeCandidate(input),roles=['admin','customer'];
const old={...activationBaseline};
const fresh={admin:'11111111-1111-4111-8111-111111111111',customer:'22222222-2222-4222-8222-222222222222'};
const bundles={admin:'a'.repeat(120),customer:'b'.repeat(120)};
function fixture({drift=false,failAdmin=false,badUpload=false,badTarget=false,unsafeAccess=false,badCustomerSmoke=false}={}){
 const active={...old},latest={...old},writes=[];
 if(drift)latest.admin=fresh.admin;
 const request=async(url,o)=>{
  const p=new URL(url).pathname.split('/accounts/'+input.accountId)[1],r=p.includes('-admin')?'admin':'customer',cfg=plan[r];
  const expected=uploadMetadata(cfg),bindings=expected.bindings.map(b=>b.type==='inherit'?{name:b.name,type:'secret_text'}:b);
  const enabled=expected.bindings.map(b=>b.name===(r==='admin'?'ADMIN_ENABLED':'CUSTOMER_ENABLED')?{...b,text:'true'}:b);
  const materialized=enabled.map(b=>b.type==='inherit'?{name:b.name,type:'secret_text'}:b);
  let result;
  if(p==='/workers/domains')result=roles.map(x=>({service:plan[x].name,hostname:new URL(plan[x].vars.ADMIN_ORIGIN??plan[x].vars.CUSTOMER_ORIGIN).hostname,enabled:true,previews_enabled:false}));
  else if(p.endsWith('/subdomain'))result={enabled:false,previews_enabled:false};
  else if(p.endsWith('/query')){assert.match(JSON.parse(o.body).sql,/^SELECT 1 AS present FROM commercial_[a-z0-9_]+ LIMIT 1$/);result=[{success:true,results:[]}];}
  else if(p.endsWith('/secrets'))result=cfg.secrets.required.map(name=>({name,type:'secret_text'}));
  else if(p.endsWith('/deployments')&&o.method==='GET')result={deployments:[{versions:[{version_id:active[r],percentage:100}]}]};
  else if(p.endsWith('/deployments')){
   writes.push('deploy:'+r);assert.deepEqual(JSON.parse(o.body).versions,[{version_id:fresh[r],percentage:100}]);
   if(failAdmin&&r==='admin')return {ok:false,status:409};
   active[r]=fresh[r];result={id:'33333333-3333-4333-8333-333333333333'};
  }else if(p.endsWith('/versions')&&o.method==='GET')result={items:[{id:latest[r]}]};
  else if(p.endsWith('/versions')){
   writes.push('upload:'+r);assert.equal(new URL(url).search,'?bindings_inherit=strict');
   const m=JSON.parse(await o.body.get('metadata').text());assert.deepEqual(m.bindings,enabled);
   latest[r]=fresh[r];result={id:fresh[r]};
  }else if(p.endsWith('/versions/'+old[r]))result={id:old[r],resources:{bindings:[...bindings,...(r==='admin'?[{...retiredProofService,...(badTarget?{service:'wrong-worker'}:{})}]:[])]}};
  else if(p.endsWith('/versions/'+fresh[r]))result={id:fresh[r],resources:{bindings:badUpload?[]:materialized}};
  else throw Error('UNKNOWN_PATH');
  return {ok:true,json:async()=>({success:true,result})};
 };
 const publicRequest=async(url)=>{
  if(url.startsWith(plan.admin.vars.ADMIN_ORIGIN))return new Response(null,{status:unsafeAccess?200:302,headers:{Location:'https://polished-forest-5926.cloudflareaccess.com/cdn-cgi/access/login'}});
  return Response.json({error:badCustomerSmoke?'WRONG':'NOT_FOUND'},{status:404});
 };
 return {request,writes,active,publicRequest};
}
test('enables both exact reviewed candidates customer-first; no service binding or proof routes',async()=>{
 const f=fixture();assert.deepEqual(await deployCommercialActivation(input,bundles,f.request,async()=>true,f.publicRequest),{old,fresh});
 assert.deepEqual(f.writes,['upload:admin','upload:customer','deploy:customer','deploy:admin']);
});
test('drift and wrong upload bindings stop before deployment',async()=>{
 for(const opts of [{drift:true},{badUpload:true},{badTarget:true}]){
  const f=fixture(opts);await assert.rejects(deployCommercialActivation(input,bundles,f.request,async()=>true,f.publicRequest));
  assert.ok(f.writes.every(x=>x.startsWith('upload:')));
 }
});
test('admin deployment rejection leaves already activated Customer and does not retry',async()=>{
 const f=fixture({failAdmin:true});await assert.rejects(deployCommercialActivation(input,bundles,f.request,async()=>true,f.publicRequest),{message:'ADMIN_DEPLOY:HTTP_409'});
 assert.equal(f.active.admin,old.admin);assert.equal(f.active.customer,fresh.customer);assert.deepEqual(f.writes,['upload:admin','upload:customer','deploy:customer','deploy:admin']);
});

test('unsafe public Access response stops before any upload; bad Customer smoke prevents Admin deployment',async()=>{
 const unsafe=fixture({unsafeAccess:true});await assert.rejects(deployCommercialActivation(input,bundles,unsafe.request,async()=>true,unsafe.publicRequest),{message:'ACCESS_PREFLIGHT:ADMIN_UNAUTHENTICATED_GATE'});assert.deepEqual(unsafe.writes,[]);
 const smoke=fixture({badCustomerSmoke:true});await assert.rejects(deployCommercialActivation(input,bundles,smoke.request,async()=>true,smoke.publicRequest),{message:'ADMIN_DEPLOY:CUSTOMER_ROUTE_STATE'});
 assert.deepEqual(smoke.writes,['upload:admin','upload:customer','deploy:customer']);assert.equal(smoke.active.admin,old.admin);
});

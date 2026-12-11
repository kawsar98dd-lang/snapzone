import {test} from 'node:test';
import assert from 'node:assert/strict';
import {prepareRuntimeCandidate} from '../scripts/prepare-runtime-candidate.mjs';
import {singleActiveVersion,uploadMetadata,verifyBindings,uploadDisabledVersions} from '../scripts/upload-disabled-versions.mjs';
const input={accountId:'a'.repeat(32),token:'fixture',databaseId:'12345678-1234-1234-1234-123456789abc',audience:'a'.repeat(64),ownerEmail:'owner@nap-fixture.org'};
const old='12345678-1234-1234-1234-123456789abc',fresh='12345678-1234-1234-1234-123456789abd';
const plan=await prepareRuntimeCandidate(input);
const names=Object.values(plan).filter(x=>x.name).map(x=>x.name);
function materialize(a){return a.map(x=>x.type==='inherit'?{name:x.name,type:'secret_text'}:x);}
test('version upload only inherits existing secrets and validates disabled binding readback',()=>{
 const m=uploadMetadata(plan.customer);
 assert.equal(m.main_module,'worker.mjs');assert.equal(m.bindings.find(x=>x.name==='CUSTOMER_ENABLED').text,'false');
 assert.deepEqual(m.bindings.filter(x=>x.type==='inherit').map(x=>x.name),['ACTIVATION_HMAC_HEX','LEASE_SIGNER_PKCS8_B64URL']);
 assert.ok(verifyBindings(materialize(m.bindings),m.bindings));
 for(const bad of [materialize(m.bindings).slice(1),materialize(m.bindings).map(x=>x.name==='CUSTOMER_ENABLED'?{...x,text:'true'}:x),materialize(m.bindings).map(x=>x.type==='ratelimit'?{...x,simple:{limit:16,period:60}}:x)])assert.throws(()=>verifyBindings(bad,m.bindings));
 assert.throws(()=>singleActiveVersion({deployments:[{versions:[{version_id:old,percentage:50},{version_id:fresh,percentage:50}]}]}));
});
function fixture({collision=false,drift=false,badReadback=false}={}){
 const calls=[],uploaded=new Set();
 const request=async(url,o)=>{
  const path=new URL(url).pathname.split('/workers/scripts')[1];const query=new URL(url).search;
  calls.push({path,method:o.method,query});
  const role=path.includes('-admin')?'admin':'customer';
  const cfg=plan[role],m=uploadMetadata(cfg),bindings=materialize(m.bindings);
  let result;
  if(path==='')result=names.map(id=>({id}));
  else if(path.endsWith('/settings'))result={bindings:collision?[{type:'ratelimit',namespace_id:m.bindings.find(x=>x.type==='ratelimit')?.namespace_id??plan.customer.ratelimits[0].namespace_id}]:[]};
  else if(path.endsWith('/deployments'))result={deployments:[{versions:[{version_id:old,percentage:100}]}]};
  else if(path.endsWith('/subdomain'))result={enabled:false,previews_enabled:false};
  else if(path.endsWith('/versions')&&o.method==='GET')result={items:[{id:uploaded.has(role)||drift?fresh:old}]};
  else if(path.endsWith('/versions')&&o.method==='POST'){
   assert.equal(query,'?bindings_inherit=strict');assert.ok(o.body instanceof FormData);
   const payload=JSON.parse(await o.body.get('metadata').text());
   assert.deepEqual(payload,m);assert.ok(payload.bindings.filter(b=>b.type==='inherit').every(b=>b.version_id==='latest'&&!Object.hasOwn(b,'text')));
   uploaded.add(role);result={id:fresh};
  }else if(path.endsWith('/versions/'+old))result={id:old,resources:{bindings:bindings.filter(b=>b.type!=='ratelimit'&&b.name!=='LEASE_KEY_ID')}};
  else if(path.endsWith('/versions/'+fresh))result={id:fresh,resources:{bindings:badReadback?[]:bindings}};
  else throw Error('UNKNOWN_PATH');
  return {ok:true,json:async()=>({success:true,result})};
 };
 return {calls,request};
}
test('guarded upload creates two versions only, no deployment endpoint writes',async()=>{
 const f=fixture(),bundles={admin:'a'.repeat(120),customer:'b'.repeat(120)};
 assert.deepEqual(await uploadDisabledVersions(input,bundles,f.request,async()=>true),{admin:{activeVersion:old,uploadedVersion:fresh},customer:{activeVersion:old,uploadedVersion:fresh}});
 assert.equal(f.calls.filter(c=>c.method==='POST').length,2);
 assert.ok(f.calls.filter(c=>c.method==='POST').every(c=>c.path.endsWith('/versions')));
});
test('namespace collision, unapplied latest and bad uploaded readback stop safely',async()=>{
 for(const options of [{collision:true},{drift:true},{badReadback:true}]){
  const f=fixture(options);await assert.rejects(uploadDisabledVersions(input,{admin:'a'.repeat(120),customer:'b'.repeat(120)},f.request,async()=>true));
  assert.equal(f.calls.filter(c=>c.method==='POST').length,options.badReadback?1:0);
 }
});

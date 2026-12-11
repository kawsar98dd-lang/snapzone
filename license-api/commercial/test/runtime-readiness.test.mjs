import {test} from 'node:test';
import assert from 'node:assert/strict';
import {verifyFirstRuntime} from '../scripts/runtime-readiness.mjs';
import {bootstrapConfigs} from '../scripts/prepare-worker-bootstrap.mjs';
import {expectedSchema} from '../scripts/migration-verification.mjs';
const input={accountId:'a'.repeat(32),databaseId:'12345678-1234-1234-1234-123456789abc',token:'fixture',audience:'a'.repeat(64),ownerEmail:'owner@nap-fixture.org'};
const configs=bootstrapConfigs(input);
function fixture(mutate=(path,result)=>result){
  const calls=[];
  const request=async(url,o)=>{
    const path=new URL(url).pathname+new URL(url).search;calls.push({path,method:o.method,body:o.body});
    const c=path.includes('nap-commercial-admin')?configs.admin:configs.customer;
    let r;
    if(path.endsWith('/workers/domains'))r=[...Object.values(configs).map(x=>({service:x.name,hostname:new URL(x.vars.ADMIN_ORIGIN??x.vars.CUSTOMER_ORIGIN).hostname,enabled:true,previews_enabled:false})),{service:'unrelated-worker',hostname:'unrelated.example.org',enabled:true,previews_enabled:true}];
    else if(path.endsWith('/subdomain'))r={enabled:false,previews_enabled:false};
    else if(path.endsWith('/secrets'))r=[];
    else if(path.endsWith('/settings'))r={bindings:[{name:'COMMERCIAL_DB',type:'d1',database_id:input.databaseId},...Object.entries(c.vars).map(([name,text])=>({name,text,type:'plain_text'}))]};
    else if(path.endsWith('/query')){
      const sql=JSON.parse(o.body).sql;
      const tables=expectedSchema().filter(x=>x.startsWith('table:')).map(x=>x.slice(6));
      if(!tables.some(t=>sql==='SELECT 1 AS present FROM '+t+' LIMIT 1'))return {ok:false,status:400};
      r=[{success:true,results:[]}];
    }
    else throw Error('unexpected path');
    return {ok:true,json:async()=>({success:true,result:mutate(path,r)})};
  };
  return {request,calls};
}
test('runtime preflight checks exact domains, disabled state, D1 and empty key/data state without writes',async()=>{
  const f=fixture();assert.equal(await verifyFirstRuntime(input,f.request,async()=>true),true);
  assert.equal(f.calls.length,16);
  assert.equal(f.calls.filter(c=>c.method==='POST').length,9);
  assert.match(JSON.parse(f.calls.at(-1).body).sql,/^SELECT /);
});
test('runtime preflight stops for existing credentials/data, unexpected domain, preview or DB binding',async()=>{
  for(const mutate of [(p,r)=>p.endsWith('/secrets')?[{name:'ACTIVATION_HMAC_HEX'}]:r,(p,r)=>p.endsWith('/subdomain')?{enabled:true,previews_enabled:false}:r,(p,r)=>p.endsWith('/workers/domains')?[]:r,(p,r)=>p.endsWith('/settings')?{bindings:[]}:r,(p,r)=>p.endsWith('/query')?[{success:true,results:[{present:1}]}]:r]){
    await assert.rejects(verifyFirstRuntime(input,fixture(mutate).request,async()=>true));
  }
});

test('domain ownership, custom preview flags and unexpected extra routes fail closed with safe stage',async()=>{
  for(const patch of [
    r=>r.map(d=>d.service==='nap-commercial-admin'?{...d,previews_enabled:true}:d),
    r=>r.map(d=>d.service==='nap-commercial-admin'?{...d,enabled:undefined}:d),
    r=>r.map(d=>d.service==='nap-commercial-admin'?{...d,service:'wrong-worker'}:d),
    r=>[...r,{service:'nap-commercial-admin',hostname:'extra.example.org',enabled:true,previews_enabled:false}]
  ]){
    const f=fixture((p,r)=>p.endsWith('/workers/domains')?patch(r):r);
    await assert.rejects(verifyFirstRuntime(input,f.request,async()=>true),{message:'ADMIN_DOMAIN:DOMAIN_STATE'});
  }
});
test('incomplete account domain lists stop; transport error details never leak',async()=>{
  const f=fixture();
  await assert.rejects(verifyFirstRuntime(input,async(u,o)=>{
    const response=await f.request(u,o);
    if(u.endsWith('/workers/domains'))return {ok:true,json:async()=>({...await response.json(),result_info:{total_pages:2,total_count:100}})};
    return response;
  },async()=>true),{message:'DOMAIN_LIST:API'});
  await assert.rejects(verifyFirstRuntime(input,async()=>({ok:false,status:403}),async()=>true),{message:'DOMAIN_LIST:HTTP_403'});
  await assert.rejects(verifyFirstRuntime(input,async()=>{throw Error('private-value-never-log');},async()=>true),{message:'DOMAIN_LIST:UNEXPECTED_RESPONSE'});
});

test('commercial table failure reports only the numbered stage and stops immediately',async()=>{
  const f=fixture();let probes=0;
  await assert.rejects(verifyFirstRuntime(input,async(u,o)=>{
    if(u.endsWith('/query')&&++probes===4)return {ok:false,status:400};
    return f.request(u,o);
  },async()=>true),{message:'COMMERCIAL_DATA_04:HTTP_400'});
  assert.equal(probes,4);
});

test('post-provisioning review accepts exact secret metadata only, never reads values',async()=>{
  const mutate=(p,r)=>{
    const required=p.includes('nap-commercial-admin')?['ACTIVATION_HMAC_HEX']:['ACTIVATION_HMAC_HEX','LEASE_SIGNER_PKCS8_B64URL'];
    const entries=required.map(name=>({name,type:'secret_text'}));
    if(p.endsWith('/secrets'))return entries;
    if(p.endsWith('/settings'))return {...r,bindings:[...r.bindings,...entries]};
    return r;
  };
  const f=fixture(mutate);assert.equal(await verifyFirstRuntime(input,f.request,async()=>true,'provisioned'),true);
  assert.equal(f.calls.length,16);
  for(const patch of [[],[{name:'ACTIVATION_HMAC_HEX',type:'plain_text'}],[{name:'ACTIVATION_HMAC_HEX',type:'secret_text'},{name:'extra',type:'secret_text'}]]){
    const bad=fixture((p,r)=>p.endsWith('/secrets')?patch:mutate(p,r));
    await assert.rejects(verifyFirstRuntime(input,bad.request,async()=>true,'provisioned'),{message:'ADMIN_SECRETS:SECRET_SET'});
  }
  const bad=fixture((p,r)=>p.endsWith('/settings')?r:mutate(p,r));
  await assert.rejects(verifyFirstRuntime(input,bad.request,async()=>true,'provisioned'),{message:'ADMIN_BINDINGS:BINDINGS'});
});

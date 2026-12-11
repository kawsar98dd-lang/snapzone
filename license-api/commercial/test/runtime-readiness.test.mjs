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
    if(path.includes('/domains?'))r=[{service:c.name,hostname:new URL(c.vars.ADMIN_ORIGIN??c.vars.CUSTOMER_ORIGIN).hostname,enabled:true,previews_enabled:false}];
    else if(path.endsWith('/subdomain'))r={enabled:false,previews_enabled:false};
    else if(path.endsWith('/secrets'))r=[];
    else if(path.endsWith('/settings'))r={bindings:[{name:'COMMERCIAL_DB',type:'d1',database_id:input.databaseId},...Object.entries(c.vars).map(([name,text])=>({name,text,type:'plain_text'}))]};
    else if(path.endsWith('/query'))r=[{success:true,results:expectedSchema().filter(x=>x.startsWith('table:')).map(x=>({name:x.slice(6),n:0}))}];
    else throw Error('unexpected path');
    return {ok:true,json:async()=>({success:true,result:mutate(path,r)})};
  };
  return {request,calls};
}
test('runtime preflight checks exact domains, disabled state, D1 and empty key/data state without writes',async()=>{
  const f=fixture();assert.equal(await verifyFirstRuntime(input,f.request,async()=>true),true);
  assert.equal(f.calls.length,9);
  assert.equal(f.calls.filter(c=>c.method==='POST').length,1);
  assert.match(JSON.parse(f.calls.at(-1).body).sql,/^SELECT /);
});
test('runtime preflight stops for existing credentials/data, unexpected domain, preview or DB binding',async()=>{
  for(const mutate of [(p,r)=>p.endsWith('/secrets')?[{name:'ACTIVATION_HMAC_HEX'}]:r,(p,r)=>p.endsWith('/subdomain')?{enabled:true,previews_enabled:false}:r,(p,r)=>p.includes('/domains?')?[]:r,(p,r)=>p.endsWith('/settings')?{bindings:[]}:r,(p,r)=>p.endsWith('/query')?[{success:true,results:r[0].results.map(x=>({...x,n:1}))}]:r]){
    await assert.rejects(verifyFirstRuntime(input,fixture(mutate).request,async()=>true));
  }
});

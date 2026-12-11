import {test} from 'node:test';
import assert from 'node:assert/strict';
import {preflight,migrationConfig} from '../scripts/permanent-d1-preflight.mjs';
const input={accountId:'a'.repeat(32),databaseId:'12345678-1234-1234-1234-123456789abc',token:'fixture-token'};
function fixture({name='nap-commercial-apk',id=input.databaseId,rows=[{type:'table',name:'_cf_KV'}],success=true}={}){
  const calls=[];
  const request=async(url,opts)=>{
    calls.push({url,opts});
    return {ok:true,json:async()=>({success:true,result:opts.method==='GET'?{uuid:id,name}:[{success,results:rows}]})};
  };
  return {calls,request};
}
test('preflight performs only fixed identity GET and read-only schema query',async()=>{
  const {calls,request}=fixture(),r=await preflight(input,request),c=migrationConfig(r);
  assert.equal(c.d1_databases[0].database_id,input.databaseId);assert.equal(c.d1_databases[0].database_name,'nap-commercial-apk');assert.equal(c.vars.ADMIN_ENABLED,'false');assert.equal(c.workers_dev,false);assert.equal(c.preview_urls,false);
  assert.equal(calls.length,2);assert.equal(calls[0].opts.method,'GET');assert.equal(calls[1].opts.method,'POST');assert.match(JSON.parse(calls[1].opts.body).sql,/^SELECT type,name FROM sqlite_schema /);assert.equal(calls[1].opts.redirect,'error');
});
test('preflight denies wrong DB or unknown schema and malformed API result',async()=>{
  for(const patch of [{name:'thakbo-db'},{id:'bad'},{rows:[{type:'table',name:'commercial_customers'}]},{rows:[{type:'table',name:'d1_migrations'}]},{rows:[{type:'view',name:'other'}]},{rows:null},{success:false}])await assert.rejects(preflight(input,fixture(patch).request));
});
test('preflight rejects invalid credentials and IDs without any network call',async()=>{
  for(const patch of [{accountId:'bad'},{databaseId:'00000000-0000-0000-0000-000000000000'},{token:''},{token:'bad token'}]){const f=fixture();await assert.rejects(preflight({...input,...patch},f.request));assert.equal(f.calls.length,0);}
  assert.throws(()=>migrationConfig({name:'thakbo-db',databaseId:input.databaseId,systemTableCount:0}));
});

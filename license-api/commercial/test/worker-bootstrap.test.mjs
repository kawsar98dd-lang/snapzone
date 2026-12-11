import {test} from 'node:test';
import assert from 'node:assert/strict';
import {bootstrapConfigs,verifyWorkerNames} from '../scripts/prepare-worker-bootstrap.mjs';
import admin from '../src/admin-worker.mjs';
import customer from '../src/customer-worker.mjs';
const input={accountId:'a'.repeat(32),databaseId:'12345678-1234-1234-1234-123456789abc',token:'fixture',audience:'a'.repeat(64),ownerEmail:'owner@nap-fixture.org'};
test('bootstrap uses permanent D1 and fail-closed handlers without secrets or routes',async()=>{
  const c=bootstrapConfigs(input);
  for(const role of ['admin','customer']){
    const p=c[role];assert.equal(p.name,'nap-commercial-'+role);assert.equal(p.d1_databases[0].database_id,input.databaseId);assert.equal(p.d1_databases[0].database_name,'nap-commercial-apk');assert.equal(p.workers_dev,false);assert.equal(p.preview_urls,false);assert.equal(Object.hasOwn(p,'routes'),false);assert.equal(Object.hasOwn(p.vars,'ACTIVATION_HMAC_HEX'),false);
  }
  assert.equal((await admin.fetch(new Request(c.admin.vars.ADMIN_ORIGIN),c.admin.vars,{})).status,503);
  assert.equal((await customer.fetch(new Request(c.customer.vars.CUSTOMER_ORIGIN),c.customer.vars)).status,503);
  for(const patch of [{databaseId:'bad'},{audience:'bad'},{ownerEmail:'owner\n@example.org'}])assert.throws(()=>bootstrapConfigs({...input,...patch}));
});
test('first deployment stops on existing name, incomplete list or malformed response',async()=>{
  const make=(result,result_info)=>async()=>({ok:true,json:async()=>({success:true,result,result_info})});
  assert.equal(await verifyWorkerNames(input,'before',make([{id:'other'}])),true);
  for(const r of [[{id:'nap-commercial-admin'}],[{id:'nap-commercial-customer'}],[{}],null])await assert.rejects(verifyWorkerNames(input,'before',make(r)));
  await assert.rejects(verifyWorkerNames(input,'before',make([],{total_pages:2})));
  assert.equal(await verifyWorkerNames(input,'after',make([{id:'nap-commercial-admin'},{id:'nap-commercial-customer'}])),true);
  await assert.rejects(verifyWorkerNames(input,'after',make([{id:'nap-commercial-admin'}])));
});

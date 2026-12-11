import {test} from 'node:test';
import assert from 'node:assert/strict';
import {expectedSchema,names,verifyMigration} from '../scripts/migration-verification.mjs';
const input={accountId:'a'.repeat(32),databaseId:'12345678-1234-1234-1234-123456789abc',token:'fixture'};
function fixture({schema=expectedSchema().map(x=>{const [type,name]=x.split(':');return {type,name};}),ledger=names.map(name=>({name})),fk=[],bookmark='fixture',dbName='nap-commercial-apk'}={}){
  return async(url,o)=>({ok:true,json:async()=>({success:true,result:url.endsWith('/bookmark')?{bookmark}:o.method==='GET'?{uuid:input.databaseId,name:dbName}:[{success:true,results:JSON.parse(o.body).sql.includes('GLOB')?schema:JSON.parse(o.body).sql.includes('d1_migrations')?ledger:JSON.parse(o.body).sql.includes('foreign_key_check')?fk:[{type:'table',name:'_cf_KV'}]}]})});
}
test('first migration requires live pristine schema and recovery bookmark',async()=>{
  assert.equal(await verifyMigration('before',input,fixture()),true);
  await assert.rejects(verifyMigration('before',input,fixture({bookmark:''})));
  await assert.rejects(verifyMigration('before',input,fixture({dbName:'other'})));
});
test('postflight checks all named objects, exact ledger and foreign keys',async()=>{
  assert.equal(expectedSchema().length,32);
  assert.equal(await verifyMigration('after',input,fixture()),true);
  for(const patch of [{schema:[]},{ledger:[]},{fk:[{table:'commercial_devices'}]},{dbName:'other'}])await assert.rejects(verifyMigration('after',input,fixture(patch)));
});

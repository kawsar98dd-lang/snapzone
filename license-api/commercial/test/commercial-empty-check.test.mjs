import {test} from 'node:test';
import assert from 'node:assert/strict';
import {DatabaseSync} from 'node:sqlite';
import {verifyEmptyCommercialTables} from '../scripts/commercial-empty-check.mjs';
const tables=Array.from({length:9},(_,i)=>'commercial_fixture_'+i);
const response=results=>[{success:true,results}];
test('single-table probes work against SQLite, check all nine and never return customer fields',async()=>{
  const db=new DatabaseSync(':memory:');
  try{
    for(const t of tables)db.exec('CREATE TABLE '+t+'(private_value TEXT)');
    const calls=[];const query=async sql=>{calls.push(sql);assert.match(sql,/^SELECT 1 AS present FROM commercial_[a-z0-9_]+ LIMIT 1$/);return response(db.prepare(sql).all());};
    assert.equal(await verifyEmptyCommercialTables(tables,query),true);assert.equal(calls.length,9);
    for(const t of tables){db.prepare('INSERT INTO '+t+' VALUES (?)').run('private');await assert.rejects(verifyEmptyCommercialTables(tables,query),{message:'EXISTING_COMMERCIAL_DATA_STOP'});assert.equal(db.prepare('SELECT private_value FROM '+t).get().private_value,'private');db.exec('DELETE FROM '+t);}
  }finally{db.close();}
});
test('empty-state review fails closed on missing, malformed, duplicate, nonempty or rejected results',async()=>{
  for(const list of [[],[...tables.slice(0,8),tables[0]],[...tables.slice(0,8),'commercial_x; DROP TABLE x']])await assert.rejects(verifyEmptyCommercialTables(list,async()=>{throw Error('UNEXPECTED_CALL');}),{message:'TABLE_SET'});
  for(const r of [null,[],[{success:false,results:[]}],[{success:true}],[{success:true,results:null}], [{success:true,results:[]},{success:true,results:[]}]])await assert.rejects(verifyEmptyCommercialTables(tables,async()=>r),{message:'DATA_QUERY_RESPONSE'});
  await assert.rejects(verifyEmptyCommercialTables(tables,async()=>response([{present:1}])),{message:'EXISTING_COMMERCIAL_DATA_STOP'});
  const stages=[];await assert.rejects(verifyEmptyCommercialTables(tables,async()=>{throw Error('HTTP_400');},i=>stages.push(i)),{message:'HTTP_400'});assert.deepEqual(stages,[1]);
});

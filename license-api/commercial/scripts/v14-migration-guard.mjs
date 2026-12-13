// Explicitly approved additive migration guard. Only GET and fixed SELECT on live D1.
import {DatabaseSync} from 'node:sqlite';
import {readFileSync,readdirSync,writeFileSync,mkdirSync,copyFileSync} from 'node:fs';
import {join,resolve} from 'node:path';
import {pathToFileURL} from 'node:url';
import assert from 'node:assert/strict';
const name='nap-commercial-apk',uuid=/^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/;
const v1=["0001_control_plane.sql","0002_lease_issuance.sql","0003_activation_grants.sql","0004_admin_commands.sql"],v2=["0005_project_registry.sql","0006_project_admin.sql","0007_project_activation.sql","0008_project_slots.sql","0009_project_identity.sql"];
const all=[...v1,...v2];
const schema="SELECT type,name,sql FROM sqlite_schema WHERE name LIKE 'commercial_%' AND sql IS NOT NULL ORDER BY type,name";
const ledger='SELECT name FROM d1_migrations ORDER BY id';
const foreign='PRAGMA foreign_key_check';
const stable=rows=>JSON.stringify(rows.map(x=>[x.type,x.name,x.sql]).sort((a,b)=>JSON.stringify(a).localeCompare(JSON.stringify(b))));
const same=(a,b)=>JSON.stringify(a)===JSON.stringify(b);
function fail(code){throw Error(code);}
function source(n){return new URL((v1.includes(n)?'../migrations/':'../v13-staged/')+n,import.meta.url);}
function expected(){
 const db=new DatabaseSync(':memory:');
 try{
  db.exec('PRAGMA foreign_keys=ON');
  for(const n of v1)db.exec(readFileSync(source(n),'utf8'));
  const before=db.prepare(schema).all();
  for(const n of v2)db.exec(readFileSync(source(n),'utf8'));
  return {before,after:db.prepare(schema).all()};
 }finally{db.close();}
}
export async function check(mode,{accountId,databaseId,token},request=fetch){
 if(!['before','after'].includes(mode)||!/^[a-f0-9]{32}$/.test(accountId??'')||!uuid.test(databaseId??'')||databaseId==='00000000-0000-0000-0000-000000000000'||!token||/\s/.test(token))fail('CONFIG');
 const base='https://api.cloudflare.com/client/v4/accounts/'+accountId+'/d1/database/'+databaseId;
 async function call(path,sql){
  const r=await request(base+path,{method:sql?'POST':'GET',headers:{Authorization:'Bearer '+token,...(sql?{'Content-Type':'application/json'}:{})},...(sql?{body:JSON.stringify({sql,params:[]})}:{}),redirect:'error',signal:AbortSignal.timeout(20000)});
  if(!r.ok)fail('API_HTTP');const d=await r.json();if(d.success!==true)fail('API_RESPONSE');return d.result;
 }
 async function query(sql){const r=await call('/query',sql);if(!Array.isArray(r)||r.length!==1||r[0]?.success!==true||!Array.isArray(r[0].results))fail('QUERY');return r[0].results;}
 const info=await call('');
 if(info?.uuid!==databaseId||info?.name!==name)fail('D1_IDENTITY');
 const exp=expected();
 if(stable(await query(schema))!==stable(exp[mode]))fail('SCHEMA_DRIFT');
 if(!same((await query(ledger)).map(x=>x.name),mode==='before'?v1:all))fail('LEDGER_DRIFT');
 if((await query(foreign)).length)fail('FOREIGN_KEYS');
 const b=await call('/time_travel/bookmark');
 if(typeof b?.bookmark!=='string'||!b.bookmark.trim())fail('BOOKMARK');
 return {databaseId,mode,verified:true,objectCount:exp[mode].length};
}
function prepareConfig(verified,dir){
 if(verified.mode!=='before'||verified.verified!==true)fail('PREPARE');
 mkdirSync(dir,{mode:0o700});mkdirSync(join(dir,'migrations'),{mode:0o700});
 for(const n of all)copyFileSync(source(n),join(dir,'migrations',n));
 if(!same(readdirSync(join(dir,'migrations')).sort(),all))fail('MIGRATION_SET');
 writeFileSync(join(dir,'wrangler.json'),JSON.stringify({name:'nap-commercial-admin',compatibility_date:'2026-12-10',d1_databases:[{binding:'COMMERCIAL_DB',database_name:name,database_id:verified.databaseId,migrations_dir:'migrations',migrations_table:'d1_migrations'}]}),{mode:0o600,flag:'wx'});
}
async function selfTest(){
 const exp=expected(),accountId='1'.repeat(32),databaseId='12345678-1234-1234-1234-123456789abc',token='fixture';
 const fake=(mode,override={})=>async (url,init)=>{
  let result;
  if(url.endsWith('/time_travel/bookmark'))result={bookmark:'fixture-bookmark'};
  else if(url.endsWith('/query')){
   const {sql}=JSON.parse(init.body);
   const rows=sql===schema?exp[mode]:sql===ledger?(mode==='before'?v1:all).map(name=>({name})):sql===foreign?[]:null;
   assert.ok(rows);result=[{success:true,results:sql===override.sql?override.rows:rows}];
  }else result={name:override.name??name,uuid:databaseId};
  return new Response(JSON.stringify({success:true,result}));
 };
 const input={accountId,databaseId,token};
 assert.equal((await check('before',input,fake('before'))).verified,true);
 assert.equal((await check('after',input,fake('after'))).verified,true);
 await assert.rejects(()=>check('before',input,fake('before',{name:'wrong'})),/D1_IDENTITY/);
 await assert.rejects(()=>check('before',input,fake('after')),/SCHEMA_DRIFT/);
 await assert.rejects(()=>check('before',input,fake('before',{sql:ledger,rows:[]})),/LEDGER_DRIFT/);
 await assert.rejects(()=>check('before',input,fake('before',{sql:foreign,rows:[{}]})),/FOREIGN_KEYS/);
 console.log('V14_MIGRATION_GUARD_SELFTEST_6_PASS');
}
if(process.argv[1]&&import.meta.url===pathToFileURL(process.argv[1]).href){
 try{
  const mode=process.argv[2];
  if(mode==='--self-test')await selfTest();
  else{
   const v=await check(mode,{accountId:process.env.CLOUDFLARE_ACCOUNT_ID,databaseId:process.env.COMMERCIAL_D1_ID,token:process.env.CLOUDFLARE_API_TOKEN});
   if(mode==='before')prepareConfig(v,resolve(process.argv[3]));
   console.log(JSON.stringify({verified:v.verified,mode:v.mode,commercialObjectCount:v.objectCount}));
  }
 }catch(e){console.error('V14_MIGRATION_STOP '+(/^[A-Z_]+$/.test(e?.message??'')?e.message:'CHECK_FAILED'));process.exitCode=1;}
}

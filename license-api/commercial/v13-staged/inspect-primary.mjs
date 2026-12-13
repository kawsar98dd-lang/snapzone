// Read-only inspection of the existing PRIMARY database. No config generation or migrations.
import {DatabaseSync} from 'node:sqlite';
import {readFileSync,readdirSync} from 'node:fs';
import {pathToFileURL} from 'node:url';
const schemaSql="SELECT type,name,sql FROM sqlite_schema WHERE name LIKE 'commercial_%' AND sql IS NOT NULL ORDER BY type,name";
function expected(){
 const db=new DatabaseSync(':memory:');db.exec('PRAGMA foreign_keys=ON');
 try{
  const stages=[];
  for(const [dir,pattern,count] of [['../migrations/',/^000[1-4]_.*\.sql$/,4],['./',/^000[5-9]_.*\.sql$/,5]]){
   const base=new URL(dir,import.meta.url),names=readdirSync(base).filter(x=>pattern.test(x)).sort();
   if(names.length!==count)throw Error('LOCAL_SCHEMA');
   for(const name of names)db.exec(readFileSync(new URL(name,base),'utf8'));
   stages.push(db.prepare(schemaSql).all());
  }
  return stages;
 }finally{db.close();}
}
export async function inspectPrimary({accountId,databaseId,token,workerReadToken},request=fetch){
 if(!/^[0-9a-f]{32}$/.test(accountId??'')||!/^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$/.test(databaseId??'')||databaseId==='00000000-0000-0000-0000-000000000000'||typeof token!=='string'||!token||/\s/.test(token))throw Error('CONFIG');
 const base='https://api.cloudflare.com/client/v4/accounts/'+accountId+'/d1/database/'+databaseId;
 async function call(suffix,body){
  const r=await request(base+suffix,{method:body?'POST':'GET',headers:{Authorization:'Bearer '+token,...(body?{'Content-Type':'application/json'}:{})},...(body?{body:JSON.stringify(body)}:{}),redirect:'error',signal:AbortSignal.timeout(15000)});
  if(!r.ok)throw Error('HTTP');const d=await r.json();if(d.success!==true)throw Error('API');return d.result;
 }
 const info=await call('',null);if(info?.uuid!==databaseId||info?.name!=='nap-commercial-apk')throw Error('D1_IDENTITY');
 const r=await call('/query',{sql:schemaSql,params:[]});
 if(!Array.isArray(r)||r.length!==1||r[0].success!==true||!Array.isArray(r[0].results))throw Error('SCHEMA');
 const canonical=rows=>JSON.stringify(rows.map(x=>[x.type,x.name,x.sql]).sort((a,b)=>JSON.stringify(a).localeCompare(JSON.stringify(b))));
 const [v1,v2]=expected(),actual=canonical(r[0].results);
 const state=actual===canonical(v1)?'BASELINE_0001_0004':actual===canonical(v2)?'STAGED_0001_0009':'MANUAL_SCHEMA_REVIEW_REQUIRED';
 // Do not expose database identifiers, SQL, credentials, or customer data in CI logs.
 // Do not broaden the existing preflight token permissions if checks are denied.
 const bindings={};
 const workerToken=workerReadToken||token;
 if(typeof workerToken!=='string'||!workerToken||/\s/.test(workerToken))throw Error('WORKER_READ_CONFIG');
 for(const name of ['nap-commercial-admin','nap-commercial-customer']){
  try{
   const response=await request('https://api.cloudflare.com/client/v4/accounts/'+accountId+'/workers/scripts/'+name+'/settings',{method:'GET',headers:{Authorization:'Bearer '+workerToken},redirect:'error',signal:AbortSignal.timeout(15000)});
   if(!response.ok){bindings[name]='UNVERIFIED_HTTP_'+response.status;continue;}
   const data=await response.json();
   const entries=data.result?.bindings;
   if(data.success!==true||!Array.isArray(entries)){bindings[name]='UNVERIFIED_RESPONSE';continue;}
   const match=entries.filter(b=>b.name==='COMMERCIAL_DB'&&b.type==='d1');
   bindings[name]=match.length===1&&(match[0].database_id??match[0].id)===databaseId?'MATCH':'MISMATCH';
  }catch{bindings[name]='UNVERIFIED';}
 }
 let bookmarkAvailable=false;
 try{const result=await call('/time_travel/bookmark',null);bookmarkAvailable=typeof result?.bookmark==='string'&&result.bookmark.length>0;}catch{}
 return {identityConfirmed:true,schemaState:state,commercialObjectCount:r[0].results.length,bindings,workerBindingVerified:Object.values(bindings).every(x=>x==='MATCH'),bookmarkAvailable,backupRestoreVerified:false,productionReady:false};
}
if(process.argv[1]&&import.meta.url===pathToFileURL(process.argv[1]).href){
 try{const result=await inspectPrimary({accountId:process.env.CLOUDFLARE_ACCOUNT_ID,databaseId:process.env.COMMERCIAL_D1_ID,token:process.env.CLOUDFLARE_API_TOKEN,workerReadToken:process.env.CLOUDFLARE_WORKERS_READ_TOKEN});console.log(JSON.stringify(result));if(result.schemaState==='MANUAL_SCHEMA_REVIEW_REQUIRED'||!result.workerBindingVerified||!result.bookmarkAvailable)process.exitCode=1;}
 catch{console.error('PRIMARY_READONLY_PREFLIGHT_FAILED');process.exitCode=1;}
}

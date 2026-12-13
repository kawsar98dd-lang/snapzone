// Owner-approved backup only. No D1 import, migration or deployment requests.
import {DatabaseSync} from 'node:sqlite';
import {readFileSync,readdirSync,writeFileSync,mkdtempSync,rmSync,mkdirSync} from 'node:fs';
import {tmpdir} from 'node:os';
import {join} from 'node:path';
import {createHash} from 'node:crypto';
import {spawnSync} from 'node:child_process';
import {pathToFileURL} from 'node:url';
const schema="SELECT type,name,sql FROM sqlite_schema WHERE name LIKE 'commercial_%' AND sql IS NOT NULL ORDER BY type,name";
const sha=x=>createHash('sha256').update(x).digest('hex');
const fail=()=>{throw Error('BACKUP_GATE');};
function apply(db,dir,pattern,count){
 const base=new URL(dir,import.meta.url),names=readdirSync(base).filter(x=>pattern.test(x)).sort();
 if(names.length!==count)fail();
 for(const name of names)db.exec(readFileSync(new URL(name,base),'utf8'));
}
const baseline=db=>apply(db,'../migrations/',/^000[1-4]_.*\.sql$/,4);
const staged=db=>apply(db,'./',/^000[5-9]_.*\.sql$/,5);
const objects=db=>JSON.stringify(db.prepare(schema).all());
function snapshot(db,names){
 return names.map(name=>{
  if(!/^[a-zA-Z0-9_]+$/.test(name))fail();
  const stmt=db.prepare('SELECT * FROM "'+name+'"');stmt.setReadBigInts(true);
  const rows=stmt.all().map(r=>JSON.stringify(r,(_,v)=>typeof v==='bigint'?{integer:String(v)}:v instanceof Uint8Array?{blob:Buffer.from(v).toString('base64')}:v)).sort();
  return [name,rows.length,sha(JSON.stringify(rows))];
 });
}
function integrity(db){
 if(db.prepare('PRAGMA integrity_check').all().some(x=>Object.values(x)[0]!=='ok')||db.prepare('PRAGMA foreign_key_check').all().length)fail();
}
export function rehearse(dump){
 const expected=new DatabaseSync(':memory:'),recovered=new DatabaseSync(':memory:');
 try{
  expected.exec('PRAGMA foreign_keys=ON');baseline(expected);
  // Trusted Cloudflare SQL export only. No filesystem attachment or extensions.
  if(/^\s*\.(?:read|shell|system|load|open)\b/im.test(dump)||/\bATTACH\s+(?:DATABASE\s+)?/i.test(dump)||/\bload_extension\s*\(/i.test(dump))fail();
  recovered.exec('PRAGMA foreign_keys=OFF');recovered.exec(dump);recovered.exec('PRAGMA foreign_keys=ON');
  integrity(recovered);if(objects(recovered)!==objects(expected))fail();
  const names=recovered.prepare("SELECT name FROM sqlite_schema WHERE type='table' AND name NOT LIKE 'sqlite_%' AND name NOT LIKE '_cf_%' ORDER BY name").all().map(x=>x.name);
  const before=snapshot(recovered,names);
  staged(recovered);staged(expected);integrity(recovered);
  if(objects(recovered)!==objects(expected)||JSON.stringify(snapshot(recovered,names))!==JSON.stringify(before))fail();
  return {baselineExact:true,integrityPassed:true,foreignKeysPassed:true,legacyTablesPreserved:true,stagedSchemaExact:true};
 }finally{recovered.close();expected.close();}
}
export async function downloadExport({account,database,token},request=fetch){
 if(!/^[a-f0-9]{32}$/.test(account??'')||!/^[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}$/.test(database??'')||!token||/\s/.test(token))fail();
 const base='https://api.cloudflare.com/client/v4/accounts/'+account+'/d1/database/'+database;
 async function call(path,body){
  const r=await request(base+path,{method:body?'POST':'GET',headers:{Authorization:'Bearer '+token,...(body?{'Content-Type':'application/json'}:{})},...(body?{body:JSON.stringify(body)}:{}),redirect:'error',signal:AbortSignal.timeout(20000)});
  if(!r.ok)fail();const data=await r.json();if(data.success!==true)fail();return data.result;
 }
 const info=await call('',null);if(info?.uuid!==database||info.name!=='nap-commercial-apk')fail();
 const expected=new DatabaseSync(':memory:');
 try{
  expected.exec('PRAGMA foreign_keys=ON');baseline(expected);
  const r=await call('/query',{sql:schema,params:[]});
  if(r?.length!==1||r[0].success!==true||JSON.stringify(r[0].results.map(x=>({type:x.type,name:x.name,sql:x.sql})))!==objects(expected))fail();
 }finally{expected.close();}
 let bookmark;
 for(let i=0;i<60;i++){
  const r=await call('/export',{output_format:'polling',dump_options:{compatibility:'sqlite3_cli_only'},...(bookmark?{current_bookmark:bookmark}:{})});
  if(typeof r?.at_bookmark!=='string'||!r.at_bookmark||bookmark&&bookmark!==r.at_bookmark)fail();
  bookmark=r.at_bookmark;
  if(r.status==='complete'){
   const u=new URL(r.result?.signed_url);if(u.protocol!=='https:'||u.username||u.password)fail();
   // Do not send the account API credential to the signed download URL.
   const d=await request(u.href,{redirect:'error',signal:AbortSignal.timeout(30000)});
   if(!d.ok||!d.body)fail();
   const reader=d.body.getReader(),chunks=[];let size=0;
   try{while(true){const {value,done}=await reader.read();if(done)break;size+=value.length;if(size>32*1024*1024){await reader.cancel();fail();}chunks.push(value);}}finally{reader.releaseLock();}
   const sql=new TextDecoder('utf-8',{fatal:true}).decode(Buffer.concat(chunks));if(!sql.trim())fail();
   return {sql,bookmark};
  }
  if(r.status!=='active')fail();
  await new Promise(r=>setTimeout(r,1500));
 }
 fail();
}
function gpg(args,password,home){
 const env={...process.env,GNUPGHOME:home};delete env.CLOUDFLARE_BACKUP_TOKEN;delete env.BACKUP_PASSPHRASE;
 const r=spawnSync('gpg',['--batch','--yes','--no-tty','--pinentry-mode','loopback','--passphrase-fd','0',...args],{input:password+'\n',env,stdio:['pipe','ignore','ignore'],timeout:120000});
 if(r.status!==0)fail();
}
export function encryptVerified(payload,output,password){
 if(typeof password!=='string'||password.length<24||password.length>200||/[\r\n]/.test(password))fail();
 const dir=mkdtempSync(join(tmpdir(),'tgp-private-')),home=join(dir,'gnupg'),raw=join(dir,'backup.json'),cipher=join(dir,'backup.gpg'),restored=join(dir,'recovered.json');
 mkdirSync(home,{mode:0o700});
 try{
  const data=JSON.stringify(payload);writeFileSync(raw,data,{mode:0o600});
  gpg(['--symmetric','--cipher-algo','AES256','--s2k-mode','3','--s2k-digest-algo','SHA512','--s2k-count','65011712','--output',cipher,raw],password,home);
  gpg(['--decrypt','--output',restored,cipher],password,home);
  if(!readFileSync(raw).equals(readFileSync(restored)))fail();
  const check=JSON.parse(readFileSync(restored,'utf8'));if(check.sqlSha256!==sha(check.sql))fail();
  const verified=rehearse(check.sql);
  writeFileSync(output,readFileSync(cipher),{mode:0o600,flag:'wx'});return verified;
 }finally{rmSync(dir,{recursive:true,force:true});}
}
export function selfTest(){
 const db=new DatabaseSync(':memory:');
 try{
  db.exec('PRAGMA foreign_keys=ON');baseline(db);
  db.exec("CREATE TABLE fixture_extra (id INTEGER PRIMARY KEY, value TEXT NOT NULL); INSERT INTO fixture_extra VALUES(1,'recovery fixture')");
  const rows=db.prepare("SELECT type,name,sql FROM sqlite_schema WHERE sql IS NOT NULL AND name NOT LIKE 'sqlite_%' ORDER BY CASE type WHEN 'table' THEN 1 WHEN 'index' THEN 2 ELSE 3 END,name").all();
  const dump=rows.filter(x=>x.type==='table').map(x=>x.sql+';').join('\n')+"\nINSERT INTO fixture_extra VALUES(1,'recovery fixture');\n"+rows.filter(x=>x.type!=='table').map(x=>x.sql+';').join('\n');
  rehearse(dump);
  let denied=false;try{rehearse(dump+'\nDROP TABLE commercial_customers;');}catch{denied=true;}if(!denied)fail();
  const dir=mkdtempSync(join(tmpdir(),'tgp-selftest-'));
  try{encryptVerified({sql:dump,sqlSha256:sha(dump)},join(dir,'test.gpg'),'synthetic-fixture-password-not-real-123');}
  finally{rmSync(dir,{recursive:true,force:true});}
  console.log('BACKUP_SELFTEST_PASS_LOCAL_FIXTURE');
 }finally{db.close();}
}
if(process.argv[1]&&import.meta.url===pathToFileURL(process.argv[1]).href){
 try{
  if(process.argv[2]==='--self-test')selfTest();
  else{
   if(process.argv[2]!=='--owner-approved-export'||process.env.BACKUP_MAINTENANCE_APPROVED!=='nap-commercial-apk')fail();
   const password=process.env.BACKUP_PASSPHRASE;if(!password||password.length<24||password.length>200||/[\r\n]/.test(password))fail();
   const data=await downloadExport({account:process.env.CLOUDFLARE_ACCOUNT_ID,database:process.env.COMMERCIAL_D1_ID,token:process.env.CLOUDFLARE_BACKUP_TOKEN});
   const verified=encryptVerified({format:'TGP-D1-BACKUP-1',database:'nap-commercial-apk',bookmark:data.bookmark,createdAt:new Date().toISOString(),sqlSha256:sha(data.sql),sql:data.sql},process.argv[3],password);
   console.log(JSON.stringify({...verified,encryptedRoundTrip:true,liveDatabaseExported:true,productionMigrated:false}));
  }
 }catch{console.error('BACKUP_OR_RECOVERY_GATE_FAILED');process.exitCode=1;}
}

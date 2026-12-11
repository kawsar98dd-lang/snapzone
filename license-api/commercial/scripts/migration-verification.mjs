import {readFileSync,readdirSync} from 'node:fs';
import {pathToFileURL} from 'node:url';
import {preflight} from './permanent-d1-preflight.mjs';
const dir=new URL('../migrations/',import.meta.url);
export const names=['0001_control_plane.sql','0002_lease_issuance.sql','0003_activation_grants.sql','0004_admin_commands.sql'];
export function expectedSchema(){
  if(JSON.stringify(readdirSync(dir).sort())!==JSON.stringify(names))throw Error('MIGRATION_SET');
  const sql=names.map(n=>readFileSync(new URL(n,dir),'utf8')).join('\n');
  const objects=[...sql.matchAll(/^CREATE (?:UNIQUE )?(TABLE|INDEX|TRIGGER) (commercial_[a-z0-9_]+)\b/gm)].map(m=>m[1].toLowerCase()+':'+m[2]).sort();
  if(objects.length!==32||new Set(objects).size!==32)throw Error('MIGRATION_OBJECTS');
  return objects;
}
export async function verifyMigration(mode,input,request=fetch){
  const {accountId,databaseId,token}=input;
  if(!/^[a-f0-9]{32}$/.test(accountId??'')||!/^[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}$/.test(databaseId??'')||!token||/\s/.test(token))throw Error('CONFIG');
  const expected=expectedSchema();
  const url='https://api.cloudflare.com/client/v4/accounts/'+accountId+'/d1/database/'+databaseId;
  async function call(suffix,sql){
    const r=await request(url+suffix,{method:sql?'POST':'GET',headers:{Authorization:'Bearer '+token,...(sql?{'Content-Type':'application/json'}:{})},...(sql?{body:JSON.stringify({sql,params:[]})}:{}),redirect:'error',signal:AbortSignal.timeout(15000)});
    if(!r.ok)throw Error('API');const j=await r.json();if(j.success!==true)throw Error('API');return j.result;
  }
  async function query(sql){const r=await call('/query',sql);if(!Array.isArray(r)||r.length!==1||r[0]?.success!==true||!Array.isArray(r[0].results))throw Error('QUERY');return r[0].results;}
  if(mode==='before'){
    await preflight(input,request);
    const b=await call('/time_travel/bookmark');if(typeof b?.bookmark!=='string'||!b.bookmark.trim())throw Error('BOOKMARK');
    return true;
  }
  if(mode!=='after')throw Error('MODE');
  const db=await call('');if(db?.uuid!==databaseId||db?.name!=='nap-commercial-apk')throw Error('D1_IDENTITY');
  const rows=await query("SELECT type,name FROM sqlite_schema WHERE name GLOB 'commercial_*' ORDER BY type,name");
  const actual=rows.map(r=>r.type+':'+r.name).sort();
  if(JSON.stringify(actual)!==JSON.stringify(expected))throw Error('SCHEMA');
  const ledger=await query('SELECT name FROM d1_migrations ORDER BY id');
  if(JSON.stringify(ledger.map(r=>r.name))!==JSON.stringify(names))throw Error('LEDGER');
  const fk=await query('PRAGMA foreign_key_check');if(fk.length)throw Error('FOREIGN_KEYS');
  return true;
}
if(process.argv[1]&&import.meta.url===pathToFileURL(process.argv[1]).href){
  try{if(process.argv.length!==3)throw Error('INPUT');await verifyMigration(process.argv[2],{accountId:process.env.CLOUDFLARE_ACCOUNT_ID,databaseId:process.env.COMMERCIAL_D1_ID,token:process.env.CLOUDFLARE_API_TOKEN});console.log('MIGRATION_'+process.argv[2].toUpperCase()+'_VERIFIED');}
  catch{console.error('MIGRATION_VERIFICATION_FAILED_STOP_AND_REVIEW');process.exitCode=1;}
}

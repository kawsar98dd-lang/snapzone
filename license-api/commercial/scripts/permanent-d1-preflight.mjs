import {writeFileSync} from 'node:fs';
import {fileURLToPath,pathToFileURL} from 'node:url';

const NAME='nap-commercial-apk';
const uuid=/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const zero='00000000-0000-0000-0000-000000000000';
const schemaSql="SELECT type,name FROM sqlite_schema WHERE type IN ('table','index','trigger','view') ORDER BY type,name";
export async function preflight({accountId,databaseId,token},request=fetch){
  if(!/^[0-9a-f]{32}$/.test(accountId??'')||!uuid.test(databaseId??'')||databaseId===zero||typeof token!=='string'||!token.trim()||/\s/.test(token))throw Error('CONFIG');
  const url='https://api.cloudflare.com/client/v4/accounts/'+accountId+'/d1/database/'+databaseId;
  async function call(suffix,body){
    const response=await request(url+suffix,{method:body?'POST':'GET',headers:{Authorization:'Bearer '+token,...(body?{'Content-Type':'application/json'}:{})},...(body?{body:JSON.stringify(body)}:{}),redirect:'error',signal:AbortSignal.timeout(15000)});
    if(!response.ok)throw Error('CLOUDFLARE_REQUEST');
    const data=await response.json();
    if(data.success!==true)throw Error('CLOUDFLARE_RESPONSE');
    return data.result;
  }
  const db=await call('',null);
  if(db?.uuid!==databaseId||db?.name!==NAME)throw Error('D1_IDENTITY');
  const result=await call('/query',{sql:schemaSql,params:[]});
  if(!Array.isArray(result)||result.length!==1||result[0]?.success!==true||!Array.isArray(result[0].results))throw Error('SCHEMA_RESPONSE');
  // First migration only. Unknown objects or prior migration history require manual review.
  const rows=result[0].results;
  if(rows.length>1||rows.some(r=>r?.type!=='table'||r?.name!=='_cf_KV'))throw Error('SCHEMA_NOT_PRISTINE');
  return {name:NAME,databaseId,systemTableCount:rows.length};
}
export function migrationConfig(verified){
  if(verified?.name!==NAME||!uuid.test(verified.databaseId??'')||verified.databaseId===zero||![0,1].includes(verified.systemTableCount))throw Error('D1_PREFLIGHT_REQUIRED');
  return {name:'nap-commercial-admin',main:'src/admin-worker.mjs',compatibility_date:'2026-12-10',workers_dev:false,preview_urls:false,vars:{ADMIN_ENABLED:'false'},d1_databases:[{binding:'COMMERCIAL_DB',database_name:NAME,database_id:verified.databaseId,migrations_dir:'migrations'}]};
}
if(process.argv[1]&&import.meta.url===pathToFileURL(process.argv[1]).href){
  try{
    if(process.argv.length!==2&&!(process.argv.length===3&&process.argv[2]==='--prepare-migration-config'))throw Error('INPUT');
    const verified=await preflight({accountId:process.env.CLOUDFLARE_ACCOUNT_ID,databaseId:process.env.COMMERCIAL_D1_ID,token:process.env.CLOUDFLARE_API_TOKEN});
    if(process.argv[2])writeFileSync(fileURLToPath(new URL('../wrangler.migration-only.private.json',import.meta.url)),JSON.stringify(migrationConfig(verified),null,2)+'\n',{flag:'wx',mode:0o600});
    console.log('D1_IDENTITY_AND_INITIAL_SCHEMA_OK_NO_MIGRATION');
  }catch{console.error('D1_PREFLIGHT_FAILED_NO_MIGRATION');process.exitCode=1;}
}

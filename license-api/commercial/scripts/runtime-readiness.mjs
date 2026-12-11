import {pathToFileURL} from 'node:url';
import {verifyMigration,expectedSchema} from './migration-verification.mjs';
import {bootstrapConfigs} from './prepare-worker-bootstrap.mjs';

// Read-only, first provisioning only. Never logs API responses or secret values.
export async function verifyFirstRuntime(input,request=fetch,migrationCheck=verifyMigration){
  const configs=bootstrapConfigs(input);
  const {accountId,token,databaseId}=input;
  if(!/^[a-f0-9]{32}$/.test(accountId??'')||typeof token!=='string'||!token||/\s/.test(token))throw Error('CONFIG');
  const root='https://api.cloudflare.com/client/v4/accounts/'+accountId;
  async function call(path,sql){
    const r=await request(root+path,{method:sql?'POST':'GET',headers:{Authorization:'Bearer '+token,...(sql?{'Content-Type':'application/json'}:{})},...(sql?{body:JSON.stringify({sql,params:[]})}:{}),redirect:'error',signal:AbortSignal.timeout(15000)});
    if(!r.ok)throw Error('API');
    const j=await r.json();if(j.success!==true||j.result==null||j.result_info?.total_pages>1||(Array.isArray(j.result)&&j.result_info?.total_count>j.result.length))throw Error('API');
    return j.result;
  }
  await migrationCheck('after',input,request);
  for(const config of Object.values(configs)){
    const name=config.name,path='/workers/scripts/'+name;
    const domain=new URL(config.vars.ADMIN_ORIGIN??config.vars.CUSTOMER_ORIGIN).hostname;
    const domains=await call('/workers/domains?service='+name);
    if(!Array.isArray(domains)||domains.length!==1||domains[0].service!==name||domains[0].hostname!==domain||domains[0].enabled!==true||domains[0].previews_enabled!==false)throw Error('DOMAIN_STATE');
    const sub=await call(path+'/subdomain');
    if(sub.enabled!==false||sub.previews_enabled!==false)throw Error('PREVIEW_STATE');
    const secrets=await call(path+'/secrets');
    if(!Array.isArray(secrets)||secrets.length!==0)throw Error('EXISTING_SECRETS_STOP');
    const settings=await call(path+'/settings'),bindings=settings.bindings;
    if(!Array.isArray(bindings)||bindings.length!==Object.keys(config.vars).length+1)throw Error('BINDINGS');
    if(new Set(bindings.map(b=>b.name)).size!==bindings.length)throw Error('BINDINGS');
    const db=bindings.find(b=>b.name==='COMMERCIAL_DB');
    if(db?.type!=='d1'||(db.database_id??db.id)!==databaseId)throw Error('D1_BINDING');
    for(const [key,value] of Object.entries(config.vars)){
      const b=bindings.find(b=>b.name===key);if(b?.type!=='plain_text'||b.text!==value)throw Error('VARIABLE_STATE');
    }
  }
  // Before creating any new cryptographic identity, all commercial tables must be empty.
  const tables=expectedSchema().filter(x=>x.startsWith('table:')).map(x=>x.slice(6));
  if(tables.length!==9||tables.some(x=>!/^commercial_[a-z0-9_]+$/.test(x)))throw Error('TABLE_SET');
  const sql=tables.map(t=>"SELECT '"+t+"' AS name,count(*) AS n FROM "+t).join(' UNION ALL ');
  const rows=await call('/d1/database/'+databaseId+'/query',sql);
  const counts=rows?.[0]?.results;
  if(!Array.isArray(rows)||rows.length!==1||rows[0]?.success!==true||!Array.isArray(counts)||counts.length!==tables.length||new Set(counts.map(x=>x.name)).size!==tables.length||counts.some(x=>!tables.includes(x.name)||x.n!==0))throw Error('EXISTING_COMMERCIAL_DATA_STOP');
  return true;
}
if(process.argv[1]&&import.meta.url===pathToFileURL(process.argv[1]).href){
  try{
    await verifyFirstRuntime({accountId:process.env.CLOUDFLARE_ACCOUNT_ID,token:process.env.CLOUDFLARE_API_TOKEN,databaseId:process.env.COMMERCIAL_D1_ID,audience:process.env.COMMERCIAL_ADMIN_AUD,ownerEmail:process.env.COMMERCIAL_ADMIN_EMAIL});
    console.log('FIRST_RUNTIME_REVIEW_OK_NO_WRITES');
  }catch{console.error('FIRST_RUNTIME_REVIEW_STOP_NO_WRITES');process.exitCode=1;}
}

import {pathToFileURL} from 'node:url';
import {verifyMigration,expectedSchema} from './migration-verification.mjs';
import {bootstrapConfigs} from './prepare-worker-bootstrap.mjs';
import {verifyEmptyCommercialTables} from './commercial-empty-check.mjs';

// Read-only, first provisioning only. Never logs API responses or secret values.
export async function verifyFirstRuntime(input,request=fetch,migrationCheck=verifyMigration,mode='first'){
  // Fixed, non-sensitive diagnostic codes only. No API payloads or actual values.
  let stage='CONFIG';
  try {
  if(!['first','provisioned'].includes(mode))throw Error('CONFIG');
  const configs=bootstrapConfigs(input);
  const {accountId,token,databaseId}=input;
  if(!/^[a-f0-9]{32}$/.test(accountId??'')||typeof token!=='string'||!token||/\s/.test(token))throw Error('CONFIG');
  const root='https://api.cloudflare.com/client/v4/accounts/'+accountId;
  async function call(path,sql){
    const r=await request(root+path,{method:sql?'POST':'GET',headers:{Authorization:'Bearer '+token,...(sql?{'Content-Type':'application/json'}:{})},...(sql?{body:JSON.stringify({sql,params:[]})}:{}),redirect:'error',signal:AbortSignal.timeout(15000)});
    if(!r.ok)throw Error('HTTP_'+(Number.isInteger(r.status)&&r.status>=400&&r.status<=599?r.status:'ERROR'));
    const j=await r.json();if(j.success!==true||j.result==null||j.result_info?.total_pages>1||(Array.isArray(j.result)&&j.result_info?.total_count>j.result.length))throw Error('API');
    return j.result;
  }
  stage='D1_MIGRATION';
  await migrationCheck('after',input,request);
  // Use the full account domain list: filtered total_count can describe
  // the unfiltered collection. Never interpret a partial list as safe.
  stage='DOMAIN_LIST';
  const allDomains=await call('/workers/domains');
  if(!Array.isArray(allDomains)||allDomains.some(d=>typeof d?.service!=='string'||typeof d?.hostname!=='string'))throw Error('DOMAIN_LIST_SHAPE');
  for(const config of Object.values(configs)){
    const name=config.name,path='/workers/scripts/'+name;
    const domain=new URL(config.vars.ADMIN_ORIGIN??config.vars.CUSTOMER_ORIGIN).hostname;
    const role=name.endsWith('-admin')?'ADMIN':'CUSTOMER';
    stage=role+'_DOMAIN';
    const domains=allDomains.filter(d=>d.service===name||d.hostname===domain);
    if(!Array.isArray(domains)||domains.length!==1||domains[0].service!==name||domains[0].hostname!==domain||domains[0].enabled!==true||domains[0].previews_enabled!==false)throw Error('DOMAIN_STATE');
    stage=role+'_PREVIEW';
    const sub=await call(path+'/subdomain');
    if(sub.enabled!==false||sub.previews_enabled!==false)throw Error('PREVIEW_STATE');
    stage=role+'_SECRETS';
    const secrets=await call(path+'/secrets');
    const required=mode==='first'?[]:role==='ADMIN'?['ACTIVATION_HMAC_HEX']:['ACTIVATION_HMAC_HEX','LEASE_SIGNER_PKCS8_B64URL'];
    if(!Array.isArray(secrets)||secrets.length!==required.length||new Set(secrets.map(s=>s?.name)).size!==required.length||secrets.some(s=>s?.type!=='secret_text'||!required.includes(s.name)))throw Error(mode==='first'?'EXISTING_SECRETS_STOP':'SECRET_SET');

    stage=role+'_BINDINGS';
    const settings=await call(path+'/settings'),bindings=settings.bindings;
    if(!Array.isArray(bindings)||bindings.length!==Object.keys(config.vars).length+1+required.length)throw Error('BINDINGS');
    for(const key of required)if(bindings.find(b=>b.name===key)?.type!=='secret_text')throw Error('SECRET_SET');
    if(new Set(bindings.map(b=>b.name)).size!==bindings.length)throw Error('BINDINGS');
    const db=bindings.find(b=>b.name==='COMMERCIAL_DB');
    if(db?.type!=='d1'||(db.database_id??db.id)!==databaseId)throw Error('D1_BINDING');
    for(const [key,value] of Object.entries(config.vars)){
      const b=bindings.find(b=>b.name===key);if(b?.type!=='plain_text'||b.text!==value)throw Error('VARIABLE_STATE');
    }
  }
  // Before creating any new cryptographic identity, all commercial tables must be empty.
  stage='COMMERCIAL_DATA';
  const tables=expectedSchema().filter(x=>x.startsWith('table:')).map(x=>x.slice(6));
  await verifyEmptyCommercialTables(tables,sql=>call('/d1/database/'+databaseId+'/query',sql),i=>{stage='COMMERCIAL_DATA_0'+i;});
  return true;
  } catch(e) {
    const allowed=new Set(['CONFIG','BOOTSTRAP_CONFIG','API','D1_IDENTITY','SCHEMA','LEDGER','FOREIGN_KEYS','QUERY','MIGRATION_SET','MIGRATION_OBJECTS','DOMAIN_LIST_SHAPE','DOMAIN_STATE','PREVIEW_STATE','EXISTING_SECRETS_STOP','SECRET_SET','BINDINGS','D1_BINDING','VARIABLE_STATE','TABLE_SET','DATA_QUERY_RESPONSE','EXISTING_COMMERCIAL_DATA_STOP']);
    const raw=e?.message;
    const reason=typeof raw==='string'&&(allowed.has(raw)||/^HTTP_(?:[45][0-9]{2}|ERROR)$/.test(raw))?raw:'UNEXPECTED_RESPONSE';
    throw Error(stage+':'+reason);
  }
}
if(process.argv[1]&&import.meta.url===pathToFileURL(process.argv[1]).href){
  try{
    const mode=process.argv[2]??'first';
    if(process.argv.length>3)throw Error('CONFIG');
    await verifyFirstRuntime({accountId:process.env.CLOUDFLARE_ACCOUNT_ID,token:process.env.CLOUDFLARE_API_TOKEN,databaseId:process.env.COMMERCIAL_D1_ID,audience:process.env.COMMERCIAL_ADMIN_AUD,ownerEmail:process.env.COMMERCIAL_ADMIN_EMAIL},fetch,verifyMigration,mode);
    console.log(mode==='provisioned'?'PROVISIONED_SECRET_METADATA_OK_NO_WRITES':'FIRST_RUNTIME_REVIEW_OK_NO_WRITES');
  }catch(e){const diagnostic=e?.message;const safe=typeof diagnostic==='string'&&/^(?:CONFIG|D1_MIGRATION|DOMAIN_LIST|(?:ADMIN|CUSTOMER)_(?:DOMAIN|PREVIEW|SECRETS|BINDINGS)|COMMERCIAL_DATA(?:_0[1-9])?):(?:CONFIG|BOOTSTRAP_CONFIG|API|D1_IDENTITY|SCHEMA|LEDGER|FOREIGN_KEYS|QUERY|MIGRATION_SET|MIGRATION_OBJECTS|DOMAIN_LIST_SHAPE|DOMAIN_STATE|PREVIEW_STATE|EXISTING_SECRETS_STOP|SECRET_SET|BINDINGS|D1_BINDING|VARIABLE_STATE|TABLE_SET|DATA_QUERY_RESPONSE|EXISTING_COMMERCIAL_DATA_STOP|UNEXPECTED_RESPONSE|HTTP_(?:[45][0-9]{2}|ERROR))$/.test(diagnostic)?diagnostic:'UNKNOWN';console.error('FIRST_RUNTIME_REVIEW_STOP_NO_WRITES '+safe);process.exitCode=1;}
}

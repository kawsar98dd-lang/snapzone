import {writeFileSync} from 'node:fs';
import {fileURLToPath,pathToFileURL} from 'node:url';
import {verifyMigration} from './migration-verification.mjs';
const names=['nap-commercial-admin','nap-commercial-customer'];
export function bootstrapConfigs({databaseId,audience,ownerEmail}){
  if(!/^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/.test(databaseId??'')||databaseId==='00000000-0000-0000-0000-000000000000'||!/^[a-f0-9]{64}$/.test(audience??'')||typeof ownerEmail!=='string'||ownerEmail.length>254||!/^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,63}$/.test(ownerEmail))throw Error('BOOTSTRAP_CONFIG');
  const common=role=>({name:'nap-commercial-'+role,main:'src/'+role+'-worker.mjs',compatibility_date:'2026-12-10',workers_dev:false,preview_urls:false,d1_databases:[{binding:'COMMERCIAL_DB',database_name:'nap-commercial-apk',database_id:databaseId,migrations_dir:'migrations'}]});
  return {admin:{...common('admin'),vars:{ADMIN_ENABLED:'false',ADMIN_ORIGIN:'https://admin.tgautopost.eu.cc',ADMIN_AUD:audience,ADMIN_EMAIL:ownerEmail}},customer:{...common('customer'),vars:{CUSTOMER_ENABLED:'false',CUSTOMER_ORIGIN:'https://api.tgautopost.eu.cc'}}};
}
export async function verifyWorkerNames(input,mode,request=fetch){
  const {accountId,token}=input;
  if(!/^[a-f0-9]{32}$/.test(accountId??'')||typeof token!=='string'||!token||/\s/.test(token)||!['before','after'].includes(mode))throw Error('BOOTSTRAP_INPUT');
  const r=await request('https://api.cloudflare.com/client/v4/accounts/'+accountId+'/workers/scripts',{headers:{Authorization:'Bearer '+token},redirect:'error',signal:AbortSignal.timeout(15000)});
  if(!r.ok)throw Error('WORKER_LIST');const j=await r.json();
  if(j.success!==true||!Array.isArray(j.result)||j.result.some(x=>typeof x?.id!=='string')||(j.result_info&&(j.result_info.total_pages>1||j.result_info.total_count>j.result.length)))throw Error('WORKER_LIST');
  const found=names.filter(name=>j.result.some(x=>x.id===name));
  if(found.length!==(mode==='before'?0:2))throw Error('WORKER_NAME_STATE');
  return true;
}
if(process.argv[1]&&import.meta.url===pathToFileURL(process.argv[1]).href){
  try{
    const input={accountId:process.env.CLOUDFLARE_ACCOUNT_ID,databaseId:process.env.COMMERCIAL_D1_ID,token:process.env.CLOUDFLARE_API_TOKEN,audience:process.env.COMMERCIAL_ADMIN_AUD,ownerEmail:process.env.COMMERCIAL_ADMIN_EMAIL};
    if(process.argv.length!==3)throw Error('INPUT');
    const mode=process.argv[2];
    const configs=bootstrapConfigs(input);
    if(mode==='prepare'){
      await verifyMigration('after',input);await verifyWorkerNames(input,'before');
      for(const [role,config] of Object.entries(configs))writeFileSync(fileURLToPath(new URL('../wrangler.'+role+'.bootstrap.private.json',import.meta.url)),JSON.stringify(config,null,2)+'\n',{flag:'wx',mode:0o600});
    }else if(mode==='after'){await verifyWorkerNames(input,'after');await verifyMigration('after',input);}
    else throw Error('INPUT');
    console.log('DISABLED_WORKER_BOOTSTRAP_'+mode.toUpperCase()+'_OK');
  }catch{console.error('WORKER_BOOTSTRAP_FAILED_STOP_AND_REVIEW');process.exitCode=1;}
}

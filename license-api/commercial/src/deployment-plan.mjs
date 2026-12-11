import {validateDeploymentMetadata} from './deployment-preflight.mjs';
// Offline-only plan. Never enables endpoints, creates resources or writes secrets.
export async function createDisabledPlan(input){
  const extras=['databaseName','adminEmail','rateLimitNamespace'];
  if(!input||typeof input!=='object'||Array.isArray(input)||extras.some(k=>!Object.hasOwn(input,k)))throw Error('PLAN_FIELDS');
  const {databaseName,adminEmail,rateLimitNamespace,...metadata}=input;
  if(!(await validateDeploymentMetadata(metadata)).ok)throw Error('PLAN_METADATA');
  const permanent=databaseName==='nap-commercial-apk';
  if(!permanent&&(typeof databaseName!=='string'||!/^nap-commercial-test-[a-z0-9-]{1,32}$/.test(databaseName)))throw Error('DATABASE_NAME');
  if(permanent&&(metadata.adminOrigin!=='https://admin.tgautopost.eu.cc'||metadata.customerOrigin!=='https://api.tgautopost.eu.cc'))throw Error('PERMANENT_HOSTS');
  if(typeof adminEmail!=='string'||adminEmail.length>254||!/^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,63}$/.test(adminEmail))throw Error('OWNER_EMAIL');
  if(typeof rateLimitNamespace!=='string'||! /^[1-9][0-9]{0,8}$/.test(rateLimitNamespace))throw Error('RATE_LIMIT_NAMESPACE');
  const common=(role)=>({name:(permanent?"nap-commercial":databaseName)+"-"+role,main:"src/"+role+"-worker.mjs",compatibility_date:'2026-12-10',workers_dev:false,preview_urls:false,d1_databases:[{binding:'COMMERCIAL_DB',database_name:databaseName,database_id:metadata.databaseId,migrations_dir:'migrations'}]});
  return {admin:{...common('admin'),vars:{ADMIN_ENABLED:'false',ADMIN_ORIGIN:metadata.adminOrigin,ADMIN_AUD:metadata.accessAudience,ADMIN_EMAIL:adminEmail}},customer:{...common('customer'),vars:{CUSTOMER_ENABLED:'false',CUSTOMER_ORIGIN:metadata.customerOrigin,LEASE_KEY_ID:metadata.leaseKeyId},ratelimits:[{name:'CUSTOMER_RATE_LIMIT',namespace_id:rateLimitNamespace,simple:{limit:15,period:60}}]},android:{origin:metadata.customerOrigin,kid:metadata.leaseKeyId,publicSpki:metadata.leasePublicSpki,nativeLoginEnabled:false,ownedTextEnabled:false,ownedMediaEnabled:false}};
}

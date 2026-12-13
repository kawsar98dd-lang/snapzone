import {identityCommand,pruneIdentityReceipts} from './project-identity-core.mjs';
import {slotCommand,pruneProofReceipts} from './project-slot-core.mjs';
import {importGrantKey,importSigner,redeemGrant,renewLease,recoverBinding} from './project-license-core.mjs';
const headers={'Content-Type':'application/json; charset=utf-8','Cache-Control':'no-store, private','X-Content-Type-Options':'nosniff','Referrer-Policy':'no-referrer'};
const reply=(status,obj)=>new Response(JSON.stringify(obj),{status,headers});
async function body(req){
 if(req.headers.get('Content-Type')?.split(';')[0].trim().toLowerCase()!=='application/json'||req.headers.has('Content-Encoding')||!req.body)throw Error('body');
 const length=req.headers.get('Content-Length');if(length!==null&&(!/^\d+$/.test(length)||Number(length)>4096))throw Error('body');
 const reader=req.body.getReader(),bytes=new Uint8Array(4096);let n=0;
 try{while(true){const {value,done}=await reader.read();if(done)break;if(n+value.byteLength>4096){await reader.cancel();throw Error('body');}bytes.set(value,n);n+=value.byteLength;}return JSON.parse(new TextDecoder('utf-8',{fatal:true}).decode(bytes.subarray(0,n)));}finally{bytes.fill(0);reader.releaseLock();}
}
export default {
 async scheduled(controller,env){
  if(env.PROJECT_NONCE_CLEANUP_ENABLED!=='true'||env.PROJECT_LEGACY_ISOLATION!=='true'||!env.COMMERCIAL_DB)return;
  // Bounded trusted maintenance only. Never log individual receipts.
  await pruneProofReceipts(env.COMMERCIAL_DB);
  if(env.PROJECT_IDENTITY_READY==='true')await pruneIdentityReceipts(env.COMMERCIAL_DB);
 },
 async fetch(req,env){
 const u=new URL(req.url),limiter=env.CUSTOMER_RATE_LIMIT??env.PROJECT_RATE_LIMIT;
 if(env.PROJECT_LICENSE_ENABLED!=='true'||env.PROJECT_ACTIVATION_READY!=='true'||env.PROJECT_LEGACY_ISOLATION!=='true'||!env.COMMERCIAL_DB||typeof limiter?.limit!=='function')return reply(503,{error:'UNAVAILABLE'});
 try{const o=new URL(env.PROJECT_LICENSE_ORIGIN);if(o.protocol!=='https:'||o.origin!==env.PROJECT_LICENSE_ORIGIN||u.origin!==o.origin)return reply(403,{error:'DENIED'});}catch{return reply(503,{error:'UNAVAILABLE'});}
 if(req.method!=='POST'||u.search||!['/v2/activate','/v2/renew','/v2/recover','/v2/slots/allocate','/v2/slots/check','/v2/slots/release-request','/v2/slots/list','/v2/identity/bind','/v2/identity/check'].includes(u.pathname))return reply(404,{error:'NOT_FOUND'});
 if(req.headers.has('Origin')||req.headers.has('Cookie'))return reply(403,{error:'DENIED'});
 // Only direct Cloudflare requests; do not expose via untrusted forwarding Worker.
 const ip=req.headers.get('CF-Connecting-IP');if(!ip||ip.length>64||!/^[0-9a-fA-F:.]+$/.test(ip))return reply(403,{error:'DENIED'});
 try{if((await limiter.limit({key:'customer:'+ip}))?.success!==true)return reply(429,{error:'RATE_LIMIT'});}catch{return reply(503,{error:'UNAVAILABLE'});}
 let q;try{q=await body(req);}catch{return reply(400,{error:'INVALID_BODY'});}
 try{
  if(u.pathname.startsWith('/v2/identity/')){
   if(env.PROJECT_IDENTITY_READY!=='true')return reply(503,{error:'UNAVAILABLE'});
   return reply(200,await identityCommand(env.COMMERCIAL_DB,env.PROJECT_IDENTITY_HMAC_HEX,u.pathname.slice('/v2/identity/'.length),q));
  }
  if(u.pathname.startsWith('/v2/slots/'))return reply(200,await slotCommand(env.COMMERCIAL_DB,u.pathname.slice('/v2/slots/'.length),q));
  if(u.pathname==='/v2/activate'){const key=await importGrantKey(env.PROJECT_GRANT_HMAC_HEX);await importSigner(env.PROJECT_LEASE_SIGNER_PKCS8_B64URL);return reply(201,{binding:await redeemGrant(env.COMMERCIAL_DB,key,q)});}
  if(u.pathname==='/v2/recover')return reply(200,{binding:await recoverBinding(env.COMMERCIAL_DB,q)});
  const signer=await importSigner(env.PROJECT_LEASE_SIGNER_PKCS8_B64URL);
  return reply(200,{lease:await renewLease(env.COMMERCIAL_DB,signer,env.PROJECT_LEASE_KEY_ID,q)});
 }catch{return reply(403,{error:'DENIED_OR_UNCONFIRMED'});}
}};

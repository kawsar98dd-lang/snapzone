// Temporary first-runtime proof. Distinct from activation codes and lease payloads.
// No database access, secret export, arbitrary signing or unauthenticated signing.
import {encode64} from './lease-issuer.mjs';
export const PROOF_PATH='/v1/runtime-proof';
export const ADMIN_PROOF_PATH='/admin/v1/runtime-proof';
export const ADMIN_ORIGIN='https://admin.tgautopost.eu.cc';
export const CUSTOMER_ORIGIN='https://api.tgautopost.eu.cc';
export const KID='tgpo-70d1c2ac77d4d3895cb8412e';
export const SPKI='MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAE4TQJctnFhqghNMgOUxD0HDhUQxfRbOauQEtsZnZfwt7LkbfRVBVNax9FPVNY5zoW1DiN7n_dOXyygdpOYuSZpQ';
const enc=new TextEncoder();
const now=()=>Math.floor(Date.now()/1000);
function decode(s,n){
 if(typeof s!=='string'||!/^[A-Za-z0-9_-]+$/.test(s)||s.length>512)throw Error('PROOF');
 const standard=s.replace(/-/g,'+').replace(/_/g,'/');
 const b=Uint8Array.from(atob(standard+'='.repeat((4-standard.length%4)%4)),c=>c.charCodeAt(0));
 if(encode64(b)!==s||(n!==undefined&&b.length!==n))throw Error('PROOF');return b;
}
function exact(x,keys){return x&&typeof x==='object'&&!Array.isArray(x)&&Object.keys(x).length===keys.length&&keys.every(k=>Object.hasOwn(x,k));}
function message(kind,nonce,timestamp){
 return enc.encode('TGPOSTONE-RUNTIME-PROOF-V1\n'+kind+'\n'+CUSTOMER_ORIGIN+'\n'+KID+'\n'+timestamp+'\n'+nonce);
}
async function hmac(env){
 const s=env.ACTIVATION_HMAC_HEX;
 if(typeof s!=='string'||!/^[a-f0-9]{64}$/.test(s))throw Error('CONFIG');
 const b=Uint8Array.from(s.match(/../g),x=>parseInt(x,16));
 try{return await crypto.subtle.importKey('raw',b,{name:'HMAC',hash:'SHA-256'},false,['sign','verify']);}finally{b.fill(0);}
}
async function pub(spki){return crypto.subtle.importKey('spki',decode(spki),{name:'ECDSA',namedCurve:'P-256'},false,['verify']);}
async function verifySignature(nonce,timestamp,signature,spki=SPKI){
 return crypto.subtle.verify({name:'ECDSA',hash:'SHA-256'},await pub(spki),decode(signature,64),message('SIGNER',nonce,timestamp));
}
// Only a request with a valid HMAC can receive post-authentication diagnostic codes.
const customerCodes=new Set(['RATE_LIMIT_DENIED','RATE_LIMIT_UNAVAILABLE','SIGNER_IMPORT_FAILED','SIGNER_SIGN_FAILED','SIGNER_PUBLIC_MISMATCH','SIGNER_VERIFY_FAILED']);
const ownerCodes=new Set(['ADMIN_CONFIG','ADMIN_HMAC_FAILED','CUSTOMER_FETCH_FAILED','SERVICE_BINDING_MISSING','CUSTOMER_PROOF_DENIED','CUSTOMER_HTTP_400','CUSTOMER_HTTP_403','CUSTOMER_HTTP_404','CUSTOMER_HTTP_429','CUSTOMER_HTTP_500','CUSTOMER_HTTP_503','CUSTOMER_HTTP_530','CUSTOMER_RESPONSE_INVALID','PROOF_EXPIRED','ADMIN_SIGNATURE_INVALID','ADMIN_SIGNATURE_CHECK_FAILED',...customerCodes]);
class AuthenticatedProofError extends Error{}
export function authenticatedProofFailure(e){
 return e instanceof AuthenticatedProofError&&customerCodes.has(e.message)?e.message:null;
}
export function ownerProofFailure(e){return ownerCodes.has(e?.message)?e.message:'PROOF_CHECK_FAILED';}
// spki override is used only by isolated regression tests; Worker routes never supply it.
export async function answerRuntimeProof(env,input,clock=now,spki=SPKI){
 if(env.CUSTOMER_ENABLED!=='false'||env.CUSTOMER_ORIGIN!==CUSTOMER_ORIGIN||env.LEASE_KEY_ID!==KID)throw Error('PROOF');
 if(!exact(input,['nonce','timestamp','mac'])||!Number.isSafeInteger(input.timestamp)||Math.abs(clock()-input.timestamp)>30)throw Error('PROOF');
 decode(input.nonce,32);const mac=decode(input.mac,32);
 if(!await crypto.subtle.verify('HMAC',await hmac(env),mac,message('REQUEST',input.nonce,input.timestamp)))throw Error('PROOF');
 let rate;
 try{rate=await env.CUSTOMER_RATE_LIMIT.limit({key:'owner-runtime-proof'});}
 catch{throw new AuthenticatedProofError('RATE_LIMIT_UNAVAILABLE');}
 if(rate?.success!==true)throw new AuthenticatedProofError('RATE_LIMIT_DENIED');
 let bytes,key,signature;
 try{
  try{bytes=decode(env.LEASE_SIGNER_PKCS8_B64URL);key=await crypto.subtle.importKey('pkcs8',bytes,{name:'ECDSA',namedCurve:'P-256'},false,['sign']);}
  catch{throw new AuthenticatedProofError('SIGNER_IMPORT_FAILED');}
  try{signature=encode64(await crypto.subtle.sign({name:'ECDSA',hash:'SHA-256'},key,message('SIGNER',input.nonce,input.timestamp)));}
  catch{throw new AuthenticatedProofError('SIGNER_SIGN_FAILED');}
  let valid;
  try{valid=await verifySignature(input.nonce,input.timestamp,signature,spki);}
  catch{throw new AuthenticatedProofError('SIGNER_VERIFY_FAILED');}
  if(!valid)throw new AuthenticatedProofError('SIGNER_PUBLIC_MISMATCH');
  return {signature};
 }finally{bytes?.fill(0);}
}
export async function verifyRuntimeFromAdmin(env,request=fetch,clock=now,spki=SPKI){
 if(env.ADMIN_ENABLED!=='false'||env.ADMIN_ORIGIN!==ADMIN_ORIGIN)throw Error('ADMIN_CONFIG');
 const nonce=encode64(crypto.getRandomValues(new Uint8Array(32))),timestamp=clock();
 let mac;
 try{mac=encode64(await crypto.subtle.sign('HMAC',await hmac(env),message('REQUEST',nonce,timestamp)));}
 catch{throw Error('ADMIN_HMAC_FAILED');}
 let res;
 try{res=await request(CUSTOMER_ORIGIN+PROOF_PATH,{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({nonce,timestamp,mac}),redirect:'manual'});}
 catch{throw Error('CUSTOMER_FETCH_FAILED');}
 if(Math.abs(clock()-timestamp)>30)throw Error('PROOF_EXPIRED');
 let body;
 if(res.status===403||res.status===503||res.ok){
  try{body=await res.json();}catch{if(res.ok)throw Error('CUSTOMER_RESPONSE_INVALID');}
 }
 if(!res.ok){
  if(res.status===503&&exact(body,['error'])&&customerCodes.has(body.error))throw Error(body.error);
  if(res.status===403&&body?.error==='PROOF_DENIED')throw Error('CUSTOMER_PROOF_DENIED');
  throw Error(ownerCodes.has('CUSTOMER_HTTP_'+res.status)?'CUSTOMER_HTTP_'+res.status:'CUSTOMER_RESPONSE_INVALID');
 }
 if(!exact(body,['signature']))throw Error('CUSTOMER_RESPONSE_INVALID');
 let valid;
 try{valid=await verifySignature(nonce,timestamp,body.signature,spki);}
 catch{throw Error('ADMIN_SIGNATURE_CHECK_FAILED');}
 if(!valid)throw Error('ADMIN_SIGNATURE_INVALID');
 return {runtimeVerified:true,sharedActivationHmac:true,licenseSigner:true,rateLimitBinding:true,customerActivation:false,adminActivation:false,keyId:KID};
}

 // Production transport is a fixed HTTP service binding, never public fetch or a user-provided URL.
export async function verifyRuntimeViaBinding(env){
 if(typeof env.CUSTOMER_PROOF_SERVICE?.fetch!=='function')throw Error('SERVICE_BINDING_MISSING');
 return verifyRuntimeFromAdmin(env,(url,options)=>{
  if(url!==CUSTOMER_ORIGIN+PROOF_PATH)throw Error('PROOF');
  return env.CUSTOMER_PROOF_SERVICE.fetch(new Request(url,options));
 });
}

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
 const b=Uint8Array.from(atob(s.replace(/-/g,'+').replace(/_/g,'/')),c=>c.charCodeAt(0));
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
async function pub(){return crypto.subtle.importKey('spki',decode(SPKI),{name:'ECDSA',namedCurve:'P-256'},false,['verify']);}
async function verifySignature(nonce,timestamp,signature){
 return crypto.subtle.verify({name:'ECDSA',hash:'SHA-256'},await pub(),decode(signature,64),message('SIGNER',nonce,timestamp));
}
export async function answerRuntimeProof(env,input,clock=now){
 if(env.CUSTOMER_ENABLED!=='false'||env.CUSTOMER_ORIGIN!==CUSTOMER_ORIGIN||env.LEASE_KEY_ID!==KID||typeof env.CUSTOMER_RATE_LIMIT?.limit!=='function')throw Error('PROOF');
 if(!exact(input,['nonce','timestamp','mac'])||!Number.isSafeInteger(input.timestamp)||Math.abs(clock()-input.timestamp)>30)throw Error('PROOF');
 decode(input.nonce,32);const mac=decode(input.mac,32);
 if(!await crypto.subtle.verify('HMAC',await hmac(env),mac,message('REQUEST',input.nonce,input.timestamp)))throw Error('PROOF');
 // Rate-limit after authenticating; unauthenticated callers cannot consume the proof quota.
 if((await env.CUSTOMER_RATE_LIMIT.limit({key:'owner-runtime-proof'}))?.success!==true)throw Error('PROOF');
 const bytes=decode(env.LEASE_SIGNER_PKCS8_B64URL);
 try{
  const key=await crypto.subtle.importKey('pkcs8',bytes,{name:'ECDSA',namedCurve:'P-256'},false,['sign']);
  const signature=encode64(await crypto.subtle.sign({name:'ECDSA',hash:'SHA-256'},key,message('SIGNER',input.nonce,input.timestamp)));
  if(!await verifySignature(input.nonce,input.timestamp,signature))throw Error('PROOF');
  return {signature};
 }finally{bytes.fill(0);}
}
export async function verifyRuntimeFromAdmin(env,request=fetch,clock=now){
 if(env.ADMIN_ENABLED!=='false'||env.ADMIN_ORIGIN!==ADMIN_ORIGIN)throw Error('PROOF');
 const nonce=encode64(crypto.getRandomValues(new Uint8Array(32))),timestamp=clock();
 const mac=encode64(await crypto.subtle.sign('HMAC',await hmac(env),message('REQUEST',nonce,timestamp)));
 const res=await request(CUSTOMER_ORIGIN+PROOF_PATH,{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({nonce,timestamp,mac}),redirect:'error',signal:AbortSignal.timeout(10000)});
 if(!res.ok||Math.abs(clock()-timestamp)>30)throw Error('PROOF');
 const body=await res.json();
 if(!exact(body,['signature'])||!await verifySignature(nonce,timestamp,body.signature))throw Error('PROOF');
 return {runtimeVerified:true,sharedActivationHmac:true,licenseSigner:true,rateLimitBinding:true,customerActivation:false,adminActivation:false,keyId:KID};
}

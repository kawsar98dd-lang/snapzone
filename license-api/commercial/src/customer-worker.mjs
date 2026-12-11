// Separate direct HTTPS Worker, same commercial D1; never exposes admin endpoints.
// Disabled unless explicitly configured. Cloudflare rate limiting is approximate;
// atomic grant and nonce receipts remain authoritative.
import {PROOF_PATH,answerRuntimeProof,authenticatedProofFailure} from './runtime-proof.mjs';
import {redeemActivation} from "./activation.mjs";
import {recoverBinding} from "./device-recovery.mjs";
import {issueLease,encode64} from "./lease-issuer.mjs";
const MAX_BODY=4096;
const headers={"Content-Type":"application/json; charset=utf-8","Cache-Control":"no-store, private",
  "X-Content-Type-Options":"nosniff","Referrer-Policy":"no-referrer",
  "Content-Security-Policy":"default-src 'none'; frame-ancestors 'none'","X-Frame-Options":"DENY"};
function reply(status,body,extra={}){return new Response(JSON.stringify(body),{status,headers:{...headers,...extra}});}
const reject=(status,code,extra)=>reply(status,{error:code},extra);
function configured(env){
  if(env.CUSTOMER_ENABLED!=="true"||!env.COMMERCIAL_DB||
     typeof env.CUSTOMER_ORIGIN!=="string"||typeof env.CUSTOMER_RATE_LIMIT?.limit!=="function")return false;
  try{const url=new URL(env.CUSTOMER_ORIGIN);return url.protocol==="https:"&&url.origin===env.CUSTOMER_ORIGIN;}
  catch{return false;}
}
async function readBody(request){
  if(request.headers.get("Content-Type")?.split(";")[0].trim().toLowerCase()!=="application/json"||
     request.headers.has("Content-Encoding"))throw Error("BODY");
  const length=request.headers.get("Content-Length");
  if(length!==null&&(!/^\d+$/.test(length)||Number(length)>MAX_BODY))throw Error("BODY");
  if(!request.body)throw Error("BODY");
  const reader=request.body.getReader(),data=new Uint8Array(MAX_BODY);
  let offset=0;
  try{
    while(true){
      const {value,done}=await reader.read();
      if(done)break;
      if(offset+value.byteLength>MAX_BODY){await reader.cancel();throw Error("BODY");}
      data.set(value,offset);offset+=value.byteLength;
    }
    return JSON.parse(new TextDecoder("utf-8",{fatal:true}).decode(data.subarray(0,offset)));
  }finally{data.fill(0);reader.releaseLock();}
}
async function activationKey(env){
  const text=env.ACTIVATION_HMAC_HEX;
  if(typeof text!=="string"||!/^[a-f0-9]{64}$/.test(text))throw Error("CONFIG");
  const bytes=Uint8Array.from(text.match(/../g),x=>parseInt(x,16));
  try{return await crypto.subtle.importKey("raw",bytes,{name:"HMAC",hash:"SHA-256"},false,["sign"]);}
  finally{bytes.fill(0);}
}
async function signer(env){
  const kid=env.LEASE_KEY_ID,encoded=env.LEASE_SIGNER_PKCS8_B64URL;
  if(typeof kid!=="string"||!/^[A-Za-z0-9_-]{1,32}$/.test(kid)||
     typeof encoded!=="string"||encoded.length>1024||!/^[A-Za-z0-9_-]+$/.test(encoded))throw Error("CONFIG");
  const bytes=Uint8Array.from(atob(encoded.replace(/-/g,"+").replace(/_/g,"/")),c=>c.charCodeAt(0));
  try{
    if(encode64(bytes)!==encoded)throw Error("CONFIG");
    const key=await crypto.subtle.importKey("pkcs8",bytes,{name:"ECDSA",namedCurve:"P-256"},false,["sign"]);
    return {kid,key};
  }finally{bytes.fill(0);}
}
export default {
  async fetch(request,env){
    const url=new URL(request.url);
    if(env.CUSTOMER_ENABLED==="false"&&url.pathname===PROOF_PATH&&request.method==="POST"&&!url.search){
      if(url.origin!==env.CUSTOMER_ORIGIN||request.headers.has("Origin")||request.headers.has("Cookie"))return reject(403,"REQUEST_DENIED");
      try{return reply(200,await answerRuntimeProof(env,await readBody(request)));}catch(e){const reason=authenticatedProofFailure(e);return reason?reject(503,reason):reject(403,"PROOF_DENIED");}
    }
    if(!configured(env))return reject(503,"CUSTOMER_UNAVAILABLE");
    if(url.origin!==env.CUSTOMER_ORIGIN)return reject(403,"REQUEST_DENIED");
    const path=url.pathname;
    if(request.method!=="POST"||url.search||!["/v1/activate","/v1/renew","/v1/recover"].includes(path))
      return reject(404,"NOT_FOUND");
    // No browser CORS or cookie auth. Clients use signed device proof.
    // CF-Connecting-IP only trusted for a direct Cloudflare deployment; no service bindings.
    if(request.headers.has("Origin")||request.headers.has("Cookie"))return reject(403,"REQUEST_DENIED");
    const ip=request.headers.get("CF-Connecting-IP");
    if(typeof ip!=="string"||ip.length>64||!/^[0-9a-fA-F:.]+$/.test(ip))return reject(403,"REQUEST_DENIED");
    try{
      const result=await env.CUSTOMER_RATE_LIMIT.limit({key:"customer:"+ip});
      if(result?.success!==true)return reject(429,"RATE_LIMIT",{"Retry-After":"60"});
    }catch{return reject(503,"CUSTOMER_UNAVAILABLE");}
    let input;
    try{input=await readBody(request);}catch{return reject(400,"INVALID_BODY");}
    if(path==="/v1/activate"){
      let key;
      try{key=await activationKey(env);await signer(env);}catch{return reject(503,"CUSTOMER_UNAVAILABLE");}
      // Enrollment returns binding only; a fresh separate proof is needed for renewal.
      try{return reply(201,{binding:await redeemActivation(env.COMMERCIAL_DB,key,input)});}
      catch{return reject(403,"ACTIVATION_DENIED_OR_UNCONFIRMED");}
    }
    if(path==="/v1/recover"){
      try{return reply(200,{binding:await recoverBinding(env.COMMERCIAL_DB,input)});}
      catch{return reject(403,"RECOVERY_DENIED_OR_UNCONFIRMED");}
    }
    let signing;
    try{signing=await signer(env);}catch{return reject(503,"CUSTOMER_UNAVAILABLE");}
    try{return reply(200,{lease:await issueLease(env.COMMERCIAL_DB,signing.key,signing.kid,input)});}
    catch{return reject(403,"LEASE_DENIED_OR_UNCONFIRMED");}
  }
};

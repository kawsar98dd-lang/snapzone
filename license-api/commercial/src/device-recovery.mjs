// Read-only recovery of an already enrolled active device, never creates or rebinds a device.
import {encode64} from "./lease-issuer.mjs";
const uuid=/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const fields=["device","nonce","timestamp","spki","signature"];
const deny=()=>new Error("RECOVERY_DENIED");
const positive=n=>Number.isSafeInteger(n)&&n>0;
const enc=new TextEncoder();
function decode(s,max,exact){
  if(typeof s!=="string"||s.length>Math.ceil(max*4/3)||!/^[A-Za-z0-9_-]+$/.test(s))throw deny();
  const bytes=Uint8Array.from(atob(s.replace(/-/g,"+").replace(/_/g,"/")),c=>c.charCodeAt(0));
  if(bytes.length>max||(exact!==undefined&&bytes.length!==exact)||encode64(bytes)!==s)throw deny();
  return bytes;
}
export function recoveryProofBytes(q,fingerprint){
  return enc.encode(["NAP1-DEVICE-RECOVER","native-autoposter-license",q.device,fingerprint,q.nonce,String(q.timestamp)].join("\n"));
}
export async function recoverBinding(db,input,clock=()=>Math.floor(Date.now()/1000)){
  try{
    if(!input||typeof input!=="object"||Array.isArray(input)||Object.keys(input).length!==fields.length||fields.some(k=>!Object.hasOwn(input,k)))throw deny();
    const q={...input},fresh=n=>positive(n)&&positive(q.timestamp)&&Math.abs(n-q.timestamp)<=60;
    if(typeof q.device!=="string"||!uuid.test(q.device)||!fresh(clock()))throw deny();
    decode(q.nonce,32,32);
    const spki=decode(q.spki,256),sig=decode(q.signature,64,64);
    const fp=Array.from(new Uint8Array(await crypto.subtle.digest("SHA-256",spki)),b=>b.toString(16).padStart(2,"0")).join("");
    const pub=await crypto.subtle.importKey("spki",spki,{name:"ECDSA",namedCurve:"P-256"},false,["verify"]);
    if(!await crypto.subtle.verify({name:"ECDSA",hash:"SHA-256"},pub,sig,recoveryProofBytes(q,fp)))throw deny();
    const now=clock();if(!fresh(now))throw deny();
    const row=await db.prepare("SELECT d.customer_id,d.license_id,d.device_id,d.key_fingerprint FROM commercial_devices d JOIN commercial_licenses l ON l.customer_id=d.customer_id AND l.license_id=d.license_id JOIN commercial_customers c ON c.customer_id=d.customer_id WHERE d.key_fingerprint=? AND d.device_id=? AND d.revoked_at IS NULL AND c.status='active' AND l.status='active' AND l.expires_at>?").bind(fp,q.device,now).first();
    if(!row||row.key_fingerprint!==fp||row.device_id!==q.device||!uuid.test(row.customer_id)||!uuid.test(row.license_id))throw deny();
    return {customer:row.customer_id,license:row.license_id,device:row.device_id,fingerprint:fp};
  }catch{throw deny();}
}

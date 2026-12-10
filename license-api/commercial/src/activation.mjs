// Internal service functions only; NOT authenticated public/admin HTTP endpoints.
// Caller must enforce owner authorization for grant creation. No production keys.
import {encode64} from "./lease-issuer.mjs";
const enc=new TextEncoder();
const uuid=/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const deny=()=>new Error("ACTIVATION_DENIED");
const positive=n=>Number.isSafeInteger(n)&&n>0;
const nowSeconds=()=>Math.floor(Date.now()/1000);
const hex=b=>Array.from(new Uint8Array(b),v=>v.toString(16).padStart(2,"0")).join("");
function decode(s,max,exact) {
  if(typeof s!=="string"||s.length>Math.ceil(max*4/3)||!/^[A-Za-z0-9_-]+$/.test(s))throw deny();
  const b=Uint8Array.from(atob(s.replace(/-/g,"+").replace(/_/g,"/")),c=>c.charCodeAt(0));
  if(b.length>max||(exact!==undefined&&b.length!==exact)||encode64(b)!==s)throw deny();
  return b;
}
function validateCode(code) {
  if(typeof code!=="string"||!code.startsWith("NAP-A1."))throw deny();
  decode(code.slice(7),32,32);
}
async function digestCode(key,code) {
  validateCode(code);
  if(key?.type!=="secret"||key.algorithm?.name!=="HMAC"||key.algorithm.hash?.name!=="SHA-256"||
     key.algorithm.length<256||key.extractable||!key.usages.includes("sign"))throw deny();
  return hex(await crypto.subtle.sign("HMAC",key,enc.encode(code)));
}
export function activationProofBytes(q,fingerprint,codeHash) {
  return enc.encode(["NAP1-DEVICE-ACTIVATE","native-autoposter-license",q.device,fingerprint,codeHash,
    q.nonce,String(q.timestamp)].join("\n"));
}
export const GRANT_SQL=`
INSERT INTO commercial_activation_grants(code_digest,customer_id,license_id,entitlement_revision,created_at,expires_at,event_id)
SELECT ?1,l.customer_id,l.license_id,l.revision,?2,min(l.expires_at,?2+900),?5
FROM commercial_licenses l JOIN commercial_customers c ON c.customer_id=l.customer_id
WHERE l.customer_id=?3 AND l.license_id=?4 AND l.status='active' AND c.status='active' AND l.expires_at>?2
AND NOT EXISTS(SELECT 1 FROM commercial_devices d WHERE d.customer_id=l.customer_id AND d.license_id=l.license_id AND d.revoked_at IS NULL)
RETURNING customer_id,license_id,expires_at
`;
// Only a trusted admin service may call this function. Never log or store returned code.
export async function createActivationGrant(db,hmac,customer,license,clock=nowSeconds) {
  try {
    if(typeof customer!=="string"||typeof license!=="string"||!uuid.test(customer)||!uuid.test(license))throw deny();
    const code="NAP-A1."+encode64(crypto.getRandomValues(new Uint8Array(32)));
    const digest=await digestCode(hmac,code),now=clock();
    if(!positive(now))throw deny();
    const row=await db.prepare(GRANT_SQL).bind(digest,now,customer,license,crypto.randomUUID()).first();
    if(!row||row.customer_id!==customer||row.license_id!==license||!positive(row.expires_at)||row.expires_at<=now||row.expires_at-now>900)throw deny();
    return {code,expiresAt:row.expires_at};
  }catch{throw deny();}
}
export const REDEEM_SQL=`
INSERT INTO commercial_activation_redemptions(code_digest,customer_id,license_id,device_id,fingerprint,redeemed_at,enrollment_event,redemption_event)
SELECT g.code_digest,g.customer_id,g.license_id,?2,?3,?4,?5,?6
FROM commercial_activation_grants g WHERE g.code_digest=?1
RETURNING customer_id,license_id,device_id,fingerprint
`;
export async function redeemActivation(db,hmac,input,clock=nowSeconds) {
  try {
    const fields=["code","device","nonce","timestamp","spki","signature"];
    if(!input||typeof input!=="object"||Array.isArray(input)||Object.keys(input).length!==fields.length||
       fields.some(k=>!Object.hasOwn(input,k)))throw deny();
    const q={...input};
    const fresh=now=>positive(now)&&positive(q.timestamp)&&Math.abs(now-q.timestamp)<=60;
    if(typeof q.device!=="string"||!uuid.test(q.device)||!fresh(clock()))throw deny();
    validateCode(q.code);decode(q.nonce,32,32);
    const spki=decode(q.spki,256),sig=decode(q.signature,64,64);
    const fingerprint=hex(await crypto.subtle.digest("SHA-256",spki));
    const codeHash=hex(await crypto.subtle.digest("SHA-256",enc.encode(q.code)));
    const pub=await crypto.subtle.importKey("spki",spki,{name:"ECDSA",namedCurve:"P-256"},false,["verify"]);
    if(!await crypto.subtle.verify({name:"ECDSA",hash:"SHA-256"},pub,sig,activationProofBytes(q,fingerprint,codeHash)))throw deny();
    const digest=await digestCode(hmac,q.code),now=clock();
    if(!fresh(now))throw deny();
    const row=await db.prepare(REDEEM_SQL).bind(digest,q.device,fingerprint,now,crypto.randomUUID(),crypto.randomUUID()).first();
    if(!row||row.device_id!==q.device||row.fingerprint!==fingerprint||!uuid.test(row.customer_id)||!uuid.test(row.license_id))throw deny();
    return {customer:row.customer_id,license:row.license_id,device:row.device_id,fingerprint};
  }catch{throw deny();}
}

// Internal Workers-compatible core. Not an HTTP route; no production key or deployment.
const encoder = new TextEncoder();
const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const kidPattern = /^[A-Za-z0-9_-]{1,32}$/;
const fields = ["customer","license","device","nonce","timestamp","spki","signature"];
const denied = () => new Error("LEASE_DENIED");
const positive = n => Number.isSafeInteger(n) && n > 0;
export const encode64 = b => btoa(String.fromCharCode(...new Uint8Array(b))).replace(/\+/g,"-").replace(/\//g,"_").replace(/=+$/,"");
function decode64(s,max,exact) {
  if(typeof s!=="string" || s.length>Math.ceil(max*4/3) || !/^[A-Za-z0-9_-]+$/.test(s)) throw denied();
  const bytes=Uint8Array.from(atob(s.replace(/-/g,"+").replace(/_/g,"/")),c=>c.charCodeAt(0));
  if(bytes.length>max || (exact!==undefined && bytes.length!==exact) || encode64(bytes)!==s)throw denied();
  return bytes;
}
function parseRequest(input) {
  if(!input || typeof input!=="object" || Array.isArray(input) ||
     Object.keys(input).length!==fields.length || fields.some(k=>!Object.hasOwn(input,k))) throw denied();
  const q={...input};
  if(![q.customer,q.license,q.device].every(v=>typeof v==="string" && uuid.test(v)) || !positive(q.timestamp))throw denied();
  decode64(q.nonce,32,32);
  decode64(q.spki,256);
  decode64(q.signature,64,64);
  return q;
}
function fresh(timestamp,now) {
  return positive(now) && Math.abs(now-timestamp)<=60;
}
export function proofBytes(q,fingerprint) {
  return encoder.encode(["NAP1-DEVICE-RENEW","native-autoposter-license",q.customer,q.license,q.device,
    fingerprint,q.nonce,String(q.timestamp)].join("\n"));
}
export async function verifyDeviceProof(input,now) {
  const q=parseRequest(input);
  if(!fresh(q.timestamp,now))throw denied();
  const spki=decode64(q.spki,256);
  const digest=new Uint8Array(await crypto.subtle.digest("SHA-256",spki));
  const fingerprint=Array.from(digest,b=>b.toString(16).padStart(2,"0")).join("");
  const publicKey=await crypto.subtle.importKey("spki",spki,{name:"ECDSA",namedCurve:"P-256"},false,["verify"]);
  if(!await crypto.subtle.verify({name:"ECDSA",hash:"SHA-256"},publicKey,decode64(q.signature,64,64),proofBytes(q,fingerprint)))throw denied();
  return {...q,fingerprint};
}
// One atomic SQL statement: derive entitlement from registered device, never from request.
// Unique nonce receipt means replay cannot sign twice; failed signing consumes the nonce.
export const ISSUE_SQL = `
INSERT INTO commercial_lease_issuances
(customer_id,license_id,device_id,nonce,fingerprint,account_limit,feature_mask,entitlement_revision,issued_at,expires_at)
SELECT d.customer_id,d.license_id,d.device_id,?1,d.key_fingerprint,l.account_limit,l.feature_mask,l.revision,?2,
       min(l.expires_at,?2+86400)
FROM commercial_devices d
JOIN commercial_licenses l ON l.customer_id=d.customer_id AND l.license_id=d.license_id
JOIN commercial_customers c ON c.customer_id=d.customer_id
WHERE d.customer_id=?3 AND d.license_id=?4 AND d.device_id=?5 AND d.key_fingerprint=?6
  AND d.revoked_at IS NULL AND c.status='active' AND l.status='active' AND l.expires_at>?2
ON CONFLICT(customer_id,license_id,device_id,nonce) DO NOTHING
RETURNING revision,customer_id,license_id,device_id,nonce,fingerprint,account_limit,feature_mask,issued_at,expires_at
`;
export async function issueLease(db,signer,kid,input,clock=()=>Math.floor(Date.now()/1000)) {
  try {
    if(typeof kid!=="string" || !kidPattern.test(kid) || signer?.type!=="private" ||
       signer.algorithm?.name!=="ECDSA" || signer.algorithm?.namedCurve!=="P-256" ||
       !signer.usages.includes("sign") || signer.extractable)throw denied();
    const q=await verifyDeviceProof(input,clock());
    const now=clock();
    if(!fresh(q.timestamp,now))throw denied();
    const row=await db.prepare(ISSUE_SQL).bind(q.nonce,now,q.customer,q.license,q.device,q.fingerprint).first();
    if(!row || row.customer_id!==q.customer || row.license_id!==q.license || row.device_id!==q.device ||
       row.fingerprint!==q.fingerprint || row.nonce!==q.nonce || row.issued_at!==now ||
       !positive(row.revision) || ![5,10,15,20,30].includes(row.account_limit) ||
       !Number.isInteger(row.feature_mask) || row.feature_mask<0 || row.feature_mask>31 ||
       !positive(row.expires_at) || row.expires_at<=now || row.expires_at-now>86400)throw denied();
    const payload=encoder.encode(["NAP1","native-autoposter-license","native-autoposter-android",kid,
       row.customer_id,row.license_id,row.device_id,row.fingerprint,row.nonce,String(row.revision),
       String(row.account_limit),String(row.feature_mask),"1",String(row.issued_at),String(row.expires_at)].join("\n"));
    const signature=await crypto.subtle.sign({name:"ECDSA",hash:"SHA-256"},signer,payload);
    if(signature.byteLength!==64)throw denied();
    return ["NAP1",kid,encode64(payload),encode64(signature)].join(".");
  } catch { throw denied(); }
}

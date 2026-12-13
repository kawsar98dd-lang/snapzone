import {encode64} from '../src/lease-issuer.mjs';
const enc=new TextEncoder(),uuid=/^[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}$/,pid=/^[a-z0-9_-]{1,64}$/;
const deny=()=>Error('PROJECT_LICENSE_DENIED');
const id=x=>typeof x==='string'&&uuid.test(x), project=x=>typeof x==='string'&&pid.test(x);
const positive=x=>Number.isSafeInteger(x)&&x>0;
const clock=()=>Math.floor(Date.now()/1000);
const exact=(o,keys)=>o&&typeof o==='object'&&!Array.isArray(o)&&Object.keys(o).length===keys.length&&keys.every(k=>Object.hasOwn(o,k));
const hex=b=>Array.from(new Uint8Array(b),x=>x.toString(16).padStart(2,'0')).join('');
function decode(s,max,n){if(typeof s!=='string'||s.length>Math.ceil(max*4/3)||!/^[A-Za-z0-9_-]+$/.test(s))throw deny();const b=Uint8Array.from(atob(s.replace(/-/g,'+').replace(/_/g,'/')),c=>c.charCodeAt(0));if(b.length>max||(n!==undefined&&b.length!==n)||encode64(b)!==s)throw deny();return b;}
function codeValid(code){if(typeof code!=='string'||!code.startsWith('TGP-A2.'))throw deny();decode(code.slice(7),32,32);}
export async function importGrantKey(s){if(typeof s!=='string'||!/^[a-f0-9]{64}$/.test(s))throw deny();const b=Uint8Array.from(s.match(/../g),x=>parseInt(x,16));try{return await crypto.subtle.importKey('raw',b,{name:'HMAC',hash:'SHA-256'},false,['sign']);}finally{b.fill(0);}}
export async function importSigner(s){const b=decode(s,256);try{return await crypto.subtle.importKey('pkcs8',b,{name:'ECDSA',namedCurve:'P-256'},false,['sign']);}finally{b.fill(0);}}
async function digest(key,p,code){codeValid(code);if(!project(p)||key?.type!=='secret'||key.extractable||key.algorithm?.name!=='HMAC'||key.algorithm.hash?.name!=='SHA-256'||key.algorithm.length<256||!key.usages.includes('sign'))throw deny();return hex(await crypto.subtle.sign('HMAC',key,enc.encode(['TGP-A2',p,code].join('\n'))));}
export function proofBytes(purpose,q,fingerprint,codeHash=''){return enc.encode(['TGP2-DEVICE-'+purpose.toUpperCase(),'tgpostone-license','tgpostone-android',q.project,q.device,fingerprint,q.nonce,String(q.timestamp),codeHash].join('\n'));}
export async function verifyProof(purpose,input,now=clock()){
 const activate=purpose==='activate',identity=['identity-bind','identity-check'].includes(purpose),slot=identity||['slot-allocate','slot-check','slot-release-request','slot-list'].includes(purpose);if(!['activate','renew','recover'].includes(purpose)&&!slot||!exact(input,['project','device','nonce','timestamp','spki','signature',...(activate?['code']:[]),...(slot?['slot']:[]),...(identity?['identity']:[])])||!project(input.project)||!id(input.device)||!positive(now)||!positive(input.timestamp)||Math.abs(now-input.timestamp)>60)throw deny();
 const q={...input};if(identity&&(typeof q.identity!=='string'||!/^[1-9][0-9]{0,18}$/.test(q.identity)||BigInt(q.identity)>9223372036854775807n))throw deny();if(slot&&(purpose==='slot-list'?q.slot!=='-':!id(q.slot)))throw deny();decode(q.nonce,32,32);const spki=decode(q.spki,256),sig=decode(q.signature,64,64);
 const fingerprint=hex(await crypto.subtle.digest('SHA-256',spki));let codeHash=identity?q.slot+'\n'+q.identity:slot?q.slot:'';
 if(activate){codeValid(q.code);codeHash=hex(await crypto.subtle.digest('SHA-256',enc.encode(q.code)));}
 const pub=await crypto.subtle.importKey('spki',spki,{name:'ECDSA',namedCurve:'P-256'},false,['verify']);
 if(!await crypto.subtle.verify({name:'ECDSA',hash:'SHA-256'},pub,sig,proofBytes(purpose,q,fingerprint,codeHash)))throw deny();
 return {...q,fingerprint};
}
// Only owner-authenticated caller may issue/revoke.
export async function issueGrant(db,key,p,input,now=clock()){
 if(!project(p)||!exact(input,['customer','license'])||!id(input.customer)||!id(input.license)||!positive(now))throw deny();
 const code='TGP-A2.'+encode64(crypto.getRandomValues(new Uint8Array(32))),reference=crypto.randomUUID();
 const hash=await digest(key,p,code);
 const row=await db.prepare("INSERT INTO commercial_v2_grants(reference_id,project_id,customer_id,license_id,digest,revision,issued_at,expires_at) SELECT ?,q.project_id,q.customer_id,q.license_id,?,q.revision,?,min(q.expires_at,?+900) FROM commercial_project_customer_summary q WHERE q.project_id=? AND q.customer_id=? AND q.license_id=? AND q.license_state='active' AND q.expires_at>? RETURNING reference_id,expires_at").bind(reference,hash,now,now,p,input.customer,input.license,now).first();
 if(row?.reference_id!==reference||!positive(row.expires_at)||row.expires_at<=now||row.expires_at-now>900)throw deny();
 return {reference,code,expiresAt:row.expires_at};
}
export async function revokeGrant(db,p,input,now=clock()){
 if(!project(p)||!exact(input,['reference'])||!id(input.reference)||!positive(now))throw deny();
 const row=await db.prepare('UPDATE commercial_project_activation_tracking SET revoked_at=? WHERE project_id=? AND reference_id=? AND redeemed_at IS NULL AND revoked_at IS NULL RETURNING reference_id').bind(now,p,input.reference).first();
 if(row?.reference_id!==input.reference)throw deny();return {reference:row.reference_id,revoked:true};
}
export async function redeemGrant(db,key,input,nowClock=clock){
 const q=await verifyProof('activate',input,nowClock()),hash=await digest(key,q.project,q.code),now=nowClock();
 if(!positive(now)||Math.abs(now-q.timestamp)>60)throw deny();
 const row=await db.prepare('INSERT INTO commercial_v2_redemptions(reference_id,project_id,customer_id,license_id,device_id,fingerprint,redeemed_at,enroll_event,redeem_event) SELECT g.reference_id,g.project_id,g.customer_id,g.license_id,?,?,?,?,? FROM commercial_v2_grants g WHERE g.project_id=? AND g.digest=? RETURNING project_id,customer_id,license_id,device_id,fingerprint').bind(q.device,q.fingerprint,now,crypto.randomUUID(),crypto.randomUUID(),q.project,hash).first();
 if(row?.project_id!==q.project||row.device_id!==q.device||row.fingerprint!==q.fingerprint||!id(row.customer_id)||!id(row.license_id))throw deny();
 return {project:q.project,customer:row.customer_id,license:row.license_id,device:q.device,fingerprint:q.fingerprint};
}
export async function proveBinding(db,purpose,input,nowClock=clock){
 if(!['renew','recover'].includes(purpose))throw deny();
 const q=await verifyProof(purpose,input,nowClock()),now=nowClock();
 if(!positive(now)||Math.abs(now-q.timestamp)>60)throw deny();
 const row=await db.prepare("INSERT INTO commercial_v2_proof_receipts(project_id,customer_id,license_id,device_id,fingerprint,nonce,purpose,revision,account_limit,feature_mask,issued_at,expires_at) SELECT q.project_id,q.customer_id,q.license_id,d.device_id,d.key_fingerprint,?,?,q.revision,q.account_limit,q.feature_mask,?,min(q.expires_at,?+300) FROM commercial_project_customer_summary q JOIN commercial_devices d ON d.customer_id=q.customer_id AND d.license_id=q.license_id WHERE q.project_id=? AND d.device_id=? AND d.key_fingerprint=? AND d.revoked_at IS NULL AND q.license_state='active' AND q.expires_at>? RETURNING sequence,project_id,customer_id,license_id,device_id,fingerprint,nonce,revision,account_limit,feature_mask,issued_at,expires_at").bind(q.nonce,purpose,now,now,q.project,q.device,q.fingerprint,now).first();
 if(row?.project_id!==q.project||row.device_id!==q.device||row.fingerprint!==q.fingerprint||row.nonce!==q.nonce||!id(row.customer_id)||!id(row.license_id)||!positive(row.sequence)||!positive(row.revision)||![5,10,15,20,30].includes(row.account_limit)||!Number.isInteger(row.feature_mask)||row.feature_mask<0||row.feature_mask>31||row.issued_at!==now||!positive(row.expires_at)||row.expires_at<=now||row.expires_at-now>300)throw deny();
 return row;
}
export async function renewLease(db,signer,kid,input,nowClock=clock){
 if(typeof kid!=='string'||!/^[A-Za-z0-9_-]{1,32}$/.test(kid)||signer?.type!=='private'||signer.extractable||signer.algorithm?.name!=='ECDSA'||signer.algorithm.namedCurve!=='P-256'||!signer.usages.includes('sign'))throw deny();
 const r=await proveBinding(db,'renew',input,nowClock);
 const bytes=enc.encode(['TGP2','tgpostone-license','tgpostone-android',kid,r.project_id,r.customer_id,r.license_id,r.device_id,r.fingerprint,r.nonce,String(r.sequence),String(r.revision),String(r.account_limit),String(r.feature_mask),String(r.issued_at),String(r.expires_at)].join('\n'));
 const sig=await crypto.subtle.sign({name:'ECDSA',hash:'SHA-256'},signer,bytes);if(sig.byteLength!==64)throw deny();
 return ['TGP2',kid,encode64(bytes),encode64(sig)].join('.');
}
export async function recoverBinding(db,input,nowClock=clock){const r=await proveBinding(db,'recover',input,nowClock);return {project:r.project_id,customer:r.customer_id,license:r.license_id,device:r.device_id,fingerprint:r.fingerprint};}

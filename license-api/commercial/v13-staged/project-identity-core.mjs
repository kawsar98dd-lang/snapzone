import {verifyProof,importGrantKey} from './project-license-core.mjs';
const enc=new TextEncoder(),deny=()=>Error('IDENTITY_DENIED_OR_UNCONFIRMED'),clock=()=>Math.floor(Date.now()/1000);
export async function identityCommand(db,secret,action,input,nowClock=clock){
 if(!['bind','check'].includes(action))throw deny();
 const q=await verifyProof('identity-'+action,input,nowClock()),key=await importGrantKey(secret);
 const s=await db.prepare("SELECT s.* FROM commercial_v2_usable_slots s JOIN commercial_devices d ON d.customer_id=s.customer_id AND d.license_id=s.license_id AND d.device_id=s.device_id WHERE s.project_id=? AND s.device_id=? AND s.slot_id=? AND d.key_fingerprint=?").bind(q.project,q.device,q.slot,q.fingerprint).first();
 if(!s||s.project_id!==q.project||s.device_id!==q.device||s.slot_id!==q.slot)throw deny();
 const bytes=enc.encode(['TGP2-ACCOUNT-IDENTITY',s.project_id,s.customer_id,s.license_id,q.identity].join('\n'));
 let tag;try{tag=Array.from(new Uint8Array(await crypto.subtle.sign('HMAC',key,bytes)),x=>x.toString(16).padStart(2,'0')).join('');}finally{bytes.fill(0);}
 const now=nowClock();if(!Number.isSafeInteger(now)||now<=0||Math.abs(now-q.timestamp)>60)throw deny();
 const r=await db.prepare("INSERT INTO commercial_v2_identity_receipts(project_id,customer_id,license_id,device_id,slot_id,fingerprint,nonce,action,identity_tag,revision,feature_mask,created_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?) RETURNING sequence").bind(s.project_id,s.customer_id,s.license_id,s.device_id,s.slot_id,q.fingerprint,q.nonce,action,tag,s.revision,s.feature_mask,now).first();
 if(!Number.isSafeInteger(r?.sequence)||r.sequence<=0)throw deny();
 const live=await db.prepare("SELECT u.revision,u.feature_mask FROM commercial_v2_usable_slots u JOIN commercial_v2_slot_identities i USING(project_id,customer_id,license_id,slot_id,device_id) WHERE u.project_id=? AND u.customer_id=? AND u.license_id=? AND u.device_id=? AND u.slot_id=? AND i.identity_tag=?").bind(s.project_id,s.customer_id,s.license_id,s.device_id,s.slot_id,tag).first();
 if(!live||live.revision!==s.revision||live.feature_mask!==s.feature_mask)throw deny();
 return {project:q.project,device:q.device,slot:q.slot,action,confirmed:true,revision:live.revision,featureMask:live.feature_mask};
}
export async function pruneIdentityReceipts(db,now=clock()){
 if(!Number.isSafeInteger(now)||now<=86400)throw deny();
 const r=await db.prepare("DELETE FROM commercial_v2_identity_receipts WHERE sequence IN (SELECT sequence FROM commercial_v2_identity_receipts WHERE created_at<? ORDER BY created_at LIMIT 500)").bind(now-86400).run();
 return r?.meta?.changes??null;
}

import {verifyProof} from './project-license-core.mjs';
const deny=()=>Error('SLOT_DENIED_OR_UNCONFIRMED');
const uuid=/^[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}$/;
const id=x=>typeof x==='string'&&uuid.test(x);
const clock=()=>Math.floor(Date.now()/1000);
export async function slotCommand(db,action,input,nowClock=clock){
 if(!['allocate','check','release-request','list'].includes(action))throw deny();
 const q=await verifyProof('slot-'+action,input,nowClock()),now=nowClock();
 if(!Number.isSafeInteger(now)||now<=0||Math.abs(now-q.timestamp)>60)throw deny();
 const r=await db.prepare("INSERT INTO commercial_v2_slot_commands(project_id,customer_id,license_id,device_id,fingerprint,nonce,action,slot_id,created_at) SELECT q.project_id,q.customer_id,q.license_id,d.device_id,d.key_fingerprint,?,?,?,? FROM commercial_project_customer_summary q JOIN commercial_devices d ON d.customer_id=q.customer_id AND d.license_id=q.license_id WHERE q.project_id=? AND d.device_id=? AND d.key_fingerprint=? AND d.revoked_at IS NULL AND q.license_state='active' RETURNING project_id,customer_id,license_id,device_id,action,slot_id").bind(q.nonce,action,q.slot,now,q.project,q.device,q.fingerprint).first();
 if(r?.project_id!==q.project||r.device_id!==q.device||r.action!==action||r.slot_id!==q.slot||!id(r.customer_id)||!id(r.license_id))throw deny();
 // For online authorization, re-read live entitlement after the atomic slot check.
 // A concurrent change before this read denies or returns the newer revision.
 if(action==='check'){
  const live=await db.prepare("SELECT revision,feature_mask FROM commercial_v2_usable_slots WHERE project_id=? AND customer_id=? AND license_id=? AND device_id=? AND slot_id=?").bind(q.project,r.customer_id,r.license_id,q.device,q.slot).first();
  if(!Number.isSafeInteger(live?.revision)||live.revision<1||!Number.isInteger(live.feature_mask)||live.feature_mask<0||live.feature_mask>31)throw deny();
  return {project:q.project,device:q.device,slot:q.slot,action,confirmed:true,revision:live.revision,featureMask:live.feature_mask};
 }
 if(action!=='list')return {project:q.project,device:q.device,slot:q.slot,action,confirmed:true};
 const summary=await db.prepare("SELECT account_limit,used_slots FROM commercial_project_customer_summary WHERE project_id=? AND customer_id=? AND license_id=? AND license_state='active'").bind(q.project,r.customer_id,r.license_id).first();
 if(!summary||![5,10,15,20,30].includes(summary.account_limit)||!Number.isSafeInteger(summary.used_slots)||summary.used_slots<0||summary.used_slots>30)throw deny();
 const result=await db.prepare("SELECT s.slot_id,s.device_id,CASE WHEN u.slot_id IS NOT NULL THEN 'available' WHEN EXISTS(SELECT 1 FROM commercial_v2_slot_commands c WHERE c.project_id=s.project_id AND c.customer_id=s.customer_id AND c.license_id=s.license_id AND c.slot_id=s.slot_id AND c.action='release-request') THEN 'release-pending' ELSE 'blocked' END AS state FROM commercial_project_slots s LEFT JOIN commercial_v2_usable_slots u ON u.project_id=s.project_id AND u.customer_id=s.customer_id AND u.license_id=s.license_id AND u.device_id=s.device_id AND u.slot_id=s.slot_id WHERE s.project_id=? AND s.customer_id=? AND s.license_id=? ORDER BY s.slot_id LIMIT 31").bind(q.project,r.customer_id,r.license_id).all();
 if(!Array.isArray(result?.results)||result.results.length!==summary.used_slots)throw deny();
 return {project:q.project,device:q.device,limit:summary.account_limit,used:summary.used_slots,available:Math.max(0,summary.account_limit-summary.used_slots),slots:result.results};
}
// Owner confirms that old session is stopped/revoked and local cleanup verified.
// This confirmation is not automatic proof of Telegram logout.
export async function confirmSlotRelease(db,project,input,now=clock()){
 const keys=['commandId','customer','license','device','slot','cleanupConfirmed'];
 if(!input||Object.keys(input).length!==keys.length||keys.some(k=>!Object.hasOwn(input,k))||!keys.slice(0,5).every(k=>id(input[k]))||input.cleanupConfirmed!==true||!Number.isSafeInteger(now)||now<=0)throw deny();
 const r=await db.prepare('INSERT INTO commercial_v2_slot_releases(command_id,project_id,customer_id,license_id,device_id,slot_id,created_at) VALUES(?,?,?,?,?,?,?) RETURNING command_id,slot_id').bind(input.commandId,project,input.customer,input.license,input.device,input.slot,now).first();
 if(r?.command_id!==input.commandId||r.slot_id!==input.slot)throw deny();
 return {commandId:r.command_id,slot:r.slot_id,released:true};
}
// Internal maintenance only; call on a trusted schedule after retention review.
// 24h exceeds the 60-second proof freshness window; cap each delete at 500.
export async function pruneProofReceipts(db,now=clock()){
 if(!Number.isSafeInteger(now)||now<=86400)throw deny();
 const cutoff=now-86400;
 const a=await db.prepare("DELETE FROM commercial_v2_proof_receipts WHERE sequence IN (SELECT sequence FROM commercial_v2_proof_receipts WHERE issued_at<? ORDER BY issued_at LIMIT 500)").bind(cutoff).run();
 const b=await db.prepare("DELETE FROM commercial_v2_slot_commands WHERE sequence IN (SELECT sequence FROM commercial_v2_slot_commands WHERE action IN ('check','list') AND created_at<? ORDER BY created_at LIMIT 500)").bind(cutoff).run();
 return {proofs:a?.meta?.changes??null,checks:b?.meta?.changes??null};
}

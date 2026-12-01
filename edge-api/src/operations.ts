/** Read-only operations diagnostics; no secrets, content, or live delivery claims. */
import {Env,q,all} from './db.js';
import {now,fail} from './core.js';
import {liveConfig,personalConfig,mockMode,botMediaEnabled,personalMediaEnabled} from './live.js';
import {currentEntitlement} from './commercial.js';
import {personalStatus} from './personal_status.js';
export async function jobDetail(e:Env,id:string){
 const job=await q(e,`SELECT j.id,j.account_id,j.group_id,j.schedule_id,j.state,j.safe_error,j.occurrence_at,j.due_at,j.updated_at,j.attempt_count,j.delivery_message_id,j.delivery_message_ids FROM jobs j WHERE j.id=?`,id).first();
 if(!job)fail('NOT_FOUND',404,'Job not found');
 const attempts=await all(e,`SELECT id,started_at,finished_at,outcome,error_code,telegram_message_id FROM job_attempts WHERE job_id=? ORDER BY started_at DESC,id DESC LIMIT 100`,id);
 return {job,attempts,independent_telegram_delivery_verified:false,production_ready:false};
}
export async function operationsReadiness(e:Env){
 const t=now(),b=liveConfig(e),p=personalConfig(e),mode=p?'owner_personal':b?'bot_pilot':mockMode(e)?'mock':'disabled';
 const d=await q(e,'SELECT mode,paused FROM deployment WHERE id=?',e.DEPLOYMENT_ID).first<{mode:string;paused:number}>();
 const w=await q(e,'SELECT heartbeat_at,expires_at FROM worker_lease WHERE deployment_id=?',e.DEPLOYMENT_ID).first<{heartbeat_at:number;expires_at:number}>();
 const c=p||b;const accountKey=p?'owner:'+p.user:b?'bot:'+b.bot:null;
 const target=c?await q(e,`SELECT a.revoked_at,a.flood_until,g.permission,g.enabled,g.removed_at,g.synced_at FROM accounts a LEFT JOIN groups g ON g.account_id=a.id AND g.peer_type='channel' AND g.peer_id=? WHERE a.telegram_user_id=?`,c.chat,accountKey).first<{revoked_at:number|null;flood_until:number;permission:string|null;enabled:number|null;removed_at:number|null;synced_at:number|null}>():null;
 const workerOnline=!!w&&w.expires_at>t&&w.heartbeat_at<=t;
 const targetFresh=!!target&&typeof target.synced_at==='number'&&target.synced_at>=t-420&&target.synced_at<=t;
 const issues:string[]=[];
 if(d?.mode!=='personal')issues.push('COMMERCIAL_DELIVERY_DISABLED');
 if(d?.paused!==0)issues.push('DEPLOYMENT_PAUSED');
 if(mode==='disabled')issues.push('DELIVERY_CONFIG_DISABLED');
 if(mode==='mock')issues.push('SIMULATION_ONLY');
 if(!workerOnline)issues.push('WORKER_OFFLINE');
 if(c){if(!target)issues.push('ACCOUNT_NOT_REGISTERED');else{if(target.revoked_at!==null)issues.push('ACCOUNT_REVOKED');if(!targetFresh)issues.push('TARGET_STATUS_STALE');if(target.permission!=='allowed'||target.removed_at!==null)issues.push('TARGET_PERMISSION_UNCONFIRMED');if(target.enabled!==1)issues.push('TARGET_OPT_IN_REQUIRED');if(target.flood_until>t)issues.push('PROVIDER_COOLDOWN');}}
 const entitled=d?.mode==='personal'||(d?.mode==='customer'&&!!await currentEntitlement(e));
 return {mode,workspace_mode:d?.mode??null,paused:d?.paused!==0,workspace_editing_enabled:entitled,worker_online:workerOnline,worker_last_seen:w?.heartbeat_at??null,target_status_fresh:targetFresh,media_configured:botMediaEnabled(e)||personalMediaEnabled(e),personal_session_health:await personalStatus(e),issues,configuration_checks_passed:issues.length===0,live_telegram:false,production_ready:false,as_of:t};
}

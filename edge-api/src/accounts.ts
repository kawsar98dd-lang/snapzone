import {personalStatus} from './personal_status.js';
import {liveConfig,personalConfig,mockMode,botMediaEnabled,personalMediaEnabled} from './live.js';
import {all,Env,q} from './db.js';
import {fail,id,now} from './core.js';
export async function connectionReadiness(e:Env){
 const t=now();const w=await q(e,'SELECT expires_at,heartbeat_at FROM worker_lease WHERE deployment_id=?',e.DEPLOYMENT_ID).first<{expires_at:number;heartbeat_at:number}>();
 const d=await q(e,'SELECT mode,paused FROM deployment WHERE id=?',e.DEPLOYMENT_ID).first<{mode:string;paused:number}>();
 return {personal_session_health:await personalStatus(e),live_telegram:false,login_state:'blocked',reason:'SECURE_AUTH_TRANSPORT_NOT_VALIDATED',worker_online:!!w&&w.expires_at>t&&w.heartbeat_at<=t,worker_last_seen:w?.heartbeat_at??null,bot_pilot_enabled:!!liveConfig(e),owner_personal_delivery_enabled:!!personalConfig(e),bot_media_enabled:botMediaEnabled(e),owner_personal_media_enabled:personalMediaEnabled(e),demo_enabled:mockMode(e)&&d?.mode==='personal'&&!d.paused,credential_collection:false,telegram_revocation_verified:false};
}
export async function accountDetails(e:Env,a:string){
 const row=await q(e,'SELECT id,display_name,status,created_at,revoked_at FROM accounts WHERE id=?',a).first();if(!row)fail('NOT_FOUND',404,'Account not found');
 return {...row,simulation_only:row.status==='mock',groups:await q(e,'SELECT count(*) AS total,coalesce(sum(enabled),0) AS enabled FROM groups WHERE account_id=? AND removed_at IS NULL',a).first(),telegram_revocation_verified:false,local_revoked:row.revoked_at!==null,jobs:await all(e,'SELECT state,count(*) AS total FROM jobs WHERE account_id=? GROUP BY state ORDER BY state',a),sync_history:await all(e,'SELECT id,source,synced_at,target_count FROM account_sync_runs WHERE account_id=? ORDER BY synced_at DESC,id DESC LIMIT 20',a)};
}
export async function revokeAccount(e:Env,a:string){
 let x=await q(e,'SELECT id,revoked_at FROM accounts WHERE id=?',a).first();if(!x)fail('NOT_FOUND',404,'Account not found');
 const t=now();await e.DB.batch([q(e,"INSERT INTO audit_logs SELECT ?, 'customer', 'account_revoke', id, ? FROM accounts WHERE id=? AND revoked_at IS NULL",id(),t,a),q(e,"UPDATE accounts SET status='revoked',revoked_at=? WHERE id=? AND revoked_at IS NULL",t,a)]);
 return {revoked:true,local_only:true,telegram_revocation_verified:false};
}

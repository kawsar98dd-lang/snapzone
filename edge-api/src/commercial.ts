import {liveConfig,mockMode,personalConfig} from './live.js';
import {all,Env,q} from './db.js';
import {validSecret} from './isolation.js';
import {body,bearer,fail,hash,integer,json,now,safeEqual,str,uuid,token} from './core.js';
function decode(s:string){if(!/^[A-Za-z0-9_-]+$/.test(s))throw Error('encoding');return Uint8Array.from(atob(s.replace(/-/g,'+').replace(/_/g,'/')+'='.repeat((4-s.length%4)%4)),c=>c.charCodeAt(0))}
export async function verifyEntitlement(e:Env,raw:string){
 try{if(!e.LICENSE_PUBLIC_KEY||raw.length>4096)throw Error();let parts=raw.split('.');if(parts.length!==2)throw Error();let [payload,sig]=parts as [string,string];let key=await crypto.subtle.importKey('spki',decode(e.LICENSE_PUBLIC_KEY),{name:'ECDSA',namedCurve:'P-256'},false,['verify']);if(!await crypto.subtle.verify({name:'ECDSA',hash:'SHA-256'},key,decode(sig),new TextEncoder().encode(payload)))throw Error();let x=JSON.parse(new TextDecoder().decode(decode(payload)));let t=now();if(x.deployment_id!==e.DEPLOYMENT_ID||x.format!==1||!Number.isSafeInteger(x.version)||x.version<1||!Number.isSafeInteger(x.issued_at)||!Number.isSafeInteger(x.expires_at)||!Number.isSafeInteger(x.subscription_expires_at)||x.issued_at>t+30||x.expires_at<=t||x.expires_at<=x.issued_at||x.expires_at-x.issued_at>86400||x.expires_at>x.subscription_expires_at||typeof x.plan!=='string'||! /^[a-z0-9_-]{1,32}$/.test(x.plan))throw Error();return x as {deployment_id:string;format:number;version:number;issued_at:number;expires_at:number;subscription_expires_at:number;plan:string};}catch{return fail('LICENSE_INVALID',403,'Invalid or expired signed entitlement')}
}
// Check the signed payload against the current cache and monotonic version.
// A restored/tampered cache or concurrent revocation must not look active.
export async function currentEntitlement(e:Env){
 const row=await q(e,`SELECT c.signed_token,c.expires_at,v.version FROM entitlement_cache c JOIN entitlement_versions v USING(deployment_id) WHERE c.deployment_id=? AND c.expires_at>?`,e.DEPLOYMENT_ID,now()).first<{signed_token:string;expires_at:number;version:number}>();
 if(!row)return null;
 let x;try{x=await verifyEntitlement(e,row.signed_token)}catch{return null}
 if(x.version!==row.version||x.expires_at!==row.expires_at)return null;
 const still=await q(e,`SELECT 1 AS ok FROM entitlement_cache c JOIN entitlement_versions v USING(deployment_id) WHERE c.deployment_id=? AND c.signed_token=? AND c.expires_at=? AND c.expires_at>? AND v.version=?`,e.DEPLOYMENT_ID,row.signed_token,x.expires_at,now(),x.version).first();
 return still?x:null;
}
export async function requireWorkspaceEntitlement(e:Env){
 const d=await q(e,'SELECT mode FROM deployment WHERE id=?',e.DEPLOYMENT_ID).first<{mode:string}>();
 if(!d||!['personal','customer'].includes(d.mode))fail('PERMISSION_DENIED',403,'Deployment unavailable');
 if(d.mode==='customer'&&!await currentEntitlement(e))fail('LICENSE_EXPIRED',403,'A current verified license is required for workspace editing');
}
export async function subscription(e:Env){
 const deployment=await q(e,'SELECT mode,paused FROM deployment WHERE id=?',e.DEPLOYMENT_ID).first<{mode:string;paused:number}>();
 const entitlement=await currentEntitlement(e);
 return {deployment,entitlement,workspace_editing_enabled:deployment?.mode==='personal'||(deployment?.mode==='customer'&&!!entitlement),commercial_enabled:false,delivery_enabled:false};
}
export async function ownerCommercial(e:Env,r:Request,p:string,m:string){
 if(!validSecret(e.OWNER_AUTH_SECRET)||e.OWNER_AUTH_SECRET===e.WORKER_AUTH_SECRET||!safeEqual(bearer(r),e.OWNER_AUTH_SECRET))fail('PERMISSION_DENIED',403,'Owner credential required');
 if(p==='/v1/owner/devices'&&m==='GET')return json({items:await all(e,'SELECT id,created_at,revoked_at,access_expires_at FROM devices ORDER BY created_at DESC,id LIMIT 100')});
 let deviceMatch=p.match(/^\/v1\/owner\/devices\/([^/]+)\/revoke$/);
 if(deviceMatch&&m==='POST'){let d=uuid(deviceMatch[1]),t=now();let res=await e.DB.batch([q(e,"INSERT INTO audit_logs SELECT lower(hex(randomblob(16))),'owner','device_revoke',id,? FROM devices WHERE id=? AND revoked_at IS NULL",t,d),q(e,'UPDATE devices SET revoked_at=?,refresh_hash=NULL,access_hash=NULL,access_expires_at=NULL WHERE id=? AND revoked_at IS NULL',t,d)]);if(!res[1]?.meta.changes&&!await q(e,'SELECT id FROM devices WHERE id=?',d).first())fail('NOT_FOUND',404,'Device not found');return json({revoked:true});}
 if(p==='/v1/owner/mock-resume'&&m==='POST'){
  let b=await body(r);if(b.confirm_simulation_only!==true||!mockMode(e))fail('PERMISSION_DENIED',403,'Explicit mock-only confirmation required');
  let t=now();let res=await e.DB.batch([q(e,"INSERT INTO audit_logs SELECT lower(hex(randomblob(16))),'owner','mock_resume',id,? FROM deployment WHERE id=? AND mode='personal' AND paused=1",t,e.DEPLOYMENT_ID),q(e,"UPDATE deployment SET paused=0 WHERE id=? AND mode='personal' AND paused=1",e.DEPLOYMENT_ID)]);if(!res[1]?.meta.changes)fail('CONFLICT',409,'Paused personal mock deployment required');return json({paused:false,simulation_only:true,live_telegram:false});
 }
 if(p==='/v1/owner/pilot-resume'&&m==='POST'){
  const c=liveConfig(e),b=await body(r);if(!c||b.confirm_authorized_channel!==true||b.bot_id!==c.bot||b.chat_id!==c.chat)fail('PERMISSION_DENIED',403,'Explicit pilot confirmation and matching public IDs required');
  const t=now(),guard="EXISTS(SELECT 1 FROM deployment WHERE id=? AND mode='personal' AND paused=1)";
  let res=await e.DB.batch([
   q(e,`UPDATE jobs SET state='cancelled',updated_at=? WHERE state IN ('queued','leased','retry_wait') AND ${guard}`,t,e.DEPLOYMENT_ID),
   q(e,`UPDATE jobs SET state='uncertain',safe_error='JOB_UNCERTAIN',updated_at=? WHERE state='sending' AND ${guard}`,t,e.DEPLOYMENT_ID),
   q(e,`UPDATE schedules SET state='paused',version=version+1 WHERE state='active' AND ${guard}`,e.DEPLOYMENT_ID),
   q(e,`UPDATE groups SET enabled=0 WHERE enabled=1 AND ${guard}`,e.DEPLOYMENT_ID),
   q(e,`UPDATE worker_lease SET generation=generation+1,expires_at=0 WHERE deployment_id=? AND ${guard}`,e.DEPLOYMENT_ID,e.DEPLOYMENT_ID),
   q(e,"INSERT INTO audit_logs SELECT lower(hex(randomblob(16))),'owner','pilot_resume',id,? FROM deployment WHERE id=? AND mode='personal' AND paused=1",t,e.DEPLOYMENT_ID),
   q(e,"UPDATE deployment SET paused=0 WHERE id=? AND mode='personal' AND paused=1",e.DEPLOYMENT_ID)]);
  if(!res[6]?.meta.changes)fail('CONFLICT',409,'Paused personal deployment required');return json({paused:false,bot_pilot:true,production_ready:false});
 }
 if(p==='/v1/owner/personal-pilot-resume'&&m==='POST'){
  const c=personalConfig(e),b=await body(r);if(!c||b.confirm_owned_channel!==true||b.user_id!==c.user||b.chat_id!==c.chat)fail('PERMISSION_DENIED',403,'Explicit owner channel confirmation required');
  const t=now(),guard="EXISTS(SELECT 1 FROM deployment WHERE id=? AND mode='personal' AND paused=1)";
  let res=await e.DB.batch([
   q(e,`UPDATE jobs SET state='cancelled',updated_at=? WHERE state IN ('queued','leased','retry_wait') AND ${guard}`,t,e.DEPLOYMENT_ID),
   q(e,`UPDATE jobs SET state='uncertain',safe_error='JOB_UNCERTAIN',updated_at=? WHERE state='sending' AND ${guard}`,t,e.DEPLOYMENT_ID),
   q(e,`UPDATE schedules SET state='paused',version=version+1 WHERE state='active' AND ${guard}`,e.DEPLOYMENT_ID),
   q(e,`UPDATE groups SET enabled=0 WHERE enabled=1 AND ${guard}`,e.DEPLOYMENT_ID),
   q(e,`UPDATE worker_lease SET generation=generation+1,expires_at=0 WHERE deployment_id=? AND ${guard}`,e.DEPLOYMENT_ID,e.DEPLOYMENT_ID),
   q(e,"INSERT INTO audit_logs SELECT lower(hex(randomblob(16))),'owner','personal_pilot_resume',id,? FROM deployment WHERE id=? AND mode='personal' AND paused=1",t,e.DEPLOYMENT_ID),
   q(e,"UPDATE deployment SET paused=0 WHERE id=? AND mode='personal' AND paused=1",e.DEPLOYMENT_ID)]);
  if(!res[6]?.meta.changes)fail('CONFLICT',409,'Paused personal deployment required');return json({paused:false,owner_personal_pilot:true,production_ready:false});
 }
 if(p==='/v1/owner/enrollment'&&m==='POST'){let b=await body(r),ttl=integer(b.ttl_seconds,60,900),code=token(),t=now();await e.DB.batch([q(e,'INSERT INTO enrollment(token_hash,expires_at) VALUES(?,?)',await hash(code),t+ttl),q(e,"INSERT INTO audit_logs VALUES(lower(hex(randomblob(16))),'owner','enrollment_created',?,?)",e.DEPLOYMENT_ID,t)]);return json({pairing_token:code,expires_at:t+ttl},201);}
 if(p==='/v1/owner/payments'&&m==='GET')return json({items:await all(e,'SELECT * FROM payment_requests ORDER BY created_at DESC,id LIMIT 100')});
 let match=p.match(/^\/v1\/owner\/payments\/([^/]+)\/review$/);
 if(match&&m==='POST'){let b=await body(r),i=uuid(match[1]),status=str(b.status,10),reason=str(b.reason,300);if(!['approved','rejected'].includes(status))fail('INVALID_REQUEST',400,'Invalid decision');let row=await q(e,"UPDATE payment_requests SET status=?,reviewed_at=?,review_reason=? WHERE id=? AND status='pending' RETURNING id,status,reviewed_at",status,now(),reason,i).first();if(!row)fail('CONFLICT',409,'Payment missing or already reviewed');return json(row);}
 if(p==='/v1/owner/entitlement'&&m==='POST'){let b=await body(r),raw=str(b.token,4096),x=await verifyEntitlement(e,raw);let res=await e.DB.batch([q(e,'INSERT INTO entitlement_cache SELECT ?,?,? WHERE NOT EXISTS(SELECT 1 FROM entitlement_versions WHERE deployment_id=? AND version>=?) ON CONFLICT(deployment_id) DO UPDATE SET signed_token=excluded.signed_token,expires_at=excluded.expires_at',e.DEPLOYMENT_ID,raw,x.expires_at,e.DEPLOYMENT_ID,x.version),q(e,'INSERT INTO entitlement_versions VALUES(?,?) ON CONFLICT(deployment_id) DO UPDATE SET version=excluded.version WHERE excluded.version>entitlement_versions.version',e.DEPLOYMENT_ID,x.version)]);if(!res[0]?.meta.changes)fail('CONFLICT',409,'Stale entitlement');return json({accepted:true,commercial_enabled:false});}
 if(p==='/v1/owner/entitlement/revoke'&&m==='POST'){let b=await body(r),v=integer(b.version,1,Number.MAX_SAFE_INTEGER);await e.DB.batch([q(e,'INSERT INTO entitlement_versions VALUES(?,?) ON CONFLICT(deployment_id) DO UPDATE SET version=MAX(version,excluded.version)',e.DEPLOYMENT_ID,v),q(e,'DELETE FROM entitlement_cache WHERE deployment_id=?',e.DEPLOYMENT_ID)]);return json({revoked:true});}
 return fail('NOT_IMPLEMENTED',501,'Owner route unavailable');
}

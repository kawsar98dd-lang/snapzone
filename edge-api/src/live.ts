import {Env, q} from './db.js';
import {fail,id,now,str,integer} from './core.js';
// A deliberately bounded, owner-configured Bot API pilot. Never a personal-account session.
export function liveConfig(e:Env){
 if(e.OWNER_PERSONAL_DELIVERY==='true'||e.DEV_MOCK==='true'||e.LIVE_BOT_PILOT!=='true')return null;
 const bot=e.LIVE_BOT_ID,chat=e.LIVE_BOT_CHAT_ID;
 if(!bot||!chat||!/^[1-9][0-9]{0,15}$/.test(bot)||!/^\-100[0-9]{3,13}$/.test(chat)||!Number.isSafeInteger(Number(bot))||!Number.isSafeInteger(Number(chat)))return null;
 return {bot,chat};
}
export function mockMode(e:Env){return e.DEV_MOCK==='true'&&e.LIVE_BOT_PILOT!=='true'&&e.OWNER_PERSONAL_DELIVERY!=='true'}
// Inputs interpolated only after strict decimal regex validation. Never customer input.
export function personalConfig(e:Env){
 if(e.OWNER_PERSONAL_DELIVERY!=='true'||e.DEV_MOCK==='true'||e.LIVE_BOT_PILOT==='true')return null;
 const user=e.OWNER_PERSONAL_USER_ID,chat=e.OWNER_PERSONAL_CHANNEL_ID;
 if(!user||!chat||!/^[1-9][0-9]{0,15}$/.test(user)||!/^\-100[0-9]{3,13}$/.test(chat)||!Number.isSafeInteger(Number(user))||!Number.isSafeInteger(Number(chat)))return null;
 return {user,chat};
}
export function deliveryConfig(e:Env){return liveConfig(e)||personalConfig(e)}
export function eligible(e:Env){let p=personalConfig(e);if(p)return `a.status='owner_personal' AND a.telegram_user_id='owner:${p.user}' AND g.peer_type='channel' AND g.peer_id='${p.chat}' AND g.synced_at BETWEEN CAST(strftime('%s','now') AS INTEGER)-420 AND CAST(strftime('%s','now') AS INTEGER)`;let c=liveConfig(e);return c?`a.status='bot' AND a.telegram_user_id='bot:${c.bot}' AND g.peer_type='channel' AND g.peer_id='${c.chat}' AND g.synced_at BETWEEN CAST(strftime('%s','now') AS INTEGER)-420 AND CAST(strftime('%s','now') AS INTEGER)`:mockMode(e)?"a.status='mock'":"0=1";}
export async function syncBot(e:Env,instance:string,fence:number,b:Record<string,unknown>){
 const c=liveConfig(e);if(!c||b.bot_id!==c.bot||b.chat_id!==c.chat||typeof b.allowed!=='boolean')fail('PERMISSION_DENIED',403,'Pilot identity mismatch');
 const delay=b.retry_after===undefined?0:integer(b.retry_after,0,31536000);if(delay&&b.allowed)fail('INVALID_REQUEST',400,'Invalid cooldown');
 if(Object.keys(b).some(k=>!['instance_id','fence','bot_id','chat_id','allowed','title','retry_after'].includes(k)))fail('INVALID_REQUEST',400,'Unknown field');
 const t=now(),name=b.allowed?str(b.title,255):'Authorized channel',guard=`EXISTS(SELECT 1 FROM worker_lease w JOIN deployment d ON d.id=w.deployment_id WHERE w.deployment_id=? AND w.instance_id=? AND w.generation=? AND w.expires_at>MAX(?,CAST(strftime('%s','now') AS INTEGER)) AND d.paused=0 AND d.mode='personal')`,args=[e.DEPLOYMENT_ID,instance,fence,t];
 // A revoked bot identity cannot be silently re-created. Token is never submitted to edge.
 await e.DB.batch([
  q(e,`INSERT OR IGNORE INTO accounts(id,telegram_user_id,status,display_name,created_at) SELECT ?,?,'bot','Bot API pilot',? WHERE ${guard}`,id(),'bot:'+c.bot,t,...args),
  q(e,`INSERT INTO groups(id,account_id,peer_type,peer_id,title,permission,enabled,synced_at)
   SELECT ?,id,'channel',?,?,?,0,? FROM accounts WHERE telegram_user_id=? AND status='bot' AND revoked_at IS NULL AND ${guard}
   ON CONFLICT(account_id,peer_type,peer_id) DO UPDATE SET title=excluded.title,permission=excluded.permission,synced_at=excluded.synced_at,enabled=CASE WHEN groups.permission='allowed' AND excluded.permission='allowed' AND groups.removed_at IS NULL AND groups.synced_at BETWEEN excluded.synced_at-420 AND excluded.synced_at THEN groups.enabled ELSE 0 END,removed_at=NULL`,id(),c.chat,name,b.allowed?'allowed':'denied',t,'bot:'+c.bot,...args),
  q(e,`UPDATE accounts SET flood_until=MAX(flood_until,?) WHERE telegram_user_id=? AND status='bot' AND revoked_at IS NULL AND ${guard}`,delay?t+delay:0,'bot:'+c.bot,...args),
 ]);
 if(!await q(e,`SELECT 1 AS ok WHERE ${guard}`,...args.slice(0,3),now()).first())fail('CONFLICT',409,'Worker lease unavailable');
 return {registered:!!(await q(e,"SELECT id FROM accounts WHERE telegram_user_id=? AND status='bot' AND revoked_at IS NULL",'bot:'+c.bot).first())};
}
export function personalMediaEnabled(e:Env){return !!personalConfig(e)&&e.OWNER_PERSONAL_MEDIA==='true'&&!!e.MEDIA;}
export function botMediaEnabled(e:Env){return !!liveConfig(e)&&e.LIVE_BOT_MEDIA==='true'&&!!e.MEDIA;}
export function mediaEnabled(e:Env){return personalMediaEnabled(e)||botMediaEnabled(e);}
// Static SQL fragments; post expression is supplied only by source code, never request data.
export function pilotPayload(e:Env,post:string){
 const refs=`SELECT 1 FROM post_media pm WHERE pm.post_id=${post}`;
 if(!mediaEnabled(e))return `NOT EXISTS(${refs})`;
 return `(NOT EXISTS(${refs}) OR ((SELECT count(*) FROM post_media pm WHERE pm.post_id=${post}) BETWEEN 1 AND 4 AND (SELECT coalesce(sum(m.size_bytes),0) FROM post_media pm JOIN media m ON m.id=pm.media_id WHERE pm.post_id=${post})<=16777216 AND NOT EXISTS(SELECT 1 FROM post_media pm LEFT JOIN media m ON m.id=pm.media_id WHERE pm.post_id=${post} AND (m.id IS NULL OR m.state<>'ready' OR m.mime NOT IN ('image/jpeg','image/png','video/mp4') OR m.size_bytes NOT BETWEEN 1 AND 8388608))))`;
}
export async function validatePilotPost(e:Env,post:string){if(deliveryConfig(e)&&!await q(e,`SELECT id FROM posts WHERE id=? AND ${pilotPayload(e,'posts.id')}`,post).first())fail('INVALID_REQUEST',400,'Pilot payload unavailable or unsupported (JPEG/PNG/MP4, 4 files, 16 MiB total)');}

export async function botStatus(e:Env){const c=liveConfig(e);if(!c)fail('PERMISSION_DENIED',403,'Pilot required');const a=await q(e,"SELECT status,flood_until,revoked_at FROM accounts WHERE telegram_user_id=?",'bot:'+c.bot).first<{status:string;flood_until:number;revoked_at:number|null}>();return {revoked:!!a&&(a.status==='revoked'||a.revoked_at!==null),retry_after:Math.max(0,(a?.flood_until??0)-now())};}

// No session/phone/code is accepted here. The local worker validates owner identity and channel ownership.
export async function personalDeliveryStatus(e:Env){const c=personalConfig(e);if(!c)fail('PERMISSION_DENIED',403,'Owner pilot required');const a=await q(e,"SELECT status,flood_until,revoked_at FROM accounts WHERE telegram_user_id=?",'owner:'+c.user).first<{status:string;flood_until:number;revoked_at:number|null}>();return {revoked:!!a&&(a.status==='revoked'||a.revoked_at!==null),retry_after:Math.max(0,(a?.flood_until??0)-now())};}
export async function syncPersonal(e:Env,instance:string,fence:number,b:Record<string,unknown>){
 const c=personalConfig(e);if(!c||b.user_id!==c.user||b.chat_id!==c.chat||typeof b.allowed!=='boolean')fail('PERMISSION_DENIED',403,'Owner identity mismatch');
 if(Object.keys(b).some(k=>!['instance_id','fence','user_id','chat_id','allowed','title','retry_after'].includes(k)))fail('INVALID_REQUEST',400,'Unknown field');
 const delay=b.retry_after===undefined?0:integer(b.retry_after,0,31536000);if(delay&&b.allowed)fail('INVALID_REQUEST',400,'Invalid cooldown');
 const t=now(),name=b.allowed?str(b.title,255):'Owner channel',guard=`EXISTS(SELECT 1 FROM worker_lease w JOIN deployment d ON d.id=w.deployment_id WHERE w.deployment_id=? AND w.instance_id=? AND w.generation=? AND w.expires_at>MAX(?,CAST(strftime('%s','now') AS INTEGER)) AND d.paused=0 AND d.mode='personal')`,args=[e.DEPLOYMENT_ID,instance,fence,t];
 await e.DB.batch([
 q(e,`INSERT OR IGNORE INTO accounts(id,telegram_user_id,status,display_name,created_at) SELECT ?,?,'owner_personal','Owner personal pilot',? WHERE ?=1 AND ${guard}`,id(),'owner:'+c.user,t,b.allowed?1:0,...args),
 q(e,`INSERT INTO groups(id,account_id,peer_type,peer_id,title,permission,enabled,synced_at) SELECT ?,id,'channel',?,?,?,0,? FROM accounts WHERE telegram_user_id=? AND status='owner_personal' AND revoked_at IS NULL AND ${guard} ON CONFLICT(account_id,peer_type,peer_id) DO UPDATE SET title=excluded.title,permission=excluded.permission,synced_at=excluded.synced_at,enabled=CASE WHEN groups.permission='allowed' AND excluded.permission='allowed' AND groups.removed_at IS NULL AND groups.synced_at BETWEEN excluded.synced_at-420 AND excluded.synced_at THEN groups.enabled ELSE 0 END,removed_at=NULL`,id(),c.chat,name,b.allowed?'allowed':'denied',t,'owner:'+c.user,...args),
 q(e,`UPDATE accounts SET flood_until=MAX(flood_until,?) WHERE telegram_user_id=? AND status='owner_personal' AND revoked_at IS NULL AND ${guard}`,delay?t+delay:0,'owner:'+c.user,...args),
 ]);
 if(!await q(e,`SELECT 1 AS ok WHERE ${guard}`,...args.slice(0,3),now()).first())fail('CONFLICT',409,'Worker lease unavailable');
 return {registered:!!(await q(e,"SELECT id FROM accounts WHERE telegram_user_id=? AND status='owner_personal' AND revoked_at IS NULL",'owner:'+c.user).first())};
}

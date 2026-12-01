import {eligible,liveConfig,deliveryConfig,personalConfig,mockMode,mediaEnabled,personalMediaEnabled,botMediaEnabled,pilotPayload} from './live.js';
import {assertDeployment} from './isolation.js';
import {q,all,Env} from './db.js';import {fail,id,now,integer,uuid} from './core.js';
export async function active(e:Env){await assertDeployment(e);let d=await q(e,'SELECT mode,paused FROM deployment WHERE id=?',e.DEPLOYMENT_ID).first<{mode:string;paused:number}>();if(!d||d.paused)fail('PERMISSION_DENIED',403,'Deployment paused');if(d.mode!=='personal')fail('LICENSE_EXPIRED',403,'Commercial entitlement verification not enabled');if(!mockMode(e)&&!deliveryConfig(e))fail('TELEGRAM_AUTH_REQUIRED',503,'Live connection validation required');}
const targetAllowed=(e:Env)=>`EXISTS (SELECT 1 FROM groups g JOIN accounts a ON a.id=g.account_id WHERE g.id=jobs.group_id AND a.id=jobs.account_id AND g.enabled=1 AND g.permission='allowed' AND ${eligible(e)} AND g.removed_at IS NULL AND a.revoked_at IS NULL AND a.flood_until<=?) AND (schedule_id IS NULL OR EXISTS (SELECT 1 FROM schedules s WHERE s.id=jobs.schedule_id AND s.state='active' AND s.version=jobs.schedule_version))`;
const allowed=(e:Env)=>`${targetAllowed(e)} ${deliveryConfig(e)?`AND ${pilotPayload(e,'jobs.post_id')} AND NOT EXISTS (SELECT 1 FROM job_attempts ja JOIN jobs j ON j.id=ja.job_id WHERE j.account_id=jobs.account_id AND ja.started_at>CAST(strftime('%s','now') AS INTEGER)-900) AND (SELECT count(*) FROM job_attempts ja JOIN jobs j ON j.id=ja.job_id WHERE j.account_id=jobs.account_id AND ja.started_at>CAST(strftime('%s','now') AS INTEGER)-86400)<12`:''}`;
const fenced=`EXISTS (SELECT 1 FROM worker_lease w JOIN deployment d ON d.id=w.deployment_id WHERE w.deployment_id=? AND w.instance_id=? AND w.generation=? AND w.expires_at>? AND d.paused=0 AND d.mode='personal')`;
export async function acquire(e:Env,instance:string){await active(e);let t=now();let r=await q(e,`INSERT INTO worker_lease VALUES(?,?,1,?,?) ON CONFLICT(deployment_id) DO UPDATE SET instance_id=excluded.instance_id,generation=worker_lease.generation+1,expires_at=excluded.expires_at,heartbeat_at=excluded.heartbeat_at WHERE worker_lease.expires_at<=? RETURNING generation,expires_at`,e.DEPLOYMENT_ID,instance,t+180,t,t).first();if(!r)fail('CONFLICT',409,'Lease already held');return r}
export async function heartbeat(e:Env,instance:string,fence:number){await active(e);let t=now();let r=await q(e,`UPDATE worker_lease SET expires_at=?,heartbeat_at=? WHERE deployment_id=? AND instance_id=? AND generation=? AND expires_at>? AND EXISTS(SELECT 1 FROM deployment d WHERE d.id=worker_lease.deployment_id AND d.mode='personal' AND d.paused=0) RETURNING generation,expires_at`,t+180,t,e.DEPLOYMENT_ID,instance,fence,t).first();if(!r)fail('CONFLICT',409,'Lease lost');return r}
export async function claim(e:Env,instance:string,fence:number,limit:number){await active(e);let t=now();await e.DB.batch([q(e,"UPDATE jobs SET state='uncertain',safe_error='JOB_UNCERTAIN',updated_at=? WHERE state='sending' AND (lease_until<=? OR fence<>? OR fence IS NULL) AND "+fenced,t,t,fence,e.DEPLOYMENT_ID,instance,fence,t),q(e,"UPDATE jobs SET state='queued',attempt_id=NULL,fence=NULL,lease_until=NULL,updated_at=? WHERE state='leased' AND (lease_until<=? OR fence<>? OR fence IS NULL) AND "+fenced,t,t,fence,e.DEPLOYMENT_ID,instance,fence,t)]);return all(e,`UPDATE jobs SET state='leased',lease_until=?,fence=?,attempt_id=lower(hex(randomblob(16))),updated_at=? WHERE id IN (SELECT id FROM jobs WHERE state IN ('queued','retry_wait') AND due_at<=? AND ${allowed(e)} ORDER BY due_at,id LIMIT ?) AND state IN ('queued','retry_wait') AND ${fenced} RETURNING id,account_id,group_id,attempt_id,fence,post_id`,t+(personalMediaEnabled(e)?150:120),fence,t,t,t,(deliveryConfig(e)?1:integer(limit,1,5)),e.DEPLOYMENT_ID,instance,fence,t)}
export async function start(e:Env,job:string,instance:string,fence:number,attempt:string){await active(e);let t=now();let r=await q(e,`UPDATE jobs SET state='sending',attempt_count=attempt_count+1,updated_at=? WHERE id=? AND state='leased' AND fence=? AND attempt_id=? AND lease_until>? AND ${allowed(e)} AND ${fenced} RETURNING post_id,account_id,group_id`,t,job,fence,attempt,t,t,e.DEPLOYMENT_ID,instance,fence,t).first<{post_id:string;account_id:string;group_id:string}>();if(!r)fail('CONFLICT',409,'Job no longer authorized');let p=await q(e,'SELECT body FROM posts WHERE id=?',r!.post_id).first();let media=await all(e,'SELECT m.id,m.mime,m.size_bytes,m.sha256,m.state FROM post_media pm JOIN media m ON m.id=pm.media_id WHERE pm.post_id=? ORDER BY pm.position',r!.post_id);return {...r,...p,media,adapter:personalConfig(e)?'owner_personal':liveConfig(e)?'bot_pilot':'mock',...(personalConfig(e)?{chat_id:personalConfig(e)!.chat,user_id:personalConfig(e)!.user,media_enabled:personalMediaEnabled(e)}:liveConfig(e)?{chat_id:liveConfig(e)!.chat,bot_id:liveConfig(e)!.bot,media_enabled:mediaEnabled(e)}:{})}}
// Recheck immediately before the irreversible network send. Emergency stop cannot retract a request already sent.
export async function authorizeSend(e:Env,job:string,instance:string,fence:number,attempt:string){
 await active(e);if(!deliveryConfig(e))fail('PERMISSION_DENIED',403,'Live pilot required');let t=now();
 let r=await q(e,`UPDATE jobs SET delivery_authorized_at=? WHERE id=? AND state='sending' AND delivery_authorized_at IS NULL AND fence=? AND attempt_id=? AND lease_until>? AND ${targetAllowed(e)} AND ${pilotPayload(e,'jobs.post_id')} AND ${fenced} RETURNING id`,t,job,fence,attempt,t,t,e.DEPLOYMENT_ID,instance,fence,t).first();
 if(!r)fail('CONFLICT',409,'Send no longer authorized');return {authorized:true};
}
export async function result(e:Env,job:string,instance:string,fence:number,attempt:string,outcome:unknown,messageId?:unknown,retryAfter?:unknown,disableTarget?:unknown,messageIds?:unknown){
 await active(e);
 const live=!!deliveryConfig(e);if(typeof outcome!=='string'||!(live?['sent','failed','uncertain']:['simulated','failed','uncertain']).includes(outcome)|| (outcome==='sent'&&(typeof messageId!=='string'||! /^[1-9][0-9]{0,15}$/.test(messageId))))fail('INVALID_REQUEST',400,'Invalid outcome');
 let ids:string[]|null=null;if(messageIds!==undefined&&messageIds!==null){if(outcome!=='sent'||!Array.isArray(messageIds)||messageIds.length<1||messageIds.length>4||messageIds.some(x=>typeof x!=='string'||! /^[1-9][0-9]{0,15}$/.test(x))||new Set(messageIds).size!==messageIds.length||messageIds[0]!==messageId)fail('INVALID_REQUEST',400,'Invalid message receipts');ids=messageIds as string[];}
 if(outcome==='sent'){const count=await q(e,'SELECT count(*) AS n FROM jobs JOIN post_media pm ON pm.post_id=jobs.post_id WHERE jobs.id=?',job).first<{n:number}>();if((ids?.length??1)!==Math.max(1,count?.n??0))fail('INVALID_REQUEST',400,'Incomplete message receipts');}
 const receipts=ids?JSON.stringify(ids):null;
 let delay=retryAfter===undefined||retryAfter===null?0:integer(retryAfter,0,31536000);if(delay&&(!live||outcome==='sent'))fail('INVALID_REQUEST',400,'Invalid cooldown');
 if(disableTarget!==undefined&&typeof disableTarget!=='boolean')fail('INVALID_REQUEST',400,'Invalid disable flag');
 if(disableTarget===true&&(!live||outcome==='sent'))fail('INVALID_REQUEST',400,'Invalid disable flag');
 const disable=live&&outcome!=='sent'&&(disableTarget===true||delay>0||outcome==='uncertain')?1:0;
 let t=now(),state=outcome==='sent'?'sent':outcome==='uncertain'?'uncertain':'failed',error=outcome==='sent'?(personalConfig(e)?'OWNER_PERSONAL_SENT':'BOT_PILOT_SENT'):outcome==='simulated'?'MOCK_ONLY':outcome==='uncertain'?'JOB_UNCERTAIN':live?(personalConfig(e)?'OWNER_PERSONAL_FAILED':'BOT_PILOT_FAILED'):'MOCK_FAILED';
 let r=await q(e,`UPDATE jobs SET state=?,safe_error=?,updated_at=?,delivery_message_id=?,delivery_retry_seconds=?,delivery_disable_target=?,delivery_message_ids=? WHERE id=? AND state='sending' AND (?<>'sent' OR delivery_authorized_at IS NOT NULL) AND EXISTS(SELECT 1 FROM accounts a JOIN groups g ON g.account_id=a.id WHERE a.id=jobs.account_id AND g.id=jobs.group_id AND ${eligible(e)}) AND fence=? AND attempt_id=? AND lease_until>? AND ${fenced} RETURNING id,state,safe_error`,state,error,t,outcome==='sent'?messageId:null,delay,disable,receipts,job,state,fence,attempt,t,e.DEPLOYMENT_ID,instance,fence,t).first();
 if(r)return r;
 // A response may have been lost after commit. Only the same outcome and attempt can be acknowledged again.
 // A recovered uncertain job cannot be mistaken for a successful mock result.
 let replay=await q(e,`SELECT jobs.id,jobs.state,jobs.safe_error FROM jobs JOIN job_attempts ja ON ja.id=jobs.attempt_id AND ja.job_id=jobs.id WHERE jobs.id=? AND jobs.fence=? AND jobs.attempt_id=? AND jobs.state=? AND jobs.safe_error=? AND jobs.delivery_message_id IS ? AND jobs.delivery_retry_seconds=? AND jobs.delivery_disable_target=? AND jobs.delivery_message_ids IS ? AND ja.finished_at IS NOT NULL AND ${fenced}`,job,fence,attempt,state,error,outcome==='sent'?messageId:null,delay,disable,receipts,e.DEPLOYMENT_ID,instance,fence,t).first();
 if(!replay)fail('CONFLICT',409,'Stale or conflicting result');return replay;
}
// Cron processing is bounded; missed occurrences are recorded, never replayed as a burst.
const scheduleCurrent=`s.id=? AND s.version=? AND s.next_due=? AND s.state='active' AND EXISTS(SELECT 1 FROM deployment d WHERE d.id=? AND d.mode='personal' AND d.paused=0)`;
export async function tick(e:Env){
 if(!mockMode(e)&&!deliveryConfig(e))return;try{await active(e)}catch{return}
 let t=now();let schedules=(await q(e,"SELECT id,version,post_id,next_due,rule_json FROM schedules WHERE state='active' AND next_due<=? ORDER BY next_due,id LIMIT 20",t).all<{id:string;version:number;post_id:string;next_due:number;rule_json:string}>()).results;
 for(let s of schedules){
  let rule:Record<string,unknown>|null=null;try{let r=JSON.parse(s.rule_json);if(r&&typeof r==='object'&&!Array.isArray(r))rule=r}catch{}
  let once=rule?.kind==='once',interval=rule?.interval_seconds;
  let valid=once||(['interval','daily','weekly'].includes(String(rule?.kind))&&typeof interval==='number'&&Number.isSafeInteger(interval)&&interval>=900&&interval<=2592000&&(rule?.kind!=='daily'||interval===86400)&&(rule?.kind!=='weekly'||interval===604800));
  let args=[s.id,s.version,s.next_due,e.DEPLOYMENT_ID];
  if(!valid){await e.DB.batch([
   q(e,`INSERT OR IGNORE INTO schedule_runs SELECT s.id,s.version,s.next_due,?,'invalid_rule',0 FROM schedules s WHERE ${scheduleCurrent}`,t,...args),
   q(e,`UPDATE schedules AS s SET state='paused',version=version+1 WHERE ${scheduleCurrent}`,...args)
  ]);continue}
  let next=once?null:s.next_due+(Math.floor((t-s.next_due)/Number(interval))+1)*Number(interval),missed=t-s.next_due>120;
  let statements=[];
  if(!missed)statements.push(q(e,`INSERT OR IGNORE INTO jobs(id,schedule_id,schedule_version,post_id,account_id,group_id,occurrence_at,due_at,state,idempotency_key,updated_at) SELECT lower(hex(randomblob(4))||'-'||hex(randomblob(2))||'-'||hex(randomblob(2))||'-'||hex(randomblob(2))||'-'||hex(randomblob(6))),s.id,s.version,s.post_id,st.account_id,st.group_id,s.next_due,s.next_due,'queued',s.id||':'||s.next_due||':'||st.group_id,? FROM schedules s JOIN schedule_targets st ON st.schedule_id=s.id JOIN groups g ON g.id=st.group_id JOIN accounts a ON a.id=st.account_id WHERE ${scheduleCurrent} AND g.enabled=1 AND g.permission='allowed' AND g.removed_at IS NULL AND ${eligible(e)} AND a.revoked_at IS NULL ${deliveryConfig(e)?'AND '+pilotPayload(e,'s.post_id'):''}`,t,...args));
  let count=`(SELECT count(*) FROM jobs j WHERE j.schedule_id=s.id AND j.schedule_version=s.version AND j.occurrence_at=s.next_due)`;
  statements.push(q(e,`INSERT OR IGNORE INTO schedule_runs SELECT s.id,s.version,s.next_due,?,CASE WHEN ?=1 THEN 'missed' WHEN ${count}>0 THEN 'queued' ELSE 'no_targets' END,CASE WHEN ?=1 THEN 0 ELSE ${count} END FROM schedules s WHERE ${scheduleCurrent}`,t,missed?1:0,missed?1:0,...args));
  statements.push(q(e,`UPDATE schedules AS s SET next_due=? WHERE ${scheduleCurrent}`,next,...args));
  await e.DB.batch(statements);
 }
}
export async function queueHealth(e:Env){
 let t=now();let worker=await q(e,'SELECT heartbeat_at,expires_at FROM worker_lease WHERE deployment_id=?',e.DEPLOYMENT_ID).first<{heartbeat_at:number;expires_at:number}>();
 let queue=await q(e,`SELECT count(CASE WHEN state IN ('queued','retry_wait') AND due_at<=? THEN 1 END) AS due,MIN(CASE WHEN state IN ('queued','retry_wait') AND due_at<=? THEN due_at END) AS oldest_due_at,count(CASE WHEN state IN ('leased','sending') AND lease_until<=? THEN 1 END) AS expired_inflight,count(CASE WHEN state='uncertain' THEN 1 END) AS uncertain,count(CASE WHEN safe_error='MOCK_ONLY' THEN 1 END) AS simulated FROM jobs`,t,t,t).first();
 let scheduler=await q(e,"SELECT count(*) AS overdue FROM schedules WHERE state='active' AND next_due<=?",t).first();
 return {worker,worker_online:!!worker&&worker.expires_at>t,queue,scheduler,live_telegram:false,media_enabled:!!e.MEDIA,demo_enabled:mockMode(e),bot_pilot_enabled:!!liveConfig(e),owner_personal_delivery_enabled:!!personalConfig(e),bot_media_enabled:botMediaEnabled(e),owner_personal_media_enabled:personalMediaEnabled(e),as_of:t};
}

// Only the active fenced attempt may retrieve its own ready attachment, before send authorization.
export async function jobMedia(e:Env,job:string,instance:string,fence:number,attempt:string,media:unknown){
 await active(e);if(!mediaEnabled(e))fail('PERMISSION_DENIED',403,'Pilot media disabled');let t=now(),mid=uuid(media);
 let row=await q(e,`SELECT m.object_key,m.size_bytes,m.mime FROM media m WHERE m.id=? AND m.state='ready' AND EXISTS(SELECT 1 FROM jobs WHERE jobs.id=? AND EXISTS(SELECT 1 FROM post_media pm WHERE pm.post_id=jobs.post_id AND pm.media_id=m.id) AND jobs.state='sending' AND jobs.delivery_authorized_at IS NULL AND jobs.fence=? AND jobs.attempt_id=? AND jobs.lease_until>? AND ${targetAllowed(e)} AND ${pilotPayload(e,'jobs.post_id')} AND ${fenced})`,mid,job,fence,attempt,t,t,e.DEPLOYMENT_ID,instance,fence,t).first<{object_key:string;size_bytes:number;mime:string}>();
 if(!row||row.object_key!==`${e.DEPLOYMENT_ID}/media/${mid}`)fail('PERMISSION_DENIED',403,'Attachment not authorized');
 const object=await e.MEDIA!.get(row.object_key);if(!object||object.size!==row.size_bytes)fail('CONFLICT',409,'Stored attachment mismatch');
 const bytes=await object.arrayBuffer();if(bytes.byteLength!==row.size_bytes)fail('CONFLICT',409,'Stored attachment mismatch');
 return new Response(bytes,{headers:{'Content-Type':row.mime,'Cache-Control':'no-store','X-Content-Type-Options':'nosniff'}});
}

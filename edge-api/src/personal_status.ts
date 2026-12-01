import {Env,q} from './db.js';
import {fail,now} from './core.js';
const states=['missing','verified','unauthorized','identity_mismatch','unavailable','quarantined'];
const targets=['not_checked','owned','not_confirmed'];
export async function reportPersonalStatus(e:Env,instance:string,fence:number,b:Record<string,unknown>){
 if(e.OWNER_PERSONAL_MONITOR!=='true')fail('PERMISSION_DENIED',403,'Owner monitor disabled');
 if(Object.keys(b).some(k=>!['instance_id','fence','state','target_state'].includes(k))||typeof b.state!=='string'||!states.includes(b.state)||typeof b.target_state!=='string'||!targets.includes(b.target_state)||(b.state!=='verified'&&b.target_state!=='not_checked'))fail('INVALID_REQUEST',400,'Invalid health report');
 const t=now();
 const r=await q(e,`INSERT INTO owner_personal_status(deployment_id,generation,checked_at,state,target_state)
 SELECT ?,?,?,?,? WHERE EXISTS(SELECT 1 FROM worker_lease w JOIN deployment d ON d.id=w.deployment_id WHERE w.deployment_id=? AND w.instance_id=? AND w.generation=? AND w.expires_at>? AND d.mode='personal' AND d.paused=0)
 ON CONFLICT(deployment_id) DO UPDATE SET generation=excluded.generation,checked_at=excluded.checked_at,state=excluded.state,target_state=excluded.target_state RETURNING deployment_id`,e.DEPLOYMENT_ID,fence,t,b.state,b.target_state,e.DEPLOYMENT_ID,instance,fence,t).first();
 if(!r)fail('CONFLICT',409,'Worker lease unavailable');return {recorded:true};
}
export async function personalStatus(e:Env){
 if(e.OWNER_PERSONAL_MONITOR!=='true')return {state:'disabled',target_state:'not_checked'};
 const t=now();
 const r=await q(e,`SELECT s.state,s.target_state,s.checked_at FROM owner_personal_status s JOIN worker_lease w ON w.deployment_id=s.deployment_id JOIN deployment d ON d.id=s.deployment_id WHERE s.deployment_id=? AND s.generation=w.generation AND w.expires_at>? AND s.checked_at BETWEEN ? AND ? AND d.mode='personal' AND d.paused=0`,e.DEPLOYMENT_ID,t,t-420,t).first();
 return r??{state:'stale_or_unavailable',target_state:'not_checked'};
}

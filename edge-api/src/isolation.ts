import {Env,q} from './db.js';
import {fail} from './core.js';
// The entire database belongs to a single customer/deployment. A wrong binding
// must not reveal any customer data or mint credentials, even to a valid token.
export async function assertDeployment(e:Env){
 const d=await q(e,'SELECT count(*) AS total,MIN(id) AS actual FROM deployment').first<{total:number;actual:string|null}>();
 if(!d||d.total!==1||d.actual!==e.DEPLOYMENT_ID)fail('DEPLOYMENT_MISMATCH',503,'Deployment configuration requires owner review');
}
export function validSecret(s:unknown):s is string{return typeof s==='string'&&/^[a-f0-9]{64}$/.test(s)}

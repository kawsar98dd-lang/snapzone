import {Env,q} from './db.js';
import {fail,now} from './core.js';
export async function throttleAuth(e:Env,scope:'enroll'|'refresh'){
 const minute=Math.floor(now()/60),limit=scope==='enroll'?30:120;
 const row=await q(e,`INSERT INTO auth_throttle(scope,minute,attempts) VALUES(?,?,1)
 ON CONFLICT(scope) DO UPDATE SET minute=excluded.minute, attempts=CASE WHEN auth_throttle.minute<excluded.minute THEN 1 ELSE auth_throttle.attempts+1 END
 WHERE auth_throttle.minute<excluded.minute OR (auth_throttle.minute=excluded.minute AND auth_throttle.attempts<?) RETURNING attempts`,scope,minute,limit).first();
 if(!row)fail('RATE_LIMITED',429,'Authentication busy; retry later');
}
export function authToken(v:unknown){if(typeof v!=='string'||! /^[0-9a-f]{64}$/.test(v))return fail('AUTH_EXPIRED',401,'Invalid or expired credential');return v;}

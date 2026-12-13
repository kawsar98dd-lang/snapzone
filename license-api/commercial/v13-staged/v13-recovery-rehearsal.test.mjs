// Full actual SQL migrations + real WebCrypto + HTTP Request/Response.
// Local SQLite adapter and simulated Access identity/rate-limit only; NOT live Cloudflare.
import test from 'node:test';
import assert from 'node:assert/strict';
import {DatabaseSync} from 'node:sqlite';
import {readFileSync,readdirSync,mkdtempSync,rmSync} from 'node:fs';
import {tmpdir} from 'node:os';
import {join} from 'node:path';
import combinedAdmin from './primary-admin-entry.mjs';
import combinedCustomer from './primary-customer-entry.mjs';
import {Script} from 'node:vm';
import {bindD1TestArgs} from '../test/sqlite-bindings.mjs';
import {encode64} from '../src/lease-issuer.mjs';
import {proofBytes} from './project-license-core.mjs';
import admin from './project-admin-worker.mjs';
import worker from './project-license-worker.mjs';
import legacyAdmin from '../src/admin-worker.mjs';
import legacyWorker from '../src/customer-worker.mjs';
const owner='https://admin.example.test',origin='https://license.example.test',aud='a'.repeat(64),email='owner@example.test';
const now=()=>Math.floor(Date.now()/1000),uid=()=>crypto.randomUUID();
function applyStage(sql,dir,pattern,n){
 const base=new URL(dir,import.meta.url),names=readdirSync(base).filter(x=>pattern.test(x)).sort();assert.equal(names.length,n);
 for(const name of names)sql.exec(readFileSync(new URL(name,base),'utf8'));
}
async function setup(t,baselineOnly=false){
 const sql=new DatabaseSync(':memory:');t.after(()=>sql.close());sql.exec('PRAGMA foreign_keys=ON');
 applyStage(sql,'../migrations/',/^000[1-4]_.*\.sql$/,4);
 if(!baselineOnly)applyStage(sql,'./',/^000[5-9]_.*\.sql$/,5);
 const db={prepare(q){
  function bound(args){const stmt=()=>sql.prepare(q),params=()=>bindD1TestArgs(q,args);return{
   async first(){return stmt().get(...params())??null},
   async all(){return {results:stmt().all(...params())}},
   async run(){return {meta:{changes:Number(stmt().run(...params()).changes)}}}
  }}
  return {...bound([]),bind(...args){return bound(args)}};
 }};
 const signer=await crypto.subtle.generateKey({name:'ECDSA',namedCurve:'P-256'},true,['sign','verify']);
 const key=encode64(await crypto.subtle.exportKey('pkcs8',signer.privateKey));
 const env={COMMERCIAL_DB:db,ADMIN_ENABLED:'true',ADMIN_ORIGIN:owner,ADMIN_AUD:aud,ADMIN_EMAIL:email,PROJECT_ADMIN_ENABLED:'true',PROJECT_LEGACY_ISOLATION:'true',PROJECT_ACTIVATION_READY:'true',PROJECT_LICENSE_ENABLED:'true',PROJECT_LICENSE_ORIGIN:origin,PROJECT_GRANT_HMAC_HEX:'b'.repeat(64),PROJECT_IDENTITY_READY:'true',PROJECT_IDENTITY_HMAC_HEX:'d'.repeat(64),PROJECT_LEASE_SIGNER_PKCS8_B64URL:key,PROJECT_LEASE_KEY_ID:'fixture-key',PROJECT_RATE_LIMIT:{limit:async()=>({success:true})},CUSTOMER_ENABLED:'true',CUSTOMER_ORIGIN:origin,CUSTOMER_RATE_LIMIT:{limit:async()=>({success:true})},ACTIVATION_HMAC_HEX:'c'.repeat(64),LEASE_KEY_ID:'legacy-fixture',LEASE_SIGNER_PKCS8_B64URL:key};
 const ctx={access:{aud,getIdentity:async()=>({email})}};
 const call=(path,body,w=admin,override=env,auth=ctx)=>w.fetch(new Request(owner+path,body===undefined?{}:{method:'POST',headers:{'Content-Type':'application/json',Origin:owner,'X-NAP-Admin':'1'},body:JSON.stringify(body)}),override,auth);
 const client=(path,body,w=worker,override=env)=>w.fetch(new Request(origin+path,{method:'POST',headers:{'Content-Type':'application/json','CF-Connecting-IP':'192.0.2.1'},body:JSON.stringify(body)}),override);
 async function expect(r,status){assert.equal(r.status,status,await r.clone().text());return r.json();}
 async function project(p){
  await expect(await call('/admin/v2/projects',{projectId:p,label:p,gmailLabel:p+'@example.test',githubRepo:'fixture/'+p,operationalOrigin:'https://'+p+'.example.test',hostingLabel:'local test only'}),201);
  await expect(await call('/admin/v2/projects/'+p+'/status',{commandId:uid(),expectedStatus:'disabled',newStatus:'active'}),200);
  const b=await expect(await call('/admin/v2/projects/'+p+'/customers',{commandId:uid(),label:p,accountLimit:5,featureMask:31,expiresAt:now()+3600}),201);return b;
 }
 async function device(){
  const kp=await crypto.subtle.generateKey({name:'ECDSA',namedCurve:'P-256'},true,['sign','verify']);
  const spki=await crypto.subtle.exportKey('spki',kp.publicKey),fp=Buffer.from(await crypto.subtle.digest('SHA-256',spki)).toString('hex'),device=uid();
  async function proof(purpose,project,extra={}){
   const q={project,device,nonce:encode64(crypto.getRandomValues(new Uint8Array(32))),timestamp:now(),spki:encode64(spki),...extra};
   const tail=purpose==='activate'?Buffer.from(await crypto.subtle.digest('SHA-256',new TextEncoder().encode(q.code))).toString('hex'):purpose.startsWith('identity-')?q.slot+'\n'+q.identity:q.slot??'';
   q.signature=encode64(await crypto.subtle.sign({name:'ECDSA',hash:'SHA-256'},kp.privateKey,proofBytes(purpose,q,fp,tail)));return q;
  }
  return {device,fp,proof,kp,spki};
 }
 const grant=(p,b)=>call('/admin/v2/projects/'+p+'/activation-grants',{customer:b.customer,license:b.license});
 async function enroll(p,b,d){const g=await expect(await grant(p,b),201);const q=await d.proof('activate',p,{code:g.code});const r=await expect(await client('/v2/activate',q),201);assert.equal(r.binding.customer,b.customer);assert.equal(r.binding.project,p);return {g,q};}
 async function cmd(p,b,action,extra={}){
  const revision=sql.prepare('SELECT revision FROM commercial_licenses WHERE customer_id=?').get(b.customer).revision;
  return call('/admin/v2/projects/'+p+'/commands',{commandId:uid(),customer:b.customer,license:b.license,expectedRevision:revision,action,...extra});
 }
 return {sql,env,ctx,call,client,expect,project,device,grant,enroll,cmd,signer};
}
test('actual 0001–0008 migrations: two projects, real grant/activation/recovery, signed renew, replay and isolation',async t=>{
 const f=await setup(t),a=await f.project('one'),b=await f.project('two'),d=await f.device(),e=await f.device();
 const {g,q}=await f.enroll('one',a,d);
 await f.expect(await f.client('/v2/activate',q),403);
 await f.expect(await f.client('/v2/activate',await e.proof('activate','two',{code:g.code})),403);
 await f.enroll('two',b,e);
 const renewal=await d.proof('renew','one'),r=await f.expect(await f.client('/v2/renew',renewal),200),parts=r.lease.split('.');
 assert.equal(parts[0],'TGP2');const payload=Buffer.from(parts[2],'base64url');
 assert.equal(await crypto.subtle.verify({name:'ECDSA',hash:'SHA-256'},f.signer.publicKey,Buffer.from(parts[3],'base64url'),payload),true);
 const fields=payload.toString().split('\n');assert.equal(fields[4],'one');assert.equal(fields[5],a.customer);assert.equal(fields[9],renewal.nonce);assert.equal(fields[12],'5');
 await f.expect(await f.client('/v2/renew',renewal),403);
 await f.expect(await f.client('/v2/renew',await d.proof('renew','two')),403);
 const recovered=await f.expect(await f.client('/v2/recover',await d.proof('recover','one')),200);assert.equal(recovered.binding.license,a.license);
 const track=await f.expect(await f.call('/admin/v2/projects/one/tracking'),200);assert.equal(track.items[0].state,'redeemed');assert.ok(!JSON.stringify(track).includes(g.code));
 assert.deepEqual(f.sql.prepare('PRAGMA foreign_key_check').all(),[]);
});
test('actual slot and license lifecycle: package cap, downgrade, cleanup, suspend/resume, project disable, revoke and device replacement',async t=>{
 const f=await setup(t),a=await f.project('one'),b=await f.project('two'),d=await f.device(),e=await f.device();
 await f.enroll('one',a,d);await f.enroll('two',b,e);
 const slots=Array.from({length:6},uid);
 const slot=(device,p,action,id)=>device.proof('slot-'+action,p,{slot:id}).then(q=>f.client('/v2/slots/'+action,q));
 const rs=await Promise.all(slots.map(id=>slot(d,'one','allocate',id)));assert.equal(rs.filter(r=>r.status===200).length,5);
 const accepted=slots.filter((_,i)=>rs[i].status===200),rejected=slots.find((_,i)=>rs[i].status!==200);
 await f.expect(await slot(e,'two','allocate',uid()),200);
 await f.expect(await slot(d,'two','check',accepted[0]),403);
 await f.expect(await f.cmd('one',a,'package',{accountLimit:10,featureMask:31}),200);
 await f.expect(await slot(d,'one','allocate',rejected),200);
 await f.expect(await f.cmd('one',a,'package',{accountLimit:5,featureMask:31}),200);
 await f.expect(await slot(d,'one','check',accepted[0]),403);
 await f.expect(await slot(d,'one','release-request',rejected),200);
 const release={commandId:uid(),customer:a.customer,license:a.license,device:d.device,slot:rejected,cleanupConfirmed:true};
 await f.expect(await f.call('/admin/v2/projects/two/slot-release',release),409);
 await f.expect(await f.call('/admin/v2/projects/one/slot-release',release),200);
 await f.expect(await slot(d,'one','check',accepted[0]),200);
 await f.expect(await slot(d,'one','allocate',rejected),403);
 await f.expect(await f.cmd('one',a,'suspend'),200);
 await f.expect(await slot(d,'one','check',accepted[0]),403);
 await f.expect(await f.cmd('one',a,'resume'),200);
 await f.expect(await slot(d,'one','check',accepted[0]),200);
 await f.expect(await f.cmd('one',a,'renew',{expiresAt:now()+7200}),200);
 await f.expect(await f.call('/admin/v2/projects/one/status',{commandId:uid(),expectedStatus:'active',newStatus:'disabled'}),200);
 await f.expect(await f.client('/v2/renew',await d.proof('renew','one')),403);
 await f.expect(await f.client('/v2/renew',await e.proof('renew','two')),200);
 await f.expect(await f.call('/admin/v2/projects/one/status',{commandId:uid(),expectedStatus:'disabled',newStatus:'active'}),200);
 await f.expect(await f.cmd('one',a,'device_revoke',{device:d.device}),200);
 await f.expect(await f.client('/v2/recover',await d.proof('recover','one')),403);
 const replacement=await f.device();await f.enroll('one',a,replacement);
 await f.expect(await slot(replacement,'one','check',accepted[0]),403);
 await f.expect(await f.cmd('one',a,'revoke'),200);
 await f.expect(await f.client('/v2/renew',await replacement.proof('renew','one')),403);
 assert.deepEqual(f.sql.prepare('PRAGMA foreign_key_check').all(),[]);
});
test('legacy co-deployment isolation, owner receipt scope and dashboard security',async t=>{
 const f=await setup(t),a=await f.project('one');await f.project('two');
 const old=await f.expect(await f.call('/admin/v1/customers',{commandId:uid(),label:'legacy',accountLimit:5,featureMask:1,expiresAt:now()+3600},legacyAdmin),201);
 const rows=await f.expect(await f.call('/admin/v1/customers',undefined,legacyAdmin),200);
 assert.deepEqual(rows.rows.map(x=>x.customer_id),[old.customer]);
 await f.expect(await f.call('/admin/v1/customers/'+a.customer+'/audit',undefined,legacyAdmin),404);
 await f.expect(await f.call('/admin/v1/activation-grants',{customer:a.customer,license:a.license},legacyAdmin),404);
 const c={commandId:uid(),customer:a.customer,license:a.license,expectedRevision:1,action:'package',accountLimit:10,featureMask:31};
 await f.expect(await f.call('/admin/v1/commands',c,legacyAdmin),404);
 await f.expect(await f.call('/admin/v2/projects/two/commands',c),404);
 await f.expect(await f.call('/admin/v2/projects/one/commands',c),200);
 await f.expect(await f.call('/admin/v2/projects/two/receipt?kind=customer&id='+c.commandId),404);
 await f.expect(await f.call('/admin/v2/projects/one/receipt?kind=customer&id='+c.commandId),200);
 const legacy=await f.expect(await f.call('/admin/v2/legacy'),200);assert.deepEqual(legacy.items.map(x=>x.customer_id),[old.customer]);
 const page=await f.call('/admin/v2');assert.equal(page.status,200);assert.match(page.headers.get('Content-Security-Policy'),/script-src 'self'/);
 assert.equal((await f.call('/admin/v2',undefined,admin,f.env,{})).status,403);
 const js=await (await f.call('/admin/v2/app.js')).text();assert.doesNotThrow(()=>new Script(js));assert.doesNotMatch(js,/\.innerHTML\s*=/);
 const d=await f.device();await f.enroll('one',a,d);
 const n=encode64(crypto.getRandomValues(new Uint8Array(32))),ts=now();
 const payload=new TextEncoder().encode(['NAP1-DEVICE-RECOVER','native-autoposter-license',d.device,d.fp,n,String(ts)].join('\n'));
 const sig=encode64(await crypto.subtle.sign({name:'ECDSA',hash:'SHA-256'},d.kp.privateKey,payload));
 await f.expect(await f.client('/v1/recover',{device:d.device,nonce:n,timestamp:ts,spki:encode64(d.spki),signature:sig},legacyWorker),403);
});

test('online slot check returns live feature mask and revision, never stale lease policy',async t=>{
 const f=await setup(t),a=await f.project('one'),d=await f.device();
 await f.enroll('one',a,d);
 const id=uid(),slot=(action)=>d.proof('slot-'+action,'one',{slot:id}).then(q=>f.client('/v2/slots/'+action,q));
 await f.expect(await slot('allocate'),200);
 const before=await f.expect(await slot('check'),200);assert.equal(before.featureMask,31);
 await f.expect(await f.cmd('one',a,'package',{accountLimit:5,featureMask:1}),200);
 const after=await f.expect(await slot('check'),200);assert.equal(after.featureMask,1);assert.equal(after.revision,before.revision+1);
 await f.expect(await slot('release-request'),200);await f.expect(await slot('check'),403);
});

test('V13.9 actual identity binding: duplicate, mismatch, replay, project isolation, release and revocation',async t=>{
 const f=await setup(t),a=await f.project('one'),b=await f.project('two'),d=await f.device(),e=await f.device();
 await f.enroll('one',a,d);await f.enroll('two',b,e);
 const first=uid(),second=uid(),other=uid(),identity='1234567890123456789';
 for(const [dev,p,slot] of [[d,'one',first],[d,'one',second],[e,'two',other]])await f.expect(await f.client('/v2/slots/allocate',await dev.proof('slot-allocate',p,{slot})),200);
 const req=(dev,p,slot,act,ident=identity)=>dev.proof('identity-'+act,p,{slot,identity:ident}).then(q=>f.client('/v2/identity/'+act,q));
 await f.expect(await req(d,'one',first,'check'),403);
 const signed=await d.proof('identity-bind','one',{slot:first,identity});
 await f.expect(await f.client('/v2/identity/bind',signed),201-1);
 await f.expect(await f.client('/v2/identity/bind',signed),403);
 await f.expect(await req(d,'one',first,'bind'),200);
 await f.expect(await req(d,'one',first,'bind','123'),403);
 await f.expect(await req(d,'one',second,'bind'),403);
 await f.expect(await req(e,'two',other,'bind'),200);
 await f.expect(await req(d,'two',first,'check'),403);
 await f.expect(await req(d,'one',first,'check','123'),403);
 const ok=await f.expect(await req(d,'one',first,'check'),200);assert.equal(ok.featureMask,31);
 const tags=f.sql.prepare('SELECT identity_tag FROM commercial_v2_slot_identities').all();assert.equal(tags.length,2);assert.notEqual(tags[0].identity_tag,tags[1].identity_tag);assert.ok(!JSON.stringify(tags).includes(identity));
 await f.expect(await f.cmd('one',a,'package',{accountLimit:5,featureMask:1}),200);
 const changed=await f.expect(await req(d,'one',first,'check'),200);assert.equal(changed.featureMask,1);assert.equal(changed.revision,ok.revision+1);
 await f.expect(await f.client('/v2/slots/release-request',await d.proof('slot-release-request','one',{slot:first})),200);
 await f.expect(await req(d,'one',first,'check'),403);
 await f.expect(await f.call('/admin/v2/projects/one/slot-release',{commandId:uid(),customer:a.customer,license:a.license,device:d.device,slot:first,cleanupConfirmed:true}),200);
 await f.expect(await req(d,'one',second,'bind'),200);
 await f.expect(await f.cmd('one',a,'revoke'),200);
 await f.expect(await req(d,'one',second,'check'),403);
 await f.expect(await req(e,'two',other,'check'),200);
 assert.deepEqual(f.sql.prepare('PRAGMA foreign_key_check').all(),[]);
});

test('V13.9.4 combined primary entries default closed and preserve old routes',async t=>{
 const f=await setup(t),old={...f.env,PROJECT_LEGACY_ISOLATION:'true'},on={...old,PROJECT_COEXISTENCE_READY:'true'};
 const a=await f.project('one');
 await f.expect(await f.call('/admin/v2/overview',undefined,combinedAdmin,old),503);
 await f.expect(await f.call('/admin/v2/overview',undefined,combinedAdmin,{...on,PROJECT_LEGACY_ISOLATION:'false'}),503);
 await f.expect(await f.call('/admin/v2/overview',undefined,combinedAdmin,on,{}),403);
 await f.expect(await f.call('/admin/v2/overview',undefined,combinedAdmin,on),200);
 const legacy=await f.expect(await f.call('/admin/v1/customers',undefined,combinedAdmin,on),200);
 assert.ok(!legacy.rows.some(x=>x.customer_id===a.customer));
 await f.expect(await f.client('/v2/activate',{},combinedCustomer,old),503);
 await f.expect(await f.client('/v2/activate',{},combinedCustomer,{...on,PROJECT_LEGACY_ISOLATION:'false'}),503);
 await f.expect(await f.client('/admin/v2/projects',{},combinedCustomer,on),404);
 const dev=await f.device(),g=await f.expect(await f.grant('one',a),201);
 await f.expect(await f.client('/v2/activate',await dev.proof('activate','one',{code:g.code}),combinedCustomer,on),201);
 await f.expect(await f.client('/v2/renew',await dev.proof('renew','one'),combinedCustomer,on),200);
 await f.expect(await f.client('/v2/renew',await dev.proof('renew','one'),combinedCustomer,old),503);
 await f.expect(await f.call('/admin/v1/customers',undefined,combinedAdmin,old),200);
});
test('V13.9.4 offline backup recovery rehearsal: populated legacy rows survive 0005–0009, restore to separate SQLite',async t=>{
 const f=await setup(t,true),v1={...f.env,PROJECT_LEGACY_ISOLATION:'false'};
 const old=await f.expect(await f.call('/admin/v1/customers',{commandId:uid(),label:'local recovery fixture',accountLimit:5,featureMask:1,expiresAt:now()+3600},legacyAdmin,v1),201);
 await f.expect(await f.call('/admin/v1/activation-grants',{customer:old.customer,license:old.license},legacyAdmin,v1),201);
 const names=f.sql.prepare("SELECT name FROM sqlite_schema WHERE type='table' AND name LIKE 'commercial_%' ORDER BY name").all().map(x=>x.name);
 const snapshot=db=>names.map(n=>[n,db.prepare('SELECT * FROM "'+n+'"').all().map(r=>JSON.stringify(r)).sort()]);
 const before=snapshot(f.sql),dir=mkdtempSync(join(tmpdir(),'tgp-recovery-')),backup=join(dir,'baseline.sqlite');
 t.after(()=>rmSync(dir,{recursive:true,force:true}));
 f.sql.prepare('VACUUM INTO ?').run(backup);
 const restored=new DatabaseSync(backup);t.after(()=>restored.close());
 assert.deepEqual(snapshot(restored),before);assert.equal(restored.prepare('PRAGMA integrity_check').get().integrity_check,'ok');
 applyStage(f.sql,'./',/^000[5-9]_.*\.sql$/,5);
 assert.deepEqual(snapshot(f.sql),before);assert.deepEqual(f.sql.prepare('PRAGMA foreign_key_check').all(),[]);
 const scoped=await f.project('one');assert.notEqual(scoped.customer,old.customer);
 const v2off={...f.env,PROJECT_COEXISTENCE_READY:'false',PROJECT_LEGACY_ISOLATION:'true'};
 await f.expect(await f.call('/admin/v2/overview',undefined,combinedAdmin,v2off),503);
 const oldList=await f.expect(await f.call('/admin/v1/customers',undefined,combinedAdmin,v2off),200);
 assert.deepEqual(oldList.rows.map(x=>x.customer_id),[old.customer]);
 assert.deepEqual(snapshot(restored),before);
 assert.equal(restored.prepare("SELECT count(*) AS n FROM sqlite_schema WHERE name='commercial_projects'").get().n,0);
 assert.deepEqual(restored.prepare('PRAGMA foreign_key_check').all(),[]);
});

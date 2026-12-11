import {test} from 'node:test';
import assert from 'node:assert/strict';
import {DatabaseSync} from 'node:sqlite';
import {readFileSync} from 'node:fs';
import {randomUUID} from 'node:crypto';
import {bindD1TestArgs} from './sqlite-bindings.mjs';
import {createDisabledPlan} from '../src/deployment-plan.mjs';
import admin from '../src/admin-worker.mjs';
import customer from '../src/customer-worker.mjs';
import {activationProofBytes} from '../src/activation.mjs';
import {recoveryProofBytes} from '../src/device-recovery.mjs';
import {encode64,proofBytes} from '../src/lease-issuer.mjs';

// Local integration only: actual Worker handlers and SQLite migrations,
// synthetic Access context and ephemeral test keys. No network or deployment.
test('generated plan to admin grant, activation, recovery, signed renewal and revoke',async t=>{
  const sql=new DatabaseSync(':memory:');t.after(()=>sql.close());sql.exec('PRAGMA foreign_keys=ON');
  for(const n of ['0001_control_plane.sql','0002_lease_issuance.sql','0003_activation_grants.sql','0004_admin_commands.sql'])
    sql.exec(readFileSync(new URL('../migrations/'+n,import.meta.url),'utf8'));
  const db={prepare(q){return{bind(...args){return{
    async first(){return sql.prepare(q).get(...bindD1TestArgs(q,args))??null},
    async all(){return {results:sql.prepare(q).all(...bindD1TestArgs(q,args))}}
  }}}}};
  const keys=await crypto.subtle.generateKey({name:'ECDSA',namedCurve:'P-256'},true,['sign','verify']);
  const deviceKeys=await crypto.subtle.generateKey({name:'ECDSA',namedCurve:'P-256'},false,['sign','verify']);
  const hex=b=>Buffer.from(b).toString('hex');
  const now=()=>Math.floor(Date.now()/1000);
  const nonce=()=>encode64(crypto.getRandomValues(new Uint8Array(32)));
  const meta={adminOrigin:'https://admin.nap-fixture.org',customerOrigin:'https://customer.nap-fixture.org',databaseId:randomUUID(),accessAudience:'a'.repeat(64),leaseKeyId:'fixture',leasePublicSpki:encode64(await crypto.subtle.exportKey('spki',keys.publicKey)),databaseName:'nap-commercial-test-fixture',adminEmail:'owner@nap-fixture.org',rateLimitNamespace:'1001'};
  const plan=await createDisabledPlan(meta),hmac=hex(crypto.getRandomValues(new Uint8Array(32)));
  const ae={...plan.admin.vars,COMMERCIAL_DB:db,ACTIVATION_HMAC_HEX:hmac};
  const ce={...plan.customer.vars,COMMERCIAL_DB:db,ACTIVATION_HMAC_HEX:hmac,LEASE_SIGNER_PKCS8_B64URL:encode64(await crypto.subtle.exportKey('pkcs8',keys.privateKey)),CUSTOMER_RATE_LIMIT:{limit:async()=>({success:true})}};
  const ctx={access:{aud:meta.accessAudience,getIdentity:async()=>({email:meta.adminEmail})}};
  const ar=(path,body,env=ae,context=ctx)=>admin.fetch(new Request(meta.adminOrigin+path,body===undefined?{}:{method:'POST',headers:{'Content-Type':'application/json',Origin:meta.adminOrigin,'X-NAP-Admin':'1'},body:JSON.stringify(body)}),env,context);
  const cr=(path,body,env=ce)=>customer.fetch(new Request(meta.customerOrigin+path,{method:'POST',headers:{'Content-Type':'application/json','CF-Connecting-IP':'192.0.2.10'},body:JSON.stringify(body)}),env);
  const input={commandId:randomUUID(),label:'local fixture',accountLimit:10,featureMask:7,expiresAt:now()+3600};
  assert.equal((await ar('/admin/v1/customers',input)).status,503);
  assert.equal((await cr('/v1/activate',{})).status,503);
  // Enable only the ephemeral fixture, never the generated configuration.
  const a={...ae,ADMIN_ENABLED:'true'},c={...ce,CUSTOMER_ENABLED:'true'};
  assert.equal((await ar('/admin/v1/customers',input,a,{})).status,403);
  const made=await ar('/admin/v1/customers',input,a);assert.equal(made.status,201);
  const {customer:tenant,license}=await made.json();
  const grant=await ar('/admin/v1/activation-grants',{customer:tenant,license},a);assert.equal(grant.status,201);
  const {code}=await grant.json();
  const device=randomUUID(),spki=await crypto.subtle.exportKey('spki',deviceKeys.publicKey);
  const fingerprint=hex(await crypto.subtle.digest('SHA-256',spki));
  const sign=async bytes=>encode64(await crypto.subtle.sign({name:'ECDSA',hash:'SHA-256'},deviceKeys.privateKey,bytes));
  const q={code,device,nonce:nonce(),timestamp:now(),spki:encode64(spki)};
  q.signature=await sign(activationProofBytes(q,fingerprint,hex(await crypto.subtle.digest('SHA-256',new TextEncoder().encode(code)))));
  assert.equal((await cr('/v1/activate',q,c)).status,201);
  assert.equal((await cr('/v1/activate',q,c)).status,403);
  const recovery={device,nonce:nonce(),timestamp:now(),spki:q.spki};
  recovery.signature=await sign(recoveryProofBytes(recovery,fingerprint));
  const recovered=await cr('/v1/recover',recovery,c);assert.equal(recovered.status,200);
  assert.deepEqual((await recovered.json()).binding,{customer:tenant,license,device,fingerprint});
  async function renew(){
    const r={customer:tenant,license,device,nonce:nonce(),timestamp:now(),spki:q.spki};
    r.signature=await sign(proofBytes(r,fingerprint));return cr('/v1/renew',r,c);
  }
  const renewed=await renew();assert.equal(renewed.status,200);
  const [version,kid,payload,sig]=(await renewed.json()).lease.split('.');
  assert.equal(version,'NAP1');assert.equal(kid,meta.leaseKeyId);
  assert.ok(await crypto.subtle.verify({name:'ECDSA',hash:'SHA-256'},keys.publicKey,Buffer.from(sig,'base64url'),Buffer.from(payload,'base64url')));
  const values=Buffer.from(payload,'base64url').toString().split('\n');
  assert.deepEqual(values.slice(4,8),[tenant,license,device,fingerprint]);assert.deepEqual(values.slice(10,12),['10','7']);
  const changed=await ar('/admin/v1/commands',{commandId:randomUUID(),customer:tenant,license,expectedRevision:1,action:'package',accountLimit:5,featureMask:1},a);assert.equal(changed.status,200);
  const next=await renew();assert.equal(next.status,200);
  const nextValues=Buffer.from((await next.json()).lease.split('.')[2],'base64url').toString().split('\n');assert.deepEqual(nextValues.slice(10,12),['5','1']);
  const revoked=await ar('/admin/v1/commands',{commandId:randomUUID(),customer:tenant,license,expectedRevision:2,action:'device_revoke',device},a);assert.equal(revoked.status,200);
  assert.equal((await renew()).status,403);assert.equal((await cr('/v1/recover',recovery,c)).status,403);
  assert.equal(sql.prepare('SELECT count(*) AS n FROM commercial_lease_issuances').get().n,2);
  assert.equal(sql.prepare('PRAGMA integrity_check').get().integrity_check,'ok');assert.deepEqual(sql.prepare('PRAGMA foreign_key_check').all(),[]);
});

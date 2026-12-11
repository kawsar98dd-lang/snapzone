import {test} from 'node:test';
import assert from 'node:assert/strict';
import {mkdtempSync,writeFileSync,rmSync,symlinkSync} from 'node:fs';
import {tmpdir} from 'node:os';
import {join} from 'node:path';
import {randomUUID} from 'node:crypto';
import {createDisabledPlan} from '../src/deployment-plan.mjs';
import {verifyDisabledPlan} from '../scripts/verify-disabled-plan.mjs';
async function fixture(t){
  const dir=mkdtempSync(join(tmpdir(),'nap-review-'));t.after(()=>rmSync(dir,{recursive:true,force:true}));
  const keys=await crypto.subtle.generateKey({name:'ECDSA',namedCurve:'P-256'},true,['sign','verify']);
  const input={adminOrigin:'https://admin.nap-fixture.org',customerOrigin:'https://customer.nap-fixture.org',databaseId:randomUUID(),accessAudience:'a'.repeat(64),leaseKeyId:'fixture',leasePublicSpki:Buffer.from(await crypto.subtle.exportKey('spki',keys.publicKey)).toString('base64url'),databaseName:'nap-commercial-test-fixture',adminEmail:'owner@nap-fixture.org',rateLimitNamespace:'1001'};
  const plan=await createDisabledPlan(input);
  const names={admin:'wrangler.admin.disabled.json',customer:'wrangler.customer.disabled.json',android:'android-public-review.json'};
  const save=(role,value)=>writeFileSync(join(dir,names[role]),JSON.stringify(value));
  for(const role of Object.keys(names))save(role,plan[role]);
  return {input,dir,plan,names,save};
}
test('all three review files match one metadata input',async t=>{
  const {input,dir}=await fixture(t);assert.equal(await verifyDisabledPlan(input,dir),true);
  await assert.rejects(verifyDisabledPlan({...input,databaseId:randomUUID()},dir));
});
test('reject changed D1, origin, release flags, public trust and injected settings',async t=>{
  const {input,dir,plan,save}=await fixture(t);
  const mutations=[['admin',p=>{p.d1_databases[0].database_id=randomUUID()}],['admin',p=>{p.vars.ADMIN_ENABLED='true'}],['admin',p=>{p.access={dev:{identity:{email:'bad@nap-fixture.org'}}}}],['customer',p=>{p.vars.CUSTOMER_ORIGIN='https://other.nap-fixture.org'}],['customer',p=>{p.vars.CUSTOMER_ENABLED='true'}],['customer',p=>{p.vars.ACTIVATION_HMAC_HEX='not-a-real-key'}],['android',p=>{p.nativeLoginEnabled=true}],['android',p=>{p.ownedTextEnabled=true}],['android',p=>{p.ownedMediaEnabled=true}],['android',p=>{p.publicSpki='wrong'}]];
  for(const [role,change] of mutations){const altered=structuredClone(plan[role]);change(altered);save(role,altered);await assert.rejects(verifyDisabledPlan(input,dir));save(role,plan[role]);}
  assert.equal(await verifyDisabledPlan(input,dir),true);
});
test('reject missing, oversized and symlinked review files',async t=>{
  const {input,dir,names,plan}=await fixture(t),path=join(dir,names.android);
  rmSync(path);await assert.rejects(verifyDisabledPlan(input,dir));
  writeFileSync(path,' '.repeat(8193));await assert.rejects(verifyDisabledPlan(input,dir));
  rmSync(path);const target=join(dir,'other.json');writeFileSync(target,JSON.stringify(plan.android));symlinkSync(target,path);await assert.rejects(verifyDisabledPlan(input,dir));
});

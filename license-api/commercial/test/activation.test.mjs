import {bindD1TestArgs} from "./sqlite-bindings.mjs";
import {test} from "node:test";
import assert from "node:assert/strict";
import {DatabaseSync} from "node:sqlite";
import {readFileSync} from "node:fs";
import {randomUUID} from "node:crypto";
import {createActivationGrant,redeemActivation,activationProofBytes} from "../src/activation.mjs";
import {encode64,issueLease,proofBytes} from "../src/lease-issuer.mjs";
const now=1800000000,clock=()=>now;
const hex=b=>Buffer.from(b).toString("hex");
async function fixture(t) {
  const sql=new DatabaseSync(":memory:");t.after(()=>sql.close());
  sql.exec("PRAGMA foreign_keys=ON");
  for(const name of ["0001_control_plane.sql","0002_lease_issuance.sql","0003_activation_grants.sql"])
    sql.exec(readFileSync(new URL("../migrations/"+name,import.meta.url),"utf8"));
  const db={prepare(query){return{bind(...args){return{async first(){return sql.prepare(query).get(...bindD1TestArgs(query,args))??null}}}}}};
  const customer=randomUUID(),license=randomUUID();
  sql.prepare("INSERT INTO commercial_customers VALUES(?,?,?,?)").run(customer,"fixture","active",now-100);
  sql.prepare("INSERT INTO commercial_licenses VALUES(?,?,?,?,?,?,?,?)").run(customer,license,10,7,"active",1,now-100,now+3600);
  const hmac=await crypto.subtle.generateKey({name:"HMAC",hash:"SHA-256",length:256},false,["sign"]);
  const keys=await crypto.subtle.generateKey({name:"ECDSA",namedCurve:"P-256"},false,["sign","verify"]);
  const spki=await crypto.subtle.exportKey("spki",keys.publicKey),fingerprint=hex(await crypto.subtle.digest("SHA-256",spki));
  const device=randomUUID();
  async function request(code,overrides={}) {
    const q={code,device,nonce:encode64(crypto.getRandomValues(new Uint8Array(32))),timestamp:now,spki:encode64(spki),...overrides};
    const codeHash=hex(await crypto.subtle.digest("SHA-256",new TextEncoder().encode(q.code)));
    q.signature=encode64(await crypto.subtle.sign({name:"ECDSA",hash:"SHA-256"},keys.privateKey,activationProofBytes(q,fingerprint,codeHash)));
    return q;
  }
  return {sql,db,hmac,keys,spki,fingerprint,customer,license,device,request,
    grant:()=>createActivationGrant(db,hmac,customer,license,clock),redeem:(q,c=clock)=>redeemActivation(db,hmac,q,c)};
}
const count=(f,table)=>f.sql.prepare("SELECT count(*) AS n FROM "+table).get().n;
test("grant, proof, atomic enrollment, audit and signed renewal",async t=>{
  const f=await fixture(t),g=await f.grant();
  assert.equal(g.expiresAt,now+900);
  const binding=await f.redeem(await f.request(g.code));
  assert.deepEqual(binding,{customer:f.customer,license:f.license,device:f.device,fingerprint:f.fingerprint});
  assert.equal(count(f,"commercial_devices"),1);
  assert.equal(count(f,"commercial_activation_redemptions"),1);
  assert.equal(count(f,"commercial_audit"),3);
  const stored=f.sql.prepare("SELECT * FROM commercial_activation_codes").get();
  assert.equal(stored.consumed_device_id,f.device);
  assert.equal(stored.consumed_at,now);
  assert.match(stored.code_digest,/^[a-f0-9]{64}$/);
  assert.ok(!JSON.stringify(stored).includes(g.code));
  const q={customer:f.customer,license:f.license,device:f.device,nonce:encode64(crypto.getRandomValues(new Uint8Array(32))),timestamp:now,spki:encode64(f.spki)};
  q.signature=encode64(await crypto.subtle.sign({name:"ECDSA",hash:"SHA-256"},f.keys.privateKey,proofBytes(q,f.fingerprint)));
  const signer=await crypto.subtle.generateKey({name:"ECDSA",namedCurve:"P-256"},false,["sign","verify"]);
  const lease=await issueLease(f.db,signer.privateKey,"fixture",q,clock);
  assert.deepEqual(Buffer.from(lease.split(".")[2],"base64url").toString().split("\n").slice(10,12),["10","7"]);
});
test("concurrent redemption permits only one device and one consumed code",async t=>{
  const f=await fixture(t),g=await f.grant(),q=await f.request(g.code);
  const result=await Promise.allSettled([f.redeem(q),f.redeem(q)]);
  assert.equal(result.filter(x=>x.status==="fulfilled").length,1);
  assert.equal(count(f,"commercial_devices"),1);
  assert.equal(count(f,"commercial_activation_redemptions"),1);
  await assert.rejects(f.grant(),/ACTIVATION_DENIED/);
});
test("tampered proof, wrong code and stale request leave grant unused",async t=>{
  const f=await fixture(t),g=await f.grant(),q=await f.request(g.code);
  await assert.rejects(f.redeem({...q,device:randomUUID()}),/ACTIVATION_DENIED/);
  await assert.rejects(f.redeem(await f.request("NAP-A1."+encode64(new Uint8Array(32)))),/ACTIVATION_DENIED/);
  await assert.rejects(f.redeem(await f.request(g.code,{timestamp:now-61})),/ACTIVATION_DENIED/);
  assert.equal(count(f,"commercial_devices"),0);
  assert.equal(f.sql.prepare("SELECT consumed_at FROM commercial_activation_codes").get().consumed_at,null);
});
test("expiry and package revision invalidate outstanding grants",async t=>{
  const f=await fixture(t),g=await f.grant();
  await assert.rejects(f.redeem(await f.request(g.code,{timestamp:now+900}),()=>now+900),/ACTIVATION_DENIED/);
  f.sql.prepare("UPDATE commercial_licenses SET revision=2,account_limit=5 WHERE customer_id=?").run(f.customer);
  await assert.rejects(f.redeem(await f.request(g.code)),/ACTIVATION_DENIED/);
  const next=await f.grant();await f.redeem(await f.request(next.code));
  assert.equal(count(f,"commercial_devices"),1);
});
test("old unused code cannot enroll after device revocation",async t=>{
  const f=await fixture(t),old=await f.grant(),used=await f.grant();
  await f.redeem(await f.request(used.code));
  f.sql.prepare("UPDATE commercial_devices SET revoked_at=?").run(now+1);
  await assert.rejects(f.redeem(await f.request(old.code,{device:randomUUID()})),/ACTIVATION_DENIED/);
  assert.equal(count(f,"commercial_devices"),1);
  assert.equal(count(f,"commercial_activation_redemptions"),1);
});
test("trigger failure rolls back enrollment, receipt and code consumption",async t=>{
  const f=await fixture(t),g=await f.grant();
  f.sql.exec("CREATE TRIGGER fixture_audit_failure BEFORE INSERT ON commercial_audit WHEN NEW.action='device_enrolled' BEGIN SELECT RAISE(ABORT,'fixture'); END;");
  await assert.rejects(f.redeem(await f.request(g.code)),/ACTIVATION_DENIED/);
  assert.equal(count(f,"commercial_devices"),0);
  assert.equal(count(f,"commercial_activation_redemptions"),0);
  assert.equal(count(f,"commercial_audit"),1);
  assert.equal(f.sql.prepare("SELECT consumed_at FROM commercial_activation_codes").get().consumed_at,null);
});
test("inactive customer cannot receive or redeem a grant",async t=>{
  const f=await fixture(t),g=await f.grant();
  f.sql.prepare("UPDATE commercial_customers SET status='suspended'").run();
  await assert.rejects(f.grant(),/ACTIVATION_DENIED/);
  await assert.rejects(f.redeem(await f.request(g.code)),/ACTIVATION_DENIED/);
  assert.equal(count(f,"commercial_devices"),0);
});

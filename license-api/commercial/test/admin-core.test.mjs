import {bindD1TestArgs} from "./sqlite-bindings.mjs";
import {test} from "node:test";
import assert from "node:assert/strict";
import {DatabaseSync} from "node:sqlite";
import {readFileSync} from "node:fs";
import {randomUUID} from "node:crypto";
import {createCustomer,changeCustomer,listCustomers} from "../src/admin-core.mjs";
import {createActivationGrant,redeemActivation,activationProofBytes} from "../src/activation.mjs";
import {encode64} from "../src/lease-issuer.mjs";
const now=1800000000,clock=()=>now;
function fixture(t){
  const sql=new DatabaseSync(":memory:");t.after(()=>sql.close());sql.exec("PRAGMA foreign_keys=ON");
  for(const name of ["0001_control_plane.sql","0002_lease_issuance.sql","0003_activation_grants.sql","0004_admin_commands.sql"])
    sql.exec(readFileSync(new URL("../migrations/"+name,import.meta.url),"utf8"));
  const db={prepare(q){return{bind(...args){return{
    async first(){return sql.prepare(q).get(...bindD1TestArgs(q,args))??null},
    async all(){return {results:sql.prepare(q).all(...bindD1TestArgs(q,args))}}
  }}}}};
  const create=(overrides={})=>createCustomer(db,{commandId:randomUUID(),label:"fixture",accountLimit:10,featureMask:7,expiresAt:now+3600,...overrides},clock);
  const change=(b,action,extra={},rev=b.revision)=>changeCustomer(db,{commandId:randomUUID(),customer:b.customer,license:b.license,expectedRevision:rev,action,...extra},clock);
  const count=table=>sql.prepare("SELECT count(*) AS n FROM "+table).get().n;
  return {sql,db,create,change,count};
}
test("create customer and license atomically; bounded listing",async t=>{
  const f=fixture(t),a=await f.create(),b=await f.create({accountLimit:30});
  assert.equal(a.revision,1);assert.equal(f.count("commercial_customers"),2);assert.equal(f.count("commercial_audit"),4);
  const page=await listCustomers(f.db,{limit:1});
  assert.equal(page.rows.length,1);assert.ok(page.next);
  const second=await listCustomers(f.db,{after:page.next,limit:1});
  assert.equal(second.rows.length,1);assert.equal(second.next,null);
  assert.notEqual(second.rows[0].customer_id,page.rows[0].customer_id);
  assert.deepEqual(new Set([a.customer,b.customer]),new Set([page.rows[0].customer_id,second.rows[0].customer_id]));
  assert.equal(Object.hasOwn(page.rows[0],"key_fingerprint"),false);
});
test("package changes, renewal and stale revisions",async t=>{
  const f=fixture(t),a=await f.create();
  const b=await f.change(a,"package",{accountLimit:5,featureMask:1});
  assert.equal(b.revision,2);
  await assert.rejects(f.change(a,"package",{accountLimit:30,featureMask:31}),/ADMIN_COMMAND_DENIED/);
  const c=await f.change(b,"renew",{expiresAt:now+7200});
  assert.equal(c.revision,3);
  await assert.rejects(f.change(c,"renew",{expiresAt:now+5000}),/ADMIN_COMMAND_DENIED/);
  const row=(await listCustomers(f.db)).rows[0];
  assert.equal(row.account_limit,5);assert.equal(row.feature_mask,1);assert.equal(row.expires_at,now+7200);
});
test("suspend and resume invalidate outstanding grant revision",async t=>{
  const f=fixture(t),a=await f.create();
  const key=await crypto.subtle.generateKey({name:"HMAC",hash:"SHA-256",length:256},false,["sign"]);
  const grant=await createActivationGrant(f.db,key,a.customer,a.license,clock);
  const b=await f.change(a,"suspend");const c=await f.change(b,"resume");
  assert.equal(c.revision,3);
  const pair=await crypto.subtle.generateKey({name:"ECDSA",namedCurve:"P-256"},false,["sign","verify"]);
  const spki=await crypto.subtle.exportKey("spki",pair.publicKey);
  const hex=bytes=>Buffer.from(bytes).toString("hex");
  const fingerprint=hex(await crypto.subtle.digest("SHA-256",spki));
  const q={code:grant.code,device:randomUUID(),nonce:encode64(crypto.getRandomValues(new Uint8Array(32))),timestamp:now,spki:encode64(spki)};
  const codeHash=hex(await crypto.subtle.digest("SHA-256",new TextEncoder().encode(q.code)));
  q.signature=encode64(await crypto.subtle.sign({name:"ECDSA",hash:"SHA-256"},pair.privateKey,activationProofBytes(q,fingerprint,codeHash)));
  await assert.rejects(redeemActivation(f.db,key,q,clock),/ACTIVATION_DENIED/);
  assert.equal(f.count("commercial_devices"),0);
});
test("device revoke scoped and license revoke irreversible",async t=>{
  const f=fixture(t),a=await f.create(),b=await f.create(),device=randomUUID();
  f.sql.prepare("INSERT INTO commercial_devices VALUES(?,?,?,?,?,NULL)").run(a.customer,a.license,device,"a".repeat(64),now-1);
  await assert.rejects(f.change(b,"device_revoke",{device}),/ADMIN_COMMAND_DENIED/);
  const rev=await f.change(a,"device_revoke",{device});
  assert.equal(f.sql.prepare("SELECT revoked_at FROM commercial_devices").get().revoked_at,now);
  await assert.rejects(f.change(rev,"device_revoke",{device}),/ADMIN_COMMAND_DENIED/);
  const closed=await f.change(rev,"revoke");
  await assert.rejects(f.change(closed,"renew",{expiresAt:now+8000}),/ADMIN_COMMAND_DENIED/);
  assert.equal(f.sql.prepare("SELECT status FROM commercial_licenses WHERE customer_id=?").get(a.customer).status,"revoked");
});
test("duplicate command or cross-tenant license refused",async t=>{
  const f=fixture(t),commandId=randomUUID(),a=await f.create({commandId}),b=await f.create();
  await assert.rejects(f.create({commandId}),/ADMIN_COMMAND_DENIED/);
  await assert.rejects(f.change({...a,license:b.license},"suspend"),/ADMIN_COMMAND_DENIED/);
  assert.equal(f.count("commercial_customers"),2);assert.equal(f.count("commercial_admin_commands"),2);
});
test("parallel changes with same revision commit at most once",async t=>{
  const f=fixture(t),a=await f.create();
  const results=await Promise.allSettled([f.change(a,"package",{accountLimit:5,featureMask:1}),f.change(a,"package",{accountLimit:30,featureMask:31})]);
  assert.equal(results.filter(x=>x.status==="fulfilled").length,1);
  assert.equal(f.count("commercial_admin_commands"),2);assert.equal(f.count("commercial_audit"),3);
});
test("audit failure rolls back change and command; receipts immutable",async t=>{
  const f=fixture(t),a=await f.create();
  f.sql.exec("CREATE TRIGGER fixture_failure BEFORE INSERT ON commercial_audit WHEN NEW.action='license_changed' BEGIN SELECT RAISE(ABORT,'fixture'); END;");
  await assert.rejects(f.change(a,"package",{accountLimit:5,featureMask:1}),/ADMIN_COMMAND_DENIED/);
  assert.equal(f.count("commercial_admin_commands"),1);
  assert.equal(f.sql.prepare("SELECT revision FROM commercial_licenses").get().revision,1);
  assert.throws(()=>f.sql.exec("DELETE FROM commercial_audit"));
  assert.throws(()=>f.sql.exec("UPDATE commercial_admin_commands SET action='renew'"));
});
test("invalid packages, unexpected fields and malformed pagination rejected",async t=>{
  const f=fixture(t);
  await assert.rejects(f.create({accountLimit:12}),/ADMIN_COMMAND_DENIED/);
  await assert.rejects(f.create({featureMask:32}),/ADMIN_COMMAND_DENIED/);
  await assert.rejects(f.create({telegramSession:"not allowed"}),/ADMIN_COMMAND_DENIED/);
  await assert.rejects(listCustomers(f.db,{limit:51}),/ADMIN_COMMAND_DENIED/);
  assert.equal(f.count("commercial_customers"),0);
});

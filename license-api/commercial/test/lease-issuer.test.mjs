import {bindD1TestArgs} from "./sqlite-bindings.mjs";
import {test} from "node:test";
import assert from "node:assert/strict";
import {DatabaseSync} from "node:sqlite";
import {readFileSync} from "node:fs";
import {randomUUID} from "node:crypto";
import {issueLease,proofBytes,encode64} from "../src/lease-issuer.mjs";

const now=1800000000;
const fixed=()=>now;
const decode=s=>Buffer.from(s,"base64url");
async function fixture(t) {
  const sql=new DatabaseSync(":memory:");
  t.after(()=>sql.close());
  sql.exec("PRAGMA foreign_keys=ON");
  for(const name of ["0001_control_plane.sql","0002_lease_issuance.sql"])
    sql.exec(readFileSync(new URL("../migrations/"+name,import.meta.url),"utf8"));
  const db={prepare(query){return{bind(...args){return{async first(){return sql.prepare(query).get(...bindD1TestArgs(query,args))??null}}}}}};
  const device=await crypto.subtle.generateKey({name:"ECDSA",namedCurve:"P-256"},false,["sign","verify"]);
  const issuer=await crypto.subtle.generateKey({name:"ECDSA",namedCurve:"P-256"},false,["sign","verify"]);
  const spki=await crypto.subtle.exportKey("spki",device.publicKey);
  const fingerprint=Buffer.from(await crypto.subtle.digest("SHA-256",spki)).toString("hex");
  const binding={customer:randomUUID(),license:randomUUID(),device:randomUUID()};
  sql.prepare("INSERT INTO commercial_customers VALUES(?,?,?,?)").run(binding.customer,"fixture","active",now-100);
  sql.prepare("INSERT INTO commercial_licenses VALUES(?,?,?,?,?,?,?,?)").run(binding.customer,binding.license,15,7,"active",1,now-100,now+3600);
  sql.prepare("INSERT INTO commercial_devices VALUES(?,?,?,?,?,NULL)").run(binding.customer,binding.license,binding.device,fingerprint,now-100);
  async function request(overrides={}) {
    const q={...binding,nonce:encode64(crypto.getRandomValues(new Uint8Array(32))),timestamp:now,spki:encode64(spki),...overrides};
    q.signature=encode64(await crypto.subtle.sign({name:"ECDSA",hash:"SHA-256"},device.privateKey,proofBytes(q,fingerprint)));
    return q;
  }
  const issue=q=>issueLease(db,issuer.privateKey,"fixture",q,fixed);
  return {sql,db,issuer,request,issue,binding,fingerprint};
}
function claims(token){return decode(token.split(".")[2]).toString("ascii").split("\n")}
test("actual SQLite issuance and WebCrypto signature, exact NAP1 claims",async t=>{
  const f=await fixture(t);const q=await f.request();const token=await f.issue(q);
  const [v,k,p,s]=token.split(".");
  assert.equal(v,"NAP1");assert.equal(k,"fixture");
  assert.equal(await crypto.subtle.verify({name:"ECDSA",hash:"SHA-256"},f.issuer.publicKey,decode(s),decode(p)),true);
  assert.deepEqual(claims(token),["NAP1","native-autoposter-license","native-autoposter-android","fixture",q.customer,q.license,q.device,f.fingerprint,q.nonce,"1","15","7","1",String(now),String(now+3600)]);
});
test("replay denied, new nonce advances revision and honors downgrade",async t=>{
  const f=await fixture(t);const q=await f.request();
  const first=claims(await f.issue(q));
  const before=f.sql.prepare("SELECT revision,nonce FROM commercial_lease_issuances").all();
  assert.equal(before.length,1);
  assert.equal(String(before[0].revision),first[9]);
  await assert.rejects(f.issue(q),/LEASE_DENIED/);
  // SQLite AUTOINCREMENT can consume a sequence value on ON CONFLICT DO NOTHING.
  // NAP1 requires strictly increasing revisions, not gapless numbering.
  assert.deepEqual(f.sql.prepare("SELECT revision,nonce FROM commercial_lease_issuances").all(),before);
  f.sql.prepare("UPDATE commercial_licenses SET account_limit=5,feature_mask=1,revision=2 WHERE customer_id=?").run(q.customer);
  const fresh=await f.request();
  const next=claims(await f.issue(fresh));
  assert.ok(Number.isSafeInteger(Number(next[9])) && Number(next[9])>Number(first[9]));
  assert.deepEqual(next.slice(10,12),["5","1"]);
  assert.equal(next[8],fresh.nonce);
  const after=f.sql.prepare("SELECT revision,nonce FROM commercial_lease_issuances ORDER BY revision").all();
  assert.equal(after.length,2);
  assert.deepEqual(after[0],before[0]);
  assert.equal(String(after[1].revision),next[9]);
  assert.equal(after[1].nonce,fresh.nonce);
});
test("concurrent duplicate requests have one issuance",async t=>{
  const f=await fixture(t);const q=await f.request();
  const result=await Promise.allSettled([f.issue(q),f.issue(q)]);
  assert.equal(result.filter(x=>x.status==="fulfilled").length,1);
  assert.equal(f.sql.prepare("SELECT count(*) AS n FROM commercial_lease_issuances").get().n,1);
});
test("tampering, stale time, unknown tenant and extra claims fail closed",async t=>{
  const f=await fixture(t);const q=await f.request();
  await assert.rejects(f.issue({...q,nonce:encode64(new Uint8Array(32))}),/LEASE_DENIED/);
  await assert.rejects(f.issue(await f.request({timestamp:now-61})),/LEASE_DENIED/);
  await assert.rejects(f.issue(await f.request({customer:randomUUID()})),/LEASE_DENIED/);
  await assert.rejects(f.issue({...q,account_limit:30}),/LEASE_DENIED/);
  assert.equal(f.sql.prepare("SELECT count(*) AS n FROM commercial_lease_issuances").get().n,0);
});
test("revoked device, expired or suspended license/customer denied",async t=>{
  const f=await fixture(t);const c=f.binding.customer;
  f.sql.prepare("UPDATE commercial_customers SET status='suspended' WHERE customer_id=?").run(c);
  await assert.rejects(f.issue(await f.request()),/LEASE_DENIED/);
  f.sql.prepare("UPDATE commercial_customers SET status='active' WHERE customer_id=?").run(c);
  f.sql.prepare("UPDATE commercial_licenses SET expires_at=?,revision=2 WHERE customer_id=?").run(now,c);
  await assert.rejects(f.issue(await f.request()),/LEASE_DENIED/);
  f.sql.prepare("UPDATE commercial_licenses SET expires_at=?,revision=3 WHERE customer_id=?").run(now+200,c);
  f.sql.prepare("UPDATE commercial_devices SET revoked_at=? WHERE customer_id=?").run(now,c);
  await assert.rejects(f.issue(await f.request()),/LEASE_DENIED/);
});
test("receipt immutable; wrong issuer key rejected before consumption",async t=>{
  const f=await fixture(t);const q=await f.request();
  await assert.rejects(issueLease(f.db,f.issuer.publicKey,"fixture",q,fixed),/LEASE_DENIED/);
  await f.issue(q);
  assert.throws(()=>f.sql.exec("DELETE FROM commercial_lease_issuances"));
  assert.throws(()=>f.sql.exec("UPDATE commercial_lease_issuances SET account_limit=30"));
});

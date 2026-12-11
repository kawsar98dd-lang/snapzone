import {bindD1TestArgs} from "./sqlite-bindings.mjs";
import {test} from "node:test";
import assert from "node:assert/strict";
import {DatabaseSync} from "node:sqlite";
import {readFileSync} from "node:fs";
import {randomUUID} from "node:crypto";
import worker from "../src/customer-worker.mjs";
import {recoveryProofBytes} from "../src/device-recovery.mjs";
import {createCustomer,changeCustomer} from "../src/admin-core.mjs";
import {createActivationGrant,activationProofBytes} from "../src/activation.mjs";
import {encode64,proofBytes} from "../src/lease-issuer.mjs";
const origin="https://customer.example.test";
const hex=b=>Buffer.from(b).toString("hex");
const now=()=>Math.floor(Date.now()/1000);
async function fixture(t){
  const sql=new DatabaseSync(":memory:");t.after(()=>sql.close());sql.exec("PRAGMA foreign_keys=ON");
  for(const name of ["0001_control_plane.sql","0002_lease_issuance.sql","0003_activation_grants.sql","0004_admin_commands.sql"])
    sql.exec(readFileSync(new URL("../migrations/"+name,import.meta.url),"utf8"));
  const db={prepare(q){return{bind(...args){return{
    async first(){return sql.prepare(q).get(...bindD1TestArgs(q,args))??null},
    async all(){return {results:sql.prepare(q).all(...bindD1TestArgs(q,args))}}
  }}}}};
  const pair=await crypto.subtle.generateKey({name:"ECDSA",namedCurve:"P-256"},false,["sign","verify"]);
  const issuer=await crypto.subtle.generateKey({name:"ECDSA",namedCurve:"P-256"},true,["sign","verify"]);
  const hmacBytes=crypto.getRandomValues(new Uint8Array(32));
  const hmac=await crypto.subtle.importKey("raw",hmacBytes,{name:"HMAC",hash:"SHA-256"},false,["sign"]);
  const spki=await crypto.subtle.exportKey("spki",pair.publicKey),fingerprint=hex(await crypto.subtle.digest("SHA-256",spki));
  const customer=await createCustomer(db,{commandId:randomUUID(),label:"fixture",accountLimit:10,featureMask:7,expiresAt:now()+3600});
  const grant=await createActivationGrant(db,hmac,customer.customer,customer.license);
  const device=randomUUID(),nonce=()=>encode64(crypto.getRandomValues(new Uint8Array(32)));
  const env={CUSTOMER_ENABLED:"true",CUSTOMER_ORIGIN:origin,COMMERCIAL_DB:db,
    CUSTOMER_RATE_LIMIT:{limit:async()=>({success:true})},ACTIVATION_HMAC_HEX:hex(hmacBytes),
    LEASE_KEY_ID:"fixture",LEASE_SIGNER_PKCS8_B64URL:encode64(await crypto.subtle.exportKey("pkcs8",issuer.privateKey))};
  hmacBytes.fill(0);
  async function activate(){
    const q={code:grant.code,device,nonce:nonce(),timestamp:now(),spki:encode64(spki)};
    const codeHash=hex(await crypto.subtle.digest("SHA-256",new TextEncoder().encode(q.code)));
    q.signature=encode64(await crypto.subtle.sign({name:"ECDSA",hash:"SHA-256"},pair.privateKey,activationProofBytes(q,fingerprint,codeHash)));
    return q;
  }
  async function renew(){
    const q={customer:customer.customer,license:customer.license,device,nonce:nonce(),timestamp:now(),spki:encode64(spki)};
    q.signature=encode64(await crypto.subtle.sign({name:"ECDSA",hash:"SHA-256"},pair.privateKey,proofBytes(q,fingerprint)));
    return q;
  }
  async function recover(overrides={}){
    const q={device,nonce:nonce(),timestamp:now(),spki:encode64(spki),...overrides};
    q.signature=encode64(await crypto.subtle.sign({name:"ECDSA",hash:"SHA-256"},pair.privateKey,recoveryProofBytes(q,fingerprint)));
    return q;
  }
  const req=(path,body,extra={})=>new Request(origin+path,{method:"POST",headers:{"Content-Type":"application/json","CF-Connecting-IP":"192.0.2.10"},body:JSON.stringify(body),...extra});
  const call=(path,body,config=env,extra)=>worker.fetch(req(path,body,extra),config);
  const count=table=>sql.prepare("SELECT count(*) AS n FROM "+table).get().n;
  return {db,sql,env,issuer,customer,device,fingerprint,activate,renew,recover,req,call,count};
}
test("real enrollment then signed renewal; no cache or admin route",async t=>{
  const f=await fixture(t),a=await f.call("/v1/activate",await f.activate());
  assert.equal(a.status,201);assert.match(a.headers.get("Cache-Control"),/no-store/);
  assert.deepEqual((await a.json()).binding,{customer:f.customer.customer,license:f.customer.license,device:f.device,fingerprint:f.fingerprint});
  const r=await f.call("/v1/renew",await f.renew());assert.equal(r.status,200);
  const token=(await r.json()).lease,[version,kid,payload,sig]=token.split(".");
  assert.equal(version,"NAP1");assert.equal(kid,"fixture");
  assert.ok(await crypto.subtle.verify({name:"ECDSA",hash:"SHA-256"},f.issuer.publicKey,Buffer.from(sig,"base64url"),Buffer.from(payload,"base64url")));
  assert.equal((await f.call("/admin/v1/customers",{})).status,404);
});
test("replayed enrollment and renewal cannot add receipts",async t=>{
  const f=await fixture(t),a=await f.activate();
  assert.equal((await f.call("/v1/activate",a)).status,201);
  assert.equal((await f.call("/v1/activate",a)).status,403);
  const q=await f.renew();
  assert.equal((await f.call("/v1/renew",q)).status,200);
  assert.equal((await f.call("/v1/renew",q)).status,403);
  assert.equal(f.count("commercial_devices"),1);assert.equal(f.count("commercial_lease_issuances"),1);
});
test("disabled, missing secret, limiter failure and rate denial have no enrollment side effect",async t=>{
  const f=await fixture(t),q=await f.activate();
  for(const patch of [{CUSTOMER_ENABLED:"false"},{CUSTOMER_RATE_LIMIT:undefined},{ACTIVATION_HMAC_HEX:undefined},{LEASE_SIGNER_PKCS8_B64URL:"invalid"},{CUSTOMER_RATE_LIMIT:{limit:async()=>{throw Error("offline")}}}]){
    assert.equal((await f.call("/v1/activate",q,{...f.env,...patch})).status,503);
  }
  const r=await f.call("/v1/activate",q,{...f.env,CUSTOMER_RATE_LIMIT:{limit:async()=>({success:false})}});
  assert.equal(r.status,429);assert.equal(r.headers.get("Retry-After"),"60");assert.equal(f.count("commercial_devices"),0);
});
test("method, origin, body bounds and malformed proof rejected",async t=>{
  const f=await fixture(t),q=await f.activate();
  assert.equal((await worker.fetch(new Request(origin+"/v1/activate"),f.env)).status,404);
  assert.equal((await f.call("/v1/activate?extra=1",q)).status,404);
  assert.equal((await f.call("/v1/activate",q,f.env,{headers:{"Content-Type":"application/json","CF-Connecting-IP":"192.0.2.10",Origin:"https://other.example.test"}})).status,403);
  assert.equal((await f.call("/v1/activate",q,f.env,{headers:{"Content-Type":"application/json"}})).status,403);
  assert.equal((await f.call("/v1/activate",q,f.env,{body:"x".repeat(4097)})).status,400);
  assert.equal((await f.call("/v1/activate",{...q,device:randomUUID()})).status,403);
  assert.equal(f.count("commercial_devices"),0);
});
test("revocation and customer suspend deny fresh signed renewal",async t=>{
  const f=await fixture(t);
  assert.equal((await f.call("/v1/activate",await f.activate())).status,201);
  const base={customer:f.customer.customer,license:f.customer.license};
  await changeCustomer(f.db,{...base,commandId:randomUUID(),expectedRevision:1,action:"suspend"});
  assert.equal((await f.call("/v1/renew",await f.renew())).status,403);
  await changeCustomer(f.db,{...base,commandId:randomUUID(),expectedRevision:2,action:"resume"});
  await changeCustomer(f.db,{...base,commandId:randomUUID(),expectedRevision:3,action:"device_revoke",device:f.device});
  assert.equal((await f.call("/v1/renew",await f.renew())).status,403);
  assert.equal(f.count("commercial_lease_issuances"),0);
});

test("lost activation response recovered only for existing matching device key; read-only",async t=>{
  const f=await fixture(t);
  assert.equal((await f.call("/v1/recover",await f.recover())).status,403);
  await f.call("/v1/activate",await f.activate()); // discard response as if lost
  const q=await f.recover(),r=await f.call("/v1/recover",q);
  assert.equal(r.status,200);assert.match(r.headers.get("Cache-Control"),/no-store/);
  assert.deepEqual((await r.json()).binding,{customer:f.customer.customer,license:f.customer.license,device:f.device,fingerprint:f.fingerprint});
  // Read-only recovery has no new enrollment, lease or audit side effects, even if replayed in freshness window.
  const before=f.count("commercial_audit");
  assert.equal((await f.call("/v1/recover",q)).status,200);
  assert.equal(f.count("commercial_devices"),1);assert.equal(f.count("commercial_lease_issuances"),0);
  assert.equal(f.count("commercial_audit"),before);
  assert.equal((await f.call("/v1/renew",await f.renew())).status,200);
});
test("recovery rejects changed UUID, wrong key, stale/domain-mismatched proofs and suspended/revoked devices",async t=>{
  const f=await fixture(t);await f.call("/v1/activate",await f.activate());
  const q=await f.recover();
  assert.equal((await f.call("/v1/recover",{...q,device:randomUUID()})).status,403);
  assert.equal((await f.call("/v1/recover",await f.recover({timestamp:now()-61}))).status,403);
  const other=await crypto.subtle.generateKey({name:"ECDSA",namedCurve:"P-256"},false,["sign","verify"]);
  const spki=await crypto.subtle.exportKey("spki",other.publicKey);
  const fake={...q,spki:encode64(spki)};
  fake.signature=encode64(await crypto.subtle.sign({name:"ECDSA",hash:"SHA-256"},other.privateKey,recoveryProofBytes(fake,hex(await crypto.subtle.digest("SHA-256",spki)))));
  assert.equal((await f.call("/v1/recover",fake)).status,403);
  const renew=await f.renew();delete renew.customer;delete renew.license;
  assert.equal((await f.call("/v1/recover",renew)).status,403);
  const base={customer:f.customer.customer,license:f.customer.license};
  await changeCustomer(f.db,{...base,commandId:randomUUID(),expectedRevision:1,action:"suspend"});
  assert.equal((await f.call("/v1/recover",await f.recover())).status,403);
  await changeCustomer(f.db,{...base,commandId:randomUUID(),expectedRevision:2,action:"resume"});
  await changeCustomer(f.db,{...base,commandId:randomUUID(),expectedRevision:3,action:"device_revoke",device:f.device});
  assert.equal((await f.call("/v1/recover",await f.recover())).status,403);
});

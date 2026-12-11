import {bindD1TestArgs} from "./sqlite-bindings.mjs";
import {test} from "node:test";
import assert from "node:assert/strict";
import {DatabaseSync} from "node:sqlite";
import {readFileSync} from "node:fs";
import {randomUUID} from "node:crypto";
import worker from "../src/admin-worker.mjs";
import {Script} from "node:vm";
const origin="https://admin.example.test",aud="a".repeat(64),email="owner@example.test";
function fixture(t){
  const sql=new DatabaseSync(":memory:");t.after(()=>sql.close());sql.exec("PRAGMA foreign_keys=ON");
  for(const name of ["0001_control_plane.sql","0002_lease_issuance.sql","0003_activation_grants.sql","0004_admin_commands.sql"])
    sql.exec(readFileSync(new URL("../migrations/"+name,import.meta.url),"utf8"));
  const db={prepare(q){return{bind(...args){return{
    async first(){return sql.prepare(q).get(...bindD1TestArgs(q,args))??null},
    async all(){return {results:sql.prepare(q).all(...bindD1TestArgs(q,args))}}
  }}}}};
  const env={ADMIN_ENABLED:"true",ADMIN_ORIGIN:origin,ADMIN_AUD:aud,ADMIN_EMAIL:email,COMMERCIAL_DB:db,ACTIVATION_HMAC_HEX:"b".repeat(64)};
  const ctx={access:{aud,getIdentity:async()=>({email})}};
  const request=(path,body,extra={})=>new Request(origin+path,body===undefined?extra:{method:"POST",headers:{"Content-Type":"application/json","Origin":origin,"X-NAP-Admin":"1"},body:JSON.stringify(body),...extra});
  const call=(path,body,extra)=>worker.fetch(request(path,body,extra),env,ctx);
  const input=()=>({commandId:randomUUID(),label:"fixture",accountLimit:10,featureMask:7,expiresAt:Math.floor(Date.now()/1000)+3600});
  const count=()=>sql.prepare("SELECT count(*) AS n FROM commercial_customers").get().n;
  return {sql,env,ctx,request,call,input,count};
}
test("missing context, spoofed headers, wrong audience and wrong owner denied before DB access",async t=>{
  const f=fixture(t),req=f.request("/admin/v1/customers",undefined,{headers:{"Cf-Access-Authenticated-User-Email":email,"Cf-Access-Jwt-Assertion":"forged"}});
  const env={...f.env,COMMERCIAL_DB:{prepare(){throw Error("must not query")}}};
  for(const ctx of [{},{access:{aud:"c".repeat(64),getIdentity:async()=>({email})}},
    {access:{aud,getIdentity:async()=>({email:"other@example.test"})}},
    {access:{aud,getIdentity:async()=>{throw Error("identity unavailable")}}}]){
    assert.equal((await worker.fetch(req,env,ctx)).status,403);
  }
  assert.equal(f.count(),0);
});
test("disabled or misconfigured Worker denies even legitimate context",async t=>{
  const f=fixture(t),req=f.request("/admin/v1/session");
  assert.equal((await worker.fetch(req,{...f.env,ADMIN_ENABLED:"false"},f.ctx)).status,503);
  assert.equal((await worker.fetch(req,{...f.env,ADMIN_AUD:""},f.ctx)).status,503);
  assert.equal((await worker.fetch(new Request("https://elsewhere.example.test/admin/v1/session"),f.env,f.ctx)).status,403);
});
test("cross-origin and missing CSRF header denied; GET has no mutation",async t=>{
  const f=fixture(t);
  for(const h of [{"Content-Type":"application/json",Origin:"https://other.example.test","X-NAP-Admin":"1"},
    {"Content-Type":"application/json",Origin:origin},
    {"Content-Type":"application/json",Origin:origin,"X-NAP-Admin":"1","Sec-Fetch-Site":"cross-site"}]){
    assert.equal((await f.call("/admin/v1/customers",f.input(),{headers:h})).status,403);
  }
  assert.equal((await f.call("/admin/v1/commands")).status,404);
  assert.equal(f.count(),0);
});
test("body bounds, malformed JSON and wrong content type refused",async t=>{
  const f=fixture(t),headers={"Content-Type":"application/json",Origin:origin,"X-NAP-Admin":"1"};
  for(const body of ["{","x".repeat(4097)]){
    assert.equal((await worker.fetch(new Request(origin+"/admin/v1/customers",{method:"POST",headers,body}),f.env,f.ctx)).status,400);
  }
  assert.equal((await f.call("/admin/v1/customers",f.input(),{headers:{...headers,"Content-Type":"text/plain"}})).status,400);
  assert.equal(f.count(),0);
});
test("authenticated customer lifecycle, activation grant and audit readback",async t=>{
  const f=fixture(t),r=await f.call("/admin/v1/customers",f.input());
  assert.equal(r.status,201);assert.match(r.headers.get("Cache-Control"),/no-store/);
  const b=await r.json();
  const grant=await f.call("/admin/v1/activation-grants",{customer:b.customer,license:b.license});
  assert.equal(grant.status,201);assert.match((await grant.json()).code,/^NAP-A1\.[A-Za-z0-9_-]{43}$/);
  const cmd=await f.call("/admin/v1/commands",{commandId:randomUUID(),customer:b.customer,license:b.license,expectedRevision:1,action:"package",accountLimit:5,featureMask:1});
  assert.equal(cmd.status,200);
  const rows=await (await f.call("/admin/v1/customers?limit=1")).json();
  assert.equal(rows.rows[0].account_limit,5);assert.equal(rows.rows[0].revision,2);
  const audit=await (await f.call("/admin/v1/customers/"+b.customer+"/audit")).json();
  assert.equal(audit.events.length,4);
  const devices=await (await f.call("/admin/v1/customers/"+b.customer+"/licenses/"+b.license+"/devices")).json();
  assert.deepEqual(devices.devices,[]);
});
test("unknown input, duplicate query parameters, public routes and key absence fail closed",async t=>{
  const f=fixture(t);
  assert.equal((await f.call("/admin/v1/customers?limit=1&limit=2")).status,409);
  assert.equal((await f.call("/v1/activate",{})).status,404);
  assert.equal((await f.call("/admin/v1/customers",{...f.input(),extra:"unexpected"})).status,409);
  const b=await (await f.call("/admin/v1/customers",f.input())).json();
  const req=f.request("/admin/v1/activation-grants",{customer:b.customer,license:b.license});
  assert.equal((await worker.fetch(req,{...f.env,ACTIVATION_HMAC_HEX:undefined},f.ctx)).status,503);
  assert.equal(f.sql.prepare("SELECT count(*) AS n FROM commercial_activation_grants").get().n,0);
});

test("dashboard assets require owner access and restrictive CSP; browser script parses",async t=>{
  const f=fixture(t);
  for(const path of ["/admin","/admin/assets/app.css","/admin/assets/app.js","/admin/v1/summary"]){
    assert.equal((await worker.fetch(f.request(path),f.env,{})).status,403);
  }
  const page=await f.call("/admin");
  assert.equal(page.status,200);
  assert.match(page.headers.get("Content-Security-Policy"),/script-src 'self'/);
  assert.doesNotMatch(page.headers.get("Content-Security-Policy"),/unsafe-inline/);
  assert.match(await page.text(),/id="create"/);
  const script=await f.call("/admin/assets/app.js");
  const source=await script.text();
  assert.doesNotThrow(()=>new Script(source));
  assert.doesNotMatch(source,/\.innerHTML\s*=/);
  assert.match(script.headers.get("Cache-Control"),/no-store/);
});
test("summary reads actual database counts, disjoint states and no fixture values",async t=>{
  const f=fixture(t);
  let r=await (await f.call("/admin/v1/summary")).json();
  assert.deepEqual([r.total,r.active,r.expired,r.inactive],[0,0,0,0]);
  const a=await (await f.call("/admin/v1/customers",f.input())).json();
  await f.call("/admin/v1/customers",f.input());
  await f.call("/admin/v1/customers",f.input());
  await f.call("/admin/v1/commands",{commandId:randomUUID(),customer:a.customer,license:a.license,expectedRevision:1,action:"suspend"});
  const old=Math.floor(Date.now()/1000)-100;
  // Force an expired test fixture without modifying immutable created_at: use fixture clock by inserting an older customer and license.
  const d=randomUUID(),l=randomUUID();
  f.sql.prepare("INSERT INTO commercial_customers VALUES(?,?,?,?)").run(d,"expired fixture","active",old-100);
  f.sql.prepare("INSERT INTO commercial_licenses VALUES(?,?,?,?,?,?,?,?)").run(d,l,5,1,"active",1,old-100,old);
  r=await (await f.call("/admin/v1/summary")).json();
  assert.deepEqual([r.total,r.active,r.expired,r.inactive],[4,2,1,1]);
});

test("owner command receipt readback after response loss; no labels or secrets",async t=>{
  const f=fixture(t),input=f.input();
  const response=await f.call("/admin/v1/customers",input);
  assert.equal(response.status,201);
  const path="/admin/v1/commands/"+input.commandId;
  assert.equal((await worker.fetch(f.request(path),f.env,{})).status,403);
  const r=await f.call(path);assert.equal(r.status,200);
  const receipt=await r.json();assert.equal(receipt.commandId,input.commandId);
  assert.equal(receipt.action,"create");assert.equal(receipt.revision,1);
  assert.deepEqual(Object.keys(receipt).sort(),["action","commandId","createdAt","customer","license","revision"].sort());
  assert.equal((await f.call("/admin/v1/commands/"+randomUUID())).status,404);
  assert.equal(f.count(),1);
});

import {bindD1TestArgs} from "./sqlite-bindings.mjs";
import {test} from "node:test";
import assert from "node:assert/strict";
import {DatabaseSync} from "node:sqlite";
import {readFileSync} from "node:fs";
import {randomUUID} from "node:crypto";
import {createCustomer,listCustomers,changeCustomer} from "../src/admin-core.mjs";
import {createActivationGrant,redeemActivation,activationProofBytes} from "../src/activation.mjs";
import {encode64,proofBytes,issueLease} from "../src/lease-issuer.mjs";
const hex=b=>Buffer.from(b).toString("hex");
test("100 synthetic tenants, 3000 allocated entitlement capacity, 200 signed renewals and scoped downgrade",async t=>{
 const sql=new DatabaseSync(":memory:");t.after(()=>sql.close());sql.exec("PRAGMA foreign_keys=ON");
 for(const name of ["0001_control_plane.sql","0002_lease_issuance.sql","0003_activation_grants.sql","0004_admin_commands.sql"])
   sql.exec(readFileSync(new URL("../migrations/"+name,import.meta.url),"utf8"));
 const db={prepare(q){return{bind(...args){return{async first(){return sql.prepare(q).get(...bindD1TestArgs(q,args))??null},async all(){return {results:sql.prepare(q).all(...bindD1TestArgs(q,args))}}}}}}};
 let now=1800000000;const clock=()=>now,nonce=()=>encode64(crypto.getRandomValues(new Uint8Array(32)));
 const hmac=await crypto.subtle.generateKey({name:"HMAC",hash:"SHA-256",length:256},false,["sign"]);
 const signing=await crypto.subtle.generateKey({name:"ECDSA",namedCurve:"P-256"},false,["sign","verify"]);
 const enc=new TextEncoder(),tenants=[];
 for(let i=0;i<100;i++){
   const b=await createCustomer(db,{commandId:randomUUID(),label:"synthetic-"+i,accountLimit:30,featureMask:7,expiresAt:now+86400*30},clock);
   const grant=await createActivationGrant(db,hmac,b.customer,b.license,clock);
   const key=await crypto.subtle.generateKey({name:"ECDSA",namedCurve:"P-256"},false,["sign","verify"]);
   const spki=await crypto.subtle.exportKey("spki",key.publicKey),fp=hex(await crypto.subtle.digest("SHA-256",spki)),device=randomUUID();
   const q={code:grant.code,device,nonce:nonce(),timestamp:now,spki:encode64(spki)};
   q.signature=encode64(await crypto.subtle.sign({name:"ECDSA",hash:"SHA-256"},key.privateKey,activationProofBytes(q,fp,hex(await crypto.subtle.digest("SHA-256",enc.encode(q.code))))));
   assert.deepEqual(await redeemActivation(db,hmac,q,clock),{customer:b.customer,license:b.license,device,fingerprint:fp});
   tenants.push({...b,key,spki,fp,device});
 }
 assert.equal(sql.prepare("SELECT sum(account_limit) AS n FROM commercial_licenses").get().n,3000);
 assert.equal(sql.prepare("SELECT count(*) AS n FROM commercial_devices WHERE revoked_at IS NULL").get().n,100);
 const seen=new Set();let after=null;do{const page=await listCustomers(db,{after,limit:25});for(const r of page.rows){assert.ok(!seen.has(r.customer_id));seen.add(r.customer_id);}after=page.next;}while(after);
 assert.equal(seen.size,100);
 async function renew(b){
   const q={customer:b.customer,license:b.license,device:b.device,nonce:nonce(),timestamp:now,spki:encode64(b.spki)};
   q.signature=encode64(await crypto.subtle.sign({name:"ECDSA",hash:"SHA-256"},b.key.privateKey,proofBytes(q,b.fp)));
   const token=await issueLease(db,signing.privateKey,"capacity-test",q,clock);
   const [, ,payload,sig]=token.split(".");
   assert.ok(await crypto.subtle.verify({name:"ECDSA",hash:"SHA-256"},signing.publicKey,Buffer.from(sig,"base64url"),Buffer.from(payload,"base64url")));
   return Buffer.from(payload,"base64url").toString().split("\n");
 }
 for(const b of tenants)assert.equal((await renew(b))[10],"30");
 now+=43200;
 await changeCustomer(db,{commandId:randomUUID(),customer:tenants[0].customer,license:tenants[0].license,expectedRevision:1,action:"package",accountLimit:5,featureMask:1},clock);
 for(let i=0;i<tenants.length;i++){const lease=await renew(tenants[i]);assert.equal(lease[10],i===0?"5":"30");assert.equal(lease[11],i===0?"1":"7");}
 assert.equal(sql.prepare("SELECT count(*) AS n FROM commercial_lease_issuances").get().n,200);
 assert.equal(sql.prepare("SELECT sum(account_limit) AS n FROM commercial_licenses").get().n,2975);
 assert.equal(sql.prepare("PRAGMA foreign_key_check").all().length,0);
 // Sequential synthetic local SQLite evidence, not D1 billing or concurrent TDLib load.
});

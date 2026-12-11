import {test} from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {KID,SPKI,ADMIN_ORIGIN,CUSTOMER_ORIGIN,ADMIN_PROOF_PATH,PROOF_PATH,answerRuntimeProof,verifyRuntimeFromAdmin} from '../src/runtime-proof.mjs';
import admin from '../src/admin-worker.mjs';
import customer from '../src/customer-worker.mjs';
import {encode64} from '../src/lease-issuer.mjs';
const config=JSON.parse(readFileSync(new URL('../config/tgpostone-public-trust.json',import.meta.url),'utf8'));
const env={ADMIN_ENABLED:'false',ADMIN_ORIGIN,ADMIN_AUD:'a'.repeat(64),ADMIN_EMAIL:'owner@example.org',ACTIVATION_HMAC_HEX:'a'.repeat(64)};
const ce={CUSTOMER_ENABLED:'false',CUSTOMER_ORIGIN,LEASE_KEY_ID:KID,ACTIVATION_HMAC_HEX:env.ACTIVATION_HMAC_HEX,CUSTOMER_RATE_LIMIT:{limit:async()=>({success:true})}};
test('proof trust pins equal owner metadata; disabled endpoints remain disabled; unauthorized admin denied',async()=>{
 assert.equal(KID,config.kid);assert.equal(SPKI,config.publicSpki);
 assert.equal((await admin.fetch(new Request(ADMIN_ORIGIN),env,{})).status,503);
 assert.equal((await customer.fetch(new Request(CUSTOMER_ORIGIN),ce)).status,503);
 for(const ctx of [{},{access:{aud:'b'.repeat(64),getIdentity:async()=>({email:env.ADMIN_EMAIL})}},{access:{aud:env.ADMIN_AUD,getIdentity:async()=>({email:'other@example.org'})}}]){
  assert.equal((await admin.fetch(new Request(ADMIN_ORIGIN+ADMIN_PROOF_PATH),env,ctx)).status,403);
 }
});
test('owner-only proof generates a fixed domain-separated MAC; wrong HMAC, expiry and invalid signature fail closed',async()=>{
 let captured;
 await assert.rejects(verifyRuntimeFromAdmin(env,async(url,o)=>{
  assert.equal(url,CUSTOMER_ORIGIN+PROOF_PATH);assert.equal(o.redirect,'error');captured=JSON.parse(o.body);
  const raw=Uint8Array.from(env.ACTIVATION_HMAC_HEX.match(/../g),x=>parseInt(x,16));
  const key=await crypto.subtle.importKey('raw',raw,{name:'HMAC',hash:'SHA-256'},false,['verify']);
  const expected=new TextEncoder().encode('TGPOSTONE-RUNTIME-PROOF-V1\nREQUEST\n'+CUSTOMER_ORIGIN+'\n'+KID+'\n'+captured.timestamp+'\n'+captured.nonce);
  const mac=Uint8Array.from(atob(captured.mac.replace(/-/g,'+').replace(/_/g,'/')),c=>c.charCodeAt(0));
  assert.ok(await crypto.subtle.verify('HMAC',key,mac,expected));
  return Response.json({signature:encode64(new Uint8Array(64))});
 },()=>1000));
 let rateCalls=0;
 const other={...ce,ACTIVATION_HMAC_HEX:'b'.repeat(64),CUSTOMER_RATE_LIMIT:{limit:async()=>{rateCalls++;return {success:true};}}};
 await assert.rejects(answerRuntimeProof(other,captured,()=>1000));
 await assert.rejects(answerRuntimeProof({...other,ACTIVATION_HMAC_HEX:env.ACTIVATION_HMAC_HEX},captured,()=>1031));
 assert.equal(rateCalls,0);
});
test('valid HMAC with wrong signer, missing binding or denied rate limit fails closed',async()=>{
 const pair=await crypto.subtle.generateKey({name:'ECDSA',namedCurve:'P-256'},true,['sign','verify']);
 const pk=encode64(await crypto.subtle.exportKey('pkcs8',pair.privateKey));
 let captured;
 await assert.rejects(verifyRuntimeFromAdmin(env,async(url,o)=>{captured=JSON.parse(o.body);return new Response(null,{status:403});},()=>1000));
 let count=0;
 const e={...ce,LEASE_SIGNER_PKCS8_B64URL:pk,CUSTOMER_RATE_LIMIT:{limit:async()=>{count++;return {success:true};}}};
 await assert.rejects(answerRuntimeProof(e,captured,()=>1000));assert.equal(count,1);
 await assert.rejects(answerRuntimeProof({...e,CUSTOMER_RATE_LIMIT:undefined},captured,()=>1000));
 await assert.rejects(answerRuntimeProof({...e,CUSTOMER_RATE_LIMIT:{limit:async()=>({success:false})}},captured,()=>1000));
});

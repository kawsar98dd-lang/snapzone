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
  assert.equal(url,CUSTOMER_ORIGIN+PROOF_PATH);assert.equal(o.redirect,'manual');captured=JSON.parse(o.body);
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

test('successful end-to-end cryptographic handshake with ephemeral matching fixture signer',async()=>{
 const pair=await crypto.subtle.generateKey({name:'ECDSA',namedCurve:'P-256'},true,['sign','verify']);
 const pk=encode64(await crypto.subtle.exportKey('pkcs8',pair.privateKey));
 const spki=encode64(await crypto.subtle.exportKey('spki',pair.publicKey));
 const e={...ce,LEASE_SIGNER_PKCS8_B64URL:pk};
 const result=await verifyRuntimeFromAdmin(env,async(url,o)=>{
  assert.equal(url,CUSTOMER_ORIGIN+PROOF_PATH);
  return Response.json(await answerRuntimeProof(e,JSON.parse(o.body),()=>1000,spki));
 },()=>1000,spki);
 assert.equal(result.runtimeVerified,true);assert.equal(result.sharedActivationHmac,true);assert.equal(result.licenseSigner,true);
 assert.equal(result.adminActivation,false);assert.equal(result.customerActivation,false);
});
test('owner receives bounded diagnostic codes, arbitrary remote error text is never reflected',async()=>{
 for(const [status,error,expected] of [[403,'PROOF_DENIED','CUSTOMER_PROOF_DENIED'],[503,'SIGNER_IMPORT_FAILED','SIGNER_IMPORT_FAILED'],[503,'SIGNER_PUBLIC_MISMATCH','SIGNER_PUBLIC_MISMATCH'],[503,'RATE_LIMIT_UNAVAILABLE','RATE_LIMIT_UNAVAILABLE'],[503,'private text','CUSTOMER_HTTP_503'],[530,'other','CUSTOMER_HTTP_530']]){
  await assert.rejects(verifyRuntimeFromAdmin(env,async()=>Response.json({error},{status}),()=>1000),{message:expected});
 }
 await assert.rejects(verifyRuntimeFromAdmin(env,async()=>{throw Error('secret detail');},()=>1000),{message:'CUSTOMER_FETCH_FAILED'});
 await assert.rejects(verifyRuntimeFromAdmin({...env,ACTIVATION_HMAC_HEX:'bad'},async()=>{throw Error('must not fetch');},()=>1000),{message:'ADMIN_HMAC_FAILED'});
});
test('customer route keeps unauthenticated requests generic; authenticated bad signer receives only fixed diagnostic',async()=>{
 let captured;
 await assert.rejects(verifyRuntimeFromAdmin(env,async(url,o)=>{captured=o.body;return new Response(null,{status:403});},()=>Math.floor(Date.now()/1000)));
 const req=body=>new Request(CUSTOMER_ORIGIN+PROOF_PATH,{method:'POST',headers:{'Content-Type':'application/json'},body});
 const e={...ce,LEASE_SIGNER_PKCS8_B64URL:'invalid'};
 const bad=await customer.fetch(req(JSON.stringify({...JSON.parse(captured),mac:encode64(new Uint8Array(32))})),e);
 assert.equal(bad.status,403);assert.deepEqual(await bad.json(),{error:'PROOF_DENIED'});
 const good=await customer.fetch(req(captured),e);assert.equal(good.status,503);assert.deepEqual(await good.json(),{error:'SIGNER_IMPORT_FAILED'});
});

test('owner proof uses only the internal service binding, fails closed if missing, and never forwards browser credentials',async()=>{
 const ctx={access:{aud:env.ADMIN_AUD,getIdentity:async()=>({email:env.ADMIN_EMAIL})}};
 const req=()=>new Request(ADMIN_ORIGIN+ADMIN_PROOF_PATH,{headers:{Cookie:'browser-session','CF-Access-Jwt-Assertion':'private'}});
 const missing=await admin.fetch(req(),env,ctx);assert.equal(missing.status,503);assert.equal((await missing.json()).stage,'SERVICE_BINDING_MISSING');
 let calls=0;
 const bound={...env,CUSTOMER_PROOF_SERVICE:{async fetch(request){
  calls++;assert.equal(request.url,CUSTOMER_ORIGIN+PROOF_PATH);assert.equal(request.method,'POST');assert.equal(request.redirect,'manual');assert.equal(request.headers.has('Cookie'),false);assert.equal(request.headers.has('CF-Access-Jwt-Assertion'),false);
  assert.deepEqual(Object.keys(await request.json()).sort(),['mac','nonce','timestamp']);
  return Response.json({error:'PROOF_DENIED'},{status:403});
 }}};
 const denied=await admin.fetch(req(),bound,{});assert.equal(denied.status,403);assert.equal(calls,0);
 const result=await admin.fetch(req(),bound,ctx);assert.equal(result.status,503);assert.equal((await result.json()).stage,'CUSTOMER_PROOF_DENIED');assert.equal(calls,1);
});

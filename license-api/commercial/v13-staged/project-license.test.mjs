import test from 'node:test';
import assert from 'node:assert/strict';
import {proofBytes,verifyProof,importGrantKey} from './project-license-core.mjs';
import {encode64} from '../src/lease-issuer.mjs';
const hex=b=>Array.from(new Uint8Array(b),x=>x.toString(16).padStart(2,'0')).join('');
async function fixture(purpose='renew'){
 const kp=await crypto.subtle.generateKey({name:'ECDSA',namedCurve:'P-256'},true,['sign','verify']);
 const spki=await crypto.subtle.exportKey('spki',kp.publicKey);
 const fp=hex(await crypto.subtle.digest('SHA-256',spki));
 const q={project:'one',device:crypto.randomUUID(),nonce:encode64(crypto.getRandomValues(new Uint8Array(32))),timestamp:Math.floor(Date.now()/1000),spki:encode64(spki)};
 q.signature=encode64(await crypto.subtle.sign({name:'ECDSA',hash:'SHA-256'},kp.privateKey,proofBytes(purpose,q,fp)));
 return {q,fp};
}
test('valid signed proof',async()=>{const {q,fp}=await fixture();assert.equal((await verifyProof('renew',q,q.timestamp)).fingerprint,fp);});
test('cross project tamper',async()=>{const {q}=await fixture();await assert.rejects(verifyProof('renew',{...q,project:'two'},q.timestamp));});
test('purpose separation',async()=>{const {q}=await fixture();await assert.rejects(verifyProof('recover',q,q.timestamp));});
test('stale proof',async()=>{const {q}=await fixture();await assert.rejects(verifyProof('renew',q,q.timestamp+61));});
test('unexpected fields',async()=>{const {q}=await fixture();await assert.rejects(verifyProof('renew',{...q,accountLimit:30},q.timestamp));});
test('grant key nonextractable',async()=>{assert.equal((await importGrantKey('a'.repeat(64))).extractable,false);await assert.rejects(importGrantKey('bad'));});

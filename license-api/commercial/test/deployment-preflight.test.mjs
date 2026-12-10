import {test} from "node:test";
import assert from "node:assert/strict";
import {randomUUID} from "node:crypto";
import {encode64} from "../src/lease-issuer.mjs";
import {validateDeploymentMetadata} from "../src/deployment-preflight.mjs";
async function fixture(){
 const pair=await crypto.subtle.generateKey({name:"ECDSA",namedCurve:"P-256"},true,["sign","verify"]);
 return {pair,metadata:{adminOrigin:"https://admin.nap-fixture.org",customerOrigin:"https://customer.nap-fixture.org",databaseId:randomUUID(),accessAudience:"a".repeat(64),leaseKeyId:"fixture",leasePublicSpki:encode64(await crypto.subtle.exportKey("spki",pair.publicKey))}};
}
test("synthetic valid metadata only, no network or secret input",async()=>{
 const {metadata}=await fixture();assert.deepEqual(await validateDeploymentMetadata(metadata),{ok:true,errors:[]});
 assert.equal((await validateDeploymentMetadata({...metadata,privateKey:"not allowed"})).ok,false);
});
test("placeholder origins, shared origin, HTTP, preview, paths and empty D1 rejected",async()=>{
 const {metadata:m}=await fixture();
 for(const origin of ["https://admin.example.invalid","https://foo.workers.dev","http://admin.nap-fixture.org","https://admin.nap-fixture.org/path",m.customerOrigin]){
  assert.equal((await validateDeploymentMetadata({...m,adminOrigin:origin})).ok,false);
 }
 assert.equal((await validateDeploymentMetadata({...m,databaseId:"00000000-0000-0000-0000-000000000000"})).ok,false);
});
test("private key, wrong curve, invalid audience and placeholder signing ID rejected",async()=>{
 const {metadata:m,pair}=await fixture();
 const bad=await crypto.subtle.generateKey({name:"ECDSA",namedCurve:"P-384"},true,["sign","verify"]);
 for(const leasePublicSpki of [encode64(await crypto.subtle.exportKey("pkcs8",pair.privateKey)),encode64(await crypto.subtle.exportKey("spki",bad.publicKey)),m.leasePublicSpki+"="]){
  assert.ok((await validateDeploymentMetadata({...m,leasePublicSpki})).errors.includes("LEASE_PUBLIC_P256_SPKI"));
 }
 assert.equal((await validateDeploymentMetadata({...m,accessAudience:"",leaseKeyId:"replace-before-enable"})).ok,false);
});

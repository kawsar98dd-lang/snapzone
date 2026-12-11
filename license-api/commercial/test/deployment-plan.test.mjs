import {test} from 'node:test';
import assert from 'node:assert/strict';
import {randomUUID} from 'node:crypto';
import {createDisabledPlan} from '../src/deployment-plan.mjs';
import {encode64} from '../src/lease-issuer.mjs';
async function fixture(){
  const pair=await crypto.subtle.generateKey({name:'ECDSA',namedCurve:'P-256'},true,['sign','verify']);
  return {adminOrigin:'https://admin.nap-fixture.org',customerOrigin:'https://customer.nap-fixture.org',databaseId:randomUUID(),accessAudience:'a'.repeat(64),leaseKeyId:'fixture',leasePublicSpki:encode64(await crypto.subtle.exportKey('spki',pair.publicKey)),databaseName:'nap-commercial-test-fixture',adminEmail:'owner@nap-fixture.org',rateLimitNamespace:'1001'};
}
test('plan isolates admin and customer, preserves DB identity and disables all release gates',async()=>{
  const input=await fixture(),p=await createDisabledPlan(input);
  assert.notEqual(p.admin.name,p.customer.name);assert.equal(p.admin.vars.ADMIN_ENABLED,'false');assert.equal(p.customer.vars.CUSTOMER_ENABLED,'false');
  for(const c of [p.admin,p.customer]){assert.equal(c.workers_dev,false);assert.equal(c.preview_urls,false);assert.equal(c.d1_databases[0].database_id,input.databaseId);assert.equal(Object.hasOwn(c,'routes'),false);}
  assert.equal(p.customer.ratelimits[0].namespace_id,'1001');assert.equal(p.android.publicSpki,input.leasePublicSpki);assert.equal(p.android.nativeLoginEnabled,false);assert.equal(p.android.ownedTextEnabled,false);assert.equal(p.android.ownedMediaEnabled,false);
});
test('plan rejects production names, invalid owner, namespace and secret or enabling overrides',async()=>{
  const input=await fixture();for(const patch of [{databaseName:'nap-commercial'},{adminEmail:'owner\n@example.org'},{rateLimitNamespace:'0'},{ACTIVATION_HMAC_HEX:'secret'},{ADMIN_ENABLED:true},{databaseId:'00000000-0000-0000-0000-000000000000'},{customerOrigin:input.adminOrigin}])await assert.rejects(createDisabledPlan({...input,...patch}));
});

test('permanent profile uses the approved hosts and distinct Worker names without enabling anything',async()=>{
  const input={...await fixture(),databaseName:'nap-commercial-apk',adminOrigin:'https://admin.tgautopost.eu.cc',customerOrigin:'https://api.tgautopost.eu.cc'};
  const p=await createDisabledPlan(input);
  assert.equal(p.admin.name,'nap-commercial-admin');assert.equal(p.customer.name,'nap-commercial-customer');
  for(const c of [p.admin,p.customer]){
    assert.equal(c.d1_databases[0].database_name,'nap-commercial-apk');assert.equal(c.d1_databases[0].database_id,input.databaseId);
    assert.equal(c.workers_dev,false);assert.equal(c.preview_urls,false);assert.equal(Object.hasOwn(c,'routes'),false);
  }
  assert.equal(p.admin.vars.ADMIN_ENABLED,'false');assert.equal(p.customer.vars.CUSTOMER_ENABLED,'false');
  assert.equal(p.android.origin,input.customerOrigin);assert.equal(p.android.nativeLoginEnabled,false);assert.equal(p.android.ownedTextEnabled,false);assert.equal(p.android.ownedMediaEnabled,false);
  for(const change of [{adminOrigin:'https://account.tgautopost.eu.cc'},{customerOrigin:'https://app.tgautopost.eu.cc'},{databaseName:'ap-native-staging-db'},{databaseName:'autoposter-hub-licenses'}])await assert.rejects(createDisabledPlan({...input,...change}));
});

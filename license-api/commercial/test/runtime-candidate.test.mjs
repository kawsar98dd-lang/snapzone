import {test} from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {metadata,validatePublicTrust,prepareRuntimeCandidate} from '../scripts/prepare-runtime-candidate.mjs';
test('owner public trust fingerprint matches P-256; isolated candidate enrollment enabled, Telegram gates locked',()=>{
 assert.equal(validatePublicTrust(),true);
 for(const patch of [{kid:'tgpo-'+'0'.repeat(24)},{publicSpki:'abc'},{activationEnabled:true},{nativeLoginEnabled:true}])assert.throws(()=>validatePublicTrust({...metadata,...patch}));
 const kt=readFileSync(new URL('../../../android/app/src/main/java/com/nativeautoposter/pro/nativeengine/CommercialActivationPanel.kt',import.meta.url),'utf8');
 for(const [key,value] of Object.entries({ORIGIN:metadata.origin,KID:metadata.kid,SPKI:metadata.publicSpki}))assert.ok(kt.includes('private const val '+key+'="'+value+'"'));
 assert.equal(metadata.candidateActivationEnabled,true);
 assert.ok(kt.includes('private const val COMMERCIAL_ACTIVATION_ENABLED=true'));
 for(const flag of ['NATIVE_LOGIN_ENABLED','OWNED_TEXT_ENABLED','OWNED_MEDIA_ENABLED'])assert.ok(kt.includes('private const val '+flag+'=false'));
 assert.ok(kt.includes('if(!COMMERCIAL_ACTIVATION_ENABLED||!isCandidate(context)'));
});
test('runtime plan keeps disabled origins, permanent D1, required secrets and bounded rate limit',async()=>{
 const p=await prepareRuntimeCandidate({databaseId:'12345678-1234-1234-1234-123456789abc',audience:'a'.repeat(64),ownerEmail:'owner@nap-fixture.org'});
 assert.equal(p.admin.vars.ADMIN_ENABLED,'false');assert.equal(p.customer.vars.CUSTOMER_ENABLED,'false');
 for(const c of [p.admin,p.customer]){assert.equal(c.workers_dev,false);assert.equal(c.preview_urls,false);assert.equal(c.d1_databases[0].database_name,'nap-commercial-apk');assert.equal(Object.hasOwn(c,'routes'),false);}
 assert.deepEqual(p.admin.secrets.required,['ACTIVATION_HMAC_HEX']);
 assert.deepEqual(p.customer.secrets.required,['ACTIVATION_HMAC_HEX','LEASE_SIGNER_PKCS8_B64URL']);
 assert.deepEqual(p.customer.ratelimits,[{name:'CUSTOMER_RATE_LIMIT',namespace_id:metadata.rateLimitNamespace,simple:{limit:15,period:60}}]);
 assert.equal(p.customer.vars.LEASE_KEY_ID,metadata.kid);assert.equal(p.android.nativeLoginEnabled,false);
});

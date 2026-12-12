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
 for(const flag of ['OWNED_TEXT_ENABLED','OWNED_MEDIA_ENABLED','OWNED_FORWARD_ENABLED','OWNED_SCHEDULE_CONTROL_ENABLED','GROUP_SINGLE_TEXT_ENABLED'])assert.ok(kt.includes('private const val '+flag+'=false'));
 assert.ok(kt.includes('if(!isCandidate(context)||!BuildConfig.CUSTOMER_PRIVATE_LOGIN)return null'));
 assert.ok(kt.includes('val id=BuildConfig.CUSTOMER_TELEGRAM_API_ID'));
 assert.ok(kt.includes('val hash=BuildConfig.CUSTOMER_TELEGRAM_API_HASH'));
 assert.ok(kt.includes('if(id<=0||!hash.matches(Regex("[0-9a-fA-F]{32}")))return null'));
 assert.ok(kt.includes('context.packageName=="com.nativeautoposter.pro.customer"'));
 assert.ok(kt.includes('context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE==0'));
 for(const kind of ['Text','Media'])assert.ok(kt.includes('fun owned'+kind+'Enabled(context:Context)=OWNED_'+kind.toUpperCase()+'_ENABLED&&appConfig(context)!=null'));
 const gradle=readFileSync(new URL('../../../android/app/build.gradle.kts',import.meta.url),'utf8');
 const defaults=gradle.slice(gradle.indexOf('defaultConfig { applicationId'),gradle.indexOf('    lint {'));
 for(const field of ['buildConfigField("boolean", "CUSTOMER_PRIVATE_LOGIN", "false")','buildConfigField("boolean", "CUSTOMER_PRIVATE_GROUP_SINGLE_TEXT", "false")','buildConfigField("boolean", "CUSTOMER_PRIVATE_GROUP_SINGLE_MEDIA", "false")','buildConfigField("boolean", "CUSTOMER_PRIVATE_OWNED_TEXT", "false")','buildConfigField("boolean", "CUSTOMER_PRIVATE_OWNED_ONCE", "false")','buildConfigField("long", "CUSTOMER_PRIVATE_OWNED_TEXT_CHAT", "0L")','buildConfigField("int", "CUSTOMER_TELEGRAM_API_ID", "0")',String.raw`buildConfigField("String", "CUSTOMER_TELEGRAM_API_HASH", "\"\"")`])assert.ok(defaults.includes(field),field);
 const privateGate=gradle.slice(gradle.indexOf('if (privateLoginAcceptance) {'),gradle.indexOf('val tdlibRoot'));
 for(const required of ['check(nativeTdlib && !ownerLivePilot)','check(privateBuildHostAllowed)','(privateApiId.toIntOrNull() ?: 0) > 0','privateApiHash?.matches(Regex("[0-9a-fA-F]{32}")) == true','check(privateApiId == null && privateApiHash == null)'])assert.ok(privateGate.includes(required),required);
 const hostGate=gradle.slice(gradle.indexOf('val privateBuildRepository'),gradle.indexOf('val privateTextSetting'));
 for(const expected of ['"kawsar98dd-lang/tgpostone-private-build"','TGPOSTONE_PRIVATE_BUILD_APPROVED','GITHUB_REPOSITORY','GITHUB_EVENT_NAME','workflow_dispatch','GITHUB_ACTOR','GITHUB_TRIGGERING_ACTOR','GITHUB_WORKFLOW_REF','/.github/workflows/private-acceptance.yml@refs/heads/main','!privateBuildApproved && providers.environmentVariable("CI").orNull.isNullOrEmpty()'])assert.ok(hostGate.includes(expected),expected);
 assert.equal(gradle.split('check(privateBuildHostAllowed)').length,4);
 assert.ok(gradle.includes('check(privateLoginAcceptance && nativeTdlib && !ownerLivePilot && !privateTextAcceptance && !privateOnceAcceptance)'));
 assert.ok(kt.includes('(GROUP_SINGLE_TEXT_ENABLED||BuildConfig.CUSTOMER_PRIVATE_GROUP_SINGLE_TEXT)&&appConfig(context)!=null'));
 const customer=gradle.slice(gradle.indexOf('create("customerCandidate")'),gradle.indexOf('create("staging")'));
 assert.ok(customer.includes('if (privateLoginAcceptance) {\n                buildConfigField("boolean", "CUSTOMER_PRIVATE_LOGIN", "true")'));
 assert.equal(gradle.split('buildConfigField("boolean", "CUSTOMER_PRIVATE_LOGIN", "true")').length,2);
 assert.equal(gradle.split('buildConfigField("boolean", "CUSTOMER_PRIVATE_OWNED_TEXT", "true")').length,2);
 assert.ok(customer.includes('if (privateTextAcceptance) {\n                    buildConfigField("boolean", "CUSTOMER_PRIVATE_OWNED_TEXT", "true")'));
 assert.ok(gradle.includes('check(privateLoginAcceptance && nativeTdlib && !ownerLivePilot)'));
 assert.ok(gradle.includes('check(privateTextChat == null)'));
 assert.ok(gradle.includes('check(!privateOnceAcceptance || privateTextAcceptance)'));
 assert.ok(customer.includes('buildConfigField("boolean", "CUSTOMER_PRIVATE_OWNED_ONCE", privateOnceAcceptance.toString())'));
 assert.ok(customer.includes('buildConfigField("boolean", "CUSTOMER_PRIVATE_GROUP_SINGLE_TEXT", privateGroupAcceptance.toString())'));
 assert.ok(customer.includes('buildConfigField("boolean", "CUSTOMER_PRIVATE_GROUP_SINGLE_MEDIA", privateGroupMediaAcceptance.toString())'));
 assert.ok(gradle.includes('check(!privateGroupMediaAcceptance || privateGroupAcceptance)'));
 assert.ok(kt.includes('groupSingleTextEnabled(context)&&BuildConfig.CUSTOMER_PRIVATE_GROUP_SINGLE_MEDIA'));
 assert.ok(kt.includes('BuildConfig.CUSTOMER_PRIVATE_OWNED_ONCE'));

 assert.ok(kt.includes('appConfig(context)!=null&&PrivateOwnedTextRules.allowed(BuildConfig.CUSTOMER_PRIVATE_OWNED_TEXT,'));
 const native=readFileSync(new URL('../../../android/app/src/native/java/com/nativeautoposter/pro/nativeengine/CommercialNativeLoginPanel.kt',import.meta.url),'utf8');
 assert.ok(native.includes('CommercialCandidateConfig.privateOwnedTextAllowed(context,chatId,at)'));
 assert.ok(native.includes('val fresh=if(group)inspectGroup(account,chatId)else freshOwnership(account,chatId)'));
 assert.ok(native.includes('check(eligible(fresh,account))'));
 assert.ok(native.includes('if(!groupConsent||forward!=null||at!=0||!CommercialCandidateConfig.groupSingleTextEnabled(context))return false'));
 assert.ok(native.includes('if(media!=null&&!CommercialCandidateConfig.groupSingleMediaEnabled(context))return false'));
 assert.ok(native.includes('groupManager=role==DestinationRole.OWNER||role==DestinationRole.ADMIN'));
 assert.ok(native.includes('GroupSinglePostRules.permits(p,identity,chatId,groupConsent,op,CommercialCandidateConfig.groupSingleMediaEnabled(context))'));
 for(const workflow of ['ci.yml','tgpostone-customer-build.yml']){
   const yaml=readFileSync(new URL('../../../.github/workflows/'+workflow,import.meta.url),'utf8');
   for(const env of ['TGPOSTONE_PRIVATE_LOGIN_ACCEPTANCE','TGPOSTONE_TELEGRAM_API_ID','TGPOSTONE_TELEGRAM_API_HASH','TGPOSTONE_PRIVATE_OWNED_TEXT_ACCEPTANCE','TGPOSTONE_PRIVATE_OWNED_TEXT_CHAT_ID','TGPOSTONE_PRIVATE_OWNED_ONCE_ACCEPTANCE','TGPOSTONE_PRIVATE_BUILD_APPROVED','TGPOSTONE_PRIVATE_GROUP_SINGLE_TEXT','TGPOSTONE_PRIVATE_GROUP_SINGLE_MEDIA'])assert.ok(!yaml.includes(env),workflow+' must not provision '+env);
 }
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

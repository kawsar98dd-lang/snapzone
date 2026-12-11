import {readFileSync} from 'node:fs';
import {createHash,createPublicKey} from 'node:crypto';
import {createDisabledPlan} from '../src/deployment-plan.mjs';
import {pathToFileURL} from 'node:url';
export const metadata=Object.freeze(JSON.parse(readFileSync(new URL('../config/tgpostone-public-trust.json',import.meta.url),'utf8')));
export function validatePublicTrust(m=metadata){
 const bytes=Buffer.from(m.publicSpki,'base64url');
 const key=createPublicKey({key:bytes,format:'der',type:'spki'});
 if(bytes.toString('base64url')!==m.publicSpki||key.asymmetricKeyType!=='ec'||key.asymmetricKeyDetails.namedCurve!=='prime256v1'||m.kid!=='tgpo-'+createHash('sha256').update(bytes).digest('hex').slice(0,24)||m.origin!=='https://api.tgautopost.eu.cc'||m.activationEnabled!==false||m.nativeLoginEnabled!==false||m.ownedTextEnabled!==false||m.ownedMediaEnabled!==false)throw Error('PUBLIC_TRUST');
 return true;
}
export async function prepareRuntimeCandidate(input){
 validatePublicTrust();
 const plan=await createDisabledPlan({adminOrigin:'https://admin.tgautopost.eu.cc',customerOrigin:metadata.origin,databaseId:input.databaseId,accessAudience:input.audience,leaseKeyId:metadata.kid,leasePublicSpki:metadata.publicSpki,databaseName:'nap-commercial-apk',adminEmail:input.ownerEmail,rateLimitNamespace:metadata.rateLimitNamespace});
 plan.admin.secrets={required:['ACTIVATION_HMAC_HEX']};
 plan.customer.secrets={required:['ACTIVATION_HMAC_HEX','LEASE_SIGNER_PKCS8_B64URL']};
 return plan;
}
if(process.argv[1]&&import.meta.url===pathToFileURL(process.argv[1]).href){
 try{await prepareRuntimeCandidate({databaseId:process.env.COMMERCIAL_D1_ID,audience:process.env.COMMERCIAL_ADMIN_AUD,ownerEmail:process.env.COMMERCIAL_ADMIN_EMAIL});console.log('DISABLED_RUNTIME_PLAN_VALID_NO_UPLOAD');}catch{console.error('DISABLED_RUNTIME_PLAN_INVALID');process.exitCode=1;}
}

import fs from 'node:fs';
import {createPublicKey} from 'node:crypto';
import {validateProjectConfig} from './project-config.mjs';
if(process.argv.length!==3)throw Error('Usage: node prepare-project.mjs reviewed-public-config.json');
const c=validateProjectConfig(JSON.parse(fs.readFileSync(process.argv[2],'utf8')));
const bytes=Buffer.from(c.publicSpki,'base64url');if(bytes.toString('base64url')!==c.publicSpki)throw Error('SPKI encoding');
const key=createPublicKey({key:bytes,format:'der',type:'spki'});if(key.asymmetricKeyType!=='ec'||key.asymmetricKeyDetails.namedCurve!=='prime256v1'||!key.export({format:'der',type:'spki'}).equals(bytes))throw Error('P-256 SPKI required');
if([c.operationalOrigin,c.centralLicenseOrigin].some(o=>new URL(o).hostname.endsWith('.invalid')))throw Error('Unprovisioned origin');
// Output only public Gradle properties. No credentials, deployment or signing.
for(const [k,v] of Object.entries({tgpProjectId:c.projectId,tgpLicenseOrigin:c.centralLicenseOrigin,tgpLicenseKid:c.keyId,tgpLicenseSpki:c.publicSpki,tgpOperationalOrigin:c.operationalOrigin}))console.log(k+'='+v);

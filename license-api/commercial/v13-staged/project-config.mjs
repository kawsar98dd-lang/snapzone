export function validateProjectConfig(c){
 const keys=['projectId','projectName','businessGmailLabel','githubRepo','operationalOrigin','centralLicenseOrigin','keyId','publicSpki','hostingLabel','sourceCommit','providerApproved'];
 const clean=(s,n)=>typeof s==='string'&&s.length>0&&s.length<=n&&s.trim()===s&&!/[\x00-\x1f\x7f]/.test(s);
 const https=s=>typeof s==='string'&&s.length<=253&&/^https:\/\/[a-z0-9](?:[a-z0-9-]*[a-z0-9])?(?:\.[a-z0-9](?:[a-z0-9-]*[a-z0-9])?)+$/.test(s);
 if(!c||typeof c!=='object'||Array.isArray(c)||Object.keys(c).length!==keys.length||keys.some(k=>!Object.hasOwn(c,k)))throw Error('CONFIG_FIELDS');
 if(typeof c.projectId!=='string'||!/^[a-z0-9_-]{1,64}$/.test(c.projectId)||!clean(c.projectName,120)||!clean(c.businessGmailLabel,254)||!clean(c.hostingLabel,120))throw Error('PROJECT_METADATA');
 if(typeof c.githubRepo!=='string'||!/^[A-Za-z0-9_.-]+\/[A-Za-z0-9_.-]+$/.test(c.githubRepo)||c.githubRepo.length>200||!https(c.operationalOrigin)||!https(c.centralLicenseOrigin)||c.operationalOrigin===c.centralLicenseOrigin)throw Error('ENDPOINTS');
 if(typeof c.keyId!=='string'||!/^[A-Za-z0-9_-]{1,32}$/.test(c.keyId)||typeof c.publicSpki!=='string'||!/^[A-Za-z0-9_-]{122}$/.test(c.publicSpki)||typeof c.sourceCommit!=='string'||!/^[a-f0-9]{40}$/.test(c.sourceCommit))throw Error('TRUST_METADATA');
 if(c.providerApproved!==true)throw Error('PROVIDER_APPROVAL_REQUIRED');
 return Object.freeze({...c});
}

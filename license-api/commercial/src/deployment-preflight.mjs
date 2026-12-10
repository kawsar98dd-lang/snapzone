// Public metadata only; no credentials and no network or deployment side effect.
const uuid=/^[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}$/;
const fields=["adminOrigin","customerOrigin","databaseId","accessAudience","leaseKeyId","leasePublicSpki"];
function host(s){
 if(typeof s!=="string")return null;
 try{const u=new URL(s);if(u.protocol!=="https:"||u.origin!==s||u.port||u.username||u.password||
 !/^[a-z0-9-]+(?:\.[a-z0-9-]+)+$/.test(u.hostname)||/\.(invalid|test|example|localhost|workers\.dev)$/.test(u.hostname)||u.hostname.endsWith(".example.com")||u.hostname==="example.com")return null;
 return u.hostname;}catch{return null;}
}
export async function validateDeploymentMetadata(input){
 const errors=[];
 if(!input||typeof input!=="object"||Array.isArray(input)||Object.keys(input).length!==fields.length||fields.some(k=>!Object.hasOwn(input,k)))return {ok:false,errors:["METADATA_FIELDS"]};
 const admin=host(input.adminOrigin),customer=host(input.customerOrigin);
 if(!admin||!customer||admin===customer)errors.push("DISTINCT_HTTPS_CUSTOM_HOSTS");
 if(typeof input.databaseId!=="string"||!uuid.test(input.databaseId)||input.databaseId==="00000000-0000-0000-0000-000000000000")errors.push("D1_ID");
 if(typeof input.accessAudience!=="string"||!/^[a-f0-9]{64}$/.test(input.accessAudience))errors.push("ACCESS_AUDIENCE");
 if(typeof input.leaseKeyId!=="string"||!/^[A-Za-z0-9_-]{1,32}$/.test(input.leaseKeyId)||input.leaseKeyId==="replace-before-enable")errors.push("LEASE_KEY_ID");
 try{
  const s=input.leasePublicSpki;
  if(typeof s!=="string"||s.length>344||!/^[A-Za-z0-9_-]+$/.test(s))throw Error();
  const bytes=Uint8Array.from(atob(s.replace(/-/g,"+").replace(/_/g,"/")),x=>x.charCodeAt(0));
  const canonical=btoa(String.fromCharCode(...bytes)).replace(/\+/g,"-").replace(/\//g,"_").replace(/=+$/,"");
  if(s!==canonical)throw Error();
  await crypto.subtle.importKey("spki",bytes,{name:"ECDSA",namedCurve:"P-256"},false,["verify"]);
 }catch{errors.push("LEASE_PUBLIC_P256_SPKI");}
 return {ok:errors.length===0,errors};
}

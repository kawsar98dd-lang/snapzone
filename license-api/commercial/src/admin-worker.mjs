// Directly Access-protected Worker only. No static-assets router, service binding,
// public customer routes, dev identity override, or header-based authentication.
import {createCustomer,changeCustomer,listCustomers} from "./admin-core.mjs";
import {createActivationGrant} from "./activation.mjs";
import {dashboardHtml,dashboardCss,dashboardJs} from "./admin-dashboard.mjs";
const UUID=/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const MAX_BODY=4096;
const headers={
  "Content-Type":"application/json; charset=utf-8","Cache-Control":"no-store, private",
  "X-Content-Type-Options":"nosniff","Referrer-Policy":"no-referrer",
  "Content-Security-Policy":"default-src 'none'; frame-ancestors 'none'; base-uri 'none'",
  "X-Frame-Options":"DENY"
};
const reply=(status,body)=>new Response(JSON.stringify(body),{status,headers});
const exact=(x,keys)=>x&&typeof x==="object"&&!Array.isArray(x)&&Object.keys(x).length===keys.length&&keys.every(k=>Object.hasOwn(x,k));
const error=(status,code)=>reply(status,{error:code});
function configured(env) {
  if(env.ADMIN_ENABLED!=="true" || typeof env.ADMIN_ORIGIN!=="string" ||
    typeof env.ADMIN_AUD!=="string"||!/^[a-f0-9]{64}$/.test(env.ADMIN_AUD)||
    typeof env.ADMIN_EMAIL!=="string"||!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(env.ADMIN_EMAIL)||
    !env.COMMERCIAL_DB) return false;
  try {const url=new URL(env.ADMIN_ORIGIN);return url.protocol==="https:"&&url.origin===env.ADMIN_ORIGIN;}
  catch{return false;}
}
async function authenticated(ctx,env){
  try {
    // ctx.access is created by the Cloudflare runtime, not by HTTP headers.
    const access=ctx?.access;
    if(!access||access.aud!==env.ADMIN_AUD||typeof access.getIdentity!=="function")return false;
    const identity=await access.getIdentity();
    return typeof identity?.email==="string" && identity.email.toLowerCase()===env.ADMIN_EMAIL.toLowerCase();
  }catch{return false;}
}
async function jsonBody(request){
  if(request.headers.get("Content-Type")?.split(";")[0].trim().toLowerCase()!=="application/json")throw Error("BODY");
  const size=request.headers.get("Content-Length");
  if(size!==null&&(!/^\d+$/.test(size)||Number(size)>MAX_BODY))throw Error("BODY");
  if(!request.body)throw Error("BODY");
  const reader=request.body.getReader();
  let bytes=0;const parts=[];
  try{
    while(true){
      const {value,done}=await reader.read();
      if(done)break;
      bytes+=value.byteLength;
      if(bytes>MAX_BODY){await reader.cancel();throw Error("BODY");}
      parts.push(value);
    }
  }finally{reader.releaseLock();}
  const all=new Uint8Array(bytes);let offset=0;
  for(const part of parts){all.set(part,offset);offset+=part.length;}
  return JSON.parse(new TextDecoder("utf-8",{fatal:true}).decode(all));
}
async function activationKey(env){
  // 256-bit random server-only key, hex encoded. No fallback or test key.
  const s=env.ACTIVATION_HMAC_HEX;
  if(typeof s!=="string"||!/^[a-f0-9]{64}$/.test(s))throw Error("CONFIG");
  const bytes=Uint8Array.from(s.match(/../g),x=>parseInt(x,16));
  try{return await crypto.subtle.importKey("raw",bytes,{name:"HMAC",hash:"SHA-256"},false,["sign"]);}
  finally{bytes.fill(0);}
}
function listQuery(url) {
  const names=[...url.searchParams.keys()];
  if(names.some(n=>!["after","limit"].includes(n))||new Set(names).size!==names.length)throw Error("QUERY");
  const after=url.searchParams.get("after"),raw=url.searchParams.get("limit");
  if(raw!==null&&!/^[1-9][0-9]?$/.test(raw))throw Error("QUERY");
  const limit=raw===null?25:Number(raw);
  if(limit>50||(after!==null&&!UUID.test(after)))throw Error("QUERY");
  return {after,limit};
}
async function deviceList(db,customer,license){
  const result=await db.prepare("SELECT device_id,enrolled_at,revoked_at FROM commercial_devices WHERE customer_id=? AND license_id=? AND revoked_at IS NULL LIMIT 2").bind(customer,license).all();
  if(!Array.isArray(result?.results)||result.results.length>1)throw Error("STORAGE");
  return {devices:result.results};
}
async function auditList(db,customer){
  const result=await db.prepare("SELECT event_id,action,created_at FROM commercial_audit WHERE customer_id=? ORDER BY created_at DESC,event_id DESC LIMIT 51").bind(customer).all();
  if(!Array.isArray(result?.results))throw Error("STORAGE");
  return {events:result.results.slice(0,50),partial:result.results.length>50};
}
export default {
  async fetch(request,env,ctx){
    const url=new URL(request.url);
    if(!configured(env))return error(503,"ADMIN_UNAVAILABLE");
    if(url.origin!==env.ADMIN_ORIGIN)return error(403,"ACCESS_DENIED");
    if(!await authenticated(ctx,env))return error(403,"ACCESS_DENIED");
    const method=request.method,path=url.pathname,db=env.COMMERCIAL_DB;
    // No CORS. Mutations require exact same-origin browser request, JSON and custom header.
    if(method==="POST"&&(request.headers.get("Origin")!==env.ADMIN_ORIGIN||
      request.headers.get("X-NAP-Admin")!=="1"||
      (request.headers.has("Sec-Fetch-Site")&&request.headers.get("Sec-Fetch-Site")!=="same-origin")))
      return error(403,"ACCESS_DENIED");
    try {
      // Opt-in only after reviewed project schema migration. In co-deployment this
      // flag must be present on the legacy owner entry as well as the V2 entries.
      const isolated=env.PROJECT_LEGACY_ISOLATION==="true";
      const legacyOnly=async customer=>!isolated||!(await db.prepare("SELECT customer_id FROM commercial_project_customers WHERE customer_id=?").bind(customer).first());
      if(method==="GET"&&!url.search&&["/","/admin","/admin/assets/app.css","/admin/assets/app.js"].includes(path)){
        const type=path.endsWith(".css")?"text/css":path.endsWith(".js")?"text/javascript":"text/html";
        const content=type==="text/css"?dashboardCss:type==="text/javascript"?dashboardJs:dashboardHtml;
        return new Response(content,{headers:{...headers,"Content-Type":type+"; charset=utf-8",
          "Content-Security-Policy":"default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'"}});
      }
      if(method==="GET"&&path==="/admin/v1/summary"&&!url.search){
        const now=Math.floor(Date.now()/1000);
        const row=await db.prepare("SELECT count(*) AS total, coalesce(sum(CASE WHEN c.status='active' AND l.status='active' AND l.expires_at>?1 THEN 1 ELSE 0 END),0) AS active, coalesce(sum(CASE WHEN c.status='active' AND l.status='active' AND l.expires_at<=?1 THEN 1 ELSE 0 END),0) AS expired, coalesce(sum(CASE WHEN c.status<>'active' OR l.status<>'active' THEN 1 ELSE 0 END),0) AS inactive FROM commercial_customers c JOIN commercial_licenses l ON c.customer_id=l.customer_id"+(isolated?" WHERE NOT EXISTS(SELECT 1 FROM commercial_project_customers m WHERE m.customer_id=c.customer_id)":"")).bind(now).first();
        if(!row||![row.total,row.active,row.expired,row.inactive].every(n=>Number.isSafeInteger(n)&&n>=0)||row.total!==row.active+row.expired+row.inactive)throw Error("STORAGE");
        return reply(200,{...row,asOf:now});
      }
      if(method==="GET"&&path==="/admin/v1/session"&&!url.search)return reply(200,{authenticated:true});
      const receiptMatch=path.match(/^\/admin\/v1\/commands\/([a-f0-9-]{36})$/);
      if(method==="GET"&&!url.search&&receiptMatch&&UUID.test(receiptMatch[1])){
        const row=await db.prepare("SELECT command_id,customer_id,license_id,action,expected_revision,created_at FROM commercial_admin_commands WHERE command_id=?").bind(receiptMatch[1]).first();
        if(!row||!await legacyOnly(row.customer_id))return error(404,"RECEIPT_NOT_FOUND");
        return reply(200,{commandId:row.command_id,customer:row.customer_id,license:row.license_id,
          action:row.action,revision:row.expected_revision===null?1:row.expected_revision+1,createdAt:row.created_at});
      }
      if(method==="GET"&&path==="/admin/v1/customers"){
        const q=listQuery(url);
        if(!isolated)return reply(200,await listCustomers(db,q));
        const r=await db.prepare("SELECT c.customer_id,c.label,c.status AS customer_status,l.license_id,l.status AS license_status,l.account_limit,l.feature_mask,l.revision,l.expires_at,EXISTS(SELECT 1 FROM commercial_devices d WHERE d.customer_id=c.customer_id AND d.license_id=l.license_id AND d.revoked_at IS NULL) AS has_device FROM commercial_customers c JOIN commercial_licenses l ON l.customer_id=c.customer_id WHERE c.customer_id>? AND NOT EXISTS(SELECT 1 FROM commercial_project_customers m WHERE m.customer_id=c.customer_id) ORDER BY c.customer_id LIMIT ?").bind(q.after??"",q.limit+1).all();
        if(!Array.isArray(r?.results))throw Error("STORAGE");
        const rows=r.results.slice(0,q.limit);return reply(200,{rows,next:r.results.length>q.limit?rows.at(-1).customer_id:null});
      }
      const deviceMatch=path.match(/^\/admin\/v1\/customers\/([a-f0-9-]{36})\/licenses\/([a-f0-9-]{36})\/devices$/);
      if(method==="GET"&&!url.search&&deviceMatch&&UUID.test(deviceMatch[1])&&UUID.test(deviceMatch[2]))
        return await legacyOnly(deviceMatch[1])?reply(200,await deviceList(db,deviceMatch[1],deviceMatch[2])):error(404,"NOT_FOUND");
      const auditMatch=path.match(/^\/admin\/v1\/customers\/([a-f0-9-]{36})\/audit$/);
      if(method==="GET"&&!url.search&&auditMatch&&UUID.test(auditMatch[1]))return await legacyOnly(auditMatch[1])?reply(200,await auditList(db,auditMatch[1])):error(404,"NOT_FOUND");
      if(method==="POST"&&!url.search&&["/admin/v1/customers","/admin/v1/commands","/admin/v1/activation-grants"].includes(path)){
        let input;
        try{input=await jsonBody(request);}catch{return error(400,"INVALID_BODY");}
        if(path==="/admin/v1/customers")return reply(201,await createCustomer(db,input));
        if(isolated&&(typeof input?.customer!=="string"||!UUID.test(input.customer)||!await legacyOnly(input.customer)))return error(404,"NOT_FOUND");
        if(path==="/admin/v1/commands")return reply(200,await changeCustomer(db,input));
        if(!exact(input,["customer","license"])||![input.customer,input.license].every(x=>typeof x==="string"&&UUID.test(x)))
          return error(400,"INVALID_BODY");
        let key;
        try{key=await activationKey(env);}catch{return error(503,"ACTIVATION_UNAVAILABLE");}
        return reply(201,await createActivationGrant(db,key,input.customer,input.license));
      }
      return error(404,"NOT_FOUND");
    }catch {
      // Do not expose DB errors, labels, request bodies, grants, stack traces or credentials.
      return error(409,"COMMAND_REJECTED_OR_UNCONFIRMED");
    }
  }
};

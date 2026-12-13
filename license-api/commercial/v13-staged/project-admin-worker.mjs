import {confirmSlotRelease} from './project-slot-core.mjs';
import {importGrantKey,issueGrant,revokeGrant} from './project-license-core.mjs';
import legacyAdmin from '../src/admin-worker.mjs';
import {changeCustomer} from '../src/admin-core.mjs';
import {registerProject,createProjectCustomer,listProjects,listProjectCustomers} from './project-core.mjs';
import {assets} from './project-admin-assets.mjs';
export function createProjectAdmin(deps){
 const {legacyAdmin,registerProject,createProjectCustomer,listProjects,listProjectCustomers,changeCustomer,assets}=deps;
 const uuid=/^[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}$/;
 const project=/^[a-z0-9_-]{1,64}$/;
 const isId=x=>typeof x==='string'&&uuid.test(x);
 const exact=(o,keys)=>o&&typeof o==='object'&&!Array.isArray(o)&&Object.keys(o).length===keys.length&&keys.every(k=>Object.hasOwn(o,k));
 const headers={'Cache-Control':'no-store, private','X-Content-Type-Options':'nosniff','Referrer-Policy':'no-referrer','X-Frame-Options':'DENY','Content-Security-Policy':"default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'"};
 const reply=(status,obj)=>new Response(JSON.stringify(obj),{status,headers:{...headers,'Content-Type':'application/json; charset=utf-8'}});
 const reject=(status,error)=>reply(status,{error});
 const now=()=>Math.floor(Date.now()/1000);
 const fail=()=>{throw Error('invalid');};
 const dbRows=async(s,...args)=>{const r=await s.bind(...args).all();if(!Array.isArray(r?.results))fail();return r.results;};
 const first=async(s,...args)=>s.bind(...args).first();
 function page(url,pattern){const keys=[...url.searchParams.keys()];if(keys.some(k=>!['after','limit'].includes(k))||new Set(keys).size!==keys.length)fail();const after=url.searchParams.get('after'),raw=url.searchParams.get('limit');if(after!==null&&!pattern.test(after)||raw!==null&&!/^(?:[1-9]|[1-4][0-9]|50)$/.test(raw))fail();return {after,limit:raw===null?25:Number(raw)};}
 function paged(items,limit,key){if(items.length>limit+1)fail();return {items:items.slice(0,limit),next:items.length>limit?items[limit-1][key]:null};}
 async function body(request){if(request.headers.get('Content-Type')?.split(';')[0].trim().toLowerCase()!=='application/json'||request.headers.has('Content-Encoding')||!request.body)fail();const length=request.headers.get('Content-Length');if(length!==null&&(!/^\d+$/.test(length)||Number(length)>4096))fail();const reader=request.body.getReader(),data=new Uint8Array(4096);let n=0;try{while(true){const {done,value}=await reader.read();if(done)break;if(n+value.byteLength>data.length){await reader.cancel();fail();}data.set(value,n);n+=value.byteLength;}return JSON.parse(new TextDecoder('utf-8',{fatal:true}).decode(data.subarray(0,n)));}finally{data.fill(0);reader.releaseLock();}}
 return {async fetch(request,env,ctx){
  const u=new URL(request.url),path=u.pathname,method=request.method;
  if(env.PROJECT_ADMIN_ENABLED!=='true'||!env.COMMERCIAL_DB||!env.ADMIN_ORIGIN)return reject(503,'ADMIN_UNAVAILABLE');
  if(u.origin!==env.ADMIN_ORIGIN)return reject(403,'ACCESS_DENIED');
  // Reuse existing owner gate, not untrusted headers; real runtime acceptance still required.
  try{const auth=await legacyAdmin.fetch(new Request(env.ADMIN_ORIGIN+'/admin/v1/session'),env,ctx);if(auth.status!==200||(await auth.json()).authenticated!==true)return reject(403,'ACCESS_DENIED');}catch{return reject(403,'ACCESS_DENIED');}
  if(method==='POST'&&(request.headers.get('Origin')!==env.ADMIN_ORIGIN||request.headers.get('X-NAP-Admin')!=='1'||(request.headers.has('Sec-Fetch-Site')&&request.headers.get('Sec-Fetch-Site')!=='same-origin')))return reject(403,'ACCESS_DENIED');
  const db=env.COMMERCIAL_DB;
  try{
   if(method==='GET'&&!u.search&&Object.hasOwn(assets,path)){const [type,content]=assets[path];return new Response(content,{headers:{...headers,'Content-Type':type+'; charset=utf-8'}});}
   if(method==='GET'&&!u.search&&path==='/admin/v2/overview'){
    const row=await db.prepare("SELECT (SELECT count(*) FROM commercial_projects) AS projects,(SELECT count(*) FROM commercial_projects WHERE status='active') AS enabled_projects,count(*) AS customers,coalesce(sum(license_state='active'),0) AS active,coalesce(sum(license_state='inactive'),0) AS inactive,coalesce(sum(license_state='expired'),0) AS expired,coalesce(sum(account_limit),0) AS package_slots,coalesce(sum(used_slots),0) AS used_slots FROM commercial_project_customer_summary").first();if(!row)fail();return reply(200,row);
   }
   if(path==='/admin/v2/projects'){
    if(method==='GET'){const {after,limit}=page(u,project);return reply(200,await listProjects(db,after,limit));}
    if(method==='POST'&&!u.search)return reply(201,await registerProject(db,await body(request)));
   }
   if(method==='GET'&&path==='/admin/v2/legacy'){
    const {after,limit}=page(u,uuid);
    return reply(200,paged(await dbRows(db.prepare("SELECT c.customer_id,c.label,l.license_id,l.account_limit,l.expires_at,l.status AS license_status,c.status AS customer_status FROM commercial_customers c JOIN commercial_licenses l ON l.customer_id=c.customer_id WHERE NOT EXISTS(SELECT 1 FROM commercial_project_customers m WHERE m.customer_id=c.customer_id) AND c.customer_id>? ORDER BY c.customer_id LIMIT ?"),after??'',limit+1),limit,'customer_id'));
   }
   const match=path.match(/^\/admin\/v2\/projects\/([a-z0-9_-]{1,64})(?:\/(customers|status|commands|receipts|tracking|audit|devices|status-receipts|activation-grants|activation-revoke|slot-release|slots|slot-release-receipts|receipt))?$/);
   if(!match)return reject(404,'NOT_FOUND');
   const [,projectId,section]=match;
   const pr=await first(db.prepare('SELECT project_id,label,gmail_label,github_repo,operational_origin,hosting_label,status,created_at FROM commercial_projects WHERE project_id=?'),projectId);
   if(!pr)return reject(404,'NOT_FOUND');
   if(method==='GET'&&!section&&!u.search)return reply(200,pr);
   if(section==='customers'){
    if(method==='GET'){const {after,limit}=page(u,uuid);return reply(200,await listProjectCustomers(db,projectId,after,limit));}
    if(method==='POST'&&!u.search){if(env.PROJECT_LEGACY_ISOLATION!=='true')return reject(409,'LEGACY_ISOLATION_REQUIRED');const input=await body(request);if(!exact(input,['commandId','label','accountLimit','featureMask','expiresAt']))fail();return reply(201,await createProjectCustomer(db,{...input,projectId}));}
   }
   if(method==='POST'&&!u.search&&section==='status'){
    const input=await body(request);if(!exact(input,['commandId','expectedStatus','newStatus'])||!isId(input.commandId)||!['active','disabled'].includes(input.expectedStatus)||!['active','disabled'].includes(input.newStatus)||input.expectedStatus===input.newStatus)fail();
    if(input.newStatus==='active'&&(env.PROJECT_ACTIVATION_READY!=='true'||env.PROJECT_LEGACY_ISOLATION!=='true'))return reject(409,'ACTIVATION_GATE_PENDING');
    const r=await first(db.prepare('INSERT INTO commercial_project_status_commands VALUES(?,?,?,?,?) RETURNING command_id,project_id,new_status'),input.commandId,projectId,input.expectedStatus,input.newStatus,now());if(r?.command_id!==input.commandId||r.project_id!==projectId||r.new_status!==input.newStatus)fail();return reply(200,r);
   }
   if(method==='POST'&&!u.search&&section==='activation-grants'){
    if((env.PROJECT_ACTIVATION_READY!=='true'||env.PROJECT_LEGACY_ISOLATION!=='true'))return reject(409,'ACTIVATION_GATE_PENDING');
    const key=await importGrantKey(env.PROJECT_GRANT_HMAC_HEX);
    return reply(201,await issueGrant(db,key,projectId,await body(request)));
   }
   if(method==='POST'&&!u.search&&section==='activation-revoke')return reply(200,await revokeGrant(db,projectId,await body(request)));
   if(method==='POST'&&!u.search&&section==='slot-release')return reply(200,await confirmSlotRelease(db,projectId,await body(request)));
   if(method==='GET'&&section==='receipt'){
    const keys=[...u.searchParams.keys()],kind=u.searchParams.get('kind'),commandId=u.searchParams.get('id');
    if(keys.length!==2||new Set(keys).size!==2||!keys.includes('kind')||!keys.includes('id')||!isId(commandId))fail();
    const queries={
     customer:"SELECT a.command_id,a.customer_id,a.license_id,a.action,a.expected_revision,a.created_at FROM commercial_admin_commands a JOIN commercial_project_customers m ON m.customer_id=a.customer_id AND m.license_id=a.license_id WHERE m.project_id=? AND a.command_id=?",
     status:"SELECT command_id,project_id,expected_status,new_status,created_at FROM commercial_project_status_commands WHERE project_id=? AND command_id=?",
     release:"SELECT command_id,customer_id,license_id,device_id,slot_id,created_at FROM commercial_v2_slot_releases WHERE project_id=? AND command_id=?"
    };
    if(!Object.hasOwn(queries,kind))fail();const result=await first(db.prepare(queries[kind]),projectId,commandId);
    return result?reply(200,{project:projectId,receipt:result}):reject(404,'RECEIPT_NOT_FOUND');
   }
   if(method==='GET'&&section==='slots'){
    const keys=[...u.searchParams.keys()],customer=u.searchParams.get('customer');
    if(keys.length>1||keys.length===1&&(keys[0]!=='customer'||!isId(customer)))fail();
    const result=await dbRows(db.prepare("SELECT s.customer_id,s.license_id,s.device_id,s.slot_id,CASE WHEN u.slot_id IS NOT NULL THEN 'available' WHEN EXISTS(SELECT 1 FROM commercial_v2_slot_commands c WHERE c.project_id=s.project_id AND c.customer_id=s.customer_id AND c.license_id=s.license_id AND c.slot_id=s.slot_id AND c.action='release-request') THEN 'release-pending' ELSE 'blocked' END AS state FROM commercial_project_slots s LEFT JOIN commercial_v2_usable_slots u ON u.project_id=s.project_id AND u.customer_id=s.customer_id AND u.license_id=s.license_id AND u.device_id=s.device_id AND u.slot_id=s.slot_id WHERE s.project_id=? AND (? IS NULL OR s.customer_id=?) ORDER BY s.customer_id,s.slot_id LIMIT 101"),projectId,customer,customer);
    return reply(200,{items:result.slice(0,100),partial:result.length>100});
   }
   if(method==='GET'&&section==='slot-release-receipts'){
    const {after,limit}=page(u,uuid);
    return reply(200,paged(await dbRows(db.prepare('SELECT command_id,customer_id,license_id,device_id,slot_id,created_at FROM commercial_v2_slot_releases WHERE project_id=? AND command_id>? ORDER BY command_id LIMIT ?'),projectId,after??'',limit+1),limit,'command_id'));
   }
   if(method==='POST'&&!u.search&&section==='commands'){
    const input=await body(request);if(!isId(input?.customer)||!isId(input?.license))fail();
    // Membership immutable: scope check cannot become stale while command runs.
    const member=await first(db.prepare('SELECT customer_id FROM commercial_project_customers WHERE project_id=? AND customer_id=? AND license_id=?'),projectId,input.customer,input.license);
    if(!member)return reject(404,'NOT_FOUND');
    return reply(200,await changeCustomer(db,input));
   }
   if(method==='GET'&&['tracking','receipts','audit','devices','status-receipts'].includes(section)){
    const {after,limit}=page(u,uuid);
    const queries={
     tracking:["SELECT t.reference_id,t.customer_id,t.license_id,t.issued_at,t.expires_at,t.redeemed_at,t.revoked_at,CASE WHEN t.redeemed_at IS NOT NULL THEN 'redeemed' WHEN t.revoked_at IS NOT NULL THEN 'revoked' WHEN t.expires_at<=unixepoch() THEN 'expired' WHEN g.reference_id IS NULL OR q.revision<>g.revision OR q.license_state<>'active' THEN 'invalidated' ELSE 'issued' END AS state FROM commercial_project_activation_tracking t LEFT JOIN commercial_v2_grants g ON g.reference_id=t.reference_id JOIN commercial_project_customer_summary q ON q.project_id=t.project_id AND q.customer_id=t.customer_id AND q.license_id=t.license_id WHERE t.project_id=? AND t.reference_id>? ORDER BY t.reference_id LIMIT ?",'reference_id'],
     receipts:["SELECT a.command_id,a.customer_id,a.license_id,a.action,a.expected_revision,a.created_at FROM commercial_admin_commands a JOIN commercial_project_customers m ON m.customer_id=a.customer_id AND m.license_id=a.license_id WHERE m.project_id=? AND a.command_id>? ORDER BY a.command_id LIMIT ?",'command_id'],
     audit:["SELECT a.event_id,a.customer_id,a.action,a.created_at FROM commercial_audit a JOIN commercial_project_customers m ON m.customer_id=a.customer_id WHERE m.project_id=? AND a.event_id>? ORDER BY a.event_id LIMIT ?",'event_id'],
     devices:["SELECT d.device_id,d.customer_id,d.license_id,d.enrolled_at,d.revoked_at FROM commercial_devices d JOIN commercial_project_customers m ON m.customer_id=d.customer_id AND m.license_id=d.license_id WHERE m.project_id=? AND d.device_id>? ORDER BY d.device_id LIMIT ?",'device_id'],
     'status-receipts':["SELECT command_id,project_id,expected_status,new_status,created_at FROM commercial_project_status_commands WHERE project_id=? AND command_id>? ORDER BY command_id LIMIT ?",'command_id']
    };
    const [query,key]=queries[section];return reply(200,paged(await dbRows(db.prepare(query),projectId,after??'',limit+1),limit,key));
   }
   return reject(404,'NOT_FOUND');
  }catch{return reject(409,'COMMAND_REJECTED_OR_UNCONFIRMED');}
 }};
}
export default createProjectAdmin({legacyAdmin,changeCustomer,registerProject,createProjectCustomer,listProjects,listProjectCustomers,assets});

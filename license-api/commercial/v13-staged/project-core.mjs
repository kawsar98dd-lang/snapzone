// Trusted master-admin internal core, NOT a public route or authorization layer.
const idPattern=/^[a-z0-9_-]{1,64}$/;
const uuid=/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const exact=(o,k)=>o&&typeof o==='object'&&!Array.isArray(o)&&Object.keys(o).length===k.length&&k.every(x=>Object.hasOwn(o,x));
const clean=(s,n)=>typeof s==='string'&&s.length>0&&s.length<=n&&s===s.trim()&&!/[\x00-\x1f\x7f]/.test(s);
const positive=n=>Number.isSafeInteger(n)&&n>0;
const deny=()=>Error('PROJECT_COMMAND_DENIED_OR_UNCONFIRMED');
function origin(s){try{const u=new URL(s);return s.length<=253&&u.protocol==='https:'&&u.origin===s&&!u.username&&!u.password;}catch{return false;}}
export async function registerProject(db,input,now=Math.floor(Date.now()/1000)){
 if(!exact(input,['projectId','label','gmailLabel','githubRepo','operationalOrigin','hostingLabel'])||typeof input.projectId!=='string'||!idPattern.test(input.projectId)||!clean(input.label,120)||!clean(input.gmailLabel,254)||!clean(input.githubRepo,200)||!(/^[A-Za-z0-9_.-]+\/[A-Za-z0-9_.-]+$/.test(input.githubRepo))||typeof input.operationalOrigin!=='string'||!origin(input.operationalOrigin)||!clean(input.hostingLabel,120)||!positive(now))throw deny();
 const row=await db.prepare("INSERT INTO commercial_projects(project_id,label,gmail_label,github_repo,operational_origin,hosting_label,status,created_at) VALUES(?,?,?,?,?,?,'disabled',?) RETURNING project_id,status").bind(input.projectId,input.label,input.gmailLabel,input.githubRepo,input.operationalOrigin,input.hostingLabel,now).first();
 if(row?.project_id!==input.projectId||row.status!=='disabled')throw deny();
 return {projectId:row.project_id,status:row.status};
}
export async function createProjectCustomer(db,input,now=Math.floor(Date.now()/1000)){
 if(!exact(input,['projectId','commandId','label','accountLimit','featureMask','expiresAt'])||typeof input.projectId!=='string'||!idPattern.test(input.projectId)||typeof input.commandId!=='string'||!uuid.test(input.commandId)||!clean(input.label,120)||![5,10,15,20,30].includes(input.accountLimit)||!Number.isInteger(input.featureMask)||input.featureMask<0||input.featureMask>31||!positive(now)||!positive(input.expiresAt)||input.expiresAt<=now)throw deny();
 const customer=crypto.randomUUID(),license=crypto.randomUUID();
 const row=await db.prepare('INSERT INTO commercial_project_customer_commands(command_id,project_id,customer_id,license_id,label,account_limit,feature_mask,created_at,expires_at,second_event_id) VALUES(?,?,?,?,?,?,?,?,?,?) RETURNING project_id,customer_id,license_id').bind(input.commandId,input.projectId,customer,license,input.label,input.accountLimit,input.featureMask,now,input.expiresAt,crypto.randomUUID()).first();
 if(row?.project_id!==input.projectId||row.customer_id!==customer||row.license_id!==license)throw deny();
 return {projectId:input.projectId,customer,license};
}
function page(after,limit,pattern){if(after!==null&&(typeof after!=='string'||!pattern.test(after))||!Number.isInteger(limit)||limit<1||limit>50)throw deny();}
function rows(result,limit,key){if(!Array.isArray(result?.results)||result.results.length>limit+1)throw deny();const items=result.results.slice(0,limit);return {items,next:result.results.length>limit?items.at(-1)[key]:null};}
export async function listProjects(db,after=null,limit=25){
 page(after,limit,idPattern);
 return rows(await db.prepare('SELECT project_id,label,gmail_label,github_repo,operational_origin,hosting_label,status,created_at FROM commercial_projects WHERE project_id>? ORDER BY project_id LIMIT ?').bind(after??'',limit+1).all(),limit,'project_id');
}
export async function listProjectCustomers(db,projectId,after=null,limit=25){
 if(typeof projectId!=='string'||!idPattern.test(projectId))throw deny();page(after,limit,uuid);
 return rows(await db.prepare('SELECT *,max(0,account_limit-used_slots) AS available_slots,max(0,used_slots-account_limit) AS excess_slots FROM commercial_project_customer_summary WHERE project_id=? AND customer_id>? ORDER BY customer_id LIMIT ?').bind(projectId,after??'',limit+1).all(),limit,'customer_id');
}

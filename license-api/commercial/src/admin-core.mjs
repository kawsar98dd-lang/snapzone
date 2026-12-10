// Trusted internal service only. No HTTP routes and no implicit admin authentication.
// Every call must be authorized by a future owner-only gateway.
const uuid=/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const id=v=>typeof v==="string" && uuid.test(v);
const positive=v=>Number.isSafeInteger(v)&&v>0;
const deny=()=>new Error("ADMIN_COMMAND_DENIED");
const clock=()=>Math.floor(Date.now()/1000);
const exact=(x,keys)=>x&&typeof x==="object"&&!Array.isArray(x)&&Object.keys(x).length===keys.length&&keys.every(k=>Object.hasOwn(x,k));
const packageValid=(limit,mask)=>[5,10,15,20,30].includes(limit)&&Number.isInteger(mask)&&mask>=0&&mask<=31;
const SQL="INSERT INTO commercial_admin_commands(command_id,customer_id,license_id,action,expected_revision,account_limit,feature_mask,expires_at,device_id,label,created_at,second_event_id) VALUES(?,?,?,?,?,?,?,?,?,?,?,?) RETURNING command_id,customer_id,license_id,action";
async function execute(db,values) {
  const row=await db.prepare(SQL).bind(...values).first();
  if(!row||row.command_id!==values[0]||row.customer_id!==values[1]||row.license_id!==values[2]||row.action!==values[3])throw deny();
  return {commandId:row.command_id,customer:row.customer_id,license:row.license_id,action:row.action,
    revision:values[4]===null?1:values[4]+1};
}
export async function createCustomer(db,input,nowClock=clock) {
  try {
    if(!exact(input,["commandId","label","accountLimit","featureMask","expiresAt"])||!id(input.commandId))throw deny();
    const now=nowClock(),label=typeof input.label==="string"?input.label.trim():"";
    if(!positive(now)||label.length<1||label.length>120||/[\x00-\x1f\x7f]/.test(label)||
      !packageValid(input.accountLimit,input.featureMask)||!positive(input.expiresAt)||input.expiresAt<=now)throw deny();
    return await execute(db,[input.commandId,crypto.randomUUID(),crypto.randomUUID(),"create",null,input.accountLimit,input.featureMask,input.expiresAt,null,label,now,crypto.randomUUID()]);
  } catch {throw deny();}
}
export async function changeCustomer(db,input,nowClock=clock) {
  try {
    const base=["commandId","customer","license","expectedRevision","action"];
    const extras={package:["accountLimit","featureMask"],renew:["expiresAt"],suspend:[],resume:[],revoke:[],device_revoke:["device"]};
    if(!input||!Object.hasOwn(extras,input.action)||!exact(input,[...base,...extras[input.action]])||
      ![input.commandId,input.customer,input.license].every(id)||!positive(input.expectedRevision)||
      input.expectedRevision>=Number.MAX_SAFE_INTEGER)throw deny();
    const now=nowClock();
    if(!positive(now))throw deny();
    if(input.action==="package"&&!packageValid(input.accountLimit,input.featureMask))throw deny();
    if(input.action==="renew"&&(!positive(input.expiresAt)||input.expiresAt<=now))throw deny();
    if(input.action==="device_revoke"&&!id(input.device))throw deny();
    return await execute(db,[input.commandId,input.customer,input.license,input.action,input.expectedRevision,
      input.accountLimit??null,input.featureMask??null,input.expiresAt??null,input.device??null,null,now,null]);
  }catch{throw deny();}
}
// Explicit, bounded owner-only listing; no credentials, device fingerprint or Telegram data.
export async function listCustomers(db,{after=null,limit=25}={}) {
  if((after!==null&&!id(after))||!Number.isInteger(limit)||limit<1||limit>50)throw deny();
  const result=await db.prepare("SELECT c.customer_id,c.label,c.status AS customer_status,l.license_id,l.status AS license_status,l.account_limit,l.feature_mask,l.revision,l.expires_at, EXISTS(SELECT 1 FROM commercial_devices d WHERE d.customer_id=c.customer_id AND d.license_id=l.license_id AND d.revoked_at IS NULL) AS has_device FROM commercial_customers c JOIN commercial_licenses l ON l.customer_id=c.customer_id WHERE c.customer_id>? ORDER BY c.customer_id LIMIT ?").bind(after??"",limit+1).all();
  if(!Array.isArray(result?.results))throw deny();
  const rows=result.results.slice(0,limit);
  return {rows,next:result.results.length>limit?rows.at(-1).customer_id:null};
}

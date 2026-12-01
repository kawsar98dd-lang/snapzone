export class ApiError extends Error { constructor(public code:string, public status:number, message:string){super(message)} }
export const now=()=>Math.floor(Date.now()/1000);
export const id=()=>crypto.randomUUID();
export const token=()=>Array.from(crypto.getRandomValues(new Uint8Array(32)),x=>x.toString(16).padStart(2,'0')).join('');
export async function hash(s:string){return Array.from(new Uint8Array(await crypto.subtle.digest('SHA-256',new TextEncoder().encode(s))),x=>x.toString(16).padStart(2,'0')).join('')}
export function safeEqual(a:string,b:string){let n=a.length^b.length;for(let i=0;i<Math.max(a.length,b.length);i++)n|=(a.charCodeAt(i)||0)^(b.charCodeAt(i)||0);return n===0}
export function fail(code:string,status:number,msg:string):never{throw new ApiError(code,status,msg)}
export function str(v:unknown,max=200):string{if(typeof v!=='string'||!v.trim()||v.length>max) return fail('INVALID_REQUEST',400,'Invalid text');return v.trim()}
export function integer(v:unknown,min:number,max:number):number{if(typeof v!=='number'||!Number.isSafeInteger(v)||v<min||v>max)return fail('INVALID_REQUEST',400,'Invalid number');return v}
export function uuid(v:unknown){let s=str(v,36);if(!/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(s))return fail('INVALID_REQUEST',400,'Invalid ID');return s}
export async function body(r:Request):Promise<Record<string,unknown>>{if(!/^application\/json(?:\s*;\s*charset=utf-8)?$/i.test(r.headers.get('Content-Type')||''))return fail('INVALID_REQUEST',415,'JSON content type required');const reader=r.body?.getReader();if(!reader)return fail('INVALID_REQUEST',400,'Body required');let size=0;let chunks:Uint8Array[]=[];while(true){const {value,done}=await reader.read();if(done)break;size+=value.byteLength;if(size>65536){await reader.cancel();return fail('INVALID_REQUEST',413,'Body too large')}chunks.push(value)}let bytes=new Uint8Array(size);let pos=0;for(const c of chunks){bytes.set(c,pos);pos+=c.length}try{let v=JSON.parse(new TextDecoder('utf-8',{fatal:true}).decode(bytes));if(!v||typeof v!=='object'||Array.isArray(v))throw Error();return v}catch{return fail('INVALID_REQUEST',400,'Invalid JSON')}}
export function bearer(r:Request){const a=r.headers.get('Authorization')||'';if(!/^Bearer [0-9a-f]{64}$/.test(a))return fail('AUTH_EXPIRED',401,'Authentication required');return a.slice(7)}
export function targets(v:unknown){if(!Array.isArray(v)||v.length<1||v.length>10)return fail('INVALID_REQUEST',400,'Select 1–10 authorized targets');return [...new Set(v.map(uuid))]}
export const json=(v:unknown,status=200)=>new Response(JSON.stringify(v),{status,headers:{'Content-Type':'application/json','Cache-Control':'no-store','X-Content-Type-Options':'nosniff'}});

export interface Result<T=Record<string,unknown>>{results:T[];success:boolean;meta:{changes:number}}
export interface Statement{bind(...v:unknown[]):Statement;first<T=Record<string,unknown>>():Promise<T|null>;all<T=Record<string,unknown>>():Promise<Result<T>>;run():Promise<Result>}
export interface DB{prepare(s:string):Statement;batch(s:Statement[]):Promise<Result[]>}
export interface MediaBucket{put(key:string,value:ArrayBuffer,options?:{httpMetadata:{contentType:string}}):Promise<unknown>;get(key:string):Promise<{size:number;arrayBuffer():Promise<ArrayBuffer>}|null>;head(key:string):Promise<{size:number}|null>;delete(key:string):Promise<void>}
export interface Env{OWNER_PERSONAL_DELIVERY?:string;OWNER_PERSONAL_MEDIA?:string;OWNER_PERSONAL_USER_ID?:string;OWNER_PERSONAL_CHANNEL_ID?:string;OWNER_PERSONAL_MONITOR?:string;LIVE_BOT_PILOT?:string;LIVE_BOT_MEDIA?:string;LIVE_BOT_ID?:string;LIVE_BOT_CHAT_ID?:string;LICENSE_PUBLIC_KEY?:string;MEDIA?:MediaBucket;OWNER_AUTH_SECRET?:string;DB:DB;DEPLOYMENT_ID:string;WORKER_AUTH_SECRET?:string;DEV_MOCK?:string}
export const q=(e:Env,s:string,...a:unknown[])=>e.DB.prepare(s).bind(...a);
export async function all(e:Env,s:string,...a:unknown[]){return (await q(e,s,...a).all()).results}

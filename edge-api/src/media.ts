import {body,fail,hash,id,integer,json,now,str,uuid} from './core.js';
import {all,Env,q} from './db.js';
const MAX=8*1024*1024, QUOTA=64*1024*1024;
const types=new Set(['image/jpeg','image/png','image/webp','video/mp4']);
type Media={id:string;object_key:string;size_bytes:number;sha256:string;mime:string;state:string};
// Magic-byte screening only; not a full decoder, malware scan or MP4 validation.
export function matchesMediaHeader(bytes:ArrayBuffer,mime:string):boolean{
 const b=new Uint8Array(bytes),starts=(offset:number,seq:number[])=>b.length>=offset+seq.length&&seq.every((n,i)=>b[offset+i]===n);
 switch(mime){
 case 'image/png':return b.length>=24&&starts(0,[137,80,78,71,13,10,26,10])&&starts(8,[0,0,0,13,73,72,68,82]);
 case 'image/jpeg':return b.length>=4&&starts(0,[255,216,255])&&starts(b.length-2,[255,217]);
 case 'image/webp':return b.length>=16&&starts(0,[82,73,70,70])&&starts(8,[87,69,66,80])&&(starts(12,[86,80,56,32])||starts(12,[86,80,56,76])||starts(12,[86,80,56,88]));
 case 'video/mp4':{if(b.length<16||!starts(4,[102,116,121,112]))return false;const size=new DataView(bytes).getUint32(0);return size>=16&&size<=b.length;}
 default:return false;
 }
}
async function readBytes(r:Request,max:number){let rd=r.body?.getReader();if(!rd)fail('INVALID_REQUEST',400,'Media body required');let chunks:Uint8Array[]=[],size=0;while(true){let {value,done}=await rd.read();if(done||!value)break;size+=value.length;if(size>max){await rd.cancel();fail('INVALID_REQUEST',413,'Media exceeds reservation')}chunks.push(value)}let out=new Uint8Array(size),pos=0;for(let c of chunks){out.set(c,pos);pos+=c.length}return out.buffer}
export async function mediaRoute(e:Env,r:Request,p:string,m:string,_device:string){
 const bucket=e.MEDIA;if(!bucket)fail('MEDIA_DISABLED',503,'Media storage not configured');
 if(p==='/v1/media'&&m==='GET')return json({items:await all(e,'SELECT id,size_bytes,mime,state,created_at FROM media ORDER BY created_at DESC LIMIT 100')});
 if(p==='/v1/media/init'&&m==='POST'){
  const b=await body(r),size=integer(b.size_bytes,1,MAX),mime=str(b.mime,50),sha=str(b.sha256,64).toLowerCase();if(!types.has(mime)||! /^[a-f0-9]{64}$/.test(sha))fail('INVALID_REQUEST',400,'Invalid media metadata');
  const requestKey=await hash(_device+':'+str(r.headers.get('Idempotency-Key'),100));
  const existing=()=>q(e,'SELECT * FROM media WHERE reservation_key=?',requestKey).first<Media>();
  const response=(row:Media)=>{if(row.size_bytes!==size||row.mime!==mime||row.sha256!==sha)fail('CONFLICT',409,'Reservation key reused with different metadata');return json({id:row.id,upload_path:`/v1/media/${row.id}/upload`,method:'PUT',max_bytes:size},201)};
  const old=await existing();if(old)return response(old);
  const i=id(),key=`${e.DEPLOYMENT_ID}/media/${i}`;
  const inserted=await q(e,"INSERT OR IGNORE INTO media(id,object_key,sha256,size_bytes,mime,state,created_at,reservation_key) SELECT ?,?,?,?,?,'reserved',?,? WHERE (SELECT COALESCE(SUM(size_bytes),0) FROM media)+?<=? AND (SELECT count(*) FROM media)<500",i,key,sha,size,mime,now(),requestKey,size,QUOTA).run();if(!inserted.meta.changes){const concurrent=await existing();if(concurrent)return response(concurrent);fail('QUOTA_EXCEEDED',429,'Media quota reached');}
  return json({id:i,upload_path:`/v1/media/${i}/upload`,method:'PUT',max_bytes:size},201);
 }
 const match=p.match(/^\/v1\/media\/([^/]+)(?:\/(upload|complete))?$/);if(!match)fail('NOT_IMPLEMENTED',501,'Media route unavailable');const i=uuid(match[1]);const row=await q(e,'SELECT * FROM media WHERE id=?',i).first<Media>();if(!row)fail('INVALID_REQUEST',404,'Media not found');
 if(m==='PUT'&&match[2]==='upload'){
  if(row.state!=='reserved')fail('CONFLICT',409,'Media not reserved');if(r.headers.get('Content-Type')!==row.mime)fail('INVALID_REQUEST',400,'Content type mismatch');const bytes=await readBytes(r,row.size_bytes);const sha=Array.from(new Uint8Array(await crypto.subtle.digest('SHA-256',bytes)),x=>x.toString(16).padStart(2,'0')).join('');if(bytes.byteLength!==row.size_bytes||sha!==row.sha256)fail('INVALID_REQUEST',400,'Size or checksum mismatch');
  if(!matchesMediaHeader(bytes,row.mime))fail('INVALID_REQUEST',400,'Media header does not match declared type');
  const lock=await q(e,"UPDATE media SET state='uploading' WHERE id=? AND state='reserved'",i).run();if(!lock.meta.changes)fail('CONFLICT',409,'Media changed');
  // A failed or interrupted put stays locked for explicit operator recovery, never falsely ready.
  await bucket.put(row.object_key,bytes,{httpMetadata:{contentType:row.mime}});await q(e,"UPDATE media SET state='uploaded' WHERE id=? AND state='uploading'",i).run();return json({uploaded:true});
 }
 if(m==='POST'&&match[2]==='complete'){
  if(row.state==='ready')return json({id:i,state:'ready'});if(row.state!=='uploaded')fail('CONFLICT',409,'Upload incomplete');const obj=await bucket.head(row.object_key);if(!obj||obj.size!==row.size_bytes)fail('CONFLICT',409,'Stored object mismatch');const x=await q(e,"UPDATE media SET state='ready' WHERE id=? AND state='uploaded'",i).run();if(!x.meta.changes)fail('CONFLICT',409,'Media changed');return json({id:i,state:'ready'});
 }
 if(m==='DELETE'&&!match[2]){
  const lock=await q(e,"UPDATE media SET state='deleting' WHERE id=? AND state IN ('reserved','uploaded','ready','deleting') AND NOT EXISTS(SELECT 1 FROM post_media WHERE media_id=?)",i,i).run();if(!lock.meta.changes)fail('CONFLICT',409,'Media busy or referenced');await bucket.delete(row.object_key);await q(e,"DELETE FROM media WHERE id=? AND state='deleting'",i).run();return json({deleted:true});
 }
 return fail('NOT_IMPLEMENTED',501,'Media route unavailable');
}

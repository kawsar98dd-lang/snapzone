// Loopback-only browser harness: real admin Worker + actual migrations, synthetic Access identity.
import {createServer} from 'node:http';
import {DatabaseSync} from 'node:sqlite';
import {readFileSync,readdirSync} from 'node:fs';
import {bindD1TestArgs} from '../test/sqlite-bindings.mjs';
import admin from './project-admin-worker.mjs';
const port=17385,local='http://127.0.0.1:'+port,owner='https://owner.example.test';
const sql=new DatabaseSync(':memory:');sql.exec('PRAGMA foreign_keys=ON');
for(const [dir,pattern,n] of [['../migrations/',/^000[1-4]_.*\.sql$/,4],['./',/^000[5-9]_.*\.sql$/,5]]){
 const base=new URL(dir,import.meta.url),names=readdirSync(base).filter(x=>pattern.test(x)).sort();
 if(names.length!==n)throw Error('missing migration');
 for(const name of names)sql.exec(readFileSync(new URL(name,base),'utf8'));
}
const db={prepare(q){
 function bound(args){const stmt=()=>sql.prepare(q),params=()=>bindD1TestArgs(q,args);return{
  async first(){return stmt().get(...params())??null},async all(){return {results:stmt().all(...params())}},
  async run(){return {meta:{changes:Number(stmt().run(...params()).changes)}}}
 }}
 return {...bound([]),bind(...args){return bound(args)}};
}};
const aud='a'.repeat(64),email='fixture@example.test';
const env={COMMERCIAL_DB:db,ADMIN_ENABLED:'true',ADMIN_ORIGIN:owner,ADMIN_AUD:aud,ADMIN_EMAIL:email,PROJECT_ADMIN_ENABLED:'true',PROJECT_LEGACY_ISOLATION:'true',PROJECT_ACTIVATION_READY:'true',PROJECT_GRANT_HMAC_HEX:'b'.repeat(64)};
const ctx={access:{aud,getIdentity:async()=>({email})}};
createServer(async(req,res)=>{
 try{
  if(req.headers.host!=='127.0.0.1:'+port||!req.url?.startsWith('/admin/v2')){res.writeHead(404).end();return;}
  const headers=new Headers();
  for(const [k,v] of Object.entries(req.headers))if(typeof v==='string')headers.set(k,v);
  // Translate only the test browser's exact loopback origin for the HTTPS-only handler.
  if(headers.get('origin')===local)headers.set('origin',owner);
  let body; if(req.method==='POST'){const chunks=[];let n=0;for await(const c of req){n+=c.length;if(n>4096){res.writeHead(413).end();return;}chunks.push(c);}body=Buffer.concat(chunks);}
  const response=await admin.fetch(new Request(owner+req.url,{method:req.method,headers,...(body?{body}:{})}),env,ctx);
  res.writeHead(response.status,Object.fromEntries(response.headers));res.end(Buffer.from(await response.arrayBuffer()));
 }catch{res.writeHead(500).end('fixture failed');}
}).listen(port,'127.0.0.1',()=>console.log('BROWSER_FIXTURE_READY'));

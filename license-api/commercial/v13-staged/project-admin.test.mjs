import test from 'node:test';
import assert from 'node:assert/strict';
import {createProjectAdmin} from './project-admin-worker.mjs';
const env={PROJECT_ADMIN_ENABLED:'true',ADMIN_ORIGIN:'https://owner.example',COMMERCIAL_DB:{}};
const ok={fetch:async()=>Response.json({authenticated:true})};
const denied={fetch:async()=>new Response('',{status:403})};
function worker(extra={}){return createProjectAdmin({legacyAdmin:ok,assets:{},...extra});}
function req(path,method='GET',data,headers={}){return new Request('https://owner.example'+path,{method,headers,...(data===undefined?{}:{body:JSON.stringify(data)})});}
test('disabled gate',async()=>assert.equal((await worker().fetch(req('/admin/v2/overview'),{...env,PROJECT_ADMIN_ENABLED:'false'})).status,503));
test('unauthenticated owner denied',async()=>assert.equal((await worker({legacyAdmin:denied}).fetch(req('/admin/v2/overview'),env)).status,403));
test('wrong origin denied',async()=>assert.equal((await worker().fetch(new Request('https://other.example/admin/v2'),env)).status,403));
test('CSRF denied',async()=>assert.equal((await worker().fetch(req('/admin/v2/projects','POST',{}),env)).status,403));
test('unknown route denied',async()=>assert.equal((await worker().fetch(req('/admin/v1/customers'),env)).status,404));
test('duplicate query rejected',async()=>assert.equal((await worker().fetch(req('/admin/v2/projects?limit=1&limit=2'),env)).status,409));
test('bounded project list',async()=>{let seen;const w=worker({listProjects:async(db,a,l)=>(seen=[a,l],{items:[],next:null})});assert.equal((await w.fetch(req('/admin/v2/projects?limit=50'),env)).status,200);assert.deepEqual(seen,[null,50]);});
const headers={'Origin':env.ADMIN_ORIGIN,'X-NAP-Admin':'1','Content-Type':'application/json'};
const id='11111111-1111-1111-1111-111111111111';
function mockDb(member){return {prepare(sql){return {bind(){return {first:async()=>sql.includes('FROM commercial_projects')?{project_id:'one',status:'disabled'}:member};}};}};}
test('cross-project mutation denied',async()=>{let called=false;const w=worker({changeCustomer:async()=>{called=true;}});const r=await w.fetch(req('/admin/v2/projects/one/commands','POST',{customer:id,license:id},headers),{...env,COMMERCIAL_DB:mockDb(null)});assert.equal(r.status,404);assert.equal(called,false);});
test('activation enable gate pending',async()=>{const r=await worker().fetch(req('/admin/v2/projects/one/status','POST',{commandId:id,expectedStatus:'disabled',newStatus:'active'},headers),{...env,COMMERCIAL_DB:mockDb(null)});assert.equal(r.status,409);assert.equal((await r.json()).error,'ACTIVATION_GATE_PENDING');});
test('oversized body denied',async()=>{const r=await worker().fetch(req('/admin/v2/projects','POST',{label:'x'.repeat(5000)},headers),env);assert.equal(r.status,409);});

// Staged entrypoint for the EXISTING primary public customer Worker only.
import legacy from '../src/customer-worker.mjs';
import project from './project-license-worker.mjs';
const unavailable=()=>new Response(JSON.stringify({error:'UNAVAILABLE'}),{status:503,headers:{'Content-Type':'application/json; charset=utf-8','Cache-Control':'no-store','X-Content-Type-Options':'nosniff'}});
export default {
 async fetch(request,env,ctx){
  const path=new URL(request.url).pathname;
  if(path==='/v2'||path.startsWith('/v2/')){
   if(env.PROJECT_COEXISTENCE_READY!=='true'||env.PROJECT_LEGACY_ISOLATION!=='true')return unavailable();
   return project.fetch(request,env,ctx);
  }
  return legacy.fetch(request,env,ctx);
 },
 async scheduled(controller,env,ctx){
  if(env.PROJECT_COEXISTENCE_READY==='true'&&env.PROJECT_LEGACY_ISOLATION==='true')await project.scheduled(controller,env,ctx);
 }
};

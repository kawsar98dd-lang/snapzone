// Staged entrypoint for the EXISTING primary Access-protected admin Worker.
// Legacy isolation must remain true after any project-scoped customer is created.
import legacy from '../src/admin-worker.mjs';
import project from './project-admin-worker.mjs';
const unavailable=()=>new Response(JSON.stringify({error:'ADMIN_UNAVAILABLE'}),{status:503,headers:{'Content-Type':'application/json; charset=utf-8','Cache-Control':'no-store','X-Content-Type-Options':'nosniff'}});
export default {async fetch(request,env,ctx){
 const path=new URL(request.url).pathname;
 if(path==='/admin/v2'||path.startsWith('/admin/v2/')){
  if(env.PROJECT_COEXISTENCE_READY!=='true'||env.PROJECT_LEGACY_ISOLATION!=='true')return unavailable();
  return project.fetch(request,env,ctx);
 }
 return legacy.fetch(request,env,ctx);
}};

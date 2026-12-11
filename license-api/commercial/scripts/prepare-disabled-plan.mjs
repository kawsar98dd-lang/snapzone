import {readFileSync,mkdirSync,writeFileSync} from 'node:fs';
import {join} from 'node:path';
import {createDisabledPlan} from '../src/deployment-plan.mjs';
try{
  if(process.argv.length!==4)throw Error('INPUT');
  const bytes=readFileSync(process.argv[2]);if(bytes.length>8192)throw Error('INPUT');
  const plan=await createDisabledPlan(JSON.parse(bytes.toString('utf8')));
  // Exclusive new directory and files. No replacement of existing configuration.
  const output=process.argv[3];mkdirSync(output,{mode:0o700});
  for(const [name,value] of Object.entries({'wrangler.admin.disabled.json':plan.admin,'wrangler.customer.disabled.json':plan.customer,'android-public-review.json':plan.android})){
    writeFileSync(join(output,name),JSON.stringify(value,null,2)+'\n',{flag:'wx',mode:0o600});
  }
  console.log('DISABLED_PLAN_CREATED_NO_DEPLOY');
}catch{console.error('DISABLED_PLAN_FAILED');process.exitCode=1;}

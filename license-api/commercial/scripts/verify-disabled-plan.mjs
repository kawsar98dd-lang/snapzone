import {readFileSync,lstatSync} from 'node:fs';
import {join} from 'node:path';
import {isDeepStrictEqual} from 'node:util';
import {createDisabledPlan} from '../src/deployment-plan.mjs';
export function readReviewJson(path){
  const info=lstatSync(path);
  if(!info.isFile()||info.size>8192)throw Error('REVIEW_FILE');
  return JSON.parse(readFileSync(path,'utf8'));
}
export async function verifyDisabledPlan(input,dir){
  const expected=await createDisabledPlan(input);
  const files={'wrangler.admin.disabled.json':expected.admin,'wrangler.customer.disabled.json':expected.customer,'android-public-review.json':expected.android};
  for(const [name,value] of Object.entries(files)){
    if(!isDeepStrictEqual(readReviewJson(join(dir,name)),value))throw Error('PLAN_MISMATCH');
  }
  return true;
}
// Importing this module never executes the CLI or changes files.
import {pathToFileURL} from 'node:url';
if(process.argv[1]&&import.meta.url===pathToFileURL(process.argv[1]).href){
  try{
    if(process.argv.length!==4)throw Error('INPUT');
    await verifyDisabledPlan(readReviewJson(process.argv[2]),process.argv[3]);
    console.log('DISABLED_PLAN_MATCH_NO_DEPLOY');
  }catch{console.error('DISABLED_PLAN_VERIFICATION_FAILED');process.exitCode=1;}
}

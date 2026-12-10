import {readFileSync} from "node:fs";
import {validateDeploymentMetadata} from "../src/deployment-preflight.mjs";
try {
 if(process.argv.length!==3)throw Error("INPUT");
 const raw=readFileSync(process.argv[2]);if(raw.length>8192)throw Error("INPUT");
 const result=await validateDeploymentMetadata(JSON.parse(raw.toString("utf8")));
 console.log(JSON.stringify(result));
 if(!result.ok)process.exitCode=1;
}catch{console.error("PREFLIGHT_INPUT_INVALID");process.exitCode=1;}

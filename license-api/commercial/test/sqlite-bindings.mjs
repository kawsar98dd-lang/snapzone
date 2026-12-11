// Local D1 test adapter only. Node 22 minor versions differ on binding ?NNN
// placeholders positionally. These fixed SQL statements use either all numbered
// or all anonymous parameters; bind the numbered form explicitly.
export function bindD1TestArgs(query,args){
  const numbers=[...query.matchAll(/\?(\d+)/g)].map(m=>Number(m[1]));
  if(!numbers.length)return args;
  if(/\?(?!\d)/.test(query)||Math.max(...numbers)!==args.length||
     new Set(numbers).size!==args.length)throw new Error("Invalid numbered test SQL parameters");
  return [Object.fromEntries(args.map((value,i)=>["?"+(i+1),value]))];
}

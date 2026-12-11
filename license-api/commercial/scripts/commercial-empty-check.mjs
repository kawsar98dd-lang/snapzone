// Fixed single-table, read-only existence probes. Never fetch customer fields.
export async function verifyEmptyCommercialTables(tables,query,onTable=()=>{}){
  if(!Array.isArray(tables)||tables.length!==9||new Set(tables).size!==9||tables.some(t=>typeof t!=='string'||!/^commercial_[a-z0-9_]+$/.test(t)))throw Error('TABLE_SET');
  for(const [i,table] of tables.entries()){
    onTable(i+1);
    const result=await query('SELECT 1 AS present FROM '+table+' LIMIT 1');
    if(!Array.isArray(result)||result.length!==1||result[0]?.success!==true||!Array.isArray(result[0].results))throw Error('DATA_QUERY_RESPONSE');
    if(result[0].results.length!==0)throw Error('EXISTING_COMMERCIAL_DATA_STOP');
  }
  return true;
}

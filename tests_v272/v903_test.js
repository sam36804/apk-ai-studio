const assert=require('assert'),fs=require('fs'),vm=require('vm');let store={apkstudio_v9_autonomy:'assist'};
const sb={console,Date,Math,JSON,Promise,localStorage:{getItem:k=>store[k]||null,setItem:(k,v)=>store[k]=v},toolIsWrite:n=>n==='write_file',confirm:()=>false,bridgeCall:(m,a)=>Promise.resolve(m==='readFile'?'old':'ok')};
vm.createContext(sb);['v900.js','v901.js','v902.js','v903.js'].forEach(f=>vm.runInContext(fs.readFileSync(__dirname+'/../app/web/'+f,'utf8'),sb));
assert.strictEqual(sb.v9SeqPerm(),'observe');assert(!sb.v9SeqToolGate({},'write_file',{}).allow);
store.apkstudio_v9_autonomy='auto';assert(sb.v9SeqToolGate({},'write_file',{}).allow);assert(sb.v9SeqToolGate({},'delete_file',{}).needConfirm);
assert(sb.v9SeqToolGate({},'run_command',{command:'rm -rf /'}).needConfirm);
(async()=>{let run={v9taskId:'x'};store.apkstudio_v9_tasks=JSON.stringify([{id:'x',status:'RUNNING',evidence:[]}]);let r=await sb.v9SeqToolPre(run,{name:'write_file',args:{path:'/ws/a.txt'}});assert.strictEqual(r,null);assert.strictEqual(run.v9backups[0].content,'old');assert((await sb.v9SeqRollback(run)).includes('已回滚'));
const lt=fs.readFileSync(__dirname+'/../app/web/longtask.js','utf8');assert(lt.includes('v9SeqToolPre'));
console.log('V903_PASS 7')})();

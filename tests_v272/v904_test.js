const assert=require('assert'),fs=require('fs'),vm=require('vm');let store={};
const sb={console,Date,Math,JSON,localStorage:{getItem:k=>store[k]||null,setItem:(k,v)=>store[k]=v},
 parseModelLines:()=>({models:[{id:'fast1',tags:['fast'],caps:{tools:true}},{id:'code1',tags:['coding','reasoning'],caps:{tools:true}}]}),
 aiModelCfg:()=>({text:'',auto:true}),aiModelStats:()=>({'http://x code1':{ok:5,fail:0,latencyMs:100,caps:{}}}),
 aiPickFallback:()=>({model:'fast1'})};
vm.createContext(sb);['v900.js','v901.js','v902.js','v903.js','v904.js'].forEach(f=>vm.runInContext(fs.readFileSync(__dirname+'/../app/web/'+f,'utf8'),sb));
assert.strictEqual(sb.v9SeqComplexity('完整重构系统并修复崩溃编译安装'),'complex');
assert.strictEqual(sb.v9SeqPickModel({baseUrl:'http://x',model:'fast1'},'完整重构系统修复崩溃').model,'code1');
assert.strictEqual(sb.v9SeqPickModel({baseUrl:'http://x',model:'fast1'},'x','fast1').model,'fast1');
assert.strictEqual(sb.v9SeqFailover({baseUrl:'http://x'},'code1','RATE_LIMIT').next,'fast1');
assert.strictEqual(sb.v9SeqKeyPolicy(401).action,'switch_key');
store.apkstudio_v9_tasks=JSON.stringify([{id:'m1',status:'RUNNING',evidence:[]}]);sb.v9SeqModelUsage({v9taskId:'m1'},{finishedAt:1,model:'code1',status:'SUCCEEDED',ms:10});
assert.strictEqual(sb.v9SeqGet('m1').models.length,1);
const lt=fs.readFileSync(__dirname+'/../app/web/longtask.js','utf8');assert(lt.includes('v9SeqModelUsage'));
console.log('V904_PASS 7');

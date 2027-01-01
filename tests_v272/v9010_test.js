const assert=require('assert'),fs=require('fs'),vm=require('vm');
let store={apkstudio_v9_autonomy:'auto'},files={'/ws/a.txt':'old','/ws/b.txt':'bee'};
let aiCalls=[];
const sb={console,Date,Math,JSON,Promise,setTimeout,
 localStorage:{getItem:k=>store[k]||null,setItem:(k,v)=>store[k]=v},
 toolIsWrite:()=>true,confirm:()=>true,
 bridgeCall:(m,a)=>{const p=a[m==='fileOp'?1:0];
   if(m==='readFile')return Promise.resolve(p in files?files[p]:'ERROR: 文件不存在 '+p);
   if(m==='writeFile'){files[p]=a[1];return Promise.resolve('OK')}
   if(m==='fileOp'&&a[0]==='delete'){delete files[p];return Promise.resolve('OK')}
   if(m==='fileOp'&&a[0]==='copy'){files[a[2]]=files[a[1]];return Promise.resolve('OK')}
   return Promise.resolve('ERROR: unknown '+m)},
 aiRequest:o=>{aiCalls.push(o);return Promise.resolve({ok:true})},
 aiModelCfg:()=>({auto:true,byTask:true}),
 parseModelLines:()=>({models:[{id:'fast1',tags:['fast'],caps:{tools:true}},{id:'code1',tags:['coding'],caps:{tools:true}}]}),
 aiModelStats:()=>({'http://x code1':{ok:5,fail:0,latencyMs:10,caps:{}}}),
 aiModelCan:()=>true,aiSelectModel:cfg=>({cfg,reason:'x'}),aiPickFallback:()=>({model:'fast1'})};
vm.createContext(sb);
['v900.js','v901.js','v902.js','v903.js','v904.js','v905.js','v906.js','v907.js','v908.js','v909.js']
 .forEach(f=>vm.runInContext(fs.readFileSync(__dirname+'/../app/web/'+f,'utf8'),sb));
(async()=>{
 store.apkstudio_v9_tasks=JSON.stringify([{id:'t1',status:'RUNNING',evidence:[],plan:{nodes:[{id:'build'}]}}]);
 // P1-2 统一入口调度+日志+剥离内部字段
 await sb.v9SeqAiRequest({_v9run:{v9taskId:'t1'},_v9goal:'完整重构修复崩溃',_v9need:['tools'],cfg:{baseUrl:'http://x',model:'fast1',key:'k'}});
 assert.strictEqual(aiCalls[0].cfg.model,'code1');assert(!('_v9run' in aiCalls[0]));
 assert(sb.v9SeqGet('t1').dispatch.length>=1);
 const agent=fs.readFileSync(__dirname+'/../app/web/agent.js','utf8'),core=fs.readFileSync(__dirname+'/../app/web/core.js','utf8');
 assert(!/[^9]aiRequest\(\{cfg:/.test(agent)&&!core.includes('aiRequest({cfg:r.cfg'),'无直调绕过');
 // P1-3 copy_file 覆盖备份+回滚
 let run={v9taskId:'t1'};
 assert.strictEqual(await sb.v9SeqToolPre(run,{name:'copy_file',args:{from:'/ws/a.txt',to:'/ws/b.txt'}}),null);
 files['/ws/b.txt']='old';await sb.v9SeqToolPost(run,{name:'copy_file',args:{from:'/ws/a.txt',to:'/ws/b.txt'}},true);
 // P1-5 备份已落盘，新 run（模拟进程被杀）可回滚
 assert(store.apkstudio_v9_backups&&store.apkstudio_v9_backups.includes('/ws/b.txt'));
 let run2={v9taskId:'t1'}; // 无内存备份
 let rb=await sb.v9SeqRollback(run2);
 assert(rb.includes('✓'),rb);assert.strictEqual(files['/ws/b.txt'],'bee');
 // P1-4 证据缺失 UNKNOWN 不 PASS；计数但状态未过不 PASS
 let s=sb.v9SeqEvidenceSummary({plan:{nodes:[{id:'build'}]},evidence:[],models:[],build:{}});
 assert.strictEqual(s.verdict,'UNKNOWN');
 let s2=sb.v9SeqEvidenceSummary({plan:{nodes:[{id:'build'}]},
   evidence:[{kind:'verified',summary:'x'},{kind:'modified',summary:'修改前备份',hash:'h'}],
   models:[{status:'SUCCEEDED'}],build:{packs:1,artifact:'/o.apk',installs:1,launches:1,state:'BUILDING'}});
 assert.strictEqual(s2.verdict,'UNKNOWN','状态机未终态计数不算PASS');
 console.log('V9010_PASS 8');
})().catch(e=>{console.error(e);process.exit(1)});

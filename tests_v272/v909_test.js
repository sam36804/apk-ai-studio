const assert=require('assert'),fs=require('fs'),vm=require('vm');
let store={apkstudio_v9_autonomy:'auto'},files={'/ws/a.txt':'old','/ws/b.txt':'bee'};
let failRead=false;
const sb={console,Date,Math,JSON,Promise,setTimeout,
 localStorage:{getItem:k=>store[k]||null,setItem:(k,v)=>store[k]=v},
 toolIsWrite:n=>['write_file','delete_file','replace_text','move_file','apply_edits'].includes(n),
 confirm:()=>true,
 bridgeCall:(m,a)=>{const p=a[m==='fileOp'?1:0];
   if(m==='readFile'){if(failRead)return Promise.reject(new Error('io'));return Promise.resolve(p in files?files[p]:'ERROR: 文件不存在 '+p)}
   if(m==='writeFile'){files[p]=a[1];return Promise.resolve('OK')}
   if(m==='fileOp'&&a[0]==='delete'){delete files[p];return Promise.resolve('OK')}
   return Promise.resolve('ERROR: unknown '+m)},
 aiModelCfg:()=>({auto:true,byTask:true,text:''}),
 parseModelLines:()=>({models:[{id:'fast1',tags:['fast'],caps:{tools:true}},{id:'code1',tags:['coding','reasoning'],caps:{tools:true}}]}),
 aiModelStats:()=>({'http://x code1':{ok:5,fail:0,latencyMs:10,caps:{}}}),
 aiModelCan:()=>true,
 aiSelectModel:(cfg)=>({cfg,reason:'用户指定的当前模型'}),
 aiPickFallback:()=>({model:'fast1'})};
vm.createContext(sb);
['v900.js','v901.js','v902.js','v903.js','v904.js','v905.js','v906.js','v907.js','v908.js','v909.js']
 .forEach(f=>vm.runInContext(fs.readFileSync(__dirname+'/../app/web/'+f,'utf8'),sb));
// P0-2 分类
assert(!sb.v9SeqClassifyError('USER_CANCELLED',0).switchable);
assert(!sb.v9SeqClassifyError('HTTP_401',401).switchable);
assert(!sb.v9SeqClassifyError('HTTP_400',400).switchable);
assert(sb.v9SeqClassifyError('HTTP_404',404).switchable,'模型不存在可切');
assert(sb.v9SeqClassifyError('HTTP_429',429).switchable);
assert(sb.v9SeqClassifyError('CF_52X',530).switchable);
assert(!sb.v9SeqClassifyError('STREAM_IDLE',0,true).switchable,'已输出不切');
// P0-1 调度：byTask 复杂任务选 code1
let sel=sb.v9SeqDispatch({baseUrl:'http://x',model:'fast1',key:'k'},'完整重构系统修复崩溃编译',['tools']);
assert.strictEqual(sel.cfg.model,'code1');assert(sel.reason.includes('自动调度'));
// 规划节点契约
let plan=sb.v9SeqPlan('修改 dex 方法并编译安装');
assert(plan.nodes.every(n=>n.acceptance&&n.executor&&n.failurePolicy&&n.input&&n.output));
(async()=>{
 store.apkstudio_v9_tasks=JSON.stringify([{id:'t1',status:'RUNNING',evidence:[],plan:{nodes:[{id:'build'}]}}]);
 let run={v9taskId:'t1'};
 // P0-3 备份失败阻止
 failRead=true;
 let blocked=await sb.v9SeqToolPre(run,{name:'write_file',args:{path:'/ws/a.txt'}});
 assert(blocked&&blocked.includes('备份失败')&&blocked.includes('禁止'),blocked);
 failRead=false;
 // 正常备份+写后哈希+回滚
 assert.strictEqual(await sb.v9SeqToolPre(run,{name:'write_file',args:{path:'/ws/a.txt'}}),null);
 files['/ws/a.txt']='new';
 await sb.v9SeqToolPost(run,{name:'write_file',args:{path:'/ws/a.txt'}},'verified');
 let rb=await sb.v9SeqRollback(run);
 assert(rb.includes('✓'),rb);assert.strictEqual(files['/ws/a.txt'],'old');
 // 外部修改冲突拒绝
 let run2={v9taskId:'t1'};
 await sb.v9SeqToolPre(run2,{name:'write_file',args:{path:'/ws/b.txt'}});
 files['/ws/b.txt']='mine';await sb.v9SeqToolPost(run2,{name:'write_file',args:{path:'/ws/b.txt'}},'verified');
 files['/ws/b.txt']='external';
 let rb2=await sb.v9SeqRollback(run2);
 assert(rb2.includes('冲突')&&rb2.includes('NEEDS_RECOVERY'),rb2);
 assert.strictEqual(files['/ws/b.txt'],'external');
 // 篡改备份拒绝
 let run3={v9taskId:'t1',v9backups:[{path:'/ws/b.txt',exists:true,content:'tampered',hash:'deadbeef',state:'committed'}]};
 assert((await sb.v9SeqRollback(run3)).includes('篡改'));
 // 路径穿越
 assert((await sb.v9SeqToolPre(run,{name:'write_file',args:{path:'/ws/../etc/x'}})).includes('穿越'));
 // P0-5 证据：只有调用记录不 PASS
 let s=sb.v9SeqEvidenceSummary({plan:{nodes:[{id:'build'}]},evidence:[{kind:'executed',summary:'调用 pack'}],
   models:[{model:'m',status:'SUCCEEDED'}],build:{packs:1,artifact:'/o.apk',installs:1,launches:1,state:'LAUNCH_PASSED'}});
 assert.notStrictEqual(s.verdict,'PASS');assert(s.missing.includes('工具真实结果'));
 let s2=sb.v9SeqEvidenceSummary({plan:{nodes:[{id:'build'}]},
   evidence:[{kind:'verified',summary:'pack 成功'},{kind:'modified',summary:'修改前备份 a',hash:'abc'}],
   models:[{model:'m',status:'SUCCEEDED'}],build:{packs:1,artifact:'/o.apk',installs:1,launches:1,crashes:0,state:'LAUNCH_PASSED'}});
 assert.strictEqual(s2.verdict,'PASS');
 assert(s2.checks.some(c=>c.status==='NOT_TESTED'));
 // P0-6 闭环：未编译就安装被拦截记录，正常流转
 store.apkstudio_v9_tasks=JSON.stringify([{id:'b1',status:'RUNNING',evidence:[],build:{}}]);
 let brun={v9taskId:'b1'};
 sb.v9SeqBuildObserve(brun,'install_apk','verified','ok');
 assert(sb.v9SeqGet('b1').build.blocked.includes('未编译'));
 sb.v9SeqBuildObserve(brun,'pack_apk','verified','产物路径: /o.apk');
 assert.strictEqual(sb.v9SeqGet('b1').build.state,'BUILD_PASSED');
 sb.v9SeqBuildObserve(brun,'install_apk','verified','ok');
 sb.v9SeqBuildObserve(brun,'launch_app','verified','ok');
 assert.strictEqual(sb.v9SeqGet('b1').build.state,'LAUNCH_PASSED');
 // 接线静态证据
 const lt=fs.readFileSync(__dirname+'/../app/web/longtask.js','utf8');
 const rq=fs.readFileSync(__dirname+'/../app/web/request.js','utf8');
 assert(lt.includes('v9SeqDispatch')&&lt.includes('v9SeqToolPost'));
 assert(rq.includes('v9SeqClassifyError'));
 assert(sb.v9SeqAudit909().ok);
 console.log('V909_PASS 24');
})().catch(e=>{console.error(e);process.exit(1)});

'use strict';
/* 10.0.0 第五阶段：Skill 存储满假成功补修/资源采样/清理保护/故障分类/全链路门禁 */
const assert=require('assert');const fs=require('fs');
const {load,suite,ai,until}=require('./web_harness');const {test,run}=suite('v919-js');
test('Skill 存储满：lsSet 失败不得假报已安装/已启用/已删除',()=>{
 const {sb}=load({storage:{}});
 assert.strictEqual(sb.V919_VERSION,'10.0.0');
 assert(sb.userSkillImport('a.md','# 内容',false).ok);
 const orig=sb.localStorage.setItem;
 sb.localStorage.setItem=()=>{throw new Error('QuotaExceededError')};
 const r=sb.userSkillImport('b.md','# 新',false);
 assert.strictEqual(r.ok,false);assert(/保存失败/.test(r.error));
 assert.strictEqual(sb.userSkillSetEnabled('a.md',false).ok,false);
 assert.strictEqual(sb.userSkillDelete('a.md').ok,false);
 sb.localStorage.setItem=orig;
 /* 失败后旧数据原样：a 仍在且仍启用，b 不存在 */
 assert(sb.userSkillsPrompt().includes('内容'));
 assert(!sb.userSkillsPrompt().includes('# 新'));
});
test('资源采样：间隔节流/环形上限/峰值趋势/增长疑似',()=>{
 const {sb}=load({storage:{}});
 const run={phase:'run',toolLog:[],cl:{modelFails:[]}};
 let heap=10*1048576;
 sb.performance={memory:{get usedJSHeapSize(){return heap}}};
 assert(sb.v919Sample(run,100000,true));
 assert.strictEqual(sb.v919Sample(run,101000),null); /* 5s 内节流 */
 for(let i=1;i<20;i++){heap=(10+i)*1048576;sb.v919Sample(run,100000+i*5000,true)}
 const s=sb.v919ResourceSummary(run);
 assert.strictEqual(s.samples,20);assert(s.heap.peak>=29*1048576);
 assert(s.growthSuspect);assert(/疑似持续增长/.test(s.text));
 const run2={phase:'x',toolLog:[]};
 for(let i=0;i<800;i++)sb.v919Sample(run2,i*5000,true);
 assert.strictEqual(run2._v919.samples.length,sb.V919_SAMPLE_MAX);
 assert(run2._v919.dropped>0);
});
test('无采样/无 heap API 明示 UNVERIFIED 不编造',()=>{
 const {sb}=load({storage:{}});
 assert.strictEqual(sb.v919ResourceSummary({}).state,'UNVERIFIED');
 const run={toolLog:[]};sb.performance={};
 sb.v919Sample(run,1000,true);sb.v919Sample(run,9000,true);
 const s=sb.v919ResourceSummary(run);
 assert.strictEqual(s.state,'UNVERIFIED');assert(/UNVERIFIED/.test(s.text));
});
test('清理计划：引用永不删，保护后超限如实 overCapAfter',()=>{
 const {sb}=load({storage:{}});
 const items=[{id:'old-ref',bytes:100,at:1,referenced:true},
   {id:'a',bytes:100,at:2},{id:'b',bytes:100,at:3},{id:'c',bytes:100,at:4}];
 const p=sb.v919CleanupPlan(items,{maxCount:2,now:10});
 assert(!p.deleteIds.includes('old-ref'));
 assert(p.protectedIds.includes('old-ref'));
 assert.strictEqual(p.keepIds.length,2);assert(!p.overCapAfter);
 const p2=sb.v919CleanupPlan(items,{maxBytes:50,now:10});
 assert(!p2.deleteIds.includes('old-ref'));assert(p2.overCapAfter);
 assert(/未为达标删除引用/.test(p2.reason));
 const p3=sb.v919CleanupPlan(items,{maxAgeMs:5,now:10});
 assert(!p3.deleteIds.includes('old-ref'));
});
test('快照 keep：引用旧快照抬 keep，缺失明示',()=>{
 const {sb}=load({storage:{}});
 const ids=['s1','s2','s3','s4','s5','s6','s7'];
 const p=sb.v919SnapKeep(ids,['s2'],5);
 assert.strictEqual(p.keep,6);assert.strictEqual(p.protectedIds.join(','),'s2');
 const p2=sb.v919SnapKeep(ids,['gone'],5);
 assert.strictEqual(p2.keep,5);assert.strictEqual(p2.missingIds.join(','),'gone');
});
test('故障分类全覆盖任务书清单，未知不猜',()=>{
 const {sb}=load({storage:{}});
 ['model_timeout','sse_disconnect','gateway_restart','tunnel_down','disk_full',
  'build_crash','install_fail','device_disconnect','target_crash','archive_fail',
  'process_killed','system_reboot'].forEach(c=>{
   const f=sb.v919FaultClassify(c);assert.strictEqual(f.code,c);assert(f.action)});
 assert.strictEqual(sb.v919FaultClassify('???').code,'UNKNOWN');
});
test('生产接线：心跳采样/收尾汇总/报告节/快照清理保护',()=>{
 const agent=fs.readFileSync('app/web/agent.js','utf8');
 assert(agent.includes('v919Sample(run)')&&agent.includes('v919ResourceSummary(run)'));
 assert(fs.readFileSync('app/web/delivery.js','utf8').includes('资源采样（10.0.0）'));
 assert(fs.readFileSync('app/web/longtask.js','utf8').includes('resourceSummary:run.resourceSummary'));
 const chat=fs.readFileSync('app/web/chat.js','utf8');
 assert(chat.includes('v919SnapKeep')&&chat.includes('pendingTask()'));
 const html=fs.readFileSync('app/assets/index.html','utf8');
 assert(html.includes('v919CleanupPlan')&&html.includes('userSkillsSave'));
});
test('全链路门禁：证据缺失不 DONE，齐全才 doneAllowed（9.1.5 入口回归）',()=>{
 const {sb}=load({storage:{}});
 assert.strictEqual(typeof sb.v913EvaluateFinal,'function');
 const bad=sb.v913EvaluateFinal({items:[{id:'install',required:true,state:'NOT_TESTED'}]});
 assert.strictEqual(bad.doneAllowed,false);
});
test('Skill全链探针：导入→启用→对话请求体真含标记，停用不注入，覆盖新内容生效',async()=>{
 const {sb}=load({storage:ai(9)});
 const MARK='PROBE_SKILL_MARKER_919_OLD';
 assert(sb.userSkillImport('probe.md','# 探针\n'+MARK,false).ok);
 const bodies=[];
 sb.document.getElementById('agentMode').checked=false;
 sb.B.httpPostStream=(u,h,b,id)=>{bodies.push({b,id})};
 sb.sendChat('你好');
 assert.strictEqual(bodies.length,1);
 const sys=JSON.parse(bodies[0].b).messages[0];
 assert.strictEqual(sys.role,'system');
 assert(sys.content.includes(MARK),'对话请求 system 未含 Skill 标记');
 assert(sys.content.includes('Skill: probe.md'));
 sb.__aiStream(bodies[0].id,'chunk',200,'data: {"choices":[{"delta":{"content":"好"}}]}');
 sb.__aiStream(bodies[0].id,'done',200,'');
 assert(await until(()=>!sb.activeReq,5000),'首轮对话未收尾');
 /* 停用后不注入 */
 sb.userSkillSetEnabled('probe.md',false);
 sb.sendChat('再问');
 assert(!JSON.parse(bodies[1].b).messages[0].content.includes(MARK),
   '停用后仍注入');
 sb.__aiStream(bodies[1].id,'done',200,'');
 assert(await until(()=>!sb.activeReq,5000),'次轮对话未收尾');
 /* 同名覆盖新内容 + 重新启用后新标记生效、旧标记消失 */
 const NEW='PROBE_SKILL_MARKER_919_NEW';
 assert(sb.userSkillImport('probe.md','# 探针\n'+NEW,true).ok);
 sb.userSkillSetEnabled('probe.md',true);
 sb.sendChat('三问');
 const sys3=JSON.parse(bodies[2].b).messages[0].content;
 assert(sys3.includes(NEW)&&!sys3.includes(MARK),'覆盖后新内容未生效');
 sb.__aiStream(bodies[2].id,'done',200,'');
});
test('Skill全链探针：Agent 请求体 system 真含启用 Skill',async()=>{
 const {sb}=load({storage:ai(9)});
 const MARK='PROBE_AGENT_MARKER_919';
 assert(sb.userSkillImport('agent-probe.md','# A\n'+MARK,false).ok);
 const bodies=[];
 sb.B.httpPost=(u,h,b,id)=>{bodies.push({b,id});
   setTimeout(()=>sb.__aiCallback(id,true,200,
     JSON.stringify({choices:[{message:{content:'完成'}}]}),'{}'),0)};
 sb.B.httpPostStream=(u,h,b,id)=>{bodies.push({b,id});
   setTimeout(()=>{sb.__aiStream(id,'chunk',200,
     'data: {"choices":[{"delta":{"content":"完成"}}]}');
     sb.__aiStream(id,'done',200,'')},0)};
 const s=sb.aiConfig();
 sb.sendAgent('探针任务',s);
 assert(await until(()=>bodies.length>0,5000),'Agent 未发请求');
 const first=JSON.parse(bodies[0].b);
 const sysText=JSON.stringify(first.messages||first);
 assert(sysText.includes(MARK),'Agent 首请求未含 Skill 标记: '+sysText.slice(0,300));
 await until(()=>!sb.agentRun,8000);
});
test('真机路径探针：onShowFileChooser 接线（取消回null/单选/销毁清理）',()=>{
 const main=fs.readFileSync(
  'app/src/com/lvmancang/apkaistudio/MainActivity.java','utf8');
 assert(main.includes('onShowFileChooser'),'缺 onShowFileChooser');
 assert(main.includes('ACTION_OPEN_DOCUMENT'));
 assert(main.includes('EXTRA_ALLOW_MULTIPLE, false'),'须单选');
 assert(main.includes('REQ_FILE_CHOOSER'));
 assert(main.includes('parseResult(resultCode, data)'),'取消须回 null 复位');
 assert(main.includes('fileChooserCallback.onReceiveValue(null)'),
   '重复触发/销毁须取消旧回调防卡死');
 assert(!main.includes('setWebChromeClient(new WebChromeClient())'),
   '仍是空 WebChromeClient');
});
test('导入Skill入下拉：可选/选中启用注入一次/停用同步选中态',async()=>{
 const {sb}=load({storage:ai(9)});
 const sel=sb.document.getElementById('skillSel');
 sel.options=[{value:'',textContent:'技能：无'},{value:'ad',textContent:'技能：广告定位'}];
 sel.remove=i=>sel.options.splice(i,1);
 sel.appendChild=o=>sel.options.push(o);
 sel.value='';
 const MARK='PROBE_DROPDOWN_MARKER_919';
 assert(sb.userSkillImport('drop.md','# D\n'+MARK,false).ok);
 sb.userSkillSetEnabled('drop.md',false);
 assert(sb.userSkillsRefreshDropdown());
 const opt=sel.options.find(o=>o.value==='user:drop.md');
 assert(opt&&/技能：drop（导入）/.test(opt.textContent),
   '下拉无导入Skill选项: '+JSON.stringify(sel.options));
 assert.strictEqual(sb.userSkillsPrompt(),'');
 /* 选中即启用，走注入链且只注入一份 */
 assert(sb.userSkillSelectUi('user:drop.md').ok);
 assert.strictEqual(sel.value,'user:drop.md');
 const prompt=sb.userSkillsPrompt();
 assert.strictEqual(prompt.split(MARK).length-1,1,'注入重复或缺失');
 const bodies=[];
 sb.document.getElementById('agentMode').checked=false;
 sb.B.httpPostStream=(u,h,b,id)=>{bodies.push({b,id})};
 sb.sendChat('下拉探针');
 const sys=JSON.parse(bodies[0].b).messages[0].content;
 assert.strictEqual(sys.split(MARK).length-1,1,'请求体注入份数不对');
 sb.__aiStream(bodies[0].id,'done',200,'');
 assert(await until(()=>!sb.activeReq,5000));
 /* 设置页停用后下拉标签与选中态同步 */
 sb.userSkillSetEnabled('drop.md',false);sb.userSkillsRender();
 assert.strictEqual(sel.value,'');
 assert(!/已启用/.test(sel.options.find(o=>o.value==='user:drop.md').textContent));
 /* 删除后选项消失 */
 sb.userSkillDelete('drop.md');sb.userSkillsRender();
 assert(!sel.options.some(o=>o.value==='user:drop.md'));
});
run();

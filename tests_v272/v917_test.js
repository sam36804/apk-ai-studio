'use strict';
/* 10.0.0 JS 专项：生命周期/超时钳制/故障域/429/切换授权/SSE守卫/分段/健康门/成功率 */
const assert=require('assert');const fs=require('fs');
const {load,suite}=require('./web_harness');const {test,run}=suite('v917-js');
test('生命周期阶段+时间戳，非法跃迁拒绝，终态只进一次',()=>{
 const {sb}=load({storage:{}});assert.strictEqual(sb.V917_VERSION,'10.0.0');
 const rec={};sb.v917LifecycleInit(rec,1000);
 assert.strictEqual(rec.lifecycle,'CREATED');
 assert.strictEqual(sb.v917LifecycleTo(rec,'STREAMING',1100),false);
 assert.strictEqual(rec.lifecycle,'CREATED');assert(rec.phaseErrors.length===1);
 assert(sb.v917LifecycleTo(rec,'CONNECTING',1200));
 assert(sb.v917LifecycleTo(rec,'WAITING_FIRST_BYTE',1300));
 assert(sb.v917LifecycleTo(rec,'STREAMING',1400));
 assert(sb.v917LifecycleTo(rec,'COMPLETED',1500));
 assert.strictEqual(sb.v917LifecycleTo(rec,'FAILED',1600),false);
 assert.strictEqual(rec.phaseTimes.STREAMING,1400);
 assert.strictEqual(sb.v917TerminalFor('STREAM_IDLE',false),'TIMEOUT');
 assert.strictEqual(sb.v917TerminalFor('HTTP_500',false),'FAILED');
 assert.strictEqual(sb.v917TerminalFor('',true),'CANCELLED');
 assert.strictEqual(sb.v917PhaseToLifecycle('BODY'),'STREAMING');
});
test('超时钳上限且 deadline 不小于首字节',()=>{
 const {sb}=load({storage:{}});
 const p=sb.v917TimeoutPlan({connectMs:3600000,writeMs:60000,
  firstByteMs:150000,idleMs:90000,deadlineMs:1000});
 assert.strictEqual(p.connectMs,120000);assert(p.clamped.includes('connectMs'));
 assert.strictEqual(p.deadlineMs,150000);
 const ok=sb.v917TimeoutPlan({connectMs:30000,writeMs:60000,
  firstByteMs:150000,idleMs:90000,deadlineMs:600000});
 assert.strictEqual(ok.clamped.length,0);
});
test('故障域分隧道/网关/Key/模型/请求/网络',()=>{
 const {sb}=load({storage:{}});const f=sb.v917FaultDomain;
 assert.strictEqual(f('CF_52X',524),'TUNNEL');
 assert.strictEqual(f('',530),'TUNNEL');
 assert.strictEqual(f('PROVIDER_TIMEOUT',504),'MAGPIE_GATEWAY');
 assert.strictEqual(f('HTTP_5XX',502),'MAGPIE_GATEWAY');
 assert.strictEqual(f('HTTP_429',429),'KEY');
 assert.strictEqual(f('HTTP_404',404),'MODEL');
 assert.strictEqual(f('HTTP_400',400),'REQUEST');
 assert.strictEqual(f('NETWORK_DNS',0),'NETWORK');
 assert.strictEqual(f('NETWORK_TLS',0),'NETWORK');
 assert.strictEqual(f('SOMETHING',0),'UNKNOWN');
});
test('429 Retry-After 先退避不切Key，超上限停',()=>{
 const {sb}=load({storage:{}});const f=sb.v917RateLimitDecision;
 assert.strictEqual(f(-1,0).action,'switch_or_retry');
 const w=f(30000,1500);assert.strictEqual(w.action,'wait');
 assert.strictEqual(w.delayMs,30000);
 assert.strictEqual(f(999000,0).action,'stop');
});
test('关自动切换/手动模型不切模型端点，同模型切Key允许',()=>{
 const {sb}=load({storage:{}});const f=sb.v917SwitchAllowed;
 assert.strictEqual(f('key',{autoSwitch:false}).allowed,true);
 assert.strictEqual(f('model',{autoSwitch:false}).allowed,false);
 assert.strictEqual(f('endpoint',{autoSwitch:false}).allowed,false);
 assert.strictEqual(f('model',{autoSwitch:true,manualModel:true}).allowed,false);
 assert.strictEqual(f('model',{autoSwitch:true}).allowed,true);
});
test('SSE: 重复DONE/[DONE]后数据丢弃，心跳计数，event:error',()=>{
 const {sb}=load({storage:{}});
 const acc=sb.newStreamAcc();
 const ev=o=>'data: '+JSON.stringify(o)+'\n\n';
 sb.streamAccFeed(acc,': ping\n\n'+ev({choices:[{delta:{content:'你好'}}]}),false);
 assert.strictEqual(acc.heartbeats,1);assert.strictEqual(acc.content,'你好');
 sb.streamAccFeed(acc,'data: [DONE]\n\ndata: [DONE]\n\n'+
   ev({choices:[{delta:{content:'不应拼入'}}]}),true);
 assert.strictEqual(acc.dupDone,1);assert(acc.postDone>=1);
 assert.strictEqual(acc.content,'你好');
 const acc2=sb.newStreamAcc();
 sb.streamAccFeed(acc2,'event: error\ndata: {"error":{"message":"上游炸了"}}\n\n',true);
 assert.strictEqual(acc2.error,'上游炸了');assert.strictEqual(acc2.content,'');
});
test('SSE: CRLF/多行data/半行分片/缓冲溢出明示',()=>{
 const {sb}=load({storage:{}});
 const acc=sb.newStreamAcc();
 sb.streamAccFeed(acc,'data: {"choices":[{"delta":\r\n',false);
 sb.streamAccFeed(acc,'data: {"content":"跨行"}}]}\r\n\r\n',true);
 assert.strictEqual(acc.content,'跨行');
 const acc2=sb.newStreamAcc();
 sb.streamAccFeed(acc2,'x'.repeat(sb.V917_SSE_BUF_MAX+10),false);
 assert.strictEqual(acc2.bufferOverflow,true);assert(acc2.error.includes('上限'));
});
test('分段标记与成功率 UNVERIFIED',()=>{
 const {sb}=load({storage:{}});
 assert(sb.v917SegmentMark(120,'m1','m2').includes('断流续接'));
 assert.strictEqual(sb.v917SegmentMark(0,'m1','m2'),'');
 const logs=[{model:'m',gateway:'https://h/v1',status:'SUCCEEDED'},
   {model:'m',gateway:'https://h/v1',status:'FAILED'},
   {model:'m',gateway:'https://h/v1',status:'UNKNOWN'}];
 const r=sb.v917SuccessRate(logs,'m','https://h/v1');
 assert.strictEqual(r.rate,50);assert.strictEqual(r.total,2);
 assert.strictEqual(sb.v917SuccessRate([],'m','https://h/v1').state,'UNVERIFIED');
});
test('健康门单飞：同端点并发只查一次',async()=>{
 const {sb}=load({storage:{}});
 let calls=0;
 sb.v9016HealthCheck=()=>{calls++;
   return new Promise(res=>setTimeout(()=>res({ok:true,state:'HEALTHY'}),20))};
 sb.v917HealthGateReset();
 const cfg={baseUrl:'https://h/v1',model:'m',key:'k'};
 const [a,b]=await Promise.all([sb.v917HealthGate(cfg),sb.v917HealthGate(cfg)]);
 assert.strictEqual(calls,1);assert(a.ok&&b.ok);
});
test('生产接线源码断言',()=>{
 const req=fs.readFileSync('app/web/request.js','utf8');
 const core=fs.readFileSync('app/web/core.js','utf8');
 assert(req.includes('v917RateLimitDecision')&&req.includes('v917HealthGate'));
 assert(req.includes('switchOk')&&req.includes('v917LifecycleTo'));
 assert(req.includes('segmentMark'));
 assert(core.includes('dupDone')&&core.includes('heartbeats'));
 assert(core.includes('断流续接'));
 const java=fs.readFileSync(
   'app/src/com/lvmancang/apkaistudio/AiHttpEngine.java','utf8');
 assert(java.includes('heartbeats')&&java.includes('connectAtMs'));
});
run();

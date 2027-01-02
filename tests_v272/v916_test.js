'use strict';
/* 10.0.0 JS 专项：身份/检查点v3/恢复三分类/控制语义/写锁超时与分工作区 */
const assert=require('assert');const fs=require('fs');
const {load,suite}=require('./web_harness');const {test,run}=suite('v916-js');
test('stepId 稳定且检查点 v3 字段齐全',()=>{
 const {sb}=load({storage:{}});
 assert.strictEqual(sb.V916_VERSION,'10.0.0');
 assert.strictEqual(sb.v916StepId('t1',3),'t1:step-3');
 const runObj={taskId:'t1',text:'改包',step:3,snapId:'snap1',emptyRetries:2,
  currentOperationId:'op-abc',cfg:{model:'m'},toolLog:[]};
 const ck=sb.v916CheckpointFields(runObj,{step:3,snapId:'snap1',
  plan:{steps:[{id:'s1',status:'done'},{id:'s2',status:'running'}]}});
 assert.strictEqual(ck.schemaVersion,3);assert.strictEqual(ck.currentStepId,'t1:step-3');
 assert.deepStrictEqual(ck.completedStepIds,['s1']);
 assert.strictEqual(ck.runningOperationId,'op-abc');
 assert.strictEqual(ck.snapshotId,'snap1');assert.strictEqual(ck.retryCount,2);
 assert(ck.inputDigest.length>=8);assert(ck.createdAt>0);
});
test('恢复三分类：安全/需确认/不可恢复',()=>{
 const {sb}=load({storage:{}});const f=sb.v916RecoveryClass;
 assert.strictEqual(f({status:'PAUSED',unknownOps:0,workspaceExists:true}).classification,'SAFE_RESUME');
 assert.strictEqual(f({status:'PAUSED',unknownOps:1,workspaceExists:true}).classification,'NEEDS_CONFIRMATION');
 assert.strictEqual(f({status:'PAUSED',unknownOps:0,workspaceExists:false}).classification,'NEEDS_CONFIRMATION');
 assert.strictEqual(f({status:'PAUSED',workspaceMismatch:true}).classification,'NEEDS_CONFIRMATION');
 assert.strictEqual(f({status:'CANCELLED'}).classification,'UNRECOVERABLE');
 assert.strictEqual(f({status:'VERIFIED'}).resumable,false);
 assert.strictEqual(f({status:'PAUSED',checkpointValid:false}).classification,'UNRECOVERABLE');
});
test('PAUSE/STOP 可恢复，CANCEL 不可恢复且清理',()=>{
 const {sb}=load({storage:{}});
 assert.strictEqual(sb.v916ControlSemantics('PAUSE').resumable,true);
 assert.strictEqual(sb.v916ControlSemantics('STOP').status,'PAUSED');
 const c=sb.v916ControlSemantics('CANCEL');
 assert.strictEqual(c.status,'CANCELLED');assert.strictEqual(c.resumable,false);
 assert.strictEqual(c.cleanup,true);
 assert.strictEqual(sb.agentEndDisposition('(被用户停止)',{cancelRequested:true}).keep,false);
 assert.strictEqual(sb.agentEndDisposition('(被用户停止)',{stopped:true}).keep,true);
});
test('写锁超时只取消等待者，持有者不受影响',async()=>{
 const {sb}=load({storage:{}});const lock=sb.TaskEngine.createWriteLock();
 const release=await lock.acquire('a','hold');
 await assert.rejects(lock.acquire('b','wait',null,{timeoutMs:20}),
   e=>e.code==='LOCK_TIMEOUT');
 assert.strictEqual(lock.state().locked,true);release();
 assert.strictEqual(lock.state().locked,false);
});
test('不同工作区写锁并行，同工作区串行',async()=>{
 const {sb}=load({storage:{}});
 const l1=sb.toolWriteLockFor('/w/a'),l2=sb.toolWriteLockFor('/w/b');
 assert.notStrictEqual(l1,l2);assert.strictEqual(sb.toolWriteLockFor('/w/a'),l1);
 const r1=await l1.acquire('t1','write');const r2=await l2.acquire('t2','write');
 r1();r2();
});
test('生产接线源码断言',()=>{
 const lt=fs.readFileSync('app/web/longtask.js','utf8');
 const ag=fs.readFileSync('app/web/agent.js','utf8');
 const ch=fs.readFileSync('app/web/chat.js','utf8');
 assert(lt.includes('v916CheckpointFields')&&lt.includes('stepId:n.stepId'));
 assert(lt.includes('台账结果写入失败，结果未知'));
 assert(lt.includes('v916RecoveryClass'));
 assert(ag.includes('持久化优先')&&ag.includes('未假装已暂停'));
 assert(ch.includes('toolWriteLockFor')&&ch.includes('timeoutMs:600000'));
 assert(ch.includes('function cancelAgent')&&ch.includes('cancelRequested=true'));
});
run();

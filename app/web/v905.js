/* 9.0.5 长任务断点恢复：检查点/五态判定/超时分类/重复保护/恢复报告。复用ltCheckpoint/ltRecover真实台账。 */
function v9SeqCheckpoint(run,msgs,boundary){
 var t=run&&run.v9taskId&&v9SeqGet(run.v9taskId);if(!t)return null;
 t.checkpoint={step:run.step||0,boundary:boundary||'',at:Date.now(),model:run.cfg&&run.cfg.model||'',
  plan:t.plan?JSON.parse(JSON.stringify(t.plan)):null,msgCount:(msgs||[]).length,
  toolLog:(run.toolLog||[]).slice(-50),snapId:run.snapId||''};
 v9SeqPut(t);return t.checkpoint}
function v9SeqStepState(step){
 if(!step)return'not_started';
 if(step.unknown)return'unknown';
 if(step.done)return'succeeded';
 if(step.failed)return'failed';
 if(step.running)return'running';
 return'not_started'}
function v9SeqTimeoutClass(cat){
 cat=String(cat||'');
 if(/FIRST_BYTE|CONNECT/.test(cat))return{kind:'connect_timeout',retry:true,unknown:false};
 if(/IDLE|STREAM/.test(cat))return{kind:'stream_idle',retry:true,unknown:true};
 if(/DEADLINE|TOTAL/.test(cat))return{kind:'deadline',retry:false,unknown:true};
 if(/RATE|429/.test(cat))return{kind:'rate_limit',retry:true,unknown:false};
 return{kind:'other',retry:false,unknown:true}}
function v9SeqResumeDecision(task){
 if(!task)return{action:'none',reason:'无任务'};
 if(task.status==='VERIFIED'||task.status==='CANCELLED')return{action:'none',reason:'已终态'};
 if(task.status==='NEEDS_RECOVERY'||task.recovery==='NEEDS_RECOVERY')return{action:'verify_first',reason:'不确定副作用先核查'};
 var unknown=(task.plan&&task.plan.nodes||[]).filter(function(n){return n.status==='unknown'});
 if(unknown.length)return{action:'verify_first',reason:'未知节点先核查:'+unknown.map(function(n){return n.id}).join(',')};
 if(task.checkpoint)return{action:'resume',fromStep:task.checkpoint.step,reason:'从检查点继续，不重做已成功非幂等'};
 return{action:'restart_plan',reason:'无检查点，重新规划'}}
function v9SeqRecoveryReport(task){
 var d=v9SeqResumeDecision(task);
 return '恢复报告：任务 '+(task&&task.id)+' 状态 '+(task&&task.status)+' 决策 '+d.action+'（'+d.reason+'）'+
  (task&&task.checkpoint?' 检查点步 '+task.checkpoint.step+' 边界 '+task.checkpoint.boundary:' 无检查点')+
  ' 证据 '+(task&&task.evidence?task.evidence.length:0)+' 条'}
function v9SeqBootRecover(){
 var list=v9SeqLoad(),changed=0;
 list.forEach(function(t){
  var from=t.status,to=null,why='';
  if(['CREATED','ANALYZING','PLANNING','WAITING_APPROVAL','RUNNING','WAITING_MODEL','WAITING_TOOL','PAUSING','VERIFYING','RECOVERING'].indexOf(from)>=0){
    to=t.recovery==='NEEDS_RECOVERY'?'NEEDS_RECOVERY':'PAUSED';why='应用重启，中间态转待恢复（不原样卡死）'}
  else if(from==='SUCCEEDED'){to='UNVERIFIED';why='旧版 SUCCEEDED 无证据口径，迁移 UNVERIFIED'}
  else if(typeof V9_STATES!=='undefined'&&V9_STATES.indexOf(from)<0){to='NEEDS_RECOVERY';why='未知旧状态迁移 NEEDS_RECOVERY，不默认完成'}
  if(to&&to!==from){t.status=to;t.history=t.history||[];
   t.history.push({from:from,to:to,at:Date.now(),reason:why,result:'MIGRATED'});changed++}});
 if(changed)v9SeqSave(list);return changed}
if(typeof document!=='undefined')try{v9SeqBootRecover()}catch(e){}

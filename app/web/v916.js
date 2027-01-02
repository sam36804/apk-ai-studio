/* 10.0.0 长任务身份/检查点 v3/恢复三分类/暂停取消停止语义。
 * 生产接线：longtask ltCheckpoint/ltToolRun/ltHydrate、agent 暂停、
 * chat 写锁与取消。未知结果不重放、不标成功。 */
var V916_VERSION='10.0.0';
var V916_CHECKPOINT_SCHEMA=3;
function v916StepId(taskId,step){return String(taskId||'task')+':step-'+Math.max(0,+step||0)}
function v916InputDigest(run){
  var raw=String(run&&run.text||'')+'\n'+String(run&&run.step||0)+'\n'+
    String((typeof wsPath!=='undefined')?wsPath:'');
  return (typeof v9013Sha256Hex==='function')?v9013Sha256Hex(raw)
    :String(raw.length)+'-'+raw.split('').reduce(function(a,c){
      return ((a*31)+c.charCodeAt(0))>>>0},7).toString(16)}
function v916CheckpointFields(run,data){
  data=data||{};var plan=data.plan||null;
  var steps=plan&&Array.isArray(plan.steps)?plan.steps:[];
  var ev=[];try{
    var t=(run&&run.v9taskId&&typeof v9SeqGet==='function')?v9SeqGet(run.v9taskId):null;
    if(t&&Array.isArray(t.evidence))ev=t.evidence.map(function(e){
      return e.evidenceId||''}).filter(Boolean)}catch(e){}
  return Object.assign({},data,{
    schemaVersion:V916_CHECKPOINT_SCHEMA,checkpointVersion:V916_CHECKPOINT_SCHEMA,
    taskId:run&&run.taskId||data.taskId||'',
    currentStep:run&&run.step||data.step||0,
    currentStepId:v916StepId(run&&run.taskId,run&&run.step),
    completedStepIds:steps.filter(function(s){return s.status==='done'})
      .map(function(s){return String(s.id)}),
    runningOperationId:run&&run.currentOperationId||'',
    inputDigest:v916InputDigest(run),
    snapshotId:run&&run.snapId||data.snapId||'',
    lastEvidenceId:ev.length?ev[ev.length-1]:'',
    retryCount:run&&run.retryCount||run&&run.emptyRetries||0,
    createdAt:data.savedAt||Date.now(),savedAt:Date.now(),
    workspace:(typeof wsPath!=='undefined')?wsPath:(data.workspace||'')})}
/* SAFE_RESUME / NEEDS_CONFIRMATION / UNRECOVERABLE，与 Java TaskRecovery 同口径 */
function v916RecoveryClass(input){
  input=input||{};var st=String(input.status||''),unknown=+input.unknownOps||0;
  if(st==='CANCELLED'||st==='VERIFIED')
    return{classification:'UNRECOVERABLE',resumable:false,
      reason:st==='CANCELLED'?'任务已取消，不能恢复':'任务已验证完成，无需恢复'};
  if(input.checkpointValid===false)
    return{classification:'UNRECOVERABLE',resumable:false,
      reason:'检查点损坏或版本不兼容，不能按旧口径恢复'};
  if(input.workspaceExists===false)
    return{classification:'NEEDS_CONFIRMATION',resumable:true,
      reason:'原工作区不存在或不可用，先确认/切回工作区'};
  if(input.workspaceMismatch)
    return{classification:'NEEDS_CONFIRMATION',resumable:true,
      reason:'检查点工作区与当前工作区不一致，先切回原工作区'};
  if(unknown>0)
    return{classification:'NEEDS_CONFIRMATION',resumable:true,
      reason:'有 '+unknown+' 个非幂等操作结果未知，先核查实际状态，不直接重放'};
  return{classification:'SAFE_RESUME',resumable:true,
    reason:'无未知副作用，可从检查点安全恢复'}}
function v916ControlSemantics(action){
  if(action==='PAUSE')return{action:action,status:'PAUSED',resumable:true,
    cleanup:false,reason:'保存检查点后暂停，允许后续恢复'};
  if(action==='CANCEL')return{action:action,status:'CANCELLED',resumable:false,
    cleanup:true,reason:'取消当前任务并清理待恢复记录，不可续跑'};
  if(action==='STOP')return{action:action,status:'PAUSED',resumable:true,
    cleanup:false,reason:'停止后续调度，在途操作安全收尾，保留断点可继续'};
  return{action:String(action||''),status:'NEEDS_RECOVERY',resumable:false,
    cleanup:false,reason:'未知控制动作，保守停止'}}
function v9SeqAudit916(){
  var fns=['v916StepId','v916CheckpointFields','v916RecoveryClass',
    'v916ControlSemantics'];
  return{version:V916_VERSION,schema:V916_CHECKPOINT_SCHEMA,
    present:fns.filter(function(f){return typeof globalThis[f]==='function'}),
    missing:fns.filter(function(f){return typeof globalThis[f]!=='function'}),
    notTested:['真机4小时长任务','设备重启恢复','真磁盘满','双任务同工作区真机并发']}}

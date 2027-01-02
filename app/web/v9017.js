/* 9.0.17 长任务持久化、断点恢复与幂等执行（任务书版本六）。
 * 事实以持久化任务记录/文件状态/工具台账为准，不依赖模型记忆：
 * 每步 intent(toolBegin 台账) 先落库再执行、result(toolEnd) 后落库；
 * 非幂等工具带确定性 operationId，恢复/重放先查台账，已完成复用、
 * 结果未知进 NEEDS_RECOVERY 核查，绝不直接重放。检查点 schema v3（10.0.0）。 */
var V9017_VERSION='9.0.17';
var V9017_CHECKPOINT_SCHEMA=3; /* 10.0.0 检查点 v3 身份字段 */
/* 工具幂等分类：只读可重试；写/删/安装/提交等非幂等须查台账+实际状态。
 * 未知工具（含 MCP）保守按非幂等写。 */
function v9017ClassifyTool(name){
  name=String(name||'');
  var readOnly=(typeof toolIsWrite==='function')?!toolIsWrite(name):false;
  var cat='other_write';
  if(readOnly)cat='read';
  else if(/delete|remove|uninstall/.test(name))cat='delete';
  else if(/install/.test(name))cat='install';
  else if(/submit|publish|upload|send_|post_/.test(name))cat='submit';
  else if(/write|replace|edit|copy|move|rename|create|mkdir|pack|apply|patch|set_|update/.test(name))cat='write';
  return{name:name,category:cat,readOnly:readOnly,idempotent:readOnly,
    retryPolicy:readOnly?'retry_ok':'ledger_first',
    needsLedger:!readOnly}}
/* 参数规范化：键排序递归，同一意图不同键序得同一 operationId */
function v9017Canonical(v){
  if(v===null||v===undefined)return 'null';
  if(Array.isArray(v))return '['+v.map(v9017Canonical).join(',')+']';
  if(typeof v==='object'){
    return '{'+Object.keys(v).sort().map(function(k){
      return JSON.stringify(k)+':'+v9017Canonical(v[k])}).join(',')+'}'}
  return JSON.stringify(v)}
/* operationId 确定性：任务+步+工具+参数。恢复重放同一步同参数 -> 同 id
 * 被台账拦下；后续步骤有意重做（步号不同）-> 新 id，不误拦。 */
function v9017OperationId(taskId,step,name,args){
  var raw=String(taskId||'')+'\n'+(+step||0)+'\n'+String(name||'')+'\n'+
    v9017Canonical(args||{});
  var h=(typeof v9013Sha256Hex==='function')?v9013Sha256Hex(raw)
    :String(raw.length)+'-'+raw.split('').reduce(function(a,c){
      return ((a*31)+c.charCodeAt(0))>>>0},7).toString(16);
  return 'op-'+h.slice(0,32)}
/* 台账判定（纯函数，与 Java toolBegin duplicate 返回同口径）：
 * 无记录=可执行；只读=可重试；已 VERIFIED=复用；RUNNING/partial/
 * unverified=结果未知先核查；FAILED=目标未变才可重做（由 decide 定）。 */
function v9017LedgerDecision(rec,cls){
  if(!rec)return{action:'EXECUTE',reason:'台账无记录，尚未执行'};
  if(cls&&cls.readOnly)return{action:'EXECUTE',reason:'只读操作可重试'};
  var st=String(rec.status||'');
  if(st==='VERIFIED'||st==='SUCCEEDED')
    return{action:'REUSE',reason:'台账已完成，复用结果不重复执行',result:rec.result||''};
  if(st==='FAILED')
    return{action:'VERIFY',reason:'上次失败，核查目标未变后才可重做'};
  return{action:'VERIFY',reason:'结果未知（'+(st||'RUNNING')+'），先核查现状不直接重放',
    needsRecovery:true}}
/* 结构化摘要：保留路径/决策/未完成/错误/证据引用；摘要不替代审计记录 */
function v9017StructuredSummary(run,msgs){
  var plan=(typeof ltPlan==='function'&&run)?ltPlan(run):null;
  var steps=plan&&Array.isArray(plan.steps)?plan.steps:[];
  var paths={};
  (run&&run.toolLog||[]).forEach(function(l){
    (String(l).match(/\/[\w.\-\/]+/g)||[]).forEach(function(p){paths[p]=1})});
  var ev=[];
  try{
    var t=(run&&run.v9taskId&&typeof v9SeqGet==='function')?v9SeqGet(run.v9taskId):null;
    if(t&&Array.isArray(t.evidence))
      ev=t.evidence.map(function(e){return e.evidenceId||''}).filter(Boolean).slice(-50);
  }catch(e){}
  return{goal:String(run&&run.text||'').slice(0,500),
    step:run&&run.step||0,
    doneSteps:steps.filter(function(s){return s.status==='done'}).map(function(s){return s.id}),
    openSteps:steps.filter(function(s){return s.status!=='done'})
      .map(function(s){return s.id+'['+s.status+'] '+s.title}),
    paths:Object.keys(paths).slice(0,50),
    errors:(run&&run.toolLog||[]).filter(function(l){
      return /ERROR|失败|异常/.test(l)}).slice(-20),
    evidenceRefs:ev,
    partialOutput:String(run&&run.partialOutput||'').slice(0,4000),
    note:'摘要仅供恢复定位，事实以任务台账/文件哈希/证据为准'}}
/* 检查点信封 v2：任务事实与对话上下文分离 */
function v9017CheckpointEnvelope(run,msgs,boundary,data){
  data=data||{};
  return Object.assign({},data,{
    schemaVersion:V9017_CHECKPOINT_SCHEMA,
    taskId:run&&run.taskId||'',goal:String(run&&run.text||'').slice(0,1000),
    planVersion:data.plan&&data.plan.createdAt?data.plan.createdAt:0,
    workspace:(typeof wsPath!=='undefined')?wsPath:'',
    boundary:boundary||'',savedAt:Date.now(),
    modelSummary:{model:run&&run.cfg&&run.cfg.model||'',
      switches:run&&run.modelSwitches||0,
      partialOutput:String(run&&run.partialOutput||'').slice(0,4000)},
    summary:v9017StructuredSummary(run,msgs)})}
/* 旧检查点迁移：无 schemaVersion=v1 补字段；未来版本拒绝（不猜） */
function v9017MigrateCheckpoint(data){
  if(!data||typeof data!=='object')return{ok:false,error:'检查点为空/损坏'};
  var v=+data.schemaVersion||1;
  if(v>V9017_CHECKPOINT_SCHEMA)
    return{ok:false,error:'检查点 schema v'+v+' 高于本版 v'+
      V9017_CHECKPOINT_SCHEMA+'，拒绝按旧口径恢复'};
  var out=Object.assign({},data);
  out.schemaVersion=V9017_CHECKPOINT_SCHEMA;
  out.migratedFrom=v===V9017_CHECKPOINT_SCHEMA?0:v;
  if(!out.summary)out.summary={goal:out.goal||'',step:out.step||0,
    doneSteps:[],openSteps:[],paths:[],errors:[],evidenceRefs:[],
    partialOutput:'',note:'v1 检查点迁移，摘要缺失以台账为准'};
  if(!out.modelSummary)out.modelSummary={model:out.model||'',switches:out.modelSwitches||0,partialOutput:''};
  return{ok:true,data:out}}
/* 恢复前核对：版本/工作区/未知操作/取消终态，生成下一步计划口径 */
function v9017RecoveryPlan(task,ck,unknownOps,currentWs){
  task=task||{};unknownOps=unknownOps||[];
  if(task.status==='CANCELLED')
    return{action:'none',reason:'任务已取消，不能自动续跑',unknownOps:unknownOps};
  if(task.status==='VERIFIED')
    return{action:'none',reason:'任务已验证完成',unknownOps:unknownOps};
  var mig=v9017MigrateCheckpoint(ck);
  if(ck&&!mig.ok)return{action:'needs_recovery',reason:mig.error,unknownOps:unknownOps};
  var ws=(ck&&ck.workspace)||task.ws||'';
  if(ws&&currentWs&&ws!==currentWs)
    return{action:'needs_recovery',unknownOps:unknownOps,
      reason:'工作区不一致：检查点 '+ws+'，当前 '+currentWs+'，先切回原工作区再恢复'};
  if(unknownOps.length)
    return{action:'verify_first',unknownOps:unknownOps,
      reason:'有 '+unknownOps.length+' 个非幂等操作结果未知，先核查文件/设备状态，不直接重放'};
  return{action:ck?'resume':'restart_plan',unknownOps:[],
    reason:ck?'从检查点第 '+(ck.step||0)+' 步续接，已完成非幂等操作不重做'
      :'无检查点，重新规划（台账仍防重复）'}}
function v9SeqAudit9017(){
  var fns=['v9017ClassifyTool','v9017OperationId','v9017LedgerDecision',
    'v9017CheckpointEnvelope','v9017MigrateCheckpoint','v9017RecoveryPlan'];
  return{version:V9017_VERSION,schema:V9017_CHECKPOINT_SCHEMA,
    present:fns.filter(function(f){return typeof globalThis[f]==='function'}),
    missing:fns.filter(function(f){return typeof globalThis[f]!=='function'}),
    notTested:['真机进程被杀恢复','设备重启恢复','真实安装/提交中断']}}

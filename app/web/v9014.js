/* 9.0.14 状态机与事务语义统一（任务书版本三）。
 * 四层分开：TaskState / StepState / ToolCallState / TransactionState，
 * 不再用一个 status/布尔 ok 混层级。核心纪律：
 * - 工具档位只有 verified 是成功；partial/unverified/failed 一律不是。
 * - 任务 VERIFIED 须必需步骤完成 + 证据独立复核 PASS，不能只凭工具 success。
 * - PARTIAL=部分完成整体未完；UNVERIFIED=结果无法证明；
 *   NEEDS_RECOVERY=不确定副作用/事务状态，须先核查。
 * - 旧 SUCCEEDED 无证据口径，迁移为 UNVERIFIED；未知状态 -> NEEDS_RECOVERY，
 *   绝不默认 VERIFIED/SUCCEEDED。 */
var V9014_VERSION='9.0.14';

/* ---- 四层状态定义 ---- */
var V9014_TASK_STATES=['PENDING','CREATED','ANALYZING','PLANNING','WAITING_APPROVAL',
 'RUNNING','WAITING_MODEL','WAITING_TOOL','PAUSING','PAUSED','RECOVERING','VERIFYING',
 'VERIFIED','PARTIAL','UNVERIFIED','FAILED','NEEDS_RECOVERY','NEEDS_USER','CANCELLED',
 'SUCCEEDED'/* 旧版遗留，仅迁移识别，不再作为新终态 */];
var V9014_TASK_TERMINAL=['VERIFIED','PARTIAL','UNVERIFIED','FAILED','NEEDS_RECOVERY','CANCELLED'];
var V9014_STEP_STATES=['queued','running','paused','done','partial','unverified',
 'failed','skipped','cancelled','interrupted','needs_recovery'];
var V9014_TOOL_STATES=['RUNNING','VERIFIED','PARTIAL','UNVERIFIED','FAILED','NEEDS_RECOVERY'];
var V9014_TX_STATES=['PREPARED','COMMITTED','FAILED','ROLLED_BACK','NEEDS_RECOVERY'];
var V9014_TOOL_TIERS=['verified','partial','unverified','failed'];

/* 任务层转换表（JS v9 任务与 Java 长任务共用语义；Java TaskRules 同表）。
 * VERIFIED/CANCELLED 终态不可逆；PARTIAL/UNVERIFIED/FAILED/NEEDS_RECOVERY
 * 只有用户主动继续才回 RECOVERING；SUCCEEDED 旧态只许迁移到 UNVERIFIED。 */
var V9014_TASK_TRANSITIONS={
 PENDING:['CREATED','RUNNING','PAUSED','FAILED','CANCELLED','NEEDS_RECOVERY'],
 CREATED:['ANALYZING','PLANNING','RUNNING','PAUSED','FAILED','CANCELLED','NEEDS_USER','NEEDS_RECOVERY'],
 ANALYZING:['PLANNING','RUNNING','VERIFYING','PAUSED','FAILED','CANCELLED','NEEDS_USER','NEEDS_RECOVERY'],
 PLANNING:['WAITING_APPROVAL','RUNNING','VERIFYING','PAUSED','FAILED','CANCELLED','NEEDS_USER','NEEDS_RECOVERY'],
 WAITING_APPROVAL:['RUNNING','PAUSED','FAILED','CANCELLED','NEEDS_USER','NEEDS_RECOVERY'],
 RUNNING:['WAITING_MODEL','WAITING_TOOL','PAUSING','PAUSED','VERIFYING','RECOVERING',
   'PARTIAL','UNVERIFIED','FAILED','NEEDS_RECOVERY','NEEDS_USER','CANCELLED'],
 WAITING_MODEL:['RUNNING','WAITING_TOOL','PAUSED','VERIFYING','RECOVERING',
   'PARTIAL','UNVERIFIED','FAILED','NEEDS_RECOVERY','CANCELLED'],
 WAITING_TOOL:['RUNNING','WAITING_MODEL','PAUSED','VERIFYING','RECOVERING',
   'PARTIAL','UNVERIFIED','FAILED','NEEDS_RECOVERY','CANCELLED'],
 PAUSING:['PAUSED','FAILED','CANCELLED','NEEDS_RECOVERY'],
 PAUSED:['RUNNING','RECOVERING','VERIFYING','PARTIAL','UNVERIFIED','FAILED','CANCELLED','NEEDS_RECOVERY'],
 RECOVERING:['RUNNING','WAITING_MODEL','WAITING_TOOL','PAUSED','VERIFYING',
   'PARTIAL','UNVERIFIED','FAILED','NEEDS_RECOVERY','NEEDS_USER','CANCELLED'],
 VERIFYING:['VERIFIED','PARTIAL','UNVERIFIED','FAILED','NEEDS_RECOVERY','RUNNING','PAUSED','NEEDS_USER','CANCELLED'],
 VERIFIED:[],CANCELLED:[],SUCCEEDED:['UNVERIFIED'],
 PARTIAL:['RECOVERING','CANCELLED'],UNVERIFIED:['RECOVERING','CANCELLED'],
 FAILED:['RECOVERING','CANCELLED'],NEEDS_RECOVERY:['RECOVERING','CANCELLED'],
 NEEDS_USER:['RUNNING','PAUSED','VERIFYING','PARTIAL','UNVERIFIED','FAILED','CANCELLED','NEEDS_RECOVERY']};
var V9014_STEP_TRANSITIONS={
 queued:['running','paused','skipped','cancelled','done','partial','unverified','failed','needs_recovery'],
 running:['paused','done','partial','unverified','failed','cancelled','interrupted','needs_recovery'],
 paused:['queued','running','skipped','cancelled','failed','needs_recovery'],
 done:[],partial:['queued','skipped','needs_recovery'],
 unverified:['queued','skipped','needs_recovery'],
 failed:['queued','skipped'],skipped:['queued'],cancelled:['queued'],
 interrupted:['queued','skipped','cancelled','needs_recovery'],
 needs_recovery:['queued','skipped','cancelled']};
var V9014_TOOL_TRANSITIONS={
 RUNNING:['VERIFIED','PARTIAL','UNVERIFIED','FAILED','NEEDS_RECOVERY'],
 VERIFIED:[],PARTIAL:[],UNVERIFIED:[],FAILED:[],NEEDS_RECOVERY:['VERIFIED','PARTIAL','UNVERIFIED','FAILED']};
var V9014_TX_TRANSITIONS={
 PREPARED:['COMMITTED','FAILED','ROLLED_BACK','NEEDS_RECOVERY'],
 COMMITTED:['ROLLED_BACK','NEEDS_RECOVERY'],FAILED:[],ROLLED_BACK:[],
 NEEDS_RECOVERY:['COMMITTED','FAILED','ROLLED_BACK']};
var V9014_TABLES={task:V9014_TASK_TRANSITIONS,step:V9014_STEP_TRANSITIONS,
 tool:V9014_TOOL_TRANSITIONS,transaction:V9014_TX_TRANSITIONS};
var V9014_STATE_SETS={task:V9014_TASK_STATES,step:V9014_STEP_STATES,
 tool:V9014_TOOL_STATES,transaction:V9014_TX_STATES};

/* 单一状态机函数：非法转换明确报错并记审计（history 含拒绝记录），
 * 合法转换记旧态/新态/触发事件/证据引用。同态为 noop（明示，不冒充迁移）。 */
function v9014Transition(layer,obj,to,event,evidenceRef){
 if(!obj||typeof obj!=='object')return{ok:false,error:'状态对象缺失'};
 var table=V9014_TABLES[layer],set=V9014_STATE_SETS[layer];
 if(!table)return{ok:false,error:'未知状态层 '+layer};
 obj.history=obj.history||[];
 var from=obj.status;
 function audit(result){
   obj.history.push({layer:layer,from:from,to:to,at:Date.now(),
     event:String(event||''),evidenceRef:String(evidenceRef||''),
     result:result});}
 if(set.indexOf(from)<0){audit('REJECTED_UNKNOWN_FROM');
   return{ok:false,error:'未知当前状态 '+from+'（层 '+layer+'），须先迁移到 NEEDS_RECOVERY'}}
 if(set.indexOf(to)<0){audit('REJECTED_UNKNOWN_TO');
   return{ok:false,error:'未知目标状态 '+to+'（层 '+layer+'）'}}
 if(from===to)return{ok:true,status:to,noop:true};
 if((table[from]||[]).indexOf(to)<0){audit('REJECTED_ILLEGAL');
   return{ok:false,error:'非法迁移 '+layer+' '+from+' -> '+to}}
 audit('OK');obj.status=to;obj.updatedAt=Date.now();
 return{ok:true,status:to}}

/* 工具档位归一：显式允许列表。布尔 true 不是证明，只降 unverified；
 * 未知档位/无档位文本降 unverified；ERROR 前缀 failed。 */
function v9014ToolTier(input){
 if(input===true)return 'unverified';
 if(input===false||input==null)return 'failed';
 if(typeof input==='object'){
   if(V9014_TOOL_TIERS.indexOf(input.status)>=0)return input.status;
   return v9014ToolTier(input.message||input.text||'')}
 var s=String(input);
 if(V9014_TOOL_TIERS.indexOf(s)>=0)return s;
 if(typeof parseResult==='function'){
   var pr=parseResult(s);
   if(/\[事务台账\][^\n]*登记失败/.test(s)&&['verified','partial','unverified'].indexOf(pr.status)>=0)return 'partial';
   return pr.status}
 if(s.indexOf('ERROR')===0)return 'failed';
 if(s.indexOf('PARTIAL')===0)return 'partial';
 var m=s.match(/^\[状态:\s*(verified|unverified|partial|failed)\b/);
 return m?m[1]:'unverified'}
function v9014ToolOk(tier){return v9014ToolTier(tier)==='verified'}
function v9014ToolState(tier){
 return {verified:'VERIFIED',partial:'PARTIAL',unverified:'UNVERIFIED',
   failed:'FAILED'}[v9014ToolTier(tier)]}

/* 旧数据迁移：未知 -> NEEDS_RECOVERY；旧 SUCCEEDED/done 无证据 -> UNVERIFIED；
 * 已知中间态重启 -> PAUSED；终态新口径原样保留。绝不默认 VERIFIED。 */
function v9014MigrateTaskStatus(old){
 old=String(old==null?'':old);
 if(old==='SUCCEEDED'||old==='done')return 'UNVERIFIED';
 if(old==='failed')return 'FAILED';
 if(['VERIFIED','PARTIAL','UNVERIFIED','FAILED','NEEDS_RECOVERY','CANCELLED'].indexOf(old)>=0)
   return old;
 if(['CREATED','ANALYZING','PLANNING','WAITING_APPROVAL','RUNNING','WAITING_MODEL',
     'WAITING_TOOL','PAUSING','VERIFYING','RECOVERING'].indexOf(old)>=0)return 'PAUSED';
 if(old==='PAUSED'||old==='NEEDS_USER')return old;
 return 'NEEDS_RECOVERY'}
function v9014MigrateStepStatus(old){
 old=String(old==null?'':old);
 if(V9014_STEP_STATES.indexOf(old)>=0)
   return old==='running'?'interrupted':old;
 return 'needs_recovery'}

/* 终态判定表（纯函数）：输入各层事实，输出任务终态+原因。
 * 顺序：取消 > 保留断点(PAUSED 非终态) > 不确定副作用 > 未解决失败 >
 * partial > 证据/档位未验证 > VERIFIED（须证据 PASS 且闭环 verified/readonly
 * 且无 partial/unverified/failed 最新工具档位且必需节点完成）。 */
function v9014FinalState(input){
 input=input||{};
 if(input.discard)return{status:'CANCELLED',reason:'用户清空'};
 if(input.keep)return{status:'PAUSED',reason:input.keepReason||'保留断点'};
 if(input.needsRecovery)return{status:'NEEDS_RECOVERY',
   reason:input.needsRecoveryReason||'存在不确定副作用/事务状态，须先核查'};
 if(input.clFailed)return{status:'FAILED',reason:String(input.clFailed)};
 var tiers=input.toolTiers||[];
 var hasPartial=tiers.indexOf('partial')>=0||input.clResult==='partial';
 var hasUnverified=tiers.indexOf('unverified')>=0;
 var hasFailed=tiers.indexOf('failed')>=0;
 var nodes=input.planNodes||[];
 var nodePartial=nodes.some(function(n){return n&&(n.status==='partial'||n.status==='failed')});
 var nodeUnverified=nodes.some(function(n){return n&&n.status==='unverified'});
 var nodePending=nodes.some(function(n){return n&&!n.optional&&
   ['pending','queued','running','paused','interrupted','needs_recovery'].indexOf(n.status)>=0&&
   !(input.hasMods&&['modify','manifest','dex','script'].indexOf(n.id)>=0)});
 if(nodes.some(function(n){return n&&n.status==='needs_recovery'}))
   return{status:'NEEDS_RECOVERY',reason:'计划节点待恢复核查'};
 if(hasPartial||nodePartial)
   return{status:'PARTIAL',reason:'部分步骤/工具只部分完成，整体目标未完成'};
 if(input.evidenceVerdict==='FAIL')
   return{status:'FAILED',reason:'证据验证 FAIL'};
 var evidencePass=input.evidenceVerdict==='PASS';
 var clOk=input.clResult==='verified'||input.clResult==='readonly';
 if(evidencePass&&clOk&&!hasUnverified&&!hasFailed&&!nodeUnverified&&!nodePending)
   return{status:'VERIFIED',reason:'必需步骤完成且证据独立复核 PASS'};
 if(nodePending&&(input.hasMods||tiers.length))
   return{status:'PARTIAL',reason:'必需计划节点未完成（'+
     nodes.filter(function(n){return n&&!n.optional&&
       ['pending','queued','running','paused','interrupted'].indexOf(n.status)>=0})
       .map(function(n){return n.id}).join(',')+'）'};
 return{status:'UNVERIFIED',
   reason:!evidencePass?'证据未独立复核 PASS（'+(input.evidenceVerdict||'UNKNOWN')+'），结果无法证明'
     :hasUnverified||nodeUnverified?'存在 unverified 工具/节点结果'
     :hasFailed?'存在 failed 工具结果且无后续 verified 覆盖'
     :'闭环结论未验证（'+(input.clResult||'unknown')+'）'}}

/* 记录每个工具的最新档位（重试 verified 可覆盖旧 partial/failed）。 */
function v9014RecordToolTier(run,name,tier){
 if(!run)return;
 run.v9014Tools=run.v9014Tools||{};
 run.v9014Tools[name]=v9014ToolTier(tier)}
function v9014RunToolTiers(run){
 var m=(run&&run.v9014Tools)||{};
 return Object.keys(m).map(function(k){return m[k]})}

/* ---- 接线：扩展 v9 任务状态集/转换表，收尾先 VERIFYING 再证据定稿 ---- */
if(typeof V9_STATES!=='undefined'){
 ['VERIFIED','PARTIAL','UNVERIFIED','NEEDS_RECOVERY'].forEach(function(s){
   if(V9_STATES.indexOf(s)<0)V9_STATES.push(s)});
 Object.keys(V9014_TASK_TRANSITIONS).forEach(function(k){
   if(V9_TRANSITIONS[k]!==undefined||V9_STATES.indexOf(k)>=0)
     V9_TRANSITIONS[k]=V9014_TASK_TRANSITIONS[k].slice()});
 /* SUCCEEDED 不再是任何状态的合法目标 */
 Object.keys(V9_TRANSITIONS).forEach(function(k){
   V9_TRANSITIONS[k]=V9_TRANSITIONS[k].filter(function(s){return s!=='SUCCEEDED'})});
}
var _v9014Transition=typeof v9Transition==='function'?v9Transition:null;
if(_v9014Transition){
 v9Transition=function(task,to,reason,evidenceRef){
   if(!task||V9_STATES.indexOf(task.status)<0){
     if(task){task.history=task.history||[];
       task.history.push({from:task.status,to:to,at:Date.now(),
         reason:String(reason||''),evidenceRef:String(evidenceRef||''),
         result:'REJECTED_UNKNOWN_FROM'})}
     return{ok:false,error:'未知当前状态 '+(task&&task.status)+'，须先迁移到 NEEDS_RECOVERY'}}
   var r=v9014Transition('task',task,to,reason,evidenceRef);
   /* v9014Transition 已写 history（含 reason 在 event 字段）；补 reason 兼容旧读法 */
   var h=task.history[task.history.length-1];
   if(h&&h.reason===undefined)h.reason=String(reason||'');
   return r};
}
/* lt -> v9 映射补新终态；旧 SUCCEEDED 映射 UNVERIFIED */
if(typeof V9_LT_MAP!=='undefined'){
 V9_LT_MAP.VERIFYING='VERIFYING';V9_LT_MAP.VERIFIED='VERIFIED';
 V9_LT_MAP.PARTIAL='PARTIAL';V9_LT_MAP.UNVERIFIED='UNVERIFIED';
 V9_LT_MAP.NEEDS_RECOVERY='NEEDS_RECOVERY';V9_LT_MAP.SUCCEEDED='UNVERIFIED';
}
function v9SeqAudit9014(){
 var fns=['v9014Transition','v9014ToolTier','v9014FinalState',
   'v9014MigrateTaskStatus','v9014MigrateStepStatus'];
 var missing=fns.filter(function(n){return typeof eval(n)!=='function'});
 return{version:V9014_VERSION,missing:missing,ok:!missing.length,
  gates:['四层状态分开','终态语义统一','单一状态机+审计','VERIFIED须证据PASS',
    'partial/unverified不完成','未知状态迁移NEEDS_RECOVERY'],
  notTested:['真机杀进程恢复','正式签名覆盖']}}

/* 9.1.0 全系统集成（任务书版本八）：跨模块一致性、端到端场景判定、
 * 压力有界性与正式发布门禁。原则：集成判定只认各模块真实证据，
 * 缺真机/LIVE 证据标 NOT_RUN/BLOCKED，绝不以桌面模拟冒充正式发布。 */
var V910_VERSION='10.0.0';
var V910_SCENARIOS={
  A:'多文件功能开发：分析-修改-编译-测试-交付',
  B:'修改中断网，恢复后核对事务并继续',
  C:'模型 Key 失效，识别类别并按策略切换',
  D:'流式输出中断，避免重复执行工具副作用',
  E:'编译失败，日志定位修复后再次构建',
  F:'应用被系统回收，重启后恢复任务',
  G:'回滚前外部修改，拒绝静默覆盖进冲突处理'};
var V910_MODULE_FNS=['v9013ValidateEvidence','v9SeqEvidenceSummary',
  'v9014Transition','v9014FinalState','v9015BackupStatus',
  'v9016ClassifyFault','v9016PickSwitch','v9017OperationId',
  'v9017RecoveryPlan','v9018ProjectProfile','v9018BuildCommand',
  'v9018BuildReport'];
function v910NormPath(p){
  p=String(p==null?'':p).replace(/\\/g,'/');
  var abs=p.charAt(0)==='/',out=[];
  p.split('/').forEach(function(s){
    if(!s||s==='.')return;
    if(s==='..'){if(out.length&&out[out.length-1]!=='..')out.pop();
      else if(!abs)out.push('..');return}
    out.push(s)});
  return (abs?'/':'')+out.join('/')||(abs?'/':'.')}
function v910Inside(root,p){
  root=v910NormPath(root);p=v910NormPath(p);
  return p===root||p.indexOf(root+'/')===0}
function v910ModuleAudit(){
  var missing=V910_MODULE_FNS.filter(function(f){
    return typeof globalThis[f]!=='function'});
  return{version:V910_VERSION,present:V910_MODULE_FNS.length-missing.length,
    missing:missing,ok:missing.length===0}}
/* 跨模块一致性：同一 taskId/stepId/transactionId 贯穿证据/状态/备份；
 * VERIFIED 必须有证据 PASS；未知非幂等操作必须 NEEDS_RECOVERY；
 * UI 展示状态与持久化状态不一致即 FAIL；迁移失败须保留原数据。 */
function v910CrossCheck(input){
  input=input||{};var issues=[];
  var task=input.task||{},ev=input.evidence||[];
  ev.forEach(function(e,i){
    if(task.id&&e.taskId!==task.id)issues.push('evidence['+i+'] taskId 不一致');
    if(!e.stepId)issues.push('evidence['+i+'] 缺 stepId');
    if(e.type==='file'&&!e.transactionId)
      issues.push('evidence['+i+'] 文件证据缺 transactionId')});
  var txIds={};(input.transactions||[]).forEach(function(t){txIds[t.id]=t.state});
  ev.forEach(function(e,i){
    if(e.transactionId&&input.transactions&&!txIds[e.transactionId])
      issues.push('evidence['+i+'] transactionId 不在事务台账')});
  if(task.state==='VERIFIED'&&input.evidenceVerdict!=='PASS')
    issues.push('任务 VERIFIED 但证据汇总非 PASS（假完成）');
  if((input.unknownOps||[]).length&&task.state!=='NEEDS_RECOVERY'
      &&task.state!=='FAILED')
    issues.push('存在未知非幂等操作但任务未转 NEEDS_RECOVERY');
  (input.backups||[]).forEach(function(b,i){
    if(b.state==='needs_recovery'&&task.state==='VERIFIED')
      issues.push('backup['+i+'] 待恢复但任务 VERIFIED')});
  if(input.uiState&&input.persistedState&&input.uiState!==input.persistedState)
    issues.push('UI 状态 '+input.uiState+' 与持久化 '+input.persistedState+' 不一致');
  if(input.migration&&input.migration.ok===false
      &&input.migration.originalPreserved!==true)
    issues.push('迁移失败且原数据未保留');
  return{ok:issues.length===0,state:issues.length?'FAIL':'PASS',issues:issues}}
/* 端到端场景 A-G：每场景须真实证据字符串，缺=NOT_RUN，fail=FAIL */
function v910ScenarioVerdict(results){
  results=results||{};
  var rows=Object.keys(V910_SCENARIOS).map(function(id){
    var r=results[id]||{};
    var state=r.state||(r.ok===true?'PASS':r.ok===false?'FAIL':'NOT_RUN');
    if(['PASS','FAIL','NOT_RUN','BLOCKED','UNVERIFIED'].indexOf(state)<0)
      state='UNVERIFIED';
    if(state==='PASS'&&!r.evidence)state='UNVERIFIED';
    return{id:id,label:V910_SCENARIOS[id],state:state,
      evidence:String(r.evidence||'').slice(0,300)}});
  return{rows:rows,
    verdict:rows.some(function(r){return r.state==='FAIL'})?'FAIL'
      :rows.every(function(r){return r.state==='PASS'})?'PASS':'UNVERIFIED',
    missing:rows.filter(function(r){return r.state!=='PASS'})
      .map(function(r){return r.id+':'+r.state})}}
/* 压力有界性：日志/历史封顶丢弃计数明示；同工作区串行、异工作区并行、
 * 队列超限拒绝而非无限堆积（防多任务/长日志撑爆）。 */
function v910BoundedPush(list,item,cap){
  cap=Math.max(1,cap||500);list.push(item);var dropped=0;
  while(list.length>cap){list.shift();dropped++}
  return{size:list.length,dropped:dropped,cap:cap}}
function v910ConcurrencyGate(active,ws,cap){
  active=active||[];cap=cap||8;
  if(active.indexOf(ws)>=0)
    return{ok:false,error:'WORKSPACE_BUSY',reason:'同工作区已有任务串行等待'};
  if(active.length>=cap)
    return{ok:false,error:'QUEUE_FULL',reason:'并发任务达上限 '+cap+'，拒绝堆积'};
  return{ok:true,parallel:active.length}}
function v910StressCheck(input){
  input=input||{};var issues=[];
  if((input.logLines||0)>(input.logCap||5000))issues.push('日志超封顶未截断');
  if((input.historyItems||0)>(input.historyCap||1000))issues.push('任务历史超封顶');
  if((input.backupBytes||0)>(input.backupCapBytes||512*1024*1024))
    issues.push('备份超容量上限');
  if(input.storageFreeBytes!==undefined&&input.storageFreeBytes<0)
    issues.push('存储空间为负（口径错误）');
  return{ok:issues.length===0,state:issues.length?'FAIL':'PASS',issues:issues,
    note:'桌面有界性检查不等于真机多小时/多任务压力实测'}}
/* 正式发布门禁：任一硬项缺失=BLOCKED 并列明，不合成 PASS。
 * 真机/LIVE 未跑时如实阻断正式发布结论（可交验收，不可宣称已发布）。 */
function v910ReleaseGate(input){
  input=input||{};var blockers=[];
  if((input.p0||0)>0)blockers.push('P0 未解决 '+input.p0);
  if((input.p1||0)>0&&!input.p1RiskApproved)
    blockers.push('P1 未解决且无批准风险说明 '+input.p1);
  if(input.regression!=='PASS')blockers.push('回归测试非 PASS：'+(input.regression||'NOT_RUN'));
  if(input.special!=='PASS')blockers.push('专项测试非 PASS：'+(input.special||'NOT_RUN'));
  if(input.liveMagpie!=='PASS')blockers.push('真实 Magpie 未通过：'+(input.liveMagpie||'NOT_RUN'));
  if(input.device!=='PASS')blockers.push('真机构建安装启动未通过：'+(input.device||'NOT_RUN'));
  if(input.e2e!=='PASS')blockers.push('端到端场景未全过：'+(input.e2e||'NOT_RUN'));
  if(input.buildable!=='PASS')blockers.push('完整源码独立构建非 PASS：'+(input.buildable||'NOT_RUN'));
  if(input.credentialScan!=='PASS')blockers.push('凭据扫描非 PASS：'+(input.credentialScan||'NOT_RUN'));
  return{state:blockers.length?'BLOCKED':'PASS',blockers:blockers,
    note:blockers.length?'门禁阻断：可交人工验收，不得宣称正式发布完成'
      :'全部门禁证据齐，可进入正式发布'}}
function v910IntegrationReport(input){
  input=input||{};
  var audit=v910ModuleAudit(),cross=v910CrossCheck(input.cross||{}),
    scen=v910ScenarioVerdict(input.scenarios||{}),
    stress=v910StressCheck(input.stress||{}),
    gate=v910ReleaseGate(input.gate||{});
  var md=['# v9.1.0 集成报告',
    '- 模块接口：'+audit.present+'/'+V910_MODULE_FNS.length
      +(audit.missing.length?' 缺 '+audit.missing.join(','):''),
    '- 跨模块一致性：'+cross.state
      +(cross.issues.length?'（'+cross.issues.join('；')+'）':''),
    '- 端到端 A-G：'+scen.verdict
      +(scen.missing.length?' 未全过 '+scen.missing.join(','):''),
    '- 压力有界性：'+stress.state+'（'+stress.note+'）',
    '- 发布门禁：'+gate.state
      +(gate.blockers.length?' 阻断：'+gate.blockers.join('；'):'')].join('\n');
  return{audit:audit,cross:cross,scenarios:scen,stress:stress,gate:gate,
    markdown:md}}
function v9SeqAudit910(){
  var fns=['v910NormPath','v910Inside','v910ModuleAudit','v910CrossCheck',
    'v910ScenarioVerdict','v910BoundedPush','v910ConcurrencyGate',
    'v910StressCheck','v910ReleaseGate','v910IntegrationReport'];
  return{version:V910_VERSION,
    present:fns.filter(function(f){return typeof globalThis[f]==='function'}),
    missing:fns.filter(function(f){return typeof globalThis[f]!=='function'}),
    modules:v910ModuleAudit(),
    notTested:['真机验收','真实 Magpie LIVE','多小时任务','设备重启恢复']}}

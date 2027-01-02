/* v7.8.0 长任务：把 Agent 运行过程写进 Java 侧数据库，恢复时按台账判定。
 * 台账写不进去就不执行工具，否则中断后无法判断写操作是否生效。 */
function ltOn(){return !!(B&&B.taskOp)}
/* 同步桥，返回解析后的数据；失败抛错 */
function ltCall(op,a){
  var r=JSON.parse(B.taskOp(op,JSON.stringify(a||{})));
  if(!r.ok)throw new Error(r.error);
  return r.data===''?null:JSON.parse(r.data)}
/* 只影响展示和审计的写入：失败提示一次，不中断任务 */
function ltNote(run,op,a){
  if(!ltOn()||!run.taskId)return false;
  try{ltCall(op,Object.assign({id:run.taskId},a));return true}
  catch(e){if(!run._ltFailed){run._ltFailed=true;toast('任务记录写入失败：'+e.message)}return false}}
/* 9.0.14: 先落可靠存储再更新内存镜像；落库失败不短路、不假装已更新，
 * 返回 false 且镜像保持旧态，后续同态 move 可重试。 */
function ltMove(run,status,reason,evidenceRef){
  if(!ltOn()||run.ltStatus===status)return true;
  try{var r=ltCall('move',{id:run.taskId,status:status,reason:reason||'',
    evidenceRef:evidenceRef||''});
    if(r&&r.ok===false)throw new Error(r.error||'非法状态迁移')}
  catch(e){run._ltMoveError=String(e&&e.message||e);
    if(typeof toast==='function')toast('任务状态保存失败（未更新）：'+run._ltMoveError);
    return false}
  run.ltStatus=status;run._ltMoveError='';return true}

function ltStart(run,resumeId){
  if(!ltOn())return;
  run.taskId=resumeId||'t'+Date.now().toString(36)+(++seq);
  run.ledger={};
  if(resumeId){ltMove(run,'RECOVERING','用户继续任务');return}
  if(!ltNote(run,'create',{title:run.text.slice(0,80),goal:run.text,ws:wsPath,pkg:knownPkg()||'',
    policy:aiModelCfg().auto?'自动切换备用模型':'固定模型',model:run.cfg.model})){
    run._ltFailed=true;return}
  ltMove(run,'RUNNING')}

/* ---- 工具台账 ---- */
function ltToolSpec(name,args){
  var s={readOnly:!toolIsWrite(name)},np=normalizeToolPaths(name,args);
  if(np.error)return s; /* 路径不合法，执行时会被拒绝 */
  args=np.args;
  if(name==='apply_edits'&&Array.isArray(args.edits)){
    var one=args.edits.filter(function(e){return args.edits.filter(function(x){return x.path===e.path}).length===1})[0];
    if(!one)return s;
    s=ltToolSpec({write:'write_file','delete':'delete_file',replace:'replace_text'}[one.action],
      {path:one.path,content:one.text,expected_old:one.expected_old,replacement:one.text});
    s.multi=true;return s}
  if(name==='write_file'){s.target=args.path;s.text=String(args.content==null?'':args.content)}
  else if(name==='replace_text'){s.target=args.path;s.old=args.expected_old;s['new']=String(args.replacement==null?'':args.replacement)}
  else if(name==='delete_file'){s.target=args.path;s.deletes=true}
  else if(name==='copy_file'||name==='move_file'){s.target=args.to;s.source=args.from}
  return s}
/* 连续打包失败次数；成功一次清零，取消不计 */
function packCount(run,name,pr,text){
  if(name!=='pack_apk'||/已取消|用户拒绝/.test(text))return;
  run.packFails=pr.status==='failed'||text.indexOf('ERROR')===0?(run.packFails||0)+1:0}
function packBlocked(run){
  return (run.packFails||0)>run.modeCfg.repairRounds?'打包已连续失败 '+run.packFails+' 次，超过自动修复上限 '+run.modeCfg.repairRounds+
    ' 轮，本条未执行。停止修改，向用户报告失败阶段、错误类别、构建日志路径和已改文件':''}
window.__toolProgress=function(t){if(agentRun&&agentRun.statusEl)agentRun.statusEl.textContent=t+'…（可点停止）';else toast(t)};
function ltToolRun(run,n,exec){
  if(!ltOn()||!run.taskId)return exec().then(function(r){packCount(run,n.name,parseResult(r),String(r));return r});
  var key=run.ledger[n.id];
  /* 9.0.17 intent 先落台账（含 operationId）再执行；台账说重复就不执行 */
  var cls=(typeof v9017ClassifyTool==='function')?v9017ClassifyTool(n.name)
    :{category:'other_write',readOnly:!toolIsWrite(n.name)};
  var opId=(typeof v9017OperationId==='function')
    ?v9017OperationId(run.taskId,run.step,n.name,n.args):'';
  n.operationId=opId;run.currentOperationId=opId;
  n.stepId=(typeof v916StepId==='function')?v916StepId(run.taskId,run.step):'';
  try{var begin=ltCall('toolBegin',Object.assign({id:run.taskId,callId:key,name:n.name,
      args:n.call.function.arguments,operationId:opId,category:cls.category,
      stepId:n.stepId,attempt:run.retryCount||0},
      ltToolSpec(n.name,n.args)));
    if(begin&&begin.duplicate){
      if(begin.action==='REUSE')
        return Promise.resolve('OK\n[幂等台账] '+n.name+' 同一步同参数已完成（operationId='+
          opId+'），复用上次结果，没有重复执行。\n'+String(begin.result||'').slice(0,2000));
      return Promise.resolve('ERROR: [幂等台账] '+n.name+' 上次结果未知（状态 '+
        begin.status+'，operationId='+opId+'），未重复执行。先用只读工具核查现状，'+
        '确认未生效并换一步再重做，不要直接重复。')}}
  catch(e){return Promise.resolve('ERROR: 工具台账写入失败，未执行 '+n.name+'：'+e.message)}
  ltMove(run,'WAITING_TOOL');
  function end(text,tier){var okEnd=ltNote(run,'toolEnd',{callId:key,tier:tier,
    ok:tier==='verified',result:aiRedact(text)});run.currentOperationId='';return okEnd}
  return exec().then(function(r){
    var text=String(r),pr=parseResult(text);
    packCount(run,n.name,pr,text);
    var tier=(typeof v9014ToolTier==='function')?v9014ToolTier(text):pr.status;
    var endOk=end(text,tier);
    if(!endOk){run._ltFailed=true;
      return 'ERROR: 工具已执行但台账结果写入失败，结果未知（operationId='+opId+
        '），不要直接重复执行，先核查现状。原结果摘要：'+text.slice(0,500)}
    if(typeof v9SeqToolObserved==='function')v9SeqToolObserved(run,n.name,tier,text);
    if(n.name==='pack_apk'){
      var m=text.match(/产物路径: (.+)/);
      if(m&&tier!=='failed')ltNote(run,'artifact',{path:m[1].trim(),kind:'apk'})}
    return r},function(e){end('ERROR: '+((e&&e.message)||e),'failed');
      if(typeof v9014RecordToolTier==='function')v9014RecordToolTier(run,n.name,'failed');
      throw e})}

/* ---- 检查点 ---- */
function ltCheckpoint(run,msgs,boundary){
  if(typeof v9SeqCheckpoint==='function')v9SeqCheckpoint(run,msgs,boundary);
  if(!ltOn()||!run.taskId)return false;
  ltSyncPlan(run);
  var ckData={step:run.step,msgs:sanitizeCheckpointMsgs(msgs),
    toolLog:run.toolLog.slice(-100),snapId:run.snapId,model:run.cfg.model,modelSwitches:run.modelSwitches,
    ledger:run.ledger,cl:run.cl,plan:ltPlan(run),since:run.ltSince,workMode:run.workMode,injects:run.pendingInject.slice()};
  if(typeof v9017CheckpointEnvelope==='function')
    ckData=v9017CheckpointEnvelope(run,msgs,boundary,ckData);
  if(typeof v916CheckpointFields==='function')
    ckData=v916CheckpointFields(run,ckData);
  var ckOk=ltNote(run,'checkpoint',{boundary:boundary,data:ckData});
  ltNote(run,'update',{model:run.cfg.model,current_step:'第 '+run.step+' 步'});
  return ckOk}
/* 计划按工作区存，上一个任务留下的不算本任务的 */
function ltPlan(run){var p=taskPlanV35();return p&&Array.isArray(p.steps)&&p.createdAt>=run.ltSince?p:null}
function ltModelEvent(run,rec){
  if(typeof v9SeqModelUsage==='function')v9SeqModelUsage(run,rec);
  if(run.cl)clModelRecord(run.cl,rec);
  var end=!!rec.finishedAt;
  ltNote(run,'journal',{event:!end?'MODEL_STARTED':rec.status==='SUCCEEDED'?'MODEL_COMPLETED':'MODEL_FAILED',
    detail:rec.requestId+' '+rec.model+' 第 '+rec.attempt+' 次'+(end?' '+rec.status+(rec.category?' '+rec.category:'')+' '+rec.ms+'ms':'')})}
function ltSyncPlan(run){
  var p=ltPlan(run);
  if(p&&run.ltPlanAt!==p.createdAt){run.ltPlanAt=p.createdAt;ltNote(run,'journal',{event:'PLAN_SAVED',detail:p.steps.length+' 步'})}
  if(p)ltNote(run,'steps',{steps:p.steps})}

/* 恢复：把检查点里没有结果的工具调用逐个判定。
 * 返回 {msgs, notes, rerun}；rerun 是可以安全重跑的调用数 */
var LT_PENDING=/^ERROR: 上次任务在此工具执行期间中断/;
function ltRecover(taskId,ck){
  var notes=[],rerun=0,applied=[];
  var msgs=ck.msgs.map(function(m){
    if(m.role!=='tool'||!LT_PENDING.test(m.content))return m;
    var key=ck.ledger&&ck.ledger[m.tool_call_id];
    var d=key?ltCall('toolDecide',{id:taskId,callId:key}):{action:'VERIFY',name:'未登记的工具',target:''};
    var label=(d.name||'工具')+(d.target?' '+d.target:''),text;
    if(d.action==='REUSE'){
      text=d.finished?d.result:'OK\n[恢复核查] 文件内容与预期一致，上次已经生效，没有重复执行。';
      notes.push(label+'：已生效，复用结果');
      applied.push({name:d.name,known:true,target:d.target,note:'中断前已生效，恢复时复用结果',
        result:d.finished?d.result:'',status:parseResult(d.result).status})}
    else if(d.action==='RERUN'||d.action==='NOT_STARTED'){
      rerun++;
      text='ERROR: [恢复核查] 上次没有执行成功，目标没有变化。仍需要时请重新调用一次。';
      notes.push(label+'：没有执行，可以重做')}
    else{
      text='ERROR: [恢复核查] 上次执行中断，结果无法确认。先用只读工具核查现状，再决定是否重做，不要直接重复。';
      notes.push(label+'：结果不明，要求先核查');
      if(!d.name||toolIsWrite(d.name))applied.push({name:d.name||'未登记的工具',known:!!d.name,target:d.target,note:'中断时结果不明'})}
    return Object.assign({},m,{content:toolResultForModel(d.name||'tool',text)})});
  return {msgs:msgs,notes:notes,rerun:rerun,applied:applied}}

/* 用数据库里的检查点替换 localStorage 断点；没有任务号（旧版断点）原样返回 */
function ltHydrate(t){
  if(!ltOn()||!t.taskId)return t;
  var ck=ltCall('lastCheckpoint',{id:t.taskId});
  if(!ck)return t;
  var d=ck.data;
  /* 9.0.17 恢复前核对：schema 迁移/工作区/未知非幂等操作 */
  if(typeof v9017MigrateCheckpoint==='function'){
    var mig=v9017MigrateCheckpoint(d);
    if(!mig.ok){toast('恢复核查：'+mig.error);return t}
    d=mig.data}
  var plan=null;
  try{var rp=ltCall('recoverPlan',{id:t.taskId});
    if(typeof v9017RecoveryPlan==='function')
      plan=v9017RecoveryPlan({status:rp.status,ws:rp.workspace},d,
        rp.unknownOps||[],(typeof wsPath!=='undefined')?wsPath:'');
    if(plan&&plan.action==='none'){toast('恢复核查：'+plan.reason);return t}
    if(typeof v916RecoveryClass==='function'){
      var rc=v916RecoveryClass({status:rp.status,
        unknownOps:(rp.unknownOps||[]).length,
        workspaceExists:rp.workspace?rp.workspaceExists!==false:true,
        workspaceMismatch:!!(plan&&plan.action==='needs_recovery'),
        checkpointValid:true});
      if(rc.classification==='UNRECOVERABLE'){
        toast('恢复核查：'+rc.reason);return t}
      if(rc.classification==='NEEDS_CONFIRMATION'){
        toast('恢复核查（需确认）：'+rc.reason);
        if(typeof confirm==='function'&&
           !confirm(rc.reason+'\n仍要恢复并先核查未知操作吗？'))return t}}
    else if(plan&&(plan.action==='needs_recovery'||plan.action==='verify_first'))
      toast('恢复核查：'+plan.reason);
  }catch(e){}
  var r=ltRecover(t.taskId,d);
  if(plan&&plan.reason)r.notes.unshift(plan.reason);
  if(r.notes.length)toast('恢复核查：'+r.notes.join('；'));
  if(d.cl){
    r.applied.forEach(function(x){clRecovered(d.cl,x)});
    d.cl.recoveries.push(new Date().toLocaleString()+' 从第 '+d.step+' 步恢复'+
      (r.notes.length?'：'+r.notes.join('；'):''))}
  return Object.assign({},t,{cl:d.cl,since:d.since,workMode:d.workMode,injects:d.injects,snapId:d.snapId,
    checkpoint:{step:d.step,phase:ck.boundary,snapId:d.snapId,msgs:r.msgs,updatedAt:ck.at,
      toolLog:d.toolLog.concat(r.notes.map(function(x){return '- 恢复核查：'+x}))}})}

/* 任务结束。用户停止=暂停，可继续；请求失败=暂停，不等于任务失败 */
function ltFinish(run,finalText,disp){
  if(!ltOn()||!run.taskId)return;
  if(run.cancelRequested)ltMove(run,'CANCELLED','用户取消任务（不可续跑）');
  else if(run.discard)ltMove(run,'CANCELLED','用户清空对话');
  else if(!disp.keep){
    if(run.ltStatus==='WAITING_TOOL'||run.ltStatus==='RECOVERING')ltMove(run,'RUNNING');
    /* 9.0.14: 答完先 VERIFYING，证据门异步定稿终态，不直接 SUCCEEDED */
    ltMove(run,run.clFailed?'FAILED':'VERIFYING',
      run.clFailed||'Agent答完，证据独立复核定稿')}
  else{ltNote(run,'update',{error:disp.reason});ltMove(run,'PAUSED',disp.reason)}}

/* 启动时：上次没有正常结束的任务转为恢复中，并把检查点交给「继续任务」 */
function ltBoot(){
  if(!ltOn())return;
  try{
    var list=ltCall('interrupted')||[];
    if(list.length)toast('有 '+list.length+' 个任务上次被中断，可在任务中心继续');
    ltCall('prune',{beforeMs:Date.now()-ltKeepDays()*86400000});
  }catch(e){toast('任务库打开失败：'+e.message)}}
function ltKeepDays(){var n=parseInt(lsGet('apkstudio_task_keep_days'),10);return n>=1&&n<=3650?n:30}
/* 整个任务的总时限（小时），0=不限；与单次请求、单个工具的时限无关 */
function taskDeadlineMs(){var n=parseFloat(lsGet('apkstudio_task_deadline_h'));return n>0&&n<=720?n*3600000:0}

function pauseAgent(){
  if(!agentRun||agentRun.finished||agentRun.stopping){toast('当前没有运行中的任务');return}
  if(agentRun.paused){toast('任务已经暂停');return}
  agentRun.pauseRequested=true;if(typeof v9SeqPause==='function')v9SeqPause(agentRun);toast('当前这一步完成后暂停（检查点落盘后才显示已暂停）')}
function resumeAgent(){
  if(agentRun&&agentRun.paused&&agentRun.resume){if(typeof v9SeqResume==='function')v9SeqResume(agentRun);agentRun.resume();return}
  if(agentRun&&agentRun.pauseRequested){agentRun.pauseRequested=false;toast('已取消暂停');return}
  if(agentRun){toast('任务正在运行');return}
  resumePendingTask()}
/* 从任务中心继续任意一个未完成的任务 */
function ltResume(id){
  if(agentRun){toast('先等当前任务结束');return}
  var t=ltCall('list').filter(function(x){return x.id===id})[0],pt=pendingTask();
  /* 9.0.17 取消/已验证是终态，不可当暂停续跑 */
  if(t&&(t.status==='CANCELLED'||t.status==='VERIFIED')){
    toast(t.status==='CANCELLED'?'任务已取消，不能续跑（新建任务重做）':'任务已验证完成，无需续跑');
    return}
  if(pt&&!pt.taskId&&!confirm('会替换旧版留下的一条中断记录，继续？'))return;
  if(!pt||pt.taskId!==id)persistPendingTask({kind:'agent',agent:true,taskId:id,text:t.goal,wsPath:t.ws,pkg:t.pkg,startedAt:t.created_at});
  switchPage('chat');resumePendingTask()}

/* ---- 上下文分层压缩 ---- */
var DIGEST_MARK='【较早过程摘要】',DIGEST_KEY=/error|exception|fatal|失败|异常|错误|sha-?256|[0-9a-f]{40,}|产物路径|verified|\/[\w.\-]+\/[\w.\-\/]+|L[\w$]+\/[\w$\/]+;|\b[a-z]\w*(\.\w+){2,}/i;
/* 工具结果是事实，模型文字是判断，分开写；报错行、路径、类名、哈希优先保留 */
function digestMsgs(dropped,cap){
  var names={},facts=[],guess=[],asks=[];
  dropped.forEach(function(m){
    var t=String((Array.isArray(m.content)?m.content[0].text:m.content)||'');
    if(m.role==='assistant'){
      (m.tool_calls||[]).forEach(function(c){names[c.id]=c.function.name+' '+c.function.arguments.replace(/\s+/g,' ').slice(0,160)});
      if(t.trim())guess.push('- '+t.replace(/\s+/g,' ').slice(0,200))}
    else if(m.role==='tool'){
      var lines=t.split('\n').filter(function(l){return l.trim()&&l.indexOf('[工具信封]')!==0});
      var key=lines.filter(function(l){return DIGEST_KEY.test(l)}).slice(0,6);
      facts.push('- '+(names[m.tool_call_id]||'工具')+'：'+(key.length?key:lines.slice(0,1)).map(function(l){return l.trim().slice(0,240)}).join(' ⏎ '))}
    else if(t.indexOf(DIGEST_MARK)>=0){
      var p=t.split('\n## ');
      p.forEach(function(x){var b=x.split('\n').slice(1);
        if(x.indexOf('工具结果')===0)facts=b.concat(facts);
        else if(x.indexOf('模型当时')===0)guess=b.concat(guess);
        else if(x.indexOf('用户要求')===0)asks=b.concat(asks)})}
    else if(t.trim())asks.push('- '+t.replace(/\s+/g,' ').slice(0,1000))});
  /* 超出预算先丢模型的判断，再丢最早的普通结果，报错行最后丢 */
  function size(){return facts.concat(guess,asks).join('\n').length}
  while(guess.length&&size()>cap)guess.shift();
  for(var i=0;i<facts.length&&size()>cap;)if(/error|exception|fatal|失败|错误/i.test(facts[i]))i++;else facts.splice(i,1);
  while(facts.length&&size()>cap)facts.shift();
  return DIGEST_MARK+'原文已省略，需要细节时重新读取文件，不要凭摘要改代码。'+
    (asks.length?'\n## 用户要求\n'+asks.join('\n'):'')+
    (facts.length?'\n## 工具结果（已发生的事实）\n'+facts.join('\n'):'')+
    (guess.length?'\n## 模型当时的判断（未经验证）\n'+guess.join('\n'):'')}
/* 图片按固定开销估，base64 长度不代表上下文占用 */
function msgSize(m){return Array.isArray(m.content)?3000:JSON.stringify(m).length}
/* 预算按字符估：1 个 token 按 1.5 字符算，留四成给回答和误差。没填上下文长度时用 20 万字符 */
function ctxBudget(model,toolChars){
  var ctx=aiModelContext(model);
  return ctx?Math.max(8000,Math.round(ctx*0.9)-toolChars):200000}
function ltPlanText(run){
  var p=ltPlan(run);if(!p)return '';
  var cur=p.steps.filter(function(x){return x.status==='running'})[0];
  return '【任务状态】目标：'+run.text.slice(0,500)+'\n'+p.steps.map(function(x){
    return x.id+' ['+x.status+'] '+x.title+(x.status==='done'?'：'+String(x.output).slice(0,160):x.error?'：'+x.error.slice(0,160):'')}).join('\n')+
    (cur?'\n这次只处理步骤 '+cur.id+'「'+cur.title+'」'+(cur.verify?'，完成标准：'+cur.verify:'')+'。':'')}
function ltContext(run,msgs,cfg,toolChars){
  var budget=ctxBudget(cfg.model,toolChars),plan=ltPlanText(run);
  var tail=plan?[{role:'user',content:plan}]:[];
  var out=compressMsgs(msgs),sizes=out.map(msgSize);
  var total=sizes.reduce(function(a,b){return a+b},plan.length);
  if(total<=budget)return out.concat(tail);
  /* 保留系统提示和最近的完整轮次；一轮 = 助手消息加它的全部工具结果 */
  var cut=1,room=Math.round(budget*0.8);
  while(cut<out.length-2&&total>room){
    total-=sizes[cut++];
    while(cut<out.length-1&&out[cut].role==='tool')total-=sizes[cut++]}
  return [out[0],{role:'user',content:'【原始任务】'+run.text},
    {role:'user',content:digestMsgs(msgs.slice(1,cut),Math.round(budget*0.15))}].concat(out.slice(cut),tail)}

/* ---- 任务中心列表 ---- */
var LT_TEXT={DRAFT:'草稿',PLANNED:'已计划',RUNNING:'执行中',WAITING_MODEL:'等待模型',WAITING_TOOL:'执行工具',PAUSED:'已暂停',
  RECOVERING:'待恢复',VERIFYING:'证据复核中',VERIFIED:'已验证完成',PARTIAL:'部分完成',
  UNVERIFIED:'未验证',NEEDS_RECOVERY:'待恢复核查',
  SUCCEEDED:'已完成（旧版，未验证）',FAILED:'失败',CANCELLED:'已取消'};
function ltRenderList(){
  var el=$('taskListOut');if(!el)return;
  if(!ltOn()){el.textContent='当前安装包没有任务库';return}
  $('taskKeepDays').value=ltKeepDays();$('taskDeadlineH').value=taskDeadlineMs()/3600000;
  var list;try{list=ltCall('list')}catch(e){el.textContent='读取失败：'+e.message;return}
  el.innerHTML=list.map(function(t){
    var live=!!(agentRun&&agentRun.taskId===t.id),done=t.status==='VERIFIED';
    function btn(fn,text){return '<button class="ghost" onclick="'+fn+'(\''+esc(t.id)+'\')">'+text+'</button>'}
    return '<div style="padding:10px 0;border-bottom:1px solid var(--line)"><b>'+esc(t.title)+'</b><div class="small">'+LT_TEXT[t.status]+
      (t.steps_total?' · 步骤 '+t.steps_done+'/'+t.steps_total:'')+(t.current_step?' · '+esc(t.current_step):'')+
      ' · '+esc(aiModelLabel(t.model))+' · '+esc(taskTimeText(t.updated_at))+
      (live&&agentRun.statusEl?'<br>'+esc(agentRun.statusEl.textContent):'')+
      ((t.error&&!done)?'<br>最近错误：'+esc(t.error.slice(0,200)):'')+'</div><div class="row" style="margin-top:6px">'+
      (live||done||t.status==='CANCELLED'?'':btn('ltResumeUi','继续'))+(t.report?btn('ltReportUi','交付报告'):'')+btn('ltLogUi','日志与产物')+btn('ltExportUi','导出')+(live?'':btn('ltDeleteUi','删除'))+'</div></div>'}).join('')||'还没有任务'}
function ltTry(fn){try{return fn()}catch(e){toast(e.message)}}
function ltResumeUi(id){ltTry(function(){ltResume(id)})}
function ltLogUi(id){ltTry(function(){
  var d=ltCall('export',{id:id});
  showPre('taskLogOut',(d.artifacts.length?'产物\n'+d.artifacts.map(function(a){return a.path+'\nSHA-256 '+a.sha}).join('\n')+'\n\n':'')+
    '日志（最近 200 条）\n'+d.journal.slice(-200).map(function(j){return taskTimeText(j.at)+' '+j.event+' '+j.detail}).join('\n'))})}
function ltReportUi(id){ltTry(function(){showPre('taskLogOut',ltCall('export',{id:id}).task.report)})}
function ltExportUi(id){toast(String(B.taskExport(id)).slice(0,160))}
function ltDeleteUi(id){
  if(!confirm('删除这个任务的记录、检查点和日志？工作区文件和产物不受影响。'))return;
  ltTry(function(){ltCall('delete',{id:id});
    var pt=pendingTask();if(pt&&pt.taskId===id)persistPendingTask(null);
    ltRenderList()})}
function ltSettingsSave(){
  var d=+$('taskKeepDays').value,h=+$('taskDeadlineH').value;
  if(!(d>=1&&d<=3650)||!(h>=0&&h<=720)){toast('保留天数须为 1 到 3650，总时限须为 0 到 720 小时');return}
  toast(lsSet('apkstudio_task_keep_days',String(d))&&lsSet('apkstudio_task_deadline_h',String(h))?'已保存':'保存失败（存储不可用）')}
/* ---- 闭环接线 ---- */
function clLimits(run){var m=parseInt(lsGet('apkstudio_repair_minutes'),10);
  return {rounds:run.modeCfg.repairRounds,minutes:m>=1&&m<=1440?m:60}}
function clStart(run,text,saved){
  var lim=clLimits(run);
  var resumed=saved&&saved.v===1;
  if(resumed){run.cl=saved;clRenew(run.cl,lim)}
  else run.cl=clNew(text,{ws:wsPath,mode:run.modeCfg.mode,workMode:run.workMode,rounds:lim.rounds,minutes:lim.minutes});
  var sel=(typeof v9SeqDispatch==='function')?v9SeqDispatch(run.cfg,text,['tools']):aiSelectModel(run.cfg,text,['tools']);
  if(typeof v9SeqDispatchLog==='function')v9SeqDispatchLog(run,sel);
  run.cfg=sel.cfg;
  if(sel.warn)toast(sel.reason);
  run.cl.models.push({at:Date.now(),text:(resumed?'恢复时模型 ':'起始模型 ')+sel.cfg.model+'：'+sel.reason})}
function clRunTool(run,n){
  var np=normalizeToolPaths(n.name,n.args),args=np.error?n.args:np.args;
  var olds={},reads=clTestWrites(n.name,args,wsPath).map(function(path){
    return bridgeCall('readFile',[path],run).then(function(t){
      t=String(t);
      if(t.indexOf('ERROR')!==0)olds[path]=t;else if(/不存在|ENOENT|No such file/.test(t))olds[path]=null})});
  return Promise.all(reads).then(function(){
    var g=clGate(run.cl,n.name,args,wsPath,clLimits(run),toolIsWrite(n.name),olds);
    if(g.block)return 'ERROR: '+g.block;
    return g.confirm&&!confirm(g.confirm+'\n确定执行？')
      ?'用户拒绝（'+g.confirm+'未执行）':(typeof v9SeqToolPre==='function'?v9SeqToolPre(run,{name:n.name,args:args}).then(function(block){return block||runToolAsync(n.name,args,run).then(function(rr){var tierp=(typeof v9014ToolTier==='function')?v9014ToolTier(rr):parseResult(rr).status;return (typeof v9SeqToolPost==='function'?v9SeqToolPost(run,{name:n.name,args:args},tierp):Promise.resolve()).then(function(){return rr})})}):runToolAsync(n.name,n.args,run))}).then(function(r){
    clObserve(run.cl,n.name,args,r,parseResult(r).status);
    /* 9.1.4 D：新崩溃 ROLLBACK 由代码执行回滚，不靠模型自觉 */
    if(run.cl.v913&&run.cl.v913.rollbackPending&&typeof v9SeqRollback==='function'){
      return v9SeqRollback(run).then(function(msg){
        var ok=String(msg).indexOf('NEEDS_RECOVERY')<0&&String(msg).indexOf('失败')<0;
        if(ok){run.cl.v913.rollbackPending=false;run.cl.v913.decision='ROLLED_BACK'}
        else run.cl.v913.stop=true;
        return r+'\n【系统强制回滚】'+msg+(ok?'':'（回滚未确认，已强制停止继续修改）')},
      function(e){run.cl.v913.stop=true;
        return r+'\n【系统强制回滚失败】'+String(e&&e.message||e)+'（已强制停止继续修改）'})}
    var shot=n.name==='screenshot'&&String(r).match(/截图已保存: (.+?) \(\d+ 字节\)/);
    if(shot)run.image=shot[1];
    return r})}
/* 截图交给声明了图像输入的模型；没有这样的模型就明说没发送 */
function clAttachImage(run,msgs){
  var path=run.image;if(!path)return;run.image='';
  msgs.forEach(function(m){if(Array.isArray(m.content))m.content=m.content[0].text+'（图片已从上下文移除）'});
  function skip(why){msgs.push({role:'user',content:'【系统】截图没有发送给你：'+why+'。不要描述画面内容。'})}
  if(aiModelCan(run.cfg,'vision')!==true){
    var next=aiPickFallback(run.cfg,['tools','vision'],[run.cfg.model],0);
    if(!next){skip('没有可用的、声明支持图像输入的模型');return}
    run.cl.models.push({at:Date.now(),text:'截图需要图像输入，'+run.cfg.model+' 切换到 '+next.model});
    run.cfg=next}
  var url=String(B.imageDataUrl(path));
  if(url.indexOf('data:')!==0){skip(url);return}
  msgs.push({role:'user',content:[{type:'text',text:'【系统】这是刚才的截图 '+path},{type:'image_url',image_url:{url:url}}]})}
/* 模型说完成但证据不够时要求补做，每个任务最多两次 */
function clNudge(run,msgs,content){
  if(run.stopped||run.cl.nudges>=2||run.modeCfg.repairRounds<1||packBlocked(run))return false;
  var gaps=clGaps(run.cl,clLimits(run));
  if(!gaps.length)return false;
  run.cl.nudges++;
  msgs.push({role:'assistant',content:content});
  msgs.push({role:'user',content:'【验收检查】按工具记录，任务还缺：\n- '+gaps.join('\n- ')+
    '\n请补做；确实无法完成的，说明原因，不要写“已完成”。'});
  run.toolLog.push('- 验收检查要求补做：'+gaps.join('；'));
  return true}
/* 任务结束（含暂停和停止）时按账本出交付报告 */
function clFinish(run,finalText,disp){
  if(run.discard)return;
  var s=run.cl,ctx={snapId:run.snapId,plan:(ltPlan(run)||{}).steps,review:run.reviewVerdict,resourceSummary:run.resourceSummary};
  var result=clResult(s,clStages(s,ctx)),open=clOpenFailures(s);
  run.clResult=result;run.clStages=clStages(s,ctx);
  var report=aiRedact(clReport(s,ctx));run.clReportText=report;run.clFinalText=finalText;
  run.clFailed=open.length?'验收未通过：'+open.map(function(c){return CL_CHECK_TEXT[c.kind]+'失败'}).join('、'):'';
  ltNote(run,'update',{report:(report+'\n\n## 模型的最后回复（未经核实）\n'+aiRedact(String(finalText))).slice(0,30000)});
  if(result==='readonly')return;
  if(run.clFailed&&!disp.keep)ltCheckpoint(run,run.msgs,'ended');
  ltNote(run,'update',{current_step:CL_RESULT_TEXT[result]});
  if(result!=='verified'&&/^✅/.test(run.statusEl.textContent))
    run.statusEl.textContent='⚠️ Agent 已答完，'+CL_RESULT_TEXT[result]+'（见交付报告）';
  var el=document.createElement('div');el.className='chat-ai';
  el.innerHTML='<details><summary>交付报告：'+esc(CL_RESULT_TEXT[result])+'</summary><pre style="white-space:pre-wrap">'+
    esc(report)+'</pre></details>';
  $('chatLog').appendChild(el)}
ltBoot();

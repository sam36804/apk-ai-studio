

window.onerror=function(m,src,line){try{if(B&&B.flightLogJs)B.flightLogJs('JSERR',String(m)+' @'+String(src||'')+':'+line)}catch(e){}try{toast('出错：'+String(m).slice(0,120))}catch(e){}};
window.addEventListener('unhandledrejection',function(ev){try{if(B&&B.flightLogJs)B.flightLogJs('JSERR','unhandledrejection '+String(ev.reason&&ev.reason.stack||ev.reason).slice(0,800))}catch(e){}});
function flightRefresh(){try{var el=$('flightStatus');if(el&&B&&B.flightStatus)el.textContent=B.flightStatus()}catch(e){}}
function flightExportUi(){if(!B||!B.flightExport){toast('无桥，无法导出');return}toast('正在导出闪退记录…');setTimeout(function(){try{toast(String(B.flightExport()).slice(0,160))}catch(e){toast('导出失败：'+e)}flightRefresh()},50)}
function flightClearUi(){if(!B||!B.flightClear)return;try{toast(String(B.flightClear()))}catch(e){toast('清空失败：'+e)}flightRefresh()}
function personalPromptText(){try{return B&&B.personalPrompt?String(B.personalPrompt()||''):''}catch(e){return ''}}
var APP_VERSION='10.0.0'; // 版本号单一来源（build.sh 同步由发布流程处理）
var B=window.AndroidBridge||null,apps=[],current=null,report=null,reportForWs='',wsPath='',curDir='',editPath='',returnToChat=false;
var wsGen=0,fileGen=0,mfGen=0,dexGen=0,searchGen=0,arscGen=0,logGen=0,termGen=0;
var manualBusy=0,inFlight={},queueHold=false,queueHoldReason='',projectsCache=[],projectsState='loading',appsState='loading',appsLoadedAt=0;
function isObj(v){return!!v&&typeof v==='object'&&!Array.isArray(v)}
function strOr(v,d){return typeof v==='string'?v:(d||'')}
function lsGet(k){try{return localStorage.getItem(k)}catch(e){return null}}
function lsSet(k,v){try{localStorage.setItem(k,String(v));return true}catch(e){return false}}
function lsDel(k){try{localStorage.removeItem(k)}catch(e){}}
function lsJson(k,fb){try{var v=JSON.parse(lsGet(k)||'null');return v===null||v===undefined?fb:v}catch(e){return fb}}
function validHistory(v){if(!Array.isArray(v))return[];
return v.filter(function(m){return isObj(m)&&(m.role==='user'||m.role==='assistant'||m.role==='system')&&typeof m.content==='string'})
.map(function(m){return {role:m.role,content:m.content}}).slice(-20)}
function utf8Len(t){try{return unescape(encodeURIComponent(String(t))).length}catch(e){return String(t).length}}
function guardOnce(key,fn,label){
if(inFlight[key]){toast((label||'操作')+'进行中，别重复点');return false}
inFlight[key]=true;var r;
try{r=fn()}catch(e){delete inFlight[key];throw e}
if(r&&typeof r.then==='function'){
var done=function(){delete inFlight[key]};
r.then(done,done);return r}
delete inFlight[key];return r}
function agentBusyNow(){return typeof agentRun!=='undefined'&&!!agentRun}
function termBusyNow(){return typeof termRunning!=='undefined'&&!!termRunning}
function manualGateReason(action){
if(agentBusyNow())return 'Agent 运行/停止确认中，已拦截'+action+'；先停止并等确认结束';
if(unpackInFlight>0)return '解包中，已拦截'+action+'；等解包落盘完再操作';
if(stopGateBlocked)return '未确认停止：进程树可能仍在运行，已拦截'+action;
if(termBusyNow())return '终端命令运行中，已拦截'+action+'；先停止终端或等它结束';
if(manualBusy>0)return '已有手工修改进行中，已拦截'+action+'；等它完成再操作';
if(typeof editSaving!=='undefined'&&editSaving)return '编辑器保存中，已拦截'+action+'；等保存完成再操作（防保存校验后被并发改动覆盖）';
return ''}
function knownPkg(){return current&&current.pkgTrusted!==false?strOr(current.pkg):''}
function aiConfig(){var s=lsJson('apkstudio_ai',{});
if(!isObj(s))return {baseUrl:'',model:'',key:''};
return {baseUrl:strOr(s.baseUrl).trim(),model:strOr(s.model).trim(),key:(strOr(s.key)||secretGet('ai')).trim()}}
/* API Key 和签名密码存 Android Keystore 加密区，不留在 localStorage */
var _secrets={};
function secretGet(name){
  if(_secrets[name]!==undefined)return _secrets[name];
  if(!B||!B.secretGet)return '';
  var r=String(B.secretGet(name));
  if(r.indexOf('OK:')!==0){setTimeout(function(){toast(r+'，请重新填写')},0);_secrets[name]='';return ''}
  return _secrets[name]=r.slice(3)}
/* 返回 true=已进加密区；false=没有加密桥；写入失败抛错，不退回明文 */
function secretPut(name,value){
  if(!B||!B.secretPut)return false;
  var r=String(B.secretPut(name,value));
  if(r!=='OK')throw new Error(r);
  _secrets[name]=value;return true}
function secretMigrate(){
  if(!B||!B.secretPut)return;
  try{
    var s=lsJson('apkstudio_ai',null);
    if(isObj(s)&&s.key){secretPut('ai',s.key);delete s.key;lsSet('apkstudio_ai',JSON.stringify(s))}
    var ps=lsJson('apkstudio_profiles',null),moved=false;
    if(Array.isArray(ps)){ps.forEach(function(p){
      if(isObj(p)&&p.name&&p.key){secretPut('profile:'+p.name,p.key);delete p.key;moved=true}});
      if(moved)lsSet('apkstudio_profiles',JSON.stringify(ps))}
    ['ksPass','ksKeyPass'].forEach(function(id){var v=lsGet('apkstudio_'+id);
      if(v){secretPut(id,v);lsDel('apkstudio_'+id)}});
  }catch(e){setTimeout(function(){toast('密钥加密迁移失败，仍按原方式保存：'+e.message)},0)}}
secretMigrate();
function aiConfigOk(s){s=s||aiConfig();return!!(s.baseUrl&&s.model&&s.key)}
var CHAT_QUEUE_MAX=50,_queuePersistFailAt=0;
function persistQueue(){
  var ok=lsSet('apkstudio_queue',JSON.stringify(
    {queue:chatQueue.slice(0,CHAT_QUEUE_MAX),insertHead:insertHeadCount}));
  if(!ok&&Date.now()-_queuePersistFailAt>10000){_queuePersistFailAt=Date.now();
    toast('队列保存失败（本机存储不可用/配额不足），重启后排队消息可能丢失')}
  return ok;}
/* 入队单一入口：普通消息 FIFO 队尾；插入项队首优先（明示，非 FIFO）。
 * 上限 50，满了拒绝并明示未入队，绝不静默 slice 丢尾。 */
function enqueueChat(text,opts){
  opts=opts||{};
  if(chatQueue.length>=CHAT_QUEUE_MAX){
    toast('队列已满（上限 '+CHAT_QUEUE_MAX+' 条），这条未入队：先等发送或删除排队项');
    return false;}
  if(opts.head){chatQueue.splice(insertHeadCount,0,text);insertHeadCount++}
  else chatQueue.push(text);
  renderQueue();return true;}
function enqueueChatMany(texts,head){
  var accepted=0;
  (texts||[]).forEach(function(t){if(enqueueChat(t,{head:!!head}))accepted++});
  if(accepted<(texts||[]).length)
    toast('队列上限 '+CHAT_QUEUE_MAX+' 条：'+accepted+' 条已入队，'+
      ((texts||[]).length-accepted)+' 条未入队（未静默丢弃，请手动重发）');
  return accepted;}
function persistPendingTask(t){
if(t)lsSet('apkstudio_pending_task',JSON.stringify(t));else lsDel('apkstudio_pending_task')}
function pendingTask(){var t=lsJson('apkstudio_pending_task',null);
return isObj(t)&&typeof t.text==='string'&&t.text?t:null}
/* ---- v4.4.28 任务断点恢复 ----
 * 旧恢复只重发原题，工具进度全丢、模型从头重做。现每步把对话
 * (不含 system/个人提示词)落盘到 pendingTask.checkpoint：中断/被杀/
 * 重装后重开点「继续任务」，带已完成工具历史续跑。工具结果逐条封顶、
 * 总量封顶防 localStorage 爆配额；配对修复：中断时未回结果的
 * tool_calls 补一条「结果未知」tool 消息，模型须先核查现状再决定
 * 是否重做写操作，绝不盲目重复执行。 */
var CHECKPOINT_MAX_CHARS=160000,CHECKPOINT_TOOL_CAP=4000;
function checkpointCapText(t,cap){t=String(t==null?'':t);
  return t.length>cap?t.slice(0,cap)+'\n…(断点存档截断，原长 '+t.length+' 字)':t}
function sanitizeCheckpointMsgs(msgs,toolCap){
  toolCap=toolCap||CHECKPOINT_TOOL_CAP;
  var out=[];
  (Array.isArray(msgs)?msgs:[]).forEach(function(m){
    if(!isObj(m))return;
    if(m.role==='system')return; /* 系统提示/个人提示词绝不落盘 */
    if(m.role==='user'&&typeof m.content==='string')
      out.push({role:'user',content:checkpointCapText(m.content,20000)});
    else if(m.role==='assistant'){
      var a={role:'assistant',content:checkpointCapText(m.content||'',8000)};
      if(Array.isArray(m.tool_calls)&&m.tool_calls.length)
        a.tool_calls=m.tool_calls.slice(0,20).map(function(c){
          return {id:String(c&&c.id||''),type:'function',function:{
            name:String(c&&c.function&&c.function.name||''),
            arguments:checkpointCapText(c&&c.function&&c.function.arguments||'{}',4000)}}})
          .filter(function(c){return c.id&&c.function.name});
      out.push(a);}
    else if(m.role==='tool'&&m.tool_call_id)
      out.push({role:'tool',tool_call_id:String(m.tool_call_id),
        content:checkpointCapText(m.content||'',toolCap)});
  });
  /* 总量封顶：保留首条 user(原任务)+最近消息，中间丢弃并留标记。
   * 长度预计算一次逐条扣减（旧版每丢一条全量 JSON.stringify，
   * 长任务每步落盘 O(n^2) 卡 UI）。 */
  var lens=out.map(function(m){return JSON.stringify(m).length});
  var total=lens.reduce(function(n,x){return n+x},0);
  if(total>CHECKPOINT_MAX_CHARS&&out.length>4){
    var head=out.slice(0,1),tail=out.slice(1),tailLens=lens.slice(1),dropped=[];
    var tailTotal=total-lens[0];
    while(tail.length>2&&lens[0]+tailTotal>CHECKPOINT_MAX_CHARS){
      tailTotal-=tailLens.shift();dropped.push(tail.shift());}
    out=head.concat([{role:'user',content:'【断点存档说明】中间较早的工具过程因存档上限已省略，'+
      '已完成修改以工作区现状/快照/计划为准，继续前先核查，不要假设未做。\n'+digestMsgs(dropped,16000)}],tail);
  }
  return repairCheckpointPairing(out);
}
function repairCheckpointPairing(msgs){
  var out=[],pending={};
  (msgs||[]).forEach(function(m){
    if(m.role==='tool'){
      if(pending[m.tool_call_id]){delete pending[m.tool_call_id];out.push(m)}
      return; /* 孤儿 tool 结果丢弃，防接口整单拒绝 */
    }
    /* 新消息前仍有未回结果的 tool_calls：补未知结果 */
    Object.keys(pending).forEach(function(id){
      out.push({role:'tool',tool_call_id:id,content:'ERROR: 上次任务在此工具执行期间中断，'+
        '结果未知、可能已部分执行。继续前先核查工作区/目标现状确认是否已生效，'+
        '不要直接重复写操作。'});delete pending[id];});
    out.push(m);
    if(m.role==='assistant'&&Array.isArray(m.tool_calls))
      m.tool_calls.forEach(function(c){pending[c.id]=1});
  });
  Object.keys(pending).forEach(function(id){
    out.push({role:'tool',tool_call_id:id,content:'ERROR: 上次任务在此工具执行期间中断，'+
      '结果未知、可能已部分执行。继续前先核查工作区/目标现状确认是否已生效，'+
      '不要直接重复写操作。'});});
  return out;
}
function validCheckpoint(t){
  if(!isObj(t)||!isObj(t.checkpoint))return null;
  var c=t.checkpoint;
  if(!Array.isArray(c.msgs)||!c.msgs.length)return null;
  if((+c.schemaVersion||1)>3)return null; /* 10.0.0 未来 schema 不猜 */
  return {schemaVersion:+c.schemaVersion||1,step:Math.max(0,+c.step||0),phase:String(c.phase||''),
    snapId:String(c.snapId||t.snapId||''),
    toolLog:Array.isArray(c.toolLog)?c.toolLog.filter(function(x){
      return typeof x==='string'}).slice(-100):[],
    msgs:sanitizeCheckpointMsgs(c.msgs),updatedAt:+c.updatedAt||0};
}
function persistCheckpoint(run,msgs,phase){
  ltCheckpoint(run,msgs,phase||run.phase||'');
  try{
    var pt=pendingTask();
    if(!pt||pt.kind!=='agent'||pt.text!==run.text)return false;
    pt.checkpoint={schemaVersion:3,checkpointVersion:3,taskId:run.taskId||pt.taskId||'',
      currentStepId:(typeof v916StepId==='function')?v916StepId(run.taskId||pt.taskId,run.step):'',
      runningOperationId:run.currentOperationId||'',snapshotId:run.snapId||pt.snapId||'',
      retryCount:run.emptyRetries||0,createdAt:Date.now(),
      goal:String(run.text||'').slice(0,1000),workspace:(typeof wsPath!=='undefined')?wsPath:'',
      summary:(typeof v9017StructuredSummary==='function')?v9017StructuredSummary(run,msgs):null,
      step:run.step||0,phase:phase||run.phase||'',
      detail:String(run.phaseDetail||'').slice(0,200),
      snapId:run.snapId||pt.snapId||'',
      toolLog:(run.toolLog||[]).slice(-100),
      msgs:sanitizeCheckpointMsgs(msgs),cl:run.cl,updatedAt:Date.now()};
    pt.lastEvent={at:Date.now(),phase:phase||run.phase||'',
      step:run.step||0,detail:String(run.phaseDetail||'').slice(0,200)};
    if(lsSet('apkstudio_pending_task',JSON.stringify(pt)))return true;
    /* 配额不足降级：工具结果压到 800 字重试，仍失败明示一次 */
    pt.checkpoint.msgs=sanitizeCheckpointMsgs(msgs,800);
    if(lsSet('apkstudio_pending_task',JSON.stringify(pt)))return true;
    if(!run._ckptFailToasted){run._ckptFailToasted=true;
      toast('断点保存失败（本机存储不足），中断后可能只能重发原题')}
    return false;
  }catch(e){return false}
}
/* v4.4.29 任务链中断记录：进程没死、任务链自己断（模型空回复/
 * 请求失败/闸门久等/Planner 中断）此前 finish 一律清 pending，
 * 断点跟着没、检测页只剩旧的重装退出记录误导归因。现每次阶段
 * 变化落 lastEvent+飞行记录；失败/停止/截断保留断点可继续，
 * 只有正常答完才清。 */
function recordTaskEvent(run,phase,detail){
  try{
    run.phase=phase||run.phase;if(detail!=null)run.phaseDetail=String(detail);
    var pt=pendingTask();
    if(pt&&pt.kind==='agent'&&pt.text===run.text){
      pt.lastEvent={at:Date.now(),phase:run.phase||'',step:run.step||0,
        detail:String(run.phaseDetail||'').slice(0,200)};
      persistPendingTask(pt);}
    if(B&&B.flightLogJs)B.flightLogJs('TASK','step='+(run.step||0)+
      ' phase='+(run.phase||'')+' '+String(run.phaseDetail||'').slice(0,160));
  }catch(e){}}
function agentEndDisposition(finalText,run){
  run=run||{};
  if(run.cancelRequested)return {keep:false,reason:'用户取消任务'};
  if(run.discard)return {keep:false,reason:'用户清空对话'};
  if(run.unconfirmedStop)return {keep:true,reason:'未确认停止（进程树可能仍在运行）'};
  if(run.aborted)return {keep:true,reason:'快照创建失败中止'};
  if(run.stopped)return {keep:true,reason:'用户停止'};
  if(run.truncated)return {keep:true,reason:'回复被长度截断，任务可能未完成'};
  var t=String(finalText==null?'':finalText);
  if(!t.trim())return {keep:true,reason:'模型空回复，任务未完成'};
  if(t.charAt(0)==='(')return {keep:true,reason:t.slice(1,160)};
  return {keep:false,reason:'正常完成'};}
function taskTimeText(ts){var n=+ts||0;
  return n>0?new Date(n).toLocaleString():'时间未记录'}
// 项目记忆与任务计划：按工作区路径隔离，保存在本机 localStorage。
/* 长路径存储键单一口径：所有读写都走 projectStoreKeyFor/Get/Set。
 * 旧版 projectStoreKey 直接截断 500 字、For 带弱哈希，长路径下读写/迁移
 * 用不同键会串区/丢数据。现统一：<=500 全文键；>500 前缀+双 FNV 64 位
 * 哈希+全长，不同长路径不再靠 32 位 djb 碰撞区分。旧哈希键（带路径
 * 哈希、可分辨归属）只在读时兜底迁移到新键，写成功后删旧键；旧截断键
 * （前 500 字）多个长路径共享、值里无归属标记，无法分辨是谁的——绝不
 * 迁移/删除，宁可留在旧键不认领，也不能串区给错工作区或被别区写删。 */
/* ---- v4.4.28 任务检测页：中断任务找日志/看原因/导出 ---- */
function taskHistory(){var h=lsJson('apkstudio_task_history',[]);
  return Array.isArray(h)?h.filter(isObj).slice(0,20):[]}
function archiveInterruptedTask(t){
  if(!t||!t.text)return;
  var ck=validCheckpoint(t),h=taskHistory();
  var key=String(t.startedAt||'')+'|'+t.text.slice(0,80);
  h=h.filter(function(x){return x.key!==key});
  h.unshift({key:key,text:t.text.slice(0,500),startedAt:+t.startedAt||0,
    wsPath:t.wsPath||'',snapId:t.snapId||'',workMode:t.workMode||'',
    step:ck?ck.step:0,toolLog:ck?ck.toolLog.slice(-30):[],
    archivedAt:Date.now()});
  lsSet('apkstudio_task_history',JSON.stringify(h.slice(0,20)));}
function diagnoseSummaryText(){
  var t=pendingTask(),ck=t?validCheckpoint(t):null,lines=[];
  lines.push('当前中断任务: '+(t?t.text:'(无)'));
  var running=(typeof agentRun!=='undefined'&&agentRun&&t&&agentRun.text===t.text);
  lines.push('状态: '+(running?'运行中（未中断）':(t?'已中断/待继续':'无任务')));
  if(t&&t.endReason)lines.push('结束原因: '+t.endReason+'（'+taskTimeText(t.endedAt)+'）');
  if(t&&t.lastEvent)lines.push('最后事件: '+taskTimeText(t.lastEvent.at)+
    ' 第'+(t.lastEvent.step||0)+'步 阶段 '+(t.lastEvent.phase||'')+
    ' '+(t.lastEvent.detail||''));
  if(t){lines.push('开始时间: '+taskTimeText(t.startedAt));
    lines.push('工作区: '+(t.wsPath||'')+' 快照: '+(t.snapId||'无')+
      ' 模式: '+(t.workMode||''));}
  if(ck){lines.push('断点: 第 '+ck.step+' 步, 阶段 '+(ck.phase||'')+
      ', 工具记录 '+ck.toolLog.length+' 条, 更新 '+
      taskTimeText(ck.updatedAt));
    lines.push('工具过程:\n'+ck.toolLog.join('\n'));}
  lines.push('最近模型请求:\n'+(aiLogText(40)||'(无)'));
  var h=taskHistory();
  if(h.length)lines.push('历史中断 '+h.length+' 条:\n'+h.map(function(x){
    return '- '+taskTimeText(x.startedAt||x.archivedAt)+
      ' 第'+(x.step||0)+'步 '+String(x.text||'').slice(0,120)}).join('\n'));
  return lines.join('\n');}
function renderDiagnose(){
  var el=$('diagnoseOut');if(!el)return;
  var t=pendingTask(),ck=t?validCheckpoint(t):null,h=taskHistory();
  var running=(typeof agentRun!=='undefined'&&agentRun&&t&&agentRun.text===t.text);
  if(t)h=h.filter(function(x){return x.key!==
    String(t.startedAt||'')+'|'+t.text.slice(0,80)});
  var html='';
  if(t){
    var ev=t.lastEvent||null;
    html+='<div class="label">'+(running?'▶ 当前任务运行中（未中断）'
      :'⚠️ 当前中断任务（待继续）')+'</div><div class="small">'+
      esc(t.text.slice(0,500))+'<br>开始 '+
      esc(taskTimeText(t.startedAt))+
      ' · 工作区 '+esc(t.wsPath||'未记录')+
      (t.snapId?' · 快照 '+esc(t.snapId):'')+
      (running?'<br>正在：第 '+(agentRun.step||0)+' 步 · 阶段 '+
        esc(agentRun.phase||'')+' '+esc(agentRun.phaseDetail||'')+
        '（任务还在跑，不是中断；回对话页看进度）':'')+
      (!running&&t.endReason?'<br>结束原因：'+esc(t.endReason)+
        '（'+esc(taskTimeText(t.endedAt))+'）':'')+
      (!running&&!t.endReason&&ev?'<br>无正常结束记录，最后心跳 '+
        esc(taskTimeText(ev.at))+' 第'+(ev.step||0)+'步 阶段 '+
        esc(ev.phase||'')+' '+esc(ev.detail||'')+
        '——进程/页面在此之后中断（系统退出记录若更早，不是本次原因）':'')+
      (ck?'<br>断点：第 '+ck.step+' 步 · 工具记录 '+ck.toolLog.length+
        ' 条'+(running?'':' · 点「继续任务」接上进度不从头')
        :'<br>无断点存档（旧版任务），只能重发原题')+
      '</div>';
    if(ck&&ck.toolLog.length)
      html+='<pre style="white-space:pre-wrap">'+esc(ck.toolLog.join('\n'))+'</pre>';
  }else html+='<div class="small">当前无中断任务。</div>';
  html+='<div class="label" style="margin-top:10px">系统退出原因 / 闪退记录</div>'+
    '<div class="small" style="white-space:pre-wrap">'+
    esc((B&&B.flightStatus)?String(B.flightStatus()):'无桥，无法读取')+'</div>';
  if(h.length){
    html+='<div class="label" style="margin-top:10px">历史中断（'+h.length+'）</div>'+
      h.map(function(x){return '<div class="small">· '+
        esc(taskTimeText(x.startedAt||x.archivedAt))+' 第'+
        (x.step||0)+'步 '+esc(String(x.text||'').slice(0,160))+'</div>'}).join('');
  }
  el.innerHTML=html;
  var cb=$('diagnoseContinueBtn');if(cb)cb.style.display=(t&&!running)?'':'none';
  var db=$('diagnoseDiscardBtn');if(db)db.style.display=(t&&!running)?'':'none';}
function diagnoseExportUi(){
  if(!B||!B.diagnoseExport){toast('无桥，无法导出');return}
  toast('正在导出任务检测记录…');
  setTimeout(function(){try{
    toast(String(B.diagnoseExport(diagnoseSummaryText())).slice(0,160));
  }catch(e){toast('导出失败：'+e)}renderDiagnose()},50);}
function diagnoseContinue(){switchPage('chat');
  if(typeof resumePendingTask==='function')resumePendingTask();}
function diagnoseDiscard(){var t=pendingTask();
  if(t)archiveInterruptedTask(t);
  if(typeof discardPendingTask==='function')discardPendingTask();
  renderDiagnose();}
function projectStoreHash(enc){
  var h1=0x811c9dc5,h2=0x01000193^0x9e3779b9;
  for(var i=0;i<enc.length;i++){var c=enc.charCodeAt(i);
    h1^=c;h1=(h1*0x01000193)>>>0;
    h2^=(c+((h2<<5)>>>0));h2=(h2*0x85ebca6b)>>>0;h2^=h2>>>13}
  function hex(h){var x=h.toString(16);while(x.length<8)x='0'+x;return x}
  return hex(h1)+hex(h2);}
function projectStoreKeyFor(kind,path){var enc=encodeURIComponent(String(path||'__no_workspace__'));
  if(enc.length<=500)return 'apkstudio_'+kind+'_'+enc;
  return 'apkstudio_'+kind+'_'+enc.slice(0,460)+'_h'+projectStoreHash(enc)+'_'+enc.length}
function projectStoreLegacyKeys(kind,path){
  var enc=encodeURIComponent(String(path||'__no_workspace__'));
  if(enc.length<=500)return [];
  var h=5381;for(var i=0;i<enc.length;i++)h=((h<<5)+h+enc.charCodeAt(i))>>>0;
  var keys=['apkstudio_'+kind+'_'+enc.slice(0,480)+'_h'+h.toString(36)];
  var cur=projectStoreKeyFor(kind,path);
  return keys.filter(function(k,i){return k!==cur&&keys.indexOf(k)===i});}
function projectStoreKey(kind){return projectStoreKeyFor(kind,wsPath)}
function projectStoreGet(kind,path){
  var p=(path===undefined?wsPath:path),v=lsGet(projectStoreKeyFor(kind,p));
  if(v!==null&&v!==undefined)return v;
  var legacy=projectStoreLegacyKeys(kind,p);
  for(var i=0;i<legacy.length;i++){var lv=lsGet(legacy[i]);
    if(lv!==null&&lv!==undefined){
      if(lsSet(projectStoreKeyFor(kind,p),lv))lsDel(legacy[i]);
      return lv;}}
  return null;}
function projectStoreSet(kind,value,path){
  var p=(path===undefined?wsPath:path);
  if(!lsSet(projectStoreKeyFor(kind,p),value))return false;
  projectStoreLegacyKeys(kind,p).forEach(function(k){lsDel(k)});
  return true;}
function projectStoreJson(kind,fb,path){
  try{var v=JSON.parse(projectStoreGet(kind,path)||'null');
    return v===null||v===undefined?fb:v}catch(e){return fb}}
function projectStoreDel(kind,path){
  lsDel(projectStoreKeyFor(kind,path));
  projectStoreLegacyKeys(kind,path).forEach(function(k){lsDel(k)});}
function projectMemory(){var v=projectStoreGet('project_memory');return typeof v==='string'?v:''}
var PROJECT_STORE_KINDS=['project_memory','task_plan','task_plan_v35','build_history_note','multi_agent'];
function migrateProjectStore(oldPath,newPath){
  if(!oldPath||!newPath||oldPath===newPath)return true;var ok=true;
  PROJECT_STORE_KINDS.forEach(function(kind){
    var v=projectStoreGet(kind,oldPath);
    if(v===null||v===undefined)return;
    if(projectStoreSet(kind,v,newPath))projectStoreDel(kind,oldPath);
    else ok=false;});
  return ok;}
function clearProjectStore(path){
  PROJECT_STORE_KINDS.forEach(function(kind){projectStoreDel(kind,path)});}
function saveProjectMemory(){
  var el=$('projectMemoryInput');if(!el)return false;
  if(!wsPath){toast('先打开工作区再保存项目记忆');return false}
  var value=String(el.value||'').slice(0,8000);
  if(_memLoaded&&_memLoaded.ws===wsPath&&projectMemory()!==_memLoaded.text&&
    !confirm('项目记忆在你编辑期间已被 AI 更新，保存会覆盖 AI 写入的内容，确定覆盖？'))return false;
  if(!value.trim()&&projectMemory()&&!confirm('记忆内容为空，确定清空当前工作区的项目记忆？'))return false;
  if(!projectStoreSet('project_memory',value)){toast('项目记忆保存失败：本机存储空间可能不足');return false}
  el.value=value;_memLoaded={ws:wsPath,text:value};delete _memDrafts[wsPath];
  toast('项目记忆已保存（仅本机、当前工作区）');return true;
}
/* 未保存草稿不被后台刷新/切工作区冲掉：同工作区保留输入框，切走时按
 * 工作区暂存，切回还原。 */
var _memLoaded=null,_memDrafts=Object.create(null);
function loadProjectMemoryUi(){
  var el=$('projectMemoryInput');if(!el)return;
  var dirty=_memLoaded&&el.value!==_memLoaded.text;
  if(dirty&&_memLoaded.ws===wsPath)return;
  if(dirty)_memDrafts[_memLoaded.ws]=el.value;
  var saved=projectMemory();_memLoaded={ws:wsPath,text:saved};
  el.value=_memDrafts[wsPath]===undefined?saved:_memDrafts[wsPath];
}
function projectPlan(){var p=projectStoreJson('task_plan',[]);
  if(!Array.isArray(p))return [];return p.filter(function(x){return isObj(x)&&typeof x.text==='string'}).slice(0,100)}
function saveProjectPlan(p){return projectStoreSet('task_plan',JSON.stringify(p.slice(0,100)))}
function renderProjectPlan(){
  var host=$('todoList');if(!host)return;var items=projectPlan();host.innerHTML='';
  if(!items.length)return;
  var head=document.createElement('div');head.className='small';head.style.cssText='padding:6px 12px;font-weight:700';
  head.textContent='Agent 任务计划 · '+items.filter(function(x){return x.done}).length+'/'+items.length+' 已完成';host.appendChild(head);
  items.forEach(function(item,i){var row=document.createElement('label');row.className='queue-item';row.style.cssText='margin:4px 12px;align-items:flex-start';
    var cb=document.createElement('input');cb.type='checkbox';cb.checked=!!item.done;cb.style.cssText='width:auto;margin:2px 0;flex:none';
    var tx=document.createElement('span');tx.textContent=item.text;tx.style.flex='1';if(item.done)tx.style.textDecoration='line-through';
    cb.onchange=function(){var latest=projectPlan();if(!latest[i])return;latest[i].done=cb.checked;if(!saveProjectPlan(latest)){toast('计划保存失败：本机存储空间可能不足')}renderProjectPlan()};
    row.appendChild(cb);row.appendChild(tx);host.appendChild(row);
  });
}
function setProjectPlan(items){
  var old=projectPlan(),next=(Array.isArray(items)?items:[]).slice(0,100).map(function(x,i){
    var t=String(x==null?'':x).trim().slice(0,500);var prior=old.find(function(o){return o.text===t});
    return {text:t,done:!!(prior&&prior.done)};
  }).filter(function(x){return !!x.text});
  if(!saveProjectPlan(next))return false;renderProjectPlan();return true;
}
function memorySecretLike(t){return /(sk-[A-Za-z0-9_-]{16,}|AKIA[0-9A-Z]{16}|-----BEGIN [A-Z ]*PRIVATE KEY-----|(?:api[_-]?key|password|passwd|secret|token)\s*[:=]\s*\S{8,})/i.test(String(t||''))}
/* 项目记忆写入计划（纯函数）：空写/无工作区/疑似密钥/超限一律拒绝并明示，
 * append 超限不截掉新内容假报保存，replace 超限不静默截断。 */
function projectMemoryWritePlan(oldValue,content,mode,hasWorkspace){
  var memIn=String(content==null?'':content);
  if(!memIn.trim())return {error:'project_memory_write 内容为空，已拒绝（原记忆未改动）'};
  if(!hasWorkspace)return {error:'当前未打开工作区，项目记忆无处可存，已拒绝写入（未假报已保存）'};
  if(memorySecretLike(memIn))return {error:'project_memory_write 疑似含密钥/口令，已拒绝写入项目记忆'};
  var m=(mode==='append')?'append':'replace';
  var old=String(oldValue||'');
  var value=(m==='append'&&old)?(old.replace(/\s+$/,'')+'\n'+memIn):memIn;
  if(value.length>8000)return {error:'项目记忆'+(m==='append'?'追加后':'')+'共 '+value.length+
    ' 字，超过 8000 字上限，已拒绝未写入（不截断新内容冒充保存；请精简后用 mode=replace 整段更新）'};
  return {value:value,mode:m};
}
/* ---- v3.8 合并：双工作模式（任务级开关）----
 * pack 改包 / inject 插件注入。与自动/协作/专家三模式正交：三模式管自主程度，
 * 本开关管任务路线。选择持久化；sendAgent 启动时把模式快照进 run.workMode，
 * 运行中切换只影响下一个任务，不中途解锁当前任务的拦截。 */
var WORK_MODE_KEY='apkstudio_work_mode';
var workModeOverride=null; /* 本会话已选模式：持久化失败时仍按所选执行，
 * 不能嘴上切 inject、实际 workMode() 读旧存档仍 pack（恢复任务同理） */
function workMode(){if(workModeOverride)return workModeOverride;
  return lsGet(WORK_MODE_KEY)==='inject'?'inject':'pack'}
function isInjectMode(mode){return (mode||workMode())==='inject'}
function setWorkMode(m,quiet){
  m=(m==='inject')?'inject':'pack';
  workModeOverride=m;
  var persisted=lsSet(WORK_MODE_KEY,m);
  renderWorkMode();
  if(!quiet){
    if(!persisted)toast('工作模式本会话已切换但未持久化（本机存储不可用），重启后可能恢复改包模式');
    else if(typeof agentRun!=='undefined'&&agentRun&&agentRun.workMode&&agentRun.workMode!==m)
      toast('已保存为下一个任务的模式；当前任务仍按'+(agentRun.workMode==='inject'?'插件注入':'改包')+
        '模式执行，拦截不中途解锁');
    else toast(m==='inject'
      ?'已切到插件注入模式：不改 APK 包，靠 LSPosed 挂载插件注入目标'
      :'已切到改包模式：修改 APK 后打包重新安装');
  }
  return m;
}
function renderWorkMode(){
  var inject=isInjectMode();
  var a=$('wmPack'),b=$('wmInject'),d=$('wmDesc'),q=$('wmInjectQuick');
  if(a){a.classList.toggle('on',!inject);a.setAttribute('aria-pressed',String(!inject))}
  if(b){b.classList.toggle('on',inject);b.setAttribute('aria-pressed',String(inject))}
  if(d){
    var txt=inject
      ?'插件注入模式（下个 Agent 任务生效）：不修改、不重打包目标 APK。工坊在 LSPosed 里启用并勾选目标作用域，插件注入目标进程工作；改插件后强停重启目标生效。Agent 的改包/写文件/打包/安装工具与 shell 写文件、pm install 等命令会被拦截并明示。'
      :'改包模式（下个 Agent 任务生效）：修改工作区里的 APK 内容，打包签名后重新安装到手机。';
    if(typeof agentRun!=='undefined'&&agentRun&&agentRun.workMode&&agentRun.workMode!==workMode())
      txt+=' 当前运行中任务仍按'+(agentRun.workMode==='inject'?'插件注入':'改包')+'模式执行。';
    d.textContent=txt;
  }
  if(q)q.style.display=inject?'block':'none';
  var inp=$('chatInput');
  if(inp)inp.placeholder=inject
    ?'描述要注入的效果，AI 生成插件配置（不改包）…'
    :'问 Agent，或下达改包任务…';
}
/* v4.0 工具单一规格：[name,category,readOnly,timeoutSec,confirm,injectBlocked,group]（v5.2.0 加 group 分组列）
 * 前端注册/只读/确认/注入拦截都从这里派生；Java ToolSpecs 同表，测试校验一致。
 * run_command: 写命令默认 sandbox=true 走桥 runShellSandboxed 隔离副本+commit，只读命令默认直跑不整区拷贝，
 * sandbox=false 显式直跑 runShellTimeout；规格行本身不变（仍 shell/写/确认）。 */
var TOOL_SPECS={};
[["todo_write", "agent", 0, 60, 0, 0, "agent"],
["project_memory_read", "agent", 1, 60, 0, 0, "agent"],
["project_memory_write", "agent", 0, 60, 0, 0, "agent"],
["list_dir", "apk", 1, 60, 0, 0, "files"],
["read_file", "apk", 1, 60, 0, 0, "files"],
["search_workspace", "apk", 1, 120, 0, 0, "analysis"],
["dex_search", "apk", 1, 120, 0, 0, "decompile"],
["unified_search", "apk", 1, 300, 0, 0, "decompile"],
["write_file", "apk", 0, 60, 1, 1, "files"],
["replace_text", "apk", 0, 60, 1, 1, "files"],
["apply_edits", "apk", 0, 120, 1, 1, "files"],
["run_command", "shell", 0, 60, 1, 0, "terminal"],
["grab_logcat", "android", 1, 60, 0, 0, "device"],
["analyze", "apk", 1, 300, 0, 0, "analysis"],
["pack_apk", "apk", 0, 600, 1, 1, "patch"],
["copy_file", "apk", 0, 120, 1, 1, "files"],
["move_file", "apk", 0, 120, 1, 1, "files"],
["delete_file", "apk", 0, 120, 1, 1, "files"],
["manifest_info", "apk", 1, 60, 0, 0, "analysis"],
["manifest_edit", "apk", 0, 120, 1, 1, "patch"],
["dex_replace_string", "apk", 0, 300, 1, 1, "patch"],
["arsc_strings", "apk", 1, 120, 0, 0, "analysis"],
["arsc_replace_string", "apk", 0, 120, 1, 1, "patch"],
["read_hex", "apk", 1, 60, 0, 0, "files"],
["install_apk", "android", 0, 600, 1, 1, "device"],
["launch_app", "android", 0, 120, 0, 0, "device"],
["force_stop", "android", 0, 60, 1, 0, "device"],
["merge_splits", "apk", 0, 300, 1, 1, "patch"],
["task_plan", "agent", 0, 60, 0, 0, "agent"],
["task_step", "agent", 0, 60, 0, 0, "agent"],
["dex_index", "apk", 1, 300, 0, 0, "analysis"],
["dex_xref", "apk", 1, 300, 0, 0, "decompile"],
["method_detail", "apk", 1, 300, 0, 0, "decompile"],
["compare_apk", "apk", 1, 300, 0, 0, "analysis"],
["apk_deep_analysis", "apk", 1, 300, 0, 0, "analysis"],
["modify_acceptance", "apk", 1, 60, 0, 0, "patch"],
["workspace_stats", "project", 1, 120, 0, 0, "analysis"],
["build_history", "project", 1, 60, 0, 0, "analysis"],
["screenshot", "android", 0, 60, 0, 1, "device"],
["test_script", "android", 0, 600, 0, 1, "device"],
["crash_analyze", "android", 1, 60, 0, 0, "analysis"],
["resource_lookup", "apk", 1, 120, 0, 0, "analysis"],
["validate_changes", "apk", 1, 300, 0, 0, "analysis"],
["ai_memory_rebuild", "agent", 0, 300, 0, 1, "agent"],
["lsposed_plugin_list", "plugin", 1, 60, 0, 0, "plugin"],
["lsposed_plugin_save", "plugin", 0, 60, 1, 0, "plugin"],
["lsposed_probe_log", "plugin", 1, 60, 0, 0, "plugin"],
["recorder_import", "plugin", 0, 60, 1, 0, "plugin"],
["smali_export", "apk", 1, 300, 0, 0, "decompile"],
["smali_validate", "apk", 1, 60, 0, 0, "decompile"],
["smali_patch_method", "apk", 0, 300, 1, 1, "patch"],
["arsc_entries", "apk", 1, 120, 0, 0, "analysis"],
["arsc_entry_edit", "apk", 0, 300, 1, 1, "patch"],
["arsc_replace_any_length", "apk", 0, 300, 1, 1, "patch"],
["arsc_consistency", "apk", 1, 120, 0, 0, "analysis"],
["jadx_decompile", "apk", 1, 300, 0, 0, "decompile"],
["dexkit_query", "apk", 1, 300, 0, 0, "decompile"],
["ask_user", "agent", 0, 1800, 0, 0, "agent"],
["capture_stats", "capture", 1, 60, 0, 0, "capture"],
["capture_search", "capture", 1, 60, 0, 0, "capture"],
["capture_get", "capture", 1, 60, 0, 0, "capture"],
["capture_report", "capture", 1, 60, 0, 0, "capture"],["hook_lifecycle", "plugin", 1, 60, 0, 0, "plugin"],["workbench_report", "project", 1, 120, 0, 0, "agent"],["final_acceptance", "project", 1, 120, 0, 0, "agent"],["task_state", "agent", 0, 60, 0, 0, "agent"],["heavy_isolation", "project", 0, 120, 0, 0, "agent"],["smali_editor", "apk", 0, 300, 1, 1, "patch"],["plugin_template", "plugin", 0, 60, 1, 0, "plugin"],["hook_debug", "plugin", 1, 60, 0, 0, "plugin"]].forEach(function(a){TOOL_SPECS[a[0]]={name:a[0],category:a[1],readOnly:!!a[2],timeoutSec:a[3],confirm:!!a[4],injectBlocked:!!a[5],group:a[6]}});
function toolSpec(name){return TOOL_SPECS[name]||null}
/* ---- v5.2.0 AI 工具分组：组定义单一来源，组内工具从 TOOL_SPECS
 * group 列派生（network 组只管 MCP 工具、无内置工具）。
 * 全部组默认开（新分析工具 jadx/dexkit 所在 decompile 组同样默认
 * 开），只有用户在设置页手动关掉才不下发模型；存档只记关掉的组，
 * 未知组名/坏存档一律按默认开，不把常用工具静默关掉。 ---- */
var TOOL_GROUPS=[
 {id:'agent',label:'计划与协作',desc:'计划/todo/项目记忆/ask_user 提问卡'},
 {id:'files',label:'文件',desc:'列目录/读文件/写文件/精确补丁/复制移动删除'},
 {id:'analysis',label:'分析',desc:'分析报告/Manifest/arsc 浏览/校验/对比/统计'},
 {id:'decompile',label:'反编译定位',desc:'jadx 反编译/DexKit 混淆定位/dex 搜索/xref/smali 导出'},
 {id:'patch',label:'改包',desc:'Manifest/dex/arsc/smali 修改、打包、split 合并'},
 {id:'terminal',label:'终端沙箱',desc:'run_command shell/root（写命令走沙箱副本）'},
 {id:'device',label:'设备',desc:'安装/启动/强停/截屏/测试脚本/logcat'},
 {id:'plugin',label:'插件录制',desc:'LSPosed 插件配置/注入日志/悬浮窗录制导入'},
 {id:'capture',label:'抓包查询',desc:'capture_stats/search/get 只读查当前抓包文件（摘要外按需取条目）'},
 {id:'network',label:'联网 MCP',desc:'MCP 服务器工具（关掉后 MCP 工具不下发）'}];
function toolGroupDef(id){for(var i=0;i<TOOL_GROUPS.length;i++)
  if(TOOL_GROUPS[i].id===id)return TOOL_GROUPS[i];return null}
function toolsInGroup(id){return Object.keys(TOOL_SPECS)
  .filter(function(n){return TOOL_SPECS[n].group===id})}
function toolGroupState(){ /* 只认显式 false=关，其余全开 */
  var v=lsJson('apkstudio_tool_groups',null),out={};
  TOOL_GROUPS.forEach(function(g){out[g.id]=!(isObj(v)&&v[g.id]===false)});
  return out}
function toolGroupOn(id){return toolGroupState()[id]!==false}
function setToolGroup(id,on){
  if(!toolGroupDef(id))return false;
  var st=toolGroupState();st[id]=!!on;
  var off={};Object.keys(st).forEach(function(k){if(!st[k])off[k]=false});
  return lsSet('apkstudio_tool_groups',JSON.stringify(off));}
function toolGroupOf(name){name=String(name||'');
  if(name.indexOf('mcp__')===0)return 'network';
  var sp=TOOL_SPECS[name];return sp?sp.group:''}
/* 关组拦截原因（空=放行）。计划模式下 agent 组强制可用：计划工具
 * 被关掉会让计划模式无计划可建、写操作全被拦死锁，须明示而非
 * 静默；设置页与系统提示词同步说明。未知工具不在此拦（由执行层
 * 报未知工具）。 */
function toolGroupBlockReason(name,run){
  var g=toolGroupOf(name);if(!g||toolGroupOn(g))return '';
  if(g==='agent'&&run&&run.planMode)return '';
  var def=toolGroupDef(g);
  return '工具 '+name+' 所在的「'+(def?def.label:g)+'」组已被用户在设置页关闭，'+
    '未下发/未执行。不要假装已执行；需要时请用户到「我的→AI 工具分组」打开该组，'+
    '或改用其他已开启组的工具。';}
function filterToolsForGroups(tools,run){
  return (tools||[]).filter(function(t){
    return t&&t.function&&!toolGroupBlockReason(t.function.name,run)});}
function disabledToolGroupsText(){
  var st=toolGroupState();
  return TOOL_GROUPS.filter(function(g){return !st[g.id]})
    .map(function(g){return g.label}).join('、');}
/* ---- v5.2.0 计划模式开关（普通/计划，默认普通=原行为）。
 * 开启后 sendAgent 把 planMode 快照进 run：先 task_plan 建结构化
 * 计划（todo_write 兜底）才放行写操作，只读探索与 ask_user 不拦；
 * 断点恢复已有进度不重拦。运行中切换只影响下一个任务。 ---- */
function planModeOn(){return lsGet('apkstudio_plan_mode')==='1'}
function planGateBlockReason(name,run){
  if(!run||!run.planMode||run._planReady)return '';
  if(name==='task_plan'||name==='todo_write'||name==='ask_user'||
     name==='task_step'||name==='task_state')return '';
  var sp=TOOL_SPECS[name];
  if(sp&&sp.readOnly)return ''; /* 只读探索先行，计划后执行写 */
  return '计划模式：尚未建立结构化计划，写工具 '+name+' 未执行。'+
    '先用 task_plan 建计划（步骤含依赖/验证），计划卡会显示给用户，'+
    '再逐步执行并用 task_step 更新状态（done 带 output 证据）；'+
    '需要用户拍板用 ask_user。只读工具不受此拦。';}
/* ---- 迭代8 提示词版本门 ----
 * 系统提示词带 APP_VERSION + 能力清单版本。能力版本 = 手工 CAPABILITY_VERSION
 * + TOOL_SPECS 全表（名/类别/只读/确认/注入拦截）的 FNV 哈希：工具表一变
 * 哈希自动变，旧会话存的版本与当前不一致即判定过期，不靠人记。
 * 会话/autosave 存 promptVersion 对象；系统提示词本身每轮重建（不存历史），
 * 所谓刷新 = 下一条消息起用新版提示词 + 更新存档戳，历史原文保留不动。 */
var CAPABILITY_VERSION='cap-48'; // cap-38: v8.0 证据账本+有界自动修复+测试保护+交付报告+按任务类型选模型+截图输入; cap-37: v7.9 apply_edits 多文件事务+apk_deep_analysis staged/locate+heavy_isolation cancel; cap-36: v7.5 MCP总开关(工具箱/MCP页醒目一键开/关,关后立即停轮询不执行+持久化+状态明示,排队请求不执行)+read_hex length真生效(去Java256下限,1..2048校验)+dex_xref存储封顶按需重扫真取回引用(完整取回回存索引)+dexkit/jadx schema核对(未知参数Java侧拒绝); cap-35: v7.4真机MCP实测P1/P2全修(相对路径拼wsPath+list_dir不存在明示,select校正包名生成报告+analyze现场生成,run_command cwd工作区/沙箱副本,captureQuery120s限时+大小上限,dex_xref limit与存储封顶区分,resource_lookup条目表两路,isError exit/failed判定,jadx单dex定位不回退全量+清索引缓存,dexkit分批/dexName,search二进制跳过净化,list_projects大小缓存排除快照,arsc_strings分页,heavy status列表/task_state list,build_history列out产物/project.json自动迁移); cap-34: v7.3 MCP回传确认; cap-33: v7.0继续做满+MCP合并复核(重型执行器扩pack预检压缩未签名产物哈希明示,MCP过期/超限条目不灌seen防挤掉已执行ID重放,seen.add竞态拒绝,停启复用handler池防并发写); cap-32: v6.9 MCP中转站远程接入(手机轮询hub条目信封v2 HMAC鉴权恒开,JS工具分发复用runToolAsync确认开关/写锁,远程工具workshop_status/list_projects/select_workspace/list_apps,设置填地址令牌不回传明文); cap-31: v6.8复核定版(旧gen迟到结果不落盘不毁新产物+产物按gen分文件+pending缺失拒绝旧gen+search流式KMP不整读+dex_index表界校验+gen安全随机)+执行器扩smali导出; cap-30: v6.7复核修复(重型执行器gen防旧结果/超时不写OK/拒绝落盘FAILED/status失败不报OK/产物封顶流式哈希/参数标量校验)+执行器扩search/dex_index; cap-29: v6.6复核修复+重型执行器接入(见README); cap-28: v6.5复核修复(heavy_isolation参数tool/taskType对齐+请求校验接线,task_state同态/陈旧证据假done封堵,plugin_template generate不吞type/text不静默默认,SmaliEditor重载标签/wide参数/字符串与payload误判修复,HookDebug JSON脱敏,HeavyIsolation结果协议矛盾字段拒绝,PluginTemplate校验锚定); cap-27: 五工作区UI(AI开发/APK分析/APK修改/抓包分析/插件开发中心入口+面板,复用navTo/navTool/现有桥,无桥明示未验证)+Smali编辑器UI(高亮预览/方法跳转/校验结果,接smaliExport/Validate/Patch)+插件模板/调试UI(本地预览不等于保存启用,命中日志以BRIDGE_OK/INJECTED/HOOK_FAIL为准)+统一任务状态机UI(徽标/合法迁移表禁用,done须证据)+新工具task_state/heavy_isolation/smali_editor/plugin_template/hook_debug(heavy_isolation无桥明示未验证); cap-26: 第10版最终版验收证据残余修复(嵌套空目录/0字节APK不算证据,D/G直查不靠正文子串,清单严格JSON+inputSha256重复拒绝+schemaVersion溢出不崩,构建历史严格JSON+sha重复判损坏,中心证据只计非空文件,空快照不算回滚点); cap-25: 第9版验收证据加固(final_acceptance空文件/空目录不算证据,父目录符号链接拒绝,A-G任一缺证据抬头PARTIAL;workbench符号链接跳过/哈希失败/0字节APK抬头PARTIAL,APK路径控制字符净化,空构建历史/非对象清单fail-closed,空测试报告不计数); cap-24: 最终验收final_acceptance(A-G证据清单只读,真机恒未验证不以桌面替代)+工作台假OK修复(交付物超预算/未列出抬头PARTIAL,清单/历史/快照符号链接拒绝,构建历史sha须64hex,名称控制字符净化,字节饱和); cap-23: 统一工作台workbench_report(五大中心证据盘点/项目模型清单校验/构建历史与回滚点/交付物哈希,只读,文件证据不等于功能成功,无证据报未验证,截断损坏PARTIAL)+hook_lifecycle自报不报生效只报声明一致未独立验证+抓包重定向相对解析/非法状态码/敏感头最长匹配; cap-22: 插件Hook生命周期hook_lifecycle(六阶段不跳级/命中证据/manifest兼容)+抓包报告误判修复; cap-21: 抓包网络报告capture_report(耗时p50/p95未知明示/重定向链/重试嫌疑/敏感字段只计数不回值)+事务回滚假成功修复; cap-20: 修改事务分层验收modify_acceptance(A-G跳层拒绝/失败回滚)+深度分析假差异修复; cap-20: APK深度分析apk_deep_analysis(overview/duplicates/inheritance/call_path/candidates带证据置信)+compare_apk深度差异(权限/域名/类方法); // cap-18: 资料包临时下载分析(本地文件工具优先默认,链接可选增强;白名单打包manifest+task+capture+摘要zip上传hub,回下载核大小+sha256一致才生成链接,不一致重传一次仍失败降级本地不发坏链接;固定提示词模板存设置缺占位拒绝+恢复默认,对话只发链接+模板+摘要≤2000字;24小时过期工坊本地注册表标记提示手动删不假报已删;个人完整/公开打包前脱敏绑构建(含私人域名/内网IP打码候选广告域名保留,JSON引号token/x-sign/JWT打码),地址令牌只存本地默认空令牌可选走header不进链接,包≤20MB,一键发对话/复制); cap-17: 抓包文件工具查询(抓包JSON存captures/文件不进对话,摘要≤2000字+文件引用,新增capture_stats/search/get只读工具入抓包组关组不下发+执行拦截,本地去噪URL解码/埋点折叠/重复合并,个人完整/公开脱敏绑构建;服务器拉取令牌可选空不拒绝填了带X-Capture-Token); cap-16: 抓包定位屏蔽合并(导入schema v1/HAR+服务器拉取,口径绑构建变体个人完整含正文会话/公开脱敏,候选聚合+字符串xref定位+DexKit find_usage/jadx上下文确认,域名>插件(中置信确认/非唯一选方法,服务端复核)>改包只说明,影子/执行回读/撤销逐项清); cap-15: AI工具分组开关(TOOL_SPECS group列派生,全部默认开,关组不下发模型+执行拦截;联网组管MCP)+计划模式(对话页开关,先task_plan结构化计划再执行写操作,计划卡随task_step更新,断点恢复不重拦)+ask_user提问卡(选项卡拍板,取消/超时/停止明示回模型不假成功); cap-14: jadx_decompile只读反编译(jadx-core1.5.6单类/方法分页,多dex只喂目标单dex降级,输入16MB+堆估算封顶,同进程无隔离)+dexkit_query混淆定位(DexKit2.3.1 find_class/find_method/find_usage/find_caller,arm64 native同进程,真机未验); cap-13: smali_patch_method backend=dexlib2结构级整dex重写(新增引用/类/方法/字段/payload,单dex16MB守卫,dex>039拒绝); cap-12: 悬浮窗录制recorder/ui_rule+recorder_import(双信号录制/意图状态机/选择器四维评分/影子试跑/宁可停下不乱点); cap-11: method_hook参数改写arg_rewrite+字段置位field_set/沙箱000目录普通用户提交修复; cap-10: 重型工具入口内存守卫/守卫拒绝不回退整份读dex/dex缓存常驻封顶/启动listProjects去重; cap-9: dex_search内存守卫/字符串缓存字符封顶/插件模式cd-for只读组合; cap-8: 任务链中断记录/失败保留断点/空响应重试/断点恢复跳过Planner重规划/运行心跳; cap-7: 任务断点恢复(每步落盘checkpoint,中断后带工具历史续跑不从头)+dexContext进重型锁/guarded/列表封顶 // 能力清单语义版本：提示词能力描述大改时手工 +1
/* 版本门哈希含：工具规格（含 timeoutSec）/工具 schema+描述（AGENT_TOOLS_V26）/
 * 技能全文与选择/MCP 配置与已加载 MCP 工具 schema/超时设置/多 Agent 开关
 * 与角色模型/workMode/Agent 模式与修复轮数/自定义系统提示词。任一变化判 stale，
 * 不再只看工具名表。parts 分项存档，恢复时能报哪项变了；MCP 工具未加载
 * （冷启动 refresh 前）时该分项不判 stale，避免误报。 */
function fnvHex(str,seed){
  var h=seed>>>0;
  for(var i=0;i<str.length;i++){h^=str.charCodeAt(i);h=(h*0x01000193)>>>0}
  var x=h.toString(16);while(x.length<8)x='0'+x;return x;}
function promptMcpCfgText(){
  try{var ss=JSON.parse(lsGet('apkstudio_mcp')||'[]');
    if(!Array.isArray(ss))return '';
    return ss.map(function(m){return isObj(m)?String(m.name||'')+'@'+String(m.url||'')+'['+
      (Array.isArray(m.tools)?m.tools.map(function(t){return isObj(t)?String(t.name||'')+JSON.stringify(t.inputSchema||{}):''}).join(','):'')+']':''}).join('|');
  }catch(e){return 'bad-mcp-cfg'}}
var _promptPartsCache={key:'',parts:null};
function promptVersionParts(){
  var mcpNames=(typeof mcpTools!=='undefined'&&mcpTools)?Object.keys(mcpTools).sort():[];
  var cacheKey=[typeof AGENT_TOOLS_V26!=='undefined'?AGENT_TOOLS_V26.length:-1,
    typeof SKILLS!=='undefined'?Object.keys(SKILLS).length:-1,
    mcpNames.join(','),lsGet('apkstudio_mcp')||'',
    lsGet('apkstudio_http_timeout')||'',lsGet('apkstudio_tool_timeout')||'',
    lsGet('apkstudio_agent_steps')||''].join('\u0001');
  /* 不缓存：规格/schema/技能任一变化哈希必须立刻变（计算量 ~工具表 JSON，autosave 节流下可忽略） */
  var names=Object.keys(TOOL_SPECS).sort();
  var core=names.map(function(n){var t=TOOL_SPECS[n];
    return n+':'+t.category+':'+(t.group||'')+':'+(t.readOnly?1:0)+(t.confirm?1:0)+(t.injectBlocked?1:0)+':'+t.timeoutSec}).join('|');
  var tools=(typeof AGENT_TOOLS_V26!=='undefined')
    ?AGENT_TOOLS_V26.map(function(t){return t.function.name+'\u0002'+(t.function.description||'')+
        '\u0002'+JSON.stringify(t.function.parameters||{})}).join('|'):'unloaded';
  var skills=(typeof SKILLS!=='undefined')
    ?Object.keys(SKILLS).sort().map(function(k){return k+'='+SKILLS[k]}).join('|'):'unloaded';
  var mcpToolText=mcpNames.map(function(n){var e=mcpTools[n];
    return n+'@'+(e.server?e.server.url:'')+'\u0002'+(e.tool.description||'')+
      '\u0002'+JSON.stringify(e.tool.inputSchema||{})}).join('|');
  var roleText=['planner','reviewer'].map(function(role){
    var name=lsGet('apkstudio_role_'+role+'_profile')||'',model='';
    if(name&&typeof profiles==='function')try{
      profiles().forEach(function(x){if(x.name===name)model=x.model+'@'+x.baseUrl});
    }catch(e){}
    return role+'='+name+(model?'('+model+')':'');}).join('|');
  var parts={
    core:fnvHex(core,0x811c9dc5),
    tools:fnvHex(tools,0x811c9dc5),
    skills:fnvHex(skills,0x811c9dc5),
    mcpCfg:fnvHex(promptMcpCfgText(),0x811c9dc5),
    mcpTools:fnvHex(mcpToolText,0x811c9dc5),
    timeouts:fnvHex('http='+(lsGet('apkstudio_http_timeout')||'')+
      ';tool='+(lsGet('apkstudio_tool_timeout')||'')+
      ';steps='+(lsGet('apkstudio_agent_steps')||''),0x811c9dc5),
    multiAgent:fnvHex('on='+(lsGet('apkstudio_multi_agent')==='1'?1:0)+
      ';'+roleText,0x811c9dc5),
    workMode:fnvHex(workMode(),0x811c9dc5),
    agentCfg:fnvHex('agent='+(lsGet('apkstudio_agent_mode')||'')+
      ';mode='+(lsGet('apkstudio_agent_mode_sel')||'auto')+
      ';repair='+(lsGet('apkstudio_repair_rounds')||'5'),0x811c9dc5),
    toolGroups:fnvHex(JSON.stringify(toolGroupState()),0x811c9dc5),
    planMode:fnvHex(planModeOn()?'plan':'normal',0x811c9dc5),
    promptCfg:fnvHex('sys='+(lsGet('apkstudio_sys_prompt')||'')+
      ';skill='+(lsGet('apkstudio_skill')||''),0x811c9dc5)};
  _promptPartsCache={key:cacheKey,parts:parts};
  return parts;
}
function promptCapHash(){
  var parts=promptVersionParts();
  var s=Object.keys(parts).sort().map(function(k){return k+'='+parts[k]}).join('|');
  return CAPABILITY_VERSION+'-'+fnvHex(s,0x811c9dc5)+fnvHex(s,0x9e3779b9)+
    '-'+Object.keys(TOOL_SPECS).length;
}
function currentPromptVersion(){
  var cap=promptCapHash();
  return {app:APP_VERSION,cap:cap,tag:'v'+APP_VERSION+'/'+cap,
    parts:Object.assign({},promptVersionParts()),
    mcpToolCount:(typeof mcpTools!=='undefined'&&mcpTools)?Object.keys(mcpTools).length:0};
}
function systemPromptVersionLine(){
  var v=currentPromptVersion();
  return '【工坊版本】APK AI 工坊 v'+v.app+'；能力清单版本 '+v.cap+
    '（工具共 '+Object.keys(TOOL_SPECS).length+' 个，以本轮 tools 列表为准；'+
    '历史消息里若出现旧版本号/旧能力描述，以本行为准，不要沿用旧能力假设）。';
}
/* 纯判定：stored 为会话存档里的 promptVersion（可能缺失/旧格式）。
 * 缺失或结构不全 = unknown（未记录，不误报过期）；与当前全等 = current；
 * 否则 stale 并给出旧/新标签与变化分项。带 parts 的新存档按分项比，
 * MCP 工具分项在当前未加载时不判（冷启动误报防线）。 */
var PROMPT_PART_LABELS={core:'工具规格/超时',tools:'工具 schema',skills:'技能',
  mcpCfg:'MCP 配置',mcpTools:'MCP 工具',timeouts:'超时设置',
  multiAgent:'多 Agent/角色模型',workMode:'工作模式',agentCfg:'Agent 模式',toolGroups:'AI 工具分组',planMode:'计划模式',
  promptCfg:'自定义提示词/技能选择'};
function promptVersionStatus(stored,current){
  current=current||currentPromptVersion();
  if(!isObj(stored)||typeof stored.app!=='string'||!stored.app||
     typeof stored.cap!=='string'||!stored.cap)
    return {state:'unknown',stored:null,current:current,
      note:'旧会话未记录提示词版本（不判定为过期）；系统提示词已按当前版本 v'+
        current.app+'/'+current.cap+' 刷新，历史保留'};
  if(isObj(stored.parts)&&isObj(current.parts)){
    var changed=[],deferred=false;
    Object.keys(current.parts).forEach(function(k){
      if(stored.parts[k]===current.parts[k])return;
      if(k==='mcpTools'&&(stored.mcpToolCount||0)>0&&!current.mcpToolCount){
        deferred=true;return}
      changed.push(PROMPT_PART_LABELS[k]||k);});
    if(stored.app!==current.app)changed.unshift('应用版本');
    if(!changed.length&&!deferred)
      return {state:'current',stored:stored,current:current,note:''};
    if(!changed.length&&deferred)
      return {state:'unknown',stored:stored,current:current,
        note:'MCP 工具尚未加载，版本门暂缓判定（不误报过期）；加载后下一条消息起按当前能力执行'};
    return {state:'stale',stored:stored,current:current,changed:changed,
      note:'会话提示词版本过期：存档 v'+stored.app+'/'+stored.cap+
        ' → 当前 v'+current.app+'/'+current.cap+'（变化：'+changed.join('、')+
        '）；系统提示词已刷新为当前版（下一条起生效），历史原文保留，旧能力假设不要沿用'};
  }
  if(stored.app===current.app&&stored.cap===current.cap)
    return {state:'current',stored:stored,current:current,note:''};
  return {state:'stale',stored:stored,current:current,
    note:'会话提示词版本过期：存档 v'+stored.app+'/'+stored.cap+
      ' → 当前 v'+current.app+'/'+current.cap+
      '；系统提示词已刷新为当前版（下一条起生效），历史原文保留，旧能力假设不要沿用'};
}
/* 旧会话不盖新戳：恢复/载入时先判定并记住存档戳，autosave/存会话继续写
 * 旧戳，直到用户真发下一条（notePromptVersionUsed）才换当前戳。 */
var restoredPromptVersion=null,promptVersionFresh=false;
function effectivePromptVersion(){
  return (promptVersionFresh||!restoredPromptVersion)
    ?currentPromptVersion():restoredPromptVersion;}
function notePromptVersionUsed(){promptVersionFresh=true;restoredPromptVersion=null}
function adoptRestoredPromptVersion(stored){
  restoredPromptVersion=isObj(stored)?stored:null;promptVersionFresh=false;
  return promptVersionStatus(stored);}
var INJECT_BLOCKED_TOOLS={};Object.keys(TOOL_SPECS).forEach(function(n){if(TOOL_SPECS[n].injectBlocked)INJECT_BLOCKED_TOOLS[n]=1});
function modeToolNameBlocked(name){
  name=String(name||'');
  return !!INJECT_BLOCKED_TOOLS[name]||name.indexOf('mcp__')===0;
}
/* run_command 注入模式拦截（纯函数，启发式而非沙箱）：只读命令放行，
 * 明显写文件/改包/安装命令拦截并给出原因。个人自用口径，明示不静默。 */
/* 引号感知分段/分词/掩码（v3.9.3，与 Java InjectGuard 同口径）：
 * ; & | && || 换行只在引号外算分隔符，grep -E 'error|mount'
 * 引号里的 mount 不是命令，不误拦；引号内空格不切词。 */
function shellMaskQuoted(s){
  var out='',quote='';
  for(var i=0;i<s.length;i++){
    var c=s[i];
    if(quote==="'"){if(c==="'"){quote='';out+=c}continue}
    if(quote==='"'){
      if(c==='\\'&&i+1<s.length){i++;continue}
      if(c==='"'){quote='';out+=c}
      continue;
    }
    if(c==='\\'&&i+1<s.length){out+=c+s[++i];continue}
    if(c==="'"||c==='"')quote=c;
    out+=c;
  }
  return out;
}
function shellSplitSegments(s){
  var out=[],cur='',quote='';
  for(var i=0;i<s.length;i++){
    var c=s[i];
    if(quote==="'"){cur+=c;if(c==="'")quote='';continue}
    if(quote==='"'){
      cur+=c;
      if(c==='\\'&&i+1<s.length)cur+=s[++i];
      else if(c==='"')quote='';
      continue;
    }
    if(c==='\\'&&i+1<s.length){cur+=c+s[++i];continue}
    if(c==="'"||c==='"'){quote=c;cur+=c;continue}
    if(c==='\n'||c===';'){out.push(cur);cur='';continue}
    if(c==='|'||c==='&'){
      if(c==='&'&&i+1<s.length&&/[0-9]/.test(s[i+1])){cur+=c;continue}
      if(i+1<s.length&&s[i+1]===c)i++;
      out.push(cur);cur='';continue;
    }
    cur+=c;
  }
  out.push(cur);
  return out;
}
function shellSplitTokens(seg){
  var out=[],cur='',quote='';
  for(var i=0;i<seg.length;i++){
    var c=seg[i];
    if(quote==="'"){cur+=c;if(c==="'")quote='';continue}
    if(quote==='"'){
      cur+=c;
      if(c==='\\'&&i+1<seg.length)cur+=seg[++i];
      else if(c==='"')quote='';
      continue;
    }
    if(c==='\\'&&i+1<seg.length){cur+=c+seg[++i];continue}
    if(c==="'"||c==='"'){quote=c;cur+=c;continue}
    if(/\s/.test(c)){if(cur){out.push(cur);cur=''}continue}
    cur+=c;
  }
  if(cur)out.push(cur);
  return out;
}
function shellRedirectBlockReason(s){
  var quote='';
  for(var i=0;i<s.length;i++){
    var c=s[i];
    if(quote==="'"){if(c==="'")quote='';continue}
    if(quote==='"'){
      if(c==='\\'&&i+1<s.length)i++;
      else if(c==='"')quote='';
      continue;
    }
    if(c==='\\'&&i+1<s.length){i++;continue}
    if(c==="'"||c==='"'){quote=c;continue}
    var readWrite=c==='<'&&i+1<s.length&&s[i+1]==='>';
    if(c!=='>'&&!readWrite)continue;
    var j=i+1;
    if(readWrite)j=i+2;
    else if(j<s.length&&(s[j]==='>'||s[j]==='|'))j++;
    if(j<s.length&&s[j]==='(')return 'shell 进程替换写出';
    if(j<s.length&&s[j]==='&'){
      var k=j+1; /* >&2 / 2>&1 / >&- 是 fd 复制，不是写文件 */
      if(k<s.length&&(/[0-9]/.test(s[k])||s[k]==='-')){i=k;continue}
    }
    while(j<s.length&&(s[j]===' '||s[j]==='\t'))j++;
    var dst='',dq='';
    while(j<s.length){
      var d=s[j];
      if(dq==="'"){if(d==="'")dq='';else dst+=d;j++;continue}
      if(dq==='"'){
        if(d==='\\'&&j+1<s.length){dst+=s[j+1];j+=2;continue}
        if(d==='"'){dq='';j++;continue}
        dst+=d;j++;continue;
      }
      if(d==="'"||d==='"'){dq=d;j++;continue}
      if(/\s/.test(d)||d===';'||d==='|'||d==='&'||d===')'||d==='<'||d==='>')break;
      dst+=d;j++;
    }
    if(!dst)return 'shell 重定向缺少目标';
    if(dst!=='/dev/null')return 'shell 重定向写文件（'+dst+'）';
    i=j-1;
  }
  return '';
}
/* v4.4.26 只读 shell 判定（严格白名单）：run_command 未显式传
 * sandbox 时，只读命令默认直跑、不整区拷贝进沙箱（113MB 工作区
 * grep 一次拷贝+哈希的代价与误拒都大）。判定保守：任一段不在
 * 白名单/带写重定向/命令替换/后台/危险参数一律不算只读，照常
 * 进沙箱。显式 sandbox=true 仍进沙箱，sandbox=false 仍直跑。 */
var READONLY_SHELL_CMDS={grep:1,egrep:1,fgrep:1,find:1,cat:1,ls:1,
  head:1,tail:1,wc:1,file:1,stat:1,du:1,df:1,md5sum:1,sha256sum:1,
  sha1sum:1,strings:1,xxd:1,od:1,hexdump:1,readlink:1,realpath:1,
  basename:1,dirname:1,pwd:1,echo:1,printf:1,true:1,false:1,
  test:1,'[':1,sort:1,uniq:1,cut:1,tr:1,diff:1,cmp:1,comm:1,
  paste:1,rev:1,tac:1,nl:1,fold:1,cd:1,ps:1,id:1,uname:1,
  date:1,env:1,printenv:1,which:1,type:1,lsblk:1,mount:1};
function isReadOnlyShellCmd(cmd){
  var s=String(cmd==null?'':cmd);
  if(!s.trim())return false;
  if(s.indexOf('$(')>=0||s.indexOf('`')>=0)return false;
  if(shellRedirectBlockReason(s))return false;
  var masked=shellMaskQuoted(s);
  if(/(^|[^&])&([^&0-9]|$)/.test(masked))return false; /* 后台 & */
  if(/<\(|>\(/.test(masked))return false; /* 进程替换 */
  var segs=shellSplitSegments(s);
  var saw=false;
  for(var i=0;i<segs.length;i++){
    var seg=segs[i].trim();
    if(!seg)continue;
    var tokens=shellSplitTokens(seg).map(function(t){
      return t.replace(/^['"]|['"]$/g,'')});
    var j=0;
    /* v4.4.27 白名单收紧：任何环境赋值（尤其 PATH=/tmp grep、纯赋值
     * 段 PATH=/tmp）都不算只读——赋值能改命令解析/子进程环境；
     * 命令含路径（/tmp/evil/grep、./ls、../bin/ls）不算只读——
     * 同名假冒二进制不能靠 basename 混进直跑。 */
    while(j<tokens.length&&/^[A-Za-z_][A-Za-z0-9_]*=/.test(tokens[j]))j++;
    if(j>0)return false; /* 环境赋值段/前缀赋值 */
    if(j>=tokens.length)continue;
    if(tokens[j].indexOf('/')>=0)return false; /* 路径命令 */
    var base=tokens[j];
    if(!READONLY_SHELL_CMDS[base])return false;
    saw=true;
    var rest=tokens.slice(j+1);
    var joined=' '+rest.join(' ')+' ';
    if(base==='find'&&/\s-(delete|exec|execdir|ok|okdir|fprint0|fprintf|fprint|fls)\b/.test(joined))
      return false;
    if(base==='sort'&&rest.some(function(t){
      return /^--output(=|$)/.test(t)||/^--compress-program(=|$)/.test(t)
        ||/^--temporary-directory(=|$)/.test(t)
        ||(/^-[A-Za-z]*[oT]/.test(t)&&t.indexOf('--')!==0)}))
      return false; /* sort -oFILE/--output=FILE/-T临时目录 写文件 */
    if(base==='uniq'){
      var nonOpt=rest.filter(function(t){return t[0]!=='-'});
      if(nonOpt.length>1)return false; /* uniq in out 写文件 */
    }
    if(base==='tail'&&rest.some(function(t){
      return /^--follow(=|$)/.test(t)
        ||(/^-[A-Za-z]*[fF]/.test(t)&&t.indexOf('--')!==0)}))
      return false; /* tail -f/-F/--follow=name/组合短选项 长驻跟随 */
    if(base==='env'&&rest.length)return false; /* env cmd 执行命令 */
    if(base==='mount'&&rest.length)return false; /* mount 带参是挂载 */
    if(base==='date'&&(rest.some(function(t){
      return /^--set(=|$)/.test(t)
        ||(/^-[A-Za-z]*s/.test(t)&&t.indexOf('--')!==0)})
      ||rest.some(function(t){return t[0]!=='-'&&t[0]!=='+'})))
      return false; /* date -s/--set/位置参数 MMDDhhmm 改系统时间 */
    if(base==='file'&&rest.some(function(t){
      return /^--compile(=|$)/.test(t)
        ||(/^-[A-Za-z]*C/.test(t)&&t.indexOf('--')!==0)}))
      return false; /* file -C 写 magic 编译产物 */
    if(base==='xxd'){
      var xxNonOpt=rest.filter(function(t){return t[0]!=='-'});
      if(xxNonOpt.length>1||rest.some(function(t){
        return /^--revert(=|$)/.test(t)
          ||(/^-[A-Za-z]*r/.test(t)&&t.indexOf('--')!==0)}))
        return false; /* xxd -r 还原写出 */
    }
  }
  return saw;
}
function injectShellBlockReason(cmd,ws,tapeIn,depth){
  depth=depth||0;
  if(depth>16)return 'shell 嵌套过深（命令替换/-c 套壳），注入模式不放行';
  var s=String(cmd==null?'':cmd);
  if(!s.trim())return '命令为空';
  var workspace=String(ws||'');
  /* TAPE 环境变量远程归档（v4.2.8 I1，与 Java 同口径）：跨段跟踪
   * shell 值/已导出值，export TAPE=host:path 后 tar 无 -f 执行远程
   * shell；未导出的纯赋值不进子进程环境。 */
  var tapeSegUpdate=function(tokens,state){
    var u=tokens.map(function(t){return String(t||'').replace(/^['"]|['"]$/g,'')});
    if(!u.length)return;
    if(u.every(function(t){return /^[A-Za-z_][A-Za-z0-9_]*=/.test(t)})){
      u.forEach(function(t){if(t.indexOf('TAPE=')===0){
        state[0]=t.slice(5);if(state[1]!=null)state[1]=state[0]}});
      return;
    }
    var b=u[0].replace(/^.*\//,'');
    if(b==='unset'){if(u.indexOf('TAPE')>0){state[0]=null;state[1]=null}return}
    var isExp=b==='export';
    if(!isExp&&['declare','typeset','local','readonly'].indexOf(b)<0)return;
    var expFlag=isExp,unexp=false;
    for(var i2=1;i2<u.length;i2++){
      var t2=u[i2];
      if(t2[0]==='-'&&t2.length>1&&t2.indexOf('=')<0){
        if(t2.indexOf('x')>=0)expFlag=true;
        if(isExp&&t2.indexOf('n')>=0)unexp=true;
        continue;
      }
      if(t2.indexOf('TAPE=')===0){state[0]=t2.slice(5);
        if(expFlag&&!unexp)state[1]=state[0]}
      else if(t2==='TAPE'){if(unexp)state[1]=null;
        else if(expFlag)state[1]=state[0]}
    }
  };
  var tapePre=[null,tapeIn||null];
  shellSplitSegments(s).forEach(function(sg){
    tapeSegUpdate(shellSplitTokens(sg.trim()),tapePre)});
  /* su/sh/bash -c 内层在逐段判定里递归（v4.2.9 J1：旧版全命令只查
   * 第一个 -c 且只带已导出 TAPE，前缀赋值 TAPE=host:path sh -c
   * 'tar t' 前端漏放——前缀赋值进子进程环境，Java 拦截是对的；
   * env -u TAPE sh -c 又被已导出值误拦）。命令替换/反引号里的
   * 套壳不在段首，保留正则兜底，继承值只取已导出 TAPE（前缀
   * 赋值不进替换子 shell，本地 shell 实测）。 */
  /* v4.2.12 M3（lieo 实测）：命令替换 $(...)/反引号/进程替换 <(...)
   * 逐个递归，与 Java substitutionBlockReason 同口径。旧版只正则查
   * 套壳 -c，echo $(tar tf host:path)/$(flock .. tar ..) 前端漏放
   * 只靠 Java 兜底。单引号内不执行不查，双引号内仍执行，\$ 转义
   * 不查，$(( 算术本体不递归但内嵌 $( 仍扫。 */
  var subReason=(function(){
    var matchParen=function(str,start){
      var d=1,q='',bt=false;
      for(var i=start;i<str.length;i++){
        var c=str[i];
        if(q==="'"){if(c==="'")q='';continue}
        if(bt){
          if(c==='\\'&&i+1<str.length)i++;
          else if(c==='`')bt=false;
          continue;
        }
        if(c==='\\'&&i+1<str.length){i++;continue}
        if(!q&&(c==="'"||c==='"')){q=c;continue}
        if(q==='"'&&c==='"'){q='';continue}
        if(!q&&c==='`'){bt=true;continue}
        if(c==='(')d++;
        else if(c===')'){d--;if(d===0)return i}
      }
      return -1;
    };
    var quote='';
    for(var i=0;i<s.length;i++){
      var c=s[i];
      if(quote==="'"){if(c==="'")quote='';continue}
      if(c==='\\'&&i+1<s.length){i++;continue}
      if(!quote&&(c==="'"||c==='"')){quote=c;continue}
      if(quote==='"'&&c==='"'){quote='';continue}
      var dollarParen=c==='$'&&s[i+1]==='(';
      var procSub=!quote&&c==='<'&&s[i+1]==='('&&s[i-1]!=='<';
      if(dollarParen&&s[i+2]==='('){i+=2;continue}
      if(dollarParen||procSub){
        var close=matchParen(s,i+2);
        var body=close>=0?s.slice(i+2,close):s.slice(i+2);
        var r=injectShellBlockReason(body,workspace,tapePre[1],depth+1);
        if(r)return (procSub?'进程替换':'命令替换')+'内含被拦截命令：'+r;
        i=close>=0?close:s.length-1;
        continue;
      }
      if(c==='`'){
        var close2=-1;
        for(var k=i+1;k<s.length;k++){
          if(s[k]==='\\'&&k+1<s.length){k++;continue}
          if(s[k]==='`'){close2=k;break}
        }
        if(close2>i){
          var r2=injectShellBlockReason(s.slice(i+1,close2),workspace,tapePre[1],depth+1);
          if(r2)return '反引号内含被拦截命令：'+r2;
          i=close2;
        }
      }
    }
    return '';
  })();
  if(subReason)return subReason;
  /* 重定向写文件：逐个扫描全部未引号 > / >> / >| / <>（与 Java
   * InjectGuard 同口径）：echo hi>file 无空格也算、多重定向逐个判、
   * 引号内 > 不算、目标带引号按去引号真实路径判；>/dev/null、2>&1、
   * >&2 放行。旧正则要求 > 前有空白/分隔符，hi>ws 漏放靠 Java 兜底。 */
  var redirReason=shellRedirectBlockReason(s);
  if(redirReason)return redirReason;
  var segments=shellSplitSegments(s);
  var tapeState=[null,tapeIn||null];
  var wsContext=false; /* v4.4.30 cd/for 工作区粘性状态,与 Java 同口径 */
  for(var i=0;i<segments.length;i++){
    var seg=segments[i].trim();
    if(!seg)continue;
    var tokens=shellSplitTokens(seg);
    tapeSegUpdate(tokens,tapeState);
    /* 跳过赋值与前缀命令（env/sudo/timeout/nice/stdbuf/xargs/setsid
     * 等，v4.2.8 I2 前端镜像补齐）看真命令；前缀区 TAPE 赋值与
     * env -u/-i 决定本段 tar 的生效 TAPE（与 Java 同口径）。 */
    var j=0,tapeEff=tapeState[1],shellPrefixNoTarget=false;
    var segUnq=function(t){return String(t||'').replace(/^['"]|['"]$/g,'')};
    /* v4.4.30 shell 控制结构只读组合:控制词后真命令仍逐段判定;
     * cd/pushd/for/select/case 本身不写文件放行,触及工作区置粘性。 */
    while(j<tokens.length&&['do','then','else','if','elif','while',
      'until','!','{'].indexOf(segUnq(tokens[j]))>=0)j++;
    if(j<tokens.length){
      var kw0=segUnq(tokens[j]);
      if(['fi','done','esac','}'].indexOf(kw0)>=0)continue;
      if(['cd','pushd','for','select','case'].indexOf(kw0)>=0){
        if(workspace&&seg.indexOf(workspace)>=0)wsContext=true;
        continue;
      }
    }
    var prefixArgs={sudo:'ughpCTDR',timeout:'ks',nice:'n',
      xargs:'adEILnPse',stdbuf:'oei',env:'uC',exec:'a',
      /* v4.2.11 L1 名单外执行前缀带参短选项（flock/runuser -c 另递归） */
      nsenter:'tSG',ionice:'cnp',taskset:'pc',unshare:'Rw',
      flock:'wE',watch:'n',doas:'uC',runuser:'ugGsw'};
    prefixLoop:
    while(j<tokens.length){
      var tk=segUnq(tokens[j]);
      if(/^[A-Za-z_][A-Za-z0-9_]*=/.test(tk)){
        if(tk.indexOf('TAPE=')===0)tapeEff=tk.slice(5);
        j++;continue;
      }
      if(['sudo','busybox','toybox','command','exec','nohup','xargs',
          'env','setsid','timeout','nice','stdbuf',
          /* v4.2.11 L1: 名单外执行前缀，旧判定当命令名漏放远程 tar */
          'chroot','nsenter','ionice','taskset','unshare','flock',
          'watch','doas','runuser','setpriv'].indexOf(tk)<0)break;
      var prefix=tk,operandSkipped=false;j++;
      if(['sudo','doas','chroot','nsenter','unshare','runuser']
          .indexOf(prefix)>=0)shellPrefixNoTarget=true;
      var argChars=prefixArgs[prefix]||'';
      while(j<tokens.length){
        var o=segUnq(tokens[j]);
        if(o==='--'){j++;break prefixLoop}
        if(/^[A-Za-z_][A-Za-z0-9_]*=/.test(o)&&
           (prefix==='env'||prefix==='sudo')){
          if(o.indexOf('TAPE=')===0)tapeEff=o.slice(5);
          j++;continue;
        }
        if(prefix==='env'&&(o==='-i'||o==='-'||o==='--ignore-environment')){
          /* env 单独 '-' 等同 -i（v4.2.10 K1，旧判定当命令名漏放） */
          tapeEff=null;j++;continue;
        }
        if(prefix==='env'&&o.indexOf('--unset=')===0){
          if(o.slice(8)==='TAPE')tapeEff=null;j++;continue;
        }
        if(prefix==='env'&&o==='--unset'){
          if(segUnq(tokens[j+1])==='TAPE')tapeEff=null;j+=2;continue;
        }
        if(prefix==='env'&&/^-[a-zA-Z]/.test(o)&&o.indexOf('S',1)<0){
          /* env 短选项簇（v4.2.9 J2）：-i 清空、-uNAME/-u NAME 清除，
           * 粘连/组合（-uTAPE/-iu TAPE）与 Java 同口径，不再误拦 */
          var envOk=true,envNext=false;
          for(var ke=1;ke<o.length;ke++){
            var ce=o[ke];
            if(ce==='i'){tapeEff=null;continue}
            if(ce==='u'){
              var nmU=ke+1<o.length?o.slice(ke+1):segUnq(tokens[j+1]);
              if(nmU==='TAPE')tapeEff=null;
              if(ke+1>=o.length)envNext=true;
              break;
            }
            if(ce==='C'){if(ke+1>=o.length)envNext=true;break}
            if(ce!=='v'&&ce!=='-'){envOk=false;break}
          }
          if(envOk){j+=envNext?2:1;continue}
        }
        if(prefix==='env'&&(o==='--split-string'||
           o.indexOf('--split-string=')===0)){
          var bodyS=o.indexOf('=')>=0?o.slice(o.indexOf('=')+1)
            :segUnq(tokens[j+1]);
          return injectShellBlockReason(bodyS||'',workspace,tapeEff,depth+1);
        }
        if(o.indexOf('--')===0&&o.length>2){
          var lname=o.slice(2).split('=')[0];
          /* runuser --user 已给用户，后续非选项是命令不是 user 操作数 */
          if(prefix==='runuser'&&lname==='user')operandSkipped=true;
          /* flock/runuser --command <body> 内层递归（v4.2.11 L1） */
          if((prefix==='flock'||prefix==='runuser')&&
             (lname==='command'||lname==='session-command')){
            var bodyC=o.indexOf('=')>=0?o.slice(o.indexOf('=')+1)
              :segUnq(tokens[j+1]);
            if(!bodyC)return prefix+' --command 缺少命令';
            return injectShellBlockReason(bodyC,workspace,tapeEff,depth+1);
          }
          j++;
          if(o.indexOf('=')<0&&['unset','chdir','user','group',
             'adjustment','signal','kill-after','output','input',
             'error','arg-file','delimiter','eof','replace',
             'max-lines','max-args','max-procs','max-chars','shell',
             'userspec','groups','target','setuid','setgid','map-user',
             'map-users','map-group','map-groups','reuid','regid',
             'securebits','bounding-set','inh-caps','ambient-caps',
             'interval','timeout','conflict-exit-code','class',
             'classdata','pid','whitelist-environment','cpu-list']
             .indexOf(lname)>=0&&j<tokens.length)j++;
          continue;
        }
        if(o[0]==='-'&&o.length>1){
          /* runuser -u 已给用户，后续非选项是命令不是 user 操作数 */
          if(prefix==='runuser'&&/^-[a-zA-Z]*u/.test(o))
            operandSkipped=true;
          /* flock <file> -c / runuser <user> -c 内层递归（v4.2.11 L1） */
          if((prefix==='flock'||prefix==='runuser')&&o==='-c'){
            var bodyF=segUnq(tokens[j+1]);
            if(!bodyF)return prefix+' -c 缺少命令';
            return injectShellBlockReason(bodyF,workspace,tapeEff,depth+1);
          }
          if(prefix==='env'&&o.indexOf('S',1)>0){
            var sAt=o.indexOf('S',1);
            var bodyS2=sAt+1<o.length?o.slice(sAt+1)
              :segUnq(tokens[j+1]);
            return injectShellBlockReason(bodyS2||'',workspace,tapeEff,depth+1);
          }
          var skipNext=false;
          for(var kc=1;kc<o.length;kc++){
            if(argChars.indexOf(o[kc])>=0){
              if(kc+1>=o.length)skipNext=true;
              break;
            }
          }
          j+=skipNext?2:1;continue;
        }
        /* v4.2.11 L1 带操作数前缀：chroot <root>/flock <file>/
         * runuser <user> 跳一个操作数，taskset 跳 CPU mask，
         * watch 引号整串递归（与 Java 同口径） */
        if(['chroot','flock','runuser'].indexOf(prefix)>=0&&
           !operandSkipped){operandSkipped=true;j++;continue}
        if(prefix==='taskset'&&
           /^(0[xX][0-9a-fA-F]+|[0-9]+([,-][0-9]+)*)$/.test(o)){
          j++;continue}
        if(prefix==='watch'&&o.indexOf(' ')>=0)
          return injectShellBlockReason(o,workspace,tapeEff,depth+1);
        break;
      }
      if(prefix==='timeout'&&j<tokens.length&&
         /^-?\d+(\.\d+)?[smhd]?$/.test(segUnq(tokens[j])))j++;
    }
    if(j>=tokens.length){
      if(shellPrefixNoTarget)
        return '前缀无目标命令（交互 shell，注入模式不放行）';
      continue;
    }
    var base=tokens[j].replace(/^.*\//,'').replace(/^['"]|['"]$/g,'');
    var rest=tokens.slice(j+1).join(' ');
    var segNoQuote=shellMaskQuoted(seg);
    var touchesWs=!!workspace&&seg.indexOf(workspace)>=0;
    var apkLike=/\.(apk|dex|arsc)\b|AndroidManifest\.xml/.test(seg);
    var tmpOnly=function(tok){var t=String(tok||'').replace(/^['"]|['"]$/g,'');
      if(t.indexOf('..')>=0)return false; /* 与 Java tmpOnly 同口径 */
      return t==='/tmp'||t==='/data/local/tmp'||/^(\/tmp\/|\/data\/local\/tmp\/)/.test(t)};
    var lastTok=tokens[tokens.length-1];
    if((base==='pm'||(base==='cmd'&&/^package\b/.test(rest)))&&
       /\b(install|uninstall|clear|enable|disable|grant|revoke|set-install|suspend|unsuspend|hide|unhide|set-permission-flags|create-user|remove-user|compile|trim-caches|set-home-activity|reconcile|install-create|install-write|install-commit|install-abandon|set-installer|set-staged-installer|snapshot|rollback)/.test(rest))
      return 'pm/cmd package 安装或改包状态命令（'+seg.slice(0,80)+'）';
    if(base==='am'&&/^(broadcast|startservice|start-foreground-service|instrument|send-trim-memory|profile|dumpheap|set-debug-app|clear-debug-app|monitor|track-associations|to-uri|to-intent-uri|switch-user|start-user|stop-user|get-current-user)\b/.test(rest)&&!/^get-current-user\b/.test(rest))
      return 'am 广播/服务/调试等改状态命令（注入模式只放行 force-stop/kill/start）';
    if(base==='cmd'&&/^(appops\s+(set|reset)|deviceidle\s+(whitelist\s*[+-]|enable|disable|force-idle|unforce|step)|wifi\s+set-|power\b|statusbar\b|notification\s+post|role\s+(add|remove|clear)|clipboard\b|input\b|activity\b|window\b|display\b|thermalservice\b|jobscheduler\s+(schedule|trigger|cancel)|alarm\s+set|settings\b)/.test(rest))
      return 'cmd 改系统/应用状态命令（注入模式不放行）';
    if(base==='content'&&/^(insert|update|delete|call)\b/.test(rest))
      return 'content 写数据命令（注入模式不放行）';
    if(['rm','mv','cp','rsync','install','ln','shred'].indexOf(base)>=0){
      /* cp/rsync 读工作区写临时目录是只读分析，放行；mv/rm 触及工作区仍拦 */
      var tdir=null;
      var gnuTarget=['cp','mv','install','ln'].indexOf(base)>=0;
      for(var ti=j+1;ti<tokens.length;ti++){
        if(!gnuTarget)break; /* rsync -t 是保留时间、rm/shred 无 -t 目标 */
        if(tokens[ti]==='-t'||tokens[ti]==='--target-directory')tdir=tokens[ti+1];
        else if(/^--target-directory=/.test(tokens[ti]))tdir=tokens[ti].slice(19);
        else if(/^-[a-zA-Z]*t.+$/.test(tokens[ti]))tdir=tokens[ti].replace(/^-[a-zA-Z]*t/,'');
      }
      if(tdir&&!tmpOnly(tdir))return base+' -t 写非临时目录（'+tdir+'）';
      /* cp/rsync 目标以 -t 为准（无 -t 看 lastTok）：cp -t /tmp ws/x 是
       * 读工作区写临时目录，旧判定看 lastTok=源文件误拦 */
      var destTok=tdir||lastTok;
      if(wsContext&&['mv','install','ln'].indexOf(base)>=0){
        var srcToks=tokens.slice(j+1).filter(function(x){
          return x[0]!=='-'&&x!==destTok});
        if(srcToks.some(function(x){var u=segUnq(x);
          return u.indexOf('$')>=0||u[0]!=='/'}))
          return base+' 在 cd/for 工作区上下文中用相对/变量源,注入模式不放行';
      }
      if((base==='cp'||base==='rsync')&&tmpOnly(destTok))continue;
      if(touchesWs||apkLike)return base+' 触及工作区/APK 文件（'+seg.slice(0,80)+'）';
      if(!tmpOnly(destTok))return base+' 写非临时路径（注入模式只允许写 /tmp 或 /data/local/tmp）';
      continue;
    }
    if(['mkdir','touch','rmdir','chmod','chown','chattr'].indexOf(base)>=0){
      if(touchesWs||apkLike||!tmpOnly(lastTok))
        return base+' 修改文件/权限（注入模式只允许临时目录）';
      continue;
    }
    if((base==='sed'||base==='perl'||base==='ruby')&&/(^|\s)-[a-zA-Z]*i/.test(rest))
      return base+' -i 原地改文件';
    if(base==='dd'&&/\bof=/.test(rest))return 'dd 写文件（of=）';
    if(base==='tee'&&tokens.slice(j+1).some(function(t){return t[0]!=='-'&&t!=='/dev/null'}))return 'tee 写文件';
    if(base==='truncate')return 'truncate 改文件大小';
    if(base==='unzip'&&!/(^|\s)-[a-zA-Z]*[lp]/.test(rest))return 'unzip 解包写文件（只读请用 unzip -l/-p）';
    if(['zip','jar','apksigner','zipalign','apktool','baksmali','smali','d8','dx'].indexOf(base)>=0){
      if(base==='jar'&&/(^|\s)-?[a-zA-Z]*t/.test(rest))continue;
      return base+' 打包/改包工具';
    }
    if((base==='aapt'||base==='aapt2')&&!/(^|\s)(dump|list|version)\b/.test(rest))
      return base+' 非只读子命令（只允许 dump/list）';
    if(base==='curl'&&/(^|\s)(-o|-O|--output|--remote-name)\b/.test(rest))return 'curl 下载写文件';
    if(base==='wget'&&!/(-O\s*-|--output-document[= ]-)/.test(rest))return 'wget 下载写文件';
    if(['python','python3','node','perl','ruby','php'].indexOf(base)>=0&&
       /(^|\s)-[ce]\b/.test(seg)&&
       /\b(open|write|unlink|remove|rename|mkdir|rmdir|system|popen|exec|spawn|writeFile|createWriteStream)\b/.test(seg))
      return base+' 内联脚本含写文件/执行系统命令操作';
    if(base==='settings'&&/(^|\s)(put|delete|reset)\b/.test(rest))return 'settings put/delete/reset 改系统设置';
    if(['setprop','mount','reboot','svc'].indexOf(base)>=0)return base+' 改系统状态';
    if(base==='eval'){
      var er=injectShellBlockReason(rest.replace(/^['"]|['"]$/g,''),workspace,tapeEff,depth+1);
      if(er)return er;
    }
    if(['sh','bash','ash','su','dash','mksh','ksh','zsh','fish',
        'csh','tcsh'].indexOf(base)>=0){ /* v4.2.10 K2 名单外套壳补齐 */
      /* -c/--command 内层递归，继承本段生效 TAPE（前缀赋值/env
       * 清除已计入 tapeEff，v4.2.9 J1 与 Java 同口径） */
      for(var ti3=j+1;ti3<tokens.length;ti3++){
        var tt3=segUnq(tokens[ti3]),body3=null;
        if(tt3==='--command')body3=segUnq(tokens[ti3+1]);
        else if(tt3.indexOf('--command=')===0)body3=tt3.slice(10);
        else if(/^-[a-zA-Z]*c/.test(tt3)){
          var cAt3=tt3.indexOf('c',1);
          body3=cAt3+1<tt3.length?tt3.slice(cAt3+1)
            :segUnq(tokens[ti3+1]);
        }
        if(body3!=null){
          var sr=injectShellBlockReason(body3,workspace,tapeEff,depth+1);
          if(sr)return sr;
          break;
        }
        if(tt3[0]!=='-'&&base!=='su')break; /* sh 脚本文件，Java 更严兜底 */
      }
    }
    if(base==='tar'){
      /* 与 Java InjectGuard tarBlockReason 同口径（v4.2.7 H2）：
       * 远程归档 [user@]host:path 执行远程 shell，只读 list 也不例外；
       * --force-local 与本地冒号路径（./a:b、/path/a:b、转义冒号）放行。
       * 写模式/执行选项仍由 Java 桥兜底更严判定。 */
      var unq=function(t){return String(t||'').replace(/^['"]|['"]$/g,'')};
      var remote=function(v){v=unq(v);if(!v||v==='-')return false;
        if(v[0]==='[')return v.indexOf(']:')>0;
        var idx=v.indexOf(':');if(idx<=0||v[idx-1]==='\\')return false;
        var host=v.slice(0,idx);
        return host.indexOf('/')<0&&/^[A-Za-z0-9._@%+-]+$/.test(host)};
      var forceLocal=tokens.slice(j+1).some(function(t){t=unq(t);
        if(t.indexOf('--')!==0)return false;
        var n=t.slice(2).split('=')[0];
        return n.length>=5&&'force-local'.indexOf(n)===0});
      var hasFile=false;
      if(!forceLocal){
        for(var ti2=j+1;ti2<tokens.length;ti2++){
          var tt=unq(tokens[ti2]);
          if(tt==='--')break;
          if(ti2===j+1&&/^[a-zA-Z]+$/.test(tt)){
            var argIdx=0;
            for(var k2=0;k2<tt.length;k2++){
              if('bfCTXLgKNV'.indexOf(tt[k2])>=0){
                if(tt[k2]==='f'){hasFile=true;
                  if(remote(tokens[j+2+argIdx]))
                    return 'tar 远程归档 host:path 执行远程 shell（本地冒号路径请用 ./ 或 --force-local）';}
                argIdx++;
              }
            }
            continue;
          }
          if(tt.indexOf('--')===0&&tt.length>2){
            var nm=tt.slice(2),hv=nm.indexOf('=')>=0;
            if(hv)nm=nm.slice(0,nm.indexOf('='));
            if(nm&&'file'.indexOf(nm)===0){
              hasFile=true;
              var fv=hv?tt.slice(tt.indexOf('=')+1):tokens[ti2+1];
              if(remote(fv))
                return 'tar 远程归档 host:path 执行远程 shell（本地冒号路径请用 ./ 或 --force-local）';
            }
            continue;
          }
          if(tt[0]==='-'&&tt.length>1){
            for(var k3=1;k3<tt.length;k3++){
              var c3=tt[k3];
              if('cxruAdIF'.indexOf(c3)>=0)break;
              if(c3==='f'){
                hasFile=true;
                var fv2=k3+1<tt.length?tt.slice(k3+1):tokens[ti2+1];
                if(remote(fv2))
                  return 'tar 远程归档 host:path 执行远程 shell（本地冒号路径请用 ./ 或 --force-local）';
                break;
              }
              if('CTXbL'.indexOf(c3)>=0||!/^[A-Za-z0-9]$/.test(c3))break;
            }
          }
        }
        /* TAPE=host:path 且无 -f：GNU tar 用 TAPE 作归档名执行远程
         * shell（v4.2.8 I1）；显式 -f 覆盖 TAPE、本地值放行。 */
        if(!hasFile&&remote(tapeEff))
          return 'tar 经 TAPE 环境变量远程归档 host:path 执行远程 shell（本地归档请显式 -f 或 --force-local）';
      }
    }
    if(touchesWs&&['cat','grep','ls','head','tail','wc','md5sum','sha256sum','file','stat','find','du','strings','xxd','od','hexdump','logcat','dumpsys','getprop','ps','pidof','am','echo','printf','true','false','test','['].indexOf(base)<0&&segNoQuote.indexOf(workspace)>=0)
      return base+' 触及工作区且不在只读名单';
  }
  return '';
}
/* 工具执行前拦截判定（纯函数）：返回 '' 放行，否则为明示原因 */
function modeToolBlockReason(name,args,mode,ws){
  if(!isInjectMode(mode))return '';
  name=String(name||'');
  if(name.indexOf('mcp__')===0)
    return '当前任务是插件注入模式（不改包），MCP 工具 '+name+' 能力未知，已拦截；要改包请切回改包模式后发新任务';
  if(INJECT_BLOCKED_TOOLS[name])
    return '当前任务是插件注入模式（不改包），工具 '+name+' 已拦截。注入请用 lsposed_plugin_save 生成插件配置；要改包请切回改包模式后发新任务';
  if(name==='run_command'){
    var r=injectShellBlockReason(args&&args.cmd,ws===undefined?wsPath:ws);
    if(r)return '当前任务是插件注入模式（不改包），run_command 已拦截：'+r+
      '。只读命令（cat/grep/logcat/am force-stop 等）可继续；要改包请切回改包模式后发新任务';
  }
  return '';
}
function modeToolAllowed(name,args,mode,ws){return !modeToolBlockReason(name,args,mode,ws)}
function filterToolsForMode(tools,mode){
  if(!isInjectMode(mode))return (tools||[]).slice();
  return (tools||[]).filter(function(t){
    return t&&t.function&&!modeToolNameBlocked(t.function.name)});
}
function workModeSystemPrompt(mode){
  if(isInjectMode(mode))return '当前任务工作模式：插件注入模式（不改包，本任务内锁定，运行中切换只影响下一个任务）。'+
  '目标 APK 不修改、不重打包、不重装。工坊本身是 LSPosed 模块：用户在 LSPosed 启用工坊并勾选目标应用作用域后，插件配置注入目标进程工作。'+
  '流程：先用 dex_search/dex_index/dex_xref/analyze/manifest_info 只读定位目标类与方法 → 用 lsposed_plugin_save 生成/更新插件配置（探针 probe、方法日志 method_log 填 cls+method，或屏幕提示 toast 填 text 提示文字默认注入成功，或运行时探针 ui_probe（控件树+性能快照写日志）；target 填目标包名）→ 提醒用户强停并重启目标应用 → 用 lsposed_probe_log 看 BRIDGE_OK/INJECTED/HOOK_FAIL 日志确认注入；日志带时间标注，无新行或时间不明不得宣称注入成功。'+
  '改包类工具（write_file/replace_text/pack_apk/install_apk/manifest_edit/dex_replace_string 等）、MCP 工具已被系统拦截，run_command 只允许只读命令（写文件重定向、rm/mv/cp 写工作区、pm install、sed -i、解包打包等会被拦截并明示原因）；拦截在前端与 Java 桥层双重执行（任务模式随桥调用传给 Java），但 shell 判定是启发式而非沙箱，不要尝试绕过，也不要建议改包；用户要改包时请他切回改包模式发新任务。'+
  '插件能力边界如实说明：插件类型有探针、方法日志、method_hook、toast、ui_probe（只读控件树/性能快照）、recorder 悬浮窗录制与 ui_rule 录制规则；悬浮窗录制流程：lsposed_plugin_save type=recorder target=目标包名建录制插件→用户重启目标，顶部控制条点开始、正常操作（关闭/跳过按钮直接点生成自动点击，广告本体先点再点标记生成隐藏规则）、点结束→recorder_import action=preview 预览每步置信、generate 生成 ui_rule（默认影子试跑只描边不执行，确认 RECORDER_SHADOW 命中正确后才改 shadow=0 正式执行）；选择器四维评分（唯一/稳定/语义/位置最后），低置信步默认禁用，命中多/零停步，版本指纹不一致降影子，密码不录，Flutter/自绘只有坐标低置信须确认，宁可停下不乱点，不要宣称已自动执行。'+
  'method_hook 可记录参数并按规格改返回值（return_value）、改写参数（arg_rewrite 如 0=boolean:true，调用原方法前替换对应下标参数）、置 this 字段（field_set 如 couldReward=boolean:true，方法被调用时先置字段再走原逻辑，静态方法置静态字段）；值规格 boolean/int/long/float/double/byte/short/char/string/null，类型不符/字段不存在不执行并打 HOOK_FAIL。注意：字段置位与参数改写都以被 Hook 方法被调用为前提，方法从不被调用时不会触发，应选链路上必经的方法（如 onClose）挂 field_set/arg_rewrite；不能任意改逻辑、不能阻止第三方 Activity 启动，超出能力时明示做不到，不要假装已实现。'+
  '选定应用后工坊会检测作用域并在未勾选时右上角弹窗一键勾选（框架确认框需用户确认）；未弹窗时引导用户重选应用触发检测或在 LSPosed 手动勾。'+
  '双向同步：你新建/启停/删除的插件会同步显示在插件中心（按目标包分组，用户可用开关打开/关闭、整组开关、搜索）；用户在插件中心改的开关你用 lsposed_plugin_list 能读到最新状态（分组报已打开/已关闭数）。保存结果若报同步失败/partial/file_only，不得宣称已生效，先点插件中心「重试同步」并确认 LSPosed 模块总开关已启用。';
  return '当前任务工作模式：改包模式（本任务内锁定）。修改工作区 APK 内容后打包签名并重新安装，走改→pack_apk→install_apk 闭环。'+
  '插件中心与 lsposed_plugin_* 工具也可用于查看/管理已有插件；如用户不想改包、想靠 LSPosed 插件注入，请他切到插件注入模式发新任务，不要在改包模式里生成插件配置冒充注入。';
}
function aiChatUrl(base){var b=String(base||'').trim().replace(/\/+$/,'');
  return /\/chat\/completions$/i.test(b)?b:b+'/chat/completions'}
function updateTargetBar(){
  var has=!!(current&&(current.pkg||wsPath));
  $('targetName').textContent=has?(current.name||current.pkg):'未选择分析应用';
  $('targetPkg').textContent=has?(((knownPkg()||'包名待分析校正'))+(wsPath?' · 工作区 '+wsPath:'')):'点「选择应用」选应用，或在文件管理器/微信里把 APK 分享到工坊直接打开';
  if(has)$('targetIco').textContent=(current.name||current.pkg).slice(0,1);else $('targetIco').innerHTML=icon('phone');
  $('targetBtn').textContent=has?'切换应用':'选择应用';
  $('targetClear').style.display=has?'':'none';
  loadProjectMemoryUi();renderProjectPlan();
}
/* 选定应用后检测 LSPosed 作用域勾选：未勾右上角弹一键勾选；
 * service 未连接明示先启用模块，不假报未勾选。 */
var lspScopePkg='',lspScopePendingPkg='';
function hideLspScopePop(){var el=$('lspScopePop');if(el)el.style.display='none';lspScopePkg=''}
function checkLspScope(){
  var pkg=knownPkg();
  if(!pkg||!B||!B.lsposedScopeStatus){hideLspScopePop();return}
  var st;try{st=JSON.parse(String(B.lsposedScopeStatus(pkg)))}catch(e){hideLspScopePop();return}
  if(knownPkg()!==pkg){hideLspScopePop();return}
  var el=$('lspScopePop'),tx=$('lspScopeText'),btn=$('lspScopeBtn');
  if(!el||!tx||!btn)return;
  var state=st.state||(st.checked?'checked':(st.connected?'unchecked':'disconnected'));
  if(state==='checked'){lspScopePendingPkg='';hideLspScopePop();return}
  lspScopePkg=pkg;btn.disabled=false;
  if(state==='unknown'){
    tx.textContent='LSPosed 作用域状态未知：'+(st.error||'检测失败')+'。可重试检测，或在 LSPosed 手动确认 '+pkg+'。';
    btn.textContent='重试检测';btn.onclick=checkLspScope;
  }else if(state==='disconnected'||!st.connected){
    tx.textContent='LSPosed 尚未连接（可能模块未启用或框架未就绪）：先在 LSPosed 启用「APK AI 工坊」模块，连接后会自动检测 '+pkg+'。';
    btn.textContent='知道了';btn.onclick=hideLspScopePop;
  }else if(lspScopePendingPkg===pkg){
    tx.textContent='已请求勾选「'+(current&&current.name||pkg)+'」('+pkg+')，等待框架确认…';
    btn.textContent='等待框架确认…';btn.disabled=true;btn.onclick=null;
  }else{
    tx.textContent='「'+(current&&current.name||pkg)+'」('+pkg+') 还没勾选 LSPosed 作用域，插件注入不会生效。';
    btn.textContent='一键勾选';btn.onclick=lspScopeRequest;
  }
  el.style.display='block';
}
function lspScopeRequest(){
  if(!lspScopePkg||lspScopePkg!==knownPkg()){hideLspScopePop();checkLspScope();return}
  if(lspScopePendingPkg===lspScopePkg)return;
  if(!B||!B.lsposedScopeRequest)return;
  var pkg=lspScopePkg,r;
  try{r=String(B.lsposedScopeRequest(pkg))}catch(e){toast('请求勾选失败：'+((e&&e.message)||e));checkLspScope();return}
  toast(r.replace(/^(OK|ERROR):\s*/,''));
  if(r.indexOf('OK 已勾选')===0){lspScopePendingPkg='';hideLspScopePop()}
  else if(r.indexOf('OK ')===0){lspScopePendingPkg=pkg;checkLspScope();
    setTimeout(function(){if(lspScopePendingPkg===pkg){lspScopePendingPkg='';checkLspScope()}},60000)}
  else checkLspScope();
}
window.__lspScopeEvent=function(ok,pkg,msg){
  if(lspScopePendingPkg===pkg)lspScopePendingPkg='';
  if(pkg!==knownPkg()){toast((ok?'作用域已勾选：':'勾选未完成：')+pkg+(ok?'':' '+(msg||'已取消')));return}
  if(ok){checkLspScope();
    var el=$('lspScopePop');
    if(!el||el.style.display==='none')toast('作用域已勾选：'+pkg+'，重启目标后看 BRIDGE_OK 日志确认注入');
    else toast('框架已批准但复查未确认勾选：'+pkg+'，请看弹窗状态')}
  else{toast('勾选未完成：'+(msg||'已取消')+'（可重试一键勾选，或在 LSPosed 手动勾选 '+pkg+'）');checkLspScope()}
};
function clearTarget(){
var gate=manualGateReason('清除目标');if(gate){toast(gate);return false}
if(typeof stopLogTailUi==='function')stopLogTailUi();
  if(typeof confirmDiscardEditor==='function'&&!confirmDiscardEditor('清除目标'))return false;
  wsGen++;fileGen++;mfGen++;current=null;report=null;reportForWs='';wsPath='';curDir='';
  if(typeof resetEditorState==='function')resetEditorState();else editPath='';
  if(typeof mfOrig!=='undefined')mfOrig=null;
  if(typeof mfClearInputs==='function')mfClearInputs();
  var mfi=$('mfInfo');if(mfi)mfi.textContent='先打开工作区';
  var mfr=$('mfResult');if(mfr)mfr.textContent='';
  var rp=$('report');if(rp)rp.textContent='暂无报告，先打开工作区';
  var ec=$('editorCard');if(ec)ec.style.display='none';
  if(typeof lastSnapId!=='undefined'){lastSnapId='';if(typeof lastSnapWs!=='undefined')lastSnapWs=''}
hideLspScopePop();updateTargetBar();toast('已清除分析目标');return true}
function sanitizeApps(v){if(!Array.isArray(v))return[];
return v.filter(function(a){return isObj(a)&&typeof a.name==='string'&&typeof a.pkg==='string'&&a.pkg})
.map(function(a){return {name:a.name,pkg:a.pkg,path:strOr(a.path),
splits:Array.isArray(a.splits)?a.splits.filter(function(x){return typeof x==='string'}):[]}})}
function sanitizeProjects(v){if(!Array.isArray(v))return[];
return v.filter(function(x){return isObj(x)&&typeof x.name==='string'&&typeof x.path==='string'&&x.path})
.map(function(x){return {name:x.name,path:x.path,size:+x.size||0,snapshots:+x.snapshots||0}})}
function openPicker(){
$('pickerScrim').style.display='block';$('picker').style.display='block';
renderPicker();
function redraw(){if($('picker').style.display==='block')renderPicker()}
if(typeof refreshProjectsAsync==='function')refreshProjectsAsync(redraw);
if(B&&!apps.length&&typeof refreshAppsAsync==='function')refreshAppsAsync(redraw);
}
function closePicker(){$('pickerScrim').style.display='none';$('picker').style.display='none'}
function renderPicker(){
  var q=($('pickerSearch').value||'').toLowerCase();
   var ps=projectsCache.filter(function(p){return!q||p.name.toLowerCase().indexOf(q)>=0});
  renderIncremental($('pickerProjects'),ps,function(p){
    var row=document.createElement('div');row.className='app-row';
    row.innerHTML='<div class="app-ico">'+icon('folder')+'</div><div class="grow"><b>'+esc(p.name)+'</b><span class="pkg">'+esc(p.path)+'</span></div>';
    row.onclick=function(){pickerProject(p.path,p.name)};return row},ps.length?'':projectsStateHtml(q),q);
  var list=filterApps(q);
  renderIncremental($('pickerApps'),list,function(x){return appRow(x,pickerApp)},list.length?'':appsStateHtml(),q);
}
function pickerApp(i){closePicker();returnToChat=true;openApp(i)}
function pickerProject(path,name){closePicker();returnToChat=true;openProject(path,name)}
function pickerPickFile(){closePicker();returnToChat=true;pickFromSystem()}
function pickerOpenPath(){var p=$('pickerPath').value.trim();if(!p){toast('先填 APK 路径');return}closePicker();returnToChat=true;$('apkPath').value=p;openByPath()}
function $(id){return document.getElementById(id)}
function icon(name){return '<svg class="i" aria-hidden="true"><use href="#i-'+name+'"/></svg>'}
var _debounceTimers={};
function debounced(key,fn,ms){clearTimeout(_debounceTimers[key]);
  _debounceTimers[key]=setTimeout(function(){delete _debounceTimers[key];fn()},ms||150)}
/* 统一空/加载/错误态：固定最小高度，状态切换时列表区不跳动 */
function stateHtml(kind,text,retry){
  return '<div class="state state-'+kind+'"'+(kind==='error'?' role="alert"':'')+'><span>'+esc(text)+'</span>'+
    (retry?'<button class="ghost" onclick="'+retry+'">重试</button>':'')+'</div>'}
/* 长列表增量渲染：首屏只挂一页，哨兵接近视口再追加下一页；同一容器
 * 重渲染时断开旧观察者。旧 WebView 无 IntersectionObserver 时一次挂
 * LIST_FALLBACK 条并明示截断。 */
var LIST_PAGE=40,LIST_FALLBACK=500,_listObservers={},_listShown={};
/* sig 相同（同目录/同搜索词）的重渲染保留已展开的行数，页面不回缩跳动 */
function renderIncremental(host,items,build,head,sig){
  var key=host.id;if(_listObservers[key]){_listObservers[key].disconnect();delete _listObservers[key]}
  var io=typeof IntersectionObserver==='function',at=0,first=io?LIST_PAGE:LIST_FALLBACK;
  var was=_listShown[key],shown=_listShown[key]={sig:sig,at:0},start=was&&was.sig===sig?Math.max(first,was.at):first;
  host.innerHTML=(head||'')+(!io&&items.length>first?'<div class="small">共 '+items.length+' 项，只显示前 '+first+'（已截断显示）</div>':'');
  function page(n){
    var frag=document.createDocumentFragment?document.createDocumentFragment():host;
    items.slice(at,at+n).forEach(function(x){frag.appendChild(build(x))});
    at=shown.at=Math.min(items.length,at+n);if(frag!==host)host.appendChild(frag)}
  page(io?start:first);if(!io||at>=items.length)return;
  var more=document.createElement('div');more.className='list-more small';host.appendChild(more);
  function mark(){more.textContent='已显示 '+at+' / '+items.length}
  mark();
  var ob=_listObservers[key]=new IntersectionObserver(function(es){
    if(!es.some(function(e){return e.isIntersecting}))return;
    host.removeChild(more);page(first);
    ob.unobserve(more);
    if(at>=items.length){ob.disconnect();delete _listObservers[key];return}
    host.appendChild(more);mark();ob.observe(more);
  },{root:host.closest('.list-scroll,#picker'),rootMargin:'600px'});
  ob.observe(more);
}
function pageOn(p){var e=$('page-'+p);return !!e&&e.classList.contains('on')}
function appRow(x,onOpen){
  var row=document.createElement('div');row.className='app-row';
  row.innerHTML='<div class="app-ico">'+esc(x.a.name.slice(0,1))+'</div><div class="grow"><b>'+esc(x.a.name)+
    '</b><span class="pkg">'+esc(x.a.pkg)+'</span></div>';
  row.onclick=function(){onOpen(x.i)};return row}
function projectsStateHtml(q){return !B?stateHtml('empty','浏览器预览模式无工作区')
  :projectsState==='loading'?stateHtml('loading','工作区列表加载中…')
  :projectsState==='error'?stateHtml('error','工作区列表读取失败（不是没有工作区）','renderProjects()')
  :stateHtml('empty',q?'没有匹配工作区':'暂无项目，选一个应用开始')}
function appsStateHtml(){return !B?stateHtml('empty','浏览器预览模式无应用列表')
  :appsState==='loading'?stateHtml('loading','应用列表加载中…')
  :appsState==='error'?stateHtml('error','应用列表读取失败（不是没有应用）','refreshAppsAsync()')
  :stateHtml('empty','没有匹配应用')}
var toastTimer=null;
function toast(t){var el=$('toast');if(!el)return;t=String(t==null?'':t);
el.textContent=t.length>220?t.slice(0,220)+'…（共 '+t.length+' 字，已截断显示）':t;
el.style.display='block';el.onclick=function(){el.style.display='none'};
if(toastTimer)clearTimeout(toastTimer);
toastTimer=setTimeout(function(){el.style.display='none'},Math.min(6000,2600+t.length*20))}
function capChatDom(){
  var e=$('chatLog');if(!e||!e.children||!e.removeChild)return;
  // 上限清理不删在用元素：在途回答气泡、Agent 状态行、以及带按钮的
  // 暂停/待恢复卡（Agent 运行中或有待恢复任务时），否则暂停按钮被删任务卡死。
  function keep(el){
    if(typeof activeReq!=='undefined'&&activeReq&&el===activeReq.el)return true;
    var run=(typeof agentRun!=='undefined')?agentRun:null;
    if(run&&el===run.statusEl)return true;
    if((run||pendingTask())&&el.querySelector&&el.querySelector('button'))return true;
    return false}
  while(e.children.length>240){
    var idx=-1;
    for(var i=0;i<e.children.length;i++){if(!keep(e.children[i])){idx=i;break}}
    if(idx<0)break; // 全是受保护元素就不删，宁可暂时超上限
    e.removeChild(e.children[idx]);
  }
}
var chatSink={set html(v){var e=$('chatLog');
  if(e.insertAdjacentHTML)e.insertAdjacentHTML('beforeend',v);else e.innerHTML+=v;
  capChatDom()}};
function showDiff(path,a,b,label){
  var x=String(a).split('\n'),y=String(b).split('\n'),p=0,q=0;
  while(p<x.length&&p<y.length&&x[p]===y[p])p++;
  while(q<x.length-p&&q<y.length-p&&x[x.length-1-q]===y[y.length-1-q])q++;
  var xm=x.slice(p,x.length-q),ym=y.slice(p,y.length-q);
  var ops=[],delN=0,addN=0;
  if(xm.length*ym.length<=4000000){
    // 中间段 LCS 真行级 diff（上限 2000x2000 防卡死）
    var dp=[];for(var i=0;i<=xm.length;i++){dp.push(new Int32Array(ym.length+1))}
    for(var i2=xm.length-1;i2>=0;i2--)for(var j=ym.length-1;j>=0;j--)
      dp[i2][j]=xm[i2]===ym[j]?dp[i2+1][j+1]+1:Math.max(dp[i2+1][j],dp[i2][j+1]);
    var a2=0,b2=0;
    while(a2<xm.length&&b2<ym.length){
      if(xm[a2]===ym[b2]){ops.push([' ',xm[a2]]);a2++;b2++}
      else if(dp[a2+1][b2]>=dp[a2][b2+1]){ops.push(['-',xm[a2]]);delN++;a2++}
      else{ops.push(['+',ym[b2]]);addN++;b2++}}
    while(a2<xm.length){ops.push(['-',xm[a2++]]);delN++}
    while(b2<ym.length){ops.push(['+',ym[b2++]]);addN++}
  }else{
    xm.forEach(function(s){ops.push(['-',s]);delN++});
    ym.forEach(function(s){ops.push(['+',s]);addN++});
  }
  var changed=ops.filter(function(o){return o[0]!==' '});
  var shown=changed.slice(0,200);
  var rows=shown.map(function(o){
    return '<div class="'+(o[0]==='-'?'del':'add')+'">'+o[0]+' '+esc(o[1])+'</div>'}).join('');
  var trunc=changed.length>200?'<div class="small">…（只显示前 200 行变更，diff 已截断：删 '+delN+' 行、增 '+addN+' 行）</div>':'';
  var big=xm.length*ym.length>4000000?'<div class="small">变更段过大，未做行级对齐，整段删/增显示</div>':'';
  chatSink.html='<details class="diff" open><summary>'+esc(path)+'（'+esc(label||'事后记录')+'，第 '+(p+1)+' 行起，-'+delN+' +'+addN+'）</summary>'+big+rows+trunc+'</details>';
  var log=$('chatLog');
  return log&&log.lastElementChild?log.lastElementChild:null;
}
function updateDiffLabel(el,label){
  if(!el||!el.querySelector)return false;
  var s=el.querySelector('summary');if(!s)return false;
  s.textContent=String(s.textContent||'').replace(/（[^，）]*，第 /,'（'+label+'，第 ');
  return true;
}
function esc(s){return String(s==null?'':s).replace(/[&<>"']/g,function(c){
  return {'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]})}
// 轻量 Markdown 渲染（AI 回复用）：先 esc 全转义再做标记变换，原文里的 HTML/脚本一律按文本显示。
// 支持标题/粗体/斜体/行内代码/代码块/列表/引用/分隔线/表格/链接(http/https)。
function mdInline(s){
  var codes=[];
  s=s.replace(/`([^`\n]+)`/g,function(m,c){codes.push(c);return '\u0001'+(codes.length-1)+'\u0002'});
  s=s.replace(/\[([^\]\n]+)\]\((https?:\/\/[^\s)]+)\)/g,'<a href="$2" target="_blank" rel="noopener">$1</a>');
  s=s.replace(/\*\*([^*\n]+)\*\*/g,'<strong>$1</strong>');
  s=s.replace(/(^|[^*])\*([^*\n]+)\*/g,'$1<em>$2</em>');
  s=s.replace(/\u0001(\d+)\u0002/g,function(m,i){return '<code>'+codes[+i]+'</code>'});
  return s;
}
function mdLite(text){
  text=String(text==null?'':text);
  if(text.length>80000) /* 超长降级纯文本：全量 md 排版 O(n) 但 DOM 节点爆炸，明示不丢原文 */
    return '<pre class="md-pre">'+esc(text)+'</pre>'+
      '<div class="small">回复过长（'+text.length+' 字），已降级纯文本显示，原文完整保留</div>';
  var lines=esc(text).replace(/\r\n?/g,'\n').split('\n'),out=[],i=0;
  function isTableSep(l){return /^\s*\|?[\s:|-]+\|?\s*$/.test(l)&&l.indexOf('-')>=0&&l.indexOf('|')>=0}
  function cells(l){return l.trim().replace(/^\||\|$/g,'').split('|').map(function(c){return mdInline(c.trim())})}
  while(i<lines.length){
    var l=lines[i];
    if(/^\s*```/.test(l)){ // 代码块（未闭合也收尾，流式中途不丢内容）
      var buf=[];i++;
      while(i<lines.length&&!/^\s*```/.test(lines[i]))buf.push(lines[i++]);
      if(i<lines.length)i++;
      out.push('<pre class="md-pre"><code>'+buf.join('\n')+'</code></pre>');continue;
    }
    if(!l.trim()){i++;continue}
    var h=l.match(/^(#{1,6})\s+(.*)$/);
    if(h){var lv=Math.min(h[1].length+2,6);out.push('<h'+lv+' class="md-h">'+mdInline(h[2])+'</h'+lv+'>');i++;continue}
    if(/^\s*(-{3,}|\*{3,}|_{3,})\s*$/.test(l)){out.push('<hr class="md-hr">');i++;continue}
    if(l.indexOf('|')>=0&&i+1<lines.length&&isTableSep(lines[i+1])){
      var head=cells(l);i+=2;var rows=[];
      while(i<lines.length&&lines[i].indexOf('|')>=0&&lines[i].trim())rows.push(cells(lines[i++]));
      out.push('<div class="md-tablewrap"><table class="md-table"><thead><tr>'+
        head.map(function(c){return '<th>'+c+'</th>'}).join('')+'</tr></thead><tbody>'+
        rows.map(function(r){return '<tr>'+head.map(function(_,k){return '<td>'+(r[k]||'')+'</td>'}).join('')+'</tr>'}).join('')+
        '</tbody></table></div>');continue;
    }
    if(/^\s*[-*+]\s+/.test(l)){
      var items=[];
      while(i<lines.length&&/^\s*[-*+]\s+/.test(lines[i]))items.push(mdInline(lines[i++].replace(/^\s*[-*+]\s+/,'')));
      out.push('<ul class="md-list">'+items.map(function(x){return '<li>'+x+'</li>'}).join('')+'</ul>');continue;
    }
    if(/^\s*\d+[.、)]\s+/.test(l)){
      var oitems=[];
      while(i<lines.length&&/^\s*\d+[.、)]\s+/.test(lines[i]))oitems.push(mdInline(lines[i++].replace(/^\s*\d+[.、)]\s+/,'')));
      out.push('<ol class="md-list">'+oitems.map(function(x){return '<li>'+x+'</li>'}).join('')+'</ol>');continue;
    }
    if(/^\s*&gt;\s?/.test(l)){
      var qs=[];
      while(i<lines.length&&/^\s*&gt;\s?/.test(lines[i]))qs.push(mdInline(lines[i++].replace(/^\s*&gt;\s?/,'')));
      out.push('<blockquote class="md-quote">'+qs.join('<br>')+'</blockquote>');continue;
    }
    var para=[mdInline(l)];i++;
    while(i<lines.length&&lines[i].trim()&&!/^(#{1,6})\s+/.test(lines[i])&&
          !/^\s*([-*+]\s+|\d+[.、)]\s+|```|&gt;)/.test(lines[i])&&
          !(lines[i].indexOf('|')>=0&&i+1<lines.length&&isTableSep(lines[i+1])))
      para.push(mdInline(lines[i++]));
    out.push('<p class="md-p">'+para.join('<br>')+'</p>');
  }
  return out.join('');
}
function fmtSize(n){return n>1048576?(n/1048576).toFixed(1)+' MB':n>1024?Math.round(n/1024)+' KB':n+' B'}
/* ---- 迭代6 编辑器语法高亮（smali/java/xml/json）----
 * 安全口径：对原文分词、每个 token 单独 esc 后拼 <span>，绝不先转义再
 * 正则替换（会把 &amp; 里的 amp 当标识符之类）。不变量：去掉 span 标签
 * 并反转义后与原文逐字一致（测试覆盖 <script>/&/引号样本）。
 * 未知扩展名一律 plain（只转义），不猜语言误染。超大文件降级 plain 并
 * 明示 capped，防分词卡死编辑器。 */
var HL_MAX_CHARS=300000;
function editorLangOf(path){
  var p=String(path||'').toLowerCase();
  if(/\.smali$/.test(p))return 'smali';
  if(/\.(java|kt|kts)$/.test(p))return 'java';
  if(/\.(xml|axml)$/.test(p))return 'xml';
  if(/\.(json|jsonl)$/.test(p))return 'json';
  return 'plain';
}
var HL_RULES={
  java:[
    [/\/\*[\s\S]*?(?:\*\/|$)/y,'hl-com'],
    [/\/\/[^\n]*/y,'hl-com'],
    [/"(?:\\.|[^"\\\n])*(?:"|$)/y,'hl-str'],
    [/'(?:\\.|[^'\\\n])*(?:'|$)/y,'hl-str'],
    [/@[A-Za-z_$][\w$]*/y,'hl-ann'],
    [/\b(?:abstract|assert|boolean|break|byte|case|catch|char|class|const|continue|default|do|double|else|enum|extends|final|finally|float|for|goto|if|implements|import|instanceof|int|interface|long|native|new|package|private|protected|public|return|short|static|strictfp|super|switch|synchronized|this|throw|throws|transient|try|void|volatile|while|var|record|sealed|permits|yield|fun|val|object|companion|when|is|in|out|data|lateinit|suspend|override|internal|open|null|true|false)\b/y,'hl-kw'],
    [/\b(?:0[xX][0-9a-fA-F_]+|0[bB][01_]+|\d[\d_]*(?:\.\d[\d_]*)?(?:[eE][+-]?\d+)?)[fFdDlL]?\b/y,'hl-num'],
    [/\b[A-Z][\w$]*/y,'hl-type'],
    [/[A-Za-z_$][\w$]*(?=\s*\()/y,'hl-fn']
  ],
  smali:[
    [/#[^\n]*/y,'hl-com'],
    [/"(?:\\.|[^"\\\n])*(?:"|$)/y,'hl-str'],
    [/\.(?:class|super|implements|source|field|method|end|registers|locals|param|prologue|line|local|restart|annotation|subannotation|enum|array-data|packed-switch|sparse-switch|catch|catchall|throws|inner|member|system|runtime|build|visible|invisible)\b/y,'hl-dir'],
    [/L[\w$]+(?:\/[\w$]+)*;/y,'hl-type'],
    [/:[A-Za-z_$][\w$]*/y,'hl-label'],
    [/\b(?:public|private|protected|static|final|synthetic|bridge|varargs|native|abstract|strictfp|transient|volatile|enum|interface|annotation|constructor|declared-synchronized|system|runtime|build)\b/y,'hl-kw'],
    [/\b(?:const(?:-\w+)*|invoke-(?:virtual|static|direct|super|interface|polymorphic|custom)(?:\/range)?|move(?:-\w+)*|return(?:-\w+)?|if-(?:eq|ne|lt|ge|gt|le|eqz|nez|ltz|gez|gtz|lez)|goto(?:\/\d+)?|new-instance|new-array|filled-new-array(?:\/range)?|check-cast|instance-of|array-length|aget(?:-\w+)?|aput(?:-\w+)?|iget(?:-\w+)?|iput(?:-\w+)?|sget(?:-\w+)?|sput(?:-\w+)?|add-\w+|sub-\w+|mul-\w+|div-\w+|rem-\w+|and-\w+|or-\w+|xor-\w+|shl-\w+|shr-\w+|ushr-\w+|neg-\w+|not-\w+|cmp(?:l|g)?-\w+|monitor-(?:enter|exit)|throw|nop|packed-switch|sparse-switch|fill-array-data|execute-inline)\b/y,'hl-op'],
    [/\b[vp]\d+\b/y,'hl-reg'],
    [/-?\b0[xX][0-9a-fA-F]+[lL]?\b|-?\b\d+(?:\.\d+)?[fFdDlL]?\b/y,'hl-num']
  ],
  xml:[
    [/<!--[\s\S]*?(?:-->|$)/y,'hl-com'],
    [/<!\[CDATA\[[\s\S]*?(?:\]\]>|$)/y,'hl-str'],
    [/<\?[\s\S]*?(?:\?>|$)/y,'hl-dir'],
    [/<!DOCTYPE[^>]*>?/iy,'hl-dir'],
    [/<\/?[A-Za-z_][\w.:-]*/y,'hl-tag'],
    [/\/?>/y,'hl-tag'],
    [/[A-Za-z_][\w.:-]*(?=\s*=)/y,'hl-attr'],
    [/"[^"\n]*"|'[^'\n]*'/y,'hl-str'],
    [/&(?:#\d+|#x[0-9a-fA-F]+|[A-Za-z]+);/y,'hl-num']
  ],
  json:[
    [/"(?:\\.|[^"\\\n])*(?:"|$)(?=\s*:)/y,'hl-key'],
    [/"(?:\\.|[^"\\\n])*(?:"|$)/y,'hl-str'],
    [/-?\b\d+(?:\.\d+)?(?:[eE][+-]?\d+)?\b/y,'hl-num'],
    [/\b(?:true|false|null)\b/y,'hl-kw']
  ]
};
/* 高亮性能：按首字符分发候选规则 + 普通文本整段吞并，不再逐字试全部
 * 规则（旧版长文件每字跑 8-9 条 sticky 正则，近 O(n·规则) 且 span 爆炸）。
 * 超限降级：字符数/行数/token 数任一超限 -> plain + capped 明示。 */
var HL_MAX_LINES=8000,HL_MAX_TOKENS=60000;
function hlCandidates(lang,c){
  var word=/[A-Za-z_$]/.test(c),digit=/[0-9]/.test(c);
  if(lang==='java'){
    if(c==='/')return [0,1]; if(c==='"')return [2]; if(c==="'")return [3];
    if(c==='@')return [4]; if(digit)return [6]; if(word)return [5,7,8]; return null;}
  if(lang==='smali'){
    if(c==='#')return [0]; if(c==='"')return [1]; if(c==='.')return [2];
    if(c===':')return [4]; if(digit||c==='-')return [8];
    if(word)return c==='L'?[3,5,6,7]:[5,6,7]; return null;}
  if(lang==='xml'){
    if(c==='<')return [0,1,2,3,4]; if(c==='/'||c==='>')return [5];
    if(c==='"'||c==="'")return [7]; if(c==='&')return [8];
    if(word)return [6]; return null;}
  if(lang==='json'){
    if(c==='"')return [0,1]; if(digit||c==='-')return [2];
    if(c==='t'||c==='f'||c==='n')return [3]; return null;}
  return null;
}
var HL_INTERESTING={java:/[/"'@A-Za-z0-9_$]/,smali:/[#".:A-Za-z0-9_$-]/,
  xml:/[<>"'&\/A-Za-z_$]/,json:/["0-9tfn-]/};
function highlightCode(text,lang){
  text=String(text==null?'':text);
  lang=HL_RULES[lang]?lang:'plain';
  if(lang==='plain')
    return {html:esc(text),lang:lang,capped:false};
  var lines=1;for(var li=text.indexOf('\n');li>=0;li=text.indexOf('\n',li+1))lines++;
  if(text.length>HL_MAX_CHARS||lines>HL_MAX_LINES)
    return {html:esc(text),lang:lang,capped:true,
      cappedReason:text.length>HL_MAX_CHARS?'字符数':'行数'};
  var rules=HL_RULES[lang],out=[],i=0,n=text.length,tokens=0;
  var interesting=HL_INTERESTING[lang];
  while(i<n){
    var cand=hlCandidates(lang,text[i]);
    if(!cand){ /* 普通文本整段吞到下一个可能命中的字符 */
      var rest=text.slice(i+1),m=rest.search(interesting);
      var take=m<0?n-i:m+1;
      out.push(esc(text.slice(i,i+take)));i+=take;continue;
    }
    var matched=false;
    for(var r=0;r<cand.length;r++){
      var re=rules[cand[r]][0];re.lastIndex=i;
      var mm=re.exec(text);
      if(mm&&mm.index===i&&mm[0].length){
        out.push('<span class="'+rules[cand[r]][1]+'">'+esc(mm[0])+'</span>');
        i+=mm[0].length;matched=true;
        if(++tokens>HL_MAX_TOKENS)
          return {html:esc(text),lang:lang,capped:true,cappedReason:'token 数'};
        break;
      }
    }
    if(!matched){ /* 词首未命中：整词吞并（词内不可能再命中 \b 规则） */
      var wm=/^[A-Za-z0-9_$]+/.exec(text.slice(i,i+256));
      var wtake=wm?wm[0].length:1;
      out.push(esc(text.slice(i,i+wtake)));i+=wtake;
    }
  }
  return {html:out.join(''),lang:lang,capped:false};
}
/* 编辑器视图同步：行号 gutter + 高亮层滚动对齐。模板 oninput/onscroll
 * 引用的 syncEditorGutter 此前未定义（行号实际是死的），这里补齐。
 * 高亮重算节流（输入时 60ms 合并），滚动只同步偏移不重算（迭代10）。 */
var _hlTimer=null,_hlShownText=null,_hlShownLang='',_gutterLines=-1;
function editorHlLang(){return editorLangOf(typeof editPath!=='undefined'?editPath:'')}
function renderEditorHighlight(){
  var ed=$('editor'),code=$('editorHlCode');if(!ed||!code)return;
  var lang=editorHlLang(),text=ed.value;
  if(text===_hlShownText&&lang===_hlShownLang)return;
  _hlShownText=text;_hlShownLang=lang;
  var r=highlightCode(text,lang);
  /* 末尾换行时 pre 少一行高，补空格对齐 textarea 滚动高度；
   * plain/降级走 textContent，避免大文件 esc+innerHTML 解析爆炸 */
  if(r.capped||lang==='plain')code.textContent=text+(text.slice(-1)==='\n'?' ':'');
  else code.innerHTML=r.html+(text.slice(-1)==='\n'?' ':'');
  var hl=$('editorHl');
  if(hl){hl.scrollTop=ed.scrollTop;hl.scrollLeft=ed.scrollLeft}
  if(r.capped){
    var hint=$('editorHint');
    if(hint&&hint.textContent.indexOf('高亮已降级')<0)
      hint.textContent+=' · 文件过大（'+(r.cappedReason||'字符数')+'超限），语法高亮已降级为纯文本（编辑/保存不受影响）';
  }
}
function scheduleEditorHighlight(){
  if(_hlTimer)return; /* trailing：到期按最新文本渲染，输入不丢最后一帧 */
  var ed=$('editor'),len=ed?ed.value.length:0;
  var delay=len>100000?400:(len>30000?160:60);
  _hlTimer=setTimeout(function(){_hlTimer=null;renderEditorHighlight()},delay);
}
/* 滚动只同步位置：旧版每个 scroll 事件都整份取值数行号，大文件滚动卡顿 */
function syncEditorScroll(){
  var ed=$('editor'),g=$('editorGutter'),hl=$('editorHl');if(!ed)return;
  if(g)g.scrollTop=ed.scrollTop;
  if(hl){hl.scrollTop=ed.scrollTop;hl.scrollLeft=ed.scrollLeft}
}
function syncEditorGutter(){
  var ed=$('editor'),g=$('editorGutter'),hl=$('editorHl');
  if(!ed)return;
  if(g){
    var lines=1;for(var _li=ed.value.indexOf('\n');_li>=0;_li=ed.value.indexOf('\n',_li+1))lines++;
    if(lines!==_gutterLines){
      _gutterLines=lines;
      var nums=[];for(var i=1;i<=lines;i++)nums.push(i);
      g.textContent=nums.join('\n');
    }
    g.scrollTop=ed.scrollTop;
  }
  var soft=(ed.wrap==='soft');
  ed.style.whiteSpace=soft?'pre-wrap':'pre';
  ed.style.wordBreak=soft?'break-all':'normal';
  if(hl){hl.scrollTop=ed.scrollTop;hl.scrollLeft=ed.scrollLeft;
    hl.style.whiteSpace=soft?'pre-wrap':'pre';
    hl.style.wordBreak=soft?'break-all':'normal'}
  scheduleEditorHighlight();
}
/* 程序化设值（打开/分段加载/恢复）后立即刷新，不等节流 */
function refreshEditorView(){
  _hlShownText=null;_gutterLines=-1;
  if(typeof editorFont!=='undefined')
    ['editor','editorHl','editorGutter'].forEach(function(id){
      var e=$(id);if(e)e.style.fontSize=editorFont+'px'});
  syncEditorGutter();renderEditorHighlight();
}
document.querySelectorAll('nav button').forEach(function(b){
  b.onclick=function(){switchPage(b.dataset.page)};
});
function toggleTheme(){var dark=document.body.classList.toggle('dark');
document.body.classList.toggle('light',!dark);
lsSet('apkstudio_theme',dark?'dark':'light');
  renderThemeBtn()}
function renderThemeBtn(){$('themeBtn').innerHTML=icon(document.body.classList.contains('dark')?'sun':'moon')}
function confirmExecOn(){return lsGet('apkstudio_confirm_exec')==='1'}
function setConfirmExec(on){if(!lsSet('apkstudio_confirm_exec',on?'1':'0')){toast('设置保存失败（存储不可用）');return}toast(on?'已开启执行前确认':'已关闭确认，AI 直接执行')}
function agentMaxSteps(){var n=parseInt(lsGet('apkstudio_agent_steps')||'50',10);return isNaN(n)||n<1?50:Math.min(n,500)}
function setAgentMaxSteps(v){var n=parseInt(v,10);if(isNaN(n)||n<1)n=50;
  if(!lsSet('apkstudio_agent_steps',String(Math.min(n,500)))){toast('步数上限保存失败（存储不可用），未保存');return}
  toast('Agent 步数上限 '+agentMaxSteps())}
setTimeout(function(){var c=$('confirmExec');if(c)c.checked=confirmExecOn();var m=$('agentMaxSteps');if(m)m.value=agentMaxSteps()},0);
/* 手动选过的主题优先；没选过跟随系统深浅色 */
(function(){
  var mq=typeof matchMedia==='function'?matchMedia('(prefers-color-scheme:dark)'):null;
  function apply(){var t=lsGet('apkstudio_theme'),dark=t?t==='dark':!!(mq&&mq.matches);
    document.body.classList.toggle('dark',dark);document.body.classList.toggle('light',!dark);renderThemeBtn()}
  apply();if(mq&&mq.addEventListener)mq.addEventListener('change',apply);
})();
var PAGE_TITLES={chat:'对话',apps:'应用',tools:'工具箱',term:'终端',me:'我的',files:'工作区文件',analysis:'分析',test:'日志 / 打包',plugin:'插件中心',recorder:'悬浮窗录制',capture:'抓包定位屏蔽',mcp:'MCP',perf:'性能',browser:'浏览器',exp:'实验功能',task:'任务中心',diagnose:'任务检测',centers:'五工作区'};
var NAV_OF={files:'tools',analysis:'tools',test:'tools',plugin:'tools',recorder:'tools',capture:'tools',mcp:'tools',perf:'tools',browser:'tools',exp:'tools',task:'tools',diagnose:'tools',centers:'tools'};
function switchPage(p){
  var nav=NAV_OF[p]||p;
  document.querySelectorAll('nav button').forEach(function(x){
    x.classList.toggle('on',x.dataset.page===nav)});
  document.querySelectorAll('.page').forEach(function(x){
    x.classList.toggle('on',x.id==='page-'+p)});
  $('pageTitle').textContent=PAGE_TITLES[p]||'APK AI 工坊';
  window.scrollTo(0,0);
  if(p==='perf')refreshPerf();
  if(p==='apps'){renderApps();if(B&&appsLoadedAt&&Date.now()-appsLoadedAt>300000)refreshAppsAsync();if(typeof renderProjects==='function')renderProjects()}
  if((p==='mcp'||p==='tools')&&typeof mcpRemoteRefresh==='function')mcpRemoteRefresh();
  if(typeof mcpWatchStatus==='function')mcpWatchStatus(p==='mcp');
  if(p==='chat'&&typeof renderRecentTasks==='function')renderRecentTasks();
  if(p==='task'&&typeof renderTaskCenter==='function'){renderTaskCenter();ltRenderList()}
  if(p==='diagnose'&&typeof renderDiagnose==='function')renderDiagnose();
  if(p==='plugin'&&typeof lsposedList==='function')lsposedList();
  if(p==='recorder'&&typeof recorderPrefill==='function')recorderPrefill();
  if(p==='capture'&&typeof capturePrefill==='function'){capturePrefill();capModeNote()}
  if(p==='me'&&typeof renderToolGroups==='function')renderToolGroups();
  if(p==='centers'&&typeof renderCentersUi==='function')renderCentersUi();
}
function navTool(page,cardId){
  switchPage(page);
  setTimeout(function(){
    var el=$(cardId);
    if(el&&el.scrollIntoView)el.scrollIntoView({behavior:'smooth'});
  },60);
}
if(B){
try{var _si='工作区位置：'+B.storageInfo();$('storageInfo').textContent=_si;$('storageInfo2').textContent=_si}catch(e){}
$('rootStatus').textContent='root: 检测中…（异步，不卡界面）';
setTimeout(function(){
if(typeof bridgeCall==='function'){
bridgeCall('rootCheck',[]).then(function(r){
$('rootStatus').textContent=String(r).indexOf('ERROR')===0?'root 检测失败：'+r:'root: '+r});
if(typeof refreshAppsAsync==='function')refreshAppsAsync();
if(typeof refreshProjectsAsync==='function')refreshProjectsAsync(function(){if(pageOn('apps'))renderProjects(true)});
}else{
try{$('rootStatus').textContent='root: '+B.rootCheck()}catch(e){$('rootStatus').textContent='root 检测失败'}
try{apps=sanitizeApps(JSON.parse(B.listApps()||'[]'));appsState='ok'}catch(e){apps=[];appsState='error'}
renderApps();renderProjects();
}
},0);
}else{$('rootStatus').textContent='浏览器预览模式';appsState='error'}
/* 迭代10 大列表索引缓存：apps 数组引用不变时只建一次小写索引，
 * 搜索过滤不再每键 toLowerCase 全表、渲染不再 indexOf 反查下标 O(n²)。 */
var _appsIndexFor=null,_appsIndex=null,_appsIndexBuilds=0;
function appsIndex(){
  if(_appsIndexFor===apps&&_appsIndex)return _appsIndex;
  _appsIndexBuilds++;
  _appsIndex=apps.map(function(a,i){
    return {a:a,i:i,nameL:String(a.name||'').toLowerCase(),
      pkgL:String(a.pkg||'').toLowerCase()}});
  _appsIndexFor=apps;
  return _appsIndex;
}
function filterApps(q){
  q=String(q||'').toLowerCase();
  var idx=appsIndex();
  if(!q)return idx;
  return idx.filter(function(x){return x.nameL.indexOf(q)>=0||x.pkgL.indexOf(q)>=0});
}
/* 应用页不可见时不建列表 DOM，切到该页（switchPage）再渲染 */
function renderApps(){
  if(!pageOn('apps'))return;
  var q=$('appSearch').value||'',list=filterApps(q);
  renderIncremental($('appList'),list,function(x){return appRow(x,openApp)},list.length?'':appsStateHtml(),q);
}
var searchTimer=null;$('appSearch').oninput=function(){clearTimeout(searchTimer);searchTimer=setTimeout(renderApps,150)};renderApps();
var pickerTimer=null;$('pickerSearch').oninput=function(){clearTimeout(pickerTimer);pickerTimer=setTimeout(renderPicker,150)};
updateTargetBar();
function openApp(i){var a=apps[i];if(a)openWorkspace(a.path,a.pkg,a.name,a)}
function pickFromSystem(){
  if(B&&B.pickApk){toast('打开系统文件管理器…');B.pickApk()}
  else toast('当前版本不支持，请更新');
}
window.__pickCallback=function(result){
result=String(result||'');
if(result.indexOf('ERROR')===0){toast(result);return}
var parts=result.split('\n');
if(!parts[0]||!parts[1]){toast('选文件回调数据不完整，未打开');return}
openWorkspace(parts[0],parts[1],parts[2]||parts[1],{name:parts[2]||parts[1],pkg:parts[1],path:parts[0],fromFile:true,pkgTrusted:true});
};
window.__sharePending=function(){switchPage('chat');toast('收到分享的 APK，正在导入…')};
window.__shareCallback=function(result){
switchPage('chat');result=String(result||'');
if(result.indexOf('ERROR')===0){toast(result);return}
var parts=result.split('\n');
if(!parts[0]||!parts[1]){toast('分享回调数据不完整，未打开');return}
  var extra=parseInt(parts[3]||'1',10);
  returnToChat=true;
  toast('已收到分享，正在打开分析：'+parts[2]+(extra>1?'（共导入 '+extra+' 个，先打开第一个）':''));
  openWorkspace(parts[0],parts[1],parts[2]||parts[1],{name:parts[2]||parts[1],pkg:parts[1],path:parts[0],fromFile:true,pkgTrusted:true});
};
function openByPath(){
  var p=$('apkPath').value.trim();if(!p)return;
   var name=p.split('/').pop().replace(/\.apk$/i,'')||'apk';
// 文件名不是包名：仅作工作区目录名，分析报告回来后校正 current.pkg；
// 校正前 knownPkg() 为空，启动/强停/清数据/日志不会对错包操作。
openWorkspace(p,name,name,{name:name,pkg:name,path:p,fromFile:true,pkgTrusted:false});
}
function fileIcon(f){
  if(f.dir)return 'folder';
  var n=f.name.toLowerCase();
  if(n.endsWith('.dex'))return 'puzzle';
  if(n.endsWith('.so'))return 'chip';
  if(n.endsWith('.xml'))return 'file';
  if(n.endsWith('.json')||n.endsWith('.txt')||n.endsWith('.html')||n.endsWith('.js'))return 'edit';
  if(n.endsWith('.png')||n.endsWith('.jpg')||n.endsWith('.webp'))return 'image';
  if(n.endsWith('.arsc'))return 'layers';
  return 'box';
}
function goDir(p){curDir=p;renderFiles()}
function goUp(){curDir=curDir.split('/').slice(0,-1).join('/');renderFiles()}
var editorDirty=false,editorFont=parseFloat(lsGet('apkstudio_editor_font'))||12.5,editBase=null,editStale=false;
var editLoading=false,editSaving=false,editLoadSeq=0,hexOffset=0,hexTotal=0,hexEnd=0;var HEX_PAGE=8192;
/* textarea 会把 CRLF/CR 归一成 LF，磁盘原文必须另存（editRaw/editBase）；
 * 保存时未改动的首尾段逐字取原文，只有改动段用文件主导换行符。 */
var editRaw='';
function normEol(s){return String(s).replace(/\r\n?/g,'\n')}
function restoreEol(base,text){
  text=normEol(text);
  if(typeof base!=='string'||base.indexOf('\r')<0)return text;
  var nb=normEol(base);if(nb===text)return base;
  var max=Math.min(nb.length,text.length),p=0,q=0;
  while(p<max&&nb.charCodeAt(p)===text.charCodeAt(p))p++;
  while(q<max-p&&nb.charCodeAt(nb.length-1-q)===text.charCodeAt(text.length-1-q))q++;
  function rawAt(n){var r=0,i=0;while(i<n){
    if(base.charCodeAt(r)===13&&base.charCodeAt(r+1)===10)r++;r++;i++}return r}
  var crlf=(base.match(/\r\n/g)||[]).length,cr=(base.match(/\r(?!\n)/g)||[]).length;
  var lf=(nb.match(/\n/g)||[]).length-crlf-cr;
  var eol=crlf>=lf&&crlf>=cr?'\r\n':(cr>lf?'\r':'\n');
  var out=base.slice(0,rawAt(p))+text.slice(p,text.length-q).replace(/\n/g,eol)+base.slice(rawAt(nb.length-q));
  /* 孤立 \r 与其后 \n 拼在一起会并成一个换行：校验不等就整份用主导换行 */
  return normEol(out)===text?out:text.replace(/\n/g,eol)}
var editMode='none'; // none|loading|text-full|text-partial|image|hex|manifest|error
function editFullyLoaded(){return editMode==='text-full'}
function setEditMode(m){
  editMode=m;
  var ed=$('editor'),sb=$('saveBtn');
  if(ed)ed.readOnly=(m!=='text-full'); // partial 只读：防分段拼接时把编辑混进不同版本
  if(sb){sb.disabled=!editFullyLoaded()||editSaving;
    sb.textContent=editSaving?'保存中…':(m==='text-partial'?'保存（未完整加载）':(editFullyLoaded()?'保存':'保存（只读预览）'))}
  var hp=$('hexPrevBtn'),hn=$('hexNextBtn');
  if(hp)hp.style.display=m==='hex'?'':'none';
  if(hn)hn.style.display=m==='hex'?'':'none';
  if(hp)hp.disabled=editLoading||hexOffset<=0;
  if(hn)hn.disabled=editLoading||(hexTotal>0&&hexEnd>=hexTotal);
  var lm=$('loadMoreBtn'),la=$('loadAllBtn');
  if(lm)lm.disabled=editLoading; if(la)la.disabled=editLoading;
}
function markDirty(){if(editMode!=='text-full')return;
  editorDirty=true;$('editorTitle').textContent=editPath.split('/').pop()+' ●未保存'}
function findInFile(){var q=$('findText').value;if(!q)return;var ed=$('editor');
  var i=ed.value.indexOf(q,ed.selectionEnd||0);if(i<0)i=ed.value.indexOf(q);
  if(i<0){toast('没找到');return}ed.focus();ed.setSelectionRange(i,i+q.length);
  var line=ed.value.slice(0,i).split('\n').length;toast('第 '+line+' 行')}
function toggleWrap(){var ed=$('editor');ed.wrap=ed.wrap==='off'?'soft':'off';syncEditorGutter();toast(ed.wrap==='off'?'不换行':'自动换行')}
function fontStep(d){editorFont=Math.max(10,Math.min(20,editorFont+d));
  /* 高亮层与行号必须同字号同行高，否则错位（保存读 textarea 原值，不受影响） */
  ['editor','editorHl','editorGutter'].forEach(function(id){
    var e=$(id);if(e)e.style.fontSize=editorFont+'px'});
  lsSet('apkstudio_editor_font',editorFont);syncEditorGutter()}
function closeEditor(){
  if(typeof confirmDiscardEditor==='function'){if(!confirmDiscardEditor('关闭编辑器'))return}
  else if(editorDirty&&!confirm('有未保存修改，确定关闭？'))return;
  if(typeof resetEditorState==='function')resetEditorState();
  else{fileGen++;$('editorCard').style.display='none';editPath='';editorDirty=false;setEditMode('none')}}
function kv(k,v){return '<div class="kv"><span>'+k+'</span><b>'+esc(v)+'</b></div>'}
function saveAi(){
var cfg={baseUrl:$('aiBaseUrl').value.trim(),model:$('aiModel').value.trim()},key=$('aiKey').value.trim();
try{if(!secretPut('ai',key))cfg.key=key}
catch(e){$('aiStatus').textContent='保存失败：'+e.message;return false}
var ok=lsSet('apkstudio_ai',JSON.stringify(cfg));
$('aiStatus').textContent=ok?'已保存':'保存失败：本地存储不可用/已满';
if(ok&&typeof pumpQueue==='function')pumpQueue();
return ok;
}
(function(){var s=aiConfig();
$('aiBaseUrl').value=s.baseUrl;$('aiModel').value=s.model;$('aiKey').value=s.key;})();
var aiCallbacks={},seq=0,chatHistory=[];
var stopGateBlocked=false,stopGateTimer=null,stopGatePolling=false,stopGateGen=0,stopGatePollGen=-1,unpackInFlight=0; // 未确认停止/解包中闸门：确认前不启动下一任务
var activeReq=null,chatQueue=[],holdPump=false,insertHeadCount=0;
var STOP_GRACE_MS=20000,HTTP_GRACE_MS=15000; /* 取消/超时宽限：等 Java 确认，宽限到仍无回调则收尾明示未确认，不永久 busy */ // 队首插入项数，保多次插入顺序
/* 迭代7 会话持久化时序：persistSeq 单调递增，每次 autosave 落盘带 seq；
 * 流式半截（partial）节流落盘，带 owner 代次——请求已结束/已换新请求后
 * 迟到的半截写一律拒绝，防旧半截覆盖已完成的最终存档（复活已答完内容）。
 * currentPartial 只由在途请求持有，finish 时先清再 autosave。 */
var persistSeq=0,currentPartial=null,partialOwner=null,partialGen=0,_partialTimer=null;
function setPartial(owner,data){
  if(owner!==partialOwner){partialOwner=owner;partialGen++}
  currentPartial=data?Object.assign({},data,{gen:partialGen}):null;
  return partialGen;
}
function clearPartial(owner){
  if(owner&&partialOwner&&owner!==partialOwner)return false;
  if(_partialTimer){clearTimeout(_partialTimer);_partialTimer=null}
  currentPartial=null;partialOwner=null;partialGen++;
  return true;
}
/* 半截落盘：仅当 owner 仍是在途请求/Agent 且未结束才写；节流 1.5s。
 * autosave 在 chat.js 定义（拼接顺序 core 在前），运行时 typeof 守卫。 */
var _partialPersistAt=0;
function persistPartialThrottled(force){
  var now=Date.now();
  if(force){
    if(_partialTimer){clearTimeout(_partialTimer);_partialTimer=null}
    _partialPersistAt=now;
    if(typeof autosave==='function')return autosave();
    return false;}
  var wait=1500-(now-_partialPersistAt);
  if(wait>0){ /* trailing flush：节流窗口内最后一截到期必落盘，不丢尾 */
    if(!_partialTimer){
      var owner=partialOwner,gen=partialGen;
      _partialTimer=setTimeout(function(){
        _partialTimer=null;
        if(owner===partialOwner&&gen===partialGen&&currentPartial)
          persistPartialThrottled(true);
      },wait);}
    return false;}
  return persistPartialThrottled(true);
}
function clearPartialForRun(run){
  if(partialOwner===run||(partialOwner&&partialOwner.run===run))
    return clearPartial(partialOwner);
  return false;}
function clearChat(){
var wasBusy=chatBusy();
chatQueue=[];insertHeadCount=0;queueHold=false;queueHoldReason='';persistQueue();
persistPendingTask(null); /* 清空同时删待恢复记录，重启不复活已清任务 */
if(typeof pendingResume!=='undefined')pendingResume=null;
restoredPromptVersion=null;promptVersionFresh=true;
if(agentBusyNow()&&agentRun.pendingInject)agentRun.pendingInject=[];
lsDel('apkstudio_chat_draft');var ci=$('chatInput');if(ci)ci.value='';
  if(typeof agentRun!=='undefined'&&agentRun)agentRun.discard=true;
  if(activeReq)activeReq.discard=true;
  clearPartial(null); // 清空对话同时作废半截存档，防恢复时复活已清内容
  stopChat(true);renderQueue();chatHistory=[];$('chatLog').innerHTML='';$('chatCtxInfo').textContent='';
  var tl=$('todoList');if(tl)tl.innerHTML='';
  if(typeof autosave==='function')autosave();
  toast(wasBusy?'对话已清空；当前任务停止确认中，确认前不会开始新任务':'对话已清空')}
window.__aiCallback=function(id,ok,status,body,headers){var cb=aiCallbacks[id];delete aiCallbacks[id];if(cb)cb(ok,status,body,headers)}; // headers 转发（MCP session id 在此）
function chatBusy(){return !!activeReq||(typeof agentRun!=='undefined'&&!!agentRun)}
function setChatBusy(busy){try{if(B&&B.keepAlive)B.keepAlive(!!busy||(typeof chatQueue!=='undefined'&&chatQueue.length>0))}catch(e){} /* 队列还有下一条时不关保活,防后台重启FGS被拒 */
  $('stopBtn').style.display=busy?'':'none';
  $('stopBtn').textContent=(typeof agentRun!=='undefined'&&agentRun)?'停止 Agent':'停止';
  $('insertRow').style.display=busy?'flex':'none';
  $('sendBtn').textContent=busy?'排队发送':'发送';
  $('chatInput').placeholder=busy?'AI/Agent 执行中…可输入新要求，点「插入并继续」或「排队发送」（不会并发跑第二个）':'问 Agent，或下达任务…';
}
function renderQueue(){
persistQueue();
$('queueList').innerHTML=(chatQueue.length?
'<div class="queue-item queue-head"><span class="grow">队列 '+chatQueue.length+'/'+CHAT_QUEUE_MAX+
' 条 · 普通消息按 FIFO 发送'+(insertHeadCount?' · 队首 '+insertHeadCount+' 条为插入项优先':'')+
'</span></div>':'')+chatQueue.map(function(q,i){
q=String(q);
return '<div class="queue-item"><span class="grow">⏳ 排队 '+(i+1)+'：'+esc(q.slice(0,80))+
(q.length>80?'…（共 '+q.length+' 字）':'')+'</span>'+
'<button class="ghost" style="padding:4px 10px" onclick="dropQueue('+i+')">✕</button></div>'}).join('')+
(queueHold&&chatQueue.length?'<div class="queue-item"><span class="grow">⏸ 队列已恢复但未自动发送'+
(queueHoldReason?'（'+esc(queueHoldReason)+'）':'')+'</span>'+
'<button class="ghost" onclick="resumeQueue()">继续发送队列</button></div>':'');
}
function resumeQueue(){queueHold=false;queueHoldReason='';renderQueue();pumpQueue()}
function dropQueue(i){if(i<0||i>=chatQueue.length)return;
if(i<insertHeadCount)insertHeadCount--;chatQueue.splice(i,1);renderQueue()}
function queueChat(){
  var t=$('chatInput').value.trim();if(!t){toast('先输入要排队的要求');return}
  if(!enqueueChat(t))return; /* 满了保留输入框原文，不吞 */
  $('chatInput').value='';lsDel('apkstudio_chat_draft');
  toast('已排队（FIFO），当前回复完自动发送');
}
function stopChat(silent){
  if(typeof agentRun!=='undefined'&&agentRun){
    if(typeof stopAgent==='function')stopAgent();
    if(!silent)toast('正在停止 Agent，等 Java 确认终止后才算停（保留已完成步骤与已改文件）');return}
  if(!activeReq)return;
  var r=activeReq;
  if(r.stopping){if(!silent)toast('停止确认中，等 Java 回调…');return}
  r.stopping=true;r.stopAt=Date.now();
  if(r.retryTimer){ /* 重试等待期无在途 HTTP：直接 finishReq，不等一个不会来的回调死锁 */
    clearTimeout(r.retryTimer);r.retryTimer=null;finishReq(r,'stopped');return}
  if(r.httpCancelFn)r.httpCancelFn();
  else if(B&&B.httpCancel)B.httpCancel(r.id);
  if(!r.stopGraceTimer)r.stopGraceTimer=setTimeout(function(){
    r.stopGraceTimer=null;
    if(r.done)return;
    r.unconfirmedStop=true;
    toast('停止宽限已到，Java 未确认终止：已收尾不再占队列，迟到结果将丢弃（未宣称已确认停止）');
    finishReq(r,'stopped');
  },STOP_GRACE_MS);
  var st=r.el&&r.el.querySelector('.chat-status');
  if(st)st.textContent='⏹ 停止中，等待 Java 确认终止…（确认前不会开始下一条）';
  r.stopTimer=setInterval(function(){
    if(r.done){clearInterval(r.stopTimer);return}
    var el=r.el&&r.el.querySelector('.chat-status');
    if(el)el.textContent='⏹ 仍在等待停止确认（已 '+Math.round((Date.now()-r.stopAt)/1000)+' 秒），未假停止，下一条不会提前开始…';
  },15000);
  if(!B||(!B.httpCancel&&!B.httpPost&&!B.httpPostStream))finishReq(r,'stopped');
  else if(!silent)toast('正在停止，等确认…');
}
function insertChat(){
var t=$('chatInput').value.trim();if(!t){toast('先输入要插入的要求');return}
$('chatInput').value='';lsDel('apkstudio_chat_draft');
// Agent 在跑：真插入——不杀任务，下一步模型请求前带入（暂停态则插入并继续）。
if(agentBusyNow()&&!agentRun.stopping&&!agentRun.unconfirmedStop){
if(!agentRun.pendingInject)agentRun.pendingInject=[];
agentRun.pendingInject.push(t);
if(typeof updatePendingInjects==='function')updatePendingInjects(agentRun);
chatSink.html='<div class="chat-me">中途插入：'+esc(t)+'</div>';
if(agentRun.paused&&typeof agentRun.resume==='function'){
toast('已插入并继续 Agent（不杀任务，保留上下文）');agentRun.resume();
}else toast('已插入 Agent：将在下一步带入，不杀当前任务');
return;
}
if(!chatBusy()&&!stopGateBlocked&&unpackInFlight===0&&!manualBusy&&!termBusyNow()){
sendChat(t);return}
// 普通流式/Agent 停止中：无法注入在途请求，停后以队首发送，并把原问题+已答部分
// 明确带进上下文，不假装无缝继续。
var ctx='';
if(activeReq)ctx=''+activeReq.text+'\n'+(activeReq.answer||'（尚无回答）')+'\n';
else if(agentBusyNow())ctx=''+(agentRun.text||'')+'\n'+
((agentRun.toolLog||[]).slice(-10).join('\n')||'（无）')+'\n';
if(!enqueueChat(ctx+''+t,{head:true})){$('chatInput').value=t;return}
holdPump=true;try{stopChat(true)}finally{holdPump=false}
pumpQueue();
if(chatBusy())toast('已插入队首，当前任务确认停止后立即发送（已带原上下文）');
}
var pumpConfigToastAt=0;
function pumpQueue(){
if(holdPump||queueHold)return;
if(chatBusy()||!chatQueue.length)return;
if(stopGateBlocked||unpackInFlight>0||manualBusy>0||termBusyNow())return;
if(!aiConfigOk()){
// 配置缺失不吞排队消息：留在队首，等用户补设置后继续（saveAi 会再 pump）
if(Date.now()-pumpConfigToastAt>10000){pumpConfigToastAt=Date.now();
toast('排队消息未发送：AI 设置不完整，先到「我的」补齐，消息保留在队列')}
return}
var t=chatQueue[0];
if(sendChat(t,true)===false)return; // 未真正启动就不出队
chatQueue.shift();
if(insertHeadCount>0)insertHeadCount--;
renderQueue();
}
function reqStatus(r){
  var sec=((Date.now()-r.start)/1000).toFixed(1);
  var phase=r.answer?'回答中':(r.reasoning?'思考中':(r.gotChunk?'等待内容':'已发送，等待响应'));
  return phase+' · 思考 '+r.reasoning.length+' 字 · 回答 '+r.answer.length+' 字 · '+sec+' 秒';
}
function renderReq(r){
  if(!r.el)return;
  r.el.querySelector('.chat-status').textContent=
    r.done?(r.doneLabel+' · 耗时 '+((r.end-r.start)/1000).toFixed(1)+' 秒 · 回答 '+r.answer.length+' 字')
          :reqStatus(r);
  var think=r.el.querySelector('.think');
  if(r.reasoning){
    think.style.display='';
    think.querySelector('summary').textContent='思考过程（'+r.reasoning.length+' 字，点开看）';
    think.querySelector('.think-body').textContent=r.reasoning.length>4000
      ?'…（思考共 '+r.reasoning.length+' 字，只显示尾部 4000 字）\n'+r.reasoning.slice(-4000)
      :r.reasoning;
  }else think.style.display='none';
  var ansEl=r.el.querySelector('.chat-answer');
  var ansText=r.answer||(r.done?'':'…');
  /* 迭代10 渲染节流：流式 chunk 高频到达时 mdLite 全量重排最贵，
   * 120ms 内合并为一次（状态行仍实时）；done 时立即渲染最终文本，
   * 节流不丢内容——合并窗口到期按最新 r.answer 渲染。 */
  if(r._mdShown!==ansText||(r.done&&r._mdPlain)){
    var nowMs=Date.now();
    /* 流式渲染复杂度：间隔随长度放大；超长流式中只写纯文本（textContent），
     * done 时再 mdLite 一次，避免每 120ms 全量重排 O(n^2) */
    var interval=Math.min(1000,120+Math.floor(ansText.length/50));
    if(!r.done&&r._mdAt&&nowMs-r._mdAt<interval){
      if(!r._mdTimer)r._mdTimer=setTimeout(function(){
        r._mdTimer=null;if(!r.done)renderReq(r)},interval+5);
    }else{
      if(r._mdTimer){clearTimeout(r._mdTimer);r._mdTimer=null}
      r._mdAt=nowMs;r._mdShown=ansText;
      if(!r.done&&ansText.length>20000){ansEl.textContent=ansText;r._mdPlain=true}
      else{ansEl.innerHTML=mdLite(ansText);r._mdPlain=false}
    }
  }
}
function finishReq(r,how,errText){
  if(!r||r.done)return;
   r.done=true;r.end=Date.now();
  if(r._mdTimer){clearTimeout(r._mdTimer);r._mdTimer=null}
  if(r.retryTimer){clearTimeout(r.retryTimer);r.retryTimer=null}
  if(r.stopGraceTimer){clearTimeout(r.stopGraceTimer);r.stopGraceTimer=null}
  if(typeof flushThink==='function')flushThink(r);
  clearPartial(r); // 先清半截再由包装层 autosave，迟到节流写已被 gen 挡住
clearInterval(r.timer);if(r.stopTimer)clearInterval(r.stopTimer);
if(r.watchdogTimer)clearInterval(r.watchdogTimer);
if(r.watchdogGraceTimer){clearTimeout(r.watchdogGraceTimer);r.watchdogGraceTimer=null}
var pt=pendingTask();
if(pt&&pt.kind==='chat'&&pt.text===r.text)persistPendingTask(null);
  if(activeReq===r)activeReq=null;
  setChatBusy(false);
  if(how==='ok'){
    r.doneLabel=r.incomplete?'⚠️ 已接收完，但没有收到结束标记，回答可能不完整':'✅ 已完成';
    if(!r.discard){chatHistory.push({role:'user',content:r.text});
    chatHistory.push({role:'assistant',content:r.answer});}
  }else if(how==='stopped'){
r.doneLabel=r.unconfirmedStop
?'⏹ 已收尾（Java 未确认终止，迟到结果丢弃，保留已答部分）'
:'⏹ 已停止（保留已答部分）';
if(!r.discard){
chatHistory.push({role:'user',content:r.text});
chatHistory.push({role:'assistant',content:(r.answer||'（尚无回答）')+'\n（此回答被用户中途停止，未答完；以上为停止前已收到的半截文本）'});
}
  }else{
    r.doneLabel='❌ 失败';
    /* 迭代7：失败/超时时已收半截同样保留进历史并标注中断，
     * 不只留在气泡里刷新就丢；无半截时不编造 assistant 历史。 */
    var partial=(r.answer||'').trim();
    if(partial&&!r.discard){
      chatHistory.push({role:'user',content:r.text});
      chatHistory.push({role:'assistant',content:r.answer+
        '\n（此回答因请求失败中断，未答完：'+String(errText||'请求失败').slice(0,200)+'）'});
    }
    if(!r.answer)r.answer=errText||'请求失败';
  }
  if(chatHistory.length>20)chatHistory=chatHistory.slice(-20);
  renderReq(r);
  if(r.el)r.el.scrollIntoView({behavior:'smooth'});
  if(!holdPump)pumpQueue();
}
/* 增量拆 <think>：只处理新 delta + 跨 chunk 的标签前缀残片，
 * 不再每 chunk 全量重扫 rawAnswer（长回答 O(n^2)）。 */
function splitThink(r,delta){
  r.rawAnswer=(r.rawAnswer||'')+delta;
  var s=(r._thinkPending||'')+String(delta||'');
  r._thinkPending='';
  while(s){
    var tag=r._inThink?'</think>':'<think>';
    var a=s.indexOf(tag);
    if(a<0){
      var keep=0;
      for(var k=Math.min(tag.length-1,s.length);k>0;k--)
        if(tag.indexOf(s.slice(-k))===0){keep=k;break}
      var emit=keep?s.slice(0,-keep):s;
      r._thinkPending=keep?s.slice(-keep):'';
      if(r._inThink)r.embeddedThink=(r.embeddedThink||'')+emit;
      else r.answer=(r.answer||'')+emit;
      break;
    }
    var before=s.slice(0,a);
    if(r._inThink)r.embeddedThink=(r.embeddedThink||'')+before;
    else r.answer=(r.answer||'')+before;
    r._inThink=!r._inThink;
    s=s.slice(a+tag.length);
  }
  r.reasoning=(r.baseReasoning||'')+(r.embeddedThink||'');
}
function flushThink(r){
  if(!r||!r._thinkPending)return;
  if(r._inThink)r.embeddedThink=(r.embeddedThink||'')+r._thinkPending;
  else r.answer=(r.answer||'')+r._thinkPending;
  r._thinkPending='';
  r.reasoning=(r.baseReasoning||'')+(r.embeddedThink||'');
}
function aiTextOf(v){
if(typeof v==='string')return v;
if(Array.isArray(v))return v.map(function(x){
if(typeof x==='string')return x;
if(isObj(x))return strOr(x.text)||strOr(x.content);
return ''}).join('');
return ''}
function aiErrorOf(d){
if(!isObj(d))return '';
if(d.error)return isObj(d.error)?(strOr(d.error.message)||JSON.stringify(d.error)):String(d.error);
return ''}
function aiChoiceOf(d){
// HTTP200 也可能是错误 JSON / 空 choices：统一判定，绝不报成功
if(!isObj(d))return {error:'响应不是 JSON 对象'};
var err=aiErrorOf(d);if(err)return {error:err};
if(!Array.isArray(d.choices)||!d.choices.length)return {error:'响应无 choices（空响应）'};
var ch=isObj(d.choices[0])?d.choices[0]:{};
var msg=isObj(ch.message)?ch.message:(isObj(ch.delta)?ch.delta:{});
return {msg:msg,finishReason:strOr(ch.finish_reason)}}
function applyDelta(r,msg){
  if(!msg)return;
   if(!isObj(msg))return;
var think=aiTextOf(msg.reasoning_content)||aiTextOf(msg.reasoning)||aiTextOf(msg.thinking);
if(think){r.baseReasoning+=think;r.reasoning=r.baseReasoning+(r.embeddedThink||'');}
var content=aiTextOf(msg.content);
  if(content)splitThink(r,content);
  renderReq(r);
}
function streamDispatch(r,payload){
payload=String(payload||'').trim();
if(payload==='[DONE]')r.sawDone=true;
if(!payload||r.sawDone)return;
var d;try{d=JSON.parse(payload)}catch(e){r.sseBad=(r.sseBad||0)+1;return}
var err=aiErrorOf(d);
if(err){r.streamError=err;return}
if(Array.isArray(d.choices)&&d.choices.length){
var ch=isObj(d.choices[0])?d.choices[0]:{};
if(ch.finish_reason)r.finishReason=ch.finish_reason;
applyDelta(r,isObj(ch.delta)?ch.delta:(isObj(ch.message)?ch.message:{}));
}
}
function streamFeed(r,data,flush){
// SSE：多行 data: 拼一份 JSON；一行被拆到多个 chunk 时缓冲到可解析/空行/结束。
data=String(data||'');
if(!flush&&data.indexOf('\n')<0){r.sseBuf=(r.sseBuf||'')+data;return} /* 长行不反复 split */
r.sseBuf=(r.sseBuf||'')+data;
var lines=r.sseBuf.split('\n');
r.sseBuf=flush?'':lines.pop();
if(flush&&lines.length&&lines[lines.length-1]==='')lines.pop();
lines.forEach(function(raw){
var line=raw.replace(/\r$/,'');
if(line===''){ // 事件结束
if(r.sseData&&r.sseData.length){streamDispatch(r,r.sseData.join('\n'));r.sseData=[]}
return}
if(line.charAt(0)===':')return; // 注释
if(line.indexOf('data:')===0){
if(!r.sseData)r.sseData=[];
r.sseData.push(line.slice(5).replace(/^ /,''));
var joined=r.sseData.join('\n').trim();
if(joined==='[DONE]'){r.sawDone=true;r.sseData=[];return}
if(/[}\]]$/.test(joined))
  try{JSON.parse(joined);streamDispatch(r,joined);r.sseData=[]}catch(e){/* 多行未拼完，等下一行/空行 */}
return}
if(/^(event|id|retry):/.test(line))return;
if(r.sseData&&r.sseData.length){
  // 上一行 data: JSON 被拆包：续行拼回再试解析
  r.sseData[r.sseData.length-1]+=line;
  var joined2=r.sseData.join('\n').trim();
  if(/[}\]]$/.test(joined2))
    try{JSON.parse(joined2);streamDispatch(r,joined2);r.sseData=[]}catch(e){}
  return}
// 非 SSE 裸 JSON 行
streamDispatch(r,line);
});
if(flush){
if(r.sseBuf){streamFeed(r,'\n',true)}
if(r.sseData&&r.sseData.length){streamDispatch(r,r.sseData.join('\n'));r.sseData=[]}
}
}
/* v4.1 Agent 流式：增量拼 content/reasoning/tool_calls（按 index 拼 arguments） */
var streamHandlers={};
function newStreamAcc(){return {sawDone:false,usage:null,content:'',reasoning:'',toolCalls:[],finishReason:'',error:'',sseBuf:'',sseData:[],sawChoice:false,badPayload:'',dupDone:0,postDone:0,heartbeats:0,sseEvent:'',bufferOverflow:false}}
function streamAccDispatch(acc,payload){
  payload=String(payload||'').trim(); if(!payload)return;
  /* 10.0.0 重复结束标志/[DONE] 后数据：计数丢弃，不再拼进正文/工具参数 */
  if(payload==='[DONE]'){if(acc.sawDone)acc.dupDone++;acc.sawDone=true;return}
  if(acc.sawDone){acc.postDone++;return}
  /* 10.0.0 服务端 error 事件：event:error 的 data 即错误，不当正文 */
  if(acc.sseEvent==='error'){acc.sseEvent='';
    var ed=null;try{ed=JSON.parse(payload)}catch(e){}
    acc.error=(ed&&aiErrorOf(ed))||payload.slice(0,500);return}
  acc.sseEvent='';
  if(acc.content.length+acc.reasoning.length>
      (typeof V917_SSE_CONTENT_MAX==='number'?V917_SSE_CONTENT_MAX:4194304)){
    acc.bufferOverflow=true;
    if(!acc.error)acc.error='流式内容超过上限，已中断不报完成';return}
  var d;try{d=JSON.parse(payload)}catch(e){if(!acc.badPayload)acc.badPayload=payload.slice(0,500);return}
  var err=aiErrorOf(d); if(err){acc.error=err;return}
  if(isObj(d.usage))acc.usage=d.usage;
  if(!Array.isArray(d.choices)||!d.choices.length)return;
  acc.sawChoice=true;
  var ch=isObj(d.choices[0])?d.choices[0]:{};
  if(ch.finish_reason)acc.finishReason=ch.finish_reason;
  var msg=isObj(ch.delta)?ch.delta:(isObj(ch.message)?ch.message:{});
  acc.reasoning+=aiTextOf(msg.reasoning_content)||aiTextOf(msg.reasoning)||aiTextOf(msg.thinking);
  acc.content+=aiTextOf(msg.content);
  if(Array.isArray(msg.tool_calls))msg.tool_calls.forEach(function(tc){
    if(!isObj(tc))return;
    /* 健壮拼装：index 须 0..63（负数/巨大 index 不造稀疏数组）；同 index
     * 换了 id 视为新调用另起一槽；name 全量重发（部分供应商）不重复拼接；
     * arguments 对象型只在空时整取，不与字符串增量混拼。 */
    var idx=Number.isInteger(tc.index)&&tc.index>=0&&tc.index<64
      ?tc.index:acc.toolCalls.filter(Boolean).length;
    if(idx>=64)return;
    var cur=acc.toolCalls[idx];
    if(cur&&tc.id&&cur.id&&String(tc.id)!==cur.id){
      idx=acc.toolCalls.length;
      if(idx>=64)return;
      cur=null;
    }
    if(!cur)cur=acc.toolCalls[idx]={id:'',type:'function',function:{name:'',arguments:''}};
    if(tc.id)cur.id=String(tc.id); if(tc.type)cur.type=String(tc.type);
    if(isObj(tc.function)){
      if(tc.function.name){
        var nm=String(tc.function.name),have=cur.function.name;
        if(!have)cur.function.name=nm;
        else if(nm===have){/* 全量重发同一 name */}
        else if(nm.indexOf(have)===0&&nm.length>have.length)cur.function.name=nm;
        else cur.function.name=have+nm;
      }
      if(tc.function.arguments!==undefined&&tc.function.arguments!==null){
        if(typeof tc.function.arguments==='string')
          cur.function.arguments+=tc.function.arguments;
        else if(!cur.function.arguments)
          cur.function.arguments=JSON.stringify(tc.function.arguments);
      }
    }
  });
}
function streamAccFeed(acc,data,flush){
  data=String(data||'');
  /* 10.0.0 缓冲上限：半行/单事件无限增长直接明示溢出，不假完成 */
  var bufMax=typeof V917_SSE_BUF_MAX==='number'?V917_SSE_BUF_MAX:1048576;
  if(acc.sseBuf.length+data.length>bufMax&&data.indexOf('\n')<0){
    acc.bufferOverflow=true;acc.sseBuf='';
    if(!acc.error)acc.error='SSE 缓冲超过上限，已中断不报完成';return}
  if(!flush&&data.indexOf('\n')<0){acc.sseBuf+=data;return}
  acc.sseBuf+=data; var lines=acc.sseBuf.split('\n'); acc.sseBuf=flush?'':lines.pop();
  lines.forEach(function(raw){var line=raw.replace(/\r$/,'');
    if(line===''){if(acc.sseData.length){streamAccDispatch(acc,acc.sseData.join('\n'));acc.sseData=[]}acc.sseEvent='';return}
    if(line.charAt(0)===':'){acc.heartbeats++;return} /* 心跳注释：只计数不冒充内容 */
    if(line.indexOf('data:')===0){acc.sseData.push(line.slice(5).replace(/^ /,''));
      if(acc.sseData.join('').length>bufMax){acc.bufferOverflow=true;acc.sseData=[];
        if(!acc.error)acc.error='SSE 单事件超过上限，已中断不报完成';return}
      var j=acc.sseData.join('\n').trim(); if(j==='[DONE]'){if(acc.sawDone)acc.dupDone++;acc.sawDone=true;acc.sseData=[];return}
      if(/[}\]]$/.test(j))try{JSON.parse(j);streamAccDispatch(acc,j);acc.sseData=[]}catch(e){} return}
    if(line.indexOf('event:')===0){acc.sseEvent=line.slice(6).trim();return}
    if(/^(id|retry):/.test(line))return;
    if(acc.sseData.length){acc.sseData[acc.sseData.length-1]+=line;
      var j2=acc.sseData.join('\n').trim();
      if(/[}\]]$/.test(j2))try{JSON.parse(j2);streamAccDispatch(acc,j2);acc.sseData=[]}catch(e){} return}
    streamAccDispatch(acc,line);});
  if(flush&&acc.sseData.length){streamAccDispatch(acc,acc.sseData.join('\n'));acc.sseData=[]}
}
window.__aiStream=function(id,type,status,data){
var handler=streamHandlers[id]; if(handler){handler(type,status,data);return;}
var r=activeReq;
if(!r||r.id!==id||r.done)return;
r.lastChunkAt=Date.now();
/* 迭代7：停止确认期间到达的 chunk 是「已收到」文本，保留进半截而非丢弃；
 * 终结回调仍按 stopped 收尾并标注中断，不会因多收几字冒充答完。 */
if(type==='chunk'){
r.gotChunk=true;
streamFeed(r,String(data||'')+'\n',false);
if(r.streamError){finishReq(r,'error','请求失败：'+r.streamError.slice(0,500));return}
if(r.answer&&!r.discard){
  setPartial(r,{kind:'chat',text:r.text,answer:r.answer,
    reasoning:(r.reasoning||'').slice(-2000),at:Date.now()});
  persistPartialThrottled(false);
}
renderReq(r);return;
}
if(type==='cancelled'){
/* 用户已停止：cancelled 只收尾，绝不因看门狗先触发就 fallback 再发请求 */
if(r.stopping){finishReq(r,'stopped');return}
if(r.watchdogFired){chatFailed(r,status,data);return}
finishReq(r,'stopped');return}
if(r.stopping&&(type==='done'||type==='error')){finishReq(r,'stopped');return}
if(type==='error'){
chatFailed(r,status,data);return;
}
if(type==='done'){
streamFeed(r,'',true);
if(status<200||status>=300){
chatFailed(r,status,data);return;
}
if(r.streamError){finishReq(r,'error','请求失败：'+r.streamError.slice(0,500));return}
if(data){ // 非流式完整响应
var d=null;try{d=JSON.parse(data)}catch(e){}
if(d){
var c=aiChoiceOf(d);
if(c.error&&!r.answer){finishReq(r,'error','请求失败：'+c.error.slice(0,500));return}
if(c.msg)applyDelta(r,c.msg);
if(c.finishReason)r.finishReason=c.finishReason;
}else if(!r.answer)splitThink(r,String(data));
}
if(!r.answer&&!r.reasoning){
if(!r.gotChunk){chatFailed(r,status,'');return}
finishReq(r,'error','空响应：接口未返回任何内容（不报成功）');return}
r.incomplete=!data&&!r.finishReason&&!r.sawDone;
aiRecordEnd(r.rec,{status:status,meta:aiTakeMeta(r.id),acc:{content:r.answer}},r.incomplete?'STREAM_INCOMPLETE':'');
if(!r.answer&&r.reasoning)r.answer='（只有思考过程，无正文回答）';
if(r.finishReason==='length')r.answer+='\n⚠️ 回复因长度上限被截断，可发送“继续”';
finishReq(r,'ok');
}
};
/* 首次流式请求失败：记录原因，再按统一策略重试 */
function chatFailed(r,status,body){
  var res={ok:false,status:status,body:body,gotChunk:r.gotChunk,timedOut:!!r.watchdogFired,meta:aiTakeMeta(r.id),acc:{content:r.answer}};
  var cat=aiCategorize(res),limit=agentModeCfg().repairRounds;
  aiRecordEnd(r.rec,res,cat);aiModelNote(r.cfg,{error:cat});
  var noStream=!r.gotChunk&&[400,404,422].indexOf(status)>=0;
  if(noStream||(aiErrorInfo(cat)[1]&&(limit>0||!r.gotChunk))){
    chatRecover(r,aiErrorText(cat,res),!r.gotChunk);return}
  var out=body;try{out=aiErrorOf(JSON.parse(body))||out}catch(e){}
  finishReq(r,'error','请求失败：'+aiErrorText(cat,res)+'。'+aiRedact(String(out||'').slice(0,500)))}
function chatShow(r,acc){
  r.answer='';r.rawAnswer='';r.embeddedThink='';r._inThink=false;r._thinkPending='';
  r.baseReasoning=acc.reasoning;splitThink(r,acc.content);renderReq(r)}
function chatRecover(r,note,plain){
  if(r.done)return;
  if(r.stopping){finishReq(r,'stopped');return} /* 停止后不再发请求 */
  /* 看门狗宽限计时器必须清，否则会误杀重试并假称未确认终止 */
  if(r.watchdogGraceTimer){clearTimeout(r.watchdogGraceTimer);r.watchdogGraceTimer=null}
  if(r.watchdogTimer){clearInterval(r.watchdogTimer);r.watchdogTimer=null}
  var before=r.answer,st=r.el.querySelector('.chat-status');
  r.fellBack=true;r.id='';r.watchdogFired=false;st.textContent=note+'，正在重试…';
  if(!B||!B.httpPost){finishReq(r,'error','无网络桥');return}
  clearInterval(r.timer); /* 重试期间状态行由下面的 onStatus 写 */
  v9SeqAiRequest({_v9goal:'chat',_v9need:[],cfg:r.cfg,plain:plain,partial:before,limit:agentModeCfg().repairRounds,taskId:'chat',
    messages:function(){return r.payload.messages},
    stopped:function(){return !!r.stopping||r.done},
    onId:function(id){r.id=id},registerCancel:function(fn){r.httpCancelFn=fn},
    wait:function(fn,ms){r.httpCancelFn=null;r.retryTimer=setTimeout(function(){r.retryTimer=null;if(!r.done)fn()},ms)},
    onStatus:function(t){st.textContent=t+'…（可点停止）'},
    onDelta:function(acc){chatShow(r,acc)}
  }).then(function(res){
    r.httpCancelFn=null;
    if(r.done)return;
    if(res.category==='USER_CANCELLED'){
      if(res.unconfirmed)r.unconfirmedStop=true;
      finishReq(r,'stopped');return}
    if(!res.ok){
      if(!r.answer)r.answer=before;
      finishReq(r,'error','请求失败，共重试 '+res.attempts+' 次：'+res.text+'。'+aiRedact(String(res.body||'').slice(0,300)));return}
    var c=aiChoiceOf(JSON.parse(res.body)),m=c.msg;
    chatShow(r,{content:aiTextOf(m.content),
      reasoning:aiTextOf(m.reasoning_content)||aiTextOf(m.reasoning)||aiTextOf(m.thinking)});
    /* 10.0.0 断流续接标分段来源，不无提示拼成连续答案 */
    if(before&&res.segmentMark)r.answer=before+res.segmentMark+r.answer;
    else if(before)r.answer=before+'\n【断流续接：上段未完成，以下为重新生成的完整回复】\n'+r.answer;
    if(!r.answer)r.answer='（只有思考过程，无正文回答）';
    if(c.finishReason==='length')r.answer+='\n⚠️ 回复因长度上限被截断，可发送“继续”';
    finishReq(r,'ok')})}

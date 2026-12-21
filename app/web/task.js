// v3.2 任务引擎：结构化规划/状态持久化/进度/暂停继续取消/统一工具结果/报告
// 依赖 core.js（lsJson/lsSet/esc/isObj/strOr）；被 chat.js/agent.js 使用。
var TASK_KEY='apkstudio_task_current',TASK_HIST_KEY='apkstudio_task_history';
function taskNow(){return Date.now()}
function normalizePlanItems(items){
  if(!Array.isArray(items))return[];
  return items.slice(0,50).map(function(x,i){
    if(typeof x==='string')return{id:'s'+(i+1),title:x.slice(0,200),status:'pending',
      dependsOn:i?['s'+i]:[],tool:'',risk:'',verify:''};
    if(!isObj(x))return{id:'s'+(i+1),title:String(x).slice(0,200),status:'pending',
      dependsOn:[],tool:'',risk:'',verify:''};
    return{id:strOr(x.id)||('s'+(i+1)),
      title:strOr(x.title||x.name||x.text).slice(0,200)||('步骤 '+(i+1)),
      status:['pending','running','done','failed','skipped'].indexOf(x.status)>=0?x.status:'pending',
      dependsOn:Array.isArray(x.dependsOn)?x.dependsOn.filter(function(d){return typeof d==='string'}).slice(0,10):[],
      tool:strOr(x.tool).slice(0,60),risk:strOr(x.risk).slice(0,200),
      verify:strOr(x.verify).slice(0,200)};
  }).filter(function(s){return s.title});
}
function defaultTaskPlan(hasWs){
  return normalizePlanItems([
    {id:'snapshot',title:hasWs?'任务前快照':'任务前快照（无工作区，明示不可回滚）',
     tool:'snapshotBegin',risk:'快照失败则中止，不冒充可回滚',verify:'快照 id 已记录'},
    {id:'plan',title:'分析目标并规划步骤',dependsOn:['snapshot'],
     verify:'todo_write 结构化步骤已更新'},
    {id:'execute',title:'执行工具修改/分析',dependsOn:['plan'],
     risk:'写操作串行，失败保留现场',verify:'工具结果档位逐项核对'},
    {id:'validate',title:'验证结果（打包/安装/日志按需）',dependsOn:['execute'],
     verify:'只有 verified 可宣称已验证'},
    {id:'report',title:'生成完成报告',dependsOn:['validate']}]);
}
function createTaskRecord(goal,ws,pkg){
  var t={id:'task_'+taskNow()+'_'+Math.floor(Math.random()*1e6),
    goal:String(goal||'').slice(0,2000),wsPath:ws||'',pkg:pkg||'',
    status:'running',createdAt:taskNow(),updatedAt:taskNow(),snapshotId:'',
    steps:defaultTaskPlan(!!ws),toolResults:[],report:null,error:''};
  persistTask(t);return t;
}
function persistTask(t){
  if(!t)return false;t.updatedAt=taskNow();
  try{return lsSet(TASK_KEY,JSON.stringify(t))}catch(e){return false}
}
function loadTask(){
  var t=lsJson(TASK_KEY,null);
  if(!isObj(t)||typeof t.goal!=='string'||!Array.isArray(t.steps))return null;
  t.steps=normalizePlanItems(t.steps);
  if(!Array.isArray(t.toolResults))t.toolResults=[];
  return t;
}
function taskHistory(){var h=lsJson(TASK_HIST_KEY,[]);return Array.isArray(h)?h.filter(isObj):[]}
function archiveTask(t){
  if(!t)return;
  var h=taskHistory().filter(function(x){return x.id!==t.id});
  h.unshift(t);lsSet(TASK_HIST_KEY,JSON.stringify(h.slice(0,20)));
  try{localStorage.removeItem(TASK_KEY)}catch(e){}
}
function taskSetStep(t,id,status,error){
  if(!t)return;
  t.steps.forEach(function(s){if(s.id===id){s.status=status;
    if(status==='running')s.startedAt=taskNow();
    if(status==='done'||status==='failed'||status==='skipped')s.endedAt=taskNow();
    if(error)s.error=String(error).slice(0,500)}});
  persistTask(t);
}
function taskProgress(t){
  if(!t||!t.steps.length)return{done:0,total:0,pct:0};
  var done=t.steps.filter(function(s){return s.status==='done'||s.status==='skipped'}).length;
  return{done:done,total:t.steps.length,pct:Math.round(done*100/t.steps.length)};
}
function toolResultEnvelope(name,result,durationMs){
  var p=(typeof parseResult==='function')?parseResult(result):
    {status:String(result).indexOf('ERROR')===0?'failed':'unverified',
     message:String(result||''),checks:[],warnings:[]};
  var env={success:p.status!=='failed',operation:String(name||''),
    status:p.status,message:String(p.message||'').slice(0,500),
    validation:p.status==='verified'?'passed':p.status==='failed'?'failed':
      p.status==='partial'?'partial':'unverified',
    durationMs:Math.max(0,Math.round(durationMs||0))};
  if(p.checks&&p.checks.length)env.checks=p.checks.slice(0,10);
  if(p.warnings&&p.warnings.length)env.warnings=p.warnings.slice(0,10);
  if(!env.success)env.errorCode=/超时|timeout/i.test(env.message)?'timeout':
    /参数|须为|不合法/.test(env.message)?'invalid_input':'tool_failed';
  return env;
}
function taskRecordTool(t,name,result,durationMs){
  var env=toolResultEnvelope(name,result,durationMs);
  if(t){t.toolResults.push(env);if(t.toolResults.length>100)
    t.toolResults=t.toolResults.slice(-100);persistTask(t)}
  return env;
}
function taskApplyPlan(t,items){
  // todo_write 结构化步骤替换 execute 段，保留 snapshot/report 首尾
  if(!t)return[];
  var steps=normalizePlanItems(items);
  if(!steps.length)return t.steps;
  var head=t.steps.filter(function(s){return s.id==='snapshot'});
  var tail=t.steps.filter(function(s){return s.id==='validate'||s.id==='report'});
  steps.forEach(function(s,i){if(s.id==='snapshot'||s.id==='validate'||s.id==='report')
    s.id='plan'+(i+1)});
  t.steps=head.concat(steps).concat(tail);
  taskSetStep(t,'plan','done');persistTask(t);
  return t.steps;
}
function taskReport(t,finalText){
  var p=taskProgress(t);
  var ok=t.toolResults.filter(function(r){return r.success}).length;
  var bad=t.toolResults.length-ok;
  var rep={taskId:t.id,goal:t.goal,status:t.status,
    durationMs:taskNow()-t.createdAt,snapshotId:t.snapshotId||'',
    wsPath:t.wsPath,stepsDone:p.done,stepsTotal:p.total,
    toolsOk:ok,toolsFailed:bad,
    failedSteps:t.steps.filter(function(s){return s.status==='failed'})
      .map(function(s){return s.title+(s.error?'：'+s.error:'')}),
    summary:String(finalText||'').slice(0,1000),
    unverified:'真机执行结果未自动验证的项以工具档位为准，未验证不报已验证'};
  t.report=rep;persistTask(t);return rep;
}
function taskReportText(rep){
  return '📋 任务报告\n目标：'+rep.goal.slice(0,200)+
    '\n状态：'+rep.status+' · 耗时 '+Math.round(rep.durationMs/1000)+'s'+
    '\n步骤：'+rep.stepsDone+'/'+rep.stepsTotal+
    ' · 工具成功 '+rep.toolsOk+' / 失败 '+rep.toolsFailed+
    '\n快照：'+(rep.snapshotId||'无（不可回滚）')+
    (rep.failedSteps.length?'\n失败步骤：'+rep.failedSteps.join('；'):'')+
    '\n'+rep.unverified;
}
function renderTaskCard(run){
  if(!run||!run.task)return;
  var t=run.task,p=taskProgress(t);
  if(!run.taskEl){
    var el=document.createElement('div');el.className='chat-ai task-card';
    $('chatLog').appendChild(el);run.taskEl=el;
  }
  var icon={pending:'☐',running:'▶',done:'✅',failed:'❌',skipped:'⏭'};
  run.taskEl.innerHTML='<b>📋 任务</b> '+esc(t.status)+' · 进度 '+p.done+'/'+p.total+
    '（'+p.pct+'%）<div style="height:6px;background:#ddd;border-radius:3px;margin:6px 0">'+
    '<div style="height:6px;width:'+p.pct+'%;background:#ff6900;border-radius:3px"></div></div>'+
    t.steps.map(function(s){return '<div class="small">'+(icon[s.status]||'☐')+' '+
      esc(s.title)+(s.tool?' · '+esc(s.tool):'')+
      (s.error?' · '+esc(s.error.slice(0,100)):'')+'</div>'}).join('')+
    '<div style="margin-top:6px"><button class="ghost" data-act="pause">⏸ 暂停</button> '+
    '<button class="ghost" data-act="resume">▶ 继续</button> '+
    '<button class="ghost" data-act="cancel">⏹ 取消</button></div>';
  var btns=run.taskEl.querySelectorAll?run.taskEl.querySelectorAll('button'):[];
  for(var i=0;i<btns.length;i++)(function(b){
    b.onclick=function(){var a=b.getAttribute&&b.getAttribute('data-act');
      if(a==='pause'&&run.pauseTask)run.pauseTask();
      else if(a==='resume'&&run.resumeTask)run.resumeTask();
      else if(a==='cancel'&&typeof stopAgent==='function')stopAgent();};
  })(btns[i]);
}
function restoreInterruptedTask(){
  var t=loadTask();
  if(!t)return null;
  if(['running','paused','queued'].indexOf(t.status)>=0){
    t.status='interrupted';
    t.steps.forEach(function(s){if(s.status==='running'){s.status='failed';
      s.error='应用重启时中断，现场保留，未自动重跑'}});
    t.error='应用重启中断，现场保留（快照/步骤/工具结果可查），未自动重跑';
    persistTask(t);archiveTask(t);
    return t;
  }
  return null;
}

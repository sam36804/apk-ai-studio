/* 9.0.1 核心引擎接入：v9任务记录接真实Agent生命周期，持久化可重启读取。 */
var V9_TASK_KEY='apkstudio_v9_tasks';
var v9SeqLoadError='';
function v9SeqLoad(){try{var raw=localStorage.getItem(V9_TASK_KEY)||'[]';var v=JSON.parse(raw);if(!Array.isArray(v))throw new Error('任务存储不是数组');return v}catch(e){v9SeqLoadError='v9任务存储损坏: '+String(e&&e.message||e);try{localStorage.setItem(V9_TASK_KEY+'.corrupt',String(localStorage.getItem(V9_TASK_KEY)||''))}catch(e2){}if(typeof toast==='function')toast(v9SeqLoadError+'（原数据已隔离保留，未静默清空）');return[]}}
var v9SeqSaveError='';
function v9SeqSave(list){try{localStorage.setItem(V9_TASK_KEY,JSON.stringify(list.slice(-50)));v9SeqSaveError='';return true}catch(e){v9SeqSaveError='v9任务状态保存失败: '+String(e&&e.message||e);if(typeof toast==='function')toast(v9SeqSaveError+'（状态未落盘，不假装已更新）');return false}}
function v9SeqGet(id){return v9SeqLoad().filter(function(t){return t.id===id})[0]||null}
function v9SeqPut(task){var l=v9SeqLoad(),i=l.map(function(t){return t.id}).indexOf(task.id);task.updatedAt=Date.now();if(i>=0)l[i]=task;else l.push(task);task._saveFailed=!v9SeqSave(l);return task}
function v9SeqPath(from,to){var q=[[from]],seen={};seen[from]=1;while(q.length){var p=q.shift(),cur=p[p.length-1];if(cur===to)return p;(V9_TRANSITIONS[cur]||[]).forEach(function(n){if(seen[n])return;/* 9.0.14: VERIFYING 与终态不得作中间站自动补路，证据门不可路过 */if(n!==to&&['VERIFYING','VERIFIED','PARTIAL','UNVERIFIED','FAILED','NEEDS_RECOVERY','CANCELLED','SUCCEEDED'].indexOf(n)>=0)return;seen[n]=1;q.push(p.concat(n))})}return null}
function v9SeqMove(task,to,reason,evidenceRef){var p=v9SeqPath(task.status,to);if(!p){task.history=task.history||[];task.history.push({from:task.status,to:to,at:Date.now(),reason:String(reason||''),evidenceRef:String(evidenceRef||''),result:'REJECTED_ILLEGAL'});v9SeqPut(task);return{ok:false,error:'无合法路径 '+task.status+'->'+to}}for(var i=1;i<p.length;i++){var r=v9Transition(task,p[i],reason,evidenceRef);if(!r.ok){v9SeqPut(task);return r}}v9SeqPut(task);return{ok:!task._saveFailed,status:task.status,error:task._saveFailed?v9SeqSaveError:''}}
var V9_LT_MAP={DRAFT:'CREATED',PLANNED:'PLANNING',RUNNING:'RUNNING',WAITING_MODEL:'RUNNING',WAITING_TOOL:'RUNNING',PAUSED:'PAUSED',RECOVERING:'RECOVERING',SUCCEEDED:'SUCCEEDED',FAILED:'FAILED',CANCELLED:'CANCELLED'};
function v9SeqFromLt(s){return V9_LT_MAP[s]||'NEEDS_USER'}
function v9SeqError(run,e,where){var t=run&&run.v9taskId&&v9SeqGet(run.v9taskId);var msg=String((e&&e.message)||e||'未知错误');if(t){t.error=msg;t.errorAt=Date.now();t.errorWhere=where||'';v9SeqPut(t)}return msg}
function v9SeqStart(run,text,resume){
 try{
  var id=run.taskId||('v9'+Date.now().toString(36)+Math.floor(Math.random()*1e6).toString(36));
  run.v9taskId=id;var t=v9SeqGet(id);
  if(!t){t={id:id,goal:String(text||''),status:'CREATED',createdAt:Date.now(),updatedAt:Date.now(),history:[],evidence:[],plan:null,ws:(typeof wsPath!=='undefined'?wsPath:''),model:run.cfg&&run.cfg.model||'',schema:9};v9SeqPut(t)}
  if(resume&&['VERIFIED','CANCELLED'].indexOf(t.status)<0)v9SeqMove(t,'RECOVERING','断点恢复');
  v9SeqMove(t,'RUNNING',resume?'恢复执行':'Agent启动');
  if(run.statusEl)run.statusEl.textContent+='（任务 '+id+'）';
  return t;
 }catch(e){if(typeof toast==='function')toast('v9任务记录失败：'+v9SeqError(run,e,'start'));return null}}
function v9SeqFinish(run,finalText,disp){
 var t=run.v9taskId&&v9SeqGet(run.v9taskId);if(!t)return null;
 t.result=String(finalText||'').slice(0,4000);t.step=run.step||0;t.toolCount=(run.toolLog||[]).length;
 if(run.discard)v9SeqMove(t,'CANCELLED','用户清空');
 else if(disp&&disp.keep){t.error=disp.reason||'';v9SeqMove(t,'PAUSED',disp.reason||'保留断点')}
 else if(run.clFailed){t.error=run.clFailed;v9SeqMove(t,'FAILED',run.clFailed)}
 else v9SeqMove(t,'VERIFYING','Agent答完，证据独立复核定稿（未定稿不标完成）');
 return v9SeqPut(t)}
function v9SeqPause(run){var t=run&&run.v9taskId&&v9SeqGet(run.v9taskId);if(t)v9SeqMove(t,'PAUSED','用户暂停')}
function v9SeqResume(run){var t=run&&run.v9taskId&&v9SeqGet(run.v9taskId);if(t)v9SeqMove(t,'RUNNING','用户恢复')}
function v9SeqCancel(run){var t=run&&run.v9taskId&&v9SeqGet(run.v9taskId);if(t){t.cancelRequestedAt=Date.now();v9SeqPut(t)}}
function v9SeqHeartbeat(run){var t=run&&run.v9taskId&&v9SeqGet(run.v9taskId);if(t){t.phase=run.phase;t.phaseDetail=run.phaseDetail;t.step=run.step||0;v9SeqPut(t)}}
function v9SeqMigrateOld(pt){if(!pt||!pt.text)return null;var id=pt.taskId||('v9old'+(pt.startedAt||Date.now()));if(v9SeqGet(id))return v9SeqGet(id);
 var t={id:id,goal:pt.text,status:'PAUSED',createdAt:pt.startedAt||Date.now(),updatedAt:Date.now(),history:[{from:'CREATED',to:'PAUSED',at:Date.now(),reason:'旧pendingTask兼容迁移'}],evidence:[],plan:null,ws:pt.wsPath||'',schema:9,migrated:true};return v9SeqPut(t)}

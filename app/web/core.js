

window.onerror=function(m){try{toast('出错：'+String(m).slice(0,120))}catch(e){}};
var APP_VERSION='2.8.0'; // 版本号单一来源（build.sh 同步由发布流程处理）
var B=window.AndroidBridge||null,apps=[],current=null,report=null,reportForWs='',wsPath='',curDir='',editPath='',returnToChat=false;
var wsGen=0,fileGen=0,mfGen=0,dexGen=0,searchGen=0,arscGen=0,logGen=0,termGen=0;
function aiChatUrl(base){var b=String(base||'').trim().replace(/\/+$/,'');
  return /\/chat\/completions$/i.test(b)?b:b+'/chat/completions'}
function updateTargetBar(){
  var has=!!(current&&(current.pkg||wsPath));
  $('targetName').textContent=has?('🎯 '+(current.name||current.pkg)):'未选择分析应用';
  $('targetPkg').textContent=has?((current.pkg||'')+(wsPath?' · 工作区 '+wsPath:'')):'点「选择应用」选应用，或在文件管理器/微信里把 APK 分享到工坊直接打开';
  $('targetIco').textContent=has?(current.name||current.pkg||'📱').slice(0,1):'📱';
  $('targetBtn').textContent=has?'切换应用':'选择应用';
  $('targetClear').style.display=has?'':'none';
}
function clearTarget(){
  if(typeof agentRun!=='undefined'&&agentRun){toast('Agent 运行/停止确认中，先停止并等确认结束再清除目标');return false}
  if(typeof confirmDiscardEditor==='function'&&!confirmDiscardEditor('清除目标'))return false;
  wsGen++;fileGen++;mfGen++;current=null;report=null;reportForWs='';wsPath='';curDir='';
  if(typeof resetEditorState==='function')resetEditorState();else editPath='';
  if(typeof mfOrig!=='undefined')mfOrig=null;
  if(typeof mfClearInputs==='function')mfClearInputs();
  var mfi=$('mfInfo');if(mfi)mfi.textContent='先打开工作区';
  var mfr=$('mfResult');if(mfr)mfr.textContent='';
  var rp=$('report');if(rp)rp.textContent='暂无报告，先打开工作区';
  var ec=$('editorCard');if(ec)ec.style.display='none';
  updateTargetBar();toast('已清除分析目标');return true}
function openPicker(){
  if(B&&!apps.length){try{apps=JSON.parse(B.listApps()||'[]')}catch(e){}}
  $('pickerScrim').style.display='block';$('picker').style.display='block';
  renderPicker();
}
function closePicker(){$('pickerScrim').style.display='none';$('picker').style.display='none'}
function renderPicker(){
  var q=($('pickerSearch').value||'').toLowerCase();
  var ps=[];if(B){try{ps=JSON.parse(B.listProjects()||'[]')}catch(e){}}
  ps=ps.filter(function(p){return !q||p.name.toLowerCase().indexOf(q)>=0});
  var pp=$('pickerProjects');pp.innerHTML=ps.length?'':'暂无工作区';
  ps.forEach(function(p){var row=document.createElement('div');row.className='app-row';
    row.innerHTML='<div class="app-ico">📂</div><div><b></b><br><span class="pkg"></span></div>';
    row.querySelector('b').textContent=p.name;row.querySelector('.pkg').textContent=p.path;
    row.onclick=function(){pickerProject(p.path,p.name)};pp.appendChild(row)});
  var list=apps.filter(function(a){return !q||a.name.toLowerCase().indexOf(q)>=0||a.pkg.toLowerCase().indexOf(q)>=0});
  $('pickerApps').innerHTML=(list.length>100?'<div class="small">共 '+list.length+' 个，只显示前 100，输入关键词缩小范围</div>':'')+list.slice(0,100).map(function(a){
    return '<div class="app-row" onclick="pickerApp('+apps.indexOf(a)+')"><div class="app-ico">'+esc(a.name.slice(0,1))+'</div><div><b>'+esc(a.name)+'</b><br><span class="pkg">'+esc(a.pkg)+'</span></div></div>';
  }).join('')||(B?'没有应用':'浏览器预览模式无应用列表');
}
function pickerApp(i){closePicker();returnToChat=true;openApp(i)}
function pickerProject(path,name){closePicker();returnToChat=true;openProject(path,name)}
function pickerPickFile(){closePicker();returnToChat=true;pickFromSystem()}
function pickerOpenPath(){var p=$('pickerPath').value.trim();if(!p){toast('先填 APK 路径');return}closePicker();returnToChat=true;$('apkPath').value=p;openByPath()}
function $(id){return document.getElementById(id)}
function toast(t){var el=$('toast');el.textContent=t;el.style.display='block';
  setTimeout(function(){el.style.display='none'},2600)}
var chatSink={set html(v){var e=$('chatLog');if(e.insertAdjacentHTML)e.insertAdjacentHTML('beforeend',v);else e.innerHTML+=v}};
function showDiff(path,a,b){
  var x=String(a).split('\n'),y=String(b).split('\n'),p=0,q=0;
  while(p<x.length&&p<y.length&&x[p]===y[p])p++;
  while(q<x.length-p&&q<y.length-p&&x[x.length-1-q]===y[y.length-1-q])q++;
  function rows(l,c,m){return l.slice(p,l.length-q).slice(0,100).map(function(t){return '<div class="'+c+'">'+m+' '+esc(t)+'</div>'}).join('')}
  chatSink.html='<details class="diff"><summary>📝 '+esc(path)+'（第 '+(p+1)+' 行起，-'+(x.length-p-q)+' +'+(y.length-p-q)+'）</summary>'+rows(x,'del','-')+rows(y,'add','+')+'</details>';
}
function esc(s){return String(s==null?'':s).replace(/[&<>"']/g,function(c){
  return {'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]})}
function fmtSize(n){return n>1048576?(n/1048576).toFixed(1)+' MB':n>1024?Math.round(n/1024)+' KB':n+' B'}
document.querySelectorAll('nav button').forEach(function(b){
  b.onclick=function(){switchPage(b.dataset.page)};
});
function toggleTheme(){var light=document.body.classList.toggle('light');
  localStorage.setItem('apkstudio_theme',light?'light':'dark');
  $('themeBtn').textContent=light?'🌙':'☀️'}
function confirmExecOn(){return localStorage.getItem('apkstudio_confirm_exec')==='1'}
function setConfirmExec(on){localStorage.setItem('apkstudio_confirm_exec',on?'1':'0');toast(on?'已开启执行前确认':'已关闭确认，AI 直接执行')}
function agentMaxSteps(){var n=parseInt(localStorage.getItem('apkstudio_agent_steps')||'50',10);return isNaN(n)||n<1?50:Math.min(n,500)}
function setAgentMaxSteps(v){var n=parseInt(v,10);if(isNaN(n)||n<1)n=50;localStorage.setItem('apkstudio_agent_steps',String(Math.min(n,500)));toast('Agent 步数上限 '+agentMaxSteps())}
setTimeout(function(){var c=$('confirmExec');if(c)c.checked=confirmExecOn();var m=$('agentMaxSteps');if(m)m.value=agentMaxSteps()},0);
if(localStorage.getItem('apkstudio_theme')==='light'){document.body.classList.add('light');
  setTimeout(function(){$('themeBtn').textContent='🌙'},0)}
var PAGE_TITLES={chat:'对话',apps:'应用',tools:'工具箱',term:'终端',me:'我的',files:'工作区文件',analysis:'分析',test:'日志 / 打包',plugin:'插件模板',mcp:'MCP',perf:'性能',browser:'浏览器',exp:'实验功能'};
var NAV_OF={files:'tools',analysis:'tools',test:'tools',plugin:'tools',mcp:'tools',perf:'tools',browser:'tools',exp:'tools'};
function switchPage(p){
  var nav=NAV_OF[p]||p;
  document.querySelectorAll('nav button').forEach(function(x){
    x.classList.toggle('on',x.dataset.page===nav)});
  document.querySelectorAll('.page').forEach(function(x){
    x.classList.toggle('on',x.id==='page-'+p)});
  $('pageTitle').textContent=PAGE_TITLES[p]||'APK AI 工坊';
  window.scrollTo(0,0);
  if(p==='perf')refreshPerf();
}
if(B){
  try{$('rootStatus').textContent='root: '+B.rootCheck();$('storageInfo').textContent='工作区位置：'+B.storageInfo()}catch(e){$('rootStatus').textContent='root 检测失败'}
  try{apps=JSON.parse(B.listApps()||'[]')}catch(e){apps=[]}
  renderProjects();
}else{$('rootStatus').textContent='浏览器预览模式'}
function renderApps(){
  var q=($('appSearch').value||'').toLowerCase();
  var list=apps.filter(function(a){return !q||a.name.toLowerCase().indexOf(q)>=0||a.pkg.indexOf(q)>=0});
  $('appList').innerHTML=(list.length>100?'<div class="small">共 '+list.length+' 个，只显示前 100，输入关键词缩小范围</div>':'')+list.slice(0,100).map(function(a){
    return '<div class="app-row" onclick="openApp('+apps.indexOf(a)+')">'+
      '<div class="app-ico">'+esc(a.name.slice(0,1))+'</div>'+
      '<div><b>'+esc(a.name)+'</b><br><span class="pkg">'+esc(a.pkg)+'</span></div></div>';
  }).join('')||'没有应用';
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
  if(result.indexOf('ERROR')===0){toast(result);return}
  var parts=result.split('\n');
  openWorkspace(parts[0],parts[1],parts[2],{name:parts[2],pkg:parts[1],path:parts[0],fromFile:true});
};
window.__sharePending=function(){switchPage('chat');toast('收到分享的 APK，正在导入…')};
window.__shareCallback=function(result){
  switchPage('chat');
  if(result.indexOf('ERROR')===0){toast(result);return}
  var parts=result.split('\n');
  var extra=parseInt(parts[3]||'1',10);
  returnToChat=true;
  toast('已收到分享，正在打开分析：'+parts[2]+(extra>1?'（共导入 '+extra+' 个，先打开第一个）':''));
  openWorkspace(parts[0],parts[1],parts[2],{name:parts[2],pkg:parts[1],path:parts[0],fromFile:true});
};
function openByPath(){
  var p=$('apkPath').value.trim();if(!p)return;
  var name=p.split('/').pop().replace(/\.apk$/i,'');
  openWorkspace(p,name,name,{name:name,pkg:name,path:p,fromFile:true});
}
function fileIcon(f){
  if(f.dir)return '📁';
  var n=f.name.toLowerCase();
  if(n.endsWith('.dex'))return '🧩';
  if(n.endsWith('.so'))return '⚙️';
  if(n.endsWith('.xml'))return '📄';
  if(n.endsWith('.json')||n.endsWith('.txt')||n.endsWith('.html')||n.endsWith('.js'))return '📝';
  if(n.endsWith('.png')||n.endsWith('.jpg')||n.endsWith('.webp'))return '🖼️';
  if(n.endsWith('.arsc'))return '🗂️';
  return '📦';
}
function goDir(p){curDir=p;renderFiles()}
function goUp(){curDir=curDir.split('/').slice(0,-1).join('/');renderFiles()}
var editorDirty=false,editorFont=12.5;
var editLoading=false,editSaving=false,editLoadSeq=0,hexOffset=0,hexTotal=0,hexEnd=0;var HEX_PAGE=8192;
var editMode='none'; // none|loading|text-full|text-partial|image|hex|manifest|error
function editFullyLoaded(){return editMode==='text-full'}
function setEditMode(m){
  editMode=m;
  var ed=$('editor'),sb=$('saveBtn');
  if(ed)ed.readOnly=(m!=='text-full'&&m!=='text-partial');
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
function markDirty(){if(editMode!=='text-full'&&editMode!=='text-partial')return;
  editorDirty=true;$('editorTitle').textContent=editPath.split('/').pop()+' ●未保存'}
function findInFile(){var q=$('findText').value;if(!q)return;var ed=$('editor');
  var i=ed.value.indexOf(q,ed.selectionEnd||0);if(i<0)i=ed.value.indexOf(q);
  if(i<0){toast('没找到');return}ed.focus();ed.setSelectionRange(i,i+q.length);
  var line=ed.value.slice(0,i).split('\n').length;toast('第 '+line+' 行')}
function toggleWrap(){var ed=$('editor');ed.wrap=ed.wrap==='off'?'soft':'off';toast(ed.wrap==='off'?'不换行':'自动换行')}
function fontStep(d){editorFont=Math.max(10,Math.min(20,editorFont+d));$('editor').style.fontSize=editorFont+'px'}
function closeEditor(){
  if(typeof confirmDiscardEditor==='function'){if(!confirmDiscardEditor('关闭编辑器'))return}
  else if(editorDirty&&!confirm('有未保存修改，确定关闭？'))return;
  if(typeof resetEditorState==='function')resetEditorState();
  else{fileGen++;$('editorCard').style.display='none';editPath='';editorDirty=false;setEditMode('none')}}
function kv(k,v){return '<div class="kv"><span>'+k+'</span><b>'+esc(v)+'</b></div>'}
function saveAi(){
  localStorage.setItem('apkstudio_ai',JSON.stringify({
    baseUrl:$('aiBaseUrl').value.trim(),model:$('aiModel').value.trim(),key:$('aiKey').value.trim()}));
  $('aiStatus').textContent='已保存';
}
(function(){try{var s=JSON.parse(localStorage.getItem('apkstudio_ai')||'{}');
  $('aiBaseUrl').value=s.baseUrl||'';$('aiModel').value=s.model||'';$('aiKey').value=s.key||'';
}catch(e){}})();
var aiCallbacks={},seq=0,chatHistory=[];
var stopGateBlocked=false,stopGateTimer=null,stopGatePolling=false,unpackInFlight=0; // 未确认停止/解包中闸门：确认前不启动下一任务
var activeReq=null,chatQueue=[],holdPump=false,insertHeadCount=0; // 队首插入项数，保多次插入顺序
function clearChat(){
  var wasBusy=chatBusy();
  chatQueue=[];insertHeadCount=0;
  if(typeof agentRun!=='undefined'&&agentRun)agentRun.discard=true;
  if(activeReq)activeReq.discard=true;
  stopChat(true);renderQueue();chatHistory=[];$('chatLog').innerHTML='';$('chatCtxInfo').textContent='';
  var tl=$('todoList');if(tl)tl.innerHTML='';
  if(typeof autosave==='function')autosave();
  toast(wasBusy?'对话已清空；当前任务停止确认中，确认前不会开始新任务':'对话已清空')}
window.__aiCallback=function(id,ok,status,body,headers){var cb=aiCallbacks[id];delete aiCallbacks[id];if(cb)cb(ok,status,body,headers)}; // headers 转发（MCP session id 在此）
function chatBusy(){return !!activeReq||(typeof agentRun!=='undefined'&&!!agentRun)}
function setChatBusy(busy){try{if(B&&B.keepAlive)B.keepAlive(!!busy)}catch(e){}
  $('stopBtn').style.display=busy?'':'none';
  $('stopBtn').textContent=(typeof agentRun!=='undefined'&&agentRun)?'⏹ 停止 Agent':'⏹ 停止';
  $('insertRow').style.display=busy?'flex':'none';
  $('sendBtn').textContent=busy?'排队发送':'发送 ➤';
  $('chatInput').placeholder=busy?'AI/Agent 执行中…可输入新要求，点「插入并继续」或「排队发送」（不会并发跑第二个）':'问 Agent，或下达任务…';
}
function renderQueue(){
  $('queueList').innerHTML=chatQueue.map(function(q,i){
    return '<div class="queue-item"><span class="grow">⏳ 排队 '+(i+1)+'：'+esc(q.slice(0,80))+'</span>'+
      '<button class="ghost" style="padding:4px 10px" onclick="dropQueue('+i+')">✕</button></div>'}).join('');
}
function dropQueue(i){if(i<insertHeadCount)insertHeadCount--;chatQueue.splice(i,1);renderQueue()}
function queueChat(){
  var t=$('chatInput').value.trim();if(!t){toast('先输入要排队的要求');return}
  chatQueue.push(t);$('chatInput').value='';renderQueue();toast('已排队，当前回复完自动发送');
}
function stopChat(silent){
  if(typeof agentRun!=='undefined'&&agentRun){
    if(typeof stopAgent==='function')stopAgent();
    if(!silent)toast('正在停止 Agent，等 Java 确认终止后才算停（保留已完成步骤与已改文件）');return}
  if(!activeReq)return;
  var r=activeReq;
  if(r.stopping){if(!silent)toast('停止确认中，等 Java 回调…');return}
  r.stopping=true;r.stopAt=Date.now();
  if(r.httpCancelFn)r.httpCancelFn();
  else if(B&&B.httpCancel)B.httpCancel(r.id);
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
  $('chatInput').value='';
  // 先插队首再停：暂停态 stop 会同步 finish 并 pump，若先停后插，
  // 旧排队消息会抢在插入项前面跑。holdPump 挡住 finish 内的 pump。
  chatQueue.splice(insertHeadCount,0,'【中途插入要求，请结合上面已答内容继续】'+t);
  insertHeadCount++;
  renderQueue();
  holdPump=true;try{stopChat(true)}finally{holdPump=false}
  pumpQueue();
  if(chatBusy())toast('已插入队首，当前任务确认停止后立即发送');
}
function pumpQueue(){
  if(holdPump)return; // insertChat 停止收尾期间不抢跑，插入项就位后统一 pump
  if(chatBusy()||!chatQueue.length)return;
  if(stopGateBlocked||unpackInFlight>0)return; // 未确认停止/解包未落盘完，不启动下一任务
  if(insertHeadCount>0)insertHeadCount--;
  var t=chatQueue.shift();renderQueue();sendChat(t);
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
    think.querySelector('summary').textContent='💭 思考过程（'+r.reasoning.length+' 字，点开看）';
    think.querySelector('.think-body').textContent=r.reasoning;
  }else think.style.display='none';
  r.el.querySelector('.chat-answer').textContent=r.answer||(r.done?'':'…');
}
function finishReq(r,how,errText){
  if(!r||r.done)return;
  r.done=true;r.end=Date.now();
  clearInterval(r.timer);if(r.stopTimer)clearInterval(r.stopTimer);
  if(activeReq===r)activeReq=null;
  setChatBusy(false);
  if(how==='ok'){
    r.doneLabel='✅ 已完成';
    if(!r.discard){chatHistory.push({role:'user',content:r.text});
    chatHistory.push({role:'assistant',content:r.answer});}
  }else if(how==='stopped'){
    r.doneLabel='⏹ 已停止（保留已答部分）';
    if(r.answer&&!r.discard){
      chatHistory.push({role:'user',content:r.text});
      chatHistory.push({role:'assistant',content:r.answer+'\n（此回答被用户中途停止，未答完）'});
    }
  }else{
    r.doneLabel='❌ 失败';
    if(!r.answer)r.answer=errText||'请求失败';
  }
  if(chatHistory.length>20)chatHistory=chatHistory.slice(-20);
  renderReq(r);
  if(r.el)r.el.scrollIntoView({behavior:'smooth'});
  if(!holdPump)pumpQueue();
}
function splitThink(r,delta){
  // 处理正文里内嵌的 <think>...</think>
  r.rawAnswer=(r.rawAnswer||'')+delta;
  var raw=r.rawAnswer,ans='',think='',i=0;
  while(i<raw.length){
    var a=raw.indexOf('<think>',i);
    if(a<0){ans+=raw.slice(i);break}
    ans+=raw.slice(i,a);
    var b=raw.indexOf('</think>',a+7);
    if(b<0){think+=raw.slice(a+7);i=raw.length}
    else{think+=raw.slice(a+7,b);i=b+8}
  }
  r.answer=ans;
  r.embeddedThink=think;r.reasoning=r.baseReasoning+think;
}
function applyDelta(r,msg){
  if(!msg)return;
  var think=msg.reasoning_content||msg.reasoning||msg.thinking||'';
  if(think){r.baseReasoning+=think;r.reasoning=r.baseReasoning+(r.embeddedThink||'');}
  var content=msg.content||'';
  if(content)splitThink(r,content);
  renderReq(r);
}
window.__aiStream=function(id,type,status,data){
  var r=activeReq;
  if(!r||r.id!==id||r.done)return;
  if(r.stopping&&type==='chunk')return;
  if(type==='chunk'){
    r.gotChunk=true;
    var line=String(data||'');
    if(line.indexOf('data:')===0)line=line.slice(5).trim();
    if(!line||line==='[DONE]'){renderReq(r);return}
    try{
      var d=JSON.parse(line);
      var ch=(d.choices||[])[0]||{};
      applyDelta(r,ch.delta||ch.message||{});
    }catch(e){/* 非 JSON 行忽略 */}
    return;
  }
  if(type==='cancelled'){finishReq(r,'stopped');return}
  if(r.stopping&&(type==='done'||type==='error')){finishReq(r,'stopped');return}
  if(type==='error'){
    if(!r.gotChunk&&!r.answer&&!r.fellBack){fallbackNonStream(r,'流式连接失败，改非流式重试…');return}
    finishReq(r,'error','请求失败：'+String(data||'').slice(0,500));return;
  }
  if(type==='done'){
    if(status<200||status>=300){
      if(!r.answer&&!r.fellBack&&(status===400||status===404||status===422)){
        fallbackNonStream(r,'接口不支持流式（HTTP '+status+'），改非流式重试…');return;
      }
      var out=data;try{out=JSON.parse(data).error.message||out}catch(e){}
      finishReq(r,'error','请求失败（HTTP '+status+'）：'+String(out).slice(0,500));return;
    }
    if(data){ // 非流式完整响应
      try{
        var d=JSON.parse(data);
        var msg=((d.choices||[])[0]||{}).message||{};
        applyDelta(r,msg);
      }catch(e){if(!r.answer)splitThink(r,String(data))}
    }
    finishReq(r,'ok');
  }
};
function fallbackNonStream(r,note){
  r.fellBack=true;
  r.el.querySelector('.chat-status').textContent=note;
  var payload=JSON.parse(JSON.stringify(r.payload));delete payload.stream;
  if(!B||!B.httpPost){finishReq(r,'error','无网络桥');return}
  if(typeof httpPostTracked==='function'){
    httpPostTracked(r.url,r.headers,JSON.stringify(payload),{
      onId:function(id){r.id=id},
      registerCancel:function(fn){r.httpCancelFn=fn}}).then(function(res){
      r.httpCancelFn=null;
      if(r.done)return;
      if(r.stopping||res.cancelled){finishReq(r,'stopped');return}
      if(!res.ok){finishReq(r,'error','请求失败（HTTP '+res.status+'）：'+String(res.body).slice(0,500));return}
      try{var d=JSON.parse(res.body);
        applyDelta(r,((d.choices||[])[0]||{}).message||{});
      }catch(e){splitThink(r,String(res.body))}
      finishReq(r,'ok');
    });
  }else finishReq(r,'error','无网络桥');
}

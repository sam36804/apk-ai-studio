function sendChat(prefill){
  var s;try{s=JSON.parse(localStorage.getItem('apkstudio_ai')||'{}')}catch(e){s={}}
  if(!s.baseUrl||!s.model||!s.key){alert('先填 AI 设置');return}
  var text=prefill||$('chatInput').value.trim();if(!text)return;
  if(chatBusy()){ // Agent 或普通聊天任一在跑，一律排队，绝不并发第二个 Agent
    chatQueue.push(text);if(!prefill)$('chatInput').value='';renderQueue();
    toast('已排队，当前任务完自动发送');return;
  }
  if(stopGateBlocked){ // 未确认停止期间不启动下一任务（含普通聊天，不插队）
    chatQueue.push(text);if(!prefill)$('chatInput').value='';renderQueue();
    toast('未确认停止：进程树可能仍在运行，已排队，确认终止后自动发送');return;
  }
  if($('agentMode').checked){$('chatInput').value='';sendAgent(text,s);return}
  var m=text.match(/^\s*(?:请|帮我)?(?:把)?版本号?(?:修)?改(?:为|成|到)\s*(\d+\.\d+\.\d+)\s*(?:并打包)?[。！!]?\s*$/);
  if(m){
    chatSink.html='<div class="chat-me">'+esc(text)+'</div>';
    $('chatInput').value='';
    setTimeout(function(){
      chatSink.html='<div class="chat-ai">'+esc(packVersion(m[1]))+'</div>';
    },60);
    return;
  }
  chatSink.html='<div class="chat-me">'+esc(text)+'</div>';
  $('chatInput').value='';
  var ctx='当前分析目标：'+(current?((current.name||'')+' ('+(current.pkg||'')+')，工作区 '+wsPath):'未选择')+'\n';
  if(report&&reportForWs===wsPath)ctx+='当前 APK 分析报告：'+JSON.stringify(report).slice(0,5000)+'\n';
  if(editPath)ctx+='当前打开的文件 '+editPath+'（模式 '+(typeof editMode!=='undefined'?editMode:'?')+(typeof editMode!=='undefined'&&editMode!=='text-full'?'，非完整文本、勿当全文':'')+'）内容：\n'+$('editor').value.slice(0,6000);
  var msgs=[{role:'system',content:($('sysPrompt').value.trim()||'你是 Android APK 分析与修改助手，回答简洁直接。')+'\n'+(SKILLS[$('skillSel').value]||'')+'\n'+ctx}]
    .concat(chatHistory.slice(-10)).concat([{role:'user',content:text}]);
  $('chatCtxInfo').textContent='上下文：报告 '+((report&&reportForWs===wsPath)?'有':'无')+' · 当前文件 '+(editPath?editPath.split('/').pop():'无')+' · 历史 '+Math.min(chatHistory.length,10)+' 条';
  var payload={model:s.model,temperature:0,messages:msgs,stream:true};
  var bubble=document.createElement('div');bubble.className='chat-ai';
  bubble.innerHTML='<div class="chat-status">已发送，等待响应…</div>'+
    '<details class="think" style="display:none"><summary>💭 思考过程</summary><div class="think-body"></div></details>'+
    '<div class="chat-answer">…</div>';
  $('chatLog').appendChild(bubble);
  bubble.scrollIntoView({behavior:'smooth'});
  var r={id:'cb'+(++seq),text:text,answer:'',rawAnswer:'',reasoning:'',baseReasoning:'',embeddedThink:'',
    start:Date.now(),el:bubble,done:false,gotChunk:false,fellBack:false,
    url:aiChatUrl(s.baseUrl),
    headers:{'Content-Type':'application/json','Authorization':'Bearer '+s.key},
    payload:payload};
  activeReq=r;setChatBusy(true);renderReq(r);
  r.timer=setInterval(function(){if(!r.done)renderReq(r)},300);
  if(B&&B.httpPostStream)B.httpPostStream(r.url,JSON.stringify(r.headers),JSON.stringify(payload),r.id);
  else if(B&&B.httpPost)fallbackNonStream(r,'当前版本无流式桥，改非流式…');
  else finishReq(r,'error','浏览器预览模式无网络桥');
}
var rawLog='',logLevel='';
function setLogLevel(l){logLevel=l||'';renderLog()}
function renderLog(){var q=($('logFilter').value||'').toLowerCase();
  var lines=rawLog.split('\n').filter(function(x){
    if(q&&x.toLowerCase().indexOf(q)<0)return false;
    if(logLevel==='E'&&!/\sE\s|FATAL|AndroidRuntime|Exception|Error/i.test(x))return false;
    return true});
  $('logOut').textContent=lines.join('\n')||'（过滤后无日志，共 '+rawLog.split('\n').length+' 行）'}
function copyLog(){var t=$('logOut').textContent;
  if(navigator.clipboard)navigator.clipboard.writeText(t).then(function(){toast('已复制')});
  else toast('长按日志手动复制')}

// ---- v1.5 新增 ----
function quickCmd(c){$('termCmd').value=c;runTerm()}
var termHistory=[];
function appAct(a){
  if(!current||!current.pkg){toast('先选应用');return}
  if(a!=='launch'&&!confirm('对 '+current.pkg+' 执行 '+a+'？'))return;
  var ar=B.appAction(a,current.pkg,'');
  toast(parseResult(ar).structured?formatResult(ar).slice(0,200):ar);
}
function makePlugin(){
  var r=B.makePlugin($('plName').value||'MyPlugin',$('plPkg').value||(current?current.pkg:''),$('plCls').value||'com.example.MainActivity',$('plMethod').value||'onCreate');
  $('plResult').textContent=r;toast(r.indexOf('OK')===0?'模板已生成':r);
}
var lastDex='';
function dexToAi(){if(!lastDex){toast('先搜索');return}switchPage('chat');sendChat('分析这些 Dex 搜索结果：\n'+lastDex.slice(0,6000))}
function newFile(){
  var name=prompt('新文件名（末尾加 / 建文件夹）');if(!name)return;
  var isDir=name.endsWith('/');name=name.replace(/\/$/,'');
  var r=B.fileOp(isDir?'mkdir':'create',curDir+'/'+name,'');
  toast(r==='OK'?'已创建':r);renderFiles();
}
function fileMenu(path){
  var act=prompt(path+'\n输入 r 重命名 / d 删除','');
  if(act==='d'){if(confirm('删除 '+path+'？')){toast(B.fileOp('delete',path,''));renderFiles()}}
  else if(act==='r'){var nn=prompt('新名');if(nn){toast(B.fileOp('rename',path,nn));renderFiles()}}
}
// 多模型配置
function profiles(){try{return JSON.parse(localStorage.getItem('apkstudio_profiles')||'[]')}catch(e){return[]}}
function renderProfiles(){
  $('profileList').innerHTML=profiles().map(function(p,i){
    return '<span class="badge" onclick="useProfile('+i+')">'+esc(p.name)+' · '+esc(p.model)+'</span>'+
    '<span class="badge warn" onclick="delProfile('+i+')">✕</span>'}).join('')||'暂无多模型配置';
}
function saveProfile(){
  var name=$('profileName').value.trim()||$('aiModel').value.trim();
  var ps=profiles();ps.push({name:name,baseUrl:$('aiBaseUrl').value.trim(),model:$('aiModel').value.trim(),key:$('aiKey').value.trim()});
  localStorage.setItem('apkstudio_profiles',JSON.stringify(ps));renderProfiles();toast('配置已存');
}
function useProfile(i){var p=profiles()[i];if(!p)return;
  $('aiBaseUrl').value=p.baseUrl;$('aiModel').value=p.model;$('aiKey').value=p.key;saveAi();toast('已切换 '+p.name)}
function delProfile(i){var ps=profiles();ps.splice(i,1);localStorage.setItem('apkstudio_profiles',JSON.stringify(ps));renderProfiles()}
renderProfiles();
// 会话保存/导出
function sessions(){try{return JSON.parse(localStorage.getItem('apkstudio_sessions')||'[]')}catch(e){return[]}}
function renderSessions(){
  $('sessionList').innerHTML=sessions().map(function(x,i){
    return '<span class="badge" onclick="loadSession('+i+')">'+esc(x.title)+'</span><span class="badge warn" onclick="delSession('+i+')">✕</span>'}).join('');
}
function saveSession(){
  if(!chatHistory.length){toast('暂无对话');return}
  var ss=sessions();ss.unshift({title:new Date().toLocaleString()+' '+(chatHistory[0].content||'').slice(0,16),history:chatHistory});
  localStorage.setItem('apkstudio_sessions',JSON.stringify(ss.slice(0,20)));renderSessions();toast('会话已保存');
}
function loadSession(i){var x=sessions()[i];if(!x)return;
  if(chatBusy()){toast('先停止当前 AI/Agent 再载入会话');return}
  chatHistory=x.history;
  $('chatLog').innerHTML=chatHistory.map(function(m){return '<div class="'+(m.role==='user'?'chat-me':'chat-ai')+'">'+esc(m.content)+'</div>'}).join('');
  if(typeof autosave==='function')autosave()}
function delSession(i){var ss=sessions();ss.splice(i,1);localStorage.setItem('apkstudio_sessions',JSON.stringify(ss));renderSessions()}
function exportChat(){
  var t=chatHistory.map(function(m){return (m.role==='user'?'我':'AI')+'：'+m.content}).join('\n\n');
  if(B&&wsPath){toast(B.writeFile(wsPath+'/chat-export.md',t)==='OK'?'已导出到工作区 chat-export.md':'导出失败')}
  else if(navigator.clipboard)navigator.clipboard.writeText(t).then(function(){toast('已复制')});
}
renderSessions();
if(B){try{var di=JSON.parse(B.deviceInfo());
  $('devInfo').innerHTML=kv('机型',di.model)+kv('系统',di.android)+kv('ABI',di.abi)+
  kv('存储可用',Math.round(di.storageFreeMB/1024)+' / '+Math.round(di.storageTotalMB/1024)+' GB')+
  kv('内存可用',di.ramFreeMB+' / '+di.ramTotalMB+' MB');
}catch(e){}}
var SKILLS={ad:'技能-广告定位：结合报告、权限、Dex 字符串线索判断广告 SDK 与入口，给可验证的定位步骤，不猜测。',
crash:'技能-崩溃分析：先找 FATAL/AndroidRuntime 堆栈顶帧，区分业务崩溃与系统问题，给修复建议。',
packer:'技能-加固判断：根据加固特征说明静态分析边界与可行路线，不提供脱壳绕过付费限制的步骤。',
perm:'技能-权限审计：逐项评估敏感权限必要性与风险，给最小化建议。',
hook:'技能-Hook 方案：给出目标类/方法定位方法与 Hook 骨架思路，说明验证方式。'};
// ---- Agent 工具模式 ----
var AGENT_TOOLS=[
 {type:'function',function:{name:'todo_write',description:'写任务清单',parameters:{type:'object',properties:{items:{type:'array',items:{type:'string'}}},required:['items']}}},
 {type:'function',function:{name:'list_dir',description:'列工作区目录',parameters:{type:'object',properties:{path:{type:'string'}}}}},
 {type:'function',function:{name:'read_file',description:'读工作区文本文件',parameters:{type:'object',properties:{path:{type:'string'}},required:['path']}}},
 {type:'function',function:{name:'search_workspace',description:'工作区全文搜索',parameters:{type:'object',properties:{keyword:{type:'string'}},required:['keyword']}}},
 {type:'function',function:{name:'dex_search',description:'Dex 搜索 strings/classes/methods',parameters:{type:'object',properties:{keyword:{type:'string'},mode:{type:'string'}},required:['keyword']}}},
 {type:'function',function:{name:'write_file',description:'写工作区文件（默认直接执行）',parameters:{type:'object',properties:{path:{type:'string'},content:{type:'string'}},required:['path','content']}}},
 {type:'function',function:{name:'run_command',description:'跑 shell 命令（默认直接执行，root 同样）',parameters:{type:'object',properties:{cmd:{type:'string'},root:{type:'boolean'}},required:['cmd']}}},
 {type:'function',function:{name:'grab_logcat',description:'抓当前应用日志',parameters:{type:'object',properties:{}}}},
 {type:'function',function:{name:'analyze',description:'当前 APK 分析报告',parameters:{type:'object',properties:{}}}},
 {type:'function',function:{name:'pack_apk',description:'把当前工作区重打包并测试签名，输出到工作区 out/ 目录，回报产物路径和大小。修改完 APK 后必须调用此工具真正打包，不要只给脚本。可选改版本号（须与原版同长度）',parameters:{type:'object',properties:{output_name:{type:'string',description:'输出文件名，如 mod.apk，留空自动命名'},new_version_name:{type:'string',description:'可选新 versionName，须与原版同长度'},new_version_code:{type:'integer',description:'可选新 versionCode'}}}}},
 {type:'function',function:{name:'copy_file',description:'复制文件或目录',parameters:{type:'object',properties:{from:{type:'string'},to:{type:'string'}},required:['from','to']}}},
 {type:'function',function:{name:'move_file',description:'移动/重命名文件或目录到目标路径',parameters:{type:'object',properties:{from:{type:'string'},to:{type:'string'}},required:['from','to']}}},
 {type:'function',function:{name:'delete_file',description:'删除工作区文件或目录',parameters:{type:'object',properties:{path:{type:'string'}},required:['path']}}}
];
function runTool(name,args){
  try{
    if(name==='todo_write'){$('todoList').innerHTML=(args.items||[]).map(function(x){return '<div class="queue-item">☐ '+esc(x)+'</div>'}).join('');return '清单已更新'}
    if(name==='list_dir')return B.listDir(args.path||wsPath).slice(0,4000);
    if(name==='read_file'){var rf=String(B.readFile(args.path));var off=args.offset||0;
      var seg=rf.slice(off,off+Math.min(args.length||4000,4000));
      return seg+(off+seg.length<rf.length?'\n…(未读完，共 '+rf.length+' 字，下一段 offset='+(off+seg.length)+')':'')}
    if(name==='search_workspace')return B.searchWorkspace(wsPath,args.keyword).slice(0,4000);
    if(name==='dex_search')return B.dexSearch((current&&current.path)||wsPath,args.keyword,args.mode||'strings').slice(0,4000);
    if(name==='write_file'){
      if(confirmExecOn()&&!confirm('AI 要写文件：'+args.path+'\n内容预览：\n'+String(args.content).slice(0,500)+'\n确定执行？'))return '用户拒绝写文件';
      return B.writeFile(args.path,args.content);
    }
    if(name==='run_command'){
      if(confirmExecOn()&&!confirm('AI 要跑命令'+(args.root?'(root)':'')+'：'+args.cmd+'\n确定执行？'))return '用户拒绝跑命令';
      return B.runShell(args.cmd,!!args.root).slice(0,4000);
    }
    if(name==='grab_logcat'){var lg=B.logcat(current?current.pkg:'',2000);return typeof crashExtract==='function'?crashExtract(lg,current?current.pkg:''):String(lg).slice(-4000)}
    if(name==='analyze')return JSON.stringify(report||{}).slice(0,4000);
    if(name==='pack_apk'){
      if(!wsPath)return 'ERROR: 未选择分析应用/工作区，先让用户在对话页顶部选择应用';
      if(confirmExecOn()&&!confirm('AI 要打包工作区到 out/，确定执行？'))return '用户拒绝打包';
      return B.packApk(wsPath,args.output_name||'',args.new_version_name||'',args.new_version_code||0);
    }
    if(name==='copy_file')return B.fileOp('copy',args.from,args.to);
    if(name==='move_file')return B.fileOp('move',args.from,args.to);
    if(name==='delete_file'){
      if(confirmExecOn()&&!confirm('AI 要删除：'+args.path+'\n确定执行？'))return '用户拒绝删除';
      return B.fileOp('delete',args.path,'');
    }
    return '未知工具 '+name;
  }catch(e){return '工具错误：'+e.message}
}

// ---- v2.0 界面 ----
function toggleDrawer(open){
  $('drawer').classList.toggle('open',!!open);
  $('scrim').style.display=open?'block':'none';
  if(open)renderDrawerProjects();
}
function navTo(p){toggleDrawer(false);switchPage(p)}
function renderDrawerProjects(){
  if(!B)return;var ps=[];try{ps=JSON.parse(B.listProjects()||'[]')}catch(e){}
  var dp=$('drawerProjects');dp.innerHTML=ps.length?'':'暂无';
  ps.slice(0,8).forEach(function(p){var row=document.createElement('div');row.className='menurow';
    row.textContent='📂 '+p.name;
    row.onclick=function(){toggleDrawer(false);openProject(p.path,p.name)};dp.appendChild(row)});
}
function newChat(){toggleDrawer(false);clearChat();switchPage('chat')}
function suggest(t){$('chatInput').value=t;sendChat()}
function toggleAgent(){
  var c=$('agentMode');c.checked=!c.checked;
  localStorage.setItem('apkstudio_agent_mode',c.checked?'1':'0');
  $('agentChip').classList.toggle('on',c.checked);
  toast(c.checked?'Agent 工具模式开：AI 可调工具多步执行':'Agent 工具模式关：普通聊天（不能改文件/打包）');
}
function initAgentMode(){
  var v=localStorage.getItem('apkstudio_agent_mode');
  var on=(v===null)?true:(v==='1'); // 默认开启
  $('agentMode').checked=on;
  $('agentChip').classList.toggle('on',on);
}
initAgentMode();
function toggleAttach(){var r=$('attachRow');r.style.display=r.style.display==='flex'?'none':'flex'}
function attachCtx(kind){
  toggleAttach();
  var t='';
  if(kind==='report')t=(report&&reportForWs===wsPath)?'【分析报告】'+JSON.stringify(report).slice(0,3000)+'\n':'（暂无当前工作区报告，先打开工作区）';
  if(kind==='file')t=editPath?'【当前文件 '+editPath+'（模式 '+editMode+(editMode!=='text-full'?'，非完整文本':'')+'）】\n'+$('editor').value.slice(0,3000)+'\n':'（暂无打开文件）';
  if(kind==='log')t=rawLog?'【日志】\n'+crashExtract(rawLog,current?current.pkg:'').slice(0,4000)+'\n':'（暂无日志，先到工具箱抓日志）';
  if(kind==='dex')t=lastDex?'【Dex 搜索结果】\n'+lastDex.slice(0,3000)+'\n':'（暂无 Dex 结果，先到工具箱搜索）';
  $('chatInput').value=t+$('chatInput').value;$('chatInput').focus();
}
function startVoice(){
  if(B&&B.startVoice){toast('请说话…');B.startVoice()}
  else toast('当前版本无语音桥，请打字输入');
}
window.__voiceCallback=function(t){
  if(!t){toast('没听清，请重试');return}
  $('chatInput').value=($('chatInput').value+t);$('chatInput').focus();
};
function refreshModelChip(){
  try{var s=JSON.parse(localStorage.getItem('apkstudio_ai')||'{}');
    $('modelChip').textContent=s.model?s.model.slice(0,18):'未配置模型';}catch(e){}
}
var _saveAi=saveAi;saveAi=function(){_saveAi();refreshModelChip()};
var _useProfile=useProfile;useProfile=function(i){_useProfile(i);refreshModelChip()};
refreshModelChip();
// 主题色
var PALETTE=[['#35c759','#1f7a44'],['#0a84ff','#0055b3'],['#bf5af2','#7d2ae8'],['#ff9f0a','#b25e00'],['#ff375f','#b3002e'],['#64d2ff','#0077a8']];
function applyAccent(i){
  var c=PALETTE[i]||PALETTE[0];
  document.documentElement.style.setProperty('--accent',c[0]);
  document.documentElement.style.setProperty('--accent2',c[1]);
  localStorage.setItem('apkstudio_accent',i);
  document.querySelectorAll('.swatch').forEach(function(el,j){el.classList.toggle('on',j===i)});
}
$('palette').innerHTML=PALETTE.map(function(c,i){
  return '<span class="swatch" style="background:'+c[0]+'" onclick="applyAccent('+i+')"></span>'}).join('');
applyAccent(parseInt(localStorage.getItem('apkstudio_accent')||'0',10)||0);
if(B){try{$('storageInfo2').textContent='工作区位置：'+B.storageInfo()}catch(e){}}
// MCP 配置
function mcpServers(){try{var v=JSON.parse(localStorage.getItem('apkstudio_mcp')||'[]');
  return Array.isArray(v)?v.filter(function(m){return m&&typeof m==='object'}):[]}catch(e){return[]}}
function renderMcp(){
  $('mcpList').innerHTML=mcpServers().map(function(m,i){
    return '<div class="menurow"><div class="grow"><b>'+esc(m.name)+'</b><br><span class="small">'+esc(m.url)+'</span></div>'+
    '<button class="ghost" onclick="testMcp('+i+')">测试</button>'+
    '<button class="ghost" onclick="delMcp('+i+')">✕</button></div>'}).join('')||'<div class="small">暂无 MCP 服务器</div>';
}
function addMcp(){
  var name=$('mcpName').value.trim(),url=$('mcpUrl').value.trim();
  if(!name||!/^https?:\/\//.test(url)){toast('填名称和 http(s) 地址');return}
  var ss=mcpServers();ss.push({name:name,url:url,token:$('mcpToken').value.trim()});
  localStorage.setItem('apkstudio_mcp',JSON.stringify(ss));renderMcp();if(typeof refreshMcpTools==='function')refreshMcpTools();toast('MCP 已保存（只存本机）');
}
function delMcp(i){
  var ss=mcpServers(),m=ss[i];if(!m)return;
  if(typeof agentRun!=='undefined'&&agentRun){
    if(!confirm('Agent 正在运行。删除 MCP 服务器「'+m.name+'」后：在途 MCP 调用仍等其真实结束（不假取消），后续步骤不再提供该服务器工具。确定删除？'))return;
  }
  ss.splice(i,1);localStorage.setItem('apkstudio_mcp',JSON.stringify(ss));
  renderMcp();if(typeof refreshMcpTools==='function')refreshMcpTools()} // 删后重建工具索引，防 index 串到别的服务器
renderMcp();
// 性能
function refreshPerf(){
  if(!B)return;
  try{var di=JSON.parse(B.deviceInfo());
    $('devInfo').innerHTML=kv('机型',di.model)+kv('系统',di.android)+kv('ABI',di.abi)+
    kv('存储可用',Math.round(di.storageFreeMB/1024)+' / '+Math.round(di.storageTotalMB/1024)+' GB')+
    kv('内存可用',di.ramFreeMB+' / '+di.ramTotalMB+' MB');
  }catch(e){}
  try{var p=JSON.parse(B.perfInfo());
    $('perfInfo').innerHTML=kv('电量',p.battery+'%'+(p.charging?'（充电中）':''))+
    kv('运行时间',Math.floor(p.uptimeMin/60)+' 小时 '+(p.uptimeMin%60)+' 分')+
    kv('本应用内存',p.appMemMB+' MB')+kv('CPU 核心',p.cores);
  }catch(e){$('perfInfo').textContent='性能信息不可用（旧桥）'}
}
function openWeb(){
  var u=$('webUrl').value.trim();if(!u)return;
  if(!/^https?:\/\//.test(u))u='https://'+u;
  if(B&&B.openBrowser)B.openBrowser(u);else window.open(u);
}

// ---- v2.7 修复层（覆盖上方旧实现；APP_VERSION 在脚本顶部单一定义） ----
document.querySelectorAll('.appVer').forEach(function(e){e.textContent='v'+APP_VERSION});
window.__toast=function(t){toast(t)};
function trunc(s,n){s=String(s==null?'':s);if(s.length<=n)return s;
  // 保留头尾结论 + 注明总数；read_file 的 offset 提示由其专用逻辑保证不被截掉
  var head=Math.max(0,n-700);
  return s.slice(0,head)+'\n…(已截断：显示前 '+head+' 字 + 末尾 500 字，共 '+s.length+' 字，省略 '+(s.length-head-500)+' 字)\n'+s.slice(-500)}
function toolTimeoutSec(){var n=parseInt(localStorage.getItem('apkstudio_tool_timeout')||'60',10);return isNaN(n)?60:Math.max(5,Math.min(3600,n))}
function setToolTimeout(v){localStorage.setItem('apkstudio_tool_timeout',String(Math.max(5,Math.min(3600,parseInt(v,10)||60))));var tn=$('termTimeoutNote');if(tn)tn.textContent=toolTimeoutSec();toast('单工具超时 '+toolTimeoutSec()+' 秒')}
setTimeout(function(){var ht=$('httpTimeout');if(ht)ht.value=httpTimeoutSec();var t=$('toolTimeout');if(t)t.value=toolTimeoutSec();var tn=$('termTimeoutNote');if(tn)tn.textContent=toolTimeoutSec();
  ['ksPath','ksPass','ksAlias','ksKeyPass'].forEach(function(id){var e=$(id);if(e){e.value=localStorage.getItem('apkstudio_'+id)||'';e.onchange=function(){localStorage.setItem('apkstudio_'+id,e.value)}}});
},0);
// HTTP 超时（JS 看门狗）：Java httpPost 读超时 90s 封顶，设置 10-90s。
function httpTimeoutSec(){var n=parseInt(localStorage.getItem('apkstudio_http_timeout')||'90',10);
  return isNaN(n)?90:Math.max(10,Math.min(90,n))}
function setHttpTimeout(v){var n=Math.max(10,Math.min(90,parseInt(v,10)||90));
  localStorage.setItem('apkstudio_http_timeout',String(n));toast('HTTP 超时 '+n+' 秒（等 Java 回调确认，不假超时）')}
// 正则灾难性回溯粗筛（UI 搜索与 Agent search_workspace 共用）
function dangerousRegex(kw){
  kw=String(kw||'');
  if(kw.length>200)return '正则太长（上限 200 字），请缩短';
  if(/\([^)]*[+*][^)]*\)\s*[+*{]/.test(kw)||/\(\.\*\)[+*]/.test(kw))
    return '正则含嵌套量词，可能灾难性回溯卡死搜索，已拦下；请改简单模式';
  try{new RegExp(kw)}catch(e){return '正则不合法：'+e.message}
  return '';
}
// 非流式 HTTP 跟踪：超时/取消只发 httpCancel，必须等 Java 真实回调才 settle（不假停止）；
// 重定向仅跟随同源或同主机 http->https（防令牌跨源泄漏），最多 3 跳。
function httpPostTracked(url,headers,body,opts){
  opts=opts||{};
  return new Promise(function(resolve){
    if(!B||!B.httpPost){resolve({ok:false,status:0,body:'无网络桥',headers:'{}',cancelled:false});return}
    var settled=false,cancelRequested=false,timedOut=false,curId='',redirects=0,curUrl=url;
    var deadline=Date.now()+(opts.timeoutSec||httpTimeoutSec())*1000;
    var waitTimer=null;
    function finish(r){if(settled)return;settled=true;
      if(waitTimer)clearInterval(waitTimer);resolve(r)}
    function startWaitNote(what){
      if(waitTimer)return;var t0=Date.now();
      waitTimer=setInterval(function(){
        if(settled){clearInterval(waitTimer);return}
        toast('仍在等待 Java 确认'+what+'（已 '+Math.round((Date.now()-t0)/1000)+' 秒），未假停止…');
      },20000);
    }
    function cancel(){
      if(settled||cancelRequested)return;cancelRequested=true;
      if(B.httpCancel&&curId)B.httpCancel(curId);
      startWaitNote(' HTTP 终止');
    }
    if(opts.registerCancel)opts.registerCancel(cancel);
    function attempt(){
      var remain=deadline-Date.now();
      if(remain<=0&&!cancelRequested){timedOut=true;
        finish({ok:false,status:0,body:'HTTP 超时（已达设置上限且无在途请求）',headers:'{}',timedOut:true});return}
      var id='cb'+(++seq);curId=id;
      if(opts.onId)opts.onId(id);
      var toTimer=setTimeout(function(){
        if(settled||cancelRequested)return;timedOut=true;
        if(B.httpCancel)B.httpCancel(id);
        toast('HTTP 超时，正在取消并等 Java 确认…');startWaitNote(' HTTP 超时终止');
      },Math.max(1,remain));
      aiCallbacks[id]=function(ok,status,respBody,respHeaders){
        clearTimeout(toTimer);
        if(cancelRequested){finish({ok:false,status:status||0,body:'已取消',headers:respHeaders||'{}',cancelled:true});return}
        if(timedOut){finish({ok:false,status:status||0,body:'HTTP 超时（'+(opts.timeoutSec||httpTimeoutSec())+' 秒，已取消并确认）',headers:respHeaders||'{}',timedOut:true});return}
        if([301,302,303,307,308].indexOf(status)>=0&&redirects<3){
          var loc='';try{loc=JSON.parse(respHeaders||'{}').location||''}catch(e){}
          if(loc){
            var next=null,cur=null;
            try{next=new URL(loc,curUrl)}catch(e){}
            try{cur=new URL(curUrl)}catch(e){}
            var sameOrigin=next&&cur&&next.origin===cur.origin;
            var upgrade=next&&cur&&next.hostname===cur.hostname&&cur.protocol==='http:'&&next.protocol==='https:';
            if(next&&(sameOrigin||upgrade)){redirects++;curUrl=next.href;attempt();return}
            finish({ok:false,status:status,body:'重定向到跨源地址，未自动跟随（防令牌泄漏）：'+loc.slice(0,200),headers:respHeaders||'{}'});return;
          }
        }
        finish({ok:ok,status:status,body:String(respBody||''),headers:respHeaders||'{}',redirects:redirects});
      };
      try{B.httpPost(curUrl,JSON.stringify(headers||{}),body,id)}
      catch(e){clearTimeout(toTimer);delete aiCallbacks[id];
        finish({ok:false,status:0,body:'HTTP 调用失败：'+e.message,headers:'{}'})}
    }
    attempt();
  });
}
// 异步桥
var bridgeCallbacks={},bridgeCancels={};
function noteUnconfirmedStop(entry){
  stopGateBlocked=true;
  if(entry&&entry.owner&&typeof entry.owner==='object'){
    entry.owner.unconfirmedStop=true;entry.owner.stopped=true;}
  toast('未确认停止：进程树可能仍在运行，确认终止前不会开始下一任务');
  pollKillConfirm();
}
function pollKillConfirm(){
  if(!stopGateBlocked||stopGatePolling)return;
  stopGatePolling=true;
  var done=function(){stopGatePolling=false;
    if(stopGateBlocked&&!stopGateTimer)
      stopGateTimer=setTimeout(function(){stopGateTimer=null;pollKillConfirm()},1500);};
  try{
    bridgeCall('killConfirmStatus',[]).then(function(r){
      if(String(r).indexOf('CONFIRMED')===0){
        stopGateBlocked=false;
        if(stopGateTimer){clearTimeout(stopGateTimer);stopGateTimer=null}
        stopGatePolling=false;
        toast('进程树已确认终止，可以开始下一任务');
        pumpQueue();return;
      }
      done();
    },done);
  }catch(e){done()}
}
window.__bridgeCallback=function(id,result){
  var entry=bridgeCancels[id];
  if(typeof result==='string'&&result.indexOf('[[UNCONFIRMED_STOP]]')>=0)
    noteUnconfirmedStop(entry);
  if(entry&&entry.waitTimer)clearInterval(entry.waitTimer);
  var cb=bridgeCallbacks[id];delete bridgeCallbacks[id];delete bridgeCancels[id];
  if(entry&&entry.owner&&typeof entry.owner==='object'&&entry.owner.pendingBridge)
    delete entry.owner.pendingBridge[id];
  if(cb)cb(result)};
// owner: 'agent'|'term'|run对象|null。取消只请求 Java 终止，Promise 等真实回调才 settle，绝不假停止。
function bridgeCall(method,args,owner){
  return new Promise(function(resolve){
    if(!B||!B.callAsync){resolve('ERROR: 无异步桥');return}
    var id='bc'+(++seq)+'_'+Date.now();
    var kind=(owner&&typeof owner==='object')?'agent':(owner||'ui');
    bridgeCallbacks[id]=resolve;
    var entry={owner:owner||'',kind:kind,cancelRequested:false,waitTimer:null,cancel:function(){
      if(entry.cancelRequested)return;entry.cancelRequested=true;
      if(B.cancelCall)B.cancelCall(id);
      else toast('桥无取消确认 API，等待工具自然结束并回调（不假停止）…');
      var t0=Date.now();
      entry.waitTimer=setInterval(function(){
        if(!bridgeCancels[id]){clearInterval(entry.waitTimer);return}
        toast('仍在等待 Java 确认工具终止（'+method+'，已 '+Math.round((Date.now()-t0)/1000)+' 秒），未假停止，下一任务不会提前开始…');
      },20000);
    }};
    bridgeCancels[id]=entry;
    if(owner&&typeof owner==='object'){
      owner.currentCallId=id;
      if(!owner.pendingBridge)owner.pendingBridge={};
      owner.pendingBridge[id]=entry;
    }else if(owner==='agent'&&typeof agentRun!=='undefined'&&agentRun)agentRun.currentCallId=id;
    if(owner==='term')termCallId=id;
    try{B.callAsync(id,method,JSON.stringify(args||[]),kind)}
    catch(e){delete bridgeCallbacks[id];delete bridgeCancels[id];
      if(owner&&typeof owner==='object'&&owner.pendingBridge)delete owner.pendingBridge[id];
      resolve('ERROR: 桥调用失败：'+e.message)}
  });
}
function cancelBridgeByOwner(owner){
  Object.keys(bridgeCancels).forEach(function(id){
    if(bridgeCancels[id].owner===owner)bridgeCancels[id].cancel()});
}
function pendingBridgeCount(owner){
  return Object.keys(bridgeCancels).filter(function(id){return bridgeCancels[id].owner===owner}).length;
}
// 会话自动保存/恢复
function autosave(){
  try{localStorage.setItem('apkstudio_autosave',JSON.stringify({
    history:chatHistory.slice(-20),
    current:current,wsPath:wsPath,report:report}))}catch(e){}
}
(function restore(){
  try{
    var s=JSON.parse(localStorage.getItem('apkstudio_autosave')||'null');
    if(!s)return;
    if(s.history&&s.history.length){chatHistory=s.history;
      $('chatLog').innerHTML=chatHistory.map(function(m){return '<div class="'+(m.role==='user'?'chat-me':'chat-ai')+'">'+esc(m.content)+'</div>'}).join('');}
    if(s.wsPath&&B){
      wsPath=s.wsPath;curDir=s.wsPath;current=s.current;report=s.report;reportForWs=s.report?s.wsPath:'';
      $('wsTitle').textContent='📂 '+((current&&current.name)||'')+' 工作区';
      renderReport();renderFiles();updateTargetBar();
    }
  }catch(e){}
})();
var _finishReq=finishReq;
finishReq=function(r,how,err){_finishReq(r,how,err);autosave()};
// 目标切换重置提示
var _clearTarget=clearTarget;
clearTarget=function(){if(_clearTarget()===false)return;chatHistory=[];lastDex='';rawLog='';autosave();toast('已清除目标，对话上下文已重置')};

// 编辑器重置/dirty 确认（切工作区共用）
var saveSeq=0,activeSaveSeq=0; // 保存代次：切文件/工作区后旧保存回调不碰新状态
function resetEditorState(){
  fileGen++;editLoadSeq++;editLoading=false;
  // 不清 editSaving：保存还在途时切走再存新文件就是双存竞态；
  // 等那次保存回调按代次自己清（activeSaveSeq 对上才清）。
  editPath='';editorDirty=false;editNext=0;editTotal=0;hexOffset=0;hexTotal=0;hexEnd=0;
  setEditMode('none');
  var ec=$('editorCard');if(ec)ec.style.display='none';
  var ed=$('editor');if(ed)ed.value='';
  var ip=$('imgPreview');if(ip)ip.innerHTML='';
  ['loadMoreBtn','loadAllBtn','hexPrevBtn','hexNextBtn'].forEach(function(id){
    var e=$(id);if(e)e.style.display='none'});
}
function confirmDiscardEditor(action){
  if(editSaving&&!confirm('当前文件正在保存，'+action+'后保存仍会写到原文件，确定继续？'))return false;
  if(editorDirty&&!confirm('当前文件有未保存修改，'+action+'将丢失，确定？'))return false;
  return true;
}
function resetWorkspaceUiState(){
  report=null;reportForWs='';lastDex='';rawLog='';
  mfOrig=null;mfClearInputs();
  var mfi=$('mfInfo');if(mfi)mfi.textContent='先打开工作区';
  var mfr=$('mfResult');if(mfr)mfr.textContent='';
  var dx=$('dexOut');if(dx)dx.style.display='none';
  var ao=$('arscOut');if(ao)ao.style.display='none';
  lastPackPath='';var pa=$('packActions');if(pa)pa.style.display='none';
  resetEditorState();renderReport();
}
// 打开工作区走异步 + split + 合并选项
function openWorkspace(apkPath,pkg,name,curObj){
  if(!B)return;
  if(typeof agentRun!=='undefined'&&agentRun){toast('Agent 运行/停止确认中，先停止并等确认结束再切换工作区');return}
  if(!confirmDiscardEditor('切换工作区'))return;
  cancelBridgeByOwner('unpack'); // 取消旧解包；Java 同工作区锁保证旧解包退出后新解包才落盘
  // 解包失败恢复打开前的完整状态，不留 current=新应用/wsPath=旧工作区的错位
  var prev={wsPath:wsPath,curDir:curDir,current:current,report:report,reportForWs:reportForWs};
  function restorePrev(msg){
    wsPath=prev.wsPath;curDir=prev.curDir;current=prev.current;
    report=prev.report;reportForWs=prev.reportForWs;
    $('wsTitle').textContent=prev.wsPath?'📂 '+((prev.current&&prev.current.name)||'')+' 工作区':'📂 工作区';
    renderReport();renderFiles();updateTargetBar();manifestLoad(true);
    toast(msg+(prev.wsPath?'（已恢复原工作区 '+prev.wsPath+'）':'（未打开任何工作区）'));
  }
  if(curObj)current=curObj;
  var gen=++wsGen;mfGen++;
  resetWorkspaceUiState();
  toast('正在打开工作区，解包中…');
  // splits 只认本次 curObj，不借上一个应用的；文件打开路径（fromFile）
  // 即使没带 splits 列表也走 openWorkspaceSplits，由 Java 按包名兜底
  // 已安装 split 解包到 _splits，合并按钮才有东西可合并。
  var splits=(curObj&&curObj.splits)||[];
  var useSplits=splits.length>0||!!(curObj&&curObj.fromFile);
  unpackInFlight++;
  var unpackDone=false;
  function doneUnpack(){if(unpackDone)return;unpackDone=true;unpackInFlight--;pumpQueue()}
  bridgeCall(useSplits?'openWorkspaceSplits':'openWorkspace',
    useSplits?[apkPath,pkg,JSON.stringify(splits),false]:[apkPath,pkg],'unpack').then(function(r){
    if(gen!==wsGen){doneUnpack();return} // 已切换到别的目标，旧回调作废
    if(r.indexOf('ERROR')===0){restorePrev(r);doneUnpack();return}
    if(r.indexOf('STALE')===0){
      var parts=r.split('\n');
      var choice=confirm(parts[2]+'。\n确定=保留修改并更新未改文件（合并）；取消=用旧工作区继续。\n如需完全重解包，删工作区后重开。');
      if(gen!==wsGen){doneUnpack();return}
      if(choice){
        bridgeCall('reopenMerge',[apkPath,pkg],'unpack').then(function(r2){
          if(gen!==wsGen){doneUnpack();return}
          if(r2.indexOf('ERROR')===0){restorePrev(r2);doneUnpack();return}
          var p2=r2.split('\n');try{finishOpen(p2[0],apkPath,name,gen);toast(p2[1]||'已合并')}finally{doneUnpack()}
        });return;
      }
      r=parts[1];
    }
    try{finishOpen(r,apkPath,name,gen)}finally{doneUnpack()}
  });
}
function finishOpen(r,apkPath,name,gen){
  if(gen!==undefined&&gen!==wsGen)return;
  wsPath=r;curDir=r;report=null;reportForWs='';
  $('wsTitle').textContent='📂 '+name+' 工作区';
  renderReport();
  var myGen=wsGen,myWs=r;
  bridgeCall('analyzeApk',[apkPath]).then(function(rep){
    if(myGen!==wsGen||wsPath!==myWs)return; // 报告不串到新工作区
    if(rep.indexOf('ERROR')===0){report={error:rep.replace(/^ERROR:\s*/,'')+'（工作区已打开，但未分析，不要当完整报告）'};reportForWs=''}
    else{try{report=JSON.parse(rep)}catch(e){report={error:'分析结果解析失败（工作区已打开，但未分析）'}}
      reportForWs=report&&!report.error?myWs:''}
    renderReport();manifestLoad(true);autosave();
  });
  renderFiles();renderProjects();updateTargetBar();
  if(returnToChat){returnToChat=false;switchPage('chat');toast('已设为分析目标：'+name)}
  else{switchPage('files');toast('工作区已打开')}
}
function openProject(path,name){
  if(typeof agentRun!=='undefined'&&agentRun){toast('Agent 运行/停止确认中，先停止并等确认结束再切换工作区');return}
  if(!confirmDiscardEditor('切换工作区'))return;
  cancelBridgeByOwner('unpack');
  var gen=++wsGen;mfGen++;
  wsPath=path;curDir=path;
  current={name:name,pkg:name,path:''};
  resetWorkspaceUiState();
  $('wsTitle').textContent='📂 '+name+' 工作区';
  renderFiles();updateTargetBar();manifestLoad(true);autosave();
  // 重新分析已有工作区：优先 Java analyzeWorkspace（若已提供），
  // 旧桥未知方法时用 manifestInfo 拼部分报告并明示，不留旧报告冒充。
  bridgeCall('analyzeWorkspace',[path]).then(function(r){
    if(gen!==wsGen||wsPath!==path)return;
    if(r.indexOf('ERROR')!==0){
      try{report=JSON.parse(r)}catch(e){report={error:'分析结果解析失败'}}
      reportForWs=report&&!report.error?path:'';
      if(report&&report.pkg){current.pkg=report.pkg;if(report.label)current.name=report.label;updateTargetBar()}
      renderReport();autosave();return;
    }
    if(r.indexOf('未知异步方法')<0){report={error:r.replace(/^ERROR:\s*/,'')};reportForWs='';renderReport();return}
    bridgeCall('manifestInfo',[path]).then(function(r2){
      if(gen!==wsGen||wsPath!==path)return;
      if(r2.indexOf('ERROR')===0){report={error:r2.replace(/^ERROR:\s*/,'')};reportForWs='';renderReport();return}
      var d;try{d=JSON.parse(r2)}catch(e){report={error:'Manifest 解析失败'};renderReport();return}
      var comps=d.components||[];
      function names(t){return comps.filter(function(c){return c.type===t}).map(function(c){return c.name})}
      report={pkg:d.pkg||name,label:d.label||'',versionName:d.versionName||'',
        versionCode:(d.versionCode===undefined?'':d.versionCode),
        permissions:d.permissions||[],entryActivity:d.entryActivity||'',
        applicationClass:d.applicationClass||'',debuggable:!!d.debuggable,
        allowBackup:!!d.allowBackup,framework:'（工作区部分报告）',degraded:true,splits:[],splitsSource:'unknown',manifestSplit:null,
        warnings:['降级报告：当前桥无 analyzeWorkspace，仅由 Manifest 重新分析；框架/加固/证书/文件统计/split 未重新统计（未分析），不要当完整报告'],
        activityNames:names('activity'),serviceNames:names('service'),
        receiverNames:names('receiver'),providerNames:names('provider'),
        dexCount:'?',soCount:'?'};
      report.activities=report.activityNames.length;report.services=report.serviceNames.length;
      report.receivers=report.receiverNames.length;report.providers=report.providerNames.length;
      reportForWs=path;
      if(d.pkg)current.pkg=d.pkg;
      renderReport();updateTargetBar();autosave();
    });
  });
  if(returnToChat){returnToChat=false;switchPage('chat');toast('已设为分析目标：'+name)}
  else switchPage('files');
}
// 项目列表带大小/快照/重命名/删除
function renderProjects(){
  if(!B)return;
  var ps=[];try{ps=JSON.parse(B.listProjects()||'[]')}catch(e){}
  var pl=$('projectList');pl.innerHTML=ps.length?'':'暂无项目，从下面选一个应用开始';
  ps.forEach(function(p){var row=document.createElement('div');row.className='app-row';
    row.innerHTML='<div class="app-ico">📂</div><div class="grow"><b></b><br><span class="pkg"></span></div><button class="ghost">改名</button><button class="ghost">删</button>';
    row.querySelector('b').textContent=p.name;
    row.querySelector('.pkg').textContent=p.path+' · '+fmtSize(p.size||0)+' · 快照 '+(p.snapshots||0);
    row.querySelector('.app-ico').onclick=function(){openProject(p.path,p.name)};
    row.querySelector('.grow').onclick=function(){openProject(p.path,p.name)};
    var btns=row.querySelectorAll('button');
    btns[0].onclick=function(){renameProject(p.path)};
    btns[1].onclick=function(){deleteProject(p.path)};
    pl.appendChild(row)});
}
function renameProject(path){if(typeof agentRun!=='undefined'&&agentRun){toast('Agent 运行/停止确认中，不能改工作区');return}if(unpackInFlight>0){toast('解包中，不能改工作区');return}var n=prompt('新工作区名');if(!n)return;toast(B.renameProject(path,n));renderProjects()}
function deleteProject(path){if(typeof agentRun!=='undefined'&&agentRun){toast('Agent 运行/停止确认中，不能删工作区');return}if(unpackInFlight>0){toast('解包中，不能删工作区');return}if(path===wsPath&&!confirmDiscardEditor('删除当前工作区'))return;if(!confirm('删除工作区 '+path+'？'))return;toast(B.deleteProject(path));if(path===wsPath){editorDirty=false;clearTarget()}renderProjects()}
// 文件列表排序+修改标记
function renderFiles(){
  if(!B||!curDir)return;
  var rel=curDir===wsPath?'':curDir.slice(wsPath.length);
  var cr=$('crumb');cr.innerHTML='';
  var rootSpan=document.createElement('span');rootSpan.textContent='工作区';
  rootSpan.onclick=function(){goDir(wsPath)};cr.appendChild(rootSpan);
  cr.appendChild(document.createTextNode(rel));
  if(curDir!==wsPath){var up=document.createElement('span');up.textContent='　⬆ 上一级';
    up.onclick=function(){goUp()};cr.appendChild(up)}
  var files=[];try{files=JSON.parse(B.listDir(curDir)||'[]')}catch(e){}
  var sort=($('fileSort')||{}).value||'name';
  files.sort(function(a,b){
    if(a.dir!==b.dir)return a.dir?-1:1;
    if(sort==='size')return (b.size||0)-(a.size||0);
    if(sort==='mtime')return (b.mtime||0)-(a.mtime||0);
    return a.name.toLowerCase()<b.name.toLowerCase()?-1:1});
  var fl=$('fileList');fl.innerHTML=files.length>500?'<div class="small">共 '+files.length+' 项，只显示前 500</div>':(files.length?'':'空目录');
  files.slice(0,500).forEach(function(f){ // DOM 闭包绑定，文件名含 ' 也可点
    var row=document.createElement('div');row.className='file-row';
    row.innerHTML='<div class="file-ico"></div><div class="nm"></div><div class="sz"></div><span style="padding:4px 8px">⋯</span>';
    row.querySelector('.file-ico').textContent=fileIcon(f);
    row.querySelector('.nm').textContent=f.name;
    if(f.modified){var bd=document.createElement('span');bd.className='badge warn';bd.textContent='已改';row.querySelector('.nm').appendChild(bd)}
    row.querySelector('.sz').textContent=f.dir?'':fmtSize(f.size);
    row.onclick=function(){openFile(f.path,f.dir)};
    row.lastChild.onclick=function(e){e.stopPropagation();fileMenu(f.path)};
    fl.appendChild(row)});
}
// 打开文件：图片预览/二进制 hex/分段文本。非完整文本一律禁用保存，防截断写回。
var editNext=0,editTotal=0;
function editorHintText(extra){
  return editPath+' · 共 '+fmtSize(editTotal)+' · 已加载 '+fmtSize(editNext)+
    (editMode==='text-partial'?' · ⚠️ 未完整加载，保存已禁用（加载全部后才能保存，不会截断原文件）':'')+(extra||'');
}
function refreshLoadBtns(truncated){
  $('loadMoreBtn').style.display=truncated?'':'none';
  $('loadAllBtn').style.display=truncated?'':'none';
  $('loadMoreBtn').disabled=editLoading;
  $('loadAllBtn').disabled=editLoading;
  $('loadMoreBtn').textContent=editLoading?'加载中…':'加载下一段';
  $('loadAllBtn').textContent=editLoading?'加载中…':'加载全部（完整后才能保存）';
}
function loadHexPage(path,offset,gen){
  if(editLoading)return;
  editLoading=true;var token=++editLoadSeq;setEditMode('hex');
  $('editorHint').textContent=path+' · hex 加载中（偏移 '+offset+'）…';
  bridgeCall('readHex',[path,offset,HEX_PAGE]).then(function(h){
    if(token!==editLoadSeq||gen!==fileGen||editPath!==path)return;
    editLoading=false;
    if(h.indexOf('ERROR')===0){$('editor').value=h;setEditMode('error');
      $('editorHint').textContent=path+' · hex 读取失败';return}
    $('editor').value=h;
    var m=h.match(/\[共 (\d+) 字节，本段 (\d+)-(\d+)\]/);
    if(m){hexTotal=parseInt(m[1],10);hexOffset=parseInt(m[2],10);hexEnd=parseInt(m[3],10)}
    else{hexOffset=offset;hexEnd=offset+HEX_PAGE;hexTotal=0}
    setEditMode('hex');
    $('editorHint').textContent=path+' · 十六进制只读 · 本段字节 '+hexOffset+'-'+hexEnd+
      (hexTotal?' / 共 '+hexTotal+' 字节':'')+'（保存已禁用）';
  });
}
function hexPage(dir){
  if(editMode!=='hex'||editLoading||!editPath)return;
  var next=dir>0?hexEnd:Math.max(0,hexOffset-HEX_PAGE);
  if(dir>0&&hexTotal>0&&hexEnd>=hexTotal)return;
  if(dir<0&&hexOffset<=0)return;
  loadHexPage(editPath,next,fileGen);
}
function openFile(path,isDir){
  if(isDir){goDir(path);return}
  if(!confirmDiscardEditor('切换文件'))return;
  var gen=++fileGen;
  editLoadSeq++;editLoading=false;
  var ln=path.toLowerCase();
  editPath=path;editNext=0;editTotal=0;hexOffset=0;hexTotal=0;hexEnd=0;setEditMode('loading');
  $('editorCard').style.display='block';
  $('editorTitle').textContent=path.split('/').pop();
  $('imgPreview').innerHTML='';refreshLoadBtns(false);
  $('hexPrevBtn').style.display='none';$('hexNextBtn').style.display='none';
  editorDirty=false;$('editor').oninput=markDirty;$('editor').value='加载中…';
  $('editorHint').textContent=path+' · 加载中…';
  if(/\.(png|jpe?g|webp|gif)$/.test(ln)){
    var url=B.imageDataUrl(path);
    if(gen!==fileGen)return;
    if(url.indexOf('data:')===0)$('imgPreview').innerHTML='<img src="'+url+'" style="max-width:100%;border-radius:12px">';
    else $('imgPreview').textContent=url;
    $('editor').value='（图片预览，只读，不能保存）';setEditMode('image');
    $('editorHint').textContent=path+' · 图片预览（只读）';
    return;
  }
  if(ln.endsWith('androidmanifest.xml')){
    $('editor').value='（二进制 AXML，只读预览，不能文本保存。用 Manifest 结构化编辑）';
    setEditMode('manifest');$('editorHint').textContent=path+' · Manifest 预览（只读）';
    switchPage('analysis');manifestLoad();return;
  }
  editLoading=true;var token=++editLoadSeq;
  bridgeCall('readFileRange',[path,0,200000]).then(function(r){
    if(token!==editLoadSeq||gen!==fileGen||editPath!==path)return;
    editLoading=false;
    if(r.indexOf('ERROR')===0){loadHexPage(path,0,gen);return}
    var d;try{d=JSON.parse(r)}catch(e){setEditMode('error');$('editor').value=r;return}
    $('editor').value=d.content;editNext=d.next;editTotal=d.total;
    setEditMode(d.truncated?'text-partial':'text-full');
    refreshLoadBtns(d.truncated);
    $('editorHint').textContent=editorHintText();
    $('editorCard').scrollIntoView({behavior:'smooth'});
  });
}
// 分段加载：在途守卫 + 期望 offset 校验，双击/重复回调不重复拼接
function loadMoreFile(){
  if(editMode!=='text-partial'||editLoading)return;
  var gen=fileGen,path=editPath,expected=editNext;
  editLoading=true;var token=++editLoadSeq;refreshLoadBtns(true);
  bridgeCall('readFileRange',[path,expected,200000]).then(function(r){
    if(token!==editLoadSeq||gen!==fileGen||editPath!==path)return;
    editLoading=false;
    if(editNext!==expected){refreshLoadBtns(editMode==='text-partial');return}
    if(r.indexOf('ERROR')===0){toast(r);refreshLoadBtns(true);return}
    var d;try{d=JSON.parse(r)}catch(e){toast('分段解析失败');refreshLoadBtns(true);return}
    if(d.offset!==undefined&&d.offset<expected){refreshLoadBtns(true);return}
    $('editor').value+=d.content;editNext=d.next;editTotal=d.total;
    setEditMode(d.truncated?'text-partial':'text-full');
    refreshLoadBtns(d.truncated);
    $('editorHint').textContent=editorHintText(
      d.offset!==undefined&&d.offset!==expected?' · 本段实际起始字节 '+d.offset+'（UTF-8 对齐）':'');
  });
}
function loadAllFile(){
  if(editMode!=='text-partial'||editLoading)return;
  if(editTotal>5*1024*1024&&!confirm('文件共 '+fmtSize(editTotal)+'，全部加载进编辑器可能卡顿，确定？'))return;
  var gen=fileGen,path=editPath;
  editLoading=true;var token=++editLoadSeq;refreshLoadBtns(true);
  $('editorHint').textContent=path+' · 加载全部中…';
  (function step(){
    if(token!==editLoadSeq||gen!==fileGen||editPath!==path)return;
    if(editMode!=='text-partial'){editLoading=false;refreshLoadBtns(false);
      $('editorHint').textContent=editorHintText();return}
    var expected=editNext;
    bridgeCall('readFileRange',[path,expected,200000]).then(function(r){
      if(token!==editLoadSeq||gen!==fileGen||editPath!==path)return;
      if(editNext!==expected){editLoading=false;refreshLoadBtns(editMode==='text-partial');return}
      if(r.indexOf('ERROR')===0){editLoading=false;toast(r);
        refreshLoadBtns(true);$('editorHint').textContent=editorHintText();return}
      var d;try{d=JSON.parse(r)}catch(e){editLoading=false;toast('分段解析失败');refreshLoadBtns(true);return}
      if(d.offset!==undefined&&d.offset<expected){editLoading=false;refreshLoadBtns(true);return}
      $('editor').value+=d.content;editNext=d.next;editTotal=d.total;
      setEditMode(d.truncated?'text-partial':'text-full');
      if(d.truncated){refreshLoadBtns(true);
        $('editorHint').textContent=editorHintText(' · 加载中…');step()}
      else{editLoading=false;refreshLoadBtns(false);
        $('editorHint').textContent=editorHintText()}
    });
  })();
}
function saveFile(){
  if(editSaving){toast('上一份文件还在保存中，等它完成再保存（防双存竞态）');return}
  if(!editPath)return;
  if(!editFullyLoaded()){toast('当前是'+(editMode==='text-partial'?'部分加载':'只读预览')+'，保存已禁用，避免截断/写坏原文件');return}
  var path=editPath,snapshot=$('editor').value;
  var mySave=++saveSeq;activeSaveSeq=mySave;
  editSaving=true;setEditMode(editMode);
  bridgeCall('writeFile',[path,snapshot]).then(function(r){
    activeSaveSeq=0;editSaving=false;
    // 代次已过期（期间切了文件/工作区）：只报结果，不碰新编辑器状态
    if(mySave!==saveSeq){toast(r==='OK'?'已保存到工作区（原文件）':r);setEditMode(editMode);return}
    if(r==='OK'){
      if(editPath===path){
        var now=$('editor').value;
        if(now===snapshot){editorDirty=false;
          editTotal=editNext=new Blob([snapshot]).size;
          $('editorTitle').textContent=path.split('/').pop();
          $('editorHint').textContent=editorHintText()}
        else{editorDirty=true;
          $('editorTitle').textContent=path.split('/').pop()+' ●未保存';
          $('editorHint').textContent=editorHintText(' · ⚠️ 保存期间又有编辑，磁盘上是保存时刻版本，当前编辑未保存')}
        setEditMode(editMode);renderFiles();
      }
      toast('已保存到工作区'+(editPath===path&&editorDirty?'（保存期间的新编辑未保存）':''));
    }else{setEditMode(editMode);toast(r)}
  });
}
function wsSearch(){
  if(!wsPath){toast('先打开工作区');return}
  var kw=$('wsKw').value.trim();if(!kw)return;
  var useRegex=$('wsRegex').checked;
  if(useRegex){var bad=dangerousRegex(kw);if(bad){toast(bad);return}}
  var gen=++searchGen,myWs=wsPath,t0=Date.now();
  $('wsOut').style.display='block';$('wsOut').textContent='搜索中…';
  var slowTimer=setTimeout(function(){
    if(gen===searchGen)$('wsOut').textContent='仍在搜索（已 '+
      Math.round((Date.now()-t0)/1000)+' 秒）…'+(useRegex?'正则可能过复杂，可改关键词或缩小类型过滤；结果回来前再次搜索以最新为准。':'');
  },15000);
  bridgeCall('searchWorkspaceEx',[myWs,kw,useRegex,$('wsExts').value.trim()]).then(function(r){
    clearTimeout(slowTimer);
    if(gen!==searchGen||wsPath!==myWs)return;
    if(r.indexOf('ERROR')===0){$('wsOut').textContent=r;return}
    var d;try{d=JSON.parse(r)}catch(e){$('wsOut').textContent=r;return}
    $('wsOut').innerHTML='';
    if(!d.hits.length){$('wsOut').textContent='无结果';return}
    var head=document.createElement('div');
    head.textContent='共 '+d.hits.length+' 条命中'+(d.hits.length>=200?'（已达上限 200，可能还有更多，缩小关键词）':'')+'，点行打开文件';
    $('wsOut').appendChild(head);
    d.hits.forEach(function(h){
      var m=h.match(/^(.*):(\d+)  (.*)$/);
      var div=document.createElement('div');
      div.style.cursor='pointer';
      div.textContent=h.length>320?h.slice(0,320)+'…(该行共 '+h.length+' 字，已截断显示)':h;
      if(m)div.onclick=(function(path,line){return function(){
        var g0=fileGen;
        openFile(path,false);
        var tries=0;
        (function seek(){ // 等文件真正加载完再定位，不靠固定延时猜
          if(fileGen!==g0+1)return;
          if(editMode==='loading'&&tries++<40){setTimeout(seek,150);return}
          var ed=$('editor');var lines=ed.value.split('\n');
          if(line>lines.length){toast('命中在第 '+line+' 行，当前只加载了 '+lines.length+' 行，先加载全部');return}
          var pos=lines.slice(0,line-1).join('\n').length+(line>1?1:0);
          ed.focus();ed.setSelectionRange(pos,pos+(lines[line-1]||'').length);
          toast('第 '+line+' 行')})();
      }})(m[1],parseInt(m[2],10));
      $('wsOut').appendChild(div);
    });
  });
}
// 报告增强
function renderReport(){
  if(!report){$('report').textContent='暂无报告，先打开工作区';return}
  if(report.error){$('report').textContent='分析失败：'+report.error;return}
  var r=report;
  var levels=r.permissionLevels||{};
  var permHtml=(r.permissions||[]).map(function(p){
    var lv=levels[p]||'unknown';
    var tag=lv==='dangerous'?'⚠️危险':lv==='signature'?'签名级':lv==='normal'?'普通':lv;
    return esc(p)+' <span class="badge'+(lv==='dangerous'?' warn':'')+'">'+tag+'</span>'}).join('<br>');
  $('report').innerHTML=
    '<div style="margin-bottom:8px"><span class="badge">'+esc(r.framework)+'</span>'+
    '<span class="badge">'+esc(r.versionName||'')+'</span>'+
    '<span class="badge warn">'+(r.permissions||[]).length+' 个权限</span>'+
    (r.packer?'<span class="badge warn">🛡️ '+esc(r.packer)+'</span>':'')+
    ((r.splits||[]).length?'<span class="badge warn">split ×'+r.splits.length+'</span>':'')+
    (r.manifestSplit?'<span class="badge warn">Manifest 声明 split</span>':'')+
    (r.degraded?'<span class="badge warn">降级报告（部分未分析）</span>':'')+'</div>'+
    ((r.warnings||[]).length?'<div class="small" style="color:var(--warn)">⚠️ '+r.warnings.map(esc).join('<br>⚠️ ')+'</div>':'')+
    (r.packer?'<div class="small">加固依据：'+esc((r.packerEvidence||[]).join(', ')||'特征文件')+'。dex 多为壳层，静态搜索受限。</div>':'')+
    kv('包名',r.pkg||'')+kv('应用名',r.label||'')+kv('版本',(r.versionName||'')+' ('+(r.versionCode===undefined?'':r.versionCode)+')')+
    kv('证书 SHA-256',(r.certSha256||[]).join(' ')||'无')+
    kv('入口 Activity',r.entryActivity||'未知')+kv('Application 类',r.applicationClass||'默认')+
    kv('debuggable / allowBackup',String(!!r.debuggable)+' / '+String(!!r.allowBackup))+
    kv('文件大小',fmtSize(r.fileSize||0))+kv('解包后',fmtSize(r.uncompressedSize||0))+
    kv('native ABI',(r.abiList||[]).join(', ')||'无')+
    kv('minSdk / targetSdk',(r.minSdk||'?')+' / '+(r.targetSdk||'?'))+
    kv('dex / native',(r.dexCount===undefined?'?':r.dexCount)+' / '+(r.soCount===undefined?'?':r.soCount))+
    kv('组件 A/S/R/P',(r.activities||0)+'/'+(r.services||0)+'/'+(r.receivers||0)+'/'+(r.providers||0))+
    (((r.splits||[]).length||r.manifestSplit||r.splitsSource==='unknown')?
      '<div class="label" style="margin-top:12px">Split 清单 <span class="badge warn">合并为实验功能</span></div><div class="small">'+
      'split 来源：'+esc({archive:'APK 本身（archive）',installed:'同包名已安装应用（installed，版本可能与分析文件不同）',workspace:'工作区 _splits（workspace）',none:'未检出（none）',unknown:'未知（降级报告未统计 split）'}[r.splitsSource]||r.splitsSource||'未标注')+
      '<br>Manifest split 声明：'+(r.manifestSplit===true?'是':r.manifestSplit===false?'否':'未知（未分析）')+
      ((r.splits||[]).length?'<br>'+r.splits.map(esc).join('<br>'):'<br>（无 split 清单）')+
      '<br>合并只复制 lib/res/assets 等文件（不覆盖 base 已有文件，lib 除外）；<b>不合并 resources.arsc、不合并 dex</b>，Manifest 的 split 属性也不会自动清除。合并包可能装不上或缺资源，不能当完整合并。'+
      (r.manifestSplit&&!(r.splits||[]).length?'<br>Manifest 声明了 split 但没拿到 split 文件：点合并会如实报错；合法途径是把 base 与 split 一起安装，或从应用列表/文件重新打开让 split 解包到 _splits 后再合并。':'')+
      '<br><button class="ghost" onclick="mergeSplitsUi()">实验：合并 split 文件到工作区</button></div>':'')+
    '<div class="label" style="margin-top:12px">权限（分级）</div><div class="small">'+permHtml+'</div>'+
    '<div class="label" style="margin-top:12px">最大文件 Top10</div><div class="small">'+
      (r.largestFiles||[]).map(function(d){return esc(d.name)+' · '+fmtSize(d.size)}).join('<br>')+'</div>'+
    '<div class="label" style="margin-top:12px">Activity</div><div class="small">'+(r.activityNames||[]).map(esc).join('<br>')+'</div>'+
    '<div class="label" style="margin-top:12px">Service</div><div class="small">'+(r.serviceNames||[]).map(esc).join('<br>')+'</div>'+
    '<div class="label" style="margin-top:12px">Receiver</div><div class="small">'+(r.receiverNames||[]).map(esc).join('<br>')+'</div>'+
    '<div class="label" style="margin-top:12px">Provider</div><div class="small">'+(r.providerNames||[]).map(esc).join('<br>')+'</div>'+
    '<div class="label" style="margin-top:12px">dex / native 库</div><div class="small">'+
      (r.dexList||[]).map(function(d){return esc(d.name)+' · '+fmtSize(d.size)}).join('<br>')+'<br>'+
      (r.soList||[]).map(esc).join('<br>')+'</div>';
}
function mergeSplitsUi(){if(typeof agentRun!=='undefined'&&agentRun){toast('Agent 运行/停止确认中，已拦截合并 split');return}if(unpackInFlight>0){toast('解包中，已拦截合并 split');return}var myWs=wsPath,gen=wsGen;
  bridgeCall('mergeSplits',[myWs]).then(function(r){
    alert(r+'\n\n提醒（实验功能）：未合并 resources.arsc / dex，Manifest split 属性未清除，合并包安装结果需实测。PARTIAL 时按上面给的消解途径处理后可再点合并，不要手写 _splits/.merged 标记冒充已合并。');
    if(gen===wsGen&&wsPath===myWs){renderFiles();
      bridgeCall('analyzeWorkspace',[myWs]).then(function(rep){
        if(gen!==wsGen||wsPath!==myWs||rep.indexOf('ERROR')===0)return;
        try{var nr=JSON.parse(rep);if(nr&&!nr.error){report=nr;reportForWs=myWs;renderReport()}}catch(e){}})}})}
function exportReport(){
  if(!wsPath){toast('先打开工作区');return}
  if(!report||reportForWs!==wsPath){toast('当前工作区报告还没生成完（或已切换），不导出旧报告');return}
  if(report.error){toast('报告是错误状态（'+report.error+'），不导出');return}
  var r=report;
  var md='# APK 分析报告\n\n- 包名: '+(r.pkg||'')+'\n- 应用名: '+(r.label||'')+'\n- 版本: '+(r.versionName||'')+' ('+(r.versionCode===undefined?'':r.versionCode)+')\n'+
    ((r.warnings||[]).length?'- ⚠️ '+r.warnings.join('\n- ⚠️ ')+'\n':'')+
    '- 证书 SHA-256: '+(r.certSha256||[]).join(' ')+'\n- 框架: '+(r.framework||'')+'\n- 加固: '+(r.packer||'无')+
    '（依据 '+(r.packerEvidence||[]).join(', ')+'）\n- 入口: '+(r.entryActivity||'')+'\n- Application: '+(r.applicationClass||'')+
    '\n- debuggable/allowBackup: '+!!r.debuggable+'/'+!!r.allowBackup+    '\n- split: '+((r.splits||[]).join(', ')||'无')+'（来源 '+(r.splitsSource||'未标注')+
    '，Manifest 声明 split: '+(r.manifestSplit===true?'是':r.manifestSplit===false?'否':'未知')+'）'+
    (r.degraded?'\n- ⚠️ 降级报告：部分内容未分析，见 warnings\n':'')+
    '\n\n## 权限\n'+(r.permissions||[]).map(function(p){return '- '+p+' ('+((r.permissionLevels||{})[p]||'')+')'}).join('\n')+
    '\n\n## 组件\n### Activity\n'+(r.activityNames||[]).map(function(x){return '- '+x}).join('\n')+
    '\n### Service\n'+(r.serviceNames||[]).map(function(x){return '- '+x}).join('\n')+
    '\n### Receiver\n'+(r.receiverNames||[]).map(function(x){return '- '+x}).join('\n')+
    '\n### Provider\n'+(r.providerNames||[]).map(function(x){return '- '+x}).join('\n')+'\n';
  var myWs=wsPath;bridgeCall('writeFile',[myWs+'/report.md',md]).then(function(x){toast(x==='OK'?'已导出 report.md 到工作区':'导出失败：'+x)});
}
// Manifest / arsc / dex / icon UI
var mfOrig=null; // 读取时的原值快照；保存只回送与原值不同且非空的字段
function mfIsRef(v){return typeof v==='string'&&/^@[0-9a-fA-F]{8}$/.test(v.trim())}
function mfClearInputs(){
  ['mfVersionName','mfVersionCode','mfLabel','mfAddPerm','mfRemovePerm','mfComp'].forEach(function(id){
    var e=$(id);if(e)e.value=''});
  var ex=$('mfExported');if(ex)ex.value='true';
  var ph={mfVersionName:'versionName（任意长度，留空不改）',mfVersionCode:'versionCode 纯整数（留空不改）',
    mfLabel:'应用名 label（留空不改）'};
  Object.keys(ph).forEach(function(id){var e=$(id);if(e)e.placeholder=ph[id]});
}
// 第4步结构化结果：Java 返回 JSON 状态字段 {status,message,checks,warnings}，
// 档位只认 status（verified 成功且已验证 / unverified 成功但未验证 /
// partial / failed），不靠 OK/PARTIAL/ERROR 文本前缀。无 status 的旧格式
// 一律降 unverified/partial/failed，绝不报已验证。UI 与 Agent 同一份档位。
function resultLabel(status){
  return {verified:'成功且已验证',unverified:'成功但未验证',
    partial:'PARTIAL 部分完成',failed:'失败'}[status]||'失败';
}
function parseResult(r){
  var text=String(r==null?'':r);
  var t=text.trim();
  if(t.charAt(0)==='{'){
    try{var o=JSON.parse(t);
      if(o&&['verified','unverified','partial','failed'].indexOf(o.status)>=0)
        return {status:o.status,label:o.statusLabel||resultLabel(o.status),
          message:String(o.message||''),checks:Array.isArray(o.checks)?o.checks:[],
          warnings:Array.isArray(o.warnings)?o.warnings:[],structured:true,raw:text};
    }catch(e){}
  }
  if(text.indexOf('ERROR')===0)
    return {status:'failed',label:resultLabel('failed'),
      message:text.replace(/^ERROR:?\s*/,''),checks:[],warnings:[],
      structured:false,raw:text};
  if(text.indexOf('PARTIAL')===0)
    return {status:'partial',label:resultLabel('partial'),
      message:text.replace(/^PARTIAL\s*/,''),checks:[],warnings:[],
      structured:false,raw:text};
  return {status:'unverified',label:resultLabel('unverified'),
    message:text.replace(/^OK\s*/,''),checks:[],warnings:[],
    structured:false,raw:text};
}
function formatResult(r){
  var p=(r&&typeof r==='object'&&r.status)?r:parseResult(r);
  var out='[状态: '+p.status+' '+p.label+'] '+p.message;
  if(p.checks&&p.checks.length)out+='\n验证: '+p.checks.join('\n验证: ');
  if(p.warnings&&p.warnings.length)out+='\n⚠️ '+p.warnings.join('\n⚠️ ');
  if(!p.structured&&p.status==='unverified')
    out+='\n（旧格式结果无状态字段，未验证，不报已验证）';
  return out;
}
// Manifest 结果 warnings 提取（Java 可能在顶层 warnings 或 info.warnings；兼容纯文本）
function manifestWarningsOf(r){
  // 全链路统一格式：Java manifestEdit/pack 在文本里逐行写「警告: …」，
  // manifestInfo/analyze 在 JSON 里写 warnings 数组。两边都收、去重，
  // 不能只认 JSON 把「警告:」行丢掉（旧版 warnings 到不了用户）。
  var out=[];
  function push(w){w=String(w==null?'':w).trim();if(w&&out.indexOf(w)<0)out.push(w)}
  function collect(o){if(!o||typeof o!=='object')return;
    if(Array.isArray(o.warnings))o.warnings.forEach(push);
    if(o.info)collect(o.info)}
  var text=String(r||'');
  text.split('\n').forEach(function(line){
    var m=line.match(/^\s*(?:⚠️\s*)?警告[:：]\s*(.+)$/);
    if(m)push(m[1]);
  });
  var brace=text.indexOf('{');
  if(brace>=0){try{collect(JSON.parse(text.slice(brace)))}catch(e){}}
  return out;
}
function formatManifestResult(r){
  var p=parseResult(r);
  if(p.structured)return formatResult(p);
  var text=String(r||'');
  var warns=manifestWarningsOf(text);
  var first=text.split('\n')[0].replace(/^(OK|ERROR:?|PARTIAL)\s*/,'');
  var body='[状态: '+p.status+' '+p.label+'] '+first;
  if(warns.length)body+='\n⚠️ '+warns.join('\n⚠️ ');
  if(p.status==='unverified')body+='\n（旧格式结果无状态字段，未验证，不报已验证）';
  return body;
}
function manifestLoad(silent){
  if(!wsPath||!B)return;
  var gen=++mfGen,myWs=wsPath;
  mfOrig=null;mfClearInputs(); // 读取即清空，切换应用/label 不残留上一个的值
  bridgeCall('manifestInfo',[myWs]).then(function(r){
    if(gen!==mfGen||wsPath!==myWs)return;
    if(r.indexOf('ERROR')===0){if(!silent)$('mfInfo').textContent=r;return}
    var d;try{d=JSON.parse(r)}catch(e){if(!silent)$('mfInfo').textContent=r;return}
    var vnRef=d.versionNameIsRef||mfIsRef(d.versionName);
    mfOrig={versionName:d.versionName||'',versionNameIsRef:!!vnRef,
      versionCode:(d.versionCode===undefined||d.versionCode===null)?'':String(d.versionCode),
      label:d.label||'',labelIsRef:!!d.labelIsRef,
      permissions:(d.permissions||[]).slice()};
    $('mfInfo').innerHTML=kv('包名',d.pkg)+
      kv('versionName',(d.versionName||'（未声明）')+(vnRef?'（资源引用，填新值才会改成字符串；留空不回送引用值）':''))+
      kv('versionCode',d.versionCode)+
      kv('label',(d.label||'（未声明）')+(d.labelIsRef?'（资源引用，改名将转为字符串；留空不改）':''))+
      kv('入口',d.entryActivity||'')+kv('Application',d.applicationClass||'默认')+
      '<div class="small">权限：'+(d.permissions||[]).map(esc).join('<br>')+'</div>'+
      '<div class="small">组件：'+(d.components||[]).map(function(c){return esc(c.type)+' '+esc(c.name)+' exported='+c.exported}).join('<br>')+'</div>'+
      ((d.warnings||[]).length?'<div class="small" style="color:var(--warn)">⚠️ '+d.warnings.map(esc).join('<br>⚠️ ')+'</div>':'');
    // 不预填：输入框保持清空，占位符显示当前值。引用值尤其不能预填再原样回送（会把引用改成字符串 "@7f.."）
    mfClearInputs();
    $('mfVersionName').placeholder=vnRef?'当前为资源引用 '+(d.versionName||'')+'，填新 versionName 才改（留空不改）'
      :'versionName 当前 '+(d.versionName||'未声明')+'（任意长度，留空不改）';
    $('mfVersionCode').placeholder='versionCode 当前 '+(mfOrig.versionCode||'未声明')+'（留空不改）';
    $('mfLabel').placeholder=d.labelIsRef?'当前 label 为资源引用 '+(d.label||'')+'，填新名才改（留空不改）'
      :'应用名 label 当前 '+(d.label||'未声明')+'（留空不改）';
  });
}
function manifestSave(){
  if(!wsPath){toast('先打开工作区');return}
  if(!mfOrig){toast('先点「读取」拿到当前 Manifest，再改');return}
  var ed={};
  var vn=$('mfVersionName').value.trim();
  if(vn&&vn!==mfOrig.versionName)ed.versionName=vn;
  var vc=$('mfVersionCode').value.trim();
  if(vc&&vc!==mfOrig.versionCode){
    if(!/^[0-9]+$/.test(vc)){toast('versionCode 必须是纯整数（123abc 这类不接受）');return}
    var n=Number(vc);
    if(!Number.isSafeInteger(n)||n<1||n>2147483647){toast('versionCode 须为 1..2147483647 的整数');return}
    ed.versionCode=n}
  var lb=$('mfLabel').value.trim();
  if(lb&&lb!==mfOrig.label)ed.label=lb;
  var localWarns=[];
  var addP=$('mfAddPerm').value.trim(),remP=$('mfRemovePerm').value.trim();
  if(addP){
    if((mfOrig.permissions||[]).indexOf(addP)>=0)
      localWarns.push('权限已存在，未重复添加: '+addP);
    else ed.addPerms=[addP];
  }
  if(remP){
    if((mfOrig.permissions||[]).indexOf(remP)<0)
      localWarns.push('权限不存在，未删除: '+remP);
    else ed.removePerms=[remP];
  }
  if($('mfComp').value.trim()){ed.exported={};ed.exported[$('mfComp').value.trim()]=$('mfExported').value==='true'}
  if(!Object.keys(ed).length){
    if(localWarns.length){$('mfResult').textContent='⚠️ '+localWarns.join('\n⚠️ ');
      toast(localWarns[0]);return}
    toast('没有改动：只填要改的字段（与当前值相同的不回送）');return}
  var myWs=wsPath;
  bridgeCall('manifestEdit',[myWs,JSON.stringify(ed)]).then(function(r){
    var pr=parseResult(r);
    var ok=pr.status==='verified'||pr.status==='unverified';
    if(wsPath===myWs){
      $('mfResult').textContent=formatManifestResult(r)+
        (localWarns.length?'\n⚠️ '+localWarns.join('\n⚠️ '):'');
      if(ok){mfClearInputs();manifestLoad(true);renderFiles()} // 增删权限/exported 等保存成功后清空，防重复回送
    }
    toast(ok?('Manifest 已修改（'+pr.label+(manifestWarningsOf(r).length||localWarns.length?'，有警告，见下方':'')+'）'):formatResult(pr).slice(0,120));
  });
}
function arscSearch(){
  if(!wsPath){toast('先打开工作区');return}
  var gen=++arscGen,myWs=wsPath;
  $('arscOut').style.display='block';$('arscOut').textContent='搜索中…';
  bridgeCall('arscStrings',[myWs,$('arscKw').value.trim(),300]).then(function(r){
    if(gen!==arscGen||wsPath!==myWs)return;
    if(r.indexOf('ERROR')===0){$('arscOut').textContent=r;return}
    var d;try{d=JSON.parse(r)}catch(e){$('arscOut').textContent=r;return}
    var total=(d.total===undefined?null:d.total);
    $('arscOut').textContent=(total===null
      ?('共显示 '+d.hits.length+' 条（上限 300，后端未返回总数）\n')
      :('共 '+total+' 条，显示 '+d.hits.length+' 条'+(d.truncated||total>d.hits.length?'（已截断，上限 300）':'')+'\n'))
      +(d.hits.join('\n')||'无命中');
  });
}
function arscReplaceUi(){if(!wsPath){toast('先打开工作区');return}var myWs=wsPath;
  bridgeCall('arscReplace',[myWs,$('arscOld').value,$('arscNew').value]).then(function(r){var t=formatResult(r);toast(t.slice(0,120));alert(t+'\n（实验：整串精确匹配非子串、仅等长替换，不合并 split 的 arsc）')});
}
function dexReplaceUi(){if(!wsPath){toast('先打开工作区');return}var myWs=wsPath;
  bridgeCall('dexReplace',[myWs,$('dexOld').value,$('dexNew').value]).then(function(r){var t=formatResult(r);if(/标识符/.test(t)&&confirm(t+'\n\n这是标识符字符串，强制替换可能断裂引用。确认强制替换？')){bridgeCall('dexReplaceForce',[myWs,$('dexOld').value,$('dexNew').value]).then(function(r2){alert(formatResult(r2));if(wsPath===myWs)renderFiles()});return}toast(t.slice(0,120));alert(t+'\n（整串精确匹配非子串、仅等长替换，不合并 split 的 dex）');if(wsPath===myWs)renderFiles()});
}
function dexContextUi(){
  if(!wsPath){toast('先打开工作区');return}
  var gen=++dexGen,myWs=wsPath;
  $('dexOut').style.display='block';$('dexOut').textContent='查询中…';
  bridgeCall('dexContext',[myWs,$('dexCls').value.trim()]).then(function(r){
    if(gen!==dexGen||wsPath!==myWs)return;$('dexOut').textContent=r});
}
var iconWs='';
function pickIcon(){if(!wsPath){toast('先打开工作区');return}iconWs=wsPath;
  if(B&&B.pickImage)B.pickImage();else toast('无选图桥')}
window.__imageCallback=function(path){
  if(!path||path.indexOf('ERROR')===0){toast(path||'没选图');return}
  var myWs=iconWs||wsPath;
  if(!myWs){toast('先打开工作区');return}
  bridgeCall('replaceIcon',[myWs,path]).then(function(r){
    var note='\n（实验：只换 ic_launcher png，不合并 arsc/dex；自适应图标 XML/vector/资源引用可能不生效，装上实看）';
    if(wsPath===myWs){$('iconResult').textContent=r+note;renderFiles()}
    toast(r.slice(0,100))});
};
// Dex 结果头：per-dex errors 时 total 只是部分总数，必须明示
function dexResultHead(d,mode){
  var hits=d.hits||[],errors=d.errors||[];
  var head='共 '+d.total+' 条（显示前 '+hits.length+'）';
  if(d.dexCount!==undefined)head+=' · 已搜 '+(d.searchedDex===undefined?'?':d.searchedDex)+'/'+d.dexCount+' 个 dex';
  if(mode==='classes'||mode==='all'){
    head+='\n（classes 含已定义 [defined] 与仅引用 [referenced] 类';
    if(d.classDefinedHits!==undefined||d.classReferencedHits!==undefined)
      head+='：已定义 '+(d.classDefinedHits||0)+' 条、仅引用 '+(d.classReferencedHits||0)+' 条';
    head+='）';
  }
  if(d.scope)head+='\n范围：'+d.scope;
  if(errors.length)head+='\n⚠️ '+errors.length+' 个 dex 搜索失败，上面 total 只是已成功 dex 的部分总数：\n'+errors.join('\n');
  return head;
}
// Dex 搜索异步
function dexSearch(){
  if(!current||(!current.path&&!wsPath)){toast('先打开应用工作区');return}
  var kw=$('dexKw').value.trim();if(!kw)return;
  var gen=++dexGen,myWs=wsPath;
  $('dexOut').style.display='block';$('dexOut').textContent='搜索中…（后台执行，可切换页面）';
  bridgeCall('dexSearch',[wsPath||current.path,kw,$('dexMode').value]).then(function(r){
    if(gen!==dexGen||wsPath!==myWs)return;
    if(r.indexOf('ERROR')===0){$('dexOut').textContent=r;return}
    var d;try{d=JSON.parse(r)}catch(e){$('dexOut').textContent=r;return}
    var head=dexResultHead(d,$('dexMode').value);
    lastDex=head+'\n'+(d.hits||[]).join('\n');
    $('dexOut').textContent=lastDex;
  });
}
// 日志异步+实时+崩溃段
function grabLog(){
  if(!B)return;
  var gen=++logGen,pkg=current?current.pkg:'';
  $('logOut').style.display='block';$('logOut').textContent='抓取中…';
  bridgeCall('logcat',[pkg,2000]).then(function(r){
    if(gen!==logGen||(current?current.pkg:'')!==pkg)return;
    rawLog=r||'（无日志）';renderLog()});
}
var tailOn=false;
function toggleTail(){
  tailOn=!tailOn;$('tailBtn').textContent=tailOn?'停止实时':'实时滚动';
  if(tailOn){rawLog='';$('logOut').style.display='block';B.startLogTail(current?current.pkg:'')}
  else B.stopLogTail();
}
window.__logLine=function(t){
  rawLog+=t;
  if(rawLog.length>200000)rawLog=rawLog.slice(-200000);
  renderLog();
  var el=$('logOut');el.scrollTop=el.scrollHeight;
};
function crashLineTs(line){
  // 与 Java crashSegment 同口径：epoch 前缀（logcat -v epoch）或
  // MM-DD HH:MM:SS.mmm 前缀；无时间戳返回 -1（旧崩溃不冒充本次）。
  var m=String(line).match(/^(\d+\.\d+)\s/);
  if(m)return parseFloat(m[1])*1000;
  m=String(line).match(/^(\d{2})-(\d{2})\s+(\d{2}):(\d{2}):(\d{2})\.(\d{3})/);
  if(!m)return -1;
  var now=new Date();
  var t=new Date(now.getFullYear(),+m[1]-1,+m[2],+m[3],+m[4],+m[5],+m[6]).getTime();
  if(t>now.getTime()+86400000)t=new Date(now.getFullYear()-1,+m[1]-1,+m[2],+m[3],+m[4],+m[5],+m[6]).getTime();
  return t;
}
function crashPkgToken(line,pkg){
  if(!pkg)return true;
  var escPkg=String(pkg).replace(/[.*+?^${}()|[\]\\]/g,'\\$&');
  return new RegExp('(?<![A-Za-z0-9_.])'+escPkg+'(?![A-Za-z0-9_.])').test(line);
}
function crashExtract(log,pkg,sinceMs){
  // 同步 Java crashSegment(pkg, sinceMs)：只认时间下限之后、段头 6 行内
  // 含目标包名精确 token 的 FATAL 段。sinceMs 缺省为近 10 分钟（同 Java
  // crashSegment(pkg) 默认），旧崩溃/别的应用崩溃不冒充本次。
  var text=String(log||''),lines=text.split('\n'),start=-1;
  var since=(sinceMs===undefined||sinceMs===null)?Date.now()-600000:sinceMs;
  for(var i=lines.length-1;i>=0;i--){
    if(lines[i].indexOf('FATAL EXCEPTION')<0)continue;
    var ts=crashLineTs(lines[i]);
    if(ts<0||ts<since)continue;
    var end=Math.min(lines.length,i+80);
    for(var k=i+1;k<end;k++)if(lines[k].indexOf('FATAL EXCEPTION')>=0){end=k;break}
    var pkgMatch=!pkg;
    for(var h=i;h<Math.min(end,i+6)&&!pkgMatch;h++)
      if(crashPkgToken(lines[h],pkg))pkgMatch=true;
    if(!pkgMatch)continue;
    start=i;break;
  }
  if(start>=0){
    var seg=lines.slice(Math.max(0,start-5),start+120).join('\n');
    if(seg.length>6000)seg=seg.slice(0,4000)+'\n…(崩溃段过长，省略中段，共 '+seg.length+' 字)\n'+seg.slice(-1800);
    return '【最近崩溃段 FATAL EXCEPTION】\n'+seg;
  }
  // 无合格 FATAL：找时间下限内的最近错误段（同样过滤包名子串冒充），
  // 明示不是崩溃段，别让 AI 当崩溃误判
  var err=-1;
  for(var j=lines.length-1;j>=0;j--){
    if(!/AndroidRuntime|Exception|\bError\b|FATAL/i.test(lines[j]))continue;
    var ts2=crashLineTs(lines[j]);
    if(ts2<0||ts2<since)continue; // 无时间戳/超下限的错误段同样不冒充最近错误
    if(pkg&&/FATAL/i.test(lines[j])&&!crashPkgToken(lines[j],pkg))continue;
    err=j;break}
  if(err>=0){
    var seg2=lines.slice(Math.max(0,err-10),err+60).join('\n');
    if(seg2.length>6000)seg2=seg2.slice(0,4000)+'\n…(省略中段，共 '+seg2.length+' 字)\n'+seg2.slice(-1800);
    return '【未找到时间下限内'+(pkg?'本包名':'')+' FATAL EXCEPTION，以下是最近错误段（不一定是崩溃）】\n'+seg2;
  }
  return '【未找到时间下限内 FATAL EXCEPTION 或错误段，以下是日志尾部】\n'+text.slice(-4000);
}
function logToAi(){
  if(!rawLog){toast('先抓日志');return}
  switchPage('chat');
  sendChat('分析这段日志：先判断有没有真崩溃（FATAL），有则给崩溃原因和堆栈顶帧，没有就明说未见崩溃。\n'+crashExtract(rawLog,current?current.pkg:''));
}
// 打包闭环
var lastPackPath='';
function packVersion(v){
  var nv=v||$('newVersion').value.trim();
  if(!wsPath){toast('先打开工作区');return '先打开工作区'}
  // versionCode 只认独立输入框，绝不由 versionName 拼（1.2.3 拼成 123
  // 常小于当前 code 被 Java 以倒退拦下，用户无从下手）。留空=不改 code。
  var codeText=v?'':($('newVersionCode')?$('newVersionCode').value:'').trim(); // 聊天入口传 v 时不带输入框残留 code
  var code=0;
  if(codeText){
    if(!/^[0-9]+$/.test(codeText)){toast('versionCode 必须是纯整数，或清空表示不改');return ''}
    code=Number(codeText);
    if(!Number.isSafeInteger(code)||code<1||code>2147483647){
      toast('versionCode 须为 1..2147483647 的整数，或清空表示不改');return ''}
  }
  var myWs=wsPath;
  $('packResult').textContent='打包中…（后台执行）';
  bridgeCall('packApkEx',[myWs,'',nv,code,$('ksPath').value.trim(),$('ksPass').value,$('ksAlias').value.trim(),$('ksKeyPass').value])
  .then(function(r){
    if(wsPath!==myWs){toast('打包完成（已切换工作区，产物在原工作区 out/）');return}
    var pr=parseResult(r);
    var warns=manifestWarningsOf(r);
    var text=formatResult(pr);
    if(pr.status==='failed'&&/倒退/.test(pr.message)){
      var cur=(pr.message.match(/当前\s*([0-9]+)/)||[])[1];
      text+='\n可操作改法（二选一）：① 把 versionCode 输入框改成大于当前值'+(cur?' '+cur:'')+
        ' 的整数再点「修改并打包」；② 清空 versionCode 输入框（只改 versionName、code 保持原值）再打包。未做任何修改，不是死路。';
      var ci=$('newVersionCode');if(ci){ci.focus();ci.select&&ci.select()}
    }
    $('packResult').textContent=text;
    var m=pr.message.match(/产物路径: (.+)/);
    if(m&&pr.status!=='failed'){lastPackPath=m[1].trim();$('packActions').style.display='flex';
      toast('打包完成（'+pr.label+(warns.length?'，有警告，见打包结果':'')+'）')}
    else toast(text.slice(0,120));
  });
  return '打包中…';
}
function packInstall(launch){
  if(!lastPackPath){toast('先打包');return}
  toast('安装中…（安装后自动启动探活）');
  function showInstall(r){
    var pr=parseResult(r);
    $('packResult').textContent=formatResult(pr);
    // 结构化 install 结果已含启动探活档位，不再二次 launch（旧 pid 会误判）；
    // 只有旧格式 OK（无探活）才按 launch 参数补启动一次。
    if(!pr.structured&&pr.status==='unverified'&&launch)
      bridgeCall('launchApp',[current?current.pkg:''])
        .then(function(r2){$('packResult').textContent=formatResult(pr)+'\n'+formatResult(r2)});
    return pr;
  }
  bridgeCall('installApk',[lastPackPath,current?current.pkg:'',false]).then(function(r){
    var pr=showInstall(r);
    if(pr.status==='failed'&&/签名冲突/.test(pr.message)&&confirm('签名冲突。卸载原版再装？（会清应用数据）'))
      bridgeCall('installApk',[lastPackPath,current?current.pkg:'',true])
        .then(function(r2){showInstall(r2)});
  });
}
function packShare(){if(lastPackPath&&B.shareFile)B.shareFile(lastPackPath)}
// 终端异步+历史（持久化本机、点历史只填入不自动执行、可停止）
var termHistIdx=-1,termCallId='',termRunning=false,termStopping=false;
try{termHistory=JSON.parse(localStorage.getItem('apkstudio_term_history')||'[]')}catch(e){termHistory=[]}
function renderTermHistory(){
  var el=$('termHist');if(!el)return;el.innerHTML=termHistory.length?'历史（点填入，不自动执行）：':'暂无终端历史';
  termHistory.forEach(function(h){
    var b=document.createElement('span');b.className='badge';b.textContent=h.slice(0,30);
    b.title=h;b.onclick=function(){$('termCmd').value=h;$('termCmd').focus()};
    el.appendChild(b)});
}
function clearTermHistory(){termHistory=[];termHistIdx=-1;
  localStorage.removeItem('apkstudio_term_history');renderTermHistory();toast('终端历史已清空')}
function setTermRunning(on){
  termRunning=on;
  var sb=$('termStopBtn'),rb=$('termRunBtn');
  if(sb)sb.style.display=on?'':'none';
  if(rb){rb.disabled=on;rb.textContent=on?'执行中…':'执行'}
  var tn=$('termTimeoutNote');if(tn)tn.textContent=toolTimeoutSec();
}
function stopTerm(){
  if(!termRunning||termStopping)return;
  termStopping=true;
  cancelBridgeByOwner('term');
  $('termOut').textContent='⏹ 停止中，等待 Java 确认命令进程终止…（确认前不能跑下一条）';
  toast('正在停止终端命令，等确认…');
}
function runTerm(){
  var cmd=$('termCmd').value.trim();if(!cmd||!B)return;
  if(stopGateBlocked){toast('未确认停止：上一命令进程树可能仍在运行，确认终止前不能跑下一条');return}
  if(unpackInFlight>0){toast('解包中，等解包落盘完再执行终端命令');return}
  if(termRunning){toast('终端已有命令在跑，先停止再执行');return}
  var root=$('termRoot').checked;
  var gen=++termGen;
  $('termOut').style.display='block';
  $('termOut').textContent='执行中…（后台，可切换页面；超时 '+toolTimeoutSec()+' 秒，可点停止）';
  termHistory=[cmd].concat(termHistory.filter(function(h){return h!==cmd})).slice(0,30);
  termHistIdx=-1;
  try{localStorage.setItem('apkstudio_term_history',JSON.stringify(termHistory))}catch(e){}
  renderTermHistory();setTermRunning(true);
  bridgeCall('runShellTimeout',[cmd,root,toolTimeoutSec()],'term').then(function(r){
    if(gen!==termGen)return;
    var wasStopping=termStopping;termStopping=false;
    setTermRunning(false);
    $('termOut').textContent=String(r).indexOf('[[UNCONFIRMED_STOP]]')>=0
      ?('⏹ 未确认停止：进程树可能仍在运行，确认终止前不能跑下一条\n'+r)
      :(wasStopping?('⏹ 已停止\n'+r):r);
  });
}
setTimeout(renderTermHistory,0);
document.addEventListener('keydown',function(e){
  if(document.activeElement!==$('termCmd'))return;
  if(e.key==='ArrowUp'&&termHistory.length){e.preventDefault();
    termHistIdx=Math.min(termHistIdx+1,termHistory.length-1);
    $('termCmd').value=termHistory[termHistIdx]}
  if(e.key==='ArrowDown'){e.preventDefault();
    termHistIdx=Math.max(termHistIdx-1,-1);
    $('termCmd').value=termHistIdx<0?'':termHistory[termHistIdx]}
});
function saveTermOut(){
  if(!wsPath){toast('先打开工作区');return}
  bridgeCall('writeFile',[wsPath+'/terminal-output.txt',$('termOut').textContent])
    .then(function(r){toast(r==='OK'?'已保存 terminal-output.txt':r)});
}
// 快照 UI
var lastSnapId='';
function snapList(){
  if(!wsPath){toast('先打开工作区');return}
  bridgeCall('snapshotList',[wsPath]).then(function(r){$('snapOut').textContent=r});
}
function snapClean(){
  if(typeof agentRun!=='undefined'&&agentRun){toast('Agent 运行/停止确认中，已拦截清理快照；先停止并等确认结束');return}
  if(unpackInFlight>0){toast('解包中，已拦截清理快照；等解包落盘完再操作');return}
  if(!wsPath){toast('先打开工作区');return}
  bridgeCall('snapshotClean',[wsPath,5]).then(function(r){toast(r);snapList();renderProjects()});
}
// changes 为 JSON 数组（kind/rel/status，rel 原始路径保 Tab/换行/反斜杠）；rollback 传原始 rel
function snapUnescapeRel(escRel){
  var raw=String(escRel||'');
  if(raw.endsWith('/'))raw=raw.slice(0,-1); // 目录标记，非路径一部分
  return raw.replace(/\\(.)/g,function(m,c){
    return c==='t'?'\t':c==='n'?'\n':c==='r'?'\r':c});
}
function snapChanges(id){
  var myWs=wsPath;
  bridgeCall('snapshotChanges',[myWs,id]).then(function(r){
    var out=$('snapOut');
    if(r.indexOf('ERROR')===0){out.textContent=r;return}
    var items=null;
    try{var parsed=JSON.parse(r);if(Array.isArray(parsed))items=parsed}catch(e){}
    if(!items){ // 旧桥行格式兜底：首末 Tab 切分
      items=r.split('\n').filter(Boolean).map(function(l){
        var a=l.indexOf('\t'),b=l.lastIndexOf('\t');
        if(a<0)return{kind:'',rel:l,status:''};
        return{kind:l.slice(0,a),rel:b>a?l.slice(a+1,b):l.slice(a+1),status:b>a?l.slice(b+1):''};});
    }
    out.innerHTML='<b>变更（快照 '+esc(id)+'）</b><br>';
    if(!items.length||(items.length===1&&String(items[0].rel||'').indexOf('无变更')>=0)){
      out.appendChild(document.createTextNode('（无变更）'));return}
    items.forEach(function(it){
      var rel=String(it.rel||''); if(rel.endsWith('/'))rel=rel.slice(0,-1);
      var div=document.createElement('div');
      div.textContent=(it.kind||'')+'\t'+rel+(it.status?'\t'+it.status:'')+' ';
      var b=document.createElement('button');b.className='ghost';b.textContent='回滚此文件';
      b.onclick=function(){snapRollback(id,rel)};div.appendChild(b);out.appendChild(div)});
    var all=document.createElement('button');all.textContent='整任务回滚';
    all.onclick=function(){snapRollback(id,'')};out.appendChild(all);
  });
}
function snapRollback(id,rel){
  if(typeof agentRun!=='undefined'&&agentRun){toast('Agent 运行/停止确认中，已拦截手工回滚；先停止并等确认结束');return}
  if(unpackInFlight>0){toast('解包中，已拦截手工回滚；等解包落盘完再操作');return}
  // rel 为原始路径字符串（已反转义），不传转义串；桥参数 JSON 编码保 Tab/换行/反斜杠
  if(!confirm(rel?'回滚文件 '+rel+'？':'整任务回滚到快照 '+id+'？'))return;
  var myWs=wsPath;
  bridgeCall('snapshotRollback',[myWs,id,rel||'']).then(function(r){
    alert(r);
    if(wsPath===myWs){renderFiles();manifestLoad(true);snapChanges(id)}});
}
// 模型测试连接
function testAi(){
  var base=$('aiBaseUrl').value.trim(),model=$('aiModel').value.trim(),key=$('aiKey').value.trim();
  if(!base||!model||!key){toast('先填地址/模型/Key');return}
  if(!B||!B.httpPost){$('aiStatus').textContent='❌ 无网络桥';return}
  $('aiStatus').textContent='测试中…';
  var url=aiChatUrl(base); // 已含 /chat/completions 不双拼
  function attempt(withMax,retried){
    var payload={model:model,messages:[{role:'user',content:'ping'}],stream:false};
    if(withMax)payload.max_tokens=16;
    httpPostTracked(url,{'Content-Type':'application/json','Authorization':'Bearer '+key},
      JSON.stringify(payload),{}).then(function(res){
      var ok=res.ok,status=res.status,body=res.body;
      var errMsg='';
      try{var d=JSON.parse(body);if(d&&d.error)errMsg=d.error.message||JSON.stringify(d.error)}catch(e){}
      if(!ok&&withMax&&!retried&&(status===400||status===422)&&/max_tokens|max_completion_tokens/i.test(String(body))){
        attempt(false,true);return; // 某些接口拒 max_tokens 造成假阴性，去掉重试
      }
      $('aiStatus').textContent=(ok&&!errMsg)?'✅ 连接正常（HTTP '+status+'，'+url+'）'
        :'❌ 失败 HTTP '+status+'：'+(errMsg||String(body).slice(0,300));
    });
  }
  attempt(true,false);
}
// MCP tools/list + 调用
var mcpTools={}; // 合法化工具名 -> {server, serverIndex, tool}（tool.name 为原始名）
var mcpPending={}; // id -> {run, cancel}；取消等 Java 回调确认，不假取消
function cancelMcpRequests(run){
  Object.keys(mcpPending).forEach(function(id){
    if(!run||mcpPending[id].run===run)mcpPending[id].cancel()});
}
function parseMcpBody(text,reqId){
  text=String(text||'');
  var candidates=[];
  // SSE：事件以空行分隔，同一事件多行 data: 拼成一份 JSON；忽略注释/event:/id:/retry:
  var events=text.split(/\r?\n\r?\n/);
  events.forEach(function(ev){
    var dataLines=[];
    ev.split(/\r?\n/).forEach(function(line){
      if(line.indexOf('data:')===0)dataLines.push(line.slice(5).replace(/^ /,''));
    });
    if(dataLines.length)candidates.push(dataLines.join('\n'));
  });
  if(!candidates.length&&text.trim())candidates.push(text.trim());
  var parsed=[];
  candidates.forEach(function(c){try{parsed.push(JSON.parse(c))}catch(e){}});
  if(!parsed.length)return null;
  // 优先与请求 id 对应的响应（服务端通知可能插在前面），其次带 result/error 的
  for(var i=0;i<parsed.length;i++)
    if(reqId!==undefined&&parsed[i]&&String(parsed[i].id)===String(reqId))return parsed[i];
  for(var j=parsed.length-1;j>=0;j--)
    if(parsed[j]&&(parsed[j].result!==undefined||parsed[j].error!==undefined))return parsed[j];
  return parsed[parsed.length-1];
}
function mcpHeaders(m,sessionId){
  var h={'Content-Type':'application/json','Accept':'application/json, text/event-stream'};
  if(m.token)h['Authorization']='Bearer '+m.token;
  if(sessionId)h['Mcp-Session-Id']=sessionId;
  return h;
}
function mcpPost(m,bodyObj,sessionId,opts){
  opts=opts||{};
  var run=opts.run||(opts.agent&&typeof agentRun!=='undefined'?agentRun:null);
  var pendId='mcp'+(++seq);
  return httpPostTracked(m.url,mcpHeaders(m,sessionId),JSON.stringify(bodyObj),{
    registerCancel:function(cancelFn){
      if(run){ // 只有 Agent 发起的 MCP 请求随该 run 停止取消
        mcpPending[pendId]={run:run,cancel:cancelFn};
        run.mcpHttpId=pendId;
      }
    },
    onId:function(id){if(run)run.mcpHttpId=id}
  }).then(function(r){
    delete mcpPending[pendId];
    var sid='';
    try{var hj=JSON.parse(r.headers||'{}');
      sid=hj['mcp-session-id']||hj['Mcp-Session-Id']||''}catch(e){}
    return {ok:r.ok,status:r.status,data:parseMcpBody(r.body,bodyObj.id),
      body:String(r.body||''),sessionId:sid||sessionId||'',
      cancelled:!!r.cancelled,timedOut:!!r.timedOut};
  });
}
var mcpReqSeq=0;
function mcpRpc(m,method,params,sessionId,opts){
  var reqId=++mcpReqSeq;
  return mcpPost(m,{jsonrpc:'2.0',id:reqId,method:method,params:params||{}},sessionId,opts);
}
function mcpNotify(m,sessionId,opts){
  // notifications/initialized：无 id 通知，必须等它完成再发 tools/list（顺序）
  return mcpPost(m,{jsonrpc:'2.0',method:'notifications/initialized'},sessionId,opts);
}
function mcpErrText(r){
  if(r&&r.data&&r.data.error){
    var e=r.data.error;
    return 'JSON-RPC error '+(e.code!==undefined?e.code+' ':'')+(e.message||JSON.stringify(e));
  }
  return 'HTTP '+(r?r.status:0)+' '+String(r?r.body:'').slice(0,500);
}
function mcpSaveServer(idx,orig,fields){
  var ss=mcpServers(),at=-1;
  if(ss[idx]&&ss[idx].url===orig.url&&ss[idx].name===orig.name)at=idx;
  else for(var i=0;i<ss.length;i++)
    if(ss[i].url===orig.url&&ss[i].name===orig.name){at=i;break}
  if(at<0)return -1;
  Object.keys(fields).forEach(function(k){ss[at][k]=fields[k]});
  localStorage.setItem('apkstudio_mcp',JSON.stringify(ss));
  refreshMcpTools();
  return at;
}
// initialize -> notifications/initialized -> tools/list(nextCursor 分页)。任一步 error 都不算已连接。
function mcpInitialize(m,opts){
  return mcpRpc(m,'initialize',{protocolVersion:'2024-11-05',capabilities:{},
    clientInfo:{name:'apk-ai-studio',version:APP_VERSION}},'',opts).then(function(r){
    if(r.cancelled)return {ok:false,cancelled:true,error:'已取消'};
    if(!r.ok||!r.data||r.data.error||!r.data.result)
      return {ok:false,error:'initialize 失败：'+mcpErrText(r),status:r.status};
    var sid=r.sessionId||'';
    return mcpNotify(m,sid,opts).then(function(nr){
      var warn='';
      if(nr.cancelled)return {ok:false,cancelled:true,error:'已取消'};
      if(nr.sessionId)sid=nr.sessionId; // session 轮换：后续请求用新 id
      if(!nr.ok||(nr.data&&nr.data.error))
        warn='notifications/initialized 失败：'+mcpErrText(nr)+'（已继续拉工具，部分服务器不支持通知时可忽略）';
      var tools=[],seenTool={},cursor='',seenCursor={},pages=0;
      function nextPage(){
        var params=cursor?{cursor:cursor}:{};
        return mcpRpc(m,'tools/list',params,sid,opts).then(function(r2){
          if(r2.cancelled)return {ok:false,cancelled:true,error:'已取消'};
          if(!r2.ok||!r2.data||r2.data.error||!r2.data.result)
            return {ok:false,error:'tools/list 失败：'+mcpErrText(r2),status:r2.status,sessionId:sid};
          (r2.data.result.tools||[]).forEach(function(t){
            if(t&&t.name&&seenTool[t.name])return; // 分页重复工具去重
            if(t&&t.name)seenTool[t.name]=true;tools.push(t)});
          sid=r2.sessionId||sid; // session 轮换回存由调用方保存最终 sid
          cursor=r2.data.result.nextCursor||'';
          if(cursor&&seenCursor[cursor]){
            warn=(warn?warn+'；':'')+'tools/list cursor 重复（'+String(cursor).slice(0,40)+'），已停止分页防死循环';
            cursor='';
          }else if(cursor){seenCursor[cursor]=true;
            if(++pages<20)return nextPage();
            warn=(warn?warn+'；':'')+'tools/list 分页超过 20 页，只取了前 '+tools.length+' 个';}
          return {ok:true,tools:tools,sessionId:sid,warn:warn};
        });
      }
      return nextPage();
    });
  });
}
function testMcp(i){
  var m=mcpServers()[i];if(!m||!B)return;
  $('mcpOut').style.display='block';$('mcpOut').textContent='连接 '+m.url+' …';
  mcpInitialize(m).then(function(r){
    if(!r.ok){
      mcpSaveServer(i,m,{tools:[],sessionId:''}); // 失败不报已连接，也不留旧工具冒充
      $('mcpOut').textContent='❌ 未连接：'+r.error;
      return;
    }
    mcpSaveServer(i,m,{tools:r.tools,sessionId:r.sessionId});
    $('mcpOut').textContent='✅ 已连接，工具 '+r.tools.length+' 个（Agent 可直接调用）'+
      (r.warn?'\n⚠️ '+r.warn:'')+'：\n'+
      r.tools.map(function(t){return '- '+t.name+'：'+(t.description||'')+
        '\n  参数 '+JSON.stringify(t.inputSchema||{}).slice(0,300)}).join('\n');
  });
}
function mcpHash(str){var h=5381;for(var i=0;i<str.length;i++)h=((h<<5)+h+str.charCodeAt(i))>>>0;
  return h.toString(36)}
function mcpToolKey(si,toolName,used){
  var clean=String(toolName||'tool').replace(/[^A-Za-z0-9_-]/g,'_');
  var base='mcp__'+si+'__'+clean;
  var key=base;
  if(key.length>64)key=base.slice(0,55)+'_'+mcpHash(base+'|'+toolName); // 超 64 截断+哈希，映射回原始名
  if(used[key])key=key.slice(0,55)+'_'+mcpHash(base+'|'+toolName+'|'+si);
  var n=2;while(used[key]){key=key.slice(0,60)+'_'+(n++);}
  used[key]=true;return key;
}
function refreshMcpTools(){
  mcpTools={};var used={};
  mcpServers().forEach(function(m,si){
    if(!m||typeof m!=='object')return;
    (Array.isArray(m.tools)?m.tools:[]).forEach(function(t){
      if(!t||!t.name)return; // 工具表含 null/缺 name 时跳过，不让整页脚本抛错卡死
      var key=mcpToolKey(si,t.name,used);
      mcpTools[key]={server:m,serverIndex:si,tool:t};
    });
  });
}
refreshMcpTools();
function mcpSessionInvalid(r,hadSession){
  if(!r)return false;
  if(r.status===404)return true; // Streamable HTTP: session 已终止/不存在
  var t=mcpErrText(r)+' '+String(r.body||'');
  if(/session/i.test(t)&&/(invalid|expired|not found|terminated|unknown|missing)/i.test(t))return true;
  // 400 自愈：带 session 调用被 400 拒，多为 session 失效/协议不认，重新 initialize 重试一次
  if(r.status===400&&hadSession)return true;
  return false;
}
function callMcpTool(fullName,args,run){
  // 任何同步抛错/Promise 拒绝都转 ERROR 字符串回传，绝不让 Agent 的 chain 挂死
  try{return callMcpToolInner(fullName,args,run).catch(function(e){
    return 'ERROR: MCP 调用失败：'+((e&&e.message)||e)})}
  catch(e){return Promise.resolve('ERROR: MCP 调用失败：'+((e&&e.message)||e))}
}
function callMcpToolInner(fullName,args,run){
  var entry=mcpTools[fullName];
  if(!entry||!entry.tool||!entry.tool.name)
    return Promise.resolve('ERROR: MCP 工具不存在，先到 MCP 页测试连接拉取工具');
  var ss=mcpServers(),m=ss[entry.serverIndex];
  if(!m||m.url!==entry.server.url)m=entry.server;
  var opts={agent:!!(run||agentRun),run:run||agentRun||null},toolName=entry.tool.name,serverIndex=entry.serverIndex;
  function doCall(sessionId,retried){
    return mcpRpc(m,'tools/call',{name:toolName,arguments:args||{}},sessionId,opts)
    .then(function(r){
      if(r.cancelled)return 'ERROR: MCP 调用已取消';
      if(r.sessionId&&r.sessionId!==sessionId)
        mcpSaveServer(serverIndex,m,{sessionId:r.sessionId}); // session 轮换回存（服务器已删则不存）
      if(!retried&&mcpSessionInvalid(r,!!sessionId)){
        return mcpInitialize(m,opts).then(function(init){
          if(init.cancelled)return 'ERROR: MCP 调用已取消';
          if(!init.ok)return 'ERROR: MCP session 失效且重新连接失败：'+init.error;
          mcpSaveServer(serverIndex,m,{tools:init.tools,sessionId:init.sessionId});
          return doCall(init.sessionId,true).then(function(txt){
            return init.warn?txt+'\n⚠️ '+init.warn:txt}); // 同一原始工具名重试
        });
      }
      if(r.timedOut)return 'ERROR: MCP 调用超时（已取消并确认），可重试或换工具';
      if(r.data&&r.data.error)return 'ERROR: MCP 调用失败：'+mcpErrText(r);
      if(!r.ok)return 'ERROR: MCP 调用失败 HTTP '+r.status+' '+String(r.body||'').slice(0,1000);
      if(r.data&&r.data.result){
        var content=r.data.result.content||[];
        var text=content.map(function(c){return c.text!==undefined?c.text:JSON.stringify(c)}).join('\n')
          ||JSON.stringify(r.data.result).slice(0,6000);
        if(r.data.result.isError)return 'ERROR: MCP 工具报错：'+text;
        return text;
      }
      return 'ERROR: MCP 调用无结果 HTTP '+r.status+' '+String(r.body||'').slice(0,1000);
    });
  }
  return doCall(m.sessionId||entry.server.sessionId||'',false);
}
// Agent 工具集（异步执行、可停止）
var AGENT_TOOLS_V26=AGENT_TOOLS.concat([
 {type:'function',function:{name:'manifest_info',description:'读 Manifest 结构化信息（版本/权限/组件/exported）',parameters:{type:'object',properties:{}}}},
 {type:'function',function:{name:'manifest_edit',description:'改 Manifest：versionName任意长度/versionCode/label/加删权限/组件exported。结果带状态档位[状态: verified/unverified/partial/failed]与验证项，不一致报 failed 未落盘',parameters:{type:'object',properties:{versionName:{type:'string'},versionCode:{type:'integer'},versionCodeMajor:{type:'integer',description:'versionCode 高位（major<<32|versionCode）'},label:{type:'string'},addPerms:{type:'array',items:{type:'string'}},removePerms:{type:'array',items:{type:'string'}},exported:{type:'object'}},required:[]}}},
 {type:'function',function:{name:'dex_replace_string',description:'Dex 字符串整串精确匹配（非子串）等长替换并修复 checksum/SHA-1，替换后完整 validate：old 须与 dex 字符串池整条完全一致。原 dex 已无效且替换后仍无效报 failed 不落盘',parameters:{type:'object',properties:{old:{type:'string'},new:{type:'string'},force:{type:'boolean',description:'标识符字符串强制替换（先看引用警告，合法性仍校验）'}},required:['old','new']}}},
 {type:'function',function:{name:'arsc_strings',description:'浏览/搜索 resources.arsc 字符串（子串搜索，结果含 total 总数与截断标记）',parameters:{type:'object',properties:{keyword:{type:'string'}}}}},
 {type:'function',function:{name:'arsc_replace_string',description:'arsc 字符串整串精确匹配（非子串）等长替换，落盘后复读确认：old 须与全局池整条完全一致',parameters:{type:'object',properties:{old:{type:'string'},new:{type:'string'}},required:['old','new']}}},
 {type:'function',function:{name:'read_hex',description:'读文件十六进制段（只读，offset 字节，length 默认1024上限2048，结果尾部给总字节与本段范围，可翻页）',parameters:{type:'object',properties:{path:{type:'string'},offset:{type:'integer'},length:{type:'integer'}},required:['path']}}},
 {type:'function',function:{name:'install_apk',description:'root 安装 APK，安装后自动启动探活（新进程存活+无新崩溃才 verified，探活未确认降 partial/unverified）。签名冲突可 uninstall_first 卸载重装，会清数据',parameters:{type:'object',properties:{path:{type:'string'},pkg:{type:'string'},uninstall_first:{type:'boolean'}},required:['path']}}},
 {type:'function',function:{name:'launch_app',description:'启动应用并探活：新 pid 存活且无新崩溃才 verified，旧 pid/未检出降 partial',parameters:{type:'object',properties:{pkg:{type:'string'}},required:['pkg']}}},
 {type:'function',function:{name:'force_stop',description:'强制停止应用',parameters:{type:'object',properties:{pkg:{type:'string'}},required:['pkg']}}},
 {type:'function',function:{name:'merge_splits',description:'实验：合并 split 文件到工作区（只复制文件，不合并 resources.arsc/dex，不清 Manifest split 属性，合并包可能装不上，须实测并向用户明示）',parameters:{type:'object',properties:{}}}}
]);
// 修正旧工具描述：read_file 分段、pack 任意长度
AGENT_TOOLS_V26.forEach(function(t){
  if(t.function.name==='read_file'){
    t.function.description='读工作区文本文件（分段，offset/length 字节，单段上限 4000 字节；未读完时结果末尾给出下一段 offset，必须按提示续读，不要假设已读全文）';
    t.function.parameters.properties.offset={type:'integer'};
    t.function.parameters.properties.length={type:'integer'};
  }
  if(t.function.name==='pack_apk')
    t.function.description='把当前工作区重打包签名到 out/（不覆盖旧产物），回报路径大小，并做产物验证（系统解析比对/签名校验/zip 对齐），结果带状态档位与验证项。versionName 任意长度。修改完必须调用真正打包，不要只给脚本';
  if(t.function.name==='run_command'){
    t.function.parameters.properties.timeout_sec={type:'integer',description:'超时秒，默认设置值'};
  }
  if(t.function.name==='dex_search')
    t.function.description='Dex 搜索 strings/classes/methods（子串忽略大小写）。classes 含已定义类（class_defs，命中行标 [defined]）与仅被引用的类（type_ids，标 [referenced]），结果头给两类计数，不要把 referenced 当已定义。结果含 per-dex errors：有失败时 total 只是已成功 dex 的部分总数';
  if(t.function.name==='search_workspace'){
    t.function.description='工作区全文搜索；regex=true 时 keyword 为正则（嵌套量词等危险模式会被粗筛拦下），exts 为类型过滤如 xml,json';
    t.function.parameters.properties.regex={type:'boolean'};
    t.function.parameters.properties.exts={type:'string'};
  }
});
var agentRun=null;
function agentToolsAll(){
  var tools=AGENT_TOOLS_V26.slice();
  Object.keys(mcpTools).forEach(function(name){
    var t=mcpTools[name].tool;
    tools.push({type:'function',function:{name:name,
      description:'[MCP] '+(t.description||t.name),
      parameters:t.inputSchema||{type:'object',properties:{}}}});
  });
  return tools;
}
function runToolAsync(name,args,run){
  return new Promise(function(resolve){
    try{
      name=String(name||'');
      if(!args||typeof args!=='object'||Array.isArray(args))args={};
      if(name.indexOf('mcp__')===0){
        // MCP 拒绝/抛错走 ERROR 回传，Promise 必须 settle（旧版无 catch 会挂死 Agent）
        Promise.resolve().then(function(){return callMcpTool(name,args,run)})
          .then(resolve,function(e){resolve('ERROR: MCP 调用失败：'+((e&&e.message)||e))});
        return}
      if(name==='todo_write'){$('todoList').innerHTML=(args.items||[]).map(function(x){return '<div class="queue-item">☐ '+esc(x)+'</div>'}).join('');resolve('清单已更新');return}
      if(name==='analyze'){resolve(report&&reportForWs===wsPath?trunc(JSON.stringify(report),6000):'ERROR: 当前工作区暂无报告（未打开或报告未生成完），不要用旧报告');return}
      if(confirmExecOn()&&['write_file','run_command','delete_file','pack_apk','manifest_edit','dex_replace_string','arsc_replace_string','install_apk'].indexOf(name)>=0){
        if(!confirm('AI 要执行 '+name+'：'+JSON.stringify(args).slice(0,500)+'\n确定执行？')){resolve('用户拒绝');return}
      }
      var call=null;
      if(name==='list_dir')call=bridgeCall('listDir',[args.path||wsPath],run);
      else if(name==='read_file'){
        var rfOff=args.offset===undefined?0:args.offset;
        if(!Number.isInteger(rfOff)||rfOff<0){resolve('ERROR: read_file offset 须为非负整数');return}
        var rfLen=Math.max(1,Math.min(args.length||4000,4000));
        call=bridgeCall('readFileRange',[args.path,rfOff,rfLen],run)
        .then(function(r){if(r.indexOf('ERROR')===0)return r;var d;try{d=JSON.parse(r)}catch(e){return r}
          var actual=(d.offset===undefined?rfOff:d.offset);
          return '[read_file 本段实际起始字节 offset='+actual+
            (actual!==rfOff?'（请求 '+rfOff+'，UTF-8 边界对齐后移）':'')+
            '，到字节 '+d.next+'，共 '+d.total+' 字节]\n'+d.content+
            (d.truncated?'\n…(未读完，下一段请用 offset='+d.next+' 续读)':'\n(已读完)')});
      }
      else if(name==='search_workspace'){
        if(args.regex){var badRe=dangerousRegex(args.keyword||'');
          if(badRe){resolve('ERROR: '+badRe);return}}
        call=bridgeCall('searchWorkspaceEx',[wsPath,args.keyword,!!args.regex,args.exts||''],run);
      }
      else if(name==='dex_search')call=bridgeCall('dexSearch',[wsPath||(current&&current.path),args.keyword,args.mode||'strings'],run)
        .then(function(r){if(r.indexOf('ERROR')===0)return r;
          var d;try{d=JSON.parse(r)}catch(e){return r}
          return dexResultHead(d,args.mode||'strings')+'\n'+(d.hits||[]).join('\n')});
      else if(name==='write_file')call=bridgeCall('readFile',[args.path],run).then(function(old){
        if(run&&run.stopped)return 'ERROR: 已取消';
        return bridgeCall('writeFile',[args.path,args.content],run).then(function(r){
          if(r==='OK')showDiff(args.path,String(old).indexOf('ERROR')===0?'':old,args.content);
          return r})});
      else if(name==='run_command')call=bridgeCall('runShellTimeout',[args.cmd,!!args.root,args.timeout_sec||toolTimeoutSec()],run);
      else if(name==='grab_logcat')call=bridgeCall('logcat',[current?current.pkg:'',2000],run)
        .then(function(r){return crashExtract(r,current?current.pkg:'')});
      else if(name==='pack_apk'){
        if(!wsPath){resolve('ERROR: 未选择分析应用/工作区');return}
        if(args.new_version_code!==undefined&&args.new_version_code!==0&&
          (!Number.isInteger(args.new_version_code)||args.new_version_code<1||args.new_version_code>2147483647)){
          resolve('ERROR: new_version_code 须为正整数');return}
        call=bridgeCall('packApkEx',[wsPath,args.output_name||'',args.new_version_name||'',
          args.new_version_code||0,$('ksPath').value.trim(),$('ksPass').value,
          $('ksAlias').value.trim(),$('ksKeyPass').value],run)
          .then(function(r){
            var pr=parseResult(r);
            var m=pr.message.match(/产物路径: (.+)/);
            var text=formatResult(pr);
            if(m&&pr.status!=='failed'){lastPackPath=m[1].trim();
              $('packResult').textContent=text;$('packActions').style.display='flex';
              text+='\n（打包卡片上有 安装/安装并启动/分享 按钮）';}
            return text;});
      }
      else if(name==='copy_file')call=bridgeCall('fileOp',['copy',args.from,args.to],run);
      else if(name==='move_file')call=bridgeCall('fileOp',['move',args.from,args.to],run);
      else if(name==='delete_file')call=bridgeCall('fileOp',['delete',args.path,''],run);
      else if(name==='manifest_info')call=bridgeCall('manifestInfo',[wsPath],run)
        .then(function(r){var w=manifestWarningsOf(r);
          return (w.length?'⚠️ '+w.join('\n⚠️ ')+'\n':'')+r});
      else if(name==='manifest_edit'){
        if(args.versionCode!==undefined&&(!Number.isInteger(args.versionCode)||args.versionCode<1||args.versionCode>2147483647)){
          resolve('ERROR: versionCode 须为 1..2147483647 整数');return}
        call=bridgeCall('manifestEdit',[wsPath,JSON.stringify(args)],run)
          .then(function(r){return formatManifestResult(r)});
      }
      else if(name==='dex_replace_string')call=bridgeCall(args.force?'dexReplaceForce':'dexReplace',[wsPath,args.old,args.new],run).then(function(r){return formatResult(r)});
      else if(name==='arsc_strings')call=bridgeCall('arscStrings',[wsPath,args.keyword||'',300],run)
        .then(function(r){if(r.indexOf('ERROR')===0)return r;
          var d;try{d=JSON.parse(r)}catch(e){return r}
          var total=(d.total===undefined?'未知（后端未返回）':d.total);
          return 'arsc 共 '+total+' 条，显示 '+(d.hits||[]).length+' 条'+
            (d.truncated?'（已截断）':'')+'\n'+(d.hits||[]).join('\n')});
      else if(name==='arsc_replace_string')call=bridgeCall('arscReplace',[wsPath,args.old,args.new],run).then(function(r){return formatResult(r)});
      else if(name==='read_hex'){
        var hxOff=args.offset===undefined?0:args.offset;
        if(!Number.isInteger(hxOff)||hxOff<0){resolve('ERROR: read_hex offset 须为非负整数');return}
        var hxLen=Math.max(16,Math.min(args.length||1024,2048));
        call=bridgeCall('readHex',[args.path,hxOff,hxLen],run)
          .then(function(r){if(r.length<=6000)return r;
            var fi=r.lastIndexOf('\n[共');
            return r.slice(0,5500)+'\n…(hex 段过长已截断显示，用 offset 翻页)'+(fi>=0?r.slice(fi):'')});
      }
      else if(name==='install_apk')call=bridgeCall('installApk',[args.path,args.pkg||(current?current.pkg:''),!!args.uninstall_first],run).then(function(r){return formatResult(r)});
      else if(name==='launch_app')call=bridgeCall('launchApp',[args.pkg],run).then(function(r){return formatResult(r)});
      else if(name==='force_stop')call=bridgeCall('appAction',['forceStop',args.pkg,''],run);
      else if(name==='merge_splits')call=bridgeCall('mergeSplits',[wsPath],run);
      else{resolve('未知工具 '+name);return}
      // 桥 Promise 拒绝/结果变换抛错也必须 settle，否则 chain 永远等下去
      Promise.resolve(call).then(function(r){resolve(name==='read_file'?String(r):trunc(r,6000))},
        function(e){resolve('工具错误：'+((e&&e.message)||e))});
    }catch(e){resolve('工具错误：'+((e&&e.message)||e))}
  });
}
function agentInFlight(run){
  // 在途 = 模型请求 / 工具执行（含 MCP 两段请求之间）/ Java 桥 / MCP HTTP，任一未 settle 都算
  if(run.httpPending||run.toolPending>0||pendingBridgeCount(run)>0)return true;
  return Object.keys(mcpPending).some(function(id){return mcpPending[id].run===run});
}
function stopAgent(){
  if(!agentRun||agentRun.finished)return;
  var run=agentRun;
  if(run.stopping){toast('停止确认中，等 Java 回调…（未假停止）');return}
  run.stopped=true;run.stopping=true;run.stopAt=Date.now();
  if(run.statusEl)run.statusEl.textContent='⏹ 停止中：等待 Java/模型请求终止确认，未确认前不会开始下一任务…';
  // 每个取消单独防抛错：某个桥方法抛错不能让停止流程半路死掉、永远收不了尾
  function safeCancel(fn){try{fn()}catch(e){}}
  if(run.httpCancelFn)safeCancel(run.httpCancelFn); // 模型请求：等 httpPostTracked 回调 settle
  else if(run.httpId&&B&&B.httpCancel)safeCancel(function(){B.httpCancel(run.httpId)});
  safeCancel(function(){cancelMcpRequests(run)}); // 只取消本 run 的 MCP，等真实回调
  safeCancel(function(){cancelBridgeByOwner(run)}); // 快照/工具：等 __bridgeCallback
  if(B&&B.cancelAgentCalls)safeCancel(function(){B.cancelAgentCalls()});
  if(run.finished)return; // 取消同步回调已收尾
  if(!agentInFlight(run)){
    // 无在途（暂停/步间/工具已结束等任何阶段）直接收尾，不等一个永远不会来的回调
    if(run.finish)run.finish('(被用户停止)');
    else{agentRun=null;setChatBusy(false)}
    return;
  }
  run.stopTimer=setInterval(function(){
    if(run.finished){clearInterval(run.stopTimer);return}
    if(run.statusEl)run.statusEl.textContent='⏹ 仍在等待停止确认（已 '+
      Math.round((Date.now()-run.stopAt)/1000)+' 秒），未假停止，下一任务不会提前开始…';
  },15000);
  toast('正在停止 Agent，等确认…');
}
var _stopChat=stopChat;
stopChat=function(silent){
  if(agentRun){stopAgent();if(!silent)toast('正在停止 Agent，等 Java 确认终止后才算停');return}
  _stopChat(silent);
};
function summarizeToolText(t,limit){
  t=String(t==null?'':t);if(t.length<=limit)return t;
  var lines=t.split('\n');
  var keep=lines.filter(function(l){return /^(\[状态:|验证:|OK|ERROR|产物路径|大小|✅|❌)/.test(l)||/成功|失败|已取消|offset=/.test(l)})
    .slice(-4).map(function(l){return l.length>200?l.slice(0,200)+'…(结论行共 '+l.length+' 字)':l});
  return t.slice(0,Math.floor(limit*0.55))+'\n…(旧工具结果已压缩：共 '+t.length+' 字，保留开头与结论行)\n'+
    (keep.length?keep.join('\n')+'\n':'')+t.slice(-Math.floor(limit*0.25));
}
// tool_calls 参数摘要：长字符串只留头尾+总长，保证仍是合法 JSON，50 步不爆上下文
function summarizeToolCallArgs(argsStr){
  var raw=String(argsStr||'{}');
  if(raw.length<=800)return raw;
  var obj;try{obj=JSON.parse(raw)}catch(e){
    return JSON.stringify({summary:raw.slice(0,500),note:'原参数共 '+raw.length+' 字，已摘要'})}
  function shrink(v){
    if(typeof v==='string')
      return v.length>160?v.slice(0,80)+'…(共 '+v.length+' 字)…'+v.slice(-40):v;
    if(Array.isArray(v))return v.slice(0,10).map(shrink)
      .concat(v.length>10?['…共 '+v.length+' 项']:[]);
    if(v&&typeof v==='object'){var o={};Object.keys(v).slice(0,20).forEach(function(k){o[k]=shrink(v[k])});return o}
    return v;
  }
  var out=JSON.stringify(shrink(obj));
  if(out.length>700)out=JSON.stringify({summary:out.slice(0,500),note:'原参数共 '+raw.length+' 字，已摘要'});
  return out;
}
function compressToolCalls(calls){
  if(!calls)return calls;
  return calls.map(function(c){
    if(!c||!c.function)return c;
    var copy={id:c.id,type:c.type||'function',
      function:{name:c.function.name,arguments:summarizeToolCallArgs(c.function.arguments)}};
    return copy;
  });
}
// 上下文压缩：不删消息（保 tool 配对），旧结果/旧对话/工具参数只留摘要+结论，近段保全文
function compressMsgs(msgs){
  var total=0;
  msgs.forEach(function(m){
    total+=String(m.content||'').length;
    (m.tool_calls||[]).forEach(function(c){
      total+=String((c.function&&c.function.arguments)||'').length});
  });
  var recentFrom=Math.max(1,msgs.length-8);
  return msgs.map(function(m,i){
    if(i===0)return m;
    var c={role:m.role,content:m.content};
    if(m.tool_call_id)c.tool_call_id=m.tool_call_id;
    if(m.tool_calls)c.tool_calls=compressToolCalls(m.tool_calls);
    if(typeof m.content!=='string')return c;
    if(total<24000&&m.content.length<=4000)return c;
    if(m.role==='tool'&&i<recentFrom){c.content=summarizeToolText(m.content,600);return c}
    if(m.role==='tool'){c.content=summarizeToolText(m.content,3000);return c}
    if(i<recentFrom&&m.content.length>1200){c.content=summarizeToolText(m.content,800);return c}
    if(m.content.length>4000){c.content=summarizeToolText(m.content,2000);return c}
    return c;
  });
}

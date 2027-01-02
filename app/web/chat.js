function sendChat(prefill,fromPump,resumeToken){
  var text=prefill||$('chatInput').value.trim();if(!text)return false;
  try{if(B&&B.flightLogJs)B.flightLogJs('SEND','用户发送 len='+text.length+' agent='+($('agentMode').checked?'开':'关')+' 目标='+(knownPkg()||'未选')+' 内容头='+text.slice(0,160))}catch(e){}
  var busyReason=chatBusy()?'当前任务':stopGateBlocked?'未确认停止':unpackInFlight>0?'解包中':
    manualBusy>0?'手工修改进行中':termBusyNow()?'终端命令运行中':'';
  if(busyReason){
    if(fromPump)return false;
    if(!enqueueChat(text))return false; /* 满 50 明示未入队，输入保留 */
    if(!prefill){$('chatInput').value='';lsDel('apkstudio_chat_draft')}
    toast('已排队（'+busyReason+'，FIFO），完成后自动发送');return true;
  }
  var s=aiConfig();
  if(!aiConfigOk(s)){
    if(fromPump)return false;
    alert('先填 AI 设置（排队消息不会被吞，补齐后点继续发送队列）');return false}
  if(queueHold&&chatQueue.length&&!fromPump){
    if(!enqueueChat(text))return false;
    if(!prefill){$('chatInput').value='';lsDel('apkstudio_chat_draft')}
    toast('队列中有恢复的未发送消息，已按 FIFO 排在其后');resumeQueue();return true}
  if($('agentMode').checked){
    if(!prefill){$('chatInput').value='';lsDel('apkstudio_chat_draft')}
    notePromptVersionUsed(); /* 真发下一条才换新戳 */
    sendAgent(text,s,resumeToken);return true}
  var m=text.match(/^\s*(?:请|帮我)?(?:把)?版本号?(?:修)?改(?:为|成|到)\s*(\d+\.\d+\.\d+)\s*(?:并打包)?[。！!]?\s*$/);
  if(m){
    chatSink.html='<div class="chat-me">'+esc(text)+'</div>';
    if(!prefill){$('chatInput').value='';lsDel('apkstudio_chat_draft')}
    setTimeout(function(){
      chatSink.html='<div class="chat-ai">'+esc(packVersion(m[1],function(finalText){
        chatSink.html='<div class="chat-ai">'+esc(finalText)+'</div>'}))+'</div>';
    },60);
    return true;
  }
  notePromptVersionUsed();
  chatSink.html='<div class="chat-me">'+esc(text)+'</div>';
  if(!prefill){$('chatInput').value='';lsDel('apkstudio_chat_draft')}
  var ctx='当前分析目标：'+(current?((current.name||'')+' ('+(knownPkg()||'包名待分析校正')+')，工作区 '+wsPath):'未选择')+'\n';
  if(report&&reportForWs===wsPath)ctx+='当前 APK 分析报告：'+JSON.stringify(report).slice(0,5000)+'\n';
  if(editPath)ctx+='当前打开的文件 '+editPath+'（模式 '+(typeof editMode!=='undefined'?editMode:'?')+(typeof editMode!=='undefined'&&editMode!=='text-full'?'，非完整文本、勿当全文':'')+'）内容：\n'+$('editor').value.slice(0,6000);
  var msgs=[{role:'system',content:systemPromptVersionLine()+'\n'+($('sysPrompt').value.trim()||'你是 Android APK 分析与修改助手，回答简洁直接。')+'\n'+personalPromptText()+'\n'+(SKILLS[$('skillSel').value]||'')+'\n'+(typeof userSkillsPrompt==='function'?userSkillsPrompt():'')+ctx}]
    .concat(chatHistory.slice(-10)).concat([{role:'user',content:text}]);
  $('chatCtxInfo').textContent='上下文：报告 '+((report&&reportForWs===wsPath)?'有':'无')+' · 当前文件 '+(editPath?editPath.split('/').pop():'无')+' · 历史 '+Math.min(chatHistory.length,10)+' 条';
  var payload={model:s.model,temperature:0,messages:msgs,stream:true};
  var bubble=document.createElement('div');bubble.className='chat-ai';
  bubble.innerHTML='<div class="chat-status">已发送，等待响应…</div>'+
    '<details class="think" style="display:none"><summary>思考过程</summary><div class="think-body"></div></details>'+
    '<div class="chat-answer md">…</div>';
  $('chatLog').appendChild(bubble);
  bubble.scrollIntoView({behavior:'smooth'});
  var r={id:'cb'+(++seq),text:text,answer:'',rawAnswer:'',reasoning:'',baseReasoning:'',embeddedThink:'',
    start:Date.now(),lastChunkAt:Date.now(),el:bubble,done:false,gotChunk:false,fellBack:false,
    sseBuf:'',sseData:[],streamError:'',finishReason:'',
    url:aiChatUrl(s.baseUrl),
    headers:{'Content-Type':'application/json','Authorization':'Bearer '+s.key},
    cfg:s,payload:payload};
  r.rec=aiRecordStart({cfg:s,mode:'STREAM',attempt:1,taskId:'chat',timeouts:aiTimeouts(),inputSummary:msgs.length+' 条消息'});
  activeReq=r;setChatBusy(true);renderReq(r);
  persistPendingTask({kind:'chat',text:text,wsPath:wsPath,pkg:knownPkg(),startedAt:Date.now(),agent:false});
  r.timer=setInterval(function(){if(!r.done)renderReq(r)},300);
  // 流式看门狗：长时间无 chunk 先取消并等 Java 确认，不假停止、不并发重试
  r.watchdogTimer=setInterval(function(){
    if(r.done||r.stopping||r.watchdogFired)return;
    var idle=r.gotChunk?aiTimeouts().idleMs:aiTimeouts().firstByteMs;
    if(Date.now()-r.lastChunkAt<idle)return;
    r.watchdogFired=true;
    var st=r.el&&r.el.querySelector('.chat-status');
    if(st)st.textContent='⏱ 流式响应超时，正在取消并等 Java 确认…';
    toast('流式响应超时，正在取消并等确认…');
    if(B&&B.httpCancel){B.httpCancel(r.id);
      /* 宽限收尾：Java 永不回调也不能永久 busy；用户随后停止则由
       * stopChat 的停止宽限接管（此处 stopping 时不抢收尾） */
      r.watchdogGraceTimer=setTimeout(function(){
        r.watchdogGraceTimer=null;
        if(r.done||r.stopping||r.fellBack)return; /* 已 fallback 不误杀 */
        r.unconfirmedStop=true;
        finishReq(r,'error','流式响应超时未确认终止（Java 未在宽限内确认，迟到结果已丢弃，未宣称已确认停止）');
      },HTTP_GRACE_MS);
    }
    else finishReq(r,'error','流式响应超时（无取消桥）');
  },1000);
  if(B&&B.httpOptions)B.httpOptions(r.id,JSON.stringify(aiTimeouts()));
  if(B&&B.httpPostStream)B.httpPostStream(r.url,JSON.stringify(r.headers),JSON.stringify(payload),r.id);
  else if(B&&B.httpPost)chatRecover(r,'当前版本无流式桥',true);
  else finishReq(r,'error','浏览器预览模式无网络桥');
  return true;
}
var rawLog='',logLevel='',rawLogPkg='',rawLogTruncated=false;
function setLogLevel(l){logLevel=l||'';renderLog()}
function renderLog(){var q=($('logFilter').value||'').toLowerCase();
  var all=rawLog.split('\n');
  var lines=all.filter(function(x){
    if(q&&x.toLowerCase().indexOf(q)<0)return false;
    if(logLevel==='E'&&!/\sE\s|FATAL|AndroidRuntime|Exception|Error/i.test(x))return false;
    return true});
  var shown=lines.slice(-2000);
  $('logOut').textContent=(rawLogTruncated?'（日志已截断：只保留尾部，共 '+all.length+' 行）\n':'')+
    (lines.length>shown.length?'（过滤后 '+lines.length+' 行，只显示最后 '+shown.length+' 行）\n':'')+
    (shown.join('\n')||'（过滤后无日志，共 '+all.length+' 行）')}
function copyLog(){var t=$('logOut').textContent;
  if(navigator.clipboard)navigator.clipboard.writeText(t).then(function(){toast('已复制')});
  else toast('长按日志手动复制')}

// ---- v1.5 新增 ----
function quickCmd(c){$('termCmd').value=c;runTerm()}
var termHistory=[];
function appAct(a){
  var pkg=knownPkg();
  if(!pkg){toast('先选应用并等包名校正（包名未知时不对错包操作）');return}
  if(a!=='launch'&&!confirm('对 '+pkg+' 执行 '+a+'？'))return;
  return guardOnce('appAct:'+a,function(){
    return bridgeCall('appAction',[a,pkg,'']).then(function(ar){
      toast(parseResult(ar).structured?formatResult(ar).slice(0,200):String(ar).slice(0,200))});
  },'应用操作');
}
function makePlugin(){
  var gate=manualGateReason('生成插件模板');if(gate){toast(gate);return}
  var name=$('plName').value.trim()||'MyPlugin';
  if(!confirm('生成插件模板「'+name+'」？同名模板可能被覆盖。'))return;
  return guardOnce('makePlugin',function(){
    var r=B.makePlugin(name,$('plPkg').value.trim()||knownPkg(),$('plCls').value.trim()||'com.example.MainActivity',$('plMethod').value.trim()||'onCreate');
    $('plResult').textContent=String(r);
  },'生成插件');
}

// ---- LSPosed 模块合一：插件管理（配置格式与 Java PluginConfig 一致）----
var lsposedPlugins=[];
var LP_DEFAULT_ID='bridge_ok_probe';
/* 显示清洗：解字面 \uXXXX、去替换符/控制符，防乱码；空名给可辨识兜底 */
function lpClean(v){var t=String(v==null?'':v);
t=t.replace(/\\u([0-9a-fA-F]{4})/g,function(m,h){return String.fromCharCode(parseInt(h,16))});
return t.replace(/[\uFFFD\u0000-\u0008\u000B\u000C\u000E-\u001F\u007F]/g,'').replace(/\s+/g,' ').trim()}
function lpName(p){var n=lpClean(p&&p.name);if(n)return n;
return (p&&p.type==='method_hook'?'方法 Hook 插件':p&&p.type==='method_log'?'方法日志插件':p&&p.type==='toast'?'屏幕提示插件':p.type==='ui_probe'?'运行时探针插件':p.type==='recorder'?'悬浮窗录制插件':p.type==='ui_rule'?'录制规则插件':'探针插件')+'（'+(lpClean(p&&p.target)||'所有作用域')+'）'}
function lpParse(text){var out=[];String(text||'').split('\n').forEach(function(line){
if(!line.trim())return;var f=[],cur='',i,c,n;
for(i=0;i<line.length;i++){c=line[i];
if(c==='\\'&&i+1<line.length){n=line[++i];cur+=n==='t'?'\t':n==='n'?'\n':n==='r'?'\r':n}
else if(c==='\t'){f.push(cur);cur=''}else cur+=c}
f.push(cur);if(f.length<4||!f[0].trim())return;
/* 保真解析：lpClean 只用于显示，绝不写回配置。结构字段只 trim；
   name/text/returnSpec 原样保留（string 返回值/toast 的空格、字面 \uXXXX、
   控制符都不得被任意保存静默改掉）。显示处再 lpClean。 */
out.push({id:String(f[0]).trim(),enabled:f[1].trim()==='1',target:String(f[2]).trim(),
type:(f[3].trim()==='method_hook'?'method_hook':f[3].trim()==='method_log'?'method_log':f[3].trim()==='toast'?'toast':f[3].trim()==='ui_probe'?'ui_probe':f[3].trim()==='recorder'?'recorder':f[3].trim()==='ui_rule'?'ui_rule':'probe'),name:String(f[4]==null?'':f[4]),
cls:String(f[5]==null?'':f[5]).trim(),method:String(f[6]==null?'':f[6]).trim(),text:String(f[7]==null?'':f[7]),returnSpec:String(f[8]==null?'':f[8]),logArgs:String(f[9]||'').trim()==='1',signature:String(f[10]==null?'':f[10]).trim(),argSpec:String(f[11]==null?'':f[11]),fieldSpec:String(f[12]==null?'':f[12]),ruleSpec:String(f[13]==null?'':f[13])})});return out}
function lpEsc(s){return String(s==null?'':s).replace(/\\/g,'\\\\').replace(/\t/g,'\\t').replace(/\n/g,'\\n').replace(/\r/g,'\\r')}
function lpSerialize(list){return list.map(function(p){return [p.id,p.enabled?'1':'0',p.target,p.type,p.name,p.cls,p.method,p.text||'',p.returnSpec||'',p.logArgs?'1':'0',p.signature||'',p.argSpec||'',p.fieldSpec||'',p.ruleSpec||''].map(lpEsc).join('\t')}).join('\n')+'\n'}
function lpTypeLabel(p){return p.type==='toast'?'屏幕提示 Toast':p.type==='method_hook'?'方法 Hook（参数/返回值）':p.type==='method_log'?'方法日志':p.type==='ui_probe'?'运行时探针（控件树+性能日志）':p.type==='recorder'?'悬浮窗录制（注入后挂控制条录操作）':p.type==='ui_rule'?'录制规则（隐藏/自动点击，影子试跑）':'探针 BRIDGE_OK（只验证注入）'}
/* 统一搜索口径（网格/详情共用）：显示名+中文类型+全部字段 */
function lpSearchText(p){return [lpName(p),p&&p.name,p&&p.id,p&&p.target,p&&p.type,lpTypeLabel(p||{}),p&&p.cls,p&&p.method,p&&p.text,p&&p.returnSpec,p&&p.signature,p&&p.argSpec,p&&p.fieldSpec,p&&p.ruleSpec].join(' ').toLowerCase()}
/* 默认探针判定（纯函数）：Java 无配置时回默认探针文本供展示，未落盘不生效。
* v3.8 起优先走 lsposedPluginListEx 的 saved 真值区分「未落盘默认探针」与
* 「用户真保存的同 id 探针」；旧桥无 Ex 时 saved=null，退回同 id 启发式明示。 */
var lsposedSaved=null;
var lsposedWarn=''; /* 双通道同步失败警告（Java ListEx warning），明示不假装已生效 */
var lsposedSync=null; /* {syncState,serviceConnected,fileSeq,remoteSeq,localSeq} */
function lpSyncLabel(){if(!lsposedSync)return '';var m={ok:'同步：RemotePreferences 已确认',file_only:'同步：仅落盘文件（LSPosed service 未连接）',partial:'同步：RemotePreferences 失败',failed:'同步：落盘校验失败'};return (m[lsposedSync.syncState]||('同步：'+lsposedSync.syncState))+'（文件 seq='+lsposedSync.fileSeq+' 远端 seq='+lsposedSync.remoteSeq+'）'}
function lpReadConfig(){
if(B&&B.lsposedPluginListEx){
var r;try{r=String(B.lsposedPluginListEx())}
catch(e){return {error:'ERROR: 读取插件配置失败：'+((e&&e.message)||e)}}
if(r.indexOf('ERROR:')===0)return {error:r};
try{var o=JSON.parse(r);
if(o&&typeof o.text==='string')return {text:o.text,saved:o.saved===true,warning:String(o.warning||''),sync:{syncState:String(o.syncState||'unknown'),serviceConnected:o.serviceConnected===true,fileSeq:o.fileSeq|0,remoteSeq:o.remoteSeq|0,localSeq:o.localSeq|0}};
}catch(e){}
return {error:'ERROR: lsposedPluginListEx 返回结构不合法，未假装为空'};
}
if(!B||!B.lsposedPluginList)return {missing:'lsposedPluginList'};
var r2;try{r2=String(B.lsposedPluginList())}
catch(e){return {error:'ERROR: 读取插件配置失败：'+((e&&e.message)||e)}}
if(r2.indexOf('ERROR:')===0)return {error:r2};
return {text:r2,saved:null};
}
function lpIsDefaultOnly(list){
return Array.isArray(list)&&list.length===1&&list[0].id===LP_DEFAULT_ID&&
!list[0].target&&list[0].type==='probe'&&!list[0].cls&&!list[0].method;
}
/* 分组（纯函数）：items.i 为原列表下标，搜索过滤后仍可按 id 定位 */
function pluginGroups(list){
var map=Object.create(null),order=[];
(list||[]).forEach(function(p,i){
var key=p.target||'';
if(!map[key]){map[key]={target:key,label:key||'所有作用域',items:[]};order.push(key)}
map[key].items.push({p:p,i:i})});
order.sort(function(a,b){
if(!a)return 1;if(!b)return -1;return a<b?-1:a>b?1:0});
return order.map(function(k){return map[k]});
}
/* App 图标网格 tiles（纯函数）：每组一 tile，计数与 pluginGroups 同口径，
* 所有作用域组 target='' 排最后；names 供网格搜索按插件名找 App。 */
function pluginAppTiles(list){
return pluginGroups(list).map(function(g,gi){
var on=g.items.filter(function(x){return x.p.enabled}).length;
return {target:g.target,label:g.label,gi:gi,total:g.items.length,
enabled:on,disabled:g.items.length-on,
names:g.items.map(function(x){return lpName(x.p)}),
searchText:g.items.map(function(x){return lpSearchText(x.p)}).join(' ')};});
}
/* 详情组（纯函数）：只返回目标组（target='' 为所有作用域），无此组 null */
function pluginDetailGroup(list,target){
var gs=pluginGroups(list);
for(var i=0;i<gs.length;i++)if(gs[i].target===(target||''))return gs[i];
return null;
}
function pluginCenterStats(list,saved){
list=list||lsposedPlugins;
if(saved===undefined)saved=(list===lsposedPlugins?lsposedSaved:null);
var on=list.filter(function(p){return p.enabled}).length;
var targets=Object.create(null);list.forEach(function(p){targets[p.target||'']=1});
return {total:list.length,enabled:on,disabled:list.length-on,
groups:Object.keys(targets).length,
defaultOnly:saved!==true&&lpIsDefaultOnly(list)};
}
/* 整组开关计划（纯函数）：按 target 作用于全组，不受搜索子集影响。
* 返回 {list:新列表(拷贝), changed:实际变更数}，不改原列表。 */
function pluginGroupTogglePlan(list,target,want){
var changed=0;
var next=(list||[]).map(function(p){
var q=Object.assign({},p);
if((q.target||'')===(target||'')&&q.enabled!==!!want){q.enabled=!!want;changed++}
return q});
return {list:next,changed:changed};
}
/* 保存结果判定（纯函数）：OK 但 prefs 同步失败 = partial，不算成功 */
function lpSaveVerdict(r){
var s=String(r==null?'':r);
if(s.indexOf('PARTIAL')===0)return {ok:false,partial:true,msg:s};
if(s.indexOf('OK')!==0)return {ok:false,partial:false,msg:s};
if(/SharedPreferences 同步失败|prefs 同步失败|同步失败/.test(s))
return {ok:false,partial:true,
msg:'插件配置已写文件，但同步未确认（RemotePreferences/service）：目标进程可能读旧配置（已禁用插件可能复活），请点「重试同步」。原始返回：'+s.slice(0,300)};
return {ok:true,partial:false,msg:s};
}
/* 重启目标结果判定（纯函数）：强停/启动任一 ERROR/PARTIAL/非零 exit 都明示，不恒报已重启 */
function restartResultVerdict(forceRes,launchRes,pkg){
function bad(r){
var s=String(r==null?'':r);
if(!s.trim())return '无返回';
if(s.indexOf('ERROR')===0)return s.slice(0,200);
if(s.indexOf('PARTIAL')===0)return s.slice(0,200);
var m=s.match(/\[exit=(-?\d+)\]/);
if(m&&m[1]!=='0')return 'exit='+m[1]+'：'+s.slice(0,200);
var pr=(typeof parseResult==='function')?parseResult(s):null;
if(pr&&pr.status==='failed')return pr.message||s.slice(0,200);
if(pr&&pr.status==='partial')return pr.message||s.slice(0,200);
return '';
}
var fb=bad(forceRes),lb=bad(launchRes);
if(fb&&lb)return {ok:false,msg:'强停与启动都未确认成功（强停：'+fb+'；启动：'+lb+'），不要当已重启'};
if(fb)return {ok:false,msg:'强停未确认成功（'+fb+'），启动返回：'+String(launchRes).slice(0,200)+'；插件可能未重新注入'};
if(lb)return {ok:false,msg:'已强停但启动未确认成功（'+lb+'），请手动打开 '+(pkg||'目标应用')+' 后再看日志'};
return {ok:true,msg:'已强停并重启 '+(pkg||'目标应用')+'（强停与启动均返回 OK），稍等几秒看 BRIDGE_OK 日志确认注入'};
}
/* 注入日志时间标注（纯函数）：解析最新一条时间；无时间戳明示无法判断新旧 */
function probeLogAnnotate(lines,nowMs){
var hits=(lines||[]).filter(function(x){return String(x).trim()});
if(!hits.length)return '无注入日志行，不能宣称注入成功。';
var last=String(hits[hits.length-1]);
var now=new Date(nowMs||Date.now());
var t=null,m=last.match(/(\d{4})-(\d{2})-(\d{2})[ T](\d{2}):(\d{2}):(\d{2})/);
if(m)t=new Date(+m[1],+m[2]-1,+m[3],+m[4],+m[5],+m[6]);
else{
m=last.match(/(?:^|\s)(\d{2})-(\d{2})\s+(\d{2}):(\d{2}):(\d{2})/);
if(m){
t=new Date(now.getFullYear(),+m[1]-1,+m[2],+m[3],+m[4],+m[5]);
/* 跨年：日志月日比今天大很多半是去年年底 */
if(t-now>7*24*3600*1000)t=new Date(now.getFullYear()-1,+m[1]-1,+m[2],+m[3],+m[4],+m[5]);
}
}
if(!t||isNaN(t.getTime()))
return '⚠️ 日志行无可解析时间戳，无法判断是否为本次注入（可能是旧日志）；强停重启目标后立刻刷新，看是否有新行，不要凭旧行宣称注入成功。\n';
var ageMin=Math.round((now-t)/60000);
if(ageMin<-2)return '⚠️ 最新一条日志时间在未来（约 '+(-ageMin)+' 分钟后，时钟不一致），无法据此判断本次注入；重启目标后立刻刷新看新行。\n';
if(ageMin>10)return '⚠️ 最新一条注入日志是约 '+ageMin+' 分钟前的（'+last.slice(0,19)+'），可能是旧日志，不代表本次注入成功；强停重启目标后立刻刷新确认有新行。\n';
return '（最新一条注入日志约 '+Math.max(0,ageMin)+' 分钟前，时间 '+last.slice(0,19)+'）\n';
}
var pluginGroupsCache=[];
/* 两级视图状态：null=App 图标网格，字符串=详情目标（''=所有作用域）。
* 开关/编辑/删除走 lsposedList 重渲染不重置它，详情保持；组删空自动回网格。 */
var lpAppView=null;
var lpAppIconCache=Object.create(null);
function lpAppInfo(target){
if(!target)return {label:'所有作用域',icon:'',installed:false};
if(lpAppIconCache[target])return lpAppIconCache[target];
var info={label:target,icon:'',installed:false};
if(B&&B.appIconInfo){
try{var o=JSON.parse(String(B.appIconInfo(target)));
if(o&&typeof o==='object')info={
label:lpClean(o.label)||target,
icon:(typeof o.icon==='string'&&/^[A-Za-z0-9+/=]+$/.test(o.icon))?o.icon:'',
installed:o.installed===true};
}catch(e){}}
if(info.installed||info.icon)lpAppIconCache[target]=info;return info;
}
function lpAppIconHtml(target,info){
if(info&&info.icon)return '<img class="lp-app-ico" alt="" src="data:image/png;base64,'+info.icon+'">';
var letter=target?String((info&&info.label)||target).slice(0,1).toUpperCase():'全';
return '<span class="lp-app-ico lp-app-letter">'+esc(letter)+'</span>';
}
function lpOpenApp(gi){var g=pluginGroupsCache[gi];if(!g)return;
lpAppView=g.target;var kwEl=$('lpSearch'),kw=kwEl?String(kwEl.value||'').trim().toLowerCase():'';
/* 搜索词命中组内插件则保留进详情定位；只命中 App 名则清掉不假空 */
if(kw&&!g.items.some(function(x){return lpSearchText(x.p).indexOf(kw)>=0}))kwEl.value='';
lsposedRender()}
function lpBackApps(){lpAppView=null;lsposedRender()}
function openPluginCenter(){lpAppView=null;lpAppIconCache=Object.create(null);
var kw=$('lpSearch');if(kw)kw.value='';switchPage('plugin');return lsposedList()}
function lsposedRender(){var el=$('lsposedList');if(!el)return;
var st=pluginCenterStats(),stats=$('lpStats');
if(stats)stats.textContent=st.defaultOnly
?(lsposedSaved===false
?'仅有默认探针（Java 已确认未落盘、未生效）：点开关或新建保存后才落盘生效。'
:'仅有默认探针展示（可能未落盘、未生效）：点开关或新建保存后才落盘；若你已保存过同名探针则为已保存配置（桥暂不能区分）。')
:'共 '+st.total+' 个插件 · 已打开 '+st.enabled+' · 已关闭 '+st.disabled+' · '+
st.groups+' 个目标分组。开关即时保存，重启目标应用后生效。'+(lpSyncLabel()?' '+lpSyncLabel()+'。':'')+(lsposedWarn?' ⚠️ '+lsposedWarn:'');
if(!lsposedPlugins.length){pluginGroupsCache=[];lpAppView=null;
el.innerHTML='<div class="small">暂无插件，在下方新建一个探针，写好后在这里打开/关闭。</div>';return}
var kwEl=$('lpSearch'),kw=kwEl?String(kwEl.value||'').trim().toLowerCase():'';
function visible(p){
if(!kw)return true;
return lpSearchText(p).indexOf(kw)>=0;
}
/* 分组与整组开关始终基于全量列表；搜索只过滤显示 */
var groups=pluginGroups(lsposedPlugins);
pluginGroupsCache=groups;
/* 当前详情组被删空/改走：自动回网格，不停在空详情 */
if(lpAppView!==null&&!pluginDetailGroup(lsposedPlugins,lpAppView)){
lpAppView=null;if(kwEl){kwEl.value='';kw='';}}
if(kwEl)kwEl.placeholder=lpAppView===null
?'搜 App 名 / 包名 / 插件名 / 类名 / 方法名，点图标看该 App 插件'
:'搜该 App 的插件名 / 类型 / 类名 / 方法名';
if(lpAppView===null){
/* 一级：App 图标网格，每组一 tile（真图标/字母占位），搜索过滤 App */
var tiles=pluginAppTiles(lsposedPlugins).filter(function(t){
var info=t.info=lpAppInfo(t.target);
if(!kw)return true;
return ([info.label,t.target,t.label].join(' ')+' '+(t.searchText||''))
.toLowerCase().indexOf(kw)>=0;});
if(!tiles.length){
el.innerHTML='<div class="small">没有匹配「'+esc(kw)+'」的 App，换个关键词或清空搜索。</div>';return}
el.innerHTML='<div class="lp-app-grid">'+tiles.map(function(t){
var info=t.info;
var name=t.target?info.label:'所有作用域';
var sub=t.target?t.target:'LSPosed 勾选的作用域';
var note=(t.target&&!info.installed)?'<span class="small">未安装 / 读不到</span>':'';
var def=(st.defaultOnly&&!t.target)?'<span class="lp-state off">'
+(lsposedSaved===false?'默认探针·未落盘':'默认展示·可能未落盘')+'</span>':'';
return '<button type="button" class="lp-app-tile" onclick="lpOpenApp('+t.gi+')">'
+lpAppIconHtml(t.target,info)
+'<b>'+esc(name)+'</b><span class="lp-app-pkg">'+esc(sub)+'</span>'
+'<span class="small">'+t.enabled+'/'+t.total+' 已打开</span>'
+note+def+'</button>'}).join('')+'</div>';
return;
}
/* 二级：详情只显示该 App 全部插件（搜索过滤插件行，整组开关作用全组） */
var g=pluginDetailGroup(lsposedPlugins,lpAppView);
var gi=-1;for(var gj=0;gj<groups.length;gj++)if(groups[gj].target===g.target){gi=gj;break}
var info=lpAppInfo(g.target);
var vis=g.items.filter(function(x){return visible(x.p)});
var on=g.items.filter(function(x){return x.p.enabled}).length;
var groupNote=kw?(' · 搜索命中 '+vis.length+'/'+g.items.length+'，整组开关作用于全组 '+g.items.length+' 个'):'';
var head='<div class="lp-group"><div class="lp-detail-head">'
+'<button class="ghost lp-mini" onclick="lpBackApps()">← 返回全部 App</button>'
+lpAppIconHtml(g.target,info)
+'<span class="lp-detail-title"><b>目标应用：'
+esc(g.target?(info.label+(info.label!==g.target?'（'+g.target+'）':'')):'所有作用域（LSPosed 勾了哪个应用就管哪个）')+'</b> '
+'<span class="small">'+on+'/'+g.items.length+' 已打开'+groupNote
+((g.target&&!info.installed)?' · 未安装 / 读不到图标':'')+'</span></span></div>'
+'<div class="lp-detail-actions"><button class="ghost lp-mini" onclick="lsposedGroupToggle('+gi+',true)">全部打开'+(kw?'（全组）':'')+'</button>'
+'<button class="ghost lp-mini" onclick="lsposedGroupToggle('+gi+',false)">全部关闭'+(kw?'（全组）':'')+'</button>'
+(g.target?'<button class="ghost lp-mini" onclick="lsposedRestartGroup('+gi+')">重启目标</button>':'')
+'<button class="ghost lp-mini" onclick="lsposedProbeLog()">日志</button></div>';
var rows=vis.map(function(x){var p=x.p,i=x.i;
var isDefault=st.defaultOnly&&p.id===LP_DEFAULT_ID;
return '<div class="lp-row"><span class="lp-row-text">'
+'<b>'+(i+1)+'. '+esc(lpName(p))+'</b> <span class="lp-state '+(p.enabled?'on':'off')+'">'
+(p.enabled?'已打开':'已关闭')+'</span>'
+(isDefault?' <span class="lp-state off">'
+(lsposedSaved===false?'默认探针·未落盘':'默认展示·可能未落盘')+'</span>':'')
+'<br><span class="small">管理目标：'+esc(lpClean(p.target)||'所有作用域（LSPosed 勾了哪个应用就管哪个）')+'</span>'
+'<br><span class="small">类型：'+lpTypeLabel(p)
+(p.type==='toast'?'<br>提示文字：'+esc(lpClean(p.text)||'注入成功（默认）'):'')
+(p.cls?'<br>类：'+esc(lpClean(p.cls))+'<br>方法：'+esc(lpClean(p.method)||'（未填）'):'')+(p.returnSpec?'<br>返回值：'+esc(lpClean(p.returnSpec)):'')+(p.argSpec?'<br>参数改写：'+esc(lpClean(p.argSpec)):'')+(p.fieldSpec?'<br>字段置位：'+esc(lpClean(p.fieldSpec)):'')+(p.type==='ui_rule'?'<br>录制规则：'+esc(ruleSpecSummary(p.ruleSpec)):'')+(p.type==='recorder'?'<br>打开目标应用后顶部出现录制控制条：开始/暂停/标记/结束':'')+(p.signature?'<br>签名过滤：'+esc(lpClean(p.signature)):'')+(p.logArgs?'<br>记录参数/结果：是':'')
+'<br>id：'+esc(lpClean(p.id))+'</span></span><span class="lp-row-actions">'
+'<label class="lp-switch" title="打开/关闭插件"><input type="checkbox" '
+(p.enabled?'checked ':'')+'onchange="lsposedToggle('+i+',this.checked)">'
+'<span></span></label>'
+'<button class="ghost lp-mini" onclick="lsposedEdit('+i+')">编辑</button>'
+'<button class="ghost lp-mini" onclick="lsposedProbeLog()">日志</button>'
+'<button class="ghost lp-mini" onclick="lsposedDel('+i+')">删除</button></span></div>'}).join('');
el.innerHTML=head+(vis.length?rows
:'<div class="small">该 App 下没有匹配「'+esc(kw)+'」的插件，换个关键词或清空搜索。</div>')+'</div>'}
function lsposedBridgeMissing(what){
var msg='桥不可用：当前版本无 '+what+'，插件中心不可用（未假装已加载/已保存；需 Java 桥合入，见 MERGE_NOTES）';
toast(msg);
var stats=$('lpStats');if(stats)stats.textContent=msg;
var el=$('lsposedList');if(el)el.textContent=msg;
return false;
}
function lsposedList(){
var rc=lpReadConfig();
if(rc.missing)return lsposedBridgeMissing(rc.missing);
if(rc.error){toast(rc.error);var el=$('lsposedList');
if(el)el.textContent='读取插件配置失败：'+rc.error;return false}
lsposedPlugins=lpParse(rc.text);lsposedSaved=rc.saved;lsposedWarn=rc.warning||'';lsposedSync=rc.sync||null;lsposedRender();return true}
function lsposedSyncRetry(){if(!B||!B.lsposedPluginSyncRetry)return lsposedBridgeMissing('lsposedPluginSyncRetry');var r;try{r=String(B.lsposedPluginSyncRetry())}catch(e){toast('重试同步失败：'+((e&&e.message)||e));return false}var v=lpSaveVerdict(r);toast(v.msg.slice(0,300));var res=$('lpResult');if(res)res.textContent=v.msg;lsposedList();return v.ok}
function lsposedSave(note){
if(!B||!B.lsposedPluginSave)return lsposedBridgeMissing('lsposedPluginSave');
var r;
try{r=String(B.lsposedPluginSave(lpSerialize(lsposedPlugins)))}
catch(e){toast('插件配置保存失败：'+((e&&e.message)||e));lsposedList();return false}
var v=lpSaveVerdict(r);
toast(v.ok&&note?note:v.msg.slice(0,300));
var res=$('lpResult');if(res&&!v.ok)res.textContent=v.msg;
lsposedList(); /* 以文件真值刷新，保存失败不留假状态 */
return v.ok}
function lsposedToggle(i,want){var shown=lsposedPlugins[i];if(!shown)return;
if(!lsposedList()){toast('读取现有插件配置失败，已中止（未写回）');return}
var p=(lsposedPlugins[i]&&lsposedPlugins[i].id===shown.id)?lsposedPlugins[i]:lsposedPlugins.filter(function(x){return x.id===shown.id})[0];
if(!p){toast('插件已被删除或配置已变，列表已刷新');return}
p.enabled=(want===undefined?!p.enabled:!!want);
lsposedSave((p.enabled?'已打开「':'已关闭「')+(p.name||p.id)+'」，重启目标应用后生效')}
function lsposedGroupToggle(gi,want){var g=pluginGroupsCache[gi];if(!g)return;
var target=g.target,label=g.label;
if(!lsposedList()){toast('读取现有插件配置失败，已中止（未写回）');return}
var plan=pluginGroupTogglePlan(lsposedPlugins,target,want);
if(!plan.changed){toast('「'+label+'」全组插件已全部'+(want?'打开':'关闭'));lsposedRender();return}
lsposedPlugins=plan.list;
lsposedSave('已'+(want?'打开':'关闭')+'「'+label+'」全组 '+plan.changed+' 个插件（不受搜索过滤影响），重启目标应用后生效')}
function lsposedRestartGroup(gi){var g=pluginGroupsCache[gi];
var pkg=g?g.target:'';
if(!pkg){toast('所有作用域分组没有单一目标，先在下方填目标包名');return}
var el=$('lpPkg');if(el)el.value=pkg;
lsposedRestartTarget()}
function lsposedDel(i){var shown=lsposedPlugins[i];if(!shown)return;
if(!confirm('删除插件「'+(shown.name||shown.id)+'」？'))return;
if(!lsposedList()){toast('读取现有插件配置失败，已中止删除（未写回）');return}
var idx=(lsposedPlugins[i]&&lsposedPlugins[i].id===shown.id)?i:-1;
if(idx<0)lsposedPlugins.forEach(function(x,j){if(x.id===shown.id&&idx<0)idx=j});
if(idx<0){toast('插件已被删除，列表已刷新');return}
var wasLast=lsposedPlugins.length===1;
lsposedPlugins.splice(idx,1);
if(!lsposedSave()&&wasLast)
toast('删除最后一个插件保存未确认成功，列表已按文件真值刷新')}
function lsposedEdit(i){var p=lsposedPlugins[i];if(!p)return;
$('lpEditId').value=p.id;$('lpName').value=p.name||'';$('lpPkg').value=p.target||'';
$('lpType').value=p.type;$('lpCls').value=p.cls||'';$('lpMethod').value=p.method||'';if($('lpText'))$('lpText').value=p.text||'';if($('lpReturn'))$('lpReturn').value=p.returnSpec||'';if($('lpLogArgs'))$('lpLogArgs').checked=!!p.logArgs;if($('lpSignature'))$('lpSignature').value=p.signature||'';if($('lpArgSpec'))$('lpArgSpec').value=p.argSpec||'';if($('lpFieldSpec'))$('lpFieldSpec').value=p.fieldSpec||'';if($('lpRuleSpec'))$('lpRuleSpec').value=p.ruleSpec||'';
$('lpSaveBtn').textContent='保存修改';$('lpCancelEdit').style.display='';
$('lpResult').textContent='编辑中：'+(p.name||p.id)+'（保存后重启目标生效）';
var form=$('lpFormCard');if(form&&form.scrollIntoView)form.scrollIntoView({behavior:'smooth',block:'start'})}
function lsposedCancelEdit(){$('lpEditId').value='';$('lpSaveBtn').textContent='新建并启用';
$('lpCancelEdit').style.display='none';$('lpResult').textContent=''}
/* 强停重启目标：pkgOverride 显式包名优先（录制页手填 recPkg，P1-4），
   resultId 结果写回的页面元素（录制页 recorderResult/插件中心 lpResult） */
function lsposedRestartTarget(pkgOverride,resultId){
var pkg=String(pkgOverride||'').trim()||($('lpPkg')&&$('lpPkg').value.trim())||knownPkg();
var resEl=$(resultId||'lpResult');
if(!pkg){toast('先填目标包名或选择应用');return}
if(!confirm('强停并重启 '+pkg+'？（插件改动重启后生效）'))return;
return guardOnce('lsposedRestart',function(){
var forceRes='';
return bridgeCall('appAction',['forceStop',pkg,'']).then(function(r){
forceRes=String(r==null?'':r);
return bridgeCall('appAction',['launch',pkg,'']);
}).then(function(r){
var v=restartResultVerdict(forceRes,String(r==null?'':r),pkg);
toast(v.msg.slice(0,300));
if(resEl)resEl.textContent=v.msg+'\n强停返回：'+forceRes.slice(0,300)+
'\n启动返回：'+String(r==null?'':r).slice(0,300);
},function(e){
var msg='重启目标失败：'+((e&&e.message)||e)+'（未假报已重启）';
toast(msg);if(resEl)resEl.textContent=msg;
});
},'重启目标')}
function lsposedAdd(){var name=$('lpName').value.trim()||'BRIDGE_OK 探针';
var type=$('lpType').value;
var p={id:'p'+Date.now().toString(36),enabled:true,
target:$('lpPkg').value.trim(),type:type,name:name,
cls:$('lpCls').value.trim(),method:$('lpMethod').value.trim(),text:$('lpText')?$('lpText').value:'',returnSpec:$('lpReturn')?$('lpReturn').value:'',logArgs:$('lpLogArgs')?$('lpLogArgs').checked:false,signature:$('lpSignature')?$('lpSignature').value.trim():'',argSpec:$('lpArgSpec')?$('lpArgSpec').value:'',fieldSpec:$('lpFieldSpec')?$('lpFieldSpec').value:'',ruleSpec:$('lpRuleSpec')?$('lpRuleSpec').value:''};
if(type==='toast'&&p.text==='')p.text='注入成功';
if(p.returnSpec.trim()==='')p.returnSpec='';
if((type==='method_log'||type==='method_hook')&&(!p.cls||!p.method)){toast('方法插件要填类名和方法名');return} if(type==='method_hook'&&p.returnSpec){var rerr=validateReturnSpec(p.returnSpec);if(rerr){toast(rerr);return}} if(p.signature){var serr2=validateSignature(p.signature);if(serr2){toast(serr2);return}} var aerr=validateArgSpec(p.argSpec);if(aerr){toast(aerr);return} var ferr=validateFieldSpec(p.fieldSpec);if(ferr){toast(ferr);return} if(type==='ui_rule'&&!p.ruleSpec.trim()){toast('ui_rule 要填规则规格（或用上方导入录制自动生成）');return} if(type==='recorder'&&!p.target){toast('悬浮窗录制必须填目标包名');return}
if(!lsposedList()){toast('读取现有插件配置失败，已中止（未写回，旧配置未动）');return}
var editId=$('lpEditId').value;
if(editId){
var idx=-1;lsposedPlugins.forEach(function(x,j){if(x.id===editId)idx=j});
if(idx<0){toast('要编辑的插件已不存在，列表已刷新');lsposedCancelEdit();return}
p.id=editId;p.enabled=lsposedPlugins[idx].enabled;
lsposedPlugins[idx]=p;
if(lsposedSave()){$('lpResult').textContent='已保存修改。强停重启目标应用后生效，看 BRIDGE_OK 日志/屏幕提示。';
lsposedCancelEdit()}
return}
if(lpIsDefaultOnly(lsposedPlugins)&&lsposedSaved!==true){
if(!confirm(lsposedSaved===false
?'当前仅有默认探针（Java 已确认未落盘、未生效）。新建将不把默认探针带入落盘（防全作用域探针被动启用）。确定新建？取消则不保存。'
:'当前仅有默认探针展示（可能未落盘、未生效）。新建将不把默认探针带入落盘（防全作用域探针被动启用）。确定新建？取消则不保存。'))return;
lsposedPlugins=[];
}
if(lsposedPlugins.some(function(x){return x.name===name})&&
!confirm('已有同名插件「'+name+'」，同名会让 AI 按名定位歧义，仍新建？'))return;
lsposedPlugins.push(p);
if(lsposedSave()){lpAppView=p.target;lsposedRender();$('lpResult').textContent='已新建并启用。重启目标应用后看 BRIDGE_OK 日志/屏幕提示。'}}
function lsposedProbeLog(){return guardOnce('lsposedLog',function(){
return bridgeCall('runShellTimeout',['logcat -d -t 3000 | grep -iE "BRIDGE_OK|INJECTED|HOOK_FAIL"',true,30]).then(function(r){
var el=$('lsposedLog');el.style.display='block';
var raw=String(r==null?'':r);
if(raw.indexOf('ERROR')===0){el.textContent='看日志失败：'+raw.slice(0,500);return}
var lines=raw.split('\n').filter(function(x){
return x.trim()&&!/^\[exit=-?\d+\]$/.test(x.trim())&&x.trim()!=='[stderr]'});
var hits=lines.filter(function(x){return /BRIDGE_OK|INJECTED|HOOK_FAIL/i.test(x)});
if(!hits.length){
el.textContent='无 BRIDGE_OK/INJECTED/HOOK_FAIL 日志（最近 3000 行内无匹配）：先确认 LSPosed 已启用工坊并勾目标作用域，再强停并重启目标应用，然后立刻回来刷新。';
return}
var note=probeLogAnnotate(hits);
var body=hits.join('\n');
if(body.length>8000)body='…（共 '+body.length+' 字，只显示尾部 8000 字，最新行在最下面）\n'+body.slice(-8000);
el.textContent=note+body})},'看日志')}
/* ---- AI 双向同步：lsposed_plugin_* 工具后端（与插件中心同一份配置）---- */
/* return_value 值校验（纯函数）：不只验前缀，数值/布尔值本身合法才放行；
   string 值原样保留（含空格），null/void 不得带值。返回 '' 合法。 */
function validateReturnSpec(spec){
var s=String(spec==null?'':spec);if(s.trim()==='')return '';
var i=s.indexOf(':'),kind=(i<0?s:s.slice(0,i)).trim().toLowerCase(),v=i<0?null:s.slice(i+1);
if(['boolean','int','integer','long','float','double','byte','short','char','string','null','void'].indexOf(kind)<0)
return 'return_value 格式须为 boolean:true/int:0/long:0/float:0/double:0/string:text/null/void';
if(kind==='null'||kind==='void'){
if(v!==null&&v.trim()!=='')return 'return_value '+kind+' 不得带值（写 '+kind+' 即可）';
return ''}
if(v===null)return 'return_value '+kind+' 必须带值，如 '+kind+':'+(kind==='boolean'?'true':kind==='string'?'text':'0');
if(kind==='string')return '';
var t=v.trim();
if(kind==='boolean')return /^(true|false)$/i.test(t)?'':'return_value boolean 只接受 true/false，收到：'+t.slice(0,40);
if(kind==='int'||kind==='integer'){
if(!/^[+-]?\d+$/.test(t))return 'return_value int 须为整数，收到：'+t.slice(0,40);
var n=Number(t);return n>=-2147483648&&n<=2147483647?'':'return_value int 超出 32 位范围：'+t.slice(0,40)}
if(kind==='long'){
if(!/^[+-]?\d+$/.test(t))return 'return_value long 须为整数，收到：'+t.slice(0,40);
try{var b=BigInt(t);return b>=-9223372036854775808n&&b<=9223372036854775807n?'':'return_value long 超出 64 位范围'}catch(e){return 'return_value long 不合法：'+t.slice(0,40)}}
if(kind==='byte'||kind==='short'){
if(!/^[+-]?\d+$/.test(t))return 'return_value '+kind+' 须为整数，收到：'+t.slice(0,40);
var m=Number(t),lo=kind==='byte'?-128:-32768,hi=kind==='byte'?127:32767;
return m>=lo&&m<=hi?'':'return_value '+kind+' 超出范围 '+lo+'..'+hi}
if(kind==='char')return v.length===1?'':'return_value char 只接受一个字符';
var f=Number(t);
return t!==''&&isFinite(f)?'':'return_value '+kind+' 须为有限数值，收到：'+t.slice(0,40);
}
function validateSignature(sig){sig=String(sig||'').trim();if(!sig)return '';
if(!/^\((?:[ZBCSIJFD]|\[*(?:[ZBCSIJFD]|L[^;.()]+;))*\)(?:V|[ZBCSIJFD]|\[*(?:[ZBCSIJFD]|L[^;.()]+;))$/.test(sig))
return 'signature 须为描述符签名，如 (Ljava/lang/String;I)Z（留空=全部重载）';return ''}

/* arg_rewrite/field_set 规格校验（纯函数，v5.0.2）：
   arg_rewrite: 0=boolean:true;1=int:0  field_set: couldReward=boolean:true
   值规格同 return_value（void 不可）；string 值不能含 ; */
function validateValueSpec(vs,label){
var e=validateReturnSpec(vs);if(e)return label+' '+e.replace('return_value','值规格');
if(String(vs).trim().toLowerCase()==='void')return label+' void 不能作参数/字段值';
return ''}
function validateArgSpec(spec){
var s=String(spec==null?'':spec);if(s.trim()==='')return '';
var seen={};
var items=s.split(';');
for(var i=0;i<items.length;i++){var t=items[i].trim();
if(!t)return 'arg_rewrite 有空条目（格式 0=boolean:true;1=int:0）';
var eq=t.indexOf('=');if(eq<=0)return 'arg_rewrite 条目须形如 0=boolean:true，收到：'+t.slice(0,40);
var idx=t.slice(0,eq).trim();
if(!/^\d+$/.test(idx)||+idx>255)return 'arg_rewrite 参数下标须为 0-255 整数：'+idx;
if(seen[idx])return 'arg_rewrite 参数 '+idx+' 重复改写';seen[idx]=1;
var e=validateValueSpec(t.slice(eq+1),'arg_rewrite 参数 '+idx);if(e)return e}
return ''}
function validateFieldSpec(spec){
var s=String(spec==null?'':spec);if(s.trim()==='')return '';
var seen={};
var items=s.split(';');
for(var i=0;i<items.length;i++){var t=items[i].trim();
if(!t)return 'field_set 有空条目（格式 couldReward=boolean:true）';
var eq=t.indexOf('=');if(eq<=0)return 'field_set 条目须形如 couldReward=boolean:true，收到：'+t.slice(0,40);
var name=t.slice(0,eq).trim();
if(!/^[A-Za-z_$][\w$]*$/.test(name))return 'field_set 字段名非法：'+name;
if(seen[name])return 'field_set 字段 '+name+' 重复置位';seen[name]=1;
var e=validateValueSpec(t.slice(eq+1),'field_set 字段 '+name);if(e)return e}
return ''}
function validatePluginCfg(args){
args=isObj(args)?args:{};
var action=String(args.action||'create');
if(['create','update','enable','disable','delete'].indexOf(action)<0)
return {error:'action 须为 create/update/enable/disable/delete'};
var type=args.type===undefined?'probe':String(args.type);
if(type!=='probe'&&type!=='method_log'&&type!=='method_hook'&&type!=='toast'&&type!=='ui_probe'&&type!=='recorder'&&type!=='ui_rule')
return {error:'type 须为 probe、method_log、method_hook、toast、ui_probe、recorder 或 ui_rule'};
/* text/returnSpec 保真：不 trim、不静默截断；超限明示拒绝。 */
var cfg={action:action,id:String(args.id||'').trim(),
name:String(args.name||'').trim(),
target:String(args.target||'').trim(),
type:type,cls:String(args.cls||'').trim(),
method:String(args.method||'').trim(),text:String(args.text==null?'':args.text),returnSpec:String(args.return_value!==undefined?args.return_value:(args.returnSpec==null?'':args.returnSpec)),logArgs:args.log_args===true||args.logArgs===true,signature:String(args.signature==null?'':args.signature).trim(),argSpec:String(args.arg_rewrite!==undefined?args.arg_rewrite:(args.argSpec==null?'':args.argSpec)),fieldSpec:String(args.field_set!==undefined?args.field_set:(args.fieldSpec==null?'':args.fieldSpec)),ruleSpec:String(args.rule_spec!==undefined?args.rule_spec:(args.ruleSpec==null?'':args.ruleSpec)),
enabled:args.enabled===undefined?undefined:args.enabled===true};
if(cfg.returnSpec.trim()==='')cfg.returnSpec='';
if(cfg.name.length>80)return {error:'name 超过 80 字，已拒绝未截断保存'};
if(cfg.text.length>100)return {error:'text 超过 100 字，已拒绝未截断保存'};
if(cfg.returnSpec.length>500)return {error:'return_value 超过 500 字，已拒绝未截断保存'};
if(cfg.argSpec.length>500)return {error:'arg_rewrite 超过 500 字，已拒绝未截断保存'};
if(cfg.fieldSpec.length>500)return {error:'field_set 超过 500 字，已拒绝未截断保存'};
if(cfg.ruleSpec.length>60000)return {error:'rule_spec 超过 60000 字，已拒绝未截断保存'};
if(cfg.target&&!/^[A-Za-z][\w]*(\.[A-Za-z][\w]*)+$/.test(cfg.target))
return {error:'target 不是合法包名：'+cfg.target};
if((action==='create'||action==='update')&&(type==='method_log'||type==='method_hook')&&(!cfg.cls||!cfg.method))
return {error:'方法插件必须填 cls（全限定类名）和 method（方法名）'};
if(cfg.returnSpec){var rerr2=validateReturnSpec(cfg.returnSpec);if(rerr2)return {error:rerr2}}
if(cfg.signature){var serr=validateSignature(cfg.signature);if(serr)return {error:serr}}
if(cfg.argSpec){var aerr2=validateArgSpec(cfg.argSpec);if(aerr2)return {error:aerr2}}
if(cfg.fieldSpec){var ferr2=validateFieldSpec(cfg.fieldSpec);if(ferr2)return {error:ferr2}}
if((cfg.argSpec||cfg.fieldSpec)&&type!=='method_hook'&&(action==='create'||args.type!==undefined))return {error:'arg_rewrite/field_set 只能用于 method_hook'};
if(type==='ui_rule'&&(action==='create')&&!cfg.ruleSpec.trim())return {error:'ui_rule 必须给 rule_spec（用 recorder_import 生成，或录制导入）'};
if(type==='recorder'&&action==='create'&&!cfg.target)return {error:'recorder 悬浮窗录制必须给 target 目标包名'};
if(cfg.cls&&!/^[A-Za-z_$][\w$]*(\.[A-Za-z_$][\w$]*)+$/.test(cfg.cls))
return {error:'cls 不是合法全限定类名：'+cfg.cls};
if(cfg.method&&!/^[A-Za-z_$][\w$]*$/.test(cfg.method))
return {error:'method 不是合法方法名：'+cfg.method};
if(action!=='create'&&!cfg.id&&!cfg.name)
return {error:action+' 必须给 id 或 name 定位已有插件（先 lsposed_plugin_list 查看）'};
return {cfg:cfg};
}
function lsposedAiList(){
var rc=lpReadConfig();
if(rc.missing)return 'ERROR: 桥不可用（无 lsposedPluginList），读不到插件配置，未假装为空';
if(rc.error)return rc.error;
var list=lpParse(rc.text);
lsposedPlugins=list;lsposedSaved=rc.saved;lsposedWarn=rc.warning||'';lsposedSync=rc.sync||null;lsposedRender();
if(!list.length)return '当前无插件配置。新建用 lsposed_plugin_save action=create，用户也可在插件中心新建。';
var st=pluginCenterStats(list,rc.saved);
var head='插件中心共 '+st.total+' 个插件（已打开 '+st.enabled+'，已关闭 '+st.disabled+'，'+st.groups+' 个目标分组），按目标包分组：';
if(st.defaultOnly)head+=rc.saved===false
?'\n⚠️ 仅有默认探针，Java 已确认未落盘、未生效，不要宣称探针已启用。'
:'\n⚠️ 仅有默认探针展示，可能未落盘、未生效（桥暂不能与已保存同名探针区分），不要宣称探针已启用。';
var body=pluginGroups(list).map(function(g){
var on=g.items.filter(function(x){return x.p.enabled}).length;
return '目标应用：'+(g.target||'所有作用域')+'（'+on+'/'+g.items.length+' 已打开）\n'+g.items.map(function(x){var p=x.p;
return '- '+(x.i+1)+'. '+lpName(p)+' id='+p.id+' '+(p.enabled?'[已打开]':'[已关闭]')+' 管理目标='+(p.target||'所有作用域')+
' type='+p.type+(p.type==='toast'?' text='+(p.text||'注入成功'):'')+(p.cls?' '+p.cls+'.'+p.method:'')+(p.returnSpec?' return_value='+p.returnSpec:'')+(p.argSpec?' arg_rewrite='+p.argSpec:'')+(p.fieldSpec?' field_set='+p.fieldSpec:'')+(p.type==='ui_rule'?' 规则:'+ruleSpecSummary(p.ruleSpec):'')}).join('\n')}).join('\n');
return head+(lpSyncLabel()?'\n'+lpSyncLabel():'')+(rc.warning?'\n⚠️ '+rc.warning:'')+'\n'+body+'\n用户可在插件中心用开关打开/关闭（整组开关作用于全组），改动重启目标应用后生效。';
}
function lsposedAiSave(args){
var v=validatePluginCfg(args);
if(v.error)return 'ERROR: '+v.error;
var cfg=v.cfg;
if(!B||!B.lsposedPluginSave||(!B.lsposedPluginList&&!B.lsposedPluginListEx))
return 'ERROR: 桥不可用（无 lsposedPluginList/lsposedPluginSave），插件配置未保存';
var rc=lpReadConfig();
if(rc.missing||rc.error)return 'ERROR: 读取现有插件配置失败，已中止未写回：'+(rc.error||'桥不可用');
var list=lpParse(rc.text);
var byId=cfg.id?list.filter(function(p){return p.id===cfg.id}):[];
var byName=cfg.name?list.filter(function(p){return p.name===cfg.name}):[];
if(cfg.action!=='create'&&!cfg.id&&byName.length>1)
return 'ERROR: 有 '+byName.length+' 个同名插件「'+cfg.name+'」，按名定位歧义，请先 lsposed_plugin_list 后用 id 操作';
if(byId.length&&byName.length&&byId[0]!==byName[0])
return 'ERROR: id 与 name 指向不同插件，已拒绝未写回（先 lsposed_plugin_list 核对）';
var idx=-1;
list.forEach(function(p,i){
if(cfg.id&&p.id===cfg.id)idx=i;
else if(!cfg.id&&cfg.name&&p.name===cfg.name)idx=i});
var verb='',note='';
if(cfg.action==='create'){
if(idx>=0)return 'ERROR: 已有同 id/name 插件（id='+list[idx].id+'），改用 action=update';
if(lpIsDefaultOnly(list)&&rc.saved!==true){list=[];
note=rc.saved===false
?'默认探针未落盘（Java saved=false 已确认），已不带入保存（防全作用域探针被动启用）。'
:'默认探针未落盘，已不带入保存（防全作用域探针被动启用）。'}
var p={id:cfg.id||('p'+Date.now().toString(36)),
enabled:cfg.enabled===undefined?true:cfg.enabled,
target:cfg.target,type:cfg.type,
name:cfg.name||(cfg.type==='probe'?'BRIDGE_OK 探针':cfg.type==='toast'?'屏幕提示':cfg.type==='ui_probe'?'运行时探针':cfg.type==='recorder'?'悬浮窗录制':cfg.type==='ui_rule'?'录制规则':'方法日志'),
cls:cfg.cls,method:cfg.method,text:cfg.type==='toast'?(cfg.text||'注入成功'):cfg.text,returnSpec:cfg.returnSpec,logArgs:cfg.logArgs,signature:cfg.signature,argSpec:cfg.argSpec,fieldSpec:cfg.fieldSpec,ruleSpec:cfg.ruleSpec};
list.push(p);verb='已新建插件 id='+p.id+'「'+p.name+'」';
}else{
if(idx<0)return 'ERROR: 找不到插件（id/name 不匹配），先 lsposed_plugin_list 查看';
if(cfg.action==='delete'){verb='已删除插件「'+(list[idx].name||list[idx].id)+'」';
list.splice(idx,1);}
else if(cfg.action==='enable'||cfg.action==='disable'){
list[idx].enabled=cfg.action==='enable';
verb='已'+(cfg.action==='enable'?'启用':'禁用')+'插件「'+(list[idx].name||list[idx].id)+'」';
}else{
var o=list[idx];
if(cfg.name)o.name=cfg.name;
if(args.target!==undefined)o.target=cfg.target;
if(args.type!==undefined)o.type=cfg.type;
if(args.cls!==undefined)o.cls=cfg.cls;
if(args.method!==undefined)o.method=cfg.method;
if(args.text!==undefined)o.text=cfg.text;
if(args.return_value!==undefined||args.returnSpec!==undefined)o.returnSpec=cfg.returnSpec;
if(args.log_args!==undefined||args.logArgs!==undefined)o.logArgs=cfg.logArgs;
if(args.signature!==undefined)o.signature=cfg.signature;
if(args.arg_rewrite!==undefined||args.argSpec!==undefined)o.argSpec=cfg.argSpec;
if(args.field_set!==undefined||args.fieldSpec!==undefined)o.fieldSpec=cfg.fieldSpec;
if(args.rule_spec!==undefined||args.ruleSpec!==undefined)o.ruleSpec=cfg.ruleSpec;
if(o.type==='toast'&&!o.text)o.text='注入成功';
if(cfg.enabled!==undefined)o.enabled=cfg.enabled;
if((o.type==='method_log'||o.type==='method_hook')&&(!o.cls||!o.method))
return 'ERROR: 更新后方法插件缺 cls/method，已中止未写回';
verb='已更新插件 id='+o.id+'「'+o.name+'」';
}
}
var sr;
try{sr=String(B.lsposedPluginSave(lpSerialize(list)))}
catch(e){return 'ERROR: 插件配置保存失败：'+((e&&e.message)||e)}
var verdict=lpSaveVerdict(sr);
if(verdict.ok||verdict.partial){lsposedSaved=true; /* 文件已落盘 */
lsposedPlugins=list;lsposedSync=null; /* 旧同步标签过期，宁可不显示也不假报 */
lsposedWarn=verdict.partial?verdict.msg:'';lsposedRender()} /* 同步刷新插件中心 */
else lsposedList(); /* 保存失败：按文件真值刷新，不留假开关状态 */
if(verdict.partial)
return '[状态: partial] '+verb+'，但 '+verdict.msg+' 不得宣称插件已生效。';
if(!verdict.ok)return 'ERROR: 插件配置保存失败：'+sr.slice(0,300);
return '[状态: unverified] '+verb+'，配置已保存。'+note+
'尚未验证注入：请用户确认 LSPosed 已启用工坊并勾选目标作用域，强停重启目标应用后用 lsposed_probe_log 看带时间的新 BRIDGE_OK 日志确认（toast 插件还应看到屏幕提示）。';
}


/* ---- 悬浮窗录制导入（v5.1.0）：logcat 分片拼装+CRC 校验，
   生成走 Java 桥 recorderGenerate（RecordEngine 单一逻辑），
   默认影子试跑，低置信步禁用，宁可停下不乱点。 ---- */
function crc32HexJs(text){
var table=crc32HexJs._t;
if(!table){table=[];for(var n=0;n<256;n++){var c=n;for(var k=0;k<8;k++)c=c&1?0xEDB88320^(c>>>1):c>>>1;table[n]=c>>>0}crc32HexJs._t=table}
var bytes=unescape(encodeURIComponent(String(text==null?'':text)));
var crc=0xFFFFFFFF;
for(var i=0;i<bytes.length;i++)crc=table[(crc^bytes.charCodeAt(i))&0xFF]^(crc>>>8);
return ('0000000'+((crc^0xFFFFFFFF)>>>0).toString(16)).slice(-8)}
function b64DecodeUtf8(b64){
var str=String(b64||'').replace(/\s/g,''),bin='';
if(typeof atob==='function')bin=atob(str);
else{var chars='ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/',buf=0,bits=0;
for(var i=0;i<str.length;i++){var c=str[i];if(c==='=')break;
var v=chars.indexOf(c);if(v<0)throw new Error('base64 非法字符');
buf=(buf<<6)|v;bits+=6;
if(bits>=8){bits-=8;bin+=String.fromCharCode((buf>>bits)&0xFF)}}}
try{return decodeURIComponent(escape(bin))}catch(e){return bin}}
/* 解析 RECORDER_EXPORT 分片：取最新 session，拼齐验 CRC。
   返回 {text,session} 或 {error}（不齐/校验坏明示拒绝不生成）。 */
function parseRecorderExport(logText){
var sessions={},order=[];
String(logText||'').split('\n').forEach(function(line){
var m=line.match(/RECORDER_EXPORT\s+(\S+)\s+(\d+)\/(\d+)\s+([0-9a-fA-F]{8})\s+([A-Za-z0-9+/=]+)/);
if(!m)return;
var sid=m[1];
if(!sessions[sid]){sessions[sid]={total:+m[3],crc:m[4].toLowerCase(),parts:{}};order.push(sid)}
sessions[sid].parts[+m[2]]=m[5]});
if(!order.length)return {error:'日志里没有 RECORDER_EXPORT 录制导出：先在目标应用悬浮窗点开始录制、操作、点结束，再回来导入（日志可能已被冲掉，重新录一次）'};
var sid=order[order.length-1],s=sessions[sid],b64='';
for(var i=1;i<=s.total;i++){
if(!s.parts[i])return {error:'录制导出分片不齐（缺第 '+i+'/'+s.total+' 片，session='+sid+'），未生成；重新录制或立刻导入，别让日志被冲掉'};
b64+=s.parts[i]}
var text;
try{text=b64DecodeUtf8(b64)}catch(e){return {error:'录制导出解码失败，未生成：'+((e&&e.message)||e)}}
if(crc32HexJs(text)!==s.crc)return {error:'录制导出校验和不符（期望 '+s.crc+'），数据已损坏，未生成；重新录制'};
return {text:text,session:sid}}
/* 规则规格摘要（纯函数）：步数/影子/低置信，供列表与 AI 回显 */
function ruleSpecSummary(spec){
var t=String(spec||'');if(!t.trim())return '（无规则规格）';
var steps=t.split('\n').filter(function(l){return l.indexOf('step\t')===0});
var shadow=/shadow=1/.test(t.split('\n')[0]||'');
var low=0,disabled=0;
steps.forEach(function(l){var f=l.split('\t');if((+f[5]||0)<45)low++;if(f[6]!=='1')disabled++});
return steps.length+' 步，'+(shadow?'影子试跑（只描边）':'正式执行')+'，低置信 '+low+' 步，禁用 '+disabled+' 步'}
function recorderGenerateViaBridge(eventsText){
if(!B||!B.recorderGenerate)return {error:'桥不可用（无 recorderGenerate），未生成'};
var r;try{r=String(B.recorderGenerate(eventsText))}catch(e){return {error:'生成失败：'+((e&&e.message)||e)}}
if(r.indexOf('ERROR')===0)return {error:r};
try{var o=JSON.parse(r);if(o&&o.ruleSpec)return o}catch(e){}
return {error:'recorderGenerate 返回结构不合法，未生成'}}
/* 导入核心：logText -> 生成预览；save=true 时建 ui_rule 插件（默认影子）。 */
function recorderImportFromLog(logText,save,name){
var parsed=parseRecorderExport(logText);
if(parsed.error)return {error:parsed.error};
var gen=recorderGenerateViaBridge(parsed.text);
if(gen.error)return gen;
var head='录制导入（session='+parsed.session+'，目标 '+(gen.pkg||'未知')+'，事件 '+gen.events+' 条）：'+gen.summary;
var detail=(gen.steps||[]).map(function(st){
return '- 步'+st.idx+' '+st.action+(st.dynamic?'（动态扫描）':'')+' 选择器='+(st.selector||'(坐标)')+' 分='+st.score+' 置信='+st.confidence+(st.enabled?'':' [已禁用，须确认]')+(st.uniqueUnknown?' [唯一性未确认：扫描截断]':'')+' 成功判据：'+st.success}).join('\n');
if(!save)return {text:head+'\n'+detail+'\n（预览未保存；确认后用 action=generate 生成 ui_rule 插件，默认影子试跑只描边）',gen:gen};
var saveRes=lsposedAiSave({action:'create',type:'ui_rule',
name:name||('录制规则 '+(gen.pkg||'')),target:gen.pkg||'',rule_spec:gen.ruleSpec});
if(saveRes.indexOf('ERROR')===0)return {error:saveRes};
return {text:head+'\n'+detail+'\n'+saveRes+'\n默认影子试跑：重启目标后只描边+RECORDER_SHADOW 日志，确认命中正确再到插件中心编辑 rule_spec 把 shadow=1 改 shadow=0 正式执行；低置信步已禁用。',gen:gen}}
function recorderImportUi(){
var el=$('recorderResult');if(el)el.textContent='读取录制日志中…';
return guardOnce('recorderImport',function(){
return bridgeCall('runShellTimeout',['logcat -d -t 8000 | grep -E "RECORDER_EXPORT|RECORDER_DONE"',true,30]).then(function(r){
var raw=String(r==null?'':r);
if(raw.indexOf('ERROR')===0){if(el)el.textContent='读日志失败：'+raw.slice(0,300);return}
var res=recorderImportFromLog(raw,true,'');
if(el)el.textContent=res.error?res.error:res.text;
toast(res.error?res.error.slice(0,200):'已生成录制规则插件（影子试跑），重启目标确认描边');
lsposedList();
})},'导入录制')}
function recorderPrefill(){var el=$('recPkg');if(el&&!el.value.trim()&&knownPkg())el.value=knownPkg()}
function openRecorder(){switchPage('recorder');recorderPrefill()}
/* 录制页强停重启（P1-4）：只认录制页手填 recPkg，不回退插件中心
   lpPkg 旧值/已选应用，避免重启错包；结果写回录制页。 */
function recorderRestartUi(){
var pkg=($('recPkg')&&$('recPkg').value.trim())||'';
if(!pkg){toast('先在录制页填目标包名');return}
return lsposedRestartTarget(pkg,'recorderResult')}
/* ---- 抓包定位屏蔽 v5.3.3（文件工具查询+令牌可选+资料包临时下载，口径绑构建变体）---- */
var capState={imp:null,host:'',cand:null,locate:null,plan:null,recordId:''};
function openCapture(){switchPage('capture');capturePrefill();capModeNote();captureRecordsUi();captureServerLoad();captureBundleListUi();captureBundleTemplateLoad()}
function capturePrefill(){var el=$('capPkg');if(el&&!el.value.trim()&&knownPkg())el.value=knownPkg()}
function capLockedMode(){return (typeof isPersonalBuild==='function'&&isPersonalBuild())?'personal':'public'}
function capModeNote(){var el=$('capModeNote');if(!el)return;var m=capLockedMode();
el.textContent=m==='public'?'当前口径：公开版脱敏（构建变体锁定，无个人版选项）——抓包存 captures/ 脱敏文件（无请求头值/正文/query，路径模板化），对话只带摘要，AI 用 capture_stats/search/get 查脱敏字段。':'当前口径：个人版完整数据不脱敏（盲注入标记锁定）——抓包原文存 captures/ 文件，对话只带摘要（≤约2000字），AI 用 capture_stats/search/get 按需查完整字段，不再整包拼进对话。'}
function capParse(r,label){var s=String(r==null?'':r);if(s.indexOf('ERROR')===0){toast(s.slice(0,220));return null}
try{return JSON.parse(s)}catch(e){toast((label||'解析')+'失败：'+s.slice(0,160));return null}}
function captureImportUi(){var text=$('capText').value.trim();if(!text){toast('先粘贴抓包 JSON/HAR，或按路径导入');return}
captureDoImport(text)}
function captureImportFromPath(){var p=$('capPath').value.trim();if(!p){toast('填抓包文件路径');return}
var out=$('capImportOut');if(out)out.textContent='读取文件中…';
readWholeText(p,CAPTURE_IMPORT_MAX_BYTES).then(function(s){
/* 大文件不回填输入框：只在内存里交给导入，避免文本框排版卡顿 */
$('capText').value=s.length<=200000?s:'';return captureDoImport(s)},
function(e){var m='ERROR: '+((e&&e.message)||e);if(out)out.textContent=m;toast(m.slice(0,220))})}
/* readFile 的桥返回超过 200KB 会被按条目删减（JSON 仍合法但已缺条目），
 * 需要完整内容的地方一律分段读取并逐段核对 offset/total。 */
var CAPTURE_IMPORT_MAX_BYTES=32*1024*1024;
function readWholeText(path,maxBytes){
  var parts=[],off=0,total;
  function step(){return bridgeCall('readFileRange',[path,off,65536]).then(function(r){
    r=String(r);if(r.indexOf('ERROR')===0)throw new Error(r.replace(/^ERROR:\s*/,''));
    var d=JSON.parse(r),bad=validRange(d,off,total);if(bad)throw new Error(bad);
    total=+d.total;
    if(total>maxBytes)throw new Error('文件过大（'+fmtSize(total)+'，上限 '+fmtSize(maxBytes)+'），未读取');
    parts.push(d.content);off=+d.next;
    return d.truncated?step():parts.join('')})}
  return step();
}
function bridgeTextTruncated(s){return s.indexOf('已截断至 204800 字防 WebView OOM')>=0||
  s.indexOf('"_truncatedForWebView":true')>=0}
function renderCapCurrentFile(f){
var el=$('capCurrentFile');if(!el)return;
if(!f||!f.name){el.textContent='当前抓包文件：无（先导入或从服务器拉取；摘要与 AI 工具将指向同一文件）';return}
el.textContent='当前抓包文件：'+(f.path||('captures/'+f.name))+' · '+(f.entryCount||0)+' 条 · 包名 '+(f.targetPackage||'(未定)')
+' · 导入 '+(f.importedAt||'-')+' · 来源 '+(f.source||'-')+' · sha256 '+String(f.sha256||'').slice(0,16)+'…'
+'（对话摘要与 capture_stats/search/get 同指这一份；多次导入以最新为准，旧文件并存）'}
function capApplyImport(o,out,extraLines){
capState.imp=o;capState.host='';capState.cand=null;capState.locate=null;capState.plan=null;capState.recordId='';
if(o.targetPackage)$('capPkg').value=o.targetPackage;if(o.targetVersion)$('capVer').value=o.targetVersion;
var lines=(extraLines||[]).concat(['导入成功：'+o.format+(o.schemaVersion?' schema v'+o.schemaVersion:'')+'，来源 '+(o.source||'-')+'，抓取时间 '+(o.capturedAt||'-'),
'目标 '+(o.targetPackage||'(未定)')+' '+(o.targetVersion||'')+'，条目 '+o.entryCount+'，候选域名 '+(o.candidates||[]).length,
'口径 '+(o.mode==='public'?'公开版脱敏文件（锁定）':'个人版完整原文文件（锁定）')+'，敏感标记 '+(o.sensitive?'是':'否')+'，entries sha256 '+String(o.entriesSha256||'').slice(0,16)+'…'+(o.hashVerified?'（已校验一致）':'（未校验）')]);
(o.warnings||[]).forEach(function(w){lines.push('⚠ '+w)});
if(o.aiSummary)lines.push('','【AI 摘要 '+(o.summaryChars||o.aiSummary.length)+' 字，送 AI 时只带这份摘要+文件引用】',o.aiSummary);
else lines.push('⚠ 后端未返回 AI 摘要，已明示失败：不会把整包样本拼进对话，请重新导入');
renderCapCurrentFile(o.file);
if(out)out.textContent=lines.join('\n');renderCapCandidates();toast('已聚合 '+(o.candidates||[]).length+' 个候选域名，抓包已存文件')}
function captureDoImport(text){var out=$('capImportOut');if(out)out.textContent='导入聚合中…';
return guardOnce('captureImport',function(){
return bridgeCall('captureImport',[text,'',$('capPkg').value.trim(),$('capVer').value.trim()]).then(function(r){
var o=capParse(r,'导入');if(!o){if(out)out.textContent=String(r).slice(0,600);return}
capApplyImport(o,out)})},'导入抓包')}
/* ---- 从服务器拉取抓包（中转站通道，令牌可选只存本机）---- */
function capServerStatus(o){var el=$('capServerStatus');if(!el||!o)return;
$('capServerUrl').value=o.baseUrl||'';
el.textContent='服务器 '+(o.baseUrl||'未设置（无默认地址，拉取前必填）')+'，令牌'+(o.hasToken?'已保存（拉取带 X-Capture-Token 请求头；输入框留空保存不改）':'未设置（可选，空令牌直接拉取不报错；填了带 X-Capture-Token 请求头）')}
function captureServerLoad(){bridgeCall('captureServerGet',[]).then(function(r){
var o=capParse(r,'服务器设置');if(o)capServerStatus(o)})}
function captureServerSaveUi(){var url=$('capServerUrl').value.trim(),tok=$('capServerToken').value.trim();
return guardOnce('captureServerSave',function(){
return bridgeCall('captureServerSave',[url,tok,false]).then(function(r){
var o=capParse(r,'保存服务器设置');if(!o){$('capServerStatus').textContent=String(r).slice(0,400);return}
$('capServerToken').value='';capServerStatus(o);toast(o.note||'服务器设置已保存')})},'保存服务器设置')}
function captureServerClearUi(){if(!confirm('清除本机保存的服务器令牌？之后空令牌直接拉取（令牌可选）。'))return;
return guardOnce('captureServerSave',function(){
return bridgeCall('captureServerSave',[$('capServerUrl').value.trim(),'',true]).then(function(r){
var o=capParse(r,'清除令牌');if(!o){$('capServerStatus').textContent=String(r).slice(0,400);return}
$('capServerToken').value='';capServerStatus(o);toast('令牌已清除')})},'清除令牌')}
function capturePullByIdUi(){var id=$('capPullId').value.trim();
if(!id){toast('填条目 ID，或点「从服务器拉取最新抓包」');return}capturePullUi(id)}
function capturePullUi(id){var out=$('capPullOut');
var wrap=$('capPullConfirmWrap');if(wrap)wrap.style.display='none';
if(out)out.textContent=id?('按 ID '+id+' 拉取中（列条目→下载→校验 sha256→预览，未导入）…'):'拉取最新抓包中（列条目→按标记过滤取最新→下载→校验 sha256→预览，未导入）…';
return guardOnce('capturePull',function(){
return bridgeCall('capturePull',[id||'','',$('capPkg').value.trim(),$('capVer').value.trim()]).then(function(r){
var o=capParse(r,'服务器拉取');if(!o){if(out)out.textContent=String(r).slice(0,800);return}
var pv=o.preview||{};
var lines=['拉取预览（尚未导入，确认后才进分析）：',
'条目 ID：'+(pv.itemId||'-')+' '+(pv.itemName||'')+'（'+(pv.byId?'按 ID':'标记过滤最新')+'）',
'作者（条目 author）：'+(pv.author||'(空)'),
'包名（抓包 schema）：'+(pv.schemaPackage||'(schema 无包名)')+'，将按 '+(pv.effectivePackage||'(未定)')+' 导入',
'条数：'+(pv.entryCount>=0?pv.entryCount+' 条':'未知')+'，大小：'+(pv.itemSize>=0?pv.itemSize+' 字节':'未知')+'，时间：'+(pv.itemTime||'-'),
'下载 sha256 与条目校验：'+(pv.sha256Verified?'一致 ✓':'未校验')];
(pv.warnings||[]).forEach(function(w){lines.push('⚠ '+w)});
lines.push('核对无误点「确认导入分析」，不对点「取消不导入」。');
if(out)out.textContent=lines.join('\n');
if(wrap)wrap.style.display=''})},'服务器拉取抓包预览')}
function capturePullConfirmUi(ok){var out=$('capPullOut');var wrap=$('capPullConfirmWrap');
return guardOnce('capturePullConfirm',function(){
return bridgeCall('capturePullConfirm',[!!ok]).then(function(r){
if(wrap)wrap.style.display='none';
var o=capParse(r,ok?'确认导入':'取消拉取');if(!o){if(out)out.textContent=String(r).slice(0,800);return}
if(o.cancelled){if(out)out.textContent='已取消，条目 '+(o.itemId||'')+' 未导入。';toast('已取消，未导入');return}
var p=o.pull||{};var head=['拉取导入成功：条目 '+(p.itemId||'-')+' '+(p.itemName||'')+'，作者 '+(p.author||'(空)')+'（'+(p.byId?'按 ID':'标记过滤最新')+'，时间 '+(p.itemTime||'-')+'，'+(p.itemSize>=0?p.itemSize+' 字节':'大小未知')+'）',
'下载 sha256 与条目校验：'+(p.sha256Verified?'一致 ✓':'未校验')+(p.captureMarked?'':' ⚠该条目不带抓包标记（按 ID 兜底拉取）')];
capApplyImport(o,$('capImportOut'),head);
if(out)out.textContent=head.join('\n')+'\n已进下方候选域名，选域名定位/屏蔽。'})},ok?'确认导入抓包':'取消拉取')}
function renderCapCandidates(){var el=$('capCandidates');if(!el)return;var list=(capState.imp&&capState.imp.candidates)||[];
renderIncremental(el,list,function(c){var i=list.indexOf(c),row=document.createElement('div');row.className='item';var badge='<span class="dot dot-'+(['ad','stats','main'].indexOf(c.category)>=0?c.category:'none')+'"></span>';
row.innerHTML='<b>'+badge+' '+esc(c.host)+'</b> · '+esc(c.categoryLabel)+' · 请求 '+c.count+' 次（'+c.entryCount+' 条）'
+(c.blockCandidate?'':' · <b>默认不进屏蔽候选</b>')+(c.sharedCdn?' · ⚠共用CDN':'')
+'<br>方法 '+esc((c.methods||[]).join(','))+' 状态 '+esc((c.statuses||[]).join(','))+' 路径 '+esc((c.pathTemplates||[]).slice(0,6).join('、'))
+'<br>'+esc((c.reasons||[]).join('；'))
+'<br><button class="ghost" onclick="capSelect('+i+')">选它定位/屏蔽</button>';
return row},list.length?'':stateHtml('empty','无候选（先导入）'))}
function capSelect(i){var c=((capState.imp||{}).candidates||[])[i];if(!c)return;
capState.host=c.host;capState.cand=c;capState.locate=null;capState.plan=null;capState.recordId='';
var el=$('capSelected');if(el)el.textContent='已选 '+c.host+'（'+c.categoryLabel+'，请求 '+c.count+' 次）'
+(c.category==='main'?' ⚠主业务：人工确认确需屏蔽再执行，误拦会坏主功能':'')
+'。定位需先打开目标 APK 工作区（当前工作区 '+(wsPath||'未打开')+'）。影响面：'+((c.impact||[]).join('；'));
$('capLocateOut').textContent='';$('capPlanOut').textContent='';$('capExecOut').textContent=''}
function captureLocateUi(){if(!capState.host){toast('先在候选列表选域名');return}
var out=$('capLocateOut');out.textContent='定位中（重型锁串行，大包可能慢）…';
var paths=(capState.cand&&capState.cand.pathTemplates)||[];
return guardOnce('captureLocate',function(){
return bridgeCall('captureLocate',[wsPath||'',capState.host,JSON.stringify(paths),$('capPkg').value.trim()]).then(function(r){
var o=capParse(r,'定位');if(!o){out.textContent=String(r).slice(0,800);return}
capState.locate=o;var lines=['置信度：'+o.confidenceLabel+'（'+o.confidence+'） 域名 '+o.host+' 字符串命中 '+o.stringHitsTotal+' 落方法数 '+o.distinctMethods+(o.truncated?'（已封顶截断）':'')];
(o.evidence||[]).slice(0,30).forEach(function(e){lines.push('· ['+e.type+'/'+e.confidence+'] '+e.matched+' @ '+e.location+' | 唯一='+(e.unique?'是':'否')+' | 归属：'+e.attribution)});
if(o.dexkitSummary)lines.push(o.dexkitSummary);
if(o.jadxSummary)lines.push(o.jadxSummary);
(o.notes||[]).forEach(function(n){lines.push('注：'+n)});lines.push(o.repackNote||'');
out.textContent=lines.join('\n');renderCapMethodOptions(o);capturePlanUi()})},'定位')}
function renderCapMethodOptions(o){var sel=$('capMethodSel');if(!sel)return;var opts=(o&&o.methodOptions)||[];
/* 非唯一/截断未确认唯一时默认不选（占位项），不替用户默认选
 * 第一个冒充已选定；唯一且未截断才预选。 */
var needPick=opts.length>1||(o&&o.truncated);
sel.innerHTML=opts.length?((needPick?'<option value="">（非唯一/截断未确认唯一：请选择要生成插件的方法）</option>':'')+opts.map(function(m,i){return '<option value="'+i+'">'+esc(m.cls)+'->'+esc(m.method)+esc(m.signature)+' ['+esc(m.confidence)+(m.unique?'/唯一':'/非唯一')+']</option>'}).join('')):'<option value="">（定位未落方法，无可选项）</option>';
var wrap=$('capMethodWrap');if(wrap)wrap.style.display=opts.length?'':'none';
var cw=$('capConfirmWrap');if(cw)cw.style.display=(o&&(o.confidence==='medium'||o.distinctMethods>1||o.truncated))?'':'none'}
function capSelectedMethod(){var sel=$('capMethodSel');var opts=(capState.locate&&capState.locate.methodOptions)||[];
if(!sel||sel.value===''||!opts[+sel.value])return null;return opts[+sel.value]}
function capturePlanUi(){if(!capState.host){toast('先选域名');return Promise.resolve()}
var selM=capSelectedMethod();
var payload={host:capState.host,targetPackage:$('capPkg').value.trim(),targetVersion:$('capVer').value.trim(),
categoryLabel:capState.cand?capState.cand.categoryLabel:'',
selectedCls:selM?selM.cls:'',selectedMethod:selM?selM.method:'',selectedSignature:selM?selM.signature:'',
confirmed:!!($('capConfirmMedium')&&$('capConfirmMedium').checked)};
return bridgeCall('capturePlan',[JSON.stringify(payload)]).then(function(r){
var o=capParse(r,'方案');var out=$('capPlanOut');if(!o){out.textContent=String(r).slice(0,600);return}
capState.plan=o;var sh=o.shadow||{};
out.textContent=[o.priorityNote,o.pluginGateWarning||'','','【域名规则预览】',o.domainRule,'【插件方案预览】',o.pluginPreview,
o.pluginNote||'','【影子计数】将拦 '+sh.shadowHits+' 次（'+sh.shadowEntries+' 条），子域未拦 '+sh.subdomainHitsNotBlocked+' 次；'+(sh.note||''),
'【影响面】'+(((capState.cand||{}).impact)||[]).join('；'),'',o.repackNote].join('\n')})}
function captureExecUi(kind){if(!capState.host){toast('先选域名');return}
if(!capState.plan){toast('先生成方案预览');return}
if(kind==='plugin'&&!capState.plan.plugin){toast(capState.plan.pluginGateWarning||'无插件方案：定位未落具体方法，先用域名规则');return}
if(kind!=='shadow'&&!confirm('确认执行'+(kind==='domain'?'域名规则（写文件，须导入广告拦截助手才真拦）':'插件方案（写入配置，默认禁用，手动启用）')+'？\n域名 '+capState.host))return;
var selM2=capSelectedMethod();
var payload={plan:kind,recordId:capState.recordId,host:capState.host,
targetPackage:$('capPkg').value.trim(),targetVersion:$('capVer').value.trim(),
selectedCls:selM2?selM2.cls:'',selectedMethod:selM2?selM2.method:'',selectedSignature:selM2?selM2.signature:'',
confirmed:!!($('capConfirmMedium')&&$('capConfirmMedium').checked),
plugin:capState.plan.plugin};
return guardOnce('captureExec',function(){
return bridgeCall('captureExecute',[JSON.stringify(payload)]).then(function(r){
var o=capParse(r,'执行');var out=$('capExecOut');
if(!o){out.textContent=String(r).slice(0,800);return}
capState.recordId=o.record?o.record.id:capState.recordId;
out.textContent=o.note;toast(o.note.slice(0,200));captureRecordsUi()})},'执行屏蔽')}
function captureCopyRule(){if(!capState.plan||!capState.plan.domainRule){toast('先生成方案预览');return}
if(navigator.clipboard)navigator.clipboard.writeText(capState.plan.domainRule).then(function(){toast('域名规则已复制，粘到广告拦截助手导入')});
else toast('剪贴板不可用，长按方案预览复制')}
function captureAiReview(){if(!capState.imp){toast('先导入抓包再 AI 复核');return}
var summary=capState.imp.aiSummary;
if(!summary||summary.length>2200){toast('AI 摘要缺失/异常（'+(summary?summary.length+' 字':'无')+'），已明示失败：不回退整包拼文字，请重新导入');return}
var pub=capState.imp.mode==='public';
var prompt=['你是抓包广告判定复核员。目标包名 '+(capState.imp.targetPackage||'-')+' 版本 '+(capState.imp.targetVersion||'-')+'。',
'下面是抓包摘要（完整抓包在文件里，不在对话里）。请逐条复核候选域名标「广告/统计/主业务/不确定」+理由，主业务默认不屏蔽，防共用CDN误拦。不要直接执行任何屏蔽。',
'需要看具体请求时用 capture_stats / capture_search / capture_get 查询当前抓包文件（先 search 拿 id 再 get），不要凭摘要猜样本内容。',
'口径：'+(pub?'公开版脱敏（工具返回脱敏字段）':'个人版完整数据不脱敏（工具返回完整字段）'),'',
summary].join('\n');
switchPage('chat');sendChat(prompt);toast('已送摘要（'+summary.length+' 字）到工坊 AI 通道复核，AI 可用抓包工具查文件')}
function captureRecordsUi(){var el=$('capRecords');if(!el)return;
bridgeCall('captureRecords',[]).then(function(r){var o=capParse(r,'记录');if(!o){el.textContent=String(r).slice(0,400);return}
if(o.currentFileError)toast(o.currentFileError);
renderCapCurrentFile(o.currentFile||(o.lastImport&&o.lastImport.file)||null);
var list=o.records||[];if(!list.length){el.textContent='暂无屏蔽记录';return}
var label={shadow:'影子（未真拦）',written:'已写入',revoked:'已撤销'};
el.innerHTML=list.slice().reverse().map(function(rec){
return '<div class="item">'
+'<b>'+esc(rec.host)+'</b> · '+esc(rec.plan)+' · '+esc(label[rec.status]||rec.status)
+'<br>'+esc(rec.targetPackage||'-')+' '+esc(rec.targetVersion||'')+' · '+esc(rec.category||'')+' · 置信 '+esc(rec.confidence||'-')+' · 影子命中 '+rec.shadowHits
+'<br>定位 '+esc(rec.location||'-')+' · '+esc(rec.createdAt||'')+(rec.sensitive?' · 敏感':'')+' · '+esc(rec.mode||'')
+(rec.staleNote?'<br>⚠ '+esc(rec.staleNote):'')
+(rec.status!=='revoked'?'<br><button class="ghost" onclick="captureRevokeUi(\''+encodeURIComponent(rec.id).replace(/'/g,'%27')+'\')">一键撤销/回滚</button>':'')
+'</div>'}).join('')})}
function captureRevokeUi(id){try{id=decodeURIComponent(id)}catch(e){}if(!confirm('撤销这条屏蔽？域名规则删文件（已导入助手的还须在助手删），插件删配置。'))return;
bridgeCall('captureRevoke',[id]).then(function(r){toast(String(r).slice(0,240));captureRecordsUi()})}

/* ---- 资料包临时下载分析 v5.3.3（本地优先，链接可选增强）---- */
var capBundleState={conversationText:''};
function captureBundleTemplateLoad(){bridgeCall('captureBundleTemplateGet',[]).then(function(r){
var o=capParse(r,'提示词模板');if(o&&$('capBundleTemplate'))$('capBundleTemplate').value=o.template||''})}
function captureBundleTemplateSaveUi(reset){
if(!reset&&!confirm('保存提示词模板到本机设置？缺 {url}/{sha256} 占位会被拒绝。'))return;
return guardOnce('captureBundleTemplateSave',function(){
return bridgeCall('captureBundleTemplateSave',[reset?'':$('capBundleTemplate').value,!!reset]).then(function(r){
var o=capParse(r,'保存模板');if(!o){toast(String(r).slice(0,240));return}
$('capBundleTemplate').value=o.template||'';toast(reset?'已恢复默认模板':'模板已保存到本机')})},'保存提示词模板')}
function captureBundleCreateUi(){var out=$('capBundleOut');
if(out)out.textContent='打包上传中（白名单打包→上传→回下载核 sha256，一致才生成链接）…';
return guardOnce('captureBundleCreate',function(){
return bridgeCall('captureBundleCreate',[$('capBundleType').value,$('capBundleTask').value.trim(),$('capBundleNotes').value.trim()]).then(function(r){
var o=capParse(r,'资料包');if(!o){if(out)out.textContent=String(r).slice(0,1000);return}
capBundleState.conversationText=o.conversationText||'';
var lines=['资料包已上传并回下载核一致 ✓ 条目 '+o.itemId+'（第 '+o.attempts+' 次尝试）',
'下载地址：'+o.downloadUrl,'sha256：'+o.sha256,'大小：'+o.size+' 字节 · '+o.fileName+'（本地 '+o.localPath+'）',
'口径：'+(o.mode==='public'?'公开版脱敏（构建锁定）':'个人版完整不脱敏')+' · 任务 '+o.taskType+' · 包名 '+(o.targetPackage||'(未定)'),
'过期：'+o.expiresAt+'（24 小时，到期工坊标记提示手动删）',o.note||''];
(o.warnings||[]).forEach(function(w){lines.push('⚠ '+w)});
lines.push('','【对话发送文本 '+(o.conversationChars||0)+' 字（≤2000，复制发给 Agent）】',o.conversationText||'');
if(out)out.textContent=lines.join('\n');captureBundleListUi();
toast('临时链接已生成，对话文本 '+(o.conversationChars||0)+' 字')})},'生成资料包')}
function captureBundleSendUi(){var t=capBundleState.conversationText;
if(!t){toast('先打包上传生成链接');return}
var wasBusy=chatBusy()||stopGateBlocked||unpackInFlight>0||manualBusy>0||termBusyNow()||(queueHold&&chatQueue.length>0);
switchPage('chat');
if(sendChat(t))toast(wasBusy?'对话文本已排队（当前任务忙，FIFO 完成后自动发送）':'已发对话文本（链接+提示词+摘要≤2000字），Agent 自己下载分析');
else toast('未发送（AI 未配置或队列满），对话文本保留可复制')}
function captureBundleCopyUi(){var t=capBundleState.conversationText;
if(!t){toast('先打包上传生成链接');return}
if(navigator.clipboard)navigator.clipboard.writeText(t).then(function(){toast('对话文本已复制（'+t.length+' 字）')}).catch(function(){toast('剪贴板不可用，长按上方文本复制')});
else toast('剪贴板不可用，长按上方文本复制')}
function captureBundleListUi(){var el=$('capBundleRecords');if(!el)return;
bridgeCall('captureBundleList',[]).then(function(r){var o=capParse(r,'资料包记录');
if(!o){el.textContent=String(r).slice(0,400);return}
var list=o.records||[];var head='<div>'+esc(o.note||'')+'</div>';
if(!list.length){el.innerHTML=head+'<div>暂无资料包记录（本地分析是默认，链接为可选增强）</div>';return}
el.innerHTML=head+list.slice().reverse().map(function(rec){
var st=rec.status==='deleted-manual'?'已手动删除（已标记）':(rec.expired||rec.status==='expired-pending-manual-delete'?'⚠ 已过期，待手动删':'有效');
return '<div class="item">'
+'<b>'+esc(rec.hubName)+'</b> · '+esc(st)+'<br>条目 '+esc(rec.itemId)+' · '+esc(rec.taskType)+' · '+esc(rec.targetPackage||'-')
+' · '+(rec.mode==='public'?'公开脱敏':'个人完整')+' · '+rec.size+' 字节'
+'<br>生成 '+esc(rec.createdAt)+' · 过期 '+esc(rec.expiresAt)+'（24 小时）'
+(rec.url?'<br>链接 '+esc(rec.url):'')
+(rec.status!=='deleted-manual'?'<br><button class="ghost" onclick="captureBundleMarkDeletedUi(\''+encodeURIComponent(rec.itemId).replace(/'/g,'%27')+'\')">标记已手动删除</button>':'')
+'</div>'}).join('')})}
function captureBundleMarkDeletedUi(id){try{id=decodeURIComponent(id)}catch(e){}
if(!confirm('确认已在服务器手动删除条目 '+id+'？工坊只做标记，不调用删除接口。'))return;
bridgeCall('captureBundleMarkDeleted',[id]).then(function(r){toast(String(r).slice(0,240));captureBundleListUi()})}

function captureClearUi(){bridgeCall('captureClearImport',[]).then(function(r){toast(String(r).slice(0,240));
if(String(r).indexOf('OK')===0){capState.imp=null;capState.host='';capState.cand=null;renderCapCurrentFile(null);renderCapCandidates();
var out=$('capImportOut');if(out)out.textContent=String(r)}})}


function recorderCreateUi(){
var pkg=(($('recPkg')&&$('recPkg').value.trim())||($('lpPkg')&&$('lpPkg').value.trim())||knownPkg());
if(!pkg){toast('先填目标包名或选择应用');return}
var res=lsposedAiSave({action:'create',type:'recorder',name:'悬浮窗录制',target:pkg});
var el=$('recorderResult');if(el)el.textContent=res;
toast(res.slice(0,200))}
function recorderAiImport(args){
args=isObj(args)?args:{};
var action=String(args.action||'preview');
if(action!=='preview'&&action!=='generate')
return Promise.resolve('ERROR: action 须为 preview（只预览）或 generate（生成 ui_rule 插件，默认影子）');
return bridgeCall('runShellTimeout',['logcat -d -t 8000 | grep -E "RECORDER_EXPORT|RECORDER_DONE"',true,30]).then(function(r){
var raw=String(r==null?'':r);
if(raw.indexOf('ERROR')===0)return raw;
var res=recorderImportFromLog(raw,action==='generate',String(args.name||''));
return res.error?('ERROR: '+res.error):res.text})}

var lastDex='';
function dexToAi(){if(!lastDex){toast('先搜索');return}switchPage('chat');sendChat('分析这些 Dex 搜索结果：\n'+lastDex.slice(0,6000))}
var curFiles=[];
function newFile(){
  var gate=manualGateReason('新建文件');if(gate){toast(gate);return}
  if(!curDir){toast('先打开工作区');return}
  var name=prompt('新文件名（末尾加 / 建文件夹）');if(!name)return;
  name=name.trim();
  var isDir=name.endsWith('/');name=name.replace(/\/$/,'');
  if(!name||name.indexOf('/')>=0||name==='.'||name==='..'){toast('文件名不合法（不能含 / 或 ..）');return}
  if(curFiles.some(function(f){return f.name===name})&&
     !confirm('已存在同名「'+name+'」，继续可能覆盖/失败，确定？'))return;
  var dir=curDir;
  return guardOnce('newFile',function(){
    return bridgeCall('fileOp',[isDir?'mkdir':'create',dir+'/'+name,'']).then(function(r){
      toast(r==='OK'||String(r).indexOf('OK\n')===0?'已创建'+String(r).slice(2):String(r).slice(0,200));if(curDir===dir)renderFiles()});
  },'新建');
}
function fileMenu(path){
  var gate=manualGateReason('文件操作');if(gate){toast(gate);return}
  var act=prompt(path+'\n输入 r 重命名 / d 删除','');
  if(act==='d'){
    if(!confirm('删除 '+path+'？'))return;
    return guardOnce('fileOp:'+path,function(){
      return bridgeCall('fileOp',['delete',path,'']).then(function(r){
        toast(String(r).slice(0,200));
        if(r==='OK'||String(r).indexOf('OK')===0){
          if(editPath===path||editPath.indexOf(path+'/')===0)resetEditorState();
          if(curDir===path||curDir.indexOf(path+'/')===0)curDir=wsPath;
        }
        renderFiles()});
    },'删除');
  }
  if(act==='r'){
    var nn=prompt('新名');if(!nn)return;nn=nn.trim();
    if(!nn||nn.indexOf('/')>=0||nn==='.'||nn==='..'){toast('新名不合法');return}
    return guardOnce('fileOp:'+path,function(){
      return bridgeCall('fileOp',['rename',path,nn]).then(function(r){
        toast(String(r).slice(0,200));
        if(String(r).indexOf('OK')===0){
          var parent=path.split('/').slice(0,-1).join('/'),np=parent+'/'+nn;
          if(editPath===path||editPath.indexOf(path+'/')===0){
            editPath=np+editPath.slice(path.length);
            $('editorHint').textContent=editPath+' · 已随文件重命名更新路径';
          }
          if(curDir===path||curDir.indexOf(path+'/')===0)curDir=np+curDir.slice(path.length);
        }
        renderFiles()});
    },'重命名');
  }
}
// 多模型配置
function profiles(){var v=lsJson('apkstudio_profiles',[]);
  if(!Array.isArray(v))return[];
  return v.filter(function(x){return isObj(x)&&typeof x.name==='string'})
    .map(function(x){return {name:x.name,baseUrl:strOr(x.baseUrl),model:strOr(x.model),key:strOr(x.key)||secretGet('profile:'+x.name)}})}
function renderProfiles(){
  $('profileList').innerHTML=profiles().map(function(p,i){
    return '<span class="badge" onclick="useProfile('+i+')">'+esc(p.name)+' · '+esc(p.model)+'</span>'+
    '<span class="badge warn" onclick="delProfile('+i+')">✕</span>'}).join('')||'暂无多模型配置';
}
function saveProfile(){
  var name=$('profileName').value.trim()||$('aiModel').value.trim();
  if(!name){toast('先填配置名或模型名');return}
  var ps=profiles(),at=-1;
  ps.forEach(function(x,i){if(x.name===name)at=i});
  if(at>=0&&!confirm('已有配置「'+name+'」，覆盖它？'))return;
  var item={name:name,baseUrl:$('aiBaseUrl').value.trim(),model:$('aiModel').value.trim(),key:$('aiKey').value.trim()};
  if(at>=0)ps[at]=item;else ps.push(item);
  try{ps.forEach(function(x){if(secretPut('profile:'+x.name,x.key))delete x.key})}
  catch(e){toast('配置未保存：'+e.message);return}
  if(!lsSet('apkstudio_profiles',JSON.stringify(ps))){toast('配置保存失败（存储不可用）');return}
  renderProfiles();toast(at>=0?'配置已覆盖保存':'配置已存');
}
function useProfile(i){var p=profiles()[i];if(!p)return;
  $('aiBaseUrl').value=p.baseUrl;$('aiModel').value=p.model;$('aiKey').value=p.key;saveAi();toast('已切换 '+p.name)}
function delProfile(i){var ps=profiles();if(i<0||i>=ps.length)return;
  if(!confirm('删除模型配置「'+ps[i].name+'」？其中的 API Key 一并删除，不可恢复。'))return;
  secretPut('profile:'+ps[i].name,'');ps.splice(i,1);
  if(B&&B.secretPut)ps.forEach(function(x){delete x.key});
  if(!lsSet('apkstudio_profiles',JSON.stringify(ps)))toast('删除未保存（存储不可用），配置仍在');renderProfiles()}
renderProfiles();
// 会话保存/导出
function sessions(){var v=lsJson('apkstudio_sessions',[]);
  if(!Array.isArray(v))return[];
  return v.filter(function(x){return isObj(x)&&typeof x.title==='string'&&Array.isArray(x.history)})
    .map(function(x){return {title:x.title,history:validHistory(x.history),
      promptVersion:isObj(x.promptVersion)?x.promptVersion:null,savedAt:+x.savedAt||0}})
    .filter(function(x){return x.history.length})}
function renderSessions(){
  $('sessionList').innerHTML=sessions().map(function(x,i){
    return '<span class="badge" onclick="loadSession('+i+')">'+esc(x.title)+'</span><span class="badge warn" onclick="delSession('+i+')">✕</span>'}).join('')||'暂无已保存会话';
}
function saveSession(){
  /* 迭代7：流式在途时保存会话，把已收半截一并存入并标注中断，
   * 不静默只存到上一轮让用户以为半截也在。 */
  var hist=validHistory(chatHistory),partialNote='';
  if(activeReq&&!activeReq.done&&activeReq.answer){
    hist=hist.concat([{role:'user',content:activeReq.text},
      {role:'assistant',content:activeReq.answer+'\n（保存会话时此回答仍在流式接收中，以上为已收半截，未答完）'}]).slice(-20);
    partialNote='（含流式半截，已标注未答完）';
  }
  if(!hist.length){toast('暂无对话');return}
  var ss=sessions();
  if(ss.length>=20&&!confirm('已保存 20 个会话（上限）。继续保存会删除最旧的「'+ss[ss.length-1].title+'」，确定？'))return;
  ss.unshift({title:new Date().toLocaleString()+' '+(hist[0].content||'').slice(0,16),
    history:hist,promptVersion:effectivePromptVersion(),savedAt:Date.now()}); /* 未发新消息不盖新戳 */
  if(!lsSet('apkstudio_sessions',JSON.stringify(ss.slice(0,20)))){toast('会话保存失败（存储不可用）');return}
  renderSessions();toast('会话已保存'+partialNote);
}
function loadSession(i){var x=sessions()[i];if(!x)return;
  if(chatBusy()||manualBusy>0||termBusyNow()){toast('先停止当前 AI/Agent/手工任务再载入会话');return}
  chatHistory=validHistory(x.history);
  clearPartial(null);
  $('chatLog').innerHTML=chatHistory.map(function(m){return m.role==='user'?'<div class="chat-me">'+esc(m.content)+'</div>':'<div class="chat-ai md">'+mdLite(m.content)+'</div>'}).join('');
  /* 迭代8 版本门：过期/未记录明示，当前版不打扰（不误报）；
   * 系统提示词每轮重建，刷新即下一条起用当前版，历史不动。 */
  var pv=adoptRestoredPromptVersion(x.promptVersion); /* 先判定，autosave 不盖新戳 */
  if(pv.state!=='current')
    chatSink.html='<div class="queue-item">ℹ️ '+esc(pv.note)+'</div>';
  toggleDrawer(false);switchPage('chat');
  if(typeof autosave==='function')autosave()}
function delSession(i){var ss=sessions();if(i<0||i>=ss.length)return;
  if(!confirm('删除已保存会话「'+ss[i].title+'」？'))return;ss.splice(i,1);
  if(!lsSet('apkstudio_sessions',JSON.stringify(ss)))toast('删除未保存（存储不可用），会话仍在');renderSessions()}
function exportChat(){
  var t=chatHistory.map(function(m){return (m.role==='user'?'我':'AI')+'：'+m.content}).join('\n\n');
  if(B&&wsPath){
    if(!confirm('导出到工作区 chat-export.md？同名文件会被覆盖。'))return;
    var myWs=wsPath;
    return guardOnce('exportChat',function(){
      return bridgeCall('writeFile',[myWs+'/chat-export.md',t]).then(function(r){
        toast(r==='OK'||String(r).indexOf('OK\n')===0?'已导出到工作区 chat-export.md'+String(r).slice(2):'导出失败：'+String(r).slice(0,160))});
    },'导出对话');
  }
  if(navigator.clipboard)navigator.clipboard.writeText(t).then(function(){toast('已复制')});
}
renderSessions();
var SKILLS={ad:'技能-广告定位：结合报告、权限、Dex 字符串线索判断广告 SDK 与入口，给可验证的定位步骤，不猜测。',
crash:'技能-崩溃分析：先找 FATAL/AndroidRuntime 堆栈顶帧，区分业务崩溃与系统问题，给修复建议。',
packer:'技能-加固判断：厂商只能引用分析报告 packer/packerEvidence 原文，先运行 apk_deep_analysis mode=staged，按其中的已证实/高概率推断/无法判断转述，特征文件不等于代码已被隐藏；说明静态分析边界与可行路线，不提供脱壳绕过付费限制的步骤。',
perm:'技能-权限审计：逐项评估敏感权限必要性与风险，给最小化建议。',
hook:'技能-Hook 方案：给出目标类/方法定位方法与 Hook 骨架思路，说明验证方式。'};
// ---- Agent 工具模式 ----
var AGENT_TOOLS=[
 {type:'function',function:{name:'todo_write',description:'创建或更新当前项目的任务计划。计划会按工作区保存在本机，用户可勾选完成项；重复提交时保留文字相同项目的完成状态。',parameters:{type:'object',properties:{items:{type:'array',items:{type:'string'}}},required:['items']}}},
 {type:'function',function:{name:'project_memory_read',description:'读取当前工作区的长期项目记忆（架构、重要文件、构建方式、已知问题与决策）。没有记忆时返回空。',parameters:{type:'object',properties:{}}}},
 {type:'function',function:{name:'project_memory_write',description:'更新当前工作区的长期项目记忆，最多 8000 字。mode=append 追加合并（推荐，防覆盖丢旧事实），mode=replace 整段替换。空写/无工作区/超限/疑似密钥会被拒绝并明示，不静默截断。只记录已确认事实；不要写入密钥、口令或隐私数据。',parameters:{type:'object',properties:{content:{type:'string'},mode:{type:'string',enum:['append','replace']}},required:['content']}}},
 {type:'function',function:{name:'list_dir',description:'列工作区目录',parameters:{type:'object',properties:{path:{type:'string'}}}}},
 {type:'function',function:{name:'read_file',description:'读工作区文本文件',parameters:{type:'object',properties:{path:{type:'string'}},required:['path']}}},
 {type:'function',function:{name:'search_workspace',description:'工作区全文搜索',parameters:{type:'object',properties:{keyword:{type:'string'}},required:['keyword']}}},
 {type:'function',function:{name:'dex_search',description:'Dex 搜索 strings/classes/methods',parameters:{type:'object',properties:{keyword:{type:'string'},mode:{type:'string'}},required:['keyword']}}},
 {type:'function',function:{name:'unified_search',description:'统一搜索：一个入口跨全部 dex 类/方法/字段/字符串 + resources.arsc 条目级（resId/package:type/key/cfg/value）+ 无引用孤儿池字符串 + 工作区文本/assets，结构化结果带跳转目标（owner/name/signature/dexName 或 path/line），total 为真实总数分 kind 计数',parameters:{type:'object',properties:{keyword:{type:'string'}},required:['keyword']}}},
 {type:'function',function:{name:'write_file',description:'写工作区文件（整文件覆盖；优先使用 replace_text 做局部修改）',parameters:{type:'object',properties:{path:{type:'string'},content:{type:'string'}},required:['path','content']}}},
 {type:'function',function:{name:'apply_edits',description:'一次修改多个文本文件，要么全部生效要么全部不变，中途失败或应用被杀会自动还原。相互依赖的多文件修改用它，不要拆成多次 replace_text。每项：action=replace（expected_old 换成 text，出现次数须等于 expected_count，默认 1）、write（整文件写入 text，可新建）、delete。smali/json/xml 会先查语法，不通过则全部不改',parameters:{type:'object',properties:{edits:{type:'array',items:{type:'object',properties:{action:{type:'string',enum:['replace','write','delete']},path:{type:'string'},expected_old:{type:'string'},text:{type:'string'},expected_count:{type:'integer'}},required:['action','path']}}},required:['edits']}}},
 {type:'function',function:{name:'replace_text',description:'对工作区文本文件执行原子精确补丁。只有 expected_old 出现次数与 expected_count 完全一致才写入；匹配不符时拒绝修改。适合局部代码修改，避免整文件覆盖。',parameters:{type:'object',properties:{path:{type:'string'},expected_old:{type:'string'},replacement:{type:'string'},expected_count:{type:'integer',minimum:1,maximum:10000}},required:['path','expected_old','replacement']}}},
 {type:'function',function:{name:'run_command',description:'跑 shell 命令（只读命令 grep/find/cat/ls 等默认直跑不整区拷贝；写命令默认真沙箱：工作区隔离副本里执行，成功后 diff 提交回原区并哈希复核，失败/超时丢弃不污染原区，沙箱失败不中断任务。相对路径改动才提交，out/ 排除区不提交，绝对路径写出隔离区不在保护内。root 写命令同样走沙箱副本。设备级/root 绝对路径命令（logcat/pm/操作 /data 等）请显式 sandbox=false 直跑；显式 sandbox=true 强制沙箱）',parameters:{type:'object',properties:{cmd:{type:'string'},root:{type:'boolean'},sandbox:{type:'boolean',description:'不传=只读直跑/写命令沙箱；true 强制沙箱；false 显式直跑（无隔离，改动直接落原区/系统）'},commit:{type:'boolean',description:'沙箱模式默认 true 提交 diff；false 只报告 diff 不落原区（试跑）'}},required:['cmd']}}},
 {type:'function',function:{name:'grab_logcat',description:'抓当前应用日志',parameters:{type:'object',properties:{}}}},
 {type:'function',function:{name:'analyze',description:'当前 APK 分析报告',parameters:{type:'object',properties:{}}}},
 {type:'function',function:{name:'pack_apk',description:'把当前工作区重打包并测试签名，输出到工作区 out/ 目录，回报产物路径和大小。修改完 APK 后必须调用此工具真正打包，不要只给脚本。可选改版本号（须与原版同长度）',parameters:{type:'object',properties:{output_name:{type:'string',description:'输出文件名，如 mod.apk，留空自动命名'},new_version_name:{type:'string',description:'可选新 versionName，须与原版同长度'},new_version_code:{type:'integer',description:'可选新 versionCode'}}}}},
 {type:'function',function:{name:'copy_file',description:'复制文件或目录',parameters:{type:'object',properties:{from:{type:'string'},to:{type:'string'}},required:['from','to']}}},
 {type:'function',function:{name:'move_file',description:'移动/重命名文件或目录到目标路径',parameters:{type:'object',properties:{from:{type:'string'},to:{type:'string'}},required:['from','to']}}},
 {type:'function',function:{name:'delete_file',description:'删除工作区文件或目录',parameters:{type:'object',properties:{path:{type:'string'}},required:['path']}}}
];

// ---- v2.0 界面 ----
function toggleDrawer(open){
  $('drawer').classList.toggle('open',!!open);
  $('scrim').style.display=open?'block':'none';
  if(open)renderDrawerProjects();
}
function navTo(p){toggleDrawer(false);switchPage(p)}
function renderDrawerProjects(){
  if(!B)return;
  var dp=$('drawerProjects');
  function draw(ps){
    dp.innerHTML=ps.length?'':projectsStateHtml('');
    ps.slice(0,8).forEach(function(p){var row=document.createElement('div');row.className='menurow';
      row.innerHTML=icon('folder')+'<span>'+esc(p.name)+'</span>';
      row.onclick=function(){toggleDrawer(false);openProject(p.path,p.name)};dp.appendChild(row)});
  }
  draw(projectsCache);
  if(typeof refreshProjectsAsync==='function')refreshProjectsAsync(draw);
}
/* 首页最近任务：可继续的中断任务、历史中断、已保存会话，各取最近 */
function renderRecentTasks(){
  var el=$('recentTasks');if(!el)return;
  var pt=pendingTask(),items=[];
  if(pt)items.push({t:pt.text,s:agentRun?'运行中':'可继续',go:"switchPage('diagnose')"});
  taskHistory().forEach(function(h){if(!pt||h.text!==pt.text.slice(0,500))
    items.push({t:h.text,s:'已中断 · '+taskTimeText(h.startedAt||h.archivedAt),go:"switchPage('diagnose')"})});
  sessions().forEach(function(x,i){items.push({t:x.title,s:'已保存会话',go:'loadSession('+i+')'})});
  el.innerHTML=items.length?items.slice(0,3).map(function(x){
    return '<div class="recent-row" onclick="'+x.go+'"><span class="grow">'+esc(String(x.t).slice(0,60))+'</span><span class="small">'+esc(x.s)+'</span></div>'}).join('')
    :'<div class="recent-row"><span class="small">暂无任务记录</span></div>';
}
setTimeout(renderRecentTasks,0);
function newChat(){toggleDrawer(false);clearChat();switchPage('chat')}
var lastSuggestAt=0,lastSuggestText='';
function suggest(t){
  if(t===lastSuggestText&&Date.now()-lastSuggestAt<1500){toast('刚发送过，别重复点');return}
  lastSuggestAt=Date.now();lastSuggestText=t;
  $('chatInput').value=t;sendChat()}
function toggleAgent(){
  var c=$('agentMode');c.checked=!c.checked;
  lsSet('apkstudio_agent_mode',c.checked?'1':'0');
  $('agentChip').classList.toggle('on',c.checked);
  toast(c.checked?'Agent 工具模式开：AI 可调工具多步执行':'Agent 工具模式关：普通聊天（不能改文件/打包）');
}
function initAgentMode(){
  var v=lsGet('apkstudio_agent_mode');
  var on=(v===null)?true:(v==='1'); // 默认开启
  $('agentMode').checked=on;
  $('agentChip').classList.toggle('on',on);
}
initAgentMode();
renderWorkMode();
/* ---- 迭代9 多 Agent 角色编排（Planner/Reviewer 独立模型调用）----
 * 开关持久化；角色模型可选多模型配置（profiles）里的某套，未选则用
 * 当前 AI 配置但仍是独立上下文的单独调用。选了已删/不完整配置时
 * 明示失败，不静默换模型冒充指定角色模型。 */
function multiAgentOn(){return lsGet('apkstudio_multi_agent')==='1'}
function toggleMultiAgent(){
  var on=!multiAgentOn();
  if(!lsSet('apkstudio_multi_agent',on?'1':'0')){
    renderMultiAgentChip();
    toast('多 Agent 开关保存失败（本机存储不可用/配额不足），仍为'+(multiAgentOn()?'开':'关')+'，未切换');
    return;}
  renderMultiAgentChip();
  toast(on?'多 Agent 开：Planner 先独立规划 → 主 Agent 执行 → Reviewer 独立审查（三角色串行，非并行；角色模型在任务中心选）'
          :'多 Agent 关：单 Agent 执行');
}
function renderMultiAgentChip(){
  var c=$('multiAgentChip');if(c)c.classList.toggle('on',multiAgentOn());
}
/* ---- v5.2.0 计划模式开关（对话页 chip，默认普通） ---- */
function renderPlanChip(){
  var c=$('planChip');if(!c)return;
  var on=planModeOn();
  c.classList.toggle('on',on);
  c.textContent=on?'计划模式·开':'计划模式';
  c.title=on?'计划模式开：先建结构化计划再执行写操作（下个任务生效）'
            :'计划模式关（普通）：直接执行；点开后先计划再执行';
}
function togglePlanMode(){
  var on=!planModeOn();
  if(!lsSet('apkstudio_plan_mode',on?'1':'0')){
    renderPlanChip();
    toast('计划模式保存失败（本机存储不可用/配额不足），仍为'+
      (planModeOn()?'开':'关')+'，未切换');
    return;}
  renderPlanChip();
  toast(on?'计划模式开：下个任务先出结构化计划（计划卡可见），再逐步执行更新状态；只读探索不拦'
          :'计划模式关（普通）：下个任务直接执行');
}
/* ---- v5.2.0 AI 工具分组设置（我的页；全部默认开） ---- */
function renderToolGroups(){
  var host=$('toolGroupList');if(!host)return;
  var st=toolGroupState();
  host.innerHTML=TOOL_GROUPS.map(function(g){
    var tools=g.id==='network'
      ?Object.keys(mcpTools||{}):toolsInGroup(g.id);
    return '<label class="small" style="display:block;margin:6px 0">'+
      '<input type="checkbox" data-tool-group="'+g.id+'" '+
      (st[g.id]?'checked':'')+' onchange="toggleToolGroupUi(this)"> '+
      '<b>'+esc(g.label)+'</b>（'+(st[g.id]?'开':'关')+' · '+
      (g.id==='network'?'MCP 工具 '+tools.length+' 个'
                        :'工具 '+tools.length+' 个')+'）<br>'+
      '<span>'+esc(g.desc)+'</span>'+
      (tools.length?'<br><span>'+esc(tools.join('、'))+'</span>':'')+
      '</label>'}).join('')+
    '<div class="small">全部组默认开（含 jadx/DexKit 反编译定位组）。'+
    '关掉的组不下发给模型、执行前也会拦下明示；下个任务起按新设置，'+
    '运行中任务下一轮模型调用即生效。计划模式下「计划与协作」组强制可用'+
    '（否则无计划可建），其余组照常按开关。</div>';
}
function toggleToolGroupUi(el){
  var id=el.getAttribute('data-tool-group'),on=!!el.checked;
  if(!setToolGroup(id,on)){
    renderToolGroups(); /* 回滚到真存档，不假装已切换 */
    toast('工具分组保存失败（本机存储不可用/配额不足），未切换');
    return;}
  renderToolGroups();
  var def=toolGroupDef(id);
  toast('「'+(def?def.label:id)+'」组已'+(on?'打开':'关闭')+
    (on?'':'：该组工具不再下发给模型'));
}
/* ---- v5.2.0 计划卡：对话区可见，task_plan/task_step/todo 更新 ---- */
function renderPlanCard(run){
  if(!run)return;
  var plan=taskPlanV35(),todos=projectPlan();
  if(!plan&&!todos.length)return;
  if(!run.planEl){
    run.planEl=document.createElement('div');
    run.planEl.className='chat-ai';
    $('chatLog').appendChild(run.planEl);}
  var icon={queued:'⏳',running:'▶️',paused:'⏸',done:'✅',failed:'❌',
    skipped:'⏭',cancelled:'⛔'};
  if(plan){
    var done=plan.steps.filter(function(x){return x.status==='done'}).length;
    run.planEl.innerHTML='<b>计划</b> '+esc(plan.goal)+
      '（进度 '+done+'/'+plan.steps.length+'，仅 done 计入）<br>'+
      plan.steps.map(function(x){
        return (icon[x.status]||'•')+' '+esc(x.id)+' '+esc(x.title)+
          (x.tool?' · '+esc(x.tool):'')+
          (x.error?' · ❌ '+esc(String(x.error).slice(0,120)):'')})
        .join('<br>');
  }else{
    run.planEl.innerHTML='<b>计划清单</b>（'+
      todos.filter(function(x){return x.done}).length+'/'+todos.length+
      ' 已完成）<br>'+todos.map(function(x){
        return (x.done?'✅ ':'⏳ ')+esc(x.text)}).join('<br>');
  }
}
/* ---- v5.2.0 ask_user 提问卡：点选/取消/超时/停止都有明确结果
 * 回模型，单次 settle，按钮点后禁用，不假成功、不卡死任务链。
 * 结果档位：选择=[状态: verified]；取消/超时/停止=partial 明示
 * 未拍板（信封 success=false，模型不得宣称用户已选择）。 ---- */
function askUserTool(args,run){
  return new Promise(function(resolve){
    var question=String(args.question||'').trim();
    var options=(Array.isArray(args.options)?args.options:[])
      .map(function(x){return String(x==null?'':x).trim()})
      .filter(Boolean).slice(0,6);
    if(!question||options.length<2){
      resolve('ERROR: ask_user 参数不合法（question 必填、options 须 2-6 个），未提问');
      return;}
    var timeoutSec=Math.max(30,Math.min(1800,
      parseInt(args.timeout_sec,10)||300));
    var card=document.createElement('div');card.className='chat-ai';
    var head=document.createElement('div');
    head.innerHTML='<b>需要你拍板</b><br>'+esc(question)+
      '<br><span class="small">点一个选项继续任务；不选可取消，'+
      timeoutSec+' 秒未选按超时未拍板回模型。</span>';
    card.appendChild(head);
    var btns=[];
    var settled=false,timer=null,watch=null,left=timeoutSec;
    var note=document.createElement('div');note.className='small';
    function finish(text,noteText){
      if(settled)return;settled=true;
      if(timer)clearTimeout(timer);
      if(watch)clearInterval(watch);
      btns.forEach(function(b){b.disabled=true});
      note.textContent=noteText;
      resolve(text);}
    options.forEach(function(opt){
      var b=document.createElement('button');
      b.className='ghost';b.style.cssText='display:block;width:100%;margin:6px 0;text-align:left';
      b.textContent=opt;
      b.onclick=function(){
        finish('[状态: verified] 用户选择：'+opt,
          '✅ 你已选择：'+opt+'（已回模型继续任务）');};
      btns.push(b);card.appendChild(b);});
    var cancel=document.createElement('button');
    cancel.className='ghost';cancel.textContent='取消（不拍板）';
    cancel.onclick=function(){
      finish('[状态: partial] 用户取消了选择，未拍板。不要假装用户已选择；'+
        '请说明各选项影响并按可逆/保守路线继续，或停下等用户指示。',
        '🚫 已取消，未拍板（已明示回模型）');};
    btns.push(cancel);card.appendChild(cancel);
    note.textContent='等待选择…（剩 '+left+' 秒）';
    card.appendChild(note);
    $('chatLog').appendChild(card);
    if(card.scrollIntoView)card.scrollIntoView();
    timer=setTimeout(function(){
      finish('[状态: partial] ask_user 超时（'+timeoutSec+
        ' 秒用户未选择），未拍板。不要假装用户已选择；请按可逆/保守路线继续并明示，'+
        '或停下等用户指示。',
        '⏱ 超时未选择，未拍板（已明示回模型）');},timeoutSec*1000);
    watch=setInterval(function(){
      if(run&&(run.stopped||run.finished)){
        finish('[状态: partial] 任务已被用户停止，ask_user 未拍板（未选择）。',
          '⏹ 任务已停止，未拍板');return;}
      left--;
      if(left>0)note.textContent='等待选择…（剩 '+left+' 秒）';
    },1000);
  },{timeoutMs:600000});
}
function roleProfileName(role){return lsGet('apkstudio_role_'+role+'_profile')||''}
function roleModelConfig(role){
  var name=roleProfileName(role);
  if(!name)return {cfg:aiConfig(),label:'当前模型',profile:''};
  var p=null;profiles().forEach(function(x){if(x.name===name)p=x});
  if(!p)return {error:'角色 '+role+' 指定的模型配置「'+name+'」已不存在（可能已删除），未静默换模型；请到任务中心重选或清空'};
  if(!p.baseUrl||!p.model||!p.key)
    return {error:'角色 '+role+' 的模型配置「'+name+'」不完整（baseUrl/model/key 缺项），未静默换模型'};
  return {cfg:{baseUrl:p.baseUrl,model:p.model,key:p.key},
    label:name+' · '+p.model,profile:name};
}
function renderRoleProfileSelects(){
  ['planner','reviewer'].forEach(function(role){
    var sel=$(role+'ProfileSel');if(!sel)return;
    var cur=roleProfileName(role);
    var ps=profiles();
    var missing=cur&&!ps.some(function(p){return p.name===cur});
    sel.innerHTML='<option value="">'+(role==='planner'?'Planner':'Reviewer')+
      '：当前模型（独立调用）</option>'+
      (missing?'<option value="'+esc(cur)+'" selected>'+esc(cur)+'（已失效，调用时会明示失败）</option>':'')+
      ps.map(function(p){
        return '<option value="'+esc(p.name)+'"'+(p.name===cur?' selected':'')+'>'+
          esc(p.name)+' · '+esc(p.model)+'</option>'}).join('');
    sel.value=cur;
  });
}
function saveRoleProfile(role){
  var sel=$(role+'ProfileSel');if(!sel)return;
  if(!lsSet('apkstudio_role_'+role+'_profile',sel.value||'')){
    toast((role==='planner'?'Planner':'Reviewer')+
      ' 模型保存失败（本机存储不可用/配额不足），未保存，仍用「'+
      (roleProfileName(role)||'当前模型')+'」');
    renderRoleProfileSelects(); /* 选择框回滚到真存档，不假装已保存 */
    return;}
  toast((role==='planner'?'Planner':'Reviewer')+' 模型：'+
    (sel.value||'当前模型（独立调用）'));
}
/* 共享 task 状态：多 Agent 各角色状态合并进结构化计划存档（同工作区），
 * 任务中心可看；无计划时单独存 multi_agent 键，不编造计划。 */
function saveMultiAgentState(state){
  var plan=taskPlanV35();
  if(plan){plan.multi=state;
    return projectStoreSet('task_plan_v35',JSON.stringify(plan))}
  return projectStoreSet('multi_agent',JSON.stringify(state));
}
function multiAgentState(){
  var plan=taskPlanV35();
  if(plan&&isObj(plan.multi))return plan.multi;
  var v=projectStoreJson('multi_agent',null);
  return isObj(v)?v:null;
}
renderMultiAgentChip();renderPlanChip();renderToolGroups();
function saveSysPrompt(){
  var ok=lsSet('apkstudio_sys_prompt',$('sysPrompt').value);
  if(ok)lsSet('apkstudio_sys_prompt_ver',JSON.stringify(currentPromptVersion()));
  toast(ok?'系统提示词已保存（对话时读取）':'提示词保存失败（存储不可用）');return ok}
(function initPersistedChatUi(){
  var sp=lsGet('apkstudio_sys_prompt');
  if(typeof sp==='string')$('sysPrompt').value=sp;
  /* 迭代8：自定义提示词带保存时版本戳；版本变了提示检查（可能引用
   * 旧能力），无戳的旧存档只补戳不误报。内置版本行始终自动刷新，
   * 自定义文本本身不自动改写。 */
  if(sp&&sp.trim()){
    var spv=lsJson('apkstudio_sys_prompt_ver',null);
    var st=promptVersionStatus(spv);
    if(st.state==='stale')
      setTimeout(function(){toast('自定义系统提示词是旧版本（'+
        st.stored.tag+'）保存的，当前 '+st.current.tag+
        '；内置能力版本行已自动刷新，自定义文本请检查是否引用旧能力')},800);
    else if(st.state==='unknown')
      setTimeout(function(){toast('自定义系统提示词未记录保存版本（旧存档），未自动盖新戳；检查无误后点保存提示词再记版本')},800);
  }
  var skill=lsGet('apkstudio_skill');
  if(skill&&SKILLS[skill])$('skillSel').value=skill;
  var draft=lsGet('apkstudio_chat_draft');
  if(typeof draft==='string'&&draft)$('chatInput').value=draft;
  if($('sysPrompt').addEventListener)$('sysPrompt').addEventListener('input',function(){
    /* 只自动保存文本，不盖新版本戳：改一字不等于已检查旧能力引用，
     * 盖戳假确认会让旧提示词警告消失；点「保存提示词」才记新版本 */
    lsSet('apkstudio_sys_prompt',$('sysPrompt').value)});
  if($('skillSel').addEventListener)$('skillSel').addEventListener('change',function(){
    lsSet('apkstudio_skill',$('skillSel').value);
    if(typeof userSkillSelectUi==='function')
      userSkillSelectUi($('skillSel').value)});
  if($('chatInput').addEventListener)$('chatInput').addEventListener('input',function(){
    lsSet('apkstudio_chat_draft',$('chatInput').value)});
})();
function toggleAttach(){var r=$('attachRow');r.style.display=r.style.display==='flex'?'none':'flex'}
function attachCtx(kind){
  toggleAttach();
  var t='';
  if(kind==='report')t=(report&&reportForWs===wsPath)?'【分析报告】'+JSON.stringify(report).slice(0,3000)+'\n':'（暂无当前工作区报告，先打开工作区）';
  if(kind==='file')t=editPath?'【当前文件 '+editPath+'（模式 '+editMode+(editMode!=='text-full'?'，非完整文本':'')+'）】\n'+$('editor').value.slice(0,3000)+'\n':'（暂无打开文件）';
  if(kind==='log')t=rawLog?'【日志'+(rawLogPkg&&rawLogPkg!==knownPkg()?'（注意：这是 '+rawLogPkg+' 的旧日志，与当前目标不一致）':'')+'】\n'+crashExtract(rawLog,rawLogPkg||knownPkg()).slice(0,4000)+'\n':'（暂无日志，先到工具箱抓日志）';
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
  var s=aiConfig();
  $('modelChip').textContent=s.model?s.model.slice(0,18):'未配置模型';
}
var _saveAi=saveAi;saveAi=function(){var ok=_saveAi();refreshModelChip();return ok};
var _useProfile=useProfile;useProfile=function(i){_useProfile(i);refreshModelChip()};
refreshModelChip();
// 主题色
var PALETTE=[['#6d5df6','#4f46c8'],['#ff6900','#f95d00'],['#35c759','#1f7a44'],['#0a84ff','#0055b3'],['#bf5af2','#7d2ae8'],['#ff9f0a','#b25e00'],['#ff375f','#b3002e'],['#64d2ff','#0077a8']];
function applyAccent(i){
  var c=PALETTE[i]||PALETTE[0];
  document.documentElement.style.setProperty('--accent',c[0]);
  document.documentElement.style.setProperty('--accent2',c[1]);
  document.documentElement.style.setProperty('--accent-soft',c[0]+'1f');
  i=Math.max(0,Math.min(PALETTE.length-1,+i||0));lsSet('apkstudio_accent',i);
  document.querySelectorAll('.swatch').forEach(function(el,j){el.classList.toggle('on',j===i)});
}
$('palette').innerHTML=PALETTE.map(function(c,i){
  return '<span class="swatch" style="background:'+c[0]+'" onclick="applyAccent('+i+')"></span>'}).join('');
applyAccent(parseInt(lsGet('apkstudio_accent')||'0',10)||0);
if(B&&B.flightStatus){try{var _fs=B.flightStatus();var _fe=$('flightStatus');if(_fe)_fe.textContent=_fs;
if(_fs.indexOf('异常退出')>=0)setTimeout(function(){toast('⚠️ 上次异常退出，闪退记录已保存：我的→闪退记录→导出并分享')},1200)}catch(e){}}
// MCP 配置
function sanitizeMcpTool(t){
  if(!isObj(t)||typeof t.name!=='string'||!t.name.trim())return null;
  var schema=isObj(t.inputSchema)?t.inputSchema:{type:'object',properties:{}};
  if(schema.type!==undefined&&schema.type!=='object')schema={type:'object',properties:{}};
  if(!isObj(schema.properties))schema=Object.assign({},schema,{properties:{}});
  if(schema.required!==undefined)
    schema=Object.assign({},schema,{required:Array.isArray(schema.required)?
      schema.required.filter(function(x){return typeof x==='string'}):[]});
  return {name:t.name,description:strOr(t.description),inputSchema:schema}}
function mcpServers(){var v=lsJson('apkstudio_mcp',[]);
  if(!Array.isArray(v))return[];
  // 坏配置过滤干净：缺 name/url、类型不对、非 http(s) 的一律丢弃；
  // tools/sessionId 结构不对也净化，不进列表/工具索引。
  var out=[];
  v.forEach(function(m){
    if(!isObj(m)||typeof m.name!=='string'||typeof m.url!=='string')return;
    var name=m.name.trim(),url=m.url.trim();
    if(!name||!/^https?:\/\//i.test(url))return;
    try{var u=new URL(url);if(!u.hostname)return}catch(e){return}
    out.push({name:name,url:url,token:strOr(m.token),
      sessionId:strOr(m.sessionId),
      tools:(Array.isArray(m.tools)?m.tools:[]).map(sanitizeMcpTool).filter(Boolean)});
  });
  return out}
function renderMcp(){
  $('mcpList').innerHTML=mcpServers().map(function(m,i){
    return '<div class="menurow"><div class="grow"><b>'+esc(m.name)+'</b><br><span class="small">'+esc(m.url)+
    (m.tools.length?' · 工具 '+m.tools.length+' 个':' · 未拉取工具')+'</span></div>'+
    '<button class="ghost lp-mini" onclick="testMcp('+i+')">测试</button>'+
    '<button class="ghost" onclick="delMcp('+i+')">✕</button></div>'}).join('')||'<div class="small">暂无 MCP 服务器</div>';
}
function addMcp(){
  var name=$('mcpName').value.trim(),url=$('mcpUrl').value.trim();
  if(!name||!/^https?:\/\//i.test(url)){toast('填名称和 http(s) 地址');return}
  try{var u=new URL(url);if(!u.hostname)throw new Error('no host')}
  catch(e){toast('MCP 地址不合法');return}
  var ss=mcpServers();
  if(ss.some(function(m){return m.name===name&&m.url===url})){toast('已有同名同地址 MCP，未重复保存');return}
  if(ss.some(function(m){return m.name===name})&&!confirm('已有同名 MCP「'+name+'」，仍添加另一个地址？'))return;
  ss.push({name:name,url:url,token:$('mcpToken').value.trim(),sessionId:'',tools:[]});
  if(!lsSet('apkstudio_mcp',JSON.stringify(ss))){toast('MCP 保存失败（存储不可用），未保存');return}
  $('mcpName').value='';$('mcpUrl').value='';$('mcpToken').value='';
  renderMcp();if(typeof refreshMcpTools==='function')refreshMcpTools();toast('MCP 已保存（只存本机，点测试拉工具）');
}
function delMcp(i){
  var ss=mcpServers(),m=ss[i];if(!m)return;
  if(agentBusyNow()){
    if(!confirm('Agent 正在运行。删除 MCP 服务器「'+m.name+'」后：在途 MCP 调用仍等其真实结束（不假取消），后续步骤不再提供该服务器工具。确定删除？'))return;
  }else if(!confirm('删除 MCP 服务器「'+m.name+'」？'))return;
  ss.splice(i,1);
  if(!lsSet('apkstudio_mcp',JSON.stringify(ss))){toast('MCP 删除保存失败');return}
  renderMcp();if(typeof refreshMcpTools==='function')refreshMcpTools()}
renderMcp();
// ---- MCP 经中转站远程接入（v6.9.0）：Eva 经 hub 条目调用工坊工具 ----
// Java 中继轮询 hub、验 HMAC 后把 messageJson 交到这里；工具执行复用
// runToolAsync（同一校验/确认开关/写锁），结果经桥 mcpRemoteResult 回传。
// 地址/令牌存 Java SharedPreferences，不回传 JS 明文（只报是否已保存）。
var MCP_REMOTE_EXTRA_TOOLS=[
 {name:'workshop_status',description:'工坊远程状态：版本/当前工作区/当前应用/页面（真机实测入口）',inputSchema:{type:'object',properties:{}}},
 {name:'workshop_list_projects',description:'列出已有工作区项目（路径/包名）',inputSchema:{type:'object',properties:{}}},
 {name:'workshop_select_workspace',description:'选中已有工作区为当前工作区（path 须在 workshop_list_projects 结果内）',inputSchema:{type:'object',properties:{path:{type:'string'}},required:['path']}},
 {name:'workshop_list_apps',description:'分页列出已安装应用（query 匹配名称/包名，默认50条/页，响应带total/nextOffset）',inputSchema:{type:'object',properties:{query:{type:'string'},offset:{type:'integer'},limit:{type:'integer'}}}}
];
var MCP_REMOTE_ALIASES={list_projects:'workshop_list_projects',
  list_apps:'workshop_list_apps',select_workspace:'workshop_select_workspace',
  status:'workshop_status'};
function mcpRemoteBuiltinTools(){
  return (typeof AGENT_TOOLS_V26!=='undefined'&&AGENT_TOOLS_V26.length)
    ?AGENT_TOOLS_V26:AGENT_TOOLS;
}
function mcpSlimSchema(v,depth){
  if(!isObj(v)||depth>6)return v;
  var o={};
  Object.keys(v).forEach(function(k){
    if(k==='description'||k==='examples'||k==='default')return;
    var x=v[k];
    o[k]=Array.isArray(x)?x.map(function(y){return mcpSlimSchema(y,depth+1)})
      :mcpSlimSchema(x,depth+1);});
  return o;
}
function mcpRemoteToolsList(){
  var tools=mcpRemoteBuiltinTools().map(function(t){return {name:t.function.name,
    description:String(t.function.description||'').slice(0,120),
    inputSchema:mcpSlimSchema(t.function.parameters,0)}});
  return tools.concat(MCP_REMOTE_EXTRA_TOOLS);
}

/* v7.4.0 MCP isError 判定：ERROR/工具错误开头、[exit=非0]、
 * [状态: failed 均为真错误；PARTIAL 不算 error（部分完成明示）。 */
/* 正文是文件/日志/反编译内容的工具：正文里出现的 [exit=1]、[状态: failed
 * 是数据不是结论，只认开头的错误前缀。 */
var MCP_CONTENT_TOOLS={read_file:1,read_hex:1,list_dir:1,search_workspace:1,unified_search:1,dex_search:1,
  grab_logcat:1,lsposed_probe_log:1,crash_analyze:1,project_memory_read:1,smali_export:1,jadx_decompile:1,
  dexkit_query:1,dex_xref:1,method_detail:1,arsc_strings:1,arsc_entries:1,resource_lookup:1,
  capture_stats:1,capture_search:1,capture_get:1,capture_report:1};
function mcpToolIsError(text,name){
  var t=String(text==null?'':text);
  var prefixed=/^(ERROR|工具错误|用户拒绝|未知工具|\[状态: failed)/.test(t);
  if(name&&MCP_CONTENT_TOOLS[name])return prefixed;
  if(name==='run_command'){ /* 命令输出可含同样字样，真实结论是末尾那个 */
    var ex=t.match(/\[exit=(-?\d+)\]/g);
    return prefixed||!!ex&&parseInt(ex[ex.length-1].slice(6,-1),10)!==0;}
  if(prefixed)return true;
  if(t.indexOf('PARTIAL')===0||t.indexOf('[状态: partial')===0)return false;
  if(t.indexOf('ERROR')===0||t.indexOf('工具错误')===0||t==='用户拒绝'
     ||t.indexOf('用户拒绝')===0)return true;
  if(t.indexOf('[状态: failed')>=0)return true;
  var m=t.match(/\[exit=(-?\d+)\]/g);
  if(m)for(var i=0;i<m.length;i++){
    var n=parseInt(m[i].slice(6,-1),10);
    if(n!==0)return true;}
  return false;
}
/* v7.4.0 相对路径统一解析：相对路径拼当前 wsPath（strip ./，
 * a/../b 在区内归一，.. 穿越工作区明示拒绝）；绝对路径不变；
 * 无 wsPath 时相对路径明示 ERROR，不再按根目录 / 解析。 */
function resolveWsPath(p){
  if(typeof p!=='string'||!p.trim())
    return {error:'路径为空'};
  var raw=p.trim();
  if(raw.charAt(0)==='/')return {path:raw};
  if(!wsPath)
    return {error:'相对路径「'+raw+'」无法解析：尚未选择工作区（先 workshop_select_workspace 或打开应用），未按根目录解析'};
  var stack=[];
  var segs=raw.split('/');
  for(var i=0;i<segs.length;i++){
    var seg=segs[i];
    if(seg===''||seg==='.')continue;
    if(seg==='..'){
      if(!stack.length)
        return {error:'相对路径「'+raw+'」用 .. 穿越工作区，已拒绝未执行'};
      stack.pop();continue;}
    stack.push(seg);}
  var base=String(wsPath).replace(/\/+$/,'');
  return {path:stack.length?base+'/'+stack.join('/'):base};
}
var TOOL_PATH_FIELDS={list_dir:['path'],read_file:['path'],
  write_file:['path'],replace_text:['path'],copy_file:['from','to'],
  move_file:['from','to'],delete_file:['path'],read_hex:['path'],
  install_apk:['path'],compare_apk:['a','b']};
/* 返回 {args}（路径已绝对化副本）或 {error}；list_dir path 可空=工作区根。 */
function normalizeToolPaths(name,args){
  if(name==='apply_edits'){
    var bad='',list=(Array.isArray(args.edits)?args.edits:[]).map(function(e){
      var r=resolveWsPath(e&&e.path);if(r.error)bad=bad||r.error;
      return Object.assign({},e,{path:r.path})});
    return bad?{error:'工具 apply_edits：'+bad}:{args:{edits:list}}}
  var fields=TOOL_PATH_FIELDS[name];
  if(!fields)return {args:args};
  var out={};Object.keys(args).forEach(function(k){out[k]=args[k]});
  for(var i=0;i<fields.length;i++){
    var f=fields[i],v=args[f];
    if((v===undefined||v===null||v==='')&&name==='list_dir'&&f==='path'){
      if(!wsPath)return {error:'list_dir 未给 path 且尚未选择工作区，无法列目录（先选工作区）'};
      out[f]=wsPath;continue;}
    var r=resolveWsPath(v);
    if(r.error)return {error:'工具 '+name+' 参数 '+f+'：'+r.error};
    out[f]=r.path;}
  return {args:out};
}
/* v7.4.0 现场生成当前工作区报告：manifestInfo 校正包名 +
 * analyzeWorkspace 生成 report/reportForWs；在途合并防并发重复。
 * resolve {ok,note}，失败明示原因不假成功。 */
var _reportGenInFlight=null;
function ensureWorkspaceReport(){
  if(report&&reportForWs===wsPath&&!report.error)
    return Promise.resolve({ok:true,note:'已有当前工作区报告'});
  if(!wsPath)return Promise.resolve({ok:false,
    note:'尚未选择工作区，无法生成报告'});
  if(_reportGenInFlight&&_reportGenInFlight.ws===wsPath)
    return _reportGenInFlight.promise;
  var myWs=wsPath;
  var promise=bridgeCall('manifestInfo',[myWs]).then(function(mr){
    var notes=[];
    if(wsPath!==myWs)return {ok:false,note:'工作区已切换，报告生成作废'};
    if(String(mr).indexOf('ERROR')===0)notes.push('manifestInfo 失败：'+String(mr).slice(0,200));
    else{
      try{var d=JSON.parse(mr);
        if(isObj(d)&&d.pkg){
          if(!current)current={name:d.label||d.pkg,pkg:d.pkg,path:'',pkgTrusted:true};
          else{current.pkg=d.pkg;current.pkgTrusted=true;
            if(d.label)current.name=d.label;}
          try{updateTargetBar()}catch(e){}
        }else notes.push('manifestInfo 未返回包名');
      }catch(e){notes.push('manifestInfo 解析失败');}}
    return bridgeCall('analyzeWorkspace',[myWs]).then(function(r){
      if(wsPath!==myWs)return {ok:false,note:'工作区已切换，报告生成作废'};
      if(String(r).indexOf('ERROR')===0)
        return {ok:false,note:notes.concat(['analyzeWorkspace 失败：'+String(r).slice(0,300)]).join('；')};
      var nr=null;try{nr=sanitizeReport(JSON.parse(r))}catch(e){}
      if(!nr||nr.error)
        return {ok:false,note:notes.concat(['分析报告解析失败'+(nr&&nr.error?'：'+nr.error:'')]).join('；')};
      report=nr;reportForWs=myWs;reportRestored=false;
      try{correctPkgFromReport(nr)}catch(e){}
      try{renderReport()}catch(e){}
      try{autosave()}catch(e){}
      return {ok:true,note:notes.join('；')};
    });
  }).then(function(v){
    if(_reportGenInFlight&&_reportGenInFlight.ws===myWs)_reportGenInFlight=null;
    return v;},function(e){
    if(_reportGenInFlight&&_reportGenInFlight.ws===myWs)_reportGenInFlight=null;
    return {ok:false,note:'报告生成异常：'+((e&&e.message)||e)};});
  _reportGenInFlight={ws:myWs,promise:promise};
  return promise;
}
function mcpRemoteExtraCall(name,args){
  if(name==='workshop_status'){
    return Promise.resolve(JSON.stringify({app:'APK AI 工坊',version:APP_VERSION,
      wsPath:wsPath||'',current:current?{name:current.name||'',pkg:knownPkg()||'',pkgTrusted:current.pkgTrusted!==false&&!!knownPkg(),path:current.path||''}:null,
      reportReady:!!(report&&reportForWs===wsPath&&!report.error),
      mcpRemoteEnabled:mcpRemoteEnabledCache,
      toolCount:mcpRemoteToolsList().length,builtinToolCount:mcpRemoteBuiltinTools().length,extraToolCount:MCP_REMOTE_EXTRA_TOOLS.length,aliases:MCP_REMOTE_ALIASES,
      note:wsPath?'':'尚未选择工作区：先 workshop_list_projects 再 workshop_select_workspace，或在手机上打开应用'}));
  }
  if(name==='workshop_list_projects')
    return bridgeCall('listProjects',[]).then(function(r){return String(r)});
  if(name==='workshop_list_apps')
    return bridgeCall('listAppsPage',[String((args&&args.query)||''),
      parseInt(args&&args.offset,10)||0,parseInt(args&&args.limit,10)||50])
      .then(function(r){return String(r).slice(0,60000)});
  if(name==='workshop_select_workspace'){
    var want=String((args&&args.path)||'');
    if(!want)return Promise.resolve('ERROR: path 不能为空');
    return bridgeCall('listProjects',[]).then(function(r){
      var list;try{list=JSON.parse(r)}catch(e){return 'ERROR: 工作区列表解析失败'}
      var arr=Array.isArray(list)?list:(isObj(list)&&Array.isArray(list.projects)?list.projects:[]);
      var hit=null;
      arr.forEach(function(x){if(isObj(x)&&(x.path===want||x.wsPath===want||x.dir===want))hit=x});
      if(!hit)return 'ERROR: 工作区不在已有项目列表内，未选中：'+want+'（先 workshop_list_projects 核对路径）';
      if(want!==wsPath){
        var gate=manualGateReason('远程切换工作区');
        if(gate)return 'ERROR: '+gate+'（未切换，当前仍是 '+(wsPath||'未选择')+'）';
        if(editorDirty)return 'ERROR: 手机上编辑器有未保存修改（'+editPath+'），远程切换会丢失，未切换；请先在手机保存或放弃修改';
        cancelBridgeByOwner('unpack');resetWorkspaceUiState();
      }
      wsPath=want;curDir=want;report=null;reportForWs='';reportRestored=false;
      try{wsGen++;mfGen++}catch(e){}
      current={name:hit.name||hit.pkg||want,pkg:hit.pkg||'',
        path:hit.apkPath||'',pkgTrusted:!!hit.pkg};
      try{renderFiles()}catch(e){}
      try{updateTargetBar()}catch(e){}
      /* v7.4.0：选中即校正包名+生成报告，不再留 pkg 空/暂无报告 */
      return ensureWorkspaceReport().then(function(g){
        var pkg=knownPkg();
        if(!g.ok)return 'PARTIAL 已选中工作区 '+want
          +(pkg?'（'+pkg+'）':'（包名未校正）')
          +'，但报告生成失败：'+g.note
          +'（analyze 将现场重试；grab_logcat/crash_analyze 包名以 status 为准）';
        return 'OK 已选中工作区 '+want+(pkg?'（'+pkg+'）':'')
          +'，报告已生成'+(g.note?'（'+g.note+'）':'');});
    });
  }
  return Promise.resolve('ERROR: 未知远程工具 '+name);
}
/* 远程调用留痕：参数摘要和结果首行，脱敏后进闪退记录 */
function mcpRemoteAudit(name,args,result){
  if(B&&B.flightLogJs)B.flightLogJs('MCP_CALL',aiRedact(name+' '+JSON.stringify(args).slice(0,200)+
    ' -> '+result.split('\n')[0].slice(0,200)))}
function mcpRemoteHandle(message){
  var id=(message&&message.id!==undefined)?message.id:null;
  var method=String((message&&message.method)||'');
  function ok(result){return {jsonrpc:'2.0',id:id,result:result}}
  function err(code,msg){return {jsonrpc:'2.0',id:id,error:{code:code,message:msg}}}
  if(method==='initialize')
    return Promise.resolve(ok({protocolVersion:'2024-11-05',
      capabilities:{tools:{}},
      serverInfo:{name:'apk-ai-studio',version:APP_VERSION}}));
  if(method==='ping')return Promise.resolve(ok({}));
  if(method.indexOf('notifications/')===0)return Promise.resolve(null);
  if(method==='tools/list'){
    var all=mcpRemoteToolsList();
    var prm=isObj(message.params)?message.params:{};
    var off=parseInt(prm.cursor,10);if(!(off>0))off=0;
    var lim=parseInt(prm.limit,10);if(!(lim>0))lim=20;
    lim=Math.min(lim,100);
    var page=all.slice(off,off+lim);
    var res={tools:page};
    if(off+lim<all.length)res.nextCursor=String(off+lim);
    return Promise.resolve(ok(res));
  }
  if(method==='tools/call'){
    var params=isObj(message.params)?message.params:{};
    var name=String(params.name||'');
    if(MCP_REMOTE_ALIASES[name])name=MCP_REMOTE_ALIASES[name];
    var args=isObj(params.arguments)?params.arguments:{};
    if(!name)return Promise.resolve(err(-32602,'tools/call 缺 name'));
    var isExtra=MCP_REMOTE_EXTRA_TOOLS.some(function(t){return t.name===name});
    var known=isExtra||mcpRemoteBuiltinTools().some(function(t){return t.function.name===name});
    if(!known)return Promise.resolve(err(-32602,'未知工具 '+name));
    if(mcpRemoteEnabledCache===false)
      return Promise.resolve(ok({content:[{type:'text',
        text:'ERROR: MCP 远程接入总开关已关闭，未执行'}],isError:true}));
    var remoteGate=(typeof v9SeqRemoteGate==='function')?v9SeqRemoteGate(name,args):'';
    if(remoteGate)
      return Promise.resolve(ok({content:[{type:'text',text:remoteGate}],isError:true}));
    if(name==='ask_user')
      return Promise.resolve(ok({content:[{type:'text',
        text:'ERROR: ask_user 需真人在手机上答，远程调用已拒绝未执行'}],isError:true}));
    var call=isExtra?mcpRemoteExtraCall(name,args):runToolAsync(name,args,null);
    return Promise.resolve(call).then(function(r){
      var text=String(r==null?'':r);
      mcpRemoteAudit(name,args,text);
      return ok({content:[{type:'text',text:text}],
        isError:mcpToolIsError(text,name)});
    },function(e){
      mcpRemoteAudit(name,args,'ERROR: '+((e&&e.message)||e));
      return ok({content:[{type:'text',text:'ERROR: 工具执行失败：'+((e&&e.message)||e)}],isError:true});
    });
  }
  return Promise.resolve(err(-32601,'不支持的方法 '+method));
}
window.__mcpRemoteCall=function(reqId,messageJson){
  var done=false;
  function reply(resp){
    if(done)return;done=true;
    try{if(B&&B.mcpRemoteResult)
      B.mcpRemoteResult(String(reqId),resp===null?'':JSON.stringify(resp))}catch(e){}
  }
  var message;
  try{message=JSON.parse(messageJson)}catch(e){
    reply({jsonrpc:'2.0',id:null,error:{code:-32700,message:'messageJson 解析失败'}});return}
  Promise.resolve().then(function(){return mcpRemoteHandle(message)})
    .then(reply,function(e){
      reply({jsonrpc:'2.0',id:(message&&message.id!==undefined)?message.id:null,
        error:{code:-32603,message:'内部错误：'+((e&&e.message)||e)}})});
};
var mcpRemoteEnabledCache=null; /* null=未知(以Java中继为闸),true/false=已读总开关 */
/* 线程活着不等于轮询成功：连续失败/暂停时按中继真实状态显示异常 */
function mcpRemoteApplyUi(d){
  mcpRemoteEnabledCache=!!d.enabled;
  var bad=!!d.running&&/^轮询失败|暂停轮询/.test(d.status||'');
  var state=!d.enabled?'off':(!d.running?'idle':(bad?'error':'on'));
  var btn=$('mcpRemoteToggleBtn');
  if(btn){btn.textContent=d.enabled
      ?(bad?'远程接入：开（连接异常，点按关闭）':d.running?'远程接入：开（轮询中，点按关闭）':'远程接入：开（未运行，点按关闭）')
      :'远程接入：关（点按开启）';
    btn.setAttribute('data-state',state);
    btn.setAttribute('aria-pressed',d.enabled?'true':'false');}
  var hint=$('mcpRemoteToggleHint');
  if(hint)hint.textContent=d.enabled
    ?(bad?'已开启，但当前收不到远程请求：'+d.status+'。会自动退避重试；检查地址、令牌和网络。'
      :d.running?'已开启：工坊正在轮询中转站，远程请求会执行。点上方按钮立即关闭停轮询。'
               :'已开启但未运行：'+(d.status||'配置不完整')+'。补齐下方地址/令牌保存后恢复。')
    :'已关闭：不轮询、不执行远程请求（排队请求也不执行）。点上方按钮开启恢复轮询。';
  var entry=$('mcpToolEntryState');
  if(entry)entry.textContent='远程接入：'+(d.enabled?(bad?'开（异常）':d.running?'开（轮询中）':'开（未运行）'):'关')
    +' · 点进一键开关';
}
function mcpRemoteSetEnabledUi(want){
  if(!B||!B.mcpRemoteSetEnabled){toast('旧桥无远程接入总开关');mcpRemoteRefresh();return}
  var r=B.mcpRemoteSetEnabled(!!want);
  if(String(r).indexOf('ERROR')===0){toast(r);mcpRemoteRefresh();return}
  try{mcpRemoteApplyUi(JSON.parse(r))}catch(e){}
  toast(want?'MCP 远程接入已开启（恢复轮询）'
            :'MCP 远程接入已关闭（已停轮询，不执行远程请求）');
  mcpRemoteRefresh();
  if(typeof mcpWatchStatus==='function')mcpWatchStatus(pageOn('mcp'));
}
/* 只读本地状态，不联网；只在 MCP 页可见且总开关开着时跑 */
var _mcpWatchTimer=null;
function mcpWatchStatus(on){
  if(_mcpWatchTimer){clearInterval(_mcpWatchTimer);_mcpWatchTimer=null}
  if(on&&mcpRemoteEnabledCache)_mcpWatchTimer=setInterval(function(){if(!document.hidden)mcpRemoteRefresh()},3000);
}
function mcpRemoteToggle(){
  var cur=mcpRemoteEnabledCache;
  if(cur===null&&B&&B.mcpRemoteGet){
    try{cur=!!JSON.parse(B.mcpRemoteGet()).enabled}catch(e){}}
  mcpRemoteSetEnabledUi(!cur);
}
function mcpRemoteRefresh(){
  var el=$('mcpRemoteStatus');if(!el)return;
  if(!B||!B.mcpRemoteGet){el.textContent='旧桥无远程接入（未验证）';return}
  try{
    var d=JSON.parse(B.mcpRemoteGet());
    if($('mcpRemoteUrl')&&document.activeElement!==$('mcpRemoteUrl'))
      $('mcpRemoteUrl').value=d.baseUrl||'';
    if($('mcpRemoteEnabled'))$('mcpRemoteEnabled').checked=!!d.enabled;
    mcpRemoteApplyUi(d);
    el.textContent=(d.status||'已停止')
      +' · 中转站令牌'+(d.hasHubToken?'已保存':'未填（免口令可空）')
      +' · MCP 令牌'+(d.hasMcpToken?'已保存':'未填（必填）')
      +' · 已处理 '+(d.handled||0)+' 个请求'
      +(d.protocol?' · 协议 '+d.protocol:'');
  }catch(e){el.textContent='远程接入状态读取失败'}
}
function mcpRemoteSave(){
  if(!B||!B.mcpRemoteSave){toast('旧桥无远程接入');return}
  var r=B.mcpRemoteSave($('mcpRemoteUrl').value.trim(),
    $('mcpRemoteHubToken').value.trim(),$('mcpRemoteToken').value.trim(),
    false,false,$('mcpRemoteEnabled').checked,3);
  $('mcpRemoteHubToken').value='';$('mcpRemoteToken').value='';
  if(String(r).indexOf('ERROR')===0){toast(r);mcpRemoteRefresh();return}
  toast('远程接入已保存');mcpRemoteRefresh();
}
function mcpRemoteGenToken(){
  var a=new Uint8Array(24);
  (window.crypto||{}).getRandomValues?a&&crypto.getRandomValues(a):a.forEach(function(_,i){a[i]=Math.floor(Math.random()*256)});
  var hex='';a.forEach(function(b){hex+=('0'+b.toString(16)).slice(-2)});
  $('mcpRemoteToken').value='ws-'+hex;
  toast('已生成令牌（点保存生效；保存后把同一令牌给 Eva，勿发公开渠道）');
}
mcpRemoteRefresh();
if(B&&B.mcpRemoteJsReady){try{B.mcpRemoteJsReady()}catch(e){}}
// 性能
function refreshPerf(){
  if(!B)return;
  try{var di=JSON.parse(B.deviceInfo());
    if(isObj(di))$('devInfo').innerHTML=kv('机型',strOr(di.model,'未知'))+kv('系统',strOr(di.android,'未知'))+kv('ABI',strOr(di.abi,'未知'))+
    kv('存储可用',Math.round((+di.storageFreeMB||0)/1024)+' / '+Math.round((+di.storageTotalMB||0)/1024)+' GB')+
    kv('内存可用',(+di.ramFreeMB||0)+' / '+(+di.ramTotalMB||0)+' MB');
    else $('devInfo').textContent='设备信息结构不合法';
  }catch(e){$('devInfo').textContent='设备信息读取失败'}
  try{var p=JSON.parse(B.perfInfo());
    if(!isObj(p))throw new Error('bad perf');
    $('perfInfo').innerHTML=kv('电量',(+p.battery||0)+'%'+(p.charging?'（充电中）':''))+
    kv('运行时间',Math.floor((+p.uptimeMin||0)/60)+' 小时 '+((+p.uptimeMin||0)%60)+' 分')+
    kv('本应用内存',(+p.appMemMB||0)+' MB')+kv('CPU 核心',+p.cores||'?');
  }catch(e){$('perfInfo').textContent='性能信息不可用（旧桥/结构不合法）'}
}
function openWeb(){
  var u=$('webUrl').value.trim();if(!u)return;
  if(!/^https?:\/\//i.test(u))u='https://'+u;
  try{var parsed=new URL(u);if(!parsed.hostname)throw new Error('no host')}
  catch(e){toast('网址不合法');return}
  if(B&&B.openBrowser)B.openBrowser(u);else window.open(u);
}

// ---- v2.7 修复层（覆盖上方旧实现；APP_VERSION 在脚本顶部单一定义） ----
document.querySelectorAll('.appVer').forEach(function(e){e.textContent='v'+APP_VERSION});
window.__toast=function(t){toast(t)};
function trunc(s,n){s=String(s==null?'':s);if(s.length<=n)return s;
  // 保留头尾结论 + 注明总数；read_file 的 offset 提示由其专用逻辑保证不被截掉
  var head=Math.max(0,n-700);
  return s.slice(0,head)+'\n…(已截断：显示前 '+head+' 字 + 末尾 500 字，共 '+s.length+' 字，省略 '+(s.length-head-500)+' 字)\n'+s.slice(-500)}
function toolTimeoutSec(){var n=parseInt(lsGet('apkstudio_tool_timeout')||'60',10);return isNaN(n)?60:Math.max(5,Math.min(3600,n))}
function setToolTimeout(v){
  if(!lsSet('apkstudio_tool_timeout',String(Math.max(5,Math.min(3600,parseInt(v,10)||60))))){
    toast('单工具超时保存失败（存储不可用），仍为 '+toolTimeoutSec()+' 秒');return}
  var tn=$('termTimeoutNote');if(tn)tn.textContent=toolTimeoutSec();
  toast('单工具超时 '+toolTimeoutSec()+' 秒（run_command/终端/工具注册表生效；pack/install 等长工具按规格上限）')}
setTimeout(function(){aiModelsUiLoad();var ht=$('httpTimeout');if(ht)ht.value=httpTimeoutSec();var t=$('toolTimeout');if(t)t.value=toolTimeoutSec();var tn=$('termTimeoutNote');if(tn)tn.textContent=toolTimeoutSec();
  ['ksPath','ksPass','ksAlias','ksKeyPass'].forEach(function(id){var e=$(id);if(e){var pw=/Pass$/.test(id);e.value=lsGet('apkstudio_'+id)||(pw?secretGet(id):'');
    e.onchange=function(){try{if(!pw||!secretPut(id,e.value))lsSet('apkstudio_'+id,e.value)}catch(x){toast('签名密码保存失败：'+x.message)}}}});
},0);
// 流式无数据超时与 MCP 请求总时长，设置 10-600s。模型请求的其余时限见 policy.js aiTimeouts。
function httpTimeoutSec(){var n=parseInt(lsGet('apkstudio_http_timeout')||'90',10);
  return isNaN(n)?90:Math.max(10,Math.min(600,n))}
function setHttpTimeout(v){var n=Math.max(10,Math.min(600,parseInt(v,10)||90));
  if(!lsSet('apkstudio_http_timeout',String(n))){
    toast('HTTP 超时保存失败（存储不可用），仍为 '+httpTimeoutSec()+' 秒');return}
  toast('HTTP 超时 '+n+' 秒（取消后等 Java 确认，宽限到收尾明示未确认，不永久等待）')}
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
    /* 模型请求由 Java 分层计时，这里只兜底：比总期限晚 5 秒 */
    var limitMs=opts.timeouts?opts.timeouts.deadlineMs+5000:(opts.timeoutSec||httpTimeoutSec())*1000;
    var deadline=Date.now()+limitMs;
    var waitTimer=null,graceTimer=null;
    function finish(r){if(settled)return;settled=true;
      if(waitTimer)clearInterval(waitTimer);
      if(graceTimer)clearTimeout(graceTimer);
      if(curId){delete aiCallbacks[curId];r.meta=aiTakeMeta(curId)} /* 迟到回调丢弃，不串话 */
      resolve(r)}
    function armGrace(){
      if(graceTimer||settled)return;
      graceTimer=setTimeout(function(){
        graceTimer=null;
        if(settled)return;
        /* 宽限收尾：Java 未确认终止，明示 unconfirmed，不永久 busy */
        finish({ok:false,status:0,headers:'{}',unconfirmed:true,
          cancelled:cancelRequested,timedOut:timedOut,
          body:cancelRequested
            ?'取消未确认（Java 未在宽限内确认终止，迟到结果已丢弃，未宣称已确认停止）'
            :'HTTP 超时（Java 未在宽限内确认终止，迟到结果已丢弃）'});
      },opts.graceMs||HTTP_GRACE_MS);
    }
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
      startWaitNote(' HTTP 终止');armGrace();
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
        toast('HTTP 超时，正在取消并等 Java 确认…');startWaitNote(' HTTP 超时终止');armGrace();
      },Math.max(1,remain));
      aiCallbacks[id]=function(ok,status,respBody,respHeaders){
        clearTimeout(toTimer);
        if(cancelRequested){finish({ok:false,status:status||0,body:'已取消',headers:respHeaders||'{}',cancelled:true});return}
        if(timedOut){finish({ok:false,status:status||0,body:'HTTP 超时（'+Math.round(limitMs/1000)+' 秒，已取消并确认）',headers:respHeaders||'{}',timedOut:true});return}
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
      if(opts.timeouts&&B.httpOptions)B.httpOptions(id,JSON.stringify(opts.timeouts));
      if(opts.onPhase)aiPhaseHandlers[id]=opts.onPhase;
      try{B.httpPost(curUrl,JSON.stringify(headers||{}),body,id)}
      catch(e){clearTimeout(toTimer);delete aiCallbacks[id];
        finish({ok:false,status:0,body:'HTTP 调用失败：'+e.message,headers:'{}'})}
    }
    attempt();
  });
}
function httpStreamTracked(url,headers,body,opts){
  opts=opts||{}; return new Promise(function(resolve){
    if(!B||!B.httpPostStream){resolve({ok:false,status:0,body:'无流式桥',streamUnsupported:true});return}
    var acc=newStreamAcc(),settled=false,cancelled=false,timedOut=false,got=false,
      id='cb'+(++seq),lastCb=0,idleTimer=null,waitTimer=null,graceTimer=null,
      deadlineTimer=null,deadline=false;
    var idleMs=opts.timeouts?opts.timeouts.idleMs+5000
      :(opts.idleTimeoutSec||opts.timeoutSec||httpTimeoutSec())*1000;
    /* 首个数据到达前按首字节时限等，不用空闲时限 */
    var firstMs=opts.timeouts?opts.timeouts.connectMs+opts.timeouts.writeMs+opts.timeouts.firstByteMs+5000:idleMs;
    function finish(r){if(settled)return;settled=true;
      if(idleTimer)clearTimeout(idleTimer);
      if(deadlineTimer)clearTimeout(deadlineTimer);
      if(waitTimer)clearInterval(waitTimer);
      if(graceTimer)clearTimeout(graceTimer);
      r.deadline=deadline;
      delete streamHandlers[id];r.meta=aiTakeMeta(id);resolve(r)}
    function armGrace(){
      if(graceTimer||settled)return;
      graceTimer=setTimeout(function(){
        graceTimer=null;
        if(settled)return;
        finish({ok:false,status:0,unconfirmed:true,cancelled:cancelled,
          timedOut:timedOut,gotChunk:got,acc:acc,
          body:cancelled
            ?'取消未确认（Java 未在宽限内确认终止，迟到结果已丢弃，未宣称已确认停止）'
            :'流式响应超时（Java 未在宽限内确认终止，迟到结果已丢弃）'});
      },opts.graceMs||HTTP_GRACE_MS);
    }
    function startWaitNote(what){
      if(waitTimer)return;var t0=Date.now();
      waitTimer=setInterval(function(){
        if(settled){clearInterval(waitTimer);return}
        toast('仍在等待 Java 确认'+what+'（已 '+Math.round((Date.now()-t0)/1000)+' 秒），未假停止…');
      },20000);
    }
    /* 无数据超时（非总时长）：每个 chunk 重置，长回答持续输出不被掐；
       超时/取消只发 httpCancel，必须等 Java 终结回调才 settle。 */
    function armIdle(){
      if(idleTimer)clearTimeout(idleTimer);
      idleTimer=setTimeout(function(){
        if(settled||cancelled||timedOut)return;
        timedOut=true;
        if(B.httpCancel)B.httpCancel(id);
        toast('流式响应长时间无数据，正在取消并等 Java 确认…');
        startWaitNote('流式超时终止');armGrace();
      },got?idleMs:firstMs);
    }
    function requestCancel(){
      if(settled||cancelled)return;cancelled=true;
      if(B.httpCancel)B.httpCancel(id);
      startWaitNote('流式终止');armGrace();
    }
    if(opts.onId)opts.onId(id);
    if(opts.registerCancel)opts.registerCancel(requestCancel);
    armIdle();
    if(opts.timeouts)deadlineTimer=setTimeout(function(){
      if(settled||cancelled||timedOut)return;
      timedOut=deadline=true;if(B.httpCancel)B.httpCancel(id);armGrace();
    },opts.timeouts.deadlineMs+5000);
    streamHandlers[id]=function(type,status,data){
      if(type==='chunk'){got=true;armIdle();
        streamAccFeed(acc,String(data||'')+'\n',false);
        var now=Date.now(); if(opts.onDelta&&now-lastCb>120){lastCb=now;opts.onDelta(acc)} return}
      /* 终结回调（done/error/cancelled）才 settle */
      if(timedOut){finish({ok:false,status:status||0,timedOut:true,gotChunk:got,acc:acc,
        body:'流式响应超时（'+Math.round((got?idleMs:firstMs)/1000)+' 秒无数据，已取消并确认）'});return}
      if(cancelled||type==='cancelled'){
        finish({ok:false,status:status||0,body:'已取消',cancelled:true,acc:acc,gotChunk:got});return}
      if(type==='error'){finish({ok:false,status:status||0,body:String(data||''),acc:acc,gotChunk:got});return}
      streamAccFeed(acc,'',true);
      var raw=String(data||'');
      if(raw&&!acc.content&&!acc.toolCalls.filter(Boolean).length){
        var d=null;try{d=JSON.parse(raw)}catch(e){}
        if(d){
          var c=aiChoiceOf(d);
          if(c.error){finish({ok:false,status:status,body:raw,acc:acc,gotChunk:got});return}
          acc.sawChoice=true;
          acc.reasoning+=aiTextOf(c.msg.reasoning_content)||aiTextOf(c.msg.reasoning)||aiTextOf(c.msg.thinking);
          acc.content=aiTextOf(c.msg.content);
          if(Array.isArray(c.msg.tool_calls))acc.toolCalls=c.msg.tool_calls;
          if(c.finishReason)acc.finishReason=c.finishReason;
          acc.sawDone=true; /* 整份 JSON 已校验完整，不是流 */
        }else if(!acc.sawChoice){
          /* 200 纯文本/坏 JSON：保留原文按失败返回，不合成空 choices 报完成 */
          finish({ok:false,status:status,body:raw,acc:acc,gotChunk:got});return;
        }
      }
      if(status<200||status>=300){
        finish({ok:false,status:status,acc:acc,gotChunk:got,
          body:raw||acc.error||acc.badPayload||('HTTP '+status)});return}
      if(acc.error){finish({ok:false,status:status,body:acc.error,acc:acc,gotChunk:got});return}
      var calls=acc.toolCalls.filter(Boolean);
      if(!acc.sawChoice||(!acc.content&&!calls.length)){
        /* 空 SSE/只有 reasoning/坏 payload：失败，不报 Agent 完成 */
        finish({ok:false,status:status,acc:acc,gotChunk:got,
          body:acc.badPayload?('流式响应不是合法 JSON：'+acc.badPayload)
            :(acc.reasoning?'流式响应只有思考过程、无正文与工具调用（不报完成）'
              :'流式空响应：接口未返回任何内容（不报完成）')});return}
      finish({ok:true,status:status,acc:acc,gotChunk:got,
        incomplete:!acc.finishReason&&!acc.sawDone, /* 没有结束标记：可能被中途截断 */
        body:JSON.stringify({choices:[{message:{content:acc.content,tool_calls:calls},finish_reason:acc.finishReason}]})});
    };
    if(opts.timeouts&&B.httpOptions)B.httpOptions(id,JSON.stringify(opts.timeouts));
    if(opts.onPhase)aiPhaseHandlers[id]=opts.onPhase;
    try{B.httpPostStream(url,JSON.stringify(headers||{}),body,id)}
    catch(e){finish({ok:false,status:0,body:'流式调用失败：'+e.message,streamUnsupported:true,acc:acc})}
  });
}
// 异步桥
var bridgeCallbacks={},bridgeCancels={};
/* v9.1.3 阶段2 长任务竞态：每调用唯一 callId + 状态机
 * CREATED→RUNNING→SUCCEEDED/FAILED/CANCELLED/TIMED_OUT，终态只
 * 发生一次（JS 单线程内 settled/state 原子判定）；终态统一幂等
 * 清理 callback/timeout/grace/wait/owner 索引/取消登记。终态 id
 * 进有界墓碑，迟到/重复回调只记诊断、绝不复活任务或闸门。 */
var bridgeTombstones={},bridgeTombstoneOrder=[];
var __bridgeDiag={lateCallback:0,unknownCallback:0,duplicateCancel:0,
  cancelAfterSettle:0,cancelErrors:0,pageDestroyCancels:0};
window.__bridgeDiag=__bridgeDiag;
function bridgeTombstone(id){
  if(bridgeTombstones[id])return;
  bridgeTombstones[id]=1;bridgeTombstoneOrder.push(id);
  if(bridgeTombstoneOrder.length>256)
    delete bridgeTombstones[bridgeTombstoneOrder.shift()];
}
function bridgeSafeCancel(id){
  if(!B||!B.cancelCall)return false;
  try{B.cancelCall(id);return true}
  catch(e){__bridgeDiag.cancelErrors++;
    try{if(B.flightLogJs)B.flightLogJs('BRIDGE','cancelCall 抛错 id='+id+' '+e.message)}catch(_){}
    return false}
}
function setKillForceVisible(show){
  var fb=$('killForceBtn');if(fb)fb.style.display=show?'':'none';
  // 聊天页+终端页两个逃生按钮同步显隐（终端被闸门拦时也能放行）
  try{document.querySelectorAll('.killForceBtn').forEach(function(b){
    b.style.display=show?'':'none'})}catch(e){}
}
function noteUnconfirmedStop(entry){
  stopGateGen++; // 新闸门代次：旧 poll/force 迟到回调一律作废
  stopGateBlocked=true;
  setKillForceVisible(true);
  // v4.4.26：只标未确认、不标 stopped。旧版顺手把 Agent 标停止，
  // 一次后台确认误判就整任务自动中断；现任务暂停等闸门确认后
  // 自动续跑（工具 ERROR 已回模型可重试），用户点停止仍可真停。
  if(entry&&entry.owner&&typeof entry.owner==='object')
    entry.owner.unconfirmedStop=true;
  try{if(B&&B.flightLogJs)B.flightLogJs('GATE','未确认停止闸门触发 method='+
    ((entry&&entry.method)||'?'))}catch(e){}
  toast('未确认停止：进程树可能仍在运行，任务暂停等确认，确认后自动继续');
  pollKillConfirm();
}
function pollKillConfirm(){
  if(!stopGateBlocked)return;
  if(stopGatePolling&&stopGatePollGen===stopGateGen)return;
  // 旧代次 poll 在途不挡新闸门轮询（旧回调回来按代次作废）
  stopGatePolling=true;
  var gen=stopGateGen;stopGatePollGen=gen;
  var stale=function(){ // 代次已变（手工放行/新闸门）：迟到结果不碰 toast/闸门
    if(stopGatePollGen===gen)stopGatePolling=false;
    if(stopGateBlocked)pollKillConfirm();};
  var done=function(){if(gen!==stopGateGen){stale();return}
    stopGatePolling=false;
    if(stopGateBlocked&&!stopGateTimer)
      stopGateTimer=setTimeout(function(){stopGateTimer=null;pollKillConfirm()},1500);};
  try{
    bridgeCall('killConfirmStatus',[],null,{timeoutSec:20,graceSec:2}).then(function(r){
      if(gen!==stopGateGen){stale();return}
      if(String(r).indexOf('CONFIRMED')===0){
        stopGateBlocked=false;
        if(stopGateTimer){clearTimeout(stopGateTimer);stopGateTimer=null}
        stopGatePolling=false;stopGatePollGen=-1;
        setKillForceVisible(false);
        try{if(B&&B.flightLogJs)B.flightLogJs('GATE','闸门放行 '+String(r).slice(0,80))}catch(e){}
        if(String(r).indexOf('CONFIRMED_TIMEOUT')===0)
          toast('未确认停止已超时放行：未确认进程树全灭，可能仍有子进程');
        else if(String(r).indexOf('CONFIRMED_FORCED')===0)
          toast('已手工确认放行：未确认进程树全灭，可能仍有子进程');
        else toast('进程树已确认终止，可以开始下一任务');
        pumpQueue();return;
      }
      done();
    },done);
  }catch(e){done()}
}
function forceKillConfirm(){
  if(!confirm('手工放行未确认停止闸门？进程树未确认全灭，可能仍有子进程在跑。'))return;
  var gen=++stopGateGen; // 作废在途 poll：迟到 CONFIRMED 不得覆盖未确认明示
  bridgeCall('killConfirmForce',[],null,{timeoutSec:10,graceSec:2}).then(function(r){
    if(gen!==stopGateGen)return; // 其间又起了新闸门，旧放行结果不解除新闸门
    toast(String(r));
    if(String(r).indexOf('CONFIRMED')===0){
      stopGateBlocked=false; // 不重置 stopGatePolling：在途 poll 回来时按代次作废并自清
      if(stopGateTimer){clearTimeout(stopGateTimer);stopGateTimer=null}
      setKillForceVisible(false);
      pumpQueue();
    }
  });
}
var BRIDGE_READONLY={rootCheck:1,listApps:1,listProjects:1,listDir:1,readFile:1,readFileRange:1,
  readHex:1,searchWorkspace:1,searchWorkspaceEx:1,dexSearch:1,unifiedSearch:1,dexContext:1,manifestInfo:1,
  arscStrings:1,smaliExport:1,smaliValidate:1,arscEntries:1,arscConsistency:1,analyzeApk:1,analyzeWorkspace:1,logcat:1,snapshotList:1,snapshotChanges:1,snapshotScope:1,
  killConfirmStatus:1,killConfirmForce:1,captureQuery:1,captureRecords:1,captureServerGet:1};
// downloadUpdate 不算修改操作（只下到 cache/updates，不动工作区）：
// 最长 900 秒下载期间保存文件等手工操作不应被锁，见 v3.1.3
var BRIDGE_MUTATING={applyEdits:1,smaliPatch:1,arscEntryEdit:1,arscReplaceAnyLength:1,writeFile:1,replaceText:1,fileOp:1,manifestEdit:1,dexReplace:1,dexReplaceForce:1,
  arscReplace:1,replaceIcon:1,packApk:1,packApkEx:1,packVersion:1,installApk:1,launchApp:1,
  appAction:1,mergeSplits:1,snapshotBegin:1,snapshotRollback:1,snapshotClean:1,
  snapshotCleanLimits:1,installUpdate:1,runShell:1,runShellTimeout:1,runShellSandboxed:1,openWorkspace:1,openWorkspaceSplits:1,
  reopenWorkspace:1,reopenMerge:1,captureExecute:1,captureRevoke:1,captureClearImport:1,captureBundleCreate:1,captureBundleMarkDeleted:1,captureBundleTemplateSave:1,backupCapture:1,backupMark:1,backupRollback:1,backupKeep:1,backupCleanup:1};
function bridgeTimeoutSec(method,args,opts){
  if(opts&&opts.timeoutSec)return opts.timeoutSec;
  if(method==='killConfirmStatus'||method==='killConfirmForce')return 20;
  if(method==='runShellTimeout')return (+(args&&args[2])||toolTimeoutSec())+60;
  /* 沙箱另加复制/哈希/提交时间（大工作区），桥超时不吃命令超时 */
  if(method==='runShellSandboxed')return (+(args&&args[2])||toolTimeoutSec())+600;
  if(method==='packApkEx'||method==='packApk'||method==='installApk'||method==='downloadUpdate')return 900;
  if(method==='openWorkspace'||method==='openWorkspaceSplits'||method==='reopenMerge')return 600;
  if(BRIDGE_MUTATING[method])return 300;
  if(method==='captureQuery')return 120; /* v7.4.0 抓包查询有限时，超时明示不挂死 */
  if(method==='capturePull'||method==='capturePullConfirm')return 300;
  /* 资料包两次上传+回下载最坏超 300 秒，桥超时须盖住 Java 侧
   * 网络超时总和，否则上传成功也被桥判超时未确认进闸门。 */
  if(method==='captureBundleCreate')return 600;
  if(method==='searchWorkspaceEx'||method==='dexSearch'||method==='unifiedSearch'||method==='analyzeApk'||method==='analyzeWorkspace'||method==='smaliExport'||method==='captureLocate'||method==='jadxDecompile'||method==='dexkitQuery'||method==='dexXref'||method==='methodDetail'||method==='dexIndex'||method==='dexContext')return 300;
  return 120;
}
/* 启动期在途合并（v5.0.1）：renderProjects 与恢复存档同时调
 * refreshProjectsAsync 时旧版发两次 listProjects 并行全量遍历，
 * 堆临时冲 235MB。在途期间后续调用只排队回调共用一次结果，
 * 完成后下一次调用照常发新请求（不拿旧缓存冒充新列表）。 */
var _appsInFlight=null;
function refreshAppsAsync(done){
  if(!B){appsState='error';if(done)done();return}
  appsState=apps.length?'ok':'loading';renderApps();
  if(_appsInFlight){if(done)_appsInFlight.push(done);return}
  _appsInFlight=done?[done]:[];
  function done2(){renderApps();
    var cbs=_appsInFlight;_appsInFlight=null;
    cbs.forEach(function(cb){cb()})}
  /* 全表超过桥 200KB 上限会被删尾并带 _truncatedForWebView 哨兵：改走
   * 分页取全，任一页失败按读取失败处理，不拿残缺列表冒充完整。 */
  function pages(acc,off){return bridgeCall('listAppsPage',['',off,100]).then(function(r){
    var d=JSON.parse(r);if(!Array.isArray(d.apps))throw new Error('分页结构不合法');
    acc=acc.concat(d.apps);
    return d.nextOffset>off?pages(acc,d.nextOffset):acc})}
  bridgeCall('listApps',[]).then(function(r){
    var v=JSON.parse(r);if(!Array.isArray(v))throw new Error('应用列表结构不合法');
    return v.some(function(x){return isObj(x)&&x._truncatedForWebView})?pages([],0):v;
  }).then(function(v){apps=sanitizeApps(v);appsState='ok';appsLoadedAt=Date.now();done2()},
    function(){appsState='error';if(apps.length)toast('应用列表刷新失败，仍显示上次结果');done2()});
}
var projectsGen=0;
var _projectsInFlight=null;
function refreshProjectsAsync(done){
  if(!B){if(done)done(projectsCache);return}
  if(_projectsInFlight){if(done)_projectsInFlight.push(done);return}
  var gen=++projectsGen;
  _projectsInFlight=done?[done]:[];
  bridgeCall('listProjects',[]).then(function(r){
    if(gen===projectsGen){
      try{var pv=JSON.parse(r);if(!Array.isArray(pv))throw new Error('bad');
        projectsCache=sanitizeProjects(pv);projectsState='ok'}catch(e){projectsState='error'/* 保留旧缓存，不冒充空 */}
    }
    var cbs=_projectsInFlight;_projectsInFlight=null;
    cbs.forEach(function(cb){cb(projectsCache)});
  });
}
window.__bridgeCallback=function(id,result){
  var entry=bridgeCancels[id];
  if(!entry||entry.settled){
    /* 迟到/重复/未知回调：只记诊断。旧版先按标记触发未确认闸门
     * 再判 entry，终态后的迟到标记会复活闸门误拦下一任务。 */
    if(bridgeTombstones[id])__bridgeDiag.lateCallback++;
    else __bridgeDiag.unknownCallback++;
    return;
  }
  if(typeof result==='string'&&result.indexOf('[[UNCONFIRMED_STOP]]')>=0)
    noteUnconfirmedStop(entry);
  entry.finish(String(result==null?'':result));
};
// owner: 'agent'|'term'|'unpack'|run对象|null。取消/超时只请求 Java 终止，
// 等真实回调或宽限期后才 settle；未确认的修改类调用进未确认停止闸门，不假停止。
function bridgeCall(method,args,owner,opts){
  opts=opts||{};
  return new Promise(function(resolve){
    if(!B||(!B.callAsync&&!B.callAsyncMode)){resolve('ERROR: 无异步桥');return}
    var isRun=!!(owner&&typeof owner==='object');
    var mutating=!!BRIDGE_MUTATING[method];
    if(isRun&&owner.stopped&&method!=='snapshotBegin'){
      resolve('ERROR: 已取消（Agent 已停止，未执行 '+method+'）');return}
    if(mutating&&!isRun&&owner!=='unpack'){
      var gate='';
      if(agentBusyNow())gate='Agent 运行/停止确认中';
      else if(unpackInFlight>0)gate='解包中';
      else if(stopGateBlocked)gate='未确认停止';
      else if(owner!=='term'&&termBusyNow())gate='终端命令运行中';
      else if(manualBusy>0)gate='已有手工修改进行中';
      if(gate){resolve('ERROR: '+gate+'，已拦截手工操作 '+method+'，等当前任务结束再试');return}
    }
    if(mutating&&owner==='unpack'&&(agentBusyNow()||manualBusy>0||termBusyNow())){
      resolve('ERROR: 已有任务进行中，已拦截打开工作区');return}
    var id;
    do{id='bc'+(++seq)+'_'+Date.now()+'_'+
      Math.floor(Math.random()*0xffffffff).toString(36)}
    while(bridgeCancels[id]||bridgeTombstones[id]);
    var kind=isRun?'agent':(owner==='term'?'ui':(owner||'ui'));
    var entry={id:id,owner:owner||'',kind:kind,method:method,mutating:mutating,
      state:'CREATED',cancelRequested:false,cancelReason:'',timedOut:false,
      settled:false,waitTimer:null,timeoutTimer:null,graceTimer:null,
      countedManual:false,cleaned:false,resolve:resolve};
    /* 统一幂等清理：所有终态都走这里，重复调用无副作用。 */
    entry.cleanup=function(){
      if(entry.cleaned)return;entry.cleaned=true;
      if(entry.waitTimer){clearInterval(entry.waitTimer);entry.waitTimer=null}
      if(entry.timeoutTimer){clearTimeout(entry.timeoutTimer);entry.timeoutTimer=null}
      if(entry.graceTimer){clearTimeout(entry.graceTimer);entry.graceTimer=null}
      delete bridgeCallbacks[id];delete bridgeCancels[id];
      bridgeTombstone(id);
      if(isRun){
        if(owner.pendingBridge)delete owner.pendingBridge[id];
        if(owner.currentCallId===id)owner.currentCallId='';
      }else if(owner==='agent'&&typeof agentRun!=='undefined'&&agentRun&&
          agentRun.currentCallId===id)agentRun.currentCallId='';
      if(owner==='term'&&typeof termCallId!=='undefined'&&termCallId===id)
        termCallId='';
      if(entry.countedManual){entry.countedManual=false;
        manualBusy=Math.max(0,manualBusy-1);
        setTimeout(function(){pumpQueue()},0)}
    };
    entry.finish=function(result,terminalState){
      if(entry.settled)return false;
      entry.settled=true; /* 终态认领：此后回调/取消/超时全部落空 */
      entry.state=terminalState||(
        /^ERROR: 已取消/.test(String(result))?'CANCELLED':
        /^ERROR:/.test(String(result))?'FAILED':'SUCCEEDED');
      if(entry.timedOut&&/^ERROR: 已取消/.test(String(result)))
        result='ERROR: '+method+' 超时未确认（已确认取消，操作可能已部分执行；迟到结果将丢弃）';
      entry.cleanup();
      resolve(result);
      return true;
    };
    /* 宽限定时器只武装一次：取消与超时谁先到谁定截止，旧版超时
     * 覆盖 graceTimer 泄漏取消定时器（终态后仍残留）。 */
    entry.armGrace=function(ms,onFire){
      if(entry.settled||entry.graceTimer)return false;
      entry.graceTimer=setTimeout(function(){
        entry.graceTimer=null;
        if(!entry.settled)onFire();
      },ms);
      return true;
    };
    entry.cancel=function(reason){
      if(entry.settled){__bridgeDiag.cancelAfterSettle++;return false}
      if(entry.cancelRequested){__bridgeDiag.duplicateCancel++;return false}
      entry.cancelRequested=true;entry.cancelReason=reason||'user-cancel';
      if(B.cancelCall)bridgeSafeCancel(id); /* 抛错也不能挂死：宽限照常武装 */
      else toast('桥无取消确认 API，等待工具自然结束并回调（不假停止）…');
      var t0=Date.now();
      entry.waitTimer=setInterval(function(){
        if(entry.settled){clearInterval(entry.waitTimer);return}
        toast('仍在等待 Java 确认工具终止（'+method+'，已 '+Math.round((Date.now()-t0)/1000)+' 秒），未假停止，下一任务不会提前开始…');
      },20000);
      /* 取消宽限：Java 永不回调也不能让 Promise/队列永久挂死（长工具
       * 超时可达 900 秒，不能等工具超时才收尾）。宽限到：修改/Agent/
       * 终端/解包进未确认停止闸门，只读直接报错丢弃迟到结果。 */
      var cancelGrace=(opts.graceSec!==undefined?opts.graceSec:15)*1000;
      entry.armGrace(cancelGrace,function(){
        var needGate=mutating||isRun||owner==='term'||owner==='unpack';
        entry.finish('ERROR: 工具取消未确认终止（'+method+'，Java 未在宽限内确认，迟到结果将丢弃）'+
          (needGate?'，已进入未确认停止闸门':''),'CANCELLED');
        if(needGate&&method.indexOf('killConfirm')!==0)noteUnconfirmedStop(entry);
      });
      return true;
    };
    bridgeCallbacks[id]=resolve;
    bridgeCancels[id]=entry;
    if(mutating&&!isRun&&owner!=='unpack'&&owner!=='term'){
      entry.countedManual=true;manualBusy++;}
    if(isRun){
      owner.currentCallId=id;
      if(!owner.pendingBridge)owner.pendingBridge={};
      owner.pendingBridge[id]=entry;
    }else if(owner==='agent'&&agentBusyNow())agentRun.currentCallId=id;
    if(owner==='term')termCallId=id;
    var timeoutSec=bridgeTimeoutSec(method,args,opts);
    entry.timeoutTimer=setTimeout(function(){
      if(entry.settled)return;
      entry.timedOut=true;
      toast('工具超时（'+method+'，'+timeoutSec+' 秒），正在取消并等 Java 确认…');
      bridgeSafeCancel(id); /* 抛错也不能阻止宽限武装（旧版挂死） */
      var grace=(opts.graceSec!==undefined?opts.graceSec:15)*1000;
      entry.armGrace(grace,function(){
        // 宽限期仍无回调：只读调用直接报错丢弃迟到结果；修改/Agent/终端/解包
        // 进未确认停止闸门，确认进程树终止前不启动下一任务。
        var needGate=mutating||isRun||owner==='term'||owner==='unpack';
        entry.finish('ERROR: 工具超时未确认终止（'+method+'，已等 '+
          (timeoutSec+Math.round(grace/1000))+' 秒）'+
          (needGate?'，已进入未确认停止闸门':'，迟到结果将丢弃'),'TIMED_OUT');
        if(needGate&&method.indexOf('killConfirm')!==0)noteUnconfirmedStop(entry);
      });
    },Math.max(1,timeoutSec*1000));
    try{
      /* Agent 任务把任务级 workMode+工作区传给 Java 做注入拦截第二道；
       * 手动 UI 调用传空模式，不受注入拦截限制。旧桥无 callAsyncMode
       * 时回退 callAsync（只有前端拦截，Java 侧不判定）。 */
      var wm=isRun?(owner.workMode||'pack')
        :(owner==='agent'&&typeof agentRun!=='undefined'&&agentRun
          ?(agentRun.workMode||'pack'):'');
      if(B.callAsyncMode)
        B.callAsyncMode(id,method,JSON.stringify(args||[]),kind,wm,
          wm?(typeof wsPath!=='undefined'?wsPath||'':''):'');
      else B.callAsync(id,method,JSON.stringify(args||[]),kind);
      if(!entry.settled)entry.state='RUNNING';
    }
    catch(e){
      /* 同步抛错时 Java 可能已登记：请求取消清登记，迟到回调丢弃 */
      bridgeSafeCancel(id);
      entry.finish('ERROR: 桥调用失败：'+e.message,'FAILED');
    }
  });
}
function cancelBridgeByOwner(owner,reason){
  var n=0;
  Object.keys(bridgeCancels).forEach(function(id){
    var entry=bridgeCancels[id];
    if(entry&&entry.owner===owner&&entry.cancel(reason||'owner-destroy'))n++});
  return n;
}
/* 页面销毁/重载：请求 Java 取消全部在途调用（不误伤的区分靠
 * owner 已在 cancelBridgeByOwner；此处是整页级）。JS 上下文随即
 * 销毁，宽限收尾只对 bfcache 恢复场景有意义。 */
function cancelAllBridgeCalls(reason){
  var n=0;
  Object.keys(bridgeCancels).forEach(function(id){
    var entry=bridgeCancels[id];
    if(entry&&entry.cancel(reason||'page-destroy'))n++});
  __bridgeDiag.pageDestroyCancels+=n;
  return n;
}
if(typeof window!=='undefined'&&window.addEventListener)
  window.addEventListener('pagehide',function(){
    cancelAllBridgeCalls('page-destroy')});
function pendingBridgeCount(owner){
  return Object.keys(bridgeCancels).filter(function(id){return bridgeCancels[id].owner===owner}).length;
}
// 会话自动保存/恢复
var reportRestored=false;
function sanitizeCurrent(v){
  if(!isObj(v))return null;
  var name=strOr(v.name),pkg=strOr(v.pkg),path=strOr(v.path);
  if(!name&&!pkg)return null;
  return {name:name||pkg,pkg:pkg,path:path,fromFile:!!v.fromFile,
    pkgTrusted:v.pkgTrusted!==false,
    splits:Array.isArray(v.splits)?v.splits.filter(function(x){return typeof x==='string'}):[]}}
function sanitizeReport(v){
  if(!isObj(v))return null;
  if(typeof v.error==='string')return {error:v.error};
  if(typeof v.pkg!=='string'&&typeof v.label!=='string')return null;
  ['permissions','warnings','splits','activityNames','serviceNames','receiverNames',
   'providerNames','abiList','certSha256','packerEvidence','soList'].forEach(function(k){
     if(!Array.isArray(v[k]))v[k]=[]});
  if(!Array.isArray(v.largestFiles))v.largestFiles=[];
  if(!Array.isArray(v.dexList))v.dexList=[];
  if(!isObj(v.permissionLevels))v.permissionLevels={};
  return v}
var _autosaveFailAt=0;
function autosave(){
  /* seq 单调递增（恢复时从存档 seq 续，不回退）；partial 只写当前在途半截；
   * promptVersion 用 effective（旧会话未发新消息不盖新戳）。
   * 配额失败：先降级瘦身重试（去报告/历史截尾/半截截尾）并明示，
   * 再失败明示可能丢失，绝不静默假装已保存。返回是否真落盘。 */
  var seq=++persistSeq;
  var payload={
    history:validHistory(chatHistory),savedAt:Date.now(),seq:seq,
    promptVersion:effectivePromptVersion(),
    partial:currentPartial?Object.assign({},currentPartial):null,
    current:current,wsPath:wsPath,
    report:(report&&reportForWs===wsPath&&!report.error)?report:null,
    reportForWs:(report&&reportForWs===wsPath&&!report.error)?reportForWs:''};
  if(lsSet('apkstudio_autosave',JSON.stringify(payload)))return true;
  var slim=Object.assign({},payload,{
    history:payload.history.slice(-10),report:null,reportForWs:'',
    partial:payload.partial?Object.assign({},payload.partial,{
      answer:String(payload.partial.answer||'').slice(-4000)}):null,
    degraded:true});
  if(lsSet('apkstudio_autosave',JSON.stringify(slim))){
    if(Date.now()-_autosaveFailAt>10000){_autosaveFailAt=Date.now();
      toast('自动保存空间不足，已降级保存（不含报告、历史只留最近 10 条）；建议清理旧会话/队列')}
    return true;}
  if(Date.now()-_autosaveFailAt>10000){_autosaveFailAt=Date.now();
    toast('自动保存失败（本机存储配额不足/不可用）：刷新或被杀后对话可能丢失，请先保存会话或清理存储')}
  return false;
}
function refreshRestoredReport(myWs,gen){
  bridgeCall('analyzeWorkspace',[myWs]).then(function(r){
    if(gen!==wsGen||wsPath!==myWs)return;
    if(r.indexOf('ERROR')!==0){
      try{var nr=sanitizeReport(JSON.parse(r));
        if(nr&&!nr.error){report=nr;reportForWs=myWs;reportRestored=false;
          correctPkgFromReport(nr);renderReport();autosave();return}
      }catch(e){}
    }
    // 刷新失败：保留旧报告但明示已过期，不冒充当前报告
    if(report){reportRestored=true;renderReport();
      toast('恢复的报告刷新失败，已标为旧报告，可能已过期')}
  });
}
function correctPkgFromReport(rep){
  if(!rep||typeof rep.pkg!=='string'||!rep.pkg||!current)return;
  if(current.pkg!==rep.pkg||current.pkgTrusted===false){
    current.pkg=rep.pkg;current.pkgTrusted=true;
    if(rep.label)current.name=rep.label;
    updateTargetBar();checkLspScope();
  }
}
var pendingResume=null; /* {id,text,injects,workMode,wsPath} 一次性令牌：
 * sendAgent 只认令牌消费，同文本手工新任务不串话带入旧 injects/模式 */
function resumePendingTask(){
  var t=pendingTask();if(!t){toast('无待恢复任务');return}
  // 先校验再发送、受理成功后才清记录：配置不完整/工作区不对/当前忙时
  // 记录保留（含 injects/workMode），任务不消失、也不在错工作区/错模式执行。
  if(!aiConfigOk()){
    alert('AI 设置不完整，无法重发。待恢复任务记录已保留，补齐设置后点「重新发送」。');return}
  if(t.wsPath&&t.wsPath!==wsPath){
    toast('原任务在工作区 '+t.wsPath+'，当前是 '+(wsPath||'未选择工作区')+
      '；先切回原工作区再重发（防在错区执行），记录已保留');return}
  if(chatBusy()||stopGateBlocked||unpackInFlight>0||manualBusy>0||termBusyNow()||
     (typeof editSaving!=='undefined'&&editSaving)||
     (queueHold&&chatQueue.length)){
    toast('当前有任务/队列未处理，待恢复任务记录已保留（含中途插入与原模式），等空闲后再点重新发送');
    return;}
  /* 恢复原工作模式，不按当前开关换模式执行。持久化失败时 workMode
   * 内存态仍生效；切换后复核，仍不对就保留记录不发送，绝不按 pack
   * 误执行 inject 任务（或反之） */
  if(t.workMode&&(t.workMode==='inject'||t.workMode==='pack')&&t.workMode!==workMode()){
    setWorkMode(t.workMode,true);
    if(workMode()!==t.workMode){
      toast('原任务工作模式恢复失败，待恢复任务记录已保留，未发送');return}
    toast('已恢复原任务工作模式：'+(t.workMode==='inject'?'插件注入（不改包）':'改包'));}
  var injects=Array.isArray(t.injects)
    ?t.injects.filter(function(x){return typeof x==='string'&&x}):[];
  var resumeToken='resume'+(++seq)+'_'+Date.now();
  try{t=ltHydrate(t)}catch(e){toast('任务记录读取失败，未继续：'+e.message);return}
  var ckpt=(typeof validCheckpoint==='function')?validCheckpoint(t):null;
  pendingResume=t.agent?{id:resumeToken,text:t.text,injects:injects,
    workMode:t.workMode||workMode(),wsPath:wsPath,
    checkpoint:ckpt,cl:t.cl||(t.checkpoint&&t.checkpoint.cl),snapId:t.snapId||'',taskId:t.taskId||'',since:t.since||0}:null;
  $('agentMode').checked=!!t.agent;
  $('agentChip').classList.toggle('on',!!t.agent);
  lsSet('apkstudio_agent_mode',t.agent?'1':'0');
  toast(ckpt?('断点恢复：接上第 '+ckpt.step+' 步继续，不从头'+
      (injects.length?'（带回 '+injects.length+' 条中途插入要求）':''))
    :('重新发送上次中断任务'+(injects.length?'（带回 '+injects.length+' 条中途插入要求）':'')+
    '（无断点存档，原任务可能已部分执行，先看快照/文件再确认结果）'));
  var ok=false;
  try{ok=sendChat(t.text,false,resumeToken)}catch(e){ok=false}
  if(!ok){pendingResume=null;toast('重发未被受理，待恢复任务记录已保留');return}
  var started=(typeof activeReq!=='undefined'&&activeReq&&activeReq.text===t.text)||
    (typeof agentRun!=='undefined'&&agentRun&&agentRun.text===t.text);
  if(!started){ /* 只进了队列：令牌不随队列走，清掉防同文本串话；
     * 待恢复记录保留，队列里的纯文本不带 injects/原模式冒充恢复 */
    pendingResume=null;
    toast('重发只进了队列，待恢复记录已保留；等空闲后点重新发送带回插入要求与原模式');return}
  /* 已启动：新在途记录由 sendChat/sendAgent 覆盖写入（含 injects/workMode） */
}
function discardPendingTask(){pendingResume=null;persistPendingTask(null);
  toast('已丢弃上次中断任务记录')}
(function restore(){
  var s=lsJson('apkstudio_autosave',null);
  if(isObj(s)){
    persistSeq=Math.max(persistSeq,+s.seq||0); /* seq 跨重启单调，不回退 */
    var pvRestore=adoptRestoredPromptVersion(s.promptVersion); /* 恢复先判定，后面任何写都不盖新戳 */
    chatHistory=validHistory(s.history);
    /* 迭代7：上次流式半截已节流落盘——恢复时并入历史并标注中断，
     * 随即 autosave 清掉 partial 防下次重复并入；已在历史里则不重复。
     * 半截为空不编造。pendingTask 若与半截同题，清掉防重发重复提问，
     * 用户可直接发「继续」。 */
    var sp=isObj(s.partial)?s.partial:null;
    var rolePartialNote='';
    if(sp&&(sp.kind==='planner'||sp.kind==='reviewer')){
      /* 角色半截隔离：不并入主对话历史冒充主 Agent 回答，只明示并清掉；
       * 明示卡等历史渲染完再追加，否则被 innerHTML 覆盖 */
      rolePartialNote='上次 '+(sp.kind==='planner'?'Planner 规划':'Reviewer 审查')+
        '被中断，半截未当作主 Agent 回答并入历史（不宣称已完成该角色）';
      s.partial=null;s.seq=(+s.seq||0)+1;persistSeq=Math.max(persistSeq,s.seq);
      lsSet('apkstudio_autosave',JSON.stringify(s)); /* promptVersion 原样保留 */
      sp=null;
    }
    if(sp&&typeof sp.text==='string'&&sp.text&&
       typeof sp.answer==='string'&&sp.answer.trim()){
      var lastA=chatHistory.length?chatHistory[chatHistory.length-1]:null;
      var lastU=chatHistory.length>1?chatHistory[chatHistory.length-2]:null;
      var already=lastA&&lastA.role==='assistant'&&lastU&&lastU.role==='user'&&
        lastU.content===sp.text&&lastA.content.indexOf(sp.answer.slice(0,80))===0;
      if(!already){
        chatHistory.push({role:'user',content:sp.text});
        chatHistory.push({role:'assistant',content:sp.answer+
          '\n（此回答上次被中断，以上为已收到的半截文本，未答完；可发送「继续」）'});
        if(chatHistory.length>20)chatHistory=chatHistory.slice(-20);
      }
      var pt0=pendingTask();
      /* chat 半截同题清 pending 防重复提问；agent 半截保留 pending
       * （含快照 id 与重发入口，半截已入历史由用户决定是否重发） */
      if(pt0&&pt0.text===sp.text&&sp.kind!=='agent')persistPendingTask(null);
      clearPartial(null);
      /* 原地更新存档：并入后的 history 写回、partial 清空，其余字段
       * （wsPath/current/report 尚未恢复）原样保留，绝不在恢复早期
       * autosave 把它们写空。seq 递增标明这是更新的一次落盘。 */
      s.history=validHistory(chatHistory);s.partial=null;
      s.seq=(+s.seq||0)+1;persistSeq=Math.max(persistSeq,s.seq);
      /* 不盖新戳：s.promptVersion 原样保留，等用户真发下一条再换 */
      lsSet('apkstudio_autosave',JSON.stringify(s));
    }
    if(chatHistory.length)
      $('chatLog').innerHTML=chatHistory.map(function(m){
        return m.role==='user'?'<div class="chat-me">'+esc(m.content)+'</div>':'<div class="chat-ai md">'+mdLite(m.content)+'</div>'}).join('');
    /* 迭代8：恢复存档提示词版本判定（当前版不打扰，未记录不误报过期） */
    if(rolePartialNote)
      chatSink.html='<div class="queue-item">ℹ️ '+esc(rolePartialNote)+'</div>';
    if(chatHistory.length&&pvRestore.state!=='current')
      chatSink.html='<div class="queue-item">ℹ️ '+esc(pvRestore.note)+'</div>';
    var savedWs=typeof s.wsPath==='string'?s.wsPath:'';
    var savedCurrent=sanitizeCurrent(s.current);
    var savedReport=sanitizeReport(s.report);
    if(savedWs&&B&&savedCurrent){
      var gen=++wsGen;
      // 先异步核对工作区还存在，再恢复目标/报告；不存在不留错位状态
      refreshProjectsAsync(function(ps){
        if(gen!==wsGen)return;
        var exists=ps.some(function(x){return x.path===savedWs});
        if(!exists&&ps.length){
          toast('上次工作区已不存在，未恢复目标（对话历史已恢复）');return}
        wsPath=savedWs;curDir=savedWs;current=savedCurrent;
        report=(savedReport&&s.reportForWs===savedWs)?savedReport:null;
        reportForWs=report?savedWs:'';
        reportRestored=!!report;
        if(report)correctPkgFromReport(report);
        $('wsTitle').textContent=''+((current&&current.name)||'')+' 工作区';
        renderReport();renderFiles();updateTargetBar();manifestLoad(true);
        if(report)refreshRestoredReport(savedWs,gen);
        else refreshRestoredReport(savedWs,gen);
      });
    }
  }
  // 排队消息恢复：显示但不自动发送，等用户点继续（防被杀后重开突然执行）
  var q=lsJson('apkstudio_queue',null);
  if(isObj(q)&&Array.isArray(q.queue)){
    var _qAll=q.queue.filter(function(x){return typeof x==='string'&&x});
    chatQueue=_qAll.slice(0,CHAT_QUEUE_MAX);
    if(_qAll.length>chatQueue.length)
      setTimeout(function(){toast('恢复队列超过上限 '+CHAT_QUEUE_MAX+' 条，只恢复前 '+
        chatQueue.length+' 条，其余 '+(_qAll.length-chatQueue.length)+' 条未恢复（明示不静默）')},600);
    insertHeadCount=Math.max(0,Math.min(chatQueue.length,+q.insertHead||0));
    if(chatQueue.length){queueHold=true;queueHoldReason='上次未发送完';renderQueue()}
  }
  // 在途任务恢复：只提示重发/丢弃，绝不自动重跑（可能已部分执行）
  var pt=pendingTask();
  if(pt){
    if(typeof archiveInterruptedTask==='function')archiveInterruptedTask(pt);
    var ptCkpt=(typeof validCheckpoint==='function')?validCheckpoint(pt):null;
    chatSink.html='<div class="chat-ai">⚠️ 上次任务可能被中断（'+
      esc(new Date(+pt.startedAt||Date.now()).toLocaleString())+'）：'+esc(pt.text.slice(0,200))+
      (pt.text.length>200?'…（共 '+pt.text.length+' 字）':'')+
      (pt.snapId?'\n快照 '+esc(pt.snapId)+'（工作区 '+esc(pt.wsPath||'')+'），可先看变更/回滚':'')+
      (pt.workMode?'\n原工作模式：'+(pt.workMode==='inject'?'插件注入（不改包）':'改包')+'（重发按原模式，不换模式）':'')+
      (Array.isArray(pt.injects)&&pt.injects.length?'\n含 '+pt.injects.length+' 条中途插入要求，恢复时带回':'')+
      (ptCkpt?'\n已保存断点：第 '+ptCkpt.step+' 步 · 工具记录 '+ptCkpt.toolLog.length+
        ' 条，点「继续任务」接上进度不从头（结果未知的工具会先核查）':'')+
      '\n<button class="ghost" onclick="resumePendingTask()">'+(ptCkpt?'继续任务':'重新发送')+'</button> '+
      '<button class="ghost" onclick="discardPendingTask()">丢弃</button></div>';
  }
})();
var _finishReq=finishReq;
finishReq=function(r,how,err){_finishReq(r,how,err);autosave()};
// 目标切换重置提示
var _clearTarget=clearTarget;
clearTarget=function(){if(_clearTarget()===false)return;chatHistory=[];lastDex='';rawLog='';rawLogPkg='';reportRestored=false;autosave();toast('已清除目标，对话上下文已重置')};

// 编辑器重置/dirty 确认（切工作区共用）
var saveSeq=0,activeSaveSeq=0; // 保存代次：切文件/工作区后旧保存回调不碰新状态
function resetEditorState(){
  fileGen++;editLoadSeq++;editLoading=false;saveSeq++; // 作废在途保存的 UI 代次（回调只报结果+刷新按钮，不碰新状态）
  // 不清 editSaving：保存还在途时切走再存新文件就是双存竞态；
  // 等那次保存回调按代次自己清（activeSaveSeq 对上才清）。
  editPath='';editorDirty=false;editNext=0;editTotal=0;hexOffset=0;hexTotal=0;hexEnd=0;editBase=null;editRaw='';editStale=false;
  setEditMode('none');
  var ec=$('editorCard');if(ec)ec.style.display='none';
  var ed=$('editor');if(ed)ed.value='';refreshEditorView();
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
  report=null;reportForWs='';reportRestored=false;lastDex='';rawLog='';rawLogPkg='';rawLogTruncated=false;
  if(typeof stopLogTailUi==='function')stopLogTailUi();
  if(typeof lastSnapId!=='undefined'){lastSnapId='';lastSnapWs=''}
  mfOrig=null;mfClearInputs();
  var mfi=$('mfInfo');if(mfi)mfi.textContent='先打开工作区';
  var mfr=$('mfResult');if(mfr)mfr.textContent='';
  var dx=$('dexOut');if(dx)dx.style.display='none';
  var ao=$('arscOut');if(ao)ao.style.display='none';
  lastPackPath='';var pa=$('packActions');if(pa)pa.style.display='none';
  resetEditorState();renderReport();
}
// 打开工作区走异步 + split + 合并选项
var openingKey='';
function openWorkspace(apkPath,pkg,name,curObj){
  if(!B)return;
  var key=apkPath+'|'+pkg;
  if(unpackInFlight>0&&openingKey===key){toast('正在打开这个工作区，别重复点');return}
  var gate='';
  if(agentBusyNow())gate='Agent 运行/停止确认中，先停止并等确认结束再切换工作区';
  else if(stopGateBlocked)gate='未确认停止，确认终止前不能切换工作区';
  else if(manualBusy>0)gate='手工修改进行中，等它完成再切换工作区';
  else if(termBusyNow())gate='终端命令运行中，先停止或等它结束再切换工作区';
  if(gate){toast(gate);return}
  if(!confirmDiscardEditor('切换工作区'))return;
  cancelBridgeByOwner('unpack');
  // 解包失败恢复打开前的完整状态（含编辑器/报告/日志/打包产物），不留错位；
  // 成功前不改 current/wsPath，界面始终指向旧工作区。
  var prev={wsPath:wsPath,curDir:curDir,current:current,report:report,
    reportForWs:reportForWs,reportRestored:reportRestored,lastDex:lastDex,
    rawLog:rawLog,rawLogPkg:rawLogPkg,lastPackPath:lastPackPath,
    editPath:editPath,editMode:editMode,editorDirty:editorDirty,
    editorValue:$('editor').value,editBase:editBase,editNext:editNext,editTotal:editTotal,
    wsTitle:$('wsTitle').textContent};
  function restorePrev(msg){
    wsPath=prev.wsPath;curDir=prev.curDir;current=prev.current;
    report=prev.report;reportForWs=prev.reportForWs;reportRestored=prev.reportRestored;
    lastDex=prev.lastDex;rawLog=prev.rawLog;rawLogPkg=prev.rawLogPkg;
    lastPackPath=prev.lastPackPath;
    $('wsTitle').textContent=prev.wsTitle;
    if(prev.editPath){
      editPath=prev.editPath;editBase=prev.editBase;editNext=prev.editNext;editTotal=prev.editTotal;
      editorDirty=prev.editorDirty;$('editor').value=prev.editorValue;refreshEditorView();
      $('editorCard').style.display='block';
      $('editorTitle').textContent=prev.editPath.split('/').pop()+(editorDirty?' ●未保存':'');
      setEditMode(prev.editMode);
      $('editorHint').textContent=prev.editPath+' · 已恢复打开前编辑状态';
    }
    renderReport();renderFiles();updateTargetBar();manifestLoad(true);autosave();
    toast(msg+(prev.wsPath?'（已恢复原工作区 '+prev.wsPath+'）':'（未打开任何工作区）'));
  }
  var gen=++wsGen;mfGen++;
  resetWorkspaceUiState();
  toast('正在打开工作区，解包中…');
  var splits=(curObj&&curObj.splits)||[];
  var useSplits=splits.length>0||!!(curObj&&curObj.fromFile);
  unpackInFlight++;openingKey=key;
  var unpackDone=false;
  function doneUnpack(){if(unpackDone)return;unpackDone=true;unpackInFlight--;
    if(openingKey===key)openingKey='';pumpQueue()}
  bridgeCall(useSplits?'openWorkspaceSplits':'openWorkspace',
    useSplits?[apkPath,pkg,JSON.stringify(splits),false]:[apkPath,pkg],'unpack').then(function(r){
    if(gen!==wsGen){doneUnpack();return}
    if(String(r).indexOf('ERROR')===0){restorePrev(r);doneUnpack();return}
    if(String(r).indexOf('STALE')===0){
      var parts=r.split('\n');
      var choice=confirm((parts[2]||'源 APK 已变化')+'。\n确定=保留修改并更新未改文件（合并）；取消=用旧工作区继续。\n如需完全重解包，删工作区后重开。');
      if(gen!==wsGen){doneUnpack();return}
      if(choice){
        bridgeCall('reopenMerge',[apkPath,pkg],'unpack').then(function(r2){
          if(gen!==wsGen){doneUnpack();return}
          if(String(r2).indexOf('ERROR')===0){restorePrev(r2);doneUnpack();return}
          var p2=r2.split('\n');
          try{finishOpen(p2[0],apkPath,name,gen,curObj);toast(p2[1]||'已合并')}finally{doneUnpack()}
        });return;
      }
      r=parts[1];
    }
    if(!r||String(r).indexOf('/')!==0){restorePrev('ERROR: 打开工作区返回不合法：'+String(r).slice(0,160));doneUnpack();return}
    try{finishOpen(r,apkPath,name,gen,curObj)}finally{doneUnpack()}
  });
}
function finishOpen(r,apkPath,name,gen,curObj){
  if(gen!==undefined&&gen!==wsGen)return;
  wsPath=r;curDir=r;report=null;reportForWs='';reportRestored=false;
  if(curObj)current=sanitizeCurrent(curObj)||curObj;
  $('wsTitle').textContent=''+name+' 工作区';
  renderReport();
  var myGen=wsGen,myWs=r;
  bridgeCall('analyzeApk',[apkPath]).then(function(rep){
    if(myGen!==wsGen||wsPath!==myWs)return;
    if(String(rep).indexOf('ERROR')===0){
      report={error:String(rep).replace(/^ERROR:\s*/,'')+'（工作区已打开，但未分析，不要当完整报告）'};reportForWs=''}
    else{
      try{report=sanitizeReport(JSON.parse(rep))}catch(e){report=null}
      if(!report)report={error:'分析结果解析失败（工作区已打开，但未分析）'};
      reportForWs=report&&!report.error?myWs:'';
      if(report&&!report.error)correctPkgFromReport(report);
    }
    renderReport();manifestLoad(true);autosave();
  });
  renderFiles();renderProjects();updateTargetBar();autosave();checkLspScope();
  if(returnToChat){returnToChat=false;switchPage('chat');toast('已设为分析目标：'+name)}
  else{switchPage('files');toast('工作区已打开')}
}
function openProject(path,name){
  var gate='';
  if(agentBusyNow())gate='Agent 运行/停止确认中，先停止并等确认结束再切换工作区';
  else if(unpackInFlight>0)gate='解包中，等落盘完再切换工作区';
  else if(stopGateBlocked)gate='未确认停止，确认终止前不能切换工作区';
  else if(manualBusy>0)gate='手工修改进行中，等它完成再切换工作区';
  else if(termBusyNow())gate='终端命令运行中，先停止或等它结束再切换工作区';
  if(gate){toast(gate);return}
  if(wsPath===path){switchPage(returnToChat?'chat':'files');returnToChat=false;return}
  if(!confirmDiscardEditor('切换工作区'))return;
  cancelBridgeByOwner('unpack');
  var gen=++wsGen;mfGen++;
  wsPath=path;curDir=path;
  // 目录名不等于包名（可改名）：包名先标未知，分析/Manifest 回来后校正
  current={name:name,pkg:name,path:'',pkgTrusted:false};
  resetWorkspaceUiState();
  $('wsTitle').textContent=''+name+' 工作区';
  renderFiles();updateTargetBar();manifestLoad(true);autosave();
  bridgeCall('analyzeWorkspace',[path]).then(function(r){
    if(gen!==wsGen||wsPath!==path)return;
    if(String(r).indexOf('ERROR')!==0){
      try{report=sanitizeReport(JSON.parse(r))}catch(e){report=null}
      if(!report)report={error:'分析结果解析失败'};
      reportForWs=report&&!report.error?path:'';
      if(report&&!report.error)correctPkgFromReport(report);
      renderReport();autosave();return;
    }
    if(String(r).indexOf('未知异步方法')<0){
      report={error:String(r).replace(/^ERROR:\s*/,'')};reportForWs='';renderReport();return}
    bridgeCall('manifestInfo',[path]).then(function(r2){
      if(gen!==wsGen||wsPath!==path)return;
      if(String(r2).indexOf('ERROR')===0){
        report={error:String(r2).replace(/^ERROR:\s*/,'')};reportForWs='';renderReport();return}
      var d;try{d=JSON.parse(r2)}catch(e){report={error:'Manifest 解析失败'};renderReport();return}
      if(!isObj(d)){report={error:'Manifest 结构不合法'};reportForWs='';renderReport();return}
      var comps=Array.isArray(d.components)?d.components:[];
      function names(t){return comps.filter(function(c){return isObj(c)&&c.type===t})
        .map(function(c){return strOr(c.name)}).filter(Boolean)}
      report={pkg:strOr(d.pkg)||name,label:strOr(d.label),versionName:strOr(d.versionName),
        versionCode:(d.versionCode===undefined?'':d.versionCode),
        permissions:Array.isArray(d.permissions)?d.permissions.filter(function(x){return typeof x==='string'}):[],
        entryActivity:strOr(d.entryActivity),
        applicationClass:strOr(d.applicationClass),debuggable:!!d.debuggable,
        allowBackup:!!d.allowBackup,framework:'（工作区部分报告）',degraded:true,splits:[],splitsSource:'unknown',manifestSplit:null,
        warnings:['降级报告：当前桥无 analyzeWorkspace，仅由 Manifest 重新分析；框架/加固/证书/文件统计/split 未重新统计（未分析），不要当完整报告'],
        activityNames:names('activity'),serviceNames:names('service'),
        receiverNames:names('receiver'),providerNames:names('provider'),
        dexCount:'?',soCount:'?'};
      report.activities=report.activityNames.length;report.services=report.serviceNames.length;
      report.receivers=report.receiverNames.length;report.providers=report.providerNames.length;
      reportForWs=path;
      correctPkgFromReport(report);
      renderReport();updateTargetBar();autosave();
    });
  });
  if(returnToChat){returnToChat=false;switchPage('chat');toast('已设为分析目标：'+name)}
  else switchPage('files');
}
// 项目列表带大小/快照/重命名/删除
function renderProjects(cachedOnly){
  if(!B)return;
  var pl=$('projectList');
  function draw(ps){
    renderIncremental(pl,ps,function(p){var row=document.createElement('div');row.className='app-row';
      row.innerHTML='<div class="app-ico">'+icon('folder')+'</div><div class="grow"><b></b><span class="pkg"></span></div><button class="ghost lp-mini">改名</button><button class="ghost lp-mini">删</button>';
      row.querySelector('b').textContent=p.name;
      row.querySelector('.pkg').textContent=fmtSize(p.size||0)+' · 快照 '+(p.snapshots||0)+' · '+p.path;
      row.querySelector('.app-ico').onclick=function(){openProject(p.path,p.name)};
      row.querySelector('.grow').onclick=function(){openProject(p.path,p.name)};
      var btns=row.querySelectorAll('button');
      btns[0].onclick=function(){renameProject(p.path)};
      btns[1].onclick=function(){deleteProject(p.path)};
      return row},ps.length?'':projectsStateHtml(''),'projects');
  }
  draw(projectsCache);
  if(!cachedOnly)refreshProjectsAsync(draw);
}
function remapWsPath(oldPath,newPath){
  function remap(x){return x===oldPath?newPath:
    (x&&x.indexOf(oldPath+'/')===0?newPath+x.slice(oldPath.length):x)}
  wsPath=remap(wsPath);curDir=remap(curDir);editPath=remap(editPath);
  if(reportForWs)reportForWs=remap(reportForWs);
  lastPackPath=remap(lastPackPath);
  if(typeof lastSnapWs!=='undefined')lastSnapWs=remap(lastSnapWs);
  if(typeof iconWs!=='undefined')iconWs=remap(iconWs);
  if(current&&current.path)current.path=remap(current.path);
}
function renameProject(path){
  var gate=manualGateReason('改工作区名');if(gate){toast(gate);return}
  var n=prompt('新工作区名');if(!n)return;n=n.trim();if(!n)return;
  return guardOnce('renameProject:'+path,function(){
    var r=String(B.renameProject(path,n));
    if(r.indexOf('OK ')===0){
      var newPath=r.slice(3).trim();
      migrateProjectStore(path,newPath);
      var wasCurrent=wsPath===path||wsPath.indexOf(path+'/')===0;
      if(wasCurrent){
        remapWsPath(path,newPath);
        var newName=newPath.split('/').pop();
        $('wsTitle').textContent=''+newName+' 工作区';
        if(editPath)$('editorHint').textContent=editPath+' · 工作区已改名，编辑路径已同步';
        updateTargetBar();renderFiles();manifestLoad(true);autosave();
        toast('工作区已改名，当前状态已同步到 '+newPath);
      }else toast('工作区已改名：'+newPath);
    }else toast(r.slice(0,200));
    renderProjects();renderDrawerProjects();
  },'改名');
}
function deleteProject(path){
  var gate=manualGateReason('删工作区');if(gate){toast(gate);return}
  if(path===wsPath&&!confirmDiscardEditor('删除当前工作区'))return;
  if(!confirm('删除工作区 '+path+'？'))return;
  return guardOnce('deleteProject:'+path,function(){
    var r=String(B.deleteProject(path));
    if(r.indexOf('OK')===0||r.indexOf('PARTIAL')===0)clearProjectStore(path);
    toast(r.slice(0,200));
    if(path===wsPath&&(r.indexOf('OK')===0||r.indexOf('PARTIAL')===0)){
      editorDirty=false;clearTarget();
    }
    renderProjects();renderDrawerProjects();
  },'删除工作区');
}
// 文件列表排序+修改标记（异步 listDir，不卡界面；代次防串目录）
var filesGen=0;
function renderFiles(){
  if(!B||!curDir)return;
  var myDir=curDir,myWs=wsPath,gen=++filesGen;
  var rel=myDir===myWs?'':myDir.slice(myWs.length);
  var cr=$('crumb');cr.innerHTML='';
  var rootSpan=document.createElement('span');rootSpan.textContent='工作区';
  rootSpan.onclick=function(){goDir(wsPath)};cr.appendChild(rootSpan);
  cr.appendChild(document.createTextNode(rel));
  if(myDir!==myWs){var up=document.createElement('span');up.textContent='　⬆ 上一级';
    up.onclick=function(){goUp()};cr.appendChild(up)}
  var fl=$('fileList');
  if(!curFiles.length)fl.innerHTML=stateHtml('loading','目录加载中…');
  bridgeCall('listDir',[myDir]).then(function(r){
    if(gen!==filesGen||curDir!==myDir)return;
    if(String(r).indexOf('ERROR')===0){fl.innerHTML=stateHtml('error','目录读取失败：'+r,'renderFiles()');curFiles=[];return}
    var files;try{files=JSON.parse(r)}catch(e){fl.textContent='目录列表解析失败（不是空目录）';return}
    if(!Array.isArray(files)){fl.textContent='目录列表结构不合法（不是空目录）';return}
    var omitted=0;files.forEach(function(f){if(isObj(f)&&f._truncatedForWebView)omitted=+f._omitted||0});
    files=files.filter(function(f){return isObj(f)&&typeof f.name==='string'&&typeof f.path==='string'})
      .map(function(f){return {name:f.name,path:f.path,dir:!!f.dir,size:+f.size||0,
        mtime:+f.mtime||0,modified:!!f.modified}});
    curFiles=files;
    var sort=($('fileSort')||{}).value||'name';
    files.sort(function(a,b){
      if(a.dir!==b.dir)return a.dir?-1:1;
      if(sort==='size')return (b.size||0)-(a.size||0);
      if(sort==='mtime')return (b.mtime||0)-(a.mtime||0);
      return a.name.toLowerCase()<b.name.toLowerCase()?-1:1});
    var head=omitted?'<div class="small warn-text">目录过大，桥返回省略了 '+omitted+' 项，下面不是完整列表；可用终端或搜索定位</div>'
      :(files.length?'':stateHtml('empty','空目录'));
    renderIncremental(fl,files,function(f){
      var row=document.createElement('div');row.className='file-row';
      row.innerHTML='<div class="file-ico"></div><div class="nm"></div><div class="sz"></div><span class="more" aria-label="文件操作">⋯</span>';
      row.querySelector('.file-ico').innerHTML=icon(fileIcon(f));
      row.querySelector('.nm').textContent=f.name;
      if(f.modified){var bd=document.createElement('span');bd.className='badge warn';bd.textContent='已改';row.querySelector('.nm').appendChild(bd)}
      row.querySelector('.sz').textContent=f.dir?'':fmtSize(f.size);
      row.onclick=function(){openFile(f.path,f.dir)};
      row.lastChild.onclick=function(e){e.stopPropagation();fileMenu(f.path)};
      return row},head,myDir+'|'+sort);
  });
}
function markEditorStale(reason){
  if(!editPath)return;
  editStale=true;
  $('editorHint').textContent=editPath+' · ⚠️ '+(reason||'文件可能已被外部修改')+
    '，保存前会与磁盘比对；建议重新打开确认';
}
// 打开文件：图片预览/二进制 hex/分段文本。非完整文本一律禁用保存，防截断写回。
var editNext=0,editTotal=0;
function editorHintText(extra){
  return editPath+' · 共 '+fmtSize(editTotal)+' · 已加载 '+fmtSize(editNext)+
    (editMode==='text-partial'?' · ⚠️ 未完整加载，只读且保存已禁用（加载全部后才能编辑保存，不会截断原文件）':'')+(extra||'');
}
function refreshLoadBtns(truncated){
  $('loadMoreBtn').style.display=truncated?'':'none';
  $('loadAllBtn').style.display=truncated?'':'none';
  $('loadMoreBtn').disabled=editLoading;
  $('loadAllBtn').disabled=editLoading;
  $('loadMoreBtn').textContent=editLoading?'加载中…':'加载下一段';
  $('loadAllBtn').textContent=editLoading?'加载中…':'加载全部（完整后才能保存）';
}
function validRange(d,expected,expectedTotal){
  if(!isObj(d)||typeof d.content!=='string')return '分段结构不合法';
  if(!Number.isFinite(+d.next)||!Number.isFinite(+d.total))return '分段缺少 next/total';
  if(d.offset!==undefined&&+d.offset!==expected)
    return '分段起始字节不一致（期望 '+expected+'，实际 '+d.offset+'），文件可能已被修改，已停止拼接';
  if(expectedTotal!==undefined&&expectedTotal>0&&+d.total!==expectedTotal)
    return '文件大小已变化（'+expectedTotal+' → '+d.total+'），文件已被外部修改，已停止拼接，请重新打开';
  if(+d.next<expected||+d.next>+d.total)return '分段 next 不合法';
  if(d.truncated&&+d.next<=expected)return '分段无进展';
  return ''}
function loadHexPage(path,offset,gen){
  if(editLoading)return;
  editLoading=true;var token=++editLoadSeq;setEditMode('hex');
  $('editorHint').textContent=path+' · hex 加载中（偏移 '+offset+'）…';
  bridgeCall('readHex',[path,offset,HEX_PAGE]).then(function(h){
    if(token!==editLoadSeq||gen!==fileGen||editPath!==path)return;
    editLoading=false;
    h=String(h||'');
    if(h.indexOf('ERROR')===0){$('editor').value=h;setEditMode('error');refreshEditorView();
      $('editorHint').textContent=path+' · hex 读取失败';return}
    $('editor').value=h;refreshEditorView();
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
  if(editLoading&&editPath===path){toast('文件加载中，别重复点');return}
  if(!confirmDiscardEditor('切换文件'))return;
  saveSeq++; // 切文件同样作废在途保存代次（openFile 不走 resetEditorState，补清在此）
  var gen=++fileGen;
  editLoadSeq++;editLoading=false;
  var ln=path.toLowerCase();
  editPath=path;editNext=0;editTotal=0;hexOffset=0;hexTotal=0;hexEnd=0;
  editBase=null;editStale=false;setEditMode('loading');
  $('editorCard').style.display='block';
  $('editorTitle').textContent=path.split('/').pop();
  $('imgPreview').innerHTML='';refreshLoadBtns(false);
  $('hexPrevBtn').style.display='none';$('hexNextBtn').style.display='none';
  editorDirty=false;$('editor').oninput=function(){markDirty();syncEditorGutter()};$('editor').value='加载中…';refreshEditorView();
  $('editorHint').textContent=path+' · 加载中…';
  if(/\.(png|jpe?g|webp|gif)$/.test(ln)){
    var url=String(B.imageDataUrl(path)||'');
    if(gen!==fileGen)return;
    if(url.indexOf('data:')===0)$('imgPreview').innerHTML='<img src="'+url+'" style="max-width:100%;border-radius:12px">';
    else $('imgPreview').textContent=url;
    $('editor').value='（图片预览，只读，不能保存）';setEditMode('image');refreshEditorView();
    $('editorHint').textContent=path+' · 图片预览（只读）';
    return;
  }
  if(ln.endsWith('androidmanifest.xml')){
    $('editor').value='（二进制 AXML，只读预览，不能文本保存。用 Manifest 结构化编辑）';refreshEditorView();
    setEditMode('manifest');$('editorHint').textContent=path+' · Manifest 预览（只读）';
    switchPage('analysis');manifestLoad();return;
  }
  editLoading=true;var token=++editLoadSeq;
  bridgeCall('readFileRange',[path,0,65536]).then(function(r){
    if(token!==editLoadSeq||gen!==fileGen||editPath!==path)return;
    editLoading=false;
    if(String(r).indexOf('ERROR')===0){loadHexPage(path,0,gen);return}
    var d;try{d=JSON.parse(r)}catch(e){setEditMode('error');$('editor').value=String(r);refreshEditorView();return}
    var bad=validRange(d,0);
    if(bad){setEditMode('error');$('editor').value='ERROR: '+bad;refreshEditorView();
      $('editorHint').textContent=path+' · 读取校验失败';return}
    editRaw=d.content;$('editor').value=editRaw;editNext=+d.next;editTotal=+d.total;refreshEditorView();
    editBase=d.truncated?null:editRaw;
    setEditMode(d.truncated?'text-partial':'text-full');
    refreshLoadBtns(d.truncated);
    $('editorHint').textContent=editorHintText();
    $('editorCard').scrollIntoView({behavior:'smooth'});
  });
}
// 分段加载：在途守卫 + offset/total 版本校验，双击/外部改文件不拼接不同版本
function loadMoreFile(){
  if(editMode!=='text-partial'||editLoading)return;
  var gen=fileGen,path=editPath,expected=editNext,expectedTotal=editTotal;
  editLoading=true;var token=++editLoadSeq;refreshLoadBtns(true);
  bridgeCall('readFileRange',[path,expected,65536]).then(function(r){
    if(token!==editLoadSeq||gen!==fileGen||editPath!==path)return;
    editLoading=false;
    if(editNext!==expected){refreshLoadBtns(editMode==='text-partial');return}
    if(String(r).indexOf('ERROR')===0){toast(r);refreshLoadBtns(true);return}
    var d;try{d=JSON.parse(r)}catch(e){toast('分段解析失败');refreshLoadBtns(true);return}
    var bad=validRange(d,expected,expectedTotal);
    if(bad){toast(bad);editStale=true;refreshLoadBtns(true);
      $('editorHint').textContent=editorHintText(' · ⚠️ '+bad);return}
    editRaw+=d.content;$('editor').value=editRaw;editNext=+d.next;editTotal=+d.total;refreshEditorView();
    if(!d.truncated)editBase=editRaw;
    setEditMode(d.truncated?'text-partial':'text-full');
    refreshLoadBtns(d.truncated);
    $('editorHint').textContent=editorHintText();
  });
}
function loadAllFile(){
  if(editMode!=='text-partial'||editLoading)return;
  if(editTotal>5*1024*1024&&!confirm('文件共 '+fmtSize(editTotal)+'，全部加载进编辑器可能卡顿，确定？'))return;
  var gen=fileGen,path=editPath,expectedTotal=editTotal;
  editLoading=true;var token=++editLoadSeq;refreshLoadBtns(true);
  $('editorHint').textContent=path+' · 加载全部中…';
  /* 分段只进内存，结束或中途失败时一次性写编辑器：逐段写会让每段都
   * 重排全文、重数行号，耗时随文件大小平方增长。 */
  function flush(){$('editor').value=editRaw;refreshEditorView()}
  (function step(){
    if(token!==editLoadSeq||gen!==fileGen||editPath!==path)return;
    if(editMode!=='text-partial'){editLoading=false;refreshLoadBtns(false);
      $('editorHint').textContent=editorHintText();return}
    var expected=editNext;
    bridgeCall('readFileRange',[path,expected,65536]).then(function(r){
      if(token!==editLoadSeq||gen!==fileGen||editPath!==path)return;
      if(editNext!==expected){editLoading=false;flush();refreshLoadBtns(editMode==='text-partial');return}
      if(String(r).indexOf('ERROR')===0){editLoading=false;flush();toast(r);
        refreshLoadBtns(true);$('editorHint').textContent=editorHintText();return}
      var d;try{d=JSON.parse(r)}catch(e){editLoading=false;flush();toast('分段解析失败');refreshLoadBtns(true);return}
      var bad=validRange(d,expected,expectedTotal);
      if(bad){editLoading=false;flush();toast(bad);editStale=true;refreshLoadBtns(true);
        $('editorHint').textContent=editorHintText(' · ⚠️ '+bad);return}
      editRaw+=d.content;editNext=+d.next;editTotal=+d.total;
      if(d.truncated){$('editorHint').textContent=editorHintText(' · 加载中…');step()}
      else{editBase=editRaw;flush();setEditMode('text-full');
        editLoading=false;refreshLoadBtns(false);
        $('editorHint').textContent=editorHintText()}
    });
  })();
}
function saveFile(){
  if(editSaving){toast('上一份文件还在保存中，等它完成再保存（防双存竞态）');return}
  if(!editPath)return;
  if(!editFullyLoaded()){toast('当前是'+(editMode==='text-partial'?'部分加载（只读）':'只读预览')+'，保存已禁用，避免截断/写坏原文件');return}
  var gate='';
  if(agentBusyNow())gate='Agent 运行中';
  else if(unpackInFlight>0)gate='解包中';
  else if(stopGateBlocked)gate='未确认停止';
  else if(termBusyNow())gate='终端命令运行中';
  else if(manualBusy>0)gate='已有手工修改进行中';
  if(gate){toast(gate+'，已拦截保存，等当前任务结束再保存');return}
  var path=editPath,shown=$('editor').value,base=editBase,snapshot=restoreEol(base,shown);
  var mySave=++saveSeq;activeSaveSeq=mySave;
  editSaving=true;setEditMode(editMode);
  function doneSaving(){
    if(activeSaveSeq===mySave){activeSaveSeq=0;editSaving=false}}
  function doWrite(){
    bridgeCall('writeFile',[path,snapshot]).then(function(r){
      doneSaving();
      if(mySave!==saveSeq){toast(r==='OK'||String(r).indexOf('OK\n')===0?'已保存到工作区（原文件）'+String(r).slice(2):String(r).slice(0,200));setEditMode(editMode);return}
      if(r==='OK'||String(r).indexOf('OK\n')===0){
        if(editPath===path){
          editBase=snapshot;editStale=false;
          var now=$('editor').value;
          if(now===shown){editorDirty=false;
            editTotal=editNext=utf8Len(snapshot);
            $('editorTitle').textContent=path.split('/').pop();
            $('editorHint').textContent=editorHintText()}
          else{editorDirty=true;
            $('editorTitle').textContent=path.split('/').pop()+' ●未保存';
            $('editorHint').textContent=editorHintText(' · ⚠️ 保存期间又有编辑，磁盘上是保存时刻版本，当前编辑未保存')}
          setEditMode(editMode);renderFiles();
        }
        toast('已保存到工作区'+(editPath===path&&editorDirty?'（保存期间的新编辑未保存）':''));
      }else{setEditMode(editMode);toast(String(r).slice(0,200))}
    });
  }
  if(base===null||base===undefined){doWrite();return}
  // 版本校验：保存前重读磁盘并与打开时基线比对，外部/Agent 已改则先确认，
  // 不用旧编辑器内容静默覆盖新文件。（校验与写入之间仍有极小竞态，互斥已挡住本应用内并发）
  var disk='',off=0,total=-1;
  (function readStep(){
    bridgeCall('readFileRange',[path,off,65536]).then(function(r){
      if(String(r).indexOf('ERROR')===0){
        doneSaving();setEditMode(editMode);
        toast('保存前校验失败，未写入：'+String(r).slice(0,200));return}
      var d;try{d=JSON.parse(r)}catch(e){
        doneSaving();setEditMode(editMode);toast('保存前校验解析失败，未写入');return}
      var bad=validRange(d,off,total<0?undefined:total);
      if(bad){doneSaving();setEditMode(editMode);
        toast('保存前校验失败，未写入：'+bad);return}
      if(total<0)total=+d.total;
      disk+=d.content;off=+d.next;
      if(d.truncated){readStep();return}
      if(disk!==base&&disk!==snapshot){
        if(!confirm('文件已被外部/Agent 修改（与打开时版本不同）。\n确定=用编辑器内容覆盖磁盘新版本；取消=不保存，先重新打开查看。')){
          doneSaving();setEditMode(editMode);markEditorStale('磁盘版本已变化，未覆盖');
          toast('已取消保存，未覆盖磁盘新版本');return}
      }
      if(mySave!==saveSeq){doneSaving();toast('已切换文件，取消保存原文件');return}
      doWrite();
    });
  })();
}
function parseSearchHit(h,myWs){
  // 格式 path:line␣␣text。非贪婪取第一个 :行号␣␣，正文里再出现
  // :123␣␣ 也不会把路径贪婪吃错；且路径必须在当前工作区内。
  var m=String(h).match(/^(.*?):(\d+)  (.*)$/);
  if(!m)return null;
  if(myWs&&m[1].indexOf(myWs+'/')!==0&&m[1]!==myWs)return null;
  return {path:m[1],line:parseInt(m[2],10),text:m[3]};
}
function wsSearch(){
  if(!wsPath){toast('先打开工作区');return}
  var kw=$('wsKw').value.trim();if(!kw)return;
  var useRegex=$('wsRegex').checked,exts=$('wsExts').value.trim();
  if(useRegex){var bad=dangerousRegex(kw);if(bad){toast(bad);return}}
  var gen=++searchGen,myWs=wsPath,t0=Date.now();
  $('wsOut').style.display='block';$('wsOut').textContent='搜索中…';
  var slowTimer=setTimeout(function(){
    if(gen===searchGen)$('wsOut').textContent='仍在搜索（已 '+
      Math.round((Date.now()-t0)/1000)+' 秒）…'+(useRegex?'正则可能过复杂，可改关键词或缩小类型过滤；结果回来前再次搜索以最新为准。':'');
  },15000);
  bridgeCall('searchWorkspaceEx',[myWs,kw,useRegex,exts]).then(function(r){
    clearTimeout(slowTimer);
    if(gen!==searchGen||wsPath!==myWs)return;
    if(String(r).indexOf('ERROR')===0){$('wsOut').textContent=r;return}
    var d;try{d=JSON.parse(r)}catch(e){$('wsOut').textContent='搜索结果解析失败（不是无结果）';return}
    if(!isObj(d)||!Array.isArray(d.hits)){$('wsOut').textContent='搜索结果结构不合法（不是无结果）';return}
    var hits=d.hits.filter(function(h){return typeof h==='string'});
    $('wsOut').innerHTML='';
    var skip=d.largeSkipped?'（另有 '+d.largeSkipped+' 个超过大小上限的文件未搜索，可用统一搜索）':'';
    if(!hits.length){$('wsOut').textContent='无结果'+skip;return}
    var head=document.createElement('div');
    head.textContent='共 '+hits.length+' 条命中'+((d.truncated||hits.length>=200)?'（已截断：达上限 200，可能还有更多，缩小关键词）':'')+'，点行打开文件'+skip;
    $('wsOut').appendChild(head);
    hits.forEach(function(h){
      var parsed=parseSearchHit(h,myWs);
      var div=document.createElement('div');
      div.style.cursor=parsed?'pointer':'default';
      div.textContent=h.length>320?h.slice(0,320)+'…(该行共 '+h.length+' 字，已截断显示)':h;
      if(parsed)div.onclick=(function(path,line){return function(){
        var g0=fileGen;
        openFile(path,false);
        var tries=0;
        (function seek(){
          if(fileGen!==g0+1)return;
          if(editMode==='loading'&&tries++<40){setTimeout(seek,150);return}
          var ed=$('editor');var lines=ed.value.split('\n');
          if(line>lines.length){toast('命中在第 '+line+' 行，当前只加载了 '+lines.length+' 行，先加载全部');return}
          var pos=lines.slice(0,line-1).join('\n').length+(line>1?1:0);
          ed.focus();ed.setSelectionRange(pos,pos+(lines[line-1]||'').length);
          toast('第 '+line+' 行')})();
      }})(parsed.path,parsed.line);
      $('wsOut').appendChild(div);
    });
  });
}
// 报告增强
function capList(arr,n){
  arr=Array.isArray(arr)?arr:[];
  var shown=arr.slice(0,n||200).map(esc).join('<br>');
  return shown+(arr.length>(n||200)?'<br>…（共 '+arr.length+' 项，只显示前 '+(n||200)+'，已截断显示）':'')}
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
    (r.packer?'<span class="badge warn">'+esc(r.packer)+'</span>':'')+
    ((r.splits||[]).length?'<span class="badge warn">split ×'+r.splits.length+'</span>':'')+
    (r.manifestSplit?'<span class="badge warn">Manifest 声明 split</span>':'')+
    (r.degraded?'<span class="badge warn">降级报告（部分未分析）</span>':'')+
    (reportRestored?'<span class="badge warn">恢复的旧报告，可能已过期</span>':'')+'</div>'+
    ((r.warnings||[]).length?'<div class="small" style="color:var(--warn)">⚠️ '+r.warnings.map(esc).join('<br>⚠️ ')+'</div>':'')+
    (r.packer?'<div class="small">加固依据：'+esc((r.packerEvidence||[]).join(', ')||'特征文件')+'。这只说明有特征文件，代码是否被隐藏请看分阶段分析。</div>':'')+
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
      '<br>合并含 dex 重编号并入、<b>resources.arsc 真合并</b>（同条目冲突记 PARTIAL 保留 base 并明示）、Manifest split 属性自动清除，lib/res/assets 等文件一并并入。合并包仍须实测安装，不能当已验证完整合并。'+
      (r.manifestSplit&&!(r.splits||[]).length?'<br>Manifest 声明了 split 但没拿到 split 文件：点合并会如实报错；合法途径是把 base 与 split 一起安装，或从应用列表/文件重新打开让 split 解包到 _splits 后再合并。':'')+
      '<br><button class="ghost" onclick="mergeSplitsUi()">实验：合并 split 文件到工作区</button></div>':'')+
    '<div class="label" style="margin-top:12px">权限（分级）</div><div class="small">'+permHtml+'</div>'+
    '<div class="label" style="margin-top:12px">最大文件 Top10</div><div class="small">'+
      (r.largestFiles||[]).map(function(d){return esc(d.name)+' · '+fmtSize(d.size)}).join('<br>')+'</div>'+
    '<div class="label" style="margin-top:12px">Activity</div><div class="small">'+capList(r.activityNames)+'</div>'+
    '<div class="label" style="margin-top:12px">Service</div><div class="small">'+capList(r.serviceNames)+'</div>'+
    '<div class="label" style="margin-top:12px">Receiver</div><div class="small">'+capList(r.receiverNames)+'</div>'+
    '<div class="label" style="margin-top:12px">Provider</div><div class="small">'+capList(r.providerNames)+'</div>'+
    '<div class="label" style="margin-top:12px">dex / native 库</div><div class="small">'+
      (r.dexList||[]).map(function(d){return esc(d.name)+' · '+fmtSize(d.size)}).join('<br>')+'<br>'+
      (r.soList||[]).map(esc).join('<br>')+'</div>';
}
function mergeSplitsUi(){
  var gate=manualGateReason('合并 split');if(gate){toast(gate);return}
  if(!wsPath){toast('先打开工作区');return}
  var myWs=wsPath,gen=wsGen;
  return guardOnce('mergeSplits',function(){
    return bridgeCall('mergeSplits',[myWs]).then(function(r){
      if(gen!==wsGen||wsPath!==myWs){toast('合并完成（已切换工作区，结果在原工作区）');return}
      alert(r+'\n\n提醒（实验功能）：dex 重编号并入、resources.arsc 真合并、Manifest split 属性清除是否完成以上面结果为准；合并包安装结果需实测。PARTIAL 时按上面给的消解途径处理后可再点合并，不要手写 _splits/.merged 标记冒充已合并。');
      renderFiles();markEditorStale('split 合并可能已改文件');
      bridgeCall('analyzeWorkspace',[myWs]).then(function(rep){
        if(gen!==wsGen||wsPath!==myWs||String(rep).indexOf('ERROR')===0)return;
        try{var nr=sanitizeReport(JSON.parse(rep));
          if(nr&&!nr.error){report=nr;reportForWs=myWs;reportRestored=false;
            correctPkgFromReport(nr);renderReport();autosave()}}catch(e){}});
    });
  },'合并 split');
}
function exportReport(){
  if(!wsPath){toast('先打开工作区');return}
  if(!report||reportForWs!==wsPath){toast('当前工作区报告还没生成完（或已切换），不导出旧报告');return}
  if(report.error){toast('报告是错误状态（'+report.error+'），不导出');return}
  if(!confirm('导出 report.md 到工作区？同名文件会被覆盖。'+
      (reportRestored?'\n注意：这是恢复的旧报告，可能已过期。':'')))return;
  var r=report;
  var md='# APK 分析报告\n\n- 包名: '+(r.pkg||'')+'\n- 应用名: '+(r.label||'')+'\n- 版本: '+(r.versionName||'')+' ('+(r.versionCode===undefined?'':r.versionCode)+')\n'+
    (reportRestored?'- ⚠️ 恢复的旧报告，可能已过期\n':'')+
    ((r.warnings||[]).length?'- ⚠️ '+r.warnings.join('\n- ⚠️ ')+'\n':'')+
    '- 证书 SHA-256: '+(r.certSha256||[]).join(' ')+'\n- 框架: '+(r.framework||'')+'\n- 加固特征: '+(r.packer||'未发现')+
    '（依据 '+(r.packerEvidence||[]).join(', ')+'）\n- 入口: '+(r.entryActivity||'')+'\n- Application: '+(r.applicationClass||'')+
    '\n- debuggable/allowBackup: '+!!r.debuggable+'/'+!!r.allowBackup+'\n- split: '+((r.splits||[]).join(', ')||'无')+'（来源 '+(r.splitsSource||'未标注')+
    '，Manifest 声明 split: '+(r.manifestSplit===true?'是':r.manifestSplit===false?'否':'未知')+'）'+
    (r.degraded?'\n- ⚠️ 降级报告：部分内容未分析，见 warnings\n':'')+
    '\n\n## 权限\n'+(r.permissions||[]).map(function(x){return '- '+x+' ('+((r.permissionLevels||{})[x]||'')+')'}).join('\n')+
    '\n\n## 组件\n### Activity\n'+(r.activityNames||[]).map(function(x){return '- '+x}).join('\n')+
    '\n### Service\n'+(r.serviceNames||[]).map(function(x){return '- '+x}).join('\n')+
    '\n### Receiver\n'+(r.receiverNames||[]).map(function(x){return '- '+x}).join('\n')+
    '\n### Provider\n'+(r.providerNames||[]).map(function(x){return '- '+x}).join('\n')+'\n';
  var myWs=wsPath,gen=wsGen;
  return guardOnce('exportReport',function(){
    return bridgeCall('writeFile',[myWs+'/report.md',md]).then(function(x){
      toast(x==='OK'||String(x).indexOf('OK\n')===0?(gen===wsGen&&wsPath===myWs?'已导出 report.md 到工作区':'已导出 report.md（原工作区）')+String(x).slice(2)
        :'导出失败：'+String(x).slice(0,160))});
  },'导出报告');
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
          warnings:Array.isArray(o.warnings)?o.warnings:[],structured:true,raw:text,
          data:o}; // 保留后端结构化字段（如 signing），前端只呈现不臆造
    }catch(e){}
  }
  var tier=text.match(/^\[状态:\s*(verified|unverified|partial|failed)\b[^\]]*\]\s*/);
  if(tier)
    return {status:tier[1],label:resultLabel(tier[1]),
      message:text.slice(tier[0].length),checks:[],warnings:[],
      structured:false,raw:text};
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
/* 迭代8 重打包签名回退真实判定（前端呈现层）。
 * 后端设计字段（需 Java 配合，见报告）：pack 结果 JSON 顶层
 *   signing:{requestedMode:'custom'|'debug', mode:'custom'|'debug',
 *     fallback:boolean, fallbackReason:string, alias:string,
 *     certSha256:string, certSubject:string, schemes:['v1','v2','v3']}
 * 现后端无此字段：只呈现 message 原文里明示的别名/指纹/自定义或测试
 * 签名字样，fallback 一律报 unknown（未确认），绝不前端臆造「未回退」
 * 或「签名成功」。唯一可判定的不一致：用户请求了自定义 keystore 而
 * message 明示测试签名——那是原文证据，标 mismatch 并警告。 */
function packSigningInfo(pr,requestedCustom){
  pr=pr||{};var msg=String(pr.message||'');
  var aliasM=msg.match(/签名别名:\s*(\S+)/);
  var certM=msg.match(/证书 SHA-256 指纹:\s*([0-9A-Fa-f:]+)/);
  var literal={alias:aliasM?aliasM[1]:'',certSha256:certM?certM[1]:'',
    custom:msg.indexOf('已用自定义 keystore 签名')>=0,
    debug:msg.indexOf('测试签名')>=0};
  var s=(pr.data&&isObj(pr.data.signing))?pr.data.signing:null;
  if(s){
    var mode=(s.mode==='custom'||s.mode==='debug')?s.mode:'';
    var req=(s.requestedMode==='custom'||s.requestedMode==='debug')?s.requestedMode:'';
    var fb=(typeof s.fallback==='boolean')?s.fallback:null;
    if(!mode||fb===null)
      return {structured:true,state:'incomplete',mode:mode,requestedMode:req,
        fallback:'unknown',alias:strOr(s.alias)||literal.alias,
        certSha256:strOr(s.certSha256)||literal.certSha256,
        reason:strOr(s.fallbackReason),
        text:'签名：后端 signing 字段不完整（mode/fallback 缺失），签名方式与是否回退未确认，不报签名成功'};
    if(fb)
      return {structured:true,state:'fallback',mode:mode,requestedMode:req,
        fallback:true,alias:strOr(s.alias)||literal.alias,
        certSha256:strOr(s.certSha256)||literal.certSha256,
        reason:strOr(s.fallbackReason),
        text:'⚠️ 签名已回退：请求 '+(req||'未知')+' → 实际 '+mode+
          (s.fallbackReason?'，原因：'+s.fallbackReason:'，后端未给回退原因')+
          '；产物不是按请求签名方式签的，安装/升级前注意签名不一致'};
    return {structured:true,state:'as-requested',mode:mode,requestedMode:req,
      fallback:false,alias:strOr(s.alias)||literal.alias,
      certSha256:strOr(s.certSha256)||literal.certSha256,reason:'',
      text:'签名：'+(mode==='custom'?'自定义 keystore':'内置测试签名')+
        '（后端 signing 字段确认，未回退'+(req?'，请求 '+req:'')+'）'};
  }
  if(requestedCustom&&literal.debug&&!literal.custom)
    return {structured:false,state:'mismatch',mode:'debug',requestedMode:'custom',
      fallback:'unknown',alias:literal.alias,certSha256:literal.certSha256,reason:'',
      text:'⚠️ 签名与请求不一致：已填自定义 keystore，但产物 message 明示测试签名'+
        (literal.alias?'（别名 '+literal.alias+'）':'')+
        '；后端未返回 signing 结构化字段，是否回退/为何未按自定义签名未确认，不得宣称自定义签名成功'};
  var parts=[];
  if(literal.custom)parts.push('message 明示已用自定义 keystore 签名');
  else if(literal.debug)parts.push('message 明示测试签名（与原版不同，安装前先卸载原版）');
  else parts.push('message 未明示签名方式');
  if(literal.alias)parts.push('别名 '+literal.alias);
  return {structured:false,state:'unconfirmed',
    mode:literal.custom?'custom':(literal.debug?'debug':''),
    requestedMode:requestedCustom?'custom':'debug',
    fallback:'unknown',alias:literal.alias,certSha256:literal.certSha256,reason:'',
    text:'签名：'+parts.join('，')+
      '；后端未返回 signing 结构化字段，是否回退未确认（前端不臆造）'};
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
    var d;try{d=JSON.parse(r)}catch(e){if(!silent)$('mfInfo').textContent='Manifest 解析失败';return}
    if(!isObj(d)){if(!silent)$('mfInfo').textContent='Manifest 结构不合法';return}
    if(d.pkg)correctPkgFromReport({pkg:strOr(d.pkg),label:strOr(d.label)});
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
  var gate=manualGateReason('修改 Manifest');if(gate){toast(gate);return}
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
  var myWs=wsPath,gen=++mfGen;
  return guardOnce('manifestSave',function(){
  return bridgeCall('manifestEdit',[myWs,JSON.stringify(ed)]).then(function(r){
    var pr=parseResult(r);
    var ok=pr.status==='verified'; /* 9.0.14 unverified 不清空表单不报已修改 */
    if(gen===mfGen&&wsPath===myWs){
      $('mfResult').textContent=formatManifestResult(r)+
        (localWarns.length?'\n⚠️ '+localWarns.join('\n⚠️ '):'');
      if(ok){mfClearInputs();manifestLoad(true);renderFiles()} // 增删权限/exported 等保存成功后清空，防重复回送
    }
    toast(ok?('Manifest 已修改（'+pr.label+(manifestWarningsOf(r).length||localWarns.length?'，有警告，见下方':'')+'）'):(pr.status==='unverified'||pr.status==='partial')?('Manifest 修改未验证（'+pr.label+(manifestWarningsOf(r).length||localWarns.length?'，有警告，见下方':'')+'），表单保留未清空'):formatResult(pr).slice(0,120));
  });
  },'保存 Manifest');
}
function arscSearch(){
  if(!wsPath){toast('先打开工作区');return}
  var gen=++arscGen,myWs=wsPath,kw=$('arscKw').value.trim();
  $('arscOut').style.display='block';$('arscOut').textContent='搜索中…';
  bridgeCall('arscStrings',[myWs,kw,300]).then(function(r){
    if(gen!==arscGen||wsPath!==myWs)return;
    if(String(r).indexOf('ERROR')===0){$('arscOut').textContent=r;return}
    var d;try{d=JSON.parse(r)}catch(e){$('arscOut').textContent='arsc 结果解析失败（不是无命中）';return}
    if(!isObj(d)||!Array.isArray(d.hits)){$('arscOut').textContent='arsc 结果结构不合法（不是无命中）';return}
    var hits=d.hits.filter(function(x){return typeof x==='string'});
    var total=(d.total===undefined?null:d.total);
    $('arscOut').textContent=(total===null
      ?('共显示 '+hits.length+' 条（上限 300，后端未返回总数）\n')
      :('共 '+total+' 条，显示 '+hits.length+' 条'+(d.truncated||total>hits.length?'（已截断，上限 300）':'')+'\n'))
      +(hits.join('\n')||'无命中');
  });
}
function arscReplaceUi(){
  var gate=manualGateReason('替换 arsc 字符串');if(gate){toast(gate);return}
  if(!wsPath){toast('先打开工作区');return}
  var myWs=wsPath,gen=wsGen,oldV=$('arscOld').value,newV=$('arscNew').value;
  if(!oldV){toast('先填原字符串整条');return}
  return guardOnce('arscReplace',function(){
    return bridgeCall('arscReplace',[myWs,oldV,newV]).then(function(r){
      var t=formatResult(r);
      if(gen!==wsGen||wsPath!==myWs){toast('arsc 替换完成（原工作区）：'+t.slice(0,100));return}
      toast(t.slice(0,120));alert(t+'\n（实验：整串精确匹配非子串、仅等长替换；split 的 arsc 走合并 split 的真合并）');
      renderFiles()});
  },'arsc 替换');
}
function dexReplaceUi(){
  var gate=manualGateReason('替换 Dex 字符串');if(gate){toast(gate);return}
  if(!wsPath){toast('先打开工作区');return}
  var myWs=wsPath,gen=wsGen,oldV=$('dexOld').value,newV=$('dexNew').value;
  if(!oldV){toast('先填原字符串整条');return}
  return guardOnce('dexReplace',function(){
    return bridgeCall('dexReplace',[myWs,oldV,newV]).then(function(r){
      var t=formatResult(r);
      if(gen!==wsGen||wsPath!==myWs){toast('Dex 替换完成（原工作区）：'+t.slice(0,100));return}
      if(/标识符/.test(t)&&confirm(t+'\n\n这是标识符字符串，强制替换可能断裂引用。确认强制替换？')){
        return bridgeCall('dexReplaceForce',[myWs,oldV,newV]).then(function(r2){
          alert(formatResult(r2));if(wsPath===myWs){renderFiles();markEditorStale('Dex 已替换')}});
      }
      toast(t.slice(0,120));alert(t+'\n（整串精确匹配非子串、仅等长替换；split 的 dex 走合并 split 的重编号并入）');
      renderFiles();markEditorStale('Dex 可能已替换')});
  },'Dex 替换');
}
function dexContextUi(){
  if(!wsPath){toast('先打开工作区');return}
  var gen=++dexGen,myWs=wsPath,cls=$('dexCls').value.trim();
  $('dexOut').style.display='block';$('dexOut').textContent='查询中…';
  bridgeCall('dexContext',[myWs,cls]).then(function(r){
    if(gen!==dexGen||wsPath!==myWs)return;$('dexOut').textContent=String(r)});
}
var iconWs='',iconGen=0;
function pickIcon(){
  var gate=manualGateReason('替换图标');if(gate){toast(gate);return}
  if(!wsPath){toast('先打开工作区');return}
  iconWs=wsPath;iconGen=wsGen;
  if(B&&B.pickImage)B.pickImage();else toast('无选图桥')}
window.__imageCallback=function(path){
  path=String(path||'');
  if(!path||path.indexOf('ERROR')===0){toast(path||'没选图');return}
  var myWs=iconWs;
  if(!myWs||wsPath!==myWs||iconGen!==wsGen){
    toast('已切换工作区，未替换图标（防换错区）');return}
  return guardOnce('replaceIcon',function(){
    return bridgeCall('replaceIcon',[myWs,path]).then(function(r){
      var note='\n（实验：只换 ic_launcher png；自适应图标 XML/vector/资源引用可能不生效，装上实看）';
      if(wsPath===myWs){$('iconResult').textContent=String(r)+note;renderFiles()}
      toast(String(r).slice(0,100))});
  },'替换图标');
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
// v4.4.2 统一搜索（v4.4.5 加 arsc）：跨 dex 类/方法/字段/字符串 + arsc 条目级 + 工作区文本/assets，
// 结果可跳转编辑（方法->smali 编辑回贴，文件->编辑器命中行）
var uniGen=0,smaliEditTarget=null,smaliGen=0;
function unifiedSearchUi(){
  if(!wsPath){toast('先打开工作区');return}
  var kw=$('uniKw').value.trim();if(!kw)return;
  var gen=++uniGen,myWs=wsPath;
  $('uniOut').style.display='block';$('uniOut').textContent='搜索中…（后台执行，可切换页面）';
  bridgeCall('unifiedSearch',[myWs,kw,300]).then(function(r){
    if(gen!==uniGen||wsPath!==myWs)return;
    if(String(r).indexOf('ERROR')===0){$('uniOut').textContent=r;return}
    var d;try{d=JSON.parse(r)}catch(e){$('uniOut').textContent='统一搜索结果解析失败（不是无结果）';return}
    if(!isObj(d)||!Array.isArray(d.hits)){$('uniOut').textContent='统一搜索结果结构不合法（不是无结果）';return}
    var by=d.totalByKind||{};
    var head='共 '+d.total+' 条（显示 '+d.hits.length+(d.truncated?'，已截断':'')+'）'
      +' · 类 '+(by['class']||0)+' 方法 '+(by.method||0)+' 字段 '+(by.field||0)
      +' 字符串 '+(by.string||0)+' arsc '+(by.arsc||0)+' 文件 '+(by.file||0)
      +' · '+d.dexCount+' 个 dex · 扫文本 '+d.filesScanned+' 个'
      +(d.filesSkippedBinary?' · 二进制跳过 '+d.filesSkippedBinary:'')+(d.longLinesTruncated?' · 超长行 '+d.longLinesTruncated+'（已全行扫描）':'');
    if((d.errors||[]).length)head+='\n⚠️ '+d.errors.join('\n');
    lastDex=head+'\n'+d.hits.map(function(h){return '['+h.kind+'] '+h.title}).join('\n');
    $('uniOut').innerHTML='';
    var hd=document.createElement('div');hd.textContent=head;$('uniOut').appendChild(hd);
    if(!d.hits.length){var n=document.createElement('div');n.textContent='无结果';$('uniOut').appendChild(n);return}
    d.hits.forEach(function(h){
      var div=document.createElement('div');
      div.textContent='['+h.kind+'] '+h.title+(h.detail?'  '+h.detail:'');
      var jump=(h.kind==='file'&&h.path)||((h.kind==='method'||h.kind==='class')&&h.defined&&h.owner);
      div.style.cursor=jump?'pointer':'default';
      if(jump)div.onclick=(function(hit){return function(){uniJump(hit,myWs)}})(h);
      $('uniOut').appendChild(div);
    });
  });
}
function uniJump(h,myWs){
  if(wsPath!==myWs){toast('已切换工作区，重新搜索');return}
  if(h.kind==='file'&&h.path){
    switchPage('files');
    var g0=fileGen;openFile(h.path,false);
    if(h.line>0){var tries=0;(function seek(){
      if(fileGen!==g0+1)return;
      if(editMode==='loading'&&tries++<40){setTimeout(seek,150);return}
      var ed=$('editor');var lines=ed.value.split('\n');
      if(h.line>lines.length){toast('命中在第 '+h.line+' 行，当前只加载了 '+lines.length+' 行，先加载全部');return}
      var pos=lines.slice(0,h.line-1).join('\n').length+(h.line>1?1:0);
      ed.focus();ed.setSelectionRange(pos,pos+(lines[h.line-1]||'').length);
      toast('第 '+h.line+' 行')})();}
    return;
  }
  // 方法/类：导出 smali 到编辑区（类只看，方法可回贴）
  // 捕获完整 target 快照+代次：连点 A 再点 B 时 A 的迟到导出不能
  // 覆盖 B 的编辑区（否则回贴会把 A 的 smali 写进 B）
  var target={ws:myWs,owner:h.owner,name:h.name||'',signature:h.signature||'',dexName:h.dexName||'',gen:++smaliGen,pending:true};
  smaliEditTarget=target;
  $('smaliEditWrap').style.display='block';
  $('smaliTarget').textContent=h.title;
  $('smaliText').value='导出中…';$('smaliResult').textContent='';
  bridgeCall('smaliExport',[target.ws,target.owner,target.name,target.signature,target.dexName]).then(function(r){
    var cur=smaliEditTarget;
    if(target.gen!==smaliGen||wsPath!==target.ws||!cur||cur.gen!==target.gen
      ||cur.ws!==target.ws||cur.owner!==target.owner||cur.name!==target.name
      ||cur.signature!==target.signature||cur.dexName!==target.dexName)return;
    target.pending=false;
    $('smaliText').value=String(r);
    $('smaliEditWrap').scrollIntoView({behavior:'smooth'});
  });
}
function smaliValidateUi(){
  bridgeCall('smaliValidate',[$('smaliText').value]).then(function(r){
    $('smaliResult').textContent=String(r)});
}
function smaliPatchUi(){
  var t=smaliEditTarget;
  if(!t||!t.name){toast('先从统一搜索点一个方法导出（类导出不能整类回贴）');return}
  if(wsPath!==t.ws){toast('已切换工作区，未回贴');return}
  if(t.pending){toast('smali 还在导出中，等导出完成再回贴');return}
  var gate=manualGateReason('smali 回贴');if(gate){toast(gate);return}
  if(!confirm('把编辑后的 smali 回贴到 '+t.owner+'->'+t.name+t.signature+'？'))return;
  // 确认时快照文本+代次：confirm/guard 期间若已点开别的方法，
  // 不把当前编辑区文本回贴进旧 target，也不把结果写进新目标区
  var text=$('smaliText').value,gen=t.gen;
  if(gen!==smaliGen||smaliEditTarget!==t){toast('已切换方法，未回贴');return}
  return guardOnce('smaliPatch',function(){
    return bridgeCall('smaliPatch',[t.ws,t.owner,t.name,t.signature,text,t.dexName]).then(function(r){
      var pr=parseResult(r);
      if(gen===smaliGen&&smaliEditTarget===t)$('smaliResult').textContent=formatResult(pr);
      if(pr.status!=='failed'){/* UI 刷新白名单：dex 可能已变，只刷新不报成功 */renderFiles();markEditorStale('dex 可能已被 smali 补丁修改（'+pr.label+'）')}
    });
  },'smali 回贴');
}
// Dex 搜索异步
function dexSearch(){
  if(!current||(!current.path&&!wsPath)){toast('先打开应用工作区');return}
  var kw=$('dexKw').value.trim();if(!kw)return;
  var mode=$('dexMode').value,myWs=wsPath,target=wsPath||current.path;
  var gen=++dexGen;
  $('dexOut').style.display='block';$('dexOut').textContent='搜索中…（后台执行，可切换页面）';
  bridgeCall('dexSearch',[target,kw,mode]).then(function(r){
    if(gen!==dexGen||wsPath!==myWs)return;
    if(String(r).indexOf('ERROR')===0){$('dexOut').textContent=r;return}
    var d;try{d=JSON.parse(r)}catch(e){$('dexOut').textContent='Dex 结果解析失败（不是无结果）';return}
    if(!isObj(d)||!Array.isArray(d.hits)){$('dexOut').textContent='Dex 结果结构不合法（不是无结果）';return}
    d.hits=d.hits.filter(function(x){return typeof x==='string'});
    var head=dexResultHead(d,mode);
    lastDex=head+'\n'+d.hits.join('\n');
    $('dexOut').textContent=lastDex;
  });
}
// 日志异步+实时+崩溃段
function grabLog(){
  if(!B)return;
  var pkg=knownPkg();
  if(!pkg){toast('先选应用并等包名校正（包名未知时不抓错包日志）');return}
  stopLogTailUi();
  var gen=++logGen,myWs=wsPath;
  $('logOut').style.display='block';$('logOut').textContent='抓取中…';
  return guardOnce('grabLog',function(){
    return bridgeCall('logcat',[pkg,2000]).then(function(r){
      if(gen!==logGen||knownPkg()!==pkg||wsPath!==myWs)return;
      if(String(r).indexOf('ERROR')===0){$('logOut').textContent='抓日志失败：'+r;return}
      rawLog=String(r||'');rawLogPkg=pkg;rawLogTruncated=false;
      if(!rawLog)rawLog='（无日志）';
      renderLog()});
  },'抓日志');
}
var tailOn=false,tailPkg='',tailGen=0,logRenderTimer=null;
function stopLogTailUi(){
  if(!tailOn)return;
  tailOn=false;tailGen++;tailPkg='';
  var b=$('tailBtn');if(b)b.textContent='实时滚动';
  try{if(B&&B.stopLogTail)B.stopLogTail()}catch(e){}
}
function toggleTail(){
  if(!B||!B.startLogTail){toast('当前版本无实时日志桥');return}
  if(tailOn){stopLogTailUi();toast('已停止实时日志');return}
  var pkg=knownPkg();
  if(!pkg){toast('先选应用并等包名校正（包名未知时不跟错包日志）');return}
  tailOn=true;tailPkg=pkg;var gen=++tailGen;
  rawLog='';rawLogPkg=pkg;rawLogTruncated=false;
  $('logOut').style.display='block';$('logOut').textContent='实时日志中（'+pkg+'）…';
  $('tailBtn').textContent='停止实时';
  try{B.startLogTail(pkg)}
  catch(e){tailOn=false;tailPkg='';$('tailBtn').textContent='实时滚动';
    toast('实时日志启动失败：'+e.message)}
}
window.__logLine=function(t){
  if(!tailOn)return; // 已停止/已切换目标后迟到的旧行不串话
  rawLog+=String(t||'');
  if(rawLog.length>200000){rawLog=rawLog.slice(-200000);rawLogTruncated=true}
  if(logRenderTimer)return;
  logRenderTimer=setTimeout(function(){
    logRenderTimer=null;if(!tailOn)return;
    renderLog();
    var el=$('logOut');el.scrollTop=el.scrollHeight;
  },300);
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
  if(rawLogPkg&&rawLogPkg!==knownPkg()&&
     !confirm('当前日志是 '+rawLogPkg+' 的，与当前目标 '+(knownPkg()||'未知')+' 不一致，仍发送分析？'))return;
  switchPage('chat');
  sendChat('分析这段日志：先判断有没有真崩溃（FATAL），有则给崩溃原因和堆栈顶帧，没有就明说未见崩溃。\n'+crashExtract(rawLog,rawLogPkg||knownPkg()));
}
// 打包闭环
var lastPackPath='',packGen=0;
function packVersion(v,onDone){
  var gate=manualGateReason('打包');if(gate){toast(gate);if(onDone)onDone(gate);return gate}
  var nv=v||$('newVersion').value.trim();
  if(!wsPath){toast('先打开工作区');if(onDone)onDone('先打开工作区');return '先打开工作区'}
  var codeText=v?'':($('newVersionCode')?$('newVersionCode').value:'').trim();
  var code=0;
  if(codeText){
    if(!/^[0-9]+$/.test(codeText)){toast('versionCode 必须是纯整数，或清空表示不改');return ''}
    code=Number(codeText);
    if(!Number.isSafeInteger(code)||code<1||code>2147483647){
      toast('versionCode 须为 1..2147483647 的整数，或清空表示不改');return ''}
  }
  var myWs=wsPath,gen=++packGen;
  var ks=[$('ksPath').value.trim(),$('ksPass').value,$('ksAlias').value.trim(),$('ksKeyPass').value];
  $('packResult').textContent='打包中…（后台执行）';
  var started=guardOnce('packVersion',function(){
    return bridgeCall('packApkEx',[myWs,'',nv,code,ks[0],ks[1],ks[2],ks[3]])
    .then(function(r){
      var pr=parseResult(r);
      var warns=manifestWarningsOf(r);
      var text=formatResult(pr);
      if(pr.status==='verified'||pr.status==='partial'||pr.status==='unverified')text+='\n'+packSigningInfo(pr,!!ks[0]).text;
      if(pr.status==='failed'&&/倒退/.test(pr.message)){
        var cur=(pr.message.match(/当前\s*([0-9]+)/)||[])[1];
        text+='\n可操作改法（二选一）：① 把 versionCode 输入框改成大于当前值'+(cur?' '+cur:'')+
          ' 的整数再点「修改并打包」；② 清空 versionCode 输入框（只改 versionName、code 保持原值）再打包。未做任何修改，不是死路。';
        var ci=$('newVersionCode');if(ci&&wsPath===myWs){ci.focus();ci.select&&ci.select()}
      }
      var m=pr.message.match(/产物路径: (.+)/);
      var path=m?m[1].trim():'';
      var pathOk=path&&/\.apk$/i.test(path)&&path.indexOf('…')<0&&path.indexOf('截断')<0;
      if(gen===packGen&&wsPath===myWs){
        $('packResult').textContent=text;
        if(pathOk&&pr.status==='verified'){lastPackPath=path;$('packActions').style.display='flex';
          toast('打包完成（'+pr.label+(warns.length?'，有警告，见打包结果':'')+'）')}
        else if(pathOk&&(pr.status==='partial'||pr.status==='unverified'))
          toast('打包'+pr.label+'（未验证，不开放安装按钮，产物路径见结果）')
        else toast(text.slice(0,120));
        renderFiles();
      }else toast('打包完成（已切换工作区，产物在原工作区 out/）');
      if(onDone)onDone(text);
    });
  },'打包');
  return started===false?'打包进行中…':'打包中…';
}
function packInstall(launch){
  var gate=manualGateReason('安装');if(gate){toast(gate);return}
  if(!lastPackPath){toast('先打包');return}
  var path=lastPackPath,pkg=knownPkg(),myWs=wsPath,gen=packGen;
  toast('安装中…（安装后自动启动探活）');
  function showInstall(r){
    var pr=parseResult(r);
    if(gen===packGen&&wsPath===myWs&&lastPackPath===path)
      $('packResult').textContent=formatResult(pr);
    else toast('安装完成（已切换工作区）：'+formatResult(pr).slice(0,120));
    // 结构化 install 结果已含启动探活，不再二次 launch（旧 pid 会误判）；
    // 只有旧格式 OK（无探活）才按 launch 参数补启动一次。
    if(!pr.structured&&pr.status==='unverified'&&launch&&pkg)
      bridgeCall('launchApp',[pkg])
        .then(function(r2){
          if(wsPath===myWs)$('packResult').textContent=formatResult(pr)+'\n'+formatResult(r2)});
    return pr;
  }
  return guardOnce('packInstall',function(){
    return bridgeCall('installApk',[path,pkg,false]).then(function(r){
      var pr=showInstall(r);
      if(pr.status==='failed'&&/签名冲突/.test(pr.message)&&
         confirm('签名冲突。卸载原版再装？（会清应用数据）'))
        return bridgeCall('installApk',[path,pkg,true])
          .then(function(r2){showInstall(r2)});
    });
  },'安装');
}
function packShare(){
  if(!lastPackPath){toast('先打包');return}
  if(B&&B.shareFile)B.shareFile(lastPackPath);else toast('无分享桥')}
// 终端异步+历史（持久化本机、点历史只填入不自动执行、可停止）
var termHistIdx=-1,termCallId='',termRunning=false,termStopping=false;
termHistory=(function(){var v=lsJson('apkstudio_term_history',[]);
  return Array.isArray(v)?v.filter(function(x){return typeof x==='string'}).slice(0,30):[]})();
function renderTermHistory(){
  var el=$('termHist');if(!el)return;el.innerHTML=termHistory.length?'历史（点填入，不自动执行）：':'暂无终端历史';
  termHistory.forEach(function(h){
    var b=document.createElement('span');b.className='badge';b.textContent=h.slice(0,30);
    b.title=h;b.onclick=function(){$('termCmd').value=h;$('termCmd').focus()};
    el.appendChild(b)});
}
function clearTermHistory(){termHistory=[];termHistIdx=-1;
  lsDel('apkstudio_term_history');renderTermHistory();toast('终端历史已清空')}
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
  if(agentBusyNow()){toast('Agent 运行中，已拦截终端命令（防与 Agent 改同一工作区竞态）');return}
  if(manualBusy>0){toast('手工修改进行中，等它完成再执行终端命令');return}
  if(termRunning){toast('终端已有命令在跑，先停止再执行');return}
  var root=$('termRoot').checked;
  var gen=++termGen;
  $('termOut').style.display='block';
  $('termOut').textContent='执行中…（后台，可切换页面；超时 '+toolTimeoutSec()+' 秒，可点停止）';
  termHistory=[cmd].concat(termHistory.filter(function(h){return h!==cmd})).slice(0,30);
  termHistIdx=-1;
  lsSet('apkstudio_term_history',JSON.stringify(termHistory));
  renderTermHistory();setTermRunning(true);
  bridgeCall('runShellTimeout',[cmd,root,toolTimeoutSec(),wsPath||''],'term').then(function(r){
    var wasStopping=termStopping;termStopping=false;
    setTermRunning(false);
    if(gen!==termGen)return;
    var out=String(r);
    var truncNote='';
    if(out.length>200000){out=out.slice(-200000);
      truncNote='（输出已截断：只显示尾部 200000 字）\n'}
    $('termOut').textContent=truncNote+(out.indexOf('[[UNCONFIRMED_STOP]]')>=0
      ?('⏹ 未确认停止：进程树可能仍在运行，确认终止前不能跑下一条\n'+out)
      :(wasStopping?('⏹ 已停止\n'+out):out));
    pumpQueue();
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
  if(!confirm('保存到工作区 terminal-output.txt？同名文件会被覆盖。'))return;
  var myWs=wsPath,text=$('termOut').textContent;
  return guardOnce('saveTermOut',function(){
    return bridgeCall('writeFile',[myWs+'/terminal-output.txt',text])
      .then(function(r){toast(r==='OK'||String(r).indexOf('OK\n')===0?'已保存 terminal-output.txt'+String(r).slice(2):String(r).slice(0,160))});
  },'保存终端输出');
}
// 快照 UI
var lastSnapId='',lastSnapWs='',snapGen=0;
function snapLastChanges(){
  if(!lastSnapId){toast('暂无最近快照，先点快照列表');snapList();return}
  if(lastSnapWs&&wsPath!==lastSnapWs){
    toast('最近快照在工作区 '+lastSnapWs+'，先切回该工作区再回滚（防回滚错区）');return}
  snapChanges(lastSnapId,lastSnapWs||wsPath);
}
function snapList(){
  if(!wsPath){toast('先打开工作区');return}
  var myWs=wsPath,gen=++snapGen;
  return guardOnce('snapList',function(){
    return bridgeCall('snapshotList',[myWs]).then(function(r){
      if(gen!==snapGen||wsPath!==myWs)return;
      var out=$('snapOut');
      if(String(r).indexOf('ERROR')===0){out.textContent=r;return}
      var lines=String(r||'').split('\n').filter(Boolean);
      out.innerHTML='<b>快照列表（'+lines.length+' 个）</b><br>'
        +'<div>作用范围：工作区内除排除区 out/、.snapshots/、.sandbox/、_splits/、.git/ 外；'
        +'工作区外路径不在回滚范围。无 active 快照时当前改动不进入回滚范围。</div>';
      bridgeCall('snapshotScope',[myWs,'']).then(function(sc){
        if(gen!==snapGen||wsPath!==myWs)return;
        var d=document.createElement('div');d.textContent=String(sc);
        out.insertBefore(d,out.children[1]||null)}).catch(function(){});
      if(!lines.length){out.appendChild(document.createTextNode('暂无快照'));return}
      lines.forEach(function(line){
        var parts=line.split('\t'),id=parts[0];
        var div=document.createElement('div');
        div.textContent=parts.slice(0,4).join(' · ')+' ';
        var b1=document.createElement('button');b1.className='ghost';b1.textContent='看变更';
        b1.onclick=function(){snapChanges(id,myWs)};
        var b2=document.createElement('button');b2.className='ghost';b2.textContent='整任务回滚';
        b2.onclick=function(){snapRollback(id,'',myWs)};
        div.appendChild(b1);div.appendChild(b2);out.appendChild(div);
      });
    });
  },'快照列表');
}
function snapClean(){
  var gate=manualGateReason('清理快照');if(gate){toast(gate);return}
  if(!wsPath){toast('先打开工作区');return}
  var myWs=wsPath;
  return guardOnce('snapClean',function(){
    /* 10.0.0 清理保护：pending 任务/在跑 Agent 引用的快照永不删，
     * 桥只保护 active 一个，JS 先列表算 keep 抬到覆盖引用。 */
    return bridgeCall('snapshotList',[myWs]).then(function(r){
      if(String(r).indexOf('ERROR')===0){toast(String(r).slice(0,200));return}
      var ids=String(r||'').split('\n').filter(Boolean)
        .map(function(l){return l.split('\t')[0]});
      var refs=[];
      try{var pt=pendingTask();if(pt&&pt.snapId)refs.push(pt.snapId)}catch(e){}
      try{if(typeof agentRun!=='undefined'&&agentRun&&agentRun.snapId)
        refs.push(agentRun.snapId)}catch(e){}
      var plan=(typeof v919SnapKeep==='function')
        ?v919SnapKeep(ids,refs,5):{keep:5,protectedIds:[],missingIds:[]};
      var msg='清理快照，只保留最近 5 个？';
      if(plan.protectedIds.length)
        msg+='\n被任务引用的快照 '+plan.protectedIds.join(', ')
          +' 受保护不删（实际保留最近 '+plan.keep+' 个）。';
      if(plan.missingIds.length)
        msg+='\n注意：引用快照 '+plan.missingIds.join(', ')
          +' 已不在列表中（可能已被删，回滚点缺失）。';
      if(!confirm(msg))return;
      return bridgeCall('snapshotClean',[myWs,plan.keep]).then(function(r2){
        toast(String(r2).slice(0,200));
        if(wsPath===myWs)snapList();
        renderProjects()});
    });
  },'清理快照');
}
function snapUnescapeRel(escRel){
  var raw=String(escRel||'');
  if(raw.endsWith('/'))raw=raw.slice(0,-1);
  return raw.replace(/\\(.)/g,function(m,c){
    return c==='t'?'\t':c==='n'?'\n':c==='r'?'\r':c});
}
function snapChanges(id,forWs){
  var myWs=forWs||wsPath;
  if(!myWs){toast('先打开工作区');return}
  if(wsPath!==myWs){toast('快照在工作区 '+myWs+'，先切回该工作区再看变更/回滚');return}
  var gen=++snapGen;
  return guardOnce('snapChanges:'+id,function(){
    return bridgeCall('snapshotChanges',[myWs,id]).then(function(r){
      if(gen!==snapGen||wsPath!==myWs)return;
      var out=$('snapOut');
      if(String(r).indexOf('ERROR')===0){out.textContent=r;return}
      var items=null;
      try{var parsed=JSON.parse(r);if(Array.isArray(parsed))items=parsed}catch(e){}
      if(!items){
        items=String(r).split('\n').filter(Boolean).map(function(l){
          var a=l.indexOf('\t'),b=l.lastIndexOf('\t');
          if(a<0)return{kind:'',rel:l,status:''};
          return{kind:l.slice(0,a),rel:b>a?l.slice(a+1,b):l.slice(a+1),status:b>a?l.slice(b+1):''};});
      }
      items=items.filter(function(it){return isObj(it)});
      out.innerHTML='<b>变更（快照 '+esc(id)+'）</b><br>';
      bridgeCall('snapshotScope',[myWs,id]).then(function(sc){
        if(gen!==snapGen||wsPath!==myWs)return;
        var d=document.createElement('div');d.textContent=String(sc);
        out.insertBefore(d,out.children[1]||null)}).catch(function(){});
      if(!items.length||(items.length===1&&String(items[0].rel||'').indexOf('无变更')>=0)){
        out.appendChild(document.createTextNode('（无变更）'));
        var back0=document.createElement('button');back0.className='ghost';back0.textContent='返回快照列表';
        back0.onclick=function(){snapList()};out.appendChild(back0);return}
      var shown=items.slice(0,500);
      shown.forEach(function(it){
        var rel=String(it.rel||'');if(rel.endsWith('/'))rel=rel.slice(0,-1);
        var div=document.createElement('div');
        div.textContent=(it.kind||'')+'\t'+rel+(it.status?'\t'+it.status:'')+' ';
        var b=document.createElement('button');b.className='ghost';b.textContent='回滚此文件';
        b.onclick=function(){snapRollback(id,rel,myWs)};div.appendChild(b);out.appendChild(div)});
      if(items.length>shown.length){
        var note=document.createElement('div');
        note.textContent='…（共 '+items.length+' 项，只显示前 '+shown.length+'，已截断显示；整任务回滚仍覆盖全部）';
        out.appendChild(note)}
      var all=document.createElement('button');all.textContent='整任务回滚';
      all.onclick=function(){snapRollback(id,'',myWs)};out.appendChild(all);
      var back=document.createElement('button');back.className='ghost';back.textContent='返回快照列表';
      back.onclick=function(){snapList()};out.appendChild(back);
    });
  },'看快照变更');
}
function snapRollback(id,rel,forWs){
  var gate=manualGateReason('手工回滚');if(gate){toast(gate);return}
  var myWs=forWs||wsPath;
  if(!myWs||wsPath!==myWs){toast('快照不在当前工作区，先切回 '+myWs+' 再回滚（防回滚错区）');return}
  if(!confirm(rel?'回滚文件 '+rel+'？':'整任务回滚到快照 '+id+'？'))return;
  return guardOnce('snapRollback:'+id+':'+(rel||''),function(){
    return bridgeCall('snapshotRollback',[myWs,id,rel||'']).then(function(r){
      alert(String(r));
      if(wsPath===myWs){renderFiles();manifestLoad(true);
        markEditorStale('快照回滚可能已改当前文件');snapChanges(id,myWs)}});
  },'回滚');
}
// 模型测试连接（先保存输入再测，保证与发送用同一配置）
var testAiGen=0;
function testAi(){
  var base=$('aiBaseUrl').value.trim(),model=$('aiModel').value.trim(),key=$('aiKey').value.trim();
  if(!base||!model||!key){toast('先填地址/模型/Key');return}
  if(!B||!B.httpPost){$('aiStatus').textContent='❌ 无网络桥';return}
  if(!saveAi()){$('aiStatus').textContent='❌ 设置保存失败，未测试';return}
  var gen=++testAiGen;
  $('aiStatus').textContent='已保存，测试中…';
  var url=aiChatUrl(base);
  return guardOnce('testAi',function(){
    return new Promise(function(resolve){
      function attempt(withMax,retried){
        var payload={model:model,messages:[{role:'user',content:'ping'}],stream:false};
        if(withMax)payload.max_tokens=16;
        httpPostTracked(url,{'Content-Type':'application/json','Authorization':'Bearer '+key},
          JSON.stringify(payload),{timeouts:aiTimeouts()}).then(function(res){
          if(gen!==testAiGen){resolve();return}
          var ok=res.ok,status=res.status,body=res.body;
          var d=null;try{d=JSON.parse(body)}catch(e){}
          var errMsg=d?aiErrorOf(d):'';
          if(!ok&&withMax&&!retried&&(status===400||status===422)&&/max_tokens|max_completion_tokens/i.test(String(body))){
            attempt(false,true);return;
          }
          if(ok&&!errMsg){
            var c=d?aiChoiceOf(d):{error:'响应不是 JSON'};
            if(c.error)errMsg=c.error;
          }
          if(!ok)errMsg=aiErrorText(aiCategorize(res),res)+(errMsg?'：'+errMsg:'');
          $('aiStatus').textContent=(ok&&!errMsg)?'✅ 连接正常（已保存配置，HTTP '+status+'，'+url+'）'
            :'❌ 失败 HTTP '+status+'：'+(errMsg||String(body).slice(0,300));
          resolve();
        });
      }
      attempt(true,false);
    });
  },'测试连接');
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
  candidates.forEach(function(c){try{var v=JSON.parse(c);
    if(Array.isArray(v))v.forEach(function(x){parsed.push(x)});else parsed.push(v)}catch(e){}});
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
    if(r.unconfirmed&&run)run.unconfirmedStop=true; /* MCP 取消未确认不吞 */
    var sid='';
    try{var hj=JSON.parse(r.headers||'{}');
      sid=hj['mcp-session-id']||hj['Mcp-Session-Id']||''}catch(e){}
    return {ok:r.ok,status:r.status,data:parseMcpBody(r.body,bodyObj.id),
      body:String(r.body||''),sessionId:sid||sessionId||'',
      cancelled:!!r.cancelled,timedOut:!!r.timedOut,unconfirmed:!!r.unconfirmed};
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
  if(!lsSet('apkstudio_mcp',JSON.stringify(ss)))return -2;
  refreshMcpTools();
  return at;
}
// initialize -> notifications/initialized -> tools/list(nextCursor 分页)。任一步 error 都不算已连接。
function mcpInitialize(m,opts){
  return mcpRpc(m,'initialize',{protocolVersion:'2024-11-05',capabilities:{},
    clientInfo:{name:'apk-ai-studio',version:APP_VERSION}},'',opts).then(function(r){
    if(r.cancelled)return {ok:false,cancelled:true,unconfirmed:!!r.unconfirmed,
      error:'已取消'+(r.unconfirmed?'（Java 未确认终止，不宣称已确认停止）':'')};
    if(r.timedOut)return {ok:false,timedOut:true,unconfirmed:!!r.unconfirmed,
      error:'initialize 超时'+(r.unconfirmed?'（Java 未确认终止，迟到结果已丢弃）':'（已取消并确认）')};
    if(!r.ok||!isObj(r.data)||r.data.error||!isObj(r.data.result))
      return {ok:false,error:'initialize 失败（结构不合法）：'+mcpErrText(r),status:r.status};
    var sid=r.sessionId||'';
    return mcpNotify(m,sid,opts).then(function(nr){
      var warn='';
      if(nr.cancelled)return {ok:false,cancelled:true,unconfirmed:!!nr.unconfirmed,
        error:'已取消'+(nr.unconfirmed?'（Java 未确认终止，不宣称已确认停止）':'')};
      if(nr.timedOut)return {ok:false,timedOut:true,unconfirmed:!!nr.unconfirmed,
        error:'notifications/initialized 超时'+(nr.unconfirmed?'（Java 未确认终止，迟到结果已丢弃）':'（已取消并确认）')};
      if(nr.sessionId)sid=nr.sessionId; // session 轮换：后续请求用新 id
      if(!nr.ok||(nr.data&&nr.data.error))
        warn='notifications/initialized 失败：'+mcpErrText(nr)+'（已继续拉工具，部分服务器不支持通知时可忽略）';
      var tools=[],seenTool={},cursor='',seenCursor={},pages=0;
      function nextPage(){
        var params=cursor?{cursor:cursor}:{};
        return mcpRpc(m,'tools/list',params,sid,opts).then(function(r2){
          if(r2.cancelled)return {ok:false,cancelled:true,unconfirmed:!!r2.unconfirmed,
            error:'已取消'+(r2.unconfirmed?'（Java 未确认终止，不宣称已确认停止）':'')};
          if(r2.timedOut)return {ok:false,timedOut:true,unconfirmed:!!r2.unconfirmed,
            error:'tools/list 超时'+(r2.unconfirmed?'（Java 未确认终止，迟到结果已丢弃）':'（已取消并确认）')};
          if(!r2.ok||!isObj(r2.data)||r2.data.error||!isObj(r2.data.result)||
             !Array.isArray(r2.data.result.tools))
            return {ok:false,error:'tools/list 失败（结构不合法，tools 不是数组）：'+mcpErrText(r2),status:r2.status,sessionId:sid};
          var badTools=0;
          r2.data.result.tools.forEach(function(t){
            var clean=sanitizeMcpTool(t);
            if(!clean){badTools++;return}
            if(seenTool[clean.name])return;
            seenTool[clean.name]=true;tools.push(clean)});
          if(badTools)warn=(warn?warn+'；':'')+'tools/list 有 '+badTools+' 个工具结构不合法已丢弃';
          sid=r2.sessionId||sid;
          cursor=r2.data.result.nextCursor;
          if(cursor!==undefined&&cursor!==null&&typeof cursor!=='string'){
            warn=(warn?warn+'；':'')+'tools/list nextCursor 类型不合法，已停止分页';cursor='';
          }else cursor=cursor||'';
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
var mcpTestGen=0;
function testMcp(i){
  var m=mcpServers()[i];if(!m||!B)return;
  var gen=++mcpTestGen,orig={name:m.name,url:m.url};
  $('mcpOut').style.display='block';$('mcpOut').textContent='连接 '+m.url+' …';
  return guardOnce('testMcp:'+m.url,function(){
    return mcpInitialize(m).then(function(r){
      if(gen!==mcpTestGen)return;
      if(!r.ok){
        var savedFail=mcpSaveServer(i,orig,{tools:[],sessionId:''});
        $('mcpOut').textContent='❌ 未连接：'+r.error+
          (savedFail<0?'（且本地状态保存失败/服务器已删除）':'');
        renderMcp();return;
      }
      var saved=mcpSaveServer(i,orig,{tools:r.tools,sessionId:r.sessionId});
      if(saved<0){
        $('mcpOut').textContent='⚠️ 已连接并拉到工具 '+r.tools.length+
          ' 个，但保存失败（服务器可能已被删除/存储不可用），Agent 不会使用这批工具';
        renderMcp();return;
      }
      renderMcp();
      $('mcpOut').textContent='✅ 已连接，工具 '+r.tools.length+' 个（Agent 可直接调用）'+
        (r.warn?'\n⚠️ '+r.warn:'')+'：\n'+
        r.tools.map(function(t){return '- '+t.name+'：'+(t.description||'')+
          '\n  参数 '+JSON.stringify(t.inputSchema||{}).slice(0,300)}).join('\n');
    });
  },'测试 MCP');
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
    (Array.isArray(m.tools)?m.tools:[]).forEach(function(t0){
      var t=sanitizeMcpTool(t0);if(!t)return;
      var key=mcpToolKey(si,t.name,used);
      mcpTools[key]={server:m,serverIndex:si,tool:t};
    });
  });
  if(typeof renderToolGroups==='function')renderToolGroups();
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
  function doCall(sessionId,retried,retry429){
    return mcpRpc(m,'tools/call',{name:toolName,arguments:args||{}},sessionId,opts)
    .then(function(r){
      if(r.cancelled)return 'ERROR: MCP 调用已取消'
        +(r.unconfirmed?'（Java 未确认终止，不宣称已确认停止）':'');
      if(r.sessionId&&r.sessionId!==sessionId)
        mcpSaveServer(serverIndex,m,{sessionId:r.sessionId}); // session 轮换回存（服务器已删则不存）
      if(!retried&&mcpSessionInvalid(r,!!sessionId)){
        return mcpInitialize(m,opts).then(function(init){
          if(init.cancelled)return 'ERROR: MCP 调用已取消'
            +(init.unconfirmed?'（Java 未确认终止，不宣称已确认停止）':'');
          if(init.timedOut)return 'ERROR: MCP 重新连接超时'
            +(init.unconfirmed?'未确认终止（Java 未在宽限内确认，迟到结果已丢弃）':'（已取消并确认）');
          if(!init.ok)return 'ERROR: MCP session 失效且重新连接失败：'+init.error;
          mcpSaveServer(serverIndex,m,{tools:init.tools,sessionId:init.sessionId});
          return doCall(init.sessionId,true).then(function(txt){
            return init.warn?txt+'\n⚠️ '+init.warn:txt}); // 同一原始工具名重试
        });
      }
      // 429=未受理可安全重试（5xx/断网可能已执行有副作用，不自动重发防重复）
      if(r.status===429&&(retry429||0)<2){
        if(run&&run.stopped)return 'ERROR: MCP 调用已取消（429 重试等待期停止，未重发）';
        return new Promise(function(res){
          var pendId='mcpRetry'+(++seq);
          var timer=setTimeout(function(){
            delete mcpPending[pendId];
            if(run&&run.stopped){res('ERROR: MCP 调用已取消（429 重试等待期停止，未重发）');return}
            res(doCall(sessionId,retried,(retry429||0)+1));
          },2000*((retry429||0)+1));
          if(run)mcpPending[pendId]={run:run,cancel:function(){
            clearTimeout(timer);delete mcpPending[pendId];
            res('ERROR: MCP 调用已取消（429 重试等待期停止，未重发）');}};
        });}
      if(r.timedOut)return r.unconfirmed
        ?'ERROR: MCP 调用超时未确认终止（Java 未在宽限内确认，迟到结果已丢弃）'
        :'ERROR: MCP 调用超时（已取消并确认），可重试或换工具';
      if(r.data&&r.data.error)return 'ERROR: MCP 调用失败：'+mcpErrText(r);
      if(!r.ok)return 'ERROR: MCP 调用失败 HTTP '+r.status+' '+String(r.body||'').slice(0,1000);
      if(r.data&&isObj(r.data.result)){
        if(r.data.result.content!==undefined&&!Array.isArray(r.data.result.content))
          return 'ERROR: MCP 调用结果结构不合法（content 不是数组）';
        var content=r.data.result.content||[];
        var text=content.map(function(c){
          if(!isObj(c))return JSON.stringify(c);
          return typeof c.text==='string'?c.text:JSON.stringify(c)}).join('\n')
          ||(r.data.result.structuredContent!==undefined?
              JSON.stringify(r.data.result.structuredContent).slice(0,6000):
              JSON.stringify(r.data.result).slice(0,6000));
        if(r.data.result.isError===true)return 'ERROR: MCP 工具报错：'+text;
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
 {type:'function',function:{name:'dex_replace_string',description:'Dex 字符串整串精确匹配（非子串）等长替换并修复 checksum/SHA-1，替换后结构/引用索引 validate（不查指令内引用与注解语义）：old 须与 dex 字符串池整条完全一致。原 dex 已无效且替换后仍无效报 failed 不落盘',parameters:{type:'object',properties:{old:{type:'string'},new:{type:'string'},force:{type:'boolean',description:'标识符字符串强制替换（先看引用警告，合法性仍校验）'}},required:['old','new']}}},
 {type:'function',function:{name:'arsc_strings',description:'浏览/搜索 resources.arsc 字符串（子串搜索，offset/limit 分页，默认300封顶1000，结果含 total 与下一页 offset）',parameters:{type:'object',properties:{keyword:{type:'string'},offset:{type:'integer',description:'分页起始，默认0'},limit:{type:'integer',description:'本页条数，默认300封顶1000'}}}}},
 {type:'function',function:{name:'arsc_replace_string',description:'arsc 字符串整串精确匹配（非子串）等长替换，落盘后复读确认：old 须与全局池整条完全一致',parameters:{type:'object',properties:{old:{type:'string'},new:{type:'string'}},required:['old','new']}}},
 {type:'function',function:{name:'read_hex',description:'读文件十六进制段（只读，offset 字节，length 1..2048 默认1024、给多少读多少不抬下限，结果尾部给总字节与本段范围，可翻页）',parameters:{type:'object',properties:{path:{type:'string'},offset:{type:'integer',description:'起始字节，默认0'},length:{type:'integer',description:'读取字节数 1..2048，默认1024'}},required:['path']}}},
 {type:'function',function:{name:'install_apk',description:'安装 APK（root pm 优先，输出/_splits 的 split 与 base 一起 install-multiple；root 不可用改非 root Session 兜底提交等系统确认、不冒充已装），安装后自动启动探活（窗口4-15秒，新进程存活+无新崩溃才 verified；观察到崩溃段=failed 闪退整体 FAILED 不得 partial；second_probe=true 首次后约10秒二次探活，二次崩溃同样 failed）。结果含 S5.1-S5.7 分段与崩溃分类，安装成功≠启动成功≠功能正常（冒烟未测明示）。签名冲突可 uninstall_first 卸载重装，会清数据',parameters:{type:'object',properties:{path:{type:'string'},pkg:{type:'string'},uninstall_first:{type:'boolean'},second_probe:{type:'boolean',description:'二次探活：首次探活后约10秒再查 pid/崩溃段'},smoke_required:{type:'boolean',description:'任务是否定义核心路径要求功能冒烟；不传=未声明（S5不得DONE），false=声明未定义，true=要求冒烟未测不得DONE'}},required:['path']}}},
 {type:'function',function:{name:'launch_app',description:'启动应用并探活：新 pid 存活且无新崩溃才 verified，观察到崩溃段=failed（闪退），旧 pid/未检出（无崩溃证据）降 partial',parameters:{type:'object',properties:{pkg:{type:'string'}},required:['pkg']}}},
 {type:'function',function:{name:'force_stop',description:'强制停止应用',parameters:{type:'object',properties:{pkg:{type:'string'}},required:['pkg']}}},
 {type:'function',function:{name:'merge_splits',description:'实验：合并 split 到工作区（dex 重编号并入、resources.arsc 真合并冲突记 PARTIAL、Manifest split 属性自动清除、lib/res/assets 并入；合并包须实测安装并向用户明示）',parameters:{type:'object',properties:{}}}},
 {type:'function',function:{name:'task_plan',description:'创建/更新结构化任务计划（步骤含依赖/工具/风险/验证/产物），保存到工作区 .ai/task_plan.json 并在任务中心显示。steps 为对象数组 {id,title,stage,dependsOn[],tool,risk,verify,artifact,readOnly}',parameters:{type:'object',properties:{goal:{type:'string'},steps:{type:'array',items:{type:'object'}}},required:['goal','steps']}}},
 {type:'function',function:{name:'task_step',description:'更新任务计划某步状态 queued/running/paused/done/failed/skipped/cancelled，记录输出/错误/耗时',parameters:{type:'object',properties:{id:{type:'string'},status:{type:'string'},output:{type:'string'},error:{type:'string'}},required:['id','status']}}},
 {type:'function',function:{name:'dex_index',description:'Dex 索引摘要：多 dex 的类/方法/字段/字符串计数（定义与引用分开）',parameters:{type:'object',properties:{}}}},
 {type:'function',function:{name:'dex_xref',description:'交叉引用：查谁引用给定类/方法/字段/字符串（指令扫描，limit 默认200封顶1000；常驻存储封顶未存的引用会按需重扫 code 真取回至 limit 条，结果明示 codeRefs/stored/shown 与是否重扫）',parameters:{type:'object',properties:{kind:{type:'string',description:'class/method/field/string'},query:{type:'string'},limit:{type:'integer',description:'显示条数，默认200封顶1000'}},required:['kind','query']}}},
 {type:'function',function:{name:'method_detail',description:'方法详情与 smali 风格反汇编子集（未覆盖指令明示）；Java 反编译用 jadx_decompile',parameters:{type:'object',properties:{className:{type:'string'},methodName:{type:'string'}},required:['className','methodName']}}},
 {type:'function',function:{name:'compare_apk',description:'对比两个 APK：条目增删改/dex/ABI/签名文件/体积差异',parameters:{type:'object',properties:{a:{type:'string'},b:{type:'string'}},required:['a','b']}}},
 {type:'function',function:{name:'apk_deep_analysis',description:'APK深度分析只读：mode=staged 分阶段分析（完整性、Manifest、DEX、资源、索引、加固迹象，结论分已证实/高概率推断/无法判断，阶段结果有缓存，先用它）、locate 按 DEX 逐个检索类/方法/字符串（query 关键词，占内存少，大包优先）、overview统一模型/重复定义与静态不确定、duplicates多dex重复定义、inheritance继承实现(query类名)、call_path静态调用路径(query起点方法 query2终点方法 limit最大深度)、candidates混淆候选排序(query特征字符串，带证据置信不认定业务)',parameters:{type:'object',properties:{mode:{type:'string',enum:['staged','locate','overview','duplicates','inheritance','call_path','candidates']},query:{type:'string'},query2:{type:'string'},limit:{type:'integer'}},required:['mode']}}},
 {type:'function',function:{name:'modify_acceptance',description:'修改事务与分层验收校验只读：steps=PREPARE,SNAPSHOT,APPLY,READBACK,VALIDATE,COMMIT(失败加FAILED,ROLLED_BACK) layers=A-G已达层(如ABC)，跳层/失败未回滚拒绝，不得把打包通过说成功能通过',parameters:{type:'object',properties:{steps:{type:'string'},layers:{type:'string'}},required:['steps','layers']}}},
 {type:'function',function:{name:'workspace_stats',description:'工作区空间占用统计与清理候选（只列出不删除）',parameters:{type:'object',properties:{}}}},
 {type:'function',function:{name:'build_history',description:'读取构建历史（时间/版本/产物/大小/SHA-256/验证档位）',parameters:{type:'object',properties:{}}}},
 {type:'function',function:{name:'screenshot',description:'root 截屏保存到工作区 tests/ 并回报路径（无 root 明示失败）',parameters:{type:'object',properties:{}}}},
 {type:'function',function:{name:'test_script',description:'执行测试脚本步骤（launch/wait/tap/input/back/restart/screenshot/check），逐步报告',parameters:{type:'object',properties:{script:{type:'string'}},required:['script']}}},
 {type:'function',function:{name:'crash_analyze',description:'分析当前 logcat 崩溃：FATAL/ANR/异常类/堆栈顶帧/与目标包相关性',parameters:{type:'object',properties:{}}}},
 {type:'function',function:{name:'resource_lookup',description:'按资源名或 ID 查 resources.arsc 条目与引用',parameters:{type:'object',properties:{query:{type:'string'}},required:['query']}}},
 {type:'function',function:{name:'validate_changes',description:'校验当前工作区修改：Manifest 解析/dex 结构/arsc 复读逐项报告，未验证明示',parameters:{type:'object',properties:{}}}},
 {type:'function',function:{name:'ai_memory_rebuild',description:'由真实分析重建工作区 .ai/ 项目记忆七文件（带时间与来源）',parameters:{type:'object',properties:{}}}},
 {type:'function',function:{name:'smali_export',description:'导出类或方法的 smali 文本（自研反汇编子集，未覆盖指令/try 以标记明示，含标记拒绝补丁；非 baksmali/JADX）',parameters:{type:'object',properties:{className:{type:'string'},methodName:{type:'string'},signature:{type:'string'},dexName:{type:'string'}},required:['className']}}},
 {type:'function',function:{name:'smali_validate',description:'校验 smali 文本（类/方法/指令片段），错误带行号，超出汇编子集明示',parameters:{type:'object',properties:{text:{type:'string'}},required:['text']}}},
 {type:'function',function:{name:'smali_patch_method',description:'smali 补丁写回 dex，backend 二选一：legacy（默认）自研引擎快速路径，不长于原 insns 原地写、更长时带 map_list 的真实 dex 走 data 区重建加长、无 map_list 走重定位，引用须已存在于 id 池、不新增类/方法、switch/fill-array payload 不支持；dexlib2 结构级整 dex 重写（org.smali:dexlib2 2.5.2），可新增字符串/类型/字段/方法引用、新增类/方法/字段、packed/sparse-switch 与 fill-array-data payload，smali 输入为 .method 单方法（目标类须已定义，方法可新增）/.field 字段行/.class 整类（新增或整类替换，替换丢弃原文未写成员与注解）三种子集，不支持 invoke-custom/invoke-polymorphic/const-method-handle/type 与注解，单 dex 上限 16MB 且堆估算守卫、dex 版本>039 拒绝，多 dex 新增类须指定 dexName；两条路径均内存校验通过才落盘并复读验证，失败不落盘，产物结构校验非 ART 验证器',parameters:{type:'object',properties:{className:{type:'string'},methodName:{type:'string'},signature:{type:'string'},smali:{type:'string'},dexName:{type:'string'},backend:{type:'string',enum:['legacy','dexlib2'],description:'legacy=快速等长/加长（引用须已存在）；dexlib2=结构级整写（新增引用/类/方法/payload）'}},required:['className','smali']}}},
 {type:'function',function:{name:'arsc_entries',description:'列 resources.arsc 字符串条目（resId/package/type/key/config/value）',parameters:{type:'object',properties:{limit:{type:'integer'}}}}},
 {type:'function',function:{name:'arsc_entry_edit',description:'按 resId 改已有字符串资源条目值（任意长度，整池重建，落盘复读+一致性检查；新增资源条目未实现）',parameters:{type:'object',properties:{resId:{type:'string'},value:{type:'string'}},required:['resId','value']}}},
 {type:'function',function:{name:'arsc_replace_any_length',description:'arsc 全局池整串精确匹配任意长度替换（整池重建，落盘复读+一致性检查）',parameters:{type:'object',properties:{old:{type:'string'},new:{type:'string'}},required:['old','new']}}},
 {type:'function',function:{name:'arsc_consistency',description:'resources.arsc 结构与引用一致性检查',parameters:{type:'object',properties:{}}}},
 {type:'function',function:{name:'jadx_decompile',description:'jadx-core 只读反编译单个类或单个方法名（全部重载）为 Java 代码，分页输出（offset 续读，默认每页4000字）。只读不写回，结果是反编译推断可能含 JADX WARN 标记、不是原始源码。降级口径：多 dex 只加载目标类所在单个 dex（跨 dex 引用可能未解析），输入超4MB明示降级、超16MB或堆估算不足拒绝（指定 dexName 只喂单 dex 或改用 method_detail）；方法级内部仍整类反编译。同进程运行无进程隔离，重型锁串行',parameters:{type:'object',properties:{className:{type:'string',description:'已定义类全名，如 com.foo.Bar 或 Lcom/foo/Bar;（内部类用 $）'},methodName:{type:'string',description:'可选，只看该方法名全部重载；构造器 <init>'},signature:{type:'string',description:'可选消重载，如 (I)Ljava/lang/String; 或 name(I)V'},dexName:{type:'string',description:'可选指定 dex 文件名；不填自动定位目标所在 dex'},offset:{type:'integer',description:'分页起始字符，默认0'},maxChars:{type:'integer',description:'本页字符数，默认4000，上限20000'}},required:['className']}}},
 {type:'function',function:{name:'dexkit_query',description:'DexKit 混淆定位只读查询（native arm64，同进程无隔离，真机结果未验证前不要当已确认）。mode=find_class（nameContains/superClass/interfaceName/usingString 至少一条件）/find_method（nameContains/declaredClass/returnType/paramTypes逗号分隔/usingString 至少一条件）/find_usage（usingString 必填，列使用该字符串的类与方法）/find_caller（targetClass全名+targetMethod，可选 targetSignature 描述符消重载，列调用方）。searchPackages 逗号分隔限定包前缀，limit 默认50上限200。dexName 可选只查单个 dex；不填且总量超32MB上限时自动按 dex 分批查询合并（跨 dex 联合语义降为分批并集，结果明示）。find_field/注解/usingNumber 等高级 matcher 未暴露，用 dex_xref 兜底',parameters:{type:'object',properties:{mode:{type:'string',enum:['find_class','find_method','find_usage','find_caller']},nameContains:{type:'string'},superClass:{type:'string'},interfaceName:{type:'string'},usingString:{type:'string'},declaredClass:{type:'string'},returnType:{type:'string'},paramTypes:{type:'string',description:'逗号分隔参数类型名，如 int,java.lang.String'},targetClass:{type:'string'},targetMethod:{type:'string'},targetSignature:{type:'string'},searchPackages:{type:'string'},dexName:{type:'string',description:'可选只查单个 dex 文件名'},limit:{type:'integer'}},required:['mode']}}},
 {type:'function',function:{name:'lsposed_plugin_list',description:'列插件中心现有 LSPosed 插件配置（按目标包分组，报已打开/已关闭数；用户在插件中心改的开关以此为准）',parameters:{type:'object',properties:{}}}},
 {type:'function',function:{name:'lsposed_plugin_save',description:'AI 生成/更新 LSPosed 插件配置（不改目标 APK），同步显示在插件中心。action=create/update/enable/disable/delete；type=probe 探针、method_log 方法日志、method_hook 方法 Hook（须 cls+method，可 log_args 记录参数、return_value 修改返回值、arg_rewrite 改写参数、field_set 置 this 字段）或 toast 屏幕提示（text 提示文字，默认注入成功）；或 ui_probe 运行时探针（控件树+性能日志）、recorder 悬浮窗录制（注入后挂控制条，用户开始/暂停/标记/结束录操作，须 target）、ui_rule 录制规则（隐藏/自动点击步骤链，rule_spec 由 recorder_import 生成，默认影子试跑）；target 目标包名留空=所有作用域。保存后须用户确认 LSPosed 作用域并重启目标，看带时间的新日志才算注入成功；prefs 同步失败报 partial 不得宣称生效',parameters:{type:'object',properties:{action:{type:'string',enum:['create','update','enable','disable','delete']},id:{type:'string'},name:{type:'string'},target:{type:'string'},type:{type:'string',enum:['probe','method_log','method_hook','toast','ui_probe','recorder','ui_rule']},cls:{type:'string'},method:{type:'string'},text:{type:'string'},return_value:{type:'string',description:'method_hook 返回值规格 boolean:true/int:0/long:0/float:0/double:0/string:text/null/void，留空只记录不替换'},log_args:{type:'boolean',description:'记录方法参数与原返回值'},signature:{type:'string',description:'方法签名过滤描述符如 (Ljava/lang/String;I)Z，留空=全部重载'},arg_rewrite:{type:'string',description:'method_hook 参数改写规格如 0=boolean:true;1=int:0，调用原方法前替换对应下标参数，留空不改'},field_set:{type:'string',description:'method_hook 字段置位规格如 couldReward=boolean:true，方法被调用时先置 this 对象字段（静态方法置静态字段），留空不置'},rule_spec:{type:'string',description:'ui_rule 录制规则规格（recorder_import 生成，勿手编）；recorder 为悬浮窗录制插件须 target'},enabled:{type:'boolean'}},required:['action']}}},
 {type:'function',function:{name:'lsposed_probe_log',description:'抓 BRIDGE_OK/INJECTED/HOOK_FAIL 注入日志（带时间标注）确认插件是否真进目标进程；旧日志/无时间不得宣称注入成功',parameters:{type:'object',properties:{}}}},
 {type:'function',function:{name:'recorder_import',description:'导入悬浮窗录制并生成插件：读 logcat RECORDER_EXPORT 分片（拼齐验 CRC，不齐拒绝），按选择器四维评分+意图状态机生成 ui_rule（隐藏/自动点击步骤链，默认影子试跑只描边、低置信步禁用、命中多/零停）。action=preview 只预览每步置信，generate 生成插件。用户须先在目标应用悬浮窗开始录制、操作（关闭/跳过按钮直接点生成自动点击，广告本体先点再标记生成隐藏）、结束',parameters:{type:'object',properties:{action:{type:'string',enum:['preview','generate']},name:{type:'string',description:'生成插件名（可选）'}},required:['action']}}},
 {type:'function',function:{name:'capture_stats',description:'查当前抓包文件统计（只读）：总条数/域名分布（封顶20明示）/方法/状态码分布/时间范围。完整抓包在 captures/ 文件里不在对话里，先 stats 再 search/get，不要凭摘要猜样本。file 可选指定 captures/ 内其它 capture-<时间>.json，默认当前引用文件。个人版完整字段/公开版脱敏字段绑构建变体',parameters:{type:'object',properties:{file:{type:'string',description:'可选，captures/ 内抓包文件名，默认当前文件'}}}}},
 {type:'function',function:{name:'capture_search',description:'在当前抓包文件里搜请求（只读）：domain 域名子串/keyword URL路径正文关键词/method/status 可选组合，page/page_size 分页（page_size 上限20）。返回命中总数+本页 id/方法/域名路径（本地去噪：URL解码、埋点折叠、重复合并×N）/状态/时间，不回完整头/正文；无命中明示。拿到 id 后用 capture_get 取单条',parameters:{type:'object',properties:{domain:{type:'string'},keyword:{type:'string'},method:{type:'string'},status:{type:'integer'},page:{type:'integer'},page_size:{type:'integer',description:'每页组数，上限20'},file:{type:'string',description:'可选，captures/ 内抓包文件名，默认当前文件'}}}}},
 {type:'function',function:{name:'capture_get',description:'取当前抓包文件单条/批量完整内容（只读）：id 单条或 ids 批量（上限5，超限明示分批），URL 解码+埋点长参数折叠，正文单条≤4000字明示截断原长，id 不存在明示。先 capture_search 拿 id。个人版完整头值/正文，公开版只有脱敏字段',parameters:{type:'object',properties:{id:{type:'integer'},ids:{type:'array',items:{type:'integer'}},file:{type:'string',description:'可选，captures/ 内抓包文件名，默认当前文件'}}}}},
 {type:'function',function:{name:'capture_report',description:'当前抓包网络行为报告（只读）：耗时p50/p95（未知明示不臆造）/错误率/重定向链/重试嫌疑/敏感字段只计数不回值/域名分布',parameters:{type:'object',properties:{file:{type:'string',description:'可选，captures/ 内抓包文件名，默认当前文件'}}}}},
 {type:'function',function:{name:'hook_lifecycle',description:'插件/Hook生命周期声明校验与manifest兼容只读：stages按序CONFIG_SAVED,INSTALLED,LOADED,HOOK_REGISTERED,TARGET_HIT,BEHAVIOR_VERIFIED，hits命中次数；只校验自报声明自洽、不独立验证生效，配置保存不等于生效',parameters:{type:'object',properties:{stages:{type:'string'},hits:{type:'number'},pluginId:{type:'string'},version:{type:'string'},minHost:{type:'number'},host:{type:'number'}},required:['stages','hits','pluginId','version','minHost','host']}}},
 {type:'function',function:{name:'workbench_report',description:'统一工作台证据盘点只读：五大中心(AI/分析/修改/抓包/插件)文件证据、项目模型清单校验、构建历史、回滚点、交付物APK哈希；文件证据不等于功能成功，无证据报未验证，截断/损坏报PARTIAL',parameters:{type:'object',properties:{}}}},
 {type:'function',function:{name:'final_acceptance',description:'最终验收清单只读：按A-G逐项分有文件证据/无证据未验证/PARTIAL，真机恒未验证不以桌面测试替代，不报通过率',parameters:{type:'object',properties:{}}}},
 {type:'function',function:{name:'task_state',description:'统一任务状态机：action=list 列当前结构化计划全部任务步（无计划明示无任务）；action=query 同 list 读各步状态与合法迁移；action=transition 按合法表迁移一步（须 id+status，done 须带 output 证据，failed 带 error），非法迁移拒绝。无计划明示暂无，不造假任务',parameters:{type:'object',properties:{action:{type:'string',enum:['list','query','transition']},id:{type:'string'},status:{type:'string',enum:['queued','running','paused','done','failed','skipped','cancelled','interrupted']},output:{type:'string'},error:{type:'string'}}}}},
 {type:'function',function:{name:'heavy_isolation',description:'重型隔离：action=query 查分类/预算（tool 可选）；action=submit 提交 jadx/dexkit/search/dex_index/smali/pack 到 :heavy 隔离进程真执行（须 taskId+tool，jadx 带 className，dexkit 带 mode，search 带 query，smali 带 className 可选 methodName/signature）；action=status 须带 taskId 读该任务结果文件+产物哈希判完成，未落盘报 PENDING 不假报完成；action=status 不带 taskId 返回最近重型任务列表（无任务明示）；action=cancel 带 taskId 取消',parameters:{type:'object',properties:{action:{type:'string',enum:['query','submit','status','cancel']},tool:{type:'string'},taskId:{type:'string',description:'submit/status 用；status 不填=列最近任务'},className:{type:'string'},methodName:{type:'string'},mode:{type:'string'},query:{type:'string'},signature:{type:'string'},offset:{type:'integer'},maxChars:{type:'integer'},timeoutMs:{type:'integer'},memoryMb:{type:'integer'}}}}},
 {type:'function',function:{name:'smali_editor',description:'Smali 编辑器后端：action=export 导出类/方法 smali（className 必填）、validate 校验文本（text 必填）、patch 回贴方法（className+methodName+smali 必填，可选 signature/dexName/backend）。复用 smaliExport/smaliValidate/smaliPatch 桥，无桥明示未验证',parameters:{type:'object',properties:{action:{type:'string',enum:['export','validate','patch']},className:{type:'string'},methodName:{type:'string'},signature:{type:'string'},dexName:{type:'string'},text:{type:'string'},smali:{type:'string'},backend:{type:'string',enum:['legacy','dexlib2']}},required:['action']}}},
 {type:'function',function:{name:'plugin_template',description:'插件模板：action=preview 本地生成配置/骨架预览（不保存不启用不注入）；action=generate 走现有 makePlugin 桥生成模板文件（name/pkg/cls/method），无桥明示未验证未生成',parameters:{type:'object',properties:{action:{type:'string',enum:['preview','generate']},name:{type:'string'},pkg:{type:'string'},type:{type:'string',enum:['probe','toast','method_log','method_hook']},cls:{type:'string'},method:{type:'string'},text:{type:'string'}}}}},
 {type:'function',function:{name:'hook_debug',description:'Hook 调试只读：action=log 抓 BRIDGE_OK/INJECTED/HOOK_FAIL 命中日志并计数（无命中明示未验证）；action=lifecycle 同 hook_lifecycle 声明校验（stages/hits/pluginId/version/minHost/host）',parameters:{type:'object',properties:{action:{type:'string',enum:['log','lifecycle']},stages:{type:'string'},hits:{type:'number'},pluginId:{type:'string'},version:{type:'string'},minHost:{type:'number'},host:{type:'number'}}}}},
 {type:'function',function:{name:'ask_user',description:'需要用户拍板时弹选项卡提问：question 为问题，options 为 2-6 个互斥选项（简短明确）。用户点选后结果回传继续任务；用户取消或超时（timeout_sec 默认300秒，30-1800）会明示未拍板，不要假装用户已选择、不要替用户决定不可逆事项。能自己查清的不要问；一次只问一个关键问题',parameters:{type:'object',properties:{question:{type:'string'},options:{type:'array',items:{type:'string'}},timeout_sec:{type:'integer',description:'等待秒数，默认300，30-1800'}},required:['question','options']}}}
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
    t.function.parameters.properties.timeout_sec={type:'integer',description:'命令超时秒，默认设置值（沙箱复制/提交时间不计入）'};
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
function agentToolsAll(run){
  var tools=AGENT_TOOLS_V26.slice();
  Object.keys(mcpTools).forEach(function(name){
    var t=mcpTools[name].tool;
    tools.push({type:'function',function:{name:name,
      description:'[MCP] '+(t.description||t.name),
      parameters:t.inputSchema||{type:'object',properties:{}}}});
  });
  /* 注入模式任务不向模型暴露改包/MCP 工具（执行前拦截仍兜底）；
   * v5.2.0 关掉的工具组同样不下发（执行前拦截兜底防旧断点/幻觉调用） */
  return filterToolsForGroups(filterToolsForMode(tools,run&&run.workMode),run);
}
// v3.5 工具注册表：统一声明能力/类别/schema/超时/只读，Agent 按注册表选工具
var TOOL_CATEGORY={},READONLY_TOOLS={};Object.keys(TOOL_SPECS).forEach(function(n){TOOL_CATEGORY[n]=TOOL_SPECS[n].category;if(TOOL_SPECS[n].readOnly)READONLY_TOOLS[n]=1});
(function registerAllTools(){
  if(typeof TaskEngine==='undefined'||!TaskEngine.registerTool)return;
  AGENT_TOOLS_V26.forEach(function(t){
    var n=t.function.name;
    try{TaskEngine.registerTool(n,TOOL_CATEGORY[n]||'apk',
      t.function.parameters,(TOOL_SPECS[n]?TOOL_SPECS[n].timeoutSec:agentModeCfg().toolTimeoutSec)*1000,
      !!READONLY_TOOLS[n],{overwrite:true})}catch(e){}
  });
})();
function toolEnvelope(name,result){
  if(typeof TaskEngine==='undefined'||!TaskEngine.makeEnvelope)return String(result);
  var pr=parseResult(result);
  /* 信封本身限长 1200：旧版默认 8000 生成后再整串 slice(0,6000)，
   * 会把信封 JSON 从中间截断成非法 JSON 回给模型 */
  return TaskEngine.envelopeToJson(TaskEngine.makeEnvelope({
    operation:name,status:pr.status,
    success:pr.status==='verified',
    data:pr.message,error:pr.status==='failed'?pr.message:null,
    maxLength:1200}),1200);
}
/* Envelope 接线：回模型的结果首行带统一信封（status/success 档位），
 * partial/unverified 的 success=false，模型不得宣称成功。 */
function toolResultForModel(name,result){
  var text=String(result==null?'':result);
  var env=toolEnvelope(name,text);
  /* capture_get 单条正文≤4000、批量≤5 后端总封顶24000明示，
     模型侧上限同步放宽到26000，不在中段静默截断 */
  var cap=name==='capture_get'?26000:6000;
  if(env===text)return text.slice(0,cap);
  var head='[工具信封] '+env+'\n';
  if(head.length+text.length<=cap)return head+text;
  var room=Math.max(0,cap-head.length-60);
  return head+text.slice(0,room)+
    '\n…(工具结果共 '+text.length+' 字，已截断显示前 '+room+' 字，信封完整未截)';
}
function schemaTypeName(v){
  if(v===null)return 'null';if(Array.isArray(v))return 'array';return typeof v}
function validateAgainstSchema(schema,args,label){
  if(!isObj(schema))return '';
  if(!isObj(args))return label+' 参数须为对象';
  var props=isObj(schema.properties)?schema.properties:{};
  var required=Array.isArray(schema.required)?schema.required:[];
  for(var i=0;i<required.length;i++){
    if(args[required[i]]===undefined)
      return label+' 缺必填参数 '+required[i]+'，已拒绝未执行（不会用 null/空值覆盖）';
  }
  var keys=Object.keys(args);
  for(var j=0;j<keys.length;j++){
    var k=keys[j],v=args[k],spec=props[k];
    if(!spec){
      if(schema.additionalProperties===false||label.indexOf('MCP')!==0)
        return label+' 含未知参数 '+k+'，已拒绝未执行';
      continue;
    }
    if(!isObj(spec))continue;
    if(Array.isArray(spec.enum)&&spec.enum.indexOf(v)<0)
      return label+' 参数 '+k+' 须为 '+spec.enum.join('/')+'，收到 '+JSON.stringify(v);
    var t=spec.type;
    if(t==='boolean'&&typeof v!=='boolean')
      return label+' 参数 '+k+' 须为布尔 true/false，收到 '+schemaTypeName(v)+' '+
        JSON.stringify(v)+'，已拒绝未执行（字符串 "false" 不会当 true）';
    if(t==='string'&&typeof v!=='string')
      return label+' 参数 '+k+' 须为字符串，收到 '+schemaTypeName(v);
    if(t==='integer'&&!Number.isInteger(v))
      return label+' 参数 '+k+' 须为整数，收到 '+schemaTypeName(v)+' '+JSON.stringify(v);
    if(t==='number'&&(typeof v!=='number'||!Number.isFinite(v)))
      return label+' 参数 '+k+' 须为数字，收到 '+schemaTypeName(v);
    if(t==='array'){
      if(!Array.isArray(v))return label+' 参数 '+k+' 须为数组，收到 '+schemaTypeName(v);
      if(isObj(spec.items)&&spec.items.type==='string'&&
         v.some(function(x){return typeof x!=='string'}))
        return label+' 参数 '+k+' 须为字符串数组';
    }
    if(t==='object'&&!isObj(v))
      return label+' 参数 '+k+' 须为对象，收到 '+schemaTypeName(v);
  }
  return '';
}
function validateToolArgs(name,args){
  if(!isObj(args))return '工具 '+name+' 参数须为对象，已拒绝未执行';
  if(name.indexOf('mcp__')===0){
    var entry=(typeof mcpTools!=='undefined')?mcpTools[name]:null;
    if(!entry)return ''; // 不存在由 callMcpTool 报错
    return validateAgainstSchema(entry.tool.inputSchema,args,'MCP 工具 '+entry.tool.name);
  }
  var tool=null;
  (typeof AGENT_TOOLS_V26!=='undefined'?AGENT_TOOLS_V26:[]).forEach(function(t){
    if(t.function&&t.function.name===name)tool=t});
  if(!tool)return '';
  var err=validateAgainstSchema(tool.function.parameters,args,'工具 '+name);
  if(err)return err;
  var nonEmpty={path:1,from:1,to:1,cmd:1,keyword:1,old:1,pkg:1};
  if(name==='arsc_strings')delete nonEmpty.keyword;
  for(var k in nonEmpty)
    if(args[k]!==undefined&&typeof args[k]==='string'&&!args[k].trim())
      return '工具 '+name+' 参数 '+k+' 不能为空';
  if(name==='dex_search'&&args.mode!==undefined&&
     ['strings','classes','methods','all'].indexOf(args.mode)<0)
    return '工具 dex_search 参数 mode 须为 strings/classes/methods';
  if(name==='run_command'&&args.timeout_sec!==undefined&&
     (args.timeout_sec<1||args.timeout_sec>3600))
    return '工具 run_command 参数 timeout_sec 须为 1..3600';
  if(name==='jadx_decompile'){
    if(!args.className||!String(args.className).trim())
      return '工具 jadx_decompile 参数 className 不能为空';
    if(args.offset!==undefined&&args.offset<0)
      return '工具 jadx_decompile 参数 offset 须为非负整数';
    if(args.maxChars!==undefined&&(args.maxChars<500||args.maxChars>20000))
      return '工具 jadx_decompile 参数 maxChars 须为 500..20000';
  }
  if(name==='capture_search'){
    if(args.page!==undefined&&args.page<1)
      return '工具 capture_search 参数 page 须为正整数';
    if(args.page_size!==undefined&&args.page_size<1)
      return '工具 capture_search 参数 page_size 须为正整数（上限20，超限后端封顶明示）';
    if(args.status!==undefined&&(args.status<0||args.status>999))
      return '工具 capture_search 参数 status 须为 0..999 状态码';
  }
  if(name==='capture_get'){
    if(args.id===undefined&&args.ids===undefined)
      return '工具 capture_get 须给 id 或 ids（先 capture_search 拿 id）';
    if(args.ids!==undefined&&(!Array.isArray(args.ids)
        ||args.ids.some(function(x){return !Number.isInteger(x)})))
      return '工具 capture_get 参数 ids 须为整数数组（上限5，超限后端明示分批）';
  }
  if(name==='read_hex'){
    if(args.offset!==undefined&&(!Number.isInteger(args.offset)||args.offset<0))
      return '工具 read_hex 参数 offset 须为非负整数';
    if(args.length!==undefined&&(!Number.isInteger(args.length)
       ||args.length<1||args.length>2048))
      return '工具 read_hex 参数 length 须为 1..2048 整数（默认1024）';}
  if(name==='dexkit_query'&&args.limit!==undefined&&
     (!Number.isInteger(args.limit)||args.limit<1||args.limit>200))
    return '工具 dexkit_query 参数 limit 须为 1..200 整数';
  if(name==='dex_xref'&&args.limit!==undefined&&
     (!Number.isInteger(args.limit)||args.limit<1||args.limit>1000))
    return '工具 dex_xref 参数 limit 须为 1..1000 整数（默认200）';
  if(name==='arsc_strings'){
    if(args.offset!==undefined&&(!Number.isInteger(args.offset)||args.offset<0))
      return '工具 arsc_strings 参数 offset 须为非负整数';
    if(args.limit!==undefined&&(!Number.isInteger(args.limit)||args.limit<1||args.limit>1000))
      return '工具 arsc_strings 参数 limit 须为 1..1000 整数（默认300）';}
  if(name==='task_state'&&args.action!==undefined&&
     ['list','query','transition'].indexOf(args.action)<0)
    return '工具 task_state 参数 action 须为 list/query/transition';
  if(name==='heavy_isolation'&&args.action!==undefined&&
     ['query','submit','status','cancel'].indexOf(args.action)<0)
    return '工具 heavy_isolation 参数 action 须为 query/submit/status/cancel（status 不带 taskId 列最近任务）';
  if(name==='manifest_edit'&&args.exported!==undefined){
    for(var c in args.exported)
      if(typeof args.exported[c]!=='boolean')
        return '工具 manifest_edit 参数 exported.'+c+' 须为布尔 true/false，收到 '+
          JSON.stringify(args.exported[c])+'，已拒绝未执行';
  }
  if(name==='todo_write'&&args.items.length>100)
    return '工具 todo_write 参数 items 最多 100 项';
  if(name==='ask_user'){
    if(!args.question||!String(args.question).trim())
      return '工具 ask_user 参数 question 不能为空';
    if(String(args.question).length>500)
      return '工具 ask_user 参数 question 最多 500 字';
    if(!Array.isArray(args.options)||args.options.length<2||args.options.length>6)
      return '工具 ask_user 参数 options 须为 2-6 个选项';
    var seenOpt={};
    for(var oi=0;oi<args.options.length;oi++){
      var ov=String(args.options[oi]==null?'':args.options[oi]).trim();
      if(!ov)return '工具 ask_user 选项不能为空';
      if(ov.length>120)return '工具 ask_user 单个选项最多 120 字';
      if(seenOpt[ov])return '工具 ask_user 选项重复：'+ov;
      seenOpt[ov]=1;}
    if(args.timeout_sec!==undefined&&
       (args.timeout_sec<30||args.timeout_sec>1800))
      return '工具 ask_user 参数 timeout_sec 须为 30..1800';
  }
  if(name==='apply_edits'){
    if(!args.edits.length||args.edits.length>40)return 'apply_edits 每次 1 到 40 项修改';
    for(var ei=0;ei<args.edits.length;ei++){
      var e=args.edits[ei],props=tool.function.parameters.properties.edits.items;
      var eerr=validateAgainstSchema(props,e,'apply_edits 第 '+(ei+1)+' 项');if(eerr)return eerr;
      if(e.action==='replace'&&!e.expected_old)return 'apply_edits 第 '+(ei+1)+' 项缺 expected_old';
      if(e.action!=='delete'&&e.text===undefined)return 'apply_edits 第 '+(ei+1)+' 项缺 text';
      if(e.expected_count!==undefined&&e.expected_count<1)return 'apply_edits 第 '+(ei+1)+' 项 expected_count 须为正整数'}}
  if(name==='replace_text'){
    if(!args.expected_old)return 'replace_text expected_old 不能为空';
    if(args.expected_old.length>1024*1024)return 'replace_text expected_old 超过 1MB';
    if(String(args.replacement||'').length>4*1024*1024)return 'replace_text replacement 超过 4MB';
    if(args.expected_count!==undefined&&(!Number.isInteger(args.expected_count)||args.expected_count<1||args.expected_count>10000))
      return 'replace_text expected_count 须为 1..10000';
  }
  if(name==='project_memory_write'&&memorySecretLike(args.content))
    return 'project_memory_write 疑似含密钥/口令，已拒绝写入项目记忆';
  return '';
}
var CONFIRM_TOOLS={};Object.keys(TOOL_SPECS).forEach(function(n){if(TOOL_SPECS[n].confirm)CONFIRM_TOOLS[n]=1});
function confirmToolIfNeeded(name,args,run){
  var collab=!!(run&&run.modeCfg&&run.modeCfg.confirmBeforeWrite);
  if(!confirmExecOn()&&!collab)return true;
  if(collab&&!confirmExecOn()&&typeof toolIsWrite==='function'&&!toolIsWrite(name))
    return true; /* 协作模式只确认写操作，只读不打扰 */
  /* write_file/replace_text 的确认延后到 diff 预览之后（见 confirmDiffIfNeeded），
     不在看 diff 前先确认、预览后无拒绝机会。 */
  if(name==='write_file'||name==='replace_text'||name==='apply_edits')return true;
  if(name.indexOf('mcp__')!==0&&!CONFIRM_TOOLS[name])return true;
  return confirm('AI 要执行 '+name+'：'+JSON.stringify(args).slice(0,500)+
    '\n（这是参数预览，不是 diff）\n确定执行？');
}
/* diff 审批：确认开关开时先展开 diff 预览再 confirm，拒绝不落盘；
   开关关时仍展开预览记录、直接执行。返回 {ok,el}，el 供事后更新成败标签。 */
function confirmDiffIfNeeded(path,oldStr,newStr,run){
  var needConfirm=confirmExecOn()||!!(run&&run.modeCfg&&run.modeCfg.confirmBeforeWrite);
  var el=showDiff(path,oldStr,newStr,needConfirm?'落盘前预览·待确认':'落盘前预览');
  if(!needConfirm)return {ok:true,el:el};
  if(confirm('AI 要修改 '+path+'，diff 已在上方对话区展开预览（未落盘）。\n确定写入？'))
    return {ok:true,el:el};
  if(!updateDiffLabel(el,'已拒绝·未落盘'))
    chatSink.html='<div class="queue-item">🚫 已拒绝修改 '+esc(path)+'（diff 预览后拒绝，未落盘）</div>';
  return {ok:false,el:el};
}
function applyEditsTool(args,run){
  if(!wsPath)return Promise.resolve('ERROR: 未选择工作区');
  var json=JSON.stringify(args.edits);
  return bridgeCall('previewEdits',[json],run).then(function(r){
    if(String(r).indexOf('ERROR')===0)return r;
    var files;try{files=JSON.parse(r)}catch(e){return 'ERROR: 修改内容过多，无法完整预览，未修改任何文件，请分批'}
    if(!files.length)return '修改前后内容相同，没有写入';
    if(run&&run.stopped)return 'ERROR: 已取消，未修改任何文件';
    var need=confirmExecOn()||!!(run&&run.modeCfg&&run.modeCfg.confirmBeforeWrite),expected={};
    var els=files.map(function(f){expected[f.path]=f.before;
      return showDiff(f.kind+' '+f.path+' 第 '+f.line+' 行附近',f.old,f['new'],need?'落盘前预览·待确认':'落盘前预览')});
    function mark(t){els.forEach(function(el){updateDiffLabel(el,t)})}
    if(need&&!confirm('AI 要一起修改 '+files.length+' 个文件，diff 已在对话区预览（未落盘）。\n确定写入？')){
      mark('已拒绝·未落盘');return '用户拒绝（已预览 diff，未落盘）'}
    return bridgeCall('applyEdits',[wsPath,json,JSON.stringify(expected)],run).then(function(w){
      var ok=String(w).indexOf('[状态: verified]')===0;
      mark(ok?'已写入·verified':'写入失败·全部未改');
      if(ok){if(expected[editPath]!==undefined)markEditorStale('Agent 已修改当前打开文件');renderFiles()}
      return w})})}
function diffOutcome(el,path,okLabel,failLabel,ok){
  if(updateDiffLabel(el,ok?okLabel:failLabel))return;
  chatSink.html='<div class="queue-item">'+(ok?'✅ ':'❌ ')+esc(path)+'（'+esc(ok?okLabel:failLabel)+'）</div>';
}
/* 迭代9 写操作串行锁：所有非只读工具（含能力未知的 MCP，保守按写）
 * 共用一把 FIFO 锁，diff 预览确认也在锁内（预览与落盘之间不被另一写
 * 操作插队改文件）。只读工具不进锁可并行。排队等待明示，不假装已执行。
 * 锁实现 TaskEngine.createWriteLock（task.js 纯逻辑，有单测）。 */
var toolWriteLock=(typeof TaskEngine!=='undefined'&&TaskEngine.createWriteLock)
  ?TaskEngine.createWriteLock():null;
/* 10.0.0 同工作区写串行、不同工作区可并行；未知工作区用全局锁保守串行。
 * toolWriteLock 保留为全局/兼容锁与状态展示。 */
var toolWriteLocks={};
function toolWriteLockFor(ws){
  if(!toolWriteLock)return null;
  var key=ws?String(ws):'__global__';
  if(key==='__global__')return toolWriteLock;
  if(!toolWriteLocks[key])toolWriteLocks[key]=TaskEngine.createWriteLock();
  return toolWriteLocks[key]}
function toolIsWrite(name){
  name=String(name||'');
  if(name.indexOf('mcp__')===0)return true;
  var spec=TOOL_SPECS[name];
  if(!spec)return true; // 未知工具保守按写串行
  return !spec.readOnly;
}
function runToolAsync(name,args,run){
  if(run&&run.stopped)return Promise.resolve('ERROR: 已取消（未执行 '+name+'）');
  var wsLock=toolWriteLockFor(typeof wsPath!=='undefined'?wsPath:'');
  if(!wsLock||!toolIsWrite(name))return runToolAsyncInner(name,args,run);
  var owner=(run&&run.taskId)||(run&&run.snapOwner)||'manual';
  var acquireP=wsLock.acquire(owner,String(name),function(wait){
    chatSink.html='<div class="queue-item queue-head">⏳ 写操作排队等待串行锁（FIFO）：'+esc(name)+
      '（当前持有 '+(wait.holder?esc(wait.holder.label):'?')+
      '，队列 '+wait.queueLength+'；点停止可取消等待，未执行不假装）</div>';
  });
  if(run){ /* 停止时取消等待者，不占死 chain */
    if(!run.lockCancelFns)run.lockCancelFns=[];
    run.lockCancelFns.push(acquireP.cancel);
  }
  return acquireP.then(function(release){
    if(run&&run.stopped){release();return 'ERROR: 已取消（等待写锁期间停止，未执行 '+name+'）'}
    return Promise.resolve().then(function(){return runToolAsyncInner(name,args,run)})
      .then(function(r){release();return r},
            function(e){release();throw e});
  },function(e){
    if(e&&e.code==='LOCK_CANCELLED')
      return 'ERROR: 已取消（等待写串行锁时停止，未执行 '+name+'）';
    if(e&&e.code==='LOCK_TIMEOUT')
      return 'ERROR: 等待同工作区写串行锁超时，未执行 '+name+'（不强夺持有者）';
    throw e;
  });
}
function runToolAsyncInner(name,args,run){
  return new Promise(function(resolve){
    try{
      name=String(name||'');
      if(!isObj(args)){resolve('ERROR: 工具 '+name+' 参数须为对象，已拒绝未执行');return}
      var verr=validateToolArgs(name,args);
      if(verr){resolve('ERROR: '+verr);return}
      var _np=normalizeToolPaths(name,args);
      if(_np.error){resolve('ERROR: '+_np.error);return}
      args=_np.args;
      var modeBlock=modeToolBlockReason(name,args,run&&run.workMode,wsPath);
      if(modeBlock){resolve('ERROR: '+modeBlock);return}
      var groupBlock=toolGroupBlockReason(name,run);
      if(groupBlock){resolve('ERROR: '+groupBlock);return}
      var planBlock=planGateBlockReason(name,run);
      if(planBlock){resolve('ERROR: '+planBlock);return}
      if(!confirmToolIfNeeded(name,args,run)){resolve('用户拒绝');return}
      if(name.indexOf('mcp__')===0){
        // MCP 拒绝/抛错走 ERROR 回传，Promise 必须 settle（旧版无 catch 会挂死 Agent）
        Promise.resolve().then(function(){return callMcpTool(name,args,run)})
          .then(resolve,function(e){resolve('ERROR: MCP 调用失败：'+((e&&e.message)||e))});
        return}
      if(name==='todo_write'){if(!setProjectPlan(args.items)){resolve('ERROR: 任务计划保存失败');return}if(run){run._planReady=true;renderPlanCard(run)}resolve('清单已更新并保存到当前工作区；共 '+projectPlan().length+' 项，用户可在对话顶部勾选完成状态。');return}
      if(name==='ask_user'){askUserTool(args,run).then(resolve,function(e){resolve('ERROR: ask_user 失败：'+((e&&e.message)||e))});return}
      if(name==='project_memory_read'){resolve(projectMemory()||'（当前工作区暂无项目记忆）');return}
      if(name==='project_memory_write'){
        var plan=projectMemoryWritePlan(projectMemory(),args.content,args.mode,!!wsPath);
        if(plan.error){resolve('ERROR: '+plan.error);return}
        if(!projectStoreSet('project_memory',plan.value)){resolve('ERROR: 项目记忆写入本机存储失败');return}
        loadProjectMemoryUi();
        resolve('项目记忆已保存到当前工作区（'+plan.mode+'，共 '+plan.value.length+' 字）；仅存本机。');return}
      if(name==='lsposed_plugin_list'){resolve(lsposedAiList());return}
      if(name==='lsposed_plugin_save'){resolve(lsposedAiSave(args));return}
      if(name==='recorder_import'){recorderAiImport(args).then(resolve,function(e){resolve('ERROR: recorder_import 失败：'+((e&&e.message)||e))});return}
      if(name==='analyze'){
        if(report&&reportForWs===wsPath&&!report.error){
          resolve((reportRestored?'⚠️ 这是恢复的旧报告，可能已过期\n':'')+trunc(JSON.stringify(report),6000));return}
        if(!wsPath){resolve('ERROR: 尚未选择工作区，无报告可生成（先 workshop_select_workspace）');return}
        ensureWorkspaceReport().then(function(g){
          if(g.ok&&report&&reportForWs===wsPath)
            resolve(trunc(JSON.stringify(report),6000));
          else resolve('ERROR: 当前工作区暂无报告，现场生成失败：'+g.note+'，不要用旧报告');},
          function(e){resolve('ERROR: 当前工作区暂无报告，现场生成异常：'+((e&&e.message)||e))});
        return}
      var call=null;
      if(name==='lsposed_probe_log'){
        call=bridgeCall('runShellTimeout',
          ['logcat -d -t 3000 | grep -iE "BRIDGE_OK|INJECTED|HOOK_FAIL"',true,30],run)
          .then(function(r){
            var raw=String(r==null?'':r);
            if(raw.indexOf('ERROR')===0)return raw;
            var lines=raw.split('\n').filter(function(x){
              return x.trim()&&!/^\[exit=-?\d+\]$/.test(x.trim())&&x.trim()!=='[stderr]'});
            if(!lines.length)return '[状态: unverified] 无注入日志（最近3000行）：确认 LSPosed 启用工坊+勾目标作用域，强停重启目标后立刻再查；不要宣称注入成功';
            var body=lines.join('\n');
            if(body.length>5000)body='…只显示尾部5000字\n'+body.slice(-5000);
            return probeLogAnnotate(lines)+body});
      }
      else if(name==='list_dir')call=bridgeCall('listDir',[args.path||wsPath],run)
        .then(function(r){
          if(String(r).indexOf('ERROR')===0)return r;
          try{var arr=JSON.parse(r);
            if(!Array.isArray(arr))return 'ERROR: list_dir 结果结构不合法';
            var omitted=0;arr=arr.filter(function(f){if(isObj(f)&&f._truncatedForWebView){omitted=+f._omitted||0;return false}return true});
            var lines=arr.filter(function(f){return isObj(f)}).map(function(f){
              return (f.dir?'[dir] ':'')+strOr(f.path||f.name)+(f.dir?'':' '+fmtSize(+f.size||0))+
                (f.modified?' [已改]':'')});
            return lines.slice(0,500).join('\n')+
              (omitted?'\n…（目录过大，桥层已按条目截断，省略 '+omitted+' 项）':'')+
              (lines.length>500?'\n…（共 '+lines.length+' 项，只显示前 500，已截断）':'')||'（空目录）';
          }catch(e){return String(r)}});
      else if(name==='read_file'){
        var rfOff=args.offset===undefined?0:args.offset;
        if(!Number.isInteger(rfOff)||rfOff<0){resolve('ERROR: read_file offset 须为非负整数');return}
        var rfLen=Math.max(1,Math.min(args.length||4000,4000));
        call=bridgeCall('readFileRange',[args.path,rfOff,rfLen],run)
        .then(function(r){if(String(r).indexOf('ERROR')===0)return r;
          var d;try{d=JSON.parse(r)}catch(e){return 'ERROR: read_file 结果解析失败'}
          var bad=validRange(d,d.offset===undefined?rfOff:+d.offset);
          if(bad)return 'ERROR: 工具错误：read_file '+bad;
          var actual=(d.offset===undefined?rfOff:+d.offset);
          return '[read_file 本段实际起始字节 offset='+actual+
            (actual!==rfOff?'（请求 '+rfOff+'，UTF-8 边界对齐后移）':'')+
            '，到字节 '+d.next+'，共 '+d.total+' 字节]\n'+d.content+
            (d.truncated?'\n…(未读完，下一段请用 offset='+d.next+' 续读)':'\n(已读完)')});
      }
      else if(name==='search_workspace'){
        if(args.regex){var badRe=dangerousRegex(args.keyword||'');
          if(badRe){resolve('ERROR: '+badRe);return}}
        call=bridgeCall('searchWorkspaceEx',[wsPath,args.keyword,args.regex===true,args.exts||''],run)
          .then(function(r){
            if(String(r).indexOf('ERROR')===0)return r;
            try{var d=JSON.parse(r);
              if(!isObj(d)||!Array.isArray(d.hits))return 'ERROR: search_workspace 结果结构不合法';
              var hits=d.hits.filter(function(h){return typeof h==='string'})
                .map(function(h){return h.replace(/[\x00-\x08\x0b\x0c\x0e-\x1f\x7f]/g,'�')});
              return '共 '+hits.length+' 条命中'+((d.truncated||hits.length>=200)?
                '（已截断：达上限 200，可能还有更多）':'')+
                (d.binarySkipped?'（二进制文件跳过 '+d.binarySkipped+' 个）':'')+
                (d.largeSkipped?'（超过大小上限未搜索 '+d.largeSkipped+' 个，用 unified_search）':'')+
                '\n'+hits.join('\n');
            }catch(e){return String(r)}});
      }
      else if(name==='dex_search')call=bridgeCall('dexSearch',[wsPath||(current&&current.path),args.keyword,args.mode||'strings'],run)
        .then(function(r){if(String(r).indexOf('ERROR')===0)return r;
          var d;try{d=JSON.parse(r)}catch(e){return 'ERROR: dex_search 结果解析失败'}
          if(!isObj(d)||!Array.isArray(d.hits))return 'ERROR: dex_search 结果结构不合法';
          d.hits=d.hits.filter(function(h){return typeof h==='string'});
          return dexResultHead(d,args.mode||'strings')+'\n'+d.hits.join('\n')});
      else if(name==='unified_search')call=bridgeCall('unifiedSearch',[wsPath,args.keyword,300],run)
        .then(function(r){if(String(r).indexOf('ERROR')===0)return r;
          var d;try{d=JSON.parse(r)}catch(e){return 'ERROR: unified_search 结果解析失败'}
          if(!isObj(d)||!Array.isArray(d.hits))return 'ERROR: unified_search 结果结构不合法';
          var by=d.totalByKind||{};
          var head='共 '+d.total+' 条（显示 '+d.hits.length+(d.truncated?'，已截断':'')+'）类 '+(by['class']||0)+' 方法 '+(by.method||0)+' 字段 '+(by.field||0)+' 字符串 '+(by.string||0)+' arsc '+(by.arsc||0)+' 文件 '+(by.file||0)+' · 显示分布 '+JSON.stringify(d.shownByKind||{})+' · '+d.dexCount+' dex · 扫文本 '+d.filesScanned+(d.filesSkippedBinary?' · 二进制跳过 '+d.filesSkippedBinary:'')+(d.longLinesTruncated?' · 超长行 '+d.longLinesTruncated+'（已全行扫描）':'');
          if((d.errors||[]).length)head+='\n⚠️ '+d.errors.join('\n');
          return head+'\n'+d.hits.map(function(h){return '['+h.kind+'] '+h.title+(h.detail?'  '+h.detail:'')}).join('\n')});
      else if(name==='write_file')call=bridgeCall('readFile',[args.path],run).then(function(old){
        if(run&&run.stopped)return 'ERROR: 已取消';
        var oldStr=String(old==null?'':old);
        var oldErr=oldStr.indexOf('ERROR')===0?oldStr:'';
        if(!oldErr&&bridgeTextTruncated(oldStr))
          oldErr='旧内容超过桥回调上限已被截断，diff 不可比';
        // 读不到旧文件（不存在/二进制/过大）时 diff 无从比对：明示不可比，
        // 不把新内容整表当新增行冒充 diff；确认开关开时仍须先确认才落盘
        var diffEl=null;
        if(oldErr){
          if((confirmExecOn()||(run&&run.modeCfg&&run.modeCfg.confirmBeforeWrite))&&!confirm('AI 要写入 '+args.path+'，旧内容不可读、diff 不可比（'+
              oldErr.slice(0,120)+'）。\n确定写入？'))
            return '用户拒绝（旧内容不可读、diff 不可比，未落盘）';
        }else{
          var appr=confirmDiffIfNeeded(args.path,oldStr,args.content,run);
          diffEl=appr.el;
          if(!appr.ok)return '用户拒绝（已预览 diff，未落盘）';
          if(run&&run.stopped){diffOutcome(diffEl,args.path,'已写入','已取消·未落盘',false);
            return 'ERROR: 已取消';}
        }
        return bridgeCall('writeFile',[args.path,args.content],run).then(function(r){
          if(r==='OK'||String(r).indexOf('OK\n')===0){
            if(oldErr)chatSink.html='<details class="diff"><summary>'+esc(args.path)+
              '（已写入；旧内容不可读，diff 不可比：'+esc(oldErr.slice(0,120))+'）</summary></details>';
            else diffOutcome(diffEl,args.path,'已写入','写入失败·未确认落盘',true);
            if(editPath===args.path)markEditorStale('Agent 已写入当前打开文件');
            renderFiles();
          }else if(oldErr){
            chatSink.html='<details class="diff"><summary>'+esc(args.path)+
              '（写入失败·未确认落盘；旧内容不可读，diff 不可比）</summary></details>';
          }else diffOutcome(diffEl,args.path,'已写入','写入失败·未确认落盘',false);
          return r})});
      else if(name==='apply_edits')call=applyEditsTool(args,run);
      else if(name==='replace_text'){
        var patchPath=args.path;
        call=bridgeCall('readFile',[patchPath],run).then(function(old){
          if(run&&run.stopped)return 'ERROR: 已取消';
          var oldStr=String(old==null?'':old);
          var diffEl=null,previewed=false;
          if(bridgeTextTruncated(oldStr)){
            if(confirmExecOn()&&!confirm('AI 要精确补丁 '+patchPath+
                '，旧内容已被桥截断、diff 不可比（后端仍按完整文件精确匹配校验）。\n确定执行？'))
              return '用户拒绝（旧内容截断、diff 不可比，未落盘）';
          }else if(oldStr.indexOf('ERROR')!==0){
            var parts=oldStr.split(args.expected_old);
            if(parts.length-1===(args.expected_count||1)){
              var appr2=confirmDiffIfNeeded(patchPath,oldStr,parts.join(args.replacement),run);
              diffEl=appr2.el;previewed=true;
              if(!appr2.ok)return '用户拒绝（已预览 diff，未落盘）';
            }else if(confirmExecOn()&&!confirm('AI 要精确补丁 '+patchPath+
                '，但当前命中 '+(parts.length-1)+' 处与 expected_count '+
                (args.expected_count||1)+' 不符，后端将拒绝。\n仍提交？'))
              return '用户拒绝（命中数不符，未落盘）';
          }else if(confirmExecOn()&&!confirm('AI 要精确补丁 '+patchPath+
              '，旧内容不可读、diff 不可比（'+oldStr.slice(0,120)+'）。\n确定执行？'))
            return '用户拒绝（旧内容不可读、diff 不可比，未落盘）';
          if(run&&run.stopped){
            if(previewed)diffOutcome(diffEl,patchPath,'已写入','已取消·未落盘',false);
            return 'ERROR: 已取消';}
          return bridgeCall('replaceText',[patchPath,args.expected_old,args.replacement,
          args.expected_count||1],run).then(function(r){
            if(String(r).indexOf('[状态: verified]')===0){
              if(previewed)diffOutcome(diffEl,patchPath,'已写入·verified','写入失败·未落盘',true);
              if(editPath===patchPath)markEditorStale('Agent 已执行精确补丁，请重新载入文件');
              renderFiles();
              return r+'\n提示：后端已在工作区锁内完成匹配校验、快照捕获和原子写入。';
            }
            if(previewed)diffOutcome(diffEl,patchPath,'已写入·verified','补丁失败·未落盘',false);
            return r;
          });});
      }
      else if(name==='run_command'){
        /* v4.4.26：只读命令（grep/find/cat/ls 等严格白名单）未显式
         * sandbox=true 时默认直跑，不整区拷贝（大工作区拷贝+哈希
         * 又慢又易误拒）；写命令默认真沙箱隔离副本+commit
         * （commit=false 只报 diff）；sandbox=false 显式直跑。无工作区
         * 明示直跑。注入模式 Java 侧强制 commit=false 且写命令拦截。
         * 沙箱失败不中断任务：只读命令自动降级直跑重试一次（无未
         * 确认停止标记时），写命令明示未落原区回模型继续后续步骤。 */
        var readOnlyCmd=(typeof isReadOnlyShellCmd==='function')
          &&isReadOnlyShellCmd(args.cmd);
        if(args.sandbox===false){
          call=bridgeCall('runShellTimeout',[args.cmd,args.root===true,args.timeout_sec||toolTimeoutSec(),wsPath||''],run)
            .then(function(r){return String(r)+'\n[sandbox] sandbox=false 显式直跑，无隔离保护'});
        }else if(args.sandbox!==true&&readOnlyCmd){
          call=bridgeCall('runShellTimeout',[args.cmd,args.root===true,args.timeout_sec||toolTimeoutSec(),wsPath||''],run)
            .then(function(r){return String(r)+'\n[sandbox] 只读命令默认直跑，未整区拷贝进沙箱'});
        }else if(!wsPath){
          call=bridgeCall('runShellTimeout',[args.cmd,args.root===true,args.timeout_sec||toolTimeoutSec(),wsPath||''],run)
            .then(function(r){return String(r)+'\n[sandbox] 无工作区无法沙箱，已直跑（无隔离保护）；打开工作区后写命令默认走沙箱'});
        }else{
          call=bridgeCall('runShellSandboxed',[args.cmd,args.root===true,args.timeout_sec||toolTimeoutSec(),args.commit!==false,wsPath||''],run)
            .then(function(r){
              var text=String(r);
              var sandboxFailed=text.indexOf('ERROR: 沙箱')===0;
              if(!sandboxFailed)return r;
              try{if(B&&B.flightLogJs)B.flightLogJs('SANDBOX',
                '沙箱失败不中断 readOnly='+readOnlyCmd+' '+text.slice(0,160))}catch(e){}
              if(readOnlyCmd&&text.indexOf('[[UNCONFIRMED_STOP]]')<0){
                return bridgeCall('runShellTimeout',
                  [args.cmd,args.root===true,
                   args.timeout_sec||toolTimeoutSec(),wsPath||''],run)
                  .then(function(r2){return String(r2)
                    +'\n[sandbox] 沙箱失败已自动降级直跑（只读命令，'
                    +'未整区拷贝）；原沙箱错误: '+text.slice(0,300)});
              }
              return text+'\n[sandbox] 沙箱失败未落原区，任务未中断：'
                +'可拆小命令重试、改用文件工具，或显式 sandbox=false '
                +'直跑（写命令直跑无隔离，须确认）后继续后续步骤';
            });
        }
      }
      else if(name==='grab_logcat'){
        var logPkg=knownPkg();
        call=bridgeCall('logcat',[logPkg,2000],run)
          .then(function(r){
            if(String(r).indexOf('ERROR')===0)return r;
            return (logPkg?'':'⚠️ 当前包名未知，以下为未按包名过滤的日志，不要当目标应用日志\n')+
              crashExtract(r,logPkg)});
      }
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
            if(pr.status==='verified'||pr.status==='partial'||pr.status==='unverified')
              text+='\n'+packSigningInfo(pr,!!$('ksPath').value.trim()).text+
                '\n（签名回退判定只认后端 signing 字段/message 原文；未确认时不要向用户宣称按请求签名成功）';
            var packPath=m?m[1].trim():'';
            if(packPath&&/\.apk$/i.test(packPath)&&packPath.indexOf('…')<0&&pr.status==='verified'){
              lastPackPath=packPath;
              $('packResult').textContent=text;$('packActions').style.display='flex';
              text+='\n（打包卡片上有 安装/安装并启动/分享 按钮）';}
            else if(packPath&&(pr.status==='partial'||pr.status==='unverified'))
              text+='\n（打包'+pr.label+'未验证，不开放安装按钮）';
            return text;});
      }
      else if(name==='copy_file')call=bridgeCall('fileOp',['copy',args.from,args.to],run)
        .then(function(r){if(String(r).indexOf('OK')===0){renderFiles();
          if(editPath===args.to)markEditorStale('Agent 已覆盖当前打开文件')}return r});
      else if(name==='move_file')call=bridgeCall('fileOp',['move',args.from,args.to],run)
        .then(function(r){if(String(r).indexOf('OK')===0){renderFiles();
          if(editPath===args.from||editPath.indexOf(args.from+'/')===0)
            markEditorStale('Agent 已移动当前打开文件到 '+args.to)}return r});
      else if(name==='delete_file')call=bridgeCall('fileOp',['delete',args.path,''],run)
        .then(function(r){if(String(r).indexOf('OK')===0){renderFiles();
          if(editPath===args.path||editPath.indexOf(args.path+'/')===0)
            markEditorStale('Agent 已删除当前打开文件')}return r});
      else if(name==='manifest_info')call=bridgeCall('manifestInfo',[wsPath],run)
        .then(function(r){var w=manifestWarningsOf(r);
          return (w.length?'⚠️ '+w.join('\n⚠️ ')+'\n':'')+r});
      else if(name==='manifest_edit'){
        if(args.versionCode!==undefined&&(!Number.isInteger(args.versionCode)||args.versionCode<1||args.versionCode>2147483647)){
          resolve('ERROR: versionCode 须为 1..2147483647 整数');return}
        call=bridgeCall('manifestEdit',[wsPath,JSON.stringify(args)],run)
          .then(function(r){return formatManifestResult(r)});
      }
      else if(name==='dex_replace_string')call=bridgeCall(args.force===true?'dexReplaceForce':'dexReplace',[wsPath,args.old,args.new],run).then(function(r){return formatResult(r)});
      else if(name==='arsc_strings')call=bridgeCall('arscStrings',
          [wsPath,args.keyword||'',args.limit||300,args.offset||0],run)
        .then(function(r){if(String(r).indexOf('ERROR')===0)return r;
          var d;try{d=JSON.parse(r)}catch(e){return 'ERROR: arsc_strings 结果解析失败'}
          if(!isObj(d)||!Array.isArray(d.hits))return 'ERROR: arsc_strings 结果结构不合法';
          var hits=d.hits.filter(function(h){return typeof h==='string'});
          var total=(d.total===undefined?'未知（后端未返回）':d.total);
          var off=(d.offset===undefined?(args.offset||0):d.offset);
          return 'arsc 共 '+total+' 条，本页 offset='+off+' 显示 '+hits.length+' 条'+
            (d.nextOffset!==undefined&&d.nextOffset!==null
              ?'（未读完，下一页 offset='+d.nextOffset+'）':'（已读完）')+
            '\n'+hits.join('\n')});
      else if(name==='arsc_replace_string')call=bridgeCall('arscReplace',[wsPath,args.old,args.new],run).then(function(r){return formatResult(r)});
      else if(name==='read_hex'){
        var hxOff=args.offset===undefined?0:args.offset;
        if(!Number.isInteger(hxOff)||hxOff<0){resolve('ERROR: read_hex offset 须为非负整数');return}
        var hxLen=args.length===undefined?1024:args.length;
        if(!Number.isInteger(hxLen)||hxLen<1||hxLen>2048){
          resolve('ERROR: read_hex length 须为 1..2048 整数');return}
        call=bridgeCall('readHex',[args.path,hxOff,hxLen],run)
          .then(function(r){if(r.length<=6000)return r;
            var fi=r.lastIndexOf('\n[共');
            return r.slice(0,5500)+'\n…(hex 段过长已截断显示，用 offset 翻页)'+(fi>=0?r.slice(fi):'')});
      }
      else if(name==='install_apk')call=bridgeCall('installApk',[args.path,args.pkg||knownPkg(),args.uninstall_first===true,args.second_probe===true,args.smoke_required===true?1:args.smoke_required===false?0:-1],run).then(function(r){return formatResult(r)});
      else if(name==='launch_app')call=bridgeCall('launchApp',[args.pkg],run).then(function(r){return formatResult(r)});
      else if(name==='force_stop')call=bridgeCall('appAction',['forceStop',args.pkg,''],run);
      else if(name==='merge_splits')call=bridgeCall('mergeSplits',[wsPath],run);
      else if(name==='task_plan'){var tp=saveTaskPlan(args.goal,args.steps);
        if(run&&String(tp).indexOf('ERROR')!==0){run._planReady=true;renderPlanCard(run)}
        resolve(tp);return}
      else if(name==='task_step'){var tsr=updateTaskStep(args.id,args.status,args.output,args.error);
        if(run&&String(tsr).indexOf('ERROR')!==0)renderPlanCard(run);
        resolve(tsr);return}
      else if(name==='dex_index')call=bridgeCall('dexIndex',[wsPath],run);
      else if(name==='dex_xref')call=bridgeCall('dexXref',[wsPath,args.kind,args.query,args.limit||200],run);
      else if(name==='method_detail')call=bridgeCall('methodDetail',[wsPath,args.className,args.methodName],run);
      else if(name==='jadx_decompile')call=bridgeCall('jadxDecompile',[wsPath,args.className,args.methodName||'',args.signature||'',args.dexName||'',args.offset||0,args.maxChars||0],run);
      else if(name==='dexkit_query')call=bridgeCall('dexkitQuery',[wsPath,args.mode,JSON.stringify(args)],run);
      else if(name==='smali_export')call=bridgeCall('smaliExport',[wsPath,args.className,args.methodName||'',args.signature||'',args.dexName||''],run);
      else if(name==='smali_validate')call=bridgeCall('smaliValidate',[args.text],run).then(function(r){return formatResult(r)});
      else if(name==='smali_patch_method')call=bridgeCall('smaliPatch',[wsPath,args.className,args.methodName||'',args.signature||'',args.smali,args.dexName||'',args.backend||''],run).then(function(r){return formatResult(r)});
      else if(name==='arsc_entries')call=bridgeCall('arscEntries',[wsPath,args.limit||200],run);
      else if(name==='arsc_entry_edit')call=bridgeCall('arscEntryEdit',[wsPath,String(args.resId),args.value],run).then(function(r){return formatResult(r)});
      else if(name==='arsc_replace_any_length')call=bridgeCall('arscReplaceAnyLength',[wsPath,args.old,args.new],run).then(function(r){return formatResult(r)});
      else if(name==='arsc_consistency')call=bridgeCall('arscConsistency',[wsPath],run).then(function(r){return formatResult(r)});
      else if(name==='compare_apk')call=bridgeCall('compareApk',[args.a,args.b],run);
      else if(name==='apk_deep_analysis')call=bridgeCall('deepAnalysis',[wsPath,args.mode,args.query||'',args.query2||'',args.limit||50],run);
      else if(name==='modify_acceptance')call=bridgeCall('modifyAcceptance',[args.steps||'',args.layers||''],run);
      else if(name==='hook_lifecycle'){if(!Number.isInteger(args.hits)||!Number.isInteger(args.minHost)||!Number.isInteger(args.host)){resolve('ERROR: hook_lifecycle hits/minHost/host 须为整数（小数不截断冒充）');return}call=bridgeCall('hookLifecycle',[args.stages||'',args.hits,args.pluginId||'',args.version||'',args.minHost,args.host],run);}
      else if(name==='workbench_report')call=bridgeCall('workbenchReport',[wsPath],run);
      else if(name==='final_acceptance')call=bridgeCall('finalAcceptance',[wsPath],run);
      else if(name==='workspace_stats')call=bridgeCall('workspaceStats',[wsPath],run);
      else if(name==='build_history')call=bridgeCall('buildHistory',[wsPath],run);
      else if(name==='screenshot')call=bridgeCall('screenshot',[wsPath],run);
      else if(name==='test_script')call=bridgeCall('testScript',[wsPath,args.script],run);
      else if(name==='crash_analyze')call=bridgeCall('crashAnalyze',[knownPkg()],run);
      else if(name==='resource_lookup')call=bridgeCall('resourceLookup',[wsPath,args.query],run);
      else if(name==='validate_changes')call=bridgeCall('validateChanges',[wsPath],run);
      else if(name==='ai_memory_rebuild')call=bridgeCall('aiMemoryRebuild',[wsPath],run);
      else if(name==='task_state'){resolve(taskStateTool(args));return}
      else if(name==='heavy_isolation')call=bridgeCall('heavyIsolation',[wsPath,JSON.stringify(args)],run).then(function(r){
        var t=String(r==null?'':r);
        if(t.indexOf('ERROR')!==0)return t;
        /* 用法类错误（缺 taskId/action 非法）原样明示，不误导成桥未提供 */
        if(/taskId|action|参数|须为|未知/.test(t))return t;
        return 'ERROR: heavy_isolation 未验证：'+t.slice(0,300)+'（不要宣称已隔离）';});
      else if(name==='smali_editor')call=smaliEditorTool(args,run);
      else if(name==='plugin_template'){resolve(pluginTemplateTool(args));return}
      else if(name==='hook_debug')call=hookDebugTool(args,run);
      else if(name==='capture_stats'||name==='capture_search'||name==='capture_get'||name==='capture_report')
        call=bridgeCall('captureQuery',[name,JSON.stringify(args)],run);
      else{resolve('ERROR: 未知工具 '+name+'，未执行');return}
      // 桥 Promise 拒绝/结果变换抛错也必须 settle，否则 chain 永远等下去
      Promise.resolve(call).then(function(r){
        var out=name==='read_file'||name.indexOf('capture_')===0?String(r):trunc(r,6000);
        /* 方案B：MCP 直调/手动经 runTool 的改包无 agent 快照时，Java strict
         * 落盘前自动建快照；结果拼快照标注，不冒充无账本可回滚。 */
        var apkT=(typeof v9SeqApkTarget==='function')?v9SeqApkTarget({name:name,args:args}):null;
        if(apkT&&!(run&&run.snapId)&&out.indexOf('ERROR')!==0&&!/\[状态: failed\]/.test(out)){
          bridgeCall('activeSnapshotInfo',[],run).then(function(info){
            var parts=String(info||'').split('\t');
            resolve(out+'\n[快照] '+(parts[1]?('改包已进快照 '+parts[1]+'（'+parts[0]+'），可在快照列表回滚')
              :'未查到 active 快照，改包回滚范围未确认，不要宣称可回滚'))},
            function(){resolve(out+'\n[快照] 快照查询失败，改包回滚范围未确认，不要宣称可回滚')});
          return}
        resolve(out)},
        function(e){resolve('工具错误：'+((e&&e.message)||e))});
    }catch(e){resolve('工具错误：'+((e&&e.message)||e))}
  });
}
function agentInFlight(run){
  // 在途 = 模型请求 / 工具执行（含 MCP 两段请求之间）/ Java 桥 / MCP HTTP，任一未 settle 都算
  if(run.httpPending||run.toolPending>0||pendingBridgeCount(run)>0)return true;
  return Object.keys(mcpPending).some(function(id){return mcpPending[id].run===run});
}
/* 10.0.0 CANCEL：真取消不可续跑（区别 STOP 保留断点、PAUSE 保存后暂停） */
function cancelAgent(){
  if(!agentRun||agentRun.finished){toast('当前没有运行中的任务');return}
  if(!confirm('取消当前任务？取消后不可续跑，已改文件保留。'))return;
  agentRun.cancelRequested=true;stopAgent()}
function stopAgent(){
  if(!agentRun||agentRun.finished)return;
  var run=agentRun;
  if(run.stopping){toast('停止确认中，等 Java 回调…（未假停止）');return}
  run.stopped=true;run.stopping=true;run.stopAt=Date.now();if(typeof v9SeqCancel==='function')v9SeqCancel(run);
  if(run.statusEl)run.statusEl.textContent='⏹ 停止中：等待 Java/模型请求终止确认，未确认前不会开始下一任务…';
  // 每个取消单独防抛错：某个桥方法抛错不能让停止流程半路死掉、永远收不了尾
  function safeCancel(fn){try{fn()}catch(e){}}
  if(run.httpCancelFn)safeCancel(run.httpCancelFn); // 模型请求：等 httpPostTracked 回调 settle
  else if(run.httpId&&B&&B.httpCancel)safeCancel(function(){B.httpCancel(run.httpId)});
  safeCancel(function(){cancelMcpRequests(run)}); // 只取消本 run 的 MCP，等真实回调
  safeCancel(function(){cancelBridgeByOwner(run)}); // 快照/工具：等 __bridgeCallback
  if(run.lockCancelFns)run.lockCancelFns.slice().forEach(function(fn){
    safeCancel(fn)}); /* 写锁等待者直接取消，未执行的写不排队复活 */
  if(run.retryTimer){clearTimeout(run.retryTimer);run.retryTimer=null}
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

// 状态机 updateState: idle|checking|available|downloading|downloaded|
// installing|submitted|error。已下载/已提交状态持久化到 localStorage，
// 进程被杀/冷启动后恢复，系统安装框取消或失败都有重试入口；
// 下载完成不自动弹安装，提交安装不记 dismissed、不关弹窗假装完成。
var updateInfo=null,updatePath='',updateBusy=false,updateState='idle';
var updateAssetIdx=0;
var personalBuildCache=null;
function isPersonalBuild(){
  if(personalBuildCache!==null)return personalBuildCache;
  try{personalBuildCache=!!(B&&B.isPersonalBuild&&B.isPersonalBuild())}
  catch(e){personalBuildCache=false}
  return personalBuildCache;
}
var PERSONAL_UPDATE_WARN='这是个人版，GitHub 上是公开版，装了个人提示词会没，请等个人版包，不要在这里下载安装。';
function cmpVer(a,b){
  function parts(v){return String(v||'').replace(/^v/i,'').split(/[-+]/)[0].split('.')
    .map(function(x){return parseInt(x,10)||0})}
  var x=parts(a),y=parts(b),n=Math.max(x.length,y.length);
  for(var i=0;i<n;i++){var d=(x[i]||0)-(y[i]||0);if(d)return d>0?1:-1}
  return 0;
}
function parseRelease(json){
  var r=typeof json==='string'?JSON.parse(json):json;
  if(!isObj(r)||typeof r.tag_name!=='string')throw new Error('Release 数据不合法');
  var version=r.tag_name.replace(/^v/i,'');
  var assets=Array.isArray(r.assets)?r.assets:[];
  // 精确选包：排除 CI 临时签名/不可升级/个人/debug 包，只认 GitHub https；
  // 排序优先文件名含版本号的正式包。选错被签名拒绝时 updateAction 会试下一个。
  var apks=assets.filter(function(a){return isObj(a)&&/\.apk$/i.test(strOr(a.name))
    &&!/CI-temp|NOT-upgradeable|个人|personal|debug/i.test(strOr(a.name))
    &&/^https:\/\/github\.com\//.test(strOr(a.browser_download_url))});
  apks.sort(function(a,b){
    function score(x){var n=strOr(x.name);
      return (n.indexOf(version)>=0?4:0)+(/apk[-_ ]?ai|APK_AI/i.test(n)?2:0)
        +(/v?\d+\.\d+/.test(n)?1:0)}
    return score(b)-score(a)});
  var list=apks.map(function(a){return {name:a.name,url:a.browser_download_url,
    size:+a.size||0}});
  return {version:version,name:strOr(r.name),
    notes:strOr(r.body),htmlUrl:strOr(r.html_url),
    publishedAt:strOr(r.published_at),
    assets:list,asset:list.length?list[0]:null};
}
function openWebUrl(u){if(B&&B.openBrowser)B.openBrowser(u);else window.open(u)}
function setUpdateStatus(t){var e=$('updateStatus');if(e)e.textContent=t}
function setUpdateDot(on){var d=$('updateDot');if(d)d.style.display=on?'inline-block':'none'}
function persistUpdateState(){
  if(updateInfo&&(updateState==='downloaded'||updateState==='submitted')&&updatePath)
    lsSet('apkstudio_update_state',JSON.stringify({version:updateInfo.version,
      path:updatePath,state:updateState,
      name:updateInfo.asset?updateInfo.asset.name:'',ts:Date.now()}));
  else lsDel('apkstudio_update_state');
  var b=$('updateOpenBtn');
  if(b)b.style.display=(updateState==='downloading'||updateState==='downloaded'
    ||updateState==='submitted')?'':'none';
}
function restoreUpdateState(){
  var s=lsJson('apkstudio_update_state',null);
  if(!isObj(s)||typeof s.version!=='string'||typeof s.path!=='string'||!s.path)return;
  if(cmpVer(s.version,APP_VERSION)<=0){lsDel('apkstudio_update_state');return}
  updateInfo={version:s.version,name:'',notes:'（上次已下载好的更新包，'
    +'更新说明以 GitHub Release 为准）',htmlUrl:'',publishedAt:'',
    assets:s.name?[{name:s.name,url:'',size:0}]:[],
    asset:s.name?{name:s.name,url:'',size:0}:null};
  updatePath=s.path;
  updateState=s.state==='submitted'?'submitted':'downloaded';
  setUpdateDot(true);
  setUpdateStatus('已下载 v'+s.version+' 更新包'
    +(updateState==='submitted'?'（上次已提交安装，若未装上可再次安装）':'，可直接安装'));
  persistUpdateState();
}
function updateBoxOpen(){var b=$('updateBox');return!!b&&b.style.display==='block'}
function refreshUpdateBox(){
  if(!updateInfo)return;
  $('updateTitle').textContent='发现新版本 v'+updateInfo.version;
  $('updateMeta').textContent='当前 v'+APP_VERSION+' → v'+updateInfo.version
    +(updateInfo.asset&&updateInfo.asset.size?' · '+fmtSize(updateInfo.asset.size):'')
    +(updateInfo.publishedAt?' · '+updateInfo.publishedAt.slice(0,10):'');
  $('updateFile').textContent=updateInfo.asset
    ?'安装包文件：'+updateInfo.asset.name:'';
  $('updateNotes').textContent=(isPersonalBuild()?'⚠️ '+PERSONAL_UPDATE_WARN+'\n\n':'')+(updateInfo.notes||'（无更新说明）');
  var btn=$('updateBtn'),later=$('updateLaterBtn'),cancel=$('updateCancelBtn');
  if(updateState==='downloading'){
    btn.disabled=true;btn.textContent='下载中…';
    later.textContent='后台下载（关闭弹窗）';cancel.style.display='';
  }else if(updateState==='installing'){
    btn.disabled=true;btn.textContent='提交安装中…';
    later.textContent='关闭';cancel.style.display='none';
  }else if(updateState==='downloaded'||updateState==='submitted'){
    btn.disabled=false;
    btn.textContent=updateState==='submitted'?'再次安装':'立即安装';
    later.textContent='以后再说';cancel.style.display='none';
  }else{
    btn.disabled=false;
    btn.textContent=updateState==='error'?'重试下载':'下载并安装';
    later.textContent='以后再说';cancel.style.display='none';
  }
  if(isPersonalBuild()){btn.disabled=true;btn.textContent='个人版不可在此更新';cancel.style.display='none'}
  if(updateState!=='downloading')$('updateBar').style.display='none';
}
function showUpdate(){
  if(!updateInfo)return;
  refreshUpdateBox();
  $('updateScrim').style.display='block';$('updateBox').style.display='block';
}
function closeUpdate(){
  $('updateScrim').style.display='none';$('updateBox').style.display='none';
  if(updateState==='downloading'){
    // 下载中关弹窗不丢进度、不记 dismissed；完成时会 toast 提醒回来安装
    toast('更新包在后台继续下载，点「我的→检查更新」可查看进度');
    return;
  }
  // 只有「还没下载就说以后再说」才记 dismissed；已下载/已提交不记，
  // 免得装失败后被当成用户主动放弃、再也不提醒。
  if(updateInfo&&updateState==='available')
    lsSet('apkstudio_update_dismissed',updateInfo.version);
}
function checkUpdate(manual){
  if(updateState==='downloading'||updateState==='installing'){
    if(manual){showUpdate();toast('更新进行中，已打开更新弹窗')}
    return Promise.resolve(updateInfo);
  }
  if(updateBusy){if(manual)toast('更新检查进行中');return Promise.resolve(null)}
  if(!B||!B.callAsync){if(manual)toast('浏览器预览模式不能检查更新');return Promise.resolve(null)}
  // 已下载好且手动点检查：直接打开安装入口，不重复联网（断网也能装）
  if(manual&&updateInfo&&updatePath
      &&(updateState==='downloaded'||updateState==='submitted')){
    showUpdate();return Promise.resolve(updateInfo);
  }
  updateBusy=true;if(manual)setUpdateStatus('正在连接 GitHub 检查…');
  return bridgeCall('checkUpdate',[],null,{timeoutSec:60}).then(function(r){
    updateBusy=false;
    // 成功失败都记检查时间：自动检查失败不再每次启动重试刷 GitHub 限流
    lsSet('apkstudio_update_checked',String(Date.now()));
    if(/^ERROR/.test(String(r))){
      if(manual){setUpdateStatus(String(r));toast(String(r))}
      return null}
    var info;
    try{info=parseRelease(r)}catch(e){
      if(manual){setUpdateStatus('更新数据解析失败：'+e.message);toast('更新数据解析失败')}
      return null}
    if(cmpVer(info.version,APP_VERSION)>0){
      if(!info.asset){
        // 有新版但无可用正式包：如实说，绝不谎报已是最新
        setUpdateDot(true);
        setUpdateStatus('发现新版本 v'+info.version
          +'，但该 Release 没有可用的正式安装包（可能只有 CI 临时签名包），'
          +'请到 Releases 页确认后再装');
        if(manual)toast('发现 v'+info.version+'，但无可用正式安装包');
        return info;
      }
      var keepPath=(updateInfo&&updateInfo.version===info.version)?updatePath:'';
      updateInfo=info;updateAssetIdx=0;
      if(keepPath){updatePath=keepPath;
        if(updateState!=='submitted')updateState='downloaded';}
      else{updatePath='';updateState='available';persistUpdateState()}
      setUpdateDot(true);
      setUpdateStatus('发现新版本 v'+info.version+'（当前 v'+APP_VERSION+'）'
        +(isPersonalBuild()?'，个人版：'+PERSONAL_UPDATE_WARN
          :(updatePath?'，更新包已下载可直接安装':'')));
      if(manual||lsGet('apkstudio_update_dismissed')!==info.version)showUpdate();
      return info;
    }
    // 已是最新：清红点与过期持久化状态
    setUpdateDot(false);
    if(updateState!=='downloading'){updateInfo=null;updatePath='';
      updateState='idle';persistUpdateState()}
    setUpdateStatus('已是最新版本 v'+APP_VERSION+'（GitHub 最新 v'+info.version+'）');
    if(manual)toast('已是最新版本 v'+APP_VERSION);
    return info;
  });
}
window.__updateProgress=function(pct,done,total){
  var bar=$('updateBar'),fill=$('updateBarFill'),prog=$('updateProg');
  if(!bar)return;bar.style.display='block';
  if(pct>=0)fill.style.width=Math.min(100,pct)+'%';
  prog.textContent='下载中 '+fmtSize(done)+(total>0?' / '+fmtSize(total)+'（'+pct+'%）':'');
};
window.__updateInstallResult=function(r){
  r=String(r);
  if(/^OK/.test(r)){
    updateState='idle';updateInfo=null;updatePath='';
    persistUpdateState();setUpdateDot(false);
    lsDel('apkstudio_update_dismissed');
    setUpdateStatus(r);toast(r);
    if(updateBoxOpen()){$('updateProg').textContent=r;
      $('updateBtn').disabled=true;$('updateBtn').textContent='已安装'}
    return;
  }
  // 系统框取消/安装失败：包还在，给重试入口，不当作已放弃
  if(updatePath){updateState='downloaded';persistUpdateState();setUpdateDot(true)}
  var msg=r+'。更新包还在，点「立即安装」可重试';
  setUpdateStatus(msg);toast(msg);
  if(updateBoxOpen()){$('updateProg').textContent=msg;refreshUpdateBox()}
};
function cancelUpdateDownload(){
  if(updateState!=='downloading')return;
  var done=false;
  Object.keys(bridgeCancels).forEach(function(id){
    var e=bridgeCancels[id];
    if(e&&e.method==='downloadUpdate'&&e.cancel){e.cancel();done=true}});
  $('updateProg').textContent=done?'正在取消下载…':'没有找到在途下载';
}
function tryDownloadAsset(idx){
  var asset=updateInfo.assets[idx];
  updateInfo.asset=asset;updateAssetIdx=idx;
  refreshUpdateBox();
  $('updateProg').textContent='开始下载 '+(asset.name||'')+'…';
  return bridgeCall('downloadUpdate',[asset.url,asset.name,asset.size],
      null,{timeoutSec:900}).then(function(r){
    r=String(r);
    if(/^ERROR/.test(r)){
      var retryable=/ERROR_SIGNATURE|签名|包名不符|版本不比当前新|大小不符|不是有效 APK|HTTP 4\d\d/.test(r);
      if(retryable&&idx+1<updateInfo.assets.length){
        $('updateProg').textContent='这个包不能用（'+r.replace(/^ERROR(_SIGNATURE)?:\s*/,'')
          +'），自动试下一个安装包…';
        return tryDownloadAsset(idx+1);
      }
      updateBusy=false;updateState='error';persistUpdateState();
      var msg=r.replace(/^ERROR_SIGNATURE:\s*/,'');
      $('updateProg').textContent=msg;
      setUpdateStatus(msg);toast(msg);
      refreshUpdateBox();
      return null;
    }
    var path='';
    try{path=JSON.parse(r).path||''}catch(e){path=''}
    updateBusy=false;
    if(!path){updateState='error';$('updateProg').textContent='下载结果不合法';
      refreshUpdateBox();return null}
    updatePath=path;updateState='downloaded';persistUpdateState();
    setUpdateDot(true);
    var doneMsg='下载完成（'+asset.name+'），签名校验通过。点「立即安装」开始安装';
    $('updateProg').textContent=doneMsg;setUpdateStatus(doneMsg);
    refreshUpdateBox();
    if(!updateBoxOpen())toast('更新包下载完成，点「我的→检查更新」安装');
    return path;
  });
}
function updateAction(){
  if(isPersonalBuild()){toast(PERSONAL_UPDATE_WARN);return}
  if(!updateInfo||updateBusy)return;
  if(updateState==='downloaded'||updateState==='submitted'){installUpdateUi();return}
  if(!updateInfo.assets||!updateInfo.assets.length){
    toast('没有可下载的正式安装包，请到 Releases 页确认');return}
  updateBusy=true;updateState='downloading';persistUpdateState();
  refreshUpdateBox();
  tryDownloadAsset(0);
}
function installUpdateUi(){
  if(isPersonalBuild()){toast(PERSONAL_UPDATE_WARN);return}
  if(!updatePath||updateBusy)return;
  updateBusy=true;updateState='installing';refreshUpdateBox();
  bridgeCall('installUpdate',[updatePath],null,{timeoutSec:120}).then(function(r){
    updateBusy=false;r=String(r);
    if(/^NEED_PERMISSION/.test(r)){
      updateState='downloaded';persistUpdateState();
      $('updateProg').textContent=r;setUpdateStatus(r);toast(r);
      refreshUpdateBox();return;
    }
    if(/^OK/.test(r)){
      // 已提交系统安装：不关弹窗、不记 dismissed。系统框取消/失败时
      // __updateInstallResult 会把状态打回 downloaded 给重试入口；
      // 进程被杀则靠持久化 submitted 状态冷启动恢复。
      updateState='submitted';persistUpdateState();
      var msg=r+'。若在系统弹窗点了取消，回来点「再次安装」即可，更新包不用重下';
      $('updateProg').textContent=msg;setUpdateStatus(msg);toast(r);
      refreshUpdateBox();return;
    }
    updateState='downloaded';persistUpdateState();
    var em=r.replace(/^ERROR(_SIGNATURE)?:\s*/,'');
    $('updateProg').textContent=em;setUpdateStatus(em);toast(em);
    refreshUpdateBox();
  });
}
// 冷启动恢复已下载/已提交状态；启动自动检查每天最多一次（失败也记时）
restoreUpdateState();
setTimeout(function(){
  var last=+lsGet('apkstudio_update_checked')||0;
  if(Date.now()-last>24*3600*1000)checkUpdate(false);
},4000);

// ---- v3.5 任务中心 ----
function agentModeCfg(){
  var m=lsGet('apkstudio_agent_mode_sel')||'auto';
  if(['auto','collab','expert'].indexOf(m)<0)m='auto';
  var rr=parseInt(lsGet('apkstudio_repair_rounds')||'5',10);
  if(isNaN(rr)||rr<0)rr=5;rr=Math.min(rr,20);
  var tt=toolTimeoutSec();
  /* 模式配置真实生效项：maxParallel 管同批只读并行上限；
   * collab 写前确认；repairRounds 管 HTTP 429/5xx 自动重试上限；
   * toolTimeoutSec 管 run_command/终端/注册表（长工具按规格上限，明示）。 */
  return {mode:m,repairRounds:rr,toolTimeoutSec:tt,
    maxParallel:m==='expert'?1:(m==='collab'?2:3),
    confirmBeforeWrite:m==='collab'||m==='expert'};
}
function saveAgentModeSel(){
  var ok=true;
  var m=$('agentModeSel');if(m&&!lsSet('apkstudio_agent_mode_sel',m.value))ok=false;
  var r=$('repairRounds');if(r&&!lsSet('apkstudio_repair_rounds',String(r.value||'5')))ok=false;
  var rm=$('repairMinutes');if(rm&&!lsSet('apkstudio_repair_minutes',String(Math.max(1,Math.min(1440,parseInt(rm.value,10)||60)))))ok=false;
  var t=$('toolTimeoutSec');if(t&&!lsSet('apkstudio_tool_timeout',String(Math.max(5,Math.min(3600,parseInt(t.value,10)||60)))))ok=false;
  renderTaskCenter(); /* 输入框回滚到真存档值 */
  if(!ok){toast('Agent 模式保存失败（本机存储不可用/配额不足），未全部保存，当前生效：'+
    agentModeCfg().mode+' · 修复 '+agentModeCfg().repairRounds+' 轮 · 工具超时 '+
    agentModeCfg().toolTimeoutSec+' 秒');return}
  toast('Agent 模式已保存：'+agentModeCfg().mode+'（下个任务生效；修复重试上限 '+
    agentModeCfg().repairRounds+' 轮，只读并行上限 '+agentModeCfg().maxParallel+'）');
}
var taskPlanBootChecked=false;
function taskPlanV35(){
  var p=projectStoreJson('task_plan_v35',null);
  if(!isObj(p)||!Array.isArray(p.steps))return null;
  if(!taskPlanBootChecked){taskPlanBootChecked=true;
    /* 9.0.14 重启恢复：running 步骤标 interrupted，未知状态 needs_recovery，
     * 不假装还在跑/已完成；保存失败不改内存假装已恢复 */
    var changed=false;
    p.steps.forEach(function(x){
      if(x.status==='running'){x.status='interrupted';changed=true;
        x.history=x.history||[];x.history.push({from:'running',to:'interrupted',
          at:Date.now(),evidenceRef:'应用重启'})}
      else if(typeof TASK_STATE_LIST!=='undefined'&&TASK_STATE_LIST.indexOf(x.status)<0){
        var from=x.status;x.status='needs_recovery';changed=true;
        x.history=x.history||[];x.history.push({from:from,to:'needs_recovery',
          at:Date.now(),evidenceRef:'未知旧状态迁移'})}});
    if(changed&&!projectStoreSet('task_plan_v35',JSON.stringify(p)))
      p=projectStoreJson('task_plan_v35',null)}
  return p;
}
var TASK_STAGES=['需求理解','项目盘点','分析计划','小批量分析','修改计划','小批量修改','静态检查','编译','测试','错误归因','自动修复','验收交付'];
var STAGE_RULE='【分阶段】多步任务先用 task_plan 拆步，每步填 stage（'+TASK_STAGES.join('、')+'，用不到的跳过）和 verify（完成标准）。一次只做一步，做完用 task_step 标 done 并在 output 写结论与证据，再开始下一步。';
var EVIDENCE_RULE='【结论分级】分析结论标明：已证实（引用工具输出）、高概率推断（写明依据）或无法判断。不凭文件名、类名或单个字符串断定加固厂商和功能；静态看不到的代码直接说明看不到，不编造反编译结果。';
function saveTaskPlan(goal,steps){
  if(!Array.isArray(steps)||!steps.length)return 'ERROR: task_plan steps 不能为空';
  if(steps.length>100)return 'ERROR: task_plan steps 最多 100 步，收到 '+steps.length+' 步，已拒绝未保存';
  for(var di=0;di<steps.length;di++){
    var dx=steps[di];
    var dxFields=isObj(dx)?['dependsOn','deps','dependencies']
      .filter(function(k){return dx[k]!==undefined}):[];
    var dxDeps=dxFields.length?dx[dxFields[0]]:undefined;
    if(isObj(dx)&&dxFields.some(function(k){
         return !Array.isArray(dx[k])||
           dx[k].some(function(d){return typeof d!=='string'||!d})}))
      return 'ERROR: task_plan 步骤 '+(dx.id||('s'+(di+1)))+
        ' 的 dependsOn 须为步骤 id 字符串数组，收到非数组/非字符串已拒绝未保存（不静默丢依赖）';
    if(dxFields.length>1&&dxFields.some(function(k){
         var a=dx[k],b=dxDeps;return a.some(function(d){return b.indexOf(d)<0})||b.some(function(d){return a.indexOf(d)<0})}))
      return 'ERROR: task_plan 步骤 '+(dx.id||('s'+(di+1)))+
        ' 同时给了 dependsOn/deps/dependencies 且不一致，已拒绝未保存（不静默丢依赖）';
  }
  var norm=steps.map(function(x,i){
    x=isObj(x)?x:{title:String(x)};
    var tool=String(x.tool||'');
    return {id:String(x.id||('s'+(i+1))),stage:TASK_STAGES.indexOf(x.stage)>=0?x.stage:'',title:String(x.title||x.text||'步骤'+(i+1)).slice(0,300),
      dependsOn:Array.isArray(x.dependsOn)?x.dependsOn.slice():Array.isArray(x.deps)?x.deps.slice():Array.isArray(x.dependencies)?x.dependencies.slice():[],
      tool:tool,risk:String(x.risk||''),verify:String(x.verify||x.verification||''),
      artifact:String(x.artifact||''),
      /* readOnly 按工具规格，不信模型自报：write_file 报 true 仍是写；
       * 无工具的纯步骤才用自报值，未知工具按写处理 */
      readOnly:tool?!!(TOOL_SPECS[tool]&&TOOL_SPECS[tool].readOnly)
        :(typeof x.readOnly==='boolean'?x.readOnly:false),
      optional:x.optional===true,
      status:'queued',output:'',error:'',startedAt:0,endedAt:0};});
  /* Scheduler/Planner 接线：重复 id/自依赖/缺失依赖/依赖环/未知工具一律拒绝，
   * 不保存、不宣称已写入。validatePlan 校验，topoSort 给执行序。 */
  var order=null,warnings=[];
  if(typeof TaskEngine!=='undefined'&&TaskEngine.validatePlan){
    var known=AGENT_TOOLS_V26.map(function(t){return t.function.name})
      .concat(Object.keys(mcpTools||{}),['result_validate']);
    var v=TaskEngine.validatePlan(norm.map(function(x){
      return Object.assign({},x,{verification:x.verify,
        expectedArtifacts:x.artifact?[x.artifact]:[]})}),
      {knownTools:known});
    if(!v.ok)return 'ERROR: task_plan 校验拒绝，未保存：'+v.errors.join('；');
    order=v.order;warnings=v.warnings||[];
  }else{
    var ids={};for(var i=0;i<norm.length;i++){
      if(ids[norm[i].id])return 'ERROR: task_plan 步骤 id 重复: '+norm[i].id;
      ids[norm[i].id]=1;}
    for(var j=0;j<norm.length;j++)for(var k=0;k<norm[j].dependsOn.length;k++)
      if(!ids[norm[j].dependsOn[k]])return 'ERROR: task_plan 依赖不存在: '+norm[j].dependsOn[k];
  }
  steps.forEach(function(x,i){if(isObj(x)&&x.stage&&!norm[i].stage)warnings.push('步骤 '+norm[i].id+' 的 stage「'+x.stage+'」不在阶段表里，已忽略')});
  var noVerify=norm.filter(function(x){return !x.verify}).map(function(x){return x.id});
  if(noVerify.length)warnings.push('步骤 '+noVerify.join('、')+' 没有写完成标准（verify）');
  var cfg=agentModeCfg();
  var plan={goal:String(goal||'').slice(0,1000),steps:norm,order:order,
    createdAt:Date.now(),mode:cfg.mode,repairRounds:cfg.repairRounds};
  if(!projectStoreSet('task_plan_v35',JSON.stringify(plan)))
    return 'ERROR: 任务计划保存失败（本机存储不可用/配额不足），未写入';
  renderTaskCenter();
  var groupWarn=norm.filter(function(x){return x.tool&&
    toolGroupBlockReason(x.tool,null)}).map(function(x){return x.id+'('+x.tool+')'});
  return '结构化计划已保存（'+norm.length+' 步，模式 '+plan.mode+
    '，自动修复重试上限 '+plan.repairRounds+' 轮）；按依赖顺序执行，'+
    '同批连续只读工具真并行（上限 '+cfg.maxParallel+'）、写工具 FIFO 串行锁，'+
    '逐步用 task_step 更新状态（标 done 须带 output 证据）。'+
    (warnings.length?'\n⚠️ 计划警告：'+warnings.slice(0,5).join('；'):'')+
    (groupWarn.length?'\n⚠️ 以下步骤的工具所在组已被用户关闭、执行时会被拦：'+
      groupWarn.join('、')+'；请改用已开启组工具或请用户到设置页打开该组':'');
}
/* v6.4.0 统一任务状态机合法迁移表：task_step/task_state 工具与
 * 状态机 UI 按钮共用这一张表，UI 按表禁用、后端按表拒绝，不各写一份。
 * queued 可直达 done/failed（沿用既有 task_step 口径，done 仍须证据+
 * 依赖满足）；done 终态不可改；interrupted（TaskEngine 恢复标记）可回
 * queued 重做或 skipped/cancelled。 */
/* 9.0.14 与 task.js 调度器同表：queued 直达 done 须 output 证据+依赖完成，done 仅回 queued 重做，
 * partial/unverified/needs_recovery 独立态，不满足依赖、不计进度 */
var TASK_STATE_TRANSITIONS={queued:['running','paused','skipped','cancelled','done','partial','unverified','failed','needs_recovery'],
  running:['paused','done','partial','unverified','failed','cancelled','interrupted','needs_recovery'],
  paused:['queued','running','skipped','cancelled','failed','needs_recovery'],
  done:['queued'],partial:['queued','skipped','needs_recovery'],
  unverified:['queued','skipped','needs_recovery'],
  failed:['queued','skipped'],skipped:['queued'],cancelled:['queued'],
  interrupted:['queued','skipped','cancelled','needs_recovery'],
  needs_recovery:['queued','skipped','cancelled']};
var TASK_STATE_LIST=Object.keys(TASK_STATE_TRANSITIONS);
function updateTaskStep(id,status,output,error){
  var plan=taskPlanV35();if(!plan)return 'ERROR: 暂无结构化计划，先 task_plan';
  var allowed=TASK_STATE_LIST;
  if(allowed.indexOf(status)<0)return 'ERROR: status 须为 '+allowed.join('/');
  var step=null;plan.steps.forEach(function(x){if(x.id===String(id))step=x});
  if(!step)return 'ERROR: 步骤不存在: '+id;
  var transitions=TASK_STATE_TRANSITIONS;
  if(step.status===status)
    return 'ERROR: 步骤 '+id+' 已是 '+status+'，同态迁移拒绝（终态证据不可覆盖改写）';
  if(!(transitions[step.status]||[]).includes(status))
    return 'ERROR: 步骤 '+id+' 状态为 '+step.status+'，不能转到 '+status+
      '（终态 done 不可改；failed/skipped/cancelled 先回 queued 重做）';
  function depBlockers(){
    return (step.dependsOn||[]).filter(function(d){
      var dep=plan.steps.filter(function(x){return x.id===d})[0];
      if(!dep)return true;
      if(dep.status==='done')return false;
      if(dep.status==='skipped'&&dep.optional)return false;
      return true;});}
  if(status==='running'&&depBlockers().length)
    return 'ERROR: 依赖未完成（'+depBlockers().join(',')+'），不能标 running';
  if(status==='done'){
    if(depBlockers().length)
      return 'ERROR: 依赖未完成（'+depBlockers().join(',')+
        '），不能标 done（防假完成；skipped 仅 optional 步骤可满足依赖）';
    var evidence=(output!==undefined?String(output):'').trim(); /* 须本次新鲜证据，陈旧 output 不算 */
    if(!evidence)
      return 'ERROR: 标 done 须带 output 证据（产物路径/验证结果），无证据不标完成';
    if(error!==undefined&&String(error).trim())
      return 'ERROR: 标 done 不能同时带 error；失败请标 failed';
  }
  if(output!==undefined&&String(output).trim()&&status!=='done')return 'ERROR: output 证据只随 done 提交，当前 status='+status+' 未迁移（不吞 output 冒充已记录）';
  step.history=step.history||[];
  step.history.push({from:step.status,to:status,at:Date.now(),
    evidenceRef:status==='done'?String(output||'').slice(0,200):String(error||'').slice(0,200)});
  step.status=status;
  if(status==='queued'||status==='running'){step.output='';step.error='';delete step.endedAt;delete step.startedAt;}
  if(status==='done')step.error='';
  if(output!==undefined&&status==='done')step.output=String(output).slice(0,2000);
  if(error!==undefined)step.error=String(error).slice(0,2000);
  if(status==='running'&&!step.startedAt)step.startedAt=Date.now();
  if(['done','partial','unverified','failed','skipped','cancelled','needs_recovery'].indexOf(status)>=0)step.endedAt=Date.now();
  if(!projectStoreSet('task_plan_v35',JSON.stringify(plan))){
    renderTaskCenter(); /* 回读旧存档显示，不假装已更新 */
    return 'ERROR: 步骤状态保存失败（本机存储不可用/配额不足），未保存，仍为旧状态';}
  renderTaskCenter();
  var done=plan.steps.filter(function(x){return x.status==='done'}).length;
  return '步骤 '+id+' → '+status+'（进度 '+done+'/'+plan.steps.length+
    '，仅 done 计入，失败/取消不算完成）';
}
function renderTaskCenter(){
  var cfg=agentModeCfg();
  var m=$('agentModeSel');if(m)m.value=cfg.mode;
  var r=$('repairRounds');if(r)r.value=cfg.repairRounds;
  var t=$('toolTimeoutSec');if(t)t.value=cfg.toolTimeoutSec;
  var rm=$('repairMinutes');if(rm)rm.value=clLimits({modeCfg:cfg}).minutes;
  var hint=$('agentModeHint');
  if(hint)hint.textContent=(cfg.mode==='auto'
    ?'自动：自主规划/执行/验证；同批只读并行上限 3，写 FIFO 串行'
    :cfg.mode==='collab'
    ?'协作：只读并行上限 2；写操作执行前确认（diff/参数预览）'
    :'专家：单步串行（并行上限 1），写前确认')+
    '；轮数上限同时用于请求重试和打包、校验、测试失败后的自动修复（0=都不做）；'+
    '单工具超时 '+cfg.toolTimeoutSec+' 秒用于 run_command/终端/注册表，'+
    'pack/install 等长工具按规格上限。配置下个任务生效。';
  renderRoleProfileSelects();renderMultiAgentChip();
  var out=$('taskPlanOut');if(!out)return;
  var plan=taskPlanV35();
  var multi=multiAgentState();
  var lockState=(typeof toolWriteLock!=='undefined'&&toolWriteLock)?toolWriteLock.state():null;
  var extra='';
  if(multi){
    extra+='<br>多 Agent：Planner '+
      esc((multi.planner&&multi.planner.status)||'未运行')+
      (multi.planner&&multi.planner.model?'（'+esc(multi.planner.model)+'）':'')+
      ' · Reviewer '+esc((multi.reviewer&&multi.reviewer.status)||'未运行')+
      (multi.reviewer&&multi.reviewer.model?'（'+esc(multi.reviewer.model)+'）':'')+
      (multi.reviewer&&multi.reviewer.verdict?' · 结论 '+esc(multi.reviewer.verdict):'');
  }
  if(lockState&&(lockState.locked||lockState.queueLength))
    extra+='<br>写串行锁：'+(lockState.locked?'持有 '+esc(lockState.holder.label):'空闲')+
      '，排队 '+lockState.queueLength;
  if(!plan){out.innerHTML='暂无结构化计划（Agent 用 task_plan 工具创建）'+extra;return}
  /* Scheduler 接线：显示下一批可运行步骤（依赖满足、只读可并行/写串行） */
  if(typeof TaskEngine!=='undefined'&&TaskEngine.createScheduler){
    try{
      var sched=TaskEngine.createScheduler({steps:plan.steps.map(function(x){
        return Object.assign({},x,{verification:x.verify})})},
        {mode:cfg.mode,maxParallel:cfg.maxParallel,depSatisfiedBySkipped:false});
      var nxt=sched.nextRunnable(cfg.maxParallel);
      if(nxt.length)extra+='<br>▶️ 下一批可运行：'+nxt.map(function(x){
        return esc(x.id)+(x.readOnly?'(只读)':'(写·串行)')}).join('、');
    }catch(e){extra+='<br>⚠️ 计划调度校验异常：'+esc(e.message||e)}
  }
  var done=plan.steps.filter(function(x){return x.status==='done'}).length;
  var icon={queued:'⏳',running:'▶️',paused:'⏸',done:'✅',failed:'❌',skipped:'⏭',cancelled:'⛔'};
  out.innerHTML='<b>目标：</b>'+esc(plan.goal)+'<br>进度 '+done+'/'+plan.steps.length+
    '（仅 done 计入）<br>'+plan.steps.map(function(x){
      return (icon[x.status]||'•')+' '+esc(x.id)+' '+(x.stage?'['+esc(x.stage)+'] ':'')+esc(x.title)+
        (x.tool?' · 工具 '+esc(x.tool):'')+
        (x.dependsOn.length?' · 依赖 '+esc(x.dependsOn.join(',')):'')+
        (x.error?' · 错误 '+esc(x.error.slice(0,120)):'')}).join('<br>')+extra;
}
function taskCenterPause(){if(typeof pauseAgent==='function')pauseAgent();
  else toast('当前无可暂停的 Agent 任务（暂停在对话页 Agent 运行时可用）')}
function taskCenterResume(){if(typeof resumeAgent==='function')resumeAgent();
  else toast('当前无暂停任务可继续')}
function taskCenterCancel(){if(agentRun)cancelAgent();else toast('当前无运行中 Agent 任务')}
function showPre(id,text){var e=$(id);if(!e)return;e.style.display='block';e.textContent=String(text)}
function rebuildAiMemory(){
  if(!wsPath){toast('先打开工作区');return}
  bridgeCall('aiMemoryRebuild',[wsPath]).then(function(r){showPre('aiMemOut',r);toast(String(r).slice(0,100))});
}
function showAiMemory(){
  if(!wsPath){toast('先打开工作区');return}
  bridgeCall('readFile',[wsPath+'/.ai/architecture.md']).then(function(r){
    showPre('aiMemOut',String(r).indexOf('ERROR')===0?'暂无 .ai 记忆，先生成/重建':r)});
}
function compareApksUi(){
  var a=$('cmpA').value.trim(),b=$('cmpB').value.trim();
  if(!a||!b){toast('填两个 APK 路径');return}
  bridgeCall('compareApk',[a,b]).then(function(r){showPre('projOut',r)});
}
function workspaceStatsUi(){
  if(!wsPath){toast('先打开工作区');return}
  bridgeCall('workspaceStats',[wsPath]).then(function(r){showPre('projOut',r)});
}
function buildHistoryUi(){
  if(!wsPath){toast('先打开工作区');return}
  bridgeCall('buildHistory',[wsPath]).then(function(r){showPre('projOut',r)});
}
function dexIndexUi(){
  if(!wsPath){toast('先打开工作区');return}
  bridgeCall('dexIndex',[wsPath]).then(function(r){showPre('projOut',r)});
}
function stagedAnalysisUi(){
  if(!wsPath){toast('先打开工作区');return}
  showPre('stagedOut','分析中…');
  bridgeCall('deepAnalysis',[wsPath,'staged','','',50]).then(function(r){showPre('stagedOut',r)});
}
function runTestScriptUi(){
  var script=$('testScript').value.trim();
  if(!script){toast('先写测试脚本');return}
  showPre('testOut','执行中…');
  bridgeCall('testScript',[wsPath,script],null,{timeoutSec:600})
    .then(function(r){showPre('testOut',r)});
}
function screenshotUi(){
  bridgeCall('screenshot',[wsPath]).then(function(r){showPre('testOut',r);toast(String(r).slice(0,100))});
}

/* ---- v6.4.0 五工作区 UI + Smali 编辑器 + 插件模板/调试 + 任务状态机 ----
 * 口径：入口只导航；桥功能无桥/桥报错一律明示未验证，不假成功。
 * Smali 复用 smaliExport/smaliValidate/smaliPatch；插件预览是本地文本，
 * 不等于保存/启用/注入；状态机与 task_step 共用 TASK_STATE_TRANSITIONS。 */
function centerBridgeNoteText(){
  return (typeof B!=='undefined'&&B&&(B.callAsync||B.callAsyncMode))
    ?'桥已连接（AndroidBridge 存在）：各中心结果以桥返回为准；真机注入/改包效果仍未验证，看各页结果与日志。'
    :'无桥（浏览器预览或桥未就绪）：入口可导航，导出/校验/回贴/日志/证据盘点均未验证、未执行，不会假报成功。';}
function renderCentersUi(){
  var note=$('centerBridgeNote');if(note)note.textContent=centerBridgeNoteText();
  var pt=$('ptPkg');if(pt&&!pt.value.trim()&&knownPkg())pt.value=knownPkg();
  if($('smaliEdText')&&$('smaliEdText').value)smaliEditorSync();
  renderTaskStateUi();}
function centerReportUi(kind){
  var out=$('centerReportOut');if(!out)return;
  var method=kind==='final'?'finalAcceptance':'workbenchReport';
  var label=kind==='final'?'final_acceptance 最终验收清单':'workbench_report 工作台证据盘点';
  out.style.display='block';
  if(!B||(!B.callAsync&&!B.callAsyncMode)){
    out.textContent='未验证：无桥，未执行 '+label+'（不假报证据/验收结果）。';return;}
  if(!wsPath){out.textContent='未验证：先打开工作区再跑 '+label+'（无工作区不盘点）。';return;}
  out.textContent='执行中… '+label;
  bridgeCall(method,[wsPath]).then(function(r){
    out.textContent=String(r==null?'':r)||('未验证：'+label+' 桥返回为空');});}

/* Smali 编辑器 */
var smaliEdTarget=null,smaliEdGen=0;
function smaliEdInputs(){
  return {ws:wsPath,cls:($('smaliEdCls')||{}).value?$('smaliEdCls').value.trim():'',
    method:($('smaliEdMethod')||{}).value?$('smaliEdMethod').value.trim():'',
    sig:($('smaliEdSig')||{}).value?$('smaliEdSig').value.trim():'',
    dex:($('smaliEdDex')||{}).value?$('smaliEdDex').value.trim():''};}
function smaliEditorSync(){
  var ta=$('smaliEdText');if(!ta)return;
  var text=ta.value,code=$('smaliEdHlCode'),note=$('smaliEdHlNote');
  if(code&&typeof highlightCode==='function'){
    var r=highlightCode(text,'smali');
    if(r.capped){code.textContent=text;
      if(note)note.textContent='（过大，高亮已降级纯文本：'+(r.cappedReason||'超限')+'）';}
    else{code.innerHTML=r.html+(text.slice(-1)==='\n'?' ':'');
      if(note)note.textContent='';}
  }
  var list=$('smaliMethodList');if(!list)return;
  list.innerHTML='';
  var lines=text.split('\n'),found=[];
  for(var i=0;i<lines.length;i++){
    var m=lines[i].match(/^\s*\.method\s+(.+)$/);
    if(!m)continue;
    var rest=m[1].trim(),paren=rest.indexOf('(');
    var head=paren>=0?rest.slice(0,paren):rest;
    var toks=head.split(/\s+/),name=toks[toks.length-1]||rest;
    found.push({line:i+1,name:name,sig:paren>=0?rest.slice(paren):'',text:lines[i].trim()});
  }
  if(!found.length){
    list.textContent='暂无 .method（导出或粘贴后自动列出，点条目跳到该行）';return;}
  found.slice(0,200).forEach(function(f){
    var row=document.createElement('div');row.className='smali-method-row';
    var badge=document.createElement('span');badge.className='state-badge state-running';
    badge.textContent='L'+f.line;
    var tx=document.createElement('span');tx.textContent=f.name+f.sig;
    row.appendChild(badge);row.appendChild(tx);
    row.onclick=(function(line){return function(){smaliEditorJump(line)}})(f.line);
    list.appendChild(row);});
  if(found.length>200){
    var more=document.createElement('div');more.className='small';
    more.textContent='共 '+found.length+' 个方法，只列前 200 个（已明示截断）';
    list.appendChild(more);}}
function smaliEditorJump(line){
  var ta=$('smaliEdText');if(!ta)return;
  var lines=ta.value.split('\n');
  if(line<1||line>lines.length){toast('行号超出当前文本');return;}
  var pos=lines.slice(0,line-1).join('\n').length+(line>1?1:0);
  ta.focus();ta.setSelectionRange(pos,pos+(lines[line-1]||'').length);
  ta.scrollTop=Math.max(0,(line-1)*19-40);
  toast('第 '+line+' 行');}
function smaliEditorExportUi(){
  var inp=smaliEdInputs(),res=$('smaliEdResult'),tgt=$('smaliEdTarget');
  if(!inp.cls){toast('先填类名');return;}
  if(!wsPath){if(res)res.textContent='未验证：先打开工作区再导出（未执行 smaliExport）。';return;}
  if(!B||(!B.callAsync&&!B.callAsyncMode)){
    if(res)res.textContent='未验证：无桥，未执行 smaliExport，编辑区文本不是导出结果。';return;}
  var gen=++smaliEdGen;
  if(res)res.textContent='导出中… smaliExport '+inp.cls+(inp.method?'->'+inp.method:'');
  bridgeCall('smaliExport',[inp.ws,inp.cls,inp.method,inp.sig,inp.dex]).then(function(r){
    if(gen!==smaliEdGen)return; /* 连点导出时迟到结果不覆盖新目标 */
    var text=String(r==null?'':r);
    if(text.indexOf('ERROR')===0){
      smaliEdTarget=null;
      if(tgt)tgt.textContent='当前目标：导出失败，无可回贴目标';
      if(res)res.textContent=text;return;}
    smaliEdTarget={ws:inp.ws,cls:inp.cls,method:inp.method,sig:inp.sig,dex:inp.dex};
    $('smaliEdText').value=text;smaliEditorSync();
    if(tgt)tgt.textContent='当前目标：'+inp.cls+(inp.method?'->'+inp.method+inp.sig:'（整类，只看；回贴须填方法名并重新导出该方法）')
      +(inp.dex?' · '+inp.dex:'');
    if(res)res.textContent='导出完成（'+text.length+' 字）。改完先校验，再回贴；回贴结果以 smaliPatch 桥返回为准。';});}
function smaliEditorValidateUi(){
  var ta=$('smaliEdText'),res=$('smaliEdResult');
  if(!ta||!ta.value.trim()){toast('编辑区为空，先导出或粘贴 smali');return;}
  if(!B||(!B.callAsync&&!B.callAsyncMode)){
    if(res)res.textContent='未验证：无桥，未执行 smaliValidate（本地高亮/方法列表不等于校验通过）。';return;}
  if(res)res.textContent='校验中… smaliValidate';
  bridgeCall('smaliValidate',[ta.value]).then(function(r){
    if(res)res.textContent=String(r==null?'':r)||'未验证：smaliValidate 桥返回为空';});}
function smaliEditorPatchUi(){
  var inp=smaliEdInputs(),res=$('smaliEdResult'),t=smaliEdTarget;
  if(!t||!t.method){
    if(res)res.textContent='未回贴：先导出一个具体方法（整类导出/手工粘贴不能回贴，防写错目标）。';
    toast('先导出具体方法再回贴');return;}
  if(inp.ws!==t.ws||inp.cls!==t.cls||inp.method!==t.method||inp.sig!==t.sig||inp.dex!==t.dex){
    if(res)res.textContent='未回贴：输入框目标与导出快照不一致（'+t.cls+'->'+t.method+t.sig+'），重新导出当前目标再改。';
    return;}
  var gate=manualGateReason('smali 回贴');if(gate){toast(gate);return;}
  if(!confirm('把编辑后的 smali 回贴到 '+t.cls+'->'+t.method+t.sig+'？'))return;
  var text=$('smaliEdText').value;
  return guardOnce('smaliEdPatch',function(){
    return bridgeCall('smaliPatch',[t.ws,t.cls,t.method,t.sig,text,t.dex]).then(function(r){
      var out=String(r==null?'':r);
      if(res)res.textContent=out?formatResult(out):'未验证：smaliPatch 桥返回为空';
      if(out&&parseResult(out).status!=='failed'){
        /* UI 刷新白名单：dex 可能已变，只刷新不报成功 */
        if(typeof renderFiles==='function')renderFiles();
        if(typeof markEditorStale==='function')markEditorStale('dex 可能已被 smali 编辑器补丁修改');}
    });},'smali 回贴');}
function smaliEditorTool(args,run){
  args=args||{};var action=String(args.action||'');
  if(action==='validate'){
    if(!args.text)return 'ERROR: smali_editor validate 须带 text';
    return bridgeCall('smaliValidate',[args.text],run)
      .then(function(r){return formatResult(r)});}
  if(action==='export'){
    if(!wsPath)return 'ERROR: smali_editor export 先打开工作区';
    if(!args.className)return 'ERROR: smali_editor export 须带 className';
    return bridgeCall('smaliExport',[wsPath,args.className,args.methodName||'',
      args.signature||'',args.dexName||''],run);}
  if(action==='patch'){
    if(!wsPath)return 'ERROR: smali_editor patch 先打开工作区';
    if(!args.className||!args.methodName||!args.smali)
      return 'ERROR: smali_editor patch 须带 className+methodName+smali';
    return bridgeCall('smaliPatch',[wsPath,args.className,args.methodName,
      args.signature||'',args.smali,args.dexName||'',args.backend||''],run)
      .then(function(r){return formatResult(r)});}
  return 'ERROR: smali_editor action 须为 export/validate/patch';}

/* 插件模板 / Hook 调试 */
function pluginTemplateForm(){
  function v(id){var e=$(id);return e?String(e.value||'').trim():''}
  return {name:v('ptName')||'MyPlugin',pkg:v('ptPkg'),type:v('ptType')||'probe',
    cls:v('ptCls'),method:v('ptMethod'),text:v('ptText')};}
function pluginTemplatePreviewText(f){
  f=f||{};
  var warnings=[];
  if((f.type==='method_log'||f.type==='method_hook')&&(!f.cls||!f.method))
    warnings.push('方法插件须填类名+方法名，当前缺失，预览不能当可保存配置');
  if(f.type==='method_hook'&&f.text&&typeof validateReturnSpec==='function'){
    var e=validateReturnSpec(f.text);if(e)warnings.push(e);}
  var cfg={name:f.name||'MyPlugin',target:f.pkg||'(所有已勾作用域)',type:f.type||'probe',
    cls:f.cls||'',method:f.method||'',text:f.text||''};
  return (warnings.length?'⚠️ '+warnings.join('；')+'\n':'')
    +'【本地预览，未保存/未启用/未注入】\n'+JSON.stringify(cfg,null,2)
    +'\n\nHook 骨架（示意，真实配置以插件中心保存为准）：\n'
    +'target='+(f.pkg||'(所有作用域)')+'\n'
    +'class='+(f.cls||'(探针/提示无需类名)')+'\n'
    +'method='+(f.method||'(探针/提示无需方法名)')+'\n'
    +'保存后须在 LSPosed 勾目标作用域、强停重启目标，看带时间 BRIDGE_OK/INJECTED 日志才算命中；无日志=未验证。';}
function pluginTemplatePreviewUi(){
  var f=pluginTemplateForm(),pre=$('pluginTemplatePreview'),res=$('pluginTemplateResult');
  if(pre)pre.textContent=pluginTemplatePreviewText(f);
  if(res)res.textContent='已生成本地预览（未保存/未启用/未注入）。';
  return f;}
function pluginTemplateGenerateUi(){
  var f=pluginTemplatePreviewUi(),res=$('pluginTemplateResult');
  if(!B||!B.makePlugin){
    if(res)res.textContent='未验证：无 makePlugin 桥，未生成模板文件（上面只是本地预览）。';
    return;}
  /* 复用插件中心旧模板表单+makePlugin（内含确认与覆盖提示） */
  if($('plName'))$('plName').value=f.name;
  if($('plPkg'))$('plPkg').value=f.pkg;
  if($('plCls'))$('plCls').value=f.cls||'com.example.MainActivity';
  if($('plMethod'))$('plMethod').value=f.method||'onCreate';
  if($('plResult'))$('plResult').textContent=''; /* 清旧结果，取消/被拦不抄旧成功 */
  makePlugin();
  var old=$('plResult');
  if(res)res.textContent=old&&old.textContent?old.textContent
    :'已调用 makePlugin，结果见插件中心模板区（生成模板不等于插件已启用/注入）。';}
function pluginTemplateToCenterUi(){
  var f=pluginTemplatePreviewUi();
  if($('lpName'))$('lpName').value=f.name;
  if($('lpPkg'))$('lpPkg').value=f.pkg;
  if($('lpType'))$('lpType').value=f.type;
  if($('lpCls'))$('lpCls').value=f.cls;
  if($('lpMethod'))$('lpMethod').value=f.method;
  if($('lpText')&&f.type==='toast')$('lpText').value=f.text;
  if($('lpReturn')&&f.type==='method_hook')$('lpReturn').value=f.text;
  openPluginCenter();
  toast('已填入插件中心新建表单（未保存未启用，确认后点「新建并启用」）');}
function pluginTemplateTool(args){
  args=args||{};
  var f={name:String(args.name||'MyPlugin'),pkg:String(args.pkg||knownPkg()||''),
    type:String(args.type||'probe'),cls:String(args.cls||''),
    method:String(args.method||''),text:String(args.text||'')};
  if(args.action==='generate'){
    if(f.type&&f.type!=='probe')
      return 'ERROR: plugin_template generate 只生成探针模板，type='+f.type+' 的配置须走插件中心保存，未生成（不吞 type/text 冒充已生成）';
    if(f.text)return 'ERROR: plugin_template generate 不支持 text 参数，未生成（请走插件中心）';
    if(!args.name)return 'ERROR: plugin_template generate 须带 name，未生成（不静默默认 MyPlugin）';
    if(!args.pkg)return 'ERROR: plugin_template generate 须带 pkg 目标包，未生成（不静默默认当前包）';
    if(!/^[A-Za-z_][A-Za-z0-9_]*(\.[A-Za-z_][A-Za-z0-9_]*)+$/.test(f.pkg))return 'ERROR: plugin_template generate pkg 非法包名：'+f.pkg+'，未生成';
    if(!f.cls||!f.method)
      return 'ERROR: plugin_template generate 须带 cls+method，未生成（不静默默认 com.example/onCreate）';
    if(!/^[A-Za-z_$][A-Za-z0-9_$]*(\.[A-Za-z_$][A-Za-z0-9_$]*)+$/.test(f.cls))return 'ERROR: plugin_template generate cls 须为全限定类名：'+f.cls+'，未生成';
    if(!/^(<init>|<clinit>|[A-Za-z_$][A-Za-z0-9_$]*)$/.test(f.method))return 'ERROR: plugin_template generate method 非法：'+f.method+'，未生成';
    if(!B||!B.makePlugin)
      return 'ERROR: plugin_template 未验证：无 makePlugin 桥，未生成模板（预览不等于已生成）';
    try{return String(B.makePlugin(f.name,f.pkg,f.cls,f.method));}
    catch(e){return 'ERROR: plugin_template 生成失败：'+((e&&e.message)||e)}}
  return pluginTemplatePreviewText(f);}
function hookDebugFormatLog(raw){
  var text=String(raw==null?'':raw);
  if(text.indexOf('ERROR')===0)
    return '未验证：读命中日志失败：'+text.slice(0,500);
  var lines=text.split('\n').filter(function(x){
    return x.trim()&&!/^\[exit=-?\d+\]$/.test(x.trim())&&x.trim()!=='[stderr]'});
  var hits=lines.filter(function(x){return /BRIDGE_OK|INJECTED|HOOK_FAIL/i.test(x)});
  if(!hits.length)
    return '未验证：最近日志无 BRIDGE_OK/INJECTED/HOOK_FAIL 命中。先确认 LSPosed 已启用工坊并勾目标作用域、插件已打开，再强停重启目标后立刻刷新；无命中不等于已注入。';
  var ok=hits.filter(function(x){return /BRIDGE_OK|INJECTED/i.test(x)}).length;
  var fail=hits.filter(function(x){return /HOOK_FAIL/i.test(x)}).length;
  var body=hits.join('\n');
  if(body.length>8000)body='…（共 '+body.length+' 字，只显示尾部 8000 字）\n'+body.slice(-8000);
  return '命中日志 '+hits.length+' 条（BRIDGE_OK/INJECTED '+ok+' · HOOK_FAIL '+fail
    +'；旧日志不等于本次注入，看时间戳）\n'+body;}
function hookDebugLogUi(){
  var out=$('hookDebugLog');if(!out)return;
  if(!B||(!B.callAsync&&!B.callAsyncMode)){
    out.textContent='未验证：无桥，未读命中日志（不假报已注入）。';return;}
  out.textContent='读取命中日志中…';
  return guardOnce('hookDebugLog',function(){
    return bridgeCall('runShellTimeout',
      ['logcat -d -t 3000 | grep -iE "BRIDGE_OK|INJECTED|HOOK_FAIL"',true,30])
      .then(function(r){out.textContent=hookDebugFormatLog(r)});},'看命中日志');}
function hookDebugRestartUi(){
  var pkg=(($('ptPkg')||{}).value||'').trim()||knownPkg();
  if(!pkg){toast('先填目标包名或选择应用');return;}
  return lsposedRestartTarget(pkg,'hookDebugLog');}
function hookDebugTool(args,run){
  args=args||{};
  if(args.action==='lifecycle'){
    if(!Number.isInteger(args.hits)||!Number.isInteger(args.minHost)||!Number.isInteger(args.host))
      return 'ERROR: hook_debug lifecycle hits/minHost/host 须为整数';
    return bridgeCall('hookLifecycle',[args.stages||'',args.hits,args.pluginId||'',
      args.version||'',args.minHost,args.host],run);}
  return bridgeCall('runShellTimeout',
    ['logcat -d -t 3000 | grep -iE "BRIDGE_OK|INJECTED|HOOK_FAIL"',true,30],run)
    .then(function(r){return hookDebugFormatLog(r)});}

/* 统一任务状态机 UI + task_state 工具 */
var TASK_STATE_LABELS={queued:'⏳ queued 待执行',running:'▶️ running 运行中',
  paused:'⏸ paused 已暂停',done:'✅ done 已完成',partial:'◐ partial 部分完成',
  unverified:'？ unverified 未验证',failed:'❌ failed 失败',
  skipped:'⏭ skipped 已跳过',cancelled:'⛔ cancelled 已取消',
  interrupted:'⚠️ interrupted 已中断',needs_recovery:'⚠️ needs_recovery 待恢复核查'};
function taskStateBadgeHtml(status){
  return '<span class="state-badge state-'+esc(status)+'">'
    +esc(TASK_STATE_LABELS[status]||status)+'</span>';}
function renderTaskStateUi(){
  var list=$('taskStateList');if(!list)return;
  var plan=(typeof taskPlanV35==='function')?taskPlanV35():null;
  list.innerHTML='';
  if(!plan||!plan.steps.length){
    list.textContent='暂无结构化计划（Agent 用 task_plan 创建后这里显示；无计划不造假任务）';
    return;}
  var head=document.createElement('div');
  head.innerHTML='<b>目标：</b>'+esc(plan.goal||'')
    +' · 进度 '+plan.steps.filter(function(x){return x.status==='done'}).length
    +'/'+plan.steps.length+'（仅 done 计入）';
  list.appendChild(head);
  plan.steps.forEach(function(step){
    var row=document.createElement('div');row.className='task-state-row';
    var hd=document.createElement('div');hd.className='task-state-head';
    hd.innerHTML=taskStateBadgeHtml(step.status)
      +'<b>'+esc(step.id)+'</b><span>'+esc(step.title||'')+'</span>'
      +(step.tool?'<span class="small">工具 '+esc(step.tool)+'</span>':'')
      +((step.dependsOn&&step.dependsOn.length)
        ?'<span class="small">依赖 '+esc(step.dependsOn.join(','))+'</span>':'')
      +(step.error?'<span class="small">错误 '+esc(String(step.error).slice(0,120))+'</span>':'');
    row.appendChild(hd);
    var actions=document.createElement('div');actions.className='task-state-actions';
    var legal=TASK_STATE_TRANSITIONS[step.status]||[];
    TASK_STATE_LIST.forEach(function(to){
      var b=document.createElement('button');b.className='ghost';
      b.textContent='→ '+to;
      var ok=legal.indexOf(to)>=0;
      b.disabled=!ok;
      b.title=ok?('迁移到 '+to)
        :(to===step.status?'当前状态':'非法迁移：'+step.status+' 不能转到 '+to);
      if(ok)b.onclick=(function(id,target){
        return function(){taskStateTransitionUi(id,target)}})(step.id,to);
      actions.appendChild(b);});
    row.appendChild(actions);
    list.appendChild(row);});}
function taskStateTransitionUi(id,to){
  var note=(($('taskStateEvidence')||{}).value||'').trim();
  var r=updateTaskStep(id,to,to==='done'?note:undefined,
    to==='failed'?(note||'手工标记失败'):undefined);
  var res=$('taskStateResult');if(res)res.textContent=r;
  toast(String(r).slice(0,200));
  renderTaskStateUi();
  if(typeof renderTaskCenter==='function')renderTaskCenter();
  return r;}
function taskStateTool(args){
  args=args||{};
  if(args.action!==undefined&&['list','query','transition'].indexOf(args.action)<0)
    return 'ERROR: task_state action 须为 list/query/transition（list 列全部任务步）';
  if(args.action==='transition'){
    if(!args.id||!args.status)return 'ERROR: task_state transition 须带 id+status';
    var r=updateTaskStep(args.id,args.status,args.output,args.error);
    renderTaskStateUi();return r;}
  var plan=taskPlanV35();
  if(!plan||!plan.steps||!plan.steps.length)return '（无任务：暂无结构化计划，先 task_plan 创建；task_state 不造假任务）';
  return '目标：'+(plan.goal||'')+'\n'+plan.steps.map(function(x){
    return x.id+' ['+x.status+'] '+x.title
      +' · 合法迁移: '+((TASK_STATE_TRANSITIONS[x.status]||[]).join('/')||'(终态)');
  }).join('\n');}

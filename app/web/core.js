

window.onerror=function(m){try{toast('出错：'+String(m).slice(0,120))}catch(e){}};
function personalPromptText(){try{return B&&B.personalPrompt?String(B.personalPrompt()||''):''}catch(e){return ''}}
var APP_VERSION='4.1.1'; // 版本号单一来源（build.sh 同步由发布流程处理）
var B=window.AndroidBridge||null,apps=[],current=null,report=null,reportForWs='',wsPath='',curDir='',editPath='',returnToChat=false;
var wsGen=0,fileGen=0,mfGen=0,dexGen=0,searchGen=0,arscGen=0,logGen=0,termGen=0;
var manualBusy=0,inFlight={},queueHold=false,queueHoldReason='',projectsCache=[],appsState='loading';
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
return {baseUrl:strOr(s.baseUrl).trim(),model:strOr(s.model).trim(),key:strOr(s.key).trim()}}
function aiConfigOk(s){s=s||aiConfig();return!!(s.baseUrl&&s.model&&s.key)}
function persistQueue(){lsSet('apkstudio_queue',JSON.stringify({queue:chatQueue.slice(0,50),insertHead:insertHeadCount}))}
function persistPendingTask(t){
if(t)lsSet('apkstudio_pending_task',JSON.stringify(t));else lsDel('apkstudio_pending_task')}
function pendingTask(){var t=lsJson('apkstudio_pending_task',null);
return isObj(t)&&typeof t.text==='string'&&t.text?t:null}
// 项目记忆与任务计划：按工作区路径隔离，保存在本机 localStorage。
function projectStoreKey(kind){return 'apkstudio_'+kind+'_'+encodeURIComponent(String(wsPath||'__no_workspace__')).slice(0,500)}
function projectMemory(){var v=lsGet(projectStoreKey('project_memory'));return typeof v==='string'?v:''}
var PROJECT_STORE_KINDS=['project_memory','task_plan','task_plan_v35','build_history_note'];
function projectStoreKeyFor(kind,path){var enc=encodeURIComponent(String(path||'__no_workspace__'));
  if(enc.length<=500)return 'apkstudio_'+kind+'_'+enc;
  var h=5381;for(var i=0;i<enc.length;i++)h=((h<<5)+h+enc.charCodeAt(i))>>>0;
  return 'apkstudio_'+kind+'_'+enc.slice(0,480)+'_h'+h.toString(36)}
function migrateProjectStore(oldPath,newPath){
  if(!oldPath||!newPath||oldPath===newPath)return true;var ok=true;
  PROJECT_STORE_KINDS.forEach(function(kind){
    var v=lsGet(projectStoreKeyFor(kind,oldPath));
    if(v===null||v===undefined)return;
    if(lsSet(projectStoreKeyFor(kind,newPath),v))lsDel(projectStoreKeyFor(kind,oldPath));
    else ok=false;});
  return ok;}
function clearProjectStore(path){
  PROJECT_STORE_KINDS.forEach(function(kind){lsDel(projectStoreKeyFor(kind,path))});}
function saveProjectMemory(){
  var el=$('projectMemoryInput');if(!el)return false;
  if(!wsPath){toast('先打开工作区再保存项目记忆');return false}
  var value=String(el.value||'').slice(0,8000);
  if(!value.trim()&&projectMemory()&&!confirm('记忆内容为空，确定清空当前工作区的项目记忆？'))return false;
  if(!lsSet(projectStoreKey('project_memory'),value)){toast('项目记忆保存失败：本机存储空间可能不足');return false}
  el.value=value;toast('项目记忆已保存（仅本机、当前工作区）');return true;
}
function loadProjectMemoryUi(){var el=$('projectMemoryInput');if(el)el.value=projectMemory()}
function projectPlan(){var p=lsJson(projectStoreKey('task_plan'),[]);
  if(!Array.isArray(p))return [];return p.filter(function(x){return isObj(x)&&typeof x.text==='string'}).slice(0,100)}
function saveProjectPlan(p){return lsSet(projectStoreKey('task_plan'),JSON.stringify(p.slice(0,100)))}
function renderProjectPlan(){
  var host=$('todoList');if(!host)return;var items=projectPlan();host.innerHTML='';
  if(!items.length)return;
  var head=document.createElement('div');head.className='small';head.style.cssText='padding:6px 12px;font-weight:700';
  head.textContent='📋 Agent 任务计划 · '+items.filter(function(x){return x.done}).length+'/'+items.length+' 已完成';host.appendChild(head);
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
function workMode(){return lsGet(WORK_MODE_KEY)==='inject'?'inject':'pack'}
function isInjectMode(mode){return (mode||workMode())==='inject'}
function setWorkMode(m,quiet){
  m=(m==='inject')?'inject':'pack';
  var persisted=lsSet(WORK_MODE_KEY,m);
  renderWorkMode();
  if(!quiet){
    if(!persisted)toast('工作模式切换未持久化（本机存储不可用），重启后可能恢复改包模式');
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
      ?'🪝 插件注入模式（下个 Agent 任务生效）：不修改、不重打包目标 APK。工坊在 LSPosed 里启用并勾选目标作用域，插件注入目标进程工作；改插件后强停重启目标生效。Agent 的改包/写文件/打包/安装工具与 shell 写文件、pm install 等命令会被拦截并明示。'
      :'📦 改包模式（下个 Agent 任务生效）：修改工作区里的 APK 内容，打包签名后重新安装到手机。';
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
/* v4.0 工具单一规格：[name,category,readOnly,timeoutSec,confirm,injectBlocked]
 * 前端注册/只读/确认/注入拦截都从这里派生；Java ToolSpecs 同表，测试校验一致。 */
var TOOL_SPECS={};
[["todo_write", "agent", 0, 60, 0, 0],
["project_memory_read", "agent", 1, 60, 0, 0],
["project_memory_write", "agent", 0, 60, 0, 0],
["list_dir", "apk", 1, 60, 0, 0],
["read_file", "apk", 1, 60, 0, 0],
["search_workspace", "apk", 1, 120, 0, 0],
["dex_search", "apk", 1, 120, 0, 0],
["write_file", "apk", 0, 60, 1, 1],
["replace_text", "apk", 0, 60, 1, 1],
["run_command", "shell", 0, 60, 1, 0],
["grab_logcat", "android", 1, 60, 0, 0],
["analyze", "apk", 1, 300, 0, 0],
["pack_apk", "apk", 0, 600, 1, 1],
["copy_file", "apk", 0, 120, 1, 1],
["move_file", "apk", 0, 120, 1, 1],
["delete_file", "apk", 0, 120, 1, 1],
["manifest_info", "apk", 1, 60, 0, 0],
["manifest_edit", "apk", 0, 120, 1, 1],
["dex_replace_string", "apk", 0, 300, 1, 1],
["arsc_strings", "apk", 1, 120, 0, 0],
["arsc_replace_string", "apk", 0, 120, 1, 1],
["read_hex", "apk", 1, 60, 0, 0],
["install_apk", "android", 0, 600, 1, 1],
["launch_app", "android", 0, 120, 0, 0],
["force_stop", "android", 0, 60, 1, 0],
["merge_splits", "apk", 0, 300, 1, 1],
["task_plan", "agent", 0, 60, 0, 0],
["task_step", "agent", 0, 60, 0, 0],
["dex_index", "apk", 1, 300, 0, 0],
["dex_xref", "apk", 1, 300, 0, 0],
["method_detail", "apk", 1, 300, 0, 0],
["compare_apk", "apk", 1, 300, 0, 0],
["workspace_stats", "project", 1, 120, 0, 0],
["build_history", "project", 1, 60, 0, 0],
["screenshot", "android", 0, 60, 0, 1],
["test_script", "android", 0, 600, 0, 1],
["crash_analyze", "android", 1, 60, 0, 0],
["resource_lookup", "apk", 1, 120, 0, 0],
["validate_changes", "apk", 1, 300, 0, 0],
["ai_memory_rebuild", "agent", 0, 300, 0, 1],
["lsposed_plugin_list", "plugin", 1, 60, 0, 0],
["lsposed_plugin_save", "plugin", 0, 60, 1, 0],
["lsposed_probe_log", "plugin", 1, 60, 0, 0]].forEach(function(a){TOOL_SPECS[a[0]]={name:a[0],category:a[1],readOnly:!!a[2],timeoutSec:a[3],confirm:!!a[4],injectBlocked:!!a[5]}});
function toolSpec(name){return TOOL_SPECS[name]||null}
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
function injectShellBlockReason(cmd,ws){
  var s=String(cmd==null?'':cmd);
  if(!s.trim())return '命令为空';
  var workspace=String(ws||'');
  /* su/sh/bash -c '...' 内层命令递归检查，防套壳绕过 */
  var inner=s.match(/\b(?:su|sh|bash|ash)\b[^\n;|&]*?\s-c\s+(?:'([^']*)'|"([^"]*)")/);
  if(inner){
    var r=injectShellBlockReason(inner[1]||inner[2]||'',workspace);
    if(r)return r;
  }
  /* 重定向写文件（去掉引号内文本再查，grep 'a>b' 不误伤；>/dev/null、2>&1 放行） */
  var noQuote=shellMaskQuoted(s);
  var redir=noQuote.match(/(?:^|[\s;|&])\d*>>?\s*([^\s;|&]+)/);
  if(redir&&redir[1]!=='/dev/null'&&!/^&\d+$/.test(redir[1]))
    return 'shell 重定向写文件（'+redir[1]+'）';
  if(/>\s*\(/.test(noQuote))return 'shell 进程替换写出';
  var segments=shellSplitSegments(s);
  for(var i=0;i<segments.length;i++){
    var seg=segments[i].trim();
    if(!seg)continue;
    var tokens=shellSplitTokens(seg);
    /* 跳过 env 赋值与 sudo/busybox/toybox/command/exec/xargs 前缀看真命令 */
    var j=0;
    while(j<tokens.length&&(/^[A-Za-z_][A-Za-z0-9_]*=/.test(tokens[j])||
      ['sudo','busybox','toybox','command','exec','nohup','xargs'].indexOf(tokens[j])>=0))j++;
    if(j>=tokens.length)continue;
    var base=tokens[j].replace(/^.*\//,'').replace(/^['"]|['"]$/g,'');
    var rest=tokens.slice(j+1).join(' ');
    var segNoQuote=shellMaskQuoted(seg);
    var touchesWs=!!workspace&&seg.indexOf(workspace)>=0;
    var apkLike=/\.(apk|dex|arsc)\b|AndroidManifest\.xml/.test(seg);
    var tmpOnly=function(tok){return /^(\/tmp\/|\/data\/local\/tmp\/)/.test(String(tok||'').replace(/^['"]|['"]$/g,''))};
    var lastTok=tokens[tokens.length-1];
    if((base==='pm'||(base==='cmd'&&/^package\b/.test(rest)))&&
       /\b(install|uninstall|clear|enable|disable|grant|revoke|set-install)/.test(rest))
      return 'pm/cmd package 安装或改包状态命令（'+seg.slice(0,80)+'）';
    if(['rm','mv','cp','rsync','install','ln','shred'].indexOf(base)>=0){
      /* cp/rsync 读工作区写临时目录是只读分析，放行；mv/rm 触及工作区仍拦 */
      if((base==='cp'||base==='rsync')&&tmpOnly(lastTok))continue;
      if(touchesWs||apkLike)return base+' 触及工作区/APK 文件（'+seg.slice(0,80)+'）';
      if(!tmpOnly(lastTok))return base+' 写非临时路径（注入模式只允许写 /tmp 或 /data/local/tmp）';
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
    if(base==='tee'&&rest&&rest.indexOf('/dev/null')<0)return 'tee 写文件';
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
    if(base==='settings'&&/(^|\s)put\b/.test(rest))return 'settings put 改系统设置';
    if(['setprop','mount','reboot','svc'].indexOf(base)>=0)return base+' 改系统状态';
    if(base==='eval'){
      var er=injectShellBlockReason(rest.replace(/^['"]|['"]$/g,''),workspace);
      if(er)return er;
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
  '流程：先用 dex_search/dex_index/dex_xref/analyze/manifest_info 只读定位目标类与方法 → 用 lsposed_plugin_save 生成/更新插件配置（探针 probe、方法日志 method_log 填 cls+method，或屏幕提示 toast 填 text 提示文字默认注入成功；target 填目标包名）→ 提醒用户强停并重启目标应用 → 用 lsposed_probe_log 看 BRIDGE_OK/INJECTED/HOOK_FAIL 日志确认注入；日志带时间标注，无新行或时间不明不得宣称注入成功。'+
  '改包类工具（write_file/replace_text/pack_apk/install_apk/manifest_edit/dex_replace_string 等）、MCP 工具已被系统拦截，run_command 只允许只读命令（写文件重定向、rm/mv/cp 写工作区、pm install、sed -i、解包打包等会被拦截并明示原因）；拦截在前端与 Java 桥层双重执行（任务模式随桥调用传给 Java），但 shell 判定是启发式而非沙箱，不要尝试绕过，也不要建议改包；用户要改包时请他切回改包模式发新任务。'+
  '插件能力边界如实说明：插件类型有探针、方法日志、method_hook 与 toast；method_hook 可记录参数并按 return_value 规格（boolean/int/long/float/double/string/null/void）改返回值，类型不符不替换并打 HOOK_FAIL；不能任意改逻辑，超出能力时明示做不到，不要假装已实现。'+
  '作用域勾选只能用户在 LSPosed 界面手动完成，你不能代替；未确认作用域时先引导用户勾选。'+
  '双向同步：你新建/启停/删除的插件会同步显示在插件中心（按目标包分组，用户可用开关打开/关闭、整组开关、搜索）；用户在插件中心改的开关你用 lsposed_plugin_list 能读到最新状态（分组报已打开/已关闭数）。保存结果若报同步失败/partial/file_only，不得宣称已生效，先点插件中心「重试同步」并确认 LSPosed 模块总开关已启用。';
  return '当前任务工作模式：改包模式（本任务内锁定）。修改工作区 APK 内容后打包签名并重新安装，走改→pack_apk→install_apk 闭环。'+
  '插件中心与 lsposed_plugin_* 工具也可用于查看/管理已有插件；如用户不想改包、想靠 LSPosed 插件注入，请他切到插件注入模式发新任务，不要在改包模式里生成插件配置冒充注入。';
}
function aiChatUrl(base){var b=String(base||'').trim().replace(/\/+$/,'');
  return /\/chat\/completions$/i.test(b)?b:b+'/chat/completions'}
function updateTargetBar(){
  var has=!!(current&&(current.pkg||wsPath));
  $('targetName').textContent=has?('🎯 '+(current.name||current.pkg)):'未选择分析应用';
  $('targetPkg').textContent=has?(((knownPkg()||'包名待分析校正'))+(wsPath?' · 工作区 '+wsPath:'')):'点「选择应用」选应用，或在文件管理器/微信里把 APK 分享到工坊直接打开';
  $('targetIco').textContent=has?(current.name||current.pkg||'📱').slice(0,1):'📱';
  $('targetBtn').textContent=has?'切换应用':'选择应用';
  $('targetClear').style.display=has?'':'none';
  loadProjectMemoryUi();renderProjectPlan();
}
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
updateTargetBar();toast('已清除分析目标');return true}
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
if(typeof refreshProjectsAsync==='function')refreshProjectsAsync(function(){renderPicker()});
if(B&&!apps.length&&typeof refreshAppsAsync==='function')refreshAppsAsync(function(){renderPicker()});
}
function closePicker(){$('pickerScrim').style.display='none';$('picker').style.display='none'}
function renderPicker(){
  var q=($('pickerSearch').value||'').toLowerCase();
   var ps=projectsCache.filter(function(p){return!q||p.name.toLowerCase().indexOf(q)>=0});
  var pp=$('pickerProjects');pp.innerHTML=ps.length?'':(B?'暂无工作区（或列表还在加载）':'浏览器预览模式无工作区');
  ps.forEach(function(p){var row=document.createElement('div');row.className='app-row';
    row.innerHTML='<div class="app-ico">📂</div><div><b></b><br><span class="pkg"></span></div>';
    row.querySelector('b').textContent=p.name;row.querySelector('.pkg').textContent=p.path;
    row.onclick=function(){pickerProject(p.path,p.name)};pp.appendChild(row)});
  var list=apps.filter(function(a){return !q||a.name.toLowerCase().indexOf(q)>=0||a.pkg.toLowerCase().indexOf(q)>=0});
  $('pickerApps').innerHTML=(list.length>100?'<div class="small">共 '+list.length+' 个，只显示前 100，输入关键词缩小范围</div>':'')+list.slice(0,100).map(function(a){
    return '<div class="app-row" onclick="pickerApp('+apps.indexOf(a)+')"><div class="app-ico">'+esc(a.name.slice(0,1))+'</div><div><b>'+esc(a.name)+'</b><br><span class="pkg">'+esc(a.pkg)+'</span></div></div>';
  }).join('')||(B?(appsState==='loading'?'应用列表加载中…':appsState==='error'?'应用列表读取失败（不是没有应用）':'没有匹配应用'):'浏览器预览模式无应用列表');
}
function pickerApp(i){closePicker();returnToChat=true;openApp(i)}
function pickerProject(path,name){closePicker();returnToChat=true;openProject(path,name)}
function pickerPickFile(){closePicker();returnToChat=true;pickFromSystem()}
function pickerOpenPath(){var p=$('pickerPath').value.trim();if(!p){toast('先填 APK 路径');return}closePicker();returnToChat=true;$('apkPath').value=p;openByPath()}
function $(id){return document.getElementById(id)}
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
  chatSink.html='<details class="diff" open><summary>📝 '+esc(path)+'（'+esc(label||'事后记录')+'，第 '+(p+1)+' 行起，-'+delN+' +'+addN+'）</summary>'+big+rows+trunc+'</details>';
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
document.querySelectorAll('nav button').forEach(function(b){
  b.onclick=function(){switchPage(b.dataset.page)};
});
function toggleTheme(){var dark=document.body.classList.toggle('dark');
document.body.classList.toggle('light',!dark);
lsSet('apkstudio_theme',dark?'dark':'light');
  $('themeBtn').textContent=dark?'☀️':'🌙'}
function confirmExecOn(){return lsGet('apkstudio_confirm_exec')==='1'}
function setConfirmExec(on){if(!lsSet('apkstudio_confirm_exec',on?'1':'0')){toast('设置保存失败（存储不可用）');return}toast(on?'已开启执行前确认':'已关闭确认，AI 直接执行')}
function agentMaxSteps(){var n=parseInt(lsGet('apkstudio_agent_steps')||'50',10);return isNaN(n)||n<1?50:Math.min(n,500)}
function setAgentMaxSteps(v){var n=parseInt(v,10);if(isNaN(n)||n<1)n=50;lsSet('apkstudio_agent_steps',String(Math.min(n,500)));toast('Agent 步数上限 '+agentMaxSteps())}
setTimeout(function(){var c=$('confirmExec');if(c)c.checked=confirmExecOn();var m=$('agentMaxSteps');if(m)m.value=agentMaxSteps()},0);
if(lsGet('apkstudio_theme')==='dark'){document.body.classList.add('dark');
  setTimeout(function(){$('themeBtn').textContent='☀️'},0)}
else{document.body.classList.add('light');
  setTimeout(function(){$('themeBtn').textContent='🌙'},0)}
var PAGE_TITLES={chat:'对话',apps:'应用',tools:'工具箱',term:'终端',me:'我的',files:'工作区文件',analysis:'分析',test:'日志 / 打包',plugin:'插件中心',mcp:'MCP',perf:'性能',browser:'浏览器',exp:'实验功能',task:'任务中心'};
var NAV_OF={files:'tools',analysis:'tools',test:'tools',plugin:'tools',mcp:'tools',perf:'tools',browser:'tools',exp:'tools',task:'tools'};
function switchPage(p){
  var nav=NAV_OF[p]||p;
  document.querySelectorAll('nav button').forEach(function(x){
    x.classList.toggle('on',x.dataset.page===nav)});
  document.querySelectorAll('.page').forEach(function(x){
    x.classList.toggle('on',x.id==='page-'+p)});
  $('pageTitle').textContent=PAGE_TITLES[p]||'APK AI 工坊';
  window.scrollTo(0,0);
  if(p==='perf')refreshPerf();
  if(p==='task'&&typeof renderTaskCenter==='function')renderTaskCenter();
  if(p==='plugin'&&typeof lsposedList==='function')lsposedList();
}
function navTool(page,cardId){
  switchPage(page);
  setTimeout(function(){
    var el=$(cardId);
    if(el&&el.scrollIntoView)el.scrollIntoView({behavior:'smooth'});
  },60);
}
if(B){
try{$('storageInfo').textContent='工作区位置：'+B.storageInfo()}catch(e){}
$('rootStatus').textContent='root: 检测中…（异步，不卡界面）';
setTimeout(function(){
if(typeof bridgeCall==='function'){
bridgeCall('rootCheck',[]).then(function(r){
$('rootStatus').textContent=String(r).indexOf('ERROR')===0?'root 检测失败：'+r:'root: '+r});
if(typeof refreshAppsAsync==='function')refreshAppsAsync();
if(typeof renderProjects==='function')renderProjects();
}else{
try{$('rootStatus').textContent='root: '+B.rootCheck()}catch(e){$('rootStatus').textContent='root 检测失败'}
try{apps=sanitizeApps(JSON.parse(B.listApps()||'[]'));appsState='ok'}catch(e){apps=[];appsState='error'}
renderApps();renderProjects();
}
},0);
}else{$('rootStatus').textContent='浏览器预览模式';appsState='error'}
function renderApps(){
  var q=($('appSearch').value||'').toLowerCase();
  var list=apps.filter(function(a){return !q||a.name.toLowerCase().indexOf(q)>=0||a.pkg.indexOf(q)>=0});
  $('appList').innerHTML=(list.length>100?'<div class="small">共 '+list.length+' 个，只显示前 100，输入关键词缩小范围</div>':'')+list.slice(0,100).map(function(a){
    return '<div class="app-row" onclick="openApp('+apps.indexOf(a)+')">'+
      '<div class="app-ico">'+esc(a.name.slice(0,1))+'</div>'+
      '<div><b>'+esc(a.name)+'</b><br><span class="pkg">'+esc(a.pkg)+'</span></div></div>';
  }).join('')||(appsState==='loading'?'应用列表加载中…':appsState==='error'?'应用列表读取失败（不是没有应用，稍后重开应用页重试）':'没有匹配应用');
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
var editorDirty=false,editorFont=parseFloat(lsGet('apkstudio_editor_font'))||12.5,editBase=null,editStale=false;
var editLoading=false,editSaving=false,editLoadSeq=0,hexOffset=0,hexTotal=0,hexEnd=0;var HEX_PAGE=8192;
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
function toggleWrap(){var ed=$('editor');ed.wrap=ed.wrap==='off'?'soft':'off';toast(ed.wrap==='off'?'不换行':'自动换行')}
function fontStep(d){editorFont=Math.max(10,Math.min(20,editorFont+d));$('editor').style.fontSize=editorFont+'px';lsSet('apkstudio_editor_font',editorFont)}
function closeEditor(){
  if(typeof confirmDiscardEditor==='function'){if(!confirmDiscardEditor('关闭编辑器'))return}
  else if(editorDirty&&!confirm('有未保存修改，确定关闭？'))return;
  if(typeof resetEditorState==='function')resetEditorState();
  else{fileGen++;$('editorCard').style.display='none';editPath='';editorDirty=false;setEditMode('none')}}
function kv(k,v){return '<div class="kv"><span>'+k+'</span><b>'+esc(v)+'</b></div>'}
function saveAi(){
var ok=lsSet('apkstudio_ai',JSON.stringify({
baseUrl:$('aiBaseUrl').value.trim(),model:$('aiModel').value.trim(),key:$('aiKey').value.trim()}));
$('aiStatus').textContent=ok?'已保存':'保存失败：本地存储不可用/已满';
if(ok&&typeof pumpQueue==='function')pumpQueue();
return ok;
}
(function(){var s=aiConfig();
$('aiBaseUrl').value=s.baseUrl;$('aiModel').value=s.model;$('aiKey').value=s.key;})();
var aiCallbacks={},seq=0,chatHistory=[];
var stopGateBlocked=false,stopGateTimer=null,stopGatePolling=false,stopGateGen=0,stopGatePollGen=-1,unpackInFlight=0; // 未确认停止/解包中闸门：确认前不启动下一任务
var activeReq=null,chatQueue=[],holdPump=false,insertHeadCount=0; // 队首插入项数，保多次插入顺序
function clearChat(){
var wasBusy=chatBusy();
chatQueue=[];insertHeadCount=0;queueHold=false;queueHoldReason='';persistQueue();
if(agentBusyNow()&&agentRun.pendingInject)agentRun.pendingInject=[];
lsDel('apkstudio_chat_draft');var ci=$('chatInput');if(ci)ci.value='';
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
persistQueue();
$('queueList').innerHTML=chatQueue.map(function(q,i){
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
  if(chatQueue.length>=50){toast('队列已满（50 条），先等发送或删除排队项');return}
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
$('chatInput').value='';lsDel('apkstudio_chat_draft');
// Agent 在跑：真插入——不杀任务，下一步模型请求前带入（暂停态则插入并继续）。
if(agentBusyNow()&&!agentRun.stopping&&!agentRun.unconfirmedStop){
if(!agentRun.pendingInject)agentRun.pendingInject=[];
agentRun.pendingInject.push(t);
if(typeof updatePendingInjects==='function')updatePendingInjects(agentRun);
chatSink.html='<div class="chat-me">➕ 中途插入：'+esc(t)+'</div>';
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
chatQueue.splice(insertHeadCount,0,ctx+''+t);
insertHeadCount++;
renderQueue();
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
    think.querySelector('summary').textContent='💭 思考过程（'+r.reasoning.length+' 字，点开看）';
    think.querySelector('.think-body').textContent=r.reasoning;
  }else think.style.display='none';
  var ansEl=r.el.querySelector('.chat-answer');
  var ansText=r.answer||(r.done?'':'…');
  if(r._mdShown!==ansText){r._mdShown=ansText;ansEl.innerHTML=mdLite(ansText)}
}
function finishReq(r,how,errText){
  if(!r||r.done)return;
   r.done=true;r.end=Date.now();
clearInterval(r.timer);if(r.stopTimer)clearInterval(r.stopTimer);
if(r.watchdogTimer)clearInterval(r.watchdogTimer);
var pt=pendingTask();
if(pt&&pt.kind==='chat'&&pt.text===r.text)persistPendingTask(null);
  if(activeReq===r)activeReq=null;
  setChatBusy(false);
  if(how==='ok'){
    r.doneLabel='✅ 已完成';
    if(!r.discard){chatHistory.push({role:'user',content:r.text});
    chatHistory.push({role:'assistant',content:r.answer});}
  }else if(how==='stopped'){
r.doneLabel='⏹ 已停止（保留已答部分）';
if(!r.discard){
chatHistory.push({role:'user',content:r.text});
chatHistory.push({role:'assistant',content:(r.answer||'（尚无回答）')+'\n（此回答被用户中途停止，未答完）'});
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
if(!payload||payload==='[DONE]')return;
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
r.sseBuf=(r.sseBuf||'')+String(data||'');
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
if(joined==='[DONE]'){r.sseData=[];return}
try{JSON.parse(joined);streamDispatch(r,joined);r.sseData=[]}catch(e){/* 多行未拼完，等下一行/空行 */}
return}
if(/^(event|id|retry):/.test(line))return;
if(r.sseData&&r.sseData.length){
  // 上一行 data: JSON 被拆包：续行拼回再试解析
  r.sseData[r.sseData.length-1]+=line;
  var joined2=r.sseData.join('\n').trim();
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
function newStreamAcc(){return {content:'',reasoning:'',toolCalls:[],finishReason:'',error:'',sseBuf:'',sseData:[],sawChoice:false,badPayload:''}}
function streamAccDispatch(acc,payload){
  payload=String(payload||'').trim(); if(!payload||payload==='[DONE]')return;
  var d;try{d=JSON.parse(payload)}catch(e){if(!acc.badPayload)acc.badPayload=payload.slice(0,500);return}
  var err=aiErrorOf(d); if(err){acc.error=err;return}
  if(!Array.isArray(d.choices)||!d.choices.length)return;
  acc.sawChoice=true;
  var ch=isObj(d.choices[0])?d.choices[0]:{};
  if(ch.finish_reason)acc.finishReason=ch.finish_reason;
  var msg=isObj(ch.delta)?ch.delta:(isObj(ch.message)?ch.message:{});
  acc.reasoning+=aiTextOf(msg.reasoning_content)||aiTextOf(msg.reasoning)||aiTextOf(msg.thinking);
  acc.content+=aiTextOf(msg.content);
  if(Array.isArray(msg.tool_calls))msg.tool_calls.forEach(function(tc){
    if(!isObj(tc))return; var idx=Number.isInteger(tc.index)?tc.index:acc.toolCalls.length;
    var cur=acc.toolCalls[idx]||(acc.toolCalls[idx]={id:'',type:'function',function:{name:'',arguments:''}});
    if(tc.id)cur.id=String(tc.id); if(tc.type)cur.type=String(tc.type);
    if(isObj(tc.function)){if(tc.function.name)cur.function.name+=String(tc.function.name);
      if(tc.function.arguments!==undefined&&tc.function.arguments!==null)
        cur.function.arguments+=typeof tc.function.arguments==='string'
          ?tc.function.arguments:JSON.stringify(tc.function.arguments);}
  });
}
function streamAccFeed(acc,data,flush){
  acc.sseBuf+=String(data||''); var lines=acc.sseBuf.split('\n'); acc.sseBuf=flush?'':lines.pop();
  lines.forEach(function(raw){var line=raw.replace(/\r$/,'');
    if(line===''){if(acc.sseData.length){streamAccDispatch(acc,acc.sseData.join('\n'));acc.sseData=[]}return}
    if(line.charAt(0)===':')return;
    if(line.indexOf('data:')===0){acc.sseData.push(line.slice(5).replace(/^ /,''));
      var j=acc.sseData.join('\n').trim(); if(j==='[DONE]'){acc.sseData=[];return}
      try{JSON.parse(j);streamAccDispatch(acc,j);acc.sseData=[]}catch(e){} return}
    if(/^(event|id|retry):/.test(line))return;
    if(acc.sseData.length){acc.sseData[acc.sseData.length-1]+=line;
      var j2=acc.sseData.join('\n').trim(); try{JSON.parse(j2);streamAccDispatch(acc,j2);acc.sseData=[]}catch(e){} return}
    streamAccDispatch(acc,line);});
  if(flush&&acc.sseData.length){streamAccDispatch(acc,acc.sseData.join('\n'));acc.sseData=[]}
}
window.__aiStream=function(id,type,status,data){
var handler=streamHandlers[id]; if(handler){handler(type,status,data);return;}
var r=activeReq;
if(!r||r.id!==id||r.done)return;
r.lastChunkAt=Date.now();
if(r.stopping&&type==='chunk')return;
if(type==='chunk'){
r.gotChunk=true;
streamFeed(r,String(data||'')+'\n',false);
if(r.streamError){finishReq(r,'error','请求失败：'+r.streamError.slice(0,500));return}
renderReq(r);return;
}
if(type==='cancelled'){
if(r.watchdogFired&&!r.gotChunk&&!r.fellBack){fallbackNonStream(r,'流式超时无响应，改非流式重试…');return}
if(r.watchdogFired){finishReq(r,'error','流式响应超时（已确认终止，保留已答部分）');return}
finishReq(r,'stopped');return}
if(r.stopping&&(type==='done'||type==='error')){finishReq(r,'stopped');return}
if(type==='error'){
if(!r.gotChunk&&!r.answer&&!r.fellBack){fallbackNonStream(r,'流式连接失败，改非流式重试…');return}
finishReq(r,'error','请求失败：'+String(data||'').slice(0,500));return;
}
if(type==='done'){
streamFeed(r,'',true);
if(status<200||status>=300){
if(!r.answer&&!r.fellBack&&(status===400||status===404||status===422)){
fallbackNonStream(r,'接口不支持流式（HTTP '+status+'），改非流式重试…');return;
}
var out=data;try{out=aiErrorOf(JSON.parse(data))||out}catch(e){}
finishReq(r,'error','请求失败（HTTP '+status+'）：'+String(out).slice(0,500));return;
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
if(!r.fellBack&&!r.gotChunk){fallbackNonStream(r,'流式空响应，改非流式重试…');return}
finishReq(r,'error','空响应：接口未返回任何内容（不报成功）');return}
if(!r.answer&&r.reasoning)r.answer='（只有思考过程，无正文回答）';
if(r.finishReason==='length')r.answer+='\n⚠️ 回复因长度上限被截断，可发送“继续”';
finishReq(r,'ok');
}
};
function fallbackNonStream(r,note){
  r.fellBack=true;
  r.el.querySelector('.chat-status').textContent=note;
  var payload=JSON.parse(JSON.stringify(r.payload));delete payload.stream;
  if(!B||!B.httpPost){finishReq(r,'error','无网络桥');return}
  if(typeof httpPostTracked==='function'){
    var attemptFallback=function(){
    httpPostTracked(r.url,r.headers,JSON.stringify(payload),{
      onId:function(id){r.id=id},
      registerCancel:function(fn){r.httpCancelFn=fn}}).then(function(res){
      r.httpCancelFn=null;
      if(r.done)return;
      if(r.stopping||res.cancelled){finishReq(r,'stopped');return}
       if(!res.ok&&(res.status===429||res.status>=500||(!res.status&&!res.timedOut))&&(r.fallbackRetries||0)<2){
         r.fallbackRetries=(r.fallbackRetries||0)+1;
         r.el.querySelector('.chat-status').textContent='HTTP '+res.status+'，第 '+r.fallbackRetries+' 次重试…';
         setTimeout(function(){if(!r.done&&!r.stopping)attemptFallback()},2000*r.fallbackRetries);return}
       if(!res.ok){finishReq(r,'error','请求失败（HTTP '+res.status+'）：'+String(res.body).slice(0,500));return}
var d=null;try{d=JSON.parse(res.body)}catch(e){}
if(d){
var c=aiChoiceOf(d);
if(c.error){finishReq(r,'error','请求失败：'+c.error.slice(0,500));return}
applyDelta(r,c.msg);
if(c.finishReason==='length')r.answer+='\n⚠️ 回复因长度上限被截断，可发送“继续”';
}else splitThink(r,String(res.body));
if(!r.answer&&!r.reasoning){finishReq(r,'error','空响应：接口未返回任何内容（不报成功）');return}
if(!r.answer)r.answer='（只有思考过程，无正文回答）';
finishReq(r,'ok');
    });};
    attemptFallback();
  }else finishReq(r,'error','无网络桥');
}

/* 9.0.6 自动编译安装测试：观察pack/install/launch/logcat真实工具，错误解析+有界修复循环状态。 */
function v9SeqParseBuildError(text){
 var s=String(text||''),hits=[];
 var re=/([^\s:]+\.(?:java|kt|js|xml|smali)):(\d+)[:\s]+([^\n]{0,160})/g,m;
 while((m=re.exec(s))&&hits.length<20)hits.push({file:m[1],line:+m[2],msg:m[3]});
 if(!hits.length&&/ERROR|失败|exception/i.test(s))hits.push({file:'',line:0,msg:s.split('\n').filter(function(l){return /ERROR|失败|exception/i.test(l)})[0].slice(0,200)});
 return hits}
function v9SeqBuildState(task){
 task.build=task.build||{packs:0,installs:0,launches:0,crashes:0,repairs:0,lastError:'',artifact:''};return task.build}
function v9SeqBuildObserve(run,name,ok,text){
 var tier=(typeof v9014ToolTier==='function')?v9014ToolTier(ok):(typeof ok==='string'?ok:ok===true?'unverified':'failed');
 var verified=tier==='verified';
 var t=run&&run.v9taskId&&v9SeqGet(run.v9taskId);if(!t)return;
 var b=v9SeqBuildState(t);text=String(text||'');
 if(name==='pack_apk'){b.packs++;b.lastTier=tier;
   if(tier!=='failed'){var m=text.match(/产物路径[:：]\s*(\S+)/);if(m)b.artifact=m[1]}
   if(!verified){b.lastError=text.slice(0,1000);b.errors=v9SeqParseBuildError(text)}}
 if(name==='install_apk'){b.installs++;b.lastTier=tier;if(!verified)b.lastError=text.slice(0,1000)}
 if(name==='launch_app'){b.launches++;b.lastTier=tier;if(!verified)b.lastError=text.slice(0,1000)}
 if(name==='grab_logcat'&&/FATAL EXCEPTION/.test(text)){b.crashes++;b.lastError='崩溃日志含FATAL'}
 t.evidence=t.evidence||[];if(['pack_apk','install_apk','launch_app','grab_logcat'].indexOf(name)>=0)
  t.evidence.push({kind:tier,summary:name+' '+tier,at:Date.now()});
 v9SeqPut(t);return b}
function v9SeqRepairDecision(task,limit){
 var b=v9SeqBuildState(task||{});limit=limit||5;
 if(b.artifact&&b.installs>0&&b.launches>0&&!b.crashes)return{action:'done',reason:'编译安装启动证据齐'};
 if(b.repairs>=limit)return{action:'stop',reason:'修复达上限 '+limit+'，保留现场报告'};
 if(b.lastError)return{action:'repair',round:b.repairs+1,errors:b.errors||v9SeqParseBuildError(b.lastError),reason:'按真实错误定位修复后重编译'};
 return{action:'build',reason:'尚未编译'}}
var _v9ToolObs6=v9SeqToolObserved;
v9SeqToolObserved=function(run,name,ok,text){_v9ToolObs6(run,name,ok);if(typeof v9SeqBuildObserve==='function')v9SeqBuildObserve(run,name,ok,text||'')};

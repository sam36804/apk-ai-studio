/* 9.0.18 自主编译、测试、安装、启动、诊断和修复闭环（任务书版本七）。
 * 原则：构建命令只从项目画像+受支持 Wrapper 生成（参数数组、任务白名单，
 * 不拼接不可信任 Shell）；日志解析不出就保留原文不猜位置；修复有轮数/
 * 耗时/范围上限，签名与凭据类改动停下人工确认；每层测试缺证据标
 * NOT_RUN/UNVERIFIED，命令已发送不算安装/启动成功。 */
var V9018_VERSION='10.0.0';
var V9018_TASKS={assembleDebug:1,assembleRelease:1,bundleDebug:1,
  testDebugUnitTest:1,testReleaseUnitTest:1,lintDebug:1,lintRelease:1,
  connectedDebugAndroidTest:1,check:1,clean:1};
var V9018_HUMAN_TASKS={bundleRelease:1,publishRelease:1,signRelease:1};
var V9018_ENV_WHITELIST=['JAVA_HOME','ANDROID_HOME','ANDROID_SDK_ROOT','PATH','LANG','LC_ALL','GRADLE_USER_HOME'];
var V9018_SENSITIVE=/(^|\/)(keystore\.properties|signing\.properties|local\.properties|credentials?[^\/]*|secrets?[^\/]*)$|\.(jks|keystore|p12|pem|key)$/i;
var V9018_LAYERS=['static','unit','module','integration','artifact','device'];
var V9018_LAYER_TEXT={static:'静态检查',unit:'单元测试',module:'模块测试',
  integration:'集成测试',artifact:'APK产物检查',device:'设备安装启动'};

function v9018Norm(p){return String(p||'').replace(/\\/g,'/').replace(/^\.\//,'')}
function v9018Base(p){p=v9018Norm(p);return p.slice(p.lastIndexOf('/')+1)}
/* 括号配对取块体（跳过字符串字面量内的括号），找不到返回 null */
function v9018BlockBody(text,keyword){
  var m=new RegExp('\\b'+keyword+'\\s*\\{').exec(text);if(!m)return null;
  var i=m.index+m[0].length,depth=1,start=i,q='';
  for(;i<text.length;i++){var c=text[i];
    if(q){if(c==='\\')i++;else if(c===q)q='';continue}
    if(c==='"'||c==="'"){q=c;continue}
    if(c==='{')depth++;else if(c==='}'){depth--;if(!depth)return text.slice(start,i)}}
  return null}
/* 块体内顶层子块名（深度 0 处 name {），嵌套块不误报 */
function v9018TopLevelBlocks(body){
  var names=[],depth=0,q='',i=0;
  while(i<body.length){var c=body[i];
    if(q){if(c==='\\')i++;else if(c===q)q='';i++;continue}
    if(c==='"'||c==="'"){q=c;i++;continue}
    if(depth===0){var m=/^([A-Za-z_][\w]*)\s*\{/.exec(body.slice(i));
      if(m){names.push(m[1]);depth++;i+=m[0].length;continue}}
    if(c==='{')depth++;else if(c==='}')depth--;
    i++}
  return names}
/* Eva 补修①：路径归一化解析 ./ 与 ../，穿越归一化后判界 */
function v9018NormPath(p){
  p=String(p==null?'':p).replace(/\\/g,'/');
  var abs=p.charAt(0)==='/',out=[];
  p.split('/').forEach(function(seg){
    if(!seg||seg==='.')return;
    if(seg==='..'){if(out.length&&out[out.length-1]!=='..')out.pop();
      else if(!abs)out.push('..');return}
    out.push(seg)});
  return (abs?'/':'')+out.join('/')||(abs?'/':'.')}
/* 项目画像：输入文件清单（字符串数组或 {path:content}），只认真实文件，
 * 没读到的字段明示 unknown，不凭目录名猜包名/变体。 */
function v9018ProjectProfile(input){
  var files={},list=[];
  if(Array.isArray(input))input.forEach(function(p){list.push(v9018Norm(p));files[v9018Norm(p)]=''});
  else if(input&&typeof input==='object')Object.keys(input).forEach(function(p){
    list.push(v9018Norm(p));files[v9018Norm(p)]=String(input[p]==null?'':input[p])});
  function has(re){return list.filter(function(p){return re.test(p)})}
  function content(re){var hit=has(re)[0];return hit?files[hit]:''}
  var settings=content(/(^|\/)settings\.gradle(\.kts)?$/);
  var modules=[];
  var inc=settings.match(/include\s*\(?([^)\n]+)\)?/g)||[];
  inc.forEach(function(s){
    (s.match(/['"](:[^'"]+)['"]/g)||[]).forEach(function(m){
      var name=m.replace(/['"]/g,'');if(modules.indexOf(name)<0)modules.push(name)})});
  var gradles=has(/(^|\/)build\.gradle(\.kts)?$/);
  var allGradle=gradles.map(function(p){return files[p]}).join('\n');
  var flavors=[],buildTypes=[];
  /* Eva 补修③：productFlavors 括号配对解析，多 flavor 不只识别第一个
   * （旧非贪婪正则在首个 flavor 闭括号处截断）。 */
  var fmBody=v9018BlockBody(allGradle,'productFlavors');
  if(fmBody!==null)v9018TopLevelBlocks(fmBody).forEach(function(n){
    if(flavors.indexOf(n)<0)flavors.push(n)});
  ['debug','release'].forEach(function(t){
    if(new RegExp('buildTypes[\\s\\S]{0,400}\\b'+t+'\\s*\\{').test(allGradle)||
       gradles.length)buildTypes.push(t)});
  var manifest=content(/(^|\/)AndroidManifest\.xml$/);
  var pkg=(manifest.match(/package\s*=\s*"([^"]+)"/)||[])[1]||'';
  var ns=(allGradle.match(/namespace\s*[= ]\s*['"]([^'"]+)['"]/)||[])[1]||'';
  var variants=[];
  (flavors.length?flavors:['']).forEach(function(f){
    buildTypes.forEach(function(t){
      variants.push((f?f+t[0].toUpperCase()+t.slice(1):t))})});
  return{isAndroid:!!(manifest||/com\.android\.(application|library)/.test(allGradle)),
    hasWrapper:list.indexOf('gradlew')>=0||has(/(^|\/)gradlew$/).length>0,
    settingsGradle:has(/(^|\/)settings\.gradle(\.kts)?$/)[0]||'',
    gradleFiles:gradles,
    gradleProperties:has(/(^|\/)gradle\.properties$/)[0]||'',
    manifest:has(/(^|\/)AndroidManifest\.xml$/)[0]||'',
    packageName:pkg||ns||'',packageSource:pkg?'manifest':ns?'namespace':'unknown',
    modules:modules,flavors:flavors,buildTypes:buildTypes,variants:variants,
    signingConfig:/signingConfigs\s*\{/.test(allGradle),
    unknown:[pkg||ns?'':'packageName',modules.length?'':'modules',
      flavors.length?'':'flavors'].filter(Boolean)}}
/* 受控构建命令：参数数组，任务白名单；任意 Shell/元字符/未知任务拒绝。
 * 发布签名类任务须人工确认（needHuman），不自动执行。 */
function v9018BuildCommand(profile,task,opts){
  opts=opts||{};task=String(task||'');
  if(!profile||!profile.hasWrapper)
    return{ok:false,error:'NO_WRAPPER',reason:'项目无 Gradle Wrapper，不拼接系统 gradle/任意 Shell'};
  if(/[\s;&|`$<>()\\]/.test(task)||task.indexOf('..')>=0)
    return{ok:false,error:'UNTRUSTED_TASK',reason:'任务名含 Shell 元字符，拒绝拼接'};
  var bare=task.replace(/^:[A-Za-z0-9_-]+:/,'');
  var module=task!==bare?task.slice(0,task.length-bare.length-1):'';
  if(module&&profile.modules.length&&profile.modules.indexOf(module)<0)
    return{ok:false,error:'UNKNOWN_MODULE',reason:'模块 '+module+' 不在 settings.gradle include 清单'};
  /* Eva 补修②：flavor release bundle（如 bundleFreeRelease）同 bundleRelease
   * 人工门，不得绕过签名确认。 */
  if(V9018_HUMAN_TASKS[bare]||/^bundle[A-Z][A-Za-z0-9]*Release$/.test(bare)
      ||/^(publish|sign)[A-Z][A-Za-z0-9]*Release$/.test(bare))
    return{ok:false,needHuman:true,error:'SIGNING_HUMAN',
      reason:'发布/签名任务 '+bare+' 须人工确认，不自动执行'};
  if(!V9018_TASKS[bare]&&!/^(assemble|bundle|test|lint)[A-Z][A-Za-z0-9]*$/.test(bare))
    return{ok:false,error:'TASK_NOT_ALLOWED',reason:'任务 '+bare+' 不在受支持白名单'};
  var argv=['./gradlew',task,'--console=plain'];
  if(opts.offline)argv.push('--offline');
  return{ok:true,argv:argv,task:task,module:module||':app(默认)',
    variant:/Release/.test(bare)?'release':'debug',
    shell:false,note:'参数数组执行，不经 Shell 拼接'}}
/* 命令执行规格：工作目录须在工作区内、环境白名单、超时/输出上限/终止策略 */
function v9018CommandSpec(cmd,ws,opts){
  opts=opts||{};
  if(!cmd||!cmd.ok||!Array.isArray(cmd.argv))
    return{ok:false,error:'BAD_COMMAND',reason:'先经 v9018BuildCommand 生成受控命令'};
  var root=v9018NormPath(ws||'');
  var cwd=v9018NormPath(opts.cwd||ws||'');
  if(!root||(cwd!==root&&cwd.indexOf(root+'/')!==0))
    return{ok:false,error:'CWD_OUTSIDE',reason:'工作目录不在工作区内：'+cwd};
  var env={};V9018_ENV_WHITELIST.forEach(function(k){
    if(opts.env&&opts.env[k]!==undefined)env[k]=String(opts.env[k])});
  var dropped=Object.keys(opts.env||{}).filter(function(k){
    return V9018_ENV_WHITELIST.indexOf(k)<0});
  return{ok:true,argv:cmd.argv.slice(),cwd:cwd,env:env,droppedEnv:dropped,
    timeoutSec:Math.min(3600,Math.max(10,+opts.timeoutSec||900)),
    outputCapBytes:Math.min(16*1024*1024,Math.max(65536,+opts.outputCapBytes||4*1024*1024)),
    stdoutFile:'build-log-stdout.txt',stderrFile:'build-log-stderr.txt',
    killPolicy:'超时先 SIGTERM 进程组，5 秒未退 SIGKILL；日志文件保留现场',
    uiSummaryOnly:true}}
function v9018Category(line){
  if(/signing|keystore|签名|apksigner/i.test(line))return 'signing';
  if(/AAPT|resource|资源|R\.|linking/i.test(line))return 'resource';
  if(/AndroidManifest|manifest/i.test(line))return 'manifest';
  if(/dex|D8|R8|multidex/i.test(line))return 'dex';
  if(/test|junit|assertion/i.test(line))return 'test';
  if(/Could not (resolve|find)|dependency|依赖|repository/i.test(line))return 'dependency';
  if(/error:|错误|compilation failed|编译/i.test(line))return 'compile';
  return 'unknown'}
/* 日志诊断：提取任务/文件/行号/类别；解析不出保留原文标 parsed=false，
 * 绝不猜错误位置。退出码为 null 时不合成成功/失败。 */
function v9018ParseBuildLog(log,exitCode){
  var raw=String(log==null?'':log);
  var lines=raw.split('\n');
  var failedTask=(raw.match(/Execution failed for task '([^']+)'/)||[])[1]||'';
  var errors=[];
  lines.forEach(function(l){
    var m=l.match(/^(.+?\.(?:java|kt|xml|gradle|kts|properties)):(\d+)(?::(\d+))?:\s*(?:error|错误)?:?\s*(.*)$/i)
      ||l.match(/^e:\s*(.+?\.(?:java|kt)):(\d+):(\d+)\s+(.*)$/);
    if(m)errors.push({file:v9018Norm(m[1]),line:+m[2],column:m[3]?+m[3]:0,
      message:String(m[4]||'').slice(0,300),category:v9018Category(l)});
    else if(/BUILD FAILED|FAILURE:|error:|错误:/i.test(l)&&errors.length<50)
      errors.push({file:'',line:0,column:0,message:l.trim().slice(0,300),
        category:v9018Category(l)})});
  var success=/BUILD SUCCESSFUL/.test(raw);
  var verdict=exitCode===null||exitCode===undefined?'UNVERIFIED'
    :+exitCode===0?(success||!errors.length?'PASS':'UNVERIFIED'):'FAIL';
  return{exitCode:(exitCode===null||exitCode===undefined)?null:+exitCode,
    verdict:verdict,buildSuccessfulText:success,failedTask:failedTask,
    errors:errors.slice(0,50),parsed:errors.length>0||!!failedTask||success,
    rawRetained:true,rawBytes:raw.length,
    note:errors.length?'':'未解析出结构化错误，保留原始日志，不猜测位置'}}
function v9018SensitivePath(p){return V9018_SENSITIVE.test(v9018Norm(p))}
/* 修复计划/停止判定：轮数、耗时、改动范围、连续无进展、敏感改动 */
function v9018RepairDecision(state,diag,limits,now){
  state=state||{};limits=Object.assign({rounds:5,minutes:60,maxFiles:20},limits||{});
  now=now||Date.now();
  var targets=(state.targets||[]).map(v9018Norm);
  var sensitive=targets.filter(v9018SensitivePath);
  if(sensitive.length)
    return{action:'stop_human',reason:'涉及签名/凭据文件 '+sensitive.join('、')+'，自动修复不得直接修改，须人工确认',
      sensitive:sensitive};
  if(diag&&diag.errors&&diag.errors.some(function(e){return e.category==='signing'}))
    return{action:'stop_human',reason:'诊断为签名类错误，发布签名须人工处理',sensitive:[]};
  if((state.roundsUsed||0)>=limits.rounds)
    return{action:'stop_human',reason:'已用完 '+limits.rounds+' 轮自动修复，保留现场请求人工确认'};
  if(state.startedAt&&now-state.startedAt>limits.minutes*60000)
    return{action:'stop_human',reason:'自动修复总耗时超过 '+limits.minutes+' 分钟'};
  if(targets.length>limits.maxFiles)
    return{action:'stop_human',reason:'本轮改动范围 '+targets.length+' 个文件超过上限 '+limits.maxFiles};
  if((state.noProgress||0)>=2)
    return{action:'stop_human',reason:'连续 '+state.noProgress+' 轮错误指纹无变化，停止并保留现场'};
  if(!diag||!diag.errors||!diag.errors.length)
    return{action:'stop_human',reason:'无结构化诊断证据，不凭猜测改代码；先保留原始日志人工定位'};
  return{action:'repair',round:(state.roundsUsed||0)+1,
    targets:diag.errors.filter(function(e){return e.file}).map(function(e){
      return{file:e.file,line:e.line,category:e.category,evidence:e.message}}),
    requireSnapshot:true,requireDiffReview:true,
    reason:'修复须关联错误证据与源码位置，改前事务快照，改后差异审查+复测'}}
/* 分层测试：缺结果=NOT_RUN，失败=FAIL，证据齐才 PASS；不以低层代高层 */
function v9018TestLayers(results){
  results=results||{};
  var layers=V9018_LAYERS.map(function(id){
    var r=results[id];
    if(!r)return{id:id,label:V9018_LAYER_TEXT[id],state:'NOT_RUN',evidence:''};
    var state=r.state||(r.ok===true?'PASS':r.ok===false?'FAIL':'UNVERIFIED');
    if(['PASS','FAIL','NOT_RUN','UNVERIFIED','BLOCKED'].indexOf(state)<0)state='UNVERIFIED';
    if(state==='PASS'&&!r.evidence)state='UNVERIFIED';
    return{id:id,label:V9018_LAYER_TEXT[id],state:state,
      evidence:String(r.evidence||'').slice(0,300)}});
  var verdict=layers.some(function(l){return l.state==='FAIL'})?'FAIL'
    :layers.every(function(l){return l.state==='PASS'})?'PASS':'UNVERIFIED';
  return{layers:layers,verdict:verdict,
    missing:layers.filter(function(l){return l.state!=='PASS'})
      .map(function(l){return l.id+':'+l.state})}}
/* APK 产物证据：存在/非零/ZIP/包名版本/哈希/签名，缺字段 UNVERIFIED */
function v9018ArtifactCheck(fp){
  fp=fp||{};var missing=[];
  if(!fp.path)missing.push('path');
  if(!(fp.size>0))missing.push('size');
  if(fp.zipParseable!==true)missing.push('zipParseable');
  if(!fp.packageName)missing.push('packageName');
  if(!fp.versionName&&!fp.versionCode)missing.push('version');
  if(!/^[0-9a-f]{64}$/i.test(String(fp.sha256||'')))missing.push('sha256');
  if(fp.signatureVerified!==true)missing.push('signatureVerified');
  return{state:fp.exists===false?'FAIL':missing.length?'UNVERIFIED':'PASS',
    missing:missing,path:fp.path||'',size:fp.size||0,sha256:fp.sha256||'',
    packageName:fp.packageName||'',versionName:fp.versionName||'',
    versionCode:fp.versionCode||0}}
/* 设备证据：命令已发送/已提交不算成功，须设备返回+包名版本+探活 */
function v9018DeviceCheck(r){
  r=r||{};var missing=[];
  if(r.installResult!=='SUCCESS')missing.push('installResult');
  if(!r.packageName)missing.push('packageName');
  if(!r.versionCode&&!r.versionName)missing.push('version');
  if(!(r.pid>0))missing.push('launchPid');
  if(r.crashFree!==true)missing.push('crashFree');
  return{state:r.installResult==='FAILURE'?'FAIL':missing.length?'UNVERIFIED':'PASS',
    missing:missing,model:r.model||'unknown',androidVersion:r.androidVersion||'unknown',
    packageName:r.packageName||'',pid:r.pid||0,
    note:'设备型号/Android 版本可脱敏；无设备返回标 UNVERIFIED 不冒充已装'}}
/* 构建报告：字段缺失明示 unknown/NOT_RUN，不合成 */
function v9018BuildReport(input){
  input=input||{};
  var diag=input.diagnosis||v9018ParseBuildLog(input.log||'',input.exitCode);
  var layers=v9018TestLayers(input.tests||{});
  var artifact=v9018ArtifactCheck(input.artifact||{});
  var device=v9018DeviceCheck(input.device||{});
  var verdict=diag.verdict==='FAIL'||layers.verdict==='FAIL'||artifact.state==='FAIL'
    ||device.state==='FAIL'?'FAIL'
    :(diag.verdict==='PASS'&&layers.verdict==='PASS'&&artifact.state==='PASS'
      &&device.state==='PASS')?'PASS':'UNVERIFIED';
  var report={version:V9018_VERSION,sourceVersion:input.sourceVersion||'unknown',
    gitCommit:input.gitCommit||'unknown',command:input.argv||[],
    variant:input.variant||'unknown',exitCode:diag.exitCode,
    durationMs:(input.durationMs===undefined?null:input.durationMs),
    artifact:artifact,device:device,tests:layers,diagnosis:diag,
    failures:diag.errors,verdict:verdict,generatedAt:Date.now()};
  report.markdown=['# 构建报告 '+verdict,
    '- 源码版本：'+report.sourceVersion+'（commit '+report.gitCommit+'）',
    '- 构建命令：'+(report.command.length?report.command.join(' '):'unknown'),
    '- 变体：'+report.variant+'，退出码：'+(diag.exitCode===null?'unknown':diag.exitCode)
      +'，耗时：'+(report.durationMs===null?'unknown':report.durationMs+'ms'),
    '- 产物：'+(artifact.path||'unknown')+' SHA-256 '+(artifact.sha256||'unknown')
      +'（'+artifact.state+(artifact.missing.length?' 缺 '+artifact.missing.join(','):'')+'）',
    '- 设备：'+device.model+' / Android '+device.androidVersion+'（'+device.state+'）',
    '- 分层测试：'+layers.layers.map(function(l){return l.label+'='+l.state}).join('，'),
    '- 失败项：'+(diag.errors.length?diag.errors.map(function(e){
        return (e.file?e.file+':'+e.line+' ':'')+'['+e.category+'] '+e.message}).join('；'):'无结构化错误（原始日志保留）')
  ].join('\n');
  return report}
/* 闭环观察：接 closedloop 账本，记录构建/安装/启动诊断供交付报告 */
function v9018Observe(s,name,args,result,status){
  if(!s)return;
  var text=String(result==null?'':result);
  s.buildLoop=s.buildLoop||{attempts:[],diagnoses:[],artifacts:[],devices:[]};
  if(name==='pack_apk'||name==='validate_changes'||name==='test_script'){
    var exit=/退出码[:：]\s*(-?\d+)/.exec(text);
    var diag=v9018ParseBuildLog(text,exit?+exit[1]
      :status==='verified'?0:status==='failed'?1:null);
    diag.tool=name;diag.at=Date.now();diag.tier=status||'unverified';
    s.buildLoop.diagnoses.push(diag);
    if(s.buildLoop.diagnoses.length>20)s.buildLoop.diagnoses.shift();
    var path=(text.match(/产物路径: (.+)/)||[])[1];
    var sha=(text.match(/SHA-256: ([0-9a-f]{64})/)||[])[1];
    if(path)s.buildLoop.artifacts.push({path:path.trim(),sha256:sha||'',tier:status||'unverified'})}
  if(name==='install_apk'||name==='launch_app'){
    s.buildLoop.devices.push({tool:name,tier:status||'unverified',at:Date.now(),
      detail:text.slice(0,300)});
    if(s.buildLoop.devices.length>20)s.buildLoop.devices.shift()}}
function v9SeqAudit9018(){
  var fns=['v9018ProjectProfile','v9018BuildCommand','v9018CommandSpec',
    'v9018ParseBuildLog','v9018RepairDecision','v9018TestLayers',
    'v9018ArtifactCheck','v9018DeviceCheck','v9018BuildReport','v9018Observe'];
  return{version:V9018_VERSION,
    present:fns.filter(function(f){return typeof globalThis[f]==='function'}),
    missing:fns.filter(function(f){return typeof globalThis[f]!=='function'}),
    notTested:['真机安装启动','真实 Gradle 工程构建','设备崩溃日志']}}

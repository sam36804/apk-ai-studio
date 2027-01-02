/* 9.1.3 补充任务：目标 APK 安装后启动闪退诊断与修复闭环（JS 侧状态模型）。
 * 与 Java RuntimeVerify 同口径：安装成功!=启动成功!=功能正常；闪退 FAILED
 * 不得 partial 当成功；设备不可用 BLOCKED 不误报崩溃；S5.1-S5.7 分段。 */
var V913_VERSION='10.0.0';
var V913_STATES=['APK_BUILT','SIGNATURE_VERIFIED','INSTALLED','LAUNCH_PASSED',
  'RUNTIME_STABLE','SMOKE_TEST_PASSED','FAILED','BLOCKED','NOT_TESTED'];
var V913_S5=['S5.1 APK产物完整性','S5.2 签名验证','S5.3 安装验证','S5.4 启动验证',
  'S5.5 崩溃监控','S5.6 功能冒烟测试','S5.7 结果归档'];

/* 9.1.5 状态归一（与 Java RuntimeVerify.normalizeStatus 同表）：
 * 大小写/别名/旧值映射，未知/空保守 UNKNOWN，绝不映射成功。 */
function v913NormalizeStatus(raw){
  if(raw==null)return 'UNKNOWN';
  var v=String(raw).trim().toUpperCase().replace(/[- ]/g,'_');
  if(['PASS','PASSED','SUCCESS','SUCCEEDED','VERIFIED','OK'].indexOf(v)>=0)return 'PASS';
  if(['FAIL','FAILED','ERROR'].indexOf(v)>=0)return 'FAIL';
  if(v==='BLOCKED')return 'BLOCKED';
  if(['NOT_TESTED','UNVERIFIED','PENDING','RUNNING','PARTIAL'].indexOf(v)>=0)return 'NOT_TESTED';
  if(['NOT_APPLICABLE','NA','N/A','SKIPPED'].indexOf(v)>=0)return 'NOT_APPLICABLE';
  return 'UNKNOWN'}
/* 9.1.5 唯一最终验收入口（与 Java evaluateFinal 同口径）：
 * 空清单不 DONE；必需项须 PASS+证据引用；非必需 NA 须理由；
 * FAIL/BLOCKED/UNKNOWN 阻断。工具 verified 不在此提升为项目完成。 */
function v913EvaluateFinal(items){
  var blockers=[],anyFail=false,anyBlocked=false;
  if(!items||!items.length)return{doneAllowed:false,finalState:'NOT_TESTED',
    items:[],blockers:['验收项为空，不得默认全部通过']};
  var norm=items.map(function(it){return{name:String(it.name||''),
    required:!!it.required,status:v913NormalizeStatus(it.status),
    evidenceRef:String(it.evidenceRef||'').trim(),
    reason:String(it.reason||'').trim()}});
  norm.forEach(function(it){
    if(it.status==='FAIL'){anyFail=true;blockers.push(it.name+' FAIL')}
    else if(it.status==='BLOCKED'){anyBlocked=true;blockers.push(it.name+' BLOCKED')}
    else if(it.status==='UNKNOWN')blockers.push(it.name+' 状态未知（保守阻断）');
    else if(it.status==='NOT_APPLICABLE'){
      if(it.required)blockers.push(it.name+' 必需项不得 NOT_APPLICABLE');
      else if(!it.reason)blockers.push(it.name+' NOT_APPLICABLE 缺理由')}
    else if(it.status==='NOT_TESTED'){if(it.required)blockers.push(it.name+' 必需项未测试')}
    else if(it.status==='PASS'&&!it.evidenceRef)blockers.push(it.name+' PASS 缺证据引用')});
  var done=!blockers.length;
  return{doneAllowed:done,finalState:done?'DONE':anyFail?'FAILED':anyBlocked?'BLOCKED':'NOT_TESTED',
    items:norm,blockers:blockers}}
/* 输入同 Java RuntimeVerify.Input（布尔/true/false/null=未测） */
function v913Evaluate(inp){
  inp=inp||{};
  var steps=['NOT_TESTED','NOT_TESTED','NOT_TESTED','NOT_TESTED','NOT_TESTED','NOT_TESTED','NOT_TESTED'];
  var state='NOT_TESTED',errorCode='NONE',summary='';
  function finish(){
    if(inp.archived===true)steps[6]='PASS';else if(inp.archived===false)steps[6]='FAIL';
    var refs=inp.evidenceRefs||[];
    var items=V913_S5.map(function(name,i){
      if(i===5&&inp.smokeRequiredKnown===true&&!inp.smokeRequired
          &&steps[i]!=='PASS'&&steps[i]!=='FAIL')
        return{name:name,required:false,status:'NOT_APPLICABLE',
          evidenceRef:refs[i]||'',reason:'调用方声明未定义核心路径'};
      return{name:name,required:true,status:steps[i],evidenceRef:refs[i]||'',reason:''}});
    var known=inp.smokeRequiredKnown===true&&inp.smokeRequired!=null;
    var levelOk=known&&(inp.smokeRequired?state==='SMOKE_TEST_PASSED'
      :(state==='RUNTIME_STABLE'||state==='SMOKE_TEST_PASSED'));
    items.push({name:'最终状态层级',required:true,
      status:levelOk?'PASS':'NOT_TESTED',evidenceRef:levelOk?'state='+state:'',
      reason:known?'':'调用方未声明是否要求冒烟'});
    var fin=v913EvaluateFinal(items);
    return {steps:steps,state:state,errorCode:errorCode,
      doneAllowed:fin.doneAllowed,finalAcceptance:fin,summary:summary}}
  if(!inp.apkBuilt){steps[0]='FAIL';state='FAILED';errorCode='APK_INVALID';
    summary='APK 产物完整性未通过，后续未执行';return finish()}
  steps[0]='PASS';state='APK_BUILT';
  if(inp.signatureOk==null){summary='签名未验证，不得标记 DONE';return finish()}
  if(!inp.signatureOk){steps[1]='FAIL';state='FAILED';
    errorCode=inp.signatureConflict?'SIGNATURE_CONFLICT':'SIGNATURE_INVALID';
    summary='签名验证失败（与启动闪退分开报告）';return finish()}
  steps[1]='PASS';state='SIGNATURE_VERIFIED';
  if(inp.deviceAvailable===false){steps[2]='BLOCKED';steps[3]='BLOCKED';steps[4]='BLOCKED';
    state='BLOCKED';errorCode='DEVICE_UNAVAILABLE';
    summary='设备/测试环境不可用，安装与启动未确认（不是目标 APK 崩溃）';return finish()}
  if(inp.installOk==null){summary='安装未测试，不得标记 DONE';return finish()}
  if(!inp.installOk){steps[2]='FAIL';state='FAILED';
    errorCode=inp.signatureConflict?'SIGNATURE_CONFLICT':'INSTALL_FAILED';
    summary=inp.signatureConflict?'安装失败：签名冲突（单独报告，不归类启动闪退）'
      :'安装失败（与启动闪退分开报告）';return finish()}
  steps[2]='PASS';state='INSTALLED';
  if(inp.crashObserved){steps[3]='FAIL';steps[4]='FAIL';state='FAILED';
    errorCode='LAUNCH_CRASH';
    summary='安装成功但启动/运行观察到目标包崩溃（闪退），整体 FAILED，不得 partial/DONE';
    return finish()}
  if(inp.launchOk==null){summary='已安装，启动未测试；安装成功不等于启动成功';return finish()}
  if(!inp.launchOk){steps[3]='FAIL';state='FAILED';errorCode='LAUNCH_UNCONFIRMED';
    summary='启动未确认存活（无崩溃证据时不臆造闪退根因）';return finish()}
  steps[3]='PASS';state='LAUNCH_PASSED';
  if(inp.crashFree==null){steps[4]='NOT_TESTED';
    summary='启动通过，崩溃监控日志取不到/未测，稳定运行未确认';return finish()}
  if(!inp.crashFree){steps[4]='FAIL';state='FAILED';errorCode='RUNTIME_CRASH';
    summary='运行观察窗口内崩溃，整体 FAILED';return finish()}
  steps[4]='PASS';state='RUNTIME_STABLE';
  if(inp.smokeOk==null){steps[5]='NOT_TESTED';
    summary=(inp.smokeRequiredKnown===false||inp.smokeRequired==null)
      ?'启动/稳定通过，调用方未声明是否要求功能冒烟，冒烟未测试，不得标记 DONE'
      :inp.smokeRequired?'启动/稳定通过，核心功能冒烟未测试，不得标记 DONE'
      :'启动验证通过，功能未测试（调用方声明未定义核心路径）';return finish()}
  if(!inp.smokeOk){steps[5]='FAIL';state='FAILED';errorCode='SMOKE_FAILED';
    summary='功能冒烟失败，启动成功不等于功能正常';return finish()}
  steps[5]='PASS';state='SMOKE_TEST_PASSED';summary='S5.1-S5.6 通过';return finish()}

/* 从 install_apk/launch_app 工具文本识别闪退证据：旧版 partial 文本里
 * 含已证实崩溃段必须判 fail，未确认不误判，不得 partial 当成功。 */
function v913CrashInText(text){
  text=String(text||'');
  /* 只认已证实崩溃证据：未确认 partial 的设备启动结果 FAILED/UNCONFIRMED
   * 本身不是闪退证据，不得误判进修复轮。 */
  if(/errorCode=LAUNCH_CRASH/.test(text))return true;
  if(/崩溃分类:/.test(text))return true;
  return text.split('\n').some(function(l){
    return /FATAL EXCEPTION|Fatal signal|ANR in\s/.test(l)
      &&!/未见.*崩溃|无新崩溃段|崩溃段无|未确认/.test(l)})}

/* 修复账本决策（同 Java Ledger.decide）：同根因连败>=3 停、异常变化
 * 重新诊断、新崩溃回滚、超时检查点不自动成功。attempts:[{rootCauseKey,failed,timedOut}] */
function v913Decide(attempts,prevKey,curKey,newCrashIntroduced){
  attempts=attempts||[];
  if(newCrashIntroduced)return 'ROLLBACK';
  if(attempts.length&&attempts[attempts.length-1].timedOut)return 'CHECKPOINT';
  if(prevKey&&curKey&&prevKey!==curKey)return 'REDIAGNOSE';
  var key=curKey||(attempts.length?attempts[attempts.length-1].rootCauseKey:'');
  var n=0;
  for(var i=attempts.length-1;i>=0;i--){
    if(attempts[i].failed){
      if(attempts[i].rootCauseKey===key)n++;else break}
    else if(attempts[i].result==='PASS')break;
    /* NOT_TESTED/未确认不计数也不断连败 */}
  if(key&&n>=3)return 'STOP_DEEP_DIAGNOSIS';
  return 'CONTINUE'}

/* 从生产工具文本解析崩溃分类行（Java BridgeInstall 输出），无分类行返回 null */
function v913ParseCrashText(text){
  text=String(text||'');
  var m=text.match(/崩溃分类:\s*(\S+)\s+直接异常=(\S*)\s+最深根因候选=(\S*)\s+首个应用帧=(\S*)\s+进程=(\S*)\s+pid=(\S*)/);
  if(!m)return v913CrashInText(text)
    ?{found:true,category:'UNKNOWN',directException:'',deepestCause:'',firstAppFrame:'',process:'',evidenceMissing:false}
    :null;
  return {found:true,category:m[1],directException:m[2],deepestCause:m[3],
    firstAppFrame:m[4],process:m[5],evidenceMissing:false}}
function v913RootCauseKey(c){
  if(!c||!c.found)return 'UNKNOWN';
  var frame=String(c.firstAppFrame||'').replace(/\(.*$/,'');
  return c.category+'|'+(c.deepestCause||'')+'|'+frame}
function v913SmaliPath(frame){
  frame=String(frame||'').replace(/\(.*$/,'');
  var i=frame.lastIndexOf('.');if(i<=0)return '';
  var cls=frame.slice(0,i).split('$')[0];
  return 'smali/'+cls.replace(/\./g,'/')+'.smali'}
/* C 根因分析 JS 同口径：baseline.evidenceMissing 不得当基线未崩 */
function v913Analyze(crash,changedFiles,baseline,firstLogMissing){
  var r={directException:'',deepestCandidate:'',category:'UNKNOWN',mappedSmali:'',
    mappedToChanged:false,evidence:[],counter:[],confidence:'LOW',
    evidenceMissing:false,suggestedExperiment:''};
  if(!crash||crash.evidenceMissing||!crash.found){
    r.evidenceMissing=true;
    r.counter.push('首次崩溃日志缺失/无崩溃段，证据缺失，不得臆造根因');
    r.suggestedExperiment='原始 APK 与当前失败 APK 同设备同条件复现，先补原始日志归档';
    return r}
  r.directException=crash.directException||'';
  r.deepestCandidate=crash.deepestCause||'';
  r.category=crash.category||'UNKNOWN';
  r.evidenceMissing=!!firstLogMissing;
  r.mappedSmali=v913SmaliPath(crash.firstAppFrame);
  if(crash.firstAppFrame)r.evidence.push('首个应用栈帧 '+crash.firstAppFrame
    +(r.mappedSmali?'，映射 Smali 候选 '+r.mappedSmali:''));
  var changed=(changedFiles||[]).filter(function(f){return f&&String(f).trim()});
  if(changed.length&&r.mappedSmali){
    for(var i=0;i<changed.length;i++){
      var f=String(changed[i]).replace(/\\/g,'/');
      if(f.slice(-r.mappedSmali.length)===r.mappedSmali
          ||r.mappedSmali.slice(-f.length)===f){
        r.mappedToChanged=true;r.evidence.push('映射文件在本轮修改清单内: '+f);break}}
    if(!r.mappedToChanged)r.counter.push('首个应用帧映射文件不在本轮修改清单内，关联未证实');
  }else r.counter.push('无修改文件清单或栈帧无法映射，关联未证实');
  if(!baseline)r.counter.push('原始 APK 基线对照未做（同设备/同条件），不能确认崩溃由修改引入');
  else if(baseline.evidenceMissing)r.counter.push('原始 APK 基线日志为空/缺失（证据缺失），不能当作基线未崩，基线对照未成立');
  else if(!baseline.found)r.evidence.push('原始 APK 基线同条件未崩，修改版崩溃，支持修改引入（仍须最小补丁验证）');
  else if(baseline.category===crash.category&&baseline.deepestCause===crash.deepestCause)
    r.counter.push('原始 APK 基线同条件出现相同崩溃，崩溃可能与修改无关');
  else r.evidence.push('基线崩溃与修改版不同，异常已变化须重新诊断');
  if(firstLogMissing)r.counter.push('首次崩溃日志缺失，当前日志不能冒充首次故障证据');
  var score=0;
  if(r.deepestCandidate)score++;
  if(r.mappedToChanged)score++;
  if(baseline&&!baseline.evidenceMissing&&!baseline.found)score++;
  if(firstLogMissing)score--;
  r.confidence=score>=3?'HIGH':score>=2?'MEDIUM':'LOW';
  r.suggestedExperiment='围绕单一假设做最小补丁，修复前快照，重跑完整 S5.1-S5.7';
  return r}

function v913Report(inp){
  var r=v913Evaluate(inp),lines=['S5运行验收 state='+r.state+' errorCode='+r.errorCode
    +' doneAllowed='+r.doneAllowed];
  V913_S5.forEach(function(name,i){lines.push(name+': '+r.steps[i])});
  lines.push(r.summary);
  if(r.finalAcceptance){lines.push('finalAcceptance doneAllowed='+r.finalAcceptance.doneAllowed
    +' finalState='+r.finalAcceptance.finalState);
    r.finalAcceptance.items.forEach(function(it){lines.push('验收项 '+it.name
      +' required='+it.required+' status='+it.status
      +' evidenceRef='+(it.evidenceRef||'(缺失)')
      +(it.reason?' reason='+it.reason:''))});
    r.finalAcceptance.blockers.forEach(function(b){lines.push('阻断: '+b)})}
  return lines.join('\n')}

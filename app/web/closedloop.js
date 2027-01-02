/* v8.0.0 闭环证据账本。阶段状态只从工具实际返回推导，模型的文字不算证据。
 * 纯逻辑，状态可序列化，随检查点保存，重启后修复轮数和证据不丢。 */
var CL_APK_TOOLS={manifest_edit:1,dex_replace_string:1,arsc_replace_string:1,arsc_entry_edit:1,
  arsc_replace_any_length:1,smali_patch_method:1,merge_splits:1};
var CL_FILE_TOOLS={write_file:1,replace_text:1,apply_edits:1,copy_file:1,move_file:1,delete_file:1};
var CL_CHECKS={validate_changes:'validate',pack_apk:'build',install_apk:'install',launch_app:'launch',
  test_script:'test',crash_analyze:'crash',grab_logcat:'crash'};
var CL_CHECK_TEXT={validate:'静态校验',build:'打包',install:'安装',launch:'启动',test:'测试脚本',crash:'崩溃检查'};
var CL_INVENTORY={analyze:1,list_dir:1,read_file:1,search_workspace:1,manifest_info:1,dex_index:1,dex_search:1,
  apk_deep_analysis:1,unified_search:1,arsc_strings:1,method_detail:1,jadx_decompile:1,dexkit_query:1,smali_export:1};

function clNew(goal,constraints){
  return {v:1,goal:String(goal),startedAt:Date.now(),constraints:constraints||{},seq:0,mods:[],checks:[],
    reads:0,firstWriteSeq:0,readSeq:0,planSteps:0,asks:[],failSince:0,noProgress:0,roundOpen:false,
    rounds:[],refused:[],log:[],artifacts:[],models:[],use:{},modelFails:[],recoveries:[],nudges:0,
    v913:{attempts:[],lastKey:'',decision:'',stop:false,rollbackPending:false,modsAtLastCrash:0,rootCause:null}}}
function clCap(list,x,n){list.push(x);if(list.length>n)list.shift()}
/* 分类一律用工作区内的相对路径，工作区自身的目录名不参与判断 */
function clRel(p,ws){
  p=String(p||'');var root=String(ws||'').replace(/\/+$/,'');
  return root&&p.indexOf(root+'/')===0?p.slice(root.length+1):p}
/* smali 里的 ABTest 类、test 包名是应用代码，不算测试 */
function clIsTestPath(p){
  return /^(tests?|androidTest|__tests__)\/|(^|\/)src\/(test|androidTest)\/|(Test|Tests|_test|\.test|\.spec)\.(java|kt|js|ts|py|sh)$/.test(String(p||''))}
function clApkPath(p){
  p=String(p||'');
  if(/(^|\/)(\.ai|out|tests|\.snapshots|\.sandbox)\//.test(p))return false;
  return /\.(dex|smali|arsc|so)$|(^|\/)AndroidManifest\.xml$|(^|\/)(res|assets|lib|kotlin|META-INF|smali[^\/]*)\//.test(p)}

/* 一次工具调用改了哪些东西：[{target,apk,diff}]；没改返回空 */
function clChanges(name,args,text,ws){
  function inApk(p){return clApkPath(clRel(p,ws))}
  function cut(s){s=String(s==null?'':s).replace(/\s+/g,' ');return s.length>160?s.slice(0,160)+'…':s}
  function one(target,apk,diff){return {target:String(target||''),apk:apk,diff:diff}}
  if(name==='smali_editor'&&args.action!=='patch')return [];
  if(name==='manifest_edit')return [one('AndroidManifest.xml',true,cut(JSON.stringify(args)))];
  if(name==='smali_patch_method'||name==='smali_editor')
    return [one(args.className+'.'+(args.methodName||''),true,'替换为 '+cut(args.smali||args.text))];
  if(CL_APK_TOOLS[name])return [one(name==='dex_replace_string'?'classes*.dex':name==='merge_splits'?'合并分包':'resources.arsc',true,cut((args.old!==undefined?args.old+' → '+args['new']:JSON.stringify(args))))];
  if(name==='apply_edits')return (args.edits||[]).map(function(e){
    return one(e.path,inApk(e.path),e.action==='delete'?'删除':e.action==='replace'?
      cut(e.expected_old)+' → '+cut(e.text):'整文件写入 '+String(e.text||'').length+' 字')});
  if(name==='write_file')return [one(args.path,inApk(args.path),'整文件写入 '+String(args.content||'').length+' 字')];
  if(name==='replace_text')return [one(args.path,inApk(args.path),cut(args.expected_old)+' → '+cut(args.replacement))];
  if(name==='delete_file')return [one(args.path,inApk(args.path),'删除')];
  if(name==='copy_file'||name==='move_file')
    return [one(args.to,inApk(args.to)||(name==='move_file'&&inApk(args.from)),
      (name==='copy_file'?'复制自 ':'移动自 ')+args.from)];
  if(name==='run_command'){
    var m=String(text).match(/\[sandbox\] 已提交[^\n]*diff 新增 (\d+) 修改 (\d+) 删除 (\d+)/);
    var n=m?+m[1]+ +m[2]+ +m[3]:0;
    var apk=/\.(dex|smali|arsc)\b|AndroidManifest|\b(res|assets|lib)\//.test(String(args.cmd));
    if(n)return [one('命令改动 '+n+' 个文件',apk,cut(args.cmd))];
    /* 直跑命令没有隔离副本可对比，按命令本身判断 */
    var writes=/(^|[^0-9&>])>>?\s*(?!\/dev\/null|&)\S|\b(sed\s+-i|rm|mv|cp|tee|dd|truncate|unzip|patch)\b/;
    return args.sandbox===false&&writes.test(String(args.cmd))&&!/^(用户拒绝|ERROR)/.test(text)
      ?[one('直跑命令（改动未经核对）',apk,cut(args.cmd))]:[]}
  return []}

/* ---- 修改闸门 ---- */
var CL_ASSERT=/\b(assert\w*|expect|check|verify|require)\s*[.(]/g,
  CL_SKIP=/@(Ignore|Disabled)\b|\b(it|test|describe)\.(skip|only)\b|\bx(it|describe)\(|assumeTrue\(\s*false/;
function clCount(t){return (String(t||'').match(CL_ASSERT)||[]).length}
/* 整文件写入的测试路径，需要先读原内容才能判断是否削弱 */
function clTestWrites(name,args,ws){
  var list=name==='write_file'?[args.path]:name==='apply_edits'
    ?(args.edits||[]).filter(function(e){return e.action==='write'}).map(function(e){return e.path}):[];
  return list.filter(function(p){return clIsTestPath(clRel(p,ws))})}
/* 返回削弱测试的原因，没有削弱返回空。olds 为整文件写入前的内容，null 表示原来没有 */
function clWeakens(name,args,olds,ws){
  function test(p){return clIsTestPath(clRel(p,ws))}
  function edit(path,action,oldText,newText){
    if(!test(path))return '';
    if(action==='delete')return '删除测试文件 '+path;
    if(CL_SKIP.test(newText)&&!CL_SKIP.test(oldText))return '在 '+path+' 里跳过测试';
    if(action==='replace'&&clCount(newText)<clCount(oldText))return '减少 '+path+' 里的断言';
    if(action==='write'){
      var old=olds&&olds[path];
      if(old===null)return '';
      if(old===undefined)return '整文件覆盖测试文件 '+path;
      if(CL_SKIP.test(newText)&&!CL_SKIP.test(old))return '在 '+path+' 里跳过测试';
      return clCount(newText)<clCount(old)?'减少 '+path+' 里的断言':''}
    return ''}
  if(name==='delete_file')return edit(args.path,'delete','','');
  if(name==='move_file'&&!test(args.to))return edit(args.from,'delete','','');
  if(name==='write_file')return edit(args.path,'write','',args.content);
  if(name==='replace_text')return edit(args.path,'replace',args.expected_old,args.replacement);
  if(name==='apply_edits')return (args.edits||[]).map(function(e){
    return edit(e.path,e.action,e.expected_old,e.text)}).filter(Boolean)[0]||'';
  if(name==='run_command'&&/\b(rm|mv|truncate)\b[^|;&]*(\s|\.\/|src\/)(tests?|androidTest)\//
    .test(String(args.cmd).split(String(ws||'').replace(/\/+$/,'')+'/').join(' ')))return '用命令删除或移走测试';
  return ''}
/* 自动修复是否已经用尽；没有待修的错误返回空 */
function clExhausted(s,limits,now){
  if(!s.failSince)return '';
  var used=s.rounds.length-(s.roundBase||0);
  if(!s.roundOpen&&used>=limits.rounds)return '已用完 '+limits.rounds+' 轮自动修复';
  if(s.noProgress>=2)return '连续 '+s.noProgress+' 轮修复后错误没有变化';
  if((now||Date.now())-s.failSince>limits.minutes*60000)return '自动修复总耗时超过 '+limits.minutes+' 分钟';
  return ''}
function clOutside(p,ws){
  var root=String(ws||'').replace(/\/+$/,'');
  return !root||String(p||'').indexOf(root+'/')!==0}
/* 删除类命令里指向工作区外（或工作区本身）的绝对路径 */
function clDeletesOutside(cmd,ws){
  if(!/\b(rm|rmdir|shred|truncate)\b|\s-delete\b/.test(String(cmd)))return '';
  var root=String(ws||'').replace(/\/+$/,'');
  if(/(^|[\s"'\/=])\.\.($|[\s"'\/])/.test(cmd))return '含 .. 的路径';
  return (String(cmd).match(/(^|[\s"'=])\/[^\s"';|&)]*/g)||[]).map(function(x){return x.replace(/^[\s"'=]/,'')})
    .filter(function(p){return p!=='/dev/null'&&p.indexOf('/data/local/tmp/')!==0&&
      (clOutside(p,root)||p.replace(/\/+$/,'')===root)})[0]||''}
/* 执行写操作前调用。返回 {block} 拒绝，{confirm} 须用户同意，{} 放行 */
function clGate(s,name,args,ws,limits,isWrite,olds){
  if(!isWrite)return {};
  /* 9.1.4 D 生产强制：同根因连败>=3 停、新崩溃回滚未完成前禁止继续改 */
  if(s.v913&&s.v913.stop&&!CL_CHECKS[name]&&name!=='task_step'&&name!=='task_plan'&&name!=='ask_user'&&name!=='force_stop'){
    clCap(s.refused,{at:Date.now(),tool:name,why:'v913同根因连败停止'},20);
    return {block:'同根因修复连败已达3次，系统强制停止继续修改（STOP_DEEP_DIAGNOSIS），本条未执行。先深度诊断/向用户说明，不得换说法重试'}}
  if(s.v913&&s.v913.rollbackPending&&!CL_CHECKS[name]&&name!=='task_step'&&name!=='task_plan'&&name!=='ask_user'&&name!=='force_stop'){
    clCap(s.refused,{at:Date.now(),tool:name,why:'v913新崩溃回滚未完成'},20);
    return {block:'修复引入新崩溃，系统强制回滚未完成（ROLLBACK），本条未执行。回滚完成并复核前不得继续修改'}}
  var why=clExhausted(s,limits);
  if(why&&!CL_CHECKS[name]&&name!=='task_step'&&name!=='task_plan'&&name!=='ask_user'&&name!=='force_stop'){
    clCap(s.refused,{at:Date.now(),tool:name,why:why},20);
    return {block:why+'，本条未执行。停止修改，向用户说明未解决的错误、已改内容和回滚方式'}}
  /* 9.0.18 自动修复不得直接改签名/凭据文件，停下人工确认 */
  if(s.failSince&&typeof v9018SensitivePath==='function'){
    var tgts=clChanges(name,args,'',ws).map(function(c){return c.target})
      .filter(function(x){return v9018SensitivePath(x)});
    if(tgts.length){clCap(s.refused,{at:Date.now(),tool:name,why:'敏感文件 '+tgts.join('、')},20);
      return {block:'自动修复不得直接修改签名/凭据文件 '+tgts.join('、')+'，本条未执行。停止并请求人工确认'}}}
  var weak=clWeakens(name,args,olds,ws);
  if(weak){
    clCap(s.refused,{at:Date.now(),tool:name,why:weak},20);
    if(s.failSince)return {block:'修复失败期间不允许'+weak+'（不得靠削弱测试制造通过），本条未执行'};
    return {confirm:'AI 要'+weak+'。'}}
  var victim=name==='delete_file'?args.path:name==='move_file'?args.from:'';
  if(victim){
    if(ws&&String(victim).replace(/\/+$/,'')===String(ws).replace(/\/+$/,''))
      return {block:'不允许删除或移走整个工作区'};
    if(clOutside(victim,ws))return {confirm:'AI 要删除或移走工作区外的 '+victim+'，任务快照无法恢复它。'}}
  var path=name==='run_command'?clDeletesOutside(args.cmd,ws):'';
  if(path)return {confirm:'AI 要执行的命令会删除 '+path+'（工作区外或整个工作区），任务快照无法恢复它：'+args.cmd}
  return {}}

/* ---- 记录工具结果 ---- */
/* 'pass' | 'fail' | ''（结果不能当证据） */
function clVerdict(name,text,status){
  /* 被拦截或前置条件不满足的调用没有执行，不能算作失败 */
  if(/^用户拒绝|打包已取消|^ERROR:[^\n]*(已取消|已拦截|未执行|未选择)/.test(text))return '';
  var bad=status==='failed'||text.indexOf('ERROR')===0||/\[状态: failed/.test(text);
  /* 9.0.14: pass 只认 verified 档位；partial/unverified 不算通过（返回 '' 非证据） */
  var verified=status==='verified'||/\[状态: verified/.test(text);
  if(name==='pack_apk')return bad?'fail':verified&&/产物路径: /.test(text)?'pass':'';
  if(name==='install_apk'||name==='launch_app'){
    /* 9.1.3: 闪退证据（崩溃段/启动 FAILED）必须 fail，旧 partial 文本也不当成功 */
    if(typeof v913CrashInText==='function'&&v913CrashInText(text))return 'fail';
    /* 9.1.5: install 工具 verified 只是步骤成功，最终验收 doneAllowed=true
     * 才计闭环 pass；doneAllowed=false/缺失一律非证据，不提升项目完成。
     * launch_app 只验启动步骤本身，verified 可计 launch pass。 */
    if(name==='install_apk')
      return bad?'fail':(verified&&/doneAllowed=true/.test(text))?'pass':'';
    return bad?'fail':verified?'pass':''}
  if(name==='validate_changes'||name==='test_script')
    return bad?'fail':verified?'pass':'';
  if(name==='crash_analyze'){var m=text.match(/与目标包相关 (\d+) 条/);
    return m?(+m[1]?'fail':verified?'pass':''):''}
  if(name==='grab_logcat'){
    if(text.indexOf('【最近崩溃段')>=0)return 'fail';
    if(text.indexOf('ERROR')===0||text.indexOf('当前包名未知')>=0)return '';
    return verified?'pass':''}
  return ''}
/* 错误指纹：去掉哈希、时间戳、大小和耗时后的报错行，用来判断修复有没有进展。行号保留 */
function clSignature(text){
  var all=String(text).split('\n').filter(function(l){return l.trim()});
  var lines=all.filter(function(l){return /失败|错误|ERROR|Exception|✗|FAIL|FATAL|错误类别/.test(l)&&!/构建日志/.test(l)});
  return (lines.length?lines:all).slice(0,6).join(' ').replace(/\b[0-9a-f]{8,}\b/gi,'#')
    .replace(/\d{5,}|\d+(?=\s*(ms|秒|字节|MB|KB))|\d{2}:\d{2}(:\d{2})?/g,'#').replace(/\s+/g,' ').slice(0,400)}
function clDetail(text){
  var l=String(text).split('\n').filter(function(x){return /失败|错误|ERROR|Exception|✗|FAIL|产物路径|SHA-256|状态|崩溃/.test(x)});
  return (l.length?l.slice(0,3).join(' ⏎ '):String(text).split('\n')[0]).slice(0,300)}
/* 每类检查取最后一次结果，仍失败的就是未解决错误。
 * 修改之前的校验、启动、测试、崩溃结果是要分析的现象，不算本任务的失败 */
var CL_DIAGNOSTIC={validate:1,launch:1,test:1,crash:1};
function clOpenFailures(s){
  var last={};s.checks.forEach(function(c){
    if(!CL_DIAGNOSTIC[c.kind]||s.firstWriteSeq&&c.seq>s.firstWriteSeq)last[c.kind]=c});
  return Object.keys(last).map(function(k){return last[k]}).filter(function(c){return !c.ok})}

function clObserve(s,name,args,result,status){
  var text=String(result==null?'':result),
    refused=status==='failed'||/^(用户拒绝|ERROR|\[状态: failed)|没有写入$/.test(text);
  s.seq++;
  var tierMark=status==='verified'?' ✓ ':status==='partial'?' ◐ ':
    status==='unverified'?' ? ':' ✗ ';
  clCap(s.log,name+tierMark+clDetail(text).slice(0,120),200);
  var path=name==='pack_apk'&&text.match(/产物路径: (.+)/),sha=path&&text.match(/SHA-256: ([0-9a-f]{64})/);
  if(path&&['verified','partial','unverified'].indexOf(status)>=0)clCap(s.artifacts,{path:path[1].trim(),sha:sha?sha[1]:'',tier:status||'unverified'},20);
  if(CL_INVENTORY[name]&&!refused){s.reads++;if(!s.readSeq)s.readSeq=s.seq}
  if(name==='task_plan'&&/^结构化计划已保存/.test(text))s.planSteps=(args.steps||[]).length;
  if(name==='ask_user'&&!refused)clCap(s.asks,{q:String(args.question||'').slice(0,200),a:text.slice(0,200)},10);
  var changes=refused&&name!=='run_command'?[]:clChanges(name,args,text,s.constraints.ws);
  if(changes.length){
    if(!s.firstWriteSeq)s.firstWriteSeq=s.seq;
    var open=clOpenFailures(s);
    if(open.length&&!s.roundOpen){
      var f=open[open.length-1];
      s.roundOpen=true;
      clCap(s.rounds,{n:s.rounds.length+1,kind:f.kind,sig:f.sig,target:CL_CHECK_TEXT[f.kind]+'：'+f.detail,
        diffs:[],outcome:'进行中',startedAt:Date.now()},40)}
    changes.forEach(function(c){
      clCap(s.mods,{seq:s.seq,tool:name,target:c.target,apk:c.apk,diff:c.diff,tier:status||'unverified'},200);
      if(s.roundOpen)clCap(s.rounds[s.rounds.length-1].diffs,c.target+'：'+c.diff,20)})}
  if(typeof v9018Observe==='function')v9018Observe(s,name,args,text,status);
  /* 9.1.4 C/D 生产接线：崩溃分类->根因分析->账本决策->强制停/回滚标记。
   * 基线日志本路径未采集，baseline=null 明示未做对照，不臆造未崩。 */
  if((name==='install_apk'||name==='launch_app')&&typeof v913ParseCrashText==='function'){
    s.v913=s.v913||{attempts:[],lastKey:'',decision:'',stop:false,rollbackPending:false,modsAtLastCrash:0,rootCause:null};
    var crash=v913ParseCrashText(text);
    if(crash&&crash.found){
      var key=v913RootCauseKey(crash);
      var prevKey=s.v913.lastKey;
      var newCrash=!!(prevKey&&key!==prevKey&&s.mods.length>s.v913.modsAtLastCrash);
      s.v913.rootCause=v913Analyze(crash,s.mods.map(function(m){return m.target}),null,false);
      s.v913.attempts.push({rootCauseKey:key,failed:true,result:'FAIL',at:Date.now(),
        category:crash.category,confidence:s.v913.rootCause.confidence});
      if(s.v913.attempts.length>40)s.v913.attempts.shift();
      s.v913.decision=v913Decide(s.v913.attempts,prevKey,key,newCrash);
      if(s.v913.decision==='STOP_DEEP_DIAGNOSIS')s.v913.stop=true;
      if(s.v913.decision==='ROLLBACK')s.v913.rollbackPending=true;
      s.v913.lastKey=key;s.v913.modsAtLastCrash=s.mods.length;
      clCap(s.log,'v913根因 '+crash.category+' 置信'+s.v913.rootCause.confidence
        +' 决策'+s.v913.decision,200);
    }else if(status==='verified'&&(name==='launch_app'||/doneAllowed=true/.test(text))){
      s.v913.attempts.push({rootCauseKey:s.v913.lastKey||'',failed:false,result:'PASS',at:Date.now()});
      s.v913.stop=false;s.v913.decision='CONTINUE';
    }
  }
  if(name==='install_apk'){
    var _dm=text.match(/doneAllowed=(true|false)/),_om=text.match(/operationId=(\S+)/),
        _am=text.match(/S5\.7结果归档: (\S+) sha256=([0-9a-f]{64})/);
    s.finalAcceptance={doneAllowed:_dm?_dm[1]==='true':null,
      operationId:_om?_om[1]:'',archiveRef:_am?_am[1]:'',
      archiveSha256:_am?_am[2]:'',at:Date.now(),
      blockers:(text.match(/^阻断: .*$/gm)||[]).map(function(x){return x.slice(4)})};
  }
  var kind=CL_CHECKS[name],v=kind?clVerdict(name,text,status):'';
  if(!v)return;
  var check={seq:s.seq,kind:kind,tool:name,ok:v==='pass',at:Date.now(),
    detail:clDetail(text),sig:v==='fail'?clSignature(text):''};
  clCap(s.checks,check,100);
  var r=s.roundOpen?s.rounds[s.rounds.length-1]:null;
  if(r){
    if(check.ok&&kind===r.kind){r.outcome='已解决';s.roundOpen=false;s.noProgress=0}
    else if(!check.ok){
      var same=kind===r.kind&&check.sig===r.sig;
      r.outcome=same?'无进展':'出现新错误';s.roundOpen=false;s.noProgress=same?s.noProgress+1:0}}
  if(!clOpenFailures(s).length){s.failSince=0;s.noProgress=0;s.roundBase=s.rounds.length}
  else if(!s.failSince)s.failSince=check.at}

/* ---- 模型记录与恢复 ---- */
function clModelRecord(s,rec){
  if(!rec.finishedAt)return;
  var u=s.use[rec.model]||(s.use[rec.model]={requests:0,ok:0,ms:0});
  u.requests++;u.ms+=rec.ms||0;
  if(rec.status==='SUCCEEDED')u.ok++;
  else clCap(s.modelFails,{at:rec.finishedAt,model:rec.model,what:rec.status+(rec.category?' '+rec.category:'')},30)}
/* 进程中断前完成、还没进账本的调用：有完整结果的检查照常记录，已生效或结果不明的修改补记为改动 */
function clRecovered(s,x){
  if(CL_CHECKS[x.name]){
    if(x.result)clObserve(s,x.name,{},x.result,x.status);
    return}
  if(!(CL_FILE_TOOLS[x.name]||CL_APK_TOOLS[x.name]||/^(smali_patch_method|smali_editor|manifest_edit|run_command)$/.test(x.name)||!x.known))return;
  s.seq++;if(!s.firstWriteSeq)s.firstWriteSeq=s.seq;
  clCap(s.mods,{seq:s.seq,tool:x.name,target:x.target||x.name,
    apk:!!CL_APK_TOOLS[x.name]||clApkPath(clRel(x.target,s.constraints.ws)),diff:x.note},200)}
/* 用户主动继续一个已用尽修复额度的任务，视为重新授权一批 */
function clRenew(s,limits){
  if(!clExhausted(s,limits))return;
  s.roundBase=s.rounds.length;s.noProgress=0;s.roundOpen=false;s.failSince=Date.now()}

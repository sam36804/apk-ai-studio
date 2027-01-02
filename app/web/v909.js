/* 9.0.9 全面修复与加固：统一调度接线、文件事务 fail-closed、回滚校验、
 * 分层证据、编译闭环状态机、幂等恢复。覆盖 v903/v906/v907 的宽松实现，
 * 接口保持兼容；不删除旧功能。 */
var V909_VERSION='10.0.0';

/* ---- P0-1/P0-2 模型调度：分类 + 统一入口 ---- */
function v9SeqClassifyError(cat,status,partialOut){
  cat=String(cat||'');status=+status||0;
  if(cat==='USER_CANCELLED')return{switchable:false,retryable:false,reason:'用户取消，不切换不重试'};
  if(partialOut)return{switchable:false,retryable:false,partial:true,reason:'流式已输出部分内容，不切模型从头输出，标记部分输出'};
  if([400,401,403,422].indexOf(status)>=0||/^(HTTP_400|HTTP_401|HTTP_403|HTTP_422|MODEL_ERROR|INVALID_REQUEST)$/.test(cat))
    return{switchable:false,retryable:false,reason:'参数/权限/模型不支持类错误，切换无意义'};
  if(status===404||cat==='HTTP_404')return{switchable:true,retryable:false,reason:'模型不存在/通道无此模型，可切备用模型'};
  if(status===429||cat==='HTTP_429'||cat==='RATE_LIMIT')return{switchable:true,retryable:true,reason:'限流，可切备用通道/模型'};
  if(status>=500||/^(HTTP_5XX|CF_52X|PROVIDER_TIMEOUT|FIRST_BYTE_TIMEOUT|STREAM_IDLE|NETWORK|CONNECT|UNKNOWN|STREAM_INCOMPLETE|INVALID_RESPONSE|REQUEST_DEADLINE)/.test(cat))
    return{switchable:true,retryable:true,reason:'通道/服务端临时错误，可按预算切换'};
  return{switchable:false,retryable:false,reason:'未知类别默认不盲目切换: '+cat}}
/* 统一调度入口：clStart 与 request.js 故障切换共用。
 * 固定模型（未开 byTask）尊重用户指定；byTask 才用 v9SeqPickModel 评分选型；
 * 当前模型确认缺必需能力时走 aiSelectModel 的能力兜底。返回 {cfg,reason,score?} */
function v9SeqDispatch(cfg,goal,need){
  need=need||['tools'];
  var mc=(typeof aiModelCfg==='function')?aiModelCfg():{auto:true,byTask:false};
  if(mc.byTask&&typeof v9SeqPickModel==='function'&&!(typeof aiTaskKind==='function'&&aiTaskKind(goal)==='simple')){
    var pick=v9SeqPickModel(cfg,goal,null);
    if(pick&&pick.model&&pick.model!==cfg.model){
      var cand={baseUrl:cfg.baseUrl,model:pick.model,key:cfg.key};
      var capable=need.every(function(n){return typeof aiModelCan!=='function'||aiModelCan(cand,n)!==false});
      if(capable)return{cfg:cand,reason:'自动调度: '+pick.reason,score:pick.score,auto:true}}
    if(pick&&pick.model===cfg.model)return{cfg:cfg,reason:'自动调度: '+pick.reason,score:pick.score,auto:true}}
  if(typeof aiSelectModel==='function'){var sel=aiSelectModel(cfg,goal,need);
    return{cfg:sel.cfg,reason:sel.reason,warn:sel.warn,auto:!!mc.byTask}}
  return{cfg:cfg,reason:'用户指定的当前模型',auto:false}}
function v9SeqDispatchLog(run,sel){
  var t=run&&run.v9taskId&&v9SeqGet(run.v9taskId);if(!t||!sel)return;
  t.dispatch=t.dispatch||[];t.dispatch.push({model:sel.cfg&&sel.cfg.model,reason:String(sel.reason||''),
    score:sel.score==null?null:sel.score,auto:!!sel.auto,at:Date.now()});
  v9SeqPut(t)}
/* 9.0.10 P1-2：所有模型请求统一入口。agent 主循环/角色模型/聊天重试都走这里，
 * 不再直调 aiRequest 绕过调度；调度结果写 dispatch 日志。 */
function v9SeqAiRequest(o){
  var sel=v9SeqDispatch(o.cfg,o._v9goal||'',o._v9need||[]);
  if(o._v9run)v9SeqDispatchLog(o._v9run,sel);
  var o2={};for(var k in o)if(k.indexOf('_v9')!==0)o2[k]=o[k];o2.cfg=sel.cfg;
  return aiRequest(o2)}

/* ---- P0-3 文件事务：备份失败禁止写入（覆盖 v903 宽松版） ---- */
var V909_DESTRUCTIVE={write_file:1,replace_text:1,delete_file:1,move_file:1,copy_file:1,apply_edits:1};
/* 9.0.12 事务名单 A：改包工具不走文本备份（二进制必假），靠任务快照回滚；
 * 无快照 fail-closed，成功登记 evidence，回滚先整快照。 */
var V909_APK_DESTRUCTIVE={manifest_edit:'AndroidManifest.xml',dex_replace_string:'classes*.dex（Java 命中）',
 arsc_replace_string:'resources.arsc',arsc_entry_edit:'resources.arsc',arsc_replace_any_length:'resources.arsc',
 smali_patch_method:null,merge_splits:'工作区整区',replace_icon:'res 图标（Java 命中）'};
function v9SeqApkTarget(n){var a=n.args||{};
 if(n.name==='smali_editor')return a.action==='patch'?(a.dexName||'classes*.dex（Java 命中）'):null;
 if(n.name==='smali_patch_method')return a.dexName||'classes*.dex（Java 命中）';
 return V909_APK_DESTRUCTIVE[n.name]||null}
/* v9.0.12 写入口登记表（入口矩阵 docs/v9.0.12-入口矩阵.md 同步）：
 * 文本/改包走上面两名单；其余写工具靠 Java mutationGuard/Strict/
 * 覆盖前备份兜底，登记在此防漏审。 */
var V9012_WRITE_TOOLS={write_file:'text',replace_text:'text',delete_file:'text',
 move_file:'text',copy_file:'text',apply_edits:'text',manifest_edit:'apk',
 dex_replace_string:'apk',arsc_replace_string:'apk',arsc_entry_edit:'apk',
 arsc_replace_any_length:'apk',smali_patch_method:'apk',smali_editor:'apk',
 merge_splits:'apk',run_command:'shell',pack_apk:'out',install_apk:'device',
 launch_app:'device',force_stop:'device',screenshot:'out',test_script:'device',
 ai_memory_rebuild:'workspace',lsposed_plugin_save:'config',
 recorder_import:'config',plugin_template:'config',heavy_isolation:'exec',
 todo_write:'internal',task_plan:'internal',task_step:'internal',
 task_state:'internal',project_memory_write:'internal'};
/* MCP 远程无真人确认：需确认/观察模式写工具远程直接拒绝未执行。 */
function v9SeqRemoteGate(name,args){
 var g=v9SeqToolGate(null,name,args||{});
 if(g.needConfirm)return 'ERROR: '+g.reason+'，远程调用无真人确认已拒绝未执行';
 if(!g.allow)return 'ERROR: '+g.reason+'，远程调用已拒绝未执行';
 return ''}
function v9SeqTxPaths(n){
  var a=n.args||{},out=[];
  if(n.name==='apply_edits')(a.edits||[]).forEach(function(e){if(e&&e.path)out.push(e.path)});
  else{if(a.from)out.push(a.from);if(a.path)out.push(a.path);if((n.name==='move_file'||n.name==='copy_file')&&a.to)out.push(a.to)}
  return out.filter(function(p,i){return out.indexOf(p)===i})}
function v9SeqNotExist(s){return /不存在|ENOENT|No such file|not found/i.test(String(s||''))}
/* 9.0.10 P1-5：备份落盘 localStorage，进程被杀后可恢复回滚。落盘失败 fail-closed。 */
var V9_BACKUP_KEY='apkstudio_v9_backups';
function v9SeqBackupLoad(){try{var v=JSON.parse(localStorage.getItem(V9_BACKUP_KEY)||'[]');return Array.isArray(v)?v:[]}catch(e){return[]}}
function v9SeqBackupPersist(run){
  var mine=(run&&run.v9backups)||[];
  var others=v9SeqBackupLoad().filter(function(b){return !(run&&run.v9taskId&&b.taskId===run.v9taskId)});
  var all=others.concat(mine).slice(-200);
  localStorage.setItem(V9_BACKUP_KEY,JSON.stringify(all));
  var back=v9SeqBackupLoad();
  if(mine.length){var tid=run&&run.v9taskId||'';
    if(back.filter(function(b){return (b.taskId||'')===tid}).length<mine.length)
      throw new Error('备份落盘核验失败（存储配额/截断）')}}
function v9SeqToolPre(run,n){
  var gate=v9SeqToolGate(run,n.name,n.args);
  if(!gate.allow&&!gate.needConfirm)return Promise.resolve('ERROR: '+gate.reason);
  if(gate.needConfirm&&typeof confirm==='function'&&!confirm(gate.reason+'\n确定执行 '+n.name+'？'))
    return Promise.resolve('用户拒绝（'+gate.reason+'未执行）');
  var apkTarget=v9SeqApkTarget(n);
  if(apkTarget){var curWs=(typeof wsPath!=='undefined')?wsPath:'';
    if(!run.snapId||!run.snapWs||(curWs&&run.snapWs!==curWs))
      return Promise.resolve('ERROR: 无任务快照，改包不可回滚，禁止执行 '+n.name+'（先在工作区内以 agent 任务运行）');
    run.v9apkTx=run.v9apkTx||[];run.v9apkTx.push({tool:n.name,target:apkTarget,snapshotId:run.snapId,snapWs:run.snapWs,at:Date.now(),state:'pending'});
    return Promise.resolve(null)}
  if(!V909_DESTRUCTIVE[n.name])return Promise.resolve(null);
  if(typeof bridgeCall!=='function')return Promise.resolve('ERROR: 无文件桥，备份无法完成，禁止破坏性操作 '+n.name);
  var paths=v9SeqTxPaths(n);
  if(!paths.length)return Promise.resolve('ERROR: 破坏性操作缺目标路径，禁止执行 '+n.name);
  for(var i=0;i<paths.length;i++)
    if(/(^|\/)\.\.(\/|$)/.test(String(paths[i]).replace(/\\/g,'/')))
      return Promise.resolve('ERROR: 路径含 .. 穿越段，禁止执行: '+paths[i]);
  run.v9backups=run.v9backups||[];run.v9locks=run.v9locks||{};
  var txId='tx'+Date.now().toString(36)+Math.floor(Math.random()*1e6).toString(36);
  var chain=Promise.resolve(),made=[];
  paths.forEach(function(path){
    chain=chain.then(function(){
      if(run.v9locks[path])throw new Error('同路径并发修改冲突: '+path);
      run.v9locks[path]=txId;
      return bridgeCall('readFile',[path],run).then(function(old){
        old=String(old==null?'':old);
        var isErr=old.indexOf('ERROR')===0;
        if(isErr&&!v9SeqNotExist(old))throw new Error('备份失败（原文件读取失败）禁止写入 '+path+': '+old.slice(0,160));
        var exists=!isErr;
        if(!exists&&(n.name==='delete_file'||n.name==='replace_text'))
          throw new Error('目标不存在，禁止 '+n.name+': '+path);
        if(exists&&typeof bridgeTextTruncated==='function'&&bridgeTextTruncated(old))
          throw new Error('备份不完整（旧内容被桥截断）禁止写入 '+path);
        var rec={txId:txId,taskId:run.v9taskId||'',path:path,exists:exists,
          content:exists?old:null,size:exists?old.length:0,hash:v9SeqHash(exists?old:''),
          tool:n.name,at:Date.now(),state:'backed_up',postHash:null};
        if(v9SeqHash(rec.content||'')!==rec.hash)throw new Error('备份哈希自校验失败，禁止写入 '+path);
        made.push(rec);run.v9backups.push(rec);v9SeqBackupPersist(run);
        var t=run.v9taskId&&v9SeqGet(run.v9taskId);
        if(t){t.evidence=t.evidence||[];t.evidence.push({kind:'modified',layer:'result',
          summary:'修改前备份 '+path,hash:rec.hash,size:rec.size,txId:txId,at:Date.now()});v9SeqPut(t)}
      },function(e){throw new Error('备份失败禁止写入 '+path+': '+String(e&&e.message||e))});
    })});
  return chain.then(function(){return null},function(e){
    /* 任一路径备份失败：整批阻止，已做备份保留供回滚，释放锁 */
    made.forEach(function(r){r.state='blocked'});
    paths.forEach(function(p){if(run.v9locks[p]===txId)delete run.v9locks[p]});
    return 'ERROR: '+String(e&&e.message||e)})}
/* 工具成功后记录写后哈希，供回滚冲突检测；释放锁 */
function v9SeqToolPost(run,n,ok){
  var tier=(typeof v9014ToolTier==='function')?v9014ToolTier(ok):(typeof ok==='string'?ok:ok===true?'unverified':'failed');
  var apkTarget=v9SeqApkTarget(n);
  if(apkTarget){(run.v9apkTx||[]).forEach(function(r){if(r.tool===n.name&&r.state==='pending')
      r.state=tier==='verified'||tier==='unverified'?'committed':tier==='partial'?'needs_recovery':'failed'});
    if(tier!=='failed'){var t=run.v9taskId&&v9SeqGet(run.v9taskId);
      if(t){t.evidence=t.evidence||[];t.evidence.push({kind:'modified',layer:'result',
        summary:'改包修改 '+n.name+' → '+apkTarget+'（快照 '+run.snapId+' 可回滚）',snapshotId:run.snapId,at:Date.now()});v9SeqPut(t)}}
    return Promise.resolve()}
  var paths=v9SeqTxPaths(n);if(!paths.length||typeof bridgeCall!=='function')return Promise.resolve();
  var chain=Promise.resolve();
  paths.forEach(function(path){chain=chain.then(function(){
    if(run.v9locks&&run.v9locks[path])delete run.v9locks[path];
    if(tier==='failed'){
      /* 工具报错但文件可能已变：记录写后哈希，事务转 needs_recovery 不假装无事 */
      return bridgeCall('readFile',[path],run).then(function(cur){
        cur=String(cur==null?'':cur);var exists=cur.indexOf('ERROR')!==0;
        (run.v9backups||[]).forEach(function(b){if(b.path===path&&b.state==='backed_up'){
          b.postHash=v9SeqHash(exists?cur:'');b.postExists=exists;
          b.state=(exists!==b.exists||b.postHash!==b.hash)?'needs_recovery':'failed'}});
        try{v9SeqBackupPersist(run)}catch(e){}},function(){})}
    return bridgeCall('readFile',[path],run).then(function(cur){
      cur=String(cur==null?'':cur);var exists=cur.indexOf('ERROR')!==0;
      (run.v9backups||[]).forEach(function(b){if(b.path===path&&b.state==='backed_up'){
        b.postHash=v9SeqHash(exists?cur:'');b.postExists=exists;
        b.state=tier==='partial'?'needs_recovery':'committed'}});try{v9SeqBackupPersist(run)}catch(e){}
    },function(){})})});
  return chain}

/* ---- P0-4 回滚：哈希校验 + 冲突保护 + 逐项报告 ---- */
function v9SeqRollback(run){
  if(run&&!(run.v9backups&&run.v9backups.length))run.v9backups=v9SeqBackupLoad().filter(function(b){return !run.v9taskId||b.taskId===run.v9taskId});
  var list=(run&&run.v9backups||[]).filter(function(b){return b.state!=='rolled_back'}).slice().reverse();
  var apkDone=(run&&run.v9apkTx||[]).filter(function(r){return r.state==='committed'});
  if(!list.length&&!apkDone.length)return Promise.resolve('无备份可回滚');
  var snapStep=apkDone.length?bridgeCall('snapshotRollback',[run.snapWs,run.snapId,'']).then(function(r){
      if(String(r).indexOf('ERROR')===0)throw new Error('快照回滚失败: '+String(r).slice(0,160));
      apkDone.forEach(function(x){x.state='rolled_back'});return '快照 '+run.snapId+' 已回滚（改包 '+apkDone.length+' 项）'},
    function(e){throw new Error('快照回滚失败: '+String(e&&e.message||e))}):Promise.resolve('');
  return snapStep.then(function(snapMsg){return v9SeqRollbackFiles(run,list).then(function(msg){
    return snapMsg?(msg==='无备份可回滚'?snapMsg:snapMsg+'；'+msg):msg})},
   function(e){var t=run&&run.v9taskId&&v9SeqGet(run.v9taskId);
     if(t){t.recovery='NEEDS_RECOVERY';v9SeqPut(t)}
     return '回滚部分失败（NEEDS_RECOVERY）：'+String(e&&e.message||e)})}
function v9SeqRollbackFiles(run,list){
  if(!list.length)return Promise.resolve('无备份可回滚');
  var results=[];
  var chain=Promise.resolve();
  list.forEach(function(b){chain=chain.then(function(){
    if(v9SeqHash(b.content||'')!==b.hash){results.push({path:b.path,ok:false,reason:'备份哈希不一致（疑篡改），拒绝回滚'});return}
    return bridgeCall('readFile',[b.path],run).then(function(cur){
      cur=String(cur==null?'':cur);var curExists=cur.indexOf('ERROR')!==0;
      var curHash=v9SeqHash(curExists?cur:'');
      if(b.postHash&&curHash!==b.postHash&&curHash!==b.hash){
        results.push({path:b.path,ok:false,reason:'当前文件已被外部修改（哈希冲突），拒绝盲目覆盖'});return}
      if(!b.exists&&b.postHash&&curHash!==b.postHash){
        results.push({path:b.path,ok:false,reason:'新建文件已被修改，拒绝删除'});return}
      var op=b.exists?bridgeCall('writeFile',[b.path,b.content],run)
        :bridgeCall('fileOp',['delete',b.path,''],run);
      return op.then(function(r){
        if(String(r).indexOf('ERROR')===0){results.push({path:b.path,ok:false,reason:String(r).slice(0,160)});return}
        return bridgeCall('readFile',[b.path],run).then(function(after){
          after=String(after==null?'':after);var aExists=after.indexOf('ERROR')!==0;
          var ok=b.exists?(aExists&&v9SeqHash(after)===b.hash):!aExists;
          if(ok){b.state='rolled_back';try{v9SeqBackupPersist(run)}catch(e){}}
          results.push({path:b.path,ok:ok,reason:ok?'回滚后哈希一致':'回滚后核验不一致'})});
      },function(e){results.push({path:b.path,ok:false,reason:String(e&&e.message||e)})});
    },function(e){results.push({path:b.path,ok:false,reason:'回滚前读取失败: '+String(e&&e.message||e)})});
  })});
  return chain.then(function(){
    var bad=results.filter(function(r){return !r.ok});
    var t=run&&run.v9taskId&&v9SeqGet(run.v9taskId);
    if(t&&bad.length){t.recovery='NEEDS_RECOVERY';v9SeqPut(t)}
    return (bad.length?'回滚部分失败（NEEDS_RECOVERY）：':'已回滚 ')+
      results.map(function(r){return r.path+(r.ok?' ✓':' ✗ '+r.reason)}).join('；')})}

/* ---- P0-6 编译闭环状态机（覆盖 v906 观察） ---- */
var V909_BUILD_FLOW={QUEUED:['BUILDING'],BUILDING:['BUILD_PASSED','BUILD_FAILED','BUILD_PARTIAL','BUILD_UNVERIFIED'],
  BUILD_PARTIAL:['ANALYZING','BUILDING','BLOCKED'],BUILD_UNVERIFIED:['ANALYZING','BUILDING','BLOCKED'],
  BUILD_PASSED:['INSTALLING'],BUILD_FAILED:['ANALYZING','BLOCKED'],
  INSTALLING:['INSTALL_PASSED','INSTALL_FAILED'],INSTALL_PASSED:['LAUNCHING'],
  INSTALL_FAILED:['ANALYZING','BLOCKED'],LAUNCHING:['LAUNCH_PASSED','LAUNCH_FAILED'],
  LAUNCH_PASSED:['TESTING'],LAUNCH_FAILED:['ANALYZING','BLOCKED'],
  TESTING:['TEST_PASSED','TEST_FAILED'],TEST_FAILED:['ANALYZING','BLOCKED'],
  ANALYZING:['REPAIR_PLANNING'],REPAIR_PLANNING:['REPAIRING','NEEDS_USER'],
  REPAIRING:['REBUILDING'],REBUILDING:['BUILD_PASSED','BUILD_FAILED'],
  TEST_PASSED:[],BLOCKED:[],NEEDS_USER:[]};
function v9SeqBuildMove(b,to){
  b.state=b.state||'QUEUED';
  if(b.state===to)return true;
  if((V909_BUILD_FLOW[b.state]||[]).indexOf(to)<0){b.blocked='非法闭环迁移 '+b.state+'->'+to;return false}
  b.history=b.history||[];b.history.push({from:b.state,to:to,at:Date.now()});b.state=to;return true}
var _v909BuildObserve=v9SeqBuildObserve;
v9SeqBuildObserve=function(run,name,ok,text){
  var tier=(typeof v9014ToolTier==='function')?v9014ToolTier(ok):(typeof ok==='string'?ok:ok===true?'unverified':'failed');
  var verified=tier==='verified';
  var t=run&&run.v9taskId&&v9SeqGet(run.v9taskId);if(!t)return;
  var b=v9SeqBuildState(t);b.state=b.state||'QUEUED';['packs','installs','launches','crashes','repairs'].forEach(function(k){b[k]=b[k]||0});text=String(text||'');
  if(name==='pack_apk'){if(b.state==='QUEUED'||b.state==='REPAIRING')v9SeqBuildMove(b,b.state==='REPAIRING'?'REBUILDING':'BUILDING');
    else if(['BUILD_PASSED','BUILD_FAILED','BUILD_PARTIAL','BUILD_UNVERIFIED','TEST_PASSED'].indexOf(b.state)>=0){b.state='BUILDING'}
    v9SeqBuildMove(b,verified?'BUILD_PASSED':tier==='partial'?'BUILD_PARTIAL':
      tier==='unverified'?'BUILD_UNVERIFIED':'BUILD_FAILED');
    if(tier==='failed'){b.repairs=(b.repairs||0);v9SeqBuildMove(b,'ANALYZING')}}
  if(name==='install_apk'){if(b.state!=='BUILD_PASSED'){b.blocked='未编译通过就安装，已拦截记录';}
    else{v9SeqBuildMove(b,'INSTALLING');v9SeqBuildMove(b,verified?'INSTALL_PASSED':'INSTALL_FAILED');
      if(!verified)v9SeqBuildMove(b,'ANALYZING')}}
  if(name==='launch_app'){if(b.state!=='INSTALL_PASSED'){b.blocked='未安装通过就启动，已拦截记录';}
    else{v9SeqBuildMove(b,'LAUNCHING');v9SeqBuildMove(b,verified?'LAUNCH_PASSED':'LAUNCH_FAILED');
      if(!verified)v9SeqBuildMove(b,'ANALYZING')}}
  if(name==='grab_logcat'&&/FATAL EXCEPTION/.test(text)&&['LAUNCH_PASSED','TESTING'].indexOf(b.state)>=0){b.state='ANALYZING';b.lastError=text.slice(0,500)}
  v9SeqPut(t);
  return _v909BuildObserve(run,name,tier,text)};
var _v909Repair=v9SeqRepairDecision;
v9SeqRepairDecision=function(task,limit){
  var b=v9SeqBuildState(task||{});limit=limit||5;
  if(b.state==='TEST_PASSED'||(b.state==='LAUNCH_PASSED'&&b.artifact))return{action:'done',reason:'编译安装启动真实状态齐'};
  if((b.repairs||0)>=limit)return{action:'stop',state:'BLOCKED',reason:'修复达上限 '+limit+'，保留现场'};
  if(b.lastError&&b.state==='ANALYZING')return{action:'repair',round:(b.repairs||0)+1,
    errors:b.errors||v9SeqParseBuildError(b.lastError),reason:'按真实错误修复后必须重编译/重装/重启'};
  return _v909Repair(task,limit)};

/* ---- P0-5 分层证据（覆盖 v907 计数式判定） ---- */
function v9SeqEvidenceSummary(task){
  var ev=(task&&task.evidence)||[],models=(task&&task.models)||[],b=(task&&task.build)||{};
  function evOk(re){return ev.some(function(e){return re.test(e.summary||'')&&(e.kind==='verified'||e.kind==='modified')&&e.hash!==undefined||re.test(e.summary||'')&&e.kind==='verified'})}
  var modelOk=models.some(function(m){return m.status==='SUCCEEDED'});
  var checks=[
   {name:'模型请求成功',layer:'result',status:models.length?(modelOk?'PASS':'FAIL'):'UNKNOWN',pass:modelOk,detail:models.length+' 次记录'},
   {name:'工具真实结果',layer:'result',status:ev.some(function(e){return e.kind==='verified'})?'PASS':(ev.length?'UNKNOWN':'UNKNOWN'),
     pass:ev.some(function(e){return e.kind==='verified'}),detail:ev.length+' 条证据（调用记录不算成功）'},
   {name:'文件修改备份/差异',layer:'independent',status:evOk(/备份|修改/)?'PASS':'UNKNOWN',pass:evOk(/备份|修改/),detail:'须带哈希'},
   {name:'编译结果',layer:'result',status:b.state==='BUILD_FAILED'||b.state==='ANALYZING'&&b.lastError?'FAIL':(((b.packs||0)>0&&b.artifact&&['BUILD_PASSED','INSTALLING','INSTALL_PASSED','LAUNCHING','LAUNCH_PASSED','TESTING','TEST_PASSED'].indexOf(b.state)>=0)?'PASS':'UNKNOWN'),
     pass:(b.packs||0)>0&&!!b.artifact&&['BUILD_PASSED','INSTALLING','INSTALL_PASSED','LAUNCHING','LAUNCH_PASSED','TESTING','TEST_PASSED'].indexOf(b.state)>=0,detail:b.artifact||'无产物'},
   {name:'安装结果',layer:'result',status:b.state==='INSTALL_FAILED'?'FAIL':(((b.installs||0)>0&&['INSTALL_PASSED','LAUNCHING','LAUNCH_PASSED','TESTING','TEST_PASSED'].indexOf(b.state)>=0)?'PASS':'UNKNOWN'),
     pass:(b.installs||0)>0&&['INSTALL_PASSED','LAUNCHING','LAUNCH_PASSED','TESTING','TEST_PASSED'].indexOf(b.state)>=0,detail:(b.installs||0)+' 次'},
   {name:'启动/测试结果',layer:'independent',status:(b.crashes||0)>0?'FAIL':(((b.launches||0)>0&&['LAUNCH_PASSED','TESTING','TEST_PASSED'].indexOf(b.state)>=0)?'PASS':'UNKNOWN'),
     pass:(b.launches||0)>0&&!(b.crashes>0)&&['LAUNCH_PASSED','TESTING','TEST_PASSED'].indexOf(b.state)>=0,detail:(b.launches||0)+' 次启动'},
   {name:'真机环境',layer:'independent',status:'NOT_TESTED',pass:false,detail:'桌面证据不替代真机'}];
  var isModify=task&&task.plan&&task.plan.nodes.some(function(n){return n.id==='build'});
  var required=isModify?checks.slice(0,6):checks.slice(0,2);
  var missing=required.filter(function(c){return !c.pass}).map(function(c){return c.name});
  var failed=required.filter(function(c){return c.status==='FAIL'}).map(function(c){return c.name});
  return{checks:checks,missing:missing,failed:failed,
    verdict:failed.length?'FAIL':missing.length?'UNKNOWN':'PASS',
    real:required.filter(function(c){return c.pass}).map(function(c){return c.name}),
    unverified:missing.concat(['真机环境（桌面证据不替代）'])}};

/* ---- P0-7/P1 恢复幂等 + 规划节点契约 ---- */
var _v909Checkpoint=v9SeqCheckpoint;
v9SeqCheckpoint=function(run,msgs,boundary){
  var cp=_v909Checkpoint(run,msgs,boundary);if(!cp)return cp;
  var t=v9SeqGet(run.v9taskId);
  cp.idempotencyKey=run.v9taskId+':'+cp.step+':'+(boundary||'');
  cp.unknownNodes=((t.plan&&t.plan.nodes)||[]).filter(function(n){return n.status==='unknown'}).map(function(n){return n.id});
  cp.nonIdempotentDone=((t.plan&&t.plan.nodes)||[]).filter(function(n){
    return n.status==='done'&&['build','test','modify','dex','manifest'].indexOf(n.id)>=0}).map(function(n){return n.id});
  t.checkpoint=cp;v9SeqPut(t);return cp};
var _v909Plan=v9SeqPlan;
v9SeqPlan=function(goal,report){
  var p=_v909Plan(goal,report);
  p.version=(p.version||0)+1;
  p.nodes.forEach(function(n){
    n.input=n.input||'上游节点输出+工作区状态';n.output=n.output||n.verify;
    n.executor=n.executor||(n.tools.length?'agent_tools':'evidence');
    n.failurePolicy=n.failurePolicy||(n.risk==='high'?'stop_and_ask':'local_replan_downstream');
    n.acceptance=n.acceptance||n.verify});
  var scope=String(goal||'').match(/只(?:改|动|修改)\s*([^\s，。；]+)/);
  if(scope)p.scope=scope[1];
  return p};
function v9SeqAudit909(){
  var fns=['v9SeqDispatch','v9SeqClassifyError','v9SeqToolPre','v9SeqRollback','v9SeqEvidenceSummary','v9SeqBuildMove'];
  var missing=fns.filter(function(n){return typeof eval(n)!=='function'});
  return{version:V909_VERSION,missing:missing,ok:!missing.length,
    gates:['P0-1统一调度','P0-2错误分类','P0-3备份fail-closed','P0-4回滚哈希','P0-5分层证据','P0-6闭环状态机','P0-7幂等恢复'],
    notTested:['真机','真实Magpie多模型/多Key','CF隧道中断']}}

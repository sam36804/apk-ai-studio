/* 9.0.15 Java 文件级备份与恢复（任务书版本四）。
 * 备份正文由 Java FileBackupStore 存应用私有目录 transactions/，
 * 前端 localStorage 只留索引（路径/真实 SHA-256/大小/状态/txId），
 * 不再存正文、不再受桥文本截断限制（大文件/二进制/目录可备份）。
 * 旧版 localStorage 正文记录标 legacy，回滚仍走旧路径并在报告明示；
 * 新备份一律 Java，桥缺失/备份失败 fail-closed 禁止破坏性操作。 */
var V9015_VERSION='9.0.15';

function v9015Unesc(s){return String(s==null?'':s).replace(/\\(.)/g,function(m,c){
  return c==='t'?'\t':c==='n'?'\n':c==='r'?'\r':c})}
/* Java meta 行 -> 前端索引记录（无正文） */
function v9015ParseRec(line){
  var c=String(line||'').replace(/^OK\t/,'').split('\t');
  if(c.length<14)return null;
  return{seq:+c[0],taskId:v9015Unesc(c[1]),txId:v9015Unesc(c[2]),
    type:v9015Unesc(c[3]),path:v9015Unesc(c[4]),exists:c[5]==='1',
    size:+c[6]||0,sha256:v9015Unesc(c[7]),hash:v9015Unesc(c[7]),
    at:+c[8]||0,state:v9015Unesc(c[9]),postExists:c[10]==='1',
    postHash:v9015Unesc(c[11]),tool:v9015Unesc(c[12]),
    linkTarget:v9015Unesc(c[13]),backupRef:'java',content:null}}
function v9015IndexRec(b){
  var r={};for(var k in b)if(k!=='content')r[k]=b[k];
  if(b.backupRef==='java')r.content=null;
  else if(b.content!=null)r.legacy=true;
  return r}

/* 索引持久化：Java 记录剥正文；legacy 旧记录保留正文待回滚/清理明示 */
v9SeqBackupLoad=function(){
  try{var v=JSON.parse(localStorage.getItem(V9_BACKUP_KEY)||'[]');
    return Array.isArray(v)?v:[]}catch(e){return[]}};
v9SeqBackupPersist=function(run){
  var mine=((run&&run.v9backups)||[]).map(v9015IndexRec);
  var others=v9SeqBackupLoad().filter(function(b){
    return !(run&&run.v9taskId&&b.taskId===run.v9taskId)});
  var all=others.concat(mine).slice(-500);
  localStorage.setItem(V9_BACKUP_KEY,JSON.stringify(all));
  var back=v9SeqBackupLoad();
  if(mine.length){var tid=run&&run.v9taskId||'';
    if(back.filter(function(b){return(b.taskId||'')===tid}).length<mine.length)
      throw new Error('备份索引落盘核验失败（存储配额/截断）')}
  /* 正文不得进 localStorage：自检 Java 记录无 content */
  for(var i=0;i<all.length;i++)
    if(all[i].backupRef==='java'&&all[i].content)
      throw new Error('备份正文误入 localStorage，拒绝: '+all[i].path)};

/* 重启后从 Java 查询恢复索引（localStorage 索引丢失也能回滚） */
function v9015LoadJava(run){
  if(typeof bridgeCall!=='function')return Promise.resolve([]);
  return bridgeCall('backupList',[run&&run.v9taskId||''],run).then(function(r){
    r=String(r==null?'':r);
    if(r.indexOf('ERROR')===0)throw new Error(r.slice(0,200));
    return r.split('\n').filter(Boolean).map(v9015ParseRec).filter(Boolean);
  })}

v9SeqToolPre=function(run,n){
  var gate=v9SeqToolGate(run,n.name,n.args);
  if(!gate.allow&&!gate.needConfirm)return Promise.resolve('ERROR: '+gate.reason);
  if(gate.needConfirm&&typeof confirm==='function'&&
     !confirm(gate.reason+'\n确定执行 '+n.name+'？'))
    return Promise.resolve('用户拒绝（'+gate.reason+'未执行）');
  var apkTarget=v9SeqApkTarget(n);
  if(apkTarget){var curWs=(typeof wsPath!=='undefined')?wsPath:'';
    if(!run.snapId||!run.snapWs||(curWs&&run.snapWs!==curWs))
      return Promise.resolve('ERROR: 无任务快照，改包不可回滚，禁止执行 '+n.name);
    run.v9apkTx=run.v9apkTx||[];
    run.v9apkTx.push({tool:n.name,target:apkTarget,snapshotId:run.snapId,
      snapWs:run.snapWs,at:Date.now(),state:'pending'});
    return Promise.resolve(null)}
  if(!V909_DESTRUCTIVE[n.name])return Promise.resolve(null);
  if(typeof bridgeCall!=='function')
    return Promise.resolve('ERROR: 无文件桥，Java 备份无法完成，禁止破坏性操作 '+n.name);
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
      return bridgeCall('backupCapture',
        [run.v9taskId||'',txId,path,n.name],run).then(function(r){
        r=String(r==null?'':r);
        if(r.indexOf('ERROR')===0)
          throw new Error('Java 备份失败禁止写入 '+path+': '+r.slice(0,200));
        var rec=v9015ParseRec(r);
        if(!rec||rec.path!==path||rec.txId!==txId)
          throw new Error('Java 备份回执不一致，禁止写入 '+path);
        if(!rec.exists&&(n.name==='delete_file'||n.name==='replace_text'))
          throw new Error('目标不存在，禁止 '+n.name+': '+path);
        if(rec.exists&&rec.type==='file'&&!/^[0-9a-f]{64}$/.test(rec.sha256))
          throw new Error('Java 备份哈希缺失，禁止写入 '+path);
        made.push(rec);run.v9backups.push(rec);v9SeqBackupPersist(run);
        var t=run.v9taskId&&v9SeqGet(run.v9taskId);
        if(t){t.evidence=t.evidence||[];t.evidence.push({kind:'modified',
          layer:'result',summary:'修改前 Java 文件级备份 '+path,
          hash:rec.sha256,size:rec.size,txId:txId,at:Date.now()});
          v9SeqPut(t)}
      },function(e){throw new Error('Java 备份失败禁止写入 '+path+': '+
        String(e&&e.message||e))});
    })});
  return chain.then(function(){return null},function(e){
    made.forEach(function(r){r.state='blocked';
      bridgeCall('backupMark',[run.v9taskId||'',txId,r.path,'blocked'],run)
        .then(function(){},function(){})});
    try{v9SeqBackupPersist(run)}catch(x){}
    paths.forEach(function(p){if(run.v9locks[p]===txId)delete run.v9locks[p]});
    return 'ERROR: '+String(e&&e.message||e)})};

v9SeqToolPost=function(run,n,ok){
  var tier=(typeof v9014ToolTier==='function')?v9014ToolTier(ok):
    (typeof ok==='string'?ok:ok===true?'unverified':'failed');
  var apkTarget=v9SeqApkTarget(n);
  if(apkTarget){(run.v9apkTx||[]).forEach(function(r){
      if(r.tool===n.name&&r.state==='pending')
        r.state=tier==='verified'||tier==='unverified'?'committed':
          tier==='partial'?'needs_recovery':'failed'});
    if(tier!=='failed'){var t=run.v9taskId&&v9SeqGet(run.v9taskId);
      if(t){t.evidence=t.evidence||[];t.evidence.push({kind:'modified',
        layer:'result',summary:'改包修改 '+n.name+' → '+apkTarget+
        '（快照 '+run.snapId+' 可回滚）',snapshotId:run.snapId,
        at:Date.now()});v9SeqPut(t)}}
    return Promise.resolve()}
  var paths=v9SeqTxPaths(n);
  if(!paths.length||typeof bridgeCall!=='function')return Promise.resolve();
  var state=tier==='failed'?'failed':tier==='partial'?'needs_recovery':'committed';
  var chain=Promise.resolve();
  paths.forEach(function(path){chain=chain.then(function(){
    if(run.v9locks&&run.v9locks[path])delete run.v9locks[path];
    var recs=(run.v9backups||[]).filter(function(b){
      return b.path===path&&b.state==='backed_up'});
    var sub=Promise.resolve();
    recs.forEach(function(b){sub=sub.then(function(){
      if(b.backupRef!=='java'){b.state=state;return}
      return bridgeCall('backupMark',
        [run.v9taskId||'',b.txId,path,state],run).then(function(r){
        r=String(r==null?'':r);
        var nr=r.indexOf('ERROR')===0?null:v9015ParseRec(r);
        if(nr){b.state=nr.state;b.postHash=nr.postHash;b.postExists=nr.postExists}
        else b.state='needs_recovery'; /* 登记失败不假装已提交 */
      },function(){b.state='needs_recovery'})})});
    return sub.then(function(){try{v9SeqBackupPersist(run)}catch(e){}})})});
  return chain};

/* 回滚：Java 事务逐个走 backupRollback（冲突拒绝在 Java 侧）；
 * legacy 正文记录走旧文本路径并明示；改包快照同旧口径。 */
v9SeqRollback=function(run){
  var load=(run&&run.v9backups&&run.v9backups.length)
    ?Promise.resolve(run.v9backups)
    :v9015LoadJava(run).then(function(javaRecs){
       var idx=v9SeqBackupLoad().filter(function(b){
         return !run.v9taskId||b.taskId===run.v9taskId});
       var legacy=idx.filter(function(b){return b.backupRef!=='java'});
       run.v9backups=javaRecs.concat(legacy);
       return run.v9backups;
     },function(){
       run.v9backups=v9SeqBackupLoad().filter(function(b){
         return !run.v9taskId||b.taskId===run.v9taskId});
       return run.v9backups});
  return load.then(function(all){
    var list=(all||[]).filter(function(b){return b.state!=='rolled_back'});
    var apkDone=(run&&run.v9apkTx||[]).filter(function(r){
      return r.state==='committed'});
    if(!list.length&&!apkDone.length)return '无备份可回滚';
    var snapStep=apkDone.length
      ?bridgeCall('snapshotRollback',[run.snapWs,run.snapId,'']).then(
        function(r){
          if(String(r).indexOf('ERROR')===0)
            throw new Error('快照回滚失败: '+String(r).slice(0,160));
          apkDone.forEach(function(x){x.state='rolled_back'});
          return '快照 '+run.snapId+' 已回滚（改包 '+apkDone.length+' 项）'},
        function(e){throw new Error('快照回滚失败: '+
          String(e&&e.message||e))})
      :Promise.resolve('');
    return snapStep.then(function(snapMsg){
      return v9015RollbackFiles(run,list).then(function(msg){
        return snapMsg?(msg==='无备份可回滚'?snapMsg:snapMsg+'；'+msg):msg});
    },function(e){
      var t=run&&run.v9taskId&&v9SeqGet(run.v9taskId);
      if(t){t.recovery='NEEDS_RECOVERY';v9SeqPut(t)}
      return '回滚部分失败（NEEDS_RECOVERY）：'+String(e&&e.message||e)})})};

function v9015RollbackFiles(run,list){
  if(!list.length)return Promise.resolve('无备份可回滚');
  var txIds=[],legacy=[];
  list.forEach(function(b){
    if(b.backupRef==='java'){if(txIds.indexOf(b.txId)<0)txIds.push(b.txId)}
    else legacy.push(b)});
  var msgs=[],bad=false,chain=Promise.resolve();
  txIds.reverse().forEach(function(txId){chain=chain.then(function(){
    return bridgeCall('backupRollback',[run.v9taskId||'',txId],run)
      .then(function(r){
        r=String(r==null?'':r);msgs.push(r);
        if(r.indexOf('ERROR')===0||r.indexOf('NEEDS_RECOVERY')>=0)bad=true;
        return v9015LoadJava(run).then(function(recs){
          recs.forEach(function(nr){
            (run.v9backups||[]).forEach(function(b){
              if(b.txId===nr.txId&&b.path===nr.path)b.state=nr.state})});
          try{v9SeqBackupPersist(run)}catch(e){}
        },function(){});
      },function(e){bad=true;
        msgs.push('Java 回滚失败（NEEDS_RECOVERY）: '+
          String(e&&e.message||e))})})});
  return chain.then(function(){
    if(!legacy.length)return finish();
    return v9SeqRollbackFiles(run,legacy.slice().reverse()).then(
      function(m){msgs.push('legacy 正文备份: '+m);
        if(m.indexOf('NEEDS_RECOVERY')>=0)bad=true;return finish()});
    function finish(){
      var t=run&&run.v9taskId&&v9SeqGet(run.v9taskId);
      if(t&&bad){t.recovery='NEEDS_RECOVERY';v9SeqPut(t)}
      return msgs.join('；')}})}

/* 容量/保留/清理入口（Java 侧判定，前端只触发与展示） */
function v9015BackupStatus(run){
  return bridgeCall('backupStatus',[],run||null)}
function v9015BackupCleanup(run){
  return bridgeCall('backupCleanup',[],run||null)}
function v9015BackupKeep(run,txId,keep){
  return bridgeCall('backupKeep',[run&&run.v9taskId||'',txId,!!keep],run||null)}

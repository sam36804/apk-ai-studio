/* 9.0.13 证据验证系统（任务书版本二）：执行声明与独立验证证据分离。
 * 模型自述/verified 标签/旧式 {kind,summary} 一律不算证据；只有结构化
 * Evidence（schema=9013）经白名单验证器逐字段校验通过才计 PASS。
 * 哈希由本地可信代码对实际字节计算（文本走本文件 SHA-256，二进制/APK
 * 走 Java 桥 fingerprint），不接受模型提供的哈希为可信值。 */
var V9013_VERSION='9.0.13';

/* ---- 本地 SHA-256（UTF-8 文本字节，同步纯 JS） ---- */
function v9013Utf8(s){s=String(s==null?'':s);var out=[];
  for(var i=0;i<s.length;i++){var c=s.charCodeAt(i);
    if(c<0x80)out.push(c);
    else if(c<0x800){out.push(0xc0|(c>>6),0x80|(c&0x3f))}
    else if(c>=0xd800&&c<=0xdbff&&i+1<s.length){var c2=s.charCodeAt(++i);
      var cp=0x10000+((c-0xd800)<<10)+(c2-0xdc00);
      out.push(0xf0|(cp>>18),0x80|((cp>>12)&0x3f),0x80|((cp>>6)&0x3f),0x80|(cp&0x3f))}
    else out.push(0xe0|(c>>12),0x80|((c>>6)&0x3f),0x80|(c&0x3f))}
  return out}
var V9013_K=[0x428a2f98,0x71374491,0xb5c0fbcf,0xe9b5dba5,0x3956c25b,0x59f111f1,0x923f82a4,0xab1c5ed5,
0xd807aa98,0x12835b01,0x243185be,0x550c7dc3,0x72be5d74,0x80deb1fe,0x9bdc06a7,0xc19bf174,
0xe49b69c1,0xefbe4786,0x0fc19dc6,0x240ca1cc,0x2de92c6f,0x4a7484aa,0x5cb0a9dc,0x76f988da,
0x983e5152,0xa831c66d,0xb00327c8,0xbf597fc7,0xc6e00bf3,0xd5a79147,0x06ca6351,0x14292967,
0x27b70a85,0x2e1b2138,0x4d2c6dfc,0x53380d13,0x650a7354,0x766a0abb,0x81c2c92e,0x92722c85,
0xa2bfe8a1,0xa81a664b,0xc24b8b70,0xc76c51a3,0xd192e819,0xd6990624,0xf40e3585,0x106aa070,
0x19a4c116,0x1e376c08,0x2748774c,0x34b0bcb5,0x391c0cb3,0x4ed8aa4a,0x5b9cca4f,0x682e6ff3,
0x748f82ee,0x78a5636f,0x84c87814,0x8cc70208,0x90befffa,0xa4506ceb,0xbef9a3f7,0xc67178f2];
function v9013Sha256Hex(text){
  var bytes=v9013Utf8(text),bitLen=bytes.length*8;
  bytes.push(0x80);while(bytes.length%64!==56)bytes.push(0);
  for(var i=7;i>=0;i--)bytes.push(Math.floor(bitLen/Math.pow(2,i*8))&0xff);
  var H=[0x6a09e667,0xbb67ae85,0x3c6ef372,0xa54ff53a,0x510e527f,0x9b05688c,0x1f83d9ab,0x5be0cd19];
  function rr(x,n){return (x>>>n)|(x<<(32-n))}
  for(var b=0;b<bytes.length;b+=64){var w=new Array(64);
    for(var t=0;t<16;t++)w[t]=(bytes[b+t*4]<<24)|(bytes[b+t*4+1]<<16)|(bytes[b+t*4+2]<<8)|bytes[b+t*4+3];
    for(t=16;t<64;t++){var s0=rr(w[t-15],7)^rr(w[t-15],18)^(w[t-15]>>>3);
      var s1=rr(w[t-2],17)^rr(w[t-2],19)^(w[t-2]>>>10);
      w[t]=(w[t-16]+s0+w[t-7]+s1)|0}
    var a=H[0],bb=H[1],c=H[2],d=H[3],e=H[4],f=H[5],g=H[6],h=H[7];
    for(t=0;t<64;t++){var S1=rr(e,6)^rr(e,11)^rr(e,25),ch=(e&f)^(~e&g);
      var t1=(h+S1+ch+V9013_K[t]+w[t])|0,S0=rr(a,2)^rr(a,13)^rr(a,22),mj=(a&bb)^(a&c)^(bb&c);
      var t2=(S0+mj)|0;h=g;g=f;f=e;e=(d+t1)|0;d=c;c=bb;bb=a;a=(t1+t2)|0}
    H=[(H[0]+a)|0,(H[1]+bb)|0,(H[2]+c)|0,(H[3]+d)|0,(H[4]+e)|0,(H[5]+f)|0,(H[6]+g)|0,(H[7]+h)|0]}
  return H.map(function(x){return ('0000000'+(x>>>0).toString(16)).slice(-8)}).join('')}

/* ---- 结构化 Evidence 模型 ---- */
var V9013_TYPES={file:1,build:1,apk_artifact:1,install:1,launch:1,tool:1,model:1};
var V9013_PRODUCERS={local_tool:1,java_bridge:1,device:1}; /* model_claim 不在此列 */
var V9013_METHODS={file:{local_sha256_reread:1,java_fingerprint:1},
  build:{process_exit_and_artifact:1,java_pack_verify:1},
  apk_artifact:{java_fingerprint:1,zip_and_signature_parse:1},
  install:{device_pm_result:1},launch:{device_probe:1},
  tool:{local_tool_result:1},model:{local_request_record:1}};
function v9013Evidence(taskId,stepId,type,fields){
  fields=fields||{};
  var ev={schema:9013,
    evidenceId:'ev13-'+Date.now().toString(36)+'-'+Math.floor(Math.random()*1e9).toString(36),
    taskId:String(taskId||''),stepId:String(stepId||''),
    transactionId:fields.transactionId||'',
    evidenceType:type,resource:fields.resource||'',
    observedValue:fields.observedValue===undefined?null:fields.observedValue,
    expectedValue:fields.expectedValue===undefined?null:fields.expectedValue,
    timestamp:fields.timestamp||Date.now(),
    producer:fields.producer||'local_tool',
    verificationMethod:fields.verificationMethod||'',
    verificationStatus:'UNVERIFIED'}; /* 状态只由验证器给出，调用方写的不算 */
  ['beforeExists','beforeHash','beforeState','afterExists','afterHash','size',
   'exitCode','buildTask','logPath','artifactPath','artifactHash','artifactSize',
   'zipParseable','signatureParseable','deviceResult','packageName','versionCode',
   'observedPackage','observedVersionCode','toolName','toolStatus','model','modelStatus','summary',
   'buildMode','buildStatus','pid','certSha256','operationId','doneAllowed','archiveRef']
   .forEach(function(k){if(fields[k]!==undefined)ev[k]=fields[k]});
  return ev}
function v9013IsHash(s){return typeof s==='string'&&/^[0-9a-f]{64}$/.test(s)}
function v9013NormPath(p){p=String(p||'').replace(/\\/g,'/');
  if(!p||/(^|\/)\.\.(\/|$)/.test(p))return null;return p}

/* observed 只认独立复读注入（ctx.observed），证据自带 observedValue/
 * observedPackage 是生产者自填，一律不参与判定（Eva P1-1/5）。 */
function v9013Observed(ctx,path){
  if(!ctx||!ctx.observed||!path)return undefined;
  return ctx.observed[path]}
function v9013ObservedHash(ctx,path){
  var o=v9013Observed(ctx,path);
  if(o===undefined||o===null)return undefined;
  if(o==='absent')return 'absent';
  if(typeof o==='string')return o;
  if(o.exists===false)return 'absent';
  return o.sha256||undefined}

/* ---- 白名单验证器：返回结构化失败原因，verified 标签不参与判定 ---- */
function v9013ValidateEvidence(ev,ctx){
  ctx=ctx||{};var reasons=[];
  function bad(code){reasons.push(code)}
  if(!ev||typeof ev!=='object'||ev.schema!==9013)
    return{ok:false,status:'UNVERIFIED',reasons:['NOT_STRUCTURED_EVIDENCE']};
  if(!ev.evidenceId)bad('MISSING_EVIDENCE_ID');
  if(!ev.taskId)bad('MISSING_TASK_ID');
  else if(ctx.taskId&&ev.taskId!==ctx.taskId)bad('TASK_MISMATCH');
  if(!ev.stepId)bad('MISSING_STEP_ID');
  else if(ctx.stepId&&ev.stepId!==ctx.stepId)bad('STEP_MISMATCH');
  if(ctx.transactionId&&ev.transactionId!==ctx.transactionId)bad('TRANSACTION_MISMATCH');
  if(ctx.allowedSteps&&ctx.allowedSteps.indexOf(ev.stepId)<0)bad('STEP_MISMATCH');
  if(ev.evidenceType==='file'&&!ev.transactionId)bad('MISSING_TRANSACTION_ID');
  if(ctx.transactionIds&&ev.evidenceType==='file'
    &&ctx.transactionIds.indexOf(ev.transactionId)<0)bad('TRANSACTION_MISMATCH');
  if(!V9013_TYPES[ev.evidenceType])bad('UNKNOWN_EVIDENCE_TYPE');
  if(!V9013_PRODUCERS[ev.producer])bad(ev.producer==='model_claim'?'CLAIM_ONLY':'UNTRUSTED_PRODUCER');
  var methods=V9013_METHODS[ev.evidenceType]||{};
  if(!methods[ev.verificationMethod])bad('UNTRUSTED_VERIFICATION_METHOD');
  var now=ctx.now||Date.now();
  if(!(ev.timestamp>0)||ev.timestamp>now+5*60*1000)bad('BAD_TIMESTAMP');
  else{
    if(ctx.taskCreatedAt&&ev.timestamp<ctx.taskCreatedAt-5*60*1000)
      bad('EVIDENCE_BEFORE_TASK');
    if(now-ev.timestamp>(ctx.maxAgeMs||30*24*3600*1000))bad('STALE_EVIDENCE');
  }
  var t=ev.evidenceType;
  if(t==='file'){
    if(!v9013NormPath(ev.resource))bad('BAD_RESOURCE_PATH');
    if(typeof ev.beforeExists!=='boolean')bad('MISSING_BEFORE_STATE');
    else if(ev.beforeExists){if(!v9013IsHash(ev.beforeHash))bad('MISSING_HASH')}
    else if(ev.beforeHash||ev.beforeState!=='absent')bad('FAKE_BEFORE_HASH');
    if(typeof ev.afterExists!=='boolean')bad('MISSING_AFTER_STATE');
    else if(ev.afterExists){
      if(!v9013IsHash(ev.afterHash))bad('MISSING_HASH');
      if(!(ev.size>=0)||Math.floor(ev.size)!==ev.size)bad('MISSING_SIZE');
      var obs=v9013ObservedHash(ctx,ev.resource);
      if(!v9013IsHash(obs))bad('MISSING_OBSERVED_HASH');
      else if(v9013IsHash(ev.afterHash)&&obs!==ev.afterHash)bad('HASH_MISMATCH');
    }else{
      var obs2=v9013ObservedHash(ctx,ev.resource);
      if(obs2===undefined)bad('MISSING_OBSERVED_HASH');
      else if(obs2!=='absent')bad('FILE_STILL_EXISTS');
    }
  }else if(t==='build'){
    /* exitCode 只认真实子进程（process_exit_and_artifact）；Java 进程内
     * 打包无子进程，exitCode 必须为 null 并以 buildStatus=verified+
     * 真实日志/产物独立复读为准，合成 0/1 拒绝（Eva P1-5）。 */
    if(ev.buildMode==='java_in_process'){
      if(ev.exitCode!==null&&ev.exitCode!==undefined)bad('SYNTHETIC_EXIT_CODE');
      if(ev.buildStatus!=='verified')bad('BUILD_NOT_VERIFIED');
    }else if(ev.exitCode===undefined||ev.exitCode===null)bad('MISSING_EXIT_CODE');
    else if(ev.exitCode!==0)bad('BUILD_EXIT_NONZERO');
    else if(ev.verificationMethod!=='process_exit_and_artifact')
      bad('SYNTHETIC_EXIT_CODE');
    if(!ev.buildTask)bad('MISSING_BUILD_TASK');
    if(!ev.logPath||/^tool:/.test(ev.logPath))bad('MISSING_LOG_PATH');
    else if(v9013ObservedHash(ctx,ev.logPath)===undefined
      ||v9013ObservedHash(ctx,ev.logPath)==='absent')bad('MISSING_OBSERVED_LOG');
    if(!ev.artifactPath)bad('ARTIFACT_MISSING');
    if(!v9013IsHash(ev.artifactHash))bad('MISSING_HASH');
    var bo=v9013ObservedHash(ctx,ev.artifactPath);
    if(bo==='absent')bad('ARTIFACT_MISSING');
    else if(!v9013IsHash(bo))bad('MISSING_OBSERVED_HASH');
    else if(v9013IsHash(ev.artifactHash)&&bo!==ev.artifactHash)bad('HASH_MISMATCH');
  }else if(t==='apk_artifact'){
    if(!v9013NormPath(ev.resource))bad('ARTIFACT_MISSING');
    if(!(ev.size>0))bad('ARTIFACT_MISSING');
    if(!v9013IsHash(ev.afterHash))bad('MISSING_HASH');
    var ao=v9013ObservedHash(ctx,ev.resource);
    if(ao==='absent')bad('ARTIFACT_MISSING');
    else if(!v9013IsHash(ao))bad('MISSING_OBSERVED_HASH');
    else if(v9013IsHash(ev.afterHash)&&ao!==ev.afterHash)bad('HASH_MISMATCH');
    /* ZIP/签名只认 Java fingerprint 实测对象，证据自填布尔不算 */
    var fp=v9013Observed(ctx,ev.resource);
    if(!fp||typeof fp!=='object'||fp.zipParseable!==true||fp.hasManifest!==true)
      bad('ZIP_NOT_PARSEABLE');
    if(!fp||typeof fp!=='object'||fp.signatureParseable!==true)
      bad('SIGNATURE_NOT_PARSEABLE');
    if(fp&&typeof fp==='object'&&fp.size>0&&ev.size>0&&fp.size!==ev.size)
      bad('SIZE_MISMATCH');
  }else if(t==='install'||t==='launch'){
    if(ev.deviceResult==='SENT')bad('INSTALL_NOT_CONFIRMED');
    else if(ev.deviceResult!=='SUCCESS')bad('DEVICE_RESULT_NOT_SUCCESS');
    if(!ev.packageName)bad('MISSING_PACKAGE');
    if(t==='install'&&!(ev.versionCode>0))bad('MISSING_VERSION_CODE');
    if(!ev.operationId)bad('MISSING_OPERATION_ID');
    /* observed 只认独立设备查询注入（ctx.observedDevice），
     * 证据自带 observedPackage/observedVersionCode 不参与判定 */
    var dev=ctx.observedDevice&&ev.packageName
      ?ctx.observedDevice[ev.packageName]:undefined;
    if(!dev||dev.exists===false)bad('MISSING_OBSERVED_DEVICE');
    else{
      if(dev.packageName&&dev.packageName!==ev.packageName)bad('PACKAGE_MISMATCH');
      if(t==='install'&&dev.versionCode!==ev.versionCode)bad('VERSION_MISMATCH');
      if(t==='launch'&&!(dev.pid>0))bad('LAUNCH_NOT_OBSERVED');
    }
  }else if(t==='tool'){
    if(!ev.toolName)bad('MISSING_TOOL_NAME');
    if(ev.toolStatus!=='SUCCEEDED')bad('TOOL_NOT_SUCCEEDED');
  }else if(t==='model'){
    if(!ev.model)bad('MISSING_MODEL');
    if(ev.modelStatus!=='SUCCEEDED')bad('MODEL_NOT_SUCCEEDED');
  }
  return{ok:!reasons.length,status:reasons.length?'UNVERIFIED':'VERIFIED',reasons:reasons}}

/* 独立复核：重新读文件本地算 SHA-256 与证据 afterHash 对比，不改被验证文件。
 * 文本桥有截断时拒绝（截断内容哈希必假）；二进制文件须走 Java fingerprint。 */
function v9013ReverifyFile(ev,readFn){
  readFn=readFn||(typeof bridgeCall==='function'
    ?function(p){return bridgeCall('readFile',[p])}:null);
  if(!readFn)return Promise.resolve({ok:false,status:'UNVERIFIED',reasons:['NO_FILE_BRIDGE']});
  return readFn(ev.resource).then(function(cur){
    cur=String(cur==null?'':cur);
    var exists=cur.indexOf('ERROR')!==0;
    if(!exists){
      if(ev.afterExists)return{ok:false,status:'UNVERIFIED',reasons:['FILE_NOT_FOUND']};
      return v9013ValidateEvidence(ev,{taskId:ev.taskId,observed:{[ev.resource]:'absent'}});
    }
    if(typeof bridgeTextTruncated==='function'&&bridgeTextTruncated(cur))
      return{ok:false,status:'UNVERIFIED',reasons:['READ_TRUNCATED']};
    var obs=v9013Sha256Hex(cur);
    var obsMap={};obsMap[ev.resource]=obs;
    var r=v9013ValidateEvidence(ev,{taskId:ev.taskId,observed:obsMap});
    r.observedHash=obs;return r;
  },function(e){return{ok:false,status:'UNVERIFIED',
    reasons:['READ_FAILED'],detail:String(e&&e.message||e)}})}

/* ---- 汇总覆盖：只认结构化证据+独立复读注入，旧标签/自填不算 ---- */
var V9013_STEP_BY_TYPE={build:['build'],apk_artifact:['build'],
  install:['install'],launch:['launch']};
function v9013CtxFor(task,ctx,type){
  ctx=ctx||{};
  var txIds=ctx.transactionIds;
  if(!txIds&&typeof v9SeqBackupLoad==='function'){
    try{txIds=v9SeqBackupLoad().filter(function(b){
      return b.taskId===(task&&task.id)}).map(function(b){return b.txId});
    }catch(e){txIds=[]}}
  return{taskId:task&&task.id||'',taskCreatedAt:task&&task.createdAt||0,
    now:ctx.now,maxAgeMs:ctx.maxAgeMs,observed:ctx.observed,
    observedDevice:ctx.observedDevice,transactionIds:txIds,
    allowedSteps:type==='tool'?undefined:(V9013_STEP_BY_TYPE[type]
      ||(((task&&task.plan&&task.plan.nodes)||[]).map(function(n){return n.id})
        .concat(['modify'],Object.keys(typeof V909_DESTRUCTIVE!=='undefined'
          ?V909_DESTRUCTIVE:{}))))}}
function v9SeqEvidenceSummary(task,ctx){
  var ev=(task&&task.evidence)||[],models=(task&&task.models)||[],b=(task&&task.build)||{};
  function validOf(type){return ev.filter(function(e){
    if(!e||e.schema!==9013||e.evidenceType!==type)return false;
    if(type==='tool'&&e.stepId!==e.toolName)return false;
    return v9013ValidateEvidence(e,v9013CtxFor(task,ctx,type)).ok})}
  function anyOf(type){return ev.some(function(e){return e&&e.schema===9013&&e.evidenceType===type})}
  function reasonsOf(type){var out=[];ev.forEach(function(e){
    if(e&&e.schema===9013&&e.evidenceType===type)
      v9013ValidateEvidence(e,v9013CtxFor(task,ctx,type)).reasons.forEach(function(r){
        if(out.indexOf(r)<0)out.push(r)})});return out}
  var modelOk=models.some(function(m){return m.status==='SUCCEEDED'})
    ||validOf('model').length>0;
  function check(name,layer,type,extraPass,detail){
    var ok=validOf(type).length>0&&(extraPass===undefined||extraPass);
    return{name:name,layer:layer,pass:ok,
      status:ok?'PASS':(anyOf(type)?'UNVERIFIED':'UNKNOWN'),
      detail:detail||'',reasons:ok?[]:reasonsOf(type)}}
  var checks=[
   {name:'模型请求成功',layer:'result',pass:modelOk,
     status:modelOk?'PASS':(models.length?'FAIL':'UNKNOWN'),
     detail:models.length+' 次本地记录',reasons:modelOk?[]:['NO_MODEL_SUCCESS_RECORD']},
   check('工具真实结果','result','tool',undefined,'须结构化 tool 证据'),
   check('文件修改备份/差异','independent','file',undefined,'须前后 SHA-256+独立复读+事务绑定'),
   check('编译结果','result','build',undefined,'须真实日志+产物独立复读'),
   check('APK产物','independent','apk_artifact',undefined,'须 Java fingerprint ZIP/签名实测'),
   check('安装结果','result','install',undefined,'须设备 SUCCESS+独立 PM 查询一致'),
   check('启动/测试结果','independent','launch',!(b.crashes>0),'须设备探活+独立 pid 查询'),
   {name:'真机环境',layer:'independent',status:'NOT_TESTED',pass:false,
     detail:'桌面证据不替代真机',reasons:['NOT_TESTED']}];
  /* 9.0.14 必需集按实际工作定：build 节点非可选（旧计划无 optional 标记
   * 视为必需，防伪造计划绕过）或已实际打包/有 build 证据时，build+
   * apk_artifact+install+launch 全必需（apk_artifact 不可省）；
   * 纯写文件只必需 model+tool+file。验证器本身不放宽。 */
  var nodes=(task&&task.plan&&task.plan.nodes)||[];
  var buildNode=nodes.filter(function(n){return n.id==='build'})[0];
  var buildRequired=!!(buildNode&&!buildNode.optional)||(b.packs>0)||
    anyOf('build')||anyOf('apk_artifact');
  var fileRequired=anyOf('file')||
    nodes.some(function(n){return ['modify','manifest','dex','script'].indexOf(n.id)>=0&&
      n.status&&n.status!=='pending'});
  var required=checks.slice(0,2);
  if(fileRequired||buildRequired)required.push(checks[2]);
  if(buildRequired)required=required.concat(checks.slice(3,7));
  var missing=required.filter(function(c){return !c.pass}).map(function(c){return c.name});
  var failed=required.filter(function(c){return c.status==='FAIL'}).map(function(c){return c.name});
  return{checks:checks,missing:missing,failed:failed,
    verdict:failed.length?'FAIL':missing.length?'UNKNOWN':'PASS',
    real:required.filter(function(c){return c.pass}).map(function(c){return c.name}),
    unverified:missing.concat(['真机环境（桌面证据不替代）'])}}

/* 汇总前异步独立复核：文件/产物/日志走 Java evidenceFingerprint
 * （实际字节哈希+ZIP/签名真解析），安装/启动走 evidenceDeviceQuery
 * （PM+pid 实查）。复核不到/桥失败一律不注入 observed，汇总不 PASS。 */
function v9013ParseBridgeJson(r){
  r=String(r==null?'':r);if(r.indexOf('ERROR')===0)return null;
  var i=r.indexOf('{');if(i<0)return null;
  try{return JSON.parse(r.slice(i))}catch(e){return null}}
function v9013ReverifyTask(task,run){
  var ev=((task&&task.evidence)||[]).filter(function(e){return e&&e.schema===9013});
  var paths={},pkgs={};
  ev.forEach(function(e){
    if(e.evidenceType==='file'&&e.resource)paths[e.resource]=1;
    if(e.evidenceType==='apk_artifact'&&e.resource)paths[e.resource]=1;
    if(e.evidenceType==='build'){if(e.artifactPath)paths[e.artifactPath]=1;
      if(e.logPath&&!/^tool:/.test(e.logPath))paths[e.logPath]=1}
    if((e.evidenceType==='install'||e.evidenceType==='launch')&&e.packageName)
      pkgs[e.packageName]=1});
  var observed={},observedDevice={},chain=Promise.resolve();
  Object.keys(paths).forEach(function(path){chain=chain.then(function(){
    if(typeof bridgeCall!=='function')return;
    return bridgeCall('evidenceFingerprint',[path],run).then(function(r){
      var o=v9013ParseBridgeJson(r);
      if(o)observed[path]=o;
    },function(){})})});
  Object.keys(pkgs).forEach(function(pkg){chain=chain.then(function(){
    if(typeof bridgeCall!=='function')return;
    return bridgeCall('evidenceDeviceQuery',[pkg],run).then(function(r){
      var o=v9013ParseBridgeJson(r);
      if(o)observedDevice[pkg]=o;
    },function(){})})});
  return chain.then(function(){
    return v9SeqEvidenceSummary(task,
      {observed:observed,observedDevice:observedDevice})})}

/* FinalReport/EvidenceGate 接异步复核（Eva P1-1）：同步报告只作
 * 未复核口径（不 PASS），gate 先降档显示再异步复核定稿。 */
var _v9013FinalReport=v9SeqFinalReport;
v9SeqFinalReport=function(task,summary){
  if(!summary)return _v9013FinalReport(task);
  return '【v9证据验收】'+summary.verdict+'（独立复核后）\n已真实验证：'
    +(summary.real.join('、')||'无')
    +'\n未验证：'+summary.unverified.join('、')
    +'\n模型：'+(((task&&task.models)||[]).map(function(m){
      return m.model+':'+m.status}).join('；')||'无记录')
    +'\n产物：'+(((task&&task.build)&&task.build.artifact)||'无')};
var _v9013EvidenceGate=v9SeqEvidenceGate;
v9SeqEvidenceGate=function(run){
  var t=run&&run.v9taskId&&v9SeqGet(run.v9taskId);if(!t)return Promise.resolve('');
  if(run.statusEl&&/✅/.test(run.statusEl.textContent))
    run.statusEl.textContent='⏳ Agent 已答完，证据独立复核中（未定稿不标全部完成）';
  return v9013ReverifyTask(t,run).then(function(summary){
    var rep=v9SeqFinalReport(t,summary);
    t.finalReport=rep;t.evidenceVerdict=summary.verdict;
    /* 9.0.14 终态定稿：证据结论+闭环+工具档位+计划节点 -> 任务终态，
     * 两套任务状态同判同落；事务提交/任务完成/结果交付三事件分别记录。 */
    /* PAUSED（保留断点）/CANCELLED/FAILED 已由收尾定状态，证据门只出报告不定稿 */
    if(['PAUSED','CANCELLED','FAILED','VERIFIED','PARTIAL','UNVERIFIED','NEEDS_RECOVERY'].indexOf(t.status)>=0){
      v9SeqPut(t);return rep}
    var fin=(typeof v9014FinalState==='function')?v9014FinalState({
      discard:run.discard,keep:false,clFailed:run.clFailed,
      clResult:run.clResult,evidenceVerdict:summary.verdict,
      toolTiers:((typeof v9014RunToolTiers==='function')?v9014RunToolTiers(run):[])
        .concat(((run.cl&&run.cl.mods)||[]).map(function(m){return m.tier||'unverified'})),
      planNodes:((t.plan&&t.plan.nodes)||[]).map(function(n){
        return (n.id==='test'&&t.build&&t.build.packs>0)
          ?Object.assign({},n,{optional:false}):n}),
      hasMods:!!(run.cl&&run.cl.mods&&run.cl.mods.length),
      needsRecovery:t.recovery==='NEEDS_RECOVERY'||
        (run.v9backups||[]).some(function(b){return b.state==='needs_recovery'}),
      needsRecoveryReason:'备份/事务存在不确定副作用，须先核查'}):
      {status:'UNVERIFIED',reason:'状态模块缺失'};
    if(t.status==='VERIFYING'||t.status==='RUNNING'||t.status==='PAUSED')
      v9SeqMove(t,fin.status,fin.reason,'evidence:'+summary.verdict);
    t.finalState=fin.status;t.finalReason=fin.reason;
    t.deliveredAt=Date.now();v9SeqPut(t);
    if(typeof ltMove==='function'&&run.taskId){
      if(run.ltStatus==='WAITING_TOOL'||run.ltStatus==='RECOVERING')ltMove(run,'RUNNING');
      if(run.ltStatus==='VERIFYING'||run.ltStatus==='RUNNING')
        ltMove(run,fin.status,fin.reason,'evidence:'+summary.verdict);
      if(typeof ltNote==='function'){
        ltNote(run,'journal',{event:'TASK_FINAL',detail:fin.status+' '+fin.reason});
        ltNote(run,'journal',{event:'RESULT_DELIVERED',
          detail:'证据 '+summary.verdict+' 终态 '+fin.status});
        ltNote(run,'update',{current_step:fin.status+' '+fin.reason,
          error:fin.status==='VERIFIED'?'':fin.reason,
          report:((run.clReportText||'')+'\n\n## 任务终态（9.0.14）\n'+fin.status
            +'：'+fin.reason+'\n证据结论：'+summary.verdict
            +'（事务提交/任务完成/结果交付分别记录，见 journal）'
            +'\n\n## 模型的最后回复（未经核实）\n'
            +String(run.clFinalText||'')).slice(0,30000)})}}
    if(run.statusEl)
      run.statusEl.textContent=fin.status==='VERIFIED'
        ?'✅ Agent 完成（证据独立复核 PASS，真机仍未验）'
        :'⚠️ Agent 已答完，终态 '+fin.status+'（'+fin.reason+'）';
    /* PARTIAL/UNVERIFIED/NEEDS_RECOVERY 保留断点可继续（不冒充完成清掉） */
    if(['PARTIAL','UNVERIFIED','NEEDS_RECOVERY'].indexOf(fin.status)>=0&&
       typeof persistPendingTask==='function'&&typeof pendingTask==='function'&&
       !pendingTask()&&!(typeof agentRun!=='undefined'&&agentRun))
      persistPendingTask({kind:'agent',agent:true,taskId:run.taskId||t.id,
        text:run.text||t.goal||'',wsPath:run.snapWs||t.ws||'',
        startedAt:t.createdAt||Date.now(),endReason:fin.status+' '+fin.reason,
        endedAt:Date.now()});
    return rep},function(e){
    var rep='【v9证据验收】UNKNOWN（独立复核失败: '
      +String(e&&e.message||e)+'，不标全部完成）';
    t.finalReport=rep;t.evidenceVerdict='UNKNOWN';
    if(t.status==='VERIFYING')v9SeqMove(t,'UNVERIFIED','证据复核失败','evidence:UNKNOWN');
    t.finalState=t.status;v9SeqPut(t);
    if(typeof ltMove==='function'&&run.taskId&&run.ltStatus==='VERIFYING')
      ltMove(run,'UNVERIFIED','证据复核失败','evidence:UNKNOWN');
    if(run.statusEl)
      run.statusEl.textContent='⚠️ Agent 已答完，证据复核失败（不标全部完成）';
    return rep})};

/* ---- 生产端接线：工具成功后由本地代码生成结构化证据 ---- */
var _v9013ToolPost=v9SeqToolPost;
v9SeqToolPost=function(run,n,ok){
  var tier=(typeof v9014ToolTier==='function')?v9014ToolTier(ok):(typeof ok==='string'?ok:ok===true?'unverified':'failed');
  return _v9013ToolPost(run,n,tier).then(function(){
    var t=run&&run.v9taskId&&v9SeqGet(run.v9taskId);if(!t)return;
    /* 9.0.14: 只有 verified 工具生成 tool SUCCEEDED 证据；
     * partial/unverified/failed 不生成（文件证据仍按真实哈希记录供核查） */
    if(tier!=='verified'&&tier!=='partial'&&tier!=='unverified')return;
    if(tier!=='verified'){var _paths=(typeof v9SeqTxPaths==='function')?v9SeqTxPaths(n):[];
      if(!_paths.length)return}
    t.evidence=t.evidence||[];
    if(tier==='verified')t.evidence.push(v9013Evidence(run.v9taskId,n.name,'tool',
      {toolName:n.name,toolStatus:'SUCCEEDED',producer:'local_tool',
       verificationMethod:'local_tool_result',resource:n.name,
       summary:n.name+' 本地工具结果成功'}));
    /* 文本写工具：备份内容(before)+复读内容(after)本地算 SHA-256；
     * observedValue 不自填，汇总时独立复读注入才算数 */
    var paths=(typeof v9SeqTxPaths==='function')?v9SeqTxPaths(n):[];
    var chain=Promise.resolve();
    paths.forEach(function(path){chain=chain.then(function(){
      var bk=(run.v9backups||[]).filter(function(x){return x.path===path}).slice(-1)[0];
      if(!bk||typeof bridgeCall!=='function')return;
      return bridgeCall('readFile',[path],run).then(function(cur){
        cur=String(cur==null?'':cur);
        var exists=cur.indexOf('ERROR')!==0;
        /* 9.0.15 大文件/二进制：文本桥截断或读不了时走 Java 指纹实测，
         * 不再跳过文件证据（beforeHash 取 Java 备份真实 SHA-256） */
        if(!exists||(typeof bridgeTextTruncated==='function'&&bridgeTextTruncated(cur))){
          return bridgeCall('evidenceFingerprint',[path],run).then(function(fp){
            var o=null;try{o=JSON.parse(String(fp))}catch(e){}
            if(!o)return;
            t.evidence.push(v9013Evidence(run.v9taskId,n.name,'file',{
              transactionId:bk.txId||'',resource:path,producer:'local_tool',
              verificationMethod:'local_sha256_reread',
              beforeExists:!!bk.exists,
              beforeHash:bk.exists?((bk.sha256&&bk.sha256.length===64)?bk.sha256:v9013Sha256Hex(bk.content||'')):null,
              beforeState:bk.exists?undefined:'absent',
              afterExists:!!o.exists,afterHash:o.exists?o.sha256:null,
              size:o.exists?o.size:0,observedValue:null,
              summary:'文件修改 '+path+'（Java 指纹）'}));
            v9SeqPut(t)},function(){})}
        var afterHash=exists?v9013Sha256Hex(cur):null;
        t.evidence.push(v9013Evidence(run.v9taskId,n.name,'file',{
          transactionId:bk.txId||'',resource:path,producer:'local_tool',
          verificationMethod:'local_sha256_reread',
          beforeExists:!!bk.exists,
          beforeHash:bk.exists?((bk.sha256&&bk.sha256.length===64)?bk.sha256:v9013Sha256Hex(bk.content||'')):null,
          beforeState:bk.exists?undefined:'absent',
          afterExists:exists,afterHash:afterHash,
          size:exists?v9013Utf8(cur).length:0,
          observedValue:null,
          summary:'文件修改 '+path}));
        v9SeqPut(t)},function(){})})});
    return chain.then(function(){v9SeqPut(t)})})};

/* 编译/安装/启动：只认 Java 桥结构化行与真实字段，缺字段记
 * UNVERIFIED 不合成、不从任意文本抓包名（Eva P1-5）。 */
var _v9013BuildObserve=v9SeqBuildObserve;
v9SeqBuildObserve=function(run,name,ok,text){
  var tier=(typeof v9014ToolTier==='function')?v9014ToolTier(ok):(typeof ok==='string'?ok:ok===true?'unverified':'failed');
  var r=_v9013BuildObserve(run,name,tier,text);
  var t=run&&run.v9taskId&&v9SeqGet(run.v9taskId);if(!t)return r;
  text=String(text||'');t.evidence=t.evidence||[];
  var textTier=(text.match(/\[状态:\s*(\w+)/)||[])[1]||'';
  if(textTier&&tier==='unverified')tier=textTier;
  if(name==='pack_apk'){
    var pm=text.match(/产物路径[:：]\s*(\S+)/),sm=text.match(/大小[:：]\s*(\d+)/),
        hm=text.match(/SHA-256[:：]\s*([0-9a-f]{64})/),
        lm=text.match(/构建日志[:：]\s*(\S+)/),
        cm=text.match(/证书 SHA-256 指纹[:：]\s*([0-9a-f:]+)/i);
    t.evidence.push(v9013Evidence(run.v9taskId,'build','build',{
      producer:'java_bridge',verificationMethod:'java_pack_verify',
      buildMode:'java_in_process',exitCode:null,
      buildStatus:textTier==='verified'?'verified':tier==='failed'?'failed':'',buildTask:'pack_apk',
      logPath:lm?lm[1]:'',
      artifactPath:pm?pm[1]:'',artifactHash:hm?hm[1]:'',
      artifactSize:sm?+sm[1]:0,observedValue:null,
      resource:pm?pm[1]:'',summary:'打包 '+tier}));
    if(pm)t.evidence.push(v9013Evidence(run.v9taskId,'build','apk_artifact',{
      producer:'java_bridge',verificationMethod:'zip_and_signature_parse',
      resource:pm[1],size:sm?+sm[1]:0,afterHash:hm?hm[1]:'',
      observedValue:null,zipParseable:null,signatureParseable:null,
      certSha256:cm?cm[1]:'',
      summary:'APK 产物（ZIP/签名待 fingerprint 实测）'}));
  }
  if(name==='install_apk'||name==='launch_app'){
    var im=text.match(/设备安装结果[:：]\s*(SUCCESS|UNVERIFIED|FAILED)\s+包名=(\S+)\s+versionCode=(\d+)/);
    var _op=(text.match(/operationId=(\S+)/)||[])[1]||'';
    var _done=(text.match(/doneAllowed=(true|false)/)||[])[1];
    var _arch=(text.match(/S5\.7结果归档: (\S+) sha256=([0-9a-f]{64})/)||[]);
    if(name==='install_apk')t.evidence.push(v9013Evidence(run.v9taskId,'install','install',{
      producer:'device',verificationMethod:'device_pm_result',
      deviceResult:im?im[1]:'UNVERIFIED',operationId:_op,
      doneAllowed:_done===undefined?null:_done==='true',
      archiveRef:_arch[1]||'',
      packageName:im?im[2]:'',versionCode:im?+im[3]:0,
      resource:im?im[2]:'',summary:'安装设备实查行'+(im?'':'缺失，未验证')}));
    var lm2=text.match(/设备启动结果[:：]\s*(SUCCESS|FAILED)\s+包名=(\S+)\s+pid=(\d+)/);
    if(lm2||name==='launch_app')
      t.evidence.push(v9013Evidence(run.v9taskId,'launch','launch',{
        producer:'device',verificationMethod:'device_probe',
        deviceResult:lm2?lm2[1]:'UNVERIFIED',operationId:_op,
        packageName:lm2?lm2[2]:'',pid:lm2?+lm2[3]:0,
        resource:lm2?lm2[2]:'',summary:'启动设备实查行'+(lm2?'':'缺失，未验证')}));
  }
  v9SeqPut(t);return r};

function v9SeqAudit9013(){
  var fns=['v9013Sha256Hex','v9013Evidence','v9013ValidateEvidence',
    'v9013ReverifyFile','v9013ReverifyTask','v9SeqEvidenceSummary','v9SeqEvidenceGate'];
  var missing=fns.filter(function(n){return typeof eval(n)!=='function'});
  return{version:V9013_VERSION,missing:missing,ok:!missing.length,
    gates:['声明与证据分离','结构化Evidence','本地SHA-256','白名单验证',
      'task/step/transaction绑定','结构化失败原因'],
    notTested:['真机安装启动证据','真实Magpie']}}

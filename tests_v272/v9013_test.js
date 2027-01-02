const assert=require('assert'),fs=require('fs'),vm=require('vm'),crypto=require('crypto');
let store={},files={'/ws/a.txt':'new-content'};
const sb={console,Date,Math,JSON,Promise,setTimeout,wsPath:'/ws',
 localStorage:{getItem:k=>store[k]||null,setItem:(k,v)=>store[k]=v},
 toolIsWrite:()=>true,confirm:()=>true,
 bridgeCall:(m,a)=>Promise.resolve(
   m==='readFile'?(a[0] in files?files[a[0]]:'ERROR: 文件不存在')
   :m==='evidenceFingerprint'?JSON.stringify(a[0] in files
     ?{exists:true,size:Buffer.byteLength(files[a[0]]),sha256:require('crypto').createHash('sha256').update(files[a[0]]).digest('hex'),zipParseable:false,signatureParseable:false,hasManifest:false,hasDex:false}
     :{exists:false,size:0,sha256:'',zipParseable:false,signatureParseable:false,hasManifest:false,hasDex:false})
   :m==='evidenceDeviceQuery'?JSON.stringify({exists:true,packageName:a[0],versionCode:170,pid:4242})
   :'OK'),
 aiRequest:o=>Promise.resolve({ok:true}),aiModelCfg:()=>({auto:true}),
 aiSelectModel:cfg=>({cfg,reason:'x'})};
vm.createContext(sb);
['v900.js','v901.js','v902.js','v903.js','v904.js','v905.js','v906.js','v907.js','v908.js','v909.js','v9013.js']
 .forEach(f=>vm.runInContext(fs.readFileSync(__dirname+'/../app/web/'+f,'utf8'),sb));
const sha=s=>crypto.createHash('sha256').update(s,'utf8').digest('hex');
// 本地 SHA-256 与 Node crypto 一致（含中文/空/长）
['','abc','中文证据✓','x'.repeat(5000)].forEach(s=>
  assert.strictEqual(sb.v9013Sha256Hex(s),sha(s),'sha256 '+s.slice(0,8)));
let n=0,r;const ok=(c,m)=>{assert(c,m);n++};
function fileEv(extra){return sb.v9013Evidence('t1','modify','file',Object.assign({
  transactionId:'tx1',resource:'/ws/a.txt',producer:'local_tool',
  verificationMethod:'local_sha256_reread',beforeExists:true,
  beforeHash:sha('old'),afterExists:true,afterHash:sha('new-content'),
  size:11,observedValue:sha('new-content')},extra||{}))}
// 正常结构化文件证据通过；verified 标签字段不参与
let ev=fileEv();ev.verificationStatus='VERIFIED';
ok(sb.v9013ValidateEvidence(ev,{taskId:'t1',transactionId:'tx1',
  observed:{'/ws/a.txt':sha('new-content')}}).ok,'valid file ev observed injected');
r=sb.v9013ValidateEvidence(ev,{taskId:'t1',transactionId:'tx1'});
ok(!r.ok&&r.reasons.includes('MISSING_OBSERVED_HASH'),'self-filled observed rejected');
// 伪造 verified 缺哈希拒绝
let fake=fileEv({afterHash:'',observedValue:null});fake.verificationStatus='VERIFIED';fake.verified=true;
r=sb.v9013ValidateEvidence(fake,{taskId:'t1'});
ok(!r.ok&&r.reasons.includes('MISSING_HASH'),'fake verified no hash');
// 错误哈希/观测不一致
r=sb.v9013ValidateEvidence(fileEv(),{taskId:'t1',observed:{'/ws/a.txt':sha('other')}});
ok(!r.ok&&r.reasons.includes('HASH_MISMATCH'),'hash mismatch');
// 模型自述 producer 拒绝
r=sb.v9013ValidateEvidence(fileEv({producer:'model_claim'}),{taskId:'t1'});
ok(!r.ok&&r.reasons.includes('CLAIM_ONLY'),'model claim');
// 其他 taskId 旧证据拒绝
r=sb.v9013ValidateEvidence(fileEv(),{taskId:'t2'});
ok(!r.ok&&r.reasons.includes('TASK_MISMATCH'),'task mismatch');
// 新建文件 before 伪造哈希拒绝；absent 正确通过
r=sb.v9013ValidateEvidence(fileEv({beforeExists:false,beforeHash:sha('x')}),{taskId:'t1'});
ok(!r.ok&&r.reasons.includes('FAKE_BEFORE_HASH'),'fake before hash');
ok(sb.v9013ValidateEvidence(fileEv({beforeExists:false,beforeHash:null,beforeState:'absent'}),
  {taskId:'t1',observed:{'/ws/a.txt':sha('new-content')}}).ok,'new file absent');
// 编译退出码非零但日志成功字样仍拒绝
let bev=sb.v9013Evidence('t1','build','build',{producer:'java_bridge',
  verificationMethod:'java_pack_verify',exitCode:1,buildTask:'pack_apk',
  logPath:'tool:pack_apk',artifactPath:'/o.apk',artifactHash:sha('apk'),
  observedValue:sha('apk'),summary:'BUILD SUCCESS'});
r=sb.v9013ValidateEvidence(bev,{taskId:'t1'});
ok(!r.ok&&r.reasons.includes('BUILD_EXIT_NONZERO'),'build exit nonzero');
// APK 不存在/缺产物
let aev=sb.v9013Evidence('t1','build','apk_artifact',{producer:'java_bridge',
  verificationMethod:'zip_and_signature_parse',resource:'/o.apk',size:0,
  afterHash:'',observedValue:null,zipParseable:false,signatureParseable:false});
r=sb.v9013ValidateEvidence(aev,{taskId:'t1'});
ok(!r.ok&&r.reasons.includes('ARTIFACT_MISSING'),'apk missing');
// 安装命令已发送不算成功；设备失败拒绝；SUCCESS+包名版本通过
function inst(dr){return sb.v9013Evidence('t1','install','install',{producer:'device',
  verificationMethod:'device_pm_result',deviceResult:dr,
  packageName:'com.x.y',versionCode:170,operationId:'op-1',observedPackage:'com.x.y',observedVersionCode:170})}
ok(!sb.v9013ValidateEvidence(inst('SENT'),{taskId:'t1'}).ok,'install sent');
ok(!sb.v9013ValidateEvidence(inst('FAILED'),{taskId:'t1'}).ok,'install failed');
ok(sb.v9013ValidateEvidence(inst('SUCCESS'),{taskId:'t1',
  observedDevice:{'com.x.y':{exists:true,packageName:'com.x.y',versionCode:170,pid:1}}}).ok,'install success observed device');
ok(!sb.v9013ValidateEvidence(inst('SUCCESS'),{taskId:'t1'}).ok,'install self-filled observed rejected');
// 旧式标签证据汇总不 PASS（假完成封堵）
let task={id:'t1',plan:{nodes:[{id:'build'}]},
  evidence:[{kind:'verified',summary:'pack 成功'},{kind:'modified',summary:'修改前备份 a',hash:'abc'}],
  models:[{model:'m',status:'SUCCEEDED'}],
  build:{packs:1,artifact:'/o.apk',installs:1,launches:1,state:'LAUNCH_PASSED'}};
let s=sb.v9SeqEvidenceSummary(task);
ok(s.verdict!=='PASS'&&s.missing.includes('文件修改备份/差异'),'legacy label no pass');
// 全结构化证据无独立复读汇总不 PASS（Eva P1-1 全伪造场景）
task.createdAt=Date.now()-60000;
task.evidence=[fileEv(),
  sb.v9013Evidence('t1','write_file','tool',{toolName:'write_file',toolStatus:'SUCCEEDED',
    producer:'local_tool',verificationMethod:'local_tool_result'}),
  sb.v9013Evidence('t1','build','build',{producer:'java_bridge',
    verificationMethod:'java_pack_verify',buildMode:'java_in_process',exitCode:null,
    buildStatus:'verified',buildTask:'pack_apk',logPath:'/ws/.ai/build_logs/1.log',
    artifactPath:'/o.apk',artifactHash:sha('apk')}),
  sb.v9013Evidence('t1','build','apk_artifact',{producer:'java_bridge',
    verificationMethod:'zip_and_signature_parse',resource:'/o.apk',size:3,
    afterHash:sha('apk'),zipParseable:true,signatureParseable:true}),
  inst('SUCCESS'),
  sb.v9013Evidence('t1','launch','launch',{producer:'device',
    verificationMethod:'device_probe',deviceResult:'SUCCESS',packageName:'com.x.y',operationId:'op-1'})];
s=sb.v9SeqEvidenceSummary(task);
ok(s.verdict!=='PASS','no independent observed no pass '+s.verdict);
// 独立复读注入齐全才 PASS；apk 必查、step/tx/时效绑定
let obsCtx={transactionIds:['tx1'],
  observed:{'/ws/a.txt':sha('new-content'),'/ws/.ai/build_logs/1.log':sha('log'),
    '/o.apk':{exists:true,size:3,sha256:sha('apk'),zipParseable:true,
      signatureParseable:true,hasManifest:true,hasDex:true}},
  observedDevice:{'com.x.y':{exists:true,packageName:'com.x.y',versionCode:170,pid:4242}}};
s=sb.v9SeqEvidenceSummary(task,obsCtx);
assert.strictEqual(s.verdict,'PASS',JSON.stringify(s.checks));n++;
let noApk=Object.assign({},task,{evidence:task.evidence.filter(e=>e.evidenceType!=='apk_artifact')});
ok(sb.v9SeqEvidenceSummary(noApk,obsCtx).verdict!=='PASS','apk artifact required');
let wrongTx=JSON.parse(JSON.stringify(task));wrongTx.evidence[0].transactionId='tx-other';
ok(sb.v9SeqEvidenceSummary(wrongTx,obsCtx).verdict!=='PASS','wrong tx rejected');
let wrongStep=JSON.parse(JSON.stringify(task));wrongStep.evidence[2].stepId='whatever';
ok(sb.v9SeqEvidenceSummary(wrongStep,obsCtx).verdict!=='PASS','wrong step rejected');
let stale=JSON.parse(JSON.stringify(task));stale.evidence.forEach(e=>e.timestamp=Date.now()-365*864e5);
ok(sb.v9SeqEvidenceSummary(stale,obsCtx).verdict!=='PASS','stale 1y rejected');
ok(!sb.v9013ValidateEvidence(stale.evidence[0],{taskId:'t1',
  observed:{'/ws/a.txt':sha('new-content')}}).ok,'stale validator rejected');
let noTx=fileEv({transactionId:''});
r=sb.v9013ValidateEvidence(noTx,{taskId:'t1',observed:{'/ws/a.txt':sha('new-content')}});
ok(!r.ok&&r.reasons.includes('MISSING_TRANSACTION_ID'),'file tx required');
(async()=>{
  // 独立复核：文件未改通过，外部修改后 HASH_MISMATCH，删除后 FILE_NOT_FOUND
  ok((await sb.v9013ReverifyFile(fileEv())).ok,'reverify ok');
  files['/ws/a.txt']='tampered';
  r=await sb.v9013ReverifyFile(fileEv());
  ok(!r.ok&&r.reasons.includes('HASH_MISMATCH'),'reverify external modify');
  delete files['/ws/a.txt'];
  r=await sb.v9013ReverifyFile(fileEv());
  ok(!r.ok&&r.reasons.includes('FILE_NOT_FOUND'),'reverify deleted');
  // 生产接线：ToolPost 生成结构化 tool+file 证据（before/after 真哈希）
  store.apkstudio_v9_tasks=JSON.stringify([{id:'t9',status:'RUNNING',evidence:[],plan:{nodes:[{id:'build'}]}}]);
  files['/ws/a.txt']='after-text';
  let run={v9taskId:'t9',v9backups:[{path:'/ws/a.txt',exists:true,content:'before-text',txId:'tx9',state:'committed'}]};
  await sb.v9SeqToolPost(run,{name:'write_file',args:{path:'/ws/a.txt'}},'verified');
  let evs=sb.v9SeqGet('t9').evidence;
  let fe=evs.find(e=>e.evidenceType==='file');
  ok(fe&&fe.beforeHash===sha('before-text')&&fe.afterHash===sha('after-text')
    &&fe.transactionId==='tx9','toolpost file evidence');
  ok(evs.some(e=>e.evidenceType==='tool'),'toolpost tool evidence');
  // BuildObserve：pack 真字段生成 build+apk 证据；install 缺版本不假报
  sb.v9SeqBuildObserve(run,'pack_apk','verified',
    '打包完成\n产物路径: /ws/out/mod.apk\n大小: 10 字节\nSHA-256: '+sha('apk'));
  evs=sb.v9SeqGet('t9').evidence;
  let bev2=evs.filter(e=>e.evidenceType==='build').pop();
  ok(bev2.exitCode===null&&bev2.logPath===''&&bev2.buildStatus==='',
    'pack no synthetic exit/log/status');
  ok(!sb.v9013ValidateEvidence(bev2,{taskId:'t9'}).ok,'pack build ev unverified without log');
  let aev2=evs.filter(e=>e.evidenceType==='apk_artifact').pop();
  ok(aev2.zipParseable===null&&aev2.signatureParseable===null
    &&!sb.v9013ValidateEvidence(aev2,{taskId:'t9'}).ok,'apk ev no synthetic zip/sig');
  // install 包名只认设备实查行，任意 dotted token 不抓
  sb.v9SeqBuildObserve(run,'install_apk','verified','安装成功 com.other.app versionCode=999 目标 com.real.app');
  let ie=sb.v9SeqGet('t9').evidence.filter(e=>e.evidenceType==='install').pop();
  ok(ie.packageName===''&&ie.deviceResult==='UNVERIFIED'
    &&!sb.v9013ValidateEvidence(ie,{taskId:'t9'}).ok,'install pkg not regex-grabbed');
  sb.v9SeqBuildObserve(run,'install_apk','verified',
    '设备安装结果: SUCCESS 包名=com.real.app versionCode=170\n设备启动结果: SUCCESS 包名=com.real.app pid=4242');
  ie=sb.v9SeqGet('t9').evidence.filter(e=>e.evidenceType==='install').pop();
  ok(ie.packageName==='com.real.app'&&ie.versionCode===170,'install device line parsed');
  ok(sb.v9SeqGet('t9').evidence.some(e=>e.evidenceType==='launch'&&e.pid===4242),'launch device line parsed');
  // 异步复核接线：ghost 文件证据复核后不 PASS
  let ghost={id:'tg',createdAt:Date.now()-1000,plan:{nodes:[{id:'build'}]},
    models:[{model:'m',status:'SUCCEEDED'}],build:{},
    evidence:[sb.v9013Evidence('tg','write_file','file',{transactionId:'txg',
      resource:'/ws/ghost.txt',producer:'local_tool',
      verificationMethod:'local_sha256_reread',beforeExists:true,beforeHash:sha('x'),
      afterExists:true,afterHash:sha('x'),size:1,observedValue:sha('x')})]};
  let gs=await sb.v9013ReverifyTask(ghost,run);
  ok(gs.verdict!=='PASS','reverify ghost no pass');
  ok(sb.v9SeqAudit9013().ok,'audit');
  console.log('V9013_PASS '+n);
})().catch(e=>{console.error(e);process.exit(1)});

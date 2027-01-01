/* v9.0.0 自主开发引擎核心（纯逻辑，可序列化，桌面可测）。
 * 任务图+13态状态机+三档自主+真实文件差异+证据账本+模型路由+旧数据迁移。
 * 不伪造真机/模型结果：证据分 executed/modified/built/verified/unverified/failed/user。 */
var V9_SCHEMA=9;
var V9_STATES=['CREATED','ANALYZING','PLANNING','WAITING_APPROVAL','RUNNING','PAUSING','PAUSED','RECOVERING','VERIFYING','SUCCEEDED','FAILED','CANCELLED','NEEDS_USER'];
var V9_TRANSITIONS={CREATED:['ANALYZING','CANCELLED','NEEDS_USER'],ANALYZING:['PLANNING','FAILED','CANCELLED','NEEDS_USER'],
 PLANNING:['WAITING_APPROVAL','RUNNING','FAILED','CANCELLED','NEEDS_USER'],WAITING_APPROVAL:['RUNNING','CANCELLED','NEEDS_USER'],
 RUNNING:['PAUSING','VERIFYING','FAILED','CANCELLED','NEEDS_USER','RECOVERING'],PAUSING:['PAUSED','FAILED','CANCELLED'],
 PAUSED:['RUNNING','RECOVERING','CANCELLED'],RECOVERING:['RUNNING','PAUSED','FAILED','NEEDS_USER','CANCELLED'],
 VERIFYING:['SUCCEEDED','RUNNING','FAILED','NEEDS_USER'],SUCCEEDED:[],FAILED:['RECOVERING','CANCELLED'],CANCELLED:[],NEEDS_USER:['RUNNING','PAUSED','CANCELLED','FAILED']};
function v9Transition(task,to,reason){
 if(!task||V9_STATES.indexOf(task.status)<0)return {ok:false,error:'未知当前状态'};
 if(V9_STATES.indexOf(to)<0)return {ok:false,error:'未知目标状态 '+to};
 if(task.status===to)return {ok:true,status:to,noop:true};
 if((V9_TRANSITIONS[task.status]||[]).indexOf(to)<0)return {ok:false,error:'非法迁移 '+task.status+' -> '+to};
 task.history=task.history||[];task.history.push({from:task.status,to:to,at:Date.now(),reason:String(reason||'')});
 task.status=to;task.updatedAt=Date.now();return {ok:true,status:to}}
/* ---- 需求理解 ---- */
function v9Classify(goal){
 var g=String(goal||'');
 var kinds=[];if(/抓包|pcap|har|接口|域名/i.test(g))kinds.push('capture');
 if(/插件|hook|注入|lsposed/i.test(g))kinds.push('plugin');
 if(/脚本|python|shell|签到/i.test(g))kinds.push('script');
 if(/测试|真机|安装|启动|崩溃|logcat/i.test(g))kinds.push('test');
 if(/改|修改|替换|增加|删除|修复|开发|实现|打包/i.test(g))kinds.push('modify');
 if(/分析|查看|定位|为什么|报告/i.test(g))kinds.push('analyze');
 if(!kinds.length)kinds.push('analyze');
 var core=kinds.filter(function(k){return k!=='analyze'});
 return core.length>1?'mixed':(core[0]||'analyze')}
function v9Requirement(goal,inputs){
 var kinds=v9Classify(goal);
 return {goal:String(goal||''),kind:kinds,inputs:inputs||[],scope:'工作区内',forbidden:['覆盖原始APK','删除用户项目','改正式签名','明文泄露密钥'],
  outputs:['交付报告','证据账本'],acceptance:['构建或分析证据','测试结果如实标注','未验证项明示'],
  risks:/删除|覆盖|安装|签名|上传|系统/.test(String(goal))?'high':'normal',
  confirmPoints:/删除|覆盖|安装|签名|上传|系统/.test(String(goal))?['高风险操作执行前确认']:[]}}
/* ---- 任务图 ---- */
function v9Graph(nodes){
 var map={},errs=[];
 (nodes||[]).forEach(function(n){if(!n||!n.id)errs.push('节点缺id');else if(map[n.id])errs.push('节点重复 '+n.id);else map[n.id]=n});
 (nodes||[]).forEach(function(n){(n.deps||[]).forEach(function(d){if(!map[d])errs.push(n.id+' 依赖不存在 '+d)})});
 var state={},order=[];
 function visit(id,stack){if(state[id]===2)return;if(state[id]===1){errs.push('依赖成环 '+stack.concat(id).join('->'));return}
  state[id]=1;(map[id].deps||[]).forEach(function(d){if(map[d])visit(d,stack.concat(id))});state[id]=2;order.push(id)}
 Object.keys(map).forEach(function(id){visit(id,[])});
 return {ok:!errs.length,errors:errs,order:order,nodes:map}}
function v9Ready(graph,done,running,limit){
 done=done||{};running=running||{};limit=Math.max(1,limit||1);
 var out=[];var runningCount=Object.keys(running).filter(function(k){return running[k]}).length;
 for(var i=0;i<graph.order.length&&runningCount+out.length<limit;i++){var id=graph.order[i],n=graph.nodes[id];
  if(done[id]||running[id])continue;
  if((n.deps||[]).every(function(d){return done[d]}))out.push(id)}
 return out}
function v9PlanTemplate(goal){
 var req=v9Requirement(goal);var nodes=[
  {id:'survey',title:'项目勘察',deps:[],risk:'low',verify:'项目地图/哈希'},
  {id:'plan',title:'任务规划',deps:['survey'],risk:'low',verify:'计划含验证与回滚'},
  {id:'snapshot',title:'修改前快照',deps:['plan'],risk:'low',verify:'快照可回滚'}];
 if(req.kind==='analyze'||req.kind==='capture')nodes.push({id:'analyze',title:'分析取证',deps:['plan'],risk:'low',verify:'结论引用证据'});
 else{nodes.push({id:'modify',title:'事务化修改',deps:['snapshot'],risk:req.risks,verify:'真实文件差异+哈希'});
  nodes.push({id:'build',title:'构建校验',deps:['modify'],risk:'normal',verify:'产物哈希/签名区分'});
  nodes.push({id:'test',title:'测试验收',deps:['build'],risk:'normal',verify:'通过/失败/未执行分开'})}
 nodes.push({id:'review',title:'独立审查',deps:[nodes[nodes.length-1].id],risk:'low',verify:'审查模型与开发模型分开记录'});
 nodes.push({id:'deliver',title:'交付报告',deps:['review'],risk:'low',verify:'证据账本完整'});
 return {requirement:req,graph:v9Graph(nodes),nodes:nodes}}
/* ---- 三档自主：危险类永远确认，无无限制模式 ---- */
var V9_ALWAYS_CONFIRM={signing_key:1,overwrite_install:1,upload_external:1,delete_original:1,system_modify:1,delete_project:1};
function v9Autonomy(level,action){
 if(V9_ALWAYS_CONFIRM[action])return {allow:false,needConfirm:true,reason:'危险操作永远需明确授权'};
 if(level==='assist')return {allow:false,needConfirm:true,reason:'辅助档关键步骤询问'};
 if(level==='high')return {allow:true,needConfirm:false,reason:'高自主预授权沙箱内'};
 return {allow:true,needConfirm:false,reason:'自主档普通操作自动，高风险询问'}}
/* ---- 真实文件差异（快照清单对比，不靠命令文本） ---- */
function v9FileDiff(before,after){
 before=before||{};after=after||{};var added=[],modified=[],deleted=[],renamed=[];
 var deletedByHash={};
 Object.keys(before).forEach(function(p){if(!(p in after)){deleted.push(p);var h=before[p].sha256;if(h)(deletedByHash[h]=deletedByHash[h]||[]).push(p)}});
 Object.keys(after).forEach(function(p){
  if(!(p in before)){var h=after[p].sha256;
   if(h&&deletedByHash[h]&&deletedByHash[h].length){var from=deletedByHash[h].shift();
    renamed.push({from:from,to:p,sha256:h});deleted.splice(deleted.indexOf(from),1)}
   else added.push(p)}
  else if(before[p].sha256!==after[p].sha256||before[p].size!==after[p].size)
   modified.push({path:p,beforeSha:before[p].sha256||'',afterSha:after[p].sha256||'',beforeSize:before[p].size,afterSize:after[p].size})});
 return {added:added.sort(),modified:modified,deleted:deleted.sort(),renamed:renamed,
  total:added.length+modified.length+deleted.length+renamed.length}}
function v9TestGuardDiff(diff){
 var hits=[];function isTest(p){return /(^|\/)(tests?|androidTest|__tests__)(\/|$)|(^|\/)src\/(test|androidTest)\//.test(p)||/(Test|Tests|_test|\.test|\.spec)\.(java|kt|js|ts|py|sh)$/.test(p)}
 (diff.added||[]).forEach(function(p){if(isTest(p))hits.push('新增测试 '+p)});
 (diff.deleted||[]).forEach(function(p){if(isTest(p))hits.push('删除测试 '+p)});
 (diff.modified||[]).forEach(function(m){if(isTest(m.path))hits.push('修改测试 '+m.path)});
 (diff.renamed||[]).forEach(function(r){if(isTest(r.from)||isTest(r.to))hits.push('重命名测试 '+r.from+' -> '+r.to)});
 return {ok:!hits.length,hits:hits,needAuth:hits.length>0}}
/* 路径穿越阻断 */
function v9SafeRel(p){
 p=String(p||'').replace(/\\/g,'/');
 if(!p||p[0]==='/'||/^[a-zA-Z]:/.test(p))return null;
 var parts=p.split('/'),out=[];
 for(var i=0;i<parts.length;i++){var s=parts[i];if(!s||s==='.')continue;if(s==='..'){if(!out.length)return null;out.pop()}else out.push(s)}
 return out.join('/')||null}
/* ---- 证据账本与交付判定 ---- */
var V9_EVIDENCE_KINDS=['executed','modified','built','verified','unverified','failed','user'];
function v9Evidence(taskId,nodeId,toolCallId,kind,summary,extra){
 extra=extra||{};
 return {evidenceId:'ev-'+Date.now().toString(36)+'-'+Math.floor(Math.random()*1e6).toString(36),
  taskId:taskId||'',nodeId:nodeId||'',toolCallId:toolCallId||'',
  kind:V9_EVIDENCE_KINDS.indexOf(kind)>=0?kind:'unverified',summary:String(summary||'').slice(0,500),
  inputHash:extra.inputHash||'',outputHash:extra.outputHash||'',files:extra.files||[],
  exitCode:extra.exitCode===undefined?null:extra.exitCode,at:Date.now(),durationMs:extra.durationMs||0,
  env:extra.env||'device',source:extra.source||'tool',verified:kind==='verified'}}
function v9Verdict(p0,p1,limitations){
 p0=p0||[];p1=p1||[];limitations=limitations||[];
 if(p0.some(function(x){return !x.pass}))return {verdict:'FAIL',reason:'P0未通过: '+p0.filter(function(x){return !x.pass}).map(function(x){return x.name}).join(',')};
 if(p1.some(function(x){return !x.pass})||limitations.length)return {verdict:'PASS WITH LIMITATIONS',limitations:limitations.concat(p1.filter(function(x){return !x.pass}).map(function(x){return x.name}))};
 return {verdict:'PASS',limitations:[]}}
/* ---- 模型路由：只用实测/用户配置能力，锁定不切换 ---- */
var V9_STAGE_CAPS={requirement:['text','longContext'],analysis:['text','longContext','code'],modify:['text','code','tools'],
 simple:['text'],crash:['text','reasoning'],review:['text','reasoning'],image:['text','image']};
function v9Route(stage,models,lockedId){
 models=models||[];
 if(lockedId){var locked=models.filter(function(m){return m.id===lockedId})[0];
  return locked?{model:locked,reason:'用户锁定，不擅自切换'}:{model:null,reason:'锁定模型不存在，不擅自切换'}}
 var need=V9_STAGE_CAPS[stage]||['text'];
 var scored=models.map(function(m){var caps=m.caps||{};var ok=need.every(function(c){return caps[c]===true});
  return {m:m,ok:ok,score:(m.successRate||0)*100-(m.errorRate||0)*100-(m.latencyMs||0)/1000+(m.priority||0)}})
  .filter(function(x){return x.ok}).sort(function(a,b){return b.score-a.score});
 return scored.length?{model:scored[0].m,reason:'按实测能力/成功率/延迟选 '+stage}:{model:null,reason:'无模型具备实测能力 '+need.join(',')}}
/* ---- 请求可靠性纯逻辑 ---- */
function v9RetryDelay(attempt,retryAfterSec,seed){
 if(retryAfterSec&&retryAfterSec>0)return Math.min(retryAfterSec*1000,120000);
 var base=Math.min(1000*Math.pow(2,attempt),30000);
 var jitter=((seed||7)*(attempt+3)*2654435761>>>0)%500;
 return base+jitter}
function v9ClassifyHttp(status,errText){
 if(status===429)return {kind:'rate_limit',retry:true};
 if(status>=500)return {kind:'server',retry:true};
 if(status===408||status===504)return {kind:'gateway_timeout',retry:true,unknown:true};
 if(status>=400)return {kind:'client',retry:false};
 if(/tls|ssl|certificate/i.test(String(errText)))return {kind:'tls',retry:false};
 if(/dns|resolve/i.test(String(errText)))return {kind:'dns',retry:true};
 if(/reset|econn/i.test(String(errText)))return {kind:'reset',retry:true,unknown:true};
 return {kind:'unknown',retry:false,unknown:true}}
function v9StreamComplete(finishReason,toolArgsJson){
 if(!finishReason)return {ok:false,error:'流式缺finish_reason，不完整响应不作最终答案'};
 if(toolArgsJson!==undefined){try{JSON.parse(toolArgsJson)}catch(e){return {ok:false,error:'工具参数不完整，禁止执行'}}}
 return {ok:true}}
/* ---- 脱敏与配置导出 ---- */
function v9Redact(text){
 return String(text||'')
  .replace(/(authorization\s*:\s*bearer\s+)[^\s"']+/gi,'$1***')
  .replace(/((?:api[_-]?key|cookie|token|password)\s*[:=]\s*)[^\s"',}]+/gi,'$1***')
  .replace(/\bsk-[A-Za-z0-9_-]{8,}\b/g,'sk-***')}
function v9ExportConfig(cfg){
 var copy=JSON.parse(JSON.stringify(cfg||{}));
 (function walk(o){if(!o||typeof o!=='object')return;Object.keys(o).forEach(function(k){
  if(/key|token|password|secret|cookie|authorization/i.test(k))o[k]='***';else walk(o[k])})})(copy);
 return copy}
/* ---- 脚本静态检查 ---- */
function v9ScriptCheck(code){
 var hits=[];var s=String(code||'');
 if(/\brm\s+-rf\s+\//.test(s))hits.push('递归删除根目录');
 if(/os\.system|subprocess|exec\(|eval\(/.test(s))hits.push('执行外部命令/动态代码，须沙箱限时运行');
 if(/https?:\/\//.test(s))hits.push('访问网络，须明示目标');
 if(/\.\.\//.test(s))hits.push('相对路径上跳，须路径校验');
 return {ok:!hits.length,hits:hits,needSandbox:true}}
/* ---- v8 检查点迁移：备份+失败回滚（纯函数，不动原对象） ---- */
function v9MigrateCheckpoint(old){
 if(!old||typeof old!=='object')return {ok:false,error:'旧检查点为空/损坏，保留原数据不覆盖'};
 var backup=JSON.parse(JSON.stringify(old));
 try{
  var next=JSON.parse(JSON.stringify(old));
  next.schemaVersion=V9_SCHEMA;next.migratedFrom=old.schemaVersion||8;
  next.status=(typeof v9014MigrateTaskStatus==='function')?v9014MigrateTaskStatus(old.status):(old.status==='failed'?'FAILED':(old.status==='done'||old.status==='SUCCEEDED')?'UNVERIFIED':'NEEDS_RECOVERY'); /* 9.0.14: done/SUCCEEDED 无证据->UNVERIFIED，未知->NEEDS_RECOVERY */
  next.nodes=old.nodes||[];next.evidence=old.evidence||[];next.history=old.history||[];
  next.autonomy=old.autonomy||'auto';
  if(JSON.stringify(next).length<2)throw new Error('迁移结果异常');
  return {ok:true,data:next,backup:backup}
 }catch(e){return {ok:false,error:String(e&&e.message||e),data:backup,backup:backup}}}
/* 非幂等防重复：结果未知先核对 */
function v9RecoveryDecision(step){
 if(!step)return {action:'skip',reason:'无步骤'};
 if(step.done&&step.idempotent)return {action:'skip',reason:'已完成幂等步骤'};
 if(step.done&&!step.idempotent)return {action:'verify',reason:'非幂等已完成，先核对实际状态'};
 if(step.unknown)return {action:'verify',reason:'结果未知，禁止盲目重试'};
 return {action:'run',reason:'未执行'}}
/* ---- UI：工具箱 v9 卡（自主档持久化+计划预览） ---- */
function v9InitUi(){
 if(typeof document==='undefined')return;
 var sel=document.getElementById('v9Autonomy');if(!sel)return;
 try{sel.value=localStorage.getItem('apkstudio_v9_autonomy')||'auto'}catch(e){}
 sel.onchange=function(){try{localStorage.setItem('apkstudio_v9_autonomy',sel.value)}catch(e){}
  var o=document.getElementById('v9Out');if(o)o.textContent='自主档已保存：'+sel.value+'（危险操作仍确认）'};
 var btn=document.getElementById('v9PlanBtn'),inp=document.getElementById('v9Goal'),out=document.getElementById('v9Out');
 if(btn&&inp&&out)btn.onclick=function(){
  var p=v9PlanTemplate(inp.value||'分析当前APK');
  out.textContent='类型 '+p.requirement.kind+' 风险 '+p.requirement.risks+'\n'+
   p.nodes.map(function(n,i){return (i+1)+'. '+n.title+'（依赖 '+(n.deps.join(',')||'无')+'，验收：'+n.verify+'）'}).join('\n')+
   '\n图校验 '+(p.graph.ok?'通过':'失败 '+p.graph.errors.join(';'))}}
if(typeof document!=='undefined'){if(document.readyState==='loading')document.addEventListener('DOMContentLoaded',v9InitUi);else v9InitUi()}

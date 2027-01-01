/* 9.0.7 证据验收：聚合模型/工具/文件/编译/安装/测试证据，缺证据不标全部完成。 */
function v9SeqEvidenceSummary(task){
 var ev=(task&&task.evidence)||[],models=(task&&task.models)||[],b=(task&&task.build)||{};
 function has(re){return ev.some(function(e){return re.test(e.summary||'')&&e.kind!=='failed'})}
 var checks=[
  {name:'模型请求记录',pass:models.length>0,detail:models.length+' 次'},
  {name:'工具调用记录',pass:ev.length>0||(task&&task.toolCount>0),detail:ev.length+' 条证据'},
  {name:'文件修改备份/差异',pass:has(/备份|修改/),detail:''},
  {name:'编译结果',pass:(b.packs||0)>0&&!!b.artifact,detail:b.artifact||'无产物'},
  {name:'安装结果',pass:(b.installs||0)>0,detail:(b.installs||0)+' 次'},
  {name:'启动/测试结果',pass:(b.launches||0)>0&&!(b.crashes>0),detail:(b.launches||0)+' 次启动'}];
 var isModify=task&&task.plan&&task.plan.nodes.some(function(n){return n.id==='build'});
 var required=isModify?checks:checks.slice(0,2);
 var missing=required.filter(function(c){return !c.pass}).map(function(c){return c.name});
 return{checks:checks,missing:missing,
  verdict:missing.length?'PASS WITH LIMITATIONS':'PASS',
  real:required.filter(function(c){return c.pass}).map(function(c){return c.name}),
  unverified:missing.concat(['真机环境（桌面证据不替代）'])}}
function v9SeqFinalReport(task){
 var s=v9SeqEvidenceSummary(task);
 return '【v9证据验收】'+s.verdict+'\n已真实验证：'+(s.real.join('、')||'无')+
  '\n未验证：'+s.unverified.join('、')+
  '\n模型：'+((task.models||[]).map(function(m){return m.model+':'+m.status}).join('；')||'无记录')+
  '\n产物：'+((task.build&&task.build.artifact)||'无')}
function v9SeqEvidenceGate(run){
 var t=run&&run.v9taskId&&v9SeqGet(run.v9taskId);if(!t)return'';
 var rep=v9SeqFinalReport(t);t.finalReport=rep;v9SeqPut(t);
 if(run.statusEl&&/✅/.test(run.statusEl.textContent)&&v9SeqEvidenceSummary(t).missing.length)
  run.statusEl.textContent='⚠️ Agent 已答完，证据不全（见v9证据验收，不标全部完成）';
 return rep}

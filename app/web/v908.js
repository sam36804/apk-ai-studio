/* 9.0.8 全系统集成定版：模块调用审计+兼容迁移+最终报告。 */
var V9_SEQ_MODULES=['v901核心接入','v902规划','v903工具','v904模型','v905恢复','v906编译测试','v907证据','v908集成'];
function v9SeqAudit(){
 var fns=['v9SeqStart','v9SeqPlanStart','v9SeqToolGate','v9SeqPickModel','v9SeqCheckpoint','v9SeqBuildObserve','v9SeqEvidenceSummary','v9SeqFinalReport'];
 var missing=fns.filter(function(n){return typeof globalThis!=='undefined'&&typeof globalThis[n]!=='function'&&typeof eval(n)!=='function'});
 return{modules:V9_SEQ_MODULES,missing:missing,ok:!missing.length,
  compat:'旧pendingTask/v8检查点迁移保留，任务状态统一13态',
  lifecycle:'重启RUNNING转PAUSED，暂停/恢复/取消接Agent',
  checks:['DexKit/Dexlib2/JADX复用现有工具','Magpie/CF走request.js','pack/install/launch复用现有桥']}}
function v9SeqIntegrationReport(task){
 var a=v9SeqAudit();
 return '【v9.0.8集成】模块 '+a.modules.join('→')+'\n审计 '+(a.ok?'通过':'缺 '+a.missing.join(','))+
  '\n'+(task?v9SeqFinalReport(task):'无任务')+
  '\n未验证：真机综合场景、真实Magpie、DexKit arm64（须真机证据，不冒充）'}
function v9SeqUiStatus(){
 var list=v9SeqLoad(),last=list[list.length-1];
 return last?('最近任务 '+last.id+' '+last.status+' '+(last.goal||'').slice(0,40)):'暂无v9任务'}

/* 9.0.4 多模型调度：注册表/能力/评分/复杂度选型/故障切换决策/用量统计。真实请求仍走request.js aiRequest(Magpie OpenAI兼容,流式+非流式,重试,fallback)。 */
function v9SeqModels(cfg){
 var list=(typeof parseModelLines==='function'&&typeof aiModelCfg==='function')?parseModelLines(aiModelCfg().text).models:[];
 var stats=(typeof aiModelStats==='function')?aiModelStats():{};
 if(cfg&&cfg.model&&!list.some(function(m){return m.id===cfg.model}))list.unshift({id:cfg.model,tags:[],ctx:0,caps:{}});
 return list.map(function(m){var s=stats[(cfg?cfg.baseUrl:'')+' '+m.id]||{};
  return{id:m.id,tags:m.tags||[],ctx:m.ctx||0,caps:Object.assign({},m.caps||{},s.caps||{}),
   ok:s.ok||0,fail:s.fail||0,latencyMs:s.latencyMs||0,cooldownUntil:s.cooldownUntil||0,
   score:(s.ok||0)*10-(s.fail||0)*15-(s.latencyMs||0)/1000}})}
function v9SeqComplexity(goal){var g=String(goal||'');var score=g.length/100+(/多|全部|完整|系统|重构/.test(g)?3:0)+(/崩溃|修复|编译|安装/.test(g)?2:0);
 return score>=4?'complex':score>=1.5?'normal':'simple'}
function v9SeqPickModel(cfg,goal,locked){
 var models=v9SeqModels(cfg).filter(function(m){return !(m.cooldownUntil>Date.now())});
 if(locked)return{model:locked,reason:'用户手动指定，不自动切换'};
 var kind=v9SeqComplexity(goal);
 var want=kind==='simple'?['fast']:kind==='complex'?['coding','reasoning','tools']:['tools','coding'];
 var cand=models.filter(function(m){return m.caps.tools!==false}).sort(function(a,b){
  function bonus(m){return want.reduce(function(s,w){return s+((m.tags.indexOf(w)>=0||m.caps[w])?20:0)},0)}
  return (b.score+bonus(b))-(a.score+bonus(a))});
 return cand.length?{model:cand[0].id,reason:kind+'任务按能力/标签/实测评分选',score:cand[0].score}:{model:cfg&&cfg.model,reason:'无候选，沿用当前'}}
function v9SeqFailover(cfg,failedModel,category){
 var cls=v9ClassifyHttp(category==='RATE_LIMIT'?429:category&&/TIMEOUT/.test(category)?504:500,'');
 var next=(typeof aiPickFallback==='function')?aiPickFallback(cfg,['tools'],[failedModel],0):null;
 return{retry:cls.retry,unknown:!!cls.unknown,next:next?next.model:null,
  reason:next?'故障切换到 '+next.model:'无可用备用模型，记录失败不假装切换'}}
function v9SeqModelUsage(run,rec){
 var t=run&&run.v9taskId&&v9SeqGet(run.v9taskId);if(!t||!rec.finishedAt)return;
 t.models=t.models||[];t.models.push({model:rec.model,status:rec.status,ms:rec.ms||0,category:rec.category||'',usage:rec.usage||null,at:Date.now()});
 t.evidence=t.evidence||[];t.evidence.push({kind:rec.status==='SUCCEEDED'?'executed':'failed',summary:'模型 '+rec.model+' '+rec.status,at:Date.now()});
 v9SeqPut(t)}
/* Key轮换（9.0.16）：多 Key 来自已保存配置，Key 存 Java Keystore 加密区；
 * 401/403/429 先切备用 Key（v9016PickSwitch），无备用才停下/退避。 */
function v9SeqKeyPolicy(status){if(status===401||status===403)return{action:'switch_key',reason:'Key失效，先切备用 Key，无备用停下提示更新'};
 if(status===429)return{action:'switch_key',reason:'限流，优先切备用 Key，其次切模型并遵守 Retry-After'};return{action:'retry',reason:'按分类重试'}}

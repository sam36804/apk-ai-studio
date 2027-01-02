/* v7.7.0 模型请求执行：记录、重试、换模型、诊断。传输在 AiHttpEngine，策略在 policy.js。 */
var aiNoEndMark={}; /* 本次启动内：流式从不给结束标记的模型，直接用非流式 */
var AI_LOG_MAX=120,aiLog=null,aiMetaById={},aiPhaseHandlers={};
var AI_PHASE_TEXT={CONNECT:'正在连接',WRITE:'正在发送',FIRST_BYTE:'等待首字节',BODY:'正在接收'};
window.__aiMeta=function(id,type,payload){
  if(type==='end'){aiMetaById[id]=payload;return}
  if(aiPhaseHandlers[id])aiPhaseHandlers[id](payload)};
function aiTakeMeta(id){var m=aiMetaById[id]||null;delete aiMetaById[id];delete aiPhaseHandlers[id];return m}

function aiRedact(t){
  return String(t||'').replace(/\bBearer\s+[^\s"',]+/gi,'Bearer ***')
    .replace(/\b(sk|ghp|gho|xox[a-z])[-_][A-Za-z0-9_\-]{6,}/g,'$1-***')
    .replace(/("?(?:api[_-]?key|authorization|cookie|token|password|secret)"?\s*[:=]\s*"?)[^\s"',}]+/gi,'$1***')}
/* 上次进程没写完的记录结果不明，标 UNKNOWN，不猜成功或失败 */
function aiLogAll(){
  if(aiLog)return aiLog;
  var v=lsJson('apkstudio_ai_log',[]);aiLog=Array.isArray(v)?v.filter(isObj):[];
  aiLog.forEach(function(r){if(['CREATED','QUEUED','SENDING','STREAMING'].indexOf(r.status)>=0)r.status='UNKNOWN'});
  return aiLog}
function aiLogSave(){aiLog=aiLogAll().slice(-AI_LOG_MAX);lsSet('apkstudio_ai_log',JSON.stringify(aiLog))}
function aiRecordStart(o){
  var r={requestId:'rq'+Date.now().toString(36)+(++seq),taskId:o.taskId||'',stepId:o.stepId||'',
    gateway:String(o.cfg.baseUrl).replace(/^(https?:\/\/)[^\/@]*@/,'$1').split('?')[0],
    endpointId:(typeof v9016EndpointId==='function')?v9016EndpointId(o.cfg.baseUrl):'',
    authRef:(typeof v9016AuthRef==='function')?v9016AuthRef(o.cfg):'ai',
    keyMask:(typeof v9016KeyMask==='function')?v9016KeyMask(o.cfg.key):'****',
    logicalId:o.logicalId||'',idempotencyKey:o.idempotencyKey||o.logicalId||'',
    model:o.cfg.model,mode:o.mode,attempt:o.attempt,status:'SENDING',createdAt:Date.now(),
    timeouts:o.timeouts,inputSummary:o.inputSummary||''};
  /* 10.0.0 生命周期：CREATED 起，每阶段记时间 */
  if(typeof v917LifecycleInit==='function')v917LifecycleInit(r,r.createdAt);
  aiLogAll().push(r);aiLogSave();return r}
function aiRecordEnd(rec,r,cat){
  var m=r.meta||{},acc=r.acc||{};
  rec.finishedAt=Date.now();rec.ms=rec.finishedAt-rec.createdAt;
  rec.status=!cat?'SUCCEEDED':cat==='USER_CANCELLED'?(r.unconfirmed?'UNKNOWN':'CANCELLED')
    :/TIMEOUT|IDLE|DEADLINE/.test(cat)?'TIMED_OUT':'FAILED';
  rec.category=cat;rec.httpStatus=r.status||0;rec.retryable=!!(cat&&aiErrorInfo(cat)[1]);
  if(cat&&typeof v9016ClassifyFault==='function'){
    var _f=v9016ClassifyFault(cat,r.status,!!(r.acc&&(r.acc.content||(r.acc.toolCalls||[]).filter(Boolean).length)));
    rec.faultDomain=_f.domain;rec.faultAction=_f.action}
  /* 10.0.0 故障域细化（隧道/网关/供应商）+ 生命周期终态 + 心跳/重复DONE计数 */
  if(typeof v917FaultDomain==='function')
    rec.faultDomain917=v917FaultDomain(cat,r.status);
  if(typeof v917LifecycleTo==='function'){
    if(!cat&&rec.lifecycle==='WAITING_FIRST_BYTE')
      v917LifecycleTo(rec,'STREAMING',rec.finishedAt);
    v917LifecycleTo(rec,v917TerminalFor(cat,r.cancelled),rec.finishedAt,cat)}
  if(acc.heartbeats)rec.heartbeats=acc.heartbeats;
  if(acc.dupDone||acc.postDone){rec.dupDone=acc.dupDone||0;rec.postDone=acc.postDone||0}
  if(acc.bufferOverflow)rec.bufferOverflow=true;
  rec.complete=!cat;rec.phase=m.phase||'';rec.ttfbMs=m.firstByteMs;
  rec.bytes=m.bytes;rec.events=m.events;rec.traceId=m['x-request-id']||m['cf-ray']||'';
  rec.outputSummary='正文 '+(acc.content||'').length+' 字，工具调用 '+(acc.toolCalls||[]).filter(Boolean).length+' 个';
  if(acc.usage)rec.usage=acc.usage;
  if(cat&&lsGet('apkstudio_ai_log_detail')==='1')rec.detail=aiRedact(String(r.body||'').slice(0,500));
  aiLogSave()}
function aiLogText(n){
  return aiLogAll().slice(-(n||40)).map(function(r){
    return new Date(r.createdAt).toLocaleString()+' '+r.requestId+' '+r.model+' '+r.mode+
      ' 第'+r.attempt+'次 '+r.status+(r.category?' '+r.category:'')+' HTTP '+(r.httpStatus||0)+
      ' '+(r.ms||0)+'ms'+(r.ttfbMs>=0?' 首字节 '+r.ttfbMs+'ms':'')+(r.bytes>=0?' '+r.bytes+'B/'+r.events+'事件':'')+
      (r.phase?' 断在 '+r.phase:'')+(r.traceId?' trace='+r.traceId:'')+(r.switchedTo?' 切到 '+r.switchedTo:'')+
      (r.keyMask?' Key '+r.keyMask:'')+(r.faultDomain?' 故障域 '+r.faultDomain:'')+
      (r.taskId?' 任务 '+r.taskId+'/'+r.stepId:'')+(r.detail?'\n    '+r.detail:'')}).join('\n')}

function aiLogUi(){showPre('aiLogOut',aiLogText(40)||'还没有请求记录')}
function aiLogDetailUi(on){lsSet('apkstudio_ai_log_detail',on?'1':'0');toast(on?'已记录失败响应片段（自动去掉密钥）':'已关闭详细记录')}

function aiHeaders(cfg){return {'Content-Type':'application/json','Authorization':'Bearer '+cfg.key}}
/* 断流后重新请求时告诉模型：上次没答完、没有执行工具。不声称接着原位置生成。 */
function aiResumeNote(partial){
  return '【系统】你上一条回复在传输中断开，没有完成，其中的工具调用一个都没有执行。'+
    (partial?'已收到的文字如下，仅供参考：\n'+summarizeToolText(partial,2000)+'\n':'')+
    '请根据上文已完成的步骤，重新给出这一步的完整回复。'}

/* o: {cfg, messages(cfg), tools, limit, taskId, stepId, stopped(), onStatus(text), onDelta(acc),
 *     onId, registerCancel, wait(fn,ms), beforeSwitch(from,to)}
 * plain=true 首次就用非流式；partial=上次断流已收到的文字
 * 返回 {ok, body, acc, category, text, cfg, attempts, cancelled, unconfirmed} */
/* 9.0.10: 统一调度入口兜底（v909.js 加载后以其实现覆盖；部分测试只载子集文件时不致 ReferenceError） */
function v9SeqAiRequest(o){var o2={};for(var k in o)if(k.indexOf('_v9')!==0)o2[k]=o[k];
 if(typeof v9SeqDispatch==='function'){var sel=v9SeqDispatch(o.cfg,o._v9goal||'',o._v9need||[]);
  if(o._v9run&&typeof v9SeqDispatchLog==='function')v9SeqDispatchLog(o._v9run,sel);o2.cfg=sel.cfg}
 return aiRequest(o2)}
function aiRequest(o){
  var cfg=o.cfg,t=aiTimeouts(),t0=Date.now(),tries=0,attempts=0,incomplete=0,partial=o.partial||'';
  /* 10.0.0 超时钳上限（不用数小时规避代理限制）；分段来源标记 */
  if(typeof v917TimeoutPlan==='function'){var _tp=v917TimeoutPlan(t);
    t={connectMs:_tp.connectMs,writeMs:_tp.writeMs,firstByteMs:_tp.firstByteMs,
      idleMs:_tp.idleMs,deadlineMs:_tp.deadlineMs}}
  var partialFromModel=partial?cfg.model:'',segments=[];
  if(partial)segments.push({model:cfg.model,chars:partial.length,complete:false});
  var autoSwitch=(typeof aiModelCfg==='function')?aiModelCfg().auto:true;
  function switchOk(kind){return typeof v917SwitchAllowed!=='function'||
    v917SwitchAllowed(kind,{autoSwitch:autoSwitch,manualModel:!!o.manualModel}).allowed}
  var tried=[cfg.model],plainBecause='',plain=!!o.plain||startPlain();
  /* 9.0.16: 逻辑请求幂等键跨重试/切换不变；已试通道集合防来回切 */
  var logicalId=o.idempotencyKey||('lr'+Date.now().toString(36)+(++seq));
  var triedChannels={keys:{},models:{},endpoints:{}};
  if(typeof v9016BreakerId==='function')triedChannels.keys[v9016BreakerId(cfg)]=1;
  function startPlain(){return !B.httpPostStream||!!aiNoEndMark[aiStatKey(cfg)]||aiModelCan(cfg,'stream')===false}
  function finish(r,cat){
    r.category=cat;r.cfg=cfg;r.attempts=attempts;r.ok=!cat;
    /* 10.0.0 分段标记：断流续接不冒充连续答案 */
    if(segments.length){r.segments=segments.concat(
      [{model:cfg.model,chars:(r.acc&&r.acc.content||'').length,complete:!cat}]);
      r.segmented=true;
      r.segmentMark=(typeof v917SegmentMark==='function')
        ?v917SegmentMark(segments[0].chars,partialFromModel,cfg.model):''}
    if(cat)r.text=aiErrorText(cat,r);
    return r}
  function send(){
    attempts++;
    var msgs=o.messages(cfg);
    if(partial)msgs=msgs.concat([{role:'user',content:aiResumeNote(partial)}]);
    var p={model:cfg.model,temperature:0,messages:msgs};
    if(o.tools){p.tools=o.tools;p.tool_choice='auto'}
    if(!plain)p.stream=true;
    var body=JSON.stringify(p);
    var rec=aiRecordStart({cfg:cfg,mode:plain?'NON_STREAM':'STREAM',attempt:attempts,taskId:o.taskId,stepId:o.stepId,logicalId:logicalId,
      timeouts:t,inputSummary:msgs.length+' 条消息，'+body.length+' 字'});
    if(o.onRecord)o.onRecord(rec);
    var opts={timeouts:t,registerCancel:o.registerCancel,onId:o.onId,
      onPhase:function(x){o.onStatus(AI_PHASE_TEXT[x]||x);
        /* 10.0.0 阶段入生命周期记录 */
        if(typeof v917LifecycleTo==='function'){
          var lc=v917PhaseToLifecycle(x);
          if(lc&&v917LifecycleTo(rec,lc))aiLogSave()}},
      onDelta:function(acc){if(rec.status!=='STREAMING'){rec.status='STREAMING';
        if(typeof v917LifecycleTo==='function'){
          if(rec.lifecycle==='CREATED')v917LifecycleTo(rec,'CONNECTING');
          if(rec.lifecycle==='CONNECTING')v917LifecycleTo(rec,'WAITING_FIRST_BYTE');
          v917LifecycleTo(rec,'STREAMING')}
        aiLogSave()}o.onDelta(acc)}};
    return (plain?httpPostTracked:httpStreamTracked)(aiChatUrl(cfg.baseUrl),aiHeaders(cfg),body,opts)
      .then(function(r){return settle(r,rec)})}
  function settle(r,rec){
    var cat=aiCategorize(r),info=aiErrorInfo(cat);
    aiRecordEnd(rec,r,cat);
    if(typeof v9016BreakerNote==='function'&&cat!=='USER_CANCELLED')
      v9016BreakerNote(cfg,!cat,cat,rec.ms);
    if(o.onRecord)o.onRecord(rec);
    if(!cat){
      var caps={};
      if(!plain)caps.stream=true;else if(plainBecause==='unsupported')caps.stream=false;
      if(plainBecause==='incomplete')aiNoEndMark[aiStatKey(cfg)]=true;
      if(r.acc&&r.acc.toolCalls&&r.acc.toolCalls.filter(Boolean).length)caps.tools=true;
      aiModelNote(cfg,{ok:true,latencyMs:rec.ms,caps:caps});
      return finish(r,'')}
    if(cat==='USER_CANCELLED'||o.stopped())return finish(r,'USER_CANCELLED');
    aiModelNote(cfg,{error:cat});
    if(r.acc&&r.acc.content)partial=r.acc.content;
    if(!plain&&!r.gotChunk&&[400,404,422].indexOf(r.status)>=0){
      plain=true;plainBecause='unsupported';o.onStatus('接口可能不支持流式，改非流式');return send()}
    if(cat==='STREAM_INCOMPLETE'&&++incomplete>=(o.limit?2:1)&&!plain){
      plain=true;plainBecause='incomplete';o.onStatus('流式两次没有结束标记，改非流式核对');return send()}
    /* 非流式更容易撞上网关时限；是为核对而切过来的就切回流式 */
    if(plainBecause==='incomplete'&&(cat==='CF_52X'||/TIMEOUT|DEADLINE/.test(cat))){plain=false;plainBecause=''}
    /* 9.0.16 故障归因切换：Key 故障立即切 Key（不等退避），
     * 已输出内容/工具调用不切换；limit=0 尊重用户不重试不切换。 */
    var partialOut=!!(r.acc&&(r.acc.content||(r.acc.toolCalls||[]).filter(Boolean).length));
    function doSwitch(pick,catForText){
      aiModelNote(cfg,{cooldownMs:300000});
      rec.switchedTo=pick.cfg.model;rec.switchedKind=pick.kind;
      rec.switchedKeyMask=(typeof v9016KeyMask==='function')?v9016KeyMask(pick.cfg.key):'';
      aiLogSave();
      if(o.beforeSwitch)o.beforeSwitch(cfg.model,pick.cfg.model,catForText);
      o.onStatus(pick.reason+'（'+pick.cfg.model+'）');
      cfg=pick.cfg;tried.push(cfg.model);
      if(typeof v9016BreakerId==='function')triedChannels.keys[v9016BreakerId(cfg)]=1;
      tries=0;incomplete=0;plainBecause='';plain=startPlain();
      return pause(500)}
    /* 10.0.0 429 带 Retry-After：先退避不立即切 Key 绕过限流 */
    var raEarly=aiRetryAfterMs((r.meta||{})['retry-after'],Date.now());
    var rl917=(cat==='HTTP_429'&&typeof v917RateLimitDecision==='function')
      ?v917RateLimitDecision(raEarly,0):null;
    if(rl917&&rl917.action==='stop'){o.onStatus(rl917.reason);return finish(r,cat)}
    if(o.limit>0&&!partialOut&&typeof v9016PickSwitch==='function'&&
       !(rl917&&rl917.action==='wait')){
      var fault16=v9016ClassifyFault(cat,r.status,false);
      if(fault16.action==='switch_key'){
        var needK=o.tools?['tools']:[];
        var pickK=v9016PickSwitch(cfg,cat,r.status,triedChannels,needK,0);
        /* 10.0.0 切 Key+模型时模型也变了，须自动切换授权 */
        if(pickK&&pickK.cfg.model!==cfg.model&&!switchOk('model'))pickK=null;
        if(pickK)return doSwitch(pickK,cat);
        /* 无备用 Key：401/403 停下明示，429 走原退避重试 */
        if(cat==='HTTP_401'||cat==='HTTP_403')return finish(r,cat);
      }
    }
    tries++;
    var ra=aiRetryAfterMs((r.meta||{})['retry-after'],Date.now());
    var d=aiRetryDelay(cat,tries,o.limit,ra,Date.now()-t0,Math.random());
    var cls909=(typeof v9SeqClassifyError==='function')?v9SeqClassifyError(cat,r.status,!!(r.acc&&r.acc.content)):null;
    if(cls909&&!cls909.switchable&&cls909.partial)o.onStatus(cls909.reason);
    if(o.limit>0&&info[2]&&switchOk('model')&&(!cls909||cls909.switchable)&&(tries>=2||d<0)&&Date.now()-t0<AI_BACKOFF.totalMs){
      var need=o.tools?['tools']:[],sent=o.messages(cfg);
      if(sent.some(function(m){return Array.isArray(m.content)}))need.push('vision');
      var next=aiPickFallback(cfg,need,tried,Math.round((sent.reduce(function(a,m){return a+msgSize(m)},0)+JSON.stringify(o.tools||[]).length)/2));
      if(next){
        aiModelNote(cfg,{cooldownMs:300000});
        rec.switchedTo=next.model;aiLogSave();
        if(o.beforeSwitch)o.beforeSwitch(cfg.model,next.model,cat);
        o.onStatus(aiErrorText(cat,r)+'，切换到 '+next.model);
        cfg=next;tried.push(cfg.model);tries=0;incomplete=0;
        plainBecause='';plain=startPlain();
        return pause(500)}}
    /* 同网关无备用模型时，端点/模型故障切到已保存配置的其它端点 */
    if(o.limit>0&&!partialOut&&typeof v9016PickSwitch==='function'&&
       (tries>=2||d<0)&&Date.now()-t0<AI_BACKOFF.totalMs){
      var pickE=v9016PickSwitch(cfg,cat,r.status,triedChannels,o.tools?['tools']:[],0);
      if(pickE&&(pickE.kind==='endpoint'||pickE.kind==='model')&&switchOk(pickE.kind))return doSwitch(pickE,cat);
    }
    if(d<0)return finish(r,cat);
    o.onStatus(aiErrorText(cat,r)+'，'+(d/1000).toFixed(1)+' 秒后第 '+tries+'/'+o.limit+' 次重试');
    return pause(d,cat)}
  function pause(ms,cat){return new Promise(function(res){
    o.wait(function(){
      if(o.stopped()){res(finish({cancelled:true,status:0,body:''},'USER_CANCELLED'));return}
      /* 10.0.0 网络/隧道故障恢复：单飞健康门（同端点并发只查一次），
       * 查完照常重试，不无限并发重连；健康检查失败不永久挡。 */
      var dom=(typeof v917FaultDomain==='function')?v917FaultDomain(cat,0):'';
      if((dom==='NETWORK'||dom==='TUNNEL')&&typeof v917HealthGate==='function'){
        o.onStatus('网络恢复健康检查中（单飞）…');
        v917HealthGate(cfg).then(function(h){
          o.onStatus(h.ok?'健康检查通过，继续重试'
            :'健康检查未通过（'+h.state+'），仍按退避重试');
          res(o.stopped()?finish({cancelled:true,status:0,body:''},'USER_CANCELLED'):send())});
        return}
      res(send())},ms)})}
  /* 熔断开路：有备用通道直接切，无备用 fail-fast 不打故障端点（防重试风暴）。
   * limit=0 或用户显式单次请求不拦截，尊重用户当次选择。 */
  if(o.limit>0&&typeof v9016BreakerState==='function'&&
     v9016BreakerState(cfg).state==='open'){
    var pickC=(typeof v9016PickAlternate==='function')
      ?v9016PickAlternate(cfg,triedChannels,o.tools?['tools']:[],0):null;
    if(pickC&&pickC.cfg.model!==cfg.model&&!switchOk(pickC.kind))pickC=null;
    if(pickC){
      o.onStatus('当前通道熔断中，切换到 '+pickC.cfg.model);
      cfg=pickC.cfg;tried.push(cfg.model);
      if(typeof v9016BreakerId==='function')triedChannels.keys[v9016BreakerId(cfg)]=1;
      plain=startPlain();
    }else{
      return Promise.resolve(finish({ok:false,status:0,body:'当前通道熔断中（最近错误 '+
        (v9016BreakerState(cfg).lastError||'未知')+'），冷却后自动半开探针；可在设置里看连接诊断或换配置'},
        'CIRCUIT_OPEN'));
    }
  }
  return send()}

/* ---- 模型列表与能力实测 ---- */
function aiModelsUrl(base){return String(base||'').trim().replace(/\/+$/,'').replace(/\/chat\/completions$/i,'')+'/models'}
function aiListModels(cfg){return new Promise(function(res){
  var id='cb'+(++seq);
  if(!B||!B.httpGet){res({error:'当前安装包没有查询接口'});return}
  aiCallbacks[id]=function(ok,status,body){
    var r={ok:ok,status:status,body:body,meta:aiTakeMeta(id)},d=null;
    try{d=JSON.parse(body)}catch(e){}
    if(!ok){res({error:aiErrorText(aiCategorize(r),r)});return}
    var list=d&&(Array.isArray(d.data)?d.data:Array.isArray(d.models)?d.models:null);
    if(!list){res({error:'返回内容里没有模型列表'});return}
    res({models:list.map(function(x){return typeof x==='string'?x:strOr(x&&(x.id||x.name))}).filter(Boolean)})};
  if(B.httpOptions)B.httpOptions(id,JSON.stringify({connectMs:15000,firstByteMs:30000,idleMs:30000,deadlineMs:60000}));
  B.httpGet(aiModelsUrl(cfg.baseUrl),JSON.stringify(aiHeaders(cfg)),id)})}
/* 只记录明确结果：限流、断网等失败不能说明能力缺失 */
function aiProbe(cfg){
  var url=aiChatUrl(cfg.baseUrl),h=aiHeaders(cfg),t=Object.assign(aiTimeouts(),{deadlineMs:120000}),out={};
  function body(x,ask){return JSON.stringify(Object.assign({model:cfg.model,messages:[{role:'user',content:ask||'只输出 JSON：{"ok":true}'}]},x))}
  function verdict(r,test){
    if([400,404,422].indexOf(r.status)>=0)return false;
    if(!r.ok)return undefined;
    return !!test(r)}
  var tool=[{type:'function',function:{name:'ping',description:'连通性测试',parameters:{type:'object',properties:{}}}}];
  return httpStreamTracked(url,h,body({stream:true}),{timeouts:t}).then(function(r){
    out.stream=verdict(r,function(){return !!(r.meta&&r.meta.sse)&&!r.incomplete});
    return httpPostTracked(url,h,body({tools:tool,tool_choice:'auto'},'请调用工具 ping。'),{timeouts:t})}).then(function(r){
    out.tools=verdict(r,function(){var c=aiChoiceOf(JSON.parse(r.body));return c.msg&&Array.isArray(c.msg.tool_calls)&&c.msg.tool_calls.length});
    return httpPostTracked(url,h,body({response_format:{type:'json_object'}}),{timeouts:t})}).then(function(r){
    out.json=verdict(r,function(){var c=aiChoiceOf(JSON.parse(r.body));try{return isObj(JSON.parse(aiTextOf(c.msg&&c.msg.content)))}catch(e){return false}});
    var caps={};Object.keys(out).forEach(function(k){if(out[k]!==undefined)caps[k]=out[k]});
    aiModelNote(cfg,{caps:caps});return out})}

/* ---- 设置页 ---- */
var AI_TIMEOUT_INPUTS={connectMs:'toConnect',firstByteMs:'toFirst',idleMs:'toIdle',deadlineMs:'toDeadline'};
function aiModelsUiLoad(){
  var mc=aiModelCfg(),t=aiTimeouts();
  $('aiModelList').value=mc.text;$('aiAutoSwitch').checked=mc.auto;$('aiByTask').checked=mc.byTask;
  $('aiLogDetail').checked=lsGet('apkstudio_ai_log_detail')==='1';
  Object.keys(AI_TIMEOUT_INPUTS).forEach(function(k){$(AI_TIMEOUT_INPUTS[k]).value=t[k]/1000})}
function aiModelsUiSave(){
  var text=$('aiModelList').value,p=parseModelLines(text);
  if(p.badLines.length){toast('第 '+p.badLines.join('、')+' 行格式不对，未保存');return}
  var ok=lsSet('apkstudio_ai_models',JSON.stringify({text:text,auto:$('aiAutoSwitch').checked,byTask:$('aiByTask').checked}));
  toast(ok?'已保存 '+p.models.length+' 个模型':'保存失败（存储不可用）')}
function aiTimeoutsUiSave(){
  var o={};
  for(var k in AI_TIMEOUT_INPUTS){
    var n=+$(AI_TIMEOUT_INPUTS[k]).value;
    if(!(n>=1&&n<=3600)){toast('时限须为 1 到 3600 秒，未保存');return}
    o[k]=n*1000}
  toast(lsSet('apkstudio_ai_timeouts',JSON.stringify(o))?'时限已保存，下次请求生效':'保存失败（存储不可用）')}
function aiModelsFetchUi(){
  var out=$('aiModelStatus');out.textContent='正在查询…';
  return aiListModels(aiConfig()).then(function(r){
    if(r.error){out.textContent='查询失败：'+r.error+'。可以手工填写。';return}
    var have=parseModelLines($('aiModelList').value).models.map(function(x){return x.id});
    out.innerHTML='网关提供 '+r.models.length+' 个模型，点选加入备用列表：<br>'+r.models.filter(function(id){return have.indexOf(id)<0})
      .map(function(id){return '<span class="badge" data-id="'+esc(id)+'" onclick="aiModelAdd(this)">'+esc(id)+'</span>'}).join('')})}
function aiModelAdd(el){
  var a=$('aiModelList');a.value=(a.value.trim()?a.value.trim()+'\n':'')+el.dataset.id;
  el.style.display='none'}
function aiProbeUi(){
  var out=$('aiModelStatus'),cfg=aiConfig();
  if(!aiConfigOk(cfg)){toast('先保存地址、模型和 Key');return}
  var ids=[cfg.model].concat(parseModelLines($('aiModelList').value).models.map(function(x){return x.id}))
    .filter(function(x,i,l){return l.indexOf(x)===i}),lines=[];
  return guardOnce('aiProbe',function(){
    return ids.reduce(function(p,id){return p.then(function(){
      out.textContent=lines.concat('正在实测 '+id+'…').join('\n');
      return aiProbe({baseUrl:cfg.baseUrl,key:cfg.key,model:id}).then(function(c){
        lines.push(id+'：'+[['stream','流式'],['tools','工具调用'],['json','JSON 输出']].map(function(x){
          return x[1]+(c[x[0]]===undefined?' 未测出':c[x[0]]?' 可用':' 不可用')}).join('，'))})})},Promise.resolve())
    .then(function(){out.textContent=lines.join('\n')})},'能力实测')}

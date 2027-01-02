/* 9.0.16 Magpie 多模型、多 Key、流式/非流式集成（任务书版本五）。
 * ProviderAdapter 层：endpoint/provider/model/capabilities/authRef/timeout/
 * priority 分开；Key 明文只在运行时 cfg 与 Java Keystore 加密区，日志/诊断/
 * 熔断台账只记 authRef + 末四位掩码。故障先归因再动作：Key 故障切 Key、
 * 模型故障切模型、端点故障切端点，不把所有故障都归咎于 Key。
 * 真实 Magpie/CF 隧道须真机+真实凭证验证，本层不冒充 LIVE 通过。 */
var V9016_VERSION='9.0.16';
var V9016_BREAKER_KEY='apkstudio_ai_breakers';
var V9016_BREAKER={threshold:3,windowMs:300000,baseOpenMs:60000,maxOpenMs:600000,keyOpenMs:600000};
var _v9016Probing={};

function v9016KeyMask(key){
  key=String(key||'').trim();
  if(!key)return '未配置';
  return '****'+key.slice(-4)}
/* 端点标识：去掉 userinfo 与 query（可能含令牌），只留 scheme://host/path */
function v9016EndpointId(baseUrl){
  var s=String(baseUrl||'').trim().replace(/^(https?:\/\/)[^\/@]*@/i,'$1').split('?')[0].split('#')[0];
  return s.replace(/\/+$/,'')}
function v9016AuthRef(cfg){
  if(cfg&&cfg._authRef)return String(cfg._authRef);
  if(cfg&&cfg._profile)return 'profile:'+cfg._profile;
  return 'ai'}
function v9016Adapter(cfg,priority){
  cfg=cfg||{};
  var caps={};
  ['stream','tools','json','vision'].forEach(function(c){
    caps[c]=(typeof aiModelCan==='function')?aiModelCan(cfg,c):undefined});
  return {provider:'magpie-openai-compatible',
    endpointId:v9016EndpointId(cfg.baseUrl),baseUrl:String(cfg.baseUrl||''),
    model:String(cfg.model||''),authRef:v9016AuthRef(cfg),
    keyMask:v9016KeyMask(cfg.key),profile:cfg._profile||'',
    capabilities:caps,
    context:(typeof aiModelContext==='function')?aiModelContext(cfg.model):0,
    timeouts:(typeof aiTimeouts==='function')?aiTimeouts():{},
    priority:(priority===undefined?(cfg._priority||0):priority)}}
/* 候选通道：当前配置 + 已保存配置（多 Key/多端点，Key 在加密区）+
 * 同网关备用模型。运行时 cfg 带 key 供发请求；持久化只存掩码。 */
function v9016Candidates(cfg){
  var out=[],seen={};
  function add(c,profile,priority){
    if(!c||!c.baseUrl||!c.model||!c.key)return;
    var id=v9016EndpointId(c.baseUrl)+'|'+c.model+'|'+String(c.key);
    if(seen[id])return;seen[id]=1;
    out.push({baseUrl:c.baseUrl,model:c.model,key:c.key,
      _profile:profile||'',_priority:priority||0,
      _authRef:profile?'profile:'+profile:'ai'})}
  add(cfg,cfg&&cfg._profile,0);
  if(typeof profiles==='function'){
    try{profiles().forEach(function(p,i){add(p,p.name,10+i)})}catch(e){}}
  if(cfg&&typeof parseModelLines==='function'&&typeof aiModelCfg==='function'){
    try{parseModelLines(aiModelCfg().text).models.forEach(function(m,i){
      add({baseUrl:cfg.baseUrl,model:m.id,key:cfg.key},cfg._profile,50+i)})}catch(e){}}
  return out}
/* 故障归因：domain=key/endpoint/model/request/partial/unknown。
 * action 决定下一步：switch_key/switch_model/switch_endpoint/retry/stop/partial。 */
function v9016ClassifyFault(cat,status,partialOut){
  cat=String(cat||'');status=+status||0;
  if(cat==='USER_CANCELLED')return{domain:'unknown',action:'stop',retryable:false,reason:'用户取消'};
  if(partialOut)return{domain:'partial',action:'partial',retryable:false,
    reason:'流式已输出内容/工具调用，不切模型从头续写，保存已输出标 PARTIAL/UNVERIFIED'};
  if(status===401||cat==='HTTP_401')return{domain:'key',action:'switch_key',retryable:false,reason:'认证失败，先换 Key，不归咎模型/端点'};
  if(status===403||cat==='HTTP_403')return{domain:'key',action:'switch_key',retryable:false,reason:'权限失败，先换 Key 核对，仍失败查网关策略'};
  if(status===429||cat==='HTTP_429')return{domain:'key',action:'switch_key',retryable:true,reason:'限流，优先换 Key，其次换模型，遵守 Retry-After'};
  if(status===404||cat==='HTTP_404')return{domain:'model',action:'switch_model',retryable:false,reason:'模型不存在/通道无此模型，换模型不换 Key'};
  if([400,409,422].indexOf(status)>=0||/^(HTTP_400|HTTP_409|HTTP_422|MODEL_ERROR)$/.test(cat))
    return{domain:'request',action:'stop',retryable:false,reason:'参数/模型不支持类错误，不盲目重试或切换'};
  if(status>=500||/^(HTTP_5XX|CF_52X|PROVIDER_TIMEOUT|FIRST_BYTE_TIMEOUT|STREAM_IDLE|STREAM_INCOMPLETE|INVALID_RESPONSE|REQUEST_DEADLINE|NETWORK_|CONNECT_TIMEOUT|UNKNOWN)/.test(cat))
    return{domain:'endpoint',action:'switch_endpoint',retryable:true,reason:'端点/隧道/上游临时故障，按退避重试或切端点'};
  return{domain:'unknown',action:'stop',retryable:false,reason:'未知类别默认不盲目切换: '+cat}}
/* ---- 熔断器：按 endpoint|model|authRef+掩码 记，防多任务重试风暴 ---- */
function v9016Breakers(){
  var s=(typeof lsJson==='function')?lsJson(V9016_BREAKER_KEY,{}):{};
  return isObj(s)?s:{}}
function v9016BreakerId(cfg){
  return v9016EndpointId(cfg&&cfg.baseUrl)+'|'+String(cfg&&cfg.model||'')+'|'+
    v9016AuthRef(cfg)+'|'+v9016KeyMask(cfg&&cfg.key)}
function v9016BreakerState(cfg,now){
  now=now||Date.now();
  var b=v9016Breakers()[v9016BreakerId(cfg)];
  if(!isObj(b))return{state:'closed',failures:0};
  if(b.openedUntil>now)return{state:'open',failures:b.failures||0,openedUntil:b.openedUntil,lastError:b.lastError||''};
  if(b.openedUntil)return{state:'half_open',failures:b.failures||0,openedUntil:b.openedUntil,lastError:b.lastError||''};
  return{state:'closed',failures:b.failures||0,lastError:b.lastError||'',lastOkAt:b.lastOkAt||0,latencyMs:b.latencyMs}}
function v9016BreakerNote(cfg,ok,cat,latencyMs,now){
  if(!cfg||typeof lsSet!=='function')return null;
  now=now||Date.now();
  var all=v9016Breakers(),id=v9016BreakerId(cfg),b=isObj(all[id])?all[id]:{};
  delete _v9016Probing[id];
  if(ok){
    b={failures:0,opens:0,openedUntil:0,lastOkAt:now,latencyMs:latencyMs,lastError:''};
  }else{
    var fault=v9016ClassifyFault(cat,0,false);
    /* 请求参数错不熔断端点/Key；取消不计 */
    if(fault.domain==='request'||cat==='USER_CANCELLED')return b;
    /* Eva 定版补修：half-open 探针失败立即重开+指数退避，不等失败计数攒满 */
    var wasHalfOpen=!!b.openedUntil&&b.openedUntil<=now;
    if(!b.windowAt||now-b.windowAt>V9016_BREAKER.windowMs){b.windowAt=now;b.failures=0}
    b.failures=(b.failures||0)+1;b.lastError=String(cat||'');b.lastFailAt=now;
    if(fault.domain==='key'&&(cat==='HTTP_401'||cat==='HTTP_403')){
      b.openedUntil=now+V9016_BREAKER.keyOpenMs;b.opens=(b.opens||0)+1;
    }else if(wasHalfOpen){
      b.opens=(b.opens||0)+1;
      b.openedUntil=now+Math.min(V9016_BREAKER.maxOpenMs,
        V9016_BREAKER.baseOpenMs*Math.pow(2,b.opens-1));
      b.failures=0;b.windowAt=now;
    }else if(b.failures>=V9016_BREAKER.threshold){
      b.opens=(b.opens||0)+1;
      b.openedUntil=now+Math.min(V9016_BREAKER.maxOpenMs,
        V9016_BREAKER.baseOpenMs*Math.pow(2,b.opens-1));
      b.failures=0;b.windowAt=now;
    }
  }
  all[id]=b;
  /* 台账封顶，防无限增长；只留最近活跃的 60 条 */
  var keys=Object.keys(all);
  if(keys.length>60){
    keys.sort(function(a,c){return (all[c].lastFailAt||all[c].lastOkAt||0)-(all[a].lastFailAt||all[a].lastOkAt||0)});
    keys.slice(60).forEach(function(k){delete all[k]})}
  lsSet(V9016_BREAKER_KEY,JSON.stringify(all));
  return b}
/* 候选是否可用：open 跳过；half_open 只放一个探针（防并发探针风暴） */
function v9016Usable(cfg,now,claimProbe){
  var st=v9016BreakerState(cfg,now);
  if(st.state==='open')return false;
  if(st.state==='half_open'){
    var id=v9016BreakerId(cfg);
    if(_v9016Probing[id])return false;
    if(claimProbe)_v9016Probing[id]=Date.now();
  }
  return true}
/* 按故障归因选下一通道。tried: {keys:{},models:{},endpoints:{}} 已试集合，
 * need 必需能力（必须已声明/实测可用，未知不切，与 aiPickFallback 同口径）。 */
function v9016PickSwitch(cfg,cat,status,tried,need,tokens,now){
  tried=tried||{};need=need||[];tokens=tokens||0;now=now||Date.now();
  var fault=v9016ClassifyFault(cat,status,false);
  if(fault.action==='stop'||fault.action==='partial')return null;
  var cands=v9016Candidates(cfg).filter(function(c){
    return !(tried.keys&&tried.keys[v9016BreakerId(c)])&&v9016Usable(c,now,false)&&
      /* 同模型换 Key 能力不变，不因能力未知挡住；换模型仍须能力已确认 */
      (c.model===cfg.model||need.every(function(n){return typeof aiModelCan!=='function'||aiModelCan(c,n)===true}))&&
      (!(typeof aiModelContext==='function')||!aiModelContext(c.model)||aiModelContext(c.model)>tokens)});
  var sameEp=cands.filter(function(c){return v9016EndpointId(c.baseUrl)===v9016EndpointId(cfg.baseUrl)});
  var diffKey=sameEp.filter(function(c){return String(c.key)!==String(cfg.key)});
  var diffModelSameEp=sameEp.filter(function(c){return c.model!==cfg.model&&String(c.key)===String(cfg.key)});
  var diffEp=cands.filter(function(c){return v9016EndpointId(c.baseUrl)!==v9016EndpointId(cfg.baseUrl)});
  function pick(list,kind,reason){
    if(!list.length)return null;
    var c=list[0];v9016Usable(c,now,true);
    return{cfg:c,kind:kind,fault:fault,reason:reason}}
  if(fault.action==='switch_key'){
    return pick(diffKey.filter(function(c){return c.model===cfg.model}),'key',fault.reason+' → 换 Key（'+v9016KeyMask(cfg.key)+'→'+v9016KeyMask((diffKey[0]||{}).key)+'）')||
      pick(diffKey,'key',fault.reason+' → 换 Key+模型')||
      (cat==='HTTP_429'||status===429?pick(diffModelSameEp,'model','限流且无备用 Key，换模型')||pick(diffEp,'endpoint','限流且同端点无备用，换端点'):null);
  }
  if(fault.action==='switch_model'){
    return pick(diffModelSameEp,'model',fault.reason+' → 换模型')||
      pick(diffEp.filter(function(c){return c.model!==cfg.model}),'endpoint','同端点无备用模型，换端点+模型')||
      pick(diffEp,'endpoint','换端点核对模型');
  }
  if(fault.action==='switch_endpoint'){
    return pick(diffEp,'endpoint',fault.reason+' → 换端点');
  }
  return null}
/* 熔断开路时选任意可用备用通道（换 Key/模型/端点皆可，按候选优先级） */
function v9016PickAlternate(cfg,tried,need,now){
  tried=tried||{};need=need||[];now=now||Date.now();
  var cands=v9016Candidates(cfg).filter(function(c){
    return !(tried.keys&&tried.keys[v9016BreakerId(c)])&&v9016Usable(c,now,false)&&
      (c.model===cfg.model||need.every(function(n){
        return typeof aiModelCan!=='function'||aiModelCan(c,n)===true}))});
  if(!cands.length)return null;
  var c=cands[0];v9016Usable(c,now,true);
  var kind=v9016EndpointId(c.baseUrl)!==v9016EndpointId(cfg.baseUrl)?'endpoint'
    :String(c.key)!==String(cfg.key)?'key':'model';
  return{cfg:c,kind:kind,reason:'当前通道熔断，切换备用通道'}}
/* 健康检查：查 /models 且模型在列表中才算健康，不只查 TCP 可连。
 * 返回 {ok,state,models,error}；列表无此模型标 model_missing 不假报健康。 */
function v9016HealthCheck(cfg){
  if(typeof aiListModels!=='function')
    return Promise.resolve({ok:false,state:'UNVERIFIED',error:'无模型列表接口'});
  return aiListModels(cfg).then(function(r){
    if(r.error)return{ok:false,state:'UNHEALTHY',error:r.error};
    var has=r.models.indexOf(cfg.model)>=0;
    return{ok:has,state:has?'HEALTHY':'MODEL_MISSING',models:r.models,
      error:has?'':'模型列表无 '+cfg.model}});
}
/* 连接诊断：端点/模型/Key 状态（脱敏）/最近错误/延迟/最近成功/健康状态 */
function v9016Diagnostics(now){
  now=now||Date.now();
  var cfg=(typeof aiConfig==='function')?aiConfig():{};
  var logs=(typeof aiLogAll==='function')?aiLogAll():[];
  return v9016Candidates(cfg).map(function(c){
    var a=v9016Adapter(c),st=v9016BreakerState(c,now);
    var mine=logs.filter(function(r){return r.model===c.model&&
      v9016EndpointId(r.gateway)===a.endpointId});
    var last=mine[mine.length-1]||{};
    var lastOk=mine.filter(function(r){return r.status==='SUCCEEDED'}).pop()||{};
    return{endpoint:a.endpointId,provider:a.provider,model:a.model,
      authRef:a.authRef,keyMask:a.keyMask,profile:a.profile,
      capabilities:a.capabilities,context:a.context,priority:a.priority,
      /* 10.0.0 成功率（无记录 UNVERIFIED 不编造） */
      successRate:(typeof v917SuccessRate==='function')
        ?v917SuccessRate(logs,a.model,a.endpointId)
        :{total:0,ok:0,rate:null,state:'UNVERIFIED'},
      health:st.state,failures:st.failures||0,
      lastError:st.lastError||last.category||'',
      lastLatencyMs:(lastOk.ms!==undefined?lastOk.ms:st.latencyMs),
      lastOkAt:lastOk.finishedAt||st.lastOkAt||0,
      lastStatus:last.status||''}})}
function v9016DiagnosticsText(now){
  var rows=v9016Diagnostics(now);
  if(!rows.length)return '还没有模型配置（先填地址/模型/Key 并保存）';
  return rows.map(function(r){
    return r.endpoint+' · '+r.model+' · Key '+r.keyMask+'（'+r.authRef+'）'+
      ' · 健康 '+r.health+(r.failures?' 失败计数 '+r.failures:'')+
      (r.lastError?' · 最近错误 '+r.lastError:'')+
      (r.lastLatencyMs>=0&&r.lastLatencyMs!==undefined?' · 最近成功延迟 '+r.lastLatencyMs+'ms':'')+
      (r.lastOkAt?' · 最近成功 '+new Date(r.lastOkAt).toLocaleString():' · 尚无成功记录')+
      (r.successRate&&r.successRate.rate!==null
        ?' · 成功率 '+r.successRate.rate+'%（'+r.successRate.ok+'/'+r.successRate.total+'）'
        :' · 成功率 UNVERIFIED')+
      ' · 能力 '+['stream','tools','json','vision'].map(function(c){
        return c+(r.capabilities[c]===undefined?'?':r.capabilities[c]?'✓':'✗')}).join(' ')}).join('\n')}
function v9016DiagnosticsUi(){
  if(typeof showPre==='function')showPre('aiLogOut',v9016DiagnosticsText());
  else if(typeof toast==='function')toast(v9016DiagnosticsText().slice(0,300))}
function v9016HealthUi(){
  var out=(typeof $==='function')?$('aiModelStatus'):null;
  var cfg=(typeof aiConfig==='function')?aiConfig():{};
  if(typeof aiConfigOk==='function'&&!aiConfigOk(cfg)){
    if(typeof toast==='function')toast('先保存地址、模型和 Key');return}
  if(out)out.textContent='正在做健康检查（查模型列表，不只查连通）…';
  return v9016HealthCheck(cfg).then(function(r){
    var text=r.ok?'✅ 健康：模型列表含 '+cfg.model+'（共 '+r.models.length+' 个）'
      :'❌ '+r.state+'：'+r.error;
    if(out)out.textContent=text+'\n'+v9016DiagnosticsText();
    return r})}
function v9SeqAudit9016(){
  var fns=['v9016Adapter','v9016Candidates','v9016ClassifyFault','v9016PickSwitch',
    'v9016BreakerNote','v9016BreakerState','v9016HealthCheck','v9016Diagnostics'];
  return{version:V9016_VERSION,
    present:fns.filter(function(f){return typeof globalThis[f]==='function'}),
    missing:fns.filter(function(f){return typeof globalThis[f]!=='function'}),
    notTested:['真实Magpie多模型多Key','CF隧道断开恢复','真机流式中断']}}

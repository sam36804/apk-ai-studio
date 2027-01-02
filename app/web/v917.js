/* 10.0.0 AI 请求/Magpie/多模型/网络稳定性（任务书第三阶段）。
 * 审计结论（已有资产保留）：分层超时、CF 分类、退避+Retry-After 解析、
 * Key/模型/端点故障切换、熔断半开单探针、partial 不切模型、日志脱敏、
 * /models 健康检查均已接生产。本版补真缺口：
 * 1) 请求生命周期阶段+时间戳入记录（此前只有 SENDING/STREAMING）；
 * 2) 429 带 Retry-After 时不立即切 Key 绕过限流，先按上限退避；
 * 3) 用户关自动切换后仍被切模型/端点（此前只挡 aiPickFallback）；
 * 4) [DONE] 后数据仍拼进 acc、event:error 被忽略、SSE 缓冲无上限
 *    （core.js streamAccFeed 同步修）；
 * 5) 断流续接分段来源未标记；6) 故障域不分隧道/网关/供应商；
 * 7) 网络恢复无单飞健康门，多任务可并发重连风暴；
 * 8) 诊断无成功率。真实 Magpie+Tunnel 链路 NOT_TESTED，不冒充 LIVE。 */
var V917_VERSION='10.0.0';
var V917_SSE_BUF_MAX=1048576;      /* 单事件/半行缓冲上限（字） */
var V917_SSE_CONTENT_MAX=4194304;  /* 正文+思考累计上限，超限明示不假完成 */
var V917_RETRY_AFTER_CAP_MS=120000;

/* ---- 请求生命周期：CREATED→CONNECTING→WAITING_FIRST_BYTE→STREAMING
 * →COMPLETED/FAILED/CANCELLED/TIMEOUT。每阶段记时间，终态只进一次，
 * 非法跃迁拒绝并计数，不把未知阶段猜成成功。 ---- */
var V917_LIFECYCLE={CREATED:['CONNECTING','CANCELLED','FAILED'],
  CONNECTING:['WAITING_FIRST_BYTE','FAILED','CANCELLED','TIMEOUT'],
  WAITING_FIRST_BYTE:['STREAMING','COMPLETED','FAILED','CANCELLED','TIMEOUT'],
  STREAMING:['COMPLETED','FAILED','CANCELLED','TIMEOUT'],
  COMPLETED:[],FAILED:[],CANCELLED:[],TIMEOUT:[]};
function v917LifecycleInit(rec,now){
  rec.lifecycle='CREATED';rec.phaseTimes={CREATED:now||Date.now()};
  rec.phaseErrors=[];return rec}
function v917LifecycleTo(rec,next,now,reason){
  if(!rec||!V917_LIFECYCLE.hasOwnProperty(next))return false;
  var cur=rec.lifecycle||'CREATED';
  if(cur===next)return true;
  if((V917_LIFECYCLE[cur]||[]).indexOf(next)<0){
    rec.phaseErrors=rec.phaseErrors||[];
    rec.phaseErrors.push(cur+'->'+next+' 非法跃迁已拒绝');
    return false}
  rec.lifecycle=next;rec.phaseTimes=rec.phaseTimes||{};
  rec.phaseTimes[next]=now||Date.now();
  if(reason)rec.lifecycleReason=String(reason).slice(0,200);
  return true}
/* Java 桥阶段名 → 生命周期（CONNECT/WRITE/FIRST_BYTE/BODY） */
function v917PhaseToLifecycle(phase){
  return {CONNECT:'CONNECTING',WRITE:'CONNECTING',
    FIRST_BYTE:'WAITING_FIRST_BYTE',BODY:'STREAMING'}[phase]||''}
function v917TerminalFor(cat,cancelled){
  if(cancelled||cat==='USER_CANCELLED')return 'CANCELLED';
  if(!cat)return 'COMPLETED';
  if(/TIMEOUT|_IDLE$|DEADLINE/.test(cat))return 'TIMEOUT';
  return 'FAILED'}

/* ---- 超时计划校验：分层且有上限，不用数小时超时规避代理限制。
 * 用户设置仍生效，但钳到上限并保证 deadline 不小于首字节阶段；
 * 调度等待（退避/锁）另有 AI_BACKOFF.totalMs 上限，不混进单请求。 ---- */
var V917_TIMEOUT_CAPS={connectMs:120000,writeMs:300000,firstByteMs:600000,
  idleMs:600000,deadlineMs:1800000};
function v917TimeoutPlan(t){
  var o={},clamped=[];
  Object.keys(V917_TIMEOUT_CAPS).forEach(function(k){
    var n=+((t||{})[k])||0;
    if(n>V917_TIMEOUT_CAPS[k]){clamped.push(k);n=V917_TIMEOUT_CAPS[k]}
    o[k]=n});
  if(o.deadlineMs&&o.firstByteMs&&o.deadlineMs<o.firstByteMs){
    o.deadlineMs=o.firstByteMs;clamped.push('deadlineMs<firstByteMs')}
  o.clamped=clamped;return o}

/* ---- 故障域细化：隧道 / Magpie 网关 / 供应商 / Key / 模型 / 请求 / 网络。
 * 只按已有分类与状态码归因，不猜；未知标 UNKNOWN。 ---- */
function v917FaultDomain(cat,status){
  cat=String(cat||'');status=+status||0;
  if(cat==='CF_52X'||(status>=520&&status<=530))return 'TUNNEL';
  if(cat==='PROVIDER_TIMEOUT'||status===504)return 'MAGPIE_GATEWAY';
  if(status===502||status===503||cat==='HTTP_5XX')return 'MAGPIE_GATEWAY';
  if(status===401||status===403||status===429||
     /^HTTP_(401|403|429)$/.test(cat))return 'KEY';
  if(status===404||cat==='HTTP_404'||cat==='MODEL_ERROR')return 'MODEL';
  if([400,409,422].indexOf(status)>=0||
     /^HTTP_(400|409|422)$/.test(cat))return 'REQUEST';
  if(/^NETWORK_|^CONNECT_TIMEOUT$/.test(cat))return 'NETWORK';
  if(/TIMEOUT|_IDLE$|DEADLINE|STREAM_INCOMPLETE|INVALID_RESPONSE/.test(cat))
    return 'MAGPIE_GATEWAY';
  if(cat==='USER_CANCELLED')return 'USER';
  if(cat==='CIRCUIT_OPEN')return 'BREAKER';
  return cat?'UNKNOWN':'NONE'}

/* ---- 429 决策：带 Retry-After 先退避（上限 120s），不立即切 Key
 * 绕过限流（同账户限流切 Key 无效且违规）；超上限停下明示，
 * 不无限等。无 Retry-After 才走原切 Key/退避路径。 ---- */
function v917RateLimitDecision(retryAfterMs,backoffMs){
  if(retryAfterMs===undefined||retryAfterMs===null||retryAfterMs<0)
    return {action:'switch_or_retry',delayMs:backoffMs||0,
      reason:'429 无 Retry-After，按原策略切 Key/退避'};
  if(retryAfterMs>V917_RETRY_AFTER_CAP_MS)
    return {action:'stop',delayMs:-1,
      reason:'429 Retry-After 超过上限 '+(V917_RETRY_AFTER_CAP_MS/1000)+
        ' 秒，停下明示不无限等、不切 Key 绕过'};
  return {action:'wait',delayMs:Math.max(retryAfterMs,backoffMs||0),
    reason:'429 遵守 Retry-After 退避，不立即切 Key'}}

/* ---- 自动切换授权：用户关自动切换（或手动锁定模型）时，
 * 不切模型/端点；同模型切 Key 不改变用户选的模型，允许。
 * 此前 v9016 切换绕过了 aiModelCfg().auto。 ---- */
function v917SwitchAllowed(kind,opts){
  opts=opts||{};
  if(kind==='key')return {allowed:true,reason:'同模型切 Key'};
  if(opts.manualModel)return {allowed:false,
    reason:'用户手动指定模型，未经授权不切换'};
  if(opts.autoSwitch===false)return {allowed:false,
    reason:'用户已关闭自动切换，不切模型/端点'};
  return {allowed:true,reason:'自动切换已开启'}}

/* ---- 断流续接分段：部分输出后重发必须标分段来源，
 * 不无提示拼接成看似连续的答案。 ---- */
function v917SegmentMark(partialChars,fromModel,toModel){
  if(!partialChars)return '';
  return '\n【断流续接：上段 '+partialChars+' 字来自 '+(fromModel||'未知模型')+
    '（未完成），以下为 '+(toModel||'未知模型')+' 重新生成的完整回复】\n'}

/* ---- 网络恢复单飞健康门：同端点并发恢复只发一次 /models 健康检查，
 * 其余共享同一 Promise；30 秒内不重复查（健康检查不耗额度）。
 * 检查失败不永久挡重试：返回结果后调用方照常退避重试。 ---- */
var _v917HealthGate={};
function v917HealthGate(cfg,now){
  now=now||Date.now();
  var id=(typeof v9016EndpointId==='function')
    ?v9016EndpointId(cfg&&cfg.baseUrl):String(cfg&&cfg.baseUrl||'');
  var g=_v917HealthGate[id];
  if(g&&g.promise&&now-g.at<30000)return g.promise;
  if(typeof v9016HealthCheck!=='function')
    return Promise.resolve({ok:false,state:'UNVERIFIED',
      error:'无健康检查接口'});
  var p=v9016HealthCheck(cfg).then(function(r){
    return {ok:!!r.ok,state:r.state,error:r.error||'',shared:false}},
    function(e){return {ok:false,state:'UNHEALTHY',
      error:String(e&&e.message||e)}});
  _v917HealthGate[id]={at:now,promise:p};
  return p}
function v917HealthGateReset(){_v917HealthGate={}}

/* ---- 诊断成功率：按模型+端点聚合最近请求记录，
 * 无记录标 UNVERIFIED 不编造 100%。 ---- */
function v917SuccessRate(logs,model,endpointId){
  var mine=(logs||[]).filter(function(r){
    return r.model===model&&
      (typeof v9016EndpointId!=='function'||
       v9016EndpointId(r.gateway)===endpointId)});
  var done=mine.filter(function(r){
    return r.status==='SUCCEEDED'||r.status==='FAILED'||
      r.status==='TIMED_OUT'});
  if(!done.length)return {total:0,ok:0,rate:null,state:'UNVERIFIED'};
  var ok=done.filter(function(r){return r.status==='SUCCEEDED'}).length;
  return {total:done.length,ok:ok,
    rate:Math.round(ok*1000/done.length)/10,state:'MEASURED'}}

function v9SeqAudit917(){
  var fns=['v917LifecycleTo','v917TimeoutPlan','v917FaultDomain',
    'v917RateLimitDecision','v917SwitchAllowed','v917SegmentMark',
    'v917HealthGate','v917SuccessRate'];
  return {version:V917_VERSION,
    present:fns.filter(function(f){return typeof globalThis[f]==='function'}),
    missing:fns.filter(function(f){return typeof globalThis[f]!=='function'}),
    notTested:['真实Magpie+Cloudflare Tunnel链路','真机SSE断流恢复',
      '主Key失效备用Key真机切换','Magpie服务重启恢复']}}

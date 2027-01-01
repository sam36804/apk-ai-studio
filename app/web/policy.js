/* v7.7.0 模型请求策略：超时、错误分类、重试、模型目录。纯逻辑，不发请求。 */
var AI_TIMEOUT_DEFAULTS={connectMs:30000,writeMs:60000,firstByteMs:150000,idleMs:90000,deadlineMs:600000};
/* firstByteMs 高于 Cloudflare 默认的 125 秒，让 524 先到，才能分清是网关超时还是本机超时 */
function aiTimeouts(){
  var s=lsJson('apkstudio_ai_timeouts',{}),o={};
  Object.keys(AI_TIMEOUT_DEFAULTS).forEach(function(k){
    var n=isObj(s)?+s[k]:0;o[k]=n>=1000&&n<=3600000?n:AI_TIMEOUT_DEFAULTS[k]});
  if(!(isObj(s)&&s.idleMs)&&lsGet('apkstudio_http_timeout'))o.idleMs=httpTimeoutSec()*1000;
  return o}

var AI_ERRORS={ /* [说明, 可重试, 可换模型] */
  NETWORK_DNS:['域名解析失败：检查网络和接口地址',1,0],
  NETWORK_CONNECT:['连不上服务器：检查网络、地址和隧道是否在线',1,0],
  CONNECT_TIMEOUT:['连接超时：网络不通或服务器无响应',1,0],
  NETWORK_TLS:['TLS 握手失败（多为网络波动，已自动重试；持续失败再查证书/系统时间/https 地址）',1,0],
  NETWORK_WRITE:['请求发送中断或超时',1,0],
  NETWORK_READ:['响应中途断开',1,1],
  FIRST_BYTE_TIMEOUT:['已连上，但一直没有开始响应',1,1],
  STREAM_IDLE:['生成途中长时间没有新数据',1,1],
  REQUEST_DEADLINE:['单次请求超过总期限',1,1],
  STREAM_INCOMPLETE:['流结束了，但没有收到结束标记',1,1],
  HTTP_400:['请求格式不被接受',0,0],
  HTTP_401:['认证失败：检查 API Key',0,0],
  HTTP_403:['没有权限：检查 Key 权限或网关访问策略',0,0],
  HTTP_404:['模型名或接口地址不存在',0,1],
  HTTP_408:['服务器等待请求超时',1,1],
  HTTP_409:['请求冲突',0,0],
  HTTP_429:['请求过多，被限流',1,1],
  HTTP_5XX:['网关或模型服务出错',1,1],
  CF_52X:['Cloudflare 与源站之间出错',1,1],
  PROVIDER_TIMEOUT:['网关等待上游模型超时',1,1],
  MODEL_ERROR:['模型返回错误',0,1],
  INVALID_RESPONSE:['响应为空或不是合法结果',1,1],
  TOOL_ERROR:['工具执行失败',0,0],
  USER_CANCELLED:['已取消',0,0],
  CIRCUIT_OPEN:['当前通道熔断中，冷却后自动探针恢复',0,1],
  UNKNOWN:['未分类错误',1,0]};
var CF_TEXT={520:'源站返回异常',521:'源站拒绝连接',522:'连接源站超时',523:'源站不可达',
  524:'源站响应超过 Cloudflare 时限',525:'与源站 TLS 握手失败',526:'源站证书无效',530:'隧道或源站 DNS 错误'};
function aiErrorInfo(cat){return AI_ERRORS[cat]||['请求失败（'+cat+'）',0,0]}

/* r 为 httpStreamTracked / httpPostTracked 的结果；成功返回空串 */
function aiCategorize(r){
  var m=r.meta||{},s=r.status||0,body=String(r.body||'');
  if(r.cancelled)return 'USER_CANCELLED';
  /* 本机兜底超时也是靠取消实现的，Java 会回报 USER_CANCELLED，不能当成用户停止 */
  if(r.timedOut&&(!m.category||m.category==='USER_CANCELLED'))
    return r.deadline?'REQUEST_DEADLINE':r.gotChunk?'STREAM_IDLE':'FIRST_BYTE_TIMEOUT';
  if(m.category&&m.category.indexOf('HTTP_')!==0)return m.category;
  if(s>=520&&s<=530)return 'CF_52X';
  if(s===504||(s>=500&&/time.?out|timed out|deadline exceeded/i.test(body)))return 'PROVIDER_TIMEOUT';
  if(s>=500)return 'HTTP_5XX';
  if(s>=300)return 'HTTP_'+s;
  if(s>=200){
    var d=null;try{d=JSON.parse(body)}catch(e){}
    if(r.ok&&!aiChoiceOf(d).error)return r.incomplete?'STREAM_INCOMPLETE':'';
    var modelErr=(r.acc&&r.acc.error)||aiErrorOf(d);
    if(!modelErr)return 'INVALID_RESPONSE';
    if(/rate.?limit|too many requests/i.test(modelErr))return 'HTTP_429';
    if(/overload|unavailable|time.?out|timed out/i.test(modelErr))return 'PROVIDER_TIMEOUT';
    return 'MODEL_ERROR'}
  return r.gotChunk?'NETWORK_READ':'UNKNOWN'}
function aiErrorText(cat,r){
  var s=r.status||0,m=r.meta||{},t=aiErrorInfo(cat)[0];
  if(cat==='CF_52X')t+='（'+s+(CF_TEXT[s]?' '+CF_TEXT[s]:'')+(m['cf-ray']?'，Ray '+m['cf-ray']:'')+'）';
  else if(s)t+='（HTTP '+s+'）';
  if(/^HTTP_30[1278]$/.test(cat))t='接口地址被重定向，请改填最终地址（HTTP '+s+'）';
  return t}

var AI_BACKOFF={baseMs:1500,maxMs:30000,maxRetryAfterMs:120000,totalMs:1800000};
/* Retry-After 可为秒数或 HTTP 日期；没有或非法返回 -1 */
function aiRetryAfterMs(v,now){
  if(v===undefined||v===null||v==='')return -1;
  if(/^\d+$/.test(String(v).trim()))return +v*1000;
  var t=Date.parse(v);return isNaN(t)?-1:Math.max(0,t-now)}
/* n 从 1 起；返回等待毫秒，-1 表示不再重试 */
function aiRetryDelay(cat,n,limit,retryAfter,elapsedMs,rand){
  if(!aiErrorInfo(cat)[1]||n>limit)return -1;
  var d=cat==='INVALID_RESPONSE'||cat==='STREAM_INCOMPLETE'?600
    :Math.min(AI_BACKOFF.maxMs,AI_BACKOFF.baseMs*Math.pow(2,n-1))*(0.5+rand/2);
  if(retryAfter>AI_BACKOFF.maxRetryAfterMs)return -1;
  if(retryAfter>=0)d=Math.max(d,retryAfter);
  return elapsedMs+d>AI_BACKOFF.totalMs?-1:Math.round(d)}

/* ---- 模型目录 ----
 * 用户每行填：模型 ID | 标签 | 上下文 token | 能力 | 显示名称。行序即备用优先级。
 * 声明能力与实测能力分开存，实测优先；不按模型名猜。 */
var AI_CAPS=['stream','tools','json','vision'];
function parseModelLines(text){
  var out=[],seen={},bad=[];
  String(text||'').split('\n').forEach(function(line,i){
    if(!line.trim())return;
    var c=line.split('|').map(function(x){return x.trim()}),caps={};
    var list=function(s){return (s||'').split(/[,，]/).map(function(x){return x.trim().toLowerCase()}).filter(Boolean)};
    var badCap=list(c[3]).filter(function(x){return AI_CAPS.indexOf(x)<0});
    var ctx=c[2]?+c[2]:0;
    if(!c[0]||seen[c[0]]||badCap.length||!(ctx>=0)){bad.push(i+1);return}
    seen[c[0]]=1;list(c[3]).forEach(function(x){caps[x]=true});
    out.push({id:c[0],tags:list(c[1]),ctx:ctx,caps:caps,name:c[4]||''})});
  return {models:out,badLines:bad}}
function aiModelCfg(){
  var s=lsJson('apkstudio_ai_models',{});
  return {auto:!(isObj(s)&&s.auto===false),byTask:isObj(s)&&s.byTask===true,text:isObj(s)?strOr(s.text):''}}
function aiModelStats(){var s=lsJson('apkstudio_ai_model_stats',{});return isObj(s)?s:{}}
function aiStatKey(cfg){return cfg.baseUrl+' '+cfg.model}
function aiModelNote(cfg,patch){
  var all=aiModelStats(),k=aiStatKey(cfg),s=isObj(all[k])?all[k]:{ok:0,fail:0,caps:{}};
  if(patch.ok){s.ok++;s.latencyMs=patch.latencyMs;s.cooldownUntil=0}
  if(patch.error){s.fail++;s.lastError=patch.error;s.lastErrorAt=Date.now()}
  if(patch.cooldownMs)s.cooldownUntil=Date.now()+patch.cooldownMs;
  Object.keys(patch.caps||{}).forEach(function(c){s.caps[c]=patch.caps[c]});
  all[k]=s;lsSet('apkstudio_ai_model_stats',JSON.stringify(all))}
/* true / false / undefined（未知） */
function aiModelCan(cfg,cap){
  var s=aiModelStats()[aiStatKey(cfg)];
  if(s&&s.caps&&s.caps[cap]!==undefined)return s.caps[cap];
  var d=parseModelLines(aiModelCfg().text).models.filter(function(x){return x.id===cfg.model})[0];
  return d&&d.caps[cap]?true:undefined}
function aiModelEntry(id){return parseModelLines(aiModelCfg().text).models.filter(function(x){return x.id===id})[0]||{}}
function aiModelContext(id){return aiModelEntry(id).ctx||0}
function aiModelLabel(id){return aiModelEntry(id).name||id}
/* 备用模型只在同一网关内选。需要的能力必须已声明或实测可用，未知不切。 */
function aiPickFallback(cfg,need,tried,tokens){
  var mc=aiModelCfg(),stats=aiModelStats();
  if(!mc.auto)return null;
  var pick=parseModelLines(mc.text).models.filter(function(m){
    var c={baseUrl:cfg.baseUrl,model:m.id,key:cfg.key},s=stats[aiStatKey(c)]||{};
    return tried.indexOf(m.id)<0&&!(s.cooldownUntil>Date.now())&&
      (!m.ctx||m.ctx>tokens)&&need.every(function(n){return aiModelCan(c,n)===true})})[0];
  return pick?{baseUrl:cfg.baseUrl,model:pick.id,key:cfg.key}:null}

/* ---- 任务起始模型 ---- */
function aiTaskKind(text){
  return String(text).length<40&&!/修改|改成|替换|打包|编译|修复|崩溃|注入|去除|脱壳|分析|反编译|patch|smali|dex|fix|build/i.test(text)
    ?'simple':'complex'}
/* need 是任务必需的能力。返回 {cfg, reason}。默认沿用用户当前模型，只有用户开了按任务类型选、
 * 或当前模型确认缺少必需能力时才换；候选的必需能力必须已声明或实测可用。 */
function aiSelectModel(cfg,goal,need){
  var mc=aiModelCfg(),stats=aiModelStats(),list=parseModelLines(mc.text).models;
  function of(id){return id===cfg.model?cfg:{baseUrl:cfg.baseUrl,model:id,key:cfg.key}}
  function usable(m){var c=of(m.id),s=stats[aiStatKey(c)]||{};
    return !(s.cooldownUntil>Date.now())&&need.every(function(n){return aiModelCan(c,n)===true})}
  var missing=need.filter(function(n){return aiModelCan(cfg,n)===false});
  if(mc.byTask){
    var kind=aiTaskKind(goal),want=kind==='simple'?['fast']:['coding','reasoning'];
    var hits=list.filter(function(m){return usable(m)&&m.tags.some(function(t){return want.indexOf(t)>=0})});
    var hit=hits.filter(function(m){return m.id===cfg.model})[0]||hits[0];
    if(hit)return {cfg:of(hit.id),reason:(kind==='simple'?'简单':'复杂')+'任务，按标签 '+want.join('/')+' 选用'}}
  if(!missing.length)return {cfg:cfg,reason:mc.byTask?'没有符合任务类型标签且具备所需能力的模型，用当前模型':'用户指定的当前模型'};
  var alt=mc.auto&&list.filter(function(m){return m.id!==cfg.model&&usable(m)})[0];
  if(alt)return {cfg:of(alt.id),reason:cfg.model+' 不支持 '+missing.join('、')+'，改用 '+alt.id};
  return {cfg:cfg,reason:cfg.model+' 实测不支持 '+missing.join('、')+'，没有可用的替代模型，仍用它',warn:true}}

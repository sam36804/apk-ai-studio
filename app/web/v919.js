/* 10.0.0 第五阶段：全系统整合/压力/故障注入（任务书第七部分）。
 * 资源采样接 Agent 心跳（固定间隔、环形上限、峰值/平均/趋势），
 * 清理计划保护被引用证据/快照，故障分类供交付报告如实标注。
 * 无 performance.memory 时 heap 记 null 并标 UNVERIFIED，不编造。 */
var V919_VERSION='10.0.0';
var V919_SAMPLE_MAX=720;          /* 环形上限：5 秒心跳约 1 小时，超限丢最旧并计数 */
var V919_SAMPLE_MIN_MS=5000;
var V919_GROWTH_MIN_SAMPLES=12;
var V919_GROWTH_PCT=50;           /* 首末四分位均值涨幅超此值标疑似持续增长 */

function v919HeapBytes(){
  try{
    var m=(typeof performance!=='undefined')&&performance.memory;
    return (m&&typeof m.usedJSHeapSize==='number')?m.usedJSHeapSize:null;
  }catch(e){return null}}
function v919LsStats(){
  var keys=0,bytes=0;
  try{
    if(typeof localStorage==='undefined'||typeof localStorage.length!=='number')
      return {keys:null,bytes:null};
    var n=Math.min(localStorage.length,2000);
    for(var i=0;i<n;i++){var k=localStorage.key(i);if(k==null)continue;
      keys++;var v=localStorage.getItem(k);
      bytes+=k.length+(v?v.length:0);}
    if(localStorage.length>2000)return {keys:keys,bytes:bytes,truncated:true};
  }catch(e){return {keys:null,bytes:null}}
  return {keys:keys,bytes:bytes}}
/* 心跳调用：run 上挂采样环。now 可注入便于测试；间隔不足跳过不堆积。 */
function v919Sample(run,now,force){
  if(!run)return null;
  now=(typeof now==='number')?now:Date.now();
  if(!run._v919)run._v919={samples:[],dropped:0,lastAt:0};
  var st=run._v919;
  if(!force&&st.lastAt&&now-st.lastAt<V919_SAMPLE_MIN_MS)return null;
  st.lastAt=now;
  var ls=v919LsStats();
  var s={at:now,heap:v919HeapBytes(),lsKeys:ls.keys,lsBytes:ls.bytes,
    lsTruncated:!!ls.truncated,
    errors:(run.cl&&run.cl.modelFails)?run.cl.modelFails.length:null,
    tools:run.toolLog?run.toolLog.length:null,
    phase:run.phase||''};
  st.samples.push(s);
  if(st.samples.length>V919_SAMPLE_MAX){
    st.dropped+=st.samples.length-V919_SAMPLE_MAX;
    st.samples=st.samples.slice(-V919_SAMPLE_MAX);}
  return s}
function v919Stats(vals){
  var v=vals.filter(function(x){return typeof x==='number'&&isFinite(x)});
  if(!v.length)return null;
  var sum=0,peak=v[0];
  v.forEach(function(x){sum+=x;if(x>peak)peak=x});
  var q=Math.max(1,Math.floor(v.length/4));
  function avg(a){var t=0;a.forEach(function(x){t+=x});return t/a.length}
  var head=avg(v.slice(0,q)),tail=avg(v.slice(-q));
  return {count:v.length,peak:peak,avg:Math.round(sum/v.length),
    headAvg:Math.round(head),tailAvg:Math.round(tail),
    trendPct:head>0?Math.round((tail-head)*100/head):null}}
/* 采样汇总：样本不足/无 heap API 明示 UNVERIFIED；持续增长只标疑似，
 * 不凭 JS heap 单指标断言泄漏（GC 时机未知）。 */
function v919ResourceSummary(run){
  var st=run&&run._v919;
  if(!st||!st.samples.length)
    return {state:'UNVERIFIED',samples:0,reason:'无资源采样记录',
      text:'资源采样 UNVERIFIED：无采样记录（任务未走心跳或过短）'};
  var ss=st.samples,heap=v919Stats(ss.map(function(s){return s.heap})),
      ls=v919Stats(ss.map(function(s){return s.lsBytes})),
      span=ss[ss.length-1].at-ss[0].at;
  var growth=!!(heap&&heap.count>=V919_GROWTH_MIN_SAMPLES
    &&heap.trendPct!==null&&heap.trendPct>=V919_GROWTH_PCT);
  var parts=['采样 '+ss.length+' 点，跨度 '+Math.round(span/1000)+' 秒'
    +(st.dropped?'，环形丢弃最旧 '+st.dropped+' 点':'')];
  if(heap)parts.push('JS heap 峰值 '+Math.round(heap.peak/1048576*10)/10
    +'MB 均值 '+Math.round(heap.avg/1048576*10)/10+'MB 趋势 '
    +(heap.trendPct===null?'未知':(heap.trendPct>=0?'+':'')+heap.trendPct+'%')
    +(growth?'（疑似持续增长，须结合真机 PSS/线程/FD 复核，不单凭此断言泄漏）':''));
  else parts.push('JS heap UNVERIFIED（本机无 performance.memory，不编造）');
  if(ls)parts.push('localStorage 占用峰值约 '+Math.round(ls.peak/1024)+'KB');
  var last=ss[ss.length-1];
  if(last.errors!==null)parts.push('模型失败累计 '+last.errors+' 次');
  return {state:heap?'MEASURED':'UNVERIFIED',samples:ss.length,
    dropped:st.dropped,spanMs:span,heap:heap,ls:ls,
    growthSuspect:growth,text:parts.join('；')}}
/* 清理计划：被引用（referenced）永不删；其余按最旧先删直到满足
 * 个数/字节/年龄上限。保护后仍超限如实 overCapAfter，不为达标删引用。
 * items: [{id,bytes,at,referenced}]，opts:{maxCount,maxBytes,maxAgeMs,now}，
 * 上限 <=0/缺省=不限。返回删除/保留/保护名单与预计释放字节。 */
function v919CleanupPlan(items,opts){
  opts=opts||{};var now=opts.now||Date.now();
  var list=(items||[]).filter(function(x){return x&&x.id}).slice()
    .sort(function(a,b){return (a.at||0)-(b.at||0)});
  var total=0;list.forEach(function(x){total+=x.bytes||0});
  function over(remain,bytes,oldest){
    if(opts.maxCount>0&&remain>opts.maxCount)return true;
    if(opts.maxBytes>0&&bytes>opts.maxBytes)return true;
    if(opts.maxAgeMs>0&&oldest!==null&&now-oldest>opts.maxAgeMs)return true;
    return false}
  var del=[],keep=[],prot=[],freed=0,remain=list.length,bytes=total;
  var oldestKept=null;
  /* 先定保留集：引用必保；从最旧开始试删，删到不超限为止 */
  var toDelete={};
  for(var i=0;i<list.length;i++){
    var x=list[i];
    var oldest=null;
    for(var j=i;j<list.length;j++)if(!toDelete[list[j].id]){
      oldest=list[j].at||0;break}
    if(!over(remain,bytes,oldest))break;
    if(x.referenced)continue;
    toDelete[x.id]=1;remain--;bytes-=x.bytes||0;freed+=x.bytes||0;}
  list.forEach(function(x){
    if(toDelete[x.id])del.push(x.id);
    else{keep.push(x.id);if(x.referenced)prot.push(x.id);
      if(oldestKept===null)oldestKept=x.at||0}});
  return {deleteIds:del,keepIds:keep,protectedIds:prot,freedBytes:freed,
    overCapAfter:over(keep.length,bytes,oldestKept),
    reason:over(keep.length,bytes,oldestKept)
      ?'被引用项保护后仍超上限，未为达标删除引用':'清理后满足上限'}}
/* 快照清理 keep 计算：保留最近 keepRecent 个 + 全部被引用快照。
 * idsOldToNew 为 snapshotList 顺序（旧→新）；返回实际传给桥的 keep
 * 与被保护名单。引用不在列表中明示 missing，不假装保护成功。 */
function v919SnapKeep(idsOldToNew,referencedIds,keepRecent){
  var ids=idsOldToNew||[],refs=(referencedIds||[]).filter(Boolean);
  var keep=Math.max(0,keepRecent||0),prot=[],missing=[];
  refs.forEach(function(id){
    var idx=ids.indexOf(id);
    if(idx<0){missing.push(id);return}
    prot.push(id);
    var need=ids.length-idx;   /* 保留到该快照所需的 keep */
    if(need>keep)keep=need;});
  return {keep:keep,protectedIds:prot,missingIds:missing,
    deleteCount:Math.max(0,ids.length-keep)}}
/* 故障分类：把已观测信号归到任务书故障注入类别并给出处置口径。
 * 只分类不判定成功；未知信号 UNKNOWN，不猜。 */
var V919_FAULTS={
  model_timeout:{label:'模型接口超时',action:'安全停止/受控重试，不误报成功'},
  sse_disconnect:{label:'SSE 中途断开',action:'标分段来源续接或停，不拼假连续答案'},
  gateway_restart:{label:'Magpie 服务重启',action:'健康门单飞复查后恢复'},
  tunnel_down:{label:'Cloudflare Tunnel 断开',action:'故障域 TUNNEL，明示不可达'},
  disk_full:{label:'磁盘空间不足',action:'写入失败明示未保存，不假成功'},
  build_crash:{label:'构建进程异常退出',action:'无退出码标 UNVERIFIED，不当构建成功'},
  install_fail:{label:'安装器返回失败',action:'错误码分开，不洗 partial'},
  device_disconnect:{label:'设备断开',action:'BLOCKED 明示，不拿模拟充真机'},
  target_crash:{label:'目标 APK 启动闪退',action:'判 FAILED，归档日志，有限修复'},
  archive_fail:{label:'证据归档失败',action:'S5.7 FAIL，doneAllowed 阻断'},
  process_killed:{label:'应用进程被杀',action:'检查点恢复，未知副作用先核查不重放'},
  system_reboot:{label:'系统重启',action:'恢复三分类，需确认不自动续'}};
function v919FaultClassify(code){
  var f=V919_FAULTS[code];
  if(!f)return {code:'UNKNOWN',label:'未知故障',action:'保守停止并明示，不猜测'};
  return {code:code,label:f.label,action:f.action}}

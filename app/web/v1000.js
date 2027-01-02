/* 10.0.0 最终定版（任务书第八部分）：功能冻结，只做质量门禁。
 * 六大验收类别 A-F + 十项硬门禁 + 评分维度。缺真机/LIVE/正式签名
 * 证据如实 BLOCKED/NOT_TESTED，评分再高不越硬门禁，不宣称正式发布。 */
var V1000_VERSION='10.0.0';
var V1000_CATEGORIES={
  A:'核心功能',B:'AI 引擎',C:'长任务',D:'APK 开发',E:'运行验证',F:'稳定性'};
var V1000_SCORE_DIMS=[
  ['functionRegression','功能保留与回归',20],
  ['stateEvidence','状态和证据一致性',15],
  ['longTask','长任务与恢复',15],
  ['aiNetwork','AI 请求与网络稳定性',15],
  ['apkLoop','APK 修改编译安装闭环',20],
  ['deviceStability','真机和长期稳定性',15]];
function v1000State(s){
  s=String(s||'').toUpperCase();
  return ['PASS','FAIL','BLOCKED','NOT_TESTED','NOT_APPLICABLE','UNVERIFIED']
    .indexOf(s)>=0?s:'NOT_TESTED'}
/* 类别判定：PASS 必须带证据；缺证据降 UNVERIFIED，不假 PASS */
function v1000Categories(input){
  input=input||{};
  return Object.keys(V1000_CATEGORIES).map(function(id){
    var r=input[id]||{},state=v1000State(r.state);
    if(state==='PASS'&&!r.evidence)state='UNVERIFIED';
    if(state==='NOT_APPLICABLE'&&!r.reason)state='UNVERIFIED';
    return{id:id,label:V1000_CATEGORIES[id],state:state,
      evidence:String(r.evidence||'').slice(0,300),
      reason:String(r.reason||'').slice(0,200)}})}
/* 十项硬门禁（任务书第八部分四）：任一不满足不得宣布正式稳定发布 */
function v1000HardGate(input){
  input=input||{};var blockers=[];
  if((input.p0||0)>0)blockers.push('1.未解决 P0 '+input.p0);
  if((input.p1||0)>0&&!input.p1RiskApproved)
    blockers.push('1.未解决 P1 且无批准风险说明 '+input.p1);
  if(input.falseSuccessPath)blockers.push('2.存在假成功/假完成路径');
  if(input.recoveryMayRepeatSideEffect)
    blockers.push('3.任务恢复可能重复执行未确认副作用');
  if(v1000State(input.apkLoopDevice)!=='PASS')
    blockers.push('4.核心 APK 修改/构建/安装链路未真机验证：'
      +v1000State(input.apkLoopDevice));
  if(v1000State(input.formalSignature)!=='PASS')
    blockers.push('5.正式签名/产物校验未通过：'
      +v1000State(input.formalSignature));
  if(v1000State(input.dataMigration)!=='PASS')
    blockers.push('6.关键数据迁移未验证：'+v1000State(input.dataMigration));
  if(v1000State(input.deviceRequired)!=='PASS')
    blockers.push('7.必需真机测试未执行：'+v1000State(input.deviceRequired));
  if(v1000State(input.magpieTunnel)!=='PASS')
    blockers.push('8.Magpie/Tunnel 真实链路未测：'
      +v1000State(input.magpieTunnel));
  if(input.longRunSevereFault)blockers.push('9.长时间测试严重故障未解释');
  if(input.reportArchiveMismatch)blockers.push('10.交付报告与证据归档不一致');
  return{state:blockers.length?'BLOCKED':'PASS',blockers:blockers,
    formalReleaseAllowed:blockers.length===0,
    note:blockers.length?'硬门禁阻断：可交验收，不得宣称 10.0.0 正式稳定发布'
      :'硬门禁全过，可进入正式发布'}}
/* 评分：各维 0..满分钳制，缺失按 0 不编造；评分不代替硬门禁 */
function v1000Score(input){
  input=input||{};var total=0,max=0,rows=V1000_SCORE_DIMS.map(function(d){
    var v=Number(input[d[0]]);if(!isFinite(v))v=0;
    v=Math.max(0,Math.min(d[2],v));total+=v;max+=d[2];
    return{key:d[0],label:d[1],score:v,max:d[2]}});
  return{rows:rows,total:total,max:max,
    tier:total>=95?'95-100 正式稳定版质量目标（仍须硬门禁）'
      :total>=90?'90-94 候选版本':total>=80?'80-89 仍需整改':'80 以下不进下一阶段'}}
function v1000FinalReport(input){
  input=input||{};
  var cats=v1000Categories(input.categories||{}),
      gate=v1000HardGate(input.gate||{}),
      score=v1000Score(input.scores||{});
  var md=['## 10.0.0 最终验收门禁',
    '- 版本：'+V1000_VERSION+'/code186（功能冻结，只修缺陷/兼容/性能/发布）',
    '- 六大类别：'+cats.map(function(c){
      return c.id+' '+c.label+'='+c.state}).join('；'),
    '- 硬门禁：'+gate.state+(gate.blockers.length
      ?' 阻断：'+gate.blockers.join('；'):''),
    '- 评分：'+score.total+'/'+score.max+'（'+score.tier+'；评分不代替硬门禁）',
    '- 结论：'+gate.note].join('\n');
  return{categories:cats,gate:gate,score:score,markdown:md}}

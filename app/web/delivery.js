/* v8.0.0 闭环阶段与交付报告：每个阶段的输入、输出、验收条件，状态只看账本证据。 */
/* 最后一次改动 APK 内容之后的检查才算数 */
function clLastApkSeq(s){var n=0;s.mods.forEach(function(m){if(m.apk)n=m.seq});return n}
function clLatest(s,kind){var r=null;s.checks.forEach(function(c){if(c.kind===kind)r=c});return r}
function clStale(s){
  var after=clLastApkSeq(s);
  return ['validate','build','test','install','launch'].filter(function(k){
    var c=clLatest(s,k);return c&&c.ok&&c.seq<after})}
/* 模型说完成时还缺什么。返回给模型的补做要求，空数组表示没有缺口 */
function clGaps(s,limits){
  var out=[],after=clLastApkSeq(s),exhausted=clExhausted(s,limits);
  if(!exhausted)clOpenFailures(s).forEach(function(c){
    out.push(CL_CHECK_TEXT[c.kind]+'仍然失败：'+c.detail)});
  if(after&&!exhausted){
    var b=clLatest(s,'build');
    if(!b||b.seq<after)out.push('改过 APK 内容，之后没有打包验证（调用 pack_apk）');
    clStale(s).filter(function(k){return k!=='build'}).forEach(function(k){
      out.push(CL_CHECK_TEXT[k]+'是在最后一次修改之前做的，需要重跑')})}
  return out}

var CL_STAGES=[
 ['需求输入','用户原话','记录下来的目标','目标非空'],
 ['需求澄清与约束','目标、工作区、模式','约束和向用户确认过的问题','工作区和修复上限已确定'],
 ['项目盘点','工作区','只读工具的返回','第一次修改之前读过工作区'],
 ['任务规划','盘点结果','带依赖和验证方式的步骤','结构化计划已保存'],
 ['风险评估','计划和拟修改内容','风险清单和恢复点','第一次修改之前已有快照'],
 ['分步执行','计划','写工具的返回和改动清单','计划步骤全部完成'],
 ['修改审查','改动清单','每处改动的摘要和审查结论','最后一次修改后结构校验或打包通过'],
 ['构建','修改后的工作区','APK 产物和哈希','最后一次修改后打包成功'],
 ['测试','APK 产物','安装、启动、脚本、崩溃日志结果','最后一次修改后有通过的测试且没有失败'],
 ['错误归因','失败的工具返回','失败阶段和错误类别','每个失败都有记录'],
 ['自动修复','归因结果','每轮的目标、改动和结果','没有未解决的错误'],
 ['回归测试','修复后的产物','重跑过的检查','做过的检查在最后一次修改后全部通过'],
 ['交付报告','证据账本','本报告','字段齐全']];

/* 返回 [{name,input,output,accept,state,evidence}]，state: 通过 / 未通过 / 未执行 / 不适用 */
function clStages(s,ctx){
  var after=clLastApkSeq(s),wrote=s.mods.length>0,plan=ctx.plan||[];
  var fails=s.checks.filter(function(c){return !c.ok}),open=clOpenFailures(s);
  function r(state,evidence){return [state,evidence||'']}
  function checkState(kind){
    var c=clLatest(s,kind);
    if(!c)return after?r('未执行'):r('不适用','没有改 APK 内容');
    if(!c.ok)return r('未通过',c.detail);
    return c.seq<after?r('未执行','通过记录早于最后一次修改'):r('通过',c.detail)}
  var tests=['install','launch','test','crash'].map(function(k){return clLatest(s,k)})
    .filter(function(c){return c&&c.seq>after});
  var testState=tests.some(function(c){return !c.ok})?r('未通过',tests.filter(function(c){return !c.ok})[0].detail)
    :tests.length?r('通过',tests.map(function(c){return c.tool}).join('、'))
    :after?r('未执行','没有安装、启动或测试结果'):r('不适用','没有改 APK 内容');
  var reviewed=['validate','build'].map(function(k){return clLatest(s,k)})
    .filter(function(c){return c&&c.ok&&c.seq>after})[0];
  var unfinished=plan.filter(function(p){return p.status!=='done'&&!p.optional});
  var stale=clStale(s);
  var states=[
    s.goal?r('通过'):r('未通过','目标为空'),
    s.constraints.ws?r('通过','工作区 '+s.constraints.ws+'；修复上限 '+s.constraints.rounds+' 轮 / '+s.constraints.minutes+' 分钟'+
      (s.asks.length?'；向用户确认 '+s.asks.length+' 次':'')):r('未通过','未选择工作区'),
    s.reads&&(!s.firstWriteSeq||s.readSeq<s.firstWriteSeq)?r('通过','只读调用 '+s.reads+' 次')
      :wrote?r('未通过','修改前没有读过工作区'):r('未执行'),
    s.planSteps?r('通过',s.planSteps+' 步'):s.mods.length>1?r('未执行','多处修改但没有建结构化计划')
      :r('不适用',wrote?'单处修改':'没有修改'),
    !wrote?r('不适用','没有修改'):ctx.snapId?r('通过','快照 '+ctx.snapId):r('未通过','没有快照'),
    !wrote?r('不适用','没有修改'):unfinished.length?r('未通过','未完成步骤 '+unfinished.map(function(p){return p.id}).join('、'))
      :r('通过',s.mods.length+' 处改动'),
    !wrote?r('不适用','没有修改'):ctx.review==='issues'?r('未通过','Reviewer 发现问题')
      :!after||reviewed?r('通过',s.mods.length+' 处改动有摘要'+(ctx.review==='pass'?'，Reviewer 通过':''))
      :r('未执行','最后一次修改后没有校验'),
    checkState('build'),testState,
    fails.length?r('通过',fails.length+' 次失败已记录'):r('不适用','没有失败'),
    !fails.length?r('不适用','没有失败'):open.length?r('未通过','未解决：'+open.map(function(c){return CL_CHECK_TEXT[c.kind]}).join('、'))
      :r('通过',s.rounds.length+' 轮'),
    !s.rounds.length?r('不适用','没有修复'):open.length||stale.length?r('未通过',
      (stale.length?'未重跑：'+stale.map(function(k){return CL_CHECK_TEXT[k]}).join('、'):'仍有失败')):r('通过'),
    r('通过')];
  return CL_STAGES.map(function(d,i){
    return {name:d[0],input:d[1],output:d[2],accept:d[3],state:states[i][0],evidence:states[i][1]}})}
/* failed：有未解决错误；readonly：没有改动、打包和安装；unverified：有阶段缺证据；verified */
function clResult(s,stages){
  /* 9.1.3: 未解决错误（含启动闪退）优先于 partial 改动，不得 partial 掩盖 FAILED */
  if(clOpenFailures(s).length)return 'failed';
  if(s.mods.some(function(m){return m.tier==='partial'}))return 'partial';
  if(!s.mods.length&&!clLatest(s,'build')&&!clLatest(s,'install'))return 'readonly';
  return stages.some(function(x){return x.state==='未通过'||x.state==='未执行'&&x.name!=='项目盘点'})?'unverified':'verified'}
var CL_RESULT_TEXT={verified:'已验证完成',partial:'部分完成',unverified:'未完全验证',failed:'有未解决的错误',readonly:'只读任务，没有可验证的改动'};

/* ---- 交付报告（任务书 5.5 的全部字段） ---- */
function clReport(s,ctx){
  var stages=clStages(s,ctx),result=clResult(s,stages),open=clOpenFailures(s);
  function time(t){return new Date(t).toLocaleString()}
  function list(items){return items.length?items.map(function(x){return '- '+x}).join('\n'):'- 无'}
  function checks(kinds){return s.checks.filter(function(c){return kinds.indexOf(c.kind)>=0}).map(function(c){
    return CL_CHECK_TEXT[c.kind]+' '+(c.ok?'通过':'失败')+'（'+c.tool+'，'+time(c.at)+'）：'+c.detail})}
  var files=[],seen={};s.mods.forEach(function(m){if(!seen[m.target]){seen[m.target]=1;files.push(m.target)}});
  var missing=stages.filter(function(x){return x.state==='未通过'||x.state==='未执行'})
    .map(function(x){return x.name+'：'+x.state+(x.evidence?'（'+x.evidence+'）':'')+'，验收条件：'+x.accept});
  var known=open.map(function(c){return CL_CHECK_TEXT[c.kind]+'失败：'+c.detail})
    .concat(clStale(s).map(function(k){return CL_CHECK_TEXT[k]+'结果早于最后一次修改，不能代表当前内容'}))
    .concat(s.refused.map(function(x){return '已拒绝执行 '+x.tool+'：'+x.why}));
  var models=Object.keys(s.use).map(function(m){var u=s.use[m];
    return m+'：请求 '+u.requests+' 次，成功 '+u.ok+' 次，累计 '+Math.round(u.ms/1000)+' 秒'});
  var risk=[];
  if(s.mods.length)risk.push(ctx.snapId?'回滚：任务中心或对话里打开快照 '+ctx.snapId+'，可整体或逐文件还原（工作区内，不含 out/ 等排除目录）'
    :'没有快照，改动不能自动回滚');
  if(s.mods.some(function(m){return m.apk}))risk.push('改过的 APK 用当前签名重新签名；与原版签名不同时须先卸载原版，应用数据会丢失');
  if(s.checks.some(function(c){return c.kind==='install'&&c.ok}))risk.push('已安装过产物：回滚工作区不会回滚设备上的应用');
  var buildLoop=(typeof v9018BuildReport==='function'&&s.buildLoop)?v9018BuildReport({
    sourceVersion:(typeof APP_VERSION!=='undefined'?APP_VERSION:'unknown'),
    log:(s.buildLoop.diagnoses[s.buildLoop.diagnoses.length-1]||{}).detail||'',
    exitCode:(s.buildLoop.diagnoses[s.buildLoop.diagnoses.length-1]||{}).exitCode,
    diagnosis:s.buildLoop.diagnoses[s.buildLoop.diagnoses.length-1],
    artifact:s.buildLoop.artifacts.length?{path:s.buildLoop.artifacts[s.buildLoop.artifacts.length-1].path,
      sha256:s.buildLoop.artifacts[s.buildLoop.artifacts.length-1].sha256}:{},
    tests:{artifact:s.artifacts.length?{state:'UNVERIFIED',evidence:'产物已记录，ZIP/签名/包名待 fingerprint 复核'}:null}}):null;
  return ['# 交付报告：'+CL_RESULT_TEXT[result],
    '生成时间 '+time(Date.now())+'，用时 '+Math.round((Date.now()-s.startedAt)/1000)+' 秒。以下内容由工具返回记录生成，不采用模型的自述。',
    '## 用户目标\n'+s.goal,
    '## 阶段验收\n'+stages.map(function(x,i){return (i+1)+'. '+x.name+'：'+x.state+(x.evidence?'（'+x.evidence+'）':'')+'｜验收：'+x.accept}).join('\n'),
    '## 实际执行步骤\n'+list(s.log.slice(-60)),
    '## 修改文件清单\n'+list(files),
    '## 关键改动摘要\n'+list(s.mods.slice(-30).map(function(m){return m.target+'：'+m.diff})),
    '## 构建命令和结果\n'+list(checks(['validate','build'])),
    '## 测试项目和结果\n'+list(checks(['test','install','launch','crash'])),
    '## 生成产物与 SHA-256\n'+list(s.artifacts.map(function(a){return a.path+'\n  SHA-256 '+(a.sha||'工具未返回')})),
    ...(s.finalAcceptance?['## 最终验收（9.1.5）\n'
      +'doneAllowed='+s.finalAcceptance.doneAllowed
      +' operationId='+(s.finalAcceptance.operationId||'(缺失)')
      +'\n归档引用 '+(s.finalAcceptance.archiveRef||'(缺失)')
      +(s.finalAcceptance.archiveSha256?' sha256='+s.finalAcceptance.archiveSha256:'')
      +'\n阻断项：'+list(s.finalAcceptance.blockers||[])
      +'\n（工具步骤成功不等于项目完成；doneAllowed=false 不得宣称 DONE）']:[]),
    ...(ctx.resourceSummary?['## 资源采样（10.0.0）\n'+ctx.resourceSummary.text]:[]),
    ...(typeof v1000FinalReport==='function'
      ?[v1000FinalReport({gate:{apkLoopDevice:'NOT_TESTED',
          formalSignature:'BLOCKED',dataMigration:'NOT_TESTED',
          deviceRequired:'NOT_TESTED',magpieTunnel:'NOT_TESTED'}}).markdown]:[]),
    '## 已知问题\n'+list(known),
    '## 未完成事项\n'+list(missing),
    '## 风险与回滚方式\n'+list(risk),
    '## 使用的模型及切换记录\n'+list(s.models.map(function(m){return time(m.at)+' '+m.text}).concat(models)),
    ...(buildLoop?['## 自主编译闭环（9.1.0）\n'+buildLoop.markdown]:[]),
    ...(typeof v910IntegrationReport==='function'
      ?['## 全系统集成（9.1.0）\n'+v910IntegrationReport({
        gate:{regression:'UNVERIFIED',special:'UNVERIFIED',
          buildable:'UNVERIFIED',credentialScan:'UNVERIFIED'}}).markdown]:[]),
    '## 失败和恢复记录\n'+list(s.modelFails.map(function(f){return time(f.at)+' '+f.model+' '+f.what})
      .concat(s.rounds.map(function(r){return '修复第 '+r.n+' 轮，目标 '+r.target+'，结果 '+r.outcome+
        (r.diffs.length?'\n  改动 '+r.diffs.join('\n  改动 '):'')}),s.recoveries))
  ].join('\n\n')}

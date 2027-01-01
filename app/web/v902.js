/* 9.0.2 自主任务规划：需求+项目勘察->结构化DAG，持久化，失败重规划。 */
function v9SeqModules(goal,report){
 var g=String(goal||''),mods=[];
 function add(id,title,tools,verify,risk,optional){mods.push({id:id,title:title,tools:tools,verify:verify,risk:risk||'normal',optional:!!optional,resource:{steps:3,parallel:false}})}
 add('survey','项目勘察',['analyze','list_dir','search_text'],'项目结构/模块/哈希证据','low',true);
 if(/manifest|权限|入口|图标/i.test(g))add('manifest','Manifest与资源',['manifest_edit','resource_lookup'],'Manifest差异','normal');
 if(/dex|smali|方法|类|hook|注入|插件/i.test(g))add('dex','DEX/Smali定位修改',['dex_search','dex_xref','smali_editor','method_hook'],'定位证据+差异','normal');
 if(/抓包|接口|域名|har/i.test(g))add('capture','抓包分析',['capture_stats','capture_search'],'候选证据链','low');
 if(/脚本|python|shell/i.test(g))add('script','脚本开发',['write_file','run_command'],'脚本静态检查+运行结果','normal');
 if(!mods.some(function(m){return m.id!=='survey'}))add('modify','源码修改',['read_file','replace_text','write_file'],'真实文件差异','normal');
 /* 9.0.14 必需节点按目标定：目标没提打包/安装/测试时 build/test 为可选，
  * 纯写文件任务不被强制要求安装证据；一旦实际打包，证据门按已尝试收紧 */
 var wantBuild=/打包|编译|构建|build|apk/i.test(g),wantTest=/安装|测试|运行|启动|真机|test/i.test(g);
 add('build','编译打包',['pack_apk'],'产物路径/大小/签名','normal',!wantBuild);
 add('test','安装测试',['install_apk','launch_app','grab_logcat'],'启动探活/崩溃段','high',!wantTest);
 add('deliver','证据交付',[],'交付报告区分已验/未验','low',true);
 for(var i=1;i<mods.length;i++)mods[i].deps=[mods[i-1].id];mods[0].deps=[];
 mods.forEach(function(m){m.status='pending'});
 return mods}
function v9SeqLayers(nodes){var g=v9Graph(nodes);if(!g.ok)return{ok:false,errors:g.errors,layers:[]};
 var done={},layers=[],rest=g.order.slice();
 while(rest.length){var layer=rest.filter(function(id){return (g.nodes[id].deps||[]).every(function(d){return done[d]})});
  if(!layer)return{ok:false,errors:['依赖无法推进'],layers:layers};
  layers.push(layer);layer.forEach(function(id){done[id]=1});rest=rest.filter(function(id){return !done[id]})}
 return{ok:true,errors:[],layers:layers,order:g.order}}
function v9SeqPlan(goal,report){
 var req=v9Requirement(goal),nodes=v9SeqModules(goal,report),lay=v9SeqLayers(nodes);
 var risks=[];if(req.risks==='high')risks.push('高风险操作须确认');
 if(/会员|付费|绕过/.test(String(goal)))risks.push('涉及付费/会员边界，须先判定可做范围');
 return{requirement:req,nodes:nodes,layers:lay.layers,ok:lay.ok,errors:lay.errors,risks:risks,
  resource:{estSteps:nodes.length*3,parallelWidth:Math.max.apply(null,lay.layers.map(function(l){return l.length}).concat([1]))},createdAt:Date.now(),replans:0}}
function v9SeqPlanStart(run,text){
 var t=run.v9taskId&&v9SeqGet(run.v9taskId);if(!t)return null;
 if(!t.plan||run._resumedFromStep===undefined){t.plan=v9SeqPlan(text,typeof report!=='undefined'?report:null);v9SeqPut(t)}
 run.v9plan=t.plan;return t.plan}
function v9SeqPlanPrompt(run){if(!run.v9plan)return'';
 return '\n【v9任务计划】'+run.v9plan.nodes.map(function(n,i){return (i+1)+'.'+n.title+'['+n.status+'] 工具:'+(n.tools.join('/')||'无')+' 验收:'+n.verify}).join('；')+
 '\n依赖未完成不得跳步；子任务失败先说明并重规划后续，不得假装完成。风险:'+(run.v9plan.risks.join('；')||'无')}
var V9_TOOL_NODE={analyze:'survey',list_dir:'survey',search_text:'survey',manifest_edit:'manifest',resource_lookup:'manifest',dex_search:'dex',dex_xref:'dex',smali_editor:'dex',method_hook:'dex',capture_stats:'capture',capture_search:'capture',write_file:'modify',replace_text:'modify',pack_apk:'build',install_apk:'test',launch_app:'test',grab_logcat:'test'};
function v9SeqToolObserved(run,name,ok){
 var tier=(typeof v9014ToolTier==='function')?v9014ToolTier(ok):(typeof ok==='string'?ok:ok===true?'unverified':'failed');
 if(typeof v9014RecordToolTier==='function')v9014RecordToolTier(run,name,tier);
 var t=run&&run.v9taskId&&v9SeqGet(run.v9taskId);if(!t||!t.plan)return;
 var nid=V9_TOOL_NODE[name];if(!nid)return;
 var node=t.plan.nodes.filter(function(n){return n.id===nid})[0];if(!node)return;
 /* 9.0.14: 只有 verified 标 done；partial/unverified 如实标，不洗成完成 */
 node.status=tier==='verified'?'done':tier==='partial'?'partial':tier==='unverified'?'unverified':'failed';
 node.lastTool=name;node.lastTier=tier;node.updatedAt=Date.now();
 if(tier==='failed')v9SeqReplan(t,nid,'工具 '+name+' 失败');
 v9SeqPut(t);run.v9plan=t.plan}
function v9SeqReplan(task,failedId,reason){
 if(!task.plan)return null;task.plan.replans=(task.plan.replans||0)+1;
 var rid='repair'+task.plan.replans;
 if(!task.plan.nodes.some(function(n){return n.id===rid})){
  task.plan.nodes.push({id:rid,title:'失败修复:'+failedId,deps:[failedId],tools:['read_file','search_text'],verify:'失败原因证据+修复差异',risk:'normal',status:'pending',resource:{steps:3,parallel:false},reason:String(reason||'')});
  var del=task.plan.nodes.filter(function(n){return n.id==='deliver'})[0];if(del&&del.deps.indexOf(rid)<0)del.deps.push(rid)}
 var lay=v9SeqLayers(task.plan.nodes);task.plan.layers=lay.layers;task.plan.ok=lay.ok;task.plan.errors=lay.errors;
 return task.plan}

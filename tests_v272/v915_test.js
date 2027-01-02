/* 9.1.5 JS 专项：统一最终验收/状态归一/闭环门禁/交付报告（任务书15场景JS侧） */
const fs=require('fs'),path=require('path'),root=path.join(__dirname,'..');
eval(['app/web/v913.js','app/web/closedloop.js','app/web/delivery.js']
  .map(f=>fs.readFileSync(path.join(root,f),'utf8')).join('\n'));
let pass=0;function ok(c,n){if(!c)throw new Error('FAIL '+n);pass++;console.log('PASS '+n)}
const refs=['apk-sha256:x','signatureProblems:[]','pm:com.x@1','pid:1','logcat:no-crash','','archive-record:op1'];
function base(){return{apkBuilt:true,signatureOk:true,installOk:true,launchOk:true,
  crashFree:true,archived:true,smokeRequired:false,smokeRequiredKnown:true,evidenceRefs:refs.slice()}}
// 1 安装无启动 2 冒烟必需未测 3 签名失败 5 归档失败
ok(!v913Evaluate(Object.assign(base(),{launchOk:null,crashFree:null})).doneAllowed,'1 安装无启动不DONE');
ok(!v913Evaluate(Object.assign(base(),{smokeRequired:true})).doneAllowed,'2 冒烟必需未测不DONE');
ok(!v913Evaluate(Object.assign(base(),{signatureOk:false})).doneAllowed,'3 签名失败不DONE');
ok(!v913Evaluate(Object.assign(base(),{archived:false})).doneAllowed,'5 归档失败不DONE');
// 11 工具verified但doneAllowed=false 闭环不pass；true才pass；缺失不pass
ok(clVerdict('install_apk','设备启动结果: SUCCESS\ndoneAllowed=false','verified')==='','11 verified+doneAllowed=false不pass');
ok(clVerdict('install_apk','设备启动结果: SUCCESS','verified')==='','11 verified缺doneAllowed不pass');
ok(clVerdict('install_apk','设备启动结果: SUCCESS\ndoneAllowed=true','verified')==='pass','11 doneAllowed=true才pass');
ok(clVerdict('launch_app','设备启动结果: SUCCESS','verified')==='pass','launch步骤verified计launch pass');
// 12 空清单/缺证据
ok(!v913EvaluateFinal([]).doneAllowed,'12 空清单不DONE');
ok(!v913Evaluate(Object.assign(base(),{evidenceRefs:[]})).doneAllowed,'12 PASS缺证据引用不DONE');
// 13 未知/别名
ok(v913NormalizeStatus('weird')==='UNKNOWN'&&v913NormalizeStatus('')==='UNKNOWN'
  &&v913NormalizeStatus(null)==='UNKNOWN','13 未知保守UNKNOWN');
ok(v913NormalizeStatus(' succeeded ')==='PASS'&&v913NormalizeStatus('Failed')==='FAIL'
  &&v913NormalizeStatus('unverified')==='NOT_TESTED'&&v913NormalizeStatus('n/a')==='NOT_APPLICABLE','13 别名归一');
// 10 Java VERIFIED / JS FAILED 冲突
ok(!v913EvaluateFinal([{name:'a',required:true,status:'VERIFIED',evidenceRef:'e1'},
  {name:'b',required:true,status:'FAILED',evidenceRef:'e2'}]).doneAllowed,'10 状态冲突FAIL阻断');
// 14 NA
ok(v913EvaluateFinal([{name:'a',required:true,status:'PASS',evidenceRef:'e'},
  {name:'b',required:false,status:'NOT_APPLICABLE',reason:'未定义'}]).doneAllowed,'14 非必需NA带理由DONE');
ok(!v913EvaluateFinal([{name:'a',required:true,status:'PASS',evidenceRef:'e'},
  {name:'b',required:false,status:'NOT_APPLICABLE'}]).doneAllowed,'14 NA缺理由阻断');
// 全项 DONE + 报告含验收项/阻断
let r=v913Evaluate(base());
ok(r.doneAllowed&&r.finalAcceptance.finalState==='DONE','全项DONE');
let rep=v913Report(Object.assign(base(),{smokeRequired:true}));
ok(/finalAcceptance doneAllowed=false/.test(rep)&&/阻断:/.test(rep),'15 报告区分阻断不写整体成功');
// 闭环记录 finalAcceptance + 交付报告一致引用
let s=clNew('g',{ws:'/ws'});
clObserve(s,'install_apk',{},'设备安装结果: SUCCESS 包名=com.x versionCode=1\n设备启动结果: SUCCESS 包名=com.x pid=1\noperationId=op1\ndoneAllowed=false\nS5.7结果归档: /x/op1-s5.log sha256='+'a'.repeat(64)+'\n阻断: S5.6 功能冒烟测试 必需项未测试','partial');
ok(s.finalAcceptance&&s.finalAcceptance.doneAllowed===false
  &&s.finalAcceptance.operationId==='op1'&&s.finalAcceptance.blockers.length===1,'闭环记录最终验收+阻断');
let report=clReport(s,{plan:[],snapId:'s1'});
ok(/最终验收（9\.1\.5）/.test(report)&&/doneAllowed=false/.test(report)
  &&/op1-s5\.log/.test(report),'15 交付报告与归档引用一致');
// 生产接线源码断言
const bi=fs.readFileSync(path.join(root,'app/src/com/lvmancang/apkaistudio/BridgeInstall.java'),'utf8');
ok(/archiveFinalReport/.test(bi)&&/!pipe\.doneAllowed/.test(bi)
  &&/evidenceRefs\[6\]/.test(bi),'生产接线 archiveFinalReport+doneAllowed降档');
const rv=fs.readFileSync(path.join(root,'app/src/com/lvmancang/apkaistudio/RuntimeVerify.java'),'utf8');
ok(/evaluateFinal/.test(rv)&&/normalizeStatus/.test(rv)&&/archiveFinalReport/.test(rv),'Java统一入口在生产类');
console.log('v915_test PASS '+pass);

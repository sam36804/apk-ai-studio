/* v9.1.3 JS 专项：S5 状态区分 / 闪退判 fail / 账本决策 */
const fs = require('fs');
const path = require('path');
const root = path.join(__dirname, '..');
const src = ['app/web/v913.js', 'app/web/closedloop.js', 'app/web/delivery.js']
  .map(f => fs.readFileSync(path.join(root, f), 'utf8')).join('\n');
eval(src);
let pass = 0;
function ok(c, name) { if (!c) throw new Error('FAIL ' + name); pass++; console.log('PASS ' + name); }
function base() { return {apkBuilt:true,signatureOk:true,installOk:true,launchOk:true,crashFree:true,archived:true,smokeRequired:false,smokeRequiredKnown:true,evidenceRefs:['apk-sha256:x','signatureProblems:[]','pm:com.x@1','pid:1','logcat:no-crash','smoke:core-path','archive-record:op1']}; }

let r = v913Evaluate(Object.assign(base(), {installOk:false}));
ok(r.state==='FAILED'&&r.errorCode==='INSTALL_FAILED'&&!r.doneAllowed,'JS 安装失败区分');
r = v913Evaluate(Object.assign(base(), {deviceAvailable:false}));
ok(r.state==='BLOCKED'&&r.errorCode==='DEVICE_UNAVAILABLE','JS 设备断连 BLOCKED');
r = v913Evaluate(Object.assign(base(), {crashObserved:true,launchOk:false,crashFree:false}));
ok(r.state==='FAILED'&&r.errorCode==='LAUNCH_CRASH'&&r.steps[3]==='FAIL'&&!r.doneAllowed,'JS 启动闪退 FAILED 不 DONE');
r = v913Evaluate(base());
ok(r.state==='RUNTIME_STABLE'&&r.doneAllowed&&r.steps[5]==='NOT_TESTED','JS 正常不误判冒烟未测');
r = v913Evaluate(Object.assign(base(), {smokeRequired:true}));
ok(!r.doneAllowed,'JS 冒烟必需未测不 DONE');

ok(v913CrashInText('设备安装结果: SUCCESS\n设备启动结果: FAILED 包名=com.app.xqapp\n--- 崩溃段（启动后）---\nFATAL EXCEPTION: main'),'JS 闪退文本识别');
ok(!v913CrashInText('设备启动结果: SUCCESS 包名=com.app.xqapp\n启动探活：新进程存活，启动后无新崩溃段'),'JS 正常文本不误判');
ok(clVerdict('install_apk','partial 文本\n--- 崩溃段（启动后）---\nFATAL EXCEPTION: main','partial')==='fail','JS closedloop partial 闪退判 fail');
ok(clVerdict('install_apk','设备启动结果: SUCCESS\ndoneAllowed=true','verified')==='pass','JS closedloop 正常 install pass');
ok(clVerdict('install_apk','设备启动结果: SUCCESS\ndoneAllowed=false','verified')==='','JS closedloop verified但doneAllowed=false不pass');

const at = (key,failed,timedOut)=>({rootCauseKey:key,failed:failed,timedOut:!!timedOut});
ok(v913Decide([at('K',true),at('K',true)],'K','K',false)==='CONTINUE','JS 连败2次继续');
ok(v913Decide([at('K',true),at('K',true),at('K',true)],'K','K',false)==='STOP_DEEP_DIAGNOSIS','JS 同根因3次停止');
ok(v913Decide([at('K',true)],'K','K2',false)==='REDIAGNOSE','JS 异常变化重新诊断');
ok(v913Decide([at('K',true)],'K','K2',true)==='ROLLBACK','JS 新崩溃回滚');
ok(v913Decide([at('K',true,true)],'K','K',false)==='CHECKPOINT','JS 超时检查点');

// delivery: 未解决闪退优先于 partial 改动
const s = clNew('goal', {ws:'/ws',rounds:5,minutes:60});
s.mods.push({seq:1,tool:'replace_text',target:'a.smali',apk:true,diff:'x',tier:'partial'});
s.checks.push({seq:2,kind:'install',tool:'install_apk',ok:false,at:Date.now(),detail:'闪退',sig:'FATAL'});
ok(clResult(s, clStages(s,{plan:[],snapId:'s1'}))==='failed','JS delivery 闪退优先于 partial');

console.log('v913_test PASS ' + pass);

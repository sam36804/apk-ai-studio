/* v9.1.4 五组 P1 JS 专项：partial 不误判 / 基线缺失 / 闭环强制停与回滚 */
const fs=require('fs'),path=require('path'),root=path.join(__dirname,'..');
eval(['app/web/v913.js','app/web/closedloop.js'].map(f=>fs.readFileSync(path.join(root,f),'utf8')).join('\n'));
let pass=0;function ok(c,n){if(!c)throw new Error('FAIL '+n);pass++;console.log('PASS '+n)}
ok(!v913CrashInText('设备启动结果: FAILED 包名=com.x pid=\n启动探活未确认存活（崩溃段无） errorCode=LAUNCH_UNCONFIRMED'),'P1-5 partial未确认不判闪退');
ok(!v913CrashInText('设备启动结果: UNCONFIRMED errorCode=LAUNCH_NO_ENTRY\n无启动入口'),'P1-5 无入口不判闪退');
ok(v913CrashInText('设备启动结果: FAILED errorCode=LAUNCH_CRASH\n崩溃分类: VERIFY_ERROR'),'P1-5 已证实闪退仍判');
ok(clVerdict('install_apk','设备启动结果: UNCONFIRMED errorCode=LAUNCH_UNCONFIRMED','partial')==='','P1-5 closedloop partial非证据不fail');
let rc=v913Analyze({found:true,category:'NO_SUCH_METHOD',deepestCause:'java.lang.NoSuchMethodError',firstAppFrame:'com.app.Main.onCreate(Main.java:10)'},['smali/com/app/Main.smali'],{found:false,evidenceMissing:true},false);
ok(rc.confidence!=='HIGH'&&rc.counter.join(' ').includes('不能当作基线未崩'),'P1-4 空基线日志不当未崩不HIGH');
rc=v913Analyze({found:true,category:'X',deepestCause:'E',firstAppFrame:'com.app.Main.go(Main.java:1)'},[''],null,false);
ok(!rc.mappedToChanged,'P1-4 空修改清单不误映射');
let at=(k,f,r)=>({rootCauseKey:k,failed:f,result:r||(f?'FAIL':'NOT_TESTED')});
ok(v913Decide([at('K',true),at('K',true),at('K',false),at('K',true)],'K','K',false)==='STOP_DEEP_DIAGNOSIS','P1-2 未确认attempt不断连败');
ok(v913Decide([at('K',true),at('K',true),at('K',false,'PASS'),at('K',true)],'K','K',false)==='CONTINUE','P1-2 已证实成功断连败');
ok(v913Decide([{rootCauseKey:'K',failed:true,timedOut:true}],'K','K2',true)==='ROLLBACK','P1-2 超时+新崩溃优先回滚');
// 生产闭环：同根因3次崩溃后 clGate 代码强制停
const crashText='设备启动结果: FAILED errorCode=LAUNCH_CRASH\n崩溃分类: VERIFY_ERROR 直接异常=java.lang.VerifyError 最深根因候选=java.lang.VerifyError 首个应用帧=com.app.Main.onCreate(Main.java:10) 进程=com.app pid=1\nFATAL EXCEPTION: main';
let s=clNew('g',{ws:'/ws'});
for(let i=0;i<3;i++)clObserve(s,'install_apk',{},crashText,'failed');
ok(s.v913.stop&&s.v913.decision==='STOP_DEEP_DIAGNOSIS','P1-2 闭环同根因3次强制停标记');
ok(!!clGate(s,'write_file',{path:'/ws/a.smali',content:'x'},'/ws',{rounds:9,minutes:60},true,{}).block,'P1-2 clGate连败停拦截写');
ok(!clGate(s,'install_apk',{},'/ws',{rounds:9,minutes:60},true,{}).block,'P1-2 检查类工具不被停拦截');
// 新崩溃回滚：先崩K，改文件，再崩K2 -> rollbackPending + gate拦截
let s2=clNew('g',{ws:'/ws'});
clObserve(s2,'install_apk',{},crashText,'failed');
s2.mods.push({seq:9,tool:'replace_text',target:'smali/com/app/Main.smali',apk:true,diff:'x'});
clObserve(s2,'install_apk',{},crashText.replace(/VERIFY_ERROR/g,'NO_SUCH_METHOD').replace(/VerifyError/g,'NoSuchMethodError'),'failed');
ok(s2.v913.rollbackPending&&s2.v913.decision==='ROLLBACK','P1-2 新崩溃回滚标记');
ok(!!clGate(s2,'write_file',{path:'/ws/a',content:'x'},'/ws',{rounds:9,minutes:60},true,{}).block,'P1-2 回滚未完成拦截写');
ok(s2.v913.rootCause&&s2.v913.rootCause.counter.join(' ').includes('基线对照未做'),'P1-2/C 闭环根因分析生产调用且基线未做明示');
// S5 冒烟未声明/归档失败
let base={apkBuilt:true,signatureOk:true,installOk:true,launchOk:true,crashFree:true,archived:true};
ok(!v913Evaluate(base).doneAllowed,'P1-3 冒烟未声明不DONE');
ok(!v913Evaluate(Object.assign({},base,{smokeRequired:false,smokeRequiredKnown:true,archived:false})).doneAllowed
  &&v913Evaluate(Object.assign({},base,{smokeRequired:false,smokeRequiredKnown:true,archived:false})).steps[6]==='FAIL','P1-3 归档失败S5.7 FAIL不DONE');
console.log('v914_test PASS '+pass);

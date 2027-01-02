package com.lvmancang.apkaistudio;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
public class V510JavaTest{
 static int pass=0,fail=0;interface Body{void run()throws Exception;}
 static void test(String n,Body b){try{b.run();pass++;System.out.println("PASS [v510] "+n);}catch(Throwable e){fail++;System.out.println("FAIL [v510] "+n+" :: "+e);}}
 static void assertTrue(boolean c,String m){if(!c)throw new AssertionError(m);}
 static String src(String p)throws Exception{
  String s=new String(Files.readAllBytes(new File(p).toPath()),"UTF-8");
  if(p.endsWith("MainActivity.java")){String[] ps={"ActivityProcessBase","BridgeCore","BridgeMcpHttp","BridgeDevice","BridgeWorkspaceOpen","BridgeWorkspaceFiles","BridgePack","BridgeSearchFiles","BridgePlugin","BridgeCapture","BridgeBundle","BridgeShellSandbox","BridgeManifestDexEdit","BridgeInstall","BridgeSnapshot","BridgeDexTools","BridgeAnalysis","BridgeMiscUpdate","Bridge"};
   for(String n:ps){File f=new File(p.replace("MainActivity.java",n+".java"));
    if(f.isFile()){String t=new String(Files.readAllBytes(f.toPath()),"UTF-8");
     int cut=t.indexOf("// ---- 各职责层方法抽象声明"); if(cut>=0)t=t.substring(0,cut);
     s+="\n"+t;}}}
  return s;}
 static RecordEngine.Event ev(String kind,String act,String id,String text){
  RecordEngine.Event e=new RecordEngine.Event();
  e.kind=kind;e.activity=act;e.idName=id;e.text=text;
  e.cls="android.widget.Button";e.path="FrameLayout[0]/Button[1]";
  e.x=100;e.y=200;return e;}
 public static void main(String[] a){
  test("选择器四维评分",()->{
   RecordEngine.Selector hi=RecordEngine.selectorOf(
       ev("click","com.a.Main","btn_close","关闭"));
   assertTrue(hi.score>=RecordEngine.SCORE_HIGH,"id+文本高分 "+hi.score);
   RecordEngine.Event dup=ev("click","com.a.Main","","确定");
   dup.sameNameCount=4;
   RecordEngine.Selector lo=RecordEngine.selectorOf(dup);
   assertTrue(lo.score<hi.score,"同名惩罚 "+lo.score);
   RecordEngine.Event pos=ev("touch","com.a.Main","","");
   pos.cls="";pos.path="";
   assertTrue(RecordEngine.selectorOf(pos).score
       <RecordEngine.SCORE_MEDIUM,"只有位置封顶low");
   RecordEngine.Event fl=ev("click","io.flutter.embedding.Main","x","确定");
   fl.flutter=true;
   assertTrue(RecordEngine.selectorOf(fl).score
       <RecordEngine.SCORE_MEDIUM,"Flutter低置信");
   RecordEngine.Event dyn=ev("click","com.a.Main","","12秒");
   RecordEngine.Event sta=ev("click","com.a.Main","","跳过广告");
   assertTrue(RecordEngine.selectorOf(dyn).score
       <RecordEngine.selectorOf(sta).score,"动态文本降分");
  });
  test("状态机生成点击链与广告关闭点击",()->{
   List<RecordEngine.Event> evs=new ArrayList<RecordEngine.Event>();
   evs.add(ev("activity","com.a.Main","",""));
   evs.add(ev("click","com.a.Main","btn_start","开始"));
   RecordEngine.Event act2=ev("activity","com.a.Detail","","");
   evs.add(act2);
   evs.add(ev("click","com.a.Detail","ad_close","关闭广告"));
   evs.add(ev("mark","com.a.Detail","",""));
   evs.add(ev("touch","com.a.Detail","",""));
   RecordEngine.RuleSet rs=RecordEngine.generate("com.a",42,evs);
   assertTrue(rs.shadow,"默认影子");
   assertTrue(rs.versionCode==42,"指纹");
   boolean hasHide=false,hasClick=false,hasDisabled=false;
   for(RecordEngine.Step st:rs.steps){
    if("hide".equals(st.action))hasHide=true;
    if("click".equals(st.action)&&st.enabled)hasClick=true;
    if(!st.enabled)hasDisabled=true;
    assertTrue(st.timeoutMs>0&&!st.success.isEmpty(),"判据超时");
   }
   // P1-1 后：ad_close 关闭广告生成动态 click 不再 hide（V520 细测）
   assertTrue(!hasHide,"关闭广告按钮不再生成hide");
   assertTrue(hasClick,"普通点击成链");
   assertTrue(hasDisabled,"触摸低置信禁用");
   assertTrue(rs.steps.get(0).success.contains("com.a.Detail"),
       "成功判据跳转 "+rs.steps.get(0).success);
  });
  test("广告模式与列表指纹",()->{
   assertTrue(RecordEngine.isAdPattern(
       ev("click","com.a.Main","splash_skip","跳过")),"开屏跳过广告");
   assertTrue(!RecordEngine.isAdPattern(
       ev("click","com.a.Main","btn_ok","确定")),"普通按钮非广告");
   RecordEngine.Event item=ev("click","com.a.Main","","第一条");
   item.container="androidx.recyclerview.widget.RecyclerView/list";
   assertTrue(RecordEngine.listFingerprint(item).contains("第一条"),
       "容器+指纹不用下标");
  });
  test("影子判定宁可停下不乱点",()->{
   RecordEngine.Step st=new RecordEngine.Step();
   st.enabled=true;st.selector.score=90;
   assertTrue(RecordEngine.verdict(st,1,true,42,42)
       ==RecordEngine.Verdict.SHADOW_ONLY,"影子只描边");
   assertTrue(RecordEngine.verdict(st,1,false,42,42)
       ==RecordEngine.Verdict.EXECUTE,"正式执行");
   assertTrue(RecordEngine.verdict(st,0,false,42,42)
       ==RecordEngine.Verdict.STOP_NONE,"零命中停");
   assertTrue(RecordEngine.verdict(st,3,false,42,42)
       ==RecordEngine.Verdict.STOP_MULTI,"多命中停");
   assertTrue(RecordEngine.verdict(st,1,false,42,43)
       ==RecordEngine.Verdict.STOP_FINGERPRINT,"指纹不一致降级");
   st.selector.score=10;
   assertTrue(RecordEngine.verdict(st,1,false,42,42)
       ==RecordEngine.Verdict.STOP_LOW,"低置信停");
   st.enabled=false;st.selector.score=90;
   assertTrue(RecordEngine.verdict(st,1,false,42,42)
       ==RecordEngine.Verdict.STOP_DISABLED,"禁用停");
   assertTrue(RecordEngine.health(Arrays.asList(1,1,0,2))==50,"健康度");
   assertTrue(RecordEngine.health(null)==-1,"无数据健康度");
  });
  test("密码不录与脱敏",()->{
   assertTrue(RecordEngine.isPasswordField(0x81,"android.widget.EditText",""),
       "inputType密码");
   assertTrue(RecordEngine.isPasswordField(1,"","user_password"),"id密码");
   RecordEngine.Event e=ev("click","com.a.Login","pwd","secret123");
   e.password=true;e.desc="secret123";
   RecordEngine.sanitize(e);
   assertTrue(e.text.isEmpty()&&e.desc.isEmpty(),"密码文本清空");
   String enc=RecordEngine.encodeEvents("com.a",1,
       Arrays.asList(e));
   assertTrue(!enc.contains("secret123"),"导出无密码");
   RecordEngine.Recording back=RecordEngine.decodeEvents(enc);
   assertTrue(back.events.get(0).text.isEmpty(),"导入双查脱敏");
  });
  test("编码往返与校验和",()->{
   List<RecordEngine.Event> evs=Arrays.asList(
       ev("click","com.a.Main","btn;eq=1","文 本;="),
       ev("mark","com.a.Main","",""));
   RecordEngine.RuleSet rs=RecordEngine.generate("com.a",7,evs);
   String enc=RecordEngine.encodeRules(rs);
   RecordEngine.RuleSet back=RecordEngine.decodeRules(enc);
   assertTrue(back.steps.size()==rs.steps.size(),"步数往返");
   assertTrue(back.shadow&&back.versionCode==7,"头往返");
   assertTrue("btn;eq=1".equals(back.steps.get(0).selector.idName),
       "选择器分隔符转义往返 "+back.steps.get(0).selector.idName);
   String evEnc=RecordEngine.encodeEvents("com.a",7,evs);
   assertTrue(RecordEngine.decodeEvents(evEnc).events.size()==2,
       "事件往返");
   assertTrue(RecordEngine.crc32Hex(evEnc).length()==8,"crc格式");
   assertTrue(!RecordEngine.crc32Hex(evEnc)
       .equals(RecordEngine.crc32Hex(evEnc+"x")),"crc区分");
  });
  test("配置ruleSpec往返旧兼容身份键",()->{
   PluginConfig.Plugin p=new PluginConfig.Plugin();
   p.id="r1";p.type=PluginConfig.TYPE_UI_RULE;p.name="录制规则";
   p.target="com.a";p.ruleSpec="#rule v1 pkg=com.a vc=7 shadow=1\n"
       +"step\t0\thide\t\tid=ad_close;text=;desc=;cls=;path=;list=;x=1;y=2\t80\t1\t8000\tgone\t\n";
   List<PluginConfig.Plugin> one=new ArrayList<PluginConfig.Plugin>();
   one.add(p);
   List<PluginConfig.Plugin> back=PluginConfig.parse(
       PluginConfig.serialize(one));
   assertTrue(back.size()==1
       &&PluginConfig.TYPE_UI_RULE.equals(back.get(0).type)
       &&p.ruleSpec.equals(back.get(0).ruleSpec),"ruleSpec往返保真");
   PluginConfig.Plugin q=new PluginConfig.Plugin();
   q.id="r1";q.type=p.type;q.target="com.a";
   assertTrue(!PluginConfig.identityKey(p)
       .equals(PluginConfig.identityKey(q)),"改规则=新身份门控");
   List<PluginConfig.Plugin> old=PluginConfig.parse(
       "p2\t1\tcom.a\tmethod_hook\tH\tcom.a.Main\tfoo\t\tboolean:true\t1\t(Z)Z\t0=boolean:true\tcouldReward=boolean:true\n");
   assertTrue(old.size()==1&&old.get(0).ruleSpec.isEmpty(),"旧配置兼容");
   List<PluginConfig.Plugin> rec=PluginConfig.parse(
       "r2\t1\tcom.a\trecorder\t悬浮窗录制\n");
   assertTrue(PluginConfig.TYPE_RECORDER.equals(rec.get(0).type),
       "recorder类型解析");
  });
  test("注入层与前端接线",()->{
   String h=src("app/src/com/lvmancang/apkaistudio/HookEntry.java");
   assertTrue(h.contains("hookRecorderOnce"),"录制Hook接线");
   assertTrue(h.contains("performClick"),"点击录制");
   assertTrue(h.contains("dispatchTouchEvent"),"触摸观察");
   assertTrue(h.contains("recorder.onActivityResume"),"Activity分发");
   String r=src("app/src/com/lvmancang/apkaistudio/RecorderRuntime.java");
   assertTrue(r.contains("RECORDER_EXPORT"),"导出分片");
   assertTrue(r.contains("RECORDER_SHADOW"),"影子日志");
   assertTrue(r.contains("RECORDER_STOP"),"停步日志");
   assertTrue(r.contains("setClickable(false)"),"描边不吃触摸");
   String chat=src("app/web/chat.js");
   assertTrue(chat.contains("recorder_import"),"AI工具");
   assertTrue(chat.contains("parseRecorderExport"),"导入解析");
   assertTrue(chat.contains("rule_spec"),"rule_spec参数");
   assertTrue(src("app/web/index.tpl.html").contains("悬浮窗录制"),
       "工具箱/插件中心入口");
   assertTrue(src("app/web/core.js").contains("CAPABILITY_VERSION='cap-48'"),
       "cap-14");
   assertTrue(src("app/src/com/lvmancang/apkaistudio/MainActivity.java")
       .contains("recorderGenerate"),"生成桥");
  });
  test("版本6.6.0/code142一致",()->{
   assertTrue(src("app/web/core.js").contains("APP_VERSION='10.0.0'"),
       "APP_VERSION");
   String bs=src("build.sh");
   assertTrue(bs.contains("VERSION_NAME:-10.0.0}"),"build版本名");
   assertTrue(bs.contains("VERSION_CODE:-186}"),"build版本码");
  });
  System.out.println("V510: "+pass+" pass / "+fail+" fail");
  if(fail>0)System.exit(1);
 }
}

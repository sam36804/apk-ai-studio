package com.lvmancang.apkaistudio;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
/** sam 复核 P1 五项回归探针（阶段1，未升版本号）。 */
public class V520JavaTest{
 static int pass=0,fail=0;interface Body{void run()throws Exception;}
 static void test(String n,Body b){try{b.run();pass++;System.out.println("PASS [v520] "+n);}catch(Throwable e){fail++;System.out.println("FAIL [v520] "+n+" :: "+e);}}
 static void assertTrue(boolean c,String m){if(!c)throw new AssertionError(m);}
 static String src(String p)throws Exception{return new String(Files.readAllBytes(new File(p).toPath()),"UTF-8");}
 static RecordEngine.Event ev(String kind,String act,String id,String text){
  RecordEngine.Event e=new RecordEngine.Event();
  e.kind=kind;e.activity=act;e.idName=id;e.text=text;
  e.cls="android.widget.Button";e.path="FrameLayout[0]/Button[1]";
  e.x=100;e.y=200;return e;}
 static RecordEngine.Step only(RecordEngine.RuleSet rs){
  assertTrue(rs.steps.size()==1,"应只有1步 实际"+rs.steps.size());
  return rs.steps.get(0);}
 public static void main(String[] a){
  test("P1-1广告关闭跳过生成动态click广告本体hide",()->{
   // 关闭广告按钮：click 动态，不 hide
   RecordEngine.Step close=only(RecordEngine.generate("com.a",1,
       Arrays.asList(ev("click","com.a.Main","ad_close","关闭广告"))));
   assertTrue("click".equals(close.action)&&close.dynamic,
       "关闭广告应动态click 实际"+close.action+"/"+close.dynamic);
   // 开屏跳过：click 动态
   RecordEngine.Step skip=only(RecordEngine.generate("com.a",1,
       Arrays.asList(ev("click","com.a.Splash","splash_skip","跳过"))));
   assertTrue("click".equals(skip.action)&&skip.dynamic,"跳过应动态click");
   // 广告本体 banner：hide 动态
   RecordEngine.Step banner=only(RecordEngine.generate("com.a",1,
       Arrays.asList(ev("click","com.a.Main","ad_banner","广告"))));
   assertTrue("hide".equals(banner.action)&&banner.dynamic,"banner应hide");
   // 标记关闭按钮：保留 click，不生成 hide
   RecordEngine.RuleSet marked=RecordEngine.generate("com.a",1,
       Arrays.asList(ev("click","com.a.Main","","×"),
                     ev("mark","com.a.Main","","")));
   assertTrue(marked.steps.size()==1
       &&"click".equals(marked.steps.get(0).action),
       "标记×应只剩click 实际"+marked.steps.size());
   // 标记广告容器：hide 且撤掉先前 click 步（不回放点广告）
   RecordEngine.RuleSet markedAd=RecordEngine.generate("com.a",1,
       Arrays.asList(ev("click","com.a.Main","promo_box","限时活动"),
                     ev("mark","com.a.Main","","")));
   assertTrue(markedAd.steps.size()==1
       &&"hide".equals(markedAd.steps.get(0).action),
       "标记容器应只剩hide 实际"+markedAd.steps.size());
   // id 分段判定不误伤 enclosed
   assertTrue(!RecordEngine.isCloseSkipPattern(
       ev("click","com.a.Main","enclosed_box","活动")),"enclosed误判close");
   assertTrue(RecordEngine.isCloseSkipPattern(
       ev("click","com.a.Main","btn_close","")),"btn_close应关闭类");
   // dynamic 编码往返 + 旧规格无 dynamic 列兼容
   RecordEngine.RuleSet rs=RecordEngine.generate("com.a",1,
       Arrays.asList(ev("click","com.a.Main","ad_close","关闭广告")));
   RecordEngine.RuleSet back=RecordEngine.decodeRules(
       RecordEngine.encodeRules(rs));
   assertTrue(back.steps.get(0).dynamic
       &&"click".equals(back.steps.get(0).action),"dynamic往返");
   RecordEngine.RuleSet old=RecordEngine.decodeRules(
       "#rule v1 pkg=com.a vc=1 shadow=1\nstep\t0\thide\t\tid=ad;text=;desc=;cls=;path=;list=;x=1;y=2\t80\t1\t8000\tgone\t\n");
   assertTrue(old.steps.size()==1&&!old.steps.get(0).dynamic,"旧规格兼容");
  });
  test("P1-2影子指针与正式分离走完重置",()->{
   String specShadow="#rule v1 pkg=com.a vc=1 shadow=1\n";
   String specExec="#rule v1 pkg=com.a vc=1 shadow=0\n";
   assertTrue(!RecordEngine.ptrKey("p1",true,specShadow)
       .equals(RecordEngine.ptrKey("p1",false,specExec)),
       "影子/正式指针键须不同");
   assertTrue(!RecordEngine.ptrKey("p1",true,specShadow)
       .equals(RecordEngine.ptrKey("p1",true,specShadow+"x")),
       "改规格须换指针键从头");
   List<RecordEngine.Step> steps=new ArrayList<RecordEngine.Step>();
   RecordEngine.Step dyn=new RecordEngine.Step();
   dyn.idx=0;dyn.action="click";dyn.dynamic=true;steps.add(dyn);
   RecordEngine.Step c1=new RecordEngine.Step();
   c1.idx=1;c1.action="click";steps.add(c1);
   RecordEngine.Step c2=new RecordEngine.Step();
   c2.idx=2;c2.action="click";steps.add(c2);
   // ptr=链内序号：动态步 idx0 插队不占链序号，2 个链步走完=2
   assertTrue(!RecordEngine.clickChainDone(steps,0),"链未走完误报done");
   assertTrue(!RecordEngine.clickChainDone(steps,1),"末步未走误报done");
   assertTrue(RecordEngine.clickChainDone(steps,2),"链走完应done重置");
   String r=src("app/src/com/lvmancang/apkaistudio/RecorderRuntime.java");
   assertTrue(r.contains("RecordEngine.ptrKey(p.id, rs.shadow, p.ruleSpec)"),
       "运行时须用分离指针键");
   assertTrue(r.contains("clickChainDone(rs.steps, next)"),
       "影子走完须重置指针");
   assertTrue(r.contains("clickPtr.remove(ptrKey)"),"重置须删影子指针");
   assertTrue(r.contains("chainOrdinal"),"指针须按链内序号非步idx");
  });
  test("P1-3performClick返回值记失败停步",()->{
   String r=src("app/src/com/lvmancang/apkaistudio/RecorderRuntime.java");
   assertTrue(r.contains("ok = target.performClick();"),
       "须接 performClick 返回值");
   assertTrue(!r.contains("else if (\"click\".equals(st.action)) target.performClick();"),
       "不得忽略返回值裸调用");
   assertTrue(r.contains("RECORDER_FAIL"),"失败须记 RECORDER_FAIL");
   assertTrue(r.contains("failedSteps.add(failKey)"),"失败步须停步不重试");
   assertTrue(r.contains("if (ok) {"),"只有成功才推进/报成功");
   assertTrue(r.contains("private boolean execute("),"execute须返回成败");
  });
  test("P1-4录制页强停读手填包名",()->{
   String tpl=src("app/web/index.tpl.html");
   assertTrue(tpl.contains("onclick=\"recorderRestartUi()\">强停重启目标"),
       "录制页强停按钮须走 recorderRestartUi");
   String chat=src("app/web/chat.js");
   assertTrue(chat.contains("function recorderRestartUi()"),"recorderRestartUi存在");
   assertTrue(chat.contains("lsposedRestartTarget(pkg,'recorderResult')"),
       "录制页强停须传手填包名且结果写回录制页");
   assertTrue(chat.contains("function lsposedRestartTarget(pkgOverride,resultId)"),
       "强停函数须支持显式包名");
  });
  test("P1-5扫描截断明示不确定",()->{
   RecordEngine.Step st=new RecordEngine.Step();
   st.enabled=true;st.selector.score=90;
   assertTrue(RecordEngine.verdict(st,1,false,1,1,true)
       ==RecordEngine.Verdict.STOP_TRUNCATED,"截断正式执行须停步");
   assertTrue(RecordEngine.verdict(st,1,false,1,1,false)
       ==RecordEngine.Verdict.EXECUTE,"未截断正常执行");
   assertTrue(RecordEngine.verdict(st,1,true,1,1,true)
       ==RecordEngine.Verdict.SHADOW_ONLY,"截断影子只描边");
   // 录制侧唯一性未知：评分封顶不高分，成功判据明示，编码往返
   RecordEngine.Event e=ev("click","com.a.Main","ad_close","关闭广告");
   e.sameNameUnknown=true;
   RecordEngine.Selector sel=RecordEngine.selectorOf(e);
   assertTrue(sel.uniqueUnknown&&sel.score<RecordEngine.SCORE_HIGH,
       "唯一性未知不得高分 "+sel.score);
   RecordEngine.RuleSet rs=RecordEngine.generate("com.a",1,Arrays.asList(e));
   assertTrue(rs.steps.get(0).success.contains("唯一性未确认"),
       "成功判据须明示唯一性未确认");
   RecordEngine.RuleSet back=RecordEngine.decodeRules(
       RecordEngine.encodeRules(rs));
   assertTrue(back.steps.get(0).selector.uniqueUnknown,"unk编码往返");
   String evEnc=RecordEngine.encodeEvents("com.a",1,Arrays.asList(e));
   assertTrue(RecordEngine.decodeEvents(evEnc).events.get(0).sameNameUnknown,
       "事件唯一性未知往返");
   String r=src("app/src/com/lvmancang/apkaistudio/RecorderRuntime.java");
   assertTrue(r.contains("truncatedOut[0] = true"),"collect封顶须置截断标记");
   assertTrue(r.contains("扫描封顶截断，唯一性未确认"),"停步日志须明示截断");
   assertTrue(r.contains("e.sameNameUnknown = trunc[0]"),"录制须带截断标记");
  });
  System.out.println("V520: "+pass+" pass / "+fail+" fail");
  if(fail>0)System.exit(1);
 }
}

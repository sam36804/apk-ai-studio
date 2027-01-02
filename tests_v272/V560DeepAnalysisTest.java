package com.lvmancang.apkaistudio;
import java.io.File;import java.nio.file.*;import java.util.*;
public class V560DeepAnalysisTest{
 static int pass=0,fail=0;interface Body{void run()throws Exception;}
 static void test(String n,Body b){try{b.run();pass++;System.out.println("PASS [v560] "+n);}catch(Throwable e){fail++;System.out.println("FAIL [v560] "+n+" :: "+e);}}
 static void assertTrue(boolean c,String m){if(!c)throw new AssertionError(m);}
 static String src(String p)throws Exception{
  String s=new String(Files.readAllBytes(new File(p).toPath()),"UTF-8");
  if(p.endsWith("MainActivity.java")){String[] ps={"ActivityProcessBase","BridgeCore","BridgeMcpHttp","BridgeDevice","BridgeWorkspaceOpen","BridgeWorkspaceFiles","BridgePack","BridgeSearchFiles","BridgePlugin","BridgeCapture","BridgeBundle","BridgeShellSandbox","BridgeManifestDexEdit","BridgeInstall","BridgeSnapshot","BridgeDexTools","BridgeAnalysis","BridgeMiscUpdate","Bridge"};
   for(String n:ps){File f=new File(p.replace("MainActivity.java",n+".java"));
    if(f.isFile()){String t=new String(Files.readAllBytes(f.toPath()),"UTF-8");
     int cut=t.indexOf("// ---- 各职责层方法抽象声明"); if(cut>=0)t=t.substring(0,cut);
     s+="\n"+t;}}}
  return s;}
 public static void main(String[] a){
  test("域名提取+集合差异计数截断明示",()->{
   Set<String> d=DeepAnalysis.extractDomains(Arrays.asList("https://api.example.com/v1?x=1","wss://push.example.org/ws","no url"));
   assertTrue(d.contains("api.example.com")&&d.contains("push.example.org")&&d.size()==2,""+d);
   String s=DeepAnalysis.diffSets("permissions",new TreeSet<String>(Arrays.asList("A","B")),new TreeSet<String>(Arrays.asList("B","C")),50);
   assertTrue(s.contains("added=1")&&s.contains("+ C")&&s.contains("- A"),s);
  });
  test("脱敏补access_token/client_secret且sessionId不误伤",()->{
   String s=BundleBlock.scrubPublicText("https://x.test/?access_token=abc123&client_secret=def456&ok=1");
   assertTrue(!s.contains("abc123")&&!s.contains("def456")&&s.contains("ok=1"),s);
   String s2=StabilityGuard.scrubLog("sessionId=keepme session=dropme");
   assertTrue(s2.contains("keepme")&&!s2.contains("dropme"),s2);
  });
  test("StabilityGuard限额与ZipGuard一致+生产接线",()->{
   assertTrue(StabilityGuard.MAX_ENTRIES==ZipGuard.MAX_ZIP_ENTRIES,"entries");
   assertTrue(src("app/src/com/lvmancang/apkaistudio/FlightRecorder.java").contains("StabilityGuard.scrubLog"),"flight wire");
   assertTrue(src("app/src/com/lvmancang/apkaistudio/ProjectOps.java").contains("StabilityGuard.checkArchive"),"project wire");
  });
  test("深度分析工具三处接线+重型守卫",()->{
   assertTrue(src("app/src/com/lvmancang/apkaistudio/ToolSpecs.java").contains("apk_deep_analysis"),"spec");
   assertTrue(src("app/web/core.js").contains("apk_deep_analysis"),"core");
   String chat=src("app/web/chat.js");
   assertTrue(chat.contains("name:'apk_deep_analysis'")&&chat.contains("bridgeCall('deepAnalysis'"),"chat");
   assertTrue(src("app/src/com/lvmancang/apkaistudio/MainActivity.java").contains("DeepAnalysis.apkDiffExtra"),"compare extra");
   assertTrue(MemoryGuard.heavyMustRefuse("apk_deep_analysis",950,1000),"guard");
  });
  test("真实dex概览/继承/候选/调用路径歧义",()->{
   Path dex=Paths.get("build/dex/classes.dex");
   assertTrue(Files.exists(dex),"先 build.sh 生成真实 dex");
   DexIndex idx=new DexIndex(Files.readAllBytes(dex));
   String ov=DeepAnalysis.overview(idx);
   assertTrue(ov.contains("definedClasses=")&&ov.contains("静态不确定"),ov);
   String inh=DeepAnalysis.inheritance(idx,"com.lvmancang.apkaistudio.DeepAnalysis",10);
   assertTrue(inh.contains("superclass=Ljava/lang/Object;"),inh);
   String cand=DeepAnalysis.candidates(idx,"apk_deep_analysis",5);
   assertTrue(cand.contains("candidates=")&&cand.contains("不认定业务功能"),cand);
   String amb=DeepAnalysis.callPath(idx,"onCreate","onCreate",6);
   assertTrue(amb.startsWith("ERROR:"),amb);
   idx.close();
  });
  test("版本6.6.0/code142/cap-28+审计强化",()->{
   assertTrue(src("app/web/core.js").contains("APP_VERSION='10.0.0'"),"core");
   assertTrue(src("app/web/core.js").contains("CAPABILITY_VERSION='cap-48'"),"cap");
   String bs=src("build.sh");assertTrue(bs.contains("VERSION_NAME:-10.0.0}")&&bs.contains("VERSION_CODE:-186}"),"build");
   String audit=src("tools/release_audit.py");
   assertTrue(audit.contains("access[_-]?token")&&audit.contains("*.keystore"),"audit");
  });
  System.out.println("V560 "+pass+" PASS "+fail+" FAIL");if(fail>0)System.exit(1);
 }
}

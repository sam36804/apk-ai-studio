package com.lvmancang.apkaistudio;
import java.io.*;
import java.nio.file.Files;
public class V4428JavaTest{
 static int pass=0,fail=0;interface Body{void run()throws Exception;}
 static void test(String n,Body b){try{b.run();pass++;System.out.println("PASS [v4428] "+n);}catch(Throwable e){fail++;System.out.println("FAIL [v4428] "+n+" :: "+e);}}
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
  test("dexContext进重型锁/guarded/字段方法封顶200",()->{
   String s=src("app/src/com/lvmancang/apkaistudio/MainActivity.java");
   assertTrue(s.contains("withHeavyLock(\"dex_context\""),"dex_context进锁");
   assertTrue(s.contains("readGuardedFile(f, \"dex 类上下文查询\")"),"guarded读取");
   assertTrue(s.contains("Math.min(ci.methods.size(), 200)"),"方法封顶200");
   assertTrue(s.contains("Math.min(ci.fields.size(), 200)"),"字段封顶200");
   assertTrue(!s.contains("byte[] data = java.nio.file.Files.readAllBytes(f.toPath());\n                    try {\n                        DexTools.ClassInfo"),
     "dexContext不再裸readAllBytes");
  });
  test("巨方法/字段候选列表封顶50",()->{
   String s=src("app/src/com/lvmancang/apkaistudio/DexIndex.java");
   assertTrue(s.split("out.size\\(\\) >= 50").length-1>=4,"四处封顶50");
   assertTrue(s.contains("at least 50 candidates, capped"),"歧义明示封顶");
  });
  test("断点恢复前端接线/版本一致",()->{
   String core=src("app/web/core.js"),agent=src("app/web/agent.js"),chat=src("app/web/chat.js");
   assertTrue(core.contains("APP_VERSION='10.0.0'"),"APP_VERSION 5.1.1");
   assertTrue(core.contains("CAPABILITY_VERSION='cap-48'"),"cap-14");
   assertTrue(core.contains("function persistCheckpoint"),"persistCheckpoint");
   assertTrue(core.contains("if(m.role==='system')return;"),"system不落盘");
   assertTrue(agent.contains("【断点恢复】"),"恢复指令");
   assertTrue(agent.contains("persistCheckpoint(run,msgs,'tool-done')"),"工具批后落盘");
   assertTrue(chat.contains("继续任务"),"继续任务按钮");
   String main=src("app/src/com/lvmancang/apkaistudio/MainActivity.java");
   assertTrue(main.contains("public String diagnoseExport"),"diagnoseExport桥");
   assertTrue(main.contains("中断任务/断点摘要"),"合并导出摘要");
   assertTrue(core.contains("function renderDiagnose"),"renderDiagnose");
   String build=src("build.sh");
   assertTrue(build.contains("VERSION_NAME:-10.0.0")&&build.contains("VERSION_CODE:-186"),"build版本118");
  });
  System.out.println("V4428: "+pass+" pass / "+fail+" fail");
  if(fail>0)System.exit(1);
 }
}

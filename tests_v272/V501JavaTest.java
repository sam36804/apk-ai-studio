package com.lvmancang.apkaistudio;
import java.io.*;
import java.nio.file.Files;
public class V501JavaTest{
 static int pass=0,fail=0;interface Body{void run()throws Exception;}
 static void test(String n,Body b){try{b.run();pass++;System.out.println("PASS [v501] "+n);}catch(Throwable e){fail++;System.out.println("FAIL [v501] "+n+" :: "+e);}}
 static void assertTrue(boolean c,String m){if(!c)throw new AssertionError(m);}
 static String src(String p)throws Exception{
  String s=new String(Files.readAllBytes(new File(p).toPath()),"UTF-8");
  if(p.endsWith("MainActivity.java")){String[] ps={"ActivityProcessBase","BridgeCore","BridgeMcpHttp","BridgeDevice","BridgeWorkspaceOpen","BridgeWorkspaceFiles","BridgePack","BridgeSearchFiles","BridgePlugin","BridgeCapture","BridgeBundle","BridgeShellSandbox","BridgeManifestDexEdit","BridgeInstall","BridgeSnapshot","BridgeDexTools","BridgeAnalysis","BridgeMiscUpdate","Bridge"};
   for(String n:ps){File f=new File(p.replace("MainActivity.java",n+".java"));
    if(f.isFile()){String t=new String(Files.readAllBytes(f.toPath()),"UTF-8");
     int cut=t.indexOf("// ---- 各职责层方法抽象声明"); if(cut>=0)t=t.substring(0,cut);
     s+="\n"+t;}}}
  return s;}
 static final long M=1024L*1024;
 public static void main(String[] a){
  test("重型守卫临界拒绝口径",()->{
   // 真机 492MB/512MB=96% 临界：建索引类全拒
   for(String w:new String[]{"dex_index","unified_search","dex_xref",
       "method_detail","smali_export","smali_patch","dex_context"})
    assertTrue(MemoryGuard.heavyMustRefuse(w,492*M,512*M),w+"临界拒绝");
   // analyze/search/dex_search 清缓存后走逐文件守卫，不整拒
   for(String w:new String[]{"analyze","search_workspace","dex_search"})
    assertTrue(!MemoryGuard.heavyMustRefuse(w,492*M,512*M),w+"不整拒");
   // 88% 高压未临界不拒（先清缓存+GC）；正常堆不拒
   assertTrue(!MemoryGuard.heavyMustRefuse("smali_export",450*M,512*M),"88%不拒");
   assertTrue(!MemoryGuard.heavyMustRefuse("smali_export",100*M,512*M),"正常不拒");
   String msg=MemoryGuard.heavyRefuseMessage("smali_export",492*M,512*M);
   assertTrue(MemoryGuard.isGuardRefusal(msg),"守卫拒绝可识别");
   assertTrue(msg.contains("未回退整份读 dex"),"明示不回退");
   assertTrue(!MemoryGuard.isGuardRefusal("dex 文件变化"),"普通失败不误判守卫");
   assertTrue(!MemoryGuard.isGuardRefusal(null),"null不误判");
  });
  test("dex缓存常驻封顶决策",()->{
   assertTrue(MemoryGuard.shouldRetainDexCache(100*M,512*M,50*M),"小索引正常保留");
   assertTrue(!MemoryGuard.shouldRetainDexCache(100*M,512*M,200*M),"估算超128MB不保留");
   assertTrue(!MemoryGuard.shouldRetainDexCache(450*M,512*M,50*M),"高压不保留");
   assertTrue(DexIndex.XREF_TOTAL_STORE_CAP==200000,"xref总量封顶");
   String d=src("app/src/com/lvmancang/apkaistudio/DexIndex.java");
   assertTrue(d.contains("storedRefCount >= XREF_TOTAL_STORE_CAP"),"总量封顶接线");
   assertTrue(d.contains("estimatedRetainedBytes"),"常驻估算");
   assertTrue(d.contains("MAX_CACHED_CHARS"),"字符串缓存字符封顶");
  });
  test("守卫拒绝不回退接线",()->{
   String s=src("app/src/com/lvmancang/apkaistudio/MainActivity.java");
   assertTrue(s.contains("String heavyGate(String what)"),"入口守卫");
   assertTrue(s.contains("String gate = heavyGate(what);"),"重型锁入口过守卫");
   assertTrue(s.contains("heavyGate(\"smali_patch\")"),"smali_patch过守卫");
   int guards=s.split("isGuardRefusal",-1).length-1;
   assertTrue(guards>=3,"unified/smali_export/smali_patch三处不回退:"+guards);
   assertTrue(s.contains("readGuardedFile(f, \"smali 补丁 dex\")"),"补丁整份读过守卫");
   assertTrue(s.contains("shouldRetainDexCache"),"缓存保留决策接线");
  });
  test("旧Activity不被静态监听器保留",()->{
   String s=src("app/src/com/lvmancang/apkaistudio/MainActivity.java");
   assertTrue(s.contains("WeakReference<MainActivity>"),"弱引用当前实例");
   assertTrue(s.contains("readConfigForHook(act)"),"监听器走弱引用act不捕获this");
   assertTrue(s.contains("bridge.trimMemory()"),"销毁清缓存");
   assertTrue(s.contains("activitySeq="),"SESSION实例序号");
   assertTrue(s.contains("processAgeMs="),"SESSION进程存活时长");
   assertTrue(s.contains("heapBaseline="),"SESSION堆基线");
   assertTrue(s.contains("非冷启动高压基线"),"高压基线标注");
   assertTrue(s.contains("JS_QUEUE_MAX_CHARS"),"JS回调队列封顶");
  });
  test("启动listProjects去重与单飞",()->{
   String s=src("app/src/com/lvmancang/apkaistudio/MainActivity.java");
   assertTrue(s.contains("synchronized (listProjectsLock)"),"listProjects单飞");
   assertTrue(s.contains("synchronized (listAppsLock)"),"listApps单飞");
   String chat=src("app/web/chat.js");
   assertTrue(chat.contains("_projectsInFlight"),"JS在途合并projects");
   assertTrue(chat.contains("_appsInFlight"),"JS在途合并apps");
  });
  test("版本6.6.0/code142一致",()->{
   assertTrue(src("app/web/core.js").contains("APP_VERSION='10.0.0'"),"APP_VERSION");
   String bs=src("build.sh");
   assertTrue(bs.contains("VERSION_NAME:-10.0.0}"),"build版本名");
   assertTrue(bs.contains("VERSION_CODE:-186}"),"build版本码");
   assertTrue(src("app/src/com/lvmancang/apkaistudio/MainActivity.java")
       .contains("闪退记录 v10.0.0"),"飞行记录版本");
  });
  System.out.println("V501: "+pass+" pass / "+fail+" fail");
  if(fail>0)System.exit(1);
 }
}

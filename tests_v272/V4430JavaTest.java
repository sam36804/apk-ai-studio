package com.lvmancang.apkaistudio;
import java.io.*;
import java.nio.file.Files;
public class V4430JavaTest{
 static int pass=0,fail=0;interface Body{void run()throws Exception;}
 static void test(String n,Body b){try{b.run();pass++;System.out.println("PASS [v4430] "+n);}catch(Throwable e){fail++;System.out.println("FAIL [v4430] "+n+" :: "+e);}}
 static void assertTrue(boolean c,String m){if(!c)throw new AssertionError(m);}
 static String src(String p)throws Exception{
  String s=new String(Files.readAllBytes(new File(p).toPath()),"UTF-8");
  if(p.endsWith("MainActivity.java")){String[] ps={"ActivityProcessBase","BridgeCore","BridgeMcpHttp","BridgeDevice","BridgeWorkspaceOpen","BridgeWorkspaceFiles","BridgePack","BridgeSearchFiles","BridgePlugin","BridgeCapture","BridgeBundle","BridgeShellSandbox","BridgeManifestDexEdit","BridgeInstall","BridgeSnapshot","BridgeDexTools","BridgeAnalysis","BridgeMiscUpdate","Bridge"};
   for(String n:ps){File f=new File(p.replace("MainActivity.java",n+".java"));
    if(f.isFile()){String t=new String(Files.readAllBytes(f.toPath()),"UTF-8");
     int cut=t.indexOf("// ---- 各职责层方法抽象声明"); if(cut>=0)t=t.substring(0,cut);
     s+="\n"+t;}}}
  return s;}
 static final String WS="/sdcard/APK工坊/projects/tech.pingx.watchface";
 static boolean blocked(String cmd){return !InjectGuard.shellBlockReason(cmd,WS).isEmpty();}
 public static void main(String[] a){
  test("插件模式cd/for只读组合放行",()->{
   assertTrue(!blocked("cd "+WS+" && grep -r Reward classes.dex"),"cd+grep放行");
   assertTrue(!blocked("cd "+WS+" && ls -la"),"cd+ls放行");
   assertTrue(!blocked("for f in "+WS+"/*.dex; do grep -a Reward \"$f\"; done"),"for+grep放行");
   assertTrue(!blocked("for f in "+WS+"/*.dex; do echo \"$f\"; done"),"for+echo放行");
   assertTrue(!blocked("if grep -q Reward "+WS+"/classes.dex; then echo yes; fi"),"if只读放行");
   assertTrue(!blocked("while read -r f; do grep Reward \"$f\"; done < "+WS+"/list.txt"),"while read放行");
  });
  test("cd/for后相对写仍拦",()->{
   assertTrue(blocked("cd "+WS+" && mv classes.dex /tmp/"),"cd后mv相对源拦");
   assertTrue(blocked("for f in "+WS+"/*.dex; do mv \"$f\" /tmp/; done"),"for变量mv拦");
   assertTrue(blocked("cd "+WS+" && rm classes.dex"),"cd后rm拦");
   assertTrue(blocked("cd "+WS+" && echo x > out.txt"),"cd后重定向拦");
   assertTrue(blocked("for f in "+WS+"/*.dex; do rm \"$f\"; done"),"for变量rm拦");
   assertTrue(blocked("cd "+WS+" && sed -i s/a/b/ classes.dex"),"cd后sed -i拦");
  });
  test("dex_search内存守卫/OOM兜底接线",()->{
   String s=src("app/src/com/lvmancang/apkaistudio/MainActivity.java");
   assertTrue(s.contains("内存守卫跳过"),"逐dex守卫跳过明示");
   assertTrue(s.contains("catch(Throwable e){"),"逐dex catch Throwable");
   String d=src("app/src/com/lvmancang/apkaistudio/DexTools.java");
   assertTrue(d.contains("MAX_CACHED_CHARS"),"字符串缓存字符封顶");
   assertTrue(d.contains("MAX_CACHED_STRING_CHARS"),"超长单串不缓存");
   assertTrue(d.contains("hit.length() > 2000"),"命中串封顶存储");
  });
  test("后台保活:回调Handler调度/宽限停/权限请求",()->{
   String s=src("app/src/com/lvmancang/apkaistudio/MainActivity.java");
   assertTrue(s.contains("flightForeground ? 20 : 500"),"后台回调大批量投递");
   assertTrue(!s.contains("webView.postDelayed"),"回调不再绑View帧");
   assertTrue(s.contains("keepAliveStopTask"),"保活90秒宽限停");
   assertTrue(s.contains("requestKeepAlivePermissionsOnce"),"通知/电池豁免请求");
   String m=src("app/AndroidManifest.xml");
   assertTrue(m.contains("POST_NOTIFICATIONS"),"通知权限声明");
   assertTrue(m.contains("REQUEST_IGNORE_BATTERY_OPTIMIZATIONS"),"电池豁免声明");
   assertTrue(src("app/web/core.js").contains("chatQueue.length>0"),"队列不关保活");
  });
  test("版本6.6.0/code142一致",()->{
   assertTrue(src("app/web/core.js").contains("APP_VERSION='10.0.0'"),"APP_VERSION");
   String bs=src("build.sh");
   assertTrue(bs.contains("VERSION_NAME:-10.0.0}"),"build版本名");
   assertTrue(bs.contains("VERSION_CODE:-186}"),"build版本码");
  });
  System.out.println("V4430: "+pass+" pass / "+fail+" fail");
  if(fail>0)System.exit(1);
 }
}

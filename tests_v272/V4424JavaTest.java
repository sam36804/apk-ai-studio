package com.lvmancang.apkaistudio;
import java.io.*;
import java.nio.file.Files;
public class V4424JavaTest{
 static int pass=0,fail=0;interface Body{void run()throws Exception;}
 static void test(String n,Body b){try{b.run();pass++;System.out.println("PASS [v4424] "+n);}catch(Throwable e){fail++;System.out.println("FAIL [v4424] "+n+" :: "+e);}}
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
  final long since=1700000000000L; // epoch 秒 1700000000
  final String pkg="com.example.app";
  test("native崩溃段:tombstone多行标记检出且段不截成一行",()->{
   String log=
    "1700000001.100  1234  1234 F libc    : Fatal signal 11 (SIGSEGV), code 1 in tid 1234\n"
   +"1700000001.200  2000  2000 F DEBUG   : *** *** *** *** *** *** *** ***\n"
   +"1700000001.201  2000  2000 F DEBUG   : pid: 1234, tid: 1234, name: example.app  >>> com.example.app <<<\n"
   +"1700000001.202  2000  2000 F DEBUG   : signal 11 (SIGSEGV), code 1 (SEGV_MAPERR), fault addr 0x0\n"
   +"1700000001.203  2000  2000 F DEBUG   : Cause: null pointer dereference\n"
   +"1700000001.204  2000  2000 F DEBUG   : backtrace:\n"
   +"1700000001.205  2000  2000 F DEBUG   :       #00 pc 0001234  /data/app/libx.so\n";
   String seg=CrashLog.findCrashSegment(log,pkg,since);
   assertTrue(seg!=null,"native段应检出");
   assertTrue(seg.contains(">>> com.example.app <<<")
    &&seg.contains("Cause:")&&seg.contains("backtrace"),
    "段应含tombstone多行不截断: "+seg);
  });
  test("ANR段:检出/旧ANR不冒充/别包ANR不冒充",()->{
   String log=
    "1700000002.000  1000  1000 E ActivityManager: ANR in com.example.app (com.example.app/.MainActivity)\n"
   +"1700000002.001  1000  1000 E ActivityManager: PID: 1234\n"
   +"1700000002.002  1000  1000 E ActivityManager: Reason: Input dispatching timed out\n";
   String seg=CrashLog.findCrashSegment(log,pkg,since);
   assertTrue(seg!=null&&seg.contains("ANR in com.example.app"),"ANR应检出: "+seg);
   String old=log.replace("1700000002","1699999999");
   assertTrue(CrashLog.findCrashSegment(old,pkg,since)==null,
    "启动前旧ANR不冒充");
   String other=log.replace("com.example.app","com.other.app");
   assertTrue(CrashLog.findCrashSegment(other,pkg,since)==null,
    "别包ANR不冒充");
   String sub=log.replace("com.example.app","com.example.app2");
   assertTrue(CrashLog.findCrashSegment(sub,pkg,since)==null,
    "子串包名不冒充");
  });
  test("误判防线:应用自打SIGSEGV字样/>>>普通日志不算崩溃",()->{
   String log=
    "1700000003.000  1234  1234 D MyApp   : handling SIGSEGV test case for com.example.app\n"
   +"1700000003.100  1234  1234 D MyApp   : >>> entering com.example.app screen\n"
   +"1700000003.200  1234  1234 I MyApp   : started ok com.example.app\n";
   assertTrue(CrashLog.findCrashSegment(log,pkg,since)==null,
    "普通日志含信号名/>>>不应误判");
   // Java FATAL 原路径仍检出
   String fatal=
    "1700000004.000  1234  1234 E AndroidRuntime: FATAL EXCEPTION: main\n"
   +"1700000004.001  1234  1234 E AndroidRuntime: Process: com.example.app, PID: 1234\n"
   +"1700000004.002  1234  1234 E AndroidRuntime: java.lang.RuntimeException: boom\n";
   String seg=CrashLog.findCrashSegment(fatal,pkg,since);
   assertTrue(seg!=null&&seg.contains("FATAL EXCEPTION"),"FATAL仍检出");
  });
  test("探活窗口4-15秒常量与接线",()->{
   assertTrue(InstallPlan.PROBE_MIN_ALIVE_MS==4000L,"最短4秒");
   assertTrue(InstallPlan.PROBE_MAX_WAIT_MS==15000L,"最长15秒");
   assertTrue(InstallPlan.PROBE_WINDOW_NOTE.contains("至少观察 4 秒")
    &&InstallPlan.PROBE_WINDOW_NOTE.contains("最长等 15 秒")
    &&InstallPlan.PROBE_WINDOW_NOTE.contains("native 信号/ANR"),
    "窗口说明口径: "+InstallPlan.PROBE_WINDOW_NOTE);
   String main=src("app/src/com/lvmancang/apkaistudio/MainActivity.java");
   assertTrue(main.contains("InstallPlan.PROBE_MAX_WAIT_MS")
    &&main.contains("InstallPlan.PROBE_MIN_ALIVE_MS")
    &&!main.contains("startMs + 8000"),"MainActivity探活接线");
   String chat=src("app/web/chat.js");
   assertTrue(chat.contains("窗口4-15秒"),"工具描述窗口同步");
  });
  test("版本6.6.0/code142三处一致",()->{
   assertTrue(src("app/web/core.js").contains("APP_VERSION='10.0.0'"),
    "core.js版本");
   String bs=src("build.sh");
   assertTrue(bs.contains("VERSION_NAME:-10.0.0}"),"build.sh版本名");
   assertTrue(bs.contains("VERSION_CODE:-186}"),"build.sh版本码");
  });
  System.out.println("V4424JavaTest pass="+pass+" fail="+fail);
  if(fail>0)System.exit(1);
 }
}

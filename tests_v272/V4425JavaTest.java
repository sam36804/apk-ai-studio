package com.lvmancang.apkaistudio;
import java.io.*;
import java.nio.file.Files;
public class V4425JavaTest{
 static int pass=0,fail=0;interface Body{void run()throws Exception;}
 static void test(String n,Body b){try{b.run();pass++;System.out.println("PASS [v4425] "+n);}catch(Throwable e){fail++;System.out.println("FAIL [v4425] "+n+" :: "+e);}}
 static void assertTrue(boolean c,String m){if(!c)throw new AssertionError(m);}
 static String src(String p)throws Exception{
  String s=new String(Files.readAllBytes(new File(p).toPath()),"UTF-8");
  if(p.endsWith("MainActivity.java")){String[] ps={"ActivityProcessBase","BridgeCore","BridgeMcpHttp","BridgeDevice","BridgeWorkspaceOpen","BridgeWorkspaceFiles","BridgePack","BridgeSearchFiles","BridgePlugin","BridgeCapture","BridgeBundle","BridgeShellSandbox","BridgeManifestDexEdit","BridgeInstall","BridgeSnapshot","BridgeDexTools","BridgeAnalysis","BridgeMiscUpdate","Bridge"};
   for(String n:ps){File f=new File(p.replace("MainActivity.java",n+".java"));
    if(f.isFile()){String t=new String(Files.readAllBytes(f.toPath()),"UTF-8");
     int cut=t.indexOf("// ---- 各职责层方法抽象声明"); if(cut>=0)t=t.substring(0,cut);
     s+="\n"+t;}}}
  return s;}
 static File tmpDir()throws Exception{
  File d=Files.createTempDirectory("flight").toFile();d.deleteOnExit();return d;}
 public static void main(String[] a){
  test("持续落盘:写后立即可读/异常会话判定/正常退出不误报",()->{
   File dir=tmpDir();
   FlightRecorder r=new FlightRecorder(dir,"20261223-080000-p111");
   assertTrue(r.open(),"open");
   r.log("OP_START","packApk /sdcard/x.apk");
   r.logSync("CRASH","模拟崩溃");
   // 不 closeClean 模拟闪退：新会话应判异常
   String ab=FlightRecorder.previousAbnormal(dir,"20261223-090000-p222");
   assertTrue(ab!=null&&ab.contains("异常退出"),"应判异常: "+ab);
   String exp=FlightRecorder.buildExport(dir,"20261223-090000-p222","头");
   assertTrue(exp.contains("packApk")&&exp.contains("模拟崩溃"),
    "导出含闪退前记录");
   r.closeClean();
   assertTrue(FlightRecorder.previousAbnormal(dir,"20261223-090000-p222")==null,
    "正常退出不误报");
  });
  test("脱敏:Key/Bearer/token/URL参数打码,普通路径保留",()->{
   String s=FlightRecorder.redact(
    "apiKey=sk-abcdefgh12345678 Authorization: Bearer abcdef123456"
    +" https://x.test/v1?key=secretvalue123&model=m"
    +" password=hunter2 path=/sdcard/APK工坊/a.apk");
   assertTrue(!s.contains("abcdefgh12345678")&&!s.contains("abcdef123456")
    &&!s.contains("secretvalue123")&&!s.contains("hunter2"),
    "密钥应打码: "+s);
   assertTrue(s.contains("/sdcard/APK工坊/a.apk")&&s.contains("model=m"),
    "普通信息保留: "+s);
  });
  test("滚动与清理:旧会话保留上限/清空旧记录保当前",()->{
   File dir=tmpDir();
   for(int i=0;i<6;i++){
    FlightRecorder r=new FlightRecorder(dir,"2026122"+i+"-080000-p"+i);
    assertTrue(r.open(),"open "+i);r.log("MEM","x");r.closeClean();
   }
   assertTrue(FlightRecorder.sessionIds(dir).size()
    <=FlightRecorder.KEEP_SESSIONS,
    "会话数受限: "+FlightRecorder.sessionIds(dir));
   FlightRecorder cur=new FlightRecorder(dir,"20261223-100000-p999");
   assertTrue(cur.open(),"cur open");cur.log("MEM","cur");
   int n=cur.clearOld();
   assertTrue(n>0&&FlightRecorder.sessionIds(dir).size()==1,
    "清空旧保当前 n="+n);
   cur.closeClean();
  });
  test("退出原因映射:OOM/崩溃/ANR中文+异常判定",()->{
   assertTrue(FlightRecorder.exitReasonName(3).contains("LOW_MEMORY"),"OOM");
   assertTrue(FlightRecorder.exitReasonName(4).contains("CRASH"),"Java崩溃");
   assertTrue(FlightRecorder.exitReasonName(5).contains("CRASH_NATIVE"),"native");
   assertTrue(FlightRecorder.exitReasonName(6).contains("ANR"),"ANR");
   assertTrue(FlightRecorder.isAbnormalExitReason(3)
    &&FlightRecorder.isAbnormalExitReason(6)
    &&!FlightRecorder.isAbnormalExitReason(1)
    &&!FlightRecorder.isAbnormalExitReason(10),"异常判定");
  });
  test("堆栈文本:含异常类与帧/截断标记",()->{
   String t=FlightRecorder.stackText(
    new RuntimeException("boom",new IllegalStateException("cause")),5);
   assertTrue(t.contains("RuntimeException")&&t.contains("boom")
    &&t.contains("Caused by")&&t.contains("at "),"堆栈: "+t);
   assertTrue(FlightRecorder.truncate("1234567890",4).contains("截断"),
    "截断标记");
  });
  test("接线:崩溃钩子/心跳/导出桥/UI卡/版本一致",()->{
   String main=src("app/src/com/lvmancang/apkaistudio/MainActivity.java");
   assertTrue(main.contains("initFlight()")
    &&main.contains("setDefaultUncaughtExceptionHandler")
    &&main.contains("getHistoricalProcessExitReasons")
    &&main.contains("onRenderProcessGone")
    &&main.contains("OP_START")&&main.contains("OP_END")
    &&main.contains("flightExport")&&main.contains("flightStatus"),
    "MainActivity接线");
   String tpl=src("app/web/index.tpl.html");
   assertTrue(tpl.contains("闪退记录")&&tpl.contains("flightExportUi()"),
    "我的页导出卡");
   String core=src("app/web/core.js");
   assertTrue(core.contains("APP_VERSION='10.0.0'")
    &&core.contains("flightLogJs"),"core版本+JS异常记录");
   String bs=src("build.sh");
   assertTrue(bs.contains("VERSION_NAME:-10.0.0}")
    &&bs.contains("VERSION_CODE:-186}"),"build.sh版本");
  });
  System.out.println("V4425JavaTest pass="+pass+" fail="+fail);
  if(fail>0)System.exit(1);
 }
}

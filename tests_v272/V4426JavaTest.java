package com.lvmancang.apkaistudio;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
public class V4426JavaTest{
 static int pass=0,fail=0;interface Body{void run()throws Exception;}
 static void test(String n,Body b){try{b.run();pass++;System.out.println("PASS [v4426] "+n);}catch(Throwable e){fail++;System.out.println("FAIL [v4426] "+n+" :: "+e);}}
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
  test("沙箱短命后台宽限内结束不误拒+真后台仍拒绝带原因",()->{
   File ws=Files.createTempDirectory("v4426sb").toFile();
   Files.write(new File(ws,"a.txt").toPath(),
    "x".getBytes(StandardCharsets.UTF_8));
   Sandbox.Options o=new Sandbox.Options();
   o.id="sb4426a";o.timeoutMs=15000;
   // 主进程先退出、后台 0.3 秒后写完结束：旧版 trap pid 瞬时
   // /proc 存在即整单拒绝；现宽限轮询，结束后正常提交
   Sandbox.Result r=Sandbox.run(ws,new File(ws,".sandbox"),
    "(sleep 0.3; echo done > bg.txt) & echo main",o);
   assertTrue(r.ok&&r.committed,
    "短命后台应提交 error="+r.error+" bgReason="+r.bgReason
    +" report="+r.report);
   assertTrue(new File(ws,"bg.txt").isFile(),"bg.txt已提交");
   Sandbox.Options o2=new Sandbox.Options();
   o2.id="sb4426b";o2.timeoutMs=15000;
   Sandbox.Result r2=Sandbox.run(ws,new File(ws,".sandbox"),
    "sleep 4 & echo main; echo y > c.txt",o2);
   assertTrue(!r2.ok&&r2.error.contains("后台")
    &&!r2.bgReason.isEmpty(),
    "真后台仍拒绝且带原因 error="+r2.error+" bgReason="+r2.bgReason);
   assertTrue(!new File(ws,"c.txt").exists(),"真后台未提交c.txt");
  });
  test("强停/用户退出不误报异常,崩溃与旧退出仍报",()->{
   File dir=Files.createTempDirectory("v4426flight").toFile();
   FlightRecorder r=new FlightRecorder(dir,"20261223-080000-p111");
   assertTrue(r.open(),"open");
   r.log("OP_START","runShellSandboxed");
   r.closeWithoutClean("模拟强停");
   long now=System.currentTimeMillis();
   assertTrue(FlightRecorder.previousAbnormal(dir,
    "20261223-090000-p222",11,now)==null,"强停不误报异常");
   assertTrue(FlightRecorder.previousAbnormal(dir,
    "20261223-090000-p222",10,now)==null,"用户请求退出不误报");
   String crash=FlightRecorder.previousAbnormal(dir,
    "20261223-090000-p222",4,now);
   assertTrue(crash!=null&&crash.contains("CRASH"),
    "崩溃仍报且带系统原因: "+crash);
   assertTrue(FlightRecorder.previousAbnormal(dir,
    "20261223-090000-p222",11,now-3600000L)!=null,
    "旧强停记录不掩盖本次异常");
   assertTrue(FlightRecorder.isUserExitReason(11)
    &&!FlightRecorder.isUserExitReason(3),"强停判定");
  });
  test("渲染重启关记录不写正常标记,CRASH不被误判正常",()->{
   File dir=Files.createTempDirectory("v4426render").toFile();
   FlightRecorder r=new FlightRecorder(dir,"20261223-080000-p111");
   assertTrue(r.open(),"open");
   r.logSync("CRASH","WebView渲染进程退出 didCrash=true");
   r.closeWithoutClean("渲染进程退出后重启");
   String ab=FlightRecorder.previousAbnormal(dir,
    "20261223-080100-p111",-1,0L);
   assertTrue(ab!=null&&ab.contains("异常退出"),
    "渲染重启后应判异常: "+ab);
   String exp=FlightRecorder.buildExport(dir,
    "20261223-080100-p111","头");
   assertTrue(exp.contains("渲染进程退出"),"导出含CRASH记录");
   String main=src("app/src/com/lvmancang/apkaistudio/MainActivity.java");
   assertTrue(main.contains("flightActive")
    &&main.contains("closeWithoutClean")
    &&main.contains("flightRendererRestarting"),
    "钩子写活动记录器+渲染重启不写正常标记接线");
  });
  test("导出logcat脱敏:Key/Bearer/userinfo打码",()->{
   File dir=Files.createTempDirectory("v4426redact").toFile();
   FlightRecorder r=new FlightRecorder(dir,"20261223-080000-p111");
   assertTrue(r.open(),"open");r.log("MEM","x");r.closeClean();
   String header="logcat尾部\n"
    +"I pkg: apiKey=abcdefgh12345678 Authorization: Bearer tokvalue123456\n"
    +"I pkg: GET https://user:passvalue99@example.test/v1?key=secretvalue123\n";
   String exp=FlightRecorder.buildExport(dir,
    "20261223-080000-p111",header);
   assertTrue(!exp.contains("abcdefgh12345678")
    &&!exp.contains("tokvalue123456")
    &&!exp.contains("passvalue99")
    &&!exp.contains("secretvalue123"),
    "导出不得带密钥: "+exp);
   assertTrue(exp.contains("example.test"),"普通信息保留");
   String main=src("app/src/com/lvmancang/apkaistudio/MainActivity.java");
   assertTrue(main.contains("FlightRecorder.redact(line)"),
    "logcat逐行脱敏接线");
  });
  test("su快扫描/闸门自清/中断记录/保活唤醒锁接线",()->{
   String main=src("app/src/com/lvmancang/apkaistudio/MainActivity.java");
   assertTrue(main.contains("grep -alF")
    &&main.contains("read -r s <$d/stat")
    &&main.contains("unknownMarkerBySid")
    &&main.contains("TASK_INTERRUPT")
    &&main.contains("标记哨兵复查全灭已清"),
    "su快扫描+标记哨兵自清+中断记录");
   String keep=src("app/src/com/lvmancang/apkaistudio/KeepAliveService.java");
   assertTrue(keep.contains("PARTIAL_WAKE_LOCK")
    &&keep.contains("releaseWakeLock"),"唤醒锁获取/释放");
   assertTrue(src("app/AndroidManifest.xml").contains("WAKE_LOCK"),
    "Manifest唤醒锁权限");
   String chat=src("app/web/chat.js");
   int i=chat.indexOf("function noteUnconfirmedStop");
   String seg=chat.substring(i,i+900);
   assertTrue(seg.contains("unconfirmedStop=true")
    &&!seg.contains("stopped=true"),
    "闸门触发不标Agent停止: "+seg);
   assertTrue(chat.contains("timeoutSec:20"),
    "闸门轮询超时放宽容su复查");
   String core=src("app/web/core.js");
   assertTrue(core.contains("isReadOnlyShellCmd")
    &&core.contains("READONLY_SHELL_CMDS"),"只读判定白名单");
   assertTrue(chat.contains("只读命令默认直跑")
    &&chat.contains("沙箱失败已自动降级直跑")
    &&chat.contains("沙箱失败未落原区，任务未中断"),
    "只读直跑+沙箱失败降级不中断接线");
   String agent=src("app/web/agent.js");
   assertTrue(agent.contains("等待闸门确认")
    &&agent.contains("自动续跑"),"Agent等闸门自动续跑");
  });
  test("版本6.6.0/code142三处一致",()->{
   assertTrue(src("app/web/core.js").contains("APP_VERSION='10.0.0'"),
    "core版本");
   String bs=src("build.sh");
   assertTrue(bs.contains("VERSION_NAME:-10.0.0}")
    &&bs.contains("VERSION_CODE:-186}"),"build.sh版本");
  });
  System.out.println("V4426JavaTest pass="+pass+" fail="+fail);
  if(fail>0)System.exit(1);
 }
}

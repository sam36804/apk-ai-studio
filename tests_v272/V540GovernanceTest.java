package com.lvmancang.apkaistudio;
import java.io.File;
import java.nio.file.Files;
/** v6.6.0 工程治理回归：权限拆分/脱敏扩围/debug.p12隔离/重型任务/版本文档。 */
public class V540GovernanceTest {
 static int pass=0,fail=0;interface Body{void run()throws Exception;}
 static void test(String n,Body b){try{b.run();pass++;System.out.println("PASS [v540] "+n);}
  catch(Throwable e){fail++;System.out.println("FAIL [v540] "+n+" :: "+e);}}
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
  test("PermissionCoordinator:通知优先/各问一次/旧SDK跳通知",()->{
   assertTrue(PermissionCoordinator.nextKeepAliveRequest(
    34,false,false,false,false)==PermissionCoordinator.Next.NOTIFICATION,"通知优先");
   assertTrue(PermissionCoordinator.nextKeepAliveRequest(
    34,false,true,false,false)==PermissionCoordinator.Next.BATTERY,"问过通知转电池");
   assertTrue(PermissionCoordinator.nextKeepAliveRequest(
    34,true,false,false,false)==PermissionCoordinator.Next.BATTERY,"已授权转电池");
   assertTrue(PermissionCoordinator.nextKeepAliveRequest(
    32,false,false,false,false)==PermissionCoordinator.Next.BATTERY,"旧SDK无运行时通知");
   assertTrue(PermissionCoordinator.nextKeepAliveRequest(
    34,true,true,true,true)==PermissionCoordinator.Next.NONE,"全满足不请求");
   assertTrue(PermissionCoordinator.nextKeepAliveRequest(
    34,false,true,true,true)==PermissionCoordinator.Next.NONE,"拒绝后不反复弹");
   assertTrue(PermissionCoordinator.REQ_POST_NOTIFICATIONS==4101,"请求码不变");
   String m=src("app/src/com/lvmancang/apkaistudio/MainActivity.java");
   assertTrue(m.contains("PermissionCoordinator.nextKeepAliveRequest("),"MainActivity接线");
  });
  test("脱敏:大小写/嵌套JSON/Header/URL参数全打码普通保留",()->{
   String s=FlightRecorder.redact(
    "{\"outer\":{\"API_KEY\":\"jsonsecret1\",\"Access_Token\":\"jsonsecret2\"},"
    +"\"Password\":\"jsonsecret3\"} Authorization: Bearer bearersecret "
    +"Cookie: sid=cookiesecret; theme=dark\n"
    +"Set-Cookie: session=setcookiesecret; Path=/\n"
    +"X-Sign: signsecret https://x.test/v1?access_token=urlsecret1"
    +"&refresh_token=urlsecret2&x-sid=urlsecret3&model=m1 path=/sdcard/a.apk");
   for(String bad:new String[]{"jsonsecret1","jsonsecret2","jsonsecret3",
     "bearersecret","cookiesecret","setcookiesecret","signsecret",
     "urlsecret1","urlsecret2","urlsecret3"})
    assertTrue(!s.contains(bad),"应打码 "+bad+" :: "+s);
   assertTrue(s.contains("model=m1")&&s.contains("/sdcard/a.apk"),"普通保留 "+s);
   String b=BundleBlock.scrubPublicText(
    "{\"a\":{\"AUTHORIZATION\":\"Basic basicsecret\"}}"
    +" https://x.test/?TOKEN=urlsecret4&ok=1");
   assertTrue(!b.contains("basicsecret")&&!b.contains("urlsecret4")
    &&b.contains("ok=1"),"公开打码嵌套/URL "+b);
  });
  test("debug.p12不参与正式签名:构建闸门+正式证书钉死",()->{
   String bs=src("build.sh");
   assertTrue(bs.contains("debug.p12 隔离闸门"),"构建闸门存在");
   assertTrue(bs.contains("EXPECTED_CERT_SHA256=\"b8967ac6"),"正式证书钉死");
   assertTrue(!bs.contains("--ks \"$PWD/app/assets"),"签名不指资产");
   String packer=src("app/src/com/lvmancang/apkaistudio/Packer.java");
   assertTrue(packer.contains("getAssets().open(\"debug.p12\")"),
    "debug.p12仅Packer重打包测试签名");
  });
  test("重型任务:串行可取消/内存守卫/超时/临时清理接线",()->{
   assertTrue(MemoryGuard.heavyMustRefuse("jadx_decompile",950,1000),"临界拒jadx");
   assertTrue(MemoryGuard.heavyMustRefuse("dexkit_query",950,1000),"临界拒dexkit");
   assertTrue(!MemoryGuard.heavyMustRefuse("jadx_decompile",500,1000),"正常放行");
   ProcessManager.CallGate g=new ProcessManager.CallGate();
   assertTrue(g.register("t1","agent",null)&&g.tryStart("t1"),"登记启动");
   assertTrue(g.cancel("t1").outcome
    ==ProcessManager.CallGate.CANCEL_RUNNING&&g.isCancelled("t1"),"运行中取消标记");
   assertTrue(g.register("t2","agent",null)
    &&g.cancel("t2").outcome==ProcessManager.CallGate.CANCEL_QUEUED_CLAIMED
    &&!g.tryStart("t2"),"排队取消不复活");
   String m=src("app/src/com/lvmancang/apkaistudio/MainActivity.java");
   assertTrue(m.contains("heavyLock.lockInterruptibly()"),"重型锁可中断取消");
   assertTrue(m.contains("setConnectTimeout(")&&m.contains("setReadTimeout("),
    "网络超时");
   String sb=src("app/src/com/lvmancang/apkaistudio/Sandbox.java");
   assertTrue(sb.contains("timeoutMs")&&sb.contains("cleanupResidue"),
    "沙箱超时+清理残留明示");
  });
  test("版本6.6.0/code142与治理文档齐全",()->{
   assertTrue(src("app/web/core.js").contains("APP_VERSION='10.0.0'"),"APP_VERSION");
   String bs=src("build.sh");
   assertTrue(bs.contains("VERSION_NAME:-10.0.0}")
    &&bs.contains("VERSION_CODE:-186}"),"build版本");
   for(String d:new String[]{"docs/architecture/current-architecture.md",
     "docs/architecture/module-inventory.csv",
     "docs/architecture/dependency-inventory.md",
     "docs/architecture/known-risks.md",
     "docs/security/permission-audit.md"})
    assertTrue(new File(d).length()>500,"文档存在且非空壳 "+d);
   assertTrue(src("README.md").startsWith("## v10.0.0"),"README顶部当前版");
  });
  System.out.println("V540GovernanceTest: "+pass+" pass / "+fail+" fail");
  if(fail>0)System.exit(1);
 }
}

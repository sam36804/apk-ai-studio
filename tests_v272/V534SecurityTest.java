package com.lvmancang.apkaistudio;
import java.io.File;
import java.nio.file.Files;
/** v5.3.4 安全四项回归：S1 网页桥/S2 Intent 重定向/S3 只读绕过/H4 itemId 注入。 */
public class V534SecurityTest {
 static int pass=0,fail=0;interface Body{void run()throws Exception;}
 static void test(String n,Body b){try{b.run();pass++;System.out.println("PASS [v534] "+n);}
  catch(Throwable e){fail++;System.out.println("FAIL [v534] "+n+" :: "+e);}}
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
  test("S1:外部导航拦截+openBrowser只放http/https",()->{
   String m=src("app/src/com/lvmancang/apkaistudio/MainActivity.java");
   assertTrue(m.contains("shouldOverrideUrlLoading"),"导航拦截存在");
   assertTrue(m.contains("file:///android_asset/"),"只放行本地asset");
   assertTrue(m.contains("setAllowUniversalAccessFromFileURLs(false)"),
    "禁止file通用访问");
   assertTrue(m.contains("只放行 http/https 外链"),"openBrowser白名单");
  });
  test("S2:安装确认Intent只许系统包安装器+待确认窗口",()->{
   String m=src("app/src/com/lvmancang/apkaistudio/MainActivity.java");
   assertTrue(m.contains("isSafeInstallConfirm"),"确认目标校验");
   assertTrue(src("app/src/com/lvmancang/apkaistudio/InstallController.java").contains("com.android.packageinstaller"),"安装器白名单");
   assertTrue(m.contains("installPendingFresh()"),"待确认窗口");
   assertTrue(m.contains("host.markInstallPending(apkPkg)"),"commit前登记");
   assertTrue(m.contains("host.markInstallPending(host.getPackageName())"),
    "更新commit前登记");
  });
  test("S3:注入模式am/cmd/settings/content/pm写命令拦截",()->{
   String ws="/data/ws";
   assertTrue(!InjectGuard.shellBlockReason(
    "am broadcast -a x",ws).isEmpty(),"am broadcast拦");
   assertTrue(!InjectGuard.shellBlockReason(
    "am startservice -n com.a/.S",ws).isEmpty(),"am startservice拦");
   assertTrue(InjectGuard.shellBlockReason(
    "am force-stop com.a",ws).isEmpty(),"am force-stop放行");
   assertTrue(InjectGuard.shellBlockReason(
    "am start -n com.a/.MainActivity",ws).isEmpty(),"am start放行");
   assertTrue(!InjectGuard.shellBlockReason(
    "cmd wifi set-wifi-enabled enabled",ws).isEmpty(),"cmd wifi拦");
   assertTrue(!InjectGuard.shellBlockReason(
    "cmd appops reset com.a",ws).isEmpty(),"cmd appops reset拦");
   assertTrue(!InjectGuard.shellBlockReason(
    "settings delete global x",ws).isEmpty(),"settings delete拦");
   assertTrue(!InjectGuard.shellBlockReason(
    "content call --uri content://x --method y",ws).isEmpty(),
    "content call拦");
   assertTrue(!InjectGuard.shellBlockReason(
    "pm compile com.a",ws).isEmpty(),"pm compile拦");
   assertTrue(!InjectGuard.shellBlockReason(
    "date 12312359",ws).isEmpty(),"date位置参数拦");
   assertTrue(InjectGuard.shellBlockReason(
    "pm list packages",ws).isEmpty(),"pm list放行");
  });
  test("H4:itemId白名单+非法条目过滤+上传响应拒绝",()->{
   assertTrue(CaptureBlock.validHubItemId("c42526304d17"),"正常id");
   assertTrue(!CaptureBlock.validHubItemId("../etc"),"穿越id拒");
   assertTrue(!CaptureBlock.validHubItemId("a&b=1"),"查询注入id拒");
   assertTrue(!CaptureBlock.validHubItemId("a'b"),"引号id拒");
   assertTrue(!CaptureBlock.validHubItemId(""),"空id拒");
   boolean threw=false;
   try{CaptureBlock.hubDownloadUrl("example.com","a/b");}
   catch(IllegalArgumentException e){threw=true;}
   assertTrue(threw,"非法id拒绝拼下载URL");
   String json="{\"items\":[{\"id\":\"good1\",\"name\":\"a\"},"
    +"{\"id\":\"bad'\",\"name\":\"b\"}]}";
   assertTrue(CaptureBlock.parseHubItems(json).size()==1,
    "非法id条目过滤");
   threw=false;
   try{BundleBlock.parseUploadResponse(
    "{\"id\":\"bad id\",\"size\":1,\"sha256\":\""
    +"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\"}");}
   catch(IllegalArgumentException e){threw=true;}
   assertTrue(threw,"上传响应非法id拒绝");
   String chat=src("app/web/chat.js");
   assertTrue(chat.contains(
    "encodeURIComponent(rec.itemId).replace(/'/g,'%27')"),
    "前端itemId onclick编码单引号");
  });
  System.out.println("V534SecurityTest: "+pass+" pass / "+fail+" fail");
  if(fail>0)System.exit(1);
 }
}

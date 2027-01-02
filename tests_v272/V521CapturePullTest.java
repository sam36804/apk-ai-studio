package com.lvmancang.apkaistudio;
import java.io.File;
import java.nio.file.Files;
import java.util.List;

/** v5.2.1 从服务器拉取抓包测试（中转站通道，基线 v5.2.0/code123）。 */
public class V521CapturePullTest {
 static int pass=0,fail=0;interface Body{void run()throws Exception;}
 static void test(String n,Body b){try{b.run();pass++;System.out.println("PASS [v521] "+n);}
  catch(Throwable e){fail++;System.out.println("FAIL [v521] "+n+" :: "+e);}}
 static void assertTrue(boolean c,String m){if(!c)throw new AssertionError(m);}
 static String src(String p)throws Exception{
  String s=new String(Files.readAllBytes(new File(p).toPath()),"UTF-8");
  if(p.endsWith("MainActivity.java")){String[] ps={"ActivityProcessBase","BridgeCore","BridgeMcpHttp","BridgeDevice","BridgeWorkspaceOpen","BridgeWorkspaceFiles","BridgePack","BridgeSearchFiles","BridgePlugin","BridgeCapture","BridgeBundle","BridgeShellSandbox","BridgeManifestDexEdit","BridgeInstall","BridgeSnapshot","BridgeDexTools","BridgeAnalysis","BridgeMiscUpdate","Bridge"};
   for(String n:ps){File f=new File(p.replace("MainActivity.java",n+".java"));
    if(f.isFile()){String t=new String(Files.readAllBytes(f.toPath()),"UTF-8");
     int cut=t.indexOf("// ---- 各职责层方法抽象声明"); if(cut>=0)t=t.substring(0,cut);
     s+="\n"+t;}}}
  return s;}
 static String itemsJson(){
  return "{\"items\":["
   +"{\"id\":\"src111\",\"name\":\"apk-ai-studio-src.zip\",\"size\":100,\"sha256\":\"aa\",\"title\":\"源码\",\"author\":\"Sam\",\"parent\":\"\",\"note\":\"tag=src\",\"time\":\"2026-12-28T12:00:00+08:00\"},"
   +"{\"id\":\"oldcap\",\"name\":\"capture-20261227.json\",\"size\":10,\"sha256\":\"bb\",\"title\":\"[capture] com.a\",\"author\":\"Eva\",\"parent\":\"\",\"note\":\"tag=capture-v1 targetPackage=com.a\",\"time\":\"2026-12-27T10:00:00+08:00\"},"
   +"{\"id\":\"newcap\",\"name\":\"capture-20261228.json\",\"size\":12,\"sha256\":\"cc\",\"title\":\"[capture] com.b\",\"author\":\"Eva\",\"parent\":\"\",\"note\":\"tag=capture-v1 targetPackage=com.b; sensitive\",\"time\":\"2026-12-28T11:00:00+08:00\"},"
   +"{\"id\":\"fake1\",\"name\":\"capture-fake.json\",\"size\":1,\"sha256\":\"dd\",\"title\":\"普通条目\",\"author\":\"x\",\"parent\":\"\",\"note\":\"no tag\",\"time\":\"2026-12-28T13:00:00+08:00\"},"
   +"{\"id\":\"fake2\",\"name\":\"notes.json\",\"size\":1,\"sha256\":\"ee\",\"title\":\"[capture] x\",\"author\":\"x\",\"parent\":\"\",\"note\":\"tag=capture-v1\",\"time\":\"2026-12-28T14:00:00+08:00\"}"
   +"]}";
 }
 public static void main(String[] a){
  test("标记过滤选最新（源码/假标记不误拉）",()->{
   List<CaptureBlock.HubItem> items=CaptureBlock.parseHubItems(itemsJson());
   assertTrue(items.size()==5,"解析条数");
   CaptureBlock.HubItem latest=CaptureBlock.pickLatestCapture(items);
   assertTrue(latest!=null&&"newcap".equals(latest.id),
    "最新抓包应 newcap 实得 "+(latest==null?"null":latest.id));
   assertTrue(CaptureBlock.isCaptureItem(latest),"真标记");
   assertTrue(!CaptureBlock.isCaptureItem(
    CaptureBlock.findHubItemById(items,"fake1")),"缺 title/tag 标记不算");
   assertTrue(!CaptureBlock.isCaptureItem(
    CaptureBlock.findHubItemById(items,"fake2")),"name 不合规不算");
   assertTrue(!CaptureBlock.isCaptureItem(
    CaptureBlock.findHubItemById(items,"src111")),"源码不算");
  });
  test("无抓包条目返回null+失败口径",()->{
   List<CaptureBlock.HubItem> items=CaptureBlock.parseHubItems(
    "{\"items\":[{\"id\":\"x1\",\"name\":\"a.zip\",\"title\":\"t\",\"note\":\"n\",\"time\":\"1\"}]}");
   assertTrue(CaptureBlock.pickLatestCapture(items)==null,"无标记 null");
   String msg=CaptureBlock.hubNoCaptureError(items.size());
   assertTrue(msg.startsWith("ERROR:")&&msg.contains("没有符合标记")
    &&msg.contains("tag=capture-v1"),"无条目口径: "+msg);
   assertTrue(CaptureBlock.pickLatestCapture(
    CaptureBlock.parseHubItems("{\"items\":[]}"))==null,"空列表 null");
  });
  test("按ID拉取兜底（不要求标记）+ID不存在口径",()->{
   List<CaptureBlock.HubItem> items=CaptureBlock.parseHubItems(itemsJson());
   CaptureBlock.HubItem byId=CaptureBlock.findHubItemById(items," oldcap ");
   assertTrue(byId!=null&&"oldcap".equals(byId.id),"ID 精确命中");
   assertTrue(CaptureBlock.findHubItemById(items,"nope")==null,"ID 不存在 null");
   assertTrue(CaptureBlock.findHubItemById(items,"")==null,"空 ID null");
   String msg=CaptureBlock.hubNoSuchIdError("nope",5);
   assertTrue(msg.contains("没有 ID=nope")&&msg.contains("未导入"),"ID口径");
  });
  test("time数字epoch与ISO都按时间序",()->{
   List<CaptureBlock.HubItem> items=CaptureBlock.parseHubItems("{\"items\":["
    +"{\"id\":\"a\",\"name\":\"capture-a.json\",\"title\":\"[capture]\",\"note\":\"tag=capture-v1\",\"time\":1700000000},"
    +"{\"id\":\"b\",\"name\":\"capture-b.json\",\"title\":\"[capture]\",\"note\":\"tag=capture-v1\",\"time\":1800000000},"
    +"{\"id\":\"c\",\"name\":\"capture-c.json\",\"title\":\"[capture]\",\"note\":\"tag=capture-v1\",\"time\":\"\"}]}");
   assertTrue("b".equals(CaptureBlock.pickLatestCapture(items).id),
    "epoch 数值最新");
  });
  test("下载sha256/大小校验（一致过/不一致拒/无哈希拒/空拒）",()->{
   byte[] data="{\"schemaVersion\":1}".getBytes("UTF-8");
   CaptureBlock.HubItem it=new CaptureBlock.HubItem();
   it.id="newcap";it.size=data.length;
   it.sha256=CaptureBlock.sha256HexBytes(data);
   assertTrue(CaptureBlock.verifyHubDownload(it,data)==null,"一致通过");
   String bad=CaptureBlock.verifyHubDownload(it,
    "{\"schemaVersion\":2}".getBytes("UTF-8"));
   assertTrue(bad!=null&&bad.contains("不一致")&&bad.contains("拒绝"),
    "哈希不一致拒绝: "+bad);
   CaptureBlock.HubItem noSha=new CaptureBlock.HubItem();
   noSha.id="x";noSha.size=data.length;noSha.sha256="";
   String m2=CaptureBlock.verifyHubDownload(noSha,data);
   assertTrue(m2!=null&&m2.contains("没有 sha256"),"无哈希拒绝不假报");
   CaptureBlock.HubItem wrongSize=new CaptureBlock.HubItem();
   wrongSize.id="x";wrongSize.size=data.length+5;wrongSize.sha256=it.sha256;
   String m3=CaptureBlock.verifyHubDownload(wrongSize,data);
   assertTrue(m3!=null&&m3.contains("大小"),"大小不一致拒绝");
   assertTrue(CaptureBlock.verifyHubDownload(it,new byte[0])!=null,"空拒绝");
  });
  test("HTTP失败口径区分令牌错/404/限流/其它",()->{
   assertTrue(CaptureBlock.hubHttpError("下载",401,"x").contains("令牌可选"),"401");
   assertTrue(CaptureBlock.hubHttpError("下载",403,"x").contains("令牌可选"),"403");
   assertTrue(CaptureBlock.hubHttpError("下载",404,"abc").contains("abc 不存在"),"404条目");
   assertTrue(CaptureBlock.hubHttpError("列条目",404,"").contains("检查服务器地址"),"404接口");
   assertTrue(CaptureBlock.hubHttpError("列条目",429,"").contains("限流"),"429");
   assertTrue(CaptureBlock.hubHttpError("列条目",500,"").contains("HTTP 500"),"500");
  });
  test("服务器地址规范化与接口URL（无默认/令牌不进URL）",()->{
   assertTrue("".equals(CaptureBlock.DEFAULT_SERVER_BASE)
    &&"".equals(CaptureBlock.normalizeServerBase("")),"空=未设置无默认");
   assertTrue("https://capture.example.com".equals(
    CaptureBlock.normalizeServerBase("https://capture.example.com/")),"去尾斜杠");
   assertTrue("https://capture.example.com".equals(
    CaptureBlock.normalizeServerBase("capture.example.com")),"无scheme补https");
   assertTrue("https://capture.example.com/api/items".equals(
    CaptureBlock.hubItemsUrl("capture.example.com")),"items URL");
   String dl=CaptureBlock.hubDownloadUrl("capture.example.com","id-1");
   assertTrue("https://capture.example.com/api/download?id=id-1".equals(dl),
    "download URL 只带ID: "+dl);
   boolean threwId=false;
   try{CaptureBlock.hubDownloadUrl("capture.example.com","id 1&x=2");}
   catch(IllegalArgumentException e){threwId=true;}
   assertTrue(threwId,"非法条目ID拒绝拼URL(H4)");
   boolean threwEmpty=false;
   try{CaptureBlock.hubItemsUrl("");}
   catch(IllegalArgumentException e){threwEmpty=true;}
   assertTrue(threwEmpty,"未设置地址拒绝拼URL");
   boolean threw=false;
   try{CaptureBlock.normalizeServerBase("ftp://x.example");}
   catch(IllegalArgumentException e){threw=true;}
   assertTrue(threw,"ftp 拒绝");
   threw=false;
   try{CaptureBlock.normalizeServerBase("https://x.example/?a=1");}
   catch(IllegalArgumentException e){threw=true;}
   assertTrue(threw,"带查询拒绝");
  });
  test("note取targetPackage与拉取结果包装",()->{
   assertTrue("com.b".equals(CaptureBlock.targetPackageFromNote(
    "tag=capture-v1 targetPackage=com.b; sensitive")),"分号截断");
   assertTrue("com.a".equals(CaptureBlock.targetPackageFromNote(
    "targetPackage=com.a tag=capture-v1")),"空格截断");
   assertTrue("".equals(CaptureBlock.targetPackageFromNote("tag=capture-v1")),"无包名");
   List<CaptureBlock.HubItem> items=CaptureBlock.parseHubItems(itemsJson());
   CaptureBlock.HubItem it=CaptureBlock.pickLatestCapture(items);
   String wrapped=CaptureBlock.wrapPullResult(
    "{\"format\":\"schema\",\"entryCount\":3}",it,false);
   Object parsed=CaptureBlock.Json.parse(wrapped);
   assertTrue(parsed instanceof java.util.Map,"包装后仍合法JSON");
   java.util.Map<?,?> m=(java.util.Map<?,?>)parsed;
   java.util.Map<?,?> pull=(java.util.Map<?,?>)m.get("pull");
   assertTrue("newcap".equals(pull.get("itemId"))
    &&Boolean.TRUE.equals(pull.get("sha256Verified"))
    &&"com.b".equals(pull.get("noteTargetPackage")),"pull元信息");
   assertTrue("ERROR: x".equals(
    CaptureBlock.wrapPullResult("ERROR: x",it,false)),"非JSON原样");
  });
  test("条目列表格式不对明示拒绝",()->{
   for(String bad:new String[]{"not json","{}","[]","{\"items\":{}}"}){
    boolean threw=false;
    try{CaptureBlock.parseHubItems(bad);}
    catch(IllegalArgumentException e){threw=true;}
    assertTrue(threw,"坏格式拒绝: "+bad);
   }
  });
  test("UI/桥接线/令牌不硬编码与版本6.6.0/code142",()->{
   try{
    String tpl=src("app/web/index.tpl.html");
    assertTrue(tpl.contains("id=\"capServerUrl\"")
     &&tpl.contains("id=\"capServerToken\"")
     &&tpl.contains("type=\"password\""),"服务器设置UI");
    assertTrue(tpl.contains("从服务器拉取最新抓包")
     &&tpl.contains("id=\"capPullId\""),"拉取按钮+ID兜底");
    String chat=src("app/web/chat.js");
    assertTrue(chat.contains("function capturePullUi")
     &&chat.contains("bridgeCall('capturePull'")
     &&chat.contains("bridgeCall('captureServerSave'"),"JS接线");
    assertTrue(chat.contains("method==='capturePull'||method==='capturePullConfirm')return 300"),"桥超时300(盖住列条目+下载两次网络超时)");
    String main=src("app/src/com/lvmancang/apkaistudio/MainActivity.java");
    assertTrue(main.contains("public String capturePull")
     &&main.contains("public String captureServerSave")
     &&main.contains("getSharedPreferences(\"capture_server\""),"桥+本地存令牌");
    assertTrue(main.contains("verifyHubDownload")
     &&main.contains("capturePullConfirm")
     &&main.contains("captureImportInternal(text, effPkg, ver,"),
     "验哈希→预览→确认后走captureImportInternal落文件(v532)");
    String cap=src("app/src/com/lvmancang/apkaistudio/CaptureBlock.java");
    assertTrue(cap.contains("X-Capture-Token")
     &&!cap.contains("hub"+".nian"+"66"),"令牌走header/无硬编码域名");
    // 令牌不硬编码：源码里不许出现 token= 后跟真实值（只许拼接变量）
    assertTrue(!cap.matches("(?s).*token=[A-Za-z0-9_\\-]{8,}.*")
     &&!main.matches("(?s).*token=[A-Za-z0-9_\\-]{8,}.*"),"无硬编码令牌");
    String mf=src("app/AndroidManifest.xml");
    assertTrue(mf.contains("android.permission.INTERNET"),"网络权限");
    String core=src("app/web/core.js");
    assertTrue(core.contains("APP_VERSION='10.0.0'"),"APP_VERSION");
    String bs=src("build.sh");
    assertTrue(bs.contains("VERSION_NAME:-10.0.0}")
     &&bs.contains("VERSION_CODE:-186}"),"build版本");
   }catch(Exception e){throw new AssertionError(e);}
  });
  System.out.println("V521: "+pass+" pass / "+fail+" fail");
  if(fail>0)System.exit(1);
 }
}

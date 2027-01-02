package com.lvmancang.apkaistudio;
import java.io.File;
import java.nio.file.Files;
import java.util.Map;

/** v5.3.2/code127 抓包通道 P0：header 令牌/预览确认/author+包名校验/无默认域名。 */
public class V531CaptureChannelTest {
 static int pass=0,fail=0;interface Body{void run()throws Exception;}
 static void test(String n,Body b){try{b.run();pass++;System.out.println("PASS [v531] "+n);}
  catch(Throwable e){fail++;System.out.println("FAIL [v531] "+n+" :: "+e);}}
 static void assertTrue(boolean c,String m){if(!c)throw new AssertionError(m);}
 static String src(String p)throws Exception{
  String s=new String(Files.readAllBytes(new File(p).toPath()),"UTF-8");
  if(p.endsWith("MainActivity.java")){String[] ps={"ActivityProcessBase","BridgeCore","BridgeMcpHttp","BridgeDevice","BridgeWorkspaceOpen","BridgeWorkspaceFiles","BridgePack","BridgeSearchFiles","BridgePlugin","BridgeCapture","BridgeBundle","BridgeShellSandbox","BridgeManifestDexEdit","BridgeInstall","BridgeSnapshot","BridgeDexTools","BridgeAnalysis","BridgeMiscUpdate","Bridge"};
   for(String n:ps){File f=new File(p.replace("MainActivity.java",n+".java"));
    if(f.isFile()){String t=new String(Files.readAllBytes(f.toPath()),"UTF-8");
     int cut=t.indexOf("// ---- 各职责层方法抽象声明"); if(cut>=0)t=t.substring(0,cut);
     s+="\n"+t;}}}
  return s;}
 static CaptureBlock.HubItem item(String author,String note){
  CaptureBlock.HubItem it=new CaptureBlock.HubItem();
  it.id="cap123";it.name="capture-20261228.json";it.title="[capture] x";
  it.author=author;it.note=note;it.time="2026-12-28T14:00:00+08:00";it.size=321;
  return it;}
 static String schema(String pkg){
  return "{\"schemaVersion\":1,\"source\":\"proxypin\",\"targetPackage\":\""+pkg+"\","
   +"\"entries\":[{\"host\":\"ads.example.com\",\"url\":\"https://ads.example.com/a\"},"
   +"{\"host\":\"api.example.com\",\"url\":\"https://api.example.com/b\"}]}";}
 public static void main(String[] a){
  test("header构造：X-Capture-Token/空令牌无header/换行拒绝",()->{
   Map<String,String> h=CaptureBlock.captureTokenHeaders(" tok-abc ");
   assertTrue(h.size()==1&&"tok-abc".equals(h.get("X-Capture-Token")),"header值去空白");
   assertTrue("X-Capture-Token".equals(CaptureBlock.CAPTURE_TOKEN_HEADER),"header名");
   assertTrue(CaptureBlock.captureTokenHeaders("").isEmpty()
    &&CaptureBlock.captureTokenHeaders(null).isEmpty(),"空令牌不发header");
   boolean threw=false;
   try{CaptureBlock.captureTokenHeaders("a\r\nInjected: 1");}
   catch(IllegalArgumentException e){threw=true;}
   assertTrue(threw,"CRLF注入拒绝");
  });
  test("URL不含令牌：列表/下载只带路径与ID",()->{
   String items=CaptureBlock.hubItemsUrl("capture.example.com");
   String dl=CaptureBlock.hubDownloadUrl("capture.example.com","cap123");
   assertTrue("https://capture.example.com/api/items".equals(items),"items");
   assertTrue("https://capture.example.com/api/download?id=cap123".equals(dl),"download");
   assertTrue(!items.contains("token")&&!dl.contains("token"),"URL无令牌参数");
  });
  test("无默认域名：空地址未设置/拼URL拒绝/源码无硬编码域名",()->{
   assertTrue("".equals(CaptureBlock.DEFAULT_SERVER_BASE),"默认空");
   assertTrue("".equals(CaptureBlock.normalizeServerBase("  ")),"空=未设置");
   for(String call:new String[]{"items","download"}){
    boolean threw=false;
    try{if("items".equals(call))CaptureBlock.hubItemsUrl("");
        else CaptureBlock.hubDownloadUrl("","x");}
    catch(IllegalArgumentException e){threw=e.getMessage().contains("还没设置服务器地址");}
    assertTrue(threw,"未设置拒绝 "+call);
   }
   String banned="hub"+".nian"+"66";
   for(String f:new String[]{
     "app/src/com/lvmancang/apkaistudio/CaptureBlock.java",
     "app/src/com/lvmancang/apkaistudio/MainActivity.java",
     "app/web/chat.js","app/web/index.tpl.html","app/web/core.js","build.sh"})
    assertTrue(!src(f).contains(banned),"无硬编码域名 "+f);
  });
  test("预览摘要：ID/作者/schema包名/条数/大小/时间齐全",()->{
   CaptureBlock.HubItem it=item("Eva","tag=capture-v1 targetPackage=com.example.app");
   CaptureBlock.PullPreview pv=CaptureBlock.buildPullPreview(
    it,schema("com.example.app"),"",false);
   assertTrue("cap123".equals(pv.itemId)&&"Eva".equals(pv.author),"ID/作者");
   assertTrue("com.example.app".equals(pv.schemaPackage)
    &&"com.example.app".equals(pv.effectivePackage),"schema包名");
   assertTrue(pv.entryCount==2&&pv.size==321
    &&pv.time.contains("2026-12-28"),"条数/大小/时间");
   assertTrue(pv.rejectReason.isEmpty()&&pv.warnings.isEmpty(),"无警告无拒绝 "+pv.warnings);
   Map<String,Object> m=CaptureBlock.pullPreviewToMap(pv);
   assertTrue(Boolean.TRUE.equals(m.get("needsConfirm"))
    &&"Eva".equals(m.get("author")),"预览map待确认");
  });
  test("note author冒充：忽略并警告，作者只认条目",()->{
   CaptureBlock.HubItem it=item("Eva",
    "tag=capture-v1 author=Sam targetPackage=com.example.app");
   CaptureBlock.PullPreview pv=CaptureBlock.buildPullPreview(
    it,schema("com.example.app"),"",false);
   assertTrue("Eva".equals(pv.author),"作者不被note覆盖");
   assertTrue(pv.warnings.toString().contains("author=Sam")
    &&pv.warnings.toString().contains("以条目 author 为准"),"明示警告 "+pv.warnings);
   assertTrue(pv.rejectReason.isEmpty(),"author不一致警告不拒绝");
  });
  test("note包名与schema不一致：拒绝导入",()->{
   CaptureBlock.HubItem it=item("Eva",
    "tag=capture-v1 targetPackage=com.evil.app");
   CaptureBlock.PullPreview pv=CaptureBlock.buildPullPreview(
    it,schema("com.example.app"),"",false);
   assertTrue(!pv.rejectReason.isEmpty()
    &&pv.rejectReason.contains("com.evil.app")
    &&pv.rejectReason.contains("已拒绝导入"),"拒绝口径 "+pv.rejectReason);
   assertTrue("com.example.app".equals(pv.effectivePackage),"包名不被note覆盖");
  });
  test("schema无包名：note包名不采用，页面填写为准并警告",()->{
   CaptureBlock.HubItem it=item("Eva",
    "tag=capture-v1 targetPackage=com.note.app");
   CaptureBlock.PullPreview pv=CaptureBlock.buildPullPreview(
    it,schema(""),"com.page.app",false);
   assertTrue("com.page.app".equals(pv.effectivePackage),"页面为准");
   assertTrue(pv.warnings.toString().contains("未自动采用"),"警告 "+pv.warnings);
   CaptureBlock.PullPreview pv2=CaptureBlock.buildPullPreview(
    it,schema(""),"",false);
   assertTrue(pv2.effectivePackage.isEmpty(),"无页面包名则未定，不偷用note");
  });
  test("页面包名与schema不一致：schema为准并警告",()->{
   CaptureBlock.HubItem it=item("Eva","tag=capture-v1");
   CaptureBlock.PullPreview pv=CaptureBlock.buildPullPreview(
    it,schema("com.example.app"),"com.stale.app",false);
   assertTrue("com.example.app".equals(pv.effectivePackage),"schema为准");
   assertTrue(pv.warnings.toString().contains("以 schema 包名为准"),"警告");
  });
  test("预览坏内容拒绝：非JSON/缺entries",()->{
   CaptureBlock.HubItem it=item("Eva","tag=capture-v1");
   for(String bad:new String[]{"not json","{\"schemaVersion\":1}","[]"}){
    boolean threw=false;
    try{CaptureBlock.buildPullPreview(it,bad,"",false);}
    catch(IllegalArgumentException e){threw=true;}
    assertTrue(threw,"坏内容拒绝 "+bad);
   }
  });
  test("两阶段接线：预览不导入/确认才导入/取消清暂存/令牌不进日志",()->{
   String main=src("app/src/com/lvmancang/apkaistudio/MainActivity.java");
   assertTrue(main.contains("public String capturePullConfirm(boolean confirm)"),"确认桥");
   assertTrue(main.contains("captureTokenHeaders(token)"),"header接线");
   assertTrue(main.contains("hubGet(CaptureBlock.hubItemsUrl(base),")
    &&main.contains("CaptureBlock.MAX_ITEMS_BYTES, token)"),"列表带令牌");
   assertTrue(main.contains("hubDownloadUrl(base, it.id)"),"下载URL无令牌");
   assertTrue(main.contains("buildPullPreview(it, text, pkg, byId)"),"预览构建");
   assertTrue(main.contains("没有待确认的拉取预览"),"无预览确认拒绝");
   assertTrue(main.contains("captureClearPending();\n            if (!confirm)"),"取消清暂存");
   // 令牌不硬编码/不进日志：无 token=字面值、无 flightLog/Log 带 token 变量
   assertTrue(!main.matches("(?s).*token=[A-Za-z0-9_\\-]{8,}.*"),"无硬编码令牌");
   assertTrue(!main.contains("flightLogSync(\"CAPTURE\"")
    &&!main.contains("Log.d(TAG, token"),"令牌不进日志");
   String chat=src("app/web/chat.js");
   assertTrue(chat.contains("function capturePullConfirmUi")
    &&chat.contains("bridgeCall('capturePullConfirm'")
    &&chat.contains("尚未导入，确认后才进分析"),"JS预览确认");
   assertTrue(chat.contains("method==='capturePull'||method==='capturePullConfirm'"),"桥超时");
   String tpl=src("app/web/index.tpl.html");
   assertTrue(tpl.contains("id=\"capPullConfirmWrap\"")
    &&tpl.contains("确认导入分析")&&tpl.contains("取消不导入"),"确认/取消按钮");
   assertTrue(tpl.contains("无默认")&&tpl.contains("X-Capture-Token"),"设置说明");
  });
  test("版本6.6.0/code142一致",()->{
   assertTrue(src("app/web/core.js").contains("APP_VERSION='10.0.0'"),"APP_VERSION");
   String bs=src("build.sh");
   assertTrue(bs.contains("VERSION_NAME:-10.0.0}")
    &&bs.contains("VERSION_CODE:-186}"),"build版本");
   assertTrue(src("app/src/com/lvmancang/apkaistudio/MainActivity.java")
    .contains("闪退记录 v10.0.0"),"飞行记录版本");
  });
  System.out.println("V531: "+pass+" pass / "+fail+" fail");
  if(fail>0)System.exit(1);
 }
}

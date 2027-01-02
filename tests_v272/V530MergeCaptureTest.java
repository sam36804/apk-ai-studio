package com.lvmancang.apkaistudio;
import java.io.File;
import java.nio.file.Files;
import java.util.Map;

/** v5.3.2/code127 合并测试：Eva 主干四项保留 + 抓包并入 + P1 六修。 */
public class V530MergeCaptureTest {
 static int pass=0,fail=0;interface Body{void run()throws Exception;}
 static void test(String n,Body b){try{b.run();pass++;System.out.println("PASS [v530] "+n);}
  catch(Throwable e){fail++;System.out.println("FAIL [v530] "+n+" :: "+e);}}
 static void assertTrue(boolean c,String m){if(!c)throw new AssertionError(m);}
 static String src(String p)throws Exception{
  String s=new String(Files.readAllBytes(new File(p).toPath()),"UTF-8");
  if(p.endsWith("MainActivity.java")){String[] ps={"ActivityProcessBase","BridgeCore","BridgeMcpHttp","BridgeDevice","BridgeWorkspaceOpen","BridgeWorkspaceFiles","BridgePack","BridgeSearchFiles","BridgePlugin","BridgeCapture","BridgeBundle","BridgeShellSandbox","BridgeManifestDexEdit","BridgeInstall","BridgeSnapshot","BridgeDexTools","BridgeAnalysis","BridgeMiscUpdate","Bridge"};
   for(String n:ps){File f=new File(p.replace("MainActivity.java",n+".java"));
    if(f.isFile()){String t=new String(Files.readAllBytes(f.toPath()),"UTF-8");
     int cut=t.indexOf("// ---- 各职责层方法抽象声明"); if(cut>=0)t=t.substring(0,cut);
     s+="\n"+t;}}}
  return s;}
 static String json(){
  return "{\"schemaVersion\":1,\"source\":\"proxypin\",\"targetPackage\":\"com.example.app\","
   +"\"targetVersion\":\"1.2.3\",\"sensitive\":true,\"entries\":["
   +"{\"url\":\"https://ads.example.com/ad?id=9&token=SECRETQ\",\"host\":\"ads.example.com\","
   +"\"path\":\"/ad/12345?token=SECRETQ\",\"method\":\"POST\",\"status\":200,\"count\":3,"
   +"\"requestHeaders\":{\"Authorization\":\"Bearer SECRET_H\"},"
   +"\"requestBody\":\"REQ_BODY_X\",\"responseBody\":\"RESP_BODY_Y\"}]}";
 }
 public static void main(String[] a){
  test("P1-1口径绑构建变体公开拿不到个人",()->{
   assertTrue("public".equals(CaptureBlock.resolveMode(false,"personal")),"公开请求personal仍public");
   assertTrue("personal".equals(CaptureBlock.resolveMode(true,"public")),"个人锁定personal");
   CaptureBlock.ImportResult pub=CaptureBlock.importCaptureForBuild(json(),false,"","");
   assertTrue("public".equals(pub.mode)&&!pub.personalBuild,"公开导入");
   for(CaptureBlock.Entry e:pub.entries)
    assertTrue(e.headerValues.isEmpty()&&e.requestBody.isEmpty()
     &&e.responseBody.isEmpty()&&!e.url.contains("SECRETQ"),"公开剥离头值正文query");
   String main=src("app/src/com/lvmancang/apkaistudio/MainActivity.java");
   assertTrue(main.contains("importCaptureForBuild(text,")
    &&main.contains("personalBuild()"),"桥按变体锁定");
   String tpl=src("app/web/index.tpl.html");
   assertTrue(!tpl.contains("id=\"capMode\""),"页面无口径下拉");
   String chat=src("app/web/chat.js");
   assertTrue(!chat.contains("$('capMode')"),"JS不读下拉");
  });
  test("P1-2正文真存会话封顶+导入返回不带整包样本(v532文件查询)",()->{
   CaptureBlock.ImportResult per=CaptureBlock.importCaptureForBuild(json(),true,"","");
   assertTrue("REQ_BODY_X".equals(per.entries.get(0).requestBody)
    &&"RESP_BODY_Y".equals(per.entries.get(0).responseBody),"正文真存");
   assertTrue(per.bodyCharsKept>0,"正文字数");
   String lite=CaptureBlock.Json.write(CaptureBlock.importToMap(per));
   assertTrue(!lite.contains("entriesLite")&&!lite.contains("REQ_BODY_X")
    &&!lite.contains("RESP_BODY_Y"),"导入返回无entriesLite/正文，AI经capture_get查文件");
   StringBuilder big=new StringBuilder();
   for(int i=0;i<CaptureBlock.MAX_BODY_CHARS_PER_ENTRY+5000;i++)big.append('x');
   String bigJson="{\"schemaVersion\":1,\"entries\":[{\"host\":\"ads.example.com\","
    +"\"url\":\"https://ads.example.com/ad\",\"responseBody\":\""+big+"\"}]}";
   CaptureBlock.ImportResult capped=CaptureBlock.importCaptureForBuild(bigJson,true,"","");
   assertTrue(capped.entries.get(0).responseBody.length()
    ==CaptureBlock.MAX_BODY_CHARS_PER_ENTRY
    &&capped.entries.get(0).bodyTruncated&&capped.bodiesTruncated==1,"单条封顶截断明示");
   String har="{\"log\":{\"entries\":[{\"request\":{\"method\":\"POST\","
    +"\"url\":\"https://ads.foo.com/b\",\"headers\":[],"
    +"\"postData\":{\"text\":\"HAR_REQ\"}},\"response\":{\"status\":200,"
    +"\"content\":{\"text\":\"SEFSX1JFU1A=\",\"encoding\":\"base64\"}}}]}}";
   CaptureBlock.ImportResult h=CaptureBlock.importCaptureForBuild(har,true,"com.foo.app","");
   assertTrue("HAR_REQ".equals(h.entries.get(0).requestBody)
    &&"HAR_RESP".equals(h.entries.get(0).responseBody),"HAR正文含base64解码");
  });
  test("P1-3落盘摘要剥离sample与敏感值",()->{
   CaptureBlock.ImportResult per=CaptureBlock.importCaptureForBuild(json(),true,"","");
   String persist=CaptureBlock.Json.write(CaptureBlock.importPersistMap(per));
   assertTrue(!persist.contains("SECRETQ")&&!persist.contains("SECRET_H")
    &&!persist.contains("REQ_BODY_X")&&!persist.contains("entriesLite"),"落盘无token头值正文");
   assertTrue(persist.contains("https://ads.example.com/ad/{id}"),"sample模板化 "+persist);
  });
  test("P1-4记录损坏抛错+撤销逐项+无产物不假撤销",()->{
   boolean thrown=false;
   try{CaptureBlock.recordsFromJson("{损坏");}
   catch(IllegalArgumentException e){thrown=e.getMessage().contains("损坏");}
   assertTrue(thrown,"损坏明示抛错不静默空表");
   thrown=false;
   try{CaptureBlock.recordsFromJson("{}");}
   catch(IllegalArgumentException e){thrown=true;}
   assertTrue(thrown,"非数组抛错");
   assertTrue(CaptureBlock.recordsFromJson("").isEmpty(),"空文件空表");
   CaptureBlock.Record r=new CaptureBlock.Record();
   r.plan="domain";r.status="written";r.ruleFile="";
   assertTrue(!CaptureBlock.revokeBlockReason(r).isEmpty(),"domain无ruleFile不假撤销");
   r.ruleFile="/tmp/x.txt";r.pluginId="cap_x";
   assertTrue(CaptureBlock.revokeArtifacts(r).size()==2,"双产物逐项清");
   assertTrue(CaptureBlock.revokeBlockReason(r).isEmpty(),"有产物可撤销");
   CaptureBlock.Record sh=new CaptureBlock.Record();
   sh.plan="shadow";sh.status="shadow";
   assertTrue(CaptureBlock.revokeBlockReason(sh).isEmpty(),"影子可撤销");
   String main=src("app/src/com/lvmancang/apkaistudio/MainActivity.java");
   assertTrue(main.contains("records.json.corrupt-")
    &&main.contains("captureCleanArtifacts(rec, plan)")
    &&main.contains("captureCleanArtifacts(rec, \"\")"),"桥备份+换plan清旧+撤销逐项");
  });
  test("P1-5中置信门与非唯一选方法",()->{
   CaptureBlock.Evidence mid=new CaptureBlock.Evidence();
   mid.type="url-contains-host";mid.cls="com.example.A";mid.method="load";
   mid.signature="()V";mid.confidence="medium";mid.unique=true;
   CaptureBlock.PluginGate g=CaptureBlock.pluginGate(mid,1,false,false);
   assertTrue(!g.allowed&&g.needsConfirm,"中置信未确认拦");
   assertTrue(CaptureBlock.pluginGate(mid,1,true,false).allowed,"确认后放行");
   CaptureBlock.Evidence hi=new CaptureBlock.Evidence();
   hi.type="exact-host";hi.cls="com.example.A";hi.method="load";
   hi.signature="()V";hi.confidence="high";hi.unique=false;
   g=CaptureBlock.pluginGate(hi,3,true,false);
   assertTrue(!g.allowed&&g.needsSelection,"非唯一未选拦");
   assertTrue(CaptureBlock.pluginGate(hi,3,true,true).allowed,"选定后放行");
   hi.unique=true;
   assertTrue(CaptureBlock.pluginGate(hi,1,false,false).allowed,"高唯一直放");
   assertTrue(!CaptureBlock.pluginGate(null,0,true,true).allowed,"无证据不生成");
   String tpl=src("app/web/index.tpl.html");
   assertTrue(tpl.contains("capMethodSel")&&tpl.contains("capConfirmMedium"),"UI选方法+确认");
  });
  test("P1-6服务端复核host/target/规则生成/证据对上",()->{
   assertTrue(CaptureBlock.isValidHost("ads.example.com"),"合法host");
   for(String bad:new String[]{"","https://ads.example.com","ads.example.com:443",
     "ads.example.com/ad","a_b.example.com","localhost","-ads.example.com","ads..com","*.example.com"})
    assertTrue(!CaptureBlock.isValidHost(bad),"非法host "+bad);
   assertTrue(CaptureBlock.isValidPackage("com.example.app"),"合法包名");
   assertTrue(!CaptureBlock.isValidPackage("")&&!CaptureBlock.isValidPackage("com")
    &&!CaptureBlock.isValidPackage("com.example-app"),"非法包名");
   String main=src("app/src/com/lvmancang/apkaistudio/MainActivity.java");
   assertTrue(main.contains("CaptureBlock.domainRuleText(host, pkg,")
    &&!main.contains("CaptureBlock.str(in.get(\"domainRule\"))"),"domainRule服务端生成不信前端");
   assertTrue(main.contains("插件类方法不在服务端定位证据里")
    &&main.contains("captureLastLocate")&&main.contains("captureLastImport"),"证据/置信取服务端会话");
   assertTrue(main.contains("插件方案目标包名为空"),"target非空");
  });
  test("DexKit/jadx确认接线与降级摘要",()->{
   String dk="[DexKit 只读定位] mode=find_usage\n-- 使用该字符串的方法 --\n共 2 个方法\n"
    +"Lcom/example/A;->load()V\nLcom/example/B;->fetch()V\n-- 使用该字符串的类 --\n共 1 个类\n";
   String s=CaptureBlock.dexkitUsageSummary(dk,"ads.example.com");
   assertTrue(s.contains("方法 2 个")&&s.contains("类 1 个")&&s.contains("load"),"DexKit摘要 "+s);
   assertTrue(CaptureBlock.dexkitUsageSummary("ERROR: native加载失败","x.com")
    .contains("降级"),"DexKit降级明示");
   String jx="class A {\n void load(){\n  String u=\"https://ads.example.com/ad\";\n  fetch(u);\n }\n}";
   String js=CaptureBlock.jadxContextSnippet(jx,"ads.example.com",2000);
   assertTrue(js.contains("ads.example.com")&&js.contains("fetch"),"jadx上下文片段");
   assertTrue(CaptureBlock.jadxContextSnippet("class A{}","ads.example.com",2000)
    .contains("未直接出现"),"jadx无原文不冒充确认");
   String main=src("app/src/com/lvmancang/apkaistudio/MainActivity.java");
   assertTrue(main.contains("dexkitQueryLocked(ws.trim(),")
    &&main.contains("\"find_usage\"")
    &&main.contains("jadxDecompileLocked("),"桥接DexKit/jadx");
  });
  test("主干四项与抓包合并完整性+版本6.6.0/code142",()->{
   for(String f:new String[]{"Dexlib2Backend.java","JadxBackend.java","DexKitBackend.java","CaptureBlock.java"})
    assertTrue(new File("app/src/com/lvmancang/apkaistudio/"+f).isFile(),"文件 "+f);
   String specs=src("app/src/com/lvmancang/apkaistudio/ToolSpecs.java");
   assertTrue(specs.contains("jadx_decompile")&&specs.contains("dexkit_query")
    &&specs.contains("GROUPS"),"AI工具分组+jadx/dexkit工具");
   assertTrue(new File("libs/dexlib2-2.5.2.jar").isFile()
    &&new File("libs/jadx-core-1.5.6.jar").isFile()
    &&new File("app/lib/arm64-v8a/libdexkit.so").isFile(),"libs依赖");
   String core=src("app/web/core.js");
   assertTrue(core.contains("APP_VERSION='10.0.0'")
    &&core.contains("CAPABILITY_VERSION='cap-48'")
    &&core.contains("capture:'抓包定位屏蔽'"),"core版本/能力/页");
   String bs=src("build.sh");
   assertTrue(bs.contains("VERSION_NAME:-10.0.0}")&&bs.contains("VERSION_CODE:-186}"),"build版本");
   String chat=src("app/web/chat.js");
   assertTrue(chat.contains("function capturePullUi")&&chat.contains("captureExecute:1"),"拉取+mutating");
   String tpl=src("app/web/index.tpl.html");
   assertTrue(tpl.contains("id=\"page-capture\"")&&tpl.contains("openCapture()"),"抓包页入口");
  });
  System.out.println("V530: "+pass+" pass / "+fail+" fail");
  if(fail>0)System.exit(1);
 }
}

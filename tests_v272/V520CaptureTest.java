package com.lvmancang.apkaistudio;
import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** v5.2.0 抓包定位屏蔽 MVP 测试（方案C第1期，基线 v5.1.1/code122）。 */
public class V520CaptureTest {
 static int pass=0,fail=0;interface Body{void run()throws Exception;}
 static void test(String n,Body b){try{b.run();pass++;System.out.println("PASS [v520] "+n);}
  catch(Throwable e){fail++;System.out.println("FAIL [v520] "+n+" :: "+e);}}
 static void assertTrue(boolean c,String m){if(!c)throw new AssertionError(m);}
 static String src(String p)throws Exception{
  String s=new String(Files.readAllBytes(new File(p).toPath()),"UTF-8");
  if(p.endsWith("MainActivity.java")){String[] ps={"ActivityProcessBase","BridgeCore","BridgeMcpHttp","BridgeDevice","BridgeWorkspaceOpen","BridgeWorkspaceFiles","BridgePack","BridgeSearchFiles","BridgePlugin","BridgeCapture","BridgeBundle","BridgeShellSandbox","BridgeManifestDexEdit","BridgeInstall","BridgeSnapshot","BridgeDexTools","BridgeAnalysis","BridgeMiscUpdate","Bridge"};
   for(String n:ps){File f=new File(p.replace("MainActivity.java",n+".java"));
    if(f.isFile()){String t=new String(Files.readAllBytes(f.toPath()),"UTF-8");
     int cut=t.indexOf("// ---- 各职责层方法抽象声明"); if(cut>=0)t=t.substring(0,cut);
     s+="\n"+t;}}}
  return s;}
 static String entriesJson(){
  return "[{\"url\":\"https://ads.example.com/ad?id=9\",\"host\":\"ads.example.com\","
   +"\"path\":\"/ad\",\"method\":\"GET\",\"status\":200,\"count\":3,"
   +"\"headerNames\":[\"Host\",\"Authorization\"],"
   +"\"requestHeaders\":{\"Authorization\":\"Bearer X\"},\"responseBody\":\"{}\"},"
   +"{\"url\":\"https://api.example.com/feed/123\",\"host\":\"api.example.com\","
   +"\"path\":\"/feed/123\",\"method\":\"GET\",\"status\":200,\"count\":5},"
   +"{\"url\":\"https://analytics.foo.net/collect\",\"host\":\"analytics.foo.net\","
   +"\"path\":\"/collect\",\"method\":\"POST\",\"status\":204,\"count\":2}]";
 }
 static String schemaJson(String sha){
  return "{\"schemaVersion\":1,\"source\":\"proxypin\","
   +"\"capturedAt\":\"2026-12-28T10:00:00+08:00\","
   +"\"targetPackage\":\"com.example.app\",\"targetVersion\":\"1.2.3\","
   +"\"sensitive\":true,"+(sha==null?"":"\"sha256\":\""+sha+"\",")
   +"\"entries\":"+entriesJson()+"}";
 }
 static DexIndex sampleDex()throws Exception{
  DexIndexTest.DexBuilder b=new DexIndexTest.DexBuilder();
  String obj="Ljava/lang/Object;",str="Ljava/lang/String;";
  String loader="Lcom/example/ads/AdLoader;";
  String sdk="Lcom/qq/e/ads/SplashAd;";
  b.addString("https://ads.example.com/ad");
  b.addString("poolonly.example.net");
  b.addMethod(obj,"<init>","()V");
  b.addMethod(loader,"<init>","()V");
  b.addMethod(loader,"loadAd","()V");
  b.addMethod(sdk,"<init>","()V");
  DexIndexTest.ClassDef c=DexIndexTest.classDef(loader,obj,0x1);
  c.methods.add(new DexIndexTest.Member(loader+"-><init>()V",0x10001,
   DexIndexTest.ctorGen(obj+"-><init>()V")));
  c.methods.add(new DexIndexTest.Member(loader+"->loadAd()V",0x1,
   new DexIndexTest.CodeGen(){public DexIndexTest.Code gen(DexIndexTest.Idx idx){
    return new DexIndexTest.Code(2,1,0,DexIndexTest.cat(
     DexIndexTest.ins21c(0x1a,0,idx.string("https://ads.example.com/ad")),
     new int[]{0x0e}));}}));
  b.addClass(c);
  DexIndexTest.ClassDef s=DexIndexTest.classDef(sdk,obj,0x1);
  s.methods.add(new DexIndexTest.Member(sdk+"-><init>()V",0x10001,
   DexIndexTest.ctorGen(obj+"-><init>()V")));
  b.addClass(s);
  return new DexIndex(b.build());
 }
 public static void main(String[] a){
  test("schema导入+聚合分类+主业务不进候选",()->{
   CaptureBlock.ImportResult r=CaptureBlock.importCapture(
    schemaJson(null),"personal","","");
   assertTrue("schema".equals(r.format)&&r.schemaVersion==1,"format");
   assertTrue(r.entries.size()==3&&r.candidates.size()==3,"counts");
   assertTrue(r.sensitive,"sensitive标记");
   CaptureBlock.Candidate ad=null,main=null,stats=null;
   for(CaptureBlock.Candidate c:r.candidates){
    if(c.host.equals("ads.example.com"))ad=c;
    if(c.host.equals("api.example.com"))main=c;
    if(c.host.equals("analytics.foo.net"))stats=c;}
   assertTrue(ad!=null&&"ad".equals(ad.category)&&ad.blockCandidate&&ad.count==3,"ad候选");
   assertTrue(main!=null&&"main".equals(main.category)&&!main.blockCandidate,"主业务默认不进候选");
   assertTrue(stats!=null&&"stats".equals(stats.category),"统计分类");
   assertTrue(main.pathTemplates.contains("/feed/{id}"),"路径模板化");
  });
  test("schema版本不支持明示拒绝",()->{
   boolean thrown=false;
   try{CaptureBlock.importCapture(
    "{\"schemaVersion\":99,\"entries\":[{\"host\":\"a.com\"}]}","personal","","");}
   catch(IllegalArgumentException e){thrown=e.getMessage().contains("不支持");}
   assertTrue(thrown,"版本拒绝");
  });
  test("sha256摘要校验一致通过/不一致拒绝",()->{
   Object entries=CaptureBlock.Json.parse(entriesJson());
   String sha=CaptureBlock.sha256Hex(CaptureBlock.Json.canonical(entries));
   CaptureBlock.ImportResult r=CaptureBlock.importCapture(
    schemaJson(sha),"personal","","");
   assertTrue(r.hashVerified,"哈希已校验");
   boolean thrown=false;
   try{CaptureBlock.importCapture(schemaJson(
    "0000000000000000000000000000000000000000000000000000000000000000"),
    "personal","","");}
   catch(IllegalArgumentException e){thrown=e.getMessage().contains("摘要哈希不一致");}
   assertTrue(thrown,"哈希不一致拒绝");
  });
  test("HAR导入兼容",()->{
   String har="{\"log\":{\"creator\":{\"name\":\"ProxyPin\"},\"entries\":["
    +"{\"startedDateTime\":\"2026-12-28T10:00:00Z\",\"request\":{\"method\":\"GET\","
    +"\"url\":\"https://ads.foo.com/banner\",\"headers\":[{\"name\":\"Host\",\"value\":\"ads.foo.com\"}]},"
    +"\"response\":{\"status\":200,\"content\":{\"text\":\"x\"}}}]}}";
   CaptureBlock.ImportResult r=CaptureBlock.importCapture(
    har,"personal","com.foo.app","2.0");
   assertTrue("har".equals(r.format)&&r.entries.size()==1,"har条目");
   assertTrue("ads.foo.com".equals(r.candidates.get(0).host),"har host");
   assertTrue("ad".equals(r.candidates.get(0).category),"har分类");
  });
  test("公开版脱敏/个人版不脱敏",()->{
   CaptureBlock.ImportResult pub=CaptureBlock.importCapture(
    schemaJson(null),"public","","");
   assertTrue(pub.strippedHeaderValues>=1&&pub.strippedBodies>=1,"公开版剥离计数");
   for(CaptureBlock.Entry e:pub.entries)
    assertTrue(e.headerValues.isEmpty()&&!e.url.contains("id=9"),"公开版无头值/query");
   CaptureBlock.ImportResult per=CaptureBlock.importCapture(
    schemaJson(null),"personal","","");
   boolean kept=false;
   for(CaptureBlock.Entry e:per.entries)
    if("Bearer X".equals(e.headerValues.get("Authorization")))kept=true;
   assertTrue(kept,"个人版完整保留");
  });
  test("包名不一致警告以页面为准",()->{
   CaptureBlock.ImportResult r=CaptureBlock.importCapture(
    schemaJson(null),"personal","com.other.app","");
   assertTrue("com.other.app".equals(r.targetPackage),"页面包名");
   boolean w=false;for(String s:r.warnings)if(s.contains("不一致"))w=true;
   assertTrue(w,"不一致警告");
  });
  test("字符串原文定位高置信落方法+证据字段",()->{
   DexIndex idx=sampleDex();
   CaptureBlock.LocateResult r=CaptureBlock.locate(
    idx,"ads.example.com",Arrays.asList("/ad"),"com.example.app");
   assertTrue("high".equals(r.confidence),"高置信 "+r.confidence);
   assertTrue(r.best!=null&&"com.example.ads.AdLoader".equals(r.best.cls)
    &&"loadAd".equals(r.best.method),"落具体方法");
   assertTrue(r.best.unique,"唯一引用");
   assertTrue(r.best.attribution.contains("同厂商包"),"归属依据 "+r.best.attribution);
   boolean sdk=false;
   for(CaptureBlock.Evidence e:r.evidence)
    if("sdk-feature".equals(e.type))sdk=true;
   assertTrue(sdk,"SDK特征证据(优量汇)");
  });
  test("池中未落方法中置信/搜不到低置信降级",()->{
   DexIndex idx=sampleDex();
   CaptureBlock.LocateResult mid=CaptureBlock.locate(
    idx,"poolonly.example.net",new ArrayList<String>(),"com.example.app");
   assertTrue("medium".equals(mid.confidence),"池中中置信 "+mid.confidence);
   CaptureBlock.LocateResult low=CaptureBlock.locate(
    idx,"notfound.example.org",new ArrayList<String>(),"com.example.app");
   // 包内有优量汇SDK特征时整体中置信但证据明示与域名无关；
   // 无SDK关联证据时域名本身低置信降级文案必须在
   boolean degrade=false;
   for(String n:low.notes)if(n.contains("中置信")||n.contains("降级域名规则"))degrade=true;
   assertTrue(degrade,"降级明示");
   CaptureBlock.LocateResult none=CaptureBlock.locate(
    null,"ads.example.com",new ArrayList<String>(),"com.example.app");
   assertTrue("low".equals(none.confidence),"无dex低置信");
  });
  test("域名规则+插件生成默认禁用+改包只说明",()->{
   String rule=CaptureBlock.domainRuleText(
    "ads.example.com","com.example.app","1.2.3","疑似广告");
   assertTrue(rule.contains("\nads.example.com\n"),"规则一行一域名");
   DexIndex idx=sampleDex();
   CaptureBlock.LocateResult r=CaptureBlock.locate(
    idx,"ads.example.com",Arrays.asList("/ad"),"com.example.app");
   PluginConfig.Plugin p=CaptureBlock.pluginPlan(
    "ads.example.com","com.example.app",r.best);
   assertTrue(p!=null&&!p.enabled,"插件默认禁用");
   assertTrue(PluginConfig.TYPE_METHOD_HOOK.equals(p.type),"method_hook");
   assertTrue("void".equals(p.returnSpec),"void返回值规格");
   String preview=CaptureBlock.pluginPreview(p);
   assertTrue(preview.contains("默认禁用")&&preview.contains(p.id),"预览全文");
   assertTrue(CaptureBlock.pluginPlan("x.com","com.example.app",null)==null,
    "未落方法不生成插件");
   assertTrue(CaptureBlock.repackNote().contains("不自动执行")&&CaptureBlock.repackNote().contains("dexlib2"),"改包不自动执行+dexlib2");
  });
  test("影子回放计数",()->{
   CaptureBlock.ImportResult r=CaptureBlock.importCapture(
    schemaJson(null),"personal","","");
   Map<String,Object> sh=CaptureBlock.shadowCount(r.entries,"ads.example.com");
   assertTrue(Integer.valueOf(3).equals(sh.get("shadowHits")),"影子命中3");
   assertTrue(String.valueOf(sh.get("note")).contains("非真机实时"),"影子口径");
  });
  test("屏蔽记录序列化+撤销状态+版本变化明示",()->{
   CaptureBlock.Record rec=new CaptureBlock.Record();
   rec.id="cap1";rec.targetPackage="com.example.app";rec.targetVersion="1.2.3";
   rec.host="ads.example.com";rec.plan="domain";rec.status="written";
   rec.shadowHits=3;rec.sensitive=true;rec.mode="personal";
   List<CaptureBlock.Record> list=new ArrayList<CaptureBlock.Record>();
   list.add(rec);
   List<CaptureBlock.Record> back=CaptureBlock.recordsFromJson(
    CaptureBlock.recordsToJson(list));
   assertTrue(back.size()==1&&"ads.example.com".equals(back.get(0).host)
    &&back.get(0).sensitive,"记录往返");
   back.get(0).status="revoked";
   assertTrue("revoked".equals(CaptureBlock.recordsFromJson(
    CaptureBlock.recordsToJson(back)).get(0).status),"撤销状态往返");
   assertTrue(CaptureBlock.staleNote(rec,"1.2.3").isEmpty(),"同版本不警告");
   assertTrue(CaptureBlock.staleNote(rec,"2.0").contains("重新"),"版本变化明示");
  });
  test("SDK特征库数据驱动带来源",()->{
   assertTrue(CaptureBlock.SDK_FEATURES.size()>=8,"特征条数");
   for(CaptureBlock.SdkFeature f:CaptureBlock.SDK_FEATURES)
    assertTrue(!f.prefix.isEmpty()&&!f.source.isEmpty(),"特征带来源 "+f.name);
  });
  test("UI入口/页面/桥接线与版本6.6.0/code142",()->{
   try{
    String tpl=src("app/web/index.tpl.html");
    assertTrue(tpl.contains("onclick=\"openCapture()\""),"工具箱入口");
    assertTrue(tpl.contains("id=\"page-capture\""),"独立页");
    assertTrue(tpl.contains("构建变体锁定")
     &&!tpl.contains("id=\"capMode\""),"口径锁定无下拉");
    String core=src("app/web/core.js");
    assertTrue(core.contains("APP_VERSION='10.0.0'"),"APP_VERSION");
    assertTrue(core.contains("capture:'抓包定位屏蔽'"),"页标题");
    String chat=src("app/web/chat.js");
    assertTrue(chat.contains("function openCapture()"),"openCapture");
    assertTrue(chat.contains("captureExecute:1"),"mutating登记");
    String main=src("app/src/com/lvmancang/apkaistudio/MainActivity.java");
    assertTrue(main.contains("public String captureImport"),"桥导入");
    assertTrue(main.contains("withHeavyLock(\"capture_locate\""),"定位走重型锁");
    assertTrue(main.contains("public String captureRevoke"),"桥撤销");
    String bs=src("build.sh");
    assertTrue(bs.contains("VERSION_NAME:-10.0.0}")
     &&bs.contains("VERSION_CODE:-186}"),"build版本");
   }catch(Exception e){throw new AssertionError(e);}
  });
  System.out.println("V520: "+pass+" pass / "+fail+" fail");
  if(fail>0)System.exit(1);
 }
}

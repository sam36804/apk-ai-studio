package com.lvmancang.apkaistudio;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** v5.3.3 深挖复核修复回归（工具循环/资料包/抓包定位）。 */
public class V533DeepFixTest {
 static int pass=0,fail=0;interface Body{void run()throws Exception;}
 static void test(String n,Body b){try{b.run();pass++;System.out.println("PASS [v533deep] "+n);}
  catch(Throwable e){fail++;System.out.println("FAIL [v533deep] "+n+" :: "+e);}}
 static void assertTrue(boolean c,String m){if(!c)throw new AssertionError(m);}
 static String src(String p)throws Exception{
  String s=new String(Files.readAllBytes(new File(p).toPath()),"UTF-8");
  if(p.endsWith("MainActivity.java")){String[] ps={"ActivityProcessBase","BridgeCore","BridgeMcpHttp","BridgeDevice","BridgeWorkspaceOpen","BridgeWorkspaceFiles","BridgePack","BridgeSearchFiles","BridgePlugin","BridgeCapture","BridgeBundle","BridgeShellSandbox","BridgeManifestDexEdit","BridgeInstall","BridgeSnapshot","BridgeDexTools","BridgeAnalysis","BridgeMiscUpdate","Bridge"};
   for(String n:ps){File f=new File(p.replace("MainActivity.java",n+".java"));
    if(f.isFile()){String t=new String(Files.readAllBytes(f.toPath()),"UTF-8");
     int cut=t.indexOf("// ---- 各职责层方法抽象声明"); if(cut>=0)t=t.substring(0,cut);
     s+="\n"+t;}}}
  return s;}
 static CaptureBlock.Candidate cand(String host,String pkg){
  CaptureBlock.Entry e=new CaptureBlock.Entry();
  e.host=host;e.url="https://"+host+"/feed";e.path="/feed";e.count=1;
  return CaptureBlock.aggregate(Arrays.asList(e),pkg).get(0);}

 public static void main(String[] a){
  test("定位唯一性:截断不标unique+子串边界+exact带端口",()->{
   assertTrue(CaptureBlock.isExactHostString(
    "https://ads.example.com:8443/ad?x=1","ads.example.com"),"端口exact");
   assertTrue(CaptureBlock.isExactHostString(
    "//ads.example.com./ad","ads.example.com"),"尾点exact");
   assertTrue(!CaptureBlock.hostBoundaryHit(
    "https://fakeads.example.com/ad","ads.example.com"),"更长标签不算");
   assertTrue(!CaptureBlock.hostBoundaryHit(
    "https://ads.example.com.evil.com/ad","ads.example.com"),"别人子域不算");
   assertTrue(CaptureBlock.hostBoundaryHit(
    "https://x.ads.example.com/ad","ads.example.com"),"子域算边界");
   String cap=src("app/src/com/lvmancang/apkaistudio/CaptureBlock.java");
   assertTrue(cap.contains("ev.unique = !r.truncated"),"截断不标unique");
   String main=src("app/src/com/lvmancang/apkaistudio/MainActivity.java");
   assertTrue(main.contains("!captureLastLocate.truncated"),
    "execute截断须明确选方法");
   String chat=src("app/web/chat.js");
   assertTrue(chat.contains("非唯一/截断未确认唯一：请选择"),
    "UI默认不替选第一个");
  });
  test("分类:品牌子串冒充不算主业务+cdn标签边界",()->{
   assertTrue(!"main".equals(cand("faketencent.com","com.tencent.mm").category),
    "fake品牌不算main");
   assertTrue("main".equals(cand("api.tencent.com","com.tencent.mm").category),
    "真品牌标签main");
   assertTrue(!cand("acdnb.example.com","com.example.app").sharedCdn,
    "cdn子串不算共用CDN");
   assertTrue(cand("cdn.example.com","com.example.app").sharedCdn,
    "cdn标签算共用CDN");
  });
  test("导入:host归一+无效条目跳过明示",()->{
   String json="{\"schemaVersion\":1,\"targetPackage\":\"com.example.app\",\"entries\":["
    +"{\"host\":\"https://Ads.Example.com:8443/ad\",\"url\":\"https://ads.example.com/ad\",\"path\":\"/ad\"},"
    +"{\"host\":\"\",\"url\":\"\",\"path\":\"/x\"},123]}";
   CaptureBlock.ImportResult r=
    CaptureBlock.importCaptureForBuild(json,true,"","");
   assertTrue(r.entries.size()==1
    &&"ads.example.com".equals(r.entries.get(0).host),"host归一 "+r.entries.get(0).host);
   assertTrue(r.warnings.toString().contains("跳过 2 条"),"跳过明示 "+r.warnings);
  });
  test("插件id含签名:重载不撞id",()->{
   CaptureBlock.Evidence e1=new CaptureBlock.Evidence();
   e1.cls="com.example.A";e1.method="load";e1.signature="()V";
   e1.confidence="high";
   CaptureBlock.Evidence e2=new CaptureBlock.Evidence();
   e2.cls="com.example.A";e2.method="load";e2.signature="(I)V";
   e2.confidence="high";
   String id1=CaptureBlock.pluginPlan("ads.example.com","com.example.app",e1).id;
   String id2=CaptureBlock.pluginPlan("ads.example.com","com.example.app",e2).id;
   assertTrue(!id1.equals(id2),"重载id不同 "+id1+" vs "+id2);
  });
  test("DexKit摘要:计数未解析不报0+子串语义明示",()->{
   String s=CaptureBlock.dexkitUsageSummary(
    "[DexKit] 格式变了没有计数行","ads.example.com");
   assertTrue(s.contains("未解析出计数")&&!s.contains("方法 0 个"),s);
   String ok=CaptureBlock.dexkitUsageSummary(
    "-- 使用该字符串的方法 --\n共 2 个方法\nLcom/example/A;->load()V\n"
    +"-- 使用该字符串的类 --\n共 1 个类\n","ads.example.com");
   assertTrue(ok.contains("子串含")&&ok.contains("方法 2 个"),ok);
  });
  test("资料包脱敏:Authorization整值+私人域名边界不误伤公开域名",()->{
   String s=BundleBlock.scrubPublicText(
    "\"authorization\":\"Basic dXNlcjpwYXNzd29yZA==\"");
   assertTrue(!s.contains("dXNlcjpwYXNzd29yZA"),"Basic凭证打码 "+s);
   List<String> priv=Arrays.asList("example.com");
   String m=BundleBlock.maskPrivateDomains(
    "fakeexample.com ads.example.com.evil.com sub.example.com "
    +"ads.other.com",priv);
   assertTrue(m.contains("fakeexample.com"),"公开域名不误伤 "+m);
   assertTrue(m.contains("ads.example.com.evil.com"),"别人子域不半打码 "+m);
   assertTrue(m.contains("***.private")&&m.contains("ads.other.com"),
    "私人子域打码+候选保留 "+m);
   String ip=BundleBlock.maskPrivateDomains("10.1.2.3.4 与 10.1.2.3:8080",null);
   assertTrue(ip.contains("10.1.2.3.4")&&ip.contains("***.***.***.***"),
    "IP边界 "+ip);
  });
  test("资料包注册表200:先丢已删保待删+回读口径",()->{
   List<BundleBlock.BundleRecord> list=new ArrayList<BundleBlock.BundleRecord>();
   for(int i=0;i<205;i++){
    BundleBlock.BundleRecord r=new BundleBlock.BundleRecord();
    r.itemId="id"+i;
    r.status=i<3?"deleted-manual":(i<5?"expired-pending-manual-delete":"active");
    list.add(r);}
   List<BundleBlock.BundleRecord> back=BundleBlock.recordsFromJson(
    BundleBlock.recordsToJson(list));
   assertTrue(back.size()==200,"封顶200实得"+back.size());
   assertTrue("id3".equals(back.get(0).itemId),
    "先丢deleted保pending,首条="+back.get(0).itemId);
   assertTrue("id204".equals(back.get(back.size()-1).itemId),"最新保留");
   String main=src("app/src/com/lvmancang/apkaistudio/MainActivity.java");
   assertTrue(main.contains("BundleBlock.cappedRecords(records).size()"),
    "回读按封顶条数比,满200不假报失败");
  });
  test("验包:bundleVersion不支持+manifest自列拒绝",()->{
   String manifest="{\"bundleVersion\":99,\"mode\":\"public\",\"files\":[]}";
   ByteArrayOutputStream bos=new ByteArrayOutputStream();
   ZipOutputStream zos=new ZipOutputStream(bos);
   for(String[] e:new String[][]{{"manifest.json",manifest},
       {"task.md","x"},{"capture.json","{}"},
       {"capture_summary.md","x"}}){
    zos.putNextEntry(new ZipEntry(e[0]));
    zos.write(e[1].getBytes("UTF-8"));zos.closeEntry();}
   zos.close();byte[] zip=bos.toByteArray();
   boolean threw=false;
   try{BundleBlock.verifyBundle(zip,CaptureBlock.sha256HexBytes(zip));}
   catch(IllegalArgumentException e){
    threw=e.getMessage().contains("bundleVersion");}
   assertTrue(threw,"bundleVersion拒绝");
  });
  test("重型锁:守卫锁内判+capture_locate临界拒绝",()->{
   assertTrue(MemoryGuard.heavyMustRefuse("capture_locate",
    492L*1024*1024,512L*1024*1024),"capture_locate临界拒绝");
   String main=src("app/src/com/lvmancang/apkaistudio/MainActivity.java");
   int lockAt=main.indexOf("heavyLock.lockInterruptibly()");
   int gateAt=main.indexOf("String gate = heavyGate(what);");
   assertTrue(lockAt>=0&&gateAt>lockAt,"heavyGate在锁内 "+lockAt+"/"+gateAt);
   assertTrue(main.contains("heavyLock.getHoldCount() > 1"),"重入不重复清缓存");
  });
  test("工具循环护栏与桥超时接线(JS源码断言,行为见run_tests)",()->{
   String agent=src("app/web/agent.js");
   assertTrue(agent.contains("单批工具调用超过 20 个上限"),"单批上限");
   assertTrue(agent.contains("同批重复写调用"),"同批重复写拦截");
   assertTrue(agent.contains("相同工具调用已连续执行 3 次"),"连续重复拦截");
   assertTrue(agent.contains("run.emptyRetries=0"),"空回复计数清零");
   String chat=src("app/web/chat.js");
   assertTrue(chat.contains("method==='captureBundleCreate')return 600"),
    "资料包桥超时600");
   assertTrue(chat.contains("method==='jadxDecompile'"),"jadx桥超时300名单");
   assertTrue(chat.contains("对话文本已排队"),"一键发排队口径");
   String core=src("app/web/core.js");
   assertTrue(core.contains("tailTotal-=tailLens.shift()"),"断点封顶O(n)");
  });
  System.out.println("[v533deep] PASS="+pass+" FAIL="+fail);
  if(fail>0)System.exit(1);
 }
}

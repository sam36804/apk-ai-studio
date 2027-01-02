package com.lvmancang.apkaistudio;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/** v5.3.3/code128 资料包临时下载分析验收探针（设计 b43245efc7d3 MVP）。 */
public class V533BundleTest {
 static int pass=0,fail=0;interface Body{void run()throws Exception;}
 static void test(String n,Body b){try{b.run();pass++;System.out.println("PASS [v533] "+n);}
  catch(Throwable e){fail++;System.out.println("FAIL [v533] "+n+" :: "+e);}}
 static void assertTrue(boolean c,String m){if(!c)throw new AssertionError(m);}
 static String src(String p)throws Exception{
  String s=new String(Files.readAllBytes(new File(p).toPath()),"UTF-8");
  if(p.endsWith("MainActivity.java")){String[] ps={"ActivityProcessBase","BridgeCore","BridgeMcpHttp","BridgeDevice","BridgeWorkspaceOpen","BridgeWorkspaceFiles","BridgePack","BridgeSearchFiles","BridgePlugin","BridgeCapture","BridgeBundle","BridgeShellSandbox","BridgeManifestDexEdit","BridgeInstall","BridgeSnapshot","BridgeDexTools","BridgeAnalysis","BridgeMiscUpdate","Bridge"};
   for(String n:ps){File f=new File(p.replace("MainActivity.java",n+".java"));
    if(f.isFile()){String t=new String(Files.readAllBytes(f.toPath()),"UTF-8");
     int cut=t.indexOf("// ---- 各职责层方法抽象声明"); if(cut>=0)t=t.substring(0,cut);
     s+="\n"+t;}}}
  return s;}

 /** 52 条抓包（对齐设计 §13.1 验收规模，含敏感头/正文）。 */
 static String json52(){
  StringBuilder sb=new StringBuilder();
  sb.append("{\"schemaVersion\":1,\"source\":\"proxypin\",")
    .append("\"capturedAt\":\"2026-12-28T20:00:00+08:00\",")
    .append("\"targetPackage\":\"com.example.shop\",\"targetVersion\":\"9.9\",")
    .append("\"sensitive\":true,\"entries\":[");
  List<String> es=new ArrayList<String>();
  for(int i=0;i<30;i++)
   es.add("{\"url\":\"https://ads.example.com/ad?id="+i+"&token=SECRET_TOKEN_"+i
    +"\",\"host\":\"ads.example.com\",\"path\":\"/ad?id="+i
    +"\",\"method\":\"GET\",\"status\":200,\"count\":1,"
    +"\"requestHeaders\":{\"Cookie\":\"session=SECRET_COOKIE\",\"Authorization\":\"Bearer SECRET_BEARER\"},"
    +"\"responseBody\":\"AD_BODY_"+i+"\"}");
  for(int i=0;i<15;i++)
   es.add("{\"url\":\"https://api.example.com/feed?page="+i
    +"\",\"host\":\"api.example.com\",\"path\":\"/feed?page="+i
    +"\",\"method\":\"POST\",\"status\":200,\"responseBody\":\"FEED_BODY\"}");
  for(int i=0;i<7;i++)
   es.add("{\"url\":\"https://stats.example.com/report?i="+i
    +"\",\"host\":\"stats.example.com\",\"path\":\"/report\",\"method\":\"POST\",\"status\":204}");
  for(int i=0;i<es.size();i++){if(i>0)sb.append(',');sb.append(es.get(i));}
  sb.append("]}");
  return sb.toString();
 }
 static CaptureBlock.CaptureFileRef ref(CaptureBlock.ImportResult r){
  CaptureBlock.CaptureFileRef f=new CaptureBlock.CaptureFileRef();
  f.name="capture-20261228-200000-000.json";
  f.relPath="captures/"+f.name;
  f.sha256=CaptureBlock.sha256Hex("fixture");
  f.importedAt="2026-12-28 20:00:00";f.source="本地导入（粘贴/路径）";
  f.entryCount=r.entries.size();f.targetPackage=r.targetPackage;f.mode=r.mode;
  return f;}
 static Map<String,String> unzip(byte[] zip)throws Exception{
  Map<String,String> out=new LinkedHashMap<String,String>();
  ZipInputStream zis=new ZipInputStream(new ByteArrayInputStream(zip),java.nio.charset.StandardCharsets.UTF_8);
  ZipEntry e;byte[] buf=new byte[65536];
  while((e=zis.getNextEntry())!=null){
   ByteArrayOutputStream one=new ByteArrayOutputStream();int n;
   while((n=zis.read(buf))>0)one.write(buf,0,n);
   out.put(e.getName(),new String(one.toByteArray(),"UTF-8"));}
  zis.close();return out;}
 static byte[] zipOf(String[] names,String[] bodies)throws Exception{
  ByteArrayOutputStream bos=new ByteArrayOutputStream();
  ZipOutputStream zos=new ZipOutputStream(bos,java.nio.charset.StandardCharsets.UTF_8);
  for(int i=0;i<names.length;i++){zos.putNextEntry(new ZipEntry(names[i]));
   zos.write(bodies[i].getBytes("UTF-8"));zos.closeEntry();}
  zos.close();return bos.toByteArray();}

 public static void main(String[] a){
  final String json=json52();
  final long now=1767000000000L;
  final CaptureBlock.ImportResult per=
   CaptureBlock.importCaptureForQuery(json,true,"","");
  final CaptureBlock.ImportResult pub=
   CaptureBlock.importCaptureForQuery(json,false,"","");

  test("打包结构manifest第一+白名单+清单sha/大小+24h过期",()->{
   BundleBlock.BundleResult b=BundleBlock.buildBundle(per,ref(per),json,
    "抓包定位屏蔽","判定广告域名","已试域名规则",true,now);
   Map<String,String> files=unzip(b.zipBytes);
   assertTrue(new ArrayList<String>(files.keySet()).get(0)
    .equals("manifest.json"),"manifest第一文件");
   assertTrue(files.keySet().toString().equals(
    "[manifest.json, task.md, capture.json, capture_summary.md, notes.md]"),
    "白名单五文件 "+files.keySet());
   assertTrue(b.fileName.startsWith("bundle-capture-")
    &&b.fileName.endsWith(".zip"),"本地名§3 "+b.fileName);
   assertTrue(b.hubName.startsWith("bundle-")
    &&!b.hubName.contains("capture"),"hub名§4 "+b.hubName);
   assertTrue(b.title.equals("[bundle] com.example.shop 抓包定位屏蔽"),
    "title "+b.title);
   assertTrue(b.note.contains("tag=bundle-v1")
    &&b.note.contains("targetPackage=com.example.shop"),"note标记");
   assertTrue(b.expiresAtMillis-b.createdAtMillis==24L*3600*1000,"24h过期");
   Map<String,Object> man=BundleBlock.verifyBundle(b.zipBytes,b.sha256);
   assertTrue("personal".equals(man.get("mode"))
    &&"com.example.shop".equals(man.get("targetPackage"))
    &&Integer.valueOf(52).equals(((Number)man.get("entryCount")).intValue()),
    "manifest字段");
   assertTrue(b.sha256.equals(CaptureBlock.sha256HexBytes(b.zipBytes)),
    "整包sha");
   assertTrue(files.get("task.md").contains("结论、证据")
    &&files.get("task.md").contains("只分析不执行"),"task五段+只分析");
   assertTrue(files.get("capture_summary.md").contains("ads.example.com")
    &&files.get("capture_summary.md").contains("总条数: 52"),"摘要候选表");
  });
  test("52条MVP闭环:打包→上传标记→回核→提示词→分段读",()->{
   BundleBlock.BundleResult b=BundleBlock.buildBundle(per,ref(per),json,
    "广告判定","", "",true,now);
   String url=BundleBlock.hubUploadUrl("https://hub.example.com",
    b.hubName,b.title,BundleBlock.BUNDLE_AUTHOR,"",b.note);
   assertTrue(url.contains("/api/upload?name=bundle-")
    &&url.contains("tag%3Dbundle-v1"),"上传URL标记 "+url);
   CaptureBlock.HubItem it=BundleBlock.parseUploadResponse(
    "{\"id\":\"abc123\",\"name\":\""+b.hubName+"\",\"size\":"
    +b.zipBytes.length+",\"sha256\":\""+b.sha256+"\",\"title\":\""
    +b.title+"\",\"note\":\""+b.note+"\"}");
   assertTrue(BundleBlock.isBundleItem(it),"条目标记判定");
   // 回下载核（模拟下载字节=本地包）
   CaptureBlock.HubItem expect=new CaptureBlock.HubItem();
   expect.id=it.id;expect.size=b.zipBytes.length;expect.sha256=b.sha256;
   assertTrue(CaptureBlock.verifyHubDownload(expect,b.zipBytes)==null,
    "回下载大小+sha一致");
   BundleBlock.verifyBundle(b.zipBytes,b.sha256);
   String prompt=BundleBlock.renderPrompt("",
    "https://hub.example.com/api/download?id="+it.id,b.sha256,
    b.taskType,b.targetPackage);
   assertTrue(prompt.contains("id=abc123")&&prompt.contains(b.sha256)
    &&prompt.contains("不一致停下报告"),"固定提示词渲染");
   Map<String,String> files=unzip(b.zipBytes);
   assertTrue(files.get("capture.json").equals(json),"capture原文完整");
   String conv=BundleBlock.buildConversationText(prompt,b.summaryMd);
   assertTrue(conv.length()<=2000,"对话≤2000 实得"+conv.length());
   assertTrue(!conv.contains("SECRET_COOKIE"),"对话不带抓包原文");
  });
  test("个人完整不脱敏 vs 公开打包前脱敏绑构建",()->{
   BundleBlock.BundleResult bp=BundleBlock.buildBundle(per,ref(per),json,
    "抓包定位屏蔽","联系 test@example.com 手机13800138000 token=abc123456",
    "Cookie: session=xyz",true,now);
   String allP=unzip(bp.zipBytes).toString();
   assertTrue(allP.contains("SECRET_COOKIE")
    &&allP.contains("test@example.com"),"个人版完整");
   BundleBlock.BundleResult bu=BundleBlock.buildBundle(pub,ref(pub),json,
    "抓包定位屏蔽","联系 test@example.com 手机13800138000 token=abc123456",
    "Cookie: session=xyz; Bearer abcdefgh1234",false,now);
   String allU=unzip(bu.zipBytes).toString();
   assertTrue(!allU.contains("SECRET_COOKIE")
    &&!allU.contains("SECRET_BEARER")&&!allU.contains("AD_BODY")
    &&!allU.contains("test@example.com")&&!allU.contains("13800138000")
    &&!allU.contains("abc123456")&&!allU.contains("session=xyz"),
    "公开版无token/Cookie/邮箱/手机号/正文");
   assertTrue("public".equals(bu.mode)&&!bu.warnings.isEmpty(),
    "公开口径+打码警告");
   BundleBlock.verifyBundle(bu.zipBytes,bu.sha256);
  });
  test("口径不一致/空抓包/无原文拒绝不假成功",()->{
   int threw=0;
   try{BundleBlock.buildBundle(per,ref(per),json,"x","","",false,now);}
   catch(IllegalArgumentException e){if(e.getMessage().contains("不一致"))threw++;}
   try{BundleBlock.buildBundle(new CaptureBlock.ImportResult(),ref(per),
    json,"x","","",true,now);}
   catch(IllegalArgumentException e){if(e.getMessage().contains("先导入"))threw++;}
   try{BundleBlock.buildBundle(per,ref(per),"","x","","",true,now);}
   catch(IllegalArgumentException e){if(e.getMessage().contains("原文缺失"))threw++;}
   assertTrue(threw==3,"三类拒绝明示 threw="+threw);
  });
  test("验包:整包sha不一致停下+篡改+白名单外+manifest非第一",()->{
   BundleBlock.BundleResult b=BundleBlock.buildBundle(per,ref(per),json,
    "抓包定位屏蔽","","",true,now);
   int threw=0;
   try{BundleBlock.verifyBundle(b.zipBytes,
    CaptureBlock.sha256Hex("other"));}
   catch(IllegalArgumentException e){
    if(e.getMessage().contains("停下报告"))threw++;}
   Map<String,String> files=unzip(b.zipBytes);
   byte[] tampered=zipOf(
    new String[]{"manifest.json","task.md","capture.json",
     "capture_summary.md"},
    new String[]{files.get("manifest.json"),files.get("task.md"),
     files.get("capture.json")+" ",files.get("capture_summary.md")});
   try{BundleBlock.verifyBundle(tampered,CaptureBlock.sha256HexBytes(tampered));}
   catch(IllegalArgumentException e){
    if(e.getMessage().contains("不一致"))threw++;}
   byte[] evil=zipOf(new String[]{"manifest.json","evil.sh"},
    new String[]{files.get("manifest.json"),"rm"});
   try{BundleBlock.verifyBundle(evil,CaptureBlock.sha256HexBytes(evil));}
   catch(IllegalArgumentException e){
    if(e.getMessage().contains("白名单外"))threw++;}
   byte[] notFirst=zipOf(new String[]{"task.md","manifest.json"},
    new String[]{"x",files.get("manifest.json")});
   try{BundleBlock.verifyBundle(notFirst,CaptureBlock.sha256HexBytes(notFirst));}
   catch(IllegalArgumentException e){
    if(e.getMessage().contains("第一文件"))threw++;}
   assertTrue(threw==4,"验包四拒绝 threw="+threw);
  });
  test("过期24h标记清理+手动删不误标+注册表往返/损坏抛错",()->{
   BundleBlock.BundleRecord r1=new BundleBlock.BundleRecord();
   r1.itemId="id1";r1.createdAtMillis=now;
   r1.expiresAtMillis=now+BundleBlock.EXPIRY_MILLIS;r1.status="active";
   BundleBlock.BundleRecord r2=new BundleBlock.BundleRecord();
   r2.itemId="id2";r2.createdAtMillis=now;
   r2.expiresAtMillis=now+BundleBlock.EXPIRY_MILLIS;
   r2.status="deleted-manual";
   List<BundleBlock.BundleRecord> list=new ArrayList<BundleBlock.BundleRecord>();
   list.add(r1);list.add(r2);
   assertTrue(BundleBlock.markExpired(list,
    now+BundleBlock.EXPIRY_MILLIS-1).isEmpty(),"未到期不标");
   List<BundleBlock.BundleRecord> newly=BundleBlock.markExpired(list,
    now+BundleBlock.EXPIRY_MILLIS);
   assertTrue(newly.size()==1&&"id1".equals(newly.get(0).itemId)
    &&"expired-pending-manual-delete".equals(r1.status)
    &&"deleted-manual".equals(r2.status),"到期标记待手动删");
   assertTrue(BundleBlock.markExpired(list,
    now+BundleBlock.EXPIRY_MILLIS+1000).isEmpty(),"不重复标记");
   String js=BundleBlock.recordsToJson(list);
   List<BundleBlock.BundleRecord> back=BundleBlock.recordsFromJson(js);
   assertTrue(back.size()==2&&back.get(0).expiresAtMillis
    ==r1.expiresAtMillis,"注册表往返");
   boolean threw=false;
   try{BundleBlock.recordsFromJson("{bad");}
   catch(IllegalArgumentException e){
    threw=e.getMessage().contains("损坏");}
   assertTrue(threw,"注册表损坏抛错不静默空表");
  });
  test("固定提示词默认全文+改坏拒绝+恢复默认口径",()->{
   String t=BundleBlock.DEFAULT_PROMPT_TEMPLATE;
   assertTrue(t.contains("【资料包分析任务】")
    &&t.contains("{url}")&&t.contains("{sha256}")
    &&t.contains("{task_type}")&&t.contains("{package}")
    &&t.contains("只分析不执行")&&t.contains("不要用猜测补齐"),
    "§6模板全文要素");
   int threw=0;
   try{BundleBlock.validatePromptTemplate("只有任务没有链接");}
   catch(IllegalArgumentException e){
    if(e.getMessage().contains("拒绝保存"))threw++;}
   try{BundleBlock.validatePromptTemplate("  ");}
   catch(IllegalArgumentException e){threw++;}
   assertTrue(threw==2,"改坏模板拒绝");
   String main=src("app/src/com/lvmancang/apkaistudio/MainActivity.java");
   assertTrue(main.contains("bundle_prompt_template")
    &&main.contains("validatePromptTemplate"),"模板存本地设置+校验");
  });
  test("对话文本≤2000截断明示不静默",()->{
   StringBuilder big=new StringBuilder();
   for(int i=0;i<300;i++)big.append("候选域名行").append(i).append("\n");
   String prompt=BundleBlock.renderPrompt("",
    "https://hub.example.com/api/download?id=abc123",
    CaptureBlock.sha256Hex("x"),"抓包定位屏蔽","com.example.shop");
   String conv=BundleBlock.buildConversationText(prompt,big.toString());
   assertTrue(conv.length()<=2000,"≤2000 实得"+conv.length());
   assertTrue(conv.contains("摘要已截断")
    &&conv.contains("capture_summary.md"),"截断明示完整版位置");
  });
  test("上传URL/响应解析/无硬编码域名/令牌不进链接",()->{
   String url=BundleBlock.hubUploadUrl("hub.example.com","bundle-1.zip",
    "[bundle] com.example.shop 抓包定位屏蔽","apk-ai-studio","",
    "tag=bundle-v1 targetPackage=com.example.shop");
   assertTrue(url.startsWith("https://hub.example.com/api/upload?")
    &&!url.contains("token"),"上传URL无令牌 "+url);
   boolean threw=false;
   try{BundleBlock.parseUploadResponse("{\"size\":1}");}
   catch(IllegalArgumentException e){
    threw=e.getMessage().contains("不生成链接");}
   assertTrue(threw,"响应缺id不假成功");
   String all=src("app/src/com/lvmancang/apkaistudio/BundleBlock.java")
    +src("app/src/com/lvmancang/apkaistudio/MainActivity.java")
    +src("app/web/chat.js")+src("app/web/index.tpl.html");
   assertTrue(!all.contains("nian"+"66"),"无硬编码服务器域名");
   assertTrue(all.contains("X-Capture-Token")
    ||all.contains("captureTokenHeaders"),"令牌走header");
  });
  test("本地优先UI+桥接线+失败降级明示",()->{
   String tpl=src("app/web/index.tpl.html");
   String chat=src("app/web/chat.js");
   String main=src("app/src/com/lvmancang/apkaistudio/MainActivity.java");
   assertTrue(tpl.contains("资料包临时下载分析（可选增强，本地优先）")
    &&tpl.contains("默认走本地")&&tpl.contains("24 小时过期")
    &&tpl.contains("回下载核"),"UI本地优先/过期/回核");
   assertTrue(chat.contains("captureBundleCreateUi")
    &&chat.contains("captureBundleListUi")
    &&chat.contains("captureBundleMarkDeletedUi"),"前端三入口");
   assertTrue(main.contains("\"captureBundleCreate\".equals(m)")
    &&main.contains("已重传一次")&&main.contains("不发坏链接")
    &&main.contains("降级")&&main.contains("bundles.json")
    &&main.contains("markExpired"),"桥dispatch+重传+降级+注册表");
   assertTrue(chat.contains("captureBundleListUi();captureBundleTemplateLoad()")
    ||chat.contains("captureBundleListUi()"),"打开抓包页标记过期");
  });
  test("版本全处一致v10.0.0/code186/cap-48",()->{
   assertTrue(src("build.sh").contains(":-10.0.0}")
    &&src("build.sh").contains(":-186}"),"build.sh版本");
   String core=src("app/web/core.js");
   assertTrue(core.contains("APP_VERSION='10.0.0'")
    &&core.contains("CAPABILITY_VERSION='cap-48'"),"core版本/cap");
   String main=src("app/src/com/lvmancang/apkaistudio/MainActivity.java");
   assertTrue(main.contains("闪退记录 v10.0.0")
    &&!main.contains("闪退记录 v5.3.2"),"MainActivity版本串");
  });
  test("大包上限20MB常量+验包超限拒绝",()->{
   assertTrue(BundleBlock.MAX_BUNDLE_BYTES==20*1024*1024,"20MB上限");
   StringBuilder big=new StringBuilder();
   java.util.Random rnd=new java.util.Random(42);
   for(int i=0;i<21*1024*1024;i++)big.append((char)('a'+rnd.nextInt(26)));
   BundleBlock.BundleResult b=BundleBlock.buildBundle(per,ref(per),json,
    "抓包定位屏蔽","","",true,now);
   Map<String,String> files=unzip(b.zipBytes);
   byte[] huge=zipOf(new String[]{"manifest.json","capture.json"},
    new String[]{files.get("manifest.json"),big.toString()});
   boolean threw=false;
   try{BundleBlock.verifyBundle(huge,CaptureBlock.sha256HexBytes(huge));}
   catch(IllegalArgumentException e){
    threw=e.getMessage().contains("过大");}
   assertTrue(threw,"包内文件超限拒绝");
  });
  test("notes为空不进包+任务类型slug",()->{
   BundleBlock.BundleResult b=BundleBlock.buildBundle(per,ref(per),json,
    "APK结构分析","","",true,now);
   assertTrue(!unzip(b.zipBytes).containsKey("notes.md"),"无notes不进包");
   assertTrue(b.fileName.startsWith("bundle-apk-"),"slug "+b.fileName);
   assertTrue("ad".equals(BundleBlock.taskSlug("广告判定"))
    &&"task".equals(BundleBlock.taskSlug("其他")),"slug映射");
  });
  test("公开打码函数单测",()->{
   String s=BundleBlock.scrubPublicText(
    "token=abc123 Cookie: session=xyz mail a@b.com tel 13912345678 Bearer abcdefgh123");
   assertTrue(!s.contains("abc123")&&!s.contains("session=xyz")
    &&!s.contains("a@b.com")&&!s.contains("13912345678")
    &&!s.contains("abcdefgh123"),"打码全覆盖: "+s);
  });

  test("合并:公开私人域名/IP打码候选域名保留+JSONtoken/JWT/Cookie整行",()->{
   java.util.List<String> priv=java.util.Arrays.asList("hub.private-example.com");
   String s=BundleBlock.scrubPublicText(
    "{\"token\": \"jsonsecret\",\"x-sign\":\"signsecret\"} "
    +"Cookie: a=1; b=2\nkey sk-abcdefgh1234 jwt eyJabcdefgh.ijkl.mnop "
    +"hub https://sub.hub.private-example.com:8767/x lan 192.168.1.9:8080 "
    +"nas.local ads.example.com api.example.com",priv);
   assertTrue(!s.contains("jsonsecret")&&!s.contains("signsecret")
    &&!s.contains("b=2")&&!s.contains("sk-abcdefgh")
    &&!s.contains("eyJabcdefgh")&&!s.contains("private-example")
    &&!s.contains("192.168")&&!s.contains("nas.local"),"打码: "+s);
   assertTrue(s.contains("ads.example.com")&&s.contains("api.example.com"),
    "候选公开域名保留");
   BundleBlock.BundleResult bu=BundleBlock.buildBundle(pub,ref(pub),json,
    "抓包定位屏蔽","服务器 hub.private-example.com 内网 10.0.0.5",
    "备注 nas.home",false,now,priv);
   String all=unzip(bu.zipBytes).toString();
   assertTrue(!all.contains("private-example")&&!all.contains("10.0.0.5")
    &&!all.contains("nas.home")&&all.contains("ads.example.com"),
    "公开包私人域名打码候选保留");
  });
  test("合并:验包fail-closed+必需文件+模板安全句+提示词超限明示",()->{
   BundleBlock.BundleResult b=BundleBlock.buildBundle(per,ref(per),json,
    "抓包定位屏蔽","","",true,now);
   int threw=0;
   try{BundleBlock.verifyBundle(b.zipBytes,"");}
   catch(IllegalArgumentException e){if(e.getMessage().contains("fail-closed"))threw++;}
   Map<String,String> files=unzip(b.zipBytes);
   byte[] missing=zipOf(new String[]{"manifest.json","task.md"},
    new String[]{files.get("manifest.json"),files.get("task.md")});
   try{BundleBlock.verifyBundle(missing,CaptureBlock.sha256HexBytes(missing));}
   catch(IllegalArgumentException e){if(e.getMessage().contains("必需文件"))threw++;}
   try{BundleBlock.validatePromptTemplate("{url} {sha256} manifest.json 不要编造");}
   catch(IllegalArgumentException e){if(e.getMessage().contains("只分析不执行"))threw++;}
   StringBuilder longPrompt=new StringBuilder();
   for(int i=0;i<2100;i++)longPrompt.append('x');
   try{BundleBlock.buildConversationText(longPrompt.toString(),"摘要");}
   catch(IllegalArgumentException e){if(e.getMessage().contains("不静默截断"))threw++;}
   boolean parseThrew=false;
   try{BundleBlock.parseUploadResponse("{\"id\":\"x\",\"size\":1}");}
   catch(IllegalArgumentException e){parseThrew=e.getMessage().contains("缺 sha256");}
   assertTrue(threw==4&&parseThrew,"fail-closed threw="+threw);
  });
  test("合并:注册表旧格式迁移+url快照+未知状态过期标记",()->{
   String legacy="{\"bundles\":[{\"itemId\":\"old1\",\"url\":\"https://h.example.com/api/download?id=old1\","
    +"\"taskType\":\"抓包定位屏蔽\",\"createdAtMs\":"+now
    +",\"expiresAtMs\":"+(now+1000)+",\"cleanupMarked\":true}]}";
   List<BundleBlock.BundleRecord> back=BundleBlock.recordsFromJson(legacy);
   assertTrue(back.size()==1&&back.get(0).url.contains("old1")
    &&"expired-pending-manual-delete".equals(back.get(0).status),
    "旧格式迁移");
   BundleBlock.BundleRecord r=new BundleBlock.BundleRecord();
   r.itemId="u1";r.url="https://h.example.com/x";r.status="weird";
   r.expiresAtMillis=now;
   List<BundleBlock.BundleRecord> list=new ArrayList<BundleBlock.BundleRecord>();
   list.add(r);
   assertTrue(BundleBlock.markExpired(list,now).size()==1
    &&"expired-pending-manual-delete".equals(r.status),"未知状态标记");
   String js=BundleBlock.recordsToJson(list);
   assertTrue(js.contains("https://h.example.com/x"),"url落盘");
   boolean threw=false;
   try{BundleBlock.recordsFromJson("{\"other\":[]}");}
   catch(IllegalArgumentException e){threw=e.getMessage().contains("缺 records");}
   assertTrue(threw,"缺records抛错不假空表");
  });
  test("合并:一键发对话入口+文件名毫秒防同秒覆盖",()->{
   String chat=src("app/web/chat.js");
   String tpl=src("app/web/index.tpl.html");
   assertTrue(chat.contains("captureBundleCreate:1")&&chat.contains("encodeURIComponent(rec.itemId)")&&chat.contains("sendChat(t))")&&src("app/src/com/lvmancang/apkaistudio/MainActivity.java").contains("\"bundles.json\"")&&chat.contains("captureBundleSendUi")
    &&tpl.contains("一键发给 AI 分析"),"一键发对话");
   BundleBlock.BundleResult b=BundleBlock.buildBundle(per,ref(per),json,
    "抓包定位屏蔽","","",true,now);
   assertTrue(b.fileName.contains("-"+now+".zip")
    &&b.hubName.contains("-"+now+".zip"),"毫秒文件名 "+b.fileName);
  });

  System.out.println("[v533] PASS="+pass+" FAIL="+fail);
  if(fail>0)System.exit(1);
 }
}

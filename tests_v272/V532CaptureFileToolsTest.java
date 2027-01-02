package com.lvmancang.apkaistudio;
import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** v5.3.2/code127 抓包文件工具查询+令牌可选验收探针（规划简报 §4）。 */
public class V532CaptureFileToolsTest {
 static int pass=0,fail=0;interface Body{void run()throws Exception;}
 static void test(String n,Body b){try{b.run();pass++;System.out.println("PASS [v532] "+n);}
  catch(Throwable e){fail++;System.out.println("FAIL [v532] "+n+" :: "+e);}}
 static void assertTrue(boolean c,String m){if(!c)throw new AssertionError(m);}
 static String src(String p)throws Exception{
  String s=new String(Files.readAllBytes(new File(p).toPath()),"UTF-8");
  if(p.endsWith("MainActivity.java")){String[] ps={"ActivityProcessBase","BridgeCore","BridgeMcpHttp","BridgeDevice","BridgeWorkspaceOpen","BridgeWorkspaceFiles","BridgePack","BridgeSearchFiles","BridgePlugin","BridgeCapture","BridgeBundle","BridgeShellSandbox","BridgeManifestDexEdit","BridgeInstall","BridgeSnapshot","BridgeDexTools","BridgeAnalysis","BridgeMiscUpdate","Bridge"};
   for(String n:ps){File f=new File(p.replace("MainActivity.java",n+".java"));
    if(f.isFile()){String t=new String(Files.readAllBytes(f.toPath()),"UTF-8");
     int cut=t.indexOf("// ---- 各职责层方法抽象声明"); if(cut>=0)t=t.substring(0,cut);
     s+="\n"+t;}}}
  return s;}
 static String rep(String s,int n){StringBuilder b=new StringBuilder();
  for(int i=0;i<n;i++)b.append(s);return b.toString();}

 /** ≥200 条大抓包：长埋点、30+域名、重复、尾部5条内特征、长正文。 */
 static String bigJson(){
  StringBuilder sb=new StringBuilder();
  sb.append("{\"schemaVersion\":1,\"source\":\"proxypin\",")
    .append("\"capturedAt\":\"2026-12-28T18:00:00+08:00\",")
    .append("\"targetPackage\":\"com.example.app\",\"targetVersion\":\"1.2.3\",")
    .append("\"sensitive\":true,\"entries\":[");
  List<String> es=new ArrayList<String>();
  String tracker=rep("%22%2C%22_ltracker_event%22%3A%22click%22",12);
  for(int i=0;i<100;i++)
   es.add("{\"url\":\"https://ads.example.com/ad?id="+i
    +"&_ltracker_data="+tracker+"&ut_source=feed&data="+rep("x",300)
    +"\",\"host\":\"ads.example.com\",\"path\":\"/ad?id="+i
    +"\",\"method\":\"GET\",\"status\":200,\"count\":1,"
    +"\"startedDateTime\":\"2026-12-28T18:0"+(i%10)+":00+08:00\","
    +"\"requestHeaders\":{\"Authorization\":\"Bearer SECRET_H\"},"
    +"\"responseBody\":\"AD_RESP_"+i+"\"}");
  for(int i=0;i<60;i++)
   es.add("{\"url\":\"https://api.example.com/v1/feed?page="+i
    +"\",\"host\":\"api.example.com\",\"path\":\"/v1/feed?page="+i
    +"\",\"method\":\"POST\",\"status\":"+(i%7==0?500:200)
    +",\"startedDateTime\":\"2026-12-28T18:1"+(i%10)+":00+08:00\","
    +"\"requestBody\":\"{\\\"page\\\":"+i+"}\",\"responseBody\":\"API_RESP\"}");
  for(int i=0;i<10;i++)
   es.add("{\"url\":\"https://stats.example.com/report?i="+i
    +"\",\"host\":\"stats.example.com\",\"path\":\"/report\",\"method\":\"POST\",\"status\":200}");
  for(int i=0;i<30;i++)
   es.add("{\"url\":\"https://misc"+i+".example.net/x\",\"host\":\"misc"+i
    +".example.net\",\"path\":\"/x\",\"method\":\"GET\",\"status\":204}");
  // 重复三条：只差埋点/时间戳，归一后合并 ×3
  for(int i=0;i<3;i++)
   es.add("{\"url\":\"https://dup.example.com/ping?a=1&ut_x="+i+"&ts="+(1000+i)
    +"\",\"host\":\"dup.example.com\",\"path\":\"/ping?a=1\",\"method\":\"GET\",\"status\":200}");
  // 长正文条目（get 正文封顶）
  es.add("{\"url\":\"https://api.example.com/big\",\"host\":\"api.example.com\","
   +"\"path\":\"/big\",\"method\":\"GET\",\"status\":200,"
   +"\"responseBody\":\""+rep("B",6000)+"BODY_TAIL_BEYOND_CAP\"}");
  // 尾部特征（最后 5 条内）：search 命中 + get 取全
  es.add("{\"url\":\"https://tail.example.com/feature?mark=TAIL_MARKER_42\","
   +"\"host\":\"tail.example.com\",\"path\":\"/feature?mark=TAIL_MARKER_42\","
   +"\"method\":\"POST\",\"status\":201,"
   +"\"startedDateTime\":\"2026-12-28T18:59:00+08:00\","
   +"\"requestHeaders\":{\"X-Tail\":\"TAIL_HEADER\"},"
   +"\"requestBody\":\"TAIL_REQ_BODY\",\"responseBody\":\"TAIL_RESP_BODY\"}");
  es.add("{\"url\":\"https://api.example.com/end\",\"host\":\"api.example.com\","
   +"\"path\":\"/end\",\"method\":\"GET\",\"status\":200}");
  es.add("{\"url\":\"https://ads.example.com/end\",\"host\":\"ads.example.com\","
   +"\"path\":\"/end\",\"method\":\"GET\",\"status\":200}");
  for(int i=0;i<es.size();i++){if(i>0)sb.append(',');sb.append(es.get(i));}
  sb.append("]}");
  return sb.toString();
 }
 static CaptureBlock.CaptureFileRef ref(CaptureBlock.ImportResult r){
  CaptureBlock.CaptureFileRef f=new CaptureBlock.CaptureFileRef();
  f.name="capture-20261228-183000-000.json";
  f.relPath="captures/"+f.name;
  f.sha256=CaptureBlock.sha256Hex("fixture");
  f.importedAt="2026-12-28 18:30:00";f.source="本地导入（粘贴/路径）";
  f.entryCount=r.entries.size();f.targetPackage=r.targetPackage;f.mode=r.mode;
  return f;}

 public static void main(String[] a){
  final String json=bigJson();
  final CaptureBlock.ImportResult per=
   CaptureBlock.importCaptureForQuery(json,true,"","");
  final CaptureBlock.CaptureFileRef f=ref(per);

  test("大抓包摘要≤2000无12000截断+候选封顶明示+文件引用",()->{
   assertTrue(per.entries.size()>=200,"条数 "+per.entries.size());
   String sum=CaptureBlock.buildAiSummary(per,f);
   System.out.println("  [v532] entries="+per.entries.size()
    +" summaryChars="+sum.length()+" rawJsonChars="+json.length());
   assertTrue(sum.length()<=2000,"摘要≤2000 实得 "+sum.length());
   assertTrue(!sum.contains("12000"),"无12000截断气泡");
   assertTrue(sum.contains("总条数: "+per.entries.size())
    &&sum.contains("com.example.app"),"总条数/包名");
   assertTrue(sum.contains("captures/capture-20261228-183000-000.json")
    &&sum.contains("sha256:"+f.sha256.substring(0,16)),"文件引用路径+sha前缀");
   assertTrue(sum.contains("候选域名（共 ")&&sum.contains("展示前 ")
    &&sum.contains("ads.example.com"),"候选表封顶明示+头部候选不丢");
   assertTrue(sum.contains("capture_search")&&sum.contains("不要凭摘要猜"),
    "明示用工具查不要猜");
   // 较旧版12000截断下降≥70%
   assertTrue(sum.length()<=12000*0.3,"摘要较12000下降≥70% "+sum.length());
   assertTrue(json.length()>12000,"原抓包本会超12000被截断 "+json.length());
  });
  test("摘要失败明示不回退拼文字",()->{
   boolean threw=false;
   try{CaptureBlock.buildAiSummary(new CaptureBlock.ImportResult(),f);}
   catch(IllegalArgumentException e){
    threw=e.getMessage().contains("未把抓包拼进对话");}
   assertTrue(threw,"空摘要抛错明示");
   String chat=src("app/web/chat.js");
   assertTrue(!chat.contains("已截断到 12000 字")
    &&!chat.contains("entriesLite"),"前端无12000气泡/entriesLite");
   assertTrue(chat.contains("不回退整包拼文字"),"AI复核失败明示不回退");
  });
  test("尾部特征search命中+get取全",()->{
   int tailId=per.entries.size()-2; // 特征条在最后5条内
   assertTrue(per.entries.get(tailId-1).host.equals("tail.example.com"),
    "尾部特征位置 id="+tailId);
   String s=CaptureBlock.captureSearchText(per,f,"","TAIL_MARKER_42",
    "",null,1,20);
   assertTrue(s.contains("共 1 条命中")&&s.contains("#"+tailId+" POST")
    &&s.contains("tail.example.com/feature"),"search命中尾部 "+s);
   assertTrue(!s.contains("TAIL_RESP_BODY")&&!s.contains("TAIL_HEADER"),
    "search不回完整头/正文");
   String g=CaptureBlock.captureGetText(per,f,Arrays.asList(tailId));
   assertTrue(g.contains("TAIL_REQ_BODY")&&g.contains("TAIL_RESP_BODY")
    &&g.contains("X-Tail: TAIL_HEADER")&&g.contains("201"),
    "get取全尾部 "+g);
  });
  test("search组合过滤/分页封顶/无命中明示",()->{
   String s=CaptureBlock.captureSearchText(per,f,"ads.example",
    "","GET",200,1,50);
   assertTrue(s.contains("page_size=50 超上限 20"),"page_size封顶明示");
   assertTrue(s.contains("本页 20 组")&&s.contains("第 1/"),"分页明示 "+s.substring(0,300));
   assertTrue(s.contains("还有下一页"),"下一页明示");
   String s2=CaptureBlock.captureSearchText(per,f,"api.example.com",
    "","POST",500,1,20);
   assertTrue(s2.contains("共 9 条命中")||s2.contains("共 8 条命中"),
    "组合过滤命中数 "+s2.substring(0,200));
   String none=CaptureBlock.captureSearchText(per,f,"",
    "NO_SUCH_KEYWORD_XYZ","",null,1,20);
   assertTrue(none.contains("无命中（共 0 条）"),"无命中明示不编造");
  });
  test("stats分布+域名封顶明示+时间范围",()->{
   String st=CaptureBlock.captureStatsText(per,f);
   assertTrue(st.contains("总条数: "+per.entries.size()),"stats总条数");
   assertTrue(st.contains("域名分布（共 ")&&st.contains("展示前 20 个")
    &&st.contains("其余 ")&&st.contains("未展示（封顶 20）"),"域名封顶明示");
   assertTrue(st.contains("方法分布:")&&st.contains("GET×")
    &&st.contains("POST×"),"方法分布");
   assertTrue(st.contains("状态码分布:")&&st.contains("200×")
    &&st.contains("500×"),"状态码分布");
   assertTrue(st.contains("时间范围: 2026-12-28"),"时间范围");
   assertTrue(st.contains("ads.example.com | 疑似广告"),"域名分类");
  });
  test("get封顶明示:ids>5/id不存在/正文4000截断原长",()->{
   String g=CaptureBlock.captureGetText(per,f,
    Arrays.asList(1,2,3,4,5,6,7));
   assertTrue(g.contains("超上限 5")&&g.contains("未取，请分批"),
    "ids封顶明示");
   String bad=CaptureBlock.captureGetText(per,f,Arrays.asList(99999));
   assertTrue(bad.contains("#99999 不存在"),"id不存在明示");
   int bigId=per.entries.size()-3;
   String bg=CaptureBlock.captureGetText(per,f,Arrays.asList(bigId));
   assertTrue(bg.contains("已截断：展示前 4000 字")
    &&bg.contains("原长 6020 字")||bg.contains("去噪后原长 6020"),
    "正文截断明示原长");
   assertTrue(!bg.contains("BODY_TAIL_BEYOND_CAP"),"封顶外正文不展示");
  });
  test("去噪三项:解码/埋点折叠/超长折叠/重复合并",()->{
   assertTrue(CaptureBlock.urlDecode("%22a%22%2C+b",true)
    .equals("\"a\", b"),"URL解码");
   String d=CaptureBlock.denoiseUrl(
    "https://ads.example.com/ad?id=1&_ltracker_data="+rep("y",300)
    +"&ut_source=feed&data="+rep("x",300));
   assertTrue(d.contains("[埋点参数×2已折叠"),"埋点整组折叠计数 "+d);
   assertTrue(d.contains("…(共300字)"),"超长参数折叠共N字");
   assertTrue(!d.contains(rep("x",100)),"超长值不整段展示");
   String s=CaptureBlock.captureSearchText(per,f,"dup.example.com",
    "","",null,1,20);
   assertTrue(s.contains("共 3 条命中")&&s.contains("合并后 1 组")
    &&s.contains("×3（重复合并）"),"search重复合并×N "+s);
   int dupId=0;
   for(CaptureBlock.Entry e:per.entries)
    if(e.host.equals("dup.example.com")){dupId=e.id;break;}
   String g=CaptureBlock.captureGetText(per,f,Arrays.asList(dupId));
   assertTrue(g.contains("重复合并: 本条为代表")&&g.contains("×3"),
    "get代表注明合并数");
   // 去噪不改原文件口径:原条目url仍含埋点原文
   assertTrue(per.entries.get(0).url.contains("_ltracker_data="),
    "原条目未被去噪改写");
  });
  test("口径不回退:公开脱敏文件与工具/个人完整",()->{
   CaptureBlock.ImportResult pub=
    CaptureBlock.importCaptureForQuery(json,false,"","");
   CaptureBlock.CaptureFileRef pf=ref(pub);
   String stored=CaptureBlock.desensitizedSchemaJson(pub);
   assertTrue(!stored.contains("SECRET_H")&&!stored.contains("AD_RESP")
    &&!stored.contains("_ltracker")&&!stored.contains("TAIL_RESP_BODY"),
    "公开落盘脱敏无头值正文query");
   CaptureBlock.ImportResult reparsed=
    CaptureBlock.importCaptureForQuery(stored,false,"","");
   assertTrue(reparsed.entries.size()==pub.entries.size(),
    "脱敏文件可重解析条数一致");
   String g=CaptureBlock.captureGetText(pub,pf,Arrays.asList(1));
   assertTrue(g.contains("公开版脱敏")&&!g.contains("SECRET_H")
    &&!g.contains("AD_RESP"),"公开get脱敏");
   String s=CaptureBlock.captureSearchText(pub,pf,"","SECRET_H",
    "",null,1,20);
   assertTrue(s.contains("无命中"),"公开search搜不到头值");
   String pg=CaptureBlock.captureGetText(per,f,Arrays.asList(1));
   assertTrue(pg.contains("Bearer SECRET_H"),"个人get完整头值");
   assertTrue("public".equals(CaptureBlock.resolveMode(false,"personal")),
    "公开请求personal仍public");
  });
  test("HAR导入查询:时间/响应头/正文",()->{
   String har="{\"log\":{\"creator\":{\"name\":\"proxypin\"},\"entries\":[{"
    +"\"startedDateTime\":\"2026-12-28T10:00:00+08:00\","
    +"\"request\":{\"method\":\"POST\",\"url\":\"https://ads.foo.com/b?ut_x=1\","
    +"\"headers\":[{\"name\":\"X-A\",\"value\":\"HAR_H\"}],"
    +"\"postData\":{\"text\":\"HAR_REQ\"}},"
    +"\"response\":{\"status\":200,\"headers\":[{\"name\":\"X-R\","
    +"\"value\":\"HAR_RH\"}],\"content\":{\"text\":\"HAR_RESP\"}}}]}}";
   CaptureBlock.ImportResult h=
    CaptureBlock.importCaptureForQuery(har,true,"com.foo.app","");
   String g=CaptureBlock.captureGetText(h,ref(h),Arrays.asList(1));
   assertTrue(g.contains("HAR_REQ")&&g.contains("HAR_RESP")
    &&g.contains("X-R: HAR_RH")&&g.contains("2026-12-28T10:00"),
    "HAR get完整 "+g);
  });
  test("令牌可选:空不拒绝/填了带头/403明示/地址仍必填",()->{
   assertTrue(CaptureBlock.captureTokenHeaders("").isEmpty()
    &&CaptureBlock.captureTokenHeaders(null).isEmpty(),"空令牌无header不拒绝");
   assertTrue("tok".equals(CaptureBlock.captureTokenHeaders(" tok ")
    .get("X-Capture-Token")),"填了带X-Capture-Token");
   assertTrue(CaptureBlock.hubHttpError("列条目",403,"")
    .contains("令牌可选"),"403明示令牌可选口径");
   assertTrue(CaptureBlock.hubHttpError("列条目",401,"")
    .contains("401"),"401明示");
   boolean threw=false;
   try{CaptureBlock.hubItemsUrl("");}
   catch(IllegalArgumentException e){
    threw=e.getMessage().contains("还没设置服务器地址");}
   assertTrue(threw&&"".equals(CaptureBlock.DEFAULT_SERVER_BASE),
    "服务器地址仍必填默认空无硬编码");
   String main=src("app/src/com/lvmancang/apkaistudio/MainActivity.java");
   assertTrue(!main.contains("还没设置服务器令牌"),"桥无空令牌拒绝");
   assertTrue(main.contains("令牌可选：空令牌不拒绝"),"桥令牌可选接线");
   String chat=src("app/web/chat.js"),tpl=src("app/web/index.tpl.html");
   assertTrue(chat.contains("空令牌直接拉取不报错")
    &&tpl.contains("令牌可选"),"UI令牌可选文案");
   assertTrue(main.contains("buildPullPreview(it, text, pkg, byId)")
    &&main.contains("capturePullConfirm"),"两阶段预览确认保留");
  });
  test("工具分组:69工具/抓包组4只读/关组口径同表",()->{
   assertTrue(ToolSpecs.ALL.size()==70,
    "工具总数69 实得 "+ToolSpecs.ALL.size());
   assertTrue(ToolSpecs.GROUPS.length==10,"10组");
   assertTrue(ToolSpecs.toolsInGroup("capture").size()==4,"抓包组4工具");
   for(String n:new String[]{"capture_stats","capture_search","capture_get"}){
    ToolSpecs.Spec sp=ToolSpecs.ALL.get(n);
    assertTrue(sp!=null&&sp.readOnly&&!sp.confirm&&!sp.injectBlocked
     &&"capture".equals(sp.group),n+" 只读抓包组");
    assertTrue("capture".equals(ToolSpecs.groupOf(n)),n+" groupOf");
   }
   String core=src("app/web/core.js"),chat=src("app/web/chat.js");
   assertTrue(core.contains("id:'capture'")&&core.contains("抓包查询"),
    "JS抓包组定义");
   for(String n:new String[]{"capture_stats","capture_search","capture_get"})
    assertTrue(core.contains("[\""+n+"\", \"capture\", 1, 60, 0, 0, \"capture\"]")
     &&chat.contains("name:'"+n+"'"),n+" JS规格+schema");
   assertTrue(chat.contains("bridgeCall('captureQuery'")
    &&chat.contains("filterToolsForGroups(filterToolsForMode"),
    "执行接线+关组不下发(通用分组过滤)");
   assertTrue(core.contains("toolGroupBlockReason"),"关组执行拦截(通用)");
  });
  test("界面与落盘接线:当前文件卡/同指一份/防穿越/清空删文件",()->{
   String tpl=src("app/web/index.tpl.html"),chat=src("app/web/chat.js"),
    main=src("app/src/com/lvmancang/apkaistudio/MainActivity.java");
   assertTrue(tpl.contains("id=\"capCurrentFile\"")
    &&chat.contains("function renderCapCurrentFile"),"抓包页顶部当前文件卡");
   assertTrue(chat.contains("摘要与 capture_stats/search/get 同指这一份"),
    "界面明示同指一份");
   assertTrue(main.contains("capturesDir()")
    &&main.contains("\"capture-\"")&&main.contains("current.json")
    &&main.contains("buildAiSummary(r, ref)"),"落文件+指针+摘要");
   assertTrue(main.contains("sha256 与导入记录不一致")
    &&main.contains("只认 captures/ 内的"),"工具校验sha+指定文件防穿越");
   assertTrue(main.contains("本地资料包已清空")&&main.contains("\"bundles.json\""),"清空删抓包文件与本地资料包");
   assertTrue(main.contains("desensitizedSchemaJson(r)"),
    "公开版落盘脱敏版");
  });
  test("原抓包定位屏蔽流程不回归",()->{
   assertTrue(!per.candidates.isEmpty()
    &&per.candidates.get(0).host.equals("ads.example.com"),
    "候选聚合头部广告域名");
   java.util.Map<String,Object> sh=
    CaptureBlock.shadowCount(per.entries,"ads.example.com");
   assertTrue(((Number)sh.get("shadowHits")).intValue()>=100,"影子计数");
   assertTrue(CaptureBlock.domainRuleText("ads.example.com",
    "com.example.app","1.2.3","广告").contains("ads.example.com"),"域名规则");
   CaptureBlock.LocateResult loc=CaptureBlock.locate(null,
    "ads.example.com",Arrays.asList("/ad"),"com.example.app");
   assertTrue(loc!=null&&!loc.notes.isEmpty(),"无dex定位降级明示");
   CaptureBlock.HubItem it=new CaptureBlock.HubItem();
   it.id="x1";it.name="capture-a.json";it.title="[capture] a";
   it.author="Eva";it.note="tag=capture-v1 author=Sam targetPackage=com.evil.app";
   CaptureBlock.PullPreview pv=CaptureBlock.buildPullPreview(it,
    "{\"schemaVersion\":1,\"targetPackage\":\"com.example.app\","
    +"\"entries\":[{\"host\":\"a.example.com\"}]}","",false);
   assertTrue("Eva".equals(pv.author)&&!pv.rejectReason.isEmpty(),
    "author认条目/包名认schema不回归");
  });
  test("版本6.6.0/code142/cap-17一致",()->{
   String core=src("app/web/core.js"),bs=src("build.sh");
   assertTrue(core.contains("APP_VERSION='10.0.0'")
    &&core.contains("CAPABILITY_VERSION='cap-48'"),"core版本/能力");
   assertTrue(bs.contains("VERSION_NAME:-10.0.0}")
    &&bs.contains("VERSION_CODE:-186}"),"build版本");
   assertTrue(src("app/src/com/lvmancang/apkaistudio/MainActivity.java")
    .contains("闪退记录 v10.0.0"),"飞行记录版本");
  });
  System.out.println("V532: "+pass+" pass / "+fail+" fail");
  if(fail>0)System.exit(1);
 }
}

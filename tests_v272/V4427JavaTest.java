package com.lvmancang.apkaistudio;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
public class V4427JavaTest{
 static int pass=0,fail=0;interface Body{void run()throws Exception;}
 static void test(String n,Body b){try{b.run();pass++;System.out.println("PASS [v4427] "+n);}catch(Throwable e){fail++;System.out.println("FAIL [v4427] "+n+" :: "+e);}}
 static void assertTrue(boolean c,String m){if(!c)throw new AssertionError(m);}
 static String src(String p)throws Exception{
  String s=new String(Files.readAllBytes(new File(p).toPath()),"UTF-8");
  if(p.endsWith("MainActivity.java")){String[] ps={"ActivityProcessBase","BridgeCore","BridgeMcpHttp","BridgeDevice","BridgeWorkspaceOpen","BridgeWorkspaceFiles","BridgePack","BridgeSearchFiles","BridgePlugin","BridgeCapture","BridgeBundle","BridgeShellSandbox","BridgeManifestDexEdit","BridgeInstall","BridgeSnapshot","BridgeDexTools","BridgeAnalysis","BridgeMiscUpdate","Bridge"};
   for(String n:ps){File f=new File(p.replace("MainActivity.java",n+".java"));
    if(f.isFile()){String t=new String(Files.readAllBytes(f.toPath()),"UTF-8");
     int cut=t.indexOf("// ---- 各职责层方法抽象声明"); if(cut>=0)t=t.substring(0,cut);
     s+="\n"+t;}}}
  return s;}
 // 合成 dex：一方法内 1200 const-string 同串 + 700 invoke log(String)
 // + 300 invoke log(int) + 600 sget 同字段，验 xref 存储封顶计数
 static byte[] hotDex()throws Exception{
  DexIndexTest.DexBuilder b=new DexIndexTest.DexBuilder();
  String MAIN="Lcom/example/Main;",UTIL="Lcom/example/Util;",
   OBJ="Ljava/lang/Object;",STR="Ljava/lang/String;";
  b.addString("hot-string");
  b.addField(MAIN,"I","count");
  b.addMethod(OBJ,"<init>","()V");
  b.addMethod(MAIN,"<init>","()V");
  b.addMethod(MAIN,"run","()V");
  b.addMethod(UTIL,"log","("+STR+")V");
  b.addMethod(UTIL,"log","(I)V");
  DexIndexTest.ClassDef main=DexIndexTest.classDef(MAIN,OBJ,0x1);
  main.fields.add(new DexIndexTest.Member(MAIN+"->count:I",0x9,null));
  main.methods.add(new DexIndexTest.Member(MAIN+"-><init>()V",0x10001,
   DexIndexTest.ctorGen(OBJ+"-><init>()V")));
  main.methods.add(new DexIndexTest.Member(MAIN+"->run()V",0x1,
   new DexIndexTest.CodeGen(){public DexIndexTest.Code gen(DexIndexTest.Idx idx){
    List<int[]> parts=new ArrayList<int[]>();
    for(int i=0;i<1200;i++)parts.add(DexIndexTest.ins21c(0x1a,0,idx.string("hot-string")));
    for(int i=0;i<700;i++)parts.add(DexIndexTest.invoke(0x71,idx.method(UTIL+"->log("+STR+")V"),0));
    for(int i=0;i<300;i++)parts.add(DexIndexTest.invoke(0x71,idx.method(UTIL+"->log(I)V"),0));
    for(int i=0;i<600;i++)parts.add(DexIndexTest.ins21c(0x60,0,idx.field(MAIN+"->count:I")));
    parts.add(new int[]{0x0e});
    return new DexIndexTest.Code(2,1,1,DexIndexTest.cat(parts.toArray(new int[0][])));
   }}));
  b.addClass(main);
  return b.build();
 }
 public static void main(String[] a){
  test("xref存储封顶按需重扫真取回/真实总数/聚合计数/stats不回归",()->{
   DexIndex idx=new DexIndex(hotDex());
   DexIndex.XrefResult str=idx.xrefString("hot-string",1000);
   assertTrue(str.totalCodeRefs==1200&&str.codeRefs.size()==1000&&str.truncated&&str.rescanned&&!str.storeTruncated,
    "string封顶 total="+str.totalCodeRefs+" shown="+str.codeRefs.size());
   DexIndex.XrefResult m=idx.xrefMethod("Lcom/example/Util;->log(Ljava/lang/String;)V",1000);
   assertTrue(m.totalCodeRefs==700&&m.codeRefs.size()==700&&!m.truncated&&m.rescanned,
    "method封顶 total="+m.totalCodeRefs+" shown="+m.codeRefs.size());
   DexIndex.XrefResult agg=idx.xrefMethod("log",1000);
   assertTrue(agg.totalCodeRefs==1000&&agg.codeRefs.size()==1000&&!agg.truncated,
    "method聚合 total="+agg.totalCodeRefs+" shown="+agg.codeRefs.size());
   DexIndex.XrefResult f=idx.xrefField("count",1000);
   assertTrue(f.totalCodeRefs==600&&f.codeRefs.size()==600&&!f.truncated&&f.rescanned,
    "field封顶 total="+f.totalCodeRefs+" shown="+f.codeRefs.size());
   DexIndex.XrefResult cls=idx.xrefClass("Lcom/example/Util;",1000);
   assertTrue(cls.totalCodeRefs==1000&&cls.codeRefs.size()==1000&&!cls.truncated&&cls.rescanned,
    "class via封顶 total="+cls.totalCodeRefs+" shown="+cls.codeRefs.size());
   DexIndex.XrefResult small=idx.xrefMethod("log",10);
   assertTrue(small.totalCodeRefs==1000&&small.codeRefs.size()==10&&small.truncated,
    "limit截断口径不变");
   assertTrue(idx.stats().codeReferencedStrings==1,
    "codeReferencedStrings="+idx.stats().codeReferencedStrings);
   assertTrue(idx.stats().codeRefs==2801,"codeRefs="+idx.stats().codeRefs);
   assertTrue(DexIndex.XREF_STORE_CAP==500,"封顶常量500");
  });
  test("统一搜索无整串拷贝包含/大小写",()->{
   assertTrue(UnifiedSearch.containsIgnoreCase("AbC dEf","c de"),"大小写包含");
   assertTrue(!UnifiedSearch.containsIgnoreCase("abc","abcd"),"超长不命中");
   assertTrue(UnifiedSearch.containsIgnoreCase("中文Needle","needle"),"中文+英文");
   for(String f:new String[]{"UnifiedSearch","Arsc","DexIndex","DexTools"}){
    String s=src("app/src/com/lvmancang/apkaistudio/"+f+".java");
    assertTrue(!s.contains(".toLowerCase(Locale.ROOT).contains("),
     f+" 不得整串toLowerCase拷贝搜索");
   }
  });
  test("arsc超堆上限跳过明示未搜,文件仍搜",()->{
   File ws=Files.createTempDirectory("v4427arsc").toFile();
   RandomAccessFile raf=new RandomAccessFile(new File(ws,"resources.arsc"),"rw");
   raf.setLength(33L*1024*1024);raf.close();
   Files.write(new File(ws,"a.txt").toPath(),
    "hello needle\n".getBytes(StandardCharsets.UTF_8));
   UnifiedSearch.Result r=UnifiedSearch.search(ws,"needle",300,null,null,null);
   assertTrue(r.totalByKind.containsKey("file"),"文件命中保留 total="+r.total);
   boolean noted=false;
   for(String e:r.errors)if(e.contains("未搜 arsc"))noted=true;
   assertTrue(noted,"arsc超限明示未搜 errors="+r.errors);
   assertTrue(UnifiedSearch.arscCapBytes()<=32L*1024*1024,"arsc上限<=32MB");
   String us=src("app/src/com/lvmancang/apkaistudio/UnifiedSearch.java");
   assertTrue(us.contains("catch (Throwable e)")
    &&us.contains("内存不足未搜 arsc"),"arsc catch Throwable含OOM转errors");
  });
  test("超长单行分段流式:行号/计数/跨块命中/NUL二进制口径",()->{
   File ws=Files.createTempDirectory("v4427long").toFile();
   StringBuilder sb=new StringBuilder();
   for(int i=0;i<200000;i++)sb.append('a');
   sb.append("NeedleXYZ tail\nsecond needle line\r\nthird\rneedle cr\n");
   Files.write(new File(ws,"app.js").toPath(),
    sb.toString().getBytes(StandardCharsets.UTF_8));
   UnifiedSearch.Result r=UnifiedSearch.search(ws,"needlexyz",300,null,null,null);
   assertTrue(r.total==1&&r.hits.size()==1&&r.hits.get(0).line==1,
    "超长行尾命中 total="+r.total);
   assertTrue(r.longLinesTruncated==1,"超长计数="+r.longLinesTruncated);
   assertTrue(r.hits.get(0).detail.length()<=560,"detail封顶");
   UnifiedSearch.Result r2=UnifiedSearch.search(ws,"needle",300,null,null,null);
   assertTrue(r2.total==3,"三行各计一次 total="+r2.total);
   // 关键词跨 8192 块边界
   StringBuilder sb2=new StringBuilder();
   for(int i=0;i<8188;i++)sb2.append('b');
   sb2.append("NeedleXYZ\n");
   Files.write(new File(ws,"b.js").toPath(),
    sb2.toString().getBytes(StandardCharsets.UTF_8));
   UnifiedSearch.Result r3=UnifiedSearch.search(ws,"needlexyz",300,null,null,null);
   assertTrue(r3.total==2,"跨块命中 total="+r3.total);
   // NUL 行不计数并中止本文件,前行保留
   File ws2=Files.createTempDirectory("v4427nul").toFile();
   Files.write(new File(ws2,"c.txt").toPath(),
    "needle one\nneedle \0 two\nneedle three\n".getBytes(StandardCharsets.UTF_8));
   UnifiedSearch.Result r4=UnifiedSearch.search(ws2,"needle",300,null,null,null);
   assertTrue(r4.total==1&&r4.filesSkippedBinary==1,
    "NUL口径 total="+r4.total+" bin="+r4.filesSkippedBinary);
   String us=src("app/src/com/lvmancang/apkaistudio/UnifiedSearch.java");
   assertTrue(!us.contains("br.readLine()"),"不再readLine整行进堆");
  });
  test("smali整类导出边生成边封顶:方法数/字符/截断标记不可补丁",()->{
   byte[] dex=hotDex();
   SmaliEngine.ExportResult full=SmaliEngine.exportClassCapped(dex,
    "Lcom/example/Main;",1000000,200);
   assertTrue(!full.truncated&&full.exportedMethods==full.totalMethods,
    "正常类不截断 "+full.exportedMethods+"/"+full.totalMethods);
   SmaliEngine.ExportResult byMethods=SmaliEngine.exportClassCapped(dex,
    "Lcom/example/Main;",1000000,1);
   assertTrue(byMethods.truncated&&byMethods.exportedMethods==1
    &&byMethods.text.contains(SmaliEngine.UNSUPPORTED_MARKER)
    &&byMethods.text.contains("按方法导出"),
    "方法数封顶截断明示");
   SmaliEngine.ExportResult byChars=SmaliEngine.exportClassCapped(dex,
    "Lcom/example/Main;",2000,200);
   assertTrue(byChars.truncated
    &&byChars.text.length()<20000
    &&byChars.text.contains(SmaliEngine.UNSUPPORTED_MARKER),
    "字符封顶不全量生成 len="+byChars.text.length());
   SmaliEngine.ExportResult one=SmaliEngine.exportMethodCapped(dex,
    "Lcom/example/Main;","run","()V",2000);
   assertTrue(one.truncated&&one.exportedMethods==0
    &&one.text.contains(SmaliEngine.UNSUPPORTED_MARKER),
    "单巨方法封顶不全量渲染");
   DexIndex idx=new DexIndex(dex);
   String detail=idx.methodDetailTextCapped("Lcom/example/Main;->run()V",2000);
   assertTrue(detail.contains("反汇编已截断")&&detail.length()<4000,
    "methodDetail封顶 len="+detail.length());
  });
  test("重型串行锁+OOM清缓存+看门狗/suMarker不假确认接线",()->{
   String main=src("app/src/com/lvmancang/apkaistudio/MainActivity.java");
   assertTrue(main.contains("heavyLock")&&main.contains("withHeavyLock"),
    "重型锁存在");
   for(String w:new String[]{"unified_search","dex_xref","dex_search",
     "dex_index","method_detail","smali_export","search_workspace","analyze"})
    assertTrue(main.contains("withHeavyLock(\""+w+"\""),"重型串行含 "+w);
   int i=main.indexOf("String unifiedSearchLocked");
   String seg=main.substring(i,i+6000);
   assertTrue(seg.contains("catch (OutOfMemoryError e)")
    &&seg.contains("dexIndexCache.clear()")
    &&seg.contains("catch (Throwable e)"),
    "unifiedSearch catch Throwable/OOM清缓存ERROR");
   int w=main.indexOf("\"flight-watchdog\"");
   String wseg=main.substring(Math.max(0,w-2500),w);
   assertTrue(wseg.contains("catch (Throwable ignored)"),
    "flight-watchdog自身catch Throwable");
   int sm=main.indexOf("Boolean suMarkerKillAndCheck");
   String smseg=main.substring(sm,main.indexOf("registerUnconfirmed",sm));
   assertTrue(smseg.contains("grc=$?")
    &&smseg.contains("if [ $grc -gt 1 ];then exit 2;fi;")
    &&smseg.contains("trc=$?")
    &&smseg.contains("if [ $trc -ne 0 ];then exit 2;fi;"),
    "suMarker grep/tr失败exit2未知不假确认");
   assertTrue(main.contains("SMALI_EXPORT_MAX_METHODS = 200")
    &&main.contains("exportClassCapped")
    &&main.contains("methodDetailTextCapped"),
    "smali/methodDetail封顶接线");
   int de=main.indexOf("String dexError");
   String deseg=main.substring(de,de+900);
   assertTrue(deseg.contains("OutOfMemoryError")
    &&deseg.contains("dexIndexCache.clear()"),
    "dexError OOM清缓存(smali/methodDetail/xref共用)");
  });
  test("CI夹具改读FIXTURE_APK接线",()->{
   assertTrue(src("tests_v272/V4417JavaTest.java")
    .contains("System.getenv(\"FIXTURE_APK\")"),"V4417读FIXTURE_APK");
   assertTrue(src("tests_v272/run_all.sh")
    .contains("FIXTURE_APK=\"$FIXTURE_ABS\""),"run_all传FIXTURE_APK");
  });
  test("版本6.6.0/code142三处一致",()->{
   assertTrue(src("app/web/core.js").contains("APP_VERSION='10.0.0'"),
    "core版本");
   String bs=src("build.sh");
   assertTrue(bs.contains("VERSION_NAME:-10.0.0}")
    &&bs.contains("VERSION_CODE:-186}"),"build.sh版本");
  });
  System.out.println("V4427JavaTest pass="+pass+" fail="+fail);
  if(fail>0)System.exit(1);
 }
}

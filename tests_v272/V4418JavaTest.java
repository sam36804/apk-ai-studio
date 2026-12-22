package com.lvmancang.apkaistudio;
import java.io.*;import java.nio.charset.StandardCharsets;import java.nio.file.Files;import java.util.*;
public class V4418JavaTest{
 static int pass=0,fail=0;interface Body{void run()throws Exception;}
 static void test(String n,Body b){try{b.run();pass++;System.out.println("PASS [v4418] "+n);}catch(Throwable e){fail++;System.out.println("FAIL [v4418] "+n+" :: "+e);}}
 static void assertTrue(boolean c,String m){if(!c)throw new AssertionError(m);}
 public static class Over{
  public int f(String s,int i){return i;}
  public String f(String s){return s;}
  public long[] g(int[][] a){return null;}
 }
 public static void main(String[] a)throws Exception{
  byte[] dex=SmaliEngineTest.sampleDex();
  String MAIN=SmaliEngineTest.MAIN;
  test("嵌套try补丁往返+部分重叠拒绝",()->{
   String body=".registers 2\n"
    +"    :outer_start\n    const/4 v0, 1\n"
    +"    :inner_start\n    const/4 v0, 2\n    :inner_end\n"
    +"    const/4 v0, 3\n    :outer_end\n"
    +"    return v0\n"
    +"    :inner_h\n    move-exception v0\n    const/4 v0, -1\n    return v0\n"
    +"    :outer_h\n    move-exception v0\n    const/4 v0, -2\n    return v0\n"
    +"    .catch Ljava/lang/Exception; {:inner_start .. :inner_end} :inner_h\n"
    +"    .catchall {:outer_start .. :outer_end} :outer_h\n";
   SmaliEngine.PatchResult r=SmaliEngine.patchMethod(dex,MAIN,"answer","()I",body);
   assertTrue(r.ok,r.summary());
   assertTrue(DexTools.validateError(r.newDex)==null,
    "嵌套try dex校验 "+DexTools.validateError(r.newDex));
   String re=SmaliEngine.exportMethod(r.newDex,MAIN,"answer","()I");
   assertTrue(re.contains(".catch")&&re.contains(".catchall"),
    "复导出双层handler\n"+re);
   SmaliEngine.PatchResult r2=SmaliEngine.patchMethod(
    r.newDex,MAIN,"answer","()I",re);
   assertTrue(r2.ok,"复导出回贴 "+r2.summary());
   String partial=".method public static f()I\n .registers 1\n"
    +" :a\n const/4 v0, 1\n :b\n const/4 v0, 2\n :c\n const/4 v0, 3\n"
    +" :d\n return v0\n :h\n move-exception v0\n return v0\n"
    +" .catch Ljava/lang/Exception; {:a .. :c} :h\n"
    +" .catchall {:b .. :d} :h\n.end method\n";
   SmaliEngine.ValidationResult v=SmaliEngine.validateSmali(partial);
   assertTrue(!v.ok&&v.summary().contains("partially overlapping"),
    "部分重叠拒绝 "+v.summary());
  });
  test("统一搜索kind配额+文件子桶+超长行全扫",()->{
   File ws=Files.createTempDirectory("v4418ws").toFile();
   StringBuilder sb=new StringBuilder();
   for(int i=0;i<400;i++)sb.append("needle a").append(i).append('\n');
   Files.write(new File(ws,"a.txt").toPath(),sb.toString().getBytes("UTF-8"));
   Files.write(new File(ws,"b.txt").toPath(),
    "needle b\n".getBytes("UTF-8"));
   char[] pad=new char[70000];Arrays.fill(pad,'x');
   Files.write(new File(ws,"c.txt").toPath(),
    (new String(pad)+" needle-tail\n").getBytes("UTF-8"));
   UnifiedSearch.Result r=UnifiedSearch.search(ws,"needle",10,null,null,null);
   assertTrue(r.hits.size()==10,"limit10 "+r.hits.size());
   boolean hasB=false;
   for(UnifiedSearch.Hit h:r.hits)if(h.title.startsWith("b.txt"))hasB=true;
   assertTrue(hasB,"单文件400命中不饿死b.txt");
   assertTrue(r.shownByKind.get("file")==10,"shownByKind "+r.shownByKind);
   UnifiedSearch.Result r2=UnifiedSearch.search(
    ws,"needle-tail",10,null,null,null);
   assertTrue(r2.total==1&&r2.hits.size()==1,
    "超长行64K后关键词命中 total="+r2.total);
   assertTrue(r2.longLinesTruncated>=1,"超长行计数明示");
  });
  test("插件签名过滤描述符+配置往返",()->{
   java.lang.reflect.Method m1=Over.class.getMethod("f",String.class,int.class);
   java.lang.reflect.Method m2=Over.class.getMethod("f",String.class);
   assertTrue("(Ljava/lang/String;I)I".equals(
    PluginConfig.methodSignature(m1)),PluginConfig.methodSignature(m1));
   assertTrue(PluginConfig.signatureMatches("(Ljava/lang/String;I)I",m1),"签名命中");
   assertTrue(!PluginConfig.signatureMatches("(Ljava/lang/String;I)I",m2),"重载过滤");
   assertTrue(PluginConfig.signatureMatches("",m2),"空签名全匹配");
   assertTrue(!PluginConfig.signatureMatches("(V)V",m1),"非法规格不全匹配");
   assertTrue(PluginConfig.signatureError("([[[I)[J")==null,"数组签名合法");
   assertTrue(PluginConfig.signatureError("(Ljava.lang.String;)V")!=null,
    "点分隔类名拒绝");
   PluginConfig.Plugin p=new PluginConfig.Plugin();
   p.id="p1";p.type=PluginConfig.TYPE_METHOD_HOOK;p.name="n";
   p.cls="a.B";p.method="f";p.signature="(Ljava/lang/String;I)I";
   List<PluginConfig.Plugin> one=new ArrayList<PluginConfig.Plugin>();
   one.add(p);
   List<PluginConfig.Plugin> back=PluginConfig.parse(
    PluginConfig.serialize(one));
   assertTrue(back.size()==1&&p.signature.equals(back.get(0).signature),
    "签名列往返");
   PluginConfig.Plugin q=new PluginConfig.Plugin();
   q.id="p1";q.type=p.type;q.cls="a.B";q.method="f";
   assertTrue(!PluginConfig.identityKey(p).equals(
    PluginConfig.identityKey(q)),"改签名=新身份");
  });
  test("沙箱trap被覆盖哨兵拒绝+boolean严格",()->{
   File ws=Files.createTempDirectory("v4418sb").toFile();
   Files.write(new File(ws,"a.txt").toPath(),
    "x".getBytes(StandardCharsets.UTF_8));
   Sandbox.Options o=new Sandbox.Options();
   o.id="sb4418";o.timeoutMs=10000;
   Sandbox.Result r=Sandbox.run(ws,new File(ws,".sandbox"),
    "trap 'true' EXIT; echo y > b.txt",o);
   assertTrue(r.error!=null&&r.error.contains("后台"),
    "trap覆盖应拒绝提交 error="+r.error+" report="+r.report);
   assertTrue(!new File(ws,"b.txt").exists(),"未提交b.txt");
   boolean threw=false;
   try{PluginConfig.convertReturn("boolean:yes",boolean.class);}
   catch(IllegalArgumentException e){threw=true;}
   assertTrue(threw,"boolean:yes拒绝不静默false");
  });
  System.out.println("V4418JavaTest pass="+pass+" fail="+fail);
  if(fail>0)System.exit(1);
 }
}

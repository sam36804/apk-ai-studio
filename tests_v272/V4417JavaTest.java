package com.lvmancang.apkaistudio;
import java.io.*;import java.nio.file.Files;import java.util.*;import java.util.zip.*;
public class V4417JavaTest{
 static int pass=0,fail=0;interface Body{void run()throws Exception;}
 static void test(String n,Body b){try{b.run();pass++;System.out.println("PASS [v4417] "+n);}catch(Throwable e){fail++;System.out.println("FAIL [v4417] "+n+" :: "+e);}}
 static void assertTrue(boolean c,String m){if(!c)throw new AssertionError(m);}
 public static void main(String[] a)throws Exception{
  byte[] dex=SmaliEngineTest.sampleDex();
  String MAIN=SmaliEngineTest.MAIN;
  test("多catch+catchall同范围合并+move-exception handler往返",()->{
   String body=".registers 2\n"
    +"    :try_start\n    const/4 v0, 7\n    :try_end\n"
    +"    return v0\n"
    +"    :handler\n    move-exception v0\n    const/4 v0, -1\n    return v0\n"
    +"    :all_handler\n    move-exception v0\n    const/4 v0, -2\n    return v0\n"
    +"    .catch Ljava/lang/Exception; {:try_start .. :try_end} :handler\n"
    +"    .catchall {:try_start .. :try_end} :all_handler\n";
   SmaliEngine.PatchResult r=SmaliEngine.patchMethod(dex,MAIN,"answer","()I",body);
   assertTrue(r.ok,r.summary());
   assertTrue(DexTools.validateError(r.newDex)==null,"dex校验");
   String re=SmaliEngine.exportMethod(r.newDex,MAIN,"answer","()I");
   assertTrue(re.contains(".catch Ljava/lang/Exception;"),"复导出catch\n"+re);
   assertTrue(re.contains(".catchall"),"复导出catchall\n"+re);
   assertTrue(re.contains("move-exception"),"复导出move-exception\n"+re);
   // 复导出再回贴（handler表二次编码稳定）
   SmaliEngine.PatchResult r2=SmaliEngine.patchMethod(r.newDex,MAIN,"answer","()I",re);
   assertTrue(r2.ok,r2.summary());
  });
  test("部分重叠try/重复catch/handler在末尾拒绝",()->{
   String overlap=".method public static f()I\n .registers 1\n"
    +" :a\n const/4 v0, 1\n :b\n const/4 v0, 2\n :c\n const/4 v0, 3\n"
    +" :d\n return v0\n :h\n move-exception v0\n return v0\n"
    +" .catch Ljava/lang/Exception; {:a .. :c} :h\n"
    +" .catchall {:b .. :d} :h\n.end method\n";
   SmaliEngine.ValidationResult v=SmaliEngine.validateSmali(overlap);
   assertTrue(!v.ok&&v.summary().contains("overlap"),"重叠拒绝 "+v.summary());
   String dup=".method public static f()I\n .registers 1\n"
    +" :a\n const/4 v0, 1\n :b\n return v0\n"
    +" :h\n move-exception v0\n return v0\n"
    +" .catch Ljava/lang/Exception; {:a .. :b} :h\n"
    +" .catch Ljava/lang/Exception; {:a .. :b} :h\n.end method\n";
   v=SmaliEngine.validateSmali(dup);
   assertTrue(!v.ok&&v.summary().contains("duplicate .catch"),"重复catch拒绝 "+v.summary());
   String endHandler=".method public static f()I\n .registers 1\n"
    +" :a\n const/4 v0, 1\n :b\n return v0\n :h\n"
    +" .catch Ljava/lang/Exception; {:a .. :b} :h\n.end method\n";
   v=SmaliEngine.validateSmali(endHandler);
   assertTrue(!v.ok&&v.summary().contains("handler"),"handler末尾拒绝 "+v.summary());
  });
  test("move-exception非handler拒绝+handler入口通过",()->{
   SmaliEngine.ValidationResult v=SmaliEngine.validateSmali(
    ".method public run()V\n .registers 1\n move-exception v0\n return-void\n.end method\n");
   assertTrue(!v.ok,"非handler拒绝 "+v.summary());
   v=SmaliEngine.validateSmali(".method public static f()I\n .registers 1\n"
    +" :a\n const/4 v0, 1\n :b\n return v0\n"
    +" :h\n move-exception v0\n return v0\n"
    +" .catchall {:a .. :b} :h\n.end method\n");
   assertTrue(v.ok,"handler入口通过 "+v.summary());
  });
  test("删try明示警告+奇数insns填充编码",()->{
   SmaliEngine.PatchResult r=SmaliEngine.patchMethod(dex,MAIN,"risky","()V",
    ".registers 2\n    return-void\n");
   assertTrue(r.ok,r.summary());
   assertTrue(r.warnings.toString().contains("try/catch will be removed"),
    "删try警告 "+r.warnings);
   String re=SmaliEngine.exportMethod(r.newDex,MAIN,"risky","()V");
   assertTrue(!re.contains(".catch"),"try已删\n"+re);
   // 奇数 units(3) + try：填充 2 字节后 try_items 对齐
   String body=".registers 1\n :a\n const/4 v0, 1\n :b\n return v0\n"
    +" :h\n move-exception v0\n return v0\n"
    +" .catch Ljava/lang/Exception; {:a .. :b} :h\n";
   // units: const,return,move-exc,return =4 偶数；加 nop 变 5 奇数
   body=body.replace("const/4 v0, 1","nop\n const/4 v0, 1");
   r=SmaliEngine.patchMethod(dex,MAIN,"answer","()I",body);
   assertTrue(r.ok,r.summary());
   assertTrue(r.newInsnsSize%2==1,"奇数insns "+r.newInsnsSize);
   assertTrue(DexTools.validateError(r.newDex)==null,"奇数填充dex校验");
   assertTrue(SmaliEngine.exportMethod(r.newDex,MAIN,"answer","()I")
    .contains(".catch"),"奇数往返handler");
  });
  test("真实dex(map_list)try方法导出回贴重建",()->{
   String fixture=System.getenv("FIXTURE_APK");
   File apk=new File(fixture!=null&&!fixture.isEmpty()?fixture
    :"output/APK_AI工坊_v4.4.18.apk");
   assertTrue(apk.isFile(),"夹具APK存在 "+apk.getAbsolutePath());
   byte[] real=null;
   ZipFile z=new ZipFile(apk);
   ZipEntry e=z.getEntry("classes.dex");
   InputStream in=z.getInputStream(e);
   ByteArrayOutputStream bos=new ByteArrayOutputStream();
   byte[] buf=new byte[8192];int n;
   while((n=in.read(buf))>0)bos.write(buf,0,n);
   real=bos.toByteArray();z.close();
   assertTrue(DexTools.u32(real,52)!=0,"真实dex带map_list");
   DexIndex idx=DexIndex.of(real);
   int tried=0,okCount=0;String firstOk="";
   for(DexIndex.MethodEntry me:idx.methods()){
    if(!me.defined)continue;
    DexIndex.MethodDetail d=idx.methodDetail(me);
    if(d==null||!d.hasCode||d.triesSize==0)continue;
    String smali;
    try{smali=SmaliEngine.exportMethod(real,me.owner,me.name,me.signature);}
    catch(RuntimeException ex){continue;}
    if(smali.contains(SmaliEngine.UNSUPPORTED_MARKER))continue;
    if(!SmaliEngine.validateSmali(smali).ok)continue;
    tried++;
    SmaliEngine.PatchResult r=SmaliEngine.patchMethod(
     real,me.owner,me.name,me.signature,smali);
    if(r.ok){
     okCount++;
     if(firstOk.isEmpty())firstOk=me.full+" tries="+d.triesSize;
     assertTrue(DexTools.validateError(r.newDex)==null,"真实重建校验 "+me.full);
     String re=SmaliEngine.exportMethod(r.newDex,me.owner,me.name,me.signature);
     assertTrue(re.contains(".catch"),"真实往返handler "+me.full);
     break;
    }
   }
   System.out.println("  real-dex try probe tried="+tried+" ok="+okCount+" "+firstOk);
   assertTrue(okCount>=1,"至少一个真实try方法往返成功 tried="+tried);
  });
  System.out.println("V4417JavaTest pass="+pass+" fail="+fail);
  if(fail>0)System.exit(1);
 }
}

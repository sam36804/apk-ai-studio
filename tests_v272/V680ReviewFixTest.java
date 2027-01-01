package com.lvmancang.apkaistudio;
import java.io.*;
import java.nio.file.*;
import java.util.*;
public class V680ReviewFixTest{
 static int pass=0,fail=0;interface Body{void run()throws Exception;}
 static void test(String n,Body b){try{b.run();pass++;System.out.println("PASS [v680] "+n);}catch(Throwable e){fail++;System.out.println("FAIL [v680] "+n+" :: "+e);}}
 static void ok(boolean c,String m){if(!c)throw new AssertionError(m);}
 static byte[] dexHeader(int total){
  byte[] h=new byte[total];h[0]='d';h[1]='e';h[2]='x';h[3]='\n';
  h[0x20]=(byte)total;h[0x21]=(byte)(total>>8);h[0x24]=0x70;
  h[0x28]=0x78;h[0x29]=0x56;h[0x2a]=0x34;h[0x2b]=0x12;return h;}
 public static void main(String[] a){
  test("旧gen迟到不毁新产物",()->{
   File dir=Files.createTempDirectory("heavy680").toFile();
   HeavyJob.writePending(dir,"job","g-new","search");
   HeavyJob.writeOutcome(dir,"job","new out",null,5,"g-new","FAILED");
   ok(HeavyJob.status(dir,"job").startsWith("DONE"),"新gen DONE");
   String stale=HeavyJob.writeOutcome(dir,"job",null,"old fail",9,"g-old","FAILED");
   ok(stale.startsWith("STALE"),"旧gen丢弃: "+stale);
   ok(HeavyJob.status(dir,"job").startsWith("DONE"),"新产物未被旧失败删除");
   ok(new File(dir,"job.g-new.out").isFile(),"gen产物文件在");
  });
  test("pending缺失带gen结果拒绝",()->{
   File dir=Files.createTempDirectory("heavy680b").toFile();
   HeavyJob.writeOutcome(dir,"job","out",null,5,"g1","FAILED");
   ok(HeavyJob.status(dir,"job").startsWith("ERROR"),"无pending拒绝: "+HeavyJob.status(dir,"job"));
  });
  test("search流式跨界与非重叠",()->{
   File dir=Files.createTempDirectory("heavy680c").toFile();
   File f=new File(dir,"classes.dex");
   byte[] data=new byte[70000];Arrays.fill(data,(byte)'a');
   System.arraycopy("needle".getBytes("UTF-8"),0,data,65533,6);
   System.arraycopy("needle".getBytes("UTF-8"),0,data,69990,6);
   Files.write(f.toPath(),data);
   Map<String,String> p=new HashMap<String,String>();p.put("query","needle");
   String r=HeavyJob.execute("search",Arrays.asList(f),p,0,0);
   ok(r.contains("命中总数=2"),"跨64K界命中2: "+r);
   p.put("query","aa");String r2=HeavyJob.execute("search",Arrays.asList(f),p,0,0);
   ok(!r2.contains("命中总数=0"),"aa有命中");
  });
  test("dex_index表越界拒绝",()->{
   File dir=Files.createTempDirectory("heavy680d").toFile();
   File f=new File(dir,"classes.dex");byte[] h=dexHeader(0x70+64);
   h[0x38]=100;h[0x3c]=0x70;Files.write(f.toPath(),h);
   try{HeavyJob.execute("dex_index",Arrays.asList(f),new HashMap<String,String>(),0,0);
    throw new AssertionError("越界应拒绝");}
   catch(IllegalArgumentException e){ok(e.getMessage().contains("越界"),"越界明示: "+e.getMessage());}
   byte[] h2=dexHeader(0x70+64);h2[0x38]=2;h2[0x3c]=0x70;
   Files.write(f.toPath(),h2);
   ok(HeavyJob.execute("dex_index",Arrays.asList(f),new HashMap<String,String>(),0,0).contains("string_ids=2"),"合法头通过");
  });
  test("smali执行器支持面与参数校验",()->{
   ok(HeavyIsolation.executorSupported("smali"),"smali已接入");
   ok(HeavyIsolation.executorSupported("pack"),"pack已接入(v7.0)");
   File dir=Files.createTempDirectory("heavy680e").toFile();
   File f=new File(dir,"classes.dex");Files.write(f.toPath(),dexHeader(0x70));
   try{HeavyJob.execute("smali",Arrays.asList(f),new HashMap<String,String>(),0,0);
    throw new AssertionError("无className应拒绝");}
   catch(IllegalArgumentException e){ok(e.getMessage().contains("className"),"className明示");}
   Map<String,String> p=new HashMap<String,String>();p.put("className","Lcom/example/A;");p.put("maxChars","0");
   try{HeavyJob.execute("smali",Arrays.asList(f),p,0,0);throw new AssertionError("maxChars0应拒绝");}
   catch(IllegalArgumentException e){ok(e.getMessage().contains("maxChars"),"maxChars明示");}
  });
  test("版本6.8.0/code144/cap-31",()->{
   String core=new String(Files.readAllBytes(new File("app/web/core.js").toPath()),"UTF-8");
   String bs=new String(Files.readAllBytes(new File("build.sh").toPath()),"UTF-8");
   ok(core.contains("APP_VERSION='9.0.11'")&&core.contains("CAPABILITY_VERSION='cap-48'"),"core版本");
   ok(bs.contains("VERSION_NAME:-9.0.11}")&&bs.contains("VERSION_CODE:-168}"),"build版本");
  });
  System.out.println("V680 "+pass+" PASS "+fail+" FAIL");
  if(fail>0)System.exit(1);
 }
}

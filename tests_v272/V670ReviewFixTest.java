package com.lvmancang.apkaistudio;
import java.io.*;
import java.nio.file.*;
import java.util.*;
public class V670ReviewFixTest{
 static int pass=0,fail=0;interface Body{void run()throws Exception;}
 static void test(String n,Body b){try{b.run();pass++;System.out.println("PASS [v670] "+n);}catch(Throwable e){fail++;System.out.println("FAIL [v670] "+n+" :: "+e);}}
 static void ok(boolean c,String m){if(!c)throw new AssertionError(m);}
 public static void main(String[] a){
  test("gen旧结果拒绝新提交完成",()->{
   File dir=Files.createTempDirectory("heavy670").toFile();
   HeavyJob.writePending(dir,"job1","g-new","jadx");
   HeavyJob.writeOutcome(dir,"job1","old out",null,5,"g-old","FAILED");
   ok(HeavyJob.status(dir,"job1").startsWith("PENDING"),"旧gen不落盘: "+HeavyJob.status(dir,"job1"));
   HeavyJob.writeOutcome(dir,"job1","new out",null,5,"g-new","FAILED");
   ok(HeavyJob.status(dir,"job1").startsWith("DONE"),"新gen DONE");
  });
  test("status失败不报OK且清旧产物",()->{
   File dir=Files.createTempDirectory("heavy670b").toFile();
   HeavyJob.writePending(dir,"job2","g0","search");
   HeavyJob.writeOutcome(dir,"job2","hello",null,5,"g0","FAILED");
   ok(new File(dir,"job2.g0.out").isFile(),"产物在");
   HeavyJob.writePending(dir,"job2","g1","search");
   HeavyJob.writeOutcome(dir,"job2",null,"boom",3,"g1","FAILED");
   ok(!new File(dir,"job2.g1.out").exists(),"失败清本gen产物");
   String st=HeavyJob.status(dir,"job2");
   ok(st.startsWith("FAILED"),"失败前缀FAILED: "+st);
  });
  test("TIMEOUT结果明示",()->{
   File dir=Files.createTempDirectory("heavy670c").toFile();
   HeavyJob.writePending(dir,"job3","g1","search");
   HeavyJob.writeOutcome(dir,"job3",null,"超时作废",999,"g1","TIMEOUT");
   ok(HeavyJob.status(dir,"job3").contains("TIMEOUT"),"TIMEOUT明示");
  });
  test("执行器支持面与别名",()->{
   ok(HeavyIsolation.executorSupported("decompile"),"decompile别名");
   ok(HeavyIsolation.executorSupported("dex_kit"),"dex_kit别名");
   ok(HeavyIsolation.executorSupported("search"),"search");
   ok(HeavyIsolation.executorSupported("dex_index"),"dex_index");
   ok(HeavyIsolation.executorSupported("pack"),"pack已接入(v7.0)");
   ok(HeavyIsolation.classify("dexkit_query").kind==HeavyIsolation.Kind.DEXKIT,"dexkit_query分类");
  });
  test("search与dex_index真执行",()->{
   File dir=Files.createTempDirectory("heavy670d").toFile();
   File dex=new File(dir,"classes.dex");
   byte[] h=new byte[0x70];
   h[0]='d';h[1]='e';h[2]='x';h[3]='\n';
   h[0x38]=7;h[0x60]=3;
   int fsz=0x70+200;h[0x20]=(byte)fsz;h[0x21]=(byte)(fsz>>8);h[0x24]=0x70;
   h[0x28]=0x78;h[0x29]=0x56;h[0x2a]=0x34;h[0x2b]=0x12;
   h[0x3c]=0x70;h[0x64]=0x70;
   byte[] tail=new byte[200];System.arraycopy("hello needle world".getBytes("UTF-8"),0,tail,0,18);
   try(OutputStream o=new FileOutputStream(dex)){o.write(h);o.write(tail);}
   Map<String,String> p=new HashMap<String,String>();p.put("query","needle");
   String r=HeavyJob.execute("search",Arrays.asList(dex),p,0,0);
   ok(r.contains("命中总数=1"),"search命中: "+r);
   String idx=HeavyJob.execute("dex_index",Arrays.asList(dex),p,0,0);
   ok(idx.contains("string_ids=7")&&idx.contains("class_defs=3"),"dex_index计数: "+idx);
   try{HeavyJob.execute("search",Arrays.asList(dex),new HashMap<String,String>(),0,0);
    throw new AssertionError("无query应拒绝");}
   catch(IllegalArgumentException e){ok(e.getMessage().contains("query"),"无query明示");}
  });
  test("产物超封顶拒绝报OK",()->{
   File dir=Files.createTempDirectory("heavy670e").toFile();
   char[] big=new char[(int)HeavyJob.MAX_OUTPUT_BYTES+1];
   Arrays.fill(big,'x');
   try{HeavyJob.writeOutcome(dir,"big",new String(big),null,1);
    throw new AssertionError("超封顶应拒绝");}
   catch(IllegalStateException e){ok(e.getMessage().contains("封顶"),"封顶明示");}
  });
  test("gen协议校验",()->{
   String r=HeavyIsolation.buildResult("t","FAILED",null,-1,"e",1,"g1");
   ok(HeavyIsolation.validateResult(r,"t").startsWith("OK"),"gen合法通过");
   ok(HeavyIsolation.validateResult(r.replace("gen=g1","gen=../x"),"t").startsWith("ERROR"),"gen非法拒绝");
  });
  test("版本6.8.0/code144/cap-31",()->{
   String core=new String(Files.readAllBytes(new File("app/web/core.js").toPath()),"UTF-8");
   String bs=new String(Files.readAllBytes(new File("build.sh").toPath()),"UTF-8");
   ok(core.contains("APP_VERSION='9.0.11'")&&core.contains("CAPABILITY_VERSION='cap-48'"),"core版本");
   ok(bs.contains("VERSION_NAME:-9.0.11}")&&bs.contains("VERSION_CODE:-168}"),"build版本");
  });
  System.out.println("V670 "+pass+" PASS "+fail+" FAIL");
  if(fail>0)System.exit(1);
 }
}

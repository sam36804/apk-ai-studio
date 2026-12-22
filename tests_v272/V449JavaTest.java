package com.lvmancang.apkaistudio;
import java.io.File;import java.nio.charset.StandardCharsets;import java.nio.file.Files;import java.util.List;
public class V449JavaTest{
 static int pass=0,fail=0;interface Body{void run()throws Exception;}
 static void test(String n,Body b){try{b.run();pass++;System.out.println("PASS [v449] "+n);}catch(Throwable e){fail++;System.out.println("FAIL [v449] "+n+" :: "+e);}}
 static void assertTrue(boolean c,String m){if(!c)throw new AssertionError(m);}
 public static void main(String[] a)throws Exception{
  test("split目标符号链接目录拒绝写穿",()->{
   File ws=Files.createTempDirectory("v449ws").toFile();
   File outside=Files.createTempDirectory("v449out").toFile();
   new File(ws,"_splits/split_a/res").mkdirs();
   Files.write(new File(ws,"_splits/split_a/res/a.txt").toPath(),"EVIL".getBytes(StandardCharsets.UTF_8));
   Files.createSymbolicLink(new File(ws,"res").toPath(),outside.toPath());
   SplitMerge.Result r=SplitMerge.merge(ws,java.util.Collections.singletonList(new File(ws,"_splits/split_a")));
   assertTrue(!new File(outside,"a.txt").exists(),"不应写穿到链接目标");
   assertTrue(r.conflictList.toString().contains("符号链接"),"应报冲突 "+r.conflicts);
  });
  test("DexIndexCache clearIfKey不误清新条目",()->{
   DexIndexCache<String> c=new DexIndexCache<String>();
   try{DexIndexCache<String>.Lease l1=c.acquire("k1",()->"v1");l1.close();}catch(Throwable t){throw new Exception(t);}
   assertTrue(!c.clearIfKey("other"),"错键不应清");
   assertTrue(c.has("k1"),"条目应保留");
   assertTrue(c.clearIfKey("k1")&&!c.has("k1"),"同键应清");
  });
  test("verify缺失Manifest报未核",()->{
   File ws=Files.createTempDirectory("v449mf").toFile(); new File(ws,"_splits/split_a").mkdirs();
   List<String> p=SplitMerge.verify(ws);
   assertTrue(p.toString().contains("未核"),"缺失应报未核 "+p);
  });
  System.out.println("V449JavaTest pass="+pass+" fail="+fail);
  if(fail>0)System.exit(1);
 }
}

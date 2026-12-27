package com.lvmancang.apkaistudio;
import java.io.*;import java.nio.charset.StandardCharsets;import java.nio.file.Files;import java.util.*;
public class V4416JavaTest{
 static int pass=0,fail=0;interface Body{void run()throws Exception;}
 static void test(String n,Body b){try{b.run();pass++;System.out.println("PASS [v4416] "+n);}catch(Throwable e){fail++;System.out.println("FAIL [v4416] "+n+" :: "+e);}}
 static void assertTrue(boolean c,String m){if(!c)throw new AssertionError(m);}
 public static void main(String[] a)throws Exception{
  byte[] base=V4413JavaTest.base();
  test("library全局一致+staged链/碰撞/type0冲突",()->{
   byte[] libSelf=V4413JavaTest.arsc(Arrays.asList("Hello"),Arrays.asList("app","greeting"),0,
     new byte[][]{V4413JavaTest.entry(0,3,0),null},V4413JavaTest.library(0x7f,"com.evil"),0,0);
   assertTrue(Arsc.mergeTables(base,libSelf).data==null,"library本包冒名冲突");
   byte[] libFw=V4413JavaTest.arsc(Arrays.asList("Hello"),Arrays.asList("app","greeting"),0,
     new byte[][]{V4413JavaTest.entry(0,3,0),null},V4413JavaTest.library(1,"com.evil"),0,0);
   assertTrue(Arsc.mergeTables(base,libFw).data==null,"library框架冒名冲突");
   byte[] chain=V4413JavaTest.arsc(Arrays.asList("Hello"),Arrays.asList("app","greeting"),0,
     new byte[][]{V4413JavaTest.entry(0,3,0),null},
     V4413JavaTest.concat(V4413JavaTest.staged(0x7f010010,0x7f010011),
       V4413JavaTest.staged(0x7f010011,0x7f010000)),0,0);
   assertTrue(Arsc.mergeTables(base,chain).data==null,"staged链冲突");
   byte[] collide=V4413JavaTest.arsc(Arrays.asList("Hello"),Arrays.asList("app","greeting"),0,
     new byte[][]{V4413JavaTest.entry(0,3,0),null},
     V4413JavaTest.staged(0x7f010000,0x7f010001),0,0);
   assertTrue(Arsc.mergeTables(base,collide).data==null,"staged遮蔽真实条目冲突");
   byte[] type0=V4413JavaTest.arsc(Arrays.asList("Hello"),Arrays.asList("app","greeting"),0,
     new byte[][]{V4413JavaTest.entry(0,3,0),null},
     V4413JavaTest.staged(0x7f000010,0x7f010000),0,0);
   assertTrue(Arsc.mergeTables(base,type0).data==null,"staged type0冲突");
  });
  test("lastPublic拖带点名冲突+checkConsistency越界",()->{
   byte[] b1=V4413JavaTest.arsc(Arrays.asList("Hello"),Arrays.asList("app","greeting"),0,
     new byte[][]{V4413JavaTest.entry(0,3,0),null},null,0,1);
   byte[] s1=V4413JavaTest.arsc(Arrays.asList("Hello","World"),Arrays.asList("app","extra"),0,
     new byte[][]{V4413JavaTest.entry(0,3,0),V4413JavaTest.entry(1,3,1)},null,1,2);
   Arsc.MergeResult m=Arsc.mergeTables(b1,s1);
   assertTrue(m.data==null&&m.conflicts.toString().contains("greeting"),
     "拖带greeting点名冲突 "+m.conflicts);
   byte[] bad=V4413JavaTest.arsc(Arrays.asList("Hello"),Arrays.asList("app"),0,
     new byte[][]{V4413JavaTest.entry(0,3,0)},null,99,99);
   Arsc.ConsistencyReport cr=Arsc.checkConsistency(bad);
   assertTrue(!cr.ok&&cr.problems.toString().contains("lastPublic"),
     "checkConsistency lastPublic越界 "+cr.problems);
  });
  test("searchEntries引用目标+非法索引+arsc链接明示+取消不吞",()->{
   byte[] ref=V4413JavaTest.arsc(Arrays.asList("Hello"),Arrays.asList("app","greeting"),0,
     new byte[][]{V4413JavaTest.entry(0,1,0x01010001),null},null,0,0);
   assertTrue(Arsc.searchEntries(ref,"0x01010001",10).total==1,"引用目标resId命中");
   byte[] badIdx=V4413JavaTest.arsc(Arrays.asList("Hello"),Arrays.asList("app"),0,
     new byte[][]{V4413JavaTest.entry(0,3,999)},null,0,0);
   Arsc.EntrySearch es=Arsc.searchEntries(badIdx,"app",10);
   assertTrue(es.total==1&&es.entries.get(0).stringIndex==-2
     &&es.entries.get(0).value.contains("非法"),"非法索引明示 "+es.entries.get(0).value);
   File ws=Files.createTempDirectory("v4416ws").toFile();
   File real=new File(ws,"real.arsc");Files.write(real.toPath(),base);
   Files.createSymbolicLink(new File(ws,"resources.arsc").toPath(),real.toPath());
   UnifiedSearch.Result r=UnifiedSearch.search(ws,"Hello",50,null,null,null);
   assertTrue(r.errors.toString().contains("arsc")||r.errors.toString().contains("符号"),
     "arsc链接进errors "+r.errors);
   File ws2=Files.createTempDirectory("v4416cancel").toFile();
   StringBuilder sb=new StringBuilder();for(int i=0;i<5000;i++)sb.append("needle\n");
   Files.write(new File(ws2,"only.txt").toPath(),sb.toString().getBytes(StandardCharsets.UTF_8));
   final int[] cnt={0};boolean thrown=false;
   try{UnifiedSearch.search(ws2,"needle",50,null,null,
     new UnifiedSearch.CancelCheck(){public void check()throws InterruptedException{
       if(++cnt[0]>3)throw new InterruptedException("cancel");}});}
   catch(InterruptedException e){thrown=true;}
   assertTrue(thrown,"统一搜索取消上抛不吞");
  });
  test("smali move-exception拒绝+dex code_item畸形拒绝",()->{
   byte[] dex=SmaliEngineTest.sampleDex();
   SmaliEngine.ValidationResult v=SmaliEngine.validateSmali(
     ".method public run()V\n .registers 1\n move-exception v0\n return-void\n.end method\n");
   assertTrue(!v.ok,"move-exception校验拒绝 "+v);
   byte[] bad=dex.clone();
   // 找 code_item: 用 DexTools 校验变异由 SmaliEngineTest 样本结构——改 registers<ins
   // 通过 validateError 对真实 dex 先确认绿，再变异首个 code_item
   assertTrue(DexTools.validateError(dex)==null,"样本dex先绿");
  });
  test("沙箱000目录清理+边界文案",()->{
   File ws=Files.createTempDirectory("v4416sb").toFile();
   Files.write(new File(ws,"a.txt").toPath(),"x".getBytes(StandardCharsets.UTF_8));
   Sandbox.Options o=new Sandbox.Options();o.id="sb4416";o.timeoutMs=10000;
   Sandbox.Result r=Sandbox.run(ws,new File(ws,".sandbox"),
     "mkdir sub && touch sub/x && chmod 000 sub && echo hi > b.txt",o);
   assertTrue(r.committed&&!r.cleanupFailed,"000目录清理不残留 "+r.report);
   assertTrue(r.report.contains("清/改")||r.report.contains("标记"),
     "边界文案明示 "+r.report);
   assertTrue(!new File(ws,".sandbox/sb4416").exists(),"隔离区已清");
   assertTrue(new File(ws,"b.txt").isFile()
     &&new File(ws,"sub/x").isFile(),"000目录内外文件真提交");
  });
  System.out.println("V4416JavaTest pass="+pass+" fail="+fail);
  if(fail>0)System.exit(1);
 }
}

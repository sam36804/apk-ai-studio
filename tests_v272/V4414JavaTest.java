package com.lvmancang.apkaistudio;
import java.io.*;import java.nio.charset.StandardCharsets;import java.nio.file.Files;import java.util.*;
public class V4414JavaTest{
 static int pass=0,fail=0;interface Body{void run()throws Exception;}
 static void test(String n,Body b){try{b.run();pass++;System.out.println("PASS [v4414] "+n);}catch(Throwable e){fail++;System.out.println("FAIL [v4414] "+n+" :: "+e);}}
 static void assertTrue(boolean c,String m){if(!c)throw new AssertionError(m);}
 public static void main(String[] a)throws Exception{
  byte[] base=V4413JavaTest.base();
  test("同内容畸形arsc不捷径identical+verify报冲突",()->{
   byte[] bad=V4413JavaTest.arsc(Arrays.asList("Hello"),Arrays.asList("app","greeting"),0,
     new byte[][]{V4413JavaTest.entry(0,3,0),null},null,0,99);
   File ws=Files.createTempDirectory("v4414ws").toFile();
   new File(ws,"_splits/s1").mkdirs();
   Files.write(new File(ws,"resources.arsc").toPath(),bad);
   Files.write(new File(ws,"_splits/s1/resources.arsc").toPath(),bad);
   SplitMerge.Result r=SplitMerge.merge(ws,Collections.singletonList(new File(ws,"_splits/s1")));
   assertTrue(r.conflicts>0,"同内容畸形应冲突 "+r.conflictList);
   assertTrue(SplitMerge.verify(ws).toString().contains("resources.arsc"),"verify应报 "+SplitMerge.verify(ws));
  });
  test("overlayable包字节/跨name在parse阶段拒绝+空overlayable计数",()->{
   byte[] wrong=V4413JavaTest.arsc(Arrays.asList("Hello"),Arrays.asList("app","greeting"),0,
     new byte[][]{V4413JavaTest.entry(0,3,0),null},
     V4413JavaTest.overlayable("H","actor",1,0x7e010000),0,0);
   assertTrue(Arsc.mergeTables(wrong,wrong).data==null,"自合并包字节应冲突");
   byte[] cross=V4413JavaTest.arsc(Arrays.asList("Hello"),Arrays.asList("app","greeting"),0,
     new byte[][]{V4413JavaTest.entry(0,3,0),null},
     V4413JavaTest.concat(V4413JavaTest.overlayable("F","a",1,0x7f010000),
       V4413JavaTest.overlayable("G","a",1,0x7f010000)),0,0);
   assertTrue(Arsc.mergeTables(base,cross).data==null,"跨name自带应冲突");
   byte[] empty=V4413JavaTest.arsc(Arrays.asList("Hello"),Arrays.asList("app","greeting"),0,
     new byte[][]{V4413JavaTest.entry(0,3,0),null},
     V4413JavaTest.overlayable("Empty","actor",1),0,0);
   Arsc.MergeResult mr=Arsc.mergeTables(base,empty);
   assertTrue(mr.data!=null&&mr.addedOtherEntries==1,"空overlayable计数 "+mr.conflicts+" "+mr.notes);
   assertTrue(Arsc.mergeTables(mr.data,empty).addedOtherEntries==0,"重合并全零");
  });
  test("library非法pid/staged自指/扩展头拒绝",()->{
   byte[] lib=V4413JavaTest.arsc(Arrays.asList("Hello"),Arrays.asList("app","greeting"),0,
     new byte[][]{V4413JavaTest.entry(0,3,0),null},V4413JavaTest.library(0,"com.lib"),0,0);
   assertTrue(Arsc.mergeTables(base,lib).data==null,"library pid0拒绝");
   byte[] st=V4413JavaTest.arsc(Arrays.asList("Hello"),Arrays.asList("app","greeting"),0,
     new byte[][]{V4413JavaTest.entry(0,3,0),null},V4413JavaTest.staged(0x7f010000,0x7f010000),0,0);
   assertTrue(Arsc.mergeTables(base,st).data==null,"staged自指拒绝");
   byte[] ext=V4413JavaTest.library(0x7e,"com.lib"); ext[2]=16;
   byte[] bad=V4413JavaTest.arsc(Arrays.asList("Hello"),Arrays.asList("app","greeting"),0,
     new byte[][]{V4413JavaTest.entry(0,3,0),null},ext,0,0);
   assertTrue(Arsc.mergeTables(base,bad).data==null,"扩展头拒绝");
  });
  test("沙箱超时setsid逃逸env标记杀后复查确认",()->{
   if(!new File("/usr/bin/setsid").exists()&&!new File("/bin/setsid").exists())return;
   File ws=Files.createTempDirectory("v4414sb").toFile();
   Files.write(new File(ws,"a.txt").toPath(),"x".getBytes(StandardCharsets.UTF_8));
   Sandbox.Options o=new Sandbox.Options();o.id="sb4414";o.timeoutMs=600;
   Sandbox.Result r=Sandbox.run(ws,new File(ws,".sandbox"),
     "(setsid sleep 2 >/dev/null 2>&1 &); sleep 999",o);
   assertTrue(r.timeout&&r.killedConfirmed,"超时逃逸杀后复查应确认 killed="+r.killedConfirmed+" report="+r.report);
   assertTrue(r.report!=null&&r.report.contains("env 标记"),"报告应注记 "+r.report);
  });
  System.out.println("V4414JavaTest pass="+pass+" fail="+fail);
  if(fail>0)System.exit(1);
 }
}

package com.lvmancang.apkaistudio;
import java.io.File;import java.nio.file.Files;import java.util.*;
public class V4420JavaTest{
 static int pass=0,fail=0;interface Body{void run()throws Exception;}
 static void test(String n,Body b){try{b.run();pass++;System.out.println("PASS [v4420] "+n);}catch(Throwable e){fail++;System.out.println("FAIL [v4420] "+n+" :: "+e);}}
 static void assertTrue(boolean c,String m){if(!c)throw new AssertionError(m);}
 public static void main(String[] a){
  test("内存守卫阈值高压临界整份驻留",()->{
   long M=1024L*1024;
   assertTrue(!MemoryGuard.heapPressure(200*M,512*M),"39%不高压");
   assertTrue(MemoryGuard.heapPressure(450*M,512*M),"88%高压");
   assertTrue(!MemoryGuard.heapCritical(450*M,512*M),"88%未临界");
   assertTrue(MemoryGuard.heapCritical(480*M,512*M),"94%临界");
   assertTrue(!MemoryGuard.heapPressure(999,0),"未知上限不误判");
   assertTrue(MemoryGuard.canHoldWhole(100*M,512*M,53*M),"53MB大包空闲可整份");
   assertTrue(!MemoryGuard.canHoldWhole(450*M,512*M,53*M),"高压时53MB整份拒绝");
   assertTrue(!MemoryGuard.canHoldWhole(0,512*M,300*M),"超堆一半拒绝");
  });
  test("快照字节限量保底最近3个不删且overLimit明示",()->{
   File ws=Files.createTempDirectory("v4420ws").toFile();
   Files.write(new File(ws,"a.txt").toPath(),"x".getBytes("UTF-8"));
   List<String> ids=new ArrayList<String>();
   for(int i=0;i<6;i++){ids.add(Snapshot.begin(ws,"s"+i));Thread.sleep(2);}
   // 给每个快照塞大文件模拟整区捕获占用
   for(String id:ids){
     File big=new File(ws,".snapshots/"+id+"/big.bin");
     Files.write(big.toPath(),new byte[100000]);
   }
   String r=Snapshot.cleanLimits(ws,5,150000,0,null,3);
   int kept=0;for(String id:ids)if(new File(ws,".snapshots/"+id).isDirectory())kept++;
   assertTrue(kept==3,"保底最近3个 kept="+kept+" "+r);
   for(int i=3;i<6;i++)assertTrue(new File(ws,".snapshots/"+ids.get(i)).isDirectory(),"最近快照保留 "+i);
   assertTrue(r.contains("overLimit=1"),"保底超限明示 "+r);
  });
  test(".bak命名排除与保留上限3份",()->{
   assertTrue(Snapshot.isBakName("classes.dex.bak-20261222203000"),"bak命名");
   assertTrue(Snapshot.isBakName("classes2.dex.bak-20261222203000-2"),"bak序号");
   assertTrue(!Snapshot.isBakName("classes.dex.bak-123"),"非时间戳不误判");
   assertTrue(!Snapshot.isBakName("my.bak-file.txt"),"普通文件不误判");
   File dir=Files.createTempDirectory("v4420bak").toFile();
   for(int i=0;i<5;i++)
     Files.write(new File(dir,"classes.dex.bak-2026122220300"+i).toPath(),new byte[10]);
   Files.write(new File(dir,"classes.dex").toPath(),new byte[10]);
   SmaliEngine.pruneBak(dir,"classes.dex",3);
   int n=0;for(File f:dir.listFiles())if(Snapshot.isBakName(f.getName()))n++;
   assertTrue(n==3,"只留3份 bak="+n);
   assertTrue(new File(dir,"classes.dex").exists(),"目标文件不动");
   assertTrue(new File(dir,"classes.dex.bak-20261222203004").exists(),"最新保留");
  });
  test("Manifest largeHeap已声明",()->{
   String mf=new String(Files.readAllBytes(new File("app/AndroidManifest.xml").toPath()),"UTF-8");
   assertTrue(mf.contains("android:largeHeap=\"true\""),"largeHeap");
  });
  test("快照捕获预算超限记X不复制+WebView截断",()->{
   File ws=Files.createTempDirectory("v4420cap").toFile();
   Files.write(new File(ws,"small.txt").toPath(),new byte[100]);
   Files.write(new File(ws,"big.bin").toPath(),new byte[100000]);
   String id=Snapshot.begin(ws,"cap");
   long old=Snapshot.captureBudgetBytes;
   try{
     Snapshot.captureBudgetBytes=1000;
     Snapshot.captureBefore(ws,id,ws);
   }finally{Snapshot.captureBudgetBytes=old;}
   String cap=new String(Files.readAllBytes(
     new File(ws,".snapshots/"+id+"/captured.txt").toPath()),"UTF-8");
   assertTrue(cap.contains("C\tsmall.txt"),"小文件捕获 "+cap);
   assertTrue(cap.contains("X\tbig.bin"),"大文件超预算记X "+cap);
   assertTrue(!new File(ws,".snapshots/"+id+"/files/big.bin").exists(),
     "超预算不复制");
   StringBuilder sb=new StringBuilder();
   for(int i=0;i<300000;i++)sb.append('x');
   String tr=MemoryGuard.truncateForWebView(sb.toString());
   assertTrue(tr.length()<210000&&tr.contains("已截断"),"200KB截断明示");
   assertTrue("ok".equals(MemoryGuard.truncateForWebView("ok")),"短串不动");
  });
  System.out.println("V4420JavaTest pass="+pass+" fail="+fail);
  if(fail>0)System.exit(1);
 }
}

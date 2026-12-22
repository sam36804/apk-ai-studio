package com.lvmancang.apkaistudio;
import java.io.*;import java.nio.charset.StandardCharsets;import java.nio.file.Files;import java.util.*;
public class V4415JavaTest{
 static int pass=0,fail=0;interface Body{void run()throws Exception;}
 static void test(String n,Body b){try{b.run();pass++;System.out.println("PASS [v4415] "+n);}catch(Throwable e){fail++;System.out.println("FAIL [v4415] "+n+" :: "+e);}}
 static void assertTrue(boolean c,String m){if(!c)throw new AssertionError(m);}
 static byte[] fixture()throws Exception{
  return V4413JavaTest.arsc(Arrays.asList("Hello","World","OrphanText"),
   Arrays.asList("app","greeting"),0,
   new byte[][]{V4413JavaTest.entry(0,3,0),V4413JavaTest.entry(1,3,1)},null,0,0);}
 public static void main(String[] a)throws Exception{
  byte[] arsc=fixture();
  test("arsc条目级搜索key/resId/type且孤儿不重复计数",()->{
   Arsc.EntrySearch byKey=Arsc.searchEntries(arsc,"greeting",10);
   assertTrue(byKey.total==1&&byKey.orphanTotal==0,"key命中 "+byKey.total+"/"+byKey.orphanTotal);
   Arsc.StringEntry e=byKey.entries.get(0);
   assertTrue(e.resId==0x7f010001&&"World".equals(e.value)&&"string".equals(e.typeName)
     &&e.stringIndex==1,"条目定位 "+e+" idx="+e.stringIndex);
   assertTrue(Arsc.searchEntries(arsc,"0x7f010000",10).total==1,"resId文本命中");
   assertTrue(Arsc.searchEntries(arsc,"string/app",10).total==1,"type/key命中");
   assertTrue(Arsc.searchEntries(arsc,"Hello",10).total==1
     &&Arsc.searchEntries(arsc,"Hello",10).orphanTotal==0,"value不与孤儿重复");
   Arsc.EntrySearch orph=Arsc.searchEntries(arsc,"Orphan",10);
   assertTrue(orph.total==0&&orph.orphanTotal==1&&orph.orphans.get(0).index==2,"孤儿池 "+orph.orphanTotal);
   Arsc.EntrySearch lim=Arsc.searchEntries(arsc,"string",1);
   assertTrue(lim.total==2&&lim.entries.size()==1,"total真实不受limit截断 "+lim.total);
  });
  test("统一搜索arsc条目级带resId定位",()->{
   File ws=Files.createTempDirectory("v4415ws").toFile();
   Files.write(new File(ws,"resources.arsc").toPath(),arsc);
   UnifiedSearch.Result r=UnifiedSearch.search(ws,"greeting",50,null,null,null);
   assertTrue(r.totalByKind.get("arsc")!=null&&r.totalByKind.get("arsc")==1,"计数 "+r.totalByKind);
   boolean ok=false;
   for(UnifiedSearch.Hit h:r.hits)if("arsc".equals(h.kind)
     &&h.title.contains("0x7f010001")&&h.title.contains("string/greeting")
     &&h.detail.contains("cfg0")&&h.detail.contains("全局池[1]"))ok=true;
   assertTrue(ok,"条目级hit "+r.hits.size());
   UnifiedSearch.Result r2=UnifiedSearch.search(ws,"OrphanText",50,null,null,null);
   assertTrue(r2.totalByKind.get("arsc")==1&&r2.hits.get(0).detail.contains("无条目引用"),
     "孤儿hit "+r2.totalByKind);
  });
  test("沙箱超时setsid逃逸杀后复查确认+文案不假报",()->{
   if(!new File("/usr/bin/setsid").exists()&&!new File("/bin/setsid").exists())return;
   File ws=Files.createTempDirectory("v4415sb").toFile();
   Files.write(new File(ws,"a.txt").toPath(),"x".getBytes(StandardCharsets.UTF_8));
   Sandbox.Options o=new Sandbox.Options();o.id="sb4415";o.timeoutMs=600;
   Sandbox.Result r=Sandbox.run(ws,new File(ws,".sandbox"),
     "(setsid sleep 5 >/dev/null 2>&1 &); sleep 999",o);
   assertTrue(r.timeout&&r.killedConfirmed&&!r.committed,
     "逃逸杀后应确认 killed="+r.killedConfirmed+" report="+r.report);
   assertTrue(r.report.contains("已杀并复查"),"报告注记 "+r.report);
   assertTrue(r.error.contains("已确认终止")&&!r.error.contains("未确认"),
     "超时文案 "+r.error);
  });
  test("沙箱取消文案带确认状态",()->{
   File ws=Files.createTempDirectory("v4415cancel").toFile();
   Files.write(new File(ws,"a.txt").toPath(),"x".getBytes(StandardCharsets.UTF_8));
   Sandbox.Options o=new Sandbox.Options();o.id="sb4415c";o.timeoutMs=30000;
   final long t0=System.currentTimeMillis();
   o.cancel=new Sandbox.CancelCheck(){public boolean cancelled(){return System.currentTimeMillis()-t0>400;}};
   Sandbox.Result r=Sandbox.run(ws,new File(ws,".sandbox"),"sleep 999",o);
   assertTrue(r.cancelled&&!r.committed,"取消不提交 "+r.report);
   assertTrue(r.error.contains("已取消")&&(r.killedConfirmed
     ?r.error.contains("已确认终止"):r.error.contains("未确认")),
     "取消文案与确认状态一致 killed="+r.killedConfirmed+" err="+r.error);
  });
  test("钩子只确认树时标记逃逸仍被杀复查且钩子未确认不假报",()->{
   if(!new File("/usr/bin/setsid").exists()&&!new File("/bin/setsid").exists())return;
   for(boolean hookOk:new boolean[]{true,false}){
    File ws=Files.createTempDirectory("v4415hook").toFile();
    Files.write(new File(ws,"a.txt").toPath(),"x".getBytes(StandardCharsets.UTF_8));
    Sandbox.Options o=new Sandbox.Options();o.id="sb4415h"+hookOk;o.timeoutMs=600;
    o.hook=new Sandbox.ProcessHook(){
     public void onStart(Process p){}
     public void onEnd(Process p){}
     public boolean killAndConfirm(Process p){
      try{p.destroyForcibly();p.waitFor();}catch(Exception ignored){}
      return hookOk;}
    };
    Sandbox.Result r=Sandbox.run(ws,new File(ws,".sandbox"),
      "(setsid sleep 5 >/dev/null 2>&1 &); sleep 999",o);
    assertTrue(r.timeout&&r.killedConfirmed==hookOk,
      "hookOk="+hookOk+" killed="+r.killedConfirmed+" report="+r.report);
    assertTrue(r.report.contains("已杀并复查"),"逃逸已杀复查 "+r.report);
   }
  });
  System.out.println("V4415JavaTest pass="+pass+" fail="+fail);
  if(fail>0)System.exit(1);
 }
}

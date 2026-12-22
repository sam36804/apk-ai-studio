package com.lvmancang.apkaistudio;
import java.io.*;import java.nio.charset.StandardCharsets;import java.nio.file.Files;import java.util.*;
public class V4413JavaTest{
 static int pass=0,fail=0;interface Body{void run()throws Exception;}
 static void test(String n,Body b){try{b.run();pass++;System.out.println("PASS [v4413] "+n);}catch(Throwable e){fail++;System.out.println("FAIL [v4413] "+n+" :: "+e);}}
 static void assertTrue(boolean c,String m){if(!c)throw new AssertionError(m);}
 static void put16(ByteArrayOutputStream o,int v){o.write(v&0xff);o.write((v>>>8)&0xff);}
 static void put32(ByteArrayOutputStream o,int v){put16(o,v);put16(o,v>>>16);}
 static byte[] pool(List<String> ss)throws Exception{
  int hs=28,start=hs+ss.size()*4;ByteArrayOutputStream body=new ByteArrayOutputStream();int[] off=new int[ss.size()];
  for(int i=0;i<ss.size();i++){off[i]=body.size();String s=ss.get(i);byte[] b=Axml.encodeUtf8Cesu(s);
   body.write(s.length());body.write(b.length);body.write(b);body.write(0);}
  int total=(start+body.size()+3)&~3;ByteArrayOutputStream o=new ByteArrayOutputStream();
  put16(o,1);put16(o,hs);put32(o,total);put32(o,ss.size());put32(o,0);put32(o,0x100);put32(o,start);put32(o,0);
  for(int x:off)put32(o,x);o.write(body.toByteArray());while(o.size()<total)o.write(0);return o.toByteArray();}
 static byte[] entry(int key,int type,int val){ByteArrayOutputStream o=new ByteArrayOutputStream();
  put16(o,8);put16(o,0);put32(o,key);put16(o,8);o.write(0);o.write(type);put32(o,val);return o.toByteArray();}
 static byte[] typeChunk(int lang,byte[][] es)throws Exception{
  int cfg=32,hs=20+cfg,start=hs+es.length*4;ByteArrayOutputStream body=new ByteArrayOutputStream();int[] off=new int[es.length];
  for(int i=0;i<es.length;i++){if(es[i]==null){off[i]=-1;continue;}while(body.size()%4!=0)body.write(0);off[i]=body.size();body.write(es[i]);}
  int total=(start+body.size()+3)&~3;ByteArrayOutputStream o=new ByteArrayOutputStream();
  put16(o,0x201);put16(o,hs);put32(o,total);o.write(1);o.write(0);put16(o,0);put32(o,es.length);put32(o,start);
  put32(o,cfg);o.write(lang&0xff);o.write((lang>>>8)&0xff);for(int i=6;i<cfg;i++)o.write(0);
  for(int x:off)put32(o,x);o.write(body.toByteArray());while(o.size()<total)o.write(0);return o.toByteArray();}
 static void char16(ByteArrayOutputStream o,String s,int chars){for(int i=0;i<chars;i++)put16(o,i<s.length()?s.charAt(i):0);}
 static byte[] overlayable(String name,String actor,int flags,int... ids)throws Exception{
  int ps=16+ids.length*4,size=1032+ps;ByteArrayOutputStream o=new ByteArrayOutputStream();
  put16(o,0x204);put16(o,1032);put32(o,size);char16(o,name,256);char16(o,actor,256);
  put16(o,0x205);put16(o,16);put32(o,ps);put32(o,flags);put32(o,ids.length);
  for(int id:ids)put32(o,id);return o.toByteArray();}
 static byte[] library(int pid,String name)throws Exception{
  ByteArrayOutputStream o=new ByteArrayOutputStream();
  put16(o,0x203);put16(o,12);put32(o,12+260);put32(o,1);put32(o,pid);char16(o,name,128);
  return o.toByteArray();}
 static byte[] staged(int staged,int fin)throws Exception{
  ByteArrayOutputStream o=new ByteArrayOutputStream();
  put16(o,0x206);put16(o,12);put32(o,20);put32(o,1);put32(o,staged);put32(o,fin);
  return o.toByteArray();}
 static byte[] unknownChunk()throws Exception{
  ByteArrayOutputStream o=new ByteArrayOutputStream();
  put16(o,0x207);put16(o,8);put32(o,12);put32(o,42);return o.toByteArray();}
 static byte[] arsc(List<String> global,List<String> keys,int lang,byte[][] es,
     byte[] others,int lastPubType,int lastPubKey)throws Exception{
  byte[] gp=pool(global),tp=pool(Arrays.asList("string")),kp=pool(keys);
  ByteArrayOutputStream spec=new ByteArrayOutputStream();put16(spec,0x202);put16(spec,16);put32(spec,16+keys.size()*4);
  spec.write(1);spec.write(0);put16(spec,0);put32(spec,keys.size());for(int i=0;i<keys.size();i++)put32(spec,0);
  byte[] tc=typeChunk(lang,es);
  int pkgHeader=288,typeOff=pkgHeader,keyOff=typeOff+tp.length,specOff=keyOff+kp.length,tcOff=specOff+spec.size();
  int pkgSize=tcOff+tc.length+(others==null?0:others.length);ByteArrayOutputStream pkg=new ByteArrayOutputStream();
  put16(pkg,0x200);put16(pkg,pkgHeader);put32(pkg,pkgSize);put32(pkg,0x7f);
  String name="com.example";for(int i=0;i<128;i++)put16(pkg,i<name.length()?name.charAt(i):0);
  put32(pkg,typeOff);put32(pkg,lastPubType);put32(pkg,keyOff);put32(pkg,lastPubKey);put32(pkg,0);
  pkg.write(tp);pkg.write(kp);pkg.write(spec.toByteArray());pkg.write(tc);
  if(others!=null)pkg.write(others);
  int total=12+gp.length+pkg.size();ByteArrayOutputStream o=new ByteArrayOutputStream();
  put16(o,2);put16(o,12);put32(o,total);put32(o,1);o.write(gp);o.write(pkg.toByteArray());return o.toByteArray();}
 static byte[] base()throws Exception{return arsc(Arrays.asList("Hello"),
   Arrays.asList("app","greeting"),0,new byte[][]{entry(0,3,0),null},null,0,0);}
 static byte[] concat(byte[]... bs)throws Exception{ByteArrayOutputStream o=new ByteArrayOutputStream();
   for(byte[] b:bs)o.write(b);return o.toByteArray();}

 public static void main(String[] a)throws Exception{
  byte[] base=base();
  test("split独有overlayable并入+verify判据+重合并identical",()->{
   byte[] split=arsc(Arrays.asList("Hello"),Arrays.asList("app","greeting"),0,
     new byte[][]{entry(0,3,0),null},
     overlayable("Feature","com.actor",1,0x7f010000,0x7f010001),0,0);
   Arsc.MergeResult mr=Arsc.mergeTables(base,split);
   assertTrue(mr.data!=null&&mr.addedOtherEntries==2,"并入计数 "+mr.conflicts+" "+mr.notes);
   Arsc.MergeResult again=Arsc.mergeTables(mr.data,split);
   assertTrue(again.data!=null&&again.addedOtherEntries==0
     &&again.addedEntries==0&&again.headerChanged==0,"重合并应全零 "+again.notes);
   File ws=Files.createTempDirectory("v4413ws").toFile();
   new File(ws,"_splits/s1").mkdirs();
   Files.write(new File(ws,"resources.arsc").toPath(),base);
   Files.write(new File(ws,"_splits/s1/resources.arsc").toPath(),split);
   assertTrue(SplitMerge.verify(ws).toString().contains("resources.arsc"),
     "合并前 verify 应报缺失");
   SplitMerge.Result r=SplitMerge.merge(ws,
     Collections.singletonList(new File(ws,"_splits/s1")));
   assertTrue(r.conflicts==0,"合并无冲突 "+r.conflictList);
   assertTrue(!SplitMerge.verify(ws).toString().contains("resources.arsc"),
     "合并后 verify 应通过 "+SplitMerge.verify(ws));
   SplitMerge.Result r2=SplitMerge.merge(ws,
     Collections.singletonList(new File(ws,"_splits/s1")));
   assertTrue(r2.copied==0&&r2.identical>=1,"重合并 identical copied="+r2.copied);
  });
  test("overlayable同name并集flagsOR+actor冲突+跨name冲突",()->{
   byte[] b=arsc(Arrays.asList("Hello"),Arrays.asList("app","greeting"),0,
     new byte[][]{entry(0,3,0),null},overlayable("F","actor",1,0x7f010000),0,0);
   byte[] s=arsc(Arrays.asList("Hello"),Arrays.asList("app","greeting"),0,
     new byte[][]{entry(0,3,0),null},overlayable("F","actor",0x12,0x7f010000,0x7f010001),0,0);
   Arsc.MergeResult mr=Arsc.mergeTables(b,s);
   assertTrue(mr.data!=null&&mr.addedOtherEntries==2,"OR+新增计数 "+mr.conflicts+" "+mr.notes);
   Arsc.MergeResult again=Arsc.mergeTables(mr.data,s);
   assertTrue(again.addedOtherEntries==0,"OR 后重合并全零");
   byte[] badActor=arsc(Arrays.asList("Hello"),Arrays.asList("app","greeting"),0,
     new byte[][]{entry(0,3,0),null},overlayable("F","other",1,0x7f010001),0,0);
   Arsc.MergeResult mc=Arsc.mergeTables(b,badActor);
   assertTrue(mc.data==null&&mc.conflicts.toString().contains("actor"),"actor冲突 "+mc.conflicts);
   byte[] cross=arsc(Arrays.asList("Hello"),Arrays.asList("app","greeting"),0,
     new byte[][]{entry(0,3,0),null},overlayable("G","actor",1,0x7f010000),0,0);
   Arsc.MergeResult mx=Arsc.mergeTables(b,cross);
   assertTrue(mx.data==null&&mx.conflicts.toString().contains("同时属"),"跨name冲突 "+mx.conflicts);
   byte[] wrongPkg=arsc(Arrays.asList("Hello"),Arrays.asList("app","greeting"),0,
     new byte[][]{entry(0,3,0),null},overlayable("H","actor",1,0x7e010000),0,0);
   assertTrue(Arsc.mergeTables(base,wrongPkg).data==null,"包字节不符应冲突");
  });
  test("library+staged并集与冲突+未知chunk仍拒绝+畸形拒绝",()->{
   byte[] s=arsc(Arrays.asList("Hello"),Arrays.asList("app","greeting"),0,
     new byte[][]{entry(0,3,0),null},
     concat(library(0x7e,"com.lib"),staged(0x7f010010,0x7f010000)),0,0);
   Arsc.MergeResult mr=Arsc.mergeTables(base,s);
   assertTrue(mr.data!=null&&mr.addedOtherEntries==2,"并集 "+mr.conflicts);
   assertTrue(Arsc.mergeTables(mr.data,s).addedOtherEntries==0,"重合并全零");
   byte[] libBad=arsc(Arrays.asList("Hello"),Arrays.asList("app","greeting"),0,
     new byte[][]{entry(0,3,0),null},library(0x7e,"com.other"),0,0);
   assertTrue(Arsc.mergeTables(mr.data,libBad).data==null,"library名冲突");
   byte[] stagedBad=arsc(Arrays.asList("Hello"),Arrays.asList("app","greeting"),0,
     new byte[][]{entry(0,3,0),null},staged(0x7f010010,0x7f010001),0,0);
   assertTrue(Arsc.mergeTables(mr.data,stagedBad).data==null,"staged冲突");
   byte[] unk=arsc(Arrays.asList("Hello"),Arrays.asList("app","greeting"),0,
     new byte[][]{entry(0,3,0),null},unknownChunk(),0,0);
   Arsc.MergeResult mu=Arsc.mergeTables(base,unk);
   assertTrue(mu.data==null&&mu.conflicts.toString().contains("未知"),"未知仍拒绝 "+mu.conflicts);
   byte[] malformed=overlayable("M","actor",1,0x7f010000);
   malformed[1032+12]=9; // policy entry_count 改大
   byte[] bad=arsc(Arrays.asList("Hello"),Arrays.asList("app","greeting"),0,
     new byte[][]{entry(0,3,0),null},malformed,0,0);
   Arsc.MergeResult mb=Arsc.mergeTables(base,bad);
   assertTrue(mb.data==null&&mb.conflicts.toString().contains("畸形"),"畸形拒绝 "+mb.conflicts);
  });
  test("lastPublic零保持+append public key扩界+type取max",()->{
   byte[] s0=arsc(Arrays.asList("Hello","World"),Arrays.asList("app","extra"),0,
     new byte[][]{entry(0,3,0),entry(1,3,1)},null,0,0);
   Arsc.MergeResult m0=Arsc.mergeTables(base,s0);
   assertTrue(m0.data!=null&&m0.headerChanged==0,"两边0保持0 "+m0.notes);
   byte[] b1=arsc(Arrays.asList("Hello"),Arrays.asList("app","greeting"),0,
     new byte[][]{entry(0,3,0),null},null,0,2); // v4416: base两key均public,无拖带扩界
   byte[] s1=arsc(Arrays.asList("Hello","World"),Arrays.asList("app","extra"),0,
     new byte[][]{entry(0,3,0),entry(1,3,1)},null,1,2);
   Arsc.MergeResult m1=Arsc.mergeTables(b1,s1);
   assertTrue(m1.data!=null&&m1.headerChanged==2,"界扩计数 "+m1.conflicts+" "+m1.notes);
   // 合并后 key 池 app,greeting,extra，lastPublicKey 应为 3、type 为 1
   Arsc.MergeResult again=Arsc.mergeTables(m1.data,s1);
   assertTrue(again.headerChanged==0&&again.addedKeys==0,"重合并头全零");
   byte[] badBound=arsc(Arrays.asList("Hello"),Arrays.asList("app"),0,
     new byte[][]{entry(0,3,0)},null,0,5);
   assertTrue(Arsc.mergeTables(base,badBound).data==null,"lastPublic越界拒绝");
  });
  test("envMarkedPids假proc精确匹配排除僵尸",()->{
   File proc=Files.createTempDirectory("v4413proc").toFile();
   for(String pid:new String[]{"111","222","333"}){
     File d=new File(proc,pid);d.mkdirs();
     String env=pid.equals("111")?"A=1\0APK_SANDBOX_WORK=/sb/work\0"
       :pid.equals("222")?"APK_SANDBOX_WORK=/sb/work2\0"
       :"APK_SANDBOX_WORK=/sb/work\0";
     Files.write(new File(d,"environ").toPath(),env.getBytes(StandardCharsets.UTF_8));
     String stat=pid+" (sleep) "+(pid.equals("333")?"Z":"S")+" 1 1 1 0";
     Files.write(new File(d,"stat").toPath(),stat.getBytes(StandardCharsets.UTF_8));
   }
   List<Integer> marked=Sandbox.envMarkedPids(proc,"/sb/work");
   assertTrue(marked.equals(Collections.singletonList(111)),"标记扫描 "+marked);
  });
  test("沙箱setsid逃逸env标记拒绝提交",()->{
   if(!new File("/usr/bin/setsid").exists()&&!new File("/bin/setsid").exists()){
     System.out.println("SKIP setsid 不存在");return;}
   File ws=Files.createTempDirectory("v4413sb").toFile();
   Files.write(new File(ws,"a.txt").toPath(),"x".getBytes(StandardCharsets.UTF_8));
   Sandbox.Options o=new Sandbox.Options();o.id="sbtest1";o.timeoutMs=10000;
   Sandbox.Result r=Sandbox.run(ws,new File(ws,".sandbox"),
     "(setsid sleep 2 >/dev/null 2>&1 &); echo done",o);
   assertTrue(r.error!=null&&r.error.contains("后台"),
     "setsid逃逸应拒绝 error="+r.error+" report="+r.report);
  });
  test("沙箱覆盖trap后台env标记拒绝+wait不误拒",()->{
   File ws=Files.createTempDirectory("v4413sb2").toFile();
   Files.write(new File(ws,"a.txt").toPath(),"x".getBytes(StandardCharsets.UTF_8));
   Sandbox.Options o=new Sandbox.Options();o.id="sbtest2";o.timeoutMs=10000;
   Sandbox.Result r=Sandbox.run(ws,new File(ws,".sandbox"),
     "trap '' EXIT; sleep 2 >/dev/null 2>&1 & echo done",o);
   assertTrue(r.error!=null&&r.error.contains("后台"),
     "覆盖trap应拒绝 error="+r.error+" report="+r.report);
   File ws2=Files.createTempDirectory("v4413sb3").toFile();
   Files.write(new File(ws2,"a.txt").toPath(),"x".getBytes(StandardCharsets.UTF_8));
   Sandbox.Options o2=new Sandbox.Options();o2.id="sbtest3";o2.timeoutMs=10000;
   Sandbox.Result r2=Sandbox.run(ws2,new File(ws2,".sandbox"),
     "sleep 0.2 & wait; echo ok",o2);
   assertTrue(r2.error==null||r2.error.isEmpty(),
     "wait应正常 error="+r2.error+" report="+r2.report);
  });
  System.out.println("V4413JavaTest pass="+pass+" fail="+fail);
  if(fail>0)System.exit(1);
 }
}

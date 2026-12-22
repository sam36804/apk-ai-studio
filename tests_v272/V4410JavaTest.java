package com.lvmancang.apkaistudio;
import java.io.*;import java.nio.charset.StandardCharsets;import java.nio.file.Files;import java.util.*;
public class V4410JavaTest{
 static int pass=0,fail=0;interface Body{void run()throws Exception;}
 static void test(String n,Body b){try{b.run();pass++;System.out.println("PASS [v4410] "+n);}catch(Throwable e){fail++;System.out.println("FAIL [v4410] "+n+" :: "+e);}}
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
 // global pool, keys, one type chunk (lang config), spec count=keys size
 static byte[] arsc(List<String> global,List<String> keys,int lang,byte[][] es)throws Exception{
  byte[] gp=pool(global),tp=pool(Arrays.asList("string")),kp=pool(keys);
  ByteArrayOutputStream spec=new ByteArrayOutputStream();put16(spec,0x202);put16(spec,16);put32(spec,16+keys.size()*4);
  spec.write(1);spec.write(0);put16(spec,0);put32(spec,keys.size());for(int i=0;i<keys.size();i++)put32(spec,0);
  byte[] tc=typeChunk(lang,es);
  int pkgHeader=288,typeOff=pkgHeader,keyOff=typeOff+tp.length,specOff=keyOff+kp.length,tcOff=specOff+spec.size();
  int pkgSize=tcOff+tc.length;ByteArrayOutputStream pkg=new ByteArrayOutputStream();
  put16(pkg,0x200);put16(pkg,pkgHeader);put32(pkg,pkgSize);put32(pkg,0x7f);
  String name="com.example";for(int i=0;i<128;i++)put16(pkg,i<name.length()?name.charAt(i):0);
  put32(pkg,typeOff);put32(pkg,0);put32(pkg,keyOff);put32(pkg,0);put32(pkg,0);
  pkg.write(tp);pkg.write(kp);pkg.write(spec.toByteArray());pkg.write(tc);
  int total=12+gp.length+pkg.size();ByteArrayOutputStream o=new ByteArrayOutputStream();
  put16(o,2);put16(o,12);put32(o,total);put32(o,1);o.write(gp);o.write(pkg.toByteArray());return o.toByteArray();}
 static String val(byte[] d,String key,int cfg){for(Arsc.StringEntry e:Arsc.listStringEntries(d,100))
  if(e.key.equals(key)&&e.configIndex==cfg)return e.value;return null;}
 public static void main(String[] a)throws Exception{
  // base: default config app=Hello, greeting 缺失; split: zh config app=你好 greeting=世界(新key)
  byte[] base=arsc(Arrays.asList("Hello"),Arrays.asList("app","greeting"),0,
    new byte[][]{entry(0,3,0),null});
  byte[] splitZh=arsc(Arrays.asList("你好","世界"),Arrays.asList("app","greeting"),0x687a,
    new byte[][]{entry(0,3,0),entry(1,3,1)});
  test("arsc真合并新config整块并入",()->{
   Arsc.MergeResult r=Arsc.mergeTables(base,splitZh);
   assertTrue(r.data!=null,"应合并成功 "+r.conflicts);
   assertTrue(r.addedTypeChunks==1&&r.addedEntries==2,"计数 "+r.notes);
   assertTrue("Hello".equals(val(r.data,"app",0)),"base app="+val(r.data,"app",0));
   assertTrue("你好".equals(val(r.data,"app",1)),"zh app="+val(r.data,"app",1));
   assertTrue("世界".equals(val(r.data,"greeting",1)),"zh greeting="+val(r.data,"greeting",1));
   assertTrue(Arsc.checkConsistency(r.data).ok,"一致性");
   Arsc.MergeResult again=Arsc.mergeTables(r.data,splitZh);
   assertTrue(again.data!=null&&again.addedEntries==0&&again.addedTypeChunks==0,"幂等再合并 "+again.notes+" "+again.conflicts);
  });
  test("arsc同config补缺失条目+相同记identical",()->{
   byte[] splitSame=arsc(Arrays.asList("Hello","World"),Arrays.asList("app","greeting"),0,
     new byte[][]{entry(0,3,0),entry(1,3,1)});
   Arsc.MergeResult r=Arsc.mergeTables(base,splitSame);
   assertTrue(r.data!=null,"应成功 "+r.conflicts);
   assertTrue(r.addedEntries==1&&r.identicalEntries==1,"计数 added="+r.addedEntries+" ident="+r.identicalEntries);
   assertTrue("World".equals(val(r.data,"greeting",0)),"greeting="+val(r.data,"greeting",0));
  });
  test("arsc同条目不同值冲突不产出",()->{
   byte[] splitConflict=arsc(Arrays.asList("Other"),Arrays.asList("app","greeting"),0,
     new byte[][]{entry(0,3,0),null});
   Arsc.MergeResult r=Arsc.mergeTables(base,splitConflict);
   assertTrue(r.data==null&&!r.conflicts.isEmpty(),"应冲突拒绝 "+r.notes);
  });
  test("SplitMerge arsc真合并+verify包含判据",()->{
   File ws=Files.createTempDirectory("v4410ws").toFile();
   new File(ws,"_splits/split_zh").mkdirs();
   Files.write(new File(ws,"resources.arsc").toPath(),base);
   Files.write(new File(ws,"_splits/split_zh/resources.arsc").toPath(),splitZh);
   // verify 前:未合并应报缺失
   List<String> before=SplitMerge.verify(ws);
   assertTrue(before.toString().contains("resources.arsc"),"未合并 verify 应报 "+before);
   SplitMerge.Result r=SplitMerge.merge(ws,Collections.singletonList(new File(ws,"_splits/split_zh")));
   assertTrue(r.conflicts==0,"无冲突 "+r.conflictList);
   assertTrue(r.mergedArsc.size()==1,"mergedArsc 明细 "+r.mergedArsc);
   byte[] merged=Files.readAllBytes(new File(ws,"resources.arsc").toPath());
   assertTrue("你好".equals(val(merged,"app",1)),"工作区 zh app");
   List<String> after=SplitMerge.verify(ws);
   assertTrue(!after.toString().contains("resources.arsc"),"合并后 verify 不应报 arsc "+after);
  });
  test("沙箱argv trap接生产形态+引号",()->{
   String[] out=Sandbox.wrapArgvTrap(new String[]{"/bin/setsid","su","-c","echo hi"},"TRAP;");
   assertTrue(out!=null&&out[3].equals("TRAP;echo hi"),"setsid/su -c 应接 trap");
   assertTrue(Sandbox.wrapArgvTrap(new String[]{"ls","-la"},"T")==null,"非shell返回null");
   // trapQuote 真跑 sh:路径含空格与单引号
   File dir=Files.createTempDirectory("v4410 trap's").toFile();
   File bg=new File(dir,".bgjobs");
   String script=Sandbox.trapPrefixFor(bg.getAbsolutePath())+"sleep 0.2 & wait";
   Process p=new ProcessBuilder("sh","-c",script).start();
   assertTrue(p.waitFor()==0,"sh exit");
   assertTrue(bg.isFile(),"trap 应写 .bgjobs 路径="+bg);
  });
  test("沙箱argv后台进程被trap登记拒绝提交",()->{
   File ws=Files.createTempDirectory("v4410sb").toFile();
   Files.write(new File(ws,"a.txt").toPath(),"x".getBytes(StandardCharsets.UTF_8));
   Sandbox.Options o=new Sandbox.Options();
   o.argv=new String[]{"sh","-c","sleep 3 & echo done"};
   o.timeoutMs=10000;
   Sandbox.Result r=Sandbox.run(ws,new File(ws,".sandbox"),"ignored",o);
   assertTrue(r.error.contains("后台"),"后台未确认应拒绝 error="+r.error+" report="+r.report);
  });
  System.out.println("V4410JavaTest pass="+pass+" fail="+fail);
  if(fail>0)System.exit(1);
 }
}

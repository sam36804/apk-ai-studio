package com.lvmancang.apkaistudio;
import java.io.*;import java.nio.charset.StandardCharsets;import java.nio.file.Files;import java.util.*;
public class V4411JavaTest{
 static int pass=0,fail=0;interface Body{void run()throws Exception;}
 static void test(String n,Body b){try{b.run();pass++;System.out.println("PASS [v4411] "+n);}catch(Throwable e){fail++;System.out.println("FAIL [v4411] "+n+" :: "+e);}}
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
  byte[] base=arsc(Arrays.asList("Hello"),Arrays.asList("app","greeting"),0,
    new byte[][]{entry(0,3,0),null});
  test("root形态trap进内层sh后台拒绝提交",()->{
   File ws=Files.createTempDirectory("v4411sb").toFile();
   Files.write(new File(ws,"a.txt").toPath(),"x".getBytes(StandardCharsets.UTF_8));
   File sandboxRoot=new File(ws,".sandbox");
   // Sandbox.run 的 id 默认? 查 Options 默认 id 生成，tmp 路径需与 MainActivity 一致：
   // 这里直接用 opt.id 固定，sandboxDir=sandboxRoot/id
   Sandbox.Options o=new Sandbox.Options();o.id="sbtest1";o.timeoutMs=10000;
   File sandboxDir=new File(sandboxRoot,"sbtest1");
   String script=Sandbox.wrapRootCommand("sleep 3 & echo done",
     new File(sandboxDir,"work"),new File(sandboxDir,"home"),new File(sandboxDir,"tmp"),
     Sandbox.trapPrefixFor(new File(sandboxDir,"tmp/.bgjobs").getAbsolutePath()));
   o.argv=new String[]{"sh","-c",script};
   Sandbox.Result r=Sandbox.run(ws,sandboxRoot,"ignored",o);
   assertTrue(r.error.contains("后台"),"root形态后台应拒绝 error="+r.error+" report="+r.report);
  });
  test("root形态wait正常不误拒",()->{
   File ws=Files.createTempDirectory("v4411sb2").toFile();
   Files.write(new File(ws,"a.txt").toPath(),"x".getBytes(StandardCharsets.UTF_8));
   File sandboxRoot=new File(ws,".sandbox");
   Sandbox.Options o=new Sandbox.Options();o.id="sbtest2";o.timeoutMs=10000;
   File sandboxDir=new File(sandboxRoot,"sbtest2");
   String script=Sandbox.wrapRootCommand("sleep 0.2 & wait; echo ok",
     new File(sandboxDir,"work"),new File(sandboxDir,"home"),new File(sandboxDir,"tmp"),
     Sandbox.trapPrefixFor(new File(sandboxDir,"tmp/.bgjobs").getAbsolutePath()));
   o.argv=new String[]{"sh","-c",script};
   Sandbox.Result r=Sandbox.run(ws,sandboxRoot,"ignored",o);
   assertTrue(r.error==null||r.error.isEmpty(),"wait应正常 error="+r.error+" report="+r.report);
  });
  test("verify漏项全局串spec未并入报缺失",()->{
   // split 同条目但多未引用全局串
   byte[] splitExtra=arsc(Arrays.asList("Hello","Extra"),Arrays.asList("app","greeting"),0,
     new byte[][]{entry(0,3,0),null});
   Arsc.MergeResult mr=Arsc.mergeTables(base,splitExtra);
   assertTrue(mr.data!=null&&mr.addedGlobalStrings==1&&mr.addedEntries==0,"计数 "+mr.notes);
   File ws=Files.createTempDirectory("v4411ws").toFile();
   new File(ws,"_splits/s1").mkdirs();
   Files.write(new File(ws,"resources.arsc").toPath(),base);
   Files.write(new File(ws,"_splits/s1/resources.arsc").toPath(),splitExtra);
   List<String> before=SplitMerge.verify(ws);
   assertTrue(before.toString().contains("resources.arsc"),"未并入全局串 verify 应报 "+before);
   SplitMerge.Result r=SplitMerge.merge(ws,Collections.singletonList(new File(ws,"_splits/s1")));
   assertTrue(r.conflicts==0,"合并无冲突 "+r.conflictList);
   List<String> after=SplitMerge.verify(ws);
   assertTrue(!after.toString().contains("resources.arsc"),"合并后不应报 "+after);
   // 重合并 identical 不计 copied
   SplitMerge.Result r2=SplitMerge.merge(ws,Collections.singletonList(new File(ws,"_splits/s1")));
   assertTrue(r2.copied==0&&r2.identical>=1,"重合并应 identical copied="+r2.copied+" ident="+r2.identical);
  });
  test("arsc目标链接冲突不中断",()->{
   byte[] splitZh=arsc(Arrays.asList("你好"),Arrays.asList("app","greeting"),0x687a,
     new byte[][]{entry(0,3,0),null});
   File ws=Files.createTempDirectory("v4411link").toFile();
   new File(ws,"_splits/s1").mkdirs();
   File real=new File(ws,"real.arsc");Files.write(real.toPath(),base);
   Files.createSymbolicLink(new File(ws,"resources.arsc").toPath(),real.toPath());
   Files.write(new File(ws,"_splits/s1/resources.arsc").toPath(),splitZh);
   SplitMerge.Result r=SplitMerge.merge(ws,Collections.singletonList(new File(ws,"_splits/s1")));
   assertTrue(r.conflicts>=1,"链接目标应冲突 "+r.conflictList);
   assertTrue(Arrays.equals(Files.readAllBytes(real.toPath()),base),"链接目标文件不应被写穿");
  });

  test("跨config key名不一致冲突+trailing拒绝",()->{
   byte[] splitKey=arsc(Arrays.asList("你好"),Arrays.asList("other","greeting"),0x687a,
     new byte[][]{entry(0,3,0),null});
   Arsc.MergeResult r=Arsc.mergeTables(base,splitKey);
   assertTrue(r.data==null&&r.conflicts.toString().contains("key"),"key不一致应冲突 "+r.conflicts);
   byte[] trailing=Arrays.copyOf(splitKey,splitKey.length+4);
   // 用同key的split测trailing
   byte[] splitOk=arsc(Arrays.asList("你好"),Arrays.asList("app","greeting"),0x687a,
     new byte[][]{entry(0,3,0),null});
   byte[] trail2=Arrays.copyOf(splitOk,splitOk.length+4);
   Arsc.MergeResult r2=Arsc.mergeTables(base,trail2);
   assertTrue(r2.data==null&&r2.conflicts.toString().contains("trailing"),"trailing应拒绝 "+r2.conflicts);
  });
  System.out.println("V4411JavaTest pass="+pass+" fail="+fail);
  if(fail>0)System.exit(1);
 }
}

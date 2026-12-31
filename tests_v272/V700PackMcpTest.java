package com.lvmancang.apkaistudio;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
public class V700PackMcpTest{
 static int pass=0,fail=0;interface Body{void run()throws Exception;}
 static void test(String n,Body b){try{b.run();pass++;System.out.println("PASS [v700] "+n);}catch(Throwable e){fail++;System.out.println("FAIL [v700] "+n+" :: "+e);}}
 static void ok(boolean c,String m){if(!c)throw new AssertionError(m);}
 public static void main(String[] a)throws Exception{
  long now=System.currentTimeMillis();
  test("pack已接入且缺workspace拒绝",()->{
   ok(HeavyIsolation.executorSupported("pack"),"pack supported");
   ok(HeavyIsolation.executorSupported("repack"),"repack alias");
   try{HeavyJob.execute("pack",Arrays.asList(new File("x.dex")),new HashMap<String,String>(),0,0);
    throw new AssertionError("应拒绝");}
   catch(IllegalArgumentException e){ok(e.getMessage().contains("workspace"),"明示workspace");}
  });
  test("pack真压缩未签名产物哈希明示",()->{
   String fx=System.getenv("FIXTURE_APK");
   File fixture=new File(fx==null||fx.isEmpty()?"output/APK_AI工坊_v7.5.0.apk":fx);
   ok(fixture.isFile(),"夹具存在 "+fixture);
   File ws=Files.createTempDirectory("v700pack").toFile();
   try(ZipFile z=new ZipFile(fixture)){
    for(String name:new String[]{"AndroidManifest.xml","classes.dex"}){
     ZipEntry e=z.getEntry(name);ok(e!=null,name+"在夹具");
     try(InputStream in=z.getInputStream(e)){
      Files.copy(in,new File(ws,name).toPath());}
    }
   }
   Map<String,String> p=new HashMap<String,String>();
   p.put("workspace",ws.getAbsolutePath());
   String r=HeavyJob.execute("pack",Arrays.asList(new File(ws,"classes.dex")),p,0,0);
   ok(r.contains("未签名产物=")&&r.contains("sha256=")&&r.contains("不可直接安装"),"报告明示未签名: "+r);
   File[] outs=new File(ws,"out").listFiles();
   ok(outs!=null&&outs.length==1&&outs[0].length()>0,"产物落盘");
   try(ZipFile z=new ZipFile(outs[0])){
    ok(z.getEntry("AndroidManifest.xml")!=null&&z.getEntry("classes.dex")!=null,"产物含manifest+dex");}
  });
  test("Seen满额fail-closed不淘汰",()->{
   McpRemote.Seen s=new McpRemote.Seen(null,now);
   for(int i=0;i<McpRemote.Seen.MAX_ENTRIES;i++)
    ok(s.add("req"+String.format("%08d",i),now),"fill "+i);
   ok(!s.add("newreq123456",now),"满额拒绝新ID");
   ok(s.contains("req00000000",now+1000),"最早ID未被淘汰防重放");
   ok(s.add("newreq123456",now+McpRemote.Seen.WINDOW_MS+1),"窗口过期后恢复");
  });
  System.out.println("V700 "+pass+" PASS "+fail+" FAIL");
  if(fail>0)System.exit(1);
 }
}

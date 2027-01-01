package com.lvmancang.apkaistudio;
import java.io.*;
import java.nio.file.*;
import java.util.*;
public class V660ReviewFixTest{
 static int pass=0,fail=0;interface Body{void run()throws Exception;}
 static void test(String n,Body b){try{b.run();pass++;System.out.println("PASS [v660] "+n);}catch(Throwable e){fail++;System.out.println("FAIL [v660] "+n+" :: "+e);}}
 static void ok(boolean c,String m){if(!c)throw new AssertionError(m);}
 public static void main(String[] a){
  test("Heavy结果空白error拒绝",()->{
   ok(HeavyIsolation.validateResult("v=1\ntaskId=t\nstatus=FAILED\nerror=   \n","t").startsWith("ERROR"),"空白error");
  });
  test("HookDebug数值与单引号脱敏",()->{
   String r=HookDebug.redact("{\"token\":123456,'password':'abc','ok':1}");
   ok(!r.contains("123456")&&!r.contains("abc"),"数值/单引号打码: "+r);
  });
  test("PluginTemplate属性序与TARGET空格",()->{
   Map<String,String> f=new LinkedHashMap<String,String>(PluginTemplate.generate("com.example.plugin","com.target.app","P","MainHook"));
   String mf=f.get("AndroidManifest.xml");
   f.put("AndroidManifest.xml",mf.replace("android:name=\"xposedmodule\" android:value=\"true\"","android:value=\"true\" android:name=\"xposedmodule\""));
   String key="src/com/example/plugin/MainHook.java";
   f.put(key,f.get(key).replace("TARGET=\"com.target.app\"","TARGET = \"com.target.app\""));
   ok(PluginTemplate.validate(f,"com.example.plugin","com.target.app","MainHook")==null,"属性序/TARGET空格通过: "+PluginTemplate.validate(f,"com.example.plugin","com.target.app","MainHook"));
  });
  test("Smali catch try标签未定义检出",()->{
   String smali=".class public LA;\n.super Ljava/lang/Object;\n"
    +".method public f()V\n .registers 1\n :try_start\n return-void\n :try_end\n"
    +" .catch Ljava/lang/Exception; {:try_start .. :missing_end} :try_end\n.end method\n";
   ok(SmaliEditor.validate(smali).toString().contains("missing_end"),"try标签检出: "+SmaliEditor.validate(smali));
  });
  test("HeavyJob结果落盘与状态复核",()->{
   File dir=Files.createTempDirectory("heavy660").toFile();
   ok(HeavyJob.status(dir,"job1").startsWith("PENDING"),"未落盘PENDING");
   HeavyJob.writeOutcome(dir,"job1","hello heavy",null,12);
   ok(HeavyJob.status(dir,"job1").startsWith("DONE"),"落盘DONE: "+HeavyJob.status(dir,"job1"));
   Files.write(new File(dir,"job1.out").toPath(),"tampered".getBytes("UTF-8"));
   ok(HeavyJob.status(dir,"job1").startsWith("ERROR"),"产物篡改拒绝");
   HeavyJob.writeOutcome(dir,"job2",null,"boom",3);
   ok(HeavyJob.status(dir,"job2").contains("不得报完成"),"失败明示");
  });
  test("HeavyJob未知类型不执行",()->{
   try{HeavyJob.execute("pack",Arrays.asList(new File("x.dex")),new HashMap<String,String>(),0,0);
    throw new AssertionError("应拒绝");}
   catch(IllegalArgumentException e){ok(e.getMessage().contains("未执行"),"明示未执行");}
  });
  test("版本6.6.0/code142/cap-29",()->{
   String core=new String(Files.readAllBytes(new File("app/web/core.js").toPath()),"UTF-8");
   String bs=new String(Files.readAllBytes(new File("build.sh").toPath()),"UTF-8");
   ok(core.contains("APP_VERSION='9.0.11'")&&core.contains("CAPABILITY_VERSION='cap-48'"),"core版本");
   ok(bs.contains("VERSION_NAME:-9.0.11}")&&bs.contains("VERSION_CODE:-168}"),"build版本");
  });
  System.out.println("V660 "+pass+" PASS "+fail+" FAIL");
  if(fail>0)System.exit(1);
 }
}

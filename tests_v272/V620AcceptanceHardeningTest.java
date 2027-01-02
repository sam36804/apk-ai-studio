package com.lvmancang.apkaistudio;
import java.io.File;import java.nio.file.*;
public class V620AcceptanceHardeningTest{
 static int pass=0,fail=0;interface Body{void run()throws Exception;}
 static void test(String n,Body b){try{b.run();pass++;System.out.println("PASS [v620] "+n);}catch(Throwable e){fail++;System.out.println("FAIL [v620] "+n+" :: "+e);}}
 static void ok(boolean c,String m){if(!c)throw new AssertionError(m);}
 static String src(String p)throws Exception{return new String(Files.readAllBytes(new File(p).toPath()),"UTF-8");}
 static void write(File f,String s)throws Exception{f.getParentFile().mkdirs();Files.write(f.toPath(),s.getBytes("UTF-8"));}
 public static void main(String[] a){
  test("空证据不算证据且缺项PARTIAL",()->{
   File ws=Files.createTempDirectory("fa620").toFile();
   write(new File(ws,"build.sh"),"");new File(ws,"captures").mkdirs();
   write(new File(ws,"plugins"),"x");write(new File(ws,"x_report.md"),"");
   String r=FinalAcceptance.report(ws);
   ok(r.startsWith("PARTIAL"),"missing partial "+r);
   ok(r.contains("A 工程/构建文档: 无证据"),"empty build.sh "+r);
   ok(r.contains("E 抓包证据: 无证据")&&r.contains("F 插件证据: 无证据"),"empty dir/file "+r);
   ok(r.contains("G 交付报告: 无证据"),"empty report "+r);
  });
  test("父目录符号链接越界拒绝",()->{
   File ws=Files.createTempDirectory("fa620b").toFile();
   File out=Files.createTempDirectory("fa620o").toFile();
   write(new File(out,"project.json"),"{\"schemaVersion\":1,\"name\":\"secret\"}");
   Files.createSymbolicLink(new File(ws,".ai").toPath(),out.toPath());
   String r=FinalAcceptance.report(ws);
   ok(r.contains("C AI自主开发证据: 无证据")&&!r.contains("secret"),"parent symlink "+r);
   ok(Workbench.report(ws).startsWith("PARTIAL"),"wb partial symlink");
  });
  test("空历史非对象清单0字节APK与路径净化",()->{
   File ws=Files.createTempDirectory("wb620").toFile();
   write(new File(ws,".ai/project.json"),"[1,2]");
   write(new File(ws,".ai/build_history.json"),"\n");
   write(new File(ws,"out/bad\nOK: forged.apk"),"");
   String r=Workbench.report(ws);
   ok(r.startsWith("PARTIAL")&&r.contains("不是 JSON 对象")&&r.contains("0 条记录"),"failclosed "+r);
   ok(!r.contains("\nOK: forged"),"apk path sanitized "+r);
  });
  test("版本6.6.0/code142/cap-28/69工具",()->{
   ok(ToolSpecs.ALL.size()==70,"spec 70");
   ok(src("app/web/core.js").contains("APP_VERSION='10.0.0'")&&src("app/web/core.js").contains("CAPABILITY_VERSION='cap-48'"),"core");
   ok(src("build.sh").contains("VERSION_NAME:-10.0.0}")&&src("build.sh").contains("VERSION_CODE:-186}"),"build");
   ok(src("README.md").startsWith("## v10.0.0"),"readme");
  });
  System.out.println("V620 "+pass+" PASS "+fail+" FAIL");if(fail>0)System.exit(1);
 }
}

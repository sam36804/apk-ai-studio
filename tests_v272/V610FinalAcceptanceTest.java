package com.lvmancang.apkaistudio;
import java.io.File;import java.nio.file.*;import java.util.*;
public class V610FinalAcceptanceTest{
 static int pass=0,fail=0;interface Body{void run()throws Exception;}
 static void test(String n,Body b){try{b.run();pass++;System.out.println("PASS [v610] "+n);}catch(Throwable e){fail++;System.out.println("FAIL [v610] "+n+" :: "+e);}}
 static void ok(boolean c,String m){if(!c)throw new AssertionError(m);}
 static String src(String p)throws Exception{return new String(Files.readAllBytes(new File(p).toPath()),"UTF-8");}
 static void write(File f,String s)throws Exception{f.getParentFile().mkdirs();Files.write(f.toPath(),s.getBytes("UTF-8"));}
 public static void main(String[] a){
  test("工作台假OK与越界证据修复",()->{
   File ws=Files.createTempDirectory("wb610").toFile();
   write(new File(ws,".ai/project.json"),"{\"schemaVersion\":1.5,\"name\":\"x\"}");
   ok(Workbench.report(ws).contains("缺 schemaVersion"),"1.5 not 1");
   write(new File(ws,".ai/project.json"),"{\"schemaVersion\":1,\"schemaVersion\":1,\"name\":\"x\"}");
   ok(Workbench.report(ws).contains("关键字段重复"),"dup fields");
   write(new File(ws,".ai/project.json"),"{\"schemaVersion\":1,\"name\":\"a\\nOK: forged\"}");
   String r=Workbench.report(ws);ok(!r.contains("\nOK: forged"),"newline sanitized "+r);
   write(new File(ws,".ai/build_history.json"),"{\"sha256\":\"abc\"}\n");
   ok(Workbench.report(ws).contains("损坏"),"short sha corrupt");
   for(int i=0;i<11;i++)write(new File(ws,"out/a"+i+".apk"),"x");
   ok(Workbench.report(ws).startsWith("PARTIAL"),"unlisted apk partial");
   File outside=Files.createTempDirectory("wb610o").toFile();
   write(new File(outside,"project.json"),"{\"schemaVersion\":1,\"name\":\"secret\"}");
   Files.delete(new File(ws,".ai/project.json").toPath());
   Files.createSymbolicLink(new File(ws,".ai/project.json").toPath(),new File(outside,"project.json").toPath());
   String r2=Workbench.report(ws);ok(r2.contains("符号链接")&&!r2.contains("secret"),"symlink manifest rejected");
  });
  test("最终验收A-G不假通过",()->{
   File ws=Files.createTempDirectory("fa610").toFile();
   write(new File(ws,"build.sh"),"x");write(new File(ws,"out/app.apk"),"apk");
   String r=FinalAcceptance.report(ws);
   ok(r.contains("A 工程")&&r.contains("G 交付")&&r.contains("真机验证: 未验证"),"A-G "+r);
   ok(!r.contains("%")&&!r.contains("已通过）\n- 真机"),"no fake pass");
   ok(FinalAcceptance.report(new File(ws,"nope")).startsWith("ERROR"),"missing");
  });
  test("重定向纯查询+manifest收紧",()->{
   ok(CaptureNetwork.resolveRedirect("HTTPS://a.example.com/x/y","?q=1").equals("https://a.example.com/x/y?q=1"),"query only");
   ok(HookLifecycle.manifest("com.example.my-","1.0",137,137).startsWith("ERROR"),"trailing hyphen");
   ok(HookLifecycle.manifest("com.example.my-plugin","1.0-",137,137).startsWith("ERROR"),"empty suffix");
   ok(HookLifecycle.manifest("com.example.my-plugin","1.0-beta.1",137,137).startsWith("OK"),"valid suffix");
  });
  test("工具接线+版本6.6.0/code142/cap-28/69工具",()->{
   ok(ToolSpecs.ALL.size()==70&&ToolSpecs.ALL.containsKey("final_acceptance"),"spec 70");
   ok(src("app/web/core.js").contains("final_acceptance")&&src("app/web/core.js").contains("APP_VERSION='9.0.11'")
     &&src("app/web/core.js").contains("CAPABILITY_VERSION='cap-48'"),"core");
   ok(src("app/web/chat.js").contains("name:'final_acceptance'"),"chat");
   ok(src("build.sh").contains("VERSION_NAME:-9.0.11}")&&src("build.sh").contains("VERSION_CODE:-168}"),"build");
   ok(src("README.md").startsWith("## v9.0.11"),"readme top");
  });
  System.out.println("V610 "+pass+" PASS "+fail+" FAIL");if(fail>0)System.exit(1);
 }
}

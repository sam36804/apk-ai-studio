package com.lvmancang.apkaistudio;
import java.io.File;import java.nio.file.*;
public class V630FinalHardeningTest{
 static int pass=0,fail=0;interface Body{void run()throws Exception;}
 static void test(String n,Body b){try{b.run();pass++;System.out.println("PASS [v630] "+n);}catch(Throwable e){fail++;System.out.println("FAIL [v630] "+n+" :: "+e);}}
 static void ok(boolean c,String m){if(!c)throw new AssertionError(m);}
 static String src(String p)throws Exception{return new String(Files.readAllBytes(new File(p).toPath()),"UTF-8");}
 static void write(File f,String s)throws Exception{f.getParentFile().mkdirs();Files.write(f.toPath(),s.getBytes("UTF-8"));}
 static String hex64(){StringBuilder b=new StringBuilder();for(int i=0;i<64;i++)b.append('a');return b.toString();}
 public static void main(String[] a){
  test("嵌套空目录与0字节APK不算证据",()->{
   File ws=Files.createTempDirectory("fa630").toFile();
   new File(ws,"captures/empty/sub").mkdirs();
   new File(ws,"plugins/empty").mkdirs();
   write(new File(ws,"out/x.apk"),"");
   String r=FinalAcceptance.report(ws);
   ok(r.startsWith("PARTIAL"),"partial "+r);
   ok(r.contains("D APK分析修改交付物: 无证据"),"0byte apk "+r);
   ok(r.contains("E 抓包证据: 无证据")&&r.contains("F 插件证据: 无证据"),"nested empty "+r);
   ok(r.contains("0 字节空文件"),"wb empty apk note "+r);
   // 非空后转有证据（路径名含误伤子串也不影响直查）
   write(new File(ws,"out/交付物 APK: 0 个.apk"),"PKxx");
   write(new File(ws,"captures/a/b.json"),"{}");
   String r2=FinalAcceptance.report(ws);
   ok(r2.contains("D APK分析修改交付物: 有文件证据"),"real apk "+r2);
   ok(r2.contains("E 抓包证据: 有文件证据"),"real capture "+r2);
  });
  test("清单严格JSON重复inputSha256与溢出不崩",()->{
   File ws=Files.createTempDirectory("wb630").toFile();
   write(new File(ws,".ai/project.json"),
     "{\"schemaVersion\":99999999999999999999,\"name\":\"x\"}");
   String r=Workbench.report(ws);
   ok(r.startsWith("PARTIAL")&&r.contains("schemaVersion="),"overflow no crash "+r);
   write(new File(ws,".ai/project.json"),
     "{\"schemaVersion\":1,\"name\":\"x\",\"inputSha256\":\""+hex64()+"\",\"inputSha256\":\""+hex64()+"\"}");
   ok(Workbench.report(ws).contains("关键字段重复"),"dup inputSha256");
   write(new File(ws,".ai/project.json"),
     "{\"schemaVersion\":1,\"name\":\"x\",} trailing");
   ok(Workbench.report(ws).contains("不是 JSON 对象"),"trailing garbage/comma");
   write(new File(ws,".ai/project.json"),
     "{\"schemaVersion\":1,\"name\":\"x\",\"inputSha256\":\""+hex64()+"\"}");
   ok(Workbench.report(ws).contains("项目模型: OK"),"valid manifest");
  });
  test("构建历史严格JSON与sha重复判损坏空中心空快照不计数",()->{
   File ws=Files.createTempDirectory("wb630b").toFile();
   write(new File(ws,".ai/build_history.json"),
     "{\"sha256\":\""+hex64()+"\",\"sha256\":\""+hex64()+"\"}\n");
   String r=Workbench.report(ws);
   ok(r.startsWith("PARTIAL")&&r.contains("损坏"),"dup sha history "+r);
   write(new File(ws,"captures/empty.har"),"");
   new File(ws,".snapshots/s1").mkdirs();
   String r2=Workbench.report(ws);
   ok(r2.contains("抓包分析中心: 无证据"),"empty center file "+r2);
   ok(r2.contains("快照 0 个"),"empty snapshot "+r2);
  });
  test("版本6.6.0/code142/cap-28/69工具",()->{
   ok(ToolSpecs.ALL.size()==70,"spec 70");
   ok(src("app/web/core.js").contains("APP_VERSION='10.0.0'")&&src("app/web/core.js").contains("CAPABILITY_VERSION='cap-48'"),"core");
   ok(src("build.sh").contains("VERSION_NAME:-10.0.0}")&&src("build.sh").contains("VERSION_CODE:-186}"),"build");
   ok(src("README.md").startsWith("## v10.0.0"),"readme");
  });
  System.out.println("V630 "+pass+" PASS "+fail+" FAIL");if(fail>0)System.exit(1);
 }
}

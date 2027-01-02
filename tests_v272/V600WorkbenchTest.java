package com.lvmancang.apkaistudio;
import java.io.File;import java.nio.file.*;import java.util.*;
public class V600WorkbenchTest{
 static int pass=0,fail=0;interface Body{void run()throws Exception;}
 static void test(String n,Body b){try{b.run();pass++;System.out.println("PASS [v600] "+n);}catch(Throwable e){fail++;System.out.println("FAIL [v600] "+n+" :: "+e);}}
 static void ok(boolean c,String m){if(!c)throw new AssertionError(m);}
 static String src(String p)throws Exception{return new String(Files.readAllBytes(new File(p).toPath()),"UTF-8");}
 static void write(File f,String s)throws Exception{f.getParentFile().mkdirs();Files.write(f.toPath(),s.getBytes("UTF-8"));}
 public static void main(String[] a){
  test("工作台五中心证据盘点不假完成",()->{
   File ws=Files.createTempDirectory("wb600").toFile();
   write(new File(ws,".ai/project.json"),"{\"schemaVersion\":1,\"name\":\"demo\",\"inputSha256\":\""+String.join("",Collections.nCopies(64,"a"))+"\"}");
   write(new File(ws,".ai/build_history.json"),"{\"sha256\":\"abc\"}\n损坏行\n");
   write(new File(ws,"classes.dex"),"dex");write(new File(ws,"smali/A.smali"),".class");
   write(new File(ws,"captures/c1.json"),"{}");write(new File(ws,"plugins/p1.json"),"{}");
   write(new File(ws,"out/app.apk"),"apk-bytes");
   write(new File(ws,".snapshots/s1/meta.json"),"{}");
   String r=Workbench.report(ws);
   ok(r.startsWith("PARTIAL"),"corrupt history partial "+r);
   ok(r.contains("AI开发中心: 有证据")&&r.contains("抓包分析中心: 有证据")
     &&r.contains("插件开发中心: 有证据")&&r.contains("APK分析中心: 有证据")
     &&r.contains("APK修改中心: 有证据"),"five centers "+r);
   ok(r.contains("文件证据≠功能成功")&&r.contains("sha256=")&&r.contains("快照 1 个"),"caliber "+r);
   ok(!r.contains("%"),"no fake percent "+r);
   File empty=Files.createTempDirectory("wb600e").toFile();
   String r2=Workbench.report(empty);
   ok(r2.contains("无证据（未验证，不等于未做）")&&r2.contains("旧项目未迁移"),"empty unverified "+r2);
   ok(Workbench.report(new File(ws,"nope")).startsWith("ERROR"),"missing ws");
   write(new File(ws,".ai/project.json"),"{\"schemaVersion\":2,\"name\":\"x\"}");
   ok(Workbench.report(ws).contains("只认 1"),"schema fail closed");
  });
  test("Hook自报不报生效+manifest合法放宽",()->{
   String v=HookLifecycle.validate("CONFIG_SAVED,INSTALLED,LOADED,HOOK_REGISTERED,TARGET_HIT,BEHAVIOR_VERIFIED",1);
   ok(v.startsWith("声明一致（未独立验证）")&&v.contains("不得据此宣称"),"declaration only "+v);
   ok(HookLifecycle.manifest("com.example.my-plugin","1.0.0.1",136,136).startsWith("OK"),"hyphen+4part");
   ok(HookLifecycle.manifest("com.example.plugin2","1.0-beta",136,136).startsWith("OK"),"suffix");
   ok(HookLifecycle.manifest("Com.example.plugin","1.0",136,136).startsWith("ERROR"),"uppercase still reject");
  });
  test("抓包重定向相对解析+非法状态+敏感头最长匹配",()->{
   String j="{\"schemaVersion\":1,\"entries\":["
    +"{\"url\":\"https://a.example.com/x/y\",\"host\":\"a.example.com\",\"path\":\"/x/y\",\"method\":\"GET\",\"status\":302,\"redirectUrl\":\"z\",\"durationMs\":10,\"headerNames\":[\"X-Refresh-Token\"]},"
    +"{\"url\":\"https://a.example.com/x/z\",\"host\":\"a.example.com\",\"path\":\"/x/z\",\"method\":\"GET\",\"status\":302,\"redirectUrl\":\"//a.example.com/w\",\"durationMs\":10},"
    +"{\"url\":\"https://a.example.com/w\",\"host\":\"a.example.com\",\"path\":\"/w\",\"method\":\"GET\",\"status\":999,\"durationMs\":10},"
    +"{\"url\":\"https://a.example.com/v\",\"host\":\"a.example.com\",\"path\":\"/v\",\"method\":\"GET\",\"status\":200,\"durationMs\":10}]}";
   String rep=CaptureNetwork.report(CaptureBlock.importCapture(j,"personal","",""));
   ok(rep.contains("链可确认）2"),"relative+proto-relative chain "+rep);
   ok(rep.contains("非法状态码 1")&&rep.contains("错误率 0.0%"),"invalid status "+rep);
   ok(rep.contains("refresh_token×1条")&&!rep.contains(" token×"),"header longest only "+rep);
   ok(CaptureNetwork.resolveRedirect("https://a.example.com/x/y","../z").equals("https://a.example.com/z"),"dotdot");
  });
  test("工具接线+版本6.6.0/code142/cap-28/69工具",()->{
   ok(ToolSpecs.ALL.size()==70&&ToolSpecs.ALL.containsKey("workbench_report"),"spec 70");
   ok(src("app/web/core.js").contains("workbench_report")&&src("app/web/core.js").contains("APP_VERSION='10.0.0'")
     &&src("app/web/core.js").contains("CAPABILITY_VERSION='cap-48'"),"core");
   ok(src("app/web/chat.js").contains("name:'workbench_report'")&&src("app/web/chat.js").contains("Number.isInteger(args.hits)"),"chat");
   ok(src("build.sh").contains("VERSION_NAME:-10.0.0}")&&src("build.sh").contains("VERSION_CODE:-186}"),"build");
   ok(src("README.md").startsWith("## v10.0.0"),"readme top");
  });
  System.out.println("V600 "+pass+" PASS "+fail+" FAIL");if(fail>0)System.exit(1);
 }
}

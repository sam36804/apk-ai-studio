package com.lvmancang.apkaistudio;
import java.io.File;import java.nio.file.*;import java.util.*;
public class V590HookLifecycleTest{
 static int pass=0,fail=0;interface Body{void run()throws Exception;}
 static void test(String n,Body b){try{b.run();pass++;System.out.println("PASS [v590] "+n);}catch(Throwable e){fail++;System.out.println("FAIL [v590] "+n+" :: "+e);}}
 static void ok(boolean c,String m){if(!c)throw new AssertionError(m);}
 static String src(String p)throws Exception{return new String(Files.readAllBytes(new File(p).toPath()),"UTF-8");}
 public static void main(String[] a){
  test("Hook生命周期不假生效",()->{
   ok(HookLifecycle.validate("CONFIG_SAVED",0).contains("不等于"),"config only");
   ok(HookLifecycle.validate("CONFIG_SAVED,HOOK_REGISTERED",0).startsWith("ERROR"),"skip");
   ok(HookLifecycle.validate("CONFIG_SAVED,INSTALLED,LOADED,HOOK_REGISTERED,TARGET_HIT",0).startsWith("ERROR"),"hit0");
   ok(HookLifecycle.validate("CONFIG_SAVED,INSTALLED,LOADED,HOOK_REGISTERED,TARGET_HIT,BEHAVIOR_VERIFIED",3).startsWith("声明一致（未独立验证）"),"verified declaration only (v6.0 caliber)");
   ok(HookLifecycle.manifest("com.example.plugin","1.0",135,135).startsWith("OK"),"manifest");
   ok(HookLifecycle.manifest("com.example.plugin","1.0",136,135).startsWith("ERROR"),"incompat");
  });
  test("抓包报告误判修复",()->{
   String j="{\"schemaVersion\":1,\"entries\":[{\"url\":\"https://a.example.com/x\",\"host\":\"a.example.com\",\"path\":\"/x\",\"method\":\"GET\",\"status\":302,\"redirectUrl\":\"/y\",\"durationMs\":10,\"requestBody\":\"{\\\"accessToken\\\":\\\"SECRET\\\"}\",\"headerNames\":[\"X-Api-Key\"]},{\"url\":\"https://a.example.com/y\",\"host\":\"a.example.com\",\"path\":\"/y\",\"method\":\"GET\",\"status\":0,\"durationMs\":20}]}";
   CaptureBlock.ImportResult r=CaptureBlock.importCapture(j,"personal","","");
   String rep=CaptureNetwork.report(r);
   ok(rep.contains("链可确认）1"),"relative later redirect "+rep);
   ok(rep.contains("access_token")&&rep.contains("api_key"),"json camel+header suffix "+rep);
   ok(!rep.contains("SECRET"),"no value");
   ok(rep.contains("状态未知 1")&&rep.contains("错误率 0.0%"),"unknown status "+rep);
   // self redirect only: no later entry -> not chain
   String j2="{\"schemaVersion\":1,\"entries\":[{\"url\":\"https://a.example.com/x\",\"host\":\"a.example.com\",\"path\":\"/x\",\"method\":\"GET\",\"status\":302,\"redirectUrl\":\"https://a.example.com/x\",\"durationMs\":10}]}";
   ok(CaptureNetwork.report(CaptureBlock.importCapture(j2,"personal","","")).contains("链可确认）0"),"self not chain");
  });
  test("工具接线+版本（v6.6.0/code142 起）",()->{
   ok(src("app/src/com/lvmancang/apkaistudio/ToolSpecs.java").contains("hook_lifecycle"),"spec");
   ok(src("app/web/core.js").contains("hook_lifecycle")&&src("app/web/core.js").contains("APP_VERSION='9.0.11'"),"core");
   ok(src("app/web/chat.js").contains("name:'hook_lifecycle'"),"chat");
   ok(src("build.sh").contains("VERSION_NAME:-9.0.11}")&&src("build.sh").contains("VERSION_CODE:-168}"),"build");
  });
  System.out.println("V590 "+pass+" PASS "+fail+" FAIL");if(fail>0)System.exit(1);
 }
}

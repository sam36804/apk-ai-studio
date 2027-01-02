package com.lvmancang.apkaistudio;
import java.io.File;import java.nio.file.*;import java.util.*;
public class V580CaptureNetworkTest{
 static int pass=0,fail=0;interface Body{void run()throws Exception;}
 static void test(String n,Body b){try{b.run();pass++;System.out.println("PASS [v580] "+n);}catch(Throwable e){fail++;System.out.println("FAIL [v580] "+n+" :: "+e);}}
 static void ok(boolean c,String m){if(!c)throw new AssertionError(m);}
 static String src(String p)throws Exception{return new String(Files.readAllBytes(new File(p).toPath()),"UTF-8");}
 public static void main(String[] a){
  test("HAR耗时/重定向/mime解析+报告",()->{
   String har="{\"log\": {\"entries\": [{\"startedDateTime\": \"2026-01-01T00:00:00Z\", \"time\": 120, \"request\": {\"method\": \"GET\", \"url\": \"https://api.example.com/a?access_token=SECRET1\", \"headers\": [{\"name\": \"Authorization\", \"value\": \"Bearer SECRET2\"}]}, \"response\": {\"status\": 302, \"redirectURL\": \"https://api.example.com/b\", \"headers\": [], \"content\": {\"size\": 10, \"mimeType\": \"text/html\", \"text\": \"\"}}}, {\"time\": 300, \"request\": {\"method\": \"GET\", \"url\": \"https://api.example.com/b\", \"headers\": []}, \"response\": {\"status\": 200, \"headers\": [], \"content\": {\"size\": 99, \"mimeType\": \"application/json\", \"text\": \"{}\"}}}, {\"request\": {\"method\": \"POST\", \"url\": \"https://api.example.com/login\", \"headers\": [], \"postData\": {\"text\": \"phone=13800000000&password=SECRET3\"}}, \"response\": {\"status\": 500, \"headers\": [], \"content\": {\"text\": \"\"}}}]}}";
   CaptureBlock.ImportResult r=CaptureBlock.importCapture(har,"personal","","");
   ok(r.entries.get(0).durationMs==120&&r.entries.get(0).mimeType.equals("text/html"),"har fields");
   ok(r.entries.get(2).durationMs==-1,"unknown not zero");
   String rep=CaptureNetwork.report(r);
   ok(rep.contains("未知 1 条")&&rep.contains("p50=120"),rep);
   ok(rep.contains("链可确认）1"),rep);
   ok(rep.contains("access_token")&&rep.contains("password")&&rep.contains("phone"),rep);
   ok(!rep.contains("SECRET"),"no values leaked: "+rep);
  });
  test("重试嫌疑+multipart敏感名",()->{
   StringBuilder sb=new StringBuilder("{\"schemaVersion\":1,\"entries\":[");
   for(int i=0;i<3;i++){if(i>0)sb.append(",");
    sb.append("{\"url\":\"https://x.example.com/poll?ts=").append(i)
      .append("\",\"host\":\"x.example.com\",\"path\":\"/poll\",\"method\":\"GET\",\"status\":200,\"durationMs\":50}");}
   sb.append(",{\"url\":\"https://x.example.com/up\",\"host\":\"x.example.com\",\"path\":\"/up\",\"method\":\"POST\",\"status\":200,\"requestBody\":\"--b\\r\\nContent-Disposition: form-data; name=\\\"email\\\"\\r\\n\\r\\na@b.c\"}]}");
   CaptureBlock.ImportResult r=CaptureBlock.importCapture(sb.toString(),"personal","","");
   String rep=CaptureNetwork.report(r);
   ok(rep.contains("重试嫌疑: 1 组")&&rep.contains("仅嫌疑"),rep);
   ok(rep.contains("email"),rep);
  });
  test("事务回滚假成功修复",()->{
   ok(ModifyTransaction.validateSteps("PREPARE,SNAPSHOT,APPLY,READBACK,VALIDATE,COMMIT,ROLLED_BACK").startsWith("ERROR"),"rollback no fail");
   ok(ModifyTransaction.validateSteps("FAILED,ROLLED_BACK").startsWith("ERROR"),"fail first");
   ok(ModifyTransaction.validateSteps("PREPARE,FAILED,ROLLED_BACK,APPLY").startsWith("ERROR"),"after rollback");
   ok(ModifyTransaction.acceptance("ABC!").startsWith("ERROR"),"illegal layer");
   ok(ModifyTransaction.validateSteps("PREPARE,SNAPSHOT,APPLY,FAILED,ROLLED_BACK").contains("回滚"),"valid rollback");
  });
  test("工具接线+版本6.6.0/code142/cap-28",()->{
   ok(src("app/src/com/lvmancang/apkaistudio/ToolSpecs.java").contains("capture_report"),"spec");
   ok(src("app/web/core.js").contains("capture_report")&&src("app/web/core.js").contains("APP_VERSION='10.0.0'"),"core");
   ok(src("app/web/chat.js").contains("name:'capture_report'"),"chat");
   ok(src("build.sh").contains("VERSION_NAME:-10.0.0}")&&src("build.sh").contains("VERSION_CODE:-186}"),"build");
  });
  System.out.println("V580 "+pass+" PASS "+fail+" FAIL");if(fail>0)System.exit(1);
 }
}

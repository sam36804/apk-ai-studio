package com.lvmancang.apkaistudio;
import java.io.File;import java.nio.file.*;import java.util.*;import java.util.zip.*;
public class V570ModifyTxTest{
 static int pass=0,fail=0;interface Body{void run()throws Exception;}
 static void test(String n,Body b){try{b.run();pass++;System.out.println("PASS [v570] "+n);}catch(Throwable e){fail++;System.out.println("FAIL [v570] "+n+" :: "+e);}}
 static void assertTrue(boolean c,String m){if(!c)throw new AssertionError(m);}
 static String src(String p)throws Exception{return new String(Files.readAllBytes(new File(p).toPath()),"UTF-8");}
 public static void main(String[] a){
  test("事务六步/跳步/失败回滚",()->{
   assertTrue(ModifyTransaction.validateSteps("PREPARE,SNAPSHOT,APPLY,READBACK,VALIDATE,COMMIT").contains("完整"),"ok");
   assertTrue(ModifyTransaction.validateSteps("PREPARE,APPLY,COMMIT").startsWith("ERROR"),"skip");
   assertTrue(ModifyTransaction.validateSteps("PREPARE,SNAPSHOT,APPLY,FAILED").startsWith("ERROR"),"norollback");
   assertTrue(ModifyTransaction.validateSteps("PREPARE,SNAPSHOT,APPLY,FAILED,ROLLED_BACK").contains("回滚"),"rolled");
   assertTrue(ModifyTransaction.validateSteps("PREPARE,SNAPSHOT").contains("未完成"),"partial");
  });
  test("分层验收跳层拒绝",()->{
   assertTrue(ModifyTransaction.acceptance("ABC").contains("未验"),"abc");
   assertTrue(ModifyTransaction.acceptance("ABG").startsWith("ERROR"),"jump");
   assertTrue(ModifyTransaction.acceptance("ABCDEFG").contains("全层"),"all");
   assertTrue(ModifyTransaction.acceptance("").startsWith("ERROR"),"empty");
  });
  test("脱敏驼峰+域名userinfo+空查询",()->{
   assertTrue(!StabilityGuard.scrubLog("accessToken=abc123").contains("abc123"),"camel");
   assertTrue(DeepAnalysis.extractDomains(Arrays.asList("https://user:pw@api.example.com/x")).contains("api.example.com"),"userinfo");
   Path dex=Paths.get("build/dex/classes.dex");assertTrue(Files.exists(dex),"dex");
   DexIndex idx=new DexIndex(Files.readAllBytes(dex));
   assertTrue(DeepAnalysis.callPath(idx,"","x",6).startsWith("ERROR"),"emptyq");
   String inh=DeepAnalysis.inheritance(idx,"Ljava/lang/Object;",10);
   assertTrue(inh.contains("transitiveDescendants="),inh);
   idx.close();
  });
  test("降级不报假差异",()->{
   File f=File.createTempFile("bad",".apk");Files.write(f.toPath(),"notzip".getBytes("UTF-8"));
   String s=DeepAnalysis.apkDiffExtra(f,f);
   assertTrue(s.contains("不报假差异")&&s.contains("不报假增删")&&!s.contains("added="),s);
  });
  test("工具接线+版本6.6.0/code142/cap-28",()->{
   assertTrue(src("app/src/com/lvmancang/apkaistudio/ToolSpecs.java").contains("modify_acceptance"),"spec");
   assertTrue(src("app/web/core.js").contains("modify_acceptance")&&src("app/web/core.js").contains("APP_VERSION='9.0.11'"),"core");
   assertTrue(src("app/web/chat.js").contains("name:'modify_acceptance'"),"chat");
   assertTrue(src("build.sh").contains("VERSION_NAME:-9.0.11}"),"build");
  });
  System.out.println("V570 "+pass+" PASS "+fail+" FAIL");if(fail>0)System.exit(1);
 }
}

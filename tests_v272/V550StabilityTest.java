package com.lvmancang.apkaistudio;
import java.io.File;import java.nio.file.Files;import java.util.*;
public class V550StabilityTest{
 static int pass=0,fail=0;interface Body{void run()throws Exception;}
 static void test(String n,Body b){try{b.run();pass++;System.out.println("PASS [v550] "+n);}catch(Throwable e){fail++;System.out.println("FAIL [v550] "+n+" :: "+e);}}
 static void assertTrue(boolean c,String m){if(!c)throw new AssertionError(m);}
 static String src(String p)throws Exception{return new String(Files.readAllBytes(new File(p).toPath()),"UTF-8");}
 public static void main(String[] a){
  test("预检:空/炸弹拒绝,未知大小不误杀正常放行",()->{
   assertTrue(StabilityGuard.checkArchive(Arrays.asList(new long[]{1000,500})).ok,"正常");
   assertTrue(!StabilityGuard.checkArchive(new ArrayList<long[]>()).ok,"空拒绝");
   assertTrue(StabilityGuard.checkArchive(Arrays.asList(new long[]{1000,-1})).ok,"未知大小不误杀(实际字节流式复核)");
   assertTrue(!StabilityGuard.checkArchive(Arrays.asList(new long[]{500L*1024*1024,1000})).ok,"炸弹");
  });
  test("预算饱和不溢出/取消超时明示",()->{
   StabilityGuard.Budget b=new StabilityGuard.Budget(Long.MAX_VALUE-10,100000);
   assertTrue(b.deadlineMs==Long.MAX_VALUE,"饱和");
   assertTrue(b.stopReason(0)==null,"未超时");b.cancelled=true;
   assertTrue(b.stopReason(0).contains("取消"),"取消");
  });
  test("清理同龄最新全保底",()->{
   List<StabilityGuard.TempMeta> fs=Arrays.asList(
    new StabilityGuard.TempMeta("tmp-a",100000,1),new StabilityGuard.TempMeta("tmp-b",100000,1),
    new StabilityGuard.TempMeta("tmp-old",0,1),new StabilityGuard.TempMeta("user-x",0,1));
   assertTrue(StabilityGuard.tempCleanupPlan(fs,"tmp-",100000,10000).equals(Arrays.asList("tmp-old")),"计划");
  });
  test("脱敏扩x-sign/session",()->{
   String s=StabilityGuard.scrubLog("x-sign=abc123 session=xyz {\"api_key\":\"k1\"} a=1");
   assertTrue(!s.contains("abc123")&&!s.contains("xyz")&&!s.contains("k1")&&s.contains("a=1"),s);
  });
  test("版本6.6.0/code142+审计脚本",()->{
   assertTrue(src("app/web/core.js").contains("APP_VERSION='10.0.0'"),"core");
   String bs=src("build.sh");assertTrue(bs.contains("VERSION_NAME:-10.0.0}")&&bs.contains("VERSION_CODE:-186}"),"build");
   assertTrue(new File("tools/release_audit.py").exists(),"audit");
  });
  System.out.println("V550 "+pass+" PASS "+fail+" FAIL");if(fail>0)System.exit(1);
 }
}

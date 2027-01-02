package com.lvmancang.apkaistudio;
import java.nio.file.*;
/** 10.0.0 最终定版 Java 专项：硬门禁/评分/版本/Skill选中口径接线。
 * 真机/LIVE/正式签名 NOT_TESTED/BLOCKED，不在此冒充。 */
public class V1000FinalReleaseTest {
 static int pass;
 static void ok(boolean c,String m){if(!c)throw new AssertionError(m);
  pass++;System.out.println("PASS [v1000] "+m);}
 public static void main(String[] a)throws Exception{
  ok("10.0.0".equals(FinalRelease.VERSION)&&FinalRelease.VERSION_CODE==186,"版本10.0.0/code186");
  String bad=FinalRelease.hardGate(0,0,false,false,false,
    "NOT_TESTED","BLOCKED","NOT_TESTED","NOT_TESTED","NOT_TESTED",false,false);
  ok(bad.startsWith("BLOCKED"),"缺真机/LIVE/正式签名门禁BLOCKED "+bad);
  String good=FinalRelease.hardGate(0,0,false,false,false,
    "PASS","PASS","PASS","PASS","PASS",false,false);
  ok("PASS".equals(good),"硬门禁齐全PASS");
  ok(FinalRelease.hardGate(0,1,false,false,false,
    "PASS","PASS","PASS","PASS","PASS",false,false).startsWith("BLOCKED"),
    "P1未解决无批准阻断");
  ok(FinalRelease.score(99,-5,15,15,20,15)==85,"评分钳制20+0+15+15+20+15=85");
  ok("NOT_TESTED".equals(FinalRelease.state("???")),"未知状态保守NOT_TESTED");
  String build=new String(Files.readAllBytes(Paths.get("build.sh")),"UTF-8");
  ok(build.contains("VERSION_NAME:-10.0.0")&&build.contains("VERSION_CODE:-186"),"build版本");
  String skill=new String(Files.readAllBytes(Paths.get("app/web/v918.js")),"UTF-8");
  ok(skill.contains("下拉选中即用")&&skill.contains("userSkillSelectedName"),
     "Skill注入口径下拉选中即用");
  String delivery=new String(Files.readAllBytes(Paths.get("app/web/delivery.js")),"UTF-8");
  ok(delivery.contains("v1000FinalReport"),"交付报告接最终门禁");
  System.out.println("V1000_PASS "+pass);
 }
}

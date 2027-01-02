package com.lvmancang.apkaistudio;
import java.nio.file.*;
/** 10.0.0 Java 专项：恢复三分类/检查点上限/TaskStore v3 生产接线。 */
public class V916RecoveryTest {
 static int pass;
 static void ok(boolean c,String m){if(!c)throw new AssertionError(m);
  pass++;System.out.println("PASS [v916] "+m);}
 static String src(String p)throws Exception{
  return new String(Files.readAllBytes(Paths.get(p)),"UTF-8");}
 public static void main(String[] a)throws Exception{
  ok("10.0.0".equals(TaskRecovery.VERSION),"版本 10.0.0");
  ok(TaskRecovery.classify("PAUSED",0,true,true).classification
    ==TaskRecovery.Classification.SAFE_RESUME,"无未知安全恢复");
  ok(TaskRecovery.classify("PAUSED",1,true,true).classification
    ==TaskRecovery.Classification.NEEDS_CONFIRMATION,"未知副作用需确认");
  ok(TaskRecovery.classify("PAUSED",0,false,true).classification
    ==TaskRecovery.Classification.NEEDS_CONFIRMATION,"工作区缺失需确认");
  ok(!TaskRecovery.classify("CANCELLED",0,true,true).resumable,"取消不可恢复");
  ok(!TaskRecovery.classify("VERIFIED",0,true,true).resumable,"已验证不恢复");
  ok(!TaskRecovery.classify("PAUSED",0,true,false).resumable,"坏检查点不可恢复");
  ok(TaskRecovery.checkpointSchemaOk(1)&&TaskRecovery.checkpointSchemaOk(3)
    &&!TaskRecovery.checkpointSchemaOk(4),"检查点 schema 1..3");
  ok(TaskRecovery.checkpointSizeOk(1024)
    &&!TaskRecovery.checkpointSizeOk(0)
    &&!TaskRecovery.checkpointSizeOk(TaskRecovery.CHECKPOINT_MAX_BYTES+1),
    "检查点大小上限");
  ok("t1:step-3".equals(TaskRecovery.stepId("t1",3)),"stepId 稳定");
  String ts=src("app/src/com/lvmancang/apkaistudio/TaskStore.java");
  ok(ts.contains("VERSION = 3")&&ts.contains("step_id")&&ts.contains("attempt"),
    "TaskStore v3 step_id/attempt");
  ok(ts.contains("TaskRecovery.classify")&&ts.contains("recoveryClass"),
    "recoverPlan 接恢复三分类");
  ok(ts.contains("blob 原子改名失败")&&ts.contains("回读哈希不一致"),
    "blob 原子写+回读校验");
  ok(ts.contains("JOURNAL_MAX_ROWS"),"journal 上限接线");
  ok(ts.contains("检查点回读哈希不一致"),"检查点落盘回读");
  System.out.println("V916_PASS "+pass);
 }
}

package com.lvmancang.apkaistudio;
import java.io.*;
import java.nio.file.*;
import java.util.*;
/** 10.0.0 第五阶段 Java 专项：清理保护引用/超限如实/损坏不删/版本接线。
 * 真机 4 小时/兼容矩阵 NOT_TESTED，不在此冒充。 */
public class V919IntegrationTest {
 static int pass;
 static void ok(boolean c,String m){if(!c)throw new AssertionError(m);
  pass++;System.out.println("PASS [v919] "+m);}
 static void deleteTree(File f){
  if(f.isDirectory()){File[] k=f.listFiles();
   if(k!=null)for(File c:k)deleteTree(c);}
  f.delete();}
 public static void main(String[] a)throws Exception{
  File ws=Files.createTempDirectory("v919").toFile();
  try{
   Files.write(new File(ws,"a.txt").toPath(),"hello".getBytes("UTF-8"));
   List<String> ids=new ArrayList<String>();
   for(int i=0;i<8;i++){ids.add(Snapshot.begin(ws,"s"+i));Thread.sleep(5);}
   File root=new File(ws,".snapshots");
   /* 引用最旧快照：keep=5 清理不得删它（JS v919SnapKeep 抬 keep 的 Java 侧同口径） */
   Set<String> protect=new HashSet<String>(Arrays.asList(ids.get(0)));
   String r=Snapshot.clean(ws,5,protect);
   ok(new File(root,ids.get(0)).isDirectory(),"引用最旧快照清理不删 "+r);
   ok(r.contains("protectedActive="),"清理结果明示受保护快照 "+r);
   /* 字节上限极小：保护项不删，结果如实报告（不为达标删引用） */
   String r2=Snapshot.cleanLimits(ws,-1,1,0,protect);
   ok(new File(root,ids.get(0)).isDirectory(),"字节超限仍不删引用快照 "+r2);
   /* 损坏快照不删（可能人工抢救），clean 跳过并计数 */
   File corrupt=new File(root,"corrupt-1");corrupt.mkdirs();
   Files.write(new File(corrupt,"meta.txt").toPath(),"garbage".getBytes("UTF-8"));
   String r3=Snapshot.clean(ws,0,new HashSet<String>());
   ok(corrupt.isDirectory(),"损坏快照清理不删 "+r3);
   ok(r3.contains("skippedCorrupt="),"损坏跳过计数明示 "+r3);
  }finally{deleteTree(ws);}
  String build=new String(Files.readAllBytes(Paths.get("build.sh")),"UTF-8");
  ok(build.contains("VERSION_NAME:-10.0.0")&&build.contains("VERSION_CODE:-186"),
     "版本 10.0.0/code186");
  String agent=new String(Files.readAllBytes(
    Paths.get("app/web/agent.js")),"UTF-8");
  ok(agent.contains("v919Sample(run)"),"心跳资源采样接生产");
  String chat=new String(Files.readAllBytes(
    Paths.get("app/web/chat.js")),"UTF-8");
  ok(chat.contains("v919SnapKeep"),"快照清理引用保护接生产");
  String skill=new String(Files.readAllBytes(
    Paths.get("app/web/v918.js")),"UTF-8");
  ok(skill.contains("if(!lsSet(USER_SKILL_KEY,raw))return false"),
     "Skill 存储满假成功已修（lsSet 返回值+回读）");
  System.out.println("V919_PASS "+pass);
 }
}

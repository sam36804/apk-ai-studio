package com.lvmancang.apkaistudio;
import java.io.*;
import java.nio.file.*;
import java.util.*;
/** v6.1.0 最终验收清单（只读）：按计划第十六章 A-G 逐项分
 * 有文件证据/无证据未验证/PARTIAL，绝不凭文件存在宣称通过；
 * 真机项恒为未验证（本工具不读设备），须真机记录另行确认。 */
public final class FinalAcceptance{
 private FinalAcceptance(){}
 static boolean noLink(File ws,String r){
  File cur=ws;for(String part:r.split("/")){cur=new File(cur,part);
   if(Files.isSymbolicLink(cur.toPath()))return false;}return true;}
 static boolean any(File ws,String... rels){
  for(String r:rels){File f=new File(ws,r);
   if(noLink(ws,r)&&f.isFile()&&f.length()>0)return true;}
  return false;}
 static boolean anyDir(File ws,String r){
  File f=new File(ws,r);if(!noLink(ws,r)||!f.isDirectory())return false;
  return Workbench.hasNonEmptyFile(f,0,new int[]{2000});}
 static String line(String k,boolean ev,String note){
  return "- "+k+": "+(ev?"有文件证据（≠已通过）":"无证据（未验证，不等于未做）")+"；"+note+"\n";}
 public static String report(File ws){
  if(ws==null||!ws.isDirectory())return "ERROR: 工作区不存在或不是目录，不得报验收状态";
  String wb=Workbench.report(ws);
  boolean partial=wb.startsWith("PARTIAL")||wb.startsWith("ERROR");
  boolean[] dg=Workbench.deliverableEvidence(ws);
  boolean a=any(ws,"build.sh","README.md"),bb=any(ws,"tests_v272/run_all.sh","tests/run_all.sh"),
   c=any(ws,".ai/project.json",".ai/task_plan.json"),
   d=dg[0],e=anyDir(ws,"captures"),f=anyDir(ws,"plugins"),g=dg[1];
  if(!(a&&bb&&c&&d&&e&&f&&g))partial=true;
  StringBuilder b=new StringBuilder();
  b.append(partial?"PARTIAL":"OK").append(": 最终验收清单（只读证据口径，不报通过率/百分比，真机项未验证）\n");
  b.append(line("A 工程/构建文档",a,"干净环境构建须实际执行记录"));
  b.append(line("B 稳定性/测试",bb,"测试文件≠测试通过，须运行日志"));
  b.append(line("C AI自主开发证据",c,"计划/清单≠任务完成"));
  b.append(line("D APK分析修改交付物",d,"APK 存在≠安装启动功能验证"));
  b.append(line("E 抓包证据",e,"抓包目录≠解析/脱敏已验"));
  b.append(line("F 插件证据",f,"插件文件≠Hook 生效，须探针日志/真机"));
  b.append(line("G 交付报告",g,"报告份数≠结论成立"));
  b.append("- 真机验证: 未验证（本工具不连接设备，覆盖/启动/功能须真机记录，不得以桌面测试替代）\n");
  b.append("--- 工作台盘点 ---\n").append(wb);
  return b.toString();
 }
}

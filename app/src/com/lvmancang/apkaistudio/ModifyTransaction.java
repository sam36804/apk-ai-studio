package com.lvmancang.apkaistudio;
import java.util.*;
/** v5.7.0 修改事务与分层验收（计划第七章）：PREPARE→SNAPSHOT→APPLY→
 * READBACK→VALIDATE→COMMIT，任一步失败必须回滚；验收 A-G 分层，
 * 不得跳层宣称（A/B/C 不等于 G）。纯逻辑，桌面可测。 */
public final class ModifyTransaction{
 private ModifyTransaction(){}
 public static final String[] STEPS={"PREPARE","SNAPSHOT","APPLY","READBACK","VALIDATE","COMMIT"};
 public static final String[] LAYERS={"A 文件修改已写入","B DEX结构校验通过","C APK打包通过","D APK签名验证通过","E APK安装通过","F APK启动通过","G 目标功能测试通过"};
 /** 校验事务步骤序列：必须按序、不跳步；含 FAILED 时必须有 ROLLED_BACK 且不得 COMMIT。 */
 public static String validateSteps(String csv){
  if(csv==null||csv.trim().isEmpty())return "ERROR: 步骤为空，须 PREPARE,SNAPSHOT,APPLY,READBACK,VALIDATE,COMMIT";
  List<String> got=new ArrayList<String>();
  for(String s:csv.split(",")){String v=s.trim().toUpperCase(Locale.ROOT);if(!v.isEmpty())got.add(v);}
  boolean failed=got.contains("FAILED"),rolled=got.contains("ROLLED_BACK");
  if(rolled&&!failed)return "ERROR: 有 ROLLED_BACK 无 FAILED，状态自相矛盾，不得报完成";
  if(failed&&got.indexOf("FAILED")==0)return "ERROR: FAILED 前无任何事务步骤，不得报已回滚完成";
  if(rolled&&got.indexOf("ROLLED_BACK")!=got.size()-1)return "ERROR: ROLLED_BACK 后仍有步骤，事务未收口";
  if(got.indexOf("FAILED")!=got.lastIndexOf("FAILED"))return "ERROR: FAILED 重复，状态不可信";
  if(failed&&got.contains("COMMIT"))return "ERROR: 失败事务不得 COMMIT，必须回滚";
  if(failed&&!rolled)return "ERROR: 失败后未回滚（缺 ROLLED_BACK），不得报完成";
  int idx=0;
  for(String g:got){
   if(g.equals("FAILED")||g.equals("ROLLED_BACK"))continue;
   if(idx>=STEPS.length||!STEPS[idx].equals(g))return "ERROR: 步骤乱序/跳步：期望 "+(idx<STEPS.length?STEPS[idx]:"结束")+"，实际 "+g;
   idx++;
  }
  if(!failed&&idx<STEPS.length)return "未完成：停在 "+(idx==0?"未开始":STEPS[idx-1])+"，下一步 "+STEPS[idx]+"，不得报整体成功";
  if(failed)return "事务已失败并回滚（ROLLED_BACK），原文件应恢复快照，不得报修改成功";
  return "事务完整：PREPARE→SNAPSHOT→APPLY→READBACK→VALIDATE→COMMIT";
 }
 /** 分层验收：claimed 如 "ABC"；跳层（如有 G 无 E/F）拒绝；输出最高可信层与未验层。 */
 public static String acceptance(String claimed){
  if(claimed==null)claimed="";
  Set<Character> s=new TreeSet<Character>();
  for(char c:claimed.toUpperCase(Locale.ROOT).toCharArray()){
   if(c>='A'&&c<='G')s.add(c);
   else if(c!=','&&c!=' '&&c!='-'&&c!='>')return "ERROR: 验收层含非法字符 '"+c+"'，只认 A-G";
  }
  if(s.isEmpty())return "ERROR: 未声明任何验收层（A-G），不得报成功";
  char max='A';for(char c:s)if(c>max)max=c;
  for(char c='A';c<=max;c++)if(!s.contains(c))
   return "ERROR: 跳层宣称：已宣称 "+max+" 但缺 "+c+"（"+LAYERS[c-'A']+"），A/B/C 不等于 G";
  StringBuilder b=new StringBuilder("验收层已达 ").append(max).append("：");
  for(char c='A';c<=max;c++)b.append(LAYERS[c-'A']).append("；");
  if(max<'G'){b.append("未验：");for(char c=(char)(max+1);c<='G';c++)b.append(LAYERS[c-'A']).append("；");}
  else b.append("全层已验。");
  return b.toString();
 }
 public static boolean isSha256(String h){return h!=null&&h.matches("[0-9a-fA-F]{64}");}
}

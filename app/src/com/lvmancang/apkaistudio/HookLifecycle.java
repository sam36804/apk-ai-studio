package com.lvmancang.apkaistudio;
import java.util.*;
/** v5.9.0 插件/Hook 生命周期（计划第九章）：配置保存≠Hook 生效。
 * 阶段须按序逐级到达，跳级/重复/未知阶段拒绝；行为已验证须命中次数>0。 */
public final class HookLifecycle{
 private HookLifecycle(){}
 static final String[] STAGES={"CONFIG_SAVED","INSTALLED","LOADED","HOOK_REGISTERED","TARGET_HIT","BEHAVIOR_VERIFIED"};
 public static String validate(String csv,long hits){
  if(csv==null||csv.trim().isEmpty())return "ERROR: 未声明任何 Hook 阶段，不得报生效";
  List<String> got=new ArrayList<String>();
  for(String s:csv.split(",")){String v=s.trim().toUpperCase(Locale.ROOT);if(!v.isEmpty())got.add(v);}
  if(got.isEmpty())return "ERROR: 未声明任何 Hook 阶段，不得报生效";
  for(int i=0;i<got.size();i++){
   if(i>=STAGES.length||!STAGES[i].equals(got.get(i)))
    return "ERROR: Hook 阶段跳级/重复/未知：期望 "+(i<STAGES.length?STAGES[i]:"(已收口)")+" 实得 "+got.get(i)+"，不得报生效";
  }
  boolean hitStage=got.contains("TARGET_HIT")||got.contains("BEHAVIOR_VERIFIED");
  if(hitStage&&hits<=0)return "ERROR: 声明目标已命中但命中次数="+hits+"，无命中证据不得报生效";
  if(!hitStage&&hits>0)return "ERROR: 命中次数="+hits+" 但阶段未到 TARGET_HIT，证据与阶段矛盾";
  String stage=got.get(got.size()-1);
  if("BEHAVIOR_VERIFIED".equals(stage))return "声明一致（未独立验证）: 自报六阶段齐全、命中 "+hits+" 次；本工具只校验声明自洽，不读插件/日志证据，不得据此宣称 Hook 已生效，须 lsposed_probe_log/真机行为证据确认";
  return "未生效确认（声明口径）: 自报当前仅到 "+stage+"（"+got.size()+"/6），配置保存/安装/加载/注册均不等于 Hook 生效，下一阶段 "+STAGES[got.size()];
 }
 public static String manifest(String id,String version,long minHost,long host){
  if(id==null||!id.matches("[a-z]([a-z0-9_-]*[a-z0-9])?(\\.[a-z]([a-z0-9_-]*[a-z0-9])?)+"))return "ERROR: 插件 ID 非法（须小写点分、段内可含数字/下划线/连字符）";
  if(version==null||!version.matches("[0-9]+\\.[0-9]+(\\.[0-9]+){0,2}(-[0-9A-Za-z]+(\\.[0-9A-Za-z]+)*)?"))return "ERROR: 插件版本非法（须 x.y 至 x.y.z.w，可带后缀）";
  if(minHost<=0||host<=0)return "ERROR: 最低宿主/当前宿主版本须为正整数";
  if(minHost>host)return "ERROR: 插件要求宿主>="+minHost+" 当前="+host+"，不兼容不得安装";
  return "OK: 插件 manifest 兼容（"+id+" v"+version+"，宿主 "+host+">="+minHost+"）";
 }
}

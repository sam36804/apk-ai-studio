package com.lvmancang.apkaistudio;
import java.util.*;
/** v6.4.0 Hook 实时调试会话纯逻辑（无 Android 依赖）。
 * 会话状态机 IDLE->ARMED<->PAUSED->STOPPED；命中事件环形缓冲（有界，
 * 溢出计数明示丢弃数）；参数摘要脱敏；断点条件只做字符串/计数判定；
 * 未命中绝不报生效，命中也只报「已命中」，行为生效须另行验证。 */
public final class HookDebug{
 private HookDebug(){}
 public enum SessionState{IDLE,ARMED,PAUSED,STOPPED}
 public static final class Event{
  public final long seq,atMs;public final String target,argsSummary,resultSummary;
  public final boolean breakpointHit;
  Event(long seq,long at,String t,String a,String r,boolean bp){
   this.seq=seq;atMs=at;target=t;argsSummary=a;resultSummary=r;breakpointHit=bp;
  }
  public String toString(){
   return "#"+seq+" @"+atMs+" "+target+" args="+argsSummary+" result="+resultSummary
    +(breakpointHit?" [断点命中]":"");
  }
 }
 /** 断点条件：目标包含串 + 参数包含串 + 第 N 次命中起触发（任一可空/0）。 */
 public static final class Breakpoint{
  public final String targetContains,argsContains;public final long fromHit;
  public Breakpoint(String targetContains,String argsContains,long fromHit){
   if(fromHit<0)throw new IllegalArgumentException("fromHit 不得为负");
   this.targetContains=targetContains==null?"":targetContains;
   this.argsContains=argsContains==null?"":argsContains;this.fromHit=fromHit;
  }
  boolean matches(String target,String argsSummary,long hitNumber){
   if(hitNumber<Math.max(1L,fromHit))return false;
   if(!targetContains.isEmpty()&&!target.contains(targetContains))return false;
   if(!argsContains.isEmpty()&&!argsSummary.contains(argsContains))return false;
   return true;
  }
 }
 public static final class Session{
  public final String id,targetDesc;public final int capacity;
  private SessionState state=SessionState.IDLE;
  private final ArrayDeque<Event> ring=new ArrayDeque<Event>();
  private long totalHits=0,dropped=0,breakpointHits=0,seq=0;
  private Breakpoint breakpoint;
  private Session(String id,String targetDesc,int capacity){
   this.id=id;this.targetDesc=targetDesc;this.capacity=capacity;
  }
  public SessionState state(){return state;}
  public long totalHits(){return totalHits;}
  public long dropped(){return dropped;}
  public long breakpointHits(){return breakpointHits;}
  public List<Event> events(){return Collections.unmodifiableList(new ArrayList<Event>(ring));}
  public synchronized Session arm(){
   if(state==SessionState.STOPPED)throw new IllegalStateException("会话已 STOPPED，不可重新武装，须新建会话");
   if(state==SessionState.ARMED)throw new IllegalStateException("会话已 ARMED，重复 arm 拒绝");
   state=SessionState.ARMED;return this;
  }
  public synchronized Session pause(){
   if(state!=SessionState.ARMED)throw new IllegalStateException("只有 ARMED 可暂停，当前 "+state);
   state=SessionState.PAUSED;return this;
  }
  public synchronized Session resume(){
   if(state!=SessionState.PAUSED)throw new IllegalStateException("只有 PAUSED 可继续，当前 "+state);
   state=SessionState.ARMED;return this;
  }
  public synchronized Session stop(){
   if(state==SessionState.STOPPED)throw new IllegalStateException("会话已 STOPPED，重复 stop 拒绝");
   state=SessionState.STOPPED;return this;
  }
  public synchronized Session setBreakpoint(Breakpoint bp){
   if(state==SessionState.STOPPED)throw new IllegalStateException("会话已 STOPPED，不可设断点");
   breakpoint=bp;return this;
  }
  /** 记录命中：仅 ARMED 接收；PAUSED/IDLE/STOPPED 明示拒绝计数，
   * 不把暂停期间事件冒充实时命中。args/result 先脱敏再存。 */
  public synchronized Event record(long atMs,String target,String args,String result){
   if(state!=SessionState.ARMED)
    throw new IllegalStateException("会话 "+state+" 不接收命中事件（未武装/已暂停/已停止），事件未计数");
   if(target==null||target.trim().isEmpty())throw new IllegalArgumentException("命中 target 不得为空");
   String a=redact(args),r=redact(result);String tgt=redact(target.trim());if(tgt.length()>200)tgt=tgt.substring(0,200)+"…(截断)";
   totalHits++;seq++;
   boolean bp=breakpoint!=null&&breakpoint.matches(tgt,a,totalHits);
   if(bp)breakpointHits++;
   Event e=new Event(seq,atMs,tgt,a,r,bp);
   if(ring.size()>=capacity){ring.pollFirst();dropped++;}
   ring.addLast(e);
   return e;
  }
  /** 诚实报告：0 命中明示未生效；有命中只证明命中，不证明行为生效。 */
  public String report(){
   if(totalHits==0)
    return "未命中：会话 "+id+"「"+targetDesc+"」状态="+state+" 命中=0，Hook 未证实生效，不得报生效"
     +(state==SessionState.IDLE?"（尚未 arm）":state==SessionState.PAUSED?"（已暂停，暂停期间不计数）":"");
   return "已命中：会话 "+id+"「"+targetDesc+"」状态="+state+" 总命中="+totalHits
    +" 缓冲保留="+ring.size()+"/"+capacity+" 溢出丢弃="+dropped+" 断点命中="+breakpointHits
    +"；命中只证明目标被调用，行为是否生效须另行验证，不得直接报生效";
  }
 }
 public static Session create(String id,String targetDesc,int capacity){
  if(id==null||!id.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,63}"))throw new IllegalArgumentException("会话 id 非法："+id);
  if(targetDesc==null||targetDesc.trim().isEmpty())throw new IllegalArgumentException("目标描述不得为空");
  if(capacity<1||capacity>10000)throw new IllegalArgumentException("环形缓冲容量须为 1..10000："+capacity);
  return new Session(id,targetDesc.trim(),capacity);
 }
 /** 脱敏：key=value 形敏感字段打码、长串截断、手机号/邮箱粗打码。 */
 public static String redact(String s){
  if(s==null)return "";
  String q=String.valueOf((char)34);
  String out=s.replaceAll("(?i)("+q+"(?:password|passwd|pwd|token|secret|api[_-]?key|authorization|cookie)"+q+"\\s*:\\s*)"+q+"[^"+q+"]*"+q,"$1"+q+"***"+q);
  out=out.replaceAll("(?i)('(?:password|passwd|pwd|token|secret|api[_-]?key|authorization|cookie)'\\s*:\\s*)'[^']*'","$1'***'");
  out=out.replaceAll("(?i)([\"']?(?:password|passwd|pwd|token|secret|api[_-]?key|authorization|cookie)[\"']?\\s*:\\s*)(?:[0-9][0-9.]*|true|false|null)","$1***");
  out=out.replaceAll("(?i)(password|passwd|pwd|token|secret|api[_-]?key|authorization|cookie)\\s*[:=]\\s*[^\\s,;]+","$1=***");
  out=out.replaceAll("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}","***@***");
  out=out.replaceAll("(?<!\\d)1[3-9]\\d{9}(?!\\d)","1**********");
  out=out.replaceAll("(?i)bearer\\s+[A-Za-z0-9._-]+","Bearer ***");
  if(out.length()>200)out=out.substring(0,200)+"…(截断,原长"+s.length()+")";
  return out;
 }
}

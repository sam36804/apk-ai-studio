package com.lvmancang.apkaistudio;
import java.nio.charset.Charset;
import java.security.MessageDigest;
import java.util.*;
/** v6.4.0 统一任务实体状态机（纯逻辑，无 Android 依赖）。
 * 终态 DONE/FAILED/CANCELLED 不可逆；DONE 只能从 VERIFYING 进入且须有
 * VERIFY_PASS 验证证据（防假 DONE）；断点序列化带 SHA-256 校验和，
 * 恢复时严格校验字段/迁移链/证据，任何不一致直接拒绝，不猜测修复。 */
/* 9.0.14 退役：第三套状态口径，生产代码无调用方，不得新接线。
 * 生产任务状态以 TaskRules（Java 长任务）+ v9014.js（JS 四层）为准；
 * 本类仅保留历史纯逻辑测试，DONE 须 VERIFY_PASS 纪律已并入 VERIFIED。 */
@Deprecated
public final class TaskStateMachine{
 private TaskStateMachine(){}
 public enum State{CREATED,PLANNED,RUNNING,PAUSED,WAITING_USER,VERIFYING,DONE,FAILED,CANCELLED,INTERRUPTED}
 private static final Map<State,Set<State>> TABLE=new EnumMap<State,Set<State>>(State.class);
 static{
  put(State.CREATED,State.PLANNED,State.RUNNING,State.CANCELLED,State.FAILED);
  put(State.PLANNED,State.RUNNING,State.PAUSED,State.WAITING_USER,State.CANCELLED,State.FAILED,State.INTERRUPTED);
  put(State.RUNNING,State.PAUSED,State.WAITING_USER,State.VERIFYING,State.CANCELLED,State.FAILED,State.INTERRUPTED);
  put(State.PAUSED,State.RUNNING,State.PLANNED,State.WAITING_USER,State.CANCELLED,State.FAILED,State.INTERRUPTED);
  put(State.WAITING_USER,State.RUNNING,State.PAUSED,State.PLANNED,State.CANCELLED,State.FAILED,State.INTERRUPTED);
  put(State.VERIFYING,State.DONE,State.RUNNING,State.PAUSED,State.WAITING_USER,State.CANCELLED,State.FAILED,State.INTERRUPTED);
  put(State.INTERRUPTED,State.RUNNING,State.PAUSED,State.PLANNED,State.CANCELLED,State.FAILED);
  put(State.DONE);put(State.FAILED);put(State.CANCELLED);
 }
 private static void put(State s,State...to){TABLE.put(s,Collections.unmodifiableSet(new HashSet<State>(Arrays.asList(to))));}
 public static boolean isTerminal(State s){return s==State.DONE||s==State.FAILED||s==State.CANCELLED;}
 public static boolean canTransition(State from,State to){
  if(from==null||to==null||from==to)return false;
  Set<State> s=TABLE.get(from);return s!=null&&s.contains(to);
 }
 public static Set<State> allowedFrom(State from){
  Set<State> s=from==null?null:TABLE.get(from);
  return s==null?Collections.<State>emptySet():s;
 }
 /** 证据：kind 为大写标识（如 STEP/VERIFY_PASS/FILE），detail 非空。 */
 public static final class Evidence{
  public final String kind,detail;public final int step;
  Evidence(String k,String d,int s){kind=k;detail=d;step=s;}
  public String toString(){return kind+"@"+step+":"+detail;}
 }
 public static final class Task{
  public final String id,title;public final int maxSteps;
  private State state=State.CREATED;private int step=0;
  private final List<Evidence> evidence=new ArrayList<Evidence>();
  private final List<State> history=new ArrayList<State>();
  private String lastReason="";
  private Task(String id,String title,int maxSteps){
   this.id=id;this.title=title;this.maxSteps=maxSteps;history.add(State.CREATED);
  }
  public State state(){return state;}
  public int step(){return step;}
  public String lastReason(){return lastReason;}
  public List<Evidence> evidence(){return Collections.unmodifiableList(evidence);}
  public List<State> history(){return Collections.unmodifiableList(history);}
  public boolean hasEvidence(String kind){for(Evidence e:evidence)if(e.kind.equals(kind))return true;return false;}
  /** 迁移；非法/终态后/DONE 无验证证据一律抛 IllegalStateException，不静默忽略。 */
  public synchronized Task transition(State to,String reason){
   if(isTerminal(state))throw new IllegalStateException("终态 "+state+" 不可逆，拒绝迁移到 "+to);
   if(!canTransition(state,to))throw new IllegalStateException("非法迁移 "+state+" -> "+to+"，合法目标 "+allowedFrom(state));
   if(to==State.DONE&&!hasEvidence("VERIFY_PASS"))
    throw new IllegalStateException("防假 DONE：无 VERIFY_PASS 验证证据不得进入 DONE（当前证据 "+evidence.size()+" 条）");
   state=to;history.add(to);lastReason=reason==null?"":reason.trim();return this;
  }
  /** 仅 RUNNING 可推进步数；超上限拒绝（须先扩上限或转 WAITING_USER，不得假装完成）。 */
  public synchronized Task advanceStep(String detail){
   if(state!=State.RUNNING)throw new IllegalStateException("只有 RUNNING 可推进步数，当前 "+state);
   if(step>=maxSteps)throw new IllegalStateException("步数已达上限 "+maxSteps+"，拒绝继续推进");
   step++;addEvidenceInternal("STEP",detail);return this;
  }
  public synchronized Task addEvidence(String kind,String detail){
   if(isTerminal(state))throw new IllegalStateException("终态 "+state+" 不可再加证据");
   if(kind==null||!kind.matches("[A-Z][A-Z0-9_]{0,31}"))throw new IllegalArgumentException("证据 kind 非法："+kind);
   if("VERIFY_PASS".equals(kind)&&state!=State.VERIFYING)
    throw new IllegalStateException("VERIFY_PASS 只能在 VERIFYING 阶段产生，当前 "+state+"，防提前伪造验证证据");
   if(evidence.size()>=100000)throw new IllegalStateException("证据已达上限 100000，拒绝继续累积");
   addEvidenceInternal(kind,detail);return this;
  }
  private void addEvidenceInternal(String kind,String detail){
   if(detail==null||detail.trim().isEmpty())throw new IllegalArgumentException("证据 detail 不得为空");
   evidence.add(new Evidence(kind,detail.trim(),step));
  }
  public String report(){
   return "任务 "+id+"「"+title+"」状态="+state+" 步数="+step+"/"+maxSteps
    +" 证据="+evidence.size()+"条(VERIFY_PASS="+(hasEvidence("VERIFY_PASS")?"有":"无")+")"
    +(lastReason.isEmpty()?"":" 原因="+lastReason)
    +(state==State.DONE?"":"；未 DONE，不得报完成");
  }
  /** 断点序列化：key=value 行 + sha256 校验行。字符串 Base64 防分隔符注入。 */
  public synchronized String serialize(){
   StringBuilder b=new StringBuilder();
   b.append("v=1\n");
   b.append("id=").append(b64(id)).append('\n');
   b.append("title=").append(b64(title)).append('\n');
   b.append("state=").append(state.name()).append('\n');
   b.append("step=").append(step).append('\n');
   b.append("maxSteps=").append(maxSteps).append('\n');
   b.append("reason=").append(b64(lastReason)).append('\n');
   StringBuilder h=new StringBuilder();for(State s:history){if(h.length()>0)h.append(',');h.append(s.name());}
   b.append("history=").append(h).append('\n');
   b.append("evidence=").append(evidence.size()).append('\n');
   for(int i=0;i<evidence.size();i++){Evidence e=evidence.get(i);
    b.append("ev.").append(i).append('=').append(e.kind).append('|').append(e.step).append('|').append(b64(e.detail)).append('\n');}
   String body=b.toString();
   return body+"sha256="+sha256(body)+"\n";
  }
 }
 public static Task create(String id,String title,int maxSteps){
  if(id==null||!id.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,63}"))throw new IllegalArgumentException("任务 id 非法："+id);
  if(title==null||title.trim().isEmpty())throw new IllegalArgumentException("任务标题不得为空");
  if(maxSteps<=0||maxSteps>100000)throw new IllegalArgumentException("maxSteps 须为 1..100000："+maxSteps);
  return new Task(id,title.trim(),maxSteps);
 }
 /** 严格恢复：校验和/未知或重复字段/缺字段/迁移链/步数/证据/DONE 证据全查。 */
 public static Task restore(String text){
  if(text==null||text.trim().isEmpty())throw new IllegalArgumentException("断点为空，拒绝恢复");
  String[] lines=text.split("\n",-1);
  Map<String,String> m=new LinkedHashMap<String,String>();
  String sha=null;StringBuilder body=new StringBuilder();
  for(String raw:lines){
   String line=raw.endsWith("\r")?raw.substring(0,raw.length()-1):raw;
   if(line.isEmpty())continue;
   int eq=line.indexOf('=');
   if(eq<=0)throw new IllegalArgumentException("断点行非法："+line);
   String k=line.substring(0,eq),v=line.substring(eq+1);
   if("sha256".equals(k)){if(sha!=null)throw new IllegalArgumentException("sha256 重复");sha=v;continue;}
   if(sha!=null)throw new IllegalArgumentException("sha256 之后仍有字段，拒绝恢复");
   if(m.put(k,v)!=null)throw new IllegalArgumentException("断点字段重复："+k);
   body.append(line).append('\n');
  }
  if(sha==null||!sha.matches("[0-9a-f]{64}"))throw new IllegalArgumentException("断点缺合法 sha256 校验和");
  if(!sha256(body.toString()).equals(sha))throw new IllegalArgumentException("断点校验和不一致，数据已损坏/被改，拒绝恢复");
  Set<String> known=new HashSet<String>(Arrays.asList("v","id","title","state","step","maxSteps","reason","history","evidence"));
  for(String k:m.keySet())if(!known.contains(k)&&!k.matches("ev\\.[0-9]+"))throw new IllegalArgumentException("断点未知字段："+k);
  for(String k:known)if(!m.containsKey(k))throw new IllegalArgumentException("断点缺字段："+k);
  if(!"1".equals(m.get("v")))throw new IllegalArgumentException("断点版本不支持："+m.get("v"));
  String id=unb64(m.get("id")),title=unb64(m.get("title"));
  int step=parseInt(m.get("step"),"step"),maxSteps=parseInt(m.get("maxSteps"),"maxSteps");
  int evCount=parseInt(m.get("evidence"),"evidence");
  Task t=create(id,title,maxSteps);
  if(step<0||step>maxSteps)throw new IllegalArgumentException("step 超界："+step+"/"+maxSteps);
  if(evCount<0||evCount>100000)throw new IllegalArgumentException("evidence 数量非法："+evCount);
  State st;try{st=State.valueOf(m.get("state"));}catch(Exception e){throw new IllegalArgumentException("state 非法："+m.get("state"));}
  List<State> hist=new ArrayList<State>();
  for(String s:m.get("history").split(",",-1)){
   try{hist.add(State.valueOf(s));}catch(Exception e){throw new IllegalArgumentException("history 含非法状态："+s);}
  }
  if(hist.isEmpty()||hist.get(0)!=State.CREATED)throw new IllegalArgumentException("history 必须以 CREATED 开头");
  for(int i=1;i<hist.size();i++)
   if(!canTransition(hist.get(i-1),hist.get(i)))
    throw new IllegalArgumentException("history 迁移链非法："+hist.get(i-1)+" -> "+hist.get(i));
  if(hist.get(hist.size()-1)!=st)throw new IllegalArgumentException("history 末态与 state 不一致");
  List<Evidence> evs=new ArrayList<Evidence>();
  for(int i=0;i<evCount;i++){
   String v=m.get("ev."+i);if(v==null)throw new IllegalArgumentException("缺证据 ev."+i);
   String[] p=v.split("\\|",-1);if(p.length!=3)throw new IllegalArgumentException("证据格式非法 ev."+i);
   if(!p[0].matches("[A-Z][A-Z0-9_]{0,31}"))throw new IllegalArgumentException("证据 kind 非法 ev."+i);
   int es=parseInt(p[1],"ev."+i+".step");
   if(es<0||es>step)throw new IllegalArgumentException("证据步数超界 ev."+i+":"+es);
   String d=unb64(p[2]);if(d.trim().isEmpty())throw new IllegalArgumentException("证据 detail 为空 ev."+i);
   evs.add(new Evidence(p[0],d,es));
  }
  for(String k:m.keySet())if(k.startsWith("ev.")){
   int idx=parseInt(k.substring(3),k);if(idx>=evCount)throw new IllegalArgumentException("多余证据字段："+k);
  }
  int stepEvidence=0;for(Evidence e:evs)if("STEP".equals(e.kind))stepEvidence++;
  if(stepEvidence!=step)
   throw new IllegalArgumentException("step="+step+" 与 STEP 证据数 "+stepEvidence+" 不一致，断点自相矛盾拒绝恢复");
  if(hist.size()>100000)throw new IllegalArgumentException("history 过长，拒绝恢复");
  if(st==State.DONE){
   boolean ok=false;for(Evidence e:evs)if("VERIFY_PASS".equals(e.kind))ok=true;
   if(!ok)throw new IllegalArgumentException("防假 DONE：恢复的 DONE 无 VERIFY_PASS 证据，拒绝");
   if(hist.size()<2||hist.get(hist.size()-2)!=State.VERIFYING)
    throw new IllegalArgumentException("DONE 必须经 VERIFYING 进入");
  }
  t.state=st;t.step=step;t.lastReason=unb64(m.get("reason"));
  t.history.clear();t.history.addAll(hist);t.evidence.addAll(evs);
  return t;
 }
 private static int parseInt(String v,String name){
  if(v==null||!v.matches("-?[0-9]{1,9}"))throw new IllegalArgumentException(name+" 非整数："+v);
  return Integer.parseInt(v);
 }
 private static String b64(String s){return Base64.getEncoder().encodeToString(s.getBytes(Charset.forName("UTF-8")));}
 private static String unb64(String s){
  try{return new String(Base64.getDecoder().decode(s),Charset.forName("UTF-8"));}
  catch(Exception e){throw new IllegalArgumentException("Base64 字段损坏");}
 }
 static String sha256(String s){
  try{byte[] d=MessageDigest.getInstance("SHA-256").digest(s.getBytes(Charset.forName("UTF-8")));
   StringBuilder b=new StringBuilder();for(byte x:d)b.append(String.format(Locale.ROOT,"%02x",x&0xff));return b.toString();}
  catch(Exception e){throw new IllegalStateException("SHA-256 不可用",e);}
 }
}

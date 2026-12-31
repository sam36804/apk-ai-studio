package com.lvmancang.apkaistudio;
import java.io.File;
import java.util.*;
/** v6.4.0 重型任务隔离纯逻辑（无 Android 依赖）。
 * jadx/dexkit/dex_index/pack 等重型任务必须走 :heavy 隔离进程；
 * 未知类型明示未知并保守隔离，绝不默认当轻量在主进程跑；
 * 结果文件协议严格校验，OK 无产物哈希/字节数不算成功（防假成功）。 */
public final class HeavyIsolation{
 private HeavyIsolation(){}
 public static final String HEAVY_PROCESS=":heavy";
 public enum Kind{JADX,DEXKIT,DEX_INDEX,PACK,SMALI,UNPACK,SEARCH,LIGHT,UNKNOWN}
 public static final class Plan{
  public final Kind kind;public final boolean known,isolated;
  public final long timeoutMs;public final int memoryMb;public final String process,reason;
  Plan(Kind k,boolean known,boolean iso,long t,int mem,String reason){
   kind=k;this.known=known;isolated=iso;timeoutMs=t;memoryMb=mem;
   process=iso?HEAVY_PROCESS:"main";this.reason=reason;
  }
  public String report(){
   return "类型="+kind+(known?"":"(未知类型，明示未识别)")+" 隔离="+(isolated?"是("+process+")":"否(main)")
    +" 超时="+timeoutMs+"ms 内存预算="+memoryMb+"MB；"+reason;
  }
 }
 private static Plan heavy(Kind k,long t,int mem,String r){return new Plan(k,true,true,t,mem,r);}
 /** 分类：大小写/连字符/下划线不敏感；未知返回 UNKNOWN+保守隔离+小预算。 */
 public static Plan classify(String taskType){
  if(taskType==null||taskType.trim().isEmpty())
   return new Plan(Kind.UNKNOWN,false,true,60000L,256,"任务类型为空，未知明示：保守隔离，不得在主进程执行");
  String s=taskType.trim().toLowerCase(Locale.ROOT).replace('-','_').replace(' ','_');
  if(s.equals("jadx")||s.equals("jadx_decompile")||s.equals("decompile"))
   return heavy(Kind.JADX,600000L,1024,"jadx 反编译堆峰值高，必须隔离进程，崩溃/OOM 不拖死主进程");
  if(s.equals("dexkit")||s.equals("dex_kit")||s.equals("dexkit_query"))
   return heavy(Kind.DEXKIT,300000L,768,"DexKit native 扫描必须隔离进程");
  if(s.equals("dex_index")||s.equals("dexindex")||s.equals("index_dex"))
   return heavy(Kind.DEX_INDEX,300000L,768,"DEX 全量索引内存大，必须隔离进程");
  if(s.equals("pack")||s.equals("repack")||s.equals("build_apk")||s.equals("sign"))
   return heavy(Kind.PACK,600000L,1024,"打包/签名 IO+内存重，必须隔离进程");
  if(s.equals("unpack")||s.equals("extract"))
   return heavy(Kind.UNPACK,300000L,512,"解包大文件必须隔离进程");
  if(s.equals("smali")||s.equals("smali_assemble")||s.equals("assemble"))
   return heavy(Kind.SMALI,300000L,512,"smali 汇编必须隔离进程");
  if(s.equals("search")||s.equals("grep")||s.equals("full_search"))
   return heavy(Kind.SEARCH,180000L,512,"全量搜索可能扫大包，隔离进程");
  if(s.equals("light")||s.equals("ping")||s.equals("ui")||s.equals("config"))
   return new Plan(Kind.LIGHT,true,false,30000L,128,"已声明轻量任务，可在主进程");
  return new Plan(Kind.UNKNOWN,false,true,60000L,256,"未知任务类型「"+taskType.trim()+"」明示未识别：保守隔离+小预算，确认类型前不得报已按重型/轻量正确执行");
 }
 /** 执行器已接入的类型（jadx/dexkit/search/dex_index/smali/pack）；其余 submit 须明示拒绝，不得异步假 PENDING。 */
 public static boolean executorSupported(String taskType){
  Kind k=classify(taskType).kind;
  return k==Kind.JADX||k==Kind.DEXKIT||k==Kind.SEARCH||k==Kind.DEX_INDEX||k==Kind.SMALI||k==Kind.PACK;
 }
 public static boolean requiresIsolation(String taskType){return classify(taskType).isolated;}
 /** 请求校验：隔离任务请求跑 main、超时/内存超该类上限或非正，一律拒绝并说明。 */
 public static String validateRequest(String taskType,String process,long timeoutMs,int memoryMb){
  Plan p=classify(taskType);
  if(timeoutMs<=0)return "ERROR: 超时须为正毫秒："+timeoutMs;
  if(memoryMb<=0)return "ERROR: 内存预算须为正 MB："+memoryMb;
  if(timeoutMs>p.timeoutMs)return "ERROR: 超时 "+timeoutMs+"ms 超过 "+p.kind+" 上限 "+p.timeoutMs+"ms";
  if(memoryMb>p.memoryMb)return "ERROR: 内存预算 "+memoryMb+"MB 超过 "+p.kind+" 上限 "+p.memoryMb+"MB";
  if(p.isolated&&!HEAVY_PROCESS.equals(process))
   return "ERROR: "+p.kind+" 必须在 "+HEAVY_PROCESS+" 隔离进程执行，拒绝在「"+process+"」执行";
  if(!p.known)return "ERROR: 未知任务类型「"+taskType+"」，明示未识别，未确认分类前拒绝执行（不得假装已隔离执行）";
  return "OK: "+p.report();
 }
 /** 取消/截止令牌：时间由调用方传入（可测），取消后不可恢复。 */
 public static final class Token{
  private volatile boolean cancelled;private final long deadlineMs;
  public Token(long startMs,long timeoutMs){
   if(timeoutMs<=0)throw new IllegalArgumentException("timeoutMs 须为正");
   deadlineMs=timeoutMs>Long.MAX_VALUE-startMs?Long.MAX_VALUE:startMs+timeoutMs;
  }
  public void cancel(){cancelled=true;}
  public boolean isCancelled(){return cancelled;}
  public boolean isExpired(long nowMs){return nowMs>=deadlineMs;}
  /** 返回 null=可继续；否则为停止原因。 */
  public String stopReason(long nowMs){
   if(cancelled)return "已取消";
   if(isExpired(nowMs))return "已超时(截止 "+deadlineMs+"，现 "+nowMs+")";
   return null;
  }
 }
 /** 运行中预算检查。 */
 public static String checkUsage(Plan p,long elapsedMs,int usedMb,Token token,long nowMs){
  if(p==null)return "ERROR: 无隔离计划，不得执行";
  if(token!=null){String r=token.stopReason(nowMs);if(r!=null)return "STOP: "+r;}
  if(elapsedMs<0||usedMb<0)return "ERROR: 用量为负，数据不可信";
  if(elapsedMs>p.timeoutMs)return "STOP: 超时 "+elapsedMs+"ms > 预算 "+p.timeoutMs+"ms，应终止隔离进程";
  if(usedMb>p.memoryMb)return "STOP: 内存 "+usedMb+"MB > 预算 "+p.memoryMb+"MB，应终止隔离进程";
  return "OK: 用量在预算内("+elapsedMs+"/"+p.timeoutMs+"ms, "+usedMb+"/"+p.memoryMb+"MB)";
 }
 /** 结果文件名：taskId 严格字符集，防穿越/分隔符。 */
 public static String resultFileName(String taskId){
  if(taskId==null||!taskId.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,63}")||taskId.contains(".."))
   throw new IllegalArgumentException("taskId 非法，拒绝生成结果文件名："+taskId);
  return taskId+".result";
 }
 /** 候选路径必须落在 base 内（规范化后判定，防 ../ 穿越）。 */
 public static boolean isWithin(File base,File candidate){
  try{
   String b=base.getCanonicalPath(),c=candidate.getCanonicalPath();
   return c.equals(b)||c.startsWith(b+File.separator);
  }catch(Exception e){return false;}
 }
 /** 结果文件协议校验。格式 key=value 行：
  * v=1, taskId=, status=OK|FAILED|CANCELLED|TIMEOUT,
  * OK 须 sha256(64hex)+bytes>0；非 OK 须 error 非空且不得带假产物宣称成功；
  * 未知/重复/缺字段拒绝。返回 OK:/ERROR: 文本，不抛异常。 */
 public static String validateResult(String content,String expectedTaskId){
  if(content==null||content.trim().isEmpty())return "ERROR: 结果文件为空，未执行/未落盘，不得报成功";
  if(expectedTaskId==null||expectedTaskId.trim().isEmpty())return "ERROR: 未给期望 taskId，无法核对结果归属";
  Map<String,String> m=new LinkedHashMap<String,String>();
  for(String raw:content.split("\n",-1)){
   String line=raw.trim();if(line.isEmpty())continue;
   int eq=line.indexOf('=');if(eq<=0)return "ERROR: 结果行非法："+line;
   String k=line.substring(0,eq).trim(),v=line.substring(eq+1).trim();
   if(m.put(k,v)!=null)return "ERROR: 结果字段重复："+k;
  }
  Set<String> known=new HashSet<String>(Arrays.asList("v","taskId","status","sha256","bytes","error","elapsedMs","gen"));
  for(String k:m.keySet())if(!known.contains(k))return "ERROR: 结果未知字段："+k;
  if(!"1".equals(m.get("v")))return "ERROR: 结果协议版本不支持："+m.get("v");
  if(!expectedTaskId.equals(m.get("taskId")))
   return "ERROR: 结果 taskId 不一致(期望 "+expectedTaskId+" 实得 "+m.get("taskId")+")，可能是旧结果，拒绝采信";
  String st=m.get("status");
  if(st==null||!(st.equals("OK")||st.equals("FAILED")||st.equals("CANCELLED")||st.equals("TIMEOUT")))
   return "ERROR: 结果 status 非法/未知："+st+"，明示未知，不得报成功";
  if(m.containsKey("gen")&&!m.get("gen").matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,63}"))
   return "ERROR: gen 非法："+m.get("gen");
  if(m.containsKey("elapsedMs")&&!m.get("elapsedMs").matches("[0-9]{1,12}"))
   return "ERROR: elapsedMs 非法："+m.get("elapsedMs");
  if("OK".equals(st)){
   String sha=m.get("sha256");
   if(sha==null||!sha.matches("[0-9a-fA-F]{64}"))return "ERROR: status=OK 但无合法产物 sha256，防假成功拒绝";
   String by=m.get("bytes");
   if(by==null||!by.matches("[0-9]{1,15}")||Long.parseLong(by)<=0)
    return "ERROR: status=OK 但产物 bytes 非正："+by+"，防假成功拒绝";
   if(m.containsKey("error")&&!m.get("error").isEmpty())
    return "ERROR: status=OK 却带 error 字段，协议自相矛盾，拒绝采信";
   return "OK: 隔离任务结果协议校验通过(taskId="+expectedTaskId+", bytes="+by+")；仅证明结果文件自洽，产物内容仍须调用方复核哈希";
  }
  String err=m.get("error");
  if(err==null||err.trim().isEmpty())return "ERROR: status="+st+" 但无 error 说明，拒绝采信";
  if(m.containsKey("sha256")||m.containsKey("bytes"))
   return "ERROR: status="+st+" 却带产物 sha256/bytes，防把失败结果冒充产物，拒绝采信";
  return "OK: 隔离任务已明示未成功(status="+st+", error="+err+")，不得报完成";
 }
 /** 生成结果文件内容（供隔离进程写、主进程 validateResult 读）。 */
 public static String buildResult(String taskId,String status,String sha256,long bytes,String error,long elapsedMs){
  return buildResult(taskId,status,sha256,bytes,error,elapsedMs,null);
 }
 /** gen=提交代次，防同 taskId 旧结果冒充新提交完成；null 不写（兼容旧协议）。 */
 public static String buildResult(String taskId,String status,String sha256,long bytes,String error,long elapsedMs,String gen){
  if(gen!=null&&!gen.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,63}"))
   throw new IllegalArgumentException("gen 非法，拒绝生成结果："+gen);
  resultFileName(taskId);
  if(status==null||!(status.equals("OK")||status.equals("FAILED")||status.equals("CANCELLED")||status.equals("TIMEOUT")))
   throw new IllegalArgumentException("status 非法，拒绝生成结果："+status);
  if("OK".equals(status)){
   if(sha256==null||!sha256.matches("[0-9a-fA-F]{64}"))throw new IllegalArgumentException("OK 结果须带合法 sha256");
   if(bytes<=0)throw new IllegalArgumentException("OK 结果 bytes 须为正");
   if(error!=null&&!error.trim().isEmpty())throw new IllegalArgumentException("OK 结果不得带 error");
  }else{
   if(error==null||error.trim().isEmpty())throw new IllegalArgumentException(status+" 结果须带 error 说明");
   if(sha256!=null||bytes>=0)throw new IllegalArgumentException(status+" 结果不得带产物 sha256/bytes");
  }
  if(elapsedMs<-1)throw new IllegalArgumentException("elapsedMs 非法");
  StringBuilder b=new StringBuilder();
  b.append("v=1\ntaskId=").append(taskId).append("\nstatus=").append(status).append('\n');
  if(gen!=null)b.append("gen=").append(gen).append('\n');
  if(sha256!=null)b.append("sha256=").append(sha256).append('\n');
  if(bytes>=0)b.append("bytes=").append(bytes).append('\n');
  if(error!=null)b.append("error=").append(error.replace('\n',' ').replace('\r',' ')).append('\n');
  if(elapsedMs>=0)b.append("elapsedMs=").append(elapsedMs).append('\n');
  return b.toString();
 }
}

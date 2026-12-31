package com.lvmancang.apkaistudio;
import java.util.ArrayList;import java.util.List;import java.util.regex.Pattern;
/** v5.5.0 合并 sam v5.4 StabilityGuard 并硬化：空清单/未知压缩大小拒绝、预算饱和、清理同龄保底、脱敏扩 x-sign/x-sid/session。归档实际解包仍走更强的 ZipGuard，本类作纯逻辑预检。 */
public final class StabilityGuard{
 private StabilityGuard(){}
 public static final int MAX_ENTRIES=ZipGuard.MAX_ZIP_ENTRIES;
 public static final long MAX_TOTAL_UNCOMPRESSED=ZipGuard.MAX_EXTRACT_BYTES;
 public static final long MAX_ENTRY_UNCOMPRESSED=ZipGuard.MAX_ENTRY_BYTES;
 public static final double MAX_RATIO=200.0;
 public static final class ArchiveVerdict{public boolean ok;public String reason="";public int entries;public long totalUncompressed;public long totalCompressed;}
 public static ArchiveVerdict checkArchive(List<long[]> sizes){
  ArchiveVerdict v=new ArchiveVerdict();
  if(sizes==null||sizes.isEmpty()){v.reason="归档条目清单为空";return v;}
  v.entries=sizes.size();
  if(v.entries>MAX_ENTRIES){v.reason="条目数超上限";return v;}
  for(long[] s:sizes){
   long un=s==null||s.length<1?-1:s[0]; long co=s==null||s.length<2?-1:s[1];
   // v5.6.0 修：中央目录大小未知(-1)是合法 zip 形态，实际字节
   // 由 ZipGuard.Budget.addBytes 流式复核；旧版直接拒绝会误杀
   // 正常包。未知只跳过声明预检，不跳过实际闸门。
   if(un<0)continue;
   if(un>MAX_ENTRY_UNCOMPRESSED){v.reason="单条目超上限";return v;}
   if(un>MAX_TOTAL_UNCOMPRESSED-v.totalUncompressed){v.reason="解压总量超上限";return v;}
   v.totalUncompressed+=un; if(co>0)v.totalCompressed=co>Long.MAX_VALUE-v.totalCompressed?Long.MAX_VALUE:v.totalCompressed+co;
  }
  if(v.totalCompressed>0&&(double)v.totalUncompressed/v.totalCompressed>MAX_RATIO&&v.totalUncompressed>64L*1024*1024){v.reason="压缩比异常（疑似 zip 炸弹）";return v;}
  v.ok=true;return v;
 }
 public static final class Budget{
  public final long deadlineMs;public volatile boolean cancelled;
  public Budget(long startMs,long budgetMs){long b=Math.max(0,budgetMs);deadlineMs=startMs>Long.MAX_VALUE-b?Long.MAX_VALUE:startMs+b;}
  public String stopReason(long nowMs){if(cancelled)return "任务已取消";if(nowMs>deadlineMs)return "任务超时（预算耗尽）";return null;}
 }
 public static final class TempMeta{public String name;public long mtimeMs;public long size;public TempMeta(String n,long m,long s){name=n;mtimeMs=m;size=s;}}
 public static List<String> tempCleanupPlan(List<TempMeta> files,String prefix,long nowMs,long maxAgeMs){
  List<String> out=new ArrayList<>();if(files==null||prefix==null||prefix.isEmpty())return out;
  long newest=Long.MIN_VALUE;
  for(TempMeta f:files)if(f!=null&&f.name!=null&&f.name.startsWith(prefix))newest=Math.max(newest,f.mtimeMs);
  for(TempMeta f:files){
   if(f==null||f.name==null||!f.name.startsWith(prefix)||f.mtimeMs>=newest)continue;
   if(nowMs-f.mtimeMs>maxAgeMs&&!out.contains(f.name))out.add(f.name);
  }return out;
 }
 private static final Pattern[] SCRUB={
  Pattern.compile("(?i)(authorization\\s*[:=]\\s*)(?:bearer|basic|token)?\\s*[^\\s\"',}]+"),
  Pattern.compile("(?i)((?:cookie|set-cookie)\\s*[:=]\\s*)[^\\n\"']+"),
  Pattern.compile("(?i)(\"?(?:access_token|refresh_token|client_secret|accessToken|refreshToken|clientSecret|api_key|apikey|apiKey|password|passwd|secret|token|x-sign|x-sid|session(?![A-Za-z]))\"?\\s*[:=]\\s*\"?)[^\"\\s,&}]+"),
  Pattern.compile("(?i)([?&](?:access_token|refresh_token|client_secret|api_key|apikey|password|passwd|token|secret|x-sign|x-sid|session)=)[^&\\s\"']+"),
 };
 public static String scrubLog(String text){if(text==null)return "";String s=text;for(Pattern p:SCRUB)s=p.matcher(s).replaceAll("$1***");return s;}
}

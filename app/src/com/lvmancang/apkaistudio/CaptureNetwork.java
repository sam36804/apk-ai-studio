package com.lvmancang.apkaistudio;
import java.util.*;
import java.util.regex.*;
/** v5.8.0 抓包网络行为报告（计划第八章）：耗时/状态/重定向/重试/敏感字段。
 * 纪律：未知耗时明示不臆造；敏感字段只报字段名计数、永不回值（个人版亦然，
 * 值用 capture_get 单条取）；重试只称嫌疑（同归一键≥3），不冒充确证。 */
public final class CaptureNetwork{
 private CaptureNetwork(){}
 static final String[] SENSITIVE={"password","passwd","pwd","token","access_token","accesstoken","refresh_token","refreshtoken","api_key","apikey","secret","clientsecret","authorization","cookie","set-cookie","phone","mobile","email","idcard","id_card","otp","captcha"};
 public static long percentile(List<Long> sorted,int p){
  if(sorted.isEmpty())return -1;
  p=Math.max(0,Math.min(100,p));int idx=(int)Math.ceil(p/100.0*sorted.size())-1;
  return sorted.get(Math.max(0,Math.min(sorted.size()-1,idx)));
 }
 static String stripFrag(String u){int i=u.indexOf('#');return i>=0?u.substring(0,i):u;}
 public static Map<String,Integer> sensitiveFieldCounts(List<CaptureBlock.Entry> es){
  Map<String,Integer> out=new TreeMap<String,Integer>();
  Pattern kv=Pattern.compile("(?i)(?:^|[&?{,\\s;])\"?([A-Za-z_][A-Za-z0-9_-]{1,40})\"?\\s*[=:]");
  Pattern mp=Pattern.compile("(?i)name\\s*=\\s*\"([^\"]{1,60})\"");
  for(CaptureBlock.Entry e:es){
   Set<String> seen=new HashSet<String>();
   List<String> texts=Arrays.asList(e.url,e.requestBody);
   for(String t:texts){ if(t==null)continue;
    for(Pattern p:new Pattern[]{kv,mp}){Matcher m=p.matcher(t);
     while(m.find()){String k=m.group(1).replaceAll("([a-z0-9])([A-Z])","$1_$2").toLowerCase(Locale.ROOT).replace("-","_");
      String best=null; for(String s:SENSITIVE){String ss=s.replace("-","_"); if((k.equals(ss)||k.endsWith("_"+ss))&&(best==null||ss.length()>best.replace("-","_").length()))best=s;} if(best!=null)seen.add(best);}}
   }
   for(String h:e.headerNames){String kk=h.toLowerCase(Locale.ROOT).replace("-","_");
    String best=null;for(String s:SENSITIVE){String ss=s.replace("-","_");
     if((kk.equals(ss)||kk.endsWith("_"+ss))&&(best==null||ss.length()>best.replace("-","_").length()))best=s;}
    if(best!=null)seen.add(best);}
   for(String k:seen){Integer n=out.get(k);out.put(k,n==null?1:n+1);}
  }
  return out;
 }
 /** 重定向目标解析：绝对/协议相对//host/根路径/相对路径（含./ ../）统一成绝对 URL 再比链。 */
 static String resolveRedirect(String base,String loc){
  String ru=loc==null?"":stripFrag(loc.trim());
  if(ru.isEmpty()||base==null)return ru;
  java.util.regex.Matcher mm=Pattern.compile("(?i)^(https?)://([^/?#]+)(/[^?#]*)?").matcher(base);
  if(!mm.find())return ru;
  String scheme=mm.group(1),host=mm.group(2),path=mm.group(3)==null?"/":mm.group(3);
  if(ru.matches("(?i)^https?://.*"))return ru;
  if(ru.startsWith("//"))return scheme+":"+ru;
  String suffix="";int qi=ru.indexOf('?');if(qi>=0){suffix=ru.substring(qi);ru=ru.substring(0,qi);}
  if(ru.isEmpty())return scheme.toLowerCase(Locale.ROOT)+"://"+host+path+suffix;
  String merged;
  if(ru.startsWith("/"))merged=ru;
  else{int slash=path.lastIndexOf('/');merged=(slash>=0?path.substring(0,slash+1):"/")+ru;}
  ArrayDeque<String> parts=new ArrayDeque<String>();
  for(String seg:merged.split("/")){if(seg.isEmpty()||seg.equals("."))continue;
   if(seg.equals("..")){if(!parts.isEmpty())parts.pollLast();}
   else parts.addLast(seg);}
  StringBuilder out=new StringBuilder(scheme.toLowerCase(Locale.ROOT)).append("://").append(host);
  for(String seg:parts)out.append('/').append(seg);
  if(parts.isEmpty())out.append('/');
  return out.append(suffix).toString();
 }
 public static String report(CaptureBlock.ImportResult r){
  List<CaptureBlock.Entry> es=r.entries;
  StringBuilder b=new StringBuilder("网络行为报告（条目 ").append(es.size())
   .append("，口径 ").append(CaptureBlock.MODE_PUBLIC.equals(r.mode)?"公开版脱敏":"个人版完整").append("）\n");
  List<Long> durs=new ArrayList<Long>(); int unknownDur=0,err=0,unknownStatus=0,invalidStatus=0,redir=0,chainHit=0,entryIdx=-1;
  Map<String,int[]> byHost=new LinkedHashMap<String,int[]>();
  List<String> allUrls=new ArrayList<String>();
  for(CaptureBlock.Entry e:es) allUrls.add(stripFrag(e.url==null?"":e.url));
  List<CaptureBlock.Entry> slowest=new ArrayList<CaptureBlock.Entry>();
  for(CaptureBlock.Entry e:es){entryIdx++;
   if(e.durationMs>=0){durs.add(e.durationMs);slowest.add(e);} else unknownDur++;
   if(e.status>=400&&e.status<=599)err++;else if(e.status<=0)unknownStatus++;else if(e.status<100||e.status>599)invalidStatus++;
   if(e.status>=300&&e.status<400){redir++;
    String ru=resolveRedirect(e.url,e.redirectUrl);
     boolean later=false;for(int j=entryIdx+1;j<allUrls.size();j++)if(allUrls.get(j).equals(ru)){later=true;break;}
     if(!ru.isEmpty()&&later)chainHit++;}
   String host=e.host==null||e.host.isEmpty()?"(未知域名)":e.host;int[] h=byHost.get(host); if(h==null){h=new int[3];byHost.put(host,h);}
   h[0]++; if(e.status>=400&&e.status<=599)h[1]++; if(e.durationMs>=0)h[2]++;
  }
  Collections.sort(durs);
  b.append("耗时: 已知 ").append(durs.size()).append(" 条，未知 ").append(unknownDur).append(" 条（未知不计入分位，不臆造）");
  if(!durs.isEmpty())b.append("，p50=").append(percentile(durs,50)).append("ms p95=").append(percentile(durs,95))
   .append("ms max=").append(durs.get(durs.size()-1)).append("ms");
  b.append("\n错误: ").append(err).append(" 条（状态400-599），状态未知 ").append(unknownStatus).append(" 条，非法状态码 ").append(invalidStatus).append(" 条（均不计入错误率分母）");
  int knownStatus=es.size()-unknownStatus-invalidStatus;
  if(knownStatus>0)b.append("，错误率 ").append(String.format(Locale.US,"%.1f%%",100.0*err/knownStatus));
  b.append("\n重定向: ").append(redir).append(" 条，其中目标 URL 在抓包内出现（链可确认）").append(chainHit).append(" 条");
  Collections.sort(slowest,new Comparator<CaptureBlock.Entry>(){
   public int compare(CaptureBlock.Entry a,CaptureBlock.Entry c){int d=Long.compare(c.durationMs,a.durationMs);return d!=0?d:Integer.compare(a.id,c.id);}});
  if(!slowest.isEmpty()){b.append("\n最慢: ");
   for(int i=0;i<Math.min(5,slowest.size());i++){CaptureBlock.Entry e=slowest.get(i);
    String sp=CaptureBlock.pathTemplate(e.path); b.append("#").append(e.id).append(" ").append(e.host).append(sp.length()>60?sp.substring(0,60)+"…":sp)
     .append(" ").append(e.durationMs).append("ms; ");}}
  Map<Integer,Integer> dup=CaptureBlock.dupCounts(es);
  Set<String> retryKeys=new LinkedHashSet<String>(); int retryEntries=0;
  for(CaptureBlock.Entry e:es){Integer n=dup.get(e.id);
   if(n!=null&&n>=3){retryEntries++;retryKeys.add(e.method+" "+e.host+CaptureBlock.pathTemplate(e.path)+" ×"+n);}}
  b.append("\n重试嫌疑: ").append(retryKeys.size()).append(" 组同归一请求≥3 次（涉及 ").append(retryEntries)
   .append(" 条；仅嫌疑，轮询/埋点亦可如此，需人工确认）");
  int shown=0; for(String k:retryKeys){if(shown++>=5)break;b.append("\n- ").append(k);}
  if(retryKeys.size()>5)b.append("\n…其余 ").append(retryKeys.size()-5).append(" 组未展示");
  Map<String,Integer> sens=sensitiveFieldCounts(es);
  b.append("\n敏感字段（只计数不回值，值用 capture_get 单条取）: ");
  if(sens.isEmpty())b.append("未检出常见敏感字段名（不等于无敏感数据）");
  else{List<String> parts=new ArrayList<String>();
   for(Map.Entry<String,Integer> kv:sens.entrySet())parts.add(kv.getKey()+"×"+kv.getValue()+"条");
   b.append(CaptureBlock.join(parts," "));}
  List<Map.Entry<String,int[]>> hosts=new ArrayList<Map.Entry<String,int[]>>(byHost.entrySet());
  Collections.sort(hosts,new Comparator<Map.Entry<String,int[]>>(){
   public int compare(Map.Entry<String,int[]> a,Map.Entry<String,int[]> c){
    if(c.getValue()[0]!=a.getValue()[0])return c.getValue()[0]-a.getValue()[0];
    return a.getKey().compareTo(c.getKey());}});
  b.append("\n域名（共 ").append(hosts.size()).append("，前 ").append(Math.min(10,hosts.size())).append("）:");
  for(int i=0;i<Math.min(10,hosts.size());i++){Map.Entry<String,int[]> h=hosts.get(i);
   b.append("\n- ").append(h.getKey()).append(" ").append(h.getValue()[0]).append("条 错误").append(h.getValue()[1])
    .append(" 耗时已知").append(h.getValue()[2]).append("条");}
  b.append("\n注: WebSocket 等非 HTTP 帧本链路未采集，不冒充支持；动态拼接/加密域名定位不确定性见 capture 定位证据。");
  return b.toString();
 }
}

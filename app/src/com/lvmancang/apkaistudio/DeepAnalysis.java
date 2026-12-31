package com.lvmancang.apkaistudio;
import java.io.*;
import java.util.*;
import java.util.regex.*;
import java.util.zip.*;
/** v5.6.0 APK 深度分析与代码关联（计划第六章）：统一模型概览、
 * 多 dex 重复定义、继承/实现、静态调用路径、混淆候选排序、
 * APK 差异的权限/域名/类方法增删。全部只读、带证据定位；
 * 反射/JNI/动态加载/invoke-custom 静态不可确认，明示不确定，
 * 字符串命中不等于业务功能认定。 */
public final class DeepAnalysis{
 private DeepAnalysis(){}
 static int clamp(int v,int d,int max){return v<=0?d:Math.min(v,max);}
 static String nz(String s){return s==null?"":s;}
 public static String overview(DexIndex idx){
  DexIndex.Stats s=idx.stats();StringBuilder b=new StringBuilder();
  b.append("统一分析模型（证据来源 DexIndex 指令扫描）\n");
  b.append("dex=").append(s.dexCount).append(" bytes=").append(s.totalBytes)
   .append(" definedClasses=").append(s.definedClasses)
   .append(" referencedOnlyClasses=").append(s.referencedOnlyClasses)
   .append(" definedMethods=").append(s.definedMethods)
   .append(" definedFields=").append(s.definedFields)
   .append(" distinctStrings=").append(s.distinctStrings)
   .append(" codeReferencedStrings=").append(s.codeReferencedStrings).append('\n');
  b.append("duplicateClassDefs=").append(s.duplicateClassDefs)
   .append(" scannedMethods=").append(s.scannedMethods)
   .append(" codeRefs=").append(s.codeRefs)
   .append(" storedRefs=").append(idx.storedRefCount()).append('\n');
  if(s.codeRefs>idx.storedRefCount())b.append("注：xref 存储已封顶，调用图/候选只基于已存引用，总数以 codeRefs 为准，不报完整。\n");
  b.append("静态不确定：invokeCustomRefs=").append(s.invokeCustomRefs)
   .append(" methodHandleTypeRefs=").append(s.methodHandleTypeRefs)
   .append(" malformedCodeRefs=").append(s.malformedCodeRefs)
   .append("；反射/JNI/动态加载目标静态分析不确定。\n");
  b.append(duplicates(idx,20));
  return b.toString();
 }
 public static String duplicates(DexIndex idx,int limit){
  limit=clamp(limit,50,500);StringBuilder b=new StringBuilder("重复定义（多 dex 冲突，首定义为准其余列明）：\n");
  int n=0,total=0,ct=0,mt=0,ft=0;
  for(DexIndex.ClassEntry e:idx.classes())if(e.definedCount>1){total++;ct++;if(n<limit){b.append("class ").append(e.descriptor).append(" x").append(e.definedCount).append(" firstDex=").append(e.dexIndex).append('\n');n++;}}
  for(DexIndex.MethodEntry e:idx.methods())if(e.definitionCount>1){total++;mt++;if(n<limit){b.append("method ").append(e.full).append(" x").append(e.definitionCount).append(" firstDex=").append(e.dexIndex).append('\n');n++;}}
  for(DexIndex.FieldEntry e:idx.fields())if(e.definitionCount>1){total++;ft++;if(n<limit){b.append("field ").append(e.full).append(" x").append(e.definitionCount).append(" firstDex=").append(e.dexIndex).append('\n');n++;}}
  b.append("total=").append(total).append(" (class=").append(ct).append(" method=").append(mt).append(" field=").append(ft).append(") shown=").append(n);
  if(total>n)b.append("（截断）");
  return b.append('\n').toString();
 }
 public static String inheritance(DexIndex idx,String query,int limit){
  limit=clamp(limit,50,500);
  DexIndex.ClassEntry e;
  try{e=idx.classEntry(query);}catch(Exception ex){return "ERROR: "+ex.getMessage();}
  if(e==null)return "ERROR: 类不存在："+query;
  StringBuilder b=new StringBuilder();
  b.append(e.descriptor).append(" defined=").append(e.defined).append(" dex=").append(e.dexIndex).append('\n');
  b.append("superclass=").append(nz(e.superclass)).append(" interfaces=").append(e.interfaces).append('\n');
  // 祖先链（防环）
  b.append("ancestors:");Set<String> seen=new HashSet<String>();String cur=e.superclass;int depth=0;
  while(cur!=null&&seen.add(cur)&&depth++<64){b.append(' ').append(cur);DexIndex.ClassEntry p=null;try{p=idx.classEntry(cur);}catch(Exception ignored){}cur=p==null?null:p.superclass;}
  if(depth>=64)b.append("（深度截断/疑似环）");
  b.append('\n');
  // v5.7.0: 直接+传递子类/实现类（旧版只算直接，传递实现漏报）
  Map<String,List<DexIndex.ClassEntry>> children=new HashMap<String,List<DexIndex.ClassEntry>>();
  for(DexIndex.ClassEntry c:idx.definedClasses()){
   if(c.superclass!=null){List<DexIndex.ClassEntry> l=children.get(c.superclass);if(l==null){l=new ArrayList<DexIndex.ClassEntry>();children.put(c.superclass,l);}l.add(c);}
   if(c.interfaces!=null)for(String it:c.interfaces){List<DexIndex.ClassEntry> l=children.get(it);if(l==null){l=new ArrayList<DexIndex.ClassEntry>();children.put(it,l);}if(!l.contains(c))l.add(c);}
  }
  int direct=0;List<DexIndex.ClassEntry> dl=children.get(e.descriptor);if(dl!=null)direct=dl.size();
  Set<String> seen2=new HashSet<String>();seen2.add(e.descriptor);
  ArrayDeque<DexIndex.ClassEntry> q=new ArrayDeque<DexIndex.ClassEntry>();
  if(dl!=null)for(DexIndex.ClassEntry c:dl)if(seen2.add(c.descriptor))q.add(c);
  int shown=0,transitive=0;
  while(!q.isEmpty()){DexIndex.ClassEntry c=q.poll();transitive++;
   if(shown<limit){b.append("descendant ").append(c.descriptor).append(" dex=").append(c.dexIndex).append('\n');shown++;}
   List<DexIndex.ClassEntry> l=children.get(c.descriptor);if(l!=null)for(DexIndex.ClassEntry x:l)if(seen2.add(x.descriptor))q.add(x);}
  b.append("directDescendants=").append(direct).append(" transitiveDescendants=").append(transitive).append(" shown=").append(shown).append("（含子类与实现类，传递闭包）\n");
  return b.toString();
 }
 static String resolveMethod(DexIndex idx,String q,StringBuilder err){
  q=nz(q).trim();if(q.isEmpty()){err.append("方法查询为空，请给完整签名");return null;}List<String> hits=new ArrayList<String>();int hitTotal=0;
  for(DexIndex.MethodEntry m:idx.methods()){
   if(m.full.equals(q))return m.full;
   if(m.full.contains(q)){hitTotal++;if(hits.size()<20)hits.add(m.full);}
  }
  if(hitTotal==1)return hits.get(0);
  if(hits.isEmpty())err.append("方法不存在：").append(q);
  else{err.append("方法歧义 ").append(hitTotal).append(" 个，请给完整签名，例：");
   for(int i=0;i<Math.min(5,hits.size());i++)err.append(' ').append(hits.get(i));}
  return null;
 }
 public static String callPath(DexIndex idx,String from,String to,int maxDepth){
  maxDepth=clamp(maxDepth,6,12);StringBuilder err=new StringBuilder();
  String src=resolveMethod(idx,from,err);if(src==null)return "ERROR: "+err;
  String dst=resolveMethod(idx,to,err);if(dst==null)return "ERROR: "+err;
  Map<String,List<DexIndex.Ref>> out=new HashMap<String,List<DexIndex.Ref>>();
  for(DexIndex.Ref r:idx.callEdges()){
   List<DexIndex.Ref> l=out.get(r.fromMethod);if(l==null){l=new ArrayList<DexIndex.Ref>();out.put(r.fromMethod,l);}l.add(r);
  }
  // BFS
  Map<String,DexIndex.Ref> prev=new HashMap<String,DexIndex.Ref>();
  Map<String,Integer> dist=new HashMap<String,Integer>();
  ArrayDeque<String> queue=new ArrayDeque<String>();queue.add(src);dist.put(src,0);
  while(!queue.isEmpty()){
   String cur=queue.poll();int d=dist.get(cur);
   if(cur.equals(dst))break;if(d>=maxDepth)continue;
   List<DexIndex.Ref> edges=out.get(cur);if(edges==null)continue;
   for(DexIndex.Ref r:edges)if(!dist.containsKey(r.target)){dist.put(r.target,d+1);prev.put(r.target,r);queue.add(r.target);}
  }
  StringBuilder b=new StringBuilder();
  if(!dist.containsKey(dst)){
   b.append("静态调用路径未找到（深度≤").append(maxDepth).append("）：")
    .append(src).append(" -> ").append(dst)
    .append("\n注：反射/JNI/动态加载/invoke-custom/封顶截断都可能断链，未找到不等于运行时不调用。\n");
   return b.toString();
  }
  List<DexIndex.Ref> path=new ArrayList<DexIndex.Ref>();String cur=dst;
  while(!cur.equals(src)){DexIndex.Ref r=prev.get(cur);if(r==null)break;path.add(r);cur=r.fromMethod;}
  Collections.reverse(path);
  b.append("静态调用路径 ").append(path.size()).append(" 跳：\n").append(src).append('\n');
  for(DexIndex.Ref r:path)b.append(" -[dex").append(r.dexIndex).append(" @").append(r.pc).append(' ').append(r.opcodeName).append("]-> ").append(r.target).append('\n');
  b.append("注：静态边证据如上；运行时分派/反射可能走其他实现。\n");
  return b.toString();
 }
 static final class Cand{String method;int score;Set<String> strings=new HashSet<String>();List<String> evidence=new ArrayList<String>();boolean nameHit;}
 public static String candidates(DexIndex idx,String keyword,int limit){
  keyword=nz(keyword).trim();if(keyword.isEmpty())return "ERROR: 填关键词/特征字符串";
  limit=clamp(limit,20,100);String low=keyword.toLowerCase(Locale.ROOT);
  Map<String,Cand> map=new LinkedHashMap<String,Cand>();
  int matchedStrings=0,scanned=0;boolean truncated=false;
  for(String s:idx.strings()){
   if(!s.toLowerCase(Locale.ROOT).contains(low))continue;
   matchedStrings++;if(scanned>=200){truncated=true;continue;}scanned++;
   DexIndex.XrefResult xr;
   try{xr=idx.xrefString(s,100);}catch(Exception e){continue;}
   for(DexIndex.Ref r:xr.codeRefs){
    Cand c=map.get(r.fromMethod);if(c==null){c=new Cand();c.method=r.fromMethod;map.put(r.fromMethod,c);}
    if(c.strings.add(s))c.score+=s.equals(keyword)?40:20;
    String ev="dex"+r.dexIndex+" @"+r.pc+" "+r.opcodeName+" string="+truncate(s,80);if(c.evidence.size()<5&&!c.evidence.contains(ev))c.evidence.add(ev);
   }
  }
  for(DexIndex.MethodEntry m:idx.methods())if(m.defined&&m.full.toLowerCase(Locale.ROOT).contains(low)&&!map.containsKey(m.full)){Cand c=new Cand();c.method=m.full;map.put(m.full,c);}
  for(Cand c:map.values()){
   String ml=c.method.toLowerCase(Locale.ROOT);
   if(ml.contains(low)){c.score+=15;c.nameHit=true;}
   if(c.strings.size()>1)c.score+=Math.min(20,(c.strings.size()-1)*10);
  }
  List<Cand> list=new ArrayList<Cand>(map.values());
  Collections.sort(list,new Comparator<Cand>(){public int compare(Cand a,Cand b){int d=b.score-a.score;return d!=0?d:a.method.compareTo(b.method);}});
  StringBuilder b=new StringBuilder();
  b.append("候选定位 keyword=").append(keyword).append(" matchedStrings=").append(matchedStrings)
   .append(" scannedStrings=").append(scanned).append(truncated?"（字符串扫描截断200）":"")
   .append(" candidates=").append(list.size()).append('\n');
  int shown=0;
  for(Cand c:list){if(shown++>=limit)break;
   String conf=c.score>=70&&c.nameHit&&c.strings.size()>1?"中高":c.score>=40?"中":"低";
   b.append('#').append(shown).append(" score=").append(c.score).append(" confidence=").append(conf)
    .append(" ").append(c.method).append(" distinctStrings=").append(c.strings.size())
    .append(c.nameHit?" nameHit":"").append('\n');
   for(String ev:c.evidence)b.append("  evidence ").append(ev).append('\n');
  }
  b.append("注：仅凭字符串不认定业务功能；置信为排序参考，须结合调用链/jadx 上下文人工确认。\n");
  return b.toString();
 }
 static String truncate(String s,int max){return s.length()<=max?s:s.substring(0,max)+"…";}
 // ---- APK 差异扩展 ----
 static final Pattern DOMAIN=Pattern.compile("(?i)(?:https?://|wss?://)(?:[^/@\\s]+@)?([a-z0-9-]+(?:\\.[a-z0-9-]+)+)");
 public static Set<String> extractDomains(Collection<String> strings){
  Set<String> out=new TreeSet<String>();
  for(String s:strings){Matcher m=DOMAIN.matcher(nz(s));while(m.find())out.add(m.group(1).toLowerCase(Locale.ROOT));}
  return out;
 }
 public static String diffSets(String name,Set<String> a,Set<String> b,int limit){
  limit=clamp(limit,50,500);
  Set<String> added=new TreeSet<String>(b);added.removeAll(a);
  Set<String> removed=new TreeSet<String>(a);removed.removeAll(b);
  StringBuilder sb=new StringBuilder();
  sb.append(name).append(": A=").append(a.size()).append(" B=").append(b.size())
    .append(" added=").append(added.size()).append(" removed=").append(removed.size()).append('\n');
  int n=0;for(String s:added){if(n++>=limit)break;sb.append(" + ").append(s).append('\n');}
  n=0;for(String s:removed){if(n++>=limit)break;sb.append(" - ").append(s).append('\n');}
  if(added.size()>limit||removed.size()>limit)sb.append("（样本截断，计数为全量）\n");
  return sb.toString();
 }
 static final class ApkSide{Set<String> perms=new TreeSet<String>(),domains=new TreeSet<String>(),
  classes=new TreeSet<String>(),methods=new TreeSet<String>();String pkg="",version="";String error="";boolean dexOk=false,manifestOk=false;}
 static ApkSide readSide(File apk){
  ApkSide side=new ApkSide();
  try{
   ZipFile zip=new ZipFile(apk);List<byte[]> dexes=new ArrayList<byte[]>();long total=0;
   Set<String> seenNames=new HashSet<String>();boolean dexSkipped=false;
   try{
    Enumeration<? extends ZipEntry> en=zip.entries();
    while(en.hasMoreElements()){ZipEntry e=en.nextElement();String n=e.getName();
     if(!seenNames.add(n)&&(n.equals("AndroidManifest.xml")||n.matches("classes\\d*\\.dex"))){side.error=side.error+"重复条目拒绝深度差异:"+n+";";dexSkipped=true;continue;}
     if(n.equals("AndroidManifest.xml")){
      byte[] data=readEntry(zip,e,8L*1024*1024);Axml.Info in=Axml.parse(data);
      side.pkg=nz(in.pkg);side.version=nz(in.versionName)+"/"+in.versionCode;
      side.perms.addAll(in.permissions);side.manifestOk=true;
     }else if(n.matches("classes\\d*\\.dex")){
      if(e.getSize()>64L*1024*1024){side.error=side.error+"dex 超 64MB 跳过类方法差异："+n+";";dexSkipped=true;continue;}
      byte[] data=readEntry(zip,e,64L*1024*1024);total+=data.length;
      if(total>128L*1024*1024){side.error=side.error+"dex 总量超 128MB 跳过类方法差异;";dexSkipped=true;dexes.clear();continue;}
      dexes.add(data);
     }
    }
   }finally{zip.close();}
   if(!dexes.isEmpty()&&!dexSkipped){side.dexOk=true;
    DexIndex idx=new DexIndex(dexes);
    for(DexIndex.ClassEntry c:idx.definedClasses())side.classes.add(c.descriptor);
    for(DexIndex.MethodEntry m:idx.methods())if(m.defined)side.methods.add(m.full);
    side.domains=extractDomains(idx.strings());idx.close();
   }
  }catch(Exception e){side.error=e.getClass().getSimpleName()+": "+nz(e.getMessage());}
  return side;
 }
 static byte[] readEntry(ZipFile zip,ZipEntry e,long cap)throws IOException{
  InputStream in=zip.getInputStream(e);ByteArrayOutputStream out=new ByteArrayOutputStream();
  byte[] buf=new byte[65536];int n;long total=0;
  try{while((n=in.read(buf))>0){total+=n;if(total>cap)throw new IOException("条目超上限 "+e.getName());out.write(buf,0,n);}}
  finally{in.close();}
  return out.toByteArray();
 }
 public static String apkDiffExtra(File a,File b){
  ApkSide x=readSide(a),y=readSide(b);StringBuilder sb=new StringBuilder("\n深度差异（Manifest/DEX 解析）：\n");
  sb.append("A pkg=").append(x.pkg).append(" version=").append(x.version)
    .append(" B pkg=").append(y.pkg).append(" version=").append(y.version).append('\n');
  if(!x.error.isEmpty())sb.append("A 解析降级：").append(x.error).append('\n');
  if(!y.error.isEmpty())sb.append("B 解析降级：").append(y.error).append('\n');
  if(x.manifestOk&&y.manifestOk)sb.append(diffSets("permissions",x.perms,y.perms,50));
  else sb.append("permissions: 不可用（Manifest 解析降级，不报假差异）\n");
  if(x.dexOk&&y.dexOk){
   sb.append(diffSets("domains(URL字符串)",x.domains,y.domains,50));
   sb.append(diffSets("definedClasses",x.classes,y.classes,30));
   sb.append(diffSets("definedMethods",x.methods,y.methods,30));
  }else sb.append("domains/definedClasses/definedMethods: 不可用（dex 解析降级/超限/重复条目，不报假增删）\n");
  sb.append("注：混淆改名会表现为类/方法增删；域名只来自明文 URL 字符串，拼接/加密域名不可见。\n");
  return sb.toString();
 }
}

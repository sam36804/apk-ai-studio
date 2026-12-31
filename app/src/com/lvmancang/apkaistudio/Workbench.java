package com.lvmancang.apkaistudio;
import java.io.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
/** v6.0.0 统一工作台（计划第十章）：五大中心证据盘点 + 统一项目模型校验
 * + 统一交付报告（只读）。纪律：文件存在只算证据、不等于功能成功；
 * 无证据报"未验证"不报"未做/失败"；扫描有界，截断/不可读/损坏明示
 * 并降 PARTIAL；不显示虚假百分比；不写任何文件（旧项目不静默迁移）。 */
public final class Workbench{
 private Workbench(){}
 static final int MAX_ENTRIES=20000, MAX_DEPTH=12, MAX_APK_LIST=10;
 static final long MAX_HASH_BYTES=128L*1024*1024;
 static final String[] CENTERS={"AI开发中心","APK分析中心","APK修改中心","抓包分析中心","插件开发中心"};

 static String rel(File root,File f){
  String r=root.getAbsolutePath(),p=f.getAbsolutePath();
  return (p.equals(r)||p.startsWith(r+File.separator))?p.substring(r.length()).replace('\\','/').replaceAll("^/",""):f.getName();
 }
 static String safe(String x){return x==null?"":x.replaceAll("[\\r\\n\\t\\p{Cntrl}]","?");}
 static long satAdd(long a,long b){long v=a+b;return v<0?Long.MAX_VALUE:v;}
 static int centerOf(String rel,String name){
  String low=rel.toLowerCase(Locale.ROOT), n=name.toLowerCase(Locale.ROOT);
  if(low.startsWith(".ai/")||n.contains("task_plan")||n.contains("checkpoint")
     ||n.contains("project_memory")||n.equals("todo.md"))return 0;
  if(low.startsWith("captures/")||n.endsWith(".har")
     ||(n.contains("capture")&&(n.endsWith(".json")||n.endsWith(".md"))))return 3;
  if(low.startsWith("plugins/")||n.contains("plugin")||n.contains("lsposed")
     ||n.contains("recorder")||n.contains("ui_rule"))return 4;
  if(n.endsWith(".smali")||low.startsWith(".snapshots/")||low.startsWith("out/")
     ||low.startsWith("output/")||n.endsWith(".apk"))return 2;
  if(n.endsWith(".dex")||n.equals("androidmanifest.xml")||n.endsWith(".arsc")
     ||low.startsWith("analysis/")||n.contains("deep_analysis"))return 1;
  return -1;
 }
 static String sha256(File f){
  try{MessageDigest md=MessageDigest.getInstance("SHA-256");
   InputStream in=new FileInputStream(f);byte[] buf=new byte[65536];int k;
   long total=0,limit=f.length();
   try{while((k=in.read(buf))>0){total+=k;if(total>limit)return null;md.update(buf,0,k);}
    if(total!=limit)return null;}finally{in.close();}
   StringBuilder sb=new StringBuilder();
   for(byte b:md.digest())sb.append(String.format(Locale.US,"%02x",b&0xff));
   return sb.toString();
  }catch(Exception e){return null;}
 }

 // 严格 JSON 校验（桌面无 org.json 实现）：整串须为单个 JSON 对象，
 // 尾随垃圾/尾逗号/未闭合字符串一律拒绝，防正则蒙混假证据。
 static final class JsonChk{final String s;int i;JsonChk(String s){this.s=s;}
  void ws(){while(i<s.length()&&(s.charAt(i)==' '||s.charAt(i)=='\t'||s.charAt(i)=='\n'||s.charAt(i)=='\r'))i++;}
  boolean lit(String t){if(s.startsWith(t,i)){i+=t.length();return true;}return false;}
  boolean str(){if(i>=s.length()||s.charAt(i)!='"')return false;i++;
   while(i<s.length()){char c=s.charAt(i++);
    if(c=='"')return true;if(c<0x20)return false;
    if(c=='\\'){if(i>=s.length())return false;char e=s.charAt(i++);
     if(e=='u'){if(i+4>s.length())return false;
      for(int k=0;k<4;k++)if(Character.digit(s.charAt(i+k),16)<0)return false;i+=4;}
     else if("\"\\/bfnrt".indexOf(e)<0)return false;}}
   return false;}
  boolean num(){int st=i;if(i<s.length()&&s.charAt(i)=='-')i++;
   if(i>=s.length())return false;
   if(s.charAt(i)=='0')i++;else if(s.charAt(i)>='1'&&s.charAt(i)<='9')
    while(i<s.length()&&Character.isDigit(s.charAt(i)))i++;else return false;
   if(i<s.length()&&s.charAt(i)=='.'){i++;int d=i;
    while(i<s.length()&&Character.isDigit(s.charAt(i)))i++;if(i==d)return false;}
   if(i<s.length()&&(s.charAt(i)=='e'||s.charAt(i)=='E')){i++;
    if(i<s.length()&&(s.charAt(i)=='+'||s.charAt(i)=='-'))i++;int d=i;
    while(i<s.length()&&Character.isDigit(s.charAt(i)))i++;if(i==d)return false;}
   return i>st;}
  boolean val(int depth){if(depth>32)return false;ws();if(i>=s.length())return false;
   char c=s.charAt(i);
   if(c=='{')return obj(depth);if(c=='['){i++;ws();
    if(i<s.length()&&s.charAt(i)==']'){i++;return true;}
    while(true){if(!val(depth+1))return false;ws();
     if(i>=s.length())return false;
     if(s.charAt(i)==','){i++;continue;}
     if(s.charAt(i)==']'){i++;return true;}return false;}}
   if(c=='"')return str();if(c=='t')return lit("true");
   if(c=='f')return lit("false");if(c=='n')return lit("null");
   return num();}
  boolean obj(int depth){if(depth>32||i>=s.length()||s.charAt(i)!='{')return false;
   i++;ws();if(i<s.length()&&s.charAt(i)=='}'){i++;return true;}
   while(true){ws();if(!str())return false;ws();
    if(i>=s.length()||s.charAt(i)!=':')return false;i++;
    if(!val(depth+1))return false;ws();if(i>=s.length())return false;
    if(s.charAt(i)==','){i++;continue;}
    if(s.charAt(i)=='}'){i++;return true;}return false;}}}
 static boolean isJsonObject(String s){if(s==null)return false;
  JsonChk j=new JsonChk(s);j.ws();if(!j.obj(0))return false;j.ws();
  return j.i==s.length();}
 static int countKey(String s,String k){int n=0,idx=0;
  while((idx=s.indexOf(k,idx))>=0){n++;idx+=k.length();}return n;}
 /** 目录内是否存在非空普通文件（有界、跳符号链接）；空目录/空子目录不算证据。 */
 static boolean hasNonEmptyFile(File dir,int depth,int[] budget){
  if(dir==null||depth>12||budget[0]<=0)return false;
  File[] kids=dir.listFiles();if(kids==null)return false;
  for(File k:kids){if(--budget[0]<0)return false;
   if(Files.isSymbolicLink(k.toPath()))continue;
   if(k.isFile()&&k.length()>0)return true;
   if(k.isDirectory()&&hasNonEmptyFile(k,depth+1,budget))return true;}
  return false;}
 /** D/G 证据直查（不靠报告正文子串，防路径名伪造/误伤）：
  * [0]=有非空 APK，[1]=有非空交付/复核报告；有界扫描、跳符号链接。 */
 static boolean[] deliverableEvidence(File ws){
  boolean[] out=new boolean[2];int entries=0;
  ArrayDeque<Object[]> stack=new ArrayDeque<Object[]>();
  stack.push(new Object[]{ws,0});
  while(!stack.isEmpty()&&( !out[0]||!out[1])){
   Object[] cur=stack.pop();File dir=(File)cur[0];int depth=(Integer)cur[1];
   File[] kids=dir.listFiles();if(kids==null)continue;
   for(File k:kids){if(++entries>MAX_ENTRIES)return out;
    if(Files.isSymbolicLink(k.toPath()))continue;
    if(k.isDirectory()){if(depth<MAX_DEPTH)stack.push(new Object[]{k,depth+1});continue;}
    if(!k.isFile()||k.length()<=0)continue;
    String n=k.getName().toLowerCase(Locale.ROOT);
    if(n.endsWith(".apk"))out[0]=true;
    if(n.endsWith("_report.md")||n.contains("交付报告")||n.contains("复核报告"))out[1]=true;}}
  return out;}
 /** 项目清单校验：.ai/project.json（schemaVersion/name/inputSha256）。
  * 缺失=旧项目未迁移（明示不静默建）；损坏/字段非法=fail-closed 报问题。 */
 static String projectManifest(File ws){
  File f=new File(ws,".ai/project.json");
  if(Files.isSymbolicLink(new File(ws,".ai").toPath())||Files.isSymbolicLink(f.toPath()))return "项目模型: ERROR .ai/project.json 是符号链接，拒绝读取越界证据";
  if(!f.isFile())return "项目模型: 无 .ai/project.json（旧项目未迁移，只读盘点不静默创建/覆盖；新建项目应写 schemaVersion=1 清单）";
  if(f.length()>65536)return "项目模型: ERROR .ai/project.json 过大（"+f.length()+"B>64KB），拒绝解析、不得覆盖";
  String s;
  try{s=new String(Files.readAllBytes(f.toPath()),"UTF-8");}
  catch(Exception e){return "项目模型: ERROR .ai/project.json 读取失败 "+e.getMessage();}
  if(!isJsonObject(s))return "项目模型: ERROR .ai/project.json 不是 JSON 对象（合法性校验失败）（fail-closed 不覆盖）";
  java.util.regex.Matcher mv=java.util.regex.Pattern.compile("\"schemaVersion\"\\s*:\\s*(\\d+)(?![\\d.])").matcher(s);
  if(!mv.find())return "项目模型: ERROR .ai/project.json 缺 schemaVersion（损坏或旧格式，fail-closed 不覆盖）";
  String vs=mv.group(1).replaceFirst("^0+(?!$)","");
  if(!vs.equals("1"))return "项目模型: ERROR schemaVersion="+safe(vs.length()>20?vs.substring(0,20)+"…":vs)+" 本版只认 1（需迁移方案，不静默降级读取）";
  java.util.regex.Matcher mn=java.util.regex.Pattern.compile("\"name\"\\s*:\\s*\"([^\"]*)\"").matcher(s);
  if(!mn.find()||mn.group(1).trim().isEmpty())return "项目模型: ERROR .ai/project.json 缺非空 name";
  java.util.regex.Matcher mh=java.util.regex.Pattern.compile("\"inputSha256\"\\s*:\\s*\"([0-9a-fA-F]*)\"").matcher(s);
  boolean hasHash=mh.find()&&!mh.group(1).isEmpty();
  if(hasHash&&!ProjectOps.isValidSha256(mh.group(1)))
   return "项目模型: ERROR inputSha256 不是 64 位 hex（证据不可信）";
  if(countKey(s,"\"schemaVersion\"")>1||countKey(s,"\"name\"")>1||countKey(s,"\"inputSha256\"")>1)
   return "项目模型: ERROR .ai/project.json 关键字段重复（歧义清单 fail-closed）";
  if(mn.group(1).length()>200)return "项目模型: ERROR name 过长";
  return "项目模型: OK schemaVersion=1 name="+safe(mn.group(1))
   +(hasHash?" inputSha256 已登记":" inputSha256 未登记（输入证据缺项）");
 }
 /** v7.4.0 旧格式 project.json 自动迁移：缺 schemaVersion（且为
  *  合法 JSON 对象、无重复关键字段）时备份原文件为
  *  project.json.bak-<ts> 后补 schemaVersion=1（缺 name 时用工作区
  *  目录名）；失败明示且不覆盖原文件。返回迁移说明，空=无需迁移。 */
 static String migrateProjectManifest(File ws){
  try{
   File ai=new File(ws,".ai"),f=new File(ai,"project.json");
   if(Files.isSymbolicLink(ai.toPath())||Files.isSymbolicLink(f.toPath()))
    return "";
   if(!f.isFile()||f.length()>65536)return "";
   String s=new String(Files.readAllBytes(f.toPath()),"UTF-8");
   if(!isJsonObject(s))return "";
   if(s.contains("\"schemaVersion\""))return "";
   if(countKey(s,"\"name\"")>1)return "";
   String name=ws.getName();
   java.util.regex.Matcher mn=java.util.regex.Pattern.compile(
     "\"name\"\\s*:\\s*\"([^\"]*)\"").matcher(s);
   boolean hasName=mn.find()&&!mn.group(1).trim().isEmpty();
   String trimmed=s.trim();
   String inner=trimmed.substring(1,trimmed.length()-1).trim();
   StringBuilder nb=new StringBuilder("{\"schemaVersion\":1");
   if(!hasName)nb.append(",\"name\":\"")
     .append(name.replace("\\","\\\\").replace("\"","\\\""))
     .append("\"");
   if(!inner.isEmpty())nb.append(",").append(inner);
   nb.append("}");
   String migrated=nb.toString();
   if(!isJsonObject(migrated))
    return "项目模型迁移失败：迁移后 JSON 不合法，未覆盖原文件";
   String ts=new java.text.SimpleDateFormat("yyyyMMdd-HHmmss",
     java.util.Locale.US).format(new java.util.Date());
   File bak=new File(ai,"project.json.bak-"+ts);
   int n=0;while(bak.exists())bak=new File(ai,"project.json.bak-"+ts+"-"+(++n));
   Files.copy(f.toPath(),bak.toPath());
   File tmp=new File(ai,"project.json.migrate-tmp");
   Files.write(tmp.toPath(),migrated.getBytes("UTF-8"));
   try{Files.move(tmp.toPath(),f.toPath(),
     StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}
   catch(Exception e){Files.move(tmp.toPath(),f.toPath(),
     StandardCopyOption.REPLACE_EXISTING);}
   return "项目模型已自动迁移：补 schemaVersion=1"
     +(hasName?"":" 与 name="+safe(name))
     +"，原文件备份 "+bak.getName();
  }catch(Exception e){
   return "项目模型迁移失败（未覆盖原文件）："+e.getMessage();}
 }
 static String buildHistory(File ws){
  File f=new File(ws,".ai/build_history.json");
  if(Files.isSymbolicLink(new File(ws,".ai").toPath())||Files.isSymbolicLink(f.toPath()))return "构建历史: ERROR .ai/build_history.json 是符号链接，拒绝读取越界证据";
  if(!f.isFile())return "构建历史: 无 .ai/build_history.json（未验证，不等于没构建过）";
  if(f.length()>4L*1024*1024)return "构建历史: ERROR 文件过大（"+f.length()+"B），拒绝整读";
  int lines=0,bad=0;
  try{BufferedReader r=new BufferedReader(new InputStreamReader(new FileInputStream(f),"UTF-8"));
   try{String line;while((line=r.readLine())!=null){if(line.trim().isEmpty())continue;lines++;
    java.util.regex.Matcher hm=java.util.regex.Pattern.compile("\"sha256\"\\s*:\\s*\"([0-9a-fA-F]{64})\"").matcher(line);
    if(!isJsonObject(line)||countKey(line,"\"sha256\"")!=1||!hm.find())bad++;}}finally{r.close();}
  }catch(Exception e){return "构建历史: ERROR 读取失败 "+e.getMessage();}
  if(lines==0)return "构建历史: ERROR 文件存在但 0 条记录（空历史不冒充完整记录）";
  return "构建历史: "+lines+" 条"+(bad>0?"，其中 "+bad+" 条损坏/缺 sha256（PARTIAL，损坏行不冒充成功记录）":"，行格式完整（仍只是记录、非真机验证）");
 }
 public static String report(File ws){
  if(ws==null||!ws.isDirectory())return "ERROR: 工作区不存在或不是目录，不得报工作台状态";
  long[] cnt=new long[5],bytes=new long[5];
  long files=0,totalBytes=0,snapshots=0,tests=0,reports=0;
  int entries=0,unreadable=0,symlinks=0;boolean truncated=false;
  List<File> apks=new ArrayList<File>();
  File snapRoot=new File(ws,".snapshots");
  boolean snapLink=Files.isSymbolicLink(snapRoot.toPath());
  if(!snapLink&&snapRoot.isDirectory()){File[] ss=snapRoot.listFiles();
   if(ss!=null)for(File s:ss)if(s.isDirectory()&&!Files.isSymbolicLink(s.toPath())
    &&hasNonEmptyFile(s,0,new int[]{2000}))snapshots++;}
  ArrayDeque<Object[]> stack=new ArrayDeque<Object[]>();
  stack.push(new Object[]{ws,0});
  while(!stack.isEmpty()){
   Object[] cur=stack.pop();File dir=(File)cur[0];int depth=(Integer)cur[1];
   File[] kids=dir.listFiles();
   if(kids==null){unreadable++;continue;}
   Arrays.sort(kids,new Comparator<File>(){public int compare(File a,File b){
    return a.getName().compareTo(b.getName());}});
   for(File k:kids){
    if(entries>=MAX_ENTRIES){truncated=true;break;}
    entries++;
    if(Files.isSymbolicLink(k.toPath())){symlinks++;continue;}
    if(k.isDirectory()){if(depth<MAX_DEPTH)stack.push(new Object[]{k,depth+1});
     else truncated=true;continue;}
    if(!k.isFile())continue;
    files++;long len=Math.max(0,k.length());totalBytes=satAdd(totalBytes,len);
    String r=rel(ws,k),n=k.getName().toLowerCase(Locale.ROOT);
    int c=centerOf(r,k.getName());
    if(c>=0&&len>0){cnt[c]++;bytes[c]=satAdd(bytes[c],len);}
    if(n.endsWith(".apk"))apks.add(k);
    if(len>0&&(r.toLowerCase(Locale.ROOT).startsWith("tests/")||r.toLowerCase(Locale.ROOT).startsWith("tests_v272/")||n.contains("test_report")))tests++;
    if(len>0&&(n.endsWith("_report.md")||n.contains("交付报告")||n.contains("复核报告")))reports++;
   }
   if(truncated&&entries>=MAX_ENTRIES)break;
  }
  Collections.sort(apks,new Comparator<File>(){public int compare(File a,File b){
   int d=Long.compare(b.lastModified(),a.lastModified());
   return d!=0?d:a.getName().compareTo(b.getName());}});
  String manifest=projectManifest(ws),history=buildHistory(ws);
  boolean partial=snapLink||symlinks>0||truncated||unreadable>0||manifest.contains("ERROR")||history.contains("ERROR")||history.contains("损坏");
  StringBuilder b=new StringBuilder();
  // 预判交付物完整性：未列出/超预算也算 PARTIAL，不能只在正文提一句而抬头报 OK
  if(apks.size()>MAX_APK_LIST)partial=true;
  java.util.Map<File,String> hashes=new java.util.HashMap<File,String>();
  {long bud=MAX_HASH_BYTES;for(int i=0;i<Math.min(MAX_APK_LIST,apks.size());i++){File af=apks.get(i);long L=af.length();
   if(L==0||L>bud)partial=true;else{bud-=L;String h=sha256(af);hashes.put(af,h);if(h==null)partial=true;}}}
  b.append(partial?"PARTIAL":"OK").append(": 统一工作台证据盘点（只读，文件证据≠功能成功，不报虚假百分比）\n");
  b.append("工作区: ").append(safe(ws.getName())).append(" 文件 ").append(files)
   .append(" 总 ").append(ProjectOps.humanBytes(totalBytes))
   .append(" 扫描条目 ").append(entries);
  if(truncated)b.append("（已截断：条目/深度封顶，盘点不完整）");
  if(unreadable>0)b.append(" 不可读目录 ").append(unreadable);
  if(symlinks>0)b.append(" 符号链接跳过 ").append(symlinks).append("（防越界扫描）");
  b.append("\n").append(manifest).append("\n").append(history).append("\n");
  for(int i=0;i<5;i++){
   b.append("- ").append(CENTERS[i]).append(": ");
   if(cnt[i]>0)b.append("有证据 ").append(cnt[i]).append(" 文件 / ")
    .append(ProjectOps.humanBytes(bytes[i])).append("（证据存在≠已验证通过）");
   else b.append("无证据（未验证，不等于未做）");
   b.append("\n");
  }
  b.append("回滚点: .snapshots 快照 ").append(snapshots).append(" 个")
   .append(snapshots==0?"（无回滚点证据，批量修改前应先建快照）":"（存在≠可恢复，未做恢复演练）")
   .append("\n测试/报告证据: tests ").append(tests).append(" 文件，交付/复核报告 ")
   .append(reports).append(" 份（份数≠通过）\n");
  b.append("交付物 APK: ").append(apks.size()).append(" 个");
  long hashBudget=MAX_HASH_BYTES;
  for(int i=0;i<Math.min(MAX_APK_LIST,apks.size());i++){
   File a=apks.get(i);b.append("\n- ").append(safe(rel(ws,a))).append(" ")
    .append(a.length()).append("B");
   if(a.length()==0)b.append(" 0 字节空文件（不算交付物证据，PARTIAL）");
   else if(a.length()<=hashBudget){String h=hashes.get(a);hashBudget-=a.length();
    b.append(h==null?" sha256 读取失败（PARTIAL）":" sha256="+h);}
   else b.append(" sha256 未算（超本次哈希预算，明示不冒充已校验）");
  }
  if(apks.size()>MAX_APK_LIST)b.append("\n…其余 ").append(apks.size()-MAX_APK_LIST).append(" 个未列出");
  b.append("\n统一报告口径: 已完成须有执行证据（构建/测试/真机记录），本盘点只分 有证据/无证据未验证/PARTIAL；安装/启动/功能验证不在文件盘点内，未验明示。");
  return b.toString();
 }
}

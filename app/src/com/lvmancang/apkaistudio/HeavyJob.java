package com.lvmancang.apkaistudio;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
/** v6.8.0 重型执行器纯逻辑：:heavy 进程内真执行 jadx/dexkit/search/dex_index/smali，
 * 结果落盘+协议（sha256/bytes/gen）原子写；失败清旧产物。gen 防旧结果冒充。 */
final class HeavyJob{
 private HeavyJob(){}
 static final long MAX_OUTPUT_BYTES=16L*1024*1024;
 static final long MAX_RESULT_BYTES=64L*1024;
 static String execute(String taskType,List<File> dexFiles,Map<String,String> p,
                       long usedBytes,long maxBytes)throws Exception{
  HeavyIsolation.Kind k=HeavyIsolation.classify(taskType).kind;
  if(k==HeavyIsolation.Kind.JADX){
   long total=0;for(File f:dexFiles)total+=f.length();
   return JadxBackend.decompile(dexFiles,total,dexFiles.size(),
    p.getOrDefault("className",""),p.getOrDefault("methodName",""),
    p.getOrDefault("signature",""),parseInt(p.get("offset"),0),
    parseInt(p.get("maxChars"),0),usedBytes,maxBytes);
  }
  if(k==HeavyIsolation.Kind.DEXKIT)
   return DexKitBackend.query(dexFiles,p.getOrDefault("mode",""),p,usedBytes,maxBytes);
  if(k==HeavyIsolation.Kind.SEARCH)return search(dexFiles,p.getOrDefault("query",""));
  if(k==HeavyIsolation.Kind.DEX_INDEX)return dexIndex(dexFiles);
  if(k==HeavyIsolation.Kind.SMALI)return smali(dexFiles,p);
  if(k==HeavyIsolation.Kind.PACK)return pack(p);
  throw new IllegalArgumentException("重型执行器只接入 jadx/dexkit/search/dex_index/smali/pack，类型「"+taskType+"」未执行（不假报已隔离执行）");
 }
 private static int parseInt(String s,int d){
  if(s==null||s.trim().isEmpty())return d;
  return Integer.parseInt(s.trim());
 }

 /** pack：:heavy 内预检+压缩工作区为未签名 APK 产物，报告路径/字节/sha256/条目/警告。
  * 签名须主进程钥匙资产，不在此假报已签名/可安装；workspace 参数必填。 */
 static String pack(Map<String,String> p)throws Exception{
  String wsPath=p.getOrDefault("workspace","").trim();
  if(wsPath.isEmpty())throw new IllegalArgumentException("pack 须带 workspace 参数，未执行");
  File ws=new File(wsPath);
  if(!ws.isDirectory())throw new IllegalArgumentException("pack workspace 不存在："+wsPath+"，未执行");
  Packer.PrecheckResult pre=Packer.precheckReport(ws);
  if(!"OK".equals(pre.error))throw new IllegalStateException("pack 预检失败："+pre.error);
  File outDir=new File(ws,"out"); if(!outDir.isDirectory()&&!outDir.mkdirs())
   throw new IOException("pack out 目录不可建："+outDir);
  File unsigned=Packer.uniqueUnsignedFile(outDir);
  Packer.ZipResult z=Packer.zipWorkspaceReport(ws,unsigned);
  if(!unsigned.isFile()||unsigned.length()<=0)
   throw new IllegalStateException("pack 压缩产物为空，拒绝报完成");
  MessageDigest md=MessageDigest.getInstance("SHA-256");
  try(InputStream in=new BufferedInputStream(new FileInputStream(unsigned))){
   byte[] buf=new byte[65536];int r;while((r=in.read(buf))>0)md.update(buf,0,r);}
  StringBuilder sb=new StringBuilder();
  sb.append("pack 未签名产物=").append(unsigned.getAbsolutePath()).append('\n');
  sb.append("bytes=").append(unsigned.length()).append(" sha256=").append(hex(md.digest())).append('\n');
  sb.append("entries=").append(z.entries).append('\n');
  if(!pre.warnings.isEmpty())sb.append("预检警告=").append(pre.warnings).append('\n');
  if(!z.skippedSymlinks.isEmpty())sb.append("符号链接未打入=").append(z.skippedSymlinks).append('\n');
  if(!z.excludedDowngrade.isEmpty())sb.append("排除项未打入=").append(z.excludedDowngrade).append('\n');
  sb.append("注意：此为未签名包，不可直接安装；签名与产物验证须回主进程 pack_apk 完成，不得报已签名。\n");
  return sb.toString();
 }
 static String smali(List<File> dexFiles,Map<String,String> p)throws Exception{
  String cls=p.getOrDefault("className","").trim();
  if(cls.isEmpty())throw new IllegalArgumentException("smali 须带 className，未执行");
  String method=p.getOrDefault("methodName","").trim();
  String sig=p.getOrDefault("signature","").trim();
  int maxChars=parseInt(p.get("maxChars"),200000);
  if(maxChars<=0||maxChars>2000000)throw new IllegalArgumentException("smali maxChars 须为 1..2000000，未执行");
  Exception last=null;
  for(File f:dexFiles){
   if(f.length()>16L*1024*1024)throw new IllegalArgumentException(f.getName()+" 超 16MB，smali 导出拒绝整读（请拆 dex）");
   byte[] dex=Files.readAllBytes(f.toPath());
   try{
    SmaliEngine.ExportResult r=method.isEmpty()
     ?SmaliEngine.exportClassCapped(dex,cls,maxChars,10000)
     :SmaliEngine.exportMethodCapped(dex,cls,method,sig.isEmpty()?null:sig,maxChars);
    if(r.text==null||r.text.trim().isEmpty())throw new IllegalStateException("smali 导出为空，拒绝报完成");
    return r.text;
   }catch(IllegalArgumentException e){last=e;}
  }
  throw last!=null?last:new IllegalArgumentException("smali 类未找到："+cls);
 }
 static String search(List<File> dexFiles,String query)throws Exception{
  if(query==null||query.trim().isEmpty())
   throw new IllegalArgumentException("search 须带 query，未执行");
  if(query.length()>4096)throw new IllegalArgumentException("search query 超 4096 字符，未执行");
  byte[][] pats=new byte[][]{query.getBytes(StandardCharsets.UTF_8),query.getBytes(StandardCharsets.UTF_16LE)};
  String[] labels={"utf8","utf16le"};
  StringBuilder sb=new StringBuilder("search 字节串命中（UTF-8/UTF-16LE，流式扫描）：\n");
  long hits=0;
  for(File f:dexFiles){
   // KMP 自动机逐字节流式匹配，不整读 dex；命中后重置为非重叠计数
   int[][] pi=new int[pats.length][];
   for(int q=0;q<pats.length;q++){pi[q]=new int[pats[q].length];
    for(int i=1;i<pats[q].length;i++){int j=pi[q][i-1];
     while(j>0&&pats[q][i]!=pats[q][j])j=pi[q][j-1];
     if(pats[q][i]==pats[q][j])j++;pi[q][i]=j;}}
   int[] state=new int[pats.length];
   try(InputStream in=new BufferedInputStream(new FileInputStream(f))){
    byte[] buf=new byte[65536];long pos=0;int r;
    while((r=in.read(buf))>0)for(int i=0;i<r;i++,pos++){
     for(int q=0;q<pats.length;q++){
      while(state[q]>0&&buf[i]!=pats[q][state[q]])state[q]=pi[q][state[q]-1];
      if(buf[i]==pats[q][state[q]])state[q]++;
      if(state[q]==pats[q].length){hits++;
       if(hits<=200)sb.append(f.getName()).append("@0x")
        .append(Long.toHexString(pos-pats[q].length+1)).append(' ').append(labels[q]).append('\n');
       state[q]=0;}
     }
    }
   }
  }
  sb.append("命中总数=").append(hits);
  if(hits>200)sb.append("（仅列前 200，明示截断）");
  return sb.append('\n').toString();
 }
 static String dexIndex(List<File> dexFiles)throws Exception{
  StringBuilder sb=new StringBuilder("dex_index 头计数：\n");
  String[] names={"string_ids","type_ids","proto_ids","field_ids","method_ids","class_defs"};
  int[] offs={0x38,0x40,0x48,0x50,0x58,0x60};
  for(File f:dexFiles){
   byte[] h=new byte[0x70];
   try(InputStream in=new FileInputStream(f)){
    int n=0,r;while(n<h.length&&(r=in.read(h,n,h.length-n))>0)n+=r;
    if(n<h.length)throw new IllegalArgumentException(f.getName()+" 过小不是 dex，未索引");
   }
   if(!(h[0]=='d'&&h[1]=='e'&&h[2]=='x'&&h[3]=='\n'))
    throw new IllegalArgumentException(f.getName()+" 非 dex magic，未索引");
   java.util.function.IntFunction<Long> u32=o->(h[o]&0xffL)|((h[o+1]&0xffL)<<8)|((h[o+2]&0xffL)<<16)|((h[o+3]&0xffL)<<24);
   if(u32.apply(0x24)!=0x70L)throw new IllegalArgumentException(f.getName()+" dex header_size 非 0x70，未索引");
   if(u32.apply(0x28)!=0x12345678L)throw new IllegalArgumentException(f.getName()+" dex endian_tag 非法，未索引");
   if(u32.apply(0x20)!=f.length())throw new IllegalArgumentException(f.getName()+" dex file_size 与实际长度不一致，未索引");
   int[] itemSizes={4,4,12,8,8,32};
   for(int i=0;i<names.length;i++){long cnt=u32.apply(offs[i]),off=u32.apply(offs[i]+4);
    if(cnt>0&&(off<0x70||off+cnt*itemSizes[i]>f.length()))
     throw new IllegalArgumentException(f.getName()+" dex "+names[i]+" 表越界(cnt="+cnt+" off="+off+")，未索引");}
   sb.append(f.getName()).append(" size=").append(f.length());
   for(int i=0;i<names.length;i++){
    long v=(h[offs[i]]&0xffL)|((h[offs[i]+1]&0xffL)<<8)
      |((h[offs[i]+2]&0xffL)<<16)|((h[offs[i]+3]&0xffL)<<24);
    sb.append(' ').append(names[i]).append('=').append(v);
   }
   sb.append('\n');
  }
  return sb.toString();
 }
 static String sha256Hex(byte[] b)throws Exception{
  return hex(MessageDigest.getInstance("SHA-256").digest(b));
 }
 private static String hex(byte[] h){
  StringBuilder sb=new StringBuilder();
  for(byte x:h)sb.append(String.format(Locale.ROOT,"%02x",x&0xff));
  return sb.toString();
 }
 static String writeOutcome(File dir,String taskId,String output,String error,long elapsedMs)throws Exception{
  return writeOutcome(dir,taskId,output,error,elapsedMs,null,"FAILED");
 }
 static String writeOutcome(File dir,String taskId,String output,String error,
                            long elapsedMs,String gen,String failStatus)throws Exception{
  // 取消和超时就是靠中断实现的；Android 上带着中断标志写文件会抛 ClosedByInterruptException
  boolean interrupted=Thread.interrupted();
  try{return write(dir,taskId,output,error,elapsedMs,gen,failStatus);}
  finally{if(interrupted)Thread.currentThread().interrupt();}
 }
 private static String write(File dir,String taskId,String output,String error,
                            long elapsedMs,String gen,String failStatus)throws Exception{
  if(!dir.isDirectory()&&!dir.mkdirs())throw new IOException("重型结果目录不可建："+dir);
  String pend=pendingGen(dir,taskId);
  if(pend!=null&&!pend.equals(gen))
   return "STALE: 旧 gen 结果已丢弃，不覆盖新提交产物/结果";
  String uniq=taskId+"."+(gen==null?"nogen":gen)+"."+System.nanoTime();
  String result;
  if(error==null){
   byte[] bytes=output.getBytes(StandardCharsets.UTF_8);
   if(bytes.length==0)throw new IllegalStateException("重型任务输出为空，拒绝报 OK");
   if(bytes.length>MAX_OUTPUT_BYTES)
    throw new IllegalStateException("重型任务输出 "+bytes.length+"B 超封顶 "+MAX_OUTPUT_BYTES+"B，拒绝落盘报 OK（请分页/缩小范围）");
   File tmp=new File(dir,uniq+".out.tmp");
   Files.write(tmp.toPath(),bytes);
   move(tmp,outFile(dir,taskId,gen));
   result=HeavyIsolation.buildResult(taskId,"OK",sha256Hex(bytes),bytes.length,null,elapsedMs,gen);
  }else{
   outFile(dir,taskId,gen).delete();
   result=HeavyIsolation.buildResult(taskId,failStatus,null,-1,error,elapsedMs,gen);
  }
  File rt=new File(dir,uniq+".result.tmp");
  Files.write(rt.toPath(),result.getBytes(StandardCharsets.UTF_8));
  move(rt,new File(dir,HeavyIsolation.resultFileName(taskId)));
  return result;
 }
 static File outFile(File dir,String taskId,String gen){return new File(dir,taskId+(gen==null?".out":"."+gen+".out"));}
 private static void move(File a,File b)throws IOException{
  try{Files.move(a.toPath(),b.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}
  catch(AtomicMoveNotSupportedException e){Files.move(a.toPath(),b.toPath(),StandardCopyOption.REPLACE_EXISTING);}
 }
 static void writePending(File dir,String taskId,String gen,String taskType)throws Exception{
  if(!dir.isDirectory()&&!dir.mkdirs())throw new IOException("重型结果目录不可建："+dir);
  File tmp=new File(dir,taskId+".pending.tmp."+System.nanoTime());
  Files.write(tmp.toPath(),("gen="+gen+"\ntype="+taskType+"\n").getBytes(StandardCharsets.UTF_8));
  move(tmp,new File(dir,taskId+".pending"));
 }
 static File runningFile(File dir,String taskId){return new File(dir,taskId+".running");}
 static void cleanOld(File dir,long beforeMs){
  File[] fs=dir.listFiles();
  if(fs!=null)for(File f:fs)if(f.lastModified()<beforeMs)f.delete();
 }
 /** :heavy 进程不在时调用：提交过却没有结果的任务已随进程消失，补记失败，避免一直显示等待。 */
 static int reapLost(File dir,long olderThanMs)throws Exception{
  File[] fs=dir.listFiles();int n=0;
  if(fs==null)return 0;
  for(File f:fs){
   String name=f.getName();
   if(!name.endsWith(".pending")||f.lastModified()>olderThanMs)continue;
   String id=name.substring(0,name.length()-8);
   if(new File(dir,HeavyIsolation.resultFileName(id)).isFile())continue;
   writeOutcome(dir,id,null,"隔离进程已退出（崩溃、内存不足或应用重启），没有结果，需要重新提交",0,pendingGen(dir,id),"FAILED");
   n++;
  }
  return n;
 }
 static String pendingGen(File dir,String taskId){
  try{
   File f=new File(dir,taskId+".pending");
   if(!f.isFile()||f.length()>MAX_RESULT_BYTES)return null;
   for(String line:new String(Files.readAllBytes(f.toPath()),StandardCharsets.UTF_8).split("\n"))
    if(line.startsWith("gen="))return line.substring(4).trim();
  }catch(Exception ignored){}
  return null;
 }
 /** v7.4.0 最近重型任务列表（status 无 taskId 时）：按结果/pending
  *  文件 mtime 倒序，最多 20；无任务明示。 */
 static String listRecent(File dir){
  try{
   if(dir==null||!dir.isDirectory())
    return "（无重型任务：heavy 目录不存在；action=submit 提交后用 "
      +"action=status+taskId 查状态）";
   File[] fs=dir.listFiles();
   java.util.Map<String,Long> latest=new java.util.HashMap<String,Long>();
   java.util.Map<String,String> state=new java.util.HashMap<String,String>();
   if(fs!=null)for(File f:fs){
    String n=f.getName();String id=null;String st=null;
    if(n.endsWith(".result")){id=n.substring(0,n.length()-7);st="有结果文件";}
    else if(n.endsWith(".pending")){id=n.substring(0,n.length()-8);st="pending";}
    else continue;
    if(id.isEmpty())continue;
    Long old=latest.get(id);
    if(old==null||f.lastModified()>old.longValue()){
     latest.put(id,f.lastModified());state.put(id,st);}
   }
   if(latest.isEmpty())
    return "（无重型任务记录；action=submit 提交后用 action=status+taskId 查状态）";
   java.util.List<String> ids=new java.util.ArrayList<String>(latest.keySet());
   java.util.Collections.sort(ids,new java.util.Comparator<String>(){
    public int compare(String a,String b){
     return Long.compare(latest.get(b),latest.get(a));}});
   StringBuilder sb=new StringBuilder("最近重型任务（共 ")
     .append(ids.size()).append(" 个，显示前 20；查详情用 "
     +"action=status+taskId）：\n");
   int shown=0;
   for(String id:ids){
    if(shown++>=20)break;
    sb.append("- ").append(id).append(" ").append(state.get(id))
      .append(" mtime=").append(new java.text.SimpleDateFormat(
        "yyyy-MM-dd HH:mm:ss",java.util.Locale.US).format(
        new java.util.Date(latest.get(id)))).append("\n");
   }
   return sb.toString();
  }catch(Exception e){
   return "ERROR: 重型任务列表读取失败："+e.getMessage();}
 }
 static String status(File dir,String taskId){
  try{
   HeavyIsolation.resultFileName(taskId);
   File rf=new File(dir,HeavyIsolation.resultFileName(taskId));
   if(!rf.isFile()){
    File run=runningFile(dir,taskId),pend=new File(dir,taskId+".pending");
    String at=run.isFile()&&run.lastModified()>=pend.lastModified()
      ?"执行中，已用 "+Math.max(0,System.currentTimeMillis()-run.lastModified())/1000+" 秒":"排队中或尚未启动";
    return "PENDING: 重型任务 "+taskId+" "+at+"，结果文件未落盘（不得报完成）";
   }
   if(rf.length()>MAX_RESULT_BYTES)return "ERROR: 结果文件超封顶，拒绝采信";
   String content=new String(Files.readAllBytes(rf.toPath()),StandardCharsets.UTF_8);
   String v=HeavyIsolation.validateResult(content,taskId);
   if(!v.startsWith("OK:"))return v;
   Map<String,String> m=new HashMap<String,String>();
   for(String line:content.split("\n")){
    int eq=line.indexOf('=');if(eq>0)m.put(line.substring(0,eq).trim(),line.substring(eq+1).trim());
   }
   String expectGen=pendingGen(dir,taskId);
   if(m.get("gen")!=null&&expectGen==null)
    return "ERROR: pending 代次记录缺失，无法核对结果 gen，拒绝报完成";
   if(expectGen!=null&&!expectGen.equals(m.get("gen")))
    return "ERROR: 结果 gen 与本次提交不一致（期望 "+expectGen+" 实得 "+m.get("gen")+"），是旧结果，拒绝报完成";
   String st=m.get("status");
   if(!"OK".equals(st))
    return "FAILED: 重型任务 "+taskId+" 未成功(status="+st+", error="+m.get("error")+")，不得报完成";
   File out=outFile(dir,taskId,m.get("gen"));
   if(!out.isFile())return "ERROR: 结果协议 OK 但产物文件缺失，拒绝报完成";
   if(out.length()==0||out.length()>MAX_OUTPUT_BYTES
      ||!String.valueOf(out.length()).equals(m.get("bytes")))
    return "ERROR: 产物字节与结果协议不一致，拒绝报完成";
   MessageDigest md=MessageDigest.getInstance("SHA-256");
   try(InputStream in=new BufferedInputStream(new FileInputStream(out))){
    byte[] buf=new byte[65536];int r;
    while((r=in.read(buf))>0)md.update(buf,0,r);
   }
   if(!hex(md.digest()).equalsIgnoreCase(m.get("sha256")))
    return "ERROR: 产物与结果协议哈希不一致，拒绝报完成";
   return "DONE: 重型任务 "+taskId+" 已在隔离进程完成，产物 "+out.getAbsolutePath()
     +"（"+out.length()+"B sha256="+m.get("sha256")+"）；"+v;
  }catch(Exception e){return "ERROR: 重型任务状态读取失败："+e.getMessage();}
 }
}

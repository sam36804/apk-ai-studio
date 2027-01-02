package com.lvmancang.apkaistudio;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
import java.util.zip.*;
public class V4423JavaTest{
 static int pass=0,fail=0;interface Body{void run()throws Exception;}
 static void test(String n,Body b){try{b.run();pass++;System.out.println("PASS [v4423] "+n);}catch(Throwable e){fail++;System.out.println("FAIL [v4423] "+n+" :: "+e);}}
 static void assertTrue(boolean c,String m){if(!c)throw new AssertionError(m);}
 static String src(String p)throws Exception{
  String s=new String(Files.readAllBytes(new File(p).toPath()),"UTF-8");
  if(p.endsWith("MainActivity.java")){String[] ps={"ActivityProcessBase","BridgeCore","BridgeMcpHttp","BridgeDevice","BridgeWorkspaceOpen","BridgeWorkspaceFiles","BridgePack","BridgeSearchFiles","BridgePlugin","BridgeCapture","BridgeBundle","BridgeShellSandbox","BridgeManifestDexEdit","BridgeInstall","BridgeSnapshot","BridgeDexTools","BridgeAnalysis","BridgeMiscUpdate","Bridge"};
   for(String n:ps){File f=new File(p.replace("MainActivity.java",n+".java"));
    if(f.isFile()){String t=new String(Files.readAllBytes(f.toPath()),"UTF-8");
     int cut=t.indexOf("// ---- 各职责层方法抽象声明"); if(cut>=0)t=t.substring(0,cut);
     s+="\n"+t;}}}
  return s;}
 static void write(File f,byte[] data)throws Exception{
  f.getParentFile().mkdirs();Files.write(f.toPath(),data);}
 static byte[] bytes(int n,int seed){byte[] b=new byte[n];
  new Random(seed).nextBytes(b);return b;}
 // 手写 zip 允许重复条目（ZipOutputStream 拒绝同名）：用 STORED
 // 本地头+中央目录拼装，CRC 正确，ZipFile 可枚举两条同名。
 static File dupZip(File dir,String name,String entry)throws Exception{
  File f=new File(dir,name);
  ByteArrayOutputStream out=new ByteArrayOutputStream();
  List<Object[]> central=new ArrayList<Object[]>();
  String[][] items={{entry,"first-content"},{entry,"second-content!"},{"other.txt","x"}};
  for(String[] it:items){
   byte[] nm=it[0].getBytes("UTF-8"),data=it[1].getBytes("UTF-8");
   CRC32 crc=new CRC32();crc.update(data);
   long off=out.size();
   writeInt(out,0x04034b50);writeShort(out,20);writeShort(out,0x800);
   writeShort(out,0);writeShort(out,0);writeShort(out,0x21);
   writeInt(out,(int)crc.getValue());writeInt(out,data.length);
   writeInt(out,data.length);writeShort(out,nm.length);writeShort(out,0);
   out.write(nm);out.write(data);
   central.add(new Object[]{nm,data,crc.getValue(),off});
  }
  long cdOff=out.size();
  for(Object[] c:central){
   byte[] nm=(byte[])c[0],data=(byte[])c[1];
   writeInt(out,0x02014b50);writeShort(out,20);writeShort(out,20);
   writeShort(out,0x800);writeShort(out,0);writeShort(out,0);
   writeShort(out,0x21);writeInt(out,(int)(long)(Long)c[2]);
   writeInt(out,data.length);writeInt(out,data.length);
   writeShort(out,nm.length);writeShort(out,0);writeShort(out,0);
   writeShort(out,0);writeShort(out,0);writeInt(out,0);
   writeInt(out,(int)(long)(Long)c[3]);out.write(nm);
  }
  long cdSize=out.size()-cdOff;
  writeInt(out,0x06054b50);writeShort(out,0);writeShort(out,0);
  writeShort(out,central.size());writeShort(out,central.size());
  writeInt(out,(int)cdSize);writeInt(out,(int)cdOff);writeShort(out,0);
  Files.write(f.toPath(),out.toByteArray());
  return f;
 }
 static void writeShort(ByteArrayOutputStream o,int v){
  o.write(v&0xff);o.write((v>>8)&0xff);}
 static void writeInt(ByteArrayOutputStream o,int v){
  o.write(v&0xff);o.write((v>>8)&0xff);o.write((v>>16)&0xff);
  o.write((v>>24)&0xff);}
 public static void main(String[] a){
  test("P2-1快照范围:预览/已建报告含作用范围排除区不可回滚数与大小",()->{
   File ws=Files.createTempDirectory("v4423snap").toFile();
   write(new File(ws,"a.txt"),bytes(100,1));
   write(new File(ws,"big.bin"),bytes(5000,2));
   write(new File(ws,"out/skip.apk"),bytes(9999,3));
   write(new File(ws,"_splits/x.txt"),bytes(8888,4));
   long old=Snapshot.captureBudgetBytes;
   try{
    Snapshot.captureBudgetBytes=1000; // 小文件100可捕获,big5000超预算
    Snapshot.Scope pre=Snapshot.scopePreview(ws);
    assertTrue(pre.preview&&pre.totalFiles==2,"预览只算范围内文件 "+pre.totalFiles);
    assertTrue(pre.unrecoverableCount==1&&pre.unrecoverableBytes==5000,
     "预览不可回滚1个5000字节 "+pre.unrecoverableCount+"/"+pre.unrecoverableBytes);
    String d=pre.describe();
    assertTrue(d.contains("尚无 active 快照")&&d.contains("不进入回滚范围")
     &&d.contains("工作区外路径不在")&&d.contains("不可回滚文件 1 个共 5000 字节"),
     "预览文案显性化: "+d);
    String id=Snapshot.begin(ws,"t");
    Snapshot.Scope sc=Snapshot.scopeOf(ws,id);
    assertTrue(!sc.preview&&sc.unrecoverableCount==1
     &&sc.unrecoverableBytes==5000,"已建范围统计一致");
    assertTrue(sc.describe().contains("快照 "+id),"已建文案带id");
    assertTrue(Snapshot.isExcludedRel("out/x.apk")
     &&Snapshot.isExcludedRel("_splits/a")
     &&!Snapshot.isExcludedRel("a.txt"),"排除区判定");
   }finally{Snapshot.captureBudgetBytes=old;}
   String main=src("app/src/com/lvmancang/apkaistudio/MainActivity.java");
   assertTrue(main.contains("rollbackScopeNote")
    &&main.contains("无 active 快照，当前改动不进入回滚范围")
    &&main.contains("路径在工作区外，不在本次回滚范围")
    &&main.contains("snapshotScope"),"写操作/桥范围标注接线");
   String agent=src("app/web/agent.js");
   assertTrue(agent.contains("snapScope")&&agent.contains("不进入回滚范围"),
    "Agent快照范围显示");
   String chat=src("app/web/chat.js");
   assertTrue(chat.contains("snapshotScope")&&chat.contains("无 active 快照时当前改动不进入回滚范围"),
    "UI快照范围显示");
  });
  test("P2-1哈希快速路径:小文件复用/超阈值与曾被修改重算检出同大小mtime改回",()->{
   assertTrue(Snapshot.hashReusable(100,1234,100,1234,false),"小文件快速路径");
   assertTrue(!Snapshot.hashReusable(100,1234,100,1234,true),"曾被修改不复用");
   long big=Snapshot.HASH_FAST_PATH_MAX_BYTES+1;
   assertTrue(!Snapshot.hashReusable(big,1234,big,1234,false),"超阈值不复用");
   assertTrue(Snapshot.needsRehash(big,false)&&Snapshot.needsRehash(10,true)
    &&!Snapshot.needsRehash(10,false),"needsRehash口径");
   // 行为:大文件同大小改内容+mtime改回,changes 必须检出 M
   File ws=Files.createTempDirectory("v4423hash").toFile();
   File f=new File(ws,"big.bin");
   write(f,bytes((int)big,7));
   String id=Snapshot.begin(ws,"t");
   long mtime=f.lastModified();
   write(f,bytes((int)big,8)); // 同大小不同内容
   assertTrue(f.setLastModified(mtime),"mtime改回");
   List<String> ch=Snapshot.changes(ws,id);
   assertTrue(ch.toString().contains("M\tbig.bin"),
    "大文件同大小+mtime改回应检出M: "+ch);
   // 曾被修改:小文件在上个快照被捕获过,新快照 begin 重算
   File ws2=Files.createTempDirectory("v4423hash2").toFile();
   File g=new File(ws2,"s.txt");write(g,"hello-world".getBytes("UTF-8"));
   String id1=Snapshot.begin(ws2,"t1");
   Snapshot.captureBefore(ws2,id1,g); // 标记曾被修改目标
   long gm=g.lastModified();
   write(g,"HELLO-WORLD".getBytes("UTF-8")); // 同大小
   assertTrue(g.setLastModified(gm),"小文件mtime改回");
   String id2=Snapshot.begin(ws2,"t2"); // hint含曾被修改集,须重算
   write(g,"hello-world".getBytes("UTF-8"));
   assertTrue(g.setLastModified(gm),"改回原内容mtime");
   List<String> ch2=Snapshot.changes(ws2,id2);
   assertTrue(ch2.toString().contains("M\ts.txt"),
    "曾被修改小文件基线应为新内容哈希,改回原内容检出M: "+ch2);
  });
  test("P2-2安装计划:输出split扫描/install-multiple/清理文案/探活窗口",()->{
   File dir=Files.createTempDirectory("v4423inst").toFile();
   File out=new File(dir,"out");out.mkdirs();
   File base=new File(out,"base.apk");write(base,bytes(10,1));
   write(new File(out,"split_config.arm64.apk"),bytes(10,2));
   write(new File(out,"old_build.apk"),bytes(10,3)); // 历史构建不误装
   write(new File(out,"_splits/config.en.apk"),bytes(10,4));
   write(new File(dir,"_splits/config.zh.apk"),bytes(10,5));
   write(new File(dir,"_splits/unpacked/classes.dex"),bytes(10,6));
   List<File> splits=InstallPlan.scanOutputSplits(base);
   assertTrue(splits.size()==3,"扫到3个split实际"+splits);
   String names=splits.toString();
   assertTrue(names.contains("split_config.arm64.apk")
    &&names.contains("config.en.apk")&&names.contains("config.zh.apk")
    &&!names.contains("old_build"),"split清单正确: "+names);
   assertTrue(InstallPlan.pmInstallCommand(Arrays.asList("/t/base.apk"))
    .equals("pm install -r -d /t/base.apk"),"单包install");
   assertTrue(InstallPlan.pmInstallCommand(
    Arrays.asList("/t/base.apk","/t/split0.apk"))
    .equals("pm install-multiple -r -d /t/base.apk /t/split0.apk"),
    "多包install-multiple");
   assertTrue(InstallPlan.cleanupFailureNote("/data/local/tmp/apkai_1","denied")
    .contains("残留路径: /data/local/tmp/apkai_1"),"清理失败列残留");
   assertTrue(InstallPlan.PROBE_WINDOW_NOTE.contains("至少观察 4 秒")
    &&InstallPlan.PROBE_WINDOW_NOTE.contains("最长等 15 秒")
    &&InstallPlan.PROBE_WINDOW_NOTE.contains("不在本次探活范围"),
    "探活窗口说明");
   String main=src("app/src/com/lvmancang/apkaistudio/MainActivity.java");
   assertTrue(main.contains("scanOutputSplits")
    &&main.contains("installViaSession")
    &&main.contains("PackageInstaller Session 兜底")
    &&main.contains("尚未确认装上")
    &&main.contains("secondProbe")
    &&main.contains("cleanupFailureNote")
    &&main.contains("tmpHolder"),"安装接线:split/Session/二次探活/finally清理");
   String chat=src("app/web/chat.js");
   assertTrue(chat.contains("second_probe"),"工具second_probe参数");
  });
  test("P2-2结果追加说明:清理失败降档且JSON不坏",()->{
   String r=Verify.verified("安装成功",Verify.list("探活通过"));
   String r2=Verify.appendNote(r,
    InstallPlan.cleanupFailureNote("/data/local/tmp/apkai_9","x"),true);
   assertTrue(r2.contains("\"status\":\"partial\""),"verified降partial: "+r2);
   assertTrue(r2.contains("残留路径: /data/local/tmp/apkai_9"),"残留路径进message");
   assertTrue(r2.endsWith("}")&&r2.contains("\"checks\":[\"探活通过\"]"),
    "JSON结构保留: "+r2);
   String f=Verify.failed("安装失败");
   assertTrue(Verify.appendNote(f,"残留",true)
    .contains("\"status\":\"failed\""),"failed不升档");
  });
  test("P2-3重复条目三处口径一致:索引/解包/校验统一拒绝文案",()->{
   File dir=Files.createTempDirectory("v4423dup").toFile();
   File dup=dupZip(dir,"dup.apk","classes.dex");
   // 索引
   String idxErr=null;
   try{ProjectOps.inspectApk(dup);}catch(IOException e){idxErr=e.getMessage();}
   assertTrue(idxErr!=null&&idxErr.equals(ZipGuard.duplicateError("classes.dex")),
    "索引拒绝统一文案: "+idxErr);
   // 校验(签名校验入口先查重复)
   List<String> probs=Verify.signatureProblems(dup,null);
   assertTrue(probs.size()==1
    &&probs.get(0).equals(ZipGuard.duplicateError("classes.dex")),
    "校验拒绝统一文案: "+probs);
   // 解包:MainActivity 私有方法,查接线+findDuplicate 行为一致
   assertTrue("classes.dex".equals(ZipGuard.findDuplicate(dup)),
    "findDuplicate检出");
   String main=src("app/src/com/lvmancang/apkaistudio/MainActivity.java");
   int extractAt=main.indexOf("java.util.List<String> extractZipTo");
   String extract=main.substring(extractAt,extractAt+2600);
   assertTrue(extract.contains("ZipGuard.checkNoDuplicate(seen"),
    "解包预检统一拒绝");
   assertTrue(main.contains("ZipGuard.checkNoDuplicate(seenNames"),
    "重开合并统一拒绝");
   assertTrue(main.contains("ZipGuard.duplicateError(dup)"),
    "分析/安装统一拒绝");
   // 正常包三处不误拦
   File normal=new File(dir,"normal.apk");
   try(ZipOutputStream z=new ZipOutputStream(new FileOutputStream(normal))){
    z.putNextEntry(new ZipEntry("classes.dex"));z.write(bytes(100,1));
    z.closeEntry();
    z.putNextEntry(new ZipEntry("res/"));z.closeEntry();
    z.putNextEntry(new ZipEntry("res/a.xml"));z.write(bytes(50,2));
    z.closeEntry();
   }
   assertTrue(ZipGuard.findDuplicate(normal)==null,"正常包无重复");
   assertTrue(ProjectOps.inspectApk(normal).entries.size()==2,"正常包索引通过");
   assertTrue(ProjectOps.inspectApk(normal).duplicateNames.isEmpty(),
    "duplicateNames恒空");
  });
  test("版本6.6.0/code142三处一致",()->{
   assertTrue(src("app/web/core.js").contains("APP_VERSION='10.0.0'"),
    "core.js版本");
   String bs=src("build.sh");
   assertTrue(bs.contains("VERSION_NAME:-10.0.0}"),"build.sh版本名");
   assertTrue(bs.contains("VERSION_CODE:-186}"),"build.sh版本码");
  });
  System.out.println("V4423JavaTest pass="+pass+" fail="+fail);
  if(fail>0)System.exit(1);
 }
}

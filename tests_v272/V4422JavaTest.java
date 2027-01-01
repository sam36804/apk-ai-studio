package com.lvmancang.apkaistudio;
import java.io.*;
import java.nio.file.Files;
import java.util.concurrent.*;
import java.util.zip.*;
public class V4422JavaTest{
 static int pass=0,fail=0;interface Body{void run()throws Exception;}
 static void test(String n,Body b){try{b.run();pass++;System.out.println("PASS [v4422] "+n);}catch(Throwable e){fail++;System.out.println("FAIL [v4422] "+n+" :: "+e);}}
 static void assertTrue(boolean c,String m){if(!c)throw new AssertionError(m);}
 static String src(String p)throws Exception{
  String s=new String(Files.readAllBytes(new File(p).toPath()),"UTF-8");
  if(p.endsWith("MainActivity.java")){String[] ps={"ActivityProcessBase","BridgeCore","BridgeMcpHttp","BridgeDevice","BridgeWorkspaceOpen","BridgeWorkspaceFiles","BridgePack","BridgeSearchFiles","BridgePlugin","BridgeCapture","BridgeBundle","BridgeShellSandbox","BridgeManifestDexEdit","BridgeInstall","BridgeSnapshot","BridgeDexTools","BridgeAnalysis","BridgeMiscUpdate","Bridge"};
   for(String n:ps){File f=new File(p.replace("MainActivity.java",n+".java"));
    if(f.isFile()){String t=new String(Files.readAllBytes(f.toPath()),"UTF-8");
     int cut=t.indexOf("// ---- 各职责层方法抽象声明"); if(cut>=0)t=t.substring(0,cut);
     s+="\n"+t;}}}
  return s;}
 static void expectIo(Body b,String needle)throws Exception{
  try{b.run();}catch(IOException e){
   assertTrue(e.getMessage()!=null&&e.getMessage().contains(needle),
    "拒绝文案须含 "+needle+" 实际 "+e.getMessage());return;}
  throw new AssertionError("应抛 IOException 含 "+needle);}
 public static void main(String[] a){
  test("线程池有界:核心/最大/队列上限且满时拒绝",()->{
   assertTrue(MemoryGuard.POOL_CORE_THREADS==4,"core4");
   assertTrue(MemoryGuard.POOL_MAX_THREADS==8,"max8");
   assertTrue(MemoryGuard.POOL_QUEUE_CAPACITY==64,"queue64");
   ThreadPoolExecutor p=MemoryGuard.newBoundedPool();
   CountDownLatch release=new CountDownLatch(1);
   Runnable block=()->{try{release.await(10,TimeUnit.SECONDS);}
    catch(InterruptedException e){}};
   int accepted=0;boolean rejected=false;
   try{
    for(int i=0;i<200;i++){p.execute(block);accepted++;}
   }catch(RejectedExecutionException e){rejected=true;}
   // 核心4+队列64+扩到最大8 = 72 个被接受,第73个拒绝
   assertTrue(rejected,"满时须拒绝不无限建线程");
   assertTrue(accepted==72,"accepted="+accepted);
   assertTrue(p.getMaximumPoolSize()==8,"最大线程8");
   release.countDown();
   p.shutdown();
   assertTrue(p.awaitTermination(10,TimeUnit.SECONDS),"关闭后终止");
   String main=src("app/src/com/lvmancang/apkaistudio/MainActivity.java");
   assertTrue(!main.contains("Executors.newCachedThreadPool()"),
    "不再用无上限缓存池");
   assertTrue(main.contains("任务排队已满，请稍后重试"),"满时明示文案");
   assertTrue(main.contains("awaitTermination"),"关闭短超时等待");
  });
  test("guarded读取覆盖arsc/dex路径且拒绝文案带数字",()->{
   String main=src("app/src/com/lvmancang/apkaistudio/MainActivity.java");
   assertTrue(main.contains("byte[] readGuardedFile"),"抽统一方法");
   int uses=main.split("readGuardedFile\\(", -1).length-1;
   assertTrue(uses>=12,"guarded 用处>=12(含定义) 实际"+uses);
   assertTrue(main.contains("readGuardedFile(arsc, \"resources.arsc"),
    "validate/resourceLookup arsc guarded");
   assertTrue(main.contains("全部 dex 校验")&&main.contains("dexTotal"),
    "validateChanges dex先汇总");
   assertTrue(main.contains("MemoryGuard.canHoldWhole"),"用canHoldWhole");
   String msg=MemoryGuard.refuseMessage("resources.arsc 测试",123456);
   assertTrue(msg.contains("123456")&&msg.contains("堆已用")
    &&msg.contains("/"),"文案带文件字节+已用/最大堆: "+msg);
   long M=1024L*1024;
   assertTrue(MemoryGuard.canHoldWhole(50*M,512*M,53*M),"正常53MB可读");
   assertTrue(!MemoryGuard.canHoldWhole(480*M,512*M,53*M),"高压拒绝");
  });
  test("ZipGuard正常大包不误拦:几千文件+53MB多dex量级",()->{
   ZipGuard.Budget b=new ZipGuard.Budget();
   // 5000 条目,总量约 200MB,单条目最大 30MB,压缩比正常
   for(int i=0;i<5000;i++)
    b.checkDeclared("res/f"+i+".xml",40*1024,10*1024);
   b.checkDeclared("classes.dex",30L*1024*1024,12L*1024*1024);
   b.checkDeclared("classes2.dex",23L*1024*1024,9L*1024*1024);
   b.beginActual(12L*1024*1024);
   b.addBytes("classes.dex",30L*1024*1024);
   assertTrue(b.entries()==5002,"条目计数");
   assertTrue(ZipGuard.MAX_ZIP_ENTRIES>=50000,"条目上限留足");
   assertTrue(ZipGuard.MAX_EXTRACT_BYTES>=1024L*1024*1024,"总量上限留足");
  });
  test("ZipGuard超限逐项拒绝:条目数/总量/单条目/压缩比/实际字节",()->{
   expectIo(()->{ZipGuard.Budget b=new ZipGuard.Budget(3,1L<<40,1L<<40);
    for(int i=0;i<4;i++)b.checkDeclared("f"+i,1,1);},"条目数超过上限");
   expectIo(()->{ZipGuard.Budget b=new ZipGuard.Budget(100,1000,1L<<40);
    b.checkDeclared("a",600,600);b.checkDeclared("b",600,600);},
    "解压总量超过上限");
   expectIo(()->{ZipGuard.Budget b=new ZipGuard.Budget(100,1L<<40,1000);
    b.checkDeclared("big.so",2000,2000);},"单条目解压大小超过上限");
   expectIo(()->{ZipGuard.Budget b=new ZipGuard.Budget();
    b.checkDeclared("bomb",100L*1024*1024,100L*1024);},"压缩比异常");
   // 小条目高压缩比不误拦(低于16MiB判定线),正常压缩比不误拦
   ZipGuard.Budget ok=new ZipGuard.Budget();
   ok.checkDeclared("small.txt",1024*1024,1024);
   ok.checkDeclared("dex",20L*1024*1024,1024*1024);
   expectIo(()->{ZipGuard.Budget b=new ZipGuard.Budget(100,1000,1L<<40);
    b.checkDeclared("a",-1,-1);b.beginActual(-1);b.addBytes("a",2000);},
    "实际解压总量超过上限");
   expectIo(()->{ZipGuard.Budget b=new ZipGuard.Budget(100,1L<<40,1000);
    b.beginActual(-1);b.addBytes("a",2000);},"单条目实际解压超过上限");
  });
  test("ZipGuard磁盘余量:不足拒绝/充足放行",()->{
   File dir=Files.createTempDirectory("v4422disk").toFile();
   ZipGuard.checkDisk(dir,1024); // 充足不抛
   if(dir.getUsableSpace()>0)
    expectIo(()->ZipGuard.checkDisk(dir,Long.MAX_VALUE/4),"磁盘余量不足");
  });
  test("ProjectOps索引闸门:压缩炸弹拒绝/正常包通过",()->{
   File dir=Files.createTempDirectory("v4422zip").toFile();
   File bomb=new File(dir,"bomb.apk");
   try(ZipOutputStream z=new ZipOutputStream(new FileOutputStream(bomb))){
    z.putNextEntry(new ZipEntry("classes.dex"));
    byte[] zeros=new byte[1024*1024];
    for(int i=0;i<24;i++)z.write(zeros); // 24MB全零,压缩比>1000
    z.closeEntry();
   }
   expectIo(()->ProjectOps.inspectApk(bomb),"压缩比");
   File normal=new File(dir,"normal.apk");
   try(ZipOutputStream z=new ZipOutputStream(new FileOutputStream(normal))){
    z.putNextEntry(new ZipEntry("classes.dex"));
    byte[] data=new byte[100000];
    new java.util.Random(42).nextBytes(data);
    z.write(data);z.closeEntry();
    z.putNextEntry(new ZipEntry("AndroidManifest.xml"));
    z.write("<manifest/>".getBytes("UTF-8"));z.closeEntry();
   }
   ProjectOps.ApkInfo info=ProjectOps.inspectApk(normal);
   assertTrue(info.entries.size()==2,"正常包索引2条目");
   String po=src("app/src/com/lvmancang/apkaistudio/ProjectOps.java");
   assertTrue(po.contains("ZipGuard.Budget"),"索引接ZipGuard");
   String main=src("app/src/com/lvmancang/apkaistudio/MainActivity.java");
   assertTrue(main.contains("ZipGuard.checkDisk(staging"),
    "解包磁盘余量检查");
   assertTrue(main.contains("budget.checkDeclared"),"解包预检");
  });
  test("三处句柄finally关闭:sha256/readFile/readHex",()->{
   String main=src("app/src/com/lvmancang/apkaistudio/MainActivity.java");
   String ws=src("app/src/com/lvmancang/apkaistudio/WorkspaceController.java");
   String sha=ws.substring(ws.indexOf("sha256(File f)"),
    ws.indexOf("sha256(File f)")+700);
   assertTrue(sha.contains("finally")&&sha.contains("in.close()"),
    "sha256 finally关流");
   int rf=main.indexOf("public String readFile(String path)");
   String readFile=main.substring(rf,rf+900);
   assertTrue(readFile.contains("finally")&&readFile.contains("in.close()"),
    "readFile finally关流");
   int rh=main.indexOf("public String readHex(String path");
   String readHex=main.substring(rh,rh+900);
   assertTrue(readHex.contains("finally")&&readHex.contains("raf.close()"),
    "readHex finally关句柄");
  });
  test("版本三处一致(core.js与build.sh)",()->{
   String core=src("app/web/core.js"),bs=src("build.sh");
   java.util.regex.Matcher m=java.util.regex.Pattern
    .compile("APP_VERSION='([0-9.]+)'").matcher(core);
   assertTrue(m.find(),"core.js版本可解析");
   assertTrue(bs.contains("VERSION_NAME:-"+m.group(1)+"}"),
    "build.sh版本名与core.js一致");
  });
  System.out.println("V4422JavaTest pass="+pass+" fail="+fail);
  if(fail>0)System.exit(1);
 }
}

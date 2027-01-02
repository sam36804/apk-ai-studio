package com.lvmancang.apkaistudio;
import java.io.*;import java.nio.file.*;import java.util.*;import java.util.zip.*;
public class V740RealDeviceFixTest{
 static int pass=0,fail=0;interface Body{void run()throws Exception;}
 static void test(String n,Body b){try{b.run();pass++;System.out.println("PASS [v740] "+n);}catch(Throwable e){fail++;System.out.println("FAIL [v740] "+n+" :: "+e);}}
 static void ok(boolean c,String m){if(!c)throw new AssertionError(m);}
 static String src(String p)throws Exception{
  String s=new String(Files.readAllBytes(new File(p).toPath()),"UTF-8");
  if(p.endsWith("MainActivity.java")){String[] ps={"ActivityProcessBase","BridgeCore","BridgeMcpHttp","BridgeDevice","BridgeWorkspaceOpen","BridgeWorkspaceFiles","BridgePack","BridgeSearchFiles","BridgePlugin","BridgeCapture","BridgeBundle","BridgeShellSandbox","BridgeManifestDexEdit","BridgeInstall","BridgeSnapshot","BridgeDexTools","BridgeAnalysis","BridgeMiscUpdate","Bridge"};
   for(String n:ps){File f=new File(p.replace("MainActivity.java",n+".java"));
    if(f.isFile()){String t=new String(Files.readAllBytes(f.toPath()),"UTF-8");
     int cut=t.indexOf("// ---- 各职责层方法抽象声明"); if(cut>=0)t=t.substring(0,cut);
     s+="\n"+t;}}}
  return s;}
 static byte[] zipEntry(String apk,String name)throws Exception{
  ZipFile z=new ZipFile(apk);try{ZipEntry e=z.getEntry(name);
   ok(e!=null,"fixture has "+name);InputStream in=z.getInputStream(e);
   ByteArrayOutputStream bos=new ByteArrayOutputStream();byte[] buf=new byte[65536];int n;
   while((n=in.read(buf))>0)bos.write(buf,0,n);in.close();return bos.toByteArray();
  }finally{z.close();}}
 static void write(File f,byte[] b)throws Exception{f.getParentFile().mkdirs();Files.write(f.toPath(),b);}
 public static void main(String[] a)throws Exception{
  String fixture=System.getenv("FIXTURE_APK");
  test("P2-1 dex_xref存储封顶与limit截断区分",()->{
   DexIndex idx=new DexIndex(zipEntry(fixture,"classes.dex"));
   java.lang.reflect.Method fill=DexIndex.class.getDeclaredMethod(
     "fillRefs",DexIndex.XrefResult.class,List.class,int.class,int.class);
   fill.setAccessible(true);
   DexIndex.XrefResult r=new DexIndex.XrefResult();
   fill.invoke(idx,r,new ArrayList<DexIndex.Ref>(),2,200);
   ok(r.storeTruncated&&!r.limitTruncated&&r.storedRefs==0&&r.codeRefs.isEmpty(),
     "codeRefs=2 shown=0 是存储封顶不是limit");
   List<DexIndex.Ref> refs=new ArrayList<DexIndex.Ref>();
   for(int i=0;i<5;i++)refs.add(new DexIndex.Ref());
   DexIndex.XrefResult r2=new DexIndex.XrefResult();
   fill.invoke(idx,r2,refs,5,2);
   ok(!r2.storeTruncated&&r2.limitTruncated&&r2.codeRefs.size()==2,"limit截断");
   String chat=src("app/web/chat.js");
   ok(chat.contains("dex_xref")&&chat.contains("limit:{type:'integer',description:'显示条数，默认200封顶1000'}"),"schema limit");
   ok(src("app/src/com/lvmancang/apkaistudio/DexIndex.java").contains("调大 limit 也取不回"),"文案区分");
  });
  test("P2-2/P2-8 arsc条目两路+分页",()->{
   byte[] arsc=zipEntry(fixture,"resources.arsc");
   java.util.List<Arsc.StringEntry> se=Arsc.listStringEntries(arsc,5);
   ok(!se.isEmpty(),"夹具arsc有string条目");
   String key=se.get(0).key;
   Arsc.EntrySearch es=Arsc.searchEntries(arsc,key,100);
   ok(es.total>=1&&es.entries.stream().anyMatch(e->key.equals(e.key)
     &&e.resIdText().startsWith("0x7f")),
     "条目名命中带resId key="+key+" total="+es.total);
   String tn=es.entries.stream().filter(e->key.equals(e.key)).findFirst().get().typeName;
   ok(Arsc.searchEntries(arsc,tn+"/"+key,100).total>=1,"type/name命中 "+tn+"/"+key);
   Arsc.StringSearch p1=Arsc.searchStrings(arsc,"",0,2);
   Arsc.StringSearch p2=Arsc.searchStrings(arsc,"",2,2);
   ok(p1.total>2&&p1.entries.size()==2&&p2.entries.size()==2
     &&p1.entries.get(0).index!=p2.entries.get(0).index,"offset分页续读");
   ok(src("app/src/com/lvmancang/apkaistudio/MainActivity.java")
     .contains("searchEntries(data, q, 100)"),"resource_lookup走条目表");
  });
  test("P2-5 dexkit分批规划+dexName",()->{
   File dir=Files.createTempDirectory("dk740").toFile();
   List<File> fs=new ArrayList<File>();
   for(int i=0;i<3;i++){File f=new File(dir,"classes"+(i==0?"":i+1)+".dex");
     RandomAccessFile raf=new RandomAccessFile(f,"rw");
     raf.setLength(20L*1024*1024);raf.close();fs.add(f);}
   List<List<File>> batches=DexKitBackend.planBatches(fs);
   ok(batches.size()>=2,"34MB+分批 实际"+batches.size());
   for(List<File> b:batches)
     ok(DexKitBackend.totalBytes(b)<=DexKitBackend.MAX_TOTAL_BYTES,"每批不超上限");
   String chat=src("app/web/chat.js");
   ok(chat.contains("dexName:{type:'string',description:'可选只查单个 dex 文件名'}"),"schema dexName");
   ok(src("app/src/com/lvmancang/apkaistudio/DexKitBackend.java")
     .contains("[DexKit 分批查询]"),"分批合并文案");
  });
  test("P2-7 list_projects大小排除快照+缓存",()->{
   WorkspaceController.clearSizeCacheForTest();
   File ws=Files.createTempDirectory("lp740").toFile();
   write(new File(ws,"classes.dex"),new byte[1000]);
   write(new File(ws,".snapshots/s1/big.bin"),new byte[500000]);
   write(new File(ws,"out/app.apk"),new byte[300000]);
   WorkspaceController.SizeResult r1=WorkspaceController.dirSizeApprox(ws);
   ok(r1.size==1000&&!r1.cached,"排除snapshots/out size="+r1.size);
   WorkspaceController.SizeResult r2=WorkspaceController.dirSizeApprox(ws);
   ok(r2.cached&&r2.size==1000,"mtime不变复用缓存");
  });
  test("P2-9 heavy列表+task_state list接线",()->{
   File hd=Files.createTempDirectory("heavy740").toFile();
   ok(HeavyJob.listRecent(hd).contains("无重型任务"),"无任务明示");
   write(new File(hd,"t1.result"),"status=OK".getBytes("UTF-8"));
   write(new File(hd,"t2.pending"),"gen=g".getBytes("UTF-8"));
   String list=HeavyJob.listRecent(hd);
   ok(list.contains("t1")&&list.contains("t2"),"列最近任务 "+list);
   String chat=src("app/web/chat.js");
   ok(chat.contains("enum:['list','query','transition']")
     &&chat.contains("action=status 不带 taskId 返回最近重型任务列表"),"schema枚举说明");
  });
  test("P2-10 project.json迁移备份+build_history列out",()->{
   File ws=Files.createTempDirectory("wb740").toFile();
   write(new File(ws,".ai/project.json"),
     "{\"workspace\":\"/x\",\"generatedAt\":\"t\"}".getBytes("UTF-8"));
   String mig=Workbench.migrateProjectManifest(ws);
   ok(mig.contains("已自动迁移")&&mig.contains("备份"),"迁移说明 "+mig);
   String after=src(new File(ws,".ai/project.json").getPath());
   ok(after.contains("\"schemaVersion\":1")&&after.contains("\"name\""),"补字段 "+after);
   boolean bak=false;for(File f:new File(ws,".ai").listFiles())
     if(f.getName().startsWith("project.json.bak-"))bak=true;
   ok(bak,"原文件备份存在");
   ok(Workbench.report(ws).contains("项目模型: OK"),"迁移后模型OK");
   String main=src("app/src/com/lvmancang/apkaistudio/MainActivity.java");
   ok(main.contains("未记录构建历史")&&main.contains("out/ 现存产物"),"build_history列out");
  });
  test("P1接线:相对路径/select报告/cwd/capture限时/isError",()->{
   String chat=src("app/web/chat.js"),main=src("app/src/com/lvmancang/apkaistudio/MainActivity.java");
   ok(chat.contains("function resolveWsPath")&&chat.contains("normalizeToolPaths(name,args)")
     &&chat.contains("穿越工作区"),"P1-1相对路径");
   ok(main.contains("目录不存在: ")&&main.contains("不是空目录"),"P1-1 list_dir明示");
   ok(chat.contains("ensureWorkspaceReport")&&chat.contains("manifestInfo")
     &&chat.contains("现场生成失败"),"P1-2 select/analyze");
   ok(chat.contains("wsPath||''],run)")&&main.contains("pb.directory(dir)")
     &&main.contains("[cwd="),"P1-3 cwd");
   ok(chat.contains("method==='captureQuery')return 120")
     &&main.contains("抓包文件过大"),"P1-4 capture限时上限");
   ok(chat.contains("function mcpToolIsError")&&chat.contains("[状态: failed")
     &&chat.contains("PARTIAL"),"P2-3 isError");
   ok(main.contains("无法定位类")&&main.contains("候选: ")
     &&main.contains("dexIndexCache.clear()"),"P2-4 jadx单dex");
   ok(main.contains("cleanSearchLine")&&main.contains("binarySkipped"),"P2-6 search净化");
  });
  test("版本7.4.0/code150/cap-35",()->{
   ok(src("app/web/core.js").contains("APP_VERSION='10.0.0'")
     &&src("app/web/core.js").contains("CAPABILITY_VERSION='cap-48'"),"core");
   ok(src("build.sh").contains("VERSION_NAME:-10.0.0}")
     &&src("build.sh").contains("VERSION_CODE:-186}"),"build");
   ok(src("README.md").startsWith("## v10.0.0")
     &&src("ITERATIONS.md").startsWith("## v10.0.0"),"docs top");
  });
  System.out.println("V740 "+pass+" PASS "+fail+" FAIL");if(fail>0)System.exit(1);
 }
}

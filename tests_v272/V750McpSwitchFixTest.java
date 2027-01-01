package com.lvmancang.apkaistudio;
import java.io.*;import java.nio.file.*;import java.util.*;import java.util.zip.*;
public class V750McpSwitchFixTest{
 static int pass=0,fail=0;interface Body{void run()throws Exception;}
 static void test(String n,Body b){try{b.run();pass++;System.out.println("PASS [v750] "+n);}catch(Throwable e){fail++;System.out.println("FAIL [v750] "+n+" :: "+e);}}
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
 public static void main(String[] a)throws Exception{
  String fixture=System.getenv("FIXTURE_APK");
  test("MCP总开关UI+桥+持久化+关后不执行接线",()->{
   String tpl=src("app/web/index.tpl.html");
   ok(tpl.contains("id=\"mcpRemoteToggleBtn\"")&&tpl.contains("onclick=\"mcpRemoteToggle()\"")
     &&tpl.contains("MCP 远程接入总开关")&&tpl.contains("id=\"mcpToolEntryState\""),"醒目总开关在MCP页顶部+工具箱入口状态");
   String chat=src("app/web/chat.js");
   ok(chat.contains("function mcpRemoteToggle()")&&chat.contains("B.mcpRemoteSetEnabled")
     &&chat.contains("mcpRemoteEnabledCache===false")&&chat.contains("总开关已关闭，未执行"),"JS一键切换+关后工具拒绝");
   String main=src("app/src/com/lvmancang/apkaistudio/MainActivity.java");
   ok(main.contains("public String mcpRemoteSetEnabled(boolean enabled)")
     &&main.contains("putBoolean(\"enabled\", enabled).commit()")
     &&main.contains("mcpRemoteRestart()")
     &&main.contains("已关闭（总开关关：不轮询、不执行远程请求）")
     &&main.contains("MCP 远程接入总开关已关闭，未执行"),"Java落盘+启停+状态明示+dispatch守卫");
   String relay=src("app/src/com/lvmancang/apkaistudio/McpRemoteRelay.java");
   ok(relay.contains("submitGen != generation")&&relay.contains("排队请求未执行"),"关后排队请求不执行");
  });
  test("read_hex length真生效去256下限",()->{
   String main=src("app/src/com/lvmancang/apkaistudio/MainActivity.java");
   ok(!main.contains("Math.max(256, Math.min(65536, length))"),"Java无256下限");
   ok(main.contains("length <= 0 ? 1024 : Math.min(65536, length)"),"length=32读32");
   String chat=src("app/web/chat.js");
   ok(chat.contains("args.length===undefined?1024:args.length")
     &&chat.contains("read_hex 参数 length 须为 1..2048"),"JS不抬下限+校验");
  });
  test("dex_xref存储封顶按需重扫真取回(checkTk场景)",()->{
   DexIndex idx=new DexIndex(zipEntry(fixture,"classes.dex"));
   DexIndex.MethodEntry pick=null;DexIndex.XrefResult before=null;
   for(DexIndex.MethodEntry m:idx.methods()){
    DexIndex.XrefResult r=idx.xrefMethod(m.full,200);
    if(r.totalCodeRefs>=1&&r.totalCodeRefs<=50&&r.codeRefs.size()==r.totalCodeRefs){pick=m;before=r;break;}
   }
   ok(pick!=null,"夹具找到有引用方法");
   // 模拟总量封顶：只删常驻存储，计数保留 => codeRefs=N stored=0
   java.lang.reflect.Field f=DexIndex.class.getDeclaredField("methodXrefs");
   f.setAccessible(true);
   @SuppressWarnings("unchecked") Map<String,List<DexIndex.Ref>> map=
     (Map<String,List<DexIndex.Ref>>)f.get(idx);
   map.remove(pick.full);
   DexIndex.XrefResult r=idx.xrefMethod(pick.full,200);
   ok(r.totalCodeRefs==before.totalCodeRefs,"总数不变 "+r.totalCodeRefs);
   ok(r.rescanned&&!r.storeTruncated,"已重扫且不报存储封顶");
   ok(r.codeRefs.size()==r.totalCodeRefs&&r.storedRefs>=r.codeRefs.size(),
     "shown=codeRefs真取回 shown="+r.codeRefs.size()+" codeRefs="+r.totalCodeRefs);
   ok(r.codeRefs.get(0).fromMethod!=null&&r.codeRefs.get(0).target!=null,"引用明细真存");
   String text=idx.xrefText("method",pick.full,200);
   ok(text.contains("shown="+r.totalCodeRefs),"文本shown真值: "+text.substring(0,Math.min(120,text.length())));
   // 简单名聚合查询同样重扫（再删一次存储）
   map.remove(pick.full);
   DexIndex.XrefResult byName=idx.xrefMethod(pick.name,200);
   ok(byName.codeRefs.size()>0&&byName.codeRefs.size()==Math.min(200,byName.totalCodeRefs),
     "简单名聚合shown>0 shown="+byName.codeRefs.size()+" total="+byName.totalCodeRefs);
  });
  test("dexkit未知参数拒绝+已知参数通过/jadx schema",()->{
   Map<String,String> bad=new HashMap<String,String>();
   bad.put("mode","find_class");bad.put("nameContain","Foo");
   String err=DexKitBackend.validate("find_class",bad);
   ok(err!=null&&err.contains("未知参数 nameContain"),"拼错参数明示拒绝: "+err);
   Map<String,String> good=new HashMap<String,String>();
   good.put("mode","find_class");good.put("nameContains","Foo");good.put("limit","50");
   ok(DexKitBackend.validate("find_class",good)==null,"已知参数通过");
   Map<String,String> badLimit=new HashMap<String,String>();
   badLimit.put("mode","find_class");badLimit.put("nameContains","Foo");badLimit.put("limit","5.5");
   ok(DexKitBackend.validate("find_class",badLimit)!=null,"limit小数拒绝");
   String chat=src("app/web/chat.js");
   ok(chat.contains("name:'jadx_decompile'")&&chat.contains("required:['className']")
     &&chat.contains("name:'dexkit_query'")&&chat.contains("enum:['find_class','find_method','find_usage','find_caller']"),
     "jadx/dexkit schema在表");
  });
  System.out.println("V750 "+pass+" PASS "+fail+" FAIL");
  if(fail>0)System.exit(1);
 }
}

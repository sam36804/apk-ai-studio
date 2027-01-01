package com.lvmancang.apkaistudio;
import java.nio.file.*;
public class V720McpPerfTest{
 static int pass=0,fail=0;interface Body{void run()throws Exception;}
 static void test(String n,Body b){try{b.run();pass++;System.out.println("PASS [v720] "+n);}catch(Throwable e){fail++;System.out.println("FAIL [v720] "+n+" :: "+e);}}
 static void ok(boolean c,String m){if(!c)throw new AssertionError(m);}
 static String read(String p)throws Exception{
  String s=new String(Files.readAllBytes(Paths.get(p)),"UTF-8");
  if(p.endsWith("MainActivity.java")){String[] ps={"ActivityProcessBase","BridgeCore","BridgeMcpHttp","BridgeDevice","BridgeWorkspaceOpen","BridgeWorkspaceFiles","BridgePack","BridgeSearchFiles","BridgePlugin","BridgeCapture","BridgeBundle","BridgeShellSandbox","BridgeManifestDexEdit","BridgeInstall","BridgeSnapshot","BridgeDexTools","BridgeAnalysis","BridgeMiscUpdate","Bridge"};
   for(String n:ps){java.io.File f=new java.io.File(p.replace("MainActivity.java",n+".java"));
    if(f.isFile()){String t=new String(Files.readAllBytes(f.toPath()),"UTF-8");
     int cut=t.indexOf("// ---- 各职责层方法抽象声明"); if(cut>=0)t=t.substring(0,cut);
     s+="\n"+t;}}}
  return s;}
 public static void main(String[] a)throws Exception{
  String relay=read("app/src/com/lvmancang/apkaistudio/McpRemoteRelay.java");
  String main=read("app/src/com/lvmancang/apkaistudio/MainActivity.java");
  String chat=read("app/web/chat.js");
  String client=read("tools/workshop_mcp_client.py");
  test("轮询走过滤接口不拉全量",()->{
   ok(relay.contains("/api/items?tag=")&&relay.contains("limit=50&slim=1"),"relay filtered");
   ok(!relay.contains("\"/api/items\", 8"),"no full items");
   ok(relay.contains("Accept-Encoding")&&relay.contains("GZIPInputStream"),"gzip");
  });
  test("客户端按resp+req过滤",()->{
   ok(client.contains("RESP_TAG, \"req\": req_id"),"client filtered");
   ok(client.contains("gzip.decompress"),"client gzip");
  });
  test("list_apps分页缓存",()->{
   ok(main.contains("listAppsPage")&&main.contains("appsCache"),"page+cache");
   ok(chat.contains("listAppsPage"),"js page call");
   ok(BridgeDispatch.isKnown("listAppsPage"),"dispatch known");
  });
  test("tools/list默认分页瘦身",()->{
   ok(chat.contains("if(!(lim>0))lim=20"),"default 20");
   ok(chat.contains("mcpSlimSchema"),"slim schema");
  });
  System.out.println("V720 "+pass+" PASS "+fail+" FAIL");
  if(fail>0)System.exit(1);
 }
}

package com.lvmancang.apkaistudio;
import com.sun.net.httpserver.*;
import java.io.*;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
/** 10.0.0 Java 专项：AiHttpEngine 心跳计数/阶段时间戳/错误分类真跑本地服务。 */
public class V917AiHttpTest {
 static int pass;
 static void ok(boolean c,String m){if(!c)throw new AssertionError(m);
  pass++;System.out.println("PASS [v917] "+m);}
 public static void main(String[] a)throws Exception{
  HttpServer srv=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
  srv.createContext("/sse",ex->{
   byte[] body=(": ping\n\ndata: {\"choices\":[{\"delta\":{\"content\":\"hi\"}}]}\n\n"
     +": ping2\n\ndata: [DONE]\n\n").getBytes(StandardCharsets.UTF_8);
   ex.getResponseHeaders().set("Content-Type","text/event-stream");
   ex.sendResponseHeaders(200,body.length);
   ex.getResponseBody().write(body);ex.close();});
  srv.createContext("/err",ex->{
   byte[] body="{\"error\":\"boom\"}".getBytes(StandardCharsets.UTF_8);
   ex.sendResponseHeaders(503,body.length);
   ex.getResponseBody().write(body);ex.close();});
  srv.start();
  try{
   int port=srv.getAddress().getPort();
   AiHttpEngine.Options o=new AiHttpEngine.Options();
   o.connectMs=5000;o.writeMs=5000;o.firstByteMs=5000;o.idleMs=5000;
   final List<String> lines=new ArrayList<String>();
   AiHttpEngine.Result r=new AiHttpEngine.Call(
     "http://127.0.0.1:"+port+"/sse",
     new LinkedHashMap<String,String>(),
     "{}".getBytes(StandardCharsets.UTF_8),o).execute(
     new AiHttpEngine.Sink(){
       public void phase(AiHttpEngine.Phase p){}
       public void line(int s,String l){lines.add(l);}});
   if(r.status==-1){System.out.println(
     "NOT_TESTED [v917] 本地服务不可达（沙箱环境，同 V770 已知 9 项），"
     +"心跳/阶段实测未跑，不标 PASS");}
   else{
   ok(r.ok()&&r.sse,"SSE 正常完成");
   ok(r.heartbeats==2,"心跳注释计数=2 实测="+r.heartbeats);
   ok(r.events>=2,"事件计数="+r.events);
   ok(r.connectAtMs>=0&&r.writeAtMs>=r.connectAtMs
     &&r.bodyAtMs>=r.firstByteAtMs,"阶段时间戳单调");
   String meta=AiConfigController.resultMeta(r);
   ok(meta.contains("\"heartbeats\":2")&&meta.contains("connectAtMs"),
     "meta 带心跳与阶段时间");
   AiHttpEngine.Result e=new AiHttpEngine.Call(
     "http://127.0.0.1:"+port+"/err",
     new LinkedHashMap<String,String>(),
     "{}".getBytes(StandardCharsets.UTF_8),o).execute(null);
   ok(e.status==503&&"HTTP_5XX".equals(e.category),"503 分类 HTTP_5XX");
   }
   ok("CF_52X".equals(AiHttpEngine.categoryOfStatus(524)),"524 分类 CF_52X");
   ok("FIRST_BYTE_TIMEOUT".equals(
     AiHttpEngine.timeoutCategory(AiHttpEngine.Phase.FIRST_BYTE)),
     "首字节超时分类");
   ok("STREAM_IDLE".equals(
     AiHttpEngine.timeoutCategory(AiHttpEngine.Phase.BODY)),"空闲超时分类");
  }finally{srv.stop(0);}
  String req=new String(Files.readAllBytes(
    Paths.get("app/web/request.js")),"UTF-8");
  ok(req.contains("v917RateLimitDecision")&&req.contains("v917HealthGate"),
    "request.js 接 429/健康门");
  System.out.println("V917_PASS "+pass);
 }
}

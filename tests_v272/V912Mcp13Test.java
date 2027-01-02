package com.lvmancang.apkaistudio;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
/** v9.1.3 阶段4追加：MCP 双中转站（13站分块 + 旧hub）适配回归。
 *  假传输注入，真实 13 站公网往返另见 releases/9.1.3/mcp_13_relay_report.md。 */
public class V912Mcp13Test {
 static int pass=0,fail=0;interface Body{void run()throws Exception;}
 static void test(String n,Body b){try{b.run();pass++;System.out.println("PASS [v912mcp13] "+n);}catch(Throwable e){fail++;System.out.println("FAIL [v912mcp13] "+n+" :: "+e);}}
 static void ok(boolean c,String m){if(!c)throw new AssertionError(m);}
 static String sha(byte[] b)throws Exception{byte[] d=MessageDigest.getInstance("SHA-256").digest(b);
  StringBuilder sb=new StringBuilder();for(byte x:d)sb.append(String.format(Locale.US,"%02x",x&0xff));return sb.toString();}
 static String envelope(String token,String req,long ts,String msg){
  Map<String,Object> e=new LinkedHashMap<String,Object>();
  e.put("v",2L);e.put("req",req);e.put("ts",ts);
  e.put("sig",McpRemote.sign(token,McpRemote.reqSignData(req,ts,msg)));
  e.put("messageJson",msg);return CaptureBlock.Json.write(e);}
 public static void main(String[] a)throws Exception{
  long now=System.currentTimeMillis();
  test("条目身份双形状解析",()->{
   Map<String,Object> legacy=new LinkedHashMap<String,Object>();
   legacy.put("note","tag=mcp-ws-req-v1 req=eva12345678");legacy.put("time",now/1000L);
   String[] p=McpRemote.parseItemIdentity(legacy);
   ok(p!=null&&McpRemote.REQ_TAG.equals(p[0])&&"eva12345678".equals(p[1]),"旧hub note");
   ok(Math.abs(McpRemote.itemTimeMs(legacy)-now)<2000,"旧hub time秒转毫秒");
   Map<String,Object> s13=new LinkedHashMap<String,Object>();
   s13.put("tags","mcp-ws-resp-v1");s13.put("req","eva12345678");
   s13.put("filename","mcp-ws-resp-eva12345678.json");s13.put("created_at_ms",now);
   p=McpRemote.parseItemIdentity(s13);
   ok(p!=null&&McpRemote.RESP_TAG.equals(p[0])&&"eva12345678".equals(p[1]),"13站 tags+req");
   ok(McpRemote.itemTimeMs(s13)==now,"13站 created_at_ms");
   Map<String,Object> nameOnly=new LinkedHashMap<String,Object>();
   nameOnly.put("filename","mcp-ws-req-eva87654321.json");
   p=McpRemote.parseItemIdentity(nameOnly);
   ok(p!=null&&"eva87654321".equals(p[1]),"filename推导");
   Map<String,Object> clash=new LinkedHashMap<String,Object>();
   clash.put("tags","mcp-ws-req-v1");clash.put("req","eva12345678");
   clash.put("filename","mcp-ws-resp-eva12345678.json");
   ok(McpRemote.parseItemIdentity(clash)==null,"tag与filename冲突拒绝");
   Map<String,Object> other=new LinkedHashMap<String,Object>();
   other.put("tags","apk-ai-studio,v9.1.0");other.put("filename","x.zip");
   ok(McpRemote.parseItemIdentity(other)==null,"无关条目拒绝");
  });
  test("假13站端到端：轮询执行分块回传核哈希",()->{
   final List<Map<String,Object>> items=Collections.synchronizedList(new ArrayList<Map<String,Object>>());
   final Map<String,String> bodies=new ConcurrentHashMap<String,String>();
   final Map<String,byte[][]> chunks=new ConcurrentHashMap<String,byte[][]>();
   final Map<String,String> metas=new ConcurrentHashMap<String,String>();
   String req="eva13station1";
   String msg="{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"workshop_status\",\"arguments\":{}}}";
   String body=envelope("tok13",req,System.currentTimeMillis(),msg);
   bodies.put("itm_req1",body);
   Map<String,Object> it=new LinkedHashMap<String,Object>();
   it.put("id","itm_req1");it.put("filename",McpRemote.reqName(req));
   it.put("tags",McpRemote.REQ_TAG);it.put("req",req);
   it.put("size",(long)body.getBytes(StandardCharsets.UTF_8).length);
   it.put("created_at_ms",System.currentTimeMillis());
   synchronized(items){items.add(it);}
   McpRemoteRelay.ChunkTransport fake=new McpRemoteRelay.ChunkTransport(){
    public String get(String url,int max)throws Exception{
     if(url.contains("/api/items?")){
      // tag 过滤小响应：只回请求 tag 条目
      List<Object> out=new ArrayList<Object>();
      synchronized(items){for(Map<String,Object> x:items)
       if(String.valueOf(x.get("tags")).contains(McpRemote.REQ_TAG))out.add(x);}
      Map<String,Object> m=new LinkedHashMap<String,Object>();m.put("items",out);
      return CaptureBlock.Json.write(m);}
     String id=url.substring(url.indexOf("/api/items/")+11,url.lastIndexOf("/download"));
     String b=bodies.get(id);if(b==null)throw new IllegalStateException("中转站返回 HTTP 404");
     return b;}
    public void post(String url,String b)throws Exception{throw new IllegalStateException("13站不应走旧upload");}
    public String postJson(String url,String json)throws Exception{
     Map<?,?> m=(Map<?,?>)CaptureBlock.Json.parse(json);
     if(url.endsWith("/api/uploads")){
      ok(McpRemote.RESP_TAG.equals(m.get("tags")),"resp tags");
      ok(req.equals(m.get("req")),"resp req字段");
      metas.put("up1",json);chunks.put("up1",new byte[4][]);
      return "{\"upload_id\":\"up1\",\"chunk_size\":1048576,\"chunk_count\":1}";}
     if(url.endsWith("/complete")){
      byte[][] cs=chunks.get("up1");int total=0;
      for(byte[] c:cs)if(c!=null)total+=c.length;
      byte[] all=new byte[total];int off=0;
      for(byte[] c:cs)if(c!=null){System.arraycopy(c,0,all,off,c.length);off+=c.length;}
      ok(sha(all).equals(m.get("sha256")),"complete sha一致");
      bodies.put("itm_resp1",new String(all,StandardCharsets.UTF_8));
      Map<String,Object> ri=new LinkedHashMap<String,Object>();
      ri.put("id","itm_resp1");ri.put("filename",McpRemote.respName(req));
      ri.put("tags",McpRemote.RESP_TAG);ri.put("req",req);
      ri.put("size",(long)total);ri.put("sha256",sha(all));
      ri.put("created_at_ms",System.currentTimeMillis());
      synchronized(items){items.add(ri);}
      return "{\"id\":\"itm_resp1\",\"sha256\":\""+sha(all)+"\",\"size\":"+total+"}";}
     throw new IllegalStateException("unexpected "+url);}
    public String putChunk(String url,byte[] chunk)throws Exception{
     int i=Integer.parseInt(url.substring(url.lastIndexOf('/')+1));
     chunks.get("up1")[i]=chunk;return "{\"index\":"+i+"}";}
   };
   McpRemoteRelay relay=new McpRemoteRelay("https://13.example.com","","tok13",2,
    m->"{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"ok\":true}}",
    new McpRemote.Seen(null,System.currentTimeMillis()),
    new McpRemoteRelay.Listener(){public void onStatus(String d){}
     public void onSeenChanged(List<String> s){}},fake);
   relay.start();
   long deadline=System.currentTimeMillis()+15000L;String resp=null;
   while(System.currentTimeMillis()<deadline&&resp==null){
    resp=bodies.get("itm_resp1");if(resp==null)Thread.sleep(100);}
   relay.stop();
   ok(resp!=null,"收到分块回传响应");
   ok(relay.protocol==1,"协议识别为分块 "+relay.protocolLabel());
   Map<?,?> env=(Map<?,?>)CaptureBlock.Json.parse(resp);
   String payload=(String)env.get("payload");
   String expect=McpRemote.sign("tok13",McpRemote.respSignData(req,
    ((Number)env.get("ts")).longValue(),payload));
   ok(expect.equals(env.get("sig")),"响应HMAC验签");
   ok(payload.contains("\"ok\":true"),"响应正文");
   ok(!resp.contains("tok13"),"令牌不进响应条目");
  });
  test("分块建会话404回退旧hub上传下载",()->{
   final List<Map<String,Object>> items=Collections.synchronizedList(new ArrayList<Map<String,Object>>());
   final Map<String,String> bodies=new ConcurrentHashMap<String,String>();
   String req="evalegacy1234";
   String msg="{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}";
   String body=envelope("tok13",req,System.currentTimeMillis(),msg);
   bodies.put("reqL",body);
   Map<String,Object> it=new LinkedHashMap<String,Object>();
   it.put("id","reqL");it.put("name",McpRemote.reqName(req));
   it.put("note",McpRemote.reqNote(req));
   it.put("size",(long)body.getBytes(StandardCharsets.UTF_8).length);
   it.put("time",System.currentTimeMillis()/1000L);
   synchronized(items){items.add(it);}
   McpRemoteRelay.ChunkTransport fake=new McpRemoteRelay.ChunkTransport(){
    public String get(String url,int max)throws Exception{
     if(url.contains("/api/items?")){
      Map<String,Object> m=new LinkedHashMap<String,Object>();
      synchronized(items){m.put("items",new ArrayList<Object>(items));}
      return CaptureBlock.Json.write(m);}
     if(url.contains("/download")&&url.contains("/api/items/"))
      throw new IllegalStateException("中转站返回 HTTP 404");
     String id=java.net.URLDecoder.decode(url.substring(url.indexOf("id=")+3),"UTF-8");
     String b=bodies.get(id);if(b==null)throw new IllegalStateException("中转站返回 HTTP 404");
     return b;}
    public void post(String url,String b)throws Exception{
     ok(url.contains("/api/upload?"),"旧upload路径");
     bodies.put("respL",b);
     Map<String,Object> ri=new LinkedHashMap<String,Object>();
     ri.put("id","respL");ri.put("note",McpRemote.respNote(req));
     ri.put("size",(long)b.getBytes(StandardCharsets.UTF_8).length);
     ri.put("sha256",sha(b.getBytes(StandardCharsets.UTF_8)));
     ri.put("time",System.currentTimeMillis()/1000L);
     synchronized(items){items.add(0,ri);}}
    public String postJson(String url,String json)throws Exception{
     throw new IllegalStateException("中转站返回 HTTP 404");}
    public String putChunk(String url,byte[] c)throws Exception{
     throw new IllegalStateException("不应PUT分块");}
   };
   McpRemoteRelay relay=new McpRemoteRelay("https://hub.example.com","","tok13",2,
    m->"{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{}}",
    new McpRemote.Seen(null,System.currentTimeMillis()),
    new McpRemoteRelay.Listener(){public void onStatus(String d){}
     public void onSeenChanged(List<String> s){}},fake);
   relay.start();
   long deadline=System.currentTimeMillis()+15000L;String resp=null;
   while(System.currentTimeMillis()<deadline&&resp==null){
    resp=bodies.get("respL");if(resp==null)Thread.sleep(100);}
   relay.stop();
   ok(resp!=null,"旧hub回退回传成功");
   ok(relay.protocol==2,"协议识别为旧hub "+relay.protocolLabel());
  });
  System.out.println("v912mcp13 "+pass+"/"+(pass+fail));
  if(fail>0)System.exit(1);
 }
}

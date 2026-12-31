package com.lvmancang.apkaistudio;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
public class V690McpRemoteTest {
 static int pass=0,fail=0;interface Body{void run()throws Exception;}
 static void test(String n,Body b){try{b.run();pass++;System.out.println("PASS [v690] "+n);}catch(Throwable e){fail++;System.out.println("FAIL [v690] "+n+" :: "+e);}}
 static void ok(boolean c,String m){if(!c)throw new AssertionError(m);}
 static String envelope(String token,String req,long ts,String msg){
  Map<String,Object> e=new LinkedHashMap<String,Object>();
  e.put("v",2L);e.put("req",req);e.put("ts",ts);
  e.put("sig",McpRemote.sign(token,McpRemote.reqSignData(req,ts,msg)));
  e.put("messageJson",msg);
  return CaptureBlock.Json.write(e);
 }
 public static void main(String[] a) throws Exception {
  long now=System.currentTimeMillis();
  test("地址规范化",()->{
   ok("https://hub.example.com".equals(McpRemote.normalizeServer(" https://hub.example.com/ ")),"https ok");
   ok(McpRemote.normalizeServer("http://hub.example.com")==null,"公网http拒");
   ok("http://192.168.1.5:8767".equals(McpRemote.normalizeServer("http://192.168.1.5:8767")),"局域网http ok");
   ok(McpRemote.normalizeServer("https://u:p@hub.example.com")==null,"账号拒");
   ok(McpRemote.normalizeServer("https://hub.example.com/?x=1")==null,"query拒");
   ok(McpRemote.normalizeServer("http://010.0.0.1")==null,"前导零拒");
   ok(McpRemote.normalizeServer("")==null,"空拒");
  });
  test("信封验签与过期",()->{
   String msg="{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}";
   String body=envelope("tok123","eva12345678",now,msg);
   McpRemote.Parsed p=McpRemote.parseEnvelope(body,"eva12345678",now);
   ok(p.error==null&&p.envelope!=null,"解析ok "+p.error);
   ok(McpRemote.authorized("tok123",p.envelope),"验签ok");
   ok(!McpRemote.authorized("wrong",p.envelope),"错令牌拒");
   ok(!McpRemote.authorized("",p.envelope),"空令牌拒");
   String old=envelope("tok123","eva12345678",now-11*60*1000L,msg);
   ok(McpRemote.parseEnvelope(old,"eva12345678",now).error!=null,"过期拒");
   String v1="{\"v\":1,\"req\":\"eva12345678\",\"ts\":"+now+",\"token\":\"tok123\",\"messageJson\":\"{}\"}";
   ok(McpRemote.parseEnvelope(v1,"eva12345678",now).error!=null,"v1明文拒");
   ok(McpRemote.parseEnvelope(body,"other123456",now).error!=null,"req不一致拒");
   ok(!body.contains("tok123"),"令牌不进信封");
  });
  test("响应签名与截断",()->{
   String resp="{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"x\":\"y\"}}";
   String out=McpRemote.buildResponse("eva12345678",now,resp,null,"tok123");
   Object d=CaptureBlock.Json.parse(out);
   Map<?,?> m=(Map<?,?>)d;
   String payload=(String)m.get("payload");
   String expect=McpRemote.sign("tok123",
     McpRemote.respSignData("eva12345678",now,payload));
   ok(expect.equals(m.get("sig")),"响应签名ok");
   char[] big=new char[5*1024*1024];Arrays.fill(big,'x');
   String bigResp="{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"t\":\""
     +new String(big)+"\"}}";
   String out2=McpRemote.buildResponse("eva12345678",now,bigResp,null,"tok123");
   ok(out2.getBytes(StandardCharsets.UTF_8).length<=McpRemote.MAX_RESP_BYTES,
     "超限截断后不超封顶");
   ok(out2.contains("truncated"),"截断明示");
  });
  test("seen去重过期",()->{
   McpRemote.Seen s=new McpRemote.Seen(null,now);
   ok(s.add("eva12345678",now),"首次加入");
   ok(!s.add("eva12345678",now),"重复拒");
   ok(s.contains("eva12345678",now+1000),"窗口内在");
   ok(!s.contains("eva12345678",now+McpRemote.Seen.WINDOW_MS+1),"过期不在");
   McpRemote.Seen s2=new McpRemote.Seen(s.snapshot(now),now);
   ok(s2.contains("eva12345678",now+1000),"快照恢复");
  });
  test("假hub端到端轮询执行回传",()->{
   // 内存假中转站（沙箱禁 Java 直连 TCP，传输层注入；HTTP 层真机验）
   final List<Map<String,Object>> items=
     Collections.synchronizedList(new ArrayList<Map<String,Object>>());
   final Map<String,String> bodies=new ConcurrentHashMap<String,String>();
   final AtomicIntegerSeq seq=new AtomicIntegerSeq();
   McpRemoteRelay.Transport fake=new McpRemoteRelay.Transport(){
     public String get(String url,int maxBytes)throws Exception{
       if(url.contains("/api/items")){
         Map<String,Object> out=new LinkedHashMap<String,Object>();
         synchronized(items){out.put("items",new ArrayList<Object>(items));}
         return CaptureBlock.Json.write(out);
       }
       String id=URLDecoder.decode(
         url.substring(url.indexOf("id=")+3),"UTF-8");
       String body=bodies.get(id);
       if(body==null)throw new IllegalStateException("中转站返回 HTTP 404");
       return body;
     }
     public void post(String url,String body)throws Exception{
       Map<String,String> q=new HashMap<String,String>();
       for(String kv:url.substring(url.indexOf('?')+1).split("&")){
         int i=kv.indexOf('=');
         q.put(URLDecoder.decode(kv.substring(0,i),"UTF-8"),
               URLDecoder.decode(kv.substring(i+1),"UTF-8"));
       }
       String id="item"+seq.next();
       bodies.put(id,body);
       Map<String,Object> it=new LinkedHashMap<String,Object>();
       it.put("id",id);it.put("name",q.get("name"));it.put("note",q.get("note"));
       it.put("size",(long)body.getBytes(StandardCharsets.UTF_8).length);
       it.put("time",System.currentTimeMillis()/1000L);
       synchronized(items){items.add(0,it);}
     }
   };
   String msg="{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\","
     +"\"params\":{\"name\":\"workshop_status\",\"arguments\":{}}}";
   String req="eva87654321";
   String body=envelope("tok123",req,System.currentTimeMillis(),msg);
   bodies.put("req1",body);
   Map<String,Object> it=new LinkedHashMap<String,Object>();
   it.put("id","req1");it.put("name",McpRemote.reqName(req));
   it.put("note",McpRemote.reqNote(req));
   it.put("size",(long)body.getBytes(StandardCharsets.UTF_8).length);
   it.put("time",System.currentTimeMillis()/1000L);
   synchronized(items){items.add(0,it);}
   String badReq="evabad12345";
   String badBody=envelope("wrong",badReq,System.currentTimeMillis(),msg);
   bodies.put("req2",badBody);
   Map<String,Object> it2=new LinkedHashMap<String,Object>();
   it2.put("id","req2");it2.put("name",McpRemote.reqName(badReq));
   it2.put("note",McpRemote.reqNote(badReq));
   it2.put("size",(long)badBody.getBytes(StandardCharsets.UTF_8).length);
   it2.put("time",System.currentTimeMillis()/1000L);
   synchronized(items){items.add(0,it2);}
   final List<String> executed=Collections.synchronizedList(new ArrayList<String>());
   McpRemoteRelay relay=new McpRemoteRelay("https://hub.example.com","","tok123",2,
     messageJson->{executed.add(messageJson);
       return "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"ok\":true}}";},
     new McpRemote.Seen(null,System.currentTimeMillis()),
     new McpRemoteRelay.Listener(){
       public void onStatus(String d){}
       public void onSeenChanged(List<String> s){}},fake);
   relay.start();
   String respBody=null,badRespBody=null;
   long deadline=System.currentTimeMillis()+20000L;
   while(System.currentTimeMillis()<deadline
       &&(respBody==null||badRespBody==null)){
     synchronized(items){
       for(Map<String,Object> x:items){
         String[] parsed=McpRemote.parseNote(String.valueOf(x.get("note")));
         if(parsed!=null&&McpRemote.RESP_TAG.equals(parsed[0])){
           if(parsed[1].equals(req))respBody=bodies.get(String.valueOf(x.get("id")));
           if(parsed[1].equals(badReq))badRespBody=bodies.get(String.valueOf(x.get("id")));
         }
       }
     }
     if(respBody==null||badRespBody==null)Thread.sleep(300);
   }
   relay.stop();
   ok(respBody!=null,"收到响应条目 status="+relay.lastDetail);
   ok(badRespBody!=null,"坏签名收到错误响应");
   ok(executed.size()==1,"只执行好签名一次，实际"+executed.size());
   Object d=CaptureBlock.Json.parse(respBody);
   Map<?,?> m=(Map<?,?>)d;
   String payload=(String)m.get("payload");
   ok(payload.contains("\"ok\":true"),"响应正文ok: "+payload);
   long ts=((Number)m.get("ts")).longValue();
   ok(McpRemote.sign("tok123",McpRemote.respSignData(req,ts,payload))
      .equals(m.get("sig")),"响应签名可验");
   ok(badRespBody.contains("鉴权失败"),"坏签名明示鉴权失败");
   ok(!respBody.contains("tok123")&&!badRespBody.contains("tok123"),
      "令牌不进响应条目");
  });
  System.out.println("V690 "+pass+" PASS "+fail+" FAIL");
  if(fail>0)System.exit(1);
 }
 static byte[] readAll(InputStream in)throws IOException{
  ByteArrayOutputStream bos=new ByteArrayOutputStream();
  byte[] buf=new byte[8192];int n;
  while((n=in.read(buf))>0)bos.write(buf,0,n);
  return bos.toByteArray();
 }
 static final class AtomicIntegerSeq{
  private int v;synchronized int next(){return ++v;}
 }
}

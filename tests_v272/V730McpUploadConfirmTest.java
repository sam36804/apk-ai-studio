package com.lvmancang.apkaistudio;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
public class V730McpUploadConfirmTest {
 static int pass=0,fail=0;interface Body{void run()throws Exception;}
 static void test(String n,Body b){try{b.run();pass++;System.out.println("PASS [v730] "+n);}catch(Throwable e){fail++;System.out.println("FAIL [v730] "+n+" :: "+e);}}
 static void ok(boolean c,String m){if(!c)throw new AssertionError(m);}
 static String envelope(String token,String req,long ts,String msg){
  Map<String,Object> e=new LinkedHashMap<String,Object>();
  e.put("v",2L);e.put("req",req);e.put("ts",ts);
  e.put("sig",McpRemote.sign(token,McpRemote.reqSignData(req,ts,msg)));
  e.put("messageJson",msg);
  return CaptureBlock.Json.write(e);
 }
 static String sha(byte[] b)throws Exception{
  byte[] d=MessageDigest.getInstance("SHA-256").digest(b);
  StringBuilder sb=new StringBuilder();
  for(byte x:d)sb.append(String.format(Locale.US,"%02x",x&0xff));
  return sb.toString();
 }
 // mode: 0=首次post落盘后抛回执丢失; 1=前两次post直接失败第三次成功
 static final class FakeHub implements McpRemoteRelay.Transport{
  final List<Map<String,Object>> items=
    Collections.synchronizedList(new ArrayList<Map<String,Object>>());
  final Map<String,String> bodies=new ConcurrentHashMap<String,String>();
  final int mode; int seq=0; int posts=0;
  FakeHub(int mode){this.mode=mode;}
  public String get(String url,int maxBytes)throws Exception{
   if(url.contains("/api/items")){
    Map<String,Object> out=new LinkedHashMap<String,Object>();
    synchronized(items){out.put("items",new ArrayList<Object>(items));}
    return CaptureBlock.Json.write(out);
   }
   String id=URLDecoder.decode(url.substring(url.indexOf("id=")+3),"UTF-8");
   String body=bodies.get(id);
   if(body==null)throw new IllegalStateException("中转站返回 HTTP 404");
   return body;
  }
  public void post(String url,String body)throws Exception{
   posts++;
   if(mode==1&&posts<=2)throw new IllegalStateException("CF断流");
   Map<String,String> q=new HashMap<String,String>();
   for(String kv:url.substring(url.indexOf('?')+1).split("&")){
    int i=kv.indexOf('=');
    q.put(URLDecoder.decode(kv.substring(0,i),"UTF-8"),
          URLDecoder.decode(kv.substring(i+1),"UTF-8"));
   }
   String id="item"+(++seq);
   bodies.put(id,body);
   Map<String,Object> it=new LinkedHashMap<String,Object>();
   it.put("id",id);it.put("name",q.get("name"));it.put("note",q.get("note"));
   byte[] bytes=body.getBytes(StandardCharsets.UTF_8);
   it.put("size",(long)bytes.length);it.put("sha256",sha(bytes));
   it.put("time",System.currentTimeMillis()/1000L);
   synchronized(items){items.add(0,it);}
   if(mode==0&&posts==1)
    throw new IllegalStateException("回传响应未确认（回执丢失）");
  }
  void addReq(String req,String body){
   bodies.put("req-"+req,body);
   Map<String,Object> it=new LinkedHashMap<String,Object>();
   it.put("id","req-"+req);it.put("name",McpRemote.reqName(req));
   it.put("note",McpRemote.reqNote(req));
   it.put("size",(long)body.getBytes(StandardCharsets.UTF_8).length);
   it.put("time",System.currentTimeMillis()/1000L);
   synchronized(items){items.add(0,it);}
  }
  List<String> respBodies(String req){
   List<String> out=new ArrayList<String>();
   synchronized(items){
    for(Map<String,Object> x:items){
     String[] parsed=McpRemote.parseNote(String.valueOf(x.get("note")));
     if(parsed!=null&&McpRemote.RESP_TAG.equals(parsed[0])
        &&parsed[1].equals(req))out.add(bodies.get(String.valueOf(x.get("id"))));
    }
   }
   return out;
  }
 }
 static McpRemoteRelay relay(FakeHub hub){
  return new McpRemoteRelay("https://hub.example.com","","tok123",2,
   messageJson->"{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"ok\":true}}",
   new McpRemote.Seen(null,System.currentTimeMillis()),
   new McpRemoteRelay.Listener(){
    public void onStatus(String d){}
    public void onSeenChanged(List<String> s){}},hub);
 }
 static String msg="{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\","
   +"\"params\":{\"name\":\"workshop_status\",\"arguments\":{}}}";
 public static void main(String[] a)throws Exception{
  test("回执丢失但已落盘:核对sha确认不重复不报错",()->{
   FakeHub hub=new FakeHub(0);
   String req="eva73000001";
   hub.addReq(req,envelope("tok123",req,System.currentTimeMillis(),msg));
   McpRemoteRelay r=relay(hub);r.start();
   long deadline=System.currentTimeMillis()+20000L;
   while(System.currentTimeMillis()<deadline&&r.handledCount<1)
    Thread.sleep(200);
   r.stop();
   ok(r.handledCount==1,"handled=1 实际"+r.handledCount+" "+r.lastDetail);
   List<String> resp=hub.respBodies(req);
   ok(resp.size()==1,"只一条真响应 实际"+resp.size());
   ok(resp.get(0).contains("\\\"ok\\\":true"),"真响应正文在");
   ok(!resp.get(0).contains("执行失败"),"不误报执行失败");
  });
  test("上传连败两次第三次成功:重试送达",()->{
   FakeHub hub=new FakeHub(1);
   String req="eva73000002";
   hub.addReq(req,envelope("tok123",req,System.currentTimeMillis(),msg));
   McpRemoteRelay r=relay(hub);r.start();
   long deadline=System.currentTimeMillis()+25000L;
   while(System.currentTimeMillis()<deadline&&r.handledCount<1)
    Thread.sleep(200);
   r.stop();
   ok(r.handledCount==1,"handled=1 实际"+r.handledCount+" "+r.lastDetail);
   ok(hub.posts>=3,"重试至少3次 实际"+hub.posts);
   List<String> resp=hub.respBodies(req);
   ok(resp.size()==1&&resp.get(0).contains("\\\"ok\\\":true"),"真响应送达");
  });
  System.out.println("V730 "+pass+" PASS "+fail+" FAIL");
  if(fail>0)System.exit(1);
 }
}

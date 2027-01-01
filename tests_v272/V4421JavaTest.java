package com.lvmancang.apkaistudio;
import java.io.File;import java.nio.file.Files;
public class V4421JavaTest{
 static int pass=0,fail=0;interface Body{void run()throws Exception;}
 static void test(String n,Body b){try{b.run();pass++;System.out.println("PASS [v4421] "+n);}catch(Throwable e){fail++;System.out.println("FAIL [v4421] "+n+" :: "+e);}}
 static void assertTrue(boolean c,String m){if(!c)throw new AssertionError(m);}
 // 模拟桥层 JSON 转义长度（引号/反斜杠/控制字符膨胀）
 static int jsonEscapedLen(String s){int n=2;for(int i=0;i<s.length();i++){char c=s.charAt(i);
  n+=(c=='"'||c=='\\'||c=='\n'||c=='\r'||c=='\t')?2:(c<0x20?6:1);}return n;}
 public static void main(String[] a){
  test("200KB以上大文本64KB分段每段JSON不超桥上限且拼回完整",()->{
   StringBuilder sb=new StringBuilder();
   for(int i=0;sb.length()<320000;i++)
     sb.append("<item name=\"x").append(i).append("\">value\\path \"q\" 中文</item>\n");
   String full=sb.toString();
   assertTrue(full.getBytes("UTF-8").length>200*1024,"样例须>200KB");
   byte[] bytes=full.getBytes("UTF-8");
   StringBuilder joined=new StringBuilder();int off=0,segs=0;
   while(off<bytes.length){
     int want=Math.min(MemoryGuard.FILE_RANGE_MAX_BYTES,bytes.length-off);
     // 行尾对齐（与 readFileRange 同口径的简化版）
     int consumed=want;
     if(off+want<bytes.length){int nl=-1;
       for(int k=consumed-1;k>=consumed/2;k--)if(bytes[off+k]=='\n'){nl=k;break;}
       if(nl>=0)consumed=nl+1;}
     String seg=new String(bytes,off,consumed,"UTF-8");
     int jsonLen=jsonEscapedLen(seg)+200; // content 转义 + 其余字段余量
     assertTrue(jsonLen<=MemoryGuard.WEBVIEW_MAX_CHARS,
       "单段JSON超桥上限 seg="+segs+" jsonLen="+jsonLen);
     joined.append(seg);off+=consumed;segs++;
   }
   assertTrue(segs>=5,"应多段 segs="+segs);
   assertTrue(joined.toString().equals(full),"拼回须与原文逐字一致");
  });
  test("分段上限64KB+截断标记可识别+前端不再请求200000",()->{
   assertTrue(MemoryGuard.FILE_RANGE_MAX_BYTES==65536,"64KB");
   StringBuilder sb=new StringBuilder();
   for(int i=0;i<300000;i++)sb.append('y');
   String tr=MemoryGuard.truncateForWebView(sb.toString());
   assertTrue(MemoryGuard.isTruncatedForWebView(tr),"标记可识别供diff不可比");
   assertTrue(!MemoryGuard.isTruncatedForWebView("正常旧内容"),"正常内容不误判");
   String chat=new String(Files.readAllBytes(
     new File("app/web/chat.js").toPath()),"UTF-8");
   assertTrue(!chat.contains("readFileRange',[path,0,200000]"),"编辑器首段已降64KB");
   assertTrue(chat.contains("readFileRange',[path,0,65536]"),"编辑器首段64KB");
   assertTrue(chat.contains("diff 不可比"),"write_file截断标不可比");
   String main=new String(Files.readAllBytes(new File(
     "app/src/com/lvmancang/apkaistudio/MainActivity.java").toPath()),"UTF-8")
     +new String(Files.readAllBytes(new File(
     "app/src/com/lvmancang/apkaistudio/BridgeCore.java").toPath()),"UTF-8");
   assertTrue(main.contains("trimBridgeResult"),"桥层结构化截断");
   assertTrue(!main.contains("JSONObject.quote(MemoryGuard.truncateForWebView("),
     "桥回调不再硬切JSON");
  });
  System.out.println("V4421JavaTest pass="+pass+" fail="+fail);
  if(fail>0)System.exit(1);
 }
}

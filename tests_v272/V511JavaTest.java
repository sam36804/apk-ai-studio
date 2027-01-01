package com.lvmancang.apkaistudio;
import java.io.*;
import java.nio.file.Files;
public class V511JavaTest{
 static int pass=0,fail=0;interface Body{void run()throws Exception;}
 static void test(String n,Body b){try{b.run();pass++;System.out.println("PASS [v511] "+n);}catch(Throwable e){fail++;System.out.println("FAIL [v511] "+n+" :: "+e);}}
 static void assertTrue(boolean c,String m){if(!c)throw new AssertionError(m);}
 static String src(String p)throws Exception{return new String(Files.readAllBytes(new File(p).toPath()),"UTF-8");}
 static int count(String s,String sub){int n=0,i=0;while((i=s.indexOf(sub,i))>=0){n++;i+=sub.length();}return n;}
 public static void main(String[] a){
  test("工具箱悬浮窗直达独立录制页不跳插件中心",()->{
   String tpl=src("app/web/index.tpl.html");
   // v7.5.0 UI 改版：图标由 emoji 换成 SVG，按「入口+标题」断言，不钉图标内容
   String tile="\"><span class=\"ico\">(?:(?!</span>).)*</span><b>悬浮窗录制</b>";
   assertTrue(java.util.regex.Pattern.compile("onclick=\"openRecorder\\(\\)"+tile).matcher(tpl).find(),
       "工具箱悬浮窗入口=openRecorder");
   assertTrue(!java.util.regex.Pattern.compile("onclick=\"openPluginCenter\\(\\)"+tile).matcher(tpl).find(),
       "悬浮窗入口不再跳插件中心");
   assertTrue(tpl.contains("id=\"page-recorder\""),"独立录制页存在");
   assertTrue(tpl.contains("id=\"recPkg\""),"录制页自带目标包名输入");
   assertTrue(count(tpl,"id=\"recorderResult\"")==1,"recorderResult 唯一不重复id");
   assertTrue(count(tpl,"id=\"recPkg\"")==1,"recPkg 唯一");
   String core=src("app/web/core.js");
   assertTrue(core.contains("recorder:'悬浮窗录制'"),"页标题");
   assertTrue(core.contains("recorder:'tools'"),"底栏归工具箱");
   assertTrue(core.contains("p==='recorder'"),"切页预填钩子");
   String chat=src("app/web/chat.js");
   assertTrue(chat.contains("function openRecorder(){switchPage('recorder')"),
       "openRecorder 切独立页");
   assertTrue(chat.contains("$('recPkg')"),"建插件读录制页包名");
   assertTrue(chat.contains("function recorderPrefill()"),"已选应用自动带入");
  });
  test("版本6.6.0/code142一致",()->{
   assertTrue(src("app/web/core.js").contains("APP_VERSION='9.0.11'"),"APP_VERSION");
   String bs=src("build.sh");
   assertTrue(bs.contains("VERSION_NAME:-9.0.11}"),"build版本名");
   assertTrue(bs.contains("VERSION_CODE:-168}"),"build版本码");
  });
  System.out.println("V511: "+pass+" pass / "+fail+" fail");
  if(fail>0)System.exit(1);
 }
}

package com.lvmancang.apkaistudio;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
public class V502JavaTest{
 static int pass=0,fail=0;interface Body{void run()throws Exception;}
 static void test(String n,Body b){try{b.run();pass++;System.out.println("PASS [v502] "+n);}catch(Throwable e){fail++;System.out.println("FAIL [v502] "+n+" :: "+e);}}
 static void assertTrue(boolean c,String m){if(!c)throw new AssertionError(m);}
 static String src(String p)throws Exception{return new String(Files.readAllBytes(new File(p).toPath()),"UTF-8");}
 public static class Base{ private boolean couldReward=false; public static int counter=0; }
 public static class Video extends Base{
  public boolean close(boolean ended){ return ended; }
  public String label(String s,int n){ return s+n; }
 }
 public static void main(String[] a){
  test("参数改写close(Z)与多参数",()->{
   Object[] orig={Boolean.FALSE};
   Object[] out=PluginConfig.applyArgSpec("0=boolean:true",orig,
       new Class<?>[]{boolean.class});
   assertTrue(Boolean.TRUE.equals(out[0]),"isEnded改true");
   assertTrue(Boolean.FALSE.equals(orig[0]),"原数组不动");
   Object[] out2=PluginConfig.applyArgSpec("1=int:7;0=string:a=b:c",
       new Object[]{"x",Integer.valueOf(1)},
       new Class<?>[]{String.class,int.class});
   assertTrue("a=b:c".equals(out2[0])&&Integer.valueOf(7).equals(out2[1]),"多参/string含=:");
   assertTrue(PluginConfig.applyArgSpec("",orig,new Class<?>[]{boolean.class})==orig,"空规格原样");
  });
  test("参数改写非法整单拒绝",()->{
   String[] bad={"0=boolean:yes","1=boolean:true","0=int:1","0=void",
     "0=boolean:true;0=boolean:false","x=boolean:true","0=",";0=boolean:true"};
   for(String spec:bad){
    boolean threw=false;
    try{PluginConfig.checkArgSpec(spec,new Class<?>[]{boolean.class});}
    catch(Throwable t){threw=true;}
    assertTrue(threw,"应拒绝 "+spec);
   }
   assertTrue(PluginConfig.argSpecError("0=boolean:true")==null,"合法无错");
   assertTrue(PluginConfig.argSpecError("0=bad:1")!=null,"坏规格报错");
  });
  test("字段置位父类private与静态",()->{
   Video v=new Video();
   int n=PluginConfig.applyFieldSpec("couldReward=boolean:true",v,Video.class);
   assertTrue(n==1,"置位个数");
   java.lang.reflect.Field f=PluginConfig.resolveField(Video.class,"couldReward");
   f.setAccessible(true);
   assertTrue(f.getBoolean(v),"couldReward=true");
   Base.counter=0;
   PluginConfig.applyFieldSpec("counter=int:42",null,Video.class);
   assertTrue(Base.counter==42,"静态字段置位");
  });
  test("字段置位非法拒绝",()->{
   String[] bad={"nope=boolean:true","couldReward=int:1","couldReward=void",
     "couldReward=boolean:true;couldReward=boolean:false","1x=boolean:true"};
   for(String spec:bad){
    boolean threw=false;
    try{PluginConfig.checkFieldSpec(spec,Video.class);}
    catch(Throwable t){threw=true;}
    assertTrue(threw,"应拒绝 "+spec);
   }
   boolean threw=false;
   try{PluginConfig.applyFieldSpec("couldReward=boolean:true",null,Video.class);}
   catch(Throwable t){threw=true;}
   assertTrue(threw,"非静态无this拒绝");
  });
  test("配置往返与身份键含新规格",()->{
   PluginConfig.Plugin p=new PluginConfig.Plugin();
   p.id="p1";p.type=PluginConfig.TYPE_METHOD_HOOK;p.name="奖励";
   p.cls="io.dcloud.feature.ad.VideoAOL";p.method="onClose";
   p.argSpec="0=boolean:true";p.fieldSpec="couldReward=boolean:true";
   List<PluginConfig.Plugin> one=new ArrayList<PluginConfig.Plugin>();one.add(p);
   List<PluginConfig.Plugin> back=PluginConfig.parse(PluginConfig.serialize(one));
   assertTrue(back.size()==1&&"0=boolean:true".equals(back.get(0).argSpec)
       &&"couldReward=boolean:true".equals(back.get(0).fieldSpec),"往返保真");
   PluginConfig.Plugin q=new PluginConfig.Plugin();
   q.id="p1";q.type=p.type;q.cls=p.cls;q.method=p.method;
   assertTrue(!PluginConfig.identityKey(p).equals(PluginConfig.identityKey(q)),
       "改规格=新身份旧Hook门控");
   // 旧配置无新列兼容
   List<PluginConfig.Plugin> old=PluginConfig.parse(
       "p2\t1\tcom.a\tmethod_hook\tH\tcom.a.Main\tfoo\t\tboolean:true\t1\t(Z)Z\n");
   assertTrue(old.size()==1&&old.get(0).argSpec.isEmpty()
       &&old.get(0).fieldSpec.isEmpty(),"旧配置兼容");
  });
  test("HookEntry与前端接线",()->{
   String h=src("app/src/com/lvmancang/apkaistudio/HookEntry.java");
   assertTrue(h.contains("applyFieldSpec(p.fieldSpec"),"字段置位接线");
   assertTrue(h.contains("applyArgSpec("),"参数改写接线");
   assertTrue(h.contains("chain.proceed(callArgs)"),"新参数proceed");
   assertTrue(h.contains("checkArgSpec(p.argSpec"),"装Hook前预检参数");
   assertTrue(h.contains("checkFieldSpec(p.fieldSpec, clazz)"),"装Hook前预检字段");
   String chat=src("app/web/chat.js");
   assertTrue(chat.contains("arg_rewrite")&&chat.contains("field_set"),"工具schema");
   assertTrue(chat.contains("validateArgSpec")&&chat.contains("validateFieldSpec"),"前端校验");
   assertTrue(src("app/web/index.tpl.html").contains("lpArgSpec")
       &&src("app/web/index.tpl.html").contains("lpFieldSpec"),"插件中心输入");
   assertTrue(src("app/web/core.js").contains("arg_rewrite")
       &&src("app/web/core.js").contains("CAPABILITY_VERSION='cap-48'"),"能力说明cap-14");
   String sb=src("app/src/com/lvmancang/apkaistudio/Sandbox.java");
   assertTrue(sb.contains("scan(work, true, o.limits, true)"),"CI沙箱000修复接线");
  });
  test("版本6.6.0/code142一致",()->{
   assertTrue(src("app/web/core.js").contains("APP_VERSION='9.0.11'"),"APP_VERSION");
   String bs=src("build.sh");
   assertTrue(bs.contains("VERSION_NAME:-9.0.11}"),"build版本名");
   assertTrue(bs.contains("VERSION_CODE:-168}"),"build版本码");
  });
  System.out.println("V502: "+pass+" pass / "+fail+" fail");
  if(fail>0)System.exit(1);
 }
}

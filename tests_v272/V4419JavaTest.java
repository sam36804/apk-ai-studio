package com.lvmancang.apkaistudio;
import java.lang.reflect.Method;import java.util.List;
public class V4419JavaTest{
 static int pass=0,fail=0;interface Body{void run()throws Exception;}
 static void test(String n,Body b){try{b.run();pass++;System.out.println("PASS [v4419] "+n);}catch(Throwable e){fail++;System.out.println("FAIL [v4419] "+n+" :: "+e);}}
 static void assertTrue(boolean c,String m){if(!c)throw new AssertionError(m);}
 public interface Iface{
  default int d(){return 1;}
  int a();
 }
 public static class Base{
  public int f(String s){return 1;}
  public int f(String s,int i){return i;}
  protected int g(){return 2;}
  private int h(){return 3;}
  int pkgPrivate(){return 4;}
  public Object cov(){return null;}
 }
 public static class Sub extends Base implements Iface{
  @Override public int f(String s){return 9;}
  @Override public String cov(){return "x";}
  @Override public int a(){return 5;}
 }
 public static void main(String[] a){
  test("继承方法解析父类/接口/最近声明优先",()->{
   List<Method> f=PluginConfig.resolveHookMethods(Sub.class,"f","");
   assertTrue(f.size()==2,"f两重载(子类覆盖+父类另一重载) "+f);
   boolean subF=false,baseF=false;
   for(Method m:f){
    if(m.getDeclaringClass()==Sub.class)subF=true;
    if(m.getDeclaringClass()==Base.class)baseF=true;
   }
   assertTrue(subF&&baseF,"覆盖取子类、未覆盖重载取父类 "+f);
   List<Method> g=PluginConfig.resolveHookMethods(Sub.class,"g","");
   assertTrue(g.size()==1&&g.get(0).getDeclaringClass()==Base.class,
    "protected父类方法 "+g);
   List<Method> d=PluginConfig.resolveHookMethods(Sub.class,"d","");
   assertTrue(d.size()==1&&d.get(0).getDeclaringClass()==Iface.class,
    "接口default方法 "+d);
   List<Method> am=PluginConfig.resolveHookMethods(Sub.class,"a","");
   assertTrue(am.size()==1&&am.get(0).getDeclaringClass()==Sub.class,
    "接口abstract跳过取实现 "+am);
  });
  test("继承私有不取/协变bridge不双装/签名过滤",()->{
   assertTrue(PluginConfig.resolveHookMethods(Sub.class,"h","").isEmpty(),
    "父类private不是子类成员不Hook");
   assertTrue(PluginConfig.resolveHookMethods(
    Base.class,"h","").size()==1,"目标类本身private仍可Hook");
   List<Method> cov=PluginConfig.resolveHookMethods(Sub.class,"cov","");
   assertTrue(cov.size()==1&&cov.get(0).getReturnType()==String.class,
    "协变只取最近声明不双装 "+cov);
   assertTrue(PluginConfig.resolveHookMethods(
    Sub.class,"pkgPrivate","").size()==1,"同包包私有继承可取");
   assertTrue(PluginConfig.resolveHookMethods(
    Sub.class,"g","()I").size()==1,"继承+签名命中");
   assertTrue(PluginConfig.resolveHookMethods(
    Sub.class,"g","()J").isEmpty(),"继承+签名不符不取");
   assertTrue(PluginConfig.resolveHookMethods(
    Sub.class,"nope","").isEmpty(),"无此方法空");
   assertTrue(PluginConfig.resolveHookMethods(null,"g","").isEmpty(),
    "null类空不崩");
  });
  test("动态类有界重试间隔封顶",()->{
   assertTrue(PluginConfig.hookRetryDelayMs(0)==2000L,"第1次2s");
   assertTrue(PluginConfig.hookRetryDelayMs(1)==5000L,"第2次5s");
   assertTrue(PluginConfig.hookRetryDelayMs(2)==15000L,"第3次15s");
   assertTrue(PluginConfig.hookRetryDelayMs(3)==30000L,"第4次30s");
   assertTrue(PluginConfig.hookRetryDelayMs(4)==-1L,"超限停止不无限轮询");
   assertTrue(PluginConfig.hookRetryDelayMs(-1)==-1L,"负数停止");
  });
  System.out.println("V4419JavaTest pass="+pass+" fail="+fail);
  if(fail>0)System.exit(1);
 }
}

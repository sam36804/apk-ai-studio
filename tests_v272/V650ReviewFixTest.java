package com.lvmancang.apkaistudio;
import java.util.*;
public class V650ReviewFixTest{
 static int pass=0,fail=0;interface Body{void run()throws Exception;}
 static void test(String n,Body b){try{b.run();pass++;System.out.println("PASS [v650] "+n);}catch(Throwable e){fail++;System.out.println("FAIL [v650] "+n+" :: "+e);}}
 static void ok(boolean c,String m){if(!c)throw new AssertionError(m);}
 static void throws_(Body b,String m){try{b.run();}catch(Exception e){return;}throw new AssertionError("应抛异常: "+m);}
 public static void main(String[] a){
  test("VERIFY_PASS只能在VERIFYING产生",()->{
   TaskStateMachine.Task t=TaskStateMachine.create("t1","x",10);
   throws_ (()->t.addEvidence("VERIFY_PASS","提前伪造"),"CREATED加VERIFY_PASS");
   t.transition(TaskStateMachine.State.RUNNING,"");
   throws_ (()->t.addEvidence("VERIFY_PASS","提前伪造"),"RUNNING加VERIFY_PASS");
   t.transition(TaskStateMachine.State.VERIFYING,"");
   t.addEvidence("VERIFY_PASS","真验证");
   t.transition(TaskStateMachine.State.DONE,"");
  });
  test("断点step与STEP证据不一致拒绝恢复",()->{
   TaskStateMachine.Task t=TaskStateMachine.create("t2","x",10);
   t.transition(TaskStateMachine.State.RUNNING,"");t.advanceStep("一步");
   String s=t.serialize();
   // 篡改 step 后重算校验和，仍须因证据不一致被拒
   String body=s.substring(0,s.indexOf("sha256=")).replace("step=1","step=5");
   String forged=body+"sha256="+TaskStateMachine.sha256(body)+"\n";
   throws_ (()->TaskStateMachine.restore(forged),"step伪造");
   ok(TaskStateMachine.restore(s).step()==1,"原断点可恢复");
  });
  test("Heavy结果协议矛盾字段拒绝",()->{
   String sha="aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
   ok(HeavyIsolation.validateResult("v=1\ntaskId=t\nstatus=FAILED\nerror=boom\nsha256="+sha+"\nbytes=10\n","t").startsWith("ERROR"),"FAILED带产物拒绝");
   ok(HeavyIsolation.validateResult("v=1\ntaskId=t\nstatus=OK\nsha256="+sha+"\nbytes=10\nerror=boom\n","t").startsWith("ERROR"),"OK带error拒绝");
   ok(HeavyIsolation.validateResult(HeavyIsolation.buildResult("t","OK",sha,10,null,5),"t").startsWith("OK"),"正常OK通过");
   throws_ (()->HeavyIsolation.buildResult("t","OK",null,0,null,0),"buildResult假OK");
   throws_ (()->HeavyIsolation.buildResult("t","FAILED",sha,10,"x",0),"buildResult失败带产物");
   throws_ (()->HeavyIsolation.buildResult("t","DONE",sha,10,null,0),"buildResult非法status");
  });
  test("HookDebug JSON脱敏与target截断",()->{
   String r=HookDebug.redact("{\"token\":\"abc123\",\"password\":\"p@ss\",\"ok\":1}");
   ok(!r.contains("abc123")&&!r.contains("p@ss"),"JSON敏感值打码: "+r);
   HookDebug.Session s=HookDebug.create("s1","x",10);s.arm();
   HookDebug.Event e=s.record(1,"com.example.Foo token=secretvalue "+new String(new char[300]).replace("\0","y"),"a","b");
   ok(!e.target.contains("secretvalue")&&e.target.length()<=210,"target脱敏截断");
  });
  test("PluginTemplate校验锚定防注释冒充",()->{
   Map<String,String> f=new LinkedHashMap<String,String>(PluginTemplate.generate("com.example.plugin","com.target.app","P","MainHook"));
   ok(PluginTemplate.validate(f,"com.example.plugin","com.target.app","MainHook")==null,"生成集通过");
   Map<String,String> g=new LinkedHashMap<String,String>(f);
   g.put("AndroidManifest.xml","<manifest package=\"com.evil.x\"><!-- package=\"com.example.plugin\" xposedmodule --></manifest>");
   ok(PluginTemplate.validate(g,"com.example.plugin","com.target.app","MainHook")!=null,"注释冒充manifest拒绝");
   Map<String,String> h=new LinkedHashMap<String,String>(f);
   String srcKey="src/com/example/plugin/MainHook.java";
   h.put(srcKey,"package com.example.plugin;\n// public class MainHook\nclass Other{TARGET=\"com.target.app\";}");
   ok(PluginTemplate.validate(h,"com.example.plugin","com.target.app","MainHook")!=null,"注释冒充类声明拒绝");
  });
  test("Smali重载标签不串扰",()->{
   String smali=".class public LA;\n.super Ljava/lang/Object;\n"
    +".method public f(I)V\n .registers 2\n :lab\n return-void\n.end method\n"
    +".method public f(J)V\n .registers 3\n goto :lab\n return-void\n.end method\n";
   List<SmaliEditor.Issue> v=SmaliEditor.validate(smali);
   ok(v.toString().contains("跳转目标未定义"),"重载另一方法标签不算定义: "+v);
  });
  test("Smali wide参数p寄存器不误报",()->{
   String smali=".class public LA;\n.super Ljava/lang/Object;\n"
    +".method public f(JD)V\n .registers 6\n move-wide v0, p1\n move-wide v2, p3\n return-void\n.end method\n";
   ok(SmaliEditor.validate(smali).isEmpty(),"p3为double槽合法: "+SmaliEditor.validate(smali));
  });
  test("Smali字符串冒号与switch payload不误报",()->{
   String smali=".class public LA;\n.super Ljava/lang/Object;\n"
    +".method public f(I)V\n .registers 3\n const-string v0, \"see :nowhere\"\n"
    +" packed-switch v0, :pswitch_data_0\n return-void\n"
    +" :pswitch_data_0\n .packed-switch 0x0\n  :pswitch_0\n .end packed-switch\n"
    +" :pswitch_0\n return-void\n.end method\n";
   ok(SmaliEditor.validate(smali).isEmpty(),"字符串/payload不误报: "+SmaliEditor.validate(smali));
  });
  test("Smali catch标签未定义检出",()->{
   String smali=".class public LA;\n.super Ljava/lang/Object;\n"
    +".method public f()V\n .registers 1\n :try_start\n return-void\n :try_end\n"
    +" .catch Ljava/lang/Exception; {:try_start .. :try_end} :handler_missing\n.end method\n";
   ok(SmaliEditor.validate(smali).toString().contains("handler_missing"),"catch标签检出");
  });
  System.out.println("V650 "+pass+" PASS "+fail+" FAIL");
  if(fail>0)System.exit(1);
 }
}

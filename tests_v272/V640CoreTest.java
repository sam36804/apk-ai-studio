package com.lvmancang.apkaistudio;
import java.io.File;import java.nio.file.*;import java.util.*;
public class V640CoreTest{
 static int pass=0,fail=0;interface Body{void run()throws Exception;}
 static void test(String n,Body b){try{b.run();pass++;System.out.println("PASS [v640] "+n);}catch(Throwable e){fail++;System.out.println("FAIL [v640] "+n+" :: "+e);}}
 static void ok(boolean c,String m){if(!c)throw new AssertionError(m);}
 static void throws_(Body b,String m){try{b.run();}catch(Exception e){return;}throw new AssertionError("应抛异常: "+m);}
 static final String SMALI=
  ".class public Lcom/example/Foo;\n.super Ljava/lang/Object;\n.implements Lcom/example/Bar;\n"
  +".source \"Foo.java\"\n.field private count:I\n.field public static final TAG:Ljava/lang/String; = \"x\"\n"
  +".method public constructor <init>()V\n    .registers 1\n    invoke-direct {p0}, Ljava/lang/Object;-><init>()V\n    return-void\n.end method\n"
  +".method public bump(I)I\n    .registers 3\n    :loop\n    iget v0, p0, Lcom/example/Foo;->count:I\n"
  +"    add-int v0, v0, p1\n    if-lez v0, :loop\n    const-string v1, \"token=abc # not comment\"\n    return v0\n.end method\n";
 public static void main(String[] a){
  // ---- TaskStateMachine ----
  test("任务合法迁移全链到DONE",()->{
   TaskStateMachine.Task t=TaskStateMachine.create("t1","改包",50);
   t.transition(TaskStateMachine.State.PLANNED,"计划");
   t.transition(TaskStateMachine.State.RUNNING,"开跑");
   t.advanceStep("第一步");t.advanceStep("第二步");
   ok(t.step()==2,"step2");
   t.transition(TaskStateMachine.State.WAITING_USER,"等确认");
   t.transition(TaskStateMachine.State.RUNNING,"继续");
   t.transition(TaskStateMachine.State.VERIFYING,"验证");
   t.addEvidence("VERIFY_PASS","探针全过");
   t.transition(TaskStateMachine.State.DONE,"完成");
   ok(t.state()==TaskStateMachine.State.DONE,"done");
   ok(t.history().size()==7,"history "+t.history());
  });
  test("防假DONE无验证证据拒绝",()->{
   TaskStateMachine.Task t=TaskStateMachine.create("t2","x",10);
   t.transition(TaskStateMachine.State.RUNNING,"");
   throws_ (()->t.transition(TaskStateMachine.State.DONE,""),"RUNNING直达DONE非法");
   t.transition(TaskStateMachine.State.VERIFYING,"");
   throws_ (()->t.transition(TaskStateMachine.State.DONE,""),"无VERIFY_PASS");
   t.addEvidence("FILE","out.apk存在");
   throws_ (()->t.transition(TaskStateMachine.State.DONE,""),"普通证据不够");
   ok(t.report().contains("未 DONE"),"report诚实");
  });
  test("终态不可逆与非法迁移",()->{
   TaskStateMachine.Task t=TaskStateMachine.create("t3","x",10);
   throws_ (()->t.transition(TaskStateMachine.State.VERIFYING,""),"CREATED->VERIFYING");
   throws_ (()->t.transition(TaskStateMachine.State.CREATED,""),"自迁移");
   t.transition(TaskStateMachine.State.CANCELLED,"取消");
   throws_ (()->t.transition(TaskStateMachine.State.RUNNING,""),"终态复活");
   throws_ (()->t.addEvidence("STEP","x"),"终态加证据");
   ok(TaskStateMachine.isTerminal(TaskStateMachine.State.FAILED),"terminal");
   ok(!TaskStateMachine.canTransition(TaskStateMachine.State.DONE,TaskStateMachine.State.RUNNING),"table");
  });
  test("步数上限与非RUNNING推进拒绝",()->{
   TaskStateMachine.Task t=TaskStateMachine.create("t4","x",2);
   throws_ (()->t.advanceStep("x"),"CREATED推进");
   t.transition(TaskStateMachine.State.RUNNING,"");
   t.advanceStep("a");t.advanceStep("b");
   throws_ (()->t.advanceStep("c"),"超上限");
   t.transition(TaskStateMachine.State.PAUSED,"");
   throws_ (()->t.advanceStep("d"),"PAUSED推进");
   t.transition(TaskStateMachine.State.INTERRUPTED,"被杀");
   t.transition(TaskStateMachine.State.RUNNING,"断点续跑");
   ok(t.step()==2,"step保留");
  });
  test("断点序列化恢复往返",()->{
   TaskStateMachine.Task t=TaskStateMachine.create("task-9","标题|含分隔\n符",50);
   t.transition(TaskStateMachine.State.PLANNED,"p");
   t.transition(TaskStateMachine.State.RUNNING,"r");
   t.advanceStep("步|骤\n一");t.addEvidence("FILE","a|b.apk");
   t.transition(TaskStateMachine.State.INTERRUPTED,"切后台被杀");
   TaskStateMachine.Task r=TaskStateMachine.restore(t.serialize());
   ok(r.id.equals("task-9")&&r.title.equals(t.title),"id/title");
   ok(r.state()==TaskStateMachine.State.INTERRUPTED&&r.step()==1,"state/step");
   ok(r.evidence().size()==2&&r.history().equals(t.history()),"evidence/history");
   r.transition(TaskStateMachine.State.RUNNING,"恢复续跑");
  });
  test("断点篡改/未知字段/假DONE恢复拒绝",()->{
   TaskStateMachine.Task t=TaskStateMachine.create("t5","x",10);
   t.transition(TaskStateMachine.State.RUNNING,"");t.advanceStep("a");
   String s=t.serialize();
   throws_ (()->TaskStateMachine.restore(s.replace("step=1","step=9")),"篡改step校验和");
   throws_ (()->TaskStateMachine.restore(s+"extra=1\n"),"sha后加字段");
   throws_ (()->TaskStateMachine.restore(""),"空");
   throws_ (()->TaskStateMachine.restore("v=1\nstate=DONE\n"),"缺字段无校验和");
   // 伪造带正确校验和但 DONE 无证据：借 serialize 后改状态并重算校验和
   String body=s.substring(0,s.indexOf("sha256="));
   String fake=body.replace("state=RUNNING","state=DONE").replace("history=CREATED,RUNNING","history=CREATED,RUNNING,VERIFYING,DONE");
   String forged=fake+"sha256="+TaskStateMachine.sha256(fake)+"\n";
   throws_ (()->TaskStateMachine.restore(forged),"伪造DONE无VERIFY_PASS");
   String fake2=body.replace("history=CREATED,RUNNING","history=CREATED,DONE");
   throws_ (()->TaskStateMachine.restore(fake2+"sha256="+TaskStateMachine.sha256(fake2)+"\n"),"迁移链非法");
  });
  test("任务创建参数校验",()->{
   throws_ (()->TaskStateMachine.create("","x",10),"空id");
   throws_ (()->TaskStateMachine.create("a/b","x",10),"id含斜杠");
   throws_ (()->TaskStateMachine.create("t"," ",10),"空标题");
   throws_ (()->TaskStateMachine.create("t","x",0),"maxSteps0");
  });
  // ---- HeavyIsolation ----
  test("重型分类必须隔离未知明示",()->{
   for(String k:new String[]{"jadx","dexkit","dex_index","pack","unpack","smali","search"}){
    HeavyIsolation.Plan p=HeavyIsolation.classify(k);
    ok(p.known&&p.isolated&&p.process.equals(":heavy"),k+"隔离");
   }
   ok(HeavyIsolation.classify("JADX-Decompile").kind==HeavyIsolation.Kind.JADX,"别名大小写");
   HeavyIsolation.Plan u=HeavyIsolation.classify("quantum_thing");
   ok(!u.known&&u.isolated&&u.report().contains("未知"),"未知保守隔离明示");
   ok(!HeavyIsolation.classify("light").isolated,"light主进程");
   ok(HeavyIsolation.requiresIsolation(null),"空类型保守隔离");
  });
  test("隔离请求校验预算与进程",()->{
   ok(HeavyIsolation.validateRequest("jadx",":heavy",60000,512).startsWith("OK:"),"合法");
   ok(HeavyIsolation.validateRequest("jadx","main",60000,512).startsWith("ERROR:"),"main跑jadx拒绝");
   ok(HeavyIsolation.validateRequest("jadx",":heavy",99999999,512).contains("上限"),"超时超限");
   ok(HeavyIsolation.validateRequest("pack",":heavy",1000,99999).contains("上限"),"内存超限");
   ok(HeavyIsolation.validateRequest("unknown_x",":heavy",1000,128).contains("未知"),"未知拒绝执行");
   ok(HeavyIsolation.validateRequest("jadx",":heavy",0,128).startsWith("ERROR:"),"超时0");
  });
  test("取消令牌与用量预算",()->{
   HeavyIsolation.Token tok=new HeavyIsolation.Token(1000,5000);
   ok(tok.stopReason(2000)==null,"未超时");
   ok(tok.stopReason(6000)!=null&&tok.isExpired(6000),"超时");
   tok.cancel();ok("已取消".equals(tok.stopReason(2000)),"取消优先");
   HeavyIsolation.Plan p=HeavyIsolation.classify("dexkit");
   ok(HeavyIsolation.checkUsage(p,1000,100,null,0).startsWith("OK:"),"预算内");
   ok(HeavyIsolation.checkUsage(p,p.timeoutMs+1,100,null,0).startsWith("STOP:"),"超时停");
   ok(HeavyIsolation.checkUsage(p,1000,p.memoryMb+1,null,0).contains("内存"),"超内存停");
   ok(HeavyIsolation.checkUsage(null,0,0,null,0).startsWith("ERROR:"),"无计划");
  });
  test("结果文件协议防假成功",()->{
   String sha="0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
   String good=HeavyIsolation.buildResult("job1","OK",sha,12345,null,900);
   ok(HeavyIsolation.validateResult(good,"job1").startsWith("OK:"),"合法OK");
   ok(HeavyIsolation.validateResult(good,"other").contains("不一致"),"旧结果拒绝");
   throws_ (()->HeavyIsolation.buildResult("job1","OK",null,0,null,1),"OK无哈希拒绝生成");
   throws_ (()->HeavyIsolation.buildResult("job1","OK",sha,0,null,1),"OK零字节拒绝生成");
   ok(HeavyIsolation.validateResult(HeavyIsolation.buildResult("job1","FAILED",null,-1,"OOM",1),"job1").contains("未成功"),"FAILED明示");
   throws_ (()->HeavyIsolation.buildResult("job1","FAILED",null,-1,null,1),"FAILED无error拒绝生成");
   ok(HeavyIsolation.validateResult("v=1\ntaskId=job1\nstatus=MAYBE\n","job1").contains("未知"),"未知status");
   ok(HeavyIsolation.validateResult(good+"extra=1\n","job1").contains("未知字段"),"未知字段");
   ok(HeavyIsolation.validateResult("","job1").startsWith("ERROR:"),"空结果");
  });
  test("结果路径防穿越",()->{
   ok(HeavyIsolation.resultFileName("job-1").equals("job-1.result"),"文件名");
   throws_ (()->HeavyIsolation.resultFileName("../evil"),"穿越id");
   throws_ (()->HeavyIsolation.resultFileName("a/b"),"斜杠id");
   File base=Files.createTempDirectory("heavy").toFile();
   ok(HeavyIsolation.isWithin(base,new File(base,"x.result")),"内");
   ok(!HeavyIsolation.isWithin(base,new File(base,"../evil")),"外");
  });
  // ---- SmaliEditor ----
  test("smali解析类字段方法标签",()->{
   SmaliEditor.Doc d=SmaliEditor.parse(SMALI);
   ok(d.className.equals("Lcom/example/Foo;"),"class "+d.className);
   ok(d.superName.equals("Ljava/lang/Object;")&&d.interfaces.size()==1,"super/iface");
   ok(d.fields.size()==2&&d.fields.get(0).name.equals("count"),"fields");
   ok(d.methods.size()==2&&d.methods.get(1).name.equals("bump"),"methods");
   ok(d.methods.get(1).registers==3&&d.methods.get(1).paramCount()==1,"registers/params");
   ok(d.jumpTargets.keySet().toString().contains("bump(I)I@"),"jump target唯一键 "+d.jumpTargets.keySet());
   ok(d.methodAt(d.methods.get(1).startLine+2)==d.methods.get(1),"methodAt");
  });
  test("smali基本校验通过与报错定位",()->{
   ok(SmaliEditor.validate(SMALI).isEmpty(),"合法smali "+SmaliEditor.validate(SMALI));
   ok(SmaliEditor.validateReport(SMALI).contains("不等于汇编器"),"不夸大");
   String bad=SMALI.replace("if-lez v0, :loop","if-lez v9, :missing");
   List<SmaliEditor.Issue> v=SmaliEditor.validate(bad);
   ok(v.toString().contains("v9")&&v.toString().contains("越界"),"寄存器越界 "+v);
   ok(v.toString().contains(":missing"),"未定义标签 "+v);
   ok(!SmaliEditor.validate(".method public x()V\n return-void\n").isEmpty(),"缺class/end");
   ok(SmaliEditor.validate(SMALI.replace("return v0","frobnicate v0")).toString().contains("未知指令"),"未知指令");
   String dup=SMALI.replace("return v0",":loop\n    return v0");
   ok(SmaliEditor.validate(dup).toString().contains("重复"),"重复标签");
   ok(SmaliEditor.validate("").size()==1,"空内容");
  });
  test("smali高亮token分类",()->{
   List<SmaliEditor.Token> ts=SmaliEditor.highlight("    const-string v1, \"hi\" # note");
   ok(ts.get(0).type==SmaliEditor.TokenType.OPCODE,"opcode "+ts);
   boolean reg=false,str=false,com=false;
   for(SmaliEditor.Token t:ts){
    if(t.type==SmaliEditor.TokenType.REGISTER&&t.text.equals("v1"))reg=true;
    if(t.type==SmaliEditor.TokenType.STRING)str=true;
    if(t.type==SmaliEditor.TokenType.COMMENT)com=true;
   }
   ok(reg&&str&&com,"reg/str/comment "+ts);
   List<SmaliEditor.Token> d=SmaliEditor.highlight(".class public Lcom/example/Foo;");
   ok(d.get(0).type==SmaliEditor.TokenType.DIRECTIVE,"directive");
   boolean type=false;for(SmaliEditor.Token t:d)if(t.type==SmaliEditor.TokenType.TYPE)type=true;
   ok(type,"type token");
   List<SmaliEditor.Token> j=SmaliEditor.highlight("goto :loop");
   ok(j.get(1).type==SmaliEditor.TokenType.LABEL,"label token");
  });
  test("smali搜索替换预览不落盘",()->{
   SmaliEditor.ReplacePreview p=SmaliEditor.previewReplace(SMALI,"count","total",false);
   ok(p.error==null&&p.count==2,"字面命中 "+p.report());
   ok(p.newText.contains("total:I")&&!p.newText.contains("count"),"替换结果");
   ok(p.report().contains("未落盘"),"预览明示");
   SmaliEditor.ReplacePreview r=SmaliEditor.previewReplace(SMALI,"v([0-9])","r$1",true);
   ok(r.count>=3&&r.newText.contains("r0"),"正则组引用 "+r.count);
   ok(SmaliEditor.previewReplace(SMALI,"","x",false).error!=null,"空查找拒绝");
   ok(SmaliEditor.previewReplace(SMALI,"[","x",true).error!=null,"坏正则");
   ok(SmaliEditor.previewReplace(SMALI,"zzz","x",false).count==0,"零命中");
  });
  // ---- PluginTemplate ----
  test("插件模板生成文件集与自校验",()->{
   Map<String,String> f=PluginTemplate.generate("com.example.myhook","com.target.app","我的插件",null);
   ok(f.size()==6,"6文件 "+f.keySet());
   ok(f.get("META-INF/xposed/java_init.list").trim().equals("com.example.myhook.MainHook"),"入口");
   ok(f.get("META-INF/xposed/scope.list").contains("com.target.app"),"作用域");
   ok(f.get("AndroidManifest.xml").contains("xposedmodule"),"manifest");
   ok(f.containsKey("src/com/example/myhook/MainHook.java"),"源码路径");
   ok(PluginTemplate.validate(f,"com.example.myhook","com.target.app","MainHook")==null,"校验通过");
   ok(f.get("README.md").contains("不等于插件生效"),"不夸大");
  });
  test("插件模板参数与防穿越校验",()->{
   throws_ (()->PluginTemplate.generate("BadPkg","com.target.app","x",null),"大写包名");
   throws_ (()->PluginTemplate.generate("single","com.target.app","x",null),"单段包名");
   throws_ (()->PluginTemplate.generate("com.example.a","../evil","x",null),"目标穿越");
   throws_ (()->PluginTemplate.generate("com.example.a","com.example.a","x",null),"同包名");
   throws_ (()->PluginTemplate.generate("com.example.a","com.target.app","x","../Evil"),"入口穿越");
   throws_ (()->PluginTemplate.generate("com.example.a","com.target.app"," ",null),"空插件名");
   ok(!PluginTemplate.isSafeRelativePath("../x")&&!PluginTemplate.isSafeRelativePath("/x")
     &&!PluginTemplate.isSafeRelativePath("a//b")&&!PluginTemplate.isSafeRelativePath("a\\b"),"路径防穿越");
   ok(PluginTemplate.isSafeRelativePath("src/com/example/MainHook.java"),"合法路径");
   Map<String,String> f=new LinkedHashMap<String,String>(
     PluginTemplate.generate("com.example.myhook","com.target.app","x","Hook2"));
   f.put("../evil.txt","x");
   ok(PluginTemplate.validate(f,"com.example.myhook","com.target.app","Hook2")!=null,"校验拦穿越文件");
   Map<String,String> g=new LinkedHashMap<String,String>(
     PluginTemplate.generate("com.example.myhook","com.target.app","x",null));
   g.put("META-INF/xposed/scope.list","com.other.app\n");
   ok(PluginTemplate.validate(g,"com.example.myhook","com.target.app",null).contains("scope"),"作用域不一致");
  });
  test("插件名XML转义",()->{
   Map<String,String> f=PluginTemplate.generate("com.example.myhook","com.target.app","a<b>&\"c\"",null);
   ok(f.get("AndroidManifest.xml").contains("a&lt;b&gt;&amp;&quot;c&quot;"),"转义");
   ok(!f.get("AndroidManifest.xml").contains("label=\"a<b>"),"无裸注入");
  });
  // ---- HookDebug ----
  test("调试会话状态机与未命中不报生效",()->{
   HookDebug.Session s=HookDebug.create("s1","Foo.bump",10);
   ok(s.report().contains("未命中")&&s.report().contains("不得报生效"),"IDLE未命中");
   throws_ (()->s.record(1,"Foo.bump","a","r"),"IDLE不计数");
   s.arm();throws_ (()->s.arm(),"重复arm");
   ok(s.report().contains("命中=0"),"ARMED零命中仍不报生效");
   s.pause();throws_ (()->s.record(2,"Foo.bump","a","r"),"PAUSED不计数");
   ok(s.totalHits()==0,"暂停未计数");
   s.resume();s.record(3,"Foo.bump","x=1","2");
   ok(s.totalHits()==1&&s.report().contains("已命中")&&s.report().contains("须另行验证"),"命中不等于生效");
   s.stop();throws_ (()->s.arm(),"STOPPED不可复活");
   throws_ (()->s.record(4,"Foo.bump","a","r"),"STOPPED不计数");
  });
  test("命中环形缓冲溢出计数",()->{
   HookDebug.Session s=HookDebug.create("s2","T.m",3);s.arm();
   for(int i=1;i<=5;i++)s.record(i,"T.m","i="+i,"r");
   ok(s.totalHits()==5&&s.events().size()==3&&s.dropped()==2,"溢出 "+s.report());
   ok(s.events().get(0).seq==3&&s.events().get(2).seq==5,"保留最新");
  });
  test("断点条件与脱敏计数",()->{
   HookDebug.Session s=HookDebug.create("s3","T.m",10);s.arm();
   s.setBreakpoint(new HookDebug.Breakpoint("T.m","vip",2));
   HookDebug.Event e1=s.record(1,"T.m","user=vip token=sekrit123","ok");
   HookDebug.Event e2=s.record(2,"T.m","user=vip password=hunter2","ok");
   HookDebug.Event e3=s.record(3,"T.m","user=normal","ok");
   ok(!e1.breakpointHit&&e2.breakpointHit&&!e3.breakpointHit,"第2次起+参数条件");
   ok(s.breakpointHits()==1,"断点计数");
   ok(!e1.argsSummary.contains("sekrit123")&&e1.argsSummary.contains("token=***"),"token脱敏 "+e1.argsSummary);
   ok(!e2.argsSummary.contains("hunter2"),"password脱敏");
   ok(HookDebug.redact("mail a@b.com phone 13812345678 Bearer abc.def").indexOf("a@b.com")<0,"邮箱脱敏");
   ok(!HookDebug.redact("phone 13812345678").contains("13812345678"),"手机号脱敏");
   ok(HookDebug.redact(null).equals(""),"null脱敏");
  });
  test("调试会话参数校验",()->{
   throws_ (()->HookDebug.create("","T",10),"空id");
   throws_ (()->HookDebug.create("s"," ",10),"空目标");
   throws_ (()->HookDebug.create("s","T",0),"容量0");
   throws_ (()->new HookDebug.Breakpoint("a","b",-1),"fromHit负");
  });
  System.out.println("V640 "+pass+" PASS "+fail+" FAIL");if(fail>0)System.exit(1);
 }
}

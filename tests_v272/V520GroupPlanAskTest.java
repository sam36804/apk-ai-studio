package com.lvmancang.apkaistudio;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
import java.util.regex.*;
/** v5.2.0 阶段4探针：AI 工具分组/计划模式/ask_user 接线与规格同表。 */
public class V520GroupPlanAskTest{
 static int pass=0,fail=0;interface Body{void run()throws Exception;}
 static void test(String n,Body b){try{b.run();pass++;System.out.println("PASS [v520g] "+n);}catch(Throwable e){fail++;System.out.println("FAIL [v520g] "+n+" :: "+e);}}
 static void assertTrue(boolean c,String m){if(!c)throw new AssertionError(m);}
 static String src(String p)throws Exception{return new String(Files.readAllBytes(new File(p).toPath()),"UTF-8");}
 public static void main(String[] a){
  test("JS/Java工具规格同表含group与ask_user",()->{
   String core=src("app/web/core.js");
   Pattern pat=Pattern.compile(
     "\\[\"([a-z_]+)\", \"([a-z]+)\", ([01]), (\\d+), ([01]), ([01]), \"([a-z]+)\"\\]");
   Matcher m=pat.matcher(core);
   int n=0;Set<String> seen=new HashSet<String>();
   while(m.find()){
    n++;String name=m.group(1);seen.add(name);
    ToolSpecs.Spec sp=ToolSpecs.ALL.get(name);
    assertTrue(sp!=null,"Java缺工具 "+name);
    assertTrue(sp.category.equals(m.group(2)),name+" category");
    assertTrue(sp.readOnly==("1".equals(m.group(3))),name+" readOnly");
    assertTrue(sp.timeoutSec==Integer.parseInt(m.group(4)),name+" timeout");
    assertTrue(sp.confirm==("1".equals(m.group(5))),name+" confirm");
    assertTrue(sp.injectBlocked==("1".equals(m.group(6))),name+" injectBlocked");
    assertTrue(sp.group.equals(m.group(7)),name+" group js="+m.group(7)+" java="+sp.group);
   }
   assertTrue(n==ToolSpecs.ALL.size(),
     "规格数 js="+n+" java="+ToolSpecs.ALL.size());
   assertTrue(seen.contains("ask_user")&&seen.contains("jadx_decompile")
     &&seen.contains("dexkit_query"),"关键工具在表");
   ToolSpecs.Spec ask=ToolSpecs.ALL.get("ask_user");
   assertTrue(!ask.readOnly&&!ask.confirm&&!ask.injectBlocked
     &&"agent".equals(ask.group),"ask_user规格(串行/不确认/注入可用)");
  });
  test("分组派生完整且network只管MCP",()->{
   Set<String> groups=new HashSet<String>(Arrays.asList(ToolSpecs.GROUPS));
   assertTrue(groups.size()==10,"10组 "+groups);
   int sum=0;
   for(String g:ToolSpecs.GROUPS)sum+=ToolSpecs.toolsInGroup(g).size();
   assertTrue(sum==ToolSpecs.ALL.size(),"分组覆盖全部工具 sum="+sum);
   assertTrue(ToolSpecs.toolsInGroup("network").isEmpty(),"network无内置工具");
   assertTrue("network".equals(ToolSpecs.groupOf("mcp__0__x")),"MCP归network");
   assertTrue("decompile".equals(ToolSpecs.groupOf("jadx_decompile"))
     &&"decompile".equals(ToolSpecs.groupOf("dexkit_query")),"新分析工具在decompile组");
   assertTrue("terminal".equals(ToolSpecs.groupOf("run_command")),"run_command终端组");
   assertTrue("plugin".equals(ToolSpecs.groupOf("recorder_import")),"录制插件组");
   for(ToolSpecs.Spec sp:ToolSpecs.ALL.values())
     assertTrue(groups.contains(sp.group),sp.name+" group合法 "+sp.group);
  });
  test("前端接线:分组开关/计划模式/ask_user卡/版本",()->{
   String core=src("app/web/core.js"),chat=src("app/web/chat.js"),
     agent=src("app/web/agent.js"),tpl=src("app/web/index.tpl.html"),
     bs=src("build.sh");
   assertTrue(core.contains("APP_VERSION='9.0.11'"),"APP_VERSION");
   assertTrue(core.contains("CAPABILITY_VERSION='cap-48'"),"cap-15");
   assertTrue(bs.contains("VERSION_NAME:-9.0.11}")
     &&bs.contains("VERSION_CODE:-168}"),"build版本");
   assertTrue(core.contains("var TOOL_GROUPS=[")
     &&core.contains("apkstudio_tool_groups")
     &&core.contains("filterToolsForGroups")
     &&core.contains("toolGroupBlockReason"),"分组派生/存档/拦截");
   assertTrue(chat.contains("filterToolsForGroups(filterToolsForMode"),
     "agentToolsAll关组不下发");
   assertTrue(chat.contains("name:'ask_user'")
     &&chat.contains("function askUserTool")
     &&chat.contains("需要你拍板"),"ask_user schema+卡");
   assertTrue(chat.contains("function togglePlanMode")
     &&chat.contains("function renderPlanCard")
     &&tpl.contains("id=\"planChip\""),"计划模式开关+计划卡入口");
   assertTrue(tpl.contains("id=\"toolGroupList\"")
     &&chat.contains("function renderToolGroups"),"设置页分组");
   assertTrue(agent.contains("planMode:taskPlanMode")
     &&core.contains("function planGateBlockReason"),"计划门接线");
   assertTrue(core.contains("toolGroups:fnvHex")
     &&core.contains("planMode:fnvHex"),"提示词版本门含分组/计划");
  });
  System.out.println("V520GroupPlanAskTest: "+pass+" pass / "+fail+" fail");
  if(fail>0)System.exit(1);
 }
}

package com.lvmancang.apkaistudio;
import java.util.*;
/** v6.4.0 LSPosed 插件模板生成/校验纯逻辑（无 Android 依赖）。
 * 生成现代 libxposed API 102 形态文件集（java_init.list/module.prop/scope.list），
 * 包名/目标包/入口类严格校验，路径只由已校验包名派生并再查防穿越；
 * 模板生成≠插件生效，生效仍须真机命中证据（见 HookLifecycle/HookDebug）。 */
public final class PluginTemplate{
 private PluginTemplate(){}
 private static final String PKG_RE="[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)+";
 private static final Set<String> RESERVED=new HashSet<String>(Arrays.asList(
  "class","package","public","private","static","void","int","new","return","final",
  "abstract","interface","enum","extends","implements","this","super","null","true","false"));
 public static boolean isValidPackage(String pkg){
  if(pkg==null||pkg.length()>200||!pkg.matches(PKG_RE))return false;
  for(String seg:pkg.split("\\."))if(RESERVED.contains(seg))return false;
  return true;
 }
 public static boolean isValidClassName(String name){
  return name!=null&&name.matches("[A-Z][A-Za-z0-9_]{0,63}")&&!RESERVED.contains(name.toLowerCase(Locale.ROOT));
 }
 /** 相对路径防穿越：禁绝对路径/盘符/../空段/反斜杠/控制字符。 */
 public static boolean isSafeRelativePath(String path){
  if(path==null||path.isEmpty()||path.length()>512)return false;
  if(path.startsWith("/")||path.startsWith("\\")||path.contains("\\"))return false;
  if(path.matches("^[A-Za-z]:.*"))return false;
  for(int i=0;i<path.length();i++)if(path.charAt(i)<0x20)return false;
  for(String seg:path.split("/",-1))
   if(seg.isEmpty()||seg.equals(".")||seg.equals(".."))return false;
  return true;
 }
 private static String escXml(String s){
  return s.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;")
          .replace("\"","&quot;").replace("'","&apos;");
 }
 /** 生成文件集（相对路径->内容，有序）。参数非法抛 IllegalArgumentException。 */
 public static Map<String,String> generate(String pluginPkg,String targetPkg,String pluginName,String entryClass){
  if(!isValidPackage(pluginPkg))throw new IllegalArgumentException("插件包名非法（须小写点分至少两段）："+pluginPkg);
  if(!isValidPackage(targetPkg))throw new IllegalArgumentException("目标包名非法（须小写点分至少两段）："+targetPkg);
  if(pluginPkg.equals(targetPkg))throw new IllegalArgumentException("插件包名不得与目标包名相同");
  if(pluginName==null||pluginName.trim().isEmpty()||pluginName.trim().length()>60)
   throw new IllegalArgumentException("插件名须为 1..60 字");
  for(int i=0;i<pluginName.length();i++)
   if(pluginName.charAt(i)<0x20)throw new IllegalArgumentException("插件名含控制字符");
  String entry=(entryClass==null||entryClass.trim().isEmpty())?"MainHook":entryClass.trim();
  if(!isValidClassName(entry))throw new IllegalArgumentException("入口类名非法（须大写开头简单类名）："+entryClass);
  String name=pluginName.trim();
  String entryFqcn=pluginPkg+"."+entry;
  Map<String,String> files=new LinkedHashMap<String,String>();
  files.put("AndroidManifest.xml",
   "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
   +"<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\" package=\""+pluginPkg+"\">\n"
   +"    <application android:label=\""+escXml(name)+"\" android:allowBackup=\"false\">\n"
   +"        <meta-data android:name=\"xposedmodule\" android:value=\"true\"/>\n"
   +"        <meta-data android:name=\"xposeddescription\" android:value=\""+escXml(name)+"\"/>\n"
   +"        <meta-data android:name=\"xposedminversion\" android:value=\"102\"/>\n"
   +"    </application>\n</manifest>\n");
  files.put("META-INF/xposed/java_init.list",entryFqcn+"\n");
  files.put("META-INF/xposed/module.prop",
   "minApiVersion=102\ntargetApiVersion=102\nstaticScope=true\n");
  files.put("META-INF/xposed/scope.list",targetPkg+"\n");
  files.put("src/"+pluginPkg.replace('.','/')+"/"+entry+".java",
   "package "+pluginPkg+";\n"
   +"import android.util.Log;\n"
   +"import io.github.libxposed.api.XposedModule;\n"
   +"import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam;\n"
   +"/** "+name.replace("*/","* /")+" 入口（模板生成，未验证生效）。\n"
   +" * 目标包："+targetPkg+"。onPackageReady 只代表模块加载，\n"
   +" * Hook 是否命中/行为是否生效须真机命中计数证据，不得凭加载报生效。 */\n"
   +"public class "+entry+" extends XposedModule{\n"
   +" private static final String TAG=\""+entry+"\";\n"
   +" private static final String TARGET=\""+targetPkg+"\";\n"
   +" @Override public void onPackageReady(PackageReadyParam param){\n"
   +"  if(!TARGET.equals(param.getPackageName()))return;\n"
   +"  Log.i(TAG,\"loaded in \"+param.getPackageName()+\" (loaded != hook hit)\");\n"
   +"  // TODO: 在此注册 Hook；命中时计数并落日志，作为生效证据。\n"
   +" }\n}\n");
  files.put("README.md",
   "# "+name+"\n\nLSPosed 插件模板（v6.4.0 生成，未编译/未真机验证）。\n"
   +"- 插件包名："+pluginPkg+"\n- 目标包名："+targetPkg+"\n- 入口类："+entryFqcn+"\n"
   +"- 作用域在 META-INF/xposed/scope.list，改目标包须同步改入口 TARGET。\n"
   +"- 模板生成不等于插件生效：须安装、勾选作用域、重启目标应用并拿到命中证据。\n");
  for(String path:files.keySet())
   if(!isSafeRelativePath(path))throw new IllegalStateException("生成路径不安全："+path);
  String err=validate(files,pluginPkg,targetPkg,entry);
  if(err!=null)throw new IllegalStateException("生成模板自校验失败："+err);
  return Collections.unmodifiableMap(files);
 }
 /** 配置校验：返回 null=通过，否则错误说明。查必备文件/路径/包名/作用域/入口一致。 */
 public static String validate(Map<String,String> files,String pluginPkg,String targetPkg,String entryClass){
  if(files==null||files.isEmpty())return "文件集为空";
  if(!isValidPackage(pluginPkg))return "插件包名非法："+pluginPkg;
  if(!isValidPackage(targetPkg))return "目标包名非法："+targetPkg;
  String entry=(entryClass==null||entryClass.trim().isEmpty())?"MainHook":entryClass.trim();
  if(!isValidClassName(entry))return "入口类名非法："+entryClass;
  for(Map.Entry<String,String> e:files.entrySet()){
   if(!isSafeRelativePath(e.getKey()))return "路径不安全（防穿越）："+e.getKey();
   if(e.getValue()==null)return "文件内容为空引用："+e.getKey();
  }
  String[] required={"AndroidManifest.xml","META-INF/xposed/java_init.list",
   "META-INF/xposed/module.prop","META-INF/xposed/scope.list",
   "src/"+pluginPkg.replace('.','/')+"/"+entry+".java"};
  for(String r:required)if(!files.containsKey(r))return "缺必备文件："+r;
  String manifest=files.get("AndroidManifest.xml").replaceAll("(?s)<!--.*?-->","");
  if(!java.util.regex.Pattern.compile("<manifest\\b[^>]*\\bpackage=\""+java.util.regex.Pattern.quote(pluginPkg)+"\"").matcher(manifest).find())return "Manifest package 与插件包名不一致";
  if(!(java.util.regex.Pattern.compile("<meta-data\\b[^>]*android:name=\"xposedmodule\"[^>]*android:value=\"true\"").matcher(manifest).find()||java.util.regex.Pattern.compile("<meta-data\\b[^>]*android:value=\"true\"[^>]*android:name=\"xposedmodule\"").matcher(manifest).find()))return "Manifest 缺 xposedmodule=true meta-data";
  String init=files.get("META-INF/xposed/java_init.list").trim();
  if(!init.equals(pluginPkg+"."+entry))return "java_init.list 入口不一致："+init;
  String scope=files.get("META-INF/xposed/scope.list");
  boolean scopeOk=false;
  for(String line:scope.split("\n"))if(line.trim().equals(targetPkg))scopeOk=true;
  if(!scopeOk)return "scope.list 未含目标包 "+targetPkg+"，勾选作用域也不会注入目标";
  String prop=files.get("META-INF/xposed/module.prop");
  boolean propOk=false;for(String line:prop.split("\\n"))if(line.trim().equals("targetApiVersion=102"))propOk=true;
  if(!propOk)return "module.prop 缺 targetApiVersion=102";
  String src=files.get(required[4]).replaceAll("(?s)/\\*.*?\\*/","").replaceAll("(?m)^\\s*//.*$","");
  if(!src.contains("package "+pluginPkg+";"))return "入口源码 package 不一致";
  if(!java.util.regex.Pattern.compile("(?m)^public\\s+(?:final\\s+)?class\\s+"+java.util.regex.Pattern.quote(entry)+"\\b").matcher(src).find())return "入口源码类名不一致";
  if(!java.util.regex.Pattern.compile("TARGET\\s*=\\s*\""+java.util.regex.Pattern.quote(targetPkg)+"\"").matcher(src).find())return "入口源码 TARGET 与目标包不一致";
  return null;
 }
}

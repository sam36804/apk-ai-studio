package com.lvmancang.apkaistudio;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;

/** v9.0.18 Java 自主编译闭环纯逻辑真跑（BuildLoop 无 Android 依赖）。 */
public class V9018BuildLoopTest {
    static int pass;
    static void ok(boolean c, String m) {
        if (!c) throw new AssertionError(m);
        pass++; System.out.println("PASS [v9018] " + m);
    }
    static String src(String p)throws Exception{
  String s=new String(Files.readAllBytes(Paths.get(p)),"UTF-8");
  if(p.endsWith("MainActivity.java")){String[] ps={"ActivityProcessBase","BridgeCore","BridgeMcpHttp","BridgeDevice","BridgeWorkspaceOpen","BridgeWorkspaceFiles","BridgePack","BridgeSearchFiles","BridgePlugin","BridgeCapture","BridgeBundle","BridgeShellSandbox","BridgeManifestDexEdit","BridgeInstall","BridgeSnapshot","BridgeDexTools","BridgeAnalysis","BridgeMiscUpdate","Bridge"};
   for(String n:ps){java.io.File f=new java.io.File(p.replace("MainActivity.java",n+".java"));
    if(f.isFile()){String t=new String(Files.readAllBytes(f.toPath()),"UTF-8");
     int cut=t.indexOf("// ---- 各职责层方法抽象声明"); if(cut>=0)t=t.substring(0,cut);
     s+="\n"+t;}}}
  return s;}
    public static void main(String[] a) throws Exception {
        ok("10.0.0".equals(BuildLoop.VERSION), "版本 9.1.0");
        BuildLoop.Command c = BuildLoop.buildCommand(true, ":app:assembleDebug",
                Arrays.asList(":app", ":lib"), false);
        ok(c.ok && c.argv.equals(Arrays.asList("./gradlew", ":app:assembleDebug",
                "--console=plain")), "白名单任务参数数组");
        ok(!BuildLoop.buildCommand(true, "assembleDebug; rm -rf /", null, false).ok,
                "Shell 拼接拒绝");
        ok("UNKNOWN_MODULE".equals(BuildLoop.buildCommand(true, ":nope:assembleDebug",
                Arrays.asList(":app"), false).error), "未知模块拒绝");
        ok(BuildLoop.buildCommand(true, "bundleRelease", null, false).needHuman,
                "发布签名任务人工确认");
        ok("NO_WRAPPER".equals(BuildLoop.buildCommand(false, "assembleDebug",
                null, false).error), "无 Wrapper 不拼系统 gradle");
        ok(!BuildLoop.buildCommand(true, "publishToMaven", null, false).ok,
                "白名单外任务拒绝");
        BuildLoop.Diagnosis d = BuildLoop.parseLog(
                "Execution failed for task ':app:compileDebugJavaWithJavac'.\n"
                        + "/ws/Main.java:42: error: cannot find symbol\nBUILD FAILED", 1);
        ok("FAIL".equals(d.verdict) && ":app:compileDebugJavaWithJavac".equals(d.failedTask),
                "失败任务提取");
        ok(d.errors.stream().anyMatch(e -> "42".equals(e[1]) && e[0].endsWith("Main.java")),
                "错误文件行号提取");
        ok("PASS".equals(BuildLoop.parseLog("BUILD SUCCESSFUL", 0).verdict), "成功判定");
        BuildLoop.Diagnosis u = BuildLoop.parseLog("something weird", null);
        ok("UNVERIFIED".equals(u.verdict) && u.exitCode == null && u.errors.isEmpty()
                && u.rawRetained, "解析不出保留原文不猜，退出码不合成");
        ok("FAIL".equals(BuildLoop.parseLog("BUILD SUCCESSFUL", 1).verdict),
                "成功字样盖不过非零退出码");
        ok(BuildLoop.sensitivePath("keystore.properties")
                && BuildLoop.sensitivePath("app/release.jks")
                && !BuildLoop.sensitivePath("app/Main.java"), "敏感路径判定");
        ok(BuildLoop.repairDecision(0, 5, 0, Collections.singletonList("A.java"), 20, d)
                .startsWith("repair"), "有诊断证据可修复");
        ok(BuildLoop.repairDecision(0, 5, 0,
                Collections.singletonList("keystore.properties"), 20, d)
                .startsWith("stop_human"), "敏感文件停下人工");
        ok(BuildLoop.repairDecision(5, 5, 0, Collections.singletonList("A.java"), 20, d)
                .startsWith("stop_human"), "轮数用尽停下");
        ok(BuildLoop.repairDecision(0, 5, 2, Collections.singletonList("A.java"), 20, d)
                .startsWith("stop_human"), "连续无进展停下");
        ok(BuildLoop.profile(new File(".")).startsWith("OK\twrapper="), "项目画像实查");
        ok(BridgeDispatch.isKnown("buildLoopProfile"), "桥 buildLoopProfile 已登记");
        String main = src("app/src/com/lvmancang/apkaistudio/MainActivity.java");
        ok(main.contains("BuildLoop.profile"), "桥分发接 BuildLoop.profile");
        String js = src("app/web/v9018.js");
        ok(js.contains("V9018_VERSION='10.0.0'") && js.contains("v9018BuildReport"),
                "JS 闭环模块在源码");
        System.out.println("V9018_PASS " + pass);
    }
}

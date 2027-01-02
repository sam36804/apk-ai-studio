package com.lvmancang.apkaistudio;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 9.1.0 集成版自主编译闭环（带 Eva 三处补修） Java 侧纯逻辑（与 app/web/v9018.js 同口径）：
 * 构建命令只从受支持 Wrapper + 任务白名单生成参数数组，拒绝任意 Shell；
 * 日志诊断提取任务/文件/行号/类别，解析不出保留原文不猜；
 * 签名/凭据类路径自动修复停下人工确认。
 */
final class BuildLoop {
    static final String VERSION = "10.0.0";
    private static final Set<String> TASKS = new HashSet<>(Arrays.asList(
            "assembleDebug", "assembleRelease", "bundleDebug",
            "testDebugUnitTest", "testReleaseUnitTest", "lintDebug",
            "lintRelease", "connectedDebugAndroidTest", "check", "clean"));
    private static final Set<String> HUMAN_TASKS = new HashSet<>(Arrays.asList(
            "bundleRelease", "publishRelease", "signRelease"));
    private static final Pattern SENSITIVE = Pattern.compile(
            "(^|/)(keystore\\.properties|signing\\.properties|local\\.properties"
                    + "|credentials?[^/]*|secrets?[^/]*)$|\\.(jks|keystore|p12|pem|key)$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern ERR_LINE = Pattern.compile(
            "^(.+?\\.(?:java|kt|xml|gradle|kts|properties)):(\\d+)(?::(\\d+))?:\\s*(?:error|错误)?:?\\s*(.*)$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern FAILED_TASK = Pattern.compile(
            "Execution failed for task '([^']+)'");

    private BuildLoop() {}

    static final class Command {
        boolean ok;
        boolean needHuman;
        String error = "";
        String reason = "";
        List<String> argv = new ArrayList<>();
    }

    static final class Diagnosis {
        Integer exitCode;
        String verdict = "UNVERIFIED";
        String failedTask = "";
        boolean parsed;
        boolean rawRetained = true;
        final List<String[]> errors = new ArrayList<>(); // file,line,category,message
    }

    /** 项目画像（文件系统实查）：Wrapper/Manifest/Gradle 文件存在性，不猜包名。 */
    static String profile(File root) {
        if (root == null || !root.isDirectory()) return "ERROR\t工作区不存在";
        boolean wrapper = new File(root, "gradlew").isFile();
        boolean settings = new File(root, "settings.gradle").isFile()
                || new File(root, "settings.gradle.kts").isFile();
        boolean manifest = new File(root, "app/src/main/AndroidManifest.xml").isFile()
                || new File(root, "AndroidManifest.xml").isFile();
        return "OK\twrapper=" + wrapper + "\tsettings=" + settings
                + "\tmanifest=" + manifest + "\tversion=" + VERSION;
    }

    static Command buildCommand(boolean hasWrapper, String task,
                                List<String> modules, boolean offline) {
        Command c = new Command();
        task = task == null ? "" : task.trim();
        if (!hasWrapper) {
            c.error = "NO_WRAPPER";
            c.reason = "项目无 Gradle Wrapper，不拼接系统 gradle/任意 Shell";
            return c;
        }
        if (task.matches(".*[\\s;&|`$<>()\\\\].*") || task.contains("..")) {
            c.error = "UNTRUSTED_TASK";
            c.reason = "任务名含 Shell 元字符，拒绝拼接";
            return c;
        }
        String bare = task.replaceFirst("^:[A-Za-z0-9_-]+:", "");
        String module = task.length() > bare.length()
                ? task.substring(0, task.length() - bare.length() - 1) : "";
        if (!module.isEmpty() && modules != null && !modules.isEmpty()
                && !modules.contains(module)) {
            c.error = "UNKNOWN_MODULE";
            c.reason = "模块 " + module + " 不在 settings.gradle include 清单";
            return c;
        }
        if (HUMAN_TASKS.contains(bare) || Integration.humanTask(bare)) {
            c.needHuman = true;
            c.error = "SIGNING_HUMAN";
            c.reason = "发布/签名任务 " + bare + " 须人工确认，不自动执行";
            return c;
        }
        if (!TASKS.contains(bare)
                && !bare.matches("^(assemble|bundle|test|lint)[A-Z][A-Za-z0-9]*$")) {
            c.error = "TASK_NOT_ALLOWED";
            c.reason = "任务 " + bare + " 不在受支持白名单";
            return c;
        }
        c.ok = true;
        c.argv.add("./gradlew");
        c.argv.add(task);
        c.argv.add("--console=plain");
        if (offline) c.argv.add("--offline");
        return c;
    }

    static boolean sensitivePath(String path) {
        return path != null && SENSITIVE.matcher(path.replace('\\', '/')).find();
    }

    static String category(String line) {
        String l = line == null ? "" : line;
        if (l.matches("(?i).*signing|keystore|apksigner.*") || l.contains("签名")) return "signing";
        if (l.matches("(?i).*AAPT|resource|linking.*") || l.contains("资源")) return "resource";
        if (l.matches("(?i).*AndroidManifest|manifest.*")) return "manifest";
        if (l.matches("(?i).*dex|D8|R8|multidex.*")) return "dex";
        if (l.matches("(?i).*test|junit|assertion.*")) return "test";
        if (l.matches("(?i).*Could not (resolve|find)|dependency|repository.*")
                || l.contains("依赖")) return "dependency";
        if (l.matches("(?i).*error:|compilation failed.*") || l.contains("错误")
                || l.contains("编译")) return "compile";
        return "unknown";
    }

    static Diagnosis parseLog(String log, Integer exitCode) {
        Diagnosis d = new Diagnosis();
        d.exitCode = exitCode;
        String raw = log == null ? "" : log;
        Matcher ft = FAILED_TASK.matcher(raw);
        if (ft.find()) d.failedTask = ft.group(1);
        boolean success = raw.contains("BUILD SUCCESSFUL");
        for (String line : raw.split("\n")) {
            if (d.errors.size() >= 50) break;
            Matcher m = ERR_LINE.matcher(line.trim());
            if (m.matches()) {
                d.errors.add(new String[]{m.group(1).replace('\\', '/'), m.group(2),
                        category(line), m.group(4) == null ? "" : m.group(4)});
            } else if (line.matches("(?i).*BUILD FAILED|FAILURE:|error:.*")
                    || line.contains("错误:")) {
                d.errors.add(new String[]{"", "0", category(line), line.trim()});
            }
        }
        d.parsed = !d.errors.isEmpty() || !d.failedTask.isEmpty() || success;
        if (exitCode == null) d.verdict = "UNVERIFIED";
        else if (exitCode == 0) d.verdict = (success || d.errors.isEmpty()) ? "PASS" : "UNVERIFIED";
        else d.verdict = "FAIL";
        return d;
    }

    /** 修复停止判定：敏感路径/签名诊断/轮数/范围/无进展 -> stop_human。 */
    static String repairDecision(int roundsUsed, int maxRounds, int noProgress,
                                 List<String> targets, int maxFiles,
                                 Diagnosis diag) {
        if (targets != null) {
            for (String t : targets) {
                if (sensitivePath(t)) return "stop_human\t涉及签名/凭据文件 " + t;
            }
            if (targets.size() > maxFiles) {
                return "stop_human\t改动范围 " + targets.size() + " 超过上限 " + maxFiles;
            }
        }
        if (diag != null) {
            for (String[] e : diag.errors) {
                if ("signing".equals(e[2])) return "stop_human\t签名类错误须人工处理";
            }
        }
        if (roundsUsed >= maxRounds) return "stop_human\t已用完 " + maxRounds + " 轮自动修复";
        if (noProgress >= 2) return "stop_human\t连续 " + noProgress + " 轮错误无变化";
        if (diag == null || diag.errors.isEmpty()) {
            return "stop_human\t无结构化诊断证据，不凭猜测改代码";
        }
        return "repair\t改前事务快照，改后差异审查+复测";
    }
}

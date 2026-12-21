package com.lvmancang.apkaistudio;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 注入模式 Java 桥层拦截（纯逻辑，无 Android 依赖，桌面可测）。
 *
 * 前端已按任务 workMode 过滤工具表并在执行前拦截；这里是第二道：
 * 前端 bridgeCall 把任务级 workMode + 工作区路径经 callAsyncMode 传给
 * Java，dispatch 在执行任何桥方法前先过本判定。改包/写文件类桥方法
 * 直接拒绝；runShell/runShellTimeout 逐命令判定，只放行只读命令。
 *
 * 边界明示：shell 判定是启发式（与前端 injectShellBlockReason 一致
 * 或更严），不是沙箱。变量拼接命令名、编码后解码执行等复杂构造仍
 * 可能绕过；手动 UI 操作（打包按钮/终端页）不带 inject 模式，不受
 * 本拦截限制。快照 begin/end/list/changes 放行（系统保护动作，注入
 * 任务也要建快照才能启动；回滚/清理快照是写操作，拦截）。
 */
public final class InjectGuard {
    private InjectGuard() {}

    public static final String MODE_INJECT = "inject";
    public static final String MODE_PACK = "pack";

    /** 注入模式禁止的改包/写文件类桥方法（dispatch 方法名）。 */
    private static final Set<String> BLOCKED_METHODS = new HashSet<String>(
            Arrays.asList(
                    "writeFile", "replaceText", "fileOp",
                    "packApk", "packApkEx", "packVersion", "installApk",
                    "manifestEdit", "dexReplace", "dexReplaceForce",
                    "arscReplace", "replaceIcon", "mergeSplits",
                    "screenshot", "testScript", "aiMemoryRebuild",
                    "snapshotRollback", "snapshotClean",
                    "snapshotCleanLimits",
                    "openWorkspace", "openWorkspaceSplits",
                    "reopenWorkspace", "reopenMerge",
                    "downloadUpdate", "installUpdate"));

    public static boolean isInject(String workMode) {
        return MODE_INJECT.equals(workMode);
    }

    /**
     * 桥方法判定：返回 "" 放行，否则为明示拦截原因（不含 ERROR 前缀，
     * 由 dispatch 统一加）。args 为桥参数字符串化列表（appAction 看
     * args[0] 动作，runShell* 看 args[0] 命令）。
     */
    public static String bridgeBlockReason(String workMode, String method,
                                           String[] args, String ws) {
        if (!isInject(workMode)) return "";
        String m = method == null ? "" : method;
        if (BLOCKED_METHODS.contains(m))
            return "当前任务是插件注入模式（不改包），Java 桥层已拦截改包/写文件方法 "
                    + m + "。注入请用 lsposed_plugin_save 生成插件配置；"
                    + "要改包请切回改包模式后发新任务";
        if ("appAction".equals(m)) {
            String action = args != null && args.length > 0 && args[0] != null
                    ? args[0] : "";
            if (!"forceStop".equals(action) && !"launch".equals(action))
                return "当前任务是插件注入模式（不改包），Java 桥层已拦截 "
                        + "appAction " + action
                        + "（注入模式只放行 forceStop/launch 重启目标）";
            return "";
        }
        if ("runShell".equals(m) || "runShellTimeout".equals(m)) {
            String cmd = args != null && args.length > 0 ? args[0] : "";
            String r = shellBlockReason(cmd, ws);
            if (!r.isEmpty())
                return "当前任务是插件注入模式（不改包），Java 桥层已拦截 "
                        + "run_command：" + r
                        + "。只读命令（cat/grep/logcat/am force-stop 等）"
                        + "可继续；要改包请切回改包模式后发新任务";
            return "";
        }
        return "";
    }

    private static final Pattern INNER_C = Pattern.compile(
            "\\b(?:su|sh|bash|ash)\\b[^\\n;|&]*?\\s-c\\s+(?:'([^']*)'|\"([^\"]*)\")");
    private static final Pattern REDIR = Pattern.compile(
            "(?:^|[\\s;|&])\\d*>>?\\s*([^\\s;|&]+)");
    private static final Pattern ENV_ASSIGN =
            Pattern.compile("^[A-Za-z_][A-Za-z0-9_]*=");
    private static final Pattern APK_LIKE = Pattern.compile(
            "\\.(apk|dex|arsc)\\b|AndroidManifest\\.xml");
    private static final Set<String> PREFIXES = new HashSet<String>(
            Arrays.asList("sudo", "busybox", "toybox", "command", "exec",
                    "nohup", "xargs", "setsid", "nice", "stdbuf", "timeout"));
    private static final Set<String> READONLY_WS = new HashSet<String>(
            Arrays.asList("cat", "grep", "ls", "head", "tail", "wc",
                    "md5sum", "sha256sum", "file", "stat", "find", "du",
                    "strings", "xxd", "od", "hexdump", "logcat", "dumpsys",
                    "getprop", "ps", "pidof", "am", "echo", "printf",
                    "true", "false", "test", "[", "pm", "cmd", "aapt",
                    "aapt2", "unzip", "tar", "base64", "sort", "uniq",
                    "cut", "tr", "awk", "sed", "jq", "date", "id", "pwd",
                    "which", "readlink", "realpath", "basename", "dirname"));

    private static String stripQuotes(String s) {
        return s == null ? "" : s.replaceAll("^['\"]|['\"]$", "");
    }

    private static boolean tmpOnly(String tok) {
        String t = stripQuotes(tok == null ? "" : tok);
        if (t.contains("..")) return false;
        return t.startsWith("/tmp/") || t.startsWith("/data/local/tmp/")
                || "/tmp".equals(t) || "/data/local/tmp".equals(t);
    }

    private static String noQuotes(String s) {
        return s.replaceAll("'[^']*'", "''")
                .replaceAll("\"[^\"]*\"", "\"\"");
    }

    /**
     * run_command 注入模式判定（启发式，非沙箱）：返回 "" 放行，
     * 否则为明示原因。与前端 injectShellBlockReason 对齐并更严：
     * 命令替换递归、find -delete/-exec、管道喂解释器、解释器跑脚本
     * 文件、变量命令名、content 写、pm suspend/hide 等一并拦截。
     */
    public static String shellBlockReason(String cmd, String ws) {
        String s = cmd == null ? "" : cmd;
        if (s.trim().isEmpty()) return "命令为空";
        String workspace = ws == null ? "" : ws;
        // su/sh/bash -c '...' 内层递归，防套壳绕过
        Matcher inner = INNER_C.matcher(s);
        if (inner.find()) {
            String body = inner.group(1) != null ? inner.group(1)
                    : inner.group(2);
            String r = shellBlockReason(body == null ? "" : body, workspace);
            if (!r.isEmpty()) return r;
        }
        // 命令替换 $(...) / 反引号内层递归（粗提取到配对右括号前）
        int sub = s.indexOf("$(");
        if (sub >= 0) {
            int end = s.indexOf(')', sub + 2);
            String body = end > sub ? s.substring(sub + 2, end)
                    : s.substring(sub + 2);
            String r = shellBlockReason(body, workspace);
            if (!r.isEmpty()) return "命令替换内含被拦截命令：" + r;
        }
        int bt = s.indexOf('`');
        if (bt >= 0) {
            int bt2 = s.indexOf('`', bt + 1);
            if (bt2 > bt) {
                String r = shellBlockReason(
                        s.substring(bt + 1, bt2), workspace);
                if (!r.isEmpty()) return "反引号内含被拦截命令：" + r;
            }
        }
        // 解释器内联脚本整串先查：引号内分号会切段，逐段判定会漏
        // （python3 -c 'import os; os.system(...)' 前端逐段判定即漏此例）
        if (Pattern.compile("\\b(python3?|node|perl|ruby|php)\\b[^\\n]*"
                + "\\s-[ce]\\b").matcher(s).find()
                && Pattern.compile("\\b(open|write|unlink|remove|rename|"
                        + "mkdir|rmdir|system|popen|exec|spawn|writeFile|"
                        + "createWriteStream|subprocess|shutil|pathlib)\\b"
                        + "|os\\.").matcher(s).find())
            return "解释器内联脚本含写文件/执行系统命令操作";
        // 重定向写文件（引号内文本去掉再查；>/dev/null、2>&1 放行）
        String nq = noQuotes(s);
        Matcher redir = REDIR.matcher(nq);
        if (redir.find()) {
            String dst = redir.group(1);
            if (!"/dev/null".equals(dst) && !dst.matches("&\\d+"))
                return "shell 重定向写文件（" + dst + "）";
        }
        if (nq.contains("> (") || nq.contains(">("))
            return "shell 进程替换写出";
        String[] segments = s.split("\\n|;|&&|\\|\\||\\||&(?![0-9])");
        for (String rawSeg : segments) {
            String seg = rawSeg.trim();
            if (seg.isEmpty()) continue;
            String r = segmentBlockReason(seg, workspace);
            if (!r.isEmpty()) return r;
        }
        return "";
    }

    private static String segmentBlockReason(String seg, String workspace) {
        String[] tokens = seg.split("\\s+");
        int j = 0;
        while (j < tokens.length) {
            String t = tokens[j];
            if (ENV_ASSIGN.matcher(t).find()) { j++; continue; }
            if (!PREFIXES.contains(t)) break;
            j++;
            // 前缀自身参数一并跳过：timeout 5 / nice -n 5 / sudo -u root /
            // xargs -0 -I{} / stdbuf -oL。带参选项跳过其参数值，
            // 否则 sudo -u root rm 会把 root 当命令名漏检。
            while (j < tokens.length) {
                String o = tokens[j];
                if (o.matches("-?\\d+[smhd]?")) { j++; continue; }
                if (o.matches("-[a-zA-Z][a-zA-Z0-9]*")) {
                    j++;
                    if (Arrays.asList("-u", "-g", "-n", "-I", "-P", "-L",
                            "-s", "-k").contains(o)
                            && j < tokens.length) j++;
                    continue;
                }
                break;
            }
        }
        if (j >= tokens.length) return "";
        String base = stripQuotes(tokens[j].replaceAll("^.*/", ""));
        StringBuilder restSb = new StringBuilder();
        for (int i = j + 1; i < tokens.length; i++) {
            if (restSb.length() > 0) restSb.append(' ');
            restSb.append(tokens[i]);
        }
        String rest = restSb.toString();
        String segNoQuote = noQuotes(seg);
        boolean touchesWs = !workspace.isEmpty() && seg.contains(workspace);
        boolean apkLike = APK_LIKE.matcher(seg).find();
        String lastTok = tokens[tokens.length - 1];
        String shown = seg.length() > 80 ? seg.substring(0, 80) : seg;

        if (base.contains("$"))
            return "变量拼接的命令名（" + shown + "），注入模式不放行";
        if (("pm".equals(base)
                || ("cmd".equals(base) && rest.startsWith("package")))
                && Pattern.compile("\\b(install|uninstall|clear|enable|"
                        + "disable|grant|revoke|set-install|suspend|"
                        + "unsuspend|hide|unhide|set-permission-flags|"
                        + "create-user|remove-user)\\b").matcher(rest).find())
            return "pm/cmd package 安装或改包状态命令（" + shown + "）";
        if ("cmd".equals(base) && Pattern.compile(
                "^appops\\s+set\\b|^deviceidle\\s+whitelist\\s+\\+")
                .matcher(rest).find())
            return "cmd 改应用权限/白名单状态（" + shown + "）";
        if ("content".equals(base) && Pattern.compile(
                "^(insert|update|delete)\\b").matcher(rest).find())
            return "content 写数据命令（" + shown + "）";
        if ("am".equals(base) && Pattern.compile("^instrument\\b")
                .matcher(rest).find())
            return "am instrument 执行测试包（" + shown + "）";
        if (Arrays.asList("rm", "mv", "cp", "rsync", "install", "ln",
                "shred").contains(base)) {
            // 无显式目标（xargs/管道喂入，删改对象不可见）不放行；
            // 输入重定向 < file 不是目标，不能拿它当临时路径放行
            boolean hasTarget = false;
            for (int i = j + 1; i < tokens.length; i++) {
                String t = tokens[i];
                if (t.startsWith("-") || "<".equals(t)) {
                    if ("<".equals(t)) i++;
                    continue;
                }
                hasTarget = true;
            }
            if (!hasTarget)
                return base + " 无显式目标（目标来自管道/xargs，注入模式不放行）";
            if (("cp".equals(base) || "rsync".equals(base))
                    && tmpOnly(lastTok)) return "";
            if (touchesWs || apkLike)
                return base + " 触及工作区/APK 文件（" + shown + "）";
            if (!tmpOnly(lastTok))
                return base + " 写非临时路径（注入模式只允许写 /tmp 或 "
                        + "/data/local/tmp）";
            return "";
        }
        if (Arrays.asList("mkdir", "touch", "rmdir", "chmod", "chown",
                "chattr").contains(base)) {
            if (touchesWs || apkLike || !tmpOnly(lastTok))
                return base + " 修改文件/权限（注入模式只允许临时目录）";
            return "";
        }
        if ("find".equals(base) && Pattern.compile(
                "\\s-(delete|exec|execdir|ok|okdir)\\b").matcher(seg).find())
            return "find -delete/-exec 写文件或执行命令（" + shown + "）";
        if (Arrays.asList("sed", "perl", "ruby").contains(base)
                && Pattern.compile("(^|\\s)-[a-zA-Z]*i").matcher(rest).find())
            return base + " -i 原地改文件";
        if ("dd".equals(base) && Pattern.compile("\\bof=").matcher(rest).find())
            return "dd 写文件（of=）";
        if ("tee".equals(base) && !rest.isEmpty()
                && !rest.contains("/dev/null"))
            return "tee 写文件";
        if ("truncate".equals(base)) return "truncate 改文件大小";
        if ("unzip".equals(base)
                && !Pattern.compile("(^|\\s)-[a-zA-Z]*[lp]").matcher(rest).find())
            return "unzip 解包写文件（只读请用 unzip -l/-p）";
        if ("tar".equals(base)) {
            // 只看第一个参数的模式字母（文件名含 t/x 不能误判）
            String mode = tokens.length > j + 1
                    ? tokens[j + 1].replace("-", "") : "";
            if ((mode.contains("x") || mode.contains("c"))
                    && !mode.contains("t"))
                return "tar 解包/打包写文件（只读请用 tar tf）";
        }
        if (Arrays.asList("7z", "7za").contains(base)
                && Pattern.compile("(^|\\s)[axu]\\b").matcher(rest).find())
            return base + " 解包/打包写文件";
        if (Arrays.asList("zip", "jar", "apksigner", "zipalign",
                "apktool", "baksmali", "smali", "d8", "dx").contains(base)) {
            if ("jar".equals(base) && Pattern.compile("(^|\\s)-?[a-zA-Z]*t")
                    .matcher(rest).find()) return "";
            return base + " 打包/改包工具";
        }
        if (("aapt".equals(base) || "aapt2".equals(base))
                && !Pattern.compile("(^|\\s)(dump|list|version)\\b")
                        .matcher(rest).find())
            return base + " 非只读子命令（只允许 dump/list）";
        if ("curl".equals(base) && Pattern.compile(
                "(^|\\s)(-o|-O|--output|--remote-name)\\b")
                .matcher(rest).find())
            return "curl 下载写文件";
        if ("wget".equals(base)
                && !Pattern.compile("(-O\\s*-|--output-document[= ]-)")
                        .matcher(rest).find())
            return "wget 下载写文件";
        if (Arrays.asList("openssl", "gpg").contains(base)
                && Pattern.compile("(^|\\s)(-out|-o|--output)\\b")
                        .matcher(rest).find())
            return base + " 写文件输出";
        if (Arrays.asList("python", "python3", "node", "perl", "ruby",
                "php").contains(base)) {
            if (Pattern.compile("(^|\\s)-[ce]\\b").matcher(seg).find()
                    && Pattern.compile("\\b(open|write|unlink|remove|"
                            + "rename|mkdir|rmdir|system|popen|exec|spawn|"
                            + "writeFile|createWriteStream|subprocess|"
                            + "shutil|pathlib)\\b|os\\.").matcher(seg).find())
                return base + " 内联脚本含写文件/执行系统命令操作";
            // 跑现成脚本文件：内容不可见，注入模式不放行（-c 内联已查）
            if (!rest.isEmpty() && !rest.startsWith("-"))
                return base + " 执行脚本文件（注入模式只允许只读命令，"
                        + "脚本内容无法判定）";
        }
        if (Arrays.asList("sh", "bash", "ash", "su").contains(base)) {
            // 管道喂解释器（cat x | sh）或跑脚本文件：内容不可见
            if (rest.isEmpty())
                return base + " 从标准输入执行命令（注入模式不放行管道喂解释器）";
            if (!rest.contains("-c") && !rest.startsWith("-"))
                return base + " 执行脚本文件（注入模式不放行）";
            // su 无 -c 进交互 shell 同样不可判定
            if ("su".equals(base) && !rest.contains("-c"))
                return "su 交互 shell（注入模式不放行，请用 su -c '只读命令'）";
        }
        if (".".equals(base) || "source".equals(base))
            return "source 执行脚本文件（注入模式不放行）";
        if ("settings".equals(base)
                && Pattern.compile("(^|\\s)put\\b").matcher(rest).find())
            return "settings put 改系统设置";
        if (Arrays.asList("setprop", "mount", "reboot", "svc",
                "setenforce", "iptables", "dpm", "locksettings")
                .contains(base))
            return base + " 改系统状态";
        if ("eval".equals(base)) {
            String r = shellBlockReason(stripQuotes(rest), workspace);
            if (!r.isEmpty()) return r;
            return "eval 执行拼接命令（注入模式不放行）";
        }
        if (touchesWs && !READONLY_WS.contains(base)
                && segNoQuote.contains(workspace))
            return base + " 触及工作区且不在只读名单";
        return "";
    }
}

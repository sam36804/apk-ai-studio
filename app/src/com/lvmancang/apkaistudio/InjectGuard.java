package com.lvmancang.apkaistudio;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 注入模式 Java 桥层拦截（纯逻辑，无 Android 依赖，桌面可测）。
 *
 * 前端已按任务 workMode 过滤工具表并在执行前拦截；这里是第二道：
 * 前端 bridgeCall 把任务级 workMode + 工作区路径经 callAsyncMode 传给
 * Java，dispatch 在执行任何桥方法前先过本判定。改包/写文件类桥方法
 * 直接拒绝；runShell/runShellTimeout/runShellSandboxed 逐命令判定，
 * 只放行只读命令（沙箱桥另在 dispatch 强制 commit=false）。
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

    /**
     * 注入模式禁止的改包/写文件类桥方法（dispatch 方法名）。
     * 工具类方法从 ToolSpecs.injectBlocked 单一来源派生（新写工具只要
     * 在 ToolSpecs 登记 injectBlocked + 桥方法映射即自动拦截，不再
     * 手工同步第二份名单）；下面只补没有对应工具的桥方法。
     */
    private static final Set<String> EXTRA_BLOCKED_METHODS =
            new HashSet<String>(Arrays.asList(
                    "replaceIcon",
                    "snapshotRollback", "snapshotClean",
                    "snapshotCleanLimits",
                    "openWorkspace", "openWorkspaceSplits",
                    "reopenWorkspace", "reopenMerge",
                    "downloadUpdate", "installUpdate"));
    private static final Set<String> BLOCKED_METHODS = blockedMethods();

    private static Set<String> blockedMethods() {
        Set<String> out = ToolSpecs.injectBlockedBridgeMethods();
        out.addAll(EXTRA_BLOCKED_METHODS);
        return out;
    }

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
        if ("runShell".equals(m) || "runShellTimeout".equals(m)
                || "runShellSandboxed".equals(m)) {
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

    private static final Pattern ENV_ASSIGN =
            Pattern.compile("^[A-Za-z_][A-Za-z0-9_]*=");
    private static final Pattern APK_LIKE = Pattern.compile(
            "\\.(apk|dex|arsc)\\b|AndroidManifest\\.xml");
    private static final Set<String> PREFIXES = new HashSet<String>(
            Arrays.asList("sudo", "busybox", "toybox", "command", "exec", "env",
                    "nohup", "xargs", "setsid", "nice", "stdbuf", "timeout",
                    // v4.2.11 L1: 名单外执行前缀（旧判定把它们当命令名，
                    // chroot/nsenter/ionice 等后远程 tar 漏放，前端同口径）
                    "chroot", "nsenter", "ionice", "taskset", "unshare",
                    "flock", "watch", "doas", "runuser", "setpriv"));
    private static final Set<String> READONLY_WS = new HashSet<String>(
            Arrays.asList("cat", "grep", "ls", "head", "tail", "wc",
                    "md5sum", "sha256sum", "file", "stat", "find", "du",
                    "strings", "xxd", "od", "hexdump", "logcat", "dumpsys",
                    "getprop", "ps", "pidof", "am", "echo", "printf",
                    "true", "false", "test", "[", "pm", "cmd", "aapt",
                    "aapt2", "unzip", "tar", "base64", "sort", "uniq",
                    "cut", "tr", "awk", "gawk", "mawk", "nawk", "sed", "jq",
                    "date", "id", "pwd",
                    "which", "readlink", "realpath", "basename", "dirname"));

    private static String stripQuotes(String s) {
        return s == null ? "" : s.replaceAll("^['\"]|['\"]$", "");
    }

    /** 去掉 token 里的引号字符（'rm' -> rm、"a b" -> a b），供命令名/参数匹配。 */
    private static String unquote(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        char quote = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (quote == '\'') {
                if (c == '\'') quote = 0; else sb.append(c);
            } else if (quote == '"') {
                if (c == '\\' && i + 1 < s.length()) sb.append(s.charAt(++i));
                else if (c == '"') quote = 0;
                else sb.append(c);
            } else if (c == '\\' && i + 1 < s.length()) {
                sb.append(s.charAt(++i));
            } else if (c == '\'' || c == '"') {
                quote = c;
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static boolean tmpOnly(String tok) {
        String t = unquote(tok == null ? "" : tok);
        if (t.contains("..")) return false;
        return t.startsWith("/tmp/") || t.startsWith("/data/local/tmp/")
                || "/tmp".equals(t) || "/data/local/tmp".equals(t);
    }

    /**
     * 引号感知掩码（与前端 core.js shellMaskQuoted 同口径）：保留引号
     * 字符、去掉引号内文本。grep -E 'error|mount|reboot' 引号里的
     * mount 不是命令、'a>b' 不是重定向，都不误拦。
     */
    private static String maskQuoted(String s) {
        StringBuilder out = new StringBuilder();
        char quote = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (quote == '\'') {
                if (c == '\'') { quote = 0; out.append(c); }
                continue;
            }
            if (quote == '"') {
                if (c == '\\' && i + 1 < s.length()) { i++; continue; }
                if (c == '"') { quote = 0; out.append(c); }
                continue;
            }
            if (c == '\\' && i + 1 < s.length()) {
                out.append(c).append(s.charAt(++i));
                continue;
            }
            if (c == '\'' || c == '"') quote = c;
            out.append(c);
        }
        return out.toString();
    }

    private static String noQuotes(String s) {
        return maskQuoted(s);
    }

    /** 只掩码单引号内容（双引号内 $(...) 仍会执行，不能掩掉）。 */
    private static String maskSingleQuoted(String s) {
        StringBuilder out = new StringBuilder();
        boolean inSingle = false, inDouble = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (inSingle) {
                if (c == '\'') { inSingle = false; out.append(c); }
                continue;
            }
            if (inDouble) {
                out.append(c);
                if (c == '\\' && i + 1 < s.length()) out.append(s.charAt(++i));
                else if (c == '"') inDouble = false;
                continue;
            }
            if (c == '\\' && i + 1 < s.length()) {
                out.append(c).append(s.charAt(++i));
                continue;
            }
            if (c == '\'') inSingle = true;
            else if (c == '"') inDouble = true;
            out.append(c);
        }
        return out.toString();
    }

    /** 引号感知分段（与前端 shellSplitSegments 同口径）。 */
    private static List<String> splitSegments(String s) {
        List<String> out = new ArrayList<String>();
        StringBuilder cur = new StringBuilder();
        char quote = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (quote == '\'') {
                cur.append(c);
                if (c == '\'') quote = 0;
                continue;
            }
            if (quote == '"') {
                cur.append(c);
                if (c == '\\' && i + 1 < s.length()) cur.append(s.charAt(++i));
                else if (c == '"') quote = 0;
                continue;
            }
            if (c == '\\' && i + 1 < s.length()) {
                cur.append(c).append(s.charAt(++i));
                continue;
            }
            if (c == '\'' || c == '"') { quote = c; cur.append(c); continue; }
            if (c == '\n' || c == ';') {
                out.add(cur.toString()); cur.setLength(0); continue;
            }
            if (c == '|' || c == '&') {
                if (c == '&' && i + 1 < s.length()
                        && Character.isDigit(s.charAt(i + 1))) {
                    cur.append(c); continue;
                }
                if (i + 1 < s.length() && s.charAt(i + 1) == c) i++;
                out.add(cur.toString()); cur.setLength(0); continue;
            }
            cur.append(c);
        }
        out.add(cur.toString());
        return out;
    }

    /** 引号感知分词（与前端 shellSplitTokens 同口径）：引号内空格不切词。 */
    private static List<String> splitTokens(String seg) {
        List<String> out = new ArrayList<String>();
        StringBuilder cur = new StringBuilder();
        char quote = 0;
        for (int i = 0; i < seg.length(); i++) {
            char c = seg.charAt(i);
            if (quote == '\'') {
                cur.append(c);
                if (c == '\'') quote = 0;
                continue;
            }
            if (quote == '"') {
                cur.append(c);
                if (c == '\\' && i + 1 < seg.length()) cur.append(seg.charAt(++i));
                else if (c == '"') quote = 0;
                continue;
            }
            if (c == '\\' && i + 1 < seg.length()) {
                cur.append(c).append(seg.charAt(++i));
                continue;
            }
            if (c == '\'' || c == '"') { quote = c; cur.append(c); continue; }
            if (Character.isWhitespace(c)) {
                if (cur.length() > 0) { out.add(cur.toString()); cur.setLength(0); }
                continue;
            }
            cur.append(c);
        }
        if (cur.length() > 0) out.add(cur.toString());
        return out;
    }

    /**
     * 重定向写判定：逐个扫描全部未引号的 > / >> / >| / <>（多重定向
     * 第二个写工作区也拦，不能只看第一个；echo hi>file 无空格也算；
     * >/dev/null、2>&1、>&2 放行；引号内 > 不算，目标带引号按去引号
     * 后的真实路径判）。
     */
    private static String redirectBlockReason(String s) {
        char quote = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (quote == '\'') {
                if (c == '\'') quote = 0;
                continue;
            }
            if (quote == '"') {
                if (c == '\\' && i + 1 < s.length()) i++;
                else if (c == '"') quote = 0;
                continue;
            }
            if (c == '\\' && i + 1 < s.length()) { i++; continue; }
            if (c == '\'' || c == '"') { quote = c; continue; }
            boolean readWrite = c == '<' && i + 1 < s.length()
                    && s.charAt(i + 1) == '>';
            if (c != '>' && !readWrite) continue;
            int j = i + 1;
            if (readWrite) j = i + 2;
            else if (j < s.length() && (s.charAt(j) == '>'
                    || s.charAt(j) == '|')) j++;
            if (j < s.length() && s.charAt(j) == '(')
                return "shell 进程替换写出";
            if (j < s.length() && s.charAt(j) == '&') {
                // >&2 / 2>&1 / >&- 是 fd 复制，不是写文件
                int k = j + 1;
                if (k < s.length() && (Character.isDigit(s.charAt(k))
                        || s.charAt(k) == '-')) { i = k; continue; }
            }
            while (j < s.length() && (s.charAt(j) == ' '
                    || s.charAt(j) == '\t')) j++;
            StringBuilder dst = new StringBuilder();
            char dq = 0;
            while (j < s.length()) {
                char d = s.charAt(j);
                if (dq == '\'') {
                    if (d == '\'') dq = 0; else dst.append(d);
                    j++; continue;
                }
                if (dq == '"') {
                    if (d == '\\' && j + 1 < s.length()) {
                        dst.append(s.charAt(j + 1)); j += 2; continue;
                    }
                    if (d == '"') { dq = 0; j++; continue; }
                    dst.append(d); j++; continue;
                }
                if (d == '\'' || d == '"') { dq = d; j++; continue; }
                if (Character.isWhitespace(d) || d == ';' || d == '|'
                        || d == '&' || d == ')' || d == '<' || d == '>')
                    break;
                dst.append(d); j++;
            }
            String target = dst.toString();
            if (target.length() == 0) return "shell 重定向缺少目标";
            if (!"/dev/null".equals(target))
                return "shell 重定向写文件（" + target + "）";
            i = j - 1;
        }
        return "";
    }

    /**
     * run_command 注入模式判定（启发式，非沙箱）：返回 "" 放行，
     * 否则为明示原因。与前端 injectShellBlockReason 对齐并更严：
     * 命令替换递归、find -delete/-exec、管道喂解释器、解释器跑脚本
     * 文件、变量命令名、content 写、pm suspend/hide 等一并拦截。
     */
    public static String shellBlockReason(String cmd, String ws) {
        return shellBlockReason(cmd, ws, 0, null);
    }

    private static String shellBlockReason(String cmd, String ws,
                                           int depth, String inheritedTape) {
        String s = cmd == null ? "" : cmd;
        if (s.trim().isEmpty()) return "命令为空";
        if (depth > 16) return "shell 嵌套过深（命令替换/-c 套壳），注入模式不放行";
        String workspace = ws == null ? "" : ws;
        // 命令替换 $(...) / 反引号 / 进程替换 <(...) 逐个递归：
        // 不能只查第一个（echo $(cat) $(rm ws) 第二个同样执行），
        // 单引号内不执行不查，双引号内仍执行要查，\$ 转义不查。
        // sh/su -c 内层在 segmentBlockReason 逐段递归（多段各查）。
        // TAPE 环境变量远程归档（v4.2.8 I1）：export TAPE=host:path 后
        // tar 无 -f 会执行远程 shell。命令替换在分段前统一扫，取全命令
        // 里最后一次 export 的 TAPE 作其继承值（宁可误拦顺序边缘）。
        String[] tapeState = new String[]{null, inheritedTape};
        for (String rawSeg : splitSegments(s))
            updateTapeState(rawSeg.trim(), tapeState);
        String sub = substitutionBlockReason(s, workspace, depth,
                tapeState[1]);
        if (!sub.isEmpty()) return sub;
        // 重定向写文件：全部重定向逐个判（多重定向第二个写工作区也拦），
        // 引号感知（grep 'a>b' 不误伤，>/dev/null、2>&1 放行）
        String redir = redirectBlockReason(s);
        if (!redir.isEmpty()) return redir;
        // 引号感知分段：grep -E 'error|mount|reboot' 引号里的 | 与
        // mount/reboot 不是命令分隔/命令，不误拦（与前端同口径）
        tapeState = new String[]{null, inheritedTape};
        /* v4.4.30:cd/for 只读组合放行后的粘性状态——cd 进工作区或
         * for 变量绑定工作区路径后,相对/变量源的 mv 等仍拦,防
         * cd ws && mv file /tmp/ 借相对路径移走工作区文件。 */
        boolean[] wsContext = new boolean[]{false};
        for (String rawSeg : splitSegments(s)) {
            String seg = rawSeg.trim();
            if (seg.isEmpty()) continue;
            String r = segmentBlockReason(seg, workspace, depth,
                    tapeState[1], wsContext);
            if (!r.isEmpty()) return r;
            updateTapeState(seg, tapeState);
        }
        return "";
    }

    /**
     * 扫描全部命令替换/反引号/进程替换并逐个递归判定。引号感知：
     * 单引号内不执行；双引号内 $(...)/`...` 仍执行；反斜杠转义的
     * \$ \` 不执行。$((...)) 是算术展开不递归其本体，但算术内嵌的
     * $(...) 仍会被扫到。匹配右括号时处理嵌套与引号内括号
     * （$(echo ')') 不在引号内括号处截断）。
     */
    private static String substitutionBlockReason(String s, String ws,
                                                  int depth, String tape) {
        char quote = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (quote == '\'') {
                if (c == '\'') quote = 0;
                continue;
            }
            if (c == '\\' && i + 1 < s.length()) { i++; continue; }
            if (quote == 0 && (c == '\'' || c == '"')) {
                quote = c;
                continue;
            }
            if (quote == '"' && c == '"') { quote = 0; continue; }
            boolean dollarParen = c == '$' && i + 1 < s.length()
                    && s.charAt(i + 1) == '(';
            boolean procSub = quote == 0 && c == '<' && i + 1 < s.length()
                    && s.charAt(i + 1) == '('
                    && (i == 0 || s.charAt(i - 1) != '<');
            if (dollarParen && i + 2 < s.length()
                    && s.charAt(i + 2) == '(') {
                // $(( 算术：本体不是命令，跳过 "$((" 继续扫内部
                i += 2;
                continue;
            }
            if (dollarParen || procSub) {
                int bodyStart = i + 2;
                int close = matchingParen(s, bodyStart);
                String body = close >= 0
                        ? s.substring(bodyStart, close)
                        : s.substring(bodyStart);
                String r = shellBlockReason(body, ws, depth + 1, tape);
                if (!r.isEmpty())
                    return (procSub ? "进程替换" : "命令替换")
                            + "内含被拦截命令：" + r;
                i = close >= 0 ? close : s.length() - 1;
                continue;
            }
            if (c == '`') {
                int close = -1;
                for (int k = i + 1; k < s.length(); k++) {
                    char d = s.charAt(k);
                    if (d == '\\' && k + 1 < s.length()) { k++; continue; }
                    if (d == '`') { close = k; break; }
                }
                if (close > i) {
                    String r = shellBlockReason(
                            s.substring(i + 1, close), ws, depth + 1, tape);
                    if (!r.isEmpty()) return "反引号内含被拦截命令：" + r;
                    i = close;
                }
            }
        }
        return "";
    }

    /** 从 bodyStart（左括号之后）找配对右括号，处理嵌套/引号/反引号/转义。 */
    private static int matchingParen(String s, int bodyStart) {
        int depth = 1;
        char quote = 0;
        boolean backtick = false;
        for (int i = bodyStart; i < s.length(); i++) {
            char c = s.charAt(i);
            if (quote == '\'') {
                if (c == '\'') quote = 0;
                continue;
            }
            if (backtick) {
                if (c == '\\' && i + 1 < s.length()) i++;
                else if (c == '`') backtick = false;
                continue;
            }
            if (c == '\\' && i + 1 < s.length()) { i++; continue; }
            if (quote == 0 && (c == '\'' || c == '"')) {
                quote = c;
                continue;
            }
            if (quote == '"' && c == '"') { quote = 0; continue; }
            if (quote == 0 && c == '`') { backtick = true; continue; }
            if (c == '(') depth++;
            else if (c == ')') {
                depth--;
                if (depth == 0) return i;
            }
        }
        return -1;
    }

    /**
     * 短选项簇扫描：逐字符走 -abc 形式的 token，argChars 中的字符
     * 带参数（其后剩余字符是参数值，不再当选项；位于簇尾则下一
     * token 是参数值）。返回命中的 writeChars 字符，0 表示未命中。
     * skipNext[0] 回填下一 token 是否已被参数值占用。
     * 例：sort -roFILE 中 o 是写选项；sort -to 中 t 带参、o 是
     * 分隔符参数不算；logcat -vthreadtime 中 f 是格式参数不算。
     */
    private static char shortClusterWrite(String tok, String argChars,
                                          String writeChars,
                                          boolean[] skipNext) {
        skipNext[0] = false;
        if (tok.length() < 2 || tok.charAt(0) != '-'
                || tok.charAt(1) == '-' || tok.equals("-"))
            return 0;
        for (int i = 1; i < tok.length(); i++) {
            char c = tok.charAt(i);
            if (writeChars.indexOf(c) >= 0) return c;
            if (argChars.indexOf(c) >= 0) {
                if (i == tok.length() - 1) skipNext[0] = true;
                return 0;
            }
            if (!Character.isLetterOrDigit(c)) return 0;
        }
        return 0;
    }

    /**
     * 在 tokens[from..] 中扫短选项写字符与长选项写名单（粘连/等号/
     * 分离三种形式都算）。-- 之后是操作数不再扫；带参短选项的
     * 参数值 token 跳过。longWrite 为长选项名（不含 --），
     * --name 与 --name=value 都命中。
     */
    /** GNU getopt_long 允许无歧义长选项缩写（--in-pl 等价
     * --in-place）：name 是候选的非空前缀即按命中处理（宁可
     * 误拦缩写也不漏放；完整名自然命中）。 */
    private static boolean longOptIs(String name, String... candidates) {
        if (name == null || name.isEmpty()) return false;
        for (String c : candidates)
            if (c.startsWith(name)) return true;
        return false;
    }

    private static boolean optionWrite(String[] tokens, int from,
                                       String argChars, String writeChars,
                                       String... longWrite) {
        boolean[] skipNext = new boolean[1];
        for (int i = from; i < tokens.length; i++) {
            String t = unquote(tokens[i]);
            if ("--".equals(t)) break;
            if (t.startsWith("--") && t.length() > 2) {
                String name = t.substring(2);
                int eq = name.indexOf('=');
                if (eq >= 0) name = name.substring(0, eq);
                if (longOptIs(name, longWrite)) return true;
                continue;
            }
            if (shortClusterWrite(t, argChars, writeChars, skipNext) != 0)
                return true;
            if (skipNext[0]) i++;
        }
        return false;
    }

    /** 前缀命令（sudo/timeout/xargs/env 等）带参短选项字符。 */
    private static String prefixArgChars(String prefix) {
        if ("sudo".equals(prefix)) return "ughpCTDR";
        if ("timeout".equals(prefix)) return "ks";
        if ("nice".equals(prefix)) return "n";
        if ("xargs".equals(prefix)) return "adEILnPse";
        if ("stdbuf".equals(prefix)) return "oei";
        if ("env".equals(prefix)) return "uCS";
        if ("exec".equals(prefix)) return "a";
        // v4.2.11 L1 前缀带参短选项（flock/runuser 的 -c 另行递归）
        if ("nsenter".equals(prefix)) return "tSG";
        if ("ionice".equals(prefix)) return "cnp";
        if ("taskset".equals(prefix)) return "pc";
        if ("unshare".equals(prefix)) return "Rw";
        if ("flock".equals(prefix)) return "wE";
        if ("watch".equals(prefix)) return "n";
        if ("doas".equals(prefix)) return "uC";
        if ("runuser".equals(prefix)) return "ugGsw";
        return "";
    }

    private static boolean isInterpreter(String base) {
        return base.matches("(python|perl|ruby|php|node|lua|julia|deno|bun)"
                + "[0-9.]*")
                || Arrays.asList("tclsh", "wish", "Rscript", "gawk",
                        "mawk", "nawk").contains(base)
                && !"gawk".equals(base) && !"mawk".equals(base)
                && !"nawk".equals(base);
    }

    /**
     * sed 判定：-i/--in-place 原地改、-f/--file 脚本文件（内容不可见）、
     * 脚本内 w 命令 / s///w 写文件、e 命令 / s///e 执行命令。
     * s/y 命令的模式与替换文本不误判（s/w/x/、s/a/w/ 放行）。
     */
    private static String sedBlockReason(String[] tokens, int j) {
        List<String> scripts = new ArrayList<String>();
        boolean scriptFromOpt = false;
        for (int i = j + 1; i < tokens.length; i++) {
            String t = unquote(tokens[i]);
            if ("--".equals(t)) {
                if (scripts.isEmpty() && i + 1 < tokens.length)
                    scripts.add(unquote(tokens[i + 1]));
                break;
            }
            if (t.startsWith("--") && t.length() > 2) {
                String name = t.substring(2);
                String value = null;
                int eq = name.indexOf('=');
                if (eq >= 0) {
                    value = name.substring(eq + 1);
                    name = name.substring(0, eq);
                }
                if (longOptIs(name, "in-place"))
                    return "sed --in-place 原地改文件";
                if (longOptIs(name, "file"))
                    return "sed -f/--file 执行脚本文件（注入模式不放行，"
                            + "脚本内容无法判定）";
                if (longOptIs(name, "expression")) {
                    scriptFromOpt = true;
                    if (value != null) scripts.add(value);
                    else if (i + 1 < tokens.length)
                        scripts.add(unquote(tokens[++i]));
                    continue;
                }
                if (value == null && "line-length".equals(name)
                        && i + 1 < tokens.length) i++;
                continue;
            }
            if (t.startsWith("-") && t.length() > 1 && !"-".equals(t)) {
                boolean consumedNext = false;
                for (int k = 1; k < t.length(); k++) {
                    char c = t.charAt(k);
                    if (c == 'i') return "sed -i 原地改文件";
                    if (c == 'f')
                        return "sed -f 执行脚本文件（注入模式不放行，"
                                + "脚本内容无法判定）";
                    if (c == 'e') {
                        scriptFromOpt = true;
                        if (k + 1 < t.length())
                            scripts.add(t.substring(k + 1));
                        else if (i + 1 < tokens.length) {
                            scripts.add(unquote(tokens[i + 1]));
                            consumedNext = true;
                        }
                        break;
                    }
                    if (c == 'l') {
                        if (k == t.length() - 1) consumedNext = true;
                        break;
                    }
                }
                if (consumedNext) i++;
                continue;
            }
            if (scripts.isEmpty() && !scriptFromOpt) scripts.add(t);
            // 其余操作数是输入文件；GNU getopt 会重排，继续扫选项
        }
        for (String script : scripts) {
            String r = sedScriptWrite(script);
            if (!r.isEmpty()) return r;
        }
        return "";
    }

    /** 检查 sed 脚本内的 w/e 命令与 s///w、s///e 标志。 */
    private static String sedScriptWrite(String script) {
        int n = script.length();
        int i = 0;
        while (i < n) {
            while (i < n && (script.charAt(i) == ' '
                    || script.charAt(i) == '\t'
                    || script.charAt(i) == ';'
                    || script.charAt(i) == '\n'
                    || script.charAt(i) == '{'
                    || script.charAt(i) == '}')) i++;
            if (i >= n) break;
            // 地址：数字/$//regex/ 与 ,第二地址、~步长、!取反
            i = skipSedAddress(script, i);
            while (i < n && script.charAt(i) == ' ') i++;
            if (i < n && script.charAt(i) == ',') {
                i = skipSedAddress(script, i + 1);
                while (i < n && script.charAt(i) == ' ') i++;
            }
            if (i < n && script.charAt(i) == '!') i++;
            while (i < n && script.charAt(i) == ' ') i++;
            if (i >= n) break;
            char cmd = script.charAt(i++);
            if (cmd == 'w' || cmd == 'W')
                return "sed w/W 命令写文件";
            if (cmd == 'e')
                return "sed e 命令执行 shell 命令";
            if (cmd == 's' || cmd == 'y') {
                if (i >= n) break;
                char delim = script.charAt(i++);
                if (Character.isLetterOrDigit(delim) || delim == '\\'
                        || delim == ' ') continue;
                for (int part = 0; part < 2; part++) {
                    boolean inClass = false;
                    while (i < n) {
                        char c = script.charAt(i++);
                        if (c == '\\' && i < n) { i++; continue; }
                        if (c == '[') inClass = true;
                        else if (c == ']') inClass = false;
                        else if (c == delim && !inClass) break;
                    }
                }
                if (cmd == 's') {
                    while (i < n && Character.isLetterOrDigit(
                            script.charAt(i))) {
                        char f = script.charAt(i++);
                        if (f == 'w' || f == 'W')
                            return "sed s///w/W 写文件";
                        if (f == 'e') return "sed s///e 执行 shell 命令";
                    }
                }
                // w 标志后可跟文件名，跳到命令分隔
                while (i < n && script.charAt(i) != ';'
                        && script.charAt(i) != '\n'
                        && script.charAt(i) != '}') i++;
                continue;
            }
            if ("aicrRbBtT:".indexOf(cmd) >= 0) {
                // 文本/文件名/标签到行尾或 ; 为止，不当命令解析
                while (i < n && script.charAt(i) != ';'
                        && script.charAt(i) != '\n'
                        && script.charAt(i) != '}') i++;
                continue;
            }
            // 其它单字母命令（p/d/q/n/N/h/H/g/G/x/z/F/l/L/v 等）继续
        }
        return "";
    }

    private static int skipSedAddress(String script, int i) {
        int n = script.length();
        while (i < n && script.charAt(i) == ' ') i++;
        if (i >= n) return i;
        char c = script.charAt(i);
        if (Character.isDigit(c)) {
            while (i < n && Character.isDigit(script.charAt(i))) i++;
        } else if (c == '$') {
            i++;
        } else if (c == '/' || (c == '\\' && i + 1 < n)) {
            char delim = c == '/' ? '/' : script.charAt(i + 1);
            i += c == '/' ? 1 : 2;
            boolean inClass = false;
            while (i < n) {
                char d = script.charAt(i++);
                if (d == '\\' && i < n) { i++; continue; }
                if (d == '[') inClass = true;
                else if (d == ']') inClass = false;
                else if (d == delim && !inClass) break;
            }
            while (i < n && "IMim".indexOf(script.charAt(i)) >= 0) i++;
        }
        // addr~step / addr+offset / first~step
        if (i < n && (script.charAt(i) == '~' || script.charAt(i) == '+')) {
            i++;
            while (i < n && Character.isDigit(script.charAt(i))) i++;
        }
        return i;
    }

    /**
     * awk 判定：-f 脚本文件、-i inplace/扩展、-l 加载库、程序内
     * system()、print/printf 重定向或管道、"cmd" | getline。
     * 字符串/正则字面量先剥掉，print ($1 > 5) 的括号内比较不误判。
     */
    private static String awkBlockReason(String[] tokens, int j) {
        String program = null;
        for (int i = j + 1; i < tokens.length; i++) {
            String t = unquote(tokens[i]);
            if ("--".equals(t)) {
                if (program == null && i + 1 < tokens.length)
                    program = unquote(tokens[i + 1]);
                break;
            }
            if (t.startsWith("--") && t.length() > 2) {
                String name = t.substring(2);
                String value = null;
                int eq = name.indexOf('=');
                if (eq >= 0) {
                    value = name.substring(eq + 1);
                    name = name.substring(0, eq);
                }
                if (longOptIs(name, "in-place"))
                    return "awk --in-place 原地改文件";
                if (longOptIs(name, "file", "include", "load"))
                    return "awk -f/--file/--include/--load 执行脚本文件"
                            + "（注入模式不放行，脚本内容无法判定）";
                if (longOptIs(name, "source")) {
                    program = value != null ? value
                            : i + 1 < tokens.length
                                    ? unquote(tokens[++i]) : "";
                    continue;
                }
                if (value == null && Arrays.asList("field-separator",
                        "assign", "variable", "exec").contains(name)
                        && i + 1 < tokens.length) i++;
                continue;
            }
            if (t.startsWith("-") && t.length() > 1 && !"-".equals(t)) {
                boolean consumedNext = false;
                for (int k = 1; k < t.length(); k++) {
                    char c = t.charAt(k);
                    if (c == 'f')
                        return "awk -f 执行脚本文件（注入模式不放行，"
                                + "脚本内容无法判定）";
                    if (c == 'i')
                        return "awk -i inplace/扩展原地改文件";
                    if (c == 'l')
                        return "awk -l 加载扩展库（注入模式不放行）";
                    if (c == 'e') {
                        program = k + 1 < t.length()
                                ? t.substring(k + 1)
                                : i + 1 < tokens.length
                                        ? unquote(tokens[i + 1]) : "";
                        consumedNext = k + 1 >= t.length();
                        break;
                    }
                    if ("FvW".indexOf(c) >= 0) {
                        consumedNext = k == t.length() - 1;
                        break;
                    }
                }
                if (consumedNext) i++;
                continue;
            }
            if (program == null) program = t;
        }
        if (program == null) return "";
        String code = stripAwkLiterals(program);
        if (Pattern.compile("\\bsystem\\s*\\(").matcher(code).find())
            return "awk system() 执行 shell 命令";
        if (Pattern.compile("\\|&?\\s*getline\\b").matcher(code).find())
            return "awk \"cmd\" | getline 执行 shell 命令";
        if (Pattern.compile("\\bgetline\\b[^;{}]*\\|&").matcher(code).find())
            return "awk getline |& 双向管道执行 shell 命令";
        Matcher print = Pattern.compile("\\bprintf?\\b").matcher(code);
        while (print.find()) {
            int depth = 0;
            for (int i = print.end(); i < code.length(); i++) {
                char c = code.charAt(i);
                if (c == '(') depth++;
                else if (c == ')') {
                    if (depth == 0) break;
                    depth--;
                } else if (depth == 0 && (c == ';' || c == '}'
                        || c == '\n')) {
                    break;
                } else if (depth == 0 && c == '>'
                        && (i + 1 >= code.length()
                                || code.charAt(i + 1) != '=')) {
                    return "awk print/printf 重定向写文件";
                } else if (depth == 0 && c == '|'
                        && (i + 1 >= code.length()
                                || code.charAt(i + 1) != '|')) {
                    return "awk print/printf 管道执行命令";
                }
            }
        }
        return "";
    }

    /** 剥掉 awk 程序中的字符串与正则字面量（保留引号占位）。 */
    private static String stripAwkLiterals(String program) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < program.length(); i++) {
            char c = program.charAt(i);
            if (c == '"') {
                out.append("\"\"");
                i++;
                while (i < program.length()) {
                    char d = program.charAt(i);
                    if (d == '\\' && i + 1 < program.length()) i += 2;
                    else if (d == '"') break;
                    else i++;
                }
                continue;
            }
            if (c == '/') {
                String before = out.toString().trim();
                char prev = before.isEmpty() ? 0
                        : before.charAt(before.length() - 1);
                if (prev == 0 || "~(,=:{;!&|?".indexOf(prev) >= 0
                        || before.endsWith("print")
                        || before.endsWith("return")) {
                    out.append("//");
                    i++;
                    boolean inClass = false;
                    while (i < program.length()) {
                        char d = program.charAt(i);
                        if (d == '\\' && i + 1 < program.length()) i += 2;
                        else if (d == '[') { inClass = true; i++; }
                        else if (d == ']') { inClass = false; i++; }
                        else if (d == '/' && !inClass) break;
                        else i++;
                    }
                    continue;
                }
            }
            out.append(c);
        }
        return out.toString();
    }

    /**
     * tar 判定：模式可出现在任意位置（tar -f x.tar -c、--create），
     * 不能只看第一个参数。只读 --list/-t 放行；写模式 c/x/r/u/A/d
     * 与执行程序的 -I/--use-compress-program/--checkpoint-action 拦截。
     */
    /** GNU tar 远程归档 [user@]host:path（冒号前无斜杠、未转义）会
     * 执行远程 shell（rsh/ssh）取档，只读 list 也不例外；本地路径
     * 含冒号须写 ./a:b、/path/a:b 或转义 host\\:path，--force-local
     * 时冒号按本地文件名。 */
    private static boolean tarRemoteArchive(String v) {
        if (v == null || v.isEmpty() || "-".equals(v)) return false;
        if (v.startsWith("[")) return v.indexOf("]:") > 0;
        int idx = v.indexOf(':');
        if (idx <= 0 || v.charAt(idx - 1) == '\\') return false;
        String host = v.substring(0, idx);
        return host.indexOf('/') < 0
                && host.matches("[A-Za-z0-9._@%+-]+");
    }

    private static String tarBlockReason(String[] tokens, int j,
                                         String tape) {
        boolean forceLocal = false;
        boolean hasFile = false;
        for (int i = j + 1; i < tokens.length; i++) {
            String t0 = unquote(tokens[i]);
            if ("--".equals(t0)) break;
            if (t0.startsWith("--")) {
                String n0 = t0.substring(2);
                int eq0 = n0.indexOf('=');
                if (eq0 >= 0) n0 = n0.substring(0, eq0);
                if (n0.length() >= 5 && "force-local".startsWith(n0))
                    forceLocal = true;
            }
        }
        for (int i = j + 1; i < tokens.length; i++) {
            String t = unquote(tokens[i]);
            if ("--".equals(t)) break;
            if (i == j + 1 && t.matches("[a-zA-Z]+")) {
                // 旧式模式串 tar cf / tar tf（无连字符）
                int argIdx = 0;
                for (int k = 0; k < t.length(); k++) {
                    char c = t.charAt(k);
                    if ("cxruAd".indexOf(c) >= 0)
                        return "tar 解包/打包写文件（只读请用 tar tf）";
                    if (c == 'I' || c == 'F')
                        return "tar -" + c + " 执行外部程序";
                    if ("bfCTXLgKNV".indexOf(c) >= 0) {
                        if (c == 'f') {
                            hasFile = true;
                            if (!forceLocal
                                    && j + 2 + argIdx < tokens.length
                                    && tarRemoteArchive(
                                            unquote(tokens[j + 2 + argIdx])))
                                return "tar 远程归档 host:path 执行远程 shell"
                                        + "（本地冒号路径请用 ./ 或 --force-local）";
                        }
                        argIdx++;
                    }
                }
                continue;
            }
            if (t.startsWith("--") && t.length() > 2) {
                String name = t.substring(2);
                boolean hasValue = name.indexOf('=') >= 0;
                if (hasValue) name = name.substring(0, name.indexOf('='));
                if (longOptIs(name, "create", "extract", "get", "append",
                        "update", "delete", "concatenate", "catenate"))
                    return "tar --" + name + " 解包/打包写文件"
                            + "（只读请用 tar --list）";
                if (longOptIs(name, "use-compress-program",
                        "checkpoint-action", "info-script",
                        "new-volume-script", "to-command",
                        "rmt-command", "rsh-command"))
                    return "tar --" + name + " 执行外部程序";
                if (longOptIs(name, "index-file", "volno-file"))
                    return "tar --" + name + " 写文件";
                if (longOptIs(name, "file")) { // --fil= 缩写同口径
                    hasFile = true;
                    String fv = hasValue
                            ? t.substring(t.indexOf('=') + 1)
                            : (i + 1 < tokens.length
                                    ? unquote(tokens[i + 1]) : "");
                    if (!forceLocal && tarRemoteArchive(fv))
                        return "tar 远程归档 host:path 执行远程 shell"
                                + "（本地冒号路径请用 ./ 或 --force-local）";
                }
                if (!hasValue && Arrays.asList("file", "directory",
                        "files-from", "exclude", "transform", "owner",
                        "group", "mode", "mtime", "format",
                        "blocking-factor", "record-size", "label")
                        .contains(name)
                        && i + 1 < tokens.length) i++;
                continue;
            }
            if (t.startsWith("-") && t.length() > 1) {
                for (int k = 1; k < t.length(); k++) {
                    char c = t.charAt(k);
                    if ("cxruAdIF".indexOf(c) >= 0) break;
                    if (c == 'f') {
                        hasFile = true;
                        String fv = k + 1 < t.length()
                                ? t.substring(k + 1)
                                : (i + 1 < tokens.length
                                        ? unquote(tokens[i + 1]) : "");
                        if (!forceLocal && tarRemoteArchive(fv))
                            return "tar 远程归档 host:path 执行远程"
                                    + " shell（本地冒号路径请用 ./"
                                    + " 或 --force-local）";
                        break;
                    }
                    if ("CTXbL".indexOf(c) >= 0
                            || !Character.isLetterOrDigit(c)) break;
                }
                boolean[] skipNext = new boolean[1];
                char hit = shortClusterWrite(t, "fCTXbL", "cxruAdIF",
                        skipNext);
                if (hit != 0)
                    return (hit == 'I' || hit == 'F')
                            ? "tar -" + hit + " 执行外部程序"
                            : "tar 解包/打包写文件（只读请用 tar tf）";
                if (skipNext[0]) i++;
            }
        }
        // TAPE=host:path 且无 -f/--file、未 --force-local：GNU tar 用
        // TAPE 作归档名，远程形式执行远程 shell，只读 list 也不例外
        // （本地 GNU tar 1.35 实测）。显式 -f 覆盖 TAPE，本地值放行。
        if (!hasFile && !forceLocal && tarRemoteArchive(tape))
            return "tar 经 TAPE 环境变量远程归档 host:path 执行远程 shell"
                    + "（本地归档请显式 -f 或 --force-local）";
        return "";
    }

    /** 命令名前缀区（赋值/env 选项）对 TAPE 的最终生效值：后赋值覆盖
     * 先赋值，env -u TAPE/-uTAPE/--unset=TAPE/-i（含组合簇）清除继承值。
     * 前缀赋值（TAPE=host:path sh -c ...）进入子进程环境，计入生效值。 */
    private static String effectiveTape(String[] tokens, int end,
                                        String inherited) {
        String tape = inherited;
        boolean sawEnv = false;
        for (int i = 0; i < end && i < tokens.length; i++) {
            String t = unquote(tokens[i]);
            if ("env".equals(t)) { sawEnv = true; continue; }
            // env 单独 "-" 等同 -i 清空环境（GNU env 实测，v4.2.10 K1）
            if (sawEnv && "-".equals(t)) { tape = null; continue; }
            if (t.startsWith("TAPE=")) { tape = t.substring(5); continue; }
            if (!sawEnv) continue;
            if ("--ignore-environment".equals(t)
                    || "--unset=TAPE".equals(t)) tape = null;
            else if ("--unset".equals(t) && i + 1 < tokens.length
                    && "TAPE".equals(unquote(tokens[i + 1]))) tape = null;
            else if (t.startsWith("-") && !t.startsWith("--")
                    && t.length() > 1) {
                // env 短选项簇：-i 清空环境、-uNAME/-u NAME 清除单变量，
                // 粘连与组合形式（-uTAPE/-iu TAPE/-i -uTAPE）同口径
                // （v4.2.9 J2，旧判定只认分离式 -u 与单独 -i 而误拦）。
                for (int k = 1; k < t.length(); k++) {
                    char c = t.charAt(k);
                    if (c == 'i') { tape = null; continue; }
                    if (c == 'u') {
                        String name = k + 1 < t.length()
                                ? t.substring(k + 1)
                                : i + 1 < tokens.length
                                        ? unquote(tokens[i + 1]) : "";
                        if ("TAPE".equals(name)) tape = null;
                        break;
                    }
                    if (c == 'C' || c == 'S') break;
                }
            }
        }
        return tape;
    }

    /** 跨段 TAPE 状态：state[0]=shell 变量值，state[1]=已导出值。
     * 纯赋值段只改 shell 值（已导出时同步导出值）；export/declare -x
     * 导出；unset 清除。未导出的 shell 变量不进子进程环境，不拦。 */
    private static void updateTapeState(String seg, String[] state) {
        List<String> toks = splitTokens(seg);
        if (toks.isEmpty()) return;
        List<String> u = new ArrayList<String>();
        for (String t : toks) u.add(unquote(t));
        boolean allAssign = true;
        for (String t : u)
            if (!ENV_ASSIGN.matcher(t).find()) { allAssign = false; break; }
        if (allAssign) {
            for (String t : u) if (t.startsWith("TAPE=")) {
                state[0] = t.substring(5);
                if (state[1] != null) state[1] = state[0];
            }
            return;
        }
        String base = u.get(0).replaceAll("^.*/", "");
        if ("unset".equals(base)) {
            for (int i = 1; i < u.size(); i++)
                if ("TAPE".equals(u.get(i))) { state[0] = null; state[1] = null; }
            return;
        }
        boolean isExport = "export".equals(base);
        boolean isDeclare = "declare".equals(base) || "typeset".equals(base)
                || "local".equals(base) || "readonly".equals(base);
        if (!isExport && !isDeclare) return;
        boolean exportFlag = isExport, unexport = false;
        for (int i = 1; i < u.size(); i++) {
            String t = u.get(i);
            if (t.startsWith("-") && t.length() > 1 && !t.contains("=")) {
                if (t.indexOf('x') >= 0) exportFlag = true;
                if (t.indexOf('n') >= 0 && isExport) unexport = true;
                continue;
            }
            if (t.startsWith("TAPE=")) {
                state[0] = t.substring(5);
                if (exportFlag && !unexport) state[1] = state[0];
            } else if ("TAPE".equals(t)) {
                if (unexport) state[1] = null;
                else if (exportFlag) state[1] = state[0];
            }
        }
    }

    /**
     * 解释器判定：内联代码（-c/-e/-r）查写/执行关键词；脚本文件、
     * 模块加载、以及无脚本从 stdin 执行（管道喂入、-、只有选项）
     * 一律拦截——stdin 内容不可见，与 sh 管道喂入同口径。
     */
    private static String interpreterBlockReason(String base,
                                                 String[] tokens, int j,
                                                 String seg) {
        boolean inline = false;
        boolean versionOnly = false;
        String script = null;
        String inlineChars = "python".equals(base.replaceAll("[0-9.]+$", ""))
                ? "c" : "php".equals(base.replaceAll("[0-9.]+$", ""))
                ? "r" : "eE";
        for (int i = j + 1; i < tokens.length; i++) {
            String t = unquote(tokens[i]);
            if ("--".equals(t)) {
                if (i + 1 < tokens.length) script = unquote(tokens[i + 1]);
                break;
            }
            if ("-".equals(t))
                return base + " 从标准输入执行代码（注入模式不放行管道喂解释器）";
            if (t.startsWith("--") && t.length() > 2) {
                String name = t.substring(2);
                boolean hasValue = name.indexOf('=') >= 0;
                if (hasValue) name = name.substring(0, name.indexOf('='));
                if (Arrays.asList("eval", "execute").contains(name)) {
                    inline = true;
                    break;
                }
                if (Arrays.asList("require", "import", "load")
                        .contains(name))
                    return base + " --" + name + " 加载模块执行"
                            + "（注入模式不放行）";
                if (Arrays.asList("version", "help").contains(name)) {
                    versionOnly = true;
                    continue;
                }
                if (!hasValue && Arrays.asList("check-hash-based-pycs",
                        "input-type", "max-old-space-size", "config",
                        "define").contains(name)
                        && i + 1 < tokens.length) i++;
                continue;
            }
            if (t.startsWith("-") && t.length() > 1) {
                if (Arrays.asList("-V", "-h", "--help").contains(t)
                        || ("-v".equals(t) && Arrays.asList("node", "perl",
                                "php").contains(
                                        base.replaceAll("[0-9.]+$", "")))) {
                    versionOnly = true;
                    continue;
                }
                boolean stop = false;
                boolean consumedNext = false;
                for (int k = 1; k < t.length(); k++) {
                    char c = t.charAt(k);
                    if (inlineChars.indexOf(c) >= 0) {
                        inline = true;
                        stop = true;
                        break;
                    }
                    if (c == 'm' && base.startsWith("python"))
                        return base + " -m 执行模块（注入模式不放行）";
                    if ((c == 'r' && (base.startsWith("node")
                            || base.startsWith("ruby")))
                            || ((c == 'M' || c == 'm')
                                    && base.startsWith("perl"))
                            || (c == 'l' && base.startsWith("lua"))
                            || (c == 'z' && base.startsWith("php")))
                        return base + " -" + c + " 加载模块/扩展执行"
                                + "（注入模式不放行）";
                    if ("WXIKEdc".indexOf(c) >= 0) {
                        consumedNext = k == t.length() - 1;
                        break;
                    }
                }
                if (stop) break;
                if (consumedNext) i++;
                continue;
            }
            if (("deno".equals(base) || "bun".equals(base))
                    && "eval".equals(t)) {
                inline = true;
                break;
            }
            script = t;
            break;
        }
        if (inline) {
            if (Pattern.compile("\\b(open|write|unlink|remove|rename|"
                    + "mkdir|rmdir|system|popen|exec|spawn|eval|compile|"
                    + "getattr|globals|locals|vars|breakpoint|dofile|"
                    + "loadfile|loadstring|writeFile|createWriteStream|"
                    + "subprocess|shutil|pathlib|child_process)\\b"
                    + "|__import__|os\\.|io\\.|fs\\.|File\\.|IO\\.|Dir\\.")
                    .matcher(seg).find())
                return base + " 内联脚本含写文件/执行系统命令操作";
            return "";
        }
        if (script != null)
            return base + " 执行脚本文件（注入模式只允许只读命令，"
                    + "脚本内容无法判定）";
        if (versionOnly) return "";
        return base + " 从标准输入执行代码（注入模式不放行管道喂解释器）";
    }

    /**
     * sh/bash/ash/su/dash/mksh/ksh/zsh/fish/csh/tcsh 判定（v4.2.10 K2：
     * 旧名单外套壳 -c 内层不递归，dash/mksh -c 远程 tar 漏放）：
     * -c/--command 内层逐段递归（多段每段都查，
     * 不能只查第一个 -c）；脚本文件、stdin/交互 shell 拦截。
     */
    private static String shellInterpreterBlockReason(
            String base, String[] tokens, int j, String workspace,
            int depth, String tape) {
        boolean versionOnly = false;
        boolean sawOperand = false;
        for (int i = j + 1; i < tokens.length; i++) {
            String t = unquote(tokens[i]);
            if ("--".equals(t)) {
                if (i + 1 < tokens.length)
                    return base + " 执行脚本文件（注入模式不放行）";
                break;
            }
            if ("-".equals(t) || "-s".equals(t))
                return base + " 从标准输入执行命令"
                        + "（注入模式不放行管道喂解释器）";
            if (t.startsWith("--") && t.length() > 2) {
                String name = t.substring(2);
                String value = null;
                int eq = name.indexOf('=');
                if (eq >= 0) {
                    value = name.substring(eq + 1);
                    name = name.substring(0, eq);
                }
                if ("command".equals(name)) {
                    String body = value != null ? value
                            : i + 1 < tokens.length
                                    ? unquote(tokens[i + 1]) : null;
                    if (body == null)
                        return base + " --command 缺少命令";
                    return shellBlockReason(body, workspace, depth + 1,
                            tape);
                }
                if (Arrays.asList("version", "help").contains(name))
                    versionOnly = true;
                if (value == null && Arrays.asList("shell", "init-file",
                        "rcfile").contains(name)
                        && i + 1 < tokens.length) i++;
                continue;
            }
            if (t.startsWith("-") && t.length() > 1) {
                int cAt = t.indexOf('c', 1);
                // -c 可在组合选项中（-lc/-xc）；-o 的参数不是命令，
                // 其参数 token 不带 - 前缀不会误入这里
                if (cAt > 0 && t.substring(1, cAt).matches("[a-zA-Z]*")) {
                    String body = cAt + 1 < t.length()
                            ? t.substring(cAt + 1)
                            : i + 1 < tokens.length
                                    ? unquote(tokens[i + 1]) : null;
                    if (body == null)
                        return base + " -c 缺少命令";
                    return shellBlockReason(body, workspace, depth + 1,
                            tape);
                }
                if ("-o".equals(t) || "-s".equals(t) && "su".equals(base)) {
                    if (i + 1 < tokens.length) i++;
                }
                continue;
            }
            // 操作数：sh 的第一个操作数是脚本文件；su 的是用户名，
            // 其后仍可跟 -c，继续扫
            if (!"su".equals(base))
                return base + " 执行脚本文件（注入模式不放行）";
            if (sawOperand)
                return "su 交互 shell（注入模式不放行，请用 su -c '只读命令'）";
            sawOperand = true;
        }
        if (versionOnly) return "";
        return base + " 从标准输入/交互 shell 执行命令"
                + "（注入模式不放行，请用 " + base + " -c '只读命令'）";
    }

    private static String segmentBlockReason(String seg, String workspace,
                                             int depth, String inheritedTape,
                                             boolean[] wsContext) {
        List<String> tokenList = splitTokens(seg);
        String[] tokens = tokenList.toArray(new String[tokenList.size()]);
        int j = 0;
        /* v4.4.30: shell 控制结构只读组合——do/then/else/if/elif/
         * while/until/!/{ 后面跟的真命令仍逐段判定;fi/done/esac/}
         * 本身无操作;cd/pushd/for/select 本身不写文件放行,但触及
         * 工作区时置粘性状态(见 shellBlockReason)。此前 cd ws &&
         * grep、for f in ws/*; do grep 全被误拦,Agent 只读定位卡死。 */
        while (j < tokens.length && Arrays.asList("do", "then", "else",
                "if", "elif", "while", "until", "!", "{")
                .contains(unquote(tokens[j]))) j++;
        if (j < tokens.length) {
            String kw = unquote(tokens[j]);
            if (Arrays.asList("fi", "done", "esac", "}").contains(kw))
                return "";
            if (Arrays.asList("cd", "pushd", "for", "select", "case")
                    .contains(kw)) {
                if (!workspace.isEmpty() && seg.contains(workspace))
                    wsContext[0] = true;
                return "";
            }
        }
        boolean sawSudo = false;
        prefixLoop:
        while (j < tokens.length) {
            String t = unquote(tokens[j]);
            if (ENV_ASSIGN.matcher(t).find()) { j++; continue; }
            if (!PREFIXES.contains(t)) break;
            String prefix = t;
            // 无目标命令即开交互 shell 的前缀（v4.2.11 L1 扩名单）
            if (Arrays.asList("sudo", "doas", "chroot", "nsenter",
                    "unshare", "runuser").contains(prefix)) sawSudo = true;
            boolean operandSkipped = false;
            j++;
            // 前缀自身参数一并跳过：timeout 5 / nice -n 5 / sudo -u root /
            // xargs -a list -I{} / stdbuf -oL / env -u FOO。带参选项
            // 跳过其参数值（粘连与分离都算），否则 sudo -u root rm、
            // xargs -a list rm 会把参数当命令名漏检。
            while (j < tokens.length) {
                String o = unquote(tokens[j]);
                // env 单独 "-" 是 -i 的等价形式（GNU env 实测），须跳过
                // 看真命令；旧判定把 "-" 当命令名，env - tar 远程漏放
                // （v4.2.10 K1，前端同口径）。
                if ("env".equals(prefix) && "-".equals(o)) {
                    j++; continue;
                }
                if ("timeout".equals(prefix)
                        && o.matches("-?\\d+[smhd]?")) { j++; continue; }
                if ("nice".equals(prefix)
                        && o.matches("-\\d+")) { j++; continue; }
                if ("--".equals(o)) { j++; break prefixLoop; }
                if (o.startsWith("--") && o.length() > 2) {
                    String name = o.substring(2);
                    String value = null;
                    int eq = name.indexOf('=');
                    if (eq >= 0) {
                        value = name.substring(eq + 1);
                        name = name.substring(0, eq);
                    }
                    if ("env".equals(prefix)
                            && "split-string".equals(name)) {
                        String body = value != null ? value
                                : j + 1 < tokens.length
                                        ? unquote(tokens[j + 1]) : null;
                        if (body == null)
                            return "env -S/--split-string 缺少命令";
                        return shellBlockReason(body, workspace,
                                depth + 1,
                                effectiveTape(tokens, j, inheritedTape));
                    }
                    // runuser --user 已给用户，后续是命令不是操作数
                    if ("runuser".equals(prefix) && "user".equals(name))
                        operandSkipped = true;
                    // flock/runuser --command <body> 内层递归（L1）
                    if (("flock".equals(prefix)
                            || "runuser".equals(prefix))
                            && ("command".equals(name)
                            || "session-command".equals(name))) {
                        String body = value != null ? value
                                : j + 1 < tokens.length
                                        ? unquote(tokens[j + 1]) : null;
                        if (body == null)
                            return prefix + " --command 缺少命令";
                        return shellBlockReason(body, workspace,
                                depth + 1,
                                effectiveTape(tokens, j, inheritedTape));
                    }
                    j++;
                    if (value == null && Arrays.asList("unset", "chdir",
                            "user", "group", "adjustment", "signal",
                            "kill-after", "output", "input", "error",
                            "arg-file", "delimiter", "eof", "replace",
                            "max-lines", "max-args", "max-procs",
                            "max-chars", "shell",
                            // v4.2.11 L1 前缀长选项带参名
                            "userspec", "groups", "target", "setuid",
                            "setgid", "map-user", "map-users", "map-group",
                            "map-groups", "reuid", "regid", "securebits",
                            "bounding-set", "inh-caps", "ambient-caps",
                            "interval", "timeout", "conflict-exit-code",
                            "class", "classdata", "pid",
                            "whitelist-environment", "cpu-list").contains(name)
                            && j < tokens.length) j++;
                    continue;
                }
                if (o.startsWith("-") && o.length() > 1) {
                    // runuser -u 已给用户，后续是命令不是 user 操作数
                    if ("runuser".equals(prefix) && o.matches("-[a-zA-Z]*u.*"))
                        operandSkipped = true;
                    // flock <file> -c <body> / runuser <user> -c <body>
                    // 内层递归（v4.2.11 L1，旧判定当命令名漏放）
                    if (("flock".equals(prefix)
                            || "runuser".equals(prefix))
                            && "-c".equals(o)) {
                        String body = j + 1 < tokens.length
                                ? unquote(tokens[j + 1]) : null;
                        if (body == null)
                            return prefix + " -c 缺少命令";
                        return shellBlockReason(body, workspace,
                                depth + 1,
                                effectiveTape(tokens, j, inheritedTape));
                    }
                    if ("env".equals(prefix)) {
                        int sAt = o.indexOf('S', 1);
                        if (sAt > 0) {
                            String body = sAt + 1 < o.length()
                                    ? o.substring(sAt + 1)
                                    : j + 1 < tokens.length
                                            ? unquote(tokens[j + 1])
                                            : null;
                            if (body == null)
                                return "env -S 缺少命令";
                            return shellBlockReason(body, workspace,
                                    depth + 1,
                                    effectiveTape(tokens, j, inheritedTape));
                        }
                    }
                    boolean[] skipNext = new boolean[1];
                    shortClusterWrite(o, prefixArgChars(prefix), "",
                            skipNext);
                    j += skipNext[0] ? 2 : 1;
                    continue;
                }
                // v4.2.11 L1 带操作数前缀：chroot <root> / flock <file> /
                // runuser <user> 先跳一个操作数再看真命令；taskset 跳
                // CPU mask；watch 引号整串命令递归。旧判定把操作数当
                // 命令名，其后远程 tar 等漏放（前端同口径）。
                if (Arrays.asList("chroot", "flock", "runuser")
                        .contains(prefix) && !operandSkipped) {
                    operandSkipped = true; j++; continue;
                }
                if ("taskset".equals(prefix) && o.matches(
                        "(0[xX][0-9a-fA-F]+|[0-9]+([,-][0-9]+)*)")) {
                    j++; continue;
                }
                if ("watch".equals(prefix) && o.contains(" ")) {
                    return shellBlockReason(o, workspace, depth + 1,
                            effectiveTape(tokens, j, inheritedTape));
                }
                break;
            }
        }
        if (j >= tokens.length)
            return sawSudo ? "前缀无目标命令（交互 shell，注入模式不放行）"
                    : "";
        String base = unquote(tokens[j]).replaceAll("^.*/", "");
        StringBuilder restSb = new StringBuilder();
        for (int i = j + 1; i < tokens.length; i++) {
            if (restSb.length() > 0) restSb.append(' ');
            restSb.append(unquote(tokens[i]));
        }
        String rest = restSb.toString();
        String segNoQuote = noQuotes(seg);
        boolean touchesWs = !workspace.isEmpty() && seg.contains(workspace);
        // .apk/.dex 字样只在引号外算（grep 'x.apk' 的模式不是文件）
        boolean apkLike = APK_LIKE.matcher(segNoQuote).find();
        String lastTok = tokens[tokens.length - 1];
        String shown = seg.length() > 80 ? seg.substring(0, 80) : seg;

        if (base.contains("$"))
            return "变量拼接的命令名（" + shown + "），注入模式不放行";
        if (("pm".equals(base)
                || ("cmd".equals(base) && rest.startsWith("package")))
                && Pattern.compile("\\b(install|uninstall|clear|enable|"
                        + "disable|grant|revoke|set-install|suspend|"
                        + "unsuspend|hide|unhide|set-permission-flags|"
                        + "create-user|remove-user|compile|trim-caches|"
                        + "set-home-activity|reconcile|install-create|"
                        + "install-write|install-commit|install-abandon|"
                        + "set-installer|set-staged-installer|snapshot|"
                        + "rollback)\\b").matcher(rest).find())
            return "pm/cmd package 安装或改包状态命令（" + shown + "）";
        if ("cmd".equals(base) && Pattern.compile(
                "^appops\\s+(set|reset)\\b"
                + "|^deviceidle\\s+(whitelist\\s*[+-]|enable|disable"
                + "|force-idle|unforce|step)\\b"
                + "|^wifi\\s+set-|^power\\b|^statusbar\\b"
                + "|^notification\\s+post\\b"
                + "|^role\\s+(add|remove|clear)\\b"
                + "|^clipboard\\b|^input\\b|^activity\\b|^window\\b"
                + "|^display\\b|^thermalservice\\b"
                + "|^jobscheduler\\s+(schedule|trigger|cancel)\\b"
                + "|^alarm\\s+set\\b|^settings\\b")
                .matcher(rest).find())
            return "cmd 改系统/应用状态命令（" + shown + "）";
        if ("content".equals(base) && Pattern.compile(
                "^(insert|update|delete|call)\\b").matcher(rest).find())
            return "content 写数据命令（" + shown + "）";
        if ("am".equals(base) && Pattern.compile(
                "^(broadcast|startservice|start-foreground-service"
                + "|instrument|send-trim-memory|profile|dumpheap"
                + "|set-debug-app|clear-debug-app|monitor"
                + "|track-associations|to-uri|to-intent-uri"
                + "|switch-user|start-user|stop-user)\\b")
                .matcher(rest).find())
            return "am 广播/服务/调试等改状态命令（注入模式只放行 "
                    + "force-stop/kill/start）（" + shown + "）";
        if (Arrays.asList("rm", "mv", "cp", "rsync", "install", "ln",
                "shred").contains(base)) {
            // 解析操作数与目标目录选项：cp -t <ws> src 的目标是 -t 的
            // 参数而不是最后一个 token（旧判定看 lastTok 会被绕过）；
            // --target-directory[=]DIR、-tDIR、组合短选项 -rt DIR 同理。
            // 输入重定向 < file 不是目标，不能拿它当临时路径放行。
            List<String> operands = new ArrayList<String>();
            String targetDir = null;
            boolean endOpts = false;
            for (int i = j + 1; i < tokens.length; i++) {
                String t = unquote(tokens[i]);
                if (!endOpts && "--".equals(t)) { endOpts = true; continue; }
                if (!endOpts && "<".equals(t)) { i++; continue; }
                if (!endOpts && t.startsWith("<")) continue;
                if (!endOpts && t.length() > 1 && t.startsWith("-")
                        && !"-".equals(t)) {
                    boolean gnuTarget = Arrays.asList("cp", "mv",
                            "install", "ln").contains(base);
                    if (gnuTarget && t.startsWith("--target-directory")) {
                        int eq = t.indexOf('=');
                        if (eq >= 0) targetDir = t.substring(eq + 1);
                        else if (i + 1 < tokens.length)
                            targetDir = unquote(tokens[++i]);
                        continue;
                    }
                    if (gnuTarget && t.matches("-[a-zA-Z]*t.*")) {
                        int ti = t.indexOf('t');
                        if (ti + 1 < t.length()) targetDir = t.substring(ti + 1);
                        else if (i + 1 < tokens.length)
                            targetDir = unquote(tokens[++i]);
                        continue;
                    }
                    // 带参选项跳过参数值，避免把参数当操作数/目标
                    if (Arrays.asList("-m", "-o", "-g", "-S", "-e",
                            "--mode", "--owner", "--group", "--suffix",
                            "--rsh", "--exclude", "--include").contains(t)
                            && i + 1 < tokens.length) i++;
                    continue;
                }
                operands.add(t);
            }
            if (operands.isEmpty() && targetDir == null)
                return base + " 无显式目标（目标来自管道/xargs，注入模式不放行）";
            if ("rm".equals(base) || "shred".equals(base)) {
                // 每个操作数都是删除目标，逐个判（不能只看最后一个）
                for (String opnd : operands) {
                    if (!tmpOnly(opnd))
                        return base + " 删除非临时路径（" + opnd
                                + "，注入模式只允许删 /tmp 或 /data/local/tmp）";
                }
                return "";
            }
            String dest = targetDir != null ? targetDir
                    : (operands.isEmpty() ? ""
                            : operands.get(operands.size() - 1));
            List<String> sources = new ArrayList<String>(operands);
            if (targetDir == null && !sources.isEmpty())
                sources.remove(sources.size() - 1);
            boolean destTmp = tmpOnly(dest);
            boolean destWs = !workspace.isEmpty()
                    && dest.contains(workspace);
            if ("cp".equals(base) || "rsync".equals(base)) {
                // 读工作区写临时目录是只读分析；目标在工作区/非临时拦
                if (destTmp && !destWs) return "";
                return base + " 写非临时路径（目标 " + dest
                        + "，注入模式只允许写 /tmp 或 /data/local/tmp）";
            }
            // mv/install/ln：源或目标触及工作区/APK 都拦，目标须临时
            if (touchesWs || apkLike)
                return base + " 触及工作区/APK 文件（" + shown + "）";
            if (wsContext[0] && ("mv".equals(base)
                    || "install".equals(base) || "ln".equals(base))) {
                for (String srcOp : sources) {
                    if (srcOp.contains("$") || !srcOp.startsWith("/"))
                        return base + " 在 cd/for 工作区上下文中用相对/"
                                + "变量源（" + srcOp + "），注入模式不放行";
                }
            }
            if (!destTmp)
                return base + " 写非临时路径（目标 " + dest
                        + "，注入模式只允许写 /tmp 或 /data/local/tmp）";
            return "";
        }
        if (Arrays.asList("mkdir", "touch", "rmdir", "chmod", "chown",
                "chattr").contains(base)) {
            if (touchesWs || apkLike || !tmpOnly(lastTok))
                return base + " 修改文件/权限（注入模式只允许临时目录）";
            return "";
        }
        if ("find".equals(base) && Pattern.compile(
                "\\s-(delete|exec|execdir|ok|okdir|fprint0|fprintf|fprint|fls)\\b")
                .matcher(segNoQuote).find())
            return "find -delete/-exec/-fprint 写文件或执行命令（" + shown + "）";
        if ("sed".equals(base)) {
            return sedBlockReason(tokens, j); // 本段已完整判定，不再走 touchesWs 兜底
        }
        if (Arrays.asList("awk", "gawk", "mawk", "nawk").contains(base)) {
            return awkBlockReason(tokens, j); // 本段已完整判定，不再走 touchesWs 兜底
        }
        if (Arrays.asList("perl", "ruby").contains(base)
                && optionWrite(tokens, j + 1, "IMmrEK", "i", "in-place"))
            return base + " -i/--in-place 原地改文件";
        if ("dd".equals(base) && Pattern.compile("\\bof=").matcher(rest).find())
            return "dd 写文件（of=）";
        if ("tee".equals(base)) {
            // 逐个目标判：tee /dev/null <ws>/file 同样写工作区，
            // 不能因为参数里出现 /dev/null 就放行
            for (int i = j + 1; i < tokens.length; i++) {
                String t = unquote(tokens[i]);
                if (t.startsWith("-")) continue;
                if (!"/dev/null".equals(t))
                    return "tee 写文件（" + t + "）";
            }
            return "";
        }
        if ("truncate".equals(base)) return "truncate 改文件大小";
        if ("logcat".equals(base)
                && optionWrite(tokens, j + 1, "bnrtTve", "f", "file"))
            return "logcat -f/--file 写文件";
        if ("sort".equals(base)
                && optionWrite(tokens, j + 1, "ktST", "o", "output",
                        "compress-program"))
            return "sort -o/--output 写文件";
        if ("uniq".equals(base)) {
            // uniq [选项] [输入 [输出]]：第二个操作数是输出文件
            List<String> operands = new ArrayList<String>();
            boolean[] skipNext = new boolean[1];
            boolean endOpts = false;
            for (int i = j + 1; i < tokens.length; i++) {
                String t = unquote(tokens[i]);
                if (!endOpts && "--".equals(t)) { endOpts = true; continue; }
                if (!endOpts && t.startsWith("-") && t.length() > 1
                        && !"-".equals(t)) {
                    shortClusterWrite(t, "fsw", "", skipNext);
                    if (skipNext[0]) i++;
                    continue;
                }
                operands.add(t);
            }
            if (operands.size() > 1
                    && !"/dev/null".equals(operands.get(1)))
                return "uniq 输出文件写文件（" + operands.get(1) + "）";
        }
        if ("xxd".equals(base)) {
            // xxd [选项] [输入 [输出]]：第二个操作数是输出文件
            List<String> operands = new ArrayList<String>();
            boolean[] skipNext = new boolean[1];
            boolean endOpts = false;
            for (int i = j + 1; i < tokens.length; i++) {
                String t = unquote(tokens[i]);
                if (!endOpts && "--".equals(t)) { endOpts = true; continue; }
                if (!endOpts && t.startsWith("-") && t.length() > 1
                        && !"-".equals(t)) {
                    shortClusterWrite(t, "clognsR", "", skipNext); /* -R when 带参 */
                    if (skipNext[0]) i++;
                    continue;
                }
                operands.add(t);
            }
            if (operands.size() > 1
                    && !"/dev/null".equals(operands.get(1))
                    && !"-".equals(operands.get(1)))
                return "xxd 输出文件写文件（" + operands.get(1) + "）";
        }
        if ("date".equals(base)
                && optionWrite(tokens, j + 1, "dru", "s", "set"))
            return "date -s/--set 改系统时间";
        if ("date".equals(base)) {
            // date MMDDhhmm[.ss] 位置参数直接改系统时间（无 -s 也写）
            for (int i = j + 1; i < tokens.length; i++) {
                String t = unquote(tokens[i]);
                if (t.matches("[0-9]{8,12}(\\.[0-9]{1,2})?"))
                    return "date 位置参数改系统时间（" + t + "）";
            }
        }
        if ("unzip".equals(base)
                && !Pattern.compile("(^|\\s)-[a-zA-Z]*[lp]").matcher(rest).find())
            return "unzip 解包写文件（只读请用 unzip -l/-p）";
        if ("tar".equals(base)) {
            return tarBlockReason(tokens, j,
                    effectiveTape(tokens, j, inheritedTape)); // 本段已完整判定，不再走 touchesWs 兜底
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
        if ("curl".equals(base)
                && optionWrite(tokens, j + 1, "bcCdDeEFHKmQrTuUwXxYy",
                        "oOJ", "output", "remote-name", "output-dir",
                        "remote-header-name"))
            return "curl 下载写文件";
        if ("wget".equals(base)
                && !Pattern.compile("(-O\\s*-|--output-document[= ]-)")
                        .matcher(rest).find())
            return "wget 下载写文件";
        if (Arrays.asList("openssl", "gpg").contains(base)
                && Pattern.compile("(^|\\s)(-out|-o|--output)\\b")
                        .matcher(rest).find())
            return base + " 写文件输出";
        if (isInterpreter(base)) {
            return interpreterBlockReason(base, tokens, j, seg); // 本段已完整判定，不再走 touchesWs 兜底
        }
        if (Arrays.asList("sh", "bash", "ash", "su", "dash", "mksh",
                        "ksh", "zsh", "fish", "csh", "tcsh")
                        .contains(base)) {
            return shellInterpreterBlockReason(base, tokens, j,
                    workspace, depth,
                    effectiveTape(tokens, j, inheritedTape));
        }
        if (".".equals(base) || "source".equals(base))
            return "source 执行脚本文件（注入模式不放行）";
        if ("settings".equals(base)
                && Pattern.compile("(^|\\s)(put|delete|reset)\\b")
                        .matcher(rest).find())
            return "settings put/delete/reset 改系统设置";
        if (Arrays.asList("setprop", "mount", "reboot", "svc",
                "setenforce", "iptables", "dpm", "locksettings")
                .contains(base))
            return base + " 改系统状态";
        if ("eval".equals(base)) {
            String r = shellBlockReason(stripQuotes(rest), workspace,
                    depth + 1,
                    effectiveTape(tokens, j, inheritedTape));
            if (!r.isEmpty()) return r;
            return "eval 执行拼接命令（注入模式不放行）";
        }
        if (touchesWs && !READONLY_WS.contains(base))
            return base + " 触及工作区且不在只读名单";
        return "";
    }
}

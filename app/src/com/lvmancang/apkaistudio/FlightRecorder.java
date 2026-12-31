package com.lvmancang.apkaistudio;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 闪退飞行记录（v4.4.25，v4.4.26 修强停误报/导出脱敏/渲染重启）：进程存活期间持续把操作/内存/异常落盘，
 * 崩溃/OOM/被系统杀后下次启动可导出。纯 java.io，桌面可测。
 *
 * 设计要点（针对大任务闪退、事后无据）：
 * - 每条记录直接 write 到内核（无用户态缓冲），进程被杀不丢已写行；
 *   崩溃标记额外 fsync。只靠崩溃时才写日志的方案在 OOM/被杀时
 *   根本没机会执行，所以必须事前持续落盘。
 * - 会话文件 flight-<sessionId>-<段号>.log，单段 1MB 滚动，
 *   目录总量上限 8MB、保留最近 4 个会话，旧的自动清，不涨爆存储。
 * - 正常退出写 SESSION_CLEAN_END；下次启动发现上个会话没有该标记
 *   即判定异常退出（崩溃/OOM/被杀/强停），提示导出。
 * - 落盘前统一脱敏：API Key/Bearer/token/password 等一律打码，
 *   记录要发给别人排查，不能把密钥带出去。
 */
final class FlightRecorder {
    static final long SEGMENT_MAX = 1024L * 1024L;
    static final long TOTAL_MAX = 8L * 1024L * 1024L;
    static final int KEEP_SESSIONS = 4;
    static final String CLEAN_MARK = "SESSION_CLEAN_END";
    static final int LINE_MAX = 6000;

    private final File dir;
    private final String sessionId;
    private final long startMs;
    private FileOutputStream out;
    private File curFile;
    private int segment;
    private long segmentBytes;
    private boolean closed;

    FlightRecorder(File dir, String sessionId) {
        this.dir = dir;
        this.sessionId = sessionId;
        this.startMs = System.currentTimeMillis();
    }

    String sessionId() { return sessionId; }
    File dir() { return dir; }

    synchronized boolean open() {
        try {
            if (!dir.isDirectory() && !dir.mkdirs()) return false;
            pruneOldSessions();
            segment = 0;
            openSegment();
            return out != null;
        } catch (Exception e) {
            return false;
        }
    }

    private void openSegment() throws Exception {
        curFile = new File(dir, "flight-" + sessionId + "-"
                + String.format(Locale.US, "%03d", segment) + ".log");
        out = new FileOutputStream(curFile, true);
        segmentBytes = curFile.length();
    }

    /** 追加一条记录；失败静默（记录器绝不能拖垮主流程）。 */
    synchronized void log(String cat, String msg) {
        if (closed || out == null) return;
        try {
            String line = stamp() + " [" + cat + "] "
                    + redact(truncate(msg, LINE_MAX)) + "\n";
            byte[] b = line.getBytes("UTF-8");
            if (segmentBytes > 0 && segmentBytes + b.length > SEGMENT_MAX) {
                try { out.close(); } catch (Exception ignored) {}
                segment++;
                openSegment();
                pruneTotal();
            }
            out.write(b);
            out.flush();
            segmentBytes += b.length;
        } catch (Exception ignored) {}
    }

    /** 崩溃/关键标记：写完 fsync，尽量保证落盘。 */
    synchronized void logSync(String cat, String msg) {
        log(cat, msg);
        try { if (out != null) out.getFD().sync(); }
        catch (Exception ignored) {}
    }

    synchronized void closeClean() {
        if (closed) return;
        logSync("SESSION", CLEAN_MARK);
        closed = true;
        try { if (out != null) out.close(); } catch (Exception ignored) {}
        out = null;
    }

    /** 关文件但不写正常退出标记（渲染进程崩溃重启等异常路径）：
     *  下次启动仍能判定上个会话异常，CRASH 记录不被误判正常吞掉。 */
    synchronized void closeWithoutClean(String why) {
        if (closed) return;
        logSync("SESSION", "SESSION_END_ABNORMAL " + why);
        closed = true;
        try { if (out != null) out.close(); } catch (Exception ignored) {}
        out = null;
    }

    private String stamp() {
        String t = new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)
                .format(new Date());
        return t + " +" + (System.currentTimeMillis() - startMs) + "ms";
    }

    // ---- 脱敏（v5.4.0 补：JSON 引号键/嵌套、Cookie/Set-Cookie 整值、
    // x-sign/x-sid/session、URL 参数扩围；大小写不敏感）----
    private static final Pattern P_COOKIE = Pattern.compile(
            "(?i)(\"?set-cookie\"?|\"?cookie\"?)(\\s*[:=]\\s*\"?)[^\\r\\n\"]+");
    private static final Pattern P_KV = Pattern.compile(
            "(?i)(\"?)(api[_-]?key|apikey|authorization|access[_-]?token"
            + "|refresh[_-]?token|token|password|passwd|secret|bearer"
            + "|x-sign|x-sid|session)(\"?)(\\s*[:=]\\s*|\\s+)(\"?)([^\\s,;&\"'\\]}]+)");
    private static final Pattern P_SK = Pattern.compile(
            "(?i)\\b(sk|ghp|gho|github_pat|xox[baprs])[-_][A-Za-z0-9_\\-]{8,}");
    private static final Pattern P_URLQ = Pattern.compile(
            "(?i)([?&](?:key|token|api[_-]?key|apikey|password|passwd"
            + "|secret|access[_-]?token|refresh[_-]?token|session"
            + "|x-sign|x-sid|authorization|cookie)=)"
            + "[^&\\s\"']+");

    private static final Pattern P_BEARER = Pattern.compile(
            "(?i)\\bBearer\\s+[^\\s,;\"'\\]}]+");
    private static final Pattern P_USERINFO = Pattern.compile(
            "(?i)([a-z][a-z0-9+.-]*://)[^/\\s@\"']+@");

    static String redact(String s) {
        if (s == null) return "";
        // Bearer 先行：否则 Authorization: Bearer xxx 只打码 Bearer 一词漏令牌
        s = P_BEARER.matcher(s).replaceAll("Bearer ***");
        s = P_COOKIE.matcher(s).replaceAll("$1$2***");
        s = P_KV.matcher(s).replaceAll("$1$2$3$4$5***");
        s = P_SK.matcher(s).replaceAll("$1-***");
        s = P_URLQ.matcher(s).replaceAll("$1***");
        s = P_USERINFO.matcher(s).replaceAll("$1***@");
        // v5.6.0 StabilityGuard 接入生产路径作第二道脱敏
        return StabilityGuard.scrubLog(s);
    }

    static String truncate(String s, int max) {
        if (s == null) return "";
        if (s.length() <= max) return s;
        return s.substring(0, max) + "…(截断,原长" + s.length() + ")";
    }

    /** 堆栈转文本，限帧数防刷屏。 */
    static String stackText(Throwable t, int maxFrames) {
        if (t == null) return "";
        StringBuilder sb = new StringBuilder();
        Throwable cur = t;
        int depth = 0;
        while (cur != null && depth < 4) {
            sb.append(depth == 0 ? "" : "Caused by: ")
              .append(cur.getClass().getName())
              .append(": ").append(String.valueOf(cur.getMessage()))
              .append('\n');
            StackTraceElement[] st = cur.getStackTrace();
            int n = Math.min(st.length, maxFrames);
            for (int i = 0; i < n; i++)
                sb.append("    at ").append(st[i]).append('\n');
            if (st.length > n)
                sb.append("    …余 ").append(st.length - n).append(" 帧\n");
            cur = cur.getCause();
            depth++;
        }
        return sb.toString();
    }

    // ---- 会话文件管理 ----
    static boolean isFlightFile(File f) {
        return f != null && f.isFile()
                && f.getName().startsWith("flight-")
                && f.getName().endsWith(".log");
    }

    static String sessionOf(File f) {
        String n = f.getName();
        // flight-<sessionId>-<段号>.log，sessionId 本身含 '-'，从尾剥段号
        int dot = n.lastIndexOf('.');
        int dash = n.lastIndexOf('-', dot);
        if (dash <= 7) return n;
        return n.substring(7, dash);
    }

    static List<File> flightFiles(File dir) {
        List<File> out = new ArrayList<File>();
        File[] fs = dir == null ? null : dir.listFiles();
        if (fs != null)
            for (File f : fs) if (isFlightFile(f)) out.add(f);
        out.sort(new Comparator<File>() {
            public int compare(File a, File b) {
                return a.getName().compareTo(b.getName());
            }
        });
        return out;
    }

    static List<String> sessionIds(File dir) {
        List<String> ids = new ArrayList<String>();
        for (File f : flightFiles(dir)) {
            String id = sessionOf(f);
            if (!ids.contains(id)) ids.add(id);
        }
        return ids;
    }

    private void pruneOldSessions() {
        List<String> ids = sessionIds(dir);
        // 保留最近 KEEP_SESSIONS-1 个旧会话（给本次留位），更旧删
        int remove = ids.size() - (KEEP_SESSIONS - 1);
        for (int i = 0; i < remove; i++) deleteSession(dir, ids.get(i));
        pruneTotal();
    }

    private void pruneTotal() {
        List<File> fs = flightFiles(dir);
        long total = 0;
        for (File f : fs) total += f.length();
        for (File f : fs) {
            if (total <= TOTAL_MAX) break;
            if (curFile != null
                    && f.getName().equals(curFile.getName())) continue;
            long len = f.length();
            if (f.delete()) total -= len;
        }
    }

    static int deleteSession(File dir, String sessionId) {
        int n = 0;
        for (File f : flightFiles(dir))
            if (sessionOf(f).equals(sessionId) && f.delete()) n++;
        return n;
    }

    /** 清空除当前会话外的全部记录，返回删除文件数。 */
    int clearOld() {
        int n = 0;
        for (String id : sessionIds(dir))
            if (!id.equals(sessionId)) n += deleteSession(dir, id);
        return n;
    }

    static String tail(File f, int maxBytes) {
        if (f == null || !f.isFile()) return "";
        FileInputStream in = null;
        try {
            long len = f.length();
            long skip = Math.max(0, len - maxBytes);
            in = new FileInputStream(f);
            long skipped = 0;
            while (skipped < skip) {
                long s = in.skip(skip - skipped);
                if (s <= 0) break;
                skipped += s;
            }
            byte[] buf = new byte[(int) Math.min(maxBytes, len)];
            int off = 0, r;
            while (off < buf.length
                    && (r = in.read(buf, off, buf.length - off)) > 0)
                off += r;
            String s = new String(buf, 0, off, "UTF-8");
            if (skip > 0) {
                int nl = s.indexOf('\n');
                if (nl >= 0) s = s.substring(nl + 1);
                s = "…(前部省略)\n" + s;
            }
            return s;
        } catch (Exception e) {
            return "(读取失败: " + e.getMessage() + ")";
        } finally {
            try { if (in != null) in.close(); } catch (Exception ignored) {}
        }
    }

    /**
     * 上个会话是否异常退出：最近一个非当前会话的最后一段尾部
     * 没有 CLEAN_MARK 即异常。返回摘要（含尾部记录），正常/无记录返回 null。
     */
    static String previousAbnormal(File dir, String currentSessionId) {
        return previousAbnormal(dir, currentSessionId, -1, 0L);
    }

    /** 用户强停/请求退出/应用自退不是闪退：系统退出原因与上个会话
     *  时间对得上时不误报异常（强停本就没机会写正常退出标记）。
     *  原因时间明显早于上个会话最后记录（旧退出）不拿来掩盖本次。 */
    static boolean isUserExitReason(int reason) {
        return reason == 1 || reason == 10 || reason == 11;
    }

    static String previousAbnormal(File dir, String currentSessionId,
                                   int latestExitReason,
                                   long latestExitTsMs) {
        List<String> ids = sessionIds(dir);
        String prev = null;
        for (String id : ids)
            if (!id.equals(currentSessionId)) prev = id;
        if (prev == null) return null;
        List<File> segs = new ArrayList<File>();
        long bytes = 0;
        for (File f : flightFiles(dir))
            if (sessionOf(f).equals(prev)) { segs.add(f); bytes += f.length(); }
        if (segs.isEmpty()) return null;
        File last = segs.get(segs.size() - 1);
        String tailText = tail(last, 16384);
        if (tailText.contains(CLEAN_MARK)) return null;
        if (isUserExitReason(latestExitReason)
                && latestExitTsMs >= last.lastModified() - 5000L)
            return null;
        String when = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
                .format(new Date(last.lastModified()));
        return "上次会话 " + prev + " 异常退出（无正常退出标记"
                + (latestExitReason >= 0
                    ? "，系统原因=" + exitReasonName(latestExitReason)
                    : "")
                + "，最后记录 " + when + "，共 " + bytes + " 字节）";
    }

    /**
     * 导出文本：头部说明 + 最近两个会话（上次+本次）尾部。
     * 每会话上限 512KB，分享出去的 txt 不至于过大。
     */
    static String buildExport(File dir, String currentSessionId,
                              String header) {
        StringBuilder sb = new StringBuilder();
        sb.append(header == null ? "" : header).append('\n');
        List<String> ids = sessionIds(dir);
        int from = Math.max(0, ids.size() - 2);
        for (int i = from; i < ids.size(); i++) {
            String id = ids.get(i);
            sb.append("\n===== 会话 ").append(id)
              .append(id.equals(currentSessionId) ? "（本次）" : "（上次）")
              .append(" =====\n");
            List<File> segs = new ArrayList<File>();
            for (File f : flightFiles(dir))
                if (sessionOf(f).equals(id)) segs.add(f);
            int budget = 512 * 1024;
            // 从最后一段往前取，保尾部（闪退前）完整
            List<String> parts = new ArrayList<String>();
            for (int k = segs.size() - 1; k >= 0 && budget > 0; k--) {
                String t = tail(segs.get(k), budget);
                parts.add(0, t);
                budget -= t.length();
            }
            for (String p : parts) sb.append(p);
            if (!sb.toString().endsWith("\n")) sb.append('\n');
        }
        // 导出兜底脱敏：header 里的 logcat 尾部/退出描述是未脱敏来源，
        // 飞行记录行落盘时已脱敏，再过一遍不伤正常内容
        return redact(sb.toString());
    }

    static long totalBytes(File dir) {
        long t = 0;
        for (File f : flightFiles(dir)) t += f.length();
        return t;
    }

    /** ApplicationExitInfo reason 码 -> 中文（API 30+，值与系统常量一致）。 */
    static String exitReasonName(int reason) {
        switch (reason) {
            case 0: return "未知";
            case 1: return "应用自退";
            case 2: return "被信号杀死";
            case 3: return "内存不足被系统杀(LOW_MEMORY)";
            case 4: return "Java崩溃(CRASH)";
            case 5: return "Native崩溃(CRASH_NATIVE)";
            case 6: return "ANR无响应";
            case 7: return "初始化失败";
            case 8: return "权限变更";
            case 9: return "资源占用过高被杀";
            case 10: return "用户请求退出";
            case 11: return "用户强停";
            case 12: return "依赖进程死亡";
            case 13: return "其他";
            case 14: return "权限变更被杀";
            case 15: return "包被移除";
            case 16: return "包更新重装(PACKAGE UPDATED)";
            default: return "其他(" + reason + ")";
        }
    }

    static boolean isAbnormalExitReason(int reason) {
        return reason == 2 || reason == 3 || reason == 4 || reason == 5
                || reason == 6 || reason == 7 || reason == 9 || reason == 12;
    }
}

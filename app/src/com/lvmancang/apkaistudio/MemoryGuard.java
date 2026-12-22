package com.lvmancang.apkaistudio;

/** 内存守卫纯逻辑（桌面可测）：大包分析前按堆压力降载，避免 OOM 闪退。
 *  不宣称根因已证；只提供可验证的阈值判定，调用方据此清缓存/拒绝
 *  整份驻留路径并明示，而不是让进程被系统杀掉中断任务。 */
public final class MemoryGuard {
    private MemoryGuard() {}
    /** 堆使用率 >=85% 视为高压。max<=0（未知）不误判高压。 */
    public static boolean heapPressure(long usedBytes, long maxBytes) {
        if (maxBytes <= 0 || usedBytes < 0) return false;
        return usedBytes * 100 >= maxBytes * 85;
    }
    /** 整份读入 incomingBytes 是否安全：要求读入后仍留 15% 堆余量，
     *  且单份不超过堆上限一半（大 dex/arsc 整份驻留的硬门）。 */
    public static boolean canHoldWhole(long usedBytes, long maxBytes,
                                       long incomingBytes) {
        if (incomingBytes < 0) return false;
        if (maxBytes <= 0) return incomingBytes <= 64L * 1024 * 1024;
        if (incomingBytes > maxBytes / 2) return false;
        long headroom = maxBytes - Math.max(0, usedBytes);
        return incomingBytes * 100 <= headroom * 85;
    }
    /** 堆使用率 >=92% 临界：再建大索引大概率 OOM 闪退，应明示拒绝。 */
    public static boolean heapCritical(long usedBytes, long maxBytes) {
        if (maxBytes <= 0 || usedBytes < 0) return false;
        return usedBytes * 100 >= maxBytes * 92;
    }
    /** WebView 单条回调上限 200KB 字符：超限截断并明示原长，
     *  防大工具输出整串进 WebView 高频重绘/OOM。 */
    public static final int WEBVIEW_MAX_CHARS = 200 * 1024;
    /** 编辑器/分段读单段字节上限 64KB：JSON 转义后仍远低于桥回调上限，
     *  避免 200KB 段 + 转义超限被桥截断切坏 JSON（v4.4.21 严重 bug）。 */
    public static final int FILE_RANGE_MAX_BYTES = 64 * 1024;
    /** 纯文本截断标记：前端据此识别旧内容被截断、diff 不可比。 */
    public static final String TRUNCATE_MARKER = "已截断至 " + WEBVIEW_MAX_CHARS + " 字防 WebView OOM";
    public static boolean isTruncatedForWebView(String s) {
        return s != null && s.contains(TRUNCATE_MARKER);
    }
    /** 仅用于纯文本结果。结构化 JSON 禁止走这里硬切（会切坏 JSON），
     *  桥层须按条目结构化截断后再序列化。 */
    public static String truncateForWebView(String s) {
        if (s == null || s.length() <= WEBVIEW_MAX_CHARS) return s;
        return s.substring(0, WEBVIEW_MAX_CHARS)
                + "\n…(输出共 " + s.length() + " 字，" + TRUNCATE_MARKER
                + "，完整内容请分块读取)";
    }
    public static long usedHeap() {
        Runtime r = Runtime.getRuntime();
        return r.totalMemory() - r.freeMemory();
    }
    public static long maxHeap() { return Runtime.getRuntime().maxMemory(); }
    /** 明示文案：带实际数字，用户/Agent 能判断是降载拒绝而非假失败。 */
    public static String refuseMessage(String what, long incomingBytes) {
        return "内存守卫拒绝整份驻留 " + what + "（" + incomingBytes
                + " 字节，堆已用 " + usedHeap() + "/" + maxHeap()
                + "）：请改用流式/索引路径或先清理后重试，未执行以防 OOM 闪退";
    }
}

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
    /** 后台桥线程池硬上限：前端只读并行上限 3，核心 4 覆盖并行+
     *  UI/终端预留，突发最多 8 线程，排队上限 64；满时 AbortPolicy
     *  抛 RejectedExecutionException，调用方明示"任务排队已满"，
     *  不再无限建线程（旧 newCachedThreadPool 无上限）。 */
    public static final int POOL_CORE_THREADS = 4;
    public static final int POOL_MAX_THREADS = 8;
    public static final int POOL_QUEUE_CAPACITY = 64;
    public static java.util.concurrent.ThreadPoolExecutor newBoundedPool() {
        final java.util.concurrent.atomic.AtomicInteger seq =
                new java.util.concurrent.atomic.AtomicInteger();
        return new java.util.concurrent.ThreadPoolExecutor(
                POOL_CORE_THREADS, POOL_MAX_THREADS,
                60L, java.util.concurrent.TimeUnit.SECONDS,
                new java.util.concurrent.ArrayBlockingQueue<Runnable>(
                        POOL_QUEUE_CAPACITY),
                new java.util.concurrent.ThreadFactory() {
                    public Thread newThread(Runnable r) {
                        Thread t = new Thread(r, "apkstudio-bridge-"
                                + seq.incrementAndGet());
                        t.setDaemon(true);
                        return t;
                    }
                },
                new java.util.concurrent.ThreadPoolExecutor.AbortPolicy());
    }
    public static long usedHeap() {
        Runtime r = Runtime.getRuntime();
        return r.totalMemory() - r.freeMemory();
    }
    public static long maxHeap() { return Runtime.getRuntime().maxMemory(); }
    /** 建 dex 索引类重型工具：临界堆时必须拒绝（清缓存+GC 后仍临界）。
     *  analyze/search_workspace/dex_search 只清缓存降载后继续走各自
     *  逐文件守卫（可部分结果），不在此列。v5.0.1：smali_export 入口
     *  此前无守卫，索引守卫拒绝又被当"索引不可用"回退整份读 dex
     *  重建第二份索引，492MB/512MB 时把 main 线程顶到 OOM。 */
    public static boolean heavyMustRefuse(String what, long usedBytes,
                                          long maxBytes) {
        if (!heapCritical(usedBytes, maxBytes)) return false;
        return "dex_index".equals(what) || "unified_search".equals(what)
                || "dex_xref".equals(what) || "method_detail".equals(what)
                || "smali_export".equals(what) || "smali_patch".equals(what)
                || "smali_patch_dexlib2".equals(what)
                || "jadx_decompile".equals(what)
                || "dexkit_query".equals(what)
                || "dex_context".equals(what)
                || "capture_locate".equals(what)
                || "apk_deep_analysis".equals(what)
                || "compare_apk".equals(what);
    }
    /** 守卫拒绝统一前缀：调用方据此识别"守卫拒绝"与普通索引失败，
     *  守卫拒绝绝不回退逐 dex 整份试探（那正是要防的 OOM 路径）。 */
    public static final String GUARD_REFUSAL_PREFIX = "内存守卫：";
    public static boolean isGuardRefusal(String msg) {
        return msg != null && msg.startsWith(GUARD_REFUSAL_PREFIX);
    }
    public static String heavyRefuseMessage(String what, long usedBytes,
                                            long maxBytes) {
        return GUARD_REFUSAL_PREFIX + "堆已用 " + usedBytes + "/" + maxBytes
                + "（已清 dex 索引缓存并 GC 仍临界），暂不执行重型工具 "
                + what + " 以防 OOM 闪退；未执行、未回退整份读 dex，"
                + "请等任务停下/关掉其他应用或重开 App 释放堆后重试";
    }
    /** dex 索引缓存常驻估算上限：超限只用不留（租约释放即关），
     *  防单条目缓存本身长期占住大半堆（v5.0.1 retained 修复）。 */
    public static final long DEX_CACHE_MAX_RETAINED_BYTES =
            128L * 1024 * 1024;
    public static boolean shouldRetainDexCache(long usedBytes, long maxBytes,
                                               long estimatedBytes) {
        if (estimatedBytes > DEX_CACHE_MAX_RETAINED_BYTES) return false;
        return !heapPressure(usedBytes, maxBytes);
    }
    /** 明示文案：带实际数字，用户/Agent 能判断是降载拒绝而非假失败。 */
    public static String refuseMessage(String what, long incomingBytes) {
        return "内存守卫拒绝整份驻留 " + what + "（" + incomingBytes
                + " 字节，堆已用 " + usedHeap() + "/" + maxHeap()
                + "）：请改用流式/索引路径或先清理后重试，未执行以防 OOM 闪退";
    }
}

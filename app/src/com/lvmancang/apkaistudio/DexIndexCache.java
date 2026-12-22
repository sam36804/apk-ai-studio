package com.lvmancang.apkaistudio;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;

/**
 * DexIndex 单条目哈希缓存（纯逻辑，桌面可测）。
 *
 * 大 APK 每次 dex_index/dex_xref/method_detail 都读入全部 dex 重建
 * 索引，既慢又容易 OOM。调用方先流式算文件内容哈希（不把 dex 读进
 * 内存），哈希相同直接复用已建索引；哈希不同先清掉旧索引再建新的，
 * 避免新旧两份索引同时占内存。只缓存一份：多工作区来回切换会重建，
 * 但内存上限可控，不让缓存本身把大 APK 顶爆。
 *
 * 并发纪律（竞态修复）：
 * - 加载不在锁内执行：旧实现 synchronized get 全程持锁加载，
 *   等待者连中断都响应不了（取消工具时线程卡在 monitor 上），
 *   clear() 也被堵到加载结束才生效、随后又被刚加载的结果覆盖。
 * - 同一时刻只允许一个加载（避免两份大索引同时存活 OOM），
 *   其余调用方在锁上 wait 等待（可中断，取消能立即退出）；
 *   加载完成后同键直接复用，不同键再轮流加载。
 * - clear() 递增代次：清除前开始的加载完成后不回填缓存
 *   （结果仍返回给它自己的调用方，那是它请求的内容），
 *   不把已被清除的旧索引复活。
 *
 * 加载抛任何 Throwable（含 OutOfMemoryError 等 Error）都不缓存、
 * 原样上抛，由桥层捕获后回调错误，绝不吞掉让调用方等超时。
 */
public final class DexIndexCache<T> {
    public interface Loader<T> {
        T load() throws Throwable;
    }

    /** 租约：持有期间淘汰/clear 不会 close 底层文件窗口；用完 close 释放。 */
    public final class Lease implements AutoCloseable {
        private T leased;
        private Lease(T v) { leased = v; }
        public T get() { return leased; }
        public void close() {
            T v;
            synchronized (DexIndexCache.this) {
                v = leased; leased = null;
                if (v == null) return;
                if (v == value && !retired) {
                    if (refs > 0) refs--;
                    return;
                }
                Integer n = retiredRefs.get(v);
                if (n != null) {
                    if (n.intValue() <= 1) retiredRefs.remove(v);
                    else { retiredRefs.put(v, n.intValue() - 1); return; }
                }
            }
            closeQuietly(v);
        }
    }
    private static void closeQuietly(Object v) {
        if (v instanceof AutoCloseable) {
            try { ((AutoCloseable) v).close(); } catch (Throwable ignored) {}
        }
    }
    /** 退役当前值：无租约立即 close，有租约等最后释放。调用方持锁。 */
    private void retireCurrentLocked() {
        if (value == null) return;
        T old = value; value = null; key = null;
        if (refs > 0) retiredRefs.put(old, refs);
        else closeQuietly(old);
        refs = 0; retired = false;
    }

    private String key;
    private T value;
    /** 当前缓存条目租约引用数；淘汰/clear 时 >0 只标记退役，最后释放才 close。 */
    private int refs;
    private boolean retired;
    /** 已退役但仍有租约的旧值（释放到 0 时 close 并移除）。 */
    private final java.util.Map<T,Integer> retiredRefs =
            new java.util.IdentityHashMap<T,Integer>();
    private int hits;
    private int misses;
    /** 正在加载的键；null 表示无人加载。 */
    private String loadingKey;
    private Thread loadingThread;
    /** clear 代次：加载开始时记下，完成时变了就不回填。 */
    private long generation;

    /** 取租约；未命中同步加载（并发同键只建一次，其余可中断等待复用）。 */
    public Lease acquire(String cacheKey, Loader<T> loader) throws Throwable {
        if (cacheKey == null || cacheKey.isEmpty())
            throw new IllegalArgumentException("dex cache key empty");
        long gen;
        synchronized (this) {
            while (true) {
                if (value != null && cacheKey.equals(key)) {
                    hits++; refs++;
                    return new Lease(value);
                }
                if (loadingKey == null) break;
                if (loadingThread == Thread.currentThread())
                    throw new IllegalStateException(
                            "dex index loader reentered cache.get");
                wait();
            }
            misses++;
            // 先退役旧索引再建新的：无租约立即 close 文件窗口释放 fd，
            // 有租约只标记退役不关正在用的窗口（旧版淘汰不 close 泄漏 fd）。
            retireCurrentLocked();
            loadingKey = cacheKey;
            loadingThread = Thread.currentThread();
            gen = generation;
        }
        T loaded;
        try {
            loaded = loader.load();
        } catch (Throwable e) {
            synchronized (this) {
                loadingKey = null; loadingThread = null; notifyAll();
            }
            throw e;
        }
        if (loaded == null) {
            synchronized (this) {
                loadingKey = null; loadingThread = null; notifyAll();
            }
            throw new IllegalStateException("dex index loader returned null");
        }
        synchronized (this) {
            loadingKey = null; loadingThread = null;
            if (gen == generation) {
                key = cacheKey; value = loaded; refs = 1; retired = false;
            } else {
                // clear 后不回填：租约独占，释放时 close
                retiredRefs.put(loaded, 1);
            }
            notifyAll();
        }
        return new Lease(loaded);
    }

    /** 兼容旧调用：取后立即释放租约（缓存仍持有，淘汰时 close）。 */
    public T get(String cacheKey, Loader<T> loader) throws Throwable {
        Lease lease = acquire(cacheKey, loader);
        try { return lease.get(); } finally { lease.close(); }
    }

    /** 只清指定键条目（另一线程已换新条目时不误清）。 */
    public synchronized boolean clearIfKey(String k) {
        if (k == null || !k.equals(key) || value == null) return false;
        retireCurrentLocked(); generation++; return true;
    }
    public synchronized void clear() {
        retireCurrentLocked();
        generation++;
        // 不清 loadingKey：正在加载者完成时凭代次判断不回填；
        // 等待者继续等它结束，避免并发第二份加载。
    }

    public synchronized int hits() { return hits; }
    public synchronized int misses() { return misses; }
    public synchronized boolean has(String cacheKey) {
        return value != null && cacheKey != null && cacheKey.equals(key);
    }

    /**
     * 文件组内容哈希：文件名+长度+内容逐个喂 SHA-256，流式读、
     * 不整份进内存。顺序敏感（dex 顺序影响索引结果）。
     * 中途中断抛 InterruptedException（取消检查点）。
     */
    public static String hashFiles(List<File> files) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] buf = new byte[65536];
        for (File f : files) {
            updateHeader(md, f.getName(), f.length());
            InputStream in = new FileInputStream(f);
            try {
                int n;
                long read = 0;
                while ((n = in.read(buf)) > 0) {
                    md.update(buf, 0, n);
                    read += n;
                    if ((read & 0x3fffff) < 65536
                            && Thread.currentThread().isInterrupted())
                        throw new InterruptedException("已取消（哈希 dex 时中断）");
                }
            } finally { in.close(); }
            md.update((byte) 0);
        }
        return hex(md.digest());
    }

    /** 字节组哈希（与 hashFiles 同口径，供加载后核对文件未中途变化）。 */
    public static String hashBytes(List<String> names, byte[][] data)
            throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        for (int i = 0; i < data.length; i++) {
            updateHeader(md, names.get(i), data[i].length);
            md.update(data[i]);
            md.update((byte) 0);
        }
        return hex(md.digest());
    }

    private static void updateHeader(MessageDigest md, String name,
                                     long length) {
        md.update(name.getBytes(StandardCharsets.UTF_8));
        md.update((byte) 0);
        for (int i = 7; i >= 0; i--)
            md.update((byte) (length >>> (i * 8)));
    }

    private static String hex(byte[] digest) {
        StringBuilder sb = new StringBuilder(digest.length * 2);
        for (byte b : digest) sb.append(String.format("%02x", b));
        return sb.toString();
    }
}

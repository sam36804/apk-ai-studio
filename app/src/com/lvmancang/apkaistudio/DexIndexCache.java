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
 * 加载抛任何 Throwable（含 OutOfMemoryError 等 Error）都不缓存、
 * 原样上抛，由桥层捕获后回调错误，绝不吞掉让调用方等超时。
 */
public final class DexIndexCache<T> {
    public interface Loader<T> {
        T load() throws Throwable;
    }

    private String key;
    private T value;
    private int hits;
    private int misses;

    /** 取缓存；未命中同步加载（并发同键只建一次，其余等待复用）。 */
    public synchronized T get(String cacheKey, Loader<T> loader)
            throws Throwable {
        if (cacheKey == null || cacheKey.isEmpty())
            throw new IllegalArgumentException("dex cache key empty");
        if (value != null && cacheKey.equals(key)) {
            hits++;
            return value;
        }
        misses++;
        // 先释放旧索引再建新的：两份大索引同时存活正是 OOM 来源之一。
        key = null;
        value = null;
        T loaded = loader.load();
        if (loaded == null)
            throw new IllegalStateException("dex index loader returned null");
        key = cacheKey;
        value = loaded;
        return loaded;
    }

    public synchronized void clear() {
        key = null;
        value = null;
    }

    public synchronized int hits() { return hits; }
    public synchronized int misses() { return misses; }
    public synchronized boolean has(String cacheKey) {
        return value != null && cacheKey != null && cacheKey.equals(key);
    }

    /**
     * 文件组内容哈希：文件名+长度+内容逐个喂 SHA-256，流式读、
     * 不整份进内存。顺序敏感（dex 顺序影响索引结果）。
     */
    public static String hashFiles(List<File> files) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] buf = new byte[65536];
        for (File f : files) {
            updateHeader(md, f.getName(), f.length());
            InputStream in = new FileInputStream(f);
            try {
                int n;
                while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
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

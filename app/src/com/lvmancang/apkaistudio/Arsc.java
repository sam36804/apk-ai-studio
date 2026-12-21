package com.lvmancang.apkaistudio;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * resources.arsc 全局 string pool（顶层第一个 ResStringPool）的列出 / 搜索 / 等长替换。
 * 纯 Java、无 Android 依赖，Java 8 语法。边界检查失败抛 IllegalArgumentException。
 *
 * <p>只处理全局值字符串池；各 package 内的 type/key string pool 不在此列。</p>
 */
public class Arsc {

    private static final int CHUNK_TABLE = 0x0002;
    private static final int CHUNK_STRING_POOL = 0x0001;

    public static class Info {
        public int packageCount;
        public int globalStringCount;
        /** 全局池编码：true=UTF-8，false=UTF-16。 */
        public boolean utf8;
        /** 顶层子 chunk 概览，形如 "0x0001@12 size=840"。 */
        public List<String> chunks = new ArrayList<String>();
    }

    public static class Entry {
        public int index;
        public String value;

        public Entry() {
        }

        public Entry(int index, String value) {
            this.index = index;
            this.value = value;
        }

        public String toString() {
            return "[" + index + "] " + value;
        }
    }

    public static Info info(byte[] data) {
        Table t = Table.parse(data);
        Info info = new Info();
        info.packageCount = t.packageCount;
        info.globalStringCount = t.pool.strings.size();
        info.utf8 = t.pool.utf8;
        info.chunks = t.chunkDesc;
        return info;
    }

    public static Info info(File file) throws IOException {
        return info(Axml.readAll(file));
    }

    /**
     * 列出全局池字符串（带索引）。keyword 为 null/空表示全部，否则子串匹配（不区分大小写）。
     * limit &lt;= 0 表示默认 200。
     */
    public static List<Entry> listStrings(byte[] data, String keyword, int limit) {
        if (limit <= 0) limit = 200;
        Table t = Table.parse(data);
        String kw = (keyword == null || keyword.length() == 0) ? null : keyword.toLowerCase();
        List<Entry> out = new ArrayList<Entry>();
        for (int i = 0; i < t.pool.strings.size() && out.size() < limit; i++) {
            String s = t.pool.strings.get(i);
            if (kw == null || s.toLowerCase().contains(kw)) out.add(new Entry(i, s));
        }
        return out;
    }

    /** 命中总数（不受 limit 影响）。keyword 为 null/空返回池中字符串总数。 */
    public static int countStrings(byte[] data, String keyword) {
        Table t = Table.parse(data);
        if (keyword == null || keyword.length() == 0) return t.pool.strings.size();
        String kw = keyword.toLowerCase();
        int n = 0;
        for (String s : t.pool.strings) {
            if (s.toLowerCase().contains(kw)) n++;
        }
        return n;
    }

    /**
     * 等长替换所有与 oldString 精确相等的全局池字符串，<b>就地修改 data</b>，返回替换处数
     * （未找到返回 0 且不改动字节）。utf8/utf16 池均支持；要求新旧字符串字符数相等且
     * 编码字节数相等（长度前缀不变），否则抛 IllegalArgumentException 说明原因。
     */
    public static int replaceString(byte[] data, String oldString, String newString) {
        if (oldString == null || newString == null) {
            throw new IllegalArgumentException("old/new string is null");
        }
        Table t = Table.parse(data);
        checkSameEncodedLength(t.pool.utf8, oldString, newString);
        int count = 0;
        for (int i = 0; i < t.pool.strings.size(); i++) {
            if (oldString.equals(t.pool.strings.get(i))) {
                t.writeString(data, i, newString);
                count++;
            }
        }
        return count;
    }

    /**
     * 按索引等长替换全局池中一条字符串，<b>就地修改 data</b>。
     * 要求与原字符串字符数相等且编码字节数相等，否则抛 IllegalArgumentException。
     */
    public static void replaceStringAt(byte[] data, int index, String newString) {
        if (newString == null) throw new IllegalArgumentException("new string is null");
        Table t = Table.parse(data);
        if (index < 0 || index >= t.pool.strings.size()) {
            throw new IllegalArgumentException("string index out of bounds: " + index
                    + " count=" + t.pool.strings.size());
        }
        checkSameEncodedLength(t.pool.utf8, t.pool.strings.get(index), newString);
        t.writeString(data, index, newString);
    }

    private static void checkSameEncodedLength(boolean utf8, String oldString, String newString) {
        if (oldString.length() != newString.length()) {
            throw new IllegalArgumentException("char length differs: old=" + oldString.length()
                    + ", new=" + newString.length() + " (must be equal)");
        }
        int oldBytes = utf8 ? Axml.encodeUtf8(oldString).length : oldString.length() * 2;
        int newBytes = utf8 ? Axml.encodeUtf8(newString).length : newString.length() * 2;
        if (oldBytes != newBytes) {
            throw new IllegalArgumentException("encoded length differs: old=" + oldBytes
                    + " bytes, new=" + newBytes + " bytes (must be equal)");
        }
    }

    // ------------------------------------------------------------------ 表解析

    private static class Table {
        int packageCount;
        Axml.Pool pool;
        int poolChunkOff;
        int poolHeaderSize;
        int stringsStart; // 相对 pool chunk 起点
        List<String> chunkDesc = new ArrayList<String>();

        static Table parse(byte[] data) {
            if (data == null || data.length < 12) {
                throw new IllegalArgumentException("arsc too short");
            }
            int type = Axml.u16(data, 0);
            int headerSize = Axml.u16(data, 2);
            long size = Axml.u32(data, 4);
            if (type != CHUNK_TABLE) {
                throw new IllegalArgumentException("not resources.arsc, chunk type=0x"
                        + Integer.toHexString(type));
            }
            if (headerSize < 12 || size < headerSize) {
                throw new IllegalArgumentException("bad arsc header size=" + size
                        + " headerSize=" + headerSize);
            }
            if (size > data.length) {
                throw new IllegalArgumentException("arsc truncated: declared " + size
                        + " actual " + data.length);
            }
            Table t = new Table();
            long pkgCount = Axml.u32(data, 8);
            if (pkgCount > 0x10000) throw new IllegalArgumentException("package count too large: " + pkgCount);
            t.packageCount = (int) pkgCount;
            int tableSize = (int) size;
            int off = headerSize;
            while (off + 8 <= tableSize) {
                int ct = Axml.u16(data, off);
                int chs = Axml.u16(data, off + 2);
                long cs = Axml.u32(data, off + 4);
                if (cs < 8 || chs < 8 || cs < chs || off + cs > tableSize) {
                    throw new IllegalArgumentException("bad chunk at " + off + " type=0x"
                            + Integer.toHexString(ct) + " size=" + cs);
                }
                t.chunkDesc.add("0x" + Integer.toHexString(ct) + "@" + off + " size=" + cs);
                if (ct == CHUNK_STRING_POOL && t.pool == null) {
                    byte[] chunk = new byte[(int) cs];
                    System.arraycopy(data, off, chunk, 0, (int) cs);
                    t.pool = Axml.Pool.parse(chunk);
                    t.poolChunkOff = off;
                    t.poolHeaderSize = Axml.u16(chunk, 2);
                    t.stringsStart = (int) Axml.u32(chunk, 20);
                }
                off += (int) cs;
            }
            if (t.pool == null) throw new IllegalArgumentException("no global string pool in arsc");
            return t;
        }

        /** 把等长新字符串写回池中第 index 条（跳过长度前缀，只写数据字节，终止符不动）。 */
        void writeString(byte[] data, int index, String newString) {
            long relOff = Axml.u32(data, poolChunkOff + poolHeaderSize + index * 4);
            long pos = (long) poolChunkOff + stringsStart + relOff;
            if (pos < 0 || pos >= data.length) {
                throw new IllegalArgumentException("string offset out of bounds index=" + index);
            }
            int p = (int) pos;
            if (pool.utf8) {
                p = skipLen8(data, p);
                p = skipLen8(data, p);
                byte[] bytes = Axml.encodeUtf8(newString);
                if (p + bytes.length >= data.length || data[p + bytes.length] != 0) {
                    throw new IllegalArgumentException("utf8 pool string malformed index=" + index);
                }
                System.arraycopy(bytes, 0, data, p, bytes.length);
            } else {
                int len = Axml.u16(data, p);
                p += 2;
                if ((len & 0x8000) != 0) p += 2;
                if (p + newString.length() * 2 + 2 > data.length) {
                    throw new IllegalArgumentException("utf16 pool string malformed index=" + index);
                }
                for (int i = 0; i < newString.length(); i++) {
                    Axml.put16(data, p + i * 2, newString.charAt(i));
                }
            }
        }

        private static int skipLen8(byte[] data, int p) {
            if (p >= data.length) throw new IllegalArgumentException("utf8 length out of bounds");
            int v = data[p] & 0xff;
            return p + ((v & 0x80) != 0 ? 2 : 1);
        }
    }
}

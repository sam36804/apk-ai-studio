package com.lvmancang.apkaistudio;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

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
        String kw = (keyword == null || keyword.length() == 0) ? null : keyword.toLowerCase(Locale.ROOT);
        List<Entry> out = new ArrayList<Entry>();
        for (int i = 0; i < t.pool.strings.size() && out.size() < limit; i++) {
            String s = t.pool.strings.get(i);
            if (kw == null || s.toLowerCase(Locale.ROOT).contains(kw)) out.add(new Entry(i, s));
        }
        return out;
    }

    /** 命中总数（不受 limit 影响）。keyword 为 null/空返回池中字符串总数。 */
    public static int countStrings(byte[] data, String keyword) {
        Table t = Table.parse(data);
        if (keyword == null || keyword.length() == 0) return t.pool.strings.size();
        String kw = keyword.toLowerCase(Locale.ROOT);
        int n = 0;
        for (String s : t.pool.strings) {
            if (s.toLowerCase(Locale.ROOT).contains(kw)) n++;
        }
        return n;
    }

    /** replaceStringDetailed 结果。 */
    public static class ReplaceResult {
        /** 命中的池条目数（entry 数；共享同一 offset 的多条 entry 各算一条）。 */
        public int entries;
        /** 实际写入的不同 offset 数（共享 offset 只写一次）。 */
        public int distinctOffsets;
        /** 匹配方式说明。 */
        public String note = "整串精确匹配（非子串），等长替换";
    }

    /**
     * 等长替换所有与 oldString <b>整串精确相等</b>（非子串）的全局池字符串，
     * <b>就地修改 data</b>，返回命中的 entry 数（共享 offset 的多条 entry 各算一条，
     * 实际写入次数见 replaceStringDetailed 的 distinctOffsets）。
     * 未找到返回 0 且不改动字节——先查找后校验长度，不存在时不报长度错误。
     * 长度按池中实际字节校验：utf8 池是 CESU-8（emoji 代理对 3+3 字节），
     * 新串 CESU-8 字节数与字符数须与池中条目实际前缀一致；utf16 池字符数须一致。
     * 任意长度替换不在本版范围（需全局池重建，排 v2.8）。
     */
    public static int replaceString(byte[] data, String oldString, String newString) {
        return replaceStringDetailed(data, oldString, newString).entries;
    }

    /** 同 replaceString，返回 entry 数 / 实际写入 offset 数 / 匹配方式说明。 */
    public static ReplaceResult replaceStringDetailed(byte[] data, String oldString,
                                                      String newString) {
        if (oldString == null || newString == null) {
            throw new IllegalArgumentException("old/new string is null");
        }
        Table t = Table.parse(data);
        List<Integer> hits = new ArrayList<Integer>();
        for (int i = 0; i < t.pool.strings.size(); i++) {
            if (oldString.equals(t.pool.strings.get(i))) hits.add(i);
        }
        ReplaceResult r = new ReplaceResult();
        if (hits.isEmpty()) return r; // 未找到：0，不校验长度、不改字节
        // 先按池中实际字节全部校验，再写入（不出现写一半才发现某条不合规）
        Set<Integer> offsets = new HashSet<Integer>();
        for (int idx : hits) {
            t.checkEntryWritable(data, idx, newString);
            offsets.add(t.entryOffset(data, idx));
        }
        Set<Integer> written = new HashSet<Integer>();
        for (int idx : hits) {
            if (written.add(t.entryOffset(data, idx))) {
                t.writeString(data, idx, newString);
            }
        }
        r.entries = hits.size();
        r.distinctOffsets = written.size();
        return r;
    }

    /**
     * 按索引等长替换全局池中一条字符串，<b>就地修改 data</b>。
     * 注意：该条目若与其它 entry 共享 offset，共享的 entry 会一并变化
     * （用 replaceStringAtDetailed 可看到受影响 entry 数）。
     * 长度按池中实际字节校验（见 replaceString）。
     */
    public static void replaceStringAt(byte[] data, int index, String newString) {
        replaceStringAtDetailed(data, index, newString);
    }

    /** 同 replaceStringAt，返回结果（entries=共享该 offset 的 entry 数，distinctOffsets=1）。 */
    public static ReplaceResult replaceStringAtDetailed(byte[] data, int index,
                                                        String newString) {
        if (newString == null) throw new IllegalArgumentException("new string is null");
        Table t = Table.parse(data);
        if (index < 0 || index >= t.pool.strings.size()) {
            throw new IllegalArgumentException("string index out of bounds: " + index
                    + " count=" + t.pool.strings.size());
        }
        t.checkEntryWritable(data, index, newString);
        int off = t.entryOffset(data, index);
        int sharing = 0;
        for (int i = 0; i < t.pool.strings.size(); i++) {
            if (t.entryOffset(data, i) == off) sharing++;
        }
        t.writeString(data, index, newString);
        ReplaceResult r = new ReplaceResult();
        r.entries = sharing;
        r.distinctOffsets = 1;
        r.note = "按索引等长替换，共享 offset 的 " + sharing + " 条 entry 一并变化";
        return r;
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

        int entryOffset(byte[] data, int index) {
            return (int) Axml.u32(data, poolChunkOff + poolHeaderSize + index * 4);
        }

        /**
         * 按池中实际字节校验新串可等长写入第 index 条：读实际长度前缀
         * （utf8: 字符数+CESU-8 字节数；utf16: 字符数），新串须与之完全一致，
         * 且终止符完好。池中是 CESU-8 时 emoji 按 6 字节算，不按标准 UTF-8 的 4 字节误判。
         */
        void checkEntryWritable(byte[] data, int index, String newString) {
            long pos = (long) poolChunkOff + stringsStart + entryOffset(data, index);
            if (pos < 0 || pos >= data.length) {
                throw new IllegalArgumentException("string offset out of bounds index=" + index);
            }
            int p = (int) pos;
            if (pool.utf8) {
                int[] cur = {p};
                int charLen = readLen8(data, cur);
                int byteLen = readLen8(data, cur);
                if (cur[0] + byteLen >= data.length || data[cur[0] + byteLen] != 0) {
                    throw new IllegalArgumentException("utf8 pool string malformed index=" + index);
                }
                if (newString.length() != charLen) {
                    throw new IllegalArgumentException("char length differs: pool=" + charLen
                            + ", new=" + newString.length() + " (must be equal)");
                }
                int newBytes = Axml.encodeUtf8Cesu(newString).length;
                if (newBytes != byteLen) {
                    throw new IllegalArgumentException("encoded length differs: pool=" + byteLen
                            + " bytes (CESU-8), new=" + newBytes + " bytes (must be equal)");
                }
            } else {
                if (p + 2 > data.length) {
                    throw new IllegalArgumentException("utf16 pool string malformed index=" + index);
                }
                int len = Axml.u16(data, p);
                int q = p + 2;
                if ((len & 0x8000) != 0) {
                    if (q + 2 > data.length) {
                        throw new IllegalArgumentException("utf16 pool string malformed index=" + index);
                    }
                    len = ((len & 0x7fff) << 16) | Axml.u16(data, q);
                    q += 2;
                }
                if (q + len * 2 + 2 > data.length) {
                    throw new IllegalArgumentException("utf16 pool string malformed index=" + index);
                }
                if (newString.length() != len) {
                    throw new IllegalArgumentException("char length differs: pool=" + len
                            + ", new=" + newString.length() + " (must be equal)");
                }
            }
        }

        private static int readLen8(byte[] data, int[] cur) {
            if (cur[0] >= data.length) throw new IllegalArgumentException("utf8 length out of bounds");
            int v = data[cur[0]++] & 0xff;
            if ((v & 0x80) != 0) {
                if (cur[0] >= data.length) throw new IllegalArgumentException("utf8 length out of bounds");
                v = ((v & 0x7f) << 8) | (data[cur[0]++] & 0xff);
            }
            return v;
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
                byte[] bytes = Axml.encodeUtf8Cesu(newString);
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

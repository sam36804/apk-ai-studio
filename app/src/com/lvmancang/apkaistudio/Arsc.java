package com.lvmancang.apkaistudio;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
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
        /** 全局池 style 条数（0 表示无样式）。 */
        public int globalStyleCount;
        /** 全局池是否带 SORTED 标志（flags bit0）。 */
        public boolean sortedFlag;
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
        info.globalStyleCount = t.pool.styleCount;
        info.sortedFlag = (t.pool.flags & 1) != 0;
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
            if (kw == null || containsKw(s, kw)) out.add(new Entry(i, s));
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
            if (containsKw(s, kw)) n++;
        }
        return n;
    }

    /** searchStrings 结果：total 为真实命中总数，entries 受 limit 截断。 */
    public static class StringSearch {
        public int total;
        public final List<Entry> entries = new ArrayList<Entry>();
    }

    /** 单次 parse 搜全局池：统一搜索用，避免 count+list 各 parse 一遍。 */
    public static StringSearch searchStrings(byte[] data, String keyword, int limit) {
        Table t = Table.parse(data);
        String kw = (keyword == null || keyword.length() == 0) ? null
                : keyword.toLowerCase(Locale.ROOT);
        StringSearch r = new StringSearch();
        for (int i = 0; i < t.pool.strings.size(); i++) {
            String v = t.pool.strings.get(i);
            if (kw == null || containsKw(v, kw)) {
                r.total++;
                if (r.entries.size() < limit) r.entries.add(new Entry(i, v));
            }
        }
        return r;
    }

    /** v7.4.0 分页搜全局池：offset 跳过前 offset 条命中。 */
    public static StringSearch searchStrings(byte[] data, String keyword,
                                             int offset, int limit) {
        if (limit <= 0) limit = 300;
        int off = Math.max(0, offset);
        Table t = Table.parse(data);
        String kw = (keyword == null || keyword.length() == 0) ? null
                : keyword.toLowerCase(Locale.ROOT);
        StringSearch r = new StringSearch();
        int seen = 0;
        for (int i = 0; i < t.pool.strings.size(); i++) {
            String v = t.pool.strings.get(i);
            if (kw == null || containsKw(v, kw)) {
                r.total++;
                if (seen++ < off) continue;
                if (r.entries.size() < limit) r.entries.add(new Entry(i, v));
            }
        }
        return r;
    }

    /** replaceStringDetailed 结果。 */
    public static class ReplaceResult {
        /**
         * 命中的池条目数（entry 数；共享同一 offset 的多条 entry 各算一条）。
         * 调用方报"替换了几处"时应同时明示 distinctOffsets，不要只报 entries
         * 冒充实际写入处数，也不要只报 distinctOffsets 冒充受影响条目数。
         */
        public int entries;
        /** 实际写入的不同 offset 数（共享 offset 只写一次）。 */
        public int distinctOffsets;
        /** 是否整串精确匹配命中（entries&gt;0）。 */
        public boolean exactMatch;
        /**
         * 含 oldString 作为子串、但整串不相等的 entry 数。整串未命中时
         * 调用方可据此提示"只有子串命中，整串替换未执行"，不要误报长度问题。
         */
        public int substringEntries;
        /** 匹配方式说明。 */
        public String note = "整串精确匹配（非子串），等长替换";
    }

    /**
     * 等长替换所有与 oldString <b>整串精确相等</b>（非子串）的全局池字符串，
     * <b>就地修改 data</b>，返回命中的 entry 数（共享 offset 的多条 entry 各算一条，
     * 实际写入次数见 replaceStringDetailed 的 distinctOffsets）。
     * 未找到返回 0 且不改动字节——先查找后校验长度，不存在时不报长度错误。
     * 长度按池中实际字节校验：utf8 池是 CESU-8（emoji 代理对 3+3 字节、NUL 为 C0 80），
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
        // 查找顺序：先整串精确查找，未命中直接返回 0（不校验长度、不改字节），
        // 避免"字符串根本不存在"被误报成长度不一致；子串命中数单独统计供提示。
        List<Integer> hits = new ArrayList<Integer>();
        int substring = 0;
        for (int i = 0; i < t.pool.strings.size(); i++) {
            String v = t.pool.strings.get(i);
            if (oldString.equals(v)) hits.add(i);
            else if (oldString.length() > 0 && v.contains(oldString)) substring++;
        }
        ReplaceResult r = new ReplaceResult();
        r.substringEntries = substring;
        if (hits.isEmpty()) {
            r.note = "整串精确匹配未命中（非子串替换），未修改"
                    + (substring > 0 ? "；有 " + substring + " 条 entry 仅子串包含该串" : "");
            return r;
        }
        r.exactMatch = true;
        // 先按池中实际字节全部校验，再写入（不出现写一半才发现某条不合规）
        Set<Long> offsets = new HashSet<Long>();
        for (int idx : hits) offsets.add(t.entryOffset(data, idx));
        try {
            for (int idx : hits) t.checkEntryWritable(data, idx, newString);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("整串精确匹配命中 " + hits.size()
                    + " 条 entry（不同 offset " + offsets.size() + " 处），但等长校验失败，未修改："
                    + e.getMessage());
        }
        Set<Long> written = new HashSet<Long>();
        for (int idx : hits) {
            if (written.add(t.entryOffset(data, idx))) {
                t.writeString(data, idx, newString);
            }
        }
        r.entries = hits.size();
        r.distinctOffsets = written.size();
        r.note = "整串精确匹配（非子串），等长替换：命中 " + r.entries
                + " 条 entry，实际写入 " + r.distinctOffsets + " 处 offset"
                + (r.entries != r.distinctOffsets ? "（共享 offset 只写一次）" : "");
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
        try {
            t.checkEntryWritable(data, index, newString);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("按索引等长替换失败，未修改：" + e.getMessage());
        }
        long off = t.entryOffset(data, index);
        int sharing = 0;
        for (int i = 0; i < t.pool.strings.size(); i++) {
            if (t.entryOffset(data, i) == off) sharing++;
        }
        t.writeString(data, index, newString);
        ReplaceResult r = new ReplaceResult();
        r.entries = sharing;
        r.distinctOffsets = 1;
        r.exactMatch = true;
        r.note = "按索引等长替换，共享 offset 的 " + sharing + " 条 entry 一并变化";
        return r;
    }

    // ------------------------------------------------------------------ 表解析

    private static class Table {
        int packageCount;
        Axml.Pool pool;
        int poolChunkOff;
        int poolChunkSize;
        int tableSize;
        int poolHeaderSize;
        int stringsStart; // 相对 pool chunk 起点
        /** 池 chunk 结束位置（绝对）：字符串不得越过它写进下一个 chunk。 */
        int poolEnd() { return poolChunkOff + poolChunkSize; }
        List<String> chunkDesc = new ArrayList<String>();
        List<Integer> chunkOffs = new ArrayList<Integer>();
        List<Integer> chunkTypes = new ArrayList<Integer>();
        List<Integer> chunkSizes = new ArrayList<Integer>();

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
            t.tableSize = tableSize;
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
                t.chunkOffs.add(off);
                t.chunkTypes.add(ct);
                t.chunkSizes.add((int) cs);
                if (ct == CHUNK_STRING_POOL && t.pool == null) {
                    byte[] chunk = new byte[(int) cs];
                    System.arraycopy(data, off, chunk, 0, (int) cs);
                    t.pool = Axml.Pool.parse(chunk);
                    t.poolChunkOff = off;
                    t.poolChunkSize = (int) cs;
                    t.poolHeaderSize = Axml.u16(chunk, 2);
                    t.stringsStart = (int) Axml.u32(chunk, 20);
                }
                off += (int) cs;
            }
            if (t.pool == null) throw new IllegalArgumentException("no global string pool in arsc");
            return t;
        }

        /** entry 的池内相对 offset（long，避免 &gt;2GB 畸形值 cast 成负数后误算位置）。 */
        long entryOffset(byte[] data, int index) {
            long at = (long) poolChunkOff + poolHeaderSize + (long) index * 4;
            if (at < 0 || at + 4 > poolEnd()) {
                throw new IllegalArgumentException("string offset table out of bounds index=" + index);
            }
            return Axml.u32(data, (int) at);
        }

        /**
         * 按池中实际字节校验新串可等长写入第 index 条：读实际长度前缀
         * （utf8: 字符数+CESU-8 字节数；utf16: 字符数），新串须与之完全一致，
         * 且终止符完好。池中是 CESU-8 时 emoji 按 6 字节算，不按标准 UTF-8 的 4 字节误判。
         */
        void checkEntryWritable(byte[] data, int index, String newString) {
            long pos = (long) poolChunkOff + stringsStart + entryOffset(data, index);
            if (pos < 0 || pos >= poolEnd()) {
                throw new IllegalArgumentException("string offset out of bounds index=" + index);
            }
            int p = (int) pos;
            if (pool.utf8) {
                int[] cur = {p};
                int charLen = readLen8(data, cur);
                int byteLen = readLen8(data, cur);
                if (cur[0] + byteLen >= poolEnd() || data[cur[0] + byteLen] != 0) {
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
                if (p + 2 > poolEnd()) {
                    throw new IllegalArgumentException("utf16 pool string malformed index=" + index);
                }
                long len = Axml.u16(data, p);
                int q = p + 2;
                if ((len & 0x8000) != 0) {
                    if (q + 2 > poolEnd()) {
                        throw new IllegalArgumentException("utf16 pool string malformed index=" + index);
                    }
                    // 畸形长度用 long 算，int 的 len*2 溢出会绕过边界检查
                    len = ((len & 0x7fff) << 16) | Axml.u16(data, q);
                    q += 2;
                }
                if ((long) q + len * 2 + 2 > poolEnd()) {
                    throw new IllegalArgumentException("utf16 pool string malformed index=" + index
                            + " len=" + len);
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
            if (pos < 0 || pos >= poolEnd()) {
                throw new IllegalArgumentException("string offset out of bounds index=" + index);
            }
            int p = (int) pos;
            if (pool.utf8) {
                p = skipLen8(data, p);
                p = skipLen8(data, p);
                byte[] bytes = Axml.encodeUtf8Cesu(newString);
                if (p + bytes.length >= poolEnd() || data[p + bytes.length] != 0) {
                    throw new IllegalArgumentException("utf8 pool string malformed index=" + index);
                }
                System.arraycopy(bytes, 0, data, p, bytes.length);
            } else {
                int len = Axml.u16(data, p);
                p += 2;
                if ((len & 0x8000) != 0) p += 2;
                if ((long) p + (long) newString.length() * 2 + 2 > poolEnd()) {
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

    // ------------------------------------------------------------------ 任意长度编辑 / 条目级编辑 / 一致性
    //
    // 以下为 v420 迭代新增。原理：全局字符串池整池重建（复用 Axml.Pool.build，
    // 保留 styles、超长字符串自动转 UTF-16 池、追加时清 SORTED 标志），
    // 新池 chunk 拼回 table 并修正 table size，其余 chunk 原样平移。
    // 所有编辑都工作在副本上、输入数组不修改；重建后跑 checkConsistency 复检，
    // 不通过抛 IllegalArgumentException 且不产出结果（文件版因此不落盘）。
    //
    // 边界（明示，不假装）：只编辑已有条目的字符串值与全局池内容；
    // 新增资源条目（扩大 type spec/type 的 entryCount 并在所有 config 中
    // 插入 entry）结构风险高，未实现——addString 只是往全局池追加字符串，
    // 不产生可被 @string/... 引用的资源条目。

    /** 任意长度/条目级编辑的范围说明（桥接层应原样透传）。 */
    public static final String EDIT_NOTE =
            "Arsc 任意长度编辑基于全局字符串池整池重建（保留 styles，超长自动转 UTF-16 池）；"
            + "可改已有字符串条目的值（任意长度）、按索引/整串替换池字符串、往池中追加字符串。"
            + "追加池字符串本身不产生资源条目（无 package/type/entry 引用它）；"
            + "新增资源条目（扩大 entryCount）未实现。复杂条目（bag/样式）与非字符串值拒绝改值。";

    private static final int CHUNK_PACKAGE = 0x0200;
    private static final int CHUNK_TYPE = 0x0201;
    private static final int CHUNK_TYPE_SPEC = 0x0202;
    private static final int CHUNK_LIBRARY = 0x0203;
    private static final int CHUNK_OVERLAYABLE = 0x0204;
    private static final int CHUNK_OVERLAYABLE_POLICY = 0x0205;
    private static final int CHUNK_STAGED_ALIAS = 0x0206;
    private static final int VALUE_STRING = 0x03;
    private static final int VALUE_REFERENCE = 0x01;
    private static final int VALUE_ATTRIBUTE = 0x02;
    private static final int VALUE_DYNAMIC_REFERENCE = 0x07;
    private static final int VALUE_DYNAMIC_ATTRIBUTE = 0x08;

    private static boolean isReferenceType(int dataType) {
        return dataType == VALUE_REFERENCE || dataType == VALUE_ATTRIBUTE
                || dataType == VALUE_DYNAMIC_REFERENCE
                || dataType == VALUE_DYNAMIC_ATTRIBUTE;
    }
    private static final int ENTRY_COMPLEX = 0x0001;
    /** compact entry：8 字节 {u16 key, u16 flags(低字节标志/高字节 dataType), u32 data}。 */
    private static final int ENTRY_COMPACT = 0x0008;
    private static final int TYPE_FLAG_SPARSE = 0x01;
    private static final int TYPE_FLAG_OFFSET16 = 0x02;

    /** 任意长度/条目级编辑结果。data 为新字节（输入不修改）；无改动时 data=null。 */
    public static class EditResult {
        public byte[] data;
        /** 受影响条目数（replace=命中池条目；setEntry=改值的 config 条目数）。 */
        public int entries;
        /** addString/setEntry 指向的新池索引；无则 -1。 */
        public int newIndex = -1;
        /** setEntry 原池索引（多 config 时为第一个）；无则 -1。 */
        public int oldIndex = -1;
        /** 是否往池中追加了新字符串。 */
        public boolean appended;
        /** 文件版成功写回时的写前快照路径。 */
        public String snapshotPath;
        public List<String> warnings = new ArrayList<String>();
        public String note = "";
    }

    /** checkConsistency 结果。ok = 无 problem（warning 不影响 ok）。 */
    public static class ConsistencyReport {
        public boolean ok;
        public List<String> problems = new ArrayList<String>();
        public List<String> warnings = new ArrayList<String>();
        public int packageCount;
        public int packagesParsed;
        public int globalStringCount;
        public int typeChunks;
        public int totalEntries;
        /** 简单条目中字符串值个数。 */
        public int stringEntryValues;
        /** 被条目/bag/style 引用的最大全局池索引；无引用为 -1。 */
        public int maxReferencedStringIndex = -1;

        public String summary() {
            StringBuilder sb = new StringBuilder();
            sb.append(ok ? "ARSC_OK" : "ARSC_PROBLEMS")
              .append(" packages=").append(packagesParsed).append('/').append(packageCount)
              .append(" globalStrings=").append(globalStringCount)
              .append(" typeChunks=").append(typeChunks)
              .append(" entries=").append(totalEntries)
              .append(" stringValues=").append(stringEntryValues)
              .append(" maxRefStringIdx=").append(maxReferencedStringIndex);
            for (String p : problems) sb.append("\nproblem: ").append(p);
            for (String w : warnings) sb.append("\nwarning: ").append(w);
            return sb.toString();
        }
    }

    /** 一个简单字符串值资源条目（listStringEntries 的元素）。 */
    public static class StringEntry {
        public int resId;
        public int packageId;
        public String packageName = "";
        public int typeId;
        public String typeName = "";
        public int entryIndex;
        public String key = "";
        /** 同 typeId 的 type chunk 序号（0 起，文件顺序），区分不同 config。 */
        public int configIndex;
        /** 全局池索引；searchEntries 中 -1=非简单字符串，-2=字符串索引越界（非法）。 */
        public int stringIndex;
        /**
         * 简单字符串值；searchEntries 中 complex/非字符串条目填可搜索的
         * 格式化摘要（bag 字符串值+引用 resId / 格式化非字符串值），
         * 不代表简单字符串值，须结合 complex/dataType/stringIndex 判读。
         */
        public String value = "";
        /** Res_value dataType（searchEntries 全条目用；-1=未知/complex）。 */
        public int dataType = -1;
        /** complex/bag 条目（value 为 bag 摘要，无简单字符串值）。 */
        public boolean complex;

        public String resIdText() {
            return String.format(Locale.ROOT, "0x%08x", resId);
        }

        @Override public String toString() {
            return resIdText() + " " + packageName + ":" + typeName + "/" + key
                    + " cfg" + configIndex + " = \"" + value + "\"";
        }
    }

    /**
     * 任意长度整串替换：所有与 oldString 整串精确相等的全局池条目改为 newString
     * （长度不限，整池重建）。未命中 entries=0、data=null。输入不修改。
     */
    public static EditResult replaceStringAnyLength(byte[] data, String oldString,
                                                    String newString) {
        if (oldString == null || newString == null) {
            throw new IllegalArgumentException("old/new string is null");
        }
        Table t = Table.parse(data);
        List<String> strings = new ArrayList<String>(t.pool.strings);
        int hits = 0;
        for (int i = 0; i < strings.size(); i++) {
            if (oldString.equals(strings.get(i))) {
                strings.set(i, newString);
                hits++;
            }
        }
        EditResult r = new EditResult();
        r.entries = hits;
        if (hits == 0) {
            r.note = "整串精确匹配未命中，未修改";
            return r;
        }
        r.data = rebuildGlobalPool(data, t, strings, r.warnings);
        r.note = "任意长度整串替换（整池重建）：命中 " + hits + " 条池条目";
        return r;
    }

    /**
     * 按索引任意长度替换一条池字符串。重建后每条 entry 各有独立副本，
     * 原先共享 offset 的其它 entry 保持原值（与等长版 replaceStringAt 的
     * “共享一并变化”不同，note 会明示共享数）。输入不修改。
     */
    public static EditResult replaceStringAtAnyLength(byte[] data, int index,
                                                      String newString) {
        if (newString == null) throw new IllegalArgumentException("new string is null");
        Table t = Table.parse(data);
        if (index < 0 || index >= t.pool.strings.size()) {
            throw new IllegalArgumentException("string index out of bounds: " + index
                    + " count=" + t.pool.strings.size());
        }
        long off = t.entryOffset(data, index);
        int sharing = 0;
        for (int i = 0; i < t.pool.strings.size(); i++) {
            if (t.entryOffset(data, i) == off) sharing++;
        }
        List<String> strings = new ArrayList<String>(t.pool.strings);
        strings.set(index, newString);
        EditResult r = new EditResult();
        r.entries = 1;
        r.newIndex = index;
        r.oldIndex = index;
        r.data = rebuildGlobalPool(data, t, strings, r.warnings);
        r.note = "按索引任意长度替换（整池重建）；原共享 offset 的 " + sharing
                + " 条 entry 中仅本条变化，其余保持原值";
        return r;
    }

    /**
     * 往全局池追加字符串（任意长度）。已存在同值时复用其索引、data 为原样副本、
     * appended=false。注意：池中多一条字符串不等于新增资源条目（见 EDIT_NOTE）。
     */
    public static EditResult addString(byte[] data, String newString) {
        if (newString == null) throw new IllegalArgumentException("new string is null");
        Table t = Table.parse(data);
        EditResult r = new EditResult();
        int existing = t.pool.strings.indexOf(newString);
        if (existing >= 0) {
            r.newIndex = existing;
            r.appended = false;
            r.data = data.clone();
            r.note = "字符串已存在于全局池 index=" + existing + "，复用（未追加）";
            return r;
        }
        List<String> strings = new ArrayList<String>(t.pool.strings);
        strings.add(newString);
        r.newIndex = strings.size() - 1;
        r.appended = true;
        r.entries = 1;
        r.data = rebuildGlobalPool(data, t, strings, r.warnings);
        r.note = "已追加到全局池 index=" + r.newIndex
                + "；尚无资源条目引用它（不是新增 @string 资源）";
        r.warnings.add("orphan pool string: no package/type/entry references index "
                + r.newIndex + " until an entry value is pointed at it");
        return r;
    }

    /** 列出简单字符串值条目（跨 package/config）。limit&lt;=0 默认 500。 */
    public static List<StringEntry> listStringEntries(byte[] data, int limit) {
        return listStringEntries(data, 0, limit);
    }

    /**
     * 分页列出简单字符串值条目：跳过前 offset 条（offset&lt;0 按 0），
     * 最多返回 limit 条（limit&lt;=0 默认 500）。总数用 countStringEntries。
     */
    public static List<StringEntry> listStringEntries(byte[] data, int offset,
                                                      int limit) {
        if (limit <= 0) limit = 500;
        if (offset < 0) offset = 0;
        List<StringEntry> out = new ArrayList<StringEntry>();
        int seen = 0;
        for (LocatedEntry e : locateEntries(data, null)) {
            if (e.dataType != VALUE_STRING || e.complex) continue;
            if (seen++ < offset) continue;
            out.add(e.toStringEntry());
            if (out.size() >= limit) break;
        }
        return out;
    }

    /** 简单字符串值条目总数（分页用）。 */
    public static int countStringEntries(byte[] data) {
        int n = 0;
        for (LocatedEntry e : locateEntries(data, null))
            if (e.dataType == VALUE_STRING && !e.complex) n++;
        return n;
    }

    /** searchEntries 结果：条目级命中 + 无条目引用的孤儿池字符串命中，
     *  两者 total 均为真实总数、列表受同一 limit 预算截断（条目优先）。 */
    public static class EntrySearch {
        public int total;
        public final List<StringEntry> entries = new ArrayList<StringEntry>();
        public int orphanTotal;
        public final List<Entry> orphans = new ArrayList<Entry>();
    }

    /**
     * 条目级搜索（v4.4.15 统一搜索 arsc 条目级）：跨 package/config 搜
     * 全部资源条目（不限字符串值），关键词命中 value/key/typeName/
     * packageName/resId 文本/"type/key"/"package:type/key" 任一即算；
     * value 口径：简单字符串为原值，bag 为其字符串值与引用目标
     * resId 文本的摘要（complex=true 明示，不是简单字符串），
     * 引用/属性为目标 resId 文本，其余非字符串值为格式化文本
     * （整数/布尔/颜色/浮点/尺寸/分数等）；引用目标 resId 文本
     * （含 bag parent/map 名/引用值）一并纳入匹配。字符串索引
     * 越界时 stringIndex=-2 且 value 明示非法，不留空冒充空串。
     * 全局池中无任何条目（含 bag）且无 style span 名引用的字符串
     * 单独报 orphans，避免与条目 value 重复计数；style span 名
     * 索引计入 referenced，不误报孤儿。keyword 空=全部条目+全部孤儿。
     */
    public static EntrySearch searchEntries(byte[] data, String keyword,
                                            int limit) {
        Table t = Table.parse(data);
        String kw = (keyword == null || keyword.length() == 0) ? null
                : keyword.toLowerCase(Locale.ROOT);
        EntrySearch r = new EntrySearch();
        java.util.Set<Integer> referenced = new java.util.HashSet<Integer>();
        // style span 名索引是池字符串的真实引用，计入 referenced
        collectStyleNameIndexes(t.pool, referenced);
        for (LocatedEntry e : locateEntries(data, t)) {
            if (!e.complex && e.dataType == VALUE_STRING
                    && e.dataValue >= 0
                    && e.dataValue < t.pool.strings.size())
                referenced.add((int) e.dataValue);
            for (Long bi : e.bagStringIndexes)
                if (bi != null && bi >= 0 && bi < t.pool.strings.size())
                    referenced.add(bi.intValue());
            StringEntry se = e.toStringEntry();
            se.dataType = e.complex ? -1 : e.dataType;
            se.complex = e.complex;
            StringBuilder extra = new StringBuilder();
            for (long ref : e.references) {
                if (extra.length() > 0) extra.append(' ');
                extra.append(String.format(Locale.ROOT, "0x%08x", ref));
            }
            if (e.complex) {
                se.stringIndex = -1;
                se.value = bagSearchText(e, t, extra.toString());
            } else if (e.dataType == VALUE_STRING) {
                if (e.dataValue >= 0
                        && e.dataValue < t.pool.strings.size()) {
                    se.stringIndex = (int) e.dataValue;
                    se.value = t.pool.strings.get((int) e.dataValue);
                } else {
                    se.stringIndex = -2;
                    se.value = "<非法字符串索引 " + e.dataValue
                            + "，全局池大小 " + t.pool.strings.size() + ">";
                }
            } else {
                se.stringIndex = -1;
                se.value = formatNonStringValue(e.dataType, e.dataValue);
            }
            if (kw == null || containsKw(se.value, kw)
                    || containsKw(extra.toString(), kw)
                    || containsKw(se.key, kw)
                    || containsKw(se.typeName, kw)
                    || containsKw(se.packageName, kw)
                    || containsKw(se.resIdText(), kw)
                    || containsKw(se.typeName + "/" + se.key, kw)
                    || containsKw(se.packageName + ":" + se.typeName
                            + "/" + se.key, kw)) {
                r.total++;
                if (r.entries.size() < limit) r.entries.add(se);
            }
        }
        for (int i = 0; i < t.pool.strings.size(); i++) {
            if (referenced.contains(i)) continue;
            String v = t.pool.strings.get(i);
            if (kw == null || containsKw(v, kw)) {
                r.orphanTotal++;
                if (r.orphans.size() < limit)
                    r.orphans.add(new Entry(i, v));
            }
        }
        return r;
    }

    /** 把全局池 style span 名索引（合法范围内）计入 referenced；
     *  畸形 style 只跳过该条，不抛（与 checkStyles 同口径容错）。 */
    private static void collectStyleNameIndexes(Axml.Pool pool,
                                                java.util.Set<Integer> out) {
        for (int i = 0; i < pool.styleCount; i++) {
            if (i >= pool.styleOffsets.length) break;
            long off = pool.styleOffsets[i] & 0xffffffffL;
            if (off >= pool.styleData.length) continue;
            int pos = (int) off;
            while (pos + 4 <= pool.styleData.length) {
                long nameIdx = Axml.u32(pool.styleData, pos);
                if (nameIdx == 0xffffffffL) break;
                if (pos + 12 > pool.styleData.length) break;
                if (nameIdx < pool.strings.size())
                    out.add((int) nameIdx);
                pos += 12;
            }
        }
    }

    /** bag 可搜索摘要：字符串值逐个列出（越界索引明示非法），
     *  引用目标 resId 文本附在 [refs: ...] 中；无内容时为空串。 */
    private static String bagSearchText(LocatedEntry e, Table t,
                                        String refsText) {
        StringBuilder sb = new StringBuilder();
        for (Long bi : e.bagStringIndexes) {
            if (sb.length() > 0) sb.append(" | ");
            if (bi != null && bi >= 0 && bi < t.pool.strings.size())
                sb.append(t.pool.strings.get(bi.intValue()));
            else
                sb.append("<非法 bag 字符串索引 ").append(bi)
                  .append("，全局池大小 ")
                  .append(t.pool.strings.size()).append('>');
        }
        if (refsText != null && refsText.length() > 0) {
            if (sb.length() > 0) sb.append(' ');
            sb.append("[refs: ").append(refsText).append(']');
        }
        return sb.toString();
    }

    /** 非字符串 Res_value 格式化为可搜索文本（引用类为目标 resId 文本）。 */
    private static String formatNonStringValue(int dataType, long v) {
        int iv = (int) v;
        switch (dataType) {
            case 0x00: return "@null";
            case VALUE_REFERENCE:
            case VALUE_DYNAMIC_REFERENCE:
                return String.format(Locale.ROOT, "0x%08x", v);
            case VALUE_ATTRIBUTE:
            case VALUE_DYNAMIC_ATTRIBUTE:
                return String.format(Locale.ROOT, "?0x%08x", v);
            case 0x04:
                return trimFloat(Float.intBitsToFloat(iv));
            case 0x05: {
                String[] units = {"px", "dp", "sp", "pt", "in", "mm"};
                int unit = iv & 0x0f;
                return trimFloat(complexToFloat(iv))
                        + (unit < units.length ? units[unit]
                                : "unit" + unit);
            }
            case 0x06: {
                // fraction：unit 0=%（相对容器），1=%p（相对父容器）
                float f = complexToFloat(iv) * 100f;
                return trimFloat(f) + ((iv & 0x0f) == 1 ? "%p" : "%");
            }
            case 0x10: return Integer.toString(iv);
            case 0x11:
                return String.format(Locale.ROOT, "0x%08x (%d)", v, iv);
            case 0x12: return iv != 0 ? "true" : "false";
            case 0x1c:
                return String.format(Locale.ROOT, "#%08x", v);
            case 0x1d:
                return String.format(Locale.ROOT, "#%06x", v & 0xffffffL);
            case 0x1e:
                return String.format(Locale.ROOT, "#%04x", v & 0xffffL);
            case 0x1f:
                return String.format(Locale.ROOT, "#%03x", v & 0xfffL);
            default:
                return String.format(Locale.ROOT,
                        "0x%08x (dataType=0x%02x)", v, dataType);
        }
    }

    /** TypedValue complex 值（dimension/fraction）转 float。 */
    private static float complexToFloat(int iv) {
        float[] radixMults = {1.0f / (1 << 8), 1.0f / (1 << 15),
                1.0f / (1 << 23), 1.0f / (1L << 31)};
        return (iv & 0xffffff00) * radixMults[(iv >> 4) & 0x03];
    }

    private static String trimFloat(float f) {
        if (f == Math.floor(f) && !Float.isInfinite(f)
                && Math.abs(f) < 1.0e15f)
            return Long.toString((long) f);
        return Float.toString(f);
    }

    /** 大小写不敏感包含，无整串拷贝（v4.4.27）。kwLower 须已小写。 */
    private static boolean containsKw(String s, String kwLower) {
        if (s == null || kwLower == null) return false;
        int n = s.length(), m = kwLower.length();
        if (m == 0) return true;
        if (m > n) return false;
        for (int i = 0; i <= n - m; i++)
            if (s.regionMatches(true, i, kwLower, 0, m)) return true;
        return false;
    }

    /**
     * 解析 resId 文本（十进制无符号或 0x 十六进制）为 int（按无符号 32 位）。
     * 超出 0..0xffffffff、负数、空、带符号/小数点一律拒绝，绝不截断成
     * 另一个 resId 去改错条目（如 0x17f010000 截断成 0x7f010000）。
     */
    public static int parseResId(String text) {
        if (text == null) throw new IllegalArgumentException("resId 为空");
        String t = text.trim();
        if (t.isEmpty()) throw new IllegalArgumentException("resId 为空");
        long v;
        try {
            if (t.length() > 2 && (t.startsWith("0x") || t.startsWith("0X"))) {
                String hex = t.substring(2);
                if (!hex.matches("[0-9a-fA-F]+"))
                    throw new NumberFormatException(hex);
                v = Long.parseLong(hex, 16);
            } else {
                if (!t.matches("[0-9]+")) throw new NumberFormatException(t);
                v = Long.parseLong(t, 10);
            }
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(
                    "resId 须为十进制或 0x 十六进制无符号整数: " + text);
        }
        if (v < 0 || v > 0xffffffffL)
            throw new IllegalArgumentException(
                    "resId 超出 32 位无符号范围，拒绝截断: " + text);
        int packageId = (int) (v >>> 24) & 0xff;
        int typeId = (int) (v >>> 16) & 0xff;
        if (packageId == 0 || typeId == 0)
            throw new IllegalArgumentException(
                    "resId 的 packageId/typeId 不能为 0: " + text);
        return (int) v;
    }

    /**
     * 条目级改值：把 resId（0xPPTTEEEE）对应条目在所有 config 中的字符串值
     * 改为 newValue（任意长度；池中无此串时追加）。某 config 中条目缺失或
     * 非字符串/复杂条目时跳过并记 warning；全部 config 都不可改时抛
     * IllegalArgumentException。输入不修改，失败不产出 data。
     */
    public static EditResult setStringEntryValue(byte[] data, int resId, String newValue) {
        int packageId = (resId >>> 24) & 0xff;
        int typeId = (resId >>> 16) & 0xff;
        int entryIndex = resId & 0xffff;
        return setStringEntryValue(data, packageId, typeId, entryIndex, -1, newValue);
    }

    /**
     * 同上但只改指定 config（configIndex 为同 typeId 的 type chunk 序号，0 起；
     * -1 表示所有 config）。指定 config 中条目不可改时抛 IllegalArgumentException。
     */
    public static EditResult setStringEntryValue(byte[] data, int packageId, int typeId,
                                                 int entryIndex, int configIndex,
                                                 String newValue) {
        if (newValue == null) throw new IllegalArgumentException("new value is null");
        if (packageId < 1 || packageId > 0xff || typeId < 1 || typeId > 0xff
                || entryIndex < 0 || entryIndex > 0xffff || configIndex < -1)
            throw new IllegalArgumentException("resId 分量越界（拒绝截断）: packageId="
                    + packageId + " typeId=" + typeId + " entryIndex="
                    + entryIndex + " configIndex=" + configIndex);
        Table t = Table.parse(data);
        List<LocatedEntry> allEntries = locateEntries(data, t);
        List<LocatedEntry> targets = new ArrayList<LocatedEntry>();
        List<String> skipped = new ArrayList<String>();
        for (LocatedEntry e : allEntries) {
            if (e.packageId != packageId || e.typeId != typeId
                    || e.entryIndex != entryIndex) {
                continue;
            }
            if (configIndex >= 0 && e.configIndex != configIndex) continue;
            if (e.complex) {
                skipped.add("cfg" + e.configIndex + ": complex (bag) entry");
            } else if (e.dataType != VALUE_STRING) {
                skipped.add("cfg" + e.configIndex + ": value type 0x"
                        + Integer.toHexString(e.dataType) + " is not string");
            } else {
                targets.add(e);
            }
        }
        if (targets.isEmpty()) {
            throw new IllegalArgumentException("no editable string entry for packageId=0x"
                    + Integer.toHexString(packageId) + " typeId=" + typeId
                    + " entryIndex=" + entryIndex
                    + (configIndex >= 0 ? " configIndex=" + configIndex : "")
                    + (skipped.isEmpty() ? " (entry not found)"
                                         : " (skipped: " + skipped + ")"));
        }
        // 条目别名：目标 entry 与非目标条目共享同一 entry offset 时，
        // 改值字段会连带改掉别名条目（误改）。无法在此拆分 entry，
        // 明示拒绝，不假装只改了目标。
        for (LocatedEntry target : targets) {
            for (LocatedEntry other : allEntries) {
                if (other == target || targets.contains(other)) continue;
                if (other.entryAt >= 0 && other.entryAt == target.entryAt) {
                    throw new IllegalArgumentException(
                            "entry alias/shared offset: target "
                            + target.describe() + " shares entry offset "
                            + target.entryAt + " with " + other.describe()
                            + "; editing would also change the alias "
                            + "entry, refusing");
                }
            }
        }
        EditResult r = new EditResult();
        r.oldIndex = (int) targets.get(0).dataValue;
        r.warnings.addAll(skipped);
        int existing = t.pool.strings.indexOf(newValue);
        byte[] out;
        if (existing >= 0) {
            r.newIndex = existing;
            r.appended = false;
            out = data.clone();
        } else {
            List<String> strings = new ArrayList<String>(t.pool.strings);
            strings.add(newValue);
            r.newIndex = strings.size() - 1;
            r.appended = true;
            out = rebuildGlobalPool(data, t, strings, r.warnings);
        }
        // 池重建会平移后续 chunk，必须在新字节上重新定位条目再改值字段
        int patched = 0;
        for (LocatedEntry e : locateEntries(out, null)) {
            if (e.packageId != packageId || e.typeId != typeId
                    || e.entryIndex != entryIndex || e.complex
                    || e.dataType != VALUE_STRING) {
                continue;
            }
            if (configIndex >= 0 && e.configIndex != configIndex) continue;
            Axml.put32(out, e.valueDataOff, r.newIndex);
            patched++;
        }
        if (patched != targets.size()) {
            throw new IllegalArgumentException("entry relocation mismatch: expected "
                    + targets.size() + " patched " + patched + "; discarding");
        }
        ConsistencyReport report = checkConsistency(out);
        if (!report.ok) {
            throw new IllegalArgumentException(
                    "edited arsc failed consistency check, discarding: " + report.problems);
        }
        for (String w : report.warnings)
            if (!r.warnings.contains(w)) r.warnings.add(w);
        // 复读确认：改后条目值确实等于 newValue（防假成功）
        for (StringEntry se : listStringEntries(out, Integer.MAX_VALUE)) {
            if (se.packageId == packageId && se.typeId == typeId
                    && se.entryIndex == entryIndex
                    && (configIndex < 0 || se.configIndex == configIndex)
                    && !newValue.equals(se.value)) {
                throw new IllegalArgumentException(
                        "reread mismatch at cfg" + se.configIndex + ": " + se.value);
            }
        }
        r.entries = patched;
        r.data = out;
        r.note = "条目级改值：packageId=0x" + Integer.toHexString(packageId)
                + " typeId=" + typeId + " entryIndex=" + entryIndex
                + " 共 " + patched + " 个 config，池索引 " + r.oldIndex + "->" + r.newIndex
                + (r.appended ? "（新串已追加进池）" : "（复用池中已有串）");
        return r;
    }

    /** 文件版任意长度整串替换：未命中不写文件；命中则快照+原子写。 */
    public static EditResult replaceStringAnyLengthFile(java.io.File file, String oldString,
                                                        String newString)
            throws java.io.IOException {
        byte[] data = Axml.readAll(file);
        EditResult r = replaceStringAnyLength(data, oldString, newString);
        if (r.data == null || r.entries == 0) return r;
        r.snapshotPath = SmaliEngine.writeBackWithSnapshot(file, r.data);
        return r;
    }

    /** 文件版条目级改值：失败抛异常且不落盘；成功快照+原子写。 */
    public static EditResult setStringEntryValueFile(java.io.File file, int resId,
                                                     String newValue)
            throws java.io.IOException {
        byte[] data = Axml.readAll(file);
        EditResult r = setStringEntryValue(data, resId, newValue);
        r.snapshotPath = SmaliEngine.writeBackWithSnapshot(file, r.data);
        return r;
    }

    /**
     * 只读引用一致性检查：table/chunk 结构、package/type/key 池、type spec 与
     * type entryCount 对齐、entry offset/key 索引/字符串值索引/style 引用、
     * lastPublicType/Key 是否越界。畸形输入不抛异常，问题收进 report.problems。
     */
    public static ConsistencyReport checkConsistency(byte[] data) {
        ConsistencyReport report = new ConsistencyReport();
        Table t;
        try {
            t = Table.parse(data);
        } catch (RuntimeException e) {
            report.problems.add(String.valueOf(e.getMessage()));
            report.ok = false;
            return report;
        }
        report.packageCount = t.packageCount;
        report.globalStringCount = t.pool.strings.size();
        int chunkEnd = t.chunkOffs.isEmpty() ? Axml.u16(data, 2)
                : t.chunkOffs.get(t.chunkOffs.size() - 1)
                        + t.chunkSizes.get(t.chunkSizes.size() - 1);
        if (chunkEnd != t.tableSize) {
            report.problems.add("top-level chunks end at " + chunkEnd
                    + " but table size is " + t.tableSize);
        }
        if (data.length > t.tableSize) {
            report.warnings.add((data.length - t.tableSize)
                    + " trailing byte(s) after table");
        }
        for (int i = 0; i < t.chunkOffs.size(); i++) {
            int co = t.chunkOffs.get(i);
            int cs = t.chunkSizes.get(i);
            if ((co & 3) != 0 || (cs & 3) != 0)
                report.warnings.add("chunk 0x"
                        + Integer.toHexString(t.chunkTypes.get(i)) + "@" + co
                        + " size=" + cs + " 未 4 字节对齐（package/pool chunk "
                        + "应对齐，系统解析可能拒绝或错位）");
        }
        if ((t.pool.flags & 1) != 0 && !isSorted(t.pool.strings)) {
            report.warnings.add("global pool SORTED flag set but strings are not in "
                    + "sorted order; binary-search lookups may miss entries");
        }
        checkStyles(t, report);
        try {
            List<LocatedEntry> entries = locateEntries(data, t, report);
            report.totalEntries = entries.size();
            // 悬空引用：引用指向本 table 内 package 却不存在的
            // type/entry（任一 config 有定义即算存在）；指向 table 外
            // package（如 android 0x01 框架资源）是外部引用不误报。
            // C2: 只记 warning 不阻断——split/overlay 包合法引用
            // base 包同 packageId 条目，本 table 内不存在属正常，
            // 判 problem 会阻断打包与改值；与 duplicate config 同口径。
            Set<Integer> presentPackages = new HashSet<Integer>();
            Set<Long> presentResIds = new HashSet<Long>();
            for (LocatedEntry e : entries) {
                presentPackages.add(e.packageId);
                presentResIds.add(((long) e.packageId << 24)
                        | ((long) e.typeId << 16) | e.entryIndex);
            }
            for (LocatedEntry e : entries) {
                if (!e.complex && e.dataType == VALUE_STRING) {
                    report.stringEntryValues++;
                    if (e.dataValue >= t.pool.strings.size()) {
                        report.problems.add("string entry " + e.describe()
                                + " references pool index " + e.dataValue
                                + " >= count " + t.pool.strings.size());
                    } else {
                        report.maxReferencedStringIndex = Math.max(
                                report.maxReferencedStringIndex, (int) e.dataValue);
                    }
                }
                if (!e.complex && e.dataType == VALUE_REFERENCE && e.dataValue == 0) {
                    report.warnings.add("reference entry " + e.describe()
                            + " has resId 0");
                }
                for (long ref : e.references) {
                    if (ref == 0) continue;
                    int refPackage = (int) (ref >>> 24) & 0xff;
                    if (presentPackages.contains(refPackage)
                            && !presentResIds.contains(ref)) {
                        report.warnings.add("dangling reference in "
                                + e.describe() + ": reference target 0x"
                                + String.format(Locale.ROOT, "%08x", ref)
                                + " is not defined in any config"
                                + " (split/overlay 可能引用 base 包条目，"
                                + "仅警告不阻断打包/改值)");
                    }
                }
                for (long bagStringIdx : e.bagStringIndexes) {
                    if (bagStringIdx >= t.pool.strings.size()) {
                        report.problems.add("bag value in " + e.describe()
                                + " references pool index " + bagStringIdx
                                + " >= count " + t.pool.strings.size());
                    } else {
                        report.maxReferencedStringIndex = Math.max(
                                report.maxReferencedStringIndex, (int) bagStringIdx);
                    }
                }
            }
        } catch (RuntimeException e) {
            // 畸形输入不抛：任何解析异常都收进 problems
            report.problems.add(String.valueOf(e.getMessage()));
        }
        report.ok = report.problems.isEmpty();
        return report;
    }

    private static boolean isSorted(List<String> strings) {
        for (int i = 1; i < strings.size(); i++) {
            if (strings.get(i - 1).compareTo(strings.get(i)) > 0) return false;
        }
        return true;
    }

    /**
     * style 校验：畸形（offset 负数/越界、span 截断、name 索引越界、
     * first/last 范围非法）只记 problem/warning，绝不抛异常——
     * checkConsistency 的契约是畸形输入不抛。style i 对应 strings[i]，
     * span 的 firstChar/lastChar（含）须落在该字符串长度内。
     */
    private static void checkStyles(Table t, ConsistencyReport report) {
        Axml.Pool pool = t.pool;
        if (pool.styleCount > pool.strings.size()) {
            report.warnings.add("styleCount=" + pool.styleCount
                    + " > stringCount=" + pool.strings.size()
                    + "，多出的 style 无对应字符串");
        }
        for (int i = 0; i < pool.styleCount; i++) {
            if (i >= pool.styleOffsets.length) {
                report.problems.add("style " + i + " 缺 style offset 表项");
                break;
            }
            long off = pool.styleOffsets[i] & 0xffffffffL;
            if (off >= pool.styleData.length) {
                // 指向 style 数据之外（含负数 cast 的大值）：畸形，不读
                report.problems.add("style " + i + " offset=" + off
                        + " 超出 style 数据长度 " + pool.styleData.length);
                continue;
            }
            int pos = (int) off;
            boolean terminated = false;
            boolean malformed = false;
            // style = 若干 (nameIdx, firstChar, lastChar) 三元组，nameIdx=0xffffffff 结束
            while (pos + 4 <= pool.styleData.length) {
                long nameIdx = Axml.u32(pool.styleData, pos);
                if (nameIdx == 0xffffffffL) {
                    terminated = true;
                    break;
                }
                if (pos + 12 > pool.styleData.length) {
                    report.problems.add("style " + i
                            + " span 截断（缺 firstChar/lastChar）@" + pos);
                    malformed = true;
                    break;
                }
                long first = Axml.u32(pool.styleData, pos + 4);
                long last = Axml.u32(pool.styleData, pos + 8);
                if (nameIdx >= pool.strings.size()) {
                    report.problems.add("style " + i + " references pool index "
                            + nameIdx + " >= count " + pool.strings.size());
                    malformed = true;
                    break;
                }
                report.maxReferencedStringIndex = Math.max(
                        report.maxReferencedStringIndex, (int) nameIdx);
                // span 范围校验：first<=last 且 last 在 strings[i] 长度内。
                // 等长/任意长度改串后 span 可能越界，记 warning 明示，
                // 不吞掉（调用方据此降档）。
                if (first > last) {
                    report.warnings.add("style " + i + " span firstChar="
                            + first + " > lastChar=" + last + "，范围非法");
                } else if (i < pool.strings.size()) {
                    int len = pool.strings.get(i).length();
                    if (last >= len) {
                        report.warnings.add("style " + i + " span lastChar="
                                + last + " 超出字符串长度 " + len
                                + "（改串后 span 未同步，渲染可能越界/截断）");
                    }
                }
                pos += 12;
            }
            if (!terminated && !malformed) {
                report.warnings.add("style " + i + " not terminated within style data");
            }
        }
    }

    /**
     * 整池重建并拼回；重建后一致性复检不过抛异常（不产出坏数据）。
     * 复检 warnings（如 style span 越界）并入 warningsOut，不吞掉——
     * 调用方据此降档，不得仍报 verified。
     */
    private static byte[] rebuildGlobalPool(byte[] data, Table t,
                                            List<String> newStrings,
                                            List<String> warningsOut) {
        byte[] newPool = t.pool.build(newStrings);
        // 同条数替换可能破坏排序而 build 保留 SORTED 标志：清掉它（只损优化不损正确性）
        if ((Axml.u32(newPool, 16) & 1) != 0 && !isSorted(newStrings)) {
            Axml.put32(newPool, 16, (int) Axml.u32(newPool, 16) & ~1);
        }
        int poolOff = t.poolChunkOff;
        int oldPoolEnd = poolOff + t.poolChunkSize;
        int newTableSize = t.tableSize - t.poolChunkSize + newPool.length;
        byte[] out = new byte[data.length - t.poolChunkSize + newPool.length];
        System.arraycopy(data, 0, out, 0, poolOff);
        System.arraycopy(newPool, 0, out, poolOff, newPool.length);
        System.arraycopy(data, oldPoolEnd, out, poolOff + newPool.length,
                data.length - oldPoolEnd);
        Axml.put32(out, 4, newTableSize);
        ConsistencyReport report = checkConsistency(out);
        if (!report.ok) {
            throw new IllegalArgumentException(
                    "rebuilt arsc failed consistency check, discarding: " + report.problems);
        }
        if (warningsOut != null) {
            for (String w : report.warnings)
                if (!warningsOut.contains(w)) warningsOut.add(w);
        }
        // 复读：池内容必须与目标逐条一致
        List<Entry> reread = listStrings(out, null, Integer.MAX_VALUE);
        if (reread.size() != newStrings.size()) {
            throw new IllegalArgumentException("pool reread count mismatch: "
                    + reread.size() + " vs " + newStrings.size());
        }
        for (int i = 0; i < newStrings.size(); i++) {
            if (!newStrings.get(i).equals(reread.get(i).value)) {
                throw new IllegalArgumentException("pool reread mismatch at index " + i);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ package/type/entry 定位

    private static class LocatedEntry {
        int packageId;
        String packageName = "";
        int typeId;
        String typeName = "";
        int entryIndex;
        String key = "";
        int configIndex;
        boolean complex;
        int dataType = -1;
        long dataValue;
        int valueDataOff = -1; // 简单值 data 字段的绝对偏移
        int entryAt = -1;      // entry 头绝对偏移（别名判定：多条目共享）
        String value = "";     // 字符串值（索引合法时回填）
        List<Long> bagStringIndexes = new ArrayList<Long>();
        /** 引用的 resId（简单引用/属性/bag map 名与值/parent），悬空校验用。 */
        List<Long> references = new ArrayList<Long>();

        String describe() {
            return String.format(Locale.ROOT, "0x%02x%02x%04x",
                    packageId, typeId, entryIndex)
                    + " " + typeName + "/" + key + " cfg" + configIndex;
        }

        StringEntry toStringEntry() {
            StringEntry se = new StringEntry();
            se.resId = (packageId << 24) | (typeId << 16) | entryIndex;
            se.packageId = packageId;
            se.packageName = packageName;
            se.typeId = typeId;
            se.typeName = typeName;
            se.entryIndex = entryIndex;
            se.key = key;
            se.configIndex = configIndex;
            se.stringIndex = (int) dataValue;
            se.value = value;
            return se;
        }
    }

    private static List<LocatedEntry> locateEntries(byte[] data, Table known) {
        return locateEntries(data, known, null);
    }

    /**
     * 遍历所有 package 的 type chunk，定位每个存在的 entry。
     * report 非 null 时把结构问题记入 report（并尽量继续）；为 null 时畸形抛异常。
     * StringEntry.value 在此回填（需要全局池）。
     */
    private static List<LocatedEntry> locateEntries(byte[] data, Table known,
                                                    ConsistencyReport report) {
        Table t = known != null ? known : Table.parse(data);
        List<LocatedEntry> out = new ArrayList<LocatedEntry>();
        int packages = 0;
        Set<Integer> seenPackageIds = new HashSet<Integer>();
        for (int c = 0; c < t.chunkOffs.size(); c++) {
            if (t.chunkTypes.get(c) != CHUNK_PACKAGE) continue;
            packages++;
            int pkgOff = t.chunkOffs.get(c);
            int pkgSize = t.chunkSizes.get(c);
            int pkgHeader = Axml.u16(data, pkgOff + 2);
            if (pkgHeader < 288 || pkgOff + pkgSize > data.length) {
                problem(report, "package chunk at " + pkgOff
                        + " headerSize=" + pkgHeader + " size=" + pkgSize);
                continue;
            }
            long packageIdRaw = Axml.u32(data, pkgOff + 8);
            if (packageIdRaw < 1 || packageIdRaw > 0xff) {
                // resId 只容 8 位 packageId，超限会别名截断到别的包
                problem(report, "packageId=" + packageIdRaw
                        + " out of range 1..255 (resId alias/truncation)"
                        + " at package chunk " + pkgOff);
                continue;
            }
            int packageId = (int) packageIdRaw;
            if (!seenPackageIds.add(packageId)) {
                problem(report, "duplicate packageId=0x"
                        + Integer.toHexString(packageId)
                        + " (multiple package chunks share one resId space)");
            }
            String packageName = readPackageName(data, pkgOff + 12);
            // typeIdOffset（package 头 +284）：有效 typeId = 原始 id +
            // offset。忽略它会把条目定位到错误 resId，必须计入。
            long typeIdOffsetRaw = Axml.u32(data, pkgOff + 284);
            if (typeIdOffsetRaw > 0xfe) {
                problem(report, "typeIdOffset=" + typeIdOffsetRaw
                        + " out of range in package " + packageName);
                continue;
            }
            int typeIdOffset = (int) typeIdOffsetRaw;
            Axml.Pool typePool = subPool(data, pkgOff, pkgSize,
                    (int) Axml.u32(data, pkgOff + 268), "type", report);
            Axml.Pool keyPool = subPool(data, pkgOff, pkgSize,
                    (int) Axml.u32(data, pkgOff + 276), "key", report);
            // lastPublicType/Key（package 头 +272/+280，count 排他上界
            // 语义）不得超过 type/key 池大小；越界说明 public 界指向
            // 不存在的名，系统/工具按界读会错位。池缺失已另报 problem，
            // 此处只在池可读时比对，避免重复/误报。
            if (report != null && typePool != null) {
                long lastPublicType = Axml.u32(data, pkgOff + 272);
                if (lastPublicType > typePool.strings.size())
                    report.problems.add("package " + packageName
                            + " lastPublicType=" + lastPublicType
                            + " > type pool count "
                            + typePool.strings.size());
            }
            if (report != null && keyPool != null) {
                long lastPublicKey = Axml.u32(data, pkgOff + 280);
                if (lastPublicKey > keyPool.strings.size())
                    report.problems.add("package " + packageName
                            + " lastPublicKey=" + lastPublicKey
                            + " > key pool count "
                            + keyPool.strings.size());
            }
            // 第一遍收集子 chunk 与 type spec（spec 可在 type 之后，
            // 不能因顺序而绕过 entryCount 对齐校验；缺 spec 同样报）
            List<int[]> subChunks = new ArrayList<int[]>();
            Map<Integer, Integer> specEntryCounts =
                    new HashMap<Integer, Integer>();
            int off = pkgOff + pkgHeader;
            int pkgEnd = pkgOff + pkgSize;
            while (off + 8 <= pkgEnd) {
                if (Thread.currentThread().isInterrupted())
                    throw new IllegalArgumentException("已取消（中断）");
                int ct = Axml.u16(data, off);
                int chs = Axml.u16(data, off + 2);
                long cs = Axml.u32(data, off + 4);
                if (report != null && ((off & 3) != 0 || (cs & 3) != 0)
                        && cs >= 8 && off + cs <= pkgEnd) {
                    report.warnings.add("package 子 chunk 0x"
                            + Integer.toHexString(ct) + "@" + off + " size="
                            + cs + " 未 4 字节对齐（系统按对齐偏移解析"
                            + "可能错位）");
                }
                if (cs < 8 || chs < 8 || cs < chs || off + cs > pkgEnd) {
                    problem(report, "bad package sub-chunk at " + off
                            + " type=0x" + Integer.toHexString(ct)
                            + " size=" + cs);
                    break;
                }
                subChunks.add(new int[]{off, (int) cs, chs, ct});
                if (ct == CHUNK_TYPE_SPEC) {
                    if (chs < 16 || cs < 16) {
                        problem(report, "type spec chunk at " + off
                                + " truncated: headerSize=" + chs
                                + " size=" + cs + " (need >= 16)");
                    } else {
                        int id = data[off + 8] & 0xff;
                        long entryCount = Axml.u32(data, off + 12);
                        if (id < 1 || id + typeIdOffset > 0xff) {
                            problem(report, "type spec typeId=" + id
                                    + " (+typeIdOffset " + typeIdOffset
                                    + ") out of range 1..255");
                        } else if (entryCount > 0x10000) {
                            // entryIndex 只容 16 位，超限别名截断
                            problem(report, "type spec id=" + id
                                    + " entryCount=" + entryCount
                                    + " > 0x10000 (entryIndex alias)");
                        } else if (cs < 16 + entryCount * 4) {
                            problem(report, "type spec id=" + id
                                    + " truncated: entryCount=" + entryCount
                                    + " needs " + (16 + entryCount * 4)
                                    + " bytes, chunk size=" + cs);
                        } else if (specEntryCounts.containsKey(id)) {
                            problem(report, "duplicate type spec id=" + id
                                    + " in package " + packageName);
                        } else {
                            specEntryCounts.put(id, (int) entryCount);
                        }
                    }
                }
                off += (int) cs;
            }
            if (off != pkgEnd && report != null && off < pkgEnd
                    && pkgEnd - off >= 8) {
                // 子 chunk 链未走完已在上面报 bad sub-chunk；尾部不足
                // 8 字节的残余同样明示
                report.warnings.add("package " + packageName
                        + " sub-chunks end at " + off
                        + " but package ends at " + pkgEnd);
            }
            // 第二遍按文件顺序解析 type chunk（configIndex 顺序不变）
            Map<Integer, Integer> configCounters =
                    new HashMap<Integer, Integer>();
            Set<String> seenConfigs = new HashSet<String>();
            for (int[] sub : subChunks) {
                if (sub[3] != CHUNK_TYPE) continue;
                if (report != null) report.typeChunks++;
                parseTypeChunk(data, t, sub[0], sub[1], sub[2], packageId,
                        packageName, typeIdOffset, typePool, keyPool,
                        specEntryCounts, configCounters, seenConfigs,
                        out, report);
            }
        }
        if (report != null) {
            report.packagesParsed = packages;
            if (packages != t.packageCount) {
                report.problems.add("header packageCount=" + t.packageCount
                        + " but found " + packages + " package chunk(s)");
            }
        }
        // 回填字符串值（索引越界时留空，由 checkConsistency 报告）
        for (LocatedEntry e : out) {
            if (!e.complex && e.dataType == VALUE_STRING
                    && e.dataValue < t.pool.strings.size()) {
                e.value = t.pool.strings.get((int) e.dataValue);
            }
        }
        return out;
    }

    private static void problem(ConsistencyReport report, String msg) {
        if (report != null) report.problems.add(msg);
        else throw new IllegalArgumentException(msg);
    }

    private static String readPackageName(byte[] data, int off) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 128 && off + i * 2 + 2 <= data.length; i++) {
            int ch = Axml.u16(data, off + i * 2);
            if (ch == 0) break;
            sb.append((char) ch);
        }
        return sb.toString();
    }

    private static Axml.Pool subPool(byte[] data, int pkgOff, int pkgSize,
                                     int relOff, String what,
                                     ConsistencyReport report) {
        if (relOff <= 0 || relOff >= pkgSize) {
            problem(report, what + " string pool "
                    + (relOff == 0 ? "missing (offset 0)"
                            : "offset out of package: " + relOff));
            return null;
        }
        int at = pkgOff + relOff;
        if (at + 8 > pkgOff + pkgSize
                || Axml.u16(data, at) != CHUNK_STRING_POOL) {
            problem(report, what + " string pool chunk type is not "
                    + "ResStringPool at package offset " + relOff);
            return null;
        }
        long size = Axml.u32(data, at + 4);
        if (size < 28 || relOff + size > pkgSize) {
            problem(report, what + " string pool chunk malformed size=" + size);
            return null;
        }
        byte[] chunk = new byte[(int) size];
        System.arraycopy(data, at, chunk, 0, (int) size);
        try {
            return Axml.Pool.parse(chunk);
        } catch (IllegalArgumentException e) {
            problem(report, what + " string pool parse failed: " + e.getMessage());
            return null;
        }
    }

    private static void parseTypeChunk(byte[] data, Table t, int off, int size,
                                       int headerSize, int packageId, String packageName,
                                       int typeIdOffset,
                                       Axml.Pool typePool, Axml.Pool keyPool,
                                       Map<Integer, Integer> specEntryCounts,
                                       Map<Integer, Integer> configCounters,
                                       Set<String> seenConfigs,
                                       List<LocatedEntry> out,
                                       ConsistencyReport report) {
        if (headerSize < 20 || off + headerSize > off + size) {
            problem(report, "type chunk at " + off + " headerSize=" + headerSize);
            return;
        }
        int rawTypeId = data[off + 8] & 0xff;
        int typeId = rawTypeId + typeIdOffset;
        if (rawTypeId < 1 || typeId > 0xff) {
            problem(report, "type chunk typeId=" + rawTypeId
                    + " (+typeIdOffset " + typeIdOffset
                    + ") out of range 1..255 at " + off);
            return;
        }
        int flags = data[off + 9] & 0xff;
        long entryCountL = Axml.u32(data, off + 12);
        long entriesStartL = Axml.u32(data, off + 16);
        if (entryCountL > 0x10000 || entriesStartL > size) {
            problem(report, "type chunk id=" + typeId + " entryCount=" + entryCountL
                    + " entriesStart=" + entriesStartL + " size=" + size
                    + (entryCountL > 0x10000
                            ? " (entryCount > 0x10000, entryIndex alias)"
                            : ""));
            return;
        }
        int entryCount = (int) entryCountL;
        int entriesStart = (int) entriesStartL;
        // config 校验：header 后须有完整 ResTable_config，缺失/截断
        // 不能静默按默认 config 解析（条目会落到错误 config）。
        long configSize = headerSize >= 24 ? Axml.u32(data, off + 20) : 0;
        if (headerSize < 24 || configSize < 28
                || 20 + configSize > headerSize) {
            problem(report, "type id=" + typeId + " config missing/truncated:"
                    + " headerSize=" + headerSize
                    + " configSize=" + configSize);
            return;
        }
        boolean sparseFlag = (flags & TYPE_FLAG_SPARSE) != 0;
        boolean offset16Flag = (flags & TYPE_FLAG_OFFSET16) != 0;
        int offsetTableBytes = entryCount * (offset16Flag ? 2 : 4);
        if (entriesStart < headerSize + offsetTableBytes) {
            problem(report, "type id=" + typeId + " entriesStart="
                    + entriesStart + " overlaps header/offset table"
                    + " (headerSize=" + headerSize + " offsetTableBytes="
                    + offsetTableBytes + ")");
            return;
        }
        // 重复 config：同 typeId 同 config 字节的后一个 chunk 运行时
        // 被前者遮蔽，改它不生效。记 warning 明示（编辑结果带
        // warning 降档），不静默假成功。
        {
            StringBuilder configKey = new StringBuilder();
            configKey.append(packageId).append('/').append(typeId).append('/');
            int configEnd = off + 20 + (int) configSize;
            int trimEnd = configEnd;
            while (trimEnd > off + 24 && data[trimEnd - 1] == 0) trimEnd--;
            for (int i = off + 24; i < trimEnd; i++)
                configKey.append(data[i] & 0xff).append(',');
            if (!seenConfigs.add(configKey.toString())
                    && report != null) {
                report.warnings.add("duplicate config for typeId=" + typeId
                        + " in package " + packageName
                        + ": later type chunk has identical config and is"
                        + " shadowed at runtime; editing it may not take"
                        + " effect");
            }
        }
        boolean sparse = (flags & TYPE_FLAG_SPARSE) != 0;
        boolean offset16 = (flags & TYPE_FLAG_OFFSET16) != 0;
        if (sparse && offset16) {
            problem(report, "type id=" + typeId
                    + " 同时设置 FLAG_SPARSE 与 FLAG_OFFSET16，编码不明确");
            return;
        }
        if ((flags & ~(TYPE_FLAG_SPARSE | TYPE_FLAG_OFFSET16)) != 0
                && report != null) {
            report.warnings.add("type id=" + typeId + " 未知 flags=0x"
                    + Integer.toHexString(flags) + "，按已知位解析");
        }
        Integer specCount = specEntryCounts.get(rawTypeId);
        if (specCount == null) {
            problem(report, "type id=" + typeId
                    + " has no type spec (missing spec chunk) in package "
                    + packageName);
        } else {
            // sparse 编码下 entryCount 是"有值的条目数"，小于 spec 的
            // 总条目数是正常形态（aapt2 sparse），不能按相等误判；
            // 只要求不超过 spec 总数（每个 sparse idx 另行校验 < spec）。
            // 非 sparse 时 entryCount 须与 spec 相等。
            if (sparse) {
                if (entryCount > specCount.intValue())
                    problem(report, "sparse type id=" + typeId
                            + " entryCount=" + entryCount
                            + " > type spec entryCount=" + specCount);
            } else if (specCount.intValue() != entryCount) {
                problem(report, "type id=" + typeId + " entryCount=" + entryCount
                        + " != type spec entryCount=" + specCount);
            }
        }
        Integer cfg = configCounters.get(typeId);
        int configIndex = cfg == null ? 0 : cfg.intValue();
        configCounters.put(typeId, configIndex + 1);
        String typeName = "";
        if (typePool != null) {
            if (rawTypeId - 1 < typePool.strings.size()) {
                typeName = typePool.strings.get(rawTypeId - 1);
            } else {
                problem(report, "typeId=" + typeId
                        + " has no type name: type pool count="
                        + typePool.strings.size());
            }
        }
        // entry offset 表紧跟 header
        int prevSparseIndex = -1;
        for (int i = 0; i < entryCount; i++) {
            if ((i & 0xfff) == 0 && Thread.currentThread().isInterrupted())
                throw new IllegalArgumentException("已取消（中断）");
            int entryIndex;
            long entryOff;
            if (sparse) {
                int at = off + headerSize + i * 4;
                if (at + 4 > off + size) {
                    problem(report, "sparse entry table truncated type id=" + typeId);
                    return;
                }
                entryIndex = Axml.u16(data, at);
                entryOff = (long) Axml.u16(data, at + 2) * 4;
                // sparse 表须按 idx 严格递增（系统二分查找），且 idx 在
                // spec 总条目数内；重复/乱序/越界都是畸形，不静默收。
                if (entryIndex <= prevSparseIndex) {
                    problem(report, "sparse type id=" + typeId
                            + " entry idx 未严格递增: " + prevSparseIndex
                            + " -> " + entryIndex);
                    continue;
                }
                prevSparseIndex = entryIndex;
                if (specCount != null
                        && entryIndex >= specCount.intValue()) {
                    problem(report, "sparse type id=" + typeId + " entry idx="
                            + entryIndex + " >= type spec entryCount="
                            + specCount);
                    continue;
                }
            } else if (offset16) {
                int at = off + headerSize + i * 2;
                if (at + 2 > off + size) {
                    problem(report, "offset16 entry table truncated type id=" + typeId);
                    return;
                }
                int v = Axml.u16(data, at);
                if (v == 0xffff) continue;
                entryIndex = i;
                entryOff = (long) v * 4;
            } else {
                int at = off + headerSize + i * 4;
                if (at + 4 > off + size) {
                    problem(report, "entry offset table truncated type id=" + typeId);
                    return;
                }
                long v = Axml.u32(data, at);
                if (v == 0xffffffffL) continue;
                entryIndex = i;
                entryOff = v;
            }
            long entryAtL = (long) off + entriesStart + entryOff;
            if (entryAtL < off || entryAtL + 8 > (long) off + size) {
                problem(report, "entry offset out of type chunk: type id=" + typeId
                        + " entryIndex=" + entryIndex + " offset=" + entryOff);
                continue;
            }
            int entryAt = (int) entryAtL;
            int entryFlags = Axml.u16(data, entryAt + 2);
            boolean compact = (entryFlags & ENTRY_COMPACT) != 0;
            // compact entry 是 8 字节 {u16 key, u16 flags, u32 data}：
            // entryAt+0 是 key 索引（不是 size），dataType 在 flags 高
            // 字节，data 在 entryAt+4。按普通 entry 读会把 data 当 key
            // 索引、把下一条目当 value，改值还会写错偏移损坏相邻条目。
            int entrySize = compact ? 8 : Axml.u16(data, entryAt);
            long keyIdx = compact ? Axml.u16(data, entryAt)
                    : Axml.u32(data, entryAt + 4);
            LocatedEntry e = new LocatedEntry();
            e.entryAt = entryAt;
            e.packageId = packageId;
            e.packageName = packageName;
            e.typeId = typeId;
            e.typeName = typeName;
            e.entryIndex = entryIndex;
            e.configIndex = configIndex;
            e.complex = (entryFlags & ENTRY_COMPLEX) != 0;
            if (keyPool != null) {
                if (keyIdx >= keyPool.strings.size()) {
                    problem(report, "entry key index " + keyIdx + " >= key pool count "
                            + keyPool.strings.size() + " (type id=" + typeId
                            + " entryIndex=" + entryIndex + ")");
                } else {
                    e.key = keyPool.strings.get((int) keyIdx);
                }
            }
            if (compact && e.complex) {
                problem(report, "entry 同时设置 FLAG_COMPACT 与 FLAG_COMPLEX: "
                        + e.describe());
                continue;
            }
            if (e.complex) {
                if (entrySize < 16 || entryAt + entrySize > off + size) {
                    problem(report, "complex entry truncated: " + e.describe());
                } else {
                    long parent = Axml.u32(data, entryAt + 8);
                    if (parent != 0) e.references.add(parent);
                    long mapCount = Axml.u32(data, entryAt + 12);
                    for (long mi = 0; mi < mapCount; mi++) {
                        long mapAt = (long) entryAt + entrySize + mi * 12;
                        if (mapAt + 12 > (long) off + size) {
                            problem(report, "bag map truncated: " + e.describe());
                            break;
                        }
                        long mapName = Axml.u32(data, (int) mapAt);
                        if (mapName != 0) e.references.add(mapName);
                        int valueType = data[(int) mapAt + 4 + 3] & 0xff;
                        if (valueType == VALUE_STRING) {
                            e.bagStringIndexes.add(Axml.u32(data, (int) mapAt + 8));
                        } else if (isReferenceType(valueType)) {
                            e.references.add(Axml.u32(data, (int) mapAt + 8));
                        }
                    }
                }
            } else if (compact) {
                // dataType 在 flags 高字节，data 在 entryAt+4（改值写这里）
                e.dataType = (entryFlags >>> 8) & 0xff;
                e.dataValue = Axml.u32(data, entryAt + 4);
                e.valueDataOff = entryAt + 4;
            } else {
                // Res_value 紧跟 entry 头，位置由 entrySize 决定（不假定 8）
                if (entrySize < 8 || entryAt + entrySize + 8 > off + size) {
                    problem(report, "simple entry truncated: " + e.describe());
                    continue;
                }
                int valueAt = entryAt + entrySize;
                int valueSize = Axml.u16(data, valueAt);
                if (valueSize != 8) {
                    problem(report, "entry value size=" + valueSize
                            + " (expected 8): " + e.describe());
                }
                e.dataType = data[valueAt + 3] & 0xff;
                e.dataValue = Axml.u32(data, valueAt + 4);
                e.valueDataOff = valueAt + 4;
            }
            if (!e.complex && isReferenceType(e.dataType)
                    && e.dataValue != 0) {
                e.references.add(e.dataValue);
            }
            out.add(e);
        }
    }


    // ------------------------------------------------------------------ arsc 真合并（v4.4.10）
    //
    // split 的 resources.arsc 与 base 同 packageId 时真合并子集：
    // 全局池并集（base 顺序在前、split 独有串追加，style 按索引同步
    // 重映射/冲突明示）、type/key 池并集、type spec entryCount 取
    // max 且 flags OR、type chunk 按 (typeId, config) 合并——新
    // config 整块并入，同 config 只补 base 缺失条目，相同条目记
    // identical，同条目不同值/不同 key/未知子 chunk/同 id 不同包名
    // 一律记 conflict 且不产出 data（调用方保留 base 并报 PARTIAL，
    // 不静默丢 split 资源）。split 独有 packageId 整包并入（全局串
    // 索引重映射）。重建后 checkConsistency 复检，不过不产出。

    public static class MergeResult {
        public byte[] data;
        public int addedTypeChunks;
        public int addedEntries;
        public int identicalEntries;
        public int addedPackages;
        public int addedGlobalStrings;
        public int addedKeys;
        public int addedTypeNames;
        public int specChanged;
        public int addedStyles;
        public int addedOtherEntries;
        public int headerChanged;
        public List<String> conflicts = new ArrayList<String>();
        public List<String> notes = new ArrayList<String>();
    }

    private static class MType {
        int rawId;
        byte[] config; // 归一化 config 字节（含 size 字段）
        Map<Integer, byte[]> entries = new java.util.TreeMap<Integer, byte[]>();
    }

    private static class MPkg {
        int id;
        String name = "";
        byte[] header;
        int typeIdOffset;
        int lastPublicType;
        int lastPublicKey;
        List<String> typeNames = new ArrayList<String>();
        List<String> keyNames = new ArrayList<String>();
        Map<Integer, int[]> specs = new java.util.TreeMap<Integer, int[]>();
        List<MType> types = new ArrayList<MType>();
        List<byte[]> others = new ArrayList<byte[]>();
        // 已知子 chunk 结构化（v4.4.12 真并集）；others 只留真未知
        Map<Integer, String> library = new java.util.TreeMap<Integer, String>();
        Map<String, MOverlayable> overlayables =
                new java.util.TreeMap<String, MOverlayable>();
        Map<Integer, Integer> stagedAliases =
                new java.util.TreeMap<Integer, Integer>();
    }

    private static class MOverlayable {
        String actor = "";
        // resId -> policy flags（同 id 多 flags 按位 OR 合成）
        Map<Integer, Integer> policies = new java.util.TreeMap<Integer, Integer>();
    }

    public static MergeResult mergeTables(byte[] base, byte[] split) {
        MergeResult r = new MergeResult();
        ConsistencyReport cb = checkConsistency(base);
        ConsistencyReport cs = checkConsistency(split);
        if (!cb.ok) { r.conflicts.add("base arsc 一致性不过: " + cb.problems); return r; }
        if (!cs.ok) { r.conflicts.add("split arsc 一致性不过: " + cs.problems); return r; }
        // 非规范结构 warning 升级冲突：重建会静默丢弃/移位，不假成功
        for (String w : cb.warnings)
            if (w.contains("duplicate config") || w.contains("未知 flags")
                    || w.contains("trailing"))
                r.conflicts.add("base arsc 非规范结构拒绝合并: " + w);
        for (String w : cs.warnings)
            if (w.contains("duplicate config") || w.contains("未知 flags")
                    || w.contains("trailing"))
                r.conflicts.add("split arsc 非规范结构拒绝合并: " + w);
        if (!r.conflicts.isEmpty()) return r;
        try {
            Table tb = Table.parse(base), ts = Table.parse(split);
            // 全局池并集按 (字符串, style) 身份：同串不同 style 追加
            // 重复索引，不污染 base 条目也不误报冲突
            List<String> mergedStrings = new ArrayList<String>(tb.pool.strings);
            List<List<int[]>> mergedStyles = new ArrayList<List<int[]>>();
            List<List<int[]>> baseStyles = parseStyles(tb.pool);
            for (int i = 0; i < mergedStrings.size(); i++)
                mergedStyles.add(i < baseStyles.size() ? baseStyles.get(i) : null);
            List<List<int[]>> splitStyles = parseStyles(ts.pool);
            Map<String, Integer> firstIdx = new HashMap<String, Integer>();
            for (int i = 0; i < mergedStrings.size(); i++)
                if (!firstIdx.containsKey(mergedStrings.get(i)))
                    firstIdx.put(mergedStrings.get(i), i);
            int[] globalRemap = new int[ts.pool.strings.size()];
            // span name 先按字符串身份映射到首索引（style 身份不影响 span 名）
            int[] spanRemap = new int[ts.pool.strings.size()];
            for (int i = 0; i < ts.pool.strings.size(); i++) {
                Integer j = firstIdx.get(ts.pool.strings.get(i));
                spanRemap[i] = j == null ? -1 : j;
            }
            for (int i = 0; i < ts.pool.strings.size(); i++) {
                String s = ts.pool.strings.get(i);
                List<int[]> spans = i < splitStyles.size()
                        ? splitStyles.get(i) : null;
                List<int[]> remapped = null;
                if (spans != null) {
                    remapped = new ArrayList<int[]>();
                    for (int[] sp : spans)
                        remapped.add(new int[]{sp[0] >= 0
                                && sp[0] < spanRemap.length
                                && spanRemap[sp[0]] >= 0
                                ? spanRemap[sp[0]] : sp[0], sp[1], sp[2]});
                }
                int found = -1;
                for (int j = 0; j < mergedStrings.size(); j++) {
                    if (!mergedStrings.get(j).equals(s)) continue;
                    List<int[]> ex = mergedStyles.get(j);
                    if (ex == null && remapped == null) { found = j; break; }
                    if (ex != null && remapped != null
                            && stylesEqual(ex, remapped)) { found = j; break; }
                }
                if (found < 0) {
                    found = mergedStrings.size();
                    mergedStrings.add(s);
                    mergedStyles.add(remapped);
                    r.addedGlobalStrings++;
                    if (remapped != null) r.addedStyles++;
                    if (!firstIdx.containsKey(s)) firstIdx.put(s, found);
                }
                globalRemap[i] = found;
            }
            if (!r.conflicts.isEmpty()) return r;

            List<MPkg> basePkgs = parsePackages(base, tb, r);
            List<MPkg> splitPkgs = parsePackages(split, ts, r);
            if (!r.conflicts.isEmpty()) return r;
            // 顶层未知 chunk：split 有而 base 无同字节者拒绝
            List<byte[]> baseOthers = topOthers(base, tb);
            for (byte[] o : topOthers(split, ts)) {
                boolean found = false;
                for (byte[] b : baseOthers) if (Arrays.equals(b, o)) found = true;
                if (!found) r.conflicts.add("split 顶层未知 chunk 0x"
                        + Integer.toHexString(Axml.u16(o, 0)) + " 无 base 对应，拒绝合并");
            }
            if (!r.conflicts.isEmpty()) return r;

            Map<Integer, MPkg> mergedById = new HashMap<Integer, MPkg>();
            List<MPkg> mergedPkgs = new ArrayList<MPkg>();
            for (MPkg p : basePkgs) { mergedPkgs.add(p); mergedById.put(p.id, p); }
            for (MPkg sp : splitPkgs) {
                MPkg mp = mergedById.get(sp.id);
                if (mp == null && sp.id == 1) {
                    r.conflicts.add("split 独有框架 packageId=0x01 拒绝并入");
                    return r;
                }
                if (mp == null) {
                    for (MPkg q : mergedPkgs)
                        if (q.name.equals(sp.name)) {
                            r.conflicts.add("split package 同名不同 id: "
                                    + sp.name + " 0x"
                                    + Integer.toHexString(sp.id) + " 拒绝并入");
                            return r;
                        }
                }
                if (mp == null) {
                    // 独有 package 整包并入：条目全局串索引重映射，key 池不变
                    for (MType t : sp.types)
                        for (Map.Entry<Integer, byte[]> e : t.entries.entrySet())
                            e.setValue(remapEntry(e.getValue(), null, globalRemap));
                    mergedPkgs.add(sp);
                    mergedById.put(sp.id, sp);
                    r.addedPackages++;
                    r.addedTypeChunks += sp.types.size();
                    for (MType t : sp.types) r.addedEntries += t.entries.size();
                    continue;
                }
                mergePackage(mp, sp, globalRemap, r);
                if (!r.conflicts.isEmpty()) return r;
            }
            // 合并后全局校验（build 前）：library/staged 的跨 package
            // 一致性单包内看不全（split 独有包整包并入、不同包各带
            // 一份 library 声明同一外部包等），须在合并结果上统一查；
            // 冲突进 conflicts 且不产 data。
            validateMergedPackages(mergedPkgs, r);
            if (!r.conflicts.isEmpty()) return r;

            // 拼装 table：头 + 全局池 + base 顶层未知 + packages
            Axml.Pool gp = new Axml.Pool();
            gp.strings = tb.pool.strings;
            gp.utf8 = tb.pool.utf8;
            gp.flags = tb.pool.flags;
            applyStyles(gp, mergedStyles);
            byte[] globalPool = gp.build(mergedStrings);
            if ((Axml.u32(globalPool, 16) & 1) != 0 && !isSorted(mergedStrings))
                Axml.put32(globalPool, 16, (int) Axml.u32(globalPool, 16) & ~1);
            java.io.ByteArrayOutputStream body = new java.io.ByteArrayOutputStream();
            body.write(globalPool);
            for (byte[] o : baseOthers) body.write(o);
            for (MPkg p : mergedPkgs) body.write(buildPackage(p));
            byte[] out = new byte[12 + body.size()];
            Axml.put16(out, 0, CHUNK_TABLE);
            Axml.put16(out, 2, 12);
            Axml.put32(out, 4, out.length);
            Axml.put32(out, 8, mergedPkgs.size());
            System.arraycopy(body.toByteArray(), 0, out, 12, body.size());
            ConsistencyReport cm = checkConsistency(out);
            if (!cm.ok) {
                r.conflicts.add("合并后 arsc 一致性不过，已丢弃: " + cm.problems);
                return r;
            }
            r.data = out;
            r.notes.add("arsc 真合并: 新增 package=" + r.addedPackages
                    + " typeChunk=" + r.addedTypeChunks + " 条目=" + r.addedEntries
                    + " 全局串=" + r.addedGlobalStrings
                    + " key=" + r.addedKeys + " style=" + r.addedStyles
                    + " type名=" + r.addedTypeNames
                    + " spec变更=" + r.specChanged
                    + " 子chunk条目=" + r.addedOtherEntries
                    + " 头变更=" + r.headerChanged
                    + " 相同条目=" + r.identicalEntries);
            return r;
        } catch (Exception e) {
            r.data = null;
            r.conflicts.add("arsc 合并失败: " + e.getMessage());
            return r;
        }
    }

    /**
     * 合并后全局校验（build 前，冲突进 r.conflicts、调用方不产 data）：
     * library 跨包一致——pid 命中表内 package（含本包）时名须与该
     * package 名一致，pid=1 名须为 android，同名不同 pid / 同 pid
     * 不同名跨包冲突；staged alias 两端 type 字节不得为 0，
     * finalized 不得本身是 staged key（断链/环），staged 不得是
     * 已定义条目（合并后 types 的 entries，含 typeIdOffset）。
     */
    private static void validateMergedPackages(List<MPkg> pkgs,
                                               MergeResult r) {
        Map<Integer, MPkg> byId = new HashMap<Integer, MPkg>();
        for (MPkg p : pkgs) byId.put(p.id, p);
        Map<Integer, String> libNameByPid = new HashMap<Integer, String>();
        Map<String, Integer> libPidByName = new HashMap<String, Integer>();
        for (MPkg p : pkgs) {
            for (Map.Entry<Integer, String> e : p.library.entrySet()) {
                int pid = e.getKey();
                String name = e.getValue();
                if (pid == 1 && !"android".equals(name))
                    r.conflicts.add("package " + p.name
                            + " library packageId=0x01 名须为 android，实际 "
                            + name + "，拒绝合并");
                MPkg target = byId.get(pid);
                if (target != null && !target.name.equals(name))
                    r.conflicts.add("package " + p.name
                            + " library packageId=0x"
                            + Integer.toHexString(pid) + " 名 " + name
                            + " 与表内 package 名 " + target.name
                            + (pid == p.id ? "（本包）" : "")
                            + " 不一致，拒绝合并");
                String prevName = libNameByPid.put(pid, name);
                if (prevName != null && !prevName.equals(name))
                    r.conflicts.add("library packageId=0x"
                            + Integer.toHexString(pid)
                            + " 跨 package 名不一致: " + prevName
                            + " / " + name + "（见于 package " + p.name
                            + "），拒绝合并");
                Integer prevPid = libPidByName.put(name, pid);
                if (prevPid != null && prevPid.intValue() != pid)
                    r.conflicts.add("library 名 " + name
                            + " 跨 package 对应两个 packageId: 0x"
                            + Integer.toHexString(prevPid) + " / 0x"
                            + Integer.toHexString(pid)
                            + "（见于 package " + p.name + "），拒绝合并");
            }
            // 已定义条目 resId 集合（有效 typeId = rawId + typeIdOffset）
            Set<Integer> defined = new HashSet<Integer>();
            for (MType t : p.types) {
                int effType = t.rawId + p.typeIdOffset;
                if (effType < 1 || effType > 0xff) continue;
                for (Integer idx : t.entries.keySet())
                    if (idx >= 0 && idx <= 0xffff)
                        defined.add((p.id << 24) | (effType << 16) | idx);
            }
            for (Map.Entry<Integer, Integer> e
                    : p.stagedAliases.entrySet()) {
                int staged = e.getKey();
                int fin = e.getValue();
                String pair = String.format(Locale.ROOT,
                        "0x%08x->0x%08x", staged, fin);
                if (((staged >>> 16) & 0xff) == 0
                        || ((fin >>> 16) & 0xff) == 0)
                    r.conflicts.add("package " + p.name
                            + " staged alias " + pair
                            + " 两端 type 字节不得为 0，拒绝合并");
                if (p.stagedAliases.containsKey(fin))
                    r.conflicts.add("package " + p.name
                            + " staged alias " + pair + " 的 finalized 0x"
                            + String.format(Locale.ROOT, "%08x", fin)
                            + " 本身是 staged key（断链/环），拒绝合并");
                if (defined.contains(staged))
                    r.conflicts.add("package " + p.name
                            + " staged alias " + pair + " 的 staged 0x"
                            + String.format(Locale.ROOT, "%08x", staged)
                            + " 已是已定义条目，拒绝合并");
            }
        }
    }

    /** 已知子 chunk 真并集：library 按 packageId、overlayable 按 name
     *  （同 name 不同 actor 冲突；同 resId 不同 flags 按位 OR；同 resId
     *  出现在两个 name 冲突；resId 包字节须等于本 packageId）、
     *  staged alias 按 stagedResId。引用均为 resId/packageId，不涉池重映射。 */
    private static void mergeOthers(MPkg mp, MPkg sp, MergeResult r) {
        for (Map.Entry<Integer, String> e : sp.library.entrySet()) {
            String cur = mp.library.get(e.getKey());
            if (cur == null) {
                for (Map.Entry<Integer, String> b : mp.library.entrySet())
                    if (b.getValue().equals(e.getValue())) {
                        r.conflicts.add("package " + mp.name + " library 名 "
                                + e.getValue() + " 对应两个 packageId，拒绝合并");
                        return;
                    }
                mp.library.put(e.getKey(), e.getValue());
                r.addedOtherEntries++;
            } else if (!cur.equals(e.getValue())) {
                r.conflicts.add("package " + mp.name + " library packageId=0x"
                        + Integer.toHexString(e.getKey()) + " 名不同: base="
                        + cur + " split=" + e.getValue());
                return;
            }
        }
        for (Map.Entry<Integer, Integer> e : sp.stagedAliases.entrySet()) {
            Integer cur = mp.stagedAliases.get(e.getKey());
            if (cur == null) {
                mp.stagedAliases.put(e.getKey(), e.getValue());
                r.addedOtherEntries++;
            } else if (!cur.equals(e.getValue())) {
                r.conflicts.add("package " + mp.name + " staged alias 0x"
                        + Integer.toHexString(e.getKey()) + " finalized 不同");
                return;
            }
        }
        // resId -> 已属 overlayable name（跨 name 重复定义冲突）
        Map<Integer, String> owner = new HashMap<Integer, String>();
        for (Map.Entry<String, MOverlayable> e : mp.overlayables.entrySet())
            for (Integer id : e.getValue().policies.keySet())
                owner.put(id, e.getKey());
        for (Map.Entry<String, MOverlayable> e : sp.overlayables.entrySet()) {
            MOverlayable cur = mp.overlayables.get(e.getKey());
            if (cur != null && !cur.actor.equals(e.getValue().actor)) {
                r.conflicts.add("package " + mp.name + " overlayable "
                        + e.getKey() + " actor 不同: base=" + cur.actor
                        + " split=" + e.getValue().actor);
                return;
            }
            if (cur == null) {
                cur = new MOverlayable();
                cur.actor = e.getValue().actor;
                mp.overlayables.put(e.getKey(), cur);
                if (e.getValue().policies.isEmpty()) r.addedOtherEntries++; // 空 overlayable 新增计数
            }
            for (Map.Entry<Integer, Integer> p
                    : e.getValue().policies.entrySet()) {
                int id = p.getKey();
                if ((id >>> 24) != (mp.id & 0xff)) {
                    r.conflicts.add("package " + mp.name + " overlayable "
                            + e.getKey() + " resId 0x"
                            + Integer.toHexString(id) + " 包字节不符");
                    return;
                }
                String own = owner.get(id);
                if (own != null && !own.equals(e.getKey())) {
                    r.conflicts.add("package " + mp.name + " resId 0x"
                            + Integer.toHexString(id)
                            + " 同时属 overlayable " + own + " 与 "
                            + e.getKey() + "，拒绝合并");
                    return;
                }
                Integer flags = cur.policies.get(id);
                if (flags == null) {
                    cur.policies.put(id, p.getValue());
                    owner.put(id, e.getKey());
                    r.addedOtherEntries++;
                } else if ((flags | p.getValue()) != flags) {
                    cur.policies.put(id, flags | p.getValue());
                    r.addedOtherEntries++;
                }
            }
        }
    }

    private static void mergePackage(MPkg mp, MPkg sp, int[] globalRemap,
                                     MergeResult r) {
        if (!mp.name.equals(sp.name)) {
            r.conflicts.add("packageId=0x" + Integer.toHexString(mp.id)
                    + " 包名不同: base=" + mp.name + " split=" + sp.name);
            return;
        }
        if (mp.typeIdOffset != sp.typeIdOffset) {
            r.conflicts.add("package " + mp.name + " typeIdOffset 不同: base="
                    + mp.typeIdOffset + " split=" + sp.typeIdOffset);
            return;
        }
        for (byte[] o : sp.others) {
            boolean found = false;
            for (byte[] b : mp.others) if (Arrays.equals(b, o)) found = true;
            if (!found) r.conflicts.add("package " + mp.name + " split 未知子 chunk 0x"
                    + Integer.toHexString(Axml.u16(o, 0)) + " 无 base 对应，拒绝合并");
        }
        if (!r.conflicts.isEmpty()) return;
        mergeOthers(mp, sp, r);
        if (!r.conflicts.isEmpty()) return;
        // 跨 config 同 (typeId,entryIndex) key 名一致性（含包内自洽）
        {
            Map<String, String> byIdx = new HashMap<String, String>();
            Map<String, Integer> byKey = new HashMap<String, Integer>();
            MPkg[] both = new MPkg[]{mp, sp};
            for (MPkg pkg : both) {
                for (MType t : pkg.types) {
                    for (Map.Entry<Integer, byte[]> e : t.entries.entrySet()) {
                        int ki = entryKeyIndex(e.getValue());
                        String kn = ki >= 0 && ki < pkg.keyNames.size()
                                ? pkg.keyNames.get(ki) : "#" + ki;
                        String idxKey = t.rawId + ":" + e.getKey();
                        String prev = byIdx.put(idxKey, kn);
                        if (prev != null && !prev.equals(kn))
                            r.conflicts.add("package " + mp.name + " typeId="
                                    + t.rawId + " entryIndex=" + e.getKey()
                                    + " 跨 config key 名不同: " + prev
                                    + " / " + kn);
                        String keyKey = t.rawId + ":" + kn;
                        Integer prevIdx = byKey.put(keyKey, e.getKey());
                        if (prevIdx != null && !prevIdx.equals(e.getKey()))
                            r.conflicts.add("package " + mp.name + " typeId="
                                    + t.rawId + " key 名 " + kn
                                    + " 对应多个 entryIndex: " + prevIdx
                                    + " / " + e.getKey());
                    }
                }
            }
            if (!r.conflicts.isEmpty()) return;
        }
        // lastPublic 拖带判定须用合并前的 base 池大小/界（见下方扩界）
        int baseTypeCount = mp.typeNames.size();
        int baseKeyCount = mp.keyNames.size();
        int baseLastType = mp.lastPublicType;
        int baseLastKey = mp.lastPublicKey;
        // type 名按 rawId-1 对位并集
        int typeNameCount = Math.max(mp.typeNames.size(), sp.typeNames.size());
        List<String> mergedTypeNames = new ArrayList<String>();
        for (int i = 0; i < typeNameCount; i++) {
            String a = i < mp.typeNames.size() ? mp.typeNames.get(i) : "";
            String b = i < sp.typeNames.size() ? sp.typeNames.get(i) : "";
            if (!a.isEmpty() && !b.isEmpty() && !a.equals(b)) {
                r.conflicts.add("package " + mp.name + " typeId=" + (i + 1)
                        + " type 名不同: base=" + a + " split=" + b);
                return;
            }
            if (a.isEmpty() && !b.isEmpty()) r.addedTypeNames++;
            mergedTypeNames.add(a.isEmpty() ? b : a);
        }
        mp.typeNames = mergedTypeNames;
        // key 池并集（base 在前，split 独有追加）+ 重映射
        Map<String, Integer> keyIdx = new HashMap<String, Integer>();
        for (int i = 0; i < mp.keyNames.size(); i++)
            if (!keyIdx.containsKey(mp.keyNames.get(i))) keyIdx.put(mp.keyNames.get(i), i);
        int[] keyRemap = new int[sp.keyNames.size()];
        for (int i = 0; i < sp.keyNames.size(); i++) {
            Integer j = keyIdx.get(sp.keyNames.get(i));
            if (j == null) {
                j = mp.keyNames.size();
                mp.keyNames.add(sp.keyNames.get(i));
                r.addedKeys++;
                keyIdx.put(sp.keyNames.get(i), j);
            }
            keyRemap[i] = j;
        }
        // lastPublicType/Key 随并集（count 排他上界语义；两边 0 保持 0，
        // 不设为池大小造假全 public）。扩界拖带判定：新界覆盖到的
        // base 名中，既非 base public、也非 split public 的，是被
        // 单界连带划入的 base private（典型：split public key
        // append 在 base 池尾，界跳过中间的 base private key）；
        // 名单非空保守拒绝并点名，不静默改其 public 属性。界内
        // 新增若全是 split public（同名 key / 同位 type）或 append
        // 的 split public 名，则无拖带，正常扩界。
        int newLastType = Math.min(Math.max(baseLastType,
                sp.lastPublicType), mp.typeNames.size());
        int newLastKey = baseLastKey;
        for (int i = 0; i < sp.lastPublicKey && i < keyRemap.length; i++)
            newLastKey = Math.max(newLastKey, keyRemap[i] + 1);
        newLastKey = Math.min(newLastKey, mp.keyNames.size());
        List<String> draggedTypes = new ArrayList<String>();
        for (int i = baseLastType;
                i < newLastType && i < baseTypeCount; i++) {
            String name = mp.typeNames.get(i);
            if (name.isEmpty()) continue;
            boolean splitPublic = i < sp.lastPublicType
                    && i < sp.typeNames.size()
                    && name.equals(sp.typeNames.get(i));
            if (!splitPublic && !draggedTypes.contains(name))
                draggedTypes.add(name);
        }
        java.util.Set<String> splitPublicKeys =
                new java.util.HashSet<String>();
        for (int i = 0; i < sp.lastPublicKey
                && i < sp.keyNames.size(); i++)
            splitPublicKeys.add(sp.keyNames.get(i));
        List<String> draggedKeys = new ArrayList<String>();
        for (int i = baseLastKey;
                i < newLastKey && i < baseKeyCount; i++) {
            String name = mp.keyNames.get(i);
            if (!splitPublicKeys.contains(name)
                    && !draggedKeys.contains(name))
                draggedKeys.add(name);
        }
        if (!draggedTypes.isEmpty() || !draggedKeys.isEmpty()) {
            r.conflicts.add("package " + mp.name
                    + " lastPublic 扩界会拖带 base private 变 public"
                    + (draggedKeys.isEmpty() ? ""
                            : " key=" + draggedKeys)
                    + (draggedTypes.isEmpty() ? ""
                            : " type=" + draggedTypes)
                    + "（单界无法精确表达），保守拒绝合并");
            return;
        }
        if (newLastType != baseLastType) {
            mp.lastPublicType = newLastType;
            r.headerChanged++;
            r.notes.add("lastPublicType 界随 type 并集扩到 " + newLastType
                    + "（无 base private type 被拖带）");
        }
        if (newLastKey != baseLastKey) {
            mp.lastPublicKey = newLastKey;
            r.headerChanged++;
            r.notes.add("lastPublicKey 界随 key 并集扩到 " + newLastKey
                    + "（无 base private key 被拖带：界内新增均为"
                    + " split public key）");
        }
        // spec 并集
        for (Map.Entry<Integer, int[]> e : sp.specs.entrySet()) {
            int[] cur = mp.specs.get(e.getKey());
            if (cur == null) {
                mp.specs.put(e.getKey(), e.getValue().clone());
                r.specChanged++;
            } else {
                int[] merged = new int[Math.max(cur.length, e.getValue().length)];
                for (int i = 0; i < merged.length; i++) {
                    int a = i < cur.length ? cur[i] : 0;
                    int b = i < e.getValue().length ? e.getValue()[i] : 0;
                    merged[i] = a | b;
                }
                if (!Arrays.equals(cur, merged)) r.specChanged++;
                mp.specs.put(e.getKey(), merged);
            }
        }
        // spec 扩到覆盖 split 条目下标（feature split 条目可能超出 base spec）
        for (MType st : sp.types) {
            int need = 0;
            for (Integer idx : st.entries.keySet()) need = Math.max(need, idx + 1);
            int[] cur = mp.specs.get(st.rawId);
            if (cur == null) { mp.specs.put(st.rawId, new int[need]); r.specChanged++; }
            else if (cur.length < need) {
                mp.specs.put(st.rawId, Arrays.copyOf(cur, need));
                r.specChanged++;
            }
        }
        // type chunk 按 (rawId, config) 合并
        for (MType st : sp.types) {
            MType mt = null;
            for (MType t : mp.types)
                if (t.rawId == st.rawId && Arrays.equals(t.config, st.config)) mt = t;
            if (mt == null) {
                MType nt = new MType();
                nt.rawId = st.rawId;
                nt.config = st.config;
                for (Map.Entry<Integer, byte[]> e : st.entries.entrySet())
                    nt.entries.put(e.getKey(),
                            remapEntry(e.getValue(), keyRemap, globalRemap));
                mp.types.add(nt);
                r.addedTypeChunks++;
                r.addedEntries += nt.entries.size();
                continue;
            }
            for (Map.Entry<Integer, byte[]> e : st.entries.entrySet()) {
                byte[] remapped = remapEntry(e.getValue(), keyRemap, globalRemap);
                byte[] cur = mt.entries.get(e.getKey());
                if (cur == null) {
                    mt.entries.put(e.getKey(), remapped);
                    r.addedEntries++;
                } else if (Arrays.equals(cur, remapped)) {
                    r.identicalEntries++;
                } else {
                    r.conflicts.add("package " + mp.name + " typeId=" + st.rawId
                            + " entryIndex=" + e.getKey()
                            + " 同 config 条目值不同，拒绝覆盖 base");
                }
            }
        }
    }

    private static int entryKeyIndex(byte[] blob) {
        int flags = Axml.u16(blob, 2);
        if ((flags & ENTRY_COMPACT) != 0) return Axml.u16(blob, 0);
        return (int) Axml.u32(blob, 4);
    }

    /** 条目 blob 重映射 key 索引与字符串值全局索引；keyRemap=null 表示 key 不变。 */
    private static byte[] remapEntry(byte[] blob, int[] keyRemap, int[] globalRemap) {
        byte[] out = blob.clone();
        int flags = Axml.u16(out, 2);
        boolean compact = (flags & ENTRY_COMPACT) != 0;
        boolean complex = (flags & ENTRY_COMPLEX) != 0;
        if (keyRemap != null) {
            if (compact) {
                int k = Axml.u16(out, 0);
                if (k >= keyRemap.length)
                    throw new IllegalArgumentException("compact entry key 索引越界 " + k);
                if (keyRemap[k] > 0xffff)
                    throw new IllegalArgumentException("合并后 key 索引超 compact 上限");
                Axml.put16(out, 0, keyRemap[k]);
            } else {
                long k = Axml.u32(out, 4);
                if (k >= keyRemap.length)
                    throw new IllegalArgumentException("entry key 索引越界 " + k);
                Axml.put32(out, 4, keyRemap[(int) k]);
            }
        }
        if (complex) {
            int entrySize = Axml.u16(out, 0);
            long mapCount = Axml.u32(out, 12);
            for (long i = 0; i < mapCount; i++) {
                int at = entrySize + (int) i * 12;
                if ((out[at + 7] & 0xff) == VALUE_STRING) {
                    long v = Axml.u32(out, at + 8);
                    if (v >= globalRemap.length)
                        throw new IllegalArgumentException("bag 字符串索引越界 " + v);
                    Axml.put32(out, at + 8, globalRemap[(int) v]);
                }
            }
        } else if (compact) {
            if (((flags >>> 8) & 0xff) == VALUE_STRING) {
                long v = Axml.u32(out, 4);
                if (v >= globalRemap.length)
                    throw new IllegalArgumentException("compact 字符串索引越界 " + v);
                Axml.put32(out, 4, globalRemap[(int) v]);
            }
        } else {
            int entrySize = Axml.u16(out, 0);
            if ((out[entrySize + 3] & 0xff) == VALUE_STRING) {
                long v = Axml.u32(out, entrySize + 4);
                if (v >= globalRemap.length)
                    throw new IllegalArgumentException("字符串索引越界 " + v);
                Axml.put32(out, entrySize + 4, globalRemap[(int) v]);
            }
        }
        return out;
    }

    private static List<List<int[]>> parseStyles(Axml.Pool pool) {
        List<List<int[]>> out = new ArrayList<List<int[]>>();
        for (int i = 0; i < pool.styleCount; i++) {
            List<int[]> spans = null;
            int pos = pool.styleOffsets[i];
            while (pos + 4 <= pool.styleData.length) {
                long name = Axml.u32(pool.styleData, pos);
                if (name == 0xffffffffL) break;
                if (pos + 12 > pool.styleData.length) break;
                if (spans == null) spans = new ArrayList<int[]>();
                spans.add(new int[]{(int) name,
                        (int) Axml.u32(pool.styleData, pos + 4),
                        (int) Axml.u32(pool.styleData, pos + 8)});
                pos += 12;
            }
            out.add(spans);
        }
        return out;
    }

    private static boolean stylesEqual(List<int[]> a, List<int[]> b) {
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++)
            if (!Arrays.equals(a.get(i), b.get(i))) return false;
        return true;
    }

    private static void applyStyles(Axml.Pool pool, List<List<int[]>> styles) {
        int count = 0;
        for (int i = 0; i < styles.size(); i++)
            if (styles.get(i) != null) count = i + 1;
        pool.styleCount = count;
        if (count == 0) {
            pool.styleOffsets = new int[0];
            pool.styleData = new byte[0];
            return;
        }
        java.io.ByteArrayOutputStream data = new java.io.ByteArrayOutputStream();
        pool.styleOffsets = new int[count];
        for (int i = 0; i < count; i++) {
            pool.styleOffsets[i] = data.size();
            List<int[]> spans = styles.get(i);
            if (spans != null) for (int[] sp : spans) {
                write32(data, sp[0]); write32(data, sp[1]); write32(data, sp[2]);
            }
            write32(data, -1);
        }
        pool.styleData = data.toByteArray();
    }

    private static void write32(java.io.ByteArrayOutputStream out, int v) {
        out.write(v & 0xff); out.write((v >>> 8) & 0xff);
        out.write((v >>> 16) & 0xff); out.write((v >>> 24) & 0xff);
    }

    private static List<byte[]> topOthers(byte[] data, Table t) {
        List<byte[]> out = new ArrayList<byte[]>();
        for (int i = 0; i < t.chunkOffs.size(); i++) {
            int ct = t.chunkTypes.get(i);
            if (ct == CHUNK_STRING_POOL || ct == CHUNK_PACKAGE) continue;
            out.add(Arrays.copyOfRange(data, t.chunkOffs.get(i),
                    t.chunkOffs.get(i) + t.chunkSizes.get(i)));
        }
        return out;
    }

    private static List<MPkg> parsePackages(byte[] data, Table t, MergeResult r) {
        List<MPkg> out = new ArrayList<MPkg>();
        for (int c = 0; c < t.chunkOffs.size(); c++) {
            if (t.chunkTypes.get(c) != CHUNK_PACKAGE) continue;
            int pkgOff = t.chunkOffs.get(c), pkgSize = t.chunkSizes.get(c);
            int pkgHeader = Axml.u16(data, pkgOff + 2);
            MPkg p = new MPkg();
            p.id = (int) Axml.u32(data, pkgOff + 8);
            p.name = readPackageName(data, pkgOff + 12);
            p.header = Arrays.copyOfRange(data, pkgOff, pkgOff + pkgHeader);
            p.lastPublicType = (int) Axml.u32(data, pkgOff + 272);
            p.lastPublicKey = (int) Axml.u32(data, pkgOff + 280);
            p.typeIdOffset = (int) Axml.u32(data, pkgOff + 284);
            Axml.Pool typePool = subPool(data, pkgOff, pkgSize,
                    (int) Axml.u32(data, pkgOff + 268), "type", null);
            Axml.Pool keyPool = subPool(data, pkgOff, pkgSize,
                    (int) Axml.u32(data, pkgOff + 276), "key", null);
            if (typePool == null || keyPool == null)
                throw new IllegalArgumentException("package " + p.name + " type/key 池缺失");
            if (typePool.styleCount > 0 || keyPool.styleCount > 0)
                throw new IllegalArgumentException("package " + p.name
                        + " type/key 池带 style，拒绝合并");
            p.typeNames = new ArrayList<String>(typePool.strings);
            p.keyNames = new ArrayList<String>(keyPool.strings);
            if (p.lastPublicType < 0
                    || p.lastPublicType > p.typeNames.size()
                    || p.lastPublicKey < 0
                    || p.lastPublicKey > p.keyNames.size())
                r.conflicts.add("package " + p.name + " lastPublicType/Key 越界: "
                        + p.lastPublicType + "/" + p.typeNames.size() + " "
                        + p.lastPublicKey + "/" + p.keyNames.size()
                        + "，拒绝合并");
            int off = pkgOff + pkgHeader, pkgEnd = pkgOff + pkgSize;
            int poolChunks = 0;
            java.util.Set<String> seenTypeCfg = new java.util.HashSet<String>();
            while (off + 8 <= pkgEnd) {
                int ct = Axml.u16(data, off);
                int chs = Axml.u16(data, off + 2);
                int cs = (int) Axml.u32(data, off + 4);
                if (cs < 8 || off + cs > pkgEnd) break;
                if (ct == CHUNK_STRING_POOL) {
                    // type/key 池已单独解析；多于两个池是额外池，
                    // 重建会静默丢弃，拒绝合并明示
                    if (++poolChunks > 2)
                        r.conflicts.add("package " + p.name
                                + " 有额外 string pool 子 chunk，拒绝合并");
                } else if (ct == CHUNK_TYPE_SPEC) {
                    int id = data[off + 8] & 0xff;
                    int count = (int) Axml.u32(data, off + 12);
                    int[] flags = new int[count];
                    for (int i = 0; i < count; i++)
                        flags[i] = (int) Axml.u32(data, off + 16 + i * 4);
                    if (p.specs.put(id, flags) != null)
                        r.conflicts.add("package " + p.name
                                + " 重复 type spec id=" + id + "，拒绝合并");
                } else if (ct == CHUNK_TYPE) {
                    MType mt = parseMType(data, off, cs, chs);
                    // 重复 (typeId,config)：运行时认首个、合并认后者
                    // 会假 identical，拒绝合并明示
                    String cfgKey = mt.rawId + ":"
                            + Arrays.toString(mt.config);
                    if (!seenTypeCfg.add(cfgKey))
                        r.conflicts.add("package " + p.name
                                + " 重复 type chunk typeId=" + mt.rawId
                                + " 同 config，拒绝合并");
                    p.types.add(mt);
                } else if (ct == CHUNK_LIBRARY || ct == CHUNK_OVERLAYABLE
                        || ct == CHUNK_STAGED_ALIAS) {
                    parseOtherChunk(p, data, off, cs, chs, r);
                } else {
                    p.others.add(Arrays.copyOfRange(data, off, off + cs));
                }
                off += cs;
            }
            if (off != pkgEnd)
                r.conflicts.add("package " + p.name
                        + " 子 chunk 链未走满/尾部残余 " + (pkgEnd - off)
                        + " 字节，拒绝合并");
            for (MPkg q : out)
                if (q.id == p.id)
                    r.conflicts.add("重复 packageId=0x"
                            + Integer.toHexString(p.id) + "，拒绝合并");
            out.add(p);
        }
        return out;
    }

    private static MType parseMType(byte[] data, int off, int size, int headerSize) {
        MType t = new MType();
        t.rawId = data[off + 8] & 0xff;
        int flags = data[off + 9] & 0xff;
        int entryCount = (int) Axml.u32(data, off + 12);
        int entriesStart = (int) Axml.u32(data, off + 16);
        int configSize = (int) Axml.u32(data, off + 20);
        byte[] config = Arrays.copyOfRange(data, off + 20, off + 20 + configSize);
        int trim = config.length;
        while (trim > 28 && config[trim - 1] == 0) trim--;
        trim = Math.min(config.length, (trim + 3) & ~3);
        t.config = Arrays.copyOf(config, trim);
        Axml.put32(t.config, 0, trim);
        boolean sparse = (flags & TYPE_FLAG_SPARSE) != 0;
        boolean offset16 = (flags & TYPE_FLAG_OFFSET16) != 0;
        for (int i = 0; i < entryCount; i++) {
            int entryIndex; long entryOff;
            if (sparse) {
                int at = off + headerSize + i * 4;
                entryIndex = Axml.u16(data, at);
                entryOff = (long) Axml.u16(data, at + 2) * 4;
            } else if (offset16) {
                int v = Axml.u16(data, off + headerSize + i * 2);
                if (v == 0xffff) continue;
                entryIndex = i; entryOff = (long) v * 4;
            } else {
                long v = Axml.u32(data, off + headerSize + i * 4);
                if (v == 0xffffffffL) continue;
                entryIndex = i; entryOff = v;
            }
            int entryAt = off + entriesStart + (int) entryOff;
            int entryFlags = Axml.u16(data, entryAt + 2);
            int blobLen;
            if ((entryFlags & ENTRY_COMPACT) != 0) {
                blobLen = 8;
            } else if ((entryFlags & ENTRY_COMPLEX) != 0) {
                blobLen = Axml.u16(data, entryAt)
                        + (int) Axml.u32(data, entryAt + 12) * 12;
            } else {
                blobLen = Axml.u16(data, entryAt) + 8;
            }
            if (blobLen < 8 || entryAt + blobLen > off + size)
                throw new IllegalArgumentException("typeId=" + t.rawId
                        + " entryIndex=" + entryIndex + " 条目越界");
            if (t.entries.put(entryIndex,
                    Arrays.copyOfRange(data, entryAt, entryAt + blobLen)) != null)
                throw new IllegalArgumentException("typeId=" + t.rawId
                        + " 重复 entryIndex=" + entryIndex);
        }
        return t;
    }

    private static String readChar16(byte[] d, int off, int chars) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < chars; i++) {
            int c = Axml.u16(d, off + i * 2);
            if (c == 0) break;
            sb.append((char) c);
        }
        return sb.toString();
    }

    private static void writeChar16(byte[] d, int off, int chars, String s) {
        for (int i = 0; i < chars && i < s.length(); i++)
            Axml.put16(d, off + i * 2, s.charAt(i));
    }

    /** 解析 library/overlayable/staged alias 并校验自洽；畸形记冲突。 */
    private static void parseOtherChunk(MPkg p, byte[] data, int off,
                                        int size, int headerSize,
                                        MergeResult r) {
        int ct = Axml.u16(data, off);
        String bad = "package " + p.name + " 子 chunk 0x"
                + Integer.toHexString(ct) + " 畸形，拒绝合并";
        if (ct == CHUNK_LIBRARY) {
            if (headerSize != 12 || size < headerSize) {
                r.conflicts.add(bad); return;
            }
            long count = Axml.u32(data, off + 8);
            if (headerSize + count * 260 != size) {
                r.conflicts.add(bad); return;
            }
            for (int i = 0; i < count; i++) {
                int at = off + headerSize + i * 260;
                int pid = (int) Axml.u32(data, at);
                String name = readChar16(data, at + 4, 128);
                if (pid < 1 || pid > 255 || name.isEmpty())
                    r.conflicts.add("package " + p.name
                            + " library packageId 非法 0x"
                            + Integer.toHexString(pid) + "，拒绝合并");
                String cur = p.library.put(pid, name);
                if (cur != null && !cur.equals(name))
                    r.conflicts.add("package " + p.name
                            + " library packageId 重复且名不同，拒绝合并");
                for (Map.Entry<Integer, String> e : p.library.entrySet())
                    if (e.getKey() != pid && e.getValue().equals(name))
                        r.conflicts.add("package " + p.name + " library 名 "
                                + name + " 对应两个 packageId，拒绝合并");
            }
        } else if (ct == CHUNK_STAGED_ALIAS) {
            if (headerSize != 12 || size < headerSize) {
                r.conflicts.add(bad); return;
            }
            long count = Axml.u32(data, off + 8);
            if (headerSize + count * 8 != size) {
                r.conflicts.add(bad); return;
            }
            for (int i = 0; i < count; i++) {
                int at = off + headerSize + i * 8;
                int staged = (int) Axml.u32(data, at);
                int fin = (int) Axml.u32(data, at + 4);
                if (staged == fin
                        || (staged >>> 24) != (p.id & 0xff)
                        || (fin >>> 24) != (p.id & 0xff))
                    r.conflicts.add("package " + p.name
                            + " staged alias 自指/包字节不符 0x"
                            + Integer.toHexString(staged) + "->0x"
                            + Integer.toHexString(fin) + "，拒绝合并");
                Integer cur = p.stagedAliases.put(staged, fin);
                if (cur != null && cur != fin)
                    r.conflicts.add("package " + p.name
                            + " staged alias 重复且 finalized 不同，拒绝合并");
            }
        } else { // overlayable: header 1032 = 8 + name[256] + actor[256]
            if (headerSize != 1032 || size < headerSize) {
                r.conflicts.add(bad); return;
            }
            String name = readChar16(data, off + 8, 256);
            String actor = readChar16(data, off + 520, 256);
            MOverlayable ov = p.overlayables.get(name);
            if (ov != null && !ov.actor.equals(actor)) {
                r.conflicts.add("package " + p.name + " overlayable " + name
                        + " 重复且 actor 不同，拒绝合并");
                return;
            }
            if (ov == null) {
                ov = new MOverlayable();
                ov.actor = actor;
                p.overlayables.put(name, ov);
            }
            int at = off + headerSize, end = off + size;
            while (at + 8 <= end) {
                int pt = Axml.u16(data, at);
                int phs = Axml.u16(data, at + 2);
                int ps = (int) Axml.u32(data, at + 4);
                if (pt != CHUNK_OVERLAYABLE_POLICY || phs != 16 || ps < phs
                        || at + ps > end) {
                    r.conflicts.add(bad); return;
                }
                int flags = (int) Axml.u32(data, at + 8);
                long count = Axml.u32(data, at + 12);
                if (phs + count * 4 != ps) {
                    r.conflicts.add(bad); return;
                }
                for (int i = 0; i < count; i++) {
                    int id = (int) Axml.u32(data, at + phs + i * 4);
                    if ((id >>> 24) != (p.id & 0xff))
                        r.conflicts.add("package " + p.name
                                + " overlayable " + name + " resId 0x"
                                + Integer.toHexString(id)
                                + " 包字节不符，拒绝合并");
                    for (Map.Entry<String, MOverlayable> oe
                            : p.overlayables.entrySet())
                        if (!oe.getKey().equals(name)
                                && oe.getValue().policies.containsKey(id))
                            r.conflicts.add("package " + p.name
                                    + " resId 0x" + Integer.toHexString(id)
                                    + " 同时属 overlayable " + oe.getKey()
                                    + " 与 " + name + "，拒绝合并");
                    Integer cur = ov.policies.get(id);
                    ov.policies.put(id, cur == null ? flags : cur | flags);
                }
                at += ps;
            }
            if (at != end) r.conflicts.add(bad);
        }
    }

    private static void buildOthers(MPkg p,
            java.io.ByteArrayOutputStream body) throws Exception {
        if (!p.library.isEmpty()) {
            int size = 12 + p.library.size() * 260;
            byte[] c = new byte[size];
            Axml.put16(c, 0, CHUNK_LIBRARY);
            Axml.put16(c, 2, 12);
            Axml.put32(c, 4, size);
            Axml.put32(c, 8, p.library.size());
            int at = 12;
            for (Map.Entry<Integer, String> e : p.library.entrySet()) {
                Axml.put32(c, at, e.getKey());
                writeChar16(c, at + 4, 128, e.getValue());
                at += 260;
            }
            body.write(c);
        }
        for (Map.Entry<String, MOverlayable> e : p.overlayables.entrySet()) {
            // policy 按 flags 分组，组内 id 排序（TreeMap 迭代序）
            Map<Integer, List<Integer>> byFlags =
                    new java.util.TreeMap<Integer, List<Integer>>();
            for (Map.Entry<Integer, Integer> pol
                    : e.getValue().policies.entrySet()) {
                List<Integer> ids = byFlags.get(pol.getValue());
                if (ids == null) {
                    ids = new ArrayList<Integer>();
                    byFlags.put(pol.getValue(), ids);
                }
                ids.add(pol.getKey());
            }
            int size = 1032;
            for (List<Integer> ids : byFlags.values())
                size += 16 + ids.size() * 4;
            byte[] c = new byte[size];
            Axml.put16(c, 0, CHUNK_OVERLAYABLE);
            Axml.put16(c, 2, 1032);
            Axml.put32(c, 4, size);
            writeChar16(c, 8, 256, e.getKey());
            writeChar16(c, 520, 256, e.getValue().actor);
            int at = 1032;
            for (Map.Entry<Integer, List<Integer>> g : byFlags.entrySet()) {
                int ps = 16 + g.getValue().size() * 4;
                Axml.put16(c, at, CHUNK_OVERLAYABLE_POLICY);
                Axml.put16(c, at + 2, 16);
                Axml.put32(c, at + 4, ps);
                Axml.put32(c, at + 8, g.getKey());
                Axml.put32(c, at + 12, g.getValue().size());
                for (int i = 0; i < g.getValue().size(); i++)
                    Axml.put32(c, at + 16 + i * 4, g.getValue().get(i));
                at += ps;
            }
            body.write(c);
        }
        if (!p.stagedAliases.isEmpty()) {
            int size = 12 + p.stagedAliases.size() * 8;
            byte[] c = new byte[size];
            Axml.put16(c, 0, CHUNK_STAGED_ALIAS);
            Axml.put16(c, 2, 12);
            Axml.put32(c, 4, size);
            Axml.put32(c, 8, p.stagedAliases.size());
            int at = 12;
            for (Map.Entry<Integer, Integer> e
                    : p.stagedAliases.entrySet()) {
                Axml.put32(c, at, e.getKey());
                Axml.put32(c, at + 4, e.getValue());
                at += 8;
            }
            body.write(c);
        }
    }

    private static byte[] buildPackage(MPkg p) throws Exception {
        Axml.Pool typePool = new Axml.Pool();
        typePool.strings = p.typeNames; typePool.utf8 = true; typePool.flags = 0x100;
        byte[] typePoolBytes = typePool.build(p.typeNames);
        Axml.Pool keyPool = new Axml.Pool();
        keyPool.strings = p.keyNames; keyPool.utf8 = true; keyPool.flags = 0x100;
        byte[] keyPoolBytes = keyPool.build(p.keyNames);
        java.io.ByteArrayOutputStream body = new java.io.ByteArrayOutputStream();
        body.write(typePoolBytes);
        body.write(keyPoolBytes);
        for (Map.Entry<Integer, int[]> e : p.specs.entrySet()) {
            int count = e.getValue().length;
            byte[] spec = new byte[16 + count * 4];
            Axml.put16(spec, 0, CHUNK_TYPE_SPEC);
            Axml.put16(spec, 2, 16);
            Axml.put32(spec, 4, spec.length);
            spec[8] = (byte) (int) e.getKey();
            Axml.put32(spec, 12, count);
            for (int i = 0; i < count; i++)
                Axml.put32(spec, 16 + i * 4, e.getValue()[i]);
            body.write(spec);
        }
        for (MType t : p.types) body.write(buildMType(p, t));
        buildOthers(p, body);
        for (byte[] o : p.others) body.write(o);
        byte[] header = p.header.clone();
        int total = header.length + body.size();
        Axml.put32(header, 4, total);
        Axml.put32(header, 268, header.length);
        Axml.put32(header, 272, p.lastPublicType);
        Axml.put32(header, 276, header.length + typePoolBytes.length);
        Axml.put32(header, 280, p.lastPublicKey);
        Axml.put32(header, 284, p.typeIdOffset);
        byte[] out = new byte[total];
        System.arraycopy(header, 0, out, 0, header.length);
        System.arraycopy(body.toByteArray(), 0, out, header.length, body.size());
        return out;
    }

    private static byte[] buildMType(MPkg p, MType t) {
        int[] spec = p.specs.get(t.rawId);
        int entryCount = spec != null ? spec.length : 0;
        for (Integer idx : t.entries.keySet())
            entryCount = Math.max(entryCount, idx + 1);
        int headerSize = 20 + ((t.config.length + 3) & ~3);
        int entriesStart = headerSize + entryCount * 4;
        java.io.ByteArrayOutputStream entries = new java.io.ByteArrayOutputStream();
        int[] offsets = new int[entryCount];
        Arrays.fill(offsets, -1);
        for (Map.Entry<Integer, byte[]> e : t.entries.entrySet()) {
            while (entries.size() % 4 != 0) entries.write(0);
            offsets[e.getKey()] = entries.size();
            entries.write(e.getValue(), 0, e.getValue().length);
        }
        int total = entriesStart + entries.size();
        total = (total + 3) & ~3;
        byte[] out = new byte[total];
        Axml.put16(out, 0, CHUNK_TYPE);
        Axml.put16(out, 2, headerSize);
        Axml.put32(out, 4, total);
        out[8] = (byte) t.rawId;
        out[9] = 0; // 重建为普通 u32 offset 编码
        Axml.put32(out, 12, entryCount);
        Axml.put32(out, 16, entriesStart);
        System.arraycopy(t.config, 0, out, 20, t.config.length);
        for (int i = 0; i < entryCount; i++)
            Axml.put32(out, headerSize + i * 4, offsets[i]);
        System.arraycopy(entries.toByteArray(), 0, out, entriesStart, entries.size());
        return out;
    }

}

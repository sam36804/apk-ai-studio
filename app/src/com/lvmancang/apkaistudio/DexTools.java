package com.lvmancang.apkaistudio;

import java.io.File;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.Adler32;

/**
 * DEX 解析 / 搜索 / 等长字符串替换。纯 Java、无 Android 依赖，Java 8 语法。
 * 所有偏移与长度都做边界检查，畸形数据抛 IllegalArgumentException（带原因），不崩溃。
 */
public class DexTools {

    public static final int MODE_ALL = 0;
    public static final int MODE_CLASS = 1;
    public static final int MODE_METHOD = 2;
    public static final int MODE_STRING = 3;

    public static final int DEFAULT_LIMIT = 200;

    public static class Info {
        /** magic 中的版本，如 "035"、"038"、"039"。 */
        public String version;
        public int fileSize;
        public int stringCount;
        public int typeCount;
        public int protoCount;
        public int fieldCount;
        public int methodCount;
        public int classCount;
    }

    public static class SearchResult {
        public List<String> hits = new ArrayList<String>();
        /** 命中总数（不受 limit 截断影响）。 */
        public int total;
        /**
         * 搜索范围说明（调用方应明示给用户，避免误以为只搜已定义类）：
         * MODE_CLASS/MODE_ALL 的类命中含已定义类 + 仅被引用的类（type_ids 中的
         * L...; 描述符），不含基本类型与数组类型。
         */
        public String scope = "";
        /** 类命中中已定义类（class_defs）的数量（不受 limit 影响）。 */
        public int classDefinedHits;
        /** 类命中中仅被引用、未在本 dex 定义的类数量（不受 limit 影响）。 */
        public int classReferencedHits;
        /** 因 descriptor_idx 畸形被跳过的 type_ids 条目数（类搜索时）。 */
        public int skippedMalformedTypes;
    }

    public static class ClassInfo {
        public String descriptor;
        public String superclass;
        public String sourceFile;
        /** 形如 "public static final TAG:Ljava/lang/String;"（无修饰符时省略）。 */
        public List<String> fields = new ArrayList<String>();
        /** 形如 "public onCreate(Landroid/os/Bundle;)V"。 */
        public List<String> methods = new ArrayList<String>();
    }

    // ------------------------------------------------------------------ 基础信息与校验

    public static Info info(byte[] data) {
        Dex dex = Dex.parse(data);
        Info info = new Info();
        info.version = dex.version;
        info.fileSize = data.length;
        info.stringCount = dex.stringCount;
        info.typeCount = dex.typeCount;
        info.protoCount = dex.protoCount;
        info.fieldCount = dex.fieldCount;
        info.methodCount = dex.methodCount;
        info.classCount = dex.classCount;
        return info;
    }

    public static Info info(File file) throws IOException {
        return info(Axml.readAll(file));
    }

    /** 已知 dex 版本（magic 中三位数字）。未知版本在 validate 中判失败，避免按旧格式误改。 */
    private static boolean isKnownVersion(String v) {
        return "035".equals(v) || "037".equals(v) || "038".equals(v)
                || "039".equals(v) || "040".equals(v) || "041".equals(v);
    }

    /** 校验 magic/版本 / file_size / section 边界与重叠 / id 表排序 / Adler32 / SHA-1，全部通过返回 true（不抛异常）。 */
    public static boolean validate(byte[] data) {
        return validateError(data) == null;
    }

    /** 校验通过返回 null，否则返回失败原因。 */
    public static String validateError(byte[] data) {
        if (data == null || data.length < 0x70) return "dex too short";
        if (!isDexMagic(data)) return "bad dex magic";
        long fileSize = u32(data, 32);
        if (fileSize != data.length) {
            return "file_size mismatch: header=" + fileSize + " actual=" + data.length;
        }
        long headerSize = u32(data, 36);
        if (headerSize != 0x70) return "bad header_size " + headerSize;
        long endian = u32(data, 40);
        if (endian != 0x12345678L) return "bad endian_tag 0x" + Long.toHexString(endian);
        String version = new String(new char[]{(char) data[4], (char) data[5], (char) data[6]});
        if (!isKnownVersion(version)) return "unknown dex version " + version;
        String sectionErr = validateSections(data);
        if (sectionErr != null) return sectionErr;
        byte[] sha = sha1(data, 32, data.length - 32);
        for (int i = 0; i < 20; i++) {
            if (data[12 + i] != sha[i]) return "SHA-1 signature mismatch";
        }
        Adler32 adler = new Adler32();
        adler.update(data, 12, data.length - 12);
        if (adler.getValue() != u32(data, 8)) return "Adler32 checksum mismatch";
        return null;
    }

    private static boolean isDexMagic(byte[] d) {
        return d.length >= 8 && d[0] == 'd' && d[1] == 'e' && d[2] == 'x' && d[3] == '\n'
                && d[4] >= '0' && d[4] <= '9' && d[5] >= '0' && d[5] <= '9'
                && d[6] >= '0' && d[6] <= '9' && d[7] == 0;
    }

    /**
     * section 边界/重叠与 id 表排序校验。id section（string/type/proto/field/method/class_defs）
     * 与 link/map/data section 不得互相重叠、不得压 header；string_ids 须按字符串内容
     * （UTF-16 code unit 序）严格递增，type_ids 按 descriptor_idx 严格递增，
     * field_ids 按 (class,name,type)、method_ids 按 (class,name,proto) 严格递增，
     * proto_ids 按 (return_type, 参数列表) 递增。畸形返回原因，不抛异常。
     */
    private static String validateSections(byte[] data) {
        try {
            Dex dex = Dex.parse(data);
            // [off, size, name]
            long[][] secs = new long[9][];
            String[] names = {"string_ids", "type_ids", "proto_ids", "field_ids",
                    "method_ids", "class_defs", "link", "map", "data"};
            secs[0] = new long[]{dex.stringIdsOff, (long) dex.stringCount * 4};
            secs[1] = new long[]{dex.typeIdsOff, (long) dex.typeCount * 4};
            secs[2] = new long[]{dex.protoIdsOff, (long) dex.protoCount * 12};
            secs[3] = new long[]{dex.fieldIdsOff, (long) dex.fieldCount * 8};
            secs[4] = new long[]{dex.methodIdsOff, (long) dex.methodCount * 8};
            secs[5] = new long[]{dex.classDefsOff, (long) dex.classCount * 32};
            secs[6] = new long[]{u32(data, 48), u32(data, 44)};   // link_off@48 / link_size@44（勿对调）
            secs[7] = new long[]{u32(data, 52), 0};               // map_off（大小见下）
            secs[8] = new long[]{u32(data, 108), u32(data, 104)}; // data_off/data_size
            if (secs[7][0] != 0) {
                if (secs[7][0] + 4 > data.length) return "map_off out of bounds";
                long mapSize = u32(data, (int) secs[7][0]);
                if (mapSize > 0x10000) return "map size too large: " + mapSize;
                secs[7][1] = 4 + mapSize * 12;
            }
            for (int i = 0; i < secs.length; i++) {
                long off = secs[i][0], size = secs[i][1];
                if (size == 0) continue;
                if (off < 0x70 || off + size > data.length) {
                    return names[i] + " section out of bounds: off=" + off + " size=" + size;
                }
                for (int j = i + 1; j < secs.length; j++) {
                    long o2 = secs[j][0], s2 = secs[j][1];
                    if (s2 == 0) continue;
                    // map/link 本就位于 data section 内，不算重叠；id section 与 data 重叠才算
                    if (j == 8 && (i == 6 || i == 7)) continue;
                    if (off < o2 + s2 && o2 < off + size) {
                        return "section overlap: " + names[i] + " [" + off + "," + (off + size)
                                + ") vs " + names[j] + " [" + o2 + "," + (o2 + s2) + ")";
                    }
                }
            }
            // 排序：string_ids 内容严格递增
            String prev = null;
            for (int i = 0; i < dex.stringCount; i++) {
                String cur = dex.string(i);
                if (prev != null && prev.compareTo(cur) >= 0) {
                    return "string_ids not strictly sorted at index " + i
                            + ": \"" + abbrev(prev) + "\" >= \"" + abbrev(cur) + "\"";
                }
                prev = cur;
            }
            long prevKey = -1;
            for (int i = 0; i < dex.typeCount; i++) {
                long k = u32(data, dex.typeIdsOff + i * 4);
                if (k <= prevKey) return "type_ids not strictly sorted at index " + i;
                if (k >= dex.stringCount) return "type descriptor_idx out of bounds at index " + i;
                prevKey = k;
            }
            for (int i = 1; i < dex.fieldCount; i++) {
                if (compareField(data, dex, i - 1, i) >= 0) {
                    return "field_ids not strictly sorted at index " + i;
                }
            }
            for (int i = 1; i < dex.methodCount; i++) {
                if (compareMethod(data, dex, i - 1, i) >= 0) {
                    return "method_ids not strictly sorted at index " + i;
                }
            }
            for (int i = 1; i < dex.protoCount; i++) {
                if (compareProto(data, dex, i - 1, i) > 0) {
                    return "proto_ids not sorted at index " + i;
                }
            }
            dex.clearStringCache();
            return null;
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
    }

    private static int compareField(byte[] d, Dex dex, int a, int b) {
        int ao = dex.fieldIdsOff + a * 8, bo = dex.fieldIdsOff + b * 8;
        int c = u16(d, ao) - u16(d, bo);
        if (c != 0) return c;
        long an = u32(d, ao + 4), bn = u32(d, bo + 4);
        if (an != bn) return an < bn ? -1 : 1;
        return u16(d, ao + 2) - u16(d, bo + 2);
    }

    private static int compareMethod(byte[] d, Dex dex, int a, int b) {
        int ao = dex.methodIdsOff + a * 8, bo = dex.methodIdsOff + b * 8;
        int c = u16(d, ao) - u16(d, bo);
        if (c != 0) return c;
        long an = u32(d, ao + 4), bn = u32(d, bo + 4);
        if (an != bn) return an < bn ? -1 : 1;
        return u16(d, ao + 2) - u16(d, bo + 2);
    }

    private static int compareProto(byte[] d, Dex dex, int a, int b) {
        int ao = dex.protoIdsOff + a * 12, bo = dex.protoIdsOff + b * 12;
        long ar = u32(d, ao + 4), br = u32(d, bo + 4);
        if (ar != br) return ar < br ? -1 : 1;
        int[] ap = protoParams(d, ao), bp = protoParams(d, bo);
        int n = Math.min(ap.length, bp.length);
        for (int i = 0; i < n; i++) {
            if (ap[i] != bp[i]) return ap[i] < bp[i] ? -1 : 1;
        }
        return ap.length - bp.length;
    }

    private static int[] protoParams(byte[] d, int protoOff) {
        long off = u32(d, protoOff + 8);
        if (off == 0) return new int[0];
        if (off + 4 > d.length) throw new IllegalArgumentException("proto parameters out of bounds");
        long n = u32(d, (int) off);
        if (n > 0x10000 || off + 4 + n * 2 > d.length) {
            throw new IllegalArgumentException("proto parameters out of bounds");
        }
        int[] out = new int[(int) n];
        for (int i = 0; i < n; i++) out[i] = u16(d, (int) off + 4 + i * 2);
        return out;
    }

    private static String abbrev(String s) {
        return s.length() <= 40 ? s : s.substring(0, 40) + "...";
    }

    // ------------------------------------------------------------------ 搜索

    public static SearchResult search(byte[] data, String keyword, int mode) {
        return search(data, keyword, mode, DEFAULT_LIMIT);
    }

    /**
     * 按关键字子串搜索（不区分大小写，Locale.ROOT）。mode: MODE_ALL/CLASS/METHOD/STRING。
     * 类命中为 type_ids 中 L...; 描述符，<b>含已定义类与仅被引用的类</b>
     * （如只被调用的外部类），不含基本类型/数组；已定义/仅引用计数见
     * SearchResult.classDefinedHits/classReferencedHits，范围说明见 scope。
     * 方法命中形如 "Lcom/foo/Bar;->onCreate(Landroid/os/Bundle;)V"（含所属类）；
     * 字符串命中为字符串本身。hits 最多 limit 条，total 为命中总数。
     */
    public static SearchResult search(byte[] data, String keyword, int mode, int limit) {
        if (keyword == null || keyword.length() == 0) {
            throw new IllegalArgumentException("keyword is empty");
        }
        if (limit <= 0) limit = DEFAULT_LIMIT;
        Dex dex = Dex.parse(data);
        String kw = keyword.toLowerCase(Locale.ROOT);
        SearchResult r = new SearchResult();

        if (mode == MODE_ALL || mode == MODE_CLASS) {
            r.scope = "classes: defined+referenced (type_ids L...;), "
                    + "defined=" + "class_defs";
            Set<Integer> definedTypes = new HashSet<Integer>();
            for (int i = 0; i < dex.classCount; i++) {
                definedTypes.add((int) u32(data, dex.classDefsOff + i * 32));
            }
            for (int i = 0; i < dex.typeCount; i++) {
                String desc;
                try {
                    desc = dex.typeDescriptor(i);
                } catch (IllegalArgumentException e) {
                    r.skippedMalformedTypes++;
                    continue;
                }
                if (desc.length() < 3 || desc.charAt(0) != 'L'
                        || desc.charAt(desc.length() - 1) != ';') continue;
                if (desc.toLowerCase(Locale.ROOT).contains(kw)) {
                    boolean defined = definedTypes.contains(i);
                    if (defined) r.classDefinedHits++;
                    else r.classReferencedHits++;
                    // 标注随命中行透传 UI/Agent，不只靠计数猜哪条是已定义
                    addHit(r, (defined ? "[defined] " : "[referenced] ") + desc, limit);
                }
            }
        }
        if (mode == MODE_ALL || mode == MODE_METHOD) {
            for (int i = 0; i < dex.methodCount; i++) {
                String name = dex.methodName(i);
                String owner = dex.methodOwner(i);
                if (name.toLowerCase(Locale.ROOT).contains(kw) || owner.toLowerCase(Locale.ROOT).contains(kw)) {
                    addHit(r, owner + "->" + name + dex.methodSignature(i), limit);
                }
            }
        }
        if (mode == MODE_ALL || mode == MODE_STRING) {
            for (int i = 0; i < dex.stringCount; i++) {
                String s = dex.string(i);
                if (s.toLowerCase(Locale.ROOT).contains(kw)) addHit(r, s, limit);
            }
        }
        if (mode != MODE_ALL && mode != MODE_CLASS && mode != MODE_METHOD && mode != MODE_STRING) {
            throw new IllegalArgumentException("unknown search mode " + mode);
        }
        if (mode == MODE_METHOD) r.scope = "methods: method_ids (owner->name+signature)";
        else if (mode == MODE_STRING) r.scope = "strings: string_ids";
        else if (mode == MODE_ALL) {
            r.scope = "all: classes(defined+referenced type_ids L...;)"
                    + "+methods(method_ids)+strings(string_ids)";
        }
        return r;
    }

    private static void addHit(SearchResult r, String hit, int limit) {
        r.total++;
        if (r.hits.size() < limit) r.hits.add(hit);
    }

    // ------------------------------------------------------------------ 类上下文

    /**
     * 返回某类的方法列表，形如 "public onCreate(Landroid/os/Bundle;)V"。
     * className 可为描述符 "Lcom/foo/Bar;"、点分名 "com.foo.Bar" 或简单名 "Bar"
     * （简单名匹配多个类时抛 IllegalArgumentException 并列出候选）。
     */
    /**
     * 同 classInfo 的方法列表，但类在本 dex 中不存在时返回空列表（不抛异常）——
     * 多 dex 逐个查时不在每个 dex 刷一条"未找到"噪音；简单名歧义仍抛异常。
     * 注意空列表无法区分"本 dex 无此类"与"类存在但无方法"；多 dex 调用方应
     * 用 classInfoOrNull（不存在返回 null），只对非 null 的 dex 输出，
     * 不要把每个 dex 的 not found 混进结果。需要抛异常时用 classInfo。
     */
    public static List<String> classContext(byte[] data, String className) {
        ClassInfo info = classInfoOrNull(data, className);
        return info == null ? new ArrayList<String>() : info.methods;
    }

    /** 类在本 dex 不存在时返回 null（不抛 not found）；简单名歧义/畸形 dex 仍抛异常。 */
    public static ClassInfo classInfoOrNull(byte[] data, String className) {
        Dex dex = Dex.parse(data);
        int classDefIdx = dex.findClassOrMinusOne(className);
        if (classDefIdx < 0) return null;
        return classInfoAt(data, dex, classDefIdx);
    }

    public static ClassInfo classInfo(byte[] data, String className) {
        Dex dex = Dex.parse(data);
        int classDefIdx = dex.findClass(className);
        return classInfoAt(data, dex, classDefIdx);
    }

    private static ClassInfo classInfoAt(byte[] data, Dex dex, int classDefIdx) {
        ClassInfo info = new ClassInfo();
        info.descriptor = dex.classDescriptor(classDefIdx);
        int superIdx = (int) u32(data, dex.classDefsOff + classDefIdx * 32 + 8);
        info.superclass = superIdx == -1 ? null : dex.typeDescriptor(superIdx);
        int sourceIdx = (int) u32(data, dex.classDefsOff + classDefIdx * 32 + 16);
        info.sourceFile = sourceIdx == -1 ? null : dex.string(sourceIdx);

        int classDataOff = (int) u32(data, dex.classDefsOff + classDefIdx * 32 + 24);
        if (classDataOff == 0) return info;
        ClassData cd = dex.readClassData(classDataOff);
        for (int i = 0; i < cd.fieldIdxs.size(); i++) {
            int fi = cd.fieldIdxs.get(i);
            String mods = accessFlags(cd.fieldFlags.get(i), true);
            info.fields.add((mods.length() > 0 ? mods + " " : "")
                    + dex.fieldName(fi) + ":" + dex.fieldType(fi));
        }
        for (int i = 0; i < cd.methodIdxs.size(); i++) {
            int mi = cd.methodIdxs.get(i);
            String mods = accessFlags(cd.methodFlags.get(i), false);
            info.methods.add((mods.length() > 0 ? mods + " " : "")
                    + dex.methodName(mi) + dex.methodSignature(mi));
        }
        return info;
    }

    // ------------------------------------------------------------------ 字符串引用

    public static List<String> stringRefs(byte[] data, String exactString) {
        return stringRefs(data, exactString, 100);
    }

    /**
     * 粗略查找引用某字符串（精确匹配）的类：扫描已定义类各方法的 code_item，
     * 按指令宽度逐条解码，命中 const-string(0x1a)/const-string/jumbo(0x1b) 时记录所属类描述符。
     * 尽力而为：不扫描静态字段初始值（encoded_array）、注解等；畸形 code_item 跳过该方法。
     * 结果去重、保持类定义顺序，最多 limit 个。
     */
    public static List<String> stringRefs(byte[] data, String exactString, int limit) {
        if (exactString == null) throw new IllegalArgumentException("string is null");
        if (limit <= 0) limit = 100;
        Dex dex = Dex.parse(data);
        Set<Integer> targetIdx = new HashSet<Integer>();
        for (int i = 0; i < dex.stringCount; i++) {
            if (exactString.equals(dex.string(i))) targetIdx.add(i);
        }
        List<String> out = new ArrayList<String>();
        if (targetIdx.isEmpty()) return out;

        long scannedUnits = 0;
        final long maxScannedUnits = 20000000L;
        for (int ci = 0; ci < dex.classCount && out.size() < limit; ci++) {
            int classDataOff = (int) u32(data, dex.classDefsOff + ci * 32 + 24);
            if (classDataOff == 0) continue;
            ClassData cd;
            try {
                cd = dex.readClassData(classDataOff);
            } catch (IllegalArgumentException e) {
                continue; // 尽力而为
            }
            boolean found = false;
            for (int mi = 0; mi < cd.codeOffs.size() && !found; mi++) {
                int codeOff = cd.codeOffs.get(mi);
                if (codeOff == 0) continue;
                if (codeOff < 0 || codeOff + 16 > data.length) continue;
                long insnsSize = u32(data, codeOff + 12);
                long insnsOff = (long) codeOff + 16;
                if (insnsOff + insnsSize * 2 > data.length) continue;
                scannedUnits += insnsSize;
                if (scannedUnits > maxScannedUnits) return out;
                if (codeRefsString(data, (int) insnsOff, (int) insnsSize, targetIdx)) found = true;
            }
            if (found) out.add(dex.classDescriptor(ci));
        }
        return out;
    }

    private static boolean codeRefsString(byte[] d, int insnsOff, int insnsSize, Set<Integer> targets) {
        int pc = 0;
        while (pc < insnsSize) {
            int unit = u16(d, insnsOff + pc * 2);
            int op = unit & 0xff;
            // payload 伪指令
            if (unit == 0x0100 || unit == 0x0200 || unit == 0x0300) {
                int width = payloadWidth(d, insnsOff, insnsSize, pc, unit);
                if (width <= 0) return false;
                pc += width;
                continue;
            }
            int width = OPCODE_WIDTH[op];
            if (width <= 0 || pc + width > insnsSize) return false;
            if (op == 0x1a && width >= 2) {
                int idx = u16(d, insnsOff + (pc + 1) * 2);
                if (targets.contains(idx)) return true;
            } else if (op == 0x1b && width >= 3) {
                int idx = u16(d, insnsOff + (pc + 1) * 2)
                        | (u16(d, insnsOff + (pc + 2) * 2) << 16);
                if (targets.contains(idx)) return true;
            }
            pc += width;
        }
        return false;
    }

    private static int payloadWidth(byte[] d, int insnsOff, int insnsSize, int pc, int ident) {
        if (ident == 0x0100) { // packed-switch: ident, size, first_key(2), targets[size](2 each)
            if (pc + 2 > insnsSize) return -1;
            int size = u16(d, insnsOff + (pc + 1) * 2);
            return 4 + size * 2;
        } else if (ident == 0x0200) { // sparse-switch: ident, size, keys[size](2), targets[size](2)
            if (pc + 2 > insnsSize) return -1;
            int size = u16(d, insnsOff + (pc + 1) * 2);
            return 2 + size * 4;
        } else { // fill-array-data: ident, element_width, size(2), data
            if (pc + 4 > insnsSize) return -1;
            int elemWidth = u16(d, insnsOff + (pc + 1) * 2);
            long size = u32(d, insnsOff + (pc + 2) * 2);
            long bytes = size * elemWidth;
            long width = 4 + (bytes + 1) / 2;
            return width > Integer.MAX_VALUE ? -1 : (int) width;
        }
    }

    /** Dalvik 指令宽度表（16-bit 单元数），下标为 opcode。 */
    private static final byte[] OPCODE_WIDTH = buildOpcodeWidths();

    private static byte[] buildOpcodeWidths() {
        byte[] w = new byte[256];
        for (int i = 0; i < 256; i++) w[i] = 1;
        // 2 单元
        int[] two = {0x02, 0x05, 0x08, 0x13, 0x15, 0x16, 0x19, 0x1a, 0x1c, 0x1f, 0x20, 0x22, 0x23,
                0x29, 0x2d, 0x2e, 0x2f, 0x30, 0x31,
                0x32, 0x33, 0x34, 0x35, 0x36, 0x37, 0x38, 0x39, 0x3a, 0x3b, 0x3c, 0x3d,
                0x44, 0x45, 0x46, 0x47, 0x48, 0x49, 0x4a, 0x4b, 0x4c, 0x4d, 0x4e, 0x4f, 0x50,
                0x51, 0x52, 0x53, 0x54, 0x55, 0x56, 0x57, 0x58, 0x59, 0x5a, 0x5b, 0x5c, 0x5d, 0x5e,
                0x5f, 0x60, 0x61, 0x62, 0x63, 0x64, 0x65, 0x66, 0x67, 0x68, 0x69, 0x6a, 0x6b, 0x6c, 0x6d, // 0x69 sput-object / 0x6d sput-short 均为 2 单元
                0x90, 0x91, 0x92, 0x93, 0x94, 0x95, 0x96, 0x97, 0x98, 0x99, 0x9a,
                0x9b, 0x9c, 0x9d, 0x9e, 0x9f, 0xa0, 0xa1, 0xa2, 0xa3, 0xa4, 0xa5,
                0xa6, 0xa7, 0xa8, 0xa9, 0xaa, 0xab, 0xac, 0xad, 0xae, 0xaf,
                0xd0, 0xd1, 0xd2, 0xd3, 0xd4, 0xd5, 0xd6, 0xd7,
                0xd8, 0xd9, 0xda, 0xdb, 0xdc, 0xdd, 0xde, 0xdf, 0xe0, 0xe1, 0xe2,
                0xfe, 0xff};
        for (int op : two) w[op] = 2;
        // 3 单元
        int[] three = {0x03, 0x06, 0x09, 0x14, 0x17, 0x1b, 0x24, 0x25, 0x26, 0x2a, 0x2b, 0x2c,
                0x6e, 0x6f, 0x70, 0x71, 0x72, 0x74, 0x75, 0x76, 0x77, 0x78, 0xfc, 0xfd};
        for (int op : three) w[op] = 3;
        w[0x18] = 5; // const-wide
        w[0xfa] = 4; // invoke-polymorphic
        w[0xfb] = 4; // invoke-polymorphic/range
        return w;
    }

    // ------------------------------------------------------------------ 等长替换

    /** replaceString 预检结果（多 dex 调用方先对每个 dex 预检、全部通过再逐个写，保证原子性）。 */
    public static class ReplaceCheck {
        /** true 表示可以执行替换（未找到也算可执行，count=0）。 */
        public boolean ok;
        /** 命中的 string_ids 条目数（按不同 string_data 偏移去重后的处数）。 */
        public int count;
        /** ok=false 时的原因；ok=true 时为 null。 */
        public String error;
        /**
         * 命中标识符引用时的引用处列表（逐处列出，如
         * "method Lcom/foo/Bar;->foo()V"、"field Lcom/foo/Bar;.bar:I"、
         * "type descriptor Lcom/foo/Bar;"、"proto shorty \"V\" return=V params=()"），
         * 不只是计数；超过上限时末尾有一条汇总。空表示纯常量。
         * 预检失败时也已填充（调用方不要因 ok=false 就丢弃它）。
         */
        public List<String> identifierUses = new ArrayList<String>();
        /** 命中的 string_ids 条目数（预检失败时也填充；未找到为 0）。 */
        public int targetEntries;
        /** 命中的不同 string_data 偏移数（= count；预检失败时也填充）。 */
        public int distinctOffsets;
        /**
         * 含 oldString 作为子串、但整串不相等的 string_ids 条目数。
         * 整串未命中时调用方据此提示「只有子串命中，整串替换未执行」，
         * 与 arsc 的 substringEntries 同口径。
         */
        public int substringEntries;
    }

    /**
     * 扫描某字符串（精确匹配）是否被当作标识符引用：type descriptor、method 名、
     * field 名、proto shorty。逐处列出引用（owner/签名/类型），不只是计数；
     * 至多列 100 处，超出时末尾汇总剩余处数。空列表表示只是常量（或不存在）。
     * 替换标识符会连带改类名/方法名/字段名，极易改坏 dex。
     */
    public static List<String> identifierUses(byte[] data, String exactString) {
        if (exactString == null) throw new IllegalArgumentException("string is null");
        Dex dex = Dex.parse(data);
        Set<Integer> target = new HashSet<Integer>();
        for (int i = 0; i < dex.stringCount; i++) {
            if (exactString.equals(dex.string(i))) target.add(i);
        }
        List<String> out = identifierUses(dex, target);
        dex.clearStringCache();
        return out;
    }

    private static final int MAX_IDENTIFIER_USES_LISTED = 100;

    private static List<String> identifierUses(Dex dex, Set<Integer> target) {
        List<String> out = new ArrayList<String>();
        if (target.isEmpty()) return out;
        byte[] data = dex.data;
        int total = 0;
        for (int i = 0; i < dex.typeCount; i++) {
            if (target.contains((int) u32(data, dex.typeIdsOff + i * 4))) {
                total++;
                if (out.size() < MAX_IDENTIFIER_USES_LISTED) {
                    out.add("type descriptor " + safeType(dex, i) + " (type_ids[" + i + "])");
                }
            }
        }
        for (int i = 0; i < dex.methodCount; i++) {
            if (target.contains((int) u32(data, dex.methodIdsOff + i * 8 + 4))) {
                total++;
                if (out.size() < MAX_IDENTIFIER_USES_LISTED) {
                    out.add("method " + safeMethod(dex, i) + " (method_ids[" + i + "])");
                }
            }
        }
        for (int i = 0; i < dex.fieldCount; i++) {
            if (target.contains((int) u32(data, dex.fieldIdsOff + i * 8 + 4))) {
                total++;
                if (out.size() < MAX_IDENTIFIER_USES_LISTED) {
                    out.add("field " + safeField(dex, i) + " (field_ids[" + i + "])");
                }
            }
        }
        for (int i = 0; i < dex.protoCount; i++) {
            if (target.contains((int) u32(data, dex.protoIdsOff + i * 12))) {
                total++;
                if (out.size() < MAX_IDENTIFIER_USES_LISTED) {
                    out.add("proto shorty \"" + safeString(dex,
                            (int) u32(data, dex.protoIdsOff + i * 12))
                            + "\" " + safeProto(dex, i) + " (proto_ids[" + i + "])");
                }
            }
        }
        if (total > out.size()) {
            out.add("... and " + (total - out.size()) + " more identifier uses (total "
                    + total + ")");
        }
        return out;
    }

    private static String safeString(Dex dex, int idx) {
        try { return dex.string(idx); } catch (IllegalArgumentException e) { return "?string[" + idx + "]"; }
    }

    private static String safeType(Dex dex, int typeIdx) {
        try { return dex.typeDescriptor(typeIdx); }
        catch (IllegalArgumentException e) { return "?type[" + typeIdx + "]"; }
    }

    private static String safeMethod(Dex dex, int i) {
        try {
            return dex.methodOwner(i) + "->" + dex.methodName(i) + dex.methodSignature(i);
        } catch (IllegalArgumentException e) {
            return "?method[" + i + "] name=\"" + safeString(dex,
                    (int) u32(dex.data, dex.methodIdsOff + i * 8 + 4)) + "\"";
        }
    }

    private static String safeField(Dex dex, int i) {
        try {
            return dex.typeDescriptor(u16(dex.data, dex.fieldIdsOff + i * 8))
                    + "." + dex.fieldName(i) + ":" + dex.fieldType(i);
        } catch (IllegalArgumentException e) {
            return "?field[" + i + "] name=\"" + safeString(dex,
                    (int) u32(dex.data, dex.fieldIdsOff + i * 8 + 4)) + "\"";
        }
    }

    private static String safeProto(Dex dex, int i) {
        try {
            int protoOff = dex.protoIdsOff + i * 12;
            int returnTypeIdx = (int) u32(dex.data, protoOff + 4);
            long paramsOff = u32(dex.data, protoOff + 8);
            StringBuilder sb = new StringBuilder("return=")
                    .append(dex.typeDescriptor(returnTypeIdx)).append(" params=(");
            if (paramsOff != 0) {
                int[] params = protoParams(dex.data, protoOff);
                for (int t : params) sb.append(dex.typeDescriptor(t));
            }
            return sb.append(')').toString();
        } catch (IllegalArgumentException e) {
            return "return=? params=(?)";
        }
    }

    // ------------------------------------------------------------------ 标识符合法性

    /**
     * 新串作为 type descriptor 是否合法：基本类型（V/Z/B/C/S/I/J/F/D）、
     * 数组（[ + 非 V 组件，至多 255 维）或 L内部名;（每段为合法简单名，
     * 无空段、无 '.' ';' '[' '/' '<' '>' 等分隔符，段不以数字开头）。
     */
    public static boolean isValidTypeDescriptor(String s) {
        return typeDescriptorError(s) == null;
    }

    /** 合法返回 null，否则返回原因。 */
    public static String typeDescriptorError(String s) {
        if (s == null || s.length() == 0) return "descriptor is empty";
        int dims = 0;
        while (dims < s.length() && s.charAt(dims) == '[') dims++;
        if (dims > 255) return "array dimensions > 255";
        String base = s.substring(dims);
        if (base.length() == 1 && "VZBC SIJFD".replace(" ", "").indexOf(base.charAt(0)) >= 0) {
            if (dims > 0 && base.charAt(0) == 'V') return "array of void is illegal";
            return null;
        }
        if (base.length() < 3 || base.charAt(0) != 'L'
                || base.charAt(base.length() - 1) != ';') {
            return "class descriptor must be L<internal-name>; : \"" + abbrev(s) + "\"";
        }
        String internal = base.substring(1, base.length() - 1);
        if (internal.length() == 0) return "class internal name is empty";
        String[] segs = internal.split("/", -1);
        for (String seg : segs) {
            String err = simpleNameError(seg, false);
            if (err != null) return "bad class name segment \"" + abbrev(seg) + "\": " + err;
        }
        return null;
    }

    /**
     * 简单名（method/field 名、类名段）是否合法。method 名允许 &lt;init&gt;/&lt;clinit&gt;。
     * 常规名字须为 Java 标识符形态（字母/_/$ 开头，后续字母/数字/_/$，
     * 含 Unicode 字母）；含空格、'-'、'.'、';'、'['、'/'、'&lt;'、'&gt;'、
     * 控制字符或以数字开头均非法。
     */
    public static boolean isValidSimpleName(String s, boolean method) {
        return simpleNameError(s, method) == null;
    }

    /** 合法返回 null，否则返回原因。 */
    public static String simpleNameError(String s, boolean method) {
        if (s == null || s.length() == 0) return "name is empty";
        if (method && ("<init>".equals(s) || "<clinit>".equals(s))) return null;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == 0 || c < 0x20 || c == 0x7f) return "name contains control character";
            if (". ;[/<>()[]:".indexOf(c) >= 0) {
                return "name contains illegal character '" + c + "'";
            }
        }
        char first = s.charAt(0);
        if (!Character.isJavaIdentifierStart(first)) {
            return "name must start with a letter, '_' or '$': \"" + abbrev(s) + "\"";
        }
        for (int i = 1; i < s.length(); i++) {
            if (!Character.isJavaIdentifierPart(s.charAt(i))) {
                return "name contains illegal character '" + s.charAt(i)
                        + "': \"" + abbrev(s) + "\"";
            }
        }
        return null;
    }

    /**
     * 旧名本身是 dex 允许的非常规名（如含空格的 Kotlin 反引号名）时，
     * 新名只按 dex SimpleName 底线校验（无 '.' ';' '[' '/' '&lt;' '&gt;' 与控制字符），
     * 不强行要求 Java 标识符形态；旧名常规时新名必须常规。
     */
    private static String simpleNameReplacementError(String oldName, String newName,
                                                      boolean method) {
        if (simpleNameError(oldName, method) == null) {
            return simpleNameError(newName, method);
        }
        if (newName == null || newName.length() == 0) return "name is empty";
        if (method && ("<init>".equals(newName) || "<clinit>".equals(newName))) return null;
        for (int i = 0; i < newName.length(); i++) {
            char c = newName.charAt(i);
            if (c == 0 || c < 0x20 || c == 0x7f || ".;[/<>".indexOf(c) >= 0) {
                return "name contains illegal character '" + c + "'";
            }
        }
        return null;
    }

    /** proto shorty 是否合法：首字符为返回类型字母（可 V），其余为参数字母（不可 V），L 表示引用类型。 */
    public static boolean isValidShorty(String s) {
        return shortyError(s) == null;
    }

    public static String shortyError(String s) {
        if (s == null || s.length() == 0) return "shorty is empty";
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ("VZBC SIJFD L".replace(" ", "").indexOf(c) < 0) {
                return "shorty contains illegal character '" + c + "'";
            }
            if (i > 0 && c == 'V') return "shorty parameter cannot be V (void)";
        }
        return null;
    }

    /**
     * force 替换标识符前校验新串对每种引用都合法，非法抛 IllegalArgumentException。
     * shorty 还须与 proto 实际返回/参数类型一致（只改 shorty 字母会与类型表脱节，
     * 故任何改变 shorty 内容的替换都会在此被拒，除非新旧相同）。
     */
    private static void validateIdentifierReplacement(Dex dex, Set<Integer> target,
                                                      String oldString, String newString) {
        byte[] data = dex.data;
        for (int i = 0; i < dex.typeCount; i++) {
            if (!target.contains((int) u32(data, dex.typeIdsOff + i * 4))) continue;
            String err = typeDescriptorError(newString);
            if (err != null) {
                throw new IllegalArgumentException("非法标识符：新串作为 type descriptor 不合法："
                        + err + "（旧: \"" + abbrev(oldString) + "\"）");
            }
            // 类描述符逐段按旧段形态校验（非常规旧段不强行 Java 化）
            if (oldString.startsWith("L") && newString.startsWith("L")
                    && oldString.endsWith(";") && newString.endsWith(";")) {
                String[] oldSegs = oldString.substring(1, oldString.length() - 1).split("/", -1);
                String[] newSegs = newString.substring(1, newString.length() - 1).split("/", -1);
                if (oldSegs.length == newSegs.length) {
                    for (int k = 0; k < oldSegs.length; k++) {
                        String e2 = simpleNameReplacementError(oldSegs[k], newSegs[k], false);
                        if (e2 != null) {
                            throw new IllegalArgumentException(
                                    "非法标识符：新类名段 \"" + abbrev(newSegs[k]) + "\" 不合法：" + e2);
                        }
                    }
                }
            }
            break;
        }
        for (int i = 0; i < dex.methodCount; i++) {
            if (!target.contains((int) u32(data, dex.methodIdsOff + i * 8 + 4))) continue;
            String err = simpleNameReplacementError(oldString, newString, true);
            if (err != null) {
                throw new IllegalArgumentException("非法标识符：新串作为 method name 不合法："
                        + err + "（旧: \"" + abbrev(oldString) + "\"，引用: "
                        + safeMethod(dex, i) + "）");
            }
            break;
        }
        for (int i = 0; i < dex.fieldCount; i++) {
            if (!target.contains((int) u32(data, dex.fieldIdsOff + i * 8 + 4))) continue;
            String err = simpleNameReplacementError(oldString, newString, false);
            if (err != null) {
                throw new IllegalArgumentException("非法标识符：新串作为 field name 不合法："
                        + err + "（旧: \"" + abbrev(oldString) + "\"，引用: "
                        + safeField(dex, i) + "）");
            }
            break;
        }
        for (int i = 0; i < dex.protoCount; i++) {
            if (!target.contains((int) u32(data, dex.protoIdsOff + i * 12))) continue;
            String err = shortyError(newString);
            if (err != null) {
                throw new IllegalArgumentException("非法标识符：新串作为 proto shorty 不合法："
                        + err + "（旧: \"" + abbrev(oldString) + "\"）");
            }
            String expected = expectedShorty(dex, i);
            if (expected != null && !expected.equals(newString)) {
                throw new IllegalArgumentException("非法标识符：proto shorty 必须与实际类型一致，"
                        + "该 proto 应为 \"" + expected + "\"（" + safeProto(dex, i)
                        + "），新串 \"" + abbrev(newString) + "\" 会与类型表脱节，已拒绝");
            }
            break;
        }
    }

    private static String expectedShorty(Dex dex, int protoIdx) {
        try {
            int protoOff = dex.protoIdsOff + protoIdx * 12;
            StringBuilder sb = new StringBuilder();
            sb.append(shortyChar(dex.typeDescriptor((int) u32(dex.data, protoOff + 4))));
            if (u32(dex.data, protoOff + 8) != 0) {
                for (int t : protoParams(dex.data, protoOff)) {
                    sb.append(shortyChar(dex.typeDescriptor(t)));
                }
            }
            return sb.toString();
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static char shortyChar(String descriptor) {
        if (descriptor == null || descriptor.length() == 0) return 'L';
        char c = descriptor.charAt(0);
        return "VZBC SIJFD".replace(" ", "").indexOf(c) >= 0 && descriptor.length() == 1
                ? c : 'L';
    }

    /**
     * 预检等长替换（不修改 data）：标识符引用/新名合法性、长度、string_ids 全表排序、string_data
     * 完整性全部先查。返回 null 表示可执行（含未找到，替换将返回 0），否则返回原因。
     * 多 dex 原子性：调用方先对所有 dex checkReplace，全部为 null 再逐个 replaceString。
     */
    public static String checkReplace(byte[] data, String oldString, String newString) {
        return checkReplace(data, oldString, newString, false);
    }

    public static String checkReplace(byte[] data, String oldString, String newString,
                                      boolean force) {
        ReplaceCheck r = replaceCheck(data, oldString, newString, force);
        return r.ok ? null : r.error;
    }

    /** 同 checkReplace，但返回结构化结果（命中数、标识符引用）。不修改 data。 */
    public static ReplaceCheck replaceCheck(byte[] data, String oldString, String newString,
                                            boolean force) {
        ReplaceCheck r = new ReplaceCheck();
        try {
            List<Integer> targets = planReplace(data, oldString, newString, force, r);
            r.ok = true;
            r.count = targets.size();
            r.distinctOffsets = targets.size();
        } catch (IllegalArgumentException e) {
            r.ok = false;
            r.error = e.getMessage();
        } catch (IllegalStateException e) {
            r.ok = false;
            r.error = e.getMessage();
        }
        return r;
    }

    /**
     * 等长替换所有与 oldString 精确相等的 string_data，<b>就地修改 data</b>。
     * 返回替换处数：按不同 string_data 偏移计数（同一偏移被多个 string_id 共享只算一处，
     * 不是引用次数）；未找到返回 0 且不改动字节。
     *
     * <p>写入前全部预检（任一失败不写任何字节）：新旧 MUTF-8 字节数与 UTF-16 字符数相等；
     * 替换后仍满足 string_ids 严格排序（string(i-1) &lt; new &lt; string(i+1)，不满足
     * 抛 IllegalArgumentException 并报出邻居）；命中标识符引用（type/method/field/proto）
     * 时抛 IllegalStateException 警告拒绝——确要改标识符用带 force 的重载。
     * 不做空格补齐。替换后修复 SHA-1 与 Adler32。</p>
     */
    public static int replaceString(byte[] data, String oldString, String newString) {
        return replaceString(data, oldString, newString, false);
    }

    /** force=true 时允许替换标识符字符串（类名/方法名/字段名/shorty），但新串仍须是合法标识符（见 validateIdentifierReplacement），非法照样拒绝。 */
    public static int replaceString(byte[] data, String oldString, String newString,
                                    boolean force) {
        ReplaceCheck check = new ReplaceCheck();
        List<Integer> offsets = planReplace(data, oldString, newString, force, check);
        if (offsets.isEmpty()) return 0;
        byte[] newBytes = encodeMutf8(newString);
        for (int dataOff : offsets) {
            int[] cur = {dataOff};
            readUleb128(data, cur); // utf16 长度前缀不变
            System.arraycopy(newBytes, 0, data, cur[0], newBytes.length);
        }
        fixChecksums(data);
        return offsets.size();
    }

    /**
     * 预检并返回要写的 string_data 偏移列表（去重）。所有校验在此完成，
     * 调用方拿到列表后写入不会再失败，保证单 dex 内不出现半替换。
     */
    private static List<Integer> planReplace(byte[] data, String oldString, String newString,
                                             boolean force, ReplaceCheck check) {
        if (oldString == null || newString == null) {
            throw new IllegalArgumentException("old/new string is null");
        }
        Dex dex = Dex.parse(data);
        List<Integer> targetIdx = new ArrayList<Integer>();
        int substring = 0;
        for (int i = 0; i < dex.stringCount; i++) {
            String v = dex.string(i);
            if (oldString.equals(v)) targetIdx.add(i);
            else if (oldString.length() > 0 && v.contains(oldString)) substring++;
        }
        check.substringEntries = substring;
        check.targetEntries = targetIdx.size();
        if (targetIdx.isEmpty()) return new ArrayList<Integer>(); // 未找到：不报长度/标识符错误
        // distinct offset 数先填好，预检失败时调用方也能拿到真实命中数
        Set<Integer> distinct = new HashSet<Integer>();
        for (int idx : targetIdx) distinct.add(dex.stringDataOff(idx));
        check.count = distinct.size();
        check.distinctOffsets = distinct.size();

        // 检查顺序：标识符引用/合法性在长度之前。先告诉用户"这是标识符、引用在
        // 哪里、新名是否合法"，再谈等长；否则长度报错会掩盖改标识符的危险。
        Set<Integer> targetSet = new HashSet<Integer>(targetIdx);
        check.identifierUses = identifierUses(dex, targetSet);
        if (!check.identifierUses.isEmpty() && !force) {
            throw new IllegalStateException("警告：该字符串是标识符，引用处："
                    + joinComma(check.identifierUses)
                    + "，替换会连带改类名/方法名/字段名，已拒绝；确要改请用 force"
                    + "（force 仍校验新名合法性）");
        }
        if (!check.identifierUses.isEmpty()) {
            validateIdentifierReplacement(dex, targetSet, oldString, newString);
        }
        byte[] oldBytes = encodeMutf8(oldString);
        byte[] newBytes = encodeMutf8(newString);
        if (oldBytes.length != newBytes.length) {
            throw new IllegalArgumentException("encoded length differs: old=" + oldBytes.length
                    + " bytes, new=" + newBytes.length + " bytes (must be equal)");
        }
        if (oldString.length() != newString.length()) {
            throw new IllegalArgumentException("utf16 length differs: old=" + oldString.length()
                    + " chars, new=" + newString.length() + " chars (must be equal)");
        }
        // string_ids 全表严格排序检查（模拟替换后整表，不只看目标邻居）：
        // 原 dex 已在别处乱序时也拒绝，避免替换"成功"后 validate 才发现整表坏了；
        // 替换恰好修复目标处乱序则允许。
        String prevOrig = null;
        String prevNew = null;
        for (int i = 0; i < dex.stringCount; i++) {
            String orig = dex.string(i);
            String cur = targetSet.contains(i) ? newString : orig;
            if (prevNew != null && prevNew.compareTo(cur) >= 0) {
                boolean preExisting = prevOrig != null && prevOrig.compareTo(orig) >= 0
                        && !targetSet.contains(i) && !targetSet.contains(i - 1);
                if (preExisting) {
                    throw new IllegalArgumentException("原 dex string_ids 已乱序：index "
                            + (i - 1) + " \"" + abbrev(prevOrig) + "\" >= index " + i
                            + " \"" + abbrev(orig) + "\"，与本次替换无关但整表校验不通过，"
                            + "已拒绝替换（先修复该 dex 或用 validateError 定位）");
                }
                throw new IllegalArgumentException("替换后破坏 string_ids 排序：index "
                        + (i - 1) + " \"" + abbrev(prevNew) + "\" 必须 < index " + i
                        + " \"" + abbrev(cur) + "\"");
            }
            prevOrig = orig;
            prevNew = cur;
        }
        List<Integer> offsets = new ArrayList<Integer>();
        Set<Integer> seen = new HashSet<Integer>();
        for (int idx : targetIdx) {
            int dataOff = dex.stringDataOff(idx);
            if (!seen.add(dataOff)) continue;
            int[] cur = {dataOff};
            int utf16Len = readUleb128(data, cur);
            if (utf16Len != oldString.length()) {
                throw new IllegalArgumentException("string_data utf16 length mismatch at "
                        + dataOff + ": prefix=" + utf16Len + " actual=" + oldString.length());
            }
            int bytesOff = cur[0];
            if (bytesOff + newBytes.length >= data.length
                    || data[bytesOff + newBytes.length] != 0) {
                throw new IllegalArgumentException("string_data malformed at " + dataOff);
            }
            // 池中实际字节须与 old 的 MUTF-8 编码一致（防解码兼容形式被等长覆盖写坏）
            for (int i = 0; i < oldBytes.length; i++) {
                if (data[bytesOff + i] != oldBytes[i]) {
                    throw new IllegalArgumentException("string_data bytes differ from MUTF-8"
                            + " encoding at " + dataOff + " (non-canonical encoding, refuse)");
                }
            }
            offsets.add(dataOff);
        }
        dex.clearStringCache();
        return offsets;
    }

    private static String joinComma(List<String> list) {
        StringBuilder sb = new StringBuilder();
        for (String x : list) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(x);
        }
        return sb.toString();
    }

    /** 修复 SHA-1 signature 与 Adler32 checksum（就地）。 */
    public static void fixChecksums(byte[] data) {
        if (data == null || data.length < 0x70) throw new IllegalArgumentException("dex too short");
        byte[] sha = sha1(data, 32, data.length - 32);
        System.arraycopy(sha, 0, data, 12, 20);
        Adler32 adler = new Adler32();
        adler.update(data, 12, data.length - 12);
        put32(data, 8, (int) adler.getValue());
    }

    private static byte[] sha1(byte[] data, int off, int len) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            md.update(data, off, len);
            return md.digest();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-1 not available", e);
        }
    }

    // ------------------------------------------------------------------ MUTF-8

    /** MUTF-8 编码：NUL 为 C0 80，代理对逐个三字节编码。 */
    public static byte[] encodeMutf8(String s) {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        for (int i = 0; i < s.length(); i++) {
            int ch = s.charAt(i);
            if (ch >= 0x01 && ch <= 0x7f) {
                out.write(ch);
            } else if (ch <= 0x7ff) { // 含 NUL -> C0 80
                out.write(0xc0 | (ch >> 6));
                out.write(0x80 | (ch & 0x3f));
            } else {
                out.write(0xe0 | (ch >> 12));
                out.write(0x80 | ((ch >> 6) & 0x3f));
                out.write(0x80 | (ch & 0x3f));
            }
        }
        return out.toByteArray();
    }

    /** MUTF-8 解码（到 0x00 终止符为止）；兼容四字节标准 UTF-8。畸形抛 IllegalArgumentException。 */
    public static String decodeMutf8(byte[] data, int off) {
        StringBuilder sb = new StringBuilder();
        int i = off;
        while (true) {
            if (i >= data.length) throw new IllegalArgumentException("mutf8 string not terminated at " + off);
            int c = data[i] & 0xff;
            if (c == 0) break;
            if (c < 0x80) {
                sb.append((char) c);
                i++;
            } else if ((c & 0xe0) == 0xc0) {
                if (i + 1 >= data.length) throw new IllegalArgumentException("bad mutf8 sequence at " + i);
                int c2 = data[i + 1] & 0xff;
                if ((c2 & 0xc0) != 0x80) throw new IllegalArgumentException("bad mutf8 continuation at " + i);
                int v = ((c & 0x1f) << 6) | (c2 & 0x3f);
                if (v != 0 && v < 0x80) throw new IllegalArgumentException("overlong mutf8 at " + i);
                sb.append((char) v);
                i += 2;
            } else if ((c & 0xf0) == 0xe0) {
                if (i + 2 >= data.length) throw new IllegalArgumentException("bad mutf8 sequence at " + i);
                int c2 = data[i + 1] & 0xff;
                int c3 = data[i + 2] & 0xff;
                if ((c2 & 0xc0) != 0x80 || (c3 & 0xc0) != 0x80) {
                    throw new IllegalArgumentException("bad mutf8 continuation at " + i);
                }
                int v = ((c & 0x0f) << 12) | ((c2 & 0x3f) << 6) | (c3 & 0x3f);
                if (v < 0x800) throw new IllegalArgumentException("overlong mutf8 at " + i);
                sb.append((char) v); // 代理半个字符原样加入，成对时自然组成代理对
                i += 3;
            } else if ((c & 0xf8) == 0xf0) {
                if (i + 3 >= data.length) throw new IllegalArgumentException("bad utf8 sequence at " + i);
                int c2 = data[i + 1] & 0xff;
                int c3 = data[i + 2] & 0xff;
                int c4 = data[i + 3] & 0xff;
                if ((c2 & 0xc0) != 0x80 || (c3 & 0xc0) != 0x80 || (c4 & 0xc0) != 0x80) {
                    throw new IllegalArgumentException("bad utf8 continuation at " + i);
                }
                int cp = ((c & 0x07) << 18) | ((c2 & 0x3f) << 12) | ((c3 & 0x3f) << 6) | (c4 & 0x3f);
                if (cp >= 0x10000) {
                    cp -= 0x10000;
                    sb.append((char) (0xd800 + (cp >> 10)));
                    sb.append((char) (0xdc00 + (cp & 0x3ff)));
                } else {
                    sb.append((char) cp);
                }
                i += 4;
            } else {
                throw new IllegalArgumentException("bad mutf8 lead byte 0x" + Integer.toHexString(c) + " at " + i);
            }
        }
        return sb.toString();
    }

    static int readUleb128(byte[] data, int[] cur) {
        long result = 0;
        int shift = 0;
        for (int n = 0; n < 5; n++) {
            if (cur[0] >= data.length) throw new IllegalArgumentException("uleb128 out of bounds");
            int b = data[cur[0]++] & 0xff;
            result |= (long) (b & 0x7f) << shift;
            if ((b & 0x80) == 0) {
                if (result > Integer.MAX_VALUE) throw new IllegalArgumentException("uleb128 too large");
                return (int) result;
            }
            shift += 7;
        }
        throw new IllegalArgumentException("uleb128 too long");
    }

    // ------------------------------------------------------------------ DEX 模型

    private static class ClassData {
        List<Integer> fieldIdxs = new ArrayList<Integer>();
        List<Integer> fieldFlags = new ArrayList<Integer>();
        List<Integer> methodIdxs = new ArrayList<Integer>();
        List<Integer> methodFlags = new ArrayList<Integer>();
        List<Integer> codeOffs = new ArrayList<Integer>();
    }

    private static class Dex {
        byte[] data;
        String version;
        int stringCount, stringIdsOff;
        int typeCount, typeIdsOff;
        int protoCount, protoIdsOff;
        int fieldCount, fieldIdsOff;
        int methodCount, methodIdsOff;
        int classCount, classDefsOff;
        long linkSize, linkOff, mapOff, dataSize, dataOff;
        /**
         * 字符串缓存：Map 而非按 stringCount 预分配的数组（畸形 count 不会先
         * 吃掉几十 MB 引用数组），且条数有上限，超限整表清空后重填，
         * 大 dex 全量扫描时常驻字符串至多 MAX_CACHED_STRINGS 条。
         */
        final Map<Integer, String> stringCache = new HashMap<Integer, String>();
        static final int MAX_CACHED_STRINGS = 4096;

        static Dex parse(byte[] data) {
            if (data == null || data.length < 0x70) {
                throw new IllegalArgumentException("dex too short: " + (data == null ? 0 : data.length));
            }
            if (!isDexMagic(data)) throw new IllegalArgumentException("bad dex magic");
            long fileSize = u32(data, 32);
            if (fileSize != data.length) {
                throw new IllegalArgumentException("dex file_size mismatch: header=" + fileSize
                        + " actual=" + data.length);
            }
            if (u32(data, 36) != 0x70) throw new IllegalArgumentException("bad dex header_size " + u32(data, 36));
            if (u32(data, 40) != 0x12345678L) {
                throw new IllegalArgumentException("unsupported dex endian_tag 0x" + Long.toHexString(u32(data, 40)));
            }
            String version = new String(new char[]{(char) data[4], (char) data[5], (char) data[6]});
            if (!isKnownVersion(version)) {
                // 未知版本不按旧格式解析/修改（与 validateError 口径一致）
                throw new IllegalArgumentException("unknown dex version " + version);
            }
            Dex dex = new Dex();
            dex.data = data;
            dex.version = version;
            dex.stringCount = sectionCount(data, 56, "string_ids");
            dex.stringIdsOff = sectionOff(data, 60, dex.stringCount, 4, "string_ids");
            dex.typeCount = sectionCount(data, 64, "type_ids");
            dex.typeIdsOff = sectionOff(data, 68, dex.typeCount, 4, "type_ids");
            dex.protoCount = sectionCount(data, 72, "proto_ids");
            dex.protoIdsOff = sectionOff(data, 76, dex.protoCount, 12, "proto_ids");
            dex.fieldCount = sectionCount(data, 80, "field_ids");
            dex.fieldIdsOff = sectionOff(data, 84, dex.fieldCount, 8, "field_ids");
            dex.methodCount = sectionCount(data, 88, "method_ids");
            dex.methodIdsOff = sectionOff(data, 92, dex.methodCount, 8, "method_ids");
            dex.classCount = sectionCount(data, 96, "class_defs");
            dex.classDefsOff = sectionOff(data, 100, dex.classCount, 32, "class_defs");
            dex.linkSize = u32(data, 44);   // link_size@44
            dex.linkOff = u32(data, 48);    // link_off@48（勿与 link_size 对调）
            dex.mapOff = u32(data, 52);
            dex.dataSize = u32(data, 104);
            dex.dataOff = u32(data, 108);
            checkSectionOverlap(data, dex);
            return dex;
        }

        /**
         * parse 阶段即查 section 重叠（不只 validate）：id section 之间、与
         * header/link/map/data 之间不得重叠（map/link 位于 data 内是正常布局，
         * 豁免）；越界同样拒绝。畸形 dex 在搜索/替换入口就报错，不带病操作。
         */
        private static void checkSectionOverlap(byte[] data, Dex dex) {
            long[][] secs = new long[9][];
            String[] names = {"string_ids", "type_ids", "proto_ids", "field_ids",
                    "method_ids", "class_defs", "link", "map", "data"};
            secs[0] = new long[]{dex.stringIdsOff, (long) dex.stringCount * 4};
            secs[1] = new long[]{dex.typeIdsOff, (long) dex.typeCount * 4};
            secs[2] = new long[]{dex.protoIdsOff, (long) dex.protoCount * 12};
            secs[3] = new long[]{dex.fieldIdsOff, (long) dex.fieldCount * 8};
            secs[4] = new long[]{dex.methodIdsOff, (long) dex.methodCount * 8};
            secs[5] = new long[]{dex.classDefsOff, (long) dex.classCount * 32};
            secs[6] = new long[]{dex.linkOff, dex.linkSize};
            secs[7] = new long[]{dex.mapOff, 0};
            secs[8] = new long[]{dex.dataOff, dex.dataSize};
            if (secs[7][0] != 0) {
                if (secs[7][0] + 4 > data.length) {
                    throw new IllegalArgumentException("map_off out of bounds: " + secs[7][0]);
                }
                long mapSize = u32(data, (int) secs[7][0]);
                if (mapSize > 0x10000) {
                    throw new IllegalArgumentException("map size too large: " + mapSize);
                }
                secs[7][1] = 4 + mapSize * 12;
            }
            for (int i = 0; i < secs.length; i++) {
                long off = secs[i][0], size = secs[i][1];
                if (size == 0) continue;
                if (off < 0x70 || off + size > data.length) {
                    throw new IllegalArgumentException(names[i]
                            + " section out of bounds: off=" + off + " size=" + size);
                }
                for (int j = i + 1; j < secs.length; j++) {
                    long o2 = secs[j][0], s2 = secs[j][1];
                    if (s2 == 0) continue;
                    if (j == 8 && (i == 6 || i == 7)) continue; // link/map 在 data 内
                    if (off < o2 + s2 && o2 < off + size) {
                        throw new IllegalArgumentException("section overlap: " + names[i]
                                + " [" + off + "," + (off + size) + ") vs " + names[j]
                                + " [" + o2 + "," + (o2 + s2) + ")");
                    }
                }
            }
        }

        private static int sectionCount(byte[] data, int off, String name) {
            long n = u32(data, off);
            if (n > 0x1000000) throw new IllegalArgumentException(name + " count too large: " + n);
            return (int) n;
        }

        private static int sectionOff(byte[] data, int off, int count, int entrySize, String name) {
            long o = u32(data, off);
            if (count == 0) return 0;
            if (o < 0x70 || o + (long) count * entrySize > data.length) {
                throw new IllegalArgumentException(name + " section out of bounds: off=" + o + " count=" + count);
            }
            return (int) o;
        }

        int stringDataOff(int idx) {
            checkIdx(idx, stringCount, "string");
            long off = u32(data, stringIdsOff + idx * 4);
            if (off <= 0 || off >= data.length) {
                throw new IllegalArgumentException("string_data offset out of bounds index=" + idx + " off=" + off);
            }
            return (int) off;
        }

        String string(int idx) {
            checkIdx(idx, stringCount, "string");
            String cached = stringCache.get(idx);
            if (cached != null) return cached;
            int[] cur = {stringDataOff(idx)};
            readUleb128(data, cur); // utf16 长度（不强制与解码结果一致）
            String s = decodeMutf8(data, cur[0]);
            if (stringCache.size() >= MAX_CACHED_STRINGS) clearStringCache();
            stringCache.put(idx, s);
            return s;
        }

        void clearStringCache() {
            stringCache.clear();
        }

        String typeDescriptor(int typeIdx) {
            checkIdx(typeIdx, typeCount, "type");
            int descIdx = (int) u32(data, typeIdsOff + typeIdx * 4);
            return string(descIdx);
        }

        String classDescriptor(int classDefIdx) {
            checkIdx(classDefIdx, classCount, "class_def");
            int classIdx = (int) u32(data, classDefsOff + classDefIdx * 32);
            return typeDescriptor(classIdx);
        }

        String methodOwner(int methodIdx) {
            checkIdx(methodIdx, methodCount, "method");
            int classIdx = u16(data, methodIdsOff + methodIdx * 8);
            return typeDescriptor(classIdx);
        }

        String methodName(int methodIdx) {
            checkIdx(methodIdx, methodCount, "method");
            int nameIdx = (int) u32(data, methodIdsOff + methodIdx * 8 + 4);
            return string(nameIdx);
        }

        String methodSignature(int methodIdx) {
            checkIdx(methodIdx, methodCount, "method");
            int protoIdx = u16(data, methodIdsOff + methodIdx * 8 + 2);
            checkIdx(protoIdx, protoCount, "proto");
            int protoOff = protoIdsOff + protoIdx * 12;
            int returnTypeIdx = (int) u32(data, protoOff + 4);
            long paramsOff = u32(data, protoOff + 8);
            StringBuilder sb = new StringBuilder("(");
            if (paramsOff != 0) {
                if (paramsOff + 4 > data.length) {
                    throw new IllegalArgumentException("proto parameters out of bounds");
                }
                long n = u32(data, (int) paramsOff);
                if (paramsOff + 4 + n * 2 > data.length) {
                    throw new IllegalArgumentException("proto parameters out of bounds");
                }
                for (int i = 0; i < n; i++) {
                    int t = u16(data, (int) paramsOff + 4 + i * 2);
                    sb.append(typeDescriptor(t));
                }
            }
            sb.append(')').append(typeDescriptor(returnTypeIdx));
            return sb.toString();
        }

        String fieldName(int fieldIdx) {
            checkIdx(fieldIdx, fieldCount, "field");
            int nameIdx = (int) u32(data, fieldIdsOff + fieldIdx * 8 + 4);
            return string(nameIdx);
        }

        String fieldType(int fieldIdx) {
            checkIdx(fieldIdx, fieldCount, "field");
            int typeIdx = u16(data, fieldIdsOff + fieldIdx * 8 + 2);
            return typeDescriptor(typeIdx);
        }

        int findClass(String className) {
            int idx = findClassOrMinusOne(className);
            if (idx < 0) throw new IllegalArgumentException("class not found: " + className);
            return idx;
        }

        /** 不存在返回 -1；简单名歧义仍抛 IllegalArgumentException。 */
        int findClassOrMinusOne(String className) {
            if (className == null || className.length() == 0) {
                throw new IllegalArgumentException("class name is empty");
            }
            String descriptor = null;
            if (className.startsWith("L") && className.endsWith(";")) {
                descriptor = className;
            } else if (className.indexOf('/') >= 0) {
                descriptor = "L" + className + ";";
            } else if (className.indexOf('.') >= 0) {
                descriptor = "L" + className.replace('.', '/') + ";";
            }
            if (descriptor != null) {
                for (int i = 0; i < classCount; i++) {
                    if (descriptor.equals(classDescriptor(i))) return i;
                }
                return -1;
            }
            // 简单名
            List<Integer> matches = new ArrayList<Integer>();
            String suffix = "/" + className + ";";
            String exact = "L" + className + ";";
            for (int i = 0; i < classCount; i++) {
                String d = classDescriptor(i);
                if (d.endsWith(suffix) || d.equals(exact)) matches.add(i);
            }
            if (matches.isEmpty()) return -1;
            if (matches.size() > 1) {
                StringBuilder sb = new StringBuilder("ambiguous class name ").append(className).append(": ");
                for (int i = 0; i < matches.size() && i < 10; i++) {
                    if (i > 0) sb.append(", ");
                    sb.append(classDescriptor(matches.get(i)));
                }
                throw new IllegalArgumentException(sb.toString());
            }
            return matches.get(0);
        }

        ClassData readClassData(int off) {
            if (off <= 0 || off >= data.length) {
                throw new IllegalArgumentException("class_data offset out of bounds: " + off);
            }
            int[] cur = {off};
            int staticFields = readUleb128(data, cur);
            int instanceFields = readUleb128(data, cur);
            int directMethods = readUleb128(data, cur);
            int virtualMethods = readUleb128(data, cur);
            if (staticFields > 0x100000 || instanceFields > 0x100000
                    || directMethods > 0x100000 || virtualMethods > 0x100000) {
                throw new IllegalArgumentException("class_data counts too large");
            }
            ClassData cd = new ClassData();
            int fieldIdx = 0;
            for (int i = 0; i < staticFields + instanceFields; i++) {
                if (i == staticFields) fieldIdx = 0;
                fieldIdx += readUleb128(data, cur);
                int flags = readUleb128(data, cur);
                checkIdx(fieldIdx, fieldCount, "field");
                cd.fieldIdxs.add(fieldIdx);
                cd.fieldFlags.add(flags);
            }
            int methodIdx = 0;
            for (int i = 0; i < directMethods + virtualMethods; i++) {
                if (i == directMethods) methodIdx = 0;
                methodIdx += readUleb128(data, cur);
                int flags = readUleb128(data, cur);
                int codeOff = readUleb128(data, cur);
                checkIdx(methodIdx, methodCount, "method");
                if (codeOff != 0 && (codeOff < 0 || codeOff + 16 > data.length)) {
                    throw new IllegalArgumentException("code_item offset out of bounds: " + codeOff);
                }
                cd.methodIdxs.add(methodIdx);
                cd.methodFlags.add(flags);
                cd.codeOffs.add(codeOff);
            }
            return cd;
        }

        private void checkIdx(int idx, int count, String what) {
            if (idx < 0 || idx >= count) {
                throw new IllegalArgumentException(what + " index out of bounds: " + idx + " count=" + count);
            }
        }
    }

    private static String accessFlags(int flags, boolean field) {
        StringBuilder sb = new StringBuilder();
        if ((flags & 0x0001) != 0) appendMod(sb, "public");
        if ((flags & 0x0002) != 0) appendMod(sb, "private");
        if ((flags & 0x0004) != 0) appendMod(sb, "protected");
        if ((flags & 0x0008) != 0) appendMod(sb, "static");
        if ((flags & 0x0010) != 0) appendMod(sb, "final");
        if (field) {
            if ((flags & 0x0040) != 0) appendMod(sb, "volatile");
            if ((flags & 0x0080) != 0) appendMod(sb, "transient");
        } else {
            if ((flags & 0x0020) != 0) appendMod(sb, "synchronized");
            if ((flags & 0x0040) != 0) appendMod(sb, "bridge");
            if ((flags & 0x0080) != 0) appendMod(sb, "varargs");
            if ((flags & 0x0100) != 0) appendMod(sb, "native");
            if ((flags & 0x0400) != 0) appendMod(sb, "abstract");
            if ((flags & 0x0800) != 0) appendMod(sb, "strictfp");
        }
        if ((flags & 0x1000) != 0) appendMod(sb, "synthetic");
        return sb.toString();
    }

    private static void appendMod(StringBuilder sb, String mod) {
        if (sb.length() > 0) sb.append(' ');
        sb.append(mod);
    }

    // ------------------------------------------------------------------ 基础读写

    static int u16(byte[] b, int off) {
        if (off < 0 || off + 2 > b.length) throw new IllegalArgumentException("u16 out of bounds at " + off);
        return (b[off] & 0xff) | ((b[off + 1] & 0xff) << 8);
    }

    static long u32(byte[] b, int off) {
        if (off < 0 || off + 4 > b.length) throw new IllegalArgumentException("u32 out of bounds at " + off);
        return (b[off] & 0xffL) | ((b[off + 1] & 0xffL) << 8)
                | ((b[off + 2] & 0xffL) << 16) | ((b[off + 3] & 0xffL) << 24);
    }

    static void put32(byte[] b, int off, int v) {
        b[off] = (byte) (v & 0xff);
        b[off + 1] = (byte) ((v >> 8) & 0xff);
        b[off + 2] = (byte) ((v >> 16) & 0xff);
        b[off + 3] = (byte) ((v >> 24) & 0xff);
    }
}

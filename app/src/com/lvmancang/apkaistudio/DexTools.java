package com.lvmancang.apkaistudio;

import java.io.File;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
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

    /** 校验 magic / file_size / Adler32 checksum / SHA-1 signature，全部通过返回 true（不抛异常）。 */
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

    // ------------------------------------------------------------------ 搜索

    public static SearchResult search(byte[] data, String keyword, int mode) {
        return search(data, keyword, mode, DEFAULT_LIMIT);
    }

    /**
     * 按关键字子串搜索（不区分大小写）。mode: MODE_ALL/CLASS/METHOD/STRING。
     * 类命中为已定义类的描述符 "Lcom/foo/Bar;"；
     * 方法命中形如 "Lcom/foo/Bar;->onCreate(Landroid/os/Bundle;)V"（含所属类）；
     * 字符串命中为字符串本身。hits 最多 limit 条，total 为命中总数。
     */
    public static SearchResult search(byte[] data, String keyword, int mode, int limit) {
        if (keyword == null || keyword.length() == 0) {
            throw new IllegalArgumentException("keyword is empty");
        }
        if (limit <= 0) limit = DEFAULT_LIMIT;
        Dex dex = Dex.parse(data);
        String kw = keyword.toLowerCase();
        SearchResult r = new SearchResult();

        if (mode == MODE_ALL || mode == MODE_CLASS) {
            for (int i = 0; i < dex.classCount; i++) {
                String desc = dex.classDescriptor(i);
                if (desc.toLowerCase().contains(kw)) addHit(r, desc, limit);
            }
        }
        if (mode == MODE_ALL || mode == MODE_METHOD) {
            for (int i = 0; i < dex.methodCount; i++) {
                String name = dex.methodName(i);
                String owner = dex.methodOwner(i);
                if (name.toLowerCase().contains(kw) || owner.toLowerCase().contains(kw)) {
                    addHit(r, owner + "->" + name + dex.methodSignature(i), limit);
                }
            }
        }
        if (mode == MODE_ALL || mode == MODE_STRING) {
            for (int i = 0; i < dex.stringCount; i++) {
                String s = dex.string(i);
                if (s.toLowerCase().contains(kw)) addHit(r, s, limit);
            }
        }
        if (mode != MODE_ALL && mode != MODE_CLASS && mode != MODE_METHOD && mode != MODE_STRING) {
            throw new IllegalArgumentException("unknown search mode " + mode);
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
    public static List<String> classContext(byte[] data, String className) {
        return classInfo(data, className).methods;
    }

    public static ClassInfo classInfo(byte[] data, String className) {
        Dex dex = Dex.parse(data);
        int classDefIdx = dex.findClass(className);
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
                0x5f, 0x60, 0x61, 0x62, 0x63, 0x64, 0x65, 0x66, 0x67, 0x68, 0x69, 0x6a, 0x6b, 0x6c,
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

    /**
     * 等长替换所有与 oldString 精确相等的 string_data，<b>就地修改 data</b>，返回替换处数
     * （未找到返回 0 且不改动字节）。要求新旧字符串 MUTF-8 编码字节数相等、且 UTF-16
     * 字符数相等（uleb128 长度前缀不变），否则抛 IllegalArgumentException 说明原因——
     * 不做空格补齐，以免改变字符串内容。替换后修复 SHA-1（覆盖 32..end 写回 12..31）
     * 与 Adler32（覆盖 12..end 写回 8..11）。
     */
    public static int replaceString(byte[] data, String oldString, String newString) {
        if (oldString == null || newString == null) {
            throw new IllegalArgumentException("old/new string is null");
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
        Dex dex = Dex.parse(data);
        Set<Integer> doneOffsets = new HashSet<Integer>();
        int count = 0;
        for (int i = 0; i < dex.stringCount; i++) {
            if (!oldString.equals(dex.string(i))) continue;
            int dataOff = dex.stringDataOff(i);
            if (!doneOffsets.add(dataOff)) continue;
            int[] cur = {dataOff};
            readUleb128(data, cur); // 跳过 utf16 长度前缀（不变）
            int bytesOff = cur[0];
            if (bytesOff + newBytes.length >= data.length
                    || data[bytesOff + newBytes.length] != 0) {
                throw new IllegalArgumentException("string_data malformed at " + dataOff);
            }
            System.arraycopy(newBytes, 0, data, bytesOff, newBytes.length);
            count++;
        }
        if (count > 0) fixChecksums(data);
        return count;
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
        String[] stringCache;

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
            Dex dex = new Dex();
            dex.data = data;
            dex.version = new String(new char[]{(char) data[4], (char) data[5], (char) data[6]});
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
            dex.stringCache = new String[dex.stringCount];
            return dex;
        }

        private static int sectionCount(byte[] data, int off, String name) {
            long n = u32(data, off);
            if (n > 0x1000000) throw new IllegalArgumentException(name + " count too large: " + n);
            return (int) n;
        }

        private static int sectionOff(byte[] data, int off, int count, int entrySize, String name) {
            long o = u32(data, off);
            if (count == 0) return 0;
            if (o <= 0 || o + (long) count * entrySize > data.length) {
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
            if (stringCache[idx] != null) return stringCache[idx];
            int[] cur = {stringDataOff(idx)};
            readUleb128(data, cur); // utf16 长度（不强制与解码结果一致）
            String s = decodeMutf8(data, cur[0]);
            stringCache[idx] = s;
            return s;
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
                throw new IllegalArgumentException("class not found: " + className);
            }
            // 简单名
            List<Integer> matches = new ArrayList<Integer>();
            String suffix = "/" + className + ";";
            String exact = "L" + className + ";";
            for (int i = 0; i < classCount; i++) {
                String d = classDescriptor(i);
                if (d.endsWith(suffix) || d.equals(exact)) matches.add(i);
            }
            if (matches.isEmpty()) throw new IllegalArgumentException("class not found: " + className);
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

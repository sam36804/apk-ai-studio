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

    /** 校验 magic/版本 / file_size / section 边界与重叠 / id 表排序 /
     *  引用索引完整性（type/proto/field/method/class_defs 的索引与偏移
     *  越界）/ Adler32 / SHA-1，全部通过返回 true（不抛异常）。
     *  含指令内引用索引，不含字节码语义，不称完整校验。 */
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
            String sdErr = validateStringData(data, dex, secs, names);
            if (sdErr != null) return sdErr;
            String mapErr = validateMap(data, dex);
            if (mapErr != null) return mapErr;
            String refErr = validateReferences(data, dex);
            if (refErr != null) return refErr;
            dex.clearStringCache();
            return null;
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
    }


    /**
     * string_data 区间校验：每个 string_id 指向的 string_data_item
     * （uleb128 长度+MUTF-8+终止符）不得互相重叠（共享同一偏移除外，
     * 那是合法去重）、不得压 header/id section。重叠意味着改一串
     * 会踩坏另一串，等长替换的假通过来源之一。
     */
    private static String validateStringData(byte[] data, Dex dex,
            long[][] secs, String[] names) {
        java.util.Map<Long, Long> byOff =
                new java.util.TreeMap<Long, Long>();
        for (int i = 0; i < dex.stringCount; i++) {
            long off = u32(data, dex.stringIdsOff + i * 4);
            if (off < 0x70 || off >= data.length)
                return "string_data offset out of bounds at index " + i
                        + ": " + off;
            if (byOff.containsKey(Long.valueOf(off))) continue;
            int[] cur = {(int) off};
            int utf16Len;
            try {
                utf16Len = readUleb128(data, cur);
                String str = decodeMutf8(data, cur[0]);
                if (str.length() != utf16Len)
                    return "string_data utf16 length mismatch at index " + i
                            + ": declared " + utf16Len + " actual "
                            + str.length();
                // 终止符位置：重新扫描到 0
                int end = cur[0];
                while (end < data.length && data[end] != 0) end++;
                if (end >= data.length)
                    return "string_data not terminated at index " + i;
                byOff.put(Long.valueOf(off), Long.valueOf(end + 1L));
            } catch (IllegalArgumentException e) {
                return "string_data invalid at index " + i + ": "
                        + e.getMessage();
            }
        }
        long prevOff = -1, prevEnd = -1;
        for (java.util.Map.Entry<Long, Long> e : byOff.entrySet()) {
            long off = e.getKey().longValue();
            long end = e.getValue().longValue();
            if (off < prevEnd)
                return "string_data overlap: [" + prevOff + "," + prevEnd
                        + ") vs [" + off + "," + end + ")";
            for (int i = 0; i < 6; i++) {
                long so = secs[i][0], ss = secs[i][1];
                if (ss > 0 && off < so + ss && so < end)
                    return "string_data overlaps " + names[i]
                            + " section at offset " + off;
            }
            prevOff = off;
            prevEnd = end;
        }
        return null;
    }

    /**
     * map_list 校验：条目按 offset 递增、type 已知、size/offset 在文件内；
     * call_site_ids 指向的 encoded_array 与 method_handles 条目索引合法。
     */
    private static String validateMap(byte[] data, Dex dex) {
        if (dex.mapOff == 0) return null;
        if (dex.mapOff + 4 > data.length) return "map_off out of bounds";
        long mapSize = u32(data, (int) dex.mapOff);
        if (mapSize > 0x10000) return "map size too large: " + mapSize;
        if (dex.mapOff + 4 + mapSize * 12 > data.length)
            return "map_list out of bounds";
        long prevOff = -1;
        for (long i = 0; i < mapSize; i++) {
            long at = dex.mapOff + 4 + i * 12;
            int type = u16(data, (int) at);
            long size = u32(data, (int) at + 4);
            long off = u32(data, (int) at + 8);
            if (size > 0 && off < prevOff)
                return "map_list not sorted by offset at entry " + i;
            if (size > 0) prevOff = off;
            if (size > 0 && type != 0x0000 && (off < 0x70 || off >= data.length))
                return "map_list entry offset out of bounds: type=0x"
                        + Integer.toHexString(type) + " off=" + off;
            // 已知 type 的条目大小下限检查（固定大小条目）
            int itemSize = mapItemSize(type);
            if (itemSize > 0 && size > 0 && type != 0x0000
                    && off + size * itemSize > data.length)
                return "map_list section out of bounds: type=0x"
                        + Integer.toHexString(type);
        }
        for (int i = 0; i < dex.callSiteCount; i++) {
            long off = u32(data, dex.callSiteOff + i * 4);
            String e = validateEncodedArray(data, dex, off);
            if (e != null) return "call_site invalid at index " + i + ": " + e;
        }
        for (int i = 0; i < dex.methodHandleCount; i++) {
            int at = dex.methodHandleOff + i * 8;
            int kind = u16(data, at);
            int idx = u16(data, at + 4);
            if (kind > 8)
                return "method_handle kind out of range at index " + i
                        + ": " + kind;
            // kind 0-3 field，4-8 method
            if (kind <= 3 && idx >= dex.fieldCount)
                return "method_handle field_idx out of bounds at index " + i;
            if (kind >= 4 && idx >= dex.methodCount)
                return "method_handle method_idx out of bounds at index " + i;
        }
        return null;
    }

    private static int mapItemSize(int type) {
        switch (type) {
            case 0x0000: return 0x70;   // header
            case 0x0001: return 4;      // string_id
            case 0x0002: return 4;      // type_id
            case 0x0003: return 12;     // proto_id
            case 0x0004: return 8;      // field_id
            case 0x0005: return 8;      // method_id
            case 0x0006: return 32;     // class_def
            case 0x0007: return 4;      // call_site_id
            case 0x0008: return 8;      // method_handle
            default: return 0;          // data 区变长条目不按固定大小查
        }
    }

    /**
     * 引用完整性（力所能及范围）：proto/field/method/class_defs 里每个
     * 索引都须落在对应 id 表内；annotations 目录/集合/条目、
     * static_values encoded_array、code_item（insns/tries/handlers）
     * 做全范围边界与索引检查。指令内引用（const-string/invoke 等的
     * 索引）与字节码语义不在此范围——validate 通过只证明结构与
     * id 引用不越界，不证明字节码语义有效。
     */
    private static String validateReferences(byte[] data, Dex dex) {
        for (int i = 0; i < dex.protoCount; i++) {
            int off = dex.protoIdsOff + i * 12;
            long shorty = u32(data, off);
            if (shorty >= dex.stringCount)
                return "proto shorty_idx out of bounds at index " + i
                        + ": " + shorty + " >= string_count " + dex.stringCount;
            long ret = u32(data, off + 4);
            if (ret >= dex.typeCount)
                return "proto return_type_idx out of bounds at index " + i
                        + ": " + ret + " >= type_count " + dex.typeCount;
            int[] params = protoParams(data, off); // 越界抛 IllegalArgumentException
            for (int t : params)
                if (t >= dex.typeCount)
                    return "proto parameter type_idx out of bounds at index "
                            + i + ": " + t + " >= type_count " + dex.typeCount;
        }
        for (int i = 0; i < dex.fieldCount; i++) {
            int off = dex.fieldIdsOff + i * 8;
            int cls = u16(data, off), type = u16(data, off + 2);
            long name = u32(data, off + 4);
            if (cls >= dex.typeCount)
                return "field class_idx out of bounds at index " + i
                        + ": " + cls + " >= type_count " + dex.typeCount;
            if (type >= dex.typeCount)
                return "field type_idx out of bounds at index " + i
                        + ": " + type + " >= type_count " + dex.typeCount;
            if (name >= dex.stringCount)
                return "field name_idx out of bounds at index " + i
                        + ": " + name + " >= string_count " + dex.stringCount;
        }
        for (int i = 0; i < dex.methodCount; i++) {
            int off = dex.methodIdsOff + i * 8;
            int cls = u16(data, off), proto = u16(data, off + 2);
            long name = u32(data, off + 4);
            if (cls >= dex.typeCount)
                return "method class_idx out of bounds at index " + i
                        + ": " + cls + " >= type_count " + dex.typeCount;
            if (proto >= dex.protoCount)
                return "method proto_idx out of bounds at index " + i
                        + ": " + proto + " >= proto_count " + dex.protoCount;
            if (name >= dex.stringCount)
                return "method name_idx out of bounds at index " + i
                        + ": " + name + " >= string_count " + dex.stringCount;
        }
        // class_defs 实际产物不保证按 class_idx 排序（真实 dex 有乱序，
        // ART 可装），只查重复定义不查排序，避免误杀
        java.util.Set<Long> seenClassIdx = new java.util.HashSet<Long>();
        for (int i = 0; i < dex.classCount; i++) {
            int off = dex.classDefsOff + i * 32;
            long cls = u32(data, off);
            if (cls >= dex.typeCount)
                return "class_def class_idx out of bounds at index " + i
                        + ": " + cls + " >= type_count " + dex.typeCount;
            if (!seenClassIdx.add(Long.valueOf(cls)))
                return "duplicate class_def class_idx at index " + i
                        + ": " + cls;
            long sup = u32(data, off + 8);
            if (sup != 0xffffffffL && sup >= dex.typeCount)
                return "class_def superclass_idx out of bounds at index " + i
                        + ": " + sup + " >= type_count " + dex.typeCount;
            long ifaces = u32(data, off + 12);
            if (ifaces != 0) {
                if (ifaces + 4 > data.length)
                    return "class_def interfaces_off out of bounds at index "
                            + i + ": " + ifaces;
                long n = u32(data, (int) ifaces);
                if (n > 0x10000 || ifaces + 4 + n * 2 > data.length)
                    return "class_def interfaces list out of bounds at index "
                            + i;
                for (int k = 0; k < n; k++) {
                    int t = u16(data, (int) ifaces + 4 + k * 2);
                    if (t >= dex.typeCount)
                        return "class_def interface type_idx out of bounds"
                                + " at index " + i + ": " + t
                                + " >= type_count " + dex.typeCount;
                }
            }
            long src = u32(data, off + 16);
            if (src != 0xffffffffL && src >= dex.stringCount)
                return "class_def source_file_idx out of bounds at index "
                        + i + ": " + src + " >= string_count "
                        + dex.stringCount;
            long ann = u32(data, off + 20);
            if (ann != 0) {
                String annErr = validateAnnotationsDirectory(data, dex, ann);
                if (annErr != null)
                    return "class_def annotations invalid at index "
                            + i + ": " + annErr;
            }
            long classData = u32(data, off + 24);
            if (classData != 0) {
                // readClassData 查 field/method 索引与 code_off 边界，
                // 越界抛 IllegalArgumentException 由 validateSections 转原因
                if (classData >= data.length)
                    return "class_def class_data_off out of bounds at index "
                            + i + ": " + classData;
                ClassData cd = dex.readClassData((int) classData);
                for (int codeOff : cd.codeOffs) {
                    if (codeOff == 0) continue;
                    String codeErr = validateCodeItem(data, dex, codeOff);
                    if (codeErr != null)
                        return "code_item invalid at class index "
                                + i + ": " + codeErr;
                }
            }
            long staticValues = u32(data, off + 28);
            if (staticValues != 0) {
                String svErr = validateEncodedArray(data, dex, staticValues);
                if (svErr != null)
                    return "class_def static_values invalid at index "
                            + i + ": " + svErr;
            }
        }
        return null;
    }


    /** annotations_directory_item 全查：目录头、field/method/parameter
     *  条目范围与索引、每个 annotation_set 及其条目。返回错误原因或 null。 */
    private static String validateAnnotationsDirectory(byte[] data, Dex dex,
            long off) {
        if (off + 16 > data.length)
            return "annotations_directory out of bounds: " + off;
        long classAnn = u32(data, (int) off);
        long fieldsSize = u32(data, (int) off + 4);
        long methodsSize = u32(data, (int) off + 8);
        long paramsSize = u32(data, (int) off + 12);
        if (fieldsSize > 0x10000 || methodsSize > 0x10000
                || paramsSize > 0x10000)
            return "annotations_directory counts too large";
        long entriesEnd = off + 16 + (fieldsSize + methodsSize
                + paramsSize) * 8;
        if (entriesEnd > data.length)
            return "annotations_directory entries out of bounds";
        if (classAnn != 0) {
            String e = validateAnnotationSet(data, dex, classAnn);
            if (e != null) return "class annotations: " + e;
        }
        long cur = off + 16;
        for (long k = 0; k < fieldsSize; k++, cur += 8) {
            long idx = u32(data, (int) cur);
            if (idx >= dex.fieldCount)
                return "field annotation field_idx out of bounds: " + idx;
            String e = validateAnnotationSet(data, dex,
                    u32(data, (int) cur + 4));
            if (e != null) return "field annotations: " + e;
        }
        for (long k = 0; k < methodsSize; k++, cur += 8) {
            long idx = u32(data, (int) cur);
            if (idx >= dex.methodCount)
                return "method annotation method_idx out of bounds: " + idx;
            String e = validateAnnotationSet(data, dex,
                    u32(data, (int) cur + 4));
            if (e != null) return "method annotations: " + e;
        }
        for (long k = 0; k < paramsSize; k++, cur += 8) {
            long idx = u32(data, (int) cur);
            if (idx >= dex.methodCount)
                return "parameter annotation method_idx out of bounds: " + idx;
            long refList = u32(data, (int) cur + 4);
            if (refList == 0) continue;
            if (refList + 4 > data.length)
                return "annotation_set_ref_list out of bounds";
            long n = u32(data, (int) refList);
            if (n > 0x10000 || refList + 4 + n * 4 > data.length)
                return "annotation_set_ref_list entries out of bounds";
            for (long j = 0; j < n; j++) {
                long setOff = u32(data, (int) refList + 4 + (int) j * 4);
                if (setOff == 0) continue;
                String e = validateAnnotationSet(data, dex, setOff);
                if (e != null) return "parameter annotations: " + e;
            }
        }
        return null;
    }

    private static String validateAnnotationSet(byte[] data, Dex dex,
            long off) {
        if (off == 0) return "annotation_set offset is 0";
        if (off + 4 > data.length) return "annotation_set out of bounds";
        long n = u32(data, (int) off);
        if (n > 0x10000 || off + 4 + n * 4 > data.length)
            return "annotation_set entries out of bounds";
        for (long k = 0; k < n; k++) {
            long itemOff = u32(data, (int) off + 4 + (int) k * 4);
            if (itemOff + 1 > data.length)
                return "annotation_item out of bounds";
            int visibility = data[(int) itemOff] & 0xff;
            if (visibility > 2)
                return "annotation visibility out of range: " + visibility;
            int[] cur = {(int) itemOff + 1}; // visibility 字节
            String e = validateEncodedAnnotation(data, dex, cur, 0);
            if (e != null) return e;
        }
        return null;
    }

    private static String validateEncodedAnnotation(byte[] data, Dex dex,
            int[] cur, int depth) {
        if (depth > 16) return "encoded_annotation nesting too deep";
        try {
            int typeIdx = readUleb128(data, cur);
            if (typeIdx >= dex.typeCount)
                return "annotation type_idx out of bounds: " + typeIdx;
            int size = readUleb128(data, cur);
            if (size > 0x10000) return "annotation element count too large";
            for (int k = 0; k < size; k++) {
                int nameIdx = readUleb128(data, cur);
                if (nameIdx >= dex.stringCount)
                    return "annotation element name_idx out of bounds: "
                            + nameIdx;
                String e = validateEncodedValue(data, dex, cur, depth + 1);
                if (e != null) return e;
            }
            return null;
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
    }

    private static String validateEncodedArray(byte[] data, Dex dex,
            long off) {
        if (off <= 0 || off >= data.length)
            return "encoded_array offset out of bounds: " + off;
        int[] cur = {(int) off};
        try {
            int size = readUleb128(data, cur);
            if (size > 0x100000) return "encoded_array size too large";
            for (int k = 0; k < size; k++) {
                String e = validateEncodedValue(data, dex, cur, 0);
                if (e != null) return e;
            }
            return null;
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
    }

    /** encoded_value 边界与索引检查（不验语义）。 */
    private static String validateEncodedValue(byte[] data, Dex dex,
            int[] cur, int depth) {
        if (depth > 16) return "encoded_value nesting too deep";
        if (cur[0] >= data.length) return "encoded_value out of bounds";
        int header = data[cur[0]++] & 0xff;
        int type = header & 0x1f;
        int arg = header >>> 5;
        // value_arg 须在该类型合法范围（size-1 上限）：超限 ART 拒绝，
        // 只按 arg+1 跳字节会把畸形注解判通过
        int maxArg;
        switch (type) {
            case 0x00: maxArg = 0; break;                    // byte
            case 0x02: case 0x03: maxArg = 1; break;         // short/char
            case 0x04: case 0x10: maxArg = 3; break;         // int/float
            case 0x06: case 0x11: maxArg = 7; break;         // long/double
            case 0x15: case 0x17: case 0x18: case 0x19:
            case 0x1a: case 0x1b: maxArg = 3; break;         // 索引类
            case 0x16: maxArg = 1; break;                    // method handle
            case 0x1c: case 0x1d: case 0x1e: maxArg = 0; break;
            case 0x1f: maxArg = 1; break;                    // boolean
            default: maxArg = -1; break;
        }
        if (maxArg >= 0 && arg > maxArg)
            return "encoded_value arg out of range: type=0x"
                    + Integer.toHexString(type) + " arg=" + arg;
        try {
            switch (type) {
                case 0x00: // byte
                    return skipEncodedBytes(data, cur, 1);
                case 0x02: case 0x03: case 0x04: case 0x06:
                case 0x10: case 0x11: // short/char/int/long/float/double
                    return skipEncodedBytes(data, cur, arg + 1);
                case 0x15: // method type -> proto idx
                    return checkEncodedIndex(data, cur, arg,
                            dex.protoCount, "method_type proto_idx");
                case 0x16: // method handle（索引查 map 表，见 validateMap）
                    return checkEncodedIndex(data, cur, arg,
                            dex.methodHandleCount, "method_handle_idx");
                case 0x17:
                    return checkEncodedIndex(data, cur, arg,
                            dex.stringCount, "string_idx");
                case 0x18:
                    return checkEncodedIndex(data, cur, arg,
                            dex.typeCount, "type_idx");
                case 0x19: case 0x1b:
                    return checkEncodedIndex(data, cur, arg,
                            dex.fieldCount, "field_idx");
                case 0x1a:
                    return checkEncodedIndex(data, cur, arg,
                            dex.methodCount, "method_idx");
                case 0x1c: { // array
                    int size = readUleb128(data, cur);
                    if (size > 0x100000) return "encoded_array size too large";
                    for (int k = 0; k < size; k++) {
                        String e = validateEncodedValue(data, dex, cur,
                                depth + 1);
                        if (e != null) return e;
                    }
                    return null;
                }
                case 0x1d: // annotation
                    return validateEncodedAnnotation(data, dex, cur, depth);
                case 0x1e: // null
                    return arg == 0 ? null : "VALUE_NULL with nonzero arg";
                case 0x1f: // boolean
                    return arg <= 1 ? null : "VALUE_BOOLEAN arg out of range";
                default:
                    return "unknown encoded_value type 0x"
                            + Integer.toHexString(type);
            }
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
    }

    private static String skipEncodedBytes(byte[] data, int[] cur, int n) {
        if (cur[0] + n > data.length) return "encoded_value bytes out of bounds";
        cur[0] += n;
        return null;
    }

    private static String checkEncodedIndex(byte[] data, int[] cur, int arg,
            int count, String what) {
        int n = arg + 1;
        if (cur[0] + n > data.length) return "encoded_value bytes out of bounds";
        long idx = 0;
        for (int i = 0; i < n; i++)
            idx |= (long) (data[cur[0] + i] & 0xff) << (8 * i);
        cur[0] += n;
        if (idx >= count)
            return "encoded_value " + what + " out of bounds: " + idx
                    + " >= " + count;
        return null;
    }

    /**
     * code_item 全范围：帧大小（registers>=ins、有 code 时 insns
     * 非空；outs 不查上限——它是 invoke 参数字数，同一寄存器可
     * 重复作多个参数，合法 dex 中 outs>registers 常见，如
     * invoke {v1,v0,v0} 时 registers=2/outs=3，查了误杀）/
     * insns/tries/handlers/debug 偏移。
     * try_items 须按 start_addr 升序且不重叠、start<end、起止落在
     * 指令边界上；handler 地址须在 insns 内且落在指令边界上
     * （不能指向 payload/指令中间）。均为 dex 格式硬约束，
     * 合法产物（d8/dx）恒满足，不做签名级推导以免误杀。
     */
    private static String validateCodeItem(byte[] data, Dex dex, int off) {
        if (off + 16 > data.length) return "code_item header out of bounds";
        int registersSize = u16(data, off);
        int insSize = u16(data, off + 2);
        int triesSize = u16(data, off + 6);
        long debugOff = u32(data, off + 8);
        long insnsSize = u32(data, off + 12);
        if (registersSize < insSize)
            return "code_item registers_size " + registersSize
                    + " < ins_size " + insSize;
        if (insnsSize == 0)
            return "code_item insns_size is 0 (method with code has no "
                    + "instructions)";
        long insnsOff = (long) off + 16;
        long insnsEnd = insnsOff + insnsSize * 2;
        if (insnsEnd > data.length)
            return "code_item insns out of bounds: size=" + insnsSize;
        if (debugOff != 0 && debugOff >= data.length)
            return "code_item debug_info_off out of bounds: " + debugOff;
        // 有 try/handler 时才收集指令边界（大方法无 try 时不占内存）
        java.util.Set<Integer> boundaries = triesSize > 0
                ? new java.util.HashSet<Integer>() : null;
        java.util.Set<Integer> payloadStarts = triesSize > 0
                ? new java.util.HashSet<Integer>() : null;
        String insnErr = validateInsns(data, dex, (int) insnsOff, insnsSize,
                boundaries, payloadStarts);
        if (insnErr != null) return insnErr;
        if (triesSize == 0) return null;
        long triesOff = insnsEnd + ((insnsSize % 2 != 0) ? 2 : 0);
        long handlersOff = triesOff + (long) triesSize * 8;
        if (handlersOff > data.length)
            return "code_item try_items out of bounds";
        int[] cur = {(int) handlersOff};
        try {
            int handlerCount = readUleb128(data, cur);
            if (handlerCount > 0x10000)
                return "encoded_catch_handler count too large";
            java.util.Set<Integer> handlerStarts =
                    new java.util.HashSet<Integer>();
            for (int h = 0; h < handlerCount; h++) {
                handlerStarts.add(Integer.valueOf(
                        (int) (cur[0] - handlersOff)));
                int size = readSleb128(data, cur);
                // Math.abs(Integer.MIN_VALUE) 仍为负数会跳过全部 pair 检查
                long pairsL = size < 0 ? -(long) size : size;
                if (pairsL > 0x10000)
                    return "encoded_catch_handler pairs too large";
                int pairs = (int) pairsL;
                for (int k = 0; k < pairs; k++) {
                    int typeIdx = readUleb128(data, cur);
                    if (typeIdx >= dex.typeCount)
                        return "catch handler type_idx out of bounds: "
                                + typeIdx;
                    int addr = readUleb128(data, cur);
                    if (addr >= insnsSize)
                        return "catch handler addr out of bounds: " + addr;
                    if (!boundaries.contains(Integer.valueOf(addr))
                            || payloadStarts.contains(Integer.valueOf(addr)))
                        return "catch handler addr not at an instruction "
                                + "boundary: " + addr;
                }
                if (size <= 0) {
                    int catchAll = readUleb128(data, cur);
                    if (catchAll >= insnsSize)
                        return "catch_all addr out of bounds: " + catchAll;
                    if (!boundaries.contains(Integer.valueOf(catchAll))
                            || payloadStarts.contains(
                                    Integer.valueOf(catchAll)))
                        return "catch_all addr not at an instruction "
                                + "boundary: " + catchAll;
                }
            }
            long prevStart = -1;
            long prevEnd = 0;
            for (int k = 0; k < triesSize; k++) {
                long tryOff = triesOff + (long) k * 8;
                long startAddr = u32(data, (int) tryOff);
                int insnCount = u16(data, (int) tryOff + 4);
                int handlerOff = u16(data, (int) tryOff + 6);
                long endAddr = startAddr + insnCount;
                if (insnCount <= 0 || startAddr >= endAddr)
                    return "try_item empty range at " + k + ": start="
                            + startAddr + " insn_count=" + insnCount;
                if (startAddr >= insnsSize || endAddr > insnsSize)
                    return "try_item range out of bounds at " + k;
                if (!boundaries.contains(
                            Integer.valueOf((int) startAddr))
                        || (endAddr < insnsSize && !boundaries.contains(
                                Integer.valueOf((int) endAddr))))
                    return "try_item range not at instruction boundaries "
                            + "at " + k + ": " + startAddr + ".." + endAddr;
                // 格式要求按 start_addr 升序且互不重叠（嵌套 try
                // 由编译器拆成不重叠片段，dex 内不出现重叠 try_item）
                if (startAddr < prevStart)
                    return "try_items not sorted by start_addr at " + k
                            + ": " + startAddr + " after " + prevStart;
                if (startAddr < prevEnd)
                    return "try_items overlap at " + k + ": start="
                            + startAddr + " < previous end " + prevEnd;
                prevStart = startAddr;
                prevEnd = endAddr;
                if (!handlerStarts.contains(Integer.valueOf(handlerOff)))
                    return "try_item handler_off not a handler start at "
                            + k + ": " + handlerOff;
            }
            return null;
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
    }

    /** 指令流解码 + 指令内引用索引校验（string/type/field/method/proto/
     *  call_site/method_handle）。未知/截断指令报失败，不假绿。
     *  boundaries/payloadStarts 非 null 时收集每条指令/payload 的起始 pc
     *  （供 try/handler 边界校验）。 */
    private static String validateInsns(byte[] d, Dex dex, int insnsOff,
            long insnsSizeL, java.util.Set<Integer> boundaries,
            java.util.Set<Integer> payloadStarts) {
        if (insnsSizeL > Integer.MAX_VALUE) return "insns too large";
        int insnsSize = (int) insnsSizeL;
        int pc = 0;
        while (pc < insnsSize) {
            int unit = u16(d, insnsOff + pc * 2);
            int op = unit & 0xff;
            if (boundaries != null) boundaries.add(Integer.valueOf(pc));
            if (unit == 0x0100 || unit == 0x0200 || unit == 0x0300) {
                if (payloadStarts != null)
                    payloadStarts.add(Integer.valueOf(pc));
                int w = payloadWidth(d, insnsOff, insnsSize, pc, unit);
                if (w <= 0 || pc + w > insnsSize) return "payload out of bounds at pc=" + pc;
                pc += w; continue;
            }
            int w = OPCODE_WIDTH[op];
            if (w <= 0 || pc + w > insnsSize)
                return "insn truncated at pc=" + pc + " op=0x" + Integer.toHexString(op);
            int idx = w >= 2 ? u16(d, insnsOff + (pc + 1) * 2) : -1;
            String kind = null; int limit = -1; long ref = idx;
            if (op == 0x1a) { kind = "string"; limit = dex.stringCount; }
            else if (op == 0x1b) { kind = "string"; limit = dex.stringCount;
                ref = idx | ((long) u16(d, insnsOff + (pc + 2) * 2) << 16); }
            else if (op == 0x1c || op == 0x1f || op == 0x20 || op == 0x22
                    || op == 0x23 || op == 0x24 || op == 0x25) {
                kind = "type"; limit = dex.typeCount; }
            else if (op >= 0x52 && op <= 0x6d) { kind = "field"; limit = dex.fieldCount; }
            else if ((op >= 0x6e && op <= 0x72) || (op >= 0x74 && op <= 0x78)
                    || op == 0xfa || op == 0xfb) { kind = "method"; limit = dex.methodCount; }
            else if (op == 0xfc || op == 0xfd) { kind = "call_site"; limit = dex.callSiteCount; }
            else if (op == 0xfe) { kind = "method_handle"; limit = dex.methodHandleCount; }
            else if (op == 0xff) { kind = "proto"; limit = dex.protoCount; }
            if (kind != null && ref >= limit)
                return "insn " + kind + "_idx out of bounds at pc=" + pc
                        + ": " + ref + " >= " + limit;
            if (op == 0xfa || op == 0xfb) {
                int proto = u16(d, insnsOff + (pc + 3) * 2);
                if (proto >= dex.protoCount)
                    return "insn proto_idx out of bounds at pc=" + pc + ": " + proto;
            }
            pc += w;
        }
        return null;
    }

    private static int readSleb128(byte[] data, int[] cur) {
        long result = 0;
        int shift = 0;
        for (int n = 0; n < 5; n++) {
            if (cur[0] >= data.length)
                throw new IllegalArgumentException("sleb128 out of bounds");
            int b = data[cur[0]++] & 0xff;
            result |= (long) (b & 0x7f) << shift;
            shift += 7;
            if ((b & 0x80) == 0) {
                if (shift < 64 && (b & 0x40) != 0)
                    result |= -(1L << shift);
                if (result > Integer.MAX_VALUE
                        || result < Integer.MIN_VALUE)
                    throw new IllegalArgumentException("sleb128 too large");
                return (int) result;
            }
        }
        throw new IllegalArgumentException("sleb128 too long");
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
    /** 大小写不敏感包含，无整串拷贝（v4.4.27）。kwLower 须已小写。 */
    static boolean containsIgnoreCase(String text, String kwLower) {
        if (text == null || kwLower == null) return false;
        int n = text.length(), m = kwLower.length();
        if (m == 0) return true;
        if (m > n) return false;
        for (int i = 0; i <= n - m; i++)
            if (text.regionMatches(true, i, kwLower, 0, m)) return true;
        return false;
    }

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
            java.util.BitSet definedTypes = new java.util.BitSet();
            for (int i = 0; i < dex.classCount; i++) {
                int ti = (int) u32(data, dex.classDefsOff + i * 32);
                if (ti >= 0) definedTypes.set(ti);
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
                if (containsIgnoreCase(desc, kw)) {
                    boolean defined = definedTypes.get(i);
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
                if (containsIgnoreCase(name, kw) || containsIgnoreCase(owner, kw)) {
                    addHit(r, owner + "->" + name + dex.methodSignature(i), limit);
                }
            }
        }
        if (mode == MODE_ALL || mode == MODE_STRING) {
            for (int i = 0; i < dex.stringCount; i++) {
                String s = dex.string(i);
                if (containsIgnoreCase(s, kw)) addHit(r, s, limit);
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
        if (r.hits.size() < limit) {
            /* v4.4.30:命中串封顶存储，整段 JS 字符串命中不再整串驻留
             * (调用方本就截断显示；total 计数不受影响)。 */
            if (hit.length() > 2000)
                hit = hit.substring(0, 2000)
                        + "\u2026(\u5171" + hit.length() + "\u5b57)";
            r.hits.add(hit);
        }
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
        /**
         * 非致命警告（如该串与注解字符串值共用、替换会连带改注解值）。
         * ok=true 时也可能非空，调用方应明示并考虑降档，不冒充无副作用。
         */
        public List<String> warnings = new ArrayList<String>();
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
        List<String> out = identifierUses(dex, target, new boolean[5]);
        dex.clearStringCache();
        return out;
    }

    private static final int MAX_IDENTIFIER_USES_LISTED = 100;

    /**
     * flags 输出（长度&gt;=5）：[0]=注解元素名 [1]=注解字符串值
     * [2]=source_file [3]=call-site 方法名 [4]=type/method/field/proto
     * 硬标识符引用。调用方据此区分「注解独占引用」与共用引用。
     */
    private static List<String> identifierUses(Dex dex, Set<Integer> target,
                                               boolean[] flags) {
        List<String> out = new ArrayList<String>();
        if (target.isEmpty()) return out;
        byte[] data = dex.data;
        int total = 0;
        for (int i = 0; i < dex.typeCount; i++) {
            if (target.contains((int) u32(data, dex.typeIdsOff + i * 4))) {
                flags[4] = true;
                total++;
                if (out.size() < MAX_IDENTIFIER_USES_LISTED) {
                    out.add("type descriptor " + safeType(dex, i) + " (type_ids[" + i + "])");
                }
            }
        }
        for (int i = 0; i < dex.methodCount; i++) {
            if (target.contains((int) u32(data, dex.methodIdsOff + i * 8 + 4))) {
                flags[4] = true;
                total++;
                if (out.size() < MAX_IDENTIFIER_USES_LISTED) {
                    out.add("method " + safeMethod(dex, i) + " (method_ids[" + i + "])");
                }
            }
        }
        for (int i = 0; i < dex.fieldCount; i++) {
            if (target.contains((int) u32(data, dex.fieldIdsOff + i * 8 + 4))) {
                flags[4] = true;
                total++;
                if (out.size() < MAX_IDENTIFIER_USES_LISTED) {
                    out.add("field " + safeField(dex, i) + " (field_ids[" + i + "])");
                }
            }
        }
        for (int i = 0; i < dex.protoCount; i++) {
            if (target.contains((int) u32(data, dex.protoIdsOff + i * 12))) {
                flags[4] = true;
                total++;
                if (out.size() < MAX_IDENTIFIER_USES_LISTED) {
                    out.add("proto shorty \"" + safeString(dex,
                            (int) u32(data, dex.protoIdsOff + i * 12))
                            + "\" " + safeProto(dex, i) + " (proto_ids[" + i + "])");
                }
            }
        }
        // 注解元素名 / 注解字符串值（如 Signature）/ source_file /
        // call-site 方法名也是标识符引用，漏检会把改名当纯常量替换
        for (String u : extraIdentifierUses(dex, target, flags)) {
            total++;
            if (out.size() < MAX_IDENTIFIER_USES_LISTED) out.add(u);
        }
        if (total > out.size()) {
            out.add("... and " + (total - out.size()) + " more identifier uses (total "
                    + total + ")");
        }
        return out;
    }

    /** extra 引用列表上限：超出只记一条截断说明，防畸形 dex OOM。 */
    private static final int MAX_EXTRA_USES_LISTED = 200;
    /** extra 扫描步数预算（注解元素/值/call-site 值计数）。 */
    private static final int MAX_EXTRA_SCAN_STEPS = 1000000;

    private static void addExtraUse(List<String> out, String msg) {
        if (out.size() < MAX_EXTRA_USES_LISTED) out.add(msg);
        else if (out.size() == MAX_EXTRA_USES_LISTED)
            out.add("... more extra identifier uses (truncated)");
    }

    /**
     * 额外标识符引用扫描。flags: [0]=注解元素名 [1]=注解字符串值
     * （Signature 等）[2]=source_file [3]=call-site 方法名。
     * 逐类/逐 call-site 局部容错：单个畸形结构只跳过它本身，
     * 不整段中止漏掉后续引用；结果列表与扫描步数都有上限，
     * 畸形 dex 不会把内存/时间打爆（validate 另行报畸形）。
     */
    private static List<String> extraIdentifierUses(Dex dex,
            Set<Integer> target, boolean[] flags) {
        List<String> out = new ArrayList<String>();
        byte[] data = dex.data;
        int[] budget = {MAX_EXTRA_SCAN_STEPS};
        for (int i = 0; i < dex.classCount; i++) {
            if (budget[0]-- <= 0) break;
            try {
                int off = dex.classDefsOff + i * 32;
                long src = u32(data, off + 16);
                if (src != 0xffffffffL && target.contains((int) src)) {
                    flags[2] = true;
                    addExtraUse(out, "source_file of " + safeType(dex,
                            (int) u32(data, off)));
                }
                long ann = u32(data, off + 20);
                if (ann != 0)
                    scanAnnDir(dex, target, flags, ann, out, budget);
            } catch (Exception ignored) {
                // 单个 class_def 畸形：跳过它，继续扫其余类
            }
        }
        for (int i = 0; i < dex.callSiteCount; i++) {
            if (budget[0]-- <= 0) break;
            try {
                long off = u32(data, dex.callSiteOff + i * 4);
                if (off <= 0 || off >= data.length) continue;
                int[] cur = {(int) off};
                int size = readUleb128(data, cur);
                for (int k = 0; k < size && k < 1024; k++) {
                    if (budget[0]-- <= 0) break;
                    if (cur[0] >= data.length) break;
                    int header = data[cur[0]] & 0xff;
                    int type = header & 0x1f;
                    int arg = header >>> 5;
                    if (k == 1 && type == 0x17) {
                        long idx = 0;
                        for (int b = 0; b <= arg; b++) {
                            if (cur[0] + 1 + b >= data.length) break;
                            idx |= (long) (data[cur[0] + 1 + b] & 0xff)
                                    << (8 * b);
                        }
                        if (target.contains((int) idx)) {
                            flags[3] = true;
                            addExtraUse(out,
                                    "call-site method name (call_site_ids["
                                    + i + "])");
                        }
                    }
                    skipEncodedValue(dex, cur, 0);
                }
            } catch (Exception ignored) {
                // 单个 call-site 畸形：跳过它，继续扫其余
            }
        }
        return out;
    }

    private static void scanAnnDir(Dex dex, Set<Integer> target,
            boolean[] flags, long off, List<String> out, int[] budget) {
        byte[] data = dex.data;
        if (off + 16 > data.length) return;
        long classAnn = u32(data, (int) off);
        long fields = u32(data, (int) off + 4);
        long methods = u32(data, (int) off + 8);
        long params = u32(data, (int) off + 12);
        if (fields > 0x10000 || methods > 0x10000 || params > 0x10000) return;
        if (classAnn != 0)
            scanAnnSet(dex, target, flags, classAnn, out, budget);
        long cur = off + 16;
        for (long k = 0; k < fields + methods; k++, cur += 8) {
            if (budget[0]-- <= 0) return;
            if (cur + 8 > data.length) return;
            try {
                scanAnnSet(dex, target, flags,
                        u32(data, (int) cur + 4), out, budget);
            } catch (Exception ignored) {}
        }
        for (long k = 0; k < params; k++, cur += 8) {
            if (budget[0]-- <= 0) return;
            if (cur + 8 > data.length) return;
            long refList = u32(data, (int) cur + 4);
            if (refList == 0 || refList + 4 > data.length) continue;
            long n = u32(data, (int) refList);
            if (n > 0x10000 || refList + 4 + n * 4 > data.length) continue;
            for (long j = 0; j < n; j++) {
                if (budget[0]-- <= 0) return;
                long setOff = u32(data, (int) refList + 4 + (int) j * 4);
                if (setOff == 0) continue;
                try {
                    scanAnnSet(dex, target, flags, setOff, out, budget);
                } catch (Exception ignored) {}
            }
        }
    }

    private static void scanAnnSet(Dex dex, Set<Integer> target,
            boolean[] flags, long off, List<String> out, int[] budget) {
        byte[] data = dex.data;
        if (off == 0 || off + 4 > data.length) return;
        long n = u32(data, (int) off);
        if (n > 0x10000 || off + 4 + n * 4 > data.length) return;
        for (long k = 0; k < n; k++) {
            if (budget[0]-- <= 0) return;
            long itemOff = u32(data, (int) off + 4 + (int) k * 4);
            if (itemOff + 1 > data.length) continue;
            int[] cur = {(int) itemOff + 1};
            try {
                scanEncodedAnnotation(dex, target, flags, cur, out, 0,
                        budget);
            } catch (Exception ignored) {}
        }
    }

    private static void scanEncodedAnnotation(Dex dex, Set<Integer> target,
            boolean[] flags, int[] cur, List<String> out, int depth,
            int[] budget) {
        if (depth > 16 || budget[0]-- <= 0) return;
        int typeIdx = readUleb128(dex.data, cur);
        String annType = safeType(dex, typeIdx);
        int size = readUleb128(dex.data, cur);
        if (size > 0x10000) return;
        for (int k = 0; k < size; k++) {
            if (budget[0]-- <= 0) return;
            int nameIdx = readUleb128(dex.data, cur);
            if (target.contains(nameIdx)) {
                flags[0] = true;
                addExtraUse(out, "annotation element name in " + annType);
            }
            scanEncodedValueStrings(dex, target, flags, cur, out,
                    annType, depth + 1, budget);
        }
    }

    private static void scanEncodedValueStrings(Dex dex,
            Set<Integer> target, boolean[] flags, int[] cur,
            List<String> out, String annType, int depth, int[] budget) {
        if (depth > 16 || cur[0] >= dex.data.length
                || budget[0]-- <= 0) return;
        int header = dex.data[cur[0]] & 0xff;
        int type = header & 0x1f;
        int arg = header >>> 5;
        if (type == 0x17) { // string
            long idx = 0;
            for (int b = 0; b <= arg; b++) {
                if (cur[0] + 1 + b >= dex.data.length) break;
                idx |= (long) (dex.data[cur[0] + 1 + b] & 0xff) << (8 * b);
            }
            if (target.contains((int) idx)) {
                flags[1] = true;
                addExtraUse(out, "annotation string value in " + annType
                        + ("Ldalvik/annotation/Signature;".equals(annType)
                            ? " (generic Signature)" : ""));
            }
            cur[0] += 1 + arg + 1;
            return;
        }
        if (type == 0x1c) { // array
            cur[0]++;
            int size = readUleb128(dex.data, cur);
            if (size > 0x100000) return;
            for (int k = 0; k < size; k++) {
                if (budget[0] <= 0) return;
                scanEncodedValueStrings(dex, target, flags, cur, out,
                        annType, depth + 1, budget);
            }
            return;
        }
        if (type == 0x1d) { // nested annotation
            cur[0]++;
            scanEncodedAnnotation(dex, target, flags, cur, out, depth,
                    budget);
            return;
        }
        skipEncodedValue(dex, cur, depth);
    }

    /**
     * 该串是否被 const-string/jumbo 指令引用（与注解共用同一
     * string_id 时区分「注解独占」与「常量共用」）。畸形 code_item
     * 跳过；扫描量有上限，超限按未找到处理（偏保守、仍禁替换）。
     */
    private static boolean hasConstStringRef(Dex dex, Set<Integer> target) {
        byte[] data = dex.data;
        long scannedUnits = 0;
        for (int ci = 0; ci < dex.classCount; ci++) {
            try {
                int classDataOff = (int) u32(data,
                        dex.classDefsOff + ci * 32 + 24);
                if (classDataOff == 0) continue;
                ClassData cd = dex.readClassData(classDataOff);
                for (int mi = 0; mi < cd.codeOffs.size(); mi++) {
                    int codeOff = cd.codeOffs.get(mi);
                    if (codeOff <= 0 || codeOff + 16 > data.length)
                        continue;
                    long insnsSize = u32(data, codeOff + 12);
                    long insnsOff = (long) codeOff + 16;
                    if (insnsOff + insnsSize * 2 > data.length) continue;
                    scannedUnits += insnsSize;
                    if (scannedUnits > 20000000L) return false;
                    if (codeRefsString(data, (int) insnsOff,
                            (int) insnsSize, target)) return true;
                }
            } catch (Exception ignored) {
                // 单个类畸形：跳过，继续扫其余类
            }
        }
        return false;
    }

    private static void skipEncodedValue(Dex dex, int[] cur, int depth) {
        if (depth > 16 || cur[0] >= dex.data.length)
            throw new IllegalArgumentException("encoded_value out of bounds");
        int header = dex.data[cur[0]++] & 0xff;
        int type = header & 0x1f;
        int arg = header >>> 5;
        switch (type) {
            case 0x1c: {
                int size = readUleb128(dex.data, cur);
                for (int k = 0; k < size; k++)
                    skipEncodedValue(dex, cur, depth + 1);
                break;
            }
            case 0x1d: {
                readUleb128(dex.data, cur);
                int size = readUleb128(dex.data, cur);
                for (int k = 0; k < size; k++) {
                    readUleb128(dex.data, cur);
                    skipEncodedValue(dex, cur, depth + 1);
                }
                break;
            }
            case 0x1e: case 0x1f:
                break;
            case 0x00:
                cur[0] += 1;
                break;
            default:
                cur[0] += arg + 1;
                break;
        }
        if (cur[0] > dex.data.length)
            throw new IllegalArgumentException("encoded_value out of bounds");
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
                                                      String oldString, String newString,
                                                      boolean[] flags,
                                                      List<String> warnings) {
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
        if (flags[0]) {
            String err = simpleNameReplacementError(oldString, newString, false);
            if (err != null)
                throw new IllegalArgumentException(
                        "非法标识符：新串作为注解元素名不合法：" + err);
        }
        if (flags[3]) {
            String err = simpleNameReplacementError(oldString, newString, true);
            if (err != null)
                throw new IllegalArgumentException(
                        "非法标识符：新串作为 call-site 方法名不合法：" + err);
        }
        if ((flags[1] || flags[2]) && !newString.equals(oldString)) {
            // 注解字符串值/source_file 独占引用才禁：改它只会与
            // 类型/源码信息脱节。共用时（同时被 const-string 或硬
            // 标识符引用）等长替换必然连带改注解值，允许但明示警告，
            // 不再一律拒绝把常见 const-string 替换堵死。
            boolean shared = flags[0] || flags[3] || flags[4]
                    || hasConstStringRef(dex, target);
            if (!shared) {
                throw new IllegalArgumentException("非法标识符：该串仅被注解字符串值"
                        + "（如 Signature 泛型签名）或 source_file 独占引用，"
                        + "等长替换会与类型/源码信息脱节，已拒绝（旧: \""
                        + abbrev(oldString) + "\"）");
            }
            if (warnings != null)
                warnings.add("该串同时被注解字符串值（如 Signature）或 "
                        + "source_file 引用，替换会连带改变注解值/源码文件名，"
                        + "请确认这正是预期（注解语义未验证）");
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
        boolean[] flags = new boolean[5];
        check.identifierUses = identifierUses(dex, targetSet, flags);
        // 仅注解字符串值/source_file 引用、且同时被 const-string
        // 共用：这是改常量、注解值连带变化，放行并警告（见
        // validateIdentifierReplacement），不要求 force。
        boolean annValueSharedConst = (flags[1] || flags[2])
                && !flags[0] && !flags[3] && !flags[4]
                && hasConstStringRef(dex, targetSet);
        if (!check.identifierUses.isEmpty() && !force
                && !annValueSharedConst) {
            throw new IllegalStateException("警告：该字符串是标识符，引用处："
                    + joinComma(check.identifierUses)
                    + "，替换会连带改类名/方法名/字段名，已拒绝；确要改请用 force"
                    + "（force 仍校验新名合法性；注解独占引用 force 也不放行）");
        }
        if (!check.identifierUses.isEmpty()) {
            validateIdentifierReplacement(dex, targetSet, oldString,
                    newString, flags, check.warnings);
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

    /** MUTF-8 解码（到 0x00 终止符为止）；四字节标准 UTF-8 非法（须代理对）。畸形抛 IllegalArgumentException。 */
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
                // MUTF-8 无四字节形式：补充平面字符须写成代理对各三字节，
                // 四字节标准 UTF-8 是非法 dex 字符串，ART 拒绝
                throw new IllegalArgumentException(
                        "four-byte utf8 not allowed in mutf8 at " + i);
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
        int callSiteCount, callSiteOff, methodHandleCount, methodHandleOff;
        /**
         * 字符串缓存：Map 而非按 stringCount 预分配的数组（畸形 count 不会先
         * 吃掉几十 MB 引用数组），且条数有上限，超限整表清空后重填，
         * 大 dex 全量扫描时常驻字符串至多 MAX_CACHED_STRINGS 条。
         */
        final Map<Integer, String> stringCache = new HashMap<Integer, String>();
        static final int MAX_CACHED_STRINGS = 4096;
        /* v4.4.30:条数上限不够——大 dex 字符串池含整段 JS/JSON 时
         * 4096 条可占上百 MB(dex_search OOM 实证)。按字符总量封顶，
         * 超长单串不进缓存。 */
        static final int MAX_CACHED_CHARS = 2 * 1024 * 1024;
        static final int MAX_CACHED_STRING_CHARS = 65536;
        int cachedChars = 0;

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
            // map_list 里取 call_site_ids(0x0007)/method_handles(0x0008)，
            // 供标识符漏检与 encoded method_handle 索引校验
            if (dex.mapOff != 0 && dex.mapOff + 4 <= data.length) {
                long mapSize = u32(data, (int) dex.mapOff);
                for (long i = 0; i < mapSize && i < 0x10000; i++) {
                    long at = dex.mapOff + 4 + i * 12;
                    if (at + 12 > data.length) break;
                    int type = u16(data, (int) at);
                    long size = u32(data, (int) at + 4);
                    long off = u32(data, (int) at + 8);
                    if (type == 0x0007 && size <= 0x100000
                            && off + size * 4 <= data.length) {
                        dex.callSiteCount = (int) size;
                        dex.callSiteOff = (int) off;
                    } else if (type == 0x0008 && size <= 0x100000
                            && off + size * 8 <= data.length) {
                        dex.methodHandleCount = (int) size;
                        dex.methodHandleOff = (int) off;
                    }
                }
            }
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
            if (s.length() <= MAX_CACHED_STRING_CHARS) {
                if (stringCache.size() >= MAX_CACHED_STRINGS
                        || cachedChars + s.length() > MAX_CACHED_CHARS)
                    clearStringCache();
                stringCache.put(idx, s);
                cachedChars += s.length();
            }
            return s;
        }

        void clearStringCache() {
            stringCache.clear();
            cachedChars = 0;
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

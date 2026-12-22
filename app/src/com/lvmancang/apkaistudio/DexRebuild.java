package com.lvmancang.apkaistudio;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * dex data 区重建：smali 方法加长真修复（v4.4.1 第2阶段）。
 *
 * <p>旧路径把新 code_item 追加到 map_list 之后，ART DexFileVerifier 按
 * map_list 各类型计数平铺校验 data 区，尾部追加会被拒载（v4.3.1 门控）。
 * 本类改为整文件重排：按 map_list 解析全部 section 与条目，目标
 * code_item 在原位置扩容，其后条目整体后移；全部绝对偏移
 * （header、string_id、proto parameters、class_def 四偏移、code
 * debug_info、annotation_set/ref_list、annotations_directory、
 * call_site、class_data code_off uleb、map_list）按旧条目起始偏移到
 * 新起始偏移的映射修正。class_data 因 code_off uleb 长度变化而变长时
 * 迭代布局到不动点（uleb 级联）。条目数不变、map 计数不变。</p>
 *
 * <p>硬边界（超出明确拒绝，不假成功）：无 map_list 不走本类（调用方走
 * 旧重定位）；link_data 非空、hiddenapi_class_data(0xf000) 或未知
 * section 类型存在时拒绝；section 不平铺（条目解析后与下一 section
 * 之间有无法解释的间隙 &gt; 7 字节对齐填充）时拒绝；任一偏移字段
 * 不指向已知条目起始位置时拒绝。目标 code_item 可含 try/catch handler 表（调用方构造完整字节）。</p>
 */
final class DexRebuild {

    private DexRebuild() {}

    static class Section {
        int type;
        int count;
        int oldOff;
        int newOff;
        List<Item> items = new ArrayList<Item>();
    }

    static class Item {
        int oldOff;
        int oldSize;
        int newSize;
        int newOff;
    }

    /**
     * 重建 dex 并把 targetCodeOff 处的 code_item 换成新指令（更长）。
     * 返回新 dex 字节（校验和已更新）；失败抛 IllegalArgumentException。
     */
    static byte[] rebuildLonger(byte[] dex, int targetCodeOff, int registers,
                                int insWords, int outsSize, int[] units) {
        byte[] item = new byte[16 + units.length * 2];
        put16(item, 0, registers);
        put16(item, 2, insWords);
        put16(item, 4, outsSize);
        put16(item, 6, 0);
        put32(item, 8, 0);
        put32(item, 12, units.length);
        for (int i = 0; i < units.length; i++) put16(item, 16 + i * 2, units[i]);
        return rebuildWithCodeItem(dex, targetCodeOff, item);
    }

    /** 重建并把 targetCodeOff 处 code_item 换成完整新字节（含 tries/handlers）。 */
    static byte[] rebuildWithCodeItem(byte[] dex, int targetCodeOff,
                                      byte[] newCodeItem) {
        long mapOffL = DexTools.u32(dex, 52);
        if (mapOffL == 0) throw new IllegalArgumentException("no map_list");
        if (DexTools.u32(dex, 44) != 0 || DexTools.u32(dex, 48) != 0) {
            throw new IllegalArgumentException(
                    "dex has link_data; data rebuild not supported");
        }
        int mapOff = (int) mapOffL;
        long mapSize = DexTools.u32(dex, mapOff);
        if (mapSize > 0x10000) throw new IllegalArgumentException("map_list too large");
        List<Section> sections = new ArrayList<Section>();
        for (long i = 0; i < mapSize; i++) {
            int at = mapOff + 4 + (int) i * 12;
            Section s = new Section();
            s.type = DexTools.u16(dex, at);
            s.count = (int) DexTools.u32(dex, at + 4);
            s.oldOff = (int) DexTools.u32(dex, at + 8);
            if (s.count < 0 || s.oldOff < 0 || s.oldOff > dex.length) {
                throw new IllegalArgumentException("bad map entry type 0x"
                        + Integer.toHexString(s.type));
            }
            sections.add(s);
        }
        Collections.sort(sections, new Comparator<Section>() {
            public int compare(Section a, Section b) {
                return a.oldOff - b.oldOff;
            }
        });
        // 解析条目并校验平铺
        for (int si = 0; si < sections.size(); si++) {
            Section s = sections.get(si);
            int p = s.oldOff;
            for (int i = 0; i < s.count; i++) {
                Item it = new Item();
                it.oldOff = p;
                it.oldSize = itemSize(dex, s.type, p);
                it.newSize = it.oldSize;
                s.items.add(it);
                p += it.oldSize;
                int al = itemAlign(s.type);
                p = (p + al - 1) & ~(al - 1);
            }
            int end = s.items.isEmpty() ? s.oldOff
                    : s.items.get(s.items.size() - 1).oldOff
                            + s.items.get(s.items.size() - 1).oldSize;
            int next = si + 1 < sections.size()
                    ? sections.get(si + 1).oldOff : dex.length;
            if (end > next || next - end > 7) {
                throw new IllegalArgumentException("dex section 0x"
                        + Integer.toHexString(s.type) + " does not tile: items end "
                        + end + ", next section at " + next);
            }
        }
        // 目标 code_item 扩容
        Item target = null;
        for (Section s : sections) {
            if (s.type != 0x2001) continue;
            for (Item it : s.items) {
                if (it.oldOff == targetCodeOff) target = it;
            }
        }
        if (target == null) {
            throw new IllegalArgumentException(
                    "target code_item not in map code section: " + targetCodeOff);
        }
        target.newSize = newCodeItem.length;

        // 布局迭代：class_data 尺寸依赖新 code_off 的 uleb 长度
        Map<Integer, Integer> old2new = new HashMap<Integer, Integer>();
        int total = 0;
        for (int iter = 0; iter < 16; iter++) {
            old2new.clear();
            int pos = 0;
            for (int si = 0; si < sections.size(); si++) {
                Section s = sections.get(si);
                int prevEnd = si == 0 ? 0 : sectionOldEnd(sections.get(si - 1));
                int gap = s.oldOff - prevEnd;
                int start = pos + gap;
                int al = sectionAlign(s.type);
                start = (start + al - 1) & ~(al - 1);
                s.newOff = start;
                int p = start;
                for (Item it : s.items) {
                    int ia = itemAlign(s.type);
                    p = (p + ia - 1) & ~(ia - 1);
                    it.newOff = p;
                    old2new.put(it.oldOff, p);
                    p += it.newSize;
                }
                pos = s.items.isEmpty() ? start
                        : s.items.get(s.items.size() - 1).newOff
                                + s.items.get(s.items.size() - 1).newSize;
            }
            total = pos;
            boolean changed = false;
            for (Section s : sections) {
                if (s.type != 0x2000) continue;
                for (Item it : s.items) {
                    int len = classDataRebuiltLength(dex, it.oldOff, old2new);
                    if (len != it.newSize) {
                        it.newSize = len;
                        changed = true;
                    }
                }
            }
            if (!changed) break;
            if (iter == 15) {
                throw new IllegalArgumentException(
                        "class_data uleb cascade did not converge");
            }
        }

        byte[] out = new byte[total];
        for (Section s : sections) {
            for (Item it : s.items) {
                if (s.type == 0x2000) {
                    byte[] buf = rebuildClassData(dex, it.oldOff, old2new);
                    if (buf.length != it.newSize) {
                        throw new IllegalArgumentException(
                                "class_data rebuild length mismatch");
                    }
                    System.arraycopy(buf, 0, out, it.newOff, buf.length);
                } else if (it == target) {
                    System.arraycopy(newCodeItem, 0, out, it.newOff,
                            newCodeItem.length);
                } else {
                    System.arraycopy(dex, it.oldOff, out, it.newOff, it.oldSize);
                }
            }
        }
        // 内部偏移修正
        for (Section s : sections) {
            for (Item it : s.items) {
                int oo = it.oldOff;
                int no = it.newOff;
                switch (s.type) {
                    case 0x0001: // string_id
                        put32(out, no, fix(old2new, DexTools.u32(dex, oo)));
                        break;
                    case 0x0003: // proto_id parameters_off
                        put32(out, no + 8, fix(old2new, DexTools.u32(dex, oo + 8)));
                        break;
                    case 0x0006: // class_def
                        put32(out, no + 12, fix(old2new, DexTools.u32(dex, oo + 12)));
                        put32(out, no + 20, fix(old2new, DexTools.u32(dex, oo + 20)));
                        put32(out, no + 24, fix(old2new, DexTools.u32(dex, oo + 24)));
                        put32(out, no + 28, fix(old2new, DexTools.u32(dex, oo + 28)));
                        break;
                    case 0x0007: // call_site_id
                        put32(out, no, fix(old2new, DexTools.u32(dex, oo)));
                        break;
                    case 0x2001: // code debug_info_off（目标已清零）
                        if (it != target) {
                            put32(out, no + 8, fix(old2new, DexTools.u32(dex, oo + 8)));
                        }
                        break;
                    case 0x1002: // annotation_set_ref_list
                    case 0x1003: { // annotation_set_item
                        long cnt = DexTools.u32(dex, oo);
                        for (long i = 0; i < cnt; i++) {
                            int at = 4 + (int) i * 4;
                            put32(out, no + at, fix(old2new, DexTools.u32(dex, oo + at)));
                        }
                        break;
                    }
                    case 0x2006: { // annotations_directory
                        put32(out, no, fix(old2new, DexTools.u32(dex, oo)));
                        long entries = DexTools.u32(dex, oo + 4)
                                + DexTools.u32(dex, oo + 8)
                                + DexTools.u32(dex, oo + 12);
                        for (long i = 0; i < entries; i++) {
                            int at = 16 + (int) i * 8 + 4;
                            put32(out, no + at, fix(old2new, DexTools.u32(dex, oo + at)));
                        }
                        break;
                    }
                    case 0x1000: { // map_list：按原顺序写新 section 偏移
                        for (long i = 0; i < mapSize; i++) {
                            int at = mapOff + 4 + (int) i * 12;
                            int type = DexTools.u16(dex, at);
                            Section sec = null;
                            for (Section x : sections) if (x.type == type) sec = x;
                            if (sec == null) {
                                throw new IllegalArgumentException(
                                        "map type vanished 0x" + Integer.toHexString(type));
                            }
                            int dst = no + 4 + (int) i * 12;
                            put16(out, dst, type);
                            put16(out, dst + 2, 0);
                            put32(out, dst + 4, sec.count);
                            put32(out, dst + 8, sec.newOff);
                        }
                        break;
                    }
                    default:
                        break;
                }
            }
        }
        // header
        put32(out, 32, total);
        Map<Integer, Section> byType = new HashMap<Integer, Section>();
        for (Section s : sections) byType.put(s.type, s);
        if (byType.containsKey(0x1000)) put32(out, 52, byType.get(0x1000).newOff);
        int[][] hdr = {{1, 60}, {2, 68}, {3, 76}, {4, 84}, {5, 92}, {6, 100}};
        for (int[] h : hdr) {
            if (byType.containsKey(h[0])) put32(out, h[1], byType.get(h[0]).newOff);
        }
        int dataOff = Integer.MAX_VALUE;
        for (Section s : sections) {
            if (s.type >= 0x1000) dataOff = Math.min(dataOff, s.newOff);
        }
        if (dataOff == Integer.MAX_VALUE) {
            throw new IllegalArgumentException("no data section in map_list");
        }
        put32(out, 104, total - dataOff);
        put32(out, 108, dataOff);
        DexTools.fixChecksums(out);
        return out;
    }

    private static int sectionOldEnd(Section s) {
        if (s.items.isEmpty()) return s.oldOff;
        Item last = s.items.get(s.items.size() - 1);
        return last.oldOff + last.oldSize;
    }

    private static int fix(Map<Integer, Integer> old2new, long v) {
        if (v == 0) return 0;
        Integer n = old2new.get((int) v);
        if (n == null) {
            throw new IllegalArgumentException(
                    "offset " + v + " does not point at a known dex item");
        }
        return n;
    }

    private static int sectionAlign(int type) {
        switch (type) {
            case 0x2000: case 0x2002: case 0x2003:
            case 0x2004: case 0x2005:
                return 1;
            default:
                return 4;
        }
    }

    private static int itemAlign(int type) {
        switch (type) {
            case 0x1001: case 0x1002: case 0x1003:
            case 0x2001: case 0x2006:
                return 4;
            default:
                return 1;
        }
    }

    private static int itemSize(byte[] dex, int type, int o) {
        switch (type) {
            case 0x0000: return 112;
            case 0x0001: case 0x0002: case 0x0007: return 4;
            case 0x0003: return 12;
            case 0x0004: case 0x0005: case 0x0008: return 8;
            case 0x0006: return 32;
            case 0x1000: return 4 + 12 * (int) DexTools.u32(dex, o);
            case 0x1001: return 4 + 2 * (int) DexTools.u32(dex, o);
            case 0x1002: case 0x1003: return 4 + 4 * (int) DexTools.u32(dex, o);
            case 0x2000: {
                int[] cur = {o};
                int[] counts = new int[4];
                for (int i = 0; i < 4; i++) counts[i] = DexTools.readUleb128(dex, cur);
                for (int i = 0; i < counts[0] + counts[1]; i++) {
                    DexTools.readUleb128(dex, cur);
                    DexTools.readUleb128(dex, cur);
                }
                for (int i = 0; i < counts[2] + counts[3]; i++) {
                    DexTools.readUleb128(dex, cur);
                    DexTools.readUleb128(dex, cur);
                    DexTools.readUleb128(dex, cur);
                }
                return cur[0] - o;
            }
            case 0x2001: {
                int tries = DexTools.u16(dex, o + 6);
                long insns = DexTools.u32(dex, o + 12);
                long p = o + 16 + 2 * insns;
                if (tries > 0) {
                    if ((insns & 1) != 0) p += 2;
                    p += 8L * tries;
                    int[] cur = {(int) p};
                    int handlers = DexTools.readUleb128(dex, cur);
                    for (int i = 0; i < handlers; i++) {
                        int sz = readSleb128(dex, cur);
                        if (sz == Integer.MIN_VALUE)
                            throw new IllegalArgumentException(
                                    "catch handler size is "
                                    + "Integer.MIN_VALUE");
                        for (int j = 0; j < Math.abs(sz); j++) {
                            DexTools.readUleb128(dex, cur);
                            DexTools.readUleb128(dex, cur);
                        }
                        if (sz <= 0) DexTools.readUleb128(dex, cur);
                    }
                    p = cur[0];
                }
                return (int) (p - o);
            }
            case 0x2002: {
                int[] cur = {o};
                DexTools.readUleb128(dex, cur);
                int p = cur[0];
                while (p < dex.length && dex[p] != 0) p++;
                if (p >= dex.length) {
                    throw new IllegalArgumentException("unterminated string_data at " + o);
                }
                return p + 1 - o;
            }
            case 0x2003: {
                int[] cur = {o};
                DexTools.readUleb128(dex, cur);
                int params = DexTools.readUleb128(dex, cur);
                for (int i = 0; i < params; i++) DexTools.readUleb128(dex, cur);
                while (true) {
                    if (cur[0] >= dex.length) {
                        throw new IllegalArgumentException("unterminated debug_info at " + o);
                    }
                    int op = dex[cur[0]++] & 0xff;
                    if (op == 0) break;
                    else if (op == 1) DexTools.readUleb128(dex, cur);
                    else if (op == 2) readSleb128(dex, cur);
                    else if (op == 3) {
                        DexTools.readUleb128(dex, cur);
                        DexTools.readUleb128(dex, cur);
                        DexTools.readUleb128(dex, cur);
                    } else if (op == 4) {
                        DexTools.readUleb128(dex, cur);
                        DexTools.readUleb128(dex, cur);
                        DexTools.readUleb128(dex, cur);
                        DexTools.readUleb128(dex, cur);
                    } else if (op == 5 || op == 6 || op == 9) {
                        DexTools.readUleb128(dex, cur);
                    }
                }
                return cur[0] - o;
            }
            case 0x2004: { // annotation_item: visibility + encoded_annotation
                int[] cur = {o + 1};
                skipEncodedAnnotation(dex, cur);
                return cur[0] - o;
            }
            case 0x2005: { // encoded_array_item: size + values
                int[] cur = {o};
                int n = DexTools.readUleb128(dex, cur);
                for (int i = 0; i < n; i++) skipEncodedValue(dex, cur);
                return cur[0] - o;
            }
            case 0x2006: {
                long entries = DexTools.u32(dex, o + 4)
                        + DexTools.u32(dex, o + 8) + DexTools.u32(dex, o + 12);
                return 16 + 8 * (int) entries;
            }
            default:
                throw new IllegalArgumentException(
                        "dex section type 0x" + Integer.toHexString(type)
                                + " not supported by data rebuild");
        }
    }

    private static void skipEncodedAnnotation(byte[] dex, int[] cur) {
        DexTools.readUleb128(dex, cur); // type_idx
        int n = DexTools.readUleb128(dex, cur);
        for (int i = 0; i < n; i++) {
            DexTools.readUleb128(dex, cur); // name_idx
            skipEncodedValue(dex, cur);
        }
    }

    private static void skipEncodedValue(byte[] dex, int[] cur) {
        if (cur[0] >= dex.length) {
            throw new IllegalArgumentException("encoded_value out of bounds");
        }
        int header = dex[cur[0]++] & 0xff;
        int type = header & 0x1f;
        int arg = header >> 5;
        if (type == 0x1c) {
            int n = DexTools.readUleb128(dex, cur);
            for (int i = 0; i < n; i++) skipEncodedValue(dex, cur);
        } else if (type == 0x1d) {
            skipEncodedAnnotation(dex, cur);
        } else if (type == 0x1e || type == 0x1f) {
            // null / boolean: value in header
        } else {
            cur[0] += arg + 1;
            if (cur[0] > dex.length) {
                throw new IllegalArgumentException("encoded_value overruns dex");
            }
        }
    }

    private static int readSleb128(byte[] dex, int[] cur) {
        long result = 0;
        int shift = 0;
        for (int n = 0; n < 5; n++) {
            if (cur[0] >= dex.length) {
                throw new IllegalArgumentException("sleb128 out of bounds");
            }
            int b = dex[cur[0]++] & 0xff;
            result |= (long) (b & 0x7f) << shift;
            shift += 7;
            if ((b & 0x80) == 0) {
                if ((b & 0x40) != 0) result -= 1L << shift;
                return (int) result;
            }
        }
        throw new IllegalArgumentException("sleb128 too long");
    }

    // ---- class_data 重建（code_off 修正 + uleb 级联） ----

    private static class ClassDataParts {
        int[] counts = new int[4];
        List<int[]> fields = new ArrayList<int[]>();
        List<int[]> methods = new ArrayList<int[]>(); // diff, flags, codeOff
    }

    private static ClassDataParts parseClassData(byte[] dex, int o) {
        ClassDataParts cd = new ClassDataParts();
        int[] cur = {o};
        for (int i = 0; i < 4; i++) cd.counts[i] = DexTools.readUleb128(dex, cur);
        for (int i = 0; i < cd.counts[0] + cd.counts[1]; i++) {
            int a = DexTools.readUleb128(dex, cur);
            int b = DexTools.readUleb128(dex, cur);
            cd.fields.add(new int[]{a, b});
        }
        for (int i = 0; i < cd.counts[2] + cd.counts[3]; i++) {
            int a = DexTools.readUleb128(dex, cur);
            int b = DexTools.readUleb128(dex, cur);
            int c = DexTools.readUleb128(dex, cur);
            cd.methods.add(new int[]{a, b, c});
        }
        return cd;
    }

    private static int ulebLen(int v) {
        int n = 1;
        while ((v >>>= 7) != 0) n++;
        return n;
    }

    private static int classDataRebuiltLength(byte[] dex, int o,
                                              Map<Integer, Integer> old2new) {
        ClassDataParts cd = parseClassData(dex, o);
        int len = 0;
        for (int c : cd.counts) len += ulebLen(c);
        for (int[] f : cd.fields) len += ulebLen(f[0]) + ulebLen(f[1]);
        for (int[] m : cd.methods) {
            len += ulebLen(m[0]) + ulebLen(m[1])
                    + ulebLen(m[2] == 0 ? 0 : fix(old2new, m[2]));
        }
        return len;
    }

    private static byte[] rebuildClassData(byte[] dex, int o,
                                           Map<Integer, Integer> old2new) {
        ClassDataParts cd = parseClassData(dex, o);
        List<Byte> buf = new ArrayList<Byte>();
        for (int c : cd.counts) writeUleb(buf, c);
        for (int[] f : cd.fields) {
            writeUleb(buf, f[0]);
            writeUleb(buf, f[1]);
        }
        for (int[] m : cd.methods) {
            writeUleb(buf, m[0]);
            writeUleb(buf, m[1]);
            writeUleb(buf, m[2] == 0 ? 0 : fix(old2new, m[2]));
        }
        byte[] out = new byte[buf.size()];
        for (int i = 0; i < buf.size(); i++) out[i] = buf.get(i);
        return out;
    }

    private static void writeUleb(List<Byte> buf, int v) {
        int x = v;
        do {
            int b = x & 0x7f;
            x >>>= 7;
            buf.add((byte) (x != 0 ? b | 0x80 : b));
        } while (x != 0);
    }

    private static void put16(byte[] d, int off, int v) {
        d[off] = (byte) v;
        d[off + 1] = (byte) (v >> 8);
    }

    private static void put32(byte[] d, int off, int v) {
        d[off] = (byte) v;
        d[off + 1] = (byte) (v >> 8);
        d[off + 2] = (byte) (v >> 16);
        d[off + 3] = (byte) (v >> 24);
    }
}

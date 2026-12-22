package com.lvmancang.apkaistudio;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * DEX 索引 / xref / 方法详情与 smali 风格反汇编子集。纯 Java、无 Android 依赖，Java 8 语法。
 *
 * <p>与 {@link DexTools} 的关系：DexTools 的内部 Dex 模型是 private 的，无法直接复用其
 * id 表解析；本类复用其包级/公开工具（{@code DexTools.info} 做 header/section 校验与计数、
 * {@code u16/u32/readUleb128/decodeMutf8} 做基础读写），id 表 / class_data / code_item
 * 在本类内独立解析。只读，不修改传入的 dex 字节。</p>
 *
 * <p>索引口径（定义与引用分开，跨 dex 按完整签名聚合）：</p>
 * <ul>
 *   <li>类：defined = 出现在任一 dex 的 class_defs；referenced-only = 出现在 type_ids
 *       的 {@code L...;} 描述符但未在任一 dex 定义（基本类型/数组类型不计入类）。</li>
 *   <li>方法/字段：defined = 出现在其所属类的 class_data 中；referenced-only =
 *       只出现在 method_ids/field_ids（如调用的外部方法）。同一签名在 dex A 被引用、
 *       在 dex B 定义时，聚合为 defined，详情指向定义所在的 dex。</li>
 *   <li>字符串：池中字符串（string_ids 去重）与被 const-string 指令引用的字符串分开统计；
 *       字符串没有"定义"概念。</li>
 * </ul>
 *
 * <p>xref 覆盖范围见 {@link #COVERAGE_NOTE}；反汇编覆盖范围见 {@link #DISASM_COVERAGE}。
 * 未覆盖的指令/引用一律如实标注，不编造语义。</p>
 *
 * <p>畸形处理：dex header/section 畸形在构造时抛 IllegalArgumentException（带 dex 序号）；
 * 单个 id 条目、class_data 或 code_item 畸形则跳过并计数（见 Stats 的 skipped/malformed
 * 字段），不让一个坏条目拖垮整个索引。传入的 byte[] 被引用而非拷贝，调用方在索引存活期间
 * 不要修改它。</p>
 */
public class DexIndex {

    /** xref 指令扫描覆盖范围（桥接层应原样透传给用户/Agent，避免误以为全覆盖）。 */
    public static final String COVERAGE_NOTE =
            "xref 基于 id 表（string/type/proto/field/method/class_defs）+ 已定义方法的 "
            + "code_item 指令扫描。扫描的引用指令：const-string/const-string/jumbo(字符串)、"
            + "const-class/check-cast/instance-of/new-instance/new-array/filled-new-array(/range)"
            + "(类型；数组类型同时记到元素类)、iget/iput 全族与 sget/sput 全族(字段)、"
            + "invoke-virtual/super/direct/static/interface 及 /range、invoke-polymorphic(/range)"
            + "(方法)。类 xref 另含被调用方法/被访问字段的所属类（via 标注原引用）。"
            + "未扫描：注解、静态字段初始值(encoded_array)、debug_info、"
            + "invoke-custom 的 call_site 目标与 const-method-handle/const-method-type 的目标"
            + "（只计数不解析）、反射等运行时字符串引用。结构引用（继承/实现/字段类型/方法签名）"
            + "单独列在 structuralRefs，不混入代码引用。";

    /** 反汇编覆盖范围。 */
    public static final String DISASM_COVERAGE =
            "smali 风格反汇编覆盖 Dalvik 已定义 opcode 的常见子集：nop/move 全族/const 全族/"
            + "return 全族/const-string/const-class/monitor/check-cast/instance-of/array-length/"
            + "new-instance/new-array/filled-new-array/fill-array-data/throw/goto 全族/"
            + "packed-switch/sparse-switch/cmp 全族/if 全族/aget/aput 全族/iget/iput 全族/"
            + "sget/sput 全族/invoke 全族(含 /range 与 polymorphic)/一元与二元运算全族"
            + "(含 /2addr、/lit16、/lit8)/const-method-handle/const-method-type(索引未解析)。"
            + "switch/fill-array-data 的 payload 只输出伪指令头，不展开数据；分支目标输出相对偏移，"
            + "不生成标签。未定义/保留 opcode 输出原始单元并标注未覆盖，不猜测语义。";

    public static final int DEFAULT_LIMIT = 200;
    public static final int DEFAULT_XREF_LIMIT = 500;

    // ------------------------------------------------------------------ 数据模型

    public static class Stats {
        public int dexCount;
        public long totalBytes;
        public int stringIds;              // 各 dex string_ids 条目之和
        public int distinctStrings;        // 跨 dex 去重后的字符串数
        public int codeReferencedStrings;  // 被 const-string 引用的不同字符串数
        public int typeIds;
        public int distinctTypes;          // 跨 dex 去重的 type 描述符数（含基本/数组）
        public int definedClasses;
        public int referencedOnlyClasses;
        public int duplicateClassDefs;     // 同一类在多 dex 重复定义次数（超出首次的部分）
        public int protoIds;
        public int fieldIds;
        public int distinctFields;
        public int definedFields;
        public int referencedOnlyFields;
        public int methodIds;
        public int distinctMethods;
        public int definedMethods;
        public int referencedOnlyMethods;
        public int methodsWithCode;        // 已定义且 code_off != 0 的方法数（按签名去重）
        public int scannedMethods;         // 实际扫描 code_item 的方法数（按定义出现计）
        public long scannedInstructions;
        public long codeRefs;              // 扫描命中的引用指令总数（不含类 via 派生）
        public int invokeCustomRefs;       // invoke-custom(/range)：只计数，目标未解析
        public int methodHandleTypeRefs;   // const-method-handle/type：只计数，目标未解析
        public int skippedMalformedIds;    // 索引越界被跳过的 id/class_def 条目
        public int skippedMalformedClassData;
        public int skippedMalformedMethods; // code_item 畸形中途放弃扫描的方法
        public int malformedCodeRefs;      // 指令引用索引越界、无法归属目标的引用
    }

    public static class ClassEntry {
        public String descriptor;
        public boolean defined;
        public int dexIndex = -1;          // 定义所在 dex（未定义为 -1）
        public int classDefIndex = -1;
        public int accessFlags = -1;       // 未定义为 -1
        public String accessFlagsText = "";
        public String superclass;          // 描述符；无/未定义为 null
        public List<String> interfaces = new ArrayList<String>();
        public String sourceFile;
        /** 已定义字段，形如 "Lcom/foo/Bar;->TAG:Ljava/lang/String;"。 */
        public List<String> definedFields = new ArrayList<String>();
        /** 已定义方法，形如 "Lcom/foo/Bar;->onCreate(Landroid/os/Bundle;)V"。 */
        public List<String> definedMethods = new ArrayList<String>();
        public int occurrences;            // class_defs 中出现次数
    }

    public static class MethodEntry {
        public String owner;
        public String name;
        public String signature;           // "(参数)返回"
        public String full;                // owner + "->" + name + signature
        public boolean defined;
        public int dexIndex = -1;          // 定义所在 dex；未定义时为首次引用所在 dex
        public int methodIndex = -1;       // dexIndex 对应 dex 内的 method_idx
        public int accessFlags = -1;       // 未定义为 -1
        public String accessFlagsText = "";
        public int codeOff;                // 定义处 code_item 偏移；0 = 无代码/未定义
        public int occurrences;            // method_ids 中出现次数（跨 dex）
        public int definitionCount;
    }

    public static class FieldEntry {
        public String owner;
        public String name;
        public String type;
        public String full;                // owner + "->" + name + ":" + type
        public boolean defined;
        public int dexIndex = -1;
        public int fieldIndex = -1;
        public int accessFlags = -1;
        public String accessFlagsText = "";
        public int occurrences;
        public int definitionCount;
    }

    /** 一处代码引用：哪个 dex、哪个类的方法、在 code 的哪个单元偏移用什么指令引用了目标。 */
    public static class Ref {
        public int dexIndex;
        public String fromClass;
        public String fromMethod;          // 完整签名
        public int pc;                     // code_item 内 16-bit 单元偏移
        public int opcode;
        public String opcodeName;
        public String targetKind;          // class / method / field / string
        public String target;
        /** 类 xref 经方法/字段所属类派生时，原引用（方法/字段完整签名）；否则 null。 */
        public String via;

        @Override public String toString() {
            StringBuilder sb = new StringBuilder();
            sb.append("dex").append(dexIndex).append(' ').append(fromMethod)
              .append(" @").append(pc).append(' ').append(opcodeName)
              .append(" -> ").append(target);
            if (via != null) sb.append(" (via ").append(via).append(')');
            return sb.toString();
        }
    }

    public static class XrefResult {
        public String kind;                // class / method / field / string
        public String target;              // 归一化后的目标（按名查询时为原输入）
        public boolean defined;            // 类/方法/字段是否已定义；字符串为是否在池中
        public int totalCodeRefs;          // 不受 limit 截断
        public List<Ref> codeRefs = new ArrayList<Ref>();
        public boolean truncated;
        /** 结构引用（继承/实现/字段类型/方法签名/定义位置等），与代码引用分开。 */
        public List<String> structuralRefs = new ArrayList<String>();
        public String coverageNote = COVERAGE_NOTE;
    }

    public static class MethodDetail {
        public String owner;
        public String name;
        public String signature;
        public String full;
        public boolean defined;
        public int dexIndex = -1;
        public int methodIndex = -1;
        public int accessFlags = -1;
        public String accessFlagsText = "";
        public boolean hasCode;
        public int codeOff;
        public int registersSize;
        public int insSize;
        public int outsSize;
        public int triesSize;
        public int debugInfoOff;
        public int insnsSize;              // 16-bit 单元数
        /** try/catch 描述，如 "try @16..19 catch Ljava/lang/Exception; -> @33"。 */
        public List<String> handlers = new ArrayList<String>();
        /** smali 风格反汇编行，形如 "0006: invoke-virtual {v0, v1}, Lcom/...;->work(I)I"。 */
        public List<String> disassembly = new ArrayList<String>();
        public List<String> warnings = new ArrayList<String>();
        public String disasmCoverage = DISASM_COVERAGE;
    }

    public static class SearchHits {
        public List<String> hits = new ArrayList<String>();
        public int total;                  // 不受 limit 截断
        public String scope = "";
    }

    // ------------------------------------------------------------------ 内部状态

    private final List<DexFile> dexes = new ArrayList<DexFile>();
    private final Stats stats = new Stats();
    private final Map<String, ClassEntry> classes = new LinkedHashMap<String, ClassEntry>();
    private final Map<String, MethodEntry> methods = new LinkedHashMap<String, MethodEntry>();
    private final Map<String, FieldEntry> fields = new LinkedHashMap<String, FieldEntry>();
    private final Map<String, Integer> stringPoolCount = new LinkedHashMap<String, Integer>();
    private final Set<String> distinctTypes = new LinkedHashSet<String>();
    private final Map<String, List<Ref>> classXrefs = new HashMap<String, List<Ref>>();
    private final Map<String, List<Ref>> methodXrefs = new HashMap<String, List<Ref>>();
    private final Map<String, List<Ref>> fieldXrefs = new HashMap<String, List<Ref>>();
    private final Map<String, List<Ref>> stringXrefs = new HashMap<String, List<Ref>>();

    public DexIndex(byte[]... dexBytes) {
        if (dexBytes == null || dexBytes.length == 0) {
            throw new IllegalArgumentException("no dex bytes");
        }
        List<byte[]> list = new ArrayList<byte[]>();
        Collections.addAll(list, dexBytes);
        init(list);
    }

    public DexIndex(List<byte[]> dexBytes) {
        if (dexBytes == null || dexBytes.isEmpty()) {
            throw new IllegalArgumentException("no dex bytes");
        }
        init(dexBytes);
    }

    public static DexIndex of(byte[]... dexBytes) {
        return new DexIndex(dexBytes);
    }

    private void init(List<byte[]> dexBytes) {
        for (int i = 0; i < dexBytes.size(); i++) {
            byte[] data = dexBytes.get(i);
            DexTools.Info info;
            try {
                info = DexTools.info(data); // header/section 校验 + 计数（复用 DexTools）
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("dex" + i + ": " + e.getMessage());
            }
            dexes.add(new DexFile(i, data, info));
            stats.totalBytes += data.length;
            stats.stringIds += info.stringCount;
            stats.typeIds += info.typeCount;
            stats.protoIds += info.protoCount;
            stats.fieldIds += info.fieldCount;
            stats.methodIds += info.methodCount;
        }
        stats.dexCount = dexes.size();
        for (DexFile dex : dexes) indexIds(dex);
        for (DexFile dex : dexes) indexClassDefs(dex);
        for (DexFile dex : dexes) scanCode(dex);
        finishStats();
    }

    // ------------------------------------------------------------------ 建索引

    private void indexIds(DexFile dex) {
        for (int i = 0; i < dex.stringCount; i++) {
            try {
                String s = dex.string(i);
                Integer c = stringPoolCount.get(s);
                stringPoolCount.put(s, c == null ? 1 : c + 1);
            } catch (IllegalArgumentException e) {
                stats.skippedMalformedIds++;
            }
        }
        for (int i = 0; i < dex.typeCount; i++) {
            try {
                String desc = dex.typeDescriptor(i);
                distinctTypes.add(desc);
                if (isClassDescriptor(desc) && !classes.containsKey(desc)) {
                    ClassEntry e = new ClassEntry();
                    e.descriptor = desc;
                    classes.put(desc, e);
                }
            } catch (IllegalArgumentException e) {
                stats.skippedMalformedIds++;
            }
        }
        for (int i = 0; i < dex.fieldCount; i++) {
            try {
                String owner = dex.fieldOwner(i);
                String name = dex.fieldName(i);
                String type = dex.fieldType(i);
                String full = owner + "->" + name + ":" + type;
                FieldEntry e = fields.get(full);
                if (e == null) {
                    e = new FieldEntry();
                    e.owner = owner; e.name = name; e.type = type; e.full = full;
                    e.dexIndex = dex.index; e.fieldIndex = i;
                    fields.put(full, e);
                }
                e.occurrences++;
            } catch (IllegalArgumentException ex) {
                stats.skippedMalformedIds++;
            }
        }
        for (int i = 0; i < dex.methodCount; i++) {
            try {
                String owner = dex.methodOwner(i);
                String name = dex.methodName(i);
                String sig = dex.methodSignature(i);
                String full = owner + "->" + name + sig;
                MethodEntry e = methods.get(full);
                if (e == null) {
                    e = new MethodEntry();
                    e.owner = owner; e.name = name; e.signature = sig; e.full = full;
                    e.dexIndex = dex.index; e.methodIndex = i;
                    methods.put(full, e);
                }
                e.occurrences++;
            } catch (IllegalArgumentException ex) {
                stats.skippedMalformedIds++;
            }
        }
    }

    private void indexClassDefs(DexFile dex) {
        for (int ci = 0; ci < dex.classCount; ci++) {
            int defOff = dex.classDefsOff + ci * 32;
            String desc;
            try {
                desc = dex.typeDescriptor((int) DexTools.u32(dex.data, defOff));
            } catch (IllegalArgumentException e) {
                stats.skippedMalformedIds++;
                continue;
            }
            ClassEntry entry = classes.get(desc);
            if (entry == null) {
                entry = new ClassEntry();
                entry.descriptor = desc;
                classes.put(desc, entry);
            }
            entry.occurrences++;
            boolean duplicateClass = entry.defined;
            if (duplicateClass) {
                // 重复定义（跨 dex 或同 dex 多 class_def）：类级信息
                // 保留首次，但成员必须继续登记计数——否则第二份定义
                // 里的方法 definitionCount 恒为 1，补丁只改首个 dex
                // 还不警告，另一份定义静默未改；只在第二份里定义的
                // 方法还会误报 referenced-only。
                stats.duplicateClassDefs++;
            } else {
                entry.defined = true;
                entry.dexIndex = dex.index;
                entry.classDefIndex = ci;
                entry.accessFlags = (int) DexTools.u32(dex.data, defOff + 4);
                entry.accessFlagsText = classAccessFlags(entry.accessFlags);
                int superIdx = (int) DexTools.u32(dex.data, defOff + 8);
                entry.superclass = superIdx == -1 ? null : safeType(dex, superIdx);
                int interfacesOff = (int) DexTools.u32(dex.data, defOff + 12);
                if (interfacesOff != 0) entry.interfaces = dex.typeList(interfacesOff);
                int sourceIdx = (int) DexTools.u32(dex.data, defOff + 16);
                entry.sourceFile = sourceIdx == -1 ? null : safeString(dex, sourceIdx);
            }
            int classDataOff = (int) DexTools.u32(dex.data, defOff + 24);
            if (classDataOff == 0) continue;
            ClassData cd;
            try {
                cd = dex.readClassData(classDataOff);
            } catch (IllegalArgumentException e) {
                stats.skippedMalformedClassData++;
                continue;
            }
            for (int i = 0; i < cd.fieldIdxs.size(); i++) {
                try {
                    String full = dex.fieldFull(cd.fieldIdxs.get(i));
                    FieldEntry fe = fields.get(full);
                    if (fe != null && fe.definitionCount == 0) {
                        fe.defined = true;
                        fe.dexIndex = dex.index;
                        fe.fieldIndex = cd.fieldIdxs.get(i);
                        fe.accessFlags = cd.fieldFlags.get(i);
                        fe.accessFlagsText = fieldAccessFlags(fe.accessFlags);
                    }
                    if (fe != null) fe.definitionCount++;
                    if (!entry.definedFields.contains(full)) entry.definedFields.add(full);
                } catch (IllegalArgumentException e) {
                    stats.skippedMalformedIds++;
                }
            }
            for (int i = 0; i < cd.methodIdxs.size(); i++) {
                try {
                    String full = dex.methodFull(cd.methodIdxs.get(i));
                    MethodEntry me = methods.get(full);
                    if (me != null && me.definitionCount == 0) {
                        me.defined = true;
                        me.dexIndex = dex.index;
                        me.methodIndex = cd.methodIdxs.get(i);
                        me.accessFlags = cd.methodFlags.get(i);
                        me.accessFlagsText = methodAccessFlags(me.accessFlags);
                        me.codeOff = cd.codeOffs.get(i);
                    }
                    if (me != null) me.definitionCount++;
                    if (!entry.definedMethods.contains(full)) entry.definedMethods.add(full);
                } catch (IllegalArgumentException e) {
                    stats.skippedMalformedIds++;
                }
            }
        }
    }

    private void finishStats() {
        stats.distinctStrings = stringPoolCount.size();
        stats.codeReferencedStrings = stringXrefs.size();
        stats.distinctTypes = distinctTypes.size();
        for (ClassEntry e : classes.values()) {
            if (e.defined) stats.definedClasses++; else stats.referencedOnlyClasses++;
        }
        stats.distinctFields = fields.size();
        for (FieldEntry e : fields.values()) {
            if (e.defined) stats.definedFields++; else stats.referencedOnlyFields++;
        }
        stats.distinctMethods = methods.size();
        for (MethodEntry e : methods.values()) {
            if (e.defined) {
                stats.definedMethods++;
                if (e.codeOff != 0) stats.methodsWithCode++;
            } else {
                stats.referencedOnlyMethods++;
            }
        }
    }

    // ------------------------------------------------------------------ code 扫描 / xref 建表

    private void scanCode(DexFile dex) {
        for (int ci = 0; ci < dex.classCount; ci++) {
            int defOff = dex.classDefsOff + ci * 32;
            int classDataOff = (int) DexTools.u32(dex.data, defOff + 24);
            if (classDataOff == 0) continue;
            String fromClass;
            ClassData cd;
            try {
                fromClass = dex.typeDescriptor((int) DexTools.u32(dex.data, defOff));
                cd = dex.readClassData(classDataOff);
            } catch (IllegalArgumentException e) {
                continue; // 已在建索引阶段计数
            }
            for (int i = 0; i < cd.methodIdxs.size(); i++) {
                int codeOff = cd.codeOffs.get(i);
                if (codeOff == 0) continue;
                String fromMethod;
                try {
                    fromMethod = dex.methodFull(cd.methodIdxs.get(i));
                } catch (IllegalArgumentException e) {
                    continue;
                }
                scanMethod(dex, fromClass, fromMethod, codeOff);
            }
        }
    }

    private void scanMethod(DexFile dex, String fromClass, String fromMethod, int codeOff) {
        byte[] d = dex.data;
        if (codeOff < 0 || codeOff + 16 > d.length) {
            stats.skippedMalformedMethods++;
            return;
        }
        long insnsSizeL = DexTools.u32(d, codeOff + 12);
        long insnsOffL = (long) codeOff + 16;
        if (insnsOffL + insnsSizeL * 2 > d.length) {
            stats.skippedMalformedMethods++;
            return;
        }
        int insnsOff = (int) insnsOffL;
        int insnsSize = (int) insnsSizeL;
        stats.scannedMethods++;
        int pc = 0;
        while (pc < insnsSize) {
            int unit = DexTools.u16(d, insnsOff + pc * 2);
            if (unit == 0x0100 || unit == 0x0200 || unit == 0x0300) {
                int width = payloadWidth(d, insnsOff, insnsSize, pc, unit);
                if (width <= 0 || pc + width > insnsSize) {
                    stats.skippedMalformedMethods++;
                    return;
                }
                pc += width;
                continue;
            }
            int op = unit & 0xff;
            int width = OPCODE_WIDTH[op];
            if (width <= 0 || pc + width > insnsSize) {
                stats.skippedMalformedMethods++;
                return;
            }
            stats.scannedInstructions++;
            extractRef(dex, fromClass, fromMethod, insnsOff, pc, op);
            pc += width;
        }
    }

    private void extractRef(DexFile dex, String fromClass, String fromMethod,
                            int insnsOff, int pc, int op) {
        byte[] d = dex.data;
        try {
            if (op == 0x1a) {                       // const-string
                addRef(stringXrefs, dex.string(u16At(d, insnsOff, pc + 1)),
                        dex, fromClass, fromMethod, pc, op, "string", null, null);
            } else if (op == 0x1b) {                // const-string/jumbo
                int idx = u16At(d, insnsOff, pc + 1) | (u16At(d, insnsOff, pc + 2) << 16);
                addRef(stringXrefs, dex.string(idx),
                        dex, fromClass, fromMethod, pc, op, "string", null, null);
            } else if (op == 0x1c || op == 0x1f || op == 0x22
                    || op == 0x20 || op == 0x23 || op == 0x24 || op == 0x25) {
                // const-class/check-cast/new-instance(21c) instance-of/new-array(22c)
                // filled-new-array(35c)/range(3rc)：引用单元都在 pc+1
                String type = dex.typeDescriptor(u16At(d, insnsOff, pc + 1));
                addRef(classXrefs, type, dex, fromClass, fromMethod, pc, op, "class", type, null);
                String elem = arrayElementClass(type);
                if (elem != null && !elem.equals(type)) {
                    addRef(classXrefs, elem, dex, fromClass, fromMethod, pc, op,
                            "class", elem, type);
                }
            } else if (op >= 0x52 && op <= 0x6d) {  // iget/iput/sget/sput 全族
                int fieldIdx = u16At(d, insnsOff, pc + 1);
                String full = dex.fieldFull(fieldIdx);
                addRef(fieldXrefs, full, dex, fromClass, fromMethod, pc, op, "field", full, null);
                String owner = dex.fieldOwner(fieldIdx);
                addRef(classXrefs, owner, dex, fromClass, fromMethod, pc, op,
                        "class", owner, full);
            } else if ((op >= 0x6e && op <= 0x72) || (op >= 0x74 && op <= 0x78)
                    || op == 0xfa || op == 0xfb) {  // invoke 全族 + polymorphic
                int methodIdx = u16At(d, insnsOff, pc + 1);
                String full = dex.methodFull(methodIdx);
                addRef(methodXrefs, full, dex, fromClass, fromMethod, pc, op,
                        "method", full, null);
                String owner = dex.methodOwner(methodIdx);
                addRef(classXrefs, owner, dex, fromClass, fromMethod, pc, op,
                        "class", owner, full);
            } else if (op == 0xfc || op == 0xfd) {  // invoke-custom(/range)
                stats.invokeCustomRefs++;
            } else if (op == 0xfe || op == 0xff) {  // const-method-handle/type
                stats.methodHandleTypeRefs++;
            } else {
                return;
            }
            stats.codeRefs++;
        } catch (IllegalArgumentException e) {
            stats.malformedCodeRefs++;
        }
    }

    private void addRef(Map<String, List<Ref>> map, String key, DexFile dex,
                        String fromClass, String fromMethod, int pc, int op,
                        String kind, String target, String via) {
        Ref r = new Ref();
        r.dexIndex = dex.index;
        r.fromClass = fromClass;
        r.fromMethod = fromMethod;
        r.pc = pc;
        r.opcode = op;
        r.opcodeName = opcodeName(op);
        r.targetKind = kind;
        r.target = target == null ? key : target;
        r.via = via;
        List<Ref> list = map.get(key);
        if (list == null) {
            list = new ArrayList<Ref>();
            map.put(key, list);
        }
        list.add(r);
    }

    // ------------------------------------------------------------------ 公开查询

    public Stats stats() { return stats; }
    public int dexCount() { return dexes.size(); }

    /** 全部类条目（已定义 + 仅引用），按首次出现顺序。 */
    public List<ClassEntry> classes() {
        return new ArrayList<ClassEntry>(classes.values());
    }

    public List<ClassEntry> definedClasses() {
        List<ClassEntry> out = new ArrayList<ClassEntry>();
        for (ClassEntry e : classes.values()) if (e.defined) out.add(e);
        return out;
    }

    public List<ClassEntry> referencedOnlyClasses() {
        List<ClassEntry> out = new ArrayList<ClassEntry>();
        for (ClassEntry e : classes.values()) if (!e.defined) out.add(e);
        return out;
    }

    public List<MethodEntry> methods() {
        return new ArrayList<MethodEntry>(methods.values());
    }

    public List<FieldEntry> fields() {
        return new ArrayList<FieldEntry>(fields.values());
    }

    /** 按描述符/点分名/斜杠名/简单名查类；不存在返回 null，简单名歧义抛异常。 */
    public ClassEntry classEntry(String className) {
        return classes.get(resolveClassDescriptor(className));
    }

    // ------------------------------------------------------------------ 摘要（文本/JSON）

    public String indexSummary() {
        StringBuilder sb = new StringBuilder();
        sb.append("dexCount=").append(stats.dexCount)
          .append(" totalBytes=").append(stats.totalBytes).append('\n');
        for (DexFile dex : dexes) {
            sb.append("dex").append(dex.index).append(": version=").append(dex.version)
              .append(" bytes=").append(dex.data.length)
              .append(" strings=").append(dex.stringCount)
              .append(" types=").append(dex.typeCount)
              .append(" protos=").append(dex.protoCount)
              .append(" fields=").append(dex.fieldCount)
              .append(" methods=").append(dex.methodCount)
              .append(" classDefs=").append(dex.classCount).append('\n');
        }
        sb.append("classes: defined=").append(stats.definedClasses)
          .append(" referencedOnly=").append(stats.referencedOnlyClasses)
          .append(" duplicateDefs=").append(stats.duplicateClassDefs).append('\n');
        sb.append("methods: distinct=").append(stats.distinctMethods)
          .append(" defined=").append(stats.definedMethods)
          .append(" referencedOnly=").append(stats.referencedOnlyMethods)
          .append(" withCode=").append(stats.methodsWithCode).append('\n');
        sb.append("fields: distinct=").append(stats.distinctFields)
          .append(" defined=").append(stats.definedFields)
          .append(" referencedOnly=").append(stats.referencedOnlyFields).append('\n');
        sb.append("strings: ids=").append(stats.stringIds)
          .append(" distinct=").append(stats.distinctStrings)
          .append(" codeReferenced=").append(stats.codeReferencedStrings).append('\n');
        sb.append("types: ids=").append(stats.typeIds)
          .append(" distinct=").append(stats.distinctTypes)
          .append(" protos=").append(stats.protoIds).append('\n');
        sb.append("scan: methods=").append(stats.scannedMethods)
          .append(" instructions=").append(stats.scannedInstructions)
          .append(" codeRefs=").append(stats.codeRefs)
          .append(" invokeCustomUnresolved=").append(stats.invokeCustomRefs)
          .append(" methodHandleTypeUnresolved=").append(stats.methodHandleTypeRefs)
          .append('\n');
        sb.append("skipped: malformedIds=").append(stats.skippedMalformedIds)
          .append(" malformedClassData=").append(stats.skippedMalformedClassData)
          .append(" malformedMethods=").append(stats.skippedMalformedMethods)
          .append(" malformedCodeRefs=").append(stats.malformedCodeRefs).append('\n');
        sb.append("coverage: ").append(COVERAGE_NOTE).append('\n');
        return sb.toString();
    }

    public String indexSummaryJson() {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"dexCount\":").append(stats.dexCount)
          .append(",\"totalBytes\":").append(stats.totalBytes)
          .append(",\"dexes\":[");
        for (int i = 0; i < dexes.size(); i++) {
            DexFile dex = dexes.get(i);
            if (i > 0) sb.append(',');
            sb.append("{\"index\":").append(dex.index)
              .append(",\"version\":").append(jsonStr(dex.version))
              .append(",\"bytes\":").append(dex.data.length)
              .append(",\"strings\":").append(dex.stringCount)
              .append(",\"types\":").append(dex.typeCount)
              .append(",\"protos\":").append(dex.protoCount)
              .append(",\"fields\":").append(dex.fieldCount)
              .append(",\"methods\":").append(dex.methodCount)
              .append(",\"classDefs\":").append(dex.classCount).append('}');
        }
        sb.append("],\"classes\":{\"defined\":").append(stats.definedClasses)
          .append(",\"referencedOnly\":").append(stats.referencedOnlyClasses)
          .append(",\"duplicateDefs\":").append(stats.duplicateClassDefs).append('}')
          .append(",\"methods\":{\"distinct\":").append(stats.distinctMethods)
          .append(",\"defined\":").append(stats.definedMethods)
          .append(",\"referencedOnly\":").append(stats.referencedOnlyMethods)
          .append(",\"withCode\":").append(stats.methodsWithCode).append('}')
          .append(",\"fields\":{\"distinct\":").append(stats.distinctFields)
          .append(",\"defined\":").append(stats.definedFields)
          .append(",\"referencedOnly\":").append(stats.referencedOnlyFields).append('}')
          .append(",\"strings\":{\"ids\":").append(stats.stringIds)
          .append(",\"distinct\":").append(stats.distinctStrings)
          .append(",\"codeReferenced\":").append(stats.codeReferencedStrings).append('}')
          .append(",\"types\":{\"ids\":").append(stats.typeIds)
          .append(",\"distinct\":").append(stats.distinctTypes)
          .append(",\"protos\":").append(stats.protoIds).append('}')
          .append(",\"scan\":{\"methods\":").append(stats.scannedMethods)
          .append(",\"instructions\":").append(stats.scannedInstructions)
          .append(",\"codeRefs\":").append(stats.codeRefs)
          .append(",\"invokeCustomUnresolved\":").append(stats.invokeCustomRefs)
          .append(",\"methodHandleTypeUnresolved\":").append(stats.methodHandleTypeRefs)
          .append('}')
          .append(",\"skipped\":{\"malformedIds\":").append(stats.skippedMalformedIds)
          .append(",\"malformedClassData\":").append(stats.skippedMalformedClassData)
          .append(",\"malformedMethods\":").append(stats.skippedMalformedMethods)
          .append(",\"malformedCodeRefs\":").append(stats.malformedCodeRefs).append('}')
          .append(",\"coverage\":").append(jsonStr(COVERAGE_NOTE))
          .append('}');
        return sb.toString();
    }

    // ------------------------------------------------------------------ 搜索

    /** 子串搜索（不区分大小写），类命中含已定义与仅引用并标注，口径同 DexTools.search。 */
    public SearchHits searchClass(String keyword) {
        return searchClass(keyword, DEFAULT_LIMIT);
    }

    public SearchHits searchClass(String keyword, int limit) {
        String kw = requireKeyword(keyword);
        if (limit <= 0) limit = DEFAULT_LIMIT;
        SearchHits r = new SearchHits();
        r.scope = "classes: defined(class_defs)+referencedOnly(type_ids L...;)";
        for (ClassEntry e : classes.values()) {
            if (e.descriptor.toLowerCase(Locale.ROOT).contains(kw)) {
                r.total++;
                if (r.hits.size() < limit) {
                    r.hits.add((e.defined ? "[defined] " : "[referenced] ") + e.descriptor);
                }
            }
        }
        return r;
    }

    public SearchHits searchMethod(String keyword) {
        return searchMethod(keyword, DEFAULT_LIMIT);
    }

    public SearchHits searchMethod(String keyword, int limit) {
        String kw = requireKeyword(keyword);
        if (limit <= 0) limit = DEFAULT_LIMIT;
        SearchHits r = new SearchHits();
        r.scope = "methods: defined(class_data)+referencedOnly(method_ids), owner->name+signature";
        for (MethodEntry e : methods.values()) {
            if (e.full.toLowerCase(Locale.ROOT).contains(kw)) {
                r.total++;
                if (r.hits.size() < limit) {
                    r.hits.add((e.defined ? "[defined] " : "[referenced] ") + e.full);
                }
            }
        }
        return r;
    }

    public SearchHits searchField(String keyword) {
        return searchField(keyword, DEFAULT_LIMIT);
    }

    public SearchHits searchField(String keyword, int limit) {
        String kw = requireKeyword(keyword);
        if (limit <= 0) limit = DEFAULT_LIMIT;
        SearchHits r = new SearchHits();
        r.scope = "fields: defined(class_data)+referencedOnly(field_ids), owner->name:type";
        for (FieldEntry e : fields.values()) {
            if (e.full.toLowerCase(Locale.ROOT).contains(kw)) {
                r.total++;
                if (r.hits.size() < limit) {
                    r.hits.add((e.defined ? "[defined] " : "[referenced] ") + e.full);
                }
            }
        }
        return r;
    }

    public SearchHits searchString(String keyword) {
        return searchString(keyword, DEFAULT_LIMIT);
    }

    public SearchHits searchString(String keyword, int limit) {
        String kw = requireKeyword(keyword);
        if (limit <= 0) limit = DEFAULT_LIMIT;
        SearchHits r = new SearchHits();
        r.scope = "strings: string_ids pool (distinct across dexes); "
                + "[code-referenced]=被 const-string 引用，[pool]=仅在池中";
        for (String s : stringPoolCount.keySet()) {
            if (s.toLowerCase(Locale.ROOT).contains(kw)) {
                r.total++;
                if (r.hits.size() < limit) {
                    r.hits.add((stringXrefs.containsKey(s) ? "[code-referenced] " : "[pool] ") + s);
                }
            }
        }
        return r;
    }

    /** kind: class/method/field/string。 */
    public SearchHits search(String kind, String keyword, int limit) {
        if ("class".equals(kind)) return searchClass(keyword, limit);
        if ("method".equals(kind)) return searchMethod(keyword, limit);
        if ("field".equals(kind)) return searchField(keyword, limit);
        if ("string".equals(kind)) return searchString(keyword, limit);
        throw new IllegalArgumentException("unknown search kind: " + kind);
    }

    public String searchText(String kind, String keyword, int limit) {
        SearchHits r = search(kind, keyword, limit);
        StringBuilder sb = new StringBuilder();
        sb.append("search ").append(kind).append(" \"").append(keyword)
          .append("\": total=").append(r.total)
          .append(" shown=").append(r.hits.size()).append('\n');
        sb.append("scope: ").append(r.scope).append('\n');
        for (String hit : r.hits) sb.append(hit).append('\n');
        if (r.total > r.hits.size()) sb.append("... (truncated, raise limit)\n");
        return sb.toString();
    }

    public String searchJson(String kind, String keyword, int limit) {
        SearchHits r = search(kind, keyword, limit);
        StringBuilder sb = new StringBuilder();
        sb.append("{\"kind\":").append(jsonStr(kind))
          .append(",\"keyword\":").append(jsonStr(keyword))
          .append(",\"total\":").append(r.total)
          .append(",\"scope\":").append(jsonStr(r.scope))
          .append(",\"hits\":").append(jsonArray(r.hits)).append('}');
        return sb.toString();
    }

    // ------------------------------------------------------------------ xref

    /** kind: class/method/field/string；target 格式见各 xrefXxx 说明。 */
    public XrefResult xref(String kind, String target) {
        return xref(kind, target, DEFAULT_XREF_LIMIT);
    }

    public XrefResult xref(String kind, String target, int limit) {
        if ("class".equals(kind)) return xrefClass(target, limit);
        if ("method".equals(kind)) return xrefMethod(target, limit);
        if ("field".equals(kind)) return xrefField(target, limit);
        if ("string".equals(kind)) return xrefString(target, limit);
        throw new IllegalArgumentException("unknown xref kind: " + kind);
    }

    /**
     * 类 xref：target 可为描述符 "Lcom/foo/Bar;"、点分名、斜杠名或简单名（歧义抛异常）。
     * 代码引用含类型指令 + 被调用方法/被访问字段的所属类派生（via 标注）。
     */
    public XrefResult xrefClass(String className) {
        return xrefClass(className, DEFAULT_XREF_LIMIT);
    }

    public XrefResult xrefClass(String className, int limit) {
        String desc = resolveClassDescriptor(className);
        XrefResult r = new XrefResult();
        r.kind = "class";
        r.target = desc;
        ClassEntry e = classes.get(desc);
        r.defined = e != null && e.defined;
        fillRefs(r, classXrefs.get(desc), limit);
        // 结构引用：继承/实现/字段类型/方法签名（不含成员归属，那是定义不是引用）
        for (ClassEntry c : classes.values()) {
            if (!c.defined) continue;
            if (desc.equals(c.superclass)) r.structuralRefs.add("extends: " + c.descriptor);
            if (c.interfaces.contains(desc)) {
                r.structuralRefs.add("implements: " + c.descriptor);
            }
        }
        for (FieldEntry f : fields.values()) {
            if (desc.equals(f.type) || desc.equals(arrayElementClass(f.type))) {
                r.structuralRefs.add("field-type: " + f.full
                        + (f.defined ? " [defined]" : " [referenced]"));
            }
        }
        for (MethodEntry m : methods.values()) {
            if (m.signature.contains(desc)) {
                r.structuralRefs.add("method-signature: " + m.full
                        + (m.defined ? " [defined]" : " [referenced]"));
            }
        }
        if (e != null && e.defined) {
            r.structuralRefs.add("defined: dex" + e.dexIndex
                    + " access=" + e.accessFlagsText
                    + " superclass=" + e.superclass
                    + " fields=" + e.definedFields.size()
                    + " methods=" + e.definedMethods.size());
        }
        return r;
    }

    /**
     * 方法 xref：target 可为完整引用 "Lcom/foo/Bar;->baz(I)V"、"Lcom/foo/Bar;->baz"
     * （该类全部重载聚合）或简单名 "baz"（全部同名方法聚合）。
     */
    public XrefResult xrefMethod(String target) {
        return xrefMethod(target, DEFAULT_XREF_LIMIT);
    }

    public XrefResult xrefMethod(String target, int limit) {
        if (target == null || target.length() == 0) {
            throw new IllegalArgumentException("method target is empty");
        }
        List<MethodEntry> matched = matchMethods(target);
        XrefResult r = new XrefResult();
        r.kind = "method";
        r.target = matched.size() == 1 ? matched.get(0).full : target;
        List<Ref> all = new ArrayList<Ref>();
        for (MethodEntry m : matched) {
            if (m.defined) r.defined = true;
            List<Ref> refs = methodXrefs.get(m.full);
            if (refs != null) all.addAll(refs);
            r.structuralRefs.add((m.defined
                    ? "defined: dex" + m.dexIndex + " codeOff=" + m.codeOff
                            + " access=" + m.accessFlagsText
                    : "referenced-only: first seen dex" + m.dexIndex) + " " + m.full);
        }
        if (matched.isEmpty()) {
            r.structuralRefs.add("not found in method_ids: " + target);
        }
        sortRefs(all);
        fillRefs(r, all, limit);
        return r;
    }

    /**
     * 字段 xref：target 可为完整引用 "Lcom/foo/Bar;->count:I"、"Lcom/foo/Bar;->count"
     * 或简单名 "count"（全部同名字段聚合）。
     */
    public XrefResult xrefField(String target) {
        return xrefField(target, DEFAULT_XREF_LIMIT);
    }

    public XrefResult xrefField(String target, int limit) {
        if (target == null || target.length() == 0) {
            throw new IllegalArgumentException("field target is empty");
        }
        List<FieldEntry> matched = matchFields(target);
        XrefResult r = new XrefResult();
        r.kind = "field";
        r.target = matched.size() == 1 ? matched.get(0).full : target;
        List<Ref> all = new ArrayList<Ref>();
        for (FieldEntry f : matched) {
            if (f.defined) r.defined = true;
            List<Ref> refs = fieldXrefs.get(f.full);
            if (refs != null) all.addAll(refs);
            r.structuralRefs.add((f.defined
                    ? "defined: dex" + f.dexIndex + " access=" + f.accessFlagsText
                    : "referenced-only: first seen dex" + f.dexIndex) + " " + f.full);
        }
        if (matched.isEmpty()) {
            r.structuralRefs.add("not found in field_ids: " + target);
        }
        sortRefs(all);
        fillRefs(r, all, limit);
        return r;
    }

    /** 字符串 xref：精确匹配，只统计 const-string/const-string/jumbo 代码引用。 */
    public XrefResult xrefString(String exactString) {
        return xrefString(exactString, DEFAULT_XREF_LIMIT);
    }

    public XrefResult xrefString(String exactString, int limit) {
        if (exactString == null) throw new IllegalArgumentException("string is null");
        XrefResult r = new XrefResult();
        r.kind = "string";
        r.target = exactString;
        Integer pool = stringPoolCount.get(exactString);
        r.defined = pool != null;
        fillRefs(r, stringXrefs.get(exactString), limit);
        r.structuralRefs.add(pool == null
                ? "not in string pool"
                : "in string pool of " + pool + " dex(es); "
                        + "annotations/static values not scanned");
        return r;
    }

    public String xrefText(String kind, String target, int limit) {
        XrefResult r = xref(kind, target, limit);
        StringBuilder sb = new StringBuilder();
        sb.append("xref ").append(r.kind).append(' ').append(r.target)
          .append(" defined=").append(r.defined)
          .append(" codeRefs=").append(r.totalCodeRefs)
          .append(" shown=").append(r.codeRefs.size()).append('\n');
        for (Ref ref : r.codeRefs) sb.append("  ").append(ref).append('\n');
        if (r.truncated) sb.append("  ... (truncated, raise limit)\n");
        if (!r.structuralRefs.isEmpty()) {
            sb.append("structural:\n");
            for (String s : r.structuralRefs) sb.append("  ").append(s).append('\n');
        }
        sb.append("coverage: ").append(r.coverageNote).append('\n');
        return sb.toString();
    }

    public String xrefJson(String kind, String target, int limit) {
        XrefResult r = xref(kind, target, limit);
        StringBuilder sb = new StringBuilder();
        sb.append("{\"kind\":").append(jsonStr(r.kind))
          .append(",\"target\":").append(jsonStr(r.target))
          .append(",\"defined\":").append(r.defined)
          .append(",\"totalCodeRefs\":").append(r.totalCodeRefs)
          .append(",\"truncated\":").append(r.truncated)
          .append(",\"codeRefs\":[");
        for (int i = 0; i < r.codeRefs.size(); i++) {
            Ref ref = r.codeRefs.get(i);
            if (i > 0) sb.append(',');
            sb.append("{\"dex\":").append(ref.dexIndex)
              .append(",\"fromClass\":").append(jsonStr(ref.fromClass))
              .append(",\"fromMethod\":").append(jsonStr(ref.fromMethod))
              .append(",\"pc\":").append(ref.pc)
              .append(",\"opcode\":").append(jsonStr(ref.opcodeName))
              .append(",\"target\":").append(jsonStr(ref.target));
            if (ref.via != null) sb.append(",\"via\":").append(jsonStr(ref.via));
            sb.append('}');
        }
        sb.append("],\"structuralRefs\":").append(jsonArray(r.structuralRefs))
          .append(",\"coverage\":").append(jsonStr(r.coverageNote)).append('}');
        return sb.toString();
    }

    private void fillRefs(XrefResult r, List<Ref> refs, int limit) {
        if (limit <= 0) limit = DEFAULT_XREF_LIMIT;
        if (refs == null) {
            r.totalCodeRefs = 0;
            return;
        }
        r.totalCodeRefs = refs.size();
        int n = Math.min(limit, refs.size());
        r.codeRefs.addAll(refs.subList(0, n));
        r.truncated = refs.size() > n;
    }

    private void sortRefs(List<Ref> refs) {
        Collections.sort(refs, new Comparator<Ref>() {
            @Override public int compare(Ref a, Ref b) {
                if (a.dexIndex != b.dexIndex) return a.dexIndex - b.dexIndex;
                int c = a.fromMethod.compareTo(b.fromMethod);
                return c != 0 ? c : a.pc - b.pc;
            }
        });
    }

    private List<MethodEntry> matchMethods(String target) {
        List<MethodEntry> out = new ArrayList<MethodEntry>();
        MethodEntry exact = methods.get(target);
        if (exact != null) {
            out.add(exact);
            return out;
        }
        int arrow = target.indexOf("->");
        if (arrow >= 0) {
            String owner = normalizeClassDescriptor(target.substring(0, arrow));
            String rest = target.substring(arrow + 2);
            for (MethodEntry m : methods.values()) {
                if (m.owner.equals(owner) && m.name.equals(rest)) out.add(m);
            }
        } else {
            for (MethodEntry m : methods.values()) {
                if (m.name.equals(target)) out.add(m);
            }
        }
        return out;
    }

    private List<FieldEntry> matchFields(String target) {
        List<FieldEntry> out = new ArrayList<FieldEntry>();
        FieldEntry exact = fields.get(target);
        if (exact != null) {
            out.add(exact);
            return out;
        }
        int arrow = target.indexOf("->");
        if (arrow >= 0) {
            String owner = normalizeClassDescriptor(target.substring(0, arrow));
            String rest = target.substring(arrow + 2);
            for (FieldEntry f : fields.values()) {
                if (f.owner.equals(owner) && f.name.equals(rest)) out.add(f);
            }
        } else {
            for (FieldEntry f : fields.values()) {
                if (f.name.equals(target)) out.add(f);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ 方法详情

    /**
     * 方法详情：target 可为完整引用、"Lcom/foo/Bar;->baz"（唯一重载时）或简单名（唯一时）；
     * 歧义抛 IllegalArgumentException 并列候选，不存在返回 null。
     * 仅被引用未定义的方法返回 defined=false、hasCode=false 的详情。
     */
    public MethodDetail methodDetail(String target) {
        if (target == null || target.length() == 0) {
            throw new IllegalArgumentException("method target is empty");
        }
        List<MethodEntry> matched = matchMethods(target);
        if (matched.isEmpty()) return null;
        if (matched.size() > 1) {
            StringBuilder sb = new StringBuilder("ambiguous method ").append(target).append(": ");
            for (int i = 0; i < matched.size() && i < 10; i++) {
                if (i > 0) sb.append(", ");
                sb.append(matched.get(i).full);
            }
            throw new IllegalArgumentException(sb.toString());
        }
        return methodDetail(matched.get(0));
    }

    /** signature 可为 null（该类该名唯一时）；className 格式同 xrefClass。 */
    public MethodDetail methodDetail(String className, String methodName, String signature) {
        String owner = resolveClassDescriptor(className);
        if (signature != null) {
            MethodEntry e = methods.get(owner + "->" + methodName + signature);
            return e == null ? null : methodDetail(e);
        }
        return methodDetail(owner + "->" + methodName);
    }

    public MethodDetail methodDetail(MethodEntry entry) {
        MethodDetail d = new MethodDetail();
        d.owner = entry.owner;
        d.name = entry.name;
        d.signature = entry.signature;
        d.full = entry.full;
        d.defined = entry.defined;
        d.dexIndex = entry.dexIndex;
        d.methodIndex = entry.methodIndex;
        d.accessFlags = entry.accessFlags;
        d.accessFlagsText = entry.accessFlagsText;
        d.codeOff = entry.codeOff;
        if (entry.definitionCount > 1) {
            d.warnings.add("重复定义 duplicate definition: method defined "
                    + entry.definitionCount
                    + " times across indexed dexes; showing dex"
                    + entry.dexIndex
                    + " definition, other definitions not shown/patched");
        }
        if (!entry.defined) {
            d.warnings.add("referenced-only: not defined in any indexed dex, no code");
            return d;
        }
        if (entry.codeOff == 0) {
            d.warnings.add("defined without code (abstract/native or code_off=0)");
            return d;
        }
        DexFile dex = dexes.get(entry.dexIndex);
        byte[] data = dex.data;
        int codeOff = entry.codeOff;
        if (codeOff < 0 || codeOff + 16 > data.length) {
            d.warnings.add("code_item offset out of bounds: " + codeOff);
            return d;
        }
        d.registersSize = DexTools.u16(data, codeOff);
        d.insSize = DexTools.u16(data, codeOff + 2);
        d.outsSize = DexTools.u16(data, codeOff + 4);
        d.triesSize = DexTools.u16(data, codeOff + 6);
        d.debugInfoOff = (int) DexTools.u32(data, codeOff + 8);
        long insnsSizeL = DexTools.u32(data, codeOff + 12);
        if ((long) codeOff + 16 + insnsSizeL * 2 > data.length) {
            d.warnings.add("insns out of bounds: insnsSize=" + insnsSizeL);
            return d;
        }
        d.hasCode = true;
        d.insnsSize = (int) insnsSizeL;
        d.handlers = parseHandlers(dex, codeOff, d.insnsSize, d.triesSize, d.warnings);
        d.disassembly = disassemble(dex, codeOff + 16, d.insnsSize);
        return d;
    }

    public String methodDetailText(String target) {
        MethodDetail d = methodDetail(target);
        if (d == null) return "method not found: " + target + "\n";
        StringBuilder sb = new StringBuilder();
        sb.append("method ").append(d.full).append('\n');
        sb.append("defined=").append(d.defined)
          .append(" dex=").append(d.dexIndex)
          .append(" methodIdx=").append(d.methodIndex)
          .append(" access=").append(d.accessFlagsText)
          .append(" (0x").append(Integer.toHexString(d.accessFlags & 0xffff)).append(")\n");
        if (d.hasCode) {
            sb.append("codeOff=").append(d.codeOff)
              .append(" registers=").append(d.registersSize)
              .append(" ins=").append(d.insSize)
              .append(" outs=").append(d.outsSize)
              .append(" tries=").append(d.triesSize)
              .append(" debugInfoOff=").append(d.debugInfoOff)
              .append(" insnsSize=").append(d.insnsSize).append('\n');
            for (String h : d.handlers) sb.append("  ").append(h).append('\n');
            sb.append("disassembly:\n");
            for (String line : d.disassembly) sb.append("  ").append(line).append('\n');
        }
        for (String w : d.warnings) sb.append("warning: ").append(w).append('\n');
        sb.append("disasmCoverage: ").append(d.disasmCoverage).append('\n');
        return sb.toString();
    }

    public String methodDetailJson(String target) {
        MethodDetail d = methodDetail(target);
        if (d == null) {
            return "{\"found\":false,\"target\":" + jsonStr(target) + "}";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("{\"found\":true,\"full\":").append(jsonStr(d.full))
          .append(",\"owner\":").append(jsonStr(d.owner))
          .append(",\"name\":").append(jsonStr(d.name))
          .append(",\"signature\":").append(jsonStr(d.signature))
          .append(",\"defined\":").append(d.defined)
          .append(",\"dex\":").append(d.dexIndex)
          .append(",\"methodIdx\":").append(d.methodIndex)
          .append(",\"accessFlags\":").append(d.accessFlags)
          .append(",\"access\":").append(jsonStr(d.accessFlagsText))
          .append(",\"hasCode\":").append(d.hasCode)
          .append(",\"codeOff\":").append(d.codeOff)
          .append(",\"registers\":").append(d.registersSize)
          .append(",\"ins\":").append(d.insSize)
          .append(",\"outs\":").append(d.outsSize)
          .append(",\"tries\":").append(d.triesSize)
          .append(",\"debugInfoOff\":").append(d.debugInfoOff)
          .append(",\"insnsSize\":").append(d.insnsSize)
          .append(",\"handlers\":").append(jsonArray(d.handlers))
          .append(",\"disassembly\":").append(jsonArray(d.disassembly))
          .append(",\"warnings\":").append(jsonArray(d.warnings))
          .append(",\"disasmCoverage\":").append(jsonStr(d.disasmCoverage))
          .append('}');
        return sb.toString();
    }

    /** 解析 try_item + encoded_catch_handler_list；畸形时记 warning 并尽力返回已解析部分。 */
    private List<String> parseHandlers(DexFile dex, int codeOff, int insnsSize,
                                       int triesSize, List<String> warnings) {
        List<String> out = new ArrayList<String>();
        if (triesSize == 0) return out;
        byte[] data = dex.data;
        int triesOff = codeOff + 16 + insnsSize * 2 + (insnsSize % 2 != 0 ? 2 : 0);
        int handlersOff = triesOff + triesSize * 8;
        if (handlersOff > data.length) {
            warnings.add("tries out of bounds: triesOff=" + triesOff + " tries=" + triesSize);
            return out;
        }
        // 先解 handler list，建 handler_off -> 描述 映射
        Map<Integer, String> handlerByOff = new HashMap<Integer, String>();
        try {
            int[] cur = {handlersOff};
            int listSize = DexTools.readUleb128(data, cur);
            for (int i = 0; i < listSize; i++) {
                int handlerOff = cur[0] - handlersOff;
                int size = readSleb128(data, cur);
                StringBuilder hb = new StringBuilder();
                int pairs = Math.abs(size);
                for (int p = 0; p < pairs; p++) {
                    int typeIdx = DexTools.readUleb128(data, cur);
                    int addr = DexTools.readUleb128(data, cur);
                    if (hb.length() > 0) hb.append("; ");
                    hb.append("catch ").append(safeType(dex, typeIdx))
                      .append(" -> @").append(addr);
                }
                if (size <= 0) {
                    int addr = DexTools.readUleb128(data, cur);
                    if (hb.length() > 0) hb.append("; ");
                    hb.append("catch-all -> @").append(addr);
                }
                handlerByOff.put(handlerOff, hb.toString());
            }
        } catch (IllegalArgumentException e) {
            warnings.add("catch handler list malformed: " + e.getMessage());
        }
        for (int i = 0; i < triesSize; i++) {
            int at = triesOff + i * 8;
            long start = DexTools.u32(data, at);
            int count = DexTools.u16(data, at + 4);
            int handlerOff = DexTools.u16(data, at + 6);
            String handler = handlerByOff.get(handlerOff);
            out.add("try @" + start + ".." + (start + count)
                    + " " + (handler == null
                            ? "handlerOff=" + handlerOff + " <unresolved>"
                            : handler));
        }
        return out;
    }

    private static int readSleb128(byte[] data, int[] cur) {
        int result = 0;
        int shift = 0;
        for (int n = 0; n < 5; n++) {
            if (cur[0] >= data.length) throw new IllegalArgumentException("sleb128 out of bounds");
            int b = data[cur[0]++] & 0xff;
            result |= (b & 0x7f) << shift;
            shift += 7;
            if ((b & 0x80) == 0) {
                if (shift < 32 && (b & 0x40) != 0) result |= -1 << shift;
                return result;
            }
        }
        throw new IllegalArgumentException("sleb128 too long");
    }

    // ------------------------------------------------------------------ 反汇编

    private List<String> disassemble(DexFile dex, int insnsOff, int insnsSize) {
        List<String> out = new ArrayList<String>();
        byte[] d = dex.data;
        int pc = 0;
        while (pc < insnsSize) {
            int unit = DexTools.u16(d, insnsOff + pc * 2);
            String prefix = String.format(Locale.ROOT, "%04x: ", pc);
            if (unit == 0x0100 || unit == 0x0200 || unit == 0x0300) {
                int width = payloadWidth(d, insnsOff, insnsSize, pc, unit);
                if (width <= 0 || pc + width > insnsSize) {
                    out.add(prefix + "payload 0x" + Integer.toHexString(unit)
                            + " <truncated/malformed payload>");
                    break;
                }
                out.add(prefix + payloadText(d, insnsOff, pc, unit)
                        + " ; payload data not expanded (" + width + " units)");
                pc += width;
                continue;
            }
            int op = unit & 0xff;
            int width = OPCODE_WIDTH[op];
            if (pc + width > insnsSize) {
                out.add(prefix + "0x" + Integer.toHexString(unit)
                        + " <truncated instruction, needs " + width + " units>");
                break;
            }
            out.add(prefix + disasmOne(dex, insnsOff, pc, op, unit));
            pc += width;
        }
        return out;
    }

    private String payloadText(byte[] d, int insnsOff, int pc, int ident) {
        if (ident == 0x0100) {
            int size = u16At(d, insnsOff, pc + 1);
            int firstKey = u16At(d, insnsOff, pc + 2) | (u16At(d, insnsOff, pc + 3) << 16);
            return "packed-switch-payload size=" + size + " first_key=" + firstKey;
        }
        if (ident == 0x0200) {
            return "sparse-switch-payload size=" + u16At(d, insnsOff, pc + 1);
        }
        int elemWidth = u16At(d, insnsOff, pc + 1);
        long size = DexTools.u32(d, insnsOff + (pc + 2) * 2);
        return "fill-array-data-payload element_width=" + elemWidth + " size=" + size;
    }

    private String disasmOne(DexFile dex, int insnsOff, int pc, int op, int unit) {
        byte[] d = dex.data;
        String name = OPCODE_NAME[op];
        if (name == null) {
            return "unknown-opcode 0x" + Integer.toHexString(op)
                    + " (raw unit 0x" + Integer.toHexString(unit) + ")"
                    + " ; 未覆盖 opcode，未解码";
        }
        int hi = (unit >>> 8) & 0xff;          // AA 或 B|A
        int a = hi & 0x0f;
        int b = (hi >>> 4) & 0x0f;
        StringBuilder sb = new StringBuilder(name);
        // 按格式渲染操作数；格式划分见 DISASM_COVERAGE，引用解析失败时标注索引越界不编造
        if (op == 0x00 || op == 0x0e) {                                     // 10x
            return sb.toString();
        } else if (op == 0x12) {                                            // 11n const/4
            int lit = b >= 8 ? b - 16 : b;
            sb.append(" v").append(a).append(", #").append(lit);
        } else if (op == 0x28) {                                            // 10t goto
            sb.append(' ').append(branchText(pc, (byte) hi));
        } else if (is12x(op)) {                                             // 12x
            sb.append(" v").append(a).append(", v").append(b);
        } else if (is11x(op)) {                                             // 11x
            sb.append(" v").append(hi);
        } else if (op == 0x02 || op == 0x05 || op == 0x08) {                // 22x
            sb.append(" v").append(hi).append(", v").append(u16At(d, insnsOff, pc + 1));
        } else if (op == 0x03 || op == 0x06 || op == 0x09) {                // 32x
            sb.append(" v").append(u16At(d, insnsOff, pc + 1))
              .append(", v").append(u16At(d, insnsOff, pc + 2));
        } else if (op == 0x13 || op == 0x16) {                              // 21s
            sb.append(" v").append(hi).append(", #")
              .append((short) u16At(d, insnsOff, pc + 1));
        } else if (op == 0x14 || op == 0x17) {                              // 31i
            int v = u16At(d, insnsOff, pc + 1) | (u16At(d, insnsOff, pc + 2) << 16);
            sb.append(" v").append(hi).append(", #").append(v);
        } else if (op == 0x15) {                                            // 21h const/high16
            int v = u16At(d, insnsOff, pc + 1) << 16;
            sb.append(" v").append(hi).append(", #").append(v)
              .append(" ; 0x").append(Integer.toHexString(v));
        } else if (op == 0x19) {                                            // 21h const-wide/high16
            long v = (long) u16At(d, insnsOff, pc + 1) << 48;
            sb.append(" v").append(hi).append(", #").append(v)
              .append(" ; 0x").append(Long.toHexString(v));
        } else if (op == 0x18) {                                            // 51l const-wide
            long v = 0;
            for (int i = 3; i >= 0; i--) {
                v = (v << 16) | u16At(d, insnsOff, pc + 1 + i);
            }
            sb.append(" v").append(hi).append(", #").append(v)
              .append(" ; 0x").append(Long.toHexString(v));
        } else if (op == 0x1a) {                                            // 21c string
            sb.append(" v").append(hi).append(", ")
              .append(stringRefText(dex, u16At(d, insnsOff, pc + 1)));
        } else if (op == 0x1b) {                                            // 31c string/jumbo
            int idx = u16At(d, insnsOff, pc + 1) | (u16At(d, insnsOff, pc + 2) << 16);
            sb.append(" v").append(hi).append(", ").append(stringRefText(dex, idx));
        } else if (op == 0x1c || op == 0x1f || op == 0x22) {                // 21c type
            sb.append(" v").append(hi).append(", ")
              .append(typeRefText(dex, u16At(d, insnsOff, pc + 1)));
        } else if (op == 0x20 || op == 0x23) {                              // 22c type
            sb.append(" v").append(a).append(", v").append(b).append(", ")
              .append(typeRefText(dex, u16At(d, insnsOff, pc + 1)));
        } else if (op >= 0x52 && op <= 0x5f) {                              // 22c field
            sb.append(" v").append(a).append(", v").append(b).append(", ")
              .append(fieldRefText(dex, u16At(d, insnsOff, pc + 1)));
        } else if (op >= 0x60 && op <= 0x6d) {                              // 21c field
            sb.append(" v").append(hi).append(", ")
              .append(fieldRefText(dex, u16At(d, insnsOff, pc + 1)));
        } else if (op == 0x24 || (op >= 0x6e && op <= 0x72) || op == 0xfa
                || op == 0xfc) {                                           // 35c / 45cc
            sb.append(' ').append(regList35c(d, insnsOff, pc, unit)).append(", ");
            int ref = u16At(d, insnsOff, pc + 1);
            if (op == 0x24) sb.append(typeRefText(dex, ref));
            else if (op == 0xfc) sb.append("call_site@").append(ref).append(" <未解析>");
            else sb.append(methodRefText(dex, ref));
            if (op == 0xfa) {
                sb.append(", proto@").append(u16At(d, insnsOff, pc + 3))
                  .append(" <未解析>");
            }
            if (((unit >>> 8) & 0x0f) > 5) {
                // 35c 寄存器数 nibble >5 是畸形编码：标未解析，
                // 不能截断成 5 个寄存器导出成看似合法的指令
                sb.append(" <未解析: register count ")
                  .append((unit >>> 8) & 0x0f).append(" > 5>");
            }
        } else if (op == 0x25 || (op >= 0x74 && op <= 0x78) || op == 0xfb
                || op == 0xfd) {                                           // 3rc / 4rcc
            int count = hi;
            int first = u16At(d, insnsOff, pc + 2);
            if (count == 0) {
                sb.append(" {}, ");
            } else {
                sb.append(" {v").append(first).append(" .. v")
                  .append(first + count - 1).append("}, ");
            }
            int ref = u16At(d, insnsOff, pc + 1);
            if (op == 0x25) sb.append(typeRefText(dex, ref));
            else if (op == 0xfd) sb.append("call_site@").append(ref).append(" <未解析>");
            else sb.append(methodRefText(dex, ref));
            if (op == 0xfb) {
                sb.append(", proto@").append(u16At(d, insnsOff, pc + 3))
                  .append(" <未解析>");
            }
        } else if (op == 0x26 || op == 0x2b || op == 0x2c) {                // 31t payload 偏移
            int off = u16At(d, insnsOff, pc + 1) | (u16At(d, insnsOff, pc + 2) << 16);
            sb.append(" v").append(hi).append(", ").append(branchText(pc, off))
              .append(" ; payload");
        } else if (op == 0x29) {                                            // 20t goto/16
            sb.append(' ').append(branchText(pc, (short) u16At(d, insnsOff, pc + 1)));
        } else if (op == 0x2a) {                                            // 30t goto/32
            int off = u16At(d, insnsOff, pc + 1) | (u16At(d, insnsOff, pc + 2) << 16);
            sb.append(' ').append(branchText(pc, off));
        } else if (op >= 0x32 && op <= 0x37) {                              // 22t if-*
            sb.append(" v").append(a).append(", v").append(b).append(", ")
              .append(branchText(pc, (short) u16At(d, insnsOff, pc + 1)));
        } else if (op >= 0x38 && op <= 0x3d) {                              // 21t if-*z
            sb.append(" v").append(hi).append(", ")
              .append(branchText(pc, (short) u16At(d, insnsOff, pc + 1)));
        } else if (is23x(op)) {                                             // 23x
            int u2 = u16At(d, insnsOff, pc + 1);
            sb.append(" v").append(hi).append(", v").append(u2 & 0xff)
              .append(", v").append((u2 >>> 8) & 0xff);
        } else if (op >= 0xd0 && op <= 0xd7) {                              // 22s lit16
            sb.append(" v").append(a).append(", v").append(b).append(", #")
              .append((short) u16At(d, insnsOff, pc + 1));
        } else if (op >= 0xd8 && op <= 0xe2) {                              // 22b lit8
            int u2 = u16At(d, insnsOff, pc + 1);
            sb.append(" v").append(hi).append(", v").append(u2 & 0xff)
              .append(", #").append((byte) ((u2 >>> 8) & 0xff));
        } else if (op == 0xfe) {                                            // 21c method-handle
            sb.append(" v").append(hi).append(", method_handle@")
              .append(u16At(d, insnsOff, pc + 1)).append(" <未解析>");
        } else if (op == 0xff) {                                            // 21c method-type
            sb.append(" v").append(hi).append(", method_type@")
              .append(u16At(d, insnsOff, pc + 1)).append(" <未解析>");
        } else {
            sb.append(" ; 未覆盖格式，原始单元 0x").append(Integer.toHexString(unit));
        }
        return sb.toString();
    }

    private boolean is11x(int op) {
        return (op >= 0x0a && op <= 0x11) || op == 0x1d || op == 0x1e
                || op == 0x27;
    }

    private boolean is12x(int op) {
        // array-length (0x21) 是 12x：vA, vB 两个 4-bit 寄存器
        return op == 0x01 || op == 0x04 || op == 0x07 || op == 0x21
                || (op >= 0x7b && op <= 0x8f) || (op >= 0xb0 && op <= 0xcf);
    }

    private boolean is23x(int op) {
        return (op >= 0x2d && op <= 0x31) || (op >= 0x44 && op <= 0x51)
                || (op >= 0x90 && op <= 0xaf);
    }

    private String branchText(int pc, int offset) {
        return (offset >= 0 ? "+" : "") + offset + " ; -> @" + (pc + offset);
    }

    private String regList35c(byte[] d, int insnsOff, int pc, int unit) {
        int count = (unit >>> 8) & 0x0f;
        int g = (unit >>> 12) & 0x0f;
        int cdef = u16At(d, insnsOff, pc + 2);
        int[] regs = {cdef & 0x0f, (cdef >>> 4) & 0x0f,
                (cdef >>> 8) & 0x0f, (cdef >>> 12) & 0x0f, g};
        StringBuilder sb = new StringBuilder("{");
        for (int i = 0; i < count && i < 5; i++) {
            if (i > 0) sb.append(", ");
            sb.append('v').append(regs[i]);
        }
        return sb.append('}').toString();
    }

    private String stringRefText(DexFile dex, int idx) {
        try {
            return "\"" + escapeSmaliString(dex.string(idx)) + "\"";
        } catch (IllegalArgumentException e) {
            return "string@" + idx + " <索引越界>";
        }
    }

    private String typeRefText(DexFile dex, int idx) {
        try {
            return dex.typeDescriptor(idx);
        } catch (IllegalArgumentException e) {
            return "type@" + idx + " <索引越界>";
        }
    }

    private String fieldRefText(DexFile dex, int idx) {
        try {
            return dex.fieldFull(idx);
        } catch (IllegalArgumentException e) {
            return "field@" + idx + " <索引越界>";
        }
    }

    private String methodRefText(DexFile dex, int idx) {
        try {
            return dex.methodFull(idx);
        } catch (IllegalArgumentException e) {
            return "method@" + idx + " <索引越界>";
        }
    }

    private static String escapeSmaliString(String s) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20 || c == 0x7f) {
                        sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ 名称与工具

    static boolean isClassDescriptor(String s) {
        return s != null && s.length() >= 3 && s.charAt(0) == 'L'
                && s.charAt(s.length() - 1) == ';';
    }

    /** 数组描述符的元素类描述符；非数组/元素非类返回 null。 */
    static String arrayElementClass(String descriptor) {
        if (descriptor == null || !descriptor.startsWith("[")) return null;
        int i = 0;
        while (i < descriptor.length() && descriptor.charAt(i) == '[') i++;
        String elem = descriptor.substring(i);
        return isClassDescriptor(elem) ? elem : null;
    }

    /** 描述符原样返回；含 '/' 补 L...;；含 '.' 点分名转描述符；简单名原样（由调用方消歧）。 */
    public static String normalizeClassDescriptor(String className) {
        if (className == null || className.length() == 0) {
            throw new IllegalArgumentException("class name is empty");
        }
        if (isClassDescriptor(className)) return className;
        if (className.indexOf('/') >= 0) return "L" + className + ";";
        if (className.indexOf('.') >= 0) return "L" + className.replace('.', '/') + ";";
        return className;
    }

    /** 归一化并消歧简单名；不存在时返回归一化描述符（简单名不存在返回 "L<name>;"）。 */
    private String resolveClassDescriptor(String className) {
        String normalized = normalizeClassDescriptor(className);
        if (isClassDescriptor(normalized)) return normalized;
        List<String> matches = new ArrayList<String>();
        String suffix = "/" + normalized + ";";
        String exact = "L" + normalized + ";";
        for (String desc : classes.keySet()) {
            if (desc.endsWith(suffix) || desc.equals(exact)) matches.add(desc);
        }
        if (matches.size() > 1) {
            StringBuilder sb = new StringBuilder("ambiguous class name ")
                    .append(className).append(": ");
            for (int i = 0; i < matches.size() && i < 10; i++) {
                if (i > 0) sb.append(", ");
                sb.append(matches.get(i));
            }
            throw new IllegalArgumentException(sb.toString());
        }
        return matches.isEmpty() ? exact : matches.get(0);
    }

    private String requireKeyword(String keyword) {
        if (keyword == null || keyword.length() == 0) {
            throw new IllegalArgumentException("keyword is empty");
        }
        return keyword.toLowerCase(Locale.ROOT);
    }

    private String safeType(DexFile dex, int typeIdx) {
        try {
            return dex.typeDescriptor(typeIdx);
        } catch (IllegalArgumentException e) {
            return "type@" + typeIdx + " <索引越界>";
        }
    }

    private String safeString(DexFile dex, int idx) {
        try {
            return dex.string(idx);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static int u16At(byte[] d, int insnsOff, int pc) {
        return DexTools.u16(d, insnsOff + pc * 2);
    }

    private static int payloadWidth(byte[] d, int insnsOff, int insnsSize, int pc, int ident) {
        if (ident == 0x0100) {          // packed-switch: ident, size, first_key(2), targets
            if (pc + 2 > insnsSize) return -1;
            return 4 + u16At(d, insnsOff, pc + 1) * 2;
        } else if (ident == 0x0200) {   // sparse-switch: ident, size, keys, targets
            if (pc + 2 > insnsSize) return -1;
            return 2 + u16At(d, insnsOff, pc + 1) * 4;
        } else {                        // fill-array-data: ident, elem_width, size(2), data
            if (pc + 4 > insnsSize) return -1;
            int elemWidth = u16At(d, insnsOff, pc + 1);
            long size = DexTools.u32(d, insnsOff + (pc + 2) * 2);
            long width = 4 + (size * elemWidth + 1) / 2;
            return width > Integer.MAX_VALUE ? -1 : (int) width;
        }
    }

    // access flags：类/字段/方法共用位含义不同，分开渲染（DexTools 的为 private，此处独立实现）
    static String classAccessFlags(int flags) {
        StringBuilder sb = new StringBuilder();
        appendFlag(sb, flags, 0x0001, "public");
        appendFlag(sb, flags, 0x0002, "private");
        appendFlag(sb, flags, 0x0004, "protected");
        appendFlag(sb, flags, 0x0008, "static");
        appendFlag(sb, flags, 0x0010, "final");
        appendFlag(sb, flags, 0x0200, "interface");
        appendFlag(sb, flags, 0x0400, "abstract");
        appendFlag(sb, flags, 0x1000, "synthetic");
        appendFlag(sb, flags, 0x2000, "annotation");
        appendFlag(sb, flags, 0x4000, "enum");
        return sb.toString();
    }

    static String fieldAccessFlags(int flags) {
        StringBuilder sb = new StringBuilder();
        appendFlag(sb, flags, 0x0001, "public");
        appendFlag(sb, flags, 0x0002, "private");
        appendFlag(sb, flags, 0x0004, "protected");
        appendFlag(sb, flags, 0x0008, "static");
        appendFlag(sb, flags, 0x0010, "final");
        appendFlag(sb, flags, 0x0040, "volatile");
        appendFlag(sb, flags, 0x0080, "transient");
        appendFlag(sb, flags, 0x1000, "synthetic");
        appendFlag(sb, flags, 0x4000, "enum");
        return sb.toString();
    }

    static String methodAccessFlags(int flags) {
        StringBuilder sb = new StringBuilder();
        appendFlag(sb, flags, 0x0001, "public");
        appendFlag(sb, flags, 0x0002, "private");
        appendFlag(sb, flags, 0x0004, "protected");
        appendFlag(sb, flags, 0x0008, "static");
        appendFlag(sb, flags, 0x0010, "final");
        appendFlag(sb, flags, 0x0020, "synchronized");
        appendFlag(sb, flags, 0x0040, "bridge");
        appendFlag(sb, flags, 0x0080, "varargs");
        appendFlag(sb, flags, 0x0100, "native");
        appendFlag(sb, flags, 0x0400, "abstract");
        appendFlag(sb, flags, 0x0800, "strictfp");
        appendFlag(sb, flags, 0x1000, "synthetic");
        appendFlag(sb, flags, 0x10000, "constructor");
        appendFlag(sb, flags, 0x20000, "declared-synchronized");
        return sb.toString();
    }

    private static void appendFlag(StringBuilder sb, int flags, int bit, String name) {
        if ((flags & bit) == 0) return;
        if (sb.length() > 0) sb.append(' ');
        sb.append(name);
    }

    // ------------------------------------------------------------------ JSON 工具

    static String jsonStr(String s) {
        if (s == null) return "null";
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                case '\b': sb.append("\\b"); break;
                case '\f': sb.append("\\f"); break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        return sb.append('"').toString();
    }

    private static String jsonArray(List<String> items) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(jsonStr(items.get(i)));
        }
        return sb.append(']').toString();
    }

    // ------------------------------------------------------------------ opcode 表

    /** Dalvik 指令宽度（16-bit 单元数），下标为 opcode；未定义 opcode 宽度 1 以便继续扫描。 */
    private static final byte[] OPCODE_WIDTH = buildOpcodeWidths();
    private static final String[] OPCODE_NAME = buildOpcodeNames();

    private static byte[] buildOpcodeWidths() {
        byte[] w = new byte[256];
        for (int i = 0; i < 256; i++) w[i] = 1;
        int[] two = {0x02, 0x05, 0x08, 0x13, 0x15, 0x16, 0x19, 0x1a, 0x1c, 0x1f, 0x20,
                0x22, 0x23, 0x29,
                0x2d, 0x2e, 0x2f, 0x30, 0x31,
                0x32, 0x33, 0x34, 0x35, 0x36, 0x37, 0x38, 0x39, 0x3a, 0x3b, 0x3c, 0x3d,
                0x44, 0x45, 0x46, 0x47, 0x48, 0x49, 0x4a, 0x4b, 0x4c, 0x4d, 0x4e, 0x4f,
                0x50, 0x51,
                0x52, 0x53, 0x54, 0x55, 0x56, 0x57, 0x58, 0x59, 0x5a, 0x5b, 0x5c, 0x5d,
                0x5e, 0x5f,
                0x60, 0x61, 0x62, 0x63, 0x64, 0x65, 0x66, 0x67, 0x68, 0x69, 0x6a, 0x6b,
                0x6c, 0x6d,
                0x90, 0x91, 0x92, 0x93, 0x94, 0x95, 0x96, 0x97, 0x98, 0x99, 0x9a,
                0x9b, 0x9c, 0x9d, 0x9e, 0x9f, 0xa0, 0xa1, 0xa2, 0xa3, 0xa4, 0xa5,
                0xa6, 0xa7, 0xa8, 0xa9, 0xaa, 0xab, 0xac, 0xad, 0xae, 0xaf,
                0xd0, 0xd1, 0xd2, 0xd3, 0xd4, 0xd5, 0xd6, 0xd7,
                0xd8, 0xd9, 0xda, 0xdb, 0xdc, 0xdd, 0xde, 0xdf, 0xe0, 0xe1, 0xe2,
                0xfe, 0xff};
        for (int op : two) w[op] = 2;
        int[] three = {0x03, 0x06, 0x09, 0x14, 0x17, 0x1b, 0x24, 0x25, 0x26, 0x2a,
                0x2b, 0x2c,
                0x6e, 0x6f, 0x70, 0x71, 0x72, 0x74, 0x75, 0x76, 0x77, 0x78,
                0xfc, 0xfd};
        for (int op : three) w[op] = 3;
        w[0x18] = 5;   // const-wide
        w[0xfa] = 4;   // invoke-polymorphic
        w[0xfb] = 4;   // invoke-polymorphic/range
        return w;
    }

    private static String[] buildOpcodeNames() {
        String[] n = new String[256];
        String[] head = {
                "nop", "move", "move/from16", "move/16", "move-wide", "move-wide/from16",
                "move-wide/16", "move-object", "move-object/from16", "move-object/16",
                "move-result", "move-result-wide", "move-result-object", "move-exception",
                "return-void", "return", "return-wide", "return-object",
                "const/4", "const/16", "const", "const/high16", "const-wide/16",
                "const-wide/32", "const-wide", "const-wide/high16",
                "const-string", "const-string/jumbo", "const-class",
                "monitor-enter", "monitor-exit", "check-cast", "instance-of",
                "array-length", "new-instance", "new-array", "filled-new-array",
                "filled-new-array/range", "fill-array-data", "throw",
                "goto", "goto/16", "goto/32", "packed-switch", "sparse-switch",
                "cmpl-float", "cmpg-float", "cmpl-double", "cmpg-double", "cmp-long",
                "if-eq", "if-ne", "if-lt", "if-ge", "if-gt", "if-le",
                "if-eqz", "if-nez", "if-ltz", "if-gez", "if-gtz", "if-lez",
                null, null, null, null, null, null,   // 0x3e-0x43 未使用
                "aget", "aget-wide", "aget-object", "aget-boolean", "aget-byte",
                "aget-char", "aget-short", "aput", "aput-wide", "aput-object",
                "aput-boolean", "aput-byte", "aput-char", "aput-short",
                "iget", "iget-wide", "iget-object", "iget-boolean", "iget-byte",
                "iget-char", "iget-short", "iput", "iput-wide", "iput-object",
                "iput-boolean", "iput-byte", "iput-char", "iput-short",
                "sget", "sget-wide", "sget-object", "sget-boolean", "sget-byte",
                "sget-char", "sget-short", "sput", "sput-wide", "sput-object",
                "sput-boolean", "sput-byte", "sput-char", "sput-short",
                "invoke-virtual", "invoke-super", "invoke-direct", "invoke-static",
                "invoke-interface", null,
                "invoke-virtual/range", "invoke-super/range", "invoke-direct/range",
                "invoke-static/range", "invoke-interface/range", null, null,
                "neg-int", "not-int", "neg-long", "not-long", "neg-float",
                "neg-double", "int-to-long", "int-to-float", "int-to-double",
                "long-to-int", "long-to-float", "long-to-double",
                "float-to-int", "float-to-long", "float-to-double",
                "double-to-int", "double-to-long", "double-to-float",
                "int-to-byte", "int-to-char", "int-to-short"};
        System.arraycopy(head, 0, n, 0, head.length);
        String[] binary = {
                "add-int", "sub-int", "mul-int", "div-int", "rem-int", "and-int",
                "or-int", "xor-int", "shl-int", "shr-int", "ushr-int",
                "add-long", "sub-long", "mul-long", "div-long", "rem-long",
                "and-long", "or-long", "xor-long", "shl-long", "shr-long",
                "ushr-long", "add-float", "sub-float", "mul-float", "div-float",
                "rem-float", "add-double", "sub-double", "mul-double",
                "div-double", "rem-double"};
        for (int i = 0; i < binary.length; i++) {
            n[0x90 + i] = binary[i];
            n[0xb0 + i] = binary[i] + "/2addr";
        }
        String[] lit16 = {"add-int/lit16", "rsub-int", "mul-int/lit16", "div-int/lit16",
                "rem-int/lit16", "and-int/lit16", "or-int/lit16", "xor-int/lit16"};
        System.arraycopy(lit16, 0, n, 0xd0, lit16.length);
        String[] lit8 = {"add-int/lit8", "rsub-int/lit8", "mul-int/lit8", "div-int/lit8",
                "rem-int/lit8", "and-int/lit8", "or-int/lit8", "xor-int/lit8",
                "shl-int/lit8", "shr-int/lit8", "ushr-int/lit8"};
        System.arraycopy(lit8, 0, n, 0xd8, lit8.length);
        n[0xfa] = "invoke-polymorphic";
        n[0xfb] = "invoke-polymorphic/range";
        n[0xfc] = "invoke-custom";
        n[0xfd] = "invoke-custom/range";
        n[0xfe] = "const-method-handle";
        n[0xff] = "const-method-type";
        return n;
    }

    static String opcodeName(int op) {
        String name = OPCODE_NAME[op & 0xff];
        return name == null ? "unknown-0x" + Integer.toHexString(op & 0xff) : name;
    }

    // ------------------------------------------------------------------ 单 dex 解析

    private static class ClassData {
        List<Integer> fieldIdxs = new ArrayList<Integer>();
        List<Integer> fieldFlags = new ArrayList<Integer>();
        List<Integer> methodIdxs = new ArrayList<Integer>();
        List<Integer> methodFlags = new ArrayList<Integer>();
        List<Integer> codeOffs = new ArrayList<Integer>();
    }

    /**
     * 单个 dex 的 id 表视图。header/section 已由 DexTools.info 校验，这里只读偏移与计数；
     * 字符串解码复用 DexTools.decodeMutf8/readUleb128，带小缓存（超限整表清空，同 DexTools 口径）。
     */
    private static class DexFile {
        final int index;
        final byte[] data;
        final String version;
        final int stringCount, stringIdsOff;
        final int typeCount, typeIdsOff;
        final int protoCount, protoIdsOff;
        final int fieldCount, fieldIdsOff;
        final int methodCount, methodIdsOff;
        final int classCount, classDefsOff;
        private final Map<Integer, String> stringCache = new HashMap<Integer, String>();
        private static final int MAX_CACHED_STRINGS = 4096;

        DexFile(int index, byte[] data, DexTools.Info info) {
            this.index = index;
            this.data = data;
            this.version = info.version;
            stringCount = info.stringCount;
            stringIdsOff = sectionOff(data, 60, stringCount);
            typeCount = info.typeCount;
            typeIdsOff = sectionOff(data, 68, typeCount);
            protoCount = info.protoCount;
            protoIdsOff = sectionOff(data, 76, protoCount);
            fieldCount = info.fieldCount;
            fieldIdsOff = sectionOff(data, 84, fieldCount);
            methodCount = info.methodCount;
            methodIdsOff = sectionOff(data, 92, methodCount);
            classCount = info.classCount;
            classDefsOff = sectionOff(data, 100, classCount);
        }

        private static int sectionOff(byte[] data, int headerOff, int count) {
            return count == 0 ? 0 : (int) DexTools.u32(data, headerOff);
        }

        private void checkIdx(int idx, int count, String what) {
            if (idx < 0 || idx >= count) {
                throw new IllegalArgumentException(what + " index out of bounds: "
                        + idx + " count=" + count);
            }
        }

        String string(int idx) {
            checkIdx(idx, stringCount, "string");
            String cached = stringCache.get(idx);
            if (cached != null) return cached;
            long off = DexTools.u32(data, stringIdsOff + idx * 4);
            if (off <= 0 || off >= data.length) {
                throw new IllegalArgumentException("string_data offset out of bounds index="
                        + idx + " off=" + off);
            }
            int[] cur = {(int) off};
            DexTools.readUleb128(data, cur); // utf16 长度
            String s = DexTools.decodeMutf8(data, cur[0]);
            if (stringCache.size() >= MAX_CACHED_STRINGS) stringCache.clear();
            stringCache.put(idx, s);
            return s;
        }

        String typeDescriptor(int typeIdx) {
            checkIdx(typeIdx, typeCount, "type");
            return string((int) DexTools.u32(data, typeIdsOff + typeIdx * 4));
        }

        String protoSignature(int protoIdx) {
            checkIdx(protoIdx, protoCount, "proto");
            int protoOff = protoIdsOff + protoIdx * 12;
            int returnTypeIdx = (int) DexTools.u32(data, protoOff + 4);
            long paramsOff = DexTools.u32(data, protoOff + 8);
            StringBuilder sb = new StringBuilder("(");
            if (paramsOff != 0) {
                for (String param : typeList((int) paramsOff)) sb.append(param);
            }
            return sb.append(')').append(typeDescriptor(returnTypeIdx)).toString();
        }

        List<String> typeList(int off) {
            List<String> out = new ArrayList<String>();
            if (off <= 0 || off + 4 > data.length) {
                throw new IllegalArgumentException("type_list offset out of bounds: " + off);
            }
            long n = DexTools.u32(data, off);
            if (n > 0x10000 || off + 4 + n * 2 > data.length) {
                throw new IllegalArgumentException("type_list out of bounds: size=" + n);
            }
            for (int i = 0; i < n; i++) {
                out.add(typeDescriptor(DexTools.u16(data, off + 4 + i * 2)));
            }
            return out;
        }

        String fieldOwner(int fieldIdx) {
            checkIdx(fieldIdx, fieldCount, "field");
            return typeDescriptor(DexTools.u16(data, fieldIdsOff + fieldIdx * 8));
        }

        String fieldType(int fieldIdx) {
            checkIdx(fieldIdx, fieldCount, "field");
            return typeDescriptor(DexTools.u16(data, fieldIdsOff + fieldIdx * 8 + 2));
        }

        String fieldName(int fieldIdx) {
            checkIdx(fieldIdx, fieldCount, "field");
            return string((int) DexTools.u32(data, fieldIdsOff + fieldIdx * 8 + 4));
        }

        String fieldFull(int fieldIdx) {
            return fieldOwner(fieldIdx) + "->" + fieldName(fieldIdx)
                    + ":" + fieldType(fieldIdx);
        }

        String methodOwner(int methodIdx) {
            checkIdx(methodIdx, methodCount, "method");
            return typeDescriptor(DexTools.u16(data, methodIdsOff + methodIdx * 8));
        }

        String methodName(int methodIdx) {
            checkIdx(methodIdx, methodCount, "method");
            return string((int) DexTools.u32(data, methodIdsOff + methodIdx * 8 + 4));
        }

        String methodSignature(int methodIdx) {
            checkIdx(methodIdx, methodCount, "method");
            return protoSignature(DexTools.u16(data, methodIdsOff + methodIdx * 8 + 2));
        }

        String methodFull(int methodIdx) {
            return methodOwner(methodIdx) + "->" + methodName(methodIdx)
                    + methodSignature(methodIdx);
        }

        ClassData readClassData(int off) {
            if (off <= 0 || off >= data.length) {
                throw new IllegalArgumentException("class_data offset out of bounds: " + off);
            }
            int[] cur = {off};
            int staticFields = DexTools.readUleb128(data, cur);
            int instanceFields = DexTools.readUleb128(data, cur);
            int directMethods = DexTools.readUleb128(data, cur);
            int virtualMethods = DexTools.readUleb128(data, cur);
            if (staticFields > 0x100000 || instanceFields > 0x100000
                    || directMethods > 0x100000 || virtualMethods > 0x100000) {
                throw new IllegalArgumentException("class_data counts too large");
            }
            ClassData cd = new ClassData();
            int fieldIdx = 0;
            for (int i = 0; i < staticFields + instanceFields; i++) {
                if (i == staticFields) fieldIdx = 0;
                fieldIdx += DexTools.readUleb128(data, cur);
                int flags = DexTools.readUleb128(data, cur);
                checkIdx(fieldIdx, fieldCount, "field");
                cd.fieldIdxs.add(fieldIdx);
                cd.fieldFlags.add(flags);
            }
            int methodIdx = 0;
            for (int i = 0; i < directMethods + virtualMethods; i++) {
                if (i == directMethods) methodIdx = 0;
                methodIdx += DexTools.readUleb128(data, cur);
                int flags = DexTools.readUleb128(data, cur);
                int codeOff = DexTools.readUleb128(data, cur);
                checkIdx(methodIdx, methodCount, "method");
                cd.methodIdxs.add(methodIdx);
                cd.methodFlags.add(flags);
                cd.codeOffs.add(codeOff);
            }
            return cd;
        }
    }
}

package com.lvmancang.apkaistudio;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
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
 * <p>与 {@link DexTools} 的关系：DexTools 的内部 Dex 模型是 private 的且只吃
 * byte[]，本类在本文件内独立解析 id 表 / class_data / code_item，header/section
 * 校验与 DexTools.Dex.parse 同口径。只读，不修改 dex 内容。</p>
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
 * 字段），不让一个坏条目拖垮整个索引。</p>
 *
 * <p>大包索引（v4.4.0）：{@link #fromFiles} 走文件窗口源——RandomAccessFile
 * + 多窗 LRU 分段读（常驻上限 {@link #FILE_WINDOW_BYTES}×
 * {@link #FILE_WINDOW_COUNT}），不把整个 dex 读进堆；
 * 索引常驻的只有 id/类/方法/引用表本身。byte[] 构造保留（小 dex/补丁
 * 路径），传入数组被引用而非拷贝，调用方在索引存活期间不要修改它。
 * 文件源在索引存活期间保持打开（methodDetail 仍要随机读 code_item），
 * 不再使用时可 {@link #close()}；缓存淘汰不自动关，避免关掉仍在被
 * 并发查询使用的索引，文件描述符随对象回收释放。</p>
 */
public class DexIndex implements AutoCloseable {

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
            + "单独列在 structuralRefs，不混入代码引用。"
            + "每目标存储的 Ref 封顶 500 条、存储总量封顶 200000 条"
            + "（防大包索引常驻爆堆），"
            + "totalCodeRefs 为真实总数，超出封顶时 truncated=true。";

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
    /** 每 target 常驻存储 Ref 上限（v4.4.27）：真实总数另存计数表，
     *  超出只计数不存 Ref 对象，索引常驻内存与引用热度解耦。 */
    public static final int XREF_STORE_CAP = 500;
    /** xref 存储 Ref 总量上限（v5.0.1）：每 target 500 条封顶挡不住
     *  target 数量本身（大包几十万 target × Ref+字符串可常驻数百 MB，
     *  是 retained 堆主嫌疑）。总量超限只计数不存，totalCodeRefs
     *  仍真实、truncated 仍正确。 */
    public static final int XREF_TOTAL_STORE_CAP = 200000;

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
        public int definedCount;           // class_defs 定义次数（>1 重复定义）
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
        /** 已存储可取回条数（存储封顶后小于 totalCodeRefs）。 */
        public int storedRefs;
        /** 存储封顶未存：调大 limit 也取不回。 */
        public boolean storeTruncated;
        /** limit 截断：调大 limit 可多看（至多 storedRefs）。 */
        public boolean limitTruncated;
        /** v7.5.0 存储封顶后已按需重扫 code 真取回引用（非只计数）。 */
        public boolean rescanned;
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
        /** 结构化 try/catch（供 smali 导出 .catch/.catchall）；type=null 为 catch-all。 */
        public List<TryCatch> tryCatches = new ArrayList<TryCatch>();
        /** try/catch 是否完整解析（false 时导出须标 UNSUPPORTED，
         *  防部分丢失往返静默丢 try）。 */
        public boolean tryParseComplete = true;
        /** smali 风格反汇编行，形如 "0006: invoke-virtual {v0, v1}, Lcom/...;->work(I)I"。 */
        public List<String> disassembly = new ArrayList<String>();
        public List<String> warnings = new ArrayList<String>();
        public String disasmCoverage = DISASM_COVERAGE;
    }

    public static class TryCatch {
        public int startAddr;
        public int endAddr;      // exclusive
        public String type;      // null = catch-all
        public int handlerAddr;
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
    // 真实引用总数（不受 XREF_STORE_CAP 截断），与上面四表同键
    private final Map<String, Integer> classXrefCounts = new HashMap<String, Integer>();
    private final Map<String, Integer> methodXrefCounts = new HashMap<String, Integer>();
    private final Map<String, Integer> fieldXrefCounts = new HashMap<String, Integer>();
    private final Map<String, Integer> stringXrefCounts = new HashMap<String, Integer>();
    private int storedRefCount;
    private long stringPoolChars;

    /** 文件窗口源单窗大小（字节）。 */
    public static final int FILE_WINDOW_BYTES = 65536;
    /** 文件窗口源窗口数（LRU）：每 dex 常驻上限 = 两者乘积（1MB），
     *  与 dex 大小无关。单窗时 id 表/字符串区/code 区随机读互相
     *  逐出整窗重读，真实 dex 索引慢一个数量级，故多窗 LRU。 */
    public static final int FILE_WINDOW_COUNT = 16;

    public DexIndex(byte[]... dexBytes) {
        this(byteSources(dexBytes), true);
    }

    public DexIndex(List<byte[]> dexBytes) {
        this(byteSources(dexBytes), true);
    }

    // boolean 仅为与 List<byte[]> 构造区分擦除签名
    private DexIndex(List<Source> sources, boolean fromSources) {
        init(sources);
    }

    private static List<Source> byteSources(byte[]... dexBytes) {
        if (dexBytes == null || dexBytes.length == 0) {
            throw new IllegalArgumentException("no dex bytes");
        }
        List<Source> list = new ArrayList<Source>();
        for (byte[] b : dexBytes) {
            if (b == null) throw new IllegalArgumentException("no dex bytes");
            list.add(new BytesSource(b));
        }
        return list;
    }

    private static List<Source> byteSources(List<byte[]> dexBytes) {
        if (dexBytes == null || dexBytes.isEmpty()) {
            throw new IllegalArgumentException("no dex bytes");
        }
        List<Source> list = new ArrayList<Source>();
        for (byte[] b : dexBytes) {
            if (b == null) throw new IllegalArgumentException("no dex bytes");
            list.add(new BytesSource(b));
        }
        return list;
    }

    /**
     * 从文件建索引（大包路径）：每 dex 一个文件窗口源分段读，
     * 不整份进堆。文件在索引期间被原地改写时读到的内容可能新旧
     * 混合，调用方须像 dexIndexFor 那样前后核对内容哈希。
     * 打开失败抛 IOException；dex 畸形抛 IllegalArgumentException
     * （带 dex 序号），且已打开的文件源会被关闭不泄漏。
     */
    public static DexIndex fromFiles(List<File> files) throws IOException {
        if (files == null || files.isEmpty()) {
            throw new IllegalArgumentException("no dex files");
        }
        List<Source> sources = new ArrayList<Source>();
        try {
            for (File f : files) sources.add(new FileSource(f));
            return new DexIndex(sources, true);
        } catch (IOException e) {
            for (Source src : sources) src.close();
            throw e;
        } catch (RuntimeException e) {
            for (Source src : sources) src.close();
            throw e;
        }
    }

    public static DexIndex fromFile(File file) throws IOException {
        List<File> one = new ArrayList<File>();
        one.add(file);
        return fromFiles(one);
    }

    public static DexIndex of(byte[]... dexBytes) {
        return new DexIndex(dexBytes);
    }

    /** 第 i 个 dex 的数据源种类："file-window"（分段读）或 "bytes"。 */
    public String dexSourceKind(int dexIndex) {
        return dexes.get(dexIndex).src.kind();
    }

    /** 关闭文件窗口源（byte[] 源无操作）。关闭后 methodDetail 等随机读不可用。 */
    public void close() {
        for (DexFile dex : dexes) dex.src.close();
    }

    private void init(List<Source> sources) {
        for (int i = 0; i < sources.size(); i++) {
            DexFile dex;
            try {
                dex = new DexFile(i, sources.get(i));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("dex" + i + ": " + e.getMessage());
            }
            dexes.add(dex);
            stats.totalBytes += dex.length();
            stats.stringIds += dex.stringCount;
            stats.typeIds += dex.typeCount;
            stats.protoIds += dex.protoCount;
            stats.fieldIds += dex.fieldCount;
            stats.methodIds += dex.methodCount;
        }
        stats.dexCount = dexes.size();
        for (DexFile dex : dexes) indexIds(dex);
        for (DexFile dex : dexes) indexClassDefs(dex);
        for (DexFile dex : dexes) scanCode(dex);
        finishStats();
    }

    /** 大索引取消检查点：中断时抛 IllegalStateException，不缓存半成品。 */
    private static void checkInterrupted(int i) {
        if ((i & 0x1fff) == 0 && Thread.currentThread().isInterrupted()) {
            throw new IllegalStateException("dex index interrupted");
        }
    }

    // ------------------------------------------------------------------ 建索引

    private void indexIds(DexFile dex) {
        for (int i = 0; i < dex.stringCount; i++) {
            checkInterrupted(i);
            try {
                String s = dex.string(i);
                Integer c = stringPoolCount.get(s);
                if (c == null) stringPoolChars += s.length();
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
            checkInterrupted(ci);
            int defOff = dex.classDefsOff + ci * 32;
            String desc;
            try {
                desc = dex.typeDescriptor((int) dex.u32(defOff));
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
            entry.definedCount++;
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
                entry.accessFlags = (int) dex.u32(defOff + 4);
                entry.accessFlagsText = classAccessFlags(entry.accessFlags);
                int superIdx = (int) dex.u32(defOff + 8);
                entry.superclass = superIdx == -1 ? null : safeType(dex, superIdx);
                int interfacesOff = (int) dex.u32(defOff + 12);
                if (interfacesOff != 0) entry.interfaces = dex.typeList(interfacesOff);
                int sourceIdx = (int) dex.u32(defOff + 16);
                entry.sourceFile = sourceIdx == -1 ? null : safeString(dex, sourceIdx);
            }
            int classDataOff = (int) dex.u32(defOff + 24);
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

    /** v7.5.0 按需重扫收集器：只收指定 kind+key 的引用，封顶 cap。
     *  存储封顶（总量/单 target）曾使 codeRefs=2 stored=0 shown=0
     *  （checkTk 真机），引用明明在 code 里却取不回；查询时重扫
     *  真取回，不靠抬常驻上限爆堆。 */
    static final class RefCollector {
        final String kind;
        final java.util.Set<String> keys;
        final int cap;
        final List<Ref> refs = new ArrayList<Ref>();
        RefCollector(String kind, java.util.Set<String> keys, int cap) {
            this.kind = kind; this.keys = keys; this.cap = cap;
        }
        boolean full() { return refs.size() >= cap; }
        boolean wants(String k, String key) {
            return kind.equals(k) && keys.contains(key);
        }
    }

    private void scanCode(DexFile dex) { scanCode(dex, null); }

    private void scanCode(DexFile dex, RefCollector collector) {
        for (int ci = 0; ci < dex.classCount; ci++) {
            if (collector != null && collector.full()) return;
            checkInterrupted(ci);
            int defOff = dex.classDefsOff + ci * 32;
            int classDataOff = (int) dex.u32(defOff + 24);
            if (classDataOff == 0) continue;
            String fromClass;
            ClassData cd;
            try {
                fromClass = dex.typeDescriptor((int) dex.u32(defOff));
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
                scanMethod(dex, fromClass, fromMethod, codeOff, collector);
                if (collector != null && collector.full()) return;
            }
        }
    }

    private void scanMethod(DexFile dex, String fromClass,
                            String fromMethod, int codeOff,
                            RefCollector collector) {
        DexFile d = dex;
        if (codeOff < 0 || codeOff + 16 > d.length()) {
            if (collector == null) stats.skippedMalformedMethods++;
            return;
        }
        long insnsSizeL = d.u32(codeOff + 12);
        long insnsOffL = (long) codeOff + 16;
        if (insnsOffL + insnsSizeL * 2 > d.length()) {
            if (collector == null) stats.skippedMalformedMethods++;
            return;
        }
        int insnsOff = (int) insnsOffL;
        int insnsSize = (int) insnsSizeL;
        if (collector == null) stats.scannedMethods++;
        int pc = 0;
        while (pc < insnsSize) {
            int unit = d.u16(insnsOff + pc * 2);
            if (unit == 0x0100 || unit == 0x0200 || unit == 0x0300) {
                int width = payloadWidth(dex, insnsOff, insnsSize, pc, unit);
                if (width <= 0 || pc + width > insnsSize) {
                    if (collector == null) stats.skippedMalformedMethods++;
                    return;
                }
                pc += width;
                continue;
            }
            int op = unit & 0xff;
            int width = OPCODE_WIDTH[op];
            if (width <= 0 || pc + width > insnsSize) {
                if (collector == null) stats.skippedMalformedMethods++;
                return;
            }
            if (collector == null) stats.scannedInstructions++;
            extractRef(dex, fromClass, fromMethod, insnsOff, pc, op,
                    collector);
            if (collector != null && collector.full()) return;
            pc += width;
        }
    }

    private void extractRef(DexFile dex, String fromClass, String fromMethod,
                            int insnsOff, int pc, int op,
                            RefCollector collector) {
        DexFile d = dex;
        try {
            if (op == 0x1a) {                       // const-string
                addRef(stringXrefs, stringXrefCounts, dex.string(u16At(dex, insnsOff, pc + 1)),
                        dex, fromClass, fromMethod, pc, op, "string", null, null, collector);
            } else if (op == 0x1b) {                // const-string/jumbo
                int idx = u16At(dex, insnsOff, pc + 1) | (u16At(dex, insnsOff, pc + 2) << 16);
                addRef(stringXrefs, stringXrefCounts, dex.string(idx),
                        dex, fromClass, fromMethod, pc, op, "string", null, null, collector);
            } else if (op == 0x1c || op == 0x1f || op == 0x22
                    || op == 0x20 || op == 0x23 || op == 0x24 || op == 0x25) {
                // const-class/check-cast/new-instance(21c) instance-of/new-array(22c)
                // filled-new-array(35c)/range(3rc)：引用单元都在 pc+1
                String type = dex.typeDescriptor(u16At(dex, insnsOff, pc + 1));
                addRef(classXrefs, classXrefCounts, type, dex, fromClass, fromMethod, pc, op, "class", type, null, collector);
                String elem = arrayElementClass(type);
                if (elem != null && !elem.equals(type)) {
                    addRef(classXrefs, classXrefCounts, elem, dex, fromClass, fromMethod, pc, op,
                            "class", elem, type, collector);
                }
            } else if (op >= 0x52 && op <= 0x6d) {  // iget/iput/sget/sput 全族
                int fieldIdx = u16At(dex, insnsOff, pc + 1);
                String full = dex.fieldFull(fieldIdx);
                addRef(fieldXrefs, fieldXrefCounts, full, dex, fromClass, fromMethod, pc, op, "field", full, null, collector);
                String owner = dex.fieldOwner(fieldIdx);
                addRef(classXrefs, classXrefCounts, owner, dex, fromClass, fromMethod, pc, op,
                        "class", owner, full, collector);
            } else if ((op >= 0x6e && op <= 0x72) || (op >= 0x74 && op <= 0x78)
                    || op == 0xfa || op == 0xfb) {  // invoke 全族 + polymorphic
                int methodIdx = u16At(dex, insnsOff, pc + 1);
                String full = dex.methodFull(methodIdx);
                addRef(methodXrefs, methodXrefCounts, full, dex, fromClass, fromMethod, pc, op,
                        "method", full, null, collector);
                String owner = dex.methodOwner(methodIdx);
                addRef(classXrefs, classXrefCounts, owner, dex, fromClass, fromMethod, pc, op,
                        "class", owner, full, collector);
            } else if (op == 0xfc || op == 0xfd) {  // invoke-custom(/range)
                if (collector == null) stats.invokeCustomRefs++;
            } else if (op == 0xfe || op == 0xff) {  // const-method-handle/type
                if (collector == null) stats.methodHandleTypeRefs++;
            } else {
                return;
            }
            if (collector == null) stats.codeRefs++;
        } catch (IllegalArgumentException e) {
            if (collector == null) stats.malformedCodeRefs++;
        }
    }

    private void addRef(Map<String, List<Ref>> map,
                        Map<String, Integer> counts, String key, DexFile dex,
                        String fromClass, String fromMethod, int pc, int op,
                        String kind, String target, String via,
                        RefCollector collector) {
        if (collector != null) {
            // 重扫模式：不计数不常驻，只真收集命中的引用
            if (!collector.wants(kind, key) || collector.full()) return;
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
            collector.refs.add(r);
            return;
        }
        Integer c = counts.get(key);
        counts.put(key, Integer.valueOf(c == null ? 1 : c.intValue() + 1));
        List<Ref> list = map.get(key);
        if (list == null) {
            list = new ArrayList<Ref>();
            map.put(key, list);
        }
        if (list.size() >= XREF_STORE_CAP
                || storedRefCount >= XREF_TOTAL_STORE_CAP)
            return; // 只计数，不再存 Ref（单 target/总量双封顶）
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
        list.add(r);
        storedRefCount++;
    }

    /** 常驻估算字节（粗估，供缓存保留决策）：字符串池字符+各表条目
     *  +存储 Ref。只用于封顶判断，不冒充精确堆占用。 */
    public long estimatedRetainedBytes() {
        long est = stringPoolChars * 2L
                + (long) stringPoolCount.size() * 64L
                + (long) classes.size() * 256L
                + (long) methods.size() * 256L
                + (long) fields.size() * 256L
                + (long) distinctTypes.size() * 80L
                + (long) storedRefCount * 192L
                + (long) dexes.size() * 1024L * 1024L;
        return est;
    }
    public int storedRefCount() { return storedRefCount; }
    /** v5.6.0 已存方法调用边（fromMethod -> target，带 dex/pc/opcode
     * 证据）。存储封顶时不完整，调用方须结合 stats.codeRefs 明示。 */
    public List<Ref> callEdges() {
        List<Ref> out = new ArrayList<Ref>();
        for (List<Ref> refs : methodXrefs.values()) out.addAll(refs);
        return out;
    }

    private static int xrefCount(Map<String, Integer> counts, String key) {
        Integer c = counts.get(key);
        return c == null ? 0 : c.intValue();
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

    /** 跨 dex 去重后的字符串池（统一搜索用）。 */
    public List<String> strings() {
        return new ArrayList<String>(stringPoolCount.keySet());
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
              .append(" bytes=").append(dex.length())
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
              .append(",\"bytes\":").append(dex.length())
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
            if (containsIgnoreCase(e.descriptor, kw)) {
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
            if (containsIgnoreCase(e.full, kw)) {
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
            if (containsIgnoreCase(e.full, kw)) {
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
            if (containsIgnoreCase(s, kw)) {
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
        fillRefs(r, classXrefs.get(desc), xrefCount(classXrefCounts, desc), limit);
        rescanIfStoreTruncated(r, "class", keySet(desc), limit,
                classXrefs, desc);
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
        int totalRefs = 0;
        for (MethodEntry m : matched) {
            if (m.defined) r.defined = true;
            totalRefs += xrefCount(methodXrefCounts, m.full);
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
        fillRefs(r, all, totalRefs, limit);
        java.util.Set<String> mkeys = new java.util.HashSet<String>();
        for (MethodEntry m : matched) mkeys.add(m.full);
        rescanIfStoreTruncated(r, "method", mkeys, limit, methodXrefs,
                matched.size() == 1 ? matched.get(0).full : null);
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
        int totalRefs = 0;
        for (FieldEntry f : matched) {
            if (f.defined) r.defined = true;
            totalRefs += xrefCount(fieldXrefCounts, f.full);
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
        fillRefs(r, all, totalRefs, limit);
        java.util.Set<String> fkeys = new java.util.HashSet<String>();
        for (FieldEntry f : matched) fkeys.add(f.full);
        rescanIfStoreTruncated(r, "field", fkeys, limit, fieldXrefs,
                matched.size() == 1 ? matched.get(0).full : null);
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
        fillRefs(r, stringXrefs.get(exactString),
                xrefCount(stringXrefCounts, exactString), limit);
        rescanIfStoreTruncated(r, "string", keySet(exactString), limit,
                stringXrefs, exactString);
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
          .append(" stored=").append(r.storedRefs)
          .append(" shown=").append(r.codeRefs.size()).append('\n');
        for (Ref ref : r.codeRefs) sb.append("  ").append(ref).append('\n');
        if (r.rescanned && !r.storeTruncated)
          sb.append("  ... (存储封顶已按需重扫 code 真取回 ")
            .append(r.codeRefs.size()).append(" 条，共 ")
            .append(r.totalCodeRefs)
            .append(" 条；调大 limit 可多取，封顶 1000)\n");
        if (r.storeTruncated)
          sb.append("  ... (存储封顶：共 ").append(r.totalCodeRefs)
            .append(" 条引用只存了 ").append(r.storedRefs)
            .append(" 条，已按需重扫仍未取回其余（code 畸形/不可达），")
            .append("调大 limit 也取不回；收窄查询目标或用 dex_search 定位)\n");
        if (r.limitTruncated)
          sb.append("  ... (limit 截断：已存 ").append(r.storedRefs)
            .append(" 条只显示 ").append(r.codeRefs.size())
            .append(" 条，调大 limit 可多看（封顶 1000，")
            .append("存储封顶部分会按需重扫取回）)\n");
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

    /** 大小写不敏感包含，无整串 toLowerCase 拷贝（v4.4.27 防搜索爆堆）。
     *  kwLower 须已小写。 */
    static boolean containsIgnoreCase(String text, String kwLower) {
        if (text == null || kwLower == null) return false;
        int n = text.length(), m = kwLower.length();
        if (m == 0) return true;
        if (m > n) return false;
        for (int i = 0; i <= n - m; i++)
            if (text.regionMatches(true, i, kwLower, 0, m)) return true;
        return false;
    }

    private void fillRefs(XrefResult r, List<Ref> refs, int total,
                          int limit) {
        if (limit <= 0) limit = DEFAULT_XREF_LIMIT;
        limit = Math.min(1000, limit);
        r.totalCodeRefs = total;
        r.storedRefs = refs == null ? 0 : refs.size();
        r.storeTruncated = total > r.storedRefs;
        if (refs == null || refs.isEmpty()) {
            r.truncated = total > 0;
            r.limitTruncated = false;
            return;
        }
        int n = Math.min(limit, refs.size());
        r.codeRefs.addAll(refs.subList(0, n));
        r.limitTruncated = r.storedRefs > n;
        r.truncated = total > n;
    }

    /** v7.5.0 按需重扫全部 dex code，真取回指定 kind+keys 的引用
     *  （至多 cap 条）。存储封顶时查询走这里，不再 shown=0。 */
    List<Ref> rescanRefs(String kind, java.util.Set<String> keys, int cap) {
        RefCollector c = new RefCollector(kind, keys,
                Math.max(1, Math.min(1000, cap)));
        for (DexFile dex : dexes) {
            scanCode(dex, c);
            if (c.full()) break;
        }
        sortRefs(c.refs);
        return c.refs;
    }

    /** fillRefs 后若存储封顶未存够，立即重扫取回至 limit 条；
     *  完整取回（collected==total 且单 key）回存索引，后续查询
     *  直接命中。重扫仍不足（如畸形 code）保留 storeTruncated
     *  明示，不假报取回。 */
    private void rescanIfStoreTruncated(XrefResult r, String kind,
            java.util.Set<String> keys, int limit,
            Map<String, List<Ref>> storeMap, String singleKey) {
        if (!r.storeTruncated || r.totalCodeRefs <= 0) return;
        int lim = limit <= 0 ? DEFAULT_XREF_LIMIT
                : Math.min(1000, limit);
        List<Ref> got = rescanRefs(kind, keys, lim);
        r.rescanned = true;
        if (got.size() <= r.codeRefs.size()) return;
        r.codeRefs.clear();
        r.codeRefs.addAll(got);
        r.storedRefs = Math.max(r.storedRefs, got.size());
        if (got.size() >= Math.min(lim, r.totalCodeRefs)) {
            r.storeTruncated = false;
            r.limitTruncated = r.totalCodeRefs > got.size();
            r.truncated = r.limitTruncated;
            if (storeMap != null && singleKey != null
                    && got.size() == r.totalCodeRefs) {
                List<Ref> old = storeMap.get(singleKey);
                storedRefCount += got.size()
                        - (old == null ? 0 : old.size());
                storeMap.put(singleKey, new ArrayList<Ref>(got));
            }
        }
    }

    private static java.util.Set<String> keySet(String... keys) {
        java.util.Set<String> s = new java.util.HashSet<String>();
        for (String k : keys) if (k != null) s.add(k);
        return s;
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
                if (m.owner.equals(owner) && m.name.equals(rest)) {
                    out.add(m);
                    if (out.size() >= 50) break; // 巨方法列表封顶(v4.4.28)
                }
            }
        } else {
            for (MethodEntry m : methods.values()) {
                if (m.name.equals(target)) {
                    out.add(m);
                    if (out.size() >= 50) break; // 巨方法列表封顶(v4.4.28)
                }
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
                if (f.owner.equals(owner) && f.name.equals(rest)) {
                    out.add(f);
                    if (out.size() >= 50) break;
                }
            }
        } else {
            for (FieldEntry f : fields.values()) {
                if (f.name.equals(target)) {
                    out.add(f);
                    if (out.size() >= 50) break;
                }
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
            StringBuilder sb = new StringBuilder("ambiguous method ").append(target)
                    .append(matched.size() >= 50 ? " (at least 50 candidates, capped): " : ": ");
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
        DexFile data = dex;
        int codeOff = entry.codeOff;
        if (codeOff < 0 || codeOff + 16 > data.length()) {
            d.warnings.add("code_item offset out of bounds: " + codeOff);
            return d;
        }
        d.registersSize = data.u16(codeOff);
        d.insSize = data.u16(codeOff + 2);
        d.outsSize = data.u16(codeOff + 4);
        d.triesSize = data.u16(codeOff + 6);
        d.debugInfoOff = (int) data.u32(codeOff + 8);
        long insnsSizeL = data.u32(codeOff + 12);
        if ((long) codeOff + 16 + insnsSizeL * 2 > data.length()) {
            d.warnings.add("insns out of bounds: insnsSize=" + insnsSizeL);
            return d;
        }
        d.hasCode = true;
        d.insnsSize = (int) insnsSizeL;
        int warnBefore = d.warnings.size();
        d.handlers = parseHandlers(dex, codeOff, d.insnsSize, d.triesSize, d.warnings, d.tryCatches);
        d.tryParseComplete = d.triesSize == 0
                || (d.warnings.size() == warnBefore
                    && !d.tryCatches.isEmpty());
        d.disassembly = disassemble(dex, codeOff + 16, d.insnsSize);
        return d;
    }

    public String methodDetailText(String target) {
        return methodDetailTextCapped(target, Integer.MAX_VALUE);
    }

    /** 方法详情文本封顶（v4.4.27）：反汇编逐行边拼边封顶，超限明示
     *  已显示/总行数，不先全量生成巨型字符串再截断。 */
    public String methodDetailTextCapped(String target, int maxChars) {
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
            int shownLines = 0;
            for (String line : d.disassembly) {
                if (sb.length() + line.length() + 3 > maxChars) break;
                sb.append("  ").append(line).append('\n');
                shownLines++;
            }
            if (shownLines < d.disassembly.size())
                sb.append("... (反汇编已截断：显示 ").append(shownLines)
                  .append('/').append(d.disassembly.size())
                  .append(" 行，字符上限 ").append(maxChars)
                  .append("；大方法请分段查看)\n");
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
                                       int triesSize, List<String> warnings,
                                       List<TryCatch> structured) {
        List<String> out = new ArrayList<String>();
        if (triesSize == 0) return out;
        DexFile data = dex;
        int triesOff = codeOff + 16 + insnsSize * 2 + (insnsSize % 2 != 0 ? 2 : 0);
        int handlersOff = triesOff + triesSize * 8;
        if (handlersOff > data.length()) {
            warnings.add("tries out of bounds: triesOff=" + triesOff + " tries=" + triesSize);
            return out;
        }
        // 先解 handler list，建 handler_off -> 描述 映射
        Map<Integer, String> handlerByOff = new HashMap<Integer, String>();
        Map<Integer, List<TryCatch>> pairsByOff = new HashMap<Integer, List<TryCatch>>();
        try {
            int[] cur = {handlersOff};
            int listSize = data.src.readUleb128(cur);
            for (int i = 0; i < listSize; i++) {
                int handlerOff = cur[0] - handlersOff;
                int size = readSleb128(data.src, cur);
                StringBuilder hb = new StringBuilder();
                List<TryCatch> pairList = new ArrayList<TryCatch>();
                if (size == Integer.MIN_VALUE)
                    throw new IllegalArgumentException(
                            "catch handler size is Integer.MIN_VALUE");
                int pairs = Math.abs(size);
                for (int p = 0; p < pairs; p++) {
                    int typeIdx = data.src.readUleb128(cur);
                    int addr = data.src.readUleb128(cur);
                    if (hb.length() > 0) hb.append("; ");
                    hb.append("catch ").append(safeType(dex, typeIdx))
                      .append(" -> @").append(addr);
                    TryCatch tc = new TryCatch();
                    tc.type = safeType(dex, typeIdx);
                    tc.handlerAddr = addr;
                    pairList.add(tc);
                }
                if (size <= 0) {
                    int addr = data.src.readUleb128(cur);
                    if (hb.length() > 0) hb.append("; ");
                    hb.append("catch-all -> @").append(addr);
                    TryCatch tc = new TryCatch();
                    tc.type = null;
                    tc.handlerAddr = addr;
                    pairList.add(tc);
                }
                handlerByOff.put(handlerOff, hb.toString());
                pairsByOff.put(handlerOff, pairList);
            }
        } catch (IllegalArgumentException e) {
            warnings.add("catch handler list malformed: " + e.getMessage());
        }
        for (int i = 0; i < triesSize; i++) {
            int at = triesOff + i * 8;
            long start = data.u32(at);
            int count = data.u16(at + 4);
            int handlerOff = data.u16(at + 6);
            String handler = handlerByOff.get(handlerOff);
            List<TryCatch> pairList = pairsByOff.get(handlerOff);
            if (pairList == null)
                warnings.add("try handler_off unresolved: " + handlerOff
                        + " at try " + i);
            if (start >= insnsSize || start + count > insnsSize
                    || count <= 0)
                warnings.add("try range invalid: " + start + ".."
                        + (start + count) + " insns=" + insnsSize);
            if (pairList != null) {
                for (TryCatch src : pairList) {
                    TryCatch tc = new TryCatch();
                    tc.startAddr = (int) start;
                    tc.endAddr = (int) (start + count);
                    tc.type = src.type;
                    tc.handlerAddr = src.handlerAddr;
                    structured.add(tc);
                }
            }
            out.add("try @" + start + ".." + (start + count)
                    + " " + (handler == null
                            ? "handlerOff=" + handlerOff + " <unresolved>"
                            : handler));
        }
        return out;
    }

    private static int readSleb128(Source data, int[] cur) {
        int result = 0;
        int shift = 0;
        for (int n = 0; n < 5; n++) {
            if (cur[0] >= data.length()) throw new IllegalArgumentException("sleb128 out of bounds");
            int b = data.u8(cur[0]++);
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
        DexFile d = dex;
        int pc = 0;
        while (pc < insnsSize) {
            int unit = d.u16(insnsOff + pc * 2);
            String prefix = String.format(Locale.ROOT, "%04x: ", pc);
            if (unit == 0x0100 || unit == 0x0200 || unit == 0x0300) {
                int width = payloadWidth(dex, insnsOff, insnsSize, pc, unit);
                if (width <= 0 || pc + width > insnsSize) {
                    out.add(prefix + "payload 0x" + Integer.toHexString(unit)
                            + " <truncated/malformed payload>");
                    break;
                }
                out.add(prefix + payloadText(dex, insnsOff, pc, unit)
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

    private String payloadText(DexFile dex, int insnsOff, int pc, int ident) {
        if (ident == 0x0100) {
            int size = u16At(dex, insnsOff, pc + 1);
            int firstKey = u16At(dex, insnsOff, pc + 2) | (u16At(dex, insnsOff, pc + 3) << 16);
            return "packed-switch-payload size=" + size + " first_key=" + firstKey;
        }
        if (ident == 0x0200) {
            return "sparse-switch-payload size=" + u16At(dex, insnsOff, pc + 1);
        }
        int elemWidth = u16At(dex, insnsOff, pc + 1);
        long size = dex.u32(insnsOff + (pc + 2) * 2);
        return "fill-array-data-payload element_width=" + elemWidth + " size=" + size;
    }

    private String disasmOne(DexFile dex, int insnsOff, int pc, int op, int unit) {
        DexFile d = dex;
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
            sb.append(" v").append(hi).append(", v").append(u16At(dex, insnsOff, pc + 1));
        } else if (op == 0x03 || op == 0x06 || op == 0x09) {                // 32x
            sb.append(" v").append(u16At(dex, insnsOff, pc + 1))
              .append(", v").append(u16At(dex, insnsOff, pc + 2));
        } else if (op == 0x13 || op == 0x16) {                              // 21s
            sb.append(" v").append(hi).append(", #")
              .append((short) u16At(dex, insnsOff, pc + 1));
        } else if (op == 0x14 || op == 0x17) {                              // 31i
            int v = u16At(dex, insnsOff, pc + 1) | (u16At(dex, insnsOff, pc + 2) << 16);
            sb.append(" v").append(hi).append(", #").append(v);
        } else if (op == 0x15) {                                            // 21h const/high16
            int v = u16At(dex, insnsOff, pc + 1) << 16;
            sb.append(" v").append(hi).append(", #").append(v)
              .append(" ; 0x").append(Integer.toHexString(v));
        } else if (op == 0x19) {                                            // 21h const-wide/high16
            long v = (long) u16At(dex, insnsOff, pc + 1) << 48;
            sb.append(" v").append(hi).append(", #").append(v)
              .append(" ; 0x").append(Long.toHexString(v));
        } else if (op == 0x18) {                                            // 51l const-wide
            long v = 0;
            for (int i = 3; i >= 0; i--) {
                v = (v << 16) | u16At(dex, insnsOff, pc + 1 + i);
            }
            sb.append(" v").append(hi).append(", #").append(v)
              .append(" ; 0x").append(Long.toHexString(v));
        } else if (op == 0x1a) {                                            // 21c string
            sb.append(" v").append(hi).append(", ")
              .append(stringRefText(dex, u16At(dex, insnsOff, pc + 1)));
        } else if (op == 0x1b) {                                            // 31c string/jumbo
            int idx = u16At(dex, insnsOff, pc + 1) | (u16At(dex, insnsOff, pc + 2) << 16);
            sb.append(" v").append(hi).append(", ").append(stringRefText(dex, idx));
        } else if (op == 0x1c || op == 0x1f || op == 0x22) {                // 21c type
            sb.append(" v").append(hi).append(", ")
              .append(typeRefText(dex, u16At(dex, insnsOff, pc + 1)));
        } else if (op == 0x20 || op == 0x23) {                              // 22c type
            sb.append(" v").append(a).append(", v").append(b).append(", ")
              .append(typeRefText(dex, u16At(dex, insnsOff, pc + 1)));
        } else if (op >= 0x52 && op <= 0x5f) {                              // 22c field
            sb.append(" v").append(a).append(", v").append(b).append(", ")
              .append(fieldRefText(dex, u16At(dex, insnsOff, pc + 1)));
        } else if (op >= 0x60 && op <= 0x6d) {                              // 21c field
            sb.append(" v").append(hi).append(", ")
              .append(fieldRefText(dex, u16At(dex, insnsOff, pc + 1)));
        } else if (op == 0x24 || (op >= 0x6e && op <= 0x72) || op == 0xfa
                || op == 0xfc) {                                           // 35c / 45cc
            sb.append(' ').append(regList35c(dex, insnsOff, pc, unit)).append(", ");
            int ref = u16At(dex, insnsOff, pc + 1);
            if (op == 0x24) sb.append(typeRefText(dex, ref));
            else if (op == 0xfc) sb.append("call_site@").append(ref).append(" <未解析>");
            else sb.append(methodRefText(dex, ref));
            if (op == 0xfa) {
                sb.append(", proto@").append(u16At(dex, insnsOff, pc + 3))
                  .append(" <未解析>");
            }
            if (((unit >>> 12) & 0x0f) > 5) {
                // 35c 寄存器数 nibble（高 nibble）>5 是畸形编码：标未解析，
                // 不能截断成 5 个寄存器导出成看似合法的指令
                sb.append(" <未解析: register count ")
                  .append((unit >>> 12) & 0x0f).append(" > 5>");
            }
        } else if (op == 0x25 || (op >= 0x74 && op <= 0x78) || op == 0xfb
                || op == 0xfd) {                                           // 3rc / 4rcc
            int count = hi;
            int first = u16At(dex, insnsOff, pc + 2);
            if (count == 0) {
                sb.append(" {}, ");
            } else {
                sb.append(" {v").append(first).append(" .. v")
                  .append(first + count - 1).append("}, ");
            }
            int ref = u16At(dex, insnsOff, pc + 1);
            if (op == 0x25) sb.append(typeRefText(dex, ref));
            else if (op == 0xfd) sb.append("call_site@").append(ref).append(" <未解析>");
            else sb.append(methodRefText(dex, ref));
            if (op == 0xfb) {
                sb.append(", proto@").append(u16At(dex, insnsOff, pc + 3))
                  .append(" <未解析>");
            }
        } else if (op == 0x26 || op == 0x2b || op == 0x2c) {                // 31t payload 偏移
            int off = u16At(dex, insnsOff, pc + 1) | (u16At(dex, insnsOff, pc + 2) << 16);
            sb.append(" v").append(hi).append(", ").append(branchText(pc, off))
              .append(" ; payload");
        } else if (op == 0x29) {                                            // 20t goto/16
            sb.append(' ').append(branchText(pc, (short) u16At(dex, insnsOff, pc + 1)));
        } else if (op == 0x2a) {                                            // 30t goto/32
            int off = u16At(dex, insnsOff, pc + 1) | (u16At(dex, insnsOff, pc + 2) << 16);
            sb.append(' ').append(branchText(pc, off));
        } else if (op >= 0x32 && op <= 0x37) {                              // 22t if-*
            sb.append(" v").append(a).append(", v").append(b).append(", ")
              .append(branchText(pc, (short) u16At(dex, insnsOff, pc + 1)));
        } else if (op >= 0x38 && op <= 0x3d) {                              // 21t if-*z
            sb.append(" v").append(hi).append(", ")
              .append(branchText(pc, (short) u16At(dex, insnsOff, pc + 1)));
        } else if (is23x(op)) {                                             // 23x
            int u2 = u16At(dex, insnsOff, pc + 1);
            sb.append(" v").append(hi).append(", v").append(u2 & 0xff)
              .append(", v").append((u2 >>> 8) & 0xff);
        } else if (op >= 0xd0 && op <= 0xd7) {                              // 22s lit16
            sb.append(" v").append(a).append(", v").append(b).append(", #")
              .append((short) u16At(dex, insnsOff, pc + 1));
        } else if (op >= 0xd8 && op <= 0xe2) {                              // 22b lit8
            int u2 = u16At(dex, insnsOff, pc + 1);
            sb.append(" v").append(hi).append(", v").append(u2 & 0xff)
              .append(", #").append((byte) ((u2 >>> 8) & 0xff));
        } else if (op == 0xfe) {                                            // 21c method-handle
            sb.append(" v").append(hi).append(", method_handle@")
              .append(u16At(dex, insnsOff, pc + 1)).append(" <未解析>");
        } else if (op == 0xff) {                                            // 21c method-type
            sb.append(" v").append(hi).append(", method_type@")
              .append(u16At(dex, insnsOff, pc + 1)).append(" <未解析>");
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

    private String regList35c(DexFile dex, int insnsOff, int pc, int unit) {
        // 35c/45cc 编码 A|G|op：第二字节高 nibble 是寄存器数 A，
        // 低 nibble 是第 5 个寄存器 G。读反会把真实 dex 的
        // invoke-direct {p0}（unit 0x1070）导出成 {}（v4.4.0 修复，
        // 合成测试曾用同一错误口径构造故未测出）。
        int count = (unit >>> 12) & 0x0f;
        int g = (unit >>> 8) & 0x0f;
        int cdef = u16At(dex, insnsOff, pc + 2);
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

    private static int u16At(DexFile dex, int insnsOff, int pc) {
        return dex.u16(insnsOff + pc * 2);
    }

    private static int payloadWidth(DexFile dex, int insnsOff, int insnsSize, int pc, int ident) {
        if (ident == 0x0100) {          // packed-switch: ident, size, first_key(2), targets
            if (pc + 2 > insnsSize) return -1;
            return 4 + u16At(dex, insnsOff, pc + 1) * 2;
        } else if (ident == 0x0200) {   // sparse-switch: ident, size, keys, targets
            if (pc + 2 > insnsSize) return -1;
            return 2 + u16At(dex, insnsOff, pc + 1) * 4;
        } else {                        // fill-array-data: ident, elem_width, size(2), data
            if (pc + 4 > insnsSize) return -1;
            int elemWidth = u16At(dex, insnsOff, pc + 1);
            long size = dex.u32(insnsOff + (pc + 2) * 2);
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
     * dex 字节源：byte[]（小 dex/补丁路径）或文件窗口（大包分段读）。
     * 随机读 u8/u16/u32 + uleb128/MUTF-8 解码（与 DexTools 同口径、
     * 同错误文案）；越界抛 IllegalArgumentException，文件 IO 失败抛
     * IllegalStateException（不冒充畸形被索引跳过计数吞掉）。
     */
    private abstract static class Source {
        abstract long length();
        abstract int u8(long off);
        abstract String kind();
        void close() {}

        int u16(long off) {
            if (off < 0 || off + 2 > length())
                throw new IllegalArgumentException("u16 out of bounds at " + off);
            return u8(off) | (u8(off + 1) << 8);
        }

        long u32(long off) {
            if (off < 0 || off + 4 > length())
                throw new IllegalArgumentException("u32 out of bounds at " + off);
            return (long) u8(off) | ((long) u8(off + 1) << 8)
                    | ((long) u8(off + 2) << 16) | ((long) u8(off + 3) << 24);
        }

        int readUleb128(int[] cur) {
            long result = 0;
            int shift = 0;
            for (int n = 0; n < 5; n++) {
                if (cur[0] >= length())
                    throw new IllegalArgumentException("uleb128 out of bounds");
                int b = u8(cur[0]++);
                result |= (long) (b & 0x7f) << shift;
                if ((b & 0x80) == 0) {
                    if (result > Integer.MAX_VALUE)
                        throw new IllegalArgumentException("uleb128 too large");
                    return (int) result;
                }
                shift += 7;
            }
            throw new IllegalArgumentException("uleb128 too long");
        }

        /** MUTF-8 解码（与 DexTools.decodeMutf8 同口径）。 */
        String decodeMutf8(int off) {
            StringBuilder sb = new StringBuilder();
            int i = off;
            while (true) {
                if (i >= length())
                    throw new IllegalArgumentException(
                            "mutf8 string not terminated at " + off);
                int c = u8(i);
                if (c == 0) break;
                if (c < 0x80) {
                    sb.append((char) c);
                    i++;
                } else if ((c & 0xe0) == 0xc0) {
                    if (i + 1 >= length())
                        throw new IllegalArgumentException("bad mutf8 sequence at " + i);
                    int c2 = u8(i + 1);
                    if ((c2 & 0xc0) != 0x80)
                        throw new IllegalArgumentException(
                                "bad mutf8 continuation at " + i);
                    int v = ((c & 0x1f) << 6) | (c2 & 0x3f);
                    if (v != 0 && v < 0x80)
                        throw new IllegalArgumentException("overlong mutf8 at " + i);
                    sb.append((char) v);
                    i += 2;
                } else if ((c & 0xf0) == 0xe0) {
                    if (i + 2 >= length())
                        throw new IllegalArgumentException("bad mutf8 sequence at " + i);
                    int c2 = u8(i + 1);
                    int c3 = u8(i + 2);
                    if ((c2 & 0xc0) != 0x80 || (c3 & 0xc0) != 0x80)
                        throw new IllegalArgumentException(
                                "bad mutf8 continuation at " + i);
                    int v = ((c & 0x0f) << 12) | ((c2 & 0x3f) << 6) | (c3 & 0x3f);
                    if (v < 0x800)
                        throw new IllegalArgumentException("overlong mutf8 at " + i);
                    sb.append((char) v);
                    i += 3;
                } else if ((c & 0xf8) == 0xf0) {
                    throw new IllegalArgumentException(
                            "four-byte utf8 not allowed in mutf8 at " + i);
                } else {
                    throw new IllegalArgumentException("bad mutf8 lead byte 0x"
                            + Integer.toHexString(c) + " at " + i);
                }
            }
            return sb.toString();
        }
    }

    private static class BytesSource extends Source {
        private final byte[] data;
        BytesSource(byte[] data) { this.data = data; }
        long length() { return data.length; }
        int u8(long off) {
            if (off < 0 || off >= data.length)
                throw new IllegalArgumentException("u8 out of bounds at " + off);
            return data[(int) off] & 0xff;
        }
        String kind() { return "bytes"; }
    }

    /**
     * 文件窗口源：RandomAccessFile + LRU 多窗缓存分段读，常驻上限
     * FILE_WINDOW_BYTES×FILE_WINDOW_COUNT，与 dex 大小无关。
     * length 为打开时快照：文件被截断后读失败明示抛
     * IllegalStateException，不静默读出半新半旧还报索引成功
     * （调用方另有内容哈希前后核对）。
     */
    private static class FileSource extends Source {
        private final RandomAccessFile raf;
        private final long length;
        private final byte[][] windows = new byte[FILE_WINDOW_COUNT][];
        private final long[] starts = new long[FILE_WINDOW_COUNT];
        private final int[] lens = new int[FILE_WINDOW_COUNT];
        private final long[] usedAt = new long[FILE_WINDOW_COUNT];
        private long tick = 0;
        private boolean closed = false;

        FileSource(File file) throws IOException {
            if (file == null) throw new IOException("dex file is null");
            raf = new RandomAccessFile(file, "r");
            try {
                length = raf.length();
            } catch (IOException e) {
                try { raf.close(); } catch (IOException ignored) {}
                throw e;
            }
            if (length > Integer.MAX_VALUE) {
                try { raf.close(); } catch (IOException ignored) {}
                throw new IOException("dex file too large: " + length
                        + " bytes (offset space is 32-bit)");
            }
            for (int i = 0; i < FILE_WINDOW_COUNT; i++) {
                windows[i] = new byte[FILE_WINDOW_BYTES];
                starts[i] = -1;
            }
        }

        long length() { return length; }
        String kind() { return "file-window"; }

        synchronized int u8(long off) {
            int w = ensure(off, 1);
            return windows[w][(int) (off - starts[w])] & 0xff;
        }

        synchronized int u16(long off) {
            if (off < 0 || off + 2 > length)
                throw new IllegalArgumentException("u16 out of bounds at " + off);
            int w = ensure(off, 2);
            int at = (int) (off - starts[w]);
            return (windows[w][at] & 0xff)
                    | ((windows[w][at + 1] & 0xff) << 8);
        }

        synchronized long u32(long off) {
            if (off < 0 || off + 4 > length)
                throw new IllegalArgumentException("u32 out of bounds at " + off);
            int w = ensure(off, 4);
            int at = (int) (off - starts[w]);
            return (windows[w][at] & 0xffL)
                    | ((windows[w][at + 1] & 0xffL) << 8)
                    | ((windows[w][at + 2] & 0xffL) << 16)
                    | ((windows[w][at + 3] & 0xffL) << 24);
        }

        /** 保证 [off, off+len) 在某窗内，返回窗号；len 恒 <=4。 */
        private int ensure(long off, int len) {
            if (off < 0 || off + len > length)
                throw new IllegalArgumentException(
                        "dex read out of bounds at " + off);
            if (closed)
                throw new IllegalStateException("dex file source closed");
            int lru = 0;
            for (int i = 0; i < FILE_WINDOW_COUNT; i++) {
                if (starts[i] >= 0 && off >= starts[i]
                        && off + len <= starts[i] + lens[i]) {
                    usedAt[i] = ++tick;
                    return i;
                }
                if (usedAt[i] < usedAt[lru]) lru = i;
            }
            long start = off - (off % 4096);
            int want = (int) Math.min(FILE_WINDOW_BYTES, length - start);
            try {
                raf.seek(start);
                raf.readFully(windows[lru], 0, want);
            } catch (IOException e) {
                starts[lru] = -1;
                lens[lru] = 0;
                throw new IllegalStateException(
                        "dex file read failed at " + off + ": " + e.getMessage());
            }
            starts[lru] = start;
            lens[lru] = want;
            usedAt[lru] = ++tick;
            return lru;
        }

        synchronized void close() {
            if (closed) return;
            closed = true;
            try { raf.close(); } catch (IOException ignored) {}
        }
    }

    /**
     * 单个 dex 的 id 表视图。header/section 校验与 DexTools.Dex.parse
     * 同口径（magic/file_size/header_size/endian/版本/section 边界与
     * 重叠），但走 Source 随机读，文件源不整份进堆。字符串带小缓存
     * （超限整表清空，同 DexTools 口径）。
     */
    private static class DexFile {
        final int index;
        final Source src;
        final String version;
        final int stringCount, stringIdsOff;
        final int typeCount, typeIdsOff;
        final int protoCount, protoIdsOff;
        final int fieldCount, fieldIdsOff;
        final int methodCount, methodIdsOff;
        final int classCount, classDefsOff;
        private final Map<Integer, String> stringCache = new HashMap<Integer, String>();
        private static final int MAX_CACHED_STRINGS = 4096;
        // 字符总量封顶（v5.0.1，同 DexTools 口径）：只封条数时
        // 4096 条超长串可常驻数十 MB 且随索引缓存长期保留
        private static final int MAX_CACHED_CHARS = 2 * 1024 * 1024;
        private static final int MAX_CACHED_STRING_CHARS = 65536;
        private int cachedChars;

        DexFile(int index, Source src) {
            this.index = index;
            this.src = src;
            long len = src.length();
            if (len < 0x70) {
                throw new IllegalArgumentException("dex too short: " + len);
            }
            if (!(src.u8(0) == 'd' && src.u8(1) == 'e' && src.u8(2) == 'x'
                    && src.u8(3) == '\n' && src.u8(7) == 0
                    && src.u8(4) >= '0' && src.u8(4) <= '9'
                    && src.u8(5) >= '0' && src.u8(5) <= '9'
                    && src.u8(6) >= '0' && src.u8(6) <= '9')) {
                throw new IllegalArgumentException("bad dex magic");
            }
            long fileSize = src.u32(32);
            if (fileSize != len) {
                throw new IllegalArgumentException(
                        "dex file_size mismatch: header=" + fileSize
                                + " actual=" + len);
            }
            if (src.u32(36) != 0x70) {
                throw new IllegalArgumentException(
                        "bad dex header_size " + src.u32(36));
            }
            if (src.u32(40) != 0x12345678L) {
                throw new IllegalArgumentException(
                        "unsupported dex endian_tag 0x"
                                + Long.toHexString(src.u32(40)));
            }
            version = new String(new char[]{(char) src.u8(4),
                    (char) src.u8(5), (char) src.u8(6)});
            if (!("035".equals(version) || "037".equals(version)
                    || "038".equals(version) || "039".equals(version)
                    || "040".equals(version) || "041".equals(version))) {
                throw new IllegalArgumentException(
                        "unknown dex version " + version);
            }
            stringCount = sectionCount(56, "string_ids");
            stringIdsOff = sectionOff(60, stringCount, 4, "string_ids");
            typeCount = sectionCount(64, "type_ids");
            typeIdsOff = sectionOff(68, typeCount, 4, "type_ids");
            protoCount = sectionCount(72, "proto_ids");
            protoIdsOff = sectionOff(76, protoCount, 12, "proto_ids");
            fieldCount = sectionCount(80, "field_ids");
            fieldIdsOff = sectionOff(84, fieldCount, 8, "field_ids");
            methodCount = sectionCount(88, "method_ids");
            methodIdsOff = sectionOff(92, methodCount, 8, "method_ids");
            classCount = sectionCount(96, "class_defs");
            classDefsOff = sectionOff(100, classCount, 32, "class_defs");
            checkSectionOverlap();
        }

        long length() { return src.length(); }
        int u16(long off) { return src.u16(off); }
        long u32(long off) { return src.u32(off); }

        private int sectionCount(int off, String name) {
            long n = src.u32(off);
            if (n > 0x1000000)
                throw new IllegalArgumentException(
                        name + " count too large: " + n);
            return (int) n;
        }

        private int sectionOff(int off, int count, int entrySize, String name) {
            long o = src.u32(off);
            if (count == 0) return 0;
            if (o < 0x70 || o + (long) count * entrySize > src.length()) {
                throw new IllegalArgumentException(name
                        + " section out of bounds: off=" + o + " count=" + count);
            }
            return (int) o;
        }

        /** 与 DexTools.checkSectionOverlap 同口径（link/map 在 data 内豁免）。 */
        private void checkSectionOverlap() {
            long[][] secs = new long[9][];
            String[] names = {"string_ids", "type_ids", "proto_ids",
                    "field_ids", "method_ids", "class_defs", "link", "map",
                    "data"};
            secs[0] = new long[]{stringIdsOff, (long) stringCount * 4};
            secs[1] = new long[]{typeIdsOff, (long) typeCount * 4};
            secs[2] = new long[]{protoIdsOff, (long) protoCount * 12};
            secs[3] = new long[]{fieldIdsOff, (long) fieldCount * 8};
            secs[4] = new long[]{methodIdsOff, (long) methodCount * 8};
            secs[5] = new long[]{classDefsOff, (long) classCount * 32};
            secs[6] = new long[]{src.u32(48), src.u32(44)};   // link_off/size
            secs[7] = new long[]{src.u32(52), 0};              // map_off
            secs[8] = new long[]{src.u32(108), src.u32(104)};  // data_off/size
            if (secs[7][0] != 0) {
                if (secs[7][0] + 4 > src.length()) {
                    throw new IllegalArgumentException(
                            "map_off out of bounds: " + secs[7][0]);
                }
                long mapSize = src.u32(secs[7][0]);
                if (mapSize > 0x10000) {
                    throw new IllegalArgumentException(
                            "map size too large: " + mapSize);
                }
                secs[7][1] = 4 + mapSize * 12;
            }
            for (int i = 0; i < secs.length; i++) {
                long off = secs[i][0], size = secs[i][1];
                if (size == 0) continue;
                if (off < 0x70 || off + size > src.length()) {
                    throw new IllegalArgumentException(names[i]
                            + " section out of bounds: off=" + off
                            + " size=" + size);
                }
                for (int j = i + 1; j < secs.length; j++) {
                    long o2 = secs[j][0], s2 = secs[j][1];
                    if (s2 == 0) continue;
                    if (j == 8 && (i == 6 || i == 7)) continue;
                    if (off < o2 + s2 && o2 < off + size) {
                        throw new IllegalArgumentException("section overlap: "
                                + names[i] + " [" + off + "," + (off + size)
                                + ") vs " + names[j] + " [" + o2 + ","
                                + (o2 + s2) + ")");
                    }
                }
            }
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
            long off = src.u32(stringIdsOff + idx * 4);
            if (off <= 0 || off >= src.length()) {
                throw new IllegalArgumentException("string_data offset out of bounds index="
                        + idx + " off=" + off);
            }
            int[] cur = {(int) off};
            src.readUleb128(cur); // utf16 长度
            String s = src.decodeMutf8(cur[0]);
            if (s.length() <= MAX_CACHED_STRING_CHARS) {
                if (stringCache.size() >= MAX_CACHED_STRINGS
                        || cachedChars + s.length() > MAX_CACHED_CHARS) {
                    stringCache.clear();
                    cachedChars = 0;
                }
                stringCache.put(idx, s);
                cachedChars += s.length();
            }
            return s;
        }

        String typeDescriptor(int typeIdx) {
            checkIdx(typeIdx, typeCount, "type");
            return string((int) src.u32(typeIdsOff + typeIdx * 4));
        }

        String protoSignature(int protoIdx) {
            checkIdx(protoIdx, protoCount, "proto");
            int protoOff = protoIdsOff + protoIdx * 12;
            int returnTypeIdx = (int) src.u32(protoOff + 4);
            long paramsOff = src.u32(protoOff + 8);
            StringBuilder sb = new StringBuilder("(");
            if (paramsOff != 0) {
                for (String param : typeList((int) paramsOff)) sb.append(param);
            }
            return sb.append(')').append(typeDescriptor(returnTypeIdx)).toString();
        }

        List<String> typeList(int off) {
            List<String> out = new ArrayList<String>();
            if (off <= 0 || off + 4 > src.length()) {
                throw new IllegalArgumentException("type_list offset out of bounds: " + off);
            }
            long n = src.u32(off);
            if (n > 0x10000 || off + 4 + n * 2 > src.length()) {
                throw new IllegalArgumentException("type_list out of bounds: size=" + n);
            }
            for (int i = 0; i < n; i++) {
                out.add(typeDescriptor(src.u16(off + 4 + i * 2)));
            }
            return out;
        }

        String fieldOwner(int fieldIdx) {
            checkIdx(fieldIdx, fieldCount, "field");
            return typeDescriptor(src.u16(fieldIdsOff + fieldIdx * 8));
        }

        String fieldType(int fieldIdx) {
            checkIdx(fieldIdx, fieldCount, "field");
            return typeDescriptor(src.u16(fieldIdsOff + fieldIdx * 8 + 2));
        }

        String fieldName(int fieldIdx) {
            checkIdx(fieldIdx, fieldCount, "field");
            return string((int) src.u32(fieldIdsOff + fieldIdx * 8 + 4));
        }

        String fieldFull(int fieldIdx) {
            return fieldOwner(fieldIdx) + "->" + fieldName(fieldIdx)
                    + ":" + fieldType(fieldIdx);
        }

        String methodOwner(int methodIdx) {
            checkIdx(methodIdx, methodCount, "method");
            return typeDescriptor(src.u16(methodIdsOff + methodIdx * 8));
        }

        String methodName(int methodIdx) {
            checkIdx(methodIdx, methodCount, "method");
            return string((int) src.u32(methodIdsOff + methodIdx * 8 + 4));
        }

        String methodSignature(int methodIdx) {
            checkIdx(methodIdx, methodCount, "method");
            return protoSignature(src.u16(methodIdsOff + methodIdx * 8 + 2));
        }

        String methodFull(int methodIdx) {
            return methodOwner(methodIdx) + "->" + methodName(methodIdx)
                    + methodSignature(methodIdx);
        }

        ClassData readClassData(int off) {
            if (off <= 0 || off >= src.length()) {
                throw new IllegalArgumentException("class_data offset out of bounds: " + off);
            }
            int[] cur = {off};
            int staticFields = src.readUleb128(cur);
            int instanceFields = src.readUleb128(cur);
            int directMethods = src.readUleb128(cur);
            int virtualMethods = src.readUleb128(cur);
            if (staticFields > 0x100000 || instanceFields > 0x100000
                    || directMethods > 0x100000 || virtualMethods > 0x100000) {
                throw new IllegalArgumentException("class_data counts too large");
            }
            ClassData cd = new ClassData();
            int fieldIdx = 0;
            for (int i = 0; i < staticFields + instanceFields; i++) {
                if (i == staticFields) fieldIdx = 0;
                fieldIdx += src.readUleb128(cur);
                int flags = src.readUleb128(cur);
                checkIdx(fieldIdx, fieldCount, "field");
                cd.fieldIdxs.add(fieldIdx);
                cd.fieldFlags.add(flags);
            }
            int methodIdx = 0;
            for (int i = 0; i < directMethods + virtualMethods; i++) {
                if (i == directMethods) methodIdx = 0;
                methodIdx += src.readUleb128(cur);
                int flags = src.readUleb128(cur);
                int codeOff = src.readUleb128(cur);
                checkIdx(methodIdx, methodCount, "method");
                cd.methodIdxs.add(methodIdx);
                cd.methodFlags.add(flags);
                cd.codeOffs.add(codeOff);
            }
            return cd;
        }
    }
}

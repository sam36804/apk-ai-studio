package com.lvmancang.apkaistudio;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.jf.dexlib2.AccessFlags;
import org.jf.dexlib2.Format;
import org.jf.dexlib2.Opcode;
import org.jf.dexlib2.Opcodes;
import org.jf.dexlib2.dexbacked.DexBackedDexFile;
import org.jf.dexlib2.iface.ClassDef;
import org.jf.dexlib2.iface.Field;
import org.jf.dexlib2.iface.Method;
import org.jf.dexlib2.iface.MethodImplementation;
import org.jf.dexlib2.iface.TryBlock;
import org.jf.dexlib2.iface.ExceptionHandler;
import org.jf.dexlib2.iface.instruction.Instruction;
import org.jf.dexlib2.iface.instruction.SwitchElement;
import org.jf.dexlib2.iface.reference.FieldReference;
import org.jf.dexlib2.iface.reference.MethodReference;
import org.jf.dexlib2.iface.reference.Reference;
import org.jf.dexlib2.iface.reference.StringReference;
import org.jf.dexlib2.iface.reference.TypeReference;
import org.jf.dexlib2.iface.value.EncodedValue;
import org.jf.dexlib2.immutable.ImmutableClassDef;
import org.jf.dexlib2.immutable.ImmutableDexFile;
import org.jf.dexlib2.immutable.ImmutableExceptionHandler;
import org.jf.dexlib2.immutable.ImmutableField;
import org.jf.dexlib2.immutable.ImmutableMethod;
import org.jf.dexlib2.immutable.ImmutableMethodImplementation;
import org.jf.dexlib2.immutable.ImmutableMethodParameter;
import org.jf.dexlib2.immutable.ImmutableTryBlock;
import org.jf.dexlib2.immutable.instruction.ImmutableArrayPayload;
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction10t;
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction10x;
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction11n;
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction11x;
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction12x;
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction20t;
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction21c;
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction21ih;
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction21lh;
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction21s;
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction21t;
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction22b;
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction22c;
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction22s;
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction22t;
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction22x;
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction23x;
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction30t;
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction31c;
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction31i;
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction31t;
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction32x;
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction35c;
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction3rc;
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction51l;
import org.jf.dexlib2.immutable.instruction.ImmutablePackedSwitchPayload;
import org.jf.dexlib2.immutable.instruction.ImmutableSparseSwitchPayload;
import org.jf.dexlib2.immutable.instruction.ImmutableSwitchElement;
import org.jf.dexlib2.immutable.reference.ImmutableFieldReference;
import org.jf.dexlib2.immutable.reference.ImmutableMethodReference;
import org.jf.dexlib2.immutable.reference.ImmutableStringReference;
import org.jf.dexlib2.immutable.reference.ImmutableTypeReference;
import org.jf.dexlib2.immutable.value.ImmutableBooleanEncodedValue;
import org.jf.dexlib2.immutable.value.ImmutableByteEncodedValue;
import org.jf.dexlib2.immutable.value.ImmutableCharEncodedValue;
import org.jf.dexlib2.immutable.value.ImmutableDoubleEncodedValue;
import org.jf.dexlib2.immutable.value.ImmutableFloatEncodedValue;
import org.jf.dexlib2.immutable.value.ImmutableIntEncodedValue;
import org.jf.dexlib2.immutable.value.ImmutableLongEncodedValue;
import org.jf.dexlib2.immutable.value.ImmutableNullEncodedValue;
import org.jf.dexlib2.immutable.value.ImmutableShortEncodedValue;
import org.jf.dexlib2.immutable.value.ImmutableStringEncodedValue;
import org.jf.dexlib2.writer.io.MemoryDataStore;
import org.jf.dexlib2.writer.pool.DexPool;

/**
 * dexlib2 结构级后端（阶段2）：整 dex 重写，破自研 SmaliEngine 三大限——
 * 引用须已在 id 池 / 不新增类与方法 / switch·fill-array payload 拒绝。
 *
 * <p>依赖 org.smali:dexlib2:2.5.2（BSD-3-Clause，Ben Gruver；许可证见
 * libs/LICENSE-dexlib2.txt 与 assets/licenses/），其运行时依赖
 * com.google.guava:guava:27.1-android（Apache-2.0）与
 * com.google.code.findbugs:jsr305:3.0.2（Apache-2.0，见其 POM）。</p>
 *
 * <p>输入三种形态（smali 文本子集，自研汇编到 dexlib2 Immutable 模型，
 * 不是完整 smali/baksmali）：</p>
 * <ul>
 *   <li>方法模式：单个 {@code .method ... .end method}。目标类须已在 dex
 *       中定义；方法已存在则替换实现（保留原注解/hiddenapi，访问标志以
 *       文本为准），不存在则新增方法（direct/virtual 按标志分）。</li>
 *   <li>字段模式：一行或多行 {@code .field}。给已有类新增字段，
 *       同名同类型已存在明确拒绝。</li>
 *   <li>类模式：完整 {@code .class ...}（可含 .field/.method）。
 *       类不存在则新增；已存在则<b>整类替换</b>（原文未写的成员/注解
 *       全部丢弃，结果 warnings 明示），不做成员级合并。</li>
 * </ul>
 *
 * <p>指令子集与 SmaliEngine 相同，外加 packed-switch / sparse-switch /
 * fill-array-data 三种 payload（.packed-switch/.sparse-switch/.array-data
 * 数据块，自动 4 字节对齐）。引用（字符串/类型/字段/方法）可为 dex
 * id 池中尚不存在的新引用，整 dex 重写时由 dexlib2 writer 入池。
 * 不支持：invoke-custom(/range)、invoke-polymorphic(/range)、
 * const-method-handle、const-method-type、注解（.annotation/.param）、
 * debug 指令（.line/.local 等忽略并警告，补丁方法 debug_info 丢弃）。
 * 未触及的类/方法/注解/debug/hiddenapi 由 writer 原样重写保留；
 * link_data 若存在会被丢弃并警告（APK dex 通常为 0）。</p>
 *
 * <p>硬限制（超出明确拒绝，不假成功）：单 dex 上限
 * {@link #MAX_DEX_BYTES}，且按 {@link #HEAP_MULTIPLIER} 倍 dex 体积估算
 * 堆占用过 MemoryGuard（桌面实测 1.86MB/2.98MB dex 整写峰值约
 * 37–42 倍体积含未回收垃圾、-Xmx128m 可完成 2.98MB dex 重写，
 * 估算取 24 倍 live 量级）；dex 版本 &gt;039 拒绝（dexlib2 2.5.2
 * 不支持 040+，实测 DexBackedDexFile 抛 UnsupportedFile）；
 * id 池 16 位索引溢出（类型/字段/方法/字符串逼近 65536）由 writer
 * 报错并原样回报，需拆 multidex。产物过 DexTools.validateError
 * （结构/排序/SHA-1/Adler32）+ dexlib2 回读（类集合不丢、目标成员
 * 存在）才算成功；这不是 ART 字节码验证器，类型/寄存器语义错误
 * 仍可能在安装/加载时被 ART 拒绝。</p>
 */
public final class Dexlib2Backend {
    private Dexlib2Backend() {}

    /** 单 dex 硬上限：整写峰值内存与 dex 体积强相关，大包明示拒绝。 */
    public static final int MAX_DEX_BYTES = 16 * 1024 * 1024;
    /** 堆占用估算倍数（live 量级；桌面峰值含垃圾约 37–42 倍）。 */
    public static final int HEAP_MULTIPLIER = 24;

    public static final String NOTE =
            "dexlib2 后端（org.smali:dexlib2:2.5.2，BSD-3）：整 dex 重写，"
            + "可新增字符串/类型/字段/方法引用、新增类/方法/字段、"
            + "packed/sparse-switch 与 fill-array-data payload；"
            + "输入为 .method 单方法 / .field 字段行 / .class 整类三种 smali 子集，"
            + "整类替换会丢弃原文未写的成员与注解；不支持 invoke-custom/"
            + "invoke-polymorphic/const-method-handle/type 与注解，debug 指令忽略；"
            + "单 dex 上限 " + (MAX_DEX_BYTES / 1048576) + "MB 且按 "
            + HEAP_MULTIPLIER + " 倍体积估算堆占用守卫，dex 版本>039 拒绝；"
            + "产物过结构校验+回读，但非 ART 验证器，语义错误仍可能加载时被拒。"
            + "等长/加长快速补丁仍走默认 legacy 引擎。";

    public static final class Result {
        public boolean ok;
        public String error;
        public byte[] newDex;
        public String target = "";
        /** method-replace / method-add / field-add / class-add / class-replace */
        public String mode = "";
        public List<String> warnings = new ArrayList<String>();
        /** 本次新入 id 池的引用（字符串/类型/字段/方法），已排序。 */
        public List<String> addedReferences = new ArrayList<String>();
        public int oldClassCount = -1;
        public int newClassCount = -1;
        public long elapsedMs = -1;

        public String summary() {
            StringBuilder sb = new StringBuilder();
            sb.append(ok ? "DEXLIB2_OK " : "DEXLIB2_FAIL ").append(mode)
              .append(' ').append(target);
            if (ok) {
                sb.append(" classes ").append(oldClassCount)
                  .append("->").append(newClassCount)
                  .append(" dexBytes=").append(newDex == null ? -1 : newDex.length)
                  .append(" addedRefs=").append(addedReferences.size())
                  .append(" elapsedMs=").append(elapsedMs);
                for (String r : addedReferences) sb.append("\n  +ref ").append(r);
            } else {
                sb.append(" error=").append(error);
            }
            for (String w : warnings) sb.append("\n  warn: ").append(w);
            return sb.toString();
        }
    }

    private static final class AsmError extends Exception {
        final int line;
        AsmError(int line, String msg) { super(msg); this.line = line; }
    }

    /** 文本是否类模式（首个有效指令为 .class）。 */
    public static boolean isClassMode(String smali) {
        if (smali == null) return false;
        for (String raw : smali.split("\n", -1)) {
            String s = stripComment(raw).trim();
            if (s.isEmpty()) continue;
            return s.startsWith(".class ") || s.equals(".class");
        }
        return false;
    }

    /** 类模式文本声明的类描述符；非类模式/解析失败返回 null。 */
    public static String declaredClass(String smali) {
        if (!isClassMode(smali)) return null;
        for (String raw : smali.split("\n", -1)) {
            String s = stripComment(raw).trim();
            if (s.startsWith(".class")) {
                String[] tok = s.split("\\s+");
                String last = tok[tok.length - 1];
                return isTypeDescriptor(last) ? last : null;
            }
        }
        return null;
    }

    /**
     * 对单个 dex 做结构级补丁。className/methodName/signature 为工具层
     * 目标（类模式以文本 .class 为准，二者不一致拒绝；方法模式文本
     * .method 名/签名与参数不一致拒绝，参数可空则以文本为准）。
     * 失败时 newDex=null、输入不被修改。
     */
    public static Result patch(byte[] dex, String className,
                               String methodName, String signature,
                               String smali) {
        long t0 = System.nanoTime();
        Result r = new Result();
        try {
            if (dex == null || smali == null || smali.trim().isEmpty())
                throw new AsmError(0, "dex/smali 为空");
            if (smali.contains(SmaliEngine.UNSUPPORTED_MARKER))
                throw new AsmError(0, "smali 含 " + SmaliEngine.UNSUPPORTED_MARKER
                        + " 标记（导出未覆盖/截断），拒绝补丁");
            if (dex.length > MAX_DEX_BYTES)
                throw new AsmError(0, "dex 过大（" + dex.length + " 字节，上限 "
                        + MAX_DEX_BYTES + "）：dexlib2 整 dex 重写内存峰值过高，"
                        + "请拆 multidex 后对单个 dex 操作，未修改");
            long est = (long) dex.length * HEAP_MULTIPLIER;
            if (!MemoryGuard.canHoldWhole(MemoryGuard.usedHeap(),
                    MemoryGuard.maxHeap(), est))
                throw new AsmError(0, MemoryGuard.GUARD_REFUSAL_PREFIX
                        + "dexlib2 整写估算堆占用 " + est + " 字节（dex "
                        + dex.length + " x " + HEAP_MULTIPLIER + "），堆已用 "
                        + MemoryGuard.usedHeap() + "/" + MemoryGuard.maxHeap()
                        + "，拒绝执行以防 OOM，未修改");
            String verr = DexTools.validateError(dex);
            if (verr != null)
                throw new AsmError(0, "输入 dex 结构校验失败: " + verr);
            int version = dexVersion(dex);
            if (version > 39)
                throw new AsmError(0, "dex 版本 0" + version
                        + " 不支持：dexlib2 2.5.2 最高支持 dex 039，未修改");
            long linkSize = u32(dex, 44);
            if (linkSize > 0)
                r.warnings.add("输入 dex link_size=" + linkSize
                        + "，整写后 link_data 将被丢弃");

            DexBackedDexFile backed;
            try {
                backed = new DexBackedDexFile(null, dex);
            } catch (RuntimeException e) {
                throw new AsmError(0, "dexlib2 读取失败: " + e.getMessage());
            }
            Opcodes opcodes = backed.getOpcodes();
            Map<String, ClassDef> byType = new LinkedHashMap<String, ClassDef>();
            for (ClassDef c : backed.getClasses()) {
                if (byType.put(c.getType(), c) != null)
                    throw new AsmError(0, "dex 内类重复定义: " + c.getType());
            }
            r.oldClassCount = byType.size();

            ParsedInput input = parseInput(smali, r.warnings);
            Set<String> usedRefs = new LinkedHashSet<String>();
            ClassDef replacement;
            String targetClass;
            if (input.kind == ParsedInput.CLASS) {
                targetClass = input.classDef.type;
                if (className != null && !className.isEmpty()
                        && !className.equals(targetClass))
                    throw new AsmError(0, "className=" + className
                            + " 与文本 .class " + targetClass + " 不一致");
                boolean exists = byType.containsKey(targetClass);
                r.mode = exists ? "class-replace" : "class-add";
                r.target = targetClass;
                if (exists)
                    r.warnings.add("整类替换 " + targetClass
                            + "：原文未写的成员/注解全部丢弃");
                replacement = buildClass(input.classDef, opcodes, usedRefs,
                        r.warnings);
            } else if (input.kind == ParsedInput.METHOD) {
                targetClass = requireClassName(className, input);
                ClassDef existing = byType.get(targetClass);
                if (existing == null)
                    throw new AsmError(0, "class not defined in dex: "
                            + targetClass + "（新增方法须目标类已在该 dex 定义；"
                            + "新增类请用 .class 整类文本）");
                ParsedMethod pm = input.method;
                if (methodName != null && !methodName.isEmpty()
                        && !methodName.equals(pm.name))
                    throw new AsmError(pm.line, "methodName=" + methodName
                            + " 与文本 .method " + pm.name + " 不一致");
                if (signature != null && !signature.isEmpty()
                        && !signature.equals(pm.signature()))
                    throw new AsmError(pm.line, "signature=" + signature
                            + " 与文本 .method " + pm.signature() + " 不一致");
                Method old = findMethod(existing, pm.name, pm.signature());
                r.mode = old == null ? "method-add" : "method-replace";
                r.target = targetClass + "->" + pm.name + pm.signature();
                ImmutableMethod built = buildMethod(targetClass, pm, opcodes,
                        usedRefs, r.warnings, old);
                replacement = withMethod(existing, built, old);
            } else { // FIELD
                targetClass = requireClassName(className, input);
                ClassDef existing = byType.get(targetClass);
                if (existing == null)
                    throw new AsmError(0, "class not defined in dex: "
                            + targetClass + "（新增字段须目标类已在该 dex 定义）");
                r.mode = "field-add";
                StringBuilder tb = new StringBuilder(targetClass);
                List<ImmutableField> built = new ArrayList<ImmutableField>();
                for (ParsedField pf : input.fields) {
                    if (findField(existing, pf.name, pf.type) != null)
                        throw new AsmError(pf.line, "字段已存在: "
                                + targetClass + "->" + pf.name + ":" + pf.type);
                    built.add(buildField(targetClass, pf, usedRefs));
                    tb.append("->").append(pf.name).append(':').append(pf.type);
                }
                r.target = tb.toString();
                replacement = withFields(existing, built);
            }

            // 新增引用 = 本次成员用到的引用 - 原 id 池
            r.addedReferences = addedReferences(backed, usedRefs);

            Set<ClassDef> outClasses = new LinkedHashSet<ClassDef>();
            for (ClassDef c : byType.values())
                outClasses.add(c.getType().equals(targetClass) ? replacement : c);
            if (!byType.containsKey(targetClass)) outClasses.add(replacement);
            r.newClassCount = outClasses.size();

            MemoryDataStore store = new MemoryDataStore();
            try {
                DexPool.writeTo(store, new ImmutableDexFile(opcodes, outClasses));
            } catch (IOException e) {
                throw new AsmError(0, "dexlib2 写出失败: " + e.getMessage());
            } catch (RuntimeException e) {
                throw new AsmError(0, "dexlib2 写出失败（常见原因 id 池 16 位"
                        + "索引溢出/引用非法）: " + e.getMessage());
            }
            byte[] newDex = store.getData();
            String verr2 = DexTools.validateError(newDex);
            if (verr2 != null)
                throw new AsmError(0, "产物 dex 结构校验失败: " + verr2);
            verifyReadBack(newDex, byType.keySet(), targetClass, input, r);
            r.newDex = newDex;
            r.ok = true;
        } catch (AsmError e) {
            r.ok = false;
            r.error = (e.line > 0 ? "line " + e.line + ": " : "") + e.getMessage();
            r.newDex = null;
        }
        r.elapsedMs = (System.nanoTime() - t0) / 1000000L;
        return r;
    }

    private static String requireClassName(String className, ParsedInput input)
            throws AsmError {
        if (className == null || className.isEmpty())
            throw new AsmError(0, "缺少 className（方法/字段模式须指定目标类）");
        if (!isTypeDescriptor(className) || !className.startsWith("L"))
            throw new AsmError(0, "className 不是类描述符: " + className);
        return className;
    }

    private static void verifyReadBack(byte[] newDex, Set<String> oldTypes,
                                       String targetClass, ParsedInput input,
                                       Result r) throws AsmError {
        DexBackedDexFile back;
        try {
            back = new DexBackedDexFile(null, newDex);
        } catch (RuntimeException e) {
            throw new AsmError(0, "产物 dexlib2 回读失败: " + e.getMessage());
        }
        Set<String> types = new HashSet<String>();
        ClassDef target = null;
        for (ClassDef c : back.getClasses()) {
            types.add(c.getType());
            if (c.getType().equals(targetClass)) target = c;
        }
        for (String t : oldTypes)
            if (!types.contains(t))
                throw new AsmError(0, "产物回读丢失原有类: " + t);
        if (target == null)
            throw new AsmError(0, "产物回读找不到目标类: " + targetClass);
        if (input.kind == ParsedInput.METHOD) {
            Method m = findMethod(target, input.method.name,
                    input.method.signature());
            if (m == null)
                throw new AsmError(0, "产物回读找不到目标方法: " + r.target);
        } else if (input.kind == ParsedInput.FIELD) {
            for (ParsedField pf : input.fields)
                if (findField(target, pf.name, pf.type) == null)
                    throw new AsmError(0, "产物回读找不到新字段: "
                            + pf.name + ":" + pf.type);
        } else {
            for (ParsedMethod pm : input.classDef.methods)
                if (findMethod(target, pm.name, pm.signature()) == null)
                    throw new AsmError(0, "产物回读找不到类中方法: "
                            + pm.name + pm.signature());
            for (ParsedField pf : input.classDef.fields)
                if (findField(target, pf.name, pf.type) == null)
                    throw new AsmError(0, "产物回读找不到类中字段: "
                            + pf.name + ":" + pf.type);
        }
    }

    private static List<String> addedReferences(DexBackedDexFile backed,
                                                Set<String> usedRefs) {
        Set<String> pool = new HashSet<String>();
        for (StringReference s : backed.getStringReferences())
            pool.add("string:" + s.getString());
        for (TypeReference t : backed.getTypeReferences())
            pool.add("type:" + t.getType());
        for (FieldReference f : backed.getFieldSection())
            pool.add("field:" + f.getDefiningClass() + "->" + f.getName()
                    + ":" + f.getType());
        for (MethodReference m : backed.getMethodSection())
            pool.add("method:" + m.getDefiningClass() + "->" + m.getName()
                    + signatureOf(m));
        List<String> added = new ArrayList<String>();
        for (String u : usedRefs) if (!pool.contains(u)) added.add(u);
        Collections.sort(added);
        return added;
    }

    private static String signatureOf(MethodReference m) {
        StringBuilder sb = new StringBuilder("(");
        for (CharSequence p : m.getParameterTypes()) sb.append(p);
        return sb.append(')').append(m.getReturnType()).toString();
    }

    private static Method findMethod(ClassDef c, String name, String sig) {
        for (Method m : c.getMethods())
            if (m.getName().equals(name) && signatureOf(m).equals(sig)) return m;
        return null;
    }

    private static Field findField(ClassDef c, String name, String type) {
        for (Field f : c.getFields())
            if (f.getName().equals(name) && f.getType().equals(type)) return f;
        return null;
    }

    private static List<Field> copyFields(ClassDef c) {
        List<Field> out = new ArrayList<Field>();
        for (Field f : c.getFields()) out.add(f);
        return out;
    }

    private static List<Method> copyMethods(ClassDef c) {
        List<Method> out = new ArrayList<Method>();
        for (Method m : c.getMethods()) out.add(m);
        return out;
    }

    /** 以已有类为底替换/新增一个方法，其余成员/注解原样保留。 */
    private static ImmutableClassDef withMethod(ClassDef existing,
                                                ImmutableMethod built,
                                                Method old) {
        List<Method> methods = new ArrayList<Method>();
        for (Method m : existing.getMethods()) {
            // 按签名删旧方法：dexbacked 每次迭代都是新实例，不能比身份
            if (old != null && m.getName().equals(old.getName())
                    && signatureOf(m).equals(signatureOf(old)))
                continue;
            methods.add(m);
        }
        methods.add(built);
        return new ImmutableClassDef(existing.getType(),
                existing.getAccessFlags(), existing.getSuperclass(),
                existing.getInterfaces(), existing.getSourceFile(),
                existing.getAnnotations(),
                copyFields(existing), methods);
    }

    private static ImmutableClassDef withFields(ClassDef existing,
                                                List<ImmutableField> built) {
        List<Field> fields = copyFields(existing);
        fields.addAll(built);
        return new ImmutableClassDef(existing.getType(),
                existing.getAccessFlags(), existing.getSuperclass(),
                existing.getInterfaces(), existing.getSourceFile(),
                existing.getAnnotations(), fields,
                copyMethods(existing));
    }

    private static int dexVersion(byte[] dex) {
        if (dex.length < 8) return -1;
        return (dex[4] - '0') * 100 + (dex[5] - '0') * 10 + (dex[6] - '0');
    }

    private static long u32(byte[] d, int off) {
        return (d[off] & 0xffL) | ((d[off + 1] & 0xffL) << 8)
                | ((d[off + 2] & 0xffL) << 16) | ((d[off + 3] & 0xffL) << 24);
    }

    // ------------------------------------------------------------ 解析模型

    private static final class ParsedInput {
        static final int CLASS = 1, METHOD = 2, FIELD = 3;
        int kind;
        ParsedClass classDef;
        ParsedMethod method;
        List<ParsedField> fields = new ArrayList<ParsedField>();
    }

    private static final class ParsedClass {
        String type;
        int accessFlags;
        String superclass = "Ljava/lang/Object;";
        List<String> interfaces = new ArrayList<String>();
        String sourceFile;
        List<ParsedField> fields = new ArrayList<ParsedField>();
        List<ParsedMethod> methods = new ArrayList<ParsedMethod>();
        int line;
    }

    private static final class ParsedField {
        String name, type, initialValueText;
        int accessFlags, line;
    }

    private static final class ParsedMethod {
        String name, returnType;
        List<String> params = new ArrayList<String>();
        int accessFlags, line;
        List<String> bodyLines = new ArrayList<String>();
        List<Integer> bodyLineNos = new ArrayList<Integer>();
        String signature() {
            StringBuilder sb = new StringBuilder("(");
            for (String p : params) sb.append(p);
            return sb.append(')').append(returnType).toString();
        }
        boolean isStatic() {
            return (accessFlags & AccessFlags.STATIC.getValue()) != 0;
        }
    }

    private static final class Line {
        final int no; final String text;
        Line(int no, String text) { this.no = no; this.text = text; }
    }

    private static List<Line> logicalLines(String smali) {
        List<Line> out = new ArrayList<Line>();
        String[] raw = smali.split("\n", -1);
        for (int i = 0; i < raw.length; i++) {
            String s = stripComment(raw[i]).trim();
            if (!s.isEmpty()) out.add(new Line(i + 1, s));
        }
        return out;
    }

    /** 去 # 注释（字符串字面量内的 # 保留）。 */
    static String stripComment(String s) {
        boolean inStr = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (inStr) {
                if (c == '\\') i++;
                else if (c == '"') inStr = false;
            } else if (c == '"') inStr = true;
            else if (c == '#') return s.substring(0, i);
        }
        return s;
    }

    private static ParsedInput parseInput(String smali, List<String> warnings)
            throws AsmError {
        List<Line> lines = logicalLines(smali);
        if (lines.isEmpty()) throw new AsmError(0, "smali 无有效行");
        ParsedInput in = new ParsedInput();
        String first = lines.get(0).text;
        if (first.startsWith(".class")) {
            in.kind = ParsedInput.CLASS;
            in.classDef = parseClass(lines, warnings);
        } else if (first.startsWith(".method")) {
            in.kind = ParsedInput.METHOD;
            int[] pos = new int[]{0};
            in.method = parseMethod(lines, pos, warnings);
            if (pos[0] < lines.size())
                throw new AsmError(lines.get(pos[0]).no,
                        "方法模式只接受单个 .method，多余内容: "
                        + lines.get(pos[0]).text);
        } else if (first.startsWith(".field")) {
            in.kind = ParsedInput.FIELD;
            for (Line l : lines) {
                if (!l.text.startsWith(".field"))
                    throw new AsmError(l.no, "字段模式只接受 .field 行: " + l.text);
                in.fields.add(parseField(l));
            }
        } else {
            throw new AsmError(lines.get(0).no,
                    "无法识别输入形态（须 .class 整类 / .method 单方法 / "
                    + ".field 字段行开头）: " + first);
        }
        return in;
    }

    private static ParsedClass parseClass(List<Line> lines,
                                          List<String> warnings)
            throws AsmError {
        ParsedClass pc = new ParsedClass();
        Line head = lines.get(0);
        pc.line = head.no;
        String[] tok = head.text.split("\\s+");
        pc.type = tok[tok.length - 1];
        if (!pc.type.startsWith("L") || !isTypeDescriptor(pc.type))
            throw new AsmError(head.no, ".class 描述符非法: " + pc.type);
        pc.accessFlags = parseAccessFlags(tok, 1, tok.length - 1, head.no);
        Set<String> memberKeys = new HashSet<String>();
        int i = 1;
        while (i < lines.size()) {
            Line l = lines.get(i);
            String s = l.text;
            if (s.startsWith(".super")) {
                String[] t = s.split("\\s+");
                if (t.length != 2 || !isTypeDescriptor(t[1]))
                    throw new AsmError(l.no, ".super 非法: " + s);
                pc.superclass = t[1];
                i++;
            } else if (s.startsWith(".implements")) {
                String[] t = s.split("\\s+");
                if (t.length != 2 || !isTypeDescriptor(t[1]))
                    throw new AsmError(l.no, ".implements 非法: " + s);
                pc.interfaces.add(t[1]);
                i++;
            } else if (s.startsWith(".source")) {
                pc.sourceFile = parseStringLiteral(
                        s.substring(".source".length()).trim(), l.no);
                i++;
            } else if (s.startsWith(".field")) {
                ParsedField pf = parseField(l);
                if (!memberKeys.add("f:" + pf.name + ":" + pf.type))
                    throw new AsmError(l.no, "字段重复: " + pf.name + ":" + pf.type);
                pc.fields.add(pf);
                i++;
            } else if (s.startsWith(".method")) {
                int[] pos = new int[]{i};
                ParsedMethod pm = parseMethod(lines, pos, warnings);
                if (!memberKeys.add("m:" + pm.name + pm.signature()))
                    throw new AsmError(pm.line, "方法重复: "
                            + pm.name + pm.signature());
                pc.methods.add(pm);
                i = pos[0];
            } else if (s.startsWith(".annotation")
                    || s.startsWith(".subannotation")) {
                throw new AsmError(l.no, "注解不支持（dexlib2 后端子集）: " + s);
            } else {
                throw new AsmError(l.no, "类模式未识别行: " + s);
            }
        }
        if ((pc.accessFlags & AccessFlags.INTERFACE.getValue()) != 0
                && !"Ljava/lang/Object;".equals(pc.superclass))
            throw new AsmError(pc.line, "接口 .super 须为 Ljava/lang/Object;");
        return pc;
    }

    private static ParsedField parseField(Line l) throws AsmError {
        // .field <flags> name:Type [= value]
        String s = l.text;
        String init = null;
        int eq = indexOfEqualsOutsideString(s);
        if (eq >= 0) {
            init = s.substring(eq + 1).trim();
            s = s.substring(0, eq).trim();
        }
        String[] tok = s.split("\\s+");
        String last = tok[tok.length - 1];
        int colon = last.lastIndexOf(':');
        if (colon <= 0) throw new AsmError(l.no, ".field 缺 name:Type: " + l.text);
        ParsedField pf = new ParsedField();
        pf.line = l.no;
        pf.name = last.substring(0, colon);
        pf.type = last.substring(colon + 1);
        if (!isTypeDescriptor(pf.type) || "V".equals(pf.type))
            throw new AsmError(l.no, "字段类型非法: " + pf.type);
        pf.accessFlags = parseAccessFlags(tok, 1, tok.length - 1, l.no);
        pf.initialValueText = init;
        return pf;
    }

    private static int indexOfEqualsOutsideString(String s) {
        boolean inStr = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (inStr) {
                if (c == '\\') i++;
                else if (c == '"') inStr = false;
            } else if (c == '"') inStr = true;
            else if (c == '=') return i;
        }
        return -1;
    }

    private static ParsedMethod parseMethod(List<Line> lines, int[] pos,
                                            List<String> warnings)
            throws AsmError {
        Line head = lines.get(pos[0]);
        String s = head.text;
        int lp = s.indexOf('(');
        int rp = s.indexOf(')', lp < 0 ? 0 : lp);
        if (lp < 0 || rp < 0)
            throw new AsmError(head.no, ".method 缺签名: " + s);
        String before = s.substring(0, lp).trim();
        String[] tok = before.split("\\s+");
        ParsedMethod pm = new ParsedMethod();
        pm.line = head.no;
        pm.name = tok[tok.length - 1];
        pm.accessFlags = parseAccessFlags(tok, 1, tok.length - 1, head.no);
        pm.params = parseTypeList(s.substring(lp + 1, rp), head.no);
        pm.returnType = s.substring(rp + 1).trim();
        if (!isTypeDescriptor(pm.returnType))
            throw new AsmError(head.no, "返回类型非法: " + pm.returnType);
        for (String p : pm.params)
            if ("V".equals(p))
                throw new AsmError(head.no, "参数类型不能为 V");
        if ("<init>".equals(pm.name)) {
            pm.accessFlags |= AccessFlags.CONSTRUCTOR.getValue();
            if (!"V".equals(pm.returnType))
                throw new AsmError(head.no, "<init> 返回须为 V");
        }
        if ("<clinit>".equals(pm.name)) {
            pm.accessFlags |= AccessFlags.CONSTRUCTOR.getValue()
                    | AccessFlags.STATIC.getValue();
            if (!"()V".equals(pm.signature()))
                throw new AsmError(head.no, "<clinit> 签名须为 ()V");
        }
        pos[0]++;
        boolean ended = false;
        while (pos[0] < lines.size()) {
            Line l = lines.get(pos[0]);
            pos[0]++;
            if (l.text.equals(".end method")) { ended = true; break; }
            pm.bodyLines.add(l.text);
            pm.bodyLineNos.add(l.no);
        }
        if (!ended)
            throw new AsmError(head.no, ".method 缺 .end method: " + pm.name);
        boolean noBody = (pm.accessFlags & (AccessFlags.ABSTRACT.getValue()
                | AccessFlags.NATIVE.getValue())) != 0;
        if (noBody && !pm.bodyLines.isEmpty())
            throw new AsmError(head.no, "abstract/native 方法不应有方法体");
        if (!noBody && pm.bodyLines.isEmpty())
            throw new AsmError(head.no, "方法体为空（abstract/native 请加标志）");
        return pm;
    }

    private static int parseAccessFlags(String[] tok, int from, int to, int line)
            throws AsmError {
        int flags = 0;
        for (int i = from; i < to; i++) {
            String t = tok[i];
            AccessFlags af;
            try {
                af = AccessFlags.valueOf(t.toUpperCase(java.util.Locale.US)
                        .replace('-', '_'));
            } catch (IllegalArgumentException e) {
                throw new AsmError(line, "未知访问标志: " + t);
            }
            flags |= af.getValue();
        }
        return flags;
    }

    /** 类型描述符合法性（原始类型/类/数组，V 仅作返回）。 */
    static boolean isTypeDescriptor(String t) {
        if (t == null || t.isEmpty()) return false;
        int i = 0;
        while (i < t.length() && t.charAt(i) == '[') i++;
        if (i >= t.length()) return false;
        char c = t.charAt(i);
        if ("ZBCSIJFDV".indexOf(c) >= 0) return i == t.length() - 1;
        if (c == 'L') {
            return t.endsWith(";") && t.length() > i + 2
                    && t.indexOf(';') == t.length() - 1
                    && t.indexOf('.') < 0 && t.indexOf(' ') < 0;
        }
        return false;
    }

    private static List<String> parseTypeList(String s, int line)
            throws AsmError {
        List<String> out = new ArrayList<String>();
        int i = 0;
        while (i < s.length()) {
            int start = i;
            while (i < s.length() && s.charAt(i) == '[') i++;
            if (i >= s.length())
                throw new AsmError(line, "参数类型截断: " + s);
            if (s.charAt(i) == 'L') {
                int semi = s.indexOf(';', i);
                if (semi < 0) throw new AsmError(line, "参数类型缺 ; : " + s);
                i = semi + 1;
            } else {
                i++;
            }
            String t = s.substring(start, i);
            if (!isTypeDescriptor(t))
                throw new AsmError(line, "参数类型非法: " + t);
            out.add(t);
        }
        return out;
    }

    private static int typeWords(String t) {
        return ("J".equals(t) || "D".equals(t)) ? 2 : 1;
    }

    // ------------------------------------------------------------ 构建成员

    private static ImmutableClassDef buildClass(ParsedClass pc, Opcodes opcodes,
                                                Set<String> usedRefs,
                                                List<String> warnings)
            throws AsmError {
        usedRefs.add("type:" + pc.type);
        usedRefs.add("type:" + pc.superclass);
        for (String itf : pc.interfaces) usedRefs.add("type:" + itf);
        if (pc.sourceFile != null) usedRefs.add("string:" + pc.sourceFile);
        List<Field> fields = new ArrayList<Field>();
        for (ParsedField pf : pc.fields)
            fields.add(buildField(pc.type, pf, usedRefs));
        List<Method> methods = new ArrayList<Method>();
        for (ParsedMethod pm : pc.methods)
            methods.add(buildMethod(pc.type, pm, opcodes, usedRefs, warnings,
                    null));
        return new ImmutableClassDef(pc.type, pc.accessFlags, pc.superclass,
                pc.interfaces, pc.sourceFile, null, fields, methods);
    }

    private static ImmutableField buildField(String owner, ParsedField pf,
                                             Set<String> usedRefs)
            throws AsmError {
        usedRefs.add("type:" + owner);
        usedRefs.add("type:" + pf.type);
        usedRefs.add("string:" + pf.name);
        EncodedValue init = null;
        if (pf.initialValueText != null) {
            if ((pf.accessFlags & AccessFlags.STATIC.getValue()) == 0)
                throw new AsmError(pf.line, "非 static 字段不能有初始值");
            init = parseEncodedValue(pf.type, pf.initialValueText, pf.line,
                    usedRefs);
        }
        return new ImmutableField(owner, pf.name, pf.type, pf.accessFlags,
                init, null, null);
    }

    private static EncodedValue parseEncodedValue(String type, String text,
                                                  int line,
                                                  Set<String> usedRefs)
            throws AsmError {
        String t = text.trim();
        try {
            if ("Ljava/lang/String;".equals(type)) {
                String v = parseStringLiteral(t, line);
                usedRefs.add("string:" + v);
                return new ImmutableStringEncodedValue(v);
            }
            if (t.equals("null")) return ImmutableNullEncodedValue.INSTANCE;
            switch (type) {
                case "Z": return ImmutableBooleanEncodedValue.forBoolean(
                        t.equals("true") || t.equals("1"));
                case "B": return new ImmutableByteEncodedValue(
                        (byte) parseLongLiteral(t, line));
                case "S": return new ImmutableShortEncodedValue(
                        (short) parseLongLiteral(t, line));
                case "C": return new ImmutableCharEncodedValue(
                        (char) parseLongLiteral(t, line));
                case "I": return new ImmutableIntEncodedValue(
                        (int) parseLongLiteral(t, line));
                case "J": return new ImmutableLongEncodedValue(
                        parseLongLiteral(t, line));
                case "F": return new ImmutableFloatEncodedValue(
                        Float.parseFloat(stripSuffix(t, "fF")));
                case "D": return new ImmutableDoubleEncodedValue(
                        Double.parseDouble(stripSuffix(t, "dD")));
                default:
                    throw new AsmError(line, "字段初始值类型不支持: " + type
                            + "（仅基本类型/String/null）");
            }
        } catch (NumberFormatException e) {
            throw new AsmError(line, "字段初始值非法: " + text);
        }
    }

    private static String stripSuffix(String t, String suffixes) {
        if (t.length() > 1
                && suffixes.indexOf(t.charAt(t.length() - 1)) >= 0)
            return t.substring(0, t.length() - 1);
        return t;
    }

    private static ImmutableMethod buildMethod(String owner, ParsedMethod pm,
                                               Opcodes opcodes,
                                               Set<String> usedRefs,
                                               List<String> warnings,
                                               Method old) throws AsmError {
        usedRefs.add("type:" + owner);
        usedRefs.add("type:" + pm.returnType);
        for (String p : pm.params) usedRefs.add("type:" + p);
        usedRefs.add("string:" + pm.name);
        List<ImmutableMethodParameter> params =
                new ArrayList<ImmutableMethodParameter>();
        if (old != null && old.getParameters() != null
                && old.getParameters().size() == pm.params.size()) {
            // 替换实现时保留原参数名/注解
            for (org.jf.dexlib2.iface.MethodParameter mp : old.getParameters())
                params.add(ImmutableMethodParameter.of(mp));
        } else {
            for (String p : pm.params)
                params.add(new ImmutableMethodParameter(p, null, null));
        }
        MethodImplementation impl = null;
        boolean noBody = (pm.accessFlags & (AccessFlags.ABSTRACT.getValue()
                | AccessFlags.NATIVE.getValue())) != 0;
        if (!noBody)
            impl = assembleBody(owner, pm, opcodes, usedRefs, warnings);
        return new ImmutableMethod(owner, pm.name, params, pm.returnType,
                pm.accessFlags,
                old == null ? null : old.getAnnotations(),
                old == null ? null : old.getHiddenApiRestrictions(), impl);
    }

    // ------------------------------------------------------------ 方法体汇编

    private static final Set<String> REJECTED_OPS = new HashSet<String>(
            Arrays.asList("invoke-custom", "invoke-custom/range",
                    "invoke-polymorphic", "invoke-polymorphic/range",
                    "const-method-handle", "const-method-type"));

    private static final class Item {
        int line;
        String mnemonic;          // 指令；payload 时为 .packed-switch 等
        String operands = "";
        List<String> labels = new ArrayList<String>();
        // payload 数据
        int payloadFirstKey;
        int payloadWidth;
        List<Integer> payloadKeys = new ArrayList<Integer>();
        List<String> payloadTargets = new ArrayList<String>();
        List<Number> payloadValues = new ArrayList<Number>();
        int addr = -1;
        int size = -1;
        Opcode opcode;
        boolean alignNop;
        boolean isPayload() { return mnemonic != null && mnemonic.startsWith("."); }
    }

    private static final class CatchDecl {
        String type; // null = catchall
        String start, end, handler;
        int line;
    }

    private static ImmutableMethodImplementation assembleBody(
            String owner, ParsedMethod pm, Opcodes opcodes,
            Set<String> usedRefs, List<String> warnings) throws AsmError {
        int insWords = pm.isStatic() ? 0 : 1;
        for (String p : pm.params) insWords += typeWords(p);
        int registersDecl = -1, localsDecl = -1;
        List<Item> items = new ArrayList<Item>();
        List<CatchDecl> catches = new ArrayList<CatchDecl>();
        List<String> pendingLabels = new ArrayList<String>();
        boolean debugWarned = false;
        List<String> body = pm.bodyLines;
        List<Integer> nos = pm.bodyLineNos;
        for (int i = 0; i < body.size(); i++) {
            String s = body.get(i).trim();
            int line = nos.get(i);
            // 标签行（可同行跟指令）
            while (s.startsWith(":")) {
                int sp = indexOfWhitespace(s);
                String lab = sp < 0 ? s : s.substring(0, sp);
                pendingLabels.add(lab.substring(1));
                s = sp < 0 ? "" : s.substring(sp).trim();
            }
            if (s.isEmpty()) continue;
            if (s.startsWith(".registers")) {
                registersDecl = parseDirectiveInt(s, line);
            } else if (s.startsWith(".locals")) {
                localsDecl = parseDirectiveInt(s, line);
            } else if (s.startsWith(".catch")) {
                catches.add(parseCatch(s, line));
            } else if (s.startsWith(".packed-switch")
                    || s.startsWith(".sparse-switch")
                    || s.startsWith(".array-data")) {
                Item it = new Item();
                it.line = line;
                it.labels.addAll(pendingLabels);
                pendingLabels.clear();
                String kind = s.split("\\s+")[0];
                it.mnemonic = kind;
                String endMark = ".end " + kind.substring(1);
                if (kind.equals(".packed-switch")) {
                    String[] t = s.split("\\s+");
                    if (t.length != 2)
                        throw new AsmError(line, ".packed-switch 须带首键: " + s);
                    it.payloadFirstKey = (int) parseLongLiteral(t[1], line);
                } else if (kind.equals(".array-data")) {
                    String[] t = s.split("\\s+");
                    if (t.length != 2)
                        throw new AsmError(line, ".array-data 须带元素宽度: " + s);
                    it.payloadWidth = (int) parseLongLiteral(t[1], line);
                    if (it.payloadWidth != 1 && it.payloadWidth != 2
                            && it.payloadWidth != 4 && it.payloadWidth != 8)
                        throw new AsmError(line, ".array-data 宽度须 1/2/4/8: "
                                + it.payloadWidth);
                }
                boolean ended = false;
                while (++i < body.size()) {
                    String ps = body.get(i).trim();
                    int pline = nos.get(i);
                    if (ps.equals(endMark)) { ended = true; break; }
                    if (kind.equals(".packed-switch")) {
                        if (!ps.startsWith(":"))
                            throw new AsmError(pline,
                                    ".packed-switch 条目须为标签: " + ps);
                        it.payloadTargets.add(ps.substring(1).split("\\s+")[0]);
                    } else if (kind.equals(".sparse-switch")) {
                        int arrow = ps.indexOf("->");
                        if (arrow < 0)
                            throw new AsmError(pline,
                                    ".sparse-switch 条目须为 key -> :label: " + ps);
                        it.payloadKeys.add((int) parseLongLiteral(
                                ps.substring(0, arrow).trim(), pline));
                        String lab = ps.substring(arrow + 2).trim();
                        if (!lab.startsWith(":"))
                            throw new AsmError(pline,
                                    ".sparse-switch 目标须为标签: " + ps);
                        it.payloadTargets.add(lab.substring(1).split("\\s+")[0]);
                    } else {
                        for (String v : ps.split("[,\\s]+")) {
                            if (v.isEmpty()) continue;
                            it.payloadValues.add(parseArrayValue(
                                    v, it.payloadWidth, pline));
                        }
                    }
                }
                if (!ended)
                    throw new AsmError(line, kind + " 缺 " + endMark);
                if (kind.equals(".sparse-switch")) {
                    // dex 要求 sparse 键严格递增
                    List<Integer> order = new ArrayList<Integer>();
                    for (int k = 0; k < it.payloadKeys.size(); k++) order.add(k);
                    final List<Integer> keys = it.payloadKeys;
                    Collections.sort(order, new Comparator<Integer>() {
                        public int compare(Integer a, Integer b) {
                            return keys.get(a).compareTo(keys.get(b));
                        }
                    });
                    List<Integer> nk = new ArrayList<Integer>();
                    List<String> nt = new ArrayList<String>();
                    for (int k : order) {
                        nk.add(it.payloadKeys.get(k));
                        nt.add(it.payloadTargets.get(k));
                    }
                    for (int k = 1; k < nk.size(); k++)
                        if (nk.get(k).equals(nk.get(k - 1)))
                            throw new AsmError(line,
                                    ".sparse-switch 键重复: " + nk.get(k));
                    it.payloadKeys = nk;
                    it.payloadTargets = nt;
                }
                items.add(it);
            } else if (s.startsWith(".line") || s.startsWith(".prologue")
                    || s.startsWith(".epilogue") || s.startsWith(".local")
                    || s.startsWith(".end local")
                    || s.startsWith(".restart local")) {
                if (!debugWarned) {
                    warnings.add("debug 指令（.line/.local 等）已忽略，"
                            + "补丁方法 debug_info 丢弃");
                    debugWarned = true;
                }
            } else if (s.startsWith(".param") || s.startsWith(".annotation")
                    || s.startsWith(".subannotation")) {
                throw new AsmError(line, "注解不支持（dexlib2 后端子集）: " + s);
            } else if (s.startsWith(".")) {
                throw new AsmError(line, "未识别指令: " + s);
            } else {
                Item it = new Item();
                it.line = line;
                it.labels.addAll(pendingLabels);
                pendingLabels.clear();
                int sp = indexOfWhitespace(s);
                it.mnemonic = sp < 0 ? s : s.substring(0, sp);
                it.operands = sp < 0 ? "" : s.substring(sp).trim();
                items.add(it);
            }
        }
        if (items.isEmpty())
            throw new AsmError(pm.line, "方法体无指令");
        int registers;
        if (registersDecl >= 0) registers = registersDecl;
        else if (localsDecl >= 0) registers = localsDecl + insWords;
        else throw new AsmError(pm.line, "缺 .registers/.locals");
        if (registers < insWords || registers > 65535)
            throw new AsmError(pm.line, ".registers=" + registers
                    + " 与参数字数 " + insWords + " 不符或超限");

        // 定址：指令大小 + payload 4 字节对齐（奇地址前插 nop）
        Map<String, Integer> labelAddr = new HashMap<String, Integer>();
        int addr = 0;
        for (Item it : items) {
            if (it.isPayload()) {
                it.alignNop = (addr % 2 != 0);
                if (it.alignNop) addr += 1;
                it.size = payloadSize(it);
            } else {
                it.opcode = resolveOpcode(it, registers, insWords, opcodes);
                // dexlib2 Format.size 是字节数，code units = size/2
                it.size = it.opcode.format.size / 2;
            }
            it.addr = addr;
            for (String lab : it.labels) {
                if (labelAddr.put(lab, addr) != null)
                    throw new AsmError(it.line, "标签重复: :" + lab);
            }
            addr += it.size;
        }
        for (String lab : pendingLabels) {
            if (labelAddr.put(lab, addr) != null)
                throw new AsmError(pm.line, "标签重复: :" + lab);
        }
        int totalUnits = addr;

        List<Instruction> insns = new ArrayList<Instruction>();
        for (Item it : items) {
            if (it.alignNop) insns.add(new ImmutableInstruction10x(Opcode.NOP));
            insns.add(buildInstruction(it, registers, insWords, labelAddr,
                    totalUnits, usedRefs));
        }
        List<TryBlock<? extends ExceptionHandler>> tries =
                buildTryBlocks(catches, labelAddr, totalUnits, usedRefs);
        return new ImmutableMethodImplementation(registers, insns, tries, null);
    }

    private static int payloadSize(Item it) {
        if (it.mnemonic.equals(".packed-switch"))
            return 4 + 2 * it.payloadTargets.size();
        if (it.mnemonic.equals(".sparse-switch"))
            return 2 + 4 * it.payloadTargets.size();
        int bytes = it.payloadValues.size() * it.payloadWidth;
        return 4 + (bytes + 1) / 2;
    }

    private static Number parseArrayValue(String v, int width, int line)
            throws AsmError {
        String t = v;
        // baksmali 宽度后缀 t/s/l
        if (t.length() > 1 && "tsl".indexOf(t.charAt(t.length() - 1)) >= 0
                && !t.endsWith("0x"))
            t = t.substring(0, t.length() - 1);
        long val = parseLongLiteral(t, line);
        switch (width) {
            case 1: return Byte.valueOf((byte) val);
            case 2: return Short.valueOf((short) val);
            case 4: return Integer.valueOf((int) val);
            default: return Long.valueOf(val);
        }
    }

    private static CatchDecl parseCatch(String s, int line) throws AsmError {
        // .catch Lx; {:a .. :b} :h  /  .catchall {:a .. :b} :h
        CatchDecl cd = new CatchDecl();
        cd.line = line;
        int lb = s.indexOf('{');
        int rb = s.indexOf('}', lb < 0 ? 0 : lb);
        if (lb < 0 || rb < 0)
            throw new AsmError(line, ".catch 格式非法: " + s);
        String head = s.substring(0, lb).trim();
        if (head.equals(".catchall")) {
            cd.type = null;
        } else if (head.startsWith(".catch ")) {
            cd.type = head.substring(".catch ".length()).trim();
            if (!cd.type.startsWith("L") || !isTypeDescriptor(cd.type))
                throw new AsmError(line, ".catch 异常类型非法: " + cd.type);
        } else {
            throw new AsmError(line, ".catch 格式非法: " + s);
        }
        String range = s.substring(lb + 1, rb).trim();
        String[] parts = range.split("\\.\\.");
        if (parts.length != 2)
            throw new AsmError(line, ".catch 范围非法: " + s);
        cd.start = labelName(parts[0].trim(), line);
        cd.end = labelName(parts[1].trim(), line);
        cd.handler = labelName(s.substring(rb + 1).trim(), line);
        return cd;
    }

    private static String labelName(String s, int line) throws AsmError {
        if (!s.startsWith(":") || s.length() < 2)
            throw new AsmError(line, "标签非法: " + s);
        return s.substring(1).split("\\s+")[0];
    }

    private static int parseDirectiveInt(String s, int line) throws AsmError {
        String[] t = s.split("\\s+");
        if (t.length != 2) throw new AsmError(line, "指令格式非法: " + s);
        try {
            return Integer.parseInt(t[1]);
        } catch (NumberFormatException e) {
            throw new AsmError(line, "指令数字非法: " + s);
        }
    }

    private static Opcode resolveOpcode(Item it, int registers, int insWords,
                                        Opcodes opcodes) throws AsmError {
        String m = it.mnemonic;
        if (REJECTED_OPS.contains(m))
            throw new AsmError(it.line, "指令不支持（dexlib2 后端子集）: " + m);
        if (m.equals("move") || m.equals("move-wide")
                || m.equals("move-object")) {
            List<String> ops = splitOperands(it.operands, it.line);
            if (ops.size() != 2)
                throw new AsmError(it.line, m + " 须 2 个寄存器");
            int a = parseReg(ops.get(0), it, registers, insWords);
            int b = parseReg(ops.get(1), it, registers, insWords);
            String variant = (a <= 15 && b <= 15) ? m
                    : (a <= 255 ? m + "/from16" : m + "/16");
            Opcode op = opcodes.getOpcodeByName(variant);
            if (op == null) throw new AsmError(it.line, "未知指令: " + variant);
            return op;
        }
        Opcode op = opcodes.getOpcodeByName(m);
        if (op == null)
            throw new AsmError(it.line, "未知/不支持指令: " + m);
        if (op.odexOnly())
            throw new AsmError(it.line, "odex 专用指令拒绝: " + m);
        return op;
    }

    private static List<TryBlock<? extends ExceptionHandler>> buildTryBlocks(
            List<CatchDecl> catches, Map<String, Integer> labelAddr,
            int totalUnits, Set<String> usedRefs) throws AsmError {
        List<TryBlock<? extends ExceptionHandler>> out =
                new ArrayList<TryBlock<? extends ExceptionHandler>>();
        if (catches.isEmpty()) return out;
        // 校验范围；部分重叠（交叉）拒绝，嵌套按边界切段合并 handler
        int n = catches.size();
        int[] starts = new int[n], ends = new int[n], handlers = new int[n];
        for (int i = 0; i < n; i++) {
            CatchDecl cd = catches.get(i);
            starts[i] = requireLabel(labelAddr, cd.start, cd.line);
            ends[i] = requireLabel(labelAddr, cd.end, cd.line);
            handlers[i] = requireLabel(labelAddr, cd.handler, cd.line);
            if (starts[i] >= ends[i] || ends[i] > totalUnits
                    || handlers[i] >= totalUnits)
                throw new AsmError(cd.line, ".catch 范围非法: " + starts[i]
                        + ".." + ends[i] + " handler " + handlers[i]
                        + " total " + totalUnits);
            if (cd.type != null) usedRefs.add("type:" + cd.type);
            for (int j = 0; j < i; j++) {
                boolean cross = (starts[i] < starts[j] && starts[j] < ends[i]
                        && ends[i] < ends[j])
                        || (starts[j] < starts[i] && starts[i] < ends[j]
                        && ends[j] < ends[i]);
                if (cross)
                    throw new AsmError(cd.line,
                            ".catch 范围部分重叠（交叉），拒绝");
            }
        }
        java.util.TreeSet<Integer> bounds = new java.util.TreeSet<Integer>();
        for (int i = 0; i < n; i++) { bounds.add(starts[i]); bounds.add(ends[i]); }
        List<Integer> pts = new ArrayList<Integer>(bounds);
        // 相邻同 handler 段合并
        int segStart = -1;
        List<ExceptionHandler> segHandlers = null;
        String segKey = null;
        for (int p = 0; p + 1 < pts.size(); p++) {
            int a = pts.get(p), b = pts.get(p + 1);
            List<Integer> covering = new ArrayList<Integer>();
            for (int i = 0; i < n; i++)
                if (starts[i] <= a && ends[i] >= b) covering.add(i);
            if (covering.isEmpty()) {
                if (segStart >= 0) {
                    out.add(new ImmutableTryBlock(segStart, a - segStart,
                            segHandlers));
                    segStart = -1; segHandlers = null; segKey = null;
                }
                continue;
            }
            // 内层（范围小）优先，catchall 最后，同类型去重
            Collections.sort(covering, new Comparator<Integer>() {
                public int compare(Integer x, Integer y) {
                    int rx = ends[x] - starts[x], ry = ends[y] - starts[y];
                    if (rx != ry) return rx - ry;
                    boolean cx = catches.get(x).type == null;
                    boolean cy = catches.get(y).type == null;
                    if (cx != cy) return cx ? 1 : -1;
                    return x - y;
                }
            });
            List<ExceptionHandler> hs = new ArrayList<ExceptionHandler>();
            Set<String> seenTypes = new HashSet<String>();
            StringBuilder key = new StringBuilder();
            for (int i : covering) {
                String t = catches.get(i).type;
                if (!seenTypes.add(t == null ? "" : t)) continue;
                hs.add(new ImmutableExceptionHandler(t, handlers[i]));
                key.append(t).append('@').append(handlers[i]).append(';');
            }
            if (segStart >= 0 && key.toString().equals(segKey)) {
                // 延长当前段（不落盘，等段尾）
            } else {
                if (segStart >= 0)
                    out.add(new ImmutableTryBlock(segStart, a - segStart,
                            segHandlers));
                segStart = a;
                segHandlers = hs;
                segKey = key.toString();
            }
            if (p + 2 == pts.size() && segStart >= 0) {
                out.add(new ImmutableTryBlock(segStart, b - segStart,
                        segHandlers));
                segStart = -1;
            }
        }
        return out;
    }

    private static int requireLabel(Map<String, Integer> labelAddr,
                                    String name, int line) throws AsmError {
        Integer a = labelAddr.get(name);
        if (a == null) throw new AsmError(line, "标签未定义: :" + name);
        return a;
    }

    private static Instruction buildInstruction(Item it, int registers,
                                                int insWords,
                                                Map<String, Integer> labelAddr,
                                                int totalUnits,
                                                Set<String> usedRefs)
            throws AsmError {
        if (it.isPayload()) {
            if (it.mnemonic.equals(".array-data"))
                return new ImmutableArrayPayload(it.payloadWidth,
                        it.payloadValues);
            List<SwitchElement> els = new ArrayList<SwitchElement>();
            // payload 元素偏移相对 switch 指令地址；此处先存目标绝对地址，
            // 由引用它的 31t 指令在下方无法回改——故 payload 构建时需要
            // switch 地址：约定 switch 指令把其地址记在 labelAddr 特殊键，
            // 见 buildInstruction 31t 分支预扫描（assembleBody 已定址）。
            for (int i = 0; i < it.payloadTargets.size(); i++) {
                int key = it.mnemonic.equals(".packed-switch")
                        ? it.payloadFirstKey + i : it.payloadKeys.get(i);
                int target = requireLabel(labelAddr, it.payloadTargets.get(i),
                        it.line);
                int switchAddr = switchAddrFor(it, labelAddr);
                els.add(new ImmutableSwitchElement(key, target - switchAddr));
            }
            return it.mnemonic.equals(".packed-switch")
                    ? new ImmutablePackedSwitchPayload(els)
                    : new ImmutableSparseSwitchPayload(els);
        }
        Opcode op = it.opcode;
        List<String> ops = splitOperands(it.operands, it.line);
        switch (op.format) {
            case Format10x:
                expectOps(it, ops, 0);
                return new ImmutableInstruction10x(op);
            case Format11x:
                expectOps(it, ops, 1);
                return new ImmutableInstruction11x(op,
                        reg(it, ops.get(0), registers, insWords));
            case Format12x:
                expectOps(it, ops, 2);
                return new ImmutableInstruction12x(op,
                        reg(it, ops.get(0), registers, insWords),
                        reg(it, ops.get(1), registers, insWords));
            case Format11n:
                expectOps(it, ops, 2);
                return new ImmutableInstruction11n(op,
                        reg(it, ops.get(0), registers, insWords),
                        checkedLiteral(it, ops.get(1), -8, 7));
            case Format21s:
                expectOps(it, ops, 2);
                return new ImmutableInstruction21s(op,
                        reg(it, ops.get(0), registers, insWords),
                        checkedLiteral(it, ops.get(1), -32768, 32767));
            case Format31i:
                expectOps(it, ops, 2);
                return new ImmutableInstruction31i(op,
                        reg(it, ops.get(0), registers, insWords),
                        (int) parseLongLiteral(ops.get(1), it.line));
            case Format21ih: {
                expectOps(it, ops, 2);
                long lit = parseLongLiteral(ops.get(1), it.line);
                if ((lit & 0xffffL) != 0)
                    throw new AsmError(it.line,
                            "const/high16 字面量低 16 位须为 0: " + ops.get(1));
                return new ImmutableInstruction21ih(op,
                        reg(it, ops.get(0), registers, insWords), (int) lit);
            }
            case Format21lh: {
                expectOps(it, ops, 2);
                long lit = parseLongLiteral(ops.get(1), it.line);
                if ((lit & 0xffffffffffffL) != 0)
                    throw new AsmError(it.line,
                            "const-wide/high16 字面量低 48 位须为 0: "
                            + ops.get(1));
                return new ImmutableInstruction21lh(op,
                        reg(it, ops.get(0), registers, insWords), lit);
            }
            case Format51l:
                expectOps(it, ops, 2);
                return new ImmutableInstruction51l(op,
                        reg(it, ops.get(0), registers, insWords),
                        parseLongLiteral(ops.get(1), it.line));
            case Format21c:
                expectOps(it, ops, 2);
                return new ImmutableInstruction21c(op,
                        reg(it, ops.get(0), registers, insWords),
                        parseReference(it, ops.get(1), usedRefs));
            case Format31c:
                expectOps(it, ops, 2);
                return new ImmutableInstruction31c(op,
                        reg(it, ops.get(0), registers, insWords),
                        parseReference(it, ops.get(1), usedRefs));
            case Format22c:
                expectOps(it, ops, 3);
                return new ImmutableInstruction22c(op,
                        reg(it, ops.get(0), registers, insWords),
                        reg(it, ops.get(1), registers, insWords),
                        parseReference(it, ops.get(2), usedRefs));
            case Format35c: {
                expectOps(it, ops, 2);
                int[] regs = parseRegList(it, ops.get(0), registers, insWords);
                if (regs.length > 5)
                    throw new AsmError(it.line, it.mnemonic
                            + " 寄存器数 >5，请用 /range");
                int[] r = new int[5];
                System.arraycopy(regs, 0, r, 0, regs.length);
                return new ImmutableInstruction35c(op, regs.length,
                        r[0], r[1], r[2], r[3], r[4],
                        parseReference(it, ops.get(1), usedRefs));
            }
            case Format3rc: {
                expectOps(it, ops, 2);
                int[] regs = parseRegList(it, ops.get(0), registers, insWords);
                int start = regs.length == 0 ? 0 : regs[0];
                for (int i = 1; i < regs.length; i++)
                    if (regs[i] != start + i)
                        throw new AsmError(it.line, it.mnemonic
                                + " /range 寄存器须连续");
                return new ImmutableInstruction3rc(op, regs.length, start,
                        parseReference(it, ops.get(1), usedRefs));
            }
            case Format10t:
                expectOps(it, ops, 1);
                return new ImmutableInstruction10t(op,
                        branchOffset(it, ops.get(0), labelAddr));
            case Format20t:
                expectOps(it, ops, 1);
                return new ImmutableInstruction20t(op,
                        branchOffset(it, ops.get(0), labelAddr));
            case Format30t:
                expectOps(it, ops, 1);
                return new ImmutableInstruction30t(op,
                        branchOffset(it, ops.get(0), labelAddr));
            case Format21t:
                expectOps(it, ops, 2);
                return new ImmutableInstruction21t(op,
                        reg(it, ops.get(0), registers, insWords),
                        branchOffset(it, ops.get(1), labelAddr));
            case Format22t:
                expectOps(it, ops, 3);
                return new ImmutableInstruction22t(op,
                        reg(it, ops.get(0), registers, insWords),
                        reg(it, ops.get(1), registers, insWords),
                        branchOffset(it, ops.get(2), labelAddr));
            case Format31t: {
                expectOps(it, ops, 2);
                int target = requireLabel(labelAddr,
                        labelName(ops.get(1).trim(), it.line), it.line);
                // 记录 switch 地址供 payload 元素偏移换算（payload 在后构建）
                Integer prevSwitch = labelAddr.put(
                        SWITCH_ADDR_PREFIX + target, Integer.valueOf(it.addr));
                if (prevSwitch != null && prevSwitch.intValue() != it.addr
                        && !it.mnemonic.equals("fill-array-data"))
                    throw new AsmError(it.line,
                            "同一 switch payload 被多条 switch 指令引用，"
                            + "元素偏移无法同时相对两处，拒绝");
                return new ImmutableInstruction31t(op,
                        reg(it, ops.get(0), registers, insWords),
                        target - it.addr);
            }
            case Format23x:
                expectOps(it, ops, 3);
                return new ImmutableInstruction23x(op,
                        reg(it, ops.get(0), registers, insWords),
                        reg(it, ops.get(1), registers, insWords),
                        reg(it, ops.get(2), registers, insWords));
            case Format22s:
                expectOps(it, ops, 3);
                return new ImmutableInstruction22s(op,
                        reg(it, ops.get(0), registers, insWords),
                        reg(it, ops.get(1), registers, insWords),
                        checkedLiteral(it, ops.get(2), -32768, 32767));
            case Format22b:
                expectOps(it, ops, 3);
                return new ImmutableInstruction22b(op,
                        reg(it, ops.get(0), registers, insWords),
                        reg(it, ops.get(1), registers, insWords),
                        checkedLiteral(it, ops.get(2), -128, 127));
            case Format22x:
                expectOps(it, ops, 2);
                return new ImmutableInstruction22x(op,
                        reg(it, ops.get(0), registers, insWords),
                        reg(it, ops.get(1), registers, insWords));
            case Format32x:
                expectOps(it, ops, 2);
                return new ImmutableInstruction32x(op,
                        reg(it, ops.get(0), registers, insWords),
                        reg(it, ops.get(1), registers, insWords));
            default:
                throw new AsmError(it.line, "指令格式不支持: " + it.mnemonic
                        + " (" + op.format + ")");
        }
    }

    private static final String SWITCH_ADDR_PREFIX = "\u0000switch@";

    private static int switchAddrFor(Item payload,
                                     Map<String, Integer> labelAddr)
            throws AsmError {
        Integer a = labelAddr.get(SWITCH_ADDR_PREFIX + payload.addr);
        if (a == null)
            throw new AsmError(payload.line,
                    "switch payload 无引用它的 packed/sparse-switch 指令"
                    + "（或 payload 位于 switch 之前）");
        return a;
    }

    private static int checkedLiteral(Item it, String s, long min, long max)
            throws AsmError {
        long v = parseLongLiteral(s, it.line);
        if (v < min || v > max)
            throw new AsmError(it.line, it.mnemonic + " 字面量越界 "
                    + v + "（" + min + ".." + max + "）");
        return (int) v;
    }

    private static int branchOffset(Item it, String label,
                                    Map<String, Integer> labelAddr)
            throws AsmError {
        int target = requireLabel(labelAddr, labelName(label.trim(), it.line),
                it.line);
        return target - it.addr;
    }

    private static void expectOps(Item it, List<String> ops, int n)
            throws AsmError {
        if (ops.size() != n)
            throw new AsmError(it.line, it.mnemonic + " 须 " + n
                    + " 个操作数，实际 " + ops.size() + ": " + it.operands);
    }

    private static int reg(Item it, String s, int registers, int insWords)
            throws AsmError {
        return parseReg(s.trim(), it, registers, insWords);
    }

    private static int parseReg(String s, Item it, int registers, int insWords)
            throws AsmError {
        if (s.length() < 2 || (s.charAt(0) != 'v' && s.charAt(0) != 'p'))
            throw new AsmError(it.line, "寄存器非法: " + s);
        int n;
        try {
            n = Integer.parseInt(s.substring(1));
        } catch (NumberFormatException e) {
            throw new AsmError(it.line, "寄存器非法: " + s);
        }
        int r = s.charAt(0) == 'p' ? registers - insWords + n : n;
        if (r < 0 || r >= registers)
            throw new AsmError(it.line, "寄存器越界: " + s + " -> v" + r
                    + "（registers=" + registers + "）");
        return r;
    }

    private static int[] parseRegList(Item it, String s, int registers,
                                      int insWords) throws AsmError {
        String t = s.trim();
        if (!t.startsWith("{") || !t.endsWith("}"))
            throw new AsmError(it.line, "寄存器列表须 {..}: " + s);
        String inner = t.substring(1, t.length() - 1).trim();
        if (inner.isEmpty()) return new int[0];
        if (inner.contains("..")) {
            String[] parts = inner.split("\\.\\.");
            if (parts.length != 2)
                throw new AsmError(it.line, "寄存器范围非法: " + s);
            int a = parseReg(parts[0].trim(), it, registers, insWords);
            int b = parseReg(parts[1].trim(), it, registers, insWords);
            if (b < a) throw new AsmError(it.line, "寄存器范围倒置: " + s);
            int[] out = new int[b - a + 1];
            for (int i = 0; i < out.length; i++) out[i] = a + i;
            return out;
        }
        String[] parts = inner.split(",");
        int[] out = new int[parts.length];
        for (int i = 0; i < parts.length; i++)
            out[i] = parseReg(parts[i].trim(), it, registers, insWords);
        return out;
    }

    /** 按顶层逗号切操作数（字符串/花括号内逗号不切）。 */
    static List<String> splitOperands(String s, int line) throws AsmError {
        List<String> out = new ArrayList<String>();
        if (s == null || s.trim().isEmpty()) return out;
        boolean inStr = false;
        int depth = 0, start = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (inStr) {
                if (c == '\\') i++;
                else if (c == '"') inStr = false;
            } else if (c == '"') inStr = true;
            else if (c == '{') depth++;
            else if (c == '}') depth--;
            else if (c == ',' && depth == 0) {
                out.add(s.substring(start, i).trim());
                start = i + 1;
            }
        }
        if (inStr) throw new AsmError(line, "字符串未闭合: " + s);
        out.add(s.substring(start).trim());
        return out;
    }

    private static Reference parseReference(Item it, String s,
                                            Set<String> usedRefs)
            throws AsmError {
        String t = s.trim();
        if (t.startsWith("\"")) {
            String v = parseStringLiteral(t, it.line);
            usedRefs.add("string:" + v);
            return new ImmutableStringReference(v);
        }
        int arrow = t.indexOf("->");
        if (arrow > 0) {
            String owner = t.substring(0, arrow);
            String rest = t.substring(arrow + 2);
            if (!isTypeDescriptor(owner))
                throw new AsmError(it.line, "引用属主类型非法: " + owner);
            usedRefs.add("type:" + owner);
            int lp = rest.indexOf('(');
            if (lp >= 0) {
                int rp = rest.indexOf(')', lp);
                if (rp < 0) throw new AsmError(it.line, "方法引用非法: " + t);
                String name = rest.substring(0, lp);
                List<String> params = parseTypeList(
                        rest.substring(lp + 1, rp), it.line);
                String ret = rest.substring(rp + 1);
                if (!isTypeDescriptor(ret))
                    throw new AsmError(it.line, "方法返回类型非法: " + ret);
                usedRefs.add("type:" + ret);
                for (String p : params) usedRefs.add("type:" + p);
                usedRefs.add("string:" + name);
                usedRefs.add("method:" + owner + "->" + name
                        + "(" + join(params) + ")" + ret);
                return new ImmutableMethodReference(owner, name, params, ret);
            }
            int colon = rest.lastIndexOf(':');
            if (colon <= 0) throw new AsmError(it.line, "字段引用非法: " + t);
            String name = rest.substring(0, colon);
            String type = rest.substring(colon + 1);
            if (!isTypeDescriptor(type))
                throw new AsmError(it.line, "字段类型非法: " + type);
            usedRefs.add("type:" + type);
            usedRefs.add("string:" + name);
            usedRefs.add("field:" + owner + "->" + name + ":" + type);
            return new ImmutableFieldReference(owner, name, type);
        }
        if (isTypeDescriptor(t)) {
            usedRefs.add("type:" + t);
            return new ImmutableTypeReference(t);
        }
        throw new AsmError(it.line, "引用非法: " + t);
    }

    private static String join(List<String> parts) {
        StringBuilder sb = new StringBuilder();
        for (String p : parts) sb.append(p);
        return sb.toString();
    }

    private static int indexOfWhitespace(String s) {
        for (int i = 0; i < s.length(); i++)
            if (Character.isWhitespace(s.charAt(i))) return i;
        return -1;
    }

    /** 整型字面量：十进制/0x 十六进制，负号，L 后缀；浮点位模式不处理。 */
    static long parseLongLiteral(String s, int line) throws AsmError {
        String t = s.trim();
        if (t.startsWith("#")) t = t.substring(1);
        if (t.endsWith("L") || t.endsWith("l"))
            t = t.substring(0, t.length() - 1);
        boolean neg = false;
        if (t.startsWith("-")) { neg = true; t = t.substring(1); }
        else if (t.startsWith("+")) t = t.substring(1);
        try {
            long v;
            if (t.startsWith("0x") || t.startsWith("0X"))
                v = Long.parseUnsignedLong(t.substring(2), 16);
            else
                v = Long.parseLong(t, 10);
            return neg ? -v : v;
        } catch (NumberFormatException e) {
            // const 浮点字面量（如 1.5f）按位模式
            try {
                if (t.endsWith("f") || t.endsWith("F")) {
                    float f = Float.parseFloat((neg ? "-" : "")
                            + t.substring(0, t.length() - 1));
                    return Float.floatToRawIntBits(f) & 0xffffffffL;
                }
                double d = Double.parseDouble((neg ? "-" : "") + t);
                return Double.doubleToRawLongBits(d);
            } catch (NumberFormatException e2) {
                throw new AsmError(line, "数字字面量非法: " + s);
            }
        }
    }

    /** smali 字符串字面量（含转义）解析。 */
    static String parseStringLiteral(String s, int line) throws AsmError {
        String t = s.trim();
        if (t.length() < 2 || t.charAt(0) != '"'
                || t.charAt(t.length() - 1) != '"')
            throw new AsmError(line, "字符串字面量非法: " + s);
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i < t.length() - 1; i++) {
            char c = t.charAt(i);
            if (c != '\\') { sb.append(c); continue; }
            if (++i >= t.length() - 1)
                throw new AsmError(line, "字符串转义截断: " + s);
            char e = t.charAt(i);
            switch (e) {
                case 'n': sb.append('\n'); break;
                case 'r': sb.append('\r'); break;
                case 't': sb.append('\t'); break;
                case 'b': sb.append('\b'); break;
                case 'f': sb.append('\f'); break;
                case '"': sb.append('"'); break;
                case '\'': sb.append('\''); break;
                case '\\': sb.append('\\'); break;
                case 'u': {
                    if (i + 4 >= t.length())
                        throw new AsmError(line, "字符串 \\u 转义非法: " + s);
                    try {
                        sb.append((char) Integer.parseInt(
                                t.substring(i + 1, i + 5), 16));
                    } catch (NumberFormatException ex) {
                        throw new AsmError(line, "字符串 \\u 转义非法: " + s);
                    }
                    i += 4;
                    break;
                }
                default:
                    throw new AsmError(line, "字符串转义不支持: \\" + e);
            }
        }
        return sb.toString();
    }
}

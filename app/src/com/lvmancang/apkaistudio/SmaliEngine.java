package com.lvmancang.apkaistudio;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Smali 风格导出 / 文本校验 / 方法级原地补丁。纯 Java、无 Android 依赖，Java 8 语法。
 *
 * <p>定位：这不是 baksmali/smali 的完整替代，而是与本工程 DexIndex/DexTools 配套的
 * 可靠子集。导出复用 {@link DexIndex} 的反汇编（分支偏移转标签、字面量去 {@code #} 前缀）；
 * 补丁把子集指令汇编回 dex 并用 {@link DexTools#validateError} 复检后才算成功。</p>
 *
 * <p><b>补丁的硬边界（超出直接拒绝，绝不假成功）：</b></p>
 * <ul>
 *   <li>新指令不长于原 insnsSize 时原地补丁（短了 nop 填充）；更长时：
 *       带 map_list 的真实 dex 走 data 区重建（DexRebuild 整文件重排、
 *       目标 code_item 原位扩容、全偏移与 map_list 修正、条目数不变，
 *       v4.4.1 第2阶段）；无 map_list 的合成 dex 走旧重定位追加。
 *       重建不支持的结构（link_data/hiddenapi/未知 section/不平铺/
 *       偏移不指向已知条目）明确拒绝，不假成功。</li>
 *   <li>引用（字符串/类型/字段/方法）必须已存在于该 dex 的 id 池中；不新增 id 条目
 *       （新增需重排 id 表并修正全 dex 索引）。</li>
 *   <li>try/catch 支持嵌套（拆片段）/相邻子集：.catch/.catchall {:start .. :end} :handler
 *       解析、导出与 handler 表编码（同范围多 catch 合并一个 try_item）；
 *       move-exception 只允许在 handler 入口。部分重叠（交叉）try 拒绝（不假成功）。</li>
 *   <li>switch / fill-array-data payload、invoke-custom、invoke-polymorphic、
 *       const-method-handle/type 不支持汇编；导出时以
 *       {@code SMALI-EXPORT-UNSUPPORTED} 注释标出，含该标记的文本拒绝补丁，
 *       避免静默丢指令。</li>
 *   <li>访问标志、注解、debug_info、静态字段初始值不导出、不修改；新代码长度变化时
 *       debug_info_off 清零（旧行号表与新代码对不上，保留更危险）。</li>
 * </ul>
 *
 * <p>支持汇编的指令见 {@link #SUPPORTED_NOTE}。校验（{@link #validateSmali}）与补丁
 * 共用同一解析/汇编路径：校验时不查引用是否存在于某个 dex（只查格式），补丁时查。</p>
 *
 * <p>示例（集成方接线参考）：</p>
 * <pre>
 * String smali = SmaliEngine.exportMethod(dex, "Lcom/example/Main;", "run", "()V");
 * SmaliEngine.ValidationResult v = SmaliEngine.validateSmali(smali);
 * if (!v.ok) { // v.issues 带行号
 * }
 * SmaliEngine.PatchResult r = SmaliEngine.patchMethodFile(
 *         new File(ws, "classes.dex"), "Lcom/example/Main;", "run", "()V", editedSmali);
 * if (r.ok) { // 已快照到 r.snapshotPath 并原子写回；r.newDex 为新字节
 * } else { // 文件未动，r.error 说明原因
 * }
 * </pre>
 */
public class SmaliEngine {

    /** 支持汇编的指令范围（桥接层应原样透传，避免误以为完整 smali）。 */
    public static final String SUPPORTED_NOTE =
            "smali 补丁汇编支持子集：nop/move 全族(含 /from16、/16)/move-result 全族/"
            + "return 全族/const/4、const/16、const、const/high16、"
            + "const-wide/16、const-wide/32、const-wide、const-wide/high16/"
            + "const-string、const-string/jumbo、const-class/monitor-enter/exit/"
            + "check-cast/instance-of/array-length/new-instance/new-array/"
            + "filled-new-array(/range)/throw/goto、goto/16、goto/32/if 全族/cmp 全族/"
            + "aget/aput 全族/iget/iput/sget/sput 全族/invoke-virtual/super/direct/"
            + "static/interface 及 /range/一元运算(0x7b-0x8f)/二元运算(0x90-0xaf)/"
            + "二元 /2addr(0xb0-0xcf)/lit16(0xd0-0xd7)/lit8(0xd8-0xe2)。"
            + "try/catch 嵌套/相邻子集：.catch/.catchall {:start .. :end} :handler，"
            + "move-exception 只在 handler 入口。"
            + "不支持：packed/sparse-switch、fill-array-data、invoke-custom(/range)、"
            + "invoke-polymorphic(/range)、const-method-handle、const-method-type、"
            + "注解等指令外结构、部分重叠 try。引用须已存在于 dex id 池；新代码更长或含 try/catch 时带 map_list 的真实 dex 走 data 区重建（整文件重排+全偏移修正，link_data/hiddenapi/未知 section 明确拒绝），无 map_list 走重定位追加。";

    /** 导出文本中标记未覆盖指令的注释关键字；含此标记的文本拒绝补丁。 */
    public static final String UNSUPPORTED_MARKER = "SMALI-EXPORT-UNSUPPORTED";

    // ------------------------------------------------------------------ 结果类型

    /** 一条校验问题（行号 1 起；0 表示全文级问题）。 */
    public static class Issue {
        public int line;
        public boolean error;
        public String message;

        public Issue(int line, boolean error, String message) {
            this.line = line;
            this.error = error;
            this.message = message;
        }

        @Override public String toString() {
            return (error ? "ERROR" : "WARN") + " line " + line + ": " + message;
        }
    }

    /** validateSmali 结果。ok = 无 error 级问题（warning 不影响 ok）。 */
    public static class ValidationResult {
        public boolean ok;
        /** class / method / body（无 .class/.method 头的指令片段）。 */
        public String kind = "";
        public List<Issue> issues = new ArrayList<Issue>();
        /** method/body 模式下汇编出的指令单元数（校验失败时为 -1）。 */
        public int insnsSize = -1;
        /** 解析到的 .registers（.locals 换算后）；未知为 -1。 */
        public int registers = -1;

        public String summary() {
            StringBuilder sb = new StringBuilder();
            sb.append(ok ? "OK" : "INVALID").append(" kind=").append(kind);
            if (insnsSize >= 0) sb.append(" insnsSize=").append(insnsSize);
            if (registers >= 0) sb.append(" registers=").append(registers);
            for (Issue i : issues) sb.append('\n').append(i);
            return sb.toString();
        }
    }

    /** patchMethod / patchMethodFile 结果。失败时 newDex=null 且不落盘。 */
    public static class PatchResult {
        public boolean ok;
        public String error;
        /** 成功时为补丁后的完整 dex 字节（输入数组不被修改）；失败为 null。 */
        public byte[] newDex;
        public String target = "";
        public int oldInsnsSize = -1;
        public int newInsnsSize = -1;
        public int oldRegisters = -1;
        public int newRegisters = -1;
        public int outsSize = -1;
        /** true=走了 code_item 重定位加长（新代码长于原 insnsSize）。 */
        public boolean relocated;
        /** 重定位时新 code_item 的文件偏移；原地补丁为 -1。 */
        public int newCodeOff = -1;
        /** patchMethodFile 成功时的写前快照路径；内存版为 null。 */
        public String snapshotPath;
        public List<String> warnings = new ArrayList<String>();
        public String note = "";

        public String summary() {
            StringBuilder sb = new StringBuilder();
            sb.append(ok ? "PATCH_OK " : "PATCH_FAIL ").append(target);
            if (ok) {
                sb.append(" insns ").append(oldInsnsSize).append("->").append(newInsnsSize)
                  .append(" registers ").append(oldRegisters).append("->").append(newRegisters)
                  .append(" outs=").append(outsSize);
                if (snapshotPath != null) sb.append(" snapshot=").append(snapshotPath);
            } else {
                sb.append(" error=").append(error);
            }
            for (String w : warnings) sb.append("\nwarning: ").append(w);
            if (note.length() > 0) sb.append("\nnote: ").append(note);
            return sb.toString();
        }
    }

    // ------------------------------------------------------------------ 导出

    /**
     * 导出一个已定义类的 smali 风格文本（.class/.super/.implements/.source、
     * 字段、方法含 .registers 与带标签的指令）。注解、静态初始值、debug 信息不导出，
     * 文本头注释会明示；未覆盖指令以 {@link #UNSUPPORTED_MARKER} 注释标出。
     * 类未定义抛 IllegalArgumentException。
     */
    /** 封顶导出结果（v4.4.27）：边生成边封顶，超限 truncated 明示，
     *  文本带 UNSUPPORTED 标记不可拿去补丁。 */
    public static class ExportResult {
        public String text = "";
        public boolean truncated;
        public int totalMethods;
        public int exportedMethods;
        public int totalFields;
        public int exportedFields;
    }

    public static String exportClass(byte[] dex, String className) {
        return exportClassCapped(dex, className,
                Integer.MAX_VALUE, Integer.MAX_VALUE).text;
    }

    public static ExportResult exportClassCapped(byte[] dex, String className,
                                                 int maxChars,
                                                 int maxMethods) {
        return exportClassCapped(DexIndex.of(dex), className,
                maxChars, maxMethods);
    }

    /** 整类导出封顶：方法数/总字符任一超限即停（不先全量生成再截断），
     *  已导出部分保留 + 截断标记；大类应按方法导出。单方法渲染前先
     *  按反汇编行长估算，估算超剩余预算不渲染该方法。 */
    public static ExportResult exportClassCapped(DexIndex index,
                                                 String className,
                                                 int maxChars,
                                                 int maxMethods) {
        DexIndex.ClassEntry entry = index.classEntry(className);
        if (entry == null || !entry.defined) {
            throw new IllegalArgumentException("class not defined in dex: " + className);
        }
        Map<String, DexIndex.FieldEntry> fieldsByFull = new HashMap<String, DexIndex.FieldEntry>();
        for (DexIndex.FieldEntry f : index.fields()) fieldsByFull.put(f.full, f);
        Map<String, DexIndex.MethodEntry> methodsByFull = new HashMap<String, DexIndex.MethodEntry>();
        for (DexIndex.MethodEntry m : index.methods()) methodsByFull.put(m.full, m);

        ExportResult r = new ExportResult();
        r.totalMethods = entry.definedMethods.size();
        r.totalFields = entry.definedFields.size();
        StringBuilder sb = new StringBuilder();
        sb.append("# exported by SmaliEngine (subset; annotations/static values/debug not included)\n");
        sb.append(".class");
        if (entry.accessFlagsText.length() > 0) sb.append(' ').append(entry.accessFlagsText);
        sb.append(' ').append(entry.descriptor).append('\n');
        sb.append(".super ")
          .append(entry.superclass != null ? entry.superclass : "Ljava/lang/Object;")
          .append('\n');
        for (String iface : entry.interfaces) {
            sb.append(".implements ").append(iface).append('\n');
        }
        if (entry.sourceFile != null) {
            sb.append(".source \"").append(escapeString(entry.sourceFile)).append("\"\n");
        }
        for (String full : entry.definedFields) {
            DexIndex.FieldEntry f = fieldsByFull.get(full);
            String nameType = full.substring(full.indexOf("->") + 2);
            int est = nameType.length() + 64;
            if (sb.length() + est > maxChars) { r.truncated = true; break; }
            sb.append("\n.field");
            if (f != null && f.accessFlagsText.length() > 0) {
                sb.append(' ').append(f.accessFlagsText);
            }
            sb.append(' ').append(nameType).append('\n');
            r.exportedFields++;
        }
        if (!r.truncated) {
            for (String full : entry.definedMethods) {
                if (r.exportedMethods >= maxMethods) {
                    r.truncated = true;
                    break;
                }
                DexIndex.MethodEntry m = methodsByFull.get(full);
                if (m == null) continue;
                DexIndex.MethodDetail d = index.methodDetail(m);
                long est = 512;
                for (String line : d.disassembly) est += line.length() + 16;
                if (sb.length() + est > maxChars) {
                    r.truncated = true;
                    break;
                }
                sb.append('\n').append(renderMethod(d));
                r.exportedMethods++;
            }
        }
        if (r.truncated) {
            sb.append("\n# ").append(UNSUPPORTED_MARKER)
              .append(" 整类导出已截断（字段 ").append(r.exportedFields)
              .append('/').append(r.totalFields)
              .append("，方法 ").append(r.exportedMethods)
              .append('/').append(r.totalMethods)
              .append("，字符上限 ").append(maxChars)
              .append("，方法上限 ").append(maxMethods)
              .append("）：大类请按方法导出，不要用截断文本补丁\n");
        }
        r.text = sb.toString();
        return r;
    }

    /**
     * 导出单个方法的 smali 文本（.method 头 + .registers + 指令 + .end method）。
     * signature 可为 null（该类该名唯一时）。方法不存在/未定义抛 IllegalArgumentException。
     */
    public static String exportMethod(byte[] dex, String className, String methodName,
                                      String signature) {
        return exportMethodCapped(dex, className, methodName, signature,
                Integer.MAX_VALUE).text;
    }

    public static ExportResult exportMethodCapped(byte[] dex, String className,
                                                  String methodName,
                                                  String signature,
                                                  int maxChars) {
        return exportMethodCapped(DexIndex.of(dex), className, methodName,
                signature, maxChars);
    }

    /** 单方法封顶：渲染前估算，超限只给方法头 + 截断标记不全量生成。 */
    public static ExportResult exportMethodCapped(DexIndex index,
                                                  String className,
                                                  String methodName,
                                                  String signature,
                                                  int maxChars) {
        DexIndex.MethodDetail d = index.methodDetail(className, methodName, signature);
        if (d == null) {
            throw new IllegalArgumentException("method not found: " + className
                    + "->" + methodName + (signature == null ? "" : signature));
        }
        if (!d.defined) {
            throw new IllegalArgumentException("method referenced-only, not defined: " + d.full);
        }
        ExportResult r = new ExportResult();
        r.totalMethods = 1;
        long est = 512;
        for (String line : d.disassembly) est += line.length() + 16;
        if (est > maxChars) {
            r.truncated = true;
            r.text = ".method " + d.name + d.signature + "\n"
                    + "# " + UNSUPPORTED_MARKER + " 单方法导出已截断（估算 "
                    + est + " 字符，上限 " + maxChars
                    + "，指令 " + d.disassembly.size()
                    + " 行）：不要用截断文本补丁\n.end method\n";
            return r;
        }
        r.text = renderMethod(d);
        r.exportedMethods = 1;
        return r;
    }

    /** target 形如 "Lcom/example/Main;->run()V"（签名可省略，唯一时）。 */
    public static String exportMethod(byte[] dex, String target) {
        DexIndex index = DexIndex.of(dex);
        DexIndex.MethodDetail d = index.methodDetail(target);
        if (d == null) throw new IllegalArgumentException("method not found: " + target);
        if (!d.defined) {
            throw new IllegalArgumentException("method referenced-only, not defined: " + d.full);
        }
        return renderMethod(d);
    }

    private static String renderMethod(DexIndex.MethodDetail d) {
        StringBuilder sb = new StringBuilder();
        String flags = d.accessFlagsText.replace("constructor", "").trim()
                .replaceAll(" +", " ");
        sb.append(".method");
        if (flags.length() > 0) sb.append(' ').append(flags);
        sb.append(' ').append(d.name).append(d.signature).append('\n');
        if (!d.hasCode) {
            sb.append("    # no code (abstract/native or code_off=0)\n");
            sb.append(".end method\n");
            return sb.toString();
        }
        sb.append("    .registers ").append(d.registersSize).append('\n');
        if (d.triesSize > 0 && !d.tryParseComplete) {
            sb.append("    # ").append(UNSUPPORTED_MARKER)
              .append(": try/catch incomplete parse (tries=")
              .append(d.triesSize).append("), patching refused")
              .append(" to avoid silently dropping try blocks\n");
            for (String w : d.warnings)
                sb.append("    # warning: ").append(w).append('\n');
        }
        // 第一遍收集分支目标 pc，生成标签。只看分支指令行：
        // const-string 的字符串内容里出现 "-> @123" 不是分支目标。
        Set<Integer> targets = new HashSet<Integer>();
        Set<Integer> insnPcs = new HashSet<Integer>();
        Pattern branchPat = Pattern.compile("-> @(\\d+)");
        for (String line : d.disassembly) {
            int colon = line.indexOf(": ");
            if (colon <= 0) continue;
            try {
                insnPcs.add(Integer.parseInt(line.substring(0, colon), 16));
            } catch (NumberFormatException ignored) {
                continue;
            }
            String rest = line.substring(colon + 2);
            String mnemonic = rest.split(" ")[0];
            if (!isBranchMnemonic(mnemonic)
                    && !mnemonic.endsWith("-switch")
                    && !mnemonic.equals("fill-array-data")) continue;
            Matcher m = branchPat.matcher(rest);
            if (m.find()) targets.add(Integer.parseInt(m.group(1)));
        }
        for (DexIndex.TryCatch tc : d.tryCatches) {
            targets.add(tc.startAddr);
            targets.add(tc.endAddr);
            targets.add(tc.handlerAddr);
        }
        for (String line : d.disassembly) {
            int colon = line.indexOf(": ");
            int pc = -1;
            String rest = line;
            if (colon > 0) {
                try {
                    pc = Integer.parseInt(line.substring(0, colon), 16);
                    rest = line.substring(colon + 2);
                } catch (NumberFormatException ignored) {
                    // 保持原样，下面按未覆盖处理
                }
            }
            if (pc >= 0 && targets.contains(pc)) {
                sb.append("    :L").append(String.format(Locale.ROOT, "%04x", pc)).append('\n');
            }
            sb.append("    ").append(paramRegText(
                    convertDisasmLine(rest, insnPcs),
                    d.registersSize, d.insSize)).append('\n');
        }
        if (targets.contains(d.insnsSize)) {
            sb.append("    :L").append(String.format(Locale.ROOT, "%04x",
                    d.insnsSize)).append('\n');
        }
        for (DexIndex.TryCatch tc : d.tryCatches) {
            sb.append("    ");
            if (tc.type == null) sb.append(".catchall");
            else sb.append(".catch ").append(tc.type);
            sb.append(" {:L").append(String.format(Locale.ROOT, "%04x", tc.startAddr))
              .append(" .. :L").append(String.format(Locale.ROOT, "%04x", tc.endAddr))
              .append("} :L").append(String.format(Locale.ROOT, "%04x", tc.handlerAddr))
              .append('\n');
        }
        sb.append(".end method\n");
        return sb.toString();
    }

    /**
     * 参数区寄存器渲染为 pN（baksmali 口径）：v(registers-ins .. registers-1)
     * -> p0..p(ins-1)，如 <init> 的 invoke-direct {v2}（registers=4,ins=2
     * 时 v2 即 this）导出为 {p0}。回贴时 pN 按新 .registers 换算，
     * 用户改寄存器数后参数引用仍指向参数区，不静默错位。只改引号外
     * 文本，const-string 内容里的 vN 字样不动；range 形式 {vA .. vB}
     * 两端分别换算。ins/registers 畸形（ins>registers 等）原样返回。
     */
    private static String paramRegText(String line, int registers, int ins) {
        if (ins <= 0 || registers <= 0 || ins > registers) return line;
        int base = registers - ins;
        StringBuilder sb = new StringBuilder();
        boolean inString = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (inString) {
                sb.append(c);
                if (c == '\\' && i + 1 < line.length()) sb.append(line.charAt(++i));
                else if (c == '"') inString = false;
                continue;
            }
            if (c == '"') { inString = true; sb.append(c); continue; }
            if (c == 'v' && i + 1 < line.length()
                    && Character.isDigit(line.charAt(i + 1))
                    && (i == 0 || !(Character.isLetterOrDigit(line.charAt(i - 1))
                            || line.charAt(i - 1) == '_' || line.charAt(i - 1) == '-'
                            || line.charAt(i - 1) == '>' || line.charAt(i - 1) == '.'))) {
                int j = i + 1;
                while (j < line.length() && Character.isDigit(line.charAt(j))) j++;
                int n = Integer.parseInt(line.substring(i + 1, j));
                boolean memberName = j < line.length()
                        && (line.charAt(j) == ':' || line.charAt(j) == '('
                                || Character.isLetter(line.charAt(j))
                                || line.charAt(j) == '_');
                if (!memberName && n >= base && n < registers) {
                    sb.append('p').append(n - base);
                } else {
                    sb.append(line, i, j);
                }
                i = j - 1;
                continue;
            }
            sb.append(c);
        }
        return sb.toString();
    }

    /** 把 DexIndex 反汇编行转成 smali 形态：分支偏移->标签、#字面量->字面量、未覆盖->标记注释。 */
    private static String convertDisasmLine(String rest, Set<Integer> insnPcs) {
        String mnemonic = rest.split(" ")[0];
        // 未覆盖判定只看引号外文本：const-string 的字符串内容里出现
        // "unknown-opcode"/"<未解析>"/"-payload" 等字样不是未覆盖指令，
        // 不能把整条合法指令注释掉（更不能因此拒绝补丁）。
        String outside = stripQuotedStrings(rest);
        if (UNSUPPORTED_OPS.contains(mnemonic)
                || outside.contains("unknown-opcode")
                || outside.contains("<truncated")
                || outside.contains("-payload")
                || outside.contains("<未解析")
                || outside.contains("<索引越界>")
                || outside.contains("未覆盖")) {
            return "# " + UNSUPPORTED_MARKER + ": " + rest;
        }
        if (isBranchMnemonic(mnemonic) || mnemonic.endsWith("-switch")) {
            Matcher m = Pattern.compile("([+-]\\d+) ; -> @(\\d+)").matcher(rest);
            if (m.find()) {
                int target = Integer.parseInt(m.group(2));
                if (!insnPcs.contains(target)) {
                    // 分支到方法末尾/指令中间/界外：没有可生成的标签，
                    // 标未覆盖而不是导出一个无定义的 :Lxxxx
                    return "# " + UNSUPPORTED_MARKER
                            + ": branch target @" + target
                            + " is not an instruction boundary: " + rest;
                }
                rest = rest.substring(0, m.start())
                        + ":L" + String.format(Locale.ROOT, "%04x", target)
                        + rest.substring(m.end());
                rest = rest.replace(" ; payload", "");
            }
            return rest;
        }
        if ((mnemonic.startsWith("const") && !mnemonic.startsWith("const-string")
                && !mnemonic.equals("const-class"))
                || mnemonic.contains("/lit") || mnemonic.startsWith("rsub-int")) {
            // "const/4 v0, #-1" / "const/high16 v0, #65536 ; 0x10000"
            // "add-int/lit8 v0, v0, #1"
            rest = rest.replaceAll(", #(-?\\d+)( ; 0x[0-9a-fA-F]+)?$", ", $1");
        }
        return rest;
    }

    /** 把双引号字符串字面量整体换成 ""，供引号外文本判定用。 */
    private static String stripQuotedStrings(String s) {
        StringBuilder sb = new StringBuilder();
        boolean inString = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (inString) {
                if (c == '\\') i++;
                else if (c == '"') { inString = false; sb.append('"'); }
            } else if (c == '"') {
                inString = true;
                sb.append('"');
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static boolean isBranchMnemonic(String m) {
        return m.startsWith("goto") || m.startsWith("if-");
    }

    private static String escapeString(String s) {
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

    // ------------------------------------------------------------------ 校验

    /**
     * 校验 smali 文本：自动识别 class（.class 头）/ method（.method 头）/ body
     * （纯指令片段）三种形态。检查 .class/.super/.field/.method/.registers/.locals、
     * 标签定义与引用、指令助记符与操作数格式、寄存器范围、引用格式
     * （类型/字段/方法描述符语法）。问题带行号；已知 Dalvik 指令但补丁不支持的
     * 记 warning 而非 error。不查引用是否存在于某个具体 dex（那是 patchMethod 的事）。
     */
    public static ValidationResult validateSmali(String text) {
        ValidationResult r = new ValidationResult();
        if (text == null || text.trim().length() == 0) {
            r.kind = "empty";
            r.issues.add(new Issue(0, true, "smali text is empty"));
            r.ok = false;
            return r;
        }
        List<String> lines = splitLines(text);
        boolean hasClass = false, hasMethod = false;
        for (String raw : lines) {
            String t = stripComment(raw).trim();
            if (t.startsWith(".class ") || t.equals(".class")) hasClass = true;
            if (t.startsWith(".method ") || t.equals(".method")) hasMethod = true;
        }
        if (hasClass) {
            r.kind = "class";
            validateClassText(lines, r);
        } else {
            r.kind = hasMethod ? "method" : "body";
            ParsedMethod pm = parseMethod(lines, 0, r.issues, hasMethod);
            if (pm != null) {
                checkFrameAndBody(pm, r.issues, hasMethod);
                r.registers = pm.registers;
                try {
                    Assembled a = assemble(pm, pm.insWords, null, r.issues, true, true,
                            pm.signature, hasMethod);
                    if (a != null) r.insnsSize = a.units.length;
                } catch (AsmError e) {
                    r.issues.add(new Issue(e.line, true, e.getMessage()));
                }
            }
        }
        r.ok = true;
        for (Issue i : r.issues) if (i.error) { r.ok = false; break; }
        return r;
    }

    /**
     * 帧与空体校验（validateSmali/整类校验用；补丁路径不走这里，
     * body 无 .registers 时补丁沿用目标帧、.locals 按目标 ins 推导）：
     * 纯注释/空体、无帧声明导致寄存器范围无法核对，都不能报 OK。
     * abstract/native 方法无代码是合法的。
     */
    private static void checkFrameAndBody(ParsedMethod pm, List<Issue> issues,
                                          boolean hasHeader) {
        boolean noCode = hasHeader && (hasFlag(pm, "abstract")
                || hasFlag(pm, "native"));
        if (pm.insns.isEmpty()) {
            if (!noCode) {
                issues.add(new Issue(0, true,
                        "no instructions (empty body / comments only)"));
            }
            return;
        }
        if (noCode) {
            issues.add(new Issue(pm.insns.get(0).line, true,
                    "abstract/native method must not have instructions"));
        }
        if (pm.registers < 0) {
            issues.add(new Issue(pm.localsLine > 0 ? pm.localsLine : 0, true,
                    pm.locals >= 0
                            ? ".locals without .method header: frame size "
                                    + "cannot be derived, register range "
                                    + "cannot be verified"
                            : "missing .registers/.locals: register range "
                                    + "cannot be verified"));
        }
    }

    private static boolean hasFlag(ParsedMethod pm, String flag) {
        for (String f : pm.flagsText.split(" ")) if (f.equals(flag)) return true;
        return false;
    }

    private static void validateClassText(List<String> lines, ValidationResult r) {
        boolean seenClass = false, seenSuper = false;
        String classDesc = null;
        Set<String> seenMethods = new HashSet<String>();
        Set<String> seenFields = new HashSet<String>();
        int i = 0;
        while (i < lines.size()) {
            String t = stripComment(lines.get(i)).trim();
            int lineNo = i + 1;
            if (t.length() == 0) { i++; continue; }
            if (t.startsWith(".class")) {
                if (seenClass) {
                    r.issues.add(new Issue(lineNo, true, "duplicate .class directive"));
                }
                seenClass = true;
                String[] parts = t.split("\\s+");
                String desc = parts[parts.length - 1];
                String err = DexTools.typeDescriptorError(desc);
                if (err != null || !desc.startsWith("L")) {
                    r.issues.add(new Issue(lineNo, true,
                            ".class descriptor invalid: " + desc
                                    + (err != null ? " (" + err + ")" : "")));
                } else {
                    classDesc = desc;
                }
                checkFlagWords(parts, 1, parts.length - 1, CLASS_FLAGS, lineNo, r.issues);
                i++;
            } else if (t.startsWith(".super")) {
                if (seenSuper) {
                    r.issues.add(new Issue(lineNo, true, "duplicate .super directive"));
                }
                seenSuper = true;
                String desc = t.substring(".super".length()).trim();
                String err = DexTools.typeDescriptorError(desc);
                if (err != null || !desc.startsWith("L")) {
                    r.issues.add(new Issue(lineNo, true, ".super descriptor invalid: " + desc));
                }
                i++;
            } else if (t.startsWith(".implements")) {
                String desc = t.substring(".implements".length()).trim();
                String err = DexTools.typeDescriptorError(desc);
                if (err != null || !desc.startsWith("L")) {
                    r.issues.add(new Issue(lineNo, true, ".implements descriptor invalid: " + desc));
                }
                i++;
            } else if (t.startsWith(".source")) {
                if (!t.substring(".source".length()).trim().startsWith("\"")) {
                    r.issues.add(new Issue(lineNo, true, ".source expects a quoted string"));
                }
                i++;
            } else if (t.startsWith(".field")) {
                validateFieldLine(t, lineNo, r.issues);
                String[] fp = t.split("\\s+");
                String nameType = fp[fp.length - 1];
                if (!seenFields.add(nameType)) {
                    r.issues.add(new Issue(lineNo, true,
                            "duplicate field: " + nameType));
                }
                i++;
            } else if (t.startsWith(".method")) {
                int start = i;
                int end = findEndMethod(lines, i);
                if (end < 0) {
                    r.issues.add(new Issue(lineNo, true, ".method without matching .end method"));
                    break;
                }
                List<String> block = lines.subList(start, end + 1);
                List<Issue> sub = new ArrayList<Issue>();
                ParsedMethod pm = parseMethod(block, start, sub, true);
                if (pm != null && pm.name != null
                        && !seenMethods.add(pm.name + pm.signature)) {
                    sub.add(new Issue(lineNo, true,
                            "duplicate method: " + pm.name + pm.signature));
                }
                if (pm != null) checkFrameAndBody(pm, sub, true);
                r.issues.addAll(sub);
                if (pm != null && !hasError(sub)) {
                    List<Issue> asmIssues = new ArrayList<Issue>();
                    try {
                        assemble(pm, pm.insWords, null, asmIssues, true, true,
                                pm.signature, true);
                    } catch (AsmError e) {
                        asmIssues.add(new Issue(e.line, true, e.getMessage()));
                    }
                    r.issues.addAll(asmIssues);
                }
                i = end + 1;
            } else if (t.startsWith(".annotation")) {
                int end = findLine(lines, i + 1, ".end annotation");
                if (end < 0) {
                    r.issues.add(new Issue(lineNo, true, ".annotation without .end annotation"));
                    break;
                }
                r.issues.add(new Issue(lineNo, false,
                        ".annotation is validated structurally only; patching ignores annotations"));
                i = end + 1;
            } else if (t.startsWith(".")) {
                r.issues.add(new Issue(lineNo, true, "unknown class-level directive: "
                        + t.split("\\s+")[0]));
                i++;
            } else {
                r.issues.add(new Issue(lineNo, true,
                        "unexpected content outside .method/.field: " + abbrev(t)));
                i++;
            }
        }
        if (!seenSuper && !"Ljava/lang/Object;".equals(classDesc)) {
            r.issues.add(new Issue(0, true, "missing .super directive"));
        }
    }

    private static void validateFieldLine(String t, int lineNo, List<Issue> issues) {
        // .field <flags> name:type [= value]
        String body = t.substring(".field".length()).trim();
        int eq = body.indexOf('=');
        if (eq >= 0) body = body.substring(0, eq).trim();
        String[] parts = body.split("\\s+");
        String nameType = parts[parts.length - 1];
        int colon = nameType.indexOf(':');
        if (colon <= 0) {
            issues.add(new Issue(lineNo, true, ".field expects name:type, got: " + nameType));
            return;
        }
        String name = nameType.substring(0, colon);
        String type = nameType.substring(colon + 1);
        String nameErr = DexTools.simpleNameError(name, false);
        if (nameErr != null) {
            issues.add(new Issue(lineNo, true, ".field name invalid: " + nameErr));
        }
        String typeErr = DexTools.typeDescriptorError(type);
        if (typeErr != null) {
            issues.add(new Issue(lineNo, true, ".field type invalid: " + typeErr));
        }
        checkFlagWords(parts, 0, parts.length - 1, FIELD_FLAGS, lineNo, issues);
    }

    private static boolean hasError(List<Issue> issues) {
        for (Issue i : issues) if (i.error) return true;
        return false;
    }

    private static void checkFlagWords(String[] parts, int from, int to,
                                       Set<String> allowed, int lineNo, List<Issue> issues) {
        for (int i = from; i < to; i++) {
            if (!allowed.contains(parts[i])) {
                issues.add(new Issue(lineNo, true, "unknown access flag: " + parts[i]));
            }
        }
    }

    private static final Set<String> CLASS_FLAGS = flagSet(
            "public private protected static final interface abstract synthetic annotation enum");
    private static final Set<String> FIELD_FLAGS = flagSet(
            "public private protected static final volatile transient synthetic enum");
    private static final Set<String> METHOD_FLAGS = flagSet(
            "public private protected static final synchronized bridge varargs native "
            + "abstract strictfp synthetic constructor declared-synchronized");

    private static Set<String> flagSet(String words) {
        Set<String> s = new HashSet<String>();
        for (String w : words.split(" ")) s.add(w);
        return s;
    }

    // ------------------------------------------------------------------ 方法解析

    private static class Insn {
        int line;
        String mnemonic;
        String operands; // 助记符之后原文（已去注释）
    }

    private static class ParsedMethod {
        String name;          // 无 .method 头时为 null
        String signature;     // 形如 "()V"，无头时为 null
        String flagsText = "";
        boolean isStatic;
        int insWords = -1;    // 由签名推导；无头时 -1
        int registers = -1;   // .registers 或 .locals+ins；未声明 -1
        int registersLine;
        int locals = -1;      // .locals 原始声明；无头时 registers 无法推导，补丁时按目标 ins 推导
        int localsLine;
        List<Insn> insns = new ArrayList<Insn>();
        List<CatchDecl> catches = new ArrayList<CatchDecl>();
        Map<String, Integer> labels = new LinkedHashMap<String, Integer>(); // 名 -> insn 下标
        Map<String, Integer> labelLines = new HashMap<String, Integer>();
    }

    private static class CatchDecl {
        int line;
        String type; // null = catch-all
        String startLabel, endLabel, handlerLabel;
    }

    private static class AsmError extends Exception {
        final int line;
        AsmError(int line, String msg) { super(msg); this.line = line; }
    }

    /**
     * 解析一个方法块（或 body 片段）。lineOffset 为块首行在全文中的 0 起下标，
     * 保证 issue 行号对全文有效。结构性错误记入 issues 并返回 null。
     */
    private static ParsedMethod parseMethod(List<String> lines, int lineOffset,
                                            List<Issue> issues, boolean requireHeader) {
        ParsedMethod pm = new ParsedMethod();
        boolean seenHeader = false, seenEnd = false, seenInsn = false;
        Integer registersDecl = null, localsDecl = null;
        int registersDeclLine = 0, localsDeclLine = 0;
        int i = 0;
        while (i < lines.size()) {
            String raw = lines.get(i);
            int lineNo = lineOffset + i + 1;
            String t = stripComment(raw).trim();
            i++;
            if (t.length() == 0) continue;
            if (requireHeader && !seenHeader && !t.startsWith(".method")) {
                issues.add(new Issue(lineNo, true,
                        "content before .method header: " + abbrev(t)));
                continue;
            }
            if (t.startsWith(".method")) {
                if (seenHeader) {
                    issues.add(new Issue(lineNo, true, "duplicate .method header"));
                    return null;
                }
                seenHeader = true;
                String body = t.substring(".method".length()).trim();
                String[] parts = body.split("\\s+");
                String nameSig = parts[parts.length - 1];
                int paren = nameSig.indexOf('(');
                if (paren <= 0 || !nameSig.endsWith(";")
                        && !isPrimitiveReturn(nameSig)) {
                    // 签名以返回类型结尾：基本类型单字母或 L...; 或 [...
                    if (paren <= 0) {
                        issues.add(new Issue(lineNo, true,
                                ".method expects name(signature)return, got: " + nameSig));
                        return null;
                    }
                }
                pm.name = nameSig.substring(0, paren);
                pm.signature = nameSig.substring(paren);
                String nameErr = DexTools.simpleNameError(pm.name, true);
                if (nameErr != null) {
                    issues.add(new Issue(lineNo, true, "method name invalid: " + nameErr));
                }
                String sigErr = signatureError(pm.signature);
                if (sigErr != null) {
                    issues.add(new Issue(lineNo, true, "method signature invalid: " + sigErr));
                } else {
                    pm.isStatic = hasWord(parts, "static");
                    pm.insWords = insWordsOf(pm.signature, pm.isStatic);
                }
                StringBuilder fb = new StringBuilder();
                for (int p = 0; p + 1 < parts.length; p++) {
                    if (fb.length() > 0) fb.append(' ');
                    fb.append(parts[p]);
                }
                pm.flagsText = fb.toString();
                checkFlagWords(parts, 0, parts.length - 1, METHOD_FLAGS, lineNo, issues);
                continue;
            }
            if (t.equals(".end method")) {
                seenEnd = true;
                continue;
            }
            if (seenEnd) {
                issues.add(new Issue(lineNo, true, "content after .end method: " + abbrev(t)));
                continue;
            }
            if (t.startsWith(":")) {
                String label = t.substring(1).trim();
                if (!isLabelName(label)) {
                    issues.add(new Issue(lineNo, true, "invalid label: " + t));
                } else if (pm.labels.containsKey(label)) {
                    issues.add(new Issue(lineNo, true, "duplicate label :" + label
                            + " (first at line " + pm.labelLines.get(label) + ")"));
                } else {
                    pm.labels.put(label, pm.insns.size());
                    pm.labelLines.put(label, lineNo);
                }
                continue;
            }
            if (t.startsWith(".")) {
                String directive = t.split("\\s+")[0];
                if (directive.equals(".registers") || directive.equals(".locals")) {
                    String arg = t.substring(directive.length()).trim();
                    Integer v = parseNonNegativeInt(arg);
                    if (v == null) {
                        issues.add(new Issue(lineNo, true,
                                directive + " expects a non-negative integer, got: " + arg));
                    } else if (v > 0xffff) {
                        issues.add(new Issue(lineNo, true,
                                directive + " too large (max 65535): " + v));
                    } else if (directive.equals(".registers")) {
                        if (registersDecl != null) {
                            issues.add(new Issue(lineNo, true, "duplicate .registers"));
                        }
                        registersDecl = v;
                        registersDeclLine = lineNo;
                    } else {
                        if (localsDecl != null) {
                            issues.add(new Issue(lineNo, true, "duplicate .locals"));
                        }
                        localsDecl = v;
                        localsDeclLine = lineNo;
                    }
                    if (seenInsn) {
                        issues.add(new Issue(lineNo, false,
                                directive + " after instructions (conventionally first)"));
                    }
                } else if (directive.equals(".prologue") || directive.equals(".line")
                        || directive.equals(".local") || directive.equals(".end")
                        || directive.equals(".restart")) {
                    // debug 指令：结构上接受但明示忽略（不静默丢弃）；
                    // 补丁改变代码时 debug_info_off 会被清零
                    issues.add(new Issue(lineNo, false,
                            directive + " debug directive is ignored by the "
                            + "patcher (debug_info is cleared when code changes)"));
                    if (directive.equals(".line")
                            && parseNonNegativeInt(t.substring(5).trim()) == null) {
                        issues.add(new Issue(lineNo, true, ".line expects an integer"));
                    }
                } else if (directive.equals(".param")) {
                    int end = findLine(lines, i, ".end param");
                    if (end < 0) {
                        issues.add(new Issue(lineNo, true, ".param without .end param"));
                        return null;
                    }
                    i = end + 1;
                } else if (directive.equals(".annotation")) {
                    int end = findLine(lines, i, ".end annotation");
                    if (end < 0) {
                        issues.add(new Issue(lineNo, true,
                                ".annotation without .end annotation"));
                        return null;
                    }
                    issues.add(new Issue(lineNo, false,
                            ".annotation ignored by patcher (annotations are not modified)"));
                    i = end + 1;
                } else if (directive.equals(".catch") || directive.equals(".catchall")) {
                    CatchDecl cd = parseCatchDecl(t, directive, lineNo, issues);
                    if (cd != null) pm.catches.add(cd);
                } else {
                    issues.add(new Issue(lineNo, true,
                            "unknown directive in method: " + directive));
                }
                continue;
            }
            // 指令行
            seenInsn = true;
            Insn insn = new Insn();
            insn.line = lineNo;
            int sp = indexOfWhitespace(t);
            if (sp < 0) {
                insn.mnemonic = t;
                insn.operands = "";
            } else {
                insn.mnemonic = t.substring(0, sp);
                insn.operands = t.substring(sp).trim();
            }
            pm.insns.add(insn);
        }
        if (requireHeader && !seenHeader) {
            issues.add(new Issue(lineOffset + 1, true, "missing .method header"));
            return null;
        }
        if (seenHeader && !seenEnd) {
            issues.add(new Issue(lineOffset + lines.size(), true,
                    ".method without matching .end method"));
        }
        if (registersDecl != null && localsDecl != null) {
            issues.add(new Issue(localsDeclLine, true,
                    ".registers and .locals must not both be declared"));
        }
        if (localsDecl != null) {
            pm.locals = localsDecl;
            pm.localsLine = localsDeclLine;
        }
        if (registersDecl != null) {
            pm.registers = registersDecl;
            pm.registersLine = registersDeclLine;
        } else if (localsDecl != null) {
            pm.locals = localsDecl;
            pm.localsLine = localsDeclLine;
            if (pm.insWords < 0) {
                issues.add(new Issue(localsDeclLine, false,
                        ".locals without .method header: cannot derive .registers "
                        + "(parameter count unknown)"));
            } else if ((long) localsDecl + pm.insWords > 0xffff) {
                issues.add(new Issue(localsDeclLine, true,
                        ".locals " + localsDecl + " + parameter words "
                        + pm.insWords + " exceeds 65535 registers"));
                pm.registers = localsDecl + pm.insWords;
                pm.registersLine = localsDeclLine;
            } else {
                pm.registers = localsDecl + pm.insWords;
                pm.registersLine = localsDeclLine;
            }
        }
        if (pm.registers >= 0 && pm.insWords >= 0 && pm.registers < pm.insWords) {
            issues.add(new Issue(pm.registersLine, true,
                    ".registers " + pm.registers + " < parameter words " + pm.insWords));
        }
        if (pm.registers > 0xffff) {
            issues.add(new Issue(pm.registersLine, true,
                    ".registers too large: " + pm.registers));
        }
        return pm;
    }

    /** .catch Ltype; {:start .. :end} :handler / .catchall {:start .. :end} :handler */
    private static CatchDecl parseCatchDecl(String t, String directive, int lineNo,
                                            List<Issue> issues) {
        String rest = t.substring(directive.length()).trim();
        CatchDecl cd = new CatchDecl();
        cd.line = lineNo;
        if (directive.equals(".catch")) {
            int sp = indexOfWhitespace(rest);
            if (sp < 0) {
                issues.add(new Issue(lineNo, true,
                        ".catch expects: .catch Ltype; {:start .. :end} :handler"));
                return null;
            }
            cd.type = rest.substring(0, sp).trim();
            rest = rest.substring(sp).trim();
            String err = DexTools.typeDescriptorError(cd.type);
            if (err != null || !cd.type.startsWith("L")) {
                issues.add(new Issue(lineNo, true,
                        ".catch type must be a class descriptor, got: " + cd.type
                        + (err != null ? " (" + err + ")" : "")));
                return null;
            }
        }
        Matcher m = Pattern.compile(
                "^\\{\\s*:([A-Za-z0-9_$-]+)\\s+\\.\\.\\s+:([A-Za-z0-9_$-]+)\\s*\\}"
                + "\\s+:([A-Za-z0-9_$-]+)$").matcher(rest);
        if (!m.matches()) {
            issues.add(new Issue(lineNo, true,
                    directive + " expects {:start .. :end} :handler, got: " + rest));
            return null;
        }
        cd.startLabel = m.group(1);
        cd.endLabel = m.group(2);
        cd.handlerLabel = m.group(3);
        return cd;
    }

    private static boolean isPrimitiveReturn(String nameSig) {
        int close = nameSig.lastIndexOf(')');
        if (close < 0 || close + 1 >= nameSig.length()) return false;
        String ret = nameSig.substring(close + 1);
        return ret.length() == 1 && "VZBC SIJFD".replace(" ", "").indexOf(ret.charAt(0)) >= 0;
    }

    private static boolean hasWord(String[] parts, String word) {
        for (String p : parts) if (p.equals(word)) return true;
        return false;
    }

    /** 签名 "(参数)返回" 语法检查，合法返回 null。 */
    static String signatureError(String sig) {
        if (sig == null || !sig.startsWith("(")) return "signature must start with '('";
        int close = sig.indexOf(')');
        if (close < 0) return "signature missing ')'";
        int i = 1;
        while (i < close) {
            int end = typeEnd(sig, i);
            if (end <= i || end > close) return "bad parameter type at " + i;
            String err = DexTools.typeDescriptorError(sig.substring(i, end));
            if (err != null) return "parameter type invalid: " + err;
            if (sig.charAt(i) == 'V') return "parameter type cannot be V";
            i = end;
        }
        String ret = sig.substring(close + 1);
        if (ret.length() == 0) return "missing return type";
        return DexTools.typeDescriptorError(ret);
    }

    private static int typeEnd(String sig, int i) {
        int j = i;
        while (j < sig.length() && sig.charAt(j) == '[') j++;
        if (j >= sig.length()) return -1;
        if (sig.charAt(j) == 'L') {
            int semi = sig.indexOf(';', j);
            return semi < 0 ? -1 : semi + 1;
        }
        return j + 1;
    }

    /** 参数寄存器字数（含 this；J/D 占 2）。签名须先通过 signatureError。 */
    static int insWordsOf(String sig, boolean isStatic) {
        int words = isStatic ? 0 : 1;
        int close = sig.indexOf(')');
        int i = 1;
        while (i < close) {
            int end = typeEnd(sig, i);
            char c = sig.charAt(i);
            words += (c == 'J' || c == 'D') ? 2 : 1;
            i = end;
        }
        return words;
    }

    private static boolean isLabelName(String s) {
        if (s.length() == 0) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!Character.isLetterOrDigit(c) && c != '_' && c != '$' && c != '-') return false;
        }
        return true;
    }

    private static Integer parseNonNegativeInt(String s) {
        try {
            long v = parseLongLiteral(s);
            if (v < 0 || v > Integer.MAX_VALUE) return null;
            return (int) v;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static int findEndMethod(List<String> lines, int from) {
        for (int i = from + 1; i < lines.size(); i++) {
            if (stripComment(lines.get(i)).trim().equals(".end method")) return i;
        }
        return -1;
    }

    private static int findLine(List<String> lines, int from, String wanted) {
        for (int i = from; i < lines.size(); i++) {
            if (stripComment(lines.get(i)).trim().equals(wanted)) return i;
        }
        return -1;
    }

    private static List<String> splitLines(String text) {
        List<String> out = new ArrayList<String>();
        for (String l : text.split("\r\n|\r|\n", -1)) out.add(l);
        return out;
    }

    /**
     * 去注释：字符串字面量外的 '#' 且其后不是数字/-数字（#5 视为字面量前缀兼容写法）
     * 时截断。描述符中的 ';' 不是注释，不处理。
     */
    private static String stripComment(String line) {
        boolean inString = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (inString) {
                if (c == '\\') i++;
                else if (c == '"') inString = false;
            } else if (c == '"') {
                inString = true;
            } else if (c == '#') {
                char next = i + 1 < line.length() ? line.charAt(i + 1) : ' ';
                boolean literalPrefix = Character.isDigit(next)
                        || (next == '-' && i + 2 < line.length()
                            && Character.isDigit(line.charAt(i + 2)));
                if (!literalPrefix) return line.substring(0, i);
            }
        }
        return line;
    }

    private static int indexOfWhitespace(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (Character.isWhitespace(s.charAt(i))) return i;
        }
        return -1;
    }

    private static String abbrev(String s) {
        return s.length() <= 60 ? s : s.substring(0, 60) + "...";
    }

    // ------------------------------------------------------------------ 指令表

    // 格式编码（Dalvik 指令格式的子集）
    private static final int F_10X = 1;    // op
    private static final int F_11X = 2;    // op vA(8bit)
    private static final int F_12X = 3;    // op vA(4), vB(4)
    private static final int F_11N = 4;    // const/4 vA(4), #lit4
    private static final int F_21S = 5;    // op vA(8), #lit16
    private static final int F_31I = 6;    // op vA(8), #lit32
    private static final int F_21H = 7;    // const/high16 vA, #lit32(高16)
    private static final int F_21H_WIDE = 8;
    private static final int F_51L = 9;    // const-wide vA, #lit64
    private static final int F_21C_STR = 10;
    private static final int F_31C_STR = 11;
    private static final int F_21C_TYPE = 12;
    private static final int F_22C_TYPE = 13;
    private static final int F_22C_FIELD = 14;
    private static final int F_21C_FIELD = 15;
    private static final int F_35C_METHOD = 16;
    private static final int F_3RC_METHOD = 17;
    private static final int F_35C_TYPE = 18;   // filled-new-array
    private static final int F_3RC_TYPE = 19;
    private static final int F_10T = 20;   // goto label
    private static final int F_20T = 21;   // goto/16
    private static final int F_30T = 22;   // goto/32
    private static final int F_22T = 23;   // if-* vA, vB, label
    private static final int F_21T = 24;   // if-*z vA, label
    private static final int F_23X = 25;   // op vA(8), vB(8), vC(8)
    private static final int F_22S = 26;   // op vA(4), vB(4), #lit16
    private static final int F_22B = 27;   // op vA(8), vB(8), #lit8
    private static final int F_MOVE = 28;  // move/move-wide/move-object 自动选宽
    private static final int F_22X = 29;   // move/from16 vA(8), vB(16)
    private static final int F_32X = 30;   // move/16 vA(16), vB(16)

    private static class OpInfo {
        final int opcode;
        final int format;
        OpInfo(int opcode, int format) { this.opcode = opcode; this.format = format; }
    }

    private static final Map<String, OpInfo> OPS = buildOps();
    /** 已知 Dalvik 指令但本引擎不支持汇编者（校验记 warning，补丁拒绝）。 */
    private static final Set<String> UNSUPPORTED_OPS = flagSet(
            "fill-array-data packed-switch sparse-switch invoke-custom invoke-custom/range "
            + "invoke-polymorphic invoke-polymorphic/range const-method-handle "
            + "const-method-type");

    private static Map<String, OpInfo> buildOps() {
        Map<String, OpInfo> m = new HashMap<String, OpInfo>();
        put(m, "nop", 0x00, F_10X);
        put(m, "move", 0x01, F_MOVE);
        put(m, "move/from16", 0x02, F_22X);
        put(m, "move/16", 0x03, F_32X);
        put(m, "move-wide", 0x04, F_MOVE);
        put(m, "move-wide/from16", 0x05, F_22X);
        put(m, "move-wide/16", 0x06, F_32X);
        put(m, "move-object", 0x07, F_MOVE);
        put(m, "move-object/from16", 0x08, F_22X);
        put(m, "move-object/16", 0x09, F_32X);
        put(m, "move-result", 0x0a, F_11X);
        put(m, "move-result-wide", 0x0b, F_11X);
        put(m, "move-result-object", 0x0c, F_11X);
        put(m, "move-exception", 0x0d, F_11X);
        put(m, "return-void", 0x0e, F_10X);
        put(m, "return", 0x0f, F_11X);
        put(m, "return-wide", 0x10, F_11X);
        put(m, "return-object", 0x11, F_11X);
        put(m, "const/4", 0x12, F_11N);
        put(m, "const/16", 0x13, F_21S);
        put(m, "const", 0x14, F_31I);
        put(m, "const/high16", 0x15, F_21H);
        put(m, "const-wide/16", 0x16, F_21S);
        put(m, "const-wide/32", 0x17, F_31I);
        put(m, "const-wide", 0x18, F_51L);
        put(m, "const-wide/high16", 0x19, F_21H_WIDE);
        put(m, "const-string", 0x1a, F_21C_STR);
        put(m, "const-string/jumbo", 0x1b, F_31C_STR);
        put(m, "const-class", 0x1c, F_21C_TYPE);
        put(m, "monitor-enter", 0x1d, F_11X);
        put(m, "monitor-exit", 0x1e, F_11X);
        put(m, "check-cast", 0x1f, F_21C_TYPE);
        put(m, "instance-of", 0x20, F_22C_TYPE);
        put(m, "array-length", 0x21, F_12X);
        put(m, "new-instance", 0x22, F_21C_TYPE);
        put(m, "new-array", 0x23, F_22C_TYPE);
        put(m, "filled-new-array", 0x24, F_35C_TYPE);
        put(m, "filled-new-array/range", 0x25, F_3RC_TYPE);
        put(m, "throw", 0x27, F_11X);
        put(m, "goto", 0x28, F_10T);
        put(m, "goto/16", 0x29, F_20T);
        put(m, "goto/32", 0x2a, F_30T);
        String[] cmp = {"cmpl-float", "cmpg-float", "cmpl-double", "cmpg-double", "cmp-long"};
        for (int i = 0; i < cmp.length; i++) put(m, cmp[i], 0x2d + i, F_23X);
        String[] ifs = {"if-eq", "if-ne", "if-lt", "if-ge", "if-gt", "if-le"};
        for (int i = 0; i < ifs.length; i++) put(m, ifs[i], 0x32 + i, F_22T);
        String[] ifz = {"if-eqz", "if-nez", "if-ltz", "if-gez", "if-gtz", "if-lez"};
        for (int i = 0; i < ifz.length; i++) put(m, ifz[i], 0x38 + i, F_21T);
        String[] aget = {"aget", "aget-wide", "aget-object", "aget-boolean",
                "aget-byte", "aget-char", "aget-short",
                "aput", "aput-wide", "aput-object", "aput-boolean",
                "aput-byte", "aput-char", "aput-short"};
        for (int i = 0; i < aget.length; i++) put(m, aget[i], 0x44 + i, F_23X);
        String[] iget = {"iget", "iget-wide", "iget-object", "iget-boolean",
                "iget-byte", "iget-char", "iget-short",
                "iput", "iput-wide", "iput-object", "iput-boolean",
                "iput-byte", "iput-char", "iput-short"};
        for (int i = 0; i < iget.length; i++) put(m, iget[i], 0x52 + i, F_22C_FIELD);
        String[] sget = {"sget", "sget-wide", "sget-object", "sget-boolean",
                "sget-byte", "sget-char", "sget-short",
                "sput", "sput-wide", "sput-object", "sput-boolean",
                "sput-byte", "sput-char", "sput-short"};
        for (int i = 0; i < sget.length; i++) put(m, sget[i], 0x60 + i, F_21C_FIELD);
        String[] invoke = {"invoke-virtual", "invoke-super", "invoke-direct",
                "invoke-static", "invoke-interface"};
        for (int i = 0; i < invoke.length; i++) put(m, invoke[i], 0x6e + i, F_35C_METHOD);
        for (int i = 0; i < invoke.length; i++) {
            put(m, invoke[i] + "/range", 0x74 + i, F_3RC_METHOD);
        }
        String[] unary = {"neg-int", "not-int", "neg-long", "not-long", "neg-float",
                "neg-double", "int-to-long", "int-to-float", "int-to-double",
                "long-to-int", "long-to-float", "long-to-double",
                "float-to-int", "float-to-long", "float-to-double",
                "double-to-int", "double-to-long", "double-to-float",
                "int-to-byte", "int-to-char", "int-to-short"};
        for (int i = 0; i < unary.length; i++) put(m, unary[i], 0x7b + i, F_12X);
        String[] binop = {
                "add-int", "sub-int", "mul-int", "div-int", "rem-int", "and-int",
                "or-int", "xor-int", "shl-int", "shr-int", "ushr-int",
                "add-long", "sub-long", "mul-long", "div-long", "rem-long", "and-long",
                "or-long", "xor-long", "shl-long", "shr-long", "ushr-long",
                "add-float", "sub-float", "mul-float", "div-float", "rem-float",
                "add-double", "sub-double", "mul-double", "div-double", "rem-double"};
        for (int i = 0; i < binop.length; i++) put(m, binop[i], 0x90 + i, F_23X);
        for (int i = 0; i < binop.length; i++) put(m, binop[i] + "/2addr", 0xb0 + i, F_12X);
        String[] lit16 = {"add-int/lit16", "rsub-int", "mul-int/lit16", "div-int/lit16",
                "rem-int/lit16", "and-int/lit16", "or-int/lit16", "xor-int/lit16"};
        for (int i = 0; i < lit16.length; i++) put(m, lit16[i], 0xd0 + i, F_22S);
        String[] lit8 = {"add-int/lit8", "rsub-int/lit8", "mul-int/lit8", "div-int/lit8",
                "rem-int/lit8", "and-int/lit8", "or-int/lit8", "xor-int/lit8",
                "shl-int/lit8", "shr-int/lit8", "ushr-int/lit8"};
        for (int i = 0; i < lit8.length; i++) put(m, lit8[i], 0xd8 + i, F_22B);
        return m;
    }

    private static void put(Map<String, OpInfo> m, String name, int opcode, int format) {
        m.put(name, new OpInfo(opcode, format));
    }

    private static int formatWidth(int format) {
        switch (format) {
            case F_10X: case F_11X: case F_12X: case F_11N: case F_10T:
                return 1;
            case F_31I: case F_31C_STR: case F_35C_METHOD: case F_3RC_METHOD:
            case F_35C_TYPE: case F_3RC_TYPE: case F_30T: case F_32X:
                return 3;
            case F_51L:
                return 5;
            default:
                return 2;
        }
    }

    // ------------------------------------------------------------------ 汇编

    private static class Assembled {
        int[] units;
        int outsRequired;
        int registers;
        int triesSize;
        /** insns 之后字节：对齐填充 + try_items + encoded_catch_handler_list。 */
        byte[] tail = new byte[0];
    }

    /**
     * 把解析后的方法汇编成指令单元。refs 为 null 表示只校验格式（引用索引填 0）；
     * 非 null 时引用必须存在于 dex id 池。insWords 为参数字数（p 寄存器换算用，
     * -1 表示未知，此时 pN 按 vN 占位且不做范围检查）。lenientRegs=true 时
     * .registers 未声明不报错（校验模式）。
     */
    private static Assembled assemble(ParsedMethod pm, int insWords, DexRefs refs,
                                      List<Issue> issues, boolean lenientRegs,
                                      boolean collectErrors, String methodSig,
                                      boolean completeMethod)
            throws AsmError {
        int registers = pm.registers;
        if (registers < 0 && !lenientRegs) {
            throw new AsmError(0, "missing .registers/.locals");
        }
        // 第一遍：定宽（move 自动选宽依赖寄存器号，需先解析操作数寄存器）
        int[] widths = new int[pm.insns.size()];
        int[] pcs = new int[pm.insns.size() + 1];
        for (int i = 0; i < pm.insns.size(); i++) {
            Insn insn = pm.insns.get(i);
            OpInfo op = OPS.get(insn.mnemonic);
            try {
            if (op == null) {
                if (UNSUPPORTED_OPS.contains(insn.mnemonic)) {
                    if (refs == null) {
                        issues.add(new Issue(insn.line, false,
                                "instruction not supported by patcher: " + insn.mnemonic));
                        widths[i] = unsupportedWidth(insn.mnemonic);
                    } else {
                        throw new AsmError(insn.line,
                                "unsupported instruction (refused, not faked): "
                                + insn.mnemonic + ". " + SUPPORTED_NOTE);
                    }
                } else {
                    throw new AsmError(insn.line, "unknown instruction: " + insn.mnemonic);
                }
            } else if (op.format == F_MOVE) {
                List<String> ops = splitOperands(insn);
                if (ops.size() != 2) {
                    throw new AsmError(insn.line, insn.mnemonic + " expects 2 registers");
                }
                int a = parseReg(ops.get(0), insn, registers, insWords);
                int b = parseReg(ops.get(1), insn, registers, insWords);
                widths[i] = (a <= 15 && b <= 15) ? 1 : (a <= 255 ? 2 : 3);
            } else {
                widths[i] = formatWidth(op.format);
            }
            } catch (AsmError e) {
                if (!collectErrors) throw e;
                issues.add(new Issue(e.line, true, e.getMessage()));
                if (widths[i] == 0) widths[i] = 1;
            }
            pcs[i + 1] = pcs[i] + widths[i];
        }
        // 标签 -> pc（标签可指向方法末尾，即 pcs[insns.size()]）
        Map<String, Integer> labelPc = new HashMap<String, Integer>();
        for (Map.Entry<String, Integer> e : pm.labels.entrySet()) {
            labelPc.put(e.getKey(), pcs[e.getValue()]);
        }
        Set<String> usedLabels = new HashSet<String>();
        List<Integer> units = new ArrayList<Integer>();
        int outsRequired = 0;
        for (int i = 0; i < pm.insns.size(); i++) {
            Insn insn = pm.insns.get(i);
            OpInfo op = OPS.get(insn.mnemonic);
            int pc = pcs[i];
            if (op == null) { // 校验模式下的不支持指令占位
                for (int k = 0; k < widths[i]; k++) units.add(0);
                continue;
            }
            List<String> ops = splitOperands(insn);
            int before = units.size();
            try {
                outsRequired = Math.max(outsRequired,
                        encode(insn, op, ops, pc, registers, insWords, labelPc,
                                usedLabels, refs, units));
            } catch (AsmError e) {
                if (!collectErrors) throw e;
                issues.add(new Issue(e.line, true, e.getMessage()));
                while (units.size() - before < widths[i]) units.add(0);
                while (units.size() - before > widths[i]) {
                    units.remove(units.size() - 1);
                }
                continue;
            }
            if (units.size() - before != widths[i]) {
                throw new AsmError(insn.line, "internal width mismatch for " + insn.mnemonic);
            }
        }
        // 语义校验在编码之后：引用不在 id 池等编码错误先报，
        // 语义错误（返回类型/invoke 字数/wide 对/分支到末尾等）随后拦截
        semanticCheck(pm, registers, insWords, methodSig, completeMethod,
                labelPc, pcs, issues, collectErrors);
        for (CatchDecl cd : pm.catches) {
            usedLabels.add(cd.startLabel);
            usedLabels.add(cd.endLabel);
            usedLabels.add(cd.handlerLabel);
        }
        for (Map.Entry<String, Integer> e : pm.labels.entrySet()) {
            if (!usedLabels.contains(e.getKey())) {
                issues.add(new Issue(pm.labelLines.get(e.getKey()), false,
                        "unused label :" + e.getKey()));
            }
        }
        Assembled a = new Assembled();
        encodeCatches(pm, labelPc, pcs[pm.insns.size()], refs, a, issues,
                collectErrors);
        a.units = new int[units.size()];
        for (int i = 0; i < units.size(); i++) a.units[i] = units.get(i) & 0xffff;
        a.outsRequired = outsRequired;
        a.registers = registers;
        return a;
    }


    /**
     * 编码 try_items + encoded_catch_handler_list 到 a.tail。
     * 同 (start,end) 多 catch 合并；层叠嵌套拆成不重叠片段
     * （dex try_items 不许重叠），部分重叠拒绝；
     * handler 须指向指令（< total），try 范围 start<end<=total。
     * refs=null（校验）时 type_idx 填 0 只查结构。
     */
    private static void encodeCatches(ParsedMethod pm, Map<String, Integer> labelPc,
                                      int totalUnits, DexRefs refs, Assembled a,
                                      List<Issue> issues, boolean collectErrors)
            throws AsmError {
        if (pm.catches.isEmpty()) return;
        // 分组保序
        Map<String, List<CatchDecl>> groups =
                new LinkedHashMap<String, List<CatchDecl>>();
        Map<String, int[]> ranges = new HashMap<String, int[]>();
        for (CatchDecl cd : pm.catches) {
            Integer st = labelPc.get(cd.startLabel);
            Integer en = labelPc.get(cd.endLabel);
            Integer hd = labelPc.get(cd.handlerLabel);
            String err = null;
            if (st == null) err = ".catch/.catchall undefined try-start label :" + cd.startLabel;
            else if (en == null) err = ".catch/.catchall undefined try-end label :" + cd.endLabel;
            else if (hd == null) err = ".catch/.catchall undefined handler label :" + cd.handlerLabel;
            else if (st >= en) err = "try range empty: :" + cd.startLabel
                    + " (" + st + ") .. :" + cd.endLabel + " (" + en + ")";
            else if (en > totalUnits) err = "try end beyond method: " + en;
            else if (hd >= totalUnits) err = "catch handler at end of method (no instruction): :"
                    + cd.handlerLabel;
            else if (en - st > 0xffff) err = "try range too large (>65535 units): "
                    + (en - st);
            if (err != null) {
                if (!collectErrors) throw new AsmError(cd.line, err);
                issues.add(new Issue(cd.line, true, err));
                continue;
            }
            String key = st + ".." + en;
            List<CatchDecl> g = groups.get(key);
            if (g == null) {
                g = new ArrayList<CatchDecl>();
                groups.put(key, g);
                ranges.put(key, new int[]{st, en});
            }
            g.add(cd);
        }
        List<String> keys = new ArrayList<String>(groups.keySet());
        java.util.Collections.sort(keys, new java.util.Comparator<String>() {
            public int compare(String x, String y) {
                int[] rx = ranges.get(x), ry = ranges.get(y);
                return rx[0] != ry[0] ? rx[0] - ry[0] : ry[1] - rx[1];
            }
        });
        java.util.ArrayDeque<Integer> tryEnds =
                new java.util.ArrayDeque<Integer>();
        for (String k : keys) {
            int[] r = ranges.get(k);
            while (!tryEnds.isEmpty() && tryEnds.peek() <= r[0])
                tryEnds.pop();
            if (!tryEnds.isEmpty() && r[1] > tryEnds.peek()) {
                String err = "partially overlapping try ranges not "
                        + "supported: " + k + " crosses enclosing try "
                        + "ending at " + tryEnds.peek();
                int line = groups.get(k).get(0).line;
                if (!collectErrors) throw new AsmError(line, err);
                issues.add(new Issue(line, true, err));
            }
            tryEnds.push(Integer.valueOf(r[1]));
            // 组内重复 type / 多 catchall
            Set<String> seenTypes = new HashSet<String>();
            int catchalls = 0;
            for (CatchDecl cd : groups.get(k)) {
                if (cd.type == null) catchalls++;
                else if (!seenTypes.add(cd.type)) {
                    String err = "duplicate .catch " + cd.type + " for try " + k;
                    if (!collectErrors) throw new AsmError(cd.line, err);
                    issues.add(new Issue(cd.line, true, err));
                }
            }
            if (catchalls > 1) {
                String err = "multiple .catchall for try " + k;
                int line = groups.get(k).get(0).line;
                if (!collectErrors) throw new AsmError(line, err);
                issues.add(new Issue(line, true, err));
            }
        }
        // dex try_items 不许重叠：层叠嵌套拆成不重叠基本片段，
        // 每片段 handler = 内层到外层依次合并（同 type 内层优先，
        // 遇 catchall 截断其后外层），相邻同 handler 片段再合并。
        java.util.TreeSet<Integer> bounds = new java.util.TreeSet<Integer>();
        for (String k : keys) {
            bounds.add(Integer.valueOf(ranges.get(k)[0]));
            bounds.add(Integer.valueOf(ranges.get(k)[1]));
        }
        List<Integer> pts = new ArrayList<Integer>(bounds);
        List<int[]> segRanges = new ArrayList<int[]>();
        List<List<CatchDecl>> segDecls = new ArrayList<List<CatchDecl>>();
        for (int i = 0; i + 1 < pts.size(); i++) {
            int st = pts.get(i).intValue(), en = pts.get(i + 1).intValue();
            List<String> active = new ArrayList<String>();
            for (String k : keys) {
                int[] r = ranges.get(k);
                if (r[0] <= st && r[1] >= en) active.add(k);
            }
            if (active.isEmpty()) continue;
            java.util.Collections.sort(active,
                    new java.util.Comparator<String>() {
                public int compare(String x, String y) {
                    int[] rx = ranges.get(x), ry = ranges.get(y);
                    int lx = rx[1] - rx[0], ly = ry[1] - ry[0];
                    return lx != ly ? lx - ly : ry[0] - rx[0];
                }
            });
            List<CatchDecl> merged = new ArrayList<CatchDecl>();
            Set<String> seen = new HashSet<String>();
            boolean stop = false;
            for (String k : active) {
                if (stop) break;
                for (CatchDecl cd : groups.get(k)) {
                    if (cd.type == null) {
                        merged.add(cd);
                        stop = true;
                        break;
                    }
                    if (seen.add(cd.type)) merged.add(cd);
                }
            }
            int last = segRanges.size() - 1;
            if (last >= 0 && segRanges.get(last)[1] == st
                    && sameDecls(segDecls.get(last), merged, labelPc)) {
                segRanges.get(last)[1] = en;
            } else {
                segRanges.add(new int[]{st, en});
                segDecls.add(merged);
            }
        }
        if (segRanges.size() > 0xffff) {
            throw new AsmError(0, "too many try blocks: "
                    + segRanges.size());
        }
        // handler list 先编码以得 handler_off
        java.io.ByteArrayOutputStream list = new java.io.ByteArrayOutputStream();
        writeUlebTo(list, segRanges.size());
        int[] handlerOffs = new int[segRanges.size()];
        for (int gi = 0; gi < segRanges.size(); gi++) {
            handlerOffs[gi] = list.size();
            if (handlerOffs[gi] > 0xffff) {
                throw new AsmError(0, "catch handler list too large");
            }
            List<CatchDecl> g = segDecls.get(gi);
            List<CatchDecl> pairs = new ArrayList<CatchDecl>();
            CatchDecl all = null;
            for (CatchDecl cd : g) {
                if (cd.type == null) all = cd; else pairs.add(cd);
            }
            writeSlebTo(list, all != null ? -pairs.size() : pairs.size());
            for (CatchDecl cd : pairs) {
                int typeIdx = 0;
                if (refs != null) {
                    Insn fake = new Insn();
                    fake.line = cd.line;
                    fake.mnemonic = ".catch";
                    typeIdx = refs.typeIndex(cd.type, fake);
                }
                writeUlebTo(list, typeIdx);
                writeUlebTo(list, labelPc.get(cd.handlerLabel));
            }
            if (all != null) writeUlebTo(list, labelPc.get(all.handlerLabel));
        }
        java.io.ByteArrayOutputStream tail = new java.io.ByteArrayOutputStream();
        if (totalUnits % 2 != 0) { tail.write(0); tail.write(0); }
        for (int gi = 0; gi < segRanges.size(); gi++) {
            int[] r = segRanges.get(gi);
            write32To(tail, r[0]);
            tail.write((r[1] - r[0]) & 0xff);
            tail.write(((r[1] - r[0]) >> 8) & 0xff);
            tail.write(handlerOffs[gi] & 0xff);
            tail.write((handlerOffs[gi] >> 8) & 0xff);
        }
        byte[] listBytes = list.toByteArray();
        tail.write(listBytes, 0, listBytes.length);
        a.triesSize = segRanges.size();
        a.tail = tail.toByteArray();
    }

    private static boolean sameDecls(List<CatchDecl> a,
                                     List<CatchDecl> b,
                                     Map<String, Integer> labelPc) {
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) {
            CatchDecl x = a.get(i), y = b.get(i);
            if (x.type == null ? y.type != null : !x.type.equals(y.type))
                return false;
            Integer hx = labelPc.get(x.handlerLabel);
            Integer hy = labelPc.get(y.handlerLabel);
            if (hx == null ? hy != null : !hx.equals(hy)) return false;
        }
        return true;
    }

    private static void writeUlebTo(java.io.ByteArrayOutputStream out, int v) {
        int x = v;
        do {
            int b = x & 0x7f;
            x >>>= 7;
            out.write(x != 0 ? b | 0x80 : b);
        } while (x != 0);
    }

    private static void writeSlebTo(java.io.ByteArrayOutputStream out, int v) {
        int x = v;
        boolean more = true;
        while (more) {
            int b = x & 0x7f;
            x >>= 7;
            if ((x == 0 && (b & 0x40) == 0) || (x == -1 && (b & 0x40) != 0)) {
                more = false;
            } else {
                b |= 0x80;
            }
            out.write(b);
        }
    }

    private static void write32To(java.io.ByteArrayOutputStream out, int v) {
        out.write(v & 0xff);
        out.write((v >> 8) & 0xff);
        out.write((v >> 16) & 0xff);
        out.write((v >> 24) & 0xff);
    }

    private static int unsupportedWidth(String m) {
        if (m.startsWith("invoke-polymorphic")) return 4;
        if (m.startsWith("const-method")) return 2;
        return 3; // switch/fill-array-data/invoke-custom
    }

    /**
     * 明显语义错误拦截（不是完整 ART verifier）：返回类型与 return 指令
     * 不符、invoke 寄存器字数与签名不符/wide 参数不成对、check-cast 等
     * 对基本类型、wide 寄存器对越出帧、分支到方法末尾、完整方法末尾
     * 无终止指令、move-result 与前一条 invoke 返回类别不符、字段访问
     * 类别与字段类型不符、不支持指令的操作数形状畸形、move-exception
     * 不在 handler 入口。
     * 操作数本身畸形时跳过对应检查（encode 阶段会报具体错误）。
     */
    private static void semanticCheck(ParsedMethod pm, int registers,
                                      int insWords, String methodSig,
                                      boolean completeMethod,
                                      Map<String, Integer> labelPc,
                                      int[] pcs, List<Issue> issues,
                                      boolean collectErrors) throws AsmError {
        List<Issue> errs = new ArrayList<Issue>();
        String returnType = null;
        if (methodSig != null && signatureError(methodSig) == null) {
            returnType = methodSig.substring(methodSig.indexOf(')') + 1);
        }
        int totalUnits = pcs[pm.insns.size()];
        Set<Integer> handlerPcs = new HashSet<Integer>();
        for (CatchDecl cd : pm.catches) {
            Integer hp = labelPc.get(cd.handlerLabel);
            if (hp != null) handlerPcs.add(hp);
        }
        for (int idx = 0; idx < pm.insns.size(); idx++) {
            Insn insn = pm.insns.get(idx);
            String m = insn.mnemonic;
            List<String> ops = splitOperands(insn);
            if (UNSUPPORTED_OPS.contains(m)) {
                checkUnsupportedOperands(insn, ops, pm, registers, insWords, errs);
                continue;
            }
            if (!OPS.containsKey(m)) continue; // encode 报未知指令
            // move-exception 只能出现在 catch handler 入口第一条
            if ("move-exception".equals(m)) {
                if (!handlerPcs.contains(pcs[idx])) {
                    errs.add(new Issue(insn.line, true,
                            "move-exception is only legal at a catch handler "
                            + "entry (declare .catch/.catchall pointing here)"));
                }
                continue;
            }
            // 返回类型
            if (returnType != null && m.startsWith("return")) {
                String want = "V".equals(returnType) ? "return-void"
                        : ("J".equals(returnType) || "D".equals(returnType))
                                ? "return-wide"
                        : (returnType.startsWith("L") || returnType.startsWith("["))
                                ? "return-object" : "return";
                if (!m.equals(want)) {
                    errs.add(new Issue(insn.line, true,
                            m + " does not match method return type "
                            + returnType + " (expected " + want + ")"));
                }
            }
            // 分支到方法末尾（标签在最后一条指令之后）
            if ((m.startsWith("goto") || m.startsWith("if-"))
                    && !ops.isEmpty()) {
                String target = ops.get(ops.size() - 1).trim();
                if (target.startsWith(":")) {
                    Integer pc = labelPc.get(target.substring(1));
                    if (pc != null && pc >= totalUnits) {
                        errs.add(new Issue(insn.line, true,
                                m + " branches to " + target
                                + " at end of method (no instruction there)"));
                    }
                }
            }
            // invoke / filled-new-array 寄存器字数与 wide 配对
            if (m.startsWith("invoke-") || m.startsWith("filled-new-array")) {
                checkInvokeRegs(insn, ops, registers, insWords, errs);
            }
            // 类型操作数类别
            if (("check-cast".equals(m) || "instance-of".equals(m))
                    && ops.size() >= 2) {
                String type = ops.get(ops.size() - 1).trim();
                if (DexTools.typeDescriptorError(type) == null
                        && !type.startsWith("L") && !type.startsWith("[")) {
                    errs.add(new Issue(insn.line, true,
                            m + " type must be a reference type, got: " + type));
                }
            }
            if ("new-instance".equals(m) && ops.size() == 2) {
                String type = ops.get(1).trim();
                if (DexTools.typeDescriptorError(type) == null
                        && !type.startsWith("L")) {
                    errs.add(new Issue(insn.line, true,
                            "new-instance type must be a class type, got: " + type));
                }
            }
            if (("new-array".equals(m) || m.startsWith("filled-new-array"))
                    && ops.size() >= 2) {
                String type = ops.get(ops.size() - 1).trim();
                if (DexTools.typeDescriptorError(type) == null
                        && !type.startsWith("[")) {
                    errs.add(new Issue(insn.line, true,
                            m + " type must be an array type, got: " + type));
                }
            }
            if ("const-class".equals(m) && ops.size() == 2
                    && "V".equals(ops.get(1).trim())) {
                errs.add(new Issue(insn.line, true,
                        "const-class type must not be V"));
            }
            // 字段访问类别 vs 字段类型
            if ((m.startsWith("iget") || m.startsWith("iput")
                    || m.startsWith("sget") || m.startsWith("sput"))
                    && ops.size() >= 2) {
                String ref = ops.get(ops.size() - 1).trim();
                int colon = ref.lastIndexOf(':');
                if (colon > 0) {
                    String type = ref.substring(colon + 1);
                    if (DexTools.typeDescriptorError(type) == null
                            && !fieldCategoryMatches(m, type)) {
                        errs.add(new Issue(insn.line, true,
                                m + " does not match field type " + type
                                + " in " + ref));
                    }
                }
            }
            // wide 寄存器对越界
            for (int pos : wideOperandPositions(m, ops.size())) {
                if (pos < ops.size()) {
                    checkWidePair(insn, ops.get(pos), registers, insWords, errs);
                }
            }
            // move-result 与前一条 invoke/filled-new-array 配对
            if (m.startsWith("move-result")) {
                checkMoveResult(pm, idx, errs);
            }
        }
        if (completeMethod && !pm.insns.isEmpty()) {
            Insn last = pm.insns.get(pm.insns.size() - 1);
            String lm = last.mnemonic;
            if (!lm.startsWith("return") && !lm.equals("throw")
                    && !lm.startsWith("goto")) {
                errs.add(new Issue(last.line, true,
                        "method ends with " + lm
                        + " (no return/throw/goto terminator; "
                        + "fall-through past end of method)"));
            }
        }
        if (!errs.isEmpty()) {
            if (collectErrors) {
                issues.addAll(errs);
            } else {
                Issue first = errs.get(0);
                throw new AsmError(first.line, first.message);
            }
        }
    }

    private static boolean fieldCategoryMatches(String m, String type) {
        char c = type.charAt(0);
        if (m.endsWith("-wide")) return c == 'J' || c == 'D';
        if (m.endsWith("-object")) return c == 'L' || c == '[';
        if (m.endsWith("-boolean")) return c == 'Z';
        if (m.endsWith("-byte")) return c == 'B';
        if (m.endsWith("-char")) return c == 'C';
        if (m.endsWith("-short")) return c == 'S';
        // iget/iput/sget/sput 本体：32 位非引用（宽容 int 类与 float）
        return "IFZBCS".indexOf(c) >= 0 && type.length() == 1;
    }

    /** 该指令中 wide 寄存器操作数的位置（下标 into ops）。 */
    private static int[] wideOperandPositions(String m, int opCount) {
        if (m.startsWith("move-wide") || m.startsWith("move-result-wide")
                || m.equals("return-wide") || m.startsWith("const-wide")) {
            return m.startsWith("move-wide") && !m.startsWith("move-result")
                    ? new int[]{0, 1} : new int[]{0};
        }
        if (m.equals("aget-wide") || m.equals("aput-wide")
                || m.equals("iget-wide") || m.equals("iput-wide")
                || m.equals("sget-wide") || m.equals("sput-wide")) {
            return new int[]{0};
        }
        if (m.equals("cmp-long") || m.equals("cmpl-double")
                || m.equals("cmpg-double")) {
            return new int[]{1, 2};
        }
        // 一元运算
        if (m.equals("neg-long") || m.equals("not-long")
                || m.equals("neg-double") || m.equals("long-to-double")
                || m.equals("double-to-long")) return new int[]{0, 1};
        if (m.equals("int-to-long") || m.equals("int-to-double")
                || m.equals("float-to-long") || m.equals("float-to-double")) {
            return new int[]{0};
        }
        if (m.equals("long-to-int") || m.equals("long-to-float")
                || m.equals("double-to-int") || m.equals("double-to-float")) {
            return new int[]{1};
        }
        // 二元 long/double（移位量是 int，不是 wide）
        String base = m.endsWith("/2addr")
                ? m.substring(0, m.length() - 6) : m;
        if (base.endsWith("-long") || base.endsWith("-double")) {
            if (m.endsWith("/2addr")) return new int[]{0, 1};
            if (base.startsWith("shl-") || base.startsWith("shr-")
                    || base.startsWith("ushr-")) return new int[]{0, 1};
            return new int[]{0, 1, 2};
        }
        return new int[0];
    }

    private static void checkWidePair(Insn insn, String token, int registers,
                                      int insWords, List<Issue> errs) {
        if (registers < 0) return;
        int reg;
        try {
            reg = parseReg(token, insn, registers, insWords);
        } catch (AsmError e) {
            return; // encode 报具体错误
        }
        if (reg + 1 >= registers) {
            errs.add(new Issue(insn.line, true,
                    insn.mnemonic + " wide register pair v" + reg + "/v"
                    + (reg + 1) + " exceeds .registers " + registers));
        }
    }

    private static void checkInvokeRegs(Insn insn, List<String> ops,
                                        int registers, int insWords,
                                        List<Issue> errs) {
        String m = insn.mnemonic;
        if (ops.size() != 2) return; // encode 报操作数个数
        int[] regs;
        try {
            if (m.endsWith("/range")) {
                int[] range = regRange(insn, ops.get(0), registers, insWords);
                regs = new int[range[1]];
                for (int i = 0; i < range[1]; i++) regs[i] = range[0] + i;
            } else {
                regs = regList(insn, ops.get(0), registers, insWords);
            }
        } catch (AsmError e) {
            return;
        }
        if (m.startsWith("filled-new-array")) {
            String type = ops.get(1).trim();
            if (type.startsWith("[") && type.length() >= 2) {
                char elem = type.charAt(1);
                if (elem == 'J' || elem == 'D') {
                    if (regs.length % 2 != 0) {
                        errs.add(new Issue(insn.line, true,
                                m + " of wide elements needs register pairs, got "
                                + regs.length + " registers"));
                    }
                    for (int i = 0; i + 1 < regs.length; i += 2) {
                        if (regs[i + 1] != regs[i] + 1) {
                            errs.add(new Issue(insn.line, true,
                                    m + " wide element pair must be consecutive "
                                    + "registers (v" + regs[i] + ", v"
                                    + regs[i + 1] + ")"));
                        }
                    }
                }
            }
            return;
        }
        String ref = ops.get(1).trim();
        int paren = ref.indexOf('(');
        if (paren < 0) return; // methodIndex 报格式
        String sig = ref.substring(paren);
        if (signatureError(sig) != null) return;
        boolean isStatic = m.startsWith("invoke-static");
        int expected = insWordsOf(sig, isStatic);
        if (regs.length != expected) {
            errs.add(new Issue(insn.line, true,
                    m + " register count " + regs.length
                    + " does not match signature " + sig + " ("
                    + (isStatic ? "no this, " : "this + ")
                    + "parameter words = " + expected + ")"));
            return;
        }
        // wide 参数必须成对连续
        int pos = isStatic ? 0 : 1;
        int close = sig.indexOf(')');
        int i = 1;
        while (i < close) {
            int end = typeEnd(sig, i);
            char c = sig.charAt(i);
            if (c == 'J' || c == 'D') {
                if (pos + 1 < regs.length && regs[pos + 1] != regs[pos] + 1) {
                    errs.add(new Issue(insn.line, true,
                            m + " wide parameter must be a consecutive "
                            + "register pair (v" + regs[pos] + ", v"
                            + regs[pos + 1] + ")"));
                }
                if (registers >= 0 && pos < regs.length
                        && regs[pos] + 1 >= registers) {
                    errs.add(new Issue(insn.line, true,
                            m + " wide parameter pair v" + regs[pos] + "/v"
                            + (regs[pos] + 1) + " exceeds .registers "
                            + registers));
                }
                pos += 2;
            } else {
                pos += 1;
            }
            i = end;
        }
    }

    private static void checkMoveResult(ParsedMethod pm, int idx,
                                        List<Issue> errs) {
        Insn insn = pm.insns.get(idx);
        if (idx == 0) {
            errs.add(new Issue(insn.line, true,
                    insn.mnemonic + " without preceding invoke"));
            return;
        }
        Insn prev = pm.insns.get(idx - 1);
        String pmn = prev.mnemonic;
        if (UNSUPPORTED_OPS.contains(pmn)) return; // 已有 warning
        String returnType = null;
        if (pmn.startsWith("filled-new-array")) {
            returnType = "Ljava/lang/Object;";
        } else if (pmn.startsWith("invoke-")) {
            List<String> pops = splitOperands(prev);
            if (pops.size() != 2) return;
            String ref = pops.get(1).trim();
            int paren = ref.indexOf('(');
            if (paren < 0) return;
            String sig = ref.substring(paren);
            if (signatureError(sig) != null) return;
            returnType = sig.substring(sig.indexOf(')') + 1);
        } else {
            errs.add(new Issue(insn.line, true,
                    insn.mnemonic + " must immediately follow an invoke, "
                    + "preceded by " + pmn));
            return;
        }
        String want = "V".equals(returnType) ? null
                : ("J".equals(returnType) || "D".equals(returnType))
                        ? "move-result-wide"
                : (returnType.startsWith("L") || returnType.startsWith("["))
                        ? "move-result-object" : "move-result";
        if (want == null) {
            errs.add(new Issue(insn.line, true,
                    insn.mnemonic + " after invoke returning V"));
        } else if (!insn.mnemonic.equals(want)) {
            errs.add(new Issue(insn.line, true,
                    insn.mnemonic + " does not match invoke return type "
                    + returnType + " (expected " + want + ")"));
        }
    }

    /** 不支持指令只 warning 的前提是操作数形状合法；畸形操作数是 error。 */
    private static void checkUnsupportedOperands(Insn insn, List<String> ops,
                                                 ParsedMethod pm,
                                                 int registers, int insWords,
                                                 List<Issue> errs) {
        String m = insn.mnemonic;
        String bad = null;
        try {
            if (m.equals("packed-switch") || m.equals("sparse-switch")
                    || m.equals("fill-array-data")) {
                if (ops.size() != 2) {
                    bad = m + " expects vReg, :label";
                } else {
                    parseReg(ops.get(0), insn, registers, insWords);
                    String label = ops.get(1).trim();
                    if (!label.startsWith(":")
                            || !pm.labels.containsKey(label.substring(1))) {
                        bad = m + " expects a defined :label target, got: "
                                + ops.get(1);
                    }
                }
            } else if (m.startsWith("invoke-custom")) {
                if (ops.size() < 2) {
                    bad = m + " expects {regs}, call_site reference";
                } else if (m.endsWith("/range")) {
                    regRange(insn, ops.get(0), registers, insWords);
                } else {
                    regList(insn, ops.get(0), registers, insWords);
                }
            } else if (m.startsWith("invoke-polymorphic")) {
                if (ops.size() < 2) {
                    bad = m + " expects {regs}, method reference, proto";
                } else {
                    if (m.endsWith("/range")) {
                        regRange(insn, ops.get(0), registers, insWords);
                    } else {
                        regList(insn, ops.get(0), registers, insWords);
                    }
                    methodIndex(insn, ops.get(1), null);
                    if (ops.size() >= 3) {
                        String proto = ops.get(2).trim();
                        if (!proto.startsWith("proto@")
                                && signatureError(proto) != null) {
                            bad = m + " proto invalid: " + proto;
                        }
                    }
                }
            } else if (m.equals("const-method-handle")) {
                if (ops.size() != 2) {
                    bad = m + " expects vReg, method handle reference";
                } else {
                    parseReg(ops.get(0), insn, registers, insWords);
                    String ref = ops.get(1).trim();
                    if (!ref.startsWith("method_handle@")
                            && !ref.contains("->")) {
                        bad = m + " handle reference invalid: " + ref;
                    }
                }
            } else if (m.equals("const-method-type")) {
                if (ops.size() != 2) {
                    bad = m + " expects vReg, (signature)return";
                } else {
                    parseReg(ops.get(0), insn, registers, insWords);
                    String proto = ops.get(1).trim();
                    if (!proto.startsWith("method_type@")
                            && signatureError(proto) != null) {
                        bad = m + " proto invalid: " + proto;
                    }
                }
            }
        } catch (AsmError e) {
            bad = e.getMessage();
        }
        if (bad != null) errs.add(new Issue(insn.line, true, bad));
    }

    /** 编码一条指令并追加到 units；返回该指令需要的 outs 字数（invoke 等）。 */
    private static int encode(Insn insn, OpInfo op, List<String> ops, int pc,
                              int registers, int insWords,
                              Map<String, Integer> labelPc, Set<String> usedLabels,
                              DexRefs refs, List<Integer> units) throws AsmError {
        String m = insn.mnemonic;
        switch (op.format) {
            case F_10X:
                expectOps(insn, ops, 0);
                units.add(op.opcode);
                return 0;
            case F_11X: {
                expectOps(insn, ops, 1);
                int a = reg8(insn, ops.get(0), registers, insWords);
                units.add(op.opcode | (a << 8));
                return 0;
            }
            case F_12X: {
                expectOps(insn, ops, 2);
                int a = reg4(insn, ops.get(0), registers, insWords);
                int b = reg4(insn, ops.get(1), registers, insWords);
                units.add(op.opcode | (a << 8) | (b << 12));
                return 0;
            }
            case F_MOVE: {
                expectOps(insn, ops, 2);
                int a = parseReg(ops.get(0), insn, registers, insWords);
                int b = parseReg(ops.get(1), insn, registers, insWords);
                if (a <= 15 && b <= 15) {
                    units.add(op.opcode | (a << 8) | (b << 12));
                } else if (a <= 255) {
                    units.add((op.opcode + 1) | (a << 8));
                    units.add(b);
                } else {
                    units.add(op.opcode + 2);
                    units.add(a);
                    units.add(b);
                }
                return 0;
            }
            case F_22X: {
                expectOps(insn, ops, 2);
                int a = reg8(insn, ops.get(0), registers, insWords);
                int b = parseReg(ops.get(1), insn, registers, insWords);
                units.add(op.opcode | (a << 8));
                units.add(b);
                return 0;
            }
            case F_32X: {
                expectOps(insn, ops, 2);
                int a = parseReg(ops.get(0), insn, registers, insWords);
                int b = parseReg(ops.get(1), insn, registers, insWords);
                units.add(op.opcode);
                units.add(a);
                units.add(b);
                return 0;
            }
            case F_11N: {
                expectOps(insn, ops, 2);
                int a = reg4(insn, ops.get(0), registers, insWords);
                long lit = literal(insn, ops.get(1));
                if (lit < -8 || lit > 7) {
                    throw new AsmError(insn.line,
                            "const/4 literal out of range [-8,7]: " + lit);
                }
                units.add(op.opcode | (a << 8) | (((int) lit & 0xf) << 12));
                return 0;
            }
            case F_21S: {
                expectOps(insn, ops, 2);
                int a = reg8(insn, ops.get(0), registers, insWords);
                long lit = literal(insn, ops.get(1));
                if (lit < -32768 || lit > 32767) {
                    throw new AsmError(insn.line,
                            m + " literal out of range [-32768,32767]: " + lit);
                }
                units.add(op.opcode | (a << 8));
                units.add((int) lit & 0xffff);
                return 0;
            }
            case F_31I: {
                expectOps(insn, ops, 2);
                int a = reg8(insn, ops.get(0), registers, insWords);
                long lit = literal(insn, ops.get(1));
                if (lit < Integer.MIN_VALUE || lit > 0xffffffffL) {
                    throw new AsmError(insn.line, m + " literal out of 32-bit range: " + lit);
                }
                units.add(op.opcode | (a << 8));
                units.add((int) lit & 0xffff);
                units.add((int) (lit >>> 16) & 0xffff);
                return 0;
            }
            case F_21H: {
                expectOps(insn, ops, 2);
                int a = reg8(insn, ops.get(0), registers, insWords);
                long lit = literal(insn, ops.get(1));
                if ((lit & 0xffffL) != 0 || lit < Integer.MIN_VALUE || lit > 0xffffffffL) {
                    throw new AsmError(insn.line,
                            "const/high16 literal must be a 32-bit value with low 16 bits zero: "
                            + ops.get(1));
                }
                units.add(op.opcode | (a << 8));
                units.add((int) (lit >>> 16) & 0xffff);
                return 0;
            }
            case F_21H_WIDE: {
                expectOps(insn, ops, 2);
                int a = reg8(insn, ops.get(0), registers, insWords);
                long lit = literal(insn, ops.get(1));
                if ((lit & 0xffffffffffffL) != 0) {
                    throw new AsmError(insn.line,
                            "const-wide/high16 literal must have low 48 bits zero: "
                            + ops.get(1));
                }
                units.add(op.opcode | (a << 8));
                units.add((int) (lit >>> 48) & 0xffff);
                return 0;
            }
            case F_51L: {
                expectOps(insn, ops, 2);
                int a = reg8(insn, ops.get(0), registers, insWords);
                long lit = literal(insn, ops.get(1));
                units.add(op.opcode | (a << 8));
                for (int k = 0; k < 4; k++) units.add((int) (lit >>> (16 * k)) & 0xffff);
                return 0;
            }
            case F_21C_STR: case F_31C_STR: {
                expectOps(insn, ops, 2);
                int a = reg8(insn, ops.get(0), registers, insWords);
                String s = stringLiteral(insn, ops.get(1));
                int idx = refs == null ? 0 : refs.stringIndex(s, insn);
                if (op.format == F_21C_STR) {
                    if (idx > 0xffff) {
                        throw new AsmError(insn.line,
                                "string index " + idx + " > 65535, use const-string/jumbo");
                    }
                    units.add(op.opcode | (a << 8));
                    units.add(idx);
                } else {
                    units.add(op.opcode | (a << 8));
                    units.add(idx & 0xffff);
                    units.add((idx >>> 16) & 0xffff);
                }
                return 0;
            }
            case F_21C_TYPE: {
                expectOps(insn, ops, 2);
                int a = reg8(insn, ops.get(0), registers, insWords);
                int idx = typeIndex(insn, ops.get(1), refs);
                units.add(op.opcode | (a << 8));
                units.add(idx);
                return 0;
            }
            case F_22C_TYPE: {
                expectOps(insn, ops, 3);
                int a = reg4(insn, ops.get(0), registers, insWords);
                int b = reg4(insn, ops.get(1), registers, insWords);
                int idx = typeIndex(insn, ops.get(2), refs);
                units.add(op.opcode | (a << 8) | (b << 12));
                units.add(idx);
                return 0;
            }
            case F_22C_FIELD: {
                expectOps(insn, ops, 3);
                int a = reg4(insn, ops.get(0), registers, insWords);
                int b = reg4(insn, ops.get(1), registers, insWords);
                int idx = fieldIndex(insn, ops.get(2), refs);
                units.add(op.opcode | (a << 8) | (b << 12));
                units.add(idx);
                return 0;
            }
            case F_21C_FIELD: {
                expectOps(insn, ops, 2);
                int a = reg8(insn, ops.get(0), registers, insWords);
                int idx = fieldIndex(insn, ops.get(1), refs);
                units.add(op.opcode | (a << 8));
                units.add(idx);
                return 0;
            }
            case F_35C_METHOD: case F_35C_TYPE: {
                expectOps(insn, ops, 2);
                int[] regs = regList(insn, ops.get(0), registers, insWords);
                if (regs.length > 5) {
                    throw new AsmError(insn.line,
                            m + " takes at most 5 registers, got " + regs.length
                            + " (use the /range form)");
                }
                for (int reg : regs) {
                    if (reg > 15) {
                        throw new AsmError(insn.line,
                                m + " register v" + reg + " > v15 (use the /range form)");
                    }
                }
                int idx = op.format == F_35C_METHOD
                        ? methodIndex(insn, ops.get(1), refs)
                        : typeIndex(insn, ops.get(1), refs);
                int g = regs.length == 5 ? regs[4] : 0;
                int cdef = 0;
                for (int k = 0; k < regs.length && k < 4; k++) cdef |= regs[k] << (4 * k);
                // 35c A|G|op：寄存器数在高 nibble，G 在低 nibble
                units.add(op.opcode | (g << 8) | (regs.length << 12));
                units.add(idx);
                units.add(cdef);
                return regs.length;
            }
            case F_3RC_METHOD: case F_3RC_TYPE: {
                expectOps(insn, ops, 2);
                int[] range = regRange(insn, ops.get(0), registers, insWords);
                int count = range[1];
                if (count > 255) {
                    throw new AsmError(insn.line, m + " register count > 255: " + count);
                }
                int idx = op.format == F_3RC_METHOD
                        ? methodIndex(insn, ops.get(1), refs)
                        : typeIndex(insn, ops.get(1), refs);
                units.add(op.opcode | (count << 8));
                units.add(idx);
                units.add(range[0]);
                return count;
            }
            case F_10T: case F_20T: case F_30T: {
                expectOps(insn, ops, 1);
                int off = branchOffset(insn, ops.get(0), pc, labelPc, usedLabels);
                if (op.format == F_10T) {
                    if (off < -128 || off > 127) {
                        throw new AsmError(insn.line,
                                "goto offset out of range [-128,127]: " + off
                                + " (use goto/16)");
                    }
                    units.add(op.opcode | ((off & 0xff) << 8));
                } else if (op.format == F_20T) {
                    if (off < -32768 || off > 32767) {
                        throw new AsmError(insn.line,
                                "goto/16 offset out of range: " + off + " (use goto/32)");
                    }
                    units.add(op.opcode);
                    units.add(off & 0xffff);
                } else {
                    units.add(op.opcode);
                    units.add(off & 0xffff);
                    units.add((off >>> 16) & 0xffff);
                }
                return 0;
            }
            case F_22T: {
                expectOps(insn, ops, 3);
                int a = reg4(insn, ops.get(0), registers, insWords);
                int b = reg4(insn, ops.get(1), registers, insWords);
                int off = branchOffset(insn, ops.get(2), pc, labelPc, usedLabels);
                if (off < -32768 || off > 32767) {
                    throw new AsmError(insn.line, m + " offset out of range: " + off);
                }
                units.add(op.opcode | (a << 8) | (b << 12));
                units.add(off & 0xffff);
                return 0;
            }
            case F_21T: {
                expectOps(insn, ops, 2);
                int a = reg8(insn, ops.get(0), registers, insWords);
                int off = branchOffset(insn, ops.get(1), pc, labelPc, usedLabels);
                if (off < -32768 || off > 32767) {
                    throw new AsmError(insn.line, m + " offset out of range: " + off);
                }
                units.add(op.opcode | (a << 8));
                units.add(off & 0xffff);
                return 0;
            }
            case F_23X: {
                expectOps(insn, ops, 3);
                int a = reg8(insn, ops.get(0), registers, insWords);
                int b = reg8(insn, ops.get(1), registers, insWords);
                int c = reg8(insn, ops.get(2), registers, insWords);
                units.add(op.opcode | (a << 8));
                units.add(b | (c << 8));
                return 0;
            }
            case F_22S: {
                expectOps(insn, ops, 3);
                int a = reg4(insn, ops.get(0), registers, insWords);
                int b = reg4(insn, ops.get(1), registers, insWords);
                long lit = literal(insn, ops.get(2));
                if (lit < -32768 || lit > 32767) {
                    throw new AsmError(insn.line,
                            m + " literal out of range [-32768,32767]: " + lit);
                }
                units.add(op.opcode | (a << 8) | (b << 12));
                units.add((int) lit & 0xffff);
                return 0;
            }
            case F_22B: {
                expectOps(insn, ops, 3);
                int a = reg8(insn, ops.get(0), registers, insWords);
                int b = reg8(insn, ops.get(1), registers, insWords);
                long lit = literal(insn, ops.get(2));
                if (lit < -128 || lit > 127) {
                    throw new AsmError(insn.line,
                            m + " literal out of range [-128,127]: " + lit);
                }
                units.add(op.opcode | (a << 8));
                units.add(b | (((int) lit & 0xff) << 8));
                return 0;
            }
            default:
                throw new AsmError(insn.line, "internal: unhandled format for " + m);
        }
    }

    private static void expectOps(Insn insn, List<String> ops, int n) throws AsmError {
        if (ops.size() != n) {
            throw new AsmError(insn.line, insn.mnemonic + " expects " + n
                    + " operand(s), got " + ops.size() + ": " + insn.operands);
        }
    }

    /** 按顶层逗号拆操作数（{} 寄存器表与字符串字面量内的逗号不拆）。 */
    private static List<String> splitOperands(Insn insn) {
        List<String> out = new ArrayList<String>();
        String s = insn.operands;
        if (s.length() == 0) return out;
        int depth = 0;
        boolean inString = false;
        int start = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (inString) {
                if (c == '\\') i++;
                else if (c == '"') inString = false;
            } else if (c == '"') {
                inString = true;
            } else if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
            } else if (c == ',' && depth == 0) {
                out.add(s.substring(start, i).trim());
                start = i + 1;
            }
        }
        out.add(s.substring(start).trim());
        return out;
    }

    /** 解析 vN/pN。pN 按 registers-insWords 换算；未知时占位为 N 且不查范围。 */
    private static int parseReg(String token, Insn insn, int registers, int insWords)
            throws AsmError {
        String t = token.trim();
        if (t.length() < 2 || (t.charAt(0) != 'v' && t.charAt(0) != 'p')) {
            throw new AsmError(insn.line, "expected register vN/pN, got: " + token);
        }
        int n;
        String digits = t.substring(1);
        for (int i = 0; i < digits.length(); i++) {
            if (!Character.isDigit(digits.charAt(i))) {
                throw new AsmError(insn.line, "bad register: " + token);
            }
        }
        try {
            n = Integer.parseInt(digits);
        } catch (NumberFormatException e) {
            throw new AsmError(insn.line, "bad register: " + token);
        }
        if (n < 0 || n > 0xffff) {
            throw new AsmError(insn.line, "register out of range: " + token);
        }
        if (t.charAt(0) == 'p') {
            if (insWords >= 0 && n >= insWords) {
                throw new AsmError(insn.line,
                        "parameter register p" + n + " out of range (ins=" + insWords + ")");
            }
            if (registers >= 0 && insWords >= 0) {
                return registers - insWords + n;
            }
            if (registers >= 0 && n >= registers) {
                // ins 未知时 pN 至少须 < .registers，否则必然越界
                throw new AsmError(insn.line,
                        "parameter register p" + n + " >= .registers "
                        + registers);
            }
            return n; // 占位（校验模式且寄存器数未知）
        }
        if (registers >= 0 && n >= registers) {
            throw new AsmError(insn.line,
                    "register v" + n + " >= .registers " + registers);
        }
        return n;
    }

    private static int reg4(Insn insn, String token, int registers, int insWords)
            throws AsmError {
        int r = parseReg(token, insn, registers, insWords);
        if (r > 15) {
            throw new AsmError(insn.line, insn.mnemonic
                    + " register " + token + " (v" + r + ") exceeds v15 for this format");
        }
        return r;
    }

    private static int reg8(Insn insn, String token, int registers, int insWords)
            throws AsmError {
        int r = parseReg(token, insn, registers, insWords);
        if (r > 255) {
            throw new AsmError(insn.line, insn.mnemonic
                    + " register " + token + " (v" + r + ") exceeds v255 for this format");
        }
        return r;
    }

    private static int[] regList(Insn insn, String token, int registers, int insWords)
            throws AsmError {
        String t = token.trim();
        if (!t.startsWith("{") || !t.endsWith("}")) {
            throw new AsmError(insn.line,
                    insn.mnemonic + " expects register list {v0, ...}, got: " + token);
        }
        String inner = t.substring(1, t.length() - 1).trim();
        if (inner.length() == 0) return new int[0];
        if (inner.contains("..")) {
            throw new AsmError(insn.line,
                    insn.mnemonic + " register range needs the /range form: " + token);
        }
        String[] parts = inner.split(",");
        int[] regs = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            regs[i] = parseReg(parts[i], insn, registers, insWords);
        }
        return regs;
    }

    /** 返回 {firstReg, count}。 */
    private static int[] regRange(Insn insn, String token, int registers, int insWords)
            throws AsmError {
        String t = token.trim();
        if (!t.startsWith("{") || !t.endsWith("}")) {
            throw new AsmError(insn.line,
                    insn.mnemonic + " expects register range {vA .. vB}, got: " + token);
        }
        String inner = t.substring(1, t.length() - 1).trim();
        if (inner.length() == 0) return new int[]{0, 0}; // {} = count 0
        int dots = inner.indexOf("..");
        if (dots < 0) {
            throw new AsmError(insn.line,
                    insn.mnemonic + " expects {vA .. vB}, got: " + token);
        }
        int first = parseReg(inner.substring(0, dots), insn, registers, insWords);
        int last = parseReg(inner.substring(dots + 2), insn, registers, insWords);
        int count = last - first + 1;
        if (count <= 0) {
            throw new AsmError(insn.line, "register range end before start: " + token);
        }
        if (registers >= 0 && count > 0 && first + count > registers) {
            throw new AsmError(insn.line,
                    "register range exceeds .registers " + registers + ": " + token);
        }
        return new int[]{first, count};
    }

    private static int branchOffset(Insn insn, String token, int pc,
                                    Map<String, Integer> labelPc,
                                    Set<String> usedLabels) throws AsmError {
        String t = token.trim();
        if (!t.startsWith(":") || !isLabelName(t.substring(1))) {
            throw new AsmError(insn.line,
                    insn.mnemonic + " expects a :label target, got: " + token);
        }
        String name = t.substring(1);
        Integer target = labelPc.get(name);
        if (target == null) {
            throw new AsmError(insn.line, "undefined label :" + name);
        }
        usedLabels.add(name);
        return target - pc;
    }

    /** 字面量：十进制/0x 十六进制/负数/L 后缀/# 前缀/浮点（const 用位模式）。 */
    private static long literal(Insn insn, String token) throws AsmError {
        String t = token.trim();
        try {
            return parseLongLiteral(t);
        } catch (NumberFormatException e) {
            // 浮点字面量：1.5f / 1.5 / 1e3 等，按位模式编码（const/const-wide）
            try {
                if (t.endsWith("f") || t.endsWith("F")) {
                    return Float.floatToRawIntBits(
                            Float.parseFloat(t.substring(0, t.length() - 1))) & 0xffffffffL;
                }
                if (t.contains(".") || t.contains("e") || t.contains("E")) {
                    return Double.doubleToRawLongBits(Double.parseDouble(t));
                }
            } catch (NumberFormatException ignored) {
                // 落到下面统一报错
            }
            throw new AsmError(insn.line, "bad literal: " + token);
        }
    }

    static long parseLongLiteral(String t) {
        String s = t.trim();
        if (s.startsWith("#")) s = s.substring(1);
        boolean negative = false;
        if (s.startsWith("-")) {
            negative = true;
            s = s.substring(1);
        } else if (s.startsWith("+")) {
            s = s.substring(1);
        }
        if (s.endsWith("L") || s.endsWith("l")) s = s.substring(0, s.length() - 1);
        long v;
        if (s.startsWith("0x") || s.startsWith("0X")) {
            v = Long.parseUnsignedLong(s.substring(2), 16);
        } else {
            v = Long.parseUnsignedLong(s, 10);
        }
        if (negative) {
            // 负字面量幅值上限 2^63：-0xFFFFFFFFFFFFFFFF 之类不能
            // 按无符号位模式回绕成正数（旧实现 -(-1)=1 静默改值）
            if (v < 0 && v != Long.MIN_VALUE) {
                throw new NumberFormatException(
                        "negative literal out of range: " + t);
            }
            return -v;
        }
        return v;
    }

    private static String stringLiteral(Insn insn, String token) throws AsmError {
        String t = token.trim();
        if (t.length() < 2 || t.charAt(0) != '"' || t.charAt(t.length() - 1) != '"') {
            throw new AsmError(insn.line,
                    "const-string expects a quoted string, got: " + token);
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i + 1 < t.length(); i++) {
            char c = t.charAt(i);
            if (c == '"') {
                throw new AsmError(insn.line,
                        "unescaped quote in string literal: " + token);
            }
            if (c != '\\') {
                sb.append(c);
                continue;
            }
            if (i + 1 >= t.length() - 1 && t.charAt(i + 1) == '"') {
                // \" 在末尾前：正常转义引号
            }
            char e = t.charAt(++i);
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
                    if (i + 4 >= t.length()) {
                        throw new AsmError(insn.line, "bad \\u escape in string literal");
                    }
                    try {
                        sb.append((char) Integer.parseInt(t.substring(i + 1, i + 5), 16));
                    } catch (NumberFormatException ex) {
                        throw new AsmError(insn.line, "bad \\u escape in string literal");
                    }
                    i += 4;
                    break;
                }
                default:
                    throw new AsmError(insn.line, "unknown escape \\" + e + " in string literal");
            }
        }
        return sb.toString();
    }

    private static int typeIndex(Insn insn, String token, DexRefs refs) throws AsmError {
        String desc = token.trim();
        String err = DexTools.typeDescriptorError(desc);
        if (err != null) {
            throw new AsmError(insn.line, "type descriptor invalid: " + desc + " (" + err + ")");
        }
        if (refs == null) return 0;
        return refs.typeIndex(desc, insn);
    }

    private static int fieldIndex(Insn insn, String token, DexRefs refs) throws AsmError {
        String ref = token.trim();
        int arrow = ref.indexOf("->");
        int colon = arrow < 0 ? -1 : ref.indexOf(':', arrow);
        if (arrow <= 0 || colon <= arrow + 2 || colon == ref.length() - 1) {
            throw new AsmError(insn.line,
                    "field reference expects Lowner;->name:type, got: " + ref);
        }
        String owner = ref.substring(0, arrow);
        String name = ref.substring(arrow + 2, colon);
        String type = ref.substring(colon + 1);
        if (DexTools.typeDescriptorError(owner) != null || !owner.startsWith("L")) {
            throw new AsmError(insn.line, "field owner descriptor invalid: " + owner);
        }
        if (DexTools.simpleNameError(name, false) != null) {
            throw new AsmError(insn.line, "field name invalid: " + name);
        }
        if (DexTools.typeDescriptorError(type) != null) {
            throw new AsmError(insn.line, "field type descriptor invalid: " + type);
        }
        if (refs == null) return 0;
        return refs.fieldIndex(ref, insn);
    }

    private static int methodIndex(Insn insn, String token, DexRefs refs) throws AsmError {
        String ref = token.trim();
        int arrow = ref.indexOf("->");
        int paren = arrow < 0 ? -1 : ref.indexOf('(', arrow);
        if (arrow <= 0 || paren <= arrow + 2) {
            throw new AsmError(insn.line,
                    "method reference expects Lowner;->name(signature)return, got: " + ref);
        }
        String owner = ref.substring(0, arrow);
        String name = ref.substring(arrow + 2, paren);
        String sig = ref.substring(paren);
        if (DexTools.typeDescriptorError(owner) != null
                || !(owner.startsWith("L") || owner.startsWith("["))) {
            throw new AsmError(insn.line, "method owner descriptor invalid: " + owner);
        }
        if (DexTools.simpleNameError(name, true) != null) {
            throw new AsmError(insn.line, "method name invalid: " + name);
        }
        String sigErr = signatureError(sig);
        if (sigErr != null) {
            throw new AsmError(insn.line, "method signature invalid: " + sigErr);
        }
        if (refs == null) return 0;
        return refs.methodIndex(ref, insn);
    }

    // ------------------------------------------------------------------ dex 引用表

    /**
     * 单 dex 的 id 池反查表（字符串/类型/字段/方法 -> 索引）。
     * 只读解析 header 声明的 id section；畸形条目跳过（DexTools.validate 会另行报告）。
     * 构建成本与 id 总数成正比，大 dex 每次补丁构建一次。
     */
    private static class DexRefs {
        private final Map<String, Integer> strings = new HashMap<String, Integer>();
        private final Map<String, Integer> types = new HashMap<String, Integer>();
        private final Map<String, Integer> fields = new HashMap<String, Integer>();
        private final Map<String, Integer> methods = new HashMap<String, Integer>();

        DexRefs(byte[] data) {
            DexTools.Info info = DexTools.info(data);
            int stringIdsOff = sectionOff(data, 60, info.stringCount);
            int typeIdsOff = sectionOff(data, 68, info.typeCount);
            int protoIdsOff = sectionOff(data, 76, info.protoCount);
            int fieldIdsOff = sectionOff(data, 84, info.fieldCount);
            int methodIdsOff = sectionOff(data, 92, info.methodCount);

            List<String> stringList = new ArrayList<String>(info.stringCount);
            for (int i = 0; i < info.stringCount; i++) {
                String s = null;
                try {
                    long off = DexTools.u32(data, stringIdsOff + i * 4);
                    if (off > 0 && off < data.length) {
                        int[] cur = {(int) off};
                        DexTools.readUleb128(data, cur);
                        s = DexTools.decodeMutf8(data, cur[0]);
                    }
                } catch (IllegalArgumentException ignored) {
                    s = null;
                }
                stringList.add(s);
                if (s != null && !strings.containsKey(s)) strings.put(s, i);
            }
            List<String> typeList = new ArrayList<String>(info.typeCount);
            for (int i = 0; i < info.typeCount; i++) {
                long descIdx = DexTools.u32(data, typeIdsOff + i * 4);
                String desc = descIdx < stringList.size() ? stringList.get((int) descIdx) : null;
                typeList.add(desc);
                if (desc != null && !types.containsKey(desc)) types.put(desc, i);
            }
            List<String> protoList = new ArrayList<String>(info.protoCount);
            for (int i = 0; i < info.protoCount; i++) {
                protoList.add(protoSignature(data, protoIdsOff + i * 12, typeList));
            }
            for (int i = 0; i < info.fieldCount; i++) {
                int at = fieldIdsOff + i * 8;
                int classIdx = DexTools.u16(data, at);
                int typeIdx = DexTools.u16(data, at + 2);
                long nameIdx = DexTools.u32(data, at + 4);
                if (classIdx < typeList.size() && typeIdx < typeList.size()
                        && nameIdx < stringList.size()
                        && typeList.get(classIdx) != null && typeList.get(typeIdx) != null
                        && stringList.get((int) nameIdx) != null) {
                    String full = typeList.get(classIdx) + "->"
                            + stringList.get((int) nameIdx) + ":" + typeList.get(typeIdx);
                    if (!fields.containsKey(full)) fields.put(full, i);
                }
            }
            for (int i = 0; i < info.methodCount; i++) {
                int at = methodIdsOff + i * 8;
                int classIdx = DexTools.u16(data, at);
                int protoIdx = DexTools.u16(data, at + 2);
                long nameIdx = DexTools.u32(data, at + 4);
                if (classIdx < typeList.size() && protoIdx < protoList.size()
                        && nameIdx < stringList.size()
                        && typeList.get(classIdx) != null && protoList.get(protoIdx) != null
                        && stringList.get((int) nameIdx) != null) {
                    String full = typeList.get(classIdx) + "->"
                            + stringList.get((int) nameIdx) + protoList.get(protoIdx);
                    if (!methods.containsKey(full)) methods.put(full, i);
                }
            }
        }

        private static int sectionOff(byte[] data, int headerOff, int count) {
            return count == 0 ? 0 : (int) DexTools.u32(data, headerOff);
        }

        private static String protoSignature(byte[] data, int protoOff,
                                             List<String> typeList) {
            try {
                long returnIdx = DexTools.u32(data, protoOff + 4);
                long paramsOff = DexTools.u32(data, protoOff + 8);
                if (returnIdx >= typeList.size() || typeList.get((int) returnIdx) == null) {
                    return null;
                }
                StringBuilder sb = new StringBuilder("(");
                if (paramsOff != 0) {
                    if (paramsOff + 4 > data.length) return null;
                    long n = DexTools.u32(data, (int) paramsOff);
                    if (n > 0x10000 || paramsOff + 4 + n * 2 > data.length) return null;
                    for (int i = 0; i < n; i++) {
                        int t = DexTools.u16(data, (int) paramsOff + 4 + i * 2);
                        if (t >= typeList.size() || typeList.get(t) == null) return null;
                        sb.append(typeList.get(t));
                    }
                }
                return sb.append(')').append(typeList.get((int) returnIdx)).toString();
            } catch (IllegalArgumentException e) {
                return null;
            }
        }

        int stringIndex(String s, Insn insn) throws AsmError {
            Integer idx = strings.get(s);
            if (idx == null) {
                throw new AsmError(insn.line,
                        "string not present in dex string pool (adding ids is not supported): \""
                        + abbrev(s) + "\"");
            }
            return idx;
        }

        int typeIndex(String desc, Insn insn) throws AsmError {
            Integer idx = types.get(desc);
            if (idx == null) {
                throw new AsmError(insn.line,
                        "type not present in dex type pool (adding ids is not supported): "
                        + desc);
            }
            if (idx > 0xffff) {
                throw new AsmError(insn.line, "type index > 65535: " + desc);
            }
            return idx;
        }

        int fieldIndex(String full, Insn insn) throws AsmError {
            Integer idx = fields.get(full);
            if (idx == null) {
                throw new AsmError(insn.line,
                        "field not present in dex field pool (adding ids is not supported): "
                        + full);
            }
            if (idx > 0xffff) {
                throw new AsmError(insn.line,
                        "field index " + idx + " > 65535, cannot encode "
                        + "in 16-bit field reference (refusing to truncate): "
                        + full);
            }
            return idx;
        }

        int methodIndex(String full, Insn insn) throws AsmError {
            Integer idx = methods.get(full);
            if (idx == null) {
                throw new AsmError(insn.line,
                        "method not present in dex method pool (adding ids is not supported): "
                        + full);
            }
            if (idx > 0xffff) {
                throw new AsmError(insn.line,
                        "method index " + idx + " > 65535, cannot encode "
                        + "in 16-bit method reference (refusing to truncate): "
                        + full);
            }
            return idx;
        }
    }

    // ------------------------------------------------------------------ 补丁

    /**
     * 方法级补丁（内存版，输入 dex 不修改）：不长于原方法原地写，
     * 更长时 code_item 重定位加长。
     *
     * <p>smaliMethodText 可为：完整 .method 块、纯指令 body（可带 .registers/.locals），
     * 或整类文本（自动抽取与目标同名同签名的方法块）。带 .method 头时其
     * name+signature 必须与目标一致；访问标志差异只警告不应用。</p>
     *
     * <p>成功条件全部满足才返回 ok：文本校验通过、指令在支持子集内、引用都在
     * id 池中、try/catch 嵌套/相邻子集、补丁后
     * {@link DexTools#validateError} 为 null。任一不满足返回 ok=false 与原因，
     * newDex=null。成功时已更新 SHA-1/Adler32（DexTools.fixChecksums）；
     * 新代码短于原长时尾部 nop 填充；长度变化时 debug_info_off 清零并警告。</p>
     */
    public static PatchResult patchMethod(byte[] dex, String className, String methodName,
                                          String signature, String smaliMethodText) {
        PatchResult r = new PatchResult();
        r.target = className + "->" + methodName + (signature == null ? "" : signature);
        if (dex == null || className == null || methodName == null
                || smaliMethodText == null) {
            r.error = "null argument";
            return r;
        }
        // UNSUPPORTED 标记只查目标方法块内（整类文本先抽块再查，见下方）：
        // 类里其他方法的标记不误杀本次补丁；抽块失败保持原抽块错误。
        String preErr = DexTools.validateError(dex);
        if (preErr != null) {
            r.error = "input dex does not validate, refusing to patch: " + preErr;
            return r;
        }
        DexIndex.MethodDetail detail;
        try {
            detail = DexIndex.of(dex).methodDetail(className, methodName, signature);
        } catch (IllegalArgumentException e) {
            r.error = e.getMessage();
            return r;
        }
        if (detail == null) {
            r.error = "method not found: " + r.target;
            return r;
        }
        r.target = detail.full;
        if (!detail.defined || !detail.hasCode) {
            r.error = "method has no code to patch (defined=" + detail.defined
                    + ", hasCode=" + detail.hasCode + "): " + detail.full;
            return r;
        }
        String sharedErr = sharedCodeError(dex, detail);
        if (sharedErr != null) {
            r.error = sharedErr;
            return r;
        }
        r.oldInsnsSize = detail.insnsSize;
        r.oldRegisters = detail.registersSize;

        // 抽取方法块（整类文本时）并解析
        List<String> lines = splitLines(smaliMethodText);
        int blockStart = 0;
        List<String> block = lines;
        boolean hasClass = false;
        String classDesc = null;
        int classCount = 0;
        for (String raw : lines) {
            String t = stripComment(raw).trim();
            if (t.startsWith(".class")) {
                hasClass = true;
                classCount++;
                String[] parts = t.split("\\s+");
                classDesc = parts[parts.length - 1];
            }
        }
        if (hasClass) {
            if (classCount > 1) {
                r.error = "class text contains " + classCount
                        + " .class directives";
                return r;
            }
            if (!detail.owner.equals(classDesc)) {
                r.error = ".class " + classDesc
                        + " does not match target class " + detail.owner;
                return r;
            }
            if (countMethodBlocks(lines, detail.name, detail.signature) > 1) {
                r.error = "class text contains duplicate .method blocks for "
                        + detail.name + detail.signature;
                return r;
            }
            int[] span = findMethodBlock(lines, detail.name, detail.signature);
            if (span == null) {
                r.error = "class text contains no .method block for "
                        + detail.name + detail.signature;
                return r;
            }
            blockStart = span[0];
            block = lines.subList(span[0], span[1] + 1);
        }
        // 只查目标方法块（非整类文本时 block 即全文，口径不变）；
        // 上面任一抽块失败已按原错误返回，不会被标记错误盖掉
        if (hasUnsupportedMarker(block)) {
            r.error = "target method block contains " + UNSUPPORTED_MARKER
                    + " (exported instruction(s) the patcher cannot reassemble); "
                    + "remove/replace them consciously before patching";
            return r;
        }
        boolean hasHeader = false;
        for (String raw : block) {
            if (stripComment(raw).trim().startsWith(".method")) hasHeader = true;
        }
        List<Issue> issues = new ArrayList<Issue>();
        ParsedMethod pm = parseMethod(block, blockStart, issues, hasHeader);
        for (Issue issue : issues) {
            if (!issue.error) r.warnings.add(issue.toString());
        }
        if (pm == null || hasError(issues)) {
            r.error = "smali parse failed: " + firstErrors(issues);
            return r;
        }
        if (pm.name != null
                && (!pm.name.equals(detail.name) || !detail.signature.equals(pm.signature))) {
            r.error = ".method header " + pm.name + pm.signature
                    + " does not match target " + detail.name + detail.signature;
            return r;
        }
        if (pm.flagsText.length() > 0
                && !normalizeFlags(pm.flagsText).equals(normalizeFlags(detail.accessFlagsText))) {
            r.warnings.add("access flags in text (" + pm.flagsText
                    + ") differ from dex (" + detail.accessFlagsText
                    + "); flags are not modified by patching");
        }
        int insWords = detail.insSize;
        int sigIns = insWordsOf(detail.signature,
                (detail.accessFlags & 0x8) != 0);
        if (sigIns != insWords) {
            r.warnings.add("code_item insSize=" + insWords
                    + " differs from signature-derived " + sigIns
                    + "; using code_item value for p-register mapping");
        }
        if (pm.registers < 0 && pm.locals >= 0) {
            // body 只有 .locals：按目标方法 ins 推导帧，不能静默忽略
            long derived = (long) pm.locals + insWords;
            if (derived > 0xffff) {
                r.error = ".locals " + pm.locals + " + insSize " + insWords
                        + " exceeds 65535 registers";
                return r;
            }
            pm.registers = (int) derived;
        }
        if (pm.registers < 0) {
            pm.registers = detail.registersSize;
            r.warnings.add("no .registers/.locals declared; keeping existing registers="
                    + detail.registersSize);
        }
        if (pm.registers < insWords) {
            r.error = ".registers " + pm.registers + " < insSize " + insWords;
            return r;
        }
        Assembled assembled;
        List<Issue> asmIssues = new ArrayList<Issue>();
        try {
            assembled = assemble(pm, insWords, new DexRefs(dex), asmIssues, false, false,
                    detail.signature, true);
        } catch (AsmError e) {
            r.error = "assemble failed at line " + e.line + ": " + e.getMessage();
            return r;
        }
        for (Issue issue : asmIssues) {
            if (!issue.error) r.warnings.add(issue.toString());
        }
        if (pm.registers != detail.registersSize) {
            r.warnings.add("registers changed " + detail.registersSize + "->"
                    + pm.registers + "; parameter registers move to the end of the "
                    + "new frame, so v-numbered parameter references from the exported "
                    + "text may now point elsewhere (prefer p registers)");
        }
        r.newInsnsSize = assembled.units.length;
        r.newRegisters = pm.registers;
        r.outsSize = assembled.outsRequired;
        if (assembled.units.length == 0) {
            r.error = "new code is empty";
            return r;
        }
        if (detail.triesSize > 0 && pm.catches.isEmpty()) {
            r.warnings.add("original method had " + detail.triesSize
                    + " try block(s) but text declares no .catch/.catchall; "
                    + "try/catch will be removed");
        }
        if (assembled.units.length > detail.insnsSize
                || assembled.triesSize > 0 || detail.triesSize > 0) {
            return relocateLonger(dex, detail, pm, assembled, insWords, r);
        }
        byte[] out = dex.clone();
        int codeOff = detail.codeOff;
        // registers_size / outs_size（ins_size 不变）
        put16(out, codeOff, pm.registers);
        put16(out, codeOff + 4, assembled.outsRequired);
        boolean codeChanged = pm.registers != detail.registersSize
                || assembled.outsRequired != detail.outsSize
                || assembled.units.length != detail.insnsSize;
        if (!codeChanged) {
            for (int i = 0; i < detail.insnsSize; i++) {
                if (DexTools.u16(dex, codeOff + 16 + i * 2)
                        != assembled.units[i]) {
                    codeChanged = true;
                    break;
                }
            }
        }
        if (codeChanged && detail.debugInfoOff != 0) {
            // 同长改指令同样使旧行号/局部变量表失效，不能只在长度变化时清
            put32(out, codeOff + 8, 0);
            r.warnings.add("code changed; debug_info_off cleared "
                    + "(old line/local table no longer matches)");
        }
        int insnsOff = codeOff + 16;
        for (int i = 0; i < detail.insnsSize; i++) {
            int unit = i < assembled.units.length ? assembled.units[i] : 0; // nop 填充
            put16(out, insnsOff + i * 2, unit);
        }
        DexTools.fixChecksums(out);
        String postErr = DexTools.validateError(out);
        if (postErr != null) {
            r.error = "patched dex failed DexTools.validate, discarding: " + postErr;
            return r;
        }
        r.ok = true;
        r.newDex = out;
        r.note = "in-place patch; SHA-1/Adler32 updated; DexTools.validate passed "
                + "(structure/reference indexes, not bytecode semantics or ART verification)";
        return r;
    }


    /**
     * code_item 重定位/重建：新 code_item（4 字节对齐，含 tries/handlers）与更新 code_off 的
     * class_data 副本追加到 data 区尾部。边界：try/catch 嵌套/相邻子集；
     * debug_info 清零；引用仍须在 id 池；data 区须正好结束于文件尾；
     * map_list 存在时 code_item(0x2001)/class_data_item(0x2000) 计数各 +1
     * （旧项成孤儿仍在文件内，计数含孤儿与实际条目数一致），offset 不变
     * （首项位置未动）。任一步定位失败返回 ok=false、newDex=null。
     */
    private static PatchResult relocateLonger(byte[] dex, DexIndex.MethodDetail detail,
                                              ParsedMethod pm, Assembled assembled,
                                              int insWords, PatchResult r) {
        // v4.4.1 第2阶段：带 map_list 的真实 dex 走 data 区重建
        // （DexRebuild 整文件重排+全偏移修正，条目数不变），不再尾部追加
        // （ART 按 map 计数平铺校验，追加会被拒载，v4.3.1 门控原因）。
        // 重建不支持的结构（link_data/hiddenapi/未知 section/不平铺）
        // 明确拒绝，不产出 ART 拒载的 dex。无 map_list 仍走下方旧重定位。
        if (DexTools.u32(dex, 52) != 0) {
            try {
                byte[] out = DexRebuild.rebuildWithCodeItem(dex, detail.codeOff,
                        codeItemBytes(pm, assembled, insWords));
                String postErr = DexTools.validateError(out);
                if (postErr != null) {
                    r.error = "rebuilt dex failed DexTools.validate, discarding: "
                            + postErr;
                    r.newDex = null;
                    return r;
                }
                if (detail.debugInfoOff != 0) {
                    r.warnings.add("code lengthened via data rebuild; "
                            + "debug_info_off cleared "
                            + "(old line/local table no longer matches)");
                }
                r.ok = true;
                r.relocated = true;
                r.newCodeOff = detail.codeOff;
                r.newDex = out;
                r.note = "data-section rebuild: code_item expanded in place (insns "
                        + detail.insnsSize + "->" + assembled.units.length
                        + "), all offsets/map_list fixed, item counts unchanged; "
                        + "SHA-1/Adler32 updated; DexTools.validate passed "
                        + "(structure/reference indexes, not bytecode semantics or "
                        + "ART verification)";
                return r;
            } catch (RuntimeException e) {
                r.error = "cannot rebuild code_item via data rebuild: "
                        + e.getMessage();
                r.newDex = null;
                return r;
            }
        }
        try {
            long dataSize = DexTools.u32(dex, 104);
            long dataOff = DexTools.u32(dex, 108);
            if (dataOff + dataSize != dex.length) {
                r.error = "cannot relocate longer code: dex data section ["
                        + dataOff + "," + (dataOff + dataSize)
                        + ") does not end at file end " + dex.length;
                return r;
            }
            long classCount = DexTools.u32(dex, 96);
            long classDefsOff = DexTools.u32(dex, 100);
            long methodIdsOff = DexTools.u32(dex, 92);
            int targetClassIdx = DexTools.u16(dex,
                    (int) methodIdsOff + detail.methodIndex * 8);
            int classDefOff = -1;
            int classDataOff = 0;
            for (long ci = 0; ci < classCount; ci++) {
                int defOff = (int) (classDefsOff + ci * 32);
                if (DexTools.u32(dex, defOff) == targetClassIdx) {
                    classDefOff = defOff;
                    classDataOff = (int) DexTools.u32(dex, defOff + 24);
                    break;
                }
            }
            if (classDefOff < 0 || classDataOff == 0) {
                r.error = "cannot relocate longer code: class_data not found for "
                        + detail.owner;
                return r;
            }
            // 解析 class_data，定位目标 encoded_method 的 code_off uleb 区间
            int[] cur = {classDataOff};
            int staticFields = DexTools.readUleb128(dex, cur);
            int instanceFields = DexTools.readUleb128(dex, cur);
            int directMethods = DexTools.readUleb128(dex, cur);
            int virtualMethods = DexTools.readUleb128(dex, cur);
            for (int i = 0; i < staticFields + instanceFields; i++) {
                DexTools.readUleb128(dex, cur);
                DexTools.readUleb128(dex, cur);
            }
            int codeOffUlebStart = -1, codeOffUlebEnd = -1;
            int methodIdx = 0;
            for (int i = 0; i < directMethods + virtualMethods; i++) {
                if (i == directMethods) methodIdx = 0;
                methodIdx += DexTools.readUleb128(dex, cur);
                DexTools.readUleb128(dex, cur); // access flags
                int start = cur[0];
                int codeOff = DexTools.readUleb128(dex, cur);
                if (methodIdx == detail.methodIndex) {
                    if (codeOff != detail.codeOff) {
                        r.error = "cannot relocate longer code: class_data code_off "
                                + codeOff + " != method detail " + detail.codeOff;
                        return r;
                    }
                    codeOffUlebStart = start;
                    codeOffUlebEnd = cur[0];
                }
            }
            int classDataEnd = cur[0];
            if (codeOffUlebStart < 0) {
                r.error = "cannot relocate longer code: target method not in class_data";
                return r;
            }
            int newCodeOff = (dex.length + 3) & ~3;
            byte[] newItem = codeItemBytes(pm, assembled, insWords);
            int codeBytes = newItem.length;
            int newClassDataOff = (newCodeOff + codeBytes + 3) & ~3;
            byte[] newCodeOffUleb = writeUleb(newCodeOff);
            int newClassDataLen = (classDataEnd - classDataOff)
                    - (codeOffUlebEnd - codeOffUlebStart) + newCodeOffUleb.length;
            int newLen = newClassDataOff + newClassDataLen;
            byte[] out = new byte[newLen];
            System.arraycopy(dex, 0, out, 0, dex.length);
            // 新 code_item：含 tries/handlers，debug_info 清零
            System.arraycopy(newItem, 0, out, newCodeOff, newItem.length);
            // class_data 副本：只替换目标 code_off uleb，其余字节原样
            int dst = newClassDataOff;
            int headLen = codeOffUlebStart - classDataOff;
            System.arraycopy(dex, classDataOff, out, dst, headLen);
            dst += headLen;
            System.arraycopy(newCodeOffUleb, 0, out, dst, newCodeOffUleb.length);
            dst += newCodeOffUleb.length;
            System.arraycopy(dex, codeOffUlebEnd, out, dst,
                    classDataEnd - codeOffUlebEnd);
            put32(out, classDefOff + 24, newClassDataOff);
            put32(out, 32, newLen); // file_size
            put32(out, 104, (int) (dataSize + (newLen - dex.length))); // data_size
            // map_list 计数同步（旧 code/class_data 成孤儿仍在文件内）
            long mapOff = DexTools.u32(dex, 52);
            boolean mapUpdated = false;
            if (mapOff != 0 && mapOff + 4 <= dex.length) {
                long mapSize = DexTools.u32(dex, (int) mapOff);
                for (long i = 0; i < mapSize && i < 0x10000; i++) {
                    int at = (int) (mapOff + 4 + i * 12);
                    int type = DexTools.u16(dex, at);
                    if (type == 0x2000 || type == 0x2001) {
                        put32(out, at + 4, (int) DexTools.u32(dex, at + 4) + 1);
                        mapUpdated = true;
                    }
                }
            }
            if (!mapUpdated) {
                r.warnings.add("map_list absent or has no code/class_data entries; "
                        + "counts not updated");
            }
            if (detail.debugInfoOff != 0) {
                r.warnings.add("code relocated/lengthened; debug_info_off cleared "
                        + "(old line/local table no longer matches)");
            }
            DexTools.fixChecksums(out);
            String postErr = DexTools.validateError(out);
            if (postErr != null) {
                r.error = "relocated dex failed DexTools.validate, discarding: "
                        + postErr;
                r.newDex = null;
                return r;
            }
            r.ok = true;
            r.relocated = true;
            r.newCodeOff = newCodeOff;
            r.newDex = out;
            r.note = "code_item relocated to offset " + newCodeOff
                    + " (insns " + detail.insnsSize + "->" + assembled.units.length
                    + "); old code_item/class_data left as orphans; "
                    + "header file_size/data_size and map_list counts updated; "
                    + "SHA-1/Adler32 updated; DexTools.validate passed "
                    + "(structure/reference indexes, not bytecode semantics or "
                    + "ART verification)";
            return r;
        } catch (RuntimeException e) {
            r.error = "cannot relocate longer code: " + e.getMessage();
            r.newDex = null;
            return r;
        }
    }

    private static byte[] codeItemBytes(ParsedMethod pm, Assembled assembled,
                                        int insWords) {
        byte[] item = new byte[16 + assembled.units.length * 2
                + assembled.tail.length];
        put16(item, 0, pm.registers);
        put16(item, 2, insWords);
        put16(item, 4, assembled.outsRequired);
        put16(item, 6, assembled.triesSize);
        put32(item, 8, 0);
        put32(item, 12, assembled.units.length);
        for (int i = 0; i < assembled.units.length; i++) {
            put16(item, 16 + i * 2, assembled.units[i]);
        }
        System.arraycopy(assembled.tail, 0, item,
                16 + assembled.units.length * 2, assembled.tail.length);
        return item;
    }

    private static byte[] writeUleb(int v) {
        byte[] tmp = new byte[5];
        int n = 0;
        int x = v;
        do {
            int b = x & 0x7f;
            x >>>= 7;
            tmp[n++] = (byte) (x != 0 ? b | 0x80 : b);
        } while (x != 0);
        byte[] out = new byte[n];
        System.arraycopy(tmp, 0, out, 0, n);
        return out;
    }

    /** target 形如 "Lcom/example/Main;->run()V"。 */
    public static PatchResult patchMethod(byte[] dex, String target, String smaliMethodText) {
        PatchResult r = new PatchResult();
        r.target = target == null ? "" : target;
        if (target == null) {
            r.error = "null target";
            return r;
        }
        int arrow = target.indexOf("->");
        int paren = arrow < 0 ? -1 : target.indexOf('(', arrow);
        if (arrow <= 0 || paren <= arrow + 2) {
            r.error = "target expects Lowner;->name(signature)return, got: " + target;
            return r;
        }
        return patchMethod(dex, target.substring(0, arrow),
                target.substring(arrow + 2, paren), target.substring(paren),
                smaliMethodText);
    }

    /**
     * 文件版补丁：先内存补丁并校验，成功后才写前快照 + 原子写回；
     * 补丁失败文件字节不变、无快照。快照名为 {@code <文件名>.bak-<yyyyMMddHHmmss>}
     * （同秒冲突自动加序号），路径在结果 snapshotPath。
     * 仅 IO 异常抛 IOException；补丁逻辑失败返回 ok=false。
     */
    public static PatchResult patchMethodFile(File dexFile, String className,
                                              String methodName, String signature,
                                              String smaliMethodText) throws IOException {
        byte[] dex = Axml.readAll(dexFile);
        PatchResult r = patchMethod(dex, className, methodName, signature, smaliMethodText);
        if (!r.ok) return r;
        r.snapshotPath = writeBackWithSnapshot(dexFile, r.newDex);
        return r;
    }

    /**
     * 写前快照 + 原子写：快照失败则不写；临时文件同目录写满并 fsync 后
     * ATOMIC_MOVE 替换（不支持时退化为普通替换）。返回快照绝对路径。
     * Arsc 的文件版编辑复用同一实现（包级可见）。
     */
    static String writeBackWithSnapshot(File target, byte[] newBytes) throws IOException {
        File dir = target.getAbsoluteFile().getParentFile();
        String stamp = new SimpleDateFormat("yyyyMMddHHmmss", Locale.ROOT).format(new Date());
        File snapshot = new File(dir, target.getName() + ".bak-" + stamp);
        int seq = 1;
        while (snapshot.exists()) {
            snapshot = new File(dir, target.getName() + ".bak-" + stamp + "-" + (seq++));
        }
        Files.copy(target.toPath(), snapshot.toPath());
        File tmp = File.createTempFile(".tmp-" + target.getName() + "-", ".part", dir);
        try {
            FileOutputStream fos = new FileOutputStream(tmp);
            try {
                fos.write(newBytes);
                fos.flush();
                fos.getFD().sync();
            } finally {
                fos.close();
            }
            try {
                Files.move(tmp.toPath(), target.toPath(),
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp.toPath(), target.toPath(),
                        StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            if (tmp.exists()) {
                // 成功 move 后 tmp 已不存在；失败时清掉残片（快照保留供恢复）
                tmp.delete();
            }
        }
        pruneBak(dir, target.getName(), 3);
        return snapshot.getAbsolutePath();
    }
    /** .bak 保留上限：同目标只留最近 keep 份写前备份，旧的删。
     *  删除失败不影响已写回结果（下次再清），不抛错冒充写失败。 */
    static void pruneBak(File dir, String targetName, int keep) {
        try {
            File[] kids = dir.listFiles();
            if (kids == null) return;
            java.util.List<File> baks = new java.util.ArrayList<File>();
            String prefix = targetName + ".bak-";
            for (File f : kids)
                if (f.isFile() && f.getName().startsWith(prefix)
                        && Snapshot.isBakName(f.getName())) baks.add(f);
            java.util.Collections.sort(baks,
                    new java.util.Comparator<File>() {
                        public int compare(File a, File b) {
                            return a.getName().compareTo(b.getName());
                        }
                    });
            for (int i = 0; i < baks.size() - Math.max(0, keep); i++)
                baks.get(i).delete();
        } catch (Throwable ignored) {}
    }

    /**
     * 导出未覆盖标记只认注释行：const-string 的字符串内容恰好含
     * SMALI-EXPORT-UNSUPPORTED 字样不是标记，不能因此拒绝补丁。
     */
    private static boolean hasUnsupportedMarker(List<String> lines) {
        for (String raw : lines) {
            String t = raw.trim();
            if (t.startsWith("#") && t.contains(UNSUPPORTED_MARKER)) {
                return true;
            }
        }
        return false;
    }

    private static int countMethodBlocks(List<String> lines, String name,
                                         String signature) {
        int count = 0;
        for (String raw : lines) {
            String t = stripComment(raw).trim();
            if (!t.startsWith(".method")) continue;
            String[] parts = t.substring(".method".length()).trim().split("\\s+");
            if (parts[parts.length - 1].equals(name + signature)) count++;
        }
        return count;
    }

    /**
     * 共享/重复 code_item 检查：直接扫全部 class_defs（含重复类定义，
     * DexIndex 对重复定义只保留首次，靠它会漏）。同一 code_off 被多个
     * 方法定义共享、同一方法被重复定义、目标类被重复定义时，原地补丁
     * 会连带改掉别的方法或漏改另一份定义，一律拒绝不假 ok。
     */
    private static String sharedCodeError(byte[] dex,
                                          DexIndex.MethodDetail detail) {
        try {
            long classCount = DexTools.u32(dex, 96);
            long classDefsOff = DexTools.u32(dex, 100);
            long methodIdsOff = DexTools.u32(dex, 92);
            int targetClassIdx = DexTools.u16(dex,
                    (int) methodIdsOff + detail.methodIndex * 8);
            int classDefsOfTarget = 0;
            int definitionsOfTarget = 0;
            int sharingCode = 0;
            for (long ci = 0; ci < classCount; ci++) {
                int defOff = (int) (classDefsOff + ci * 32);
                long classIdx = DexTools.u32(dex, defOff);
                if (classIdx == targetClassIdx) classDefsOfTarget++;
                long classDataOff = DexTools.u32(dex, defOff + 24);
                if (classDataOff == 0) continue;
                int[] cur = {(int) classDataOff};
                int staticFields = DexTools.readUleb128(dex, cur);
                int instanceFields = DexTools.readUleb128(dex, cur);
                int directMethods = DexTools.readUleb128(dex, cur);
                int virtualMethods = DexTools.readUleb128(dex, cur);
                for (int i = 0; i < staticFields + instanceFields; i++) {
                    DexTools.readUleb128(dex, cur);
                    DexTools.readUleb128(dex, cur);
                }
                int methodIdx = 0;
                for (int i = 0; i < directMethods + virtualMethods; i++) {
                    if (i == directMethods) methodIdx = 0;
                    methodIdx += DexTools.readUleb128(dex, cur);
                    DexTools.readUleb128(dex, cur); // access flags
                    int codeOff = DexTools.readUleb128(dex, cur);
                    if (methodIdx == detail.methodIndex) definitionsOfTarget++;
                    if (codeOff != 0 && codeOff == detail.codeOff) sharingCode++;
                }
            }
            if (classDefsOfTarget > 1) {
                return "class " + detail.owner + " is defined "
                        + classDefsOfTarget + " times in this dex; "
                        + "patching refused (duplicate definition would "
                        + "not be updated)";
            }
            if (definitionsOfTarget > 1) {
                return "method " + detail.full + " is defined "
                        + definitionsOfTarget + " times in this dex; "
                        + "patching refused (duplicate definition would "
                        + "not be updated)";
            }
            if (sharingCode > 1) {
                return "code_item at offset " + detail.codeOff
                        + " is shared by " + sharingCode
                        + " method definitions; patching " + detail.full
                        + " would silently change the others, refused";
            }
            return null;
        } catch (RuntimeException e) {
            return "cannot verify code_item sharing, refusing to patch: "
                    + e.getMessage();
        }
    }

    private static int[] findMethodBlock(List<String> lines, String name, String signature) {
        for (int i = 0; i < lines.size(); i++) {
            String t = stripComment(lines.get(i)).trim();
            if (!t.startsWith(".method")) continue;
            String[] parts = t.substring(".method".length()).trim().split("\\s+");
            String nameSig = parts[parts.length - 1];
            if (nameSig.equals(name + signature)) {
                int end = findEndMethod(lines, i);
                if (end >= 0) return new int[]{i, end};
            }
        }
        return null;
    }

    private static String normalizeFlags(String flags) {
        return flags.replace("constructor", "").trim().replaceAll(" +", " ");
    }

    private static String firstErrors(List<Issue> issues) {
        StringBuilder sb = new StringBuilder();
        int n = 0;
        for (Issue issue : issues) {
            if (!issue.error) continue;
            if (sb.length() > 0) sb.append("; ");
            sb.append(issue);
            if (++n >= 3) break;
        }
        return sb.toString();
    }

    private static void put16(byte[] d, int off, int v) {
        d[off] = (byte) v;
        d[off + 1] = (byte) (v >>> 8);
    }

    private static void put32(byte[] d, int off, int v) {
        put16(d, off, v);
        put16(d, off + 2, v >>> 16);
    }
}

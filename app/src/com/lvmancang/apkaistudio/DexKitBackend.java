package com.lvmancang.apkaistudio;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindClass;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.enums.StringMatchType;
import org.luckypray.dexkit.query.matchers.ClassMatcher;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.result.ClassData;
import org.luckypray.dexkit.result.ClassDataList;
import org.luckypray.dexkit.result.MethodData;
import org.luckypray.dexkit.result.MethodDataList;

/**
 * DexKit 混淆定位后端（阶段3）：org.luckypray:dexkit 2.3.1
 * （Maven Central 官方源 AAR；非 Core 部分 Apache-2.0、Core/
 * C++ 核心 LGPL-3.0，libdexkit.so 以独立共享库文件随包分发，
 * 许可证与分发说明见 libs/LICENSE-dexkit.txt 与随包
 * assets/licenses/。运行时依赖 flatbuffers-java 23.5.26 +
 * kotlin-stdlib 1.5.0（POM 声明版本）；POM 另声明
 * dev.rikka.ndk.thirdparty:cxx 1.2.0 为 prefab 静态库，arm64
 * libdexkit.so 的 NEEDED 只有系统库（libz/liblog/libm/libdl/
 * libc），libc++ 已静态链接，运行时不打包 cxx。只打包
 * arm64-v8a 的 .so（用户机 arm64；其它 ABI 调用明示不支持）。
 *
 * 查询语义落地范围：
 * - find_class：nameContains/superClass/interfaceName/usingString/
 *   searchPackages 组合（至少给一个条件，防无条件全表扫描）。
 * - find_method：nameContains/declaredClass/returnType/paramTypes/
 *   usingString/searchPackages 组合（至少一个条件）。
 * - find_usage：usingString 必填，返回使用该字符串的方法与类
 *   两节（DexKit usingStrings 语义：方法体引用该字符串常量）。
 * - find_caller：targetClass+targetMethod（+可选 targetSignature
 *   描述符）定位目标方法后 getCallers() 列调用方；多重载逐个列。
 * 未落地（如实）：find_field、batch 批量字符串、注解/usingNumber/
 * opcode 序列等高级 matcher 本阶段未暴露；需要时用 dex_xref
 * 兜底或后续阶段扩。结果只读，不写回工作区。
 *
 * 隔离口径（如实）：native .so 与主进程同进程加载，未做独立
 * 进程隔离；靠 MainActivity 重型锁串行 + 输入封顶 + native
 * 线程数钉 1。native 崩溃会拖垮主进程，不假称隔离。桌面 JVM
 * 无 arm64 .so 可加载：参数校验/matcher 构建探针桌面可跑，
 * 真查询真机未验（安卓 17/arm64 加载与结果均待真机）。
 */
final class DexKitBackend {
    private DexKitBackend() {}

    /** 输入 dex 总量硬上限：dex 字节整份读入 Java 堆再交 native
     *  复制一份，32MB 输入峰值约三倍量级，超限拒绝。 */
    static final long MAX_TOTAL_BYTES = 32L * 1024 * 1024;
    static final int DEFAULT_LIMIT = 50;
    static final int MAX_LIMIT = 200;

    private static volatile boolean nativeLoaded = false;

    static int clampLimit(String raw) {
        if (raw == null || raw.trim().isEmpty()) return DEFAULT_LIMIT;
        try {
            int v = Integer.parseInt(raw.trim());
            return Math.max(1, Math.min(MAX_LIMIT, v));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** v7.4.0 分批规划：每批总量 ≤MAX，单 dex 超限单独成批并由
     *  调用方明示拒绝该批。返回批列表（纯逻辑桌面可测）。 */
    static java.util.List<java.util.List<File>> planBatches(
            java.util.List<File> dexFiles) {
        java.util.List<java.util.List<File>> batches =
                new java.util.ArrayList<java.util.List<File>>();
        java.util.List<File> cur = new java.util.ArrayList<File>();
        long curBytes = 0;
        for (File f : dexFiles) {
            long len = f.length();
            if (!cur.isEmpty() && curBytes + len > MAX_TOTAL_BYTES) {
                batches.add(cur);
                cur = new java.util.ArrayList<File>();
                curBytes = 0;
            }
            cur.add(f);
            curBytes += len;
        }
        if (!cur.isEmpty()) batches.add(cur);
        return batches;
    }
    static long totalBytes(java.util.List<File> fs) {
        long t = 0; for (File f : fs) t += f.length(); return t;
    }

    private static String p(Map<String, String> params, String key) {
        if (params == null) return "";
        String v = params.get(key);
        return v == null ? "" : v.trim();
    }

    private static boolean has(Map<String, String> params, String key) {
        return !p(params, key).isEmpty();
    }

    /** 参数校验（纯逻辑，桌面探针可跑，不碰 native）。
     *  返回 null=通过，否则为可直接回模型的错误文案。 */
    /** v7.5.0 已知参数全集（与 JS schema 逐项对齐；mode 亦在
     *  params 内）。未知参数明示拒绝，不静默忽略拼错的条件。 */
    static final java.util.Set<String> KNOWN_PARAMS =
            new java.util.HashSet<String>(java.util.Arrays.asList(
                    "mode", "nameContains", "superClass", "interfaceName",
                    "usingString", "declaredClass", "returnType",
                    "paramTypes", "targetClass", "targetMethod",
                    "targetSignature", "searchPackages", "dexName",
                    "limit"));

    static String validate(String mode, Map<String, String> params) {
        if (mode == null) mode = "";
        if (params != null)
            for (String k : params.keySet())
                if (!KNOWN_PARAMS.contains(k))
                    return "dexkit_query 未知参数 " + k
                            + "，已拒绝未执行（可用: mode/nameContains/"
                            + "superClass/interfaceName/usingString/"
                            + "declaredClass/returnType/paramTypes/"
                            + "targetClass/targetMethod/targetSignature/"
                            + "searchPackages/dexName/limit）";
        if (clampLimit(p(params, "limit")) < 0)
            return "dexkit_query 参数 limit 须为整数（1.." + MAX_LIMIT + "）";
        if ("find_class".equals(mode)) {
            if (!has(params, "nameContains") && !has(params, "superClass")
                    && !has(params, "interfaceName")
                    && !has(params, "usingString"))
                return "dexkit_query find_class 至少给一个条件："
                        + "nameContains/superClass/interfaceName/usingString"
                        + "（无条件全表扫描已拒绝）";
            return null;
        }
        if ("find_method".equals(mode)) {
            if (!has(params, "nameContains") && !has(params, "declaredClass")
                    && !has(params, "returnType")
                    && !has(params, "paramTypes")
                    && !has(params, "usingString"))
                return "dexkit_query find_method 至少给一个条件："
                        + "nameContains/declaredClass/returnType/paramTypes/"
                        + "usingString（无条件全表扫描已拒绝）";
            return null;
        }
        if ("find_usage".equals(mode)) {
            if (!has(params, "usingString"))
                return "dexkit_query find_usage 须给 usingString"
                        + "（查哪些类/方法引用了该字符串常量）";
            return null;
        }
        if ("find_caller".equals(mode)) {
            if (!has(params, "targetClass") || !has(params, "targetMethod"))
                return "dexkit_query find_caller 须给 targetClass（全名）"
                        + "与 targetMethod（方法名），可选 targetSignature"
                        + " 描述符如 (I)Ljava/lang/String; 消重载";
            return null;
        }
        return "dexkit_query mode 须为 find_class/find_method/find_usage/"
                + "find_caller，收到: " + mode;
    }

    static ClassMatcher buildClassMatcher(Map<String, String> params) {
        ClassMatcher m = new ClassMatcher();
        if (has(params, "nameContains"))
            m.className(p(params, "nameContains"),
                    StringMatchType.Contains, true);
        if (has(params, "superClass"))
            m.superClass(p(params, "superClass"),
                    StringMatchType.Contains, false);
        if (has(params, "interfaceName"))
            m.addInterface(p(params, "interfaceName"),
                    StringMatchType.Contains, false);
        if (has(params, "usingString"))
            m.addUsingString(p(params, "usingString"),
                    StringMatchType.Contains, false);
        return m;
    }

    static MethodMatcher buildMethodMatcher(Map<String, String> params) {
        MethodMatcher m = new MethodMatcher();
        if (has(params, "nameContains"))
            m.name(p(params, "nameContains"),
                    StringMatchType.Contains, true);
        if (has(params, "declaredClass"))
            m.declaredClass(p(params, "declaredClass"),
                    StringMatchType.Contains, false);
        if (has(params, "returnType"))
            m.returnType(p(params, "returnType"),
                    StringMatchType.Contains, false);
        if (has(params, "paramTypes")) {
            List<String> types = new ArrayList<String>();
            for (String t : p(params, "paramTypes").split(","))
                if (!t.trim().isEmpty()) types.add(t.trim());
            if (!types.isEmpty()) m.paramTypes(types);
        }
        if (has(params, "usingString"))
            m.addUsingString(p(params, "usingString"),
                    StringMatchType.Contains, false);
        return m;
    }

    private static List<String> searchPackages(Map<String, String> params) {
        List<String> out = new ArrayList<String>();
        if (has(params, "searchPackages")) {
            for (String s : p(params, "searchPackages").split(","))
                if (!s.trim().isEmpty()) out.add(s.trim());
        }
        return out;
    }

    private static void ensureNativeLoaded() {
        if (nativeLoaded) return;
        synchronized (DexKitBackend.class) {
            if (nativeLoaded) return;
            try {
                System.loadLibrary("dexkit");
                nativeLoaded = true;
            } catch (UnsatisfiedLinkError e) {
                throw new IllegalStateException(
                        "DexKit native 库 libdexkit.so 加载失败（只打包 "
                        + "arm64-v8a；桌面 JVM/非 arm64 设备不支持，"
                        + "真机安卓 17 加载尚未验证）: " + e.getMessage());
            }
        }
    }

    /**
     * 执行查询。dexFiles 为工作区全部 dex（DexKit 跨 dex 联合
     * 查询是其定位语义，不收窄单 dex）。失败抛
     * IllegalArgumentException/IllegalStateException，文案可直接
     * 回模型；OOM 原样上抛。
     */
    static String query(List<File> dexFiles, String mode,
                        Map<String, String> params,
                        long usedBytes, long maxBytes) throws Exception {
        String err = validate(mode, params);
        if (err != null) throw new IllegalArgumentException(err);
        if (dexFiles == null || dexFiles.isEmpty())
            throw new IllegalArgumentException("工作区无 classes*.dex，未查询");
        for (File f : dexFiles)
            if (f == null || !f.isFile())
                throw new IllegalArgumentException("dex 文件不存在: " + f);
        String dexName = p(params, "dexName");
        List<File> selected = dexFiles;
        if (!dexName.isEmpty()) {
            selected = new ArrayList<File>();
            StringBuilder cand = new StringBuilder();
            for (File f : dexFiles) {
                if (cand.length() > 0) cand.append(", ");
                cand.append(f.getName());
                if (f.getName().equals(dexName)) selected.add(f);
            }
            if (selected.isEmpty())
                throw new IllegalArgumentException(
                        "指定 dexName=" + dexName + " 不在工作区，未查询；"
                        + "候选: " + cand);
        }
        long total = totalBytes(selected);
        if (total <= MAX_TOTAL_BYTES)
            return queryBatch(selected, mode, params, usedBytes, maxBytes);
        // v7.4.0 总量超限自动按 dex 分批合并，不再整拒
        List<List<File>> batches = planBatches(selected);
        StringBuilder sb = new StringBuilder();
        sb.append("[DexKit 分批查询] 输入 ").append(selected.size())
          .append(" dex/").append(total).append(" 字节超单批上限 ")
          .append(MAX_TOTAL_BYTES).append("，已分 ").append(batches.size())
          .append(" 批逐批查询合并（每批 limit 独立，跨 dex 联合语义"
                  + "降为分批并集；find_caller 跨批调用方可能漏，"
                  + "可用 dexName 指定单 dex 复核）\n");
        int bi = 0;
        for (List<File> batch : batches) {
            bi++;
            long bt = totalBytes(batch);
            sb.append("-- 批次 ").append(bi).append("/").append(batches.size())
              .append("：");
            for (File f : batch) sb.append(f.getName()).append(' ');
            sb.append("/").append(bt).append(" 字节 --\n");
            if (bt > MAX_TOTAL_BYTES) {
                sb.append("ERROR: 本批单 dex 超上限 ").append(MAX_TOTAL_BYTES)
                  .append("，已跳过未加载（用 dex_xref/dex_search 兜底）\n");
                continue;
            }
            try {
                sb.append(queryBatch(batch, mode, params,
                        usedBytes, maxBytes)).append("\n");
            } catch (IllegalArgumentException | IllegalStateException e) {
                sb.append("ERROR: 本批查询失败：").append(e.getMessage())
                  .append("\n");
            }
        }
        return sb.toString();
    }
    private static String queryBatch(List<File> dexFiles, String mode,
                        Map<String, String> params,
                        long usedBytes, long maxBytes) throws Exception {
        long total = totalBytes(dexFiles);
        if (total > MAX_TOTAL_BYTES)
            throw new IllegalArgumentException(
                    "输入 dex 总量 " + total + " 字节超 DexKit 只读上限 "
                    + MAX_TOTAL_BYTES + "，已拒绝未加载（dex 字节整份"
                    + "进堆+native 复制，防 OOM）；请指定 dexName 分 dex 查"
                    + "或用 dex_xref/dex_search 兜底");
        long estimate = total * 3 + 16L * 1024 * 1024;
        if (maxBytes > 0
                && estimate * 100 > (maxBytes - Math.max(0, usedBytes)) * 90)
            throw new IllegalStateException(
                    MemoryGuard.GUARD_REFUSAL_PREFIX + "DexKit 估算峰值约 "
                    + estimate + " 字节（输入 " + total
                    + "×3+16MB），堆已用 " + usedBytes + "/" + maxBytes
                    + " 余量不足，已拒绝未加载；等任务停下/重开 App "
                    + "释放堆后重试");
        int limit = clampLimit(p(params, "limit"));
        ensureNativeLoaded();
        byte[][] dexBytes = new byte[dexFiles.size()][];
        for (int i = 0; i < dexFiles.size(); i++)
            dexBytes[i] = Files.readAllBytes(dexFiles.get(i).toPath());
        DexKitBridge bridge = DexKitBridge.create(dexBytes);
        try {
            bridge.setThreadNum(1);
            bridge.setMaxConcurrentQueries(1);
            StringBuilder sb = new StringBuilder();
            sb.append("[DexKit 只读定位] mode=").append(mode)
              .append("，输入 ").append(dexFiles.size()).append(" dex/")
              .append(total).append(" 字节，limit=").append(limit)
              .append("（native 同进程查询，未做进程隔离；"
                      + "真机结果未经验证时不要当已确认）\n");
            if ("find_class".equals(mode)) {
                FindClass q = new FindClass();
                List<String> pkgs = searchPackages(params);
                if (!pkgs.isEmpty()) q.searchPackages(pkgs);
                q.matcher(buildClassMatcher(params));
                appendClasses(sb, bridge.findClass(q), limit);
            } else if ("find_method".equals(mode)) {
                FindMethod q = new FindMethod();
                List<String> pkgs = searchPackages(params);
                if (!pkgs.isEmpty()) q.searchPackages(pkgs);
                q.matcher(buildMethodMatcher(params));
                appendMethods(sb, bridge.findMethod(q), limit);
            } else if ("find_usage".equals(mode)) {
                // usingString 两节：方法节与类节各占一半 limit
                int half = Math.max(1, limit / 2);
                FindMethod mq = new FindMethod();
                MethodMatcher mm = new MethodMatcher();
                mm.addUsingString(p(params, "usingString"),
                        StringMatchType.Contains, false);
                mq.matcher(mm);
                sb.append("-- 使用该字符串的方法 --\n");
                appendMethods(sb, bridge.findMethod(mq), half);
                FindClass cq = new FindClass();
                ClassMatcher cm = new ClassMatcher();
                cm.addUsingString(p(params, "usingString"),
                        StringMatchType.Contains, false);
                cq.matcher(cm);
                sb.append("-- 使用该字符串的类 --\n");
                appendClasses(sb, bridge.findClass(cq), half);
            } else { // find_caller
                appendCallers(sb, bridge, params, limit);
            }
            return sb.toString();
        } finally {
            try { bridge.close(); } catch (Throwable ignored) {}
        }
    }

    private static void appendClasses(StringBuilder sb, ClassDataList list,
                                      int limit) {
        int total = list == null ? 0 : list.size();
        sb.append("共 ").append(total).append(" 个类");
        if (total > limit) sb.append("（只显示前 ").append(limit)
                .append("，已截断，收窄条件或调大 limit）");
        sb.append("\n");
        int shown = 0;
        if (list != null) {
            for (ClassData c : list) {
                if (shown++ >= limit) break;
                sb.append(c.getName())
                  .append("  ").append(c.getDescriptor());
                ClassData sup = c.getSuperClass();
                if (sup != null) sb.append("  super=").append(sup.getName());
                sb.append("  methods=").append(c.getMethodCount())
                  .append(" fields=").append(c.getFieldCount())
                  .append("\n");
            }
        }
        if (total == 0) sb.append("（无命中：条件太窄或该特征不在已定义类中）\n");
    }

    private static void appendMethods(StringBuilder sb, MethodDataList list,
                                      int limit) {
        int total = list == null ? 0 : list.size();
        sb.append("共 ").append(total).append(" 个方法");
        if (total > limit) sb.append("（只显示前 ").append(limit)
                .append("，已截断，收窄条件或调大 limit）");
        sb.append("\n");
        int shown = 0;
        if (list != null) {
            for (MethodData m : list) {
                if (shown++ >= limit) break;
                sb.append(m.getDescriptor()).append("\n");
            }
        }
        if (total == 0) sb.append("（无命中：条件太窄或该特征不在已定义方法中）\n");
    }

    private static void appendCallers(StringBuilder sb, DexKitBridge bridge,
                                      Map<String, String> params, int limit) {
        String targetClass = p(params, "targetClass");
        String targetMethod = p(params, "targetMethod");
        String sig = p(params, "targetSignature");
        MethodMatcher mm = new MethodMatcher();
        mm.declaredClass(targetClass, StringMatchType.Equals, false);
        mm.name(targetMethod, StringMatchType.Equals, false);
        FindMethod q = new FindMethod();
        q.matcher(mm);
        MethodDataList targets = bridge.findMethod(q);
        List<MethodData> matched = new ArrayList<MethodData>();
        if (targets != null) {
            for (MethodData m : targets) {
                if (!sig.isEmpty()
                        && !m.getDescriptor().endsWith(sig)) continue;
                matched.add(m);
            }
        }
        if (matched.isEmpty()) {
            sb.append("未找到目标方法 ").append(targetClass)
              .append("->").append(targetMethod)
              .append(sig.isEmpty() ? "" : sig)
              .append("（须已定义类的全名+确切方法名；先用 "
                      + "find_method/dex_search 确认）\n");
            return;
        }
        for (MethodData target : matched) {
            sb.append("-- 目标 ").append(target.getDescriptor())
              .append(" 的调用方 --\n");
            appendMethods(sb, target.getCallers(), limit);
        }
        if (matched.size() > 1)
            sb.append("注：目标有 ").append(matched.size())
              .append(" 个重载已逐个列调用方，给 targetSignature "
                      + "描述符可只查一个。\n");
    }

    /** 探针/文案用：已落地与未落地语义清单（单一来源）。 */
    static final List<String> MODES = Arrays.asList(
            "find_class", "find_method", "find_usage", "find_caller");
}

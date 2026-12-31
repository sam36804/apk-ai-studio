package com.lvmancang.apkaistudio;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

import jadx.api.JadxArgs;
import jadx.api.JadxDecompiler;
import jadx.api.JavaClass;
import jadx.api.JavaMethod;

/**
 * jadx-core 只读反编译后端（阶段3）：io.github.skylot:jadx-core +
 * jadx-dex-input 1.5.6（Apache-2.0，Maven Central 官方源；依赖
 * jadx-input-api/jadx-zip 同版 + slf4j-api 2.0.18 + gson 2.14.0，
 * 均为其 POM 声明的 compile/runtime 依赖。dex-input POM 另声明
 * smali-baksmali 3.0.9 与 guava 33.6.0-jre 为 runtime：桌面实测
 * 不带两者 dex 加载+类/方法反编译均可完成（baksmali 只服务
 * smali dump 路径、本工具不走；guava 沿用工程已有 27.1-android），
 * 故不引入，避免再塞两份大依赖；若真机出现相关 NoClassDefFound
 * 再评估补入，结果文案不冒充已验证。许可证见 libs/LICENSE-jadx.txt
 * 与随包 assets/licenses/。）
 *
 * 只读：只 load 指定 dex 并反编译单个类（或其单个方法名下的全部
 * 重载），不 save、不写回工作区。方法级 getCodeStr 内部仍整类
 * 反编译（桌面实测大类方法与整类同量级堆峰值），封顶口径按整类。
 *
 * 隔离口径（如实）：本阶段未做独立进程隔离。jadx 与主进程同进程
 * 运行，靠 MainActivity 重型锁串行 + 本类输入封顶/堆估算守卫 +
 * 单线程降载；jadx 内部 OOM 仍可能拖垮主进程（守卫是估算不是
 * 保证），不假称隔离。
 *
 * 大包降级：调用方（MainActivity）先用 dex 索引定位目标类所在
 * 单个 dex 只喂该 dex；输入总量超 DEGRADE_TOTAL_BYTES 时结果头
 * 明示降级（只反编译单类、单线程、分页）；超 MAX_TOTAL_BYTES
 * 直接拒绝并给出替代路径（指定 dexName 只喂单 dex / method_detail
 * 看 smali 子集），不硬扛整包 load。
 */
final class JadxBackend {
    private JadxBackend() {}

    /** 输入 dex 总量硬上限：超限拒绝（桌面 1.86MB dex load 堆峰值
     *  约 80MB、整类大类反编译约 236MB，16MB 输入在手机堆下
     *  大概率 OOM，拒绝比闪退强）。 */
    static final long MAX_TOTAL_BYTES = 16L * 1024 * 1024;
    /** 降级阈值：超此总量结果头明示降级口径。 */
    static final long DEGRADE_TOTAL_BYTES = 4L * 1024 * 1024;
    /** 单页默认/上限字符：前端工具结果回模型截 6000 字，默认页
     *  4000 保证整页可见，offset 翻页。 */
    static final int DEFAULT_PAGE_CHARS = 4000;
    static final int MAX_PAGE_CHARS = 20000;

    /** 类名归一化：描述符 Lcom/foo/Bar; / 斜杠名 / 点分名统一成
     *  点分名（内部类 $ 保留，查找时再试 $->. 变体）。简单名原样
     *  返回（jadx 按全名查，简单名查不到时报错明示要用全名）。 */
    static String normalizeClassName(String className) {
        if (className == null) return "";
        String s = className.trim();
        if (s.startsWith("L") && s.endsWith(";") && s.length() > 2)
            s = s.substring(1, s.length() - 1);
        return s.replace('/', '.');
    }

    /** 堆峰值估算：桌面实测 1.86MB dex load 后堆约 72-89MB、
     *  大类整类反编译峰值约 236MB。估算 = 40 倍输入 + 24MB 基线，
     *  偏保守但不保证（类复杂度差异大），只作守卫拒绝依据。 */
    static long estimatePeakBytes(long totalBytes) {
        return totalBytes * 40L + 24L * 1024 * 1024;
    }

    /** 估算峰值是否放得进当前堆余量（留 10% 余量）。max<=0 未知
     *  时只看硬上限，不误拒。 */
    static boolean heapFits(long totalBytes, long usedBytes, long maxBytes) {
        if (maxBytes <= 0) return true;
        long headroom = maxBytes - Math.max(0, usedBytes);
        return estimatePeakBytes(totalBytes) * 100 <= headroom * 90;
    }

    static String degradeNote(long inputBytes, int inputDexCount,
                              long workspaceBytes, int workspaceDexCount) {
        StringBuilder sb = new StringBuilder();
        if (workspaceDexCount > inputDexCount) {
            sb.append("降级：工作区共 ").append(workspaceDexCount)
              .append(" 个 dex（").append(workspaceBytes)
              .append(" 字节），只加载目标类所在单个 dex（")
              .append(inputBytes).append(" 字节）反编译单类，")
              .append("跨 dex 引用可能显示为未解析类型。\n");
        }
        if (inputBytes > DEGRADE_TOTAL_BYTES) {
            sb.append("降级：输入 dex ").append(inputBytes)
              .append(" 字节超 ").append(DEGRADE_TOTAL_BYTES)
              .append(" 阈值，只反编译单类、单线程、分页输出；")
              .append("方法级同样整类反编译后截取，堆峰值按整类计。\n");
        }
        return sb.toString();
    }

    /** 分页切片：offset 超界明示已到末尾；返回头+正文+续页提示。 */
    static String page(String code, int offset, int maxChars) {
        int total = code.length();
        int off = Math.max(0, offset);
        int lim = maxChars <= 0 ? DEFAULT_PAGE_CHARS
                : Math.min(MAX_PAGE_CHARS, Math.max(500, maxChars));
        if (off >= total) {
            return "[jadx 分页] offset=" + off + " 已达末尾（全文共 "
                    + total + " 字），无更多内容。\n";
        }
        int end = Math.min(total, off + lim);
        StringBuilder sb = new StringBuilder();
        sb.append("[jadx 分页] 全文共 ").append(total)
          .append(" 字，本页 ").append(off).append("..").append(end);
        if (end < total)
            sb.append("，续读请用 offset=").append(end);
        else
            sb.append("，已读完");
        sb.append("\n").append(code.substring(off, end));
        if (end < total) sb.append("\n…(未读完，offset=").append(end)
                .append(" 续读，不要假设已看全文)");
        return sb.toString();
    }

    /**
     * 反编译单类/单方法名。dexFiles 为实际喂给 jadx 的 dex（调用方
     * 已尽量收窄到目标所在单 dex）；workspaceBytes/DexCount 为工作区
     * 全量口径，只用于降级明示。used/max 堆数字由调用方传入便于
     * 探针注入假值验证守卫。失败抛 IllegalArgumentException/
     * IllegalStateException（文案可直接回模型），OOM 原样上抛由
     * 调用方清缓存兜底。
     */
    static String decompile(List<File> dexFiles, long workspaceBytes,
                            int workspaceDexCount, String className,
                            String methodName, String signature,
                            int offset, int maxChars,
                            long usedBytes, long maxBytes) {
        String cls = normalizeClassName(className);
        if (cls.isEmpty())
            throw new IllegalArgumentException(
                    "jadx_decompile 缺 className（填全名，如 com.foo.Bar 或 Lcom/foo/Bar;）");
        if (dexFiles == null || dexFiles.isEmpty())
            throw new IllegalArgumentException("工作区无 classes*.dex，未反编译");
        long total = 0;
        List<File> inputs = new ArrayList<File>();
        for (File f : dexFiles) {
            if (f == null || !f.isFile())
                throw new IllegalArgumentException(
                        "dex 文件不存在: " + f + "，未反编译");
            total += f.length();
            inputs.add(f);
        }
        if (total > MAX_TOTAL_BYTES)
            throw new IllegalArgumentException(
                    "输入 dex 总量 " + total + " 字节超 jadx 只读上限 "
                    + MAX_TOTAL_BYTES + "，已拒绝未加载（防 OOM 闪退）；"
                    + "请指定 dexName 只喂目标所在单个 dex，或用 "
                    + "method_detail/smali_export 看 smali 子集");
        if (!heapFits(total, usedBytes, maxBytes))
            throw new IllegalStateException(
                    MemoryGuard.GUARD_REFUSAL_PREFIX + "jadx 估算堆峰值约 "
                    + estimatePeakBytes(total) + " 字节（输入 " + total
                    + " 字节×40+24MB，桌面实测口径），堆已用 " + usedBytes
                    + "/" + maxBytes + " 余量不足，已拒绝未加载；"
                    + "请等任务停下/重开 App 释放堆，或指定 dexName "
                    + "只喂单个 dex 后重试");

        JadxArgs args = new JadxArgs();
        args.setInputFiles(inputs);
        args.setSkipResources(true);
        args.setThreadsCount(1);
        args.setDeobfuscationOn(false);
        args.setShowInconsistentCode(true);
        final java.nio.file.Path work;
        try {
            File tmp = new File(System.getProperty("java.io.tmpdir"));
            sweepDeadWork(tmp);
            work = java.nio.file.Files.createTempDirectory(tmp.toPath(),
                    "jadx-" + new File("/proc/self").getCanonicalFile().getName() + "-");
        } catch (java.io.IOException e) {
            throw new IllegalStateException("无法创建 jadx 临时目录：" + e.getMessage(), e);
        }
        // jadx 默认用 /tmp，Android 没有这个目录；应用进程的 java.io.tmpdir 是缓存目录
        args.setFilesGetter(new jadx.core.plugins.files.IJadxFilesGetter() {
            public java.nio.file.Path getConfigDir() { return work; }
            public java.nio.file.Path getCacheDir() { return work; }
            public java.nio.file.Path getTempDir() { return work; }
        });
        // load() 会清空已注册的插件再向加载器要，默认加载器靠 META-INF/services，
        // 而 APK 里没有这个文件，registerPlugin 也会被清掉，所以直接给加载器
        args.setPluginLoader(new jadx.api.plugins.loader.JadxPluginLoader() {
            public List<jadx.api.plugins.JadxPlugin> load() {
                return java.util.Collections.<jadx.api.plugins.JadxPlugin>singletonList(
                        new jadx.plugins.input.dex.DexInputPlugin());
            }
            public void close() {}
        });
        // jadx 另有一个进程级临时根目录，默认留在缓存里；改到本次目录下一起删
        jadx.core.utils.files.FileUtils.updateTempRootDir(work);
        JadxDecompiler decompiler = new JadxDecompiler(args);
        try {
            decompiler.load();
            JavaClass jc = findClass(decompiler, cls);
            if (jc == null)
                throw new IllegalArgumentException(
                        "jadx 在输入 dex 中未找到类 " + cls
                        + "（须填已定义类的全名，简单名/仅引用类查不到；"
                        + "先用 dex_search classes 确认 defined 全名，"
                        + "多 dex 时确认 dexName 或让工具自动定位）");
            String code;
            String scope;
            if (methodName == null || methodName.trim().isEmpty()) {
                code = jc.getCode();
                scope = "类 " + jc.getFullName();
                if (code == null) code = "";
            } else {
                String mName = methodName.trim();
                StringBuilder sb = new StringBuilder();
                int matched = 0;
                for (JavaMethod m : jc.getMethods()) {
                    if (!m.getName().equals(mName)) continue;
                    if (signature != null && !signature.trim().isEmpty()
                            && !signatureMatches(m, signature.trim()))
                        continue;
                    matched++;
                    sb.append("// ---- ").append(m.getFullName())
                      .append(" ").append(shortId(m)).append(" ----\n");
                    String mc = m.getCodeStr();
                    sb.append(mc == null
                            ? "// （无方法体：抽象/ native 方法）\n" : mc);
                    if (!sb.toString().endsWith("\n")) sb.append("\n");
                }
                if (matched == 0)
                    throw new IllegalArgumentException(
                            "类 " + jc.getFullName() + " 中未找到方法 "
                            + mName
                            + (signature == null || signature.isEmpty()
                                ? "" : " 签名 " + signature)
                            + "（构造器名 <init>、静态块 <clinit>；"
                            + "先用 method_detail/dex_search 确认方法名）");
                code = sb.toString();
                scope = "类 " + jc.getFullName() + " 方法 " + mName
                        + "（" + matched + " 个重载）";
            }
            StringBuilder head = new StringBuilder();
            head.append("[jadx 只读反编译] ").append(scope)
                .append("，输入 ").append(inputs.size()).append(" dex/")
                .append(total).append(" 字节，jadx 错误数 ")
                .append(decompiler.getErrorsCount())
                .append("（结果可能含 JADX WARN/不一致代码标记，"
                        + "是反编译推断不是原始源码；只读未写回工作区）\n");
            head.append(degradeNote(total, inputs.size(),
                    workspaceBytes, workspaceDexCount));
            return head.toString() + page(code, offset, maxChars);
        } finally {
            try { decompiler.close(); } catch (Throwable ignored) {}
            Packer.deleteTree(work.toFile());
            File[] roots = work.getParent().toFile().listFiles();
            if (roots != null) for (File f : roots)
                if (f.getName().startsWith("jadx-instance-")) f.delete(); // 只删得掉空目录
        }
    }

    /** 进程被强杀时 finally 不执行；目录名带进程号，只清理进程已经不在的。 */
    private static void sweepDeadWork(File tmp) {
        File[] dirs = tmp.listFiles();
        if (dirs == null) return;
        for (File d : dirs) {
            java.util.regex.Matcher m = WORK_DIR.matcher(d.getName());
            if (m.matches() && (m.group(1) == null || !new File("/proc/" + m.group(1)).exists()))
                Packer.deleteTree(d);
        }
    }

    /** 不带进程号的是 v7.9 及以前留下的目录。 */
    private static final java.util.regex.Pattern WORK_DIR =
            java.util.regex.Pattern.compile("jadx-(?:(\\d+)-)?\\d+");

    private static JavaClass findClass(JadxDecompiler d, String cls) {
        JavaClass jc = d.searchJavaClassByOrigFullName(cls);
        if (jc != null) return jc;
        if (cls.indexOf('$') >= 0) {
            jc = d.searchJavaClassByOrigFullName(cls.replace('$', '.'));
            if (jc != null) return jc;
            // 内部类：找外层类再递归 inner 按 raw 名匹配
            String outer = cls.substring(0, cls.indexOf('$'));
            JavaClass top = d.searchJavaClassByOrigFullName(outer);
            if (top != null) {
                String want = cls.substring(cls.indexOf('$') + 1);
                jc = findInner(top, want);
                if (jc != null) return jc;
            }
        }
        return null;
    }

    private static JavaClass findInner(JavaClass parent, String want) {
        for (JavaClass inner : parent.getInnerClasses()) {
            if (want.equals(inner.getRawName())
                    || want.equals(inner.getName())) return inner;
            JavaClass deep = findInner(inner, want);
            if (deep != null) return deep;
        }
        return null;
    }

    private static String shortId(JavaMethod m) {
        try {
            return m.getMethodNode().getMethodInfo().getShortId();
        } catch (Throwable e) {
            return m.getName();
        }
    }

    /** signature 可填短 id 全式 name(I)V 或纯描述符 (I)V。 */
    private static boolean signatureMatches(JavaMethod m, String sig) {
        String id = shortId(m);
        return id.equals(sig) || id.endsWith(sig);
    }
}

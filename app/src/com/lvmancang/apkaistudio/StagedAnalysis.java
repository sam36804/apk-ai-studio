package com.lvmancang.apkaistudio;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.List;
import java.util.TreeSet;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 分阶段静态分析。每个阶段单独缓存，键为输入内容哈希 + 分析版本；
 * 取消后再次运行会跳过已完成的阶段。结论分三级：已证实、高概率推断、无法判断。
 */
final class StagedAnalysis {
    /** 任何阶段的输出或判定规则变化都要加一，旧缓存随之失效。 */
    static final int VERSION = 1;
    private static final int CACHE_FILES = 200;

    interface IndexSource { DexIndex get() throws Throwable; }
    interface Progress { void stage(int no, int total, String name); }
    private interface Body { String run() throws Throwable; }

    private final File ws, apk, cache;
    private final IndexSource source;
    private final Progress progress;
    private final StringBuilder out = new StringBuilder();
    private int no, cached, failed;

    private StagedAnalysis(File ws, File apk, File cache, IndexSource source, Progress progress) {
        this.ws = ws;
        this.apk = apk;
        this.cache = cache;
        this.source = source;
        this.progress = progress;
    }

    /** apk 为解包来源，可能已不存在；其余阶段以工作区当前文件为准。 */
    static String run(File ws, File apk, File cache, IndexSource source, Progress progress)
            throws Exception {
        return new StagedAnalysis(ws, apk, cache, source, progress).all();
    }

    private String all() throws Exception {
        final List<File> dexes = WorkspaceController.wsDexFiles(ws.getPath());
        final List<String> files = new ArrayList<String>();
        list(ws, "", files);
        String dexKey = dexes.isEmpty() ? "none" : DexIndexCache.hashFiles(dexes);
        String manifestKey = TaskRules.fingerprint(new File(ws, "AndroidManifest.xml"));
        String filesKey = TaskRules.sha256(files.toString().getBytes("UTF-8"));
        stage("文件完整性", apk.isFile() ? TaskRules.fingerprint(apk) : "missing", new Body() {
            public String run() throws Exception { return integrity(); }
        });
        stage("Manifest", manifestKey, new Body() {
            public String run() throws Exception { return manifest(); }
        });
        stage("DEX 概况", dexKey, new Body() {
            public String run() throws Exception { return dexHeaders(dexes); }
        });
        stage("资源与本地库", filesKey, new Body() {
            public String run() { return resources(files); }
        });
        stage("代码索引", dexKey, new Body() {
            public String run() throws Throwable { return index(); }
        });
        stage("加固与动态加载", dexKey + manifestKey + filesKey, new Body() {
            public String run() throws Throwable { return packer(files); }
        });
        prune();
        return "分阶段分析（版本 " + VERSION + "）：" + no + " 个阶段，" + cached + " 个用缓存，"
                + failed + " 个未完成\n" + out;
    }

    private void stage(String name, String input, Body body) throws Exception {
        if (Thread.interrupted()) throw new InterruptedException("已取消");
        progress.stage(++no, 6, name);
        String key = TaskRules.sha256((VERSION + "\n" + name + "\n" + input).getBytes("UTF-8"));
        out.append("\n## ").append(no).append(". ").append(name);
        String text = read(key);
        if (text != null) {
            cached++;
            out.append("（缓存）\n").append(text);
            return;
        }
        try {
            text = body.run();
        } catch (InterruptedException e) {
            throw e;
        } catch (Throwable e) {
            if (Thread.interrupted()) throw new InterruptedException("已取消");
            // 单个阶段失败（多为内存不足）不影响其他阶段，也不写缓存
            failed++;
            out.append("（未完成）\n无法判断：").append(e.getClass().getSimpleName())
                    .append(" ").append(e.getMessage()).append('\n');
            return;
        }
        out.append('\n').append(text);
        write(key, text);
    }

    // ---- 各阶段 ----

    private String integrity() throws Exception {
        if (!apk.isFile()) return "无法判断：解包来源已不存在（" + apk + "），没有检查原 APK。\n";
        String dup = ZipGuard.findDuplicate(apk);
        int entries = 0;
        List<String> bad = new ArrayList<String>();
        boolean manifest = false, dex = false;
        try (ZipFile z = new ZipFile(apk)) {
            byte[] buf = new byte[65536];
            for (Enumeration<? extends ZipEntry> en = z.entries(); en.hasMoreElements(); ) {
                if (Thread.interrupted()) throw new InterruptedException("已取消");
                ZipEntry e = en.nextElement();
                entries++;
                manifest |= e.getName().equals("AndroidManifest.xml");
                dex |= e.getName().equals("classes.dex");
                CRC32 crc = new CRC32();
                try (InputStream in = z.getInputStream(e)) {
                    for (int n; (n = in.read(buf)) > 0; ) crc.update(buf, 0, n);
                    if (!e.isDirectory() && crc.getValue() != e.getCrc()) bad.add(e.getName());
                } catch (IOException x) {
                    bad.add(e.getName() + "（" + x.getMessage() + "）");
                }
            }
        }
        return "已证实：" + apk.length() + " 字节，SHA-256 " + TaskRules.fingerprint(apk) + "，"
                + entries + " 个条目，" + (bad.isEmpty() ? "CRC 全部一致" : bad.size()
                + " 个条目损坏或 CRC 不符：" + head(bad)) + "\n"
                + (dup == null ? "" : "已证实：有重复条目 " + dup + "，不同解析器可能取到不同内容\n")
                + (manifest ? "" : "已证实：缺 AndroidManifest.xml\n")
                + (dex ? "" : "已证实：缺 classes.dex\n");
    }

    private Axml.Info axml() throws IOException {
        return Axml.parse(new File(ws, "AndroidManifest.xml"));
    }

    private String manifest() throws Exception {
        Axml.Info i = axml();
        int[] n = new int[4];
        List<String> exported = new ArrayList<String>();
        for (Axml.Comp c : i.components) {
            n[c.type.startsWith("activity") ? 0 : c.type.equals("service") ? 1
                    : c.type.equals("receiver") ? 2 : 3]++;
            if (Boolean.TRUE.equals(c.exported)) exported.add(c.name);
        }
        return "已证实：包名 " + i.pkg + "，版本 " + i.versionName + "（"
                + Axml.effectiveVersionCode(i) + "），minSdk " + i.minSdkVersion + "，targetSdk "
                + i.targetSdkVersion + "\n入口 " + i.entryActivity + "，Application "
                + i.applicationClass + "，debuggable=" + i.debuggable + "\nActivity " + n[0]
                + "，Service " + n[1] + "，Receiver " + n[2] + "，Provider " + n[3]
                + "\n声明 exported=true " + exported.size() + " 个：" + head(exported)
                + "\n权限 " + i.permissions.size() + " 个：" + head(i.permissions) + "\n";
    }

    private static String dexHeaders(List<File> dexes) throws Exception {
        if (dexes.isEmpty()) return "已证实：工作区没有 classes*.dex\n";
        long bytes = 0;
        StringBuilder b = new StringBuilder();
        for (File f : dexes) {
            byte[] h = new byte[0x70];
            try (RandomAccessFile in = new RandomAccessFile(f, "r")) {
                if (in.length() < h.length) throw new IOException(f.getName() + " 不足 112 字节");
                in.readFully(h);
            }
            bytes += f.length();
            boolean magic = h[0] == 'd' && h[1] == 'e' && h[2] == 'x' && h[3] == '\n';
            b.append(f.getName()).append(' ').append(f.length()).append(" 字节");
            if (!magic) b.append("，不是标准 DEX 文件头\n");
            else b.append("，版本 0").append((char) h[5]).append((char) h[6]).append("，字符串 ")
                    .append(u32(h, 0x38)).append("，方法引用 ").append(u32(h, 0x58))
                    .append("，定义的类 ").append(u32(h, 0x60))
                    .append(u32(h, 0x20) == f.length() ? "\n" : "，文件头长度与实际不符\n");
        }
        String advice = bytes > 48L << 20
                ? "体积较大：优先用 heavy_isolation 在独立进程按 DEX 查询，反编译只指定单个类。\n"
                : dexes.size() > 1 ? "多 DEX：查询会跨全部 DEX，修改前先确认目标类在哪个文件。\n" : "";
        return "已证实：" + dexes.size() + " 个 DEX，共 " + bytes + " 字节\n" + b + advice;
    }

    private static String resources(List<String> files) {
        int res = 0, assets = 0;
        long arsc = 0;
        TreeSet<String> abi = new TreeSet<String>();
        List<String> so = new ArrayList<String>();
        for (String line : files) {
            int tab = line.indexOf('\t');
            String n = line.substring(0, tab);
            if (n.startsWith("res/")) res++;
            else if (n.startsWith("assets/")) assets++;
            else if (n.equals("resources.arsc")) arsc = Long.parseLong(line.substring(tab + 1));
            else if (n.startsWith("lib/") && n.endsWith(".so")) {
                so.add(n);
                abi.add(n.split("/")[1]);
            }
        }
        return "已证实：res 文件 " + res + " 个，assets " + assets + " 个，resources.arsc " + arsc
                + " 字节，本地库 " + so.size() + " 个，ABI " + abi + "\n" + head(so) + "\n";
    }

    private String index() throws Throwable {
        DexIndex x = source.get();
        if (x == null) return "已证实：没有 DEX，未建索引\n";
        DexIndex.Stats s = x.stats();
        int total = 0, shortNames = 0;
        for (DexIndex.ClassEntry c : x.definedClasses()) {
            String n = c.descriptor.substring(c.descriptor.lastIndexOf('/') + 1).replace(";", "");
            if (n.indexOf('$') >= 0 || n.equals("R")) continue;
            total++;
            if (n.length() <= 2) shortNames++;
        }
        int pct = total == 0 ? 0 : shortNames * 100 / total;
        int bad = s.skippedMalformedIds + s.skippedMalformedClassData + s.skippedMalformedMethods
                + s.malformedCodeRefs;
        return "已证实：定义 " + s.definedClasses + " 个类、" + s.definedMethods + " 个方法，去重字符串 "
                + s.distinctStrings + " 个，扫描到引用 " + s.codeRefs + " 处\n"
                + (s.duplicateClassDefs > 0 ? "已证实：" + s.duplicateClassDefs + " 处跨 DEX 重复定义\n" : "")
                + (bad > 0 ? "已证实：" + bad + " 处结构异常被跳过，索引不完整\n" : "")
                + "已证实：名称不超过 2 个字符的类占 " + pct + "%\n"
                + (total >= 20 && pct >= 30
                ? "高概率推断：代码经过名称混淆。用字符串、资源 ID、Manifest 组件和调用关系定位，不要按类名猜功能。\n" : "")
                + "调用关系是静态结果，反射、动态代理和 native 调用不在其中。\n";
    }

    private String packer(List<String> files) throws Throwable {
        List<String> marks = new ArrayList<String>();
        for (String line : files) {
            String n = line.substring(0, line.indexOf('\t'));
            String p = WorkspaceController.packerForEntry(n.toLowerCase(java.util.Locale.ROOT));
            if (p != null) marks.add(n + " → " + p);
        }
        StringBuilder b = new StringBuilder();
        if (!marks.isEmpty()) b.append("已证实：有加固产品的特征文件 ").append(head(marks)).append('\n');
        DexIndex x = source.get();
        if (x == null) return b + "无法判断：没有 DEX\n";
        Axml.Info i = axml();
        TreeSet<String> missing = new TreeSet<String>();
        int declared = 0;
        for (Axml.Comp c : i.components) {
            if (c.type.equals("activity-alias")) continue;
            declared++;
            if (undefined(x, i.pkg, c.name)) missing.add(c.name);
        }
        if (!missing.isEmpty())
            b.append("已证实：Manifest 声明的 ").append(declared).append(" 个组件里有 ")
                    .append(missing.size()).append(" 个在 DEX 中没有定义：")
                    .append(head(new ArrayList<String>(missing))).append('\n');
        boolean loader = false;
        for (String c : new String[]{"dalvik.system.DexClassLoader",
                "dalvik.system.InMemoryDexClassLoader", "dalvik.system.PathClassLoader"}) {
            DexIndex.XrefResult r = x.xrefClass(c, 3);
            if (r.totalCodeRefs == 0) continue;
            loader = true;
            List<String> at = new ArrayList<String>();
            for (DexIndex.Ref f : r.codeRefs) at.add(f.fromMethod);
            b.append("已证实：代码引用 ").append(c).append(" ").append(r.totalCodeRefs)
                    .append(" 处：").append(head(at)).append('\n');
        }
        boolean hidden = missing.size() * 2 > declared;
        if (hidden && !marks.isEmpty())
            b.append("高概率推断：真实代码被加固隐藏，运行时才加载。\n限制：静态工具只能看到壳代码，"
                    + "业务类无法反编译；可做资源、Manifest 分析，或在授权设备上观察运行时行为。\n");
        else if (hidden)
            b.append("无法判断：多数组件类缺失，可能是加固、动态加载，也可能在")
                    .append(new File(ws, "_splits").isDirectory() ? "尚未合并的 _splits 里。\n" : "其他 split 包里。\n");
        else if (!marks.isEmpty())
            b.append("高概率推断：使用了该加固或安全产品；组件类仍可见，没有整体隐藏的证据。\n");
        else if (loader)
            b.append("无法判断：存在动态加载调用，用途要看调用处（插件、热更新和加固都会用）。\n");
        else b.append("没有发现已知特征。这不等于没有加固，只表示静态检查没有看到证据。\n");
        return b.toString();
    }

    private static boolean undefined(DexIndex x, String pkg, String name) {
        DexIndex.ClassEntry e = x.classEntry(Verify.fullComponentName(pkg, name));
        return e == null || !e.defined;
    }

    // ---- 文件与缓存 ----

    private static void list(File dir, String prefix, List<String> to) throws InterruptedException {
        File[] fs = dir.listFiles();
        if (fs == null) return;
        Arrays.sort(fs);
        for (File f : fs) {
            if (Thread.interrupted()) throw new InterruptedException("已取消");
            String n = f.getName();
            if (prefix.isEmpty() && (n.startsWith(".") || n.equals("out") || n.equals("_splits"))
                    || Files.isSymbolicLink(f.toPath())) continue;
            if (f.isDirectory()) list(f, prefix + n + "/", to);
            else to.add(prefix + n + "\t" + f.length());
        }
    }

    /** 缓存首行是正文哈希，不符就当没有，重新计算。 */
    private String read(String key) throws IOException {
        File f = new File(cache, key);
        if (!f.isFile()) return null;
        String s = new String(Files.readAllBytes(f.toPath()), "UTF-8");
        int nl = s.indexOf('\n');
        if (nl < 0) return null;
        String body = s.substring(nl + 1);
        return TaskRules.sha256(body.getBytes("UTF-8")).equals(s.substring(0, nl)) ? body : null;
    }

    private void write(String key, String body) throws IOException {
        Files.createDirectories(cache.toPath());
        File tmp = File.createTempFile("stage", ".tmp", cache);
        Files.write(tmp.toPath(), (TaskRules.sha256(body.getBytes("UTF-8")) + "\n" + body)
                .getBytes("UTF-8"));
        Files.move(tmp.toPath(), new File(cache, key).toPath(), StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING);
    }

    private void prune() {
        File[] fs = cache.listFiles();
        if (fs == null || fs.length <= CACHE_FILES) return;
        Arrays.sort(fs, Comparator.comparingLong(File::lastModified));
        for (int i = 0; i < fs.length - CACHE_FILES; i++) fs[i].delete();
    }

    private static long u32(byte[] b, int o) {
        return (b[o] & 0xffL) | (b[o + 1] & 0xffL) << 8 | (b[o + 2] & 0xffL) << 16
                | (b[o + 3] & 0xffL) << 24;
    }

    private static String head(List<String> l) {
        return l.size() <= 10 ? l.toString() : l.subList(0, 10) + " 等 " + l.size() + " 项";
    }
}

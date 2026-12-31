package com.lvmancang.apkaistudio;

import com.lvmancang.apkaistudio.V421ArscPackTest.AxmlBuilder;

import org.jf.dexlib2.AccessFlags;
import org.jf.dexlib2.Opcode;
import org.jf.dexlib2.Opcodes;
import org.jf.dexlib2.iface.ClassDef;
import org.jf.dexlib2.iface.instruction.Instruction;
import org.jf.dexlib2.immutable.ImmutableClassDef;
import org.jf.dexlib2.immutable.ImmutableDexFile;
import org.jf.dexlib2.immutable.ImmutableMethod;
import org.jf.dexlib2.immutable.ImmutableMethodImplementation;
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction11x;
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction21c;
import org.jf.dexlib2.immutable.reference.ImmutableStringReference;
import org.jf.dexlib2.immutable.reference.ImmutableTypeReference;
import org.jf.dexlib2.writer.io.MemoryDataStore;
import org.jf.dexlib2.writer.pool.DexPool;

import java.io.File;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** v7.9.0：分阶段分析、按 DEX 目录、多文件修改计算、打包失败归类、重型任务丢失判定。样本全部现场合成。 */
public class V790AnalysisTest {
    interface Body { void run() throws Exception; }
    static int pass, fail, indexed;
    static File tmp;

    static void test(String name, Body b) throws Exception {
        tmp = Files.createTempDirectory("v790a").toFile();
        indexed = 0;
        try {
            b.run();
            pass++;
            System.out.println("PASS [v790-an] " + name);
        } catch (Throwable e) {
            fail++;
            System.out.println("FAIL [v790-an] " + name + " :: " + e);
        } finally {
            Packer.deleteTree(tmp);
        }
    }

    static void ok(boolean c, String m) { if (!c) throw new AssertionError(m); }
    static void has(String s, String... parts) { for (String p : parts) ok(s.contains(p), "缺「" + p + "」\n" + s); }
    static void not(String s, String... parts) { for (String p : parts) ok(!s.contains(p), "不应有「" + p + "」\n" + s); }
    static String error(Body b) {
        try { b.run(); } catch (Exception e) { return String.valueOf(e.getMessage()); }
        throw new AssertionError("应当失败");
    }

    /** 每个类一个返回字符串的静态方法；ref 非空时方法里多一条类引用。 */
    static ClassDef cls(String type, String text, String ref) {
        List<Instruction> code = new ArrayList<>();
        code.add(new ImmutableInstruction21c(Opcode.CONST_STRING, 0, new ImmutableStringReference(text)));
        if (ref != null) code.add(1, new ImmutableInstruction21c(Opcode.CONST_CLASS, 0, new ImmutableTypeReference(ref)));
        code.add(new ImmutableInstruction11x(Opcode.RETURN_OBJECT, 0));
        return new ImmutableClassDef(type, 1, "Ljava/lang/Object;", null, null, null, null, Collections.singletonList(
                new ImmutableMethod(type, "text", null, "Ljava/lang/Object;", AccessFlags.PUBLIC.getValue() | AccessFlags.STATIC.getValue(),
                        null, null, new ImmutableMethodImplementation(1, code, null, null))));
    }

    static byte[] dex(ClassDef... cs) throws Exception {
        MemoryDataStore s = new MemoryDataStore();
        DexPool.writeTo(s, new ImmutableDexFile(Opcodes.forDexVersion(38), Arrays.asList(cs)));
        return s.getData();
    }

    static byte[] manifest(String... activities) throws Exception {
        AxmlBuilder b = V421ArscPackTest.baseManifest(26);
        b.chunks.add(b.startElem("application", new int[][]{b.strAttr("label", "样本")}));
        for (String a : activities) {
            b.chunks.add(b.startElem("activity", new int[][]{b.strAttr("name", a)}));
            b.chunks.add(b.endElem("activity"));
        }
        b.chunks.add(b.endElem("application"));
        b.chunks.add(b.endElem("manifest"));
        b.chunks.add(b.nsChunk(0x0101));
        return b.build();
    }

    static File put(String rel, byte[] d) throws Exception {
        File f = new File(tmp, "ws/" + rel);
        f.getParentFile().mkdirs();
        Files.write(f.toPath(), d);
        return f;
    }

    /** 工作区内容打成 APK 放在旁边，作为解包来源。 */
    static File sample(byte[] manifest, byte[][] dexes, String... extra) throws Exception {
        put("AndroidManifest.xml", manifest);
        for (int i = 0; i < dexes.length; i++) put(i == 0 ? "classes.dex" : "classes" + (i + 1) + ".dex", dexes[i]);
        for (String e : extra) put(e, "data".getBytes());
        File apk = new File(tmp, "a.apk"), ws = new File(tmp, "ws");
        try (ZipOutputStream z = new ZipOutputStream(new FileOutputStream(apk))) {
            Files.walk(ws.toPath()).filter(Files::isRegularFile).forEach(p -> {
                try {
                    z.putNextEntry(new ZipEntry(ws.toPath().relativize(p).toString()));
                    z.write(Files.readAllBytes(p));
                } catch (Exception e) { throw new RuntimeException(e); }
            });
        }
        return apk;
    }

    static String analyze(File apk, List<String> stages) throws Exception {
        final File ws = new File(tmp, "ws");
        final DexIndex[] x = new DexIndex[1];
        try {
            return StagedAnalysis.run(ws, apk, new File(tmp, "cache"), () -> {
                if (x[0] == null) {
                    indexed++;
                    List<File> l = WorkspaceController.wsDexFiles(ws.getPath());
                    if (l.isEmpty()) return null;
                    x[0] = DexIndex.fromFiles(l);
                }
                return x[0];
            }, (no, total, name) -> { if (stages != null) stages.add(no + "/" + total + name); });
        } finally {
            if (x[0] != null) x[0].close();
        }
    }

    static final ClassDef MAIN = cls("Lcom/example/Main;", "hello-main", null);

    public static void main(String[] a) throws Exception {
        test("普通单 DEX：六个阶段齐全，没有特征时不下加固结论", () -> {
            List<String> st = new ArrayList<>();
            String r = analyze(sample(manifest(".Main"), new byte[][]{dex(MAIN)}, "res/a.png", "lib/arm64-v8a/libx.so"), st);
            has(r, "6 个阶段，0 个用缓存，0 个未完成", "CRC 全部一致", "包名 com.example", "1 个 DEX", "本地库 1 个", "定义 1 个类", "没有发现已知特征", "这不等于没有加固");
            not(r, "高概率推断");
            ok(st.size() == 6 && st.get(5).startsWith("6/6"), st.toString());
        });
        test("缓存：内容没变全部命中且不建索引，改 DEX 只重跑相关阶段", () -> {
            File apk = sample(manifest(".Main"), new byte[][]{dex(MAIN)});
            analyze(apk, null);
            String r = analyze(apk, null);
            has(r, "6 个用缓存");
            ok(indexed == 1, "索引次数 " + indexed);
            put("classes.dex", dex(MAIN, cls("Lcom/example/New;", "n", null)));
            has(analyze(apk, null), "2 个用缓存", "定义 2 个类");
            File[] c = new File(tmp, "cache").listFiles();
            for (File f : c) Files.write(f.toPath(), "坏的内容".getBytes("UTF-8"));
            has(analyze(apk, null), "0 个用缓存", "定义 2 个类");
        });
        test("取消：立即停止，再次运行接着用已完成的阶段", () -> {
            File apk = sample(manifest(".Main"), new byte[][]{dex(MAIN)});
            File ws = new File(tmp, "ws"), cache = new File(tmp, "cache");
            try {
                StagedAnalysis.run(ws, apk, cache, () -> null, (no, t, n) -> { if (no == 4) Thread.currentThread().interrupt(); });
                throw new AssertionError("没有取消");
            } catch (InterruptedException e) { Thread.interrupted(); }
            String r = analyze(apk, null);
            ok(r.contains("4 个用缓存") || r.contains("3 个用缓存"), r);
        });
        test("索引失败（内存不足）：标为无法判断，其他阶段照常，不写缓存", () -> {
            File apk = sample(manifest(".Main"), new byte[][]{dex(MAIN)});
            String r = StagedAnalysis.run(new File(tmp, "ws"), apk, new File(tmp, "cache"),
                    () -> { throw new OutOfMemoryError("heap"); }, (n, t, s) -> { });
            has(r, "2 个未完成", "无法判断：OutOfMemoryError", "包名 com.example");
            has(analyze(apk, null), "4 个用缓存，0 个未完成");
        });
        test("损坏的 APK：指出坏条目", () -> {
            File apk = sample(manifest(".Main"), new byte[][]{dex(MAIN)}, "assets/z.bin");
            try (RandomAccessFile f = new RandomAccessFile(apk, "rw")) { f.seek(60); f.write(new byte[]{9, 9, 9, 9, 9, 9}); }
            has(analyze(apk, null), "条目损坏或 CRC 不符");
            apk.delete();
            has(analyze(apk, null), "解包来源已不存在");
        });
        test("混淆 APK：给出短类名占比和推断", () -> {
            ClassDef[] cs = new ClassDef[40];
            for (int i = 0; i < 40; i++) cs[i] = cls(i < 30 ? "Lo/" + (char) ('a' + i / 6) + (char) ('a' + i % 6) + ";" : "Lcom/example/Screen" + i + ";", "s" + i, null);
            has(analyze(sample(manifest("com.example.Screen35"), new byte[][]{dex(cs)}), null), "不超过 2 个字符的类占 75%", "高概率推断：代码经过名称混淆");
        });
        test("加固判定：组件类缺失且有特征文件才推断隐藏", () -> {
            ClassDef stub = cls("Lcom/shell/Stub;", "x", "Ldalvik/system/DexClassLoader;");
            String r = analyze(sample(manifest(".Main", ".Second"), new byte[][]{dex(stub)}, "lib/arm64-v8a/libjiagu.so"), null);
            has(r, "libjiagu.so → 360加固", "有 2 个在 DEX 中没有定义", "引用 dalvik.system.DexClassLoader 1 处", "高概率推断：真实代码被加固隐藏", "业务类无法反编译");
        });
        test("不误判：只有特征文件、只有类缺失、只有动态加载", () -> {
            File apk = sample(manifest(".Main"), new byte[][]{dex(MAIN)}, "lib/arm64-v8a/libjiagu.so");
            String r = analyze(apk, null);
            has(r, "没有整体隐藏的证据");
            not(r, "真实代码被加固隐藏");
            new File(tmp, "ws/lib/arm64-v8a/libjiagu.so").delete();
            put("AndroidManifest.xml", manifest(".Gone"));
            r = analyze(apk, null);
            has(r, "无法判断：多数组件类缺失");
            put("AndroidManifest.xml", manifest(".Main"));
            put("classes.dex", dex(MAIN, cls("Lcom/example/P;", "p", "Ldalvik/system/DexClassLoader;")));
            has(analyze(apk, null), "无法判断：存在动态加载调用");
        });
        test("多 DEX 目录：定位到正确的 DEX，只重建变化的那个，损坏自动重建", () -> {
            sample(manifest(".Main"), new byte[][]{dex(MAIN), dex(cls("Lcom/pay/Order;", "支付\n失败", null))});
            List<File> l = WorkspaceController.wsDexFiles(new File(tmp, "ws").getPath());
            File cat = new File(tmp, "cat");
            String r = DexCatalog.locate(l, cat, "order", 50, (n, t, s) -> { });
            has(r, "重建目录 2 个", "classes2.dex  类 Lcom/pay/Order;", "classes2.dex  方法 Lcom/pay/Order;->text()");
            has(DexCatalog.locate(l, cat, "支付", 50, (n, t, s) -> { }), "重建目录 0 个", "支付\\n失败");
            put("classes2.dex", dex(cls("Lcom/pay/Refund;", "r", null)));
            has(DexCatalog.locate(l, cat, "order", 50, (n, t, s) -> { }), "重建目录 1 个", "命中 0 处");
            for (File f : cat.listFiles()) try (RandomAccessFile x = new RandomAccessFile(f, "rw")) { x.setLength(f.length() - 6); }
            has(DexCatalog.locate(l, cat, "hello-main", 50, (n, t, s) -> { }), "重建目录 2 个", "字符串 hello-main");
            for (File f : cat.listFiles()) try (RandomAccessFile x = new RandomAccessFile(f, "rw")) {
                x.seek(f.length() - 8);
                int b = x.read();
                x.seek(f.length() - 8);
                x.write(b ^ 1);
            }
            has(DexCatalog.locate(l, cat, "hello-main", 50, (n, t, s) -> { }), "重建目录 2 个", "字符串 hello-main");
            ok(error(() -> DexCatalog.locate(l, cat, " ", 5, (n, t, s) -> { })).contains("query"), "空查询");
        });
        test("目录并发读写：8 个线程同时首次建立，结果一致", () -> {
            sample(manifest(".Main"), new byte[][]{dex(MAIN)});
            List<File> l = WorkspaceController.wsDexFiles(new File(tmp, "ws").getPath());
            List<String> out = Collections.synchronizedList(new ArrayList<>());
            Thread[] ts = new Thread[8];
            for (int i = 0; i < 8; i++) (ts[i] = new Thread(() -> {
                try { out.add(DexCatalog.locate(l, new File(tmp, "cat"), "hello", 5, (n, t, s) -> { })); }
                catch (Exception e) { out.add("ERR " + e); }
            })).start();
            for (Thread t : ts) t.join();
            for (String s : out) has(s, "命中 1 处");
        });
        test("与完整索引对照：本应用自身 APK 里 onCreate 方法的定义数一致", () -> {
            File apk = new File(System.getenv("FIXTURE_APK"));
            List<File> l = new ArrayList<>();
            try (java.util.zip.ZipFile z = new java.util.zip.ZipFile(apk)) {
                for (ZipEntry e : Collections.list(z.entries())) if (e.getName().matches("classes\\d*\\.dex"))
                    try (java.io.InputStream in = z.getInputStream(e)) { l.add(put(e.getName(), new byte[0])); Files.copy(in, l.get(l.size() - 1).toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING); }
            }
            long t0 = System.currentTimeMillis();
            String r = DexCatalog.locate(l, new File(tmp, "cat"), "onCreate", 100000, (n, t, s) -> { });
            long first = System.currentTimeMillis() - t0;
            int methods = 0, want = 0;
            for (String s : r.split("\n")) if (s.contains("  方法 ") && s.contains(";->onCreate(")) methods++;
            try (DexIndex x = DexIndex.fromFiles(l)) {
                for (DexIndex.MethodEntry m : x.methods()) if (m.defined && m.name.equals("onCreate")) want += m.definitionCount;
            }
            ok(want > 0 && methods == want, "目录 " + methods + "，索引 " + want);
            t0 = System.currentTimeMillis();
            DexCatalog.locate(l, new File(tmp, "cat"), "onCreate", 10, (n, t, s) -> { });
            System.out.println("  " + l.size() + " 个 DEX，首次 " + first + " ms，再次 " + (System.currentTimeMillis() - t0) + " ms");
        });
        test("修改计算：同文件叠加、次数不符、语法错误、二进制、不存在", () -> {
            File x = put("a.txt", "one two two".getBytes()), s = put("b.smali", ".class public La;\n.super Ljava/lang/Object;\n".getBytes()), bin = put("c.bin", new byte[]{0, 1});
            List<TextEdits.Result> r = TextEdits.compute(Arrays.asList(ed("replace", x, "one", "1", 1), ed("replace", x, "two", "2", 2)));
            ok(r.size() == 1 && r.get(0).newText.equals("1 2 2"), "叠加错误");
            ok(error(() -> TextEdits.compute(Arrays.asList(ed("replace", x, "two", "2", 1)))).contains("实际 2"), "次数");
            ok(error(() -> TextEdits.compute(Arrays.asList(ed("write", s, "", ".class public\n.method", 1)))).contains("语法检查不通过"), "smali");
            ok(error(() -> TextEdits.compute(Arrays.asList(ed("write", new File(tmp, "ws/n.json"), "", "{\"a\":", 1)))).contains("语法检查不通过"), "json");
            ok(error(() -> TextEdits.compute(Arrays.asList(ed("write", new File(tmp, "ws/n.xml"), "", "<a><b></a>", 1)))).contains("语法检查不通过"), "xml");
            ok(error(() -> TextEdits.compute(Arrays.asList(ed("replace", bin, "a", "b", 1)))).contains("二进制"), "二进制");
            ok(error(() -> TextEdits.compute(Arrays.asList(ed("delete", new File(tmp, "ws/none"), "", "", 1)))).contains("不存在"), "不存在");
            ok(TextEdits.compute(Arrays.asList(ed("write", new File(tmp, "ws/ok.xml"), "", "<a/>", 1), ed("replace", x, "one", "one", 1))).size() == 1, "无变化的不算");
            String[] h = TextEdits.hunk("a\nb\nc\nd", "a\nX\nc\nd");
            ok(h[0].equals("2") && h[1].equals("b") && h[2].equals("X"), Arrays.toString(h));
        });
        test("打包失败归类", () -> {
            String[][] c = {{"打包失败[签名] keystore password was incorrect", "SIGNING"}, {"打包失败[预检] 空间不足：约需 9 MB", "NO_SPACE"},
                    {"打包失败[压缩] write failed: ENOSPC", "NO_SPACE"}, {"打包失败[版本号] versionCode 不能倒退", "VERSION"}, {"打包失败[预检] dex 无效", "INVALID_INPUT"},
                    {"打包产物验证失败，不要安装", "ARTIFACT_INVALID"}, {"打包已取消", "CANCELLED"}, {"打包失败[压缩] x", "OTHER"}};
            for (String[] p : c) ok(BuildFailure.of(p[0]).category.equals(p[1]), p[0] + " → " + BuildFailure.of(p[0]).category);
        });
        test("重型任务随进程消失后补记失败，正常结果不受影响", () -> {
            File d = new File(tmp, "heavy");
            HeavyJob.writePending(d, "lost", "g1", "search");
            HeavyJob.writePending(d, "done", "g2", "search");
            HeavyJob.writeOutcome(d, "done", "结果", null, 5, "g2", "FAILED");
            ok(HeavyJob.status(d, "lost").startsWith("PENDING"), "初始");
            ok(HeavyJob.reapLost(d, System.currentTimeMillis() - 60000) == 0, "刚提交的不能判丢失");
            ok(HeavyJob.reapLost(d, System.currentTimeMillis() + 1000) == 1, "应补记一个");
            has(HeavyJob.status(d, "lost"), "FAILED", "重新提交");
            ok(HeavyJob.status(d, "done").startsWith("DONE"), HeavyJob.status(d, "done"));
        });
        test("重型任务状态区分排队与执行中", () -> {
            File d = new File(tmp, "heavy");
            HeavyJob.writePending(d, "p", "g1", "search");
            has(HeavyJob.status(d, "p"), "PENDING", "排队中");
            new FileOutputStream(HeavyJob.runningFile(d, "p")).close();
            has(HeavyJob.status(d, "p"), "PENDING", "执行中，已用 0 秒");
            HeavyJob.runningFile(d, "p").setLastModified(1000);
            has(HeavyJob.status(d, "p"), "排队中");
        });
        test("jadx 反编译后临时目录不留任何东西", () -> {
            sample(manifest(".Main"), new byte[][]{dex(MAIN)});
            File t = new File(tmp, "t");
            t.mkdirs();
            String old = System.getProperty("java.io.tmpdir");
            System.setProperty("java.io.tmpdir", t.getPath());
            try {
                List<File> l = WorkspaceController.wsDexFiles(new File(tmp, "ws").getPath());
                has(JadxBackend.decompile(l, l.get(0).length(), 1, "com.example.Main", "", "", 0, 3000, 0,
                        Runtime.getRuntime().maxMemory()), "class Main", "hello-main");
            } finally { System.setProperty("java.io.tmpdir", old); }
            ok(t.list().length == 0, Arrays.toString(t.list()));
        });
        test("构建脚本把 jadx 运行时资源放进 APK", () -> {
            String s = new String(Files.readAllBytes(new File("build.sh").toPath()), "UTF-8");
            has(s, "zip -q unsigned.apk clst/core.jcst android/res-map.txt");
        });
        test("打包不带 .ai 目录", () -> {
            sample(manifest(".Main"), new byte[][]{dex(MAIN)});
            put(".ai/build_logs/1.log", "x".getBytes());
            File out = new File(tmp, "u.apk");
            Packer.ZipResult z = Packer.zipWorkspaceReport(new File(tmp, "ws"), out);
            try (java.util.zip.ZipFile f = new java.util.zip.ZipFile(out)) {
                for (ZipEntry e : Collections.list(f.entries())) ok(!e.getName().startsWith(".ai"), e.getName());
            }
            ok(z.excludedDowngrade.isEmpty(), z.excludedDowngrade.toString());
        });
        System.out.println("V790AN " + pass + " PASS " + fail + " FAIL");
        System.exit(fail == 0 ? 0 : 1);
    }

    static TextEdits.Edit ed(String action, File f, String old, String text, int count) {
        TextEdits.Edit e = new TextEdits.Edit();
        e.action = action;
        e.path = f.getPath();
        e.old = old;
        e.text = text;
        e.count = count;
        return e;
    }
}

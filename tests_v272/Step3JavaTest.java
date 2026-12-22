package com.lvmancang.apkaistudio;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.file.Files;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * v2.7.2 第3步桌面测试：直接测生产逻辑（MainActivity.launchVerdict /
 * verifyMergedSplits、DexTools 搜索标注与子串计数、Arsc 子串提示、
 * Snapshot captured 损坏不误删），不是复制一份逻辑。
 * Bridge 内层类（dexSearch/arscReplace/mergeSplits 的字符串拼接）依赖
 * Activity，桌面测不了，靠 JS 桩测试 + javac 覆盖，见 V272_PROGRESS.md。
 */
public class Step3JavaTest {
    static int pass = 0, fail = 0;
    interface Body { void run() throws Exception; }
    static void test(String name, Body b) {
        try { b.run(); pass++; System.out.println("PASS [step3-java] " + name); }
        catch (Throwable e) {
            fail++;
            System.out.println("FAIL [step3-java] " + name + " :: " + e);
        }
    }
    static void assertTrue(boolean c, String msg) {
        if (!c) throw new AssertionError(msg);
    }
    static void deleteTree(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }
    static void write(File f, String text) throws Exception {
        f.getParentFile().mkdirs();
        Files.write(f.toPath(), text.getBytes("UTF-8"));
    }

    /** 最小 dex：2 个类（1 defined + 1 referenced）+ 1 条普通字符串。 */
    static byte[] minimalDex() throws Exception {
        String[] strings = {
            "Lcom/example/Defined;", "Lcom/example/Referenced;",
            "hello substring world"};
        int header = 0x70;
        int stringIdsOff = header;
        int typeIdsOff = stringIdsOff + strings.length * 4;
        int classDefsOff = typeIdsOff + 2 * 4;
        int dataOff = classDefsOff + 32;
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        int[] stringDataOff = new int[strings.length];
        for (int i = 0; i < strings.length; i++) {
            stringDataOff[i] = dataOff + data.size();
            data.write(strings[i].length()); // uleb128 utf16 长度（<128）
            data.write(DexTools.encodeMutf8(strings[i]));
            data.write(0);
        }
        byte[] dex = new byte[dataOff + data.size()];
        System.arraycopy("dex\n039\0".getBytes("UTF-8"), 0, dex, 0, 8);
        put32(dex, 32, dex.length);          // file_size
        put32(dex, 36, header);              // header_size
        put32(dex, 40, 0x12345678);          // endian
        put32(dex, 56, strings.length);      // string_ids_size
        put32(dex, 60, stringIdsOff);
        put32(dex, 64, 2);                   // type_ids_size
        put32(dex, 68, typeIdsOff);
        put32(dex, 96, 1);                   // class_defs_size
        put32(dex, 100, classDefsOff);
        put32(dex, 104, data.size());        // data_size
        put32(dex, 108, dataOff);            // data_off
        for (int i = 0; i < strings.length; i++)
            put32(dex, stringIdsOff + i * 4, stringDataOff[i]);
        put32(dex, typeIdsOff, 0);           // type0 = Defined
        put32(dex, typeIdsOff + 4, 1);       // type1 = Referenced
        put32(dex, classDefsOff, 0);         // class_idx = type0（已定义）
        put32(dex, classDefsOff + 8, -1);    // superclass none
        put32(dex, classDefsOff + 16, -1);   // source_file none
        System.arraycopy(data.toByteArray(), 0, dex, dataOff, data.size());
        DexTools.fixChecksums(dex);
        return dex;
    }
    static void put32(byte[] d, int off, int v) {
        d[off] = (byte) v; d[off + 1] = (byte) (v >>> 8);
        d[off + 2] = (byte) (v >>> 16); d[off + 3] = (byte) (v >>> 24);
    }

    public static void main(String[] args) throws Exception {
        test("launch 判定：未检出降 PARTIAL、旧 pid 不算存活、新 pid 才 OK", () -> {
            String none = MainActivity.launchVerdict("com.x", "", "", "");
            assertTrue(none.startsWith("PARTIAL") && none.contains("未检出"),
                    "未检出应 PARTIAL: " + none);
            String oldPid = MainActivity.launchVerdict("com.x", "111", "111", "");
            assertTrue(oldPid.startsWith("PARTIAL") && oldPid.contains("启动前已在运行"),
                    "旧 pid 应 PARTIAL: " + oldPid);
            String fresh = MainActivity.launchVerdict("com.x", "111", "222", "");
            assertTrue(fresh.startsWith("OK") && fresh.contains("222"),
                    "新 pid 应 OK: " + fresh);
            String crash = MainActivity.launchVerdict("com.x", "", "",
                    "\n--- 崩溃段 ---\nFATAL");
            assertTrue(crash.startsWith("ERROR"), "崩溃应 ERROR: " + crash);
            String aliveCrash = MainActivity.launchVerdict("com.x", "", "222",
                    "\n--- 崩溃段 ---\nFATAL");
            assertTrue(aliveCrash.startsWith("PARTIAL"),
                    "存活+崩溃段应 PARTIAL: " + aliveCrash);
        });

        test("dex 搜索：defined/referenced 计数与命中行标注一致", () -> {
            byte[] dex = minimalDex();
            DexTools.SearchResult r = DexTools.search(
                    dex, "example", DexTools.MODE_CLASS, 10);
            assertTrue(r.classDefinedHits == 1 && r.classReferencedHits == 1,
                    "计数不对 defined=" + r.classDefinedHits
                            + " referenced=" + r.classReferencedHits);
            assertTrue(r.hits.toString().contains("[defined] Lcom/example/Defined;"),
                    "defined 标注缺失: " + r.hits);
            assertTrue(r.hits.toString().contains("[referenced] Lcom/example/Referenced;"),
                    "referenced 标注缺失: " + r.hits);
        });

        test("dex 替换未命中：子串计数供提示，整串命中不误报", () -> {
            byte[] dex = minimalDex();
            DexTools.ReplaceCheck sub = DexTools.replaceCheck(
                    dex, "substring", "SUBSTRING", false);
            assertTrue(sub.ok && sub.count == 0 && sub.substringEntries == 1,
                    "子串计数不对 count=" + sub.count
                            + " substring=" + sub.substringEntries);
            DexTools.ReplaceCheck exact = DexTools.replaceCheck(
                    dex, "hello substring world", "hello SUBSTRING world", false);
            assertTrue(exact.ok && exact.count == 1,
                    "整串应命中 1: count=" + exact.count + " err=" + exact.error);
        });

        test("arsc 替换未命中：substringEntries 与 note 带子串提示", () -> {
            File apk = fixtureApk();
            assertTrue(apk.isFile(), "夹具 APK 不存在: " + apk.getAbsolutePath());
            ZipFile zip = new ZipFile(apk);
            byte[] arsc;
            try {
                ZipEntry e = zip.getEntry("resources.arsc");
                assertTrue(e != null, "夹具无 resources.arsc");
                java.io.InputStream in = zip.getInputStream(e);
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[65536]; int n;
                while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
                in.close();
                arsc = bos.toByteArray();
            } finally { zip.close(); }
            String whole = null;
            for (Arsc.Entry en : Arsc.listStrings(arsc, null, 500)) {
                if (en.value != null && en.value.length() >= 8
                        && en.value.indexOf('\n') < 0) { whole = en.value; break; }
            }
            assertTrue(whole != null, "arsc 里找不到可用字符串");
            String sub = whole.substring(1, whole.length() - 1);
            Arsc.ReplaceResult rr = Arsc.replaceStringDetailed(
                    arsc.clone(), sub, sub.toUpperCase());
            assertTrue(rr.entries == 0 && rr.substringEntries >= 1
                            && rr.note.contains("子串"),
                    "子串提示不对 entries=" + rr.entries
                            + " substring=" + rr.substringEntries
                            + " note=" + rr.note);
        });

        test("merge .merged 复核：一致通过，缺失/不一致/Manifest split 抓出", () -> {
            File ws = Files.createTempDirectory("merge-step3").toFile();
            try {
                write(new File(ws, "_splits/split_a/res/a.txt"), "AAA");
                write(new File(ws, "_splits/split_a/lib/arm64/libx.so"), "SO1");
                write(new File(ws, "_splits/split_b/lib/arm64/libx.so"), "SO2");
                write(new File(ws, "res/a.txt"), "AAA");
                write(new File(ws, "lib/arm64/libx.so"), "SO2"); // lib 后者胜
                write(new File(ws, "AndroidManifest.xml"), "plain-manifest");
                List<String> ok = MainActivity.verifyMergedSplits(ws);
                assertTrue(ok.stream().allMatch(x -> x.contains("Manifest 无法解析")), "一致时应复核通过(夹具文本Manifest除外): " + ok);
                new File(ws, "res/a.txt").delete();
                List<String> missing = MainActivity.verifyMergedSplits(ws);
                assertTrue(missing.toString().contains("缺失: res/a.txt"),
                        "缺失未抓出: " + missing);
                write(new File(ws, "res/a.txt"), "BASE-OTHER");
                List<String> differ = MainActivity.verifyMergedSplits(ws);
                assertTrue(differ.toString().contains("不一致: res/a.txt"),
                        "不一致未抓出: " + differ);
                write(new File(ws, "res/a.txt"), "AAA");
                // v4.4.8 起结构化判定：普通文本含 splitName 不是真
                // Manifest 属性不误判（真属性抓出见 V448JavaTest）
                write(new File(ws, "AndroidManifest.xml"), "xx splitName yy");
                List<String> attr = MainActivity.verifyMergedSplits(ws);
                assertTrue(!attr.toString().contains("Manifest 仍声明 split"),
                        "文本子串误判 Manifest split: " + attr);
            } finally { deleteTree(ws); }
        });

        test("snapshotClean：captured.txt 损坏不算完好、不误删（clean+cleanLimits）", () -> {
            File ws = Files.createTempDirectory("snap-step3").toFile();
            try {
                write(new File(ws, "a.txt"), "hello");
                String id1 = Snapshot.begin(ws, "one");
                Thread.sleep(5);
                String id2 = Snapshot.begin(ws, "two");
                File cap = new File(ws, ".snapshots/" + id1 + "/captured.txt");
                assertTrue(cap.isFile(), "captured.txt 不存在");
                Files.write(cap.toPath(), "损坏的记录\n".getBytes("UTF-8"));
                String r = Snapshot.clean(ws, 0);
                assertTrue(new File(ws, ".snapshots/" + id1).isDirectory(),
                        "captured 损坏快照被 clean 误删: " + r);
                assertTrue(r.contains("skippedCorrupt=1"),
                        "clean 未报 skippedCorrupt: " + r);
                assertTrue(!new File(ws, ".snapshots/" + id2).exists(),
                        "完好快照应被 clean 删: " + r);
                String list = Snapshot.list(ws);
                assertTrue(list.contains(id1) && list.contains("损坏"),
                        "list 未标损坏: " + list);
                String r2 = Snapshot.cleanLimits(ws, 0, 0, 0);
                assertTrue(new File(ws, ".snapshots/" + id1).isDirectory(),
                        "captured 损坏快照被 cleanLimits 误删: " + r2);
            } finally { deleteTree(ws); }
        });

        test("v2.8.2 logcat 未知（crash=null）新 pid 也只 PARTIAL 不 OK", () -> {
            String unknown = MainActivity.launchVerdict("com.x", "111", "222", null);
            assertTrue(unknown.startsWith("PARTIAL")
                    && unknown.contains("logcat 取不到"),
                    "logcat 未知不应 OK: " + unknown);
            String noneUnknown = MainActivity.launchVerdict("com.x", "", "", null);
            assertTrue(noneUnknown.startsWith("PARTIAL")
                    && noneUnknown.contains("崩溃情况未知"),
                    "未检出+logcat 未知文案不对: " + noneUnknown);
            // findCrashSegment 纯逻辑：新段命中、旧段/别包不命中
            long since = 1700000000000L;
            String log = "1700000001.000 1 2 E AndroidRuntime: FATAL EXCEPTION: main\n"
                    + "1700000001.001 1 2 E AndroidRuntime: Process: com.x, PID: 222\n"
                    + "1700000001.002 1 2 E AndroidRuntime: java.lang.RuntimeException\n";
            assertTrue(MainActivity.findCrashSegment(log, "com.x", since) != null,
                    "新崩溃段未找到");
            assertTrue(MainActivity.findCrashSegment(log, "com.y", since) == null,
                    "别包崩溃段误命中");
            assertTrue(MainActivity.findCrashSegment(log, "com.x",
                    since + 60000L) == null, "旧崩溃段误命中");
            // v3.1.3：logcat -v epoch 行首有空格，时间戳须能解析
            String logSp = " 1700000001.000  1  2 E AndroidRuntime: FATAL EXCEPTION: main\n"
                    + " 1700000001.001  1  2 E AndroidRuntime: Process: com.x, PID: 222\n";
            assertTrue(MainActivity.findCrashSegment(logSp, "com.x", since) != null,
                    "行首空格 epoch 崩溃段未找到");
            assertTrue(MainActivity.findCrashSegment("", "com.x", since) == null
                    && MainActivity.findCrashSegment(null, "com.x", since) == null,
                    "空日志不应有崩溃段");
        });
        System.out.println("----");
        System.out.println("step3-java: " + pass + " pass / " + fail + " fail");
        if (fail > 0) System.exit(1);
    }

    static File fixtureApk() {
        String[] cands = {"gh_v271/apk-ai-studio-v2.7.1.apk",
            "output/APK_AI工坊_v2.8.1.apk", "dist/apk-ai-studio.apk"};
        for (String c : cands) { File f = new File(c); if (f.isFile()) return f; }
        File[] outs = new File("output").listFiles((d, n) -> n.endsWith(".apk"));
        if (outs != null && outs.length > 0) return outs[0];
        return new File(cands[0]);
    }
}

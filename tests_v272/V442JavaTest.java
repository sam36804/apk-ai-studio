package com.lvmancang.apkaistudio;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * v4.4.2 第3阶段：统一搜索——跨 dex 类/方法/字段/字符串 +
 * assets/文本流式（大文件不跳过）、结构化跳转目标、total 真实
 * 计数与截断、文件名命中、二进制跳过计数。
 */
public class V442JavaTest {
    static int pass = 0, fail = 0;
    interface Body { void run() throws Exception; }
    static void test(String name, Body b) {
        try { b.run(); pass++; System.out.println("PASS [v442] " + name); }
        catch (Throwable e) {
            fail++;
            System.out.println("FAIL [v442] " + name + " :: " + e);
        }
    }
    static void assertTrue(boolean c, String msg) {
        if (!c) throw new AssertionError(msg);
    }

    public static void main(String[] args) throws Exception {
        String fixture = System.getenv("FIXTURE_APK");
        assertTrue(fixture != null && new File(fixture).isFile(),
                "FIXTURE_APK 夹具");
        File ws = Files.createTempDirectory("v442ws").toFile();
        // 真实 dex 落工作区（classes.dex + 复制一份 classes2.dex 跨 dex）
        ZipFile zf = new ZipFile(fixture);
        ZipEntry e = zf.getEntry("classes.dex");
        InputStream in = zf.getInputStream(e);
        File dex1 = new File(ws, "classes.dex");
        FileOutputStream out = new FileOutputStream(dex1);
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        out.close(); in.close(); zf.close();
        Files.copy(dex1.toPath(), new File(ws, "classes2.dex").toPath());
        // assets：小文本 + >512KB 大文本（旧 searchDir 会跳过）+ 二进制
        File assets = new File(ws, "assets");
        assets.mkdirs();
        Files.write(new File(assets, "admob_config.json").toPath(),
                "{\"id\":\"admob-unit-1\"}\n".getBytes("UTF-8"));
        StringBuilder big = new StringBuilder();
        for (int i = 0; i < 20000; i++)
            big.append("padding line ").append(i).append(" xxxxxxxxxx\n");
        big.append("needle-admob-at-end\n");
        Files.write(new File(assets, "big.txt").toPath(),
                big.toString().getBytes("UTF-8"));
        assertTrue(new File(assets, "big.txt").length() > 512 * 1024,
                "大文件夹具 >512KB");
        Files.write(new File(assets, "bin.txt").toPath(),
                new byte[]{'a', 0, 'b', '\n'});
        new File(ws, ".snapshots").mkdirs();
        Files.write(new File(ws, ".snapshots/skip.txt").toPath(),
                "admob-snapshot\n".getBytes("UTF-8"));

        List<File> dexFiles = new ArrayList<File>();
        dexFiles.add(dex1);
        dexFiles.add(new File(ws, "classes2.dex"));
        List<String> dexNames = new ArrayList<String>();
        dexNames.add("classes.dex");
        dexNames.add("classes2.dex");
        final DexIndex idx = DexIndex.fromFiles(dexFiles);

        test("统一搜索跨 dex+assets：kind 计数与跳转目标", () -> {
            UnifiedSearch.Result r = UnifiedSearch.search(
                    ws, "apksigner", 300, idx, dexNames, null);
            assertTrue(r.dexCount == 2, "dexCount=2");
            assertTrue(r.totalByKind.get("class") != null
                    && r.totalByKind.get("class") > 0, "类命中");
            assertTrue(r.totalByKind.get("method") != null
                    && r.totalByKind.get("method") > 0, "方法命中");
            boolean jumpOk = false;
            for (UnifiedSearch.Hit h : r.hits) {
                if ("method".equals(h.kind) && h.defined
                        && h.owner.startsWith("L")
                        && !h.name.isEmpty() && h.signature.startsWith("(")
                        && h.dexName.endsWith(".dex")) jumpOk = true;
            }
            assertTrue(jumpOk, "方法命中带 smali 跳转参数");
            UnifiedSearch.Result r2 = UnifiedSearch.search(
                    ws, "admob", 300, idx, dexNames, null);
            boolean fileLine = false, fileName = false, bigHit = false;
            for (UnifiedSearch.Hit h : r2.hits) {
                if ("file".equals(h.kind) && h.line == 1
                        && h.path.endsWith("admob_config.json")) fileLine = true;
                if ("file".equals(h.kind) && h.line == 0
                        && h.title.contains("admob_config")) fileName = true;
                if ("file".equals(h.kind) && h.path.endsWith("big.txt")
                        && h.line == 20001) bigHit = true;
                assertTrue(!h.path.contains(".snapshots"),
                        "快照目录不搜");
            }
            assertTrue(fileLine && fileName, "assets 内容+文件名命中");
            assertTrue(bigHit, ">512KB 大文件流式扫到末行");
            assertTrue(r2.filesSkippedBinary >= 1, "二进制跳过计数");
            assertTrue(r2.filesScanned >= 3, "文本扫描计数");
        });

        test("统一搜索 total 真实计数与截断明示", () -> {
            UnifiedSearch.Result r = UnifiedSearch.search(
                    ws, "a", 5, idx, dexNames, null);
            assertTrue(r.hits.size() == 5, "limit=5");
            assertTrue(r.total > 5 && r.truncated, "total>shown 且截断");
            int sum = 0;
            for (Integer v : r.totalByKind.values()) sum += v;
            assertTrue(sum == r.total, "分 kind 合计=total");
            try {
                UnifiedSearch.search(ws, "  ", 5, idx, dexNames, null);
                throw new AssertionError("空关键词应拒绝");
            } catch (IllegalArgumentException expected) {}
            // 无 dex 只搜文件不假装
            UnifiedSearch.Result r3 = UnifiedSearch.search(
                    ws, "admob-unit", 300, null, null, null);
            assertTrue(r3.dexCount == 0 && r3.total >= 1,
                    "无 dex 时文件仍可搜");
        });

        System.out.println("V442JavaTest pass=" + pass + " fail=" + fail);
        if (fail > 0) System.exit(1);
    }
}

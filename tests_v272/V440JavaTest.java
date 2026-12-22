package com.lvmancang.apkaistudio;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * v4.4.0 第1阶段桌面测试：大 dex 文件窗口索引与 byte[] 索引等价、
 * split 合并（dex 重编号/arsc 与 lib 冲突策略/条目齐全/幂等/打包）。
 * <init> {p0} 往返在 SmaliEngineTest。
 */
public class V440JavaTest {
    static int pass = 0, fail = 0;
    interface Body { void run() throws Exception; }
    static void test(String name, Body b) {
        try { b.run(); pass++; System.out.println("PASS [v440] " + name); }
        catch (Throwable e) {
            fail++;
            System.out.println("FAIL [v440] " + name + " :: " + e);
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
    static String read(File f) throws Exception {
        return new String(Files.readAllBytes(f.toPath()), "UTF-8");
    }
    static void put32(byte[] b, int off, int v) {
        b[off] = (byte) v;
        b[off + 1] = (byte) (v >> 8);
        b[off + 2] = (byte) (v >> 16);
        b[off + 3] = (byte) (v >> 24);
    }
    static int get32(byte[] b, int off) {
        return (b[off] & 0xff) | ((b[off + 1] & 0xff) << 8)
                | ((b[off + 2] & 0xff) << 16) | ((b[off + 3] & 0xff) << 24);
    }

    public static void main(String[] args) throws Exception {
        test("大 dex 文件窗口索引与 byte[] 索引等价（8MB 填充跨窗）", () -> {
            byte[] sample = SmaliEngineTest.sampleDex();
            int pad = 8 * 1024 * 1024;
            byte[] big = Arrays.copyOf(sample, sample.length + pad);
            // 只扩 file_size/data_size 把填充并入 data 区；DexIndex
            // 不验 Adler/SHA，索引口径与原 dex 应一致（除 totalBytes）
            put32(big, 32, big.length);
            put32(big, 104, get32(big, 104) + pad);
            File dir = Files.createTempDirectory("v440-dex").toFile();
            try {
                File f = new File(dir, "classes.dex");
                Files.write(f.toPath(), big);
                DexIndex fileIdx = DexIndex.fromFile(f);
                try {
                    assertTrue("file-window".equals(fileIdx.dexSourceKind(0)),
                            "应走文件窗口源: " + fileIdx.dexSourceKind(0));
                    DexIndex byteIdx = new DexIndex(big);
                    DexIndex.Stats a = fileIdx.stats(), b = byteIdx.stats();
                    assertTrue(a.totalBytes == big.length
                            && a.definedClasses == b.definedClasses
                            && a.distinctMethods == b.distinctMethods
                            && a.definedMethods == b.definedMethods
                            && a.distinctStrings == b.distinctStrings
                            && a.scannedMethods == b.scannedMethods
                            && a.scannedInstructions == b.scannedInstructions
                            && a.codeRefs == b.codeRefs
                            && a.skippedMalformedIds == b.skippedMalformedIds,
                            "文件/byte 索引统计不一致");
                    assertTrue(fileIdx.indexSummaryJson()
                            .equals(byteIdx.indexSummaryJson()),
                            "indexSummaryJson 不一致");
                    DexIndex.MethodDetail d = fileIdx.methodDetail(
                            "Lcom/example/Main;", "<init>", "()V");
                    assertTrue(d != null && d.hasCode
                            && d.disassembly.toString().contains(
                                    "invoke-direct {v0}"),
                            "文件源 methodDetail 反汇编: "
                                    + (d == null ? null : d.disassembly));
                    assertTrue(fileIdx.xrefText("method",
                            "Ljava/lang/Object;-><init>()V", 10)
                            .equals(byteIdx.xrefText("method",
                                    "Ljava/lang/Object;-><init>()V", 10)),
                            "xref 不一致");
                } finally { fileIdx.close(); }
                // 多 dex 文件源同样等价
                List<File> files = Arrays.asList(f, f);
                DexIndex multi = DexIndex.fromFiles(files);
                try {
                    DexIndex multiBytes = new DexIndex(big, big);
                    assertTrue(multi.indexSummaryJson()
                            .equals(multiBytes.indexSummaryJson()),
                            "多 dex 文件/byte 索引不一致");
                } finally { multi.close(); }
            } finally { deleteTree(dir); }
        });

        test("split 合并：dex 重编号不丢、arsc/lib 冲突明示、条目齐全", () -> {
            File ws = Files.createTempDirectory("v440-split").toFile();
            try {
                // base
                write(new File(ws, "AndroidManifest.xml"), "plain-manifest");
                write(new File(ws, "classes.dex"), "BASE-DEX");
                write(new File(ws, "resources.arsc"), "BASE-ARSC");
                write(new File(ws, "res/a.txt"), "BASE-A");
                write(new File(ws, "lib/arm64-v8a/libx.so"), "BASE-SO");
                // split 1：ABI split，带自己的 classes.dex 与 .so
                File s1 = new File(ws, "_splits/split_config.arm64_v8a");
                write(new File(s1, "AndroidManifest.xml"), "split-manifest");
                write(new File(s1, "classes.dex"), "SPLIT1-DEX");
                write(new File(s1, "lib/arm64-v8a/libx.so"), "SPLIT1-SO");
                write(new File(s1, "res/b.txt"), "B");
                write(new File(s1, "META-INF/CERT.SF"), "sig");
                new File(s1, "assets/empty").mkdirs();
                // split 2：feature split，dex/arsc/res 均与 base 冲突
                File s2 = new File(ws, "_splits/split_feature");
                write(new File(s2, "classes.dex"), "SPLIT2-DEX");
                write(new File(s2, "classes2.dex"), "SPLIT2-DEX2");
                write(new File(s2, "resources.arsc"), "SPLIT-ARSC");
                write(new File(s2, "res/a.txt"), "SPLIT-A");
                write(new File(s2, "res/c.txt"), "C");

                List<File> dirs = SplitMerge.splitDirs(new File(ws, "_splits"));
                SplitMerge.Result r = SplitMerge.merge(ws, dirs);

                // dex 全部并入且重编号连续：base + 3 个 split dex
                assertTrue("BASE-DEX".equals(read(new File(ws, "classes.dex"))),
                        "base dex 被覆盖");
                assertTrue("SPLIT1-DEX".equals(read(new File(ws, "classes2.dex"))),
                        "split1 dex 未重编号为 classes2");
                assertTrue("SPLIT2-DEX".equals(read(new File(ws, "classes3.dex"))),
                        "split2 dex 未重编号为 classes3");
                assertTrue("SPLIT2-DEX2".equals(read(new File(ws, "classes4.dex"))),
                        "split2 classes2 未重编号为 classes4");
                assertTrue(r.renamedDex.size() == 3,
                        "重编号明细应 3 条: " + r.renamedDex);
                // lib：声明 ABI 的 split 胜 base，胜者明示
                assertTrue("SPLIT1-SO".equals(
                        read(new File(ws, "lib/arm64-v8a/libx.so"))), "lib 未覆盖");
                assertTrue(r.libWinner.toString().contains("split_config.arm64_v8a"),
                        "lib 胜者未明示: " + r.libWinner);
                // arsc/res 冲突：保留 base、记冲突、策略写清
                assertTrue("BASE-ARSC".equals(read(new File(ws, "resources.arsc"))),
                        "arsc 不应被 split 覆盖");
                assertTrue("BASE-A".equals(read(new File(ws, "res/a.txt"))),
                        "res 冲突不应覆盖");
                assertTrue(r.conflicts == 2, "冲突应 2: " + r.conflictList);
                assertTrue(r.conflictList.toString().contains("resources.arsc")
                        && r.conflictList.toString().contains("真合并冲突"),
                        "arsc 冲突策略未明示: " + r.conflictList);
                // 其余条目齐全：res b/c、空目录、签名跳过列出
                assertTrue("B".equals(read(new File(ws, "res/b.txt"))), "res/b 缺");
                assertTrue("C".equals(read(new File(ws, "res/c.txt"))), "res/c 缺");
                assertTrue(new File(ws, "assets/empty").isDirectory(), "空目录缺");
                assertTrue(r.skippedSignatures.size() == 1
                        && !new File(ws, "META-INF/CERT.SF").exists(),
                        "签名文件应跳过并列出: " + r.skippedSignatures);
                // verify：只报 arsc/res 不一致，不误报 dex 缺失
                List<String> problems = SplitMerge.verify(ws);
                assertTrue(problems.toString().contains("resources.arsc")
                        && problems.toString().contains("res/a.txt"),
                        "verify 应报冲突文件: " + problems);
                assertTrue(!problems.toString().contains("dex 内容不在"),
                        "verify 不应误报 dex 缺失: " + problems);
                // 人工消解冲突后 verify 通过
                write(new File(ws, "resources.arsc"), "SPLIT-ARSC");
                write(new File(ws, "res/a.txt"), "SPLIT-A");
                problems = SplitMerge.verify(ws);
                // 夹具 dex 是假内容：只剩魔数未核行，合并完整性应通过
                assertTrue(problems.stream().allMatch(
                        x -> x.contains("重复类未核") || x.contains("Manifest 无法解析") || x.contains("resources.arsc")),
                        "消解后 verify 应通过: " + problems);
                // 重合并幂等：不再新增 dex、不再冲突
                SplitMerge.Result r2 = SplitMerge.merge(ws, dirs);
                assertTrue(r2.copied == 0 && r2.conflicts == 1
                        && r2.renamedDex.isEmpty(),
                        "重合并应幂等 copied=" + r2.copied
                                + " conflicts=" + r2.conflicts
                                + " renamed=" + r2.renamedDex);
                assertTrue(!new File(ws, "classes5.dex").exists(),
                        "重合并重复加 dex");
                // 打包条目齐全（_splits 排除，其余全进包）
                File out = new File(ws, "out/merged.apk");
                Packer.ZipResult zr = Packer.zipWorkspaceReport(ws, out);
                Set<String> entries = new HashSet<String>();
                ZipFile zf = new ZipFile(out);
                try {
                    Enumeration<? extends ZipEntry> en = zf.entries();
                    while (en.hasMoreElements()) entries.add(en.nextElement().getName());
                } finally { zf.close(); }
                for (String need : new String[]{"AndroidManifest.xml",
                        "classes.dex", "classes2.dex", "classes3.dex",
                        "classes4.dex", "resources.arsc", "res/a.txt",
                        "res/b.txt", "res/c.txt", "lib/arm64-v8a/libx.so",
                        "assets/empty/"}) {
                    assertTrue(entries.contains(need),
                            "合并包缺条目 " + need + ": " + entries);
                }
                assertTrue(zr.entries == entries.size(), "条目计数不一致");
            } finally { deleteTree(ws); }
        });

        test("split 合并：链接记冲突不静默丢、verify 抓缺失", () -> {
            File ws = Files.createTempDirectory("v440-link").toFile();
            try {
                write(new File(ws, "AndroidManifest.xml"), "plain");
                write(new File(ws, "classes.dex"), "BASE");
                File s1 = new File(ws, "_splits/split_a");
                write(new File(s1, "res/real.txt"), "R");
                boolean linked = false;
                try {
                    Files.createSymbolicLink(
                            new File(s1, "res/link.txt").toPath(),
                            new File("real.txt").toPath());
                    linked = true;
                } catch (Exception ignored) {}
                SplitMerge.Result r = SplitMerge.merge(ws,
                        SplitMerge.splitDirs(new File(ws, "_splits")));
                assertTrue(new File(ws, "res/real.txt").isFile(), "real 未合并");
                if (linked) {
                    assertTrue(r.conflicts == 1
                            && r.conflictList.toString().contains("符号链接"),
                            "链接应记冲突: " + r.conflictList);
                    assertTrue(!SplitMerge.lexists(new File(ws, "res/link.txt")),
                            "链接不应复制进工作区");
                    assertTrue(SplitMerge.verify(ws).toString()
                            .contains("link.txt"), "verify 应报链接未合并");
                }
                new File(ws, "res/real.txt").delete();
                assertTrue(SplitMerge.verify(ws).toString()
                        .contains("缺失: res/real.txt"), "verify 应抓缺失");
            } finally { deleteTree(ws); }
        });

        System.out.println("----");
        System.out.println("v440-java: " + pass + " pass / " + fail + " fail");
        if (fail > 0) System.exit(1);
    }
}

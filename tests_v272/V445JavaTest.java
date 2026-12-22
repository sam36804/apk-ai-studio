package com.lvmancang.apkaistudio;

import java.io.File;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** v4.4.5 第6轮：split verify 逐 dex 内容 + arsc 并入统一搜索。 */
public class V445JavaTest {
    static int pass = 0, fail = 0;
    interface Body { void run() throws Exception; }
    static void test(String name, Body b) {
        try { b.run(); pass++; System.out.println("PASS [v445] " + name); }
        catch (Throwable e) {
            fail++;
            System.out.println("FAIL [v445] " + name + " :: " + e);
        }
    }
    static void assertTrue(boolean c, String msg) {
        if (!c) throw new AssertionError(msg);
    }
    static void write(File f, String s) throws Exception {
        f.getParentFile().mkdirs();
        Files.write(f.toPath(), s.getBytes("UTF-8"));
    }

    public static void main(String[] args) throws Exception {
        test("split verify 缺一个重编号 dex 逐内容报缺", () -> {
            File ws = Files.createTempDirectory("v445-split").toFile();
            write(new File(ws, "AndroidManifest.xml"), "plain");
            write(new File(ws, "classes.dex"), "BASE");
            write(new File(ws, "_splits/split_a/classes.dex"), "DEX-A");
            write(new File(ws, "_splits/split_b/classes.dex"), "DEX-B");
            SplitMerge.merge(ws,
                    SplitMerge.splitDirs(new File(ws, "_splits")));
            assertTrue(SplitMerge.verify(ws).stream().allMatch(
                    x -> x.contains("重复类未核") || x.contains("Manifest 无法解析")),
                    "合并后 verify 应通过: " + SplitMerge.verify(ws));
            // 删掉 split_b 重编号 dex：旧版任一命中即 present 会漏报
            File[] top = ws.listFiles();
            boolean deleted = false;
            for (File f : top) {
                if (f.getName().matches("classes\\d+\\.dex")
                        && "DEX-B".equals(new String(
                                Files.readAllBytes(f.toPath()), "UTF-8"))) {
                    deleted = f.delete();
                }
            }
            assertTrue(deleted, "夹具应删掉 DEX-B");
            List<String> p = SplitMerge.verify(ws);
            assertTrue(p.toString().contains("split_b")
                            && p.toString().contains("classes.dex"),
                    "verify 应报 split_b dex 缺失: " + p);
        });

        test("split verify 同内容 dex 只留一份不误报", () -> {
            File ws = Files.createTempDirectory("v445-same").toFile();
            write(new File(ws, "AndroidManifest.xml"), "plain");
            write(new File(ws, "classes.dex"), "BASE");
            write(new File(ws, "_splits/split_a/classes.dex"), "SAME");
            write(new File(ws, "_splits/split_b/classes.dex"), "SAME");
            SplitMerge.merge(ws,
                    SplitMerge.splitDirs(new File(ws, "_splits")));
            assertTrue(SplitMerge.verify(ws).stream().allMatch(
                    x -> x.contains("重复类未核") || x.contains("Manifest 无法解析")),
                    "同内容一份应通过: " + SplitMerge.verify(ws));
        });

        test("统一搜索并入 arsc 全局池且坏 arsc 不拖垮", () -> {
            String fixture = System.getenv("FIXTURE_APK");
            assertTrue(fixture != null && new File(fixture).isFile(),
                    "FIXTURE_APK 夹具");
            File ws = Files.createTempDirectory("v445-arsc").toFile();
            ZipFile zf = new ZipFile(fixture);
            ZipEntry e = zf.getEntry("resources.arsc");
            assertTrue(e != null, "夹具应有 resources.arsc");
            InputStream in = zf.getInputStream(e);
            Files.copy(in, new File(ws, "resources.arsc").toPath());
            in.close(); zf.close();
            write(new File(ws, "assets/note.txt"), "ic_launcher_foreground\n");
            UnifiedSearch.Result r = UnifiedSearch.search(
                    ws, "ic_launcher_foreground", 300, null, null, null);
            assertTrue(r.totalByKind.get("arsc") != null
                            && r.totalByKind.get("arsc") >= 1,
                    "arsc kind 应命中: " + r.totalByKind);
            boolean arscHit = false;
            int sum = 0;
            for (Integer v : r.totalByKind.values()) sum += v;
            assertTrue(sum == r.total, "分 kind 合计=total");
            for (UnifiedSearch.Hit h : r.hits) {
                if ("arsc".equals(h.kind)
                        && h.title.contains("ic_launcher_foreground")
                        && h.detail.contains("全局池")) arscHit = true;
            }
            assertTrue(arscHit, "arsc 命中带全局池索引 detail");
            // 坏 arsc：errors 明示，文件命中仍在
            Files.write(new File(ws, "resources.arsc").toPath(),
                    "not-arsc".getBytes("UTF-8"));
            UnifiedSearch.Result r2 = UnifiedSearch.search(
                    ws, "ic_launcher_foreground", 300, null, null, null);
            assertTrue(!r2.errors.isEmpty(), "坏 arsc 应进 errors");
            assertTrue(r2.totalByKind.get("file") != null
                            && r2.totalByKind.get("file") >= 1,
                    "坏 arsc 不应拖垮文件命中: " + r2.totalByKind);
            // 无 arsc 不报错
            new File(ws, "resources.arsc").delete();
            UnifiedSearch.Result r3 = UnifiedSearch.search(
                    ws, "ic_launcher_foreground", 300, null, null, null);
            assertTrue(r3.errors.isEmpty(), "无 arsc 不应报错: " + r3.errors);
        });

        test("沙箱骨架被换符号链接拒绝提交不写穿原区", () -> {
            File base = Files.createTempDirectory("v445-sb").toFile();
            File ws = new File(base, "ws");
            write(new File(ws, "a.txt"), "orig\n");
            File root = new File(ws, ".sandbox");
            Sandbox.Options o = new Sandbox.Options();
            o.commit = true; o.timeoutMs = 10000;
            // 命令改文件并把 ../backup 换成指向原区的链接：
            // 旧版提交备份 copyAndHash 会经链接写穿原区 a.txt
            String cmd = "echo mod > a.txt; rm -rf ../backup; "
                    + "ln -s " + ws.getAbsolutePath() + " ../backup";
            Sandbox.Result r = Sandbox.run(ws, root, cmd, o);
            assertTrue(!r.committed && r.error.contains("篡改"),
                    "应拒绝提交: " + r.report);
            assertTrue("orig\n".equals(new String(
                    Files.readAllBytes(new File(ws, "a.txt").toPath()),
                    "UTF-8")), "原区 a.txt 未被写穿");
            // backup 内预埋子链接：提交重建 backup 后正常提交
            write(new File(ws, "sub/b.txt"), "orig-b\n");
            Sandbox.Options o2 = new Sandbox.Options();
            o2.commit = true; o2.timeoutMs = 10000;
            String cmd2 = "echo mod2 > sub/b.txt; mkdir -p ../backup/sub; "
                    + "ln -s " + ws.getAbsolutePath() + "/sub/b.txt "
                    + "../backup/sub/b.txt";
            Sandbox.Result r2 = Sandbox.run(ws, root, cmd2, o2);
            assertTrue(r2.committed && r2.verified,
                    "预埋子链接应被重建清除后正常提交: " + r2.report);
            assertTrue("mod2\n".equals(new String(Files.readAllBytes(
                    new File(ws, "sub/b.txt").toPath()), "UTF-8")),
                    "正常改动落盘");
        });

        System.out.println("V445JavaTest pass=" + pass + " fail=" + fail);
        if (fail > 0) System.exit(1);
    }
}

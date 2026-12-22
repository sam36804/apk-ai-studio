package com.lvmancang.apkaistudio;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Comparator;
import java.util.Set;
import java.util.stream.Stream;

/** v4.4.7 第8轮：沙箱假成功/数据丢失收口。 */
public class V447JavaTest {
    static int pass = 0, fail = 0;
    interface Body { void run() throws Exception; }
    static void test(String name, Body b) {
        try { b.run(); pass++; System.out.println("PASS [v447] " + name); }
        catch (Throwable e) {
            fail++;
            System.out.println("FAIL [v447] " + name + " :: " + e);
        }
    }
    static void assertTrue(boolean c, String msg) {
        if (!c) throw new AssertionError(msg);
    }
    static File write(File f, String text) throws Exception {
        f.getParentFile().mkdirs();
        Files.write(f.toPath(), text.getBytes(StandardCharsets.UTF_8));
        return f;
    }
    static String read(File f) throws Exception {
        return new String(Files.readAllBytes(f.toPath()),
                StandardCharsets.UTF_8);
    }
    static int perms(File f) throws Exception {
        Set<PosixFilePermission> ps =
                Files.getPosixFilePermissions(f.toPath());
        int v = 0;
        for (PosixFilePermission q : ps) v |= 1 << (8 - q.ordinal());
        return v;
    }
    static void deleteTree(File root) throws Exception {
        if (!root.exists()) return;
        try (Stream<Path> s = Files.walk(root.toPath())) {
            s.sorted(Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (Exception ignored) {}
            });
        }
    }
    static Sandbox.Options opt() {
        Sandbox.Options o = new Sandbox.Options();
        o.commit = true; o.timeoutMs = 10000;
        return o;
    }

    public static void main(String[] args) throws Exception {
        final File base = Files.createTempDirectory("v447").toFile();
        try {
            test("预存沙箱目录拒绝复用且不删哨兵", () -> {
                File ws = new File(base, "ws1");
                write(new File(ws, "a.txt"), "a\n");
                File pre = new File(ws, ".sandbox/sbX");
                write(new File(pre, "sentinel.txt"), "keep\n");
                Sandbox.Options o = opt(); o.id = "sbX";
                Sandbox.Result r = Sandbox.run(ws, new File(ws, ".sandbox"),
                        "echo x > b.txt", o);
                assertTrue(!r.executed && r.error.contains("拒绝复用"),
                        "拒绝复用 " + r.report);
                assertTrue(new File(pre, "sentinel.txt").isFile(),
                        "预存目录不得被删");
                assertTrue(!new File(ws, "b.txt").exists(), "未落盘");
            });
            test("复制期取消基线残缺不误报污染", () -> {
                File ws = new File(base, "ws2");
                write(new File(ws, "a.txt"), "a\n");
                write(new File(ws, "b.txt"), "b\n");
                Sandbox.Options o = opt();
                o.cancel = () -> true;
                Sandbox.Result r = Sandbox.run(ws, new File(ws, ".sandbox"),
                        "echo x > a.txt", o);
                assertTrue(!r.executed && r.cancelled, "取消未执行 " + r.report);
                assertTrue(r.originalChanged.isEmpty() && !r.originalChecked,
                        "基线残缺不下污染结论 " + r.report);
                assertTrue(r.report.contains("原区未校验")
                        && !r.report.contains("原区哈希已变化"),
                        "报告明示未校验 " + r.report);
                assertTrue("a\n".equals(read(new File(ws, "a.txt"))),
                        "原区未动");
            });
            test("元数据chmod+touch提交落盘", () -> {
                File ws = new File(base, "ws3");
                write(new File(ws, "a.txt"), "a\n");
                write(new File(ws, "sub/b.txt"), "b\n");
                Sandbox.Result r = Sandbox.run(ws, new File(ws, ".sandbox"),
                        "chmod 600 a.txt; touch -d @946684800 a.txt; "
                        + "chmod 700 sub; touch -d @946684800 sub",
                        opt());
                assertTrue(r.ok && r.committed && r.verified,
                        "元数据提交 " + r.report);
                assertTrue(perms(new File(ws, "a.txt")) == 0600,
                        "文件权限600实际" + Integer.toOctalString(
                                perms(new File(ws, "a.txt"))));
                assertTrue(new File(ws, "a.txt").lastModified()
                        == 946684800000L, "文件mtime落盘");
                assertTrue(perms(new File(ws, "sub")) == 0700,
                        "目录权限700");
                assertTrue(new File(ws, "sub").lastModified()
                        == 946684800000L, "目录mtime落盘");
            });
            test("后台子进程未确认拒绝提交", () -> {
                File ws = new File(base, "ws4");
                write(new File(ws, "a.txt"), "a\n");
                Sandbox.Result r = Sandbox.run(ws, new File(ws, ".sandbox"),
                        "(sleep 2; echo late > late.txt) & echo done",
                        opt());
                assertTrue(r.executed && !r.committed && !r.ok
                        && r.error.contains("后台子进程"),
                        "后台未确认拒绝 " + r.report);
                assertTrue(!new File(ws, "late.txt").exists(), "未提交");
                Thread.sleep(2500);
                // 钩子确认不了同样拒绝；确认得了正常提交
                File ws2 = new File(base, "ws4b");
                write(new File(ws2, "a.txt"), "a\n");
                Sandbox.Options o = opt();
                o.hook = new Sandbox.ProcessHook() {
                    public void onStart(Process p) {}
                    public void onEnd(Process p) {}
                    public boolean killAndConfirm(Process p) { return true; }
                    public boolean confirmTreeDead(Process p) { return false; }
                };
                Sandbox.Result r2 = Sandbox.run(ws2,
                        new File(ws2, ".sandbox"), "echo x > b.txt", o);
                assertTrue(!r2.committed && !new File(ws2, "b.txt").exists(),
                        "钩子未确认拒绝 " + r2.report);
                o.hook = new Sandbox.ProcessHook() {
                    public void onStart(Process p) {}
                    public void onEnd(Process p) {}
                    public boolean killAndConfirm(Process p) { return true; }
                    public boolean confirmTreeDead(Process p) { return true; }
                };
                Sandbox.Result r3 = Sandbox.run(ws2,
                        new File(ws2, ".sandbox"), "echo x > b.txt", o);
                assertTrue(r3.ok && r3.committed && r3.killedConfirmed
                        && new File(ws2, "b.txt").isFile(),
                        "钩子确认后提交 " + r3.report);
            });
            test("split坏dex重复类未核不假空", () -> {
                File ws = new File(base, "ws6");
                write(new File(ws, "classes.dex"), "not-a-dex");
                java.util.List<String> probs =
                        SplitMerge.duplicateClassProblems(ws);
                assertTrue(!probs.isEmpty()
                        && probs.toString().contains("未核"),
                        "坏dex应报未核 " + probs);
            });
            test("排除区未校验措辞不夸大", () -> {
                File ws = new File(base, "ws5");
                write(new File(ws, "a.txt"), "a\n");
                write(new File(ws, "out/keep.txt"), "keep\n");
                Sandbox.Result r = Sandbox.run(ws, new File(ws, ".sandbox"),
                        "echo x > b.txt", opt());
                assertTrue(r.ok && r.committed, "提交 " + r.report);
                assertTrue(r.report.contains("排除区未校验"),
                        "报告明示排除区未校验 " + r.report);
            });
        } finally {
            deleteTree(base);
        }
        System.out.println("V447JavaTest pass=" + pass + " fail=" + fail);
        if (fail > 0) System.exit(1);
    }
}

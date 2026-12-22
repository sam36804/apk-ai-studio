package com.lvmancang.apkaistudio;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.stream.Stream;

/** v4.4.4 第5阶段真沙箱：失败不污染/commit 复核/截断链接超限/边界。 */
public class V444JavaTest {
    static int pass = 0, fail = 0;
    interface Body { void run() throws Exception; }
    static void test(String name, Body b) {
        try { b.run(); pass++; System.out.println("PASS [v444] " + name); }
        catch (Throwable e) {
            fail++;
            System.out.println("FAIL [v444] " + name + " :: " + e);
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
    static void deleteTree(File root) throws Exception {
        if (!root.exists()) return;
        try (Stream<Path> s = Files.walk(root.toPath())) {
            s.sorted(Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (Exception ignored) {}
            });
        }
    }
    static Sandbox.Options opt(boolean commit, long timeoutMs) {
        Sandbox.Options o = new Sandbox.Options();
        o.commit = commit; o.timeoutMs = timeoutMs;
        return o;
    }

    public static void main(String[] args) throws Exception {
        final File base = Files.createTempDirectory("v444").toFile();
        try {
            test("失败/超时不污染原区哈希不变", () -> {
                File ws = new File(base, "ws1");
                write(new File(ws, "a.txt"), "orig-a\n");
                write(new File(ws, "sub/b.txt"), "orig-b\n");
                write(new File(ws, "out/keep.txt"), "keep\n");
                File root = new File(ws, ".sandbox");
                Sandbox.Result r = Sandbox.run(ws, root,
                        "echo hacked > a.txt; echo new > new.txt; exit 3",
                        opt(true, 10000));
                assertTrue(r.executed && r.exit == 3 && !r.committed,
                        "失败不提交 exit=" + r.exit + " " + r.report);
                assertTrue(r.originalUnchanged,
                        "原区哈希一致 " + r.originalChanged);
                assertTrue("orig-a\n".equals(read(new File(ws, "a.txt"))),
                        "a.txt 未被污染");
                assertTrue(!new File(ws, "new.txt").exists(), "new.txt 未落原区");
                assertTrue(!r.sandboxDir.exists(), "隔离区已清理");
                Sandbox.Result t = Sandbox.run(ws, root,
                        "echo hacked > a.txt; sleep 5", opt(true, 300));
                assertTrue(t.timeout && t.killedConfirmed && !t.committed,
                        "超时杀进程 " + t.report);
                assertTrue(t.originalUnchanged
                        && "orig-a\n".equals(read(new File(ws, "a.txt"))),
                        "超时原区未污染");
            });
            test("成功commit diff落盘复核与commit=false不落", () -> {
                File ws = new File(base, "ws2");
                write(new File(ws, "a.txt"), "orig-a\n");
                write(new File(ws, "sub/b.txt"), "orig-b\n");
                write(new File(ws, "out/keep.txt"), "keep\n");
                File root = new File(ws, ".sandbox");
                String cmd = "echo mod > a.txt; echo add > c.txt; "
                        + "rm sub/b.txt; mkdir newdir; echo d > newdir/d.txt; "
                        + "echo evil > out/evil.txt; pwd > pwd.txt; "
                        + "printf %s \"$HOME\" > home.txt; "
                        + "printf %s \"$TMPDIR\" > tmpdir.txt";
                Sandbox.Result dry = Sandbox.run(ws, root, cmd,
                        opt(false, 10000));
                assertTrue(dry.ok && !dry.committed && dry.originalUnchanged,
                        "dry-run 不落 " + dry.report);
                assertTrue(dry.diff.added.contains("c.txt")
                        && dry.diff.modified.contains("a.txt")
                        && dry.diff.deleted.contains("sub/b.txt")
                        && dry.diff.addedDirs.contains("newdir"),
                        "dry diff 齐全 " + dry.report);
                assertTrue(!new File(ws, "c.txt").exists()
                        && "orig-a\n".equals(read(new File(ws, "a.txt"))),
                        "dry 原区未变");
                Sandbox.Result r = Sandbox.run(ws, root, cmd, opt(true, 10000));
                assertTrue(r.ok && r.committed && r.verified,
                        "commit+复核 " + r.report);
                assertTrue("mod\n".equals(read(new File(ws, "a.txt"))), "修改落盘");
                assertTrue("add\n".equals(read(new File(ws, "c.txt"))), "新增落盘");
                assertTrue(!new File(ws, "sub/b.txt").exists(), "删除同步");
                assertTrue("d\n".equals(read(new File(ws, "newdir/d.txt"))),
                        "新增目录文件落盘");
                assertTrue(!new File(ws, "out/evil.txt").exists()
                        && "keep\n".equals(read(new File(ws, "out/keep.txt"))),
                        "排除区 out 不提交不污染");
                assertTrue(read(new File(ws, "pwd.txt")).contains("/.sandbox/")
                        && read(new File(ws, "pwd.txt")).trim().endsWith("/work"),
                        "cwd=隔离work: " + read(new File(ws, "pwd.txt")));
                assertTrue(read(new File(ws, "home.txt")).endsWith("/home")
                        && read(new File(ws, "tmpdir.txt")).endsWith("/tmp"),
                        "HOME/TMPDIR 指向隔离区");
            });
            test("输出截断+符号链接不跟随+超限拒绝", () -> {
                File ws = new File(base, "ws3");
                File outside = write(new File(base, "outside.txt"), "secret\n");
                write(new File(ws, "a.txt"), "a\n");
                write(new File(ws, "b.txt"), "b\n");
                Files.createSymbolicLink(new File(ws, "link.txt").toPath(),
                        outside.toPath());
                File root = new File(ws, ".sandbox");
                Sandbox.Options o = opt(true, 10000);
                o.limits.outputCapBytes = 1000;
                Sandbox.Result r = Sandbox.run(ws, root,
                        "ls; head -c 5000 /dev/zero | tr '\\0' 'y'", o);
                assertTrue(r.ok && r.truncated && r.stdout.length() <= 1000,
                        "输出截断明示 len=" + r.stdout.length() + " " + r.report);
                assertTrue(r.skippedSymlinks.toString().contains("link.txt"),
                        "链接记录 " + r.skippedSymlinks);
                assertTrue("secret\n".equals(read(outside)), "链接目标未被写穿");
                assertTrue(Files.isSymbolicLink(
                        new File(ws, "link.txt").toPath()), "原链接保留");
                Sandbox.Options small = opt(true, 10000);
                small.limits.maxFiles = 1;
                Sandbox.Result rej = Sandbox.run(ws, root, "echo x > c.txt",
                        small);
                assertTrue(!rej.executed && rej.error.contains("上限"),
                        "文件数超限拒绝不执行 " + rej.report);
                assertTrue(!new File(ws, "c.txt").exists(), "超限未落盘");
                Sandbox.Options chg = opt(true, 10000);
                chg.limits.maxChangeBytes = 10;
                Sandbox.Result big = Sandbox.run(ws, root,
                        "head -c 5000 /dev/zero > big.bin", chg);
                assertTrue(big.executed && !big.committed
                        && big.error.contains("改动字节")
                        && big.originalUnchanged
                        && !new File(ws, "big.bin").exists(),
                        "改动字节超限拒绝提交 " + big.report);
            });
            test("绝对路径写原区被哈希发现并拒绝提交", () -> {
                File ws = new File(base, "ws4");
                write(new File(ws, "a.txt"), "orig\n");
                String abs = new File(ws, "a.txt").getAbsolutePath();
                Sandbox.Result r = Sandbox.run(ws, new File(ws, ".sandbox"),
                        "echo evil > " + Sandbox.quoteShell(abs)
                                + "; echo ok > b2.txt",
                        opt(true, 10000));
                assertTrue(r.executed && r.exit == 0 && !r.committed && !r.ok,
                        "拒绝提交 " + r.report);
                assertTrue(r.originalChanged.contains("a.txt")
                        && r.error.contains("绝对路径"),
                        "变化清单明示 " + r.report);
                assertTrue(!new File(ws, "b2.txt").exists(),
                        "隔离改动未提交覆盖");
            });
            test("root包装引号与注入桥拦截", () -> {
                File work = new File(base, "rwork");
                File home = new File(base, "rhome");
                File tmp = new File(base, "rtmp");
                work.mkdirs(); home.mkdirs(); tmp.mkdirs();
                String wrapped = Sandbox.wrapRootCommand(
                        "pwd; printf %s \"$HOME\"; echo 'it'\\''s ok'",
                        work, home, tmp);
                Process p = new ProcessBuilder("sh", "-c", wrapped).start();
                java.io.ByteArrayOutputStream bos =
                        new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[4096]; int n;
                java.io.InputStream pin = p.getInputStream();
                while ((n = pin.read(buf)) > 0) bos.write(buf, 0, n);
                String out = new String(bos.toByteArray(),
                        StandardCharsets.UTF_8);
                assertTrue(p.waitFor() == 0 && out.contains("/rwork")
                        && out.contains("/rhome") && out.contains("it's ok"),
                        "wrap cwd/env/引号: " + out);
                assertTrue(!InjectGuard.bridgeBlockReason("inject",
                        "runShellSandboxed",
                        new String[]{"rm -rf x", "false", "60", "true"}, "/ws")
                        .isEmpty(), "注入模式沙箱桥写命令拦截");
                assertTrue(InjectGuard.bridgeBlockReason("inject",
                        "runShellSandboxed",
                        new String[]{"cat a.txt", "false", "60", "true"}, "/ws")
                        .isEmpty(), "注入模式沙箱桥只读放行");
            });
        } finally {
            deleteTree(base);
        }
        System.out.println("V444JavaTest pass=" + pass + " fail=" + fail);
        if (fail > 0) System.exit(1);
    }
}

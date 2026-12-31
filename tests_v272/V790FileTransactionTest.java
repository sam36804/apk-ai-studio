package com.lvmancang.apkaistudio;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

/** v7.9.0：多文件事务。崩溃用例启动真实子进程并在随机时刻强杀。 */
public class V790FileTransactionTest {
    interface Body { void run() throws Exception; }
    static final FileTransaction.Check ANY = (t, d) -> "";
    static int pass, fail;
    static File tmp, ws, journals;

    static void test(String name, Body b) throws Exception {
        tmp = Files.createTempDirectory("v790").toFile();
        ws = new File(tmp, "ws");
        journals = new File(tmp, "tx");
        ws.mkdirs();
        try {
            b.run();
            pass++;
            System.out.println("PASS [v790-tx] " + name);
        } catch (Throwable e) {
            fail++;
            System.out.println("FAIL [v790-tx] " + name + " :: " + e);
        } finally {
            Packer.deleteTree(tmp);
        }
    }

    static void ok(boolean c, String m) { if (!c) throw new AssertionError(m); }
    static File put(String n, String s) throws Exception {
        File f = new File(ws, n);
        Files.write(f.toPath(), s.getBytes("UTF-8"));
        return f;
    }
    static String get(File f) throws Exception { return new String(Files.readAllBytes(f.toPath()), "UTF-8"); }
    static FileTransaction.Change ch(File f, String s) throws Exception {
        return new FileTransaction.Change(f, s == null ? null : s.getBytes("UTF-8"), TaskRules.fingerprint(f));
    }
    static String error(Body b) {
        try { b.run(); } catch (Exception e) { return String.valueOf(e.getMessage()); }
        throw new AssertionError("应当失败");
    }
    static int leftovers(File d) {
        String[] n = d.list();
        return n == null ? 0 : n.length;
    }

    /** 子进程：反复把 40 个文件在全 A 与全 B 之间整体切换，直到被杀。 */
    static void child(String root) throws Exception {
        ws = new File(root, "ws");
        journals = new File(root, "tx");
        for (int round = 0; ; round++) {
            List<FileTransaction.Change> l = new ArrayList<>();
            for (int i = 0; i < 40; i++) l.add(ch(new File(ws, "f" + i), (round % 2 == 0 ? "B" : "A") + i));
            FileTransaction.apply(ws, journals, l, ANY);
            System.out.println("round");
        }
    }

    public static void main(String[] a) throws Exception {
        if (a.length == 2) { child(a[1]); return; }
        test("修改、新建、删除一起生效，结束后不留日志和临时文件", () -> {
            File x = put("x", "1"), y = new File(ws, "sub/y"), z = put("z", "3");
            FileTransaction.apply(ws, journals, Arrays.asList(ch(x, "11"), ch(y, "22"), ch(z, null)), ANY);
            ok(get(x).equals("11") && get(y).equals("22") && !z.exists(), "内容不对");
            ok(leftovers(journals) == 0 && ws.list().length == 2, Arrays.toString(ws.list()));
        });
        test("任一文件校验不通过，全部不改", () -> {
            File x = put("x", "1"), y = put("y", "2");
            String e = error(() -> FileTransaction.apply(ws, journals, Arrays.asList(ch(x, "11"), ch(y, "bad")),
                    (t, d) -> new String(d).equals("bad") ? "语法错" : ""));
            ok(e.contains("语法错") && get(x).equals("1") && get(y).equals("2") && leftovers(journals) == 0, e);
        });
        test("读取之后被别人改过：拒绝，不覆盖", () -> {
            File x = put("x", "1"), y = put("y", "2");
            FileTransaction.Change cy = ch(y, "22");
            put("y", "用户改的");
            String e = error(() -> FileTransaction.apply(ws, journals, Arrays.asList(ch(x, "11"), cy), ANY));
            ok(e.contains("改过") && get(x).equals("1") && get(y).equals("用户改的"), e);
        });
        test("替换到一半失败：已替换的文件还原", () -> {
            File x = put("x", "1"), blocker = put("dir", "普通文件");
            File y = new File(blocker, "y");
            String e = error(() -> FileTransaction.apply(ws, journals, Arrays.asList(ch(x, "11"), ch(y, "2")), ANY));
            ok(get(x).equals("1") && leftovers(journals) == 0, e);
        });
        test("工作区外、符号链接、重复目标、空列表都拒绝", () -> {
            File x = put("x", "1"), out = new File(tmp, "out");
            Files.write(out.toPath(), "o".getBytes());
            File ln = new File(ws, "ln");
            Files.createSymbolicLink(ln.toPath(), x.toPath());
            error(() -> FileTransaction.apply(ws, journals, Arrays.asList(ch(out, "2")), ANY));
            error(() -> FileTransaction.apply(ws, journals, Arrays.asList(ch(new File(ws, "../out"), "2")), ANY));
            error(() -> FileTransaction.apply(ws, journals, Arrays.asList(ch(ln, "2")), ANY));
            error(() -> FileTransaction.apply(ws, journals, Arrays.asList(ch(x, "2"), ch(x, "3")), ANY));
            error(() -> FileTransaction.apply(ws, journals, new ArrayList<>(), ANY));
            ok(get(x).equals("1") && get(out).equals("o"), "被改动");
        });
        test("子进程随机时刻被强杀 25 次：恢复后全部是旧内容或全部是新内容", () -> {
            for (int i = 0; i < 40; i++) put("f" + i, "A" + i);
            Random r = new Random(7);
            int restored = 0;
            for (int k = 0; k < 25; k++) {
                Process p = new ProcessBuilder(System.getProperty("java.home") + "/bin/java", "-cp",
                        System.getProperty("java.class.path"), V790FileTransactionTest.class.getName(), "child", tmp.getPath())
                        .redirectErrorStream(true).start();
                ok(p.getInputStream().read() == 'r', "子进程没有跑起来");
                Thread.sleep(r.nextInt(400)); // 一轮约 200 毫秒，覆盖准备与提交两个阶段
                p.destroyForcibly().waitFor();
                for (String s : FileTransaction.recover(journals)) {
                    ok(s.startsWith("已还原"), s);
                    restored++;
                }
                char first = get(new File(ws, "f0")).charAt(0);
                for (int i = 0; i < 40; i++) ok(get(new File(ws, "f" + i)).equals("" + first + i), "第 " + k + " 次 f" + i + " 不一致");
                ok(ws.list().length == 40 && leftovers(journals) == 0, "有残留 " + Arrays.toString(ws.list()));
            }
            ok(restored > 0, "没有一次杀在事务中间，用例没有测到恢复");
            System.out.println("  其中 " + restored + " 次杀在事务中间并完成还原");
        });
        test("恢复时发现文件被别人改过：不覆盖，保留备份并说明", () -> {
            File x = put("x", "用户改的"), d = new File(journals, "tx-1");
            d.mkdirs();
            Files.write(new File(d, "0.old").toPath(), "1".getBytes());
            Files.write(new File(d, "0.new").toPath(), "2".getBytes());
            Files.write(new File(d, "journal").toPath(), (x.getCanonicalPath() + "\t" + TaskRules.sha256("1".getBytes())
                    + "\t" + TaskRules.sha256("2".getBytes()) + "\nend\n").getBytes("UTF-8"));
            String s = FileTransaction.recover(journals).get(0);
            ok(s.contains("未还原") && get(x).equals("用户改的") && new File(d, "0.old").exists(), s);
        });
        System.out.println("V790TX " + pass + " PASS " + fail + " FAIL");
        System.exit(fail == 0 ? 0 : 1);
    }
}

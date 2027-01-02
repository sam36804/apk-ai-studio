package com.lvmancang.apkaistudio;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.zip.ZipFile;

/** v9.1.3 阶段5：文件事务故障注入 + 任务断点恢复判定 + 自主构建闭环本地验证。
 *  磁盘满用 /dev/full 真 ENOSPC（.tx-tmp/.bak.tmp/.restore-tmp 符号链接指向它，
 *  root/nobody 同样失败）；权限拒绝用只读目录（root 可绕过时断言一致性而非
 *  假装被拒）+ 临时路径被目录占用（EISDIR）；进程被杀的随机强杀在
 *  V790FileTransactionTest，本类补部分提交后 recover 与 journal 损坏隔离。
 *  真机安装/启动、TaskStore 真 SQLite 不在此冒充，报告标 BLOCKED。 */
public class V912RecoveryTest {
    static int pass;
    static final FileTransaction.Check ANY = (t, d) -> "";
    static void ok(boolean c, String m) {
        if (!c) throw new AssertionError(m);
        pass++; System.out.println("PASS [v912-recovery] " + m);
    }
    static File put(File ws, String n, String s) throws Exception {
        File f = new File(ws, n);
        if (f.getParentFile() != null) f.getParentFile().mkdirs();
        Files.write(f.toPath(), s.getBytes("UTF-8"));
        return f;
    }
    static String get(File f) throws Exception {
        return new String(Files.readAllBytes(f.toPath()), "UTF-8");
    }
    static FileTransaction.Change ch(File f, String s) throws Exception {
        return new FileTransaction.Change(f,
                s == null ? null : s.getBytes("UTF-8"),
                TaskRules.fingerprint(f));
    }
    static String error(Body b) {
        try { b.run(); } catch (Exception e) { return String.valueOf(e); }
        throw new AssertionError("应当失败");
    }
    interface Body { void run() throws Exception; }
    static int leftovers(File d) {
        String[] n = d.list();
        return n == null ? 0 : n.length;
    }
    static File[] wsJournals(File base, String name) throws Exception {
        File ws = new File(base, name + "/ws"), j = new File(base, name + "/tx");
        ws.mkdirs();
        return new File[]{ws, j};
    }

    public static void main(String[] a) throws Exception {
        File base = Files.createTempDirectory("v912rec").toFile();
        boolean devFull = new File("/dev/full").exists();
        ok(devFull, "/dev/full 可用（磁盘满真 ENOSPC 注入前提）");

        // ---- 1. 多文件一致：二进制/空文件/中文名/新建/删除一起生效 ----
        {
            File[] w = wsJournals(base, "multi");
            File x = put(w[0], "file name.bin", "old");
            File y = new File(w[0], "sub/empty.txt");
            File z = put(w[0], "del.txt", "gone");
            byte[] bin = new byte[4096];
            for (int i = 0; i < bin.length; i++) bin[i] = (byte) (i * 17);
            FileTransaction.apply(w[0], w[1], Arrays.asList(
                    new FileTransaction.Change(x, bin, TaskRules.fingerprint(x)),
                    ch(y, ""), ch(z, null)), ANY);
            ok(Arrays.equals(Files.readAllBytes(x.toPath()), bin)
                    && y.isFile() && y.length() == 0 && !z.exists()
                    && leftovers(w[1]) == 0,
                    "多文件事务一致（二进制/空/空格名/新建/删除）无日志残留");
        }

        // ---- 2. 磁盘满（ENOSPC）：第二文件临时写失败，第一文件回滚 ----
        {
            File[] w = wsJournals(base, "enospc");
            File x = put(w[0], "x", "1"), y = put(w[0], "y", "2");
            Files.createSymbolicLink(new File(w[0], "y.tx-tmp").toPath(),
                    Paths.get("/dev/full"));
            String e = error(() -> FileTransaction.apply(w[0], w[1],
                    Arrays.asList(ch(x, "11"), ch(y, "22")), ANY));
            ok(get(x).equals("1") && get(y).equals("2")
                    && leftovers(w[1]) == 0
                    && !Files.isSymbolicLink(new File(w[0], "y.tx-tmp").toPath()),
                    "磁盘满 ENOSPC 多文件回滚且无残留: " + e);
        }

        // ---- 3. 权限/占用：.tx-tmp 被目录占用（EISDIR）+ 只读目录 ----
        {
            File[] w = wsJournals(base, "eisdir");
            File x = put(w[0], "x", "1"), y = put(w[0], "y", "2");
            new File(w[0], "y.tx-tmp").mkdirs();
            error(() -> FileTransaction.apply(w[0], w[1],
                    Arrays.asList(ch(x, "11"), ch(y, "22")), ANY));
            ok(get(x).equals("1") && get(y).equals("2") && leftovers(w[1]) == 0,
                    "临时路径被占用写入被拒，第一文件已回滚");
        }
        {
            File[] w = wsJournals(base, "readonly");
            File sub = new File(w[0], "ro"); sub.mkdirs();
            File x = put(w[0], "ro/x", "1"), y = put(w[0], "y", "2");
            sub.setWritable(false, false);
            boolean failed = false;
            try {
                FileTransaction.apply(w[0], w[1],
                        Arrays.asList(ch(y, "22"), ch(x, "11")), ANY);
            } catch (Exception e) { failed = true; }
            sub.setWritable(true, false);
            // nobody: 权限拒绝 -> 全回滚；root: DAC 绕过 -> 全生效。
            // 两种身份都只许全旧或全新，不许半套。
            boolean allOld = get(x).equals("1") && get(y).equals("2");
            boolean allNew = get(x).equals("11") && get(y).equals("22");
            ok((failed && allOld) || (!failed && allNew),
                    "只读目录权限拒绝（root 绕过则全生效）不出现半套 failed=" + failed);
        }

        // ---- 4. 提交中外部修改：大文件写入期间改第二文件 -> 冲突回滚 ----
        {
            File[] w = wsJournals(base, "extmod");
            File big = put(w[0], "big", "old"), y = put(w[0], "y", "2");
            byte[] data = new byte[16 * 1024 * 1024];
            Arrays.fill(data, (byte) 'B');
            List<FileTransaction.Change> cs = Arrays.asList(
                    new FileTransaction.Change(big, data,
                            TaskRules.fingerprint(big)),
                    ch(y, "22"));
            Thread ext = new Thread(() -> {
                try {
                    File tmp = new File(w[0], "big.tx-tmp");
                    for (int i = 0; i < 5000 && !tmp.exists(); i++)
                        Thread.sleep(1);
                    Files.write(y.toPath(), "外部改的".getBytes("UTF-8"));
                } catch (Exception ignored) {}
            });
            ext.start();
            String e = error(() -> FileTransaction.apply(w[0], w[1], cs, ANY));
            ext.join(5000);
            // 外部改动文件不覆盖且标 NEEDS_RECOVERY 保留备份（不假装全还原）
            File[] txdirs = w[1].listFiles();
            ok(get(big).equals("old") && get(y).equals("外部改的")
                    && e.contains("NEEDS_RECOVERY")
                    && txdirs != null && txdirs.length == 1
                    && new File(txdirs[0], "NEEDS_RECOVERY").isFile(),
                    "提交中外部修改被发现，第一文件回滚、外部不覆盖、NEEDS_RECOVERY 保留: " + e);
        }

        // ---- 5. 进程被杀模拟：部分提交 + 临时残留 -> recover 全还原 ----
        {
            File[] w = wsJournals(base, "killed");
            File x = put(w[0], "x", "new1");          // 已替换
            File y = put(w[0], "y", "old2");          // 未替换
            put(w[0], "y.tx-tmp", "partial");         // 写入中断残留
            File d = new File(w[1], "tx-kill"); d.mkdirs();
            Files.write(new File(d, "0.old").toPath(), "old1".getBytes("UTF-8"));
            Files.write(new File(d, "0.new").toPath(), "new1".getBytes("UTF-8"));
            Files.write(new File(d, "1.old").toPath(), "old2".getBytes("UTF-8"));
            Files.write(new File(d, "1.new").toPath(), "new2".getBytes("UTF-8"));
            String j = x.getCanonicalPath() + "\t"
                    + TaskRules.sha256("old1".getBytes("UTF-8")) + "\t"
                    + TaskRules.sha256("new1".getBytes("UTF-8")) + "\n"
                    + y.getCanonicalPath() + "\t"
                    + TaskRules.sha256("old2".getBytes("UTF-8")) + "\t"
                    + TaskRules.sha256("new2".getBytes("UTF-8")) + "\nend\n";
            Files.write(new File(d, "journal").toPath(), j.getBytes("UTF-8"));
            List<String> r = FileTransaction.recover(w[1]);
            ok(r.size() == 1 && r.get(0).startsWith("已还原")
                    && get(x).equals("old1") && get(y).equals("old2")
                    && !new File(w[0], "y.tx-tmp").exists()
                    && leftovers(w[1]) == 0,
                    "部分提交+写入中断残留 recover 全还原");
        }

        // ---- 6. journal 损坏/截断：NEEDS_RECOVERY 保留且不拖垮其他事务 ----
        {
            File[] w = wsJournals(base, "badjournal");
            File x = put(w[0], "x", "new1"), y = put(w[0], "y", "keep");
            File bad = new File(w[1], "tx-bad"); bad.mkdirs();
            Files.write(new File(bad, "0.old").toPath(), "old".getBytes("UTF-8"));
            Files.write(new File(bad, "journal").toPath(),
                    (y.getCanonicalPath() + "\t截断").getBytes("UTF-8"));
            File good = new File(w[1], "tx-good"); good.mkdirs();
            Files.write(new File(good, "0.old").toPath(), "old1".getBytes("UTF-8"));
            Files.write(new File(good, "0.new").toPath(), "new1".getBytes("UTF-8"));
            Files.write(new File(good, "journal").toPath(),
                    (x.getCanonicalPath() + "\t"
                            + TaskRules.sha256("old1".getBytes("UTF-8")) + "\t"
                            + TaskRules.sha256("new1".getBytes("UTF-8"))
                            + "\nend\n").getBytes("UTF-8"));
            List<String> r = FileTransaction.recover(w[1]);
            ok(r.size() == 2 && r.toString().contains("NEEDS_RECOVERY")
                    && r.toString().contains("已还原")
                    && get(x).equals("old1") && get(y).equals("keep")
                    && new File(bad, "0.old").exists()
                    && new File(bad, "NEEDS_RECOVERY").isFile()
                    && !good.exists(),
                    "journal 截断标 NEEDS_RECOVERY 保留备份，其他事务照常恢复");
        }

        // ---- 7. 备份捕获磁盘满/空间预留/备份根不可用：fail-closed ----
        {
            File ws = new File(base, "bak/ws"); ws.mkdirs();
            File f = put(ws, "a.txt", "hello");
            File root = new File(base, "bak/transactions");
            File files = new File(root, "t1/txfull/files"); files.mkdirs();
            Files.createSymbolicLink(new File(files, "0.bak.tmp").toPath(),
                    Paths.get("/dev/full"));
            error(() -> FileBackupStore.capture(root, "t1", "txfull",
                    f.getAbsolutePath(), "write_file"));
            ok(FileBackupStore.list(root, "t1").isEmpty()
                    && !new File(files, "0.bak").exists()
                    && get(f).equals("hello"),
                    "备份捕获磁盘满 ENOSPC 无半记录、正文不留、源不变");
            long oldReserve = FileBackupStore.reserveBytes;
            FileBackupStore.reserveBytes = Long.MAX_VALUE / 2;
            String e;
            try {
                e = error(() -> FileBackupStore.capture(root, "t2", "txspace",
                        f.getAbsolutePath(), "write_file"));
            } finally { FileBackupStore.reserveBytes = oldReserve; }
            ok(e.contains("空间不足")
                    && FileBackupStore.list(root, "t2").isEmpty(),
                    "空间预留不足拒绝备份（改前 fail-closed）");
            File rootFile = put(base, "bak/rootfile", "notdir");
            error(() -> FileBackupStore.capture(rootFile, "t3", "tx",
                    f.getAbsolutePath(), "write_file"));
            ok(get(f).equals("hello"), "备份根不可用拒绝且源不变");
        }

        // ---- 8. 恢复写入磁盘满：目标不变、无残留、解除后可重试成功 ----
        {
            File ws = new File(base, "restore/ws"); ws.mkdirs();
            File f = put(ws, "a.txt", "before");
            File root = new File(base, "restore/transactions");
            FileBackupStore.capture(root, "t1", "tx1",
                    f.getAbsolutePath(), "write_file");
            put(ws, "a.txt", "after");
            FileBackupStore.mark(root, "t1", "tx1",
                    f.getAbsolutePath(), "committed");
            Files.createSymbolicLink(new File(ws, "a.txt.restore-tmp").toPath(),
                    Paths.get("/dev/full"));
            String msg = FileBackupStore.rollback(root, "t1", "tx1");
            ok(msg.contains("NEEDS_RECOVERY") && get(f).equals("after")
                    && !Files.isSymbolicLink(
                            new File(ws, "a.txt.restore-tmp").toPath()),
                    "恢复磁盘满目标不变、无 .restore-tmp 残留、标 NEEDS_RECOVERY");
            msg = FileBackupStore.rollback(root, "t1", "tx1");
            ok(msg.startsWith("已回滚") && get(f).equals("before"),
                    "解除磁盘满后重试回滚成功");
        }

        // ---- 9. 任务断点记录字段与恢复判定（纯逻辑层） ----
        {
            String ts = new String(Files.readAllBytes(Paths.get(
                    "app/src/com/lvmancang/apkaistudio/TaskStore.java")), "UTF-8");
            String lt = new String(Files.readAllBytes(
                    Paths.get("app/web/longtask.js")), "UTF-8");
            String v17 = new String(Files.readAllBytes(
                    Paths.get("app/web/v9017.js")), "UTF-8");
            ok(ts.contains("CREATE TABLE tasks") && ts.contains("goal")
                    && ts.contains("current_step") && ts.contains("error")
                    && ts.contains("CREATE TABLE checkpoints")
                    && ts.contains("CREATE TABLE artifacts")
                    && ts.contains("CREATE TABLE journal"),
                    "断点记录含任务/目标/当前步/失败原因/检查点/产物/日志表");
            ok(lt.contains("schemaVersion") || v17.contains("schemaVersion"),
                    "检查点带 schemaVersion 信封");
            ok(v17.contains("taskId") && v17.contains("boundary")
                    && v17.contains("workspace") && v17.contains("doneSteps")
                    && v17.contains("openSteps"),
                    "检查点信封含任务ID/阶段/工作区/已完成与未完成步骤");
            ok(ts.contains("recoverPlan") && ts.contains("unknownOps")
                    && ts.contains("workspaceExists")
                    && ts.contains("finishedOps"),
                    "恢复计划核工作区/未知操作/已完成计数");
            // 恢复判定矩阵：已生效复用、未生效重跑、不明先核查、只读重跑
            String before = TaskRules.sha256("a".getBytes("UTF-8"));
            String after = TaskRules.sha256("b".getBytes("UTF-8"));
            String other = TaskRules.sha256("c".getBytes("UTF-8"));
            ok(TaskRules.decide(false, false, before, after, after)
                    == TaskRules.Action.REUSE, "中断写已生效 REUSE 不重放");
            ok(TaskRules.decide(false, false, before, after, before)
                    == TaskRules.Action.RERUN, "中断写未生效 RERUN");
            ok(TaskRules.decide(false, false, before, after, other)
                    == TaskRules.Action.VERIFY, "中断写结果不明 VERIFY 先核查");
            ok(TaskRules.decide(false, true, "", "", "")
                    == TaskRules.Action.RERUN, "只读中断可重跑");
            ok(TaskRules.decideByState("PARTIAL", false, before, after, after)
                    == TaskRules.Action.VERIFY, "PARTIAL 不冒充完成，先 VERIFY");
            ok(!TaskRules.canMove(TaskRules.Status.CANCELLED,
                    TaskRules.Status.RUNNING)
                    && !TaskRules.canMove(TaskRules.Status.VERIFIED,
                            TaskRules.Status.RUNNING),
                    "取消/已验证终态不可续跑");
            ok(TaskRules.isActive(TaskRules.Status.RUNNING)
                    && TaskRules.migrate("???") == TaskRules.Status.NEEDS_RECOVERY
                    && TaskRules.migrate("SUCCEEDED") == TaskRules.Status.UNVERIFIED,
                    "活动态识别、未知状态 NEEDS_RECOVERY、旧成功降 UNVERIFIED");
        }

        // ---- 10. 自主构建闭环本地验证：改源码→构建失败→日志诊断→
        //         有限修复（事务）→再构建→产物校验 ----
        {
            File proj = new File(base, "loop/ws"); proj.mkdirs();
            put(proj, "Main.java",
                    "public class Main { public static void main(String[] a)"
                            + " { System.out.println(missing); } }\n");
            String javac = System.getProperty("java.home") + "/bin/javac";
            String[] r1 = run(javac, "-d", new File(proj, "out").getPath(),
                    new File(proj, "Main.java").getPath());
            ok(!"0".equals(r1[0]), "闭环首构建真实失败 exit=" + r1[0]);
            BuildLoop.Diagnosis d = BuildLoop.parseLog(
                    r1[1].replace("Main.java:", "Main.java:"), Integer.parseInt(r1[0]));
            ok("FAIL".equals(d.verdict) && !d.errors.isEmpty()
                    && d.errors.stream().anyMatch(e2 -> e2[0].endsWith("Main.java")),
                    "构建日志诊断定位文件/行: " + Arrays.toString(d.errors.get(0)));
            String decision = BuildLoop.repairDecision(0, 3, 0,
                    Collections.singletonList("Main.java"), 5, d);
            ok(decision.startsWith("repair"), "有限修复判定允许（轮数/范围/非敏感）");
            ok(BuildLoop.repairDecision(3, 3, 0,
                    Collections.singletonList("Main.java"), 5, d)
                    .startsWith("stop_human"), "修复轮数用尽停下人工");
            // 修复经文件事务落盘（改前指纹校验+可回滚）
            File src = new File(proj, "Main.java");
            FileTransaction.apply(proj, new File(base, "loop/tx"),
                    Collections.singletonList(ch(src,
                            "public class Main { public static void main(String[] a)"
                                    + " { System.out.println(\"ok\"); } }\n")), ANY);
            String[] r2 = run(javac, "-d", new File(proj, "out").getPath(),
                    src.getPath());
            File cls = new File(proj, "out/Main.class");
            ok("0".equals(r2[0]) && cls.isFile() && cls.length() > 100,
                    "修复后再构建成功且产物存在大小合理");
            String[] r3 = run(System.getProperty("java.home") + "/bin/java",
                    "-cp", new File(proj, "out").getPath(), "Main");
            ok("0".equals(r3[0]) && r3[1].contains("ok"),
                    "构建产物可运行冒烟（本地 JVM，非真机）");
        }

        // ---- 11. 产物 APK 校验：可解析/结构/大小（包名版本签名由
        //         build.sh aapt2+apksigner VERIFY_OK 另行记录） ----
        {
            String fixture = System.getenv("FIXTURE_APK");
            File apk = fixture != null && !fixture.isEmpty()
                    ? new File(fixture)
                    : new File("output/APK_AI工坊_v10.0.0.apk");
            ok(apk.isFile() && apk.length() > 1024 * 1024,
                    "夹具 APK 存在且大小合理 " + apk.length());
            ZipFile z = new ZipFile(apk);
            boolean manifest = z.getEntry("AndroidManifest.xml") != null;
            boolean dex = z.getEntry("classes.dex") != null;
            boolean personal = z.getEntry("assets/personal_prompt.txt") != null;
            z.close();
            ok(manifest && dex, "APK 可解析含 Manifest 与 classes.dex");
            ok(!personal, "公开版夹具不含 personal_prompt 资产");
            ok(TaskRules.fingerprint(apk).matches("[0-9a-f]{64}"),
                    "APK SHA-256 可计算（值见 release_manifest）");
        }

        Packer.deleteTree(base);
        System.out.println("V912_RECOVERY_PASS " + pass);
    }

    static String[] run(String... cmd) throws Exception {
        // cwd 必须离开工程根：根目录有历史乱码文件名，javac 扫 classpath
        // '.' 时在非 UTF-8 locale 下会报 unnamed package 假错误
        ProcessBuilder pb = new ProcessBuilder(cmd).redirectErrorStream(true);
        pb.directory(Files.createTempDirectory("v912loop").toFile());
        pb.environment().put("LANG", "C.UTF-8");
        pb.environment().put("LC_ALL", "C.UTF-8");
        Process p = pb.start();
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        InputStream in = p.getInputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        int exit = p.waitFor();
        return new String[]{String.valueOf(exit), bos.toString("UTF-8")};
    }
}

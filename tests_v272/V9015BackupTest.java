package com.lvmancang.apkaistudio;

import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;

/** v9.0.15 Java 文件级备份：小/中/大/多文件、冲突、损坏、清理、恢复。 */
public class V9015BackupTest {
    static int pass;
    static void ok(boolean c, String m) {
        if (!c) throw new AssertionError(m);
        pass++; System.out.println("PASS [v9015] " + m);
    }
    static void write(File f, byte[] d) throws Exception {
        f.getParentFile().mkdirs(); Files.write(f.toPath(), d);
    }
    static byte[] bytes(int n, int seed) {
        byte[] d = new byte[n];
        for (int i = 0; i < n; i++) d[i] = (byte) ((i * 31 + seed) & 0xff);
        return d;
    }
    public static void main(String[] a) throws Exception {
        File base = Files.createTempDirectory("v9015").toFile();
        File root = new File(base, "transactions");
        File ws = new File(base, "ws"); ws.mkdirs();

        // 小文件 修改回滚
        File f1 = new File(ws, "a.txt"); write(f1, "hello".getBytes("UTF-8"));
        FileBackupStore.Rec r = FileBackupStore.capture(root, "t1", "tx1",
                f1.getAbsolutePath(), "write_file");
        ok(r.exists && r.sha256.length() == 64 && r.size == 5, "小文件捕获哈希大小");
        ok(new File(root, "t1/tx1/files/0.bak").isFile(), "正文在 transactions 目录");
        write(f1, "changed".getBytes("UTF-8"));
        FileBackupStore.mark(root, "t1", "tx1", f1.getAbsolutePath(), "committed");
        String msg = FileBackupStore.rollback(root, "t1", "tx1");
        ok(msg.startsWith("已回滚") && "hello".equals(
                new String(Files.readAllBytes(f1.toPath()), "UTF-8")), "修改回滚恢复旧内容");

        // 新建文件回滚删除
        File f2 = new File(ws, "new.txt");
        r = FileBackupStore.capture(root, "t1", "tx2", f2.getAbsolutePath(), "write_file");
        ok(!r.exists && "absent".equals(r.type), "新建 absent 不伪造哈希");
        write(f2, "x".getBytes("UTF-8"));
        FileBackupStore.mark(root, "t1", "tx2", f2.getAbsolutePath(), "committed");
        FileBackupStore.rollback(root, "t1", "tx2");
        ok(!f2.exists(), "新建回滚删除");

        // 删除回滚恢复
        FileBackupStore.capture(root, "t1", "tx3", f1.getAbsolutePath(), "delete_file");
        f1.delete();
        FileBackupStore.mark(root, "t1", "tx3", f1.getAbsolutePath(), "committed");
        FileBackupStore.rollback(root, "t1", "tx3");
        ok(f1.isFile() && "hello".equals(
                new String(Files.readAllBytes(f1.toPath()), "UTF-8")), "删除回滚恢复");

        // 大文件流式（8MB 二进制）
        File big = new File(ws, "big.bin"); write(big, bytes(8 * 1024 * 1024, 7));
        r = FileBackupStore.capture(root, "t2", "txbig", big.getAbsolutePath(), "copy_file");
        ok(r.size == 8L * 1024 * 1024, "大文件捕获");
        write(big, bytes(1024, 9));
        FileBackupStore.mark(root, "t2", "txbig", big.getAbsolutePath(), "committed");
        FileBackupStore.rollback(root, "t2", "txbig");
        ok(Arrays.equals(Files.readAllBytes(big.toPath()),
                bytes(8 * 1024 * 1024, 7)), "大文件回滚字节一致");

        // 多文件同事务 + 目录
        File d = new File(ws, "dir/sub"); d.mkdirs();
        write(new File(d, "x.txt"), "dx".getBytes("UTF-8"));
        write(new File(ws, "dir/y.txt"), "dy".getBytes("UTF-8"));
        FileBackupStore.capture(root, "t3", "txm",
                new File(ws, "dir").getAbsolutePath(), "move_file");
        FileBackupStore.capture(root, "t3", "txm", f1.getAbsolutePath(), "write_file");
        write(new File(d, "x.txt"), "tamper".getBytes("UTF-8"));
        write(f1, "tamper".getBytes("UTF-8"));
        FileBackupStore.mark(root, "t3", "txm",
                new File(ws, "dir").getAbsolutePath(), "committed");
        FileBackupStore.mark(root, "t3", "txm", f1.getAbsolutePath(), "committed");
        FileBackupStore.rollback(root, "t3", "txm");
        ok("dx".equals(new String(Files.readAllBytes(
                new File(d, "x.txt").toPath()), "UTF-8"))
                && "hello".equals(new String(Files.readAllBytes(
                f1.toPath()), "UTF-8")), "多文件+目录回滚");

        // 外部修改冲突拒绝覆盖
        FileBackupStore.capture(root, "t4", "txc", f1.getAbsolutePath(), "write_file");
        write(f1, "mine".getBytes("UTF-8"));
        FileBackupStore.mark(root, "t4", "txc", f1.getAbsolutePath(), "committed");
        write(f1, "external".getBytes("UTF-8"));
        msg = FileBackupStore.rollback(root, "t4", "txc");
        ok(msg.contains("NEEDS_RECOVERY") && "external".equals(
                new String(Files.readAllBytes(f1.toPath()), "UTF-8")),
                "冲突拒绝静默覆盖");
        ok(FileBackupStore.list(root, "t4").get(0).state
                .equals("needs_recovery"), "冲突标 needs_recovery");

        // 备份损坏拒绝
        write(f1, "hello".getBytes("UTF-8"));
        FileBackupStore.capture(root, "t5", "txd", f1.getAbsolutePath(), "write_file");
        write(f1, "changed".getBytes("UTF-8"));
        FileBackupStore.mark(root, "t5", "txd", f1.getAbsolutePath(), "committed");
        write(new File(root, "t5/txd/files/0.bak"), "corrupt".getBytes("UTF-8"));
        msg = FileBackupStore.rollback(root, "t5", "txd");
        ok(msg.contains("NEEDS_RECOVERY") && "changed".equals(
                new String(Files.readAllBytes(f1.toPath()), "UTF-8")),
                "备份损坏拒绝回滚");

        // 标识穿越/相对路径/备份区内拒绝
        boolean threw = false;
        try { FileBackupStore.capture(root, "../evil", "tx", f1.getAbsolutePath(), "w"); }
        catch (Exception e) { threw = true; }
        ok(threw, "taskId 穿越拒绝");
        threw = false;
        try { FileBackupStore.capture(root, "t", "tx", "relative.txt", "w"); }
        catch (Exception e) { threw = true; }
        ok(threw, "相对路径拒绝");
        threw = false;
        try { FileBackupStore.capture(root, "t", "tx",
                new File(root, "t1/tx1/meta.tsv").getAbsolutePath(), "w"); }
        catch (Exception e) { threw = true; }
        ok(threw, "备份区内目标拒绝");

        // 容量上限 fail-closed
        long oldCap = FileBackupStore.capBytes;
        FileBackupStore.capBytes = FileBackupStore.totalBytes(root) + 10;
        threw = false;
        try { FileBackupStore.capture(root, "t6", "txcap",
                big.getAbsolutePath(), "copy_file"); }
        catch (Exception e) { threw = e.getMessage().contains("容量"); }
        FileBackupStore.capBytes = oldCap;
        ok(threw, "超容量拒绝且无记录");
        ok(FileBackupStore.list(root, "t6").isEmpty(), "超容量不留半记录");

        // 清理：终态超期删，needs_recovery/KEEP 不删
        FileBackupStore.capture(root, "t7", "txold", f1.getAbsolutePath(), "write_file");
        FileBackupStore.mark(root, "t7", "txold", f1.getAbsolutePath(), "committed");
        FileBackupStore.capture(root, "t7", "txkeep", f1.getAbsolutePath(), "write_file");
        FileBackupStore.mark(root, "t7", "txkeep", f1.getAbsolutePath(), "committed");
        FileBackupStore.setKeep(root, "t7", "txkeep", true);
        long future = System.currentTimeMillis() + 30L * 24 * 3600 * 1000;
        String cm = FileBackupStore.cleanup(root,
                FileBackupStore.retentionMillis, oldCap, future);
        ok(!new File(root, "t7/txold").exists()
                && new File(root, "t7/txkeep").exists()
                && new File(root, "t4/txc").exists(), "清理只删终态超期非KEEP: " + cm);
        ok(new File(root, "audit.log").isFile(), "清理审计落盘");

        // 重启恢复：中断回滚 journal 标 needs_recovery + 临时残留清
        FileBackupStore.capture(root, "t8", "txr", f1.getAbsolutePath(), "write_file");
        File txr = new File(root, "t8/txr");
        Files.write(new File(txr, "rollback.journal").toPath(),
                ("begin\t1\n").getBytes("UTF-8"));
        write(new File(txr, "files/9.bak.tmp"), "tmp".getBytes("UTF-8"));
        String rm = FileBackupStore.recover(root);
        ok(rm.contains("interruptedRollback=1")
                && !new File(txr, "files/9.bak.tmp").exists()
                && FileBackupStore.list(root, "t8").get(0).state
                        .equals("needs_recovery"), "重启恢复中断回滚: " + rm);

        // 重启后查询：list 不含正文、状态可查
        ok(FileBackupStore.list(root, "").size() >= 3
                && FileBackupStore.status(root).contains("capBytes="),
                "重启后可查询事务与容量状态");

        // 符号链接捕获/恢复
        File link = new File(ws, "link.txt");
        Files.createSymbolicLink(link.toPath(), f1.toPath());
        r = FileBackupStore.capture(root, "t9", "txl",
                link.getAbsolutePath(), "delete_file");
        ok("link".equals(r.type) && r.linkTarget.contains("a.txt"), "链接捕获目标");
        link.delete();
        FileBackupStore.mark(root, "t9", "txl", link.getAbsolutePath(), "committed");
        FileBackupStore.rollback(root, "t9", "txl");
        ok(Files.isSymbolicLink(link.toPath()), "链接回滚恢复");

        System.out.println("V9015_JAVA_PASS " + pass);
    }
}

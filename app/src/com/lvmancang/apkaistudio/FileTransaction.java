package com.lvmancang.apkaistudio;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 多文件修改事务：先备份和暂存，再逐个替换；中途失败或进程被杀都能整体还原。
 * 日志目录放在工作区外，每个事务一个子目录，正常结束后删除。
 */
final class FileTransaction {
    static final class Change {
        final File target;
        /** 新内容；null 表示删除。 */
        final byte[] data;
        /** 调用方读到的内容指纹，用来发现期间的外部改动。 */
        final String before;

        Change(File target, byte[] data, String before) {
            this.target = target;
            this.data = data;
            this.before = before;
        }
    }

    interface Check {
        /** 返回空串表示通过，否则为不通过的原因。 */
        String problem(File target, byte[] data) throws Exception;
    }

    private static final String JOURNAL = "journal";
    private final File dir;
    private final List<String[]> items = new ArrayList<String[]>();

    private FileTransaction(File dir) {
        this.dir = dir;
    }

    /** 全部成功才返回；抛错时所有文件保持或恢复原样。 */
    static void apply(File root, File journals, List<Change> changes, Check check)
            throws Exception {
        if (changes.isEmpty()) throw new IOException("没有要修改的文件");
        Set<String> seen = new HashSet<String>();
        String base = root.getCanonicalPath() + File.separator;
        for (Change c : changes) {
            String path = c.target.getCanonicalPath();
            if (!path.startsWith(base)) throw new IOException("路径在工作区外：" + c.target);
            if (Files.isSymbolicLink(c.target.toPath()))
                throw new IOException("目标是符号链接：" + c.target);
            if (path.indexOf('\n') >= 0 || path.indexOf('\t') >= 0)
                throw new IOException("路径含换行或制表符：" + c.target);
            if (!seen.add(path)) throw new IOException("同一文件出现多次：" + c.target);
            requireUnchanged(c.target, c.before);
            String bad = c.data == null ? "" : check.problem(c.target, c.data);
            if (!bad.isEmpty()) throw new IOException(c.target.getName() + " 校验不通过：" + bad);
        }
        Files.createDirectories(journals.toPath());
        FileTransaction tx = new FileTransaction(
                Files.createTempDirectory(journals.toPath(), "tx-").toFile());
        try {
            tx.prepare(changes);
            tx.commit();
        } catch (Exception e) {
            String left;
            try { left = tx.rollback(); }
            catch (Exception rb) {
                // 回滚自身失败不能掩盖原故障：两条都报，备份目录保留待核查
                throw new IOException(e.getMessage()
                        + "；NEEDS_RECOVERY 回滚失败，备份在 " + tx.dir
                        + "：" + rb.getMessage(), e);
            }
            if (!left.isEmpty())
                throw new IOException(e.getMessage() + "；" + left, e);
            throw e;
        }
        tx.close();
    }

    private void prepare(List<Change> changes) throws Exception {
        StringBuilder j = new StringBuilder();
        for (int i = 0; i < changes.size(); i++) {
            Change c = changes.get(i);
            if (!c.before.equals(TaskRules.ABSENT)) {
                write(new File(dir, i + ".old"), Files.readAllBytes(c.target.toPath()));
                requireUnchanged(new File(dir, i + ".old"), c.before);
            }
            if (c.data != null) write(new File(dir, i + ".new"), c.data);
            String after = c.data == null ? TaskRules.ABSENT : TaskRules.sha256(c.data);
            String[] it = {c.target.getCanonicalPath(), c.before, after};
            items.add(it);
            j.append(it[0]).append('\t').append(it[1]).append('\t').append(it[2]).append('\n');
        }
        // 日志最后落盘：没有完整日志就说明还没有动过任何目标文件
        File tmp = new File(dir, JOURNAL + ".tmp");
        write(tmp, (j + "end\n").getBytes("UTF-8"));
        move(tmp, new File(dir, JOURNAL));
    }

    private void commit() throws Exception {
        for (int i = 0; i < items.size(); i++) {
            if (Thread.interrupted()) throw new InterruptedException("已取消");
            String[] it = items.get(i);
            File target = new File(it[0]);
            requireUnchanged(target, it[1]);
            put(i, ".new", target, it[2]);
        }
    }

    /** 还原已替换的文件；返回无法还原的说明，全部还原返回空串。 */
    private String rollback() throws IOException {
        boolean interrupted = Thread.interrupted();
        List<String> conflict = new ArrayList<String>();
        for (int i = items.size() - 1; i >= 0; i--) {
            String[] it = items.get(i);
            File target = new File(it[0]);
            new File(it[0] + ".tx-tmp").delete();
            String now = TaskRules.fingerprint(target);
            if (now.equals(it[1])) continue;
            // 既不是原内容也不是新内容，说明被别人改过，不覆盖
            if (!now.equals(it[2])) conflict.add(it[0]);
            else put(i, ".old", target, it[1]);
        }
        if (interrupted) Thread.currentThread().interrupt();
        if (!conflict.isEmpty()) {
            // 9.0.14 冲突不只是消息串：落 NEEDS_RECOVERY 标记供核查/审计
            try { write(new File(dir, "NEEDS_RECOVERY"),
                    ("state=NEEDS_RECOVERY\nconflict=" + conflict + "\n")
                            .getBytes("UTF-8")); } catch (Exception ignored) {}
            return "NEEDS_RECOVERY 以下文件期间被其他操作改过，未还原，备份在 "
                    + dir + "：" + conflict;
        }
        close();
        return "";
    }

    private void put(int i, String kind, File target, String want) throws IOException {
        if (want.equals(TaskRules.ABSENT)) {
            Files.deleteIfExists(target.toPath());
        } else {
            File parent = target.getParentFile();
            Files.createDirectories(parent.toPath());
            File tmp = new File(parent, target.getName() + ".tx-tmp");
            write(tmp, Files.readAllBytes(new File(dir, i + kind).toPath()));
            move(tmp, target);
        }
        if (!want.equals(TaskRules.fingerprint(target)))
            throw new IOException("写入后复读不一致：" + target);
    }

    private void close() {
        // 先删日志：删到一半被杀时，剩下的目录会被当作未开始的事务清掉
        new File(dir, JOURNAL).delete();
        File[] fs = dir.listFiles();
        if (fs != null) for (File f : fs) f.delete();
        dir.delete();
    }

    /** 启动时处理上次中断的事务，返回每个事务的处理结果。 */
    static List<String> recover(File journals) throws IOException {
        List<String> out = new ArrayList<String>();
        File[] dirs = journals.listFiles();
        if (dirs == null) return out;
        for (File d : dirs) {
            FileTransaction tx = new FileTransaction(d);
            File j = new File(d, JOURNAL);
            if (!j.isFile()) {
                tx.close();
                continue;
            }
            // 9.1.3 阶段5：journal 损坏/截断（无 end、字段不全、指纹畸形）
            // 不盲目回滚、不删备份，标 NEEDS_RECOVERY 保留现场，且不拖垮
            // 其他事务的恢复（单事务隔离）。
            String bad = null;
            try {
                String[] lines = new String(Files.readAllBytes(j.toPath()),
                        "UTF-8").split("\n");
                if (lines.length == 0
                        || !"end".equals(lines[lines.length - 1]))
                    bad = "journal 无 end 标记（疑截断）";
                else for (int i = 0; i < lines.length - 1 && bad == null; i++) {
                    String[] c = lines[i].split("\t", -1);
                    if (c.length != 3 || c[0].isEmpty()
                            || !fpOk(c[1]) || !fpOk(c[2]))
                        bad = "journal 第 " + (i + 1) + " 行畸形";
                    else tx.items.add(c);
                }
                if (bad == null && tx.items.isEmpty()) bad = "journal 为空";
            } catch (Exception e) { bad = "journal 读取失败：" + e.getMessage(); }
            if (bad != null) {
                try { write(new File(d, "NEEDS_RECOVERY"),
                        ("state=NEEDS_RECOVERY\nreason=" + bad + "\n")
                                .getBytes("UTF-8")); } catch (Exception ignored) {}
                out.add("NEEDS_RECOVERY " + bad + "，未盲目回滚，备份保留在 " + d);
                continue;
            }
            try {
                String left = tx.rollback();
                out.add(left.isEmpty()
                        ? "已还原 " + tx.items.size() + " 个文件" : left);
            } catch (Exception e) {
                out.add("NEEDS_RECOVERY 回滚失败，备份保留在 " + d
                        + "：" + e.getMessage());
            }
        }
        return out;
    }

    private static boolean fpOk(String fp) {
        return TaskRules.ABSENT.equals(fp)
                || (fp != null && fp.matches("[0-9a-f]{64}"));
    }

    private static void requireUnchanged(File f, String before) throws IOException {
        if (!before.equals(TaskRules.fingerprint(f)))
            throw new IOException("文件在读取之后被改过，未修改：" + f);
    }

    private static void write(File f, byte[] data) throws IOException {
        FileOutputStream o = new FileOutputStream(f);
        try {
            o.write(data);
            o.getFD().sync();
        } finally {
            o.close();
        }
    }

    private static void move(File from, File to) throws IOException {
        Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING);
    }
}

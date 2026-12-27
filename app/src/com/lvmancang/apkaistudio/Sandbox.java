package com.lvmancang.apkaistudio;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;

/**
 * 真沙箱纯逻辑（无 Android 依赖，桌面可测，v4.4.4 第5阶段）。
 *
 * 做法：把原工作区复制到 sandboxRoot/&lt;id&gt;/work（排除顶层 out/、
 * .snapshots/、.sandbox/；符号链接不跟随、不复制、只记录，特殊文件
 * 同样只记录），命令在隔离 work 里跑（cwd=work，HOME/TMPDIR/PWD 指向
 * 隔离区），成功且 commit 时算 diff（新增/修改/删除）逐文件 tmp+rename
 * 原子提交回原区、删除同步，提交后逐文件哈希复核原区 == 隔离区期望；
 * 提交中途失败或复核不符用提交前备份回滚并明示。失败/超时/取消丢弃
 * 隔离区，并逐文件哈希校验原区前后一致后报告；commit=false 成功也只
 * 报告 diff 不落原区。
 *
 * 诚实边界（个人自用，不做权限硬化）：这不是系统级隔离。命令用绝对
 * 路径写隔离区外（包括原工作区绝对路径、/sdcard 其它位置、root 写
 * /data 等）不在保护内；本类能做的是事后哈希发现原工作区被改并明示
 * 清单、拒绝再提交覆盖，恢复靠调用方的快照。root 命令仍可跑（调用方
 * 传 su argv），只是默认 cwd/env 在隔离副本里。排除区 out/ 等的改动
 * 不提交。隔离区里新建符号链接/特殊文件拒绝提交（不跟随、不落原区）。
 * 后台确认同样有边界：命令主动清/改 env 标记（unset/env -i/改
 * APK_SANDBOX_WORK）后 setsid 逃逸、非 root 命令内 su 提权派生的
 * 后台（调用方 workingSu 未知时同 uid 扫描测不到）都可能测不到；
 * 提交复核只保证复核时刻的结论，不保证复核后逃逸进程不再写。
 * finish 报告每次都明示这条边界（生产路径可见）。
 */
public final class Sandbox {
    private Sandbox() {}

    /** 顶层排除目录（只排除工作区顶层同名项，嵌套同名照常复制）。 */
    public static final String[] EXCLUDED_TOP = {"out", ".snapshots", ".sandbox"};

    public static final class Limits {
        public long maxFiles = 30000;
        public long maxBytes = 2L * 1024 * 1024 * 1024;
        public long maxChangeBytes = 512L * 1024 * 1024;
        /** stdout/stderr 各自保存上限（字节），超出继续泵读丢弃并明示截断。 */
        public int outputCapBytes = 1000000;
    }

    public interface CancelCheck { boolean cancelled(); }

    /** 进程钩子：MainActivity 用它登记 runningProcs 并走进程树确认终止。 */
    public interface ProcessHook {
        void onStart(Process p);
        void onEnd(Process p);
        /** 超时/取消时杀进程（树）并确认；返回 true 表示已确认终止。 */
        boolean killAndConfirm(Process p);
        /** 主进程已正常退出后确认无后台子进程存活（有存活须杀组并确认）；
         *  返回 false 表示未确认，沙箱拒绝提交。默认未确认不假报。 */
        default boolean confirmTreeDead(Process p) { return false; }
    }

    public static final class Options {
        public String id = null;
        /** 完整 argv；null 时用 sh -c cmd。root 时调用方传 su argv。 */
        public String[] argv = null;
        public boolean commit = true;
        public long timeoutMs = 60000;
        public Limits limits = new Limits();
        public CancelCheck cancel = null;
        public ProcessHook hook = null;
        public boolean keepSandbox = false;
    }

    public static final class Diff {
        public final List<String> added = new ArrayList<String>();
        public final List<String> modified = new ArrayList<String>();
        public final List<String> deleted = new ArrayList<String>();
        public final List<String> addedDirs = new ArrayList<String>();
        public final List<String> deletedDirs = new ArrayList<String>();
        public final List<String> modifiedDirs = new ArrayList<String>();
        public long changeBytes = 0;
        public boolean isEmpty() {
            return added.isEmpty() && modified.isEmpty() && deleted.isEmpty()
                    && addedDirs.isEmpty() && deletedDirs.isEmpty()
                    && modifiedDirs.isEmpty();
        }
    }

    public static final class Result {
        public boolean ok = false;
        /** 部分成功：如已提交但隔离区清理残留。partial 时 ok=false，
         *  但 committed 保持真值，调用方不得把已提交报成未提交。 */
        public boolean partial = false;
        /** finish 清理隔离区失败（残留路径见 cleanupResidue）。 */
        public boolean cleanupFailed = false;
        public final List<String> cleanupResidue = new ArrayList<String>();
        public boolean executed = false;
        public boolean committed = false;
        public boolean rolledBack = false;
        public boolean timeout = false;
        public boolean cancelled = false;
        public boolean killedConfirmed = false;
        public boolean truncated = false;
        public boolean originalUnchanged = false;
        /** 原区是否真做过哈希校验（基线残缺/未校验时 false，报告不下结论）。 */
        public boolean originalChecked = false;
        public boolean verified = false;
        /** 沙箱目录是否本次创建（预存目录拒绝复用时不得删除）。 */
        public boolean sandboxOwned = false;
        /** 回滚失败时保留沙箱（含 backup 恢复副本），finish 不得清理。 */
        public boolean sandboxPreserved = false;
        public int exit = -1;
        public String stdout = "";
        public String stderr = "";
        public String error = "";
        public String report = "";
        public Diff diff = new Diff();
        public final List<String> skippedSymlinks = new ArrayList<String>();
        public final List<String> skippedSpecial = new ArrayList<String>();
        public final List<String> originalChanged = new ArrayList<String>();
        /** 后台未确认的具体原因（trap/env/泵/钩子），报告与飞行记录用。 */
        public String bgReason = "";
        public long copiedFiles = 0;
        public long copiedBytes = 0;
        public File sandboxDir = null;
        public File workDir = null;
    }

    // ---------- manifest ----------
    private static final int K_FILE = 1, K_DIR = 2, K_LINK = 3, K_SPECIAL = 4;
    private static final class Entry {
        int kind; String hash = ""; long size = 0; boolean exec = false;
        String target = "";
        long mtime = 0; int perms = -1; // POSIX 权限位 0..0777，-1 未知
        Entry copy() {
            Entry e = new Entry();
            e.kind = kind; e.hash = hash; e.size = size; e.exec = exec;
            e.target = target; e.mtime = mtime; e.perms = perms; return e;
        }
        boolean sameContent(Entry o) {
            return o != null && kind == o.kind && size == o.size
                    && hash.equals(o.hash) && target.equals(o.target);
        }
        boolean sameMeta(Entry o) {
            if (o == null) return false;
            if (mtime != o.mtime) return false;
            return perms < 0 || o.perms < 0 || perms == o.perms;
        }
    }
    private static final class Manifest {
        final TreeMap<String, Entry> entries = new TreeMap<String, Entry>();
        long files = 0, bytes = 0;
        final List<String> excludedPresent = new ArrayList<String>();
    }
    private static final class LimitException extends Exception {
        LimitException(String m) { super(m); }
    }
    private static final class CancelledException extends Exception {}

    private static boolean isExcludedTop(String rel) {
        for (String ex : EXCLUDED_TOP) if (ex.equals(rel)) return true;
        return false;
    }

    private static String relOf(File root, File f) {
        String r = root.toPath().relativize(f.toPath()).toString();
        return r.replace(File.separatorChar, '/');
    }

    /**
     * 扫描目录清单（不跟随符号链接）。hash=true 时逐文件算 SHA-256；
     * limits 非 null 时文件数/总字节超限抛 LimitException（明确拒绝）。
     */
    private static int readPerms(File f) {
        try {
            java.util.Set<java.nio.file.attribute.PosixFilePermission> ps =
                    Files.getPosixFilePermissions(f.toPath());
            int v = 0;
            for (java.nio.file.attribute.PosixFilePermission q : ps)
                v |= 1 << (8 - q.ordinal());
            return v;
        } catch (Exception e) { return -1; }
    }
    private static void applyMeta(File f, long mtime, int perms) {
        if (perms >= 0) {
            try {
                java.util.Set<java.nio.file.attribute.PosixFilePermission> ps =
                        new java.util.HashSet<java.nio.file.attribute.PosixFilePermission>();
                java.nio.file.attribute.PosixFilePermission[] all =
                        java.nio.file.attribute.PosixFilePermission.values();
                for (int i = 0; i < 9; i++)
                    if ((perms & (1 << (8 - i))) != 0) ps.add(all[i]);
                Files.setPosixFilePermissions(f.toPath(), ps);
            } catch (Exception ignored) {}
        }
        if (mtime > 0) {
            try { f.setLastModified(mtime); } catch (Exception ignored) {}
        }
    }

    private static Manifest scan(File root, boolean hash, Limits limits)
            throws Exception {
        return scan(root, hash, limits, false);
    }

    /**
     * repairOwnerPerms=true 只用于命令后的隔离区副本扫描：命令把副本里
     * 自己建的目录 chmod 000（app 属主）时，非 root 下 listFiles 直接
     * 返回 null，旧版整单抛「目录不可读」未提交（本地 root 跑测试绕过
     * 权限假绿，CI 普通用户必挂）。现先补属主 rwx 再扫，记录的 perms
     * 同步补上 u+rwx，提交后目录为 0700 而非 000（否则提交后复核扫
     * 原区同样读不了）；文件无读权限时只补属主读（不加执行位）。
     * 原区基线/复核扫描不传 true，绝不擅自改原区权限；root 属主等
     * 补不动的仍抛错拒绝提交，不假装已扫。
     */
    private static Manifest scan(File root, boolean hash, Limits limits,
                                 boolean repairOwnerPerms) throws Exception {
        Manifest m = new Manifest();
        List<File> stack = new ArrayList<File>();
        stack.add(root);
        while (!stack.isEmpty()) {
            File dir = stack.remove(stack.size() - 1);
            if (repairOwnerPerms
                    && (!dir.canRead() || !dir.canExecute())) {
                chmodOwnerRwx(dir);
                if (!dir.equals(root)) {
                    Entry de = m.entries.get(relOf(root, dir));
                    if (de != null && de.perms >= 0) de.perms |= 0700;
                }
            }
            File[] kids = dir.listFiles();
            if (kids == null)
                throw new IOException("目录不可读: " + dir.getAbsolutePath());
            java.util.Arrays.sort(kids, new Comparator<File>() {
                public int compare(File a, File b) {
                    return a.getName().compareTo(b.getName());
                }
            });
            for (File f : kids) {
                String rel = relOf(root, f);
                if (isExcludedTop(rel)) { m.excludedPresent.add(rel); continue; }
                Path p = f.toPath();
                Entry e = new Entry();
                if (Files.isSymbolicLink(p)) {
                    e.kind = K_LINK;
                    try {
                        Path t = Files.readSymbolicLink(p);
                        e.target = t == null ? "" : t.toString();
                    } catch (Exception ignored) { e.target = "?"; }
                } else if (f.isDirectory()) {
                    e.kind = K_DIR;
                    e.mtime = f.lastModified(); e.perms = readPerms(f);
                    stack.add(f);
                } else if (f.isFile()) {
                    e.kind = K_FILE;
                    e.size = f.length();
                    e.exec = f.canExecute();
                    e.mtime = f.lastModified(); e.perms = readPerms(f);
                    m.files++; m.bytes += e.size;
                    if (limits != null && m.files > limits.maxFiles)
                        throw new LimitException("文件数超过沙箱上限 "
                                + limits.maxFiles + "（已数到 " + m.files
                                + "），拒绝执行；可 sandbox=false 显式直跑");
                    if (limits != null && m.bytes > limits.maxBytes)
                        throw new LimitException("总字节超过沙箱上限 "
                                + limits.maxBytes + "（已数到 " + m.bytes
                                + "），拒绝执行；可 sandbox=false 显式直跑");
                    if (hash) {
                        if (repairOwnerPerms && !f.canRead()) {
                            try { f.setReadable(true, true); }
                            catch (Exception ignored) {}
                            if (e.perms >= 0) e.perms |= 0400;
                        }
                        e.hash = sha256Hex(f);
                    }
                } else {
                    e.kind = K_SPECIAL;
                }
                m.entries.put(rel, e);
            }
        }
        return m;
    }

    private static String sha256Hex(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        InputStream in = new FileInputStream(f);
        try {
            byte[] buf = new byte[65536]; int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        } finally { in.close(); }
        return hex(md.digest());
    }
    private static String hex(byte[] d) {
        StringBuilder sb = new StringBuilder();
        for (byte b : d) sb.append(String.format("%02x", b & 0xff));
        return sb.toString();
    }

    /** 流式复制并算哈希；expectedSize>=0 时复制字节数不符抛错。 */
    private static String copyAndHash(File src, File dst, long expectedSize)
            throws Exception {
        return copyAndHash(src, dst, expectedSize, false);
    }
    private static String copyAndHash(File src, File dst, long expectedSize,
                                      boolean cancellable) throws Exception {
        File parent = dst.getParentFile();
        if (parent != null && !parent.isDirectory()) parent.mkdirs();
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        InputStream in = new FileInputStream(src);
        long total = 0;
        try {
            OutputStream out = new FileOutputStream(dst);
            try {
                byte[] buf = new byte[65536]; int n;
                while ((n = in.read(buf)) > 0) {
                    if (cancellable
                            && Thread.currentThread().isInterrupted())
                        throw new CancelledException();
                    out.write(buf, 0, n); md.update(buf, 0, n); total += n;
                }
                out.flush();
                try { ((FileOutputStream) out).getFD().sync(); }
                catch (Exception ignored) {}
            } finally { out.close(); }
        } finally { in.close(); }
        if (expectedSize >= 0 && total != expectedSize)
            throw new IOException("复制字节数不符（源在复制期间变化？）: "
                    + src.getAbsolutePath() + " 期望 " + expectedSize
                    + " 实际 " + total);
        return hex(md.digest());
    }

    private static void checkCancel(Options o) throws CancelledException {
        if (Thread.currentThread().isInterrupted()
                || (o.cancel != null && o.cancel.cancelled()))
            throw new CancelledException();
    }

    /** app 属主补 u+rwx（不跟随链接，链接本身不 chmod 目标）；
     *  root 属主/只读文件系统改不动时静默失败，删除重试仍会报残留。 */
    private static void chmodOwnerRwx(File f) {
        if (f == null || Files.isSymbolicLink(f.toPath())) return;
        try {
            java.util.Set<java.nio.file.attribute.PosixFilePermission> ps =
                    new java.util.HashSet<
                        java.nio.file.attribute.PosixFilePermission>(
                        Files.getPosixFilePermissions(f.toPath()));
            ps.add(java.nio.file.attribute.PosixFilePermission.OWNER_READ);
            ps.add(java.nio.file.attribute.PosixFilePermission.OWNER_WRITE);
            ps.add(java.nio.file.attribute.PosixFilePermission
                    .OWNER_EXECUTE);
            Files.setPosixFilePermissions(f.toPath(), ps);
        } catch (Exception ignored) {}
        // FUSE 等不支持 POSIX 权限位时再走 File API 兜底（仅属主位）
        try { f.setReadable(true, true); } catch (Exception ignored) {}
        try { f.setWritable(true, true); } catch (Exception ignored) {}
        try { f.setExecutable(true, true); } catch (Exception ignored) {}
    }

    /**
     * 递归删除（不跟随链接，链接只删本身）；返回仍残留的路径清单。
     * 命令把隔离区目录 chmod 成只读/无权限（app 属主）时，旧版删子项
     * 因父目录无写权限失败、000 目录子项根本收集不到，残留被当清理
     * 失败。现收集时对缺 rwx 的目录先补 u+rwx 再列子项，删除失败对
     * 本项+父目录补 u+rwx 重试，并整棵再扫一遍（补权限后新露出的
     * 子项一并删）；root 属主等仍删不掉的如实进残留清单。
     */
    private static List<String> deleteTree(File root) {
        List<String> fails = new ArrayList<String>();
        if (root == null || !Files.exists(root.toPath(),
                java.nio.file.LinkOption.NOFOLLOW_LINKS)) return fails;
        for (int attempt = 0; attempt < 2; attempt++) {
            List<File> all = new ArrayList<File>();
            List<File> stack = new ArrayList<File>();
            stack.add(root);
            while (!stack.isEmpty()) {
                File f = stack.remove(stack.size() - 1);
                all.add(f);
                if (!Files.isSymbolicLink(f.toPath()) && f.isDirectory()) {
                    if (!f.canRead() || !f.canWrite() || !f.canExecute())
                        chmodOwnerRwx(f);
                    File[] kids = f.listFiles();
                    if (kids != null) for (File k : kids) stack.add(k);
                }
            }
            Collections.sort(all, new Comparator<File>() {
                public int compare(File a, File b) {
                    return b.getAbsolutePath().length()
                            - a.getAbsolutePath().length();
                }
            });
            for (File f : all) {
                try { Files.deleteIfExists(f.toPath()); }
                catch (Exception e) {
                    chmodOwnerRwx(f);
                    chmodOwnerRwx(f.getParentFile());
                    try { Files.deleteIfExists(f.toPath()); }
                    catch (Exception ignored) {}
                }
            }
            fails.clear();
            for (File f : all)
                if (Files.exists(f.toPath(),
                        java.nio.file.LinkOption.NOFOLLOW_LINKS))
                    fails.add(f.getAbsolutePath());
            if (fails.isEmpty()) break;
        }
        return fails;
    }

    private static List<String> changedPaths(Manifest a, Manifest b) {
        return changedPaths(a, b, false);
    }
    private static List<String> changedPaths(Manifest a, Manifest b,
                                             boolean withMeta) {
        List<String> out = new ArrayList<String>();
        TreeMap<String, Boolean> keys = new TreeMap<String, Boolean>();
        for (String k : a.entries.keySet()) keys.put(k, Boolean.TRUE);
        for (String k : b.entries.keySet()) keys.put(k, Boolean.TRUE);
        for (String k : keys.keySet()) {
            Entry x = a.entries.get(k), y = b.entries.get(k);
            if (x == null || y == null || !x.sameContent(y)
                    || (withMeta && (x.kind == K_FILE || x.kind == K_DIR)
                        && !x.sameMeta(y))) out.add(k);
        }
        return out;
    }

    public static String quoteShell(String s) {
        return "'" + String.valueOf(s).replace("'", "'\\''") + "'";
    }

    /**
     * root（su -c）包装：su 可能重置 cwd/env，显式 cd 到隔离 work 并
     * export HOME/TMPDIR/PWD 后再 exec sh 跑原命令，保证隔离区语义。
     */
    public static String wrapRootCommand(String cmd, File work, File home,
                                         File tmp) {
        return wrapRootCommand(cmd, work, home, tmp, null);
    }

    /** trapPrefix 必须进内层 sh：su 外层脚本随后 exec，挂在外层的
     *  EXIT trap 会被 exec 丢弃且 jobs 看不到内层后台作业（假接）。 */
    public static String wrapRootCommand(String cmd, File work, File home,
                                         File tmp, String trapPrefix) {
        String inner = (trapPrefix == null ? "" : trapPrefix) + cmd;
        return "cd " + quoteShell(work.getAbsolutePath()) + " || exit 127; "
                + "export HOME=" + quoteShell(home.getAbsolutePath())
                + " TMPDIR=" + quoteShell(tmp.getAbsolutePath())
                + " PWD=" + quoteShell(work.getAbsolutePath())
                + " APK_SANDBOX=1 APK_SANDBOX_WORK="
                + quoteShell(work.getAbsolutePath())
                + "; exec sh -c " + quoteShell(inner);
    }

    // ---------- 执行 ----------
    private static final class Pump {
        final ByteArrayOutputStream kept = new ByteArrayOutputStream();
        long total = 0; boolean truncated = false;
        volatile long lastActivity = System.currentTimeMillis();
        volatile boolean eof = false;
    }
    private static Thread pumpThread(final InputStream in, final Pump pump,
                                     final int cap) {
        Thread t = new Thread(new Runnable() {
            public void run() {
                try {
                    byte[] buf = new byte[8192]; int n;
                    while ((n = in.read(buf)) > 0) {
                        pump.lastActivity = System.currentTimeMillis();
                        synchronized (pump) {
                            pump.total += n;
                            int room = cap - pump.kept.size();
                            if (room > 0)
                                pump.kept.write(buf, 0, Math.min(room, n));
                            if (n > room) pump.truncated = true;
                        }
                    }
                } catch (Exception ignored) {
                } finally {
                    pump.eof = true;
                    try { in.close(); } catch (Exception ignored) {}
                }
            }
        });
        t.setDaemon(true);
        return t;
    }

    private static boolean defaultKill(Process p) {
        try { p.destroyForcibly(); } catch (Exception ignored) {}
        try { return p.waitFor(2500, TimeUnit.MILLISECONDS); }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return !p.isAlive();
        } catch (Exception e) { return !p.isAlive(); }
    }

    /** 杀 env 标记逃逸 pid（唯一标记只属本沙箱后代）；kill 命令不存在/
     *  无权限时返回 false，调用方保持未确认不假报。 */
    private static boolean killMarkedPids(java.util.List<Integer> pids) {
        boolean ok = true;
        for (int pid : pids) {
            try {
                Process k = new ProcessBuilder("kill", "-9",
                        String.valueOf(pid)).start();
                try { k.getOutputStream().close(); } catch (Exception ignored) {}
                if (!k.waitFor(1000, TimeUnit.MILLISECONDS)
                        || k.exitValue() != 0) ok = false;
            } catch (Exception e) { ok = false; }
        }
        return ok;
    }

    private static String cappedList(String label, List<String> items) {
        if (items.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        sb.append(label).append(" ").append(items.size()).append(":");
        int show = Math.min(items.size(), 100);
        for (int i = 0; i < show; i++)
            sb.append("\n  ").append(items.get(i));
        if (items.size() > show)
            sb.append("\n  …（其余 ").append(items.size() - show)
              .append(" 项省略）");
        return sb.toString();
    }

    /**
     * 在隔离副本里跑 cmd。workspace=原工作区，sandboxRoot 下建
     * &lt;id&gt;/work|home|tmp|backup。任何拒绝/失败都不静默：Result.error
     * + report 明示，原区是否变化以哈希校验结论为准。
     */
    public static Result run(File workspace, File sandboxRoot, String cmd,
                             Options opt) {
        final Options o = opt == null ? new Options() : opt;
        if (o.limits == null) o.limits = new Limits();
        Result r = new Result();
        List<String> notes = new ArrayList<String>();
        Manifest baseline = null;
        boolean baselineComplete = false;
        File sandboxDir = null;
        try {
            if (workspace == null || !workspace.isDirectory())
                throw new IllegalArgumentException("工作区不存在: " + workspace);
            if (sandboxRoot == null)
                throw new IllegalArgumentException("sandboxRoot 为空");
            if (cmd == null || cmd.trim().isEmpty())
                throw new IllegalArgumentException("命令为空");
            File wsCanon = workspace.getCanonicalFile();
            File rootCanon = sandboxRoot.getCanonicalFile();
            String wsPath = wsCanon.getAbsolutePath();
            String rootPath = rootCanon.getAbsolutePath();
            if (rootPath.equals(wsPath)
                    || wsPath.startsWith(rootPath + File.separator))
                throw new IllegalArgumentException(
                        "sandboxRoot 不能是工作区本身或其祖先: " + rootPath);
            if (rootPath.startsWith(wsPath + File.separator)) {
                String first = rootPath.substring(wsPath.length() + 1)
                        .split(java.util.regex.Pattern.quote(File.separator))[0];
                if (!isExcludedTop(first))
                    throw new IllegalArgumentException(
                            "sandboxRoot 在工作区内但不在排除区（out/.snapshots/.sandbox）下，会递归复制自身: "
                            + rootPath);
            }
            String id = o.id;
            if (id == null || id.isEmpty())
                id = "sb" + System.currentTimeMillis() + "-"
                        + Integer.toHexString(
                                (int) (Math.random() * 0x7fffffff));
            if (!id.matches("[A-Za-z0-9._-]+") || id.contains(".."))
                throw new IllegalArgumentException("沙箱 id 不合法: " + id);
            sandboxDir = new File(sandboxRoot, id);
            r.sandboxDir = sandboxDir;
            File work = new File(sandboxDir, "work");
            File home = new File(sandboxDir, "home");
            File tmp = new File(sandboxDir, "tmp");
            File backup = new File(sandboxDir, "backup");
            r.workDir = work;
            if (Files.exists(sandboxDir.toPath(),
                    java.nio.file.LinkOption.NOFOLLOW_LINKS))
                throw new IllegalArgumentException(
                        "沙箱目录已存在，拒绝复用: " + sandboxDir);
            r.sandboxOwned = true; // 此后建的目录才归本次清理

            // 1) 扫描原区（限额先判，超限明确拒绝不执行、不建沙箱）
            Manifest scanned = scan(workspace, false, o.limits);
            r.copiedFiles = scanned.files;
            r.copiedBytes = scanned.bytes;
            for (Map.Entry<String, Entry> en : scanned.entries.entrySet()) {
                if (en.getValue().kind == K_LINK)
                    r.skippedSymlinks.add(en.getKey() + " -> "
                            + en.getValue().target);
                else if (en.getValue().kind == K_SPECIAL)
                    r.skippedSpecial.add(en.getKey());
            }
            if (!scanned.excludedPresent.isEmpty())
                notes.add("排除区不复制不提交: " + scanned.excludedPresent);
            // 可用空间粗检（取不到可用量时不拦，复制失败会明示）
            File probe = sandboxRoot;
            while (probe != null && !probe.exists())
                probe = probe.getParentFile();
            if (probe != null) {
                long usable = probe.getUsableSpace();
                long need = scanned.bytes + Math.min(o.limits.maxChangeBytes,
                        256L * 1024 * 1024);
                if (usable > 0 && usable < need)
                    throw new LimitException("可用空间不足: 需约 " + need
                            + " 字节（副本+改动备份），可用 " + usable
                            + "，拒绝执行；可 sandbox=false 显式直跑");
            }

            // 2) 建隔离区并复制（复制同时算哈希 = 基线清单）
            if (!work.mkdirs() && !work.isDirectory())
                throw new IOException("建隔离 work 失败: " + work);
            home.mkdirs(); tmp.mkdirs(); backup.mkdirs();
            baseline = new Manifest();
            baseline.files = scanned.files; baseline.bytes = scanned.bytes;
            baseline.excludedPresent.addAll(scanned.excludedPresent);
            List<String> copiedDirs = new ArrayList<String>();
            for (Map.Entry<String, Entry> en : scanned.entries.entrySet()) {
                checkCancel(o);
                String rel = en.getKey();
                Entry src = en.getValue();
                Entry base = src.copy();
                if (src.kind == K_DIR) {
                    File d = new File(work, rel);
                    if (!d.mkdirs() && !d.isDirectory())
                        throw new IOException("建隔离目录失败: " + d);
                    copiedDirs.add(rel);
                } else if (src.kind == K_FILE) {
                    File dst = new File(work, rel);
                    base.hash = copyAndHash(new File(workspace, rel), dst,
                            src.size, true);
                    applyMeta(dst, src.mtime, src.perms);
                    if (src.exec) dst.setExecutable(true, false);
                    // 基线 exec/元数据以隔离副本实际状态为准（FUSE 等
                    // 文件系统可能不保权限位/mtime，避免假 modified）
                    base.exec = dst.canExecute();
                    base.mtime = dst.lastModified();
                    base.perms = readPerms(dst);
                }
                baseline.entries.put(rel, base);
            }
            // 目录元数据最后深先应用（建子项会改父目录 mtime），
            // 基线同样以副本实际状态为准
            Collections.sort(copiedDirs, new Comparator<String>() {
                public int compare(String a, String b) {
                    return b.length() - a.length();
                }
            });
            for (String rel : copiedDirs) {
                Entry src = scanned.entries.get(rel);
                File d = new File(work, rel);
                applyMeta(d, src.mtime, src.perms);
                Entry base = baseline.entries.get(rel);
                base.mtime = d.lastModified();
                base.perms = readPerms(d);
            }
            baselineComplete = true;

            // 3) 执行：cwd=work，HOME/TMPDIR/PWD 指向隔离区
            // 后台任务登记：JDK/Android 进程退出可能关管道，泵线程
            // EOF 不能证明无后台子进程。默认 sh 路径加 EXIT trap 把
            // jobs -p 落到隔离 tmp，退出后查 pid 存活（命令自设 EXIT
            // trap/exec 会覆盖，属明示边界；有进程钩子时钩子为准）。
            File bgJobs = new File(tmp, ".bgjobs");
            // trap 路径写死字面量（不走环境变量，命令改/删
            // APK_SANDBOX_TMP 绕不过）；先 rm 再写，命令把 .bgjobs
            // 换成符号链接时不跟随写穿。生产 argv（setsid/su/sh -c）
            // 同样接 trap，旧版只有默认 sh 路径接、生产路径漏检。
            String bgPath = bgJobs.getAbsolutePath();
            String trapPrefix = trapPrefixFor(bgPath);
            String[] argv;
            boolean trapAttached = true;
            if (o.argv != null && o.argv.length > 0) {
                argv = wrapArgvTrap(o.argv, trapPrefix);
                if (argv == null) {
                    argv = o.argv;
                    trapAttached = false;
                    notes.add("argv 非 shell -c 形态，EXIT trap 未接："
                            + "后台子进程靠进程钩子/泵占管道判定");
                }
            } else {
                argv = new String[]{"sh", "-c", trapPrefix + cmd};
            }
            if (trapAttached) {
                // 哨兵：trap 成功登记才覆盖 pending；命令 chmod 000
                // tmp/覆盖 trap/exec 换 shell 使登记失败时，pending/
                // 缺失一律后台未确认，不按无后台提交。
                try {
                    Files.write(bgJobs.toPath(),
                            "pending\n".getBytes("UTF-8"));
                } catch (Exception e) {
                    throw new IOException("写 .bgjobs 哨兵失败: "
                            + e.getMessage());
                }
            }
            ProcessBuilder pb = new ProcessBuilder(argv);
            pb.directory(work);
            Map<String, String> env = pb.environment();
            env.put("HOME", home.getAbsolutePath());
            env.put("TMPDIR", tmp.getAbsolutePath());
            env.put("PWD", work.getAbsolutePath());
            env.put("APK_SANDBOX", "1");
            env.put("APK_SANDBOX_WORK", work.getAbsolutePath());
            env.put("APK_SANDBOX_TMP", tmp.getAbsolutePath());
            long timeoutMs = o.timeoutMs > 0 ? o.timeoutMs : 60000;
            Process p = pb.start();
            r.executed = true;
            if (o.hook != null) {
                try { o.hook.onStart(p); } catch (Exception ignored) {}
            }
            Pump outPump = new Pump(), errPump = new Pump();
            Thread t1 = pumpThread(p.getInputStream(), outPump,
                    o.limits.outputCapBytes);
            Thread t2 = pumpThread(p.getErrorStream(), errPump,
                    o.limits.outputCapBytes);
            t1.start(); t2.start();
            try { p.getOutputStream().close(); } catch (Exception ignored) {}
            long deadline = System.currentTimeMillis() + timeoutMs;
            boolean done = false;
            try {
                while (true) {
                    long left = deadline - System.currentTimeMillis();
                    if (left <= 0) break;
                    if (p.waitFor(Math.min(left, 50),
                            TimeUnit.MILLISECONDS)) { done = true; break; }
                    if (Thread.currentThread().isInterrupted()
                            || (o.cancel != null && o.cancel.cancelled())) {
                        r.cancelled = true; break;
                    }
                }
            } catch (InterruptedException ie) {
                r.cancelled = true;
            }
            if (!done && !r.cancelled) r.timeout = true;
            if (r.timeout || r.cancelled) {
                boolean confirmed;
                if (o.hook != null) {
                    try { confirmed = o.hook.killAndConfirm(p); }
                    catch (Exception e) { confirmed = defaultKill(p); }
                } else confirmed = defaultKill(p);
                r.killedConfirmed = confirmed;
                r.exit = -1;
            } else {
                r.exit = p.exitValue();
                // 主进程退出不等于无后台子进程：有钩子必须确认树已死，
                // 无钩子只能靠泵线程是否仍被管道占住判断，不假报确认
                if (o.hook != null) {
                    try { r.killedConfirmed = o.hook.confirmTreeDead(p); }
                    catch (Exception e) { r.killedConfirmed = false; }
                } else r.killedConfirmed = false;
            }
            // 主进程退出后泵线程仍占管道：可能是输出排空（持续读）
            // 也可能是后台子进程持有管道（阻塞无活动）。旧版只等
            // 固定 1.5s 再看存活，后台 sleep 2s 在慢机上可能先结束
            // 造成 EOF 误判已确认。改为活动判定：退出后 >1000ms 且
            // 泵无活动 >800ms 未 EOF 即后台占管道；持续排空不误拒。
            // 旧阈值 400/300ms 在大任务 GC/调度抖动下泵线程短暂未被
            // 调度就误判占管道、整单拒绝提交（v4.4.26 放宽，真后台
            // 占管道只是晚约半秒判定，不漏检）。
            long exitAt = System.currentTimeMillis();
            long joinDeadline = exitAt + 3000;
            boolean pumpAlive = false;
            while (true) {
                if (outPump.eof && errPump.eof) break;
                long now = System.currentTimeMillis();
                if (now >= joinDeadline) { pumpAlive = true; break; }
                boolean idle = (outPump.eof
                        || now - outPump.lastActivity > 800)
                        && (errPump.eof
                        || now - errPump.lastActivity > 800);
                if (now - exitAt > 1000 && idle
                        && (!outPump.eof || !errPump.eof)) {
                    pumpAlive = true; break;
                }
                try { Thread.sleep(25); }
                catch (InterruptedException ie) {
                    r.cancelled = true;
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            if (pumpAlive && !r.timeout && !r.cancelled) {
                r.killedConfirmed = false;
                if (r.bgReason.isEmpty())
                    r.bgReason = "输出管道未 EOF（后台可能仍持有 stdout/stderr）";
            }
            // EXIT trap 登记的后台 pid 仍存活 = 后台未确认（泵 EOF
            // 不作数）；已退出者写入已结束、diff 扫描在其后，不误拒
            boolean bgAlive = false;
            java.util.List<Long> bgPids = new ArrayList<Long>();
            if (java.nio.file.Files.isSymbolicLink(bgJobs.toPath())) {
                // .bgjobs 被换成链接：登记不可信，按后台未确认拒绝/未确认
                bgAlive = true;
                r.bgReason = ".bgjobs 被换成符号链接";
                notes.add(".bgjobs 被换成符号链接，后台登记不可信，"
                        + (r.timeout || r.cancelled
                                ? "进程树终止未确认" : "拒绝提交"));
            }
            if (!bgAlive && trapAttached && !r.timeout && !r.cancelled
                    && (!bgJobs.isFile()
                        || java.nio.file.Files.isSymbolicLink(
                            bgJobs.toPath()))) {
                bgAlive = true;
                r.bgReason = ".bgjobs 登记缺失/非常规（trap 未登记）";
                notes.add(".bgjobs 登记缺失/非常规（trap 未成功登记，"
                        + "可能覆盖 trap/exec/改 tmp 权限），后台未确认，"
                        + "拒绝提交");
            }
            if (!bgAlive && bgJobs.isFile()
                    && !java.nio.file.Files.isSymbolicLink(bgJobs.toPath())) {
                try {
                    String text = new String(java.nio.file.Files
                            .readAllBytes(bgJobs.toPath()), "UTF-8");
                    if (trapAttached && !r.timeout && !r.cancelled
                            && "pending".equals(text.trim())) {
                        bgAlive = true;
                        r.bgReason = ".bgjobs 哨兵 pending 未被 trap 覆盖";
                        notes.add(".bgjobs 哨兵未被 trap 覆盖"
                                + "（登记失败/被覆盖 trap），后台未确认，"
                                + "拒绝提交");
                    }
                    for (String tok : text.trim().split("\\s+")) {
                        if (tok.isEmpty() || "pending".equals(tok))
                            continue;
                        long pid;
                        try { pid = Long.parseLong(tok); }
                        catch (Exception e) {
                            if (trapAttached && !r.timeout
                                    && !r.cancelled) {
                                bgAlive = true;
                                r.bgReason = ".bgjobs 登记不可解析: " + tok;
                                notes.add(".bgjobs 登记不可解析: "
                                        + tok + "，后台未确认，拒绝提交");
                            }
                            continue;
                        }
                        if (pid > 0) bgPids.add(pid);
                    }
                } catch (Exception ignored) {}
            }
            // trap 登记 pid 存活判定：僵尸不算存活（旧版只看 /proc
            // 存在，已结束未回收的后台 job 误拒整单）；刚被钩子杀掉
            // 的后台可能还没退出，给 1.5 秒宽限轮询再判定。
            if (!bgAlive && !r.timeout && !r.cancelled
                    && !bgPids.isEmpty()) {
                long bgDeadline = System.currentTimeMillis() + 1500;
                while (true) {
                    java.util.List<Long> still =
                            new ArrayList<Long>();
                    for (long pid : bgPids)
                        if (procAliveNonZombie(pid)) still.add(pid);
                    if (still.isEmpty()) break;
                    if (System.currentTimeMillis() >= bgDeadline) {
                        bgAlive = true;
                        r.bgReason = "EXIT trap 登记后台 pid=" + still
                                + " 宽限后仍存活";
                        notes.add("EXIT trap 登记的后台 pid=" + still
                                + " 仍存活，后台未确认，拒绝提交");
                        break;
                    }
                    try { Thread.sleep(80); }
                    catch (InterruptedException ie) {
                        Thread.currentThread().interrupt(); break;
                    }
                }
            }
            // env 标记扫描：setsid/disown/覆盖 trap 逃逸进程只要没清
            // 环境仍带唯一 APK_SANDBOX_WORK=<隔离 work>，主进程退出后
            // 扫 /proc environ 精确匹配，存活即后台未确认拒绝提交。
            // 主动 unset/env -i + setsid 的蓄意逃逸仍测不到（明示边界）。
            {
                java.util.List<Integer> marked = envMarkedPids(
                        new File("/proc"), work.getAbsolutePath());
                if (!marked.isEmpty() && (r.timeout || r.cancelled)) {
                    // 超时/取消：标记 pid 只属本沙箱后代，杀后复查；
                    // 全灭且主进程已确认才保持 killedConfirmed，杀不掉/
                    // 复查仍活保持未确认（生产钩子另走 su 标记确认）。
                    boolean mainConfirmed = r.killedConfirmed;
                    killMarkedPids(marked);
                    long killDeadline = System.currentTimeMillis() + 1500;
                    java.util.List<Integer> remain = marked;
                    while (System.currentTimeMillis() < killDeadline) {
                        remain = envMarkedPids(new File("/proc"),
                                work.getAbsolutePath());
                        if (remain.isEmpty()) break;
                        try { Thread.sleep(80); }
                        catch (InterruptedException ie) {
                            Thread.currentThread().interrupt(); break;
                        }
                    }
                    if (remain.isEmpty()) {
                        notes.add("env 标记扫描发现逃逸后台进程 pid=" + marked
                                + "（setsid/disown/覆盖 trap），已杀并复查"
                                + "无存活");
                        if (!mainConfirmed) bgAlive = true;
                    } else {
                        bgAlive = true;
                        notes.add("env 标记扫描发现逃逸后台进程 pid=" + remain
                                + "（setsid/disown/覆盖 trap 仍带沙箱环境"
                                + "标记），杀后复查仍存活，进程树终止未确认");
                    }
                } else if (!marked.isEmpty()) {
                    // 钩子刚杀过的标记进程可能正在退出：宽限复查，
                    // 全灭不误拒；仍存活才拒绝提交
                    long envDeadline = System.currentTimeMillis() + 1200;
                    java.util.List<Integer> remain = marked;
                    while (System.currentTimeMillis() < envDeadline) {
                        remain = envMarkedPids(new File("/proc"),
                                work.getAbsolutePath());
                        if (remain.isEmpty()) break;
                        try { Thread.sleep(80); }
                        catch (InterruptedException ie) {
                            Thread.currentThread().interrupt(); break;
                        }
                    }
                    if (remain.isEmpty()) {
                        notes.add("env 标记进程 pid=" + marked
                                + " 已在宽限内退出，不拒绝提交");
                    } else {
                        bgAlive = true;
                        r.bgReason = "env 标记逃逸 pid=" + remain
                                + " 宽限后仍存活";
                        notes.add("env 标记扫描发现逃逸后台进程 pid="
                                + remain
                                + "（setsid/disown/覆盖 trap 仍带沙箱环境"
                                + "标记），拒绝提交");
                    }
                }
            }
            if (r.timeout || r.cancelled) {
                // trap 登记的后台 pid 在标记杀后仍存活（清标记逃逸等）：
                // 不杀未标记 pid（防 pid 复用误杀），只报未确认
                for (long pid : bgPids) {
                    File proc = new File("/proc/" + pid);
                    if (!proc.exists()) continue;
                    if (procAliveNonZombie(pid)) {
                        bgAlive = true;
                        notes.add("EXIT trap 登记的后台 pid=" + pid
                                + " 超时/取消后仍存活，进程树终止未确认");
                    }
                }
            }
            if (bgAlive) { pumpAlive = true; r.killedConfirmed = false; }
            if (o.hook != null) {
                try { o.hook.onEnd(p); } catch (Exception ignored) {}
            }
            synchronized (outPump) {
                r.stdout = new String(outPump.kept.toByteArray(), "UTF-8");
                if (outPump.truncated) r.truncated = true;
            }
            synchronized (errPump) {
                r.stderr = new String(errPump.kept.toByteArray(), "UTF-8");
                if (errPump.truncated) r.truncated = true;
            }
            if (o.hook == null && r.exit == 0 && !r.timeout && !r.cancelled)
                notes.add("无进程钩子：后台子进程靠 EXIT trap 登记 + env "
                        + "标记扫描查存活（主动清/改环境标记再 setsid、"
                        + "命令内 su 提权后台均可能测不到，见边界）");
            if (r.truncated)
                notes.add("输出超过保存上限 " + o.limits.outputCapBytes
                        + " 字节/流，已截断（stdout 共 " + outPump.total
                        + " 字节，stderr 共 " + errPump.total + " 字节）");

            // 4) 失败/超时/取消：丢弃隔离区，哈希校验原区未被污染
            if (!r.timeout && !r.cancelled && r.exit == 0
                    && (pumpAlive || (o.hook != null && !r.killedConfirmed))) {
                verifyOriginal(workspace, baseline, r);
                if (r.bgReason.isEmpty())
                    r.bgReason = "进程钩子确认未通过（进程组/env 标记"
                            + "su 复查未确认，见飞行记录 SANDBOX 行）";
                r.error = "命令主进程已退出但后台子进程未确认终止"
                        + "（" + r.bgReason + "），拒绝提交，未落原区";
                notes.add("隔离区已丢弃，未提交任何改动");
                return finish(r, notes, o);
            }
            if (r.timeout || r.cancelled || r.exit != 0) {
                verifyOriginal(workspace, baseline, r);
                r.error = r.timeout
                        ? "超时 " + timeoutMs + "ms "
                                + (r.killedConfirmed
                                        ? "进程树已确认终止"
                                        : "进程树终止未确认（可能仍有子进程）")
                        : r.cancelled
                                ? "已取消"
                                        + (r.killedConfirmed
                                                ? "，进程树已确认终止"
                                                : "，进程树终止未确认"
                                                        + "（可能仍有子进程）")
                                : "命令 exit=" + r.exit;
                notes.add("隔离区已丢弃，未提交任何改动");
                return finish(r, notes, o);
            }

            // 5) 成功：先查隔离区骨架未被命令换成符号链接（../backup、
            // ../work 等写穿原区不在绝对路径边界内，必须拒绝提交）
            String tampered = tamperedSkeleton(sandboxDir, work, home, tmp,
                    backup);
            if (tampered != null) {
                verifyOriginal(workspace, baseline, r);
                r.error = "隔离区骨架被命令篡改（" + tampered
                        + "），拒绝提交，未落原区";
                notes.add("隔离区已丢弃，未提交任何改动");
                return finish(r, notes, o);
            }
            // 扫隔离区算 diff
            Manifest after;
            try {
                after = scan(work, true, o.limits, true);
            } catch (LimitException le) {
                verifyOriginal(workspace, baseline, r);
                r.error = "隔离区超限，拒绝提交: " + le.getMessage();
                notes.add("隔离区已丢弃，未提交任何改动");
                return finish(r, notes, o);
            }
            if (!after.excludedPresent.isEmpty())
                notes.add("命令在隔离区排除区（out/.snapshots/.sandbox）"
                        + "留下的内容不提交: " + after.excludedPresent);
            List<String> sandboxLinks = new ArrayList<String>();
            List<String> sandboxSpecial = new ArrayList<String>();
            for (Map.Entry<String, Entry> en : after.entries.entrySet()) {
                if (en.getValue().kind == K_LINK)
                    sandboxLinks.add(en.getKey() + " -> "
                            + en.getValue().target);
                else if (en.getValue().kind == K_SPECIAL)
                    sandboxSpecial.add(en.getKey());
            }
            computeDiff(baseline, after, r.diff);
            // 新增路径与原区符号链接/特殊文件同名：提交会替换链接，拒绝
            List<String> collisions = new ArrayList<String>();
            for (String rel : r.diff.added) {
                Entry b = baseline.entries.get(rel);
                if (b != null && (b.kind == K_LINK || b.kind == K_SPECIAL))
                    collisions.add(rel);
            }
            for (String rel : r.diff.addedDirs) {
                Entry b = baseline.entries.get(rel);
                if (b != null && (b.kind == K_LINK || b.kind == K_SPECIAL))
                    collisions.add(rel);
            }
            // 删除目录内含原区链接/特殊文件：rmdir 必失败，提前拒绝
            for (String rel : r.diff.deletedDirs) {
                for (Map.Entry<String, Entry> en
                        : baseline.entries.entrySet()) {
                    if ((en.getValue().kind == K_LINK
                            || en.getValue().kind == K_SPECIAL)
                            && en.getKey().startsWith(rel + "/"))
                        collisions.add(rel + "（内含未复制的 "
                                + en.getKey() + "）");
                }
            }
            String refuse = null;
            if (!sandboxLinks.isEmpty())
                refuse = "隔离区新建符号链接拒绝提交（不跟随、不落原区）: "
                        + sandboxLinks;
            else if (!sandboxSpecial.isEmpty())
                refuse = "隔离区新建特殊文件拒绝提交: " + sandboxSpecial;
            else if (!collisions.isEmpty())
                refuse = "改动与原区符号链接/特殊文件冲突，拒绝提交: "
                        + collisions;
            else if (r.diff.changeBytes > o.limits.maxChangeBytes)
                refuse = "改动字节 " + r.diff.changeBytes + " 超过上限 "
                        + o.limits.maxChangeBytes + "，拒绝提交";
            if (refuse != null) {
                verifyOriginal(workspace, baseline, r);
                r.error = refuse;
                notes.add("隔离区已丢弃，未提交任何改动");
                return finish(r, notes, o);
            }
            if (!o.commit) {
                verifyOriginal(workspace, baseline, r);
                r.ok = r.originalUnchanged;
                if (!r.ok)
                    r.error = "commit=false 未落原区，但原区哈希已变化"
                            + "（绝对路径写出隔离区？见清单）";
                notes.add("commit=false：只报告 diff，未落原区");
                return finish(r, notes, o);
            }
            // 6) 提交前复核原区仍 == 基线（防绝对路径改动被提交覆盖）
            verifyOriginal(workspace, baseline, r);
            if (!r.originalUnchanged) {
                r.error = "原工作区在命令运行期间已被改动（绝对路径写出"
                        + "隔离区不在保护内），拒绝提交覆盖，见变化清单；"
                        + "恢复请用快照回滚";
                notes.add("隔离区已丢弃，未提交");
                return finish(r, notes, o);
            }
            if (r.diff.isEmpty()) {
                r.committed = true; r.verified = true; r.ok = true;
                notes.add("无改动，提交为空操作，原区哈希复核一致");
                return finish(r, notes, o);
            }
            commitDiff(workspace, work, backup, baseline, after, r, o, notes);
            return finish(r, notes, o);
        } catch (CancelledException ce) {
            r.cancelled = true;
            r.error = r.executed
                    ? "已取消（提交前取消，未提交；原区校验见报告）"
                    : "已取消（命令未执行）";
            if (baseline != null && baselineComplete) {
                try { verifyOriginal(workspace, baseline, r); }
                catch (Exception ignored) {}
            }
            return finish(r, notes, o);
        } catch (LimitException le) {
            r.error = le.getMessage();
            return finish(r, notes, o);
        } catch (Exception e) {
            r.error = e.getClass().getSimpleName() + ": "
                    + (e.getMessage() == null ? "" : e.getMessage());
            if (baseline != null && baselineComplete && !r.committed) {
                try { verifyOriginal(workspace, baseline, r); }
                catch (Exception ignored) {}
            }
            return finish(r, notes, o);
        }
    }


    /**
     * EXIT trap 前缀：路径字面量双引号转义（$ ` " \ 全转义，定义时
     * 与执行时两次解析都不展开），先 rm 防链接写穿再登记 jobs -p。
     */
    /** 扫 procRoot 下 environ 含任一沙箱唯一标记（WORK/TMP/HOME/
     *  TMPDIR/PWD）或 cwd 在隔离区内的
     *  存活 pid（排除自身与僵尸）。读不到 environ 的进程跳过（root
     *  进程靠 MainActivity 的 su 扫描补）。 */
    /** pid 存活且非僵尸（/proc 不存在/僵尸/读不到 stat 都不算存活；
     *  stat 读不到可能是 hidepid 下的 root 进程，靠钩子 su 复查）。 */
    static boolean procAliveNonZombie(long pid) {
        try {
            String stat = new String(Files.readAllBytes(
                    new File("/proc/" + pid + "/stat").toPath()), "UTF-8");
            int rp = stat.lastIndexOf(')');
            if (rp < 0 || stat.length() <= rp + 2) return false;
            char st = stat.charAt(rp + 2);
            return st != 'Z' && st != 'X';
        } catch (Exception e) { return false; }
    }

    static java.util.List<Integer> envMarkedPids(File procRoot,
                                                 String workPath) {
        java.util.List<Integer> out = new ArrayList<Integer>();
        if (procRoot == null || workPath == null) return out;
        File workFile = new File(workPath);
        File sandboxDir = workFile.getParentFile();
        String base = sandboxDir == null ? workPath
                : sandboxDir.getAbsolutePath();
        java.util.Set<String> markers = new java.util.HashSet<String>();
        markers.add("APK_SANDBOX_WORK=" + workPath);
        markers.add("APK_SANDBOX_TMP=" + base + "/tmp");
        markers.add("HOME=" + base + "/home");
        markers.add("TMPDIR=" + base + "/tmp");
        markers.add("PWD=" + workPath);
        int self = -1;
        try {
            String canon = new File(procRoot, "self").getCanonicalPath();
            self = Integer.parseInt(new File(canon).getName());
        } catch (Exception ignored) {}
        File[] dirs = procRoot.listFiles();
        if (dirs == null) return out;
        for (File d : dirs) {
            int pid;
            try { pid = Integer.parseInt(d.getName()); }
            catch (Exception e) { continue; }
            if (pid == self) continue;
            try {
                boolean hit = false;
                try {
                    byte[] env = Files.readAllBytes(
                            new File(d, "environ").toPath());
                    if (env.length > 0) {
                        String[] parts =
                                new String(env, "UTF-8").split("\0");
                        for (String part : parts)
                            if (markers.contains(part)) {
                                hit = true; break;
                            }
                    }
                } catch (Exception ignored) {}
                if (!hit) {
                    // cwd 在隔离区内也算后代（清 env 标记未 cd 走）
                    try {
                        String cwd = Files.readSymbolicLink(
                                new File(d, "cwd").toPath()).toString();
                        if (cwd.equals(base)
                                || cwd.startsWith(base + "/"))
                            hit = true;
                    } catch (Exception ignored) {}
                }
                if (!hit) continue;
                // 僵尸不算存活
                try {
                    String stat = new String(Files.readAllBytes(
                            new File(d, "stat").toPath()), "UTF-8");
                    int rp = stat.lastIndexOf(')');
                    if (rp >= 0 && stat.length() > rp + 2) {
                        char st = stat.charAt(rp + 2);
                        if (st == 'Z' || st == 'X') continue;
                    }
                } catch (Exception ignored) {}
                out.add(pid);
            } catch (Exception ignored) {}
        }
        Collections.sort(out);
        return out;
    }

    static String trapPrefixFor(String bgPath) {
        String q = "\\\"" + bgPath.replace("\\", "\\\\")
                .replace("\"", "\\\"").replace("$", "\\$")
                .replace("`", "\\`") + "\\\"";
        return "trap \"rm -f -- " + q + " 2>/dev/null; jobs -p > " + q
                + " 2>/dev/null\" EXIT\n";
    }

    /**
     * 给 argv 里的 shell -c 脚本接 EXIT trap：认 sh/bash/mksh/su 的
     * -c（前面可有 setsid 等包装）。找不到返回 null（调用方明示）。
     */
    static String[] wrapArgvTrap(String[] argv, String trapPrefix) {
        for (int i = 0; i + 1 < argv.length; i++) {
            if (!"-c".equals(argv[i]) || i == 0) continue;
            String prog = argv[i - 1];
            if (prog == null) continue;
            int slash = prog.lastIndexOf('/');
            String base = slash >= 0 ? prog.substring(slash + 1) : prog;
            if (base.equals("sh") || base.equals("bash")
                    || base.equals("mksh") || base.equals("su")) {
                String[] out = argv.clone();
                out[i + 1] = trapPrefix + argv[i + 1];
                return out;
            }
        }
        return null;
    }

    /** 隔离区骨架（sandboxDir/work/home/tmp/backup）任一被换成
     *  符号链接或非目录即视为篡改，返回名称；正常返回 null。 */
    private static String tamperedSkeleton(File... dirs) {
        String[] names = {"sandboxDir", "work", "home", "tmp", "backup"};
        for (int i = 0; i < dirs.length; i++) {
            File d = dirs[i];
            if (d == null || Files.isSymbolicLink(d.toPath())
                    || !d.isDirectory())
                return i < names.length ? names[i] : d.getName();
        }
        return null;
    }

    private static void verifyOriginal(File workspace, Manifest baseline,
                                       Result r) throws Exception {
        Manifest now = scan(workspace, true, null);
        r.originalChanged.clear();
        r.originalChanged.addAll(changedPaths(baseline, now));
        r.originalUnchanged = r.originalChanged.isEmpty();
        r.originalChecked = true;
    }

    private static void computeDiff(Manifest baseline, Manifest after,
                                    Diff diff) {
        for (Map.Entry<String, Entry> en : after.entries.entrySet()) {
            String rel = en.getKey();
            Entry a = en.getValue(), b = baseline.entries.get(rel);
            if (a.kind == K_FILE) {
                if (b == null || b.kind != K_FILE) {
                    diff.added.add(rel); diff.changeBytes += a.size;
                } else if (!a.sameContent(b) || a.exec != b.exec
                        || !a.sameMeta(b)) {
                    diff.modified.add(rel); diff.changeBytes += a.size;
                }
            } else if (a.kind == K_DIR) {
                if (b == null || b.kind != K_DIR) diff.addedDirs.add(rel);
                else if (!a.sameMeta(b)) diff.modifiedDirs.add(rel);
            }
        }
        for (Map.Entry<String, Entry> en : baseline.entries.entrySet()) {
            String rel = en.getKey();
            Entry b = en.getValue(), a = after.entries.get(rel);
            if (b.kind == K_FILE && (a == null || a.kind != K_FILE)) {
                diff.deleted.add(rel); diff.changeBytes += b.size;
            } else if (b.kind == K_DIR && (a == null || a.kind != K_DIR)) {
                diff.deletedDirs.add(rel);
            }
        }
        Collections.sort(diff.added); Collections.sort(diff.modified);
        Collections.sort(diff.deleted); Collections.sort(diff.addedDirs);
        Collections.sort(diff.deletedDirs);
        Collections.sort(diff.modifiedDirs);
    }

    private static Manifest expectedAfter(Manifest baseline, Manifest after,
                                          Diff diff) {
        Manifest exp = new Manifest();
        for (Map.Entry<String, Entry> en : baseline.entries.entrySet())
            exp.entries.put(en.getKey(), en.getValue().copy());
        for (String rel : diff.deleted) exp.entries.remove(rel);
        for (String rel : diff.deletedDirs) exp.entries.remove(rel);
        for (String rel : diff.addedDirs) {
            Entry a = after.entries.get(rel);
            if (a != null) exp.entries.put(rel, a.copy());
            else { Entry e = new Entry(); e.kind = K_DIR;
                   exp.entries.put(rel, e); }
        }
        for (String rel : diff.modifiedDirs) {
            Entry a = after.entries.get(rel);
            if (a != null) exp.entries.put(rel, a.copy());
        }
        List<String> writes = new ArrayList<String>(diff.added);
        writes.addAll(diff.modified);
        for (String rel : writes)
            exp.entries.put(rel, after.entries.get(rel).copy());
        return exp;
    }

    /** 原子落文件：同目录 tmp 写完校验哈希后 rename 覆盖。 */
    private static void atomicWrite(File src, File dst, String expectHash,
                                    boolean exec, List<File> tmpTracker)
            throws Exception {
        atomicWrite(src, dst, expectHash, exec, 0, -1, tmpTracker);
    }
    private static void atomicWrite(File src, File dst, String expectHash,
                                    boolean exec, long mtime, int perms,
                                    List<File> tmpTracker)
            throws Exception {
        File parent = dst.getParentFile();
        if (parent != null && !parent.isDirectory()) parent.mkdirs();
        File tmpFile = new File(parent, ".sandbox-tmp-"
                + Long.toHexString(System.nanoTime()) + "-"
                + Integer.toHexString((int) (Math.random() * 0x7fffffff)));
        tmpTracker.add(tmpFile);
        String h = copyAndHash(src, tmpFile, -1);
        if (expectHash != null && !expectHash.equals(h)) {
            Files.deleteIfExists(tmpFile.toPath());
            throw new IOException("写入校验哈希不符: " + dst.getAbsolutePath());
        }
        applyMeta(tmpFile, mtime, perms);
        if (exec) tmpFile.setExecutable(true, false);
        try {
            Files.move(tmpFile.toPath(), dst.toPath(),
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmpFile.toPath(), dst.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            // 个别文件系统（FUSE）不支持原子改名语义：tmp 还在才退回普通改名
            if (tmpFile.isFile())
                Files.move(tmpFile.toPath(), dst.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            else throw e;
        }
    }

    private static void commitDiff(File workspace, File work, File backup,
                                   Manifest baseline, Manifest after,
                                   Result r, Options o, List<String> notes)
            throws Exception {
        Diff diff = r.diff;
        // backup 执行前已建、命令可往里预埋链接：提交时整棵删掉重建，
        // 不跟随任何预埋链接写穿原区
        java.util.List<String> delFails = deleteTree(backup);
        if (!delFails.isEmpty() || Files.exists(backup.toPath(),
                java.nio.file.LinkOption.NOFOLLOW_LINKS))
            throw new IOException("提交备份目录清理失败（可能预埋链接/权限），拒绝提交: "
                    + backup + " " + delFails);
        if (!backup.mkdirs() && !backup.isDirectory())
            throw new IOException("重建提交备份目录失败: " + backup);
        if (Files.isSymbolicLink(backup.toPath()))
            throw new IOException("提交备份目录是符号链接，拒绝提交");
        // 备份将被修改/删除的原文件，哈希须与基线一致
        List<String> backupRels = new ArrayList<String>(diff.modified);
        backupRels.addAll(diff.deleted);
        for (String rel : backupRels) {
            checkCancel(o);
            File src = new File(workspace, rel);
            String h = copyAndHash(src, new File(backup, rel),
                    baseline.entries.get(rel).size);
            if (!h.equals(baseline.entries.get(rel).hash))
                throw new IOException("提交前备份哈希与基线不符（原区已变？）: "
                        + rel);
        }
        List<File> tmpTracker = new ArrayList<File>();
        try {
            // 删文件 -> 删目录（深先）-> 建目录（浅先）-> 写文件
            for (String rel : diff.deleted) {
                checkCancel(o);
                Files.deleteIfExists(new File(workspace, rel).toPath());
            }
            List<String> delDirs = new ArrayList<String>(diff.deletedDirs);
            Collections.sort(delDirs, new Comparator<String>() {
                public int compare(String a, String b) {
                    return b.length() - a.length();
                }
            });
            for (String rel : delDirs) {
                checkCancel(o);
                File d = new File(workspace, rel);
                if (d.isDirectory() && !Files.isSymbolicLink(d.toPath())) {
                    File[] kids = d.listFiles();
                    if (kids != null && kids.length > 0)
                        throw new IOException("待删目录非空（内含排除区/链接？）: "
                                + rel);
                    Files.deleteIfExists(d.toPath());
                }
            }
            List<String> addDirs = new ArrayList<String>(diff.addedDirs);
            Collections.sort(addDirs);
            for (String rel : addDirs) {
                checkCancel(o);
                File d = new File(workspace, rel);
                if (!d.mkdirs() && !d.isDirectory())
                    throw new IOException("建目录失败: " + rel);
            }
            List<String> writes = new ArrayList<String>(diff.added);
            writes.addAll(diff.modified);
            Collections.sort(writes);
            for (String rel : writes) {
                checkCancel(o);
                Entry a = after.entries.get(rel);
                atomicWrite(new File(work, rel), new File(workspace, rel),
                        a.hash, a.exec, a.mtime, a.perms, tmpTracker);
            }
            List<String> metaDirs = new ArrayList<String>(diff.addedDirs);
            metaDirs.addAll(diff.modifiedDirs);
            Collections.sort(metaDirs, new Comparator<String>() {
                public int compare(String a, String b) {
                    return b.length() - a.length();
                }
            });
            for (String rel : metaDirs) {
                Entry a = after.entries.get(rel);
                if (a != null)
                    applyMeta(new File(workspace, rel), a.mtime, a.perms);
            }
            // 提交后复核：原区哈希清单 == 隔离区期望（exec 位不符只明示）
            Manifest now = scan(workspace, true, null);
            Manifest exp = expectedAfter(baseline, after, diff);
            List<String> mismatch = changedPaths(exp, now);
            // 元数据只复核改动路径：提交 tmp+rename 本身会改父目录
            // mtime，未改动目录不因提交副作用误报不符
            List<String> metaCheck = new ArrayList<String>(writes);
            metaCheck.addAll(metaDirs);
            for (String rel : metaCheck) {
                Entry e1 = exp.entries.get(rel);
                Entry e2 = now.entries.get(rel);
                if (e1 != null && e2 != null && !e1.sameMeta(e2)
                        && !mismatch.contains(rel)) mismatch.add(rel);
            }
            if (!mismatch.isEmpty())
                throw new IOException("提交后复核不符: " + mismatch);
            List<String> execMismatch = new ArrayList<String>();
            for (String rel : writes) {
                Entry a = after.entries.get(rel);
                if (new File(workspace, rel).canExecute() != a.exec)
                    execMismatch.add(rel);
            }
            if (!execMismatch.isEmpty())
                notes.add("内容哈希复核一致，但可执行位未能落盘（文件系统"
                        + "限制）: " + execMismatch);
            r.committed = true; r.verified = true; r.ok = true;
            r.originalUnchanged = false;
            notes.add("已提交并逐文件哈希复核一致");
        } catch (Exception commitError) {
            // 回滚：删新增、删新增目录、恢复删除目录、备份恢复文件
            List<String> rbErrors = rollback(workspace, backup, baseline,
                    diff, tmpTracker);
            r.rolledBack = rbErrors.isEmpty();
            try { verifyOriginal(workspace, baseline, r); }
            catch (Exception ignored) {}
            if (commitError instanceof CancelledException) {
                r.cancelled = true;
                r.error = "提交期间取消，已回滚"
                        + (rbErrors.isEmpty() ? "" : "（回滚残留: "
                                + rbErrors + "）");
            } else {
                r.error = "提交失败已回滚: " + commitError.getMessage()
                        + (rbErrors.isEmpty() ? "" : "（回滚残留: "
                                + rbErrors + "）");
            }
            notes.add(r.originalUnchanged
                    ? "回滚后原区哈希与基线一致"
                    : "回滚后原区与基线仍有差异，见变化清单");
            if (!rbErrors.isEmpty() || !r.originalUnchanged) {
                r.sandboxPreserved = true;
                notes.add("回滚未完全成功，隔离区与 backup 恢复副本已保留: "
                        + r.sandboxDir.getAbsolutePath());
            }
        }
    }

    private static List<String> rollback(File workspace, File backup,
                                         Manifest baseline, Diff diff,
                                         List<File> tmpTracker) {
        List<String> errors = new ArrayList<String>();
        for (File t : tmpTracker) {
            try { Files.deleteIfExists(t.toPath()); }
            catch (Exception e) { errors.add(t.getAbsolutePath()); }
        }
        for (String rel : diff.added) {
            File f = new File(workspace, rel);
            try {
                if (!f.isDirectory() || Files.isSymbolicLink(f.toPath()))
                    Files.deleteIfExists(f.toPath());
            } catch (Exception e) { errors.add(rel); }
        }
        List<String> addDirs = new ArrayList<String>(diff.addedDirs);
        Collections.sort(addDirs, new Comparator<String>() {
            public int compare(String a, String b) {
                return b.length() - a.length();
            }
        });
        for (String rel : addDirs) {
            File d = new File(workspace, rel);
            try {
                if (d.isDirectory() && !Files.isSymbolicLink(d.toPath())) {
                    File[] kids = d.listFiles();
                    if (kids == null || kids.length == 0)
                        Files.deleteIfExists(d.toPath());
                    else errors.add(rel + "（回滚删目录非空）");
                }
            } catch (Exception e) { errors.add(rel); }
        }
        List<String> delDirs = new ArrayList<String>(diff.deletedDirs);
        Collections.sort(delDirs);
        for (String rel : delDirs) {
            File d = new File(workspace, rel);
            if (!d.isDirectory() && !d.mkdirs() && !d.isDirectory())
                errors.add(rel + "（回滚建目录失败）");
        }
        List<String> restores = new ArrayList<String>(diff.modified);
        restores.addAll(diff.deleted);
        List<File> rbTmp = new ArrayList<File>();
        for (String rel : restores) {
            try {
                Entry b = baseline.entries.get(rel);
                atomicWrite(new File(backup, rel), new File(workspace, rel),
                        b.hash, b.exec, b.mtime, b.perms, rbTmp);
            } catch (Exception e) {
                errors.add(rel + "（回滚恢复失败: " + e.getMessage() + "）");
            }
        }
        for (File t : rbTmp) {
            try { Files.deleteIfExists(t.toPath()); }
            catch (Exception ignored) {}
        }
        List<String> metaDirs = new ArrayList<String>(diff.modifiedDirs);
        metaDirs.addAll(diff.deletedDirs);
        Collections.sort(metaDirs, new Comparator<String>() {
            public int compare(String a, String b) {
                return b.length() - a.length();
            }
        });
        for (String rel : metaDirs) {
            Entry b = baseline.entries.get(rel);
            File d = new File(workspace, rel);
            if (b != null && d.isDirectory())
                applyMeta(d, b.mtime, b.perms);
        }
        return errors;
    }

    private static Result finish(Result r, List<String> notes, Options o) {
        // 清理隔离区（root 建的文件可能删不掉，残留明示不假装已清）。
        // 清理仍失败必须降格：partial=true、ok=false、残留路径进
        // notes+error+cleanupResidue；committed 保持真值（已提交就
        // 是已提交，调用方据 partial+committed 报 PARTIAL 不报未提交）。
        if (r.sandboxDir != null && r.sandboxOwned
                && !o.keepSandbox && !r.sandboxPreserved) {
            List<String> fails = deleteTree(r.sandboxDir);
            if (!fails.isEmpty()) {
                r.partial = true;
                r.cleanupFailed = true;
                r.ok = false;
                r.cleanupResidue.clear();
                r.cleanupResidue.addAll(fails);
                StringBuilder residue = new StringBuilder();
                residue.append("隔离区清理残留（可能 root 属主文件，")
                        .append("chmod u+rwx 重试后仍未删）: ")
                        .append(r.sandboxDir.getAbsolutePath())
                        .append(" 未删 ").append(fails.size()).append(" 项");
                int show = Math.min(fails.size(), 20);
                for (int i = 0; i < show; i++)
                    residue.append("\n  残留 ").append(fails.get(i));
                if (fails.size() > show)
                    residue.append("\n  …（其余 ")
                            .append(fails.size() - show).append(" 项省略）");
                notes.add(residue.toString());
                String errNote = "隔离区清理残留未删 " + fails.size()
                        + " 项: " + fails.get(0)
                        + (fails.size() > 1
                            ? " 等（全部残留路径见报告）" : "");
                r.error = r.error == null || r.error.isEmpty()
                        ? errNote : r.error + "；" + errNote;
            }
        } else if (r.sandboxDir != null && r.sandboxOwned
                && (o.keepSandbox || r.sandboxPreserved)) {
            notes.add("隔离区保留: " + r.sandboxDir.getAbsolutePath());
        }
        StringBuilder sb = new StringBuilder();
        sb.append("[sandbox] ");
        if (!r.executed) sb.append("未执行");
        else if (r.committed) sb.append("已提交");
        else if (r.rolledBack) sb.append("已回滚");
        else sb.append("未提交");
        if (r.partial)
            sb.append("（部分成功 partial：")
              .append(r.committed
                    ? "改动已提交，但隔离区清理残留"
                    : "隔离区清理残留")
              .append("，ok=false）");
        sb.append(r.executed ? " 副本 " : " 工作区 ")
          .append(r.copiedFiles).append(" 文件/")
          .append(r.copiedBytes).append(" 字节");
        if (r.executed) {
            sb.append(" diff 新增 ").append(r.diff.added.size())
              .append(" 修改 ").append(r.diff.modified.size())
              .append(" 删除 ").append(r.diff.deleted.size())
              .append(" 新增目录 ").append(r.diff.addedDirs.size())
              .append(" 删除目录 ").append(r.diff.deletedDirs.size())
              .append(" 目录元数据 ").append(r.diff.modifiedDirs.size())
              .append(" 改动 ").append(r.diff.changeBytes).append(" 字节");
        }
        if (r.verified)
            sb.append("；提交复核一致（非排除区；排除区未校验）");
        else if (r.originalChecked)
            sb.append(r.originalUnchanged
                    ? "；非排除区原区哈希前后一致（排除区未校验）"
                    : "；非排除区原区哈希已变化（见清单；排除区未校验）");
        else if (r.executed || r.copiedFiles > 0)
            sb.append("；原区未校验（基线未完整或未执行校验，不下污染结论）");
        sb.append("\n[sandbox] 边界：相对路径改动走隔离副本；绝对路径写出"
                + "隔离区（原区绝对路径//sdcard/root 写系统区）不在保护内，"
                + "非排除区只能事后哈希发现；排除区 out/.snapshots/.sandbox"
                + " 不复制不提交且未校验；后台确认边界：命令主动清/改 "
                + "env 标记（unset/env -i/改 APK_SANDBOX_WORK）后 setsid "
                + "逃逸测不到，非 root 命令内 su 提权派生的后台在调用方 "
                + "workingSu 未知时同 uid 扫描也测不到（已知 workingSu 时"
                + "调用方另补 su 标记/进程组检查，查不了按未确认拒绝）；"
                + "提交复核只保证复核时刻无已确认存活后台且原区哈希"
                + "一致，不保证复核之后逃逸进程不再写入");
        String s;
        s = cappedList("[sandbox] 新增", r.diff.added);
        if (!s.isEmpty()) sb.append("\n").append(s);
        s = cappedList("[sandbox] 修改", r.diff.modified);
        if (!s.isEmpty()) sb.append("\n").append(s);
        s = cappedList("[sandbox] 删除", r.diff.deleted);
        if (!s.isEmpty()) sb.append("\n").append(s);
        s = cappedList("[sandbox] 新增目录", r.diff.addedDirs);
        if (!s.isEmpty()) sb.append("\n").append(s);
        s = cappedList("[sandbox] 删除目录", r.diff.deletedDirs);
        if (!s.isEmpty()) sb.append("\n").append(s);
        s = cappedList("[sandbox] 目录元数据", r.diff.modifiedDirs);
        if (!s.isEmpty()) sb.append("\n").append(s);
        s = cappedList("[sandbox] 未复制的符号链接（不跟随）",
                r.skippedSymlinks);
        if (!s.isEmpty()) sb.append("\n").append(s);
        s = cappedList("[sandbox] 未复制的特殊文件", r.skippedSpecial);
        if (!s.isEmpty()) sb.append("\n").append(s);
        s = cappedList("[sandbox] 原区变化清单", r.originalChanged);
        if (!s.isEmpty()) sb.append("\n").append(s);
        for (String n : notes) sb.append("\n[sandbox] ").append(n);
        if (!r.error.isEmpty()) sb.append("\n[sandbox] ").append(r.error);
        r.report = sb.toString();
        return r;
    }
}

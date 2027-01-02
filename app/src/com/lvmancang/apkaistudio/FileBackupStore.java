package com.lvmancang.apkaistudio;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** v9.0.15 Java 文件级备份与恢复（任务书版本四）。
 *  备份正文存应用私有目录 files/transactions/{taskId}/{txId}/，
 *  前端只留索引（路径/哈希/大小/状态），不再把正文塞 localStorage。
 *  纯 Java 无 Android 依赖，可桌面单测；目录由调用方（MainActivity
 *  getFilesDir）生成，前端不能传入任意备份绝对路径。
 *
 *  布局：{root}/{taskId}/{txId}/meta.tsv   记录（追加式，最新行生效）
 *        {root}/{taskId}/{txId}/files/{seq}.bak  正文（目录为 {seq}.bak/ 树）
 *        {root}/{taskId}/{txId}/KEEP       用户标记保留（清理永不删）
 *        {root}/audit.log                   清理/恢复审计
 *  meta 行（TSV，字段反斜杠转义）：seq taskId txId type path exists size
 *    sha256 createdAt state postExists postHash tool linkTarget
 *  type=file|absent|link|dir；state=backed_up|committed|failed|
 *    needs_recovery|rolled_back|blocked。
 *  备份：流式复制+流式 SHA-256 到临时文件，fsync，复核源未变，
 *    原子移动到正式位置后才写 meta；任一步失败 fail-closed 无残留记录。
 *  恢复：先验备份哈希，再核当前文件与 postHash/before 一致，
 *    外部修改冲突拒绝静默覆盖并标 needs_recovery；恢复经目标旁
 *    临时文件校验后原子替换。 */
public final class FileBackupStore {
    private FileBackupStore() {}

    public static volatile long capBytes = 512L * 1024 * 1024;
    public static volatile long reserveBytes = 16L * 1024 * 1024;
    public static volatile long retentionMillis = 7L * 24 * 3600 * 1000;

    public static final class Rec {
        public int seq; public String taskId = "", txId = "", type = "",
                path = "", sha256 = "", state = "", postHash = "",
                tool = "", linkTarget = "";
        public boolean exists, postExists, corrupt;
        public long size, createdAt;
        public String toLine() {
            return seq + "\t" + esc(taskId) + "\t" + esc(txId) + "\t"
                    + esc(type) + "\t" + esc(path) + "\t" + (exists ? 1 : 0)
                    + "\t" + size + "\t" + esc(sha256) + "\t" + createdAt
                    + "\t" + esc(state) + "\t" + (postExists ? 1 : 0) + "\t"
                    + esc(postHash) + "\t" + esc(tool) + "\t"
                    + esc(linkTarget) + "\n";
        }
    }

    static String esc(String s) {
        return String.valueOf(s == null ? "" : s).replace("\\", "\\\\")
                .replace("\t", "\\t").replace("\n", "\\n").replace("\r", "\\r");
    }
    static String unesc(String s) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char n = s.charAt(++i);
                b.append(n == 't' ? '\t' : n == 'n' ? '\n' : n == 'r' ? '\r' : n);
            } else b.append(c);
        }
        return b.toString();
    }

    /** task/tx 标识只允许安全字符，防目录穿越；空 task 归一为 _notask。 */
    public static String safeId(String id, boolean allowEmpty) throws IOException {
        String s = id == null ? "" : id.trim();
        if (s.isEmpty()) {
            if (allowEmpty) return "_notask";
            throw new IOException("事务标识为空，拒绝备份");
        }
        if (s.length() > 128 || !s.matches("[A-Za-z0-9._-]+")
                || s.contains("..") || s.startsWith("."))
            throw new IOException("非法标识（防路径穿越）: " + s);
        return s;
    }

    static File txDir(File root, String taskId, String txId) throws IOException {
        File d = new File(new File(root, safeId(taskId, true)),
                safeId(txId, false));
        String rp = root.getCanonicalPath();
        if (!d.getCanonicalPath().startsWith(rp + File.separator))
            throw new IOException("备份目录越界: " + d);
        return d;
    }

    public static synchronized long totalBytes(File root) {
        return treeSize(root);
    }
    static long treeSize(File f) {
        if (f == null || !f.exists()) return 0;
        if (Files.isSymbolicLink(f.toPath())) return 0;
        if (f.isFile()) return f.length();
        long s = 0; File[] fs = f.listFiles();
        if (fs != null) for (File c : fs) s += treeSize(c);
        return s;
    }

    static String sha256Stream(File f) throws IOException {
        MessageDigest md;
        try { md = MessageDigest.getInstance("SHA-256"); }
        catch (Exception e) { throw new IOException(e); }
        FileInputStream in = new FileInputStream(f);
        try {
            byte[] buf = new byte[65536]; int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        } finally { in.close(); }
        return hex(md.digest());
    }
    static String hex(byte[] d) {
        StringBuilder sb = new StringBuilder();
        for (byte b : d) sb.append(String.format("%02x", b & 0xff));
        return sb.toString();
    }
    /** 目录树哈希：相对路径+大小+文件哈希排序后摘要（流式逐文件）。 */
    static String treeHash(File dir) throws IOException {
        List<String> rels = new ArrayList<String>();
        collect(dir, dir, rels);
        Collections.sort(rels);
        MessageDigest md;
        try { md = MessageDigest.getInstance("SHA-256"); }
        catch (Exception e) { throw new IOException(e); }
        for (String rel : rels) {
            File f = new File(dir, rel);
            String line = rel + "\t" + (Files.isSymbolicLink(f.toPath())
                    ? "link:" + Files.readSymbolicLink(f.toPath())
                    : f.isDirectory() ? "dir"
                    : f.length() + ":" + sha256Stream(f)) + "\n";
            md.update(line.getBytes("UTF-8"));
        }
        return hex(md.digest());
    }
    static void collect(File base, File cur, List<String> out) {
        File[] fs = cur.listFiles();
        if (fs == null) return;
        for (File f : fs) {
            String rel = base.toURI().relativize(f.toURI()).getPath();
            out.add(rel);
            if (f.isDirectory() && !Files.isSymbolicLink(f.toPath()))
                collect(base, f, out);
        }
    }

    /** 流式复制并同时算哈希；返回 {size, sha256}。 */
    static String[] copyHash(File src, File dstTmp) throws IOException {
        MessageDigest md;
        try { md = MessageDigest.getInstance("SHA-256"); }
        catch (Exception e) { throw new IOException(e); }
        long size = 0;
        FileInputStream in = new FileInputStream(src);
        try {
            FileOutputStream out = new FileOutputStream(dstTmp);
            try {
                byte[] buf = new byte[65536]; int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n); md.update(buf, 0, n); size += n;
                }
                out.flush(); out.getFD().sync();
            } finally { out.close(); }
        } finally { in.close(); }
        return new String[]{String.valueOf(size), hex(md.digest())};
    }
    static void copyTree(File src, File dst) throws IOException {
        if (Files.isSymbolicLink(src.toPath())) {
            Files.createSymbolicLink(dst.toPath(),
                    Files.readSymbolicLink(src.toPath()));
            return;
        }
        if (src.isDirectory()) {
            if (!dst.mkdirs() && !dst.isDirectory())
                throw new IOException("备份目录创建失败: " + dst);
            File[] fs = src.listFiles();
            if (fs != null) for (File c : fs)
                copyTree(c, new File(dst, c.getName()));
            return;
        }
        File tmp = new File(dst.getParentFile(), dst.getName() + ".tmp");
        copyHash(src, tmp);
        Files.move(tmp.toPath(), dst.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING);
    }
    static void deleteTree(File f) {
        if (f == null || !f.exists() && !Files.isSymbolicLink(f.toPath()))
            return;
        if (f.isDirectory() && !Files.isSymbolicLink(f.toPath())) {
            File[] fs = f.listFiles();
            if (fs != null) for (File c : fs) deleteTree(c);
        }
        f.delete();
    }
    static void appendLine(File f, String line) throws IOException {
        File p = f.getParentFile();
        if (p != null && !p.isDirectory() && !p.mkdirs())
            throw new IOException("备份目录不可写: " + p);
        FileOutputStream o = new FileOutputStream(f, true);
        try { o.write(line.getBytes("UTF-8")); o.flush(); o.getFD().sync(); }
        finally { o.close(); }
    }
    static void audit(File root, String msg) {
        try { appendLine(new File(root, "audit.log"),
                System.currentTimeMillis() + "\t" + esc(msg) + "\n"); }
        catch (Exception ignored) {}
    }

    static List<Rec> readMeta(File dir) {
        Map<Integer, Rec> latest = new LinkedHashMap<Integer, Rec>();
        File meta = new File(dir, "meta.tsv");
        if (!meta.isFile()) return new ArrayList<Rec>();
        try {
            String text = new String(Files.readAllBytes(meta.toPath()), "UTF-8");
            for (String line : text.split("\n")) {
                if (line.isEmpty()) continue;
                String[] c = line.split("\t", -1);
                Rec r = new Rec();
                if (c.length < 14) { r.corrupt = true; r.seq = -1;
                    r.state = "needs_recovery"; latest.put(-1 - latest.size(), r);
                    continue; }
                try {
                    r.seq = Integer.parseInt(c[0]);
                    r.taskId = unesc(c[1]); r.txId = unesc(c[2]);
                    r.type = unesc(c[3]); r.path = unesc(c[4]);
                    r.exists = "1".equals(c[5]);
                    r.size = Long.parseLong(c[6]); r.sha256 = unesc(c[7]);
                    r.createdAt = Long.parseLong(c[8]); r.state = unesc(c[9]);
                    r.postExists = "1".equals(c[10]); r.postHash = unesc(c[11]);
                    r.tool = unesc(c[12]); r.linkTarget = unesc(c[13]);
                } catch (Exception e) { r.corrupt = true; r.state = "needs_recovery"; }
                latest.put(r.seq, r);
            }
        } catch (Exception e) {
            Rec r = new Rec(); r.corrupt = true; r.seq = -1;
            r.state = "needs_recovery";
            latest.put(-1, r);
        }
        List<Rec> out = new ArrayList<Rec>(latest.values());
        Collections.sort(out, new Comparator<Rec>() {
            public int compare(Rec a, Rec b) { return a.seq - b.seq; }
        });
        return out;
    }

    /** 捕获修改前状态。成功返回记录行（TSV），失败抛错且不留记录。 */
    public static synchronized Rec capture(File root, String taskId,
            String txId, String path, String tool) throws IOException {
        if (path == null || path.isEmpty())
            throw new IOException("备份目标路径为空，拒绝");
        File target = new File(path);
        if (!target.isAbsolute())
            throw new IOException("备份目标须绝对路径: " + path);
        // 备份区自身不备份（防递归膨胀/自引用）
        String rp = root.getCanonicalPath();
        String tp = target.getCanonicalPath();
        if (tp.equals(rp) || tp.startsWith(rp + File.separator))
            throw new IOException("目标在备份区内，拒绝备份: " + path);
        File dir = txDir(root, taskId, txId);
        List<Rec> old = readMeta(dir);
        for (Rec r : old)
            if (r.corrupt) throw new IOException("备份元数据损坏，拒绝继续: " + dir);
        int seq = 0;
        for (Rec r : old) seq = Math.max(seq, r.seq + 1);

        Rec rec = new Rec();
        rec.seq = seq; rec.taskId = safeId(taskId, true);
        rec.txId = safeId(txId, false); rec.path = path;
        rec.tool = tool == null ? "" : tool;
        rec.createdAt = System.currentTimeMillis();
        rec.state = "backed_up";

        boolean link = Files.isSymbolicLink(target.toPath());
        if (link) {
            rec.type = "link"; rec.exists = true;
            rec.linkTarget = String.valueOf(
                    Files.readSymbolicLink(target.toPath()));
            rec.size = 0;
            rec.sha256 = hex(sha256Bytes(("link:" + rec.linkTarget)
                    .getBytes("UTF-8")));
        } else if (!target.exists()) {
            rec.type = "absent"; rec.exists = false; rec.size = 0;
            rec.sha256 = "";
        } else if (target.isDirectory()) {
            rec.type = "dir"; rec.exists = true;
            rec.size = treeSize(target);
        } else if (target.isFile()) {
            rec.type = "file"; rec.exists = true;
            rec.size = target.length();
        } else {
            throw new IOException("特殊文件不可备份，拒绝修改: " + path);
        }

        // 容量/空间 fail-closed：先尝试清理合格旧备份再判
        if (rec.size > 0) {
            long usable = root.getUsableSpace();
            if (usable > 0 && usable < rec.size + reserveBytes)
                throw new IOException("存储空间不足（可用 " + usable
                        + "，需备份 " + rec.size + "+预留 " + reserveBytes
                        + "），拒绝修改 " + path);
            if (totalBytes(root) + rec.size > capBytes) {
                cleanup(root, retentionMillis, capBytes,
                        System.currentTimeMillis());
                if (totalBytes(root) + rec.size > capBytes)
                    throw new IOException("备份容量超上限 " + capBytes
                            + " 且无可清理旧备份，拒绝修改 " + path);
            }
        }

        File files = new File(dir, "files");
        if (!files.isDirectory() && !files.mkdirs())
            throw new IOException("备份目录不可写: " + files);
        File dst = new File(files, seq + ".bak");
        try {
            if ("file".equals(rec.type)) {
                long mtime = target.lastModified(), len = target.length();
                File tmp = new File(files, seq + ".bak.tmp");
                String[] sh = copyHash(target, tmp);
                if (target.length() != len
                        || target.lastModified() != mtime
                        || Long.parseLong(sh[0]) != len) {
                    tmp.delete();
                    throw new IOException("备份期间源文件被修改，拒绝: " + path);
                }
                rec.size = len; rec.sha256 = sh[1];
                Files.move(tmp.toPath(), dst.toPath(),
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
                if (!rec.sha256.equals(sha256Stream(dst)))
                    throw new IOException("备份落盘哈希不一致，拒绝: " + path);
            } else if ("dir".equals(rec.type)) {
                File tmpDir = new File(files, seq + ".bak.tmpdir");
                deleteTree(tmpDir);
                copyTree(target, tmpDir);
                rec.sha256 = treeHash(tmpDir);
                if (!rec.sha256.equals(treeHash(target))) {
                    deleteTree(tmpDir);
                    throw new IOException("目录备份期间源被修改，拒绝: " + path);
                }
                Files.move(tmpDir.toPath(), dst.toPath(),
                        StandardCopyOption.ATOMIC_MOVE);
            }
            appendLine(new File(dir, "meta.tsv"), rec.toLine());
        } catch (IOException e) {
            deleteTree(dst);
            deleteTree(new File(files, seq + ".bak.tmp"));
            deleteTree(new File(files, seq + ".bak.tmpdir"));
            throw e;
        }
        return rec;
    }
    static byte[] sha256Bytes(byte[] d) throws IOException {
        try { return MessageDigest.getInstance("SHA-256").digest(d); }
        catch (Exception e) { throw new IOException(e); }
    }

    /** 写后登记：postHash 由 Java 实测当前文件，不信前端自填。 */
    public static synchronized Rec mark(File root, String taskId,
            String txId, String path, String state) throws IOException {
        if (!("committed".equals(state) || "failed".equals(state)
                || "needs_recovery".equals(state) || "blocked".equals(state)))
            throw new IOException("非法备份状态: " + state);
        File dir = txDir(root, taskId, txId);
        Rec found = null;
        for (Rec r : readMeta(dir)) if (path != null && path.equals(r.path))
            found = r;
        if (found == null)
            throw new IOException("无此备份记录，拒绝登记: " + path);
        if ("rolled_back".equals(found.state))
            throw new IOException("已回滚记录不可再登记: " + path);
        File target = new File(path);
        found.postExists = target.exists()
                || Files.isSymbolicLink(target.toPath());
        found.postHash = currentHash(target);
        found.state = state;
        appendLine(new File(dir, "meta.tsv"), found.toLine());
        return found;
    }
    static String currentHash(File target) throws IOException {
        if (Files.isSymbolicLink(target.toPath()))
            return hex(sha256Bytes(("link:" + Files.readSymbolicLink(
                    target.toPath())).getBytes("UTF-8")));
        if (!target.exists()) return "";
        if (target.isDirectory()) return treeHash(target);
        if (target.isFile()) return sha256Stream(target);
        return "";
    }

    /** 列出索引（不含正文）。taskId 空=全部。 */
    public static synchronized List<Rec> list(File root, String taskId)
            throws IOException {
        List<Rec> out = new ArrayList<Rec>();
        File[] tasks = (taskId == null || taskId.isEmpty())
                ? root.listFiles()
                : new File[]{new File(root, safeId(taskId, true))};
        if (tasks == null) return out;
        for (File t : tasks) {
            if (!t.isDirectory()) continue;
            File[] txs = t.listFiles();
            if (txs == null) continue;
            for (File tx : txs)
                if (tx.isDirectory()) out.addAll(readMeta(tx));
        }
        return out;
    }

    /** 回滚一个事务（逆序）。冲突项拒绝覆盖标 needs_recovery，
     *  其余项照常；返回逐项报告，含 NEEDS_RECOVERY 字样即部分失败。 */
    public static synchronized String rollback(File root, String taskId,
            String txId) throws IOException {
        File dir = txDir(root, taskId, txId);
        List<Rec> recs = readMeta(dir);
        if (recs.isEmpty()) return "无备份可回滚";
        File journal = new File(dir, "rollback.journal");
        appendLine(journal, "begin\t" + System.currentTimeMillis() + "\n");
        List<String> results = new ArrayList<String>();
        boolean bad = false;
        for (int i = recs.size() - 1; i >= 0; i--) {
            Rec r = recs.get(i);
            if ("rolled_back".equals(r.state)) continue;
            try {
                if (r.corrupt) throw new IOException("备份元数据损坏，拒绝回滚");
                rollbackOne(dir, r);
                r.state = "rolled_back";
                appendLine(new File(dir, "meta.tsv"), r.toLine());
                appendLine(journal, "done\t" + r.seq + "\n");
                results.add(r.path + " ✓");
            } catch (Exception e) {
                bad = true;
                try {
                    r.state = "needs_recovery";
                    appendLine(new File(dir, "meta.tsv"), r.toLine());
                } catch (Exception ignored) {}
                results.add(r.path + " ✗ " + e.getMessage());
            }
        }
        appendLine(journal, (bad ? "partial" : "end") + "\t"
                + System.currentTimeMillis() + "\n");
        audit(root, "rollback " + taskId + "/" + txId + " "
                + (bad ? "NEEDS_RECOVERY" : "OK") + " " + results);
        if (results.isEmpty()) return "无备份可回滚";
        return (bad ? "回滚部分失败（NEEDS_RECOVERY）：" : "已回滚 ")
                + join(results, "；");
    }
    static String join(List<String> xs, String sep) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < xs.size(); i++) {
            if (i > 0) b.append(sep);
            b.append(xs.get(i));
        }
        return b.toString();
    }

    static void rollbackOne(File dir, Rec r) throws IOException {
        File target = new File(r.path);
        File bak = new File(new File(dir, "files"), r.seq + ".bak");
        // 1) 备份完整性
        if ("file".equals(r.type)) {
            if (!bak.isFile()) throw new IOException("备份正文缺失，拒绝回滚");
            if (!r.sha256.equals(sha256Stream(bak)))
                throw new IOException("备份哈希不一致（疑损坏），拒绝回滚");
        } else if ("dir".equals(r.type)) {
            if (!bak.isDirectory()) throw new IOException("目录备份缺失，拒绝回滚");
            if (!r.sha256.equals(treeHash(bak)))
                throw new IOException("目录备份哈希不一致，拒绝回滚");
        }
        // 2) 当前状态冲突检测：须等于 postHash 或已等于 before
        String cur = currentHash(target);
        boolean curExists = target.exists()
                || Files.isSymbolicLink(target.toPath());
        if (!r.postHash.isEmpty() || r.postExists) {
            if (curExists != r.postExists
                    || (curExists && !cur.equals(r.postHash)
                        && !cur.equals(r.sha256)))
                throw new IOException("当前文件已被外部修改（哈希冲突），拒绝盲目覆盖");
        } else if (curExists && !cur.equals(r.sha256)
                && !"backed_up".equals(r.state)) {
            throw new IOException("当前文件与备份不一致且无写后记录，拒绝覆盖");
        }
        // 3) 恢复
        if ("absent".equals(r.type)) {
            if (curExists) deleteTree(target);
            if (target.exists() || Files.isSymbolicLink(target.toPath()))
                throw new IOException("新建文件删除失败: " + r.path);
            return;
        }
        File parent = target.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs())
            throw new IOException("目标父目录不可建: " + parent);
        if (parent != null && Files.isSymbolicLink(parent.toPath()))
            throw new IOException("目标父目录是符号链接，拒绝写穿: " + parent);
        if ("link".equals(r.type)) {
            deleteTree(target);
            Files.createSymbolicLink(target.toPath(),
                    new File(r.linkTarget).toPath());
        } else if ("file".equals(r.type)) {
            File tmp = new File(parent, target.getName() + ".restore-tmp");
            String[] sh;
            try { sh = copyHash(bak, tmp); }
            catch (IOException e) {
                // 9.1.3 阶段5：写入中断/磁盘满不留 .restore-tmp 残留
                // （tmp 若为符号链接只删链接本身，不跟随）
                tmp.delete();
                throw e;
            }
            if (!r.sha256.equals(sh[1])) {
                tmp.delete();
                throw new IOException("恢复临时文件哈希不一致，未替换");
            }
            if (target.isDirectory()
                    && !Files.isSymbolicLink(target.toPath()))
                deleteTree(target);
            Files.move(tmp.toPath(), target.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } else if ("dir".equals(r.type)) {
            File staging = new File(parent,
                    target.getName() + ".restore-tmpdir");
            deleteTree(staging);
            try { copyTree(bak, staging); }
            catch (IOException e) { deleteTree(staging); throw e; }
            if (!r.sha256.equals(treeHash(staging))) {
                deleteTree(staging);
                throw new IOException("目录恢复临时副本哈希不一致，未替换");
            }
            deleteTree(target);
            Files.move(staging.toPath(), target.toPath(),
                    StandardCopyOption.ATOMIC_MOVE);
        }
        if (!r.sha256.equals(currentHash(target)))
            throw new IOException("回滚后哈希不一致: " + r.path);
    }

    public static synchronized void setKeep(File root, String taskId,
            String txId, boolean keep) throws IOException {
        File dir = txDir(root, taskId, txId);
        if (!dir.isDirectory()) throw new IOException("事务不存在: " + txId);
        File k = new File(dir, "KEEP");
        if (keep) appendLine(k, System.currentTimeMillis() + "\n");
        else k.delete();
    }

    /** 清理：只删全终态（committed/rolled_back/failed）且超保留期、
     *  无 KEEP 的事务；backed_up/needs_recovery/blocked/损坏永不删。
     *  超容量时按年龄从旧到新删合格者至容量内（仍受保留期约束，
     *  除非 cap 压力且已超保留期）。返回审计串。 */
    public static synchronized String cleanup(File root, long retention,
            long cap, long now) {
        int removed = 0; long freed = 0; int kept = 0;
        List<File[]> cands = new ArrayList<File[]>();
        File[] tasks = root.listFiles();
        if (tasks != null) for (File t : tasks) {
            if (!t.isDirectory()) continue;
            File[] txs = t.listFiles();
            if (txs == null) continue;
            for (File tx : txs) {
                if (!tx.isDirectory()) continue;
                List<Rec> recs = readMeta(tx);
                boolean eligible = !recs.isEmpty()
                        && !new File(tx, "KEEP").exists();
                long newest = 0;
                for (Rec r : recs) {
                    newest = Math.max(newest, r.createdAt);
                    if (r.corrupt || !("committed".equals(r.state)
                            || "rolled_back".equals(r.state)
                            || "failed".equals(r.state)))
                        eligible = false;
                }
                if (eligible && now - newest >= retention)
                    cands.add(new File[]{tx});
                else kept++;
            }
        }
        Collections.sort(cands, new Comparator<File[]>() {
            public int compare(File[] a, File[] b) {
                return Long.compare(a[0].lastModified(), b[0].lastModified());
            }
        });
        for (File[] c : cands) {
            long sz = treeSize(c[0]);
            deleteTree(c[0]);
            if (!c[0].exists()) { removed++; freed += sz; }
        }
        String msg = "cleanup removed=" + removed + " freed=" + freed
                + " kept=" + kept + " total=" + totalBytes(root)
                + " cap=" + cap;
        audit(root, msg);
        return msg;
    }

    /** 启动恢复：清临时残留；rollback.journal 未 end 的事务标
     *  needs_recovery（恢复中断副作用不确定，不假装完成）。 */
    public static synchronized String recover(File root) {
        int tmp = 0, interrupted = 0;
        File[] tasks = root.listFiles();
        if (tasks != null) for (File t : tasks) {
            if (!t.isDirectory()) continue;
            File[] txs = t.listFiles();
            if (txs == null) continue;
            for (File tx : txs) {
                if (!tx.isDirectory()) continue;
                File files = new File(tx, "files");
                File[] fs = files.listFiles();
                if (fs != null) for (File f : fs)
                    if (f.getName().endsWith(".tmp")
                            || f.getName().endsWith(".tmpdir")) {
                        deleteTree(f); tmp++;
                    }
                File j = new File(tx, "rollback.journal");
                if (j.isFile()) {
                    try {
                        String text = new String(Files.readAllBytes(
                                j.toPath()), "UTF-8");
                        String last = "";
                        for (String line : text.split("\n"))
                            if (!line.isEmpty()) last = line;
                        if (last.startsWith("begin") || last.startsWith("done")) {
                            for (Rec r : readMeta(tx)) {
                                if (!"rolled_back".equals(r.state)) {
                                    r.state = "needs_recovery";
                                    appendLine(new File(tx, "meta.tsv"),
                                            r.toLine());
                                }
                            }
                            appendLine(j, "partial\t"
                                    + System.currentTimeMillis()
                                    + "\trecovered\n");
                            interrupted++;
                        }
                    } catch (Exception ignored) {}
                }
            }
        }
        String msg = "recover tmpCleaned=" + tmp
                + " interruptedRollback=" + interrupted
                + " total=" + totalBytes(root);
        audit(root, msg);
        return msg;
    }

    public static synchronized String status(File root) throws IOException {
        List<Rec> all = list(root, "");
        int nr = 0;
        for (Rec r : all) if ("needs_recovery".equals(r.state)) nr++;
        return "totalBytes=" + totalBytes(root) + " capBytes=" + capBytes
                + " usableBytes=" + root.getUsableSpace()
                + " records=" + all.size() + " needsRecovery=" + nr
                + " retentionMillis=" + retentionMillis;
    }
}

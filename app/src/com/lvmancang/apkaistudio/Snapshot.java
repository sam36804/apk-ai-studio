package com.lvmancang.apkaistudio;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * 工作区增量快照（纯 Java，无 Android 依赖，Java 8）。
 *
 * 原理：begin 时只记录全部文件的相对路径+大小+SHA256（不复制内容）；
 * 真正要改某个文件前调用 captureBefore，这时才把旧内容复制进快照
 * （新增文件只记一笔 added）。回滚时恢复已捕获文件、删除新增文件；
 * 没捕获就被改/删的文件明确报告无法恢复，不假装成功。
 *
 * 目录布局：
 *   ws/.snapshots/<id>/meta.properties   任务前文件清单（自定义行格式，见下）
 *   ws/.snapshots/<id>/captured.txt      captureBefore 记录：C/A/X + 转义相对路径
 *   ws/.snapshots/<id>/files/<rel>       已捕获的旧内容
 *
 * meta.properties 行格式（UTF-8，字段以 Tab 分隔，路径/label 做反斜杠转义：
 * \\ \t \n \r，避免引入 org.json 依赖、方便桌面测试）：
 *   #snapshot v1
 *   id=<id>
 *   time=<epochMillis>
 *   label=<转义后的 label>
 *   file<Tab><size><Tab><sha256hex><Tab><转义后的相对路径>
 *
 * 排除范围（begin/changes/capture 一致）：顶层 out/、.snapshots/、.opened。
 * 符号链接不跟随、不记录（避免指到工作区外）。
 *
 * 所有公开方法不抛受检异常；IO 失败抛 RuntimeException，路径越界抛
 * IllegalArgumentException。方法均 synchronized，避免并发写坏快照。
 */
public class Snapshot {

    private static final String SNAP_DIR = ".snapshots";
    private static final String META = "meta.properties";
    private static final String CAPTURED = "captured.txt";
    private static final String FILES = "files";

    // ---------------- 公开 API ----------------

    /** 建快照，返回 id（时间戳，字典序即时间序）。 */
    public static synchronized String begin(File ws, String label) {
        File root = requireWs(ws);
        Map<String, Entry> files = scan(root);
        File snapRoot = new File(root, SNAP_DIR);
        mkdirs(snapRoot);
        String base = new SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US)
                .format(new Date());
        String id = base;
        int suffix = 1;
        while (new File(snapRoot, id).exists()) id = base + "-" + (suffix++);
        File dir = new File(snapRoot, id);
        mkdirs(new File(dir, FILES));
        long now = System.currentTimeMillis();
        StringBuilder sb = new StringBuilder();
        sb.append("#snapshot v1\n");
        sb.append("id=").append(id).append('\n');
        sb.append("time=").append(now).append('\n');
        sb.append("label=").append(escape(label == null ? "" : label)).append('\n');
        for (Map.Entry<String, Entry> e : files.entrySet()) {
            sb.append("file\t").append(e.getValue().size).append('\t')
                    .append(e.getValue().sha256).append('\t')
                    .append(escape(e.getKey())).append('\n');
        }
        writeText(new File(dir, META), sb.toString());
        writeText(new File(dir, CAPTURED), "");
        return id;
    }

    /**
     * 改/删 target 之前调用。target 在 ws 内且未捕获时：
     * 任务前存在且内容未变 -> 复制旧内容进快照（C）；
     * 任务前不存在 -> 记录 added（A，回滚时删除）；
     * 任务前存在但已被改/删（来不及捕获）-> 记录 X，回滚时报告无法恢复。
     * 同一文件多次调用只存第一次。target 是目录时递归捕获其下全部文件。
     * target 在排除范围（out/、.snapshots/、.opened）内时直接忽略；
     * target 在 ws 外抛 IllegalArgumentException。
     */
    public static synchronized void captureBefore(File ws, String snapId, File target) {
        File root = requireWs(ws);
        File dir = snapDir(root, snapId);
        if (target == null) throw new IllegalArgumentException("target 为空");
        String rel = relOf(root, target); // 越界在此抛异常
        if (rel.isEmpty()) { // target 就是工作区根：捕获全部
            captureRel(root, dir, null);
            return;
        }
        if (isExcluded(rel)) return;
        File f = new File(root, rel);
        if (f.isDirectory()) {
            captureRel(root, dir, rel);
        } else {
            Map<String, String> captured = readCaptured(dir);
            captureOne(root, dir, rel, readMeta(dir), captured);
            writeCaptured(dir, captured);
        }
    }

    /**
     * 对比当前与快照，返回变化行（按相对路径排序）：
     *   "A\t<rel>\t可回滚" 新增（回滚即删除）
     *   "D\t<rel>\t可回滚/不可回滚" 删除（已捕获旧内容才可回滚）
     *   "M\t<rel>\t可回滚/不可回滚" 修改（同上）
     */
    public static synchronized List<String> changes(File ws, String snapId) {
        File root = requireWs(ws);
        File dir = snapDir(root, snapId);
        Meta meta = readMeta(dir);
        Map<String, String> captured = readCaptured(dir);
        Map<String, Entry> now = scan(root);
        List<String> out = new ArrayList<String>();
        // 并集排序
        Map<String, Boolean> keys = new TreeMap<String, Boolean>();
        for (String k : meta.files.keySet()) keys.put(k, Boolean.TRUE);
        for (String k : now.keySet()) keys.put(k, Boolean.TRUE);
        for (String rel : keys.keySet()) {
            Entry before = meta.files.get(rel);
            Entry cur = now.get(rel);
            if (before == null) {
                out.add("A\t" + rel + "\t可回滚");
            } else if (cur == null) {
                out.add("D\t" + rel + "\t" + (hasCopy(dir, rel, captured)
                        ? "可回滚" : "不可回滚"));
            } else if (before.size != cur.size
                    || !before.sha256.equals(cur.sha256)) {
                out.add("M\t" + rel + "\t" + (hasCopy(dir, rel, captured)
                        ? "可回滚" : "不可回滚"));
            }
        }
        return out;
    }

    /**
     * 回滚单个文件。返回 "OK ..." 或 "ERROR ..."（无法恢复时说明原因，
     * 不动当前文件）。rel 必须是 ws 内相对路径，含 .. 等越界直接报错。
     */
    public static synchronized String rollbackFile(File ws, String snapId, String rel) {
        File root = requireWs(ws);
        File dir = snapDir(root, snapId);
        String clean = cleanRel(rel);
        if (clean == null) return "ERROR: 路径不合法或越界: " + rel;
        if (isExcluded(clean)) return "ERROR: 该路径不在快照范围内: " + clean;
        Meta meta = readMeta(dir);
        Map<String, String> captured = readCaptured(dir);
        return rollbackOne(root, dir, meta, captured, clean);
    }

    /**
     * 回滚全部变化：恢复已捕获文件、删除新增文件；
     * 未捕获的修改/删除列入无法恢复清单。全部成功返回 "OK ..."，
     * 有无法恢复项返回 "PARTIAL ..." 并逐行列出。
     */
    public static synchronized String rollbackAll(File ws, String snapId) {
        File root = requireWs(ws);
        File dir = snapDir(root, snapId);
        Meta meta = readMeta(dir);
        Map<String, String> captured = readCaptured(dir);
        List<String> ch = changes(root, snapId);
        int restored = 0, deleted = 0;
        List<String> failed = new ArrayList<String>();
        for (String line : ch) {
            String[] p = line.split("\t", -1);
            String kind = p[0], rel = p[1];
            String r = rollbackOne(root, dir, meta, captured, rel);
            if (r.startsWith("OK")) {
                if ("A".equals(kind)) deleted++; else restored++;
            } else {
                failed.add(rel + "（" + kind + "）");
            }
        }
        StringBuilder sb = new StringBuilder();
        sb.append(failed.isEmpty() ? "OK" : "PARTIAL")
                .append(" 回滚完成 恢复=").append(restored)
                .append(" 删除新增=").append(deleted)
                .append(" 无法恢复=").append(failed.size());
        for (String f : failed) sb.append("\n无法恢复: ").append(f);
        return sb.toString();
    }

    /**
     * 列快照，每行：id<Tab>yyyy-MM-dd HH:mm:ss<Tab>label<Tab>文件数<Tab>占用字节
     * （占用=快照目录实际大小，含 meta 与已捕获内容）。无快照返回空串。
     */
    public static synchronized String list(File ws) {
        File root = requireWs(ws);
        List<String> ids = snapshotIds(root);
        StringBuilder sb = new StringBuilder();
        SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US);
        for (String id : ids) {
            File dir = new File(new File(root, SNAP_DIR), id);
            Meta meta;
            try {
                meta = readMeta(dir);
            } catch (RuntimeException e) {
                continue; // 残缺快照不列（clean 仍会清理）
            }
            if (sb.length() > 0) sb.append('\n');
            sb.append(id).append('\t')
                    .append(fmt.format(new Date(meta.time))).append('\t')
                    .append(meta.label.replace('\t', ' ').replace('\n', ' ')).append('\t')
                    .append(meta.files.size()).append('\t')
                    .append(dirSize(dir));
        }
        return sb.toString();
    }

    /**
     * 删旧快照只保留最近 keep 个（keep<0 按 0）。
     * 返回 "OK freed=<释放字节> removed=<删了几个> kept=<保留几个>"。
     */
    public static synchronized String clean(File ws, int keep) {
        File root = requireWs(ws);
        if (keep < 0) keep = 0;
        List<String> ids = snapshotIds(root); // 升序=旧到新
        int removeCount = Math.max(0, ids.size() - keep);
        long freed = 0;
        int removed = 0;
        for (int i = 0; i < removeCount; i++) {
            File dir = new File(new File(root, SNAP_DIR), ids.get(i));
            long size = dirSize(dir);
            if (deleteTree(dir)) { freed += size; removed++; }
        }
        return "OK freed=" + freed + " removed=" + removed
                + " kept=" + (ids.size() - removed);
    }

    // ---------------- 捕获/回滚内部 ----------------

    /** prefix 为 null 捕获全部当前+meta 文件；否则只捕获该目录前缀下。 */
    private static void captureRel(File root, File dir, String prefix) {
        Meta meta = readMeta(dir);
        Map<String, String> captured = readCaptured(dir);
        Map<String, Entry> now = scan(root);
        Map<String, Boolean> keys = new TreeMap<String, Boolean>();
        for (String k : meta.files.keySet()) keys.put(k, Boolean.TRUE);
        for (String k : now.keySet()) keys.put(k, Boolean.TRUE);
        for (String rel : keys.keySet()) {
            if (prefix != null && !rel.equals(prefix)
                    && !rel.startsWith(prefix + "/")) continue;
            captureOne(root, dir, rel, meta, captured);
        }
        writeCaptured(dir, captured);
    }

    private static void captureOne(File root, File dir, String rel,
                                   Meta meta, Map<String, String> captured) {
        if (captured.containsKey(rel)) return; // 只存第一次
        Entry before = meta.files.get(rel);
        File cur = new File(root, rel);
        if (before == null) {
            captured.put(rel, "A"); // 任务前不存在，回滚时删除
        } else if (!cur.isFile() || isSymlink(cur)) {
            captured.put(rel, "X"); // 已被删，来不及捕获
        } else if (cur.length() != before.size
                || !sha256(cur).equals(before.sha256)) {
            captured.put(rel, "X"); // 已被改，当前内容不是旧内容，不能冒充
        } else {
            File dest = new File(new File(dir, FILES), rel);
            ensureInside(dir, dest);
            mkdirs(dest.getParentFile());
            File tmp = new File(dest.getParentFile(),
                    dest.getName() + ".tmp-" + System.nanoTime());
            copyFile(cur, tmp);
            if (!tmp.renameTo(dest)) {
                copyFile(cur, dest);
                tmp.delete();
            }
            captured.put(rel, "C");
        }
    }

    private static String rollbackOne(File root, File dir, Meta meta,
                                      Map<String, String> captured, String rel) {
        Entry before = meta.files.get(rel);
        File cur = new File(root, rel);
        if (before == null) { // 新增文件：删除
            if (!cur.exists()) return "OK 未变化（不存在）: " + rel;
            if (cur.isDirectory()) return "ERROR: 是目录，未删除: " + rel;
            if (!cur.delete()) return "ERROR: 删除新增文件失败: " + rel;
            pruneEmptyParents(root, cur.getParentFile());
            return "OK 已删除新增: " + rel;
        }
        if (cur.isFile() && !isSymlink(cur) && cur.length() == before.size
                && sha256(cur).equals(before.sha256)) {
            return "OK 未变化: " + rel;
        }
        if (!hasCopy(dir, rel, captured)) {
            return "ERROR: 无法恢复（未捕获旧内容）: " + rel;
        }
        File copy = new File(new File(dir, FILES), rel);
        ensureInside(dir, copy);
        // 校验捕获副本确实是任务前内容，防快照被改坏后写回错内容
        if (copy.length() != before.size || !sha256(copy).equals(before.sha256)) {
            return "ERROR: 无法恢复（快照副本校验失败）: " + rel;
        }
        mkdirs(cur.getParentFile());
        File tmp = new File(cur.getParentFile(),
                cur.getName() + ".snap-tmp-" + System.nanoTime());
        copyFile(copy, tmp);
        if (cur.exists() && !cur.delete()) {
            tmp.delete();
            return "ERROR: 恢复失败（删不掉当前文件）: " + rel;
        }
        if (!tmp.renameTo(cur)) {
            copyFile(copy, cur);
            tmp.delete();
        }
        if (cur.length() != before.size || !sha256(cur).equals(before.sha256)) {
            return "ERROR: 恢复后校验失败: " + rel;
        }
        return "OK 已恢复: " + rel;
    }

    private static boolean hasCopy(File dir, String rel,
                                   Map<String, String> captured) {
        return "C".equals(captured.get(rel))
                && new File(new File(dir, FILES), rel).isFile();
    }

    // ---------------- 扫描/meta/记录 ----------------

    private static class Entry {
        long size;
        String sha256;
    }

    private static class Meta {
        long time;
        String label = "";
        Map<String, Entry> files = new TreeMap<String, Entry>();
    }

    /** 扫描 ws 全部文件（排除顶层 out/、.snapshots/、.opened 与符号链接）。 */
    private static Map<String, Entry> scan(File root) {
        Map<String, Entry> map = new TreeMap<String, Entry>();
        scanInto(root, root, map);
        return map;
    }

    private static void scanInto(File root, File dir, Map<String, Entry> map) {
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File f : kids) {
            if (isSymlink(f)) continue;
            String rel = relOf(root, f);
            if (isExcluded(rel)) continue;
            if (f.isDirectory()) {
                scanInto(root, f, map);
            } else if (f.isFile()) {
                Entry e = new Entry();
                e.size = f.length();
                e.sha256 = sha256(f);
                map.put(rel, e);
            }
        }
    }

    private static Meta readMeta(File dir) {
        File f = new File(dir, META);
        if (!f.isFile()) throw new RuntimeException("快照不存在或已损坏: " + dir);
        Meta m = new Meta();
        for (String line : readLines(f)) {
            if (line.startsWith("time=")) {
                try { m.time = Long.parseLong(line.substring(5).trim()); }
                catch (NumberFormatException ignored) { }
            } else if (line.startsWith("label=")) {
                m.label = unescape(line.substring(6));
            } else if (line.startsWith("file\t")) {
                String[] p = line.split("\t", -1);
                if (p.length != 4) continue;
                Entry e = new Entry();
                try { e.size = Long.parseLong(p[1]); }
                catch (NumberFormatException ex) { continue; }
                e.sha256 = p[2];
                String rel = cleanRel(unescape(p[3]));
                if (rel != null && !isExcluded(rel)) m.files.put(rel, e);
            }
        }
        return m;
    }

    private static Map<String, String> readCaptured(File dir) {
        Map<String, String> map = new LinkedHashMap<String, String>();
        File f = new File(dir, CAPTURED);
        if (!f.isFile()) return map;
        for (String line : readLines(f)) {
            int tab = line.indexOf('\t');
            if (tab <= 0) continue;
            String type = line.substring(0, tab);
            String rel = cleanRel(unescape(line.substring(tab + 1)));
            if (rel != null && ("C".equals(type) || "A".equals(type)
                    || "X".equals(type)) && !map.containsKey(rel)) {
                map.put(rel, type);
            }
        }
        return map;
    }

    private static void writeCaptured(File dir, Map<String, String> captured) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : captured.entrySet()) {
            sb.append(e.getValue()).append('\t')
                    .append(escape(e.getKey())).append('\n');
        }
        writeText(new File(dir, CAPTURED), sb.toString());
    }

    private static List<String> snapshotIds(File root) {
        List<String> ids = new ArrayList<String>();
        File snapRoot = new File(root, SNAP_DIR);
        File[] kids = snapRoot.listFiles();
        if (kids != null) {
            for (File f : kids) {
                if (f.isDirectory() && !isSymlink(f)
                        && f.getName().matches("[0-9A-Za-z._-]+")
                        && !f.getName().contains("..")) {
                    ids.add(f.getName());
                }
            }
        }
        Collections.sort(ids);
        return ids;
    }

    // ---------------- 路径安全 ----------------

    private static File requireWs(File ws) {
        if (ws == null || !ws.isDirectory()) {
            throw new IllegalArgumentException("工作区不存在: " + ws);
        }
        return canonical(ws);
    }

    private static File snapDir(File root, String snapId) {
        if (snapId == null || !snapId.matches("[0-9A-Za-z._-]+")
                || snapId.contains("..")) {
            throw new IllegalArgumentException("快照 id 不合法: " + snapId);
        }
        File dir = new File(new File(root, SNAP_DIR), snapId);
        ensureInside(root, dir);
        if (!new File(dir, META).isFile()) {
            throw new IllegalArgumentException("快照不存在: " + snapId);
        }
        return dir;
    }

    /** target 相对 root 的路径（"/" 分隔）；越界抛异常；等于 root 返回 ""。 */
    private static String relOf(File root, File target) {
        File canon = canonical(target);
        String rootPath = root.getPath();
        String path = canon.getPath();
        if (path.equals(rootPath)) return "";
        String prefix = rootPath.endsWith(File.separator)
                ? rootPath : rootPath + File.separator;
        if (!path.startsWith(prefix)) {
            throw new IllegalArgumentException("路径在工作区外: " + target);
        }
        return path.substring(prefix.length()).replace(File.separatorChar, '/');
    }

    /** 清洗用户给的相对路径：拒绝绝对路径、..、空段；合法返回规范形式，否则 null。 */
    private static String cleanRel(String rel) {
        if (rel == null) return null;
        String s = rel.trim().replace('\\', '/');
        if (s.isEmpty() || s.startsWith("/") || s.matches("^[A-Za-z]:.*")) {
            return null;
        }
        List<String> parts = new ArrayList<String>();
        for (String p : s.split("/")) {
            if (p.isEmpty() || ".".equals(p)) continue;
            if ("..".equals(p)) return null;
            parts.add(p);
        }
        if (parts.isEmpty()) return null;
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (sb.length() > 0) sb.append('/');
            sb.append(p);
        }
        return sb.toString();
    }

    private static boolean isExcluded(String rel) {
        return rel.equals(".opened")
                || rel.equals("out") || rel.startsWith("out/")
                || rel.equals(SNAP_DIR) || rel.startsWith(SNAP_DIR + "/");
    }

    private static void ensureInside(File parent, File child) {
        String p = canonical(parent).getPath();
        String c = canonical(child).getPath();
        String prefix = p.endsWith(File.separator) ? p : p + File.separator;
        if (!c.equals(p) && !c.startsWith(prefix)) {
            throw new IllegalArgumentException("路径越界: " + child);
        }
    }

    private static File canonical(File f) {
        try {
            return f.getCanonicalFile();
        } catch (Exception e) {
            return f.getAbsoluteFile();
        }
    }

    private static boolean isSymlink(File f) {
        try {
            File parent = f.getParentFile();
            File canonParent = parent == null ? null : parent.getCanonicalFile();
            File expected = canonParent == null
                    ? f : new File(canonParent, f.getName());
            return !expected.getCanonicalFile().equals(
                    expected.getAbsoluteFile());
        } catch (Exception e) {
            return false;
        }
    }

    // ---------------- IO 工具 ----------------

    private static String sha256(File f) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            FileInputStream in = new FileInputStream(f);
            try {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
            } finally {
                in.close();
            }
            StringBuilder sb = new StringBuilder();
            for (byte b : md.digest()) {
                sb.append(Character.forDigit((b >> 4) & 0xf, 16));
                sb.append(Character.forDigit(b & 0xf, 16));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new RuntimeException("计算哈希失败: " + f + " " + e.getMessage(), e);
        }
    }

    private static void copyFile(File src, File dst) {
        try {
            FileInputStream in = new FileInputStream(src);
            try {
                FileOutputStream out = new FileOutputStream(dst);
                try {
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                } finally {
                    out.close();
                }
            } finally {
                in.close();
            }
        } catch (Exception e) {
            throw new RuntimeException("复制文件失败: " + src + " -> " + dst
                    + " " + e.getMessage(), e);
        }
    }

    private static List<String> readLines(File f) {
        List<String> lines = new ArrayList<String>();
        try {
            BufferedReader br = new BufferedReader(new InputStreamReader(
                    new FileInputStream(f), "UTF-8"));
            try {
                String line;
                while ((line = br.readLine()) != null) lines.add(line);
            } finally {
                br.close();
            }
        } catch (Exception e) {
            throw new RuntimeException("读文件失败: " + f + " " + e.getMessage(), e);
        }
        return lines;
    }

    private static void writeText(File f, String text) {
        try {
            Writer w = new OutputStreamWriter(new FileOutputStream(f), "UTF-8");
            try {
                w.write(text);
            } finally {
                w.close();
            }
        } catch (Exception e) {
            throw new RuntimeException("写文件失败: " + f + " " + e.getMessage(), e);
        }
    }

    private static void mkdirs(File dir) {
        if (dir != null && !dir.isDirectory() && !dir.mkdirs()
                && !dir.isDirectory()) {
            throw new RuntimeException("建目录失败: " + dir);
        }
    }

    private static long dirSize(File dir) {
        long total = 0;
        File[] kids = dir.listFiles();
        if (kids == null) return dir.isFile() ? dir.length() : 0;
        for (File f : kids) {
            if (isSymlink(f)) continue;
            total += f.isDirectory() ? dirSize(f) : f.length();
        }
        return total;
    }

    private static boolean deleteTree(File f) {
        if (f.isDirectory() && !isSymlink(f)) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteTree(k);
        }
        return f.delete() || !f.exists();
    }

    private static void pruneEmptyParents(File root, File dir) {
        File cur = dir;
        while (cur != null) {
            File canon = canonical(cur);
            if (canon.equals(root)) return;
            String[] kids = canon.list();
            if (kids == null || kids.length > 0) return;
            if (!canon.delete()) return;
            cur = canon.getParentFile();
        }
    }

    private static String escape(String s) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\') sb.append("\\\\");
            else if (c == '\t') sb.append("\\t");
            else if (c == '\n') sb.append("\\n");
            else if (c == '\r') sb.append("\\r");
            else sb.append(c);
        }
        return sb.toString();
    }

    private static String unescape(String s) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char n = s.charAt(++i);
                if (n == 't') sb.append('\t');
                else if (n == 'n') sb.append('\n');
                else if (n == 'r') sb.append('\r');
                else sb.append(n);
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }
}

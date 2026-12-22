package com.lvmancang.apkaistudio;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * 工作区增量快照（纯 Java，无 Android 依赖，Java 8；符号链接用 java.nio.file，API 26+）。
 *
 * 原理：begin 时记录全部文件（相对路径+大小+mtime+SHA256）、目录（含空目录）、
 * 符号链接（路径+目标），不复制内容；真正要改某个文件前调用 captureBefore，
 * 这时才把旧内容复制进快照（新增文件只记一笔 added）。回滚时恢复已捕获文件、
 * 删除新增文件、重建目录/链接；没捕获就被改/删的文件明确报告无法恢复，不假装成功。
 *
 * 目录布局：
 *   ws/.snapshots/<id>/meta.properties   任务前清单（格式见下）
 *   ws/.snapshots/<id>/captured.txt      captureBefore 记录：C/A/X/L/D + 转义相对路径
 *   ws/.snapshots/<id>/files/<rel>       已捕获的旧内容
 *
 * meta.properties 行格式（UTF-8，字段以 Tab 分隔，路径/label/链接目标做反斜杠转义
 * \\ \t \n \r，空格/单引号/反斜杠等特殊文件名原样保存）：
 *   #snapshot v2
 *   id=<id>
 *   time=<epochMillis>
 *   label=<转义后的 label>
 *   file<Tab><size><Tab><mtime><Tab><sha256hex><Tab><转义后的相对路径>
 *   dir<Tab><转义后的相对路径>
 *   link<Tab><转义后的相对路径><Tab><转义后的链接目标>
 *   #end<Tab><条目数><Tab><此前全部内容的 SHA256>
 * meta 与 captured 都走临时文件+重命名原子写；begin 先在临时目录写完再整体改名，
 * 中途崩溃不会留下半个快照。校验（#end 计数/哈希、行格式）失败时整快照报错，
 * list 标损坏、clean 跳过不删，绝不按残缺清单回滚或误删。
 * 旧 v1 meta（无 mtime/dir/link/#end）明确拒绝（标损坏、clean 不删），不按残缺清单回滚。
 * captured.txt 末尾带 #end 计数+SHA256 校验（旧格式无 #end 时做结构校验：缺文件/
 * 重复记录/未知类型/排除路径一律判损坏）。begin 时清理上次崩溃残留的 .begin-* 临时目录；
 * clean/cleanLimits 不删损坏快照与 .begin-*，可传 protectId 保护当前 active 快照。
 *
 * 排除范围（begin/changes/capture 一致，顶层）：out/、.snapshots/、.sandbox/、_splits/、
 * .orig_hashes、.opened、.git/。符号链接不跟随（只记录链接本身），避免指到工作区外；
 * 回滚写文件前检查父目录不是符号链接，不会写穿到工作区外。
 *
 * 成本：begin 记录 size+mtime+sha。大小+mtime 快速路径只对小文件
 * （<= HASH_FAST_PATH_MAX_BYTES）且未曾被修改目标过的文件复用旧 sha；
 * 超阈值或曾被修改（上个快照 captured 记录/本快照已捕获）的文件一律
 * 重算哈希——同大小改动把 mtime 改回也检得出（小文件快速路径仍有
 * 该取舍，范围报告明示）。
 *
 * 所有公开方法不抛受检异常；IO 失败抛 RuntimeException，路径越界抛
 * IllegalArgumentException。方法均 synchronized，避免并发写坏快照。
 */
public class Snapshot {

    private static final String SNAP_DIR = ".snapshots";
    private static final String META = "meta.properties";
    private static final String CAPTURED = "captured.txt";
    private static final String FILES = "files";
    /** 单快照捕获预算（P0 降载）：整区 shell 捕获不再无上限复制
     *  2.2GB 工作区；超预算文件记 X 不可回滚并明示。测试可调小。 */
    public static volatile long captureBudgetBytes = 300L * 1024 * 1024;

    /** 大小+mtime 快速路径上限：只有不超过此大小的小文件才可凭
     *  size+mtime 一致复用旧哈希；超阈值文件每次扫描/捕获前重算
     *  哈希（流式，不整份读入）。曾被修改目标过的文件不论大小
     *  都重算。 */
    public static final long HASH_FAST_PATH_MAX_BYTES = 1024L * 1024;

    /** 是否必须重算哈希（不许走大小+mtime 快速路径）。 */
    public static boolean needsRehash(long size, boolean previouslyModified) {
        return previouslyModified || size > HASH_FAST_PATH_MAX_BYTES;
    }

    /** 快速路径判定：size+mtime 与基线一致、是小文件、且未曾被
     *  修改目标过，才可复用基线哈希。 */
    public static boolean hashReusable(long baseSize, long baseMtime,
                                       long size, long mtime,
                                       boolean previouslyModified) {
        return baseSize == size && baseMtime > 0 && baseMtime == mtime
                && !needsRehash(size, previouslyModified);
    }

    /** 快照作用范围报告（P2-1 显性化）：覆盖什么、排除什么、整区
     *  捕获时预计/实际不可回滚文件数与总大小。UI/Agent 报告共用，
     *  不让"快照已开启"被误读为所有改动都可回滚。 */
    public static final class Scope {
        public String ws = "";
        public String id = "";          // 空=开始前预览（尚无快照）
        public int totalFiles;
        public long totalBytes;
        public int unrecoverableCount;  // 整区捕获预计/实际不可回滚
        public long unrecoverableBytes;
        public int specialCount;        // 特殊文件（不可回滚）
        public long budgetBytes;
        public boolean preview;

        public String describe() {
            StringBuilder sb = new StringBuilder();
            sb.append("[快照范围] ");
            if (preview) sb.append("快照开始前预览（尚无 active 快照，"
                    + "当前改动不进入回滚范围）；建快照后");
            else sb.append("快照 ").append(id).append("；");
            sb.append("作用范围=工作区 ").append(ws)
              .append(" 内除排除区外全部文件（排除区 out/、.snapshots/、"
                    + ".sandbox/、_splits/、.git/、.orig_hashes、.opened "
                    + "及 *.bak-<时间戳> 不在回滚范围；工作区外路径不在"
                    + "回滚范围；符号链接只记链接本身、经链接写穿目标"
                    + "不在回滚范围）");
            sb.append("；文件 ").append(totalFiles).append(" 个共 ")
              .append(totalBytes).append(" 字节；单快照捕获预算 ")
              .append(budgetBytes).append(" 字节（小文件优先捕获）");
            sb.append("；整区捕获时").append(preview ? "预计" : "")
              .append("不可回滚文件 ").append(unrecoverableCount)
              .append(" 个共 ").append(unrecoverableBytes).append(" 字节");
            if (specialCount > 0)
                sb.append("；特殊文件 ").append(specialCount)
                  .append(" 个不可回滚");
            sb.append("；大小+mtime 快速路径仅限 <=")
              .append(HASH_FAST_PATH_MAX_BYTES)
              .append(" 字节且未曾被修改的文件，超阈值/曾被修改一律"
                    + "重算哈希");
            return sb.toString();
        }
    }

    /** 按整区捕获规则（小文件优先、预算封顶）模拟不可回滚统计，
     *  与 captureRel/captureOne 同口径：文件大小超过剩余预算记 X。 */
    private static void fillUnrecoverable(Scope sc,
                                          Map<String, Entry> files) {
        java.util.List<Entry> sorted =
                new ArrayList<Entry>(files.values());
        Collections.sort(sorted, new Comparator<Entry>() {
            public int compare(Entry a, Entry b) {
                return a.size < b.size ? -1 : (a.size > b.size ? 1 : 0);
            }
        });
        long used = 0;
        for (Entry e : sorted) {
            sc.totalFiles++;
            sc.totalBytes += e.size;
            if (e.size > Math.max(0, sc.budgetBytes - used)) {
                sc.unrecoverableCount++;
                sc.unrecoverableBytes += e.size;
            } else {
                used += e.size;
            }
        }
    }

    /** 快照开始前预览：扫描工作区给出范围与预计不可回滚统计，
     *  不建快照。无 active 快照时 UI/报告先看这个。 */
    public static synchronized Scope scopePreview(File ws) {
        File root = requireWs(ws);
        Hint hint = latestHint(root);
        Scan scan = scan(root, hint.files, hint.modified);
        Scope sc = new Scope();
        sc.ws = root.getAbsolutePath();
        sc.preview = true;
        sc.budgetBytes = captureBudgetBytes;
        sc.specialCount = scan.specials.size();
        fillUnrecoverable(sc, scan.files);
        return sc;
    }

    /** 已建快照的范围报告：不可回滚取整区捕获预计与 captured 中
     *  实际 X 记录的较大者（实际已发生的不回滚不能被预计盖掉）。 */
    public static synchronized Scope scopeOf(File ws, String snapId) {
        File root = requireWs(ws);
        File dir = snapDir(root, snapId);
        Meta meta = readMeta(dir);
        Map<String, String> captured = readCaptured(dir);
        Scope sc = new Scope();
        sc.ws = root.getAbsolutePath();
        sc.id = snapId;
        sc.preview = false;
        sc.budgetBytes = captureBudgetBytes;
        sc.specialCount = meta.specials.size();
        fillUnrecoverable(sc, meta.files);
        int xCount = 0;
        long xBytes = 0;
        for (Map.Entry<String, String> e : captured.entrySet()) {
            if (!"X".equals(e.getValue())) continue;
            xCount++;
            Entry before = meta.files.get(e.getKey());
            if (before != null) xBytes += before.size;
        }
        if (xCount > sc.unrecoverableCount) sc.unrecoverableCount = xCount;
        if (xBytes > sc.unrecoverableBytes) sc.unrecoverableBytes = xBytes;
        return sc;
    }

    /** 路径是否在快照排除区（顶层排除表/*.bak-<时间戳>）。 */
    public static boolean isExcludedRel(String rel) {
        return rel != null && isExcluded(rel);
    }

    /** 顶层排除表（与 Packer 打包排除的顶层项保持一致）。 */
    private static final String[] EXCLUDED_TOP = {
            "out", SNAP_DIR, ".sandbox", "_splits", ".orig_hashes", ".opened", ".git"
    };

    // ---------------- active 快照注册表（owner/代次令牌） ----------------
    // Agent 任务开始 snapshotBegin 后把 (ws,id,owner) 登记为 active，后续改文件
    // 捕获进该快照。owner 是 JS 给的任务令牌（收尾按 ws/id/owner 三者全对才
    // 清除，旧任务收尾不误清新任务的 active）；新旧判定不用 JS 序号（页面
    // 重载会倒退），而是 Java 在 begin 开始时发票据 beginTicket()：迟到完成
    // 的旧 begin 票据更小，不得覆盖新任务的 active。每次成功登记/清除代次
    // gen 递增，捕获方用 gen 判断 active 是否中途换人。
    public static final class Active {
        public final String ws, id, owner;
        public final long gen;
        public final long ticket;
        Active(String ws, String id, String owner, long gen, long ticket) {
            this.ws = ws == null ? "" : ws;
            this.id = id == null ? "" : id;
            this.owner = owner == null ? "" : owner;
            this.gen = gen;
            this.ticket = ticket;
        }
        public boolean isEmpty() { return id.isEmpty() || ws.isEmpty(); }
    }
    public static final class ActiveRegistry {
        private Active cur = new Active("", "", "", 0, 0);
        private long genCounter = 0;
        private long latestTicket = 0;
        private long shellCapturedGen = -1;
        /** begin 开始时发票据（执行顺序即新旧顺序，与完成顺序无关）。 */
        public synchronized long beginTicket() { return ++latestTicket; }
        private static boolean sameWs(String a, String b) {
            if (a == null || b == null) return false;
            if (a.equals(b)) return true;
            try {
                return new File(a).getCanonicalPath()
                        .equals(new File(b).getCanonicalPath());
            } catch (Exception e) { return false; }
        }
        public synchronized Active current() { return cur; }
        /** 登记 active（无票据的直接登记，按最新处理）。 */
        public synchronized boolean set(String ws, String id, String owner) {
            return set(ws, id, owner, beginTicket());
        }
        /** 登记 active。票据不是最新（迟到旧 begin）拒绝覆盖，返回 false。 */
        public synchronized boolean set(String ws, String id, String owner,
                                        long ticket) {
            if (ticket < latestTicket) return false;
            cur = new Active(ws, id, owner, ++genCounter, ticket);
            shellCapturedGen = -1;
            return true;
        }
        private boolean clearLocked() {
            if (cur.isEmpty()) return false;
            cur = new Active("", "", "", ++genCounter, cur.ticket);
            shellCapturedGen = -1;
            return true;
        }
        public synchronized boolean clearAll() { return clearLocked(); }
        /** 收尾清除：ws/id/owner 全对才清，不误清他人的 active。 */
        public synchronized boolean clearIf(String ws, String id, String owner) {
            if (cur.isEmpty() || !sameWs(cur.ws, ws)
                    || !cur.id.equals(id == null ? "" : id)
                    || !cur.owner.equals(owner == null ? "" : owner))
                return false;
            return clearLocked();
        }
        /** 手工整任务回滚后清除：ws/id 对上才清（手工操作无 owner）。 */
        public synchronized boolean clearIfWsId(String ws, String id) {
            if (cur.isEmpty() || !sameWs(cur.ws, ws)
                    || !cur.id.equals(id == null ? "" : id)) return false;
            return clearLocked();
        }
        public synchronized boolean clearIfWs(String ws) {
            if (cur.isEmpty() || !sameWs(cur.ws, ws)) return false;
            return clearLocked();
        }
        /**
         * begin 失败时清残留 active：当前 active 的票据不比本次新才清，
         * 新任务的 active 不被旧任务的失败误清。
         */
        public synchronized boolean clearIfTicketNotNewer(long ticket) {
            // 只清本次 begin 自己登记的 active（票据相等）；旧任务的
            // active 是别人的，begin 失败不得清掉（否则其捕获/回滚设防失效）
            if (cur.isEmpty() || cur.ticket != ticket) return false;
            return clearLocked();
        }
        /** 工作区改名：active 指向它时同步改 ws，id/owner/代次不变。 */
        public synchronized boolean renameWs(String oldWs, String newWs) {
            if (cur.isEmpty() || !sameWs(cur.ws, oldWs)) return false;
            cur = new Active(newWs, cur.id, cur.owner, cur.gen, cur.ticket);
            return true;
        }
        public synchronized boolean isActiveFor(String ws) {
            return !cur.isEmpty() && sameWs(cur.ws, ws);
        }
        /** 该工作区当前 active 快照 id（clean 保护用），无则 null。 */
        public synchronized String protectIdFor(String ws) {
            return isActiveFor(ws) ? cur.id : null;
        }
        public synchronized boolean isShellCaptured(long gen) {
            return gen >= 0 && shellCapturedGen == gen;
        }
        /** shell 整区捕获完成登记：active 已换代次则不登记（捕获的是旧快照）。 */
        public synchronized boolean markShellCaptured(long gen) {
            if (cur.isEmpty() || cur.gen != gen) return false;
            shellCapturedGen = gen;
            return true;
        }
    }

    // ---------------- 公开 API ----------------

    /** 建快照，返回 id（时间戳，字典序即时间序）。 */
    public static synchronized String begin(File ws, String label) {
        File root = requireWs(ws);
        String stage = "扫描工作区";
        try {
        Hint hint = latestHint(root);
        Scan scan = scan(root, hint.files, hint.modified);
        stage = "创建快照目录";
        File snapRoot = new File(root, SNAP_DIR);
        if (lexists(snapRoot) && !snapRoot.isDirectory()) {
            throw new RuntimeException(".snapshots 不是目录（是文件或链接），无法建快照: "
                    + snapRoot);
        }
        mkdirs(snapRoot);
        // 清理上次崩溃残留的 .begin-*：begin 全程 synchronized，正常完成必改名/删除，
        // 此刻存在的 .begin-* 只能是崩溃残留。只删目录本身，不跟随符号链接。
        File[] stale = snapRoot.listFiles();
        if (stale != null) for (File f : stale) {
            if (f.getName().startsWith(".begin-")) deleteTree(f);
        }
        String base = new SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US)
                .format(new Date());
        String id = base;
        int suffix = 1;
        while (new File(snapRoot, id).exists()) id = base + "-" + (suffix++);
        // 先写临时目录，全部写完再改名成正式 id：崩溃不留半个快照
        File tmpDir = new File(snapRoot, ".begin-" + id + "-" + System.nanoTime());
        mkdirs(new File(tmpDir, FILES));
        stage = "写入快照清单";
        try {
            long now = System.currentTimeMillis();
            StringBuilder sb = new StringBuilder();
            sb.append("#snapshot v2\n");
            sb.append("id=").append(id).append('\n');
            sb.append("time=").append(now).append('\n');
            sb.append("label=").append(escape(label == null ? "" : label)).append('\n');
            int count = 0;
            for (Map.Entry<String, Entry> e : scan.files.entrySet()) {
                sb.append("file\t").append(e.getValue().size).append('\t')
                        .append(e.getValue().mtime).append('\t')
                        .append(e.getValue().sha256).append('\t')
                        .append(escape(e.getKey())).append('\n');
                count++;
            }
            for (String d : scan.dirs) {
                sb.append("dir\t").append(escape(d)).append('\n');
                count++;
            }
            for (Map.Entry<String, String> e : scan.links.entrySet()) {
                sb.append("link\t").append(escape(e.getKey())).append('\t')
                        .append(escape(e.getValue())).append('\n');
                count++;
            }
            for (Map.Entry<String, Entry> e : scan.files.entrySet()) {
                if (e.getValue().mode < 0) continue;
                sb.append("mode\t").append(e.getValue().mode).append('\t')
                        .append(escape(e.getKey())).append('\n');
                count++;
            }
            for (Map.Entry<String, Integer> e : scan.dirModes.entrySet()) {
                sb.append("dmode\t").append(e.getValue()).append('\t')
                        .append(escape(e.getKey())).append('\n');
                count++;
            }
            for (String sp : scan.specials) {
                sb.append("special\t").append(escape(sp)).append('\n');
                count++;
            }
            // 曾被修改目标过的文件持久化 rehash 标记：本快照后续
            // changes/capture 扫描也不走快速路径（同大小+mtime
            // 改回检得出）；旧版读到未知行会标损坏不误删，安全。
            for (String rel : scan.files.keySet()) {
                if (!hint.modified.contains(rel)) continue;
                sb.append("rehash\t").append(escape(rel)).append('\n');
                count++;
            }
            String body = sb.toString();
            sb.append("#end\t").append(count).append('\t')
                    .append(sha256Text(body)).append('\n');
            writeCaptured(tmpDir, new LinkedHashMap<String, String>());
            writeTextAtomic(new File(tmpDir, META), sb.toString());
            stage = "快照落盘";
            File dir = new File(snapRoot, id);
            if (dir.exists() || !tmpDir.renameTo(dir)) {
                throw new RuntimeException("快照落盘失败（改名）: " + id
                        + "，临时目录已清理，未留下半个快照");
            }
            return id;
        } catch (RuntimeException e) {
            deleteTree(tmpDir);
            throw new RuntimeException("快照创建失败[" + stage + "]: "
                    + e.getMessage(), e);
        }
        } catch (RuntimeException e) {
            // 扫描/建目录阶段失败也给明确阶段，不留半个快照、不冒充成功
            if (e.getMessage() != null && e.getMessage().startsWith("快照创建失败["))
                throw e;
            throw new RuntimeException("快照创建失败[" + stage + "]: "
                    + e.getMessage(), e);
        }
    }

    /**
     * 改/删 target 之前调用。target 在 ws 内且未捕获时：
     * 任务前存在且内容未变 -> 复制旧内容进快照（C）；
     * 任务前不存在 -> 记录 added（A，回滚时删除）；
     * 任务前存在但已被改/删（来不及捕获）-> 记录 X，回滚时报告无法恢复。
     * 同一文件多次调用只存第一次。target 是目录时递归捕获其下全部文件/目录/链接；
     * target 是符号链接时只记录链接本身（回滚按 meta 恢复目标）。
     * target 在排除范围（out/、.snapshots/、_splits/、.orig_hashes、.opened、.git/）
     * 内时直接忽略；target 在 ws 外抛 IllegalArgumentException。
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
        if (isSymlink(f)) {
            Map<String, String> captured = readCaptured(dir);
            if (!captured.containsKey(rel)) {
                captured.put(rel, "L");
                writeCaptured(dir, captured);
            }
        } else if (f.isDirectory()) {
            captureRel(root, dir, rel);
        } else {
            Map<String, String> captured = readCaptured(dir);
            long used = dirSize(new File(dir, FILES));
            captureOne(root, dir, rel, readMeta(dir), captured,
                    Math.max(0, captureBudgetBytes - used));
            writeCaptured(dir, captured);
        }
    }

    /**
     * 对比当前与快照，返回变化行（按相对路径排序）：
     *   "A\t<rel>\t可回滚" 新增（回滚即删除；目录 rel 以 / 结尾）
     *   "D\t<rel>\t可回滚/不可回滚" 删除（文件已捕获旧内容才可回滚；目录/链接按 meta 可回滚）
     *   "M\t<rel>\t可回滚/不可回滚" 修改（同上；链接目标变化也算 M）
     * rel 输出原始路径（不转义）：空格/反斜杠等原样，调用方把原始 rel 传给
     * rollbackFile 即可。含 Tab/换行的文件名会使行格式本身含该字符，解析方须
     * 按首个 Tab 与末个 Tab 切分，不能简单 split。
     */
    public static synchronized List<String> changes(File ws, String snapId) {
        File root = requireWs(ws);
        File dir = snapDir(root, snapId);
        Meta meta = readMeta(dir);
        Map<String, String> captured = readCaptured(dir);
        List<String> out = new ArrayList<String>();
        for (Change ch : computeChanges(root, dir, meta, captured)) {
            String rel = ch.rel + ("dir".equals(ch.type) ? "/" : ""); // 原始路径，不转义
            out.add(ch.kind + "\t" + rel + "\t" + (ch.rollbackable ? "可回滚" : "不可回滚"));
        }
        return out;
    }

    /**
     * 回滚单个路径（文件/目录/链接）。返回 "OK ..." 或 "ERROR ..."（无法恢复时
     * 说明原因，不动当前内容）。rel 必须是 ws 内相对路径，含 .. 等越界直接报错；
     * 路径中的空格/反斜杠/Tab 等按原样处理（不 trim、不把反斜杠当分隔符）。
     */
    public static synchronized String rollbackFile(File ws, String snapId, String rel) {
        File root = requireWs(ws);
        File dir = snapDir(root, snapId);
        String clean = cleanRel(rel);
        if (clean == null) return "ERROR: 路径不合法或越界: " + rel;
        if (isExcluded(clean)) return "ERROR: 该路径不在快照范围内: " + clean;
        Meta meta = readMeta(dir);
        Map<String, String> captured = readCaptured(dir);
        Change ch = new Change();
        ch.rel = clean;
        if (meta.files.containsKey(clean)) { ch.type = "file"; ch.kind = "M"; }
        else if (meta.links.containsKey(clean)) { ch.type = "link"; ch.kind = "M"; }
        else if (meta.dirs.contains(clean)) { ch.type = "dir"; ch.kind = "D"; }
        else if (meta.specials.contains(clean)) { ch.type = "special"; ch.kind = "D"; }
        else {
            File cur = new File(root, clean);
            ch.type = isSymlink(cur) ? "link" : (cur.isDirectory() ? "dir" : "file");
            ch.kind = "A";
        }
        try {
            return rollbackChange(root, dir, meta, captured, ch);
        } catch (RuntimeException e) {
            return "ERROR: 回滚失败: " + clean + "（" + e.getMessage() + "）";
        }
    }

    /**
     * 回滚全部变化：先删新增（深路径先），再恢复修改/删除（浅路径先），
     * 文件↔目录↔链接互换一次回滚干净；单项失败不中断其余项，逐项列入报告。
     * 全部成功返回 "OK ..."，有失败项返回 "PARTIAL ..." 并逐行列出原因。
     */
    public static synchronized String rollbackAll(File ws, String snapId) {
        File root = requireWs(ws);
        File dir = snapDir(root, snapId);
        Meta meta = readMeta(dir);
        Map<String, String> captured = readCaptured(dir);
        List<Change> all = computeChanges(root, dir, meta, captured);
        List<Change> added = new ArrayList<Change>();
        List<Change> restore = new ArrayList<Change>();
        for (Change ch : all) {
            if ("A".equals(ch.kind)) added.add(ch); else restore.add(ch);
        }
        Collections.sort(added, new Comparator<Change>() {
            public int compare(Change a, Change b) {
                return b.rel.length() - a.rel.length(); // 深先删
            }
        });
        Collections.sort(restore, new Comparator<Change>() {
            public int compare(Change a, Change b) {
                // 目录权限-only（M+dir）最后恢复：先恢复成只读目录
                // 会挡住其下文件恢复；其余浅先恢复（先建目录）
                boolean aMode = "M".equals(a.kind) && "dir".equals(a.type);
                boolean bMode = "M".equals(b.kind) && "dir".equals(b.type);
                if (aMode != bMode) return aMode ? 1 : -1;
                return a.rel.length() - b.rel.length();
            }
        });
        int restored = 0, deleted = 0;
        List<String> failed = new ArrayList<String>();
        List<Change> ordered = new ArrayList<Change>(added);
        ordered.addAll(restore);
        for (Change ch : ordered) {
            if (Thread.currentThread().isInterrupted()) {
                failed.add("已取消，剩余 " + (ordered.size() - restored - deleted
                        - failed.size()) + " 项未回滚");
                break;
            }
            try {
                String r = rollbackChange(root, dir, meta, captured, ch);
                if (r.startsWith("OK")) {
                    if ("A".equals(ch.kind)) deleted++; else restored++;
                } else {
                    failed.add(ch.rel + "（" + ch.kind + "）: " + r);
                }
            } catch (RuntimeException e) {
                failed.add(ch.rel + "（" + ch.kind + "）: " + e.getMessage());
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
     * （占用=快照目录实际大小）。损坏快照单独一行标明，不静默隐藏。无快照返回空串。
     */
    public static synchronized String list(File ws) {
        File root = requireWs(ws);
        List<String> ids = snapshotIds(root);
        StringBuilder sb = new StringBuilder();
        SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US);
        for (String id : ids) {
            File dir = new File(new File(root, SNAP_DIR), id);
            if (sb.length() > 0) sb.append('\n');
            Meta meta;
            try {
                meta = readMeta(dir);
                readCaptured(dir); // captured 损坏同样标损坏，不冒充完好
            } catch (RuntimeException e) {
                sb.append(id).append("\t损坏（校验失败，未自动删除）\t\t0\t")
                        .append(dirSize(dir));
                continue;
            }
            sb.append(id).append('\t')
                    .append(fmt.format(new Date(meta.time))).append('\t')
                    .append(meta.label.replace('\t', ' ').replace('\n', ' ')).append('\t')
                    .append(meta.files.size()).append('\t')
                    .append(dirSize(dir));
        }
        return sb.toString();
    }

    /**
     * 删旧快照只保留最近 keep 个完好快照（keep&lt;0 按 0）。损坏快照不删
     * （跳过并在结果里报 skippedCorrupt），避免把可能还能人工抢救的清单误删。
     * 返回 "OK freed=<释放字节> removed=<删了几个> kept=<保留几个>[ skippedCorrupt=<n>]"。
     */
    public static synchronized String clean(File ws, int keep) {
        return clean(ws, keep, (String) null);
    }

    /**
     * 同 clean，但 protectId（当前 active 快照）永不删：保留最近 keep 个完好快照
     * 之外再额外保留它。损坏快照与 .begin-* 临时目录不删。
     */
    public static synchronized String clean(File ws, int keep, String protectId) {
        java.util.Set<String> protect = new java.util.HashSet<String>();
        if (protectId != null) protect.add(protectId);
        return clean(ws, keep, protect);
    }

    /** 同 clean，protectIds 中多个快照永不删（如新快照 + 当前 active 并存时）。 */
    public static synchronized String clean(File ws, int keep,
                                            java.util.Set<String> protectIds) {
        File root = requireWs(ws);
        if (keep < 0) keep = 0;
        List<String> valid = new ArrayList<String>();
        int corrupt = 0;
        for (String id : snapshotIds(root)) {
            if (isValidSnapshot(root, id)) valid.add(id); else corrupt++;
        }
        java.util.Set<String> keepSet = new java.util.HashSet<String>();
        for (int i = Math.max(0, valid.size() - keep); i < valid.size(); i++)
            keepSet.add(valid.get(i));
        java.util.List<String> protectedKept = new ArrayList<String>();
        if (protectIds != null) for (String pid : protectIds) {
            if (pid != null && valid.contains(pid) && !keepSet.contains(pid))
                protectedKept.add(pid);
            if (pid != null) keepSet.add(pid);
        }
        long freed = 0;
        int removed = 0, failed = 0;
        for (String id : valid) {
            if (keepSet.contains(id)) continue;
            File dir = new File(new File(root, SNAP_DIR), id);
            long size = dirSize(dir);
            if (deleteTree(dir)) { freed += size; removed++; } else failed++;
        }
        String r = (failed > 0 ? "PARTIAL" : "OK") + " freed=" + freed
                + " removed=" + removed
                + " kept=" + (valid.size() - removed);
        if (corrupt > 0) r += " skippedCorrupt=" + corrupt;
        if (!protectedKept.isEmpty())
            r += " protectedActive=" + joinComma(protectedKept);
        if (failed > 0) r += " deleteFailed=" + failed;
        return r;
    }

    /**
     * 按上限自动清理：从最旧的完好快照开始删，直到同时满足
     * 个数 &lt;= maxCount（maxCount&lt;0 表示不限）、总占用 &lt;= maxTotalBytes
     * （&lt;=0 不限）、最旧快照年龄 &lt;= maxAgeMillis（&lt;=0 不限，年龄按 meta time）。
     * 损坏快照不删。返回同 clean 格式。
     */
    public static synchronized String cleanLimits(File ws, int maxCount,
                                                  long maxTotalBytes, long maxAgeMillis) {
        return cleanLimits(ws, maxCount, maxTotalBytes, maxAgeMillis, (String) null);
    }

    /** 同 cleanLimits，但 protectId（当前 active 快照）永不删（计入占用但跳过删除）。 */
    public static synchronized String cleanLimits(File ws, int maxCount,
                                                  long maxTotalBytes, long maxAgeMillis,
                                                  String protectId) {
        java.util.Set<String> protect = new java.util.HashSet<String>();
        if (protectId != null) protect.add(protectId);
        return cleanLimits(ws, maxCount, maxTotalBytes, maxAgeMillis, protect);
    }

    /** 同 cleanLimits，protectIds 中多个快照永不删。 */
    public static synchronized String cleanLimits(File ws, int maxCount,
                                                  long maxTotalBytes, long maxAgeMillis,
                                                  java.util.Set<String> protectIds) {
        return cleanLimits(ws, maxCount, maxTotalBytes, maxAgeMillis,
                protectIds, 0);
    }
    /** 同 cleanLimits，另保底最近 minKeep 个完好快照永不删（字节/年龄
     *  超限也只报告 overLimit，不删最近回滚点）。 */
    public static synchronized String cleanLimits(File ws, int maxCount,
                                                  long maxTotalBytes, long maxAgeMillis,
                                                  java.util.Set<String> protectIds,
                                                  int minKeep) {
        File root = requireWs(ws);
        List<String> valid = new ArrayList<String>();
        Map<String, Long> sizes = new LinkedHashMap<String, Long>();
        Map<String, Long> times = new LinkedHashMap<String, Long>();
        int corrupt = 0;
        for (String id : snapshotIds(root)) {
            File dir = new File(new File(root, SNAP_DIR), id);
            try {
                Meta m = readMeta(dir);
                readCaptured(dir); // captured 损坏不算完好，cleanLimits 不误删
                valid.add(id);
                sizes.put(id, dirSize(dir));
                times.put(id, m.time);
            } catch (RuntimeException e) {
                corrupt++;
            }
        }
        // 保底最近 minKeep 个：并入 protect（计入占用、跳过删除）
        if (minKeep > 0 && !valid.isEmpty()) {
            java.util.Set<String> merged = new java.util.HashSet<String>();
            if (protectIds != null) merged.addAll(protectIds);
            for (int i = Math.max(0, valid.size() - minKeep);
                    i < valid.size(); i++) merged.add(valid.get(i));
            protectIds = merged;
        }
        // protect 不在最近 maxCount 个里时额外保留（与 clean 的 keep+protect 一致）
        int countLimit = maxCount;
        if (maxCount >= 0 && protectIds != null) {
            int extra = 0;
            for (String pid : protectIds)
                if (pid != null && valid.contains(pid)
                        && valid.indexOf(pid) < valid.size() - maxCount) extra++;
            countLimit = maxCount + extra;
        }
        long total = 0;
        for (long v : sizes.values()) total += v;
        long now = System.currentTimeMillis();
        long freed = 0;
        int removed = 0;
        boolean deleteFailed = false;
        while (!valid.isEmpty()) {
            // 最旧的非保护快照；只剩保护快照时停（超限也如实保留）
            String oldest = null;
            for (String id : valid) {
                if (protectIds == null || !protectIds.contains(id)) {
                    oldest = id; break;
                }
            }
            if (oldest == null) break;
            boolean overCount = maxCount >= 0 && valid.size() > countLimit;
            boolean overBytes = maxTotalBytes > 0 && total > maxTotalBytes;
            boolean overAge = maxAgeMillis > 0
                    && now - times.get(oldest) > maxAgeMillis;
            if (!overCount && !overBytes && !overAge) break;
            valid.remove(oldest);
            File dir = new File(new File(root, SNAP_DIR), oldest);
            long size = sizes.get(oldest);
            if (deleteTree(dir)) {
                freed += size;
                total -= size;
                removed++;
            } else {
                valid.add(0, oldest);
                deleteFailed = true;
                break; // 删不掉就停，不死循环
            }
        }
        String r = (deleteFailed ? "PARTIAL" : "OK") + " freed=" + freed
                + " removed=" + removed + " kept=" + valid.size();
        if (corrupt > 0) r += " skippedCorrupt=" + corrupt;
        if (protectIds != null) {
            java.util.List<String> kept = new ArrayList<String>();
            for (String pid : protectIds)
                if (pid != null && valid.contains(pid)) kept.add(pid);
            if (!kept.isEmpty()) r += " protectedActive=" + joinComma(kept);
        }
        if (deleteFailed) r += " deleteFailed=1";
        boolean stillOver = (maxTotalBytes > 0 && total > maxTotalBytes)
                || (maxCount >= 0 && valid.size() > countLimit);
        if (stillOver) r += " overLimit=1 totalBytes=" + total;
        return r;
    }

    private static String joinComma(java.util.List<String> l) {
        StringBuilder sb = new StringBuilder();
        for (String x : l) { if (sb.length() > 0) sb.append(','); sb.append(x); }
        return sb.toString();
    }

    private static boolean isValidSnapshot(File root, String id) {
        try {
            File dir = new File(new File(root, SNAP_DIR), id);
            readMeta(dir);
            // captured.txt 缺失/损坏（校验失败）同样不算完好：
            // clean 跳过不删，避免把还能人工抢救的捕获清单误删。
            readCaptured(dir);
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** begin 复用 sha 的 hint：上个完好快照清单 + 其中曾被修改
     *  目标过的文件集（captured 记录，含 C/A/X/L/D）。曾被修改的
     *  文件不走大小+mtime 快速路径，一律重算哈希。 */
    private static final class Hint {
        Map<String, Entry> files = Collections.emptyMap();
        Set<String> modified = Collections.emptySet();
    }
    private static Hint latestHint(File root) {
        Hint hint = new Hint();
        List<String> ids = snapshotIds(root);
        for (int i = ids.size() - 1; i >= 0; i--) {
            try {
                File dir = new File(new File(root, SNAP_DIR), ids.get(i));
                Meta prev = readMeta(dir);
                hint.files = prev.files;
                try {
                    hint.modified = new LinkedHashSet<String>(
                            readCaptured(dir).keySet());
                    hint.modified.addAll(prev.rehash);
                } catch (RuntimeException ignored) {
                    // captured 损坏：曾被修改集未知，全部按曾被修改
                    // 处理（重算哈希，不冒充未改）
                    hint.modified = new LinkedHashSet<String>(
                            hint.files.keySet());
                }
                return hint;
            } catch (RuntimeException ignored) {
                // 跳过损坏的，找更早的完好快照
            }
        }
        return hint;
    }

    // ---------------- 变化计算/捕获/回滚内部 ----------------

    private static class Change {
        String kind; // A/D/M
        String type; // file/dir/link
        String rel;
        boolean rollbackable;
    }

    private static List<Change> computeChanges(File root, File dir, Meta meta,
                                               Map<String, String> captured) {
        java.util.Set<String> modified =
                new LinkedHashSet<String>(captured.keySet());
        modified.addAll(meta.rehash);
        Scan now = scan(root, meta.files, modified);
        Map<String, Change> byKey = new TreeMap<String, Change>();
        // 文件
        Set<String> fileKeys = new LinkedHashSet<String>(meta.files.keySet());
        fileKeys.addAll(now.files.keySet());
        for (String rel : fileKeys) {
            Entry before = meta.files.get(rel);
            Entry cur = now.files.get(rel);
            Change ch = new Change();
            ch.type = "file";
            ch.rel = rel;
            if (before == null) {
                ch.kind = "A"; ch.rollbackable = true;
            } else if (cur == null) {
                ch.kind = "D"; ch.rollbackable = hasCopy(dir, rel, captured);
            } else if (before.size != cur.size || !before.sha256.equals(cur.sha256)) {
                ch.kind = "M"; ch.rollbackable = hasCopy(dir, rel, captured);
            } else if (before.mode >= 0 && cur.mode >= 0
                    && before.mode != cur.mode) {
                ch.kind = "M"; ch.rollbackable = true; // 只改权限可直接恢复
            } else {
                continue;
            }
            byKey.put(rel + "\0file", ch);
        }
        // 目录（含空目录；权限-only 变化也算 M，dmode 已记录可恢复）
        Set<String> dirKeys = new LinkedHashSet<String>(meta.dirs);
        dirKeys.addAll(now.dirs);
        for (String rel : dirKeys) {
            boolean before = meta.dirs.contains(rel);
            boolean cur = now.dirs.contains(rel);
            Change ch = new Change();
            ch.type = "dir";
            ch.rel = rel;
            if (before && cur) {
                Integer bm = meta.dirModes.get(rel);
                Integer cm = now.dirModes.get(rel);
                if (bm == null || cm == null || bm.equals(cm)) continue;
                ch.kind = "M"; // 只改目录权限，可直接恢复
            } else {
                ch.kind = before ? "D" : "A";
            }
            ch.rollbackable = true;
            byKey.put(rel + "\0dir", ch);
        }
        // 符号链接
        Set<String> linkKeys = new LinkedHashSet<String>(meta.links.keySet());
        linkKeys.addAll(now.links.keySet());
        for (String rel : linkKeys) {
            String before = meta.links.get(rel);
            String cur = now.links.get(rel);
            if (before == null && cur == null) continue;
            if (before != null && before.equals(cur)) continue;
            Change ch = new Change();
            ch.type = "link";
            ch.rel = rel;
            ch.kind = before == null ? "A" : (cur == null ? "D" : "M");
            ch.rollbackable = true;
            byKey.put(rel + "\0link", ch);
        }
        // 特殊文件：新增/删除都不可回滚（无法重建 fifo/设备），如实列出
        Set<String> specialKeys = new LinkedHashSet<String>(meta.specials);
        specialKeys.addAll(now.specials);
        for (String rel : specialKeys) {
            boolean before = meta.specials.contains(rel);
            boolean cur = now.specials.contains(rel);
            if (before == cur) continue;
            Change ch = new Change();
            ch.type = "special";
            ch.rel = rel;
            ch.kind = before ? "D" : "A";
            ch.rollbackable = false;
            byKey.put(rel + "\0special", ch);
        }
        List<Change> out = new ArrayList<Change>(byKey.values());
        Collections.sort(out, new Comparator<Change>() {
            public int compare(Change a, Change b) {
                int c = a.rel.compareTo(b.rel);
                return c != 0 ? c : a.type.compareTo(b.type);
            }
        });
        return out;
    }

    /** prefix 为 null 捕获全部；否则只捕获该目录前缀下。 */
    private static void captureRel(File root, File dir, String prefix) {
        Meta meta = readMeta(dir);
        Map<String, String> captured = readCaptured(dir);
        java.util.Set<String> modified =
                new LinkedHashSet<String>(captured.keySet());
        modified.addAll(meta.rehash);
        Scan now = scan(root, meta.files, modified);
        Set<String> keys = new LinkedHashSet<String>(meta.files.keySet());
        keys.addAll(now.files.keySet());
        java.util.List<String> sorted = new java.util.ArrayList<String>(keys);
        // 局部优先：小文件先捕获，预算内尽量多文件可回滚；大文件超预算记 X
        java.util.Collections.sort(sorted, new java.util.Comparator<String>() {
            public int compare(String a, String b) {
                Entry ea = meta.files.get(a), eb = meta.files.get(b);
                long sa = ea == null ? 0 : ea.size;
                long sb = eb == null ? 0 : eb.size;
                return sa < sb ? -1 : (sa > sb ? 1 : a.compareTo(b));
            }
        });
        long budget = captureBudgetBytes;
        long used = dirSize(new File(dir, FILES));
        for (String rel : sorted) {
            if (prefix != null && !rel.equals(prefix)
                    && !rel.startsWith(prefix + "/")) continue;
            used += captureOne(root, dir, rel, meta, captured,
                    Math.max(0, budget - used));
        }
        for (String rel : now.links.keySet()) {
            if (prefix != null && !rel.startsWith(prefix + "/")) continue;
            if (!captured.containsKey(rel)) captured.put(rel, "L");
        }
        writeCaptured(dir, captured);
    }

    /** 返回本次实际复制字节数（预算扣减用）。超预算记 X 不复制。 */
    private static long captureOne(File root, File dir, String rel,
                                   Meta meta, Map<String, String> captured,
                                   long budgetLeft) {
        if (captured.containsKey(rel)) return 0; // 只存第一次
        Entry before = meta.files.get(rel);
        File cur = new File(root, rel);
        if (before == null) {
            captured.put(rel, "A"); // 任务前不存在，回滚时删除
        } else if (before.size > budgetLeft) {
            captured.put(rel, "X"); // 超单快照捕获预算，不复制（降载明示）
        } else if (!cur.isFile() || isSymlink(cur)) {
            captured.put(rel, "X"); // 已被删/换成链接或目录，来不及捕获
        } else if (cur.length() != before.size
                || !hashReusable(before.size, before.mtime,
                        cur.length(), cur.lastModified(),
                        captured.containsKey(rel)
                                || meta.rehash.contains(rel))
                        && !sha256(cur).equals(before.sha256)) {
            // 大小+mtime 快速路径仅小文件且未曾被修改；超阈值/
            // 曾被修改重算哈希比对，同大小+mtime 改回也检出
            captured.put(rel, "X"); // 已被改，当前内容不是旧内容，不能冒充
        } else {
            File dest = new File(new File(dir, FILES), rel);
            ensureInside(dir, dest);
            mkdirs(dest.getParentFile());
            File tmp = new File(dest.getParentFile(),
                    dest.getName() + ".tmp-" + System.nanoTime());
            copyFile(cur, tmp);
            if (!sha256(tmp).equals(before.sha256)) {
                tmp.delete();
                captured.put(rel, "X"); // 复制期间被改，副本不可信
                return 0;
            }
            if (dest.exists()) dest.delete();
            if (!tmp.renameTo(dest)) {
                copyFile(tmp, dest);
                tmp.delete();
            }
            captured.put(rel, "C");
            return before.size;
        }
        return 0;
    }

    private static String rollbackChange(File root, File dir, Meta meta,
                                         Map<String, String> captured, Change ch) {
        String rel = ch.rel;
        File cur = new File(root, rel);
        checkParentNotSymlink(root, rel);
        if ("special".equals(ch.type)) {
            return "ERROR: 特殊文件（fifo/设备等）无法由快照恢复/删除: " + rel;
        }
        if ("A".equals(ch.kind)) { // 新增：删除
            if (!lexists(cur)) return "OK 未变化（不存在）: " + rel;
            if ("dir".equals(ch.type) || (cur.isDirectory() && !isSymlink(cur))) {
                // 单文件回滚与整任务回滚口径一致：目录内全是新增内容
                // 整树删除；含任务前内容才拒绝（两阶段校验，不部分删除）
                if (!deleteAddedTree(root, meta, cur)) {
                    return "ERROR: 新增目录含任务前内容或删除失败，未整树删除: "
                            + rel;
                }
            } else {
                if (!cur.delete()) return "ERROR: 删除新增文件失败: " + rel;
            }
            pruneEmptyParents(root, meta, cur.getParentFile());
            return "OK 已删除新增: " + rel;
        }
        if ("dir".equals(ch.type)) {
            Integer dm = meta.dirModes.get(rel);
            if (cur.isDirectory() && !isSymlink(cur)) {
                if (dm != null && posixMode(cur) >= 0
                        && posixMode(cur) != dm.intValue()) {
                    return applyMode(cur, dm.intValue())
                            ? "OK 已恢复目录权限: " + rel
                            : "ERROR: 恢复目录权限失败: " + rel;
                }
                return "OK 未变化: " + rel;
            }
            if (lexists(cur) && !cur.delete()) {
                return "ERROR: 恢复目录失败（删不掉当前文件/链接）: " + rel;
            }
            mkdirs(cur);
            if (dm != null) applyMode(cur, dm.intValue());
            return "OK 已恢复目录: " + rel;
        }
        if ("link".equals(ch.type)) {
            String target = meta.links.get(rel);
            if (target == null) return "ERROR: 快照无链接记录: " + rel;
            if (isSymlink(cur) && target.equals(readLink(cur))) {
                return "OK 未变化: " + rel;
            }
            if (cur.isDirectory() && !isSymlink(cur)) {
                String[] kids = cur.list();
                if (kids != null && kids.length > 0) {
                    return "ERROR: 当前是非空目录，未替换为链接: " + rel;
                }
            }
            if (lexists(cur) && !cur.delete()) {
                return "ERROR: 恢复链接失败（删不掉当前内容）: " + rel;
            }
            mkdirs(cur.getParentFile());
            try {
                Files.createSymbolicLink(cur.toPath(), Paths.get(target));
            } catch (Exception e) {
                return "ERROR: 创建符号链接失败: " + rel + "（" + e.getMessage() + "）";
            }
            return "OK 已恢复链接: " + rel + " -> " + target;
        }
        // 文件恢复
        Entry before = meta.files.get(rel);
        if (before == null) return "ERROR: 快照无文件记录: " + rel;
        if (cur.isFile() && !isSymlink(cur) && cur.length() == before.size
                && sha256(cur).equals(before.sha256)) {
            if (before.mode >= 0 && posixMode(cur) >= 0
                    && posixMode(cur) != before.mode) {
                return applyMode(cur, before.mode)
                        ? "OK 已恢复文件权限: " + rel
                        : "ERROR: 恢复文件权限失败: " + rel;
            }
            return "OK 未变化: " + rel;
        }
        if (!hasCopy(dir, rel, captured)) {
            return "ERROR: 无法恢复（未捕获旧内容）: " + rel;
        }
        File copy = new File(new File(dir, FILES), rel);
        ensureInside(dir, copy);
        if (copy.length() != before.size || !sha256(copy).equals(before.sha256)) {
            return "ERROR: 无法恢复（快照副本校验失败）: " + rel;
        }
        mkdirs(cur.getParentFile());
        File tmp = new File(cur.getParentFile(),
                cur.getName() + ".snap-tmp-" + System.nanoTime());
        copyFile(copy, tmp);
        if (cur.isDirectory() && !isSymlink(cur)) {
            // 文件被换成了目录：目录内全是新增内容才整删，否则不动
            if (!deleteAddedTree(root, meta, cur)) {
                tmp.delete();
                return "ERROR: 当前是含非新增内容的目录，未替换为文件: " + rel;
            }
        } else if (lexists(cur) && !cur.delete()) {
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
        if (before.mode >= 0 && !applyMode(cur, before.mode)) {
            return "PARTIAL 已恢复内容但权限恢复失败: " + rel;
        }
        return "OK 已恢复: " + rel;
    }

    /**
     * 删除一棵全是新增内容（不在 meta 里）的目录树。两阶段：先整树
     * 校验（含任务前文件/目录/链接/特殊文件即整体拒绝、不删任何东西），
     * 校验全过才删除——边查边删会在深处撞到任务前内容时已删掉一半。
     */
    private static boolean deleteAddedTree(File root, Meta meta, File dirFile) {
        if (!isAllAdded(root, meta, dirFile)) return false;
        return deleteTree(dirFile);
    }

    private static boolean isAllAdded(File root, Meta meta, File dirFile) {
        String rel = relLexical(root, dirFile);
        // 目录本身在 meta.dirs/links/specials 里 = 任务前内容；
        // 在 meta.files 里是文件↔目录互换，目录本身可删、内容另查
        if (meta.dirs.contains(rel) || meta.links.containsKey(rel)
                || meta.specials.contains(rel)) return false;
        File[] kids = dirFile.listFiles();
        if (kids == null) return false;
        for (File k : kids) {
            String kRel = relLexical(root, k);
            if (meta.files.containsKey(kRel) || meta.dirs.contains(kRel)
                    || meta.links.containsKey(kRel)
                    || meta.specials.contains(kRel)) return false;
            if (k.isDirectory() && !isSymlink(k)
                    && !isAllAdded(root, meta, k)) return false;
        }
        return true;
    }

    private static boolean hasCopy(File dir, String rel,
                                   Map<String, String> captured) {
        return "C".equals(captured.get(rel))
                && new File(new File(dir, FILES), rel).isFile();
    }

    // ---------------- 扫描/meta/记录 ----------------

    private static class Entry {
        long size;
        long mtime;
        String sha256;
        int mode = -1; // POSIX 权限位（0777），-1=未记录/读不到
    }

    private static class Meta {
        long time;
        String label = "";
        Map<String, Entry> files = new TreeMap<String, Entry>();
        Set<String> dirs = new LinkedHashSet<String>();
        Map<String, String> links = new TreeMap<String, String>();
        Map<String, Integer> dirModes = new TreeMap<String, Integer>();
        Set<String> specials = new LinkedHashSet<String>();
        /** 曾被修改目标过的文件：本快照内扫描/捕获一律重算哈希，
         *  不走大小+mtime 快速路径（meta rehash 行持久化）。 */
        Set<String> rehash = new LinkedHashSet<String>();
    }

    private static class Scan {
        Map<String, Entry> files = new TreeMap<String, Entry>();
        Set<String> dirs = new LinkedHashSet<String>();
        Map<String, String> links = new TreeMap<String, String>();
        Map<String, Integer> dirModes = new TreeMap<String, Integer>();
        Set<String> specials = new LinkedHashSet<String>();
    }

    /** POSIX 权限位（rwxrwxrwx -> 0777），读不到返回 -1（不猜）。 */
    static int posixMode(File f) {
        try {
            java.util.Set<java.nio.file.attribute.PosixFilePermission> ps =
                    Files.getPosixFilePermissions(f.toPath());
            int mode = 0;
            java.nio.file.attribute.PosixFilePermission[] order = {
                java.nio.file.attribute.PosixFilePermission.OWNER_READ,
                java.nio.file.attribute.PosixFilePermission.OWNER_WRITE,
                java.nio.file.attribute.PosixFilePermission.OWNER_EXECUTE,
                java.nio.file.attribute.PosixFilePermission.GROUP_READ,
                java.nio.file.attribute.PosixFilePermission.GROUP_WRITE,
                java.nio.file.attribute.PosixFilePermission.GROUP_EXECUTE,
                java.nio.file.attribute.PosixFilePermission.OTHERS_READ,
                java.nio.file.attribute.PosixFilePermission.OTHERS_WRITE,
                java.nio.file.attribute.PosixFilePermission.OTHERS_EXECUTE};
            for (int i = 0; i < order.length; i++)
                if (ps.contains(order[i])) mode |= (1 << (8 - i));
            return mode;
        } catch (Exception e) {
            return -1;
        }
    }

    static boolean applyMode(File f, int mode) {
        if (mode < 0) return true;
        try {
            java.util.Set<java.nio.file.attribute.PosixFilePermission> ps =
                    new java.util.HashSet<java.nio.file.attribute.PosixFilePermission>();
            java.nio.file.attribute.PosixFilePermission[] order = {
                java.nio.file.attribute.PosixFilePermission.OWNER_READ,
                java.nio.file.attribute.PosixFilePermission.OWNER_WRITE,
                java.nio.file.attribute.PosixFilePermission.OWNER_EXECUTE,
                java.nio.file.attribute.PosixFilePermission.GROUP_READ,
                java.nio.file.attribute.PosixFilePermission.GROUP_WRITE,
                java.nio.file.attribute.PosixFilePermission.GROUP_EXECUTE,
                java.nio.file.attribute.PosixFilePermission.OTHERS_READ,
                java.nio.file.attribute.PosixFilePermission.OTHERS_WRITE,
                java.nio.file.attribute.PosixFilePermission.OTHERS_EXECUTE};
            for (int i = 0; i < order.length; i++)
                if ((mode & (1 << (8 - i))) != 0) ps.add(order[i]);
            Files.setPosixFilePermissions(f.toPath(), ps);
            return posixMode(f) == mode;
        } catch (Exception e) {
            return false;
        }
    }

    /** 扫描 ws（排除顶层表内项；符号链接只记录不跟随）。hint 中
     *  小文件 size+mtime 一致且不在 modified 集才复用 sha，其余
     *  重算哈希。 */
    private static Scan scan(File root, Map<String, Entry> hint,
                             Set<String> modified) {
        Scan scan = new Scan();
        scanInto(root, "", scan, hint,
                modified == null ? Collections.<String>emptySet() : modified);
        return scan;
    }

    private static void scanInto(File dir, String prefix, Scan scan,
                                 Map<String, Entry> hint,
                                 Set<String> modified) {
        File[] kids = dir.listFiles();
        if (kids == null) {
            throw new RuntimeException("扫描目录失败（无法列出）: " + dir);
        }
        for (File f : kids) {
            if (Thread.currentThread().isInterrupted())
                throw new RuntimeException("已取消（扫描中断，未完成）");
            String rel = prefix.isEmpty() ? f.getName() : prefix + "/" + f.getName();
            if (isExcluded(rel)) continue;
            if (isSymlink(f)) {
                scan.links.put(rel, readLink(f));
            } else if (f.isDirectory()) {
                scan.dirs.add(rel);
                int dm = posixMode(f);
                if (dm >= 0) scan.dirModes.put(rel, Integer.valueOf(dm));
                scanInto(f, rel, scan, hint, modified);
            } else if (f.isFile()) {
                Entry e = new Entry();
                e.size = f.length();
                e.mtime = f.lastModified();
                e.mode = posixMode(f);
                Entry h = hint == null ? null : hint.get(rel);
                if (h != null && h.sha256 != null
                        && hashReusable(h.size, h.mtime, e.size, e.mtime,
                                modified.contains(rel))) {
                    e.sha256 = h.sha256;
                } else {
                    e.sha256 = sha256(f);
                }
                scan.files.put(rel, e);
            } else {
                // 特殊文件（fifo/设备/socket）：记录存在，回滚时明确报
                // 无法恢复，不静默当不存在
                scan.specials.add(rel);
            }
        }
    }

    private static Meta readMeta(File dir) {
        File f = new File(dir, META);
        if (!f.isFile()) throw new RuntimeException("快照不存在或已损坏: " + dir);
        List<String> lines = readLines(f);
        if (!lines.isEmpty() && "#snapshot v1".equals(lines.get(0))) {
            // 旧 v1 无 mtime/dir/link/#end 完整性校验：明确拒绝，不按残缺清单回滚；
            // clean/cleanLimits 会把它算损坏跳过、不误删，可人工处理。
            throw new RuntimeException("快照 meta 为旧 v1 格式，已拒绝（不回滚、"
                    + "清理时不自动删除）: " + dir);
        }
        if (lines.isEmpty() || !"#snapshot v2".equals(lines.get(0))) {
            throw new RuntimeException("快照 meta 损坏（头不对）: " + dir);
        }
        boolean v2 = true;
        Meta m = new Meta();
        int entryCount = 0;
        boolean sawEnd = false;
        for (int li = 1; li < lines.size(); li++) {
            String line = lines.get(li);
            if (line.startsWith("#end\t")) {
                if (li != lines.size() - 1) {
                    throw new RuntimeException("快照 meta 损坏（#end 不在末尾）: " + dir);
                }
                String[] p = line.split("\t", -1);
                if (p.length != 3) throw corrupt(dir, line);
                long declared;
                try {
                    declared = Long.parseLong(p[1]);
                } catch (NumberFormatException e) {
                    throw corrupt(dir, line);
                }
                if (declared != entryCount) {
                    throw new RuntimeException("快照 meta 损坏（条目数不符: 声明 "
                            + declared + " 实际 " + entryCount + "）: " + dir);
                }
                StringBuilder body = new StringBuilder();
                for (int i = 0; i < li; i++) body.append(lines.get(i)).append('\n');
                if (!sha256Text(body.toString()).equals(p[2])) {
                    throw new RuntimeException("快照 meta 损坏（完整性校验失败）: " + dir);
                }
                sawEnd = true;
            } else if (line.startsWith("id=")) {
                // 不强制与目录名一致（快照目录可能被改名搬移）
            } else if (line.startsWith("time=")) {
                try {
                    m.time = Long.parseLong(line.substring(5).trim());
                } catch (NumberFormatException e) {
                    throw corrupt(dir, line);
                }
            } else if (line.startsWith("label=")) {
                m.label = unescape(line.substring(6));
            } else if (line.startsWith("file\t")) {
                String[] p = line.split("\t", -1);
                Entry e = new Entry();
                String relRaw;
                try {
                    if (v2) {
                        if (p.length != 5) throw corrupt(dir, line);
                        e.size = Long.parseLong(p[1]);
                        e.mtime = Long.parseLong(p[2]);
                        e.sha256 = p[3];
                        relRaw = p[4];
                    } else {
                        if (p.length != 4) throw corrupt(dir, line);
                        e.size = Long.parseLong(p[1]);
                        e.mtime = 0;
                        e.sha256 = p[2];
                        relRaw = p[3];
                    }
                } catch (NumberFormatException ex) {
                    throw corrupt(dir, line);
                }
                if (e.size < 0 || !e.sha256.matches("[0-9a-f]{64}")) {
                    throw corrupt(dir, line);
                }
                String rel = cleanRel(unescape(relRaw));
                if (rel == null) throw corrupt(dir, line);
                entryCount++;
                if (isExcluded(rel)) continue; // 旧快照含现已排除的路径：忽略不报错
                if (m.dirs.contains(rel) || m.links.containsKey(rel))
                    throw corrupt(dir, line);
                if (m.files.put(rel, e) != null) throw corrupt(dir, line);
            } else if (line.startsWith("dir\t")) {
                String rel = cleanRel(unescape(line.substring(4)));
                if (rel == null) throw corrupt(dir, line);
                entryCount++;
                if (!isExcluded(rel)) {
                    if (m.files.containsKey(rel) || m.links.containsKey(rel)
                            || !m.dirs.add(rel)) throw corrupt(dir, line);
                }
            } else if (line.startsWith("link\t")) {
                String[] p = line.split("\t", -1);
                if (p.length != 3) throw corrupt(dir, line);
                String rel = cleanRel(unescape(p[1]));
                if (rel == null) throw corrupt(dir, line);
                entryCount++;
                if (!isExcluded(rel)) {
                    if (m.files.containsKey(rel) || m.dirs.contains(rel)
                            || m.links.put(rel, unescape(p[2])) != null)
                        throw corrupt(dir, line);
                }
            } else if (line.startsWith("mode\t") || line.startsWith("dmode\t")) {
                String[] p = line.split("\t", -1);
                if (p.length != 3) throw corrupt(dir, line);
                int mode;
                try { mode = Integer.parseInt(p[1]); }
                catch (NumberFormatException e) { throw corrupt(dir, line); }
                if (mode < 0 || mode > 0777) throw corrupt(dir, line);
                String rel = cleanRel(unescape(p[2]));
                if (rel == null) throw corrupt(dir, line);
                entryCount++;
                if (!isExcluded(rel)) {
                    if (line.startsWith("dmode\t")) {
                        if (!m.dirs.contains(rel)) throw corrupt(dir, line);
                        m.dirModes.put(rel, Integer.valueOf(mode));
                    } else {
                        Entry fe = m.files.get(rel);
                        if (fe == null) throw corrupt(dir, line);
                        fe.mode = mode;
                    }
                }
            } else if (line.startsWith("rehash\t")) {
                String rel = cleanRel(unescape(line.substring(7)));
                if (rel == null) throw corrupt(dir, line);
                entryCount++;
                if (!isExcluded(rel)) m.rehash.add(rel);
            } else if (line.startsWith("special\t")) {
                String rel = cleanRel(unescape(line.substring(8)));
                if (rel == null) throw corrupt(dir, line);
                entryCount++;
                if (!isExcluded(rel)) m.specials.add(rel);
            } else if (!line.isEmpty()) {
                throw corrupt(dir, line);
            }
        }
        if (v2 && !sawEnd) {
            throw new RuntimeException("快照 meta 损坏（缺完整性标记，可能写一半）: " + dir);
        }
        return m;
    }

    private static RuntimeException corrupt(File dir, String line) {
        return new RuntimeException("快照 meta 损坏（行格式不对: "
                + (line.length() > 80 ? line.substring(0, 80) + "..." : line)
                + "）: " + dir);
    }

    private static Map<String, String> readCaptured(File dir) {
        Map<String, String> map = new LinkedHashMap<String, String>();
        File f = new File(dir, CAPTURED);
        // begin 必建 captured.txt；缺失即损坏，不能当"什么都没捕获"继续回滚/清理
        if (!f.isFile()) {
            throw new RuntimeException("快照 captured 记录缺失（已损坏，未自动删除）: "
                    + dir);
        }
        List<String> lines = readLines(f);
        boolean sawEnd = false;
        for (int li = 0; li < lines.size(); li++) {
            String line = lines.get(li);
            if (line.startsWith("#end\t")) {
                if (li != lines.size() - 1) throw capturedCorrupt(dir);
                String[] p = line.split("\t", -1);
                if (p.length != 3) throw capturedCorrupt(dir);
                long declared;
                try { declared = Long.parseLong(p[1]); }
                catch (NumberFormatException e) { throw capturedCorrupt(dir); }
                if (declared != map.size()) throw capturedCorrupt(dir);
                StringBuilder body = new StringBuilder();
                for (int i = 0; i < li; i++) body.append(lines.get(i)).append('\n');
                if (!sha256Text(body.toString()).equals(p[2]))
                    throw capturedCorrupt(dir);
                sawEnd = true;
                continue;
            }
            if (line.isEmpty()) throw capturedCorrupt(dir);
            int tab = line.indexOf('\t');
            if (tab <= 0) throw capturedCorrupt(dir);
            String type = line.substring(0, tab);
            String rel = cleanRel(unescape(line.substring(tab + 1)));
            if (rel == null || isExcluded(rel)
                    || !("C".equals(type) || "A".equals(type)
                    || "X".equals(type) || "L".equals(type) || "D".equals(type))) {
                throw capturedCorrupt(dir);
            }
            // 重复记录说明记录被改坏/并发写坏：判损坏，不取第一条冒充
            if (map.put(rel, type) != null) throw capturedCorrupt(dir);
        }
        // 无 #end 的是旧格式 captured：结构校验已做，接受；新写入一律带 #end。
        return map;
    }

    private static RuntimeException capturedCorrupt(File dir) {
        return new RuntimeException("快照 captured 记录损坏（校验失败，未自动删除）: "
                + dir);
    }

    private static void writeCaptured(File dir, Map<String, String> captured) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : captured.entrySet()) {
            sb.append(e.getValue()).append('\t')
                    .append(escape(e.getKey())).append('\n');
        }
        String body = sb.toString();
        sb.append("#end\t").append(captured.size()).append('\t')
                .append(sha256Text(body)).append('\n');
        writeTextAtomic(new File(dir, CAPTURED), sb.toString());
    }

    private static List<String> snapshotIds(File root) {
        List<String> ids = new ArrayList<String>();
        File snapRoot = new File(root, SNAP_DIR);
        File[] kids = snapRoot.listFiles();
        if (kids != null) {
            for (File f : kids) {
                if (f.isDirectory() && !isSymlink(f)
                        && !f.getName().startsWith(".")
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
                || snapId.contains("..") || snapId.startsWith(".")) {
            throw new IllegalArgumentException("快照 id 不合法: " + snapId);
        }
        File dir = new File(new File(root, SNAP_DIR), snapId);
        ensureInside(root, dir);
        if (!new File(dir, META).isFile()) {
            throw new IllegalArgumentException("快照不存在: " + snapId);
        }
        return dir;
    }

    /**
     * target 相对 root 的路径（"/" 分隔）；越界抛异常；等于 root 返回 ""。
     * target 本身是符号链接时按链接路径本身算（不解析到目标），
     * 否则按 canonical 路径算（父目录链接指向工作区外会被判越界）。
     */
    private static String relOf(File root, File target) {
        File abs = target.getAbsoluteFile();
        if (isSymlink(abs)) {
            String rel = stripRoot(root, abs);
            if (rel != null) return rel;
            File parent = abs.getParentFile();
            if (parent != null) {
                String parentRel = relOf(root, parent);
                return parentRel.isEmpty() ? abs.getName()
                        : parentRel + "/" + abs.getName();
            }
            throw new IllegalArgumentException("路径在工作区外: " + target);
        }
        File canon = canonical(target);
        String rel = stripRoot(root, canon);
        if (rel == null) {
            throw new IllegalArgumentException("路径在工作区外: " + target);
        }
        return rel;
    }

    /** file 在 root 下时返回相对路径（等于 root 返回 ""），否则 null。纯词法，不解析链接。 */
    private static String stripRoot(File root, File file) {
        String rootPath = root.getPath();
        String path = file.getPath();
        if (path.equals(rootPath)) return "";
        String prefix = rootPath.endsWith(File.separator)
                ? rootPath : rootPath + File.separator;
        if (!path.startsWith(prefix)) return null;
        return path.substring(prefix.length()).replace(File.separatorChar, '/');
    }

    private static String relLexical(File root, File file) {
        String rel = stripRoot(root, file.getAbsoluteFile());
        return rel == null ? file.getName() : rel;
    }

    /**
     * 清洗用户给的相对路径：拒绝绝对路径、..、空路径；合法返回规范形式，否则 null。
     * 不 trim、不把反斜杠当分隔符——首尾空格、反斜杠、Tab 都是合法文件名的一部分。
     */
    private static String cleanRel(String rel) {
        if (rel == null || rel.isEmpty() || rel.startsWith("/")
                || rel.matches("^[A-Za-z]:/.*") || rel.indexOf('\0') >= 0) {
            return null;
        }
        List<String> parts = new ArrayList<String>();
        for (String p : rel.split("/", -1)) {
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
        int slash = rel.indexOf('/');
        String top = slash < 0 ? rel : rel.substring(0, slash);
        for (String ex : EXCLUDED_TOP) {
            if (ex.equals(top)) return true;
        }
        // 写前备份 <名>.bak-<14位时间戳>[-序号] 不进快照扫描：
        // 否则历代 .bak 被每个新快照再复制一份滚雪球（真机 1.4G 相关）。
        String base = rel.substring(rel.lastIndexOf('/') + 1);
        return base.matches(".*\\.bak-[0-9]{14}(-[0-9]+)?");
    }
    /** 是否写前备份命名（供 .bak 保留上限清理与测试）。 */
    public static boolean isBakName(String name) {
        return name != null && name.matches(".*\\.bak-[0-9]{14}(-[0-9]+)?");
    }

    private static void ensureInside(File parent, File child) {
        String p = canonical(parent).getPath();
        // child 可能含特殊文件名且尚不存在：canonical 会解析已存在前缀，足够判越界
        String c = canonical(child).getPath();
        String prefix = p.endsWith(File.separator) ? p : p + File.separator;
        if (!c.equals(p) && !c.startsWith(prefix)) {
            throw new IllegalArgumentException("路径越界: " + child);
        }
    }

    /** 回滚写入前确认父目录链没有符号链接，防止写穿到工作区外。 */
    private static void checkParentNotSymlink(File root, String rel) {
        String[] parts = rel.split("/", -1);
        File cur = root;
        for (int i = 0; i < parts.length - 1; i++) {
            cur = new File(cur, parts[i]);
            if (isSymlink(cur)) {
                throw new RuntimeException("父目录是符号链接，拒绝写穿: " + rel);
            }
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
        return Files.isSymbolicLink(f.toPath());
    }

    private static boolean lexists(File f) {
        return f.exists() || isSymlink(f);
    }

    private static String readLink(File f) {
        try {
            return Files.readSymbolicLink(f.toPath()).toString();
        } catch (Exception e) {
            throw new RuntimeException("读符号链接失败: " + f + " " + e.getMessage(), e);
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
            return hex(md.digest());
        } catch (Exception e) {
            throw new RuntimeException("计算哈希失败: " + f + " " + e.getMessage(), e);
        }
    }

    private static String sha256Text(String text) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return hex(md.digest(text.getBytes("UTF-8")));
        } catch (Exception e) {
            throw new RuntimeException("计算哈希失败: " + e.getMessage(), e);
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xf, 16));
            sb.append(Character.forDigit(b & 0xf, 16));
        }
        return sb.toString();
    }

    private static void copyFile(File src, File dst) {
        // dst 是符号链接时先删链接本身，绝不跟随写穿到链接目标
        if (isSymlink(dst) && !dst.delete()) {
            throw new RuntimeException("复制目标是符号链接且删不掉，拒绝写穿: " + dst);
        }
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

    /** 临时文件+重命名原子写，读者不会看到写一半的内容。 */
    private static void writeTextAtomic(File f, String text) {
        File parent = f.getAbsoluteFile().getParentFile();
        File tmp = new File(parent, f.getName() + ".tmp-" + System.nanoTime());
        try {
            Writer w = new OutputStreamWriter(new FileOutputStream(tmp), "UTF-8");
            try {
                w.write(text);
            } finally {
                w.close();
            }
        } catch (Exception e) {
            tmp.delete();
            throw new RuntimeException("写文件失败: " + f + " " + e.getMessage(), e);
        }
        if (!tmp.renameTo(f)) {
            // 个别文件系统不允许覆盖重命名：原文件先改名备份，换入失败再恢复，
            // 不出现删了原文件又换不进来的半截状态
            File bak = new File(parent, f.getName() + ".bak-" + System.nanoTime());
            boolean backedUp = lexists(f) && f.renameTo(bak);
            if (lexists(f) && !backedUp) {
                tmp.delete();
                throw new RuntimeException("写文件失败（无法替换，原文件未动）: " + f);
            }
            if (!tmp.renameTo(f)) {
                tmp.delete();
                if (backedUp && !bak.renameTo(f)) {
                    throw new RuntimeException("写文件失败且原文件恢复失败，备份在: "
                            + bak);
                }
                throw new RuntimeException("写文件失败（无法改名，原文件已恢复）: " + f);
            }
            if (backedUp) bak.delete();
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
        // 符号链接只删链接本身，绝不跟随删目标内容
        if (isSymlink(f)) return f.delete() || !lexists(f);
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids == null) return false; // 列不出目录：不假装删干净
            boolean ok = true;
            for (File k : kids) if (!deleteTree(k)) ok = false;
            return f.delete() && ok || !lexists(f);
        }
        return f.delete() || !lexists(f);
    }

    /** 删除新增文件后清理变空的父目录，但任务前就存在的目录（meta.dirs）保留。 */
    private static void pruneEmptyParents(File root, Meta meta, File dir) {
        File cur = dir;
        while (cur != null) {
            String rel = stripRoot(root, canonical(cur));
            if (rel == null || rel.isEmpty()) return;
            if (meta.dirs.contains(rel)) return;
            String[] kids = cur.list();
            if (kids == null || kids.length > 0) return;
            if (!cur.delete()) return;
            cur = cur.getParentFile();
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

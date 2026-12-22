package com.lvmancang.apkaistudio;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * split 合并纯文件逻辑（桌面可测，MainActivity 桥接层只做锁/快照/
 * Manifest 属性与报告拼装）。v4.4.0 从 MainActivity 内嵌 mergeDir/
 * verifyMergedSplits 抽出并补齐缺口：
 *
 * <ul>
 *   <li>dex 冲突重编号：split 的 classes*.dex 与工作区同名不同内容时
 *       不再冲突丢弃，按下一个空闲序号并入 classesN.dex（内容已在
 *       任一 classes*.dex 中则记已相同，重合并幂等不重复加 dex）。
 *       dex 序号连续性由 Packer.precheck 再把关。</li>
 *   <li>resources.arsc 真合并（Arsc.mergeTables：同 package 新
 *       config 并入、同 config 补缺失条目）；同条目不同值等冲突
 *       明示保留 base，不静默丢 split 资源。</li>
 *   <li>lib/*.so 同名不同内容：声明该 ABI 的 split 胜（见
 *       splitMatchesAbi），未声明者不覆盖已有 split 的 .so 记冲突；
 *       覆盖 base 时胜者与原因写进报告。</li>
 *   <li>其余同名不同内容（res/assets 等）：保留工作区版记冲突，
 *       调用方据此 PARTIAL 不写 .merged。</li>
 *   <li>符号链接不合并记冲突（旧版复制链接进工作区、打包时被跳过，
 *       verify 又不查链接，等于静默丢条目）；split 的旧签名文件
 *       （META-INF/*.SF 等）跳过并列出，不进工作区冒充内容。</li>
 *   <li>空目录合并并在 verify 中核对存在，不静默丢。</li>
 * </ul>
 *
 * verify 与 merge 同口径：dex 逐 distinct 内容核对任一 classes*.dex
 * 命中（重编号后原名对不上不算缺失；同内容多 split 只需一份，
 * 不同内容缺一份即报），lib .so 以任一 split 版本为准，
 * 其余文件须与每个含它的 split 一致；Manifest 仍声明 split 属性
 * 算未完全合并。返回问题清单，空=复核通过。
 */
public final class SplitMerge {

    private SplitMerge() {}

    /** merge 结果计数与明细（报告拼装在调用方）。 */
    public static class Result {
        public int copied;
        public int libOverwritten;
        public int conflicts;
        public int identical;
        /** 冲突明细（每行一条，最多记 50 条，conflicts 为总数）。 */
        public StringBuilder conflictList = new StringBuilder();
        /** lib 覆盖胜者 rel -> 说明。 */
        public Map<String, String> libWinner = new TreeMap<String, String>();
        /** dex 重编号明细，如 "split_a: classes.dex -> classes3.dex"。 */
        public List<String> renamedDex = new ArrayList<String>();
        /** 跳过的旧签名文件（split: rel），不算冲突也不进工作区。 */
        public List<String> skippedSignatures = new ArrayList<String>();
        /** arsc 真合并明细。 */
        public List<String> mergedArsc = new ArrayList<String>();
    }

    /**
     * 把 splitDirs（已排序）逐个合并进 ws。调用方负责合并前快照、
     * split 与 base 包名/版本一致性校验、Manifest split 属性处理，
     * 以及合并后 verify 通过才写 .merged 标记。
     */
    public static Result merge(File ws, List<File> splitDirs) throws Exception {
        Result r = new Result();
        for (File d : splitDirs) {
            mergeDir(ws, d, "", d.getName(), r);
        }
        return r;
    }

    private static void mergeDir(File wsRoot, File src, String relPrefix,
                                 String splitName, Result r) throws Exception {
        checkInterrupted();
        File[] fs = src.listFiles();
        if (fs == null) throw new IOException(
                "无法列出 split 目录，合并中止: " + src);
        Arrays.sort(fs);
        for (File f : fs) {
            checkInterrupted();
            String rel = relPrefix.isEmpty() ? f.getName()
                    : relPrefix + "/" + f.getName();
            if (rel.equals("AndroidManifest.xml") || rel.equals(".opened"))
                continue;
            File dst = new File(wsRoot, rel);
            if (isSymlink(f)) {
                conflict(r, splitName + ": " + rel
                        + "（符号链接未合并：打包会跳过链接，须换成真实文件）");
                continue;
            }
            if (f.isDirectory()) {
                if (isSymlink(dst)) {
                    conflict(r, splitName + ": " + rel
                            + "（目标是符号链接目录，拒绝递归防写穿）");
                    continue;
                }
                if (lexists(dst) && !dst.isDirectory()) {
                    conflict(r, splitName + ": " + rel
                            + "（目标是文件、split 是目录）");
                    continue;
                }
                if (!dst.isDirectory() && !dst.mkdirs() && !dst.isDirectory())
                    throw new IOException("建目录失败: " + dst);
                mergeDir(wsRoot, f, rel, splitName, r);
                continue;
            }
            if (!f.isFile()) {
                conflict(r, splitName + ": " + rel
                        + "（特殊文件未合并，非普通文件/目录）");
                continue;
            }
            if (isSignatureFile(rel)) {
                r.skippedSignatures.add(splitName + ": " + rel);
                continue;
            }
            if (isTopDex(rel)) {
                mergeDex(wsRoot, f, rel, splitName, r);
                continue;
            }
            if (!lexists(dst)) {
                copyFile(f, dst);
                r.copied++;
                if (isLibSo(rel)) r.libWinner.put(rel, splitName);
            } else if (dst.isDirectory() && !isSymlink(dst)) {
                conflict(r, splitName + ": " + rel
                        + "（目标是目录、split 是文件）");
            } else if (rel.equals("resources.arsc") && !isSymlink(dst)
                    && dst.isFile()) {
                // 同内容也不能捷径 identical：畸形 other/lastPublic
                // 须经 mergeTables 自合并校验，冲突明示不假成功
                mergeArsc(f, dst, splitName, r);
            } else if (!isSymlink(dst) && sameContent(f, dst)) {
                r.identical++;
                if (isLibSo(rel) && !r.libWinner.containsKey(rel))
                    r.libWinner.put(rel, splitName);
            } else if (isLibSo(rel)) {
                mergeLibSo(f, dst, rel, splitName, r);
            } else if (rel.equals("resources.arsc")) {
                mergeArsc(f, dst, splitName, r);
            } else {
                conflict(r, splitName + ": " + rel
                        + "（同名不同内容，保留工作区版）");
            }
        }
    }

    /** arsc 真合并：成功原子写回工作区；冲突保留 base 记冲突。 */
    private static void mergeArsc(File f, File dst, String splitName,
                                  Result r) throws Exception {
        if (isSymlink(dst) || dst.isDirectory() || isSymlink(f)) {
            conflict(r, splitName + ": resources.arsc（目标/来源是链接或目录，"
                    + "拒绝读穿/写穿）");
            return;
        }
        if (dst.length() > 256L * 1024 * 1024
                || f.length() > 256L * 1024 * 1024) {
            conflict(r, splitName + ": resources.arsc 超 256MB 上限，拒绝合并");
            return;
        }
        byte[] baseBytes = java.nio.file.Files.readAllBytes(dst.toPath());
        byte[] splitBytes = java.nio.file.Files.readAllBytes(f.toPath());
        Arsc.MergeResult mr = Arsc.mergeTables(baseBytes, splitBytes);
        if (mr.data == null) {
            conflict(r, splitName + ": resources.arsc 真合并冲突，保留 base 版: "
                    + mr.conflicts);
            return;
        }
        File tmp = new File(dst.getAbsoluteFile().getParentFile(),
                "resources.arsc.merge-tmp-" + System.nanoTime());
        try {
            java.nio.file.Files.write(tmp.toPath(), mr.data);
            Packer.renameReplace(tmp, dst);
        } catch (Exception e) {
            tmp.delete();
            throw e;
        }
        if (mr.addedEntries == 0 && mr.addedTypeChunks == 0
                && mr.addedPackages == 0 && mr.addedGlobalStrings == 0
                && mr.addedKeys == 0 && mr.addedTypeNames == 0
                && mr.specChanged == 0 && mr.addedStyles == 0
                && mr.addedOtherEntries == 0 && mr.headerChanged == 0) {
            r.identical++;
        } else {
            r.copied++;
            r.mergedArsc.add(splitName + ": resources.arsc " + mr.notes);
        }
    }

    /** dex 并入：同名缺失直接放；内容已在任一 classes*.dex 记相同；
     *  同名冲突重编号到下一个空闲 classesN.dex，不丢 split 的 dex。 */
    private static void mergeDex(File wsRoot, File f, String rel,
                                 String splitName, Result r) throws Exception {
        String hash = sha256Hex(f);
        File dst = new File(wsRoot, rel);
        if (!lexists(dst)) {
            // 同名位置空着，但内容可能已以重编号形式并入（重合并）
            if (dexContentPresent(wsRoot, hash)) {
                r.identical++;
                return;
            }
            copyFile(f, dst);
            r.copied++;
            return;
        }
        if (dst.isDirectory() || isSymlink(dst)) {
            conflict(r, splitName + ": " + rel
                    + "（目标是目录/链接、split 是 dex 文件）");
            return;
        }
        if (hash.equals(sha256Hex(dst)) || dexContentPresent(wsRoot, hash)) {
            r.identical++;
            return;
        }
        int n = 2;
        while (lexists(new File(wsRoot, "classes" + n + ".dex"))) n++;
        String renamed = "classes" + n + ".dex";
        copyFile(f, new File(wsRoot, renamed));
        r.copied++;
        r.renamedDex.add(splitName + ": " + rel + " -> " + renamed
                + "（与工作区 " + rel + " 不同内容，重编号并入不丢 dex）");
    }

    private static boolean dexContentPresent(File wsRoot, String hash)
            throws Exception {
        File[] top = wsRoot.listFiles();
        if (top == null) return false;
        for (File f : top) {
            if (f.isFile() && !isSymlink(f) && isTopDex(f.getName())
                    && hash.equals(sha256Hex(f))) return true;
        }
        return false;
    }

    private static java.util.Set<String> workspaceDexHashes(File wsRoot)
            throws Exception {
        java.util.Set<String> out = new java.util.HashSet<String>();
        File[] top = wsRoot.listFiles();
        if (top == null) return out;
        for (File f : top) {
            if (f.isFile() && !isSymlink(f) && isTopDex(f.getName()))
                out.add(sha256Hex(f));
        }
        return out;
    }

    private static void mergeLibSo(File f, File dst, String rel,
                                   String splitName, Result r)
            throws Exception {
        String prevWinner = r.libWinner.get(rel);
        if (prevWinner != null && !splitMatchesAbi(splitName, rel)) {
            conflict(r, splitName + ": " + rel + "（与 " + prevWinner
                    + " 的 .so 不同，本 split 名未声明该 ABI，未覆盖）");
            return;
        }
        copyFile(f, dst);
        r.copied++;
        r.libOverwritten++;
        r.libWinner.put(rel, splitName + "（覆盖 "
                + (prevWinner != null ? prevWinner
                        : "base" + (splitMatchesAbi(splitName, rel) ? ""
                                : "，split 名未声明该 ABI"))
                + "）");
    }

    private static void conflict(Result r, String line) {
        r.conflicts++;
        if (r.conflicts <= 50) r.conflictList.append("  ").append(line).append('\n');
    }

    /**
     * split 名是否声明 rel 的 ABI（如 split_config.arm64_v8a 对
     * lib/arm64-v8a/）。精确边界匹配：子串命中不算（x86_64 含
     * x86、armeabi_v7a 含 armeabi 都不是声明该 ABI）。
     */
    static boolean splitMatchesAbi(String splitName, String rel) {
        String[] parts = rel.split("/");
        if (parts.length < 3 || !"lib".equals(parts[0])) return false;
        String abi = parts[1].replace('-', '_').toLowerCase(Locale.US);
        String name = splitName.replace('-', '_').toLowerCase(Locale.US);
        int from = 0;
        while (true) {
            int i = name.indexOf(abi, from);
            if (i < 0) return false;
            boolean beforeOk = i == 0
                    || !Character.isLetterOrDigit(name.charAt(i - 1));
            int end = i + abi.length();
            boolean afterOk = end == name.length()
                    || (name.charAt(end) != '_'
                        && !Character.isLetterOrDigit(name.charAt(end)));
            if (beforeOk && afterOk) return true;
            from = i + 1;
        }
    }

    // ------------------------------------------------------------------ verify

    /**
     * 复核合并结果是否名副其实：逐 split 文件核对工作区对应内容
     * （dex 逐 distinct 内容任一 classes*.dex 命中、lib .so 任一 split 版本命中、
     * 其余须与每个 split 一致），空目录须存在，符号链接/签名文件
     * 口径同 merge，Manifest 仍声明 split 属性算未完全合并。
     */
    public static List<String> verify(File ws) {
        List<String> problems = new ArrayList<String>();
        File splits = new File(ws, "_splits");
        if (!splits.isDirectory()) {
            problems.add("无 _splits 目录，.merged 标记无依据");
            return problems;
        }
        List<File> splitDirs = splitDirs(splits);
        if (splitDirs.isEmpty()) {
            problems.add("_splits 里没有 split 子目录，.merged 标记无依据");
            return problems;
        }
        Map<String, List<Object[]>> byRel =
                new TreeMap<String, List<Object[]>>();
        List<String> dirs = new ArrayList<String>();
        for (File d : splitDirs) collectSplitFiles(d, d, "", byRel, dirs, problems);
        for (String rel : dirs) {
            File dst = new File(ws, rel);
            if (!dst.isDirectory() || isSymlink(dst)) {
                problems.add("缺失目录: " + rel + "（split 里有，工作区没有）");
                if (problems.size() >= 50) break;
            }
        }
        for (Map.Entry<String, List<Object[]>> e : byRel.entrySet()) {
            String rel = e.getKey();
            try {
                if (isTopDex(rel)) {
                    // 逐 distinct 内容核对：任一命中不掩盖另一 split 同名
                    // dex 缺失；同内容多 split merge 只留一份，按哈希去重
                    java.util.Set<String> wsDex = workspaceDexHashes(ws);
                    java.util.Set<String> seen = new java.util.HashSet<String>();
                    for (Object[] src : e.getValue()) {
                        String hash = sha256Hex((File) src[1]);
                        if (!seen.add(hash)) continue;
                        if (!wsDex.contains(hash))
                            problems.add("缺失: " + rel + "（split " + src[0]
                                    + " 的 dex 内容不在工作区任一 classes*.dex 中）");
                    }
                } else {
                    File dst = new File(ws, rel);
                    if (!dst.isFile() || isSymlink(dst)) {
                        problems.add(dst.exists()
                                ? "不一致: " + rel + "（工作区目标不是普通文件）"
                                : "缺失: " + rel + "（split 里有，工作区没有）");
                        continue;
                    }
                    if (rel.equals("resources.arsc")) {
                        // 合并后 arsc 与任一 split 字节都不同属正常：
                        // 以「再合并 split 不新增条目/chunk 且无冲突」
                        // 为包含判据，缺条目/冲突都报不一致。
                        byte[] wsBytes = java.nio.file.Files
                                .readAllBytes(dst.toPath());
                        for (Object[] src : e.getValue()) {
                            byte[] splitBytes = java.nio.file.Files
                                    .readAllBytes(((File) src[1]).toPath());
                            Arsc.MergeResult mr = Arsc.mergeTables(
                                    wsBytes, splitBytes);
                            if (mr.data == null) {
                                problems.add("不一致: resources.arsc 与 split "
                                        + src[0] + " 合并冲突: " + mr.conflicts);
                            } else if (mr.addedEntries > 0
                                    || mr.addedTypeChunks > 0
                                    || mr.addedPackages > 0
                                    || mr.addedGlobalStrings > 0
                                    || mr.addedKeys > 0
                                    || mr.addedTypeNames > 0
                                    || mr.specChanged > 0
                                    || mr.addedStyles > 0
                                    || mr.addedOtherEntries > 0
                                    || mr.headerChanged > 0) {
                                problems.add("缺失: resources.arsc 未包含 split "
                                        + src[0] + " 的资源（条目 "
                                        + mr.addedEntries + "、typeChunk "
                                        + mr.addedTypeChunks + "、全局串 "
                                        + mr.addedGlobalStrings + "、key "
                                        + mr.addedKeys + "、spec "
                                        + mr.specChanged + "、子chunk "
                                        + mr.addedOtherEntries + "、头 "
                                        + mr.headerChanged + " 未并入）");
                            }
                        }
                        continue;
                    }
                    String dstHash = sha256Hex(dst);
                    boolean anyMatch = false;
                    List<String> differ = new ArrayList<String>();
                    for (Object[] src : e.getValue()) {
                        if (dstHash.equals(sha256Hex((File) src[1])))
                            anyMatch = true;
                        else differ.add((String) src[0]);
                    }
                    if (isLibSo(rel)) {
                        if (!anyMatch) problems.add("不一致: " + rel
                                + "（与任一 split 的 .so 都不同）");
                    } else if (!differ.isEmpty()) {
                        problems.add("不一致: " + rel + "（与 split " + differ
                                + " 不同：冲突保留了 base 版，或合并后被手工改过）");
                    }
                }
            } catch (Exception ex) {
                problems.add("无法核对: " + rel + "（" + ex.getMessage() + "）");
            }
            if (problems.size() >= 50) {
                problems.add("…问题过多，只列前 50 条");
                break;
            }
        }
        // 重复类检测：base/split 各带同一类定义时合并包 ART 只取
        // 首份、另一份静默影子，verify 必须报出不写 .merged。
        problems.addAll(duplicateClassProblems(ws));
        File mf = new File(ws, "AndroidManifest.xml");
        if (!mf.isFile() || isSymlink(mf)) {
            problems.add("AndroidManifest.xml 缺失或为符号链接，split 属性未核");
        } else {
            try {
                byte[] data = java.nio.file.Files.readAllBytes(mf.toPath());
                if (Axml.hasSplitAttrsStrict(data))
                    problems.add("Manifest 仍声明 split 属性/uses-split"
                            + "，单包安装可能报 INSTALL_FAILED_MISSING_SPLIT");
            } catch (Exception e) {
                problems.add("Manifest 无法解析，split 属性未核: "
                        + e.getMessage());
            }
        }
        return problems;
    }

    /** 工作区顶层真 dex 间重复定义类清单（空=无；坏 dex 明示）。 */
    public static List<String> duplicateClassProblems(File ws) {
        List<String> out = new ArrayList<String>();
        List<File> dexes = new ArrayList<File>();
        File[] top = ws.listFiles();
        if (top != null) for (File f : top) {
            if (!f.isFile() || isSymlink(f) || !isTopDex(f.getName()))
                continue;
            try {
                byte[] magic = new byte[4];
                InputStream in = new FileInputStream(f);
                int n = in.read(magic); in.close();
                if (n == 4 && magic[0] == 'd' && magic[1] == 'e'
                        && magic[2] == 'x' && magic[3] == '\n')
                    dexes.add(f);
                else
                    out.add("顶层 dex 魔数不符，重复类未核: " + f.getName());
            } catch (Exception e) {
                out.add("顶层 dex 无法读取，重复类未核: " + f.getName()
                        + "（" + e.getMessage() + "）");
            }
        }
        if (dexes.isEmpty()) return out;
        Collections.sort(dexes);
        DexIndex idx = null;
        try {
            idx = DexIndex.fromFiles(dexes);
            int total = 0;
            for (DexIndex.ClassEntry e : idx.definedClasses()) {
                if (e.definedCount > 1) {
                    total++;
                    if (out.size() < 20)
                        out.add("重复类定义: " + e.descriptor + " 定义 "
                                + e.definedCount + " 次（合并包只生效首份，"
                                + "须删重或改名后重合并）");
                }
            }
            if (total > 20)
                out.add("重复类定义共 " + total + " 个，只列前 20 个");
        } catch (Throwable e) {
            out.add("dex 无法解析，重复类未核: "
                    + e.getClass().getSimpleName() + ": " + e.getMessage());
        } finally { if (idx != null) idx.close(); }
        return out;
    }

    public static List<File> splitDirs(File splits) {
        List<File> out = new ArrayList<File>();
        File[] dirs = splits.listFiles();
        if (dirs != null) for (File d : dirs)
            if (d.isDirectory() && !isSymlink(d)) out.add(d);
        Collections.sort(out);
        return out;
    }

    private static void collectSplitFiles(File splitDir, File cur,
            String relPrefix, Map<String, List<Object[]>> byRel,
            List<String> dirs, List<String> problems) {
        File[] fs = cur.listFiles();
        if (fs == null) {
            problems.add("无法列出 split 目录: " + cur);
            return;
        }
        Arrays.sort(fs);
        for (File f : fs) {
            String rel = relPrefix.isEmpty() ? f.getName()
                    : relPrefix + "/" + f.getName();
            if (rel.equals("AndroidManifest.xml") || rel.equals(".opened"))
                continue;
            if (isSymlink(f)) {
                problems.add("未合并: " + splitDir.getName() + ": " + rel
                        + "（符号链接，打包会跳过）");
            } else if (f.isDirectory()) {
                dirs.add(rel);
                collectSplitFiles(splitDir, f, rel, byRel, dirs, problems);
            } else if (f.isFile()) {
                if (isSignatureFile(rel)) continue;
                List<Object[]> list = byRel.get(rel);
                if (list == null) {
                    list = new ArrayList<Object[]>();
                    byRel.put(rel, list);
                }
                list.add(new Object[]{splitDir.getName(), f});
            }
        }
    }

    // ------------------------------------------------------------------ 工具

    static boolean isTopDex(String rel) {
        if (rel.indexOf('/') >= 0) return false;
        return rel.equals("classes.dex")
                || rel.matches("classes[2-9][0-9]*\\.dex");
    }

    static boolean isLibSo(String rel) {
        return rel.startsWith("lib/") && rel.endsWith(".so");
    }

    /** META-INF 顶层签名文件（口径同 Packer.isSignatureFile）。 */
    static boolean isSignatureFile(String rel) {
        if (!rel.startsWith("META-INF/")) return false;
        String name = rel.substring("META-INF/".length());
        if (name.indexOf('/') >= 0) return false;
        String up = name.toUpperCase(Locale.US);
        return up.equals("MANIFEST.MF") || up.endsWith(".SF")
                || up.endsWith(".RSA") || up.endsWith(".DSA")
                || up.endsWith(".EC") || up.startsWith("SIG-");
    }

    static boolean lexists(File f) {
        return f.exists() || isSymlink(f);
    }

    static boolean isSymlink(File f) {
        return java.nio.file.Files.isSymbolicLink(f.toPath());
    }

    private static boolean sameContent(File a, File b) throws Exception {
        return a.length() == b.length()
                && sha256Hex(a).equals(sha256Hex(b));
    }

    static String sha256Hex(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        InputStream in = new FileInputStream(f);
        try {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) {
                md.update(buf, 0, n);
                checkInterrupted();
            }
        } finally { in.close(); }
        StringBuilder hex = new StringBuilder();
        for (byte b : md.digest()) hex.append(String.format("%02x", b));
        return hex.toString();
    }

    /** 流式复制（不整份进内存），同目录临时文件+重命名，不留半截。 */
    private static void copyFile(File src, File dst) throws Exception {
        File parent = dst.getAbsoluteFile().getParentFile();
        if (parent != null && !parent.isDirectory()) parent.mkdirs();
        File tmp = new File(parent, dst.getName() + ".copy-tmp-"
                + System.nanoTime());
        try {
            InputStream in = new FileInputStream(src);
            try {
                FileOutputStream out = new FileOutputStream(tmp);
                try {
                    byte[] buf = new byte[65536];
                    int n;
                    long done = 0;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                        done += n;
                        if (done % (8L * 1024 * 1024) < 65536)
                            checkInterrupted();
                    }
                } finally { out.close(); }
            } finally { in.close(); }
            checkInterrupted();
            Packer.renameReplace(tmp, dst);
        } catch (Exception e) {
            tmp.delete();
            throw e;
        }
    }

    private static void checkInterrupted() throws InterruptedException {
        if (Thread.currentThread().isInterrupted())
            throw new InterruptedException("已取消（split 合并中断）");
    }

    private static boolean bytesContain(byte[] hay, byte[] needle) {
        if (needle.length == 0) return true;
        outer:
        for (int i = 0; i + needle.length <= hay.length; i++) {
            for (int j = 0; j < needle.length; j++)
                if (hay[i + j] != needle[j]) continue outer;
            return true;
        }
        return false;
    }
}

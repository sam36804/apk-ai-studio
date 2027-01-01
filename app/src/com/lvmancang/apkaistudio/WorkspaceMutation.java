package com.lvmancang.apkaistudio;

import java.io.File;
import java.io.FileInputStream;
import java.security.MessageDigest;

/** v9.0.12 统一事务保护纯逻辑：工作区归属判定、排除区、台账行、哈希。
 *  所有改变项目工作区内容的入口（Agent/MCP/手动）先经 MainActivity
 *  mutationGuard 用本类判定，再走 captureCheckedStrict 快照捕获，
 *  不在各工具里复制快照逻辑。纯 Java 可桌面单测。 */
public final class WorkspaceMutation {
    private WorkspaceMutation() {}

    /** path 在 projectsRoot/<pkg>/ 下时返回工作区根，否则 null。
     *  词法规范化判定（不跟随符号链接），写穿检查由调用方 canonical 复核。 */
    public static String workspaceOf(String projectsRoot, String path) {
        if (projectsRoot == null || path == null || path.isEmpty()) return null;
        try {
            String root = new File(projectsRoot).getAbsoluteFile()
                    .toPath().normalize().toString();
            String p = new File(path).getAbsoluteFile()
                    .toPath().normalize().toString();
            if (!p.startsWith(root + File.separator)) return null;
            String rest = p.substring(root.length() + 1);
            int slash = rest.indexOf(File.separator);
            String first = slash < 0 ? rest : rest.substring(0, slash);
            if (first.isEmpty() || first.startsWith(".tmp-") || first.startsWith(".trash-")
                    || first.contains(".tmp-open-")
                    || first.contains(".tmp-merge-")) return null;
            return root + File.separator + first;
        } catch (Exception e) { return null; }
    }

    public static String relOf(String ws, String path) {
        if (ws == null || path == null) return null;
        try {
            String w = new File(ws).getAbsoluteFile().toPath()
                    .normalize().toString();
            String p = new File(path).getAbsoluteFile().toPath()
                    .normalize().toString();
            if (p.equals(w)) return "";
            if (!p.startsWith(w + File.separator)) return null;
            return p.substring(w.length() + 1);
        } catch (Exception e) { return null; }
    }

    /** 排除区（out/.snapshots/.sandbox/_splits/.git 等）不进快照，
     *  写这些不要求事务，但调用方必须明示不可回滚。 */
    public static boolean isExcluded(String ws, String path) {
        String rel = relOf(ws, path);
        return rel != null && !rel.isEmpty() && Snapshot.isExcludedRel(rel);
    }

    public static String sha256File(File f) {
        if (f == null || !f.isFile()) return "";
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            FileInputStream in = new FileInputStream(f);
            try {
                byte[] buf = new byte[65536]; int n;
                while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
            } finally { in.close(); }
            StringBuilder sb = new StringBuilder();
            for (byte b : md.digest())
                sb.append(String.format("%02x", b & 0xff));
            return sb.toString();
        } catch (Exception e) { return ""; }
    }

    static String esc(String s) {
        return String.valueOf(s == null ? "" : s)
                .replace("\\", "\\\\").replace("\t", "\\t")
                .replace("\n", "\\n").replace("\r", "\\r");
    }

    /* 9.0.14 事务层状态（与 v9014 TransactionState 同表）：
     * PREPARED->COMMITTED/FAILED/ROLLED_BACK/NEEDS_RECOVERY；
     * COMMITTED->ROLLED_BACK/NEEDS_RECOVERY；NEEDS_RECOVERY->COMMITTED/FAILED/ROLLED_BACK。
     * 台账 TSV 列序/列数不变，旧台账（只有 PREPARED/COMMITTED）可读。 */
    public static final String[] TX_STATES = {"PREPARED", "COMMITTED", "FAILED",
            "ROLLED_BACK", "NEEDS_RECOVERY"};

    public static boolean isTxState(String s) {
        for (String x : TX_STATES) if (x.equals(s)) return true;
        return false;
    }

    public static boolean canTxMove(String from, String to) {
        if (!isTxState(from) || !isTxState(to)) return false;
        if ("PREPARED".equals(from)) return !"PREPARED".equals(to);
        if ("COMMITTED".equals(from))
            return "ROLLED_BACK".equals(to) || "NEEDS_RECOVERY".equals(to);
        if ("NEEDS_RECOVERY".equals(from))
            return "COMMITTED".equals(to) || "FAILED".equals(to)
                    || "ROLLED_BACK".equals(to);
        return false;
    }

    /** 解析台账找孤儿 PREPARED：同一 (txId,op,path) 最新状态仍 PREPARED
     * （进程被杀/写后登记失败）。截断尾行/列数不足容忍跳过，不误判。 */
    public static java.util.List<String[]> orphanPrepared(String ledgerText) {
        java.util.Map<String, String[]> latest =
                new java.util.LinkedHashMap<String, String[]>();
        if (ledgerText == null) return new java.util.ArrayList<String[]>();
        for (String line : ledgerText.split("\n")) {
            if (line.isEmpty()) continue;
            String[] c = line.split("\t", -1);
            if (c.length < 10 || !isTxState(c[8])) continue;
            latest.put(c[0] + "\t" + c[3] + "\t" + c[4], c);
        }
        java.util.List<String[]> out = new java.util.ArrayList<String[]>();
        for (String[] c : latest.values())
            if ("PREPARED".equals(c[8])) out.add(c);
        return out;
    }

    /** 事务台账行：txId/taskId/workspaceId/op/path/before/after/time/state/error */
    public static String ledgerLine(String txId, String taskId, String ws,
            String op, String path, String beforeHash, String afterHash,
            long time, String state, String error) {
        if (!isTxState(state)) state = "NEEDS_RECOVERY";
        return esc(txId) + "\t" + esc(taskId) + "\t" + esc(ws) + "\t"
                + esc(op) + "\t" + esc(path) + "\t" + esc(beforeHash)
                + "\t" + esc(afterHash) + "\t" + time + "\t" + esc(state)
                + "\t" + esc(error) + "\n";
    }
}

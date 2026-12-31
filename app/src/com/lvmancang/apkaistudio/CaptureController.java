package com.lvmancang.apkaistudio;

import java.io.File;

/** 抓包参数/记录纯逻辑（当前引用解析、证据匹配、服务器设置文案、
 * libapp 探测）。自 MainActivity.Bridge 逐字抽出，行为不变；保留同名委托。 */
final class CaptureController {
    private CaptureController() {}

    static String captureReadText(File f) {
        try {
            if (!f.isFile()) return null;
            byte[] b = java.nio.file.Files.readAllBytes(f.toPath());
            return new String(b, "UTF-8");
        } catch (Exception e) { return null; }
    }

    static boolean captureHasLibApp(String ws) {
        try {
            File root = new File(ws == null ? "" : ws);
            if (!root.isDirectory()) return false;
            java.util.ArrayDeque<File> q =
                    new java.util.ArrayDeque<File>();
            q.add(root);
            int seen = 0;
            while (!q.isEmpty() && seen < 3000) {
                File f = q.poll(); seen++;
                File[] kids = f.listFiles();
                if (kids == null) continue;
                for (File k : kids) {
                    if (k.isFile() && "libapp.so".equals(k.getName()))
                        return true;
                    if (k.isDirectory()) q.add(k);
                }
            }
        } catch (Exception ignored) {}
        return false;
    }

    static CaptureBlock.Evidence captureFindEvidence(
            CaptureBlock.LocateResult captureLastLocate,
            String cls, String method, String signature) {
        if (captureLastLocate == null) return null;
        for (CaptureBlock.Evidence e : captureLastLocate.evidence) {
            if (!"exact-host".equals(e.type)
                    && !"url-contains-host".equals(e.type)) continue;
            if (e.cls.equals(cls) && e.method.equals(method)
                    && (signature == null || signature.isEmpty()
                        || e.signature.equals(signature)))
                return e;
        }
        return null;
    }
    /** 当前抓包引用解析（原 captureLoadCurrentRef 的解析段，读文件留 Bridge）。 */
    static CaptureBlock.CaptureFileRef parseCurrentRef(String t) {
        if (t == null || t.trim().isEmpty()) return null;
        Object o = CaptureBlock.Json.parse(t);
        if (!(o instanceof java.util.Map)) return null;
        @SuppressWarnings("unchecked")
        java.util.Map<String, Object> m =
                (java.util.Map<String, Object>) o;
        CaptureBlock.CaptureFileRef f =
                new CaptureBlock.CaptureFileRef();
        f.name = CaptureBlock.str(m.get("name"));
        f.relPath = CaptureBlock.str(m.get("path"));
        f.sha256 = CaptureBlock.str(m.get("sha256"));
        f.importedAt = CaptureBlock.str(m.get("importedAt"));
        f.source = CaptureBlock.str(m.get("source"));
        f.entryCount = CaptureBlock.intOf(m.get("entryCount"), 0);
        f.targetPackage = CaptureBlock.str(m.get("targetPackage"));
        f.mode = CaptureBlock.str(m.get("mode"));
        return f.name.isEmpty() ? null : f;
    }

    /** 服务器令牌是否已设置（只判有无，不回显令牌值）。 */
    static boolean hasToken(String token) {
        return token != null && !token.trim().isEmpty();
    }

    /** captureServerSave 保存确认文案（地址/令牌有无，不含令牌值）。 */
    static String serverSaveNote(String backBase, boolean hasToken) {
        return "已保存到本机（地址 "
                + (backBase.isEmpty() ? "未设置（拉取前必填）" : backBase)
                + "，令牌"
                + (hasToken ? "已保存（拉取带 X-Capture-Token）"
                        : "未设置（可选，空令牌直接拉取）")
                + "）";
    }
}

package com.lvmancang.apkaistudio;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.Enumeration;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** v9.0.13 补齐：证据独立复核的 Java 指纹桥（只读，不改被验证文件）。
 *  对实际文件字节流式算 SHA-256；APK 真开 ZipFile 解析条目
 *  （AndroidManifest.xml/classes*.dex），签名走 Verify.signatureProblems
 *  （ApkVerifier 真校验）。返回结构化 JSON，字段全为实测值：
 *  exists/size/sha256/zipParseable/signatureParseable/entries/
 *  hasManifest/hasDex/signatureProblems。文件不存在 exists=false；
 *  非 ZIP zipParseable=false、signatureParseable=false，不合成。 */
public final class EvidenceFingerprint {
    private EvidenceFingerprint() {}

    public static String fingerprint(String path) {
        String p = path == null ? "" : path.trim();
        if (p.isEmpty()) return "ERROR: 路径为空";
        File f = new File(p);
        if (!f.isFile())
            return "{\"exists\":false,\"path\":" + Verify.quote(f.getAbsolutePath())
                    + ",\"size\":0,\"sha256\":\"\",\"zipParseable\":false,"
                    + "\"signatureParseable\":false,\"entries\":0,"
                    + "\"hasManifest\":false,\"hasDex\":false,"
                    + "\"signatureProblems\":[\"FILE_NOT_FOUND\"]}";
        String sha;
        try {
            sha = sha256Hex(f);
        } catch (Exception e) {
            return "ERROR: 指纹计算失败: " + e.getMessage();
        }
        boolean zipOk = false, hasManifest = false, hasDex = false;
        int entries = 0;
        ZipFile zf = null;
        try {
            zf = new ZipFile(f);
            Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                entries++;
                String n = e.getName();
                if ("AndroidManifest.xml".equals(n)) hasManifest = true;
                if (n.matches("classes\\d*\\.dex")) hasDex = true;
            }
            zipOk = entries > 0;
        } catch (Exception e) {
            zipOk = false;
        } finally {
            if (zf != null) try { zf.close(); } catch (Exception ignored) {}
        }
        boolean sigOk = false;
        String sigProblems = "[]";
        if (zipOk && hasManifest) {
            List<String> probs = Verify.signatureProblems(f, null);
            sigOk = probs.isEmpty();
            sigProblems = Verify.quoteArray(probs);
        } else {
            sigProblems = "[\"NOT_APK_STRUCTURE\"]";
        }
        return "{\"exists\":true,\"path\":" + Verify.quote(f.getAbsolutePath())
                + ",\"size\":" + f.length()
                + ",\"sha256\":" + Verify.quote(sha)
                + ",\"zipParseable\":" + zipOk
                + ",\"signatureParseable\":" + sigOk
                + ",\"entries\":" + entries
                + ",\"hasManifest\":" + hasManifest
                + ",\"hasDex\":" + hasDex
                + ",\"signatureProblems\":" + sigProblems + "}";
    }

    static String sha256Hex(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        InputStream in = new FileInputStream(f);
        try {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        } finally {
            in.close();
        }
        StringBuilder sb = new StringBuilder();
        for (byte b : md.digest())
            sb.append(String.format("%02x", b & 0xff));
        return sb.toString();
    }
}

package com.lvmancang.apkaistudio;

import android.content.Context;

import com.android.apksig.ApkSigner;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FilterOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.zip.Adler32;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public class Packer {

    /**
     * 修改二进制 AndroidManifest 的 versionName（任意长度）与 versionCode，
     * 走 Axml.edit 重写。找不到 versionName 时 Axml 抛异常，这里转 ERROR
     * 且不写回原文件（先拿到编辑结果才落盘）。
     * oldName 仅为兼容旧调用保留，不再参与校验。
     * newCode<=0 表示不改 versionCode。返回 "OK" 或 "ERROR: ..."。
     */
    public static String patchVersion(File manifest, String oldName,
                                      String newName, int newCode) throws Exception {
        if (manifest == null || !manifest.isFile())
            return "ERROR: AndroidManifest.xml 不存在，未做任何修改";
        if (newName == null || newName.trim().isEmpty())
            return "ERROR: 新版本号为空，未做任何修改";
        byte[] data = readAll(manifest);
        Axml.Edit edit = new Axml.Edit();
        edit.versionName = newName;
        if (newCode > 0) edit.versionCode = Integer.valueOf(newCode);
        byte[] out;
        try {
            out = Axml.edit(data, edit);
        } catch (Exception e) {
            return "ERROR: 修改版本号失败（" + e.getMessage()
                    + "），未做任何修改";
        }
        if (out == null || out.length == 0)
            return "ERROR: 修改版本号失败（Axml 返回空），未做任何修改";
        writeBack(manifest, out);
        return "OK";
    }

    /** 同目录临时文件+重命名写回，失败不留半截文件。 */
    private static void writeBack(File target, byte[] data) throws Exception {
        File parent = target.getAbsoluteFile().getParentFile();
        File tmp = new File(parent, target.getName() + ".tmp-"
                + System.nanoTime());
        FileOutputStream fos = new FileOutputStream(tmp);
        try {
            fos.write(data);
        } finally {
            fos.close();
        }
        if (!tmp.renameTo(target)) {
            // 个别文件系统不允许覆盖重命名：退回直接写
            FileOutputStream direct = new FileOutputStream(target);
            try {
                direct.write(data);
            } finally {
                direct.close();
            }
            tmp.delete();
        }
    }

    /**
     * 打包前校验：Manifest 存在且 Axml.parse 可解析；顶层至少一个 dex
     * 且每个 dex 头校验通过（magic/file_size/header_size/endian/Adler32/
     * SHA-1，自校验不依赖 DexTools）。返回 "OK" 或 "ERROR: 阶段=... 原因"。
     */
    public static String precheck(File ws) {
        if (ws == null || !ws.isDirectory())
            return "ERROR: 阶段=工作区 工作区不存在: " + ws;
        File manifest = new File(ws, "AndroidManifest.xml");
        if (!manifest.isFile())
            return "ERROR: 阶段=Manifest 缺 AndroidManifest.xml";
        try {
            Axml.parse(readAll(manifest));
        } catch (Exception e) {
            return "ERROR: 阶段=Manifest AndroidManifest.xml 解析失败: "
                    + e.getMessage();
        }
        File[] top = ws.listFiles();
        List<File> dexes = new ArrayList<File>();
        if (top != null) {
            for (File f : top) {
                if (f.isFile() && f.getName().toLowerCase(Locale.US)
                        .endsWith(".dex")) dexes.add(f);
            }
        }
        if (dexes.isEmpty())
            return "ERROR: 阶段=dex 工作区没有 dex 文件";
        Collections.sort(dexes);
        for (File dex : dexes) {
            String err = validateDex(dex);
            if (err != null)
                return "ERROR: 阶段=dex " + dex.getName() + " " + err;
        }
        return "OK";
    }

    /** dex 头校验，通过返回 null，否则返回原因。流式算 Adler32+SHA-1，不整份读入。 */
    private static String validateDex(File dex) {
        try {
            long len = dex.length();
            if (len < 112) return "文件太小（" + len + " 字节），不是完整 dex";
            Adler32 adler = new Adler32();
            MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
            byte[] header = new byte[112];
            FileInputStream in = new FileInputStream(dex);
            try {
                byte[] buf = new byte[65536];
                long pos = 0;
                int n;
                while ((n = in.read(buf)) > 0) {
                    if (pos < 112) {
                        int copy = (int) Math.min(n, 112 - pos);
                        System.arraycopy(buf, 0, header, (int) pos, copy);
                    }
                    // checksum 覆盖 [12, end)，signature 覆盖 [32, end)
                    if (pos + n > 12) {
                        int from = (int) Math.max(0, 12 - pos);
                        adler.update(buf, from, n - from);
                    }
                    if (pos + n > 32) {
                        int from = (int) Math.max(0, 32 - pos);
                        sha1.update(buf, from, n - from);
                    }
                    pos += n;
                }
            } finally {
                in.close();
            }
            // magic: "dex\n" + 三位版本数字 + \0
            if (header[0] != 'd' || header[1] != 'e' || header[2] != 'x'
                    || header[3] != '\n' || header[7] != 0
                    || !isDigit(header[4]) || !isDigit(header[5])
                    || !isDigit(header[6])) {
                return "magic 不对，不是 dex 文件";
            }
            long storedChecksum = u32le(header, 8);
            if (storedChecksum != adler.getValue())
                return "checksum（Adler32）不匹配，dex 可能已损坏或被改坏";
            byte[] digest = sha1.digest();
            for (int i = 0; i < 20; i++) {
                if (header[12 + i] != digest[i])
                    return "signature（SHA-1）不匹配，dex 可能已损坏或被改坏";
            }
            if (u32le(header, 32) != len)
                return "header file_size 与实际大小不一致";
            if (u32le(header, 36) != 112)
                return "header_size 不是 112";
            if (u32le(header, 40) != 0x12345678L)
                return "endian_tag 不对";
            return null;
        } catch (Exception e) {
            return "读取/校验失败: " + e.getMessage();
        }
    }

    private static boolean isDigit(byte b) {
        return b >= '0' && b <= '9';
    }

    private static long u32le(byte[] d, int off) {
        return (d[off] & 0xffL) | ((d[off + 1] & 0xffL) << 8)
                | ((d[off + 2] & 0xffL) << 16) | ((d[off + 3] & 0xffL) << 24);
    }

    /**
     * 在 dir 下取一个不覆盖已有文件的唯一文件：name 不存在直接用；
     * 已存在则在扩展名前加时间戳后缀，仍冲突再加 -1/-2...。
     * name 只取文件名部分（防路径穿越）。dir 不存在会自动建。
     */
    public static File uniqueFile(File dir, String name) {
        if (dir == null) throw new IllegalArgumentException("dir 为空");
        if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory())
            throw new IllegalArgumentException("建目录失败: " + dir);
        String base = name == null ? "" : name.trim();
        int slash = Math.max(base.lastIndexOf('/'), base.lastIndexOf('\\'));
        if (slash >= 0) base = base.substring(slash + 1);
        if (base.isEmpty() || ".".equals(base) || "..".equals(base))
            base = "output";
        File f = new File(dir, base);
        if (!f.exists()) return f;
        String stem = base, ext = "";
        int dot = base.lastIndexOf('.');
        if (dot > 0) {
            stem = base.substring(0, dot);
            ext = base.substring(dot);
        }
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US)
                .format(new Date());
        f = new File(dir, stem + "_" + stamp + ext);
        int i = 1;
        while (f.exists()) {
            f = new File(dir, stem + "_" + stamp + "-" + (i++) + ext);
        }
        return f;
    }

    private static class CountingOutputStream extends FilterOutputStream {
        long count = 0;
        CountingOutputStream(OutputStream out) { super(out); }
        public void write(int b) throws java.io.IOException {
            out.write(b); count++;
        }
        public void write(byte[] b, int off, int len) throws java.io.IOException {
            out.write(b, off, len); count += len;
        }
    }

    public static File zipWorkspace(File ws, File out) throws Exception {
        File outParent = out.getAbsoluteFile().getParentFile();
        if (outParent != null && !outParent.isDirectory()) outParent.mkdirs();
        CountingOutputStream cos = new CountingOutputStream(
                new FileOutputStream(out));
        ZipOutputStream zos = new ZipOutputStream(cos);
        try {
            zipDir(ws, ws, zos, cos, out.getCanonicalFile());
        } finally {
            zos.close();
        }
        return out;
    }

    // STORED 条目数据对齐：用 extra 填充使数据起始偏移对齐
    // .so 对齐 4096（页对齐可直接 mmap），resources.arsc 对齐 4
    private static void setAlignmentExtra(ZipEntry e, String rel,
                                          CountingOutputStream cos)
            throws Exception {
        int align = rel.endsWith(".so") ? 4096 : 4;
        int nameLen = rel.getBytes("UTF-8").length;
        long headerStart = cos.count;
        // 本地头 30 字节 + 文件名 + extra；extra 至少 4 字节头
        long dataStartNoExtra = headerStart + 30 + nameLen;
        int pad = (int) ((align - (dataStartNoExtra + 4) % align) % align);
        byte[] extra = new byte[4 + pad];
        extra[0] = 0x35; extra[1] = (byte) 0xd9; // zipalign 对齐标记 0xd935
        extra[2] = (byte) (pad & 0xff);
        extra[3] = (byte) ((pad >> 8) & 0xff);
        e.setExtra(extra);
    }

    /** 顶层不打进 base 包的目录/文件（快照、split 分目录、原始哈希、产物等）。 */
    private static boolean isExcludedFromZip(String rel) {
        return rel.equals(".opened")
                || rel.equals(".orig_hashes")
                || rel.equals("out") || rel.startsWith("out/")
                || rel.equals(".snapshots") || rel.startsWith(".snapshots/")
                || rel.equals("_splits") || rel.startsWith("_splits/");
    }

    private static void zipDir(File root, File dir, ZipOutputStream zos,
                               CountingOutputStream cos, File outFile)
            throws Exception {
        File[] files = dir.listFiles();
        if (files == null) return;
        java.util.Arrays.sort(files);
        for (File f : files) {
            String rel = root.toURI().relativize(f.toURI()).getPath();
            if (rel.endsWith("/")) rel = rel.substring(0, rel.length() - 1);
            if (isExcludedFromZip(rel)) continue;
            if (f.isDirectory()) { zipDir(root, f, zos, cos, outFile); continue; }
            if (f.getCanonicalFile().equals(outFile)) continue; // 产物自身不打进包
            String up = rel.toUpperCase(Locale.US);
            if (up.startsWith("META-INF/") && (up.endsWith(".SF")
                    || up.endsWith(".RSA") || up.endsWith(".DSA")
                    || up.endsWith(".EC") || up.endsWith("MANIFEST.MF"))) continue;
            boolean stored = rel.endsWith(".so")
                    || rel.equals("resources.arsc");
            ZipEntry e = new ZipEntry(rel);
            e.setTime(f.lastModified());
            byte[] buf = new byte[65536];
            if (stored) {
                // 流式算 CRC 与大小，不整份读入内存
                CRC32 crc = new CRC32();
                long size = 0;
                FileInputStream in = new FileInputStream(f);
                int n;
                while ((n = in.read(buf)) > 0) { crc.update(buf, 0, n); size += n; }
                in.close();
                e.setMethod(ZipEntry.STORED);
                e.setSize(size);
                e.setCompressedSize(size);
                e.setCrc(crc.getValue());
                setAlignmentExtra(e, rel, cos);
            } else {
                e.setMethod(ZipEntry.DEFLATED);
            }
            zos.putNextEntry(e);
            FileInputStream in = new FileInputStream(f);
            int n;
            while ((n = in.read(buf)) > 0) zos.write(buf, 0, n);
            in.close();
            zos.closeEntry();
        }
    }

    /** 内置 debug 签名（行为与旧版一致）。 */
    public static void sign(Context ctx, File unsigned, File signed)
            throws Exception {
        KeyStore ks = KeyStore.getInstance("PKCS12");
        InputStream in = ctx.getAssets().open("debug.p12");
        ks.load(in, "android".toCharArray());
        in.close();
        PrivateKey key = (PrivateKey) ks.getKey("debug", "android".toCharArray());
        X509Certificate cert = (X509Certificate) ks.getCertificate("debug");
        doSign(unsigned, signed, "debug", key,
                Collections.singletonList(cert));
    }

    /**
     * 自定义 keystore 签名。支持 JKS / PKCS12：按扩展名优先
     * （.jks->JKS，.p12/.pfx/.pkcs12->PKCS12），失败再试另一种；
     * 无扩展名先试 PKCS12 再 JKS。alias 为空取第一个 key entry；
     * keyPass 为空用 ksPass。
     * 注意：部分 Android 系统 KeyStore 不提供 JKS 实现，此时会抛
     * 明确异常（真机未验证，见交付说明）。
     */
    public static void signCustom(File unsigned, File signed, String ksPath,
                                  String ksPass, String alias, String keyPass)
            throws Exception {
        if (ksPath == null || ksPath.trim().isEmpty())
            throw new IllegalArgumentException("keystore 路径为空");
        File ksFile = new File(ksPath.trim());
        if (!ksFile.isFile())
            throw new IllegalArgumentException("keystore 不存在: " + ksPath);
        char[] storePass = (ksPass == null ? "" : ksPass).toCharArray();
        char[] keyPassword = (keyPass == null || keyPass.isEmpty()
                ? (ksPass == null ? "" : ksPass) : keyPass).toCharArray();

        String lower = ksFile.getName().toLowerCase(Locale.US);
        List<String> types = new ArrayList<String>();
        if (lower.endsWith(".jks")) {
            types.add("JKS"); types.add("PKCS12");
        } else {
            // .p12/.pfx/.pkcs12 及其它：先 PKCS12 再 JKS
            types.add("PKCS12"); types.add("JKS");
        }
        KeyStore ks = null;
        Exception lastErr = null;
        for (String type : types) {
            try {
                KeyStore candidate = KeyStore.getInstance(type);
                FileInputStream in = new FileInputStream(ksFile);
                try {
                    candidate.load(in, storePass);
                } finally {
                    in.close();
                }
                ks = candidate;
                break;
            } catch (Exception e) {
                lastErr = e;
            }
        }
        if (ks == null) {
            throw new Exception("keystore 打开失败（密码错误或格式不支持）: "
                    + (lastErr == null ? "" : lastErr.getMessage()), lastErr);
        }

        String useAlias = alias == null ? "" : alias.trim();
        if (useAlias.isEmpty()) {
            Enumeration<String> aliases = ks.aliases();
            while (aliases.hasMoreElements()) {
                String a = aliases.nextElement();
                if (ks.isKeyEntry(a)) { useAlias = a; break; }
            }
            if (useAlias.isEmpty())
                throw new Exception("keystore 里没有可用的 key entry");
        } else if (!ks.isKeyEntry(useAlias)) {
            throw new Exception("keystore 里找不到别名（或不是 key entry）: "
                    + useAlias);
        }
        PrivateKey key = (PrivateKey) ks.getKey(useAlias, keyPassword);
        if (key == null)
            throw new Exception("取私钥失败（key 密码错误？）别名: " + useAlias);
        List<X509Certificate> certs = new ArrayList<X509Certificate>();
        Certificate[] chain = ks.getCertificateChain(useAlias);
        if (chain != null) {
            for (Certificate c : chain) {
                if (c instanceof X509Certificate) certs.add((X509Certificate) c);
            }
        }
        if (certs.isEmpty()) {
            Certificate c = ks.getCertificate(useAlias);
            if (c instanceof X509Certificate) certs.add((X509Certificate) c);
        }
        if (certs.isEmpty())
            throw new Exception("keystore 里别名没有证书: " + useAlias);
        doSign(unsigned, signed, useAlias, key, certs);
    }

    private static void doSign(File unsigned, File signed, String signerName,
                               PrivateKey key, List<X509Certificate> certs)
            throws Exception {
        File parent = signed.getAbsoluteFile().getParentFile();
        if (parent != null && !parent.isDirectory()) parent.mkdirs();
        ApkSigner.SignerConfig config = new ApkSigner.SignerConfig.Builder(
                signerName, key, certs).build();
        new ApkSigner.Builder(Collections.singletonList(config))
                .setInputApk(unsigned)
                .setOutputApk(signed)
                .setMinSdkVersion(26)
                .setV1SigningEnabled(true)
                .setV2SigningEnabled(true)
                .setV3SigningEnabled(true)
                .build()
                .sign();
    }

    private static byte[] readAll(File f) throws Exception {
        FileInputStream in = new FileInputStream(f);
        try {
            byte[] data = new byte[(int) f.length()];
            int off = 0, n;
            while ((n = in.read(data, off, data.length - off)) > 0) off += n;
            return data;
        } finally {
            in.close();
        }
    }
}

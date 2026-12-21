package com.lvmancang.apkaistudio;

import android.content.Context;

import com.android.apksig.ApkSigner;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FilterOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.IOException;
import java.security.KeyStore;
import java.security.KeyStoreException;
import java.security.UnrecoverableKeyException;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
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
        for (int i = 0; i < newName.length(); i++) {
            char c = newName.charAt(i);
            if (c < 0x20 || c == 0x7f)
                return "ERROR: 新版本号含控制字符，未做任何修改";
        }
        if (newCode < 0)
            return "ERROR: versionCode 不能为负（" + newCode + "），未做任何修改";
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
        // 写回前复核编辑结果真的生效，不报假成功
        try {
            Axml.Info after = Axml.parse(out);
            if (!newName.equals(after.versionName))
                return "ERROR: 修改版本号后复核不符（versionName="
                        + after.versionName + "），未做任何修改";
            if (newCode > 0 && after.versionCode != newCode)
                return "ERROR: 修改版本号后复核不符（versionCode="
                        + after.versionCode + "），未做任何修改";
        } catch (Exception e) {
            return "ERROR: 修改版本号后复核解析失败（" + e.getMessage()
                    + "），未做任何修改";
        }
        writeBack(manifest, out);
        return "OK";
    }

    /**
     * 同目录临时文件+重命名写回。rename 失败绝不退回直接写目标（那会截断原文件、
     * 失败留半截）；覆盖重命名不被支持时原文件先改名备份、换入失败恢复备份。
     */
    private static void writeBack(File target, byte[] data) throws Exception {
        File parent = target.getAbsoluteFile().getParentFile();
        File tmp = new File(parent, target.getName() + ".tmp-"
                + System.nanoTime());
        try {
            FileOutputStream fos = new FileOutputStream(tmp);
            try {
                fos.write(data);
                fos.getFD().sync();
            } finally {
                fos.close();
            }
            renameReplace(tmp, target);
        } catch (Exception e) {
            tmp.delete();
            throw e;
        }
    }

    /** tmp 改名覆盖 target；失败抛异常且 target 原内容保持（备份恢复），不半截。 */
    static void renameReplace(File tmp, File target) throws Exception {
        if (tmp.renameTo(target)) return;
        File parent = target.getAbsoluteFile().getParentFile();
        File bak = new File(parent, target.getName() + ".bak-"
                + System.nanoTime());
        boolean backedUp = (target.exists()
                || java.nio.file.Files.isSymbolicLink(target.toPath()))
                && target.renameTo(bak);
        if ((target.exists()
                || java.nio.file.Files.isSymbolicLink(target.toPath()))
                && !backedUp) {
            throw new IOException("重命名替换失败（原文件未动）: " + target);
        }
        if (!tmp.renameTo(target)) {
            if (backedUp && !bak.renameTo(target)) {
                throw new IOException("重命名替换失败且原文件恢复失败，备份在: " + bak);
            }
            throw new IOException("重命名替换失败（原文件已恢复）: " + target);
        }
        if (backedUp) bak.delete();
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
        if (top == null)
            return "ERROR: 阶段=工作区 无法列出工作区文件（权限或 IO 错误）: " + ws;
        List<File> dexes = new ArrayList<File>();
        for (File f : top) {
            if (!f.isFile()) continue;
            String badDex = badDexName(f.getName());
            if (badDex != null) return "ERROR: 阶段=dex " + badDex;
            if (f.getName().toLowerCase(Locale.US).endsWith(".dex")) dexes.add(f);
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
            String ver = new String(new byte[]{header[4], header[5], header[6]},
                    "US-ASCII");
            if (!("035".equals(ver) || "037".equals(ver) || "038".equals(ver)
                    || "039".equals(ver) || "040".equals(ver) || "041".equals(ver))) {
                return "未知 dex 版本 " + ver + "，拒绝打包（避免按旧格式误处理）";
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

    /**
     * 顶层 dex 文件名大小写校验：Android 只认小写 classes.dex / classes2.dex…，
     * classes.DEX 这类打进包也不会被加载。命中返回错误说明（含改名建议），否则 null。
     */
    static String badDexName(String name) {
        String lower = name.toLowerCase(Locale.US);
        if (lower.matches("classes[0-9]*\\.dex") && !lower.equals(name)) {
            return "dex 文件名大小写不对: " + name + "，请改名为 " + lower
                    + "（Android 只加载小写 classes*.dex）";
        }
        return null;
    }

    private static long u32le(byte[] d, int off) {
        return (d[off] & 0xffL) | ((d[off + 1] & 0xffL) << 8)
                | ((d[off + 2] & 0xffL) << 16) | ((d[off + 3] & 0xffL) << 24);
    }

    /**
     * 在 dir 下取一个不覆盖已有文件的唯一文件，并<b>立即以空文件占位</b>
     * （createNewFile 原子创建），并发调用不会拿到同一个名字。
     * 调用方随后写入/签名覆盖这个空占位即可（sign 会先删空占位再输出）。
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
        String stem = base, ext = "";
        int dot = base.lastIndexOf('.');
        if (dot > 0) {
            stem = base.substring(0, dot);
            ext = base.substring(dot);
        }
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US)
                .format(new Date());
        for (int i = 0; ; i++) {
            String candidate;
            if (i == 0) candidate = base;
            else if (i == 1) candidate = stem + "_" + stamp + ext;
            else candidate = stem + "_" + stamp + "-" + (i - 1) + "-"
                    + (System.nanoTime() & 0xffff) + ext;
            File f = new File(dir, candidate);
            try {
                if (f.createNewFile()) return f; // 原子占位
            } catch (IOException e) {
                throw new IllegalArgumentException("创建输出文件失败: " + f
                        + " " + e.getMessage());
            }
            if (i > 1000) throw new IllegalArgumentException("无法生成唯一文件名: " + base);
        }
    }

    /**
     * 唯一临时文件（已占位），如未签名包 .unsigned-xxxx.apk，避免并发打包互相覆盖。
     * prefix/suffix 只取安全字符，suffix 如 ".apk"。
     */
    public static File uniqueTempFile(File dir, String prefix, String suffix) {
        String p = prefix == null ? "tmp" : prefix.replaceAll("[^0-9A-Za-z._-]", "_");
        String suf = suffix == null ? "" : suffix.replaceAll("[^0-9A-Za-z._-]", "_");
        if (p.isEmpty()) p = "tmp";
        return uniqueFile(dir, p + "-" + System.currentTimeMillis() + "-"
                + (System.nanoTime() & 0xffffff) + suf);
    }

    /** 未签名包唯一路径（.unsigned-*.apk，已占位）。 */
    public static File uniqueUnsignedFile(File dir) {
        return uniqueTempFile(dir, ".unsigned", ".apk");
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

    /** zipWorkspaceReport 结果：产物 + 条目数 + 被跳过的符号链接清单。 */
    public static class ZipResult {
        public File file;
        public int entries;
        /** 未打入包的符号链接（相对路径），不跟随以免成环/指到工作区外。 */
        public List<String> skippedSymlinks = new ArrayList<String>();
    }

    /**
     * 把工作区打成未签名 APK（zip）。遇到符号链接直接抛 IOException 说明路径
     * （不跟随、不静默丢文件）；能接受跳过链接时用 zipWorkspaceReport 看清单。
     */
    public static File zipWorkspace(File ws, File out) throws Exception {
        return zipWorkspaceInternal(ws, out, true).file;
    }

    /** 同 zipWorkspace，但符号链接跳过并在结果中列出，不抛异常。 */
    public static ZipResult zipWorkspaceReport(File ws, File out) throws Exception {
        return zipWorkspaceInternal(ws, out, false);
    }

    private static ZipResult zipWorkspaceInternal(File ws, File out,
                                                  boolean failOnSymlink) throws Exception {
        if (ws == null || !ws.isDirectory())
            throw new IOException("工作区不存在: " + ws);
        if (out == null) throw new IOException("输出路径为空");
        File outParent = out.getAbsoluteFile().getParentFile();
        if (outParent != null && !outParent.isDirectory()) outParent.mkdirs();
        ZipResult result = new ZipResult();
        result.file = out;
        CountingOutputStream cos = new CountingOutputStream(
                new FileOutputStream(out));
        ZipOutputStream zos = new ZipOutputStream(cos);
        try {
            zipDir(ws, ws, "", zos, cos, out.getCanonicalFile(),
                    failOnSymlink, result, new HashSet<String>());
        } finally {
            zos.close();
        }
        return result;
    }

    // STORED 条目数据对齐：用 extra 填充使数据起始偏移对齐
    // .so/.SO 对齐 4096（页对齐可直接 mmap），resources.arsc 对齐 4
    private static void setAlignmentExtra(ZipEntry e, String rel,
                                          CountingOutputStream cos)
            throws Exception {
        int align = rel.toLowerCase(Locale.US).endsWith(".so") ? 4096 : 4;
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

    /**
     * 不打进 base 包的路径：
     * 顶层：.opened、.orig_hashes、out/、.snapshots/、_splits/、.git/、report.md、
     * terminal-output.txt、chat-export.md（工坊导出的终端/聊天记录，不进包）；
     * 任意层级：.git 目录、*.tmp / *.tmp-* 临时文件、.DS_Store。
     * （assets/report.md、assets/*.tmp 之外的正常资源不受影响——*.tmp 在 assets 里
     * 也排除，临时文件不该进包。）
     */
    private static boolean isExcludedFromZip(String rel) {
        int slash = rel.indexOf('/');
        String top = slash < 0 ? rel : rel.substring(0, slash);
        if (top.equals(".opened") || top.equals(".orig_hashes")
                || top.equals("out") || top.equals(".snapshots")
                || top.equals("_splits") || top.equals(".git")) return true;
        if (rel.equals("report.md") || rel.equals("terminal-output.txt")
                || rel.equals("chat-export.md")) return true;
        String name = slash < 0 ? rel : rel.substring(rel.lastIndexOf('/') + 1);
        if (name.equals(".git") || name.equals(".DS_Store")) return true;
        String lower = name.toLowerCase(Locale.US);
        if (lower.endsWith(".tmp") || lower.contains(".tmp-")) return true;
        return false;
    }

    /** META-INF 顶层签名文件（重签名时必须去掉）；services/ 等合法文件保留。 */
    private static boolean isSignatureFile(String rel) {
        if (!rel.startsWith("META-INF/")) return false;
        String name = rel.substring("META-INF/".length());
        if (name.indexOf('/') >= 0) return false; // 子目录文件保留
        String up = name.toUpperCase(Locale.US);
        return up.equals("MANIFEST.MF") || up.endsWith(".SF")
                || up.endsWith(".RSA") || up.endsWith(".DSA")
                || up.endsWith(".EC") || up.startsWith("SIG-");
    }

    private static void zipDir(File root, File dir, String prefix,
                               ZipOutputStream zos, CountingOutputStream cos,
                               File outFile, boolean failOnSymlink,
                               ZipResult result, Set<String> seenEntries)
            throws Exception {
        File[] files = dir.listFiles();
        if (files == null) {
            throw new IOException("无法列出目录（权限或 IO 错误），打包中止: " + dir);
        }
        java.util.Arrays.sort(files);
        for (File f : files) {
            if (Thread.currentThread().isInterrupted())
                throw new IOException("已取消（压缩中断，产物不完整）");
            String rel = prefix.isEmpty() ? f.getName() : prefix + "/" + f.getName();
            if (isExcludedFromZip(rel)) continue;
            if (java.nio.file.Files.isSymbolicLink(f.toPath())) {
                if (failOnSymlink) {
                    throw new IOException("工作区含符号链接，未打包（不跟随以免成环"
                            + "/指到工作区外）: " + rel
                            + "；请换成真实文件或删除该链接");
                }
                result.skippedSymlinks.add(rel);
                continue;
            }
            if (f.isDirectory()) {
                zipDir(root, f, rel, zos, cos, outFile, failOnSymlink, result, seenEntries);
                continue;
            }
            if (!f.isFile()) continue;
            if (f.getCanonicalFile().equals(outFile)) continue; // 产物自身不打进包
            if (prefix.isEmpty()) {
                String badDex = badDexName(f.getName());
                if (badDex != null) throw new IOException(badDex);
            }
            if (isSignatureFile(rel)) continue;
            if (!seenEntries.add(rel)) {
                throw new IOException("zip 条目重名，打包中止: " + rel);
            }
            boolean stored = rel.toLowerCase(Locale.US).endsWith(".so")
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
            result.entries++;
        }
    }

    /** 签名结果：产物、实际使用的别名、签名证书 SHA-256 指纹与主题。 */
    public static class SignResult {
        public File output;
        public String alias;
        /** 冒号分隔大写十六进制，如 "AB:CD:..."。 */
        public String certSha256;
        public String certSubject;
    }

    /** 证书 SHA-256 指纹（冒号分隔大写十六进制）。 */
    public static String certFingerprint(X509Certificate cert) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] digest = md.digest(cert.getEncoded());
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < digest.length; i++) {
            if (i > 0) sb.append(':');
            sb.append(Character.toUpperCase(Character.forDigit((digest[i] >> 4) & 0xf, 16)));
            sb.append(Character.toUpperCase(Character.forDigit(digest[i] & 0xf, 16)));
        }
        return sb.toString();
    }

    /** 内置 debug 签名（行为与旧版一致）。 */
    public static void sign(Context ctx, File unsigned, File signed)
            throws Exception {
        signWithResult(ctx, unsigned, signed);
    }

    /** 内置 debug 签名，返回别名与证书指纹。 */
    public static SignResult signWithResult(Context ctx, File unsigned, File signed)
            throws Exception {
        KeyStore ks = KeyStore.getInstance("PKCS12");
        InputStream in = ctx.getAssets().open("debug.p12");
        ks.load(in, "android".toCharArray());
        in.close();
        PrivateKey key = (PrivateKey) ks.getKey("debug", "android".toCharArray());
        X509Certificate cert = (X509Certificate) ks.getCertificate("debug");
        doSign(unsigned, signed, "debug", key,
                Collections.singletonList(cert));
        SignResult r = new SignResult();
        r.output = signed;
        r.alias = "debug";
        r.certSha256 = certFingerprint(cert);
        r.certSubject = cert.getSubjectX500Principal().getName();
        return r;
    }

    /**
     * 自定义 keystore 签名。支持 JKS / PKCS12 / BKS（provider 可用时）：
     * 按扩展名优先（.jks->JKS，.bks->BKS，.p12/.pfx/.pkcs12->PKCS12），
     * 格式不符再试其它类型；密码错误与格式不支持分开报错。
     * alias 为空且 keystore 里只有一个 key entry 时自动用它；多个时抛异常
     * 列出别名要求明确选择，不擅自挑第一个。keyPass 为空用 ksPass，
     * key 密码错误单独报错。
     * 注意：部分 Android 系统 KeyStore 不提供 JKS/BKS 实现，此时会抛
     * 明确异常说明 provider 不可用（真机未验证，见交付说明）。
     */
    public static void signCustom(File unsigned, File signed, String ksPath,
                                  String ksPass, String alias, String keyPass)
            throws Exception {
        signCustomWithResult(unsigned, signed, ksPath, ksPass, alias, keyPass);
    }

    /** 同 signCustom，返回实际别名与证书指纹。 */
    public static SignResult signCustomWithResult(File unsigned, File signed,
                                                  String ksPath, String ksPass,
                                                  String alias, String keyPass)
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
            types.add("JKS"); types.add("PKCS12"); types.add("BKS");
        } else if (lower.endsWith(".bks")) {
            types.add("BKS"); types.add("PKCS12"); types.add("JKS");
        } else {
            // .p12/.pfx/.pkcs12 及其它：先 PKCS12 再 JKS/BKS
            types.add("PKCS12"); types.add("JKS"); types.add("BKS");
        }
        KeyStore ks = null;
        String usedType = null;
        List<String> failures = new ArrayList<String>();
        boolean passwordSuspect = false;
        for (String type : types) {
            KeyStore candidate;
            try {
                candidate = KeyStore.getInstance(type);
            } catch (KeyStoreException e) {
                failures.add(type + " provider 不可用");
                continue;
            }
            try {
                FileInputStream in = new FileInputStream(ksFile);
                try {
                    candidate.load(in, storePass);
                } finally {
                    in.close();
                }
                ks = candidate;
                usedType = type;
                break;
            } catch (Exception e) {
                String msg = String.valueOf(e.getMessage());
                failures.add(type + ": " + msg);
                String ml = msg.toLowerCase(Locale.US);
                if (ml.contains("password") || ml.contains("tampered")
                        || ml.contains("integrity")) {
                    passwordSuspect = true;
                }
            }
        }
        if (ks == null) {
            if (passwordSuspect) {
                throw new Exception("keystore 打开失败：密码错误（或文件已损坏）。"
                        + "已试 " + joinComma(failures));
            }
            throw new Exception("keystore 打开失败：格式不支持或 provider 不可用。"
                    + "已试 " + joinComma(failures));
        }

        List<String> keyAliases = new ArrayList<String>();
        Enumeration<String> aliases = ks.aliases();
        while (aliases.hasMoreElements()) {
            String a = aliases.nextElement();
            if (ks.isKeyEntry(a)) keyAliases.add(a);
        }
        String useAlias = alias == null ? "" : alias.trim();
        if (useAlias.isEmpty()) {
            if (keyAliases.isEmpty())
                throw new Exception("keystore 里没有可用的 key entry（" + usedType + "）");
            if (keyAliases.size() > 1)
                throw new Exception("keystore 里有多个 key 别名，请明确选择其一: "
                        + joinComma(keyAliases));
            useAlias = keyAliases.get(0);
        } else if (!ks.containsAlias(useAlias)) {
            throw new Exception("keystore 里找不到别名: " + useAlias
                    + "（现有 key 别名: " + joinComma(keyAliases) + "）");
        } else if (!ks.isKeyEntry(useAlias)) {
            throw new Exception("别名 " + useAlias
                    + " 不是 key entry（可能是受信任证书），不能签名");
        }
        PrivateKey key;
        try {
            key = (PrivateKey) ks.getKey(useAlias, keyPassword);
        } catch (UnrecoverableKeyException e) {
            throw new Exception("取私钥失败：key 密码错误（别名 " + useAlias + "）", e);
        }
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
        SignResult r = new SignResult();
        r.output = signed;
        r.alias = useAlias;
        r.certSha256 = certFingerprint(certs.get(0));
        r.certSubject = certs.get(0).getSubjectX500Principal().getName();
        return r;
    }

    private static String joinComma(List<String> list) {
        StringBuilder sb = new StringBuilder();
        for (String x : list) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(x);
        }
        return sb.toString();
    }

    private static void doSign(File unsigned, File signed, String signerName,
                               PrivateKey key, List<X509Certificate> certs)
            throws Exception {
        if (unsigned == null || !unsigned.isFile() || unsigned.length() == 0)
            throw new IOException("未签名包不存在或为空: " + unsigned);
        File parent = signed.getAbsoluteFile().getParentFile();
        if (parent != null && !parent.isDirectory()) parent.mkdirs();
        // 不删 uniqueFile 的空占位（删了就失去名字预留，并发打包可能抢同名）：
        // 先签到同目录唯一临时文件，成功后再改名覆盖占位；失败占位仍在、
        // 不留半截签名产物，临时文件清理。
        File tmpSigned = uniqueTempFile(parent, ".signed", ".apk");
        // apksig 要求输出不存在：删的是我们刚建的随机名临时占位，不是产物占位
        if (!tmpSigned.delete()) {
            throw new IOException("无法准备签名临时文件: " + tmpSigned);
        }
        try {
            ApkSigner.SignerConfig config = new ApkSigner.SignerConfig.Builder(
                    signerName, key, certs).build();
            new ApkSigner.Builder(Collections.singletonList(config))
                    .setInputApk(unsigned)
                    .setOutputApk(tmpSigned)
                    .setMinSdkVersion(26)
                    .setV1SigningEnabled(true)
                    .setV2SigningEnabled(true)
                    .setV3SigningEnabled(true)
                    .build()
                    .sign();
            if (!tmpSigned.isFile() || tmpSigned.length() == 0)
                throw new IOException("签名产物为空");
            renameReplace(tmpSigned, signed);
        } catch (Exception e) {
            tmpSigned.delete();
            throw e;
        }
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

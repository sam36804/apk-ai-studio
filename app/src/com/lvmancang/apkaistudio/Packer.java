package com.lvmancang.apkaistudio;

import android.content.Context;

import com.android.apksig.ApkSigner;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.FilterOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public class Packer {

    // 修改二进制 AndroidManifest 的 versionName（同长度）与 versionCode
    public static String patchVersion(File manifest, String oldName,
                                      String newName, int newCode) throws Exception {
        byte[] data = readAll(manifest);
        ByteBuffer bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        // 解析 string pool
        int pos = 8;
        List<String> strings = new ArrayList<String>();
        int stringPoolStart = -1;
        boolean utf8 = false;
        boolean foundVersionName = false;
        int[] stringOffsets = null;
        while (pos + 8 <= data.length) {
            int type = bb.getShort(pos) & 0xffff;
            int headerSize = bb.getShort(pos + 2) & 0xffff;
            int chunkSize = bb.getInt(pos + 4);
            if (chunkSize <= 0) break;
            if (type == 0x0001) { // string pool
                stringPoolStart = pos;
                int stringCount = bb.getInt(pos + 8);
                int flags = bb.getInt(pos + 16);
                utf8 = (flags & 0x100) != 0;
                int stringsStart = bb.getInt(pos + 20);
                stringOffsets = new int[stringCount];
                for (int i = 0; i < stringCount; i++) {
                    int off = bb.getInt(pos + headerSize + i * 4);
                    int abs = pos + stringsStart + off;
                    stringOffsets[i] = abs;
                    strings.add(readPoolString(data, abs, utf8));
                }
            } else if (type == 0x0102) { // start element
                int nameIdx = bb.getInt(pos + 20);
                String elem = nameIdx >= 0 && nameIdx < strings.size()
                        ? strings.get(nameIdx) : "";
                if ("manifest".equals(elem)) {
                    int attrStart = bb.getShort(pos + 24) & 0xffff;
                    int attrSize = bb.getShort(pos + 26) & 0xffff;
                    int attrCount = bb.getShort(pos + 28) & 0xffff;
                    for (int i = 0; i < attrCount; i++) {
                        int a = pos + 16 + attrStart + i * attrSize;
                        int aName = bb.getInt(a + 4);
                        String an = aName >= 0 && aName < strings.size()
                                ? strings.get(aName) : "";
                        if ("versionCode".equals(an) && newCode > 0) {
                            bb.putInt(a + 16, newCode);
                        }
                        if ("versionName".equals(an)) {
                            foundVersionName = true;
                            int rawIdx = bb.getInt(a + 8);
                            int typedIdx = bb.getInt(a + 16);
                            int idx = rawIdx >= 0 ? rawIdx : typedIdx;
                            if (idx >= 0 && idx < strings.size()) {
                                String cur = strings.get(idx);
                                if (!cur.equals(newName)) {
                                    if (cur.length() != newName.length())
                                        return "ERROR: 新版本号长度必须与原版相同（原 "
                                                + cur + "），暂支持同长度修改";
                                    writePoolString(data, stringOffsets[idx],
                                            newName, utf8);
                                }
                            }
                        }
                    }
                }
            }
            pos += chunkSize;
        }
        if (!foundVersionName)
            return "ERROR: Manifest 里找不到 versionName，未做任何修改";
        FileOutputStream fos = new FileOutputStream(manifest);
        fos.write(data);
        fos.close();
        return "OK";
    }

    private static String readPoolString(byte[] d, int off, boolean utf8) {
        try {
            if (utf8) {
                int p = off;
                int len16 = d[p++] & 0xff;
                if ((len16 & 0x80) != 0) p++;
                int len8 = d[p++] & 0xff;
                if ((len8 & 0x80) != 0) len8 = ((len8 & 0x7f) << 8) | (d[p++] & 0xff);
                return new String(d, p, len8, "UTF-8");
            } else {
                int len = (d[off] & 0xff) | ((d[off + 1] & 0xff) << 8);
                int p = off + 2;
                if ((len & 0x8000) != 0) {
                    len = ((len & 0x7fff) << 16)
                            | ((d[p] & 0xff) | ((d[p + 1] & 0xff) << 8));
                    p += 2;
                }
                return new String(d, p, len * 2, "UTF-16LE");
            }
        } catch (Exception e) {
            return "";
        }
    }

    private static void writePoolString(byte[] d, int off, String s, boolean utf8)
            throws Exception {
        if (utf8) {
            int p = off;
            int len16 = d[p++] & 0xff;
            if ((len16 & 0x80) != 0) p++;
            int len8 = d[p++] & 0xff;
            if ((len8 & 0x80) != 0) p++;
            byte[] bytes = s.getBytes("UTF-8");
            System.arraycopy(bytes, 0, d, p, bytes.length);
        } else {
            int len = (d[off] & 0xff) | ((d[off + 1] & 0xff) << 8);
            int p = off + 2;
            if ((len & 0x8000) != 0) p += 2;
            byte[] bytes = s.getBytes("UTF-16LE");
            System.arraycopy(bytes, 0, d, p, bytes.length);
        }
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
        CountingOutputStream cos = new CountingOutputStream(
                new FileOutputStream(out));
        ZipOutputStream zos = new ZipOutputStream(cos);
        zipDir(ws, ws, zos, cos);
        zos.close();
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

    private static void zipDir(File root, File dir, ZipOutputStream zos,
                               CountingOutputStream cos) throws Exception {
        File[] files = dir.listFiles();
        if (files == null) return;
        java.util.Arrays.sort(files);
        for (File f : files) {
            String rel = root.toURI().relativize(f.toURI()).getPath();
            if (f.isDirectory()) { zipDir(root, f, zos, cos); continue; }
            if (rel.equals(".opened")) continue;
            if (rel.equals("out") || rel.startsWith("out/")) continue; // 打包产物不打进包
            String up = rel.toUpperCase();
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

    public static void sign(Context ctx, File unsigned, File signed)
            throws Exception {
        KeyStore ks = KeyStore.getInstance("PKCS12");
        InputStream in = ctx.getAssets().open("debug.p12");
        ks.load(in, "android".toCharArray());
        in.close();
        PrivateKey key = (PrivateKey) ks.getKey("debug", "android".toCharArray());
        X509Certificate cert = (X509Certificate) ks.getCertificate("debug");
        ApkSigner.SignerConfig config = new ApkSigner.SignerConfig.Builder(
                "debug", key, Collections.singletonList(cert)).build();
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
        byte[] data = new byte[(int) f.length()];
        int off = 0, n;
        while ((n = in.read(data, off, data.length - off)) > 0) off += n;
        in.close();
        return data;
    }
}

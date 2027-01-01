package com.lvmancang.apkaistudio;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.file.Files;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
/** v9.0.13 补齐：EvidenceFingerprint 独立复核实测（Eva P1-1/5）。 */
public class V9013EvidenceTest {
    static int pass, fail;
    static void ok(boolean c, String n) {
        if (c) { pass++; System.out.println("PASS [v9013] " + n); }
        else { fail++; System.out.println("FAIL [v9013] " + n); }
    }
    public static void main(String[] a) throws Exception {
        String ghost = EvidenceFingerprint.fingerprint("/nonexistent/ghost.apk");
        ok(ghost.contains("\"exists\":false")
                && ghost.contains("FILE_NOT_FOUND"), "不存在文件 exists=false");
        File t = File.createTempFile("v9013", ".txt");
        Files.write(t.toPath(), "abc".getBytes("UTF-8"));
        String r = EvidenceFingerprint.fingerprint(t.getAbsolutePath());
        ok(r.contains("\"exists\":true")
                && r.contains("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"),
                "文本实际字节 sha256");
        ok(r.contains("\"zipParseable\":false")
                && r.contains("\"signatureParseable\":false"),
                "非ZIP不合成 zip/sig");
        // 未签名 ZIP（有 manifest+dex）：zip 真解析，签名真校验不过
        File z = File.createTempFile("v9013", ".apk");
        ZipOutputStream zo = new ZipOutputStream(new FileOutputStream(z));
        zo.putNextEntry(new ZipEntry("AndroidManifest.xml"));
        zo.write(new byte[]{1, 2, 3}); zo.closeEntry();
        zo.putNextEntry(new ZipEntry("classes.dex"));
        zo.write(new byte[]{4, 5}); zo.closeEntry();
        zo.close();
        String rz = EvidenceFingerprint.fingerprint(z.getAbsolutePath());
        ok(rz.contains("\"zipParseable\":true")
                && rz.contains("\"hasManifest\":true")
                && rz.contains("\"hasDex\":true"), "ZIP真解析 manifest/dex");
        ok(rz.contains("\"signatureParseable\":false"),
                "未签名包签名校验不过不假报");
        ok(BridgeDispatch.isKnown("evidenceFingerprint")
                && BridgeDispatch.isKnown("evidenceDeviceQuery"),
                "桥方法已登记");
        t.delete(); z.delete();
        System.out.println("V9013JAVA " + pass + " PASS " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }
}

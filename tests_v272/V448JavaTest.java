package com.lvmancang.apkaistudio;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Base64;
import java.util.List;

/** v4.4.8 第9轮：Manifest split 属性清除 + verify 结构化判定。 */
public class V448JavaTest {
    static int pass = 0, fail = 0;
    interface Body { void run() throws Exception; }
    static void test(String name, Body b) {
        try { b.run(); pass++; System.out.println("PASS [v448] " + name); }
        catch (Throwable e) {
            fail++;
            System.out.println("FAIL [v448] " + name + " :: " + e);
        }
    }
    static void assertTrue(boolean c, String msg) {
        if (!c) throw new AssertionError(msg);
    }
    // aapt2 link 真产物：manifest 带 splitName/isSplitRequired/
    // requiredSplitTypes/splitTypes 四个 android split 属性
    static final String SPLIT_MF_B64 =
            "AwAIAMgFAAABABwAkAMAABoAAAAAAAAAAAAAAIQAAAAAAAAAAAAAAA4AAAAsAAAARgAAAGAAAACE"
            + "AAAAmgAAAMAAAAD2AAAAGAEAAEABAABYAQAAXAEAAGYBAABuAQAAhAEAAJYBAACwAQAAxgEAAOwB"
            + "AAAQAgAAaAIAAHwCAACOAgAAwgIAAPYCAAAFAGwAYQBiAGUAbAAAAA0AbQBpAG4AUwBkAGsAVgBl"
            + "AHIAcwBpAG8AbgAAAAsAdgBlAHIAcwBpAG8AbgBDAG8AZABlAAAACwB2AGUAcgBzAGkAbwBuAE4A"
            + "YQBtAGUAAAAQAHQAYQByAGcAZQB0AFMAZABrAFYAZQByAHMAaQBvAG4AAAAJAHMAcABsAGkAdABO"
            + "AGEAbQBlAAAAEQBjAG8AbQBwAGkAbABlAFMAZABrAFYAZQByAHMAaQBvAG4AAAAZAGMAbwBtAHAA"
            + "aQBsAGUAUwBkAGsAVgBlAHIAcwBpAG8AbgBDAG8AZABlAG4AYQBtAGUAAAAPAGkAcwBTAHAAbABp"
            + "AHQAUgBlAHEAdQBpAHIAZQBkAAAAEgByAGUAcQB1AGkAcgBlAGQAUwBwAGwAaQB0AFQAeQBwAGUA"
            + "cwAAAAoAcwBwAGwAaQB0AFQAeQBwAGUAcwAAAAAAAAADADEALgAwAAAAAgAxADQAAAAJAFMAcABs"
            + "AGkAdABUAGUAcwB0AAAABwBhAG4AZAByAG8AaQBkAAAACwBhAHAAcABsAGkAYwBhAHQAaQBvAG4A"
            + "AAAJAGIAYQBzAGUAXwBfAGEAYgBpAAAAEQBjAG8AbQAuAGUAeABhAG0AcABsAGUALgBzAHAAbABp"
            + "AHQAAAAQAGMAbwBuAGYAaQBnAC4AYQByAG0ANgA0AF8AdgA4AGEAAAAqAGgAdAB0AHAAOgAvAC8A"
            + "cwBjAGgAZQBtAGEAcwAuAGEAbgBkAHIAbwBpAGQALgBjAG8AbQAvAGEAcABrAC8AcgBlAHMALwBh"
            + "AG4AZAByAG8AaQBkAAAACABtAGEAbgBpAGYAZQBzAHQAAAAHAHAAYQBjAGsAYQBnAGUAAAAYAHAA"
            + "bABhAHQAZgBvAHIAbQBCAHUAaQBsAGQAVgBlAHIAcwBpAG8AbgBDAG8AZABlAAAAGABwAGwAYQB0"
            + "AGYAbwByAG0AQgB1AGkAbABkAFYAZQByAHMAaQBvAG4ATgBhAG0AZQAAAAgAdQBzAGUAcwAtAHMA"
            + "ZABrAAAAAACAAQgANAAAAAEAAQEMAgEBGwIBARwCAQFwAgEBSQUBAXIFAQFzBQEBkQUBAU4GAQFP"
            + "BgEBAAEQABgAAAABAAAA/////w8AAAAUAAAAAgEQAAABAAABAAAA//////////8VAAAAFAAUAAsA"
            + "AAAAAAAAFAAAAAIAAAD/////CAAAEAcAAAAUAAAAAwAAAAwAAAAIAAADDAAAABQAAAAFAAAAEwAA"
            + "AAgAAAMTAAAAFAAAAAYAAAD/////CAAAECIAAAAUAAAABwAAAA0AAAAIAAADDQAAABQAAAAIAAAA"
            + "/////wgAABL/////FAAAAAkAAAARAAAACAAAAxEAAAAUAAAACgAAAAsAAAAIAAADCwAAAP////8W"
            + "AAAAEgAAAAgAAAMSAAAA/////xcAAAD/////CAAAECIAAAD/////GAAAAP////8IAAAQDgAAAAIB"
            + "EABMAAAAAgAAAP//////////GQAAABQAFAACAAAAAAAAABQAAAABAAAA/////wgAABAaAAAAFAAA"
            + "AAQAAAD/////CAAAECIAAAADARAAGAAAAAIAAAD//////////xkAAAACARAAOAAAAAMAAAD/////"
            + "/////xAAAAAUABQAAQAAAAAAAAAUAAAAAAAAAA4AAAAIAAADDgAAAAMBEAAYAAAAAwAAAP//////"
            + "////EAAAAAMBEAAYAAAAAQAAAP//////////FQAAAAEBEAAYAAAAAQAAAP////8PAAAAFAAAAA==";
    static byte[] splitMf() {
        return Base64.getDecoder().decode(SPLIT_MF_B64);
    }
    static void write(File f, byte[] data) throws Exception {
        f.getParentFile().mkdirs();
        Files.write(f.toPath(), data);
    }
    static void write(File f, String text) throws Exception {
        write(f, text.getBytes(StandardCharsets.UTF_8));
    }

    public static void main(String[] args) throws Exception {
        test("clearSplitAttrs真清除且保留包名版本", () -> {
            byte[] mf = splitMf();
            assertTrue(Axml.hasSplitAttrs(mf), "夹具应带 split 属性");
            Axml.Edit ed = new Axml.Edit();
            ed.clearSplitAttrs = true;
            Axml.EditResult r = Axml.editWithReport(mf, ed);
            assertTrue(!Axml.hasSplitAttrs(r.data),
                    "清除后结构化复核无残留 " + r.warnings);
            Axml.Info info = Axml.parse(r.data);
            assertTrue("com.example.split".equals(info.pkg),
                    "包名保留 " + info.pkg);
            assertTrue(info.versionCode == 7, "versionCode 保留");
            assertTrue("1.0".equals(info.versionName),
                    "versionName 保留 " + info.versionName);
            assertTrue(r.warnings.toString().contains("splitName"),
                    "警告列明删除项 " + r.warnings);
            // 幂等：再清一次无属性明示不报错
            Axml.EditResult r2 = Axml.editWithReport(r.data, ed);
            assertTrue(!Axml.hasSplitAttrs(r2.data), "二次清除仍无残留");
            assertTrue(r2.warnings.toString().contains("无需清除"),
                    "二次清除明示 " + r2.warnings);
        });
        test("split verify结构化判定不被字符串池残留误报", () -> {
            File ws = Files.createTempDirectory("v448").toFile();
            write(new File(ws, "_splits/split_a/res/a.txt"), "AAA");
            write(new File(ws, "res/a.txt"), "AAA");
            write(new File(ws, "AndroidManifest.xml"), splitMf());
            List<String> bad = SplitMerge.verify(ws);
            assertTrue(bad.toString().contains("Manifest 仍声明 split"),
                    "真 split 属性应报 " + bad);
            Axml.Edit ed = new Axml.Edit();
            ed.clearSplitAttrs = true;
            write(new File(ws, "AndroidManifest.xml"),
                    Axml.editWithReport(splitMf(), ed).data);
            List<String> ok = SplitMerge.verify(ws);
            assertTrue(ok.isEmpty(),
                    "清除后字符串池残留 splitName 不误报 " + ok);
            // 普通文本含 splitName 不是真 Manifest 属性，不误判
            write(new File(ws, "AndroidManifest.xml"), "xx splitName yy");
            List<String> fake = SplitMerge.verify(ws);
            assertTrue(fake.toString().contains("无法解析"),
                    "文本Manifest应报无法解析未核 " + fake);
        });
        System.out.println("V448JavaTest pass=" + pass + " fail=" + fail);
        if (fail > 0) System.exit(1);
    }
}

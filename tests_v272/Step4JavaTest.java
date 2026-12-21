package com.lvmancang.apkaistudio;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * v2.7.2 第4步桌面测试：直接测生产验证逻辑（Verify 结构化档位 /
 * Manifest 目标与系统解析比对 / arsc 落盘复读 / dex 完整 validate 档位 /
 * 打包产物签名+对齐复检 / 启动探活档位），不是复制一份逻辑。
 *
 * <p>桌面范围明示：无安卓系统解析，SystemManifest 由测试构造（真机路径
 * MainActivity.systemManifestOf 用 getPackageArchiveInfo 填同一结构）；
 * 打包只验 zipWorkspace 产物逻辑+夹具签名包的 ApkVerifier，未真机打包/
 * 安装/启动。真机项见 V272_PROGRESS.md。</p>
 */
public class Step4JavaTest {
    static int pass = 0, fail = 0;
    interface Body { void run() throws Exception; }
    static void test(String name, Body b) {
        try { b.run(); pass++; System.out.println("PASS [step4-java] " + name); }
        catch (Throwable e) {
            fail++;
            System.out.println("FAIL [step4-java] " + name + " :: " + e);
        }
    }
    static void assertTrue(boolean c, String msg) {
        if (!c) throw new AssertionError(msg);
    }
    static void deleteTree(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }
    static byte[] zipEntry(File apk, String name) throws Exception {
        ZipFile zip = new ZipFile(apk);
        try {
            ZipEntry e = zip.getEntry(name);
            assertTrue(e != null, "夹具缺 " + name);
            java.io.InputStream in = zip.getInputStream(e);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[65536]; int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            in.close();
            return bos.toByteArray();
        } finally { zip.close(); }
    }
    static void put32(byte[] d, int off, int v) {
        d[off] = (byte) v; d[off + 1] = (byte) (v >>> 8);
        d[off + 2] = (byte) (v >>> 16); d[off + 3] = (byte) (v >>> 24);
    }
    /** 最小 dex（同 Step3 夹具构造）：字符串池含 hello substring world。 */
    static byte[] minimalDex() throws Exception {
        String[] strings = {
            "Lcom/example/Defined;", "Lcom/example/Referenced;",
            "hello substring world"};
        int header = 0x70;
        int stringIdsOff = header;
        int typeIdsOff = stringIdsOff + strings.length * 4;
        int classDefsOff = typeIdsOff + 2 * 4;
        int dataOff = classDefsOff + 32;
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        int[] stringDataOff = new int[strings.length];
        for (int i = 0; i < strings.length; i++) {
            stringDataOff[i] = dataOff + data.size();
            data.write(strings[i].length());
            data.write(DexTools.encodeMutf8(strings[i]));
            data.write(0);
        }
        byte[] dex = new byte[dataOff + data.size()];
        System.arraycopy("dex\n039\0".getBytes("UTF-8"), 0, dex, 0, 8);
        put32(dex, 32, dex.length);
        put32(dex, 36, header);
        put32(dex, 40, 0x12345678);
        put32(dex, 56, strings.length);
        put32(dex, 60, stringIdsOff);
        put32(dex, 64, 2);
        put32(dex, 68, typeIdsOff);
        put32(dex, 96, 1);
        put32(dex, 100, classDefsOff);
        put32(dex, 104, data.size());
        put32(dex, 108, dataOff);
        for (int i = 0; i < strings.length; i++)
            put32(dex, stringIdsOff + i * 4, stringDataOff[i]);
        put32(dex, typeIdsOff, 0);
        put32(dex, typeIdsOff + 4, 1);
        put32(dex, classDefsOff, 0);
        put32(dex, classDefsOff + 8, -1);
        put32(dex, classDefsOff + 16, -1);
        System.arraycopy(data.toByteArray(), 0, dex, dataOff, data.size());
        DexTools.fixChecksums(dex);
        return dex;
    }
    static int exactCount(byte[] arsc, String s) {
        int n = 0;
        for (Arsc.Entry e : Arsc.listStrings(arsc, "", Integer.MAX_VALUE))
            if (s.equals(e.value)) n++;
        return n;
    }

    public static void main(String[] args) throws Exception {
        final File fixture = fixtureApk();
        assertTrue(fixture.isFile(), "夹具 APK 不存在: " + fixture.getAbsolutePath());

        test("结构化档位 JSON：四档 status 字段，不靠文本前缀", () -> {
            for (String st : new String[]{Verify.VERIFIED, Verify.UNVERIFIED,
                    Verify.PARTIAL, Verify.FAILED}) {
                String json = Verify.result(st, "OK 看似成功 \"引号\"",
                        Verify.list("验证项一"), null);
                assertTrue(json.contains("\"status\":\"" + st + "\""),
                        st + " 无 status 字段: " + json);
                assertTrue(json.contains(Verify.label(st)),
                        st + " 无档位标签: " + json);
                assertTrue(json.contains("验证项一"), "checks 不可见: " + json);
                assertTrue(json.contains("\\\"引号\\\""), "转义不对: " + json);
            }
            assertTrue(Verify.failed("x").contains("\"status\":\"failed\""),
                    "failed 档位不对");
        });

        test("Manifest 比对：正常改名一致，非法 exported/不一致报问题不报已验证", () -> {
            Axml.Info after = new Axml.Info();
            after.pkg = "com.x";
            after.versionName = "2.0";
            after.versionCode = 5;
            after.label = "新名字";
            after.permissions.add("android.permission.CAMERA");
            after.components.add(new Axml.Comp(".Main", "activity", Boolean.TRUE));
            Axml.Edit ed = new Axml.Edit();
            ed.versionName = "2.0";
            ed.label = "新名字";
            ed.addPerms = Verify.list("android.permission.CAMERA");
            ed.exported = new HashMap<String, Boolean>();
            ed.exported.put(".Main", Boolean.TRUE);
            assertTrue(Verify.manifestEditProblems(after, ed).isEmpty(),
                    "一致时应无问题: " + Verify.manifestEditProblems(after, ed));
            assertTrue(Verify.manifestEditChecks(after, ed).toString()
                    .contains("新名字"), "验证项日志缺应用名");
            // 故意改坏：非法 exported 指向不存在组件
            Axml.Edit bad = new Axml.Edit();
            bad.exported = new HashMap<String, Boolean>();
            bad.exported.put(".Nope", Boolean.TRUE);
            List<String> bp = Verify.manifestEditProblems(after, bad);
            assertTrue(bp.toString().contains("非法 exported"),
                    "非法 exported 未抓出: " + bp);
            // exported 值不一致 / 版本名不一致 / 权限没加上
            Axml.Edit bad2 = new Axml.Edit();
            bad2.versionName = "3.0";
            bad2.addPerms = Verify.list("android.permission.SMS");
            bad2.exported = new HashMap<String, Boolean>();
            bad2.exported.put("com.x.Main", Boolean.FALSE);
            List<String> bp2 = Verify.manifestEditProblems(after, bad2);
            assertTrue(bp2.size() == 3, "三处不一致应全抓出: " + bp2);
            // 系统解析比对（桌面构造 SystemManifest，真机由
            // getPackageArchiveInfo 填同一结构）
            Verify.SystemManifest sys = new Verify.SystemManifest();
            sys.pkg = "com.x"; sys.versionName = "2.0"; sys.versionCode = 5;
            sys.label = "新名字";
            sys.permissions.add("android.permission.CAMERA");
            sys.exported.put("com.x.Main", Boolean.TRUE);
            assertTrue(Verify.systemManifestProblems(sys, after, ed).isEmpty(),
                    "系统解析一致应无问题");
            sys.exported.put("com.x.Main", Boolean.FALSE);
            sys.label = "旧名字";
            List<String> sp = Verify.systemManifestProblems(sys, after, ed);
            assertTrue(sp.toString().contains("exported 不一致")
                    && sp.toString().contains("应用名不一致"),
                    "系统解析不一致未抓出: " + sp);
            Verify.SystemManifest sysBad = new Verify.SystemManifest();
            sysBad.pkg = "com.x";
            List<String> sp2 = Verify.systemManifestProblems(sysBad, after, bad);
            assertTrue(sp2.toString().contains("非法 exported"),
                    "系统解析非法 exported 未抓出: " + sp2);
            // 真实夹具 Manifest 改名编辑后复读比对
            byte[] mf = zipEntry(fixture, "AndroidManifest.xml");
            Axml.Edit rename = new Axml.Edit();
            rename.label = "绿色米仓工坊";
            rename.versionName = "9.9.9";
            Axml.Info edited = Axml.parse(
                    Axml.editWithReport(mf, rename).data);
            assertTrue(Verify.manifestEditProblems(edited, rename).isEmpty(),
                    "真实改名复读不一致: "
                            + Verify.manifestEditProblems(edited, rename));
        });

        test("arsc 落盘复读：替换后计数一致，改坏计数抓出", () -> {
            byte[] arsc = zipEntry(fixture, "resources.arsc");
            String whole = null;
            for (Arsc.Entry en : Arsc.listStrings(arsc, "", 2000)) {
                if (en.value != null && en.value.length() >= 6
                        && en.value.matches("[A-Za-z0-9 _./-]+")) {
                    whole = en.value; break;
                }
            }
            assertTrue(whole != null, "arsc 找不到可用 ASCII 字符串");
            StringBuilder nb = new StringBuilder();
            for (int i = 0; i < whole.length(); i++) nb.append('Z');
            String newS = nb.toString();
            assertTrue(!newS.equals(whole), "新串与旧串相同，换夹具串");
            int beforeOld = exactCount(arsc, whole);
            int beforeNew = exactCount(arsc, newS);
            byte[] data = arsc.clone();
            Arsc.ReplaceResult rr =
                    Arsc.replaceStringDetailed(data, whole, newS);
            assertTrue(rr.entries > 0, "arsc 整串未命中");
            File tmp = File.createTempFile("arsc-step4", ".arsc");
            try {
                Files.write(tmp.toPath(), data);
                byte[] reread = Files.readAllBytes(tmp.toPath());
                List<String> problems = Verify.arscRereadProblems(
                        beforeOld, beforeNew, exactCount(reread, whole),
                        exactCount(reread, newS), rr.entries, whole, newS);
                assertTrue(problems.isEmpty(), "落盘复读应一致: " + problems);
            } finally { tmp.delete(); }
            // 故意改坏：复读计数对不上必须报问题
            List<String> bad = Verify.arscRereadProblems(
                    beforeOld, beforeNew, beforeOld, beforeNew,
                    rr.entries, whole, newS);
            assertTrue(bad.size() == 2, "复读不一致未抓出: " + bad);
        });

        test("dex 完整 validate 档位：正常 verified，原已无效仍无效 failed 不落盘", () -> {
            byte[] dex = minimalDex();
            assertTrue(DexTools.validateError(dex) == null, "夹具 dex 应有效");
            byte[] work = dex.clone();
            int n = DexTools.replaceString(work, "hello substring world",
                    "hello SUBSTRING world", false);
            assertTrue(n == 1, "dex 整串未命中 n=" + n);
            String afterErr = DexTools.validateError(work);
            assertTrue(Verify.VERIFIED.equals(
                    Verify.dexReplaceStatus(null, afterErr)),
                    "正常替换应 verified，afterErr=" + afterErr);
            // 故意改坏：map_off 指向界外。生产路径预检即拒绝、不落盘；
            // 档位逻辑对「原已无效、替换后仍无效」同样判 failed。
            byte[] broken = dex.clone();
            put32(broken, 52, broken.length + 100);
            String beforeErr = DexTools.validateError(broken);
            assertTrue(beforeErr != null, "改坏后应无效");
            assertTrue(!DexTools.replaceCheck(broken,
                    "hello substring world", "hello SUBSTRING world",
                    false).ok, "改坏 dex 预检应拒绝（不落盘）");
            String stillErr = beforeErr; // 未落盘，仍为原无效状态
            assertTrue(Verify.FAILED.equals(
                    Verify.dexReplaceStatus(beforeErr, stillErr)),
                    "原已无效仍无效不得报 verified/OK");
            String problem = Verify.dexReplaceProblem(
                    "classes.dex", beforeErr, stillErr);
            assertTrue(problem.contains("原 dex 已无效")
                    && problem.contains("未落盘"),
                    "未提示原 dex 问题/不落盘: " + problem);
            // file_size 改坏：预检直接拒绝（生产路径报 failed 不落盘
            // 并提示原 dex 已无效）
            byte[] broken2 = dex.clone();
            put32(broken2, 32, broken2.length + 10);
            assertTrue(DexTools.validateError(broken2) != null,
                    "file_size 改坏应无效");
            assertTrue(!DexTools.replaceCheck(broken2,
                    "hello substring world", "hello SUBSTRING world",
                    false).ok, "file_size 改坏预检应拒绝");
            // 仅 checksum 损坏：替换修复 checksum 后完整 validate 通过，
            // 属已修复，报 verified 并在 checks 明示原无效
            byte[] cksum = dex.clone();
            cksum[cksum.length - 1] ^= 0x01; // 破坏 checksum/signature
            String ckBefore = DexTools.validateError(cksum);
            if (ckBefore != null && DexTools.replaceCheck(cksum,
                    "hello substring world", "hello SUBSTRING world",
                    false).ok) {
                DexTools.replaceString(cksum, "hello substring world",
                        "hello SUBSTRING world", false);
                assertTrue(Verify.VERIFIED.equals(Verify.dexReplaceStatus(
                        ckBefore, DexTools.validateError(cksum))),
                        "checksum 修复后应 verified");
            }
            // 替换前有效、替换后无效同样 failed
            assertTrue(Verify.FAILED.equals(
                    Verify.dexReplaceStatus(null, "sorting broken")),
                    "替换后无效应 failed");
        });

        test("正常改名打包逻辑 verified：产物 Manifest/对齐/签名验证项可见（桌面范围）", () -> {
            File ws = Files.createTempDirectory("pack-step4").toFile();
            try {
                byte[] mf = zipEntry(fixture, "AndroidManifest.xml");
                Axml.Edit rename = new Axml.Edit();
                rename.label = "绿色米仓工坊";
                rename.versionName = "9.9.9";
                byte[] editedMf = Axml.editWithReport(mf, rename).data;
                Files.write(new File(ws, "AndroidManifest.xml").toPath(),
                        editedMf);
                Files.write(new File(ws, "classes.dex").toPath(), minimalDex());
                Files.write(new File(ws, "resources.arsc").toPath(),
                        zipEntry(fixture, "resources.arsc"));
                File so = new File(ws, "lib/arm64-v8a/libx.so");
                so.getParentFile().mkdirs();
                Files.write(so.toPath(), new byte[8192]);
                File unsigned = new File(ws, "out-unsigned.apk");
                Packer.zipWorkspace(ws, unsigned);
                List<String> problems = new ArrayList<String>();
                List<String> checks = new ArrayList<String>();
                // 产物内 Manifest 复读比对改名目标（逻辑层）
                Axml.Info inApk = Axml.parse(
                        zipEntry(unsigned, "AndroidManifest.xml"));
                problems.addAll(Verify.manifestEditProblems(inApk, rename));
                checks.add("产物内 Manifest 复读与改名目标一致（桌面逻辑层；"
                        + "真机另做 getPackageArchiveInfo 系统解析，桌面未验）");
                // zip 对齐复检：.so 页对齐 + arsc 4 字节
                Verify.Alignment al = Verify.zipAlignment(unsigned);
                problems.addAll(al.problems);
                assertTrue(al.checkedSo == 1 && al.checkedArsc == 1,
                        "对齐复检计数不对 so=" + al.checkedSo
                                + " arsc=" + al.checkedArsc);
                checks.add("zip 对齐复检通过（.so " + al.checkedSo
                        + " 个 4096 页对齐、resources.arsc " + al.checkedArsc
                        + " 个 4 字节对齐）");
                // 签名校验：夹具签名包通过，未签名 zip 不通过
                List<String> sigOk = Verify.signatureProblems(fixture, null);
                assertTrue(sigOk.isEmpty(), "夹具签名校验应通过: " + sigOk);
                checks.add("签名校验通过（ApkVerifier，桌面验夹具签名包；"
                        + "真机验本次打包产物）");
                List<String> sigBad = Verify.signatureProblems(unsigned, null);
                assertTrue(!sigBad.isEmpty(), "未签名包签名校验应失败");
                String status = Verify.packStatus(problems, al.unchecked);
                assertTrue(Verify.VERIFIED.equals(status),
                        "正常改名打包逻辑应 verified，problems=" + problems);
                String json = Verify.result(status,
                        "打包完成\n产物路径: " + unsigned.getAbsolutePath(),
                        checks, null);
                assertTrue(json.contains("\"status\":\"verified\"")
                        && json.contains("zip 对齐复检")
                        && json.contains("桌面未验"),
                        "verified 结果验证项/桌面范围不可见: " + json);
                // 故意改坏对齐：.so 用 DEFLATED 打包必须抓出
                File badZip = new File(ws, "bad-align.apk");
                ZipOutputStream zos = new ZipOutputStream(
                        new FileOutputStream(badZip));
                zos.putNextEntry(new ZipEntry("lib/arm64-v8a/libx.so"));
                zos.write(new byte[8192]);
                zos.closeEntry();
                zos.putNextEntry(new ZipEntry("resources.arsc"));
                zos.write(new byte[1024]);
                zos.closeEntry();
                zos.close();
                Verify.Alignment badAl = Verify.zipAlignment(badZip);
                assertTrue(badAl.problems.toString().contains("STORED"),
                        "DEFLATED .so/arsc 未抓出: " + badAl.problems);
                assertTrue(Verify.FAILED.equals(Verify.packStatus(
                        badAl.problems, badAl.unchecked)),
                        "对齐问题打包档位应 failed");
                assertTrue(Verify.UNVERIFIED.equals(Verify.packStatus(
                        new ArrayList<String>(),
                        Verify.list("zip64 未检"))),
                        "有未检项应 unverified 不报 verified");
            } finally { deleteTree(ws); }
        });

        test("启动探活/安装档位：存活无崩溃 verified，未检出 partial，无入口 unverified", () -> {
            assertTrue(Verify.VERIFIED.equals(
                    Verify.launchStatus("111", "222", "", true)), "新 pid 应 verified");
            assertTrue(Verify.PARTIAL.equals(
                    Verify.launchStatus("", "", "", true)), "未检出应 partial");
            assertTrue(Verify.PARTIAL.equals(
                    Verify.launchStatus("111", "111", "", true)), "旧 pid 应 partial");
            assertTrue(Verify.PARTIAL.equals(
                    Verify.launchStatus("", "222", "FATAL", true)),
                    "存活+崩溃段应 partial");
            assertTrue(Verify.FAILED.equals(
                    Verify.launchStatus("", "", "FATAL", true)), "崩溃无进程应 failed");
            assertTrue(Verify.UNVERIFIED.equals(
                    Verify.launchStatus("", "", "", false)), "无入口应 unverified");
            assertTrue(Verify.VERIFIED.equals(
                    Verify.installStatus(Verify.VERIFIED)), "探活 verified 安装应 verified");
            assertTrue(Verify.PARTIAL.equals(
                    Verify.installStatus(Verify.PARTIAL)), "探活 partial 安装应 partial");
            assertTrue(Verify.PARTIAL.equals(
                    Verify.installStatus(Verify.FAILED)), "探活崩溃安装应 partial");
            assertTrue(Verify.UNVERIFIED.equals(
                    Verify.installStatus(Verify.UNVERIFIED)), "无入口安装应 unverified");
            assertTrue(Verify.UNVERIFIED.equals(
                    Verify.installStatus(null)), "未探活安装应 unverified");
        });

        System.out.println("----");
        System.out.println("step4-java: " + pass + " pass / " + fail + " fail");
        if (fail > 0) System.exit(1);
    }

    static File fixtureApk() {
        String[] cands = {"gh_v271/apk-ai-studio-v2.7.1.apk",
            "output/APK_AI工坊_v2.8.1.apk", "dist/apk-ai-studio.apk"};
        for (String c : cands) { File f = new File(c); if (f.isFile()) return f; }
        File[] outs = new File("output").listFiles((d, n) -> n.endsWith(".apk"));
        if (outs != null && outs.length > 0) return outs[0];
        return new File(cands[0]);
    }
}

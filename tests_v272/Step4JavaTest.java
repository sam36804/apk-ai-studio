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
 * Manifest 目标与系统解析比对 / arsc 落盘复读 / dex validate（结构/引用索引）档位 /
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
            sys.exported.put(Verify.componentKey("activity", "com.x.Main"), Boolean.TRUE);
            assertTrue(Verify.systemManifestProblems(sys, after, ed).isEmpty(),
                    "系统解析一致应无问题");
            sys.exported.put(Verify.componentKey("activity", "com.x.Main"), Boolean.FALSE);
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

        test("dex validate（结构/引用索引）档位：正常 verified，原已无效仍无效 failed 不落盘", () -> {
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
            // 仅 checksum 损坏：替换修复 checksum 后 validate 通过，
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
            assertTrue(Verify.FAILED.equals(
                    Verify.launchStatus("", "222", "FATAL", true)),
                    "存活+崩溃段应 failed（闪退不得 partial，v9.1.3）");
            assertTrue(Verify.FAILED.equals(
                    Verify.launchStatus("", "", "FATAL", true)), "崩溃无进程应 failed");
            assertTrue(Verify.UNVERIFIED.equals(
                    Verify.launchStatus("", "", "", false)), "无入口应 unverified");
            assertTrue(Verify.VERIFIED.equals(
                    Verify.installStatus(Verify.VERIFIED)), "探活 verified 安装应 verified");
            assertTrue(Verify.PARTIAL.equals(
                    Verify.installStatus(Verify.PARTIAL)), "探活 partial 安装应 partial");
            assertTrue(Verify.FAILED.equals(
                    Verify.installStatus(Verify.FAILED)), "探活崩溃安装应 failed（v9.1.3）");
            assertTrue(Verify.UNVERIFIED.equals(
                    Verify.installStatus(Verify.UNVERIFIED)), "无入口安装应 unverified");
            assertTrue(Verify.UNVERIFIED.equals(
                    Verify.installStatus(null)), "未探活安装应 unverified");
        });

        test("v2.8.2 打包版本号按请求目标比对：patch 写错不假 verified", () -> {
            // 工作区/产物都是旧版本，请求新版本：expected 覆盖后必须抓出
            Axml.Info expected = new Axml.Info();
            expected.pkg = "com.x"; expected.versionName = "1.0";
            expected.versionCode = 1; expected.label = "app";
            Verify.applyRequestedVersion(expected, "2.0", 2);
            assertTrue("2.0".equals(expected.versionName)
                    && expected.versionCode == 2 && !expected.versionNameIsRef,
                    "expected 未取请求目标");
            Verify.SystemManifest sysOld = new Verify.SystemManifest();
            sysOld.pkg = "com.x"; sysOld.versionName = "1.0";
            sysOld.versionCode = 1; sysOld.label = "app";
            List<String> probs = Verify.systemManifestProblems(
                    sysOld, expected, null);
            assertTrue(probs.toString().contains("versionName")
                    && probs.toString().contains("versionCode"),
                    "产物旧版本未抓出（假 verified）: " + probs);
            assertTrue(Verify.FAILED.equals(Verify.packStatus(probs, null)),
                    "版本号不一致打包档位应 failed");
            Verify.SystemManifest sysNew = new Verify.SystemManifest();
            sysNew.pkg = "com.x"; sysNew.versionName = "2.0";
            sysNew.versionCode = 2; sysNew.label = "app";
            assertTrue(Verify.systemManifestProblems(sysNew, expected, null)
                    .isEmpty(), "产物与请求一致应无问题");
            // patch 复读比对
            Axml.Info patchedWrong = new Axml.Info();
            patchedWrong.versionName = "1.0"; patchedWrong.versionCode = 1;
            assertTrue(Verify.requestedVersionProblems(patchedWrong, "2.0", 2)
                    .size() == 2, "patch 写错未抓出");
            assertTrue(Verify.requestedVersionProblems(patchedWrong, "", 0)
                    .isEmpty(), "未传请求目标不应报错");
        });

        test("v2.8.2 exported 简单名等价/同名不同类型不碰撞/maxSdk 不误报", () -> {
            Axml.Info info = new Axml.Info();
            info.pkg = "com.x"; info.versionName = "1.0";
            info.versionCode = 1; info.label = "app";
            info.components.add(new Axml.Comp(".ui.Main", "activity", Boolean.TRUE));
            info.components.add(new Axml.Comp("com.x.Foo", "activity", Boolean.TRUE));
            info.components.add(new Axml.Comp(".Foo", "service", Boolean.FALSE));
            info.components.add(new Axml.Comp(".Alias", "activity-alias", Boolean.TRUE));
            // .Main/Main/全名等价，子包简单名也命中
            for (String key : new String[]{"Main", ".ui.Main", "com.x.ui.Main",
                    "activity:Main"}) {
                Axml.Comp c = Verify.findComponent(info, key);
                assertTrue(c != null && ".ui.Main".equals(c.name),
                        "简单名验证误杀 key=" + key);
            }
            // 同名 Foo 两类型：无类型未消歧，带类型各找各的
            assertTrue(Verify.findComponent(info, "Foo") == null,
                    "同名多组件未消歧应返回 null");
            assertTrue("activity".equals(
                    Verify.findComponent(info, "activity:Foo").type)
                    && "service".equals(
                    Verify.findComponent(info, "service:Foo").type),
                    "带类型前缀应消歧");
            Axml.Edit ed = new Axml.Edit();
            ed.exported = new HashMap<String, Boolean>();
            ed.exported.put("Main", Boolean.TRUE);
            ed.exported.put("service:Foo", Boolean.FALSE);
            assertTrue(Verify.manifestEditProblems(info, ed).isEmpty(),
                    "简单名 exported 复读误杀: "
                            + Verify.manifestEditProblems(info, ed));
            // 系统解析同名不同类型各占一键，alias 归 activity
            Verify.SystemManifest sys = new Verify.SystemManifest();
            sys.pkg = "com.x"; sys.versionName = "1.0"; sys.versionCode = 1;
            sys.label = "app"; sys.sdkInt = 34;
            sys.exported.put(Verify.componentKey("activity", "com.x.ui.Main"), Boolean.TRUE);
            sys.exported.put(Verify.componentKey("activity", "com.x.Foo"), Boolean.TRUE);
            sys.exported.put(Verify.componentKey("service", "com.x.Foo"), Boolean.FALSE);
            sys.exported.put(Verify.componentKey("activity", "com.x.Alias"), Boolean.TRUE);
            assertTrue(Verify.systemManifestProblems(sys, info, null).isEmpty(),
                    "同名不同类型/alias 系统比对误判: "
                            + Verify.systemManifestProblems(sys, info, null));
            sys.exported.put(Verify.componentKey("service", "com.x.Foo"), Boolean.TRUE);
            assertTrue(Verify.systemManifestProblems(sys, info, null)
                    .toString().contains("service") == false
                    && !Verify.systemManifestProblems(sys, info, null).isEmpty(),
                    "service exported 改坏应抓出");
            // maxSdkVersion 权限：设备 SDK 高于上限时系统不列不算缺失
            info.permissions.add("android.permission.OLD");
            info.permissionMaxSdk.put("android.permission.OLD",
                    Integer.valueOf(28));
            sys.exported.put(Verify.componentKey("service", "com.x.Foo"), Boolean.FALSE);
            assertTrue(Verify.systemManifestProblems(sys, info, null).isEmpty(),
                    "maxSdk 权限在高 SDK 被误报缺失: "
                            + Verify.systemManifestProblems(sys, info, null));
            sys.sdkInt = 28;
            assertTrue(Verify.systemManifestProblems(sys, info, null)
                    .toString().contains("OLD"),
                    "SDK 未超上限时缺权限应报");
            sys.sdkInt = -1;
            assertTrue(Verify.systemManifestProblems(sys, info, null)
                    .toString().contains("OLD"),
                    "SDK 未知时不豁免（不假装验过）");
            // 有无上限声明（-1）时高 SDK 缺失照样报
            info.permissionMaxSdk.put("android.permission.OLD",
                    Integer.valueOf(-1));
            sys.sdkInt = 34;
            assertTrue(Verify.systemManifestProblems(sys, info, null)
                    .toString().contains("OLD"),
                    "无上限声明缺失应报");
        });

        test("v2.8.2 dex validate 引用索引越界抓出（proto/field/method/class）", () -> {
            // 真实夹具 dex 引用校验不误杀
            byte[] realDex = zipEntry(fixture, "classes.dex");
            assertTrue(DexTools.validateError(realDex) == null,
                    "真实 dex 引用校验误杀: " + DexTools.validateError(realDex));
            byte[] dex = dexWithRefs();
            assertTrue(DexTools.validateError(dex) == null,
                    "带引用夹具 dex 应有效: " + DexTools.validateError(dex));
            // offsets 见 dexWithRefs 布局
            // 布局：proto@140 field@152 method@160 class@168（见 dexWithRefs）
            int[][] mut = {
                {140, 99},  // proto shorty_idx
                {144, 99},  // proto return_type_idx
                {152, 99},  // field class_idx(u16)
                {154, 99},  // field type_idx(u16)
                {156, 99},  // field name_idx
                {160, 99},  // method class_idx(u16)
                {162, 99},  // method proto_idx(u16)
                {164, 99},  // method name_idx
                {168, 99},  // class_def class_idx
                {176, 99},  // class_def superclass_idx
                {184, 99},  // class_def source_file_idx
            };
            String[] want = {"shorty", "return_type", "field class",
                    "field type", "field name", "method class",
                    "method proto", "method name", "class_idx",
                    "superclass", "source_file"};
            for (int i = 0; i < mut.length; i++) {
                byte[] bad = dex.clone();
                put32(bad, mut[i][0], mut[i][1]);
                DexTools.fixChecksums(bad);
                String err = DexTools.validateError(bad);
                assertTrue(err != null && err.contains(want[i]),
                        want[i] + " 越界未抓出 err=" + err);
            }
        });

        test("v2.8.2 logcat 取不到不当无崩溃：探活降 partial 不 verified", () -> {
            assertTrue(Verify.PARTIAL.equals(
                    Verify.launchStatus("111", "222", null, true)),
                    "新 pid 但 logcat 未知应 partial");
            assertTrue(Verify.PARTIAL.equals(
                    Verify.installStatus(Verify.launchStatus(
                            "111", "222", null, true))),
                    "logcat 未知安装档位应 partial");
            assertTrue(Verify.VERIFIED.equals(
                    Verify.launchStatus("111", "222", "", true)),
                    "可靠 logcat 无崩溃才 verified");
        });

        test("v2.8.4 dex validate 深查：annotations/static_values/code_item 越界抓出", () -> {
            byte[] base = minimalDex();
            int classDefsOff = 112 + 3 * 4 + 2 * 4; // minimalDex 布局
            // annotations_off 指向文件尾部不足目录头
            byte[] bad1 = base.clone();
            put32(bad1, classDefsOff + 20, bad1.length - 4);
            DexTools.fixChecksums(bad1);
            String e1 = DexTools.validateError(bad1);
            assertTrue(e1 != null && e1.contains("annotations"),
                    "annotations 目录越界未抓出: " + e1);
            // static_values: 扩展 dex 追加 encoded_array(size=1, string idx=99)
            byte[] ext = java.util.Arrays.copyOf(base, base.length + 8);
            int svOff = base.length;
            ext[svOff] = 1;          // array size
            ext[svOff + 1] = 0x17;   // VALUE_STRING arg=0
            ext[svOff + 2] = 99;     // string idx 越界
            put32(ext, 32, ext.length);
            put32(ext, 104, (int) DexTools.u32(ext, 104) + 8);
            put32(ext, classDefsOff + 28, svOff);
            DexTools.fixChecksums(ext);
            String e2 = DexTools.validateError(ext);
            assertTrue(e2 != null && e2.contains("static_values"),
                    "static_values 索引越界未抓出: " + e2);
            // code_item: 用带 method_ids 的夹具（minimalDex 无 method，
            // 会先报 method index 越界，测不到 code_item 深查）
            byte[] base2 = dexWithRefs();
            int classDefsOff2 = 168; // dexWithRefs 布局
            byte[] ext2 = java.util.Arrays.copyOf(base2, base2.length + 64);
            int cdOff = base2.length;
            // class_data: static=0 instance=0 direct=1 virtual=0,
            // method diff=0 flags=1 code_off=cdOff+8
            ext2[cdOff] = 0; ext2[cdOff + 1] = 0;
            ext2[cdOff + 2] = 1; ext2[cdOff + 3] = 0;
            ext2[cdOff + 4] = 0; ext2[cdOff + 5] = 1;
            int codeOff = cdOff + 16;
            // code_off 以 uleb128 编码（夹具偏移 >127，须多字节）
            int v = codeOff, p2 = cdOff + 6;
            while (true) {
                int b = v & 0x7f; v >>>= 7;
                if (v == 0) { ext2[p2++] = (byte) b; break; }
                ext2[p2++] = (byte) (b | 0x80);
            }
            put32(ext2, codeOff + 12, 0x00ffffff); // insns_size
            put32(ext2, 32, ext2.length);
            put32(ext2, 104, (int) DexTools.u32(ext2, 104) + 64);
            put32(ext2, classDefsOff2 + 24, cdOff);
            DexTools.fixChecksums(ext2);
            String e3 = DexTools.validateError(ext2);
            assertTrue(e3 != null && e3.contains("code_item"),
                    "code_item insns 越界未抓出: " + e3);
            // 未改动的夹具仍有效（深查不误杀）
            assertTrue(DexTools.validateError(base) == null,
                    "深查误杀正常 dex: " + DexTools.validateError(base));
        });

        test("v2.8.5 P0 整体替换/安全改名：残留清除、保留快照、失败可恢复", () -> {
            File tmp = Files.createTempDirectory("v285-swap").toFile();
            try {
                File dir = new File(tmp, "ws"); dir.mkdirs();
                Files.write(new File(dir, "old.dex").toPath(), new byte[]{1});
                Files.write(new File(dir, "keep.txt").toPath(), new byte[]{2});
                new File(dir, ".snapshots/s1").mkdirs();
                Files.write(new File(dir, ".snapshots/s1/meta").toPath(), new byte[]{3});
                File staging = new File(tmp, "staging"); staging.mkdirs();
                Files.write(new File(staging, "classes.dex").toPath(), new byte[]{9});
                Packer.swapDirPreserving(staging, dir,
                        new String[]{".snapshots", "out"});
                assertTrue(!new File(dir, "old.dex").exists()
                        && !new File(dir, "keep.txt").exists(),
                        "旧残留文件未清除");
                assertTrue(new File(dir, "classes.dex").isFile()
                        && new File(dir, ".snapshots/s1/meta").isFile(),
                        "新内容/保留快照缺失");
                // rename 覆盖已有目标：成功换入，源消失
                File src = new File(tmp, "src.txt");
                File dst = new File(tmp, "dst.txt");
                Files.write(src.toPath(), "new".getBytes("UTF-8"));
                Files.write(dst.toPath(), "old".getBytes("UTF-8"));
                Packer.moveReplace(src, dst);
                assertTrue(!src.exists() && "new".equals(new String(
                        Files.readAllBytes(dst.toPath()), "UTF-8")),
                        "moveReplace 覆盖失败");
                // 失败不先删目标：源不存在时目标原样
                try {
                    Packer.copyReplace(new File(tmp, "nope"), dst);
                    throw new AssertionError("源不存在应抛错");
                } catch (Exception expected) {}
                assertTrue("new".equals(new String(
                        Files.readAllBytes(dst.toPath()), "UTF-8")),
                        "失败后目标被删/改");
                // 目录整体覆盖
                File srcDir = new File(tmp, "srcdir"); srcDir.mkdirs();
                Files.write(new File(srcDir, "a.txt").toPath(), new byte[]{1});
                File dstDir = new File(tmp, "dstdir"); dstDir.mkdirs();
                Files.write(new File(dstDir, "b.txt").toPath(), new byte[]{2});
                Packer.moveReplace(srcDir, dstDir);
                assertTrue(new File(dstDir, "a.txt").isFile()
                        && !new File(dstDir, "b.txt").exists()
                        && !srcDir.exists(), "目录 moveReplace 失败");
            } finally { deleteTree(tmp); }
        });

        test("v2.8.5 打包预检/zip：非规范 dex 拒绝、失败不留残包、不静默丢", () -> {
            File tmp = Files.createTempDirectory("v285-zip").toFile();
            try {
                File ws = new File(tmp, "ws"); ws.mkdirs();
                Files.write(new File(ws, "AndroidManifest.xml").toPath(),
                        zipEntry(fixture, "AndroidManifest.xml"));
                Files.write(new File(ws, "classes.dex").toPath(), minimalDex());
                assertTrue("OK".equals(Packer.precheck(ws)),
                        "正常工作区预检应过: " + Packer.precheck(ws));
                Files.write(new File(ws, "foo.dex").toPath(), minimalDex());
                assertTrue(Packer.precheck(ws).contains("foo.dex"),
                        "foo.dex 未拒绝: " + Packer.precheck(ws));
                new File(ws, "foo.dex").delete();
                Files.write(new File(ws, "classes3.dex").toPath(), minimalDex());
                assertTrue(Packer.precheck(ws).contains("不连续"),
                        "classes3 缺 classes2 未拒绝: " + Packer.precheck(ws));
                new File(ws, "classes3.dex").delete();
                // 空目录 + assets/*.tmp 进包，排除项进清单
                new File(ws, "assets/empty").mkdirs();
                Files.write(new File(ws, "assets/x.tmp").toPath(), new byte[]{1});
                new File(ws, ".snapshots").mkdirs();
                File out = new File(tmp, "out.apk");
                Packer.ZipResult zr = Packer.zipWorkspaceReport(ws, out);
                ZipFile zf = new ZipFile(out);
                assertTrue(zf.getEntry("assets/empty/") != null, "空目录被丢");
                assertTrue(zf.getEntry("assets/x.tmp") != null, "assets/*.tmp 被丢");
                zf.close();
                assertTrue(zr.skippedExcluded.contains(".snapshots"),
                        "排除项未进清单: " + zr.skippedExcluded);
                // zip 失败不留残包：符号链接严格模式抛错且 out 不存在
                try {
                    Files.createSymbolicLink(new File(ws, "link.txt").toPath(),
                            new File(ws, "classes.dex").toPath());
                    File out2 = new File(tmp, "out2.apk");
                    try {
                        Packer.zipWorkspace(ws, out2);
                        throw new AssertionError("含链接应抛错");
                    } catch (Exception expected) {}
                    assertTrue(!out2.exists(), "zip 失败留残包");
                } catch (UnsupportedOperationException ignored) {}
            } finally { deleteTree(tmp); }
        });

        test("v2.8.5 快照：权限记录/单文件回滚新增目录/begin失败不清别人", () -> {
            File tmp = Files.createTempDirectory("v285-snap").toFile();
            try {
                File ws = new File(tmp, "ws"); ws.mkdirs();
                File f = new File(ws, "a.sh");
                Files.write(f.toPath(), "echo hi\n".getBytes("UTF-8"));
                Snapshot.applyMode(f, 0755);
                String id = Snapshot.begin(ws, "t");
                Snapshot.captureBefore(ws, id, f);
                Snapshot.applyMode(f, 0644);
                Files.write(f.toPath(), "echo bye\n".getBytes("UTF-8"));
                String r = Snapshot.rollbackFile(ws, id, "a.sh");
                assertTrue(r.startsWith("OK"), "回滚失败: " + r);
                assertTrue(Snapshot.posixMode(f) == 0755,
                        "权限未恢复: " + Integer.toOctalString(Snapshot.posixMode(f)));
                // 新增非空目录单文件回滚整树删
                File nd = new File(ws, "newdir/sub"); nd.mkdirs();
                Files.write(new File(nd, "x.txt").toPath(), new byte[]{1});
                String r2 = Snapshot.rollbackFile(ws, id, "newdir");
                assertTrue(r2.startsWith("OK") && !new File(ws, "newdir").exists(),
                        "新增目录回滚不一致: " + r2);
                // begin 失败不清别人 active
                Snapshot.ActiveRegistry reg = new Snapshot.ActiveRegistry();
                long t1 = reg.beginTicket();
                assertTrue(reg.set(ws.getPath(), id, "owner1", t1), "登记失败");
                long t2 = reg.beginTicket();
                assertTrue(!reg.clearIfTicketNotNewer(t2),
                        "begin 失败清了别人的 active");
                assertTrue(!reg.current().isEmpty(), "active 被误清");
            } finally { deleteTree(tmp); }
        });

        test("v2.8.5 Verify：EOCD假签名/缺arsc/多余权限组件/quote代理", () -> {
            File tmp = Files.createTempDirectory("v285-verify").toFile();
            try {
                // 注释里埋假 EOCD 的 zip：真 EOCD 在注释之后
                File zip = new File(tmp, "a.zip");
                java.util.zip.ZipOutputStream zos = new java.util.zip.ZipOutputStream(
                        new FileOutputStream(zip));
                zos.putNextEntry(new ZipEntry("resources.arsc"));
                zos.write(new byte[]{1, 2, 3, 4});
                zos.closeEntry();
                byte[] fake = new byte[22];
                fake[0] = 0x50; fake[1] = 0x4b; fake[2] = 0x05; fake[3] = 0x06;
                zos.setComment(new String(fake, "ISO-8859-1"));
                zos.close();
                Verify.Alignment al = Verify.zipAlignment(zip);
                assertTrue(al.checkedArsc == 1,
                        "假 EOCD 干扰真目录解析: " + al.problems);
                // 无 arsc 不报已检
                File zip2 = new File(tmp, "b.zip");
                java.util.zip.ZipOutputStream z2 = new java.util.zip.ZipOutputStream(
                        new FileOutputStream(zip2));
                z2.putNextEntry(new ZipEntry("classes.dex"));
                z2.write(new byte[]{1});
                z2.closeEntry(); z2.close();
                Verify.Alignment al2 = Verify.zipAlignment(zip2);
                assertTrue(!al2.unchecked.isEmpty()
                        && al2.unchecked.toString().contains("arsc"),
                        "缺 arsc 冒充已检");
                // 多余权限/组件
                Axml.Info expected = new Axml.Info();
                expected.pkg = "com.x";
                expected.permissions.add("android.permission.INTERNET");
                Verify.SystemManifest sys = new Verify.SystemManifest();
                sys.pkg = "com.x";
                sys.permissions.add("android.permission.INTERNET");
                sys.permissions.add("android.permission.CAMERA");
                sys.exported.put("activity:com.x.Extra", Boolean.TRUE);
                java.util.List<String> probs =
                        Verify.systemManifestProblems(sys, expected, null);
                assertTrue(probs.toString().contains("多出权限")
                        && probs.toString().contains("多出组件"),
                        "多余项未报: " + probs);
                String q = Verify.quote("a\ud800b");
                assertTrue(q.contains("\\ud800"), "孤代理未转义: " + q);
            } finally { deleteTree(tmp); }
        });

        test("v2.8.5 Dex/AXML：四字节MUTF8/注解arg/标识符注解引用/权限名", () -> {
            try {
                DexTools.decodeMutf8(new byte[]{(byte) 0xf0, (byte) 0x9f,
                        (byte) 0x98, (byte) 0x80, 0}, 0);
                throw new AssertionError("四字节 MUTF-8 应拒绝");
            } catch (IllegalArgumentException expected) {}
            // 注解元素名/字符串值标识符引用
            byte[] base = dexWithRefs();
            int classDefsOff = 168;
            byte[] ext = java.util.Arrays.copyOf(base, base.length + 64);
            int annDir = base.length;
            int annSet = annDir + 16;
            int annItem = annSet + 8;
            put32(ext, annDir, annSet);
            put32(ext, annSet, 1);
            put32(ext, annSet + 4, annItem);
            ext[annItem] = 0;                 // visibility
            ext[annItem + 1] = 0;             // type_idx 0
            ext[annItem + 2] = 1;             // size 1
            ext[annItem + 3] = 4;             // name_idx "main"
            ext[annItem + 4] = 0x17;          // VALUE_STRING
            ext[annItem + 5] = 3;             // string idx hello...
            put32(ext, 32, ext.length);
            put32(ext, 104, (int) DexTools.u32(ext, 104) + 64);
            put32(ext, classDefsOff + 20, annDir);
            DexTools.fixChecksums(ext);
            assertTrue(DexTools.identifierUses(ext, "main").toString()
                    .contains("annotation element"),
                    "注解元素名漏检: " + DexTools.identifierUses(ext, "main"));
            assertTrue(DexTools.identifierUses(ext, "hello substring world")
                    .toString().contains("annotation string"),
                    "注解字符串值漏检");
            // encoded arg 超限：VALUE_BYTE arg=1
            byte[] ext2 = java.util.Arrays.copyOf(base, base.length + 8);
            int svOff = base.length;
            ext2[svOff] = 1;
            ext2[svOff + 1] = 0x20;           // byte, arg=1 非法
            ext2[svOff + 2] = 0;
            put32(ext2, 32, ext2.length);
            put32(ext2, 104, (int) DexTools.u32(ext2, 104) + 8);
            put32(ext2, classDefsOff + 28, svOff);
            DexTools.fixChecksums(ext2);
            String e = DexTools.validateError(ext2);
            assertTrue(e != null && e.contains("arg"),
                    "注解 arg 超限未抓: " + e);
            // 权限名收紧
            Axml.Edit ed = new Axml.Edit();
            ed.addPerms = java.util.Arrays.asList("1..-x");
            try {
                Axml.edit(zipEntry(fixture, "AndroidManifest.xml"), ed);
                throw new AssertionError("非法权限名应拒绝");
            } catch (IllegalArgumentException expected) {}
        });

        test("v2.8.5 HttpGate/WsLocks：重复id拒绝/终结一次/同区同锁", () -> {
            MainActivity.HttpGate gate = new MainActivity.HttpGate();
            Object t1 = gate.register("a");
            assertTrue(t1 != null && gate.register("a") == null,
                    "重复 id 未拒绝");
            assertTrue(gate.claimFinish("a", t1), "首次终结应认领");
            assertTrue(!gate.claimFinish("a", t1), "双终结未拦");
            Object t2 = gate.register("a");
            assertTrue(t2 != null && !gate.claimFinish("a", t1),
                    "旧令牌误清新登记");
            MainActivity.WsLocks locks = new MainActivity.WsLocks();
            assertTrue(locks.lockFor("/ws") == locks.lockFor("/ws")
                    && locks.lockFor("/ws") != locks.lockFor("/ws2"),
                    "per-workspace 锁不统一");
        });

        System.out.println("----");
        System.out.println("step4-java: " + pass + " pass / " + fail + " fail");
        if (fail > 0) System.exit(1);
    }

    /** 带 proto/field/method/class_def 引用的最小 dex：
     *  string_ids@112(5) type_ids@132(2) proto@140 field@152
     *  method@160 class@168 data@200；变异偏移按此布局写死。 */
    static byte[] dexWithRefs() throws Exception {
        String[] strings = {"Lcom/example/Defined;",
                "Lcom/example/Referenced;", "V", "hello substring world",
                "main"};
        int header = 0x70;                 // 112
        int stringIdsOff = header;         // 112, 5*4=20
        int typeIdsOff = stringIdsOff + 20;   // 132, 2*4=8
        int protoIdsOff = typeIdsOff + 8;     // 140
        // 布局：proto=140 field=152 method=160 class=168 data=200
        int fieldIdsOff = protoIdsOff + 12;
        int methodIdsOff = fieldIdsOff + 8;
        int classDefsOff = methodIdsOff + 8;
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
        put32(dex, 56, strings.length); put32(dex, 60, stringIdsOff);
        put32(dex, 64, 2); put32(dex, 68, typeIdsOff);
        put32(dex, 72, 1); put32(dex, 76, protoIdsOff);
        put32(dex, 80, 1); put32(dex, 84, fieldIdsOff);
        put32(dex, 88, 1); put32(dex, 92, methodIdsOff);
        put32(dex, 96, 1); put32(dex, 100, classDefsOff);
        put32(dex, 104, data.size()); put32(dex, 108, dataOff);
        for (int i = 0; i < strings.length; i++)
            put32(dex, stringIdsOff + i * 4, stringDataOff[i]);
        put32(dex, typeIdsOff, 0);
        put32(dex, typeIdsOff + 4, 1);
        put32(dex, protoIdsOff, 2);        // shorty "V"
        put32(dex, protoIdsOff + 4, 0);    // return type 0
        put32(dex, protoIdsOff + 8, 0);    // no params
        // field: class u16=0 type u16=1 name u32=4
        dex[fieldIdsOff + 2] = 1;
        put32(dex, fieldIdsOff + 4, 4);
        // method: class u16=0 proto u16=0 name u32=4
        put32(dex, methodIdsOff + 4, 4);
        put32(dex, classDefsOff, 0);
        put32(dex, classDefsOff + 8, -1);
        put32(dex, classDefsOff + 16, -1);
        System.arraycopy(data.toByteArray(), 0, dex, dataOff, data.size());
        DexTools.fixChecksums(dex);
        return dex;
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

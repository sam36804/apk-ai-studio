package com.lvmancang.apkaistudio;

import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;

/** v9.1.0 Java 集成纯逻辑真跑 + Eva 三处补修 Java 同口径。 */
public class V910IntegrationTest {
    static int pass;
    static void ok(boolean c, String m) {
        if (!c) throw new AssertionError(m);
        pass++; System.out.println("PASS [v910] " + m);
    }
    static String src(String p) throws Exception {
        return new String(Files.readAllBytes(Paths.get(p)), "UTF-8");
    }
    public static void main(String[] a) throws Exception {
        ok("10.0.0".equals(Integration.VERSION), "版本 9.1.0");
        ok("10.0.0".equals(BuildLoop.VERSION), "BuildLoop 版本同步 9.1.0");
        ok(!Integration.inside("/ws/proj", "/ws/proj/../etc"),
                "补修① cwd .. 穿越归一化拒绝");
        ok(Integration.inside("/ws/proj", "/ws/proj/sub/.."),
                "补修① 区内归一化放行");
        ok("/c".equals(Integration.normPath("/a/b/../../c")), "归一化解析");
        ok(Integration.humanTask("bundleFreeRelease")
                && Integration.humanTask("bundleRelease")
                && !Integration.humanTask("bundleFreeDebug")
                && !Integration.humanTask("assembleFreeRelease"),
                "补修② flavor release bundle 人工门");
        ok(BuildLoop.buildCommand(true, "bundleFreeRelease", null, false).needHuman,
                "补修② BuildLoop 同口径人工门");
        String gradle = "android { productFlavors {\n"
                + " free { dimension \"tier\" }\n paid { dimension \"tier\" }\n"
                + " trial { dimension \"tier\" } } buildTypes { debug {} } }";
        ok(Integration.flavors(gradle).equals(Arrays.asList("free", "paid", "trial")),
                "补修③ 多 flavor 括号配对全识别");
        ok(Integration.releaseGate(0, 0, false, "PASS", "PASS", null, null,
                null, "PASS", "PASS").startsWith("BLOCKED"),
                "真机/LIVE 缺失门禁 BLOCKED 不假发布");
        ok("PASS".equals(Integration.releaseGate(0, 0, false, "PASS", "PASS",
                "PASS", "PASS", "PASS", "PASS", "PASS")), "门禁全齐 PASS");
        ok(Integration.crossCheck("VERIFIED", "UNKNOWN", 0, null, null)
                .startsWith("FAIL"), "VERIFIED 无证据 PASS 判假完成");
        ok(Integration.crossCheck("RUNNING", "PASS", 1, null, null)
                .startsWith("FAIL"), "未知操作未待恢复判 FAIL");
        ok("PASS".equals(Integration.crossCheck("VERIFIED", "PASS", 0,
                "VERIFIED", "VERIFIED")), "一致性 PASS");
        String js = src("app/web/v910.js");
        ok(js.contains("V910_VERSION='10.0.0'") && js.contains("v910ReleaseGate"),
                "JS 集成模块在源码");
        String js18 = src("app/web/v9018.js");
        ok(js18.contains("v9018NormPath") && js18.contains("bundle[A-Z]"),
                "JS 三处补修在源码");
        System.out.println("V910_PASS " + pass);
    }
}

package com.lvmancang.apkaistudio;

import java.util.ArrayList;
import java.util.List;

/** v4.4.3 第4阶段：ui_probe 类型保真 + RuntimeProbe 清洗/截断/分片。 */
public class V443JavaTest {
    static int pass = 0, fail = 0;
    interface Body { void run() throws Exception; }
    static void test(String name, Body b) {
        try { b.run(); pass++; System.out.println("PASS [v443] " + name); }
        catch (Throwable e) {
            fail++;
            System.out.println("FAIL [v443] " + name + " :: " + e);
        }
    }
    static void assertTrue(boolean c, String msg) {
        if (!c) throw new AssertionError(msg);
    }

    public static void main(String[] args) {
        test("ui_probe 配置往返不降级为 probe", () -> {
            PluginConfig.Plugin p = new PluginConfig.Plugin();
            p.id = "ui1"; p.type = PluginConfig.TYPE_UI_PROBE;
            p.name = "运行时探针"; p.target = "com.example.app";
            List<PluginConfig.Plugin> one = new ArrayList<PluginConfig.Plugin>();
            one.add(p);
            List<PluginConfig.Plugin> back =
                    PluginConfig.parse(PluginConfig.serialize(one));
            assertTrue(back.size() == 1
                    && PluginConfig.TYPE_UI_PROBE.equals(back.get(0).type),
                    "type 保真");
            assertTrue(PluginConfig.isCurrent(back, p), "身份门控认 ui_probe");
        });
        test("控件树清洗限长与截断明示", () -> {
            List<RuntimeProbe.Node> nodes = new ArrayList<RuntimeProbe.Node>();
            RuntimeProbe.Node n = new RuntimeProbe.Node();
            n.depth = 1; n.cls = "android.widget.TextView";
            n.idName = "title"; n.left = 0; n.top = 10;
            n.right = 100; n.bottom = 50; n.clickable = true;
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 80; i++) sb.append('x');
            n.text = "a\nb\t" + sb.toString();
            nodes.add(n);
            String out = RuntimeProbe.formatTree(nodes, 999);
            assertTrue(out.contains("shown=1 totalSeen=999 truncated=1"),
                    "截断明示");
            assertTrue(out.contains("id=title") && out.contains("clickable"),
                    "id/clickable");
            assertTrue(!out.contains("\nb\t"), "控制符清洗");
            assertTrue(out.contains("…"), "文本限长省略号");
        });
        test("性能快照与日志分片", () -> {
            String perf = RuntimeProbe.formatPerf(
                    50L * 1048576L, 200L * 1048576L, 12, 3456L);
            assertTrue(perf.contains("heapUsedMB=50")
                    && perf.contains("heapPct=25")
                    && perf.contains("threads=12"), perf);
            assertTrue(RuntimeProbe.formatPerf(-1, 0, -3, -9)
                    .contains("heapPct=0"), "负数钳制不除零");
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 8000; i++) sb.append('y');
            List<String> parts = RuntimeProbe.chunk(sb.toString(), 3500);
            assertTrue(parts.size() == 3, "8000/3500=3 片");
            int sum = 0;
            for (String s : parts) sum += s.length();
            assertTrue(sum == 8000, "分片不丢字");
        });
        System.out.println("V443JavaTest pass=" + pass + " fail=" + fail);
        if (fail > 0) System.exit(1);
    }
}

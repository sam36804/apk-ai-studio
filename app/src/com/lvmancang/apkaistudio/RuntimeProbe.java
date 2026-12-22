package com.lvmancang.apkaistudio;

import java.util.List;

/**
 * 运行时探针纯逻辑（无 Android 依赖，桌面可测，v4.4.3 第4阶段）。
 * HookEntry 在目标进程 Activity.onResume 后采集控件树与性能快照，
 * 本类只负责清洗/限长/格式化，保证日志可读且不刷爆 logcat：
 * 节点数与深度由采集端封顶，文本截断并去控制符，截断必须明示。
 * 只读：不改目标数据、不加悬浮窗、不截图（截图需 MediaProjection
 * 授权，本版明示未做，不冒充）。
 */
public final class RuntimeProbe {
    public static final int MAX_NODES = 300;
    public static final int MAX_DEPTH = 12;
    public static final int MAX_TEXT = 40;

    private RuntimeProbe() {}

    public static final class Node {
        public int depth;
        public String cls = "";
        public String idName = "";
        public String text = "";
        public String desc = "";
        public int left, top, right, bottom;
        public boolean visible = true;
        public boolean clickable = false;
        public int childCount = 0;
    }

    /** 清洗单行文本：去控制符、压空白、限长（超限加省略号明示）。 */
    public static String clean(String s, int max) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 0x20 || c == 0x7f) c = ' ';
            sb.append(c);
        }
        String t = sb.toString().replaceAll("\\s+", " ").trim();
        if (max > 0 && t.length() > max)
            t = t.substring(0, max) + "…";
        return t;
    }

    /** 控件树格式化：一行一节点，缩进表深度；total>shown 明示截断。 */
    public static String formatTree(List<Node> nodes, int totalSeen) {
        StringBuilder sb = new StringBuilder();
        int shown = nodes == null ? 0 : nodes.size();
        sb.append("ui_tree shown=").append(shown)
          .append(" totalSeen=").append(Math.max(totalSeen, shown));
        if (totalSeen > shown)
            sb.append(" truncated=1");
        sb.append('\n');
        if (nodes != null) {
            for (Node n : nodes) {
                for (int i = 0; i < n.depth && i < MAX_DEPTH; i++)
                    sb.append("  ");
                sb.append(clean(n.cls, 80));
                if (!clean(n.idName, 60).isEmpty())
                    sb.append(" id=").append(clean(n.idName, 60));
                sb.append(" [").append(n.left).append(',').append(n.top)
                  .append('-').append(n.right).append(',').append(n.bottom)
                  .append(']');
                if (!n.visible) sb.append(" gone/invisible");
                if (n.clickable) sb.append(" clickable");
                if (n.childCount > 0)
                    sb.append(" children=").append(n.childCount);
                String t = clean(n.text, MAX_TEXT);
                if (!t.isEmpty()) sb.append(" text=\"").append(t).append('"');
                String d = clean(n.desc, MAX_TEXT);
                if (!d.isEmpty()) sb.append(" desc=\"").append(d).append('"');
                sb.append('\n');
            }
        }
        return sb.toString();
    }

    /** 性能快照一行：堆已用/上限、线程数、进程存活毫秒。负数按 0。 */
    public static String formatPerf(long heapUsed, long heapMax,
            int threads, long uptimeMs) {
        long used = Math.max(0L, heapUsed);
        long max = Math.max(0L, heapMax);
        long pct = max > 0 ? used * 100L / max : 0L;
        return "perf heapUsedMB=" + (used / 1048576L)
                + " heapMaxMB=" + (max / 1048576L)
                + " heapPct=" + pct
                + " threads=" + Math.max(0, threads)
                + " uptimeMs=" + Math.max(0L, uptimeMs);
    }

    /** 日志分片：按 maxChars 切，返回片数由调用方标注 part=i/n。 */
    public static java.util.List<String> chunk(String s, int maxChars) {
        java.util.List<String> out = new java.util.ArrayList<String>();
        if (s == null || s.isEmpty()) { out.add(""); return out; }
        int cap = Math.max(200, maxChars);
        for (int i = 0; i < s.length(); i += cap)
            out.add(s.substring(i, Math.min(s.length(), i + cap)));
        return out;
    }
}

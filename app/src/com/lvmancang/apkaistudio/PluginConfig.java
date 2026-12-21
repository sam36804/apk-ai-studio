package com.lvmancang.apkaistudio;

import java.util.ArrayList;
import java.util.List;

/**
 * LSPosed 插件配置（纯逻辑，无 Android 依赖，桌面可测）。
 *
 * 存储格式：一行一个插件，字段以 tab 分隔并转义（\\ \t \n \r）：
 *   id \t enabled(1/0) \t targetPkg(空=所有已勾作用域) \t type \t name \t cls \t method
 * type: probe（BRIDGE_OK 探针）/ method_log（指定类方法调用打日志）
 *
 * 配置存工坊私有目录文件 + SharedPreferences 双写：目标进程主通道
 * XSharedPreferences（包可见性下 ContentProvider 查询在 targetSdk>=30
 * 的应用里返回 null，插件不生效），Provider 只读导出作兜底。
 */
public final class PluginConfig {
    public static final String TYPE_PROBE = "probe";
    public static final String TYPE_METHOD_LOG = "method_log";
    public static final String DEFAULT_ID = "bridge_ok_probe";
    /** XSharedPreferences 通道（v3.1.3 主通道）：工坊以
     *  MODE_WORLD_READABLE 写此 prefs，目标进程经 XSharedPreferences
     *  读取，不受 Android 11 包可见性限制。Provider 仅作兜底。 */
    public static final String PREFS_NAME = "lsposed_plugins";
    public static final String PREFS_KEY = "config_text";

    public static final class Plugin {
        public String id = "", target = "", type = TYPE_PROBE;
        public String name = "", cls = "", method = "";
        public boolean enabled = true;
        /** 是否对该包生效：启用且（目标为空=所有作用域，或与包名相等） */
        public boolean appliesTo(String pkg) {
            return enabled && pkg != null
                    && (target.isEmpty() || target.equals(pkg));
        }
    }

    /**
     * 首次无配置时工坊插件页展示的默认：一个启用的 BRIDGE_OK 探针
     * （所有作用域）。仅供界面展示，用户保存一次后才落盘生效；
     * HookEntry 读不到配置时绝不回退到此默认（fail-closed，
     * 防已禁用插件因配置缺失/损坏复活）。
     */
    public static String defaultText() {
        Plugin p = new Plugin();
        p.id = DEFAULT_ID;
        p.name = "BRIDGE_OK 探针";
        p.enabled = true;
        List<Plugin> one = new ArrayList<Plugin>();
        one.add(p);
        return serialize(one);
    }

    public static List<Plugin> parse(String text) {
        List<Plugin> out = new ArrayList<Plugin>();
        if (text == null) return out;
        for (String line : text.split("\n")) {
            if (line.trim().isEmpty()) continue;
            List<String> f = splitEscaped(line);
            if (f.size() < 4) continue;
            Plugin p = new Plugin();
            p.id = f.get(0).trim();
            if (p.id.isEmpty()) continue;
            p.enabled = "1".equals(f.get(1).trim());
            p.target = f.get(2).trim();
            p.type = TYPE_METHOD_LOG.equals(f.get(3).trim())
                    ? TYPE_METHOD_LOG : TYPE_PROBE;
            if (f.size() > 4) p.name = f.get(4);
            if (f.size() > 5) p.cls = f.get(5).trim();
            if (f.size() > 6) p.method = f.get(6).trim();
            out.add(p);
        }
        return out;
    }

    public static String serialize(List<Plugin> plugins) {
        StringBuilder sb = new StringBuilder();
        for (Plugin p : plugins) {
            sb.append(esc(p.id)).append('\t')
              .append(p.enabled ? "1" : "0").append('\t')
              .append(esc(p.target)).append('\t')
              .append(esc(p.type)).append('\t')
              .append(esc(p.name)).append('\t')
              .append(esc(p.cls)).append('\t')
              .append(esc(p.method)).append('\n');
        }
        return sb.toString();
    }

    /** 对某包生效的插件子集 */
    public static List<Plugin> applicable(List<Plugin> all, String pkg) {
        List<Plugin> out = new ArrayList<Plugin>();
        for (Plugin p : all) if (p.appliesTo(pkg)) out.add(p);
        return out;
    }

    static String esc(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\t", "\\t")
                .replace("\n", "\\n").replace("\r", "\\r");
    }

    static List<String> splitEscaped(String line) {
        List<String> out = new ArrayList<String>();
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '\\' && i + 1 < line.length()) {
                char n = line.charAt(++i);
                cur.append(n == 't' ? '\t' : n == 'n' ? '\n'
                        : n == 'r' ? '\r' : n);
            } else if (c == '\t') {
                out.add(cur.toString());
                cur.setLength(0);
            } else cur.append(c);
        }
        out.add(cur.toString());
        return out;
    }
}

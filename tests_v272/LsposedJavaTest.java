package com.lvmancang.apkaistudio;

import java.util.List;

/** LSPosed 合一：PluginConfig 纯逻辑桌面测试 */
public class LsposedJavaTest {
    static int pass = 0, fail = 0;
    static void check(String name, boolean ok) {
        if (ok) { pass++; System.out.println("PASS [lsposed] " + name); }
        else { fail++; System.out.println("FAIL [lsposed] " + name); }
    }
    public static void main(String[] args) {
        List<PluginConfig.Plugin> def =
                PluginConfig.parse(PluginConfig.defaultText());
        check("默认探针一个且启用", def.size() == 1 && def.get(0).enabled
                && PluginConfig.TYPE_PROBE.equals(def.get(0).type));
        check("默认探针对任意作用域生效",
                def.get(0).appliesTo("tech.pingx.watchface"));
        String text = "a\t1\ttech.pingx.watchface\tprobe\t探针\\t名\t\t\n"
                + "b\t0\t\tprobe\t停用\t\t\n"
                + "c\t1\tcom.other\tmethod_log\t日志\tcom.x.Main\tonCreate\n"
                + "坏行\n";
        List<PluginConfig.Plugin> list = PluginConfig.parse(text);
        check("解析三条+坏行跳过", list.size() == 3);
        check("转义往返", "探针\t名".equals(list.get(0).name)
                && PluginConfig.parse(PluginConfig.serialize(list))
                        .get(0).name.equals("探针\t名"));
        check("目标匹配精确", PluginConfig.applicable(list,
                "tech.pingx.watchface").size() == 1);
        check("停用不生效", PluginConfig.applicable(list, "com.any")
                .isEmpty());
        check("method_log 字段", "com.x.Main".equals(list.get(2).cls)
                && "onCreate".equals(list.get(2).method));
        System.out.println("----\nlsposed-java: " + pass + " pass / "
                + fail + " fail");
        if (fail > 0) System.exit(1);
    }
}

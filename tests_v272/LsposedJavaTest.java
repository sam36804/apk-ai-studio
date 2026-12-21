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
        // ---- v3.7.1 首次落盘 + 序号双通道取新 ----
        String first = PluginConfig.firstPersistText(null, null);
        check("首次无文件落盘默认探针且启用",
                first != null && PluginConfig.parse(first).size() == 1
                        && PluginConfig.parse(first).get(0).enabled
                        && PluginConfig.seqOf(first) == 1);
        check("文件已存在不覆盖落盘",
                PluginConfig.firstPersistText(
                        "x\t0\t\tprobe\t已关\t\t\n", null) == null);
        check("空文件(删光插件)不复活默认探针",
                PluginConfig.firstPersistText("", null) == null);
        String stalePrefs = PluginConfig.withSeq(
                "p1\t1\t\tprobe\t探针\t\t\n", 3);
        String firstOverStale = PluginConfig.firstPersistText(null, stalePrefs);
        check("首次落盘序号盖过旧 prefs 残留",
                PluginConfig.seqOf(firstOverStale) == 4);
        check("序号往返+旧配置序号0",
                PluginConfig.seqOf(PluginConfig.withSeq(text, 7)) == 7
                        && PluginConfig.seqOf(text) == 0
                        && PluginConfig.parse(
                                PluginConfig.withSeq(text, 7)).size() == 3);
        check("nextSeq 取两边最大值+1",
                PluginConfig.nextSeq(PluginConfig.withSeq(text, 5),
                        PluginConfig.withSeq(text, 9)) == 10
                        && PluginConfig.nextSeq(null, null) == 1);
        // 同步失败场景：prefs 旧序号仍启用，文件新序号已关闭 -> 取文件
        String prefsOldOn = PluginConfig.withSeq(
                "p1\t1\t\tprobe\t探针\t\t\n", 2);
        String fileNewOff = PluginConfig.withSeq(
                "p1\t0\t\tprobe\t探针\t\t\n", 3);
        String chosen = PluginConfig.chooseConfig(prefsOldOn, fileNewOff, true);
        check("prefs 过期取文件新配置(关掉的不复活)",
                chosen == fileNewOff
                        && !PluginConfig.parse(chosen).get(0).enabled);
        check("prefs 更新时取 prefs",
                PluginConfig.chooseConfig(fileNewOff, prefsOldOn, true)
                        == fileNewOff);
        check("同序号以文件为准",
                PluginConfig.chooseConfig(
                        PluginConfig.withSeq("p1\t1\t\tprobe\t旧\t\t\n", 4),
                        PluginConfig.withSeq("p1\t0\t\tprobe\t新\t\t\n", 4),
                        true).contains("新"));
        check("旧版双0序号以文件为准(纠正旧同步失败残留)",
                PluginConfig.chooseConfig(
                        "p1\t1\t\tprobe\t旧启用\t\t\n",
                        "p1\t0\t\tprobe\t新关闭\t\t\n", true)
                        .contains("新关闭"));
        check("文件确认不存在 fail-closed 不拿 prefs 复活",
                PluginConfig.chooseConfig(prefsOldOn, null, true) == null);
        check("Provider 不可达退回 prefs(主通道)",
                PluginConfig.chooseConfig(prefsOldOn, null, false)
                        == prefsOldOn);
        check("两路皆无 fail-closed",
                PluginConfig.chooseConfig(null, null, false) == null
                        && PluginConfig.chooseConfig(null, null, true) == null);
        check("空配置(删光)序号文本解析为空",
                PluginConfig.parse(PluginConfig.withSeq("", 6)).isEmpty()
                        && PluginConfig.seqOf(
                                PluginConfig.withSeq("", 6)) == 6);
        // ---- v3.8.2 双通道修复方向 ----
        check("reconcile 两边一致不修",
                PluginConfig.reconcileAction(fileNewOff, fileNewOff) == 0);
        check("reconcile 文件较新同步到 prefs",
                PluginConfig.reconcileAction(prefsOldOn, fileNewOff) == 1);
        check("reconcile prefs 较新写回文件(不拿旧文件覆盖)",
                PluginConfig.reconcileAction(fileNewOff, prefsOldOn) == 2);
        check("reconcile prefs 缺失按文件修复",
                PluginConfig.reconcileAction(null, fileNewOff) == 1);
        // ---- v3.9.1 toast 插件 + 同步判定 ----
        String toastText = "t1\t1\tio.github.hypercar\ttoast\t屏幕提示\t\t\t注入成功\n"
                + "t2\t1\t\ttoast\t默认\t\t\t\n";
        List<PluginConfig.Plugin> toasts = PluginConfig.parse(toastText);
        check("v391 toast 类型解析", toasts.size() == 2
                && PluginConfig.TYPE_TOAST.equals(toasts.get(0).type)
                && "注入成功".equals(toasts.get(0).text));
        check("v391 toast 文字往返+默认",
                "注入成功".equals(PluginConfig.parse(
                        PluginConfig.serialize(toasts)).get(0).text)
                && "注入成功".equals(PluginConfig.toastText(toasts.get(1))));
        check("v391 旧配置无 text 字段兼容",
                PluginConfig.parse(text).size() == 3);
        check("v391 同步判定 ok/file_only/partial/failed",
                "ok".equals(PluginConfig.syncVerdict(true,true,true,true))
                && "file_only".equals(PluginConfig.syncVerdict(true,false,false,true))
                && "partial".equals(PluginConfig.syncVerdict(true,true,false,true))
                && "failed".equals(PluginConfig.syncVerdict(false,true,true,true)));
        System.out.println("----\nlsposed-java: " + pass + " pass / "
                + fail + " fail");
        if (fail > 0) System.exit(1);
    }
}

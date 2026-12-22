package com.lvmancang.apkaistudio;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** 安装计划纯逻辑（桌面可测，v4.4.23 P2-2）：输出 split 扫描、
 *  install-multiple 命令拼装、临时目录清理结果文案、探活窗口说明。
 *  Android 侧执行（pm/Session/探活）在 MainActivity，本类只做
 *  文件枚举与文案，不冒充已安装/已探活。 */
public final class InstallPlan {
    private InstallPlan() {}

    /** 探活最短观察（毫秒）：新 pid 出现也要等满，防刚起就崩误判存活。
     *  v4.4.24 并入 Sam v4.4.23：3 秒 -> 4 秒。 */
    public static final long PROBE_MIN_ALIVE_MS = 4000L;
    /** 探活最长等待（毫秒）：慢启动/延迟出现 pid 的上限，8 秒 -> 15 秒。 */
    public static final long PROBE_MAX_WAIT_MS = 15000L;

    /** 探活窗口说明：结果里必须标注，窗口后问题不在本次探活范围。
     *  口径如实：存活确认在至少 4 秒时即可返回，15 秒是慢启动等
     *  pid 的上限，不是每个应用都观察满 15 秒。 */
    public static final String PROBE_WINDOW_NOTE =
            "探活窗口：启动后至少观察 4 秒确认新 pid 存活（慢启动"
            + "最长等 15 秒）+ 该窗口 logcat 无新崩溃段（FATAL/"
            + "native 信号/ANR）；存活确认之后才出现的 ANR、原生"
            + "崩溃、资源加载错误不在本次探活范围（二次探活可把"
            + "窗口延到首次后约 10 秒再查一次，仍不覆盖更晚的问题）";

    /** 二次探活与首次探活的间隔（毫秒）。 */
    public static final long SECOND_PROBE_DELAY_MS = 10000L;

    private static boolean isApkFile(File f) {
        return f != null && f.isFile()
                && f.getName().toLowerCase(Locale.US).endsWith(".apk");
    }

    private static String canon(File f) {
        try { return f.getCanonicalPath(); }
        catch (Exception e) { return f.getAbsolutePath(); }
    }

    /**
     * 扫描与 base 一起安装的输出 split APK：
     *  - base 同目录下 split*.apk（输出目录里明确命名的 split）；
     *  - base 同目录 _splits/*.apk（打包输出的 split 目录）；
     *  - base 上级目录 _splits/*.apk（工作区 out/base.apk 时的
     *    ws/_splits/*.apk；该目录通常是解包子目录，只有直接放
     *    .apk 文件才算，不递归进解包子目录）。
     * 不扫描同目录其它 .apk（输出目录常有多个历史构建，误装旧包
     * 比漏装 split 更危险）。结果按文件名排序、按 canonical 路径
     * 去重、不含 base 本身。包名/versionCode 一致性由调用方用
     * PackageManager 核对，不一致明确拒绝不静默跳过。
     */
    public static List<File> scanOutputSplits(File baseApk) {
        List<File> out = new ArrayList<File>();
        if (baseApk == null) return out;
        File parent = baseApk.getAbsoluteFile().getParentFile();
        if (parent == null) return out;
        Set<String> seen = new LinkedHashSet<String>();
        seen.add(canon(baseApk));
        List<File> dirs = new ArrayList<File>();
        dirs.add(parent);
        dirs.add(new File(parent, "_splits"));
        File grand = parent.getParentFile();
        if (grand != null) dirs.add(new File(grand, "_splits"));
        for (int di = 0; di < dirs.size(); di++) {
            File dir = dirs.get(di);
            File[] kids = dir.listFiles();
            if (kids == null) continue;
            Arrays.sort(kids, new Comparator<File>() {
                public int compare(File a, File b) {
                    return a.getName().compareTo(b.getName());
                }
            });
            for (File f : kids) {
                if (!isApkFile(f)) continue;
                // 同目录只认 split*.apk；_splits 目录内 .apk 全认
                if (di == 0 && !f.getName().toLowerCase(Locale.US)
                        .startsWith("split")) continue;
                if (seen.add(canon(f))) out.add(f);
            }
        }
        return out;
    }

    /** pm 安装命令：单个文件 install，多个 install-multiple。
     *  stagedPaths 为已暂存到设备临时目录的绝对路径（无空格，
     *  由调用方生成），base 必须在第一位。 */
    public static String pmInstallCommand(List<String> stagedPaths) {
        StringBuilder sb = new StringBuilder(
                stagedPaths.size() > 1
                        ? "pm install-multiple -r -d"
                        : "pm install -r -d");
        for (String p : stagedPaths) sb.append(' ').append(p);
        return sb.toString();
    }

    /** 临时目录清理失败文案：列残留路径，不假装已清理。 */
    public static String cleanupFailureNote(String tmpDir, String detail) {
        return "安装临时目录清理失败，残留路径: " + tmpDir
                + "（可手工 rm -rf 删除）"
                + (detail == null || detail.isEmpty()
                        ? "" : "；清理输出: " + detail);
    }
}

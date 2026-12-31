package com.lvmancang.apkaistudio;

import android.content.pm.PackageInfo;
import java.security.MessageDigest;

/** 安装/更新参数校验与错误解释（安装器组件判定、包名、签名/版本、
 * 更新域名白名单）。自 MainActivity 逐字抽出，行为不变；保留同名委托。 */
final class InstallController {
    private InstallController() {}

    static String installErrorExplain(String out) {
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("INSTALL_FAILED_[A-Z_]+").matcher(out == null ? "" : out);
        if (!m.find()) {
            if (out != null && out.contains("signatures do not match"))
                return "签名冲突：测试签名与已装版不同。可先卸载原版再装（uninstall_first=true），注意卸载会清应用数据。";
            return "";
        }
        String code = m.group();
        String zh;
        if (code.equals("INSTALL_FAILED_UPDATE_INCOMPATIBLE"))
            zh = "签名冲突：与已装版签名不同。可先卸载原版再装（uninstall_first=true），注意卸载会清应用数据。";
        else if (code.equals("INSTALL_FAILED_VERSION_DOWNGRADE"))
            zh = "版本降级：已装版本更高。提高 versionCode 或先卸载。";
        else if (code.equals("INSTALL_FAILED_INSUFFICIENT_STORAGE"))
            zh = "存储空间不足。";
        else if (code.equals("INSTALL_FAILED_INVALID_APK"))
            zh = "APK 无效：包损坏、Manifest/资源有问题或签名校验失败。";
        else if (code.equals("INSTALL_FAILED_CONFLICTING_PROVIDER"))
            zh = "Provider authority 与已装应用冲突。";
        else if (code.equals("INSTALL_FAILED_DUPLICATE_PERMISSION"))
            zh = "自定义权限与已装应用重复定义。";
        else if (code.equals("INSTALL_FAILED_NO_MATCHING_ABIS")
                || code.equals("INSTALL_FAILED_CPU_ABI_INCOMPATIBLE"))
            zh = "CPU 架构不匹配：包内 native lib 与设备 ABI 不符。";
        else if (code.equals("INSTALL_FAILED_MISSING_SHARED_LIBRARY"))
            zh = "缺少依赖的共享库。";
        else if (code.equals("INSTALL_FAILED_MISSING_SPLIT"))
            zh = "缺少 split 分包：这是 split 应用的 base 包，单独安装不了。"
                    + "先在工作区合并 split 再打包，或把 base 与 split 一起安装。";
        else if (code.equals("INSTALL_FAILED_DEXOPT"))
            zh = "dex 优化失败：dex 可能损坏或校验不通过。";
        else if (code.equals("INSTALL_FAILED_CONTAINER_ERROR"))
            zh = "容器/存储错误：检查存储与安装位置。";
        else if (code.equals("INSTALL_FAILED_INVALID_INSTALL_LOCATION"))
            zh = "安装位置无效。";
        else if (code.equals("INSTALL_FAILED_MEDIA_UNAVAILABLE"))
            zh = "存储介质不可用。";
        else if (code.equals("INSTALL_FAILED_VERIFICATION_FAILURE"))
            zh = "安装验证失败。";
        else if (code.equals("INSTALL_FAILED_PACKAGE_CHANGED"))
            zh = "安装过程中包发生变化，重试。";
        else if (code.equals("INSTALL_FAILED_UID_CHANGED"))
            zh = "UID 变化：先卸载原版再装。";
        else if (code.equals("INSTALL_FAILED_TEST_ONLY"))
            zh = "testOnly 包不能普通安装。";
        else if (code.equals("INSTALL_FAILED_USER_RESTRICTED"))
            zh = "当前用户被限制安装。";
        else if (code.equals("INSTALL_FAILED_OLDER_SDK"))
            zh = "设备系统版本低于包的 minSdk。";
        else if (code.equals("INSTALL_FAILED_NEWER_SDK"))
            zh = "设备系统版本高于包的 maxSdk。";
        else zh = "安装失败，见原始输出。";
        return code + "：" + zh;
    }

    static boolean isValidPkg(String pkg) {
        return pkg != null && pkg.matches(
                "[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)*");
    }

    static String shellQuote(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }

    static String parsePidFirstLine(String out) {
        if (out == null) return "";
        for (String line : out.split("\n", -1)) {
            String t = line.trim();
            if (t.matches("[0-9]+( [0-9]+)*"))
                return t.split(" ")[0];
        }
        return "";
    }

    static boolean updateHostOk(String host) {
        return "github.com".equals(host) || "api.github.com".equals(host)
                || "objects.githubusercontent.com".equals(host)
                || "release-assets.githubusercontent.com".equals(host);
    }

    static String certSha(PackageInfo pi) throws Exception {
        android.content.pm.Signature[] sigs = null;
        if (android.os.Build.VERSION.SDK_INT >= 28
                && pi.signingInfo != null)
            sigs = pi.signingInfo.getApkContentsSigners();
        if ((sigs == null || sigs.length == 0) && pi.signatures != null)
            sigs = pi.signatures;
        if (sigs == null || sigs.length == 0) return "";
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] d = md.digest(sigs[0].toByteArray());
        StringBuilder sb = new StringBuilder();
        for (byte b : d) sb.append(String.format("%02x", b & 0xff));
        return sb.toString();
    }

    static long versionCodeOf(PackageInfo pi) {
        return android.os.Build.VERSION.SDK_INT >= 28
                ? pi.getLongVersionCode() : pi.versionCode;
    }
    /** S2：确认 Intent 目标包是否系统包安装器（判定逻辑原在
     *  MainActivity.isSafeInstallConfirm，Intent 解包仍留那边）。 */
    static boolean isSafeInstallerPkg(String pkg) {
        if (pkg == null) return false;
        String low = pkg.toLowerCase(java.util.Locale.US);
        return low.equals("com.android.packageinstaller")
                || low.equals("com.google.android.packageinstaller")
                || low.endsWith(".packageinstaller")
                || low.contains("packageinstaller");
    }
}

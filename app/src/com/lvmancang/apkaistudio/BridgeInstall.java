package com.lvmancang.apkaistudio;

import android.app.Activity;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.util.Base64;
import android.os.Bundle;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.Iterator;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.security.MessageDigest;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import io.github.libxposed.service.XposedService;
import io.github.libxposed.service.XposedServiceHelper;


/**
 * v9.1.1 巨石拆分（纯重构，行为零变化）：自 MainActivity.Bridge 逐字搬移。
 * host 为所属 MainActivity；原内类对外部类的引用改走 host.，桥接口语义不变。
 */
public abstract class BridgeInstall extends BridgeManifestDexEdit {
    BridgeInstall(MainActivity host) { super(host); }
    String shellQuote(String s) { return InstallController.shellQuote(s); }
    boolean isValidPkg(String pkg) { return InstallController.isValidPkg(pkg); }
    /** 文本中是否含包名完整 token（com.example 不匹配 com.example2）。 */
    boolean containsPkgToken(String text, String pkg) {
        return MainActivity.containsPkgToken(text, pkg);
    }
    // 存活判断扫所有行，取第一行纯数字 pid（警告行在前也不误判/漏判）
    String parsePidFirstLine(String out) { return InstallController.parsePidFirstLine(out); }
    String pidOf(String pkg) { return pidOf(pkg, true); }
    /**
     * allowProbe=false 时不探测 su（logcat 轮询用，无 root 不阻塞）：
     * 只用已确认的 su，否则普通 sh pidof。
     */
    String pidOf(String pkg, boolean allowProbe) {
        if (!isValidPkg(pkg)) return "";
        try {
            MainActivity.CmdResult r;
            String su = allowProbe ? null : host.peekSu();
            try {
                r = allowProbe ? host.runSu("pidof " + pkg, 10000)
                        : su != null
                            ? host.runCmd(new String[]{su, "-c", "pidof " + pkg}, 10000)
                            : host.runCmd(new String[]{"sh", "-c", "pidof " + pkg}, 10000);
            } catch (Exception e) {
                r = host.runCmd(new String[]{"sh", "-c", "pidof " + pkg}, 10000);
            }
            if ((r.timeout || r.cancelled) && r.out.trim().isEmpty()) {
                try {
                    r = host.runCmd(new String[]{"sh", "-c", "pidof " + pkg}, 5000);
                } catch (Exception ignored) {}
            }
            return parsePidFirstLine(r.out);
        } catch (Exception e) { return ""; }
    }
    String crashSegment(String pkg) {
        return crashSegment(pkg, System.currentTimeMillis() - 600000L);
    }
    /**
     * 只取 sinceMs 之后、且段内含目标包名的 FATAL 段，避免拿旧崩溃/
     * 别的应用崩溃冒充。返回崩溃段；可靠取得 logcat 且无新崩溃段
     * 返回 ""；logcat 取不到/不可靠（无 root 只能看本应用、超时、
     * 取消、空输出、异常）返回 null——没取到不当无崩溃，探活降
     * partial，不报 verified。
     */
    String crashSegment(String pkg, long sinceMs) {
        try {
            String cmd = "logcat -d -v epoch -t 4000";
            MainActivity.CmdResult r;
            boolean reliable = true;
            try { r = host.runSu(cmd, 30000); }
            catch (Exception e) {
                // 无 root 普通 logcat 只能看本应用日志，目标应用崩溃
                // 段可能根本不在里面：找到段可信，找不到不算无崩溃
                r = host.runCmd(new String[]{"sh", "-c", cmd}, 30000);
                reliable = false;
            }
            String seg = host.findCrashSegment(r.out, pkg, sinceMs);
            if (seg != null) return seg;
            // 输出截断（超上限只留头部）或 -t 4000 窗口满且最早
            // 日志晚于启动时刻（崩溃段可能已被刷出窗口）：
            // 没找到不当无崩溃，降 partial
            if (!reliable || r.cancelled || r.timeout || r.exit != 0
                    || r.truncated
                    || !host.logcatWindowCovers(r.out, sinceMs, 4000)
                    || r.out == null || r.out.trim().isEmpty())
                return null;
            return "";
        } catch (Exception e) { return null; }
    }
    String installErrorExplain(String out) { return InstallController.installErrorExplain(out); }




    @JavascriptInterface
    public void keepAlive(boolean on) {
        try {
            Intent i = new Intent(host, KeepAliveService.class);
            if (on) {
                if (keepAliveStopTask != null) {
                    keepAliveHandler.removeCallbacks(keepAliveStopTask);
                    keepAliveStopTask = null;
                }
                KeepAliveService running = KeepAliveService.setWanted(true);
                if (running != null) running.renew();
                else host.startForegroundService(i);
                requestKeepAlivePermissionsOnce();
            } else {
                /* v4.4.30:延迟 90 秒再停。任务结束紧接队列下一条
                 * 时旧版先停后启，切后台后 startForegroundService
                 * 被系统拒(后台启动限制)，新任务无保活被回收；
                 * 宽限内 keepAlive(true) 取消停止直接续用。 */
                if (keepAliveStopTask != null)
                    keepAliveHandler.removeCallbacks(keepAliveStopTask);
                keepAliveStopTask = new Runnable() {
                    public void run() {
                        keepAliveStopTask = null;
                        if (KeepAliveService.isWanted()) return;
                        KeepAliveService running =
                                KeepAliveService.setWanted(false);
                        if (running != null) running.stopSelf();
                        try {
                            host.stopService(new Intent(host,
                                    KeepAliveService.class));
                        } catch (Exception ignored) {}
                        host.flightLog("KEEPALIVE", "前台保活 关(宽限到期)");
                    }
                };
                KeepAliveService.setWanted(false);
                keepAliveHandler.postDelayed(keepAliveStopTask, 90000);
            }
            host.flightLog("KEEPALIVE", "前台保活 " + (on ? "开" : "关(90秒宽限)"));
        } catch (Exception e) {
            // 保活起不来长任务易被系统回收：记录原因不静默吞
            host.flightLogSync("KEEPALIVE", "前台保活"
                    + (on ? "启动" : "停止") + "失败: " + e);
        }
    }

    /** 通知权限+电池优化豁免各请求一次：无通知权限时前台服务
     * 通知被系统隐藏、MIUI 更易回收；电池优化未豁免时后台
     * 冻结/断网。只请求一次不反复弹窗，拒绝后靠用户在系统
     * 设置手动开(应用信息→省电策略→无限制/自启动)。 */
    void requestKeepAlivePermissionsOnce() {
        try {
            android.content.SharedPreferences sp =
                    host.getSharedPreferences("keepalive", host.MODE_PRIVATE);
            android.os.PowerManager pm = (android.os.PowerManager)
                    host.getSystemService(host.POWER_SERVICE);
            // v5.5.0 拆分：判定迁 PermissionCoordinator 纯逻辑，
            // 本处只读状态/落标记/执行请求，行为与旧版一致。
            PermissionCoordinator.Next next =
                    PermissionCoordinator.nextKeepAliveRequest(
                        android.os.Build.VERSION.SDK_INT,
                        host.checkSelfPermission(
                            "android.permission.POST_NOTIFICATIONS")
                            == android.content.pm.PackageManager
                                    .PERMISSION_GRANTED,
                        sp.getBoolean("notifAsked", false),
                        pm == null || pm.isIgnoringBatteryOptimizations(
                            host.getPackageName()),
                        sp.getBoolean("batteryAsked", false));
            if (next == PermissionCoordinator.Next.NOTIFICATION) {
                sp.edit().putBoolean("notifAsked", true).apply();
                host.requestPermissions(new String[]{
                        "android.permission.POST_NOTIFICATIONS"},
                        PermissionCoordinator.REQ_POST_NOTIFICATIONS);
                return;
            }
            if (next == PermissionCoordinator.Next.BATTERY) {
                sp.edit().putBoolean("batteryAsked", true).apply();
                Intent bi = new Intent(
                        android.provider.Settings
                                .ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        android.net.Uri.parse("package:" + host.getPackageName()));
                host.startActivity(bi);
            }
        } catch (Exception e) {
            host.flightLog("KEEPALIVE", "保活权限请求失败: " + e);
        }
    }

    @JavascriptInterface
    public String installApk(String path, String pkg, boolean uninstallFirst) {
        return installApk(path, pkg, uninstallFirst, false);
    }

    /**
     * 安装（P2-2）：root pm install/install-multiple 优先；
     * 输出 split（同目录 split*.apk、输出/_splits 目录 *.apk）
     * 与 base 一起 install-multiple；无输出 split 时沿用已装
     * split 重签暂存。临时目录 try/finally 清理，清理失败列
     * 残留路径并降档。root 不可用（暂存失败）时改走非 root
     * PackageInstaller Session 兜底提交（异步等系统弹窗确认，
     * 不冒充已装上；uninstall_first 需 root 卸载，Session
     * 兜底不可用明示）。secondProbe=true 时首次探活后约
     * 10 秒二次探活，单独标注不覆盖首次结论。
     */
    public String installApk(String path, String pkg,
                             boolean uninstallFirst,
                             boolean secondProbe) {
        return installApk(path, pkg, uninstallFirst, secondProbe, null);
    }
    /** smokeFlag: null/-1=调用方未声明冒烟要求，0=声明不要求，1=要求。 */
    public String installApk(String path, String pkg,
                             boolean uninstallFirst,
                             boolean secondProbe, Integer smokeFlag) {
        Boolean smokeRequired = smokeFlag == null || smokeFlag.intValue() < 0
                ? null : Boolean.valueOf(smokeFlag.intValue() > 0);
        // 外层统一 try/finally 清理临时目录：内层任何 return
        // 路径都先过这里，清理失败标注拼进结果并降档
        String[] tmpHolder = new String[1];
        String result = Verify.failed("安装未完成");
        try {
            result = installApkInner(path, pkg, uninstallFirst,
                    secondProbe, tmpHolder, smokeRequired);
        } catch (Exception e) {
            result = Verify.failed("" + e.getMessage());
        } finally {
            if (tmpHolder[0] != null) {
                String cleanupFail = null;
                try {
                    MainActivity.CmdResult cl = host.runSu("rm -rf " + tmpHolder[0],
                            30000);
                    if (cl.exit != 0 || cl.timeout || cl.cancelled)
                        cleanupFail = (cl.out + " " + cl.err).trim()
                                + (cl.timeout ? "（清理超时）" : "")
                                + (cl.cancelled ? "（清理被取消）" : "");
                } catch (Exception e) {
                    cleanupFail = e.getMessage();
                }
                if (cleanupFail != null)
                    result = Verify.appendNote(result,
                            InstallPlan.cleanupFailureNote(
                                    tmpHolder[0], cleanupFail), true);
            }
        }
        if (result != null && result.contains("\"status\":\"failed\"")
                && !result.contains("errorCode=")) {
            boolean sigConflict = result.contains("INSTALL_FAILED_UPDATE_INCOMPATIBLE")
                    || result.contains("signatures do not match")
                    || result.contains("签名冲突");
            result = Verify.appendNote(result,
                    "S5.3 安装验证: FAIL errorCode="
                    + (sigConflict ? RuntimeVerify.ERR_SIGNATURE_CONFLICT
                                   : RuntimeVerify.ERR_INSTALL_FAILED)
                    + "（安装失败与启动闪退分开报告）", false);
        }
        return result;
    }

    String installApkInner(String path, String pkg,
                             boolean uninstallFirst,
                             boolean secondProbe,
                             String[] tmpHolder, Boolean smokeRequired) {
        String tmp = null;
        try {
            host.checkInterrupted();
            if (path == null || path.contains("\n"))
                return Verify.failed("路径不合法");
            File apkFile = new File(path);
            if (!apkFile.isFile())
                return Verify.failed("APK 不存在: " + path);
            // 重复条目同口径拒绝安装（P2-3），不装歧义包
            String dup = ZipGuard.findDuplicate(apkFile);
            if (dup != null)
                return Verify.failed(ZipGuard.duplicateError(dup)
                        + "，未卸载、未安装");
            // 先核对 APK 本身包名，防 pkg 传错把别的应用卸载掉
            PackageInfo pi = host.getPackageManager()
                    .getPackageArchiveInfo(apkFile.getAbsolutePath(), 0);
            if (pi == null || pi.packageName == null)
                return Verify.failed("不是有效的 APK（读不到包名），未卸载任何应用: " + path);
            String apkPkg = pi.packageName;
            if (pkg != null && !pkg.trim().isEmpty() && !pkg.trim().equals(apkPkg))
                return Verify.failed("包名不一致：传入 " + pkg + "，APK 实际是 " + apkPkg
                        + "。已拒绝，未卸载任何应用。");
            StringBuilder notes = new StringBuilder();
            // 9.1.8 安装前预检：画像/签名兼容/minSdk/ABI/降级，
            // block 时未卸载未安装直接拒绝
            {
                ApkChain.Profile prof = ApkChain.profile(apkFile);
                int flags = android.os.Build.VERSION.SDK_INT >= 28
                        ? PackageManager.GET_SIGNING_CERTIFICATES
                        : PackageManager.GET_SIGNATURES;
                String apkCert = "", instCert = ""; long instCode = -1;
                try {
                    PackageInfo a = host.getPackageManager()
                            .getPackageArchiveInfo(apkFile.getAbsolutePath(), flags);
                    if (a != null) apkCert = certSha(a);
                } catch (Exception ignored) {}
                try {
                    PackageInfo b = host.getPackageManager()
                            .getPackageInfo(apkPkg, flags);
                    instCert = certSha(b); instCode = versionCodeOf(b);
                } catch (Exception ignored) {}
                ApkChain.Preflight pf = ApkChain.preflight(prof, instCode,
                        instCert, apkCert, android.os.Build.VERSION.SDK_INT,
                        android.os.Build.SUPPORTED_ABIS, uninstallFirst);
                notes.append(prof.summary()).append("\n")
                     .append(pf.text()).append("\n");
                if (!pf.blocks.isEmpty())
                    return Verify.failed("安装前预检未通过，未卸载、未安装："
                            + pf.blocks + "\n" + notes);
            }
            int beforeCode = -1;
            long beforeUpdate = -1;
            try {
                PackageInfo before = host.getPackageManager()
                        .getPackageInfo(apkPkg, 0);
                beforeCode = before.versionCode;
                beforeUpdate = before.lastUpdateTime;
            } catch (Exception ignored) {}
            // 输出 split 扫描（InstallPlan 口径）+ 一致性核对：
            // 包名/versionCode 不一致明确拒绝，不静默跳过漏装
            java.util.List<File> outputSplits =
                    InstallPlan.scanOutputSplits(apkFile);
            for (File sp : outputSplits) {
                String spDup = ZipGuard.findDuplicate(sp);
                if (spDup != null)
                    return Verify.failed("split " + sp.getName()
                            + "：" + ZipGuard.duplicateError(spDup)
                            + "，未卸载、未安装");
                PackageInfo spi = host.getPackageManager()
                        .getPackageArchiveInfo(sp.getAbsolutePath(), 0);
                if (spi == null || !apkPkg.equals(spi.packageName))
                    return Verify.failed("输出 split 包名不一致："
                            + sp.getAbsolutePath() + " 实际 "
                            + (spi == null ? "读不到包名" : spi.packageName)
                            + "，base 为 " + apkPkg
                            + "。已拒绝，未卸载、未安装（不静默跳过该 split）");
                if (spi.versionCode != pi.versionCode)
                    return Verify.failed("输出 split versionCode 不一致："
                            + sp.getAbsolutePath() + " 为 "
                            + spi.versionCode + "，base 为 "
                            + pi.versionCode
                            + "。已拒绝，未卸载、未安装");
            }
            // 本地待装文件清单（base 第一位）：Session 兜底也用它
            java.util.List<File> localFiles =
                    new ArrayList<File>();
            java.util.List<String> stagedNames =
                    new ArrayList<String>();
            if (!outputSplits.isEmpty()) {
                localFiles.add(apkFile);
                stagedNames.add("base.apk");
                for (int i = 0; i < outputSplits.size(); i++) {
                    localFiles.add(outputSplits.get(i));
                    stagedNames.add("split" + i + ".apk");
                }
                notes.append("输出 split ").append(outputSplits.size())
                     .append(" 个与 base 一起 install-multiple：");
                for (File sp : outputSplits)
                    notes.append("\n  ").append(sp.getAbsolutePath());
                notes.append("\n");
            } else {
                String[] splits = null;
                try { splits = host.getPackageManager().getApplicationInfo(apkPkg, 0).splitSourceDirs; }
                catch (Exception ignored) {}
                if (splits != null && splits.length > 0) {
                    if (beforeCode != pi.versionCode)
                        return Verify.failed("Split 应用不能改 versionCode（与已装 split 不一致），未卸载、未安装");
                    File base = new File(host.getExternalCacheDir(), "base_signed.apk");
                    Packer.signWithResult(host, apkFile, base);
                    localFiles.add(base);
                    stagedNames.add("base.apk");
                    for (int i = 0; i < splits.length; i++) {
                        File signed = new File(host.getExternalCacheDir(), "split" + i + ".apk");
                        Packer.signWithResult(host, new File(splits[i]), signed);
                        localFiles.add(signed);
                        stagedNames.add("split" + i + ".apk");
                    }
                    notes.append("Split 应用：base 与已装 split 已用内置密钥重签。\n");
                } else {
                    localFiles.add(apkFile);
                    stagedNames.add("base.apk");
                }
            }
            tmp = "/data/local/tmp/apkai_" + System.currentTimeMillis();
            tmpHolder[0] = tmp;
            StringBuilder stage = new StringBuilder("mkdir -p " + tmp);
            java.util.List<String> stagedPaths =
                    new ArrayList<String>();
            for (int i = 0; i < localFiles.size(); i++) {
                stage.append(" && cp ")
                     .append(shellQuote(localFiles.get(i).getAbsolutePath()))
                     .append(" ").append(tmp).append("/")
                     .append(stagedNames.get(i));
                stagedPaths.add(tmp + "/" + stagedNames.get(i));
            }
            String stageFail = null;
            try {
                MainActivity.CmdResult st = host.runSu(stage.toString(), 120000);
                if (st.exit != 0)
                    stageFail = "暂存 APK 失败，未卸载: "
                            + (st.err == null ? "" : st.err.trim());
            } catch (Exception e) {
                stageFail = "暂存 APK 失败（无 root？）: " + e.getMessage();
            }
            if (stageFail != null) {
                // root 不可用：非 root Session 兜底（uninstall_first
                // 需 root 卸载清数据，Session 做不到，明示不可用）
                if (uninstallFirst)
                    return Verify.failed(stageFail
                            + "\n非 root Session 兜底不可用："
                            + "uninstall_first 需 root 卸载清数据，"
                            + "Session 只能覆盖安装不清数据，未提交");
                return installViaSession(apkPkg, localFiles,
                        stageFail, notes.toString());
            }
            if (uninstallFirst) {
                MainActivity.CmdResult un;
                try { un = host.runSu("pm uninstall " + apkPkg, 60000); }
                catch (Exception e) {
                    return Verify.failed("卸载失败（无 root？）: " + e.getMessage());
                }
                String unOut = (un.out + un.err).trim();
                if (un.timeout || un.cancelled)
                    notes.append("卸载命令")
                            .append(un.timeout ? "超时" : "被取消")
                            .append("，已复查安装状态。\n");
                boolean stillInstalled;
                try {
                    host.getPackageManager().getPackageInfo(apkPkg, 0);
                    stillInstalled = true;
                } catch (Exception e) { stillInstalled = false; }
                if (stillInstalled)
                    return Verify.failed("卸载 " + apkPkg + " 失败，已中止安装。\n" + unOut);
                notes.append(unOut.contains("Success")
                        ? "已卸载旧版 " + apkPkg + "（数据已清）。\n"
                        : "旧版未安装或已卸载。\n");
            }
            host.checkInterrupted();
            MainActivity.CmdResult r;
            try {
                r = host.runSu(InstallPlan.pmInstallCommand(stagedPaths),
                        300000);
            } catch (Exception e) {
                return Verify.failed("安装失败（无 root？）: " + e.getMessage());
            }
            String out = (r.out + (r.err.trim().isEmpty() ? "" : "\n" + r.err)).trim();
            boolean success = false;
            for (String line : out.split("\n"))
                if (line.trim().equals("Success")) success = true;
            if (success)
                return installSuccessResult(apkPkg,
                        "安装成功 " + apkPkg + "\n" + notes + out,
                        secondProbe, apkFile, smokeRequired);
            if (r.timeout || r.cancelled) {
                try {
                    PackageInfo after = host.getPackageManager()
                            .getPackageInfo(apkPkg, 0);
                    boolean changed = after.lastUpdateTime != beforeUpdate
                            || after.versionCode != beforeCode;
                    if (after.versionCode == pi.versionCode && changed)
                        return installSuccessResult(apkPkg,
                                "安装成功 " + apkPkg
                                + "（pm 命令" + (r.timeout ? "超时" : "被取消")
                                + "，复查已安装 versionCode="
                                + after.versionCode + "）\n" + notes + out,
                                secondProbe, apkFile, smokeRequired);
                    return Verify.partial("pm 命令" + (r.timeout ? "超时" : "被取消")
                            + "，复查已安装 versionCode=" + after.versionCode
                            + "（APK 为 " + pi.versionCode
                            + "），无法确认本次是否装上，请启动验证\n"
                            + notes + out, null);
                } catch (Exception notInstalled) {
                    return Verify.failed("安装未完成（pm 命令"
                            + (r.timeout ? "超时" : "被取消")
                            + "，复查未安装）" + apkPkg + "\n" + notes + out);
                }
            }
            String explain = installErrorExplain(out);
            return Verify.failed("安装失败 " + apkPkg + "\n" + notes + out
                    + (explain.isEmpty() ? "" : "\n" + explain)
                    + "\n非 root Session 兜底未执行：root pm 已执行"
                    + "并明确失败（见上），Session 覆盖安装大概率"
                    + "同样失败，不重复提交冒充兜底");
        } catch (InterruptedException e) {
            return Verify.failed("已取消");
        } catch (Exception e) {
            return Verify.failed("" + e.getMessage());
        }
    }

    /**
     * 非 root PackageInstaller Session 兜底：base+split 一起
     * 写入同一 Session 提交，系统弹窗确认后才真正安装。
     * 本方法只确认"已提交"，返回 partial 明示尚未确认装上、
     * 探活未做；最终结果经 INSTALL_STATUS 回调页面。
     */
    String installViaSession(String apkPkg,
            java.util.List<File> localFiles, String rootFail,
            String notes) {
        try {
            if (android.os.Build.VERSION.SDK_INT >= 26
                    && !host.getPackageManager().canRequestPackageInstalls()) {
                Intent i = new Intent(
                        android.provider.Settings
                                .ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + host.getPackageName()));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                host.startActivity(i);
                return Verify.partial(rootFail
                        + "\n非 root Session 兜底未提交：工坊未获"
                        + "「安装未知应用」授权，已打开授权页，允许后"
                        + "回来再点一次安装。尚未安装、探活未做。\n"
                        + notes,
                        Verify.list("root 安装不可用",
                                "Session 兜底未提交（缺安装授权）"));
            }
            android.content.pm.PackageInstaller installer =
                    host.getPackageManager().getPackageInstaller();
            android.content.pm.PackageInstaller.SessionParams params =
                    new android.content.pm.PackageInstaller.SessionParams(
                        android.content.pm.PackageInstaller.SessionParams
                            .MODE_FULL_INSTALL);
            params.setAppPackageName(apkPkg);
            int sid = installer.createSession(params);
            android.content.pm.PackageInstaller.Session session = null;
            boolean committed = false;
            try {
                session = installer.openSession(sid);
                for (int i = 0; i < localFiles.size(); i++) {
                    File f = localFiles.get(i);
                    OutputStream out = session.openWrite(
                            i == 0 ? "base.apk" : "split" + i + ".apk",
                            0, f.length());
                    FileInputStream in = new FileInputStream(f);
                    try {
                        byte[] buf = new byte[65536]; int n;
                        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                        session.fsync(out);
                    } finally {
                        try { in.close(); } catch (Exception ignored) {}
                        try { out.close(); } catch (Exception ignored) {}
                    }
                }
                Intent status = new Intent(
                        "com.lvmancang.apkaistudio.INSTALL_STATUS");
                status.setClass(host, MainActivity.class);
                status.putExtra("apkai_pkg", apkPkg);
                int piFlags = android.app.PendingIntent.FLAG_UPDATE_CURRENT
                        | (android.os.Build.VERSION.SDK_INT >= 31
                            ? android.app.PendingIntent.FLAG_MUTABLE : 0);
                android.app.PendingIntent pending =
                        android.app.PendingIntent.getActivity(
                            host, sid, status, piFlags);
                host.markInstallPending(apkPkg);
                session.commit(pending.getIntentSender());
                committed = true;
            } finally {
                if (session != null) {
                    if (!committed) {
                        try { session.abandon(); }
                        catch (Exception ignored) {}
                    }
                    try { session.close(); } catch (Exception ignored) {}
                } else if (!committed) {
                    try { installer.abandonSession(sid); }
                    catch (Exception ignored) {}
                }
            }
            return Verify.partial(rootFail
                    + "\n已改走非 root PackageInstaller Session 兜底："
                    + localFiles.size() + " 个 APK（base"
                    + (localFiles.size() > 1
                            ? "+split " + (localFiles.size() - 1) + " 个" : "")
                    + "）已提交，等待系统弹窗确认；尚未确认装上，"
                    + "启动探活未做（确认安装后请手动启动验证）。\n"
                    + notes,
                    Verify.list("root 安装不可用（见上）",
                            "Session 已提交，未确认安装结果",
                            "启动探活未做"));
        } catch (Exception e) {
            return Verify.failed(rootFail
                    + "\n非 root Session 兜底提交失败: "
                    + e.getMessage() + "。尚未安装。\n" + notes);
        }
    }



    /**
     * 崩溃证据生产处理（9.1.4 C/D 接线）：分类 -> 根因分析（基线未采集
     * 明示证据缺失，不当未崩）-> 原始日志只追加归档 -> 账本落盘
     * （backupFiles 保护追加、失败 rollbackFiles 还原）-> Ledger.decide。
     * 返回 {classLine, archived(true/false)}；归档/账本失败如实写进
     * classLine 并 archived=false，绝不假 PASS。
     */
    String[] crashEvidence(String pkg, String crashSeg, String launchCmd,
                           long startMs, String pidBefore, String pid) {
        RuntimeVerify.Crash cc = RuntimeVerify.classify(crashSeg, pkg);
        StringBuilder sb = new StringBuilder();
        sb.append("崩溃分类: ").append(cc.category)
          .append(" 直接异常=").append(cc.directException)
          .append(" 最深根因候选=").append(cc.deepestCause)
          .append(" 首个应用帧=").append(cc.firstAppFrame)
          .append(" 进程=").append(cc.process).append(" pid=").append(cc.pid)
          .append("（分类仅引导诊断，不凭异常名自动套补丁）");
        // C 根因：本路径无修改清单/基线日志，analyze 如实降置信
        RuntimeVerify.RootCause rc = RuntimeVerify.analyze(cc,
                new ArrayList<String>(),
                RuntimeVerify.classify("", pkg), false);
        sb.append("\n根因分析（生产接线）:\n").append(rc.toText());
        boolean archived = false;
        java.io.File dir = new java.io.File(host.storageRoot(), "crash-evidence");
        try {
            java.io.File arch = new java.io.File(dir, pkg + "-raw.log");
            String h = RuntimeVerify.appendRawLog(arch,
                    "pkg=" + pkg + " launchCmd=" + launchCmd
                            + " startMs=" + startMs
                            + " pidBefore=" + pidBefore + " pidAfter=" + pid,
                    crashSeg);
            sb.append("\n原始崩溃日志已只追加归档: ")
              .append(arch.getAbsolutePath()).append(" sha256=").append(h);
            archived = true;
        } catch (Exception e) {
            sb.append("\n原始崩溃日志归档失败: ").append(e.getMessage())
              .append("（证据缺失，置信度降低，S5.7 FAIL）");
        }
        // D 账本落盘 + 决策
        try {
            dir.mkdirs();
            java.io.File ledgerFile = new java.io.File(dir, pkg + "-ledger.tsv");
            RuntimeVerify.Ledger ledger = new RuntimeVerify.Ledger();
            RuntimeVerify.Crash prev = null;
            if (ledgerFile.isFile()) {
                String old = new String(java.nio.file.Files.readAllBytes(
                        ledgerFile.toPath()), java.nio.charset.StandardCharsets.UTF_8);
                for (String line : old.split("\n")) {
                    String[] c = line.split("\t", -1);
                    if (c.length < 13 || "roundId".equals(c[0])) continue;
                    RuntimeVerify.Attempt a = new RuntimeVerify.Attempt();
                    a.roundId = c[0]; a.rootCauseKey = c[4];
                    a.buildResult = c[8]; a.installResult = c[9];
                    a.launchResult = c[10];
                    a.timedOut = "TIMEOUT".equals(c[12]);
                    ledger.add(a);
                }
            }
            String prevKey = ledger.attempts.isEmpty() ? ""
                    : ledger.attempts.get(ledger.attempts.size() - 1).rootCauseKey;
            RuntimeVerify.Attempt cur = new RuntimeVerify.Attempt();
            cur.roundId = "R" + startMs;
            cur.rootCauseKey = RuntimeVerify.rootCauseKey(cc);
            cur.logHash = cc.rawHash;
            cur.installResult = "PASS"; cur.launchResult = "FAIL";
            // backupFiles 保护账本追加：追加后回读核验，失败 rollbackFiles
            java.io.File snapDir = new java.io.File(dir, ".ledger-snap");
            java.util.List<String> rel = new ArrayList<String>();
            rel.add(pkg + "-ledger.tsv");
            java.util.Map<String, String> snap =
                    RuntimeVerify.backupFiles(dir, snapDir, rel);
            try {
                try (java.io.FileOutputStream out =
                        new java.io.FileOutputStream(ledgerFile, true)) {
                    String row = (ledger.attempts.isEmpty()
                            ? "roundId\tbaselineHash\tcandidateHash\thypothesisId\trootCauseKey\tlogHash\tchangedFiles\tpatchDiff\tbuild\tinstall\tlaunch\tsnapshotId\tnote\n"
                            : "") + cur.toLine() + "\n";
                    out.write(row.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    out.flush(); out.getFD().sync();
                }
                String back = new String(java.nio.file.Files.readAllBytes(
                        ledgerFile.toPath()), java.nio.charset.StandardCharsets.UTF_8);
                if (!back.contains(cur.roundId))
                    throw new Exception("账本回读核验失败");
            } catch (Exception e) {
                RuntimeVerify.rollbackFiles(dir, snapDir, snap);
                throw e;
            }
            ledger.add(cur);
            String decision;
            if (!prevKey.isEmpty() && !prevKey.equals(cur.rootCauseKey))
                decision = "REDIAGNOSE";
            else if (ledger.consecutiveSameCauseFailures(cur.rootCauseKey) >= 3)
                decision = "STOP_DEEP_DIAGNOSIS";
            else decision = ledger.decide(null, cc, false);
            sb.append("\n修复账本已落盘: ").append(ledgerFile.getAbsolutePath())
              .append(" rootCauseKey=").append(cur.rootCauseKey)
              .append(" 同根因连败=")
              .append(ledger.consecutiveSameCauseFailures(cur.rootCauseKey))
              .append(" 决策=").append(decision)
              .append("（连败>=3 由闭环代码强制停止，新崩溃回滚由闭环执行）");
        } catch (Exception e) {
            sb.append("\n修复账本落盘失败: ").append(e.getMessage())
              .append("（账本未确认，S5.7 FAIL）");
            archived = false;
        }
        return new String[]{sb.toString(), archived ? "true" : "false"};
    }

    /**
     * 启动探活（第4步）：返回 {status, message, check, pid, startMs,
     * crashSegment, crashClassLine}。新 pid 存活且启动后无新崩溃段=
     * verified；观察到崩溃段=failed（v9.1.3 闪退必须 FAILED，崩溃后
     * 重启出新 pid 也不降 partial）；旧 pid/未检出（无崩溃证据）=
     * partial；无启动入口=unverified
     * （安装探活时不冒充已验证，单独 launch 时由调用方转 failed）。
     * check 标注探活窗口范围（InstallPlan.PROBE_WINDOW_NOTE）。
     */
    String[] launchProbe(String pkg) throws Exception {
        Intent i = host.getPackageManager().getLaunchIntentForPackage(pkg);
        if (i == null)
            return new String[]{Verify.UNVERIFIED,
                    "无启动入口（未安装或无 LAUNCHER），无法探活",
                    "启动探活未做：无启动入口；"
                            + InstallPlan.PROBE_WINDOW_NOTE,
                    "", String.valueOf(System.currentTimeMillis()), "", "", ""};
        String pidBefore = pidOf(pkg); // 旧 pid 不算本次启动存活
        long startMs = System.currentTimeMillis();
        // v9.1.3 S5.4/S5.5：启动前 logcat 边界=startMs，启动命令显式记录
        String launchCmd = "startActivity " + i.getComponent()
                + " (logcatBoundaryMs=" + startMs + ")";
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        host.startActivity(i);
        // 轮询存活：至少等 4 秒（防刚起就崩误判存活），慢启动
        // 最长等 15 秒（v4.4.24 并入 Sam v4.4.23 探活窗口）；
        // 只认与启动前不同的新 pid
        String pid = "";
        long deadline = startMs + InstallPlan.PROBE_MAX_WAIT_MS;
        while (System.currentTimeMillis() < deadline) {
            host.checkInterrupted();
            Thread.sleep(700);
            pid = pidOf(pkg);
            if (!pid.isEmpty() && !pid.equals(pidBefore)
                    && System.currentTimeMillis() - startMs
                            >= InstallPlan.PROBE_MIN_ALIVE_MS) break;
        }
        String crash = crashSegment(pkg, startMs);
        String status = Verify.launchStatus(pidBefore, pid, crash, true);
        String verdict = host.launchVerdict(pkg, pidBefore, pid, crash);
        // verdict 是人读文案（带旧前缀），档位以 status 字段为准
        String msg = verdict.replaceFirst("^(OK|PARTIAL|ERROR:)\\s*", "");
        String check = (Verify.VERIFIED.equals(status)
                ? "启动探活：新进程存活 pid=" + pid + "，启动后无新崩溃段"
                : "启动探活未确认存活（pidBefore=" + pidBefore
                        + "，pidAfter=" + pid + "，崩溃段"
                        + (crash == null ? "未知（logcat 取不到/不可靠）"
                            : crash.isEmpty() ? "无" : "有")
                        + "）")
                + "；" + InstallPlan.PROBE_WINDOW_NOTE;
        String crashSeg = crash == null ? "" : crash;
        String classLine = "";
        String archived = "";
        if (!crashSeg.isEmpty()) {
            String[] ev = crashEvidence(pkg, crashSeg, launchCmd,
                    startMs, pidBefore, pid);
            classLine = ev[0]; archived = ev[1];
        } else if (crash == null) {
            classLine = "崩溃监控: logcat 取不到/不可靠，证据缺失，"
                    + "未确认无崩溃（不臆造根因）";
        }
        return new String[]{status, msg, check, pid,
                String.valueOf(startMs), crashSeg, classLine, archived};
    }

    /**
     * 二次探活：首次探活后约 10 秒再查 pid 存活+崩溃段。
     * 返回 {ok, note, crashFlag}；单独标注。pid 为空
     * （首次未确认存活）时只查崩溃段并明示。
     */
    String[] secondProbe(String pkg, String pid,
                                 long startMs) throws Exception {
        long waitUntil = System.currentTimeMillis()
                + InstallPlan.SECOND_PROBE_DELAY_MS;
        while (System.currentTimeMillis() < waitUntil) {
            host.checkInterrupted();
            Thread.sleep(500);
        }
        String pidNow = pidOf(pkg);
        String crash = crashSegment(pkg, startMs);
        boolean alive = !pidNow.isEmpty()
                && (pid == null || pid.isEmpty() || pidNow.equals(pid));
        boolean ok = alive && crash != null && crash.isEmpty();
        String note = "二次探活（首次探活后约 "
                + (InstallPlan.SECOND_PROBE_DELAY_MS / 1000)
                + " 秒）：pid=" + (pidNow.isEmpty() ? "未检出" : pidNow)
                + (pid != null && !pid.isEmpty()
                        ? (pidNow.equals(pid) ? "（与首次同一进程）"
                                : "（与首次 pid=" + pid + " 不同）")
                        : "")
                + "，崩溃段" + (crash == null
                        ? "未知（logcat 取不到/不可靠）"
                        : crash.isEmpty() ? "无" : "有")
                + (ok ? "，二次探活通过" : "，二次探活未通过/未确认")
                + "；二次结果单独标注，不覆盖首次探活结论，更晚的"
                + " ANR/原生崩溃仍不在探活范围";
        String classLine = "", archived = "";
        if (crash != null && !crash.isEmpty()) {
            String[] ev = crashEvidence(pkg, crash,
                    "secondProbe startMs=" + startMs, startMs,
                    pid == null ? "" : pid, pidNow);
            classLine = ev[0]; archived = ev[1];
            note += "\n" + classLine;
        }
        return new String[]{ok ? "ok" : "bad", note,
                crash != null && !crash.isEmpty() ? "crash" : "",
                crash == null ? "" : crash, archived};
    }

    /**
     * 安装成功后自动启动探活，结果进档位：探活 verified 才报
     * verified；探活 failed（启动闪退）整体 failed（v9.1.3，不得
     * partial 当成功）；探活 partial 降 partial（启动未确认、无崩溃
     * 证据）；无入口探不了报 unverified。探活被取消不推翻安装成功
     * 但启动未验证。secondProbe 二次观察到崩溃同样 failed，
     * 二次未确认（无崩溃证据）降 partial。
     */
    String installSuccessResult(String apkPkg, String msg,
                                        boolean secondProbe,
                                        java.io.File apkFile,
                                        Boolean smokeRequired) {
        String pmRef = "";
        try {
            android.content.pm.PackageInfo installed =
                    host.getPackageManager().getPackageInfo(apkPkg, 0);
            pmRef = "pm:" + installed.packageName + "@" + installed.versionCode;
            msg = "设备安装结果: SUCCESS 包名=" + installed.packageName
                    + " versionCode=" + installed.versionCode + "\n" + msg;
        } catch (Exception e) {
            msg = "设备安装结果: UNVERIFIED 包名=" + apkPkg
                    + " versionCode=0（安装后 PM 复查失败: "
                    + e.getMessage() + "）\n" + msg;
        }
        String[] probe;
        try {
            probe = launchProbe(apkPkg);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Verify.partial(msg + "\n启动探活被取消，启动未验证；"
                    + InstallPlan.PROBE_WINDOW_NOTE,
                    Verify.list("安装成功已确认", "启动探活被取消"));
        } catch (Exception e) {
            return Verify.unverified(msg + "\n启动探活异常："
                    + e.getMessage() + "；"
                    + InstallPlan.PROBE_WINDOW_NOTE,
                    Verify.list("安装成功已确认", "启动探活异常，未验证启动"));
        }
        java.util.List<String> checks = Verify.list(
                "安装成功已确认（pm Success/复查已装版本）", probe[2]);
        String status = Verify.installStatus(probe[0]);
        boolean crashObserved = probe.length > 5 && !probe[5].isEmpty();
        Boolean archived = probe.length > 7 && !probe[7].isEmpty()
                ? Boolean.valueOf(probe[7]) : null;
        String secondNote = "";
        if (secondProbe) {
            try {
                String[] second = secondProbe(apkPkg, probe[3],
                        Long.parseLong(probe[4]));
                checks.add(second[1]);
                secondNote = "\n" + second[1];
                if (second.length > 2 && "crash".equals(second[2])) {
                    status = Verify.FAILED;
                    crashObserved = true;
                    if (second.length > 4 && !second[4].isEmpty())
                        archived = Boolean.valueOf(second[4]);
                } else if (!"ok".equals(second[0])
                        && Verify.VERIFIED.equals(status))
                    status = Verify.PARTIAL;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                checks.add("二次探活被取消，未做二次确认");
                secondNote = "\n二次探活被取消，未做二次确认（首次探活结论不变）";
                if (Verify.VERIFIED.equals(status)) status = Verify.PARTIAL;
            } catch (Exception e) {
                checks.add("二次探活异常：" + e.getMessage());
                secondNote = "\n二次探活异常：" + e.getMessage()
                        + "（首次探活结论不变）";
                if (Verify.VERIFIED.equals(status)) status = Verify.PARTIAL;
            }
        } else {
            checks.add("二次探活未开启（install_apk second_probe=true"
                    + " 可在首次探活后约 10 秒再查一次）");
        }
        // S5 实测填入（9.1.4 去硬编码）：产物 zip/清单/哈希、签名实测、
        // 归档回传、冒烟要求由调用方声明；二次探活后重算，不矛盾。
        RuntimeVerify.Input s5in = new RuntimeVerify.Input();
        String artifactNote = ""; String apkSha = "";
        try {
            boolean zipOk = false, hasManifest = false;
            if (apkFile != null && apkFile.isFile()) {
                java.util.zip.ZipFile zf = new java.util.zip.ZipFile(apkFile);
                try {
                    java.util.Enumeration<? extends java.util.zip.ZipEntry> en =
                            zf.entries();
                    while (en.hasMoreElements()) {
                        if ("AndroidManifest.xml".equals(en.nextElement().getName()))
                            hasManifest = true;
                    }
                    zipOk = true;
                } finally { zf.close(); }
            }
            String sha = apkFile == null ? "" : RuntimeVerify.sha256File(apkFile);
            apkSha = sha;
            s5in.apkBuilt = zipOk && hasManifest && sha.length() == 64;
            artifactNote = "S5.1实测 apk=" + (apkFile == null ? "（无路径）"
                    : apkFile.getAbsolutePath()) + " zipParseable=" + zipOk
                    + " hasManifest=" + hasManifest + " sha256=" + sha;
            if (s5in.apkBuilt) {
                java.util.List<String> probs =
                        Verify.signatureProblems(apkFile, null);
                s5in.signatureOk = Boolean.valueOf(probs.isEmpty());
                artifactNote += "\nS5.2实测 signatureProblems=" + probs;
            } else {
                s5in.signatureOk = null;
                artifactNote += "\nS5.2未测（产物完整性未通过）";
            }
        } catch (Exception e) {
            s5in.apkBuilt = false; s5in.signatureOk = null;
            artifactNote = "S5.1实测异常: " + e.getMessage() + "（未验证，不假 PASS）";
        }
        s5in.installOk = Boolean.TRUE;
        s5in.crashObserved = crashObserved;
        s5in.launchOk = crashObserved ? Boolean.FALSE
                : Verify.VERIFIED.equals(probe[0]) ? Boolean.TRUE
                : Verify.FAILED.equals(probe[0]) ? Boolean.FALSE : null;
        s5in.crashFree = crashObserved ? Boolean.FALSE
                : Verify.VERIFIED.equals(probe[0]) ? Boolean.TRUE : null;
        s5in.smokeOk = null;
        s5in.smokeRequiredKnown = smokeRequired != null;
        s5in.smokeRequired = smokeRequired != null && smokeRequired.booleanValue();
        // 9.1.5 证据引用：每步 PASS 必须指向真实实测来源，缺失不计 DONE。
        String opId = apkPkg + "-" + probe[4] + "-"
                + (apkSha.length() >= 12 ? apkSha.substring(0, 12) : "nosha");
        s5in.evidenceRefs[0] = s5in.apkBuilt ? "apk-sha256:" + apkSha : "";
        s5in.evidenceRefs[1] = Boolean.TRUE.equals(s5in.signatureOk)
                ? "signatureProblems:[]" : "";
        s5in.evidenceRefs[2] = pmRef;
        s5in.evidenceRefs[3] = Verify.VERIFIED.equals(probe[0])
                ? "pid:" + probe[3] : "";
        s5in.evidenceRefs[4] = Verify.VERIFIED.equals(probe[0])
                ? "logcat-window:" + probe[4] + ":no-crash-segment" : "";
        s5in.evidenceRefs[5] = "";
        s5in.archived = archived;
        RuntimeVerify.Pipeline initialPipe = RuntimeVerify.evaluate(s5in);
        // 9.1.5 S5.7 两阶段事务归档：先算候选最终状态（archived=PASS+
        // 归档记录引用），归档事务成功才采用；失败 archived=false 重算，
        // 归档文件不存在/不完整，界面与归档不出现两套最终状态。
        RuntimeVerify.Pipeline pipe = initialPipe;
        String archiveNote;
        if (Boolean.FALSE.equals(archived)) {
            archiveNote = "S5.7结果归档: 崩溃证据归档已失败，S5.7 FAIL，不再假归档";
        } else {
            s5in.archived = Boolean.TRUE;
            s5in.evidenceRefs[6] = "archive-record:" + opId;
            RuntimeVerify.Pipeline candidate = RuntimeVerify.evaluate(s5in);
            String payload = "taskId=UNAVAILABLE_IN_BRIDGE stepId=install_apk"
                    + " operationId=" + opId + " pkg=" + apkPkg
                    + " timeMs=" + probe[4] + " appVersion=9.1.8\n"
                    + "initialReport:\n" + artifactNote + "\n"
                    + initialPipe.toText() + "\nfinalReport:\n"
                    + artifactNote + "\n" + candidate.toText() + "\n";
            try {
                RuntimeVerify.ArchiveResult ar = RuntimeVerify.archiveFinalReport(
                        new java.io.File(host.storageRoot(), "crash-evidence"),
                        opId + "-s5", payload);
                pipe = candidate;
                archiveNote = "S5.7结果归档: " + ar.file.getAbsolutePath()
                        + " sha256=" + ar.sha256
                        + (ar.idempotent ? "（幂等重复归档，内容一致）" : "");
            } catch (Exception e) {
                s5in.archived = Boolean.FALSE;
                s5in.evidenceRefs[6] = "";
                pipe = RuntimeVerify.evaluate(s5in);
                archiveNote = "S5.7结果归档失败: " + e.getMessage()
                        + "（归档失败如实 FAIL，不假 PASS，archived=false）";
            }
        }
        artifactNote += "\noperationId=" + opId + "\n" + archiveNote;
        // 9.1.5 doneAllowed 真控最终档位：工具探活 verified 只是步骤成功，
        // 必需验收未满足（冒烟未声明/必需未测/证据缺失/归档失败）降 partial，
        // 不得被闭环/交付提升为项目完成。
        if (Verify.VERIFIED.equals(status) && !pipe.doneAllowed) {
            status = Verify.PARTIAL;
            checks.add("最终验收未满足（doneAllowed=false），工具步骤成功不等于项目完成");
        }
        String launchWord = crashObserved ? "FAILED"
                : Verify.VERIFIED.equals(probe[0]) ? "SUCCESS" : "UNCONFIRMED";
        String fullMsg = msg + "\n设备启动结果: " + launchWord
                + " 包名=" + apkPkg + " pid=" + probe[3]
                + (crashObserved ? " errorCode=" + RuntimeVerify.ERR_LAUNCH_CRASH
                        : "UNCONFIRMED".equals(launchWord)
                            ? " errorCode=" + RuntimeVerify.ERR_LAUNCH_UNCONFIRMED
                            : "")
                + "\n启动探活：" + probe[1]
                + (probe.length > 6 && !probe[6].isEmpty()
                        ? "\n" + probe[6] : "")
                + secondNote
                + "\n" + artifactNote
                + "\n" + pipe.toText()
                + "\n功能冒烟未测试（"
                + (smokeRequired == null ? "调用方未声明是否要求冒烟"
                        : smokeRequired.booleanValue()
                            ? "任务要求冒烟但未执行，不得 DONE"
                            : "调用方声明未定义核心路径")
                + "），启动通过不等于功能正常";
        return Verify.result(status, fullMsg, checks, null);
    }

    /** v9.0.13 证据独立复核：PM 实查已装版本 + pidof 实查进程，
     *  JS 汇总 install/launch 证据的 observed 只认此查询。 */
    public String evidenceDeviceQuery(String pkg) {
        if (!isValidPkg(pkg)) return "ERROR: 包名不合法";
        try {
            android.content.pm.PackageInfo pi =
                    host.getPackageManager().getPackageInfo(pkg, 0);
            String pid = pidOf(pkg);
            return "{\"exists\":true,\"packageName\":"
                    + Verify.quote(pi.packageName)
                    + ",\"versionCode\":" + pi.versionCode
                    + ",\"pid\":" + (pid.isEmpty() ? 0 : Long.parseLong(pid))
                    + "}";
        } catch (Exception e) {
            return "{\"exists\":false,\"packageName\":"
                    + Verify.quote(pkg)
                    + ",\"versionCode\":0,\"pid\":0}";
        }
    }

    @JavascriptInterface
    public String launchApp(String pkg) {
        try {
            host.checkInterrupted();
            if (!isValidPkg(pkg))
                return Verify.failed("包名不合法");
            String[] probe = launchProbe(pkg);
            boolean noEntry = Verify.UNVERIFIED.equals(probe[0]);
            boolean crash = probe.length > 5 && !probe[5].isEmpty();
            String status = noEntry ? Verify.FAILED : probe[0];
            String word = crash ? "FAILED"
                    : Verify.VERIFIED.equals(status) ? "SUCCESS" : "UNCONFIRMED";
            String err = crash ? RuntimeVerify.ERR_LAUNCH_CRASH
                    : noEntry ? RuntimeVerify.ERR_LAUNCH_NO_ENTRY
                    : Verify.VERIFIED.equals(status) ? ""
                    : RuntimeVerify.ERR_LAUNCH_UNCONFIRMED;
            String devLine = "设备启动结果: " + word
                    + " 包名=" + pkg + " pid=" + probe[3]
                    + (err.isEmpty() ? "" : " errorCode=" + err);
            return Verify.result(status, devLine
                    + "\noperationId=" + pkg + "-" + probe[4] + "-launch"
                    + "\n" + probe[1]
                    + (probe.length > 6 && !probe[6].isEmpty()
                            ? "\n" + probe[6] : "")
                    + (crash ? "\nS5.4 启动验证: FAIL errorCode=LAUNCH_CRASH"
                                + "（闪退整体 FAILED，不得 partial/DONE）"
                        : noEntry ? "\nS5.4 启动验证: FAIL errorCode=LAUNCH_NO_ENTRY"
                                + "（无启动入口，非崩溃）"
                        : err.isEmpty() ? ""
                        : "\nS5.4 启动验证: UNVERIFIED errorCode=LAUNCH_UNCONFIRMED"
                                + "（启动未确认，无崩溃证据，不判闪退）"),
                    Verify.list(probe[2]), null);
        } catch (InterruptedException e) {
            return Verify.failed("已取消");
        } catch (Exception e) {
            return Verify.failed("" + e.getMessage());
        }
    }


    @JavascriptInterface
    public void shareFile(String path) {
        try {
            Intent i = new Intent(Intent.ACTION_SEND);
            i.setType("application/vnd.android.package-archive");
            i.putExtra(Intent.EXTRA_STREAM, Uri.fromFile(new File(path)));
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_ACTIVITY_NEW_TASK);
            host.startActivity(Intent.createChooser(i, "分享 APK"));
        } catch (Exception e) { toastJs("分享失败：" + e.getMessage()); }
    }
    void toastJs(String t) {
        jsCallback("window.__toast && window.__toast(" + JSONObject.quote(t) + ")");
    }


    /**
     * Agent 运行中（active 快照有 owner 令牌，格式不限）手工回滚/
     * 清理同工作区：拦截。owner 为空是手工登记，不拦手工操作。
     */
    String agentActiveBlock(String ws, String action) {
        Snapshot.Active a = activeSnap.current();
        if (!a.isEmpty() && !a.owner.isEmpty()
                && activeSnap.isActiveFor(ws))
            return "ERROR: Agent 运行中，已拦截" + action
                    + "（快照 " + a.id + " 正在捕获，先停止 Agent 并等确认结束再操作）";
        return null;
    }
    /** Agent 运行中（任意工作区）手工改 active 登记：拦截，防绕过回滚设防。 */
    String agentActiveAnyBlock(String action) {
        Snapshot.Active a = activeSnap.current();
        if (!a.isEmpty() && !a.owner.isEmpty())
            return "ERROR: Agent 运行中，已拦截" + action
                    + "（快照 " + a.id + " 正在捕获，先停止 Agent 并等确认结束再操作）";
        return null;
    }
}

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
public abstract class BridgePack extends BridgeWorkspaceFiles {
    BridgePack(MainActivity host) { super(host); }
    long dirSize(File d) { return WorkspaceController.dirSize(d); }


    /**
     * Manifest 是否声明 split 依赖：二进制 Manifest 字符串池含
     * splitName/isSplitRequired/requiredSplitTypes 等属性名即判定。
     * 入参可为工作区 Manifest 文件或 APK 路径（读 zip 内 Manifest）。
     */
    boolean manifestIndicatesSplit(File mfOrApk) {
        try {
            byte[] data;
            if (mfOrApk.getName().toLowerCase().endsWith(".apk")) {
                ZipFile zip = new ZipFile(mfOrApk);
                try {
                    ZipEntry e = zip.getEntry("AndroidManifest.xml");
                    if (e == null) return false;
                    InputStream in = zip.getInputStream(e);
                    java.io.ByteArrayOutputStream bos =
                            new java.io.ByteArrayOutputStream();
                    byte[] buf = new byte[65536]; int n;
                    while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
                    in.close();
                    data = bos.toByteArray();
                } finally { zip.close(); }
            } else {
                if (!mfOrApk.isFile()) return false;
                if (mfOrApk.length() > 16L * 1024 * 1024) return false;
                data = java.nio.file.Files.readAllBytes(mfOrApk.toPath());
            }
            // 结构化判定：只认 manifest 根元素 android 命名空间
            // split 属性，不做字符串池子串匹配误判
            return Axml.hasSplitAttrs(data);
        } catch (Exception e) { return false; }
    }
    /** 已安装应用的 split 路径（兜底来源），无/未装返回空数组。 */
    String[] installedSplits(String pkg) {
        try {
            if (pkg == null || pkg.trim().isEmpty()) return new String[0];
            ApplicationInfo ai = host.getPackageManager()
                    .getApplicationInfo(pkg.trim(), 0);
            return ai.splitSourceDirs == null
                    ? new String[0] : ai.splitSourceDirs;
        } catch (Exception e) { return new String[0]; }
    }

    // 统一打包：packApk/packApkEx/packVersion/packApkOld 全部走这里，
    // 行为一致：产物统一在工作区 out/、不覆盖旧文件、改版本前捕获、
    // 失败恢复工作区 Manifest 并清理残产物。只传 version_code 也可用。
    String packInternal(String wsPath, String outputName,
                                String newName, int newCode,
                                String ksPath, String ksPass,
                                String alias, String keyPass,
                                boolean toStorageOutput) {
        java.util.concurrent.locks.ReentrantLock lock;
        try {
            lock = lockWs(wsPath);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Verify.failed("打包已取消（等待同工作区锁时取消，未做修改）");
        }
        try {
            long t0 = System.currentTimeMillis();
            String r = packInternalLocked(wsPath, outputName, newName, newCode,
                    ksPath, ksPass, alias, keyPass, toStorageOutput);
            if (Verify.FAILED.equals(new JSONObject(r).getString("status")))
                r = Verify.appendNote(r, "\n" + BuildFailure.of(
                        new JSONObject(r).getString("message")).text(), false);
            return new File(wsPath).isDirectory() ? Verify.appendNote(r,
                    "\n构建日志: " + writeBuildLog(wsPath, r, t0), false) : r;
        } catch (Exception e) {
            return Verify.failed("打包失败[日志] " + e.getMessage());
        } finally {
            lock.unlock();
        }
    }

    /** 日志含完整结果，不含签名密码；每个工作区留最近 20 份。 */
    String writeBuildLog(String ws, String result, long t0) throws Exception {
        File dir = new File(ws, ".ai/build_logs");
        String mutLog = mutationGuard("build_log", dir.getAbsolutePath());
        dir.mkdirs();
        File f = new File(dir, t0 + ".log");
        JSONObject o = new JSONObject(result);
        // 取消打包时线程带着中断标志，不先清掉日志写不进去
        boolean interrupted = Thread.interrupted();
        writeText(f, FlightRecorder.redact("开始 " + new java.util.Date(t0) + "\n用时 "
                + (System.currentTimeMillis() - t0) + " ms\n状态 " + o.getString("status")
                + "\n\n" + o.getString("message") + "\n\n检查项 "
                + o.optString("checks") + "\n警告 " + o.optString("warnings") + "\n"));
        if (interrupted) Thread.currentThread().interrupt();
        File[] fs = dir.listFiles();
        java.util.Arrays.sort(fs);
        for (int i = 0; i < fs.length - 20; i++) fs[i].delete();
        mutationDone(mutLog);
        return f.getPath();
    }

    String packInternalLocked(String wsPath, String outputName,
                                String newName, int newCode,
                                String ksPath, String ksPass,
                                String alias, String keyPass,
                                boolean toStorageOutput) {
        String stage = "预检";
        long buildStartMs = System.currentTimeMillis();
        File unsigned = null, signed = null;
        File manifest = null;
        byte[] manifestBackup = null;
        boolean manifestPatched = false;
        StringBuilder manifestWarnings = new StringBuilder();
        try {
            host.checkInterrupted();
            File ws = new File(wsPath == null ? "" : wsPath);
            if (!ws.isDirectory()) return Verify.failed("打包失败[工作区] 工作区不存在，先打开工作区");
            String vn = newName == null ? "" : newName.trim();
            if (newCode < 0) return Verify.failed("打包失败[版本号] versionCode 不能为负数");
            if (isRefString(vn))
                return Verify.failed("打包失败[版本号] versionName 不能是资源引用 " + vn);
            // packVersion/打包统一格式校验：字母数字开头，只含 . _ + -
            if (!vn.isEmpty() && !vn.matches(
                    "[0-9A-Za-z][0-9A-Za-z._+-]*"))
                return Verify.failed("打包失败[版本号] versionName 格式不合法: " + vn
                        + "（只能字母数字开头，含 . _ + -，不能有空格/斜杠）");
            // 未签名包和签名包同时存在，按解包体积的两倍预留
            long need = 2 * (WorkspaceController.dirSize(ws)
                    - WorkspaceController.dirSize(new File(ws, ".snapshots"))
                    - WorkspaceController.dirSize(new File(ws, "out")));
            if (ws.getUsableSpace() < need)
                return Verify.failed("打包失败[预检] 空间不足：约需 " + (need >> 20)
                        + " MB，剩余 " + (ws.getUsableSpace() >> 20) + " MB");
            Packer.PrecheckResult preR = Packer.precheckReport(ws);
            if (!"OK".equals(preR.error))
                return Verify.failed("打包失败[" + stage + "] " + preR.error);
            for (String w : preR.warnings)
                manifestWarnings.append("\n警告: 预检 ").append(w);
            if (!vn.isEmpty() || newCode > 0) {
                stage = "改版本号";
                manifest = new File(ws, "AndroidManifest.xml");
                manifestBackup = java.nio.file.Files.readAllBytes(manifest.toPath());
                Axml.Info cur = Axml.parse(manifestBackup);
                // 按有效 versionCode（major<<32|minor）比，不只比 minor：
                // major 保留时新有效值 = major<<32|newCode
                long curEff = Axml.effectiveVersionCode(cur);
                long newEff = ((cur.versionCodeMajor < 0 ? 0L
                        : (long) cur.versionCodeMajor) << 32)
                        | (newCode & 0xffffffffL);
                if (newCode > 0 && curEff > 0 && newEff < curEff)
                    return Verify.failed("打包失败[版本号] versionCode 不能倒退：当前有效 "
                            + curEff + "（major=" + cur.versionCodeMajor
                            + " minor=" + cur.versionCode + "），传了 "
                            + newCode + "，未做任何修改");
                Axml.Edit ed = new Axml.Edit();
                if (!vn.isEmpty() && !vn.equals(cur.versionName)) ed.versionName = vn;
                if (newCode > 0 && newCode != cur.versionCode)
                    ed.versionCode = Integer.valueOf(newCode);
                if (ed.versionName != null || ed.versionCode != null) {
                    captureCheckedStrict(ws.getAbsolutePath(), manifest.getAbsolutePath());
                    Axml.EditResult er = Axml.editWithReport(manifestBackup, ed);
                    for (String w : er.warnings)
                        manifestWarnings.append("\n警告: ").append(w);
                    writeBytesAtomic(manifest, er.data);
                    manifestPatched = true;
                    // patch 落盘后复读与请求目标比对：写错/没写成
                    // 直接失败（catch 恢复原 Manifest），不拿工作区
                    // 现值当期望自证 verified
                    java.util.List<String> vp = Verify
                            .requestedVersionProblems(Axml.parse(
                                    java.nio.file.Files.readAllBytes(
                                            manifest.toPath())),
                                    vn, newCode);
                    if (!vp.isEmpty())
                        throw new Exception("改版本号后复读与请求目标"
                                + "不一致: " + vp);
                    Packer.PrecheckResult pre2 = Packer.precheckReport(ws);
                    if (!"OK".equals(pre2.error))
                        throw new Exception("改版本号后预检失败: " + pre2.error);
                    for (String w : pre2.warnings)
                        manifestWarnings.append("\n警告: 预检 ").append(w);
                }
            }
            host.checkInterrupted();
            String name = outputName == null ? "" : outputName.trim();
            name = name.replaceAll("[/\\\\]", "_");
            if (name.isEmpty()) {
                String suffix = !vn.isEmpty() ? "_" + vn.replaceAll("[^0-9A-Za-z._-]", "_")
                        : newCode > 0 ? "_vc" + newCode : "_mod";
                name = ws.getName() + suffix + ".apk";
            }
            if (!name.toLowerCase().endsWith(".apk")) name += ".apk";
            File outDir = toStorageOutput
                    ? new File(host.storageRoot(), "output") : new File(ws, "out");
            outDir.mkdirs();
            signed = Packer.uniqueFile(outDir, name);
            unsigned = Packer.uniqueUnsignedFile(outDir);
            stage = "压缩";
            Packer.ZipResult zipResult =
                    Packer.zipWorkspaceReport(ws, unsigned);
            if (!zipResult.skippedSymlinks.isEmpty())
                manifestWarnings.append("\n警告: 符号链接未打入包: ")
                        .append(zipResult.skippedSymlinks);
            // 非例行排除（用户文件/out 含非产物文件）才警告降档；
            // 例行排除（out 产物目录/.snapshots/旧签名等）只作
            // 信息记录，不进 warnings，否则打包永远无法 verified，
            // 也掩盖真正需要降档的排除项。
            if (!zipResult.excludedDowngrade.isEmpty())
                manifestWarnings.append("\n警告: 以下排除项未打入包: ")
                        .append(zipResult.excludedDowngrade);
            host.checkInterrupted();
            stage = "签名";
            Packer.SignResult signResult;
            if (ksPath != null && !ksPath.trim().isEmpty())
                signResult = Packer.signCustomWithResult(unsigned, signed,
                        ksPath.trim(), ksPass == null ? "" : ksPass,
                        alias, keyPass);
            else signResult = Packer.signWithResult(
                    host, unsigned, signed);
            host.checkInterrupted();
            long size = signed.length();
            if (size <= 0) throw new Exception("签名产物为空");
            boolean splitLeft = new File(ws, "_splits").isDirectory()
                    && !new File(ws, "_splits/.merged").exists();
            boolean manifestSplit = manifestIndicatesSplit(
                    new File(ws, "AndroidManifest.xml"));
            String unsignedNote = "";
            if (unsigned != null && unsigned.exists()
                    && !unsigned.delete())
                unsignedNote = "\n警告：未签名临时包删除失败: "
                        + unsigned.getAbsolutePath();
            unsigned = null;
            // 第4步产物验证：系统解析比对 + 签名校验 + zip 对齐复检
            // + 产物内 Manifest 复读。任一不一致报 failed（产物保留
            // 供排查、不要安装），不报打包成功；有未检项降 unverified。
            stage = "产物验证";
            java.util.List<String> checks = new ArrayList<String>();
            java.util.List<String> warns = new ArrayList<String>();
            for (String line : manifestWarnings.toString().split("\n")) {
                String w = line.replaceFirst("^警告: ", "").trim();
                if (!w.isEmpty()) warns.add(w);
            }
            if (!unsignedNote.isEmpty())
                warns.add(unsignedNote.replaceFirst("^\n警告：", ""));
            if (splitLeft)
                warns.add("这是单 base 包，split 资源/lib 在 _splits/ 未打入；需要完整包先合并 split。");
            if (manifestSplit && splitLeft)
                warns.add("Manifest 声明了 split 依赖，单 base 包安装可能报 INSTALL_FAILED_MISSING_SPLIT（缺少 split 分包）。");
            java.util.List<String> problems = new ArrayList<String>();
            java.util.List<String> unchecked = new ArrayList<String>();
            if (splitLeft) unchecked.add("split 未合并，当前只是单 base 包");
            if (!zipResult.skippedSymlinks.isEmpty())
                unchecked.add("符号链接未打入包: "
                        + zipResult.skippedSymlinks);
            // 非例行排除项（用户文件形态）未打入包：降 unverified
            // 明示，不仍报 verified；例行元数据排除不降档
            if (!zipResult.excludedDowngrade.isEmpty())
                unchecked.add("以下排除项未打入包，未验证其是否应入包: "
                        + zipResult.excludedDowngrade);
            try {
                Axml.Info expected = Axml.parse(java.nio.file.Files
                        .readAllBytes(new File(ws,
                                "AndroidManifest.xml").toPath()));
                // 期望版本号取请求目标（new_version_name/code），
                // 不取工作区 Manifest 现值：patch 写错时产物与
                // 请求不一致会被抓出降 failed，不假 verified
                Verify.applyRequestedVersion(expected, vn, newCode);
                // 产物内 Manifest 复读（逻辑层，桌面同逻辑可测）
                ZipFile zf = new ZipFile(signed);
                try {
                    ZipEntry mfEntry = zf.getEntry("AndroidManifest.xml");
                    if (mfEntry == null) {
                        problems.add("产物内缺 AndroidManifest.xml");
                    } else {
                        java.io.InputStream min =
                                zf.getInputStream(mfEntry);
                        java.io.ByteArrayOutputStream mb =
                                new java.io.ByteArrayOutputStream();
                        byte[] buf = new byte[65536]; int n;
                        while ((n = min.read(buf)) > 0)
                            mb.write(buf, 0, n);
                        min.close();
                        Axml.Info inApk = Axml.parse(mb.toByteArray());
                        Verify.SystemManifest asSys =
                                new Verify.SystemManifest();
                        asSys.pkg = inApk.pkg;
                        asSys.versionName = inApk.versionName;
                        asSys.versionCode =
                                Verify.effectiveVersionCode(inApk);
                        asSys.label = inApk.label;
                        asSys.permissions.addAll(inApk.permissions);
                        for (Axml.Comp c : inApk.components)
                            if (c.exported != null)
                                asSys.exported.put(Verify.componentKey(
                                        c.type, Verify.fullComponentName(
                                                inApk.pkg, c.name)),
                                        c.exported);
                        java.util.List<String> mp = Verify
                                .systemManifestProblems(asSys, expected,
                                        null);
                        problems.addAll(mp);
                        if (mp.isEmpty())
                            checks.add("产物内 AndroidManifest.xml 复读解析与工作区一致（包名/versionName/versionCode/应用名/权限/exported）");
                    }
                } finally { zf.close(); }
                // 系统解析产物比对（真机 getPackageArchiveInfo）
                Verify.SystemManifest sys = systemManifestOf(signed);
                if (sys == null) {
                    problems.add("系统 getPackageArchiveInfo 解析产物失败，产物可能装不上");
                } else {
                    java.util.List<String> sp = Verify
                            .systemManifestProblems(sys, expected, null);
                    problems.addAll(sp);
                    if (sp.isEmpty())
                        checks.add("系统 getPackageArchiveInfo 解析一致（包名/versionName/versionCode/应用名/权限/exported"
                                + (expected.labelIsRef
                                    ? "；应用名为资源引用，系统解析名=" + sys.label
                                    : "")
                                + (expected.versionNameIsRef
                                    ? "；versionName 为资源引用，系统解析值=" + sys.versionName
                                    : "") + "）");
                }
            } catch (Exception ve) {
                problems.add("产物 Manifest/系统解析验证异常：" + ve.getMessage());
            }
            java.util.List<String> sigProblems = Verify
                    .signatureProblems(signed, signResult.certSha256,
                            signResult.minSdkVersion);
            problems.addAll(sigProblems);
            if (sigProblems.isEmpty())
                checks.add("签名校验通过（ApkVerifier，证书指纹与签名时一致）");
            // 9.1.8 产物验证：结构化画像+ZIP/Manifest/DEX/预期包名版本/
            // 新鲜度（旧产物冒充拒绝），接生产打包链
            ApkChain.Profile chainProfile = ApkChain.profile(signed);
            Axml.Info chainExpect = null;
            try { chainExpect = Axml.parse(java.nio.file.Files.readAllBytes(
                    new File(ws, "AndroidManifest.xml").toPath()));
                Verify.applyRequestedVersion(chainExpect, vn, newCode);
            } catch (Exception ignored) {}
            java.util.List<String> chainProblems = ApkChain.verifyArtifact(
                    signed, chainExpect == null ? null : chainExpect.pkg,
                    chainExpect == null ? 0
                        : Verify.effectiveVersionCode(chainExpect),
                    buildStartMs);
            problems.addAll(chainProblems);
            if (chainProblems.isEmpty())
                checks.add("APK 链产物验证通过 " + chainProfile.summary());
            Verify.Alignment al = Verify.zipAlignment(signed);
            problems.addAll(al.problems);
            unchecked.addAll(al.unchecked);
            if (!zipResult.routineExcluded.isEmpty())
                checks.add("例行排除未打入包（工坊元数据/产物目录/旧签名）: "
                        + zipResult.routineExcluded);
            if (al.problems.isEmpty())
                checks.add("zip 对齐复检通过（.so " + al.checkedSo
                        + " 个 4096 页对齐、resources.arsc "
                        + al.checkedArsc + " 个 4 字节对齐）");
            String packMsg = "打包完成\n产物路径: " + signed.getAbsolutePath()
                    + "\n大小: " + size + " 字节"
                    + "\nSHA-256: " + TaskRules.fingerprint(signed)
                    + "\n签名别名: " + signResult.alias
                    + "\n证书 SHA-256 指纹: " + signResult.certSha256
                    + (signResult.certSubject == null ? ""
                        : "\n证书主题: " + signResult.certSubject)
                    + "\n签名方式: " + signResult.mode
                    + "，实测方案: " + signResult.schemes
                    + "，Manifest minSdk: " + signResult.minSdkVersion
                    + "（apksig minSdk: "
                    + signResult.signingMinSdkVersion + "）"
                    + (ksPath != null && !ksPath.trim().isEmpty()
                        ? "\n已用自定义 keystore 签名。" : "\n测试签名与原版不同，安装前先卸载原版。");
            String packStatus = Verify.packStatus(problems, unchecked, warns);
            checks.addAll(problems);
            checks.addAll(unchecked);
            if (Verify.FAILED.equals(packStatus)) {
                // 验证失败恢复工作区版本号，不把改过的版本留在工作区
                String restoreNote = "";
                if (manifestPatched && manifest != null
                        && manifestBackup != null) {
                    try {
                        writeBytesAtomic(manifest, manifestBackup);
                        restoreNote = "\n工作区 Manifest 已恢复原版本号";
                    } catch (Exception re) {
                        restoreNote = "\n警告：工作区 Manifest 恢复失败: "
                                + re.getMessage()
                                + "，当前可能是改过的版本号，请用快照回滚";
                    }
                }
                return Verify.resultSigning(packStatus,
                        "打包产物验证失败，不要安装（产物保留供排查）\n"
                                + packMsg + restoreNote, checks, warns,
                        ksPath != null && !ksPath.trim().isEmpty(), signResult);
            }
            recordBuildHistory(wsPath, signed.getAbsolutePath(), packStatus,
                    signResult.mode);
            return Verify.resultSigning(packStatus, packMsg, checks, warns,
                    ksPath != null && !ksPath.trim().isEmpty(), signResult);
        } catch (Exception e) {
            // 失败：恢复工作区 Manifest、删残产物；恢复/删除失败如实报告，
            // 不假装已恢复。
            String restoreNote = "";
            if (manifestPatched && manifest != null && manifestBackup != null) {
                boolean wasInterrupted = Thread.interrupted();
                try {
                    writeBytesAtomic(manifest, manifestBackup);
                    restoreNote = "（工作区 Manifest 已恢复原样）";
                } catch (Exception re) {
                    restoreNote = "（警告：工作区 Manifest 恢复失败: "
                            + re.getMessage()
                            + "，当前 Manifest 可能是改过的版本号，请用快照回滚）";
                } finally {
                    if (wasInterrupted) Thread.currentThread().interrupt();
                }
            }
            String cleanupNote = "";
            if (signed != null && signed.exists() && !signed.delete())
                cleanupNote += "（警告：残产物删除失败: "
                        + signed.getAbsolutePath() + "）";
            if (unsigned != null && unsigned.exists() && !unsigned.delete())
                cleanupNote += "（警告：未签名临时包删除失败: "
                        + unsigned.getAbsolutePath() + "）";
            if (e instanceof InterruptedException
                    || host.isCancelledCall())
                return Verify.failed("打包已取消" + restoreNote + cleanupNote);
            String m = e.getMessage();
            return Verify.failed("打包失败[" + stage + "] "
                    + (m == null ? e.getClass().getSimpleName() : m)
                    + restoreNote + cleanupNote);
        }
    }

    @JavascriptInterface
    public String packVersion(String wsPath, String oldName,
                              String newName, int newCode) {
        if ((newName == null || newName.trim().isEmpty()) && newCode <= 0)
            return Verify.failed("填新 versionName 或 versionCode");
        // 旧入口与 packApk/packApkEx 统一：产物都在工作区 out/
        return packInternal(wsPath, "", newName, newCode, "", "", "", "", false);
    }


    // Agent 打包工具：工作区重打包+测试签名到 ws/out/，回报路径大小
    @JavascriptInterface
    public String packApk(String wsPath, String outputName,
                          String newName, int newCode) {
        return packApkEx(wsPath, outputName, newName, newCode, "", "", "", "");
    }


    @JavascriptInterface
    public String packApkOld(String wsPath, String outputName,
                          String newName, int newCode) {
        // 旧入口与新入口统一：不覆盖产物、改版本前捕获、失败恢复
        return packInternal(wsPath, outputName, newName, newCode,
                "", "", "", "", false);
    }


    @JavascriptInterface
    public String logcat(String pkg, int lines) {
        try { host.checkInterrupted(); }
        catch (InterruptedException e) { return "ERROR: 已取消"; }
        if (pkg == null) pkg = "";
        if (!pkg.isEmpty() && !isValidPkg(pkg))
            return "ERROR: 包名不合法，已拒绝拼接命令";
        int n = Math.max(100, Math.min(5000, lines));
        // 包名精确 token：com.example 不匹配 com.example2
        String pattern = pkg.isEmpty() ? "AndroidRuntime|FATAL"
                : pkg.replace(".", "\\.")
                        + "([^A-Za-z0-9_.]|$)|AndroidRuntime|FATAL";
        String cmd = "logcat -d -t " + n + " | grep -i -E '" + pattern
                + "' | tail -n 200";
        try {
            MainActivity.CmdResult r = host.runSu(cmd, 30000);
            if (r.cancelled) return "ERROR: 已取消"
                    + (r.out.trim().isEmpty() ? "" : "\n" + r.out);
            String note = (r.timeout ? "（logcat 超时，以下为已输出部分）\n" : "")
                    + (r.truncated ? "（输出过长已截断）\n" : "");
            if (!r.out.trim().isEmpty()) return note + r.out;
            return r.err.trim().isEmpty() ? note : "ERROR: " + r.err.trim();
        } catch (Exception e) {
            if (host.isCancelledCall()) return "ERROR: 已取消";
            // 无 root 时退回普通 logcat（只能看本应用相关日志）
            try {
                MainActivity.CmdResult r = host.runCmd(new String[]{"sh", "-c", cmd}, 30000);
                String note = "（无 root，仅本应用日志；root 原因见首页 root 状态）\n";
                return note + (r.out.trim().isEmpty()
                        ? "（无日志）" : r.out);
            } catch (Exception e2) {
                return "ERROR: " + e.getMessage();
            }
        }
    }

    @JavascriptInterface
    public String deviceInfo() {
        try {
            JSONObject o=new JSONObject();
            o.put("model",android.os.Build.MANUFACTURER+" "+android.os.Build.MODEL);
            o.put("android",android.os.Build.VERSION.RELEASE+" (API "+android.os.Build.VERSION.SDK_INT+")");
            o.put("abi",android.os.Build.SUPPORTED_ABIS.length>0?android.os.Build.SUPPORTED_ABIS[0]:"");
            java.io.File sd=new java.io.File("/sdcard");
            o.put("storageFreeMB",sd.getFreeSpace()/1048576);
            o.put("storageTotalMB",sd.getTotalSpace()/1048576);
            android.app.ActivityManager am=(android.app.ActivityManager)host.getSystemService(host.ACTIVITY_SERVICE);
            android.app.ActivityManager.MemoryInfo mi=new android.app.ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            o.put("ramFreeMB",mi.availMem/1048576); o.put("ramTotalMB",mi.totalMem/1048576);
            return o.toString();
        } catch(Exception e){ try{ JSONObject err=new JSONObject();
            err.put("error", e.getMessage()==null?"":e.getMessage());
            return err.toString(); }catch(Exception e2){ return "{}"; } }
    }

    // 终端：普通 sh 或 root su，60 秒超时，输出截断

}

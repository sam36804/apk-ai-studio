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
public abstract class BridgeWorkspaceOpen extends BridgeDevice {
    BridgeWorkspaceOpen(MainActivity host) { super(host); }
    String packerForEntry(String ln) { return WorkspaceController.packerForEntry(ln); }
    @JavascriptInterface
    public String analyzeApk(final String path) {
        return withHeavyLock("analyze", new java.util.concurrent.Callable<String>() {
            public String call() { return analyzeApkLocked(path); }
        });
    }
    String analyzeApkLocked(String path) {
        try {
            // 重复条目同口径明确报错，不让分析看起来正常（P2-3）
            File apkF = new File(path == null ? "" : path);
            if (apkF.isFile()) {
                String dup = ZipGuard.findDuplicate(apkF);
                if (dup != null) {
                    JSONObject err = new JSONObject();
                    err.put("error", ZipGuard.duplicateError(dup));
                    return err.toString();
                }
            }
            PackageManager pm = host.getPackageManager();
            int flags = PackageManager.GET_PERMISSIONS
                    | PackageManager.GET_ACTIVITIES
                    | PackageManager.GET_SERVICES
                    | PackageManager.GET_RECEIVERS
                    | PackageManager.GET_PROVIDERS
                    | PackageManager.GET_SIGNATURES;
            PackageInfo pi = pm.getPackageArchiveInfo(path, flags);
            JSONObject o = new JSONObject();
            JSONArray analyzeWarns = new JSONArray();
            File f = new File(path);
            o.put("fileSize", f.length());
            if (pi == null) {
                o.put("degraded", true);
                analyzeWarns.put("降级报告：PackageManager 未能解析该 APK，"
                        + "包名/版本/权限/组件/证书/split 未分析（未统计），"
                        + "只有 zip 文件统计，不要当完整报告");
                o.put("splits", new JSONArray());
                o.put("splitsSource", "unknown");
                o.put("manifestSplit", manifestIndicatesSplit(f));
            }
            if (pi != null) {
                o.put("pkg", pi.packageName);
                o.put("versionName", pi.versionName);
                // 有效 versionCode（major<<32|minor），不只报 minor
                o.put("versionCode", android.os.Build.VERSION.SDK_INT >= 28
                        ? pi.getLongVersionCode() : pi.versionCode);
                if (pi.applicationInfo != null) {
                    o.put("minSdk", pi.applicationInfo.minSdkVersion);
                    o.put("targetSdk", pi.applicationInfo.targetSdkVersion);
                }
                JSONArray perms = new JSONArray();
                if (pi.requestedPermissions != null)
                    for (String p : pi.requestedPermissions) perms.put(p);
                o.put("permissions", perms);
                JSONArray danger = new JSONArray();
                String[] dangerNames = {"READ_SMS","SEND_SMS","READ_CONTACTS",
                    "ACCESS_FINE_LOCATION","RECORD_AUDIO","CAMERA",
                    "READ_EXTERNAL_STORAGE","WRITE_EXTERNAL_STORAGE",
                    "READ_PHONE_STATE","CALL_PHONE","SYSTEM_ALERT_WINDOW",
                    "REQUEST_INSTALL_PACKAGES","MANAGE_EXTERNAL_STORAGE",
                    "QUERY_ALL_PACKAGES","BIND_ACCESSIBILITY_SERVICE"};
                if (pi.requestedPermissions != null)
                    for (String p : pi.requestedPermissions)
                        for (String d : dangerNames)
                            if (p.endsWith(d)) danger.put(p);
                o.put("dangerousPermissions", danger);
                o.put("activities", pi.activities == null ? 0 : pi.activities.length);
                JSONArray actNames = new JSONArray();
                if (pi.activities != null)
                    for (android.content.pm.ActivityInfo a : pi.activities)
                        if (actNames.length() < 200) actNames.put(a.name);
                o.put("activityNames", actNames);
                o.put("services", pi.services == null ? 0 : pi.services.length);
                o.put("receivers", pi.receivers == null ? 0 : pi.receivers.length);
                o.put("providers", pi.providers == null ? 0 : pi.providers.length);
                JSONArray sigs = new JSONArray();
                if (pi.signatures != null)
                    for (android.content.pm.Signature sig : pi.signatures) {
                        byte[] digest = MessageDigest.getInstance("SHA-256")
                                .digest(sig.toByteArray());
                        StringBuilder hex = new StringBuilder();
                        for (byte bb : digest) hex.append(String.format("%02X", bb));
                        sigs.put(hex.toString());
                    }
                o.put("certSha256", sigs);
                o.put("signatures", sigs);
                JSONArray svc = new JSONArray(), rcv = new JSONArray(), prv = new JSONArray();
                if (pi.services != null) for (android.content.pm.ServiceInfo x : pi.services) svc.put(x.name);
                if (pi.receivers != null) for (android.content.pm.ActivityInfo x : pi.receivers) rcv.put(x.name);
                if (pi.providers != null) for (android.content.pm.ProviderInfo x : pi.providers) prv.put(x.name);
                o.put("serviceNames", svc); o.put("receiverNames", rcv); o.put("providerNames", prv);
                JSONObject levels = new JSONObject();
                if (pi.requestedPermissions != null)
                    for (String perm : pi.requestedPermissions) {
                        try {
                            android.content.pm.PermissionInfo pinf =
                                    pm.getPermissionInfo(perm, 0);
                            int lvl = pinf.protectionLevel
                                    & android.content.pm.PermissionInfo.PROTECTION_MASK_BASE;
                            levels.put(perm, lvl == 1 ? "dangerous"
                                    : lvl == 2 ? "signature"
                                    : lvl == 3 ? "signatureOrSystem" : "normal");
                        } catch (Exception e) { levels.put(perm, "unknown"); }
                    }
                o.put("permissionLevels", levels);
                // splits 来源：先 APK 本身（archive），为空时用同包名已安装
                // 应用兜底并标明来源（已装版本可能与分析文件不同，不冒充）。
                JSONArray sp = new JSONArray();
                String splitsSource = "none";
                if (pi.applicationInfo != null
                        && pi.applicationInfo.splitSourceDirs != null
                        && pi.applicationInfo.splitSourceDirs.length > 0) {
                    for (String x : pi.applicationInfo.splitSourceDirs) sp.put(x);
                    splitsSource = "archive";
                } else {
                    String[] installed = installedSplits(pi.packageName);
                    if (installed.length > 0) {
                        for (String x : installed) sp.put(x);
                        splitsSource = "installed";
                    }
                }
                o.put("splits", sp);
                o.put("splitsSource", splitsSource);
                boolean manifestSplit = manifestIndicatesSplit(new File(path));
                o.put("manifestSplit", manifestSplit);
                String fn = new File(path).getName().toLowerCase();
                o.put("isSplitApk", manifestSplit
                        || fn.matches("split(_config)?[._].*\\.apk")
                        || fn.matches("config\\..*\\.split\\.apk"));
            }
            // zip 内容统计
            ZipFile zip = new ZipFile(path);
            int dex = 0, so = 0, assets = 0, res = 0, total = 0;
            JSONArray soList = new JSONArray();
            JSONArray assetList = new JSONArray();
            String framework = "原生";
            long uncompressed = 0;
            java.util.TreeSet<String> abiSet = new java.util.TreeSet<String>();
            ArrayList<String> bigNames = new ArrayList<String>();
            ArrayList<Long> bigSizes = new ArrayList<Long>();
            String packer = "";
            JSONArray packerEvidence = new JSONArray();
            JSONArray dexList = new JSONArray();
            Enumeration<? extends ZipEntry> en = zip.entries();
            while (en.hasMoreElements()) {
                host.checkInterrupted();
                ZipEntry e = en.nextElement();
                String n = e.getName();
                total++;
                if (e.getSize() > 0) {
                    uncompressed += e.getSize();
                    int ins = 0;
                    while (ins < bigSizes.size() && bigSizes.get(ins) >= e.getSize()) ins++;
                    if (ins < 10) { bigNames.add(ins, n); bigSizes.add(ins, e.getSize());
                        if (bigNames.size() > 10) { bigNames.remove(10); bigSizes.remove(10); } }
                }
                if (n.startsWith("lib/")) { String[] parts = n.split("/");
                    if (parts.length > 2) abiSet.add(parts[1]); }
                if (n.endsWith(".dex")) {
                    dex++;
                    JSONObject d = new JSONObject();
                    d.put("name", n);
                    d.put("size", e.getSize());
                    dexList.put(d);
                }
                String ln = n.toLowerCase();
                // 证据只收真正命中加固特征的那一条，且与首个判定一致；
                // 不再把任意含 lib/sec/shell 的文件都算证据。
                String matchedPacker = packerForEntry(ln);
                if (matchedPacker != null) {
                    if (packer.isEmpty()) packer = matchedPacker;
                    if (matchedPacker.equals(packer)
                            && packerEvidence.length() < 10) {
                        boolean dup = false;
                        for (int i = 0; i < packerEvidence.length(); i++)
                            if (packerEvidence.optString(i).equals(n)) dup = true;
                        if (!dup) packerEvidence.put(n);
                    }
                }
                if (n.endsWith(".so")) {
                    so++;
                    if (soList.length() < 50) soList.put(n);
                    if (n.contains("libflutter")) framework = "Flutter";
                    else if (n.contains("libunity") || n.contains("libil2cpp"))
                        framework = "Unity";
                    else if (n.contains("libreactnative") || n.contains("libhermes"))
                        framework = "React Native";
                    else if (n.contains("libmonodroid") || n.contains("libxamarin"))
                        framework = "Xamarin/.NET";
                    else if (n.contains("libcocos2d")) framework = "Cocos";
                }
                else if (n.startsWith("assets/")) {
                    assets++;
                    if (assetList.length() < 50 && !e.isDirectory())
                        assetList.put(n);
                } else if (n.startsWith("res/")) res++;
            }
            // Manifest 结构化信息（入口/Application/属性）
            try {
                ZipEntry mfEntry = zip.getEntry("AndroidManifest.xml");
                if (mfEntry != null) {
                    InputStream min = zip.getInputStream(mfEntry);
                    java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                    byte[] buf = new byte[65536]; int n;
                    while ((n = min.read(buf)) > 0) bos.write(buf, 0, n);
                    min.close();
                    Axml.Info in = Axml.parse(bos.toByteArray());
                    o.put("entryActivity", in.entryActivity);
                    o.put("applicationClass", in.applicationClass);
                    o.put("debuggable", in.debuggable);
                    o.put("allowBackup", in.allowBackup);
                    o.put("label", in.label);
                } else {
                    o.put("degraded", true);
                    analyzeWarns.put("降级报告：APK 内无 AndroidManifest.xml，"
                            + "入口/Application/label 未分析");
                }
            } catch (Exception e) {
                o.put("degraded", true);
                analyzeWarns.put("降级报告：Manifest 结构化解析失败（"
                        + e.getMessage() + "），入口/Application/label 未分析");
            }
            if (analyzeWarns.length() > 0) o.put("warnings", analyzeWarns);
            zip.close();
            o.put("packerEvidence", packerEvidence);
            o.put("entries", total);
            o.put("dexCount", dex);
            o.put("soCount", so);
            o.put("soList", soList);
            o.put("assetsCount", assets);
            o.put("assetList", assetList);
            o.put("resCount", res);
            o.put("framework", framework);
            o.put("packer", packer);
            o.put("dexList", dexList);
            o.put("uncompressedSize", uncompressed);
            JSONArray abiList = new JSONArray();
            for (String a : abiSet) abiList.put(a);
            o.put("abiList", abiList);
            JSONArray bigList = new JSONArray();
            for (int i = 0; i < bigNames.size(); i++) {
                JSONObject b = new JSONObject();
                b.put("name", bigNames.get(i)); b.put("size", bigSizes.get(i));
                bigList.put(b);
            }
            o.put("largestFiles", bigList);
            return o.toString();
        } catch (InterruptedException e) {
            return "ERROR: 已取消";
        } catch (Exception e) {
            try {
                JSONObject err = new JSONObject();
                err.put("error", e.getMessage() == null
                        ? e.getClass().getSimpleName() : e.getMessage());
                return err.toString();
            } catch (Exception e2) { return "{\"error\":\"analyze failed\"}"; }
        }
    }


    @JavascriptInterface
    public String analyzeWorkspace(final String ws) {
        return withHeavyLock("analyze", new java.util.concurrent.Callable<String>() {
            public String call() { return analyzeWorkspaceLocked(ws); }
        });
    }
    String analyzeWorkspaceLocked(String ws) {
        try {
            File root = new File(ws);
            if (!root.isDirectory()) return "{\"error\":\"工作区不存在\"}";
            JSONObject o = new JSONObject();
            JSONArray wsWarns = new JSONArray();
            String mi = manifestInfo(ws);
            if (!mi.startsWith("ERROR")) {
                JSONObject m = new JSONObject(mi);
                Iterator<String> ks = m.keys();
                while (ks.hasNext()) { String k = ks.next(); o.put(k, m.get(k)); }
                JSONArray mw = m.optJSONArray("warnings");
                if (mw != null) for (int i = 0; i < mw.length(); i++)
                    wsWarns.put(mw.optString(i));
            } else {
                o.put("degraded", true);
                wsWarns.put("降级报告：Manifest 未分析成功（"
                        + mi.replaceFirst("^ERROR:\\s*", "")
                        + "），包名/版本/权限/组件未统计（未分析），不要当完整报告");
            }
            int dex = 0, so = 0, assets = 0, res = 0, total = 0;
            long uncompressed = 0;
            JSONArray dexList = new JSONArray(), soList = new JSONArray(), assetList = new JSONArray();
            java.util.TreeSet<String> abiSet = new java.util.TreeSet<String>();
            String framework = "原生", packer = "";
            JSONArray packerEvidence = new JSONArray();
            java.util.ArrayDeque<File> stack = new java.util.ArrayDeque<File>();
            stack.push(root);
            java.util.Set<String> visitedDirs =
                    new java.util.HashSet<String>();
            int symlinkSkipped = 0;
            while (!stack.isEmpty()) {
                host.checkInterrupted();
                File cur = stack.pop();
                // 符号链接成环/重复目录不跟随、不重复计数
                if (!visitedDirs.add(cur.getCanonicalPath())) continue;
                File[] fs = cur.listFiles();
                if (fs == null) continue;
                for (File f : fs) {
                    String rel = root.toPath().relativize(f.toPath()).toString().replace('\\', '/');
                    if (rel.startsWith(".snapshots") || rel.startsWith("out/") || rel.equals("out")
                            || rel.startsWith("_splits")) continue;
                    if (isSymlink(f)) { symlinkSkipped++; continue; }
                    if (f.isDirectory()) { stack.push(f); continue; }
                    total++; uncompressed += f.length();
                    String ln = rel.toLowerCase(java.util.Locale.ROOT);
                    if (rel.startsWith("lib/")) { String[] pp = rel.split("/"); if (pp.length > 2) abiSet.add(pp[1]); }
                    if (ln.endsWith(".dex")) { dex++; JSONObject d = new JSONObject(); d.put("name", rel); d.put("size", f.length()); dexList.put(d); }
                    String mp = packerForEntry(ln);
                    if (mp != null) { if (packer.isEmpty()) packer = mp;
                        if (mp.equals(packer) && packerEvidence.length() < 10) packerEvidence.put(rel); }
                    if (ln.endsWith(".so")) { so++; if (soList.length() < 50) soList.put(rel);
                        if (ln.contains("libflutter")) framework = "Flutter";
                        else if (ln.contains("libunity") || ln.contains("libil2cpp")) framework = "Unity";
                        else if (ln.contains("libreactnative") || ln.contains("libhermes")) framework = "React Native";
                        else if (ln.contains("libmonodroid") || ln.contains("libxamarin")) framework = "Xamarin/.NET";
                        else if (ln.contains("libcocos2d")) framework = "Cocos";
                    } else if (rel.startsWith("assets/")) { assets++; if (assetList.length() < 50) assetList.put(rel); }
                    else if (rel.startsWith("res/")) res++;
                }
            }
            o.put("workspace", ws); o.put("entries", total); o.put("dexCount", dex);
            o.put("soCount", so); o.put("soList", soList); o.put("assetsCount", assets);
            o.put("assetList", assetList); o.put("resCount", res); o.put("framework", framework);
            o.put("packer", packer); o.put("packerEvidence", packerEvidence); o.put("dexList", dexList);
            o.put("uncompressedSize", uncompressed);
            JSONArray abiList = new JSONArray(); for (String a : abiSet) abiList.put(a);
            o.put("abiList", abiList);
            File splitsDir = new File(root, "_splits");
            JSONArray sp = new JSONArray();
            File[] sfs = splitsDir.listFiles();
            if (sfs != null) for (File f : sfs) if (f.isDirectory()) sp.put(f.getName());
            o.put("splits", sp); o.put("splitsSource", sp.length() > 0 ? "workspace" : "none");
            o.put("manifestSplit",
                    manifestIndicatesSplit(new File(root, "AndroidManifest.xml")));
            if (symlinkSkipped > 0)
                wsWarns.put("工作区含 " + symlinkSkipped
                        + " 个符号链接，未跟随统计（防成环/指到区外）");
            wsWarns.put("报告由当前工作区文件重新分析（Manifest/dex/so/assets/res/框架/加固）；证书与已安装 splits 不在此列");
            o.put("warnings", wsWarns);
            return o.toString();
        } catch (InterruptedException e) { return "ERROR: 已取消"; }
        catch (Exception e) {
            try { JSONObject err = new JSONObject(); err.put("error", String.valueOf(e.getMessage())); return err.toString(); }
            catch (Exception e2) { return "{\"error\":\"analyzeWorkspace failed\"}"; }
        }
    }

    File workspaceRoot() {
        File root = new File(host.storageRoot(), "projects");
        root.mkdirs();
        return root;
    }

    @JavascriptInterface
    public String openWorkspace(String apkPath, String pkg) {
        return openWorkspaceInternal(apkPath, pkg, false);
    }

    @JavascriptInterface
    public String reopenWorkspace(String apkPath, String pkg) {
        return openWorkspaceInternal(apkPath, pkg, true);
    }

    /**
     * 解包串行化：同一工作区同时只解一个包。快速切换 APK 时 JS 取消旧
     * 解包，新解包在锁上可中断等待，旧解包确认退出（不再落盘）后新解包
     * 才进，最终工作区与最后选择一致；等待中被取消则不解包直接返回。
     */
    String openWorkspaceInternal(String apkPath, String pkg,
                                         boolean force) {
        String safePkg = pkg == null ? ""
                : pkg.replaceAll("[^A-Za-z0-9_.-]", "_");
        if (safePkg.isEmpty() || safePkg.contains(".."))
            return "ERROR: 包名不合法";
        File dir = new File(workspaceRoot(), safePkg);
        java.util.concurrent.locks.ReentrantLock lock =
                wsLockFor(dir.getAbsolutePath());
        try { lock.lockInterruptibly(); }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "ERROR: 已取消（等待同工作区解包锁时取消，未解包）";
        }
        try { return openWorkspaceLocked(apkPath, pkg, force); }
        finally { lock.unlock(); }
    }
    String openWorkspaceLocked(String apkPath, String pkg,
                                       boolean force) {
        File staging = null;
        try {
            String safePkg = pkg.replaceAll("[^A-Za-z0-9_.-]", "_");
            if (safePkg.isEmpty() || safePkg.contains(".."))
                return "ERROR: 包名不合法";
            File dir = new File(workspaceRoot(), safePkg);
            // 崩溃恢复优先：整体替换窗口崩溃时 bak 是唯一副本，
            // 先恢复/合并保留项，绝不先 cleanup 把 bak 删掉。
            String recoverNote = recoverReplaceBak(safePkg, dir);
            File marker = new File(dir, ".opened");
            File apk = new File(apkPath);
            String stamp = apkPath + "\n" + apk.length() + "\n"
                    + apk.lastModified();
            if (marker.exists() && !force) {
                String old = new String(java.nio.file.Files.readAllBytes(
                        marker.toPath()), "UTF-8").trim();
                if (old.equals(stamp)) return dir.getAbsolutePath();
                if (!old.contains("\n") && old.equals(apkPath)) {
                    writeBytesAtomic(marker, stamp.getBytes("UTF-8"));
                    return dir.getAbsolutePath();
                }
                return "STALE\n" + dir.getAbsolutePath()
                        + "\n源 APK 已变化（路径/大小/时间与上次解包不同）";
            }
            if (lexists(dir)) { String m=mutationGuard("open_workspace",dir.getAbsolutePath()); if(m==null)captureChecked(dir.getAbsolutePath()); }
            // 临时目录解包、整体替换：旧文件（含新版已移除的残留）
            // 不进新工作区，基线只算本次解包清单。保留 .snapshots/out
            // （快照与产物不是 APK 内容），_splits 随旧目录删除防残留。
            cleanupStaleStaging(safePkg);
            staging = new File(workspaceRoot(), safePkg + ".tmp-open-"
                    + System.nanoTime());
            staging.mkdirs();
            java.util.List<String> extracted = extractZipTo(apkPath, staging);
            writeOrigHashes(staging, extracted);
            writeBytesAtomic(new File(staging, ".opened"),
                    stamp.getBytes("UTF-8"));
            host.checkInterrupted();
            // 整体替换会删旧工作区全部非保留内容：无 active 快照
            // 覆盖时先把用户文件备份到保留目录，备份失败不替换，
            // 绝不静默删用户新增/修改文件。
            String backupNote = backupBeforeReplace(dir, safePkg);
            host.checkInterrupted();
            Packer.swapDirPreserving(staging, dir,
                    new String[]{".snapshots", "out"});
            staging = null; // 已换入
            origHashCache.remove(dir.getAbsolutePath());
            shaCache.clear();
            // 返回首行恒为工作区路径；说明只在 force 时附带
            // （普通打开的前端把整串当路径，附说明会污染 wsPath；
            // 非 force 的备份路径写在备份旁的说明文件里备查）。
            String notes = (recoverNote + backupNote).trim();
            return dir.getAbsolutePath()
                    + (force && !notes.isEmpty() ? "\n" + notes : "");
        } catch (InterruptedException e) {
            return "ERROR: 已取消（原工作区未动，暂存已清理）";
        } catch (Exception e) {
            if (host.isCancelledCall())
                return "ERROR: 已取消（原工作区未动，暂存已清理）";
            return "ERROR: " + e.getMessage();
        } finally {
            if (staging != null) Packer.deleteTree(staging);
        }
    }

    /**
     * 清理同包名崩溃残留暂存目录（调用方已持工作区锁）。
     * 只删可重建的暂存/复制临时目录；.replace-bak- 是崩溃恢复
     * 的唯一副本，由 recoverReplaceBak 先恢复、确认主目录完整
     * 后才清，这里绝不删。
     */
    void cleanupStaleStaging(String safePkg) {
        File[] kids = workspaceRoot().listFiles();
        if (kids == null) return;
        for (File k : kids) {
            String n = k.getName();
            if (n.startsWith(safePkg + ".tmp-open-")
                    || n.startsWith(safePkg + ".tmp-merge-")
                    || n.startsWith(safePkg + ".replace-tmp-"))
                Packer.deleteTree(k);
        }
    }


    /** 主目录是否完整工作区（目录 + .opened + .orig_hashes）。 */
    boolean isCompleteWs(File dir) { return WorkspaceController.isCompleteWs(dir); }

    String backupTimestamp() { return WorkspaceController.backupTimestamp(); }

    /** 在 parent 下建唯一子目录（mkdir 占位），失败返回 null。 */
    File uniqueChildDir(File parent, String base) {
        return WorkspaceController.uniqueChildDir(parent, base);
    }

    /** 移动一项（改名优先，失败复制+删源），失败抛错不静默。 */
    void moveItem(File src, File dst) throws Exception {
        File parent = dst.getAbsoluteFile().getParentFile();
        if (parent != null) parent.mkdirs();
        if (src.renameTo(dst) && lexists(dst)) return;
        Packer.copyTree(src, dst);
        if (!lexists(dst))
            throw new java.io.IOException("移动后目标不存在: " + dst);
        if (!Packer.deleteTree(src))
            throw new java.io.IOException(
                    "已复制到 " + dst + "，但源删除失败: " + src);
    }

    /**
     * 把 bak 的保留项（.snapshots/out）合并进主目录：主目录缺的
     * 整项搬入，两边都有的逐子项搬缺的；同名冲突保留 bak 不删。
     * 返回 true 表示 bak 保留项已全部合并（bak 可删）。
     */
    boolean mergePreserveInto(File bak, File dir)
            throws Exception {
        boolean complete = true;
        String[] names = {".snapshots", "out"};
        for (String name : names) {
            File oldItem = new File(bak, name);
            if (!lexists(oldItem)) continue;
            File newItem = new File(dir, name);
            if (!lexists(newItem)) {
                moveItem(oldItem, newItem);
            } else if (oldItem.isDirectory() && !isSymlink(oldItem)
                    && newItem.isDirectory() && !isSymlink(newItem)) {
                File[] kids = oldItem.listFiles();
                if (kids == null) { complete = false; continue; }
                for (File kid : kids) {
                    File dest = new File(newItem, kid.getName());
                    if (!lexists(dest)) moveItem(kid, dest);
                    else complete = false; // 同名冲突，bak 保留
                }
            } else {
                complete = false;
            }
        }
        return complete;
    }

    /**
     * 崩溃恢复（调用方已持工作区锁）：整体替换在 dir-&gt;bak 与
     * staging-&gt;dir 之间崩溃时 bak 是唯一副本。主目录缺失/不完整
     * 先恢复 bak（不完整主目录整体挪开保留、不删除）；主目录
     * 完整才合并 bak 保留项后清旧 bak。绝不先删 bak。
     * 返回说明（可能为空串），恢复失败抛错且两者都保留。
     */
    String recoverReplaceBak(String safePkg, File dir)
            throws Exception {
        File[] kids = workspaceRoot().listFiles();
        if (kids == null) return "";
        java.util.List<File> baks = new ArrayList<File>();
        for (File k : kids)
            if (k.getName().startsWith(safePkg + ".replace-bak-"))
                baks.add(k);
        if (baks.isEmpty()) return "";
        java.util.Collections.sort(baks,
                new java.util.Comparator<File>() {
                    public int compare(File a, File b) {
                        long d = b.lastModified() - a.lastModified();
                        if (d != 0) return d > 0 ? 1 : -1;
                        return b.getName().compareTo(a.getName());
                    }
                });
        StringBuilder note = new StringBuilder();
        if (!isCompleteWs(dir)) {
            File newest = baks.get(0);
            if (!newest.isDirectory() || isSymlink(newest)) {
                note.append("发现旧备份但主目录不完整，未自动恢复/删除，")
                        .append("备份保留在: ")
                        .append(newest.getAbsolutePath()).append("\n");
                return note.toString();
            }
            if (lexists(dir)) {
                String ts = backupTimestamp();
                File aside = null;
                for (int i = 0; i < 100 && aside == null; i++) {
                    File cand = new File(workspaceRoot(), safePkg
                            + ".recovered-incomplete-" + ts
                            + (i == 0 ? "" : "-" + i));
                    if (!lexists(cand)) aside = cand;
                }
                if (aside == null || !dir.renameTo(aside))
                    throw new java.io.IOException(
                            "主目录不完整且挪开失败，未恢复备份"
                            + "（两者都保留）: 主目录=" + dir
                            + " 备份=" + newest);
                if (!newest.renameTo(dir)) {
                    boolean back = aside.renameTo(dir);
                    throw new java.io.IOException(
                            "崩溃备份恢复失败，备份保留在: " + newest
                            + "，不完整主目录"
                            + (back ? "已挪回原处"
                                    : "保留在: " + aside));
                }
                File snapDir = new File(dir, ".snapshots");
                File stashed = null;
                if (!lexists(snapDir) || (snapDir.isDirectory()
                        && !isSymlink(snapDir))) {
                    snapDir.mkdirs();
                    File dest = new File(snapDir,
                            ".recovered-incomplete-" + ts);
                    if (!lexists(dest) && aside.renameTo(dest))
                        stashed = dest;
                }
                note.append("已从崩溃备份恢复工作区；不完整主目录保留在: ")
                        .append(stashed != null
                                ? stashed.getAbsolutePath()
                                : aside.getAbsolutePath())
                        .append("\n");
            } else {
                if (!newest.renameTo(dir))
                    throw new java.io.IOException(
                            "崩溃备份恢复失败，备份保留在: " + newest
                            + "，未打开以免误删");
                note.append("已从崩溃备份恢复工作区（主目录曾缺失）: ")
                        .append(dir.getAbsolutePath()).append("\n");
            }
            baks.remove(0);
            origHashCache.remove(dir.getAbsolutePath());
        }
        if (isCompleteWs(dir)) {
            for (File bak : baks) {
                boolean merged = bak.isDirectory() && !isSymlink(bak)
                        ? mergePreserveInto(bak, dir) : true;
                if (!merged) {
                    note.append("旧备份含与主目录冲突的保留项，未删除，保留在: ")
                            .append(bak.getAbsolutePath()).append("\n");
                } else if (!Packer.deleteTree(bak)) {
                    note.append("旧备份删除失败，保留在: ")
                            .append(bak.getAbsolutePath()).append("\n");
                } else {
                    note.append("已清理旧崩溃备份（主目录完整）: ")
                            .append(bak.getName()).append("\n");
                }
            }
        } else if (!baks.isEmpty()) {
            note.append("主目录仍不完整，旧备份保留未删: ")
                    .append(baks).append("\n");
        }
        return note.toString();
    }

    /**
     * 整体替换前备份旧工作区用户文件到保留目录
     * （.snapshots/.force-reopen-&lt;ts&gt;，随 .snapshots 保留；
     * .snapshots 不可用时放工作区根同级）。有基线哈希时只备份
     * 新增/修改/链接/用户空目录；无基线无法辨识时整区备份
     * （除 .snapshots/out 防递归）；已有 active 快照整区捕获时
     * 只补快照排除的 _splits。备份失败抛错，调用方不替换。
     * 返回说明（备份路径等），无可备份内容也明示。
     */
    String backupBeforeReplace(File dir, String safePkg)
            throws Exception {
        if (!lexists(dir)) return "";
        String ts = backupTimestamp();
        if (!dir.isDirectory() || isSymlink(dir)) {
            File dest = null;
            for (int i = 0; i < 100 && dest == null; i++) {
                File cand = new File(workspaceRoot(), safePkg
                        + ".force-reopen-" + ts
                        + (i == 0 ? "" : "-" + i));
                if (!lexists(cand)) dest = cand;
            }
            if (dest == null)
                throw new java.io.IOException(
                        "取不到备份路径，未替换: " + dir);
            Packer.copyTree(dir, dest);
            if (!lexists(dest))
                throw new java.io.IOException(
                        "备份后目标不存在，未替换: " + dest);
            return "替换前已备份原工作区路径（文件/链接）到: "
                    + dest.getAbsolutePath() + "\n";
        }
        File hf = new File(dir, ".orig_hashes");
        java.util.Map<String, String> orig = null;
        java.util.Map<String, Long> sizes = null;
        if (hf.isFile() && !isSymlink(hf)) {
            orig = origHashes(dir);
            sizes = origSizes(dir);
            if (orig.isEmpty()) orig = null;
        }
        Snapshot.Active a = activeSnap.current();
        boolean activeCovering = !a.isEmpty()
                && insideActiveWs(a, dir.getAbsolutePath());
        java.util.List<String> rels = new ArrayList<String>();
        java.util.List<String> candDirs = new ArrayList<String>();
        java.util.List<String> unbacked = new ArrayList<String>();
        long[] total = {0L};
        boolean[] splitsSkipped = {false};
        boolean splitsOnly = false;
        if (orig == null && activeCovering) {
            File splits = new File(dir, "_splits");
            if (!lexists(splits))
                return "已有 active 快照捕获旧工作区，未另行备份用户文件\n";
            rels.add("_splits");
            total[0] = dirSize(splits);
            splitsOnly = true;
        } else {
            java.util.Set<String> origDirs =
                    new java.util.HashSet<String>();
            if (orig != null) for (String key : orig.keySet()) {
                int slash = key.lastIndexOf('/');
                while (slash > 0) {
                    origDirs.add(key.substring(0, slash));
                    slash = key.lastIndexOf('/', slash - 1);
                }
            }
            scanBackup(dir, "", orig, sizes, origDirs, rels,
                    candDirs, unbacked, total, splitsSkipped);
        }
        if (rels.isEmpty() && candDirs.isEmpty()) {
            String n = orig == null
                    ? "旧工作区除保留的 .snapshots/out 外无内容，未备份"
                    : "旧工作区无用户新增/修改文件，未备份";
            if (splitsSkipped[0])
                n += "（_splits 未备份，可重新解包）";
            if (!unbacked.isEmpty())
                n += "\n警告: 以下特殊文件无法备份、替换后将消失: "
                        + unbacked;
            return n + "\n";
        }
        long usable = workspaceRoot().getUsableSpace();
        if (usable > 0 && total[0] > usable)
            throw new java.io.IOException("备份空间不足（需约 "
                    + total[0] + " 字节，可用 " + usable
                    + " 字节），未替换、旧工作区未动");
        File snapDir = new File(dir, ".snapshots");
        File backupDir = null;
        if (!lexists(snapDir) || (snapDir.isDirectory()
                && !isSymlink(snapDir))) {
            snapDir.mkdirs();
            backupDir = uniqueChildDir(snapDir, ".force-reopen-" + ts);
        }
        if (backupDir == null)
            backupDir = uniqueChildDir(workspaceRoot(),
                    safePkg + ".force-reopen-" + ts);
        if (backupDir == null)
            throw new java.io.IOException(
                    "取不到备份目录，未替换: " + dir);
        for (String rel : rels) {
            host.checkInterrupted();
            File src = new File(dir, rel);
            File dst = new File(backupDir, rel);
            Packer.copyTree(src, dst);
            if (!lexists(dst))
                throw new java.io.IOException("备份后文件不存在，未替换: "
                        + rel + " 备份在: " + backupDir);
            if (src.isFile() && !isSymlink(src)
                    && dst.length() != src.length())
                throw new java.io.IOException(
                        "备份校验失败（大小不一致），未替换: " + rel
                        + " 备份在: " + backupDir);
        }
        for (String d : candDirs) new File(backupDir, d).mkdirs();
        String note;
        if (splitsOnly) {
            note = "已有 active 快照捕获旧工作区；快照排除的 "
                    + "_splits 已备份到: "
                    + backupDir.getAbsolutePath() + "\n";
        } else if (orig == null) {
            note = "无法辨识解包产物与用户文件（无基线哈希），"
                    + "已整区备份旧工作区（除 .snapshots/out）"
                    + rels.size() + " 项/" + total[0] + " 字节到: "
                    + backupDir.getAbsolutePath() + "\n";
        } else {
            note = "替换前已备份用户新增/修改文件 " + rels.size()
                    + " 个（" + total[0] + " 字节）到: "
                    + backupDir.getAbsolutePath()
                    + "（.snapshots/out 随工作区保留"
                    + (splitsSkipped[0]
                            ? "；_splits 未备份，可重新解包" : "")
                    + "）\n";
        }
        if (!unbacked.isEmpty())
            note += "警告: 以下特殊文件无法备份、替换后将消失: "
                    + unbacked + "\n";
        try {
            writeBytesAtomic(new File(backupDir.getParentFile(),
                    backupDir.getName() + ".txt"),
                    ("强制重开/整体替换前备份\n来源工作区: "
                            + dir.getAbsolutePath() + "\n" + note)
                            .getBytes("UTF-8"));
        } catch (Exception ignored) {}
        return note;
    }

    /** 扫描旧工作区收集待备份相对路径（不跟随链接）。 */
    void scanBackup(File dir, String prefix,
            java.util.Map<String, String> orig,
            java.util.Map<String, Long> sizes,
            java.util.Set<String> origDirs,
            java.util.List<String> rels,
            java.util.List<String> candDirs,
            java.util.List<String> unbacked, long[] total,
            boolean[] splitsSkipped) throws Exception {
        File[] kids = dir.listFiles();
        if (kids == null)
            throw new java.io.IOException(
                    "无法列出旧工作区目录，未备份也未替换: " + dir);
        java.util.Arrays.sort(kids);
        for (File f : kids) {
            host.checkInterrupted();
            String name = f.getName();
            String rel = prefix.isEmpty() ? name : prefix + "/" + name;
            if (prefix.isEmpty() && (name.equals(".snapshots")
                    || name.equals("out")))
                continue;
            if (prefix.isEmpty() && name.equals("_splits")
                    && orig != null) {
                splitsSkipped[0] = true;
                continue;
            }
            if (isSymlink(f)) {
                rels.add(rel);
            } else if (f.isDirectory()) {
                if (orig != null && !origDirs.contains(rel))
                    candDirs.add(rel);
                scanBackup(f, rel, orig, sizes, origDirs, rels,
                        candDirs, unbacked, total, splitsSkipped);
            } else if (f.isFile()) {
                if (orig == null) {
                    rels.add(rel);
                    total[0] += f.length();
                } else if (rel.equals(".opened")
                        || rel.equals(".orig_hashes")) {
                    continue;
                } else if (!orig.containsKey(rel)) {
                    rels.add(rel);
                    total[0] += f.length();
                } else {
                    Long sz = sizes == null ? null : sizes.get(rel);
                    boolean modified = (sz != null
                            && sz.longValue() != f.length())
                            || !sha256(f).equals(orig.get(rel));
                    if (modified) {
                        rels.add(rel);
                        total[0] += f.length();
                    }
                }
            } else {
                unbacked.add(rel);
            }
        }
    }

    /**
     * 解包 zip 到 staging（须为空目录），返回解出的相对路径清单。
     * 越界条目/重复条目直接报错，不静默跳过/覆盖。
     */
    java.util.List<String> extractZipTo(String apkPath, File staging)
            throws Exception {
        java.util.List<String> extracted = new ArrayList<String>();
        java.util.Set<String> seen = new java.util.HashSet<String>();
        String canon = staging.getCanonicalPath();
        ZipFile zip = new ZipFile(apkPath);
        try {
            // 预检一遍中央目录：条目数/单条目/解压总量/压缩比
            // 闸门 + 磁盘余量，超限在写任何文件前拒绝明示。
            java.util.List<ZipEntry> entries =
                    new ArrayList<ZipEntry>();
            ZipGuard.Budget budget = new ZipGuard.Budget();
            Enumeration<? extends ZipEntry> en = zip.entries();
            while (en.hasMoreElements()) {
                host.checkInterrupted();
                ZipEntry e = en.nextElement();
                // 重复条目预检阶段拒绝（写任何文件前），与索引/
                // 校验同口径统一文案（P2-3）
                ZipGuard.checkNoDuplicate(seen, e.getName());
                budget.checkDeclared(e.getName(),
                        e.isDirectory() ? 0 : e.getSize(),
                        e.getCompressedSize());
                entries.add(e);
            }
            ZipGuard.checkDisk(staging, budget.declaredTotal());
            try {
                for (ZipEntry e : entries) {
                    host.checkInterrupted();
                    String name = e.getName();
                    File out = new File(staging, name);
                    String outCanon = out.getCanonicalPath();
                    if (!outCanon.equals(canon)
                            && !outCanon.startsWith(canon + File.separator))
                        throw new java.io.IOException(
                                "APK 含越界条目，已拒绝解包: " + name);
                    if (e.isDirectory()) { out.mkdirs(); continue; }
                    budget.beginActual(e.getCompressedSize());
                    InputStream in = zip.getInputStream(e);
                    try {
                        extractEntry(in, out, budget, name);
                    } finally { in.close(); }
                    extracted.add(name);
                }
            } catch (Exception e) {
                // 超限/失败中断：删本次已解出的临时文件，不留半包
                for (String rel : extracted)
                    new File(staging, rel).delete();
                throw e;
            }
        } finally { zip.close(); }
        return extracted;
    }

    /** 基线只算本次解包清单 rels，不扫目录（残留文件不进基线）。 */
    void writeOrigHashes(File dir, java.util.List<String> rels)
            throws Exception {
        java.util.List<String> sorted = new ArrayList<String>(rels);
        java.util.Collections.sort(sorted);
        StringBuilder sb = new StringBuilder();
        for (String rel : sorted) {
            host.checkInterrupted();
            File f = new File(dir, rel);
            if (!f.isFile() || isSymlink(f)) continue;
            sb.append(escapeHashRel(rel)).append('\t')
                    .append(sha256(f)).append('\t')
                    .append(f.length()).append('\n');
        }
        writeBytesAtomic(new File(dir, ".orig_hashes"),
                sb.toString().getBytes("UTF-8"));
    }
    String escapeHashRel(String rel) { return WorkspaceController.escapeHashRel(rel); }
    String unescapeHashRel(String rel) { return WorkspaceController.unescapeHashRel(rel); }
    void collectHashes(File root, File dir, StringBuilder sb,
                               java.util.Map<String, String> map) throws Exception {
        File[] fs = dir.listFiles();
        if (fs == null) throw new java.io.IOException(
                "无法列出目录，基线哈希不完整，已中止: " + dir);
        java.util.Arrays.sort(fs);
        for (File f : fs) {
            host.checkInterrupted();
            String rel = root.toURI().relativize(f.toURI()).getPath();
            if (rel.equals(".opened") || rel.equals(".orig_hashes")
                    || rel.startsWith("out/") || rel.startsWith(".snapshots/")
                    || rel.startsWith("_splits/")) continue;
            if (isSymlink(f)) continue; // 链接不跟随、不进基线（防成环/指到区外）
            if (f.isDirectory()) collectHashes(root, f, sb, map);
            else if (f.isFile()) {
                String h = sha256(f);
                sb.append(escapeHashRel(rel)).append('\t').append(h)
                        .append('\t').append(f.length()).append('\n');
                if (map != null) map.put(rel, h);
            }
        }
    }
    void collectHashes(File root, File dir, StringBuilder sb) throws Exception {
        collectHashes(root, dir, sb, null);
    }
    String sha256(File f) throws Exception { return WorkspaceController.sha256(f); }
    java.util.Map<String, String> origHashes(File dir) {
        Object[] c = origHashData(dir);
        return (java.util.Map<String, String>) c[2];
    }
    java.util.Map<String, Long> origSizes(File dir) {
        Object[] c = origHashData(dir);
        return (java.util.Map<String, Long>) c[3];
    }
    /** 返回 {mtime,length,hashMap,sizeMap}，带缓存；旧两字段格式 size 缺失。 */
    Object[] origHashData(File dir) {
        File hf0 = new File(dir, ".orig_hashes");
        String cacheKey = dir.getAbsolutePath();
        Object[] cached = origHashCache.get(cacheKey);
        if (cached != null && hf0.exists()
                && ((Long) cached[0]).longValue() == hf0.lastModified()
                && ((Long) cached[1]).longValue() == hf0.length())
            return cached;
        java.util.Map<String, String> map = new java.util.HashMap<String, String>();
        java.util.Map<String, Long> sizes = new java.util.HashMap<String, Long>();
        try {
            if (hf0.exists()) {
                for (String line : new String(java.nio.file.Files.readAllBytes(
                        hf0.toPath()), "UTF-8").split("\n")) {
                    String[] parts = line.split("\t", -1);
                    if (parts.length >= 2 && !parts[0].isEmpty()) {
                        String rel = unescapeHashRel(parts[0]);
                        map.put(rel, parts[1].trim());
                        if (parts.length >= 3) {
                            try { sizes.put(rel, Long.valueOf(
                                    Long.parseLong(parts[2].trim()))); }
                            catch (Exception ignored) {}
                        }
                    }
                }
            }
        } catch (Exception ignored) {}
        Object[] data = new Object[]{Long.valueOf(hf0.lastModified()),
                Long.valueOf(hf0.length()), map, sizes};
        if (origHashCache.size() > 200) origHashCache.clear();
        origHashCache.put(cacheKey, data);
        return data;
    }
}

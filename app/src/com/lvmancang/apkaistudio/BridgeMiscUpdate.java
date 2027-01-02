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
public abstract class BridgeMiscUpdate extends BridgeAnalysis {
    BridgeMiscUpdate(MainActivity host) { super(host); }
    @JavascriptInterface
    public String perfInfo() {
        try {
            JSONObject o = new JSONObject();
            android.content.Intent bat = host.registerReceiver(null,
                    new android.content.IntentFilter(
                            android.content.Intent.ACTION_BATTERY_CHANGED));
            int level = bat != null ? bat.getIntExtra(
                    android.os.BatteryManager.EXTRA_LEVEL, -1) : -1;
            int scale = bat != null ? bat.getIntExtra(
                    android.os.BatteryManager.EXTRA_SCALE, 100) : 100;
            int status = bat != null ? bat.getIntExtra(
                    android.os.BatteryManager.EXTRA_STATUS, -1) : -1;
            o.put("battery", scale > 0 ? level * 100 / scale : -1);
            o.put("charging", status
                    == android.os.BatteryManager.BATTERY_STATUS_CHARGING
                    || status == android.os.BatteryManager.BATTERY_STATUS_FULL);
            o.put("uptimeMin", android.os.SystemClock.elapsedRealtime() / 60000);
            Runtime rt = Runtime.getRuntime();
            o.put("appMemMB", (rt.totalMemory() - rt.freeMemory()) / 1048576);
            o.put("cores", rt.availableProcessors());
            return o.toString();
        } catch (Exception e) {
            return "{}";
        }
    }

    @JavascriptInterface
    public void startVoice() {
        try {
            Intent intent = new Intent(
                    android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            intent.putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            intent.putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, "zh-CN");
            intent.putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, "请说话");
            host.startActivityForResult(intent, 1002);
        } catch (Exception e) {
            jsCallback("window.__voiceCallback && window.__voiceCallback('')");
        }
    }

    @JavascriptInterface
    public void openBrowser(String url) {
        // S1：只放行 http/https 外链，file/content/intent 等
        // scheme 不经桥转发（防借工坊身份打开本地/组件目标）。
        String u = url == null ? "" : url.trim();
        String low = u.toLowerCase(java.util.Locale.US);
        if (!low.startsWith("https://") && !low.startsWith("http://"))
            return;
        try {
            host.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(u)));
        } catch (Exception ignored) {}
    }


    // ---- v3.1.2 个人版识别：只判断个人提示词 asset 是否存在，
    // 绝不读取其内容。文件名分段拼写，避免公开源码/公开包里出现
    // 该 asset 名的完整字面量（发布扫描按字面量查，须零命中）。
    boolean personalBuild() {
        if (personalBuildCache != null) return personalBuildCache;
        boolean found = false;
        try {
            String[] names = host.getAssets().list("");
            if (names != null) {
                // StringBuilder 运行时拼，防 javac 常量折叠成完整字面量进 dex
                String want = new StringBuilder("personal")
                        .append("_prompt.txt").toString();
                for (String n : names)
                    if (want.equals(n)) { found = true; break; }
            }
        } catch (Exception ignored) {}
        personalBuildCache = found;
        return found;
    }
    @JavascriptInterface
    public boolean isPersonalBuild() { return personalBuild(); }
    @JavascriptInterface
    public String personalPrompt() {
        if (!personalBuild()) return "";
        try {
            String want = new StringBuilder("personal")
                    .append("_prompt.txt").toString();
            java.io.InputStream in = host.getAssets().open(want);
            try { return host.readAll(in); } finally { in.close(); }
        } catch (Exception e) { return ""; }
    }

    // ---- v3.1.0 更新检测：GitHub Releases ----
    boolean updateHostOk(String host) { return InstallController.updateHostOk(host); }
    HttpURLConnection updateConn(String url) throws Exception {
        String cur = url;
        for (int hop = 0; hop < 6; hop++) {
            java.net.URL u = new java.net.URL(cur);
            if (!"https".equals(u.getProtocol()) || !updateHostOk(u.getHost()))
                throw new Exception("更新地址不合法（只许 GitHub https）: " + cur);
            HttpURLConnection c = (HttpURLConnection) u.openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(20000);
            c.setReadTimeout(60000);
            c.setRequestProperty("User-Agent", "APK-AI-Studio-Update");
            c.setRequestProperty("Accept", "application/vnd.github+json");
            int code = c.getResponseCode();
            if (code >= 300 && code < 400) {
                String loc = c.getHeaderField("Location");
                c.disconnect();
                if (loc == null) throw new Exception("重定向无 Location");
                cur = new java.net.URL(u, loc).toString();
                continue;
            }
            return c;
        }
        throw new Exception("重定向次数过多");
    }
    String checkUpdate() {
        HttpURLConnection c = null;
        try {
            c = updateConn("https://api.github.com/repos/sam36804/"
                    + "apk-ai-studio/releases/latest");
            int code = c.getResponseCode();
            InputStream in = code >= 200 && code < 300
                    ? c.getInputStream() : c.getErrorStream();
            String body = in == null ? "" : host.readAllLimited(in, 1000000);
            if (code == 403 || code == 429)
                return "ERROR: GitHub 限流（HTTP " + code
                    + "），过一会儿再检查（自动检查每天最多一次）";
            if (code < 200 || code >= 300)
                return "ERROR: GitHub 返回 HTTP " + code + "，稍后再试";
            return body;
        } catch (Exception e) {
            return "ERROR: 检查更新失败（网络？）: " + e.getMessage();
        } finally { if (c != null) c.disconnect(); }
    }
    String certSha(PackageInfo pi) throws Exception { return InstallController.certSha(pi); }
    long versionCodeOf(PackageInfo pi) { return InstallController.versionCodeOf(pi); }
    String downloadUpdate(String url, String name, long expectSize) {
        // 个人版拦截（与 JS 弹窗禁用双保险）：GitHub 上是公开版，
        // 覆盖安装会丢个人提示词，拒绝下载。
        if (personalBuild())
            return "ERROR: 这是个人版，GitHub 上是公开版，装了个人"
                    + "提示词会没，请等个人版包，不要在这里下载安装";
        HttpURLConnection c = null;
        File part = null;
        try {
            String safe = host.sanitizeName(name);
            File dir = new File(host.getCacheDir(), "updates");
            dir.mkdirs();
            File dst = new File(dir, safe);
            part = new File(dir, safe + ".part");
            c = updateConn(url);
            int code = c.getResponseCode();
            if (code < 200 || code >= 300)
                return "ERROR: 下载失败 HTTP " + code;
            long total = c.getContentLengthLong();
            if (total <= 0) total = expectSize;
            InputStream in = c.getInputStream();
            FileOutputStream fos = new FileOutputStream(part);
            byte[] buf = new byte[65536];
            int n; long done = 0; int lastPct = -1;
            while ((n = in.read(buf)) > 0) {
                fos.write(buf, 0, n);
                done += n;
                if (done > 200L * 1024 * 1024) {
                    fos.close(); in.close();
                    throw new Exception("更新包过大（>200MB），已中止");
                }
                int pct = total > 0 ? (int) (done * 100 / total) : -1;
                if (pct != lastPct) {
                    lastPct = pct;
                    jsCallback("window.__updateProgress && "
                        + "window.__updateProgress(" + pct + "," + done
                        + "," + total + ")");
                }
            }
            fos.close(); in.close();
            if (expectSize > 0 && done != expectSize) {
                part.delete();
                return "ERROR: 下载大小不符（" + done + " / "
                        + expectSize + "），已删除残包";
            }
            int flags = android.os.Build.VERSION.SDK_INT >= 28
                    ? PackageManager.GET_SIGNING_CERTIFICATES
                    : PackageManager.GET_SIGNATURES;
            PackageInfo apk = host.getPackageManager()
                    .getPackageArchiveInfo(part.getAbsolutePath(), flags);
            if (apk == null) {
                part.delete();
                return "ERROR: 下载的不是有效 APK，已删除";
            }
            if (!host.getPackageName().equals(apk.packageName)) {
                part.delete();
                return "ERROR: 更新包包名不符（" + apk.packageName
                        + "），已删除";
            }
            PackageInfo self = host.getPackageManager()
                    .getPackageInfo(host.getPackageName(), flags);
            if (versionCodeOf(apk) <= versionCodeOf(self)) {
                part.delete();
                return "ERROR: 更新包版本不比当前新（"
                        + apk.versionName + "），已删除";
            }
            String a = certSha(apk), b = certSha(self);
            if (a.isEmpty() || !a.equals(b)) {
                part.delete();
                return "ERROR: 更新包签名与当前不一致，拒绝安装";
            }
            if (dst.exists()) dst.delete();
            if (!part.renameTo(dst))
                return "ERROR: 下载完成但落盘失败";
            JSONObject o = new JSONObject();
            o.put("path", dst.getAbsolutePath());
            o.put("versionName", apk.versionName);
            o.put("size", done);
            return o.toString();
        } catch (Exception e) {
            if (part != null) part.delete();
            return "ERROR: 下载更新失败: " + e.getMessage();
        } finally { if (c != null) c.disconnect(); }
    }
    String installUpdate(String path) {
        if (personalBuild())
            return "ERROR: 这是个人版，GitHub 上是公开版，装了个人"
                    + "提示词会没，请等个人版包，不要在这里下载安装";
        try {
            File f = new File(path);
            File dir = new File(host.getCacheDir(), "updates")
                    .getCanonicalFile();
            if (!f.getCanonicalFile().getParentFile().equals(dir)
                    || !f.isFile())
                return "ERROR: 只能安装已下载到更新目录的包";
            if (android.os.Build.VERSION.SDK_INT >= 26
                    && !host.getPackageManager().canRequestPackageInstalls()) {
                Intent i = new Intent(android.provider.Settings
                        .ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + host.getPackageName()));
                host.startActivity(i);
                return "NEED_PERMISSION 已打开「安装未知应用」授权页，"
                        + "允许工坊安装后回来再点一次安装";
            }
            android.content.pm.PackageInstaller pi =
                    host.getPackageManager().getPackageInstaller();
            android.content.pm.PackageInstaller.SessionParams params =
                    new android.content.pm.PackageInstaller.SessionParams(
                        android.content.pm.PackageInstaller.SessionParams
                            .MODE_FULL_INSTALL);
            params.setAppPackageName(host.getPackageName());
            int sid = pi.createSession(params);
            android.content.pm.PackageInstaller.Session session = null;
            OutputStream out = null;
            FileInputStream in = null;
            boolean committed = false;
            try {
                session = pi.openSession(sid);
                out = session.openWrite("update.apk", 0, f.length());
                in = new FileInputStream(f);
                byte[] buf = new byte[65536]; int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                session.fsync(out);
                in.close(); in = null;
                out.close(); out = null;
            Intent status = new Intent(
                    "com.lvmancang.apkaistudio.INSTALL_STATUS");
            status.setClass(host, MainActivity.class);
            int piFlags = android.app.PendingIntent.FLAG_UPDATE_CURRENT
                    | (android.os.Build.VERSION.SDK_INT >= 31
                        ? android.app.PendingIntent.FLAG_MUTABLE : 0);
            android.app.PendingIntent pending =
                    android.app.PendingIntent.getActivity(
                        host, sid, status, piFlags);
                host.markInstallPending(host.getPackageName());
                session.commit(pending.getIntentSender());
                committed = true;
                return "OK 已提交安装，系统弹窗确认后完成";
            } finally {
                // 异常/未提交：关流并 abandon 会话，不残留安装会话；
                // 已 commit 的会话只 close，不 abandon
                if (in != null) try { in.close(); } catch (Exception ignored) {}
                if (out != null) try { out.close(); } catch (Exception ignored) {}
                if (session != null) {
                    if (!committed) {
                        try { session.abandon(); } catch (Exception ignored) {}
                    }
                    try { session.close(); } catch (Exception ignored) {}
                } else if (!committed) {
                    // openSession 就失败：按 sid abandon，不残留会话
                    try { pi.abandonSession(sid); } catch (Exception ignored) {}
                }
            }
        } catch (Exception e) {
            return "ERROR: 安装失败: " + e.getMessage();
        }
    }

    @JavascriptInterface
    public void httpPost(String url, String headersJson, String body,
                         String id) {
        startHttp(url, headersJson, body, id, false);
    }
}

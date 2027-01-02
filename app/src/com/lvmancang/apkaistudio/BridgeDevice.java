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
public abstract class BridgeDevice extends BridgeMcpHttp {
    BridgeDevice(MainActivity host) { super(host); }
    @JavascriptInterface
    public void requestAllFiles() {
        try {
            Intent intent = new Intent(
                    android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
            intent.setData(Uri.parse("package:" + host.getPackageName()));
            host.startActivity(intent);
        } catch (Exception e) {
            try {
                host.startActivity(new Intent(
                        android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
            } catch (Exception ignored) {}
        }
    }

    @JavascriptInterface
    public String storageInfo() {
        return host.storageRoot().getAbsolutePath();
    }

    // ---- 闪退记录桥（v4.4.25，v4.4.26 导出脱敏）----
    @JavascriptInterface
    public void flightLogJs(String cat, String msg) {
        host.flightLog(cat == null || cat.isEmpty() ? "JS" : cat,
                msg == null ? "" : msg);
    }

    @JavascriptInterface
    public String flightStatus() {
        if (host.flight == null) return "闪退记录未启动（初始化失败）";
        StringBuilder sb = new StringBuilder();
        if (host.flightPrevAbnormal != null)
            sb.append("⚠️ ").append(host.flightPrevAbnormal)
              .append("。点「导出并分享」把记录发给排查方。\n");
        else
            sb.append("上次正常退出，无闪退记录待处理。\n");
        if (!host.flightExitInfo.isEmpty())
            sb.append("系统退出记录:\n").append(host.flightExitInfo);
        sb.append("记录占用 ")
          .append(FlightRecorder.totalBytes(host.flight.dir()) / 1024)
          .append("KB，持续落盘中（操作/内存/异常）。");
        return sb.toString();
    }

    @JavascriptInterface
    public String flightExport() { return flightExportInternal(null); }

    /** 任务检测导出（v4.4.28）：JS 传中断任务/断点摘要（Java 侧
     *  再脱敏），与闪退记录、系统退出原因、logcat 合并一份 txt
     *  分享，用户发回即可据此定位修复。 */
    @JavascriptInterface
    public String diagnoseExport(String taskSummary) {
        return flightExportInternal(taskSummary);
    }

    /** 导出最近两会话记录为 txt，存 APK工坊/crash/ 并调起分享。 */
    String flightExportInternal(String taskSummary) {
        if (host.flight == null) return "ERROR: 闪退记录未启动";
        try {
            host.flightLogSync("SESSION", "导出闪退记录 " + host.memLine());
            String header = "APK AI 工坊任务检测/闪退记录 v9.0.0\n导出时间 "
                    + new java.text.SimpleDateFormat(
                            "yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
                            .format(new java.util.Date())
                    + "\n设备 " + android.os.Build.MANUFACTURER + " "
                    + android.os.Build.MODEL + " 安卓"
                    + android.os.Build.VERSION.RELEASE + "(API"
                    + android.os.Build.VERSION.SDK_INT + ")\n"
                    + (host.flightPrevAbnormal != null
                        ? host.flightPrevAbnormal + "\n" : "")
                    + (host.flightExitInfo.isEmpty() ? ""
                        : "系统历次退出原因:\n" + host.flightExitInfo)
                    + (taskSummary == null || taskSummary.isEmpty() ? ""
                        : "\n--- 中断任务/断点摘要 ---\n"
                          + FlightRecorder.redact(taskSummary) + "\n")
                    + "\n--- logcat 尾部（本应用相关）---\n"
                    + flightLogcatTail()
                    + "\n--- 飞行记录 ---";
            String text = FlightRecorder.buildExport(
                    host.flight.dir(), host.flight.sessionId(), header);
            String name = "工坊任务检测_"
                    + new java.text.SimpleDateFormat(
                            "yyyyMMdd-HHmmss", java.util.Locale.US)
                            .format(new java.util.Date()) + ".txt";
            File outDir = new File(host.storageRoot(), "crash");
            outDir.mkdirs();
            File outFile = new File(outDir, name);
            FileOutputStream fos = new FileOutputStream(outFile);
            fos.write(text.getBytes("UTF-8"));
            fos.close();
            shareFlightFile(outFile, name, text);
            return "OK 已导出 " + outFile.getAbsolutePath()
                    + "（" + text.length() + " 字），分享面板已调起";
        } catch (Exception e) {
            return "ERROR: 导出失败: " + e.getMessage();
        }
    }

    String flightLogcatTail() {
        try {
            MainActivity.CmdResult r = host.runCmd(
                    new String[]{"logcat", "-d", "-t", "3000"}, 6000);
            String pkg = host.getPackageName();
            StringBuilder sb = new StringBuilder();
            for (String line : r.out.split("\n")) {
                if (line.contains(pkg) || line.contains("FATAL")
                        || line.contains("AndroidRuntime")
                        || line.contains("lowmemory")
                        || line.contains("OutOfMemory")
                        || line.contains("ANR in"))
                    // logcat 原始行未脱敏：逐行打码再进导出
                    sb.append(FlightRecorder.redact(line)).append('\n');
                if (sb.length() > 65536) break;
            }
            return sb.length() == 0
                    ? "(logcat 无本应用相关行，可能已被刷掉/重启后清空)\n"
                    : sb.toString();
        } catch (Exception e) {
            return "(logcat 读取失败: " + e.getMessage() + ")\n";
        }
    }

    void shareFlightFile(final File file, final String name,
                                 final String text) {
        host.runOnUiThread(new Runnable() {
            public void run() {
                try {
                    Uri uri = null;
                    if (android.os.Build.VERSION.SDK_INT >= 29) {
                        android.content.ContentValues cv =
                                new android.content.ContentValues();
                        cv.put(android.provider.MediaStore.Downloads
                                .DISPLAY_NAME, name);
                        cv.put(android.provider.MediaStore.Downloads
                                .MIME_TYPE, "text/plain");
                        cv.put(android.provider.MediaStore.Downloads
                                .RELATIVE_PATH, "Download/APK工坊");
                        uri = host.getContentResolver().insert(
                                android.provider.MediaStore.Downloads
                                        .EXTERNAL_CONTENT_URI, cv);
                        if (uri != null) {
                            OutputStream os = host.getContentResolver()
                                    .openOutputStream(uri);
                            os.write(text.getBytes("UTF-8"));
                            os.close();
                        }
                    }
                    Intent send = new Intent(Intent.ACTION_SEND);
                    send.setType("text/plain");
                    if (uri != null) {
                        send.putExtra(Intent.EXTRA_STREAM, uri);
                        send.addFlags(
                                Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    } else {
                        send.putExtra(Intent.EXTRA_TEXT,
                                FlightRecorder.truncate(text, 100000));
                    }
                    send.putExtra(Intent.EXTRA_SUBJECT, name);
                    host.startActivity(Intent.createChooser(
                            send, "分享闪退记录"));
                } catch (Exception e) {
                    host.flightLog("SESSION", "分享调起失败: "
                            + e.getMessage() + " 文件已存 "
                            + file.getAbsolutePath());
                }
            }
        });
    }

    @JavascriptInterface
    public String flightClear() {
        if (host.flight == null) return "ERROR: 闪退记录未启动";
        int n = host.flight.clearOld();
        host.flightPrevAbnormal = null;
        host.flightLog("SESSION", "清空旧闪退记录 " + n + " 个文件");
        return "OK 已清空旧记录 " + n + " 个文件（本次会话保留）";
    }

    @JavascriptInterface
    public void pickApk() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                "application/vnd.android.package-archive",
                "application/octet-stream", "*/*"});
        host.startActivityForResult(intent, 1001);
    }

    @JavascriptInterface
    public String rootCheck() {
        String su = host.findSu(true);
        if (su != null) return "uid=0(root) 可用，经 " + su;
        return "不可用。逐路径结果：\n" + host.suProbeLog
                + "处理：打开 Magisk → 超级用户 → 给「APK AI 工坊」授权，"
                + "或重新打开本应用时在授权弹窗点「允许」；"
                + "若 Magisk 里没有本应用记录，检查 Magisk 是否隐藏/拒绝列表。";
    }

    /** 插件中心 App 图标桥：真图标转 96px PNG base64。
     * 未安装/失败 label=pkg、icon 空、installed=false，不假装；
     * 已安装但图标读取失败 installed=true、icon 空（前端字母占位）。 */
    @JavascriptInterface
    public String appIconInfo(String pkg) {
        String p = pkg == null ? "" : pkg.trim();
        JSONObject o = new JSONObject();
        try {
            o.put("pkg", p);
            o.put("label", p);
            o.put("icon", "");
            o.put("installed", false);
            if (p.isEmpty()) return o.toString();
            PackageManager pm = host.getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(p, 0);
            CharSequence label = pm.getApplicationLabel(ai);
            o.put("label", label == null || label.toString().trim().isEmpty()
                    ? p : label.toString());
            o.put("installed", true);
            try {
                Drawable d = pm.getApplicationIcon(ai);
                if (d != null) {
                    Bitmap bmp = Bitmap.createBitmap(96, 96,
                            Bitmap.Config.ARGB_8888);
                    Canvas canvas = new Canvas(bmp);
                    d.setBounds(0, 0, 96, 96);
                    d.draw(canvas);
                    ByteArrayOutputStream bos =
                            new ByteArrayOutputStream();
                    if (bmp.compress(Bitmap.CompressFormat.PNG, 100, bos))
                        o.put("icon", Base64.encodeToString(
                                bos.toByteArray(), Base64.NO_WRAP));
                    bmp.recycle();
                }
            } catch (Exception iconErr) {
                o.put("icon", "");
            }
        } catch (Exception e) {
            try {
                o.put("label", p);
                o.put("icon", "");
                o.put("installed", false);
            } catch (Exception ignored) { }
        }
        return o.toString();
    }

    /** 非系统应用原始清单缓存 5 分钟：getInstalledApplications+
     *  逐个 getApplicationLabel 是 list_apps 真机慢的主因之一，
     *  UI 与远程共用缓存，分页只切已缓存清单。 */
    java.util.List<String[]> appsRaw() throws Exception {
      synchronized (listAppsLock) {
        long now = System.currentTimeMillis();
        if (appsCache != null && now - appsCacheAt < 300000L)
            return appsCache;
        java.util.List<String[]> out =
                new java.util.ArrayList<String[]>();
        PackageManager pm = host.getPackageManager();
        for (ApplicationInfo ai : pm.getInstalledApplications(0)) {
            if ((ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0) continue;
            StringBuilder sp = new StringBuilder();
            if (ai.splitSourceDirs != null)
                for (String x : ai.splitSourceDirs) {
                    if (sp.length() > 0) sp.append('\n');
                    sp.append(x);
                }
            out.add(new String[]{pm.getApplicationLabel(ai).toString(),
                    ai.packageName, ai.sourceDir == null ? "" : ai.sourceDir,
                    sp.toString()});
        }
        java.util.Collections.sort(out,
                new java.util.Comparator<String[]>() {
            public int compare(String[] a, String[] b) {
                return a[1].compareTo(b[1]);
            }
        });
        // 读取抛错时不写缓存：残缺清单不得冒充完整结果留存 5 分钟
        appsCache = out; appsCacheAt = now;
        return out;
      }
    }
    JSONObject appJson(String[] a) throws Exception {
        JSONObject o = new JSONObject();
        o.put("name", a[0]); o.put("pkg", a[1]); o.put("path", a[2]);
        JSONArray splits = new JSONArray();
        if (!a[3].isEmpty())
            for (String x : a[3].split("\n")) splits.put(x);
        o.put("splits", splits);
        return o;
    }
    @JavascriptInterface
    public String listApps() {
        try {
            JSONArray arr = new JSONArray();
            for (String[] a : appsRaw()) arr.put(appJson(a));
            return arr.toString();
        } catch (Exception e) {
            return "ERROR: 应用列表读取失败: " + e.getMessage()
                    + "（不是没有应用）";
        }
    }
    /** 远程分页版：query 匹配名称/包名，默认 50 条/页封顶 100，
     *  响应带 total/nextOffset，绝不整表回传。 */
    public String listAppsPage(String query, int offset, int limit) {
        try {
            String q = query == null ? "" : query.trim().toLowerCase();
            java.util.List<String[]> hit =
                    new java.util.ArrayList<String[]>();
            for (String[] a : appsRaw())
                if (q.isEmpty() || a[0].toLowerCase().contains(q)
                        || a[1].toLowerCase().contains(q)) hit.add(a);
            int off = Math.max(0, offset);
            int lim = limit <= 0 ? 50 : Math.min(limit, 100);
            JSONArray arr = new JSONArray();
            for (int i = off; i < Math.min(hit.size(), off + lim); i++)
                arr.put(appJson(hit.get(i)));
            JSONObject o = new JSONObject();
            o.put("total", hit.size()); o.put("offset", off);
            o.put("limit", lim); o.put("apps", arr);
            if (off + lim < hit.size()) o.put("nextOffset", off + lim);
            return o.toString();
        } catch (Exception e) {
            return "ERROR: 应用列表读取失败: " + e.getMessage();
        }
    }


    // 加固特征：只认已知加固 so/标记文件的确切名字，不做泛 substring 猜测
}

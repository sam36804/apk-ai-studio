package com.lvmancang.apkaistudio;

import android.app.Activity;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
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

public class MainActivity extends Activity {
    private WebView webView;
    private boolean pageReady = false;
    private final java.util.List<String> pendingJs =
            new java.util.ArrayList<String>();

    // 页面未加载完时先排队，onPageFinished 后统一发，避免分享回调丢失
    private void queueJs(final String js) {
        runOnUiThread(new Runnable() {
            public void run() {
                if (pageReady) webView.evaluateJavascript(js, null);
                else synchronized (pendingJs) { pendingJs.add(js); }
            }
        });
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        webView = new WebView(this);
        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(true);
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                pageReady = true;
                java.util.List<String> todo;
                synchronized (pendingJs) {
                    todo = new java.util.ArrayList<String>(pendingJs);
                    pendingJs.clear();
                }
                for (String js : todo) view.evaluateJavascript(js, null);
            }
        });
        webView.setWebChromeClient(new WebChromeClient());
        webView.addJavascriptInterface(new Bridge(), "AndroidBridge");
        setContentView(webView);
        webView.loadUrl("file:///android_asset/index.html");
        handleShareIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleShareIntent(intent);
    }

    // 分享/打开 APK：复制导入、校验、回调页面设为分析目标
    private void handleShareIntent(Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        if (!Intent.ACTION_SEND.equals(action)
                && !Intent.ACTION_SEND_MULTIPLE.equals(action)
                && !Intent.ACTION_VIEW.equals(action)) return;
        final java.util.List<Uri> uris = new java.util.ArrayList<Uri>();
        if (Intent.ACTION_VIEW.equals(action)) {
            if (intent.getData() != null) uris.add(intent.getData());
        } else if (Intent.ACTION_SEND_MULTIPLE.equals(action)) {
            java.util.ArrayList<Uri> list =
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (list != null) uris.addAll(list);
        } else {
            Uri u = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (u != null) uris.add(u);
        }
        if (uris.isEmpty() && intent.getClipData() != null) {
            for (int i = 0; i < intent.getClipData().getItemCount(); i++) {
                Uri u = intent.getClipData().getItemAt(i).getUri();
                if (u != null) uris.add(u);
            }
        }
        if (uris.isEmpty()) {
            queueJs("window.__shareCallback && window.__shareCallback("
                    + JSONObject.quote("ERROR: 分享里没有文件") + ")");
            return;
        }
        queueJs("window.__sharePending && window.__sharePending()");
        new Thread(new Runnable() {
            public void run() {
                String first = null;
                int ok = 0;
                String lastErr = "";
                for (Uri uri : uris) {
                    String r = importApkUri(uri);
                    if (r.startsWith("ERROR")) lastErr = r;
                    else { ok++; if (first == null) first = r; }
                }
                String result = first != null
                        ? first + "\n" + ok
                        : (lastErr.isEmpty() ? "ERROR: 导入失败" : lastErr);
                queueJs("window.__shareCallback && window.__shareCallback("
                        + JSONObject.quote(result) + ")");
            }
        }).start();
    }

    private String sanitizeName(String name) {
        if (name == null) name = "";
        name = name.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) name = name.substring(slash + 1);
        name = name.replaceAll("[\\x00-\\x1f<>:\"|?*]", "_").trim();
        if (name.isEmpty() || name.equals(".") || name.equals(".."))
            name = "shared.apk";
        if (!name.toLowerCase().endsWith(".apk")) name = name + ".apk";
        if (name.length() > 120)
            name = name.substring(0, 116) + ".apk";
        return name;
    }

    // 流式复制 content/file Uri 到 import 目录并校验确为 APK
    // 返回 路径\\n包名\\n文件名 或 ERROR: ...
    private String importApkUri(Uri uri) {
        File out = null;
        try {
            try {
                getContentResolver().takePersistableUriPermission(uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Exception ignored) {}
            String name = "shared.apk";
            Cursor c = null;
            try {
                c = getContentResolver().query(uri, null, null, null, null);
                if (c != null && c.moveToFirst()) {
                    int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                    if (idx >= 0 && c.getString(idx) != null)
                        name = c.getString(idx);
                }
            } catch (Exception ignored) {
            } finally { if (c != null) c.close(); }
            if ("shared.apk".equals(name) && uri.getLastPathSegment() != null)
                name = uri.getLastPathSegment();
            name = sanitizeName(name);
            File dir = new File(storageRoot(), "import");
            dir.mkdirs();
            out = new File(dir, name);
            if (out.exists()) {
                String base = name.substring(0, name.length() - 4);
                out = new File(dir, base + "_"
                        + System.currentTimeMillis() + ".apk");
            }
            InputStream in = getContentResolver().openInputStream(uri);
            if (in == null) return "ERROR: 打不开分享的文件";
            FileOutputStream fos = new FileOutputStream(out);
            byte[] buf = new byte[65536];
            int n;
            long total = 0;
            while ((n = in.read(buf)) > 0) {
                fos.write(buf, 0, n);
                total += n;
            }
            fos.close(); in.close();
            if (total == 0) { out.delete(); return "ERROR: 分享的文件是空的"; }
            boolean isApk = false;
            try {
                ZipFile zip = new ZipFile(out);
                isApk = zip.getEntry("AndroidManifest.xml") != null;
                zip.close();
            } catch (Exception ignored) {}
            if (!isApk) {
                out.delete();
                return "ERROR: 分享的不是 APK 文件（" + name + "）";
            }
            String pkg = name.replaceAll("(?i)\\.apk$", "");
            PackageInfo pi = getPackageManager()
                    .getPackageArchiveInfo(out.getAbsolutePath(), 0);
            if (pi != null) pkg = pi.packageName;
            return out.getAbsolutePath() + "\n" + pkg + "\n" + name;
        } catch (Exception e) {
            if (out != null) out.delete();
            return "ERROR: 导入失败：" + e.getMessage();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == 1002) {
            String text = "";
            if (resultCode == RESULT_OK && data != null) {
                java.util.ArrayList<String> r = data.getStringArrayListExtra(
                        android.speech.RecognizerIntent.EXTRA_RESULTS);
                if (r != null && !r.isEmpty()) text = r.get(0);
            }
            final String js = "window.__voiceCallback && window.__voiceCallback("
                    + org.json.JSONObject.quote(text) + ")";
            runOnUiThread(new Runnable() {
                public void run() { webView.evaluateJavascript(js, null); }
            });
            return;
        }
        if (requestCode == 1003) {
            if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
            final Uri uri = data.getData();
            new Thread(new Runnable() {
                public void run() {
                    String path = "";
                    try {
                        File dir = new File(storageRoot(), "import");
                        dir.mkdirs();
                        File out = new File(dir, "icon-" + System.currentTimeMillis() + ".png");
                        InputStream in = getContentResolver().openInputStream(uri);
                        FileOutputStream fos = new FileOutputStream(out);
                        byte[] buf = new byte[65536]; int n;
                        while ((n = in.read(buf)) > 0) fos.write(buf, 0, n);
                        fos.close(); in.close();
                        path = out.getAbsolutePath();
                    } catch (Exception e) { path = "ERROR: " + e.getMessage(); }
                    queueJs("window.__imageCallback && window.__imageCallback("
                            + JSONObject.quote(path) + ")");
                }
            }).start();
            return;
        }
        if (requestCode != 1001 || resultCode != RESULT_OK || data == null
                || data.getData() == null) return;
        final Uri uri = data.getData();
        new Thread(new Runnable() {
            public void run() {
                String result = importApkUri(uri);
                queueJs("window.__pickCallback && window.__pickCallback("
                        + JSONObject.quote(result) + ")");
            }
        }).start();
    }

    private static final String[] SU_PATHS = {"su", "/system/bin/su",
            "/system/xbin/su", "/sbin/su", "/data/adb/magisk/su",
            "/debug_ramdisk/su"};
    private String workingSu = null;
    private String suProbeLog = "";

    private final ConcurrentHashMap<String, Process> runningProcs =
            new ConcurrentHashMap<String, Process>();
    private final ThreadLocal<String> currentCallId = new ThreadLocal<String>();

    private static class CmdResult {
        String out = "", err = "";
        int exit = -1;
        boolean timeout = false;
    }

    // 带超时运行命令，同时读 stdout/stderr 防管道堵死
    private CmdResult runCmd(String[] argv, long timeoutMs) throws Exception {
        final Process p = Runtime.getRuntime().exec(argv);
        final String cid = currentCallId.get();
        if (cid != null) runningProcs.put(cid, p);
        final StringBuilder out = new StringBuilder();
        final StringBuilder err = new StringBuilder();
        Thread t1 = new Thread(new Runnable() {
            public void run() {
                try { out.append(readAll(p.getInputStream())); }
                catch (Exception ignored) {}
            }
        });
        Thread t2 = new Thread(new Runnable() {
            public void run() {
                try { err.append(readAll(p.getErrorStream())); }
                catch (Exception ignored) {}
            }
        });
        t1.start(); t2.start();
        CmdResult r = new CmdResult();
        if (!p.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
            r.timeout = true;
            p.destroyForcibly();
        } else {
            r.exit = p.exitValue();
        }
        t1.join(2000); t2.join(2000);
        if (cid != null) runningProcs.remove(cid, p);
        r.out = out.toString();
        r.err = err.toString();
        return r;
    }

    // 逐个 su 路径实测 id，必须 uid=0 才算可用；记录每个路径失败原因
    private synchronized String findSu() {
        if (workingSu != null) return workingSu;
        StringBuilder log = new StringBuilder();
        for (String path : SU_PATHS) {
            try {
                CmdResult r = runCmd(new String[]{path, "-c", "id"}, 8000);
                if (!r.timeout && r.out.contains("uid=0")) {
                    workingSu = path;
                    suProbeLog = log.toString();
                    return path;
                }
                String why = r.timeout ? "超时（可能在等授权弹窗）"
                        : ("exit=" + r.exit + " "
                           + (r.err.trim().isEmpty() ? r.out.trim() : r.err.trim()));
                log.append(path).append(": ").append(why).append("\n");
            } catch (Exception e) {
                log.append(path).append(": ").append(e.getMessage()).append("\n");
            }
        }
        suProbeLog = log.toString();
        return null;
    }

    private CmdResult runSu(String cmd, long timeoutMs) throws Exception {
        String su = findSu();
        if (su == null) throw new Exception("无可用 su\n" + suProbeLog);
        return runCmd(new String[]{su, "-c", cmd}, timeoutMs);
    }

    private File storageRoot() {
        File root = new File("/sdcard/APK工坊");
        if (root.mkdirs() || root.isDirectory()) {
            File probe = new File(root, ".probe");
            try {
                FileOutputStream fos = new FileOutputStream(probe);
                fos.write(1); fos.close(); probe.delete();
                return root;
            } catch (Exception e) { /* fall through */ }
        }
        File ext = getExternalFilesDir(null);
        File fallback = new File(ext, "APK工坊");
        fallback.mkdirs();
        return fallback;
    }

    private String readAll(InputStream in) throws Exception {
        BufferedReader r = new BufferedReader(new InputStreamReader(in, "UTF-8"));
        StringBuilder sb = new StringBuilder();
        String line;
        while ((line = r.readLine()) != null) sb.append(line).append('\n');
        return sb.toString();
    }

    public class Bridge {
        private final ConcurrentHashMap<String, HttpURLConnection> httpConns =
                new ConcurrentHashMap<String, HttpURLConnection>();
        private final ConcurrentHashMap<String, Boolean> httpCancelled =
                new ConcurrentHashMap<String, Boolean>();

        private void jsCallback(final String js) {
            runOnUiThread(new Runnable() {
                public void run() { webView.evaluateJavascript(js, null); }
            });
        }

        // ---- v2.6 异步桥：工具后台线程执行，界面不卡死，可取消 ----
        private final ExecutorService executor = Executors.newCachedThreadPool();
        private final ConcurrentHashMap<String, Future<?>> asyncTasks =
                new ConcurrentHashMap<String, Future<?>>();
        private String activeSnapWs = "", activeSnapId = "";

        @JavascriptInterface
        public void setActiveSnapshot(String ws, String id) {
            activeSnapWs = ws == null ? "" : ws;
            activeSnapId = id == null ? "" : id;
        }
        private void capture(String path) {
            try {
                if (!activeSnapId.isEmpty() && path != null
                        && path.startsWith(activeSnapWs))
                    Snapshot.captureBefore(new File(activeSnapWs),
                            activeSnapId, new File(path));
            } catch (Exception ignored) {}
        }

        @JavascriptInterface
        public void callAsync(final String id, final String method,
                              final String argsJson) {
            Future<?> f = executor.submit(new Runnable() {
                public void run() {
                    currentCallId.set(id);
                    String result;
                    try {
                        JSONArray a = new JSONArray(argsJson == null ? "[]" : argsJson);
                        result = dispatch(method, a);
                    } catch (Exception e) {
                        result = "ERROR: " + e.getMessage();
                    } finally {
                        currentCallId.remove();
                        asyncTasks.remove(id);
                    }
                    jsCallback("window.__bridgeCallback && window.__bridgeCallback("
                            + JSONObject.quote(id) + "," + JSONObject.quote(result) + ")");
                }
            });
            asyncTasks.put(id, f);
        }

        @JavascriptInterface
        public void cancelCall(String id) {
            Process p = runningProcs.get(id);
            if (p != null) p.destroyForcibly();
            Future<?> f = asyncTasks.get(id);
            if (f != null) f.cancel(true);
            httpCancel(id);
        }

        private String dispatch(String m, JSONArray a) throws Exception {
            if ("runShell".equals(m)) return runShell(a.optString(0), a.optBoolean(1));
            if ("runShellTimeout".equals(m))
                return runShellTimeout(a.optString(0), a.optBoolean(1), a.optInt(2, 60));
            if ("dexSearch".equals(m)) return dexSearch(a.optString(0), a.optString(1), a.optString(2));
            if ("packApk".equals(m)) return packApk(a.optString(0), a.optString(1), a.optString(2), a.optInt(3));
            if ("packApkEx".equals(m)) return packApkEx(a.optString(0), a.optString(1), a.optString(2), a.optInt(3), a.optString(4), a.optString(5), a.optString(6), a.optString(7));
            if ("packVersion".equals(m)) return packVersion(a.optString(0), a.optString(1), a.optString(2), a.optInt(3));
            if ("logcat".equals(m)) return logcat(a.optString(0), a.optInt(1, 2000));
            if ("analyzeApk".equals(m)) return analyzeApk(a.optString(0));
            if ("openWorkspace".equals(m)) return openWorkspace(a.optString(0), a.optString(1));
            if ("reopenWorkspace".equals(m)) return reopenWorkspace(a.optString(0), a.optString(1));
            if ("openWorkspaceSplits".equals(m)) return openWorkspaceSplits(a.optString(0), a.optString(1), a.optString(2), a.optBoolean(3));
            if ("reopenMerge".equals(m)) return reopenMerge(a.optString(0), a.optString(1));
            if ("readFile".equals(m)) return readFile(a.optString(0));
            if ("readFileRange".equals(m)) return readFileRange(a.optString(0), a.optLong(1), a.optInt(2, 200000));
            if ("writeFile".equals(m)) return writeFile(a.optString(0), a.optString(1));
            if ("listDir".equals(m)) return listDir(a.optString(0));
            if ("searchWorkspace".equals(m)) return searchWorkspace(a.optString(0), a.optString(1));
            if ("searchWorkspaceEx".equals(m)) return searchWorkspaceEx(a.optString(0), a.optString(1), a.optBoolean(2), a.optString(3));
            if ("fileOp".equals(m)) return fileOp(a.optString(0), a.optString(1), a.optString(2));
            if ("appAction".equals(m)) return appAction(a.optString(0), a.optString(1), a.optString(2));
            if ("manifestInfo".equals(m)) return manifestInfo(a.optString(0));
            if ("manifestEdit".equals(m)) return manifestEdit(a.optString(0), a.optString(1));
            if ("arscStrings".equals(m)) return arscStrings(a.optString(0), a.optString(1), a.optInt(2, 200));
            if ("arscReplace".equals(m)) return arscReplace(a.optString(0), a.optString(1), a.optString(2));
            if ("dexReplace".equals(m)) return dexReplace(a.optString(0), a.optString(1), a.optString(2));
            if ("dexContext".equals(m)) return dexContext(a.optString(0), a.optString(1));
            if ("replaceIcon".equals(m)) return replaceIcon(a.optString(0), a.optString(1));
            if ("installApk".equals(m)) return installApk(a.optString(0), a.optString(1), a.optBoolean(2));
            if ("launchApp".equals(m)) return launchApp(a.optString(0));
            if ("snapshotBegin".equals(m)) return snapshotBegin(a.optString(0), a.optString(1));
            if ("snapshotChanges".equals(m)) return snapshotChanges(a.optString(0), a.optString(1));
            if ("snapshotRollback".equals(m)) return snapshotRollback(a.optString(0), a.optString(1), a.optString(2));
            if ("snapshotList".equals(m)) return snapshotList(a.optString(0));
            if ("snapshotClean".equals(m)) return snapshotClean(a.optString(0), a.optInt(1, 5));
            if ("mergeSplits".equals(m)) return mergeSplits(a.optString(0));
            if ("readHex".equals(m)) return readHex(a.optString(0), a.optLong(1), a.optInt(2, 4096));
            if ("rootCheck".equals(m)) return rootCheck();
            if ("listApps".equals(m)) return listApps();
            if ("listProjects".equals(m)) return listProjects();
            return "ERROR: 未知异步方法 " + m;
        }

        @JavascriptInterface
        public void httpCancel(String id) {
            httpCancelled.put(id, Boolean.TRUE);
            HttpURLConnection c = httpConns.get(id);
            if (c != null) c.disconnect();
        }

        // 流式 POST：逐行回调 window.__aiStream(id, type, status, data)
        // type=chunk（原始行）/ done（完整响应体，非流式时）/ error
        @JavascriptInterface
        public void httpPostStream(final String url, final String headersJson,
                                   final String body, final String id) {
            httpCancelled.remove(id);
            new Thread(new Runnable() {
                public void run() {
                    int status = 0;
                    try {
                        HttpURLConnection c = (HttpURLConnection)
                                new URL(url).openConnection();
                        httpConns.put(id, c);
                        c.setRequestMethod("POST");
                        c.setDoOutput(true);
                        c.setConnectTimeout(30000);
                        c.setReadTimeout(180000);
                        JSONObject h = new JSONObject(headersJson);
                        Iterator<String> keys = h.keys();
                        while (keys.hasNext()) {
                            String k = keys.next();
                            c.setRequestProperty(k, h.getString(k));
                        }
                        OutputStream os = c.getOutputStream();
                        os.write(body.getBytes("UTF-8"));
                        os.close();
                        status = c.getResponseCode();
                        boolean ok = status >= 200 && status < 300;
                        InputStream in = ok ? c.getInputStream() : c.getErrorStream();
                        if (in == null) in = new java.io.ByteArrayInputStream(new byte[0]);
                        String ctype = c.getContentType();
                        boolean sse = ok && ctype != null
                                && ctype.toLowerCase().contains("text/event-stream");
                        if (!sse) {
                            String resp = readAll(in);
                            jsCallback("window.__aiStream && window.__aiStream('"
                                    + id + "','done'," + status + ","
                                    + JSONObject.quote(resp) + ")");
                        } else {
                            BufferedReader br = new BufferedReader(
                                    new InputStreamReader(in, "UTF-8"));
                            String line;
                            while ((line = br.readLine()) != null) {
                                if (Boolean.TRUE.equals(httpCancelled.get(id))) break;
                                if (line.isEmpty()) continue;
                                jsCallback("window.__aiStream && window.__aiStream('"
                                        + id + "','chunk'," + status + ","
                                        + JSONObject.quote(line) + ")");
                            }
                            boolean cancelled =
                                    Boolean.TRUE.equals(httpCancelled.get(id));
                            jsCallback("window.__aiStream && window.__aiStream('"
                                    + id + "','" + (cancelled ? "cancelled" : "done")
                                    + "'," + status + ",'')");
                        }
                    } catch (Exception e) {
                        boolean cancelled =
                                Boolean.TRUE.equals(httpCancelled.get(id));
                        jsCallback("window.__aiStream && window.__aiStream('"
                                + id + "','" + (cancelled ? "cancelled" : "error")
                                + "'," + status + ","
                                + JSONObject.quote(String.valueOf(e.getMessage())) + ")");
                    } finally {
                        httpConns.remove(id);
                        httpCancelled.remove(id);
                    }
                }
            }).start();
        }

        @JavascriptInterface
        public void requestAllFiles() {
            try {
                Intent intent = new Intent(
                        android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
                intent.setData(Uri.parse("package:" + getPackageName()));
                startActivity(intent);
            } catch (Exception e) {
                try {
                    startActivity(new Intent(
                            android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                } catch (Exception ignored) {}
            }
        }

        @JavascriptInterface
        public String storageInfo() {
            return storageRoot().getAbsolutePath();
        }

        @JavascriptInterface
        public void pickApk() {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("*/*");
            intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                    "application/vnd.android.package-archive",
                    "application/octet-stream", "*/*"});
            startActivityForResult(intent, 1001);
        }

        @JavascriptInterface
        public String rootCheck() {
            String su = findSu();
            if (su != null) return "uid=0(root) 可用，经 " + su;
            return "不可用。逐路径结果：\n" + suProbeLog
                    + "处理：打开 Magisk → 超级用户 → 给「APK AI 工坊」授权，"
                    + "或重新打开本应用时在授权弹窗点「允许」；"
                    + "若 Magisk 里没有本应用记录，检查 Magisk 是否隐藏/拒绝列表。";
        }

        @JavascriptInterface
        public String listApps() {
            try {
                PackageManager pm = getPackageManager();
                List<ApplicationInfo> apps = pm.getInstalledApplications(0);
                JSONArray arr = new JSONArray();
                for (ApplicationInfo ai : apps) {
                    if ((ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0) continue;
                    JSONObject o = new JSONObject();
                    o.put("name", pm.getApplicationLabel(ai).toString());
                    o.put("pkg", ai.packageName);
                    o.put("path", ai.sourceDir);
                    JSONArray splits = new JSONArray();
                    if (ai.splitSourceDirs != null)
                        for (String sp : ai.splitSourceDirs) splits.put(sp);
                    o.put("splits", splits);
                    arr.put(o);
                }
                return arr.toString();
            } catch (Exception e) {
                return "[]";
            }
        }

        @JavascriptInterface
        public String analyzeApk(String path) {
            try {
                PackageManager pm = getPackageManager();
                int flags = PackageManager.GET_PERMISSIONS
                        | PackageManager.GET_ACTIVITIES
                        | PackageManager.GET_SERVICES
                        | PackageManager.GET_RECEIVERS
                        | PackageManager.GET_PROVIDERS
                        | PackageManager.GET_SIGNATURES;
                PackageInfo pi = pm.getPackageArchiveInfo(path, flags);
                JSONObject o = new JSONObject();
                File f = new File(path);
                o.put("fileSize", f.length());
                if (pi != null) {
                    o.put("pkg", pi.packageName);
                    o.put("versionName", pi.versionName);
                    o.put("versionCode", pi.versionCode);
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
                    try {
                        ApplicationInfo ai2 = pm.getApplicationInfo(pi.packageName, 0);
                        JSONArray sp = new JSONArray();
                        if (ai2.splitSourceDirs != null)
                            for (String x : ai2.splitSourceDirs) sp.put(x);
                        o.put("splits", sp);
                    } catch (Exception ignored) { o.put("splits", new JSONArray()); }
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
                    if (ln.contains("libjiagu") || ln.contains(".jiagu")) packer = "极固加固";
                    else if (ln.contains("libdexhelper") || ln.contains("libsecexe")
                            || ln.contains("libsecmain")) packer = "梆梆/爱加密加固";
                    else if (ln.contains("libshella") || ln.contains("libshell"))
                        packer = "腾讯乐固加固";
                    else if (ln.contains("libprotectclass")) packer = "360加固";
                    else if (ln.contains("libchaosvmp") || ln.contains("libvmprotect"))
                        packer = "VMP 加固";
                    else if (ln.contains("libnesec")) packer = "网易易盾加固";
                    else if (ln.contains("libbaiduprotect")) packer = "百度加固";
                    else if (ln.contains("libsgmain") || ln.contains("libsgsecurity"))
                        packer = "阿里聚安全加固";
                    else if (ln.contains("libddog")) packer = "娜迦加固";
                    else if (ln.contains("libpairipcore")) packer = "Google PairIP";
                    else if (ln.contains("libdexguard")) packer = "DexGuard";
                    if (!packer.isEmpty() && packerEvidence.length() < 10) {
                        boolean dup = false;
                        for (int i = 0; i < packerEvidence.length(); i++)
                            if (packerEvidence.optString(i).equals(n)) dup = true;
                        if (!dup && (ln.contains("lib") || ln.contains("jiagu")
                                || ln.contains("shell") || ln.contains("protect")
                                || ln.contains("sec") || ln.contains("pairip")
                                || ln.contains("dexguard") || ln.contains("nesec")
                                || ln.contains("ddog") || ln.contains("sgmain")))
                            packerEvidence.put(n);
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
                    }
                } catch (Exception ignored) {}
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
            } catch (Exception e) {
                return "{\"error\":\"" + e.getMessage() + "\"}";
            }
        }


        private File workspaceRoot() {
            File root = new File(storageRoot(), "projects");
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

        private String openWorkspaceInternal(String apkPath, String pkg,
                                             boolean force) {
            try {
                String safePkg = pkg.replaceAll("[^A-Za-z0-9_.-]", "_");
                if (safePkg.isEmpty() || safePkg.contains(".."))
                    return "ERROR: 包名不合法";
                File dir = new File(workspaceRoot(), safePkg);
                File marker = new File(dir, ".opened");
                File apk = new File(apkPath);
                String stamp = apkPath + "\n" + apk.length() + "\n"
                        + apk.lastModified();
                if (marker.exists() && !force) {
                    String old = new String(java.nio.file.Files.readAllBytes(
                            marker.toPath()), "UTF-8").trim();
                    if (old.equals(stamp)) return dir.getAbsolutePath();
                    if (!old.contains("\n") && old.equals(apkPath)) {
                        // 旧版标记只有路径且相同：升级标记，不重解包以保留修改
                        FileOutputStream mf = new FileOutputStream(marker);
                        mf.write(stamp.getBytes("UTF-8")); mf.close();
                        return dir.getAbsolutePath();
                    }
                    return "STALE\n" + dir.getAbsolutePath()
                            + "\n源 APK 已变化（路径/大小/时间与上次解包不同）";
                }
                dir.mkdirs();
                ZipFile zip = new ZipFile(apkPath);
                Enumeration<? extends ZipEntry> en = zip.entries();
                byte[] buf = new byte[65536];
                String dirCanon = dir.getCanonicalPath();
                while (en.hasMoreElements()) {
                    ZipEntry e = en.nextElement();
                    File out = new File(dir, e.getName());
                    if (!out.getCanonicalPath().equals(dirCanon)
                            && !out.getCanonicalPath().startsWith(
                                    dirCanon + File.separator)) continue;
                    if (e.isDirectory()) { out.mkdirs(); continue; }
                    out.getParentFile().mkdirs();
                    InputStream in = zip.getInputStream(e);
                    FileOutputStream fos = new FileOutputStream(out);
                    int n;
                    while ((n = in.read(buf)) > 0) fos.write(buf, 0, n);
                    fos.close(); in.close();
                }
                zip.close();
                writeOrigHashes(dir);
                FileOutputStream mf = new FileOutputStream(marker);
                mf.write(stamp.getBytes("UTF-8")); mf.close();
                return dir.getAbsolutePath();
            } catch (Exception e) {
                return "ERROR: " + e.getMessage();
            }
        }

        private void writeOrigHashes(File dir) {
            try {
                StringBuilder sb = new StringBuilder();
                collectHashes(dir, dir, sb);
                FileOutputStream fos = new FileOutputStream(new File(dir, ".orig_hashes"));
                fos.write(sb.toString().getBytes("UTF-8"));
                fos.close();
            } catch (Exception ignored) {}
        }
        private void collectHashes(File root, File dir, StringBuilder sb) throws Exception {
            File[] fs = dir.listFiles();
            if (fs == null) return;
            for (File f : fs) {
                String rel = root.toURI().relativize(f.toURI()).getPath();
                if (rel.equals(".opened") || rel.equals(".orig_hashes")
                        || rel.startsWith("out/") || rel.startsWith(".snapshots/")
                        || rel.startsWith("_splits/")) continue;
                if (f.isDirectory()) collectHashes(root, f, sb);
                else sb.append(rel).append('\t').append(sha256(f)).append('\n');
            }
        }
        private String sha256(File f) throws Exception {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            FileInputStream in = new FileInputStream(f);
            byte[] buf = new byte[65536]; int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
            in.close();
            StringBuilder hex = new StringBuilder();
            for (byte b : md.digest()) hex.append(String.format("%02x", b));
            return hex.toString();
        }
        private java.util.Map<String, String> origHashes(File dir) {
            java.util.Map<String, String> map = new java.util.HashMap<String, String>();
            try {
                File hf = new File(dir, ".orig_hashes");
                if (!hf.exists()) return map;
                for (String line : new String(java.nio.file.Files.readAllBytes(
                        hf.toPath()), "UTF-8").split("\n")) {
                    int t = line.indexOf('\t');
                    if (t > 0) map.put(line.substring(0, t), line.substring(t + 1).trim());
                }
            } catch (Exception ignored) {}
            return map;
        }

        @JavascriptInterface
        public String openWorkspaceSplits(String apkPath, String pkg,
                                          String splitsJson, boolean force) {
            String r = openWorkspaceInternal(apkPath, pkg, force);
            if (r.startsWith("ERROR") || r.startsWith("STALE")) return r;
            try {
                JSONArray arr = new JSONArray(splitsJson == null ? "[]" : splitsJson);
                if (arr.length() == 0) return r;
                File ws = new File(r);
                for (int i = 0; i < arr.length(); i++) {
                    String sp = arr.optString(i);
                    String name = new File(sp).getName().replaceAll("(?i)\\.apk$", "");
                    File dir = new File(ws, "_splits/" + name);
                    if (dir.exists() && !force) continue;
                    dir.mkdirs();
                    ZipFile zip = new ZipFile(sp);
                    Enumeration<? extends ZipEntry> en = zip.entries();
                    byte[] buf = new byte[65536];
                    String canon = dir.getCanonicalPath();
                    while (en.hasMoreElements()) {
                        ZipEntry e = en.nextElement();
                        File out = new File(dir, e.getName());
                        if (!out.getCanonicalPath().startsWith(canon + File.separator)) continue;
                        if (e.isDirectory()) { out.mkdirs(); continue; }
                        out.getParentFile().mkdirs();
                        InputStream in = zip.getInputStream(e);
                        FileOutputStream fos = new FileOutputStream(out);
                        int n; while ((n = in.read(buf)) > 0) fos.write(buf, 0, n);
                        fos.close(); in.close();
                    }
                    zip.close();
                }
                return r;
            } catch (Exception e) { return "ERROR: split 解包失败: " + e.getMessage(); }
        }

        @JavascriptInterface
        public String reopenMerge(String apkPath, String pkg) {
            try {
                String safePkg = pkg.replaceAll("[^A-Za-z0-9_.-]", "_");
                File dir = new File(workspaceRoot(), safePkg);
                java.util.Map<String, String> orig = origHashes(dir);
                File tmp = new File(workspaceRoot(), safePkg + ".tmp-merge");
                deleteRec(tmp);
                // 先解新包到临时目录（复用逻辑：手动解压）
                tmp.mkdirs();
                ZipFile zip = new ZipFile(apkPath);
                Enumeration<? extends ZipEntry> en = zip.entries();
                byte[] buf = new byte[65536];
                String canon = tmp.getCanonicalPath();
                while (en.hasMoreElements()) {
                    ZipEntry e = en.nextElement();
                    File out = new File(tmp, e.getName());
                    if (!out.getCanonicalPath().startsWith(canon + File.separator)) continue;
                    if (e.isDirectory()) { out.mkdirs(); continue; }
                    out.getParentFile().mkdirs();
                    InputStream in = zip.getInputStream(e);
                    FileOutputStream fos = new FileOutputStream(out);
                    int n; while ((n = in.read(buf)) > 0) fos.write(buf, 0, n);
                    fos.close(); in.close();
                }
                zip.close();
                int updated = 0, kept = 0;
                java.util.List<File> stack = new ArrayList<File>();
                stack.add(tmp);
                while (!stack.isEmpty()) {
                    File cur = stack.remove(stack.size() - 1);
                    File[] fs = cur.listFiles();
                    if (fs == null) continue;
                    for (File f : fs) {
                        if (f.isDirectory()) { stack.add(f); continue; }
                        String rel = tmp.toURI().relativize(f.toURI()).getPath();
                        File dst = new File(dir, rel);
                        String oldHash = orig.get(rel);
                        boolean modified = dst.exists() && oldHash != null
                                && !oldHash.equals(sha256(dst));
                        if (modified) { kept++; continue; }
                        dst.getParentFile().mkdirs();
                        copyRec(f, dst);
                        updated++;
                    }
                }
                deleteRec(tmp);
                writeOrigHashes(dir);
                File apk = new File(apkPath);
                FileOutputStream mf = new FileOutputStream(new File(dir, ".opened"));
                mf.write((apkPath + "\n" + apk.length() + "\n" + apk.lastModified())
                        .getBytes("UTF-8"));
                mf.close();
                return dir.getAbsolutePath() + "\n合并完成：更新未改文件 " + updated
                        + " 个，保留你的修改 " + kept + " 个";
            } catch (Exception e) { return "ERROR: " + e.getMessage(); }
        }

        @JavascriptInterface
        public String listDir(String path) {
            try {
                File dir = new File(path);
                File[] files = dir.listFiles();
                JSONArray arr = new JSONArray();
                if (files != null) {
                    java.util.Arrays.sort(files, new java.util.Comparator<File>() {
                        public int compare(File a, File b) {
                            if (a.isDirectory() != b.isDirectory())
                                return a.isDirectory() ? -1 : 1;
                            return a.getName().compareToIgnoreCase(b.getName());
                        }
                    });
                    java.util.Map<String, String> orig = null;
                    File wsRoot = null;
                    File probe = dir;
                    while (probe != null) {
                        if (new File(probe, ".orig_hashes").exists()) { wsRoot = probe; break; }
                        probe = probe.getParentFile();
                    }
                    if (wsRoot != null) orig = origHashes(wsRoot);
                    for (File f : files) {
                        if (f.getName().equals(".opened")
                                || f.getName().equals(".orig_hashes")) continue;
                        JSONObject o = new JSONObject();
                        o.put("name", f.getName());
                        o.put("path", f.getAbsolutePath());
                        o.put("dir", f.isDirectory());
                        o.put("size", f.isDirectory() ? 0 : f.length());
                        o.put("mtime", f.lastModified());
                        boolean modified = false;
                        if (orig != null && !f.isDirectory()) {
                            String rel = wsRoot.toURI().relativize(f.toURI()).getPath();
                            String oh = orig.get(rel);
                            modified = oh == null || !oh.equals(sha256(f));
                        }
                        o.put("modified", modified);
                        arr.put(o);
                    }
                }
                return arr.toString();
            } catch (Exception e) {
                return "[]";
            }
        }

        @JavascriptInterface
        public String readFile(String path) {
            try {
                File f = new File(path);
                if (f.length() > 4 * 1024 * 1024)
                    return "ERROR: 文件太大（" + f.length() + " 字节），用分段读取";
                FileInputStream in = new FileInputStream(f);
                byte[] data = new byte[(int) f.length()];
                int off = 0, n;
                while ((n = in.read(data, off, data.length - off)) > 0) off += n;
                in.close();
                for (byte b : data) if (b == 0) return "ERROR: 二进制文件，不能文本编辑";
                return new String(data, "UTF-8");
            } catch (Exception e) {
                return "ERROR: " + e.getMessage();
            }
        }

        @JavascriptInterface
        public String writeFile(String path, String content) {
            try {
                capture(path);
                File target = new File(path);
                if (target.getParentFile() != null) target.getParentFile().mkdirs();
                FileOutputStream fos = new FileOutputStream(path);
                fos.write(content.getBytes("UTF-8"));
                fos.close();
                return "OK";
            } catch (Exception e) {
                return "ERROR: " + e.getMessage();
            }
        }

        @JavascriptInterface
        public String listProjects() {
            try {
                File[] dirs = workspaceRoot().listFiles();
                JSONArray arr = new JSONArray();
                if (dirs != null) for (File d : dirs) {
                    if (!d.isDirectory()) continue;
                    JSONObject o = new JSONObject();
                    o.put("name", d.getName());
                    o.put("path", d.getAbsolutePath());
                    o.put("size", dirSize(d));
                    File snaps = new File(d, ".snapshots");
                    File[] sf = snaps.listFiles();
                    o.put("snapshots", sf == null ? 0 : sf.length);
                    arr.put(o);
                }
                return arr.toString();
            } catch (Exception e) {
                return "[]";
            }
        }

        private long dirSize(File d) {
            long total = 0;
            File[] fs = d.listFiles();
            if (fs == null) return 0;
            for (File f : fs) total += f.isDirectory() ? dirSize(f) : f.length();
            return total;
        }

        @JavascriptInterface
        public String packVersion(String wsPath, String oldName,
                                  String newName, int newCode) {
            try {
                File ws = new File(wsPath);
                if (!ws.isDirectory()) return "ERROR: 工作区不存在，先打开工作区";
                if (!new File(ws, "AndroidManifest.xml").exists())
                    return "ERROR: 工作区缺 AndroidManifest.xml，不能打包";
                boolean hasDex = false;
                File[] top = ws.listFiles();
                if (top != null) for (File t : top)
                    if (t.getName().endsWith(".dex")) hasDex = true;
                if (!hasDex) return "ERROR: 工作区没有 dex 文件，不能打包";
                if (newName == null || !newName.matches("[0-9A-Za-z._-]+"))
                    return "ERROR: 版本号只能用数字字母和 ._-";
                File manifest = new File(ws, "AndroidManifest.xml");
                String r = Packer.patchVersion(manifest, oldName, newName, newCode);
                if (!"OK".equals(r)) return r;
                File outDir = new File(storageRoot(), "output");
                outDir.mkdirs();
                File unsigned = new File(outDir, ".unsigned-" + System.currentTimeMillis() + ".apk");
                Packer.zipWorkspace(ws, unsigned);
                File signed = Packer.uniqueFile(outDir,
                        ws.getName() + "_" + newName + ".apk");
                Packer.sign(MainActivity.this, unsigned, signed);
                long signedSize = signed.length();
                unsigned.delete();
                return "OK\n" + signed.getAbsolutePath() + "\n大小 " + signedSize + " 字节";
            } catch (Exception e) {
                return "ERROR: " + e.getMessage();
            }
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
            try {
                File ws = new File(wsPath == null ? "" : wsPath);
                if (!ws.isDirectory()) return "ERROR: 工作区不存在，先选择分析应用";
                if (!new File(ws, "AndroidManifest.xml").exists())
                    return "ERROR: 工作区缺 AndroidManifest.xml，不能打包";
                boolean hasDex = false;
                File[] top = ws.listFiles();
                if (top != null) for (File t : top)
                    if (t.getName().endsWith(".dex")) hasDex = true;
                if (!hasDex) return "ERROR: 工作区没有 dex 文件，不能打包";
                if (newName != null && !newName.trim().isEmpty()) {
                    if (!newName.matches("[0-9A-Za-z._-]+"))
                        return "ERROR: 版本号只能用数字字母和 ._-";
                    String r = Packer.patchVersion(
                            new File(ws, "AndroidManifest.xml"),
                            "", newName.trim(), newCode);
                    if (!"OK".equals(r)) return r;
                }
                String name = outputName == null ? "" : outputName.trim();
                name = name.replaceAll("[/\\\\]", "_");
                if (name.isEmpty()) name = ws.getName() + "_mod.apk";
                if (!name.toLowerCase().endsWith(".apk")) name += ".apk";
                File outDir = new File(ws, "out");
                outDir.mkdirs();
                File unsigned = new File(outDir, ".unsigned.apk");
                Packer.zipWorkspace(ws, unsigned);
                File signed = new File(outDir, name);
                Packer.sign(MainActivity.this, unsigned, signed);
                long size = signed.length();
                unsigned.delete();
                return "OK 打包完成\n产物路径: " + signed.getAbsolutePath()
                        + "\n大小: " + size + " 字节"
                        + "\n测试签名与原版不同，安装前先卸载原版。";
            } catch (Exception e) {
                return "ERROR: 打包失败: " + e.getMessage();
            }
        }

        @JavascriptInterface
        public String logcat(String pkg, int lines) {
            if (pkg == null) pkg = "";
            if (!pkg.isEmpty() && !pkg.matches("[A-Za-z0-9_.]+"))
                return "ERROR: 包名不合法，已拒绝拼接命令";
            int n = Math.max(100, Math.min(5000, lines));
            String pattern = pkg.isEmpty() ? "AndroidRuntime|FATAL"
                    : pkg.replace(".", "\\.") + "|AndroidRuntime|FATAL";
            String cmd = "logcat -d -t " + n + " | grep -i -E '" + pattern
                    + "' | tail -n 200";
            try {
                CmdResult r = runSu(cmd, 30000);
                if (!r.out.trim().isEmpty()) return r.out;
                return r.err.trim().isEmpty() ? "" : "ERROR: " + r.err.trim();
            } catch (Exception e) {
                // 无 root 时退回普通 logcat（只能看本应用相关日志）
                try {
                    CmdResult r = runCmd(new String[]{"sh", "-c", cmd}, 30000);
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
                android.app.ActivityManager am=(android.app.ActivityManager)getSystemService(ACTIVITY_SERVICE);
                android.app.ActivityManager.MemoryInfo mi=new android.app.ActivityManager.MemoryInfo();
                am.getMemoryInfo(mi);
                o.put("ramFreeMB",mi.availMem/1048576); o.put("ramTotalMB",mi.totalMem/1048576);
                return o.toString();
            } catch(Exception e){ return "{\"error\":\""+e.getMessage()+"\"}"; }
        }

        // 终端：普通 sh 或 root su，60 秒超时，输出截断
        @JavascriptInterface
        public String runShell(String cmd, boolean root) {
            try {
                if(cmd==null||cmd.trim().isEmpty()) return "ERROR: 命令为空";
                CmdResult r = root ? runSu(cmd,60000)
                    : runCmd(new String[]{"sh","-c",cmd},60000);
                String out=r.out+(r.err.trim().isEmpty()?"":"\n[stderr]\n"+r.err);
                if(r.timeout) out+="\n[超时已终止]";
                out+="\n[exit="+r.exit+"]";
                return out.length()>20000?out.substring(0,20000)+"\n…(截断)":out;
            } catch(Exception e){ return "ERROR: "+e.getMessage(); }
        }

        private int u32(byte[] d,int o){return (d[o]&0xff)|((d[o+1]&0xff)<<8)|((d[o+2]&0xff)<<16)|((d[o+3]&0xff)<<24);}
        private int u16(byte[] d,int o){return (d[o]&0xff)|((d[o+1]&0xff)<<8);}
        private String dexStr(byte[] d,int[] offs,int idx){
            if (idx < 0 || idx >= offs.length) return "";
            try { return DexTools.decodeMutf8(d, offs[idx]); }
            catch (Exception ex) { return ""; }
        }

        // Dex 搜索：mode=strings/classes/methods，关键词子串（忽略大小写）
        @JavascriptInterface
        public String dexSearch(String apkPath,String keyword,String mode){
            try{
                if(keyword==null||keyword.trim().isEmpty()) return "ERROR: 填关键词";
                String kw=keyword.trim().toLowerCase();
                JSONArray hits=new JSONArray(); int total=0;
                // apkPath 可为 APK 文件 / .dex 文件 / 工作区目录（扫目录下 *.dex）
                java.util.List<Object[]> dexList=new java.util.ArrayList<>();
                File src=new File(apkPath==null?"":apkPath);
                if(src.isDirectory()){
                    File[] fs=src.listFiles();
                    if(fs!=null)for(File f:fs)if(f.getName().toLowerCase().endsWith(".dex"))
                        dexList.add(new Object[]{f.getName(),java.nio.file.Files.readAllBytes(f.toPath())});
                    if(dexList.isEmpty())return "ERROR: 工作区目录下没有 .dex 文件："+apkPath;
                }else if(src.isFile()&&src.getName().toLowerCase().endsWith(".dex")){
                    dexList.add(new Object[]{src.getName(),java.nio.file.Files.readAllBytes(src.toPath())});
                }else if(src.isFile()){
                    ZipFile zip=new ZipFile(src);
                    Enumeration<? extends ZipEntry> en=zip.entries();
                    while(en.hasMoreElements()){
                        ZipEntry e=en.nextElement();
                        if(!e.getName().endsWith(".dex")) continue;
                        InputStream in=zip.getInputStream(e);
                        java.io.ByteArrayOutputStream bos=new java.io.ByteArrayOutputStream();
                        byte[] buf=new byte[65536]; int n;
                        while((n=in.read(buf))>0)bos.write(buf,0,n);
                        in.close();
                        dexList.add(new Object[]{e.getName(),bos.toByteArray()});
                    }
                    zip.close();
                    if(dexList.isEmpty())return "ERROR: APK 内没有 .dex："+apkPath;
                }else return "ERROR: 路径不存在："+apkPath;
                for(Object[] dexItem:dexList){
                    if(hits.length()>=300)break;
                    String dexName=(String)dexItem[0]; byte[] d=(byte[])dexItem[1];
                    if(d.length<0x70) continue;
                    int sN=u32(d,0x38),sO=u32(d,0x3c);
                    int[] offs=new int[sN];
                    for(int i=0;i<sN;i++)offs[i]=u32(d,sO+i*4);
                    if("classes".equals(mode)){
                        int tN=u32(d,0x40),tO=u32(d,0x44);
                        for(int i=0;i<tN&&hits.length()<300;i++){
                            String c=dexStr(d,offs,u32(d,tO+i*4));
                            if(c.toLowerCase().contains(kw)){total++;hits.put(dexName+"  "+c);}
                        }
                    }else if("methods".equals(mode)){
                        int tN=u32(d,0x40),tO=u32(d,0x44);
                        int mN=u32(d,0x58),mO=u32(d,0x5c);
                        for(int i=0;i<mN&&hits.length()<300;i++){
                            int base=mO+i*8;
                            int cls=u16(d,base); int nameIdx=u32(d,base+4);
                            String name=dexStr(d,offs,nameIdx);
                            String clsName=(cls<tN)?dexStr(d,offs,u32(d,tO+cls*4)):"";
                            if(name.toLowerCase().contains(kw)||clsName.toLowerCase().contains(kw)){
                                total++;hits.put(dexName+"  "+clsName+" -> "+name);
                            }
                        }
                    }else{
                        for(int i=0;i<sN&&hits.length()<300;i++){
                            String str=dexStr(d,offs,i);
                            if(str.length()>1&&str.toLowerCase().contains(kw)){
                                total++;hits.put(dexName+"  "+(str.length()>200?str.substring(0,200):str));
                            }
                        }
                    }
                }
                JSONObject o=new JSONObject();o.put("total",total);o.put("hits",hits);
                return o.toString();
            }catch(Exception e){return "ERROR: "+e.getMessage();}
        }

        // 工作区全文搜索（文本文件，限 200 条）
        @JavascriptInterface
        public String searchWorkspace(String ws,String keyword){
            try{
                JSONArray hits=new JSONArray();
                searchDir(new File(ws),keyword.toLowerCase(),hits);
                JSONObject o=new JSONObject();o.put("hits",hits);return o.toString();
            }catch(Exception e){return "ERROR: "+e.getMessage();}
        }
        private void searchDir(File dir,String kw,JSONArray hits)throws Exception{
            if(hits.length()>=200||dir==null)return;
            File[] fs=dir.listFiles(); if(fs==null)return;
            for(File f:fs){
                if(hits.length()>=200)return;
                if(f.isDirectory()){searchDir(f,kw,hits);continue;}
                if(f.length()>512*1024)continue;
                String n=f.getName().toLowerCase();
                if(!(n.endsWith(".xml")||n.endsWith(".json")||n.endsWith(".txt")||n.endsWith(".html")||n.endsWith(".js")||n.endsWith(".java")||n.endsWith(".smali")||n.endsWith(".properties")||n.endsWith(".md")))continue;
                String[] lines=new String(java.nio.file.Files.readAllBytes(f.toPath()),"UTF-8").split("\n");
                for(int i=0;i<lines.length;i++)
                    if(lines[i].toLowerCase().contains(kw)){
                        hits.put(f.getAbsolutePath()+":"+(i+1)+"  "+lines[i].trim());
                        if(hits.length()>=200)return;
                    }
            }
        }

        // 文件操作：create/mkdir/delete/rename（rename 的 arg 为新名）
        @JavascriptInterface
        public String fileOp(String op,String path,String arg){
            try{
                File f=new File(path);
                if ("delete".equals(op) || "rename".equals(op) || "move".equals(op))
                    capture(path);
                if (("copy".equals(op) || "move".equals(op)) && arg != null)
                    capture(arg);
                if("create".equals(op)){f.getParentFile().mkdirs();
                    return f.createNewFile()?"OK":"ERROR: 已存在或创建失败";}
                if("mkdir".equals(op))return f.mkdirs()?"OK":"ERROR: 创建失败";
                if("delete".equals(op))return deleteRec(f)?"OK":"ERROR: 删除失败";
                if("copy".equals(op)||"move".equals(op)){
                    if(arg==null||arg.trim().isEmpty())return "ERROR: 目标路径为空";
                    if(!f.exists())return "ERROR: 源不存在: "+path;
                    File dst=new File(arg);
                    if(dst.getParentFile()!=null)dst.getParentFile().mkdirs();
                    if("move".equals(op)&&f.renameTo(dst))return "OK 已移动到 "+dst.getAbsolutePath();
                    copyRec(f,dst);
                    if("move".equals(op))deleteRec(f);
                    return "OK 已"+("move".equals(op)?"移动":"复制")+"到 "+dst.getAbsolutePath();}
                if("rename".equals(op)){
                    if(arg==null||arg.contains("/")||arg.contains(".."))return "ERROR: 新名不合法";
                    return f.renameTo(new File(f.getParentFile(),arg))?"OK":"ERROR: 重命名失败";}
                return "ERROR: 未知操作";
            }catch(Exception e){return "ERROR: "+e.getMessage();}
        }
        private void copyRec(File src,File dst)throws Exception{
            if(src.isDirectory()){
                dst.mkdirs();
                File[] c=src.listFiles();
                if(c!=null)for(File x:c)copyRec(x,new File(dst,x.getName()));
            }else{
                FileInputStream in=new FileInputStream(src);
                FileOutputStream out=new FileOutputStream(dst);
                byte[] buf=new byte[65536];int n;
                while((n=in.read(buf))>0)out.write(buf,0,n);
                in.close();out.close();
            }
        }
        private boolean deleteRec(File f){
            if(f.isDirectory()){File[] c=f.listFiles();if(c!=null)for(File x:c)deleteRec(x);}
            return f.delete();
        }

        // 应用操作：launch/forceStop/clearData/install
        @JavascriptInterface
        public String appAction(String action,String pkg,String path){
            try{
                if("launch".equals(action)){
                    Intent i=getPackageManager().getLaunchIntentForPackage(pkg);
                    if(i==null)return "ERROR: 无启动入口";
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);startActivity(i);return "OK 已启动 "+pkg;
                }
                if(pkg!=null&&!pkg.matches("[A-Za-z0-9_.]+"))return "ERROR: 包名不合法";
                if("forceStop".equals(action))return runShell("am force-stop "+pkg,true);
                if("clearData".equals(action))return runShell("pm clear "+pkg,true);
                if("install".equals(action)){
                    if(path==null||path.contains("'"))return "ERROR: 路径不合法";
                    return runShell("pm install -r '"+path+"'",true);
                }
                return "ERROR: 未知操作";
            }catch(Exception e){return "ERROR: "+e.getMessage();}
        }

        // 生成 LSPosed 脚本插件模板（原创骨架，部署到插件目录自行改）
        @JavascriptInterface
        public String makePlugin(String name,String targetPkg,String cls,String method){
            try{
                String safe=name.replaceAll("[^A-Za-z0-9_\\u4e00-\\u9fff-]","_");
                File dir=new File(new File(storageRoot(),"plugins"),safe);
                dir.mkdirs();
                String info="name="+name+"\nauthor=APK AI 工坊\ntarget="+targetPkg+"\nversion=1.0\n";
                String main="// "+name+" 插件骨架（在宿主进程内运行，改完重启宿主生效）\n"
                    +"// 目标包: "+targetPkg+"\n"
                    +"log(\""+name+" loaded\");\n"
                    +"hook(\""+cls+"\", \""+method+"\", function(param){\n"
                    +"    log(\""+method+" called, args=\" + param.args);\n"
                    +"    // param.setResult(...); // 需要改返回值时取消注释\n"
                    +"    return param;\n"
                    +"});\n";
                writeText(new File(dir,"info.prop"),info);
                writeText(new File(dir,"main.java"),main);
                return "OK\n"+dir.getAbsolutePath()+"\n含 info.prop 与 main.java，部署位置与 Hook API 以你用的模块框架文档为准。";
            }catch(Exception e){return "ERROR: "+e.getMessage();}
        }
        private void writeText(File f,String t)throws Exception{
            FileOutputStream fos=new FileOutputStream(f);
            fos.write(t.getBytes("UTF-8"));fos.close();
        }


        // ---- v2.6 新增桥方法 ----
        @JavascriptInterface
        public String runShellTimeout(String cmd, boolean root, int sec) {
            try {
                if (cmd == null || cmd.trim().isEmpty()) return "ERROR: 命令为空";
                int s = Math.max(1, Math.min(3600, sec));
                CmdResult r = root ? runSu(cmd, s * 1000L)
                        : runCmd(new String[]{"sh", "-c", cmd}, s * 1000L);
                String out = r.out + (r.err.trim().isEmpty() ? "" : "\n[stderr]\n" + r.err);
                if (r.timeout) out += "\n[超时 " + s + " 秒已终止，以上为已输出部分]";
                out += "\n[exit=" + r.exit + "]";
                return out.length() > 30000
                        ? out.substring(0, 30000) + "\n…(截断，共 " + out.length() + " 字)" : out;
            } catch (Exception e) { return "ERROR: " + e.getMessage(); }
        }

        @JavascriptInterface
        public String readFileRange(String path, long offset, int length) {
            try {
                File f = new File(path);
                if (!f.isFile()) return "ERROR: 文件不存在";
                int len = Math.max(1000, Math.min(1000000, length));
                long off = Math.max(0, Math.min(offset, f.length()));
                java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r");
                raf.seek(off);
                byte[] data = new byte[(int) Math.min(len, f.length() - off)];
                raf.readFully(data);
                raf.close();
                for (byte b : data) if (b == 0) return "ERROR: 二进制文件，用十六进制查看";
                JSONObject o = new JSONObject();
                o.put("content", new String(data, "UTF-8"));
                o.put("offset", off);
                o.put("total", f.length());
                o.put("next", off + data.length);
                o.put("truncated", off + data.length < f.length());
                return o.toString();
            } catch (Exception e) { return "ERROR: " + e.getMessage(); }
        }

        @JavascriptInterface
        public String readHex(String path, long offset, int length) {
            try {
                File f = new File(path);
                int len = Math.max(256, Math.min(65536, length));
                long off = Math.max(0, Math.min(offset, f.length()));
                java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r");
                raf.seek(off);
                byte[] data = new byte[(int) Math.min(len, f.length() - off)];
                raf.readFully(data);
                raf.close();
                StringBuilder sb = new StringBuilder();
                StringBuilder strs = new StringBuilder();
                for (int i = 0; i < data.length; i += 16) {
                    sb.append(String.format("%08x  ", off + i));
                    StringBuilder asc = new StringBuilder();
                    for (int j = 0; j < 16; j++) {
                        if (i + j < data.length) {
                            int v = data[i + j] & 0xff;
                            sb.append(String.format("%02x ", v));
                            asc.append(v >= 32 && v < 127 ? (char) v : '.');
                        } else sb.append("   ");
                    }
                    sb.append(" |").append(asc).append("|\n");
                }
                // 可打印字符串提取（>=4）
                StringBuilder cur = new StringBuilder();
                for (byte b : data) {
                    int v = b & 0xff;
                    if (v >= 32 && v < 127) cur.append((char) v);
                    else { if (cur.length() >= 4) strs.append(cur).append('\n'); cur.setLength(0); }
                }
                if (cur.length() >= 4) strs.append(cur);
                return sb.toString() + "\n--- 字符串 ---\n" + strs
                        + "\n[共 " + f.length() + " 字节，本段 " + off + "-" + (off + data.length) + "]";
            } catch (Exception e) { return "ERROR: " + e.getMessage(); }
        }

        @JavascriptInterface
        public String imageDataUrl(String path) {
            try {
                File f = new File(path);
                if (f.length() > 3 * 1024 * 1024) return "ERROR: 图片太大";
                byte[] data = java.nio.file.Files.readAllBytes(f.toPath());
                String mime = path.toLowerCase().endsWith(".png") ? "image/png"
                        : path.toLowerCase().endsWith(".webp") ? "image/webp" : "image/jpeg";
                return "data:" + mime + ";base64,"
                        + android.util.Base64.encodeToString(data, android.util.Base64.NO_WRAP);
            } catch (Exception e) { return "ERROR: " + e.getMessage(); }
        }

        private File wsManifest(String ws) { return new File(ws, "AndroidManifest.xml"); }

        @JavascriptInterface
        public String manifestInfo(String ws) {
            try {
                byte[] data = java.nio.file.Files.readAllBytes(wsManifest(ws).toPath());
                Axml.Info in = Axml.parse(data);
                JSONObject o = new JSONObject();
                o.put("pkg", in.pkg); o.put("versionName", in.versionName);
                o.put("versionCode", in.versionCode);
                o.put("label", in.label); o.put("labelIsRef", in.labelIsRef);
                o.put("applicationClass", in.applicationClass);
                o.put("debuggable", in.debuggable); o.put("allowBackup", in.allowBackup);
                o.put("entryActivity", in.entryActivity);
                JSONArray perms = new JSONArray();
                for (String p : in.permissions) perms.put(p);
                o.put("permissions", perms);
                JSONArray comps = new JSONArray();
                for (Axml.Comp c : in.components) {
                    JSONObject co = new JSONObject();
                    co.put("name", c.name); co.put("type", c.type);
                    co.put("exported", c.exported == null ? JSONObject.NULL : c.exported);
                    comps.put(co);
                }
                o.put("components", comps);
                return o.toString();
            } catch (Exception e) { return "ERROR: " + e.getMessage(); }
        }

        @JavascriptInterface
        public String manifestEdit(String ws, String json) {
            try {
                JSONObject j = new JSONObject(json == null ? "{}" : json);
                Axml.Edit ed = new Axml.Edit();
                if (j.has("versionName") && !j.isNull("versionName")) ed.versionName = j.optString("versionName");
                if (j.has("versionCode") && !j.isNull("versionCode")) ed.versionCode = j.optInt("versionCode");
                if (j.has("label") && !j.isNull("label")) ed.label = j.optString("label");
                JSONArray add = j.optJSONArray("addPerms");
                if (add != null) { ed.addPerms = new ArrayList<String>();
                    for (int i = 0; i < add.length(); i++) ed.addPerms.add(add.optString(i)); }
                JSONArray rem = j.optJSONArray("removePerms");
                if (rem != null) { ed.removePerms = new ArrayList<String>();
                    for (int i = 0; i < rem.length(); i++) ed.removePerms.add(rem.optString(i)); }
                JSONObject exp = j.optJSONObject("exported");
                if (exp != null) { ed.exported = new java.util.HashMap<String, Boolean>();
                    Iterator<String> ks = exp.keys();
                    while (ks.hasNext()) { String k = ks.next(); ed.exported.put(k, exp.optBoolean(k)); } }
                File mf = wsManifest(ws);
                capture(mf.getAbsolutePath());
                byte[] out = Axml.edit(java.nio.file.Files.readAllBytes(mf.toPath()), ed);
                FileOutputStream fos = new FileOutputStream(mf);
                fos.write(out); fos.close();
                return "OK Manifest 已修改\n" + manifestInfo(ws);
            } catch (Exception e) { return "ERROR: Manifest 修改失败: " + e.getMessage(); }
        }

        @JavascriptInterface
        public String arscStrings(String ws, String keyword, int limit) {
            try {
                File f = new File(ws, "resources.arsc");
                if (!f.exists()) return "ERROR: 工作区无 resources.arsc";
                java.util.List<Arsc.Entry> hits = Arsc.listStrings(
                        java.nio.file.Files.readAllBytes(f.toPath()), keyword,
                        Math.max(1, Math.min(1000, limit)));
                JSONArray arr = new JSONArray();
                for (Arsc.Entry h : hits) arr.put(h.index + "\t" + h.value);
                JSONObject o = new JSONObject();
                o.put("hits", arr);
                return o.toString();
            } catch (Exception e) { return "ERROR: " + e.getMessage(); }
        }

        @JavascriptInterface
        public String arscReplace(String ws, String oldS, String newS) {
            try {
                File f = new File(ws, "resources.arsc");
                capture(f.getAbsolutePath());
                byte[] data = java.nio.file.Files.readAllBytes(f.toPath());
                int n = Arsc.replaceString(data, oldS, newS);
                if (n <= 0) return "ERROR: 没找到该字符串或长度不一致（arsc 替换须等长）";
                FileOutputStream fos = new FileOutputStream(f);
                fos.write(data); fos.close();
                return "OK arsc 已替换 " + n + " 处";
            } catch (Exception e) { return "ERROR: " + e.getMessage(); }
        }

        private java.util.List<File> wsDexFiles(String ws) {
            java.util.List<File> out = new ArrayList<File>();
            File dir = new File(ws);
            File[] fs = dir.listFiles();
            if (fs != null) for (File f : fs)
                if (f.getName().toLowerCase().endsWith(".dex")) out.add(f);
            return out;
        }

        @JavascriptInterface
        public String dexReplace(String ws, String oldS, String newS) {
            try {
                int total = 0;
                StringBuilder sb = new StringBuilder();
                for (File f : wsDexFiles(ws)) {
                    byte[] data = java.nio.file.Files.readAllBytes(f.toPath());
                    int n;
                    try { n = DexTools.replaceString(data, oldS, newS); }
                    catch (Exception e) { sb.append(f.getName()).append(": ").append(e.getMessage()).append('\n'); continue; }
                    if (n > 0) {
                        capture(f.getAbsolutePath());
                        FileOutputStream fos = new FileOutputStream(f);
                        fos.write(data); fos.close();
                        total += n;
                        sb.append(f.getName()).append(" 替换 ").append(n).append(" 处\n");
                    }
                }
                if (total == 0) return "ERROR: 没替换到（字符串不存在或新旧编码长度不一致，dex 替换须等长）\n" + sb;
                return "OK dex 字符串已替换共 " + total + " 处，checksum/SHA-1 已修复\n" + sb;
            } catch (Exception e) { return "ERROR: " + e.getMessage(); }
        }

        @JavascriptInterface
        public String dexContext(String ws, String className) {
            try {
                StringBuilder sb = new StringBuilder();
                for (File f : wsDexFiles(ws)) {
                    byte[] data = java.nio.file.Files.readAllBytes(f.toPath());
                    try {
                        java.util.List<String> ms = DexTools.classContext(data, className);
                        if (!ms.isEmpty()) {
                            sb.append(f.getName()).append(":\n");
                            for (String m : ms) sb.append("  ").append(m).append('\n');
                        }
                    } catch (Exception e) {
                        sb.append(f.getName()).append(": ").append(e.getMessage()).append('\n');
                    }
                }
                return sb.length() == 0 ? "未找到该类" : sb.toString();
            } catch (Exception e) { return "ERROR: " + e.getMessage(); }
        }

        @JavascriptInterface
        public void pickImage() {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("image/*");
            startActivityForResult(intent, 1003);
        }

        @JavascriptInterface
        public String replaceIcon(String ws, String imagePath) {
            try {
                android.graphics.Bitmap bmp = android.graphics.BitmapFactory.decodeFile(imagePath);
                if (bmp == null) return "ERROR: 图片打不开: " + imagePath;
                String[][] dens = {{"mdpi", "48"}, {"hdpi", "72"}, {"xhdpi", "96"},
                        {"xxhdpi", "144"}, {"xxxhdpi", "192"}};
                int done = 0;
                StringBuilder sb = new StringBuilder();
                for (String[] d : dens) {
                    int size = Integer.parseInt(d[1]);
                    File dir = new File(ws, "res/mipmap-" + d[0]);
                    // 替换已有 ic_launcher* png；没有则新建 ic_launcher.png
                    java.util.List<File> targets = new ArrayList<File>();
                    File[] fs = dir.listFiles();
                    if (fs != null) for (File f : fs)
                        if (f.getName().startsWith("ic_launcher") && f.getName().endsWith(".png"))
                            targets.add(f);
                    if (targets.isEmpty()) { dir.mkdirs(); targets.add(new File(dir, "ic_launcher.png")); }
                    for (File t : targets) {
                        capture(t.getAbsolutePath());
                        int sz = t.getName().contains("foreground") ? size * 9 / 4 : size;
                        android.graphics.Bitmap scaled =
                                android.graphics.Bitmap.createScaledBitmap(bmp, sz, sz, true);
                        FileOutputStream fos = new FileOutputStream(t);
                        scaled.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, fos);
                        fos.close();
                        done++;
                    }
                    sb.append(d[0]).append(' ');
                }
                // drawable 目录的 ic_launcher png 一并换
                File res = new File(ws, "res");
                File[] rd = res.listFiles();
                if (rd != null) for (File dir : rd) {
                    if (!dir.isDirectory() || !dir.getName().startsWith("drawable")) continue;
                    File[] fs = dir.listFiles();
                    if (fs == null) continue;
                    for (File f : fs) if (f.getName().startsWith("ic_launcher")
                            && f.getName().endsWith(".png")) {
                        capture(f.getAbsolutePath());
                        android.graphics.Bitmap scaled = android.graphics.Bitmap
                                .createScaledBitmap(bmp, 192, 192, true);
                        FileOutputStream fos = new FileOutputStream(f);
                        scaled.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, fos);
                        fos.close(); done++;
                    }
                }
                return "OK 图标已替换 " + done + " 个文件（" + sb.toString().trim()
                        + "）。注意：若 Manifest 图标指向自适应 XML 的背景/前景分层，前景已换，背景色不变。";
            } catch (Exception e) { return "ERROR: " + e.getMessage(); }
        }

        private String crashSegment(String pkg) {
            try {
                String log = logcat(pkg, 2000);
                String[] lines = log.split("\n");
                int start = -1;
                for (int i = lines.length - 1; i >= 0; i--)
                    if (lines[i].contains("FATAL EXCEPTION")) { start = i; break; }
                if (start < 0) return "";
                StringBuilder sb = new StringBuilder("\n--- 最近崩溃段 ---\n");
                for (int i = Math.max(0, start - 5);
                     i < Math.min(lines.length, start + 60); i++)
                    sb.append(lines[i]).append('\n');
                return sb.toString();
            } catch (Exception e) { return ""; }
        }

        @JavascriptInterface
        public String installApk(String path, String pkg, boolean uninstallFirst) {
            try {
                if (path == null || path.contains("'")) return "ERROR: 路径不合法";
                if (uninstallFirst && pkg != null && pkg.matches("[A-Za-z0-9_.]+"))
                    runShellTimeout("pm uninstall " + pkg, true, 60);
                String r = runShellTimeout("pm install -r -d '" + path + "'", true, 300);
                if (r.contains("Success")) return "OK 安装成功\n" + r;
                String hint = "";
                if (r.contains("INSTALL_FAILED_UPDATE_INCOMPATIBLE")
                        || r.contains("signatures do not match"))
                    hint = "\n签名冲突：测试签名与已装版不同。可先卸载原版再装（install_apk 传 uninstall_first=true），注意卸载会清应用数据。";
                return "ERROR: 安装失败\n" + r + hint + crashSegment(pkg == null ? "" : pkg);
            } catch (Exception e) { return "ERROR: " + e.getMessage(); }
        }

        @JavascriptInterface
        public String launchApp(String pkg) {
            try {
                Intent i = getPackageManager().getLaunchIntentForPackage(pkg);
                if (i == null) return "ERROR: 无启动入口（未安装或无 LAUNCHER）" + crashSegment(pkg);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
                Thread.sleep(2500);
                String pid = "";
                try { pid = runShellTimeout("pidof " + pkg, true, 10).trim(); }
                catch (Exception ignored) {}
                String crash = crashSegment(pkg);
                boolean alive = pid.matches("(?s).*\\d+.*") && !pid.contains("exit=-1");
                return "OK 已启动 " + pkg + (alive ? "，进程存活" : "，进程未检出（可能已崩溃或退出）")
                        + crash;
            } catch (Exception e) { return "ERROR: " + e.getMessage() + crashSegment(pkg); }
        }

        @JavascriptInterface
        public void shareFile(String path) {
            try {
                Intent i = new Intent(Intent.ACTION_SEND);
                i.setType("application/vnd.android.package-archive");
                i.putExtra(Intent.EXTRA_STREAM, Uri.fromFile(new File(path)));
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                        | Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(Intent.createChooser(i, "分享 APK"));
            } catch (Exception e) { toastJs("分享失败：" + e.getMessage()); }
        }
        private void toastJs(String t) {
            jsCallback("window.__toast && window.__toast(" + JSONObject.quote(t) + ")");
        }

        @JavascriptInterface
        public String snapshotBegin(String ws, String label) {
            try {
                String id = Snapshot.begin(new File(ws), label);
                setActiveSnapshot(ws, id);
                return id;
            } catch (Exception e) { return "ERROR: " + e.getMessage(); }
        }
        @JavascriptInterface
        public String snapshotChanges(String ws, String id) {
            try {
                java.util.List<String> ch = Snapshot.changes(new File(ws), id);
                return ch.isEmpty() ? "（无变更）" : joinLines(ch);
            } catch (Exception e) { return "ERROR: " + e.getMessage(); }
        }
        @JavascriptInterface
        public String snapshotRollback(String ws, String id, String rel) {
            try {
                if (rel == null || rel.isEmpty()) return Snapshot.rollbackAll(new File(ws), id);
                return Snapshot.rollbackFile(new File(ws), id, rel);
            } catch (Exception e) { return "ERROR: " + e.getMessage(); }
        }
        @JavascriptInterface
        public String snapshotList(String ws) {
            try { return Snapshot.list(new File(ws)); }
            catch (Exception e) { return "ERROR: " + e.getMessage(); }
        }
        @JavascriptInterface
        public String snapshotClean(String ws, int keep) {
            try { return Snapshot.clean(new File(ws), keep); }
            catch (Exception e) { return "ERROR: " + e.getMessage(); }
        }
        private String joinLines(java.util.List<String> l) {
            StringBuilder sb = new StringBuilder();
            for (String x : l) sb.append(x).append('\n');
            return sb.toString();
        }

        @JavascriptInterface
        public String packApkEx(String wsPath, String outputName, String newName,
                                int newCode, String ksPath, String ksPass,
                                String alias, String keyPass) {
            String stage = "预检";
            File unsigned = null;
            try {
                File ws = new File(wsPath == null ? "" : wsPath);
                String pre = Packer.precheck(ws);
                if (!"OK".equals(pre)) return "ERROR: 打包失败[" + stage + "] " + pre;
                if (newName != null && !newName.trim().isEmpty() || newCode > 0) {
                    stage = "改版本号";
                    capture(new File(ws, "AndroidManifest.xml").getAbsolutePath());
                    String r = Packer.patchVersion(new File(ws, "AndroidManifest.xml"),
                            "", newName == null ? "" : newName.trim(), newCode);
                    if (!"OK".equals(r)) return "ERROR: 打包失败[" + stage + "] " + r;
                }
                String name = outputName == null ? "" : outputName.trim();
                name = name.replaceAll("[/\\\\]", "_");
                if (name.isEmpty()) name = ws.getName() + "_mod.apk";
                if (!name.toLowerCase().endsWith(".apk")) name += ".apk";
                File outDir = new File(ws, "out");
                outDir.mkdirs();
                File signed = Packer.uniqueFile(outDir, name);
                unsigned = new File(outDir, ".unsigned-" + System.currentTimeMillis() + ".apk");
                stage = "压缩";
                Packer.zipWorkspace(ws, unsigned);
                stage = "签名";
                if (ksPath != null && !ksPath.trim().isEmpty())
                    Packer.signCustom(unsigned, signed, ksPath.trim(),
                            ksPass == null ? "" : ksPass, alias, keyPass);
                else Packer.sign(MainActivity.this, unsigned, signed);
                long size = signed.length();
                unsigned.delete();
                boolean split = new File(ws, "_splits").isDirectory();
                return "OK 打包完成\n产物路径: " + signed.getAbsolutePath()
                        + "\n大小: " + size + " 字节"
                        + (ksPath != null && !ksPath.trim().isEmpty()
                            ? "\n已用自定义 keystore 签名。" : "\n测试签名与原版不同，安装前先卸载原版。")
                        + (split ? "\n注意：这是单 base 包，split 资源/lib 在 _splits/ 未打入；需要完整包先合并 split。" : "");
            } catch (Exception e) {
                if (unsigned != null) unsigned.delete();
                return "ERROR: 打包失败[" + stage + "] " + e.getMessage();
            }
        }

        @JavascriptInterface
        public String mergeSplits(String ws) {
            try {
                File splits = new File(ws, "_splits");
                if (!splits.isDirectory()) return "ERROR: 无 _splits 目录（不是 split 应用或未分目录解包）";
                int copied = 0;
                File[] dirs = splits.listFiles();
                if (dirs != null) for (File d : dirs) {
                    if (!d.isDirectory()) continue;
                    copied += mergeDir(d, new File(ws), d.getName());
                }
                return "OK 已合并 split 文件 " + copied + " 个到工作区（lib/res/assets 等，不覆盖 base 已有文件，lib 除外）。"
                        + "注意：Manifest 的 split 相关属性未自动清除，合并包安装若报错需手动检查；"
                        + "资源 id 冲突时以 base 为准。";
            } catch (Exception e) { return "ERROR: " + e.getMessage(); }
        }
        private int mergeDir(File src, File dstRoot, String splitName) throws Exception {
            int n = 0;
            File[] fs = src.listFiles();
            if (fs == null) return 0;
            for (File f : fs) {
                if (f.getName().equals("AndroidManifest.xml")
                        || f.getName().equals(".opened")) continue;
                File dst = new File(dstRoot, f.getName());
                if (f.isDirectory()) { dst.mkdirs(); n += mergeDir(f, dst, splitName); }
                else {
                    boolean isLib = dst.getAbsolutePath().contains("/lib/");
                    if (dst.exists() && !isLib) continue;
                    capture(dst.getAbsolutePath());
                    copyRec(f, dst);
                    n++;
                }
            }
            return n;
        }

        @JavascriptInterface
        public String searchWorkspaceEx(String ws, String keyword,
                                        boolean regex, String exts) {
            try {
                JSONArray hits = new JSONArray();
                java.util.regex.Pattern pat = null;
                if (regex) {
                    try { pat = java.util.regex.Pattern.compile(keyword,
                            java.util.regex.Pattern.CASE_INSENSITIVE); }
                    catch (Exception e) { return "ERROR: 正则不合法: " + e.getMessage(); }
                }
                java.util.Set<String> extSet = new java.util.HashSet<String>();
                if (exts != null) for (String x : exts.split(","))
                    if (!x.trim().isEmpty()) extSet.add(x.trim().toLowerCase());
                searchDirEx(new File(ws), keyword.toLowerCase(), pat, extSet, hits);
                JSONObject o = new JSONObject();
                o.put("hits", hits);
                return o.toString();
            } catch (Exception e) { return "ERROR: " + e.getMessage(); }
        }
        private void searchDirEx(File dir, String kw, java.util.regex.Pattern pat,
                                 java.util.Set<String> extSet, JSONArray hits) throws Exception {
            if (hits.length() >= 200 || dir == null) return;
            File[] fs = dir.listFiles();
            if (fs == null) return;
            for (File f : fs) {
                if (hits.length() >= 200) return;
                String n = f.getName();
                if (n.equals(".snapshots") || n.equals("out") || n.equals("_splits")) continue;
                if (f.isDirectory()) { searchDirEx(f, kw, pat, extSet, hits); continue; }
                if (f.length() > 2 * 1024 * 1024) continue;
                String ln = n.toLowerCase();
                int dot = ln.lastIndexOf('.');
                String ext = dot >= 0 ? ln.substring(dot + 1) : "";
                if (!extSet.isEmpty() && !extSet.contains(ext)) continue;
                if (extSet.isEmpty() && !(ln.endsWith(".xml") || ln.endsWith(".json")
                        || ln.endsWith(".txt") || ln.endsWith(".html") || ln.endsWith(".js")
                        || ln.endsWith(".java") || ln.endsWith(".smali")
                        || ln.endsWith(".properties") || ln.endsWith(".md")
                        || ln.endsWith(".kt") || ln.endsWith(".py") || ln.endsWith(".sh"))) continue;
                String[] lines = new String(java.nio.file.Files.readAllBytes(f.toPath()),
                        "UTF-8").split("\n");
                for (int i = 0; i < lines.length; i++) {
                    boolean hit = pat != null ? pat.matcher(lines[i]).find()
                            : lines[i].toLowerCase().contains(kw);
                    if (hit) {
                        hits.put(f.getAbsolutePath() + ":" + (i + 1) + "  " + lines[i].trim());
                        if (hits.length() >= 200) return;
                    }
                }
            }
        }

        // logcat 实时 tail
        private Process logTailProc = null;
        @JavascriptInterface
        public void startLogTail(final String pkg) {
            stopLogTail();
            new Thread(new Runnable() {
                public void run() {
                    try {
                        String pid = "";
                        if (pkg != null && pkg.matches("[A-Za-z0-9_.]+")) {
                            try { pid = runShellTimeout("pidof " + pkg, true, 10)
                                    .replaceAll("[^0-9 ].*", "").trim(); }
                            catch (Exception ignored) {}
                        }
                        String cmd = "logcat -v time" + (pid.isEmpty() ? "" : " --pid=" + pid.split(" ")[0]);
                        String su = findSu();
                        logTailProc = su != null
                                ? Runtime.getRuntime().exec(new String[]{su, "-c", cmd})
                                : Runtime.getRuntime().exec(new String[]{"sh", "-c", cmd});
                        BufferedReader br = new BufferedReader(
                                new InputStreamReader(logTailProc.getInputStream(), "UTF-8"));
                        String line;
                        StringBuilder batch = new StringBuilder();
                        long last = System.currentTimeMillis();
                        while ((line = br.readLine()) != null) {
                            if (pkg == null || pkg.isEmpty() || line.contains(pkg)
                                    || line.contains("FATAL") || line.contains("AndroidRuntime")) {
                                batch.append(line).append('\n');
                            }
                            if (System.currentTimeMillis() - last > 800 && batch.length() > 0) {
                                jsCallback("window.__logLine && window.__logLine("
                                        + JSONObject.quote(batch.toString()) + ")");
                                batch.setLength(0);
                                last = System.currentTimeMillis();
                            }
                        }
                    } catch (Exception ignored) {}
                }
            }).start();
        }
        @JavascriptInterface
        public void stopLogTail() {
            if (logTailProc != null) { logTailProc.destroyForcibly(); logTailProc = null; }
        }

        @JavascriptInterface
        public String renameProject(String path, String newName) {
            try {
                String safe = newName.replaceAll("[^A-Za-z0-9_.-]", "_");
                if (safe.isEmpty() || safe.contains("..")) return "ERROR: 名称不合法";
                File src = new File(path);
                File dst = new File(src.getParentFile(), safe);
                if (dst.exists()) return "ERROR: 已存在同名工作区";
                return src.renameTo(dst) ? "OK " + dst.getAbsolutePath() : "ERROR: 重命名失败";
            } catch (Exception e) { return "ERROR: " + e.getMessage(); }
        }
        @JavascriptInterface
        public String deleteProject(String path) {
            try {
                File f = new File(path);
                if (!f.getParentFile().equals(workspaceRoot()))
                    return "ERROR: 只能删工作区目录";
                return deleteRec(f) ? "OK 已删除" : "ERROR: 删除失败";
            } catch (Exception e) { return "ERROR: " + e.getMessage(); }
        }

        @JavascriptInterface
        public String perfInfo() {
            try {
                JSONObject o = new JSONObject();
                android.content.Intent bat = registerReceiver(null,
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
                startActivityForResult(intent, 1002);
            } catch (Exception e) {
                jsCallback("window.__voiceCallback && window.__voiceCallback('')");
            }
        }

        @JavascriptInterface
        public void openBrowser(String url) {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
            } catch (Exception ignored) {}
        }

        @JavascriptInterface
        public void httpPost(final String url, final String headersJson,
                             final String body, final String id) {
            httpCancelled.remove(id);
            new Thread(new Runnable() {
                public void run() {
                    boolean ok = false;
                    int status = 0;
                    String resp = "";
                    String respHeaders = "{}";
                    try {
                        HttpURLConnection c = (HttpURLConnection)
                                new URL(url).openConnection();
                        httpConns.put(id, c);
                        c.setRequestMethod("POST");
                        c.setDoOutput(true);
                        c.setConnectTimeout(30000);
                        c.setReadTimeout(90000);
                        JSONObject h = new JSONObject(headersJson);
                        Iterator<String> keys = h.keys();
                        while (keys.hasNext()) {
                            String k = keys.next();
                            c.setRequestProperty(k, h.getString(k));
                        }
                        OutputStream os = c.getOutputStream();
                        os.write(body.getBytes("UTF-8"));
                        os.close();
                        status = c.getResponseCode();
                        ok = status >= 200 && status < 300;
                        try {
                            JSONObject hj = new JSONObject();
                            for (java.util.Map.Entry<String, java.util.List<String>> e
                                    : c.getHeaderFields().entrySet()) {
                                if (e.getKey() != null && e.getValue() != null
                                        && !e.getValue().isEmpty())
                                    hj.put(e.getKey().toLowerCase(), e.getValue().get(0));
                            }
                            respHeaders = hj.toString();
                        } catch (Exception ignored) {}
                        InputStream in = ok ? c.getInputStream() : c.getErrorStream();
                        if (in != null) resp = readAll(in);
                    } catch (Exception e) {
                        resp = Boolean.TRUE.equals(httpCancelled.get(id))
                                ? "已取消" : String.valueOf(e.getMessage());
                    } finally {
                        httpConns.remove(id);
                        httpCancelled.remove(id);
                    }
                    final String js = "window.__aiCallback && window.__aiCallback('"
                            + id + "'," + ok + "," + status + ","
                            + JSONObject.quote(resp) + ","
                            + JSONObject.quote(respHeaders) + ")";
                    runOnUiThread(new Runnable() {
                        public void run() { webView.evaluateJavascript(js, null); }
                    });
                }
            }).start();
        }
    }
}

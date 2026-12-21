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

    private static class CmdResult {
        String out = "", err = "";
        int exit = -1;
        boolean timeout = false;
    }

    // 带超时运行命令，同时读 stdout/stderr 防管道堵死
    private CmdResult runCmd(String[] argv, long timeoutMs) throws Exception {
        final Process p = Runtime.getRuntime().exec(argv);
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
        CmdResult r = runCmd(new String[]{su, "-c", cmd}, timeoutMs);
        if (r.timeout) throw new Exception("root 命令超时（" + timeoutMs / 1000 + " 秒）");
        return r;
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
                        for (android.content.pm.Signature sig : pi.signatures)
                            sigs.put(sig.toCharsString().substring(0,
                                    Math.min(64, sig.toCharsString().length())));
                    o.put("signatures", sigs);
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
                zip.close();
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
                FileOutputStream mf = new FileOutputStream(marker);
                mf.write(stamp.getBytes("UTF-8")); mf.close();
                return dir.getAbsolutePath();
            } catch (Exception e) {
                return "ERROR: " + e.getMessage();
            }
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
                    for (File f : files) {
                        if (f.getName().equals(".opened")) continue;
                        JSONObject o = new JSONObject();
                        o.put("name", f.getName());
                        o.put("path", f.getAbsolutePath());
                        o.put("dir", f.isDirectory());
                        o.put("size", f.isDirectory() ? 0 : f.length());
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
                if (f.length() > 512 * 1024)
                    return "ERROR: 文件太大（" + f.length() + " 字节），暂不支持打开";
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
                    arr.put(o);
                }
                return arr.toString();
            } catch (Exception e) {
                return "[]";
            }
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
                File unsigned = new File(outDir, "unsigned.apk");
                Packer.zipWorkspace(ws, unsigned);
                File signed = new File(outDir,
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
            if(idx<0||idx>=offs.length) return "";
            int p=offs[idx]; while((d[p]&0x80)!=0)p++; p++;
            int e=p; while(d[e]!=0)e++;
            try{return new String(d,p,e-p,"UTF-8");}catch(Exception ex){return "";}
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
            new Thread(new Runnable() {
                public void run() {
                    boolean ok = false;
                    int status = 0;
                    String resp = "";
                    try {
                        HttpURLConnection c = (HttpURLConnection)
                                new URL(url).openConnection();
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
                        InputStream in = ok ? c.getInputStream() : c.getErrorStream();
                        if (in != null) resp = readAll(in);
                    } catch (Exception e) {
                        resp = String.valueOf(e.getMessage());
                    }
                    final String js = "window.__aiCallback && window.__aiCallback('"
                            + id + "'," + ok + "," + status + ","
                            + JSONObject.quote(resp) + ")";
                    runOnUiThread(new Runnable() {
                        public void run() { webView.evaluateJavascript(js, null); }
                    });
                }
            }).start();
        }
    }
}

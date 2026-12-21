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
    private Bridge bridge;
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
        bridge = new Bridge();
        webView.addJavascriptInterface(bridge, "AndroidBridge");
        setContentView(webView);
        webView.loadUrl("file:///android_asset/index.html");
        handleShareIntent(getIntent());
    }


    @Override
    protected void onDestroy() {
        try { if (bridge != null) bridge.shutdown(); } catch (Exception ignored) {}
        try { if (webView != null) webView.destroy(); } catch (Exception ignored) {}
        super.onDestroy();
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
    private long suProbeFailedAt = 0;

    private final ConcurrentHashMap<String, Process> runningProcs =
            new ConcurrentHashMap<String, Process>();
    private final ThreadLocal<String> currentCallId = new ThreadLocal<String>();
    private final ThreadLocal<String> currentCallKind = new ThreadLocal<String>();
    private final ConcurrentHashMap<String, Boolean> cancelledCallIds =
            new ConcurrentHashMap<String, Boolean>();
    private final ConcurrentHashMap<String, Boolean> runningCallIds =
            new ConcurrentHashMap<String, Boolean>();
    private void checkInterrupted() throws InterruptedException {
        String cid = currentCallId.get();
        if (Thread.currentThread().isInterrupted()
                || (cid != null && cancelledCallIds.containsKey(cid)))
            throw new InterruptedException("已取消");
    }
    private boolean isCancelledCall() {
        String cid = currentCallId.get();
        return Thread.currentThread().isInterrupted()
                || (cid != null && cancelledCallIds.containsKey(cid));
    }

    private static class CmdResult {
        String out = "", err = "";
        int exit = -1;
        boolean timeout = false;
        boolean truncated = false;
    }
    private static final int CMD_OUT_CAP = 1000000;
    private static String setsidPath() {
        if (new File("/system/bin/setsid").canExecute()) return "/system/bin/setsid";
        if (new File("/system/xbin/setsid").canExecute()) return "/system/xbin/setsid";
        return null;
    }
    private static String[] wrapSetsid(String[] argv) {
        String s = setsidPath();
        if (s == null || argv.length == 0 || s.equals(argv[0])) return argv;
        String[] out = new String[argv.length + 1];
        out[0] = s;
        System.arraycopy(argv, 0, out, 1, argv.length);
        return out;
    }
    private static int processPid(Process p) {
        try {
            Class<?> c = p.getClass();
            while (c != null) {
                try {
                    java.lang.reflect.Field f = c.getDeclaredField("pid");
                    f.setAccessible(true);
                    return f.getInt(p);
                } catch (NoSuchFieldException e) { c = c.getSuperclass(); }
            }
        } catch (Exception ignored) {}
        return -1;
    }
    private static int[] procStat(int pid) {
        try {
            String s = new String(java.nio.file.Files.readAllBytes(
                    new File("/proc/" + pid + "/stat").toPath()), "UTF-8");
            int rp = s.lastIndexOf(')');
            if (rp < 0) return null;
            String[] f = s.substring(rp + 2).trim().split("\\s+");
            return new int[]{Integer.parseInt(f[1]), Integer.parseInt(f[2])};
        } catch (Exception e) { return null; }
    }
    private static java.util.List<Integer> descendantPids(int rootPid) {
        java.util.List<Integer> out = new ArrayList<Integer>();
        try {
            java.util.Map<Integer, java.util.List<Integer>> kids =
                    new java.util.HashMap<Integer, java.util.List<Integer>>();
            File[] dirs = new File("/proc").listFiles();
            if (dirs != null) for (File d : dirs) {
                String n = d.getName();
                if (!n.matches("[0-9]+")) continue;
                int pid = Integer.parseInt(n);
                int[] st = procStat(pid);
                if (st == null) continue;
                java.util.List<Integer> l = kids.get(st[0]);
                if (l == null) { l = new ArrayList<Integer>(); kids.put(st[0], l); }
                l.add(pid);
            }
            java.util.List<Integer> stack = new ArrayList<Integer>();
            stack.add(rootPid);
            while (!stack.isEmpty()) {
                int cur = stack.remove(stack.size() - 1);
                java.util.List<Integer> l = kids.get(cur);
                if (l == null) continue;
                for (int k : l) { out.add(k); stack.add(k); }
            }
        } catch (Exception ignored) {}
        return out;
    }
    private void killProcessTree(Process p) {
        if (p == null) return;
        int pid = processPid(p);
        java.util.List<Integer> desc = pid > 0
                ? descendantPids(pid) : new ArrayList<Integer>();
        int pgid = -1;
        if (pid > 0) { int[] st = procStat(pid); if (st != null) pgid = st[1]; }
        int myPgid = -1;
        int[] self = procStat(android.os.Process.myPid());
        if (self != null) myPgid = self[1];
        for (int d : desc) {
            try { android.os.Process.sendSignal(d, 9); } catch (Exception ignored) {}
        }
        try { p.destroyForcibly(); } catch (Exception ignored) {}
        if (pid > 0) {
            try { android.os.Process.sendSignal(pid, 9); } catch (Exception ignored) {}
        }
        final StringBuilder killCmd = new StringBuilder("kill -9");
        boolean any = false;
        if (pgid > 0 && pgid == pid && pgid != myPgid) {
            killCmd.append(" -- -").append(pgid); any = true;
        }
        for (int d : desc) { killCmd.append(' ').append(d); any = true; }
        if (pid > 0) { killCmd.append(' ').append(pid); any = true; }
        if (!any) return;
        final String cmd = killCmd.toString();
        final String su = workingSu;
        new Thread(new Runnable() {
            public void run() {
                try {
                    Process k = Runtime.getRuntime().exec(new String[]{"sh", "-c", cmd});
                    k.waitFor(1500, TimeUnit.MILLISECONDS);
                    k.destroyForcibly();
                } catch (Exception ignored) {}
                if (su != null) {
                    try {
                        Process k = Runtime.getRuntime().exec(
                                new String[]{su, "-c", cmd});
                        k.waitFor(3000, TimeUnit.MILLISECONDS);
                        k.destroyForcibly();
                    } catch (Exception ignored) {}
                }
            }
        }).start();
    }
    private void pumpStream(InputStream in, final StringBuilder shared,
                            final boolean[] truncFlag) {
        try {
            java.io.Reader r = new InputStreamReader(in, "UTF-8");
            char[] buf = new char[8192];
            int n;
            while ((n = r.read(buf)) > 0) {
                synchronized (shared) {
                    int room = CMD_OUT_CAP - shared.length();
                    if (room > 0) shared.append(buf, 0, Math.min(room, n));
                    if (n > room) truncFlag[0] = true;
                }
            }
        } catch (Exception ignored) {
        } finally {
            try { in.close(); } catch (Exception ignored) {}
        }
    }

    // 带超时运行命令，同时读 stdout/stderr 防管道堵死

    private CmdResult runCmd(String[] argv, long timeoutMs) throws Exception {
        checkInterrupted();
        final Process p = Runtime.getRuntime().exec(wrapSetsid(argv));
        final String cid = currentCallId.get();
        if (cid != null) runningProcs.put(cid, p);
        final StringBuilder out = new StringBuilder();
        final StringBuilder err = new StringBuilder();
        final boolean[] trunc = new boolean[1];
        Thread t1 = new Thread(new Runnable() {
            public void run() { pumpStream(p.getInputStream(), out, trunc); }
        });
        Thread t2 = new Thread(new Runnable() {
            public void run() { pumpStream(p.getErrorStream(), err, trunc); }
        });
        t1.setDaemon(true); t2.setDaemon(true);
        CmdResult r = new CmdResult();
        try {
            t1.start(); t2.start();
            try { p.getOutputStream().close(); } catch (Exception ignored) {}
            boolean done;
            try {
                done = p.waitFor(timeoutMs, TimeUnit.MILLISECONDS);
            } catch (InterruptedException ie) {
                killProcessTree(p);
                throw ie;
            }
            if (!done) {
                r.timeout = true;
                killProcessTree(p);
                try { p.waitFor(2000, TimeUnit.MILLISECONDS); }
                catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
            } else {
                r.exit = p.exitValue();
            }
            long joinMs = Thread.currentThread().isInterrupted() ? 300 : 2000;
            try { t1.join(joinMs); t2.join(joinMs); }
            catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
            if (r.timeout || isCancelledCall()) killProcessTree(p);
        } finally {
            if (cid != null) runningProcs.remove(cid, p);
            try { p.getInputStream().close(); } catch (Exception ignored) {}
            try { p.getErrorStream().close(); } catch (Exception ignored) {}
            try { p.getOutputStream().close(); } catch (Exception ignored) {}
        }
        synchronized (out) { r.out = out.toString(); }
        synchronized (err) { r.err = err.toString(); }
        r.truncated = trunc[0];
        if (r.truncated) r.out += "\n[输出过长，已截断保存部分]";
        return r;
    }


    // 逐个 su 路径实测 id，必须 uid=0 才算可用；记录每个路径失败原因
    private synchronized String findSu() { return findSu(false); }
    private synchronized String findSu(boolean force) {
        if (workingSu != null) return workingSu;
        // 无 root 时负缓存 30 秒，避免 pidof/logcat 轮询反复逐路径探测卡死；
        // rootCheck 传 force 重新探测（用户刚授权时）。
        if (!force && suProbeFailedAt > 0
                && System.currentTimeMillis() - suProbeFailedAt < 30000)
            return null;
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
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new RuntimeException("已取消");
            } catch (Exception e) {
                if (isCancelledCall()) throw new RuntimeException("已取消");
                log.append(path).append(": ").append(e.getMessage()).append("\n");
            }
        }
        suProbeLog = log.toString();
        suProbeFailedAt = System.currentTimeMillis();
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
        return readAllLimited(in, 4000000);
    }
    private String readAllLimited(InputStream in, int maxChars) throws Exception {
        java.io.Reader r = new BufferedReader(new InputStreamReader(in, "UTF-8"));
        StringBuilder sb = new StringBuilder();
        char[] buf = new char[8192];
        int n;
        boolean trunc = false;
        while ((n = r.read(buf)) > 0) {
            int room = maxChars - sb.length();
            if (room > 0) sb.append(buf, 0, Math.min(room, n));
            if (n > room) { trunc = true; break; }
        }
        if (trunc) sb.append("\n[响应过长，已截断]");
        return sb.toString();
    }
    private String readLineLimited(BufferedReader r, int maxChars) throws Exception {
        StringBuilder sb = new StringBuilder();
        int c;
        boolean any = false, trunc = false;
        while ((c = r.read()) != -1) {
            any = true;
            if (c == '\n') break;
            if (sb.length() < maxChars) sb.append((char) c);
            else trunc = true;
        }
        if (!any) return null;
        String s = sb.toString();
        if (s.endsWith("\r")) s = s.substring(0, s.length() - 1);
        return trunc ? s + "[行过长已截断]" : s;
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

        // ---- 异步桥：工具后台线程执行，界面不卡死，可取消 ----
        // kind 区分调用来源："agent"=Agent 工具，"ui"=界面操作。
        // 停止 Agent 只取消 agent 类（cancelAgentCalls），不误伤界面调用；
        // 终端停止用 cancelCall(终端自己的 id)。旧三参 callAsync 按 ui 处理，
        // JS 侧 Agent 工具需改走四参 callAsync(id,method,args,"agent")。
        private final ExecutorService executor = Executors.newCachedThreadPool();
        private final ConcurrentHashMap<String, Future<?>> asyncTasks =
                new ConcurrentHashMap<String, Future<?>>();
        private final ConcurrentHashMap<String, String> callKinds =
                new ConcurrentHashMap<String, String>();
        private final ConcurrentHashMap<String, Boolean> callbackSent =
                new ConcurrentHashMap<String, Boolean>();
        private volatile String activeSnapWs = "", activeSnapId = "";
        private volatile String shellCapturedSnapId = "";

        @JavascriptInterface
        public void setActiveSnapshot(String ws, String id) {
            activeSnapWs = ws == null ? "" : ws;
            activeSnapId = id == null ? "" : id;
            if (!activeSnapId.equals(shellCapturedSnapId)) shellCapturedSnapId = "";
        }
        // Agent 任务结束（成功/停止/失败）后 JS 调此清 active，
        // 否则后续界面改文件仍往旧快照捕获、clean 也一直跳过它。
        @JavascriptInterface
        public void clearActiveSnapshot() {
            activeSnapWs = "";
            activeSnapId = "";
            shellCapturedSnapId = "";
        }
        public String snapshotEnd(String ws, String id) {
            if (id != null && id.equals(activeSnapId)) clearActiveSnapshot();
            return "OK";
        }
        private boolean insideActiveWs(String path) {
            if (activeSnapId.isEmpty() || activeSnapWs.isEmpty() || path == null)
                return false;
            try {
                String ws = new File(activeSnapWs).getCanonicalPath();
                String p = new File(path).getCanonicalPath();
                return p.equals(ws) || p.startsWith(ws + File.separator);
            } catch (Exception e) { return false; }
        }
        // 改文件前捕获。无 active 快照或路径在工作区外时无事可做；
        // 捕获失败必须抛错让调用方放弃修改，绝不静默继续（假可回滚）。
        private void captureChecked(String path) throws Exception {
            if (!insideActiveWs(path)) return;
            try {
                Snapshot.captureBefore(new File(activeSnapWs),
                        activeSnapId, new File(path));
            } catch (Exception e) {
                throw new Exception("快照捕获失败，未做修改: " + path
                        + "（" + e.getMessage() + "）");
            }
        }
        private void capture(String path) {
            try { captureChecked(path); }
            catch (Exception e) { throw new RuntimeException(e.getMessage()); }
        }
        // shell 命令可能改工作区任意文件：执行前整区捕获一次。
        // 同一快照只需捕获一次——任务前文件已存旧内容，之后新增文件
        // 回滚时按 added 删除。捕获失败抛错，命令不执行。
        // 返回给用户看的说明（无 active 快照/已捕获过返回 null）。
        private String captureWorkspaceForShell() throws Exception {
            if (activeSnapId.isEmpty() || activeSnapWs.isEmpty()) return null;
            if (activeSnapId.equals(shellCapturedSnapId)) return null;
            File ws = new File(activeSnapWs);
            try {
                Snapshot.captureBefore(ws, activeSnapId, ws);
            } catch (Exception e) {
                throw new Exception("快照捕获失败，shell 命令未执行: "
                        + e.getMessage());
            }
            shellCapturedSnapId = activeSnapId;
            int unrecoverable = 0;
            try {
                File cap = new File(ws, ".snapshots/" + activeSnapId + "/captured.txt");
                if (cap.isFile()) {
                    String t = new String(java.nio.file.Files.readAllBytes(
                            cap.toPath()), "UTF-8");
                    for (String line : t.split("\n"))
                        if (line.startsWith("X\t")) unrecoverable++;
                }
            } catch (Exception ignored) {}
            return "[快照] 执行前已捕获工作区，shell 改动可回滚"
                    + (unrecoverable > 0
                        ? "（其中 " + unrecoverable + " 个文件在捕获前已被改动、不可回滚）"
                        : "");
        }

        private void sendBridgeCallbackOnce(String id, String result) {
            if (callbackSent.putIfAbsent(id, Boolean.TRUE) != null) return;
            if (callbackSent.size() > 1000) callbackSent.clear();
            jsCallback("window.__bridgeCallback && window.__bridgeCallback("
                    + JSONObject.quote(id) + ","
                    + JSONObject.quote(result == null ? "" : result) + ")");
        }

        @JavascriptInterface
        public void callAsync(String id, String method, String argsJson) {
            callAsync(id, method, argsJson, "ui");
        }

        @JavascriptInterface
        public void callAsync(final String id, final String method,
                              final String argsJson, final String kind) {
            final String k = "agent".equals(kind) ? "agent" : "ui";
            // 先登记占位再提交：提交后立刻 cancel 也能找到任务
            java.util.concurrent.FutureTask<Void> ft =
                    new java.util.concurrent.FutureTask<Void>(new Runnable() {
                public void run() {
                    runningCallIds.put(id, Boolean.TRUE);
                    currentCallId.set(id);
                    currentCallKind.set(k);
                    String result;
                    try {
                        checkInterrupted();
                        JSONArray a = new JSONArray(argsJson == null ? "[]" : argsJson);
                        result = dispatch(method, a);
                    } catch (InterruptedException e) {
                        result = "ERROR: 已取消";
                    } catch (Exception e) {
                        String m = e.getMessage();
                        result = "ERROR: " + (m == null || m.isEmpty()
                                ? e.getClass().getSimpleName() : m);
                    } finally {
                        currentCallId.remove();
                        currentCallKind.remove();
                        runningCallIds.remove(id);
                        asyncTasks.remove(id);
                        callKinds.remove(id);
                        cancelledCallIds.remove(id);
                    }
                    sendBridgeCallbackOnce(id, result);
                }
            }, null);
            asyncTasks.put(id, ft);
            callKinds.put(id, k);
            if (cancelledCallIds.containsKey(id)) {
                asyncTasks.remove(id);
                callKinds.remove(id);
                cancelledCallIds.remove(id);
                sendBridgeCallbackOnce(id, "ERROR: 已取消");
                return;
            }
            try {
                executor.execute(ft);
            } catch (Exception e) {
                asyncTasks.remove(id);
                callKinds.remove(id);
                sendBridgeCallbackOnce(id, "ERROR: 任务提交失败: " + e.getMessage());
            }
        }

        @JavascriptInterface
        public void cancelCall(String id) {
            if (id == null) return;
            cancelledCallIds.put(id, Boolean.TRUE);
            Process p = runningProcs.get(id);
            if (p != null) killProcessTree(p);
            httpCancel(id);
            Future<?> f = asyncTasks.get(id);
            if (f != null) {
                boolean wasRunning = runningCallIds.containsKey(id);
                f.cancel(true);
                if (!wasRunning) {
                    // 还在排队：Runnable 不会再跑，必须在这里回回调，
                    // 否则 JS 的 Promise 永远不 resolve。
                    asyncTasks.remove(id);
                    callKinds.remove(id);
                    cancelledCallIds.remove(id);
                    sendBridgeCallbackOnce(id, "ERROR: 已取消");
                }
                // 正在跑：中断+杀进程后由 Runnable 自己回回调（只回一次）
            }
            // f==null：可能 cancel 先于 callAsync 到达，保留 cancelled 标记，
            // callAsync 登记时直接回取消；也可能是已完成，重复回调被 once 挡住。
        }

        // 只取消 Agent 工具调用，不碰界面/终端调用
        @JavascriptInterface
        public void cancelAgentCalls() { cancelCallsByKind("agent"); }
        @JavascriptInterface
        public void cancelCallsByKind(String kind) {
            for (java.util.Map.Entry<String, String> e : callKinds.entrySet())
                if (e.getValue().equals(kind)) cancelCall(e.getKey());
        }

        void shutdown() {
            try { stopLogTail(); } catch (Exception ignored) {}
            for (String id : new ArrayList<String>(asyncTasks.keySet()))
                cancelCall(id);
            for (HttpURLConnection c : httpConns.values()) {
                try { c.disconnect(); } catch (Exception ignored) {}
            }
            httpConns.clear();
            executor.shutdownNow();
        }

        private String dispatch(String m, JSONArray a) throws Exception {
            checkInterrupted();
            if ("clearActiveSnapshot".equals(m)) { clearActiveSnapshot(); return "OK"; }
            if ("snapshotEnd".equals(m)) return snapshotEnd(a.optString(0), a.optString(1));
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
                            jsCallback("window.__aiStream && window.__aiStream("
                                    + JSONObject.quote(id) + ",'done'," + status + ","
                                    + JSONObject.quote(resp) + ")");
                        } else {
                            BufferedReader br = new BufferedReader(
                                    new InputStreamReader(in, "UTF-8"));
                            String line;
                            long totalChars = 0;
                            while ((line = readLineLimited(br, 1000000)) != null) {
                                if (Boolean.TRUE.equals(httpCancelled.get(id))) break;
                                if (line.isEmpty()) continue;
                                totalChars += line.length();
                                if (totalChars > 16000000L) {
                                    httpCancelled.put(id, Boolean.TRUE);
                                    jsCallback("window.__aiStream && window.__aiStream("
                                            + JSONObject.quote(id) + ",'error'," + status + ","
                                            + JSONObject.quote("响应过长，已中断") + ")");
                                    break;
                                }
                                jsCallback("window.__aiStream && window.__aiStream("
                                        + JSONObject.quote(id) + ",'chunk'," + status + ","
                                        + JSONObject.quote(line) + ")");
                            }
                            boolean cancelled =
                                    Boolean.TRUE.equals(httpCancelled.get(id));
                            jsCallback("window.__aiStream && window.__aiStream("
                                    + JSONObject.quote(id) + ",'" + (cancelled ? "cancelled" : "done")
                                    + "'," + status + ",'')");
                        }
                    } catch (Exception e) {
                        boolean cancelled =
                                Boolean.TRUE.equals(httpCancelled.get(id));
                        jsCallback("window.__aiStream && window.__aiStream("
                                + JSONObject.quote(id) + ",'" + (cancelled ? "cancelled" : "error")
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
            String su = findSu(true);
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


        // 加固特征：只认已知加固 so/标记文件的确切名字，不做泛 substring 猜测
        private String packerForEntry(String ln) {
            String base = ln.substring(ln.lastIndexOf('/') + 1);
            boolean so = base.endsWith(".so");
            if (so && (base.startsWith("libjiagu") || base.equals("libjiagu.so")))
                return "极固加固";
            if (ln.contains("/.jiagu/") || base.equals(".jiagu")) return "极固加固";
            if (so && (base.startsWith("libdexhelper") || base.startsWith("libsecexe")
                    || base.startsWith("libsecmain"))) return "梆梆/爱加密加固";
            if (so && (base.startsWith("libshella") || base.equals("libshell.so")))
                return "腾讯乐固加固";
            if (so && base.startsWith("libprotectclass")) return "360加固";
            if (so && (base.startsWith("libchaosvmp") || base.startsWith("libvmprotect")))
                return "VMP 加固";
            if (so && base.startsWith("libnesec")) return "网易易盾加固";
            if (so && base.startsWith("libbaiduprotect")) return "百度加固";
            if (so && (base.startsWith("libsgmain") || base.startsWith("libsgsecurity")))
                return "阿里聚安全加固";
            if (so && base.startsWith("libddog")) return "娜迦加固";
            if (so && base.startsWith("libpairipcore")) return "Google PairIP";
            if (so && base.startsWith("libdexguard")) return "DexGuard";
            return null;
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
                    // splits 取 APK 文件本身（archive 信息），不能拿已安装应用的
                    // split 列表冒充——分析的是另一个文件时会报错数据。
                    JSONArray sp = new JSONArray();
                    if (pi.applicationInfo != null
                            && pi.applicationInfo.splitSourceDirs != null)
                        for (String x : pi.applicationInfo.splitSourceDirs) sp.put(x);
                    o.put("splits", sp);
                    String fn = new File(path).getName().toLowerCase();
                    o.put("isSplitApk", fn.startsWith("split_")
                            || fn.contains(".split.") || fn.endsWith("_split.apk"));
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
                    checkInterrupted();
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
                if (force) captureChecked(dir.getAbsolutePath());
                dir.mkdirs();
                ZipFile zip = new ZipFile(apkPath);
                Enumeration<? extends ZipEntry> en = zip.entries();
                byte[] buf = new byte[65536];
                String dirCanon = dir.getCanonicalPath();
                while (en.hasMoreElements()) {
                    checkInterrupted();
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
        private void collectHashes(File root, File dir, StringBuilder sb,
                                   java.util.Map<String, String> map) throws Exception {
            File[] fs = dir.listFiles();
            if (fs == null) return;
            for (File f : fs) {
                checkInterrupted();
                String rel = root.toURI().relativize(f.toURI()).getPath();
                if (rel.equals(".opened") || rel.equals(".orig_hashes")
                        || rel.startsWith("out/") || rel.startsWith(".snapshots/")
                        || rel.startsWith("_splits/")) continue;
                if (f.isDirectory()) collectHashes(root, f, sb, map);
                else {
                    String h = sha256(f);
                    sb.append(rel).append('\t').append(h).append('\n');
                    if (map != null) map.put(rel, h);
                }
            }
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
        private final ConcurrentHashMap<String, Object[]> origHashCache =
                new ConcurrentHashMap<String, Object[]>();
        private java.util.Map<String, String> origHashes(File dir) {
            File hf0 = new File(dir, ".orig_hashes");
            String cacheKey = dir.getAbsolutePath();
            Object[] cached = origHashCache.get(cacheKey);
            if (cached != null && hf0.exists()
                    && ((Long) cached[0]).longValue() == hf0.lastModified()
                    && ((Long) cached[1]).longValue() == hf0.length())
                return (java.util.Map<String, String>) cached[2];
            java.util.Map<String, String> map = new java.util.HashMap<String, String>();
            try {
                File hf = hf0;
                if (!hf.exists()) return map;
                for (String line : new String(java.nio.file.Files.readAllBytes(
                        hf.toPath()), "UTF-8").split("\n")) {
                    int t = line.indexOf('\t');
                    if (t > 0) map.put(line.substring(0, t), line.substring(t + 1).trim());
                }
                origHashCache.put(cacheKey, new Object[]{
                        Long.valueOf(hf.lastModified()), Long.valueOf(hf.length()), map});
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
                    if (force && dir.exists()) deleteRec(dir);
                    dir.mkdirs();
                    ZipFile zip = new ZipFile(sp);
                    Enumeration<? extends ZipEntry> en = zip.entries();
                    byte[] buf = new byte[65536];
                    String canon = dir.getCanonicalPath();
                    while (en.hasMoreElements()) {
                        checkInterrupted();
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
            File tmp = null;
            try {
                String safePkg = pkg.replaceAll("[^A-Za-z0-9_.-]", "_");
                File dir = new File(workspaceRoot(), safePkg);
                java.util.Map<String, String> orig = origHashes(dir);
                // 合并会批量覆盖/删除：先整区捕获（无 active 快照时无操作，失败则中止）
                captureChecked(dir.getAbsolutePath());
                tmp = new File(workspaceRoot(), safePkg + ".tmp-merge");
                deleteRec(tmp);
                tmp.mkdirs();
                ZipFile zip = new ZipFile(apkPath);
                try {
                    Enumeration<? extends ZipEntry> en = zip.entries();
                    byte[] buf = new byte[65536];
                    String canon = tmp.getCanonicalPath();
                    while (en.hasMoreElements()) {
                        checkInterrupted();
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
                } finally { zip.close(); }
                // 新版基线哈希取自新 APK 解包结果，绝不能对合并后的工作区
                // 重新哈希——那会把用户修改写进基线，下次合并被当未改覆盖掉。
                java.util.Map<String, String> newHashes =
                        new java.util.HashMap<String, String>();
                collectHashes(tmp, tmp, new StringBuilder(), newHashes);
                int updated = 0, kept = 0, removed = 0, keptDeleted = 0;
                for (java.util.Map.Entry<String, String> e : newHashes.entrySet()) {
                    checkInterrupted();
                    String rel = e.getKey();
                    File srcF = new File(tmp, rel);
                    File dst = new File(dir, rel);
                    String oldHash = orig.get(rel);
                    boolean modified = dst.exists() && oldHash != null
                            && !oldHash.equals(sha256(dst));
                    if (modified) { kept++; continue; }
                    dst.getParentFile().mkdirs();
                    copyRec(srcF, dst);
                    updated++;
                }
                // 新版已删除的文件：未改的清掉，改过的保留并继续以旧哈希为基线
                java.util.Map<String, String> baseline =
                        new java.util.HashMap<String, String>(newHashes);
                for (java.util.Map.Entry<String, String> e : orig.entrySet()) {
                    String rel = e.getKey();
                    if (newHashes.containsKey(rel)) continue;
                    File dst = new File(dir, rel);
                    if (!dst.exists()) continue;
                    if (e.getValue().equals(sha256(dst))) {
                        deleteRec(dst);
                        removed++;
                    } else {
                        baseline.put(rel, e.getValue());
                        keptDeleted++;
                    }
                }
                // 写基线（新版哈希 + 保留的已删文件旧哈希），不含用户修改哈希
                StringBuilder hb = new StringBuilder();
                java.util.List<String> keys = new ArrayList<String>(baseline.keySet());
                java.util.Collections.sort(keys);
                for (String rel : keys)
                    hb.append(rel).append('\t').append(baseline.get(rel)).append('\n');
                FileOutputStream hf = new FileOutputStream(new File(dir, ".orig_hashes"));
                hf.write(hb.toString().getBytes("UTF-8")); hf.close();
                origHashCache.remove(dir.getAbsolutePath());
                File apk = new File(apkPath);
                FileOutputStream mf = new FileOutputStream(new File(dir, ".opened"));
                mf.write((apkPath + "\n" + apk.length() + "\n" + apk.lastModified())
                        .getBytes("UTF-8"));
                mf.close();
                return dir.getAbsolutePath() + "\n合并完成：更新未改文件 " + updated
                        + " 个，保留你的修改 " + kept + " 个，清理新版已删文件 "
                        + removed + " 个"
                        + (keptDeleted > 0 ? "，新版已删但你改过而保留 " + keptDeleted + " 个" : "");
            } catch (InterruptedException e) { return "ERROR: 已取消"; }
            catch (Exception e) { return "ERROR: " + e.getMessage(); }
            finally { if (tmp != null) deleteRec(tmp); }
        }



        // sha256 缓存：path -> {size, mtime, hash}，文件没变不重算；
        // 超大文件不算哈希（标 modifiedUnknown），避免列目录卡死。
        private final ConcurrentHashMap<String, Object[]> shaCache =
                new ConcurrentHashMap<String, Object[]>();
        private String sha256Cached(File f) throws Exception {
            String key = f.getAbsolutePath();
            Object[] c = shaCache.get(key);
            if (c != null && ((Long) c[0]).longValue() == f.length()
                    && ((Long) c[1]).longValue() == f.lastModified())
                return (String) c[2];
            String h = sha256(f);
            if (shaCache.size() > 2000) shaCache.clear();
            shaCache.put(key, new Object[]{Long.valueOf(f.length()),
                    Long.valueOf(f.lastModified()), h});
            return h;
        }

        @JavascriptInterface
        public String listDir(String path) {
            try {
                checkInterrupted();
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
                        checkInterrupted();
                        if (f.getName().equals(".opened")
                                || f.getName().equals(".orig_hashes")) continue;
                        JSONObject o = new JSONObject();
                        o.put("name", f.getName());
                        o.put("path", f.getAbsolutePath());
                        o.put("dir", f.isDirectory());
                        o.put("size", f.isDirectory() ? 0 : f.length());
                        o.put("mtime", f.lastModified());
                        boolean modified = false, modifiedUnknown = false;
                        if (orig != null && !f.isDirectory()) {
                            String rel = wsRoot.toURI().relativize(f.toURI()).getPath();
                            String oh = orig.get(rel);
                            if (oh == null) modified = true;
                            else if (f.length() > 64L * 1024 * 1024
                                    && shaCache.get(f.getAbsolutePath()) == null)
                                modifiedUnknown = true;
                            else modified = !oh.equals(sha256Cached(f));
                        }
                        o.put("modified", modified);
                        o.put("modifiedUnknown", modifiedUnknown);
                        arr.put(o);
                    }
                }
                return arr.toString();
            } catch (InterruptedException e) { return "ERROR: 已取消"; }
            catch (Exception e) { return "[]"; }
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
                checkInterrupted();
                File target = new File(path);
                if (target.isDirectory()) return "ERROR: 目标是目录: " + path;
                captureChecked(path);
                if (target.getParentFile() != null) target.getParentFile().mkdirs();
                // 临时文件+重命名，写一半被杀不留半截文件
                File tmp = new File(target.getParentFile(),
                        target.getName() + ".tmp-" + System.nanoTime());
                FileOutputStream fos = new FileOutputStream(tmp);
                fos.write((content == null ? "" : content).getBytes("UTF-8"));
                fos.close();
                if (!tmp.renameTo(target)) {
                    FileOutputStream direct = new FileOutputStream(target);
                    direct.write((content == null ? "" : content).getBytes("UTF-8"));
                    direct.close();
                    tmp.delete();
                }
                return "OK";
            } catch (InterruptedException e) { return "ERROR: 已取消"; }
            catch (Exception e) { return "ERROR: " + e.getMessage(); }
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


        // 统一打包：packApk/packApkEx/packVersion/packApkOld 全部走这里，
        // 行为一致：产物不覆盖旧文件、改版本前捕获、失败恢复工作区
        // Manifest 并清理残产物。只传 version_code（newName 空）也可用。
        private String packInternal(String wsPath, String outputName,
                                    String newName, int newCode,
                                    String ksPath, String ksPass,
                                    String alias, String keyPass,
                                    boolean toStorageOutput) {
            String stage = "预检";
            File unsigned = null, signed = null;
            File manifest = null;
            byte[] manifestBackup = null;
            boolean manifestPatched = false;
            try {
                checkInterrupted();
                File ws = new File(wsPath == null ? "" : wsPath);
                if (!ws.isDirectory()) return "ERROR: 打包失败[工作区] 工作区不存在，先打开工作区";
                String vn = newName == null ? "" : newName.trim();
                if (newCode < 0) return "ERROR: 打包失败[版本号] versionCode 不能为负数";
                if (isRefString(vn))
                    return "ERROR: 打包失败[版本号] versionName 不能是资源引用 " + vn;
                if (vn.matches(".*[\\x00-\\x1f].*"))
                    return "ERROR: 打包失败[版本号] versionName 含控制字符";
                String pre = Packer.precheck(ws);
                if (!"OK".equals(pre)) return "ERROR: 打包失败[" + stage + "] " + pre;
                if (!vn.isEmpty() || newCode > 0) {
                    stage = "改版本号";
                    manifest = new File(ws, "AndroidManifest.xml");
                    manifestBackup = java.nio.file.Files.readAllBytes(manifest.toPath());
                    Axml.Info cur = Axml.parse(manifestBackup);
                    Axml.Edit ed = new Axml.Edit();
                    if (!vn.isEmpty() && !vn.equals(cur.versionName)) ed.versionName = vn;
                    if (newCode > 0 && newCode != cur.versionCode)
                        ed.versionCode = Integer.valueOf(newCode);
                    if (ed.versionName != null || ed.versionCode != null) {
                        captureChecked(manifest.getAbsolutePath());
                        byte[] out = Axml.edit(manifestBackup, ed);
                        File tmp = new File(ws, "AndroidManifest.xml.tmp-"
                                + System.nanoTime());
                        FileOutputStream fos = new FileOutputStream(tmp);
                        fos.write(out); fos.close();
                        if (!tmp.renameTo(manifest)) {
                            FileOutputStream d = new FileOutputStream(manifest);
                            d.write(out); d.close(); tmp.delete();
                        }
                        manifestPatched = true;
                        String pre2 = Packer.precheck(ws);
                        if (!"OK".equals(pre2))
                            throw new Exception("改版本号后预检失败: " + pre2);
                    }
                }
                checkInterrupted();
                String name = outputName == null ? "" : outputName.trim();
                name = name.replaceAll("[/\\\\]", "_");
                if (name.isEmpty()) {
                    String suffix = !vn.isEmpty() ? "_" + vn.replaceAll("[^0-9A-Za-z._-]", "_")
                            : newCode > 0 ? "_vc" + newCode : "_mod";
                    name = ws.getName() + suffix + ".apk";
                }
                if (!name.toLowerCase().endsWith(".apk")) name += ".apk";
                File outDir = toStorageOutput
                        ? new File(storageRoot(), "output") : new File(ws, "out");
                outDir.mkdirs();
                signed = Packer.uniqueFile(outDir, name);
                unsigned = Packer.uniqueUnsignedFile(outDir);
                stage = "压缩";
                Packer.zipWorkspace(ws, unsigned);
                checkInterrupted();
                stage = "签名";
                if (ksPath != null && !ksPath.trim().isEmpty())
                    Packer.signCustom(unsigned, signed, ksPath.trim(),
                            ksPass == null ? "" : ksPass, alias, keyPass);
                else Packer.sign(MainActivity.this, unsigned, signed);
                long size = signed.length();
                if (size <= 0) throw new Exception("签名产物为空");
                boolean splitLeft = new File(ws, "_splits").isDirectory()
                        && !new File(ws, "_splits/.merged").exists();
                return "OK 打包完成\n产物路径: " + signed.getAbsolutePath()
                        + "\n大小: " + size + " 字节"
                        + (ksPath != null && !ksPath.trim().isEmpty()
                            ? "\n已用自定义 keystore 签名。" : "\n测试签名与原版不同，安装前先卸载原版。")
                        + (splitLeft ? "\n注意：这是单 base 包，split 资源/lib 在 _splits/ 未打入；需要完整包先合并 split。" : "");
            } catch (Exception e) {
                // 失败：恢复工作区 Manifest、删残产物，不留假成功状态
                if (manifestPatched && manifest != null && manifestBackup != null) {
                    try {
                        FileOutputStream fos = new FileOutputStream(manifest);
                        fos.write(manifestBackup); fos.close();
                    } catch (Exception ignored) {}
                }
                if (signed != null && signed.exists()) signed.delete();
                if (e instanceof InterruptedException) return "ERROR: 打包已取消（工作区 Manifest 已恢复）";
                String m = e.getMessage();
                return "ERROR: 打包失败[" + stage + "] "
                        + (m == null ? e.getClass().getSimpleName() : m)
                        + (manifestPatched ? "（工作区 Manifest 已恢复原样）" : "");
            } finally {
                if (unsigned != null && unsigned.exists()) unsigned.delete();
            }
        }

        @JavascriptInterface
        public String packVersion(String wsPath, String oldName,
                                  String newName, int newCode) {
            if ((newName == null || newName.trim().isEmpty()) && newCode <= 0)
                return "ERROR: 填新 versionName 或 versionCode";
            return packInternal(wsPath, "", newName, newCode, "", "", "", "", true);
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
            try { checkInterrupted(); }
            catch (InterruptedException e) { return "ERROR: 已取消"; }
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
            } catch(Exception e){ try{ JSONObject err=new JSONObject();
                err.put("error", e.getMessage()==null?"":e.getMessage());
                return err.toString(); }catch(Exception e2){ return "{}"; } }
        }

        // 终端：普通 sh 或 root su，60 秒超时，输出截断

        @JavascriptInterface
        public String runShell(String cmd, boolean root) {
            return runShellTimeout(cmd, root, 60);
        }









        // Dex 搜索：mode=strings/classes/methods，关键词子串（忽略大小写）

        // Dex 搜索：逐 dex 读入、逐 dex 调 DexTools.search、逐 dex catch，
        // 单个畸形 dex 不拖垮整次搜索；total 为真实总数，hits 截断时注明。
        @JavascriptInterface
        public String dexSearch(String apkPath,String keyword,String mode){
            try{
                if(keyword==null||keyword.trim().isEmpty()) return "ERROR: 填关键词";
                int dexMode = "classes".equals(mode) ? DexTools.MODE_CLASS
                        : "methods".equals(mode) ? DexTools.MODE_METHOD
                        : "all".equals(mode) ? DexTools.MODE_ALL
                        : DexTools.MODE_STRING;
                // 先只收集 dex 清单（名字+来源），不把全部 dex 一次读进内存
                java.util.List<String> dexNames=new ArrayList<String>();
                File src=new File(apkPath==null?"":apkPath);
                ZipFile zip=null;
                if(src.isDirectory()){
                    File[] fs=src.listFiles();
                    if(fs!=null){
                        java.util.Arrays.sort(fs);
                        for(File f:fs)if(f.isFile()&&f.getName().toLowerCase().endsWith(".dex"))
                            dexNames.add(f.getName());
                    }
                    if(dexNames.isEmpty())return "ERROR: 工作区目录下没有 .dex 文件："+apkPath;
                }else if(src.isFile()&&src.getName().toLowerCase().endsWith(".dex")){
                    dexNames.add(src.getName());
                }else if(src.isFile()){
                    zip=new ZipFile(src);
                    Enumeration<? extends ZipEntry> en=zip.entries();
                    while(en.hasMoreElements()){
                        ZipEntry e=en.nextElement();
                        if(e.getName().endsWith(".dex"))dexNames.add(e.getName());
                    }
                    java.util.Collections.sort(dexNames);
                    if(dexNames.isEmpty()){zip.close();return "ERROR: APK 内没有 .dex："+apkPath;}
                }else return "ERROR: 路径不存在："+apkPath;
                JSONArray hits=new JSONArray();
                JSONArray errors=new JSONArray();
                int total=0, searched=0;
                final int HIT_CAP=300;
                try{
                    for(String dexName:dexNames){
                        checkInterrupted();
                        byte[] data=null;
                        try{
                            if(zip!=null){
                                ZipEntry e=zip.getEntry(dexName);
                                InputStream in=zip.getInputStream(e);
                                java.io.ByteArrayOutputStream bos=new java.io.ByteArrayOutputStream();
                                byte[] buf=new byte[65536]; int n;
                                while((n=in.read(buf))>0)bos.write(buf,0,n);
                                in.close();
                                data=bos.toByteArray();
                            }else if(src.isDirectory()){
                                data=java.nio.file.Files.readAllBytes(
                                        new File(src,dexName).toPath());
                            }else{
                                data=java.nio.file.Files.readAllBytes(src.toPath());
                            }
                            int remaining=HIT_CAP-hits.length();
                            // DexTools limit<=0 会变默认 200，故 remaining=0 时传 1 只数总数
                            DexTools.SearchResult r=DexTools.search(
                                    data,keyword.trim(),dexMode,Math.max(1,remaining));
                            searched++;
                            total+=r.total;
                            for(String h:r.hits){
                                if(hits.length()>=HIT_CAP)break;
                                String shown=h.length()>500
                                        ? h.substring(0,500)+"…(共"+h.length()+"字)" : h;
                                hits.put(dexName+"  "+shown);
                            }
                        }catch(Exception e){
                            if(e instanceof InterruptedException)throw (InterruptedException)e;
                            errors.put(dexName+": "+(e.getMessage()==null
                                    ? e.getClass().getSimpleName() : e.getMessage()));
                        }finally{ data=null; }
                    }
                }finally{ if(zip!=null)try{zip.close();}catch(Exception ignored){} }
                JSONObject o=new JSONObject();
                o.put("total",total);o.put("hits",hits);
                o.put("truncated",total>hits.length());
                o.put("dexCount",dexNames.size());o.put("searchedDex",searched);
                o.put("errors",errors);
                if(searched==0&&errors.length()>0)
                    return "ERROR: 全部 dex 搜索失败: "+errors.optString(0);
                return o.toString();
            }catch(InterruptedException e){return "ERROR: 已取消";}
            catch(Exception e){return "ERROR: "+e.getMessage();}
        }


        // 工作区全文搜索（文本文件，限 200 条）
        @JavascriptInterface
        public String searchWorkspace(String ws,String keyword){
            try{
                JSONArray hits=new JSONArray();
                searchDir(new File(ws),keyword.toLowerCase(),hits);
                JSONObject o=new JSONObject();o.put("hits",hits);
                o.put("truncated",hits.length()>=200);return o.toString();
            }catch(Exception e){return "ERROR: "+e.getMessage();}
        }
        private void searchDir(File dir,String kw,JSONArray hits)throws Exception{
            checkInterrupted();
            if(hits.length()>=200||dir==null)return;
            File[] fs=dir.listFiles(); if(fs==null)return;
            for(File f:fs){
                checkInterrupted();
                if(hits.length()>=200)return;
                String dn=f.getName();
                if(dn.equals(".snapshots")||dn.equals("out")||dn.equals("_splits"))continue;
                if(f.isDirectory()){searchDir(f,kw,hits);continue;}
                if(f.length()>512*1024)continue;
                String n=f.getName().toLowerCase();
                if(!(n.endsWith(".xml")||n.endsWith(".json")||n.endsWith(".txt")||n.endsWith(".html")||n.endsWith(".js")||n.endsWith(".java")||n.endsWith(".smali")||n.endsWith(".properties")||n.endsWith(".md")))continue;
                String[] lines=new String(java.nio.file.Files.readAllBytes(f.toPath()),"UTF-8").split("\n");
                for(int i=0;i<lines.length;i++)
                    if(lines[i].toLowerCase().contains(kw)){
                        String lt=lines[i].trim();
                        if(lt.length()>500)lt=lt.substring(0,500)+"…";
                        hits.put(f.getAbsolutePath()+":"+(i+1)+"  "+lt);
                        if(hits.length()>=200)return;
                    }
            }
        }

        // 文件操作：create/mkdir/delete/rename（rename 的 arg 为新名）

        @JavascriptInterface
        public String fileOp(String op,String path,String arg){
            try{
                checkInterrupted();
                File f=new File(path);
                if("create".equals(op)){
                    captureChecked(path);
                    if(f.getParentFile()!=null)f.getParentFile().mkdirs();
                    return f.createNewFile()?"OK":"ERROR: 已存在或创建失败";}
                if("mkdir".equals(op)){
                    captureChecked(path);
                    return f.mkdirs()?"OK":"ERROR: 创建失败";}
                if("delete".equals(op)){
                    captureChecked(path);
                    return deleteRec(f)?"OK":"ERROR: 删除失败";}
                if("copy".equals(op)||"move".equals(op)){
                    if(arg==null||arg.trim().isEmpty())return "ERROR: 目标路径为空";
                    if(!f.exists())return "ERROR: 源不存在: "+path;
                    File dst=new File(arg);
                    String srcC=f.getCanonicalPath(), dstC=dst.getCanonicalPath();
                    if(srcC.equals(dstC))return "ERROR: 源与目标相同";
                    if(f.isDirectory()&&(dstC+File.separator).startsWith(srcC+File.separator))
                        return "ERROR: 不能复制/移动到自己的子目录";
                    // 覆盖目标与移动源都先捕获，捕获失败不执行
                    captureChecked(arg);
                    if("move".equals(op))captureChecked(path);
                    if(dst.exists()&&f.isDirectory()!=dst.isDirectory())
                        return "ERROR: 源与目标类型不同（文件/目录），未覆盖";
                    if(dst.getParentFile()!=null)dst.getParentFile().mkdirs();
                    if("move".equals(op)&&!dst.exists()&&f.renameTo(dst))
                        return "OK 已移动到 "+dst.getAbsolutePath();
                    copyRec(f,dst);
                    if("move".equals(op))deleteRec(f);
                    return "OK 已"+("move".equals(op)?"移动":"复制")+"到 "+dst.getAbsolutePath();}
                if("rename".equals(op)){
                    if(arg==null||arg.contains("/")||arg.contains("..")
                            ||arg.trim().isEmpty())return "ERROR: 新名不合法";
                    if(!f.exists())return "ERROR: 源不存在: "+path;
                    File dst=new File(f.getParentFile(),arg);
                    if(f.getCanonicalPath().equals(dst.getCanonicalPath()))
                        return "ERROR: 新名与原名相同";
                    // 覆盖已有目标前先捕获目标（及源），否则被覆盖文件不可回滚
                    captureChecked(dst.getAbsolutePath());
                    captureChecked(path);
                    if(dst.exists()&&!deleteRec(dst))
                        return "ERROR: 目标已存在且删除失败: "+arg;
                    if(f.renameTo(dst))return "OK";
                    copyRec(f,dst);
                    deleteRec(f);
                    return "OK";}
                return "ERROR: 未知操作";
            }catch(InterruptedException e){return "ERROR: 已取消";}
            catch(Exception e){return "ERROR: "+e.getMessage();}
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
                checkInterrupted();
                if("launch".equals(action))return launchApp(pkg);
                if(pkg==null||!pkg.matches("[A-Za-z0-9_.]+"))return "ERROR: 包名不合法";
                if("forceStop".equals(action)||"clearData".equals(action)){
                    String cmd="forceStop".equals(action)
                            ? "am force-stop "+pkg : "pm clear "+pkg;
                    CmdResult r=runSu(cmd,30000);
                    String out=(r.out+r.err).trim();
                    if("clearData".equals(action)&&!out.contains("Success"))
                        return "ERROR: 清除数据失败\n"+out;
                    return "OK "+cmd+(out.isEmpty()?"":"\n"+out);
                }
                if("install".equals(action))return installApk(path,pkg,false);
                return "ERROR: 未知操作";
            }catch(InterruptedException e){return "ERROR: 已取消";}
            catch(Exception e){return "ERROR: "+e.getMessage();}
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
                checkInterrupted();
                // 执行前整区捕获（同一快照一次）；捕获失败命令不执行
                String snapNote = captureWorkspaceForShell();
                int s = Math.max(1, Math.min(3600, sec));
                CmdResult r = root ? runSu(cmd, s * 1000L)
                        : runCmd(new String[]{"sh", "-c", cmd}, s * 1000L);
                String out = r.out + (r.err.trim().isEmpty() ? "" : "\n[stderr]\n" + r.err);
                if (r.timeout) out += "\n[超时 " + s + " 秒已终止，以上为已输出部分]";
                out += "\n[exit=" + r.exit + "]";
                if (snapNote != null) out += "\n" + snapNote;
                return out.length() > 30000
                        ? out.substring(0, 30000) + "\n…(截断，共 " + out.length() + " 字)" : out;
            } catch (InterruptedException e) { return "ERROR: 已取消"; }
            catch (Exception e) {
                String m = e.getMessage();
                return "ERROR: " + (m == null ? e.getClass().getSimpleName() : m);
            }
        }



        // 分段读：offset 为字节偏移（上一段返回的 next 直接续读）。
        // 起止都对齐 UTF-8 字符边界不切中文，尽量在行尾切；
        // 返回 JSON 含 next/nextOffset/eof，桥层不截断 content。
        @JavascriptInterface
        public String readFileRange(String path, long offset, int length) {
            try {
                checkInterrupted();
                File f = new File(path);
                if (!f.isFile()) return "ERROR: 文件不存在";
                int len = Math.max(256, Math.min(500000, length));
                long total = f.length();
                long off = Math.max(0, Math.min(offset, total));
                java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r");
                try {
                    // 起点落在多字节字符中间时向前对齐到字符边界
                    if (off > 0 && off < total) {
                        raf.seek(off);
                        int b = raf.read();
                        int adv = 0;
                        while (b >= 0 && (b & 0xC0) == 0x80 && adv < 3) {
                            adv++; off++;
                            if (off >= total) break;
                            raf.seek(off); b = raf.read();
                        }
                    }
                    int want = (int) Math.min(len, total - off);
                    byte[] data = new byte[want];
                    raf.seek(off);
                    raf.readFully(data);
                    for (byte b : data) if (b == 0) return "ERROR: 二进制文件，用十六进制查看";
                    int consumed = want;
                    boolean eof = off + want >= total;
                    if (!eof) {
                        // 末尾不完整 UTF-8 序列退回下一段
                        int i = want - 1, cont = 0;
                        while (i >= 0 && (data[i] & 0xC0) == 0x80 && cont < 3) { i--; cont++; }
                        if (i >= 0 && (data[i] & 0x80) != 0) {
                            int lead = data[i] & 0xFF;
                            int need = lead >= 0xF0 ? 4 : lead >= 0xE0 ? 3 : lead >= 0xC0 ? 2 : 1;
                            if (want - i < need) consumed = i;
                        }
                        // 尽量在行尾切（后半段内有换行才切，保证有进展）
                        int nl = -1;
                        for (int k = consumed - 1; k >= consumed / 2; k--)
                            if (data[k] == '\n') { nl = k; break; }
                        if (nl >= 0) consumed = nl + 1;
                        if (consumed <= 0) consumed = want;
                    }
                    String content;
                    try {
                        java.nio.charset.CharsetDecoder dec = java.nio.charset.Charset
                                .forName("UTF-8").newDecoder()
                                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT);
                        content = dec.decode(java.nio.ByteBuffer.wrap(data, 0, consumed)).toString();
                    } catch (java.nio.charset.CharacterCodingException ce) {
                        return "ERROR: 不是 UTF-8 文本（可能二进制或其它编码），用十六进制查看";
                    }
                    long next = off + consumed;
                    JSONObject o = new JSONObject();
                    o.put("content", content);
                    o.put("offset", off);
                    o.put("total", total);
                    o.put("totalBytes", total);
                    o.put("returnedBytes", consumed);
                    o.put("next", next);
                    o.put("nextOffset", next);
                    o.put("eof", next >= total);
                    o.put("truncated", next < total);
                    return o.toString();
                } finally { raf.close(); }
            } catch (InterruptedException e) { return "ERROR: 已取消"; }
            catch (Exception e) { return "ERROR: " + e.getMessage(); }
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


        private boolean isRefString(String s) {
            return s != null && s.matches("@[0-9a-fA-F]{8}");
        }
        // 依赖 Axml.Info.versionNameIsRef（另一人已新增）；@xxxxxxxx 格式作兜底
        private boolean versionNameIsRef(Axml.Info in) {
            return in.versionNameIsRef || isRefString(in.versionName);
        }
        @JavascriptInterface
        public String manifestInfo(String ws) {
            try {
                byte[] data = java.nio.file.Files.readAllBytes(wsManifest(ws).toPath());
                Axml.Info in = Axml.parse(data);
                JSONObject o = new JSONObject();
                o.put("pkg", in.pkg); o.put("versionName", in.versionName);
                o.put("versionNameIsRef", versionNameIsRef(in));
                o.put("versionCodeMajor", in.versionCodeMajor);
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
                checkInterrupted();
                JSONObject j = new JSONObject(json == null ? "{}" : json);
                File mf = wsManifest(ws);
                if (!mf.isFile()) return "ERROR: 工作区无 AndroidManifest.xml";
                byte[] orig = java.nio.file.Files.readAllBytes(mf.toPath());
                Axml.Info cur = Axml.parse(orig);
                Axml.Edit ed = new Axml.Edit();
                boolean anyEdit = false;
                if (j.has("versionName") && !j.isNull("versionName")) {
                    String vn = j.optString("versionName").trim();
                    if (vn.isEmpty()) return "ERROR: versionName 不能为空，未修改";
                    if (isRefString(vn)) {
                        // 界面把引用原样回填时不能把它写成字面字符串毁掉引用
                        if (!(versionNameIsRef(cur) && vn.equals(cur.versionName)))
                            return "ERROR: versionName 是资源引用 " + vn
                                    + "，不能直接保存为字面值，未修改";
                    } else if (!vn.equals(cur.versionName)) {
                        ed.versionName = vn; anyEdit = true;
                    }
                }
                if (j.has("versionCode") && !j.isNull("versionCode")) {
                    Object vcObj = j.get("versionCode");
                    long vc;
                    try { vc = Long.parseLong(String.valueOf(vcObj).trim()); }
                    catch (Exception e) { return "ERROR: versionCode 不是整数，未修改"; }
                    if (vc <= 0 || vc > Integer.MAX_VALUE)
                        return "ERROR: versionCode 必须为正整数（当前传了 " + vc
                                + "，-1 表示未声明不能保存），未修改";
                    if ((int) vc != cur.versionCode) {
                        ed.versionCode = Integer.valueOf((int) vc); anyEdit = true;
                    }
                }
                if (j.has("label") && !j.isNull("label")) {
                    String lb = j.optString("label");
                    if (isRefString(lb)) {
                        if (!(cur.labelIsRef && lb.equals(cur.label)))
                            return "ERROR: label 是资源引用 " + lb
                                    + "，不能直接保存为字面值，未修改";
                    } else if (!lb.equals(cur.label)) {
                        ed.label = lb; anyEdit = true;
                    }
                }
                JSONArray add = j.optJSONArray("addPerms");
                if (add != null) { ed.addPerms = new ArrayList<String>();
                    for (int i = 0; i < add.length(); i++) {
                        String p = add.optString(i).trim();
                        if (!p.isEmpty() && !cur.permissions.contains(p)) {
                            ed.addPerms.add(p); anyEdit = true;
                        }
                    } }
                JSONArray rem = j.optJSONArray("removePerms");
                if (rem != null) { ed.removePerms = new ArrayList<String>();
                    for (int i = 0; i < rem.length(); i++) {
                        String p = rem.optString(i).trim();
                        if (cur.permissions.contains(p)) {
                            ed.removePerms.add(p); anyEdit = true;
                        }
                    } }
                JSONObject exp = j.optJSONObject("exported");
                if (exp != null && exp.length() > 0) {
                    ed.exported = new java.util.HashMap<String, Boolean>();
                    Iterator<String> ks = exp.keys();
                    while (ks.hasNext()) { String k = ks.next(); ed.exported.put(k, exp.optBoolean(k)); }
                    anyEdit = true;
                }
                if (!anyEdit) return "OK 无实际变更，未写入\n" + manifestInfo(ws);
                captureChecked(mf.getAbsolutePath());
                byte[] out = Axml.edit(orig, ed);
                // 临时文件+重命名，失败不写坏原 Manifest
                File tmp = new File(mf.getParentFile(),
                        "AndroidManifest.xml.tmp-" + System.nanoTime());
                FileOutputStream fos = new FileOutputStream(tmp);
                fos.write(out); fos.close();
                if (!tmp.renameTo(mf)) {
                    FileOutputStream direct = new FileOutputStream(mf);
                    direct.write(out); direct.close();
                    tmp.delete();
                }
                return "OK Manifest 已修改\n" + manifestInfo(ws);
            } catch (InterruptedException e) { return "ERROR: 已取消"; }
            catch (Exception e) { return "ERROR: Manifest 修改失败: " + e.getMessage(); }
        }



        @JavascriptInterface
        public String arscStrings(String ws, String keyword, int limit) {
            try {
                checkInterrupted();
                File f = new File(ws, "resources.arsc");
                if (!f.exists()) return "ERROR: 工作区无 resources.arsc";
                byte[] data = java.nio.file.Files.readAllBytes(f.toPath());
                int lim = Math.max(1, Math.min(1000, limit));
                java.util.List<Arsc.Entry> hits = Arsc.listStrings(data, keyword, lim);
                int total = Arsc.countStrings(data, keyword);
                JSONArray arr = new JSONArray();
                for (Arsc.Entry h : hits) {
                    String v = h.value == null ? "" : h.value;
                    if (v.length() > 1000) v = v.substring(0, 1000) + "…(共" + v.length() + "字)";
                    arr.put(h.index + "\t" + v);
                }
                JSONObject o = new JSONObject();
                o.put("hits", arr);
                o.put("total", total);
                o.put("truncated", total > arr.length());
                return o.toString();
            } catch (InterruptedException e) { return "ERROR: 已取消"; }
            catch (Exception e) { return "ERROR: " + e.getMessage(); }
        }


        @JavascriptInterface
        public String arscReplace(String ws, String oldS, String newS) {
            try {
                File f = new File(ws, "resources.arsc");
                captureChecked(f.getAbsolutePath());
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
                // 多 dex 原子性：先全量预检，任一 dex 会失败则一个都不写
                for (File f : wsDexFiles(ws)) {
                    checkInterrupted();
                    byte[] d0 = java.nio.file.Files.readAllBytes(f.toPath());
                    String chk = DexTools.checkReplace(d0, oldS, newS);
                    if (chk != null && DexTools.replaceCheck(d0, oldS, newS, false).count > 0)
                        return "ERROR: 预检未通过，未写入任何 dex：" + f.getName() + ": " + chk;
                }
                for (File f : wsDexFiles(ws)) {
                    checkInterrupted();
                    byte[] data = java.nio.file.Files.readAllBytes(f.toPath());
                    String verrBefore = DexTools.validateError(data);
                    int n;
                    try { n = DexTools.replaceString(data, oldS, newS); }
                    catch (Exception e) { sb.append(f.getName()).append(": ").append(e.getMessage()).append('\n'); continue; }
                    if (n > 0) {
                        String verr = DexTools.validateError(data);
                        // 只拦替换后新增的校验失败；原 dex 本就校验不过不误伤
                        if (verr != null && verrBefore == null) {
                            sb.append(f.getName()).append(": 替换后校验失败，未写入（")
                              .append(verr).append("）\n");
                            continue;
                        }
                        captureChecked(f.getAbsolutePath());
                        FileOutputStream fos = new FileOutputStream(f);
                        fos.write(data); fos.close();
                        total += n;
                        sb.append(f.getName()).append(" 替换 ").append(n).append(" 处\n");
                    }
                }
                if (total == 0) return "ERROR: 没替换到（字符串不存在或新旧编码长度不一致，dex 替换须等长）\n" + sb;
                return (sb.toString().contains(": ") && sb.toString().matches("(?s).*\\.dex: (?!替换).*") ? "PARTIAL dex 字符串部分替换共 " : "OK dex 字符串已替换共 ") + total + " 处，checksum/SHA-1 已修复\n" + sb;
            } catch (InterruptedException e) { return "ERROR: 已取消"; }
            catch (Exception e) { return "ERROR: " + e.getMessage(); }
        }



        @JavascriptInterface
        public String dexContext(String ws, String className) {
            try {
                StringBuilder sb = new StringBuilder();
                for (File f : wsDexFiles(ws)) {
                    checkInterrupted();
                    byte[] data = java.nio.file.Files.readAllBytes(f.toPath());
                    try {
                        DexTools.ClassInfo ci = DexTools.classInfo(data, className);
                        sb.append(f.getName()).append(": ").append(ci.descriptor).append('\n');
                        if (ci.superclass != null)
                            sb.append("  父类: ").append(ci.superclass).append('\n');
                        if (ci.sourceFile != null)
                            sb.append("  源文件: ").append(ci.sourceFile).append('\n');
                        for (String x : ci.fields) sb.append("  字段 ").append(x).append('\n');
                        for (String x : ci.methods) sb.append("  方法 ").append(x).append('\n');
                    } catch (Exception e) {
                        sb.append(f.getName()).append(": ").append(e.getMessage()).append('\n');
                    }
                }
                return sb.length() == 0 ? "未找到该类" : sb.toString();
            } catch (InterruptedException e) { return "ERROR: 已取消"; }
            catch (Exception e) { return "ERROR: " + e.getMessage(); }
        }


        @JavascriptInterface
        public void pickImage() {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("image/*");
            startActivityForResult(intent, 1003);
        }


        private android.graphics.Bitmap centerCropSquare(android.graphics.Bitmap bmp) {
            int w = bmp.getWidth(), h = bmp.getHeight();
            if (w == h) return bmp;
            int side = Math.min(w, h);
            return android.graphics.Bitmap.createBitmap(
                    bmp, (w - side) / 2, (h - side) / 2, side, side);
        }
        private android.graphics.Bitmap iconBitmap(android.graphics.Bitmap square,
                                                   int size, String kind) {
            if ("foreground".equals(kind)) {
                // 自适应前景 108 画布、安全区 72：图标缩到 66% 居中，留透明边
                android.graphics.Bitmap canvas = android.graphics.Bitmap.createBitmap(
                        size, size, android.graphics.Bitmap.Config.ARGB_8888);
                android.graphics.Canvas c = new android.graphics.Canvas(canvas);
                int inner = Math.max(1, size * 72 / 108);
                android.graphics.Bitmap scaled = android.graphics.Bitmap
                        .createScaledBitmap(square, inner, inner, true);
                c.drawBitmap(scaled, (size - inner) / 2f, (size - inner) / 2f, null);
                return canvas;
            }
            android.graphics.Bitmap scaled = android.graphics.Bitmap
                    .createScaledBitmap(square, size, size, true);
            if ("round".equals(kind)) {
                android.graphics.Bitmap canvas = android.graphics.Bitmap.createBitmap(
                        size, size, android.graphics.Bitmap.Config.ARGB_8888);
                android.graphics.Canvas c = new android.graphics.Canvas(canvas);
                android.graphics.Path path = new android.graphics.Path();
                path.addCircle(size / 2f, size / 2f, size / 2f,
                        android.graphics.Path.Direction.CW);
                c.clipPath(path);
                c.drawBitmap(scaled, 0, 0, null);
                return canvas;
            }
            return scaled;
        }
        private boolean writeIconFile(File t, android.graphics.Bitmap bmp) throws Exception {
            String ln = t.getName().toLowerCase();
            android.graphics.Bitmap.CompressFormat fmt =
                    ln.endsWith(".webp") ? android.graphics.Bitmap.CompressFormat.WEBP
                    : (ln.endsWith(".jpg") || ln.endsWith(".jpeg"))
                        ? android.graphics.Bitmap.CompressFormat.JPEG
                        : android.graphics.Bitmap.CompressFormat.PNG;
            FileOutputStream fos = new FileOutputStream(t);
            boolean ok = bmp.compress(fmt, 100, fos);
            fos.close();
            return ok;
        }
        private int densitySize(String dirName) {
            if (dirName.contains("mdpi")) return 48;
            if (dirName.contains("hdpi") && !dirName.contains("xhdpi")) return 72;
            if (dirName.contains("xhdpi") && !dirName.contains("xxhdpi")) return 96;
            if (dirName.contains("xxhdpi") && !dirName.contains("xxxhdpi")) return 144;
            if (dirName.contains("xxxhdpi")) return 192;
            return 192;
        }

        @JavascriptInterface
        public String replaceIcon(String ws, String imagePath) {
            try {
                checkInterrupted();
                android.graphics.Bitmap bmp = android.graphics.BitmapFactory.decodeFile(imagePath);
                if (bmp == null) return "ERROR: 图片打不开: " + imagePath;
                android.graphics.Bitmap square = centerCropSquare(bmp);
                // 先规划全部动作并捕获，捕获失败一个文件都不改
                java.util.List<Object[]> writes = new ArrayList<Object[]>(); // file,size,kind
                java.util.List<File> deletes = new ArrayList<File>();
                StringBuilder notes = new StringBuilder();
                File res = new File(ws, "res");
                String[] dens = {"mdpi", "hdpi", "xhdpi", "xxhdpi", "xxxhdpi"};
                java.util.Set<String> seenMipmap = new java.util.HashSet<String>();
                File[] rd = res.listFiles();
                if (rd != null) for (File dir : rd) {
                    if (!dir.isDirectory()) continue;
                    String dn = dir.getName();
                    if (!dn.startsWith("mipmap-") && !dn.startsWith("drawable-")) continue;
                    if (dn.startsWith("mipmap-")) seenMipmap.add(dn);
                    int baseSize = densitySize(dn);
                    // 按 basename 分组，避免同名 png+webp 重复资源
                    java.util.Map<String, java.util.List<File>> groups =
                            new java.util.TreeMap<String, java.util.List<File>>();
                    File[] fs = dir.listFiles();
                    if (fs != null) for (File f : fs) {
                        String n = f.getName();
                        if (!n.startsWith("ic_launcher")) continue;
                        int dot = n.lastIndexOf('.');
                        if (dot < 0) continue;
                        String base = n.substring(0, dot);
                        java.util.List<File> g = groups.get(base);
                        if (g == null) { g = new ArrayList<File>(); groups.put(base, g); }
                        g.add(f);
                    }
                    for (java.util.Map.Entry<String, java.util.List<File>> e : groups.entrySet()) {
                        String base = e.getKey();
                        String kind = base.contains("foreground") ? "foreground"
                                : base.contains("round") ? "round" : "normal";
                        File raster = null, xml = null;
                        for (File f : e.getValue()) {
                            String ln = f.getName().toLowerCase();
                            if (ln.endsWith(".xml")) xml = f;
                            else if (raster == null
                                    || (ln.endsWith(".png")
                                        && !raster.getName().toLowerCase().endsWith(".png")))
                                raster = f;
                        }
                        for (File f : e.getValue())
                            if (f != raster && f != xml) {
                                deletes.add(f);
                                notes.append("删除重复资源 ").append(dn).append('/')
                                     .append(f.getName()).append("；");
                            }
                        if (raster != null) {
                            int size = "foreground".equals(kind) ? baseSize * 9 / 4 : baseSize;
                            writes.add(new Object[]{raster, Integer.valueOf(size), kind});
                        } else if (xml != null) {
                            if ("foreground".equals(kind)) {
                                // vector 前景：删 xml，在同类型 xxxhdpi 放 png 同名资源
                                String type = dn.startsWith("drawable") ? "drawable" : "mipmap";
                                File targetDir = new File(res, type + "-xxxhdpi");
                                File target = new File(targetDir, base + ".png");
                                deletes.add(xml);
                                writes.add(new Object[]{target,
                                        Integer.valueOf(192 * 9 / 4), kind});
                                notes.append("vector 前景 ").append(dn).append('/')
                                     .append(xml.getName()).append(" 已换为 png；");
                            } else if (base.contains("background")) {
                                notes.append("背景 ").append(dn).append('/')
                                     .append(xml.getName()).append(" 保留不变；");
                            } else {
                                notes.append("自适应图标 ").append(dn).append('/')
                                     .append(xml.getName()).append(" 保留（引用前景/背景）；");
                            }
                        }
                    }
                }
                // 标准密度目录缺失或无 ic_launcher 时新建 png
                for (String d : dens) {
                    File dir = new File(res, "mipmap-" + d);
                    boolean has = false;
                    for (Object[] w : writes)
                        if (((File) w[0]).getParentFile().equals(dir)) has = true;
                    File[] fs = dir.listFiles();
                    if (fs != null) for (File f : fs)
                        if (f.getName().startsWith("ic_launcher")) has = true;
                    if (!has) writes.add(new Object[]{new File(dir, "ic_launcher.png"),
                            Integer.valueOf(densitySize("mipmap-" + d)), "normal"});
                }
                for (Object[] w : writes) captureChecked(((File) w[0]).getAbsolutePath());
                for (File f : deletes) captureChecked(f.getAbsolutePath());
                int done = 0;
                StringBuilder failed = new StringBuilder();
                for (File f : deletes) f.delete();
                for (Object[] w : writes) {
                    checkInterrupted();
                    File t = (File) w[0];
                    t.getParentFile().mkdirs();
                    android.graphics.Bitmap out = iconBitmap(square,
                            ((Integer) w[1]).intValue(), (String) w[2]);
                    if (writeIconFile(t, out)) done++;
                    else failed.append(t.getName()).append(' ');
                }
                return "OK 图标已替换 " + done + " 个文件（非方形已居中裁剪，"
                        + "round 已圆形裁剪，前景已留安全边，webp 按 webp 写入）。"
                        + (notes.length() > 0 ? "\n" + notes : "")
                        + (failed.length() > 0 ? "\n写入失败: " + failed : "");
            } catch (InterruptedException e) { return "ERROR: 已取消"; }
            catch (Exception e) { return "ERROR: " + e.getMessage(); }
        }



        private String shellQuote(String s) {
            return "'" + s.replace("'", "'\\''") + "'";
        }
        // 存活判断只认第一行纯数字 pid（runShell 的 [exit=] 等后缀不能误判）
        private String parsePidFirstLine(String out) {
            if (out == null) return "";
            String first = out.split("\n", -1)[0].trim();
            if (!first.matches("[0-9]+( [0-9]+)*")) return "";
            return first.split(" ")[0];
        }
        private String pidOf(String pkg) {
            if (pkg == null || !pkg.matches("[A-Za-z0-9_.]+")) return "";
            try {
                CmdResult r;
                try { r = runSu("pidof " + pkg, 10000); }
                catch (Exception e) {
                    r = runCmd(new String[]{"sh", "-c", "pidof " + pkg}, 10000);
                }
                return parsePidFirstLine(r.out);
            } catch (Exception e) { return ""; }
        }
        private String crashSegment(String pkg) {
            return crashSegment(pkg, System.currentTimeMillis() - 600000L);
        }
        // 只取 sinceMs 之后、且段内含目标包名的 FATAL 段，避免拿旧崩溃/别的应用崩溃冒充
        private String crashSegment(String pkg, long sinceMs) {
            try {
                String cmd = "logcat -d -v epoch -t 4000";
                CmdResult r;
                try { r = runSu(cmd, 30000); }
                catch (Exception e) {
                    r = runCmd(new String[]{"sh", "-c", cmd}, 30000);
                }
                String[] lines = r.out.split("\n");
                double sinceSec = sinceMs / 1000.0 - 2.0;
                for (int i = lines.length - 1; i >= 0; i--) {
                    if (!lines[i].contains("FATAL EXCEPTION")) continue;
                    double ts = -1;
                    java.util.regex.Matcher m = java.util.regex.Pattern
                            .compile("^(\\d+\\.\\d+)\\s").matcher(lines[i]);
                    if (m.find()) ts = Double.parseDouble(m.group(1));
                    if (ts >= 0 && ts < sinceSec) continue;
                    int end = Math.min(lines.length, i + 80);
                    boolean pkgMatch = pkg == null || pkg.isEmpty();
                    for (int k = i; k < end && !pkgMatch; k++)
                        if (lines[k].contains(pkg)) pkgMatch = true;
                    if (!pkgMatch) continue;
                    StringBuilder sb = new StringBuilder("\n--- 崩溃段（启动后）---\n");
                    for (int k = Math.max(0, i - 3); k < end; k++)
                        sb.append(lines[k]).append('\n');
                    return sb.toString();
                }
                return "";
            } catch (Exception e) { return ""; }
        }
        private String installErrorExplain(String out) {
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



        @JavascriptInterface
        public String installApk(String path, String pkg, boolean uninstallFirst) {
            try {
                checkInterrupted();
                if (path == null || path.contains("\n")) return "ERROR: 路径不合法";
                File apkFile = new File(path);
                if (!apkFile.isFile()) return "ERROR: APK 不存在: " + path;
                // 先核对 APK 本身包名，防 pkg 传错把别的应用卸载掉
                PackageInfo pi = getPackageManager()
                        .getPackageArchiveInfo(apkFile.getAbsolutePath(), 0);
                if (pi == null || pi.packageName == null)
                    return "ERROR: 不是有效的 APK（读不到包名），未卸载任何应用: " + path;
                String apkPkg = pi.packageName;
                if (pkg != null && !pkg.trim().isEmpty() && !pkg.trim().equals(apkPkg))
                    return "ERROR: 包名不一致：传入 " + pkg + "，APK 实际是 " + apkPkg
                            + "。已拒绝，未卸载任何应用。";
                StringBuilder notes = new StringBuilder();
                if (uninstallFirst) {
                    CmdResult un;
                    try { un = runSu("pm uninstall " + apkPkg, 60000); }
                    catch (Exception e) {
                        return "ERROR: 卸载失败（无 root？）: " + e.getMessage();
                    }
                    String unOut = (un.out + un.err).trim();
                    boolean stillInstalled;
                    try {
                        getPackageManager().getPackageInfo(apkPkg, 0);
                        stillInstalled = true;
                    } catch (Exception e) { stillInstalled = false; }
                    if (stillInstalled)
                        return "ERROR: 卸载 " + apkPkg + " 失败，已中止安装。\n" + unOut;
                    notes.append(unOut.contains("Success")
                            ? "已卸载旧版 " + apkPkg + "（数据已清）。\n"
                            : "旧版未安装或已卸载。\n");
                }
                checkInterrupted();
                CmdResult r;
                try {
                    r = runSu("pm install -r -d " + shellQuote(apkFile.getAbsolutePath()), 300000);
                } catch (Exception e) {
                    return "ERROR: 安装失败（无 root？）: " + e.getMessage();
                }
                String out = (r.out + (r.err.trim().isEmpty() ? "" : "\n" + r.err)).trim();
                boolean success = false;
                for (String line : out.split("\n"))
                    if (line.trim().equals("Success")) success = true;
                if (success) return "OK 安装成功 " + apkPkg + "\n" + notes + out;
                String explain = installErrorExplain(out);
                // 安装失败不附崩溃日志（那是运行期问题，会误导排查）
                return "ERROR: 安装失败 " + apkPkg + "\n" + notes + out
                        + (explain.isEmpty() ? "" : "\n" + explain);
            } catch (InterruptedException e) { return "ERROR: 已取消"; }
            catch (Exception e) { return "ERROR: " + e.getMessage(); }
        }



        @JavascriptInterface
        public String launchApp(String pkg) {
            try {
                checkInterrupted();
                if (pkg == null || !pkg.matches("[A-Za-z0-9_.]+"))
                    return "ERROR: 包名不合法";
                Intent i = getPackageManager().getLaunchIntentForPackage(pkg);
                if (i == null) return "ERROR: 无启动入口（未安装或无 LAUNCHER）";
                long startMs = System.currentTimeMillis();
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
                // 轮询存活：至少等 3 秒（防刚起就崩误判存活），最长 8 秒
                String pid = "";
                long deadline = startMs + 8000;
                while (System.currentTimeMillis() < deadline) {
                    checkInterrupted();
                    Thread.sleep(700);
                    pid = pidOf(pkg);
                    if (!pid.isEmpty()
                            && System.currentTimeMillis() - startMs >= 3000) break;
                }
                String crash = crashSegment(pkg, startMs);
                boolean alive = !pid.isEmpty();
                return "OK 已启动 " + pkg + (alive
                        ? "，进程存活 pid=" + pid
                        : "，进程未检出（可能已崩溃或退出）") + crash;
            } catch (InterruptedException e) { return "ERROR: 已取消"; }
            catch (Exception e) { return "ERROR: " + e.getMessage(); }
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
                if (id == null || id.isEmpty())
                    throw new Exception("快照创建返回空 id");
                setActiveSnapshot(ws, id);
                return id;
            } catch (Exception e) {
                // begin 失败不能保留旧 active，否则后续改动捕获进旧快照冒充本任务
                clearActiveSnapshot();
                String m = e.getMessage();
                return "ERROR: 快照创建失败: " + (m == null ? e.getClass().getSimpleName() : m);
            }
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
                String r;
                if (rel == null || rel.isEmpty()) {
                    r = Snapshot.rollbackAll(new File(ws), id);
                    // 整任务回滚后 active 失效，清掉避免继续往该快照捕获
                    if (id != null && id.equals(activeSnapId)) clearActiveSnapshot();
                    return r;
                }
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
            try {
                // clean 跳过当前 active 快照：它可能不在最近 keep 个里，
                // 删了它本任务就失去回滚。手动删旧的，保留最近 keep 个 + active。
                String list = Snapshot.list(new File(ws));
                java.util.List<String> ids = new ArrayList<String>();
                if (!list.isEmpty()) for (String line : list.split("\n")) {
                    String id = line.split("\t", -1)[0].trim();
                    if (!id.isEmpty()) ids.add(id);
                }
                java.util.Collections.sort(ids);
                int k = Math.max(0, keep);
                java.util.Set<String> keepSet = new java.util.HashSet<String>();
                for (int i = Math.max(0, ids.size() - k); i < ids.size(); i++)
                    keepSet.add(ids.get(i));
                boolean skippedActive = false;
                if (!activeSnapId.isEmpty() && ws != null
                        && new File(ws).getCanonicalPath().equals(
                                new File(activeSnapWs).getCanonicalPath())
                        && ids.contains(activeSnapId) && !keepSet.contains(activeSnapId)) {
                    keepSet.add(activeSnapId);
                    skippedActive = true;
                }
                int removed = 0;
                long freed = 0;
                File snapRoot = new File(ws, ".snapshots");
                for (String id : ids) {
                    if (keepSet.contains(id)) continue;
                    if (!id.matches("[A-Za-z0-9._-]+") || id.contains("..")) continue;
                    File d = new File(snapRoot, id);
                    long sz = dirSize(d);
                    if (deleteRec(d)) { removed++; freed += sz; }
                }
                File[] snapDirs = snapRoot.listFiles();
                if (snapDirs != null) for (File d : snapDirs) {
                    if (!d.isDirectory() || ids.contains(d.getName())) continue;
                    if (d.getName().equals(activeSnapId)) continue;
                    if (!d.getName().matches("[A-Za-z0-9._-]+")) continue;
                    long sz = dirSize(d);
                    if (deleteRec(d)) { removed++; freed += sz; }
                }
                return "OK freed=" + freed + " removed=" + removed
                        + " kept=" + (ids.size() - removed)
                        + (skippedActive ? "（已跳过当前任务快照 " + activeSnapId + "）" : "");
            } catch (Exception e) { return "ERROR: " + e.getMessage(); }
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
            return packInternal(wsPath, outputName, newName, newCode,
                    ksPath, ksPass, alias, keyPass, false);
        }



        @JavascriptInterface
        public String mergeSplits(String ws) {
            try {
                checkInterrupted();
                File splits = new File(ws, "_splits");
                if (!splits.isDirectory()) return "ERROR: 无 _splits 目录（不是 split 应用或未分目录解包）";
                if (new File(splits, ".merged").exists())
                    return "OK 已合并过（_splits/.merged 标记存在），未重复合并。如需重合并先删该标记。";
                // 合并前整区捕获一次，冲突覆盖/新增都可回滚；失败不合并
                captureChecked(new File(ws).getAbsolutePath());
                int[] counts = new int[3]; // copied, libOverwritten, conflicts
                StringBuilder conflictList = new StringBuilder();
                File[] dirs = splits.listFiles();
                if (dirs != null) {
                    java.util.Arrays.sort(dirs);
                    for (File d : dirs) {
                        if (!d.isDirectory()) continue;
                        mergeDir(d, new File(ws), "", d.getName(), counts, conflictList);
                    }
                }
                // 清 Manifest split 属性：Axml.Edit 若提供 clear/remove split 字段则用，
                // 否则明确报告未清（不假装完整合并）。
                String splitAttrNote;
                File mf = new File(ws, "AndroidManifest.xml");
                boolean cleared = false;
                try {
                    Axml.Edit ed = new Axml.Edit();
                    for (java.lang.reflect.Field fld : ed.getClass().getFields()) {
                        String fn = fld.getName().toLowerCase();
                        if (fn.contains("split")
                                && (fn.contains("clear") || fn.contains("remove"))) {
                            if (fld.getType() == boolean.class) { fld.setBoolean(ed, true); cleared = true; }
                            else if (fld.getType() == Boolean.class) { fld.set(ed, Boolean.TRUE); cleared = true; }
                        }
                    }
                    if (cleared) {
                        byte[] out = Axml.edit(
                                java.nio.file.Files.readAllBytes(mf.toPath()), ed);
                        File tmpMf = new File(mf.getParentFile(),
                                "AndroidManifest.xml.tmp-" + System.nanoTime());
                        FileOutputStream fos = new FileOutputStream(tmpMf);
                        fos.write(out); fos.close();
                        if (!tmpMf.renameTo(mf)) {
                            FileOutputStream d = new FileOutputStream(mf);
                            d.write(out); d.close(); tmpMf.delete();
                        }
                    }
                } catch (Exception e) {
                    cleared = false;
                    splitAttrNote = "Manifest split 属性清理失败: " + e.getMessage();
                    // fallthrough to note below
                    return finishMerge(ws, splits, counts, conflictList, splitAttrNote);
                }
                splitAttrNote = cleared
                        ? "Manifest split 属性已清除。"
                        : "Manifest 的 split 相关属性未自动清除（Axml 尚无此能力），合并包安装若报错需手动检查；此为实验性合并。";
                return finishMerge(ws, splits, counts, conflictList, splitAttrNote);
            } catch (InterruptedException e) { return "ERROR: 已取消"; }
            catch (Exception e) { return "ERROR: " + e.getMessage(); }
        }
        private String finishMerge(String ws, File splits, int[] counts,
                                   StringBuilder conflictList, String splitAttrNote) {
            String report = "OK 已合并 split 文件 " + counts[0] + " 个到工作区"
                    + "（lib 覆盖 " + counts[1] + " 个，冲突跳过 " + counts[2] + " 个）。\n"
                    + splitAttrNote
                    + (counts[2] > 0
                        ? "\n冲突（保留 base 版本，dex/arsc/res 冲突可能导致资源 id 不一致）：\n"
                            + conflictList
                        : "\n无文件冲突。");
            try {
                FileOutputStream fos = new FileOutputStream(new File(splits, ".merged"));
                fos.write(report.getBytes("UTF-8")); fos.close();
                report += "\n已写 _splits/.merged 标记，打包不再提示未合并；_splits 保留备查（不打入包）。";
            } catch (Exception e) {
                report += "\n警告：.merged 标记写入失败: " + e.getMessage();
            }
            return report;
        }


        private void mergeDir(File src, File dstRoot, String relPrefix,
                              String splitName, int[] counts,
                              StringBuilder conflictList) throws Exception {
            checkInterrupted();
            File[] fs = src.listFiles();
            if (fs == null) return;
            java.util.Arrays.sort(fs);
            for (File f : fs) {
                checkInterrupted();
                String rel = relPrefix.isEmpty() ? f.getName()
                        : relPrefix + "/" + f.getName();
                if (rel.equals("AndroidManifest.xml") || rel.equals(".opened")) continue;
                File dst = new File(dstRoot, rel);
                if (f.isDirectory()) {
                    dst.mkdirs();
                    mergeDir(f, dstRoot, rel, splitName, counts, conflictList);
                } else if (!dst.exists()) {
                    dst.getParentFile().mkdirs();
                    copyRec(f, dst);
                    counts[0]++;
                } else if (rel.startsWith("lib/") && rel.endsWith(".so")) {
                    copyRec(f, dst);
                    counts[0]++; counts[1]++;
                } else {
                    counts[2]++;
                    if (counts[2] <= 50)
                        conflictList.append("  ").append(splitName).append(": ")
                                .append(rel).append('\n');
                }
            }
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
                o.put("truncated", hits.length() >= 200);
                return o.toString();
            } catch (Exception e) { return "ERROR: " + e.getMessage(); }
        }
        private void searchDirEx(File dir, String kw, java.util.regex.Pattern pat,
                                 java.util.Set<String> extSet, JSONArray hits) throws Exception {
            checkInterrupted();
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
                        String lt = lines[i].trim();
                        if (lt.length() > 500) lt = lt.substring(0, 500) + "…";
                        hits.put(f.getAbsolutePath() + ":" + (i + 1) + "  " + lt);
                        if (hits.length() >= 200) return;
                    }
                }
            }
        }

        // logcat 实时 tail：同步启停、代次防旧线程回调、定时 flush、
        // 起始时间只看新日志、pid 变化自动重连、onDestroy 清理（shutdown）。
        private final Object logTailLock = new Object();
        private Process logTailProc = null;
        private int logTailGen = 0;
        private StringBuilder logTailBatch = new StringBuilder();

        private void flushLogBatch() {
            String text;
            synchronized (logTailLock) {
                if (logTailBatch.length() == 0) return;
                text = logTailBatch.toString();
                logTailBatch.setLength(0);
            }
            jsCallback("window.__logLine && window.__logLine("
                    + JSONObject.quote(text) + ")");
        }

        @JavascriptInterface
        public void startLogTail(final String pkg) {
            final int myGen;
            synchronized (logTailLock) {
                logTailGen++;
                myGen = logTailGen;
                if (logTailProc != null) {
                    killProcessTree(logTailProc);
                    logTailProc = null;
                }
                logTailBatch.setLength(0);
            }
            new Thread(new Runnable() {
                public void run() {
                    String curPid = "";
                    boolean triedTimeFilter = false;
                    boolean retriedShortExit = false;
                    while (true) {
                        synchronized (logTailLock) {
                            if (logTailGen != myGen) return;
                        }
                        Process proc = null;
                        try {
                            String pid = pidOf(pkg == null ? "" : pkg);
                            curPid = pid;
                            String ts = new java.text.SimpleDateFormat(
                                    "yyyy-MM-dd HH:mm:ss.SSS", java.util.Locale.US)
                                    .format(new java.util.Date(
                                            System.currentTimeMillis() - 1000));
                            String cmd = "logcat -v time"
                                    + (triedTimeFilter ? " -t 200"
                                            : " -T '" + ts + "'")
                                    + (pid.isEmpty() ? "" : " --pid=" + pid);
                            triedTimeFilter = true;
                            String su = findSu();
                            proc = Runtime.getRuntime().exec(wrapSetsid(su != null
                                    ? new String[]{su, "-c", cmd}
                                    : new String[]{"sh", "-c", cmd}));
                            synchronized (logTailLock) {
                                if (logTailGen != myGen) {
                                    killProcessTree(proc);
                                    return;
                                }
                                logTailProc = proc;
                            }
                            long procStart = System.currentTimeMillis();
                            long lastFlush = System.currentTimeMillis();
                            long lastPidCheck = System.currentTimeMillis();
                            InputStream in = proc.getInputStream();
                            java.io.ByteArrayOutputStream lineBuf =
                                    new java.io.ByteArrayOutputStream();
                            byte[] buf = new byte[8192];
                            boolean reconnect = false;
                            while (true) {
                                synchronized (logTailLock) {
                                    if (logTailGen != myGen) break;
                                }
                                int avail = 0;
                                try { avail = in.available(); } catch (Exception e) { break; }
                                if (avail > 0) {
                                    int n = in.read(buf, 0, Math.min(buf.length, avail));
                                    if (n < 0) break;
                                    for (int k = 0; k < n; k++) {
                                        if (buf[k] == '\n') {
                                            String line = new String(
                                                    lineBuf.toByteArray(), "UTF-8");
                                            lineBuf.reset();
                                            if (pkg == null || pkg.isEmpty()
                                                    || line.contains(pkg)
                                                    || line.contains("FATAL")
                                                    || line.contains("AndroidRuntime")) {
                                                synchronized (logTailLock) {
                                                    logTailBatch.append(line).append('\n');
                                                    if (logTailBatch.length() > 200000)
                                                        logTailBatch.delete(0,
                                                                logTailBatch.length() - 200000);
                                                }
                                            }
                                        } else if (lineBuf.size() < 65536) {
                                            lineBuf.write(buf[k]);
                                        }
                                    }
                                } else {
                                    if (!proc.isAlive()) break;
                                    Thread.sleep(100);
                                }
                                long now = System.currentTimeMillis();
                                if (now - lastFlush > 800) {
                                    flushLogBatch();
                                    lastFlush = now;
                                }
                                // pid 变化（应用重启）重连到新 pid
                                if (pkg != null && !pkg.isEmpty()
                                        && now - lastPidCheck > 3000) {
                                    lastPidCheck = now;
                                    String newPid = pidOf(pkg);
                                    if (!newPid.isEmpty() && !newPid.equals(curPid)) {
                                        synchronized (logTailLock) {
                                            logTailBatch.append("[logcat] pid 变化 ")
                                                    .append(curPid).append(" -> ")
                                                    .append(newPid).append("，重连\n");
                                        }
                                        flushLogBatch();
                                        reconnect = true;
                                        break;
                                    }
                                }
                            }
                            flushLogBatch();
                            synchronized (logTailLock) {
                                if (logTailProc == proc) logTailProc = null;
                                if (logTailGen != myGen) { killProcessTree(proc); return; }
                            }
                            killProcessTree(proc);
                            if (reconnect) continue;
                            // 进程自然退出：短命退出多半 -T 不支持，已用 -t 重试过则停
                            if (System.currentTimeMillis() - procStart < 2000
                                    && !retriedShortExit) {
                                // -T 可能不支持：下一轮用 -t 200 只重试一轮，防死循环
                                retriedShortExit = true;
                                continue;
                            }
                            return;
                        } catch (Exception e) {
                            if (proc != null) killProcessTree(proc);
                            synchronized (logTailLock) {
                                if (logTailProc == proc) logTailProc = null;
                                if (logTailGen != myGen) return;
                            }
                            return;
                        }
                    }
                }
            }).start();
        }
        @JavascriptInterface
        public void stopLogTail() {
            synchronized (logTailLock) {
                logTailGen++;
                if (logTailProc != null) {
                    killProcessTree(logTailProc);
                    logTailProc = null;
                }
            }
            flushLogBatch();
        }

        @JavascriptInterface
        public String renameProject(String path, String newName) {
            try {
                String safe = newName.replaceAll("[^A-Za-z0-9_.-]", "_");
                if (safe.isEmpty() || safe.contains("..")) return "ERROR: 名称不合法";
                File src = new File(path);
                File dst = new File(src.getParentFile(), safe);
                if (dst.exists()) return "ERROR: 已存在同名工作区";
                if (!src.renameTo(dst)) return "ERROR: 重命名失败";
                if (src.getAbsolutePath().equals(activeSnapWs))
                    activeSnapWs = dst.getAbsolutePath();
                return "OK " + dst.getAbsolutePath();
            } catch (Exception e) { return "ERROR: " + e.getMessage(); }
        }
        @JavascriptInterface
        public String deleteProject(String path) {
            try {
                File f = new File(path);
                if (!f.getParentFile().equals(workspaceRoot()))
                    return "ERROR: 只能删工作区目录";
                boolean ok = deleteRec(f);
                if (ok && f.getAbsolutePath().equals(activeSnapWs))
                    clearActiveSnapshot();
                return ok ? "OK 已删除" : "ERROR: 删除失败";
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
                    final String js = "window.__aiCallback && window.__aiCallback("
                            + JSONObject.quote(id) + "," + ok + "," + status + ","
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

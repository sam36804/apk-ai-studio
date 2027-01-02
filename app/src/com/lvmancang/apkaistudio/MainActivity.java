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
import android.webkit.ValueCallback;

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

public class MainActivity extends ActivityProcessBase {
    /** 10.0.0 Skill 导入文件选择回调：WebView 无 onShowFileChooser 时
     *  HTML input[type=file] 点击无反应（真机 bug）。单选，取消回 null。 */
    private ValueCallback<Uri[]> fileChooserCallback;
    static final int REQ_FILE_CHOOSER = 1004;
    static volatile XposedService xposedService;
    static boolean xposedListenerRegistered=false;
    /** 当前 Activity 弱引用（v5.0.1）：Xposed 监听器只注册一次，
     *  旧匿名监听器捕获首个 MainActivity.this 被框架静态持有，
     *  Activity 重建后旧实例（含 WebView/Bridge/dex 索引缓存）
     *  永不释放——真机 SESSION START 堆基线 477MB/512MB 且
     *  onTrimMemory 清不掉（清的是新实例的空缓存）与此吻合。 */
    static volatile java.lang.ref.WeakReference<MainActivity>
            currentActivity;
    static int activitySeq;
    WebView webView;
    Bridge bridge;
    volatile boolean pageReady = false;
    final java.util.List<String> pendingJs =
            new java.util.ArrayList<String>();
    /** JS 回调 FIFO 队列：所有回调（桥/流式/分享）统一排队按入队序
     *  在 UI 线程发出。旧实现直接 runOnUiThread：UI 线程调用会
     *  立即执行、越过后台线程已 post 的回调，流式 chunk/终结
     *  回调可能乱序；页面未就绪时桥回调还会直接丢失。 */
    final java.util.ArrayDeque<String> jsQueue =
            new java.util.ArrayDeque<String>();
    boolean jsDrainScheduled = false;
    long jsQueueChars = 0;
    /** JS 回调队列封顶（v5.0.1）：页面未就绪/UI 卡住时回调字符串
     *  无上限堆积也是 retained 堆来源。超限先丢最旧的非终结回调
     *  （toast/日志可丢）。桥回调、模型请求回调与流式数据绝不丢：
     *  丢终结回调任务永远等不到结果，丢数据块会静默损坏回答；
     *  流式总量另由 AiHttpEngine 封顶。 */
    static final int JS_QUEUE_MAX = 1000;
    static final long JS_QUEUE_MAX_CHARS = 8L * 1024 * 1024;
    void trimJsQueueLocked() {
        while (jsQueue.size() > JS_QUEUE_MAX
                || jsQueueChars > JS_QUEUE_MAX_CHARS) {
            String drop = null;
            for (String q : jsQueue) {
                if (!q.startsWith("window.__bridgeCallback")
                        && !q.startsWith("window.__ai")) {
                    drop = q; break;
                }
            }
            if (drop == null) return;
            jsQueue.remove(drop);
            jsQueueChars -= drop.length();
        }
    }

    void queueJs(final String js) {
        synchronized (jsQueue) {
            jsQueue.add(js);
            jsQueueChars += js.length();
            trimJsQueueLocked();
            if (jsDrainScheduled) return;
            jsDrainScheduled = true;
        }
        runOnUiThread(new Runnable() {
            public void run() { drainJsQueue(); }
        });
    }

    void drainJsQueue() {
        int drained = 0;
        while (true) {
            // 节流：前台单帧最多投递 20 条防高频重绘；后台无帧可等，
            // 一次投递 500 条且用 Handler 调度——旧版 View.postDelayed
            // 绑 View 帧/可见性，切后台后队列余下回调迟迟不投递，
            // 流式/工具回调卡住表现为任务中断（v4.4.30 后台保活）。
            if (++drained > (flightForeground ? 20 : 500)) {
                synchronized (jsQueue) {
                    if (jsQueue.isEmpty()) { jsDrainScheduled = false; return; }
                }
                new android.os.Handler(android.os.Looper.getMainLooper())
                        .postDelayed(new Runnable() {
                            public void run() { drainJsQueue(); }
                        }, flightForeground ? 16 : 0);
                return;
            }
            String js;
            synchronized (jsQueue) {
                js = jsQueue.poll();
                if (js != null) jsQueueChars -= js.length();
                if (js == null) {
                    jsDrainScheduled = false;
                    return;
                }
            }
            if (pageReady && webView != null) {
                webView.evaluateJavascript(js, null);
            } else {
                synchronized (pendingJs) { pendingJs.add(js); }
            }
        }
    }

    void registerXposedService(){
        synchronized(MainActivity.class){
            if(xposedListenerRegistered)return;
            xposedListenerRegistered=true;
        }
        try{
            XposedServiceHelper.registerListener(
                new XposedServiceHelper.OnServiceListener(){
                    public void onServiceBind(XposedService service){
                        xposedService=service;
                        java.lang.ref.WeakReference<MainActivity> ref =
                                currentActivity;
                        MainActivity act = ref == null ? null : ref.get();
                        if (act == null) return;
                        act.queueJs("window.checkLspScope&&checkLspScope()");
                        // 服务后到：按序号取新补同步（不拿旧盖新）
                        try{
                            String file=PluginConfigProvider
                                .readConfigForHook(act);
                            String remote=readRemotePluginPrefs();
                            String best=PluginConfig.chooseConfig(
                                    remote,file,file!=null);
                            if(best!=null)syncRemotePluginPrefs(best);
                        }catch(Exception ignored){}
                    }
                    public void onServiceDied(XposedService service){
                        if(xposedService==service)xposedService=null;
                        java.lang.ref.WeakReference<MainActivity> ref =
                                currentActivity;
                        MainActivity act = ref == null ? null : ref.get();
                        if (act != null)
                            act.queueJs("window.checkLspScope&&checkLspScope()");
                    }
                });
        }catch(Throwable ignored){}
    }
    static String readRemotePluginPrefs(){
        XposedService svc=xposedService;
        if(svc==null)return null;
        try{
            android.content.SharedPreferences sp=
                svc.getRemotePreferences(PluginConfig.PREFS_NAME);
            if(sp==null||!sp.contains(PluginConfig.PREFS_KEY))return null;
            return sp.getString(PluginConfig.PREFS_KEY,null);
        }catch(Throwable t){ return null; }
    }
    /** RemotePreferences 写入+回读校验，重试 3 次（v3.9.1）。 */
    static boolean syncRemotePluginPrefs(String text){
        XposedService svc=xposedService;
        if(svc==null)return false;
        for(int i=0;i<3;i++){
            try{
                android.content.SharedPreferences sp=
                    svc.getRemotePreferences(PluginConfig.PREFS_NAME);
                if(sp.edit().putString(PluginConfig.PREFS_KEY,text).commit()
                        &&text.equals(sp.getString(
                                PluginConfig.PREFS_KEY,null)))
                    return true;
            }catch(Throwable t){ /* 重试 */ }
            try{ Thread.sleep(120L*(i+1)); }
            catch(InterruptedException e){
                Thread.currentThread().interrupt(); return false;
            }
        }
        return false;
    }

    // ---- 闪退飞行记录（v4.4.25）：持续落盘，崩溃/OOM/被杀后可导出 ----
    FlightRecorder flight;
    String flightPrevAbnormal;
    String flightExitInfo = "";
    int flightLastExitReason = -1;
    long flightLastExitTsMs = 0L;
    volatile boolean flightRunning;
    volatile long mainBeatMs;
    volatile boolean flightForeground = true;
    boolean flightRendererRestarting;
    static boolean flightHookInstalled;
    /** 当前会话记录器（静态）：崩溃钩子只装一次，渲染重启换新
     *  Activity/新会话后钩子必须写新记录器，旧闭包捕获旧实例
     *  已关闭会把重启后的 CRASH 写丢（v4.4.26 P2）。 */
    static volatile FlightRecorder flightActive;

    static void flightLogStatic(String cat, String msg) {
        try {
            FlightRecorder f = flightActive;
            if (f != null) f.logSync(cat, msg);
        } catch (Throwable ignored) {}
    }

    void flightLog(String cat, String msg) {
        try { if (flight != null) flight.log(cat, msg); }
        catch (Throwable ignored) {}
    }
    void flightLogSync(String cat, String msg) {
        try { if (flight != null) flight.logSync(cat, msg); }
        catch (Throwable ignored) {}
    }
    String memLine() {
        Runtime rt = Runtime.getRuntime();
        long used = rt.totalMemory() - rt.freeMemory();
        return "堆已用" + (used / 1048576) + "MB/上限"
                + (rt.maxMemory() / 1048576) + "MB native已用"
                + (android.os.Debug.getNativeHeapAllocatedSize() / 1048576)
                + "MB 线程" + Thread.activeCount()
                + (flightForeground ? " 前台" : " 后台");
    }

    /** 系统记录的历次进程退出原因（API 30+）：OOM/崩溃/ANR 被杀时
     *  应用自己没机会写日志，这是最可靠的事后证据。 */
    String collectExitInfo() {
        if (android.os.Build.VERSION.SDK_INT < 30) return "";
        try {
            android.app.ActivityManager am = (android.app.ActivityManager)
                    getSystemService(ACTIVITY_SERVICE);
            java.util.List<android.app.ApplicationExitInfo> list =
                    am.getHistoricalProcessExitReasons(getPackageName(), 0, 5);
            if (list == null || list.isEmpty()) return "";
            StringBuilder sb = new StringBuilder();
            java.text.SimpleDateFormat fmt = new java.text.SimpleDateFormat(
                    "yyyy-MM-dd HH:mm:ss", java.util.Locale.US);
            boolean firstExit = true;
            for (android.app.ApplicationExitInfo e : list) {
                if (firstExit) {
                    firstExit = false;
                    flightLastExitReason = e.getReason();
                    flightLastExitTsMs = e.getTimestamp();
                }
                sb.append(fmt.format(new java.util.Date(e.getTimestamp())))
                  .append(' ').append(FlightRecorder.exitReasonName(e.getReason()))
                  .append(" status=").append(e.getStatus())
                  .append(" pss=").append(e.getPss() / 1024).append("MB")
                  .append(" rss=").append(e.getRss() / 1024).append("MB")
                  .append(" importance=").append(e.getImportance());
                String d = e.getDescription();
                if (d != null && !d.isEmpty()) sb.append(' ').append(d);
                sb.append('\n');
            }
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    void initFlight() {
        try {
            File dir = new File(getFilesDir(), "flight");
            String sid = new java.text.SimpleDateFormat(
                    "yyyyMMdd-HHmmss", java.util.Locale.US)
                    .format(new java.util.Date())
                    + "-p" + android.os.Process.myPid();
            flightExitInfo = collectExitInfo();
            flightPrevAbnormal = FlightRecorder.previousAbnormal(dir, sid,
                    flightLastExitReason, flightLastExitTsMs);
            flight = new FlightRecorder(dir, sid);
            if (!flight.open()) { flight = null; return; }
            flightActive = flight;
            // SESSION 标注进程/实例基线（v5.0.1）：initFlight 在
            // onCreate 跑，同一进程 Activity 重建也会新开会话；
            // 进程存活时长+实例序号+堆基线可区分冷启动与旧实例
            // retained（基线高压=非冷启动，优先查旧实例/缓存未释放）。
            long procAgeMs = -1;
            try {
                procAgeMs = android.os.SystemClock.elapsedRealtime()
                        - android.os.Process.getStartElapsedRealtime();
            } catch (Throwable ignored) {}
            int seq;
            synchronized (MainActivity.class) { seq = ++activitySeq; }
            long used0 = MemoryGuard.usedHeap();
            long max0 = MemoryGuard.maxHeap();
            flightLogSync("SESSION", "START 工坊闪退记录 v10.0.0 设备="
                    + android.os.Build.MANUFACTURER + " "
                    + android.os.Build.MODEL + " 安卓"
                    + android.os.Build.VERSION.RELEASE + "(API"
                    + android.os.Build.VERSION.SDK_INT + ") pid="
                    + android.os.Process.myPid()
                    + " activitySeq=" + seq
                    + " processAgeMs=" + procAgeMs
                    + " heapBaseline=" + used0 + "/" + max0
                    + (MemoryGuard.heapPressure(used0, max0)
                        ? " 非冷启动高压基线(疑似旧实例/缓存retained)"
                        : " 冷启动基线")
                    + " " + memLine());
            if (flightPrevAbnormal != null)
                flightLogSync("SESSION", "ABNORMAL_PREV " + flightPrevAbnormal);
            if (!flightExitInfo.isEmpty())
                flightLogSync("EXITINFO", "系统历次退出原因:\n" + flightExitInfo);
            installFlightCrashHook();
            startFlightWatchdog();
        } catch (Throwable ignored) {
            // 记录器初始化失败绝不拖垮启动
        }
    }

    void installFlightCrashHook() {
        synchronized (MainActivity.class) {
            if (flightHookInstalled) return;
            flightHookInstalled = true;
        }
        final Thread.UncaughtExceptionHandler prev =
                Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(
                new Thread.UncaughtExceptionHandler() {
            public void uncaughtException(Thread t, Throwable e) {
                try {
                    // 写当前活动记录器（渲染重启后是新会话），不写
                    // 安装钩子时那个已关闭的旧 Activity 记录器
                    flightLogStatic("CRASH", "未捕获异常 线程=" + t.getName()
                            + "\n" + FlightRecorder.stackText(e, 40));
                } catch (Throwable ignored) {}
                if (prev != null) prev.uncaughtException(t, e);
                else {
                    android.os.Process.killProcess(
                            android.os.Process.myPid());
                    System.exit(10);
                }
            }
        });
    }

    /** 内存心跳 + 主线程 ANR 看门狗：大任务期间每 10 秒落一行内存，
     *  主线程卡死超 6 秒记录 ANR 疑似 + 主线程堆栈。 */
    void startFlightWatchdog() {
        flightRunning = true;
        mainBeatMs = System.currentTimeMillis();
        final android.os.Handler main = new android.os.Handler(
                android.os.Looper.getMainLooper());
        final Runnable beat = new Runnable() {
            public void run() {
                mainBeatMs = System.currentTimeMillis();
                if (flightRunning) main.postDelayed(this, 2000);
            }
        };
        main.post(beat);
        Thread th = new Thread(new Runnable() {
            public void run() {
                long lastMem = 0;
                boolean anrLogged = false;
                while (flightRunning) {
                    try { Thread.sleep(2000); }
                    catch (InterruptedException e) { return; }
                    // v4.4.27：看门狗自身 catch Throwable（含 OOM 时
                    // memLine/flightLog 分配失败），不因 OOM 二次崩
                    // 进程（14:22 事故 flight-watchdog 也 OOM）。
                    try {
                    long now = System.currentTimeMillis();
                    long lag = now - mainBeatMs;
                    if (lag > 6000 && !anrLogged) {
                        anrLogged = true;
                        StringBuilder sb = new StringBuilder();
                        sb.append("主线程无响应 ").append(lag)
                          .append("ms ").append(memLine()).append('\n');
                        try {
                            for (StackTraceElement el : android.os.Looper
                                    .getMainLooper().getThread()
                                    .getStackTrace())
                                sb.append("    at ").append(el).append('\n');
                        } catch (Throwable ignored) {}
                        flightLogSync("ANR", sb.toString());
                    } else if (lag <= 6000) {
                        anrLogged = false;
                    }
                    if (now - lastMem >= 10000) {
                        lastMem = now;
                        flightLog("MEM", memLine()
                                + (bridge != null
                                    ? " 在途操作=" + bridge.flightActiveOps()
                                      + " 最近=" + bridge.flightLastOp()
                                    : ""));
                    }
                    } catch (Throwable ignored) {
                        // 堆满时记录本身也会失败：吞掉本轮，下一轮
                        // （2 秒后）再试，不让看门狗线程死掉/崩进程
                    }
                }
            }
        }, "flight-watchdog");
        th.setDaemon(true);
        th.start();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        currentActivity =
                new java.lang.ref.WeakReference<MainActivity>(this);
        initFlight();
        registerXposedService();
        webView = new WebView(this);
        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(true);
        // S1：桥只服务本地 asset 页。禁止 file 页跨源读文件/通用访问，
        // 外部网页永不进带 AndroidBridge 的 WebView（见下方导航拦截）。
        s.setAllowFileAccessFromFileURLs(false);
        s.setAllowUniversalAccessFromFileURLs(false);
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view,
                    android.webkit.WebResourceRequest request) {
                return blockExternalNavigation(
                        request != null && request.getUrl() != null
                                ? request.getUrl().toString() : "");
            }
            @Override
            @SuppressWarnings("deprecation")
            public boolean shouldOverrideUrlLoading(WebView view,
                    String url) {
                return blockExternalNavigation(url);
            }
            /** S1：只允许本地 asset 页留在带桥 WebView；http/https
             *  转系统浏览器打开，其余 scheme（file/content/intent/
             *  javascript/data 等）一律拦截不导航。返回 true=已处理。 */
            private boolean blockExternalNavigation(String url) {
                String u = url == null ? "" : url.trim();
                if (u.startsWith("file:///android_asset/")
                        || "about:blank".equals(u)) return false;
                String low = u.toLowerCase(java.util.Locale.US);
                if (low.startsWith("https://") || low.startsWith("http://")) {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW,
                                Uri.parse(u)));
                    } catch (Exception ignored) {}
                }
                flightLogSync("NAV_BLOCK", "外部导航已拦截/转浏览器: "
                        + (u.length() > 160 ? u.substring(0, 160) : u));
                return true;
            }
            @Override
            public boolean onRenderProcessGone(WebView view,
                    android.webkit.RenderProcessGoneDetail detail) {
                // WebView 渲染进程崩溃/被杀：旧逻辑整 App 跟着闪退且无记录
                // 标记重启：onDestroy 不写正常退出标记，CRASH 不被误判正常
                flightRendererRestarting = true;
                flightLogSync("CRASH", "WebView渲染进程退出 didCrash="
                        + (detail != null && detail.didCrash())
                        + " " + memLine());
                try {
                    android.content.SharedPreferences sp =
                            getSharedPreferences("flight", MODE_PRIVATE);
                    long now = System.currentTimeMillis();
                    long winStart = sp.getLong("renderer_win", 0);
                    int cnt = sp.getInt("renderer_cnt", 0);
                    if (now - winStart > 300000L) { winStart = now; cnt = 0; }
                    cnt++;
                    sp.edit().putLong("renderer_win", winStart)
                            .putInt("renderer_cnt", cnt).apply();
                    flightLogSync("CRASH", "WebView渲染重启计数 "
                            + cnt + "/3（5分钟窗口）");
                    if (cnt <= 3) {
                        Intent i = new Intent(MainActivity.this,
                                MainActivity.class);
                        i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP
                                | Intent.FLAG_ACTIVITY_NEW_TASK);
                        startActivity(i);
                        finish();
                        return true;
                    }
                } catch (Throwable ignored) {}
                return false;
            }
            @Override
            public void onPageFinished(WebView view, String url) {
                pageReady = true;
                java.util.List<String> todo;
                synchronized (pendingJs) {
                    todo = new java.util.ArrayList<String>(pendingJs);
                    pendingJs.clear();
                }
                for (String js : todo) view.evaluateJavascript(js, null);
                drainJsQueue();
            }
        });
        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView view,
                    ValueCallback<Uri[]> callback,
                    FileChooserParams params) {
                // 重复触发：先取消旧回调，防 input 永久卡死无响应
                if (fileChooserCallback != null)
                    fileChooserCallback.onReceiveValue(null);
                fileChooserCallback = callback;
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("*/*");
                // .md 在各文件管理器 MIME 不一（text/markdown/text/plain/
                // octet-stream），都放行，扩展名由 JS userSkillImport 再验
                intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                        "text/markdown", "text/x-markdown", "text/plain",
                        "application/octet-stream"});
                intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, false);
                try {
                    startActivityForResult(intent, REQ_FILE_CHOOSER);
                    return true;
                } catch (Throwable e) {
                    // 无可用文件管理器：回 null 让 input 复位，不卡死
                    fileChooserCallback = null;
                    callback.onReceiveValue(null);
                    return false;
                }
            }
        });
        recoverTransactions();
        bridge = new Bridge(this);
        webView.addJavascriptInterface(bridge, "AndroidBridge");
        setContentView(webView);
        webView.loadUrl("file:///android_asset/index.html");
        Intent startIntent = getIntent();
        if (startIntent != null && "com.lvmancang.apkaistudio.INSTALL_STATUS"
                .equals(startIntent.getAction())) {
            handleInstallStatus(startIntent);
            setIntent(new Intent(this, MainActivity.class));
        } else {
            handleShareIntent(startIntent);
        }
        // MCP 中转站远程接入：已启用且配置完整时开机自动轮询（v6.9.0）
        try { bridge.mcpRemoteAutoStart(); } catch (Throwable ignored) {}
    }


    @Override
    public void onBackPressed() { moveTaskToBack(true); }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        flightLogSync("MEM", "onTrimMemory level=" + level + " " + memLine());
        // 系统内存压力时先释放 dex 索引缓存（可重建），降 OOM 闪退概率；
        // 不清任务/快照，任务恢复记录在 localStorage 不受影响。
        try { if (bridge != null) bridge.trimMemory(); } catch (Throwable ignored) {}
    }
    @Override
    public void onLowMemory() {
        super.onLowMemory();
        flightLogSync("MEM", "onLowMemory " + memLine());
        try { if (bridge != null) bridge.trimMemory(); } catch (Throwable ignored) {}
    }
    @Override
    protected void onResume() {
        super.onResume();
        flightForeground = true;
        flightLog("SESSION", "前台");
    }
    @Override
    protected void onPause() {
        flightForeground = false;
        flightLog("SESSION", "后台 " + memLine());
        super.onPause();
    }
    @Override
    protected void onDestroy() {
        flightRunning = false;
        // Activity 销毁即释放大缓存/队列（v5.0.1）：旧版只在
        // onTrimMemory 清 dex 缓存，实例重建后旧缓存靠 GC 迟迟
        // 不回收（且曾被静态监听器强引用）。先清再关记录器，
        // 销毁行带堆数字便于下次对照基线。
        try { if (bridge != null) bridge.trimMemory(); }
        catch (Throwable ignored) {}
        synchronized (jsQueue) { jsQueue.clear(); jsQueueChars = 0; }
        synchronized (pendingJs) { pendingJs.clear(); }
        flightLogSync("SESSION", "DESTROY " + memLine());
        java.lang.ref.WeakReference<MainActivity> ref = currentActivity;
        if (ref != null && ref.get() == this) currentActivity = null;
        try {
            if (flight != null) {
                if (flightRendererRestarting)
                    flight.closeWithoutClean("渲染进程退出后重启");
                else flight.closeClean();
                if (flightActive == flight) flightActive = null;
            }
        } catch (Throwable ignored) {}
        if (fileChooserCallback != null) {
            fileChooserCallback.onReceiveValue(null);
            fileChooserCallback = null;
        }
        KeepAliveService.setWanted(false);
        try { stopService(new Intent(this, KeepAliveService.class)); } catch (Exception ignored) {}
        try { if (bridge != null) bridge.shutdown(); } catch (Exception ignored) {}
        try { if (webView != null) webView.destroy(); } catch (Exception ignored) {}
        super.onDestroy();
    }
    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent != null && "com.lvmancang.apkaistudio.INSTALL_STATUS"
                .equals(intent.getAction())) {
            handleInstallStatus(intent);
            setIntent(new Intent(this, MainActivity.class));
            return;
        }
        handleShareIntent(intent);
    }

    /** S2：记录本进程/持久化的待确认安装（commit 前写入），
     *  INSTALL_STATUS 只在待确认窗口内处理确认 Intent。 */
    void markInstallPending(String pkg) {
        try {
            getSharedPreferences("install_pending", MODE_PRIVATE).edit()
                    .putLong("ts", System.currentTimeMillis())
                    .putString("pkg", pkg == null ? "" : pkg).apply();
        } catch (Exception ignored) {}
    }
    boolean installPendingFresh() {
        try {
            long ts = getSharedPreferences("install_pending", MODE_PRIVATE)
                    .getLong("ts", 0);
            return ts > 0 && System.currentTimeMillis() - ts < 1800000L;
        } catch (Exception e) { return false; }
    }
    void clearInstallPending() {
        try {
            getSharedPreferences("install_pending", MODE_PRIVATE)
                    .edit().clear().apply();
        } catch (Exception ignored) {}
    }
    /** S2：确认 Intent 只允许指向系统包安装器组件。导出 Activity
     *  收到的 EXTRA_INTENT 若任意转发，等于借工坊身份启动任意
     *  （含未导出）组件——Intent 重定向。无组件/非安装器一律拒。 */
    boolean isSafeInstallConfirm(Intent confirm) {
        if (confirm == null || confirm.getComponent() == null)
            return false;
        return InstallController.isSafeInstallerPkg(
                confirm.getComponent().getPackageName());
    }

    void handleInstallStatus(Intent intent) {
        int status = intent.getIntExtra(
                android.content.pm.PackageInstaller.EXTRA_STATUS, -999);
        String msg = intent.getStringExtra(
                android.content.pm.PackageInstaller.EXTRA_STATUS_MESSAGE);
        if (status == android.content.pm.PackageInstaller
                .STATUS_PENDING_USER_ACTION) {
            Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (!installPendingFresh() || !isSafeInstallConfirm(confirm)) {
                flightLogSync("INSTALL_BLOCK",
                        "安装确认 Intent 已拦截（无待确认安装或目标非"
                        + "系统包安装器）");
                queueJs("window.__updateInstallResult && "
                        + "window.__updateInstallResult("
                        + JSONObject.quote("ERROR: 安装确认已被拦截"
                            + "（来源或目标不合法），未启动任何组件")
                        + ")");
                return;
            }
            if (confirm != null) {
                try { startActivity(confirm); } catch (Exception e) {
                    queueJs("window.__updateInstallResult && "
                        + "window.__updateInstallResult("
                        + JSONObject.quote("ERROR: 调起安装确认失败: "
                            + e.getMessage()) + ")");
                }
                return;
            }
        }
        clearInstallPending();
        String forPkg = intent.getStringExtra("apkai_pkg");
        boolean generic = forPkg != null && !forPkg.isEmpty()
                && !forPkg.equals(getPackageName());
        String r;
        if (status == android.content.pm.PackageInstaller.STATUS_SUCCESS)
            r = generic
                    ? "OK Session 安装成功 " + forPkg
                            + "（启动探活未做，请手动启动验证）"
                    : "OK 安装成功，重启工坊即是新版";
        else if (status == android.content.pm.PackageInstaller.STATUS_FAILURE_ABORTED)
            r = "ERROR: 安装已取消，更新包还在，可再次安装";
        else if (status == android.content.pm.PackageInstaller.STATUS_FAILURE_CONFLICT
                || status == android.content.pm.PackageInstaller.STATUS_FAILURE_INCOMPATIBLE)
            r = "ERROR_SIGNATURE: 签名不一致无法覆盖安装。先备份工坊数据，"
                + "卸载旧版，再到 GitHub Releases 下载正式包安装（卸载会清空数据）";
        else if (status == android.content.pm.PackageInstaller.STATUS_FAILURE_STORAGE)
            r = "ERROR: 存储空间不足，清理后可再次安装（更新包还在）";
        else
            r = "ERROR: 安装未完成（status=" + status + "）"
                + (msg == null ? "" : "：" + msg);
        queueJs("window.__updateInstallResult && window.__updateInstallResult("
                + JSONObject.quote(r) + ");"
                + "window.__installResult && window.__installResult("
                + JSONObject.quote(r) + ")");
    }

    // 分享/打开 APK：复制导入、校验、回调页面设为分析目标
    void handleShareIntent(Intent intent) {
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
                int ok = 0, failed = 0;
                String lastErr = "";
                for (Uri uri : uris) {
                    String r = importApkUri(uri);
                    if (r.startsWith("ERROR")) { failed++; lastErr = r; }
                    else { ok++; if (first == null) first = r; }
                }
                // 多文件部分失败不吞：成功数后附失败数与最后错误，
                // 前端可据此提示（第5行起为失败明细）
                String result = first != null
                        ? first + "\n" + ok
                            + (failed > 0
                                ? "\nPARTIAL 另有 " + failed
                                    + " 个导入失败：" + lastErr
                                : "")
                        : (lastErr.isEmpty() ? "ERROR: 导入失败" : lastErr);
                queueJs("window.__shareCallback && window.__shareCallback("
                        + JSONObject.quote(result) + ")");
            }
        }).start();
    }

    String sanitizeName(String name) { return WorkspaceController.sanitizeName(name); }

    // 流式复制 content/file Uri 到 import 目录并校验确为 APK
    // 返回 路径\\n包名\\n文件名 或 ERROR: ...
    String importApkUri(Uri uri) {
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
            PackageInfo pi = getPackageManager()
                    .getPackageArchiveInfo(out.getAbsolutePath(), 0);
            if (pi == null || pi.packageName == null) {
                out.delete();
                return "ERROR: 系统无法解析该 APK（读不到包名），未导入（"
                        + name + "）";
            }
            return out.getAbsolutePath() + "\n" + pi.packageName
                    + "\n" + name;
        } catch (Exception e) {
            if (out != null) out.delete();
            return "ERROR: 导入失败：" + e.getMessage();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_FILE_CHOOSER) {
            ValueCallback<Uri[]> cb = fileChooserCallback;
            fileChooserCallback = null;
            if (cb != null) {
                // 取消/无选择 parseResult 返回 null，input 复位可再点
                Uri[] result = WebChromeClient.FileChooserParams
                        .parseResult(resultCode, data);
                cb.onReceiveValue(result);
            }
            return;
        }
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
}

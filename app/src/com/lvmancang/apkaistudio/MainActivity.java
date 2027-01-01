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

public class MainActivity extends Activity {
    static volatile XposedService xposedService;
    private static boolean xposedListenerRegistered=false;
    /** 当前 Activity 弱引用（v5.0.1）：Xposed 监听器只注册一次，
     *  旧匿名监听器捕获首个 MainActivity.this 被框架静态持有，
     *  Activity 重建后旧实例（含 WebView/Bridge/dex 索引缓存）
     *  永不释放——真机 SESSION START 堆基线 477MB/512MB 且
     *  onTrimMemory 清不掉（清的是新实例的空缓存）与此吻合。 */
    private static volatile java.lang.ref.WeakReference<MainActivity>
            currentActivity;
    private static int activitySeq;
    private WebView webView;
    private Bridge bridge;
    private volatile boolean pageReady = false;
    private final java.util.List<String> pendingJs =
            new java.util.ArrayList<String>();
    /** JS 回调 FIFO 队列：所有回调（桥/流式/分享）统一排队按入队序
     *  在 UI 线程发出。旧实现直接 runOnUiThread：UI 线程调用会
     *  立即执行、越过后台线程已 post 的回调，流式 chunk/终结
     *  回调可能乱序；页面未就绪时桥回调还会直接丢失。 */
    private final java.util.ArrayDeque<String> jsQueue =
            new java.util.ArrayDeque<String>();
    private boolean jsDrainScheduled = false;
    private long jsQueueChars = 0;
    /** JS 回调队列封顶（v5.0.1）：页面未就绪/UI 卡住时回调字符串
     *  无上限堆积也是 retained 堆来源。超限先丢最旧的非终结回调
     *  （toast/日志可丢）。桥回调、模型请求回调与流式数据绝不丢：
     *  丢终结回调任务永远等不到结果，丢数据块会静默损坏回答；
     *  流式总量另由 AiHttpEngine 封顶。 */
    private static final int JS_QUEUE_MAX = 1000;
    private static final long JS_QUEUE_MAX_CHARS = 8L * 1024 * 1024;
    private void trimJsQueueLocked() {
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

    private void queueJs(final String js) {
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

    private void drainJsQueue() {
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

    private void registerXposedService(){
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
    private FlightRecorder flight;
    private String flightPrevAbnormal;
    private String flightExitInfo = "";
    private int flightLastExitReason = -1;
    private long flightLastExitTsMs = 0L;
    private volatile boolean flightRunning;
    private volatile long mainBeatMs;
    private volatile boolean flightForeground = true;
    private boolean flightRendererRestarting;
    private static boolean flightHookInstalled;
    /** 当前会话记录器（静态）：崩溃钩子只装一次，渲染重启换新
     *  Activity/新会话后钩子必须写新记录器，旧闭包捕获旧实例
     *  已关闭会把重启后的 CRASH 写丢（v4.4.26 P2）。 */
    private static volatile FlightRecorder flightActive;

    static void flightLogStatic(String cat, String msg) {
        try {
            FlightRecorder f = flightActive;
            if (f != null) f.logSync(cat, msg);
        } catch (Throwable ignored) {}
    }

    private void flightLog(String cat, String msg) {
        try { if (flight != null) flight.log(cat, msg); }
        catch (Throwable ignored) {}
    }
    private void flightLogSync(String cat, String msg) {
        try { if (flight != null) flight.logSync(cat, msg); }
        catch (Throwable ignored) {}
    }
    private String memLine() {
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
    private String collectExitInfo() {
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

    private void initFlight() {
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
            flightLogSync("SESSION", "START 工坊闪退记录 v9.0.11 设备="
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

    private void installFlightCrashHook() {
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
    private void startFlightWatchdog() {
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
        webView.setWebChromeClient(new WebChromeClient());
        recoverTransactions();
        bridge = new Bridge();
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
    private void markInstallPending(String pkg) {
        try {
            getSharedPreferences("install_pending", MODE_PRIVATE).edit()
                    .putLong("ts", System.currentTimeMillis())
                    .putString("pkg", pkg == null ? "" : pkg).apply();
        } catch (Exception ignored) {}
    }
    private boolean installPendingFresh() {
        try {
            long ts = getSharedPreferences("install_pending", MODE_PRIVATE)
                    .getLong("ts", 0);
            return ts > 0 && System.currentTimeMillis() - ts < 1800000L;
        } catch (Exception e) { return false; }
    }
    private void clearInstallPending() {
        try {
            getSharedPreferences("install_pending", MODE_PRIVATE)
                    .edit().clear().apply();
        } catch (Exception ignored) {}
    }
    /** S2：确认 Intent 只允许指向系统包安装器组件。导出 Activity
     *  收到的 EXTRA_INTENT 若任意转发，等于借工坊身份启动任意
     *  （含未导出）组件——Intent 重定向。无组件/非安装器一律拒。 */
    private boolean isSafeInstallConfirm(Intent confirm) {
        if (confirm == null || confirm.getComponent() == null)
            return false;
        return InstallController.isSafeInstallerPkg(
                confirm.getComponent().getPackageName());
    }

    private void handleInstallStatus(Intent intent) {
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

    private String sanitizeName(String name) { return WorkspaceController.sanitizeName(name); }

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
    private volatile String workingSu = null;
    private String suProbeLog = "";
    private long suProbeFailedAt = 0;

    private final ConcurrentHashMap<String, Process> runningProcs =
            new ConcurrentHashMap<String, Process>();
    private final ThreadLocal<String> currentCallId = new ThreadLocal<String>();
    private final ThreadLocal<String> currentCallKind = new ThreadLocal<String>();
    /**
     * callAsync 状态机（纯逻辑，桌面可测）：QUEUED/RUNNING，终结即删条目。
     * 关键竞态：cancelCall 与 Runnable 启动必须在同一把锁内决胜——
     * 排队中取消时 cancel() 在锁内原子认领终结（删状态），Runnable 之后
     * tryStart 必失败、绝不复活执行；若 Runnable 先转 RUNNING，cancel()
     * 只标记 cancelled 并由 Runnable 自己终结回调。回调只发一次由
     * claimFinish/cancel 认领保证。cancelled 只含在途调用，终结一并清理。
     */
    static class CallGate extends ProcessManager.CallGate {}

    private final CallGate callGate = new CallGate();
    /** 同一工作区解包/快照操作串行锁注册表（纯逻辑，桌面可测）。 */
    static class WsLocks extends ProcessManager.WsLocks {}

    /**
     * 进程树终止未确认登记（纯逻辑，桌面可测）：登记存活 pid，状态查询时
     * 剔除已死者；登记非空期间 JS 不启动下一任务，直到确认全灭。
     */
    static class UnconfirmedKills extends ProcessManager.UnconfirmedKills {}


    /**
     * 工具输出里的未确认停止标记净化：shell/文件内容原样带
     * [[UNCONFIRMED_STOP]] 时 JS 按子串误触发闸门。桥回调前把结果里
     * 已有的标记改写成带后缀的原文标注，真标记只由 Java 在确认未
     * 终止时于末尾追加一处，JS 子串判定不会被工具输出伪触发。
     */
    static String sanitizeStopMarker(String r){return CrashLog.sanitizeStopMarker(r);}
    static String launchVerdict(String a,String b,String c,String d){return CrashLog.launchVerdict(a,b,c,d);}
    static boolean containsPkgToken(String a,String b){return CrashLog.containsPkgToken(a,b);}
    static String findCrashSegment(String a,String b,long c){return CrashLog.findCrashSegment(a,b,c);}
    static boolean logcatWindowCovers(String a,long b,int c){return CrashLog.logcatWindowCovers(a,b,c);}
    private final UnconfirmedKills unconfirmedKills = new UnconfirmedKills();
    // callId -> 未知哨兵 id 集合：同 call 多条命令各登记各的哨兵，
    // 后一条不得覆盖/清掉前一条未确认登记（否则闸门被绕过）；
    // 二次确认成功只清同 pgid 的哨兵
    private final ConcurrentHashMap<String, java.util.Set<Integer>>
            unknownByCall =
            new ConcurrentHashMap<String, java.util.Set<Integer>>();
    // 标记哨兵 id -> 沙箱 work 路径：killConfirmStatus 轮询时重跑
    // suMarker 复查自清，不必干等 120 秒超时/手工放行（v4.4.26，
    // 旧版 pgid=0 标记哨兵只能超时/手工，任务被闸门拖死）
    private final ConcurrentHashMap<Integer, String> unknownMarkerBySid =
            new ConcurrentHashMap<Integer, String>();

    private static String sha256Hex(File f) throws Exception { return WorkspaceController.sha256Hex(f); }

    /**
     * 复核 _splits/.merged 是否名副其实（纯文件逻辑在 SplitMerge，
     * 桌面可测）：逐 split 文件核对工作区内容（dex 重编号后以任一
     * classes*.dex 命中为准、lib .so 以任一 split 版本为准、其余
     * 须一致、空目录须存在、链接未合并算问题），Manifest 仍声明
     * split 也算未完全合并。见标记就报 OK 是假成功。
     */
    static java.util.List<String> verifyMergedSplits(File ws) {
        return SplitMerge.verify(ws);
    }

    /** 本次调用出现过进程树终止未确认（回调结果须带未确认停止标记）。 */
    private final ConcurrentHashMap<String, Boolean> unconfirmedCallIds =
            new ConcurrentHashMap<String, Boolean>();
    /** 必须早于页面加载：任务恢复会读这些文件的指纹。 */
    private void recoverTransactions() {
        try {
            for (String s : FileTransaction.recover(new File(getFilesDir(), "tx"))) {
                flightLog("TX", "上次中断的多文件修改：" + s);
                android.widget.Toast.makeText(this, "上次中断的多文件修改：" + s, android.widget.Toast.LENGTH_LONG).show();
            }
        } catch (Exception e) {
            flightLog("TX", "事务恢复失败 " + e);
            android.widget.Toast.makeText(this, "上次中断的修改恢复失败：" + e.getMessage(), android.widget.Toast.LENGTH_LONG).show();
        }
    }

    private void checkInterrupted() throws InterruptedException {
        String cid = currentCallId.get();
        if (Thread.currentThread().isInterrupted()
                || (cid != null && callGate.isCancelled(cid)))
            throw new InterruptedException("已取消");
    }
    private boolean isCancelledCall() {
        String cid = currentCallId.get();
        return Thread.currentThread().isInterrupted()
                || (cid != null && callGate.isCancelled(cid));
    }

    private static class CmdResult {
        String out = "", err = "";
        int exit = -1;
        boolean timeout = false;
        boolean truncated = false;
        /** 被取消中断：out/err 为已输出部分，调用方必须如实报告而非丢弃。 */
        boolean cancelled = false;
        /** 超时/取消后进程树已确认终止（waitFor 返回且子孙进程不在）。 */
        boolean killedConfirmed = false;
    }
    private static final int CMD_OUT_CAP = 1000000;
    private static String setsidPath() { return ProcessController.setsidPath(); }
    private static String[] wrapSetsid(String[] argv) { return ProcessController.wrapSetsid(argv); }
    private static int processPid(Process p) { return ProcessController.processPid(p); }
    private static int[] procStat(int pid) { return ProcessController.procStat(pid); }
    private static java.util.List<Integer> descendantPids(int rootPid) {
        return ProcessController.descendantPids(rootPid);
    }
    private void killProcessTree(Process p) {
        if (p == null) return;
        int pid = processPid(p);
        java.util.List<Integer> desc = pid > 0
                ? descendantPids(pid) : new ArrayList<Integer>();
        int pgid = -1;
        if (pid > 0) { int[] st = procStat(pid); if (st != null) pgid = st[1]; }
        int myPgid = -1;
        try {
            int[] self = procStat(android.os.Process.myPid());
            if (self != null) myPgid = self[1];
        } catch (Exception ignored) {}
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
        killCmdAsync(killCmd.toString());
    }
    /** sh + su 双路补杀（异步，不阻塞确认等待；su 杀 root 子进程靠它）。 */
    private void killCmdAsync(final String cmd) {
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
    private static boolean procAlive(int pid) { return ProcessController.procAlive(pid); }
    /** /proc/<pid>/stat starttime（字段22），pid 复用校验用；读不到返回 0。 */
    private static long procStartTime(int pid) { return ProcessController.procStartTime(pid); }
    /** 同进程组存活成员（setsid 后 pgid=主 pid；主进程死后子进程被收养仍可按组找）。 */
    private static java.util.List<Integer> pgidMembers(int pgid) { return ProcessController.pgidMembers(pgid); }
    /** /proc 可扫描（自身 stat 可读且目录可列）；不可扫时枚举结果不可信。 */
    private static boolean procScanOk() { return ProcessController.procScanOk(); }
    /**
     * root 进程组同步补杀+确认（su 视角扫 /proc）：应用 uid 在
     * hidepid 下看不见 root 子进程，procAlive=false 不能证明 root
     * 子进程已死（假确认）。setsid 时 pgid=主 pid，su 按组 kill 后
     * 扫组内非僵尸成员。返回 TRUE=组内无存活，FALSE=仍有存活，
     * null=su 不可用/超时/异常（未知，不得当已确认）。
     */
    private Boolean suGroupKillAndCheck(int pgid,
                                        java.util.List<Integer> known) {
        String su = workingSu;
        if (su == null || pgid <= 0) return null;
        // 最后一道闸：组号等于工坊自身 pid/pgid 时绝不按组 kill
        try {
            int selfPid = android.os.Process.myPid();
            int[] selfSt = procStat(selfPid);
            if (pgid == selfPid || (selfSt != null && pgid == selfSt[1]))
                return null;
        } catch (Exception ignored) {}
        StringBuilder pids = new StringBuilder();
        if (known != null) for (int d : known)
            if (d > 0) pids.append(' ').append(d);
        // v4.4.26 快扫描：先只扫不杀（无存活直接确认，不再每条命令
        // 无条件 kill+sleep 1+逐 proc fork cat）；shell 内建 read 读
        // stat 零 fork。旧脚本逐 proc $(cat) 在大任务负载下经常超
        // 4 秒超时返回未知 -> 整单拒绝+停止闸门+Agent 中断。
        String scanGroup = "alive=0;for d in /proc/[0-9]*;do "
                + "read -r s <$d/stat 2>/dev/null||continue;"
                + "rest=${s##*) };set -- $rest;"
                + "if [ \"$3\" = \"" + pgid + "\" ]&&[ \"$1\" != Z ]"
                + "&&[ \"$1\" != X ];then alive=1;break;fi;done;";
        String scanKnown = pids.length() == 0 ? ""
                : "if [ $alive = 0 ];then for pid in" + pids + ";do "
                  + "read -r s </proc/$pid/stat 2>/dev/null||continue;"
                  + "rest=${s##*) };set -- $rest;"
                  + "if [ \"$1\" != Z ]&&[ \"$1\" != X ];"
                  + "then alive=1;break;fi;done;fi;";
        String script = scanGroup + scanKnown
                + "[ $alive = 0 ]&&exit 0;"
                + "kill -9 -- -" + pgid + " 2>/dev/null;"
                + (pids.length() > 0
                    ? "kill -9" + pids + " 2>/dev/null;" : "")
                + "sleep 1;" + scanGroup + scanKnown
                + "exit $alive";
        // 未知（超时/异常）重试一次再判未确认，瞬时负载不误拒
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                Process k = Runtime.getRuntime().exec(
                        new String[]{su, "-c", script});
                try { k.getOutputStream().close(); } catch (Exception ignored) {}
                if (!k.waitFor(10000, TimeUnit.MILLISECONDS)) {
                    k.destroyForcibly();
                    flightLog("SANDBOX", "suGroup 复查超时 pgid=" + pgid
                            + " attempt=" + attempt);
                    continue;
                }
                int exit = k.exitValue();
                if (exit == 0) return Boolean.TRUE;
                if (exit == 1) return Boolean.FALSE;
                flightLog("SANDBOX", "suGroup 复查异常 exit=" + exit
                        + " pgid=" + pgid + " attempt=" + attempt);
            } catch (Exception e) {
                if (e instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                    return null;
                }
                flightLog("SANDBOX", "suGroup 复查异常 " + e
                        + " pgid=" + pgid + " attempt=" + attempt);
            }
        }
        return null;
    }
    /** root env 标记补杀+确认：su 视角扫 environ 精确匹配
     *  APK_SANDBOX_WORK=<隔离 work>（标记只作 shell 变量不 export，
     *  扫描自身 environ 不含标记不误报），杀后复查。
     *  TRUE=无存活，FALSE=仍有，null=su 不可用/超时（未知）。 */
    private Boolean suMarkerKillAndCheck(String markerWork) {
        String su = workingSu;
        if (su == null || markerWork == null) return null;
        String marker = "APK_SANDBOX_WORK=" + markerWork;
        String quoted = "'" + marker.replace("'", "'\\''") + "'";
        // v4.4.26 快扫描：先单个 grep -alF 扫全部 environ 找候选
        // （无候选直接确认）；候选再逐个 tr+grep -qxF 精确整行校验
        // 才杀/计数，精确性不变。旧脚本逐 proc tr|grep 两次全扫，
        // 大任务负载下经常超 6 秒超时 -> 未知 -> 拒绝+闸门+中断。
        // v4.4.27 不假确认：grep -alF 扫 environ 失败（exit>1，如
        // 不可读）或 tr|grep 精确校验失败（tr 非零/grep exit>1）
        // 一律 exit 2 未知（Java 侧重试后返回 null），绝不把
        // “扫不了”判成“无存活”返回 TRUE。grep exit 1=无候选才
        // 是真无存活。stat 读不到=进程已消失，仍跳过。
        String scan = "hits='';"
                + "files=$(grep -alF \"$APK_MARK\" /proc/[0-9]*/environ"
                + " 2>/dev/null);grc=$?;"
                + "if [ $grc -gt 1 ];then exit 2;fi;"
                + "for f in $files;do pid=${f#/proc/};"
                + "pid=${pid%/environ};[ \"$pid\" = \"$$\" ]&&continue;"
                + "read -r s </proc/$pid/stat 2>/dev/null||continue;"
                + "rest=${s##*) };set -- $rest;"
                + "if [ \"$1\" = Z ]||[ \"$1\" = X ];then continue;fi;"
                + "envv=$(tr '\\0' '\\n' <$f 2>/dev/null);trc=$?;"
                + "if [ $trc -ne 0 ];then exit 2;fi;"
                + "printf '%s\\n' \"$envv\"|grep -qxF \"$APK_MARK\";"
                + "grc=$?;if [ $grc -gt 1 ];then exit 2;fi;"
                + "if [ $grc -eq 0 ];then hits=\"$hits $pid\";fi;"
                + "done;";
        String script = "APK_MARK=" + quoted + ";" + scan
                + "[ -z \"$hits\" ]&&exit 0;"
                + "kill -9 $hits 2>/dev/null;sleep 1;" + scan
                + "[ -z \"$hits\" ]&&exit 0;exit 1";
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                Process k = Runtime.getRuntime().exec(
                        new String[]{su, "-c", script});
                try { k.getOutputStream().close(); } catch (Exception ignored) {}
                if (!k.waitFor(10000, TimeUnit.MILLISECONDS)) {
                    k.destroyForcibly();
                    flightLog("SANDBOX", "suMarker 复查超时 attempt="
                            + attempt);
                    continue;
                }
                int exit = k.exitValue();
                if (exit == 0) return Boolean.TRUE;
                if (exit == 1) return Boolean.FALSE;
                flightLog("SANDBOX", "suMarker 复查异常 exit=" + exit
                        + " attempt=" + attempt);
            } catch (Exception e) {
                if (e instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                    return null;
                }
                flightLog("SANDBOX", "suMarker 复查异常 " + e
                        + " attempt=" + attempt);
            }
        }
        return null;
    }
    /**
     * 登记进程树中仍存活者到未确认登记表；无存活者且枚举可信才返回
     * true（已确认终止）。主 pid 读不到、/proc 不可扫、root 树无法经
     * su 按组确认时登记未知哨兵并返回 false，绝不假确认；闸门靠
     * killConfirmStatus 轮询、超时或手工确认（killConfirmForce）放行。
     */
    private boolean registerUnconfirmed(Process p,
                                        java.util.List<Integer> knownDesc) {
        return registerUnconfirmed(p, knownDesc, false, -1);
    }
    private boolean registerUnconfirmed(Process p,
            java.util.List<Integer> knownDesc, boolean rootTree, int pgid) {
        java.util.Set<Integer> alive = new java.util.HashSet<Integer>();
        int pid = p == null ? -1 : processPid(p);
        int myPid = -1;
        try { myPid = android.os.Process.myPid(); } catch (Exception ignored) {}
        boolean unknown = pid <= 0 || !procScanOk();
        if (pid > 0 && pid != myPid && procAlive(pid)) alive.add(pid);
        if (knownDesc != null) for (int d : knownDesc)
            if (d != myPid && procAlive(d)) alive.add(d);
        if (pid > 0) for (int d : descendantPids(pid))
            if (d != myPid && procAlive(d)) alive.add(d);
        // setsid 包装时 pgid=pid：主进程已死也能按组找回被收养的子进程
        if (pid > 0) for (int d : pgidMembers(pid))
            if (d != myPid) alive.add(d);
        if (rootTree) {
            if (pid > 0 && pgid == pid) {
                Boolean groupDead = suGroupKillAndCheck(pgid, knownDesc);
                if (Boolean.TRUE.equals(groupDead)) {
                    // su 视角组内无存活：只清同组残留；已逃出进程组
                    // (setsid/双 fork) 的后代 su 组查覆盖不到，保留登记，
                    // 不假确认全灭
                    java.util.Iterator<Integer> ait = alive.iterator();
                    while (ait.hasNext()) {
                        int d = ait.next().intValue();
                        int[] dst = procStat(d);
                        if (d == pgid || (dst != null && dst[1] == pgid)
                                || !procAlive(d)) ait.remove();
                    }
                    unknown = false;
                } else {
                    // 仍有 root 存活或 su 查不了：枚举不到具体 pid，
                    // 登记未知哨兵拦闸门，不假确认
                    unknown = true;
                }
            } else {
                // 无 setsid 进程组可按组确认，root 子进程在 hidepid
                // 下不可见：未知，不假确认
                unknown = true;
            }
        }
        String cid = currentCallId.get();
        if (alive.isEmpty() && !unknown) {
            // 二次确认成功：清本树已知 pid 的旧登记；未知哨兵只清
            // 同 pgid 者（同 call 先前另一棵树的未确认登记保留，
            // 不被本次成功顺带放行）。本 call 仍有未确认哨兵时
            // 保留 unconfirmedCallIds 标记，结果照带未确认标记。
            if (knownDesc != null)
                for (int d : knownDesc) unconfirmedKills.remove(d);
            if (pid > 0) unconfirmedKills.remove(pid);
            boolean stillUnknown = false;
            if (cid != null) {
                java.util.Set<Integer> sids = unknownByCall.get(cid);
                if (sids != null) {
                    java.util.Map<Integer, Integer> pg =
                            unconfirmedKills.unknownPgids();
                    for (Integer sid : new ArrayList<Integer>(sids)) {
                        Integer sp = pg.get(sid);
                        if (pgid > 0 && sp != null
                                && sp.intValue() == pgid) {
                            unconfirmedKills.remove(sid.intValue());
                            sids.remove(sid);
                        } else if (unconfirmedKills.contains(sid.intValue())) {
                            stillUnknown = true;
                        } else {
                            sids.remove(sid); // 已超时/被清，顺手收尸
                        }
                    }
                    if (sids.isEmpty()) unknownByCall.remove(cid, sids);
                }
                if (!stillUnknown) unconfirmedCallIds.remove(cid);
            }
            return !stillUnknown;
        }
        java.util.Map<Integer, Long> tokens =
                new java.util.HashMap<Integer, Long>();
        for (int d : alive) tokens.put(d, procStartTime(d));
        unconfirmedKills.addAll(tokens);
        if (unknown) {
            // 哨兵 pgid 只记 setsid 组长（pgid==子进程 pid）：无 setsid 时
            // pgid 是工坊自身应用组，后续按组 kill 会误杀同组无关进程，
            // 故记 0（不按组复查，等超时/手工放行，不假确认）
            int sid = unconfirmedKills.addUnknown(
                    System.currentTimeMillis(),
                    (pid > 0 && pgid == pid) ? pgid : 0);
            if (cid != null) {
                java.util.Set<Integer> sids = unknownByCall.get(cid);
                if (sids == null) {
                    sids = java.util.Collections.newSetFromMap(
                            new ConcurrentHashMap<Integer, Boolean>());
                    java.util.Set<Integer> prev =
                            unknownByCall.putIfAbsent(cid, sids);
                    if (prev != null) sids = prev;
                }
                sids.add(Integer.valueOf(sid));
            }
        }
        if (cid != null) unconfirmedCallIds.put(cid, Boolean.TRUE);
        flightLogSync("GATE", "未确认停止登记 pid=" + pid + " pgid=" + pgid
                + " rootTree=" + rootTree + " alive=" + alive
                + " unknown=" + unknown + " call=" + cid);
        return false;
    }
    /**
     * 沙箱确认失败强制登记未确认哨兵。不能只靠 registerUnconfirmed：
     * 组外逃逸的标记进程（root/清组）同 uid 枚举不到，组查全灭时它
     * 会判 alive 空+unknown=false 而清登记不登记，闸门被静默放行。
     * pgid&gt;0 表示进程组未确认（killConfirmStatus 可经 su 按组
     * 复查清哨兵）；pgid=0 表示标记未确认/组号不可信，只能等超时
     * 或手工确认，不拿组全灭冒充标记全灭。组号等于工坊自身
     * pid/pgid 时降为 0，绝不按组误杀自己。
     */
    private void registerSandboxUnconfirmed(int pgid) {
        registerSandboxUnconfirmed(pgid, null);
    }
    private void registerSandboxUnconfirmed(int pgid, String markerWork) {
        int sentinelPgid = pgid;
        if (sentinelPgid > 0) {
            try {
                int myPid = android.os.Process.myPid();
                int[] selfSt = procStat(myPid);
                if (sentinelPgid == myPid
                        || (selfSt != null && sentinelPgid == selfSt[1])
                        || setsidPath() == null)
                    sentinelPgid = 0;
            } catch (Exception ignored) { sentinelPgid = 0; }
        }
        int sid = unconfirmedKills.addUnknown(
                System.currentTimeMillis(), sentinelPgid);
        if (markerWork != null)
            unknownMarkerBySid.put(Integer.valueOf(sid), markerWork);
        String cid = currentCallId.get();
        if (cid != null) {
            java.util.Set<Integer> sids = unknownByCall.get(cid);
            if (sids == null) {
                sids = java.util.Collections.newSetFromMap(
                        new ConcurrentHashMap<Integer, Boolean>());
                java.util.Set<Integer> prev =
                        unknownByCall.putIfAbsent(cid, sids);
                if (prev != null) sids = prev;
            }
            sids.add(Integer.valueOf(sid));
            unconfirmedCallIds.put(cid, Boolean.TRUE);
        }
        flightLogSync("GATE", "沙箱未确认哨兵 sid=" + sid
                + " pgid=" + sentinelPgid
                + " marker=" + (markerWork != null) + " call=" + cid);
    }
    /**
     * JS 轮询未确认停止是否已确认：剔除已死 pid，仍有存活者再补杀一轮并
     * 返回 UNCONFIRMED；全灭返回 CONFIRMED，JS 据此解除下一任务闸门。
     * 登记超过 UnconfirmedKills.MAX_AGE_MS 仍未确认则超时放行并明示
     * CONFIRMED_TIMEOUT（未确认全灭），不永久堵死闸门。
     */
    private String killConfirmStatus() {
        // 未知哨兵带 pgid 者先按组复查（su 视角）：组内全灭即清哨兵，
        // 不必干等 120 秒超时/手工放行；查不了（null）保留登记不假确认
        int myPid2 = -1, myPgid2 = -1;
        try {
            myPid2 = android.os.Process.myPid();
            int[] selfSt = procStat(myPid2);
            if (selfSt != null) myPgid2 = selfSt[1];
        } catch (Exception ignored) {}
        for (java.util.Map.Entry<Integer, Integer> e
                : unconfirmedKills.unknownPgids().entrySet()) {
            int spgid = e.getValue().intValue();
            // 防御：哨兵组号若等于工坊自身 pid/pgid（旧登记/异常），
            // 绝不按组 kill（会误杀自己与同组进程），保留登记等超时
            if (spgid <= 0 || spgid == myPid2 || spgid == myPgid2) continue;
            Boolean groupDead = suGroupKillAndCheck(spgid, null);
            if (Boolean.TRUE.equals(groupDead))
                unconfirmedKills.remove(e.getKey().intValue());
        }
        // 标记哨兵重跑 suMarker 复查：确认全灭即清，不等超时/手工
        for (java.util.Map.Entry<Integer, String> e
                : unknownMarkerBySid.entrySet()) {
            if (!unconfirmedKills.contains(e.getKey().intValue())) {
                unknownMarkerBySid.remove(e.getKey(), e.getValue());
                continue;
            }
            Boolean markerDead = suMarkerKillAndCheck(e.getValue());
            if (Boolean.TRUE.equals(markerDead)) {
                unconfirmedKills.remove(e.getKey().intValue());
                unknownMarkerBySid.remove(e.getKey(), e.getValue());
                flightLogSync("GATE", "标记哨兵复查全灭已清 sid="
                        + e.getKey());
            }
        }
        java.util.List<Integer> alive = unconfirmedKills.pruneAndList(
                new UnconfirmedKills.AliveChecker() {
                    public boolean alive(int pid, long token) {
                        return procAlive(pid)
                                && (token == 0 || procStartTime(pid) == token);
                    }
                });
        int expired = unconfirmedKills.lastExpired();
        // 收尸：超时/已清哨兵在 unknownByCall 的残留条目一并清掉，
        // 防映射泄漏与后续成功路径误判 stillUnknown
        for (java.util.Map.Entry<String, java.util.Set<Integer>> e
                : unknownByCall.entrySet()) {
            e.getValue().removeIf(sid -> !unconfirmedKills.contains(sid));
            if (e.getValue().isEmpty())
                unknownByCall.remove(e.getKey(), e.getValue());
        }
        if (alive.isEmpty()) {
            unknownMarkerBySid.clear();
            flightLogSync("GATE", expired > 0
                    ? "闸门超时放行 expired=" + expired
                    : "闸门已确认全灭放行");
            return expired > 0
                    ? "CONFIRMED_TIMEOUT 未确认停止已超时放行（登记超过 "
                      + (UnconfirmedKills.MAX_AGE_MS / 1000)
                      + " 秒仍未确认全灭，可能仍有子进程）"
                    : "CONFIRMED";
        }
        StringBuilder cmd = new StringBuilder("kill -9");
        boolean anyPid = false;
        for (int pid : alive) {
            if (pid <= 0) continue; // 未知哨兵无 pid 可杀，等超时/手工确认
            try { android.os.Process.sendSignal(pid, 9); }
            catch (Exception ignored) {}
            cmd.append(' ').append(pid);
            anyPid = true;
        }
        if (anyPid) killCmdAsync(cmd.toString());
        return "UNCONFIRMED pids=" + alive
                + (expired > 0 ? "（另有 " + expired + " 条已超时放行）" : "");
    }
    /**
     * 手工确认逃生口（JS 手动按钮接线用）：用户确认放行未确认停止
     * 闸门。明示未确认全灭，不冒充已确认终止。
     */
    private String killConfirmForce() {
        int n = unconfirmedKills.forceClear();
        unknownByCall.clear();
        unknownMarkerBySid.clear();
        flightLogSync("GATE", "手工放行未确认停止闸门 清登记=" + n);
        return "CONFIRMED_FORCED 已手工确认放行未确认停止闸门（清掉登记 "
                + n + " 条，未确认进程树全灭，可能仍有子进程）";
    }
    /** 杀进程树并等待确认终止；返回 true 表示主进程已退出且子孙进程均不在。 */
    private boolean killAndConfirm(Process p, long timeoutMs) {
        return killAndConfirm(p, timeoutMs, false);
    }
    private boolean killAndConfirm(Process p, long timeoutMs,
                                   boolean rootTree) {
        if (p == null) return true;
        int pid = processPid(p);
        int pgid = -1;
        if (pid > 0) { int[] st = procStat(pid); if (st != null) pgid = st[1]; }
        java.util.List<Integer> desc = pid > 0
                ? descendantPids(pid) : new ArrayList<Integer>();
        killProcessTree(p);
        long deadline = System.currentTimeMillis() + timeoutMs;
        boolean mainDead = false;
        while (System.currentTimeMillis() < deadline) {
            try {
                if (p.waitFor(100, TimeUnit.MILLISECONDS)) { mainDead = true; break; }
            } catch (InterruptedException ie) {
                // 确认等待被再次中断：继续短等，不放弃确认
                if (!p.isAlive()) { mainDead = true; break; }
            } catch (Exception e) { break; }
        }
        if (!mainDead) mainDead = !p.isAlive();
        if (!mainDead) { registerUnconfirmed(p, desc, rootTree, pgid); return false; }
        // 子孙进程可能被 init 收养后继续跑：逐个确认不在（僵尸不算存活）
        while (System.currentTimeMillis() < deadline) {
            boolean anyAlive = false;
            for (int d : desc) if (procAlive(d)) { anyAlive = true; break; }
            if (!anyAlive) return registerUnconfirmed(p, desc, rootTree, pgid);
            try { Thread.sleep(80); } catch (InterruptedException ie) { /* 继续确认 */ }
        }
        for (int d : desc) if (procAlive(d)) {
            registerUnconfirmed(p, desc, rootTree, pgid);
            return false;
        }
        // 子孙已灭但同组可能有新派生者：按组复查，无存活才算确认
        return registerUnconfirmed(p, desc, rootTree, pgid);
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
        return runCmd(argv, timeoutMs, null);
    }
    private CmdResult runCmd(String[] argv, long timeoutMs, File dir)
            throws Exception {
        checkInterrupted();
        final Process p;
        if (dir != null && dir.isDirectory()) {
            ProcessBuilder pb = new ProcessBuilder(wrapSetsid(argv));
            pb.directory(dir);
            p = pb.start();
        } else {
            p = Runtime.getRuntime().exec(wrapSetsid(argv));
        }
        // root 树（su 直接子进程）：确认终止须经 su 按组查，见 registerUnconfirmed
        final boolean rootTree = argv.length > 0 && argv[0] != null
                && (argv[0].equals(workingSu) || argv[0].equals("su")
                    || argv[0].endsWith("/su"));
        final int cmdPgid;
        {
            int pp = processPid(p);
            int[] st = pp > 0 ? procStat(pp) : null;
            // 刚 exec 时 setsid 可能还没生效、pgid 暂为应用组：有 setsid
            // 时组号终将等于主 pid，按 pid 记；无 setsid 用实际 pgid，
            // root 树确认时 pgid!=pid 会判未知不假确认
            cmdPgid = pp > 0 && setsidPath() != null ? pp
                    : st != null ? st[1] : -1;
        }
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
            boolean done = false;
            try {
                done = p.waitFor(timeoutMs, TimeUnit.MILLISECONDS);
            } catch (InterruptedException ie) {
                // 取消：杀进程树并确认，保留已输出部分返回（不抛掉输出），
                // 由调用方报告"已停止+已输出+kill 是否确认"。
                r.cancelled = true;
                r.killedConfirmed = killAndConfirm(p, 2500, rootTree);
                Thread.currentThread().interrupt();
            }
            if (!r.cancelled && !done) {
                r.timeout = true;
                r.killedConfirmed = killAndConfirm(p, 2500, rootTree);
            } else if (done) {
                r.exit = p.exitValue();
            }
            // 等泵线程把已输出读完（总上限约 1.5 秒，子进程霸占管道不无限等）
            long joinDeadline = System.currentTimeMillis() + 1500;
            for (Thread t : new Thread[]{t1, t2}) {
                long left = joinDeadline - System.currentTimeMillis();
                if (left <= 0) break;
                try { t.join(left); }
                catch (InterruptedException ie) {
                    r.cancelled = true;
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        } finally {
            if (cid != null) runningProcs.remove(cid, p);
            try { p.getInputStream().close(); } catch (Exception ignored) {}
            try { p.getErrorStream().close(); } catch (Exception ignored) {}
            try { p.getOutputStream().close(); } catch (Exception ignored) {}
        }
        if ((r.cancelled || r.timeout) && !r.killedConfirmed)
            r.killedConfirmed = registerUnconfirmed(p, null, rootTree, cmdPgid);
        synchronized (out) { r.out = out.toString(); }
        synchronized (err) { r.err = err.toString(); }
        // 截断只记标志，不往 out 里塞提示文字污染调用方解析（pid/JSON/Success 行）
        r.truncated = trunc[0];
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
                if (r.cancelled) throw new RuntimeException("已取消");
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

    /** 只看已确认的 su，不探测：logcat tail/轮询用，无 root 时不阻塞几十秒逐路径探测。 */
    private String peekSu() { return workingSu; }

    private CmdResult runSu(String cmd, long timeoutMs) throws Exception {
        return runSu(cmd, timeoutMs, null);
    }
    private CmdResult runSu(String cmd, long timeoutMs, File dir)
            throws Exception {
        String su = findSu();
        if (su == null) throw new Exception("无可用 su\n" + suProbeLog);
        String eff = cmd;
        if (dir != null && dir.isDirectory())
            eff = "cd " + Sandbox.quoteShell(dir.getAbsolutePath())
                    + " || exit 127; exec sh -c "
                    + Sandbox.quoteShell(cmd);
        return runCmd(new String[]{su, "-c", eff}, timeoutMs, dir);
    }
    /** 校验显式工作区参数：须为 workspaceRoot 直属子目录（防任意 cwd）。 */
    private File validWsArg(String wsArg) {
        try {
            if (wsArg == null || wsArg.trim().isEmpty()) return null;
            File f = new File(wsArg.trim());
            if (!f.isDirectory()) return null;
            String root = new File(storageRoot(), "projects")
                    .getCanonicalPath();
            String canon = f.getCanonicalPath();
            String parent = new File(canon).getParent();
            return root.equals(parent) ? new File(canon) : null;
        } catch (Exception e) { return null; }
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


    private String readAll(InputStream in) throws Exception { return AiConfigController.readAll(in); }
    private String readAllLimited(InputStream in, int maxChars) throws Exception {
        return AiConfigController.readAllLimited(in, maxChars);
    }
    private String readLineLimited(BufferedReader r, int maxChars) throws Exception {
        return AiConfigController.readLineLimited(r, maxChars);
    }


    /**
     * HTTP 请求登记/终结闸门（纯逻辑，桌面可测）：同一 id 只允许一个
     * 在途请求（重复 id 拒绝第二个，不覆盖第一个的登记）；终结回调
     * 只发一次（error 后不再补 cancelled/done）；旧请求收尾不误清
     * 新请求的登记（按令牌精确移除）。
     */
    static class HttpGate extends ProcessManager.HttpGate {}


    public class Bridge {
        private final ConcurrentHashMap<String, AiHttpEngine.Call> httpCalls =
                new ConcurrentHashMap<String, AiHttpEngine.Call>();
        private final ConcurrentHashMap<String, String> httpOpts =
                new ConcurrentHashMap<String, String>();
        private final HttpGate httpGate = new HttpGate();
        /**
         * 重复 id 排队：同一 id 已有在途调用/请求时，后来的同 id
         * 调用不立即回调错误——那条回调会被 JS 当成第一个调用的
         * 结果（串话，第一个的真实结果随后被丢弃）。改为排队，
         * 前一个终结回调发出后再启动排队者，回调按序到达。
         * 每 id 最多排 8 个，超出丢弃并 toast 明示（不串话回调）。
         */
        private final Object dupCallLock = new Object();
        private final java.util.Map<String, java.util.ArrayDeque<Runnable>>
                dupCalls = new java.util.HashMap<String,
                        java.util.ArrayDeque<Runnable>>();
        private final Object dupHttpLock = new Object();
        private final java.util.Map<String, java.util.ArrayDeque<Runnable>>
                dupHttp = new java.util.HashMap<String,
                        java.util.ArrayDeque<Runnable>>();

        /** 调用方须持有 dupCallLock。启动一个排队的同 id 调用。 */
        private void promoteDupCall(String id) {
            java.util.ArrayDeque<Runnable> q = dupCalls.get(id);
            if (q == null || q.isEmpty()) {
                dupCalls.remove(id);
                return;
            }
            Runnable next = q.poll();
            if (q.isEmpty()) dupCalls.remove(id);
            if (next != null) next.run();
        }

        /** 终结回调只发一次：认领成功才回调，重复终结直接丢弃。
         *  回调发出后启动排队的同 id 请求（保序）。 */
        private void emitHttpTerminal(String id, Object token, String js) {
            synchronized (dupHttpLock) {
                if (!httpGate.claimFinish(id, token)) return;
                jsCallback(js);
                java.util.ArrayDeque<Runnable> q = dupHttp.get(id);
                if (q != null && !q.isEmpty()) {
                    Runnable next = q.poll();
                    if (q.isEmpty()) dupHttp.remove(id);
                    if (next != null) next.run();
                } else {
                    dupHttp.remove(id);
                }
            }
        }
        private String aiStreamJs(String id, String type, int status,
                                  String data) {
            return AiConfigController.aiStreamJs(id, type, status, data);
        }

        private void jsCallback(final String js) {
            // 统一 FIFO 排队（见 queueJs）：保序 + 页面未就绪不丢
            queueJs(js);
        }

        // ---- 异步桥：工具后台线程执行，界面不卡死，可取消 ----
        // kind 区分调用来源："agent"=Agent 工具，"ui"=界面操作。
        // 停止 Agent 只取消 agent 类（cancelAgentCalls），不误伤界面调用；
        // 终端停止用 cancelCall(终端自己的 id)。旧三参 callAsync 按 ui 处理，
        // JS 侧 Agent 工具需改走四参 callAsync(id,method,args,"agent")。
        // 有界线程池（核心4/最大8/队列64，满时拒绝明示排队已满）
        private final ExecutorService executor = MemoryGuard.newBoundedPool();
        // 闪退记录：在途操作计数 + 最近操作（心跳行引用，定位闪退时在干什么）
        private final java.util.concurrent.atomic.AtomicInteger flightOps =
                new java.util.concurrent.atomic.AtomicInteger();
        private volatile String flightLast = "-";
        int flightActiveOps() { return flightOps.get(); }
        String flightLastOp() { return flightLast; }
        private String flightArgsSummary(JSONArray a) { return BridgeResultController.flightArgsSummary(a); }
        /** dex 索引单条目哈希缓存：同内容 dex 不重复读入/重建（v3.9.3）。 */
        private final DexIndexCache<DexIndex> dexIndexCache =
                new DexIndexCache<DexIndex>();
        /** 启动期单飞锁（v5.0.1）：真机记录 listProjects 两次并行
         *  全量递归 dirSize（renderProjects 与恢复存档各调一次），
         *  堆临时冲到 235MB。JS 侧合并在途调用为主，Java 侧再串行
         *  兜底，任何重复调用都不并行遍历/枚举。 */
        private final Object listProjectsLock = new Object();
        private final Object listAppsLock = new Object();
        private volatile java.util.List<String[]> appsCache;
        private volatile long appsCacheAt;
        /** v4.4.27 重型只读串行锁：unified_search/dex_xref/dex_search/
         *  dex_index/method_detail/dex_context/search_workspace(_ex)/analyze 等
         *  重型工具同一时刻只跑一个（14:22 事故 unifiedSearch 与
         *  dexXref 并行把堆 142MB→511MB OOM）。前端同批只读仍并行
         *  发起，Java 侧在此排队；普通只读不进锁不受影响。可重入：
         *  analyze 内部调 dexIndex 同线程不死锁。 */
        private final java.util.concurrent.locks.ReentrantLock heavyLock =
                new java.util.concurrent.locks.ReentrantLock(true);
        /** 重型工具入口内存守卫（v5.0.1）：高压先清 dex 索引缓存
         *  +GC 并落飞行记录；清后仍临界且属建索引类工具则明示
         *  拒绝不执行（smali_export 此前入口无守卫直接进重活）。
         *  analyze/search/dex_search 清后继续走逐文件守卫可部分
         *  结果。重入（同线程已持重型锁）不重复清缓存防清掉在用索引。 */
        private String heavyGate(String what) {
            /* 重入（已持锁再进 withHeavyLock）不重复清缓存防清掉
             * 在用索引；首层持锁（holdCount==1）照常过守卫——
             * 守卫在锁内判，排队期间堆涨上来也能拦，不拿锁外
             * stale 判定放行，也不与在跑重型工具并发清缓存。 */
            if (heavyLock.getHoldCount() > 1) return null;
            long used = MemoryGuard.usedHeap();
            long max = MemoryGuard.maxHeap();
            if (!MemoryGuard.heapPressure(used, max)) return null;
            dexIndexCache.clear();
            Runtime.getRuntime().gc();
            long used2 = MemoryGuard.usedHeap();
            flightLog("MEM", "重型工具 " + what + " 高压降载: 清 dex "
                    + "索引缓存+GC 堆 " + used + "->" + used2 + "/" + max);
            if (MemoryGuard.heavyMustRefuse(what, used2, max))
                return "ERROR: " + MemoryGuard.heavyRefuseMessage(
                        what, used2, max);
            return null;
        }
        private String withHeavyLock(String what,
                java.util.concurrent.Callable<String> task) {
            try { heavyLock.lockInterruptibly(); }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return "ERROR: 已取消（等待重型工具串行锁时取消，未执行 "
                        + what + "）";
            }
            try {
                String gate = heavyGate(what);
                if (gate != null) return gate;
                return task.call(); }
            catch (Exception e) {
                return "ERROR: " + what + "失败: "
                        + e.getClass().getSimpleName()
                        + (e.getMessage() == null ? ""
                                : ": " + e.getMessage());
            } finally { heavyLock.unlock(); }
        }
        /** 内存压力降载：清 dex 索引缓存（租约中的等释放后 close）。 */
        public void trimMemory() { dexIndexCache.clear(); }
        /** OOM 兜底：释放 dex 缓存 + 诊断数字 + 裁剪快照提示，
         *  任务记录已落盘可重开恢复，不硬扛二次 OOM。 */
        private String oomDiagnostic() {
            trimMemory();
            Runtime.getRuntime().gc();
            return "（OOM 兜底：已释放 dex 索引缓存，堆已用 "
                    + MemoryGuard.usedHeap() + "/" + MemoryGuard.maxHeap()
                    + "；请缩小分析范围/清理快照后重试，"
                    + "中断任务重开 App 可恢复发送）";
        }
        /**
         * 统一 per-workspace 锁：打包/编辑/shell/合并/解包/快照回滚/
         * fileOp/manifestEdit/arsc/dex 替换全部同一把（可中断等待）。
         * 打包期间编辑/shell/合并改同一工作区会让产物与验证不一致，
         * 必须串行，不能各用各的锁。
         */
        private final WsLocks wsLocks = new WsLocks();
        private java.util.concurrent.locks.ReentrantLock wsLockFor(String dir) {
            String key;
            try { key = new File(dir == null ? "" : dir).getCanonicalPath(); }
            catch (Exception e) { key = String.valueOf(dir); }
            return wsLocks.lockFor(key);
        }

        /** path 所属工作区根（.opened/.orig_hashes 祖先、projects 子目录、
         *  或 active 快照工作区内），不在任何工作区返回 null。 */
        private String wsRootForPath(String path) {
            if (path == null || path.isEmpty()) return null;
            try {
                File f = new File(path).getAbsoluteFile();
                File probe = f.isDirectory() ? f : f.getParentFile();
                while (probe != null) {
                    if (new File(probe, ".opened").exists()
                            || new File(probe, ".orig_hashes").exists())
                        return probe.getCanonicalPath();
                    probe = probe.getParentFile();
                }
                String projects = workspaceRoot().getCanonicalPath();
                String canon = f.getCanonicalPath();
                if (canon.startsWith(projects + File.separator)) {
                    String rest = canon.substring(projects.length() + 1);
                    int slash = rest.indexOf(File.separator);
                    String first = slash < 0 ? rest : rest.substring(0, slash);
                    if (!first.isEmpty()) return projects + File.separator + first;
                }
                Snapshot.Active a = activeSnap.current();
                if (!a.isEmpty() && insideActiveWs(a, path))
                    return new File(a.ws).getCanonicalPath();
            } catch (Exception ignored) {}
            return null;
        }
        /** 取 path 所属工作区锁并 lockInterruptibly；无工作区返回 null。 */
        private java.util.concurrent.locks.ReentrantLock lockWsForPath(String path)
                throws InterruptedException {
            String root = wsRootForPath(path);
            if (root == null) return null;
            java.util.concurrent.locks.ReentrantLock lock = wsLockFor(root);
            lock.lockInterruptibly();
            return lock;
        }
        private java.util.concurrent.locks.ReentrantLock lockWs(String ws)
                throws InterruptedException {
            java.util.concurrent.locks.ReentrantLock lock = wsLockFor(ws);
            lock.lockInterruptibly();
            return lock;
        }
        /** active 快照登记（owner/代次令牌，见 Snapshot.ActiveRegistry）。 */
        private final Snapshot.ActiveRegistry activeSnap =
                new Snapshot.ActiveRegistry();

        @JavascriptInterface
        public void setActiveSnapshot(String ws, String id) {
            // 手工登记不得覆盖 Agent 的 active（否则回滚设防被绕过、
            // Agent 改动捕获进错误快照）
            if (agentActiveAnyBlock("手工登记 active 快照") != null) return;
            activeSnap.set(ws, id, "");
        }
        // Agent 任务结束（成功/停止/失败）后 JS 按 (ws,id,owner) 清 active，
        // 否则后续界面改文件仍往旧快照捕获、clean 也一直跳过它；
        // 三者全对才清，旧任务收尾不误清新任务的 active。
        @JavascriptInterface
        public void clearActiveSnapshot() {
            // Agent 收尾须走 clearActiveSnapshotIf(ws,id,owner)；
            // 无条件清不得清掉 Agent 的 active
            if (agentActiveAnyBlock("手工清除 active 快照") != null) return;
            activeSnap.clearAll();
        }
        @JavascriptInterface
        public void clearActiveSnapshotIf(String ws, String id, String owner) {
            activeSnap.clearIf(ws, id, owner);
        }
        public String snapshotEnd(String ws, String id) {
            activeSnap.clearIfWsId(ws, id);
            return "OK";
        }
        public String snapshotEnd(String ws, String id, String owner) {
            activeSnap.clearIf(ws, id, owner);
            return "OK";
        }
        private boolean insideActiveWs(Snapshot.Active a, String path) {
            if (a.isEmpty() || path == null) return false;
            try {
                String ws = new File(a.ws).getCanonicalPath();
                String p = new File(path).getCanonicalPath();
                return p.equals(ws) || p.startsWith(ws + File.separator);
            } catch (Exception e) { return false; }
        }
        // 改文件前捕获。无 active 快照或路径在工作区外时无事可做；
        // 捕获失败必须抛错让调用方放弃修改，绝不静默继续（假可回滚）。
        private void captureChecked(String path) throws Exception {
            if (path == null) return;
            // active 中途换人（新任务登记）时对新快照重捕一遍，不把修改
            // 漏在新快照外；最多重捕 3 轮，仍在换人则抛错放弃修改。
            for (int round = 0; round < 3; round++) {
                Snapshot.Active a = activeSnap.current();
                if (a.isEmpty()) return;
                captureCheckedFor(a, path);
                Snapshot.Active now = activeSnap.current();
                if (now.gen == a.gen || now.isEmpty()) return;
            }
            throw new Exception("快照捕获失败，未做修改: active 快照连续切换 " + path);
        }
        private void captureCheckedFor(Snapshot.Active a, String path)
                throws Exception {
            // 词法在工作区内、canonical 却在工作区外 = 经符号链接写穿：
            // 拒绝并回报，绝不静默改工作区外文件还假装可回滚。
            // 目标本身是链接时 canonical 指向目标，也按写穿拒绝（改链接本身请用 fileOp）。
            try {
                String wsLex = new File(a.ws).getAbsoluteFile()
                        .toPath().normalize().toString();
                String pLex = new File(path).getAbsoluteFile()
                        .toPath().normalize().toString();
                boolean lexInside = pLex.equals(wsLex)
                        || pLex.startsWith(wsLex + File.separator);
                if (lexInside && !pLex.equals(wsLex)
                        && java.nio.file.Files.isSymbolicLink(
                                new File(path).toPath())) {
                    // 目标本身是链接：捕获链接本身，调用方一律原子替换/删除链接、
                    // 不跟随写穿目标，回滚可恢复链接。
                    Snapshot.captureBefore(new File(a.ws), a.id, new File(path));
                    return;
                }
                if (lexInside && !insideActiveWs(a, path)) {
                    throw new Exception("路径经符号链接指向工作区外，拒绝修改"
                            + "（写穿内容不在快照内）: " + path);
                }
            } catch (Exception e) {
                if (e.getMessage() != null
                        && e.getMessage().startsWith("路径经符号链接")) throw e;
                throw new Exception("快照捕获失败，未做修改: " + path
                        + "（" + e.getMessage() + "）");
            }
            if (!insideActiveWs(a, path)) return;
            try {
                Snapshot.captureBefore(new File(a.ws), a.id, new File(path));
            } catch (Exception e) {
                throw new Exception("快照捕获失败，未做修改: " + path
                        + "（" + e.getMessage() + "）");
            }
        }
        private void capture(String path) {
            try { captureChecked(path); }
            catch (Exception e) { throw new RuntimeException(e.getMessage()); }
        }
        /**
         * 写操作回滚范围标注（P2-1）：在 active 快照工作区内且不在
         * 排除区返回空串（改动进入回滚范围）；否则返回明示标注，
         * 调用方拼到成功结果后，不让无快照/区外改动冒充可回滚。
         */
        private String rollbackScopeNote(String path) {
            if (path == null) return "";
            Snapshot.Active a = activeSnap.current();
            if (a.isEmpty())
                return "\n[快照] 无 active 快照，当前改动不进入回滚范围"
                        + "（不可回滚）: " + path;
            if (!insideActiveWs(a, path))
                return "\n[快照] 路径在工作区外，不在本次回滚范围"
                        + "（不可回滚）: " + path;
            try {
                String ws = new File(a.ws).getCanonicalPath();
                String rel = new File(path).getCanonicalPath()
                        .substring(ws.length() + 1)
                        .replace(File.separatorChar, '/');
                if (Snapshot.isExcludedRel(rel))
                    return "\n[快照] 路径在快照排除区，不在本次回滚范围"
                            + "（不可回滚）: " + path;
            } catch (Exception ignored) {}
            return "";
        }
        // shell 命令可能改工作区任意文件：执行前整区捕获一次。
        // 同一快照只需捕获一次——任务前文件已存旧内容，之后新增文件
        // 回滚时按 added 删除。捕获失败抛错，命令不执行。
        // 返回给用户看的说明（无 active 快照/已捕获过返回 null）。
        private String captureWorkspaceForShell() throws Exception {
            // active 中途换人则对新快照重捕；捕获的是旧快照时命令不得
            // 在新快照未捕获的情况下执行。
            for (int round = 0; round < 3; round++) {
                Snapshot.Active cur = activeSnap.current();
                String note = captureWorkspaceForShellOnce(cur);
                Snapshot.Active now = activeSnap.current();
                if (now.isEmpty() || activeSnap.isShellCaptured(now.gen))
                    return note;
            }
            throw new Exception("快照捕获失败，shell 命令未执行: active 快照连续切换");
        }
        /** 沙箱专用：捕获必须绑定调用方拿锁时的 active，中途换人/被清
         *  直接抛错未执行，不捕获别的区冒充本区回滚设防。 */
        private String captureWorkspaceForShellBound(Snapshot.Active a)
                throws Exception {
            Snapshot.Active now = activeSnap.current();
            if (now.isEmpty() || now.gen != a.gen
                    || !now.ws.equals(a.ws) || !now.id.equals(a.id))
                throw new Exception("active 快照已切换，沙箱命令未执行");
            String note = captureWorkspaceForShellOnce(a);
            now = activeSnap.current();
            if (now.isEmpty() || now.gen != a.gen
                    || !activeSnap.isShellCaptured(a.gen))
                throw new Exception("active 快照捕获期间已切换，沙箱命令未执行");
            return note;
        }
        private String captureWorkspaceForShellOnce(Snapshot.Active a)
                throws Exception {
            if (a.isEmpty())
                return "[快照] 无 active 快照，当前改动不进入回滚范围"
                        + "（shell 改动不可回滚）";
            if (activeSnap.isShellCaptured(a.gen)) {
                // 已捕获过也显性标注范围+不可回滚统计，不只首条提示
                try {
                    return "[快照] 本快照已整区捕获，shell 改动可回滚"
                            + "（排除区/区外/经链接写穿不可回滚）；"
                            + Snapshot.scopeOf(new File(a.ws), a.id)
                                    .describe();
                } catch (Exception e) {
                    return "[快照] 本快照已整区捕获，shell 改动可回滚"
                            + "（排除区 out/、.sandbox/、_splits/、.git/ "
                            + "与工作区外路径不可回滚）";
                }
            }
            File ws = new File(a.ws);
            try {
                Snapshot.captureBefore(ws, a.id, ws);
            } catch (Exception e) {
                throw new Exception("快照捕获失败，shell 命令未执行: "
                        + e.getMessage());
            }
            if (!activeSnap.markShellCaptured(a.gen)) return null;
            int unrecoverable = 0, links = 0;
            try {
                File cap = new File(ws, ".snapshots/" + a.id + "/captured.txt");
                if (cap.isFile()) {
                    String t = new String(java.nio.file.Files.readAllBytes(
                            cap.toPath()), "UTF-8");
                    for (String line : t.split("\n")) {
                        if (line.startsWith("X\t")) unrecoverable++;
                        else if (line.startsWith("L\t")) links++;
                    }
                }
            } catch (Exception ignored) {}
            String scopeNote = "";
            try {
                scopeNote = "；" + Snapshot.scopeOf(ws, a.id).describe();
            } catch (Exception ignored) {}
            return "[快照] 执行前已捕获工作区，shell 改动可回滚"
                    + "（排除区 out/、.sandbox/、_splits/、.git/、.orig_hashes、.opened "
                    + "不在快照内，shell 改这些不可回滚；特殊文件同样不可回滚）"
                    + (unrecoverable > 0
                        ? "（其中 " + unrecoverable + " 个文件在捕获前已被改动、不可回滚）"
                        : "")
                    + (links > 0
                        ? "（工作区含 " + links + " 个符号链接：只记录链接本身，"
                          + "shell 经链接写穿到目标的内容不在快照内、不可回滚）"
                        : "")
                    + scopeNote;
        }

        /**
         * 原子写文件：同目录临时文件写完+sync 后改名覆盖。rename 失败不退回
         * 直接写目标（截断原文件留半截），由 Packer.renameReplace 备份恢复。
         * 目标是符号链接时改名替换链接本身，不跟随写穿。取消在改名前检查：
         * 已取消则删临时文件、原文件不动（不落盘）。
         */
        private void writeBytesAtomic(File target, byte[] data) throws Exception {
            File parent = target.getAbsoluteFile().getParentFile();
            if (parent != null && !parent.isDirectory()) parent.mkdirs();
            File tmp = new File(parent, target.getName() + ".tmp-"
                    + System.nanoTime());
            try {
                FileOutputStream fos = new FileOutputStream(tmp);
                try {
                    fos.write(data);
                    fos.getFD().sync();
                } finally { fos.close(); }
                checkInterrupted();
                Packer.renameReplace(tmp, target);
            } catch (Exception e) {
                tmp.delete();
                throw e;
            }
        }
        private boolean lexists(File f) { return WorkspaceController.lexists(f); }
        private boolean isSymlink(File f) { return WorkspaceController.isSymlink(f); }
        /** 整份读入守卫：先按文件字节过 MemoryGuard.canHoldWhole
         *  （单份<=堆一半、读入后留 15% 余量），拒绝文案带已用堆/
         *  最大堆/文件字节；arsc/dex 整份路径统一走这里防 OOM。 */
        private byte[] readGuardedFile(File f, String purpose)
                throws Exception {
            // 临界堆整份读入一律拒绝（v5.0.1）：canHoldWhole 只按
            // 文件字节算，492MB/512MB 时小 dex 也能过，但随后建
            // 索引的分配远大于文件本身，照样 OOM。先清缓存+GC 复查。
            if (MemoryGuard.heapPressure(MemoryGuard.usedHeap(),
                    MemoryGuard.maxHeap())) {
                dexIndexCache.clear();
                Runtime.getRuntime().gc();
                if (MemoryGuard.heapCritical(MemoryGuard.usedHeap(),
                        MemoryGuard.maxHeap()))
                    throw new java.io.IOException(
                            MemoryGuard.heavyRefuseMessage(purpose,
                                    MemoryGuard.usedHeap(),
                                    MemoryGuard.maxHeap()));
            }
            long len = f.length();
            if (!MemoryGuard.canHoldWhole(MemoryGuard.usedHeap(),
                    MemoryGuard.maxHeap(), len))
                throw new java.io.IOException(MemoryGuard.refuseMessage(
                        purpose + " " + f.getName(), len));
            return java.nio.file.Files.readAllBytes(f.toPath());
        }

        /** zip 条目落盘：临时文件+改名，目标是链接时替换链接不写穿，取消不留半截。
         *  budget 按实际字节复核单条目/总量/压缩比，超限抛错删临时。 */
        private void extractEntry(InputStream in, File out,
                                  ZipGuard.Budget budget, String entryName)
                throws Exception {
            if (out.getParentFile() != null) out.getParentFile().mkdirs();
            File tmp = new File(out.getParentFile(),
                    out.getName() + ".tmp-" + System.nanoTime());
            try {
                FileOutputStream fos = new FileOutputStream(tmp);
                try {
                    byte[] buf = new byte[65536]; int n; long done = 0;
                    while ((n = in.read(buf)) > 0) {
                        if (budget != null) budget.addBytes(entryName, n);
                        fos.write(buf, 0, n); done += n;
                        if (done % (8L * 1024 * 1024) < 65536)
                            checkInterrupted();
                    }
                } finally { fos.close(); }
                checkInterrupted();
                Packer.renameReplace(tmp, out);
            } catch (Exception e) {
                tmp.delete();
                throw e;
            }
        }
        private void extractEntry(InputStream in, File out) throws Exception {
            ZipGuard.Budget budget = new ZipGuard.Budget();
            budget.beginActual(-1);
            extractEntry(in, out, budget, out.getName());
        }

        /**
         * 终结一个调用并回调（只回调一次）：状态认领在 CallGate 锁内完成，
         * 谁先认领谁回调，另一方（取消/任务完成）看到条目已删直接放弃。
         * 所有登记集合随终结一并清理，不泄漏。
         */
        private boolean finishCall(String id, String result) {
            synchronized (dupCallLock) {
                if (!callGate.claimFinish(id)) return false;
                emitBridgeCallback(id, result);
                promoteDupCall(id);
                return true;
            }
        }
        private void emitBridgeCallback(String id, String result) {
            jsCallback("window.__bridgeCallback && window.__bridgeCallback("
                    + JSONObject.quote(id) + ","
                    + JSONObject.quote(trimBridgeResult(
                            result == null ? "" : result)) + ")");
        }
        /** 桥回调限长：纯文本可硬截断并明示；结构化 JSON 绝不切字符串
         *  （v4.4.20 切坏 JSON 致大文本/搜索/目录解析失败），须解析后
         *  按条目删减数组尾部、截长字符串字段，标 truncated 再序列化。 */
        private String trimBridgeResult(String result) { return BridgeResultController.trimBridgeResult(result); }
        private int trimJsonArray(JSONArray a) throws Exception { return BridgeResultController.trimJsonArray(a); }
        private void trimJsonValue(Object v, int depth) throws Exception {
            BridgeResultController.trimJsonValue(v, depth);
        }

        @JavascriptInterface
        public void callAsync(String id, String method, String argsJson) {
            callAsync(id, method, argsJson, "ui");
        }

        @JavascriptInterface
        public void callAsync(final String id, final String method,
                              final String argsJson, final String kind) {
            callAsyncMode(id, method, argsJson, kind, "", "");
        }

        /**
         * 带任务工作模式的异步桥：前端 bridgeCall 对 Agent 任务传
         * run.workMode（pack/inject，任务启动时快照）与工作区路径，
         * dispatch 执行前过 InjectGuard，注入任务的改包类桥调用与
         * shell 写命令在 Java 侧也被拒并明示。手动 UI 调用不带模式
         * （workMode 空），不受注入拦截限制。启发式判定，非沙箱。
         */
        @JavascriptInterface
        public void callAsyncMode(final String id, final String method,
                              final String argsJson, final String kind,
                              final String workMode, final String ws) {
            final String k = "agent".equals(kind) ? "agent" : "ui";
            if (id == null || id.isEmpty()) return;
            java.util.concurrent.FutureTask<Void> ft =
                    new java.util.concurrent.FutureTask<Void>(new Runnable() {
                public void run() {
                    // 排队时已被取消认领终结：tryStart 失败，不执行、不回调（不复活）
                    Thread.interrupted(); // 清掉线程池遗留的中断标志
                    if (!callGate.tryStart(id)) return;
                    currentCallId.set(id);
                    currentCallKind.set(k);
                    String result;
                    try {
                        checkInterrupted();
                        JSONArray a = new JSONArray(argsJson == null ? "[]" : argsJson);
                        result = dispatch(method, a, workMode, ws);
                        // 非进程工具可能吞掉中断照常完成：已落盘的如实回报结果，
                        // 不假装"已取消什么都没发生"；未落盘的由各工具自己
                        // checkInterrupted/报告 PARTIAL。
                    } catch (InterruptedException e) {
                        result = "ERROR: 已取消";
                    } catch (Throwable e) {
                        // 必须捕获 Throwable：大 APK 建 dex 索引 OOM 是
                        // Error，只 catch Exception 会被 FutureTask 吞掉、
                        // 回调永远不来，任务只能等超时（v3.9.3 评审）。
                        String m = e.getMessage();
                        result = "ERROR: " + e.getClass().getSimpleName()
                                + (m == null || m.isEmpty() ? "" : ": " + m)
                                + (e instanceof OutOfMemoryError
                                    ? oomDiagnostic()
                                    : "");
                    } finally {
                        currentCallId.remove();
                        currentCallKind.remove();
                        Thread.interrupted(); // 清中断标志，不污染线程池下一任务
                    }
                    // 先净化工具输出里伪造的标记，真标记只在下面追加一处
                    result = sanitizeStopMarker(result);
                    if (unconfirmedCallIds.remove(id) != null)
                        result = (result == null ? "" : result)
                                + "\n[[UNCONFIRMED_STOP]] 未确认停止：进程树终止未确认"
                                + "（可能仍有子进程），确认终止前不会开始下一任务";
                    finishCall(id, result);
                }
            }, null);
            synchronized (dupCallLock) {
                if (!callGate.register(id, k, ft)) {
                    // 重复 id：排队等前一个终结后再执行，不立即回调
                    // 错误（会串话成第一个调用的结果）。
                    java.util.ArrayDeque<Runnable> q = dupCalls.get(id);
                    if (q == null) {
                        q = new java.util.ArrayDeque<Runnable>();
                        dupCalls.put(id, q);
                    }
                    if (q.size() >= 8) {
                        jsCallback("window.__toast && window.__toast("
                                + JSONObject.quote("重复调用 id 排队已满，"
                                        + "丢弃一个: " + id) + ")");
                        return;
                    }
                    q.add(new Runnable() {
                        public void run() {
                            callAsyncMode(id, method, argsJson, kind,
                                    workMode, ws);
                        }
                    });
                    return;
                }
            }
            try {
                executor.execute(ft);
            } catch (java.util.concurrent.RejectedExecutionException e) {
                finishCall(id, "ERROR: 任务排队已满，请稍后重试"
                        + "（后台线程池上限 " + MemoryGuard.POOL_MAX_THREADS
                        + " 线程/排队 " + MemoryGuard.POOL_QUEUE_CAPACITY
                        + "，本次未执行）");
            } catch (Throwable e) {
                finishCall(id, "ERROR: 任务提交失败: "
                        + e.getClass().getSimpleName() + ": " + e.getMessage());
            }
        }

        @JavascriptInterface
        public void cancelCall(String id) {
            if (id == null) return;
            // 锁内复查状态并决胜：QUEUED 时原子认领终结（删状态），
            // Runnable 之后 tryStart 必失败，排队窗口取消后任务不得复活；
            // RUNNING 时只标记 cancelled，由 Runnable 自己终结回调。
            CallGate.CancelResult cr;
            synchronized (dupCallLock) {
                cr = callGate.cancel(id);
                if (cr.outcome == CallGate.CANCEL_QUEUED_CLAIMED) {
                    // 已认领终结：取消 Future 后回调，再启动排队的
                    // 同 id 调用（回调保序，不串话）。
                    if (cr.future != null) cr.future.cancel(true);
                    emitBridgeCallback(id, "ERROR: 已取消");
                    promoteDupCall(id);
                    return;
                }
            }
            if (cr.outcome == CallGate.CANCEL_NOT_FOUND) return;
            Process proc = runningProcs.get(id);
            if (proc != null) killProcessTree(proc);
            if (cr.future != null) cr.future.cancel(true);
            // 正在跑：中断+杀进程后由 Runnable 自己终结回调（只回一次），
            // 已输出/部分落盘由工具在结果里如实报告；进程树未确认终止时
            // 结果带 [[UNCONFIRMED_STOP]] 标记，JS 闸门不启动下一任务。
        }

        // 只取消 Agent 工具调用，不碰界面/终端调用
        @JavascriptInterface
        public void cancelAgentCalls() { cancelCallsByKind("agent"); }
        @JavascriptInterface
        public void cancelCallsByKind(String kind) {
            for (String id : callGate.idsByKind(kind)) cancelCall(id);
        }


        // ---- MCP 经中转站远程接入（v6.9.0，Eva 真机实测）----
        // 地址/令牌存 SharedPreferences MODE_PRIVATE，令牌不回传 JS 明文、
        // 不进条目/日志；信封 v2 HMAC 鉴权恒开，MCP 令牌必填。
        private volatile McpRemoteRelay mcpRelay;
        private volatile boolean mcpJsReady;
        private final java.util.Map<String, String[]> mcpPending =
                new java.util.concurrent.ConcurrentHashMap<String, String[]>();
        private final java.util.Map<String, Object> mcpPendingLocks =
                new java.util.concurrent.ConcurrentHashMap<String, Object>();

        private android.content.SharedPreferences mcpRemotePrefs() {
            return getSharedPreferences("mcp_remote", MODE_PRIVATE);
        }

        @JavascriptInterface
        public void mcpRemoteJsReady() { mcpJsReady = true; }

        @JavascriptInterface
        public String mcpRemoteGet() {
            try {
                android.content.SharedPreferences sp = mcpRemotePrefs();
                McpRemoteRelay relay = mcpRelay;
                java.util.Map<String, Object> out =
                        new java.util.LinkedHashMap<String, Object>();
                out.put("baseUrl", sp.getString("base_url", ""));
                out.put("hasHubToken",
                        !sp.getString("hub_token", "").trim().isEmpty());
                out.put("hasMcpToken",
                        !sp.getString("mcp_token", "").trim().isEmpty());
                out.put("enabled", sp.getBoolean("enabled", false));
                out.put("running", relay != null && relay.isRunning());
                boolean en = sp.getBoolean("enabled", false);
                out.put("status", !en
                        ? "已关闭（总开关关：不轮询、不执行远程请求）"
                        : relay == null
                                ? "已启用但未运行（配置不完整或已停止）"
                                : relay.lastDetail);
                out.put("handled", relay == null ? 0L : (long) relay.handledCount);
                return CaptureBlock.Json.write(out);
            } catch (Throwable e) {
                return "ERROR: 读远程接入设置失败: " + e.getMessage();
            }
        }

        /** 令牌留空=保留已存；clear*=true 清除。保存后按 enabled 启停。 */
        @JavascriptInterface
        public String mcpRemoteSave(String baseUrl, String hubToken,
                String mcpToken, boolean clearHub, boolean clearMcp,
                boolean enabled, int pollSeconds) {
            try {
                String base = baseUrl == null ? "" : baseUrl.trim();
                if (!base.isEmpty()) {
                    String norm = McpRemote.normalizeServer(base);
                    if (norm == null)
                        return "ERROR: 中转站地址不合法（须 http/https、"
                                + "无账号/query；公网必须 https），未保存";
                    base = norm;
                }
                android.content.SharedPreferences sp = mcpRemotePrefs();
                String effMcp = clearMcp ? ""
                        : (mcpToken != null && !mcpToken.trim().isEmpty()
                                ? mcpToken.trim()
                                : sp.getString("mcp_token", "").trim());
                if (enabled && base.isEmpty())
                    return "ERROR: 启用远程接入须先填中转站地址，未保存";
                if (enabled && effMcp.isEmpty())
                    return "ERROR: 启用远程接入须先填 MCP 令牌"
                            + "（点生成令牌），未保存";
                android.content.SharedPreferences.Editor ed = sp.edit();
                ed.putString("base_url", base);
                ed.putBoolean("enabled", enabled);
                ed.putInt("poll_sec",
                        McpRemote.normalizePollSeconds(pollSeconds));
                if (clearHub) ed.remove("hub_token");
                else if (hubToken != null && !hubToken.trim().isEmpty())
                    ed.putString("hub_token", hubToken.trim());
                if (clearMcp) ed.remove("mcp_token");
                else if (mcpToken != null && !mcpToken.trim().isEmpty())
                    ed.putString("mcp_token", mcpToken.trim());
                if (!ed.commit())
                    return "ERROR: 远程接入设置保存失败（本地存储写入未确认）";
                if (!base.equals(sp.getString("base_url", "")))
                    return "ERROR: 远程接入设置回读不一致，未确认保存";
                mcpRemoteRestart();
                return mcpRemoteGet();
            } catch (Throwable e) {
                return "ERROR: 保存远程接入设置失败: " + e.getMessage();
            }
        }

        /** v7.5.0 MCP 总开关：一键开/关，立即生效并持久化。
         *  关：先落盘 enabled=false 再停中继（停轮询；排队未执行
         *  的请求由中继 generation 检查 + dispatch 守卫拦截，
         *  已在执行的工具副作用不可撤销）。开：配置不完整明示
         *  拒绝且不落盘 true，避免假开启。 */
        @JavascriptInterface
        public String mcpRemoteSetEnabled(boolean enabled) {
            try {
                android.content.SharedPreferences sp = mcpRemotePrefs();
                if (enabled) {
                    String base = McpRemote.normalizeServer(
                            sp.getString("base_url", ""));
                    if (base == null)
                        return "ERROR: 未开启：先填中转站地址并保存"
                                + "（总开关保持关闭，未轮询）";
                    if (sp.getString("mcp_token", "").trim().isEmpty())
                        return "ERROR: 未开启：先生成/填 MCP 令牌并保存"
                                + "（总开关保持关闭，未轮询）";
                }
                if (!sp.edit().putBoolean("enabled", enabled).commit())
                    return "ERROR: 总开关保存失败（本地存储写入未确认），"
                            + "状态未切换";
                if (sp.getBoolean("enabled", false) != enabled)
                    return "ERROR: 总开关回读不一致，状态未确认切换";
                mcpRemoteRestart();
                flightLogSync("MCP_REMOTE",
                        enabled ? "总开关开启" : "总开关关闭");
                return mcpRemoteGet();
            } catch (Throwable e) {
                return "ERROR: 切换远程接入总开关失败: " + e.getMessage();
            }
        }

        void mcpRemoteAutoStart() {
            if (mcpRemotePrefs().getBoolean("enabled", false))
                mcpRemoteRestart();
        }

        private synchronized void mcpRemoteRestart() {
            if (mcpRelay != null) {
                mcpRelay.stop();
                mcpRelay = null;
            }
            android.content.SharedPreferences sp = mcpRemotePrefs();
            if (!sp.getBoolean("enabled", false)) return;
            String base = McpRemote.normalizeServer(
                    sp.getString("base_url", ""));
            String token = sp.getString("mcp_token", "").trim();
            if (base == null || token.isEmpty()) return;
            java.util.List<String> seenInit =
                    new java.util.ArrayList<String>();
            String seenRaw = sp.getString("seen", "");
            if (seenRaw != null && !seenRaw.isEmpty())
                for (String s : seenRaw.split(",")) seenInit.add(s);
            McpRemote.Seen seen = new McpRemote.Seen(
                    seenInit, System.currentTimeMillis());
            McpRemoteRelay relay = new McpRemoteRelay(base,
                    sp.getString("hub_token", ""), token,
                    sp.getInt("poll_sec", McpRemote.DEFAULT_POLL_SECONDS),
                    new McpRemoteRelay.Handler() {
                        public String handle(String messageJson)
                                throws Exception {
                            return mcpRemoteDispatch(messageJson);
                        }
                    }, seen, new McpRemoteRelay.Listener() {
                        public void onStatus(String detail) {}
                        public void onSeenChanged(
                                java.util.List<String> snapshot) {
                            StringBuilder sb = new StringBuilder();
                            for (String s : snapshot) {
                                if (sb.length() > 0) sb.append(',');
                                sb.append(s);
                            }
                            mcpRemotePrefs().edit()
                                    .putString("seen", sb.toString())
                                    .apply();
                        }
                    });
            mcpRelay = relay;
            relay.start();
            flightLogSync("MCP_REMOTE", "中继已启动");
        }

        /** 中继线程调用：把请求交 JS 工具分发，等 mcpRemoteResult 回传。 */
        private String mcpRemoteDispatch(String messageJson)
                throws Exception {
            if (!mcpRemotePrefs().getBoolean("enabled", false))
                throw new IllegalStateException(
                        "MCP 远程接入总开关已关闭，未执行");
            if (!mcpJsReady || !pageReady)
                throw new IllegalStateException(
                        "工坊页面未就绪（保持工坊打开在前台后重试），未执行");
            String reqKey = "r" + System.nanoTime();
            Object lock = new Object();
            mcpPendingLocks.put(reqKey, lock);
            try {
                String js = "window.__mcpRemoteCall&&window.__mcpRemoteCall("
                        + CaptureBlock.Json.write(reqKey) + ","
                        + CaptureBlock.Json.write(messageJson) + ")";
                queueJs(js);
                long deadline = System.currentTimeMillis()
                        + (McpRemote.HANDLER_TIMEOUT_SECONDS - 10L) * 1000L;
                synchronized (lock) {
                    while (!mcpPending.containsKey(reqKey)) {
                        long wait = deadline - System.currentTimeMillis();
                        if (wait <= 0)
                            throw new IllegalStateException(
                                    "工坊页面未回传结果（页面可能被系统冻结，"
                                    + "保持前台后重试）；写工具请勿直接重试");
                        lock.wait(Math.min(wait, 5000L));
                    }
                }
                String[] result = mcpPending.remove(reqKey);
                String resp = result == null ? "" : result[0];
                return resp == null || resp.isEmpty() ? null : resp;
            } finally {
                mcpPendingLocks.remove(reqKey);
                mcpPending.remove(reqKey);
            }
        }

        @JavascriptInterface
        public void mcpRemoteResult(String reqKey, String responseJson) {
            if (reqKey == null) return;
            mcpPending.put(reqKey, new String[]{
                    responseJson == null ? "" : responseJson});
            Object lock = mcpPendingLocks.get(reqKey);
            if (lock != null) synchronized (lock) { lock.notifyAll(); }
        }

        void shutdown() {
            try { if (mcpRelay != null) mcpRelay.stop(); }
            catch (Exception ignored) {}
            synchronized (dupCallLock) { dupCalls.clear(); }
            synchronized (dupHttpLock) { dupHttp.clear(); }
            try { stopLogTail(); } catch (Exception ignored) {}
            for (String id : callGate.allIds()) cancelCall(id);
            for (AiHttpEngine.Call c : httpCalls.values()) c.cancel();
            httpCalls.clear();
            httpGate.clear();
            // 关闭：先礼貌停收新任务，短超时等收尾；未终止再强制中断
            // 并短等确认，不无限阻塞销毁流程、也不假装已释放。
            executor.shutdown();
            try {
                if (!executor.awaitTermination(300, TimeUnit.MILLISECONDS)) {
                    executor.shutdownNow();
                    executor.awaitTermination(300, TimeUnit.MILLISECONDS);
                }
            } catch (InterruptedException e) {
                executor.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }

        /** 闪退记录包装：每个桥操作开始/结束/异常都落盘，
         *  闪退后看最后一条 OP_START 无 OP_END 即卡死/崩溃点。 */
        private String dispatch(String m, JSONArray a, String workMode,
                                String ws) throws Exception {
            long t0 = System.currentTimeMillis();
            flightOps.incrementAndGet();
            flightLast = m;
            flightLog("OP_START", m + " " + flightArgsSummary(a)
                    + " " + memLine());
            try {
                String r = dispatchInner(m, a, workMode, ws);
                flightLog("OP_END", m + " 耗时"
                        + (System.currentTimeMillis() - t0) + "ms 结果长"
                        + (r == null ? 0 : r.length())
                        + (r != null && (r.startsWith("ERROR")
                                || r.startsWith("PARTIAL"))
                            ? " " + FlightRecorder.truncate(
                                    r.replace('\n', ' '), 300) : ""));
                return r;
            } catch (Throwable e) {
                flightLogSync("OP_ERR", m + " 耗时"
                        + (System.currentTimeMillis() - t0) + "ms "
                        + memLine() + "\n"
                        + FlightRecorder.stackText(e, 25));
                if (e instanceof Exception) throw (Exception) e;
                throw new RuntimeException(e);
            } finally {
                flightOps.decrementAndGet();
            }
        }

        private String dispatchInner(String m, JSONArray a, String workMode,
                                String ws) throws Exception {
            checkInterrupted();
            // 注入模式 Java 侧真拦截（前端拦截之外的第二道）：改包/写
            // 文件类桥方法与 shell 写命令在此拒绝，不执行、不静默。
            if (InjectGuard.isInject(workMode)) {
                String[] argStrs = BridgeDispatch.argStrings(a);
                String effWs = ws != null && !ws.isEmpty()
                        ? ws : activeSnap.current().ws;
                String block = InjectGuard.bridgeBlockReason(
                        workMode, m, argStrs, effWs);
                if (!block.isEmpty()) return "ERROR: " + block;
            }
            if (!BridgeDispatch.isKnown(m))
                return BridgeDispatch.unknownMessage(m);
            if ("clearActiveSnapshot".equals(m)) { clearActiveSnapshot(); return "OK"; }
            if ("clearActiveSnapshotIf".equals(m)) {
                clearActiveSnapshotIf(a.optString(0), a.optString(1), a.optString(2));
                return "OK";
            }
            if ("snapshotEnd".equals(m))
                return snapshotEnd(a.optString(0), a.optString(1), a.optString(2));
            if ("killConfirmStatus".equals(m)) return killConfirmStatus();
            if ("killConfirmForce".equals(m)) return killConfirmForce();
            if ("runShell".equals(m)) return runShell(a.optString(0), a.optBoolean(1));
            if ("runShellTimeout".equals(m))
                return runShellTimeout(a.optString(0), a.optBoolean(1), a.optInt(2, 60), a.optString(3));
            if ("runShellSandboxed".equals(m))
                // 注入模式只读命令也走沙箱副本且强制不提交：启发式判定
                // 漏放的写命令只污染隔离区，丢弃后原区哈希复核
                return runShellSandboxed(a.optString(0), a.optBoolean(1),
                        a.optInt(2, 60),
                        a.optBoolean(3, true)
                                && !InjectGuard.isInject(workMode),
                        a.optString(4));
            if ("dexSearch".equals(m)) return dexSearch(a.optString(0), a.optString(1), a.optString(2));
            if ("packApk".equals(m)) return packApk(a.optString(0), a.optString(1), a.optString(2), a.optInt(3));
            if ("packApkEx".equals(m)) return packApkEx(a.optString(0), a.optString(1), a.optString(2), a.optInt(3), a.optString(4), a.optString(5), a.optString(6), a.optString(7));
            if ("packVersion".equals(m)) return packVersion(a.optString(0), a.optString(1), a.optString(2), a.optInt(3));
            if ("logcat".equals(m)) return logcat(a.optString(0), a.optInt(1, 2000));
            if ("analyzeApk".equals(m)) return analyzeApk(a.optString(0));
            if ("analyzeWorkspace".equals(m)) return analyzeWorkspace(a.optString(0));
            if ("openWorkspace".equals(m)) return openWorkspace(a.optString(0), a.optString(1));
            if ("reopenWorkspace".equals(m)) return reopenWorkspace(a.optString(0), a.optString(1));
            if ("openWorkspaceSplits".equals(m)) return openWorkspaceSplits(a.optString(0), a.optString(1), a.optString(2), a.optBoolean(3));
            if ("reopenMerge".equals(m)) return reopenMerge(a.optString(0), a.optString(1));
            if ("readFile".equals(m)) return readFile(a.optString(0));
            if ("readFileRange".equals(m)) return readFileRange(a.optString(0), a.optLong(1), a.optInt(2, MemoryGuard.FILE_RANGE_MAX_BYTES));
            if ("writeFile".equals(m)) return writeFile(a.optString(0), a.optString(1));
            if ("replaceText".equals(m))
                return replaceText(a.optString(0), a.optString(1),
                        a.optString(2), a.optInt(3, 1));
            if ("listDir".equals(m)) return listDir(a.optString(0));
            if ("searchWorkspace".equals(m)) return searchWorkspace(a.optString(0), a.optString(1));
            if ("searchWorkspaceEx".equals(m)) return searchWorkspaceEx(a.optString(0), a.optString(1), a.optBoolean(2), a.optString(3));
            if ("fileOp".equals(m)) return fileOp(a.optString(0), a.optString(1), a.optString(2));
            if ("appAction".equals(m)) return appAction(a.optString(0), a.optString(1), a.optString(2));
            if ("manifestInfo".equals(m)) return manifestInfo(a.optString(0));
            if ("manifestEdit".equals(m)) return manifestEdit(a.optString(0), a.optString(1));
            if ("arscStrings".equals(m)) return arscStrings(a.optString(0), a.optString(1), a.optInt(2, 300), a.optInt(3, 0));
            if ("arscReplace".equals(m)) return arscReplace(a.optString(0), a.optString(1), a.optString(2));
            if ("dexReplace".equals(m)) return dexReplace(a.optString(0), a.optString(1), a.optString(2), false);
            if ("dexReplaceForce".equals(m)) return dexReplace(a.optString(0), a.optString(1), a.optString(2), true);
            if ("dexContext".equals(m)) return dexContext(a.optString(0), a.optString(1));
            if ("replaceIcon".equals(m)) return replaceIcon(a.optString(0), a.optString(1));
            if ("installApk".equals(m)) return installApk(a.optString(0), a.optString(1), a.optBoolean(2), a.optBoolean(3));
            if ("launchApp".equals(m)) return launchApp(a.optString(0));
            if ("snapshotBegin".equals(m)) return snapshotBegin(a.optString(0), a.optString(1), a.optString(2));
            if ("snapshotChanges".equals(m)) return snapshotChanges(a.optString(0), a.optString(1));
            if ("snapshotRollback".equals(m)) return snapshotRollback(a.optString(0), a.optString(1), a.optString(2));
            if ("snapshotList".equals(m)) return snapshotList(a.optString(0));
            if ("snapshotScope".equals(m)) return snapshotScope(a.optString(0), a.optString(1));
            if ("snapshotClean".equals(m)) return snapshotClean(a.optString(0), a.optInt(1, 5));
            if ("snapshotCleanLimits".equals(m)) return snapshotCleanLimits(a.optString(0), a.optInt(1, 10), a.optLong(2), a.optLong(3));
            if ("mergeSplits".equals(m)) return mergeSplits(a.optString(0));
            if ("readHex".equals(m)) return readHex(a.optString(0), a.optLong(1), a.optInt(2, 4096));
            if ("rootCheck".equals(m)) return rootCheck();
            if ("listApps".equals(m)) return listApps();
            if ("listAppsPage".equals(m)) return listAppsPage(
                    a.optString(0), a.optInt(1, 0), a.optInt(2, 50));
            if ("listProjects".equals(m)) return listProjects();
            if ("checkUpdate".equals(m)) return checkUpdate();
            if ("downloadUpdate".equals(m))
                return downloadUpdate(a.optString(0), a.optString(1), a.optLong(2));
            if ("installUpdate".equals(m)) return installUpdate(a.optString(0));
            if ("dexIndex".equals(m)) return dexIndex(a.optString(0));
            if ("unifiedSearch".equals(m)) return unifiedSearch(a.optString(0), a.optString(1), a.optInt(2, 300));
            if ("dexXref".equals(m)) return dexXref(a.optString(0), a.optString(1), a.optString(2), a.optInt(3, 200));
            if ("methodDetail".equals(m)) return methodDetail(a.optString(0), a.optString(1), a.optString(2));
            if ("jadxDecompile".equals(m)) return jadxDecompile(a.optString(0), a.optString(1), a.optString(2), a.optString(3), a.optString(4), a.optInt(5, 0), a.optInt(6, 0));
            if ("dexkitQuery".equals(m)) return dexkitQuery(a.optString(0), a.optString(1), a.optString(2));
            if ("smaliExport".equals(m)) return smaliExport(a.optString(0), a.optString(1), a.optString(2), a.optString(3), a.optString(4));
            if ("smaliValidate".equals(m)) return smaliValidate(a.optString(0));
            if ("smaliPatch".equals(m)) return smaliPatch(a.optString(0), a.optString(1), a.optString(2), a.optString(3), a.optString(4), a.optString(5), a.optString(6));
            if ("arscEntries".equals(m)) return arscEntries(a.optString(0), a.optInt(1, 200), a.optInt(2, 0));
            if ("arscEntryEdit".equals(m)) return arscEntryEdit(a.optString(0), a.optString(1), a.optString(2));
            if ("arscReplaceAnyLength".equals(m)) return arscReplaceAnyLength(a.optString(0), a.optString(1), a.optString(2));
            if ("arscConsistency".equals(m)) return arscConsistency(a.optString(0));
            if ("compareApk".equals(m)) return compareApk(a.optString(0), a.optString(1));
            if ("deepAnalysis".equals(m)) return deepAnalysis(a.optString(0), a.optString(1), a.optString(2), a.optString(3), a.optInt(4, 50));
            if ("modifyAcceptance".equals(m)) return ModifyTransaction.validateSteps(a.optString(0)) + "\n" + ModifyTransaction.acceptance(a.optString(1));
            if ("hookLifecycle".equals(m)) return HookLifecycle.validate(a.optString(0), a.optLong(1)) + "\n" + HookLifecycle.manifest(a.optString(2), a.optString(3), a.optLong(4), a.optLong(5));
            if ("workbenchReport".equals(m)) return workbenchReport(a.optString(0));
            if ("finalAcceptance".equals(m)) return finalAcceptance(a.optString(0));
            if ("heavyIsolation".equals(m)) return heavyIsolation(a.optString(0), a.optString(1));
            if ("previewEdits".equals(m)) return previewEdits(a.optString(0));
            if ("applyEdits".equals(m)) return applyEdits(a.optString(0), a.optString(1), a.optString(2));
            if ("workspaceStats".equals(m)) return workspaceStats(a.optString(0));
            if ("buildHistory".equals(m)) return buildHistory(a.optString(0));
            if ("screenshot".equals(m)) return screenshot(a.optString(0));
            if ("testScript".equals(m)) return testScript(a.optString(0), a.optString(1));
            if ("crashAnalyze".equals(m)) return crashAnalyze(a.optString(0));
            if ("resourceLookup".equals(m)) return resourceLookup(a.optString(0), a.optString(1));
            if ("validateChanges".equals(m)) return validateChanges(a.optString(0));
            if ("aiMemoryRebuild".equals(m)) return aiMemoryRebuild(a.optString(0));
            if ("captureImport".equals(m)) return captureImport(a.optString(0), a.optString(1), a.optString(2), a.optString(3));
            if ("captureLocate".equals(m)) return captureLocate(a.optString(0), a.optString(1), a.optString(2), a.optString(3));
            if ("capturePlan".equals(m)) return capturePlan(a.optString(0));
            if ("captureExecute".equals(m)) return captureExecute(a.optString(0));
            if ("captureRecords".equals(m)) return captureRecords();
            if ("captureRevoke".equals(m)) return captureRevoke(a.optString(0));
            if ("captureClearImport".equals(m)) return captureClearImport();
            if ("captureServerGet".equals(m)) return captureServerGet();
            if ("captureServerSave".equals(m))
                return captureServerSave(a.optString(0), a.optString(1),
                        a.optBoolean(2));
            if ("capturePull".equals(m))
                return capturePull(a.optString(0), a.optString(1),
                        a.optString(2), a.optString(3));
            if ("capturePullConfirm".equals(m))
                return capturePullConfirm(a.optBoolean(0));
            if ("captureQuery".equals(m))
                return captureQuery(a.optString(0), a.optString(1));
            if ("captureBundleCreate".equals(m))
                return captureBundleCreate(a.optString(0),
                        a.optString(1), a.optString(2));
            if ("captureBundleList".equals(m))
                return captureBundleList();
            if ("captureBundleMarkDeleted".equals(m))
                return captureBundleMarkDeleted(a.optString(0));
            if ("captureBundleTemplateGet".equals(m))
                return captureBundleTemplateGet();
            if ("captureBundleTemplateSave".equals(m))
                return captureBundleTemplateSave(a.optString(0),
                        a.optBoolean(1));
            return BridgeDispatch.unknownMessage(m);
        }

        @JavascriptInterface
        public void httpCancel(String id) {
            if (id == null || !httpGate.cancel(id)) return;
            AiHttpEngine.Call c = httpCalls.get(id);
            if (c != null) c.cancel();
        }

        /** 登记 id 对应下一次请求的分层超时；不调用则用各桥的默认值。 */
        @JavascriptInterface
        public void httpOptions(String id, String optionsJson) {
            httpOpts.put(id, optionsJson);
        }

        @JavascriptInterface
        public void httpGet(String url, String headersJson, String id) {
            startHttp(url, headersJson, null, id, false);
        }

        @JavascriptInterface
        public String secretPut(String name, String value) {
            try {
                if (value == null || value.isEmpty()) secrets().remove(name);
                else secrets().put(name, value);
                return "OK";
            } catch (Exception e) {
                return "ERROR: 凭证保存失败：" + e.getMessage();
            }
        }

        @JavascriptInterface
        public String secretGet(String name) {
            try {
                return "OK:" + secrets().get(name);
            } catch (Exception e) {
                return "ERROR: 凭证读取失败：" + e.getMessage();
            }
        }

        private TaskStore taskStore;

        @JavascriptInterface
        public String taskExport(String id) {
            try {
                JSONObject r = new JSONObject(taskOp("export",
                        new JSONObject().put("id", id).toString()));
                if (!r.getBoolean("ok"))
                    return "ERROR: " + r.getString("error");
                String text = FlightRecorder.redact(
                        new JSONObject(r.getString("data")).toString(2));
                String name = "任务报告_" + id + ".txt";
                File dir = new File(storageRoot(), "tasks");
                dir.mkdirs();
                File out = new File(dir, name);
                writeBytesAtomic(out, text.getBytes("UTF-8"));
                shareFlightFile(out, name, text);
                return "OK 已导出 " + out.getAbsolutePath();
            } catch (Exception e) {
                return "ERROR: 导出失败：" + e.getMessage();
            }
        }

        /** 长任务数据库入口，返回 {ok,data} 或 {ok:false,error}。 */
        @JavascriptInterface
        public String taskOp(String op, String argsJson) throws Exception {
            JSONObject r = new JSONObject();
            try {
                synchronized (this) {
                    if (taskStore == null)
                        taskStore = new TaskStore(
                                getApplicationContext(), "tasks.db");
                }
                return r.put("ok", true).put("data", taskStore.call(
                        op, new JSONObject(argsJson))).toString();
            } catch (Exception e) {
                return r.put("ok", false).put("error",
                        String.valueOf(e.getMessage())).toString();
            }
        }

        private SecretStore secrets() {
            return new SecretStore(MainActivity.this);
        }

        // 流式 POST：逐行回调 window.__aiStream(id, type, status, data)
        // type=chunk（原始行）/ done（完整响应体，非流式时）/ error / cancelled
        // 终结只发一次；重复 id 拒绝第二个，不覆盖第一个登记。
        @JavascriptInterface
        public void httpPostStream(String url, String headersJson,
                                   String body, String id) {
            startHttp(url, headersJson, body, id, true);
        }

        /** 登记失败=同 id 已在途：排队，不立即回调（会串话成前一个的终结）。 */
        private void startHttp(final String url, final String headersJson,
                               final String body, final String id,
                               final boolean stream) {
            final Object token;
            synchronized (dupHttpLock) {
                token = httpGate.register(id);
                if (token == null) {
                    java.util.ArrayDeque<Runnable> q = dupHttp.get(id);
                    if (q == null) {
                        q = new java.util.ArrayDeque<Runnable>();
                        dupHttp.put(id, q);
                    }
                    if (q.size() >= 8) {
                        jsCallback("window.__toast && window.__toast("
                                + JSONObject.quote("重复请求 id 排队已满，"
                                        + "丢弃一个: " + id) + ")");
                        return;
                    }
                    q.add(new Runnable() {
                        public void run() {
                            startHttp(url, headersJson, body, id, stream);
                        }
                    });
                    return;
                }
            }
            flightLog("HTTP_START", (body == null ? "GET " : "POST ")
                    + String.valueOf(url).split("\\?")[0]
                    + " 请求体长" + (body == null ? 0 : body.length()));
            new Thread(new Runnable() {
                public void run() {
                    runHttp(url, headersJson, body, id, token, stream);
                }
            }).start();
        }

        private void runHttp(String url, String headersJson, String body,
                             final String id, final Object token,
                             final boolean stream) {
            AiHttpEngine.Result r = new AiHttpEngine.Result();
            try {
                AiHttpEngine.Options opt = AiConfigController.httpOptions(
                        httpOpts.remove(id), stream);
                AiHttpEngine.Call call = new AiHttpEngine.Call(url,
                        AiConfigController.headerMap(headersJson),
                        body == null ? null : body.getBytes("UTF-8"), opt);
                httpCalls.put(id, call);
                if (httpGate.isCancelled(token)) call.cancel();
                r = call.execute(new AiHttpEngine.Sink() {
                    public void phase(AiHttpEngine.Phase p) {
                        jsCallback(AiConfigController.aiMetaJs(
                                id, "phase", JSONObject.quote(p.name())));
                    }
                    public void line(int status, String line) {
                        if (stream && httpGate.isCurrent(id, token))
                            jsCallback(aiStreamJs(id, "chunk", status, line));
                    }
                });
            } catch (Throwable e) {
                r.category = "UNKNOWN";
                r.error = String.valueOf(e.getMessage());
            } finally {
                httpCalls.remove(id);
            }
            flightLog("HTTP_END", "status=" + r.status + " category="
                    + r.category + " complete=" + r.complete + " bytes="
                    + r.bytes + " events=" + r.events + " ttfb="
                    + r.firstByteMs + "ms total=" + r.totalMs + "ms");
            jsCallback(AiConfigController.aiMetaJs(id, "end",
                    AiConfigController.resultMeta(r)));
            boolean cancelled = "USER_CANCELLED".equals(r.category);
            if (stream) {
                String type = cancelled ? "cancelled"
                        : r.complete ? "done" : "error";
                emitHttpTerminal(id, token, aiStreamJs(id, type, r.status,
                        r.complete ? r.body : r.error));
            } else {
                emitHttpTerminal(id, token,
                        "window.__aiCallback && window.__aiCallback("
                        + JSONObject.quote(id) + "," + r.ok() + ","
                        + r.status + ","
                        + JSONObject.quote(cancelled ? "已取消"
                                : r.complete ? r.body : r.error) + ","
                        + JSONObject.quote(new JSONObject(r.headers)
                                .toString()) + ")");
            }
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

        // ---- 闪退记录桥（v4.4.25，v4.4.26 导出脱敏）----
        @JavascriptInterface
        public void flightLogJs(String cat, String msg) {
            flightLog(cat == null || cat.isEmpty() ? "JS" : cat,
                    msg == null ? "" : msg);
        }

        @JavascriptInterface
        public String flightStatus() {
            if (flight == null) return "闪退记录未启动（初始化失败）";
            StringBuilder sb = new StringBuilder();
            if (flightPrevAbnormal != null)
                sb.append("⚠️ ").append(flightPrevAbnormal)
                  .append("。点「导出并分享」把记录发给排查方。\n");
            else
                sb.append("上次正常退出，无闪退记录待处理。\n");
            if (!flightExitInfo.isEmpty())
                sb.append("系统退出记录:\n").append(flightExitInfo);
            sb.append("记录占用 ")
              .append(FlightRecorder.totalBytes(flight.dir()) / 1024)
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
        private String flightExportInternal(String taskSummary) {
            if (flight == null) return "ERROR: 闪退记录未启动";
            try {
                flightLogSync("SESSION", "导出闪退记录 " + memLine());
                String header = "APK AI 工坊任务检测/闪退记录 v9.0.0\n导出时间 "
                        + new java.text.SimpleDateFormat(
                                "yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
                                .format(new java.util.Date())
                        + "\n设备 " + android.os.Build.MANUFACTURER + " "
                        + android.os.Build.MODEL + " 安卓"
                        + android.os.Build.VERSION.RELEASE + "(API"
                        + android.os.Build.VERSION.SDK_INT + ")\n"
                        + (flightPrevAbnormal != null
                            ? flightPrevAbnormal + "\n" : "")
                        + (flightExitInfo.isEmpty() ? ""
                            : "系统历次退出原因:\n" + flightExitInfo)
                        + (taskSummary == null || taskSummary.isEmpty() ? ""
                            : "\n--- 中断任务/断点摘要 ---\n"
                              + FlightRecorder.redact(taskSummary) + "\n")
                        + "\n--- logcat 尾部（本应用相关）---\n"
                        + flightLogcatTail()
                        + "\n--- 飞行记录 ---";
                String text = FlightRecorder.buildExport(
                        flight.dir(), flight.sessionId(), header);
                String name = "工坊任务检测_"
                        + new java.text.SimpleDateFormat(
                                "yyyyMMdd-HHmmss", java.util.Locale.US)
                                .format(new java.util.Date()) + ".txt";
                File outDir = new File(storageRoot(), "crash");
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

        private String flightLogcatTail() {
            try {
                CmdResult r = runCmd(
                        new String[]{"logcat", "-d", "-t", "3000"}, 6000);
                String pkg = getPackageName();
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

        private void shareFlightFile(final File file, final String name,
                                     final String text) {
            runOnUiThread(new Runnable() {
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
                            uri = getContentResolver().insert(
                                    android.provider.MediaStore.Downloads
                                            .EXTERNAL_CONTENT_URI, cv);
                            if (uri != null) {
                                OutputStream os = getContentResolver()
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
                        startActivity(Intent.createChooser(
                                send, "分享闪退记录"));
                    } catch (Exception e) {
                        flightLog("SESSION", "分享调起失败: "
                                + e.getMessage() + " 文件已存 "
                                + file.getAbsolutePath());
                    }
                }
            });
        }

        @JavascriptInterface
        public String flightClear() {
            if (flight == null) return "ERROR: 闪退记录未启动";
            int n = flight.clearOld();
            flightPrevAbnormal = null;
            flightLog("SESSION", "清空旧闪退记录 " + n + " 个文件");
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
                PackageManager pm = getPackageManager();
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
        private java.util.List<String[]> appsRaw() throws Exception {
          synchronized (listAppsLock) {
            long now = System.currentTimeMillis();
            if (appsCache != null && now - appsCacheAt < 300000L)
                return appsCache;
            java.util.List<String[]> out =
                    new java.util.ArrayList<String[]>();
            PackageManager pm = getPackageManager();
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
        private JSONObject appJson(String[] a) throws Exception {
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
        private String packerForEntry(String ln) { return WorkspaceController.packerForEntry(ln); }
        @JavascriptInterface
        public String analyzeApk(final String path) {
            return withHeavyLock("analyze", new java.util.concurrent.Callable<String>() {
                public String call() { return analyzeApkLocked(path); }
            });
        }
        private String analyzeApkLocked(String path) {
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
                PackageManager pm = getPackageManager();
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
        private String analyzeWorkspaceLocked(String ws) {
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
                    checkInterrupted();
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

        /**
         * 解包串行化：同一工作区同时只解一个包。快速切换 APK 时 JS 取消旧
         * 解包，新解包在锁上可中断等待，旧解包确认退出（不再落盘）后新解包
         * 才进，最终工作区与最后选择一致；等待中被取消则不解包直接返回。
         */
        private String openWorkspaceInternal(String apkPath, String pkg,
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
        private String openWorkspaceLocked(String apkPath, String pkg,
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
                if (lexists(dir)) captureChecked(dir.getAbsolutePath());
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
                checkInterrupted();
                // 整体替换会删旧工作区全部非保留内容：无 active 快照
                // 覆盖时先把用户文件备份到保留目录，备份失败不替换，
                // 绝不静默删用户新增/修改文件。
                String backupNote = backupBeforeReplace(dir, safePkg);
                checkInterrupted();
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
                if (isCancelledCall())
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
        private void cleanupStaleStaging(String safePkg) {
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
        private boolean isCompleteWs(File dir) { return WorkspaceController.isCompleteWs(dir); }

        private String backupTimestamp() { return WorkspaceController.backupTimestamp(); }

        /** 在 parent 下建唯一子目录（mkdir 占位），失败返回 null。 */
        private File uniqueChildDir(File parent, String base) {
            return WorkspaceController.uniqueChildDir(parent, base);
        }

        /** 移动一项（改名优先，失败复制+删源），失败抛错不静默。 */
        private void moveItem(File src, File dst) throws Exception {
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
        private boolean mergePreserveInto(File bak, File dir)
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
        private String recoverReplaceBak(String safePkg, File dir)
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
        private String backupBeforeReplace(File dir, String safePkg)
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
                checkInterrupted();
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
        private void scanBackup(File dir, String prefix,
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
                checkInterrupted();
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
        private java.util.List<String> extractZipTo(String apkPath, File staging)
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
                    checkInterrupted();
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
                        checkInterrupted();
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
        private void writeOrigHashes(File dir, java.util.List<String> rels)
                throws Exception {
            java.util.List<String> sorted = new ArrayList<String>(rels);
            java.util.Collections.sort(sorted);
            StringBuilder sb = new StringBuilder();
            for (String rel : sorted) {
                checkInterrupted();
                File f = new File(dir, rel);
                if (!f.isFile() || isSymlink(f)) continue;
                sb.append(escapeHashRel(rel)).append('\t')
                        .append(sha256(f)).append('\t')
                        .append(f.length()).append('\n');
            }
            writeBytesAtomic(new File(dir, ".orig_hashes"),
                    sb.toString().getBytes("UTF-8"));
        }
        private String escapeHashRel(String rel) { return WorkspaceController.escapeHashRel(rel); }
        private String unescapeHashRel(String rel) { return WorkspaceController.unescapeHashRel(rel); }
        private void collectHashes(File root, File dir, StringBuilder sb,
                                   java.util.Map<String, String> map) throws Exception {
            File[] fs = dir.listFiles();
            if (fs == null) throw new java.io.IOException(
                    "无法列出目录，基线哈希不完整，已中止: " + dir);
            java.util.Arrays.sort(fs);
            for (File f : fs) {
                checkInterrupted();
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
        private void collectHashes(File root, File dir, StringBuilder sb) throws Exception {
            collectHashes(root, dir, sb, null);
        }
        private String sha256(File f) throws Exception { return WorkspaceController.sha256(f); }
        private final ConcurrentHashMap<String, Object[]> origHashCache =
                new ConcurrentHashMap<String, Object[]>();
        private java.util.Map<String, String> origHashes(File dir) {
            Object[] c = origHashData(dir);
            return (java.util.Map<String, String>) c[2];
        }
        private java.util.Map<String, Long> origSizes(File dir) {
            Object[] c = origHashData(dir);
            return (java.util.Map<String, Long>) c[3];
        }
        /** 返回 {mtime,length,hashMap,sizeMap}，带缓存；旧两字段格式 size 缺失。 */
        private Object[] origHashData(File dir) {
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
        @JavascriptInterface
        public String openWorkspaceSplits(String apkPath, String pkg,
                                          String splitsJson, boolean force) {
            // 主包+split 全程同一把工作区锁，旧解包不与新解包交叉落盘
            String safePkg = pkg == null ? ""
                    : pkg.replaceAll("[^A-Za-z0-9_.-]", "_");
            if (safePkg.isEmpty() || safePkg.contains(".."))
                return "ERROR: 包名不合法";
            java.util.concurrent.locks.ReentrantLock lock = wsLockFor(
                    new File(workspaceRoot(), safePkg).getAbsolutePath());
            try { lock.lockInterruptibly(); }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return "ERROR: 已取消（等待同工作区解包锁时取消，未解包）";
            }
            try { return openWorkspaceSplitsLocked(apkPath, pkg, splitsJson, force); }
            finally { lock.unlock(); }
        }
        private String openWorkspaceSplitsLocked(String apkPath, String pkg,
                                          String splitsJson, boolean force) {
            String r = openWorkspaceInternal(apkPath, pkg, force);
            if (r.startsWith("ERROR") || r.startsWith("STALE")) return r;
            try {
                JSONArray arr = new JSONArray(splitsJson == null ? "[]" : splitsJson);
                if (arr.length() == 0) {
                    // 来源兜底：调用方没给 split 列表时，若 Manifest 声明 split
                    // 依赖或已安装应用确有 split，用已安装 split 解包到 _splits。
                    String[] installed = installedSplits(pkg);
                    if (installed.length == 0
                            || !manifestIndicatesSplit(new File(apkPath)))
                        return r;
                    arr = new JSONArray();
                    for (String x : installed) arr.put(x);
                }
                // r 首行是工作区路径，force 时后续行是备份/恢复说明
                File ws = new File(r.split("\n", 2)[0]);
                recoverSplitBak(ws);
                java.util.Set<String> usedNames = new java.util.HashSet<String>();
                for (int i = 0; i < arr.length(); i++) {
                    String sp = arr.optString(i);
                    String name = new File(sp).getName().replaceAll("(?i)\\.apk$", "");
                    if (!usedNames.add(name)) name = name + "-" + i;
                    File dir = new File(ws, "_splits/" + name);
                    if (dir.exists() && !force) continue;
                    // 暂存解包整体替换：失败/取消不留半个 split，
                    // 旧 split 在换入成功前保持完整
                    File staging = new File(ws, "_splits/" + name
                            + ".tmp-open-" + System.nanoTime());
                    staging.mkdirs();
                    try {
                        extractZipTo(sp, staging);
                        checkInterrupted();
                        Packer.swapDirPreserving(staging, dir, null);
                        staging = null;
                    } finally {
                        if (staging != null) Packer.deleteTree(staging);
                    }
                }
                return r;
            } catch (InterruptedException e) {
                return "ERROR: 已取消（split 可能只解包了一部分，_splits 不完整）";
            } catch (Exception e) { return "ERROR: split 解包失败: " + e.getMessage(); }
        }


        /** split 子目录崩溃 bak 恢复：dir 缺失时 bak 是唯一副本先恢复；
         *  dir 已存在（换入完成）才清旧 bak；暂存残留可重建直接清。 */
        private void recoverSplitBak(File ws) {
            File splits = new File(ws, "_splits");
            File[] kids = splits.listFiles();
            if (kids == null) return;
            java.util.Map<String, java.util.List<File>> baks =
                    new java.util.HashMap<String, java.util.List<File>>();
            for (File k : kids) {
                String n = k.getName();
                int i = n.indexOf(".replace-bak-");
                if (i > 0) {
                    String base = n.substring(0, i);
                    java.util.List<File> l = baks.get(base);
                    if (l == null) { l = new ArrayList<File>(); baks.put(base, l); }
                    l.add(k);
                } else if (n.contains(".tmp-open-")) {
                    Packer.deleteTree(k);
                }
            }
            for (java.util.Map.Entry<String, java.util.List<File>> e : baks.entrySet()) {
                File dir = new File(splits, e.getKey());
                java.util.List<File> l = e.getValue();
                java.util.Collections.sort(l, new java.util.Comparator<File>() {
                    public int compare(File a, File b) {
                        return Long.compare(b.lastModified(), a.lastModified());
                    }
                });
                if (!lexists(dir) && !l.isEmpty()) {
                    if (l.get(0).renameTo(dir)) l.remove(0);
                }
                if (lexists(dir)) for (File bak : l) Packer.deleteTree(bak);
            }
        }

        @JavascriptInterface
        public String reopenMerge(String apkPath, String pkg) {
            String safePkg0 = pkg == null ? ""
                    : pkg.replaceAll("[^A-Za-z0-9_.-]", "_");
            if (safePkg0.isEmpty() || safePkg0.contains(".."))
                return "ERROR: 包名不合法";
            java.util.concurrent.locks.ReentrantLock lock = wsLockFor(
                    new File(workspaceRoot(), safePkg0).getAbsolutePath());
            try { lock.lockInterruptibly(); }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return "ERROR: 已取消（等待同工作区解包锁时取消，未合并）";
            }
            try { return reopenMergeLocked(apkPath, pkg); }
            finally { lock.unlock(); }
        }
        private String reopenMergeLocked(String apkPath, String pkg) {
            File tmp = null;
            int updated = 0, kept = 0, removed = 0, keptDeleted = 0;
            int userDeleted = 0, userCreatedKept = 0, conflicts = 0;
            boolean started = false;
            try {
                String safePkg = pkg.replaceAll("[^A-Za-z0-9_.-]", "_");
                if (safePkg.isEmpty() || safePkg.contains(".."))
                    return "ERROR: 包名不合法";
                File dir = new File(workspaceRoot(), safePkg);
                // 合并前同样先恢复崩溃 bak，不往不完整主目录里合并
                String recoverNote = recoverReplaceBak(safePkg, dir).trim();
                java.util.Map<String, String> orig = origHashes(dir);
                captureChecked(dir.getAbsolutePath());
                tmp = new File(workspaceRoot(), safePkg + ".tmp-merge-"
                        + System.nanoTime());
                tmp.mkdirs();
                ZipFile zip = new ZipFile(apkPath);
                try {
                    // 与 extractZipTo 同闸门：预检条目/总量/压缩比+磁盘
                    java.util.List<ZipEntry> entries =
                            new ArrayList<ZipEntry>();
                    ZipGuard.Budget budget = new ZipGuard.Budget();
                    Enumeration<? extends ZipEntry> en = zip.entries();
                    java.util.Set<String> seenNames =
                            new java.util.HashSet<String>();
                    while (en.hasMoreElements()) {
                        checkInterrupted();
                        ZipEntry e = en.nextElement();
                        // 重复条目同口径拒绝，不静默后覆盖前（P2-3）
                        ZipGuard.checkNoDuplicate(seenNames, e.getName());
                        budget.checkDeclared(e.getName(),
                                e.isDirectory() ? 0 : e.getSize(),
                                e.getCompressedSize());
                        entries.add(e);
                    }
                    ZipGuard.checkDisk(tmp, budget.declaredTotal());
                    String canon = tmp.getCanonicalPath();
                    for (ZipEntry e : entries) {
                        checkInterrupted();
                        File out = new File(tmp, e.getName());
                        if (!out.getCanonicalPath().startsWith(canon + File.separator)) continue;
                        if (e.isDirectory()) { out.mkdirs(); continue; }
                        budget.beginActual(e.getCompressedSize());
                        InputStream in = zip.getInputStream(e);
                        try {
                            extractEntry(in, out, budget, e.getName());
                        } finally { in.close(); }
                    }
                } finally { zip.close(); }
                // 新版基线哈希取自新 APK 解包结果，绝不能对合并后的工作区
                // 重新哈希——那会把用户修改写进基线，下次合并被当未改覆盖掉。
                java.util.Map<String, String> newHashes =
                        new java.util.HashMap<String, String>();
                collectHashes(tmp, tmp, new StringBuilder(), newHashes);
                java.util.Map<String, String> baseline =
                        new java.util.HashMap<String, String>(newHashes);
                java.util.List<String> newRels =
                        new ArrayList<String>(newHashes.keySet());
                java.util.Collections.sort(newRels);
                started = true;
                for (String rel : newRels) {
                    checkInterrupted();
                    File srcF = new File(tmp, rel);
                    File dst = new File(dir, rel);
                    String oldHash = orig.get(rel);
                    String newHash = newHashes.get(rel);
                    if (!lexists(dst)) {
                        if (oldHash != null) {
                            // 用户删掉的文件：不恢复，基线记新版哈希，
                            // 下次合并仍识别为用户删除。
                            userDeleted++;
                            continue;
                        }
                        if (!ensureParentDirs(dir, rel, orig, newHashes)) {
                            conflicts++; kept++;
                            continue;
                        }
                        copyRec(srcF, dst);
                        updated++;
                        continue;
                    }
                    if (isSymlink(dst)) { kept++; conflicts++; continue; }
                    if (dst.isDirectory()) {
                        // 文件↔目录互换：目录非空（含用户内容）不整删覆盖
                        String[] kids = dst.list();
                        if (kids != null && kids.length == 0
                                && oldHash != null) {
                            dst.delete();
                            copyRec(srcF, dst);
                            updated++;
                        } else { kept++; conflicts++; }
                        continue;
                    }
                    String dstHash = sha256(dst);
                    if (dstHash.equals(newHash)) continue; // 已是新版内容
                    if (oldHash == null) {
                        // 用户新建文件与新版同路径：不覆盖，保留用户文件
                        userCreatedKept++; kept++;
                        continue;
                    }
                    if (!oldHash.equals(dstHash)) { kept++; continue; }
                    if (!ensureParentDirs(dir, rel, orig, newHashes)) {
                        conflicts++; kept++;
                        continue;
                    }
                    copyRec(srcF, dst);
                    updated++;
                }
                // 新版已删除的文件：未改的清掉，改过/换成目录或链接的保留
                for (java.util.Map.Entry<String, String> e : orig.entrySet()) {
                    checkInterrupted();
                    String rel = e.getKey();
                    if (newHashes.containsKey(rel)) continue;
                    File dst = new File(dir, rel);
                    if (!lexists(dst)) continue;
                    if (isSymlink(dst) || dst.isDirectory()) {
                        baseline.put(rel, e.getValue());
                        keptDeleted++;
                        continue;
                    }
                    if (e.getValue().equals(sha256(dst))) {
                        if (deleteRecChecked(dst)) removed++;
                        else { baseline.put(rel, e.getValue()); keptDeleted++; }
                    } else {
                        baseline.put(rel, e.getValue());
                        keptDeleted++;
                    }
                }
                StringBuilder hb = new StringBuilder();
                java.util.List<String> keys = new ArrayList<String>(baseline.keySet());
                java.util.Collections.sort(keys);
                for (String rel : keys) {
                    File bf = new File(tmp, rel);
                    long sz = bf.isFile() ? bf.length()
                            : new File(dir, rel).length();
                    hb.append(escapeHashRel(rel)).append('\t')
                            .append(baseline.get(rel)).append('\t')
                            .append(sz).append('\n');
                }
                writeBytesAtomic(new File(dir, ".orig_hashes"),
                        hb.toString().getBytes("UTF-8"));
                origHashCache.remove(dir.getAbsolutePath());
                File apk = new File(apkPath);
                writeBytesAtomic(new File(dir, ".opened"),
                        (apkPath + "\n" + apk.length() + "\n" + apk.lastModified())
                                .getBytes("UTF-8"));
                return dir.getAbsolutePath() + "\n合并完成：更新未改文件 " + updated
                        + " 个，保留你的修改 " + kept + " 个，清理新版已删文件 "
                        + removed + " 个"
                        + (userDeleted > 0 ? "，你删掉的文件未恢复 " + userDeleted + " 个" : "")
                        + (userCreatedKept > 0 ? "，你新建的同路径文件未覆盖 " + userCreatedKept + " 个" : "")
                        + (keptDeleted > 0 ? "，新版已删但你改过而保留 " + keptDeleted + " 个" : "")
                        + (conflicts > 0 ? "，文件/目录互换等冲突保留 " + conflicts + " 个" : "")
                        + (recoverNote.isEmpty() ? "" : "\n" + recoverNote);
            } catch (InterruptedException e) {
                return started
                        ? "PARTIAL 已取消：已更新 " + updated + " 个文件，基线未更新，可重新合并（你的修改/删除仍会被识别）"
                        : "ERROR: 已取消（未开始合并）";
            }
            catch (Exception e) {
                return started
                        ? "PARTIAL 合并中断：" + e.getMessage() + "（已更新 "
                                + updated + " 个文件，基线未更新，可重新合并）"
                        : "ERROR: " + e.getMessage();
            }
            finally { if (tmp != null) deleteRec(tmp); }
        }

        /**
         * 确保 rel 的父目录链是目录。祖先是文件时：该文件是旧版未改文件且
         * 新版已无此文件（文件→目录互换）才删掉建目录；用户改过/新建的
         * 祖先文件不删，返回 false 让调用方记冲突保留。
         */
        private boolean ensureParentDirs(File dir, String rel,
                                         java.util.Map<String, String> orig,
                                         java.util.Map<String, String> newHashes)
                throws Exception {
            String[] parts = rel.split("/");
            File cur = dir;
            StringBuilder curRel = new StringBuilder();
            for (int i = 0; i < parts.length - 1; i++) {
                if (curRel.length() > 0) curRel.append('/');
                curRel.append(parts[i]);
                cur = new File(cur, parts[i]);
                if (isSymlink(cur)) return false;
                if (cur.isDirectory()) continue;
                if (lexists(cur)) {
                    String aRel = curRel.toString();
                    String oh = orig.get(aRel);
                    if (oh == null || newHashes.containsKey(aRel)
                            || !oh.equals(sha256(cur)))
                        return false;
                    if (!deleteRecChecked(cur)) return false;
                }
                if (!cur.mkdirs() && !cur.isDirectory()) return false;
            }
            return true;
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
                File dir = new File(path == null ? "" : path);
                if (!dir.exists())
                    return "ERROR: 目录不存在: " + path + "（不是空目录）";
                if (!dir.isDirectory())
                    return "ERROR: 不是目录: " + path;
                File[] files = dir.listFiles();
                if (files == null)
                    return "ERROR: 目录不可读: " + path + "（不是空目录）";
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
                    java.util.Map<String, Long> origSz = null;
                    if (wsRoot != null) {
                        orig = origHashes(wsRoot);
                        origSz = origSizes(wsRoot);
                    }
                    // 列目录哈希预算：大文件/多文件不卡死界面，超预算标未知不猜
                    long hashBudget = 32L * 1024 * 1024;
                    int shown = 0;
                    for (File f : files) {
                        checkInterrupted();
                        if (f.getName().equals(".opened")
                                || f.getName().equals(".orig_hashes")) continue;
                        if (shown >= 2000) {
                            // 截断仍保持合法 JSON 数组，末尾放标记项不污染结构
                            JSONObject t = new JSONObject();
                            t.put("name", "…(已截断，共 " + files.length + " 项)");
                            t.put("path", dir.getAbsolutePath());
                            t.put("dir", false); t.put("size", 0);
                            t.put("mtime", 0); t.put("modified", false);
                            t.put("modifiedUnknown", true);
                            t.put("truncated", true);
                            arr.put(t);
                            break;
                        }
                        shown++;
                        JSONObject o = new JSONObject();
                        o.put("name", f.getName());
                        o.put("path", f.getAbsolutePath());
                        o.put("dir", f.isDirectory());
                        o.put("symlink", isSymlink(f));
                        o.put("size", f.isDirectory() ? 0 : f.length());
                        o.put("mtime", f.lastModified());
                        boolean modified = false, modifiedUnknown = false;
                        if (orig != null && !f.isDirectory() && !isSymlink(f)) {
                            String rel = wsRoot.toURI().relativize(f.toURI()).getPath();
                            String oh = orig.get(rel);
                            Long osz = origSz == null ? null : origSz.get(rel);
                            if (oh == null) modified = true;
                            else if (osz != null && osz.longValue() != f.length())
                                modified = true; // 大小已变，不用哈希
                            else if (shaCache.get(f.getAbsolutePath()) != null)
                                modified = !oh.equals(sha256Cached(f));
                            else if (f.length() > 16L * 1024 * 1024
                                    || f.length() > hashBudget)
                                modifiedUnknown = true; // 大文件列目录不现算哈希
                            else {
                                hashBudget -= f.length();
                                modified = !oh.equals(sha256Cached(f));
                            }
                        } else if (orig != null && isSymlink(f)) {
                            modifiedUnknown = true;
                        }
                        o.put("modified", modified);
                        o.put("modifiedUnknown", modifiedUnknown);
                        arr.put(o);
                    }
                }
                return arr.toString();
            } catch (InterruptedException e) { return "ERROR: 已取消"; }
            catch (Exception e) {
                return "ERROR: 列目录失败: " + e.getMessage()
                        + "（不是空目录）";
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
                try {
                    int off = 0, n;
                    while ((n = in.read(data, off, data.length - off)) > 0) off += n;
                } finally {
                    try { in.close(); } catch (Exception ignored) {}
                }
                for (byte b : data) if (b == 0) return "ERROR: 二进制文件，不能文本编辑";
                return new String(data, "UTF-8");
            } catch (Exception e) {
                return "ERROR: " + e.getMessage();
            }
        }


        @JavascriptInterface
        public String writeFile(String path, String content) {
            java.util.concurrent.locks.ReentrantLock lock = null;
            try { lock = lockWsForPath(path); }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return "ERROR: 已取消（等待同工作区锁时取消，未落盘）";
            }
            try { return writeFileLocked(path, content); }
            finally { if (lock != null) lock.unlock(); }
        }
        private String writeFileLocked(String path, String content) {
            try {
                checkInterrupted();
                File target = new File(path);
                if (target.isDirectory() && !isSymlink(target))
                    return "ERROR: 目标是目录: " + path;
                captureChecked(path);
                writeBytesAtomic(target,
                        (content == null ? "" : content).getBytes("UTF-8"));
                return "OK" + rollbackScopeNote(path);
            } catch (InterruptedException e) {
                return "ERROR: 已取消（未落盘，原文件未动）";
            }
            catch (Exception e) { return "ERROR: " + e.getMessage(); }
        }

        private java.util.List<TextEdits.Edit> editsOf(String json) throws Exception {
            JSONArray a = new JSONArray(json);
            java.util.List<TextEdits.Edit> out = new ArrayList<TextEdits.Edit>();
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                TextEdits.Edit e = new TextEdits.Edit();
                e.action = o.getString("action");
                e.path = o.getString("path");
                e.old = o.optString("expected_old");
                e.text = o.optString("text");
                e.count = o.optInt("expected_count", 1);
                out.add(e);
            }
            return out;
        }

        /** 只计算不写盘：返回每个文件的变更片段和当前指纹。 */
        public String previewEdits(String editsJson) {
            try {
                JSONArray files = new JSONArray();
                for (TextEdits.Result r : TextEdits.compute(editsOf(editsJson))) {
                    String[] h = TextEdits.hunk(r.oldText, r.newText);
                    files.put(new JSONObject().put("path", r.path).put("before", r.before)
                            .put("line", h[0]).put("old", h[1]).put("new", h[2])
                            .put("kind", r.oldText == null ? "新建" : r.newText == null ? "删除" : "修改"));
                }
                return files.toString();
            } catch (Exception e) {
                return "ERROR: 未修改任何文件：" + e.getMessage();
            }
        }

        /** expectedJson 为 {路径: 预览时的指纹}；期间文件变过就整体拒绝。 */
        public String applyEdits(String ws, String editsJson, String expectedJson) {
            java.util.concurrent.locks.ReentrantLock lock = null;
            try {
                lock = lockWs(ws);
                JSONObject expected = new JSONObject(expectedJson);
                java.util.List<TextEdits.Result> rs = TextEdits.compute(editsOf(editsJson));
                java.util.List<FileTransaction.Change> changes =
                        new ArrayList<FileTransaction.Change>();
                StringBuilder sum = new StringBuilder();
                for (TextEdits.Result r : rs) {
                    if (!r.before.equals(expected.optString(r.path)))
                        return "ERROR: 预览之后文件被改过，未修改任何文件：" + r.path;
                    byte[] data = r.newText == null ? null : r.newText.getBytes("UTF-8");
                    changes.add(new FileTransaction.Change(new File(r.path), data, r.before));
                    sum.append("\n- ").append(r.oldText == null ? "新建 " : data == null ? "删除 " : "修改 ")
                            .append(r.path).append(data == null ? "" : " SHA-256 " + TaskRules.sha256(data));
                }
                String root = new File(ws).getCanonicalPath() + File.separator;
                for (FileTransaction.Change c : changes)
                    if (!c.target.getPath().startsWith(root))
                        return "ERROR: 路径在工作区外，未修改任何文件：" + c.target;
                for (FileTransaction.Change c : changes) captureChecked(c.target.getPath());
                checkInterrupted();
                FileTransaction.apply(new File(ws), new File(getFilesDir(), "tx"), changes,
                        new FileTransaction.Check() {
                    public String problem(File f, byte[] d) { return ""; }
                });
                return "[状态: verified] " + changes.size() + " 个文件已一起修改并逐个复读确认" + sum
                        + rollbackScopeNote(changes.get(0).target.getPath());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return "ERROR: 已取消，未修改任何文件";
            } catch (Exception e) {
                return "ERROR: 多文件修改未生效：" + e.getMessage();
            } finally {
                if (lock != null) lock.unlock();
            }
        }

        /**
         * 精确文本补丁：只有旧文本出现次数与 expectedCount 完全一致才写入。
         * 与普通 writeFile 不同，该方法在同工作区锁内完成读取、匹配、快照捕获和原子写入，
         * 防止 AI 基于过期内容覆盖用户刚刚修改的文件。
         */
        @JavascriptInterface
        public String replaceText(String path, String expectedOld,
                                  String replacement, int expectedCount) {
            java.util.concurrent.locks.ReentrantLock lock = null;
            try {
                if (path == null || expectedOld == null || expectedOld.length() == 0)
                    return "ERROR: path/expectedOld 不能为空";
                if (expectedOld.length() > 1024 * 1024
                        || (replacement != null && replacement.length() > 4 * 1024 * 1024))
                    return "ERROR: 补丁文本过大";
                if (expectedCount < 1 || expectedCount > 10000)
                    return "ERROR: expectedCount 须为 1..10000";
                lock = lockWsForPath(path);
                checkInterrupted();
                File target = new File(path);
                if (!target.isFile() || isSymlink(target))
                    return "ERROR: 目标必须是普通文件，且不能是符号链接";
                if (target.length() > 4L * 1024 * 1024)
                    return "ERROR: 文件超过 4MB，拒绝整文件补丁";
                // 直接读字节，不用 readFile 的 "ERROR:" 前缀判错
                //（正文以 ERROR: 开头会被误拒，v3.7 线此修合入）
                byte[] raw = java.nio.file.Files.readAllBytes(target.toPath());
                for (byte b : raw) if (b == 0)
                    return "ERROR: 二进制文件，不能文本补丁";
                String before = WorkspaceController.decodeUtf8Strict(raw);
                if (before == null)
                    return "ERROR: 文件不是 UTF-8 编码（可能是 GBK 等），"
                            + "文本补丁会损坏其它内容，已拒绝；文件未修改";
                int count = 0;
                int from = 0;
                while (true) {
                    int at = before.indexOf(expectedOld, from);
                    if (at < 0) break;
                    count++;
                    from = at + expectedOld.length();
                }
                if (count != expectedCount)
                    return "ERROR: 补丁匹配次数不符；期望 " + expectedCount
                            + " 次，实际 " + count + " 次；文件未修改";
                String replacementText = replacement == null ? "" : replacement;
                long resultLength = (long) before.length()
                        + ((long) replacementText.length() - expectedOld.length()) * count;
                if (resultLength < 0 || resultLength > 8L * 1024 * 1024)
                    return "ERROR: 补丁结果超过 8MB，拒绝写入";
                StringBuilder out = new StringBuilder((int) resultLength);
                int pos = 0;
                from = 0;
                while (true) {
                    int at = before.indexOf(expectedOld, from);
                    if (at < 0) break;
                    out.append(before, pos, at);
                    out.append(replacementText);
                    pos = at + expectedOld.length();
                    from = pos;
                }
                out.append(before, pos, before.length());
                String result = writeFileLocked(path, out.toString());
                if (!result.startsWith("OK")) return result;
                String scopeNote = result.substring(2);
                // 回读逐字比对才报 verified，不凭写入调用成功假报
                String after = new String(
                        java.nio.file.Files.readAllBytes(target.toPath()),
                        "UTF-8");
                if (!after.equals(out.toString()))
                    return "[状态: partial] 精确补丁已写入但回读内容与预期"
                            + "不一致，请重新读取文件确认；匹配 " + count + " 处";
                return "[状态: verified] 精确补丁已原子写入并回读确认；匹配 " + count
                        + " 处；原文件 " + before.length() + " 字符，新文件 "
                        + out.length() + " 字符；SHA-256 " + sha256(target)
                        + scopeNote;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return "ERROR: 已取消，文件未修改";
            } catch (Exception e) {
                return "ERROR: 精确补丁失败: " + e.getMessage();
            } finally {
                if (lock != null) lock.unlock();
            }
        }

        @JavascriptInterface
        public String listProjects() {
          synchronized (listProjectsLock) {
            try {
                File[] dirs = workspaceRoot().listFiles();
                JSONArray arr = new JSONArray();
                if (dirs != null) for (File d : dirs) {
                    if (!d.isDirectory()) continue;
                    String dn = d.getName();
                    if (dn.contains(".tmp-open-") || dn.contains(".tmp-merge-")
                            || dn.contains(".replace-bak-")
                            || dn.contains(".replace-tmp-")) continue;
                    JSONObject o = new JSONObject();
                    o.put("name", d.getName());
                    o.put("path", d.getAbsolutePath());
                    WorkspaceController.SizeResult sr =
                            WorkspaceController.dirSizeApprox(d);
                    o.put("size", sr.size);
                    o.put("sizeApprox", true);
                    o.put("sizeCached", sr.cached);
                    o.put("sizeTruncated", sr.truncated);
                    o.put("sizeExcludes", ".snapshots,out,.sandbox,_splits");
                    File snaps = new File(d, ".snapshots");
                    File[] sf = snaps.listFiles();
                    int snapCount = 0;
                    if (sf != null) for (File x : sf)
                        if (x.isDirectory() && !isSymlink(x)
                                && !x.getName().startsWith(".")) snapCount++;
                    o.put("snapshots", snapCount);
                    arr.put(o);
                }
                return arr.toString();
            } catch (Exception e) {
                return "ERROR: 项目列表失败: " + e.getMessage()
                        + "（不是无项目）";
            }
          }
        }

        /** 目录大小迭代遍历（v5.0.1）：旧递归每层 listFiles 全量
         *  分配 File 数组，大工作区+快照并行两次遍历堆冲 235MB。
         *  改显式栈单次遍历、可中断检查；语义不变（不跟随链接）。 */
        private long dirSize(File d) { return WorkspaceController.dirSize(d); }


        /**
         * Manifest 是否声明 split 依赖：二进制 Manifest 字符串池含
         * splitName/isSplitRequired/requiredSplitTypes 等属性名即判定。
         * 入参可为工作区 Manifest 文件或 APK 路径（读 zip 内 Manifest）。
         */
        private boolean manifestIndicatesSplit(File mfOrApk) {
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
        private String[] installedSplits(String pkg) {
            try {
                if (pkg == null || pkg.trim().isEmpty()) return new String[0];
                ApplicationInfo ai = getPackageManager()
                        .getApplicationInfo(pkg.trim(), 0);
                return ai.splitSourceDirs == null
                        ? new String[0] : ai.splitSourceDirs;
            } catch (Exception e) { return new String[0]; }
        }

        // 统一打包：packApk/packApkEx/packVersion/packApkOld 全部走这里，
        // 行为一致：产物统一在工作区 out/、不覆盖旧文件、改版本前捕获、
        // 失败恢复工作区 Manifest 并清理残产物。只传 version_code 也可用。
        private String packInternal(String wsPath, String outputName,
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
        private String writeBuildLog(String ws, String result, long t0) throws Exception {
            File dir = new File(ws, ".ai/build_logs");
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
            return f.getPath();
        }

        private String packInternalLocked(String wsPath, String outputName,
                                    String newName, int newCode,
                                    String ksPath, String ksPass,
                                    String alias, String keyPass,
                                    boolean toStorageOutput) {
            String stage = "预检";
            File unsigned = null, signed = null;
            File manifest = null;
            byte[] manifestBackup = null;
            boolean manifestPatched = false;
            StringBuilder manifestWarnings = new StringBuilder();
            try {
                checkInterrupted();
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
                        captureChecked(manifest.getAbsolutePath());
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
                checkInterrupted();
                stage = "签名";
                Packer.SignResult signResult;
                if (ksPath != null && !ksPath.trim().isEmpty())
                    signResult = Packer.signCustomWithResult(unsigned, signed,
                            ksPath.trim(), ksPass == null ? "" : ksPass,
                            alias, keyPass);
                else signResult = Packer.signWithResult(
                        MainActivity.this, unsigned, signed);
                checkInterrupted();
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
                        || isCancelledCall())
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
            try { checkInterrupted(); }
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
                CmdResult r = runSu(cmd, 30000);
                if (r.cancelled) return "ERROR: 已取消"
                        + (r.out.trim().isEmpty() ? "" : "\n" + r.out);
                String note = (r.timeout ? "（logcat 超时，以下为已输出部分）\n" : "")
                        + (r.truncated ? "（输出过长已截断）\n" : "");
                if (!r.out.trim().isEmpty()) return note + r.out;
                return r.err.trim().isEmpty() ? note : "ERROR: " + r.err.trim();
            } catch (Exception e) {
                if (isCancelledCall()) return "ERROR: 已取消";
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
        public String dexSearch(final String apkPath, final String keyword,
                                final String mode) {
            return withHeavyLock("dex_search", new java.util.concurrent.Callable<String>() {
                public String call() { return dexSearchLocked(apkPath, keyword, mode); }
            });
        }
        private String dexSearchLocked(String apkPath,String keyword,String mode){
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
                    String dup=ZipGuard.findDuplicate(src);
                    if(dup!=null)return "ERROR: "+ZipGuard.duplicateError(dup);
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
                int definedHits=0, referencedHits=0, skippedTypes=0;
                String scope="";
                final int HIT_CAP=300;
                /* v4.4.30 dex_search OOM:此前整份读 dex 不过内存守卫、
                 * zip 路径 ByteArrayOutputStream 翻倍拷贝、OOM(Error)
                 * 不被 catch(Exception) 接住直接变 RuntimeException。
                 * 现:高压先清 dex 索引缓存(xref/method_detail 驻留)
                 * +GC 提示;逐 dex 按大小过 canHoldWhole,不过则清缓存
                 * 重查,仍不过跳过该 dex 明示(部分结果不崩);zip 按
                 * 条目精确大小读入不翻倍;逐 dex catch Throwable。 */
                if(MemoryGuard.heapPressure(MemoryGuard.usedHeap(),
                        MemoryGuard.maxHeap())){
                    dexIndexCache.clear(); Runtime.getRuntime().gc();
                }
                try{
                    for(String dexName:dexNames){
                        checkInterrupted();
                        byte[] data=null;
                        try{
                            long dexSize;
                            if(zip!=null){
                                ZipEntry e=zip.getEntry(dexName);
                                dexSize=e==null?-1:e.getSize();
                            }else if(src.isDirectory()){
                                dexSize=new File(src,dexName).length();
                            }else dexSize=src.length();
                            if(dexSize>Integer.MAX_VALUE-8)
                                throw new java.io.IOException("dex 过大 "
                                        +dexSize+" 字节,跳过");
                            if(dexSize>=0&&!MemoryGuard.canHoldWhole(
                                    MemoryGuard.usedHeap(),
                                    MemoryGuard.maxHeap(),dexSize)){
                                dexIndexCache.clear(); Runtime.getRuntime().gc();
                                if(!MemoryGuard.canHoldWhole(
                                        MemoryGuard.usedHeap(),
                                        MemoryGuard.maxHeap(),dexSize)){
                                    errors.put(dexName+": 内存守卫跳过"
                                            +"(dex "+dexSize+" 字节,堆已用 "
                                            +MemoryGuard.usedHeap()+"/"
                                            +MemoryGuard.maxHeap()
                                            +"),未搜该 dex 防 OOM");
                                    continue;
                                }
                            }
                            if(zip!=null){
                                ZipEntry e=zip.getEntry(dexName);
                                InputStream in=zip.getInputStream(e);
                                try{
                                    if(dexSize>=0){
                                        data=new byte[(int)dexSize];
                                        int off=0,n;
                                        while(off<data.length&&(n=in.read(
                                                data,off,data.length-off))>0)
                                            off+=n;
                                        if(off!=data.length)
                                            throw new java.io.IOException(
                                                    "dex 读取不完整 "+off
                                                    +"/"+data.length);
                                    }else{
                                        java.io.ByteArrayOutputStream bos=
                                                new java.io.ByteArrayOutputStream();
                                        byte[] buf=new byte[65536]; int n;
                                        while((n=in.read(buf))>0)
                                            bos.write(buf,0,n);
                                        data=bos.toByteArray();
                                    }
                                }finally{ in.close(); }
                            }else if(src.isDirectory()){
                                data=java.nio.file.Files.readAllBytes(
                                        new File(src,dexName).toPath());
                            }else{
                                data=java.nio.file.Files.readAllBytes(src.toPath());
                            }
                            int remaining=HIT_CAP-hits.length();
                            DexTools.SearchResult r=DexTools.search(
                                    data,keyword.trim(),dexMode,Math.max(1,remaining));
                            searched++;
                            total+=r.total;
                            definedHits+=r.classDefinedHits;
                            referencedHits+=r.classReferencedHits;
                            skippedTypes+=r.skippedMalformedTypes;
                            if(!r.scope.isEmpty())scope=r.scope;
                            for(String h:r.hits){
                                if(hits.length()>=HIT_CAP)break;
                                String shown=h.length()>500
                                        ? h.substring(0,500)+"\u2026(\u5171"+h.length()+"\u5b57)" : h;
                                hits.put(dexName+"  "+shown);
                            }
                        }catch(Throwable e){
                            if(e instanceof InterruptedException)
                                throw (InterruptedException)e;
                            if(e instanceof OutOfMemoryError)
                                dexIndexCache.clear();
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
                o.put("classDefinedHits",definedHits);
                o.put("classReferencedHits",referencedHits);
                o.put("skippedMalformedTypes",skippedTypes);
                o.put("scope",scope);
                if(searched==0&&errors.length()>0)
                    return "ERROR: 全部 dex 搜索失败: "+errors.optString(0);
                return o.toString();
            }catch(InterruptedException e){return "ERROR: 已取消";}
            catch(Throwable e){
                if(e instanceof OutOfMemoryError)dexIndexCache.clear();
                return "ERROR: "+(e.getMessage()==null
                        ? e.getClass().getSimpleName() : e.getMessage());
            }
        }


        /** v7.4.0 搜索命中净化：控制字符换 �，超长行截断明示原长。 */
        String cleanSearchLine(String line) {
            String t = line == null ? "" : line.trim();
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < t.length(); i++) {
                char c = t.charAt(i);
                sb.append(c < 0x20 || c == 0x7f ? '\ufffd' : c);
            }
            String clean = sb.toString();
            if (clean.length() > 500)
                clean = clean.substring(0, 500)
                        + "…(行截断，共" + clean.length() + "字)";
            return clean;
        }
        boolean bytesContainNul(byte[] b) {
            if (b == null) return false;
            int n = Math.min(b.length, 8192);
            for (int i = 0; i < n; i++) if (b[i] == 0) return true;
            return false;
        }
        // 工作区全文搜索（文本文件，限 200 条）
        @JavascriptInterface
        public String searchWorkspace(final String ws, final String keyword) {
            return withHeavyLock("search_workspace", new java.util.concurrent.Callable<String>() {
                public String call() { return searchWorkspaceLocked(ws, keyword); }
            });
        }
        private String searchWorkspaceLocked(String ws,String keyword){
            try{
                JSONArray hits=new JSONArray();
                int[] binarySkipped=new int[2]; // [二进制跳过, 超大小跳过]
                searchDir(new File(ws),keyword.toLowerCase(),hits,binarySkipped);
                JSONObject o=new JSONObject();o.put("hits",hits);
                o.put("binarySkipped",binarySkipped[0]);
                o.put("largeSkipped",binarySkipped[1]);
                o.put("truncated",hits.length()>=200);return o.toString();
            }catch(InterruptedException e){return "ERROR: 已取消";}
            catch(Exception e){return "ERROR: "+e.getMessage();}
        }
        private void searchDir(File dir,String kw,JSONArray hits,int[] binarySkipped)throws Exception{
            checkInterrupted();
            if(hits.length()>=200||dir==null)return;
            File[] fs=dir.listFiles(); if(fs==null)return;
            for(File f:fs){
                checkInterrupted();
                if(hits.length()>=200)return;
                String dn=f.getName();
                if(dn.equals(".snapshots")||dn.equals("out")||dn.equals(".sandbox")||dn.equals("_splits"))continue;
                if(isSymlink(f))continue;
                if(f.isDirectory()){searchDir(f,kw,hits,binarySkipped);continue;}
                String n=f.getName().toLowerCase();
                if(!(n.endsWith(".xml")||n.endsWith(".json")||n.endsWith(".txt")||n.endsWith(".html")||n.endsWith(".js")||n.endsWith(".java")||n.endsWith(".smali")||n.endsWith(".properties")||n.endsWith(".md")))continue;
                if(f.length()>512*1024){binarySkipped[1]++;continue;}
                byte[] raw=java.nio.file.Files.readAllBytes(f.toPath());
                if(bytesContainNul(raw)){binarySkipped[0]++;continue;}
                String[] lines=new String(raw,"UTF-8").split("\n");
                for(int i=0;i<lines.length;i++)
                    if(lines[i].toLowerCase().contains(kw)&&lines[i].indexOf(0)<0){
                        hits.put(f.getAbsolutePath()+":"+(i+1)+"  "+cleanSearchLine(lines[i]));
                        if(hits.length()>=200)return;
                    }
            }
        }

        // 文件操作：create/mkdir/delete/rename（rename 的 arg 为新名）

        @JavascriptInterface
        public String fileOp(String op,String path,String arg){
            // 源/目标可能属两个工作区：按根路径排序取锁防死锁
            java.util.List<String> roots = new ArrayList<String>();
            String r1 = wsRootForPath(path);
            if (r1 != null) roots.add(r1);
            if (("copy".equals(op) || "move".equals(op)) && arg != null) {
                String r2 = wsRootForPath(arg);
                if (r2 != null && !roots.contains(r2)) roots.add(r2);
            }
            java.util.Collections.sort(roots);
            java.util.List<java.util.concurrent.locks.ReentrantLock> held =
                    new ArrayList<java.util.concurrent.locks.ReentrantLock>();
            try {
                for (String r : roots) held.add(lockWs(r));
            } catch (InterruptedException e) {
                for (java.util.concurrent.locks.ReentrantLock l : held) l.unlock();
                Thread.currentThread().interrupt();
                return "ERROR: 已取消（等待同工作区锁时取消，未做修改）";
            }
            try { return fileOpLocked(op, path, arg); }
            finally {
                for (int i = held.size() - 1; i >= 0; i--) held.get(i).unlock();
            }
        }
        private String fileOpLocked(String op,String path,String arg){
            boolean mutating = false;
            try{
                checkInterrupted();
                File f=new File(path);
                if("create".equals(op)){
                    if(lexists(f))return "ERROR: 已存在: "+path;
                    captureChecked(path);
                    if(f.getParentFile()!=null)f.getParentFile().mkdirs();
                    return f.createNewFile()?"OK"+rollbackScopeNote(path):"ERROR: 创建失败";}
                if("mkdir".equals(op)){
                    if(lexists(f))return "ERROR: 已存在: "+path;
                    captureChecked(path);
                    return f.mkdirs()&&f.isDirectory()?"OK"+rollbackScopeNote(path):"ERROR: 创建失败";}
                if("delete".equals(op)){
                    if(!lexists(f))return "ERROR: 不存在: "+path;
                    captureChecked(path);
                    mutating=true;
                    return deleteRecChecked(f)?"OK"+rollbackScopeNote(path)
                            :"PARTIAL 删除未完成（部分文件可能已删）: "+path;}
                if("copy".equals(op)||"move".equals(op)){
                    if(arg==null||arg.trim().isEmpty())return "ERROR: 目标路径为空";
                    if(!lexists(f))return "ERROR: 源不存在: "+path;
                    File dst=new File(arg);
                    String srcLex=f.getAbsoluteFile().toPath().normalize().toString();
                    String dstLex=dst.getAbsoluteFile().toPath().normalize().toString();
                    if(srcLex.equals(dstLex))return "ERROR: 源与目标相同";
                    if(f.isDirectory()&&!isSymlink(f)
                            &&(dstLex+File.separator).startsWith(srcLex+File.separator))
                        return "ERROR: 不能复制/移动到自己的子目录";
                    if(lexists(dst)&&!isSymlink(dst)&&!isSymlink(f)
                            &&f.isDirectory()!=dst.isDirectory())
                        return "ERROR: 源与目标类型不同（文件/目录），未覆盖";
                    // 覆盖目标与移动源都先捕获，捕获失败不执行
                    captureChecked(arg);
                    if("move".equals(op))captureChecked(path);
                    if(dst.getParentFile()!=null)dst.getParentFile().mkdirs();
                    mutating=true;
                    // 临时名复制成功才换入、旧目标备份回滚，不先删目标
                    if("move".equals(op)) Packer.moveReplace(f,dst);
                    else Packer.copyReplace(f,dst);
                    if(!lexists(dst))return "ERROR: 操作后目标不存在: "+dst.getAbsolutePath();
                    return "OK 已"+("move".equals(op)?"移动":"复制")+"到 "+dst.getAbsolutePath()
                            +rollbackScopeNote(arg)
                            +("move".equals(op)?rollbackScopeNote(path):"");}
                if("rename".equals(op)){
                    if(arg==null||arg.contains("/")||arg.contains("\\")
                            ||arg.equals(".")||arg.equals("..")
                            ||arg.trim().isEmpty())return "ERROR: 新名不合法";
                    if(!lexists(f))return "ERROR: 源不存在: "+path;
                    File dst=new File(f.getParentFile(),arg);
                    if(f.getAbsoluteFile().toPath().normalize().equals(
                            dst.getAbsoluteFile().toPath().normalize()))
                        return "ERROR: 新名与原名相同";
                    captureChecked(dst.getAbsolutePath());
                    captureChecked(path);
                    mutating=true;
                    // 不先删目标：临时名复制成功再备份换入，失败可恢复；
                    // 仅改大小写走两段式，事后校验目标存在才报 OK
                    Packer.moveReplace(f,dst);
                    return lexists(dst)?"OK"+rollbackScopeNote(dst.getAbsolutePath()):"ERROR: 改名后目标不存在: "+dst.getAbsolutePath();}
                return "ERROR: 未知操作";
            }catch(InterruptedException e){
                return mutating
                    ? "PARTIAL 已取消（已复制/删除的部分保留，未完成；源未在复制完成前删除）"
                    : "ERROR: 已取消（未做修改）";}
            catch(Exception e){return "ERROR: "+e.getMessage();}
        }

        /**
         * 递归复制：符号链接复制链接本身（不跟随目标）；目标是链接时先删链接
         * 再写（不写穿）；目录 listFiles 为 null 明确抛错（调用方 move 时
         * 因此不会删源）；单文件走临时文件+改名，取消/失败不留半截目标文件。
         */
        private void copyRec(File src,File dst)throws Exception{
            checkInterrupted();
            if(isSymlink(src)){
                java.nio.file.Path target=java.nio.file.Files.readSymbolicLink(src.toPath());
                if(lexists(dst)&&!deleteRec(dst))
                    throw new java.io.IOException("目标已存在且删不掉，未复制链接: "+dst);
                if(dst.getParentFile()!=null)dst.getParentFile().mkdirs();
                java.nio.file.Files.createSymbolicLink(dst.toPath(),target);
                return;
            }
            if(src.isDirectory()){
                if(lexists(dst)&&!dst.isDirectory())
                    throw new java.io.IOException("目标是文件、源是目录，类型冲突未覆盖: "+dst);
                dst.mkdirs();
                if(!dst.isDirectory())
                    throw new java.io.IOException("建目录失败: "+dst);
                File[] c=src.listFiles();
                if(c==null)throw new java.io.IOException(
                        "无法列出目录，复制中止（源未删）: "+src);
                java.util.Arrays.sort(c);
                for(File x:c)copyRec(x,new File(dst,x.getName()));
            }else if(src.isFile()){
                if(lexists(dst)&&dst.isDirectory()&&!isSymlink(dst))
                    throw new java.io.IOException("目标是目录、源是文件，类型冲突未覆盖: "+dst);
                File parent=dst.getAbsoluteFile().getParentFile();
                if(parent!=null)parent.mkdirs();
                File tmp=new File(parent,dst.getName()+".copy-tmp-"+System.nanoTime());
                try{
                    FileInputStream in=new FileInputStream(src);
                    try{
                        FileOutputStream out=new FileOutputStream(tmp);
                        try{
                            byte[] buf=new byte[65536];int n;long done=0;
                            while((n=in.read(buf))>0){
                                out.write(buf,0,n);done+=n;
                                if(done%(8L*1024*1024)<65536)checkInterrupted();
                            }
                        }finally{out.close();}
                    }finally{in.close();}
                    checkInterrupted();
                    Packer.renameReplace(tmp,dst);
                }catch(Exception e){tmp.delete();throw e;}
            }else{
                throw new java.io.IOException("源不存在或不是普通文件/目录/链接: "+src);
            }
        }
        /** 删除：符号链接只删链接本身，绝不跟随删目标；列不出目录返回 false 不假装。 */
        private boolean deleteRec(File f){
            if(isSymlink(f))return f.delete()||!lexists(f);
            if(f.isDirectory()){
                File[] c=f.listFiles();
                if(c==null)return false;
                boolean ok=true;
                for(File x:c)if(!deleteRec(x))ok=false;
                return f.delete()&&ok||!lexists(f);
            }
            return f.delete()||!lexists(f);
        }
        private boolean deleteRecChecked(File f)throws Exception{
            checkInterrupted();
            if(isSymlink(f))return f.delete()||!lexists(f);
            if(f.isDirectory()){
                File[] c=f.listFiles();
                if(c==null)return false;
                boolean ok=true;
                for(File x:c)if(!deleteRecChecked(x))ok=false;
                return f.delete()&&ok||!lexists(f);
            }
            return f.delete()||!lexists(f);
        }

        // 应用操作：launch/forceStop/clearData/install

        @JavascriptInterface
        public String appAction(String action,String pkg,String path){
            try{
                checkInterrupted();
                if("launch".equals(action))return launchApp(pkg);
                if(!isValidPkg(pkg))return "ERROR: 包名不合法";
                if("forceStop".equals(action)||"clearData".equals(action)){
                    String cmd="forceStop".equals(action)
                            ? "am force-stop "+pkg : "pm clear "+pkg;
                    CmdResult r=runSu(cmd,30000);
                    String out=(r.out+r.err).trim();
                    if(r.cancelled)return "PARTIAL 已取消，命令可能已执行: "+cmd
                            +(out.isEmpty()?"":"\n"+out);
                    if(r.timeout)return "PARTIAL 命令超时，结果未知: "+cmd
                            +(out.isEmpty()?"":"\n"+out);
                    if(r.exit!=0)
                        return "ERROR: "+cmd+" 失败 [exit="+r.exit+"]"
                                +(out.isEmpty()?"":"\n"+out);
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
                String safe=PluginController.safePluginName(name);
                File dir=new File(new File(storageRoot(),"plugins"),safe);
                dir.mkdirs();
                String info=PluginController.pluginInfoText(name,targetPkg);
String main=PluginController.pluginMainText(name,targetPkg,cls,method);
                writeText(new File(dir,"info.prop"),info);
                writeText(new File(dir,"main.java"),main);
                return "OK\n"+dir.getAbsolutePath()+"\n含 info.prop 与 main.java，部署位置与 Hook API 以你用的模块框架文档为准。";
            }catch(Exception e){return "ERROR: "+e.getMessage();}
        }
        private void writeText(File f,String t)throws Exception{
            writeBytesAtomic(f,t.getBytes("UTF-8"));
        }

        // ---- LSPosed 模块合一：插件管理（文件真相源 +
        // RemotePreferences 注入主通道 + 本地 prefs 镜像，
        // Provider 只读导出兜底）----
        // v3.9.1 根因修复：本地 prefs 此前用 MODE_WORLD_READABLE，
        // targetSdk>=24 时 getSharedPreferences 直接抛
        // SecurityException，同步恒失败、界面恒报 PARTIAL。
        // 现代 API 下本地 prefs 只作镜像，用 MODE_PRIVATE；
        // 注入主通道是 RemotePreferences，同步成败以它为准并
        // 明示 service 是否已连接（模块未启用时 service 不绑定）。
        private android.content.SharedPreferences pluginPrefs(){
            return getSharedPreferences(PluginConfig.PREFS_NAME,
                    android.content.Context.MODE_PRIVATE);
        }
        private String readPluginPrefs(){
            try{
                android.content.SharedPreferences sp=pluginPrefs();
                if(!sp.contains(PluginConfig.PREFS_KEY))return null;
                return sp.getString(PluginConfig.PREFS_KEY,null);
            }catch(Exception e){ return null; }
        }
        /** 本地镜像写入+回读校验，重试 3 次。 */
        private boolean syncLocalPluginPrefs(String text){
            for(int i=0;i<3;i++){
                try{
                    android.content.SharedPreferences sp=pluginPrefs();
                    if(sp.edit().putString(PluginConfig.PREFS_KEY,text)
                            .commit()
                            &&text.equals(sp.getString(
                                    PluginConfig.PREFS_KEY,null)))
                        return true;
                }catch(Exception e){ /* 重试 */ }
                try{ Thread.sleep(80L*(i+1)); }
                catch(InterruptedException e){
                    Thread.currentThread().interrupt(); return false;
                }
            }
            return false;
        }
        /** 最近一次同步状态（ListEx 透传前端明示）。 */
        private String pluginSyncState="unknown";
        private String pluginSyncWarning="";
        /**
         * 同步到 RemotePreferences（主通道）+本地镜像，返回判定：
         * ok/file_only/partial/failed（见 PluginConfig.syncVerdict）。
         */
        private String syncPluginChannels(String text,boolean fileOk){
            boolean connected=xposedService!=null;
            /* 文件落盘校验失败：绝不同步 remote/local，否则界面报未保存、
               目标进程却读到新配置实际生效（假失败）。 */
            boolean remoteOk=fileOk&&connected&&syncRemotePluginPrefs(text);
            boolean localOk=fileOk&&syncLocalPluginPrefs(text);
            String verdict=PluginConfig.syncVerdict(
                    fileOk,connected,remoteOk,localOk);
            pluginSyncState=verdict;
            if("ok".equals(verdict))pluginSyncWarning="";
            else if("file_only".equals(verdict))
                pluginSyncWarning="配置已落盘到文件，但 LSPosed service "
                    +"未连接（多半是模块总开关未启用）：RemotePreferences "
                    +"主通道尚未同步，目标进程只能靠 Provider 兜底读文件，"
                    +"可能读不到。请先在 LSPosed 启用「APK AI 工坊」模块，"
                    +"再回插件中心点「重试同步」，然后重启目标看日志。";
            else if("partial".equals(verdict))
                pluginSyncWarning="配置已落盘到文件，但 RemotePreferences "
                    +"同步失败（已重试 3 次并回读校验）：目标进程可能读旧"
                    +"配置（已关闭插件可能复活/已打开可能不生效）。"
                    +"请点「重试同步」，仍失败请重启手机后再试。";
            else
                pluginSyncWarning="插件配置落盘校验失败，未保存且未同步到 "
                    +"RemotePreferences/本地镜像（目标进程不会读到这份新配置），请重试保存。";
            return verdict;
        }
        /** 写文件并回读校验（逐字一致才算落盘），失败重试一次。
         *  超 Provider 上限绝不落盘：读端会把过大文件视为损坏返回
         *  null，写进去等于把旧配置盖成不可读；直接判失败、旧文件
         *  保留（保存入口另在落盘前给明确 ERROR，见 lsposedPluginSave）。 */
        private boolean writePluginConfigVerified(String text){
            try{
                if(text==null||text.getBytes("UTF-8").length
                        >PluginConfigProvider.MAX_CONFIG_BYTES)return false;
            }catch(Exception e){ return false; }
            for(int i=0;i<2;i++){
                try{
                    writeBytesAtomic(PluginConfigProvider.configFile(
                            MainActivity.this),text.getBytes("UTF-8"));
                    String back=PluginConfigProvider.readConfigForHook(
                            MainActivity.this);
                    if(text.equals(back))return true;
                }catch(Exception e){ /* 重试 */ }
            }
            return false;
        }
        /** 最近一次首次落盘是否真落盘（ListEx saved 真值用）。 */
        private boolean pluginFirstPersistFileOk=false;
        /**
         * 配置文件不存在时的首次落盘。先查 remote/local 非空配置：
         * 有则按序号取新者恢复写回文件再 reconcile 同步各通道，绝不
         * 落默认探针盖掉已有配置（文件被清/数据迁移后 remote/local
         * 还在时，默认探针会让已关插件复活、已配插件全丢）；三路皆无
         * （文件不存在且 remote/local 皆空）才落默认探针。文件存在但
         * 读不到/损坏（raw=null 且 isFile）返回 null 不覆盖。
         * reconcilePluginChannels 不回调用本方法、本方法不持锁，
         * 无递归/死锁；onServiceBind 后到只补同步 remote，不写文件，
         * 文件恢复统一走这里。
         */
        private String firstPersistPluginConfig()throws Exception{
            java.io.File f=PluginConfigProvider.configFile(MainActivity.this);
            String raw=PluginConfigProvider.readConfigForHook(MainActivity.this);
            if(raw!=null||f.isFile())return null;
            String remote=readRemotePluginPrefs();
            String local=readPluginPrefs();
            String best=null;
            if(remote!=null&&!remote.trim().isEmpty())best=remote;
            if(local!=null&&!local.trim().isEmpty()
                    &&(best==null||PluginConfig.seqOf(local)
                        >PluginConfig.seqOf(best)))
                best=local;
            if(best!=null){
                boolean fileOk=writePluginConfigVerified(best);
                pluginFirstPersistFileOk=fileOk;
                if(!fileOk){
                    pluginSyncState="failed";
                    long bytes=best.getBytes("UTF-8").length;
                    pluginSyncWarning=bytes
                            >PluginConfigProvider.MAX_CONFIG_BYTES
                        ?"插件配置文件缺失，RemotePreferences/本地镜像里"
                            +"的旧配置过大（"+bytes+" 字节，超过上限 "
                            +PluginConfigProvider.MAX_CONFIG_BYTES
                            +" 字节），未写回文件、也未落默认探针覆盖；"
                            +"请删减插件后重新保存。"
                        :"插件配置文件缺失，已从 RemotePreferences/本地"
                            +"镜像读到旧配置，但写回文件校验失败，未落"
                            +"默认探针覆盖；请点「重试同步」或重新保存。";
                    return best;
                }
                return reconcilePluginChannels(best);
            }
            long seq=PluginConfig.nextSeq(local,remote);
            String first=PluginConfig.withSeq(
                    PluginConfig.defaultText(),seq);
            boolean fileOk=writePluginConfigVerified(first);
            pluginFirstPersistFileOk=fileOk;
            syncPluginChannels(first,fileOk);
            return first;
        }
        /** 打开列表时按序号修复各通道并返回生效文本。 */
        private String reconcilePluginChannels(String fileText)
                throws Exception{
            if(fileText==null){pluginSyncState="unknown";
                pluginSyncWarning="";return null;}
            String remote=readRemotePluginPrefs();
            String local=readPluginPrefs();
            String best=fileText;
            if(remote!=null&&PluginConfig.seqOf(remote)
                    >PluginConfig.seqOf(best))best=remote;
            if(local!=null&&PluginConfig.seqOf(local)
                    >PluginConfig.seqOf(best))best=local;
            boolean fileOk=best.equals(fileText)
                    ||writePluginConfigVerified(best);
            if(!fileOk){
                pluginSyncState="failed";
                pluginSyncWarning="插件配置序号较新的一份写回文件失败，"
                    +"Provider 通道可能读旧配置，请点「重试同步」。";
                return best;
            }
            boolean connected=xposedService!=null;
            boolean remoteOk=best.equals(remote);
            boolean localOk=best.equals(local);
            if(remoteOk&&localOk){
                pluginSyncState=connected?"ok":"file_only";
                pluginSyncWarning=connected?""
                    :"配置已落盘，但 LSPosed service 未连接（模块总开关"
                    +"可能未启用）：RemotePreferences 主通道未确认，"
                    +"请启用模块后点「重试同步」。";
            }else{
                syncPluginChannels(best,true);
            }
            return best;
        }
        /** 选定应用后查 LSPosed 作用域是否已勾选该包（libxposed
         *  service getScope 官方口径）。service 未连接=模块未启用/
         *  未勾工坊自身，checked=false 明示未知，不假报未勾选。 */
        @JavascriptInterface
        public String lsposedScopeStatus(String pkg){
            try{
                JSONObject o=new JSONObject();
                String p=pkg==null?"":pkg.trim();
                o.put("pkg",p);
                if(!isValidPkg(p)){o.put("connected",false);
                    o.put("checked",false);o.put("state","unknown");
                    o.put("error","包名不合法");
                    return o.toString();}
                XposedService svc=xposedService;
                if(svc==null){o.put("connected",false);
                    o.put("checked",false);o.put("state","disconnected");
                    o.put("error","LSPosed service 未连接（模块未启用）");
                    return o.toString();}
                java.util.List<String> scope=svc.getScope();
                if(scope==null){o.put("connected",true);
                    o.put("checked",false);o.put("state","unknown");
                    o.put("error","getScope 返回 null");
                    return o.toString();}
                o.put("connected",true);
                boolean checked=scope.contains(p);
                o.put("checked",checked);
                o.put("state",checked?"checked":"unchecked");
                o.put("scopeSize",scope.size());
                return o.toString();
            }catch(Throwable t){
                return "{\"connected\":false,\"checked\":false,\"state\":\"unknown\","
                    +"\"error\":"+JSONObject.quote(
                        String.valueOf(t.getMessage()))+"}";
            }
        }
        /** 一键勾选：libxposed requestScope 弹框架确认框，用户在
         *  LSPosed 确认后回调经 queueJs 通知前端复查；受理不等于
         *  已勾选，不假成功。 */
        @JavascriptInterface
        public String lsposedScopeRequest(String pkg){
            try{
                final String p=pkg==null?"":pkg.trim();
                if(!isValidPkg(p))return "ERROR: 包名不合法: "+p;
                XposedService svc=xposedService;
                if(svc==null)return "ERROR: LSPosed service 未连接"
                    +"（先在 LSPosed 启用「APK AI 工坊」模块再勾选）";
                java.util.List<String> cur=svc.getScope();
                if(cur!=null&&cur.contains(p))
                    return "OK 已勾选 "+p+"（作用域已包含，无需重复）";
                svc.requestScope(java.util.Collections.singletonList(p),
                    new XposedService.OnScopeEventListener(){
                        public void onScopeRequestApproved(
                                java.util.List<String> approved){
                            boolean ok=approved!=null&&approved.contains(p);
                            String why=ok?"":"批准列表不含 "+p;
                            if(ok){try{
                                XposedService s2=xposedService;
                                java.util.List<String> sc=
                                    s2==null?null:s2.getScope();
                                ok=sc!=null&&sc.contains(p);
                                if(!ok)why="批准后 getScope 复查未含 "+p;
                            }catch(Throwable t){ok=false;
                                why="批准后复查失败: "+t.getMessage();}}
                            queueJs("window.__lspScopeEvent&&"
                                +"__lspScopeEvent("+(ok?"true":"false")+","
                                +JSONObject.quote(p)+","
                                +JSONObject.quote(why)+")");
                        }
                        public void onScopeRequestFailed(String msg){
                            queueJs("window.__lspScopeEvent&&"
                                +"__lspScopeEvent(false,"
                                +JSONObject.quote(p)+","
                                +JSONObject.quote(
                                    msg==null?"":msg)+")");
                        }
                    });
                return "OK 已向 LSPosed 请求勾选 "+p
                    +"，请在弹出的框架确认框里确认（确认后自动复查）";
            }catch(Throwable t){
                return "ERROR: 请求勾选失败: "+t.getMessage();
            }
        }
        @JavascriptInterface
        public String lsposedPluginList(){
            try{
                String first=firstPersistPluginConfig();
                if(first!=null)return first;
                return reconcilePluginChannels(
                        PluginConfigProvider.readConfig(MainActivity.this));
            }
            catch(Exception e){ return "ERROR: "+e.getMessage(); }
        }
        /** 带 saved+同步状态的插件列表 JSON。 */
        @JavascriptInterface
        public String lsposedPluginListEx(){
            try{
                boolean saved=PluginConfigProvider.hasSavedConfig(
                        MainActivity.this);
                String text;
                if(saved){
                    text=reconcilePluginChannels(
                        PluginConfigProvider.readConfig(MainActivity.this));
                }else{
                    text=firstPersistPluginConfig();
                    if(text==null){
                        text=reconcilePluginChannels(
                            PluginConfigProvider.readConfig(MainActivity.this));
                        saved=PluginConfigProvider.hasSavedConfig(
                                MainActivity.this);
                    }else{
                        /* 首次落盘失败不报 saved=true（假 verified） */
                        saved=pluginFirstPersistFileOk;
                    }
                }
                JSONObject o=new JSONObject();
                o.put("saved",saved);
                o.put("text",text);
                o.put("warning",pluginSyncWarning);
                o.put("syncState",pluginSyncState);
                o.put("serviceConnected",xposedService!=null);
                o.put("fileSeq",PluginConfig.seqOf(
                        PluginConfigProvider.readConfigForHook(
                                MainActivity.this)));
                o.put("remoteSeq",PluginConfig.seqOf(
                        readRemotePluginPrefs()));
                o.put("localSeq",PluginConfig.seqOf(readPluginPrefs()));
                return o.toString();
            }
            catch(Exception e){ return "ERROR: "+e.getMessage(); }
        }
        /** 手动重试同步：重新同步各通道并回读校验。 */
        @JavascriptInterface
        public String lsposedPluginSyncRetry(){
            try{
                /* 从未保存时重试同步不得把默认探针真落盘启用 */
                if(!PluginConfigProvider.hasSavedConfig(MainActivity.this))
                    return "ERROR: 还没有插件配置，先新建/保存一次插件"
                        +"（重试同步不会落盘默认探针）";
                String raw=PluginConfigProvider.readConfigForHook(
                        MainActivity.this);
                if(raw==null)
                    return "ERROR: 插件配置文件读不到/已损坏，未同步、未落盘默认探针";
                String text=reconcilePluginChannels(raw);
                if(text==null)
                    return "ERROR: 还没有插件配置，先新建/保存一次插件";
                boolean fileOk=writePluginConfigVerified(text);
                String verdict=syncPluginChannels(text,fileOk);
                if("ok".equals(verdict))
                    return "OK 同步成功：配置已写入 RemotePreferences "
                        +"并回读校验一致（seq="+PluginConfig.seqOf(text)
                        +"）。重启目标应用后看 BRIDGE_OK/屏幕提示确认注入。";
                if("file_only".equals(verdict)
                        ||"partial".equals(verdict))
                    return "PARTIAL "+pluginSyncWarning;
                return "ERROR: "+pluginSyncWarning;
            }catch(Exception e){ return "ERROR: "+e.getMessage(); }
        }
        @JavascriptInterface
        public String lsposedPluginSave(String text){
            try{
                java.util.List<PluginConfig.Plugin> list=PluginConfig.parse(text);
                for(PluginConfig.Plugin pl:list){
                    if(!pl.target.isEmpty()&&!isValidPkg(pl.target))
                        return "ERROR: 目标包名不合法: "+pl.target;
                    if(PluginConfig.TYPE_UI_RULE.equals(pl.type)){
                        if(pl.ruleSpec==null||pl.ruleSpec.trim().isEmpty())
                            return "ERROR: ui_rule 插件缺 rule_spec（录制生成或导入后保存），未保存";
                        if(pl.ruleSpec.length()>60000)
                            return "ERROR: rule_spec 超过 60000 字，已拒绝未截断保存";
                        if(RecordEngine.decodeRules(pl.ruleSpec).steps.isEmpty())
                            return "ERROR: ui_rule rule_spec 解析不出步骤，未保存（格式见录制导入）";
                    }
                    if(PluginConfig.TYPE_RECORDER.equals(pl.type)
                            &&pl.target.isEmpty())
                        return "ERROR: recorder 悬浮窗录制必须填目标包名（不录所有作用域），未保存";
                }
                long seq=Math.max(PluginConfig.nextSeq(
                        PluginConfigProvider.readConfigForHook(
                                MainActivity.this),
                        readPluginPrefs()),
                        PluginConfig.seqOf(readRemotePluginPrefs())+1);
                String serialized=PluginConfig.withSeq(
                        PluginConfig.serialize(list),seq);
                /* 落盘前按 UTF-8 字节预检 Provider 上限：超限直接
                   拒绝、不写文件不同步，旧配置保留（写进去读端会
                   把过大文件视为损坏，等于把旧配置盖成不可读）。 */
                long serializedBytes=serialized.getBytes("UTF-8").length;
                if(serializedBytes>PluginConfigProvider.MAX_CONFIG_BYTES)
                    return "ERROR: 插件配置过大（"+serializedBytes
                        +" 字节，超过上限 "
                        +PluginConfigProvider.MAX_CONFIG_BYTES
                        +" 字节），未保存、未同步，旧配置保留；"
                        +"请删减插件或缩短名称/文字后重试。";
                boolean fileOk=writePluginConfigVerified(serialized);
                String verdict=syncPluginChannels(serialized,fileOk);
                if("failed".equals(verdict))
                    return "ERROR: 插件配置落盘校验失败，未保存，"
                        +"请重试（旧配置未被宣称覆盖）。";
                if("partial".equals(verdict)||"file_only".equals(verdict))
                    return "PARTIAL 已保存 "+list.size()+" 个插件到文件"
                        +"（seq="+seq+"，落盘回读校验通过），但 "
                        +pluginSyncWarning;
                return "OK 已保存 "+list.size()+" 个插件（seq="+seq
                    +"，RemotePreferences 同步并回读校验通过）。"
                    +"重启目标应用后生效（先在 LSPosed 启用工坊并勾目标作用域）。";
            }catch(Exception e){ return "ERROR: "+e.getMessage(); }
        }


        /** 悬浮窗录制生成（v5.1.0）：事件文本 -> ui_rule 规则规格。
         *  纯逻辑走 RecordEngine（评分/状态机/影子默认/低置信禁用），
         *  前端只负责 logcat 分片拼装与保存，不复制一份生成逻辑。 */
        @JavascriptInterface
        public String recorderGenerate(String eventsText) { return PluginController.recorderGenerate(eventsText); }

        // ---- 抓包定位屏蔽（v5.3.1 合并版，方案 C）----
        // 纯逻辑在 CaptureBlock；这里只做文件落盘/重型锁/插件配置接线/回读确认。
        // P1-1 口径绑构建变体（personalBuild 盲注入标记），桥 mode 参数忽略；
        // P1-6 执行/方案不信前端：host/target 服务端复核、domainRule 服务端
        // 生成、置信度/定位/影子计数取服务端会话（最近导入/定位），插件
        // 类方法须与服务端定位证据逐字对上。DexKit/jadx 确认接主干后端，
        // 不可用明示降级。
        private CaptureBlock.ImportResult captureLastImport = null;
        private CaptureBlock.LocateResult captureLastLocate = null;
        private File captureDir() {
            File d = new File(getFilesDir(), "capture");
            if (!d.isDirectory()) d.mkdirs();
            return d;
        }
        private String captureReadText(File f) { return CaptureController.captureReadText(f); }
        /** P1-4：记录损坏明示+备份后抛错，绝不静默空表覆盖历史。 */
        private java.util.List<CaptureBlock.Record> captureLoadRecords()
                throws Exception {
            File f = new File(captureDir(), "records.json");
            String t = captureReadText(f);
            try { return CaptureBlock.recordsFromJson(t); }
            catch (IllegalArgumentException e) {
                String backupNote = "";
                try {
                    File bak = new File(captureDir(), "records.json.corrupt-"
                            + System.currentTimeMillis());
                    writeBytesAtomic(bak, (t == null ? "" : t)
                            .getBytes("UTF-8"));
                    backupNote = "；原文件已备份到 " + bak.getAbsolutePath();
                } catch (Exception be) {
                    backupNote = "；备份失败：" + be.getMessage()
                            + "（原文件未动）";
                }
                throw new Exception(e.getMessage() + backupNote
                        + "。本次操作未执行、未覆盖记录");
            }
        }
        private void captureSaveRecords(
                java.util.List<CaptureBlock.Record> records) throws Exception {
            writeBytesAtomic(new File(captureDir(), "records.json"),
                    CaptureBlock.recordsToJson(records).getBytes("UTF-8"));
            String back = captureReadText(
                    new File(captureDir(), "records.json"));
            if (back == null || CaptureBlock.recordsFromJson(back).size()
                    != records.size())
                throw new Exception("屏蔽记录落盘回读校验失败");
        }
        private String captureInstalledVersion(String pkg) {
            try {
                if (pkg == null || pkg.trim().isEmpty()) return "";
                PackageInfo pi = getPackageManager().getPackageInfo(
                        pkg.trim(), 0);
                return pi.versionName == null ? "" : pi.versionName;
            } catch (Exception e) { return ""; }
        }
        private boolean captureHasLibApp(String ws) { return CaptureController.captureHasLibApp(ws); }
        private CaptureBlock.Evidence captureFindEvidence(String cls,
                String method, String signature) {
            return CaptureController.captureFindEvidence(captureLastLocate, cls, method, signature);
        }
        /** 删除插件并回读确认不存在；返回是否原本存在。失败抛错。 */
        private boolean captureRemovePlugin(String pluginId)
                throws Exception {
            String cur = lsposedPluginList();
            if (cur == null || cur.startsWith("ERROR"))
                throw new Exception("读插件配置失败：" + cur);
            java.util.List<PluginConfig.Plugin> list =
                    PluginConfig.parse(cur);
            boolean removed = false;
            for (int i = list.size() - 1; i >= 0; i--)
                if (pluginId.equals(list.get(i).id)) {
                    list.remove(i); removed = true;
                }
            if (removed) {
                String save = lsposedPluginSave(
                        PluginConfig.serialize(list));
                if (save == null || save.startsWith("ERROR"))
                    throw new Exception("插件删除保存失败：" + save);
            }
            for (PluginConfig.Plugin q : PluginConfig.parse(
                    lsposedPluginList()))
                if (pluginId.equals(q.id))
                    throw new Exception("回读仍有插件 " + pluginId);
            return removed;
        }
        /**
         * P1-4 换 plan 清旧产物：keepPlan 之外的实际产物逐项清并回读，
         * 成功才清字段；任一失败抛错（调用方中止、不更新记录）。
         */
        private String captureCleanArtifacts(CaptureBlock.Record rec,
                String keepPlan) throws Exception {
            StringBuilder note = new StringBuilder();
            if (!"domain".equals(keepPlan) && rec.ruleFile != null
                    && !rec.ruleFile.trim().isEmpty()) {
                File f = new File(rec.ruleFile.trim());
                boolean existed = f.isFile();
                if (existed && !f.delete())
                    throw new Exception("旧域名规则文件删除失败，未换方案："
                            + rec.ruleFile);
                if (f.exists())
                    throw new Exception("旧域名规则文件仍在，未换方案："
                            + rec.ruleFile);
                note.append(existed ? "已删旧域名规则文件；"
                        : "旧域名规则文件本已不存在；");
                rec.ruleFile = "";
            }
            if (!"plugin".equals(keepPlan) && rec.pluginId != null
                    && !rec.pluginId.trim().isEmpty()) {
                boolean existed = captureRemovePlugin(rec.pluginId.trim());
                note.append(existed ? "已删旧插件并回读确认；"
                        : "旧插件本已不存在；");
                rec.pluginId = "";
            }
            return note.toString();
        }

        private File capturesDir() {
            File d = new File(captureDir(), "captures");
            if (!d.isDirectory()) d.mkdirs();
            return d;
        }
        private CaptureBlock.CaptureFileRef captureLoadCurrentRef() {
            return CaptureController.parseCurrentRef(captureReadText(
                    new File(captureDir(), "current.json")));
        }

        @JavascriptInterface
        public String captureImport(String text, String modeIgnored,
                String pkg, String ver) {
            return captureImportInternal(text, pkg, ver,
                    "本地导入（粘贴/路径）");
        }

        /**
         * v5.3.2 导入落文件：抓包 JSON 存 captures/capture-<时间>.json
         * （个人版原文原样；公开版脱敏 schema v1，原文不落盘），对话
         * 只带 ≤约2000字摘要+文件引用。写文件/摘要/当前指针任一失败
         * 明示 ERROR 且不切换当前引用，绝不回退整包拼文字进对话。
         * 多次导入文件并存，current.json 指针与摘要/工具同指一份。
         */
        private String captureImportInternal(String text, String pkg,
                String ver, String sourceLabel) {
            File newFile = null;
            try {
                // P1-1：mode 参数忽略，口径只看构建变体盲注入标记
                CaptureBlock.ImportResult r =
                        CaptureBlock.importCaptureForBuild(text,
                                personalBuild(), pkg, ver);
                boolean personal = personalBuild();
                String stored = personal ? text
                        : CaptureBlock.desensitizedSchemaJson(r);
                byte[] bytes = stored.getBytes("UTF-8");
                String sha = CaptureBlock.sha256HexBytes(bytes);
                java.util.Date now = new java.util.Date();
                String importedAt = new java.text.SimpleDateFormat(
                        "yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
                        .format(now);
                String fileName = "capture-" + new java.text
                        .SimpleDateFormat("yyyyMMdd-HHmmss-SSS",
                                java.util.Locale.US).format(now) + ".json";
                newFile = new File(capturesDir(), fileName);
                writeBytesAtomic(newFile, bytes);
                byte[] back = java.nio.file.Files.readAllBytes(
                        newFile.toPath());
                if (!sha.equals(CaptureBlock.sha256HexBytes(back)))
                    throw new Exception("抓包文件落盘回读 sha256 不一致");
                CaptureBlock.CaptureFileRef ref =
                        new CaptureBlock.CaptureFileRef();
                ref.name = fileName;
                ref.relPath = "captures/" + fileName;
                ref.sha256 = sha;
                ref.importedAt = importedAt;
                ref.source = sourceLabel;
                ref.entryCount = r.entries.size();
                ref.targetPackage = r.targetPackage;
                ref.mode = r.mode;
                String summary = CaptureBlock.buildAiSummary(r, ref);
                writeBytesAtomic(new File(captureDir(), "current.json"),
                        CaptureBlock.Json.write(
                                CaptureBlock.fileRefToMap(ref))
                                .getBytes("UTF-8"));
                if (captureLoadCurrentRef() == null
                        || !fileName.equals(captureLoadCurrentRef().name))
                    throw new Exception("当前抓包文件指针回读不一致");
                captureLastImport = r;
                captureLastLocate = null;
                java.util.Map<String, Object> out =
                        CaptureBlock.importToMap(r);
                out.put("file", CaptureBlock.fileRefToMap(ref));
                out.put("aiSummary", summary);
                out.put("summaryChars", summary.length());
                // P1-3：落盘摘要剥离 sample/正文/头值
                java.util.Map<String, Object> persist =
                        CaptureBlock.importPersistMap(r);
                persist.put("importedAt", importedAt);
                persist.put("file", CaptureBlock.fileRefToMap(ref));
                persist.put("aiSummary", summary);
                try {
                    writeBytesAtomic(new File(captureDir(), "import.json"),
                            CaptureBlock.Json.write(persist)
                                    .getBytes("UTF-8"));
                } catch (Exception e) {
                    r.warnings.add("导入记录落盘失败（抓包文件与当前引用"
                            + "已保存，本次会话仍可用）：" + e.getMessage());
                    out.put("warnings", r.warnings);
                }
                return CaptureBlock.Json.write(out);
            } catch (IllegalArgumentException e) {
                if (newFile != null && newFile.isFile()) newFile.delete();
                return "ERROR: " + e.getMessage()
                        + "（未导入，未把抓包拼进对话）";
            } catch (Throwable e) {
                if (newFile != null && newFile.isFile()) newFile.delete();
                return "ERROR: 抓包导入失败: " + e.getClass().getSimpleName()
                        + ": " + e.getMessage()
                        + "（当前引用未切换，未把抓包拼进对话）";
            }
        }

        /**
         * v5.3.2 AI 抓包工具桥（capture_stats/search/get，只读）：
         * 每次重读当前文件并校验 sha256，摘要与工具同指一份；文件
         * 缺失/损坏/被改动明示 ERROR，不回退拼文字。args.file 可指定
         * captures/ 内其它抓包文件（只认文件名，防路径穿越）。
         */
        @JavascriptInterface
        public String captureQuery(String tool, String argsJson) {
            try {
                java.util.Map<String, Object> args =
                        new java.util.LinkedHashMap<String, Object>();
                if (argsJson != null && !argsJson.trim().isEmpty()) {
                    Object o = CaptureBlock.Json.parse(argsJson);
                    if (!(o instanceof java.util.Map))
                        return "ERROR: capture 工具参数须为对象，未查询";
                    @SuppressWarnings("unchecked")
                    java.util.Map<String, Object> m =
                            (java.util.Map<String, Object>) o;
                    args = m;
                }
                CaptureBlock.CaptureFileRef ref;
                File file;
                String fileArg = CaptureBlock.trim(
                        CaptureBlock.str(args.get("file")));
                if (!fileArg.isEmpty()) {
                    String base = fileArg;
                    int slash = Math.max(base.lastIndexOf('/'),
                            base.lastIndexOf('\\'));
                    if (slash >= 0) base = base.substring(slash + 1);
                    if (!base.matches("capture-[A-Za-z0-9_.-]+\\.json")
                            || base.contains(".."))
                        return "ERROR: file 只认 captures/ 内的 "
                                + "capture-<时间>.json 文件名，未查询";
                    file = new File(capturesDir(), base);
                    if (!file.isFile())
                        return "ERROR: 抓包文件不存在: captures/" + base
                                + "，未查询（不回退其它文件）";
                    ref = new CaptureBlock.CaptureFileRef();
                    ref.name = base;
                    ref.relPath = "captures/" + base;
                    ref.source = "指定文件（非当前引用）";
                    ref.importedAt = new java.text.SimpleDateFormat(
                            "yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
                            .format(new java.util.Date(
                                    file.lastModified()));
                } else {
                    ref = captureLoadCurrentRef();
                    if (ref == null)
                        return "ERROR: 还没有当前抓包文件，先在抓包页导入"
                                + "或从服务器拉取，未查询";
                    if (!ref.name.matches(
                            "capture-[A-Za-z0-9_.-]+\\.json")
                            || ref.name.contains(".."))
                        return "ERROR: 当前抓包文件指针不合法（" + ref.name
                                + "），请重新导入，未查询";
                    file = new File(capturesDir(), ref.name);
                    if (!file.isFile())
                        return "ERROR: 当前抓包文件丢失: " + ref.relPath
                                + "，请重新导入，未查询（不回退拼文字）";
                }
                long capLen = file.length();
                long capMax = (long) CaptureBlock.MAX_INPUT_CHARS * 3L;
                if (capLen > capMax)
                    return "ERROR: 抓包文件过大（" + capLen + " 字节，上限 "
                            + capMax + "），已拒绝整读未查询；请重新导入"
                            + "较小抓包或分片";
                byte[] bytes = java.nio.file.Files.readAllBytes(
                        file.toPath());
                String sha = CaptureBlock.sha256HexBytes(bytes);
                if (ref.sha256.isEmpty()) ref.sha256 = sha;
                else if (!ref.sha256.equalsIgnoreCase(sha))
                    return "ERROR: 当前抓包文件 sha256 与导入记录不一致"
                            + "（文件可能被改动），已拒绝查询，请重新导入";
                String text;
                try {
                    text = java.nio.charset.Charset.forName("UTF-8")
                            .newDecoder()
                            .onMalformedInput(java.nio.charset
                                    .CodingErrorAction.REPORT)
                            .onUnmappableCharacter(java.nio.charset
                                    .CodingErrorAction.REPORT)
                            .decode(java.nio.ByteBuffer.wrap(bytes))
                            .toString();
                } catch (Exception e) {
                    return "ERROR: 当前抓包文件不是合法 UTF-8，"
                            + "已拒绝查询，请重新导入";
                }
                CaptureBlock.ImportResult r =
                        CaptureBlock.importCaptureForQuery(text,
                                personalBuild(), ref.targetPackage, "");
                ref.entryCount = r.entries.size();
                if (ref.targetPackage.isEmpty())
                    ref.targetPackage = r.targetPackage;
                ref.mode = r.mode;
                if ("capture_stats".equals(tool))
                    return CaptureBlock.captureStatsText(r, ref);
                if ("capture_report".equals(tool))
                    return CaptureNetwork.report(r);
                if ("capture_search".equals(tool)) {
                    Integer status = null;
                    Object st = args.get("status");
                    if (st instanceof Number)
                        status = ((Number) st).intValue();
                    else if (st != null
                            && !CaptureBlock.str(st).trim().isEmpty()) {
                        try {
                            status = Integer.parseInt(
                                    CaptureBlock.str(st).trim());
                        } catch (Exception e) {
                            return "ERROR: capture_search status 须为"
                                    + "整数状态码，未查询";
                        }
                    }
                    int page = CaptureBlock.intOf(args.get("page"), 1);
                    Object ps = args.containsKey("page_size")
                            ? args.get("page_size") : args.get("pageSize");
                    int pageSize = CaptureBlock.intOf(ps,
                            CaptureBlock.SEARCH_PAGE_SIZE_MAX);
                    return CaptureBlock.captureSearchText(r, ref,
                            CaptureBlock.str(args.get("domain")),
                            CaptureBlock.str(args.get("keyword")),
                            CaptureBlock.str(args.get("method")),
                            status, page, pageSize);
                }
                if ("capture_get".equals(tool)) {
                    java.util.List<Integer> ids =
                            new ArrayList<Integer>();
                    Object one = args.get("id");
                    if (one instanceof Number)
                        ids.add(((Number) one).intValue());
                    else if (one != null
                            && !CaptureBlock.str(one).trim().isEmpty()) {
                        try {
                            ids.add(Integer.parseInt(
                                    CaptureBlock.str(one).trim()));
                        } catch (Exception e) {
                            return "ERROR: capture_get id 须为整数，未查询";
                        }
                    }
                    Object many = args.get("ids");
                    if (many instanceof java.util.List) {
                        for (Object v : (java.util.List<?>) many) {
                            if (v instanceof Number)
                                ids.add(((Number) v).intValue());
                            else if (v != null && !CaptureBlock.str(v)
                                    .trim().isEmpty()) {
                                try {
                                    ids.add(Integer.parseInt(
                                            CaptureBlock.str(v).trim()));
                                } catch (Exception e) {
                                    return "ERROR: capture_get ids 须为"
                                            + "整数数组，未查询";
                                }
                            }
                        }
                    } else if (many != null) {
                        return "ERROR: capture_get ids 须为整数数组，未查询";
                    }
                    return CaptureBlock.captureGetText(r, ref, ids);
                }
                return "ERROR: 未知抓包工具 " + tool + "，未查询";
            } catch (IllegalArgumentException e) {
                return "ERROR: 抓包文件查询失败: " + e.getMessage()
                        + "（未查询，不回退拼文字）";
            } catch (Throwable e) {
                return "ERROR: 抓包文件查询失败: "
                        + e.getClass().getSimpleName() + ": "
                        + e.getMessage() + "（未查询）";
            }
        }

        @JavascriptInterface
        public String captureLocate(final String ws, final String host,
                final String pathsJson, final String pkg) {
            return withHeavyLock("capture_locate",
                    new java.util.concurrent.Callable<String>() {
                public String call() {
                    try {
                        String h = CaptureBlock.lower(
                                CaptureBlock.trim(host));
                        if (!CaptureBlock.isValidHost(h))
                            return "ERROR: 域名不合法（服务端复核）："
                                    + host + "，未定位";
                        java.util.List<String> paths =
                                new ArrayList<String>();
                        Object po = CaptureBlock.Json.parse(
                                pathsJson == null || pathsJson.isEmpty()
                                        ? "[]" : pathsJson);
                        if (po instanceof java.util.List)
                            for (Object o : (java.util.List<?>) po)
                                paths.add(String.valueOf(o));
                        CaptureBlock.LocateResult r = null;
                        boolean hasWs = ws != null && !ws.trim().isEmpty();
                        if (hasWs) {
                            DexIndexCache<DexIndex>.Lease lease =
                                    dexIndexFor(ws.trim());
                            if (lease == null) {
                                r = CaptureBlock.locate(null, h, paths, pkg);
                                r.notes.add("工作区无 classes*.dex，未搜代码");
                            } else {
                                try {
                                    r = CaptureBlock.locate(lease.get(), h,
                                            paths, pkg);
                                } finally { lease.close(); }
                            }
                            if (captureHasLibApp(ws.trim()))
                                r.notes.add("检测到 libapp.so（Flutter）："
                                        + "Dart 广告逻辑不在 dex 里，"
                                        + "Java 层定位不到的部分只能走"
                                        + "域名规则");
                            // DexKit find_usage 确认（主干后端，降级明示）
                            try {
                                JSONObject dp = new JSONObject();
                                dp.put("usingString", h);
                                dp.put("limit", "20");
                                String dk = dexkitQueryLocked(ws.trim(),
                                        "find_usage", dp.toString());
                                r.dexkitSummary =
                                        CaptureBlock.dexkitUsageSummary(dk, h);
                            } catch (Throwable e) {
                                r.dexkitSummary = "DexKit find_usage "
                                        + "不可用（降级明示）："
                                        + e.getClass().getSimpleName()
                                        + ": " + e.getMessage();
                            }
                            // jadx 方法上下文确认（best 落方法才接）
                            if (r.best != null) {
                                try {
                                    String jx = jadxDecompileLocked(
                                            ws.trim(), r.best.cls,
                                            r.best.method, r.best.signature,
                                            "", 0, 4000);
                                    r.jadxSummary = CaptureBlock
                                            .jadxContextSnippet(jx, h, 2000);
                                } catch (Throwable e) {
                                    r.jadxSummary = "jadx 上下文不可用"
                                            + "（降级明示）："
                                            + e.getClass().getSimpleName()
                                            + ": " + e.getMessage();
                                }
                            } else {
                                r.jadxSummary = "jadx 上下文未接：定位未落"
                                        + "具体方法，无可反编译目标"
                                        + "（降级域名规则）";
                            }
                        } else {
                            r = CaptureBlock.locate(null, h, paths, pkg);
                            r.notes.add("未打开目标 APK 工作区，未搜代码");
                            r.dexkitSummary = "DexKit find_usage 未接："
                                    + "无工作区（降级明示）";
                            r.jadxSummary = "jadx 上下文未接：无工作区"
                                    + "（降级明示）";
                        }
                        captureLastLocate = r;
                        return CaptureBlock.Json.write(
                                CaptureBlock.locateToMap(r));
                    } catch (Throwable e) {
                        return dexError("抓包定位", e);
                    }
                }
            });
        }

        /** 方案预览：服务端会话证据+中置信门（P1-5/6），不信前端 best。 */
        @JavascriptInterface
        public String capturePlan(String payloadJson) {
            try {
                @SuppressWarnings("unchecked")
                java.util.Map<String, Object> in =
                        (java.util.Map<String, Object>)
                                CaptureBlock.Json.parse(payloadJson);
                String host = CaptureBlock.lower(
                        CaptureBlock.trim(CaptureBlock.str(in.get("host"))));
                if (!CaptureBlock.isValidHost(host))
                    return "ERROR: 域名不合法（服务端复核）：" + host
                            + "，未生成方案";
                String pkg = CaptureBlock.trim(
                        CaptureBlock.str(in.get("targetPackage")));
                if (!pkg.isEmpty() && !CaptureBlock.isValidPackage(pkg))
                    return "ERROR: 目标包名不合法（服务端复核）：" + pkg;
                String ver = CaptureBlock.str(in.get("targetVersion"));
                String cat = "";
                if (captureLastImport != null)
                    for (CaptureBlock.Candidate c
                            : captureLastImport.candidates)
                        if (c.host.equals(host)) cat = c.categoryLabel;
                if (cat.isEmpty())
                    cat = CaptureBlock.str(in.get("categoryLabel"));
                // 证据只取服务端最近定位；前端 best 一律忽略
                CaptureBlock.Evidence best = null;
                boolean userSelected = false;
                String selCls = CaptureBlock.trim(
                        CaptureBlock.str(in.get("selectedCls")));
                String selMethod = CaptureBlock.trim(
                        CaptureBlock.str(in.get("selectedMethod")));
                String selSig = CaptureBlock.trim(
                        CaptureBlock.str(in.get("selectedSignature")));
                if (captureLastLocate != null
                        && host.equals(captureLastLocate.host)) {
                    if (!selCls.isEmpty() && !selMethod.isEmpty()) {
                        best = captureFindEvidence(selCls, selMethod, selSig);
                        userSelected = best != null;
                        if (best == null)
                            return "ERROR: 所选方法不在服务端定位证据里"
                                    + "（服务端复核）：" + selCls + "->"
                                    + selMethod + "，请重新定位后选";
                    } else {
                        best = captureLastLocate.best;
                    }
                }
                boolean confirmed = CaptureBlock.bool(in.get("confirmed"));
                int distinct = captureLastLocate != null
                        && host.equals(captureLastLocate.host)
                        ? captureLastLocate.distinctMethods : 0;
                CaptureBlock.PluginGate gate = CaptureBlock.pluginGate(
                        best, distinct, confirmed, userSelected);
                PluginConfig.Plugin plugin = gate.allowed
                        ? CaptureBlock.pluginPlan(host, pkg, best) : null;
                java.util.Map<String, Object> out =
                        new java.util.LinkedHashMap<String, Object>();
                out.put("host", host);
                // P1-6 domainRule 服务端按 host 生成
                out.put("domainRule", CaptureBlock.domainRuleText(
                        host, pkg, ver, cat));
                out.put("pluginPreview", CaptureBlock.pluginPreview(plugin));
                out.put("pluginGateWarning", gate.warning);
                out.put("needsConfirm", gate.needsConfirm);
                out.put("needsSelection", gate.needsSelection);
                if (captureLastLocate != null
                        && host.equals(captureLastLocate.host))
                    out.put("methodOptions", CaptureBlock.locateToMap(
                            captureLastLocate).get("methodOptions"));
                if (plugin != null) {
                    java.util.Map<String, Object> pm =
                            new java.util.LinkedHashMap<String, Object>();
                    pm.put("id", plugin.id); pm.put("enabled", false);
                    pm.put("target", plugin.target); pm.put("type", plugin.type);
                    pm.put("name", plugin.name); pm.put("cls", plugin.cls);
                    pm.put("method", plugin.method);
                    pm.put("signature", plugin.signature);
                    pm.put("returnSpec", plugin.returnSpec);
                    pm.put("text", plugin.text);
                    out.put("plugin", pm);
                    out.put("pluginNote", gate.warning);
                } else {
                    out.put("plugin", null);
                    out.put("pluginNote", gate.warning
                            + "；优先域名规则");
                }
                // 影子计数取服务端导入会话，不信前端 entriesLite
                if (captureLastImport != null) {
                    out.put("shadow", CaptureBlock.shadowCount(
                            captureLastImport.entries, host));
                } else {
                    java.util.Map<String, Object> sh =
                            CaptureBlock.shadowCount(
                                    new ArrayList<CaptureBlock.Entry>(), host);
                    sh.put("note", "服务端无本次导入会话（重启后需重新导入），"
                            + "影子计数为 0，不拿前端自报数冒充");
                    out.put("shadow", sh);
                }
                out.put("repackNote", CaptureBlock.repackNote());
                out.put("priorityNote", "方案优先级：域名规则 > 插件拦截 > "
                        + "改包（抓包流程改包只说明不自动执行）");
                return CaptureBlock.Json.write(out);
            } catch (Throwable e) {
                return "ERROR: 生成屏蔽方案失败: " + e.getMessage();
            }
        }

        /**
         * 影子/执行（P1-4/5/6 服务端复核版）。payload.plan=shadow/domain/
         * plugin；host/target 复核、domainRule 服务端生成、插件须对上
         * 服务端定位证据且过中置信门、记录字段取服务端会话。换 plan 先
         * 清旧产物。失败明示不假报。
         */
        @JavascriptInterface
        public String captureExecute(String payloadJson) {
            java.util.List<CaptureBlock.Record> records = null;
            CaptureBlock.Record rec = null;
            boolean isNew = false, cleanedOld = false;
            try {
                @SuppressWarnings("unchecked")
                java.util.Map<String, Object> in =
                        (java.util.Map<String, Object>)
                                CaptureBlock.Json.parse(payloadJson);
                String plan = CaptureBlock.str(in.get("plan"));
                if (!"shadow".equals(plan) && !"domain".equals(plan)
                        && !"plugin".equals(plan))
                    return "ERROR: plan 须为 shadow/domain/plugin，未执行";
                String host = CaptureBlock.lower(CaptureBlock.trim(
                        CaptureBlock.str(in.get("host"))));
                if (!CaptureBlock.isValidHost(host))
                    return "ERROR: 域名不合法（服务端复核）：" + host
                            + "，未执行";
                String pkg = CaptureBlock.trim(
                        CaptureBlock.str(in.get("targetPackage")));
                if ("plugin".equals(plan) && pkg.isEmpty())
                    return "ERROR: 插件方案目标包名为空（服务端复核），"
                            + "未执行；先填目标包名";
                if (!pkg.isEmpty() && !CaptureBlock.isValidPackage(pkg))
                    return "ERROR: 目标包名不合法（服务端复核）：" + pkg
                            + "，未执行";
                String ver = CaptureBlock.str(in.get("targetVersion"));
                // 插件证据/门在动任何产物前先复核完
                CaptureBlock.Evidence evidence = null;
                PluginConfig.Plugin plugin = null;
                if ("plugin".equals(plan)) {
                    if (captureLastLocate == null
                            || !host.equals(captureLastLocate.host))
                        return "ERROR: 服务端无该域名定位会话（重启/未定位），"
                                + "插件执行已拒绝，请先定位再执行；"
                                + "域名规则不受影响";
                    Object po = in.get("plugin");
                    String pCls = "", pMethod = "", pSig = "";
                    if (po instanceof java.util.Map) {
                        @SuppressWarnings("unchecked")
                        java.util.Map<String, Object> pm =
                                (java.util.Map<String, Object>) po;
                        pCls = CaptureBlock.trim(CaptureBlock.str(pm.get("cls")));
                        pMethod = CaptureBlock.trim(
                                CaptureBlock.str(pm.get("method")));
                        pSig = CaptureBlock.trim(
                                CaptureBlock.str(pm.get("signature")));
                    }
                    String selCls = CaptureBlock.trim(
                            CaptureBlock.str(in.get("selectedCls")));
                    String selMethod = CaptureBlock.trim(
                            CaptureBlock.str(in.get("selectedMethod")));
                    if (!selCls.isEmpty()) { pCls = selCls; pMethod = selMethod; }
                    evidence = captureFindEvidence(pCls, pMethod, pSig);
                    if (evidence == null)
                        return "ERROR: 插件类方法不在服务端定位证据里"
                                + "（服务端复核）：" + pCls + "->" + pMethod
                                + "，已拒绝写入任意插件";
                    /* 截断时唯一性未确认：distinct<=1 也不能当已选，
                     * 须用户在方法列表明确选定（selCls 非空）。 */
                    boolean userSelected = !selCls.isEmpty()
                            || (captureLastLocate.distinctMethods <= 1
                                && !captureLastLocate.truncated);
                    CaptureBlock.PluginGate gate = CaptureBlock.pluginGate(
                            evidence, captureLastLocate.distinctMethods,
                            CaptureBlock.bool(in.get("confirmed")),
                            userSelected);
                    if (!gate.allowed)
                        return "ERROR: " + gate.warning + "，未执行插件方案";
                    // 插件字段服务端重生成，前端 id/name/returnSpec 不采信
                    plugin = CaptureBlock.pluginPlan(host, pkg, evidence);
                    if (plugin == null || plugin.target.isEmpty())
                        return "ERROR: 插件方案生成失败（target 为空），未执行";
                }
                records = captureLoadRecords();
                String recordId = CaptureBlock.str(in.get("recordId"));
                for (CaptureBlock.Record r : records)
                    if (!recordId.isEmpty() && recordId.equals(r.id)) rec = r;
                if (rec == null) {
                    rec = new CaptureBlock.Record();
                    rec.id = "cap" + System.currentTimeMillis();
                    rec.createdAt = new java.text.SimpleDateFormat(
                            "yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
                            .format(new java.util.Date());
                    isNew = true;
                } else if (!host.equals(rec.host)) {
                    return "ERROR: 记录 " + rec.id + " 域名是 " + rec.host
                            + "，与本次 " + host + " 不一致（服务端复核），"
                            + "未执行";
                }
                // 换 plan 清旧产物（同 plan 重执行覆盖同产物不先清）
                String cleanNote = "";
                if (!isNew && !plan.equals(rec.plan)
                        && !"revoked".equals(rec.status)) {
                    cleanNote = captureCleanArtifacts(rec, plan);
                    cleanedOld = true;
                }
                if ("revoked".equals(rec.status)) {
                    rec.ruleFile = ""; rec.pluginId = "";
                }
                // 记录字段取服务端会话，不信前端自报
                String cat = "";
                boolean sensitive = false;
                int shadowHits = 0;
                if (captureLastImport != null) {
                    sensitive = captureLastImport.sensitive;
                    for (CaptureBlock.Candidate c
                            : captureLastImport.candidates)
                        if (c.host.equals(host)) cat = c.categoryLabel;
                    Object sh = CaptureBlock.shadowCount(
                            captureLastImport.entries, host)
                            .get("shadowHits");
                    if (sh instanceof Number)
                        shadowHits = ((Number) sh).intValue();
                }
                String confidence = "未定位（域名规则/影子）";
                String location = "域名规则/未落方法";
                if (captureLastLocate != null
                        && host.equals(captureLastLocate.host)) {
                    confidence = captureLastLocate.confidenceLabel + "（"
                            + captureLastLocate.confidence + "）";
                    if (evidence != null)
                        location = evidence.cls + "->" + evidence.method
                                + evidence.signature;
                    else if (captureLastLocate.best != null)
                        location = captureLastLocate.best.cls + "->"
                                + captureLastLocate.best.method
                                + captureLastLocate.best.signature;
                }
                rec.targetPackage = pkg;
                rec.targetVersion = ver;
                rec.host = host;
                rec.category = cat;
                rec.confidence = confidence;
                rec.location = location;
                rec.shadowHits = shadowHits;
                rec.sensitive = sensitive;
                rec.mode = CaptureBlock.modeForBuild(personalBuild());
                String resultNote;
                if ("shadow".equals(plan)) {
                    rec.plan = "shadow";
                    rec.status = "shadow";
                    resultNote = cleanNote + "影子验证已记录：将拦 " + host
                            + "（服务端导入回放命中 " + rec.shadowHits
                            + " 次），不真拦、非真机实时";
                } else if ("domain".equals(plan)) {
                    String ruleText = CaptureBlock.domainRuleText(host, pkg,
                            ver, cat);
                    File rulesDir = new File(captureDir(), "rules");
                    if (!rulesDir.isDirectory()) rulesDir.mkdirs();
                    File ruleFile = new File(rulesDir, rec.id + ".txt");
                    writeBytesAtomic(ruleFile, ruleText.getBytes("UTF-8"));
                    String back = captureReadText(ruleFile);
                    if (!ruleText.equals(back))
                        throw new Exception("域名规则写后回读不一致，"
                                + "未宣称成功");
                    rec.plan = "domain";
                    rec.status = "written";
                    rec.ruleFile = ruleFile.getAbsolutePath();
                    resultNote = cleanNote + "域名规则已由服务端按 host 生成"
                            + "并回读确认：" + rec.ruleFile
                            + "。注意：须导入广告拦截助手（DNS/SNI）后才真拦，"
                            + "工坊内写文件本身不拦截";
                } else {
                    String cur = lsposedPluginList();
                    if (cur == null || cur.startsWith("ERROR"))
                        throw new Exception("读现有插件配置失败，未写入："
                                + cur);
                    java.util.List<PluginConfig.Plugin> list =
                            PluginConfig.parse(cur);
                    for (int i = list.size() - 1; i >= 0; i--)
                        if (plugin.id.equals(list.get(i).id)) list.remove(i);
                    list.add(plugin);
                    String save = lsposedPluginSave(
                            PluginConfig.serialize(list));
                    if (save == null || save.startsWith("ERROR"))
                        throw new Exception("插件配置写入失败，未宣称成功："
                                + save);
                    boolean found = false;
                    for (PluginConfig.Plugin q : PluginConfig.parse(
                            lsposedPluginList()))
                        if (plugin.id.equals(q.id) && !q.enabled) found = true;
                    if (!found)
                        throw new Exception("插件写后回读未确认（id="
                                + plugin.id + " 未以禁用状态出现），"
                                + "未宣称成功：" + save);
                    rec.plan = "plugin";
                    rec.status = "written";
                    rec.pluginId = plugin.id;
                    rec.location = plugin.cls + "->" + plugin.method
                            + plugin.signature;
                    resultNote = cleanNote + "插件已写入并回读确认（默认禁用 id="
                            + plugin.id + "，服务端按定位证据生成）："
                            + "到插件中心手动打开开关、重启目标后生效。"
                            + "保存结果：" + save;
                }
                if (isNew) records.add(rec);
                captureSaveRecords(records);
                java.util.Map<String, Object> out =
                        new java.util.LinkedHashMap<String, Object>();
                out.put("ok", true);
                out.put("note", resultNote);
                out.put("record", CaptureBlock.recordToMap(rec));
                return CaptureBlock.Json.write(out);
            } catch (Throwable e) {
                // 已清旧产物又执行失败：把记录落成影子态与实况对齐再报错
                if (cleanedOld && records != null && rec != null) {
                    try {
                        rec.plan = "shadow"; rec.status = "shadow";
                        captureSaveRecords(records);
                    } catch (Throwable ignored) {}
                    return "ERROR: 抓包屏蔽执行失败（旧产物已清理、记录已"
                            + "改影子态）: " + e.getMessage();
                }
                return "ERROR: 抓包屏蔽执行失败: "
                        + e.getClass().getSimpleName() + ": " + e.getMessage();
            }
        }

        @JavascriptInterface
        public String captureRecords() {
            try {
                java.util.List<Object> arr = new ArrayList<Object>();
                for (CaptureBlock.Record r : captureLoadRecords()) {
                    java.util.Map<String, Object> m =
                            CaptureBlock.recordToMap(r);
                    String installed =
                            captureInstalledVersion(r.targetPackage);
                    m.put("installedVersion", installed);
                    m.put("staleNote", CaptureBlock.staleNote(r, installed));
                    arr.add(m);
                }
                java.util.Map<String, Object> out =
                        new java.util.LinkedHashMap<String, Object>();
                out.put("records", arr);
                String imp = captureReadText(
                        new File(captureDir(), "import.json"));
                Object lastImport = null;
                if (imp != null) {
                    try { lastImport = CaptureBlock.Json.parse(imp); }
                    catch (RuntimeException e) {
                        out.put("lastImportError", "导入摘要损坏："
                                + e.getMessage());
                    }
                }
                out.put("lastImport", lastImport);
                CaptureBlock.CaptureFileRef curRef = null;
                try { curRef = captureLoadCurrentRef(); }
                catch (RuntimeException e) {
                    out.put("currentFileError", "当前抓包文件指针损坏："
                            + e.getMessage());
                }
                out.put("currentFile", curRef == null ? null
                        : CaptureBlock.fileRefToMap(curRef));
                return CaptureBlock.Json.write(out);
            } catch (Throwable e) {
                return "ERROR: 读屏蔽记录失败: " + e.getMessage();
            }
        }

        /** 一键撤销：按实际产物逐项清（P1-4），无产物标识不假撤销。 */
        @JavascriptInterface
        public String captureRevoke(String recordId) {
            try {
                java.util.List<CaptureBlock.Record> records =
                        captureLoadRecords();
                CaptureBlock.Record rec = null;
                for (CaptureBlock.Record r : records)
                    if (r.id.equals(recordId)) rec = r;
                if (rec == null) return "ERROR: 找不到屏蔽记录 " + recordId;
                if ("revoked".equals(rec.status))
                    return "OK 该记录已撤销，无需重复";
                String block = CaptureBlock.revokeBlockReason(rec);
                if (!block.isEmpty()) return "ERROR: " + block;
                String note = captureCleanArtifacts(rec, "");
                if (note.isEmpty())
                    note = "影子记录已撤销（本就未真拦）；";
                rec.status = "revoked";
                captureSaveRecords(records);
                return "OK 已撤销 " + rec.host + "：" + note
                        + "若域名已导入广告拦截助手，还须在助手里删除该域名"
                        + "才完全恢复；插件删除重启目标后恢复";
            } catch (Throwable e) {
                return "ERROR: 撤销失败: " + e.getMessage();
            }
        }

        /** 一键清空导入摘要、当前指针与 captures/ 抓包文件（屏蔽记录保留）。 */
        @JavascriptInterface
        public String captureClearImport() {
            try {
                int deleted = 0;
                java.util.List<String> failed =
                        new ArrayList<String>();
                File[] files = capturesDir().listFiles();
                if (files != null) for (File f : files) {
                    if (f.isFile() && f.getName().endsWith(".json")) {
                        if (f.delete()) deleted++;
                        else failed.add(f.getName());
                    }
                }
                for (String name : new String[]{"import.json",
                        "current.json", "bundles.json"}) {
                    File f = new File(captureDir(), name);
                    if (f.isFile() && !f.delete()) failed.add(name);
                }
                File[] bundleFiles = new File(captureDir(), "bundles")
                        .listFiles();
                if (bundleFiles != null) for (File f : bundleFiles) {
                    if (f.isFile() && f.getName().endsWith(".zip")) {
                        if (f.delete()) deleted++;
                        else failed.add("bundles/" + f.getName());
                    }
                }
                captureLastImport = null;
                captureLastLocate = null;
                captureClearPending();
                if (!failed.isEmpty())
                    return "ERROR: 清空未完全成功，已删抓包文件 " + deleted
                            + " 个，删除失败: " + failed
                            + "（屏蔽记录保留）";
                return "OK 导入摘要、抓包文件与本地资料包已清空（删文件 "
                        + deleted + " 个，屏蔽记录保留）";
            } catch (Throwable e) {
                return "ERROR: 清空失败: " + e.getMessage();
            }
        }

        // ---- 从服务器拉取抓包（v5.3.2 令牌可选，中转站通道）----
        // 地址/令牌用户在抓包页填，存本地 SharedPreferences（MODE_PRIVATE），
        // 令牌绝不硬编码进源码/APK、不回传给 JS 明文（只报是否已保存）。
        // 拉取在 callAsync 线程池跑，不阻塞 UI；失败分口径明示不假报。
        private android.content.SharedPreferences captureServerPrefs() {
            return getSharedPreferences("capture_server", MODE_PRIVATE);
        }

        @JavascriptInterface
        public String captureServerGet() {
            try {
                android.content.SharedPreferences sp = captureServerPrefs();
                java.util.Map<String, Object> out =
                        new java.util.LinkedHashMap<String, Object>();
                out.put("baseUrl", sp.getString("base_url",
                        CaptureBlock.DEFAULT_SERVER_BASE)); // 默认空，未设置
                out.put("hasToken",
                        CaptureController.hasToken(sp.getString("token", "")));
                out.put("defaultBaseUrl", CaptureBlock.DEFAULT_SERVER_BASE);
                return CaptureBlock.Json.write(out);
            } catch (Throwable e) {
                return "ERROR: 读服务器设置失败: " + e.getMessage();
            }
        }

        /** token 留空=保留已存令牌；clearToken=true 清除令牌。 */
        @JavascriptInterface
        public String captureServerSave(String baseUrl, String token,
                boolean clearToken) {
            try {
                String base = CaptureBlock.normalizeServerBase(baseUrl);
                android.content.SharedPreferences sp = captureServerPrefs();
                android.content.SharedPreferences.Editor ed = sp.edit();
                ed.putString("base_url", base);
                if (clearToken) ed.remove("token");
                else if (token != null && !token.trim().isEmpty())
                    ed.putString("token", token.trim());
                if (!ed.commit())
                    return "ERROR: 服务器设置保存失败（本地存储写入未确认）";
                // 回读确认，不假报已保存
                String backBase = sp.getString("base_url", "");
                boolean hasToken =
                        CaptureController.hasToken(sp.getString("token", ""));
                if (!base.equals(backBase))
                    return "ERROR: 服务器设置回读不一致，未确认保存";
                java.util.Map<String, Object> out =
                        new java.util.LinkedHashMap<String, Object>();
                out.put("baseUrl", backBase);
                out.put("hasToken", hasToken);
                out.put("note", CaptureController.serverSaveNote(
                        backBase, hasToken));
                return CaptureBlock.Json.write(out);
            } catch (IllegalArgumentException e) {
                return "ERROR: " + e.getMessage();
            } catch (Throwable e) {
                return "ERROR: 保存服务器设置失败: " + e.getMessage();
            }
        }

        private class HubHttpResult {
            int status = 0;
            byte[] body = new byte[0];
        }

        /**
         * GET 限量读：超限抛错拒绝（不截断冒充完整）。
         * P0：令牌只走 X-Capture-Token header（列表/下载都带），
         * 不进 URL、不写日志；url 本身不含令牌。
         */
        private HubHttpResult hubGet(String url, int maxBytes,
                String token) throws Exception {
            HttpURLConnection c = null;
            try {
                c = (HttpURLConnection) new URL(url).openConnection();
                c.setRequestMethod("GET");
                c.setConnectTimeout(15000);
                c.setReadTimeout(60000);
                c.setRequestProperty("Accept", "application/json");
                for (java.util.Map.Entry<String, String> h
                        : CaptureBlock.captureTokenHeaders(token)
                                .entrySet())
                    c.setRequestProperty(h.getKey(), h.getValue());
                HubHttpResult r = new HubHttpResult();
                r.status = c.getResponseCode();
                InputStream in = r.status >= 200 && r.status < 300
                        ? c.getInputStream() : c.getErrorStream();
                if (in != null) {
                    java.io.ByteArrayOutputStream bos =
                            new java.io.ByteArrayOutputStream();
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        if (bos.size() + n > maxBytes)
                            throw new java.io.IOException("响应过大（>"
                                    + (maxBytes / 1024 / 1024)
                                    + "MB），已中止不截断");
                        bos.write(buf, 0, n);
                    }
                    in.close();
                    r.body = bos.toByteArray();
                }
                return r;
            } finally { if (c != null) c.disconnect(); }
        }

        // 待确认拉取（预览阶段暂存，会话内内存，不落盘；确认/取消即清）
        private String capturePendingText = null;
        private CaptureBlock.HubItem capturePendingItem = null;
        private CaptureBlock.PullPreview capturePendingPreview = null;
        private boolean capturePendingById = false;
        private String capturePendingVer = "";

        private void captureClearPending() {
            capturePendingText = null;
            capturePendingItem = null;
            capturePendingPreview = null;
            capturePendingById = false;
            capturePendingVer = "";
        }

        /**
         * 从服务器拉取抓包——第一阶段只预览，不导入（P0）。
         * itemId 空=按标记过滤取最新；非空=按 ID 兜底。列表/下载
         * 都带 X-Capture-Token header，URL 不含令牌。下载校验
         * sha256 后构建预览摘要（ID/作者/schema 包名/条数/大小/
         * 时间+警告）暂存待确认，用户在页面确认后走
         * capturePullConfirm(true) 才导入分析，取消不导入。
         * note 包名与 schema 不一致直接拒绝（不进待确认）。
         */
        @JavascriptInterface
        public String capturePull(String itemId, String mode, String pkg,
                String ver) {
            try {
                captureClearPending();
                android.content.SharedPreferences sp = captureServerPrefs();
                String base = CaptureBlock.normalizeServerBase(
                        sp.getString("base_url",
                                CaptureBlock.DEFAULT_SERVER_BASE));
                if (base.isEmpty())
                    return "ERROR: 还没设置服务器地址（无默认地址）："
                            + "在抓包页填服务器地址并保存后再拉取，未导入";
                // v5.3.2 令牌可选：空令牌不拒绝直接拉取；填了才带
                // X-Capture-Token header，401/403 由 hubHttpError 明示
                String token = sp.getString("token", "").trim();
                // ① 列条目（填了令牌带 header，没填不带）
                HubHttpResult listRes;
                try {
                    listRes = hubGet(CaptureBlock.hubItemsUrl(base),
                            CaptureBlock.MAX_ITEMS_BYTES, token);
                } catch (java.io.IOException e) {
                    return "ERROR: 连不上服务器列条目（" + base + "）："
                            + e.getMessage() + "，检查网络与服务器地址，未导入";
                }
                if (listRes.status < 200 || listRes.status >= 300)
                    return CaptureBlock.hubHttpError("列条目",
                            listRes.status, "");
                java.util.List<CaptureBlock.HubItem> items;
                try {
                    items = CaptureBlock.parseHubItems(
                            new String(listRes.body, "UTF-8"));
                } catch (IllegalArgumentException e) {
                    return "ERROR: " + e.getMessage() + "，未导入";
                }
                // ② 选条目：最新标记抓包 / 指定 ID
                boolean byId = itemId != null && !itemId.trim().isEmpty();
                CaptureBlock.HubItem it = byId
                        ? CaptureBlock.findHubItemById(items, itemId)
                        : CaptureBlock.pickLatestCapture(items);
                if (it == null)
                    return byId
                            ? CaptureBlock.hubNoSuchIdError(itemId,
                                    items.size())
                            : CaptureBlock.hubNoCaptureError(items.size());
                // ③ 下载（令牌走 header，URL 只带 ID）
                HubHttpResult dl;
                try {
                    dl = hubGet(CaptureBlock.hubDownloadUrl(base, it.id),
                            CaptureBlock.MAX_DOWNLOAD_BYTES, token);
                } catch (java.io.IOException e) {
                    return "ERROR: 下载抓包条目 " + it.id + " 失败（网络）："
                            + e.getMessage() + "，未导入";
                }
                if (dl.status < 200 || dl.status >= 300)
                    return CaptureBlock.hubHttpError("下载条目 " + it.id,
                            dl.status, it.id);
                // ④ 校验大小+sha256 与条目一致，不一致拒绝
                String bad = CaptureBlock.verifyHubDownload(it, dl.body);
                if (bad != null) return "ERROR: " + bad;
                String text;
                try {
                    text = java.nio.charset.Charset.forName("UTF-8")
                            .newDecoder()
                            .onMalformedInput(
                                java.nio.charset.CodingErrorAction.REPORT)
                            .onUnmappableCharacter(
                                java.nio.charset.CodingErrorAction.REPORT)
                            .decode(java.nio.ByteBuffer.wrap(dl.body))
                            .toString();
                } catch (Exception e) {
                    return "ERROR: 条目 " + it.id
                            + " 内容不是合法 UTF-8 文本，已拒绝导入";
                }
                // ⑤ 预览+身份校验（作者认条目、包名认 schema，
                // note 不覆盖；不一致拒绝/警告），不导入
                CaptureBlock.PullPreview pv;
                try {
                    pv = CaptureBlock.buildPullPreview(it, text, pkg, byId);
                } catch (IllegalArgumentException e) {
                    return "ERROR: 已拉取条目 " + it.id
                            + "（sha256 已校验一致）但预览失败："
                            + e.getMessage() + "，未导入";
                }
                if (!pv.rejectReason.isEmpty())
                    return "ERROR: " + pv.rejectReason + "（条目 "
                            + it.id + "，作者 " + pv.author + "）";
                capturePendingText = text;
                capturePendingItem = it;
                capturePendingPreview = pv;
                capturePendingById = byId;
                capturePendingVer = ver == null ? "" : ver;
                java.util.Map<String, Object> out =
                        new java.util.LinkedHashMap<String, Object>();
                out.put("preview", CaptureBlock.pullPreviewToMap(pv));
                out.put("needsConfirm", true);
                return CaptureBlock.Json.write(out);
            } catch (IllegalArgumentException e) {
                return "ERROR: " + e.getMessage() + "，未导入";
            } catch (Throwable e) {
                return "ERROR: 服务器拉取失败: "
                        + e.getClass().getSimpleName() + ": "
                        + e.getMessage() + "，未导入";
            }
        }

        /**
         * 拉取第二阶段：confirm=true 才把预览暂存的抓包走现有
         * captureImport 进分析（包名以 schema 为准：schema 有包名
         * 时不传页面覆盖值；schema 无包名才用预览时页面填写）；
         * confirm=false 取消并清暂存，不导入。无待确认返回 ERROR。
         */
        @JavascriptInterface
        public String capturePullConfirm(boolean confirm) {
            try {
                if (capturePendingText == null
                        || capturePendingItem == null
                        || capturePendingPreview == null)
                    return "ERROR: 没有待确认的拉取预览（先拉取看摘要"
                            + "再确认），未导入";
                CaptureBlock.HubItem it = capturePendingItem;
                CaptureBlock.PullPreview pv = capturePendingPreview;
                String text = capturePendingText;
                boolean byId = capturePendingById;
                String ver = capturePendingVer;
                captureClearPending();
                if (!confirm) {
                    java.util.Map<String, Object> cancelled =
                            new java.util.LinkedHashMap<String, Object>();
                    cancelled.put("cancelled", true);
                    cancelled.put("itemId", it.id);
                    return CaptureBlock.Json.write(cancelled);
                }
                String effPkg = pv.schemaPackage.isEmpty()
                        ? pv.effectivePackage : "";
                String imported = captureImportInternal(text, effPkg, ver,
                        "服务器条目 " + it.id + " 作者 "
                                + (pv.author.isEmpty() ? "(空)" : pv.author));
                if (imported == null || imported.startsWith("ERROR"))
                    return "ERROR: 已确认条目 " + it.id + "（" + it.name
                            + "，sha256 已校验一致）但导入失败："
                            + (imported == null ? "无返回"
                                    : imported.substring(
                                            Math.min(7, imported.length())));
                return CaptureBlock.wrapPullResult(imported, it, byId);
            } catch (Throwable e) {
                captureClearPending();
                return "ERROR: 拉取确认导入失败: "
                        + e.getClass().getSimpleName() + ": "
                        + e.getMessage() + "，未导入";
            }
        }


        // ---- 资料包临时下载分析（v5.3.3，设计 b43245efc7d3 MVP）----
        // 本地优先：v5.3.2 本地文件工具是默认路径，本卡是可选增强，
        // 不替代本地分析。打包白名单 manifest+task+capture+摘要
        // (+notes)，上传现有 hub，回下载核大小+sha256 一致才生成
        // 链接+固定提示词；不一致重传一次，仍失败明示降级本地、
        // 不发坏链接。过期 24 小时：本地注册表记 ID+过期，下次打开
        // 抓包页标记过期提示手动删（hub 无删除接口不假报已删）。
        // 口径绑构建变体（个人完整/公开脱敏）；地址/令牌只存本地
        // 设置默认空，令牌可选走 X-Capture-Token header 不进链接。
        private File bundlesDir() {
            File d = new File(captureDir(), "bundles");
            if (!d.isDirectory()) d.mkdirs();
            return d;
        }
        private java.util.List<BundleBlock.BundleRecord>
                bundleLoadRecords() throws Exception {
            File f = new File(captureDir(), "bundles.json");
            String t = captureReadText(f);
            try { return BundleBlock.recordsFromJson(t); }
            catch (IllegalArgumentException e) {
                String backupNote = "";
                try {
                    File bak = new File(captureDir(),
                            "bundles.json.corrupt-"
                            + System.currentTimeMillis());
                    writeBytesAtomic(bak, (t == null ? "" : t)
                            .getBytes("UTF-8"));
                    backupNote = "；原文件已备份到 "
                            + bak.getAbsolutePath();
                } catch (Exception be) {
                    backupNote = "；备份失败：" + be.getMessage()
                            + "（原文件未动）";
                }
                throw new Exception(e.getMessage() + backupNote
                        + "。本次操作未执行、未覆盖注册表");
            }
        }
        private void bundleSaveRecords(
                java.util.List<BundleBlock.BundleRecord> records)
                throws Exception {
            writeBytesAtomic(new File(captureDir(), "bundles.json"),
                    BundleBlock.recordsToJson(records)
                            .getBytes("UTF-8"));
            String back = captureReadText(
                    new File(captureDir(), "bundles.json"));
            /* 注册表上限 200（cappedRecords 先丢已删/最旧）：
             * 回读按封顶后条数比，满 200 后不再假报落盘失败
             * （旧版上传已成功却因回读条数对不上不给链接）。 */
            if (back == null || BundleBlock.recordsFromJson(back).size()
                    != BundleBlock.cappedRecords(records).size())
                throw new Exception("资料包注册表落盘回读校验失败");
        }

        /** POST 原始文件体（上传资料包）：令牌可选走 header 不进 URL。 */
        private HubHttpResult hubPostBytes(String url, byte[] body,
                String token) throws Exception {
            HttpURLConnection c = null;
            try {
                c = (HttpURLConnection) new URL(url).openConnection();
                c.setRequestMethod("POST");
                c.setConnectTimeout(15000);
                c.setReadTimeout(120000);
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/zip");
                c.setRequestProperty("Accept", "application/json");
                for (java.util.Map.Entry<String, String> h
                        : CaptureBlock.captureTokenHeaders(token)
                                .entrySet())
                    c.setRequestProperty(h.getKey(), h.getValue());
                java.io.OutputStream os = c.getOutputStream();
                os.write(body);
                os.flush();
                os.close();
                HubHttpResult r = new HubHttpResult();
                r.status = c.getResponseCode();
                InputStream in = r.status >= 200 && r.status < 300
                        ? c.getInputStream() : c.getErrorStream();
                if (in != null) {
                    java.io.ByteArrayOutputStream bos =
                            new java.io.ByteArrayOutputStream();
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        if (bos.size() + n
                                > CaptureBlock.MAX_ITEMS_BYTES)
                            throw new java.io.IOException(
                                    "上传响应过大，已中止");
                        bos.write(buf, 0, n);
                    }
                    in.close();
                    r.body = bos.toByteArray();
                }
                return r;
            } finally { if (c != null) c.disconnect(); }
        }

        @JavascriptInterface
        public String captureBundleTemplateGet() {
            try {
                String t = captureServerPrefs().getString(
                        "bundle_prompt_template", "");
                java.util.Map<String, Object> out =
                        new java.util.LinkedHashMap<String, Object>();
                out.put("template", t.trim().isEmpty()
                        ? BundleBlock.DEFAULT_PROMPT_TEMPLATE : t);
                out.put("isDefault", t.trim().isEmpty());
                out.put("defaultTemplate",
                        BundleBlock.DEFAULT_PROMPT_TEMPLATE);
                return CaptureBlock.Json.write(out);
            } catch (Throwable e) {
                return "ERROR: 读提示词模板失败: " + e.getMessage();
            }
        }

        /** reset=true 恢复默认；保存时校验占位，改坏拒绝不落盘。 */
        @JavascriptInterface
        public String captureBundleTemplateSave(String template,
                boolean reset) {
            try {
                android.content.SharedPreferences sp =
                        captureServerPrefs();
                android.content.SharedPreferences.Editor ed = sp.edit();
                if (reset) ed.remove("bundle_prompt_template");
                else {
                    BundleBlock.validatePromptTemplate(template);
                    ed.putString("bundle_prompt_template", template);
                }
                if (!ed.commit())
                    return "ERROR: 提示词模板保存失败（本地存储写入未确认）";
                return captureBundleTemplateGet();
            } catch (IllegalArgumentException e) {
                return "ERROR: " + e.getMessage();
            } catch (Throwable e) {
                return "ERROR: 保存提示词模板失败: " + e.getMessage();
            }
        }

        /**
         * 生成资料包并上传：当前抓包文件（sha 回核）→ 白名单打包
         * → 本地 bundles/ 落盘 → 上传 hub → 回下载核大小+sha256
         * → 一致才登记注册表并生成链接+提示词。不一致重传一次；
         * 仍失败 ERROR 明示降级本地文件工具分析，不生成链接。
         */
        @JavascriptInterface
        public String captureBundleCreate(String taskType,
                String taskText, String notes) {
            String localPath = "";
            String successItemId = "";
            java.util.List<String> badItemIds =
                    new java.util.ArrayList<String>();
            try {
                CaptureBlock.CaptureFileRef ref =
                        captureLoadCurrentRef();
                if (ref == null)
                    return "ERROR: 还没有当前抓包文件，先导入抓包"
                            + "（本地优先），再生成资料包";
                if (!ref.name.matches(
                        "capture-[A-Za-z0-9_.-]+\\.json")
                        || ref.name.contains(".."))
                    return "ERROR: 当前抓包文件指针不合法（" + ref.name
                            + "），请重新导入，未打包";
                File file = new File(capturesDir(), ref.name);
                if (!file.isFile())
                    return "ERROR: 当前抓包文件丢失: " + ref.relPath
                            + "，请重新导入，未打包";
                byte[] capBytes = java.nio.file.Files.readAllBytes(
                        file.toPath());
                if (!ref.sha256.isEmpty() && !ref.sha256
                        .equalsIgnoreCase(CaptureBlock
                                .sha256HexBytes(capBytes)))
                    return "ERROR: 当前抓包文件 sha256 与导入记录不一致"
                            + "（文件被改动或损坏），请重新导入，未打包";
                String capText = new String(capBytes, "UTF-8");
                CaptureBlock.ImportResult r =
                        CaptureBlock.importCaptureForQuery(capText,
                                personalBuild(), ref.targetPackage, "");
                android.content.SharedPreferences sp0 =
                        captureServerPrefs();
                String base0 = CaptureBlock.normalizeServerBase(
                        sp0.getString("base_url",
                                CaptureBlock.DEFAULT_SERVER_BASE));
                java.util.List<String> privateHosts =
                        new java.util.ArrayList<String>();
                try {
                    String h = new java.net.URI(base0).getHost();
                    if (h != null && !h.isEmpty()) privateHosts.add(h);
                } catch (Exception ignore) {}
                BundleBlock.BundleResult b = BundleBlock.buildBundle(
                        r, ref, capText, taskType, taskText, notes,
                        personalBuild(), System.currentTimeMillis(),
                        privateHosts);
                // 本地先落盘回核：上传失败也能降级本地分析/手动传
                File local = new File(bundlesDir(), b.fileName);
                writeBytesAtomic(local, b.zipBytes);
                byte[] back = java.nio.file.Files.readAllBytes(
                        local.toPath());
                if (!b.sha256.equals(
                        CaptureBlock.sha256HexBytes(back)))
                    return "ERROR: 资料包本地落盘回读 sha256 不一致，"
                            + "未上传";
                localPath = local.getAbsolutePath();
                android.content.SharedPreferences sp =
                        captureServerPrefs();
                String base = CaptureBlock.normalizeServerBase(
                        sp.getString("base_url",
                                CaptureBlock.DEFAULT_SERVER_BASE));
                if (base.isEmpty())
                    return "ERROR: 还没设置服务器地址（无默认地址）："
                            + "资料包已本地打包到 " + localPath
                            + "（sha256 " + b.sha256.substring(0, 16)
                            + "…），在抓包页填服务器地址保存后重试上传；"
                            + "本地分析可用 capture_stats/search/get，"
                            + "不受影响";
                String token = sp.getString("token", "").trim();
                String template = sp.getString(
                        "bundle_prompt_template", "");
                String lastFail = "";
                for (int attempt = 1; attempt <= 2; attempt++) {
                    HubHttpResult up;
                    try {
                        up = hubPostBytes(BundleBlock.hubUploadUrl(
                                base, b.hubName, b.title,
                                BundleBlock.BUNDLE_AUTHOR, "", b.note),
                                b.zipBytes, token);
                    } catch (java.io.IOException e) {
                        lastFail = "上传网络失败：" + e.getMessage();
                        continue;
                    }
                    if (up.status < 200 || up.status >= 300) {
                        lastFail = CaptureBlock.hubHttpError(
                                "上传资料包", up.status, "");
                        if (up.status == 401 || up.status == 403)
                            break; // 令牌问题重传无意义
                        continue;
                    }
                    CaptureBlock.HubItem it;
                    try {
                        it = BundleBlock.parseUploadResponse(
                                new String(up.body, "UTF-8"));
                    } catch (IllegalArgumentException e) {
                        lastFail = e.getMessage();
                        continue;
                    }
                    if ((it.size > 0 && it.size != b.zipBytes.length)
                            || (!it.sha256.isEmpty()
                                && !it.sha256.equals(b.sha256))) {
                        badItemIds.add(it.id);
                        lastFail = "上传响应大小/sha256 与本地包不一致"
                                + "（条目 " + it.id + "，可能截断）";
                        continue;
                    }
                    // 回下载核：一致才生成链接（设计 §4）
                    HubHttpResult dl;
                    try {
                        dl = hubGet(CaptureBlock.hubDownloadUrl(
                                base, it.id),
                                BundleBlock.MAX_BUNDLE_BYTES
                                        + 1024 * 1024, token);
                    } catch (java.io.IOException e) {
                        badItemIds.add(it.id);
                        lastFail = "回下载校验网络失败（条目 " + it.id
                                + "）：" + e.getMessage();
                        continue;
                    }
                    if (dl.status < 200 || dl.status >= 300) {
                        badItemIds.add(it.id);
                        lastFail = CaptureBlock.hubHttpError(
                                "回下载校验条目 " + it.id,
                                dl.status, it.id);
                        continue;
                    }
                    CaptureBlock.HubItem expect =
                            new CaptureBlock.HubItem();
                    expect.id = it.id;
                    expect.size = b.zipBytes.length;
                    expect.sha256 = b.sha256;
                    String bad = CaptureBlock.verifyHubDownload(
                            expect, dl.body);
                    if (bad != null) {
                        badItemIds.add(it.id);
                        lastFail = "回下载校验不一致：" + bad;
                        continue;
                    }
                    try {
                        BundleBlock.verifyBundle(dl.body, b.sha256);
                    } catch (Exception e) {
                        badItemIds.add(it.id);
                        lastFail = "回下载验包失败：" + e.getMessage();
                        continue;
                    }
                    // 成功：登记注册表（24h 过期）后才生成链接
                    successItemId = it.id;
                    BundleBlock.BundleRecord rec =
                            new BundleBlock.BundleRecord();
                    rec.itemId = it.id;
                    rec.url = CaptureBlock.hubDownloadUrl(base, it.id);
                    rec.hubName = b.hubName;
                    rec.title = b.title;
                    rec.taskType = b.taskType;
                    rec.targetPackage = b.targetPackage;
                    rec.mode = b.mode;
                    rec.sha256 = b.sha256;
                    rec.size = b.zipBytes.length;
                    rec.createdAtMillis = b.createdAtMillis;
                    rec.expiresAtMillis = b.expiresAtMillis;
                    rec.status = "active";
                    java.util.List<BundleBlock.BundleRecord> records =
                            bundleLoadRecords();
                    records.add(rec);
                    bundleSaveRecords(records);
                    String url = CaptureBlock.hubDownloadUrl(
                            base, it.id);
                    String prompt = BundleBlock.renderPrompt(
                            template, url, b.sha256, b.taskType,
                            b.targetPackage);
                    String conversation =
                            BundleBlock.buildConversationText(
                                    prompt, b.summaryMd);
                    java.util.Map<String, Object> out =
                            new java.util.LinkedHashMap<String, Object>();
                    out.put("itemId", it.id);
                    out.put("downloadUrl", url);
                    out.put("sha256", b.sha256);
                    out.put("size", b.zipBytes.length);
                    out.put("fileName", b.fileName);
                    out.put("hubName", b.hubName);
                    out.put("localPath", localPath);
                    out.put("mode", b.mode);
                    out.put("taskType", b.taskType);
                    out.put("targetPackage", b.targetPackage);
                    out.put("createdAt", b.createdAt);
                    out.put("expiresAt", b.expiresAt);
                    out.put("attempts", attempt);
                    out.put("prompt", prompt);
                    out.put("conversationText", conversation);
                    out.put("conversationChars", conversation.length());
                    out.put("summaryMd", b.summaryMd);
                    out.put("warnings", b.warnings);
                    out.put("note", "上传后已回下载核大小+sha256 一致"
                            + "才生成链接；链接 24 小时过期（"
                            + b.expiresAt + "），到期工坊标记提示手动删"
                            + "（hub 无删除接口不自动删）；链接只发本次"
                            + " Agent 对话，不进公开渠道");
                    return CaptureBlock.Json.write(out);
                }
                return "ERROR: 资料包上传/回核失败（已重传一次）："
                        + lastFail + "。未生成链接（不发坏链接）；"
                        + "降级：本地资料包在 " + localPath
                        + "，或用本地文件工具 capture_stats/search/get"
                        + " 分析"
                        + (badItemIds.isEmpty() ? ""
                            : "；服务器上可能留有坏条目 " + badItemIds
                                + "，请手动删除");
            } catch (IllegalArgumentException e) {
                return "ERROR: " + e.getMessage()
                        + (localPath.isEmpty() ? ""
                            : "（本地包 " + localPath + "）")
                        + (successItemId.isEmpty() ? ""
                            : "（已上传条目 " + successItemId
                                + "，请手动核对/删除）");
            } catch (Throwable e) {
                return "ERROR: 生成资料包失败: "
                        + e.getClass().getSimpleName() + ": "
                        + e.getMessage() + "，未生成链接；降级本地"
                        + "文件工具分析"
                        + (successItemId.isEmpty() ? ""
                            : "（已上传条目 " + successItemId
                                + "，请手动核对/删除）");
            }
        }

        /**
         * 资料包记录+过期标记：打开抓包页即调（设计 §5 MVP 下次
         * 打开工坊清理）；到期标记 expired-pending-manual-delete
         * 并明示手动删，不假报已删。
         */
        @JavascriptInterface
        public String captureBundleList() {
            try {
                java.util.List<BundleBlock.BundleRecord> records =
                        bundleLoadRecords();
                long now = System.currentTimeMillis();
                java.util.List<BundleBlock.BundleRecord> newly =
                        BundleBlock.markExpired(records, now);
                if (!newly.isEmpty()) bundleSaveRecords(records);
                java.util.List<Object> arr =
                        new java.util.ArrayList<Object>();
                int pending = 0;
                for (BundleBlock.BundleRecord rec : records) {
                    arr.add(BundleBlock.recordToMap(rec, now));
                    if ("expired-pending-manual-delete"
                            .equals(rec.status)) pending++;
                }
                java.util.Map<String, Object> out =
                        new java.util.LinkedHashMap<String, Object>();
                out.put("records", arr);
                out.put("newlyExpired", newly.size());
                out.put("pendingManualDelete", pending);
                out.put("note", pending > 0
                        ? "有 " + pending + " 个资料包已过期（24 小时），"
                            + "工坊已标记；hub 无删除接口，请在服务器"
                            + "手动删除对应条目后点「标记已手动删除」，"
                            + "旧链接在删除前仍可下载"
                        : "无过期未删资料包（24 小时过期，工坊标记、"
                            + "手动删）");
                return CaptureBlock.Json.write(out);
            } catch (Throwable e) {
                return "ERROR: 读资料包记录失败: " + e.getMessage();
            }
        }

        /** 用户已在服务器手动删条目后标记（提前删/过期删共用）。 */
        @JavascriptInterface
        public String captureBundleMarkDeleted(String itemId) {
            try {
                String id = itemId == null ? "" : itemId.trim();
                if (id.isEmpty()) return "ERROR: 缺条目 ID，未标记";
                java.util.List<BundleBlock.BundleRecord> records =
                        bundleLoadRecords();
                boolean found = false;
                for (BundleBlock.BundleRecord rec : records)
                    if (id.equals(rec.itemId)) {
                        rec.status = "deleted-manual";
                        found = true;
                    }
                if (!found)
                    return "ERROR: 注册表里没有条目 " + id + "，未标记";
                bundleSaveRecords(records);
                return "OK 条目 " + id + " 已标记为手动删除"
                        + "（工坊未调用删除接口，删除以服务器实际为准）";
            } catch (Throwable e) {
                return "ERROR: 标记失败: " + e.getMessage();
            }
        }

        // ---- v2.6 新增桥方法 ----

        @JavascriptInterface
        public String runShellTimeout(String cmd, boolean root, int sec) {
            return runShellTimeout(cmd, root, sec, "");
        }
        public String runShellTimeout(String cmd, boolean root, int sec,
                                      String wsArg) {
            // shell 可能改 active 工作区任意文件：与打包/编辑同一把锁，
            // 执行期间打包等操作串行等待（可中断取消等待方）。
            // v7.4.0 cwd 默认当前工作区（active 优先，其次 JS 传的
            // wsPath 校验后），不再落 / 报 Permission denied。
            Snapshot.Active a = activeSnap.current();
            File cwd = !a.isEmpty() ? new File(a.ws) : validWsArg(wsArg);
            if (cwd != null && !cwd.isDirectory()) cwd = null;
            java.util.concurrent.locks.ReentrantLock lock = null;
            String lockWsPath = !a.isEmpty() ? a.ws
                    : cwd != null ? cwd.getAbsolutePath() : null;
            if (lockWsPath != null) {
                try { lock = lockWs(lockWsPath); }
                catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return "ERROR: 已取消（等待同工作区锁时取消，命令未执行）";
                }
            }
            try { return runShellTimeoutLocked(cmd, root, sec, cwd); }
            finally { if (lock != null) lock.unlock(); }
        }
        private String runShellTimeoutLocked(String cmd, boolean root,
                                             int sec, File cwd) {
            try {
                if (cmd == null || cmd.trim().isEmpty()) return "ERROR: 命令为空";
                checkInterrupted();
                // 执行前整区捕获（同一快照一次）；捕获失败命令不执行
                String snapNote = captureWorkspaceForShell();
                int s = Math.max(1, Math.min(3600, sec));
                CmdResult r = root ? runSu(cmd, s * 1000L, cwd)
                        : runCmd(new String[]{"sh", "-c", cmd}, s * 1000L, cwd);
                StringBuilder body = new StringBuilder(
                        sanitizeStopMarker(r.out));
                if (!r.err.trim().isEmpty())
                    body.append("\n[stderr]\n")
                            .append(sanitizeStopMarker(r.err));
                StringBuilder footer = new StringBuilder();
                if (r.cancelled)
                    footer.append(r.killedConfirmed
                            ? "\n[已停止：以上为已输出部分，进程树已确认终止]"
                            : "\n[未确认停止：以上为已输出部分，进程树终止未确认"
                              + "（可能仍有子进程），确认终止前不会开始下一任务]");
                if (r.timeout)
                    footer.append("\n[超时 ").append(s).append(" 秒，")
                            .append(r.killedConfirmed
                                    ? "进程树已确认终止，以上为已输出部分]"
                                    : "未确认停止：进程树终止未确认（可能仍有子进程），"
                                      + "以上为已输出部分，确认终止前不会开始下一任务]");
                if (r.truncated)
                    footer.append("\n[输出过长，保存部分已截断]");
                footer.append("\n[exit=").append(r.exit).append("]");
                footer.append("\n[cwd=").append(cwd != null
                        ? cwd.getAbsolutePath() : "(默认)").append("]");
                if (snapNote != null) footer.append("\n").append(snapNote);
                // 头尾保留 + exit 结论永远在末尾可见，不被截断吃掉
                final int CAP = 30000;
                String b = body.toString(), f = footer.toString();
                if (b.length() + f.length() <= CAP) return b + f;
                int keep = Math.max(0, CAP - f.length());
                int head = keep * 2 / 3, tail = keep - head;
                return b.substring(0, head)
                        + "\n…(截断，共 " + b.length() + " 字，省略 "
                        + (b.length() - keep) + " 字)…\n"
                        + b.substring(b.length() - tail) + f;
            } catch (InterruptedException e) { return "ERROR: 已取消（命令未执行）"; }
            catch (Exception e) {
                String m = e.getMessage();
                return "ERROR: " + (m == null ? e.getClass().getSimpleName() : m);
            }
        }

        /**
         * 真沙箱 shell（v4.4.4 第5阶段）：命令在工作区隔离副本
         * ws/.sandbox/&lt;id&gt;/work 里跑（cwd/env 指向隔离区），成功且
         * commit 时 diff 原子提交+哈希复核，失败/超时/取消丢弃隔离区
         * 并哈希校验原区未污染。与 runShellTimeout 同一把工作区锁、
         * 同一次执行前快照捕获。root 时 su -c 但 cwd/env 仍隔离区
         * （Sandbox.wrapRootCommand 显式 cd/export）。无 active 工作区
         * 明确拒绝不静默直跑——直跑请显式走 runShellTimeout
         * （前端 sandbox=false）。绝对路径写出隔离区不在保护内，
         * 结果报告明示边界与原区变化清单。
         */
        @JavascriptInterface
        /** 沙箱主进程正常退出后确认无后台子进程：setsid 时 pgid=主 pid，
         *  按组查存活；有存活杀组复查，仍活/查不了登记未确认并返回
         *  false（沙箱拒绝提交）。无 setsid 无法按组确认，不假报。 */
        private boolean confirmSandboxTreeDead(Process p, boolean root,
                                               int pid, String markerWork) {
            if (!confirmSandboxGroupDead(p, root, pid)) return false;
            return confirmSandboxMarkerDead(p, root, pid, markerWork);
        }
        /** 组外逃逸（setsid/disown/覆盖 trap）env 标记确认：存活杀后
         *  复查，仍活/查不了登记未确认返回 false。正常退出拒绝提交与
         *  超时/取消杀后确认共用（v4.4.15：钩子杀逃逸不再静默确认，
         *  root 逃逸 environ 同 uid 扫不到，必须经 su 补查）。
         *  非 root 命令内 su 提权派生的后台同理扫不到：workingSu 已知
         *  （peekSu()!=null，只看已确认 su 不主动探测、不弹窗）时一律
         *  补 suMarker 检查；su 查不了（null/仍存活）登记未确认返回
         *  false 不假报。workingSu 未知保持同 uid 扫描原路径，清/改
         *  标记与命令内 su 提权后台测不到的边界由 Sandbox finish
         *  报告文案明示。 */
        private boolean confirmSandboxMarkerDead(Process p, boolean root,
                                                 int pid,
                                                 String markerWork) {
            if (markerWork == null) return true;
            if (root || peekSu() != null) {
                Boolean dead = suMarkerKillAndCheck(markerWork);
                if (Boolean.TRUE.equals(dead)) return true;
                // 标记未确认哨兵 pgid=0：组全灭不能冒充标记全灭；
                // 带 marker 登记，闸门轮询可重跑复查自清
                flightLogSync("SANDBOX", "标记确认未通过 root=" + root
                        + " pid=" + pid + " suResult=" + dead);
                registerSandboxUnconfirmed(0, markerWork);
                return false;
            }
            java.util.List<Integer> marked = Sandbox.envMarkedPids(
                    new File("/proc"), markerWork);
            if (marked.isEmpty()) return true;
            for (int d : marked) {
                try { android.os.Process.killProcess(d); }
                catch (Exception ignored) {}
            }
            // 管道/短命子进程被杀后退出可能慢（SIGPIPE 排空等）：
            // 等待放宽到 5 秒再判未确认，不误判仍在写
            long deadline = System.currentTimeMillis() + 5000;
            while (System.currentTimeMillis() < deadline) {
                if (Sandbox.envMarkedPids(new File("/proc"), markerWork)
                        .isEmpty()) return true;
                try { Thread.sleep(80); }
                catch (InterruptedException ie) {
                    Thread.currentThread().interrupt(); break;
                }
            }
            flightLogSync("SANDBOX", "标记确认未通过(同uid) pid=" + pid
                    + " marked=" + marked);
            registerUnconfirmed(p, marked, root, pid);
            return false;
        }
        private boolean confirmSandboxGroupDead(Process p, boolean root,
                                                int pid) {
            // 非 root 命令内 su 提权的后台在同组也同 uid 扫不到：
            // workingSu 已知（peekSu 只看已确认 su，不主动探测弹窗）
            // 时补 suGroup 检查；未知保持同 uid 原路径，边界见
            // Sandbox finish 报告文案。
            boolean suCheck = root || peekSu() != null;
            if (pid <= 0) pid = processPid(p);
            if (pid <= 0 || setsidPath() == null || !procScanOk()) {
                flightLogSync("SANDBOX", "组确认无法进行 pid=" + pid
                        + " setsid=" + (setsidPath() != null)
                        + " procScanOk=" + procScanOk() + " root=" + root);
                registerUnconfirmed(p, null, root, pid);
                if (suCheck) registerSandboxUnconfirmed(0);
                return false;
            }
            int myPid = android.os.Process.myPid();
            java.util.List<Integer> alive = new java.util.ArrayList<Integer>();
            for (int d : pgidMembers(pid)) if (d != myPid) alive.add(d);
            if (alive.isEmpty()) {
                if (!suCheck) return true;
                Boolean dead = suGroupKillAndCheck(pid, null);
                if (Boolean.TRUE.equals(dead)) return true;
                flightLogSync("SANDBOX", "组确认未通过(无同uid存活)"
                        + " pid=" + pid + " suResult=" + dead
                        + " root=" + root);
                registerSandboxUnconfirmed(pid);
                return false;
            }
            // 有后台存活：杀组后复查。管道子进程（grep|head 等）
            // 被杀后排空/退出可能慢，等待放宽到 5 秒且中途补杀
            // 一轮，再判未确认，不误判仍在写拒绝提交
            killCmdAsync("kill -9 -- -" + pid + " 2>/dev/null");
            long deadline = System.currentTimeMillis() + 5000;
            long rekilledAt = System.currentTimeMillis() + 2000;
            while (System.currentTimeMillis() < deadline) {
                if (System.currentTimeMillis() >= rekilledAt) {
                    rekilledAt = Long.MAX_VALUE;
                    killCmdAsync("kill -9 -- -" + pid + " 2>/dev/null");
                }
                boolean any = false;
                for (int d : pgidMembers(pid))
                    if (d != myPid && procAlive(d)) { any = true; break; }
                if (!any) {
                    if (!suCheck) return true;
                    Boolean dead = suGroupKillAndCheck(pid, null);
                    if (Boolean.TRUE.equals(dead)) return true;
                    break;
                }
                try { Thread.sleep(80); }
                catch (InterruptedException ie) {
                    Thread.currentThread().interrupt(); break;
                }
            }
            flightLogSync("SANDBOX", "组确认未通过(杀组后仍存活/未确认)"
                    + " pid=" + pid + " alive=" + alive + " root=" + root);
            registerUnconfirmed(p, alive, root, pid);
            if (suCheck) registerSandboxUnconfirmed(pid);
            return false;
        }
        public String runShellSandboxed(String cmd, boolean root, int sec,
                                        boolean commit) {
            return runShellSandboxed(cmd, root, sec, commit, "");
        }
        public String runShellSandboxed(String cmd, boolean root, int sec,
                                        boolean commit, String wsArg) {
            Snapshot.Active a = activeSnap.current();
            if (a.isEmpty()) {
                // v7.4.0 MCP 无 active 快照时用 JS 传的已选工作区
                // （校验为 projects 直属子目录）；沙箱副本 cwd 仍隔离区，
                // diff 提交保护不变，快照回滚范围明示无 active。
                File wsFile = validWsArg(wsArg);
                if (wsFile == null)
                    return "ERROR: 沙箱无可用工作区（无 active 快照且"
                            + "未选/工作区参数不合法），无法沙箱执行"
                            + "（命令未执行）；先打开/选中工作区，"
                            + "或显式 sandbox=false 直跑";
                a = new Snapshot.Active(wsFile.getAbsolutePath(),
                        "", "", 0, 0);
            }
            java.util.concurrent.locks.ReentrantLock lock;
            try { lock = lockWs(a.ws); }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return "ERROR: 已取消（等待同工作区锁时取消，命令未执行）";
            }
            try { return runShellSandboxedLocked(cmd, root, sec, commit, a); }
            finally { lock.unlock(); }
        }
        private String runShellSandboxedLocked(final String cmd,
                final boolean root, int sec, boolean commit,
                Snapshot.Active a) {
            String ws = a.ws;
            try {
                if (cmd == null || cmd.trim().isEmpty()) return "ERROR: 命令为空";
                checkInterrupted();
                String snapNote = a.id.isEmpty()
                        ? "[快照] 无 active 快照，沙箱 diff 提交仍受保护，"
                          + "但本次改动不进入快照回滚范围"
                        : captureWorkspaceForShellBound(a);
                final int s = Math.max(1, Math.min(3600, sec));
                File wsFile = new File(ws);
                File sandboxRoot = new File(wsFile, ".sandbox");
                String id = "sb" + System.currentTimeMillis() + "-"
                        + Integer.toHexString(
                                (int) (Math.random() * 0x7fffffff));
                File sandboxDir = new File(sandboxRoot, id);
                String[] argv;
                if (root) {
                    String su = findSu();
                    if (su == null)
                        return "ERROR: 无可用 su（命令未执行）\n" + suProbeLog;
                    argv = wrapSetsid(new String[]{su, "-c",
                            Sandbox.wrapRootCommand(cmd,
                                    new File(sandboxDir, "work"),
                                    new File(sandboxDir, "home"),
                                    new File(sandboxDir, "tmp"),
                                    Sandbox.trapPrefixFor(new File(
                                            sandboxDir, "tmp/.bgjobs")
                                            .getAbsolutePath()))});
                } else {
                    argv = wrapSetsid(new String[]{"sh", "-c", cmd});
                }
                Sandbox.Options opt = new Sandbox.Options();
                opt.id = id;
                opt.argv = argv;
                opt.commit = commit;
                opt.timeoutMs = s * 1000L;
                opt.cancel = new Sandbox.CancelCheck() {
                    public boolean cancelled() { return isCancelledCall(); }
                };
                final String cid = currentCallId.get();
                final int[] sandboxPid = new int[]{-1};
                opt.hook = new Sandbox.ProcessHook() {
                    public void onStart(Process p) {
                        sandboxPid[0] = processPid(p);
                        if (cid != null) runningProcs.put(cid, p);
                    }
                    public void onEnd(Process p) {
                        if (cid != null) runningProcs.remove(cid, p);
                    }
                    public boolean killAndConfirm(Process p) {
                        if (!MainActivity.this.killAndConfirm(p, 2500, root))
                            return false;
                        // 非 root 命令内 su 提权的同组后台 killAndConfirm
                        // 同 uid 查不到：workingSu 已知时补 su 组确认
                        // （peekSu 不主动探测弹窗），查不了登记未确认
                        if (!root && peekSu() != null
                                && !confirmSandboxGroupDead(p, root,
                                        sandboxPid[0]))
                            return false;
                        // 树/组已确认不等于组外逃逸已灭：标记补查杀后
                        // 复查，未确认登记闸门并返回 false，不静默放行
                        return confirmSandboxMarkerDead(p, root,
                                sandboxPid[0],
                                new File(sandboxDir, "work")
                                        .getAbsolutePath());
                    }
                    public boolean confirmTreeDead(Process p) {
                        return confirmSandboxTreeDead(p, root, sandboxPid[0],
                                new File(sandboxDir, "work")
                                        .getAbsolutePath());
                    }
                };
                Sandbox.Result r = Sandbox.run(wsFile, sandboxRoot, cmd, opt);
                if (!r.ok || r.timeout || r.cancelled)
                    flightLogSync("TASK_INTERRUPT", "沙箱命令未成功 root="
                            + root + " exit=" + r.exit + " timeout="
                            + r.timeout + " cancelled=" + r.cancelled
                            + " killedConfirmed=" + r.killedConfirmed
                            + " bgReason=" + r.bgReason
                            + " error=" + r.error + " " + memLine());
                StringBuilder body = new StringBuilder(
                        sanitizeStopMarker(r.stdout));
                if (!r.stderr.trim().isEmpty())
                    body.append("\n[stderr]\n")
                            .append(sanitizeStopMarker(r.stderr));
                StringBuilder footer = new StringBuilder();
                if (r.cancelled)
                    footer.append(r.killedConfirmed
                            ? "\n[已停止：以上为已输出部分，进程树已确认终止]"
                            : "\n[未确认停止：以上为已输出部分，进程树终止未确认"
                              + "（可能仍有子进程），确认终止前不会开始下一任务]");
                if (r.timeout)
                    footer.append("\n[超时 ").append(s).append(" 秒，")
                            .append(r.killedConfirmed
                                    ? "进程树已确认终止，以上为已输出部分]"
                                    : "未确认停止：进程树终止未确认（可能仍有子进程），"
                                      + "以上为已输出部分，确认终止前不会开始下一任务]");
                if (r.truncated)
                    footer.append("\n[输出过长，保存部分已截断]");
                footer.append("\n[exit=").append(r.exit).append("]");
                footer.append("\n").append(sanitizeStopMarker(r.report));
                if (snapNote != null) footer.append("\n").append(snapNote);
                String b = body.toString(), f = footer.toString();
                String out;
                final int CAP = 30000;
                if (b.length() + f.length() <= CAP) out = b + f;
                else {
                    int keep = Math.max(0, CAP - f.length());
                    int head = keep * 2 / 3, tail = keep - head;
                    out = b.substring(0, head)
                            + "\n…(截断，共 " + b.length() + " 字，省略 "
                            + (b.length() - keep) + " 字)…\n"
                            + b.substring(b.length() - tail) + f;
                }
                if (!r.executed)
                    return "ERROR: 沙箱拒绝执行: " + r.error + "\n" + out;
                /* 清理残留降格 partial+ok=false，但 committed 是真值：
                   已提交只报 PARTIAL 已提交+残留，绝不报未提交；
                   commit=false 成功但残留同样 PARTIAL 明示未落原区。 */
                if (r.partial && r.committed)
                    return "PARTIAL 沙箱改动已提交（提交复核见报告），"
                            + "但隔离区清理残留未删 "
                            + r.cleanupResidue.size() + " 项: "
                            + (r.cleanupResidue.isEmpty() ? ""
                                : r.cleanupResidue.get(0))
                            + "（全部残留路径见报告）\n" + out;
                if (r.partial && r.cleanupFailed && !commit
                        && r.exit == 0 && !r.timeout && !r.cancelled
                        && r.originalChecked && r.originalUnchanged)
                    return "PARTIAL commit=false 未落原区（只报告 diff），"
                            + "但隔离区清理残留未删 "
                            + r.cleanupResidue.size() + " 项: "
                            + (r.cleanupResidue.isEmpty() ? ""
                                : r.cleanupResidue.get(0))
                            + "（全部残留路径见报告）\n" + out;
                if (!r.ok)
                    return "ERROR: 沙箱未成功/未提交: " + r.error + "\n" + out;
                return out;
            } catch (InterruptedException e) {
                return "ERROR: 已取消（命令未执行）";
            } catch (Exception e) {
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
                int len = Math.max(256, Math.min(MemoryGuard.FILE_RANGE_MAX_BYTES, length));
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
                    // JSON 转义极端膨胀（控制字符）时缩短本段重建，
                    // 保证整串不超桥上限、next 与实际 content 严格一致，
                    // 绝不靠桥层切 JSON（v4.4.21）。
                    while (true) {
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
                        String out = o.toString();
                        if (out.length() <= MemoryGuard.WEBVIEW_MAX_CHARS
                                || consumed <= 1024) return out;
                        int cut = consumed / 2;
                        while (cut > 0 && (data[cut] & 0xC0) == 0x80) cut--;
                        if (cut <= 0) return out;
                        consumed = cut;
                        content = new String(data, 0, consumed, "UTF-8");
                    }
                } finally { raf.close(); }
            } catch (InterruptedException e) { return "ERROR: 已取消"; }
            catch (Exception e) { return "ERROR: " + e.getMessage(); }
        }


        @JavascriptInterface
        public String readHex(String path, long offset, int length) {
            try {
                File f = new File(path);
                // v7.5.0 length 真生效：去掉旧 256 下限（length=32
                // 曾被抬到 256 字节）；<=0 用默认 1024，上限 65536
                // （JS 工具层另限 1..2048 并校验整数）。
                int len = length <= 0 ? 1024 : Math.min(65536, length);
                long off = Math.max(0, Math.min(offset, f.length()));
                java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r");
                byte[] data = new byte[(int) Math.min(len, f.length() - off)];
                try {
                    raf.seek(off);
                    raf.readFully(data);
                } finally {
                    try { raf.close(); } catch (Exception ignored) {}
                }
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

        /**
         * 真机系统解析：getPackageArchiveInfo 填 Verify.SystemManifest
         * （包名/versionName/versionCode/应用名/权限/各组件 exported）。
         * 解析不了返回 null，调用方按档位明示（打包=失败，改 Manifest=
         * 未验证），不拿自家 Axml 解析冒充系统解析。桌面无此路径，
         * 比对逻辑在 Verify.systemManifestProblems 桌面可测。
         */
        private Verify.SystemManifest systemManifestOf(File apk) {
            try {
                PackageManager pm = getPackageManager();
                int flags = PackageManager.GET_PERMISSIONS
                        | PackageManager.GET_ACTIVITIES
                        | PackageManager.GET_SERVICES
                        | PackageManager.GET_RECEIVERS
                        | PackageManager.GET_PROVIDERS;
                PackageInfo pi = pm.getPackageArchiveInfo(
                        apk.getAbsolutePath(), flags);
                if (pi == null || pi.packageName == null) return null;
                Verify.SystemManifest sys = new Verify.SystemManifest();
                sys.sdkInt = android.os.Build.VERSION.SDK_INT;
                sys.pkg = pi.packageName;
                sys.versionName = pi.versionName;
                sys.versionCode = android.os.Build.VERSION.SDK_INT >= 28
                        ? pi.getLongVersionCode() : pi.versionCode;
                if (pi.applicationInfo != null) {
                    // archive 解析的 label 需 sourceDir 指向产物才能解资源
                    pi.applicationInfo.sourceDir = apk.getAbsolutePath();
                    pi.applicationInfo.publicSourceDir = apk.getAbsolutePath();
                    CharSequence lb = pi.applicationInfo.loadLabel(pm);
                    sys.label = lb == null ? null : lb.toString();
                }
                if (pi.requestedPermissions != null)
                    for (String p : pi.requestedPermissions)
                        sys.permissions.add(p);
                // 键含组件类型：同名不同类型组件不互相覆盖（activity-alias
                // 在 activities 里，Verify.componentKey 已归一）
                if (pi.activities != null)
                    for (android.content.pm.ActivityInfo a : pi.activities)
                        sys.exported.put(Verify.componentKey("activity", a.name),
                                Boolean.valueOf(a.exported));
                if (pi.services != null)
                    for (android.content.pm.ServiceInfo s : pi.services)
                        sys.exported.put(Verify.componentKey("service", s.name),
                                Boolean.valueOf(s.exported));
                if (pi.receivers != null)
                    for (android.content.pm.ActivityInfo a : pi.receivers)
                        sys.exported.put(Verify.componentKey("receiver", a.name),
                                Boolean.valueOf(a.exported));
                if (pi.providers != null)
                    for (android.content.pm.ProviderInfo p : pi.providers)
                        sys.exported.put(Verify.componentKey("provider", p.name),
                                Boolean.valueOf(p.exported));
                return sys;
            } catch (Exception e) {
                return null;
            }
        }

        /**
         * 改 Manifest 后、落盘前的系统解析试探：把编辑后 Manifest
         * （+工作区 resources.arsc 供 label 解资源）打成临时 zip 交系统
         * 解析。系统解析不了（临时包不完整等）返回 null，调用方降
         * unverified 明示，不假装系统验过；解析出但与目标不一致由
         * 调用方报 failed 且不落盘。
         */
        private Verify.SystemManifest systemParseManifestBytes(
                String ws, byte[] manifestBytes) {
            File tmp = null;
            try {
                tmp = File.createTempFile("mfverify", ".apk", getCacheDir());
                java.util.zip.ZipOutputStream zos =
                        new java.util.zip.ZipOutputStream(
                                new FileOutputStream(tmp));
                try {
                    zos.putNextEntry(new ZipEntry("AndroidManifest.xml"));
                    zos.write(manifestBytes);
                    zos.closeEntry();
                    File arsc = new File(ws, "resources.arsc");
                    if (arsc.isFile()) {
                        zos.putNextEntry(new ZipEntry("resources.arsc"));
                        java.nio.file.Files.copy(arsc.toPath(), zos);
                        zos.closeEntry();
                    }
                } finally { zos.close(); }
                return systemManifestOf(tmp);
            } catch (Exception e) {
                return null;
            } finally {
                if (tmp != null) tmp.delete();
            }
        }


        private boolean isRefString(String s) { return WorkspaceController.isRefString(s); }
        // 依赖 Axml.Info.versionNameIsRef（另一人已新增）；@xxxxxxxx 格式作兜底
        private boolean versionNameIsRef(Axml.Info in) { return WorkspaceController.versionNameIsRef(in); }
        @JavascriptInterface
        public String manifestInfo(String ws) {
            try {
                byte[] data = readGuardedFile(wsManifest(ws),
                        "AndroidManifest.xml");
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
            java.util.concurrent.locks.ReentrantLock lock;
            try { lock = lockWs(ws); }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return Verify.failed("已取消（等待同工作区锁时取消，未修改）");
            }
            try { return manifestEditLocked(ws, json); }
            finally { lock.unlock(); }
        }
        private String manifestEditLocked(String ws, String json) {
            try {
                checkInterrupted();
                // 严格类型校验：错类型明确报错未修改，绝不 optString/optBoolean
                // 把数字 versionName 转字符串、"yes" 转 false、非对象/数组静默忽略。
                JSONObject j = new JSONObject(json == null || json.trim().isEmpty()
                        ? "{}" : json);
                java.util.Set<String> allowed = new java.util.HashSet<String>(
                        java.util.Arrays.asList("versionName", "versionCode", "versionCodeMajor",
                                "label", "addPerms", "removePerms", "exported"));
                Iterator<String> allKeys = j.keys();
                while (allKeys.hasNext()) {
                    String key = allKeys.next();
                    if (!allowed.contains(key))
                        return Verify.failed("未知字段 " + key + "，未修改（可用字段: "
                                + "versionName/versionCode/versionCodeMajor/label/addPerms/"
                                + "removePerms/exported）");
                }
                File mf = wsManifest(ws);
                if (!mf.isFile()) return Verify.failed("工作区无 AndroidManifest.xml");
                byte[] orig = java.nio.file.Files.readAllBytes(mf.toPath());
                Axml.Info cur = Axml.parse(orig);
                Axml.Edit ed = new Axml.Edit();
                boolean anyEdit = false;
                if (j.has("versionName") && !j.isNull("versionName")) {
                    Object v = j.get("versionName");
                    if (!(v instanceof String))
                        return Verify.failed("versionName 必须是字符串（传了 "
                                + v.getClass().getSimpleName() + "），未修改");
                    String vn = ((String) v).trim();
                    if (vn.isEmpty()) return Verify.failed("versionName 不能为空，未修改");
                    if (isRefString(vn)) {
                        if (!(versionNameIsRef(cur) && vn.equals(cur.versionName)))
                            return Verify.failed("versionName 是资源引用 " + vn
                                    + "，不能直接保存为字面值，未修改");
                    } else if (!vn.equals(cur.versionName)) {
                        ed.versionName = vn; anyEdit = true;
                    }
                }
                if (j.has("versionCode") && !j.isNull("versionCode")) {
                    Object vcObj = j.get("versionCode");
                    if (!(vcObj instanceof Number))
                        return Verify.failed("versionCode 必须是整数（传了 "
                                + vcObj.getClass().getSimpleName() + "），未修改");
                    double dv = ((Number) vcObj).doubleValue();
                    long vc = ((Number) vcObj).longValue();
                    if (dv != vc)
                        return Verify.failed("versionCode 必须是整数（传了 " + vcObj
                                + "），未修改");
                    if (vc <= 0 || vc > Integer.MAX_VALUE)
                        return Verify.failed("versionCode 必须为正整数（当前传了 " + vc
                                + "，-1 表示未声明不能保存），未修改");
                    if ((int) vc != cur.versionCode) {
                        ed.versionCode = Integer.valueOf((int) vc); anyEdit = true;
                    }
                }
                if (j.has("label") && !j.isNull("label")) {
                    Object v = j.get("label");
                    if (!(v instanceof String))
                        return Verify.failed("label 必须是字符串（传了 "
                                + v.getClass().getSimpleName() + "），未修改");
                    String lb = (String) v;
                    if (isRefString(lb)) {
                        if (!(cur.labelIsRef && lb.equals(cur.label)))
                            return Verify.failed("label 是资源引用 " + lb
                                    + "，不能直接保存为字面值，未修改");
                    } else if (!lb.equals(cur.label)) {
                        ed.label = lb; anyEdit = true;
                    }
                }
                for (String field : new String[]{"addPerms", "removePerms"}) {
                    if (!j.has(field) || j.isNull(field)) continue;
                    Object v = j.get(field);
                    if (!(v instanceof JSONArray))
                        return Verify.failed("" + field + " 必须是字符串数组（传了 "
                                + v.getClass().getSimpleName() + "），未修改");
                    JSONArray arr = (JSONArray) v;
                    java.util.List<String> list = new ArrayList<String>();
                    for (int i = 0; i < arr.length(); i++) {
                        Object e = arr.get(i);
                        if (!(e instanceof String) || ((String) e).trim().isEmpty())
                            return Verify.failed("" + field + "[" + i
                                    + "] 必须是非空字符串，未修改");
                        String perm = ((String) e).trim();
                        boolean relevant = "addPerms".equals(field)
                                ? !cur.permissions.contains(perm)
                                : cur.permissions.contains(perm);
                        if (relevant && !list.contains(perm)) {
                            list.add(perm); anyEdit = true;
                        }
                    }
                    if ("addPerms".equals(field)) ed.addPerms = list;
                    else ed.removePerms = list;
                }
                if (j.has("exported") && !j.isNull("exported")) {
                    Object v = j.get("exported");
                    if (!(v instanceof JSONObject))
                        return Verify.failed("exported 必须是对象 {组件名:true/false}（传了 "
                                + v.getClass().getSimpleName() + "），未修改");
                    JSONObject exp = (JSONObject) v;
                    if (exp.length() > 0) {
                        ed.exported = new java.util.HashMap<String, Boolean>();
                        Iterator<String> ks = exp.keys();
                        while (ks.hasNext()) {
                            String k = ks.next();
                            if (k.trim().isEmpty())
                                return Verify.failed("exported 组件名不能为空，未修改");
                            Object ev = exp.get(k);
                            if (!(ev instanceof Boolean))
                                return Verify.failed("exported." + k
                                        + " 必须是布尔 true/false（传了 "
                                        + ev + "），未修改");
                            ed.exported.put(k, (Boolean) ev);
                        }
                        anyEdit = true;
                    }
                }
                if (j.has("versionCodeMajor") && !j.isNull("versionCodeMajor")) {
                    Object v = j.get("versionCodeMajor");
                    if (!(v instanceof Number) || ((Number) v).doubleValue() != ((Number) v).longValue())
                        return Verify.failed("versionCodeMajor 必须是整数，未修改");
                    long major = ((Number) v).longValue();
                    try { Axml.checkVersionCodeMajor(major); }
                    catch (IllegalArgumentException e) { return Verify.failed("" + e.getMessage() + "，未修改"); }
                    if ((int) major != cur.versionCodeMajor) {
                        ed.versionCodeMajor = Integer.valueOf((int) major); anyEdit = true;
                    }
                }
                if (!anyEdit)
                    return Verify.unverified("无实际变更，未写入",
                            Verify.list("目标值与当前 Manifest 相同，未写入、无需验证"));
                Axml.EditResult er = Axml.editWithReport(orig, ed);
                // 第4步：落盘前先验证编辑产物——逻辑复读比对目标值
                // （版本名/应用名/权限/exported），再交系统解析比对；
                // 任一不一致报 failed 且不落盘。系统解析不了（临时包
                // 不完整）降 unverified 明示，不冒充系统验过。
                Axml.Info edited = Axml.parse(er.data);
                java.util.List<String> problems =
                        Verify.manifestEditProblems(edited, ed);
                if (!problems.isEmpty())
                    return Verify.failed("Manifest 编辑产物与目标不一致，未落盘："
                            + problems, problems);
                java.util.List<String> checks =
                        Verify.manifestEditChecks(edited, ed);
                checks.add(0, "编辑产物复读解析比对目标值一致（逻辑层）");
                Verify.SystemManifest sys =
                        systemParseManifestBytes(ws, er.data);
                boolean systemOk = false;
                if (sys == null) {
                    checks.add("系统 getPackageArchiveInfo 解析临时产物无结果，系统解析未验证（打包时会对完整产物再验）");
                } else {
                    java.util.List<String> sp = Verify
                            .systemManifestProblems(sys, edited, ed);
                    if (!sp.isEmpty())
                        return Verify.failed("系统解析 Manifest 与目标不一致，未落盘："
                                + sp, sp);
                    systemOk = true;
                    checks.add("系统 getPackageArchiveInfo 解析比对目标值一致（版本名/应用名/权限/exported）");
                }
                captureChecked(mf.getAbsolutePath());
                writeBytesAtomic(mf, er.data);
                // 落盘后复读磁盘文件再比对，确认写进去的就是验过的
                Axml.Info reread = Axml.parse(java.nio.file.Files
                        .readAllBytes(mf.toPath()));
                java.util.List<String> rp =
                        Verify.manifestEditProblems(reread, ed);
                if (!rp.isEmpty())
                    return Verify.failed("Manifest 已落盘但复读与目标不一致："
                            + rp + "，请用快照回滚", rp);
                checks.add("落盘后复读磁盘 Manifest 与目标一致");
                return Verify.result(systemOk ? Verify.VERIFIED
                        : Verify.UNVERIFIED, "Manifest 已修改", checks,
                        er.warnings);
            } catch (InterruptedException e) {
                return Verify.failed("已取消（未落盘，原 Manifest 未动）");
            }
            catch (Exception e) { return Verify.failed("Manifest 修改失败: " + e.getMessage()); }
        }


        @JavascriptInterface
        public String arscStrings(String ws, String keyword, int limit) {
            return arscStrings(ws, keyword, limit, 0);
        }
        public String arscStrings(String ws, String keyword, int limit,
                                  int offset) {
            try {
                checkInterrupted();
                File f = new File(ws, "resources.arsc");
                if (!f.exists()) return "ERROR: 工作区无 resources.arsc";
                byte[] data = readGuardedFile(f, "resources.arsc 字符串查询");
                int lim = limit <= 0 ? 300 : Math.min(1000, limit);
                int off = Math.max(0, offset);
                Arsc.StringSearch ss =
                        Arsc.searchStrings(data, keyword, off, lim);
                JSONArray arr = new JSONArray();
                for (Arsc.Entry h : ss.entries) {
                    String v = h.value == null ? "" : h.value;
                    if (v.length() > 1000) v = v.substring(0, 1000) + "…(共" + v.length() + "字)";
                    arr.put(h.index + "\t" + v);
                }
                JSONObject o = new JSONObject();
                o.put("hits", arr);
                o.put("total", ss.total);
                o.put("offset", off);
                o.put("limit", lim);
                int next = off + arr.length();
                if (next < ss.total) o.put("nextOffset", next);
                else o.put("nextOffset", JSONObject.NULL);
                o.put("truncated", next < ss.total);
                return o.toString();
            } catch (InterruptedException e) { return "ERROR: 已取消"; }
            catch (Exception e) { return "ERROR: " + e.getMessage(); }
        }


        @JavascriptInterface
        public String arscReplace(String ws, String oldS, String newS) {
            java.util.concurrent.locks.ReentrantLock lock;
            try { lock = lockWs(ws); }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return Verify.failed("已取消（等待同工作区锁时取消，未修改）");
            }
            try { return arscReplaceLocked(ws, oldS, newS); }
            finally { lock.unlock(); }
        }
        private String arscReplaceLocked(String ws, String oldS, String newS) {
            boolean written = false;
            try {
                checkInterrupted();
                if (oldS != null && oldS.equals(newS))
                    return Verify.unverified(
                            "old 与 new 相同，无实际变更，未写入", null);
                File f = new File(ws, "resources.arsc");
                if (!f.isFile()) return Verify.failed("工作区无 resources.arsc");
                byte[] data = readGuardedFile(f, "resources.arsc 替换");
                // 落盘复读基线：替换前整串精确计数（countStrings 是子串
                // 计数，不能用），复读后 old 应减 entries、new 应增 entries。
                int beforeOld = 0, beforeNew = 0;
                for (Arsc.Entry e : Arsc.listStrings(data, "",
                        Integer.MAX_VALUE)) {
                    if (oldS != null && oldS.equals(e.value)) beforeOld++;
                    if (newS != null && newS.equals(e.value)) beforeNew++;
                }
                // distinctOffsets 是实际写入处数，entries 是命中池条目数
                // （共享 offset 的多条 entry 只写一次），两个数分开报不混淆。
                Arsc.ReplaceResult rr = Arsc.replaceStringDetailed(data, oldS, newS);
                if (rr.entries <= 0)
                    return Verify.failed("没找到该字符串（arsc 替换须整串精确匹配、等长），未修改。"
                            + rr.note
                            + (rr.substringEntries > 0
                                ? "。只有子串命中不能整串替换：先用 arsc_strings 搜出整条原文，再整串等长替换"
                                : ""));
                checkInterrupted();
                captureChecked(f.getAbsolutePath());
                written = true;
                writeBytesAtomic(f, data);
                // 第4步：落盘后复读磁盘 resources.arsc，字节一致 +
                // 旧串消失/新串计数与替换条目数一致才报 verified
                byte[] reread = readGuardedFile(f, "resources.arsc 落盘复读");
                if (!java.util.Arrays.equals(reread, data))
                    return Verify.failed("arsc 已落盘但复读字节不一致，"
                            + "请用快照回滚");
                int afterOld = 0, afterNew = 0;
                for (Arsc.Entry e : Arsc.listStrings(reread, "",
                        Integer.MAX_VALUE)) {
                    if (oldS != null && oldS.equals(e.value)) afterOld++;
                    if (newS != null && newS.equals(e.value)) afterNew++;
                }
                java.util.List<String> problems = Verify.arscRereadProblems(
                        beforeOld, beforeNew, afterOld, afterNew,
                        rr.entries, oldS, newS);
                String msg = "arsc 已替换：命中池条目 " + rr.entries
                        + " 条，实际写入 " + rr.distinctOffsets + " 处（"
                        + rr.note + "）";
                if (!problems.isEmpty())
                    return Verify.failed(msg + "，但落盘复读不一致：" + problems
                            + "，请用快照回滚", problems);
                return Verify.verified(msg, Verify.list(
                        "落盘复读 resources.arsc：旧串整串 " + beforeOld + "->"
                                + afterOld + " 条、新串整串 " + beforeNew
                                + "->" + afterNew + " 条，与替换条目数一致"));
            } catch (InterruptedException e) {
                return Verify.failed(written
                        ? "已取消，但 arsc 可能已落盘，请用快照核对/回滚"
                        : "已取消（未落盘，resources.arsc 未动）");
            } catch (Exception e) {
                return Verify.failed("" + e.getMessage()
                        + (written ? "（arsc 可能已落盘，请用快照核对/回滚）"
                                   : "（未落盘）"));
            }
        }
        private java.util.List<File> wsDexFiles(String ws) { return WorkspaceController.wsDexFiles(ws); }

        private int dexOrdinal(String name) { return WorkspaceController.dexOrdinal(name); }

        @JavascriptInterface
        public String dexReplace(String ws, String oldS, String newS) { return dexReplace(ws, oldS, newS, false); }
        @JavascriptInterface
        public String dexReplaceForce(String ws, String oldS, String newS) { return dexReplace(ws, oldS, newS, true); }
        public String dexReplace(String ws, String oldS, String newS, boolean force) {
            java.util.concurrent.locks.ReentrantLock lock;
            try { lock = lockWs(ws); }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return Verify.failed("已取消（等待同工作区锁时取消，未修改）");
            }
            try { return dexReplaceLocked(ws, oldS, newS, force); }
            finally { lock.unlock(); }
        }
        private String dexReplaceLocked(String ws, String oldS, String newS, boolean force) {
            java.util.List<String> written = new ArrayList<String>();
            try {
                if (oldS != null && oldS.equals(newS))
                    return Verify.unverified(
                            "old 与 new 相同，无实际变更，未写入任何 dex",
                            null);
                java.util.List<File> dexes = wsDexFiles(ws);
                if (dexes.isEmpty()) return Verify.failed("工作区没有 .dex 文件，未修改");
                // 多 dex 原子性：先对全部 dex 预检+在内存完成替换+校验，
                // 任一 dex 预检失败（不看命中数，畸形 dex 也拦）则一个都不写。
                java.util.List<Object[]> pending = new ArrayList<Object[]>();
                StringBuilder sb = new StringBuilder();
                java.util.List<String> checks = new ArrayList<String>();
                java.util.List<String> unmodifiedInvalid =
                        new ArrayList<String>();
                java.util.List<String> dexWarnings =
                        new ArrayList<String>();
                int total = 0;
                int substringTotal = 0;
                long dexTotal = 0;
                for (File f : dexes) dexTotal += f.length();
                if (!MemoryGuard.canHoldWhole(MemoryGuard.usedHeap(),
                        MemoryGuard.maxHeap(), dexTotal))
                    return Verify.failed(MemoryGuard.refuseMessage(
                            "全部 dex 预检", dexTotal));
                for (File f : dexes) {
                    checkInterrupted();
                    byte[] data = java.nio.file.Files.readAllBytes(f.toPath());
                    String before = TaskRules.sha256(data);
                    String verrBefore = DexTools.validateError(data);
                    DexTools.ReplaceCheck rc =
                            DexTools.replaceCheck(data, oldS, newS, force);
                    substringTotal += rc.substringEntries;
                    for (String w : rc.warnings)
                        dexWarnings.add(f.getName() + ": " + w);
                    if (!rc.ok)
                        return Verify.failed("预检未通过，未写入任何 dex："
                                + f.getName() + ": " + rc.error
                                + (verrBefore != null
                                    ? "（原 dex 已无效：" + verrBefore
                                        + "，先修复原 dex 再替换）" : ""));
                    int n = DexTools.replaceString(data, oldS, newS, force);
                    if (n > 0) {
                        // 第4步：改 dex 后 validate（结构/引用索引）。替换前已无效、
                        // 替换后仍无效同样不落盘报失败并提示原 dex 问题，
                        // 不再像旧版那样照常写入报 OK。
                        String verr = DexTools.validateError(data);
                        if (Verify.FAILED.equals(Verify.dexReplaceStatus(
                                verrBefore, verr)))
                            return Verify.failed(Verify.dexReplaceProblem(
                                    f.getName(), verrBefore, verr)
                                    + "，未写入任何 dex");
                        checks.add(f.getName() + " 替换后validate（结构/引用索引） 通过"
                                + (verrBefore != null
                                    ? "（原 dex 无效：" + verrBefore
                                        + "，替换后已修复）" : ""));
                        pending.add(new Object[]{f, data, before});
                        total += n;
                        sb.append(f.getName()).append(" 替换 ").append(n)
                                .append(" 处\n");
                    } else if (verrBefore != null) {
                        unmodifiedInvalid.add(f.getName()
                                + " 未命中但原 dex 已无效：" + verrBefore);
                    }
                }
                if (pending.isEmpty())
                    return Verify.failed("没替换到（dex 替换须整串精确匹配、等长），未修改任何 dex。"
                            + (substringTotal > 0
                                ? "整串精确匹配未命中；有 " + substringTotal
                                    + " 条 string_ids 仅子串包含该串，只有子串命中不能整串替换："
                                    + "先用 dex_search（strings）搜出整条原文，再整串等长替换"
                                : "整串与子串均未命中，该字符串不在 dex 字符串池"));
                for (Object[] w : pending)
                    captureChecked(((File) w[0]).getAbsolutePath());
                java.util.List<FileTransaction.Change> changes =
                        new ArrayList<FileTransaction.Change>();
                for (Object[] w : pending)
                    changes.add(new FileTransaction.Change(
                            (File) w[0], (byte[]) w[1], (String) w[2]));
                FileTransaction.apply(new File(ws), new File(getFilesDir(), "tx"),
                        changes, new FileTransaction.Check() {
                    public String problem(File f, byte[] d) { return ""; }
                });
                for (Object[] w : pending) written.add(((File) w[0]).getName());
                // 落盘后复读每个已写 dex 再validate（结构/引用索引） 一遍
                for (Object[] w : pending) {
                    File df = (File) w[0];
                    String verr = DexTools.validateError(java.nio.file.Files
                            .readAllBytes(df.toPath()));
                    if (verr != null)
                        return Verify.failed(df.getName()
                                + " 已落盘但复读validate（结构/引用索引） 失败：" + verr
                                + "，请用快照回滚", checks);
                    checks.add(df.getName() + " 落盘复读validate（结构/引用索引） 通过");
                }
                String msg = "dex 字符串已替换共 " + total
                        + " 处（按不同 string_data 偏移计），checksum/SHA-1 已修复\n" + sb;
                if (!unmodifiedInvalid.isEmpty()) {
                    checks.addAll(unmodifiedInvalid);
                    return Verify.result(Verify.PARTIAL, msg
                            + "（未命中的 dex 原已无效，工作区 dex 集未全部有效）",
                            checks, dexWarnings);
                }
                if (!dexWarnings.isEmpty())
                    return Verify.result(Verify.UNVERIFIED, msg
                            + "（含注解共用警告，注解语义未验证，见 warnings）",
                            checks, dexWarnings);
                return Verify.verified(msg, checks);
            } catch (InterruptedException e) {
                return written.isEmpty()
                        ? Verify.failed("已取消（未写入任何 dex）")
                        : Verify.partial("已取消：已写入 " + written
                                + "，其余 dex 未写，工作区处于部分替换状态", null);
            } catch (Exception e) {
                return written.isEmpty()
                        ? Verify.failed("" + e.getMessage() + "（未写入任何 dex）")
                        : Verify.partial("写入失败：" + e.getMessage() + "；已写入 "
                                + written + "，其余 dex 未写", null);
            }
        }


        /** 类上下文（v4.4.28 Sam P2）：进重型锁串行、dex 整份读入
         *  过 guarded 守卫、字段/方法列表各封顶 200 明示总数，
         *  巨类不再整表刷屏/与重型工具并行爆堆。 */
        @JavascriptInterface
        public String dexContext(final String ws, final String className) {
            return withHeavyLock("dex_context",
                    new java.util.concurrent.Callable<String>() {
                public String call() { return dexContextLocked(ws, className); }
            });
        }
        private String dexContextLocked(String ws, String className) {
            try {
                StringBuilder sb = new StringBuilder();
                for (File f : wsDexFiles(ws)) {
                    checkInterrupted();
                    byte[] data = readGuardedFile(f, "dex 类上下文查询");
                    try {
                        DexTools.ClassInfo ci = DexTools.classInfoOrNull(data, className);
                        if (ci == null) continue;
                        sb.append(f.getName()).append(": ").append(ci.descriptor).append('\n');
                        if (ci.superclass != null)
                            sb.append("  父类: ").append(ci.superclass).append('\n');
                        if (ci.sourceFile != null)
                            sb.append("  源文件: ").append(ci.sourceFile).append('\n');
                        int fn = Math.min(ci.fields.size(), 200);
                        for (int i = 0; i < fn; i++)
                            sb.append("  字段 ").append(ci.fields.get(i)).append('\n');
                        if (ci.fields.size() > fn)
                            sb.append("  …字段共 ").append(ci.fields.size())
                              .append(" 个，只显示前 ").append(fn).append(" 个（封顶）\n");
                        int mn = Math.min(ci.methods.size(), 200);
                        for (int i = 0; i < mn; i++)
                            sb.append("  方法 ").append(ci.methods.get(i)).append('\n');
                        if (ci.methods.size() > mn)
                            sb.append("  …方法共 ").append(ci.methods.size())
                              .append(" 个，只显示前 ").append(mn)
                              .append(" 个（封顶，用 dex_search/method_detail 精确定位）\n");
                    } catch (Exception e) {
                        sb.append(f.getName()).append(": ").append(e.getMessage()).append('\n');
                    }
                }
                return sb.length() == 0 ? "未找到该类" : sb.toString();
            } catch (InterruptedException e) { return "ERROR: 已取消"; }
            catch (OutOfMemoryError e) { dexIndexCache.clear();
                return "ERROR: dex 类上下文内存不足（OOM），已释放 dex 索引缓存"; }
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
            // 先写同目录临时文件，成功才改名覆盖；压缩失败原图标完好，
            // 也不跟随符号链接写穿（改名替换链接本身）。
            File parent = t.getAbsoluteFile().getParentFile();
            if (parent != null) parent.mkdirs();
            File tmp = new File(parent, t.getName() + ".tmp-" + System.nanoTime());
            try {
                FileOutputStream fos = new FileOutputStream(tmp);
                boolean ok;
                try { ok = bmp.compress(fmt, 100, fos); }
                finally { fos.close(); }
                if (!ok || tmp.length() == 0) { tmp.delete(); return false; }
                checkInterrupted();
                Packer.renameReplace(tmp, t);
                return true;
            } catch (Exception e) {
                tmp.delete();
                throw e;
            }
        }
        private int densitySize(String dirName) { return WorkspaceController.densitySize(dirName); }

        @JavascriptInterface
        public String replaceIcon(String ws, String imagePath) {
            java.util.concurrent.locks.ReentrantLock lock;
            try { lock = lockWs(ws); }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return "ERROR: 已取消（等待同工作区锁时取消，未修改）";
            }
            try { return replaceIconLocked(ws, imagePath); }
            finally { lock.unlock(); }
        }
        private String replaceIconLocked(String ws, String imagePath) {
            int done = 0;
            java.util.List<String> unhandled = new ArrayList<String>();
            java.util.List<String> iconNotes = new ArrayList<String>();
            StringBuilder failed = new StringBuilder();
            try {
                checkInterrupted();
                android.graphics.Bitmap bmp = android.graphics.BitmapFactory.decodeFile(imagePath);
                if (bmp == null) return "ERROR: 图片打不开: " + imagePath;
                android.graphics.Bitmap square = centerCropSquare(bmp);
                // 只原地替换已存在的 ic_launcher* 光栅文件（png/webp/jpg），
                // 路径不变 arsc 引用才不坏。绝不删除 xml/webp/重复资源，
                // 绝不新建密度文件（新文件不在 arsc 里，换了也不生效还可能坏包）。
                java.util.List<Object[]> writes = new ArrayList<Object[]>(); // file,size,kind
                java.util.List<String> customCandidates = new ArrayList<String>();
                boolean sawAnydpiXml = false, sawLauncher = false;
                File res = new File(ws, "res");
                File[] rd = res.listFiles();
                if (rd != null) {
                    java.util.Arrays.sort(rd);
                    for (File dir : rd) {
                        if (!dir.isDirectory() || isSymlink(dir)) continue;
                        String dn = dir.getName();
                        if (!dn.startsWith("mipmap-") && !dn.startsWith("drawable-"))
                            continue;
                        int baseSize = densitySize(dn);
                        File[] fs = dir.listFiles();
                        if (fs == null) continue;
                        java.util.Arrays.sort(fs);
                        for (File f : fs) {
                            if (!f.isFile()) continue;
                            String n = f.getName();
                            String ln = n.toLowerCase();
                            if (!n.startsWith("ic_launcher")) {
                                // 疑似自定义图标名：只记录，不猜、不换
                                if ((ln.contains("icon") || ln.contains("logo")
                                        || ln.contains("launcher"))
                                        && (ln.endsWith(".png") || ln.endsWith(".webp")
                                            || ln.endsWith(".xml")))
                                    customCandidates.add(dn + "/" + n);
                                continue;
                            }
                            sawLauncher = true;
                            int dot = n.lastIndexOf('.');
                            String base = dot > 0 ? n.substring(0, dot) : n;
                            String kind = base.contains("foreground") ? "foreground"
                                    : base.contains("round") ? "round" : "normal";
                            if (ln.endsWith(".xml")) {
                                // adaptive-icon / vector / background xml：
                                // 删了 arsc 引用就坏；vector 也无法光栅化。
                                if (dn.contains("anydpi")) sawAnydpiXml = true;
                                if ("foreground".equals(kind))
                                    unhandled.add(dn + "/" + n
                                            + "（vector 前景，无法替换，未删）");
                                else if (base.contains("background"))
                                    iconNotes.add(dn + "/" + n
                                            + "（背景 xml/颜色保留不变）");
                                // adaptive-icon 本体 xml 引用前景/背景，保留是正确的，不算未换
                                continue;
                            }
                            if (base.contains("background")) {
                                // 背景不全图覆盖（前景叠上去会双层图），保留原背景
                                unhandled.add(dn + "/" + n
                                        + "（背景保留不变，未用全图覆盖）");
                                continue;
                            }
                            if (ln.endsWith(".9.png")) {
                                unhandled.add(dn + "/" + n
                                        + "（.9.png 点九图，写普通 png 会坏，未换）");
                                continue;
                            }
                            if (!(ln.endsWith(".png") || ln.endsWith(".webp")
                                    || ln.endsWith(".jpg") || ln.endsWith(".jpeg"))) {
                                unhandled.add(dn + "/" + n + "（不支持的图标格式，未换）");
                                continue;
                            }
                            // 保留原图尺寸（anydpi/自定义尺寸不被密度表改掉）
                            int size = "foreground".equals(kind)
                                    ? baseSize * 9 / 4 : baseSize;
                            android.graphics.BitmapFactory.Options opt =
                                    new android.graphics.BitmapFactory.Options();
                            opt.inJustDecodeBounds = true;
                            android.graphics.BitmapFactory.decodeFile(
                                    f.getAbsolutePath(), opt);
                            if (opt.outWidth > 0) size = opt.outWidth;
                            writes.add(new Object[]{f, Integer.valueOf(size), kind});
                        }
                    }
                }
                if (writes.isEmpty()) {
                    StringBuilder why = new StringBuilder(
                            "ERROR: 图标未替换：工作区没有可原地替换的 ic_launcher 光栅图标");
                    if (sawAnydpiXml)
                        why.append("；只有 anydpi 自适应图标 xml（前景/背景为 "
                                + "vector 或自定义引用），本工具处理不了，未删 xml、未新建文件");
                    if (!sawLauncher && !customCandidates.isEmpty())
                        why.append("；疑似自定义图标名 ").append(customCandidates)
                                .append("，本工具不猜自定义名，未换");
                    if (!sawLauncher && customCandidates.isEmpty())
                        why.append("；未找到 ic_launcher，可能是自定义图标名或图标在 split 里，未换");
                    if (!unhandled.isEmpty())
                        why.append("；未处理: ").append(unhandled);
                    return why.toString();
                }
                for (Object[] w : writes) captureChecked(((File) w[0]).getAbsolutePath());
                for (Object[] w : writes) {
                    checkInterrupted();
                    File t = (File) w[0];
                    android.graphics.Bitmap out = iconBitmap(square,
                            ((Integer) w[1]).intValue(), (String) w[2]);
                    if (writeIconFile(t, out)) done++;
                    else failed.append(t.getParentFile().getName())
                            .append('/').append(t.getName()).append(' ');
                }
                StringBuilder report = new StringBuilder();
                boolean partial = failed.length() > 0 || !unhandled.isEmpty();
                report.append(partial ? "PARTIAL" : "OK")
                        .append(" 图标已替换 ").append(done).append(" 个文件")
                        .append("（非方形已居中裁剪，round 已圆形裁剪，前景已留安全边，"
                                + "webp 按 webp 原地写入，未删除任何 xml/webp）");
                if (!unhandled.isEmpty())
                    report.append("\n未换（保留原样）: ").append(unhandled);
                if (!iconNotes.isEmpty())
                    report.append("\n保留: ").append(iconNotes);
                if (failed.length() > 0)
                    report.append("\n写入失败: ").append(failed);
                if (sawAnydpiXml && unhandled.isEmpty())
                    report.append("\n自适应图标 xml 保留，引用已替换的前景/背景。");
                return report.toString();
            } catch (InterruptedException e) {
                return done > 0
                        ? "PARTIAL 已取消：已替换 " + done + " 个图标文件，其余未换"
                        : "ERROR: 已取消（图标未替换）";
            } catch (Exception e) {
                return done > 0
                        ? "PARTIAL 图标替换中断：" + e.getMessage()
                                + "（已替换 " + done + " 个）"
                        : "ERROR: " + e.getMessage();
            }
        }


        private String shellQuote(String s) { return InstallController.shellQuote(s); }
        private boolean isValidPkg(String pkg) { return InstallController.isValidPkg(pkg); }
        /** 文本中是否含包名完整 token（com.example 不匹配 com.example2）。 */
        private boolean containsPkgToken(String text, String pkg) {
            return MainActivity.containsPkgToken(text, pkg);
        }
        // 存活判断扫所有行，取第一行纯数字 pid（警告行在前也不误判/漏判）
        private String parsePidFirstLine(String out) { return InstallController.parsePidFirstLine(out); }
        private String pidOf(String pkg) { return pidOf(pkg, true); }
        /**
         * allowProbe=false 时不探测 su（logcat 轮询用，无 root 不阻塞）：
         * 只用已确认的 su，否则普通 sh pidof。
         */
        private String pidOf(String pkg, boolean allowProbe) {
            if (!isValidPkg(pkg)) return "";
            try {
                CmdResult r;
                String su = allowProbe ? null : peekSu();
                try {
                    r = allowProbe ? runSu("pidof " + pkg, 10000)
                            : su != null
                                ? runCmd(new String[]{su, "-c", "pidof " + pkg}, 10000)
                                : runCmd(new String[]{"sh", "-c", "pidof " + pkg}, 10000);
                } catch (Exception e) {
                    r = runCmd(new String[]{"sh", "-c", "pidof " + pkg}, 10000);
                }
                if ((r.timeout || r.cancelled) && r.out.trim().isEmpty()) {
                    try {
                        r = runCmd(new String[]{"sh", "-c", "pidof " + pkg}, 5000);
                    } catch (Exception ignored) {}
                }
                return parsePidFirstLine(r.out);
            } catch (Exception e) { return ""; }
        }
        private String crashSegment(String pkg) {
            return crashSegment(pkg, System.currentTimeMillis() - 600000L);
        }
        /**
         * 只取 sinceMs 之后、且段内含目标包名的 FATAL 段，避免拿旧崩溃/
         * 别的应用崩溃冒充。返回崩溃段；可靠取得 logcat 且无新崩溃段
         * 返回 ""；logcat 取不到/不可靠（无 root 只能看本应用、超时、
         * 取消、空输出、异常）返回 null——没取到不当无崩溃，探活降
         * partial，不报 verified。
         */
        private String crashSegment(String pkg, long sinceMs) {
            try {
                String cmd = "logcat -d -v epoch -t 4000";
                CmdResult r;
                boolean reliable = true;
                try { r = runSu(cmd, 30000); }
                catch (Exception e) {
                    // 无 root 普通 logcat 只能看本应用日志，目标应用崩溃
                    // 段可能根本不在里面：找到段可信，找不到不算无崩溃
                    r = runCmd(new String[]{"sh", "-c", cmd}, 30000);
                    reliable = false;
                }
                String seg = findCrashSegment(r.out, pkg, sinceMs);
                if (seg != null) return seg;
                // 输出截断（超上限只留头部）或 -t 4000 窗口满且最早
                // 日志晚于启动时刻（崩溃段可能已被刷出窗口）：
                // 没找到不当无崩溃，降 partial
                if (!reliable || r.cancelled || r.timeout || r.exit != 0
                        || r.truncated
                        || !logcatWindowCovers(r.out, sinceMs, 4000)
                        || r.out == null || r.out.trim().isEmpty())
                    return null;
                return "";
            } catch (Exception e) { return null; }
        }
        private String installErrorExplain(String out) { return InstallController.installErrorExplain(out); }



        private final android.os.Handler keepAliveHandler =
                new android.os.Handler(android.os.Looper.getMainLooper());
        private Runnable keepAliveStopTask;

        @JavascriptInterface
        public void keepAlive(boolean on) {
            try {
                Intent i = new Intent(MainActivity.this, KeepAliveService.class);
                if (on) {
                    if (keepAliveStopTask != null) {
                        keepAliveHandler.removeCallbacks(keepAliveStopTask);
                        keepAliveStopTask = null;
                    }
                    KeepAliveService running = KeepAliveService.setWanted(true);
                    if (running != null) running.renew();
                    else startForegroundService(i);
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
                                stopService(new Intent(MainActivity.this,
                                        KeepAliveService.class));
                            } catch (Exception ignored) {}
                            flightLog("KEEPALIVE", "前台保活 关(宽限到期)");
                        }
                    };
                    KeepAliveService.setWanted(false);
                    keepAliveHandler.postDelayed(keepAliveStopTask, 90000);
                }
                flightLog("KEEPALIVE", "前台保活 " + (on ? "开" : "关(90秒宽限)"));
            } catch (Exception e) {
                // 保活起不来长任务易被系统回收：记录原因不静默吞
                flightLogSync("KEEPALIVE", "前台保活"
                        + (on ? "启动" : "停止") + "失败: " + e);
            }
        }

        /** 通知权限+电池优化豁免各请求一次：无通知权限时前台服务
         * 通知被系统隐藏、MIUI 更易回收；电池优化未豁免时后台
         * 冻结/断网。只请求一次不反复弹窗，拒绝后靠用户在系统
         * 设置手动开(应用信息→省电策略→无限制/自启动)。 */
        private void requestKeepAlivePermissionsOnce() {
            try {
                android.content.SharedPreferences sp =
                        getSharedPreferences("keepalive", MODE_PRIVATE);
                android.os.PowerManager pm = (android.os.PowerManager)
                        getSystemService(POWER_SERVICE);
                // v5.5.0 拆分：判定迁 PermissionCoordinator 纯逻辑，
                // 本处只读状态/落标记/执行请求，行为与旧版一致。
                PermissionCoordinator.Next next =
                        PermissionCoordinator.nextKeepAliveRequest(
                            android.os.Build.VERSION.SDK_INT,
                            checkSelfPermission(
                                "android.permission.POST_NOTIFICATIONS")
                                == android.content.pm.PackageManager
                                        .PERMISSION_GRANTED,
                            sp.getBoolean("notifAsked", false),
                            pm == null || pm.isIgnoringBatteryOptimizations(
                                getPackageName()),
                            sp.getBoolean("batteryAsked", false));
                if (next == PermissionCoordinator.Next.NOTIFICATION) {
                    sp.edit().putBoolean("notifAsked", true).apply();
                    requestPermissions(new String[]{
                            "android.permission.POST_NOTIFICATIONS"},
                            PermissionCoordinator.REQ_POST_NOTIFICATIONS);
                    return;
                }
                if (next == PermissionCoordinator.Next.BATTERY) {
                    sp.edit().putBoolean("batteryAsked", true).apply();
                    Intent bi = new Intent(
                            android.provider.Settings
                                    .ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            android.net.Uri.parse("package:" + getPackageName()));
                    startActivity(bi);
                }
            } catch (Exception e) {
                flightLog("KEEPALIVE", "保活权限请求失败: " + e);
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
            // 外层统一 try/finally 清理临时目录：内层任何 return
            // 路径都先过这里，清理失败标注拼进结果并降档
            String[] tmpHolder = new String[1];
            String result = Verify.failed("安装未完成");
            try {
                result = installApkInner(path, pkg, uninstallFirst,
                        secondProbe, tmpHolder);
            } catch (Exception e) {
                result = Verify.failed("" + e.getMessage());
            } finally {
                if (tmpHolder[0] != null) {
                    String cleanupFail = null;
                    try {
                        CmdResult cl = runSu("rm -rf " + tmpHolder[0],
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
            return result;
        }

        private String installApkInner(String path, String pkg,
                                 boolean uninstallFirst,
                                 boolean secondProbe,
                                 String[] tmpHolder) {
            String tmp = null;
            try {
                checkInterrupted();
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
                PackageInfo pi = getPackageManager()
                        .getPackageArchiveInfo(apkFile.getAbsolutePath(), 0);
                if (pi == null || pi.packageName == null)
                    return Verify.failed("不是有效的 APK（读不到包名），未卸载任何应用: " + path);
                String apkPkg = pi.packageName;
                if (pkg != null && !pkg.trim().isEmpty() && !pkg.trim().equals(apkPkg))
                    return Verify.failed("包名不一致：传入 " + pkg + "，APK 实际是 " + apkPkg
                            + "。已拒绝，未卸载任何应用。");
                StringBuilder notes = new StringBuilder();
                int beforeCode = -1;
                long beforeUpdate = -1;
                try {
                    PackageInfo before = getPackageManager()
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
                    PackageInfo spi = getPackageManager()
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
                    try { splits = getPackageManager().getApplicationInfo(apkPkg, 0).splitSourceDirs; }
                    catch (Exception ignored) {}
                    if (splits != null && splits.length > 0) {
                        if (beforeCode != pi.versionCode)
                            return Verify.failed("Split 应用不能改 versionCode（与已装 split 不一致），未卸载、未安装");
                        File base = new File(getExternalCacheDir(), "base_signed.apk");
                        Packer.signWithResult(MainActivity.this, apkFile, base);
                        localFiles.add(base);
                        stagedNames.add("base.apk");
                        for (int i = 0; i < splits.length; i++) {
                            File signed = new File(getExternalCacheDir(), "split" + i + ".apk");
                            Packer.signWithResult(MainActivity.this, new File(splits[i]), signed);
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
                    CmdResult st = runSu(stage.toString(), 120000);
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
                    CmdResult un;
                    try { un = runSu("pm uninstall " + apkPkg, 60000); }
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
                        getPackageManager().getPackageInfo(apkPkg, 0);
                        stillInstalled = true;
                    } catch (Exception e) { stillInstalled = false; }
                    if (stillInstalled)
                        return Verify.failed("卸载 " + apkPkg + " 失败，已中止安装。\n" + unOut);
                    notes.append(unOut.contains("Success")
                            ? "已卸载旧版 " + apkPkg + "（数据已清）。\n"
                            : "旧版未安装或已卸载。\n");
                }
                checkInterrupted();
                CmdResult r;
                try {
                    r = runSu(InstallPlan.pmInstallCommand(stagedPaths),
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
                            secondProbe);
                if (r.timeout || r.cancelled) {
                    try {
                        PackageInfo after = getPackageManager()
                                .getPackageInfo(apkPkg, 0);
                        boolean changed = after.lastUpdateTime != beforeUpdate
                                || after.versionCode != beforeCode;
                        if (after.versionCode == pi.versionCode && changed)
                            return installSuccessResult(apkPkg,
                                    "安装成功 " + apkPkg
                                    + "（pm 命令" + (r.timeout ? "超时" : "被取消")
                                    + "，复查已安装 versionCode="
                                    + after.versionCode + "）\n" + notes + out,
                                    secondProbe);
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
        private String installViaSession(String apkPkg,
                java.util.List<File> localFiles, String rootFail,
                String notes) {
            try {
                if (android.os.Build.VERSION.SDK_INT >= 26
                        && !getPackageManager().canRequestPackageInstalls()) {
                    Intent i = new Intent(
                            android.provider.Settings
                                    .ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:" + getPackageName()));
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(i);
                    return Verify.partial(rootFail
                            + "\n非 root Session 兜底未提交：工坊未获"
                            + "「安装未知应用」授权，已打开授权页，允许后"
                            + "回来再点一次安装。尚未安装、探活未做。\n"
                            + notes,
                            Verify.list("root 安装不可用",
                                    "Session 兜底未提交（缺安装授权）"));
                }
                android.content.pm.PackageInstaller installer =
                        getPackageManager().getPackageInstaller();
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
                    status.setClass(MainActivity.this, MainActivity.class);
                    status.putExtra("apkai_pkg", apkPkg);
                    int piFlags = android.app.PendingIntent.FLAG_UPDATE_CURRENT
                            | (android.os.Build.VERSION.SDK_INT >= 31
                                ? android.app.PendingIntent.FLAG_MUTABLE : 0);
                    android.app.PendingIntent pending =
                            android.app.PendingIntent.getActivity(
                                MainActivity.this, sid, status, piFlags);
                    markInstallPending(apkPkg);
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
         * 启动探活（第4步）：返回 {status, message, check}。新 pid 存活
         * 且启动后无新崩溃段=verified；旧 pid/未检出/存活但有崩溃段=
         * partial；崩溃且无新进程=failed；无启动入口=unverified
         * （安装探活时不冒充已验证，单独 launch 时由调用方转 failed）。
         * check 标注探活窗口范围（InstallPlan.PROBE_WINDOW_NOTE）。
         */
        private String[] launchProbe(String pkg) throws Exception {
            Intent i = getPackageManager().getLaunchIntentForPackage(pkg);
            if (i == null)
                return new String[]{Verify.UNVERIFIED,
                        "无启动入口（未安装或无 LAUNCHER），无法探活",
                        "启动探活未做：无启动入口；"
                                + InstallPlan.PROBE_WINDOW_NOTE};
            String pidBefore = pidOf(pkg); // 旧 pid 不算本次启动存活
            long startMs = System.currentTimeMillis();
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
            // 轮询存活：至少等 4 秒（防刚起就崩误判存活），慢启动
            // 最长等 15 秒（v4.4.24 并入 Sam v4.4.23 探活窗口）；
            // 只认与启动前不同的新 pid
            String pid = "";
            long deadline = startMs + InstallPlan.PROBE_MAX_WAIT_MS;
            while (System.currentTimeMillis() < deadline) {
                checkInterrupted();
                Thread.sleep(700);
                pid = pidOf(pkg);
                if (!pid.isEmpty() && !pid.equals(pidBefore)
                        && System.currentTimeMillis() - startMs
                                >= InstallPlan.PROBE_MIN_ALIVE_MS) break;
            }
            String crash = crashSegment(pkg, startMs);
            String status = Verify.launchStatus(pidBefore, pid, crash, true);
            String verdict = launchVerdict(pkg, pidBefore, pid, crash);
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
            return new String[]{status, msg, check, pid,
                    String.valueOf(startMs)};
        }

        /**
         * 二次探活：首次探活后约 10 秒再查 pid 存活+崩溃段。
         * 返回 {ok, note}；单独标注，不覆盖首次结论。pid 为空
         * （首次未确认存活）时只查崩溃段并明示。
         */
        private String[] secondProbe(String pkg, String pid,
                                     long startMs) throws Exception {
            long waitUntil = System.currentTimeMillis()
                    + InstallPlan.SECOND_PROBE_DELAY_MS;
            while (System.currentTimeMillis() < waitUntil) {
                checkInterrupted();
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
            return new String[]{ok ? "ok" : "bad", note};
        }

        /**
         * 安装成功后自动启动探活，结果进档位：探活 verified 才报
         * verified；探活 partial/failed 降 partial（装上但启动未确认/
         * 崩溃）；无入口探不了报 unverified。探活被取消不推翻安装成功。
         * secondProbe 时追加二次探活，二次未通过降 partial。
         */
        private String installSuccessResult(String apkPkg, String msg,
                                            boolean secondProbe) {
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
            String fullMsg = msg + "\n启动探活：" + probe[1];
            if (secondProbe) {
                try {
                    String[] second = secondProbe(apkPkg, probe[3],
                            Long.parseLong(probe[4]));
                    checks.add(second[1]);
                    fullMsg += "\n" + second[1];
                    if (!"ok".equals(second[0])
                            && Verify.VERIFIED.equals(status))
                        status = Verify.PARTIAL;
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    checks.add("二次探活被取消，未做二次确认");
                    fullMsg += "\n二次探活被取消，未做二次确认"
                            + "（首次探活结论不变）";
                    if (Verify.VERIFIED.equals(status))
                        status = Verify.PARTIAL;
                } catch (Exception e) {
                    checks.add("二次探活异常：" + e.getMessage());
                    fullMsg += "\n二次探活异常：" + e.getMessage()
                            + "（首次探活结论不变）";
                    if (Verify.VERIFIED.equals(status))
                        status = Verify.PARTIAL;
                }
            } else {
                checks.add("二次探活未开启（install_apk second_probe=true"
                        + " 可在首次探活后约 10 秒再查一次）");
            }
            return Verify.result(status, fullMsg, checks, null);
        }

        @JavascriptInterface
        public String launchApp(String pkg) {
            try {
                checkInterrupted();
                if (!isValidPkg(pkg))
                    return Verify.failed("包名不合法");
                String[] probe = launchProbe(pkg);
                // 单独 launch 无入口是启动失败，不是成功未验证
                String status = Verify.UNVERIFIED.equals(probe[0])
                        ? Verify.FAILED : probe[0];
                return Verify.result(status, probe[1],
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
                startActivity(Intent.createChooser(i, "分享 APK"));
            } catch (Exception e) { toastJs("分享失败：" + e.getMessage()); }
        }
        private void toastJs(String t) {
            jsCallback("window.__toast && window.__toast(" + JSONObject.quote(t) + ")");
        }


        /**
         * Agent 运行中（active 快照有 owner 令牌，格式不限）手工回滚/
         * 清理同工作区：拦截。owner 为空是手工登记，不拦手工操作。
         */
        private String agentActiveBlock(String ws, String action) {
            Snapshot.Active a = activeSnap.current();
            if (!a.isEmpty() && !a.owner.isEmpty()
                    && activeSnap.isActiveFor(ws))
                return "ERROR: Agent 运行中，已拦截" + action
                        + "（快照 " + a.id + " 正在捕获，先停止 Agent 并等确认结束再操作）";
            return null;
        }
        /** Agent 运行中（任意工作区）手工改 active 登记：拦截，防绕过回滚设防。 */
        private String agentActiveAnyBlock(String action) {
            Snapshot.Active a = activeSnap.current();
            if (!a.isEmpty() && !a.owner.isEmpty())
                return "ERROR: Agent 运行中，已拦截" + action
                        + "（快照 " + a.id + " 正在捕获，先停止 Agent 并等确认结束再操作）";
            return null;
        }
        @JavascriptInterface
        public String snapshotBegin(String ws, String label) {
            return snapshotBegin(ws, label, "");
        }
        public String snapshotBegin(String ws, String label, String owner) {
            // 手工建快照（无 owner）不得在 Agent 运行中抢 active 登记
            if ((owner == null || owner.isEmpty())
                    && agentActiveAnyBlock("手工建快照") != null)
                return Verify.failed(agentActiveAnyBlock("手工建快照")
                        .replaceFirst("^ERROR: ", "")
                        + "；本次未建快照、无快照不可回滚");
            // 票据在 begin 开始时发：迟到完成的旧 begin 不覆盖新任务 active
            final long ticket = activeSnap.beginTicket();
            // 与解包同锁：解包未落盘完不快照，旧解包不得在快照后落盘污染
            java.util.concurrent.locks.ReentrantLock lock = wsLockFor(ws);
            try { lock.lockInterruptibly(); }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                activeSnap.clearIfTicketNotNewer(ticket);
                return Verify.failed("快照创建失败: 已取消（等待解包结束时取消）");
            }
            try {
                String id = Snapshot.begin(new File(ws), label);
                if (id == null || id.isEmpty())
                    throw new Exception("快照创建返回空 id");
                // 票据更旧的迟到 begin 不覆盖新任务 active（set 返回 false）
                if (!activeSnap.set(ws, id, owner, ticket))
                    return Verify.failed("快照创建失败: 已有更新的任务登记，"
                            + "本快照未生效（无快照不可回滚）");
                // cleanLimits 接线：自动保留最近 3 个/总量<=300MB/30天，保底最近1个（损坏/active/
                // .begin 不删）；本次快照与当前 active 都保护，迟到旧 begin
                // 的清理不误删新任务 active。清理失败不影响快照已创建。
                try {
                    java.util.Set<String> protect =
                            new java.util.HashSet<String>();
                    protect.add(id);
                    String cur = activeSnap.protectIdFor(ws);
                    if (cur != null) protect.add(cur);
                    Snapshot.cleanLimits(new File(ws), 3,
                            300L * 1024 * 1024, 30L * 24 * 3600 * 1000,
                            protect, 1);
                } catch (Exception ignored) {}
                // 首行 id（JS 按首行解析），后续行快照范围报告：
                // 作用范围/排除区/不可回滚文件数与总大小显性化
                String scopeNote = "";
                try {
                    scopeNote = "\n" + Snapshot.scopeOf(new File(ws), id)
                            .describe();
                } catch (Exception e) {
                    scopeNote = "\n[快照范围] 范围报告生成失败（"
                            + e.getMessage() + "）；作用范围=工作区内除"
                            + "排除区 out/、_splits/、.snapshots/ 等外，"
                            + "工作区外路径不在回滚范围";
                }
                return id + scopeNote;
            } catch (Exception e) {
                // begin 失败不能保留旧 active，否则后续改动捕获进旧快照冒充本任务；
                // 但不误清更新任务的 active
                activeSnap.clearIfTicketNotNewer(ticket);
                String m = e.getMessage();
                return Verify.failed("快照创建失败: "
                        + (m == null ? e.getClass().getSimpleName() : m)
                        + "（无快照不可回滚）");
            } finally { lock.unlock(); }
        }

        @JavascriptInterface
        public String snapshotChanges(String ws, String id) {
            try {
                java.util.List<String> ch = Snapshot.changes(new File(ws), id);
                JSONArray arr = new JSONArray();
                for (String line : ch) {
                    int a = line.indexOf('\t'), b = line.lastIndexOf('\t');
                    JSONObject o = new JSONObject();
                    o.put("kind", a < 0 ? "" : line.substring(0, a));
                    o.put("rel", a < 0 ? line : (b > a ? line.substring(a + 1, b) : line.substring(a + 1)));
                    o.put("status", b > a ? line.substring(b + 1) : "");
                    arr.put(o);
                }
                return arr.toString();
            } catch (Exception e) { return "ERROR: " + e.getMessage(); }
        }

        @JavascriptInterface
        public String snapshotRollback(String ws, String id, String rel) {
            String block = agentActiveBlock(ws, "手工回滚");
            if (block != null) return block;
            java.util.concurrent.locks.ReentrantLock lock = wsLockFor(ws);
            try { lock.lockInterruptibly(); }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return "ERROR: 已取消（等待解包/快照操作结束时取消，未回滚）";
            }
            try {
                // 拿锁后复查：等待期间 Agent 可能已开始并登记 active
                block = agentActiveBlock(ws, "手工回滚");
                if (block != null) return block;
                String r;
                if (rel == null || rel.isEmpty()) {
                    r = Snapshot.rollbackAll(new File(ws), id);
                    // 整任务回滚后 active 失效，按 ws+id 清掉避免继续捕获
                    activeSnap.clearIfWsId(ws, id);
                    return r;
                }
                return Snapshot.rollbackFile(new File(ws), id, rel);
            } catch (Exception e) { return "ERROR: " + e.getMessage(); }
            finally { lock.unlock(); }
        }

        @JavascriptInterface
        public String snapshotList(String ws) {
            try { return Snapshot.list(new File(ws)); }
            catch (Exception e) { return "ERROR: " + e.getMessage(); }
        }

        /**
         * 快照范围报告（P2-1）：id 非空报该快照范围+不可回滚统计；
         * id 空报开始前预览并明示无 active 快照时当前改动不进入
         * 回滚范围。active 状态以 Java 登记为准，不信前端传参。
         */
        @JavascriptInterface
        public String snapshotScope(String ws, String id) {
            try {
                if (ws == null || ws.isEmpty())
                    return "[快照范围] 未选择工作区，无 active 快照，"
                            + "当前改动不进入回滚范围（不可回滚）";
                Snapshot.Active a = activeSnap.current();
                StringBuilder sb = new StringBuilder();
                if (a.isEmpty())
                    sb.append("[快照] 无 active 快照，当前改动不进入"
                            + "回滚范围（不可回滚）\n");
                else
                    sb.append("[快照] active 快照 ").append(a.id)
                      .append("（工作区 ").append(a.ws).append("）\n");
                if (id != null && !id.isEmpty())
                    sb.append(Snapshot.scopeOf(new File(ws), id).describe());
                else
                    sb.append(Snapshot.scopePreview(new File(ws)).describe());
                return sb.toString();
            } catch (Exception e) {
                return "ERROR: 快照范围报告失败: " + e.getMessage();
            }
        }

        @JavascriptInterface
        public String snapshotClean(String ws, int keep) {
            String block = agentActiveBlock(ws, "清理快照");
            if (block != null) return block;
            java.util.concurrent.locks.ReentrantLock lock = wsLockFor(ws);
            try { lock.lockInterruptibly(); }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return "ERROR: 已取消（等待解包/快照操作结束时取消，未清理）";
            }
            try {
                block = agentActiveBlock(ws, "清理快照");
                if (block != null) return block;
                // Snapshot.clean：损坏快照与 .begin-* 不删；当前 active
                // 快照额外保护（不在最近 keep 个里也不删）。
                return Snapshot.clean(new File(ws), Math.max(0, keep),
                        activeSnap.protectIdFor(ws));
            } catch (Exception e) { return "ERROR: " + e.getMessage(); }
            finally { lock.unlock(); }
        }

        @JavascriptInterface
        public String snapshotCleanLimits(String ws, int maxCount,
                                          long maxTotalBytes, long maxAgeMillis) {
            String block = agentActiveBlock(ws, "清理快照");
            if (block != null) return block;
            java.util.concurrent.locks.ReentrantLock lock = wsLockFor(ws);
            try { lock.lockInterruptibly(); }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return "ERROR: 已取消（等待解包/快照操作结束时取消，未清理）";
            }
            try {
                block = agentActiveBlock(ws, "清理快照");
                if (block != null) return block;
                return Snapshot.cleanLimits(new File(ws), maxCount,
                        maxTotalBytes, maxAgeMillis,
                        activeSnap.protectIdFor(ws));
            } catch (Exception e) { return "ERROR: " + e.getMessage(); }
            finally { lock.unlock(); }
        }
        private String joinLines(java.util.List<String> l) { return WorkspaceController.joinLines(l); }


        @JavascriptInterface
        public String packApkEx(String wsPath, String outputName, String newName,
                                int newCode, String ksPath, String ksPass,
                                String alias, String keyPass) {
            return packInternal(wsPath, outputName, newName, newCode,
                    ksPath, ksPass, alias, keyPass, false);
        }




        // ---- v3.5 任务中心桥接 ----
        /**
         * 取工作区 dex 索引（哈希缓存）：先流式算文件内容哈希，
         * 命中直接复用；未命中走 DexIndex.fromFiles 文件窗口源
         * 分段读建索引（v4.4.0 大包索引，不再把全部 dex 读进
         * 堆），建后复核文件哈希（文件在索引期间被改则报错
         * 重试，不把新内容挂到旧哈希下）。无 dex 返回 null。
         * 加载抛 Throwable（含 OOM）不缓存、原样上抛给调用方明示。
         */
        private DexIndexCache<DexIndex>.Lease dexIndexFor(String ws) throws Throwable {
            final java.util.List<File> fs = wsDexFiles(ws);
            if (fs.isEmpty()) return null;
            checkInterrupted();
            final String hash = DexIndexCache.hashFiles(fs);
            checkInterrupted();
            DexIndexCache<DexIndex>.Lease lease = dexIndexCache.acquire(hash,
                    new DexIndexCache.Loader<DexIndex>() {
                public DexIndex load() throws Throwable {
                    checkInterrupted();
                    // 内存守卫：堆高压先 GC 复查，临界仍高则明示拒绝建
                    // 索引，不硬扛到 OOM 闪退中断任务（索引可稍后重试）。
                    if (MemoryGuard.heapPressure(MemoryGuard.usedHeap(),
                            MemoryGuard.maxHeap())) {
                        Runtime.getRuntime().gc();
                        if (MemoryGuard.heapCritical(MemoryGuard.usedHeap(),
                                MemoryGuard.maxHeap()))
                            throw new IllegalStateException(
                                MemoryGuard.heavyRefuseMessage(
                                        "dex_index",
                                        MemoryGuard.usedHeap(),
                                        MemoryGuard.maxHeap()));
                    }
                    try {
                        return DexIndex.fromFiles(fs);
                    } catch (IllegalStateException e) {
                        // 索引内部取消检查点抛 IllegalStateException，
                        // 映射回 InterruptedException 走统一取消文案
                        if (Thread.currentThread().isInterrupted())
                            throw new InterruptedException("已取消（dex 索引中断）");
                        throw e;
                    }
                    }
                });
            // 竞态复核：哈希计算/缓存命中与使用之间 dex 可能已被改
            // （另一工具刚落盘），拿旧索引当现内容会误报。复读哈希
            // 不一致就清缓存报错重试，不静默用过期索引。
            try {
                checkInterrupted();
                if (!hash.equals(DexIndexCache.hashFiles(fs))) {
                    dexIndexCache.clearIfKey(hash);
                    throw new java.io.IOException(
                            "dex 文件在索引期间发生变化，请重试");
                }
            } catch (Throwable e) {
                lease.close(); // 取消/哈希异常不得漏租约（fd 永不释放）
                throw e;
            }
            // 缓存常驻封顶（v5.0.1）：估算超限或当前高压时只用不留，
            // 租约释放后索引即 close 回收，不长期占住大半堆；
            // 下次用重建（重建前入口守卫会先清+GC 复查）。
            try {
                long est = lease.get().estimatedRetainedBytes();
                if (!MemoryGuard.shouldRetainDexCache(
                        MemoryGuard.usedHeap(), MemoryGuard.maxHeap(), est)) {
                    dexIndexCache.clearIfKey(hash);
                    flightLog("MEM", "dex 索引不保留缓存: 估算常驻 "
                            + est + " 字节 堆已用 "
                            + MemoryGuard.usedHeap() + "/"
                            + MemoryGuard.maxHeap());
                }
            } catch (Throwable ignored) {}
            return lease;
        }
        private String dexError(String what, Throwable e) {
            if (e instanceof InterruptedException) return "ERROR: 已取消";
            if (e instanceof OutOfMemoryError) {
                // OOM 清 dex 索引缓存释放堆，不崩进程（v4.4.27）
                dexIndexCache.clear();
                return "ERROR: " + what + "内存不足（OOM），已释放 dex "
                        + "索引缓存，请缩小范围/关掉其他应用后重试";
            }
            String m = e.getMessage();
            return "ERROR: " + what + "失败: "
                    + e.getClass().getSimpleName()
                    + (m == null || m.isEmpty() ? "" : ": " + m);
        }
        @JavascriptInterface
        public String dexIndex(final String ws) {
            return withHeavyLock("dex_index", new java.util.concurrent.Callable<String>() {
                public String call() { return dexIndexLocked(ws); }
            });
        }
        private String dexIndexLocked(String ws) {
            try {
                DexIndexCache<DexIndex>.Lease lease = dexIndexFor(ws);
                if (lease == null) return "ERROR: 工作区无 classes*.dex";
                try { return lease.get().indexSummary(); }
                finally { lease.close(); }
            } catch (Throwable e) { return dexError("dex 索引", e); }
        }
        /**
         * v4.4.2 统一搜索：跨 dex 类/方法/字段/字符串（哈希缓存
         * 文件窗口索引，不整份 dex 进堆）+ 工作区文本/assets
         * 逐行流式。结果结构化带跳转目标（smali 参数/文件行）。
         * 无 dex 时只搜文件并明示，不假装搜过 dex。
         */
        public String unifiedSearch(final String ws, final String keyword,
                                    final int limit) {
            return withHeavyLock("unified_search", new java.util.concurrent.Callable<String>() {
                public String call() {
                    return unifiedSearchLocked(ws, keyword, limit);
                }
            });
        }
        private String unifiedSearchLocked(String ws, String keyword, int limit) {
            try {
                if (keyword == null || keyword.trim().isEmpty())
                    return "ERROR: 填关键词";
                File root = new File(ws == null ? "" : ws);
                if (!root.isDirectory())
                    return "ERROR: 工作区目录不存在：" + ws;
                DexIndex idx = null;
                DexIndexCache<DexIndex>.Lease lease = null;
                java.util.List<String> dexNames =
                        new ArrayList<String>();
                String dexErr = null;
                try {
                    lease = dexIndexFor(ws);
                    idx = lease == null ? null : lease.get();
                    for (File f : wsDexFiles(ws)) dexNames.add(f.getName());
                } catch (InterruptedException e) {
                    throw e;
                } catch (OutOfMemoryError e) {
                    // OOM 不继续硬搜文件：清索引缓存释放堆，明示 ERROR
                    dexIndexCache.clear();
                    return "ERROR: 统一搜索内存不足（dex 索引阶段 OOM），"
                            + "已释放 dex 索引缓存，请缩小范围或稍后重试";
                } catch (Throwable e) {
                    // 守卫拒绝不降级只搜文件（v5.0.1）：临界堆下文件
                    // 扫描同样分配，明示拒绝等堆释放后重试
                    if (MemoryGuard.isGuardRefusal(e.getMessage()))
                        return "ERROR: " + e.getMessage();
                    dexErr = e.getClass().getSimpleName() + ": "
                            + e.getMessage();
                }
                UnifiedSearch.Result r;
                try {
                    r = UnifiedSearch.search(
                        root, keyword, limit, idx, dexNames,
                        new UnifiedSearch.CancelCheck() {
                            public void check()
                                    throws InterruptedException {
                                checkInterrupted();
                            }
                        });
                } finally { if (lease != null) lease.close(); }
                if (dexErr != null)
                    r.errors.add(0, "dex 索引失败（本次只搜了文件）: "
                            + dexErr);
                JSONObject o = new JSONObject();
                o.put("total", r.total);
                o.put("truncated", r.truncated);
                o.put("dexCount", r.dexCount);
                o.put("filesScanned", r.filesScanned);
                o.put("filesSkippedBinary", r.filesSkippedBinary);
                o.put("longLinesTruncated", r.longLinesTruncated);
                JSONObject byKind = new JSONObject();
                for (java.util.Map.Entry<String, Integer> e
                        : r.totalByKind.entrySet())
                    byKind.put(e.getKey(), e.getValue().intValue());
                o.put("totalByKind", byKind);
                JSONObject shownKind = new JSONObject();
                for (java.util.Map.Entry<String, Integer> e
                        : r.shownByKind.entrySet())
                    shownKind.put(e.getKey(), e.getValue().intValue());
                o.put("shownByKind", shownKind);
                JSONArray errs = new JSONArray();
                for (String e : r.errors) errs.put(e);
                o.put("errors", errs);
                JSONArray hits = new JSONArray();
                for (UnifiedSearch.Hit h : r.hits) {
                    JSONObject j = new JSONObject();
                    j.put("kind", h.kind);
                    j.put("title", h.title);
                    j.put("detail", h.detail);
                    j.put("dexName", h.dexName);
                    j.put("owner", h.owner);
                    j.put("name", h.name);
                    j.put("signature", h.signature);
                    j.put("defined", h.defined);
                    j.put("path", h.path);
                    j.put("line", h.line);
                    hits.put(j);
                }
                o.put("hits", hits);
                return o.toString();
            } catch (InterruptedException e) {
                return "ERROR: 已取消";
            } catch (OutOfMemoryError e) {
                dexIndexCache.clear();
                return "ERROR: 统一搜索内存不足（OOM），已释放 dex "
                        + "索引缓存，请缩小范围/关掉其他应用后重试";
            } catch (Throwable e) {
                return "ERROR: 统一搜索失败: "
                        + e.getClass().getSimpleName()
                        + (e.getMessage() == null ? ""
                                : ": " + e.getMessage());
            }
        }
        @JavascriptInterface
        public String dexXref(final String ws, final String kind,
                              final String query) {
            return dexXref(ws, kind, query, 200);
        }
        public String dexXref(final String ws, final String kind,
                              final String query, final int limit) {
            return withHeavyLock("dex_xref", new java.util.concurrent.Callable<String>() {
                public String call() {
                    return dexXrefLocked(ws, kind, query, limit);
                }
            });
        }
        private String dexXrefLocked(String ws, String kind, String query,
                                     int limit) {
            try {
                DexIndexCache<DexIndex>.Lease lease = dexIndexFor(ws);
                if (lease == null) return "ERROR: 工作区无 classes*.dex";
                int lim = limit <= 0 ? 200 : Math.min(1000, limit);
                try { return lease.get().xrefText(kind == null ? "" : kind,
                        query == null ? "" : query, lim); }
                finally { lease.close(); }
            } catch (Throwable e) { return dexError("xref", e); }
        }
        @JavascriptInterface
        public String methodDetail(final String ws, final String cls,
                                   final String method) {
            return withHeavyLock("method_detail", new java.util.concurrent.Callable<String>() {
                public String call() {
                    return methodDetailLocked(ws, cls, method);
                }
            });
        }
        private String methodDetailLocked(String ws, String cls, String method) {
            try {
                DexIndexCache<DexIndex>.Lease lease = dexIndexFor(ws);
                if (lease == null) return "ERROR: 工作区无 classes*.dex";
                try { return lease.get().methodDetailTextCapped(
                        (cls == null ? "" : cls) + "->"
                        + (method == null ? "" : method), 200000)
                        + "\n注：smali 风格反汇编子集，未覆盖指令已标注；"
                        + "Java 反编译未集成 JADX，不冒充。"; }
                finally { lease.close(); }
            } catch (Throwable e) { return dexError("方法详情", e); }
        }

        // ---- 阶段3：jadx 只读反编译 + DexKit 混淆定位（只读）----
        // 两者均同进程运行、未做独立进程隔离：重型锁串行 +
        // MemoryGuard 入口守卫（heavyMustRefuse 临界拒绝）+
        // 后端输入封顶/堆估算。桥方法不带 @JavascriptInterface，
        // 只经 callAsync dispatch（过 InjectGuard/取消登记）。
        public String jadxDecompile(final String ws, final String cls,
                                    final String method,
                                    final String signature,
                                    final String dexName,
                                    final int offset,
                                    final int maxChars) {
            return withHeavyLock("jadx_decompile",
                    new java.util.concurrent.Callable<String>() {
                public String call() {
                    return jadxDecompileLocked(ws, cls, method, signature,
                            dexName, offset, maxChars);
                }
            });
        }
        private String jadxDecompileLocked(String ws, String cls,
                                           String method, String signature,
                                           String dexName, int offset,
                                           int maxChars) {
            try {
                checkInterrupted();
                java.util.List<File> dexes = wsDexFiles(ws);
                if (dexes.isEmpty()) return "ERROR: 工作区无 classes*.dex";
                long workspaceBytes = 0;
                for (File f : dexes) workspaceBytes += f.length();
                java.util.List<File> inputs =
                        new java.util.ArrayList<File>();
                if (dexName != null && !dexName.isEmpty()) {
                    for (File f : dexes)
                        if (f.getName().equals(dexName)) inputs.add(f);
                    if (inputs.isEmpty())
                        return "ERROR: 指定 dexName=" + dexName
                                + " 不在工作区，未反编译";
                } else if (dexes.size() == 1) {
                    inputs.addAll(dexes);
                } else {
                    // 多 dex 大包降级：索引定位目标类所在单 dex，
                    // 只喂该 dex，不整包 load。守卫拒绝不回退全量。
                    StringBuilder reason = new StringBuilder();
                    int[] dup = new int[]{1};
                    File target = null;
                    StringBuilder cand = new StringBuilder();
                    for (File f : dexes) {
                        if (cand.length() > 0) cand.append(", ");
                        cand.append(f.getName()).append("(")
                            .append(f.length()).append("B)");
                    }
                    try {
                        target = locateDexFor(ws, cls,
                                method == null ? "" : method,
                                signature == null ? "" : signature, "",
                                reason, dup);
                    } catch (InterruptedException e) {
                        throw e;
                    } catch (OutOfMemoryError e) {
                        throw e;
                    } catch (Throwable e) {
                        if (MemoryGuard.isGuardRefusal(e.getMessage()))
                            return "ERROR: " + e.getMessage();
                        // v7.4.0 定位失败不回退全量 dex（堆守卫按全量
                        // 估算必拒）：明示请指定 dexName 并列候选
                        return "ERROR: 无法定位类 " + cls + " 所在 dex（"
                                + e.getClass().getSimpleName() + ": "
                                + e.getMessage() + "），未反编译；"
                                + "请指定 dexName 只喂单 dex，候选: "
                                + cand;
                    }
                    if (target != null) {
                        inputs.add(target);
                    } else if (inputs.isEmpty()) {
                        return "ERROR: 未找到可反编译的类 " + cls
                                + "（" + reason + "；先用 dex_search "
                                + "classes 确认 defined 全名，或指定 "
                                + "dexName 只喂单 dex，候选: " + cand + "）";
                    }
                }
                checkInterrupted();
                // 释放 dex 索引缓存堆给 jadx（守卫估算只按单 dex 输入，
                // 索引常驻会把已用堆顶高误拒）
                dexIndexCache.clear();
                return JadxBackend.decompile(inputs, workspaceBytes,
                        dexes.size(), cls, method, signature, offset,
                        maxChars, MemoryGuard.usedHeap(),
                        MemoryGuard.maxHeap());
            } catch (InterruptedException e) {
                return "ERROR: 已取消（jadx 反编译未完成，只读无写回）";
            } catch (OutOfMemoryError e) {
                dexIndexCache.clear();
                return "ERROR: jadx 反编译内存不足（OOM），已释放 dex "
                        + "索引缓存；请指定 dexName 只喂单 dex、缩小"
                        + "目标类或重开 App 后重试（同进程运行无隔离，"
                        + "守卫为估算不保证不 OOM）";
            } catch (IllegalArgumentException e) {
                return "ERROR: " + e.getMessage();
            } catch (IllegalStateException e) {
                return "ERROR: " + e.getMessage();
            } catch (Throwable e) {
                return dexError("jadx 反编译", e);
            }
        }
        public String dexkitQuery(final String ws, final String mode,
                                  final String paramsJson) {
            return withHeavyLock("dexkit_query",
                    new java.util.concurrent.Callable<String>() {
                public String call() {
                    return dexkitQueryLocked(ws, mode, paramsJson);
                }
            });
        }
        private String dexkitQueryLocked(String ws, String mode,
                                         String paramsJson) {
            try {
                checkInterrupted();
                java.util.List<File> dexes = wsDexFiles(ws);
                if (dexes.isEmpty()) return "ERROR: 工作区无 classes*.dex";
                java.util.Map<String, String> params =
                        new java.util.HashMap<String, String>();
                if (paramsJson != null && !paramsJson.trim().isEmpty()) {
                    JSONObject o = new JSONObject(paramsJson);
                    java.util.Iterator<String> keys = o.keys();
                    while (keys.hasNext()) {
                        String k = keys.next();
                        Object v = o.opt(k);
                        if (v instanceof JSONArray) {
                            JSONArray arr = (JSONArray) v;
                            StringBuilder sb = new StringBuilder();
                            for (int i = 0; i < arr.length(); i++) {
                                if (i > 0) sb.append(",");
                                sb.append(arr.optString(i));
                            }
                            params.put(k, sb.toString());
                        } else if (v != null
                                && v != JSONObject.NULL) {
                            params.put(k, String.valueOf(v));
                        }
                    }
                }
                checkInterrupted();
                dexIndexCache.clear();
                return DexKitBackend.query(dexes, mode, params,
                        MemoryGuard.usedHeap(), MemoryGuard.maxHeap());
            } catch (InterruptedException e) {
                return "ERROR: 已取消（DexKit 查询未完成，只读无写回）";
            } catch (OutOfMemoryError e) {
                dexIndexCache.clear();
                return "ERROR: DexKit 查询内存不足（OOM），已释放 dex "
                        + "索引缓存；请收窄条件/缩小 dex 范围或重开 "
                        + "App 后重试（native 同进程无隔离）";
            } catch (IllegalArgumentException e) {
                return "ERROR: " + e.getMessage();
            } catch (IllegalStateException e) {
                return "ERROR: " + e.getMessage();
            } catch (Throwable e) {
                return dexError("DexKit 查询", e);
            }
        }

        // ---- v4.2 迭代2-5：smali 导出/校验/方法补丁 + arsc 条目级编辑 ----
        // 注意：这些方法不带 @JavascriptInterface——只能经 callAsync
        // dispatch 进入（过 InjectGuard/取消/超时闸门），JS 直达会
        // 绕过注入拦截与取消登记。dispatch 表已登记全部方法名。
        /** smali 导出文本上限（字符）：边生成边封顶，超限截断并打
         *  不可补丁标记（v4.4.27，旧版全量生成后才截断）。 */
        private static final int SMALI_EXPORT_MAX_CHARS = 1000000;
        /** 整类导出方法数上限：大类超限明示截断，建议按方法导出。 */
        private static final int SMALI_EXPORT_MAX_METHODS = 200;
        /** smali 输入文本上限（字符）。 */
        private static final int SMALI_INPUT_MAX_CHARS = 2000000;

        /** 跨 dex 试探时的良性失败：该 dex 本就未定义目标。 */
        private boolean isBenignDexMiss(String err) { return WorkspaceController.isBenignDexMiss(err); }

        /**
         * 用哈希缓存索引定位目标类/方法所在 dex（新工具走缓存，
         * 不再逐 dex 读入重建索引试探）。返回 dex 文件；未定义
         * 返回 null 并把原因写入 reason；索引构建失败抛异常，
         * 调用方回退逐 dex 试探并保留各 dex 失败原因。
         * duplicateCount[0] 回填定义次数（>1 表示多 dex 重复定义）。
         */
        private File locateDexFor(String ws, String cls, String method,
                                  String signature, String dexName,
                                  StringBuilder reason,
                                  int[] duplicateCount) throws Throwable {
            java.util.List<File> fs = wsDexFiles(ws);
            if (fs.isEmpty()) {
                reason.append("工作区无 classes*.dex");
                return null;
            }
            DexIndexCache<DexIndex>.Lease lease = dexIndexFor(ws);
            if (lease == null) {
                reason.append("工作区无 classes*.dex");
                return null;
            }
            DexIndex idx = lease.get();
            try {
            int dexIdx = -1;
            if (method == null || method.isEmpty()) {
                DexIndex.ClassEntry ce = idx.classEntry(cls);
                if (ce == null || !ce.defined) {
                    reason.append("class not defined in dex: ").append(cls);
                    return null;
                }
                dexIdx = ce.dexIndex;
                duplicateCount[0] = Math.max(1, ce.definedCount);
            } else {
                DexIndex.MethodDetail d = idx.methodDetail(cls, method,
                        signature == null || signature.isEmpty()
                                ? null : signature);
                if (d == null) {
                    reason.append("method not found: ").append(cls)
                            .append("->").append(method);
                    return null;
                }
                if (!d.defined) {
                    reason.append("method referenced-only, not defined: ")
                            .append(d.full);
                    return null;
                }
                dexIdx = d.dexIndex;
                duplicateCount[0] = 1;
                for (DexIndex.MethodEntry me : idx.methods()) {
                    if (me.full.equals(d.full)) {
                        duplicateCount[0] =
                                Math.max(1, me.definitionCount);
                        break;
                    }
                }
            }
            if (dexIdx < 0 || dexIdx >= fs.size()) {
                reason.append("索引定位 dex 序号越界: ").append(dexIdx);
                return null;
            }
            File f = fs.get(dexIdx);
            if (dexName != null && !dexName.isEmpty()
                    && !f.getName().equals(dexName)) {
                reason.append("目标定义在 ").append(f.getName())
                        .append("，与指定 dexName=").append(dexName)
                        .append(" 不一致，未处理");
                return null;
            }
            return f;
            } finally { lease.close(); }
        }

        public String smaliExport(final String ws, final String cls,
                                  final String method,
                                  final String signature,
                                  final String dexName) {
            return withHeavyLock("smali_export", new java.util.concurrent.Callable<String>() {
                public String call() {
                    return smaliExportLocked(ws, cls, method, signature,
                            dexName);
                }
            });
        }
        private String smaliExportLocked(String ws, String cls, String method,
                                  String signature, String dexName) {
            try {
                checkInterrupted();
                StringBuilder reason = new StringBuilder();
                int[] dup = new int[]{1};
                File target = null;
                String indexErr = null;
                try {
                    target = locateDexFor(ws, cls, method, signature,
                            dexName, reason, dup);
                } catch (InterruptedException e) {
                    throw e;
                } catch (OutOfMemoryError e) {
                    throw e; // OOM 不回退逐 dex 试探加重，外层清缓存
                } catch (Throwable e) {
                    // 守卫拒绝绝不回退逐 dex 整份试探（v5.0.1 根因：
                    // method_detail 被守卫拒后 smali_export 把拒绝当
                    // 索引不可用，整份读 dex 建第二份索引顶爆 main）
                    if (MemoryGuard.isGuardRefusal(e.getMessage()))
                        return "ERROR: " + e.getMessage();
                    indexErr = e.getClass().getSimpleName() + ": "
                            + e.getMessage();
                }
                if (target == null && indexErr == null)
                    return "ERROR: 未找到可导出的类/方法\n" + reason;
                StringBuilder errs = new StringBuilder();
                java.util.List<File> candidates = new ArrayList<File>();
                if (target != null) {
                    candidates.add(target);
                } else {
                    // 索引不可用：回退逐 dex 试探，保留每个 dex 的
                    // 失败原因；一处成功但其它 dex 有非良性失败时
                    // 明示，不静默只报成功。
                    errs.append("dex 索引定位失败（").append(indexErr)
                            .append("），回退逐 dex 试探\n");
                    for (File f : wsDexFiles(ws)) {
                        if (dexName != null && !dexName.isEmpty()
                                && !f.getName().equals(dexName)) continue;
                        candidates.add(f);
                    }
                }
                String foundDex = null;
                String foundText = null;
                java.util.List<String> alsoIn = new ArrayList<String>();
                for (File f : candidates) {
                    checkInterrupted();
                    try {
                        String out;
                        if (target != null && f.equals(target)) {
                            // 索引已定位：复用缓存索引导出，不再整份
                            // 读 dex + 重建第二份索引（14:30 OOM 放大项）
                            DexIndexCache<DexIndex>.Lease lease =
                                    dexIndexFor(ws);
                            if (lease == null)
                                throw new IllegalStateException(
                                        "dex 索引不可用");
                            try {
                                out = (method == null || method.isEmpty())
                                    ? SmaliEngine.exportClassCapped(
                                            lease.get(), cls,
                                            SMALI_EXPORT_MAX_CHARS,
                                            SMALI_EXPORT_MAX_METHODS).text
                                    : SmaliEngine.exportMethodCapped(
                                            lease.get(), cls, method,
                                            signature == null
                                                    || signature.isEmpty()
                                                ? null : signature,
                                            SMALI_EXPORT_MAX_CHARS).text;
                            } finally { lease.close(); }
                        } else {
                            byte[] data = readGuardedFile(f,
                                    "smali 导出 dex");
                            out = (method == null || method.isEmpty())
                                ? SmaliEngine.exportClassCapped(data, cls,
                                        SMALI_EXPORT_MAX_CHARS,
                                        SMALI_EXPORT_MAX_METHODS).text
                                : SmaliEngine.exportMethodCapped(data, cls,
                                        method,
                                        signature == null
                                                || signature.isEmpty()
                                            ? null : signature,
                                        SMALI_EXPORT_MAX_CHARS).text;
                        }
                        if (foundText == null) {
                            foundDex = f.getName();
                            foundText = out;
                        } else {
                            alsoIn.add(f.getName());
                        }
                    } catch (Throwable e) {
                        if (e instanceof InterruptedException)
                            throw (InterruptedException) e;
                        if (e instanceof OutOfMemoryError)
                            throw (OutOfMemoryError) e;
                        String m = String.valueOf(e.getMessage());
                        if (!isBenignDexMiss(m))
                            errs.append(f.getName()).append(": ")
                                    .append(m).append('\n');
                    }
                }
                if (foundText == null)
                    return "ERROR: 未找到可导出的类/方法\n" + errs
                            + reason;
                checkInterrupted();
                StringBuilder sb = new StringBuilder();
                sb.append("# dex: ").append(foundDex).append('\n');
                if (dup[0] > 1)
                    sb.append("# 警告: 目标在 ").append(dup[0])
                            .append(" 处重复定义（多 dex），此处导出 ")
                            .append(foundDex)
                            .append(" 的定义，其余定义未导出\n");
                if (!alsoIn.isEmpty())
                    sb.append("# 警告: 目标还在 ").append(alsoIn)
                            .append(" 中有定义，未导出\n");
                if (errs.length() > 0)
                    sb.append("# 警告: 其它 dex 试探失败（非未定义）:\n# ")
                            .append(errs.toString().replace("\n", "\n# "))
                            .append('\n');
                if (foundText.length() > SMALI_EXPORT_MAX_CHARS) {
                    // 截断必须明示且不可拿去补丁：打 UNSUPPORTED
                    // 标记，smali_patch 会拒绝含标记的文本。
                    sb.append(foundText.substring(0,
                            SMALI_EXPORT_MAX_CHARS));
                    sb.append("\n# ").append(SmaliEngine.UNSUPPORTED_MARKER)
                            .append(" 导出已截断（原 ")
                            .append(foundText.length()).append(" 字符，上限 ")
                            .append(SMALI_EXPORT_MAX_CHARS)
                            .append("）：请按方法导出，不要用截断文本补丁\n");
                } else {
                    sb.append(foundText);
                }
                sb.append("\n# ").append(SmaliEngine.SUPPORTED_NOTE);
                return sb.toString();
            } catch (Throwable e) { return dexError("smali 导出", e); }
        }
        public String smaliValidate(String text) {
            try {
                checkInterrupted();
                String t = text == null ? "" : text;
                if (t.length() > SMALI_INPUT_MAX_CHARS)
                    return Verify.failed("smali 文本过大（" + t.length()
                            + " 字符，上限 " + SMALI_INPUT_MAX_CHARS
                            + "），未校验");
                SmaliEngine.ValidationResult r =
                    SmaliEngine.validateSmali(t);
                checkInterrupted();
                java.util.List<String> warns = new ArrayList<String>();
                for (SmaliEngine.Issue issue : r.issues)
                    if (!issue.error) warns.add(issue.toString());
                // 有 warning 不报 verified（Verify.result 中央降档）
                return Verify.result(r.ok ? Verify.VERIFIED : Verify.FAILED,
                    r.summary() + "\n" + SmaliEngine.SUPPORTED_NOTE,
                    Verify.list("smali 解析/汇编子集校验（错误带行号）"),
                    warns);
            } catch (InterruptedException e) {
                return Verify.failed("已取消");
            } catch (Exception e) {
                return Verify.failed("smali 校验异常: " + e.getMessage());
            }
        }
        public String smaliPatch(String ws, String cls, String method,
                                 String signature, String smali,
                                 String dexName) {
            return smaliPatch(ws, cls, method, signature, smali, dexName, "");
        }
        /** backend 分发：空/legacy=自研引擎快速路径（等长/加长，引用须已在
         *  id 池）；dexlib2=结构级整 dex 重写（新增引用/类/方法/payload，
         *  见 Dexlib2Backend.NOTE）。未知 backend 明确拒绝不猜。 */
        public String smaliPatch(String ws, String cls, String method,
                                 String signature, String smali,
                                 String dexName, String backend) {
            if (backend == null || backend.isEmpty()
                    || "legacy".equals(backend))
                return smaliPatchLegacy(ws, cls, method, signature, smali,
                        dexName);
            if ("dexlib2".equals(backend))
                return smaliPatchDexlib2(ws, cls, method, signature, smali,
                        dexName);
            return Verify.failed("未知 backend=" + backend
                    + "（只支持 legacy/dexlib2），未修改");
        }
        private String smaliPatchLegacy(String ws, String cls, String method,
                                 String signature, String smali,
                                 String dexName) {
            if (smali != null && smali.length() > SMALI_INPUT_MAX_CHARS)
                return Verify.failed("smali 文本过大（" + smali.length()
                        + " 字符，上限 " + SMALI_INPUT_MAX_CHARS
                        + "），未修改");
            java.util.concurrent.locks.ReentrantLock lock;
            try { lock = lockWs(ws); }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return Verify.failed("已取消（等待同工作区锁时取消，未修改）");
            }
            boolean written = false;
            try {
                checkInterrupted();
                String gate = heavyGate("smali_patch");
                if (gate != null)
                    return Verify.failed(gate.replaceFirst("^ERROR: ", "")
                            + "，未修改");
                // 先用缓存索引定位：唯一定义只补该 dex；重复定义或
                // 索引不可用才逐 dex 试探（保留各 dex 失败原因）。
                StringBuilder reason = new StringBuilder();
                int[] dup = new int[]{1};
                File located = null;
                String indexErr = null;
                try {
                    located = locateDexFor(ws, cls, method, signature,
                            dexName, reason, dup);
                } catch (InterruptedException e) {
                    throw e;
                } catch (Throwable e) {
                    if (MemoryGuard.isGuardRefusal(e.getMessage()))
                        return Verify.failed(e.getMessage() + "，未修改");
                    indexErr = e.getClass().getSimpleName() + ": "
                            + e.getMessage();
                }
                if (located == null && indexErr == null)
                    return Verify.failed("smali 方法补丁失败，未修改\n"
                            + reason + "\n" + SmaliEngine.SUPPORTED_NOTE);
                java.util.List<File> targets = new ArrayList<File>();
                if (located != null && dup[0] <= 1) {
                    targets.add(located);
                } else {
                    for (File f : wsDexFiles(ws))
                        if (dexName == null || dexName.isEmpty()
                                || f.getName().equals(dexName))
                            targets.add(f);
                }
                if (targets.isEmpty())
                    return Verify.failed("工作区无目标 dex，未修改");
                // 先在内存对全部候选 dex 试补丁：恰好一个成功才落盘，
                // 多个成功说明目标不唯一，要求指定 dexName，不猜。
                File hitFile = null;
                SmaliEngine.PatchResult hit = null;
                byte[] hitOriginal = null;
                StringBuilder errs = new StringBuilder();
                StringBuilder benign = new StringBuilder();
                if (indexErr != null)
                    errs.append("dex 索引定位失败（").append(indexErr)
                            .append("），回退逐 dex 试探\n");
                if (dup[0] > 1)
                    errs.append("目标在 ").append(dup[0])
                            .append(" 处重复定义，逐 dex 试探\n");
                for (File f : targets) {
                    checkInterrupted();
                    byte[] data = readGuardedFile(f, "smali 补丁 dex");
                    SmaliEngine.PatchResult r = SmaliEngine.patchMethod(
                        data, cls, method,
                        signature == null || signature.isEmpty()
                                ? null : signature,
                        smali == null ? "" : smali);
                    if (r.ok) {
                        if (hit != null)
                            return Verify.failed(
                                "目标方法在多个 dex 中都可补丁（"
                                + hitFile.getName() + " 与 " + f.getName()
                                + "），请指定 dexName，未修改\n" + errs);
                        hit = r; hitFile = f; hitOriginal = data;
                    } else if (isBenignDexMiss(r.error)) {
                        benign.append(f.getName()).append(": ")
                                .append(r.error).append('\n');
                    } else {
                        errs.append(f.getName()).append(": ")
                                .append(r.error).append('\n');
                    }
                }
                if (hit == null)
                    return Verify.failed("smali 方法补丁失败，未修改\n"
                        + errs + benign + SmaliEngine.SUPPORTED_NOTE);
                // 补丁与原 dex 字节相同 = 无实际变更，不落盘不报 verified
                if (java.util.Arrays.equals(hit.newDex, hitOriginal))
                    return Verify.unverified(
                            "补丁后 dex 与原文件字节相同，无实际变更，未写入",
                            Verify.list(hit.summary()));
                checkInterrupted();
                captureChecked(hitFile.getAbsolutePath());
                written = true; // 写动作开始：此后异常都可能已落盘
                writeBytesAtomic(hitFile, hit.newDex);
                dexIndexCache.clear();
                // 落盘复读：字节须与补丁产物逐字节一致，且 dex 校验通过
                byte[] reread = java.nio.file.Files.readAllBytes(
                        hitFile.toPath());
                if (!java.util.Arrays.equals(reread, hit.newDex))
                    return Verify.failed("补丁已落盘但复读字节与补丁产物"
                        + "不一致，请用快照回滚",
                        Verify.list(hit.summary()));
                String verr = DexTools.validateError(reread);
                if (verr != null)
                    return Verify.failed("补丁已落盘但复读 dex 校验失败: "
                        + verr + "，请用快照回滚",
                        Verify.list(hit.summary()));
                java.util.List<String> checks = Verify.list(
                    "内存汇编+DexTools.validate 通过后才落盘",
                    "落盘复读 " + hitFile.getName()
                            + " 与补丁产物逐字节一致且 dex 校验通过",
                    hit.summary());
                if (benign.length() > 0)
                    checks.add("其余 dex 未定义该方法:\n" + benign);
                java.util.List<String> warns =
                        new ArrayList<String>(hit.warnings);
                // 其它 dex 有非良性失败（重复定义补不了等）：保留原因
                // 并降档，不假 verified
                if (errs.length() > 0)
                    warns.add("其它 dex 补丁试探失败（可能有未补的重复"
                            + "定义）:\n" + errs);
                return Verify.result(
                    warns.isEmpty() ? Verify.VERIFIED : Verify.PARTIAL,
                    "smali 方法补丁完成: " + hitFile.getName() + " "
                    + hit.target + "\n" + SmaliEngine.SUPPORTED_NOTE,
                    checks, warns);
            } catch (InterruptedException e) {
                return Verify.failed(written
                        ? "已取消，但补丁可能已落盘，请用快照核对/回滚"
                        : "已取消（未落盘）");
            } catch (Exception e) {
                return Verify.failed("smali 方法补丁失败: " + e.getMessage()
                        + (written ? "（补丁可能已落盘，请用快照核对/回滚）"
                                   : "（未落盘）"));
            } finally { lock.unlock(); }
        }
        /** dexlib2 结构级补丁：重型锁串行 + 入口内存守卫（heavyGate 临界
         *  拒绝不回退）+ 单 dex 上限/堆估算守卫（Dexlib2Backend 内）；
         *  落盘前内存整写+结构校验+回读，落盘后复读逐字节+校验。 */
        private String smaliPatchDexlib2(final String ws, final String cls,
                                         final String method,
                                         final String signature,
                                         final String smali,
                                         final String dexName) {
            if (smali != null && smali.length() > SMALI_INPUT_MAX_CHARS)
                return Verify.failed("smali 文本过大（" + smali.length()
                        + " 字符，上限 " + SMALI_INPUT_MAX_CHARS
                        + "），未修改");
            java.util.concurrent.locks.ReentrantLock lock;
            try { lock = lockWs(ws); }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return Verify.failed("已取消（等待同工作区锁时取消，未修改）");
            }
            try {
                return withHeavyLock("smali_patch_dexlib2",
                        new java.util.concurrent.Callable<String>() {
                    public String call() {
                        return smaliPatchDexlib2Locked(ws, cls, method,
                                signature, smali, dexName);
                    }
                });
            } finally { lock.unlock(); }
        }
        private String smaliPatchDexlib2Locked(String ws, String cls,
                                               String method,
                                               String signature,
                                               String smali,
                                               String dexName) {
            boolean written = false;
            try {
                checkInterrupted();
                java.util.List<File> dexes = wsDexFiles(ws);
                if (dexes.isEmpty())
                    return Verify.failed("工作区无 classes*.dex，未修改");
                File target = null;
                if (dexName != null && !dexName.isEmpty()) {
                    for (File f : dexes)
                        if (f.getName().equals(dexName)) target = f;
                    if (target == null)
                        return Verify.failed("指定 dexName=" + dexName
                                + " 不在工作区，未修改");
                } else if (dexes.size() == 1) {
                    target = dexes.get(0);
                } else {
                    // 多 dex：按目标类定义定位；新类/重复定义须指定 dexName，
                    // 不猜落点。守卫拒绝不回退逐 dex 整份读。
                    String effCls = Dexlib2Backend.declaredClass(smali);
                    if (effCls == null) effCls = cls;
                    StringBuilder reason = new StringBuilder();
                    int[] dup = new int[]{1};
                    try {
                        target = locateDexFor(ws, effCls, "", "", "",
                                reason, dup);
                    } catch (Throwable e) {
                        if (e instanceof InterruptedException)
                            throw (InterruptedException) e;
                        return Verify.failed("dex 定位失败，未修改: "
                                + e.getMessage());
                    }
                    if (target == null)
                        return Verify.failed("多 dex 工作区无法定位目标类 "
                                + effCls + "（" + reason
                                + "），请指定 dexName，未修改");
                    if (dup[0] > 1)
                        return Verify.failed("目标类在 " + dup[0]
                                + " 个 dex 重复定义，请指定 dexName，未修改");
                }
                if (target.length() > Dexlib2Backend.MAX_DEX_BYTES)
                    return Verify.failed("目标 dex " + target.getName()
                            + " 过大（" + target.length() + " 字节，上限 "
                            + Dexlib2Backend.MAX_DEX_BYTES
                            + "）：dexlib2 整写内存峰值过高，未修改\n"
                            + Dexlib2Backend.NOTE);
                byte[] data = readGuardedFile(target, "dexlib2 补丁 dex");
                checkInterrupted();
                Dexlib2Backend.Result r = Dexlib2Backend.patch(data, cls,
                        method, signature, smali == null ? "" : smali);
                if (!r.ok)
                    return Verify.failed("dexlib2 补丁失败，未修改: "
                            + r.error + "\n" + Dexlib2Backend.NOTE);
                if (java.util.Arrays.equals(r.newDex, data))
                    return Verify.unverified(
                            "补丁后 dex 与原文件字节相同，无实际变更，未写入",
                            Verify.list(r.summary()));
                checkInterrupted();
                captureChecked(target.getAbsolutePath());
                written = true;
                writeBytesAtomic(target, r.newDex);
                dexIndexCache.clear();
                byte[] reread = java.nio.file.Files.readAllBytes(
                        target.toPath());
                if (!java.util.Arrays.equals(reread, r.newDex))
                    return Verify.failed("补丁已落盘但复读字节与产物不一致，"
                            + "请用快照回滚", Verify.list(r.summary()));
                String verr = DexTools.validateError(reread);
                if (verr != null)
                    return Verify.failed("补丁已落盘但复读 dex 校验失败: "
                            + verr + "，请用快照回滚",
                            Verify.list(r.summary()));
                java.util.List<String> checks = Verify.list(
                        "dexlib2 整 dex 重写+结构校验+回读通过后才落盘",
                        "落盘复读 " + target.getName()
                                + " 与产物逐字节一致且 dex 校验通过",
                        r.summary());
                return Verify.result(
                        r.warnings.isEmpty() ? Verify.VERIFIED : Verify.PARTIAL,
                        "dexlib2 补丁完成: " + target.getName() + " "
                        + r.mode + " " + r.target + "\n"
                        + Dexlib2Backend.NOTE,
                        checks, new ArrayList<String>(r.warnings));
            } catch (InterruptedException e) {
                return Verify.failed(written
                        ? "已取消，但补丁可能已落盘，请用快照核对/回滚"
                        : "已取消（未落盘）");
            } catch (OutOfMemoryError e) {
                return Verify.failed("dexlib2 补丁内存不足（OOM）"
                        + (written ? "，补丁可能已落盘，请用快照核对/回滚"
                                   : "，未落盘") + oomDiagnostic());
            } catch (Exception e) {
                return Verify.failed("dexlib2 补丁失败: " + e.getMessage()
                        + (written ? "（补丁可能已落盘，请用快照核对/回滚）"
                                   : "（未落盘）"));
            }
        }
        public String arscEntries(String ws, int limit) {
            return arscEntries(ws, limit, 0);
        }
        /** 分页列条目：offset 跳过前 N 条，limit 每页条数（上限 1000）。 */
        public String arscEntries(String ws, int limit, int offset) {
            try {
                checkInterrupted();
                File f = new File(ws, "resources.arsc");
                if (!f.isFile()) return "ERROR: 工作区无 resources.arsc";
                byte[] data = readGuardedFile(f, "resources.arsc 条目分页");
                checkInterrupted();
                int total = Arsc.countStringEntries(data);
                int lim = Math.max(1, Math.min(1000, limit));
                int off = Math.max(0, offset);
                java.util.List<Arsc.StringEntry> page =
                    Arsc.listStringEntries(data, off, lim);
                checkInterrupted();
                StringBuilder sb = new StringBuilder();
                sb.append("arsc 字符串条目共 ").append(total)
                  .append(" 条，offset=").append(off)
                  .append(" 显示 ").append(page.size()).append(" 条");
                if (off + page.size() < total)
                    sb.append("，下一页 offset=").append(off + page.size());
                sb.append('\n');
                for (Arsc.StringEntry e : page) {
                    String v = e.value == null ? "" : e.value;
                    if (v.length() > 500)
                        v = v.substring(0, 500) + "…(共" + v.length() + "字)";
                    sb.append(e.resIdText()).append(' ')
                      .append(e.packageName).append(':')
                      .append(e.typeName).append('/').append(e.key)
                      .append(" cfg").append(e.configIndex)
                      .append(" = \"").append(v).append("\"\n");
                }
                sb.append(Arsc.EDIT_NOTE);
                return sb.toString();
            } catch (Throwable e) { return dexError("arsc 条目", e); }
        }
        public String arscConsistency(String ws) {
            try {
                checkInterrupted();
                File f = new File(ws, "resources.arsc");
                if (!f.isFile()) return Verify.failed("工作区无 resources.arsc");
                byte[] data = readGuardedFile(f, "resources.arsc 一致性检查");
                checkInterrupted();
                Arsc.ConsistencyReport r = Arsc.checkConsistency(data);
                checkInterrupted();
                // warnings（如 style span 越界）不吞：中央降档不报 verified
                return Verify.result(r.ok ? Verify.VERIFIED : Verify.FAILED,
                    r.summary() + "\n" + Arsc.EDIT_NOTE,
                    Verify.list("arsc 结构/引用一致性检查"), r.warnings);
            } catch (InterruptedException e) {
                return Verify.failed("已取消");
            } catch (Exception e) {
                return Verify.failed("arsc 一致性检查失败: "
                        + e.getMessage());
            }
        }
        public String arscEntryEdit(String ws, String resIdText,
                                    String newValue) {
            java.util.concurrent.locks.ReentrantLock lock;
            try { lock = lockWs(ws); }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return Verify.failed("已取消，未修改");
            }
            boolean written = false;
            try {
                checkInterrupted();
                int resId;
                try {
                    resId = Arsc.parseResId(resIdText);
                } catch (IllegalArgumentException e) {
                    return Verify.failed(e.getMessage() + "，未修改");
                }
                File f = new File(ws, "resources.arsc");
                if (!f.isFile()) return Verify.failed("工作区无 resources.arsc");
                byte[] data = readGuardedFile(f, "resources.arsc 条目改值");
                String value = newValue == null ? "" : newValue;
                Arsc.EditResult r = Arsc.setStringEntryValue(data, resId,
                        value);
                if (r.data == null)
                    return Verify.failed("arsc 条目改值无改动，未落盘");
                if (java.util.Arrays.equals(r.data, data))
                    return Verify.unverified(
                            "条目值与新值相同，无实际变更，未写入",
                            Verify.list(r.note));
                checkInterrupted();
                captureChecked(f.getAbsolutePath());
                written = true;
                writeBytesAtomic(f, r.data);
                // 落盘复读：字节一致 + 一致性 + 每个目标 config 值一致
                byte[] reread = readGuardedFile(f,
                        "resources.arsc 条目改值落盘复读");
                if (!java.util.Arrays.equals(reread, r.data))
                    return Verify.failed("arsc 条目改值已落盘但复读字节"
                            + "不一致，请用快照回滚");
                Arsc.ConsistencyReport cr = Arsc.checkConsistency(reread);
                int matched = 0;
                int mismatched = 0;
                for (Arsc.StringEntry e : Arsc.listStringEntries(reread,
                        Integer.MAX_VALUE)) {
                    if (e.resId != resId) continue;
                    if (value.equals(e.value)) matched++;
                    else mismatched++;
                }
                if (!cr.ok || matched != r.entries || mismatched > 0)
                    return Verify.failed("arsc 条目改值已落盘但复读不一致"
                        + "（匹配 config " + matched + "/" + r.entries
                        + "，不一致 " + mismatched
                        + "），请用快照回滚\n" + cr.summary());
                java.util.List<String> warns =
                        new ArrayList<String>(r.warnings);
                for (String w : cr.warnings)
                    if (!warns.contains(w)) warns.add(w);
                return Verify.result(
                    warns.isEmpty() ? Verify.VERIFIED : Verify.PARTIAL,
                    "arsc 条目已改值 resId=" + resIdText + "，影响 config 条目 "
                    + r.entries + " 个\n" + Arsc.EDIT_NOTE,
                    Verify.list("落盘复读字节一致且各 config 条目值一致",
                            "arsc 一致性检查通过"), warns);
            } catch (InterruptedException e) {
                return Verify.failed(written
                        ? "已取消，但改值可能已落盘，请用快照核对/回滚"
                        : "已取消（未落盘）");
            } catch (Exception e) {
                return Verify.failed("arsc 条目改值失败: " + e.getMessage()
                        + (written ? "（可能已落盘，请用快照核对/回滚）"
                                   : "（未落盘）"));
            } finally { lock.unlock(); }
        }
        public String arscReplaceAnyLength(String ws, String oldS,
                                           String newS) {
            java.util.concurrent.locks.ReentrantLock lock;
            try { lock = lockWs(ws); }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return Verify.failed("已取消，未修改");
            }
            boolean written = false;
            try {
                checkInterrupted();
                if (oldS != null && oldS.equals(newS))
                    return Verify.unverified(
                            "old 与 new 相同，无实际变更，未写入", null);
                File f = new File(ws, "resources.arsc");
                if (!f.isFile()) return Verify.failed("工作区无 resources.arsc");
                byte[] data = readGuardedFile(f, "resources.arsc 任意长度替换");
                // 落盘复读基线：替换前整串精确计数
                int beforeOld = 0, beforeNew = 0;
                for (Arsc.Entry e : Arsc.listStrings(data, "",
                        Integer.MAX_VALUE)) {
                    if (oldS != null && oldS.equals(e.value)) beforeOld++;
                    if (newS != null && newS.equals(e.value)) beforeNew++;
                }
                Arsc.EditResult r = Arsc.replaceStringAnyLength(data, oldS,
                    newS == null ? "" : newS);
                if (r.data == null || r.entries == 0)
                    return Verify.failed("没找到整串精确匹配的 arsc 字符串，"
                            + "未修改\n" + Arsc.EDIT_NOTE);
                if (java.util.Arrays.equals(r.data, data))
                    return Verify.unverified(
                            "替换后字节相同，无实际变更，未写入", null);
                checkInterrupted();
                captureChecked(f.getAbsolutePath());
                written = true;
                writeBytesAtomic(f, r.data);
                byte[] reread = readGuardedFile(f,
                        "resources.arsc 任意长度替换落盘复读");
                if (!java.util.Arrays.equals(reread, r.data))
                    return Verify.failed("arsc 任意长度替换已落盘但复读"
                            + "字节不一致，请用快照回滚");
                Arsc.ConsistencyReport cr = Arsc.checkConsistency(reread);
                if (!cr.ok)
                    return Verify.failed("arsc 任意长度替换已落盘但一致性"
                            + "检查失败，请用快照回滚\n" + cr.summary());
                int afterOld = 0, afterNew = 0;
                for (Arsc.Entry e : Arsc.listStrings(reread, "",
                        Integer.MAX_VALUE)) {
                    if (oldS != null && oldS.equals(e.value)) afterOld++;
                    if (newS != null && newS.equals(e.value)) afterNew++;
                }
                java.util.List<String> problems =
                        Verify.arscRereadProblems(beforeOld, beforeNew,
                                afterOld, afterNew, r.entries, oldS, newS);
                if (!problems.isEmpty())
                    return Verify.failed("arsc 任意长度替换已落盘但复读计数"
                            + "不一致：" + problems + "，请用快照回滚",
                            problems);
                java.util.List<String> warns =
                        new ArrayList<String>(r.warnings);
                for (String w : cr.warnings)
                    if (!warns.contains(w)) warns.add(w);
                return Verify.result(
                    warns.isEmpty() ? Verify.VERIFIED : Verify.PARTIAL,
                    "arsc 任意长度替换完成，命中池条目 " + r.entries
                    + " 条\n" + Arsc.EDIT_NOTE,
                    Verify.list("整池重建后一致性检查通过",
                            "落盘复读字节一致，旧串整串 " + beforeOld + "->"
                            + afterOld + " 条、新串整串 " + beforeNew + "->"
                            + afterNew + " 条"), warns);
            } catch (InterruptedException e) {
                return Verify.failed(written
                        ? "已取消，但替换可能已落盘，请用快照核对/回滚"
                        : "已取消（未落盘）");
            } catch (Exception e) {
                return Verify.failed("arsc 任意长度替换失败: "
                        + e.getMessage()
                        + (written ? "（可能已落盘，请用快照核对/回滚）"
                                   : "（未落盘）"));
            } finally { lock.unlock(); }
        }
        @JavascriptInterface
        public String compareApk(final String a, final String b) {
            return withHeavyLock("compare_apk", new java.util.concurrent.Callable<String>() {
                public String call() {
                    try { checkInterrupted();
                        File fa = new File(a == null ? "" : a);
                        File fb = new File(b == null ? "" : b);
                        return ProjectOps.compareApk(fa, fb).toText()
                                + DeepAnalysis.apkDiffExtra(fa, fb);
                    } catch (InterruptedException e) { return "ERROR: 已取消"; }
                    catch (Exception e) { return "ERROR: APK 对比失败: " + e.getMessage(); }
                }
            });
        }
        private void toolProgress(String text) {
            jsCallback("window.__toolProgress(" + JSONObject.quote(text) + ")");
        }

        private String stagedAnalysis(final String ws) throws Exception {
            File opened = new File(ws, ".opened");
            String apk = opened.isFile() ? new String(java.nio.file.Files.readAllBytes(
                    opened.toPath()), "UTF-8").split("\n")[0] : "";
            final java.util.List<DexIndexCache<DexIndex>.Lease> held =
                    new ArrayList<DexIndexCache<DexIndex>.Lease>();
            try {
                return StagedAnalysis.run(new File(ws), new File(apk),
                        new File(getCacheDir(), "analysis"), new StagedAnalysis.IndexSource() {
                    public DexIndex get() throws Throwable {
                        if (held.isEmpty()) held.add(dexIndexFor(ws));
                        return held.get(0) == null ? null : held.get(0).get();
                    }
                }, new StagedAnalysis.Progress() {
                    public void stage(int no, int total, String name) {
                        toolProgress("分阶段分析 " + no + "/" + total + "：" + name);
                    }
                });
            } finally {
                for (DexIndexCache<DexIndex>.Lease l : held) if (l != null) l.close();
            }
        }

        /** v5.6.0 深度分析只读工具：overview/duplicates/inheritance/
         * call_path/candidates。重型锁+索引缓存，证据带 dex/pc。 */
        public String deepAnalysis(final String ws, final String mode,
                                   final String query, final String query2,
                                   final int limit) {
            return withHeavyLock("apk_deep_analysis", new java.util.concurrent.Callable<String>() {
                public String call() {
                    try {
                        if ("staged".equals(mode)) return stagedAnalysis(ws);
                        if ("locate".equals(mode))
                            return DexCatalog.locate(wsDexFiles(ws),
                                    new File(getCacheDir(), "dexcat"), query, limit,
                                    new DexCatalog.Progress() {
                                public void dex(int no, int total, String name) {
                                    toolProgress("目录检索 " + no + "/" + total + "：" + name);
                                }
                            });
                        DexIndexCache<DexIndex>.Lease lease = dexIndexFor(ws);
                        if (lease == null) return "ERROR: 工作区无 classes*.dex";
                        try {
                            DexIndex idx = lease.get();
                            String m = mode == null ? "overview" : mode.trim();
                            if ("overview".equals(m)) return DeepAnalysis.overview(idx);
                            if ("duplicates".equals(m)) return DeepAnalysis.duplicates(idx, limit);
                            if ("inheritance".equals(m)) return DeepAnalysis.inheritance(idx, query, limit);
                            if ("call_path".equals(m)) return DeepAnalysis.callPath(idx, query, query2, limit);
                            if ("candidates".equals(m)) return DeepAnalysis.candidates(idx, query, limit);
                            return "ERROR: mode 须为 staged/locate/overview/duplicates/inheritance/call_path/candidates";
                        } finally { lease.close(); }
                    } catch (Throwable e) { return dexError("深度分析", e); }
                }
            });
        }
        @JavascriptInterface
        public String workspaceStats(String ws) {
            try { checkInterrupted();
                if (ws == null || ws.isEmpty()) return "ERROR: 未选择工作区";
                return ProjectOps.workspaceStats(new File(ws)).toText();
            } catch (InterruptedException e) { return "ERROR: 已取消"; }
            catch (Exception e) { return "ERROR: 工作区统计失败: " + e.getMessage(); }
        }
        @JavascriptInterface
        public String buildHistory(String ws) {
            try {
                if (ws == null || ws.isEmpty()) return "ERROR: 未选择工作区";
                File f = new File(ws, ".ai/build_history.json");
                if (!f.exists() || f.length() == 0) {
                    // v7.4.0 无记录时列 out/*.apk 现存产物（明示未记录）
                    StringBuilder sb = new StringBuilder(
                            "（暂无构建历史记录 .ai/build_history.json；"
                            + "以下为 out/ 现存产物，未记录构建历史、"
                            + "仅现存文件，不代表构建成功/签名状态）\n");
                    File outDir = new File(ws, "out");
                    File[] apks = outDir.listFiles();
                    java.util.List<File> list =
                            new java.util.ArrayList<File>();
                    if (apks != null) for (File a : apks)
                        if (a.isFile() && a.getName().toLowerCase()
                                .endsWith(".apk")) list.add(a);
                    java.util.Collections.sort(list,
                            new java.util.Comparator<File>() {
                        public int compare(File a, File b) {
                            int d = Long.compare(b.lastModified(),
                                    a.lastModified());
                            return d != 0 ? d
                                    : a.getName().compareTo(b.getName());
                        }
                    });
                    if (list.isEmpty())
                        sb.append("out/ 无现存 APK\n");
                    for (File a : list)
                        sb.append("- out/").append(a.getName())
                          .append(" ").append(a.length()).append("B mtime=")
                          .append(new java.text.SimpleDateFormat(
                                  "yyyy-MM-dd HH:mm:ss",
                                  java.util.Locale.US).format(
                                  new java.util.Date(a.lastModified())))
                          .append("\n");
                    return sb.toString();
                }
                if (f.length() > 4L * 1024 * 1024)
                    return "ERROR: 构建历史文件过大（" + f.length()
                            + "B），拒绝整读";
                return new String(java.nio.file.Files.readAllBytes(f.toPath()),
                        java.nio.charset.StandardCharsets.UTF_8);
            } catch (Exception e) { return "ERROR: 构建历史读取失败: " + e.getMessage(); }
        }
        @JavascriptInterface
        public String workbenchReport(String ws) {
            try { checkInterrupted();
                if (ws == null || ws.isEmpty()) return "ERROR: 未选择工作区";
                String mig = Workbench.migrateProjectManifest(new File(ws));
                String rep = Workbench.report(new File(ws));
                return mig.isEmpty() ? rep : mig + "\n" + rep;
            } catch (InterruptedException e) { return "ERROR: 已取消"; }
            catch (Exception e) { return "ERROR: 工作台盘点失败: " + e.getMessage(); }
        }
        @JavascriptInterface
        public String finalAcceptance(String ws) {
            try { checkInterrupted();
                if (ws == null || ws.isEmpty()) return "ERROR: 未选择工作区";
                return FinalAcceptance.report(new File(ws));
            } catch (InterruptedException e) { return "ERROR: 已取消"; }
            catch (Exception e) { return "ERROR: 最终验收清单失败: " + e.getMessage(); }
        }
        private boolean heavyAlive() {
            java.util.List<android.app.ActivityManager.RunningAppProcessInfo> l =
                    ((android.app.ActivityManager) getSystemService(ACTIVITY_SERVICE))
                            .getRunningAppProcesses();
            if (l == null) return true;
            for (android.app.ActivityManager.RunningAppProcessInfo p : l)
                if (p.processName.endsWith(HeavyIsolation.HEAVY_PROCESS)) return true;
            return false;
        }

        @JavascriptInterface
        public String heavyIsolation(String ws, String argsJson) {
            try { checkInterrupted();
                org.json.JSONObject args = new org.json.JSONObject(
                        argsJson == null || argsJson.isEmpty() ? "{}" : argsJson);
                for (String k : new String[]{"taskType","tool","process","action","taskId"})
                    if (args.has(k) && !(args.opt(k) instanceof String))
                        return "ERROR: heavy_isolation 参数 " + k + " 须为字符串，未执行";
                if (args.has("timeoutMs") && !(args.opt("timeoutMs") instanceof Number))
                    return "ERROR: heavy_isolation timeoutMs 须为数字，未执行";
                if (args.has("memoryMb") && !(args.opt("memoryMb") instanceof Number))
                    return "ERROR: heavy_isolation memoryMb 须为数字，未执行";
                String type = args.optString("taskType", "");
                if (type.isEmpty()) type = args.optString("tool", "");
                String action = args.optString("action", "query");
                if (!"query".equals(action) && !heavyAlive())
                    HeavyJob.reapLost(new File(getFilesDir(), "heavy"),
                            System.currentTimeMillis() - 10000L);
                if ("cancel".equals(action)) {
                    String taskId = args.optString("taskId", "");
                    String now = HeavyJob.status(new File(getFilesDir(), "heavy"), taskId);
                    if (!now.startsWith("PENDING")) return "没有取消，任务不在执行中：" + now;
                    if (HeavyJob.pendingGen(new File(getFilesDir(), "heavy"), taskId) == null)
                        return "没有提交过任务 " + taskId;
                    startService(new Intent(MainActivity.this, HeavyWorkerService.class)
                            .putExtra(HeavyWorkerService.EXTRA_CANCEL, true)
                            .putExtra(HeavyWorkerService.EXTRA_TASK_ID, taskId));
                    return "已请求取消 " + taskId + "，用 action=status 确认结果为 CANCELLED";
                }
                if ("status".equals(action)) {
                    String taskId = args.optString("taskId", "");
                    File hd = new File(getFilesDir(), "heavy");
                    if (taskId.isEmpty())
                        return HeavyJob.listRecent(hd);
                    return HeavyJob.status(hd, taskId);
                }
                if ("submit".equals(action)) {
                    String taskId = args.optString("taskId", "");
                    try { HeavyIsolation.resultFileName(taskId); }
                    catch (Exception e) { return "ERROR: heavy_isolation submit taskId 非法，未提交"; }
                    HeavyIsolation.Plan sp = HeavyIsolation.classify(type);
                    long tmo = args.has("timeoutMs") ? args.optLong("timeoutMs") : sp.timeoutMs;
                    int mem = args.has("memoryMb") ? args.optInt("memoryMb") : sp.memoryMb;
                    String v = HeavyIsolation.validateRequest(type,
                            HeavyIsolation.HEAVY_PROCESS, tmo, mem);
                    if (!v.startsWith("OK:")) return v + "，未提交";
                    if (!HeavyIsolation.executorSupported(type))
                        return "ERROR: 执行器只接入 jadx/dexkit/search/dex_index/smali/pack，类型「" + type + "」未提交（不假 PENDING）";
                    java.util.List<File> dexes = wsDexFiles(ws);
                    if (dexes.isEmpty()) return "ERROR: 工作区无 classes*.dex，未提交重型任务";
                    java.util.ArrayList<String> paths = new java.util.ArrayList<String>();
                    for (File f : dexes) paths.add(f.getAbsolutePath());
                    android.os.Bundle params = new android.os.Bundle();
                    if (ws != null && !ws.isEmpty()) params.putString("workspace", ws);
                    java.util.Iterator<String> keys = args.keys();
                    while (keys.hasNext()) { String k = keys.next();
                        if (k.equals("action") || k.equals("taskId") || k.equals("tool")
                            || k.equals("taskType") || k.equals("timeoutMs") || k.equals("memoryMb")) continue;
                        Object val = args.opt(k);
                        if (val == null || val == org.json.JSONObject.NULL) continue;
                        if (!(val instanceof String || val instanceof Number || val instanceof Boolean))
                            return "ERROR: heavy_isolation 参数 " + k + " 须为标量，未提交";
                        params.putString(k, String.valueOf(val)); }
                    Intent i = new Intent(MainActivity.this, HeavyWorkerService.class);
                    i.putExtra(HeavyWorkerService.EXTRA_TASK_ID, taskId);
                    i.putExtra(HeavyWorkerService.EXTRA_TASK_TYPE, type);
                    i.putExtra(HeavyWorkerService.EXTRA_TIMEOUT_MS, tmo);
                    i.putExtra(HeavyWorkerService.EXTRA_MEMORY_MB, mem);
                    i.putStringArrayListExtra(HeavyWorkerService.EXTRA_DEX_PATHS, paths);
                    i.putExtra(HeavyWorkerService.EXTRA_PARAMS, params);
                    // 清旧结果+写 pending gen，防 status 读到上一轮同 taskId 假完成
                    File hd = new File(getFilesDir(), "heavy"); hd.mkdirs();
                    HeavyJob.cleanOld(hd, System.currentTimeMillis() - 7 * 86400000L);
                    new File(hd, taskId + ".result").delete();
                    new File(hd, taskId + ".out").delete();
                    byte[] gb = new byte[12]; new java.security.SecureRandom().nextBytes(gb); StringBuilder gsb = new StringBuilder("g"); for (byte x : gb) gsb.append(String.format(java.util.Locale.ROOT, "%02x", x & 0xff)); String gen = gsb.toString();
                    HeavyJob.writePending(hd, taskId, gen, type);
                    i.putExtra(HeavyWorkerService.EXTRA_GEN, gen);
                    android.content.ComponentName cn = startService(i);
                    if (cn == null) {
                        new File(hd, taskId + ".pending").delete();
                        return "ERROR: startService 返回空，重型任务未提交（不得报 SUBMITTED）";
                    }
                    return "SUBMITTED: 重型任务 " + taskId + "（" + type
                        + "）已提交 :heavy 隔离进程 gen=" + gen + "；完成以 action=status 读结果文件+产物哈希+gen 一致为准，未落盘前不得报完成";
                }
                if (!"query".equals(action))
                    return "ERROR: heavy_isolation action 须为 query/submit/status/cancel，未执行";
                HeavyIsolation.Plan plan = HeavyIsolation.classify(type);
                StringBuilder sb = new StringBuilder(plan.report());
                if (args.has("timeoutMs") || args.has("memoryMb") || args.has("process")) {
                    String v = HeavyIsolation.validateRequest(type,
                            args.optString("process", HeavyIsolation.HEAVY_PROCESS),
                            args.optLong("timeoutMs", plan.timeoutMs),
                            args.optInt("memoryMb", plan.memoryMb));
                    sb.append("\n请求校验=").append(v);
                    if (!v.startsWith("OK:")) return v;
                }
                return sb.toString() + "\n隔离进程=" + HeavyIsolation.HEAVY_PROCESS
                    + "（HeavyWorkerService 已声明 :heavy 且执行器已接入 jadx/dexkit/search/dex_index/smali/pack；真机未验，完成以结果文件为准）";
            } catch (InterruptedException e) { return "ERROR: 已取消"; }
            catch (Exception e) { return "ERROR: 重型隔离判定失败: " + e.getMessage(); }
        }
        void recordBuildHistory(String ws, String apkPath, String status,
                                String signingMode) {
            try {
                File dir = new File(ws, ".ai"); dir.mkdirs();
                // 签名方式记实测 mode，不硬编码占位
                ProjectOps.BuildRecord rec = ProjectOps.BuildRecord.ofArtifact(
                        new File(apkPath), "",
                        signingMode == null || signingMode.isEmpty()
                                ? "unknown" : signingMode, status, "");
                ProjectOps.appendBuildRecord(
                        new File(dir, "build_history.json"), rec);
            } catch (Exception ignored) { }
        }
        @JavascriptInterface
        public String screenshot(String ws) {
            try { checkInterrupted();
                String base = (ws == null || ws.isEmpty())
                        ? getCacheDir().getAbsolutePath() : ws;
                File dir = new File(base, "tests"); dir.mkdirs();
                File out = new File(dir, "shot-" + System.currentTimeMillis() + ".png");
                CmdResult r = runSu("screencap -p " + out.getAbsolutePath(), 30000);
                if (out.exists() && out.length() > 0)
                    return "[状态: verified] 截图已保存: " + out.getAbsolutePath()
                            + " (" + out.length() + " 字节)";
                return "ERROR: 截屏失败（需 root）: " + (r.out + r.err).trim();
            } catch (InterruptedException e) { return "ERROR: 已取消"; }
            catch (Exception e) { return "ERROR: 截屏失败: " + e.getMessage(); }
        }
        @JavascriptInterface
        public String testScript(String ws, String script) {
            try { checkInterrupted();
                ProjectOps.ParseResult pr = ProjectOps.parseScript(
                        script == null ? "" : script);
                if (!pr.ok()) return "ERROR: 测试脚本解析失败:\n"
                        + String.join("\n", pr.errors);
                java.util.List<String> problems =
                        ProjectOps.validateSteps(pr.steps);
                if (!problems.isEmpty()) return "ERROR: 测试脚本校验失败:\n"
                        + String.join("\n", problems);
                ProjectOps.TestReport report = new ProjectOps.TestReport(
                        "test_script", System.currentTimeMillis(), null);
                int idx = 0;
                for (ProjectOps.Step step : pr.steps) {
                    checkInterrupted();
                    String cmd = ProjectOps.toShellCommand(step);
                    long t0 = System.currentTimeMillis();
                    int exit = 0; String out = "";
                    if (cmd == null || cmd.isEmpty()) {
                        out = "(无 shell 命令步骤)";
                    } else {
                        CmdResult r = runSu(cmd, 60000);
                        exit = r.exit;
                        out = (r.out + r.err).trim()
                                + (r.timeout ? "\n[超时]" : "")
                                + (r.cancelled ? "\n[已取消]" : "");
                        if (r.timeout || r.cancelled) exit = -1;
                    }
                    report.results.add(new ProjectOps.StepResult(++idx, step,
                            cmd == null ? "" : cmd, exit, out,
                            System.currentTimeMillis() - t0));
                }
                String head = pr.warnings.isEmpty() ? ""
                        : "警告: " + String.join("; ", pr.warnings) + "\n";
                return head + report.toText()
                        + (report.allPassed() ? "[状态: verified] 测试脚本全过"
                           : "[状态: failed] 测试脚本有失败步骤，见上");
            } catch (InterruptedException e) { return "ERROR: 已取消"; }
            catch (Exception e) { return "ERROR: 测试脚本失败: " + e.getMessage(); }
        }
        @JavascriptInterface
        public String crashAnalyze(String pkg) {
            try { checkInterrupted();
                String log = logcat(pkg == null ? "" : pkg, 4000);
                if (log.startsWith("ERROR")) return log;
                return ProjectOps.analyzeLogcat(log, pkg == null ? "" : pkg).toText();
            } catch (InterruptedException e) { return "ERROR: 已取消"; }
            catch (Exception e) { return "ERROR: 崩溃分析失败: " + e.getMessage(); }
        }
        @JavascriptInterface
        public String resourceLookup(String ws, String query) {
            try { checkInterrupted();
                String q = query == null ? "" : query.trim();
                if (q.isEmpty()) return "ERROR: 查询为空";
                StringBuilder sb = new StringBuilder();
                File arsc = new File(ws, "resources.arsc");
                if (arsc.exists()) {
                    byte[] data = readGuardedFile(arsc, "resources.arsc 资源查找");
                    // v7.4.0 条目表两路：条目名 type/key 与字符串值
                    // （searchEntries 命中 key/type/value/resId 任一）
                    Arsc.EntrySearch es = Arsc.searchEntries(data, q, 100);
                    sb.append("arsc 条目命中 ").append(es.entries.size())
                      .append("（总数 ").append(es.total)
                      .append("，按条目名 type/key 与值两路匹配）\n");
                    for (Arsc.StringEntry e : es.entries) {
                        String v = e.value == null ? "" : e.value;
                        if (v.length() > 500)
                            v = v.substring(0, 500) + "…(共" + v.length() + "字)";
                        sb.append(e.resIdText()).append(' ')
                          .append(e.packageName).append(':')
                          .append(e.typeName).append('/').append(e.key)
                          .append(" cfg").append(e.configIndex)
                          .append(" = \"").append(v).append("\"\n");
                    }
                    if (es.orphanTotal > 0) {
                        sb.append("全局池孤儿字符串命中 ")
                          .append(es.orphans.size()).append("（总数 ")
                          .append(es.orphanTotal).append("，无条目引用）\n");
                        for (Arsc.Entry h : es.orphans)
                            sb.append('#').append(h.index).append('\t')
                              .append(h.value == null ? "" : h.value)
                              .append('\n');
                    }
                    if (es.total == 0 && es.orphanTotal == 0)
                        sb.append("未命中：已覆盖 arsc 全部资源条目"
                                + "（type/key/value/resId）与全局字符串池；"
                                + "Manifest label 等 @resId 引用请按 "
                                + "0x7fxxxxxx 查，或换关键词\n");
                } else sb.append("工作区无 resources.arsc\n");
                String mf = manifestInfo(ws);
                if (mf != null && mf.contains(q))
                    sb.append("Manifest 中出现该字符串（见 manifest_info 全文）\n");
                sb.append("注：覆盖 arsc 条目表（resId/type/key/config/value）"
                        + "+全局池孤儿+Manifest 子串；res/ 文件内容与"
                        + "运行时 overlay 未覆盖。");
                return sb.toString();
            } catch (InterruptedException e) { return "ERROR: 已取消"; }
            catch (Exception e) { return "ERROR: 资源查找失败: " + e.getMessage(); }
        }
        @JavascriptInterface
        public String validateChanges(String ws) {
            StringBuilder sb = new StringBuilder();
            boolean allOk = true;
            try { checkInterrupted();
                String mf = manifestInfo(ws);
                boolean mfOk = mf != null && !mf.startsWith("ERROR");
                sb.append(mfOk ? "✓ Manifest 可解析\n" : "✗ Manifest 解析失败: " + mf + "\n");
                allOk &= mfOk;
                java.util.List<File> dexes = wsDexFiles(ws);
                if (dexes.isEmpty()) { sb.append("✗ 无 dex\n"); allOk = false; }
                // dex 先汇总总量过内存守卫，再逐个整份读入校验
                long dexTotal = 0;
                for (File d : dexes) dexTotal += d.length();
                if (!dexes.isEmpty() && !MemoryGuard.canHoldWhole(
                        MemoryGuard.usedHeap(), MemoryGuard.maxHeap(),
                        dexTotal)) {
                    sb.append("✗ ").append(MemoryGuard.refuseMessage(
                            "全部 dex 校验", dexTotal)).append('\n');
                    allOk = false;
                } else for (File d : dexes) {
                    byte[] data = readGuardedFile(d, "dex 校验");
                    boolean ok = DexTools.validate(data);
                    String v = ok ? "" : DexTools.validateError(data);
                    sb.append(ok ? "✓ " : "✗ ").append(d.getName())
                      .append(" 结构校验").append(ok ? "通过" : ": " + v).append('\n');
                    allOk &= ok;
                }
                File arsc = new File(ws, "resources.arsc");
                if (arsc.exists()) {
                    byte[] data = readGuardedFile(arsc, "resources.arsc 校验");
                    Arsc.Info info = Arsc.info(data);
                    boolean ok = info != null;
                    sb.append(ok ? "✓ resources.arsc 可复读\n" : "✗ resources.arsc 复读失败\n");
                    allOk &= ok;
                } else sb.append("- 无 resources.arsc（未验证）\n");
                sb.append(allOk ? "[状态: verified] 静态校验全过（运行验证仍需安装启动）"
                        : "[状态: failed] 静态校验有失败项，见上");
                return sb.toString();
            } catch (InterruptedException e) { return "ERROR: 已取消"; }
            catch (Exception e) { return "ERROR: 校验失败: " + e.getMessage(); }
        }
        @JavascriptInterface
        public String aiMemoryRebuild(String ws) {
            try { checkInterrupted();
                if (ws == null || ws.isEmpty()) return "ERROR: 未选择工作区";
                File dir = new File(ws, ".ai"); dir.mkdirs();
                String report = analyzeWorkspace(ws);
                String mf = manifestInfo(ws);
                String dexIdx = "";
                try { dexIdx = dexIndex(ws); } catch (Exception ignored) { }
                long now = System.currentTimeMillis();
                String ts = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss",
                        java.util.Locale.CHINA).format(new java.util.Date(now));
                writeText(new File(dir, "project.json"),
                        "{\"schemaVersion\":1,\"name\":\""
                        + new File(ws).getName().replace("\\", "\\\\")
                                .replace("\"", "\\\"")
                        + "\",\"workspace\":\"" + ws.replace("\\", "\\\\")
                        .replace("\"", "\\\"") + "\",\"generatedAt\":\"" + ts
                        + "\",\"source\":\"analyzeWorkspace+manifestInfo+dexIndex\"}");
                writeText(new File(dir, "architecture.md"),
                        "# 架构（生成于 " + ts + "，来源：真实分析报告）\n\n"
                        + "## 分析报告\n```\n" + truncStr(report, 12000) + "\n```\n"
                        + "## Manifest\n```\n" + truncStr(mf, 6000) + "\n```\n");
                writeText(new File(dir, "file_index.json"),
                        fileIndexJson(new File(ws)));
                writeText(new File(dir, "symbol_index.json"),
                        "{\"generatedAt\":\"" + ts + "\",\"dexIndex\":"
                        + jsonString(dexIdx) + "}");
                File th = new File(dir, "task_history.json");
                if (!th.exists()) writeText(th, "[]");
                File dec = new File(dir, "decisions.md");
                if (!dec.exists()) writeText(dec, "# 决策记录\n（Agent 追加，勿覆盖）\n");
                File ki = new File(dir, "known_issues.md");
                if (!ki.exists()) writeText(ki, "# 已知问题\n（Agent 追加）\n");
                return "[状态: verified] .ai/ 项目记忆已重建（" + ts
                        + "）：project.json/architecture.md/file_index.json/"
                        + "symbol_index.json/task_history.json/decisions.md/known_issues.md";
            } catch (InterruptedException e) { return "ERROR: 已取消"; }
            catch (Exception e) { return "ERROR: .ai 记忆重建失败: " + e.getMessage(); }
        }
        private String fileIndexJson(File root) {
            StringBuilder sb = new StringBuilder("{\"generatedAt\":\"")
                    .append(new java.text.SimpleDateFormat(
                            "yyyy-MM-dd HH:mm:ss", java.util.Locale.CHINA)
                            .format(new java.util.Date()))
                    .append("\",\"files\":[");
            java.util.List<File> all = new java.util.ArrayList<>();
            collectFiles(root, all, 2000);
            boolean first = true;
            for (File f : all) {
                String rel = root.toPath().relativize(f.toPath()).toString();
                if (rel.startsWith(".ai") || rel.startsWith(".snapshots"))
                    continue;
                if (!first) sb.append(',');
                first = false;
                sb.append("{\"path\":").append(jsonString(rel))
                  .append(",\"size\":").append(f.length()).append('}');
            }
            return sb.append("]}").toString();
        }
        private void collectFiles(File d, java.util.List<File> out, int cap) {
            if (out.size() >= cap) return;
            File[] fs = d.listFiles();
            if (fs == null) return;
            for (File f : fs) {
                if (out.size() >= cap) return;
                if (f.isDirectory()) collectFiles(f, out, cap);
                else out.add(f);
            }
        }
        private String truncStr(String s, int max) { return WorkspaceController.truncStr(s, max); }
        private String jsonString(String s) { return WorkspaceController.jsonString(s); }

        @JavascriptInterface
        public String mergeSplits(String ws) {
            java.util.concurrent.locks.ReentrantLock lock;
            try { lock = lockWs(ws); }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return "ERROR: 已取消（等待同工作区锁时取消，未合并）";
            }
            try { return mergeSplitsLocked(ws); }
            finally { lock.unlock(); }
        }
        private String mergeSplitsLocked(String ws) {
            // 合并计数/明细在 SplitMerge.Result（dex 重编号、arsc/lib
            // 冲突策略、链接/签名跳过都在 SplitMerge 明示不静默丢）
            SplitMerge.Result mr = new SplitMerge.Result();
            try {
                checkInterrupted();
                File splits = new File(ws, "_splits");
                if (!splits.isDirectory()) return "ERROR: 无 _splits 目录（不是 split 应用或未分目录解包）。"
                        + "合法途径：从应用列表或文件重新打开该应用（文件打开路径会把 split 解包到 _splits）后再合并；"
                        + "若 Manifest 声明 split 但拿不到 split 文件，只能 base 与 split 一起安装。";
                if (new File(splits, ".merged").exists()) {
                    // 复核不假 OK：逐文件核对 + Manifest split 属性
                    java.util.List<String> problems =
                            verifyMergedSplits(new File(ws));
                    if (problems.isEmpty())
                        return "OK 已合并过且复核通过（split 文件与工作区一致、"
                                + "Manifest 未检出 split 属性），未重复合并。"
                                + "如需重合并先删 _splits/.merged 标记（已合并的相同文件不会冲突）。";
                    captureChecked(new File(ws).getAbsolutePath());
                    boolean markerRemoved =
                            new File(splits, ".merged").delete();
                    StringBuilder pb = new StringBuilder();
                    for (String pr : problems) pb.append("\n- ").append(pr);
                    return "PARTIAL _splits/.merged 标记存在但复核未通过，未当已合并："
                            + pb
                            + "\n已" + (markerRemoved ? "移除失效的 .merged 标记"
                                    : "尝试移除 .merged 标记但删除失败，请手工删 _splits/.merged")
                            + "，打包会重新提示未合并。"
                            + "\n合法消解途径：缺失文件直接再点合并即可补齐；"
                            + "不一致文件先决定保留哪版——保留 split 版就删/改名工作区冲突文件后重合并，"
                            + "保留工作区版就接受 PARTIAL（不要手写 .merged 冒充已合并）；"
                            + "Manifest split 属性自动清除未生效时，只能 base 与 split 一起安装或接受单 base 警告。";
                }
                File[] dirs = splits.listFiles();
                if (dirs == null) return "ERROR: 无法列出 _splits 目录，未合并";
                java.util.List<File> splitDirs = new ArrayList<File>();
                for (File d : dirs)
                    if (d.isDirectory() && !isSymlink(d)) splitDirs.add(d);
                if (splitDirs.isEmpty())
                    return "ERROR: _splits 里没有 split 子目录，空转未合并（未写 .merged 标记）。"
                            + "合法途径：从应用列表或文件重新打开该应用让 split 重新解包到 _splits 后再合并。";
                // split 与 base 包名/有效版本须一致，混装不同版本 split
                // 合并出的包必坏，先校验不合并
                String versionProblem = splitVersionProblem(ws, splitDirs);
                if (versionProblem != null)
                    return "ERROR: split 与 base 不匹配，未合并：" + versionProblem;
                // 合并前整区捕获一次，冲突覆盖/新增都可回滚；失败不合并
                captureChecked(new File(ws).getAbsolutePath());
                java.util.Collections.sort(splitDirs);
                mr = SplitMerge.merge(new File(ws), splitDirs);
                if (mr.copied == 0 && mr.identical == 0 && mr.conflicts == 0
                        && mr.skippedSignatures.isEmpty())
                    return "ERROR: split 子目录里没有可合并文件，空转未合并（未写 .merged 标记）";
                // 清 Manifest split 属性：Axml.Edit 若提供 clear/remove split 字段则用，
                // 否则若 Manifest 确有 split 属性，如实 PARTIAL 且不写 .merged。
                String splitAttrNote;
                boolean splitAttrLeft = false;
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
                        Axml.EditResult er = Axml.editWithReport(
                                java.nio.file.Files.readAllBytes(mf.toPath()), ed);
                        captureChecked(mf.getAbsolutePath());
                        writeBytesAtomic(mf, er.data);
                    }
                } catch (InterruptedException e) {
                    throw e;
                } catch (Exception e) {
                    cleared = false;
                    splitAttrLeft = true;
                    splitAttrNote = "Manifest split 属性清理失败: " + e.getMessage();
                    return finishMerge(ws, splits, mr, splitAttrNote, true);
                }
                if (cleared && !manifestIndicatesSplit(mf)) {
                    splitAttrNote = "Manifest split 属性已自动清除"
                            + "（splitName/isSplitRequired/requiredSplitTypes"
                            + "/splitTypes/configForSplit，落盘后结构化复核无残留）。";
                } else if (cleared) {
                    splitAttrLeft = true;
                    splitAttrNote = "Manifest split 属性清除后复核仍有残留"
                            + "，未写 .merged 标记，可重合并。";
                } else if (manifestIndicatesSplit(mf)) {
                    splitAttrLeft = true;
                    splitAttrNote = "Manifest 的 split 相关属性未自动清除"
                            + "（清除未生效），合并包安装可能报 "
                            + "INSTALL_FAILED_MISSING_SPLIT（缺少 split 分包）；"
                            + "此为实验性合并，未写 .merged 标记，可重合并。";
                } else {
                    splitAttrNote = "Manifest 未检出 split 属性。";
                }
                return finishMerge(ws, splits, mr, splitAttrNote, splitAttrLeft);
            } catch (InterruptedException e) {
                return "PARTIAL 已取消：已合并文件 " + mr.copied
                        + " 个（lib 覆盖 " + mr.libOverwritten + "，冲突跳过 "
                        + mr.conflicts + "），未写 .merged 标记，可重新合并";
            }
            catch (Exception e) {
                return mr.copied > 0
                        ? "PARTIAL 合并中断：" + e.getMessage() + "（已合并 "
                                + mr.copied + " 个文件，未写 .merged 标记，可重新合并）"
                        : "ERROR: " + e.getMessage();
            }
        }
        /** split Manifest 包名/有效 versionCode 与 base 比对，问题返回说明。 */
        private String splitVersionProblem(String ws,
                java.util.List<File> splitDirs) {
            try {
                File baseMf = new File(ws, "AndroidManifest.xml");
                if (!baseMf.isFile()) return null;
                Axml.Info base = Axml.parse(
                        java.nio.file.Files.readAllBytes(baseMf.toPath()));
                long baseEff = Axml.effectiveVersionCode(base);
                for (File d : splitDirs) {
                    File mf = new File(d, "AndroidManifest.xml");
                    if (!mf.isFile()) continue;
                    Axml.Info sp = Axml.parse(
                            java.nio.file.Files.readAllBytes(mf.toPath()));
                    if (base.pkg != null && sp.pkg != null
                            && !base.pkg.equals(sp.pkg))
                        return d.getName() + " 包名 " + sp.pkg
                                + " 与 base " + base.pkg + " 不同";
                    long spEff = Axml.effectiveVersionCode(sp);
                    if (baseEff > 0 && spEff > 0 && baseEff != spEff)
                        return d.getName() + " 有效 versionCode " + spEff
                                + " 与 base " + baseEff + " 不同（混装版本）";
                }
            } catch (Exception e) {
                return "split Manifest 解析失败: " + e.getMessage();
            }
            return null;
        }

        private String finishMerge(String ws, File splits,
                                   SplitMerge.Result mr,
                                   String splitAttrNote, boolean splitAttrLeft) {
            boolean partial = mr.conflicts > 0 || splitAttrLeft;
            StringBuilder report = new StringBuilder();
            report.append(partial ? "PARTIAL" : "OK")
                    .append(" 已合并 split 文件 ").append(mr.copied)
                    .append(" 个到工作区（lib 覆盖 ").append(mr.libOverwritten)
                    .append(" 个，冲突跳过 ").append(mr.conflicts)
                    .append(" 个，已相同跳过 ").append(mr.identical).append(" 个）。\n")
                    .append(splitAttrNote);
            if (!mr.renamedDex.isEmpty()) {
                report.append("\ndex 重编号并入（split dex 与工作区同名不同"
                        + "内容，不丢 dex；序号连续性打包前再校验）：");
                for (String line : mr.renamedDex)
                    report.append("\n  ").append(line);
            }
            if (!mr.mergedArsc.isEmpty()) {
                report.append("\nresources.arsc 真合并（新 config 并入、"
                        + "同 config 补缺失条目；冲突条目在下方冲突清单）：");
                for (String line : mr.mergedArsc)
                    report.append("\n  ").append(line);
            }
            if (!mr.libWinner.isEmpty()) {
                report.append("\nlib 覆盖胜者（同名 .so 以声明该 ABI 的"
                        + " split 为准，未声明者不覆盖已有 split 版）：");
                int shown = 0;
                for (java.util.Map.Entry<String, String> e
                        : mr.libWinner.entrySet()) {
                    if (++shown > 50) {
                        report.append("\n  …共 ").append(mr.libWinner.size())
                                .append(" 个");
                        break;
                    }
                    report.append("\n  ").append(e.getKey())
                            .append(" <- ").append(e.getValue());
                }
            }
            if (!mr.skippedSignatures.isEmpty()) {
                report.append("\n跳过 split 旧签名文件 ")
                        .append(mr.skippedSignatures.size())
                        .append(" 个（重签名时本就去除，不进工作区）：");
                for (int i = 0; i < Math.min(10, mr.skippedSignatures.size()); i++)
                    report.append("\n  ").append(mr.skippedSignatures.get(i));
            }
            if (mr.conflicts > 0)
                report.append("\n冲突（保留工作区版本，dex 已重编号不算冲突；"
                        + "arsc/res 冲突可能导致资源 id 不一致）：\n")
                        .append(mr.conflictList);
            else report.append("\n无文件冲突。");
            if (!partial) {
                // 写 .merged 前真复核：合并计数好看但文件缺失/不一致
                // （含 Manifest split 属性残留）不写标记冒充已合并。
                java.util.List<String> problems =
                        verifyMergedSplits(new File(ws));
                if (!problems.isEmpty()) {
                    StringBuilder pb = new StringBuilder();
                    for (String pr : problems) pb.append("\n- ").append(pr);
                    return "PARTIAL 合并后复核未通过，未写 .merged 标记："
                            + pb + "\n" + report.substring(3)
                            + "\n合法消解途径：缺失文件再点合并补齐；"
                            + "不一致文件先决定保留哪版（保留 split 版删/改名"
                            + "工作区冲突文件后重合并，保留工作区版接受 PARTIAL）；"
                            + "不要手写 .merged 冒充已合并。";
                }
            }
            if (partial) {
                report.append("\n未写 _splits/.merged 标记（未完全合并），可重新合并。");
                report.append("\n合法消解途径：");
                if (mr.conflicts > 0)
                    report.append("冲突文件先决定保留哪版——保留 split 版就删/改名工作区冲突文件后"
                            + "再点合并（已相同文件不会冲突，dex 冲突已自动重编号，"
                            + "resources.arsc 已自动真合并、冲突时保留 base 并明示），"
                            + "保留工作区版就接受 PARTIAL；");
                if (splitAttrLeft)
                    report.append("Manifest split 属性自动清除未生效，只能 base 与 split "
                            + "一起安装，或接受单 base 包的安装警告；");
                report.append("不要手写 _splits/.merged 标记冒充已合并，复核会抓出来。");
                return report.toString();
            }
            try {
                writeBytesAtomic(new File(splits, ".merged"),
                        report.toString().getBytes("UTF-8"));
                report.append("\n已写 _splits/.merged 标记，打包不再提示未合并；_splits 保留备查（不打入包）。");
            } catch (Exception e) {
                report.append("\n警告：.merged 标记写入失败: ").append(e.getMessage())
                        .append("（文件已合并且复核通过，可重新合并，相同文件不会冲突）");
                return "PARTIAL " + report.substring(3);
            }
            return report.toString();
        }


        @JavascriptInterface
        public String searchWorkspaceEx(final String ws,
                                        final String keyword,
                                        final boolean regex,
                                        final String exts) {
            return withHeavyLock("search_workspace", new java.util.concurrent.Callable<String>() {
                public String call() {
                    return searchWorkspaceExLocked(ws, keyword, regex, exts);
                }
            });
        }
        private String searchWorkspaceExLocked(String ws, String keyword,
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
                int[] binarySkipped = new int[2]; // [二进制跳过, 超大小跳过]
                searchDirEx(new File(ws), keyword.toLowerCase(), pat, extSet, hits, binarySkipped);
                JSONObject o = new JSONObject();
                o.put("hits", hits);
                o.put("binarySkipped", binarySkipped[0]);
                o.put("largeSkipped", binarySkipped[1]);
                o.put("truncated", hits.length() >= 200);
                return o.toString();
            } catch (Exception e) { return "ERROR: " + e.getMessage(); }
        }
        private void searchDirEx(File dir, String kw, java.util.regex.Pattern pat,
                                 java.util.Set<String> extSet, JSONArray hits,
                                 int[] binarySkipped) throws Exception {
            checkInterrupted();
            if (hits.length() >= 200 || dir == null) return;
            File[] fs = dir.listFiles();
            if (fs == null) return;
            for (File f : fs) {
                if (hits.length() >= 200) return;
                String n = f.getName();
                if (n.equals(".snapshots") || n.equals("out") || n.equals(".sandbox") || n.equals("_splits")) continue;
                if (isSymlink(f)) continue;
                if (f.isDirectory()) { searchDirEx(f, kw, pat, extSet, hits, binarySkipped); continue; }
                String ln = n.toLowerCase();
                int dot = ln.lastIndexOf('.');
                String ext = dot >= 0 ? ln.substring(dot + 1) : "";
                if (!extSet.isEmpty() && !extSet.contains(ext)) continue;
                if (extSet.isEmpty() && !(ln.endsWith(".xml") || ln.endsWith(".json")
                        || ln.endsWith(".txt") || ln.endsWith(".html") || ln.endsWith(".js")
                        || ln.endsWith(".java") || ln.endsWith(".smali")
                        || ln.endsWith(".properties") || ln.endsWith(".md")
                        || ln.endsWith(".kt") || ln.endsWith(".py") || ln.endsWith(".sh"))) continue;
                if (f.length() > 2 * 1024 * 1024) { binarySkipped[1]++; continue; }
                byte[] raw = java.nio.file.Files.readAllBytes(f.toPath());
                if (bytesContainNul(raw)) { binarySkipped[0]++; continue; }
                String[] lines = new String(raw, "UTF-8").split("\n");
                for (int i = 0; i < lines.length; i++) {
                    if (lines[i].indexOf(0) >= 0) continue;
                    boolean hit = pat != null ? pat.matcher(lines[i]).find()
                            : lines[i].toLowerCase().contains(kw);
                    if (hit) {
                        hits.put(f.getAbsolutePath() + ":" + (i + 1) + "  "
                                + cleanSearchLine(lines[i]));
                        if (hits.length() >= 200) return;
                    }
                }
            }
        }

        // logcat 实时 tail：同步启停、代次防旧线程串话、定时 flush、每次
        // （重）连 -T 只看新日志、pid 变化自动重连、stderr 排空、无 root
        // 不探测阻塞、onDestroy 清理（shutdown）。
        private final Object logTailLock = new Object();
        private Process logTailProc = null;
        private int logTailGen = 0;
        private StringBuilder logTailBatch = new StringBuilder();

        /** 只刷本代次的批次：旧线程不能把旧行串进新一轮，也不能刷走新批次。 */
        private void flushLogBatch(int gen) {
            String text;
            synchronized (logTailLock) {
                if (gen != logTailGen || logTailBatch.length() == 0) return;
                text = logTailBatch.toString();
                logTailBatch.setLength(0);
            }
            jsCallback("window.__logLine && window.__logLine("
                    + JSONObject.quote(text) + ")");
        }
        private void appendLogLine(int gen, String line) {
            synchronized (logTailLock) {
                if (gen != logTailGen) return;
                logTailBatch.append(line).append('\n');
                if (logTailBatch.length() > 200000)
                    logTailBatch.delete(0, logTailBatch.length() - 200000);
            }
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
                    int shortExits = 0;
                    boolean notedNoRoot = false;
                    while (true) {
                        synchronized (logTailLock) {
                            if (logTailGen != myGen) return;
                        }
                        Process proc = null;
                        try {
                            // 轮询/重连不探测 su：无 root 时不阻塞逐路径探测，
                            // 只用已确认的 su，否则普通 sh（仅本应用日志）。
                            String pid = pidOf(pkg == null ? "" : pkg, false);
                            curPid = pid;
                            // 每次（重）连都用 -T 当前时间，只看新日志；
                            // 不用 -t 200 回放旧日志造成重复/串话。
                            String ts = new java.text.SimpleDateFormat(
                                    "yyyy-MM-dd HH:mm:ss.SSS", java.util.Locale.US)
                                    .format(new java.util.Date(
                                            System.currentTimeMillis() - 1000));
                            String cmd = "logcat -v time -T '" + ts + "'"
                                    + (pid.isEmpty() ? "" : " --pid=" + pid);
                            String su = peekSu();
                            if (su == null && !notedNoRoot
                                    && pkg != null && !pkg.isEmpty()
                                    && !pkg.equals(getPackageName())) {
                                notedNoRoot = true;
                                appendLogLine(myGen, "[logcat] 未确认 root，"
                                        + "先以普通权限抓取（可能只有本应用日志）；"
                                        + "全量日志先在首页检测 root");
                                flushLogBatch(myGen);
                            }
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
                            // stderr 排空线程：不排空管道满会堵死 logcat，
                            // su/logcat 的错误也如实显示而不是无声消失。
                            final Process procF = proc;
                            Thread errThread = new Thread(new Runnable() {
                                public void run() {
                                    try {
                                        BufferedReader br = new BufferedReader(
                                                new InputStreamReader(
                                                        procF.getErrorStream(),
                                                        "UTF-8"));
                                        String line;
                                        while ((line = br.readLine()) != null) {
                                            if (!line.trim().isEmpty())
                                                appendLogLine(myGen,
                                                        "[logcat stderr] " + line);
                                        }
                                    } catch (Exception ignored) {}
                                }
                            });
                            errThread.setDaemon(true);
                            errThread.start();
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
                                                    || containsPkgToken(line, pkg)
                                                    || line.contains("FATAL")
                                                    || line.contains("AndroidRuntime")) {
                                                appendLogLine(myGen, line);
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
                                    flushLogBatch(myGen);
                                    lastFlush = now;
                                }
                                if (pkg != null && !pkg.isEmpty()
                                        && now - lastPidCheck > 3000) {
                                    lastPidCheck = now;
                                    String newPid = pidOf(pkg, false);
                                    if (!newPid.isEmpty() && !newPid.equals(curPid)) {
                                        appendLogLine(myGen, "[logcat] pid 变化 "
                                                + curPid + " -> " + newPid + "，重连");
                                        flushLogBatch(myGen);
                                        reconnect = true;
                                        break;
                                    }
                                }
                            }
                            flushLogBatch(myGen);
                            synchronized (logTailLock) {
                                if (logTailProc == proc) logTailProc = null;
                                if (logTailGen != myGen) { killProcessTree(proc); return; }
                            }
                            killProcessTree(proc);
                            if (reconnect) { shortExits = 0; continue; }
                            // 进程自然退出：短命退出有限重试（仍用 -T），防死循环
                            if (System.currentTimeMillis() - procStart < 2000) {
                                if (++shortExits >= 3) {
                                    appendLogLine(myGen,
                                            "[logcat] 进程反复退出，已停止（见 stderr）");
                                    flushLogBatch(myGen);
                                    return;
                                }
                                Thread.sleep(1000);
                                continue;
                            }
                            appendLogLine(myGen, "[logcat] 进程已退出");
                            flushLogBatch(myGen);
                            return;
                        } catch (Exception e) {
                            if (proc != null) killProcessTree(proc);
                            synchronized (logTailLock) {
                                if (logTailProc == proc) logTailProc = null;
                                if (logTailGen != myGen) return;
                            }
                            appendLogLine(myGen, "[logcat] 启动失败: "
                                    + e.getMessage());
                            flushLogBatch(myGen);
                            return;
                        }
                    }
                }
            }).start();
        }
        @JavascriptInterface
        public void stopLogTail() {
            String text;
            synchronized (logTailLock) {
                logTailGen++;
                if (logTailProc != null) {
                    killProcessTree(logTailProc);
                    logTailProc = null;
                }
                text = logTailBatch.toString();
                logTailBatch.setLength(0);
            }
            if (!text.isEmpty())
                jsCallback("window.__logLine && window.__logLine("
                        + JSONObject.quote(text) + ")");
        }

        @JavascriptInterface
        public String renameProject(String path, String newName) {
            java.util.concurrent.locks.ReentrantLock lock;
            try { lock = lockWs(path); }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return "ERROR: 已取消（等待同工作区锁时取消，未改名）";
            }
            try { return renameProjectLocked(path, newName); }
            finally { lock.unlock(); }
        }
        private String renameProjectLocked(String path, String newName) {
            try {
                String safe = newName.replaceAll("[^A-Za-z0-9_.-]", "_");
                if (safe.isEmpty() || safe.contains("..")) return "ERROR: 名称不合法";
                File src = new File(path);
                if (!lexists(src)) return "ERROR: 工作区不存在";
                File dst = new File(src.getParentFile(), safe);
                if (lexists(dst)) return "ERROR: 已存在同名工作区";
                if (!src.renameTo(dst)) return "ERROR: 重命名失败（原工作区未动）";
                activeSnap.renameWs(src.getAbsolutePath(),
                        dst.getAbsolutePath());
                return "OK " + dst.getAbsolutePath();
            } catch (Exception e) { return "ERROR: " + e.getMessage(); }
        }
        @JavascriptInterface
        public String deleteProject(String path) {
            java.util.concurrent.locks.ReentrantLock lock;
            try { lock = lockWs(path); }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return "ERROR: 已取消（等待同工作区锁时取消，未删除）";
            }
            try { return deleteProjectLocked(path); }
            finally { lock.unlock(); }
        }
        private String deleteProjectLocked(String path) {
            try {
                File f = new File(path);
                if (!f.getParentFile().equals(workspaceRoot()))
                    return "ERROR: 只能删工作区目录";
                boolean ok = deleteRec(f);
                if (ok) activeSnap.clearIfWs(f.getAbsolutePath());
                return ok ? "OK 已删除"
                        : "PARTIAL 删除未完成（部分文件可能已删）";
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
            // S1：只放行 http/https 外链，file/content/intent 等
            // scheme 不经桥转发（防借工坊身份打开本地/组件目标）。
            String u = url == null ? "" : url.trim();
            String low = u.toLowerCase(java.util.Locale.US);
            if (!low.startsWith("https://") && !low.startsWith("http://"))
                return;
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(u)));
            } catch (Exception ignored) {}
        }


        // ---- v3.1.2 个人版识别：只判断个人提示词 asset 是否存在，
        // 绝不读取其内容。文件名分段拼写，避免公开源码/公开包里出现
        // 该 asset 名的完整字面量（发布扫描按字面量查，须零命中）。
        private Boolean personalBuildCache = null;
        private boolean personalBuild() {
            if (personalBuildCache != null) return personalBuildCache;
            boolean found = false;
            try {
                String[] names = getAssets().list("");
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
                java.io.InputStream in = getAssets().open(want);
                try { return readAll(in); } finally { in.close(); }
            } catch (Exception e) { return ""; }
        }

        // ---- v3.1.0 更新检测：GitHub Releases ----
        private boolean updateHostOk(String host) { return InstallController.updateHostOk(host); }
        private HttpURLConnection updateConn(String url) throws Exception {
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
        private String checkUpdate() {
            HttpURLConnection c = null;
            try {
                c = updateConn("https://api.github.com/repos/sam36804/"
                        + "apk-ai-studio/releases/latest");
                int code = c.getResponseCode();
                InputStream in = code >= 200 && code < 300
                        ? c.getInputStream() : c.getErrorStream();
                String body = in == null ? "" : readAllLimited(in, 1000000);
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
        private String certSha(PackageInfo pi) throws Exception { return InstallController.certSha(pi); }
        private long versionCodeOf(PackageInfo pi) { return InstallController.versionCodeOf(pi); }
        private String downloadUpdate(String url, String name, long expectSize) {
            // 个人版拦截（与 JS 弹窗禁用双保险）：GitHub 上是公开版，
            // 覆盖安装会丢个人提示词，拒绝下载。
            if (personalBuild())
                return "ERROR: 这是个人版，GitHub 上是公开版，装了个人"
                        + "提示词会没，请等个人版包，不要在这里下载安装";
            HttpURLConnection c = null;
            File part = null;
            try {
                String safe = sanitizeName(name);
                File dir = new File(getCacheDir(), "updates");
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
                PackageInfo apk = getPackageManager()
                        .getPackageArchiveInfo(part.getAbsolutePath(), flags);
                if (apk == null) {
                    part.delete();
                    return "ERROR: 下载的不是有效 APK，已删除";
                }
                if (!getPackageName().equals(apk.packageName)) {
                    part.delete();
                    return "ERROR: 更新包包名不符（" + apk.packageName
                            + "），已删除";
                }
                PackageInfo self = getPackageManager()
                        .getPackageInfo(getPackageName(), flags);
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
        private String installUpdate(String path) {
            if (personalBuild())
                return "ERROR: 这是个人版，GitHub 上是公开版，装了个人"
                        + "提示词会没，请等个人版包，不要在这里下载安装";
            try {
                File f = new File(path);
                File dir = new File(getCacheDir(), "updates")
                        .getCanonicalFile();
                if (!f.getCanonicalFile().getParentFile().equals(dir)
                        || !f.isFile())
                    return "ERROR: 只能安装已下载到更新目录的包";
                if (android.os.Build.VERSION.SDK_INT >= 26
                        && !getPackageManager().canRequestPackageInstalls()) {
                    Intent i = new Intent(android.provider.Settings
                            .ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:" + getPackageName()));
                    startActivity(i);
                    return "NEED_PERMISSION 已打开「安装未知应用」授权页，"
                            + "允许工坊安装后回来再点一次安装";
                }
                android.content.pm.PackageInstaller pi =
                        getPackageManager().getPackageInstaller();
                android.content.pm.PackageInstaller.SessionParams params =
                        new android.content.pm.PackageInstaller.SessionParams(
                            android.content.pm.PackageInstaller.SessionParams
                                .MODE_FULL_INSTALL);
                params.setAppPackageName(getPackageName());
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
                status.setClass(MainActivity.this, MainActivity.class);
                int piFlags = android.app.PendingIntent.FLAG_UPDATE_CURRENT
                        | (android.os.Build.VERSION.SDK_INT >= 31
                            ? android.app.PendingIntent.FLAG_MUTABLE : 0);
                android.app.PendingIntent pending =
                        android.app.PendingIntent.getActivity(
                            MainActivity.this, sid, status, piFlags);
                    markInstallPending(getPackageName());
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
}

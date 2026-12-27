package com.lvmancang.apkaistudio;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.util.Log;
import android.widget.TextView;
import android.widget.Toast;
import android.view.View;
import android.view.ViewGroup;

import io.github.libxposed.api.XposedModule;

import java.lang.reflect.Method;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 现代 LSPosed 入口（libxposed API 101/102，
 * META-INF/xposed/java_init.list 指向本类）。
 * targetApiVersion=102 时框架不再提供 legacy de.robv API，
 * 故不再保留旧入口，避免 legacy 标记与双入口冲突。
 *
 * 配置主通道 RemotePreferences（框架托管，工坊经 XposedService
 * 写入），Provider 文件通道兜底，两路按 seq 取新；两路皆无
 * fail-closed。INJECTED=模块已加载，BRIDGE_OK=插件实际生效。
 *
 * v3.9.2：onPackageReady 立刻读 RemotePreferences 并 applyConfig
 *（不需要 Context），不再只依赖 Application.attach 回调——attach
 * 时机可能已过或被加固壳影响，错过则配置永不生效（同步已确认
 * 却不弹注入成功 Toast 的可疑根因）。attach 回调保留作 Provider
 * 兜底（及 Provider seq 更新时补应用），seq+pkg 已应用守卫防
 * 重复 hook 方法/重复加 toast 插件。Toast 改 Activity.onResume
 * 后延迟 600ms 用 applicationContext 弹（onCreate 时窗口未显示
 * 易被吞）。
 *
 * v3.9.3：回调门控+身份去重。onPackageReady 先读到远端旧配置
 * 装的 Hook 撤不掉（同步失败 file_only 时远端是旧的），attach
 * 拿到 Provider 新配置后更新「当前生效清单」，method_log/toast/
 * onResume 回调执行时先查 PluginConfig.isCurrent：关掉/删除/
 * 改类/改方法/改文字的旧回调直接放行不生效。去重键改身份键
 * （id+类型+目标+类+方法+toast 文字），改类/方法/文字会重新
 * Hook/重新弹，不再被 id 去重吞掉。配置守卫改 seq+pkg+内容
 * 哈希：同 seq 不同内容（远端旧/文件新）仍应用更新；旧 seq
 * 晚到直接忽略，不让关掉的插件复活。配置缺失 fail-closed 时
 * 清空当前清单，旧回调一并门控。
 */
public class HookEntry extends XposedModule {
    private static final String TAG = "APKStudioHook";
    private static final String SELF = "com.lvmancang.apkaistudio";
    private static final long CONFIG_TIMEOUT_MS = 1500L;
    private boolean activityHooked = false;
    /** 当前生效插件清单（按包；回调门控真相源，applyConfig 更新） */
    private final java.util.Map<String, List<PluginConfig.Plugin>>
            currentByPkg =
            new java.util.HashMap<String, List<PluginConfig.Plugin>>();
    /** 已应用的最新配置序号（按包；旧 seq 晚到忽略，防复活） */
    private final java.util.Map<String, Long> latestSeqByPkg =
            new java.util.HashMap<String, Long>();
    /** 已弹过/已排程的 toast 身份键（改文字=新身份，可再弹一次） */
    private final java.util.Set<String> toastShown =
            new java.util.HashSet<String>();
    /** 已跑 ui_probe 的身份+Activity（每进程每界面只探一次防刷屏） */
    private final java.util.Set<String> uiProbeDone =
            new java.util.HashSet<String>();
    /** 已应用配置守卫：seq|pkg|内容哈希（同内容两路只应用一次；
     *  同 seq 不同内容仍应用，远端旧配置盖不过文件新配置） */
    private final java.util.Set<String> appliedConfigs =
            new java.util.HashSet<String>();
    /** 已 hook 成功的插件身份键（全部重载都成功才记） */
    private final java.util.Set<String> hookedPluginKeys =
            new java.util.HashSet<String>();
    /** 已 hook 成功的单个重载键（身份|类.方法+签名）：部分失败
     *  重试时跳过已成功重载，不重复装拦截器。 */
    private final java.util.Set<String> hookedMethodKeys =
            new java.util.HashSet<String>();
    private String processName = "";
    /** 每包最新配置键（seq|pkg|哈希）：有界重试只重试最新配置，
     *  被新配置取代的旧重试直接放弃，不复活已关插件。 */
    private final java.util.Map<String, String> latestConfigKeyByPkg =
            new java.util.HashMap<String, String>();
    /** 已排程重试键（pkg|配置键）：attach 兜底与重试链不重复排。 */
    private final java.util.Set<String> retryPending =
            new java.util.HashSet<String>();
    /** 悬浮窗录制运行时（v5.1.0） */
    private final RecorderRuntime recorder = new RecorderRuntime(
            new RecorderRuntime.Host() {
        @Override public void log(String msg) { HookEntry.this.log(msg); }
        @Override public boolean isCurrent(String pkg,
                PluginConfig.Plugin p) {
            return HookEntry.this.isCurrent(pkg, p);
        }
        @Override public List<PluginConfig.Plugin> current(String pkg) {
            synchronized (currentByPkg) {
                List<PluginConfig.Plugin> cur = currentByPkg.get(pkg);
                return cur == null
                        ? new java.util.ArrayList<PluginConfig.Plugin>()
                        : new java.util.ArrayList<PluginConfig.Plugin>(cur);
            }
        }
    });
    private boolean recorderHooked = false;

    public HookEntry() {}

    @Override
    public void onModuleLoaded(ModuleLoadedParam param) {
        try {
            processName = param.getProcessName();
            log("[LSPilot] INJECTED module loaded api=" + getApiVersion()
                    + " framework=" + getFrameworkName() + " "
                    + getFrameworkVersion()
                    + " process=" + processName
                    + " pid=" + Process.myPid());
        } catch (Throwable t) {
            try { Log.i(TAG, "[LSPilot] INJECTED module loaded pid="
                    + Process.myPid()); } catch (Throwable ignored) {}
        }
    }

    @Override
    public void onPackageReady(PackageReadyParam param) {
        try {
            final String pkg = param.getPackageName();
            if (pkg == null || SELF.equals(pkg)) return;
            final ClassLoader cl = param.getClassLoader();
            log("[LSPilot] INJECTED package ready pkg=" + pkg
                    + " process=" + processName
                    + " first=" + param.isFirstPackage()
                    + " pid=" + Process.myPid());
            // 立刻读 RemotePreferences 应用（不依赖 Context/attach
            // 时机）；读不到不 fail-closed 定案，attach 时再走
            // Provider 兜底按 seq 取新。
            try {
                String remoteText = readRemoteConfig();
                if (remoteText != null) {
                    log("[LSPilot] INJECTED config seq="
                            + PluginConfig.seqOf(remoteText)
                            + " source=remote-immediate pkg=" + pkg
                            + " pid=" + Process.myPid());
                    applyConfig(remoteText, pkg, cl);
                } else {
                    log("[LSPilot] INJECTED config remote missing at"
                            + " packageReady, waiting attach/provider"
                            + " fallback pkg=" + pkg
                            + " pid=" + Process.myPid());
                }
            } catch (Throwable t) {
                log("[LSPilot] HOOK_FAIL immediate remote config pkg="
                        + pkg + " err=" + t);
            }
            Method attach = Application.class.getDeclaredMethod(
                    "attach", Context.class);
            hook(attach).intercept(chain -> {
                Object result = chain.proceed();
                try {
                    Object arg = chain.getArg(0);
                    if (arg instanceof Context)
                        onAttached((Context) arg, pkg, cl);
                } catch (Throwable t) {
                    log("[LSPilot] HOOK_FAIL attach callback pkg=" + pkg
                            + " err=" + t);
                }
                return result;
            });
        } catch (Throwable t) {
            log("[LSPilot] HOOK_FAIL register attach hook failed err=" + t);
        }
    }

    private static final class ProviderResult {
        boolean reachable = false;
        String text = null;
    }

    private void onAttached(Context ctx, String pkg, ClassLoader cl) {
        String remoteText = readRemoteConfig();
        ProviderResult pr;
        try {
            pr = queryConfigWithTimeout(ctx);
        } catch (Throwable t) {
            pr = new ProviderResult();
            log("[LSPilot] INJECTED config provider query failed pkg="
                    + pkg + " err=" + t.getClass().getSimpleName());
        }
        String text = PluginConfig.chooseConfig(
                remoteText, pr.text, pr.reachable);
        if (text == null) {
            // fail-closed 且清当前清单：packageReady 若已按远端旧
            // 配置装了 Hook，回调门控让它不再生效。
            clearCurrent(pkg);
            log("[LSPilot] INJECTED config missing "
                    + "(RemotePreferences+Provider), no probe enabled"
                    + " (fail-closed; open studio plugin center once,"
                    + " ensure module enabled) remoteSeq="
                    + PluginConfig.seqOf(remoteText)
                    + " providerReachable=" + pr.reachable
                    + " providerSeq=" + PluginConfig.seqOf(pr.text)
                    + " pkg=" + pkg
                    + " pid=" + Process.myPid());
            return;
        }
        log("[LSPilot] INJECTED config seq=" + PluginConfig.seqOf(text)
                + " remote=" + (remoteText != null)
                + " provider=" + pr.reachable
                + " pkg=" + pkg + " pid=" + Process.myPid());
        applyConfig(text, pkg, cl);
    }

    private String readRemoteConfig() {
        try {
            SharedPreferences sp = getRemotePreferences(
                    PluginConfig.PREFS_NAME);
            if (sp == null || !sp.contains(PluginConfig.PREFS_KEY))
                return null;
            return sp.getString(PluginConfig.PREFS_KEY, null);
        } catch (Throwable t) {
            return null;
        }
    }

    private void applyConfig(String text, String pkg, ClassLoader cl) {
        applyConfig(text, pkg, cl, 0);
    }

    private void applyConfig(final String text, final String pkg,
                             final ClassLoader cl, final int attempt) {
        long seq = PluginConfig.seqOf(text);
        // 旧 seq 晚到忽略：新配置已关掉的插件不被旧配置复活。
        synchronized (latestSeqByPkg) {
            Long latest = latestSeqByPkg.get(pkg);
            if (latest != null && seq < latest.longValue()) {
                log("[LSPilot] INJECTED stale config ignored seq=" + seq
                        + " latest=" + latest + " pkg=" + pkg
                        + " pid=" + Process.myPid());
                return;
            }
            latestSeqByPkg.put(pkg, Long.valueOf(seq));
        }
        // 守卫带内容哈希：同 seq 同内容两路只应用一次；同 seq
        // 不同内容（远端旧/文件新）必须再应用更新当前清单。
        String guardKey = seq + "|" + pkg + "|" + text.hashCode()
                + "|" + text.length();
        synchronized (appliedConfigs) {
            if (appliedConfigs.contains(guardKey)) {
                log("[LSPilot] INJECTED config already applied seq="
                        + seq + " pkg=" + pkg
                        + " pid=" + Process.myPid() + " (skip duplicate)");
                return;
            }
            appliedConfigs.add(guardKey);
        }
        synchronized (latestConfigKeyByPkg) {
            latestConfigKeyByPkg.put(pkg, guardKey);
        }
        List<PluginConfig.Plugin> active = PluginConfig.applicable(
                PluginConfig.parse(text), pkg);
        // 先更新当前清单再装 Hook：回调门控以最新配置为准，
        // 旧 Hook（关掉/改类/改文字）从这一刻起不再生效。
        synchronized (currentByPkg) {
            currentByPkg.put(pkg,
                    new java.util.ArrayList<PluginConfig.Plugin>(active));
        }
        if (active.isEmpty()) {
            log("[LSPilot] INJECTED but no enabled plugin for pkg=" + pkg
                    + " pid=" + Process.myPid());
            return;
        }
        boolean anyEffective = false;
        boolean anyFailed = false;
        for (PluginConfig.Plugin p : active) {
            String key = PluginConfig.identityKey(p);
            if (PluginConfig.TYPE_METHOD_LOG.equals(p.type) || PluginConfig.TYPE_METHOD_HOOK.equals(p.type)) {
                if (p.cls.isEmpty() || p.method.isEmpty()) {
                    anyFailed = true;
                    log("[LSPilot] HOOK_FAIL method plugin config incomplete"
                            + " id=" + p.id + " pkg=" + pkg);
                } else if (isHooked(key)) {
                    anyEffective = true;
                    log("[LSPilot] BRIDGE_OK plugin already hooked name="
                            + p.name + " id=" + p.id + " pkg=" + pkg
                            + " pid=" + Process.myPid());
                } else if (hookMethodLog(p, pkg, cl)) {
                    synchronized (hookedPluginKeys) {
                        hookedPluginKeys.add(key);
                    }
                    anyEffective = true;
                    log("[LSPilot] BRIDGE_OK plugin loaded name=" + p.name
                            + " id=" + p.id + " pkg=" + pkg
                            + " pid=" + Process.myPid());
                } else {
                    anyFailed = true;
                }
            } else if (PluginConfig.TYPE_UI_PROBE.equals(p.type)) {
                anyEffective = true;
                log("[LSPilot] BRIDGE_OK plugin loaded name=" + p.name
                        + " id=" + p.id + " type=ui_probe pkg=" + pkg
                        + " pid=" + Process.myPid());
            } else if (PluginConfig.TYPE_RECORDER.equals(p.type)
                    || PluginConfig.TYPE_UI_RULE.equals(p.type)) {
                anyEffective = true;
                log("[LSPilot] BRIDGE_OK plugin loaded name=" + p.name
                        + " id=" + p.id + " type=" + p.type
                        + " pkg=" + pkg + " pid=" + Process.myPid());
            } else if (PluginConfig.TYPE_TOAST.equals(p.type)) {
                anyEffective = true;
                log("[LSPilot] BRIDGE_OK plugin loaded name=" + p.name
                        + " id=" + p.id + " type=toast text="
                        + PluginConfig.toastText(p) + " pkg=" + pkg
                        + " pid=" + Process.myPid());
            } else {
                anyEffective = true;
                log("[LSPilot] BRIDGE_OK plugin loaded name=" + p.name
                        + " id=" + p.id + " pkg=" + pkg
                        + " pid=" + Process.myPid());
            }
        }
        if (anyEffective && !hookActivityOnce(pkg)) anyFailed = true;
        if (anyEffective) hookRecorderOnce(pkg);
        if (anyFailed) {
            // 有插件没 hook 上（如 packageReady 时目标类未就绪）：
            // 撤守卫，attach 兜底同内容可重试；已成功的靠身份
            // 去重不重复 hook/toast。
            synchronized (appliedConfigs) { appliedConfigs.remove(guardKey); }
            log("[LSPilot] INJECTED config apply partial, guard released"
                    + " for attach retry seq=" + seq
                    + " pkg=" + pkg + " pid=" + Process.myPid());
            scheduleHookRetry(text, pkg, cl, guardKey, attempt);
        }
    }

    /** 动态类有界重试：目标类未加载时延迟重应用同一配置，
     *  间隔/上限见 PluginConfig.hookRetryDelayMs；已被新配置
     *  取代则放弃（latestConfigKeyByPkg 不符），防旧配置复活。 */
    private void scheduleHookRetry(final String text, final String pkg,
                                   final ClassLoader cl,
                                   final String guardKey,
                                   final int attempt) {
        final long delay = PluginConfig.hookRetryDelayMs(attempt);
        if (delay < 0) {
            log("[LSPilot] HOOK_FAIL hook retry exhausted attempts="
                    + attempt + " pkg=" + pkg
                    + " pid=" + Process.myPid());
            return;
        }
        final String retryKey = pkg + "|" + guardKey;
        synchronized (retryPending) {
            if (!retryPending.add(retryKey)) return;
        }
        try {
            new Handler(Looper.getMainLooper()).postDelayed(
                    new Runnable() {
                @Override public void run() {
                    synchronized (retryPending) {
                        retryPending.remove(retryKey);
                    }
                    synchronized (latestConfigKeyByPkg) {
                        if (!guardKey.equals(
                                latestConfigKeyByPkg.get(pkg))) {
                            log("[LSPilot] INJECTED hook retry skipped"
                                    + " superseded pkg=" + pkg);
                            return;
                        }
                    }
                    log("[LSPilot] INJECTED hook retry attempt="
                            + (attempt + 1) + " pkg=" + pkg
                            + " pid=" + Process.myPid());
                    applyConfig(text, pkg, cl, attempt + 1);
                }
            }, delay);
            log("[LSPilot] INJECTED hook retry scheduled attempt="
                    + (attempt + 1) + " delayMs=" + delay
                    + " pkg=" + pkg);
        } catch (Throwable t) {
            synchronized (retryPending) { retryPending.remove(retryKey); }
            log("[LSPilot] HOOK_FAIL hook retry schedule failed pkg="
                    + pkg + " err=" + t);
        }
    }

    private void clearCurrent(String pkg) {
        synchronized (currentByPkg) {
            currentByPkg.put(pkg,
                    new java.util.ArrayList<PluginConfig.Plugin>());
        }
    }

    /** 回调门控：插件身份是否仍在该包当前生效清单里。 */
    private boolean isCurrent(String pkg, PluginConfig.Plugin p) {
        List<PluginConfig.Plugin> cur;
        synchronized (currentByPkg) { cur = currentByPkg.get(pkg); }
        return PluginConfig.isCurrent(cur, p);
    }

    private boolean hasCurrent(String pkg) {
        synchronized (currentByPkg) {
            List<PluginConfig.Plugin> cur = currentByPkg.get(pkg);
            return cur != null && !cur.isEmpty();
        }
    }

    private boolean isHooked(String key) {
        synchronized (hookedPluginKeys) {
            return hookedPluginKeys.contains(key);
        }
    }

    private ProviderResult queryConfigWithTimeout(final Context ctx)
            throws Exception {
        FutureTask<ProviderResult> task = new FutureTask<>(
                new Callable<ProviderResult>() {
                    @Override public ProviderResult call() {
                        ProviderResult r = new ProviderResult();
                        Cursor c = ctx.getContentResolver().query(
                                PluginConfigProvider.CONFIG_URI,
                                null, null, null, null);
                        if (c == null) return r;
                        try {
                            r.reachable = true;
                            r.text = c.moveToFirst() ? c.getString(0) : null;
                            return r;
                        } finally { c.close(); }
                    }
                });
        Thread t = new Thread(task, "apkstudio-config-query");
        t.setDaemon(true);
        t.start();
        try {
            return task.get(CONFIG_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            task.cancel(true);
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            task.cancel(true);
            throw e;
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Exception) throw (Exception) cause;
            throw e;
        }
    }

    private synchronized boolean hookActivityOnce(final String pkg) {
        if (activityHooked) return true;
        activityHooked = true;
        try {
            // onResume 而非 onCreate：窗口已显示后再延迟弹 Toast，
            // onCreate 时弹易被系统吞掉看不见。
            Method onResume = Activity.class.getDeclaredMethod("onResume");
            hook(onResume).intercept(chain -> {
                Object result = chain.proceed();
                try {
                    Object self = chain.getThisObject();
                    // 按包分发：同进程多包都处理，不只首个 pkg
                    java.util.List<String> pkgs;
                    synchronized (currentByPkg) {
                        pkgs = new java.util.ArrayList<String>(
                                currentByPkg.keySet());
                    }
                    for (String curPkg : pkgs) {
                        if (!hasCurrent(curPkg)) continue;
                        log("[LSPilot] BRIDGE_OK Activity onResume pkg="
                                + curPkg + " activity="
                                + self.getClass().getName()
                                + " pid=" + Process.myPid());
                        if (self instanceof Activity) {
                            showToasts((Activity) self, curPkg);
                            runUiProbes((Activity) self, curPkg);
                            recorder.onActivityResume(
                                    (Activity) self, curPkg);
                        }
                    }
                } catch (Throwable ignored) {}
                return result;
            });
            return true;
        } catch (Throwable t) {
            activityHooked = false;
            log("[LSPilot] HOOK_FAIL hook Activity failed pkg=" + pkg
                    + " err=" + t);
            return false;
        }
    }


    /** 悬浮窗录制 Hook（v5.1.0）：View.performClick 记录点击、
     *  Activity.dispatchTouchEvent 只观察触摸坐标（不拦截，
     *  proceed 原样返回）。回调先查当前清单有 recorder 插件，
     *  没有直接放行，关掉录制后旧 Hook 不再记录。 */
    private synchronized void hookRecorderOnce(final String pkg) {
        if (recorderHooked) return;
        recorderHooked = true;
        try {
            Method performClick = View.class.getDeclaredMethod(
                    "performClick");
            hook(performClick).intercept(chain -> {
                Object result = chain.proceed();
                try {
                    Object self = chain.getThisObject();
                    if (self instanceof View) {
                        for (String curPkg : recorderPkgs())
                            recorder.onViewClick((View) self, curPkg);
                    }
                } catch (Throwable ignored) {}
                return result;
            });
            Method dispatch = Activity.class.getDeclaredMethod(
                    "dispatchTouchEvent", android.view.MotionEvent.class);
            hook(dispatch).intercept(chain -> {
                Object result = chain.proceed();
                try {
                    Object self = chain.getThisObject();
                    Object arg = chain.getArg(0);
                    if (self instanceof Activity
                            && arg instanceof android.view.MotionEvent) {
                        String actPkg = ((Activity) self).getPackageName();
                        if (recorderPkgs().contains(actPkg))
                            recorder.onTouch((Activity) self, actPkg,
                                    (android.view.MotionEvent) arg);
                    }
                } catch (Throwable ignored) {}
                return result;
            });
            log("[LSPilot] BRIDGE_OK recorder hooks installed pkg=" + pkg
                    + " pid=" + Process.myPid());
        } catch (Throwable t) {
            recorderHooked = false;
            log("[LSPilot] HOOK_FAIL recorder hooks pkg=" + pkg
                    + " err=" + t);
        }
    }

    /** 当前启用 recorder 插件的包集合（回调门控）。 */
    private java.util.List<String> recorderPkgs() {
        java.util.List<String> out = new java.util.ArrayList<String>();
        synchronized (currentByPkg) {
            for (java.util.Map.Entry<String, List<PluginConfig.Plugin>> e
                    : currentByPkg.entrySet()) {
                for (PluginConfig.Plugin p : e.getValue()) {
                    if (PluginConfig.TYPE_RECORDER.equals(p.type)
                            && p.enabled) { out.add(e.getKey()); break; }
                }
            }
        }
        return out;
    }

    /** 运行时探针（v4.4.3 第4阶段）：onResume 后延迟 600ms 只读
     *  采集控件树（封顶节点/深度、文本限长）+性能快照，分片写
     *  BRIDGE_OK 日志；每身份每 Activity 类每进程只跑一次，
     *  排程前与执行前都查当前清单，关掉的旧排程不跑。
     *  无悬浮窗、无截图、不改目标数据。 */
    private void runUiProbes(final Activity act, final String pkg) {
        List<PluginConfig.Plugin> cur;
        synchronized (currentByPkg) { cur = currentByPkg.get(pkg); }
        if (cur == null) return;
        for (final PluginConfig.Plugin p :
                new java.util.ArrayList<PluginConfig.Plugin>(cur)) {
            if (!PluginConfig.TYPE_UI_PROBE.equals(p.type)) continue;
            if (!isCurrent(pkg, p)) continue;
            final String key = pkg + "|" + PluginConfig.identityKey(p)
                    + "|" + act.getClass().getName();
            synchronized (uiProbeDone) {
                if (uiProbeDone.contains(key)) continue;
                uiProbeDone.add(key);
            }
            new Handler(Looper.getMainLooper()).postDelayed(
                    new Runnable() {
                @Override public void run() {
                    try {
                        if (!isCurrent(pkg, p)) return;
                        if (act.isFinishing()) return;
                        View root = act.getWindow() == null ? null
                                : act.getWindow().getDecorView();
                        java.util.List<RuntimeProbe.Node> nodes =
                                new java.util.ArrayList<RuntimeProbe.Node>();
                        int[] seen = new int[1];
                        if (root != null)
                            collectView(root, 0, nodes, seen);
                        Runtime rt = Runtime.getRuntime();
                        String body = "[LSPilot] BRIDGE_OK ui_probe id="
                                + p.id + " pkg=" + pkg + " activity="
                                + act.getClass().getName()
                                + " pid=" + Process.myPid() + " "
                                + RuntimeProbe.formatPerf(
                                        rt.totalMemory() - rt.freeMemory(),
                                        rt.maxMemory(),
                                        Thread.activeCount(),
                                        android.os.SystemClock.uptimeMillis())
                                + "\n" + RuntimeProbe.formatTree(
                                        nodes, seen[0]);
                        java.util.List<String> parts =
                                RuntimeProbe.chunk(body, 3500);
                        for (int i = 0; i < parts.size(); i++)
                            log(parts.get(i) + "[ui_probe part "
                                    + (i + 1) + "/" + parts.size() + "]");
                    } catch (Throwable t) {
                        synchronized (uiProbeDone) {
                            uiProbeDone.remove(key);
                        }
                        log("[LSPilot] HOOK_FAIL ui_probe id=" + p.id
                                + " pkg=" + pkg + " err=" + t);
                    }
                }
            }, 600L);
        }
    }

    private void collectView(View v, int depth,
            java.util.List<RuntimeProbe.Node> out, int[] seen) {
        seen[0]++;
        if (out.size() >= RuntimeProbe.MAX_NODES
                || depth > RuntimeProbe.MAX_DEPTH) return;
        RuntimeProbe.Node n = new RuntimeProbe.Node();
        n.depth = depth;
        n.cls = v.getClass().getName();
        try {
            if (v.getId() != View.NO_ID)
                n.idName = v.getResources().getResourceEntryName(v.getId());
        } catch (Throwable ignored) {}
        int[] loc = new int[2];
        try { v.getLocationOnScreen(loc); } catch (Throwable ignored) {}
        n.left = loc[0]; n.top = loc[1];
        n.right = loc[0] + v.getWidth();
        n.bottom = loc[1] + v.getHeight();
        n.visible = v.getVisibility() == View.VISIBLE;
        n.clickable = v.isClickable();
        if (v instanceof TextView) {
            CharSequence t = ((TextView) v).getText();
            n.text = t == null ? "" : t.toString();
        }
        CharSequence d = v.getContentDescription();
        n.desc = d == null ? "" : d.toString();
        int kids = v instanceof ViewGroup
                ? ((ViewGroup) v).getChildCount() : 0;
        n.childCount = kids;
        out.add(n);
        for (int i = 0; i < kids; i++)
            collectView(((ViewGroup) v).getChildAt(i), depth + 1, out, seen);
    }

    /** 屏幕提示：onResume 后延迟 600ms 用 applicationContext 弹；
     *  每个 toast 身份每进程只弹一次（改文字=新身份可再弹），
     *  排程前与弹出前都查当前清单，关掉/改文字的旧排程不弹；
     *  失败打 HOOK_FAIL 并撤已弹标记，下次 onResume 可重试。 */
    private void showToasts(final Activity act, final String pkg) {
        java.util.List<PluginConfig.Plugin> list;
        synchronized (currentByPkg) {
            List<PluginConfig.Plugin> cur = currentByPkg.get(pkg);
            list = cur == null
                    ? new java.util.ArrayList<PluginConfig.Plugin>()
                    : new java.util.ArrayList<PluginConfig.Plugin>(cur);
        }
        for (final PluginConfig.Plugin p : list) {
            if (!PluginConfig.TYPE_TOAST.equals(p.type)) continue;
            final String key = pkg + "|" + PluginConfig.identityKey(p);
            synchronized (toastShown) {
                if (toastShown.contains(key)) continue;
                toastShown.add(key);
            }
            final String text = PluginConfig.toastText(p);
            try {
                final Context appCtx = act.getApplicationContext() != null
                        ? act.getApplicationContext() : act;
                new Handler(Looper.getMainLooper()).postDelayed(
                        new Runnable() {
                    @Override public void run() {
                        // 延迟期间插件被关/改文字：旧排程不弹，
                        // 撤标记（重新启用同身份时还能弹）。
                        if (!isCurrent(pkg, p)) {
                            synchronized (toastShown) {
                                toastShown.remove(key);
                            }
                            return;
                        }
                        try {
                            Toast.makeText(appCtx, text,
                                    Toast.LENGTH_LONG).show();
                            log("[LSPilot] BRIDGE_OK toast shown id=" + p.id
                                    + " text=" + text + " pkg=" + pkg
                                    + " pid=" + Process.myPid());
                        } catch (Throwable t) {
                            synchronized (toastShown) {
                                toastShown.remove(key);
                            }
                            log("[LSPilot] HOOK_FAIL toast failed id=" + p.id
                                    + " pkg=" + pkg + " err=" + t);
                        }
                    }
                }, 600L);
            } catch (Throwable t) {
                synchronized (toastShown) { toastShown.remove(key); }
                log("[LSPilot] HOOK_FAIL toast failed id=" + p.id
                        + " pkg=" + pkg + " err=" + t);
            }
        }
    }

    private boolean hookMethodLog(final PluginConfig.Plugin p,
                                  final String pkg, ClassLoader cl) {
        try {
            if (PluginConfig.signatureError(p.signature) != null) {
                log("[LSPilot] HOOK_FAIL bad signature plugin=" + p.name
                        + " signature=" + p.signature + " pkg=" + pkg);
                return false;
            }
            Class<?> clazz = Class.forName(p.cls, false, cl);
            int count = 0;
            int failed = 0;
            int skipped = 0;
            // 继承方法：父类/接口声明也解析（最近声明优先，
            // 私有/异包包私有不取），见 PluginConfig。
            for (Method m : PluginConfig.resolveHookMethods(
                    clazz, p.method, p.signature)) {
                count++;
                if (PluginConfig.TYPE_METHOD_HOOK.equals(p.type)) {
                    try {
                        if (p.returnSpec != null
                                && !p.returnSpec.trim().isEmpty())
                            PluginConfig.convertReturn(p.returnSpec,
                                    m.getReturnType());
                        PluginConfig.checkArgSpec(p.argSpec,
                                m.getParameterTypes());
                        PluginConfig.checkFieldSpec(p.fieldSpec, clazz);
                    } catch (Throwable t) {
                        skipped++;
                        log("[LSPilot] HOOK_FAIL spec incompatible"
                                + " skipped plugin=" + p.name + " "
                                + p.cls + "." + p.method
                                + PluginConfig.methodSignature(m)
                                + " returnSpec=" + p.returnSpec
                                + " argSpec=" + p.argSpec
                                + " fieldSpec=" + p.fieldSpec
                                + " err=" + t + " pkg=" + pkg);
                        continue;
                    }
                }
                String overloadKey = pkg + "|" + PluginConfig.identityKey(p) + "|"
                        + m.getDeclaringClass().getName() + "." + p.method
                        + PluginConfig.methodSignature(m);
                synchronized (hookedMethodKeys) {
                    if (hookedMethodKeys.contains(overloadKey))
                        continue;
                }
                final Method fm=m;
                try {
                hook(m).intercept(chain -> {
                    if (!isCurrent(pkg, p)) return chain.proceed();
                    Object[] argv=chain.getArgs().toArray();
                    if (p.logArgs || PluginConfig.TYPE_METHOD_HOOK.equals(p.type))
                        log("[LSPilot] BRIDGE_OK method called plugin=" + p.name
                            + " " + p.cls + "." + p.method + " args="
                            + PluginConfig.formatArgs(argv)
                            + " pkg=" + pkg + " pid=" + Process.myPid());
                    else log("[LSPilot] BRIDGE_OK method called plugin=" + p.name
                            + " " + p.cls + "." + p.method
                            + " pkg=" + pkg + " pid=" + Process.myPid());
                    Object[] callArgs = argv;
                    if (PluginConfig.TYPE_METHOD_HOOK.equals(p.type)) {
                        try {
                            int fn = PluginConfig.applyFieldSpec(p.fieldSpec,
                                    chain.getThisObject(),
                                    fm.getDeclaringClass());
                            if (fn > 0) log("[LSPilot] BRIDGE_OK field set plugin="
                                    + p.name + " " + p.cls + "." + p.method
                                    + " fieldSpec=" + p.fieldSpec
                                    + " pkg=" + pkg);
                        } catch (Throwable t) {
                            log("[LSPilot] HOOK_FAIL field set failed plugin="
                                    + p.name + " fieldSpec=" + p.fieldSpec
                                    + " err=" + t + " pkg=" + pkg);
                        }
                        try {
                            Object[] rewritten = PluginConfig.applyArgSpec(
                                    p.argSpec, argv, fm.getParameterTypes());
                            if (rewritten != argv) {
                                callArgs = rewritten;
                                log("[LSPilot] BRIDGE_OK args rewritten plugin="
                                        + p.name + " " + p.cls + "." + p.method
                                        + " args=" + PluginConfig.formatArgs(callArgs)
                                        + " pkg=" + pkg);
                            }
                        } catch (Throwable t) {
                            log("[LSPilot] HOOK_FAIL arg rewrite failed plugin="
                                    + p.name + " argSpec=" + p.argSpec
                                    + " err=" + t + " pkg=" + pkg);
                        }
                    }
                    if (PluginConfig.TYPE_METHOD_HOOK.equals(p.type)
                            && p.returnSpec != null && !p.returnSpec.trim().isEmpty()) {
                        try {
                            Object rv=PluginConfig.convertReturn(p.returnSpec, fm.getReturnType());
                            log("[LSPilot] BRIDGE_OK method return replaced plugin=" + p.name
                                + " " + p.cls + "." + p.method + " return="
                                + PluginConfig.formatValue(rv) + " pkg=" + pkg);
                            return rv;
                        } catch(Throwable t) {
                            log("[LSPilot] HOOK_FAIL return replace failed plugin=" + p.name
                                + " spec=" + p.returnSpec + " err=" + t + " pkg=" + pkg);
                        }
                    }
                    Object result=callArgs==argv?chain.proceed()
                            :chain.proceed(callArgs);
                    if (p.logArgs) log("[LSPilot] BRIDGE_OK method result plugin=" + p.name
                        + " " + p.cls + "." + p.method + " return="
                        + PluginConfig.formatValue(result) + " pkg=" + pkg);
                    return result;
                });
                synchronized (hookedMethodKeys) {
                    hookedMethodKeys.add(overloadKey);
                }
                } catch (Throwable t) {
                    failed++;
                    log("[LSPilot] HOOK_FAIL hook overload failed plugin="
                            + p.name + " " + p.cls + "." + p.method
                            + PluginConfig.methodSignature(m)
                            + " err=" + t + " pkg=" + pkg);
                }
            }
            if (count == 0) {
                log("[LSPilot] HOOK_FAIL hook method failed plugin=" + p.name
                        + " " + p.cls + "." + p.method
                        + (p.signature == null || p.signature.isEmpty()
                            ? "（类里无此方法）"
                            : "（无匹配签名 " + p.signature + " 的重载）"));
                return false;
            }
            if (count > 0 && skipped >= count) {
                log("[LSPilot] HOOK_FAIL no hookable overload plugin="
                        + p.name + " matched=" + count
                        + " skipped=" + skipped + " pkg=" + pkg);
                return false;
            }
            if (failed > 0) {
                log("[LSPilot] HOOK_FAIL hook partial plugin=" + p.name
                        + " matched=" + count + " failed=" + failed
                        + "（已成功重载不重复装，守卫释放待重试） pkg="
                        + pkg);
                return false;
            }
            return true;
        } catch (Throwable t) {
            log("[LSPilot] HOOK_FAIL hook method failed plugin=" + p.name
                    + " " + p.cls + "." + p.method + " err=" + t);
            return false;
        }
    }

    private void log(String msg) {
        try { log(Log.INFO, TAG, msg); } catch (Throwable ignored) {}
        try { Log.i(TAG, msg); } catch (Throwable ignored) {}
    }
}

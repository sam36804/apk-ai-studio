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
import android.widget.Toast;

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
 */
public class HookEntry extends XposedModule {
    private static final String TAG = "APKStudioHook";
    private static final String SELF = "com.lvmancang.apkaistudio";
    private static final long CONFIG_TIMEOUT_MS = 1500L;
    private boolean activityHooked = false;
    /** 屏幕提示插件（applyConfig 收集，Activity.onResume 后延迟弹 Toast） */
    private final java.util.List<PluginConfig.Plugin> toastPlugins =
            new java.util.ArrayList<PluginConfig.Plugin>();
    /** 已弹过/已排程的 toast 插件 id（每进程每插件只弹一次，防刷屏） */
    private final java.util.Set<String> toastShown =
            new java.util.HashSet<String>();
    /** 已应用配置守卫：seq|pkg（packageReady 立即应用与 attach 兜底
     *  两路同 seq 只应用一次，防重复 hook/重复加 toast） */
    private final java.util.Set<String> appliedConfigs =
            new java.util.HashSet<String>();
    /** 已 hook 成功的方法日志插件 id（更新 seq 重应用时不重复 hook） */
    private final java.util.Set<String> hookedMethodIds =
            new java.util.HashSet<String>();
    private String processName = "";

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
        // seq+pkg 守卫：packageReady 立即应用与 attach 兜底同 seq
        // 只应用一次；attach 拿到更新 seq 时才再应用（插件级去重
        // 见 hookedMethodIds/toastPlugins，防重复 hook/重复 toast）。
        String guardKey = PluginConfig.seqOf(text) + "|" + pkg;
        synchronized (appliedConfigs) {
            if (appliedConfigs.contains(guardKey)) {
                log("[LSPilot] INJECTED config already applied seq="
                        + PluginConfig.seqOf(text) + " pkg=" + pkg
                        + " pid=" + Process.myPid() + " (skip duplicate)");
                return;
            }
            appliedConfigs.add(guardKey);
        }
        List<PluginConfig.Plugin> active = PluginConfig.applicable(
                PluginConfig.parse(text), pkg);
        if (active.isEmpty()) {
            log("[LSPilot] INJECTED but no enabled plugin for pkg=" + pkg
                    + " pid=" + Process.myPid());
            return;
        }
        boolean anyEffective = false;
        boolean anyFailed = false;
        for (PluginConfig.Plugin p : active) {
            if (PluginConfig.TYPE_METHOD_LOG.equals(p.type)) {
                if (p.cls.isEmpty() || p.method.isEmpty()) {
                    anyFailed = true;
                    log("[LSPilot] HOOK_FAIL method_log config incomplete"
                            + " id=" + p.id + " pkg=" + pkg);
                } else if (isHooked(p.id)) {
                    anyEffective = true;
                    log("[LSPilot] BRIDGE_OK plugin already hooked name="
                            + p.name + " id=" + p.id + " pkg=" + pkg
                            + " pid=" + Process.myPid());
                } else if (hookMethodLog(p, pkg, cl)) {
                    synchronized (hookedMethodIds) { hookedMethodIds.add(p.id); }
                    anyEffective = true;
                    log("[LSPilot] BRIDGE_OK plugin loaded name=" + p.name
                            + " id=" + p.id + " pkg=" + pkg
                            + " pid=" + Process.myPid());
                } else {
                    anyFailed = true;
                }
            } else if (PluginConfig.TYPE_TOAST.equals(p.type)) {
                boolean added;
                synchronized (toastPlugins) {
                    added = true;
                    for (PluginConfig.Plugin q : toastPlugins)
                        if (q.id.equals(p.id)) { added = false; break; }
                    if (added) toastPlugins.add(p);
                }
                anyEffective = true;
                log("[LSPilot] BRIDGE_OK plugin loaded name=" + p.name
                        + " id=" + p.id + " type=toast text="
                        + PluginConfig.toastText(p) + " pkg=" + pkg
                        + (added ? "" : " (already queued, dedup)")
                        + " pid=" + Process.myPid());
            } else {
                anyEffective = true;
                log("[LSPilot] BRIDGE_OK plugin loaded name=" + p.name
                        + " id=" + p.id + " pkg=" + pkg
                        + " pid=" + Process.myPid());
            }
        }
        if (anyEffective) hookActivityOnce(pkg);
        if (anyFailed) {
            // 有插件没 hook 上（如 packageReady 时目标类未就绪）：
            // 撤守卫，attach 兜底同 seq 可重试；已成功的靠插件级
            // 去重不重复 hook/toast。
            synchronized (appliedConfigs) { appliedConfigs.remove(guardKey); }
            log("[LSPilot] INJECTED config apply partial, guard released"
                    + " for attach retry seq=" + PluginConfig.seqOf(text)
                    + " pkg=" + pkg + " pid=" + Process.myPid());
        }
    }

    private boolean isHooked(String id) {
        synchronized (hookedMethodIds) { return hookedMethodIds.contains(id); }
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

    private synchronized void hookActivityOnce(final String pkg) {
        if (activityHooked) return;
        activityHooked = true;
        try {
            // onResume 而非 onCreate：窗口已显示后再延迟弹 Toast，
            // onCreate 时弹易被系统吞掉看不见。
            Method onResume = Activity.class.getDeclaredMethod("onResume");
            hook(onResume).intercept(chain -> {
                Object result = chain.proceed();
                try {
                    Object self = chain.getThisObject();
                    log("[LSPilot] BRIDGE_OK Activity onResume pkg=" + pkg
                            + " activity=" + self.getClass().getName()
                            + " pid=" + Process.myPid());
                    if (self instanceof Activity)
                        showToasts((Activity) self, pkg);
                } catch (Throwable ignored) {}
                return result;
            });
        } catch (Throwable t) {
            activityHooked = false;
            log("[LSPilot] HOOK_FAIL hook Activity failed pkg=" + pkg
                    + " err=" + t);
        }
    }

    /** 屏幕提示：onResume 后延迟 600ms 用 applicationContext 弹；
     *  每个 toast 插件每进程只弹一次，失败打 HOOK_FAIL 并撤已弹
     *  标记，下次 onResume 可重试。 */
    private void showToasts(final Activity act, final String pkg) {
        java.util.List<PluginConfig.Plugin> list;
        synchronized (toastPlugins) {
            list = new java.util.ArrayList<PluginConfig.Plugin>(toastPlugins);
        }
        for (final PluginConfig.Plugin p : list) {
            synchronized (toastShown) {
                if (toastShown.contains(p.id)) continue;
                toastShown.add(p.id);
            }
            final String text = PluginConfig.toastText(p);
            try {
                final Context appCtx = act.getApplicationContext() != null
                        ? act.getApplicationContext() : act;
                new Handler(Looper.getMainLooper()).postDelayed(
                        new Runnable() {
                    @Override public void run() {
                        try {
                            Toast.makeText(appCtx, text,
                                    Toast.LENGTH_LONG).show();
                            log("[LSPilot] BRIDGE_OK toast shown id=" + p.id
                                    + " text=" + text + " pkg=" + pkg
                                    + " pid=" + Process.myPid());
                        } catch (Throwable t) {
                            synchronized (toastShown) {
                                toastShown.remove(p.id);
                            }
                            log("[LSPilot] HOOK_FAIL toast failed id=" + p.id
                                    + " pkg=" + pkg + " err=" + t);
                        }
                    }
                }, 600L);
            } catch (Throwable t) {
                synchronized (toastShown) { toastShown.remove(p.id); }
                log("[LSPilot] HOOK_FAIL toast failed id=" + p.id
                        + " pkg=" + pkg + " err=" + t);
            }
        }
    }

    private boolean hookMethodLog(final PluginConfig.Plugin p,
                                  final String pkg, ClassLoader cl) {
        try {
            Class<?> clazz = Class.forName(p.cls, false, cl);
            int count = 0;
            for (Method m : clazz.getDeclaredMethods()) {
                if (!p.method.equals(m.getName())) continue;
                hook(m).intercept(chain -> {
                    log("[LSPilot] BRIDGE_OK method called plugin=" + p.name
                            + " " + p.cls + "." + p.method
                            + " pkg=" + pkg + " pid=" + Process.myPid());
                    return chain.proceed();
                });
                count++;
            }
            if (count == 0) {
                log("[LSPilot] HOOK_FAIL hook method failed plugin=" + p.name
                        + " " + p.cls + "." + p.method
                        + "（类里无此方法）");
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

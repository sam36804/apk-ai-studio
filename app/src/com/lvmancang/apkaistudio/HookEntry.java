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
    /** 已应用配置守卫：seq|pkg|内容哈希（同内容两路只应用一次；
     *  同 seq 不同内容仍应用，远端旧配置盖不过文件新配置） */
    private final java.util.Set<String> appliedConfigs =
            new java.util.HashSet<String>();
    /** 已 hook 成功的方法日志身份键（改类/方法=新身份，重新 hook） */
    private final java.util.Set<String> hookedMethodKeys =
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
                    synchronized (hookedMethodKeys) {
                        hookedMethodKeys.add(key);
                    }
                    anyEffective = true;
                    log("[LSPilot] BRIDGE_OK plugin loaded name=" + p.name
                            + " id=" + p.id + " pkg=" + pkg
                            + " pid=" + Process.myPid());
                } else {
                    anyFailed = true;
                }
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
        if (anyEffective) hookActivityOnce(pkg);
        if (anyFailed) {
            // 有插件没 hook 上（如 packageReady 时目标类未就绪）：
            // 撤守卫，attach 兜底同内容可重试；已成功的靠身份
            // 去重不重复 hook/toast。
            synchronized (appliedConfigs) { appliedConfigs.remove(guardKey); }
            log("[LSPilot] INJECTED config apply partial, guard released"
                    + " for attach retry seq=" + seq
                    + " pkg=" + pkg + " pid=" + Process.myPid());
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
        synchronized (hookedMethodKeys) {
            return hookedMethodKeys.contains(key);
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
                    // 当前清单已空（插件全关/配置缺失）：旧 Hook
                    // 不再打日志、不弹 Toast。
                    if (!hasCurrent(pkg)) return result;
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
            final String key = PluginConfig.identityKey(p);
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
            Class<?> clazz = Class.forName(p.cls, false, cl);
            int count = 0;
            for (Method m : clazz.getDeclaredMethods()) {
                if (!p.method.equals(m.getName())) continue;
                final Method fm=m;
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
                    Object result=chain.proceed();
                    if (p.logArgs) log("[LSPilot] BRIDGE_OK method result plugin=" + p.name
                        + " " + p.cls + "." + p.method + " return="
                        + PluginConfig.formatValue(result) + " pkg=" + pkg);
                    return result;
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

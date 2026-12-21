package com.lvmancang.apkaistudio;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.database.Cursor;
import android.os.Bundle;
import android.os.Process;
import android.util.Log;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XSharedPreferences;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * LSPosed 模块入口（assets/xposed_init 指向本类）。
 * 工坊本身既是 App 又是模块：在 LSPosed 里启用「APK AI 工坊」、
 * 作用域勾目标应用，目标进程启动时本类被注入。
 *
 * 日志口径：INJECTED 只代表模块注入了目标进程（还没读配置/插件
 * 未生效）；BRIDGE_OK 只在有插件实际生效时打（探针已启用或
 * method_log 已成功挂上），全禁用/配置读不到绝不打 BRIDGE_OK。
 * 配置双通道（v3.7.1 起两路都读、按序号取新）：XSharedPreferences
 * 不受 Android 11 包可见性限制（targetSdk>=30 的目标查工坊
 * ContentProvider 返回 null），Provider 导出配置文件。保存时
 * prefs 同步可能失败留下旧配置，只读 prefs 会让关掉的插件继续
 * 跑，所以 prefs 有 key 也要查 Provider 比序号
 * （PluginConfig.chooseConfig）：Provider 可达时以序号新者为准、
 * 文件确认不存在则 fail-closed 不拿 prefs 残留复活；Provider
 * 不可达（包可见性/超时）才退回 prefs 并在日志注明未核新鲜度。
 * 两路都读不到一律 fail-closed：不启用任何探针，绝不回退默认
 * 探针使已禁用插件复活。
 * 全部 try/catch：探针绝不能把目标应用搞崩，也不能拖住其启动。
 */
public class HookEntry implements IXposedHookLoadPackage {
    private static final String TAG = "APKStudioHook";
    private static final String SELF = "com.lvmancang.apkaistudio";
    /** 查 Provider 上限：attach 在目标启动路径上，超时即放弃探针。 */
    private static final long CONFIG_TIMEOUT_MS = 1500L;
    private static boolean activityHooked = false;

    @Override
    public void handleLoadPackage(final XC_LoadPackage.LoadPackageParam lp)
            throws Throwable {
        try {
            if (lp == null) return;
            final String pkg = lp.packageName;
            if (pkg == null || SELF.equals(pkg)) return; // 不注入自己
            // 注入证据（还没读配置）：与 BRIDGE_OK（插件生效）严格区分
            log("[LSPilot] INJECTED module injected pkg=" + pkg
                    + " process=" + lp.processName
                    + " pid=" + Process.myPid());
            XposedHelpers.findAndHookMethod(Application.class, "attach",
                    Context.class, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(
                                MethodHookParam param) {
                            try {
                                if (param.args == null
                                        || param.args.length < 1
                                        || !(param.args[0] instanceof Context))
                                    return;
                                onAttached((Context) param.args[0], pkg, lp);
                            } catch (Throwable t) {
                                log("[LSPilot] INJECTED attach error pkg="
                                        + pkg + " err=" + t);
                            }
                        }
                    });
        } catch (Throwable t) {
            // 注册 Hook 失败只打日志，绝不把异常抛回目标进程
            try {
                log("[LSPilot] HOOK_FAIL register attach hook failed err=" + t);
            } catch (Throwable ignored) {}
        }
    }

    /** Provider 查询结果：reachable=查询成功拿到行（text 可为
     *  null=配置文件确认不存在）；不可达（包可见性返回 null
     *  cursor/超时/异常）reachable=false，无法核对 prefs 新鲜度。 */
    private static final class ProviderResult {
        boolean reachable = false;
        String text = null;
    }

    private void onAttached(final Context ctx, final String pkg,
                            XC_LoadPackage.LoadPackageParam lp) {
        String prefsText = readConfigXsp();
        ProviderResult pr;
        try {
            pr = queryConfigWithTimeout(ctx);
        } catch (TimeoutException e) {
            pr = new ProviderResult();
            log("[LSPilot] INJECTED config query timeout ("
                    + CONFIG_TIMEOUT_MS + "ms) pkg=" + pkg
                    + " pid=" + Process.myPid());
        } catch (Throwable t) {
            pr = new ProviderResult();
            log("[LSPilot] INJECTED config query error ("
                    + t.getClass().getSimpleName() + ") pkg=" + pkg
                    + " pid=" + Process.myPid());
        }
        String text = PluginConfig.chooseConfig(
                prefsText, pr.text, pr.reachable);
        if (text == null) {
            // 两路皆无，或文件确认不存在（不拿 prefs 残留复活）。
            log("[LSPilot] INJECTED config missing (XSharedPreferences+Provider), no probe enabled"
                    + " (fail-closed; open the studio plugin center once)"
                    + " pkg=" + pkg + " pid=" + Process.myPid());
            return;
        }
        if (!pr.reachable && prefsText != null) {
            log("[LSPilot] INJECTED config from XSharedPreferences seq="
                    + PluginConfig.seqOf(prefsText)
                    + " (Provider unreachable, freshness unverified) pkg="
                    + pkg + " pid=" + Process.myPid());
        } else if (prefsText != null && pr.text != null
                && !prefsText.equals(pr.text)) {
            log("[LSPilot] INJECTED config channels differ prefsSeq="
                    + PluginConfig.seqOf(prefsText) + " fileSeq="
                    + PluginConfig.seqOf(pr.text)
                    + ", using newer pkg=" + pkg
                    + " pid=" + Process.myPid());
        }
        applyConfig(text, pkg, lp);
    }

    /** XSharedPreferences 通道：读到（含空串=无插件）返回文本；
     *  从未保存（无 key）/异常返回 null。 */
    private String readConfigXsp() {
        try {
            XSharedPreferences xsp = new XSharedPreferences(
                    SELF, PluginConfig.PREFS_NAME);
            xsp.reload();
            if (!xsp.contains(PluginConfig.PREFS_KEY)) return null;
            return xsp.getString(PluginConfig.PREFS_KEY, null);
        } catch (Throwable t) {
            return null;
        }
    }

    private void applyConfig(String text, String pkg,
                             XC_LoadPackage.LoadPackageParam lp) {
        List<PluginConfig.Plugin> active = PluginConfig.applicable(
                PluginConfig.parse(text), pkg);
        if (active.isEmpty()) {
            log("[LSPilot] INJECTED but no enabled plugin for pkg="
                    + pkg + " pid=" + Process.myPid()
                    + "（在工坊插件页启用探针，或检查目标包名）");
            return;
        }
        boolean anyEffective = false;
        for (PluginConfig.Plugin p : active) {
            if (PluginConfig.TYPE_METHOD_LOG.equals(p.type)
                    && !p.cls.isEmpty() && !p.method.isEmpty()) {
                if (hookMethodLog(p, pkg, lp)) {
                    anyEffective = true;
                    log("[LSPilot] BRIDGE_OK plugin loaded name=" + p.name
                            + " id=" + p.id + " pkg=" + pkg
                            + " pid=" + Process.myPid());
                }
            } else if (PluginConfig.TYPE_METHOD_LOG.equals(p.type)) {
                log("[LSPilot] HOOK_FAIL method_log config incomplete"
                        + " id=" + p.id + " pkg=" + pkg);
            } else {
                // 探针插件：已启用且配置可读即生效（Activity 日志见下）
                anyEffective = true;
                log("[LSPilot] BRIDGE_OK plugin loaded name=" + p.name
                        + " id=" + p.id + " pkg=" + pkg
                        + " pid=" + Process.myPid());
            }
        }
        if (anyEffective) hookActivityOnce(pkg);
    }

    /** 同步查 Provider 但带超时：查询放守护线程，attach 最多等
     *  CONFIG_TIMEOUT_MS，超时放弃（查询线程不阻塞目标进程退出）。
     *  cursor 为 null=包可见性等原因不可达；拿到行但值为 null=
     *  配置文件确认不存在，两者严格区分（见 chooseConfig）。 */
    private ProviderResult queryConfigWithTimeout(final Context ctx)
            throws Exception {
        FutureTask<ProviderResult> task = new FutureTask<ProviderResult>(
                new Callable<ProviderResult>() {
                    @Override
                    public ProviderResult call() {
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

    private void hookActivityOnce(final String pkg) {
        synchronized (HookEntry.class) {
            if (activityHooked) return;
            activityHooked = true;
        }
        try {
            XposedHelpers.findAndHookMethod(Activity.class, "onCreate",
                    Bundle.class, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(
                                MethodHookParam param) {
                            try {
                                Activity a = (Activity) param.thisObject;
                                log("[LSPilot] BRIDGE_OK Activity onCreate pkg="
                                        + pkg + " activity="
                                        + a.getClass().getName()
                                        + " pid=" + Process.myPid());
                            } catch (Throwable ignored) {}
                        }
                    });
        } catch (Throwable t) {
            synchronized (HookEntry.class) { activityHooked = false; }
            log("[LSPilot] HOOK_FAIL hook Activity failed pkg=" + pkg
                    + " err=" + t);
        }
    }

    /** 挂方法日志 Hook（全部同名重载，含带参），成功返回 true。 */
    private boolean hookMethodLog(final PluginConfig.Plugin p,
                                  final String pkg,
                                  XC_LoadPackage.LoadPackageParam lp) {
        try {
            Class<?> clazz = XposedHelpers.findClass(p.cls, lp.classLoader);
            java.util.Set<XC_MethodHook.Unhook> hooks =
                    XposedBridge.hookAllMethods(clazz, p.method,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(
                                MethodHookParam param) {
                            log("[LSPilot] BRIDGE_OK method called plugin="
                                    + p.name + " " + p.cls + "." + p.method
                                    + " pkg=" + pkg
                                    + " pid=" + Process.myPid());
                        }
                    });
            if (hooks == null || hooks.isEmpty()) {
                log("[LSPilot] HOOK_FAIL hook method failed plugin=" + p.name
                        + " " + p.cls + "." + p.method
                        + "（类里无此方法，检查类名/方法名）");
                return false;
            }
            return true;
        } catch (Throwable t) {
            log("[LSPilot] HOOK_FAIL hook method failed plugin=" + p.name
                    + " " + p.cls + "." + p.method + " err=" + t
                    + "（类名不对或类未加载）");
            return false;
        }
    }

    private static void log(String msg) {
        try { XposedBridge.log(msg); } catch (Throwable ignored) {}
        try { Log.i(TAG, msg); } catch (Throwable ignored) {}
    }
}

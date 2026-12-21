package de.robv.android.xposed;
import java.util.Collections;
import java.util.Set;
public final class XposedBridge {
    public static void log(String text) {}
    public static void log(Throwable t) {}
    /** 编译期桩：运行时由 LSPosed 提供，挂该类全部同名重载。 */
    public static Set<XC_MethodHook.Unhook> hookAllMethods(
            Class<?> hookClass, String methodName, XC_MethodHook callback) {
        return Collections.emptySet();
    }
}

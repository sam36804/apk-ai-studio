package de.robv.android.xposed;
/**
 * 编译期桩（只进 javac classpath，不进 dex，运行时由 LSPosed 提供真实现）。
 * 目标进程读模块 SharedPreferences：不受 Android 11 包可见性限制，
 * 不像 ContentProvider 查询在 targetSdk>=30 的应用里返回 null。
 */
public final class XSharedPreferences {
    public XSharedPreferences(String packageName, String prefFileName) {}
    public void reload() {}
    public boolean contains(String key) { return false; }
    public String getString(String key, String defValue) { return defValue; }
}

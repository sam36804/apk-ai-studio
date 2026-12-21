package de.robv.android.xposed.callbacks;
// 编译期桩：与经典 Xposed API 82 签名一致，仅供 javac，绝不进 dex
//（运行时由 LSPosed 框架提供真类，桩进 dex 会造成类身份不一致）。
public abstract class XCallback {
    public static abstract class Param {
        public final Object[] extras = new Object[0];
    }
}

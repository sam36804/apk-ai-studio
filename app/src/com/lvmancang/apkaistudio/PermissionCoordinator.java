package com.lvmancang.apkaistudio;

/**
 * 权限协调纯逻辑（v5.4.0 MainActivity 渐进拆分第一步）。
 * 只做"下一步请求什么"的判定，不碰 Android API、不弹窗；
 * MainActivity 负责读系统状态、落 SharedPreferences 与真正请求，
 * 旧行为不变：通知权限与电池优化豁免各请求一次，通知优先，
 * 本次请求了通知就不再同轮请求电池（避免连弹两个系统页）。
 */
public final class PermissionCoordinator {
    private PermissionCoordinator() {}

    /** POST_NOTIFICATIONS 运行时请求码（与 v5.3.4 一致，勿改）。 */
    public static final int REQ_POST_NOTIFICATIONS = 4101;
    /** 通知权限自 Android 13（API 33）起为运行时权限。 */
    public static final int NOTIFICATION_RUNTIME_SDK = 33;

    public enum Next { NONE, NOTIFICATION, BATTERY }

    /**
     * @param sdkInt                 Build.VERSION.SDK_INT
     * @param notificationGranted    POST_NOTIFICATIONS 是否已授予
     * @param notificationAsked      是否已请求过通知权限（只问一次）
     * @param ignoringBattery        是否已豁免电池优化
     * @param batteryAsked           是否已请求过电池优化豁免（只问一次）
     */
    public static Next nextKeepAliveRequest(int sdkInt,
            boolean notificationGranted, boolean notificationAsked,
            boolean ignoringBattery, boolean batteryAsked) {
        if (sdkInt >= NOTIFICATION_RUNTIME_SDK
                && !notificationGranted && !notificationAsked)
            return Next.NOTIFICATION;
        if (!ignoringBattery && !batteryAsked)
            return Next.BATTERY;
        return Next.NONE;
    }
}

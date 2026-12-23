package com.lvmancang.apkaistudio;

import android.app.*;
import android.content.Context;
import android.content.Intent;
import android.os.IBinder;
import android.os.PowerManager;

/**
 * 保活前台服务。wanted/running 全部在同一把锁内读写：
 * 旧实例 onDestroy 不清新实例登记，start/stop 交错时以最后一次
 * setWanted 为准，服务启动后复查 wanted 已关则立即自停。
 *
 * v4.4.26：任务运行期间持 PARTIAL_WAKE_LOCK。前台服务只防进程
 * 被回收，熄屏后 CPU 仍会休眠，长命令/流式请求/定时器被冻结
 * 表现为大任务自动中断；唤醒锁保证任务期间 CPU 不睡，任务结束
 * 服务停止即释放（不常驻耗电）。
 */
public class KeepAliveService extends Service {
    private static final Object LOCK = new Object();
    private static boolean wanted;
    private static KeepAliveService running;
    private PowerManager.WakeLock wakeLock;

    /** 设置期望状态，返回当前运行实例（关时调用方 stopSelf）。 */
    static KeepAliveService setWanted(boolean on) {
        synchronized (LOCK) {
            wanted = on;
            return running;
        }
    }

    static boolean isWanted() {
        synchronized (LOCK) { return wanted; }
    }

    /** 已在运行时续命：重获取唤醒锁(刷新 2 小时上限)，不重启服务
     * (后台重启前台服务会被系统拒)。 */
    void renew() { acquireWakeLock(); }

    private void acquireWakeLock() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) return;
            PowerManager pm = (PowerManager)
                    getSystemService(Context.POWER_SERVICE);
            if (pm == null) return;
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,
                    "apkaistudio:task");
            wakeLock.setReferenceCounted(false);
            // 上限 2 小时防泄漏常驻；长任务靠服务存活，超时后下次
            // onStartCommand/任务心跳再续（setChatBusy 开关会重入）
            wakeLock.acquire(2L * 60L * 60L * 1000L);
            MainActivity.flightLogStatic("KEEPALIVE", "唤醒锁已获取");
        } catch (Exception e) {
            MainActivity.flightLogStatic("KEEPALIVE",
                    "唤醒锁获取失败: " + e);
        }
    }

    private void releaseWakeLock() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        } catch (Exception ignored) {}
        wakeLock = null;
    }

    @Override public void onDestroy() {
        releaseWakeLock();
        synchronized (LOCK) {
            if (running == this) running = null;
        }
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent i, int flags, int id) {
        try {
            getSystemService(NotificationManager.class).createNotificationChannel(
                    new NotificationChannel("task", "任务运行", NotificationManager.IMPORTANCE_LOW));
            startForeground(1, new Notification.Builder(this, "task")
                    .setSmallIcon(android.R.drawable.stat_sys_download)
                    .setContentTitle("APK AI 工坊任务运行中")
                    .setContentText("切后台继续执行，点开查看进度")
                    .setOngoing(true).build());
            boolean stillWanted;
            synchronized (LOCK) {
                running = this;
                stillWanted = wanted;
            }
            if (!stillWanted) stopSelf();
            else acquireWakeLock();
        } catch (Exception e) {
            MainActivity.flightLogStatic("KEEPALIVE",
                    "前台服务启动失败: " + e);
            synchronized (LOCK) {
                if (running == this) running = null;
            }
            stopSelf();
        }
        return START_NOT_STICKY;
    }
}

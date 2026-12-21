package com.lvmancang.apkaistudio;

import android.app.*;
import android.content.Intent;
import android.os.IBinder;

/**
 * 保活前台服务。wanted/running 全部在同一把锁内读写：
 * 旧实例 onDestroy 不清新实例登记，start/stop 交错时以最后一次
 * setWanted 为准，服务启动后复查 wanted 已关则立即自停。
 */
public class KeepAliveService extends Service {
    private static final Object LOCK = new Object();
    private static boolean wanted;
    private static KeepAliveService running;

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

    @Override public void onDestroy() {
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
                    .setContentTitle("APK AI 工坊任务运行中").build());
            boolean stillWanted;
            synchronized (LOCK) {
                running = this;
                stillWanted = wanted;
            }
            if (!stillWanted) stopSelf();
        } catch (Exception e) {
            synchronized (LOCK) {
                if (running == this) running = null;
            }
            stopSelf();
        }
        return START_NOT_STICKY;
    }
}

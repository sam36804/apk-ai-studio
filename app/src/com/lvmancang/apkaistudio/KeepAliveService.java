package com.lvmancang.apkaistudio;

import android.app.*;
import android.content.Intent;
import android.os.IBinder;

public class KeepAliveService extends Service {
    static volatile boolean wanted;
    static volatile KeepAliveService running;
    @Override public void onDestroy() { running = null; }
    @Override public IBinder onBind(Intent i) { return null; }
    @Override public int onStartCommand(Intent i, int flags, int id) {
        try {
            getSystemService(NotificationManager.class).createNotificationChannel(
                    new NotificationChannel("task", "任务运行", NotificationManager.IMPORTANCE_LOW));
            startForeground(1, new Notification.Builder(this, "task")
                    .setSmallIcon(android.R.drawable.stat_sys_download)
                    .setContentTitle("APK AI 工坊任务运行中").build());
            running = this;
            if (!wanted) stopSelf();
        } catch (Exception e) { stopSelf(); }
        return START_NOT_STICKY;
    }
}

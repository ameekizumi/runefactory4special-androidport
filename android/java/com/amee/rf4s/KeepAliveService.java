package com.amee.rf4s;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

/**
 * Keeps the game process alive while the app is in the background. Android treats a foreground service as a running
 * app instead of a cached one, so the low memory killer leaves the paused game alone while other apps are opened.
 * Started by GameActivity while the "keep running in background" setting is on (it is by default).
 */
public final class KeepAliveService extends Service {
    private static final String CHANNEL = "keepalive";
    private static final int ID = 1001;

    static void start(Context c) {
        try { c.startForegroundService(new Intent(c, KeepAliveService.class)); } catch (Exception ignored) { }
    }
    static void stop(Context c) {
        try { c.stopService(new Intent(c, KeepAliveService.class)); } catch (Exception ignored) { }
    }

    @Override public int onStartCommand(Intent intent, int flags, int id) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26 && nm != null && nm.getNotificationChannel(CHANNEL) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, L.t("Game kept running", "Game tetap berjalan"), NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            ch.setSound(null, null);
            nm.createNotificationChannel(ch);
        }
        Intent open = new Intent(this, GameActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder nb = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        Notification n = nb.setSmallIcon(getApplicationInfo().icon)
            .setContentTitle(L.t("Rune Factory 4S keeps running", "Rune Factory 4S tetap berjalan"))
            .setContentText(L.t("The game stays in memory while you use other apps. Tap to return.",
                "Game tetap di memori saat kamu membuka aplikasi lain. Ketuk untuk kembali."))
            .setContentIntent(pi).setOngoing(true).setCategory(Notification.CATEGORY_SERVICE).build();
        try {
            if (Build.VERSION.SDK_INT >= 34) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            else startForeground(ID, n);
        } catch (Throwable t) {
            try { startForeground(ID, n); } catch (Throwable ignored) { stopSelf(); }
        }
        return START_STICKY;
    }
    @Override public IBinder onBind(Intent intent) { return null; }
    @Override public void onDestroy() { try { stopForeground(true); } catch (Throwable ignored) { } super.onDestroy(); }
}

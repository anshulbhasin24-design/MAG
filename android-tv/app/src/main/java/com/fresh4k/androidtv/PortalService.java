package com.fresh4k.androidtv;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;

/**
 * Keeps PortalServer (the MAG's portal) running while the TV is on. Started at boot by
 * BootReceiver and whenever the app opens. A foreground service, so Android doesn't stop it,
 * and START_STICKY, so Android restarts it if the process is ever killed.
 */
public class PortalService extends Service {
    private static final String CHANNEL = "portal";
    private static final int NOTE_ID = 1;

    private PortalServer server;

    /** Starts the service the way the running Android version allows from any context. */
    static void start(Context ctx) {
        Intent i = new Intent(ctx, PortalService.class);
        if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i);
        else ctx.startService(i);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        goForeground();
        server = new PortalServer(this);
        try {
            server.start();
        } catch (Exception e) {
            // Port taken (another copy is already serving) or no network yet: Android restarts
            // a sticky service, and the next app launch starts it again.
            Log.e(PortalServer.TAG, "could not start: " + e);
            server = null;
            stopSelf();
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        if (server != null) server.stop();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }

    private void goForeground() {
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            nm.createNotificationChannel(new NotificationChannel(CHANNEL, "MAG portal", NotificationManager.IMPORTANCE_LOW));
            b = new Notification.Builder(this, CHANNEL);
        } else {
            b = new Notification.Builder(this);
        }
        Notification n = b.setContentTitle("IP TV")
            .setContentText("Serving the MAG portal on port " + PortalServer.PORT)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setOngoing(true)
            .build();
        if (Build.VERSION.SDK_INT >= 34) startForeground(NOTE_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        else startForeground(NOTE_ID, n);
    }
}

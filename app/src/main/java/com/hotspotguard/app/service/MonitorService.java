package com.hotspotguard.app.service;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import com.hotspotguard.app.MainActivity;
import com.hotspotguard.app.R;
import com.hotspotguard.app.data.AppStorage;
import com.hotspotguard.app.model.ConnectedDevice;
import com.hotspotguard.app.net.BlockerEngine;
import com.hotspotguard.app.net.ClientScanner;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Ultra-lightweight foreground monitor service that checks for new or
 * blocked/watchlisted hotspot devices at the user's chosen interval.
 */
public class MonitorService extends Service {
    private static final String CHANNEL_STATUS = "hg_monitor_status";
    private static final String CHANNEL_ALERT = "hg_monitor_alerts";
    private static final int NOTIF_STATUS_ID = 1001;

    private AppStorage storage;
    private Handler handler;
    private ExecutorService executor;
    private final Set<String> alertedBlocked = new HashSet<>();
    private final Set<String> alertedNew = new HashSet<>();
    private boolean running = false;

    private final Runnable pollTask = new Runnable() {
        @Override
        public void run() {
            if (!running) return;
            executor.execute(() -> {
                ClientScanner.ScanResult res = ClientScanner.scan(
                        MonitorService.this, storage, BlockerEngine.isRootAvailableCached());
                processAlerts(res);
                updateStatusNotification(res.hotspot.active, res.devices.size());
            });
            int sec = Math.max(5, storage.getRefreshIntervalSec());
            handler.postDelayed(this, sec * 1000L);
        }
    };

    public static void start(Context ctx) {
        Intent i = new Intent(ctx, MonitorService.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            ctx.startForegroundService(i);
        } else {
            ctx.startService(i);
        }
    }

    public static void stop(Context ctx) {
        ctx.stopService(new Intent(ctx, MonitorService.class));
    }

    @Override
    public void onCreate() {
        super.onCreate();
        storage = new AppStorage(this);
        handler = new Handler(Looper.getMainLooper());
        executor = Executors.newSingleThreadExecutor();
        createChannels();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        Notification notif = buildStatusNotification("Monitoring hotspot...", "Waiting for first scan");
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_STATUS_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIF_STATUS_ID, notif);
        }
        if (!running) {
            running = true;
            handler.post(pollTask);
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        handler.removeCallbacksAndMessages(null);
        executor.shutdownNow();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void processAlerts(ClientScanner.ScanResult res) {
        Set<String> currentKeys = new HashSet<>();
        for (ConnectedDevice d : res.devices) {
            String key = d.getStableKey();
            currentKeys.add(key);

            if (d.blocked && storage.isAlertBlockedDevice() && !alertedBlocked.contains(key)) {
                alertedBlocked.add(key);
                sendAlert("Blocked device detected!",
                        d.getDisplayName() + " (" + d.ip + ") connected to your hotspot.",
                        2000 + Math.abs(key.hashCode() % 1000));
            } else if (!d.trusted && !d.blocked && storage.isAlertNewDevice()
                    && !storage.getSeenKeys().contains(key) && !alertedNew.contains(key)) {
                alertedNew.add(key);
                storage.markSeen(key);
                sendAlert("New hotspot device",
                        d.getDisplayName() + " • " + d.ip + (d.hasValidMac() ? " • " + d.mac : ""),
                        3000 + Math.abs(key.hashCode() % 1000));
            } else {
                storage.markSeen(key);
            }
        }
        // Reset alert flag once a device disconnects so reconnections trigger again
        alertedBlocked.retainAll(currentKeys);
    }

    private void updateStatusNotification(boolean active, int count) {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        String title = active ? "Hotspot Active • " + count + " connected" : "Hotspot is Off";
        String body = active ? "Tap to inspect or block connected Wi-Fi devices" : "Monitoring in standby";
        nm.notify(NOTIF_STATUS_ID, buildStatusNotification(title, body));
    }

    private Notification buildStatusNotification(String title, String body) {
        PendingIntent pi = PendingIntent.getActivity(
                this, 0, new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL_STATUS)
                : new Notification.Builder(this);
        return b.setSmallIcon(R.drawable.ic_wifi)
                .setContentTitle(title)
                .setContentText(body)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
    }

    private void sendAlert(String title, String body, int id) {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        PendingIntent pi = PendingIntent.getActivity(
                this, id, new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL_ALERT)
                : new Notification.Builder(this);
        nm.notify(id, b.setSmallIcon(R.drawable.ic_block)
                .setContentTitle(title)
                .setContentText(body)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build());
    }

    private void createChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            NotificationChannel status = new NotificationChannel(
                    CHANNEL_STATUS, "Hotspot Monitor Status", NotificationManager.IMPORTANCE_LOW);
            status.setDescription("Ongoing indicator while monitoring hotspot clients");
            nm.createNotificationChannel(status);

            NotificationChannel alert = new NotificationChannel(
                    CHANNEL_ALERT, "Hotspot Device Alerts", NotificationManager.IMPORTANCE_HIGH);
            alert.setDescription("Alerts for new unknown or blocked devices joining your hotspot");
            nm.createNotificationChannel(alert);
        }
    }
}

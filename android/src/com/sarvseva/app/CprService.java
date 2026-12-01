package com.sarvseva.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

/**
 * Keeps the CPR count alive when the screen is off: a media-playback foreground
 * service holding a partial wake lock, with the beat, the spoken numbers and the
 * notification controls all running outside the WebView's lifecycle.
 */
public class CprService extends Service implements CprEngine.Listener {

    static final String ACTION_START = "com.sarvseva.app.cpr.START";
    static final String ACTION_STOP = "com.sarvseva.app.cpr.STOP";
    static final String ACTION_CONTINUE = "com.sarvseva.app.cpr.CONTINUE";
    static final String EXTRA_LOCALE = "locale";

    private static final String CHANNEL = "cpr_count";
    private static final int NOTICE_ID = 4712;

    /** What the WebView hears. Set while the activity is alive. */
    interface Bridge {
        void beat(int beat, int cycle);
        void breath(int cycle);
        void resumed();
        void stopped();
    }

    static Bridge bridge;
    private static boolean running = false;

    static boolean isRunning() {
        return running;
    }

    static void start(Context context, String locale) {
        Intent intent = new Intent(context, CprService.class);
        intent.setAction(ACTION_START);
        intent.putExtra(EXTRA_LOCALE, locale);
        if (Build.VERSION.SDK_INT >= 26) {
            context.startForegroundService(intent);
        } else {
            context.startService(intent);
        }
    }

    static void stop(Context context) {
        Intent intent = new Intent(context, CprService.class);
        intent.setAction(ACTION_STOP);
        context.startService(intent);
    }

    static void continueNow(Context context) {
        Intent intent = new Intent(context, CprService.class);
        intent.setAction(ACTION_CONTINUE);
        context.startService(intent);
    }

    private CprEngine engine;
    private PowerManager.WakeLock wake;
    private String locale = "en";
    private int lastBeat = 0;

    @Override
    public void onCreate() {
        super.onCreate();
        createChannel();
        engine = new CprEngine(this, this);
        PowerManager power = (PowerManager) getSystemService(POWER_SERVICE);
        if (power != null) {
            wake = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "sarvseva:cpr");
            wake.setReferenceCounted(false);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            engine.stop();
            stopSelf();
            return START_NOT_STICKY;
        }
        if (ACTION_CONTINUE.equals(action)) {
            engine.continueNow();
            return START_STICKY;
        }
        if (ACTION_START.equals(action) || action == null) {
            locale = intent == null ? locale : intent.getStringExtra(EXTRA_LOCALE);
            if (locale == null) locale = "en";
            running = true;
            if (wake != null && !wake.isHeld()) wake.acquire();
            startForegroundCompat(buildNotification(false));
            engine.setLocale(locale);
            engine.start(locale);
            return START_STICKY;
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        if (wake != null && wake.isHeld()) {
            try {
                wake.release();
            } catch (Throwable ignored) {
                // already released
            }
        }
        if (engine != null) engine.shutdown();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    // ---- engine callbacks -------------------------------------------------

    @Override
    public void onBeat(int beat, int cycle) {
        lastBeat = beat;
        if (bridge != null) bridge.beat(beat, cycle);
        // The notification changes once a cycle, not twice a second.
        if (beat == 1 || beat == 15 || beat == 30) notifyState(false);
    }

    @Override
    public void onBreath(int cycle) {
        if (bridge != null) bridge.breath(cycle);
        notifyState(true);
    }

    @Override
    public void onResumed() {
        if (bridge != null) bridge.resumed();
        notifyState(false);
    }

    @Override
    public void onStopped() {
        running = false;
        if (bridge != null) bridge.stopped();
    }

    // ---- notification -----------------------------------------------------

    private boolean hindi() {
        return "hi".equals(locale);
    }

    private void notifyState(boolean breath) {
        if (breath) {
            startForegroundCompat(buildNotification(true));
        } else {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(NOTICE_ID, buildNotification(false));
        }
    }

    private Notification buildNotification(boolean breath) {
        String title = hindi() ? "सीपीआर गिनती चल रही है" : "CPR count running";
        String text = breath
                ? (hindi() ? "दो साँस - तैयार होने पर जारी रखें" : "Two breaths - tap Continue when ready")
                : (hindi() ? "30 दबाव, फिर 2 साँस · 110 प्रति मिनट" : "30 compressions, then 2 breaths · 110 a minute");

        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        builder.setContentTitle(title)
                .setContentText(text)
                .setSmallIcon(icon())
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setContentIntent(launchIntent());

        if (Build.VERSION.SDK_INT >= 26) {
            Notification.Action stopAction = new Notification.Action.Builder(
                    null,
                    hindi() ? "रोकें" : "Stop",
                    serviceIntent(ACTION_STOP)).build();
            builder.addAction(stopAction);
            if (breath) {
                Notification.Action continueAction = new Notification.Action.Builder(
                        null,
                        hindi() ? "जारी रखें" : "Continue",
                        serviceIntent(ACTION_CONTINUE)).build();
                builder.addAction(continueAction);
            }
        }
        return builder.build();
    }

    /* This build has no generated R class, so the icon is looked up by name. */
    private int icon() {
        int id = getResources().getIdentifier("ic_launcher", "mipmap", getPackageName());
        return id != 0 ? id : android.R.drawable.stat_notify_sync;
    }

    private PendingIntent launchIntent() {
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_NEW_TASK);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getActivity(this, 1, open, flags);
    }

    private PendingIntent serviceIntent(String action) {
        Intent intent = new Intent(this, CprService.class);
        intent.setAction(action);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getService(this, ACTION_STOP.equals(action) ? 2 : 3, intent, flags);
    }

    private void startForegroundCompat(Notification notification) {
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTICE_ID, notification, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        } else {
            startForeground(NOTICE_ID, notification);
        }
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel channel = new NotificationChannel(
                CHANNEL,
                "CPR count",
                NotificationManager.IMPORTANCE_LOW);
        channel.setDescription("Shown while the 30:2 count is running");
        channel.setShowBadge(false);
        nm.createNotificationChannel(channel);
    }
}

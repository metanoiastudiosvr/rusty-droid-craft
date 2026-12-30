package dev.horizon.android;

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
import android.util.Log;

/**
 * Says in a notification that the app works on something long, with how far it is. Without it
 * Android stops an app the player has left, and the programs that it runs.
 */
public final class Working extends Service {
    private static final String TAG = "horizon";
    private static final String CHANNEL = "work";
    private static final int WORK = 1;

    private static Notification now;
    private static boolean foregroundBlocked;

    /**
     * Says how the work goes; {@code thousandths} is negative when nobody knows. An empty title
     * ends it.
     */
    static void say(Context context, String title, int thousandths) {
        // Always ensure the notification channel exists BEFORE starting the foreground service;
        // otherwise Android 8–16 kills the process with BadNotificationException ("invalid channel").
        NotificationManager notifications = manager(context);
        if (title == null || title.isEmpty()) {
            now = null;
            foregroundBlocked = false;
            try {
                context.stopService(new Intent(context, Working.class));
            } catch (RuntimeException e) {
                Log.w(TAG, "stopService failed", e);
            }
            if (notifications != null) {
                try {
                    notifications.cancel(WORK);
                } catch (RuntimeException e) {
                    Log.w(TAG, "cancel notification failed", e);
                }
            }
            return;
        }
        boolean first = now == null;
        now = builder(context, title).setOngoing(true)
                .setProgress(1000, Math.max(0, thousandths), thousandths < 0).build();
        if (!first || foregroundBlocked) {
            if (notifications != null) {
                try {
                    notifications.notify(WORK, now);
                } catch (RuntimeException e) {
                    Log.w(TAG, "notify failed", e);
                }
            }
            return;
        }
        try {
            context.startService(new Intent(context, Working.class));
        } catch (RuntimeException e) {
            // The player has left already or the system blocked foreground promotion:
            // keep the download running in-process instead of crashing the launcher.
            Log.w(TAG, "startService failed; continuing download without foreground service", e);
            foregroundBlocked = true;
        }
    }

    private static NotificationManager manager(Context context) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null) {
            return null;
        }
        try {
            manager.createNotificationChannel(new NotificationChannel(CHANNEL,
                    context.getString(R.string.notifications), NotificationManager.IMPORTANCE_LOW));
        } catch (RuntimeException e) {
            Log.w(TAG, "createNotificationChannel failed", e);
        }
        return manager;
    }

    private static Notification.Builder builder(Context context, String title) {
        Intent open = new Intent(context, LauncherActivity.class)
                .setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        return new Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.working)
                .setContentTitle(title)
                .setContentIntent(PendingIntent.getActivity(context, 0, open,
                        PendingIntent.FLAG_IMMUTABLE));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int id) {
        Notification notification = now;
        if (notification == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        manager(this);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(WORK, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            } else {
                startForeground(WORK, notification);
            }
        } catch (RuntimeException e) {
            // Never crash the app if Android 14–16 / One UI refuses foreground promotion.
            Log.w(TAG, "startForeground refused; continuing without foreground service", e);
            foregroundBlocked = true;
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}

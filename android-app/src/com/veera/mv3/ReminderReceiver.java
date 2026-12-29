package com.veera.mv3;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

public class ReminderReceiver extends BroadcastReceiver {
    public static final String EXTRA_TITLE = "reminder_title";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String title = intent.getStringExtra(EXTRA_TITLE);
        if (title == null || title.trim().isEmpty()) {
            title = "Scheduled reminder";
        }
        AlertNotifier.notifyUrgent(context, "Schedule Reminder", title.trim());
    }

    public static void scheduleReminder(Context context, String title, long triggerAtMs) {
        if (title == null || title.trim().isEmpty()) return;
        long now = System.currentTimeMillis();
        if (triggerAtMs <= now + 5000L) return;
        try {
            AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            Intent intent = new Intent(context, ReminderReceiver.class);
            intent.putExtra(EXTRA_TITLE, title.trim());
            int reqCode = Math.abs((title.trim() + triggerAtMs).hashCode());
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                flags |= PendingIntent.FLAG_IMMUTABLE;
            }
            PendingIntent pi = PendingIntent.getBroadcast(context, reqCode, intent, flags);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pi);
            } else {
                am.set(AlarmManager.RTC_WAKEUP, triggerAtMs, pi);
            }
            CallLogBus.log("[REMINDER] Scheduled: " + title.trim());
        } catch (Exception e) {
            CallLogBus.log("[REMINDER ERR] " + e.getMessage());
        }
    }
}

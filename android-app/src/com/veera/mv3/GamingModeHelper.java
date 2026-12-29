package com.veera.mv3;

import android.app.AppOpsManager;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Process;
import java.util.Locale;

/**
 * REQ-14: Auto-detect when a game app is in the foreground so MV3 stays
 * completely OFF during gaming (zero background inference, replies, alerts, or polling).
 */
public final class GamingModeHelper {
    private static final long LOOKBACK_MS = 120_000L; // last 2 minutes of usage events
    private static final long CACHE_MS = 1_500L;
    private static long lastCheckMs = 0L;
    private static boolean cachedActive = false;

    private GamingModeHelper() {}

    public static boolean hasUsageAccess(Context ctx) {
        try {
            AppOpsManager appOps = (AppOpsManager) ctx.getSystemService(Context.APP_OPS_SERVICE);
            if (appOps == null) return false;
            int mode = appOps.checkOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(),
                    ctx.getPackageName()
            );
            return mode == AppOpsManager.MODE_ALLOWED;
        } catch (Exception e) {
            return false;
        }
    }

    public static synchronized boolean isGamingActive(Context ctx) {
        if (ctx == null) return false;
        long now = System.currentTimeMillis();
        if ((now - lastCheckMs) < CACHE_MS) {
            return cachedActive;
        }
        lastCheckMs = now;
        cachedActive = detectForegroundGame(ctx, now);
        return cachedActive;
    }

    private static boolean detectForegroundGame(Context ctx, long now) {
        if (!hasUsageAccess(ctx)) return false;
        try {
            UsageStatsManager usm = (UsageStatsManager) ctx.getSystemService(Context.USAGE_STATS_SERVICE);
            if (usm == null) return false;
            UsageEvents events = usm.queryEvents(now - LOOKBACK_MS, now);
            if (events == null) return false;

            String lastPkg = null;
            long lastTs = 0L;
            UsageEvents.Event event = new UsageEvents.Event();
            while (events.hasNextEvent()) {
                events.getNextEvent(event);
                int type = event.getEventType();
                if (type == UsageEvents.Event.MOVE_TO_FOREGROUND
                        || type == UsageEvents.Event.ACTIVITY_RESUMED) {
                    if (event.getTimeStamp() >= lastTs) {
                        lastTs = event.getTimeStamp();
                        lastPkg = event.getPackageName();
                    }
                }
            }
            if (lastPkg == null || lastPkg.equals(ctx.getPackageName())) {
                return false;
            }
            return isGamePackage(ctx, lastPkg);
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean isGamePackage(Context ctx, String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        try {
            PackageManager pm = ctx.getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            if (ai.category == ApplicationInfo.CATEGORY_GAME) {
                return true;
            }
            if ((ai.flags & ApplicationInfo.FLAG_IS_GAME) != 0) {
                return true;
            }
        } catch (Exception ignored) {}

        // Lightweight fallback heuristic for games without CATEGORY_GAME metadata
        String l = pkg.toLowerCase(Locale.US);
        return l.contains("pubg")
                || l.contains("bgmi")
                || l.contains("freefire")
                || l.contains("dts.freefire")
                || l.contains("codm")
                || l.contains("callofduty")
                || l.contains("genshin")
                || l.contains("clash")
                || l.contains("minecraft")
                || l.contains("roblox")
                || l.contains("brawlstars")
                || l.contains("valorant")
                || l.contains("supercell")
                || l.contains("asphalt");
    }
}

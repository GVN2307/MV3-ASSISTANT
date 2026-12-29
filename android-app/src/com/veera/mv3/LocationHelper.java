package com.veera.mv3;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.Address;
import android.location.Geocoder;
import android.location.Location;
import android.location.LocationManager;
import java.util.List;
import java.util.Locale;

public final class LocationHelper {
    private LocationHelper() {}

    public static boolean hasPermission(Context ctx) {
        return ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                || ctx.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    public static Location getBestLastKnownLocation(Context ctx) {
        if (!hasPermission(ctx)) return null;
        LocationManager lm = (LocationManager) ctx.getSystemService(Context.LOCATION_SERVICE);
        if (lm == null) return null;
        String[] providers = new String[] {
                LocationManager.GPS_PROVIDER,
                LocationManager.NETWORK_PROVIDER,
                LocationManager.PASSIVE_PROVIDER
        };
        Location best = null;
        for (String p : providers) {
            try {
                Location loc = lm.getLastKnownLocation(p);
                if (loc == null) continue;
                if (best == null || loc.getTime() > best.getTime()) {
                    best = loc;
                }
            } catch (Exception ignored) {}
        }
        return best;
    }

    public static String getReadableLocation(Context ctx) {
        if (!hasPermission(ctx)) return null;
        Location loc = getBestLastKnownLocation(ctx);
        if (loc == null) return null;

        String coords = String.format(Locale.US, "%.4f, %.4f", loc.getLatitude(), loc.getLongitude());
        try {
            if (Geocoder.isPresent()) {
                Geocoder geocoder = new Geocoder(ctx, Locale.getDefault());
                List<Address> list = geocoder.getFromLocation(loc.getLatitude(), loc.getLongitude(), 1);
                if (list != null && !list.isEmpty()) {
                    Address a = list.get(0);
                    StringBuilder sb = new StringBuilder();
                    if (a.getSubLocality() != null && !a.getSubLocality().isEmpty()) {
                        sb.append(a.getSubLocality());
                    } else if (a.getFeatureName() != null && !a.getFeatureName().isEmpty()) {
                        sb.append(a.getFeatureName());
                    }
                    if (a.getLocality() != null && !a.getLocality().isEmpty()) {
                        if (sb.length() > 0) sb.append(", ");
                        sb.append(a.getLocality());
                    }
                    if (sb.length() > 0) {
                        return sb.toString() + " (" + coords + ")";
                    }
                }
            }
        } catch (Exception ignored) {}
        return coords;
    }
}

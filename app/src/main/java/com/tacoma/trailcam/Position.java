package com.tacoma.trailcam;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Looper;
import android.os.SystemClock;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** The text stamped on the video: local date and time, and the GPS position. */
final class Position implements LocationListener {
    private static final long STALE_NANOS = 5_000_000_000L;

    private final SimpleDateFormat clock = new SimpleDateFormat("yyyy-MM-dd  HH:mm:ss z", Locale.US);
    private volatile Location last;

    void start(Context context) {
        if (context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        context.getSystemService(LocationManager.class).requestLocationUpdates(
                LocationManager.GPS_PROVIDER, 1000, 0, this, Looper.getMainLooper());
    }

    void stop(Context context) {
        context.getSystemService(LocationManager.class).removeUpdates(this);
    }

    /** Called from one thread only, the one that draws the stamp. */
    String stamp() {
        // The time zone can change while running, so read it each time.
        clock.setTimeZone(java.util.TimeZone.getDefault());
        String time = clock.format(new Date());
        Location fix = last;
        // An old position is worse than none: say so instead of repeating it.
        if (fix == null || SystemClock.elapsedRealtimeNanos() - fix.getElapsedRealtimeNanos() > STALE_NANOS) {
            return time + "   NO GPS FIX";
        }
        double lat = fix.getLatitude();
        double lon = fix.getLongitude();
        return time + String.format(Locale.US, "   %.5f %s  %.5f %s",
                Math.abs(lat), lat >= 0 ? "N" : "S", Math.abs(lon), lon >= 0 ? "E" : "W");
    }

    @Override
    public void onLocationChanged(Location location) {
        last = location;
    }

    @Override
    public void onStatusChanged(String provider, int status, Bundle extras) {
    }

    @Override
    public void onProviderEnabled(String provider) {
    }

    @Override
    public void onProviderDisabled(String provider) {
    }
}

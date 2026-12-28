package dev.ex5.carkit.ambient;

import android.Manifest;
import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.SystemClock;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import dev.ex5.carkit.core.AppLog;
import dev.ex5.carkit.core.CoreService;
import dev.ex5.carkit.core.Module;
import dev.ex5.carkit.vhal.Proto;
import dev.ex5.carkit.vhal.Vhal;
import dev.ex5.carkit.vhal.VhalClient;

/**
 * "Ambient lights" inside the service, and the place that sunrise and sunset are computed for (also used by "Night
 * mode by sunrise and sunset").
 *
 * The place, in this order: a recent fix (at most PLACE_RECENT_MS old) from any of Android's providers (GPS, network,
 * fused, passive: the newest; asked with getLastKnownLocation, never requested), else the place typed in on the card,
 * else an older fix. A passive listener takes the places other apps (the navigation) ask for, at most every 30
 * minutes: Carkit never switches GPS on. The provider, age and accuracy of the fix in use are logged and shown.
 *
 * The alarms: one exact alarm at the next start or end of the sunset-to-sunrise window, not a wake-up (it only
 * matters while the head unit is awake; one that falls while it sleeps is delivered when it wakes up).
 */
public final class AmbientModule implements Module, AmbientRules.Host {
    public static final String ACTION_SETTINGS = "dev.ex5.carkit.ambient.SETTINGS";
    public static final String ACTION_SUN = "dev.ex5.carkit.ambient.SUN";
    public static final String EXTRA_PLANNED = "planned";

    private static final String PART = "ambient";
    private static final long LOCATION_MIN_MS = 30 * 60_000L;
    private static final float LOCATION_MIN_M = 5_000f;
    /** A new place moves the times only when it is this far from the one in use. */
    private static final float PLACE_CHANGE_M = 20_000f;
    /** A fix from Android is preferred to the place on the card while it is at most this old. */
    public static final long PLACE_RECENT_MS = 30L * 86_400_000L;

    /** The place in use, for the card and for the night mode. */
    public static final class Place {
        public final double lat, lon;
        /** "Android (gps, 3 h old, 12 m)" or "typed in on the card". */
        public final String source;
        public Place(double lat, double lon, String source) { this.lat = lat; this.lon = lon; this.source = source; }
        public String text() { return String.format(Locale.US, "%.2f, %.2f from %s", lat, lon, source); }
    }

    private final Context context;
    private final Handler handler;
    private final VhalClient vhal;
    private final AmbientSettings settings;
    private final AlarmManager alarms;
    private final LocationManager locations;
    private final Map<String, Runnable> timers = new HashMap<>();
    private final List<Runnable> placeListeners = new ArrayList<>();
    private AmbientRules rules;
    private volatile AmbientRules.Status status = new AmbientRules.Status();
    private volatile String placeText = "";
    private volatile Place place;            // the one in use (null: none)
    private volatile int nightMode = AmbientRules.UNKNOWN;
    private BroadcastReceiver screen;
    private LocationListener passive;
    private boolean running;
    private long alarmAt;

    public AmbientModule(Context context, Handler handler, VhalClient vhal) {
        this.context = context.getApplicationContext();
        this.handler = handler;
        this.vhal = vhal;
        this.settings = new AmbientSettings(context);
        this.alarms = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        this.locations = (LocationManager) context.getSystemService(Context.LOCATION_SERVICE);
    }

    public AmbientRules.Status status() { return status; }
    /** Which place the times are for, and where it comes from, for the card. */
    public String placeText() { return placeText; }
    /** The place in use, or null. */
    public Place place() { return place; }
    public int nightMode() { return nightMode; }
    /** Called (on the service's thread) when the place in use changes. */
    public void onPlaceChange(Runnable r) { placeListeners.add(r); }

    /** Today's sunrise and sunset at the place in use (no offsets), or null. */
    public SunCalc.Day today() {
        Place p = place;
        if (p == null) return null;
        return SunCalc.day(SunCalc.dayIndex(System.currentTimeMillis(), p.lon), p.lat, p.lon);
    }

    /** The driver's settings; 0.10.0: off while Custom Profiles does the same for that driver (never two apps on one thing). */
    private AmbientRules.Config config() {
        AmbientRules.Config c = settings.config();
        if (dev.ex5.carkit.profiles.Profiles.blocked(dev.ex5.carkit.profiles.CpState.AMBIENT)) { c.window = false; c.headlamps = false; }
        return c;
    }

    // ------------------------------------------------------------------ Module

    @Override public void start() {
        running = true;
        readAndroidPlace("when the app started");
        rules = new AmbientRules(this, config(), settings.saved(), sky());
        screen = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent intent) {
                if (!running) return;
                if (Intent.ACTION_SCREEN_ON.equals(intent.getAction())) {
                    rules.onDisplayOn();
                    publish();
                }
            }
        };
        try {
            context.registerReceiver(screen, new IntentFilter(Intent.ACTION_SCREEN_ON), null, handler);
        } catch (RuntimeException e) {
            log("the display waking up cannot be watched: " + e);
        }
        listenPassively();
        rules.start();
        planAlarm();
        publish();
    }

    @Override public void stop() {
        running = false;
        if (screen != null) { try { context.unregisterReceiver(screen); } catch (RuntimeException ignored) { } }
        if (passive != null) { try { locations.removeUpdates(passive); } catch (RuntimeException ignored) { } }
        for (Runnable r : timers.values()) handler.removeCallbacks(r);
        timers.clear();
    }

    @Override public void onVhalConnected() { rules.onConnected(); publish(); }
    @Override public void onVhalDisconnected(String why) {
        rules.onDisconnected();
        nightMode = AmbientRules.UNKNOWN;
        publish();
    }

    @Override public void onValues(List<Proto.PropValue> values) {
        for (Proto.PropValue v : values) {
            if (!v.hasInt()) continue;
            int x = v.ints.get(0);
            if (v.prop == Vhal.AMBIENT_LAMP) {
                rules.onLamp(x);
            } else if (v.prop == Vhal.HEADLIGHTS) {
                rules.onHeadlights(x);
            } else if (v.prop == Vhal.NIGHT_MODE) {
                if (x != nightMode) {
                    nightMode = x;
                    log("car: night mode " + (x != 0 ? "NIGHT" : "DAY") + " (" + x + "), for comparison: " + sunText());
                }
            }
        }
        publish();
    }

    @Override public boolean onCommand(Intent intent) {
        String action = intent.getAction();
        if (ACTION_SETTINGS.equals(action)) {
            readAndroidPlace(null);
            rules.update(config(), sky());     // 0.6.1: one moment, judged on the new window (see AmbientRules.update)
            planAlarm();
            publish();
            for (Runnable r : placeListeners) r.run();
            return true;
        }
        if (ACTION_SUN.equals(action)) {
            long planned = intent.getLongExtra(EXTRA_PLANNED, 0);
            alarmAt = 0;
            settings.setAlarmAt(0);
            log("window alarm, planned for " + time(planned) + ", " + ((System.currentTimeMillis() - planned) / 1000) + " s late");
            rules.onTransition();
            planAlarm();
            publish();
            return true;
        }
        return false;
    }

    private void publish() { status = rules.status(); }

    // ------------------------------------------------------------------ AmbientRules.Host

    @Override public long wall() { return System.currentTimeMillis(); }
    @Override public long elapsed() { return SystemClock.elapsedRealtime(); }
    @Override public boolean sendLamp(int value) { return vhal.setInt(Vhal.AMBIENT_LAMP, value); }
    @Override public void log(String line) { AppLog.write(PART, line); }
    @Override public void save(AmbientRules.Saved saved) { settings.save(saved); }

    @Override public void later(final String timer, long delayMs) {
        cancel(timer);
        Runnable r = new Runnable() {
            @Override public void run() {
                if (timers.get(timer) != this) return;
                timers.remove(timer);
                if (!running) return;
                rules.onTimer(timer);
                publish();
            }
        };
        timers.put(timer, r);
        handler.postDelayed(r, delayMs);
    }

    @Override public void cancel(String timer) {
        Runnable r = timers.remove(timer);
        if (r != null) handler.removeCallbacks(r);
    }

    // ------------------------------------------------------------------ the window

    /** The window in use: the tests' list when there is one, else the sun at the place in use, with the offsets. */
    private AmbientRules.Sky sky() {
        AmbientRules.Config c = config();
        final long before = c.beforeMin * 60_000L, after = c.afterMin * 60_000L;
        choosePlace();
        String test = settings.testEvents();
        if (!test.isEmpty()) {
            final List<SunCalc.Event> events = SunCalc.shift(parseEvents(test), before, after);
            placeText = "test times (" + events.size() + " sunrises and sunsets set over ADB)";
            return now -> AmbientRules.Phase.from(events, now, null, "test times");
        }
        final Place p = place;
        if (p == null) {
            final String why = placeText;
            return now -> AmbientRules.Phase.unknown(why);
        }
        final String where = p.text();
        return now -> {
            List<SunCalc.Event> events = SunCalc.shift(SunCalc.events(now, p.lat, p.lon, 2, 2), before, after);
            SunCalc.Day today = SunCalc.day(SunCalc.dayIndex(now, p.lon), p.lat, p.lon);
            Boolean polar = today.kind == SunCalc.MIDNIGHT_SUN ? Boolean.TRUE : today.kind == SunCalc.POLAR_NIGHT ? Boolean.FALSE : null;
            return AmbientRules.Phase.from(events, now, polar, where);
        };
    }

    static List<SunCalc.Event> parseEvents(String text) {
        List<SunCalc.Event> out = new ArrayList<>();
        for (String part : text.split(",")) {
            String[] kv = part.trim().split(":");
            if (kv.length != 2) continue;
            try {
                out.add(new SunCalc.Event("rise".equals(kv[0].trim()), Long.parseLong(kv[1].trim())));
            } catch (NumberFormatException ignored) { }
        }
        out.sort((a, b) -> Long.compare(a.at, b.at));
        return out;
    }

    /** "sunrise 08:47, sunset 16:29 today" at the place in use, for the log. */
    public String sunText() {
        SunCalc.Day d = today();
        if (d == null) return "sunrise and sunset not known";
        if (d.kind == SunCalc.MIDNIGHT_SUN) return "midnight sun today";
        if (d.kind == SunCalc.POLAR_NIGHT) return "polar night today";
        SimpleDateFormat f = new SimpleDateFormat("HH:mm", Locale.US);
        return "sunrise " + f.format(new Date(d.rise)) + ", sunset " + f.format(new Date(d.set)) + " today";
    }

    private void planAlarm() {
        AmbientRules.Phase p = rules.phase();
        long at;
        if (!p.known || !config().window) at = 0;
        else if (p.nextAt != 0) at = p.nextAt + 1_000;               // a moment after, so that it is surely the new window or day
        else at = System.currentTimeMillis() + SunCalc.DAY_MS;       // polar day or night: look again tomorrow
        if (at == alarmAt) return;
        PendingIntent pi = pending(at);
        if (at == 0) {
            alarms.cancel(pi);
            alarmAt = 0;
            settings.setAlarmAt(0);
            return;
        }
        try {
            alarms.setExact(AlarmManager.RTC, at, pi);
        } catch (RuntimeException e) {
            log("the window alarm could not be set: " + e);
            return;
        }
        alarmAt = at;
        settings.setAlarmAt(at);
        log("alarm set for " + (p.nextAt != 0 ? "the window's " + (p.day ? "start" : "end") + " at " + time(p.nextAt) : "a look tomorrow (" + p.key + ")"));
    }

    private PendingIntent pending(long at) {
        Intent i = new Intent(context, CoreService.class).setAction(ACTION_SUN).putExtra(EXTRA_PLANNED, at);
        return PendingIntent.getForegroundService(context, 3, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    // ------------------------------------------------------------------ the place

    private boolean hasLocationPermission() {
        return context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                || context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    /** Picks the place in use: a recent fix from Android, else the card, else an older fix. */
    private void choosePlace() {
        Place was = place;
        Place now = null;
        long age = settings.hasAndroidPlace() ? System.currentTimeMillis() - settings.androidAt() : Long.MAX_VALUE;
        double[] manual = settings.manualPlace();
        if (settings.hasAndroidPlace() && age <= PLACE_RECENT_MS) {
            now = new Place(settings.androidLat(), settings.androidLon(), androidText(age));
        } else if (manual != null) {
            now = new Place(manual[0], manual[1], "the place typed in on the card" + (settings.hasAndroidPlace() ? " (Android's last fix is " + age(age) + " old)" : ""));
        } else if (settings.hasAndroidPlace()) {
            now = new Place(settings.androidLat(), settings.androidLon(), androidText(age) + ", OLD");
        }
        place = now;
        placeText = now != null ? now.text() : "no place: Android has given no location" + (hasLocationPermission() ? "" : " (location permission not given)")
                + " and none is typed in on the card";
        boolean changed = (was == null) != (now == null) || (was != null && (was.lat != now.lat || was.lon != now.lon));
        if (changed) log("place in use: " + placeText + "; " + sunText());
    }

    private String androidText(long age) {
        float acc = settings.androidAccuracy();
        return "Android's last location (" + settings.androidProvider() + ", " + age(age) + " old" + (acc > 0 ? String.format(Locale.US, ", %.0f m", acc) : "") + ")";
    }

    /** Takes the newest of Android's last known locations, if it has one. Asks for nothing new. */
    private void readAndroidPlace(String when) {
        if (!hasLocationPermission() || locations == null) return;
        Location best = null;
        StringBuilder seen = new StringBuilder();
        for (String provider : new String[] { LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, "fused", LocationManager.PASSIVE_PROVIDER }) {
            try {
                Location l = locations.getLastKnownLocation(provider);
                seen.append(seen.length() == 0 ? "" : ", ").append(provider).append(": ")
                        .append(l == null ? "none" : age(System.currentTimeMillis() - l.getTime()) + " old" + (l.hasAccuracy() ? String.format(Locale.US, ", %.0f m", l.getAccuracy()) : ""));
                if (l != null && (best == null || l.getTime() > best.getTime())) best = l;
            } catch (RuntimeException e) {   // a provider that does not exist, or no permission for it
                seen.append(seen.length() == 0 ? "" : ", ").append(provider).append(": not available");
            }
        }
        if (when != null) log("Android's last known locations (" + when + "): " + seen);
        if (best != null) take(best, when);
    }

    private void take(Location l, String when) {
        boolean had = settings.hasAndroidPlace();
        float[] d = new float[1];
        if (had) Location.distanceBetween(settings.androidLat(), settings.androidLon(), l.getLatitude(), l.getLongitude(), d);
        if (had && l.getTime() <= settings.androidAt()) return;
        settings.setAndroidPlace(l.getLatitude(), l.getLongitude(), l.getTime(), l.getProvider(), l.hasAccuracy() ? l.getAccuracy() : 0f);
        if (!had || d[0] >= PLACE_CHANGE_M) {
            if (when != null) log(String.format(Locale.US, "place from Android (%s, %s old, accuracy %s): %.2f, %.2f", l.getProvider(), age(System.currentTimeMillis() - l.getTime()),
                    l.hasAccuracy() ? String.format(Locale.US, "%.0f m", l.getAccuracy()) : "not given", l.getLatitude(), l.getLongitude())
                    + (had ? String.format(Locale.US, ", %.0f km from the last one", d[0] / 1000f) : ""));
            if (rules != null) {
                rules.setSky(sky());
                planAlarm();
                for (Runnable r : placeListeners) r.run();
            }
        }
    }

    private void listenPassively() {
        if (!hasLocationPermission() || locations == null) {
            log("no location permission: the place comes from the card only (pm grant --user 10 dev.ex5.carkit android.permission.ACCESS_FINE_LOCATION)");
            return;
        }
        passive = new LocationListener() {
            @Override public void onLocationChanged(Location l) { if (running) { take(l, "passive"); publish(); } }
            @Override public void onStatusChanged(String provider, int status, Bundle extras) { }
            @Override public void onProviderEnabled(String provider) { }
            @Override public void onProviderDisabled(String provider) { }
        };
        try {
            locations.requestLocationUpdates(LocationManager.PASSIVE_PROVIDER, LOCATION_MIN_MS, LOCATION_MIN_M, passive, handler.getLooper());
        } catch (RuntimeException e) {
            passive = null;
            log("places from other apps cannot be taken: " + e);
        }
    }

    // ------------------------------------------------------------------ text

    private static String time(long at) { return at == 0 ? "?" : new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date(at)); }

    public static String age(long ms) {
        long min = Math.max(0, ms / 60_000);
        if (min < 60) return min + " min";
        if (min < 48 * 60) return (min / 60) + " h";
        return (min / 1440) + " days";
    }
}

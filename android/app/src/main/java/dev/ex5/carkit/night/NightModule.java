package dev.ex5.carkit.night;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.SystemClock;

import java.util.Calendar;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import dev.ex5.carkit.ambient.AmbientModule;
import dev.ex5.carkit.ambient.SunCalc;
import dev.ex5.carkit.core.AppLog;
import dev.ex5.carkit.core.CoreService;
import dev.ex5.carkit.core.Module;
import dev.ex5.carkit.vhal.Proto;
import dev.ex5.carkit.vhal.Vhal;
import dev.ex5.carkit.vhal.VhalClient;

/**
 * "Night mode by sunrise and sunset" inside the service: today's sunrise and sunset at the place the ambient light
 * uses (Android's last location or the card), the car's present CUSTOM_DAY_TIME / CUSTOM_NIGHT_TIME, a daily
 * non-waking alarm a little after midnight, and the display waking up, handed to NightRules.
 *
 * Custom Profiles writes the same two properties. Whether it is installed is looked up (its switch cannot be read by
 * another app) and shown; the comparison in NightRules is what stops a fight.
 */
public final class NightModule implements Module, NightRules.Host {
    public static final String ACTION_SETTINGS = "dev.ex5.carkit.night.SETTINGS";
    public static final String ACTION_DAILY = "dev.ex5.carkit.night.DAILY";
    /** Custom Profiles' package names seen so far. */
    static final String[] CUSTOM_PROFILES = { "com.yahooeu2k.ex5.profiles", "com.yahooeu2k.ex5.profilesu" };

    private static final String PART = "night";

    private final Context context;
    private final Handler handler;
    private final VhalClient vhal;
    private final AmbientModule ambient;
    private final NightSettings settings;
    private final AlarmManager alarms;
    private final Map<String, Runnable> timers = new HashMap<>();
    private NightRules rules;
    private volatile NightRules.Status status = new NightRules.Status();
    private volatile String otherApp = "";
    private BroadcastReceiver screen;
    private boolean running;
    private long alarmAt;

    public NightModule(Context context, Handler handler, VhalClient vhal, AmbientModule ambient) {
        this.context = context.getApplicationContext();
        this.handler = handler;
        this.vhal = vhal;
        this.ambient = ambient;
        this.settings = new NightSettings(context);
        this.alarms = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
    }

    public NightRules.Status status() { return status; }
    /** Custom Profiles' package when it is installed, else "". */
    public String otherApp() { return otherApp; }

    /** The driver's settings; 0.10.0: off while Custom Profiles does the same for that driver (never two apps on one thing). */
    private NightRules.Config config() {
        NightRules.Config c = settings.config();
        if (dev.ex5.carkit.profiles.Profiles.blocked(dev.ex5.carkit.profiles.CpState.NIGHT)) { c.on = false; }
        return c;
    }

    // ------------------------------------------------------------------ Module

    @Override public void start() {
        running = true;
        otherApp = findOtherApp();
        rules = new NightRules(this, config(), settings.saved());
        if (!otherApp.isEmpty()) log("Custom Profiles is installed (" + otherApp + "): if its \"Auto night/day mode based on sunrise/sunset\" is on, it writes the same times; Carkit compares before each write and stops if they were changed by someone else");
        ambient.onPlaceChange(() -> { if (running) { rules.setWanted(wanted(), "the place changed"); publish(); } });
        screen = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent intent) {
                if (running && Intent.ACTION_SCREEN_ON.equals(intent.getAction())) {
                    rules.setWanted(wanted(), "the date changed");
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
        rules.start(wanted());
        planAlarm();
        publish();
    }

    @Override public void stop() {
        running = false;
        if (screen != null) { try { context.unregisterReceiver(screen); } catch (RuntimeException ignored) { } }
        for (Runnable r : timers.values()) handler.removeCallbacks(r);
        timers.clear();
    }

    @Override public void onVhalConnected() { rules.onConnected(); publish(); }
    @Override public void onVhalDisconnected(String why) { rules.onDisconnected(); publish(); }

    @Override public void onValues(List<Proto.PropValue> values) {
        boolean any = false;
        for (Proto.PropValue v : values) {
            if (!v.hasInt()) continue;
            if (v.prop == Vhal.CUSTOM_DAY_TIME) { rules.onCarTime(true, v.ints.get(0)); any = true; }
            else if (v.prop == Vhal.CUSTOM_NIGHT_TIME) { rules.onCarTime(false, v.ints.get(0)); any = true; }
        }
        if (any) publish();
    }

    @Override public boolean onCommand(Intent intent) {
        String action = intent.getAction();
        if (ACTION_SETTINGS.equals(action)) {
            otherApp = findOtherApp();
            NightRules.Config c = config();
            rules.setWanted(wanted(c), "the settings were changed");
            rules.setConfig(c);
            planAlarm();
            publish();
            return true;
        }
        if (ACTION_DAILY.equals(action)) {
            alarmAt = 0;
            settings.setAlarmAt(0);
            log("daily look");
            rules.setWanted(wanted(), "a new day");
            planAlarm();
            publish();
            return true;
        }
        return false;
    }

    private void publish() { status = rules.status(); }

    // ------------------------------------------------------------------ the times

    private NightRules.Wanted wanted() { return wanted(config()); }

    private NightRules.Wanted wanted(NightRules.Config c) {
        NightRules.Wanted w = new NightRules.Wanted();
        AmbientModule.Place p = ambient.place();
        if (p == null) {
            w.source = "no place known (see the ambient light card)";
            return w;
        }
        long now = System.currentTimeMillis();
        SunCalc.Day d = SunCalc.day(SunCalc.dayIndex(now, p.lon), p.lat, p.lon);
        if (d.kind != SunCalc.NORMAL) {
            w.source = (d.kind == SunCalc.MIDNIGHT_SUN ? "midnight sun" : "polar night") + " at " + p.text() + ": no sunrise or sunset today";
            return w;
        }
        w.known = true;
        w.day = NightRules.toHhmm(minuteOfDay(d.rise) + c.dayOffsetMin);
        w.night = NightRules.toHhmm(minuteOfDay(d.set) + c.nightOffsetMin);
        w.source = "sunrise " + NightRules.hhmm(NightRules.toHhmm(minuteOfDay(d.rise))) + ", sunset " + NightRules.hhmm(NightRules.toHhmm(minuteOfDay(d.set)))
                + " at " + p.text();
        return w;
    }

    private static int minuteOfDay(long at) {
        Calendar cal = Calendar.getInstance();
        cal.setTimeInMillis(at);
        return cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE);
    }

    private void planAlarm() {
        PendingIntent pi = PendingIntent.getForegroundService(context, 4, new Intent(context, CoreService.class).setAction(ACTION_DAILY),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        if (!config().on) {
            alarms.cancel(pi);
            alarmAt = 0;
            settings.setAlarmAt(0);
            return;
        }
        Calendar cal = Calendar.getInstance();
        cal.add(Calendar.DAY_OF_YEAR, 1);
        cal.set(Calendar.HOUR_OF_DAY, 0);
        cal.set(Calendar.MINUTE, 5);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        long at = cal.getTimeInMillis();
        if (at == alarmAt) return;
        try {
            alarms.setExact(AlarmManager.RTC, at, pi);
            alarmAt = at;
            settings.setAlarmAt(at);
        } catch (RuntimeException e) {
            log("the daily alarm could not be set: " + e);
        }
    }

    private String findOtherApp() {
        PackageManager pm = context.getPackageManager();
        for (String name : CUSTOM_PROFILES) {
            try {
                pm.getPackageInfo(name, 0);
                return name;
            } catch (PackageManager.NameNotFoundException ignored) { }
        }
        return "";
    }

    // ------------------------------------------------------------------ NightRules.Host

    @Override public long elapsed() { return SystemClock.elapsedRealtime(); }

    @Override public boolean sendTimes(int day, int night) {
        return vhal.setInt(Vhal.CUSTOM_DAY_TIME, day) && vhal.setInt(Vhal.CUSTOM_NIGHT_TIME, night);
    }

    @Override public void log(String line) { AppLog.write(PART, line); }
    @Override public void save(NightRules.Saved saved) { settings.save(saved); }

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
}

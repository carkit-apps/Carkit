package dev.ex5.carkit.core;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Process;
import android.os.SystemClock;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

import dev.ex5.carkit.BuildConfig;
import dev.ex5.carkit.MainActivity;
import dev.ex5.carkit.R;
import dev.ex5.carkit.adb.AdbKeepModule;
import dev.ex5.carkit.adb.AdbKeeper;
import dev.ex5.carkit.ambient.AmbientModule;
import dev.ex5.carkit.ambient.AmbientRules;
import dev.ex5.carkit.charge.ChargeLimitModule;
import dev.ex5.carkit.charge.ChargeLimiter;
import dev.ex5.carkit.charge.ChargeSettings;
import dev.ex5.carkit.ha.HaLink;
import dev.ex5.carkit.night.NightModule;
import dev.ex5.carkit.night.NightRules;
import dev.ex5.carkit.night.NightSettings;
import dev.ex5.carkit.rescue.DealerModule;
import dev.ex5.carkit.rescue.DealerRules;
import dev.ex5.carkit.vhal.Proto;
import dev.ex5.carkit.vhal.Vhal;
import dev.ex5.carkit.vhal.VhalClient;
import dev.ex5.carkit.wifi.WifiModule;
import dev.ex5.carkit.wifi.WifiRules;
import dev.ex5.carkit.aa.AaModule;
import dev.ex5.carkit.aa.Projection;
import dev.ex5.carkit.adb.AdbSettings;
import dev.ex5.carkit.speaker.SpeakerModule;
import dev.ex5.carkit.unlock.UnlockModule;

/**
 * The app's one long-running part: a foreground service that holds the connection to the car's vehicle service
 * and the modules that use it. Started when the head unit starts, when the app is opened, and by the app's alarms.
 * Everything the modules do runs on one worker thread.
 */
public final class CoreService extends Service {
    public static final String CHANNEL = "running";
    /** The foreground notification's id: 0.7.4, the charging notification takes its place while plugged in. */
    public static final int NOTIFICATION = 1;
    private static volatile CoreService instance;

    private HandlerThread thread;
    private Handler handler;
    private VhalClient vhal;
    private ChargeLimitModule charge;
    private AdbKeepModule adb;
    private AmbientModule ambient;
    private NightModule night;
    private WifiModule wifi;
    private DealerModule rescue;
    private HaLink ha;
    private Projection projection;
    private AaModule aa;
    private SpeakerModule speaker;
    private UnlockModule unlock;
    private dev.ex5.carkit.door.DoorModule door;
    private dev.ex5.carkit.aaunlock.AaUnlockModule aaUnlock;
    private dev.ex5.carkit.trip.TripModule trip;
    private dev.ex5.carkit.look.LookModule look;
    private dev.ex5.carkit.awake.AwakeModule awake;
    private dev.ex5.carkit.comfort.ComfortModule comfort;
    private dev.ex5.carkit.bluetooth.BluetoothModule bluetooth;
    private dev.ex5.carkit.profiles.ProfilesModule profiles;
    private RootModule root;

    public RootModule root() { return root; }
    private final List<Module> modules = new ArrayList<>();

    public dev.ex5.carkit.profiles.ProfilesModule profiles() { return profiles; }

    /** Custom Profiles has another driver, or does other things itself: the parts with settings per driver read theirs again. */
    private void profileChanged(boolean other) {
        ambient.onCommand(new Intent(AmbientModule.ACTION_SETTINGS));
        night.onCommand(new Intent(NightModule.ACTION_SETTINGS));
        comfort.onCommand(new Intent(dev.ex5.carkit.comfort.ComfortModule.ACTION_SETTINGS));
        ha.settingsChanged();
        if (aa != null) aa.onProfile();
    }

    public static CoreService get() { return instance; }

    /** Starts the service, with an intent for one of its modules or none. */
    public static void start(Context context, Intent command) {
        if (!Consent.mayRun(context)) return;     // 0.10.1: a new install does nothing before the terms are accepted
        Intent i = command != null ? new Intent(command) : new Intent();
        i.setClass(context, CoreService.class);
        try {
            context.startForegroundService(i);
        } catch (RuntimeException e) {
            AppLog.write("app", "the service could not be started: " + e);
        }
    }

    public ChargeLimitModule charge() { return charge; }
    public AdbKeepModule adb() { return adb; }
    public AmbientModule ambient() { return ambient; }
    public NightModule night() { return night; }
    public WifiModule wifi() { return wifi; }
    public DealerModule rescue() { return rescue; }
    public HaLink ha() { return ha; }
    public AaModule aa() { return aa; }
    public SpeakerModule speaker() { return speaker; }
    public UnlockModule unlock() { return unlock; }
    public dev.ex5.carkit.door.DoorModule door() { return door; }
    public dev.ex5.carkit.aaunlock.AaUnlockModule aaUnlock() { return aaUnlock; }
    public dev.ex5.carkit.trip.TripModule trip() { return trip; }
    public dev.ex5.carkit.look.LookModule look() { return look; }
    public dev.ex5.carkit.awake.AwakeModule awake() { return awake; }
    public dev.ex5.carkit.comfort.ComfortModule comfort() { return comfort; }
    public dev.ex5.carkit.bluetooth.BluetoothModule bluetooth() { return bluetooth; }

    /** The foreground notification when there is nothing to say (not plugged in, or the charging notification off). */
    public static Notification plainNotification(Context c) {
        Notification.Builder b = new Notification.Builder(c, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(c.getString(R.string.app_name))
                .setContentText(c.getString(R.string.notification_text))
                .setContentIntent(PendingIntent.getActivity(c, 0, new Intent(c, MainActivity.class), PendingIntent.FLAG_IMMUTABLE))
                .setOngoing(true)
                .setOnlyAlertOnce(true);
        // 0.7.4: hides the charging icon in Flyme's top bar (ChargeNotice.topBar).
        dev.ex5.carkit.charge.ChargeNotice.topBar(c, b, dev.ex5.carkit.charge.ChargeNotice.K_PLAIN, "");
        return b.build();
    }

    @Override public void onCreate() {
        super.onCreate();
        AppLog.init(this);
        Root.init(this);
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, getString(R.string.channel_running), NotificationManager.IMPORTANCE_LOW));
        startForeground(NOTIFICATION, plainNotification(this));

        thread = new HandlerThread("carkit-core");
        thread.start();
        handler = new Handler(thread.getLooper());
        vhal = new VhalClient(Vhal.HOST, Vhal.PORT, "carkit", handler::post, new VhalClient.Listener() {
            @Override public void onConnected() { for (Module m : modules) m.onVhalConnected(); }
            @Override public void onDisconnected(String why) { for (Module m : modules) m.onVhalDisconnected(why); }
            @Override public void onValues(List<Proto.PropValue> values) { for (Module m : modules) m.onValues(values); }
            @Override public void onSetStatus(int statusCode) { AppLog.write("vhal", "the car answered a set with status " + statusCode); }
            @Override public void onNote(String text) { AppLog.write("vhal", text); }
        });
        charge = new ChargeLimitModule(this, handler, vhal);
        modules.add(charge);
        adb = new AdbKeepModule(this, handler);
        modules.add(adb);
        root = new RootModule(this, handler, adb);     // 0.11.6
        modules.add(root);
        profiles = new dev.ex5.carkit.profiles.ProfilesModule(this, handler, adb, this::profileChanged);   // 0.10.0: Custom Profiles' driver and settings, before the parts that go by them
        modules.add(profiles);
        ambient = new AmbientModule(this, handler, vhal);
        modules.add(ambient);
        night = new NightModule(this, handler, vhal, ambient);     // after the ambient light: it uses its place
        modules.add(night);
        wifi = new WifiModule(this, handler, charge);     // after the charge limit: it reads its plug state
        modules.add(wifi);
        projection = new Projection(this, handler);
        aa = new AaModule(this, handler, projection, adb);     // after Wi-Fi at home, which asks it whether AA wants the radio
        modules.add(aa);
        wifi.setAa(aa, projection);
        awake = new dev.ex5.carkit.awake.AwakeModule(this, handler, vhal, charge, wifi);   // 0.8.0: keep the car awake at home (off by default)
        modules.add(awake);
        aaUnlock = new dev.ex5.carkit.aaunlock.AaUnlockModule(this, handler, adb, projection);   // 0.6.6: Android Auto, typing while driving (off by default)
        modules.add(aaUnlock);
        speaker = new SpeakerModule(this, handler, adb);    // 0.6.0: the Loudspeaker (gear and speed from the car)
        modules.add(speaker);
        unlock = new UnlockModule(this, handler, charge);   // 0.6.1: unlock again to stop charging
        modules.add(unlock);
        door = new dev.ex5.carkit.door.DoorModule(this, handler, vhal, charge);   // 0.6.1: stop charging when a door opens (0.6.2: the EX5's door signal)
        modules.add(door);
        trip = new dev.ex5.carkit.trip.TripModule(this, handler, vhal);   // 0.6.7: end a trip when the car turns off (off by default)
        modules.add(trip);
        awake.setTrip(trip);     // 0.8.5: keep the car awake reads the live usage mode from the trip module
        awake.setAdb(adb);       // 0.8.6: an ADB window opened from the laptop holds the car (plugged in, charging stopped)
        look = new dev.ex5.carkit.look.LookModule(this, handler, adb, trip);   // Car appearance (0.8.4: the usage mode from the trip module): the 3D car of the 360 view (as root, only in P)
        modules.add(look);
        comfort = new dev.ex5.carkit.comfort.ComfortModule(this, handler, vhal, trip, awake);   // 0.9.0: rapid cooling, climate off when left, seat massage (all off by default); after the trip module (its trip number) and keep-awake (which has the climate while it holds)
        modules.add(comfort);
        bluetooth = new dev.ex5.carkit.bluetooth.BluetoothModule(this, handler);   // 0.12.0: the car's Bluetooth off when it has been left (off by default)
        modules.add(bluetooth);
        rescue = new DealerModule(this, handler, vhal);
        modules.add(rescue);
        ha = new HaLink(this, handler, charge, vhal);   // last: it only hands values on, after the others have seen them
        ha.setClimateAsked(awake::climateAsked);
        modules.add(ha);
        handler.post(() -> {
            AppLog.write("app", "service started: version " + BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + "), Android user "
                    + (Process.myUid() / 100000) + ", head unit up " + (SystemClock.elapsedRealtime() / 1000) + " s, of which asleep "
                    + ((SystemClock.elapsedRealtime() - SystemClock.uptimeMillis()) / 1000) + " s");
            new AdbSettings(this).migrate(System.currentTimeMillis());     // 0.5.0: "ADB on request" (before the modules read it)
            ProxyCleanup.once(this);       // 0.6.3: the internet client moved to its own app; a proxy Carkit left set is cleared once
            for (Module m : modules) m.start();
            vhal.start();
        });
        instance = this;
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && intent.getAction() != null) {
            final Intent command = new Intent(intent);
            handler.post(() -> {
                for (Module m : modules) if (m.onCommand(command)) return;
            });
        }
        return START_STICKY;
    }

    @Override public void onDestroy() {
        instance = null;
        AppLog.write("app", "service stopped");
        // 0.8.5: keep the car awake writes nothing at a stop (the next start takes the hold over); it only logs it
        final java.util.concurrent.CountDownLatch released = new java.util.concurrent.CountDownLatch(1);
        handler.post(() -> { try { if (awake != null) awake.releaseForStop(); } finally { released.countDown(); } });
        try { released.await(3, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
        vhal.stop();
        handler.post(() -> { for (Module m : modules) m.stop(); });
        thread.quitSafely();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    /** What the app knows right now, for `am broadcast ... debug.STATUS` and the tests. */
    public String statusJson() {
        try {
            ChargeLimiter.Status s = charge.status();
            ChargeLimiter.Config c = new ChargeSettings(this).config();
            JSONObject o = new JSONObject();
            o.put("service", true);
            o.put("version", BuildConfig.VERSION_NAME);
            o.put("connected", s.connected);
            o.put("state", s.state);
            o.put("plugged", s.plugged);
            o.put("charging", s.charging);
            o.put("chargingFrom", s.chargingFrom);
            o.put("soc", num(s.soc));
            o.put("powerKw", num(s.powerKw));
            o.put("currentA", num(s.currentA));
            o.put("plug", s.plug == ChargeLimiter.UNKNOWN ? JSONObject.NULL : s.plug);
            o.put("acSwitch", s.acSwitch == ChargeLimiter.UNKNOWN ? JSONObject.NULL : s.acSwitch);
            o.put("chargeState", s.chargeState == ChargeLimiter.UNKNOWN ? JSONObject.NULL : s.chargeState);
            o.put("stopAt", s.stopAt);
            o.put("stopSoc", num(s.stopSoc));
            o.put("stopsSent", s.stopsSent);
            o.put("restops", s.restops);
            o.put("maxRestops", dev.ex5.carkit.charge.ChargeLimiter.MAX_RESTOPS);
            o.put("exempt", s.exempt);
            o.put("lastFullAt", s.lastFullAt);
            o.put("baselineAt", s.baselineAt);
            o.put("etaMs", s.etaMs);
            o.put("etaText", charge.etaText());
            o.put("enabled", c.enabled);
            o.put("limit", c.limitPct);
            o.put("fullDays", c.fullEveryDays);
            o.put("fullNext", c.fullNext);
            o.put("sendStop", c.sendStop);
            // 0.7.2: the capacity is the car's own figure (packKwh, the old setting, is gone)
            dev.ex5.carkit.charge.BatteryHealth.Figure fig = charge.capacity();
            o.put("capacityKwh", num(fig.kwh));
            o.put("capacityFrom", fig.from);
            java.util.List<dev.ex5.carkit.charge.BatteryHealth.Entry> he = charge.healthEntries();
            JSONObject bh = new JSONObject();
            bh.put("entries", he.size());
            org.json.JSONArray rows = new org.json.JSONArray();
            for (int i = Math.max(0, he.size() - 10); i < he.size(); i++) rows.put(he.get(i).csv());
            bh.put("last", rows);
            o.put("batteryHealth", bh);
            o.put("manualStopAt", s.manualStopAt);
            o.put("manualStopSoc", num(s.manualStopSoc));
            o.put("lastManual", charge.lastManual());
            o.put("lastManualAt", charge.lastManualAt());
            o.put("unlock", unlock.statusJson());
            o.put("manualStopBy", s.manualStopBy);
            o.put("canResume", s.canResume);
            o.put("button", s.button);
            o.put("noticeOn", new dev.ex5.carkit.charge.ChargeSettings(this).noticeOn());     // "Charging icon in the top bar"
            o.put("door", door.statusJson());
            o.put("trip", trip.statusJson());
            o.put("look", look.statusJson());
            o.put("awake", awake.statusJson());
            o.put("comfort", comfort.statusJson());
            o.put("bluetooth", bluetooth.statusJson());
            o.put("profiles", profiles.statusJson());
            JSONObject rt = new JSONObject();
            rt.put("state", Root.refused() ? "no" : Root.known() ? "yes" : "unknown");
            rt.put("said", Root.said());
            rt.put("asking", root.busy());
            o.put("root", rt);
            AdbKeeper.Status k = adb.status();
            JSONObject a = new JSONObject();
            a.put("on", k.on);
            a.put("mode", k.mode);
            a.put("home", k.home);
            a.put("where", k.where);
            a.put("network", k.network == null ? JSONObject.NULL : k.network);
            a.put("check", k.check);
            a.put("fineLocation", adb.fineLocation());
            a.put("backgroundLocation", adb.backgroundLocation());
            a.put("permission", k.permission);
            a.put("state", k.state);
            a.put("adbEnabled", k.adbEnabled);
            a.put("port", k.port);
            a.put("checkedPort", k.checkedPort);
            a.put("listening", k.listening);
            a.put("sinceStart", k.sinceStart);
            a.put("lastAt", k.lastAt);
            a.put("gaveUp", k.gaveUp);
            a.put("usbMode", adb.usbMode() == Integer.MIN_VALUE ? JSONObject.NULL : adb.usbMode());
            o.put("adb", a);
            o.put("adbRequest", adb.requestStatus());
            AmbientRules.Status m = ambient.status();
            AmbientRules.Config mc = new dev.ex5.carkit.ambient.AmbientSettings(this).config();
            JSONObject b = new JSONObject();
            b.put("window", mc.window);
            b.put("beforeMin", mc.beforeMin);
            b.put("afterMin", mc.afterMin);
            b.put("headlamps", mc.headlamps);
            b.put("lamp", m.lamp == AmbientRules.UNKNOWN ? JSONObject.NULL : m.lamp);
            b.put("headlights", m.headlights == AmbientRules.UNKNOWN ? JSONObject.NULL : m.headlights);
            b.put("known", m.phase.known);
            b.put("day", m.phase.known ? (Object) m.phase.day : JSONObject.NULL);
            b.put("period", m.phase.key);
            b.put("nextAt", m.phase.nextAt);
            b.put("place", ambient.placeText());
            dev.ex5.carkit.ambient.SunCalc.Day today = ambient.today();
            b.put("sunriseToday", today != null && today.kind == dev.ex5.carkit.ambient.SunCalc.NORMAL ? (Object) today.rise : JSONObject.NULL);
            b.put("sunsetToday", today != null && today.kind == dev.ex5.carkit.ambient.SunCalc.NORMAL ? (Object) today.set : JSONObject.NULL);
            b.put("manual", m.manual);
            b.put("onByHeadlamps", m.onByHeadlamps);
            b.put("stopped", m.stopped);
            b.put("reverts", m.reverts);
            b.put("writes", m.writes);
            b.put("lastWriteValue", m.lastWriteValue == AmbientRules.UNKNOWN ? JSONObject.NULL : m.lastWriteValue);
            b.put("nightMode", ambient.nightMode() == AmbientRules.UNKNOWN ? JSONObject.NULL : ambient.nightMode());
            o.put("ambient", b);
            NightRules.Status n = night.status();
            NightRules.Config nc = new NightSettings(this).config();
            JSONObject d = new JSONObject();
            d.put("on", nc.on);
            d.put("dayOffsetMin", nc.dayOffsetMin);
            d.put("nightOffsetMin", nc.nightOffsetMin);
            d.put("wantedDay", n.wanted.known ? (Object) n.wanted.day : JSONObject.NULL);
            d.put("wantedNight", n.wanted.known ? (Object) n.wanted.night : JSONObject.NULL);
            d.put("source", n.wanted.source);
            d.put("carDay", n.carDay == NightRules.UNKNOWN ? JSONObject.NULL : n.carDay);
            d.put("carNight", n.carNight == NightRules.UNKNOWN ? JSONObject.NULL : n.carNight);
            d.put("lastDay", n.lastDay == NightRules.UNKNOWN ? JSONObject.NULL : n.lastDay);
            d.put("lastNight", n.lastNight == NightRules.UNKNOWN ? JSONObject.NULL : n.lastNight);
            d.put("writes", n.writes);
            d.put("stopped", n.stopped);
            d.put("stopWhy", n.stopWhy);
            d.put("otherApp", night.otherApp());
            o.put("night", d);
            WifiRules.Status w = wifi.status();
            JSONObject c2 = new JSONObject();
            c2.put("on", w.on);
            c2.put("always", w.always);
            c2.put("home", w.home);
            c2.put("state", w.state);
            c2.put("plugged", w.plugged);
            c2.put("holding", w.holding);
            c2.put("wifiLock", wifi.wifiLockHeld());
            c2.put("wakeLock", wifi.wakeLockHeld());
            c2.put("keepWifiOn", wifi.keepWifiOnActive());
            c2.put("keepWifiOnValue", wifi.keepWifiOnValue());
            c2.put("keepWifiOnError", wifi.keepWifiOnError());
            c2.put("wifiEnabled", wifi.wifiEnabled());
            c2.put("connected", w.connected);
            c2.put("toggled", w.toggled);
            c2.put("reenables", w.reenables);
            c2.put("nextReenableMs", w.nextReenableMs);
            c2.put("locationPermission", wifi.locationPermission());
            c2.put("backgroundLocation", wifi.backgroundLocation());
            c2.put("softAp", w.softAp);
            c2.put("askedProjection", w.askedProjection);
            c2.put("refusedReason", w.refusedReason);
            c2.put("repairStuck", w.repairStuck);
            c2.put("stuck", wifi.stuckJson());
            o.put("wifi", c2);
            o.put("aa", aa.statusJson());
            o.put("aaUnlock", aaUnlock.statusJson());
            o.put("speaker", speaker.statusJson());
            DealerRules.Status r = rescue.status();
            JSONObject e = new JSONObject();
            e.put("dealerVisit", r.on);
            e.put("backOwed", r.backOwed);
            e.put("state", r.state);
            e.put("usbMode", r.mode == DealerRules.UNKNOWN ? JSONObject.NULL : r.mode);
            e.put("writes", r.writes);
            e.put("lastWritten", r.lastWritten == DealerRules.UNKNOWN ? JSONObject.NULL : r.lastWritten);
            e.put("confirmedAt", r.confirmedAt);
            o.put("rescue", e);
            HaLink.Status h = ha.status();
            dev.ex5.carkit.ha.HaSettings hs = new dev.ex5.carkit.ha.HaSettings(this);
            JSONObject f = new JSONObject();
            f.put("on", h.on);
            f.put("linked", h.linked);
            f.put("stopping", h.stopping);
            f.put("state", h.state);
            f.put("home", h.home);
            f.put("connected", h.connected);
            f.put("lastError", h.lastError);
            f.put("lastConnectedAt", h.lastConnectedAt);
            f.put("published", h.published);
            f.put("commands", h.commands);
            f.put("rejected", h.rejected);
            f.put("attempts", h.attempts);
            f.put("retryAt", h.retryAt);
            f.put("tripPending", h.tripPending);
            f.put("pid", h.pid);
            f.put("deaths", h.deaths);
            f.put("lastStop", h.lastStop);
            f.put("host", hs.host());
            f.put("port", hs.port());
            f.put("tls", hs.tls());
            f.put("ca", !hs.ca().isEmpty());
            dev.ex5.carkit.ha.TlsChoice.Now tn = ha.tlsNow();        // 0.8.7: the test for TLS
            f.put("tlsLine", dev.ex5.carkit.ha.TlsChoice.line(tn));
            f.put("tlsOffer", dev.ex5.carkit.ha.TlsChoice.offer(tn));
            f.put("tlsFound", tn.last == null ? "" : tn.last.kind);
            f.put("tlsTesting", tn.testing);
            f.put("pinned", tn.pinned);
            f.put("user", hs.user());
            f.put("password", hs.hasPassword());     // only whether one is set: never the password
            f.put("away", hs.away());                // 0.13.0, "Also away from home"
            f.put("awayAddress", hs.hasAwayUrl());   // likewise: the webhook's address is a secret
            f.put("awayState", h.away);
            f.put("awayError", h.awayError);
            f.put("awaySentAt", h.awaySentAt);
            f.put("awayRetryAt", h.awayRetryAt);
            f.put("awayCount", h.awayCount);
            f.put("prefix", hs.prefix());
            f.put("discovery", hs.discovery());
            f.put("deviceName", hs.deviceName());
            f.put("sensorsOff", new org.json.JSONArray(java.util.Arrays.asList(hs.disabledSensors())));
            o.put("ha", f);
            return o.toString();
        } catch (JSONException | RuntimeException e) {
            return "{\"service\":true,\"error\":\"" + e.getClass().getSimpleName() + "\"}";
        }
    }

    private static Object num(float f) { return Float.isNaN(f) || Float.isInfinite(f) ? JSONObject.NULL : (Object) (double) (Math.round(f * 100f) / 100.0); }
}

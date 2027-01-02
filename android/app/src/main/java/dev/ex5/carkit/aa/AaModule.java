package dev.ex5.carkit.aa;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.BroadcastReceiver;
import android.database.ContentObserver;
import android.net.Uri;
import android.provider.Settings;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.net.ConnectivityManager;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import dev.ex5.carkit.adb.AdbKeepModule;
import dev.ex5.carkit.adb.AdbLoans;
import dev.ex5.carkit.core.AppLog;
import dev.ex5.carkit.core.Module;
import dev.ex5.carkit.vhal.Proto;
import dev.ex5.carkit.vhal.Vhal;
import dev.ex5.carkit.wifi.HomeCheck;
import dev.ex5.carkit.wifi.SoftAp;
import dev.ex5.carkit.wifi.WifiNow;
import dev.ex5.carkit.wifi.WifiSettings;

/**
 * "Android Auto vs the home Wi-Fi" inside the service (AaRules has the rules). The gear comes from the car's vehicle
 * service (CURRENT_GEAR, else GEAR_SELECTION; 4 = P), the position from Android's location service (GPS updates every
 * 5 s or 10 m while the rule is on, plus whatever the navigation asks for), the radio's state from Android's Wi-Fi and
 * hotspot broadcasts. The radio is switched through the car's projection service (Projection).
 *
 * The last position is kept in the pref file "aa-state" (lat, lon, at), so that a start knows where the car is before
 * the first fix.
 *
 * The lever is Settings.Global use_for_projection (AaRules): written here (WRITE_SECURE_SETTINGS), every write logged
 * with its reason and, WATCH_MS later, its effect (the value read back, the hotspot). Changes by the car are seen
 * through a ContentObserver and logged. "The driver leaves" = the screen goes off (the car's usage mode 2 switches the
 * display off); a shutdown counts too. The automatic start (AaRules) is Projection.toAa: what the Android Auto icon
 * in the car's phone panel does. No notification (fully automatic).
 */
public final class AaModule implements Module, AaRules.Host {
    public static final String ACTION_SETTINGS = "dev.ex5.carkit.aa.SETTINGS";
    public static final String ACTION_HOME_HERE = "dev.ex5.carkit.aa.HOME_HERE";
    /** With ACTION_HOME_HERE: the position (double, double, metres as float). */
    public static final String EXTRA_LAT = "lat", EXTRA_LON = "lon", EXTRA_ACCURACY = "accuracy";
    public static final String ACTION_CLEAR_HOME = "dev.ex5.carkit.aa.CLEAR_HOME";
    public static final String ACTION_TO_WIFI = "dev.ex5.carkit.aa.TO_WIFI";
    public static final String ACTION_TO_AA = "dev.ex5.carkit.aa.TO_AA";
    public static final String ACTION_STOP_AA = "dev.ex5.carkit.aa.STOP_AA";
    /** Tests on the car: the driver's phone called now, whatever the gear (EXTRA_SWAP: another one disconnected first). */
    public static final String ACTION_DIAL = "dev.ex5.carkit.aa.DIAL";
    public static final String EXTRA_SWAP = "swap";
    private static final String PART = "aa";
    private static final long GPS_MS = 5_000;
    private static final float GPS_M = 10;
    public static final String FLAG = "use_for_projection";
    /** The car is the hands-free end: Android's HEADSET_CLIENT profile broadcast (a hidden constant). */
    static final String HFP_CLIENT_STATE = "android.bluetooth.headsetclient.profile.action.CONNECTION_STATE_CHANGED";

    private final Context context;
    private final Handler handler;
    private final Projection projection;
    private final AdbKeepModule adb;
    private final WifiSettings settings;
    private final SharedPreferences state;
    private final WifiManager wifi;
    private final ConnectivityManager connectivity;
    private final Map<String, Runnable> timers = new HashMap<>();
    private AaRules rules;
    private volatile AaRules.Status status = new AaRules.Status();
    private BroadcastReceiver receiver;
    private LocationListener listener;
    private boolean running, listening, homeWifiNow, apWas;
    private ContentObserver flagObserver;
    private int flagWritten = -2, flagSeen = -2;

    public AaModule(Context context, Handler handler, Projection projection, AdbKeepModule adb) {
        this.context = context.getApplicationContext();
        this.handler = handler;
        this.projection = projection;
        this.adb = adb;
        this.settings = new WifiSettings(context);
        this.state = this.context.getSharedPreferences("aa-state", Context.MODE_PRIVATE);
        this.wifi = (WifiManager) this.context.getSystemService(Context.WIFI_SERVICE);
        this.connectivity = (ConnectivityManager) this.context.getSystemService(Context.CONNECTIVITY_SERVICE);
    }

    public AaRules.Status status() { return status; }

    /** Out of P with the rule on: Android Auto should have the radio, and "Wi-Fi at home" leaves Wi-Fi off. */
    public boolean aaWantsRadio() { AaRules r = rules; return running && r != null && r.aaWantsRadio(); }

    // ------------------------------------------------------------------ Module

    @Override public void start() {
        running = true;
        rules = new AaRules(this, settings.aaConfig());
        handsFree.clear();
        if (Boolean.TRUE.equals(phoneConnected())) for (BluetoothDevice d : Phones.paired()) if (Phones.connected(d)) handsFree.add(d.getAddress());
        double lat = Double.NaN, lon = Double.NaN;
        if (state.contains("lat")) { lat = Double.longBitsToDouble(state.getLong("lat", 0)); lon = Double.longBitsToDouble(state.getLong("lon", 0)); }
        flagSeen = flag();
        flagObserver = new ContentObserver(handler) {
            @Override public void onChange(boolean self) {
                if (!running) return;
                int v = flag();
                if (v == flagSeen) return;
                flagSeen = v;
                boolean ours = v == flagWritten;
                flagWritten = -2;
                rules.onFlagChanged(v, ours);
                publish();
            }
        };
        try { context.getContentResolver().registerContentObserver(Settings.Global.getUriFor(FLAG), false, flagObserver); } catch (RuntimeException e) { flagObserver = null; }
        rules.start(lat, lon, state.getLong("at", 0));
        try {
            android.os.PowerManager pm = (android.os.PowerManager) context.getSystemService(Context.POWER_SERVICE);
            if (pm != null && !pm.isInteractive()) rules.onScreen(false);
        } catch (RuntimeException ignored) { }
        receiver = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                if (!running) return;
                String a = i.getAction();
                if (Intent.ACTION_SHUTDOWN.equals(a)) { savePositionNow(); rules.beforeNextDrive("shutdown", true); publish(); return; }
                if (Intent.ACTION_SCREEN_OFF.equals(a)) { savePositionNow(); rules.onScreen(false); rules.beforeNextDrive("the screen went off (the driver leaves)", false); publish(); return; }
                if (Intent.ACTION_SCREEN_ON.equals(a)) { rules.onScreen(true); publish(); return; }
                if (HFP_CLIENT_STATE.equals(a) && i.getIntExtra("android.bluetooth.profile.extra.STATE", 0) == BluetoothAdapter.STATE_CONNECTED) {
                    BluetoothDevice d = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                    if (d != null) { state.edit().putString("phone", d.getAddress()).apply(); handsFree.add(d.getAddress()); }
                } else if (HFP_CLIENT_STATE.equals(a) && i.getIntExtra("android.bluetooth.profile.extra.STATE", 0) == BluetoothAdapter.STATE_DISCONNECTED) {
                    BluetoothDevice d = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                    if (d != null) handsFree.remove(d.getAddress());
                }
                if (HFP_CLIENT_STATE.equals(a) || android.bluetooth.BluetoothDevice.ACTION_ACL_CONNECTED.equals(a)) {
                    handler.postDelayed(() -> { if (running) { Boolean p = phoneConnected(); rules.onPhone(p == null || p); publish(); } }, 2_000);
                    return;
                }
                look();
            }
        };
        IntentFilter f = new IntentFilter(WifiManager.WIFI_STATE_CHANGED_ACTION);
        f.addAction(WifiManager.NETWORK_STATE_CHANGED_ACTION);
        f.addAction(SoftAp.ACTION);
        f.addAction(Intent.ACTION_SHUTDOWN);
        f.addAction(Intent.ACTION_SCREEN_OFF);
        f.addAction(Intent.ACTION_SCREEN_ON);
        f.addAction(HFP_CLIENT_STATE);
        f.addAction(android.bluetooth.BluetoothDevice.ACTION_ACL_CONNECTED);
        try { context.registerReceiver(receiver, f, null, handler); } catch (RuntimeException e) { receiver = null; }
        updateLocation();
        look();
        publish();
    }

    @Override public void stop() {
        running = false;
        if (receiver != null) { try { context.unregisterReceiver(receiver); } catch (RuntimeException ignored) { } }
        stopLocation();
        if (flagObserver != null) { try { context.getContentResolver().unregisterContentObserver(flagObserver); } catch (RuntimeException ignored) { } }
        for (Runnable r : timers.values()) handler.removeCallbacks(r);
        timers.clear();
        projection.release();
    }

    @Override public void onVhalConnected() { }
    @Override public void onVhalDisconnected(String why) { }

    private int gearCurrent = Integer.MIN_VALUE, gearSelected = Integer.MIN_VALUE;

    @Override public void onValues(List<Proto.PropValue> values) {
        boolean changed = false;
        for (Proto.PropValue v : values) {
            if ((v.prop != Vhal.CURRENT_GEAR && v.prop != Vhal.GEAR_SELECTION) || !v.hasInt()) continue;
            int g = v.ints.get(0);
            if (v.prop == Vhal.CURRENT_GEAR) { changed |= g != gearCurrent; gearCurrent = g; }
            else { changed |= g != gearSelected; gearSelected = g; }
        }
        if (!changed) return;
        int g = gearCurrent != Integer.MIN_VALUE ? gearCurrent : gearSelected;
        String text = gearText(g);
        if (!text.equals(status.gear)) AppLog.write(PART, "car: gear " + (text.isEmpty() ? "not known (" + g + ")" : text));
        rules.onGear(text);
        publish();
    }

    /** Android's VehicleGear: 1 N, 2 R, 4 P, 8 D (16 and up: gears of D). */
    public static String gearText(int g) {
        if (g == 4) return "P";
        if (g == 2) return "R";
        if (g == 1) return "N";
        if (g == 8 || g >= 16) return "D";
        return "";
    }

    @Override public boolean onCommand(Intent intent) {
        String a = intent.getAction();
        if (ACTION_SETTINGS.equals(a)) {
            rules.setConfig(settings.aaConfig());
            updateLocation();
            publish();
            return true;
        }
        if (ACTION_HOME_HERE.equals(a)) {
            // 0.8.7: the position the page's dialog found (satellites, 25 m or better), or over ADB the last one, by the same rule
            boolean given = intent.hasExtra(EXTRA_LAT);
            double lat = given ? intent.getDoubleExtra(EXTRA_LAT, Double.NaN) : lastFix == null ? Double.NaN : lastFix.getLatitude();
            double lon = given ? intent.getDoubleExtra(EXTRA_LON, Double.NaN) : lastFix == null ? Double.NaN : lastFix.getLongitude();
            float accuracy = given ? intent.getFloatExtra(EXTRA_ACCURACY, Float.NaN) : lastFix == null || !lastFix.hasAccuracy() ? Float.NaN : lastFix.getAccuracy();
            boolean gps = given || lastFix != null && LocationManager.GPS_PROVIDER.equals(lastFix.getProvider());
            String no = Double.isNaN(lat) || Double.isNaN(lon) ? "no position known yet"
                    : HomePlace.refuse(gps, accuracy, given ? 0 : (android.os.SystemClock.elapsedRealtimeNanos() - lastFix.getElapsedRealtimeNanos()) / 1_000_000L);
            if (!no.isEmpty()) AppLog.write(PART, "\"home is here\": " + no + ", nothing set");
            else {
                settings.setHomePosition(lat, lon, "card", accuracy);
                AppLog.write(PART, "home set on the card to the position now: " + String.format(java.util.Locale.US, "%.5f, %.5f", lat, lon) + ", accurate to " + HomePlace.meters(accuracy));
                rules.setConfig(settings.aaConfig());
            }
            publish();
            return true;
        }
        if (ACTION_CLEAR_HOME.equals(a)) {
            settings.clearHomePosition();
            AppLog.write(PART, "home position forgotten on the card: it is learnt again on the home Wi-Fi");
            rules.setConfig(settings.aaConfig());
            publish();
            return true;
        }
        if (ACTION_DIAL.equals(a)) { dialPhone(wantedPhone(), intent.getBooleanExtra(EXTRA_SWAP, false)); return true; }
        if (ACTION_STOP_AA.equals(a)) { rules.stopNow("the card"); publish(); return true; }
        if (ACTION_TO_WIFI.equals(a) || ACTION_TO_AA.equals(a)) {
            rules.manual(ACTION_TO_WIFI.equals(a));
            publish();
            return true;
        }
        return false;
    }

    private void publish() { if (rules != null) status = rules.status(); }

    /** The radio and the home Wi-Fi as they are now. */
    private void look() {
        boolean ap = SoftAp.on(context);
        if (ap != apWas) { apWas = ap; AppLog.write(PART, "hotspot " + (ap ? "up" : "down") + " (use_for_projection " + flag() + ")"); }
        boolean on;
        try { on = wifi != null && wifi.isWifiEnabled(); } catch (RuntimeException e) { on = false; }
        rules.onRadio(ap ? AaRules.RADIO_AA : on ? AaRules.RADIO_WIFI : AaRules.RADIO_OFF);
        boolean home = HomeCheck.check(settings.homeRules(), WifiNow.read(wifi, connectivity)).home();
        if (home != homeWifiNow) {
            homeWifiNow = home;
            rules.onHomeWifi(home);
        }
        publish();
    }

    // ------------------------------------------------------------------ the position

    private void updateLocation() {
        boolean want = settings.aaConfig().on;
        if (want && !listening) startLocation();
        else if (!want && listening) stopLocation();
    }

    private void startLocation() {
        LocationManager lm = (LocationManager) context.getSystemService(Context.LOCATION_SERVICE);
        if (lm == null) return;
        listener = new LocationListener() {
            @Override public void onLocationChanged(Location l) { if (running) { fix(l); publish(); } }
            @Override public void onStatusChanged(String p, int s, Bundle b) { }
            @Override public void onProviderEnabled(String p) { }
            @Override public void onProviderDisabled(String p) { }
        };
        StringBuilder used = new StringBuilder();
        for (String p : new String[] { LocationManager.GPS_PROVIDER, LocationManager.PASSIVE_PROVIDER }) {
            try {
                if (!lm.getAllProviders().contains(p)) continue;
                lm.requestLocationUpdates(p, GPS_MS, GPS_M, listener, handler.getLooper());
                used.append(used.length() == 0 ? "" : ", ").append(p);
            } catch (SecurityException | IllegalArgumentException e) {
                AppLog.write(PART, "location updates from " + p + " not given: " + e.getMessage());
            }
        }
        listening = used.length() > 0;
        AppLog.write(PART, listening ? "position from " + used + " (every " + (GPS_MS / 1000) + " s or " + (int) GPS_M + " m)" : "NO position updates (the location permission?): \"at home\" cannot be told");
        try {
            Location best = null;
            for (String p : lm.getAllProviders()) {
                Location l = lm.getLastKnownLocation(p);
                if (l != null && (best == null || l.getTime() > best.getTime())) best = l;
            }
            if (best != null && System.currentTimeMillis() - best.getTime() < 10 * 60_000) fix(best);
        } catch (SecurityException ignored) { }
    }

    private void stopLocation() {
        if (listener == null) return;
        try {
            LocationManager lm = (LocationManager) context.getSystemService(Context.LOCATION_SERVICE);
            if (lm != null) lm.removeUpdates(listener);
        } catch (RuntimeException ignored) { }
        listener = null;
        listening = false;
    }

    private Location lastFix;

    private void fix(Location l) {
        lastFix = l;
        rules.onFix(l.getLatitude(), l.getLongitude(), l.hasAccuracy() ? l.getAccuracy() : Float.NaN, l.getTime() > 0 ? l.getTime() : System.currentTimeMillis(), l.getProvider());
    }

    private void savePositionNow() {
        AaRules.Status s = rules.status();
        if (!Double.isNaN(s.lat)) savePosition(s.lat, s.lon, s.fixAt);
    }

    // ------------------------------------------------------------------ AaRules.Host

    @Override public long now() { return System.currentTimeMillis(); }

    @Override public void toWifi(String why) {
        if (!projection.present()) {
            rules.wifiFailed("the car's projection service is not on this device");
            return;
        }
        projection.toWifi(why, ok -> {
            if (!ok && running) { rules.wifiFailed("the projection service refused (" + projection.last() + ")"); publish(); }
            handler.postDelayed(this::look, 2_000);
        });
    }

    @Override public Boolean aaSession() { return projection.aaSession(); }

    /** The phone must be this driver's: with driver profiles in Custom Profiles, or when its settings can't be read. */
    private static boolean byProfile() {
        dev.ex5.carkit.profiles.CpState s = dev.ex5.carkit.profiles.Profiles.cp();
        return dev.ex5.carkit.profiles.Profiles.installed() && (s == null || s.profilesOn());
    }

    /** With driver profiles in Custom Profiles the phone set there for the active one; else the one that is connected, or, with none connected,
     *  the one connected last (or the only one paired). 0.13.1: a phone that was connected before Carkit started counts too; before, it was taken for
     *  the wrong one and disconnected for the phone of the last drive. */
    @Override public String wantedPhone() {
        dev.ex5.carkit.profiles.CpState s = dev.ex5.carkit.profiles.Profiles.cp();
        if (byProfile()) return s == null ? "" : s.phone(s.active());
        String last = state.getString("phone", "");
        if (Boolean.TRUE.equals(phoneConnected())) last = Phones.inUse(last, handsFree);
        if (Phones.find(last) != null) return last;
        List<BluetoothDevice> all = Phones.paired();
        return all.size() == 1 ? all.get(0).getAddress() : "";
    }

    /** The phones whose hands-free profile is connected, by its broadcasts. */
    private final java.util.Set<String> handsFree = new java.util.LinkedHashSet<>();

    @Override public String connectedPhone() {
        if (!Boolean.TRUE.equals(phoneConnected()) || handsFree.isEmpty()) return "";
        String w = wantedPhone();
        return handsFree.contains(w) ? w : handsFree.iterator().next();
    }

    @Override public boolean iphone(String address) { return Phones.iphone(address); }

    /** Custom Profiles was read again (CoreService). */
    public void onProfile() { if (running) { rules.onWantedPhone(); publish(); } }

    @Override public Boolean projecting() { return projection.projecting(); }
    @Override public boolean projectingByCable() { return projection.byCable(); }

    @Override public void startAa(String why, String phone) {
        if (phone.isEmpty() && byProfile()) {
            rules.aaStartFailed(why, "no phone is set for this driver in Custom Profiles, and none is connected");
            return;
        }
        if (iphone(phone)) { rules.aaStartFailed(why, "the phone is an iPhone"); return; }
        if (!projection.present()) {
            AppLog.write(PART, "the projection service cannot be reached (not on this device?): Android Auto cannot be started from here");
            rules.aaStartFailed(why, "the car's projection service is not on this device");
            return;
        }
        projection.toAa(why, phone, ok -> {
            if (!ok && running) { rules.aaStartFailed(why, projection.last().isEmpty() ? "the projection service refused" : projection.last()); publish(); }
            handler.postDelayed(this::look, 2_000);
        });
    }

    @Override public int flag() {
        try { return Settings.Global.getInt(context.getContentResolver(), FLAG, 0); } catch (RuntimeException e) { return -1; }
    }

    @Override public void writeFlag(final int value, final String why) {
        final int was = flag();
        boolean ok;
        try { ok = Settings.Global.putInt(context.getContentResolver(), FLAG, value); }
        catch (SecurityException e) { ok = false; AppLog.write(PART, "use_for_projection NOT written (" + why + "): WRITE_SECURE_SETTINGS is not granted"); return; }
        catch (RuntimeException e) { ok = false; }
        if (!ok) { AppLog.write(PART, "use_for_projection NOT written (" + why + "): refused"); return; }
        flagWritten = value;
        flagSeen = value;
        AppLog.write(PART, "use_for_projection " + was + " -> " + value + ": " + why);
        handler.postDelayed(() -> {
            if (!running) return;
            AppLog.write(PART, "use_for_projection " + value + " written " + (AaRules.WATCH_MS / 1000) + " s ago: now " + flag() + ", hotspot " + (SoftAp.on(context) ? "up" : "not up")
                    + ", Wi-Fi " + (wifiOn() ? "on" : "off"));
        }, AaRules.WATCH_MS);
    }

    private boolean wifiOn() { try { return wifi != null && wifi.isWifiEnabled(); } catch (RuntimeException e) { return false; } }

    @Override public boolean hotspotOn() { return SoftAp.on(context); }

    @Override public Boolean phoneConnected() {
        try {
            BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
            if (a == null) return null;
            if (!a.isEnabled()) return false;
            // 16 = HEADSET_CLIENT (the car is the hands-free end), 1 = HEADSET, 18 = MAP_CLIENT is not asked
            int s = a.getProfileConnectionState(16);
            if (s == BluetoothAdapter.STATE_CONNECTED) return true;
            return a.getProfileConnectionState(1) == BluetoothAdapter.STATE_CONNECTED ? Boolean.TRUE : Boolean.FALSE;
        } catch (RuntimeException e) {     // SecurityException without BLUETOOTH, or a car without the profile
            return null;
        }
    }

    private boolean dialing;

    /** (PhoneDialer): the head unit's ADB is borrowed for it. */
    @Override public void dialPhone(final String phone, final boolean swap) {
        if (dialing) return;
        BluetoothAdapter b = BluetoothAdapter.getDefaultAdapter();
        if (b == null || !b.isEnabled()) { rules.onDialed("the car's Bluetooth is off"); return; }
        if (dev.ex5.carkit.core.Root.refused()) { rules.onDialed("your car's software doesn't let Carkit connect it"); return; }
        final AdbLoans.Loan loan = adb.borrowAdb("connecting the phone");
        if (loan == null) { rules.onDialed("Carkit has no permission to open the head unit's ADB for a moment"); return; }
        dialing = true;
        // (the emulator tests name another adbd: "host:port")
        String test = new dev.ex5.carkit.look.LookSettings(context).testAdb();
        final int colon = test.lastIndexOf(':');
        final String host = colon > 0 ? test.substring(0, colon) : "127.0.0.1";
        final int port = colon > 0 ? Integer.parseInt(test.substring(colon + 1)) : adb.adbdPort();
        Thread t = new Thread(() -> {
            String said;
            try { said = PhoneDialer.dial(context, host, port, phone, swap); } catch (dev.ex5.carkit.core.Root.Refused e) { said = "your car's software doesn't let Carkit connect it"; } catch (java.io.IOException | RuntimeException e) { said = "the head unit's ADB: " + e.getMessage(); }
            final String s = said;
            handler.post(() -> {
                dialing = false;
                adb.giveBackAdb(loan, "connecting the phone");
                AppLog.write(PART, "asked the car's Bluetooth to connect the phone ending in " + Phones.end(phone) + (swap ? " instead of the other one" : "") + ": " + s);
                if (!running) return;
                rules.onDialed(s.startsWith("connected") ? "" : s.isEmpty() ? "no answer" : s.length() > 200 ? s.substring(0, 200) : s);
                publish();
            });
        }, "carkit-dial");
        t.setDaemon(true);
        t.start();
    }

    /** As last looked at (Wi-Fi's broadcasts trigger a look): reading it costs a scan-result lookup. */
    @Override public boolean homeWifi() { return homeWifiNow; }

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

    @Override public void log(String line) { AppLog.write(PART, line); }

    @Override public void saveHome(double lat, double lon, String by, float accuracy) { settings.setHomePosition(lat, lon, by, accuracy); }

    @Override public void savePosition(double lat, double lon, long at) {
        state.edit().putLong("lat", Double.doubleToLongBits(lat)).putLong("lon", Double.doubleToLongBits(lon)).putLong("at", at).apply();
    }

    /** The "aa" block of the status. */
    public JSONObject statusJson() throws JSONException {
        AaRules.Status s = status;
        JSONObject o = new JSONObject();
        o.put("on", s.on);
        o.put("stopped", s.stopped);
        o.put("use", settings.useAa());
        String phone = wantedPhone();
        o.put("phone", phone.isEmpty() ? "" : Phones.name(phone));
        o.put("phonePaired", Phones.find(phone) != null);
        o.put("bluetoothOn", Phones.bluetoothOn());      // (off: phone and phonePaired say nothing)
        o.put("phoneIphone", iphone(phone));
        o.put("phoneByProfile", byProfile());
        o.put("phoneProblem", dev.ex5.carkit.profiles.Profiles.installed() && dev.ex5.carkit.profiles.Profiles.cp() == null);
        o.put("state", s.state);
        o.put("gear", s.gear);
        o.put("atHome", s.atHome == null ? JSONObject.NULL : (Object) s.atHome);
        o.put("distanceM", Double.isNaN(s.distanceM) ? JSONObject.NULL : (Object) Math.round(s.distanceM));
        o.put("position", s.position);
        o.put("homeSet", s.homeSet);
        o.put("homeSetBy", s.homeBy);
        o.put("homeLat", Double.isNaN(s.homeLat) ? JSONObject.NULL : (Object) s.homeLat);
        o.put("homeLon", Double.isNaN(s.homeLon) ? JSONObject.NULL : (Object) s.homeLon);
        float accuracy = settings.homeAccuracyM();
        o.put("homeAccuracyM", Float.isNaN(accuracy) ? JSONObject.NULL : (Object) Math.round(accuracy));
        o.put("radiusM", s.radiusM);
        o.put("beenAway", s.beenAway);
        o.put("radio", s.radio);
        o.put("projection", projection.state());
        o.put("projectionLast", projection.last());
        o.put("lastAction", s.lastAction);
        o.put("lastActionAt", s.lastActionAt);
        o.put("useForProjection", s.flag);
        o.put("nextUseForProjection", s.nextFlag);
        o.put("lastFlagWrite", s.lastFlagWrite);
        o.put("lastFlagWriteAt", s.lastFlagWriteAt);
        o.put("hotspot", hotspotOn());
        o.put("watching", s.watching);
        o.put("tries", s.tries);
        o.put("screenOn", s.screenOn);
        o.put("button", s.button);
        o.put("buttonText", s.buttonText);
        o.put("buttonAt", s.buttonAt);
        Boolean session = projection.aaSession();     // 0.7.0: for the page's "Running"
        o.put("session", session == null ? JSONObject.NULL : (Object) session);
        return o;
    }
}

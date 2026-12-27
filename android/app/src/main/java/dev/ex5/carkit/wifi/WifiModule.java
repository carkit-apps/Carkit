package dev.ex5.carkit.wifi;

import android.Manifest;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.location.LocationManager;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.net.wifi.ScanResult;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.PowerManager;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import dev.ex5.carkit.charge.ChargeLimitModule;
import dev.ex5.carkit.charge.ChargeLimiter;
import dev.ex5.carkit.core.AppLog;
import dev.ex5.carkit.core.Module;
import dev.ex5.carkit.vhal.Proto;

/**
 * "Wi-Fi on while charging at home" inside the service: the plug state comes from the charge limit (what the car
 * sends, no polling), Wi-Fi's own broadcasts say when Wi-Fi goes on or off, connects, and finishes a scan.
 *
 * Switching Wi-Fi on: WifiManager.setWifiEnabled. Android 10 and later refuse it to apps that target Android 10 or
 * later; Carkit targets Android 9 (API 28) so that it may, with the ordinary CHANGE_WIFI_STATE permission (no grant,
 * no root). Custom Profiles 4.00.0 calls the same method first and falls back to "svc wifi enable" through its root
 * helper; Carkit has no such fallback.
 *
 * What is held while charging at home: a Wi-Fi lock in high-performance mode (no Wi-Fi power saving) and a partial
 * wake lock (the head unit's processor stays awake, so that ADB from the laptop is answered). Both are let go when the
 * car is unplugged (with "even when not plugged in" on: when the home network is no longer seen), and the wake lock is
 * taken for 12 hours at a time and renewed while it is still wanted.
 *
 * "Even when not plugged in" also looks when the service starts (the head unit starting) and when the display wakes up
 * (Intent.ACTION_SCREEN_ON, registered here; Wi-Fi is not switched on for that one).
 */
public final class WifiModule implements Module, WifiRules.Host {
    public static final String ACTION_SETTINGS = "dev.ex5.carkit.wifi.SETTINGS";

    private static final String PART = "wifi";
    private static final long UNPLUG_HOLD_MS = ChargeLimiter.UNPLUG_HOLD_MS;
    private static final long WAKE_MS = 12 * 3_600_000L, RENEW_MS = 6 * 3_600_000L;

    private final Context context;
    private final Handler handler;
    private final ChargeLimitModule charge;
    private final WifiSettings settings;
    private final WifiManager wifi;
    private final ConnectivityManager connectivity;
    private final PowerManager power;
    private final Map<String, Runnable> timers = new HashMap<>();
    private WifiRules rules;
    private volatile WifiRules.Status status = new WifiRules.Status();
    private BroadcastReceiver receiver;
    private WifiManager.WifiLock wifiLock;
    private PowerManager.WakeLock wakeLock;
    /** 0.6.5: the car's own "keep Wi-Fi on" property, set while Wi-Fi is held at home. */
    private final KeepWifiOn keep = new KeepWifiOn();
    private boolean running, plugSeen, plugged, unplugPending;
    private int lastScanCount;
    private dev.ex5.carkit.aa.Projection projection;
    private dev.ex5.carkit.aa.AaModule aa;

    /** The car's projection service (to ask for Wi-Fi when Android Auto's hotspot has the radio) and the AA rule. */
    public void setAa(dev.ex5.carkit.aa.AaModule aa, dev.ex5.carkit.aa.Projection projection) {
        this.aa = aa;
        this.projection = projection;
    }

    public WifiModule(Context context, Handler handler, ChargeLimitModule charge) {
        this.context = context.getApplicationContext();
        this.handler = handler;
        this.charge = charge;
        this.settings = new WifiSettings(context);
        this.wifi = (WifiManager) this.context.getSystemService(Context.WIFI_SERVICE);
        this.connectivity = (ConnectivityManager) this.context.getSystemService(Context.CONNECTIVITY_SERVICE);
        this.power = (PowerManager) this.context.getSystemService(Context.POWER_SERVICE);
    }

    public WifiRules.Status status() { return status; }
    public boolean keepWifiOnActive() { return keep.active(); }
    public String keepWifiOnValue() { return KeepWifiOn.read(); }
    public String keepWifiOnError() { return keep.lastError(); }
    public boolean wifiLockHeld() { WifiManager.WifiLock l = wifiLock; return l != null && l.isHeld(); }
    public boolean wakeLockHeld() { PowerManager.WakeLock l = wakeLock; return l != null && l.isHeld(); }
    public boolean locationPermission() {
        return context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                || context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    // ------------------------------------------------------------------ Module

    @Override public void start() {
        running = true;
        WifiRules.Config c = settings.config();
        rules = new WifiRules(this, c);
        receiver = new BroadcastReceiver() {
            @Override public void onReceive(Context ctx, Intent intent) {
                if (!running) return;
                String a = intent.getAction();
                if (WifiManager.WIFI_STATE_CHANGED_ACTION.equals(a)) {
                    int s = intent.getIntExtra(WifiManager.EXTRA_WIFI_STATE, WifiManager.WIFI_STATE_UNKNOWN);
                    if (s == WifiManager.WIFI_STATE_ENABLED) rules.onWifiState(true);
                    else if (s == WifiManager.WIFI_STATE_DISABLED) rules.onWifiState(false);
                } else if (WifiManager.SCAN_RESULTS_AVAILABLE_ACTION.equals(a)) {
                    rules.onScanDone();
                } else if (Intent.ACTION_SCREEN_ON.equals(a)) {
                    rules.onLook("the display woke up", false);
                } else if (Intent.ACTION_SHUTDOWN.equals(a)) {
                    log("Android announces the shutdown of the head unit (screen " + (power.isInteractive() ? "on" : "off") + ", Wi-Fi " + (wifiEnabled() ? "on" : "off")
                            + "): everything is let go; Carkit does not hold it up");
                    rules.onShutdown();
                } else if (WifiManager.NETWORK_STATE_CHANGED_ACTION.equals(a)) {
                    NetworkInfo info = intent.getParcelableExtra(WifiManager.EXTRA_NETWORK_INFO);
                    if (info != null && info.isConnected()) {
                        if (connectedHome()) rules.onConnection(true);
                        else if (homeUnknown()) rules.onConnectionUnknown();   // the name hidden: neither home nor a loss
                        else rules.onConnection(false);
                    }
                    else if (info != null && info.getState() == NetworkInfo.State.DISCONNECTED) rules.onConnection(false);
                }
                publish();
            }
        };
        IntentFilter f = new IntentFilter();
        f.addAction(WifiManager.WIFI_STATE_CHANGED_ACTION);
        f.addAction(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION);
        f.addAction(WifiManager.NETWORK_STATE_CHANGED_ACTION);
        f.addAction(Intent.ACTION_SCREEN_ON);
        f.addAction(Intent.ACTION_SHUTDOWN);
        try {
            context.registerReceiver(receiver, f, null, handler);
        } catch (RuntimeException e) {
            log("Wi-Fi's broadcasts cannot be watched: " + e);
        }
        log("started: while charging " + (c.on ? "on" : "off") + ", also when not plugged in " + (c.always ? "on" : "off") + ", home network \"" + c.home + "\"; Wi-Fi " + (wifiEnabled() ? "on" : "off")
                + (connectedSsid().isEmpty() ? "" : ", connected to \"" + connectedSsid() + "\"")
                + "; location permission " + (locationPermission() ? "given" : "NOT given (scan results may be empty)")
                + ", location " + (locationOn() ? "on" : "OFF (scan results are empty while location is off)"));
        rules.onLook("the app started", true);
        publish();
    }

    @Override public void stop() {
        running = false;
        if (receiver != null) { try { context.unregisterReceiver(receiver); } catch (RuntimeException ignored) { } }
        for (Runnable r : timers.values()) handler.removeCallbacks(r);
        timers.clear();
        handler.removeCallbacks(unplugCheck);
        handler.removeCallbacks(renew);
        hold(false, false);
    }

    @Override public void onVhalConnected() { }
    @Override public void onVhalDisconnected(String why) { }   // the plug state is unknown then: nothing changes

    @Override public void onValues(List<Proto.PropValue> values) {
        // The charge limit has just read the same values (it comes first): its plug state is up to date.
        ChargeLimiter.Status s = charge.status();
        if (s.plug == ChargeLimiter.UNKNOWN) return;
        if (s.plugged) {
            handler.removeCallbacks(unplugCheck);
            unplugPending = false;
            if (!plugged) {
                plugged = true;
                rules.onPlug(true, plugSeen ? "plug state " + s.plug : "already plugged in when the app started (plug state " + s.plug + ")");
            }
        } else if (plugged && !unplugPending) {
            unplugPending = true;
            handler.postDelayed(unplugCheck, UNPLUG_HOLD_MS);
        }
        plugSeen = true;
        publish();
    }

    private final Runnable unplugCheck = new Runnable() {
        @Override public void run() {
            unplugPending = false;
            if (!running) return;
            ChargeLimiter.Status s = charge.status();
            if (s.plug != ChargeLimiter.UNKNOWN && !s.plugged && plugged) {
                plugged = false;
                rules.onPlug(false, "plug state " + s.plug);
                publish();
            }
        }
    };

    @Override public boolean onCommand(Intent intent) {
        if (ACTION_SETTINGS.equals(intent.getAction())) {
            rules.setConfig(settings.config());
            publish();
            return true;
        }
        return false;
    }

    private void publish() { status = rules.status(); }

    // ------------------------------------------------------------------ WifiRules.Host

    @Override public boolean wifiEnabled() {
        try { return wifi != null && wifi.isWifiEnabled(); } catch (RuntimeException e) { return false; }
    }

    @SuppressWarnings("deprecation")
    @Override public boolean setWifiEnabled(boolean on) {
        try {
            return wifi != null && wifi.setWifiEnabled(on);
        } catch (RuntimeException e) {
            log("switching Wi-Fi " + (on ? "on" : "off") + " failed: " + e);
            return false;
        }
    }

    @SuppressWarnings("deprecation")
    @Override public boolean startScan() {
        try { return wifi != null && wifi.startScan(); } catch (RuntimeException e) { log("a scan could not be started: " + e); return false; }
    }

    @Override public int scanCount() { return lastScanCount; }

    @Override public boolean seen(String ssid) {
        HomeCheck.Rules home = settings.homeRules();
        List<ScanResult> results = WifiNow.results(wifi);
        lastScanCount = results.size();
        HomeCheck.Network n = WifiNow.inScan(wifi, home);
        if (n == null) return false;
        HomeCheck.Result r = HomeCheck.check(home, n);
        if (!r.home()) log("seen, but not taken for home: " + r.text.replaceFirst("^connected to", "a network called"));
        return r.home();
    }

    private String lastHomeCheck = "";

    @Override public boolean connectedHome() {
        HomeCheck.Result r = HomeCheck.check(settings.homeRules(), WifiNow.read(wifi, connectivity));
        if (r.nameOk && !r.text.equals(lastHomeCheck)) log("home check: " + r.text);    // which checks passed, once per change
        lastHomeCheck = r.nameOk ? r.text : "";
        return r.home();
    }

    @Override public String unknownWhy() {
        HomeCheck.Result r = HomeCheck.check(settings.homeRules(), WifiNow.read(wifi, connectivity));
        if (r.verdict == HomeCheck.SECURITY_UNKNOWN) return "called \"" + settings.homeRules().home + "\" whose protection is not known yet (no scan result for it)";
        return "whose name is hidden from Carkit";
    }

    @Override public boolean homeUnknown() {
        return HomeCheck.check(settings.homeRules(), WifiNow.read(wifi, connectivity)).unknown();
    }

    /** ACCESS_BACKGROUND_LOCATION (Android 10 and later): the Wi-Fi's name also while no screen of Carkit is in front. */
    public boolean backgroundLocation() { return dev.ex5.carkit.adb.AdbKeepModule.backgroundLocation(context); }

    @Override public String connectedSsid() {
        try {
            WifiInfo info = wifi.getConnectionInfo();
            if (info == null || info.getNetworkId() == -1) return "";
            String s = WifiRules.norm(info.getSSID());
            return "<unknown ssid>".equals(s) ? "" : s;
        } catch (RuntimeException e) {
            return "";
        }
    }

    @SuppressWarnings("deprecation")
    @Override public void reconnect() {
        try { if (wifi != null) wifi.reconnect(); } catch (RuntimeException ignored) { }
    }

    /** WifiManager.disconnect: allowed to apps that target Android 9 (like setWifiEnabled and reconnect). */
    @SuppressWarnings("deprecation")
    @Override public boolean disconnect() {
        try { return wifi != null && wifi.disconnect(); } catch (RuntimeException e) { log("disconnecting Wi-Fi failed: " + e); return false; }
    }

    @Override public long now() { return android.os.SystemClock.elapsedRealtime(); }

    /**
     * The link for the stuck-connection watch. "Connected" is ConnectivityManager's NetworkInfo state CONNECTED with an
     * IPv4 address in the network's LinkProperties: a Wi-Fi network is listed by getAllNetworks as soon as Wi-Fi has
     * associated (network 102 was listed for 20 min in state UNKNOWN, with no address), so being listed
     * is not enough. None of these reads needs the location permission.
     */
    @SuppressWarnings("deprecation")
    @Override public StuckWatch.Link link() {
        if (wifi == null || connectivity == null) return null;
        StuckWatch.Link l = new StuckWatch.Link();
        try {
            l.enabled = wifi.isWifiEnabled();
            WifiInfo info = wifi.getConnectionInfo();
            if (info != null) {
                android.net.wifi.SupplicantState s = info.getSupplicantState();
                l.supplicant = s == null ? "" : s.name();
                String ssid = WifiRules.norm(info.getSSID());
                l.ssid = WifiNow.UNKNOWN_SSID.equals(ssid) ? "" : ssid;
            }
            android.net.Network[] all = connectivity.getAllNetworks();
            if (all != null) {
                for (android.net.Network net : all) {
                    android.net.NetworkCapabilities c = connectivity.getNetworkCapabilities(net);
                    if (c == null || !c.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) || c.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)) continue;
                    NetworkInfo ni = connectivity.getNetworkInfo(net);
                    String ip = "";
                    android.net.LinkProperties lp = connectivity.getLinkProperties(net);
                    if (lp != null) {
                        for (android.net.LinkAddress la : lp.getLinkAddresses()) {
                            if (la.getAddress() instanceof java.net.Inet4Address && !la.getAddress().isLoopbackAddress()) { ip = la.getAddress().getHostAddress(); break; }
                        }
                    }
                    // BLOCKED is how Android shows a working network to an app whose own traffic is held back (doze,
                    // standby, data saver): the link is fine, so it counts as CONNECTED (the address is still needed).
                    boolean connected = ni != null && (ni.isConnected() || ni.getDetailedState() == NetworkInfo.DetailedState.BLOCKED);
                    if (!l.network.isEmpty() && l.connected && !l.ipv4.isEmpty()) break;     // a working one was found first
                    l.network = net.toString();
                    l.state = ni == null ? "" : ni.getDetailedState().name();
                    l.connected = connected;
                    l.ipv4 = ip;
                    l.validated = c.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED);
                }
            }
        } catch (RuntimeException e) {
            return null;
        }
        return l;
    }

    /** The stuck-connection watch for the status JSON ("wifi" → "stuck"). */
    public org.json.JSONObject stuckJson() {
        org.json.JSONObject o = new org.json.JSONObject();
        try {
            StuckWatch.Status s = status.stuck;
            o.put("state", s.state);
            o.put("noIpForMs", s.noIpForMs);
            o.put("steps", s.steps);
            o.put("stepsTotal", s.stepsTotal);
            o.put("recovered", s.recovered);
            o.put("lastStep", s.lastStep);
            o.put("nextStepInMs", s.nextStepInMs);
            StuckWatch.Link l = s.link;
            if (l != null) {
                org.json.JSONObject k = new org.json.JSONObject();
                k.put("supplicant", l.supplicant);
                k.put("network", l.network);
                k.put("networkState", l.state);
                k.put("connected", l.connected);
                k.put("ipv4", l.ipv4);
                k.put("validated", l.validated);
                o.put("link", k);
            }
        } catch (org.json.JSONException ignored) { }
        return o;
    }

    @SuppressWarnings("deprecation")
    @Override public void hold(boolean on, boolean wake) {
        if (on) {
            try {
                if (wifiLock == null) {
                    wifiLock = wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "carkit:home");
                    wifiLock.setReferenceCounted(false);
                }
                wifiLock.acquire();
            } catch (RuntimeException e) {
                log("no Wi-Fi lock: " + e);
            }
            String k = keep.on();
            if (k != null) log(k);
            handler.removeCallbacks(renew);
            if (wake) {
                try {
                    if (wakeLock == null) {
                        wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "carkit:wifi-home");
                        wakeLock.setReferenceCounted(false);
                    }
                    wakeLock.acquire(WAKE_MS);
                } catch (RuntimeException e) {
                    log("no wake lock: " + e);
                }
                handler.postDelayed(renew, RENEW_MS);
            } else {
                try { if (wakeLock != null && wakeLock.isHeld()) wakeLock.release(); } catch (RuntimeException ignored) { }
            }
        } else {
            String k = keep.off();
            if (k != null) log(k);
            handler.removeCallbacks(renew);
            try { if (wifiLock != null && wifiLock.isHeld()) wifiLock.release(); } catch (RuntimeException ignored) { }
            try { if (wakeLock != null && wakeLock.isHeld()) wakeLock.release(); } catch (RuntimeException ignored) { }
        }
    }

    private final Runnable renew = new Runnable() {
        @Override public void run() {
            if (!running || !status.holding || !plugged) return;
            try { if (wakeLock != null) wakeLock.acquire(WAKE_MS); } catch (RuntimeException ignored) { }
            String k = keep.on();                       // set again should something have put it back
            if (k != null) log(k);
            handler.postDelayed(this, RENEW_MS);
        }
    };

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

    @Override public boolean softAp() { return SoftAp.on(context); }

    @Override public boolean askProjectionForWifi(String why) {
        if (projection == null) return false;
        if (!projection.present()) {
            log("the car's projection service is not on this device: it cannot be asked for Wi-Fi");
            return false;
        }
        log("asking the car's projection service for Wi-Fi; it sets use_for_projection to 0, and the Android Auto rule puts it back before the next drive");
        projection.toWifi(why, null);
        return true;
    }

    @Override public boolean aaWantsRadio() { return aa != null && aa.aaWantsRadio(); }

    private boolean locationOn() {
        try {
            LocationManager lm = (LocationManager) context.getSystemService(Context.LOCATION_SERVICE);
            return lm != null && lm.isLocationEnabled();
        } catch (RuntimeException e) {
            return false;
        }
    }
}

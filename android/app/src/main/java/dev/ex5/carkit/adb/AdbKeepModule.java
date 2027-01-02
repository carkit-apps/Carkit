package dev.ex5.carkit.adb;

import android.content.BroadcastReceiver;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;

import java.io.IOException;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import dev.ex5.carkit.core.AppLog;
import dev.ex5.carkit.core.CoreService;
import dev.ex5.carkit.core.Module;
import dev.ex5.carkit.vhal.Proto;
import dev.ex5.carkit.vhal.Vhal;
import dev.ex5.carkit.wifi.WifiModule;
import dev.ex5.carkit.wifi.HomeCheck;
import dev.ex5.carkit.wifi.WifiNow;
import dev.ex5.carkit.wifi.WifiSettings;

/**
 * "Keep ADB open" inside the service: tells AdbKeeper when Android's adb_enabled setting changes and when a Wi-Fi
 * network comes or goes, writes the setting for it, and looks whether ADB's network port answers.
 *
 * What it uses: the permission WRITE_SECURE_SETTINGS, which an app cannot take by itself. It is given once over
 * ADB (pm grant), or by Android at install when the head unit's system is signed with the same key as Carkit. With
 * it the app writes Settings.Global adb_enabled and nothing else. No root, no shell, no program is started: the
 * system properties are only read, through Android's own SystemProperties class. The network is watched with
 * Android's network callbacks (ACCESS_NETWORK_STATE); the Wi-Fi's name is read from WifiManager, which on Android 10
 * and later gives it only to an app with the location permission. The setting is also looked at when the screen goes
 * on or off and every AdbKeeper.PERIODIC_MS (a Handler timer: it does not wake the head unit).
 *
 * The car's USB socket mode (VHAL 0x21407628 = 557872680: 0 = ADB cable, 1 = USB sticks) is read for the log when
 * the car sends it. "Keep ADB open" never writes it (EVCam records to a stick); only the separate Dealer visit switch
 * (rescue.DealerModule) does.
 */
public final class AdbKeepModule implements Module, AdbKeeper.Host, AdbRequest.Host {
    public static final String ACTION_SETTINGS = "dev.ex5.carkit.adb.SETTINGS";
    /** ADB on request: open (extra EXTRA_MINUTES > 0) or close (0) the window from the car's screen. */
    public static final String ACTION_WINDOW = "dev.ex5.carkit.adb.WINDOW";
    public static final String EXTRA_MINUTES = "minutes";
    /** ADB on request: a new secret (the laptop must fetch it again). */
    public static final String ACTION_NEW_SECRET = "dev.ex5.carkit.adb.NEW_SECRET";
    /** Leaving the Wi-Fi a window was opened on: the window is closed after this long away. */
    static final long WINDOW_AWAY_MS = 60_000;
    /** Look again now (the screen was opened, or asked for over ADB with EXTRA_LOG). */
    public static final String ACTION_CHECK = "dev.ex5.carkit.adb.CHECK";
    public static final String EXTRA_LOG = "log";
    /**
     * Tests only: after EXTRA_HOME_BACK_SEC seconds, what home is (the name, the allowance
     * for open networks) is set back to these values (ADB is off meanwhile).
     */
    public static final String EXTRA_HOME_BACK_SEC = "homeBackSec", EXTRA_HOME_BACK = "homeBack",
            EXTRA_OPEN_BACK = "openBack";
    /**
     * Tests only: after this many seconds the app switches Wi-Fi on and sets the mode to "always", so that an emulator
     * test which switched Wi-Fi off (and so had ADB closed, and with it its own way back in) gets ADB back.
     */
    public static final String EXTRA_RESCUE_SEC = "rescueSec";
    public static final String PERMISSION = "android.permission.WRITE_SECURE_SETTINGS";

    private static final String PART = "adb";
    private static final String ADB_ENABLED = "adb_enabled";
    private static final String[] PROPS = { "persist.sys.usb.config", "sys.usb.config", "init.svc.adbd", "service.adb.tcp.port", "persist.adb.tcp.port" };

    private final Context context;
    private final Handler handler;
    private final ContentResolver resolver;
    private final AdbSettings settings;
    private final WifiManager wifi;
    private final ConnectivityManager connectivity;
    private final Map<String, Runnable> timers = new HashMap<>();
    private AdbKeeper keeper;
    private volatile AdbKeeper.Status status = new AdbKeeper.Status();
    private volatile int usbMode = Integer.MIN_VALUE;
    private ContentObserver observer;
    private ConnectivityManager.NetworkCallback networkCallback;
    private BroadcastReceiver scans, screen;
    private Runnable homeBack;
    private boolean running;
    // ADB on request
    private final Secrets secrets;
    private AdbRequest request;
    private AdbRequestServer server;
    private volatile long windowUntil;
    /** 0.8.6: the open window came from the laptop (keep the car awake holds the car for it); false for one opened on the car's screen. */
    private volatile boolean windowByLaptop;
    private volatile Runnable windowListener;
    private volatile String mode = AdbKeeper.REQUEST;
    private volatile int windowMin = AdbSettings.WINDOW_DEFAULT;
    private volatile String listenWhy = "";
    private String lastBound = "";
    private String lastBindError = "";
    /** The safety net's look number since the last network event (ListenRules.recheckMs). */
    private int recheckStep;
    private boolean awayClosePending;
    private final java.security.SecureRandom random = new java.security.SecureRandom();

    public AdbKeepModule(Context context, Handler handler) {
        this.context = context.getApplicationContext();
        this.handler = handler;
        this.resolver = this.context.getContentResolver();
        this.settings = new AdbSettings(context);
        this.wifi = (WifiManager) this.context.getSystemService(Context.WIFI_SERVICE);
        this.connectivity = (ConnectivityManager) this.context.getSystemService(Context.CONNECTIVITY_SERVICE);
        this.secrets = new Secrets(context);
    }

    public AdbKeeper.Status status() { return status; }
    /** The car's USB socket mode as last sent by the car (0 = ADB cable, 1 = USB sticks), or Integer.MIN_VALUE. */
    public int usbMode() { return usbMode; }

    // ------------------------------------------------------------------ Module

    @Override public void start() {
        running = true;
        boolean pendingAtStart = settings.migrationPending();
        AdbKeeper.Config cfg = settings.config();
        readRequestSettings(cfg);
        keeper = new AdbKeeper(this, cfg, settings.saved());
        request = new AdbRequest(this);
        server = new AdbRequestServer(request);
        if (pendingAtStart) log("ADB on request: Carkit was updated from \"only on the home Wi-Fi\"; it stays in that mode until Carstick has fetched the secret once "
                + "(tools\\adb-open.ps1 fetch), then switches to \"on request\" by itself");
        observer = new ContentObserver(handler) {
            @Override public void onChange(boolean selfChange, Uri uri) {
                if (!running) return;
                keeper.onSettingChanged();
                publish();
            }
        };
        try {
            resolver.registerContentObserver(Settings.Global.getUriFor(ADB_ENABLED), false, observer);
        } catch (RuntimeException e) {
            log("changes of adb_enabled cannot be watched: " + e);
        }
        // Every Wi-Fi network, with or without internet: a phone's hotspot or a café's Wi-Fi counts as much as home.
        networkCallback = new ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(Network n) { changed(); }
            @Override public void onLost(Network n) { changed(); }
            @Override public void onCapabilitiesChanged(Network n, NetworkCapabilities c) { changed(); }
            // 0.7.2: the address can come after "available": its arrival is a reason to look too
            @Override public void onLinkPropertiesChanged(Network n, android.net.LinkProperties lp) { changed(); }
            private void changed() {
                if (!running) return;
                recheckStep = 0;            // any network event: the safety net's count starts again (0.7.3)
                keeper.onNetworkChanged();
                updateListener();
                publish();
            }
        };
        try {
            NetworkRequest request = new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)

                    .build();
            connectivity.registerNetworkCallback(request, networkCallback, handler);
        } catch (RuntimeException e) {
            networkCallback = null;
            log("Wi-Fi networks cannot be watched: " + e + " (the mode \"only on the home Wi-Fi\" then acts only at the app's start and when adb_enabled changes)");
        }
        // A scan's results tell the connected access point's protection (asked for when it is not known yet).
        scans = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                if (!running) return;
                keeper.onNetworkChanged();
                publish();
            }
        };
        try {
            context.registerReceiver(scans, new IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION), null, handler);
        } catch (RuntimeException e) {
            scans = null;
        }
        log("permissions: WRITE_SECURE_SETTINGS " + (permission() ? "given" : "NOT given") + ", location " + (fineLocation() ? "given" : "NOT given")
                + ", background location " + (backgroundLocation() ? "given" : "NOT given (Android hides the Wi-Fi's name while no screen of Carkit is in front: "
                + "\"only on the home Wi-Fi\" then leaves ADB as it is)"));
        keeper.start();
        updateListener();
        // The screen going off or on: on the car adb_enabled went to 0 about when the screen went off.
        screen = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                if (!running) return;
                keeper.onScreen(Intent.ACTION_SCREEN_ON.equals(i.getAction()));
                publish();
            }
        };
        try {
            IntentFilter f = new IntentFilter(Intent.ACTION_SCREEN_ON);
            f.addAction(Intent.ACTION_SCREEN_OFF);
            context.registerReceiver(screen, f, null, handler);
        } catch (RuntimeException e) {
            screen = null;
        }
        try {
            PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
            if (pm != null) keeper.onScreen(pm.isInteractive());
        } catch (RuntimeException ignored) { }
        publish();
    }

    @Override public void stop() {
        running = false;
        if (observer != null) resolver.unregisterContentObserver(observer);
        if (networkCallback != null) { try { connectivity.unregisterNetworkCallback(networkCallback); } catch (RuntimeException ignored) { } }
        if (scans != null) { try { context.unregisterReceiver(scans); } catch (RuntimeException ignored) { } }
        if (screen != null) { try { context.unregisterReceiver(screen); } catch (RuntimeException ignored) { } }
        for (Runnable r : timers.values()) handler.removeCallbacks(r);
        timers.clear();
        if (homeBack != null) handler.removeCallbacks(homeBack);
        if (rescue != null) handler.removeCallbacks(rescue);
        handler.removeCallbacks(closeAway);
        handler.removeCallbacks(recheck);
        if (server != null) server.stop();
    }

    @Override public void onVhalConnected() { }
    @Override public void onVhalDisconnected(String why) { }

    @Override public void onValues(List<Proto.PropValue> values) {
        for (Proto.PropValue v : values) {
            if (v.prop != Vhal.USB_SOCKET_MODE || !v.hasInt()) continue;
            int mode = v.ints.get(0);
            if (mode == usbMode) continue;
            usbMode = mode;
            log("car: USB socket mode " + mode + (mode == 0 ? " (ADB cable)" : mode == 1 ? " (USB sticks)" : "") + "; \"Keep ADB open\" never changes it");
        }
    }

    @Override public boolean onCommand(Intent intent) {
        String action = intent.getAction();
        if (ACTION_SETTINGS.equals(action)) {
            AdbKeeper.Config c = settings.config();
            if (c.maxPerStart != AdbKeeper.MAX_PER_START) log("test: stops after " + c.maxPerStart + " times instead of " + AdbKeeper.MAX_PER_START);
            readRequestSettings(c);
            keeper.setConfig(c);
            updateListener();
            int back = intent.getIntExtra(EXTRA_HOME_BACK_SEC, 0);
            if (back > 0) homeBackLater(intent.getStringExtra(EXTRA_HOME_BACK), intent.getBooleanExtra(EXTRA_OPEN_BACK, false), back);
            int rescue = intent.getIntExtra(EXTRA_RESCUE_SEC, 0);
            if (rescue > 0) rescueLater(rescue);
            publish();
            return true;
        }
        if (ACTION_WINDOW.equals(action)) {
            int minutes = intent.getIntExtra(EXTRA_MINUTES, 0);
            if (!AdbKeeper.REQUEST.equals(mode)) {
                log("ADB window asked for on the car's screen, but the mode is not \"on request\": nothing done");
            } else if (minutes <= 0) {
                setWindow(0, "closed on the car's screen", false);
            } else {
                int m = AdbRequest.clampMinutes(minutes, windowMin);
                setWindow(System.currentTimeMillis() + m * 60_000L, "opened on the car's screen for " + m + " min", false);
            }
            publish();
            return true;
        }
        if (ACTION_NEW_SECRET.equals(action)) {
            secrets.renew();
            log("a NEW secret for ADB on request was made: Carstick's copy no longer works; fetch the new one over ADB (tools\\adb-open.ps1 fetch) while ADB is open");
            publish();
            return true;
        }
        if (ACTION_CHECK.equals(action)) {
            keeper.recheck(intent.getBooleanExtra(EXTRA_LOG, false));
            publish();
            return true;
        }
        return false;
    }

    /**
     * Tests only: an emulator test that makes the app think it is away closes ADB, and with it its own way back in.
     * So the home name is set back by the app itself after a while.
     */
    private void homeBackLater(final String name, final boolean open, int seconds) {
        if (homeBack != null) handler.removeCallbacks(homeBack);
        log("test: home is set back to \"" + name + "\"" + (open ? " (open allowed)" : "") + " in " + seconds + " s");
        homeBack = new Runnable() {
            @Override public void run() {
                homeBack = null;
                if (!running) return;
                WifiSettings w = new WifiSettings(context);
                w.setHome(name);
                w.setAllowOpenForTest(open);
                log("test: home is \"" + name + "\" again");
                keeper.setConfig(settings.config());
                publish();
                CoreService.start(context, new Intent(WifiModule.ACTION_SETTINGS));
            }
        };
        handler.postDelayed(homeBack, seconds * 1000L);
    }

    private Runnable rescue;

    /** Tests only: see EXTRA_RESCUE_SEC. */
    @SuppressWarnings("deprecation")
    private void rescueLater(int seconds) {
        if (rescue != null) handler.removeCallbacks(rescue);
        log("test: Wi-Fi is switched on and the mode set to \"always\" in " + seconds + " s");
        rescue = new Runnable() {
            @Override public void run() {
                rescue = null;
                if (!running) return;
                try { if (wifi != null) wifi.setWifiEnabled(true); } catch (RuntimeException ignored) { }
                settings.setMode(AdbKeeper.ALWAYS);
                log("test: Wi-Fi switched on, mode \"always\"");
                keeper.setConfig(settings.config());
                publish();
            }
        };
        handler.postDelayed(rescue, seconds * 1000L);
    }

    private void publish() { status = keeper.status(); }

    // ------------------------------------------------------------------ 0.6.6: adbd lent to Carkit itself

    /** Does adbd answer on its network port now (127.0.0.1)? */
    public boolean adbdListening() {
        int p = port();
        return listening(p > 0 ? p : AdbKeeper.PORT_DEFAULT);
    }

    /** The port adbd answers on (the configured one, else 5566). */
    public int adbdPort() {
        int p = port();
        return p > 0 ? p : AdbKeeper.PORT_DEFAULT;
    }

    /** 0.8.4: the loans of adbd to parts of Carkit, counted (the Android Auto patch and Car appearance may overlap). */
    private final AdbLoans loans = new AdbLoans();

    /**
     * 0.6.6: switches adbd on for a moment for Carkit's own use (the Android Auto patch, Car appearance), on the
     * service's thread. While lent, "Keep ADB open" corrects nothing. 0.8.4: every use takes a loan, also when adbd
     * already answers; the loans are counted (AdbLoans), and adb_enabled is given back only when the last one closes.
     * Returns the loan (to be given back to giveBackAdb), or null when adbd could not be switched on (no
     * WRITE_SECURE_SETTINGS, not running). ADB has no password on this car and listens on every network: the caller
     * keeps the time short and always gives it back.
     */
    public AdbLoans.Loan borrowAdb(String why) {
        if (!running || keeper == null) return null;
        int before = adbEnabled();
        AdbLoans.Loan l = loans.open(why, before);
        if (l.first) { keeper.setBorrowed(true, why); publish(); }
        if (!l.write1) {
            log("adbd lent to " + why + " (adb_enabled is 1 already); loans open: " + loans.holdersText());
            return l;
        }
        // 0.10.0: opened another way (an unlock stick starts adbd without adb_enabled): used as it is. Writing 1 and then 0
        // again would end it, and with it somebody's open ADB.
        if (listening(adbdPort())) {
            log("adbd lent to " + why + ": it answers already, adb_enabled stays " + AdbKeeper.text(before) + "; loans open: " + loans.holdersText());
            return l;
        }
        boolean ok = permission() && putAdbEnabled(1);
        if (!ok) {
            boolean last = loans.drop(l);
            if (last) { keeper.setBorrowed(false, "the loan failed"); publish(); }
            log("adbd NOT lent to " + why + ": " + (permission() ? "adb_enabled = 1 was not accepted" : "the permission WRITE_SECURE_SETTINGS has not been given")
                    + (last ? "" : "; loans still open: " + loans.holdersText()));
            return null;
        }
        log("adbd lent to " + why + ": adb_enabled " + AdbKeeper.text(before) + " -> 1; given back as soon as it is done; loans open: " + loans.holdersText());
        return l;
    }

    /**
     * Gives a loan back. Only when it is the last open loan does adb_enabled go back to what it was before the first
     * loan, unless "Keep ADB open" wants it on now (a window was opened meanwhile, "always", at home), then it stays
     * on. On the service's thread.
     */
    public void giveBackAdb(AdbLoans.Loan loan, String why) {
        if (keeper == null || loan == null) return;
        Integer target = loans.close(loan, keeper.wantedNow());
        int now = adbEnabled();
        if (target == null) {
            log("adbd given back by " + why + ": adb_enabled stays " + AdbKeeper.text(now) + ", still lent to " + loans.holdersText());
            return;
        }
        if (now != target) {
            boolean ok = putAdbEnabled(target);
            log("adbd given back by " + why + ": adb_enabled " + AdbKeeper.text(now) + " -> " + target + (ok ? "" : " (NOT accepted)") + " (the last loan)");
        } else {
            log("adbd given back by " + why + ": adb_enabled stays " + AdbKeeper.text(now) + " (the last loan)");
        }
        keeper.setBorrowed(false, "adbd given back");
        publish();
    }

    /** 0.8.4: who holds a loan of adbd now ("nobody" when none). */
    public String adbLoans() { return loans.holdersText(); }

    // ------------------------------------------------------------------ ADB on request

    private void readRequestSettings(AdbKeeper.Config c) {
        mode = c.mode;
        windowUntil = c.windowUntil;
        windowByLaptop = settings.windowByLaptop();
        windowMin = settings.windowMin();
    }

    /**
     * Listens on port 29090 while the mode is "request" and the head unit is on the home Wi-Fi (or any Wi-Fi if allowed).
     * The decision is ListenRules'. The network events are what drive it; behind them a safety net looks again (1 min,
     * 5 min, then every 15 min) only while on request, on a Wi-Fi with an address, and not listening (0.7.3).
     */
    private void updateListener() {
        if (server == null) return;
        handler.removeCallbacks(recheck);
        boolean requestMode = AdbKeeper.REQUEST.equals(mode);
        HomeCheck.Result home = null;
        ListenRules.Wifi w = new ListenRules.Wifi();
        java.net.InetAddress address = null;
        if (requestMode) {
            java.net.Inet4Address a = WifiNow.wifiAddress(connectivity);
            home = HomeCheck.check(new WifiSettings(context).homeRules(), WifiNow.read(wifi, connectivity));
            w.address = a == null ? "" : a.getHostAddress();
            w.anyWifiAllowed = settings.requestAnyWifi();
            w.home = home.home();
            w.unknown = home.unknown();
            address = a;
        }
        ListenRules.Decision d = ListenRules.decide(requestMode, w);
        if (d.address.isEmpty()) address = null;
        String why = d.why;
        boolean onWifiThatCounts = d.counts;
        boolean loopback = AdbKeeper.REQUEST.equals(mode) && settings.testLoopback();
        String want = address != null || loopback ? (address == null ? "" : address.getHostAddress()) + (loopback ? "+lo" : "") : "";
        if (!want.equals(lastBound)) {
            lastBound = want;
            server.stop();
            if (!want.isEmpty()) {
                try {
                    server.start(address, AdbRequest.PORT, loopback);
                    log("ADB on request: listening on " + server.bound() + " (" + why + (loopback ? "; and on 127.0.0.1 for a test" : "") + ")");
                } catch (IOException e) {
                    lastBound = "";
                    why = "port " + AdbRequest.PORT + " could not be opened: " + e.getMessage();
                    if (!why.equals(lastBindError)) log("ADB on request: " + why);   // once per error, not every retry
                    lastBindError = why;
                }
            } else if (AdbKeeper.REQUEST.equals(mode)) {
                log("ADB on request: not listening (" + why + ")");
            }
        }
        listenWhy = why;
        boolean listeningOnWifi = !lastBound.isEmpty() && !lastBound.startsWith("+lo");
        if (listeningOnWifi) lastBindError = "";
        // The safety net (0.7.3): only on request, on a Wi-Fi with an address, and not listening on it.
        if (ListenRules.recheckAfterBind(requestMode, !w.address.isEmpty(), listeningOnWifi)) {
            handler.postDelayed(recheck, ListenRules.recheckMs(recheckStep));
        }
        // A window opened on the home Wi-Fi does not follow the car away from it.
        boolean leaveWindow = AdbKeeper.REQUEST.equals(mode) && windowUntil > System.currentTimeMillis() && !onWifiThatCounts && !(home != null && home.unknown());
        if (leaveWindow && !awayClosePending) {
            awayClosePending = true;
            handler.postDelayed(closeAway, WINDOW_AWAY_MS);
            log("ADB on request: no longer on " + (settings.requestAnyWifi() ? "a Wi-Fi" : "the home Wi-Fi") + "; the open window is closed in " + (WINDOW_AWAY_MS / 1000) + " s unless it comes back");
        } else if (!leaveWindow && awayClosePending) {
            awayClosePending = false;
            handler.removeCallbacks(closeAway);
        }
    }

    private final Runnable recheck = new Runnable() {
        @Override public void run() {
            if (!running) return;
            recheckStep++;
            updateListener();
            publish();
        }
    };

    private final Runnable closeAway = new Runnable() {
        @Override public void run() {
            awayClosePending = false;
            if (!running || windowUntil <= System.currentTimeMillis()) return;
            setWindow(0, "the head unit left the Wi-Fi the window was opened on", false);
        }
    };

    // AdbRequest.Host (called on the request threads; the keeper is told on the service's thread)

    @Override public byte[] random16() { byte[] b = new byte[16]; random.nextBytes(b); return b; }
    @Override public byte[] secret() { return secrets.secret(); }
    @Override public long windowUntil() { return windowUntil; }
    @Override public boolean active() { return AdbKeeper.REQUEST.equals(mode); }
    @Override public int windowMin() { return windowMin; }
    @Override public int adbPort() { int p = status.port; return p > 0 ? p : AdbKeeper.PORT_DEFAULT; }

    /** From the laptop (AdbRequest). */
    @Override public void setWindow(long until, String why) { setWindow(until, why, true); }

    private void setWindow(long until, String why, boolean fromLaptop) {
        windowUntil = until;
        windowByLaptop = until > 0 && fromLaptop;
        settings.setWindowByLaptop(windowByLaptop);
        settings.setWindowUntil(until);
        log("ADB window " + why + (until > 0 ? " (until " + AdbRequest.clock(until) + ")" : ""));
        handler.post(() -> {
            if (!running) return;
            AdbKeeper.Config c = settings.config();
            readRequestSettings(c);
            keeper.setConfig(c);
            updateListener();
            publish();
            Runnable l = windowListener;
            if (l != null) l.run();
        });
    }

    /**
     * 0.8.6: the end of the ADB window opened from the laptop (wall ms), or 0 when none is open (or the open one was
     * opened on the car's screen, or the mode is not "on request"). Keep the car awake holds the car for it.
     */
    public long laptopWindowUntil() {
        long until = windowUntil;
        return windowByLaptop && AdbKeeper.REQUEST.equals(mode) && until > System.currentTimeMillis() ? until : 0;
    }

    /** 0.8.6: told (on the service's thread) whenever the window opens, changes or closes. */
    public void setWindowListener(Runnable r) { windowListener = r; }

    /** The "adbRequest" block of the status. */
    public org.json.JSONObject requestStatus() throws org.json.JSONException {
        org.json.JSONObject o = new org.json.JSONObject();
        long now = System.currentTimeMillis();
        long until = windowUntil > now && AdbKeeper.REQUEST.equals(mode) ? windowUntil : 0;
        o.put("mode", mode);
        o.put("active", AdbKeeper.REQUEST.equals(mode));
        String bound = server == null ? "" : server.bound();
        o.put("listening", !bound.isEmpty());
        o.put("address", bound);
        o.put("why", listenWhy);
        o.put("windowOpen", until != 0);
        o.put("until", until);
        o.put("windowMin", windowMin);
        o.put("anyWifi", settings.requestAnyWifi());
        o.put("secretSet", secrets.has());
        o.put("fetchedAt", secrets.fetchedAt());
        o.put("migrationPending", settings.migrationPending());
        o.put("lockedUntil", request == null ? 0 : request.lockedUntil());
        o.put("failures", request == null ? 0 : request.failures());
        o.put("lastRequest", request == null ? "" : request.lastRequest());
        return o;
    }

    // ------------------------------------------------------------------ AdbKeeper.Host

    @Override public long wall() { return System.currentTimeMillis(); }   // (both hosts)
    @Override public long elapsed() { return SystemClock.elapsedRealtime(); }

    @Override public long bootId() {
        // Android counts its starts. Where that number cannot be read: the minute the head unit started.
        try {
            int count = Settings.Global.getInt(resolver, Settings.Global.BOOT_COUNT, -1);
            if (count >= 0) return count;
        } catch (RuntimeException ignored) { }
        return -2 - (System.currentTimeMillis() - SystemClock.elapsedRealtime()) / 600_000;
    }

    @Override public boolean permission() {
        return context.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED;
    }

    @Override public int adbEnabled() {
        try {
            return Settings.Global.getInt(resolver, ADB_ENABLED, AdbKeeper.NOT_SET);
        } catch (RuntimeException e) {
            return AdbKeeper.NOT_SET;
        }
    }

    @Override public boolean putAdbEnabled(int value) {
        try {
            return Settings.Global.putInt(resolver, ADB_ENABLED, value == 0 ? 0 : 1);
        } catch (RuntimeException e) {
            log("writing adb_enabled failed: " + e);
            return false;
        }
    }

    @Override public HomeCheck.Network wifi() { return WifiNow.read(wifi, connectivity); }

    /** ACCESS_FINE_LOCATION (or COARSE): the Wi-Fi's name while a screen of Carkit is in front. */
    public boolean fineLocation() {
        return context.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                || context.checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    /**
     * ACCESS_BACKGROUND_LOCATION: the Wi-Fi's name also while no screen of Carkit is in front (Android 10 and later).
     * Missing on the car: Android then hid the name in the background. On Android 9 there is no such
     * permission: the location permission alone counts.
     */
    public boolean backgroundLocation() { return backgroundLocation(context); }

    public static boolean backgroundLocation(Context context) {
        if (android.os.Build.VERSION.SDK_INT < 29) {
            return context.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                    || context.checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
        }
        return context.checkSelfPermission("android.permission.ACCESS_BACKGROUND_LOCATION") == PackageManager.PERMISSION_GRANTED;
    }

    @SuppressWarnings("deprecation")
    @Override public void scan() {
        try {
            if (wifi != null && !wifi.startScan()) log("a Wi-Fi scan (to read the access point's protection) was not started: the system limits scans; the next one will tell");
        } catch (RuntimeException e) {
            log("a Wi-Fi scan could not be started: " + e);
        }
    }

    @Override public int port() {
        // As ADB's service chooses it on Android 11: service.adb.tcp.port when it is set at all, else
        // persist.adb.tcp.port; a value that is not a positive number means no network port.
        String v = prop("service.adb.tcp.port").trim();
        if (v.isEmpty()) v = prop("persist.adb.tcp.port").trim();
        try {
            int port = Integer.parseInt(v);
            return port > 0 && port < 65536 ? port : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    @Override public boolean listening(int port) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", port), 700);
            return true;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    @Override public String facts() {
        StringBuilder b = new StringBuilder();
        for (String name : PROPS) b.append(name).append("=[").append(prop(name)).append("] ");
        int wifiAdb;
        try { wifiAdb = Settings.Global.getInt(resolver, "adb_wifi_enabled", AdbKeeper.NOT_SET); } catch (RuntimeException e) { wifiAdb = AdbKeeper.NOT_SET; }
        b.append("adb_wifi_enabled=").append(wifiAdb == AdbKeeper.NOT_SET ? "not set" : String.valueOf(wifiAdb));
        if (usbMode != Integer.MIN_VALUE) b.append(" usb-socket-mode=").append(usbMode);
        return b.toString();
    }

    @Override public void later(final String timer, long delayMs) {
        cancel(timer);
        Runnable r = new Runnable() {
            @Override public void run() {
                if (timers.get(timer) != this) return;
                timers.remove(timer);
                if (!running) return;
                keeper.onTimer(timer);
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
    @Override public void save(AdbKeeper.Saved saved) { settings.save(saved); }

    // ------------------------------------------------------------------ reading system properties

    private static Method propGet;
    private static boolean propGetTried;

    /** A system property, "" when it is not set or may not be read, "?" when Android's reader could not be reached. */
    static String prop(String name) {
        if (!propGetTried) {
            propGetTried = true;
            try {
                propGet = Class.forName("android.os.SystemProperties").getMethod("get", String.class);
            } catch (ReflectiveOperationException | RuntimeException ignored) { }
        }
        if (propGet == null) return "?";
        try {
            Object v = propGet.invoke(null, name);
            return v == null ? "" : v.toString();
        } catch (ReflectiveOperationException | RuntimeException e) {
            return "?";
        }
    }
}

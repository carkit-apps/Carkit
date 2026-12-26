package dev.ex5.carkit.wifi;

/**
 * The rules of "Wi-Fi on while charging at home", with no Android in them (WifiModule is the Android side).
 *
 * When the car is plugged in (the charge limit's plug state from the car, no polling) and this is switched on:
 *   1. one Wi-Fi scan (Wi-Fi is switched on for it if it is off, and off again if the home network is not there);
 *   2. home network seen: Wi-Fi is kept on until the car is unplugged: a Wi-Fi lock (high performance) and a partial
 *      wake lock are held, Wi-Fi is switched on again if something switches it off (0.6.4: never given up while
 *      wanted; the wait grows with each switch-off in a row, REENABLE_BACKOFF_MS: 1, 2, 3, 5, 10, 15, 30 s, 2 min, 5 min, then every
 *      5 min, and starts again at 3 s once Wi-Fi has stayed connected to the home network for CALM_MS), and when it is
 *      not connected to the home network CONNECT_MS later it is switched off and on once;
 *   3. unplugged: everything is let go. Wi-Fi itself is left as it is.
 * Home network not seen: nothing is held and nothing more is done until the next plug-in.
 *
 * "Keep Wi-Fi on at home even when not plugged in" ("always", off by default) does the same without the plug-in:
 * it looks when the app starts (the head unit starting; Wi-Fi is switched on to look), when the display wakes up (only
 * if Wi-Fi is on), at the plug-in and unplug, and when Wi-Fi connects to the home network by itself. It keeps holding
 * until the home network is no longer seen (the car drove away: the connection is lost, and a scan a minute later no
 * longer finds it). Unplugging does not let go while it is on.
 *
 * What the car does: when the driver leaves (usage mode 2 to 1) the car's
 * com.ecarx.oem.carpowercustom.service switches Wi-Fi off (setWifiEnabled false), and on again at 1 to 2. Not
 * charging, the head unit powers off about 4 minutes later (mode 0); charging, it was seen running in mode 1 for 29
 * minutes. So while held, Wi-Fi switched off by something else is switched on again and asked to reconnect.
 *
 * 0.6.4, from the car's log: the car
 * switches Wi-Fi off at EVERY change of the centre display's power state to one that is not POWER_ALL_ON
 * (BACKLIGHT_OFF_TOUCH_ON when the driver leaves, POWER_ALL_OFF 30 s later, and more changes between those two while
 * the car stands charging), whenever Wi-Fi is on at that moment, unless the vendor property vendor.keep.wifion is not
 * "0". There is no timer in it: each switch-off is one display change. Once there were six such changes in
 * 2.5 minutes after the plug-in, so 0.6.0's "at most 5 in a row" gave up and Wi-Fi stayed
 * off until the door was opened (POWER_ALL_ON: the car switches Wi-Fi on again itself). Since 0.6.4 the
 * switch-ons are never given up while wanted; the growing wait lets a burst of display changes pass while Wi-Fi is
 * off (the car only switches off a Wi-Fi that is on), so a burst costs a few switch-ons, not a fight.
 *
 * Connected to a Wi-Fi whose name Android hides from Carkit (no background location), or whose protection is not
 * known yet, is neither home nor away (HomeCheck.unknown): nothing is held because of it, nothing held is let go
 * because of it, and Wi-Fi is not switched off and on because of it. Only "home not seen" or a readable other
 * network counts as away. (0.3.0 took a hidden name for "not home"; on the car that closed ADB at home.)
 *
 * 0.5.0, two fixes from the car's log:
 *   (a) a refused setWifiEnabled no longer ends the rule until the next plug-in. It keeps watching: whenever Wi-Fi
 *       connects to the home network while it is wanted (switched on by hand, or by the car), it starts holding;
 *   (b) the refusal came from Android Auto's wireless projection holding the radio as a hotspot (Android 11 refuses
 *       setWifiEnabled to ordinary apps while the hotspot runs). Then the car's projection service is asked to switch
 *       the radio to Wi-Fi (Host.askProjectionForWifi), as the car's own Wi-Fi switch does.
 *   While the car is out of P with the Android Auto rule on (Host.aaWantsRadio), Wi-Fi switched off is not switched
 *   back on: Android Auto has the radio then.
 *
 * Stuck connection (car log): while Wi-Fi is held at home, StuckWatch reads the link
 * every 10 s. Associated with home (or on its way) but without a CONNECTED Wi-Fi network with an IPv4 address for
 * 25 s is stuck: disconnect and reconnect; then Wi-Fi off and on; then the same off and on after 1, 2, 5 min, then
 * every 5 min. Its own switch-off is not answered by the switch-on-again rule below; it stops at the shutdown.
 *
 * The partial wake lock is held only while plugged in. Without the plug ("even when not plugged in") only the
 * Wi-Fi lock is held: the head unit does not suspend in mode 1 anyway, and Carkit does not try to block or delay the
 * car powering the head unit off. When Android announces the shutdown, everything is let go.
 */
public final class WifiRules {
    public static final long WIFI_ON_WAIT_MS = 20_000;
    /** After asking the projection service: it stops the hotspot first (about 1 to 2 s), then switches Wi-Fi on. */
    public static final long PROJECTION_WAIT_MS = 40_000;
    /** At most this many asks of the projection service per plug-in. */
    public static final int MAX_PROJECTION = 3;
    public static final long SCAN_WAIT_MS = 15_000;
    public static final long CONNECT_MS = 60_000;
    public static final long REENABLE_DELAY_MS = 3_000;
    public static final long TOGGLE_OFF_MS = 3_000;
    /**
     * 0.6.4: the wait before switching Wi-Fi on again after the n-th switch-off in a row (n from 0); after the last
     * entry, every 5 minutes for as long as it is wanted. Replaces 0.6.0's MAX_REENABLE (5 in a row, then left off).
     * 0.6.5: seven tries in the first minute (a passing switch-off is over within seconds), then 2 min, 5 min.
     */
    public static final long[] REENABLE_BACKOFF_MS = { 1_000, 2_000, REENABLE_DELAY_MS, 5_000, 10_000, 15_000, 30_000, 2 * 60_000, 5 * 60_000 };
    /** 0.6.4: Wi-Fi could not be switched on (the system refused) after home was seen in this plug-in: tried again this often. */
    public static final long RETRY_MS = 5 * 60_000;
    /**
     * 0.5.1: connected to the home network this long without being switched off, the re-enable count starts again.
     * (0.5.0 counted per plug-in: the car's power service switched Wi-Fi off 2 times when the driver
     * left and 3 times at the return, so the next visit would have left Wi-Fi off for the night.)
     */
    public static final long CALM_MS = 10 * 60_000;

    /** The wait before the next switch-on, when `done` switch-ons in a row have been made already. */
    public static long reenableDelay(int done) {
        if (done < 0) done = 0;
        return REENABLE_BACKOFF_MS[Math.min(done, REENABLE_BACKOFF_MS.length - 1)];
    }

    /** "3 s", "30 s", "2 min", "5 min". */
    public static String duration(long ms) {
        return ms < 60_000 || ms % 60_000 != 0 ? (ms / 1000) + " s" : (ms / 60_000) + " min";
    }

    public static final String T_WIFI_ON = "wifi-on-wait", T_SCAN = "wifi-scan-wait", T_CONNECT = "wifi-connect",
            T_REENABLE = "wifi-reenable", T_TOGGLE_ON = "wifi-toggle-on", T_CALM = "wifi-calm", T_RETRY = "wifi-retry";

    public static final String OFF = "off", UNPLUGGED = "unplugged", WAITING_WIFI = "waiting-for-wifi", SCANNING = "scanning",
            HOME = "home", AWAY = "away", NO_WIFI = "cannot-switch-wifi-on", UNKNOWN = "home-unknown";

    public interface Host {
        boolean wifiEnabled();
        /** Switches Wi-Fi on or off. False when the system refused. */
        boolean setWifiEnabled(boolean on);
        /** Starts a scan. False when the system refused (too many scans): the last results are used. */
        boolean startScan();
        /** How many networks the last scan found, and whether the home Wi-Fi is one of them (HomeCheck: name, password, access point). */
        int scanCount();
        boolean seen(String ssid);
        /** The network Wi-Fi is connected to, or "" when none (or when it may not be read). */
        String connectedSsid();
        /** Is Wi-Fi connected to the home Wi-Fi as HomeCheck sees it (the name alone is not enough)? */
        boolean connectedHome();
        /**
         * Is Wi-Fi connected to a network that cannot be told to be home or not (its name hidden from Carkit, or the
         * home name with its protection not known yet)? Then it is neither home nor away.
         */
        default boolean homeUnknown() { return false; }
        /**
         * Why homeUnknown() (0.7.2): "whose name is hidden from Carkit", or for the home name with its protection not
         * known yet "called \"HomeWiFi\" whose protection is not known yet". Once the log said the
         * name was hidden right after "home check: ... name: yes": the protection was what was missing.
         */
        default String unknownWhy() { return "whose name is hidden from Carkit"; }
        /** Is the radio a hotspot now (Android Auto's wireless projection)? */
        default boolean softAp() { return false; }
        /** Asks the car's projection service to switch the radio to Wi-Fi. False when that could not be asked. */
        default boolean askProjectionForWifi(String why) { return false; }
        /** Does Android Auto want the radio now (the AA rule on, the car out of P)? */
        default boolean aaWantsRadio() { return false; }
        /** Asks Wi-Fi to connect again to a saved network. */
        void reconnect();
        /** The Wi-Fi link as Android has it, for the stuck-connection watch (StuckWatch); null when it cannot be read. */
        default StuckWatch.Link link() { return null; }
        /** Drops the current Wi-Fi association (WifiManager.disconnect). False when the system refused. */
        default boolean disconnect() { return false; }
        /** A clock in milliseconds that does not jump (SystemClock.elapsedRealtime on the car). */
        default long now() { return System.nanoTime() / 1_000_000L; }
        /** Takes (on) or lets go (!on) of the Wi-Fi lock; the partial wake lock only when wake is true as well. */
        void hold(boolean on, boolean wake);
        void later(String timer, long delayMs);
        void cancel(String timer);
        void log(String line);
    }

    public static final class Config {
        public boolean on = false;
        public String home = "";
        /** Keep Wi-Fi on at home even when not plugged in. */
        public boolean always = false;
        /** Repair a stuck Wi-Fi connection (StuckWatch) while Wi-Fi is held at home. On by default: a car bug. */
        public boolean repairStuck = true;
    }

    public static final class Status {
        public boolean on, always, plugged, holding, toggled;
        public String state = UNPLUGGED, home = "", connected = "";
        public int reenables, askedProjection;
        /** 0.6.4: the wait before the next planned switch-on (0 when none is planned). */
        public long nextReenableMs;
        public boolean softAp;
        public boolean repairStuck;
        public String refusedReason = "";
        /** The stuck-connection watch (StuckWatch): Wi-Fi associated with home but without an address is repaired. */
        public StuckWatch.Status stuck = new StuckWatch.Status();
    }

    private final Host host;
    private final StuckWatch watch;
    private Config config;
    private boolean plugged, holding, turnedOnToLook, toggled, toggling, connectedNoted, rescanned;
    /** 0.6.4: home was seen since the last look (the plug-in, a settings change): a refused switch-on is tried again. */
    private boolean homeSeen;
    private int reenables, askedProjection;
    private long nextReenableMs;
    private String state = UNPLUGGED;
    private String refusedReason = "";

    public WifiRules(Host host, Config config) {
        this.host = host;
        this.config = config;
        this.watch = new StuckWatch(new StuckWatch.Host() {
            @Override public StuckWatch.Link link() { return host.link(); }
            @Override public boolean disconnect() { return host.disconnect(); }
            @Override public void reconnect() { host.reconnect(); }
            @Override public boolean setWifiEnabled(boolean on) { return host.setWifiEnabled(on); }
            @Override public boolean wifiEnabled() { return host.wifiEnabled(); }
            @Override public boolean radioElsewhere() { return host.softAp() || host.aaWantsRadio(); }
            @Override public long now() { return host.now(); }
            @Override public void later(String timer, long delayMs) { host.later(timer, delayMs); }
            @Override public void cancel(String timer) { host.cancel(timer); }
            @Override public void log(String line) { host.log(line); }
        });
        if (!config.on && !config.always) state = OFF;
    }

    /** Should Wi-Fi be kept on at home right now: plugged in with the first switch, or the second switch on. */
    private boolean wanted() { return (config.on && plugged) || config.always; }

    /** The app started (with = true: Wi-Fi may be switched on to look) or the display woke up (false). */
    public void onLook(String why, boolean mayTurnOn) {
        if (!config.always || busy()) return;
        look(why, mayTurnOn);
    }

    private boolean busy() { return HOME.equals(state) || SCANNING.equals(state) || WAITING_WIFI.equals(state); }

    public void setConfig(Config c) {
        Config was = config;
        config = c;
        if (was.repairStuck != c.repairStuck) {
            host.log("settings: repair a stuck Wi-Fi connection " + (c.repairStuck ? "on" : "off"));
            if (!c.repairStuck) watch.stop(true, "repairing a stuck connection was switched off");
            else if (holding) watch.start(c.home);
        }
        if (was.on == c.on && was.always == c.always && same(was.home, c.home)) return;
        host.log("settings: while charging " + (c.on ? "on" : "off") + ", also when not plugged in " + (c.always ? "on" : "off") + ", home network \"" + c.home + "\"");
        if (!wanted()) {
            stopAll("switched off");
            state = c.on || c.always ? UNPLUGGED : OFF;
        } else if (!busy() || !same(was.home, c.home)) {
            stopAll(null);
            look("the settings were changed", true);
        }
    }

    /** The car was plugged in (true) or has been unplugged (false). */
    public void onPlug(boolean now, String why) {
        if (now == plugged) return;
        plugged = now;
        if (holding) host.hold(true, now);        // the wake lock only while plugged in
        if (now) {
            if (!config.on && !config.always) return;
            if (HOME.equals(state)) host.log("plugged in (" + why + "): already at home, Wi-Fi is already kept on (and now the wake lock too)");
            else if (!busy()) look("plugged in (" + why + ")", true);
            return;
        }
        if (config.always) {
            if (HOME.equals(state)) host.log("unplugged: Wi-Fi is still kept on, \"keep Wi-Fi on at home even when not plugged in\" is on (the wake lock is let go)");
            return;
        }
        stopAll("unplugged");
        state = config.on ? UNPLUGGED : OFF;
    }

    public void onWifiState(boolean enabled) {
        watch.linkChanged(true);
        if (WAITING_WIFI.equals(state) && enabled) {
            host.cancel(T_WIFI_ON);
            scan();
            return;
        }
        if (enabled && wanted() && (NO_WIFI.equals(state) || AWAY.equals(state))) {
            // (a) Wi-Fi came on by itself or by hand after Carkit could not switch it on: look for home again.
            host.log("Wi-Fi came on (not by Carkit): looking for \"" + config.home + "\" again");
            turnedOnToLook = false;
            if (host.connectedHome()) goHome("Wi-Fi connected to it");
            else scan();
            return;
        }
        if (!HOME.equals(state) || toggling || watch.switchingOff()) return;     // (nor the stuck-connection watch's own off-and-on)
        if (!enabled) {
            if (host.aaWantsRadio()) {
                host.log("Wi-Fi was switched off while the car is out of P: Android Auto has the radio, so it is not switched on again");
                return;
            }
            host.cancel(T_CALM);
            long wait = reenableDelay(reenables);
            nextReenableMs = wait;
            host.log("Wi-Fi was switched off (not by Carkit) while " + (plugged ? "plugged in" : "parked") + " at home (on the car the power service does this at each change of the display's power state while the driver is away): switching it on again in "
                    + duration(wait) + (reenables == 0 ? "" : " (switch-off " + (reenables + 1) + " in a row; the waits are 1, 2, 3, 5, 10, 15 and 30 s, 2 min, 5 min, then every 5 min; never given up while wanted)"));
            host.later(T_REENABLE, wait);
        } else {
            host.cancel(T_REENABLE);
            nextReenableMs = 0;
            if (!host.connectedHome()) host.later(T_CONNECT, CONNECT_MS);
        }
    }

    /** Android announces that the head unit shuts down: everything is let go, nothing is held against it. */
    public void onShutdown() {
        watch.stop(false, "the head unit is shutting down");
        stopAll("the head unit is shutting down");
        state = config.on || config.always ? UNPLUGGED : OFF;
    }

    public void onScanDone() {
        if (!SCANNING.equals(state)) return;
        host.cancel(T_SCAN);
        decide(true);
    }

    /** Wi-Fi connected to a network (home: it passes HomeCheck) or lost the connection (false). */
    public void onConnection(boolean home) {
        if (!HOME.equals(state)) {
            if (wanted() && home) {      // (a): also after a refusal (NO_WIFI): Wi-Fi switched on by hand counts
                turnedOnToLook = false;
                goHome("Wi-Fi connected to it");
            }
            return;
        }
        if (home) {
            rescanned = false;
            host.cancel(T_CONNECT);
            if (reenables > 0) host.later(T_CALM, CALM_MS);
            if (!connectedNoted) {
                connectedNoted = true;
                host.log("connected to \"" + config.home + "\"" + watch.linkNote());
            }
            watch.check();
        } else {
            if (connectedNoted) host.log("the connection to \"" + config.home + "\" was lost; looking again in " + (CONNECT_MS / 1000) + " s");
            connectedNoted = false;
            host.later(T_CONNECT, CONNECT_MS);
            watch.linkChanged(false);
        }
    }

    /** Wi-Fi connected to a network that cannot be told to be home or not: neither a connection to home nor a loss. */
    public void onConnectionUnknown() {
        String why = host.unknownWhy();
        if (HOME.equals(state)) noteUnknown("connected to a Wi-Fi " + why + ": taken neither for \"" + config.home + "\" nor for a loss; kept as it is");
        else if (wanted() && !busy()) noteUnknown("connected to a Wi-Fi " + why + ": whether it is \"" + config.home + "\" cannot be told, nothing is held");
    }

    private String lastUnknown = "";

    /** One line per situation: not repeated while it stays the same. */
    private void noteUnknown(String line) {
        if (line.equals(lastUnknown)) return;
        lastUnknown = line;
        host.log(line);
    }

    public void onTimer(String timer) {
        switch (timer) {
            case T_WIFI_ON:
                if (WAITING_WIFI.equals(state)) {
                    host.log("Wi-Fi did not come on in time; Carkit keeps watching: when Wi-Fi connects to \"" + config.home + "\" (by hand or otherwise) it holds it");
                    noWifi();
                }
                break;
            case T_SCAN:
                if (SCANNING.equals(state)) decide(false);
                break;
            case T_REENABLE:
                nextReenableMs = 0;
                if (HOME.equals(state) && !host.wifiEnabled()) {
                    if (host.aaWantsRadio()) {
                        host.log("not switching Wi-Fi on again: the car is out of P and Android Auto has the radio");
                        break;
                    }
                    reenables++;
                    boolean ok = host.setWifiEnabled(true);
                    host.log("Wi-Fi switched on again (" + reenables + " in a row)" + (ok ? "; asked to reconnect to \"" + config.home + "\"" : ": REFUSED by the system"));
                    if (ok) {
                        host.reconnect();
                        host.later(T_CONNECT, CONNECT_MS);
                        // Should Android never report it on, it is tried again after the next wait.
                        nextReenableMs = reenableDelay(reenables);
                        host.later(T_REENABLE, nextReenableMs);
                    } else if (refused("switching it on again")) {
                        state = WAITING_WIFI;       // the projection service was asked: Wi-Fi should come on
                        host.later(T_WIFI_ON, PROJECTION_WAIT_MS);
                    } else {
                        noWifi();                   // "cannot switch Wi-Fi on": watching, and trying again every 5 min
                    }
                }
                break;
            case T_RETRY:
                if (!NO_WIFI.equals(state) || !retryWanted()) break;
                if (host.wifiEnabled()) { onWifiState(true); break; }
                if (host.aaWantsRadio()) { host.later(T_RETRY, RETRY_MS); break; }
                boolean on = host.setWifiEnabled(true);
                host.log("trying again to switch Wi-Fi on (plugged in, \"" + config.home + "\" was seen during this plug-in)"
                        + (on ? ": switched on" : ": REFUSED by the system again (" + refusedReason + "); next try in " + duration(RETRY_MS)));
                if (on) {
                    host.reconnect();
                    state = WAITING_WIFI;
                    host.later(T_WIFI_ON, WIFI_ON_WAIT_MS);
                } else {
                    host.later(T_RETRY, RETRY_MS);
                }
                break;
            case T_CALM:
                if (HOME.equals(state) && host.connectedHome() && reenables > 0) {
                    host.log("connected to \"" + config.home + "\" for " + (CALM_MS / 60_000) + " min without a switch-off: the count of switch-ons starts again (it was " + reenables + ")");
                    reenables = 0;
                }
                break;
            case T_CONNECT:
                if (!HOME.equals(state)) break;
                if (host.connectedHome()) break;
                if (!host.wifiEnabled()) break;          // the re-enable takes care of that
                if (host.homeUnknown()) {
                    noteUnknown("connected, but whether it is \"" + config.home + "\" cannot be told: Wi-Fi is kept on as it is (nothing let go, not switched off and on)");
                    break;
                }
                if (!(config.on && plugged) && !rescanned) {
                    // Held only by "even when not plugged in": is home still around, or did the car drive away?
                    rescanned = true;
                    host.log("not connected to \"" + config.home + "\" for " + (CONNECT_MS / 1000) + " s: looking whether it is still around");
                    scan();
                    break;
                }
                if (watch.actedWithin(CONNECT_MS)) {
                    // the stuck-connection watch is repairing this very connection: no second off-and-on on top of it
                    host.later(T_CONNECT, CONNECT_MS);
                    break;
                }
                if (!toggled) {
                    toggled = true;
                    toggling = true;
                    host.log("not connected to \"" + config.home + "\" " + (CONNECT_MS / 1000) + " s after it was seen: switching Wi-Fi off and on once (the last resort)");
                    boolean ok = host.setWifiEnabled(false);
                    if (!ok) {
                        toggling = false;
                        host.log("switching Wi-Fi off was REFUSED by the system: left as it is");
                        break;
                    }
                    host.later(T_TOGGLE_ON, TOGGLE_OFF_MS);
                } else {
                    host.log("still not connected to \"" + config.home + "\"; Wi-Fi was already switched off and on once during this plug-in, so it is left as it is");
                }
                break;
            case T_TOGGLE_ON:
                toggling = false;
                if (!HOME.equals(state)) break;
                boolean ok = host.setWifiEnabled(true);
                host.log("Wi-Fi switched on again after the off and on" + (ok ? "" : ": REFUSED by the system"));
                host.later(T_CONNECT, CONNECT_MS);
                break;
            default:
                watch.onTimer(timer);       // the stuck-connection watch's own timers
                break;
        }
    }

    public Status status() {
        Status s = new Status();
        s.on = config.on;
        s.always = config.always;
        s.plugged = plugged;
        s.holding = holding;
        s.toggled = toggled;
        s.state = state;
        s.home = config.home;
        s.connected = host.connectedSsid();
        s.reenables = reenables;
        s.nextReenableMs = nextReenableMs;
        s.askedProjection = askedProjection;
        s.softAp = host.softAp();
        s.refusedReason = refusedReason;
        s.stuck = watch.status();
        s.repairStuck = config.repairStuck;
        if (!config.repairStuck) s.stuck.state = StuckWatch.SWITCHED_OFF;
        return s;
    }

    // ------------------------------------------------------------------ the rules

    private void look(String why, boolean mayTurnOn) {
        turnedOnToLook = toggled = toggling = connectedNoted = rescanned = homeSeen = false;
        reenables = 0;
        nextReenableMs = 0;
        host.cancel(T_RETRY);
        if (plugged || !config.on) askedProjection = 0;
        refusedReason = "";
        if (!wanted()) {
            state = config.on || config.always ? UNPLUGGED : OFF;
            return;
        }
        if (config.home.trim().isEmpty()) {
            host.log(why + ": no home network name is set, nothing done");
            state = AWAY;
            return;
        }
        if (host.connectedHome()) {
            goHome(why + " and already connected to it");
            return;
        }
        if (host.homeUnknown()) {
            state = UNKNOWN;
            noteUnknown(why + ": connected to a Wi-Fi that cannot be told to be \"" + config.home + "\" or not (" + host.unknownWhy()
                    + (host.unknownWhy().contains("hidden") ? ": background location?" : "") + "): nothing is held and nothing switched");
            return;
        }
        if (host.wifiEnabled()) {
            host.log(why + ": looking for \"" + config.home + "\"");
            scan();
            return;
        }
        if (!mayTurnOn) {
            host.log(why + ": Wi-Fi is off; not switched on just for this look");
            state = AWAY;
            return;
        }
        host.log(why + ": Wi-Fi is off, switching it on to look for \"" + config.home + "\"");
        if (!host.setWifiEnabled(true)) {
            if (refused(why)) {
                state = WAITING_WIFI;
                host.later(T_WIFI_ON, PROJECTION_WAIT_MS);
                return;
            }
            noWifi();
            return;
        }
        turnedOnToLook = true;
        state = WAITING_WIFI;
        host.later(T_WIFI_ON, WIFI_ON_WAIT_MS);
    }

    /**
     * setWifiEnabled(true) was refused. With Android Auto's hotspot on the radio, the car's projection service is asked
     * to switch to Wi-Fi (b). Either way the rule keeps watching (a). True when the projection service was asked.
     */
    private boolean refused(String why) {
        boolean ap = host.softAp();
        refusedReason = ap ? "Android Auto's hotspot has the radio" : "the system refused";
        if (ap && askedProjection < MAX_PROJECTION && host.askProjectionForWifi("Wi-Fi at home: " + why)) {
            askedProjection++;
            host.log("Android REFUSED to switch Wi-Fi on: Android Auto's hotspot has the radio (Android 11 lets only the system switch Wi-Fi on then). "
                    + "Asked the car's projection service to switch the radio to Wi-Fi (" + askedProjection + " of at most " + MAX_PROJECTION + " during this plug-in)");
            return true;
        }
        host.log("Carkit may NOT switch Wi-Fi on (" + refusedReason + (ap && askedProjection >= MAX_PROJECTION ? "; the projection service was asked " + askedProjection + " times already" : "")
                + "). Carkit keeps watching: when Wi-Fi connects to \"" + config.home + "\" (by hand or otherwise) while wanted, it holds it");
        return false;
    }

    private void scan() {
        state = SCANNING;
        boolean started = host.startScan();
        if (!started) host.log("the system did not start a new scan (it limits how often apps may scan): the last results are used");
        host.later(T_SCAN, started ? SCAN_WAIT_MS : 1_000);
    }

    private void decide(boolean fresh) {
        if (host.seen(config.home) || host.connectedHome()) {
            goHome("\"" + config.home + "\" is in the " + (fresh ? "scan" : "last scan results"));
            return;
        }
        if (holding && host.homeUnknown()) {
            state = HOME;
            noteUnknown("\"" + config.home + "\" is not in the scan results, but Wi-Fi is connected to a network that cannot be told to be home or not: kept as it is");
            return;
        }
        state = AWAY;
        if (holding) {
            stopAll("\"" + config.home + "\" is no longer seen (the car has left home?)");
            state = AWAY;
            return;
        }
        int n = host.scanCount();
        host.log("\"" + config.home + "\" was not seen (" + n + " network" + (n == 1 ? "" : "s") + " in the " + (fresh ? "scan" : "last results")
                + (n == 0 ? "; no networks at all can also mean that location is off or Carkit may not read scan results" : "") + "): nothing done");
        if (turnedOnToLook) {
            boolean ok = host.setWifiEnabled(false);
            host.log("Wi-Fi switched off again, as it was before the plug-in" + (ok ? "" : ": REFUSED by the system"));
        }
    }

    /**
     * 0.6.4: Wi-Fi could not be switched on. Carkit keeps watching for it to come on (a); and when home was seen during
     * this plug-in and it is still wanted with the plug, it tries again every RETRY_MS instead of giving up.
     */
    private void noWifi() {
        state = NO_WIFI;
        if (retryWanted()) {
            host.log("trying again to switch Wi-Fi on in " + duration(RETRY_MS) + ", and every " + duration(RETRY_MS) + " after that while plugged in at home");
            host.later(T_RETRY, RETRY_MS);
        }
    }

    /** A refused switch-on is tried again only after home was seen, and only while plugged in with the first switch on. */
    private boolean retryWanted() { return homeSeen && config.on && plugged; }

    private void goHome(String why) {
        state = HOME;
        homeSeen = true;
        host.cancel(T_RETRY);
        lastUnknown = "";
        if (!holding) {
            holding = true;
            host.hold(true, plugged);
        }
        if (config.repairStuck) watch.start(config.home);
        host.log("home: " + why + ". Wi-Fi is kept on " + (plugged ? "until the car is unplugged (Wi-Fi lock and partial wake lock taken)"
                : "while home is around (Wi-Fi lock taken; no wake lock without the plug: the car may power the head unit off about 4 min after the driver leaves)"));
        if (host.connectedHome()) {
            connectedNoted = true;
            host.log("connected to \"" + config.home + "\"" + watch.linkNote());
        } else {
            host.reconnect();
            host.later(T_CONNECT, CONNECT_MS);
        }
    }

    private void stopAll(String why) {
        watch.stop(true, why == null ? "Wi-Fi at home was started again" : why);
        for (String t : new String[] { T_WIFI_ON, T_SCAN, T_CONNECT, T_REENABLE, T_TOGGLE_ON, T_CALM, T_RETRY }) host.cancel(t);
        toggling = false;
        homeSeen = false;
        nextReenableMs = 0;
        if (holding) {
            holding = false;
            host.hold(false, false);
            if (why != null) host.log(why + ": Wi-Fi lock and wake lock let go (Wi-Fi itself is left as it is)");
        } else if (why != null && "unplugged".equals(why) && config.on) {
            host.log("unplugged");
        }
    }


    public static boolean same(String a, String b) { return norm(a).equals(norm(b)); }

    /** Android writes a network's name in quotes in some places: compared without them and without outer spaces. */
    public static String norm(String ssid) {
        if (ssid == null) return "";
        String s = ssid.trim();
        if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) s = s.substring(1, s.length() - 1);
        return s;
    }
}

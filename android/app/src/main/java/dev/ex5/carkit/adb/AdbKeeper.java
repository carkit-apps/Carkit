package dev.ex5.carkit.adb;

import dev.ex5.carkit.wifi.HomeCheck;
import dev.ex5.carkit.wifi.WifiRules;

/**
 * The rules of "Keep ADB open", with no Android in them (AdbKeepModule is the Android side).
 *
 * What it is for: after a restart of the test head unit, Android's "ADB enabled" setting (Settings.Global
 * adb_enabled) reads 0 and ADB's service is stopped, so the laptop cannot reach the car until the USB stick has opened
 * it again. On Android 11 the system itself starts ADB's service when adb_enabled becomes 1 (its AdbService does
 * "ctl.start adbd"), and stops it when it becomes 0; the service opens the network port written in
 * persist.adb.tcp.port (5566 on the car). Seen on the car: adb_enabled = 1 from the shell brought
 * 5566 back.
 *
 * Who turns it off: ecarx.business.service (EcarXUsbControlService, log tag
 * ECARXCarDidControlAdb). At every boot its initSystemAdbStatus() writes adb_enabled = 0 (and adb_wifi_enabled = 0),
 * and at every usage-mode change (PA_Power_Res; e.g. 2 to 1 when the driver leaves) dealWithDidControlAdb() writes
 * adb_enabled from a diagnostic mode status that is 1 on this car, which gives 0. Writing 1 back works within seconds.
 * So the keeper waits DELAY_MS after it sees 0 (the ecarx write settles), then writes 1.
 *
 * ADB on this car has no password (ro.adb.secure is empty on its userdebug build: no key is asked for) and listens on
 * every network the head unit is on. So whoever shares a network with the car can control the head unit. Hence three
 * modes:
 *
 *   - ALWAYS: keeps adb_enabled at 1. Never writes 0;
 *   - HOME_ONLY (the default): keeps it at 1 while the head unit is connected to the home Wi-Fi, and sets it to 0
 *     when it joins any other Wi-Fi (a name that can be read) at once, or when Wi-Fi has really been gone
 *     (ConnectivityManager has no Wi-Fi network) for GRACE_MS. Back home: 1 again. "Home" is HomeCheck's: the name of
 *     "Wi-Fi at home" and a password (WPA2/WPA3 or enterprise; not open, not OWE). A network with the home name and
 *     no password counts as another network. Connected to a Wi-Fi whose name Android hides from Carkit (no background
 *     location; seen on the car, when 0.3.0 closed ADB at home because of it), or whose protection is
 *     not known yet, is UNKNOWN: ADB is left exactly as it is, never closed and never opened, the log says so once and
 *     the card warns;
 *   - OFF: does nothing at all, never touches the setting;
 *   - REQUEST ("ADB on request", 0.5.0): keeps adb_enabled at 0, except during a window
 *     opened by an authenticated request from the laptop (AdbRequest, port 29090), during which it keeps it at 1 as
 *     ALWAYS does (the car's own resets are undone, with the same cap). When the window ends it writes 0. Opening and
 *     closing the window are not counted against the cap; the car's resets during the window are.
 *
 * In every mode:
 *   - it writes adb_enabled and nothing else: never adb_wifi_enabled, never a system property, never the car's USB
 *     socket mode (VHAL 0x21407628 = 557872680, 0 = ADB cable, 1 = USB sticks; EVCam records to a stick; only the
 *     separate "Dealer visit" switch touches that);
 *   - it acts when the setting changes (Android tells the app), when the network changes (Android tells the app),
 *     when the screen goes on or off, once when the app starts, and every PERIODIC_MS in case Android's notice did not
 *     come (on the car adb_enabled went from 1 to 0 with no restart, about when the screen went off).
 *     Every time it finds the setting reset it writes a RESET line with the time, how long after Carkit set it, and
 *     the screen, to learn when the car does it;
 *   - it waits DELAY_MS before a write, and does nothing if the setting is as wanted by then;
 *   - it does not fight the car without end: undoing someone else's change counts, and after MAX_PER_START of those
 *     in a row, each within FIGHT_MS of the one before, it stops and says so, until the next start or until the mode
 *     is changed. A reset that comes later than that (the car at the end of a drive) starts the count anew. The
 *     writes that follow a change of network (leaving home, coming back) do not count;
 *   - after switching ADB on it looks whether something answers on ADB's network port, and writes down what it found.
 */
public final class AdbKeeper {
    /** After a 0 is seen: lets the car's own write (ecarx.business.service) settle before 1 is written. */
    public static final long DELAY_MS = 2_000;
    public static final long CHECK_MS = 5_000;
    public static final long CHECK_AGAIN_MS = 20_000;
    /** Not on the home Wi-Fi for this long (and not on another one): away. */
    public static final long GRACE_MS = 60_000;
    public static final int MAX_PER_START = 10;
    /** Changes back further apart than this are not a fight: the count starts anew. */
    public static final long FIGHT_MS = 10 * 60_000;
    /** How often it looks at the setting without being told (Android's notice may not come, e.g. around sleep). */
    public static final long PERIODIC_MS = 5 * 60_000;
    /** The port looked at when neither service.adb.tcp.port nor persist.adb.tcp.port names one. */
    public static final int PORT_DEFAULT = 5566;
    /** adb_enabled could not be read, or is not set at all. */
    public static final int NOT_SET = -1;

    public static final String ALWAYS = "always", HOME_ONLY = "home", MODE_OFF = "off", REQUEST = "request";

    public static final String T_ASSERT = "assert", T_CHECK = "check", T_CHECK_AGAIN = "check-again", T_LEAVE = "leave", T_PERIODIC = "periodic",
            T_WINDOW = "window";

    public static final String OFF = "off", NO_PERMISSION = "no-permission", ON = "on", CLOSED = "closed", PENDING = "pending",
            LEAVING = "leaving", REFUSED = "refused", GAVE_UP = "gave-up", LEFT_UNKNOWN = "unknown",
            /** REQUEST, no window: ADB is left as someone else set it (the USB stick, the rescue). */
            OUTSIDE = "outside-window",
            /** 0.6.6: Carkit itself uses adbd for a moment (the Android Auto patch): nothing is corrected meanwhile. */
            BORROWED = "borrowed";

    /**
     * Where the head unit is, for HOME_ONLY. NOT_KNOWN: Wi-Fi is gone (or not there yet), the grace runs; UNKNOWN: on a
     * Wi-Fi whose name (or protection) cannot be read, ADB is left as it is.
     */
    public static final String AT_HOME = "home", AWAY = "away", NOT_KNOWN = "leaving", UNKNOWN = "unknown", NOT_USED = "-";

    /** What the rules need from the device. */
    public interface Host {
        long wall();
        /** Milliseconds since the head unit started, counting sleep. */
        long elapsed();
        /** A number that is different after every start of the head unit. */
        long bootId();
        /** May the app change adb_enabled (WRITE_SECURE_SETTINGS given)? */
        boolean permission();
        /** adb_enabled as it reads now: 1, 0, another number, or NOT_SET. */
        int adbEnabled();
        /** Writes adb_enabled = value (1 or 0). True when the system accepted the call (which is not proof that it took it). */
        boolean putAdbEnabled(int value);
        /** The Wi-Fi the head unit is connected to: its name, access point and protection, as far as they can be read. */
        HomeCheck.Network wifi();
        /** Asks for a Wi-Fi scan, whose results tell the connected access point's protection; onNetworkChanged follows. */
        void scan();
        /** The network port ADB's service opens when it starts, as it chooses it; 0 when none is configured. */
        int port();
        /** Does something accept a connection on 127.0.0.1:port? */
        boolean listening(int port);
        /** The system properties around ADB that the app can read, for the log. */
        String facts();
        /** Calls onTimer(timer) after delayMs; an earlier request of the same name is replaced. */
        void later(String timer, long delayMs);
        void cancel(String timer);
        void log(String line);
        void save(Saved saved);
    }

    public static final class Config {
        public String mode = HOME_ONLY;
        /** What home is (shared with "Wi-Fi at home"): the name, with a password. */
        public HomeCheck.Rules home = new HomeCheck.Rules();
        public int maxPerStart = MAX_PER_START;
        /** REQUEST: the window's end (epoch ms), 0 = closed. */
        public long windowUntil;

        public boolean on() { return !MODE_OFF.equals(mode); }
    }

    /** What is remembered when the app is ended and started again. */
    public static final class Saved {
        public long bootId = -1;
        /** Times Carkit undid someone else's change since the head unit started. */
        public int total;
        /** When it last wrote, in milliseconds since the head unit started (to tell a new start). */
        public long lastElapsed;
        public boolean gaveUp;
        /** Clock time of the last write, kept across starts (0 = never). */
        public long lastAt;
    }

    public static final class Status {
        public boolean on = true, permission, gaveUp;
        public String mode = HOME_ONLY, home = "", where = NOT_USED;
        /** The Wi-Fi network as last looked at: null = none, "" = its name cannot be read. */
        public String network;
        /** The home check as last made (HOME_ONLY), for the card. */
        public String check = "";
        public String state = PENDING;
        public int adbEnabled = NOT_SET;
        /** The configured port (0 = none) and the one looked at. */
        public int port, checkedPort;
        /** 1 = answers, 0 = does not, -1 = not looked yet. */
        public int listening = -1;
        public long listeningAt;
        public int sinceStart, maxPerStart;
        public long lastAt;
        /** REQUEST: the window's end, 0 = closed (also 0 when it has passed). */
        public long windowUntil;
    }

    private static final int P_NOT_LOOKED = 0, P_HOME = 1, P_OTHER = 2, P_NONE = 3, P_UNKNOWN = 4, P_CHANGED = 5;

    private final Host host;
    private final Saved saved;
    private Config config;
    private String state = PENDING;
    private boolean pending;
    private int pendingWant = NOT_SET;
    private String lastNote = "";
    private int listening = -1, port, checkedPort;
    private long listeningAt;
    private int lastSeen = Integer.MIN_VALUE;
    /** -1 = not known, 0 = off, 1 = on; and since when (clock time). */
    private int screen = -1;
    private long screenAt;
    /** Clock time at which Carkit last wrote 1 (0 = not in this run of the app). */
    private long lastOneAt;
    // HOME_ONLY: where the head unit is
    private int place = P_NOT_LOOKED;
    private String network;
    private String lastCheck = "";
    private boolean away, leaving;
    /** The next write follows a change of network: it does not count against MAX_PER_START. */
    private boolean transition;
    /** 0.6.6: adbd is lent to another part of Carkit (AdbKeepModule.borrowAdb): no corrections, no RESET lines. */
    private boolean borrowed;

    public AdbKeeper(Host host, Config config, Saved saved) {
        this.host = host;
        this.config = config;
        this.saved = saved;
    }

    public void start() {
        long boot = host.bootId(), now = host.elapsed();
        boolean fresh = saved.bootId != boot || saved.lastElapsed > now;   // the second: a count from an earlier start
        if (fresh) {
            saved.bootId = boot;
            saved.total = 0;
            saved.lastElapsed = 0;
            saved.gaveUp = false;
            host.save(saved);
        }
        look();
        lastSeen = host.adbEnabled();
        network = host.wifi().ssid;
        host.log("started: " + modeText(config)
                + (fresh ? ", first start of the app since the head unit started"
                         : ", the app was started again; switched back " + times(saved.total) + " since the head unit started"
                           + (saved.gaveUp ? ", and stopped doing so" : ""))
                + "; adb_enabled=" + text(lastSeen) + ", " + portText() + "; may change it: " + (host.permission() ? "yes" : "no")
                + "; Wi-Fi: " + networkText(network) + "; " + host.facts());
        updatePlace();
        planWindow();
        // a window that ended while the app was not running is closed now; otherwise ADB is left as it is
        closeOwed = REQUEST.equals(config.mode) && config.windowUntil != 0 && !windowOpen();
        evaluate("when the app started");
        host.later(T_PERIODIC, PERIODIC_MS);
    }

    /** Android says adb_enabled was written (by anyone, this app included). */
    public void onSettingChanged() {
        changed("Android's notice", "something changed it");
    }

    /** The screen went on or off (the car going to sleep or waking). */
    public void onScreen(boolean on) {
        int s = on ? 1 : 0;
        if (s == screen) return;
        boolean first = screen == -1;
        screen = s;
        screenAt = host.wall();
        if (!first) host.log("screen " + (on ? "on" : "off") + "; adb_enabled=" + text(host.adbEnabled()));
        lookAgain(on ? "the screen coming on" : "the screen going off", on ? "the screen came on" : "the screen went off");
    }

    /**
     * A look without a notice from Android (the screen, the periodic timer): acts only when the setting or the place
     * is not what was last seen, so that a write the system refused is not tried again and again.
     */
    private void lookAgain(String by, String why) {
        int placeWas = place;
        boolean awayWas = away;
        if (HOME_ONLY.equals(config.mode)) updatePlace();
        if (host.adbEnabled() != lastSeen || place != placeWas || away != awayWas) changed(by, why);
    }

    /** Looks whether adb_enabled is not what it last read, and acts on it. */
    private void changed(String by, String why) {
        int v = host.adbEnabled();
        if (v != lastSeen) {
            int was = lastSeen;
            lastSeen = v;
            host.log("adb_enabled changed to " + text(v) + "; " + host.facts());
            if (was == 1 && v != 1 && config.on() && !borrowed) host.log(resetText(v, by));
        }
        evaluate(why);
    }

    private String resetText(int v, String by) {
        long now = host.wall();
        StringBuilder b = new StringBuilder("RESET at ").append(clock(now)).append(": adb_enabled went from 1 to ").append(text(v))
                .append(" (noticed by ").append(by).append(")");
        if (lastOneAt > 0) b.append("; Carkit had set it to 1 at ").append(clock(lastOneAt)).append(", ").append(minutes(now - lastOneAt)).append(" before");
        b.append("; screen ").append(screen == -1 ? "state not known" : (screen == 1 ? "on" : "off") + " since " + clock(screenAt)
                + " (" + minutes(now - screenAt) + ")");
        b.append("; the head unit has been up ").append(minutes(host.elapsed())).append(" (no restart in between)");
        return b.toString();
    }

    /** Android says a Wi-Fi network came, went or changed. */
    public void onNetworkChanged() {
        if (!HOME_ONLY.equals(config.mode)) return;
        updatePlace();
        evaluate("the network changed");
    }

    public void setConfig(Config c) {
        Config was = config;
        config = c;
        boolean modeChanged = !was.mode.equals(c.mode), homeChanged = !sameHome(was.home, c.home);
        boolean windowChanged = was.windowUntil != c.windowUntil;
        if (!modeChanged && !homeChanged && was.maxPerStart == c.maxPerStart && !windowChanged) return;
        if (REQUEST.equals(c.mode) && (windowChanged || modeChanged)) closeOwed = !windowOpen();   // closed once; after that left alone
        if (windowChanged && !modeChanged && REQUEST.equals(c.mode)) {
            transition = true;          // opening or closing the window is not a fight with anyone
            host.log(windowOpen() ? "ADB window open until " + clock(c.windowUntil) + ": ADB is kept open until then" : "ADB window closed: ADB is closed");
        }
        planWindow();
        if (modeChanged) {
            host.cancel(T_ASSERT);
            host.cancel(T_LEAVE);
            pending = false;
            lastNote = "";
            saved.gaveUp = false;
            saved.total = 0;
            host.save(saved);
            place = P_NOT_LOOKED;
            away = false;
            leaving = false;
            transition = false;
            if (!c.on()) {
                host.cancel(T_CHECK);
                host.cancel(T_CHECK_AGAIN);
                host.log("mode: off. adb_enabled is left as the car sets it (it reads " + text(host.adbEnabled()) + " now)");
            } else {
                host.log("mode: " + modeText(c));
            }
        } else if (homeChanged) {
            host.log("home Wi-Fi: \"" + WifiRules.norm(c.home.home) + "\" with a password"
                    + (c.home.allowOpenForTest ? " (test: open networks allowed)" : "") + (HOME_ONLY.equals(c.mode) ? "" : " (used only in the mode \"only on the home Wi-Fi\")"));
        }
        if (HOME_ONLY.equals(c.mode)) {
            if (homeChanged && !modeChanged && place != P_NOT_LOOKED) place = P_CHANGED;   // looked at anew, and logged
            updatePlace();
        }
        evaluate("the settings were changed");
    }

    /**
     * Looks again without waiting for a change: the permission may have been given meanwhile, and the screen wants
     * to know whether the port answers. Written to the log only when asked for.
     */
    public void recheck(boolean log) {
        look();
        if (log) {
            host.log("looked: " + modeText(config) + "; adb_enabled=" + text(host.adbEnabled()) + ", " + portText()
                    + ", may change it: " + (host.permission() ? "yes" : "no") + "; Wi-Fi: " + HomeCheck.check(config.home, host.wifi()).text + "; " + host.facts());
        }
        if (HOME_ONLY.equals(config.mode)) updatePlace();
        evaluate("looked again");
    }

    public void onTimer(String timer) {
        if (T_ASSERT.equals(timer)) apply();
        else if (T_CHECK.equals(timer)) afterwards(false);
        else if (T_CHECK_AGAIN.equals(timer)) afterwards(true);
        else if (T_LEAVE.equals(timer)) graceOver();
        else if (T_WINDOW.equals(timer)) {
            if (!REQUEST.equals(config.mode)) return;
            if (windowOpen()) { planWindow(); return; }
            transition = true;
            closeOwed = true;
            host.log("the ADB window ended (" + clock(config.windowUntil) + "): ADB is closed until the next request");
            evaluate("the ADB window ended");
        }
        else if (T_PERIODIC.equals(timer)) {
            host.later(T_PERIODIC, PERIODIC_MS);
            lookAgain("the periodic check: Android had not told", "the periodic check");
        }
    }

    public Status status() {
        Status s = new Status();
        s.on = config.on();
        s.mode = config.mode;
        s.home = WifiRules.norm(config.home.home);
        s.where = !HOME_ONLY.equals(config.mode) ? NOT_USED : away ? AWAY : place == P_HOME ? AT_HOME : place == P_UNKNOWN ? UNKNOWN : NOT_KNOWN;
        s.network = network;
        s.check = HOME_ONLY.equals(config.mode) ? lastCheck : "";
        s.permission = host.permission();
        s.gaveUp = saved.gaveUp;
        s.state = state;
        s.adbEnabled = host.adbEnabled();
        s.port = port;
        s.checkedPort = checkedPort;
        s.listening = listening;
        s.listeningAt = listeningAt;
        s.sinceStart = saved.total;
        s.maxPerStart = config.maxPerStart;
        s.lastAt = saved.lastAt;
        s.windowUntil = windowOpen() ? config.windowUntil : 0;
        return s;
    }

    // ------------------------------------------------------------------ where the head unit is (HOME_ONLY)

    private void updatePlace() {
        if (!HOME_ONLY.equals(config.mode)) return;
        HomeCheck.Network n = host.wifi();
        network = n.ssid;
        HomeCheck.Result r = HomeCheck.check(config.home, n);
        int before = place;
        int p;
        switch (r.verdict) {
            case HomeCheck.HOME: p = P_HOME; break;
            case HomeCheck.NOT_CONNECTED: p = P_NONE; break;
            case HomeCheck.NAME_UNREADABLE: case HomeCheck.SECURITY_UNKNOWN: p = P_UNKNOWN; break;
            default: p = P_OTHER; break;
        }
        // 0.10.0: no home Wi-Fi written in yet (a new install): neither home nor away can be told, so nobody's ADB is closed
        if (WifiRules.norm(config.home.home).isEmpty()) {
            p = P_UNKNOWN;
            r.verdict = HomeCheck.OTHER;
            r.text = "no home Wi-Fi is set on the Home Wi-Fi page";
        }
        place = p;
        if (r.verdict == HomeCheck.SECURITY_UNKNOWN && !r.text.equals(lastCheck)) host.scan();
        boolean newText = !r.text.equals(lastCheck);
        lastCheck = r.text;
        String home = "\"" + WifiRules.norm(config.home.home) + "\"";
        if (p == P_HOME) {
            host.cancel(T_LEAVE);
            leaving = false;
            if (away) {
                away = false;
                transition = true;
                host.log("on the home Wi-Fi " + home + " again (" + r.text + "): ADB may be open");
            } else if (before != P_HOME) {
                host.log("on the home Wi-Fi " + home + " (" + r.text + "): ADB may be open");
            }
        } else if (p == P_OTHER) {
            host.cancel(T_LEAVE);
            leaving = false;
            if (!away || before != P_OTHER || newText) {
                if (!away) transition = true;
                away = true;
                host.log(r.text + ": ADB is closed (it has no password on this car: anyone on that network could use it)");
            }
        } else if (p == P_UNKNOWN) {
            // Connected, but whether it is home cannot be told: neither home nor away. Wi-Fi is not gone, so no grace
            // runs; and an earlier "away" no longer holds either (it is not known where the head unit is now).
            host.cancel(T_LEAVE);
            leaving = false;
            away = false;
            transition = false;
            if (before != P_UNKNOWN || newText) {
                host.log(r.text + ": whether this is the home Wi-Fi " + home + " cannot be told, so ADB is left exactly as it is (adb_enabled="
                        + text(host.adbEnabled()) + "); it is not closed for this"
                        + (r.verdict == HomeCheck.NAME_UNREADABLE ? ". Give Carkit background location once over ADB (pm grant --user 10 dev.ex5.carkit android.permission.ACCESS_BACKGROUND_LOCATION)" : ""));
            }
        } else if (!away && !leaving) {
            leaving = true;
            host.later(T_LEAVE, GRACE_MS);
            host.log(r.text + ": if the head unit is not on the home Wi-Fi " + home + " within " + (GRACE_MS / 1000) + " s, ADB is closed");
        }
    }

    private void graceOver() {
        leaving = false;
        if (!HOME_ONLY.equals(config.mode)) return;
        updatePlace();
        if (place == P_HOME || place == P_UNKNOWN || away) return;
        away = true;
        transition = true;
        host.log("not on the home Wi-Fi \"" + WifiRules.norm(config.home.home) + "\" for " + (GRACE_MS / 1000) + " s (" + networkText(network)
                + "): ADB is closed (it has no password on this car)");
        evaluate("away from the home Wi-Fi");
    }

    /** 1 or 0 as wanted now, or NOT_SET: leave it as it is. */
    /** REQUEST: a window ended or was closed, and adb_enabled has not read 0 since: it is switched off once. */
    private boolean closeOwed;

    private int wanted() {
        if (!config.on()) return NOT_SET;
        if (ALWAYS.equals(config.mode)) return 1;
        if (REQUEST.equals(config.mode)) return windowOpen() ? 1 : closeOwed ? 0 : NOT_SET;
        if (away) return 0;
        if (place == P_HOME) return 1;
        return NOT_SET;
    }

    /** REQUEST: is a window open now? */
    public boolean windowOpen() { return REQUEST.equals(config.mode) && config.windowUntil > host.wall(); }

    private void planWindow() {
        if (windowOpen()) host.later(T_WINDOW, Math.max(1_000, config.windowUntil - host.wall() + 500));
        else host.cancel(T_WINDOW);
    }

    // ------------------------------------------------------------------ the rules

    /**
     * 0.6.6: adbd is lent to another part of Carkit for a moment (on), or given back (off). While lent nothing is
     * corrected and no write is pending; given back, the setting is looked at again as after any change.
     */
    public void setBorrowed(boolean on, String why) {
        if (on == borrowed) return;
        borrowed = on;
        if (on) {
            if (pending) { host.cancel(T_ASSERT); pending = false; }
            state = BORROWED;
            lastNote = "";
        } else {
            lastSeen = host.adbEnabled();
            evaluate(why);
        }
    }

    public boolean borrowed() { return borrowed; }

    /** 0.6.6: what the rules want adb_enabled to be now: 1, 0, or NOT_SET (left as it is). */
    public int wantedNow() { return wanted(); }

    private void evaluate(String why) {
        int v = host.adbEnabled();
        if (borrowed) {
            state = BORROWED;
            note(BORROWED + v, "adb_enabled is " + text(v) + " (" + why + "); Carkit itself is using adbd for a moment (the Android Auto patch or Car appearance): left as it is");
            return;
        }
        if (!config.on()) {
            state = OFF;
            note(OFF + v, "adb_enabled is " + text(v) + " (" + why + "); the mode is off, so it is left as it is");
            return;
        }
        int want = wanted();
        if (want == NOT_SET && REQUEST.equals(config.mode)) {
            if (pending) { host.cancel(T_ASSERT); pending = false; }
            state = v == 1 ? OUTSIDE : CLOSED;
            if (v == 1) note(OUTSIDE + v, "adb_enabled is 1 (" + why + ") with no ADB window: opened by someone else (the USB stick?), left as it is");
            return;
        }
        if (want == NOT_SET) {
            if (pending) { host.cancel(T_ASSERT); pending = false; }
            if (place == P_UNKNOWN) {
                state = LEFT_UNKNOWN;
                note(LEFT_UNKNOWN + v, "adb_enabled is " + text(v) + " (" + why + "); left as it is: on a Wi-Fi that cannot be told to be home or not");
                return;
            }
            state = LEAVING;
            note(LEAVING + v, "adb_enabled is " + text(v) + " (" + why + "); left as it is until it is clear whether the head unit is on the home Wi-Fi");
            return;
        }
        if (v == want) {
            if (want == 0) closeOwed = false;
            if (pending) {
                host.cancel(T_ASSERT);
                pending = false;
                host.log("adb_enabled is " + want + " again (" + why + "): nothing to do");
            }
            transition = false;
            state = want == 1 ? ON : CLOSED;
            lastNote = "";
            return;
        }
        if (!host.permission()) {
            state = NO_PERMISSION;
            note(NO_PERMISSION + v + want, "adb_enabled is " + text(v) + " (" + why + ") and Carkit may not change it: the permission WRITE_SECURE_SETTINGS has not been given "
                    + "(once, over ADB: pm grant --user 10 dev.ex5.carkit android.permission.WRITE_SECURE_SETTINGS)");
            return;
        }
        if (saved.gaveUp) {
            state = GAVE_UP;
            note(GAVE_UP + v, "adb_enabled is " + text(v) + " (" + why + "); left alone: Carkit has stopped changing it for this start of the head unit");
            return;
        }
        if (!pending || pendingWant != want) {
            pending = true;
            pendingWant = want;
            state = PENDING;
            lastNote = "";
            host.later(T_ASSERT, DELAY_MS);
            host.log("adb_enabled is " + text(v) + " (" + why + "): " + (want == 1 ? "switching it back on" : REQUEST.equals(config.mode) ? "switching it off (no ADB window open)" : "switching it off (away from the home Wi-Fi)")
                    + " in " + (DELAY_MS / 1000) + " s");
        }
    }

    private void apply() {
        pending = false;
        if (!config.on() || borrowed) return;
        int want = wanted();
        if (want == NOT_SET) { evaluate("looked again"); return; }
        int v = host.adbEnabled();
        if (v == want) {
            if (want == 0) closeOwed = false;
            state = want == 1 ? ON : CLOSED;
            transition = false;
            host.log("adb_enabled went to " + want + " without Carkit: nothing done");
            return;
        }
        if (!host.permission() || saved.gaveUp) {
            evaluate("looked again");
            return;
        }
        boolean counted = !transition;
        if (counted && saved.total > 0 && host.elapsed() - saved.lastElapsed > FIGHT_MS) {
            host.log("Carkit last changed it " + minutes(host.elapsed() - saved.lastElapsed) + " ago: not a fight, the count starts again");
            saved.total = 0;
        }
        if (counted && saved.total >= config.maxPerStart) {
            saved.gaveUp = true;
            host.save(saved);
            state = GAVE_UP;
            host.log("STOPPED: something keeps switching adb_enabled " + (want == 1 ? "off" : REQUEST.equals(config.mode) ? "on outside an ADB window" : "on while away from the home Wi-Fi") + " (Carkit has changed it back "
                    + times(saved.total) + " in a row, each within " + (FIGHT_MS / 60_000) + " min of the one before, and it is " + text(v) + " again). Carkit leaves it that way until the head unit "
                    + "starts again, or until the mode is changed. " + host.facts());
            return;
        }
        boolean accepted = host.putAdbEnabled(want);
        if (!accepted) {
            state = REFUSED;
            host.log("adb_enabled = " + want + " was NOT accepted by the system (it reads " + text(host.adbEnabled()) + "). "
                    + "Either the permission is missing, or this Android user may not change debugging settings. Nothing more is tried until something changes.");
            return;
        }
        transition = false;
        if (counted) saved.total++;
        saved.lastElapsed = host.elapsed();
        saved.lastAt = host.wall();
        host.save(saved);
        int after = host.adbEnabled();
        lastSeen = after;
        String count = counted ? ordinal(saved.total) + " time in a row; at most " + config.maxPerStart : null;
        if (after != want) {
            // Android accepts the call also when a user restriction (no debugging for this Android user) makes it
            // drop the value; or the car switched it back at once. Either way it did not stick.
            state = REFUSED;
            host.log("adb_enabled = " + want + " written" + (count != null ? " (" + count + ")" : "") + ", but it reads " + text(after)
                    + " straight after: the system did not keep it (a restriction on debugging for this Android user?) or something switched it back at once. "
                    + host.facts());
            return;
        }
        String home = "\"" + WifiRules.norm(config.home.home) + "\"";
        if (want == 1) {
            state = ON;
            lastOneAt = host.wall();
            host.log("adb_enabled set to 1 (" + (count != null ? count : REQUEST.equals(config.mode) ? "the ADB window opened; not counted"
                    : "on the home Wi-Fi " + home + " again; not counted") + ")");
            host.cancel(T_CHECK_AGAIN);
            host.later(T_CHECK, CHECK_MS);
        } else {
            state = CLOSED;
            host.cancel(T_CHECK);
            host.cancel(T_CHECK_AGAIN);
            if (REQUEST.equals(config.mode)) {
                host.log("adb_enabled set to 0 (" + (count != null ? "it had been switched on outside an ADB window; " + count : "no ADB window open; not counted")
                        + "). ADB has no password on this car: it stays closed until Carstick asks for a window (port " + AdbRequest.PORT + ")");
            } else {
                host.log("adb_enabled set to 0 (" + (count != null ? "it had been switched on while away from the home Wi-Fi; " + count : "away from the home Wi-Fi " + home + "; not counted")
                        + "). ADB has no password on this car, so it stays closed until the head unit is back on " + home + " (or the mode is \"always\")");
            }
        }
    }

    /** A few seconds after switching it on: did ADB's network port come back? */
    private void afterwards(boolean second) {
        look();
        int v = host.adbEnabled();
        host.log(((second ? CHECK_AGAIN_MS : CHECK_MS) / 1000) + " s after switching it on: adb_enabled=" + text(v) + ", "
                + portText().replace(" does not answer", " does NOT answer") + "; " + host.facts());
        if (listening == 1 || v != 1) return;
        if (!second) {
            host.later(T_CHECK_AGAIN, CHECK_AGAIN_MS - CHECK_MS);
        } else {
            host.log("NO LISTENER: adb_enabled is 1 but nothing answers on port " + checkedPort
                    + (port == 0 ? " (and no port is configured: persist.adb.tcp.port and service.adb.tcp.port are empty or not a number)" : "")
                    + ". On this device the setting alone does not bring ADB's network port back.");
        }
    }

    private void look() {
        port = host.port();
        checkedPort = port > 0 ? port : PORT_DEFAULT;
        listening = host.listening(checkedPort) ? 1 : 0;
        listeningAt = host.wall();
    }

    private String portText() {
        return "127.0.0.1:" + checkedPort + (listening == 1 ? " answers" : " does not answer") + (port == 0 ? " (no port configured, " + PORT_DEFAULT + " looked at)" : "");
    }

    /** One line for a situation that lasts: written once, not again for as long as it stays the same. */
    private void note(String key, String line) {
        if (key.equals(lastNote)) return;
        lastNote = key;
        host.log(line);
    }

    public static String modeText(Config c) {
        return ALWAYS.equals(c.mode) ? "always" : HOME_ONLY.equals(c.mode) ? "only on the home Wi-Fi \"" + WifiRules.norm(c.home.home) + "\""
                : REQUEST.equals(c.mode) ? "on request (closed except in a window Carstick asks for on port " + AdbRequest.PORT + ")" : "off";
    }

    private static boolean sameHome(HomeCheck.Rules a, HomeCheck.Rules b) {
        return WifiRules.same(a.home, b.home) && a.allowOpenForTest == b.allowOpenForTest;
    }

    static String networkText(String n) {
        return n == null ? "not connected" : n.isEmpty() ? "connected, name not readable" : "connected to \"" + WifiRules.norm(n) + "\"";
    }

    static String text(int v) { return v == NOT_SET ? "not set" : String.valueOf(v); }
    private static String clock(long wall) { return new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(new java.util.Date(wall)); }
    private static String minutes(long ms) {
        long m = Math.max(0, ms) / 60_000;
        return m < 1 ? Math.max(0, ms) / 1000 + " s" : m < 120 ? m + " min" : (m / 60) + " h " + (m % 60) + " min";
    }
    private static String times(int n) { return n == 1 ? "once" : n + " times"; }
    private static String ordinal(int n) {
        int t = n % 100, o = n % 10;
        return n + (t >= 11 && t <= 13 ? "th" : o == 1 ? "st" : o == 2 ? "nd" : o == 3 ? "rd" : "th");
    }
}

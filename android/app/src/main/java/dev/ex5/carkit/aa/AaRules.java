package dev.ex5.carkit.aa;

import java.util.Locale;

/**
 * "Android Auto vs the home Wi-Fi", with no Android in it (AaModule is the Android side). Built around the car's own switch, Settings.Global use_for_projection. The car's Wi-Fi is one radio: the projection service makes it a hotspot for
 * wireless Android Auto only when use_for_projection is 1, the screen is bright and it has not started one yet in this
 * power cycle; it checks that when Android Auto's session connects (at start-up) and when the car's usage mode becomes
 * 4 with no hotspot (nothing Carkit can do triggers it). The car's own Wi-Fi switch sets the setting to 0:
 * that left the next start without Android Auto.
 *
 * The setting is the lever:
 *   - "Before the next drive" (the driver leaves: the screen goes off; or a shutdown) it is written for the next start:
 *     0 only when the rule is on and the car is at home (the next start is a home-parked start: no hotspot, the home
 *     Wi-Fi joins); 1 in every other case, so a start away from home always brings Android Auto by itself. It is never
 *     written while the car is parked and on with the screen bright (the next change to usage mode 4 would start the
 *     hotspot and drop the home Wi-Fi and ADB).
 *   - At a start, a 0 that is not a home-parked start (rule off, not at home, where not known) is put back to 1 at once.
 *   - Leaving P, or once away from home: 1 again, and if there is no hotspot, Android Auto's hotspot is asked from the
 *     projection service (startProjection).
 *   - The automatic start (fully automatic, no notification): whenever Android Auto should run (the
 *     rule off, out of P, or away from home), the screen is on, a phone is connected by Bluetooth and there is no
 *     Android Auto hotspot for WATCH_MS, Carkit does what the Android Auto icon in the car's phone panel does:
 *     startProjection on the phone through the projection service, and the OK of the service's "close Wi-Fi?" prompt
 *     (Projection). Up to MAX_TRIES times, WATCH_MS, 2x and 4x apart; it stops as soon as the hotspot is up. This also
 *     covers the dim-screen start (usage mode 3 to 5 without 4) and a start left at
 *     use_for_projection 0. No simulated taps, no Bluetooth or Wi-Fi switching.
 *   - The phone (0.11.4): only one phone is ever called, the wanted one (Host.wantedPhone: the active driver's in Custom
 *     Profiles). Out of P with no phone connected it is called (PhoneDialer) after DIALS_MS, then every EVERY_MS until it is
 *     connected or the car is in P again. A phone lost in the drive is called back by the car itself for CAR_CALLS_MS;
 *     only then does Carkit go on. The car takes whichever phone answers first when it wakes: another phone is
 *     disconnected and the wanted one called, once until the car was off (a phone chosen by hand after that stays), never
 *     during a call, never with Android Auto on the cable.
 *   - Android Auto missing although the phone is connected and the hotspot is up (0.11.4): out of P looked at every
 *     SESSION_MS; missing twice in a row, it is started again, up to MAX_TRIES times.
 *   - "Use Android Auto" off (config.use), or the phone is an iPhone: Android Auto is never started here.
 *   - "Stop Android Auto" (0.11.3): nothing here starts it again until "Start Android Auto" or until the car was off.
 * The rest is as designed:
 *   - "At home" = the position is within the radius of the home position (the last position saved before the switch-off
 *     until the first fix). The home is learnt on the home Wi-Fi, or set on the card (never overwritten by learning).
 *   - A start at home in P with the hotspot up (the setting was 1): the radio goes to Wi-Fi (projection service).
 *   - Parking: P for parkDelay, at home, and "has been away" since Android Auto last took the radio: Wi-Fi.
 *   - If the home Wi-Fi does not connect within joinTimeout, the radio goes back to Android Auto.
 *   - Away from home Android Auto keeps the radio, also when parked.
 * The setting part works also with the rule off (it then only ever writes 1). Every write is logged with its reason,
 * and its effect is looked at WATCH_MS later. Never started directly: tethering (the projection service does it).
 */
public final class AaRules {
    public static final String OFF = "off", NO_HOME = "no-home", AWAY = "away", HOME_AA = "home-aa", WAITING_PARK = "waiting-park",
            SWITCHING = "switching", HOME_WIFI = "home-wifi", HANDED_BACK = "handed-back";
    public static final String RADIO_AA = "aa", RADIO_WIFI = "wifi", RADIO_OFF = "off", RADIO_UNKNOWN = "unknown";
    public static final String T_PARK = "aa-park", T_JOIN = "aa-join", T_START = "aa-start", T_WATCH = "aa-watch", T_DIAL = "aa-dial", T_SESSION = "aa-session";
    /** The card's "Start Android Auto" / "Wi-Fi now" (0.5.0): their progress, shown on the button's row. */
    public static final String T_BUTTON = "aa-button", T_POLL = "aa-poll";
    public static final String B_IDLE = "", B_SWITCHING = "switching", B_WAITING_PHONE = "waiting-phone", B_RUNNING = "running",
            B_TO_WIFI = "to-wifi", B_ON_WIFI = "on-wifi", B_FAILED = "failed";
    /** The hotspot must be up this long after "Start Android Auto"; then the phone must connect within PHONE_MS. */
    public static final long HOTSPOT_MS = 30_000, PHONE_MS = 90_000, POLL_MS = 3_000;
    /** After "Wi-Fi now": Wi-Fi (station) must be on within this long. */
    public static final long TO_WIFI_MS = 30_000;
    /** Android Auto wanted with no hotspot for this long: the projection service is asked (then 2x, 4x as long). */
    public static final long WATCH_MS = 20_000;
    public static final int MAX_TRIES = 3;
    /** Out of P with no phone connected by Bluetooth: the wanted one is called after this long, then again, then every EVERY_MS. */
    public static final long[] DIALS_MS = { 2_000, 30_000, 60_000 };
    public static final long EVERY_MS = 120_000;
    /** The car itself calls a phone it lost back for this long. */
    public static final long CAR_CALLS_MS = 20 * 60_000;
    /** Another driver was chosen: Custom Profiles hands the phones over itself within 30 s. */
    public static final long HANDOVER_MS = 35_000;
    /** The other phone was in a call: looked at again after this long. */
    public static final long IN_CALL_MS = 60_000;
    /** Phone and hotspot there: is Android Auto running? */
    public static final long SESSION_MS = 30_000;
    /** How long after the app's start the first P with a position still counts as "a start". */
    public static final long START_WINDOW_MS = 3 * 60_000;
    /** A fix this good (metres) may teach the home position. */
    public static final float LEARN_ACCURACY_M = 50;
    /** A learnt home is moved toward a new fix by this share (the car does not always park on the same spot). */
    public static final double LEARN_WEIGHT = 0.2;
    /** The position is saved (for the next start) when it moved this far, or after SAVE_MS. */
    public static final double SAVE_M = 30;
    public static final long SAVE_MS = 60_000;

    public interface Host {
        long now();
        /** Asks for the radio as Wi-Fi (the projection service). */
        void toWifi(String why);
        /** Is the head unit connected to the home Wi-Fi (HomeCheck: the name, with a password)? */
        boolean homeWifi();
        void later(String timer, long delayMs);
        void cancel(String timer);
        void log(String line);
        /** accuracy: in metres, NaN = not known (0.8.7: the screen shows it). */
        void saveHome(double lat, double lon, String by, float accuracy);
        void savePosition(double lat, double lon, long at);
        /** Settings.Global use_for_projection: 1, 0, or -1 when it cannot be read. */
        int flag();
        /** Writes use_for_projection (the Host logs the write and looks at its effect). */
        void writeFlag(int value, String why);
        /** Is the projection hotspot (or any soft AP) up? */
        boolean hotspotOn();
        /** Is the phone connected by Bluetooth (null = cannot be told)? The automatic start waits for one. */
        Boolean phoneConnected();
        /** The only phone that may be called: its Bluetooth address, "" = none (none set for this driver, or not known). */
        String wantedPhone();
        /** The phone connected by Bluetooth (the wanted one if it is among them), "" = none or not known. */
        String connectedPhone();
        boolean iphone(String address);
        /** Asks the car's Bluetooth to connect this phone, after disconnecting any other if swap; onDialed follows. */
        void dialPhone(String address, boolean swap);
        /** Does what the panel's Android Auto icon does (startProjection through the projection service) for this phone ("" = none known). */
        void startAa(String why, String phone);
        /** Is a phone's Android Auto session up (the projection service's current device)? null = cannot be told. */
        Boolean aaSession();
        /** Is any phone projecting (Android Auto or another kind)? null = cannot be told. */
        Boolean projecting();
        /** Is a phone projecting over the cable? */
        boolean projectingByCable();
    }

    public static final class Config {
        public boolean on = true;
        /** "Use Android Auto": off = Carkit never starts it and never calls a phone. */
        public boolean use = true;
        /** The wanted phone is called while driving, and takes over from another one. */
        public boolean callPhone = true;
        public long parkDelayMs = 10_000;
        public int radiusM = 150;
        public long joinTimeoutMs = 30_000;
        public double homeLat = Double.NaN, homeLon = Double.NaN;
        public String homeBy = "";
        public float homeAccuracyM = Float.NaN;
        public boolean homeSet() { return !Double.isNaN(homeLat) && !Double.isNaN(homeLon); }
    }

    public static final class Status {
        public boolean on, homeSet, beenAway, fresh, stopped;
        public String state = OFF, gear = "", radio = RADIO_UNKNOWN, homeBy = "", position = "", lastAction = "";
        public Boolean atHome;
        public double distanceM = Double.NaN, homeLat = Double.NaN, homeLon = Double.NaN, lat = Double.NaN, lon = Double.NaN;
        public int radiusM;
        public long lastActionAt, fixAt;
        public int flag = -1, nextFlag = 1;
        public String lastFlagWrite = "";
        public long lastFlagWriteAt;
        public boolean watching, screenOn = true;
        public int tries;
        /** The card's button: B_* state, the words for its row, since when (epoch ms). */
        public String button = B_IDLE, buttonText = "";
        public long buttonAt;
    }

    private final Host host;
    private Config config;
    private double lat = Double.NaN, lon = Double.NaN;
    private long fixAt;
    private boolean fresh;
    private String source = "";
    private float fixAccuracy = Float.NaN;
    private String gear = "";
    private String radio = RADIO_UNKNOWN;
    private boolean beenAway, tookRadio, startPending, parkWaiting, awayNoted;
    private double savedLat = Double.NaN, savedLon = Double.NaN;
    private long savedAt;
    private String lastAction = "";
    private long lastActionAt;
    private String lastFlagWrite = "";
    private long lastFlagWriteAt;
    private boolean watching, screenOn = true;
    private int tries;
    /** "Stop Android Auto" was pressed. */
    private boolean stopped;
    private static final int NOTHING = 0, CALL = 1, SWAP = 2;
    /** The call that waits for its timer; how many went out since P or the loss; one is under way. */
    private int waiting = NOTHING, dials;
    private boolean asking;
    /** The car's choice of another phone was corrected (once until the car was off). */
    private boolean corrected;
    private String phone = "", wantedBefore = "";
    private long lostAt, notBefore;
    private boolean sessionWatch, sessionMissing;
    private int sessionTries;
    private String button = B_IDLE, buttonText = "";
    private long buttonAt;

    public AaRules(Host host, Config config) {
        this.host = host;
        this.config = config;
    }

    /** The app started (a start of the head unit, usually): the position saved before the switch-off, if any. */
    public void start(double lastLat, double lastLon, long lastAt) {
        if (!Double.isNaN(lastLat) && !Double.isNaN(lastLon)) {
            lat = lastLat; lon = lastLon; fixAt = lastAt; fresh = false; source = "saved before switch-off";
            savedLat = lastLat; savedLon = lastLon; savedAt = lastAt;
        }
        startPending = config.on;
        if (config.on) host.later(T_START, START_WINDOW_MS);
        int f = host.flag();
        host.log("started: " + (config.on ? "on" : "off") + "; home " + homeText() + ", radius " + config.radiusM + " m, park delay " + (config.parkDelayMs / 1000)
                + " s, join timeout " + (config.joinTimeoutMs / 1000) + " s; position " + positionText() + "; use_for_projection " + flagText(f)
                + ", hotspot " + (host.hotspotOn() ? "up" : "not up"));
        if (f == 0 && nextFlag() != 0) setFlag(1, "a start that is not a home-parked start (" + (config.on ? atHomeText() : "the rule is off") + ") found it at 0");
        phone = host.connectedPhone();
        wantedBefore = host.wantedPhone();
        corrected = !phone.isEmpty() && phone.equals(wantedBefore);
        consider("the start");
        considerPhone();
    }

    /** The driver leaves (the screen went off) or the head unit shuts down: the setting for the next start. */
    public void beforeNextDrive(String why, boolean shutdown) {
        int want = nextFlag();
        if (!shutdown && !gear.isEmpty() && !"P".equals(gear)) {
            if (host.flag() == 0 && !stopped) setFlag(1, why + " out of P (" + gear + ")");
            return;                                // the screen off while driving: not the driver leaving
        }
        cancelWatch();
        tries = 0;
        stopped = corrected = false;
        notBefore = 0;
        cancelPhone();
        cancelSession();
        if (host.flag() != want) setFlag(want, why + ": for the next start (" + (want == 0 ? "at home with the rule on: the home Wi-Fi" : config.on ? atHomeText() + ": Android Auto" : "the rule is off: Android Auto") + ")");
    }

    /** The screen came on (true) or went off. */
    public void onScreen(boolean on) {
        screenOn = on;
        if (on) { consider("the screen came on"); considerPhone(); considerSession(); }
        else { cancelWatch(); cancelPhone(); cancelSession(); }
    }

    /** A phone connected by Bluetooth (or went). */
    public void onPhone(boolean connected) {
        String was = phone, wanted = host.wantedPhone();
        phone = connected ? host.connectedPhone() : "";
        if (!phone.isEmpty() && phone.equals(wanted)) {
            lostAt = 0;
            dials = 0;
            corrected = true;                      // from here on another phone was chosen by hand
            wantedBefore = wanted;
        }
        else if (!was.isEmpty() && was.equals(wanted) && phone.isEmpty() && driving() && !asking) {
            lostAt = host.now();
            dials = 0;
            if (mayCall()) host.log("the phone was lost while driving: the car itself calls it back for " + CAR_CALLS_MS / 60_000 + " min, then Carkit goes on");
        }
        considerPhone();
        if (!connected) return;
        consider("a phone connected by Bluetooth");
        considerSession();
    }

    /** Custom Profiles was read again: another driver may be chosen, or another phone set. */
    public void onWantedPhone() {
        String w = host.wantedPhone();
        if (w.equals(wantedBefore)) return;
        boolean known = !wantedBefore.isEmpty();
        wantedBefore = w;
        corrected = !w.isEmpty() && w.equals(host.connectedPhone());
        lostAt = 0;
        dials = 0;
        cancelPhone();
        if (known) notBefore = host.now() + HANDOVER_MS;
        host.log(w.isEmpty() ? "no phone is set for this driver: none is called" : "the phone to connect is another one now" + (known ? "; Custom Profiles has " + HANDOVER_MS / 1000 + " s to hand over" : ""));
        considerPhone();
    }

    /** The answer to dialPhone: "" = the phone is connected, else why not. */
    public void onDialed(String why) {
        asking = false;
        if (why.startsWith(PhoneDialer.IN_CALL)) {
            corrected = false;
            notBefore = host.now() + IN_CALL_MS;
            host.log("the other phone is in a call: it is left connected, looked at again in " + IN_CALL_MS / 1000 + " s");
        } else host.log(why.isEmpty() ? "the car connected the phone by Bluetooth" : "the phone was not connected by Bluetooth: " + why);
        considerPhone();
    }

    private boolean driving() { return !gear.isEmpty() && !"P".equals(gear); }

    private boolean mayCall() { return config.use && config.callPhone && !stopped && screenOn && !host.wantedPhone().isEmpty(); }

    /** What there is to do about the phone now. */
    private int phoneDue() {
        if (!mayCall()) return NOTHING;
        String c = host.connectedPhone();
        if (c.isEmpty()) return driving() && Boolean.FALSE.equals(host.phoneConnected()) && !Boolean.TRUE.equals(host.projecting()) ? CALL : NOTHING;
        return c.equals(host.wantedPhone()) || corrected || host.projectingByCable() ? NOTHING : SWAP;
    }

    private void considerPhone() {
        if (asking) return;
        int due = phoneDue();
        if (due == waiting) return;
        cancelPhone();
        if (due == NOTHING) return;
        waiting = due;
        long now = host.now(), wait = DIALS_MS[0];
        if (due == CALL) {
            wait = dials == 0 && lostAt > 0 ? Math.max(wait, lostAt + CAR_CALLS_MS - now) : dials < DIALS_MS.length && lostAt == 0 ? DIALS_MS[dials] : EVERY_MS;
            if (dials == 0 && lostAt == 0) host.log("driving with no phone connected by Bluetooth: the car is asked to connect it in " + wait / 1000 + " s, then again until it is connected");
        }
        host.later(T_DIAL, Math.max(wait, notBefore - now));
    }

    private void cancelPhone() {
        if (waiting != NOTHING) host.cancel(T_DIAL);
        waiting = NOTHING;
    }

    private void callNow() {
        waiting = NOTHING;
        int due = phoneDue();
        if (due == NOTHING) return;
        asking = true;
        if (due == SWAP) {
            corrected = true;
            host.log("the car connected another phone than this driver's: it is disconnected and this driver's is called (once until the car was off)");
        } else dials++;
        host.dialPhone(host.wantedPhone(), due == SWAP);
    }

    /** The phone Android Auto is started on: the connected one, or the wanted one when none is, or when another is about to go. */
    private String startPhone() {
        String c = host.connectedPhone();
        return c.isEmpty() || phoneDue() == SWAP ? host.wantedPhone() : c;
    }

    // ---- Android Auto missing although everything for it is there

    private boolean sessionDue() {
        return config.use && !stopped && screenOn && driving() && host.hotspotOn() && Boolean.TRUE.equals(host.phoneConnected()) && phoneDue() != SWAP && !host.iphone(startPhone());
    }

    private void considerSession() {
        if (sessionWatch || !sessionDue()) return;
        sessionWatch = true;
        host.later(T_SESSION, SESSION_MS << (sessionMissing ? Math.min(2, sessionTries) : 0));
    }

    private void cancelSession() {
        if (sessionWatch) host.cancel(T_SESSION);
        sessionWatch = sessionMissing = false;
        sessionTries = 0;
    }

    private void lookAtSession() {
        sessionWatch = false;
        if (!sessionDue()) { sessionMissing = false; return; }
        Boolean up = host.projecting();
        if (up == null || up) {
            if (up != null && sessionTries > 0) { host.log("Android Auto runs again"); sessionTries = 0; }
            sessionMissing = false;
        } else if (!sessionMissing) sessionMissing = true;
        else if (sessionTries < MAX_TRIES) {
            sessionTries++;
            lastAction = "started Android Auto again";
            lastActionAt = host.now();
            host.log("the phone is connected and the hotspot is up, but Android Auto does not run: started again (try " + sessionTries + " of " + MAX_TRIES + ")");
            host.startAa("Android Auto stopped running", startPhone());
        }
        considerSession();
    }

    /** Should Android Auto run now, per the rule? With the rule off: always (the car's own behaviour). */
    public boolean aaWanted() {
        if (!config.on) return true;
        if (!gear.isEmpty() && !"P".equals(gear)) return true;
        Boolean h = atHome();
        return h == null || !h;
    }

    /** The setting changed (read back): logged when it was not Carkit's own write. */
    public void onFlagChanged(int value, boolean ours) {
        if (!ours) host.log("use_for_projection is now " + flagText(value) + " (changed by the car: its Wi-Fi switch or the projection service)");
    }

    /** The projection service could not be asked: logged; the next try follows on its timer. */
    public void aaStartFailed(String why) { aaStartFailed(why, "the projection service could not be asked"); }

    public void aaStartFailed(String why, String reason) {
        host.log(reason + " (" + why + ")" + (tries > 0 && tries < MAX_TRIES ? ": tried again later" : ""));
        if (B_SWITCHING.equals(button)) buttonDone(B_FAILED, "Android Auto could not be started: " + reason);
    }

    /** "Wi-Fi now" could not be asked. */
    public void wifiFailed(String reason) {
        host.log("Wi-Fi now: " + reason);
        if (B_TO_WIFI.equals(button)) buttonDone(B_FAILED, "Wi-Fi could not be asked for: " + reason);
    }

    /**
     * The card's "Start Android Auto": the same call as the Android Auto icon in the car's phone panel (message 7 of the
     * projection service). From Wi-Fi the service itself switches the radio over (its prompt is answered as its button
     * does), sets use_for_projection 1 and starts the hotspot. Progress on the button's row.
     */
    public void startNow(String by) {
        if (!config.use) { host.log("Start Android Auto (" + by + "): \"Use Android Auto\" is off"); return; }
        stopped = false;
        heldForAa = true;
        tookRadio = false;
        host.cancel(T_JOIN);
        cancelWatch();
        lastAction = "Start Android Auto (" + by + ")";
        lastActionAt = host.now();
        if (host.flag() != 1) setFlag(1, "Start Android Auto (" + by + ")");
        host.log("Start Android Auto (" + by + "): the same call as the Android Auto icon in the car's phone panel; the radio "
                + (RADIO_WIFI.equals(radio) ? "is on Wi-Fi: the projection service switches it over" : "is " + radio));
        if (host.hotspotOn()) {
            setButton(B_WAITING_PHONE, "Waiting for the phone…");
            host.startAa("Start Android Auto (" + by + "; the hotspot is already up)", startPhone());
            if (B_WAITING_PHONE.equals(button)) { host.later(T_BUTTON, PHONE_MS); host.later(T_POLL, POLL_MS); }
            return;
        }
        setButton(B_SWITCHING, "Switching to Android Auto…");
        host.startAa("Start Android Auto (" + by + ")", startPhone());
        if (B_SWITCHING.equals(button)) host.later(T_BUTTON, HOTSPOT_MS);
    }

    /** The card's "Wi-Fi now": the projection service's setWifiEnabled (its message 101), as its own Wi-Fi switch does. */
    public void wifiNow(String by) {
        heldForAa = false;
        cancelWatch();
        if (RADIO_WIFI.equals(radio) && !host.hotspotOn()) {
            host.log("Wi-Fi now (" + by + "): the radio is already on Wi-Fi");
            buttonDone(B_ON_WIFI, "Already on Wi-Fi");
            return;
        }
        host.cancel(T_POLL);
        setButton(B_TO_WIFI, "Switching to Wi-Fi…");
        host.later(T_BUTTON, TO_WIFI_MS);
        act(true, "asked on the card (" + by + ")");
    }

    /**
     * The card's "Stop Android Auto": the projection ends and the hotspot goes, and nothing here brings them back until
     * "Start Android Auto" or until the car was off (the screen off in P). use_for_projection stays 0 until then: with 1
     * the car itself could start the hotspot again.
     */
    public void stopNow(String by) {
        stopped = true;
        heldForAa = tookRadio = false;
        cancelWatch();
        cancelPhone();
        cancelSession();
        host.cancel(T_JOIN);
        if (!B_IDLE.equals(button)) buttonDone(B_IDLE, "");
        lastAction = "Stop Android Auto (" + by + ")";
        lastActionAt = host.now();
        host.log("Stop Android Auto (" + by + "): it stays off until it is started on the card or the car was off");
        host.toWifi("Stop Android Auto (" + by + ")");
    }

    private void setButton(String b, String text) {
        button = b;
        buttonText = text;
        buttonAt = host.now();
        host.log("button: " + text);
    }

    private void buttonDone(String b, String text) {
        host.cancel(T_BUTTON);
        host.cancel(T_POLL);
        setButton(b, text);
    }

    private void pollSession() {
        if (!B_WAITING_PHONE.equals(button)) return;
        Boolean up = host.aaSession();
        if (up != null && up) buttonDone(B_RUNNING, "Android Auto running");
        else host.later(T_POLL, POLL_MS);
    }

    /** The value use_for_projection should have for the next start. */
    public int nextFlag() {
        Boolean h = atHome();
        return config.on && config.homeSet() && h != null && h ? 0 : 1;
    }

    public void setConfig(Config c) {
        Config was = config;
        config = c;
        if (was.use != c.use) host.log("\"Use Android Auto\" " + (c.use ? "on" : "off: Carkit does not start it and calls no phone"));
        if (was.use && !c.use) {
            cancelWatch();
            cancelSession();
            tries = 0;
            if (B_SWITCHING.equals(button) || B_WAITING_PHONE.equals(button)) buttonDone(B_IDLE, "");
        }
        if (c.use && !was.use) { consider("\"Use Android Auto\" switched on"); considerSession(); }
        considerPhone();
        if (was.on && !c.on) {
            host.cancel(T_PARK); host.cancel(T_JOIN); host.cancel(T_START);
            startPending = parkWaiting = false;
            host.log("switched off: the radio is left as it is");
        } else if (!was.on && c.on) {
            host.log("switched on: home " + homeText() + ", radius " + c.radiusM + " m");
        } else if (c.homeSet() != was.homeSet() || c.homeLat != was.homeLat || c.homeLon != was.homeLon || c.radiusM != was.radiusM) {
            host.log("home " + homeText() + ", radius " + c.radiusM + " m (" + atHomeText() + ")");
        }
    }

    /** A position fix: degrees, accuracy in metres (NaN = not known), when (epoch ms), from where (gps, passive...). */
    public void onFix(double fLat, double fLon, float accuracy, long at, String from) {
        lat = fLat; lon = fLon; fixAt = at; fresh = true; source = from; fixAccuracy = accuracy;
        learn(accuracy);
        Boolean h = atHome();
        if (h != null && !h && !beenAway) {
            beenAway = true;
            if (config.on && !awayNoted) host.log("outside the home radius (" + Math.round(distance()) + " m from home): the car has been away");
            awayNoted = true;
        }
        if (h != null && h) awayNoted = false;
        if (h != null && !h && host.flag() == 0 && !stopped) {
            setFlag(1, "away from home (" + Math.round(distance()) + " m)");
            consider("away from home");
        }
        if (h != null && !h) consider("away from home");
        if (Double.isNaN(savedLat) || meters(savedLat, savedLon, lat, lon) >= SAVE_M || at - savedAt >= SAVE_MS) {
            savedLat = lat; savedLon = lon; savedAt = at;
            host.savePosition(lat, lon, at);
        }
        if (startPending) tryStart();
    }

    /** The gear: "P", "R", "N", "D", or "" when not known. */
    public void onGear(String g) {
        if (g == null) g = "";
        if (g.equals(gear)) return;
        String was = gear;
        gear = g;
        if (g.isEmpty()) return;
        if ("P".equals(g) || was.isEmpty() || "P".equals(was)) {     // a drive starts or ends
            cancelPhone();
            cancelSession();
            dials = 0;
            lostAt = 0;
            considerPhone();
            considerSession();
        }
        if ("P".equals(g) && !was.isEmpty()) heldForAa = false;      // stopped after driving
        if (!config.on) { if (!"P".equals(g)) consider("left P (" + g + ")"); return; }
        if ("P".equals(g)) {
            if (startPending) { tryStart(); return; }
            if (!was.isEmpty()) {
                parkWaiting = true;
                host.later(T_PARK, config.parkDelayMs);
                host.log("in P: looking in " + (config.parkDelayMs / 1000) + " s whether to give the radio to the home Wi-Fi");
            }
            return;
        }
        // out of P
        if (startPending) {
            startPending = false;
            host.cancel(T_START);
        }
        parkWaiting = false;
        host.cancel(T_PARK);
        boolean hadWifi = tookRadio || host.flag() == 0;
        if (tookRadio) { tookRadio = false; host.cancel(T_JOIN); }
        if (host.flag() != 1 && !stopped) setFlag(1, "left P (" + g + ")");
        if (!host.hotspotOn()) {
            if (hadWifi && config.on) act(false, "left P (" + g + ")");
            else consider("left P (" + g + ")");
        }
        Boolean h = atHome();
        if (h != null && h) beenAway = false;      // Android Auto takes over here: "away" counts from now
    }

    /** What the radio is now: RADIO_AA (the projection hotspot), RADIO_WIFI (station), RADIO_OFF. */
    public void onRadio(String r) {
        if (r == null || r.equals(radio)) return;
        String was = radio;
        radio = r;
        if (RADIO_AA.equals(r) && B_SWITCHING.equals(button)) {
            host.cancel(T_BUTTON);
            setButton(B_WAITING_PHONE, "Waiting for the phone…");
            host.later(T_BUTTON, PHONE_MS);
            host.later(T_POLL, POLL_MS);
        }
        if (!RADIO_AA.equals(r) && (B_RUNNING.equals(button) || B_WAITING_PHONE.equals(button))) buttonDone(B_IDLE, "");
        if (RADIO_WIFI.equals(r) && B_TO_WIFI.equals(button)) buttonDone(B_ON_WIFI, "On Wi-Fi");
        if (RADIO_AA.equals(r)) {
            cancelWatch();
            if (tries > 0) host.log("Android Auto's hotspot is up" + " (after " + tries + (tries == 1 ? " try" : " tries") + ")");
            tries = 0;
            considerSession();
        } else consider("the hotspot is not up");
        if (RADIO_AA.equals(r) && !RADIO_UNKNOWN.equals(was)) {
            Boolean h = atHome();
            beenAway = h != null && !h;
            if (config.on) host.log("Android Auto has the radio (hotspot)" + (h == null ? "" : h ? ", at home" : ", away from home"));
        }
    }

    /** The head unit connected to the home Wi-Fi (true) or is no longer on it (false). */
    public void onHomeWifi(boolean connected) {
        if (!connected) return;
        if (tookRadio) {
            host.cancel(T_JOIN);
            host.log("the home Wi-Fi connected: the radio stays with it");
        }
        learn(fixAccuracy);
    }

    public void onTimer(String t) {
        switch (t) {
            case T_START:
                if (startPending) {
                    startPending = false;
                    host.log("no start decision within " + (START_WINDOW_MS / 60_000) + " min (gear " + (gear.isEmpty() ? "not known" : gear) + ", " + atHomeText() + ")");
                }
                break;
            case T_PARK:
                parkWaiting = false;
                if (!config.on || !"P".equals(gear)) break;
                Boolean h = atHome();
                if (h == null) host.log("in P, but where the car is cannot be told (" + (config.homeSet() ? "no position" : "no home position yet") + "): Android Auto keeps the radio");
                else if (!h) host.log("parked away from home (" + Math.round(distance()) + " m from home): Android Auto keeps the radio");
                else if (host.homeWifi()) host.log("parked at home and already on the home Wi-Fi");
                else if (!beenAway) host.log("parked at home, but the car has not been outside the " + config.radiusM + " m radius since Android Auto took the radio (a stop in the yard): Android Auto keeps it");
                else act(true, "parked at home: in P for " + (config.parkDelayMs / 1000) + " s, back from being away");
                break;
            case T_WATCH:
                watching = false;
                if (!ready()) break;
                if (host.flag() != 1) setFlag(1, "Android Auto wanted with no hotspot");
                ask("no Android Auto hotspot for " + (WATCH_MS << Math.max(0, tries - 1)) / 1000 + " s (" + reason() + ")");
                break;
            case T_DIAL:
                callNow();
                break;
            case T_SESSION:
                lookAtSession();
                break;
            case T_BUTTON:
                if (B_SWITCHING.equals(button)) buttonDone(B_FAILED, "The hotspot did not come up within " + (HOTSPOT_MS / 1000) + " s");
                else if (B_WAITING_PHONE.equals(button)) buttonDone(B_FAILED, "The hotspot is up, but no phone connected within " + (PHONE_MS / 1000) + " s");
                else if (B_TO_WIFI.equals(button)) buttonDone(B_FAILED, "Wi-Fi did not come on within " + (TO_WIFI_MS / 1000) + " s");
                break;
            case T_POLL:
                pollSession();
                break;
            case T_JOIN:
                if (tookRadio && !host.homeWifi()) {
                    tookRadio = false;
                    act(false, "the home Wi-Fi did not connect within " + (config.joinTimeoutMs / 1000) + " s");
                }
                break;
            default:
                break;
        }
    }

    /** The card's buttons (tests on the car): Wi-Fi now, or Android Auto now. */
    public void manual(boolean wifi) {
        if (wifi) wifiNow("the card");
        else startNow("the card");
    }

    /**
     * Should Android Auto have the radio now: the rule is on and the car is out of P, or "Start Android Auto" was pressed
     * (0.5.1: also in P, until "Wi-Fi now" or the next stop in P after driving)? Wi-Fi at home then leaves Wi-Fi off.
     */
    public boolean aaWantsRadio() { return !stopped && (heldForAa || (config.on && !gear.isEmpty() && !"P".equals(gear))); }

    /** "Start Android Auto" was pressed: the home Wi-Fi rule leaves the radio to Android Auto, also in P. */
    private boolean heldForAa;

    public Status status() {
        Status s = new Status();
        s.on = config.on;
        s.stopped = stopped;
        s.gear = gear;
        s.radio = radio;
        s.homeSet = config.homeSet();
        s.homeBy = config.homeBy;
        s.homeLat = config.homeLat;
        s.homeLon = config.homeLon;
        s.radiusM = config.radiusM;
        s.atHome = atHome();
        s.distanceM = config.homeSet() && !Double.isNaN(lat) ? distance() : Double.NaN;
        s.lat = lat; s.lon = lon; s.fixAt = fixAt; s.fresh = fresh;
        s.position = Double.isNaN(lat) ? "" : String.format(Locale.US, "%.5f, %.5f", lat, lon) + " (" + source + ", " + age(host.now() - fixAt) + " old)";
        s.beenAway = beenAway;
        s.lastAction = lastAction;
        s.lastActionAt = lastActionAt;
        s.flag = host.flag();
        s.nextFlag = nextFlag();
        s.lastFlagWrite = lastFlagWrite;
        s.lastFlagWriteAt = lastFlagWriteAt;
        s.watching = watching;
        s.screenOn = screenOn;
        s.tries = tries;
        s.button = button;
        s.buttonText = buttonText;
        s.buttonAt = buttonAt;
        s.state = !config.on ? OFF : !config.homeSet() ? NO_HOME : tookRadio ? (host.homeWifi() ? HOME_WIFI : SWITCHING)
                : s.atHome == null ? NO_HOME : !s.atHome ? AWAY : parkWaiting ? WAITING_PARK
                : lastAction.startsWith("radio handed back") && host.now() - lastActionAt < 60_000 ? HANDED_BACK : HOME_AA;
        return s;
    }

    // ------------------------------------------------------------------ inside

    private void tryStart() {
        if (!config.on || !"P".equals(gear)) return;
        Boolean h = atHome();
        if (h == null) return;          // waits for a position (or the window ends)
        startPending = false;
        host.cancel(T_START);
        if (!h) host.log("a start in P away from home (" + Math.round(distance()) + " m): Android Auto keeps the radio");
        else if (host.homeWifi()) host.log("a start at home in P: already on the home Wi-Fi");
        else if (!host.hotspotOn()) host.log("a start at home in P with no Android Auto hotspot (use_for_projection " + flagText(host.flag()) + "): the home Wi-Fi joins by itself");
        else act(true, "a start at home in P");
    }

    private void act(boolean wifi, String why) {
        if (!wifi && stopped) return;
        lastActionAt = host.now();
        if (wifi) {
            lastAction = "asked for Wi-Fi: " + why;
            tookRadio = true;
            beenAway = false;
            host.log("the radio to the home Wi-Fi: " + why + " (through the car's projection service, which sets use_for_projection to 0)");
            host.toWifi(why);
            host.later(T_JOIN, config.joinTimeoutMs);
        } else {
            lastAction = "radio handed back to Android Auto: " + why;
            if (host.flag() != 1) setFlag(1, "the radio back to Android Auto: " + why);
            if (!config.use || host.iphone(startPhone())) {
                host.log("Android Auto is not started (" + why + "): " + (config.use ? "the phone is an iPhone" : "\"Use Android Auto\" is off"));
                return;
            }
            host.log("the radio back to Android Auto: " + why + " (through the car's projection service)");
            tries++;
            host.startAa(why + " (try " + tries + " of " + MAX_TRIES + ")", startPhone());
            consider("after the handback");
        }
    }

    private void setFlag(int v, String why) {
        lastFlagWrite = "use_for_projection " + flagText(host.flag()) + " -> " + v + ": " + why;
        lastFlagWriteAt = host.now();
        host.writeFlag(v, why);
    }

    /** All that must hold for the automatic start. */
    private boolean ready() {
        if (!config.use || stopped || !screenOn || !aaWanted() || host.hotspotOn() || tries >= MAX_TRIES) return false;
        Boolean phone = host.phoneConnected();
        return (phone == null || phone) && phoneDue() != SWAP && !host.iphone(startPhone());
    }

    private String reason() {
        if (!config.on) return "the rule is off";
        if (!gear.isEmpty() && !"P".equals(gear)) return "out of P (" + gear + ")";
        return atHomeText();
    }

    /** Arms the automatic start when it is due: WATCH_MS, then 2x and 4x as long after each try. */
    private void consider(String why) {
        if (watching || !ready()) return;
        watching = true;
        long wait = WATCH_MS << Math.min(2, tries);
        if (tries == 0) host.log("Android Auto wanted (" + why + "; " + reason() + "), no hotspot: the projection service is asked in " + (wait / 1000) + " s unless it comes up");
        host.later(T_WATCH, wait);
    }

    private void ask(String why) {
        tries++;
        lastAction = "asked for Android Auto (as the panel's icon does): " + why;
        lastActionAt = host.now();
        host.log("asking the projection service to start Android Auto, as the phone panel's icon does: " + why + " (try " + tries + " of " + MAX_TRIES + ")");
        host.startAa(why, startPhone());
        if (tries >= MAX_TRIES) host.log("that was the last try for this drive");
        else consider("the next try");
    }

    private void cancelWatch() {
        if (!watching) return;
        watching = false;
        host.cancel(T_WATCH);
    }

    static String flagText(int f) { return f < 0 ? "not readable" : String.valueOf(f); }

    private void learn(float accuracy) {
        if (!host.homeWifi() || !fresh || Double.isNaN(lat)) return;
        if (!Float.isNaN(accuracy) && accuracy > LEARN_ACCURACY_M) return;
        if (host.now() - fixAt > 2 * 60_000) return;
        if ("card".equals(config.homeBy) && config.homeSet()) return;
        if (!config.homeSet() || distance() > config.radiusM) {
            boolean had = config.homeSet();
            config.homeLat = lat; config.homeLon = lon; config.homeBy = "learnt"; config.homeAccuracyM = accuracy;
            host.saveHome(lat, lon, "learnt", accuracy);
            host.log((had ? "home position moved" : "home position learnt") + " on the home Wi-Fi: " + String.format(Locale.US, "%.5f, %.5f", lat, lon)
                    + (Float.isNaN(accuracy) ? "" : ", accurate to " + HomePlace.meters(accuracy)));
            return;
        }
        double d = distance();
        if (d < 5) {
            // the point stays; it is now known (better) how accurate it is
            float sure = HomePlace.moved(config.homeAccuracyM, accuracy, 0, d);
            if (Float.isNaN(sure) || sure > config.homeAccuracyM - 1) return;
            config.homeAccuracyM = sure;
            host.saveHome(config.homeLat, config.homeLon, "learnt", sure);
            return;
        }
        config.homeLat += (lat - config.homeLat) * LEARN_WEIGHT;
        config.homeLon += (lon - config.homeLon) * LEARN_WEIGHT;
        config.homeAccuracyM = HomePlace.moved(config.homeAccuracyM, accuracy, LEARN_WEIGHT, d * (1 - LEARN_WEIGHT));
        host.saveHome(config.homeLat, config.homeLon, "learnt", config.homeAccuracyM);
    }

    /** True at home, false away, null when not known (no home position, or no position). */
    public Boolean atHome() {
        if (!config.homeSet() || Double.isNaN(lat)) return null;
        return distance() <= config.radiusM;
    }

    private double distance() { return meters(config.homeLat, config.homeLon, lat, lon); }

    private String homeText() { return config.homeSet() ? String.format(Locale.US, "%.5f, %.5f (%s)", config.homeLat, config.homeLon, config.homeBy.isEmpty() ? "set" : config.homeBy) : "not known yet"; }
    private String positionText() { return Double.isNaN(lat) ? "none yet" : String.format(Locale.US, "%.5f, %.5f (%s)", lat, lon, source); }
    private String atHomeText() { Boolean h = atHome(); return h == null ? "where the car is cannot be told" : h ? "at home" : "away (" + Math.round(distance()) + " m)"; }

    /** Great-circle distance in metres. */
    public static double meters(double lat1, double lon1, double lat2, double lon2) {
        double r = 6_371_000, p1 = Math.toRadians(lat1), p2 = Math.toRadians(lat2);
        double dp = p2 - p1, dl = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dp / 2) * Math.sin(dp / 2) + Math.cos(p1) * Math.cos(p2) * Math.sin(dl / 2) * Math.sin(dl / 2);
        return 2 * r * Math.asin(Math.min(1, Math.sqrt(a)));
    }

    static String age(long ms) {
        long s = Math.max(0, ms) / 1000;
        return s < 120 ? s + " s" : s < 7200 ? (s / 60) + " min" : (s / 3600) + " h";
    }
}

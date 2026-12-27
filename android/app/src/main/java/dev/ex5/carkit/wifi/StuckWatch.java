package dev.ex5.carkit.wifi;

/**
 * The stuck-connection watch of "Wi-Fi at home", with no Android in it (WifiModule reads the link, WifiRules runs it).
 *
 * What it is for (car): after a head-unit start Wi-Fi associated with the home network
 * and finished the WPA3 handshake (supplicant COMPLETED), but Android's IP set-up for that association (IpClient of
 * network 102) stopped after its first step and never asked for an address. For 20 minutes WifiManager said
 * "connected to HomeWiFi" (so did the status bar), ConnectivityManager listed a Wi-Fi network that never reached
 * CONNECTED and had no IPv4 address, the laptop could not reach the car, and tapping the network in the car's Wi-Fi
 * settings did nothing (it is the network the radio is already on). Switching Wi-Fi off and on fixed it at once.
 * Carkit took the association for a connection and did nothing.
 *
 * The rule. While Carkit holds Wi-Fi at home (WifiRules' existing rules: plugged in at home, or "even when not
 * plugged in"), the link is read every CHECK_MS (every CHECK_SUSPECT_MS while something is wrong). It is STUCK when
 * for STUCK_MS in a row
 *   - Wi-Fi is on, and the radio is with the home network or on its way to it (supplicant COMPLETED, ASSOCIATING,
 *     ASSOCIATED, AUTHENTICATING, FOUR_WAY_HANDSHAKE or GROUP_HANDSHAKE; the home name, or a name Android hides), and
 *   - Android has no Wi-Fi network that is CONNECTED with an IPv4 address.
 * A switch-off of Wi-Fi, a disconnection or a working link ends the count. Nothing is done while Android Auto has the
 * radio (hotspot, or the car out of P with the Android Auto rule).
 *
 * The repair, one step at a time, each logged:
 *   1. disconnect, and 2 s later reconnect (WifiManager.disconnect and reconnect; allowed to target SDK 28);
 *   2. still stuck STUCK_MS later: Wi-Fi off, and on again 3 s later (setWifiEnabled; target SDK 28 may, both ways);
 *   3. after that the same off and on, but not sooner than 1 min, 2 min, 5 min after the previous step, then every
 *      5 min, for as long as Wi-Fi is held at home and stays stuck. Never given up while wanted.
 * A working link (CONNECTED with IPv4) ends the episode: the next stuck connection starts again at step 1.
 *
 * Internet validation is NOT a reason to repair: a home network may have no internet (the router's line down), and
 * then the laptop and ADB still work over it; switching Wi-Fi off and on would not bring the internet back and would
 * cut what does work. It is shown in the status and logged once after VALIDATION_NOTE_MS, nothing more. Today's
 * failure did not need it: the network never got as far as CONNECTED.
 *
 * Never against the car: the watch runs only while WifiRules holds Wi-Fi at home; it is stopped when Android
 * announces the shutdown (no switch-on then, even in the middle of an off-and-on) and at the unplug (an off-and-on
 * in progress is finished then: Wi-Fi is switched back on, as it was). A switch-off by the car is not a stuck
 * connection: WifiRules' own switch-on-again rule answers it, unchanged.
 */
public final class StuckWatch {
    /** How long "associated without an IPv4 address" counts as normal (DHCP takes well under 5 s at home). */
    public static final long STUCK_MS = 25_000;
    /** With no network this long (Wi-Fi on), the count starts again; a shorter gap is Android trying again. */
    public static final long NOT_JOINED_GRACE_MS = 15_000;
    /** The link is read this often while it works, and this often while something is wrong. */
    public static final long CHECK_MS = 10_000, CHECK_SUSPECT_MS = 5_000;
    /** Step 1: between the disconnect and the reconnect. Step 2 and later: Wi-Fi off this long. */
    public static final long RECONNECT_GAP_MS = 2_000, OFF_MS = 3_000;
    /** The least time from one off-and-on to the next (after step 2): 1 min, 2 min, 5 min, then every 5 min. */
    public static final long[] BACKOFF_MS = { 60_000, 120_000, 300_000 };
    /** Connected with an address, but Android's internet check has not passed this long: logged once, nothing done. */
    public static final long VALIDATION_NOTE_MS = 10 * 60_000;

    public static final String T_CHECK = "wifi-stuck-check", T_STEP = "wifi-stuck-step";

    /** status().state */
    public static final String OFF = "off", SWITCHED_OFF = "switched-off", NO_READER = "cannot-read", OK = "ok", NOT_JOINED = "not-joined",
            WIFI_OFF = "wifi-off", RADIO_ELSEWHERE = "android-auto", NO_IP = "no-ip", REPAIRING = "repairing", WAITING = "waiting";

    /** The Wi-Fi link as Android has it, read by WifiModule (or played by a test). */
    public static final class Link {
        public boolean enabled;
        /** WifiInfo's supplicant state, by name (SupplicantState.name()): COMPLETED, ASSOCIATING, DISCONNECTED... */
        public String supplicant = "";
        /** WifiInfo's network name, "" when Android hides it from Carkit. */
        public String ssid = "";
        /** ConnectivityManager's Wi-Fi network: its number ("102"; "" when there is none), its state, IPv4 address. */
        public String network = "";
        public String state = "";
        public boolean connected;
        public String ipv4 = "";
        public boolean validated;

        public boolean up() { return enabled && connected && !ipv4.isEmpty(); }
        /** Is the radio with a network, or on its way to one? */
        public boolean joining() {
            switch (supplicant) {
                case "COMPLETED": case "ASSOCIATING": case "ASSOCIATED": case "AUTHENTICATING":
                case "FOUR_WAY_HANDSHAKE": case "GROUP_HANDSHAKE":
                    return true;
                default:
                    return false;
            }
        }

        public String text() {
            return "Wi-Fi " + (enabled ? "on" : "off") + ", supplicant " + (supplicant.isEmpty() ? "?" : supplicant)
                    + (ssid.isEmpty() ? "" : " with \"" + ssid + "\"")
                    + "; Android's Wi-Fi network " + (network.isEmpty() ? "none" : network + " " + (state.isEmpty() ? "?" : state)
                    + ", IPv4 " + (ipv4.isEmpty() ? "none" : ipv4) + (connected ? (validated ? ", internet check passed" : ", internet check not passed") : ""));
        }
    }

    /** What the watch needs; WifiRules.Host gives all of it. */
    public interface Host {
        /** null: the link cannot be read (then the watch does nothing at all). */
        Link link();
        boolean disconnect();
        void reconnect();
        boolean setWifiEnabled(boolean on);
        boolean wifiEnabled();
        /** Does Android Auto have, or want, the radio (its hotspot, or the car out of P with the AA rule)? */
        boolean radioElsewhere();
        long now();
        void later(String timer, long delayMs);
        void cancel(String timer);
        void log(String line);
    }

    public static final class Status {
        public String state = OFF;
        /** Since when (host clock) the link is without an address while joined; 0 when it is not. */
        public long noIpForMs;
        /** Repair steps in the current episode, and in all since the app started. */
        public int steps, stepsTotal, recovered;
        public String lastStep = "", lastStepAt = "";
        /** The wait before the next step may be taken (0: none planned, or only the 25 s rule). */
        public long nextStepInMs;
        public Link link;
    }

    private static final long NONE = Long.MIN_VALUE;

    private final Host host;
    private boolean active, stepping, offStep, validationNoted;
    private String home = "";
    private String state = OFF;
    /** Since when the link is joined without an address (NONE: it is not); the same for "not validated". */
    private long noIpSince = NONE, unvalidatedSince = NONE, notJoinedSince = NONE;
    private long nextStepAt, lastStepAtMs, episodeStart;
    private int steps, stepsTotal, recovered;
    private String lastStep = "";
    private Link last;

    public StuckWatch(Host host) { this.host = host; }

    /** WifiRules holds Wi-Fi at home: start watching. */
    public void start(String homeName) {
        home = homeName == null ? "" : homeName;
        if (active) return;
        Link l = host.link();
        if (l == null) { state = NO_READER; return; }        // nothing to read (tests of other rules, or no ConnectivityManager)
        active = true;
        resetEpisode();
        state = OK;
        check();
    }

    /**
     * Wi-Fi is no longer held. finish: an off-and-on in progress is finished (Wi-Fi switched on again, as it was
     * before the step); false at the shutdown: nothing is switched on while the head unit shuts down.
     */
    public void stop(boolean finish, String why) {
        if (!active) return;
        active = false;
        host.cancel(T_CHECK);
        host.cancel(T_STEP);
        if (stepping && offStep) {
            if (finish && !host.wifiEnabled()) {
                boolean ok = host.setWifiEnabled(true);
                host.log("stuck-connection watch: " + why + " in the middle of an off-and-on: Wi-Fi switched back on, as it was" + (ok ? "" : ": REFUSED by the system"));
            } else if (!finish) {
                host.log("stuck-connection watch: " + why + " in the middle of an off-and-on: Wi-Fi is left off (nothing is switched on during a shutdown)");
            }
        }
        stepping = offStep = false;
        noIpSince = unvalidatedSince = NONE;
        state = OFF;
    }

    /** True while the watch itself has switched Wi-Fi off (WifiRules does not answer that switch-off). */
    public boolean switchingOff() { return active && stepping && offStep; }

    public boolean active() { return active; }

    /** Did the watch take a repair step less than ms ago? (WifiRules' own off-and-on then waits: no double switching.) */
    public boolean actedWithin(long ms) { return active && steps > 0 && host.now() - lastStepAtMs < ms; }

    /** A word for the log after "connected to home": nothing when the link works or cannot be read. */
    public String linkNote() {
        Link l = host.link();
        if (l == null || l.up() || !l.joining()) return "";
        return " (associated only so far: " + l.text() + (active ? "; the stuck-connection watch repairs it if that lasts " + (STUCK_MS / 1000) + " s" : "") + ")";
    }

    public void onTimer(String timer) {
        if (!active) return;
        if (T_CHECK.equals(timer)) check();
        else if (T_STEP.equals(timer)) stepDone();
    }

    /**
     * Android reported a change. wifiSwitched (Wi-Fi switched on or off, by the car or by hand): whatever comes next
     * is a new association with its own STUCK_MS. A lost connection alone does not start the count again: Android
     * itself drops an association that gets no address and tries again (seen on the emulator with DHCP blocked), and
     * that loop is a stuck connection too. Not during the watch's own steps.
     */
    public void linkChanged(boolean wifiSwitched) {
        if (!active || stepping) return;
        if (wifiSwitched) noIpSince = NONE;
        check();
    }

    /** Reads the link now. */
    public void check() {
        if (!active) return;
        host.cancel(T_CHECK);
        if (stepping) { later(CHECK_SUSPECT_MS); return; }
        long now = host.now();
        Link l = host.link();
        last = l;
        if (l == null) { state = NO_READER; later(CHECK_MS); return; }
        if (l.up()) {
            if (steps > 0) {
                recovered++;
                host.log("stuck-connection watch: Wi-Fi works again: Android's network " + l.network + " is CONNECTED with " + l.ipv4 + ", "
                        + secs(now - lastStepAtMs) + " after step " + steps + " (" + lastStep + "), " + secs(now - episodeStart) + " after the connection was found stuck");
            } else if (noIpSince != NONE && now - noIpSince >= CHECK_SUSPECT_MS) {
                host.log("stuck-connection watch: the address came after " + secs(now - noIpSince) + " without a repair (" + l.ipv4 + ")");
            }
            resetEpisode();
            state = OK;
            noteValidation(l, now);
            later(CHECK_MS);
            return;
        }
        unvalidatedSince = NONE;
        validationNoted = false;
        String why = !l.enabled ? WIFI_OFF : host.radioElsewhere() ? RADIO_ELSEWHERE : !l.joining() || !homeOrHidden(l) ? NOT_JOINED : null;
        boolean between = l.enabled && !l.joining() && NOT_JOINED.equals(why);
        if (!between) notJoinedSince = NONE;
        else if (notJoinedSince == NONE) notJoinedSince = now;
        if (why != null) {
            // Not a stuck connection: Wi-Fi off (WifiRules switches it on again), Android Auto has the radio, or not
            // with the home network (WifiRules' 60 s rule). The count of the next association starts from 0; but a
            // gap between two associations shorter than NOT_JOINED_GRACE_MS (Android trying again) keeps the count.
            if (!between || now - notJoinedSince >= NOT_JOINED_GRACE_MS) noIpSince = NONE;
            state = why;
            later(l.enabled ? CHECK_SUSPECT_MS : CHECK_MS);
            return;
        }
        if (noIpSince == NONE) noIpSince = now;
        long stuck = now - noIpSince;
        if (stuck < STUCK_MS) {
            state = NO_IP;
            later(Math.min(CHECK_SUSPECT_MS, STUCK_MS - stuck));
            return;
        }
        if (now < nextStepAt) {
            state = WAITING;
            later(Math.min(CHECK_MS, nextStepAt - now));
            return;
        }
        repair(l, now, stuck);
    }

    public Status status() {
        Status s = new Status();
        long now = host.now();
        s.state = state;
        s.noIpForMs = active && noIpSince != NONE ? now - noIpSince : 0;
        s.steps = steps;
        s.stepsTotal = stepsTotal;
        s.recovered = recovered;
        s.lastStep = lastStep;
        s.nextStepInMs = active && steps > 0 && nextStepAt > now ? nextStepAt - now : 0;
        s.link = last;
        return s;
    }

    /** The least wait from step n (1 = the reconnect, 2 = the first off-and-on) to the next step. */
    public static long waitAfterStep(int n) {
        if (n <= 1) return 0;                    // step 2 comes as soon as it is stuck again for STUCK_MS
        return BACKOFF_MS[Math.min(n - 2, BACKOFF_MS.length - 1)];
    }

    // ------------------------------------------------------------------

    private void repair(Link l, long now, long stuck) {
        if (steps == 0) episodeStart = now;
        steps++;
        stepsTotal++;
        lastStepAtMs = now;
        nextStepAt = now + waitAfterStep(steps);
        noIpSince = NONE;                       // the next association gets its own STUCK_MS
        String found = "Wi-Fi is stuck: " + l.text() + ", for " + secs(stuck) + ". ";
        state = REPAIRING;
        stepping = true;                        // (set before the call: Android's answer must not start a check)
        if (steps == 1) {
            lastStep = "disconnect and reconnect";
            offStep = false;
            if (host.disconnect()) {
                host.log("stuck-connection watch: " + found + "Step 1: disconnect, and reconnect in " + secs(RECONNECT_GAP_MS));
                host.later(T_STEP, RECONNECT_GAP_MS);
                return;
            }
            host.log("stuck-connection watch: " + found + "Step 1: the disconnect was REFUSED by the system; switching Wi-Fi off and on instead");
            found = "";
            steps++;                           // go on with step 2 now
            stepsTotal++;
            nextStepAt = now + waitAfterStep(steps);
        }
        lastStep = "Wi-Fi off and on";
        offStep = true;
        if (!host.setWifiEnabled(false)) {
            stepping = offStep = false;
            state = WAITING;
            if (nextStepAt < now + STUCK_MS) nextStepAt = now + STUCK_MS;
            host.log("stuck-connection watch: " + found + "Step " + steps + ": switching Wi-Fi off was REFUSED by the system; tried again in "
                    + WifiRules.duration(nextStepAt - now));
            later(CHECK_MS);
            return;
        }
        host.log("stuck-connection watch: " + found + "Step " + steps + ": Wi-Fi switched off, on again in " + secs(OFF_MS)
                + " (if it stays stuck, the next off-and-on in " + WifiRules.duration(waitAfterStep(steps)) + " at the earliest; the waits are 1, 2, 5 min, then every 5 min)");
        host.later(T_STEP, OFF_MS);
    }

    private void stepDone() {
        boolean wasOff = offStep;
        stepping = offStep = false;
        if (wasOff) {
            if (host.radioElsewhere()) {
                host.log("stuck-connection watch: not switching Wi-Fi on again: Android Auto has the radio now");
            } else {
                boolean ok = host.setWifiEnabled(true);
                if (ok) host.reconnect();
                host.log("stuck-connection watch: Wi-Fi switched on again" + (ok ? "; asked to reconnect to \"" + home + "\"" : ": REFUSED by the system"));
            }
        } else {
            host.reconnect();
            host.log("stuck-connection watch: asked Wi-Fi to reconnect to \"" + home + "\"");
        }
        noIpSince = NONE;
        state = NO_IP;
        later(CHECK_SUSPECT_MS);
    }

    private void noteValidation(Link l, long now) {
        if (l.validated) { unvalidatedSince = NONE; validationNoted = false; return; }
        if (unvalidatedSince == NONE) unvalidatedSince = now;
        if (!validationNoted && now - unvalidatedSince >= VALIDATION_NOTE_MS) {
            validationNoted = true;
            host.log("stuck-connection watch: connected to \"" + home + "\" with " + l.ipv4 + ", but Android's internet check has not passed for "
                    + WifiRules.duration(VALIDATION_NOTE_MS) + ": left as it is (a home network may have no internet; your computer and ADB work without it)");
        }
    }

    private boolean homeOrHidden(Link l) {
        return l.ssid == null || l.ssid.isEmpty() || "<unknown ssid>".equals(l.ssid) || WifiRules.same(l.ssid, home);
    }

    private void resetEpisode() {
        steps = 0;
        noIpSince = NONE;
        nextStepAt = 0;
        lastStep = "";
        episodeStart = 0;
    }

    private void later(long ms) { host.later(T_CHECK, Math.max(500, ms)); }

    private static String secs(long ms) {
        return ms < 120_000 ? Math.round(ms / 1000.0) + " s" : (ms / 60_000) + " min " + Math.round((ms % 60_000) / 1000.0) + " s";
    }
}

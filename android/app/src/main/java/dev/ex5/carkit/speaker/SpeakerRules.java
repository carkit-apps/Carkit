package dev.ex5.carkit.speaker;

/**
 * The Loudspeaker's rules (no Android in here: desk-tested). The work itself (SSH, the microphone, the cluster) is
 * done by the Host, on threads of its own; it reports back with {@link #onStage}, {@link #onLive}, {@link #onFailed}
 * and {@link #onEnded}.
 *
 * States: off, connecting, starting, live, stopping. A talk:
 *   - starts only up to the speed set (0.11.0; as it comes: {@link #STAND_KMH} km/h, the car stands still), or, with
 *     the speed not known, in P. Not at all without the car's values (gear and speed both unknown), and not without
 *     the microphone permission. While talking, AVAS (the pedestrian warning sound) is paused on the cluster;
 *   - stops when the car goes faster than that (or the speed is not known and not in P, or the connection to the
 *     car is lost), after the most time (maxSec), when the screen is left, when switched off, and on any failure;
 *   - 0.11.0: with the car's sound (setMusic) there is no most time, and leaving the screen does not end it;
 *   - a start that hangs (no "live" after START_TIMEOUT_MS) is ended as a failure;
 *   - a stop is always asked of the host, also after a failure: the cluster's guard gives AVAS back by itself, but
 *     Carkit asks at once instead of waiting for it.
 */
public final class SpeakerRules {
    public static final float STAND_KMH = 2f;
    public static final long START_TIMEOUT_MS = 25_000;
    public static final String OFF = "off", CONNECTING = "connecting", STARTING = "starting", LIVE = "live", STOPPING = "stopping";

    public interface Host {
        /** Connect, start the cluster's side, the stream and the microphone. Reports back on the rules' thread. */
        void begin();
        /** End all of it and give AVAS back (also when begin() failed half-way). Reports onEnded. */
        void end(String why);
        void log(String text);
    }

    public static final class Status {
        public String state = OFF;
        public String stage = "";
        public long since;
        public long liveSince;
        public String lastStop = "";
        public String lastError = "";
        public long lastErrorAt;
        public String refused = "";
        public int talks;
        public String gear = "";
        public float speedKmh = Float.NaN;
        public boolean carKnown;
    }

    private final Host host;
    private int maxSec = 120;
    private float stopKmh = STAND_KMH;
    private boolean music;
    private boolean micAllowed = true;
    private final Status s = new Status();
    private boolean failedThisTalk;

    public SpeakerRules(Host host) { this.host = host; }

    public void setMaxSec(int sec) { maxSec = Math.max(10, Math.min(600, sec)); }
    public int maxSec() { return maxSec; }
    /** The speed (km/h) above which AVAS gets its speaker back; never under STAND_KMH. */
    public void setStopKmh(float kmh) { stopKmh = Math.max(STAND_KMH, kmh); }
    public float stopKmh() { return stopKmh; }
    /** The car's sound plays (alone or with the microphone): set before talk(true). */
    public void setMusic(boolean on) { if (!busy()) music = on; }
    public boolean music() { return music; }
    public void setMicAllowed(boolean on) { micAllowed = on; }

    public boolean active() { return CONNECTING.equals(s.state) || STARTING.equals(s.state) || LIVE.equals(s.state); }
    public boolean busy() { return active() || STOPPING.equals(s.state); }

    /** Why a talk cannot start now, or "" when it can. */
    public String blockReason() {
        if (!micAllowed) return "No permission to use the microphone";
        if (!s.carKnown || (s.gear.isEmpty() && Float.isNaN(s.speedKmh))) return "The car's gear and speed are not known (no connection to the car)";
        if (!Float.isNaN(s.speedKmh)) {
            if (s.speedKmh > stopKmh) return stopKmh <= STAND_KMH ? "Only while the car stands still" : "Only up to " + Math.round(stopKmh) + " km/h";
            return "";
        }
        if (!"P".equals(s.gear)) return "Only in P (the speed is not known)";
        return "";
    }

    /** Why a talk in progress must end now, or "". */
    private String moveReason() {
        if (!s.carKnown) return "the connection to the car was lost";
        if (!Float.isNaN(s.speedKmh)) return s.speedKmh <= stopKmh ? "" : stopKmh <= STAND_KMH ? "the car moves (" + Math.round(s.speedKmh) + " km/h)"
                : "faster than " + Math.round(stopKmh) + " km/h (" + Math.round(s.speedKmh) + " km/h)";
        if (!"P".equals(s.gear)) return s.gear.isEmpty() ? "the car's gear and speed are not known" : "left P (" + s.gear + ") with the speed not known";
        return "";
    }

    /** The Talk button (on = start, off = stop). True when a start was begun. */
    public boolean talk(boolean on, long now, String who) {
        if (on) {
            if (active()) return false;
            if (STOPPING.equals(s.state)) { s.refused = "Still stopping the last talk"; host.log("talk refused: still stopping the last talk"); return false; }
            String why = blockReason();
            if (!why.isEmpty()) {
                s.refused = why;
                host.log("talk refused (" + who + "): " + why);
                return false;
            }
            s.refused = "";
            s.state = CONNECTING;
            s.stage = "connecting to the cluster";
            s.since = now;
            s.liveSince = 0;
            s.talks++;
            failedThisTalk = false;
            host.log("talk " + s.talks + " starts (" + who + "): gear " + (s.gear.isEmpty() ? "?" : s.gear) + ", speed "
                    + (Float.isNaN(s.speedKmh) ? "?" : Math.round(s.speedKmh * 10) / 10f + " km/h") + (music ? ", the car's sound" : ", at most " + maxSec + " s") + ", up to " + Math.round(stopKmh) + " km/h");
            host.begin();
            return true;
        }
        if (active()) stop(now, "switched off (" + who + ")");
        return false;
    }

    /** The screen with the Talk button was left (another page, another app, the screen off). */
    public void screenLeft(long now) { if (active() && !music) stop(now, "the screen was left"); }

    /** The car's gear ("P", "R", "N", "D" or "") and speed (km/h, NaN = not known); known = connected to the car. */
    public void drive(String gear, float speedKmh, boolean known, long now) {
        s.gear = gear == null ? "" : gear;
        s.speedKmh = speedKmh;
        s.carKnown = known;
        if (active()) {
            String why = moveReason();
            if (!why.isEmpty()) stop(now, why);
        }
    }

    /** Once a second. */
    public void tick(long now) {
        if (LIVE.equals(s.state) && !music && now - s.liveSince >= maxSec * 1000L) stop(now, "the most time (" + maxSec + " s) is up");
        else if ((CONNECTING.equals(s.state) || STARTING.equals(s.state)) && now - s.since >= START_TIMEOUT_MS) fail(now, "the start took longer than " + START_TIMEOUT_MS / 1000 + " s");
    }

    // ---- what the host reports

    public void onStage(String stage, long now) {
        if (!active()) return;
        s.state = STARTING;
        s.stage = stage;
    }

    public void onLive(long now) {
        if (!active()) return;
        s.state = LIVE;
        s.stage = "live";
        s.liveSince = now;
        host.log("live: speaking through the outside speaker");
    }

    public void onFailed(String why, long now) {
        if (!active()) {
            if (STOPPING.equals(s.state)) { s.lastError = why; s.lastErrorAt = now; }
            return;
        }
        fail(now, why);
    }

    public void onEnded(String how, long now) {
        if (!STOPPING.equals(s.state) && !active()) return;
        s.state = OFF;
        s.stage = "";
        s.since = now;
        s.liveSince = 0;
        if (how != null && !how.isEmpty()) host.log("ended: " + how);
    }

    private void fail(long now, String why) {
        failedThisTalk = true;
        s.lastError = why;
        s.lastErrorAt = now;
        stop(now, "failed: " + why);
    }

    private void stop(long now, String why) {
        long talked = LIVE.equals(s.state) ? (now - s.liveSince) / 1000 : 0;
        s.state = STOPPING;
        s.stage = "stopping";
        s.since = now;
        s.lastStop = why;
        host.log("stop: " + why + (talked > 0 ? " (after " + talked + " s live)" : ""));
        host.end(why);
    }

    public Status status() {
        Status c = new Status();
        c.state = s.state; c.stage = s.stage; c.since = s.since; c.liveSince = s.liveSince; c.lastStop = s.lastStop;
        c.lastError = s.lastError; c.lastErrorAt = s.lastErrorAt; c.refused = s.refused; c.talks = s.talks;
        c.gear = s.gear; c.speedKmh = s.speedKmh; c.carKnown = s.carKnown;
        return c;
    }

    /** Seconds left of this talk (0 when not live). */
    public long secondsLeft(long now) {
        if (!LIVE.equals(s.state) || music) return 0;
        return Math.max(0, (maxSec * 1000L - (now - s.liveSince) + 999) / 1000);
    }

    public boolean failedThisTalk() { return failedThisTalk; }
}

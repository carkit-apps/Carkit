package dev.ex5.carkit.ambient;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/**
 * The rules of "Ambient lights", with no Android in them (AmbientModule is the Android side). Two functions, each
 * off by default:
 *
 *   - "On from sunset to sunrise" (the window): the light is switched on at the start of the window (sunset minus
 *     `beforeMin` minutes) and off at its end (sunrise plus `afterMin` minutes). The module hands in a sky whose
 *     "night" is the window, the offsets already applied.
 *   - "On when the headlamps come on" (HEADLIGHTS_STATE = 1): switched on when the headlamps come on. When they go off
 *     it is switched off again only if Carkit switched it on for them and it is not inside the window.
 *
 * It acts at moments only, one write per moment at most, never on a timer of its own:
 *   - transitions: the window's start and end, the headlamps coming on or going off. A change by hand is forgotten
 *     at a transition;
 *   - looks: the app starting (the head unit starting), the display waking up, a function being switched on. A look
 *     sets the light as it should be, unless it was changed by hand since the last transition.
 * A change the car makes on its own right after a moment is looked at once more, then taken as "by hand". When the car
 * puts the light back right after Carkit's write MAX_REVERTS times since the app started, Carkit stops writing and
 * says so, until a function is switched off and on.
 */
public final class AmbientRules {
    public static final int UNKNOWN = Integer.MIN_VALUE;
    /** After a moment, this long a change is the car's own doing (the display waking up, the car starting). */
    public static final long SETTLE_MS = 15_000;
    /** After a write, this long the value coming back is Carkit's own. */
    public static final long ECHO_MS = 10_000;
    /** How long a moment waits for the car to send the light's state before saying it has not. */
    public static final long VALUE_WAIT_MS = 30_000;
    /** The car putting the light back this often right after Carkit's write: Carkit stops. */
    public static final int MAX_REVERTS = 3;
    /** HEADLIGHTS_STATE's "on". 0 is off and 2 daytime running lights, which do not count. */
    public static final int HEADLAMPS_ON = 1;

    public static final String T_VALUE_WAIT = "ambient-value-wait";

    public interface Host {
        long wall();
        /** Milliseconds since the head unit started, counting sleep. */
        long elapsed();
        /** Hands the light's new state (0 or 1) to the car. False when it could not be handed over. */
        boolean sendLamp(int value);
        void log(String line);
        void save(Saved saved);
        void later(String timer, long delayMs);
        void cancel(String timer);
    }

    public static final class Config {
        /** "On from sunset to sunrise". */
        public boolean window = false;
        /** Minutes before sunset it comes on, and after sunrise it goes off (negative: after sunset, before sunrise). */
        public int beforeMin = 0, afterMin = 0;
        /** "On when the headlamps come on". */
        public boolean headlamps = false;

        boolean any() { return window || headlamps; }
    }

    /** What survives a restart. */
    public static final class Saved {
        /** Which window or day the "by hand" belongs to. */
        public String periodKey = "";
        public boolean manual;
        public long manualAt;
        /** Carkit switched it on because the headlamps came on (so it switches it off when they go off). */
        public boolean onByHeadlamps;
    }

    /** Inside or outside the window at a moment, and since and until when. */
    public static final class Phase {
        public boolean known;
        /** Outside the window ("day"). */
        public boolean day;
        /** Names the window or day this moment is in: the transition that began it. */
        public String key = "";
        public long startedAt, nextAt;
        /** Where the times come from, for the log. */
        public String source = "";

        public static Phase unknown(String why) {
            Phase p = new Phase();
            p.source = why;
            return p;
        }

        /**
         * From a list of transitions in time order (rise = the window ends, set = the window starts). Before the first
         * one it is the opposite of it. With none at all (polar day or night), `polarDay` says which; null when even
         * that is unknown.
         */
        public static Phase from(List<SunCalc.Event> events, long now, Boolean polarDay, String source) {
            Phase p = new Phase();
            p.source = source;
            SunCalc.Event last = null, next = null;
            for (SunCalc.Event e : events) {
                if (e.at <= now) last = e;
                else if (next == null) next = e;
            }
            if (last != null) {
                p.known = true;
                p.day = last.rise;
                p.key = (last.rise ? "day@" : "night@") + last.at;
                p.startedAt = last.at;
            } else if (next != null) {
                p.known = true;
                p.day = !next.rise;
                p.key = (p.day ? "day-before@" : "night-before@") + next.at;
            } else if (polarDay != null) {
                p.known = true;
                p.day = polarDay;
                p.key = polarDay ? "midnight-sun" : "polar-night";
            } else {
                p.source = source + " (no sunrise or sunset known)";
            }
            p.nextAt = next != null ? next.at : 0;
            return p;
        }
    }

    /** Where the window comes from (the place and the date with the offsets, or a test's list). */
    public interface Sky {
        Phase at(long wall);
    }

    public static final class Status {
        public boolean connected;
        public int lamp = UNKNOWN, headlights = UNKNOWN;
        public Phase phase = Phase.unknown("");
        public boolean manual, onByHeadlamps, stopped;
        public long manualAt;
        public int writes, reverts;
        public long lastWriteAt;
        public int lastWriteValue = UNKNOWN;
    }

    private final Host host;
    private final Saved saved;
    private Config config;
    private Sky sky;
    private boolean connected;
    private int lamp = UNKNOWN, headlights = UNKNOWN;
    private String pendingCheck, lastReason = "the last look";
    private boolean pendingTransition;
    private long settleUntil = Long.MIN_VALUE, echoUntil = Long.MIN_VALUE;
    private int echoValue = UNKNOWN;
    private boolean wroteThisCheck, stopped;
    private int writes, reverts;
    private long lastWriteAt, lastWriteElapsed = Long.MIN_VALUE;
    private int lastWriteValue = UNKNOWN;
    private String lastNote = "";
    private TimeZone zone = TimeZone.getDefault();

    public AmbientRules(Host host, Config config, Saved saved, Sky sky) {
        this.host = host;
        this.config = config;
        this.saved = saved;
        this.sky = sky;
    }

    /** For the desk tests: the time zone the log's clock times are written in. */
    public void setZone(TimeZone zone) { this.zone = zone; }

    public void start() {
        Phase p = sky.at(host.wall());
        host.log("started: " + configText(config) + "; " + phaseText(p)
                + (saved.manual && p.key.equals(saved.periodKey) ? "; changed by hand at " + clock(saved.manualAt) + ", left alone until " + nextText(p) : ""));
        if (config.any()) checkPoint("the app started", false);
    }

    public void onConnected() { connected = true; }

    public void onDisconnected() {
        connected = false;
        lamp = UNKNOWN;
        headlights = UNKNOWN;
    }

    public void setConfig(Config c) {
        if (applyConfig(c)) checkPoint("the settings were changed", false);
    }

    /**
     * 0.6.1: new settings and the window they make, as one moment (one look, at most one write). Before, the service
     * applied the settings first, judged on the window of the OLD settings (the old offsets, or the sun instead of
     * the times the emulator test gives), and then the new window, also judged: two looks for one change, and with
     * the car's echo not back yet, the same value could be written twice, or the old window's value first and the
     * new one's after it. (Found through the emulator test, which failed when run after the real sunset.)
     */
    public void update(Config c, Sky s) {
        boolean byConfig = applyConfig(c);
        Phase before = sky.at(host.wall());
        sky = s;
        Phase after = s.at(host.wall());
        host.log("times: " + phaseText(after));
        boolean byTimes = after.known && !after.key.equals(before.key) && config.window;
        if (byConfig) checkPoint("the settings were changed", false);
        else if (byTimes) checkPoint("the times changed", false);
    }

    /** Takes the settings; true when they call for a look. */
    private boolean applyConfig(Config c) {
        Config was = config;
        config = c;
        boolean windowChanged = was.window != c.window || (c.window && (was.beforeMin != c.beforeMin || was.afterMin != c.afterMin));
        if (!windowChanged && was.headlamps == c.headlamps) return false;
        host.log("settings: " + configText(c));
        boolean switchedOn = (c.window && !was.window) || (c.headlamps && !was.headlamps);
        if (switchedOn && stopped) {
            stopped = false;
            reverts = 0;
            host.log("switched on again: Carkit writes the ambient light again");
        }
        if (!c.headlamps && saved.onByHeadlamps) {
            saved.onByHeadlamps = false;
            host.save(saved);
        }
        return switchedOn || (c.window && windowChanged);
    }

    /** The place, the offsets (or the test's list) changed: a new look if that moves into another window or day. */
    public void setSky(Sky s) {
        Phase before = sky.at(host.wall());
        sky = s;
        Phase after = s.at(host.wall());
        host.log("times: " + phaseText(after));
        if (after.known && !after.key.equals(before.key) && config.window) checkPoint("the times changed", false);
    }

    public Phase phase() { return sky.at(host.wall()); }

    /** The alarm at the window's start or end. */
    public void onTransition() {
        Phase p = sky.at(host.wall());
        if (!config.window) return;
        checkPoint(p.known ? (p.day ? "the window's end (sunrise)" : "the window's start (sunset)") : "a sunrise or sunset alarm", true);
    }

    public void onDisplayOn() { if (config.any()) checkPoint("the display woke up", false); }

    public void onTimer(String timer) {
        if (T_VALUE_WAIT.equals(timer) && pendingCheck != null) {
            note("nolamp", "the car has not sent the ambient light's state (0x21207164)" + (connected ? "" : ": no connection to the car")
                    + "; nothing done yet (" + pendingCheck + ")");
        }
    }

    /** The car sent HEADLIGHTS_STATE. */
    public void onHeadlights(int value) {
        int prev = headlights;
        headlights = value;
        boolean on = value == HEADLAMPS_ON;
        if (prev == UNKNOWN) {
            host.log("car: headlights " + headlightText(value));
            if (on && config.headlamps) checkPoint("the headlamps are on", false);
            return;
        }
        if (value == prev) return;
        boolean wasOn = prev == HEADLAMPS_ON;
        host.log("car: headlights " + headlightText(value) + " (were " + headlightText(prev) + ")");
        if (on == wasOn || !config.headlamps) return;
        if (on) {
            checkPoint("the headlamps came on", true);
            return;
        }
        // The headlamps went off.
        if (!saved.onByHeadlamps) {
            host.log("the headlamps went off: the ambient light was not switched on by Carkit for them, left as it is");
            return;
        }
        saved.onByHeadlamps = false;
        host.save(saved);
        Phase p = sky.at(host.wall());
        if (config.window && p.known && !p.day) {
            host.log("the headlamps went off: inside the sunset-to-sunrise window, so the ambient light stays on");
            return;
        }
        settleUntil = host.elapsed() + SETTLE_MS;
        wroteThisCheck = false;
        lastReason = "the headlamps went off";
        if (stopped) {
            host.log("the headlamps went off: Carkit has stopped writing the ambient light (see above), left as it is");
            return;
        }
        if (lamp == 0) {
            host.log("the headlamps went off: the ambient light is already off");
            return;
        }
        write(0, "the headlamps went off (Carkit had switched it on for them)" + (config.window ? ", outside the window" : ""));
    }

    /** The car sent the ambient light's state (0 = off, 1 = on). */
    public void onLamp(int value) {
        int v = value != 0 ? 1 : 0;
        int prev = lamp;
        lamp = v;
        if (prev == UNKNOWN) {
            host.log("car: ambient light " + onOff(v));
            if (pendingCheck != null) runCheck();
            return;
        }
        if (v == prev) return;
        long now = host.elapsed();
        if (v == echoValue && now <= echoUntil) {
            echoValue = UNKNOWN;
            host.log("car: ambient light " + onOff(v) + " (as Carkit asked)");
            return;
        }
        Phase p = sky.at(host.wall());
        boolean afterOurWrite = lastWriteValue != UNKNOWN && v != lastWriteValue && now - lastWriteElapsed <= SETTLE_MS + ECHO_MS;
        if (afterOurWrite) {
            reverts++;
            if (reverts >= MAX_REVERTS && !stopped) {
                stopped = true;
                markManual(p, "STOPPED: the car put the ambient light back to " + onOff(v) + " right after Carkit's write, " + reverts
                        + " times since the app started. Carkit no longer writes it, until a function is switched off and on.");
                return;
            }
        }
        if (now <= settleUntil) {
            if (!wroteThisCheck) {
                host.log("car: ambient light " + onOff(v) + ", changed by the car right after " + lastReason);
                checkPoint("the car changed it", false);
                settleUntil = now;     // one more look, not a series
                return;
            }
            markManual(p, "car: ambient light " + onOff(v) + " again right after Carkit switched it " + onOff(lastWriteValue)
                    + ": the car (or another app) wants it so (" + reverts + " of " + MAX_REVERTS + " before Carkit stops), left alone until " + nextText(p));
            return;
        }
        markManual(p, "car: ambient light " + onOff(v) + ", switched by hand (or by another app): left alone until " + nextText(p));
    }

    public Status status() {
        Status s = new Status();
        s.connected = connected;
        s.lamp = lamp;
        s.headlights = headlights;
        s.phase = sky.at(host.wall());
        s.manual = saved.manual && s.phase.key.equals(saved.periodKey);
        s.manualAt = saved.manualAt;
        s.onByHeadlamps = saved.onByHeadlamps;
        s.stopped = stopped;
        s.writes = writes;
        s.reverts = reverts;
        s.lastWriteAt = lastWriteAt;
        s.lastWriteValue = lastWriteValue;
        return s;
    }

    // ------------------------------------------------------------------ the rules

    private void checkPoint(String reason, boolean transition) {
        settleUntil = host.elapsed() + SETTLE_MS;
        wroteThisCheck = false;
        pendingCheck = reason;
        pendingTransition = transition;
        lastReason = reason;
        if (connected && lamp != UNKNOWN) {
            runCheck();
        } else {
            host.later(T_VALUE_WAIT, VALUE_WAIT_MS);
        }
    }

    private void runCheck() {
        String reason = pendingCheck;
        boolean transition = pendingTransition;
        pendingCheck = null;
        pendingTransition = false;
        host.cancel(T_VALUE_WAIT);
        if (reason == null || !config.any()) return;
        settleUntil = Math.max(settleUntil, host.elapsed() + SETTLE_MS);
        Phase p = sky.at(host.wall());
        if (p.known && !p.key.equals(saved.periodKey)) {
            boolean hadManual = saved.manual;
            saved.periodKey = p.key;
            saved.manual = false;
            saved.manualAt = 0;
            host.save(saved);
            if (hadManual) host.log("a new " + (p.day ? "day" : "window") + ": what was changed by hand before is no longer left alone");
        } else if (transition && saved.manual) {
            saved.manual = false;
            saved.manualAt = 0;
            host.save(saved);
            host.log(reason + ": what was changed by hand before is no longer left alone");
        }
        if (stopped) {
            note("stopped" + reason, reason + ": nothing done, Carkit has stopped writing the ambient light (the car kept putting it back)");
            return;
        }
        boolean lamps = config.headlamps && headlights == HEADLAMPS_ON;
        Integer want = null;
        String when;
        if (lamps) {
            want = 1;
            when = "the headlamps are on";
        } else if (config.window && p.known) {
            want = p.day ? 0 : 1;
            when = (p.day ? "outside the sunset-to-sunrise window" : "inside the sunset-to-sunrise window") + " (" + phaseShort(p) + ")";
        } else if (config.window) {
            note("nosky", reason + ": nothing done, the time of sunrise and sunset is not known (" + p.source + ")");
            return;
        } else {
            note("nothing" + reason + headlights, reason + ": the headlamps are " + headlightText(headlights) + ", nothing to do");
            return;
        }
        if (saved.manual && p.key.equals(saved.periodKey)) {
            note("manual" + p.key + reason, reason + ": " + when + "; ambient light " + onOff(lamp) + ", left alone: changed by hand at "
                    + clock(saved.manualAt) + ", until " + nextText(p));
            return;
        }
        if (lamp == want) {
            note("already" + p.key + reason + lamp, reason + ": " + when + ", ambient light already " + onOff(lamp) + ": nothing to do");
            return;
        }
        if (write(want, reason + ", " + when) && lamps) {
            saved.onByHeadlamps = true;
            host.save(saved);
        }
    }

    private boolean write(int want, String why) {
        if (!host.sendLamp(want)) {
            pendingCheck = lastReason;
            host.log(why + ": switching the ambient light " + onOff(want) + " could not be sent (no connection), tried again when the car answers");
            return false;
        }
        if (want == 0 && saved.onByHeadlamps) {
            saved.onByHeadlamps = false;
            host.save(saved);
        }
        wroteThisCheck = true;
        echoValue = want;
        echoUntil = host.elapsed() + ECHO_MS;
        writes++;
        lastWriteAt = host.wall();
        lastWriteElapsed = host.elapsed();
        lastWriteValue = want;
        lastNote = "";
        host.log("ambient light switched " + (want == 0 ? "OFF" : "ON") + ": " + why + " (sent: 0x21207164 = " + want + ")");
        return true;
    }

    private void markManual(Phase p, String line) {
        if (p.known) saved.periodKey = p.key;
        saved.manual = true;
        saved.manualAt = host.wall();
        saved.onByHeadlamps = false;
        host.save(saved);
        lastNote = "";
        host.log(line);
    }

    /** One line for a situation that lasts: written once, not again for as long as it stays the same. */
    private void note(String key, String line) {
        if (key.equals(lastNote)) return;
        lastNote = key;
        host.log(line);
    }

    // ------------------------------------------------------------------ text

    static String configText(Config c) {
        return "on from sunset to sunrise " + (c.window ? "on (" + c.beforeMin + " min before sunset to " + c.afterMin + " min after sunrise)" : "off")
                + ", on with the headlamps " + (c.headlamps ? "on" : "off");
    }

    private String phaseText(Phase p) {
        if (!p.known) return "sunrise and sunset not known (" + p.source + ")";
        return (p.day ? "outside" : "inside") + " the sunset-to-sunrise window (" + phaseShort(p) + "), " + p.source;
    }

    private String phaseShort(Phase p) {
        String since = p.startedAt != 0 ? (p.day ? "ended " : "began ") + clock(p.startedAt) : "";
        String next = p.nextAt != 0 ? (p.day ? "begins " : "ends ") + clock(p.nextAt) : (p.key.startsWith("midnight") || p.key.startsWith("polar") ? p.key.replace('-', ' ') : "");
        return since + (since.isEmpty() || next.isEmpty() ? "" : ", ") + next;
    }

    private String nextText(Phase p) {
        String lamps = config.headlamps ? "the headlamps change or " : "";
        if (!p.known || !config.window) return config.headlamps ? "the headlamps change" : "the next transition";
        return lamps + (p.nextAt != 0 ? "the window " + (p.day ? "begins" : "ends") + " at " + clock(p.nextAt) : "the next sunrise or sunset");
    }

    private String clock(long at) {
        if (at == 0) return "?";
        SimpleDateFormat f = new SimpleDateFormat(Math.abs(at - host.wall()) < 20 * 3_600_000L ? "HH:mm" : "d MMM HH:mm", Locale.US);
        f.setTimeZone(zone);
        return f.format(new Date(at));
    }

    public static String onOff(int v) { return v == UNKNOWN ? "unknown" : v != 0 ? "on" : "off"; }

    public static String headlightText(int v) {
        return v == UNKNOWN ? "unknown" : v == 0 ? "off (0)" : v == 1 ? "on (1)" : v == 2 ? "daytime running (2)" : "state " + v;
    }
}

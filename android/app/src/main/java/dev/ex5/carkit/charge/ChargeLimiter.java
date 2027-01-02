package dev.ex5.carkit.charge;

import java.util.Locale;

import dev.ex5.carkit.ha.ChargeStatus;
import dev.ex5.carkit.vhal.Proto;
import dev.ex5.carkit.vhal.Vhal;

/**
 * The charge limit's rules, with nothing of Android in them so that they can be tested on a desk
 * (app/src/test/.../ChargeLimiterTest.java).
 *
 * While the car is plugged in and charging on AC, and the battery has stayed at or above the limit for
 * REACH_HOLD_MS, it asks for one "stop AC charging". One stop per plug-in: if the driver starts charging again by
 * hand it is left alone until the car has been unplugged. It never asks for "start".
 * (0.5.0: that "left alone" is gone. Charging that starts again after a stop while the battery is at or
 * above the limit - HYSTERESIS_PCT is stopped again, at most MAX_RESTOPS times per plug-in, each logged; below that
 * the car may charge to the limit again, and is stopped there. The only overrides are "charge to 100 % next time" and
 * the full charge every N days.)
 *
 * A charge is left to run to 100 % when the driver asked for that once ("charge to 100 % next time") or when the
 * last 100 % is "full charge every N days" or more ago. That choice is made when the car is plugged in and holds
 * until it is unplugged, so that reaching 100 % does not end the charge on the spot.
 *
 * "AC charging switch = 0" stops the charge (proven on the car; on by default since 0.7.0). Its READING
 * says nothing about charging: the switch read 0 while the car was charging (plug 18, charge state 2, 1.6 kW).
 * Hence:
 *   - the stop is only sent when Config.sendStop is on (the page's "Test mode: don't stop" switches it off). While it is
 *     off, reaching the limit is logged once per plug-in as "WOULD send the stop", and nothing is written;
 *   - the switch's reading is never taken for "not charging" or "stopped". Whether a stop worked is judged from the
 *     charging power and current only (and the charge state is logged next to them, to learn its values), CONFIRM_MS
 *     after the stop: "the car stopped charging" or "NOT CONFIRMED" (since 0.5.0 as below).
 *
 * The first real stop (0.4.0): within 0.5 s the car sent charge state 0, the switch reading 1, then
 * charge state 25; after that NO power, current or voltage value came at all (before it, the current came about every
 * 60 s), and a dump of the car's values 4 minutes later showed all three with timestamps from before the stop; the battery stayed 98.0 %.
 * The car does not send zeros when it stops: the old power and current simply stay as the last values. 0.4.0 took
 * them for "still charging" ("NOT CONFIRMED", then "started by hand"). Since 0.5.0, after a stop:
 *   - charge state 25 is the car's "stopped by request" (CS_STOPPED_BY_REQUEST): the stop is confirmed at once;
 *   - only power and current values that ARRIVE after the stop (STALE_MS after it, by the arrival time) count. A
 *     charging value that arrives then means charging; none at all for CONFIRM_MS means stopped;
 *   - the battery is watched: not rising over SOC_WATCH_MS confirms it in the log;
 *   - "started by hand" needs fresh charging values again, or the battery rising SOC_RISE above the limit;
 *   - the switch reading (1 after the stop on the car) still means nothing.
 *
 * 0.8.4:
 * charging is the car's own CHARGE_STATE (0x2140737E): 2 = charging; 0 = not charging (also plugged into a socket that
 * gives no power), 1 = starting, 25 = stopped by request, and any other value: not charging. The car keeps the last
 * power, current and voltage after charging ends (the socket off, 1.60 kW / 7.3 A / 229 V
 * kept, "Charging" shown while the battery fell), and sends them again at a shutdown ("charging
 * started again after the manual stop" with charge state 25). So:
 *   - with the charge state known, it alone decides: charging = 2; after a stop (the limit's, the manual one, a resume)
 *     "charging again" = a 2 that came after it (1 then 2 when the driver starts it in the car);
 *   - power and current decide only while the charge state is unknown (not sent yet, or sent as not available), as
 *     before 0.8.4; the manual stop is then handed back only on the battery rising, never on power values.
 */
public final class ChargeLimiter {

    /** The battery must stay at or above the limit this long before the stop goes out. */
    public static final long REACH_HOLD_MS = 15_000;
    /** A dip of less than this below the limit does not restart that wait (a value that jitters around the limit). */
    public static final float REACH_DIP = 0.3f;
    /** "Not connected" must be seen this long before the plug-in counts as over. */
    public static final long UNPLUG_HOLD_MS = 10_000;
    /** What counts as 100 %, and for how long it must be seen. */
    public static final float FULL_PCT = 99.5f;
    public static final long FULL_HOLD_MS = 15_000;
    /** Charging is: at least this much power, or at least this much current. */
    public static final float MIN_POWER_KW = 0.3f;
    public static final float MIN_CURRENT_A = 1.0f;
    /** More power than the car's AC charger can take: a DC charger. Only the AC stop is known, so DC is left alone. */
    public static final float DC_POWER_KW = 13.0f;
    /** How long after a stop the car is watched for having stopped, for the log. */
    public static final long CONFIRM_MS = 120_000;       // two of the car's 60-second current updates
    /** Power and current values arriving this soon after the stop (or after a connection) may be old ones: not counted. */
    public static final long STALE_MS = 5_000;
    /** The charge state the car reports after an accepted stop. */
    public static final int CS_STOPPED_BY_REQUEST = 25;
    /** 0.8.4: the car's other charge states (CHARGE_STATE 0x2140737E). Only CS_CHARGING is charging. */
    public static final int CS_NOT_CHARGING = 0, CS_STARTING = 1, CS_CHARGING = 2;
    /** After the stop the battery is watched this long, for the log. */
    public static final long SOC_WATCH_MS = 600_000;
    /** The battery this much above the limit (or the level at the stop, if higher) after a stop: it is charging again. */
    public static final float SOC_RISE = 0.5f;
    /** 0.6.1: after a manual stop, the battery this much above the level at the stop: charging again. */
    public static final float MANUAL_SOC_RISE = 1.0f;
    /** Charging again after a stop at or above limit - this: stopped again. Below it the car may charge to the limit. */
    public static final float HYSTERESIS_PCT = 2.0f;
    /** Stops after the first during one plug-in, at most. */
    public static final int MAX_RESTOPS = 5;
    /** The battery this far below the highest level of the plug-in: the car was driven, the plug-in is over. */
    public static final float NEW_SESSION_DROP = 2.0f;

    public static final int UNKNOWN = Integer.MIN_VALUE;

    public static final String EXEMPT_ONCE = "once";   // the driver asked: charge to 100 % next time
    public static final String EXEMPT_DUE = "due";     // the last 100 % is N days or more ago
    public static final String EXEMPT_FULL = "full";   // this plug-in was let through and has reached 100 %

    public static final class Config {
        public boolean enabled = true;
        public int limitPct = 98;
        public int fullEveryDays = 30;      // 0 = never
        public boolean fullNext;            // one-shot
        /** Really send the stop. Off by default: what the write does on the car is not known yet (see above). */
        public boolean sendStop;

        public Config copy() {
            Config c = new Config();
            c.enabled = enabled; c.limitPct = limitPct; c.fullEveryDays = fullEveryDays; c.fullNext = fullNext;
            c.sendStop = sendStop;
            return c;
        }
    }

    /** What must survive a restart of the app or of the head unit. Times are wall-clock milliseconds. */
    public static final class Saved {
        public long baselineAt;     // from when the days are counted while no 100 % has been seen (first start)
        public long lastFullAt;     // 0 = never seen
        public long stopAt;         // 0 = no stop sent during this plug-in
        public float stopSoc;
        public String exempt = "";  // why this plug-in is not stopped, "" = it is
        public float peakSoc = Float.NaN;   // highest level seen during this plug-in
        public int stops;                   // stops sent during this plug-in (the first and the re-stops)
        /** 0.6.1: the "Stop charging" shortcut was used during this plug-in (wall ms; 0 = not). */
        public long manualStopAt;
        public float manualStopSoc = Float.NaN;
        /** Who stopped it by hand, for the card ("the desktop shortcut", "the unlock button", "the driver's door"). */
        public String manualStopBy = "";
    }

    public interface Host {
        long wall();        // System.currentTimeMillis()
        long elapsed();     // SystemClock.elapsedRealtime(): keeps counting while the head unit sleeps
        /** Hands "stop AC charging" to the car. False when it could not be handed over. */
        boolean sendStop();
        /** 0.6.1: hands "start AC charging" (the AC switch = 1) to the car, only for "Resume charging". Works on the car. */
        boolean sendStart();
        void log(String line);
        void save(Saved saved);
        /** 100 % was reached: the one-shot is used up. */
        void clearFullNext();
    }

    public static final class Status {
        public boolean connected, plugged, charging;
        public float soc = Float.NaN, batteryWh = Float.NaN, powerKw = Float.NaN, currentA = Float.NaN, voltage = Float.NaN;
        public int plug = UNKNOWN, chargeState = UNKNOWN, acSwitch = UNKNOWN;
        /** 0.8.4: what "charging" was decided from: "charge state" (the car's own), "power" (no charge state known), "" (no car). */
        public String chargingFrom = "";
        /** off, no-vhal, unplugged, no-limit, charging-to-limit, plugged-idle, holding, stopped, would-stop, to-full, at-limit-not-charging, dc, stop-cap, manual-stop (0.6.1) */
        public String state = "no-vhal";
        public long stopAt, lastFullAt, baselineAt, nextFullDueAt, etaMs = -1;
        public float stopSoc;
        public String exempt = "";
        public int stopsSent;
        /** Re-stops during this plug-in (the 2 % hysteresis), 0..MAX_RESTOPS. */
        public int restops;
        /** 0.6.1: when the "Stop charging" shortcut stopped this plug-in (wall ms), 0 = not. */
        public long manualStopAt;
        public float manualStopSoc = Float.NaN;
        public String manualStopBy = "";
        /** Resume charging is possible now: stopped by hand during this plug-in, still plugged in. */
        public boolean canResume;
        /** 0.7.4: the charging button's state (B_*) and the level from which it starts nothing. */
        public String button = B_UNKNOWN;
        public float startCeiling = FULL_PCT;
    }

    // 0.6.1: the answers of manualStop(), what the shortcut says on the screen.
    public static final String M_SENT = "sent";
    public static final String M_NO_CAR = "no-car";
    public static final String M_NOT_PLUGGED = "not-plugged";
    public static final String M_NOT_CHARGING = "not-charging";
    public static final String M_ALREADY = "already";
    public static final String M_DC = "dc";
    public static final String M_FAILED = "failed";
    public static final String M_RESUMED = "resumed";
    public static final String M_NOTHING_TO_RESUME = "nothing-to-resume";
    public static final String M_RESUME_FAILED = "resume-failed";
    /** 0.7.4: no start at or above the limit in force (startCeiling). */
    public static final String M_AT_LIMIT = "at-limit";

    /** 0.7.4: what the charging button shows (buttonState): its icon and label, in Carkit's Apps list entry and on DzB's Charging tile. */
    public static final String B_UNKNOWN = "unknown", B_CHARGING = "charging", B_STOPPED = "stopped", B_CHARGED = "charged",
            B_IDLE = "idle", B_UNPLUGGED = "unplugged";
    /** After "Resume charging", how long new charging values are waited for (for the log). */
    public static final long RESUME_CONFIRM_MS = 120_000;

    private final Host host;
    private Config cfg;
    private final Saved saved;

    private boolean connected;
    private float soc = Float.NaN, batteryWh = Float.NaN, powerKw = Float.NaN, currentA = Float.NaN, voltage = Float.NaN, currentSet = Float.NaN;
    private int plug = UNKNOWN, chargeState = UNKNOWN, acSwitch = UNKNOWN;

    private long reachedSince, unplugSince, fullSince, stopElapsed, lastSendFailLog;
    private boolean capNoted;
    private boolean fullLatched, confirmDone, restartNoted, dcNoted, idleNoted, switchNoted, wouldNoted, sessionSeen;
    /** The charge state when the stop went out, to log what it became. */
    private int stopChargeState = UNKNOWN;
    private int stopsSent;
    /** Arrival times (elapsed) of the last power and current values; values arriving before freshAfter are not counted after a stop. */
    private long powerAt, currentAt, freshAfter;
    /** The stop was confirmed (not "NOT CONFIRMED"): only then can charging be "started by hand". */
    private boolean stopHeld, socChecked;
    private String state = "no-vhal";
    /** 0.6.1, the manual stop: when it went out (elapsed), whether its effect was judged, and whether it held. */
    private long manualElapsed, resumeElapsed;
    private boolean manualConfirmDone, manualHeld;
    /** 0.13.2: who had stopped the charge that the last resume started again (for takesBackStart). */
    private String resumedBy = "";
    /** 0.8.4: counts the charge state's changes; markSeq is the count at the last stop, manual stop or resume, so that
     *  "charging again" needs a charge state 2 that came after it. */
    private long stateSeq, markSeq;

    // what was last written to the log, so that a value that wobbles does not fill it
    private float logSoc = Float.NaN, logPower = Float.NaN, logCurrent = Float.NaN, logVoltage = Float.NaN, logWh = Float.NaN;
    private long logPowerAt, logCurrentAt, logVoltageAt;

    public ChargeLimiter(Host host, Config config, Saved saved) {
        this.host = host;
        this.cfg = config.copy();
        this.saved = saved;
        if (saved.baselineAt == 0) {
            saved.baselineAt = host.wall();
            host.save(saved);
        }
        if (saved.stopAt != 0) { confirmDone = true; stopHeld = true; socChecked = true; }   // a stop from before a restart
        if (saved.manualStopAt != 0) { manualConfirmDone = true; manualHeld = true; }      // the same for a manual stop
    }

    // ------------------------------------------------------------------ inputs

    public void onConnected() {
        connected = true;
        freshAfter = host.elapsed() + STALE_MS;    // the first values after a connection are what the car last had
        evaluate();
    }

    public void onDisconnected() {
        connected = false;
        // Nothing is decided on values from before the connection was lost.
        soc = batteryWh = powerKw = currentA = voltage = currentSet = Float.NaN;
        plug = chargeState = acSwitch = UNKNOWN;
        stateSeq++;
        reachedSince = unplugSince = fullSince = 0;
        evaluate();
    }

    public void onValue(Proto.PropValue v) {
        long now = host.elapsed();
        switch (v.prop) {
            case Vhal.SOC_PCT: {
                float f = v.asFloat();
                if (Float.isNaN(f)) return;
                if (Float.isNaN(logSoc) || Math.abs(f - logSoc) >= 0.1f) { host.log("car: battery " + pct(f)); logSoc = f; }
                soc = f;
                break;
            }
            case Vhal.BATTERY_WH: {
                float f = v.asFloat();
                if (Float.isNaN(f)) return;
                if (Float.isNaN(logWh) || Math.abs(f - logWh) >= 200f) { host.log(String.format(Locale.US, "car: energy in the battery %.2f kWh", f / 1000f)); logWh = f; }
                batteryWh = f;
                break;
            }
            case Vhal.CHARGE_POWER_KW: {
                float f = v.asFloat();
                if (Float.isNaN(f)) return;
                if (Float.isNaN(logPower) || Math.abs(f - logPower) >= 0.3f || (f != logPower && now - logPowerAt >= 60_000)) {
                    host.log(String.format(Locale.US, "car: charging power %.2f kW", f)); logPower = f; logPowerAt = now;
                }
                powerKw = f;
                powerAt = now;
                break;
            }
            case Vhal.CHARGE_WORK_CURRENT: {
                float f = v.asFloat();
                if (Float.isNaN(f)) return;
                if (Float.isNaN(logCurrent) || Math.abs(f - logCurrent) >= 1f || (f != logCurrent && now - logCurrentAt >= 60_000)) {
                    host.log(String.format(Locale.US, "car: charging current %.1f A", f)); logCurrent = f; logCurrentAt = now;
                }
                currentA = f;
                currentAt = now;
                break;
            }
            case Vhal.CHARGE_VOLTAGE: {
                float f = v.asFloat();
                if (Float.isNaN(f)) return;
                if (Float.isNaN(logVoltage) || Math.abs(f - logVoltage) >= 10f || (f != logVoltage && now - logVoltageAt >= 300_000)) {
                    host.log(String.format(Locale.US, "car: charging voltage %.0f V", f)); logVoltage = f; logVoltageAt = now;
                }
                voltage = f;
                break;
            }
            case Vhal.CHARGE_CURRENT_SET: {
                float f = v.asFloat();
                if (Float.isNaN(f)) return;
                if (f != currentSet) host.log(String.format(Locale.US, "car: charging current chosen %.0f A", f));
                currentSet = f;
                break;
            }
            case Vhal.PLUG_STATE: {
                if (!v.hasInt()) return;
                int i = v.ints.get(0);
                if (i != plug) host.log("car: plug state " + i + " (" + plugText(i) + ")");
                plug = i;
                break;
            }
            case Vhal.CHARGE_STATE: {
                if (v.status != 0 || !v.hasInt()) {
                    // 0.8.4: not available: the power and current decide again until it comes back.
                    if (chargeState != UNKNOWN) { host.log("car: charge state not available (status " + v.status + "): charging judged from the power and current"); stateSeq++; }
                    chargeState = UNKNOWN;
                    break;
                }
                int i = v.ints.get(0);
                if (i != chargeState) {
                    host.log("car: charge state " + i + " (" + chargeStateText(i) + ")");
                    stateSeq++;
                }
                chargeState = i;
                break;
            }
            case Vhal.AC_CHARGE_SWITCH: {
                if (!v.hasInt()) return;
                int i = v.ints.get(0);
                if (i != acSwitch) host.log("car: AC charging switch reads " + i);
                acSwitch = i;
                break;
            }
            default:
                return;
        }
        evaluate();
    }

    public void setConfig(Config c) {
        Config old = cfg;
        cfg = c.copy();
        if (old.enabled != cfg.enabled) host.log("setting: charge limit " + (cfg.enabled ? "on" : "off"));
        if (old.limitPct != cfg.limitPct) host.log("setting: limit " + cfg.limitPct + " %");
        if (old.fullEveryDays != cfg.fullEveryDays) host.log("setting: full charge " + (cfg.fullEveryDays > 0 ? "every " + cfg.fullEveryDays + " days" : "never by itself"));
        if (old.fullNext != cfg.fullNext) host.log("setting: charge to 100 % next time " + (cfg.fullNext ? "on" : "off"));
        if (old.sendStop != cfg.sendStop) host.log("setting: really send the stop " + (cfg.sendStop ? "ON" : "off: at the limit Carkit only logs that it would stop"));
        // A choice the driver takes back also frees the plug-in it was made for, unless that has already reached 100 %.
        if (EXEMPT_ONCE.equals(saved.exempt) && !cfg.fullNext) { saved.exempt = ""; host.save(saved); host.log("this charge is stopped at the limit again"); }
        if (EXEMPT_DUE.equals(saved.exempt) && !due()) { saved.exempt = ""; host.save(saved); host.log("this charge is stopped at the limit again"); }
        if (old.limitPct != cfg.limitPct) reachedSince = 0;
        evaluate();
    }

    public void tick() { evaluate(); }

    // ------------------------------------------------------------------ the rules

    private void evaluate() {
        long now = host.elapsed();

        // 100 % seen: remembered whatever else is going on.
        if (!Float.isNaN(soc)) {
            if (soc >= FULL_PCT) {
                if (fullSince == 0) fullSince = now;
                if (!fullLatched && now - fullSince >= FULL_HOLD_MS) {
                    fullLatched = true;
                    saved.lastFullAt = host.wall();
                    if (!saved.exempt.isEmpty()) saved.exempt = EXEMPT_FULL;
                    host.save(saved);
                    host.log("the battery reached 100 % (" + pct(soc) + "): remembered as the last full charge");
                    if (cfg.fullNext) { cfg.fullNext = false; host.clearFullNext(); }
                }
            } else if (soc < FULL_PCT - 0.5f) {
                fullSince = 0;
                fullLatched = false;
            }
        }

        // The end of a plug-in.
        if (plug == Vhal.PLUG_NOT_CONNECTED) {
            if (unplugSince == 0) unplugSince = now;
            if (now - unplugSince >= UNPLUG_HOLD_MS) endSession("unplugged");
        } else {
            unplugSince = 0;
        }
        if ((saved.stopAt != 0 || !saved.exempt.isEmpty() || saved.manualStopAt != 0) && !Float.isNaN(soc) && !Float.isNaN(saved.peakSoc)
                && soc <= saved.peakSoc - NEW_SESSION_DROP) {
            endSession("the battery is at " + pct(soc) + ", down from " + pct(saved.peakSoc) + ": the car was driven");
        }

        // 0.6.1: a manual stop holds this plug-in, whatever the limit's settings, until the unplug (or until charging
        // is started again in the car, which hands the plug-in back to the rules below).
        if (manualHolds(now)) return;
        if (resumeElapsed != 0) {
            if (freshCharging()) { resumeElapsed = 0; host.log("charging again after the resume (" + chargeText() + ")"); }
            else if (now - resumeElapsed >= RESUME_CONFIRM_MS) {
                resumeElapsed = 0;
                host.log("NOT CONFIRMED: no new charging value " + (RESUME_CONFIRM_MS / 1000) + " s after the resume (" + chargeText() + "): the car's Energy screen can start it");
            }
        }

        boolean plugged = isPlugged();
        if (!cfg.enabled) { state = "off"; reachedSince = 0; return; }
        if (!connected) { state = "no-vhal"; reachedSince = 0; return; }
        if (!plugged) { state = "unplugged"; reachedSince = 0; return; }

        if (cfg.limitPct >= 100) { state = "no-limit"; reachedSince = 0; return; }   // 100 = never stop

        if (!sessionSeen) {
            sessionSeen = true;
            if (saved.stopAt == 0 && saved.exempt.isEmpty() && saved.manualStopAt == 0) saved.peakSoc = Float.NaN;
            host.log("plugged in" + (Float.isNaN(soc) ? "" : " at " + pct(soc)) + ", limit " + cfg.limitPct + " %");
        }
        if (!Float.isNaN(soc) && (Float.isNaN(saved.peakSoc) || soc >= saved.peakSoc + 1f)) {
            saved.peakSoc = soc;
            if (saved.stopAt != 0 || !saved.exempt.isEmpty() || saved.manualStopAt != 0) host.save(saved);
        }

        // Is this plug-in one that runs to 100 %?
        if (saved.stopAt == 0 && saved.exempt.isEmpty()) {
            if (cfg.fullNext) {
                saved.exempt = EXEMPT_ONCE;
                host.log("this charge is not stopped: \"charge to 100 % next time\" is on");
            } else if (due()) {
                saved.exempt = EXEMPT_DUE;
                host.log("this charge is not stopped: the last 100 % " + (saved.lastFullAt == 0 ? "has not been seen since this app was installed" : "was " + days(host.wall() - saved.lastFullAt) + " days ago")
                        + " and a full charge is wanted every " + cfg.fullEveryDays + " days");
            }
            if (!saved.exempt.isEmpty()) {
                if (!Float.isNaN(soc)) saved.peakSoc = soc;
                host.save(saved);
            }
        }
        if (!saved.exempt.isEmpty()) { state = "to-full"; reachedSince = 0; return; }

        boolean charging = isCharging();

        if (saved.stopAt != 0) {
            state = "stopped";
            // Not the switch (it read 0 while charging, and 1 after the stop), and not values from before the stop.
            boolean freshCharging = freshCharging(), freshIdle = freshIdle(), socRose = !stateKnown() && socRose();
            if (!confirmDone) {
                String why = null;
                if (stateKnown()) {
                    if (chargeState != CS_CHARGING && chargeState != CS_STARTING) why = "charge state " + chargeState + ", the car's \"" + chargeStateText(chargeState) + "\"";
                }
                else if (freshIdle && !isCharging()) why = "the power and current say so";
                else if (now - stopElapsed >= CONFIRM_MS && !freshCharging && !socRose) why = "no new charging value from the car for " + (CONFIRM_MS / 1000) + " s since the stop (it does not send zeros; the last power and current are from before it)";
                if (why != null) {
                    confirmDone = true;
                    stopHeld = true;
                    host.log("the car stopped charging (" + chargeText() + "; charge state at the stop " + (stopChargeState == UNKNOWN ? "?" : String.valueOf(stopChargeState)) + "): " + why);
                } else if (now - stopElapsed >= CONFIRM_MS) {
                    confirmDone = true;
                    host.log("NOT CONFIRMED: " + (CONFIRM_MS / 1000) + " s after the stop the car still sends charging values" + (socRose ? " or the battery rose" : "") + " (" + chargeText() + ", battery " + pct(soc) + "). Nothing more is sent.");
                }
            } else if (stopHeld && (freshCharging || socRose)) {
                // Charging again after a confirmed stop (by the car itself or by hand): the 2 % hysteresis.
                String seen = freshCharging ? (stateKnown() ? "charge state " + CS_CHARGING + ", the car's \"charging\"" : "new charging values") : "the battery rose to " + pct(soc);
                float floor = cfg.limitPct - HYSTERESIS_PCT;
                if (!Float.isNaN(soc) && soc < floor) {
                    host.log("charging again after the stop (" + seen + "; " + chargeText() + ") at " + pct(soc) + ", below the limit - " + HYSTERESIS_PCT + " % (" + pct(floor)
                            + "): it may charge to the limit, and is stopped there again");
                    saved.stopAt = 0;
                    saved.stopSoc = 0;
                    host.save(saved);
                    reachedSince = 0;
                    confirmDone = stopHeld = socChecked = false;
                    state = "charging-to-limit";
                    return;
                }
                if (!restartNoted) {
                    restartNoted = true;
                    host.log("charging again after the stop (" + seen + "; " + chargeText() + ") at " + pct(soc) + ", at or above the limit - " + HYSTERESIS_PCT + " % (" + pct(floor) + "): to be stopped again");
                }
                sendStop("re-stop: charging again at " + pct(soc) + " after the stop", now);
                return;
            }
            if (!socChecked && stopElapsed != 0 && now - stopElapsed >= SOC_WATCH_MS) {
                socChecked = true;
                host.log((SOC_WATCH_MS / 60_000) + " min after the stop: battery " + pct(soc) + " (" + pct(saved.stopSoc) + " at the stop)"
                        + (Float.isNaN(soc) ? "" : soc >= saved.stopSoc + 0.2f ? ": it has risen" : ": not rising, the stop holds") + " (" + chargeText() + ")");
            }
            return;
        }

        if (Float.isNaN(soc)) { state = charging ? "charging-to-limit" : "plugged-idle"; return; }

        if (soc >= cfg.limitPct) {
            if (reachedSince == 0) {
                reachedSince = now;
                host.log("battery at " + pct(soc) + ", limit " + cfg.limitPct + " %: stopping if it holds for " + (REACH_HOLD_MS / 1000) + " s");
            }
        } else if (soc < cfg.limitPct - REACH_DIP) {
            if (reachedSince != 0) host.log("battery back below the limit (" + pct(soc) + ")");
            reachedSince = 0;
        }
        if (reachedSince == 0) { state = charging ? "charging-to-limit" : "plugged-idle"; return; }
        if (now - reachedSince < REACH_HOLD_MS) { state = "holding"; return; }

        if (!charging) {
            state = "at-limit-not-charging";
            if (!idleNoted) { idleNoted = true; host.log("at the limit and plugged in, but not charging (" + chargeText() + "): nothing to stop"); }
            return;
        }
        if (!Float.isNaN(powerKw) && powerKw > DC_POWER_KW) {
            state = "dc";
            if (!dcNoted) { dcNoted = true; host.log(String.format(Locale.US, "at the limit, but %.1f kW is more than AC charging gives: a DC charger. Only stopping AC charging is known, so this charge is left alone.", powerKw)); }
            return;
        }

        if (acSwitch == 0 && !switchNoted) {
            switchNoted = true;
            host.log("the AC charging switch reads 0 while the car is charging (" + chargeText() + "), as seen on the car: its reading is not taken to mean anything");
        }
        if (!cfg.sendStop) {
            state = "would-stop";
            if (!wouldNoted) {
                wouldNoted = true;
                host.log("at the limit: Carkit WOULD send the stop now (AC charging switch = 0), battery at " + pct(soc) + ", limit " + cfg.limitPct + " % ("
                        + chargeText() + "). Not sent: the test mode is on (\"Really send the stop\" is off).");
            }
            return;
        }
        sendStop(saved.stops == 0 ? null : "the battery reached the limit again", now);
    }

    // ------------------------------------------------------------------ 0.6.1: the "Stop charging" shortcut

    /**
     * "Stop charging" by hand (the desktop shortcut, or later the remote's unlock button): one stop, now, if the car is
     * plugged in and charging on AC. It is the driver's own decision, so it does not wait for "Really send the stop"
     * (that switch is about Carkit deciding by itself) and it is sent also with the limit off or in a charge to 100 %.
     *
     * Afterwards the plug-in behaves as if the driver had stopped it in the car: it stays stopped until the car is
     * unplugged. Carkit never starts charging, sends no re-stop for it, plans no wake-ups, and the limit's own stop is
     * not sent on top. If charging is started again in the car, that is taken as the driver's wish: the plug-in goes
     * back to the limit's rules (stopped at the limit, or run to 100 % if it was a full charge). A full charge that was
     * owed (every N days, or "charge to 100 % next time") stays owed, because 100 % was not reached.
     *
     * @param who for the log ("the desktop shortcut", "the unlock button")
     * @return one of M_SENT, M_NO_CAR, M_NOT_PLUGGED, M_NOT_CHARGING, M_ALREADY, M_DC, M_FAILED
     */
    public String manualStop(String who) {
        long now = host.elapsed();
        if (!connected) {
            host.log("manual stop (" + who + "): not sent, no connection to the car's vehicle service");
            return M_NO_CAR;
        }
        if (!isPlugged()) {
            host.log("manual stop (" + who + "): not sent, the car is not plugged in (plug " + (plug == UNKNOWN ? "?" : plug + ", " + plugText(plug)) + ")");
            return M_NOT_PLUGGED;
        }
        if (!chargingForManual()) {
            boolean already = saved.manualStopAt != 0 || (saved.stopAt != 0 && saved.exempt.isEmpty());
            host.log("manual stop (" + who + "): not sent, the car is not charging (" + chargeText() + (already ? "; stopped earlier in this plug-in" : "") + ")");
            return already ? M_ALREADY : M_NOT_CHARGING;
        }
        if (!Float.isNaN(powerKw) && powerKw > DC_POWER_KW) {
            host.log(String.format(Locale.US, "manual stop (%s): not sent, %.1f kW is DC charging; only the AC stop is known", who, powerKw));
            return M_DC;
        }
        boolean back = takesBackStart(who);
        if (!host.sendStop()) {
            host.log("manual stop (" + who + "): the stop could not be handed to the car (no connection to set a property)");
            return M_FAILED;
        }
        saved.manualStopAt = host.wall();
        saved.manualStopSoc = soc;
        saved.manualStopBy = back ? resumedBy : who;
        resumeElapsed = 0;
        // The level at the stop is what a drive is measured from (as at the limit's own stop): a higher level seen
        // earlier in this plug-in (a stale value at the plug-in) must not read as "driven" right after the stop.
        if (!Float.isNaN(soc)) saved.peakSoc = soc;
        host.save(saved);
        manualElapsed = now;
        freshAfter = now + STALE_MS;
        markSeq = stateSeq;
        manualConfirmDone = manualHeld = false;
        stopChargeState = chargeState;
        reachedSince = 0;
        state = "manual-stop";
        host.log("MANUAL STOP sent (" + who + "): AC charging switch = 0, battery at " + pct(soc) + " (" + chargeText() + ")"
                + (cfg.sendStop ? "" : "; sent although \"Really send the stop\" is off: that switch is for Carkit's own stop at the limit")
                + ". Stays stopped until the car is unplugged; Carkit sends nothing more for this plug-in"
                + (saved.exempt.isEmpty() ? "" : " (it was a charge to 100 %: the full charge stays owed)"));
        if (back) host.log("the car had not started charging since the resume: this stop only takes that start back; the charge counts as stopped by "
                + resumedBy + ", as before");
        evaluate();
        return M_SENT;
    }

    /**
     * 0.13.2: a start and a stop before the car charged (two taps in a row, or a plug without power) change nothing: who
     * had stopped the charge stays who stopped it. Otherwise Home Assistant's pause became a person's stop, which it
     * keeps until the next plug-in (31 Dec 2026). A stop from Home Assistant itself stays Home Assistant's.
     */
    private boolean takesBackStart(String who) {
        return resumeElapsed != 0 && !freshCharging() && !resumedBy.isEmpty() && !ChargeStatus.HA.equals(who);
    }

    /**
     * Charging, as the manual stop judges it: after a stop (Carkit's or the shortcut's) only new charging values count;
     * otherwise the last values, unless the car has reported "stopped by request" (25) since they came (it then sends
     * no zeros).
     */
    private boolean chargingForManual() {
        if (resumeElapsed != 0) return true;     // 0.7.4: started a moment ago, not confirmed yet: a stop must still go out
        return chargingNow();
    }

    private boolean manualSocRose() {
        return !Float.isNaN(soc) && !Float.isNaN(saved.manualStopSoc) && soc >= saved.manualStopSoc + MANUAL_SOC_RISE;
    }

    /** True while the manual stop holds this plug-in (the rules below are then not run). */
    private boolean manualHolds(long now) {
        if (saved.manualStopAt == 0) return false;
        if (!connected || !isPlugged()) return false;     // the unplug ends it above; no car: the usual "no-vhal"
        // 0.8.4: with the charge state known only a 2 after the stop counts (never power values: the car sends its old
        // ones again at a shutdown); without it only the battery rising, never power values either.
        boolean known = stateKnown();
        boolean fresh = known && freshCharging(), rose = !known && manualSocRose();
        if (!manualConfirmDone) {
            String why = null;
            if (known) {
                if (chargeState != CS_CHARGING && chargeState != CS_STARTING) why = "charge state " + chargeState + ", the car's \"" + chargeStateText(chargeState) + "\"";
            }
            else if (freshIdle() && !freshCharging()) why = "the power and current say so";
            else if (now - manualElapsed >= CONFIRM_MS && !freshCharging() && !manualSocRose()) why = "no new charging value from the car for " + (CONFIRM_MS / 1000) + " s since the stop";
            if (why != null) {
                manualConfirmDone = manualHeld = true;
                host.log("the car stopped charging after the manual stop (" + chargeText() + "): " + why);
            } else if (now - manualElapsed >= CONFIRM_MS) {
                manualConfirmDone = true;
                return handBack("NOT CONFIRMED: " + (CONFIRM_MS / 1000) + " s after the manual stop the car still " + (known ? "reports charge state " + chargeState : "sends charging values") + " (" + chargeText()
                        + "); nothing more is sent for it, the charge limit's rules apply again");
            }
        } else if (manualHeld && (fresh || rose)) {
            return handBack("charging started again after the manual stop (" + (fresh ? "charge state " + CS_CHARGING + ", the car's \"charging\"" : "the battery rose to " + pct(soc)) + "; " + chargeText()
                    + "): taken as started in the car by the driver; the charge limit's rules apply again to this plug-in");
        }
        state = "manual-stop";
        reachedSince = 0;
        return true;
    }

    /**
     * 0.6.1, "Resume charging" (the card's button, or the desktop icon tapped again): only when Carkit stopped this
     * charge by hand and the car is still plugged in. Sends the AC switch = 1 (works on the car: the only start
     * Carkit ever sends, and only on the driver's request). Afterwards the charge limit's rules apply again to this
     * plug-in, as if the driver had started charging in the car (the car's own Energy screen does the same).
     */
    public String resume(String who) {
        long now = host.elapsed();
        if (saved.manualStopAt == 0) { host.log("resume (" + who + "): nothing to resume, Carkit did not stop this charge by hand"); return M_NOTHING_TO_RESUME; }
        if (!connected) { host.log("resume (" + who + "): not sent, no connection to the car's vehicle service"); return M_NO_CAR; }
        if (!isPlugged()) { host.log("resume (" + who + "): not sent, the car is not plugged in"); return M_NOT_PLUGGED; }
        if (atCeiling()) { host.log("resume (" + who + "): not sent, the battery is at " + pct(soc) + ", at or above " + ceilingText()); return M_AT_LIMIT; }
        if (!host.sendStart()) { host.log("resume (" + who + "): the start could not be handed to the car"); return M_RESUME_FAILED; }
        String by = saved.manualStopBy;
        handBack("RESUME sent (" + who + "): AC charging switch = 1, battery at " + pct(soc) + "; the charge had been stopped by "
                + (by.isEmpty() ? "hand" : by) + ". The charge limit's rules apply again to this plug-in");
        resumeElapsed = now;
        resumedBy = by;
        // Any charging value that arrives after the start counts (the car sends on change only; the stopped car had
        // nothing in flight), so a quick answer from the car confirms the resume.
        freshAfter = now;
        markSeq = stateSeq;
        evaluate();
        return M_RESUMED;
    }

    /** The desktop icon: resumes when Carkit stopped this charge by hand and it is still stopped; otherwise stops. */
    public String toggle(String who) {
        if (saved.manualStopAt != 0 && connected && isPlugged() && !chargingForManual()) return resume(who);
        return manualStop(who);
    }

    /** True when "Resume charging" would act now. */
    public boolean canResume() { return saved.manualStopAt != 0 && connected && isPlugged(); }

    // ------------------------------------------------------------------ 0.7.4: the charging button

    /**
     * The level from which no charge is started: the limit; 100 % (FULL_PCT) when the limit is off, set to 100 %, or
     * this plug-in is let through to 100 % (a full charge owed or asked for).
     */
    public float startCeiling() { return cfg.enabled && cfg.limitPct < 100 && saved.exempt.isEmpty() ? cfg.limitPct : FULL_PCT; }

    private boolean atCeiling() { return !Float.isNaN(soc) && soc >= startCeiling(); }

    private String ceilingText() { return startCeiling() >= FULL_PCT ? "full (100 %)" : "the " + cfg.limitPct + " % limit"; }

    /**
     * What the charging button shows, from the values Carkit has now: charging (a tap stops it), stopped by hand below
     * the limit (a tap starts it again), charged (at or above the limit in force), idle (plugged in, not charging, and
     * not stopped by hand: nothing Carkit may start), unplugged, or unknown (no connection or no plug value yet).
     * Just after a resume it reads "charging" until the car confirms or the confirmation time is over.
     */
    public String buttonState() {
        if (!connected || plug == UNKNOWN) return B_UNKNOWN;
        if (!isPlugged()) return B_UNPLUGGED;
        if (chargingForManual()) return B_CHARGING;
        if (atCeiling()) return B_CHARGED;
        if (saved.manualStopAt != 0) return B_STOPPED;
        return B_IDLE;
    }

    /**
     * A tap on the charging button: acts on the state read now (never on what an icon showed). Charging: the manual
     * stop. Stopped by hand below the limit: the resume. Otherwise nothing is sent.
     *
     * @return the answer of manualStop or resume, or M_AT_LIMIT, M_NOT_PLUGGED, M_NO_CAR, M_NOT_CHARGING
     */
    public String button(String who) {
        String b = buttonState();
        switch (b) {
            case B_CHARGING: return manualStop(who);
            case B_STOPPED: return resume(who);
            case B_CHARGED:
                host.log("charging button (" + who + "): nothing sent, the battery is at " + pct(soc) + ", at or above " + ceilingText() + " (" + chargeText() + ")");
                return M_AT_LIMIT;
            case B_UNPLUGGED:
                host.log("charging button (" + who + "): nothing sent, the car is not plugged in");
                return M_NOT_PLUGGED;
            case B_UNKNOWN:
                host.log("charging button (" + who + "): nothing sent, " + (connected ? "no plug value from the car yet" : "no connection to the car's vehicle service"));
                return M_NO_CAR;
            default:
                host.log("charging button (" + who + "): nothing sent, not charging and not stopped by hand: nothing Carkit may start (" + chargeText() + ")");
                return M_NOT_CHARGING;
        }
    }

    private boolean handBack(String line) {
        host.log(line);
        saved.manualStopAt = 0;
        saved.manualStopSoc = Float.NaN;
        saved.manualStopBy = "";
        host.save(saved);
        manualConfirmDone = manualHeld = false;
        restartNoted = false;
        return false;
    }

    /** Sends the stop (why = null: the first of the plug-in; otherwise a re-stop, counted against MAX_RESTOPS). */
    private void sendStop(String why, long now) {
        if (why != null && !cfg.sendStop) {
            state = "would-stop";
            if (!capNoted) { capNoted = true; host.log("Carkit WOULD stop again (" + why + "); \"Really send the stop\" is off now"); }
            return;
        }
        if (why != null && saved.stops > MAX_RESTOPS) {
            state = "stop-cap";
            if (!capNoted) {
                capNoted = true;
                host.log("NOT stopped again (" + why + "): " + MAX_RESTOPS + " re-stops during this plug-in already, the most Carkit sends; left alone until the car is unplugged ("
                        + chargeText() + ")");
            }
            return;
        }
        int csBefore = chargeState;
        if (host.sendStop()) {
            stopChargeState = csBefore;
            stopsSent++;
            saved.stops++;
            saved.stopAt = host.wall();
            saved.stopSoc = soc;
            saved.peakSoc = soc;
            host.save(saved);
            stopElapsed = now;
            freshAfter = now + STALE_MS;
            markSeq = stateSeq;
            confirmDone = false;
            stopHeld = false;
            socChecked = false;
            restartNoted = false;
            state = "stopped";
            host.log((why == null ? "STOP sent" : "STOP sent again (re-stop " + (saved.stops - 1) + " of at most " + MAX_RESTOPS + "; " + why + ")")
                    + ": AC charging switch = 0, battery at " + pct(soc) + ", limit " + cfg.limitPct + " % (" + chargeText() + ")");
        } else {
            state = "holding";
            if (lastSendFailLog == 0 || now - lastSendFailLog >= 60_000) {
                lastSendFailLog = now;
                host.log("the stop could not be handed to the car (no connection to set a property); trying again");
            }
        }
    }

    private void endSession(String why) {
        boolean had = sessionSeen || saved.stopAt != 0 || !saved.exempt.isEmpty() || saved.manualStopAt != 0;
        if (had) host.log("plug-in over (" + why + ")" + (saved.stopAt != 0 ? ", a stop had been sent at " + pct(saved.stopSoc) : "")
                + (saved.manualStopAt != 0 ? ", it had been stopped by hand (\"Stop charging\") at " + pct(saved.manualStopSoc) : "")
                + (saved.exempt.isEmpty() ? "" : ", it was a charge to 100 %"));
        boolean dirty = saved.stopAt != 0 || !saved.exempt.isEmpty() || !Float.isNaN(saved.peakSoc) || saved.manualStopAt != 0;
        saved.manualStopAt = 0;
        saved.manualStopSoc = Float.NaN;
        saved.manualStopBy = "";
        resumeElapsed = 0;
        manualConfirmDone = manualHeld = false;
        saved.stopAt = 0;
        saved.stopSoc = 0;
        saved.exempt = "";
        saved.peakSoc = Float.NaN;
        dirty |= saved.stops != 0;
        saved.stops = 0;
        if (dirty) host.save(saved);
        sessionSeen = false;
        reachedSince = 0;
        stopElapsed = 0;
        confirmDone = restartNoted = dcNoted = idleNoted = switchNoted = wouldNoted = stopHeld = socChecked = capNoted = false;
        stopChargeState = UNKNOWN;
    }

    // ------------------------------------------------------------------ what it knows

    /** As Custom Profiles reads the plug: connected is any value but 10 (not connected) and 0. */
    private boolean isPlugged() { return plug != UNKNOWN && plug != Vhal.PLUG_NOT_CONNECTED && plug != 0; }

    /** 0.8.4: the car has told its charge state (and not as "not available"). */
    private boolean stateKnown() { return chargeState != UNKNOWN; }

    /** 0.8.4: charging is the car's charge state 2; the power and current decide only while that state is not known. */
    private boolean isCharging() {
        if (stateKnown()) return chargeState == CS_CHARGING;
        return (!Float.isNaN(powerKw) && powerKw >= MIN_POWER_KW) || (!Float.isNaN(currentA) && currentA >= MIN_CURRENT_A);
    }

    /**
     * After a stop (or a resume): charging that began after it. With the charge state known: a 2 that came after it.
     * Otherwise a charging power or current that arrived after the stop (not one left over from before it).
     */
    private boolean freshCharging() {
        if (stateKnown()) return chargeState == CS_CHARGING && stateSeq > markSeq;
        return (powerAt > freshAfter && !Float.isNaN(powerKw) && powerKw >= MIN_POWER_KW)
                || (currentAt > freshAfter && !Float.isNaN(currentA) && currentA >= MIN_CURRENT_A);
    }

    /** After a stop: the car sent a non-charging power or current (zeros come at once: they are never old values). */
    private boolean freshIdle() {
        long since = freshAfter - STALE_MS;
        return (powerAt >= since && !Float.isNaN(powerKw) && powerKw < MIN_POWER_KW)
                || (currentAt >= since && !Float.isNaN(currentA) && currentA < MIN_CURRENT_A);
    }

    /** After a stop: the battery has risen above the limit (or above the level at the stop). */
    private boolean socRose() {
        return !Float.isNaN(soc) && soc >= Math.max(saved.stopSoc, cfg.limitPct) + SOC_RISE;
    }

    /** Charging as the status shows it: after a stop only by fresh values or a rising battery. */
    private boolean chargingNow() {
        if (saved.manualStopAt != 0) return stateKnown() ? freshCharging() : manualSocRose();   // 0.8.4: never power values after a manual stop
        if (saved.stopAt != 0 && saved.exempt.isEmpty()) return freshCharging() || (!stateKnown() && socRose());
        return isCharging();
    }

    private boolean due() {
        if (cfg.fullEveryDays <= 0) return false;
        long since = saved.lastFullAt != 0 ? saved.lastFullAt : saved.baselineAt;
        long age = host.wall() - since;
        return age >= cfg.fullEveryDays * 86_400_000L;
    }

    /**
     * The battery's capacity in kWh for the estimate below: the car's own figure (BatteryHealth.figure: the daily
     * record's last entry, else energy / level now, else BatteryHealth.FALLBACK_KWH), set by ChargeLimitModule.
     * Up to 0.7.1 this was a setting ("Usable battery capacity", 60.22 kWh by default, the spec sheet's figure).
     */
    private float capacityKwh = BatteryHealth.FALLBACK_KWH;

    public void setCapacityKwh(float kwh) { if (kwh > 1f && kwh < 500f) capacityKwh = kwh; }
    public float capacityKwh() { return capacityKwh; }

    /** Milliseconds until the limit at the present charging power, or -1 when that cannot be said. */
    public long etaMs() {
        if (!cfg.enabled || cfg.limitPct >= 100 || !connected || !isPlugged() || saved.stopAt != 0 || !saved.exempt.isEmpty() || saved.manualStopAt != 0) return -1;
        if (!isCharging()) return -1;     // 0.8.4: the car's charge state, not a power value it kept
        if (Float.isNaN(soc) || soc >= cfg.limitPct || Float.isNaN(powerKw) || powerKw < MIN_POWER_KW || capacityKwh <= 0) return -1;
        double kwh = (cfg.limitPct - soc) / 100.0 * capacityKwh;
        return (long) (kwh / powerKw * 3_600_000.0);
    }

    /** True while a stop may still be owed during this plug-in: the time to keep waking up for. */
    public boolean watching() {
        return cfg.enabled && cfg.limitPct < 100 && connected && isPlugged() && saved.exempt.isEmpty() && saved.manualStopAt == 0 && !(wouldNoted && !cfg.sendStop)
                && (saved.stopAt == 0 || (stopHeld && saved.stops <= MAX_RESTOPS && cfg.sendStop));   // after a stop: a re-stop may be owed
    }

    public Status status() {
        Status s = new Status();
        s.connected = connected; s.plugged = isPlugged(); s.charging = chargingNow();
        s.soc = soc; s.batteryWh = batteryWh; s.powerKw = powerKw; s.currentA = currentA; s.voltage = voltage;
        s.plug = plug; s.chargeState = chargeState; s.acSwitch = acSwitch;
        s.chargingFrom = !connected ? "" : stateKnown() ? "charge state" : "power";
        s.state = state;
        s.stopAt = saved.stopAt; s.stopSoc = saved.stopSoc; s.exempt = saved.exempt;
        s.lastFullAt = saved.lastFullAt; s.baselineAt = saved.baselineAt;
        s.nextFullDueAt = cfg.fullEveryDays > 0 ? (saved.lastFullAt != 0 ? saved.lastFullAt : saved.baselineAt) + cfg.fullEveryDays * 86_400_000L : 0;
        s.etaMs = etaMs();
        s.stopsSent = stopsSent;
        s.restops = Math.max(0, saved.stops - 1);
        s.manualStopAt = saved.manualStopAt;
        s.manualStopSoc = saved.manualStopSoc;
        s.manualStopBy = saved.manualStopBy;
        s.canResume = canResume();
        s.button = buttonState();
        s.startCeiling = startCeiling();
        return s;
    }

    private String chargeText() {
        return "switch " + (acSwitch == UNKNOWN ? "?" : String.valueOf(acSwitch))
                + ", power " + (Float.isNaN(powerKw) ? "?" : String.format(Locale.US, "%.2f kW", powerKw))
                + ", current " + (Float.isNaN(currentA) ? "?" : String.format(Locale.US, "%.1f A", currentA))
                + ", charge state " + (chargeState == UNKNOWN ? "?" : String.valueOf(chargeState));
    }

    /** 0.8.4: the car's charge states as seen on it. */
    public static String chargeStateText(int cs) {
        switch (cs) {
            case CS_NOT_CHARGING: return "not charging";
            case CS_STARTING: return "starting";
            case CS_CHARGING: return "charging";
            case CS_STOPPED_BY_REQUEST: return "stopped by request";
            default: return "not known, taken as not charging";
        }
    }

    public static String plugText(int plug) {
        if (plug == Vhal.PLUG_NOT_CONNECTED) return "not connected";
        if (plug == Vhal.PLUG_CONNECTED) return "connected";
        if (plug == 0) return "none";
        return "taken as connected";
    }

    private static String pct(float f) { return String.format(Locale.US, "%.1f %%", f); }

    private static long days(long ms) { return ms / 86_400_000L; }
}

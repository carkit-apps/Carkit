package dev.ex5.carkit.trip;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * "End a trip when the car turns off" (0.6.7, redone in 0.6.8 and 0.6.9), with no
 * Android in it (TripModule is the Android side).
 *
 * What the car does (from the car's own config and logs):
 *   - The Current Trip ("本次里程", area 2, Trip2) is kept by the head unit's MCU. It starts a new one by itself: with
 *     "Reset After Parking" (TRIP_FUNC_AUTO_RESET_OPTION 0x214072A9 = 3, sent as TripAutoRstMode 2 "AutoTrip", the same
 *     as the "4 hours" choice) at the first drive after about 4 hours switched off; with "Reset After Recharge" (1, sent
 *     as TripAutoRstMode 1 "AutoFuelCharge") after a charge or refuel.
 *   - The signal to the MCU has a request for exactly what is wanted (TripRstReq 3 = "ResetTrip2" in
 *     /vendor/etc/transfers/libapcp/apcp_signal_config.json), but the head unit's vehicle HAL never sends it: any write
 *     of TRIP_FUNC_RESET (0x212072A8) is sent as TripRstReq 1 = "ResetTrip1_All", the Tripmeter's reset. Carkit NEVER
 *     writes TRIP_FUNC_RESET.
 *   - The usage mode comes from the MCU log (McuUsage), not from the vehicle service (0x2140751C; UsageCheck).
 *
 * What Carkit does:
 *   - Always: Carkit's own "This drive": distance and time since the drive start after the last real switch-off,
 *     counted from the Current Trip's changes (also through the car's own resets). Nothing is written.
 *   - Switched on (off by default; it does NOT work yet: the option goes to 1 and back to 3, but the Current
 *     Trip may just go on; the car starts it again by itself after a long stop): at that drive start "the flip": TRIP_FUNC_AUTO_RESET_OPTION = 1 ("after
 *     recharge"), and FLIP_BACK_MS later back to what it was (3, "after parking", unless the car said otherwise).
 *     Once a flip in the stock app was followed by a new Current Trip 2 minutes into the next drive; whether the flip alone does that is not known. The Current Trip is
 *     watched for CHECK_MS: down to about 0 = CONFIRMED, else NOT CONFIRMED. The option is always put back; a put-back
 *     that could not be sent is saved and sent at the next chance.
 *
 * The rule:
 *   - Switched off = the car left driving (usage mode 13) and stayed out of it for at least offMinMs (60 s by
 *     default), seen in the MCU log; or the MCU's own count (TRIP line: Carti - NTT) says so; or a stop that is over in
 *     the MCU window read after a restart; or the head unit itself was off for HU_DOWN_MS or more. A switch-off makes a
 *     new drive "owed" (saved).
 *   - Not a switch-off: a stop shorter than offMinMs (P with the driver in the seat stays 13), a restart of the head
 *     unit while driving, a restart of Carkit.
 *   - The new drive starts SETTLE_MS after the usage mode becomes 13 (or, usage mode not known, the gear leaves P).
 *     If the Current Trip already reads about 0 there (the car started one itself) nothing is written ("skipped").
 *   - "New trip now" (the card, or ADB) does the same at once while the car is on: refused only while the MCU says the
 *     car is switched off (usage mode 0 or 1), where the car does not take the option.
 */
public final class TripRules {
    public static final int UNKNOWN = Integer.MIN_VALUE;
    public static final int UM_ABANDONED = McuUsage.ABANDONED, UM_INACTIVE = McuUsage.INACTIVE, UM_CONVENIENCE = McuUsage.CONVENIENCE,
            UM_ACTIVE = McuUsage.ACTIVE, UM_DRIVING = McuUsage.DRIVING;
    /** The only property Carkit writes for trips. */
    public static final int TRIP_FUNC_AUTO_RESET_OPTION = 0x214072A9;
    /** Its values (ecarx TripData: ITripData.AUTO_RESET_OPTION_4_HOURS, _CHARGING, _PARKING_OIL, _PARKING). */
    public static final int OPTION_4_HOURS = 0, OPTION_RECHARGE = 1, OPTION_PARKING_OIL = 2, OPTION_PARKING = 3;
    /** The flip goes to "after recharge" and back to this unless the car has said what it is set to (3). */
    public static final int FLIP_VALUE = OPTION_RECHARGE, RESTORE_DEFAULT = OPTION_PARKING;
    public static final int AREA_TRIPMETER = 1, AREA_CURRENT = 2;
    /** Android's VehicleGear. */
    public static final int GEAR_N = 1, GEAR_R = 2, GEAR_P = 4, GEAR_D = 8;

    public static final long OFF_MIN_DEFAULT_MS = 60_000, OFF_MIN_MAX_MS = 3_600_000;
    public static final long SETTLE_MS = 5_000, FLIP_BACK_MS = 2_000, ASK_EVERY_MS = 60_000, CHECK_MS = 6 * 60_000,
            HU_DOWN_MS = 5 * 60_000, ALIVE_EVERY_MS = 60_000, NO_USAGE_MS = 90_000, RESTORE_RETRY_MS = 30_000;
    /** "New trip now" at most once in this time; a tap within it is ignored, not logged (0.7.2). */
    public static final long NOW_MIN_GAP_MS = 2_000;
    /** What newTripNow answers to a tap within NOW_MIN_GAP_MS of the last. */
    public static final String IGNORED = "ignored: tapped again within 2 s";
    /** About 0 km, and a time this short, is a trip that has just started. */
    public static final float ZERO_KM = 0.05f;
    public static final int NEW_TRIP_MAX_S = 120;

    public static final String T_OFF = "trip-off", T_RESET = "trip-reset", T_BACK = "trip-back", T_ASK = "trip-ask", T_CHECK = "trip-check",
            T_ALIVE = "trip-alive", T_NO_USAGE = "trip-no-usage";

    public static final class Config {
        public boolean on = false;
        public long offMinMs = OFF_MIN_DEFAULT_MS;
        /** What the flip puts back when the car has not said (0..3). */
        public int restoreOption = RESTORE_DEFAULT;
    }

    /** What is kept across restarts (TripSettings). */
    public static final class Saved {
        public boolean owed;
        public long owedAt;
        public String owedWhy = "";
        public long lastAlive;
        /** The last time the MCU said "driving" (saved with lastAlive). */
        public long lastDrivingAt;
        public long lastNewTripAt;
        public String lastResult = "";
        public long lastResultAt;
        public int flips, confirmed, notConfirmed, skipped;
        /** The option value still to be put back after a flip (UNKNOWN: none). */
        public int restoreOwed = UNKNOWN;
        /** Carkit's own "This drive": since when, and how far and long (km, s). */
        public long driveSince;
        public float driveKm;
        public int driveS;
        /** The Current Trip as last counted into the drive (NaN / UNKNOWN: not yet). */
        public float driveLastKm = Float.NaN;
        public int driveLastS = UNKNOWN;
        /** 0.9.0: the drives begun after a switch-off since this version was installed (Comfort counts its trips by it). */
        public int drives;
    }

    public interface Host {
        /** Wall clock, ms. */
        long now();
        void later(String timer, long delayMs);
        void cancel(String timer);
        void log(String line);
        /** Sets TRIP_FUNC_AUTO_RESET_OPTION (the only write); false when there is no connection. */
        boolean writeOption(int value);
        /** Asks the car for all current values (they come back through onTrip and the MCU log). */
        void askAll();
        void save(Saved s);
    }

    private final Host host;
    private Config config;
    private final Saved saved;

    private int usage = UNKNOWN;     // raw usage mode (MCU)
    private String usageFrom = "";
    private long offSince;           // wall ms when the car left driving; 0 = driving or not known
    private boolean resetPlanned;
    private boolean usageEverSeen;
    private int gear = UNKNOWN;
    private float tripKm = Float.NaN, curKm = Float.NaN;
    private int tripS = UNKNOWN, curS = UNKNOWN;

    private int option = UNKNOWN;    // TRIP_FUNC_AUTO_RESET_OPTION as the car last said (it rarely does)
    private boolean connected;

    // the check after a flip
    private boolean checking;
    private long lastNowAt = Long.MIN_VALUE;   // the last "New trip now" taken (not saved: a restart allows the next at once)
    private String checkWho = "";
    private float beforeCur = Float.NaN;
    private int beforeCurS = UNKNOWN;
    private long flippedAt;

    public TripRules(Host host, Config config, Saved saved) {
        this.host = host;
        this.config = config;
        this.saved = saved;
    }

    // ------------------------------------------------------------------ life

    /** The service started. A head unit that was off for HU_DOWN_MS or more: the car was switched off. */
    public void start() {
        long now = host.now();
        if (saved.lastAlive != 0 && now - saved.lastAlive >= HU_DOWN_MS) {
            long gap = now - saved.lastAlive;
            if (!saved.owed) {
                owe(saved.lastAlive, "the head unit was off from " + clock(saved.lastAlive) + " to " + clock(now) + " (" + minutes(gap)
                        + "): the car was switched off");
            } else {
                host.log("the head unit was off for " + minutes(gap) + "; a new drive was already owed (" + saved.owedWhy + ")");
            }
        } else if (saved.lastAlive != 0) {
            host.log("Carkit (or the head unit) restarted after " + ((now - saved.lastAlive) / 1000) + " s: not a switch-off, the trip goes on"
                    + (saved.owed ? " (a new drive is still owed: " + saved.owedWhy + ")" : ""));
        }
        alive();
    }

    public void stop() {
        saved.lastAlive = host.now();
        if (usage == UM_DRIVING) saved.lastDrivingAt = saved.lastAlive;
        host.save(saved);
    }

    public void setConfig(Config c) {
        config = c;
        if (!c.on && checking) {
            // a flip already sent is still put back and checked; nothing new is sent
            host.log("switched off while a flip is being checked: the check goes on (the option is put back as planned)");
        }
    }

    public Config config() { return config; }

    public void onConnected() {
        connected = true;
        host.later(T_NO_USAGE, NO_USAGE_MS);
        if (saved.restoreOwed != UNKNOWN) host.later(T_BACK, FLIP_BACK_MS);
    }

    /** Nothing is decided on old values: they are unknown until the car sends them again. */
    public void onDisconnected() {
        connected = false;
        usage = UNKNOWN;
        usageFrom = "";
        gear = UNKNOWN;
        tripKm = curKm = Float.NaN;
        tripS = curS = UNKNOWN;
        if (offSince != 0) host.cancel(T_OFF);
        offSince = 0;
        if (resetPlanned) { host.cancel(T_RESET); resetPlanned = false; }
        if (checking) {
            finish();
            result("check cut by the lost connection to the car: effect not seen");
            saved.notConfirmed++;
            host.save(saved);
        }
        host.cancel(T_NO_USAGE);
        host.cancel(T_BACK);         // the put-back stays saved (restoreOwed) and is sent after the reconnection
    }

    // ------------------------------------------------------------------ the car

    /** A usage mode from the MCU log (raw: 0, 1, 2, 11, 13), at now. */
    public void onUsage(int value, String source) { onUsage(value, source, host.now()); }

    /** A usage mode from the MCU log (raw: 0, 1, 2, 11, 13); source: the kind of line; at: when the MCU wrote it (at most now). */
    public void onUsage(int value, String source, long at) {
        long now = host.now();
        if (at > now) at = now;
        long drivingBefore = saved.lastDrivingAt;
        if (value == UM_DRIVING && at > saved.lastDrivingAt) saved.lastDrivingAt = at;
        if (value == usage) return;
        int was = usage;
        usage = value;
        usageFrom = source;
        usageEverSeen = true;
        host.log("usage mode " + McuUsage.text(value) + " (MCU " + source + ")" + (was == UNKNOWN ? "" : ", was " + McuUsage.text(was)));
        // 0.7.1: a put-back held while the car was switched off goes out as soon as it is on again (not up to
        // RESTORE_RETRY_MS later), so a drive start or "New trip now" right after is not refused for it.
        if (connected && saved.restoreOwed != UNKNOWN && value != UM_ABANDONED && value != UM_INACTIVE
                && (was == UM_ABANDONED || was == UM_INACTIVE)) {
            host.cancel(T_BACK);
            putBack();
        }
        if (value == UM_DRIVING) {
            host.save(saved);       // lastDrivingAt, for the MCU's count after a restart
            if (offSince != 0) {
                host.cancel(T_OFF);
                // A stop that is over already when Carkit sees it (the MCU window read after a restart): long enough,
                // and newer than any drive seen before, it was a switch-off Carkit did not see happen.
                if (!saved.owed && at - offSince >= config.offMinMs && at > drivingBefore) {
                    owe(offSince, "out of driving from " + clock(offSince) + " to " + clock(at) + " (" + minutes(at - offSince) + ", in the MCU log)");
                } else if (!saved.owed) {
                    host.log("ready again after " + ((at - offSince) / 1000) + " s: shorter than " + (config.offMinMs / 1000)
                            + " s, not a switch-off; the same trip goes on");
                }
            }
            offSince = 0;
            if (saved.owed && !resetPlanned) planStart("ready (usage mode 13)");
        } else {
            if (was == UM_DRIVING) {
                offSince = at;
                if (saved.owed) host.log("left driving; a new drive is already owed (" + saved.owedWhy + ")");
                else host.later(T_OFF, Math.max(0, config.offMinMs - (now - at)));
            }
            if (resetPlanned) {
                host.cancel(T_RESET);
                resetPlanned = false;
                host.log("left driving before the new drive was started: still owed for the next drive start");
            }
        }
    }

    /**
     * A TRIP line of the MCU log: the car has been out of driving for offSec seconds (the MCU's own count), usage mode
     * um. Makes a new drive owed when that is long enough and that stop has not ended already.
     */
    public void onMcuOff(int um, long offSec, long ntt) { onMcuOff(um, offSec, ntt, host.now()); }

    /** As above; at: when the MCU wrote the line (at most now). */
    public void onMcuOff(int um, long offSec, long ntt, long at) {
        if (um == UM_DRIVING || offSec < 0) return;
        long now = host.now();
        if (at > now) at = now;
        long offStart = at - offSec * 1000;
        if (saved.lastDrivingAt > offStart + 15_000) return;    // a stop that has ended since (an old line)
        if (saved.owed || offSec * 1000 < config.offMinMs) return;
        if (offSince != 0) host.cancel(T_OFF);
        owe(offStart, "the car switched off at about " + clock(offStart) + " (the MCU counts " + minutes(offSec * 1000)
                + " out of driving, usage mode " + McuUsage.text(um) + ")");
    }

    /** CURRENT_GEAR (Android's VehicleGear). Used only while the usage mode is not known. */
    public void onGear(int g) {
        int was = gear;
        gear = g;
        if (usage != UNKNOWN || g == was) return;
        if ((g == GEAR_D || g == GEAR_R) && saved.owed && !resetPlanned) planStart("gear " + gearText(g) + " (usage mode not known)");
        else if (g == GEAR_P && resetPlanned) {
            host.cancel(T_RESET);
            resetPlanned = false;
            host.log("back in P before the new drive was started: still owed");
        }
    }

    /** TRIP_DI_TOTAL_DISTANCE (km) or TRIP_DI_TOTAL_DURATION (s), area 1 Tripmeter, 2 Current Trip. */
    public void onTrip(boolean distance, int area, float value, int status) {
        boolean ok = status == 0 && !Float.isNaN(value);
        if (distance) {
            if (area == AREA_CURRENT) {
                curKm = ok ? value : Float.NaN;
                if (ok) countKm(value);
            } else if (area == AREA_TRIPMETER) tripKm = ok ? value : Float.NaN;
        } else {
            int s = ok ? Math.round(value) : UNKNOWN;
            if (area == AREA_CURRENT) {
                curS = s;
                if (ok) countS(s);
            } else if (area == AREA_TRIPMETER) tripS = s;
        }
        if (checking) evaluate(false);
    }

    /** TRIP_FUNC_AUTO_RESET_OPTION as the car sends it (0..3). */
    public void onOption(int value) { option = value; }

    public void onTimer(String timer) {
        long now = host.now();
        switch (timer) {
            case T_OFF:
                if (offSince != 0 && usage != UM_DRIVING && usage != UNKNOWN && !saved.owed) {
                    owe(offSince, "the car switched off at " + clock(offSince) + " (out of driving for " + ((now - offSince) / 1000)
                            + " s, usage mode " + McuUsage.text(usage) + ")");
                }
                break;
            case T_RESET:
                resetPlanned = false;
                boolean driving = usage == UM_DRIVING || (usage == UNKNOWN && (gear == GEAR_D || gear == GEAR_R));
                if (!driving || !saved.owed) break;
                newDrive("the drive start after a switch-off", true);
                break;
            case T_BACK:
                putBack();
                break;
            case T_ASK:
                if (checking) {
                    host.askAll();
                    host.later(T_ASK, ASK_EVERY_MS);
                }
                break;
            case T_CHECK:
                if (checking) evaluate(true);
                break;
            case T_ALIVE:
                alive();
                break;
            case T_NO_USAGE:
                if (!usageEverSeen) host.log("no usage mode in the MCU log " + (NO_USAGE_MS / 1000) + " s after the connection: switch-offs are told"
                        + " from the head unit's own restarts, drive starts from the gear");
                break;
            default:
                break;
        }
    }

    // ------------------------------------------------------------------ by hand

    /** "New trip now": at once, whenever the car is on. Returns what happened, for the screen. */
    public String newTripNow(String who) {
        long t = host.now();
        if (lastNowAt != Long.MIN_VALUE && t >= lastNowAt && t - lastNowAt < NOW_MIN_GAP_MS) return IGNORED;   // a second tap: not logged
        if (checking) return said(who, "busy: the last flip is still being checked");
        if (usage == UM_ABANDONED || usage == UM_INACTIVE) return said(who, "not sent: the car is switched off (usage mode " + McuUsage.text(usage) + ")");
        lastNowAt = t;                  // taken: the next one not before NOW_MIN_GAP_MS
        if (resetPlanned) { host.cancel(T_RESET); resetPlanned = false; }
        boolean wasOwed = saved.owed;
        startDrive(who);
        if (wasOwed) saved.drives++;        // the drive that was owed begins here; a tap in the middle of a drive is no new one
        saved.owed = false;
        if (!config.on) {
            result("New trip now (" + who + "): Carkit's \"This drive\" starts again; nothing written (\"End a trip when the car turns off\" is off)");
            host.save(saved);
            return saved.lastResult;
        }
        flip(who, wasOwed);
        return checking ? "sent: the flip; watching the Current Trip for " + (CHECK_MS / 60_000) + " min" : saved.lastResult;
    }

    /** A refusal of "New trip now", logged once (the result lines log themselves). */
    private String said(String who, String r) {
        host.log("New trip now (" + who + "): " + r);
        return r;
    }

    // ------------------------------------------------------------------ inside

    private void planStart(String why) {
        resetPlanned = true;
        host.later(T_RESET, SETTLE_MS);
        host.log("drive start with a new drive owed (" + saved.owedWhy + "), " + why + ": "
                + (config.on ? "new drive and the flip in " + (SETTLE_MS / 1000) + " s" : "Carkit's \"This drive\" starts again in " + (SETTLE_MS / 1000)
                + " s; nothing written (switched off)"));
    }

    private void owe(long at, String why) {
        saved.owed = true;
        saved.owedAt = at;
        saved.owedWhy = why;
        host.save(saved);
        host.log("new drive owed: " + why + "; the next drive start begins a new one" + (config.on ? "" : " (switched off: only Carkit's own figures)"));
    }

    /** A drive start after a switch-off (automatic). */
    private void newDrive(String who, boolean automatic) {
        startDrive(who);
        saved.drives++;
        saved.owed = false;
        if (!config.on) {
            result("new drive at " + clock(host.now()) + " (" + who + "): Carkit's \"This drive\" starts again; switched off, nothing written");
            host.save(saved);
            return;
        }
        if (!Float.isNaN(curKm) && curKm <= ZERO_KM && (curS == UNKNOWN || curS <= NEW_TRIP_MAX_S)) {
            saved.skipped++;
            saved.lastNewTripAt = host.now();
            result("the Current Trip already reads " + km(curKm) + ", " + secs(curS) + " (the car started a new one itself): nothing written (" + who + ")");
            host.save(saved);
            return;
        }
        flip(who, true);
    }

    /** What the flip puts back: the car's own value when it has said one, else the setting (3). */
    private int restoreValue() {
        if (option != UNKNOWN && option != FLIP_VALUE && option >= OPTION_4_HOURS && option <= OPTION_PARKING) return option;
        return config.restoreOption >= OPTION_4_HOURS && config.restoreOption <= OPTION_PARKING ? config.restoreOption : RESTORE_DEFAULT;
    }

    /** The flip: the auto-reset option to "after recharge" now, back FLIP_BACK_MS later; then the Current Trip watched. */
    private void flip(String who, boolean owedBefore) {
        int back = restoreValue();
        if (back == OPTION_RECHARGE || back == OPTION_PARKING_OIL) {
            result("not done (" + who + "): the car's auto-reset option is " + back + " (\"after recharge\" already), so there is nothing to flip");
            host.save(saved);
            return;
        }
        if (saved.restoreOwed != UNKNOWN) {
            result("not done (" + who + "): the last flip has not been put back yet (" + saved.restoreOwed + " still to send)");
            host.save(saved);
            return;
        }
        beforeCur = curKm;
        beforeCurS = curS;
        boolean sent = host.writeOption(FLIP_VALUE);
        if (!sent) {
            saved.owed = owedBefore;
            if (owedBefore) saved.drives--;     // owed again: tripNumber() stays the same
            result("NOT SENT (" + who + "): 0x214072a9 (TRIP_FUNC_AUTO_RESET_OPTION) = " + FLIP_VALUE + ", no connection to the car"
                    + (owedBefore ? "; still owed" : ""));
            host.save(saved);
            return;
        }
        saved.restoreOwed = back;
        saved.flips++;
        flippedAt = host.now();
        checking = true;
        checkWho = who;
        host.log("WRITE 0x214072a9 (TRIP_FUNC_AUTO_RESET_OPTION) = " + FLIP_VALUE + " (\"Reset After Recharge\"; " + who
                + "; the flip), back to " + back + " in " + (FLIP_BACK_MS / 1000) + " s; Current Trip before: " + km(beforeCur) + ", " + secs(beforeCurS));
        host.save(saved);
        host.later(T_BACK, FLIP_BACK_MS);
        host.later(T_ASK, ASK_EVERY_MS);
        host.later(T_CHECK, CHECK_MS);
        evaluate(false);                // values that came in with the write itself
    }

    /** Puts the option back; a put-back that cannot be sent now is tried again (it is saved). */
    private void putBack() {
        int back = saved.restoreOwed;
        if (back == UNKNOWN) return;
        if (usage == UM_ABANDONED || usage == UM_INACTIVE) {
            host.log("the option is to go back to " + back + ", but the car is switched off: sent when it is on again");
            host.later(T_BACK, RESTORE_RETRY_MS);
            return;
        }
        if (!host.writeOption(back)) {
            host.log("NOT SENT: the option back to " + back + " (no connection); tried again");
            host.later(T_BACK, RESTORE_RETRY_MS);
            return;
        }
        saved.restoreOwed = UNKNOWN;
        host.log("WRITE 0x214072a9 (TRIP_FUNC_AUTO_RESET_OPTION) = " + back + ": put back after the flip");
        host.save(saved);
    }

    /**
     * fin: CHECK_MS have passed. Before that, a Current Trip at about 0 (or its time going down) ends the check early.
     */
    private void evaluate(boolean fin) {
        boolean reset = !Float.isNaN(curKm) && curKm <= ZERO_KM
                && ((!Float.isNaN(beforeCur) && beforeCur > ZERO_KM) || (beforeCurS != UNKNOWN && curS != UNKNOWN && curS < beforeCurS)
                || (Float.isNaN(beforeCur) && beforeCurS == UNKNOWN));
        boolean timeDown = beforeCurS != UNKNOWN && curS != UNKNOWN && curS < beforeCurS - 5;
        if (reset || timeDown) {
            finish();
            saved.confirmed++;
            saved.lastNewTripAt = host.now();
            result("new Current Trip CONFIRMED after the flip (" + checkWho + "): " + km(beforeCur) + " -> " + km(curKm) + ", "
                    + ((host.now() - flippedAt) / 1000) + " s after it");
            host.save(saved);
            return;
        }
        if (!fin) return;
        finish();
        saved.notConfirmed++;
        result("NOT CONFIRMED (" + checkWho + "): " + (Float.isNaN(curKm) ? "no Current Trip value from the car since the flip"
                : "the Current Trip still reads " + km(curKm) + ", " + secs(curS)) + " " + (CHECK_MS / 60_000) + " min after the flip");
        host.save(saved);
    }

    private void finish() {
        checking = false;
        host.cancel(T_ASK);
        host.cancel(T_CHECK);
    }

    private void result(String text) {
        saved.lastResult = text;
        saved.lastResultAt = host.now();
        host.log(text);
    }

    private void alive() {
        saved.lastAlive = host.now();
        if (usage == UM_DRIVING) saved.lastDrivingAt = saved.lastAlive;
        host.save(saved);
        host.later(T_ALIVE, ALIVE_EVERY_MS);
    }

    // ---- Carkit's own "This drive"

    private void startDrive(String who) {
        saved.driveSince = host.now();
        saved.driveKm = 0f;
        saved.driveS = 0;
        saved.driveLastKm = curKm;
        saved.driveLastS = curS;
        host.log("This drive starts again (" + who + "); Current Trip " + km(curKm) + ", " + secs(curS));
    }

    /** The Current Trip's changes into the drive: a rise is added; a drop (the car's own reset) counts from 0. */
    private void countKm(float v) {
        float last = saved.driveLastKm;
        saved.driveLastKm = v;
        if (saved.driveSince == 0 || Float.isNaN(last)) return;
        float d = v >= last - 0.001f ? v - last : v;
        if (d > 0 && d < 50f) saved.driveKm += d;
    }

    private void countS(int s) {
        int last = saved.driveLastS;
        saved.driveLastS = s;
        if (saved.driveSince == 0 || last == UNKNOWN) return;
        int d = s >= last ? s - last : s;
        if (d > 0 && d < 3600) saved.driveS += d;
    }

    // ------------------------------------------------------------------ status

    public int usage() { return usage; }
    public String usageFrom() { return usageFrom; }
    public long offSince() { return offSince; }
    public boolean checking() { return checking; }
    public boolean resetPlanned() { return resetPlanned; }
    public float currentKm() { return curKm; }
    public int currentS() { return curS; }
    public float tripmeterKm() { return tripKm; }
    public int option() { return option; }
    public int tripmeterS() { return tripS; }
    public int gear() { return gear; }
    public Saved saved() { return saved; }

    /**
     * 0.9.0: the number of this trip, for Comfort ("once per trip", "once every 3 trips"). It goes up when a switch-off has
     * been seen (OFF_MIN out of driving, not SETTLE_MS into the next drive), so the whole next drive, its first seconds
     * included, has one number; a stop shorter than that, a restart of Carkit and "New trip now" in the middle of a drive
     * keep it.
     */
    public int tripNumber() { return saved.drives + (saved.owed ? 1 : 0); }

    /** On as far as Carkit can tell: true, false, or null (not known). */
    public Boolean carOn() {
        if (usage == UM_ABANDONED || usage == UM_INACTIVE) return false;
        if (usage != UNKNOWN) return true;
        if (gear == GEAR_D || gear == GEAR_R || gear == GEAR_N) return true;
        return null;
    }

    public static String usageText(int u) { return McuUsage.text(u); }

    static String gearText(int g) {
        switch (g) {
            case GEAR_N: return "N";
            case GEAR_R: return "R";
            case GEAR_P: return "P";
            case GEAR_D: return "D";
            default: return g == UNKNOWN ? "?" : String.valueOf(g);
        }
    }

    static String km(float v) { return Float.isNaN(v) ? "? km" : String.format(Locale.US, "%.1f km", v); }
    static String secs(int s) { return s == UNKNOWN ? "? min" : s < 120 ? s + " s" : (s / 60) + " min"; }
    static String minutes(long ms) { long m = ms / 60_000; return m < 120 ? m + " min" : (m / 60) + " h " + (m % 60) + " min"; }

    static String clock(long at) { return new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date(at)); }
}

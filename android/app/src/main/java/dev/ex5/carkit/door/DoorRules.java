package dev.ex5.carkit.door;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

import dev.ex5.carkit.vhal.Vhal;

/**
 * 0.6.1, "Stop charging when a door opens": the rules, with nothing of Android in them
 * (desk-tested in DoorRulesTest). Off by default.
 *
 * A chosen door opening while the car is plugged in and charging stops AC charging (the same "Stop charging" as the
 * desktop icon: it stays stopped until unplugged, and "Resume charging" undoes it), but only once the battery has
 * gained at least minGainPct since the plug-in, so that opening the door right after plugging in does not stop it.
 * After a "Resume charging" the gain counts again from the level at the resume.
 *
 * 0.6.2: where the doors come from. 0.6.1 read Android's DOOR_POS (0x16400B00), which the EX5 never fills. Now:
 * - the EX5's own door signal, Vhal.CAR_STATE (0x214174A3, int32 vector): index 0 driver, 1 front passenger,
 *   2 rear left, 3 rear right, 5 boot (4 is the bonnet, not used); 1 = open, 2 = closed, 0 = unknown;
 * - the boot also from Vhal.TRUNK_STATUS (0x214073BC): 1 = fully closed, 0 = unknown, anything else = not closed
 *   (moving, stopped half way, fully open, half closed);
 * - DOOR_POS only as a fallback, and only once it has ever carried a value above 0 (until then it says nothing).
 *
 * Each door's state is the sources together: open when any source says open, closed when none says open and at
 * least one says closed, unknown otherwise. **Only a change from closed to open counts as an opening.** So unknown
 * (0, or no value yet) never counts as open; the first value of a door after a start is its state, not an opening;
 * and a door that is already open when charging starts does nothing until it has closed and opens again. The
 * boot's two sources moving one after the other (the tailgate's status first, the vector later) make one opening.
 */
public final class DoorRules {
    public static final int DOOR_DRIVER = 1, DOOR_PASSENGER = 2, DOOR_REAR_LEFT = 4, DOOR_REAR_RIGHT = 8, DOOR_BOOT = 16;
    /** Android's area ids for the doors (VehicleAreaDoor), for the DOOR_POS fallback. */
    public static final int AREA_ROW1_LEFT = 0x00000001, AREA_ROW1_RIGHT = 0x00000004, AREA_ROW2_LEFT = 0x00000010,
            AREA_ROW2_RIGHT = 0x00000040, AREA_REAR = 0x20000000;
    public static final float GAIN_DEFAULT = 1f, GAIN_MAX = 20f;
    /** Unplugged this long: the plug-in is over and the next one starts a new count. */
    public static final long UNPLUG_MS = 10_000;

    /** A door's state. */
    public static final int UNKNOWN = 0, OPEN = 1, CLOSED = 2;
    /** The doors in the order of their bits (1, 2, 4, 8, 16). */
    public static final int[] DOORS = { DOOR_DRIVER, DOOR_PASSENGER, DOOR_REAR_LEFT, DOOR_REAR_RIGHT, DOOR_BOOT };
    /** For each door (in DOORS' order) its index in CAR_STATE. */
    public static final int[] CAR_STATE_INDEX = { Vhal.CAR_STATE_DRIVER, Vhal.CAR_STATE_PASSENGER, Vhal.CAR_STATE_REAR_LEFT,
            Vhal.CAR_STATE_REAR_RIGHT, Vhal.CAR_STATE_BOOT };
    public static final int BOOT = 4;
    /** For each door (in DOORS' order) its DOOR_POS area. */
    public static final int[] DOOR_POS_AREA = { AREA_ROW1_LEFT, AREA_ROW1_RIGHT, AREA_ROW2_LEFT, AREA_ROW2_RIGHT, AREA_REAR };

    public static final class Config {
        public boolean on;
        public int doors = DOOR_DRIVER;
        public float minGainPct = GAIN_DEFAULT;
    }

    public interface Host {
        void log(String line);
        /** "Stop charging" (ChargeLimiter.manualStop); answers with its M_* code. */
        String stopCharging(String who);
        /** The level at the plug-in (or the last resume) changed: kept across a restart (NaN = none). */
        void saveBase(float soc);
    }

    private final Host host;
    private Config cfg;
    private float base;
    private boolean plugged, charging;
    private float soc = Float.NaN;
    private long unpluggedSince = -1;
    private int stops;
    private String lastAction = "";

    /** Per door (DOORS' order): what CAR_STATE says, what DOOR_POS says (once in use), and the doors together. */
    private final int[] fromCarState = new int[5], fromDoorPos = new int[5], state = new int[5];
    /** The boot from TRUNK_STATUS. */
    private int fromTrunk = UNKNOWN;
    private final Map<Integer, Integer> doorPos = new HashMap<>();
    private boolean doorPosInUse;
    private int carStateValues, trunkValues;

    public DoorRules(Host host, Config cfg, float savedBase) {
        this.host = host;
        this.cfg = cfg;
        this.base = savedBase;
    }

    public void setConfig(Config c) { cfg = c; }

    /** The charge limit's view, after each value from the car. */
    public void onCharge(boolean plugged, boolean charging, float soc, long now) {
        this.charging = charging;
        if (!Float.isNaN(soc)) this.soc = soc;
        if (plugged) {
            unpluggedSince = -1;
            if (!this.plugged) this.plugged = true;
            if (Float.isNaN(base) && !Float.isNaN(this.soc)) setBase(this.soc, "plug-in");
            else if (!Float.isNaN(base) && !Float.isNaN(this.soc) && this.soc < base - 2f) setBase(this.soc, "the battery is lower than at the last count: a new plug-in");
        } else {
            if (unpluggedSince < 0) unpluggedSince = now;
            if (this.plugged && now - unpluggedSince >= UNPLUG_MS) {
                this.plugged = false;
                if (!Float.isNaN(base)) setBase(Float.NaN, "unplugged");
            } else if (!this.plugged && !Float.isNaN(base) && now - unpluggedSince >= UNPLUG_MS) {
                setBase(Float.NaN, "unplugged");
            }
        }
    }

    /** "Resume charging": the gain counts again from here. */
    public void onResume() { if (!Float.isNaN(soc)) setBase(soc, "resume"); }

    private void setBase(float v, String why) {
        base = v;
        host.saveBase(v);
        if (!Float.isNaN(v)) host.log(String.format(Locale.US, "door rule: counting from %.1f %% (%s)", v, why));
    }

    // ---------------------------------------------------------------- the doors

    /** One value of CAR_STATE (0x214174A3), the whole vector. Null or a value the car marks as not available: all unknown. */
    public void onCarState(int[] v) {
        carStateValues++;
        for (int i = 0; i < DOORS.length; i++) {
            int idx = CAR_STATE_INDEX[i];
            fromCarState[i] = fromCarState(v == null || idx >= v.length ? -1 : v[idx]);
        }
        for (int i = 0; i < DOORS.length; i++) update(i, "carState");
    }

    /** One value of TRUNK_STATUS (0x214073BC); -1 = not available. */
    public void onTrunk(int v) {
        trunkValues++;
        fromTrunk = fromTrunk(v);
        update(BOOT, "trunkStatus " + v);
    }

    /** One value of DOOR_POS (area, value): a fallback, used only once it has ever read above 0. */
    public void onDoorPos(int area, int value) {
        doorPos.put(area, value);
        if (!doorPosInUse) {
            if (value <= 0) return;
            doorPosInUse = true;
            host.log("door rule: DOOR_POS (0x16400B00) reads above 0 for the first time (area 0x" + Integer.toHexString(area)
                    + " = " + value + "): used beside the car's door signal from now on");
            for (Map.Entry<Integer, Integer> e : doorPos.entrySet()) {
                int i = indexOf(doorOf(e.getKey()));
                if (i >= 0) fromDoorPos[i] = e.getValue() > 0 ? OPEN : CLOSED;
            }
            for (int i = 0; i < DOORS.length; i++) update(i, "doorPos");
            return;
        }
        int i = indexOf(doorOf(area));
        if (i < 0) return;
        fromDoorPos[i] = value > 0 ? OPEN : CLOSED;
        update(i, "doorPos");
    }

    private void update(int i, String source) {
        int was = state[i];
        int now = combine(fromCarState[i], doorPosInUse ? fromDoorPos[i] : UNKNOWN, i == BOOT ? fromTrunk : UNKNOWN);
        if (now == was) return;
        state[i] = now;
        String name = name(DOORS[i], 0);
        host.log("door rule: " + name + " " + word(was) + " -> " + word(now) + " (" + source + ")");
        if (was == CLOSED && now == OPEN) opened(DOORS[i], name);
    }

    /** One value of CAR_STATE at a door's index (-1 = none): OPEN, CLOSED or UNKNOWN. */
    public static int fromCarState(int raw) { return raw == Vhal.CAR_STATE_OPEN ? OPEN : raw == Vhal.CAR_STATE_CLOSED ? CLOSED : UNKNOWN; }
    /** TRUNK_STATUS (-1 = none): 1 closed, 0 or none unknown, anything else open (not closed). */
    public static int fromTrunk(int raw) { return raw == Vhal.TRUNK_CLOSED ? CLOSED : raw <= 0 ? UNKNOWN : OPEN; }
    /** DOOR_POS (-1 = none, or not in use because it never read above 0): above 0 open, 0 closed. */
    public static int fromDoorPos(int raw) { return raw < 0 ? UNKNOWN : raw > 0 ? OPEN : CLOSED; }

    /**
     * A door's state from its raw values (-1 = no value): the same as the rule's (any source open = open). Used by the
     * Home Assistant bridge's "doors" sensor, which sees only raw values. doorPos must be -1 unless DOOR_POS is in use.
     */
    public static int doorState(int carState, int doorPos, int trunk) {
        return combine(fromCarState(carState), fromDoorPos(doorPos), fromTrunk(trunk));
    }

    private static int combine(int a, int b, int c) {
        if (a == OPEN || b == OPEN || c == OPEN) return OPEN;
        if (a == CLOSED || b == CLOSED || c == CLOSED) return CLOSED;
        return UNKNOWN;
    }

    private void opened(int door, String name) {
        if (!cfg.on) return;
        if ((cfg.doors & door) == 0) { note(name + " opened: not one of the chosen doors"); return; }
        if (!plugged || !charging) { note(name + " opened: not " + (!plugged ? "plugged in" : "charging") + ", nothing to stop"); return; }
        float gained = Float.isNaN(base) || Float.isNaN(soc) ? Float.NaN : soc - base;
        if (Float.isNaN(gained) || gained + 1e-4f < cfg.minGainPct) {
            note(String.format(Locale.US, "%s opened: only %s gained since the %s, %.1f %% needed: not stopped", name,
                    Float.isNaN(gained) ? "?" : String.format(Locale.US, "%.1f %%", gained), "plug-in or the last resume", cfg.minGainPct));
            return;
        }
        String r = host.stopCharging("the " + name + " opening");
        stops++;
        note(String.format(Locale.US, "%s opened after %.1f %% gained: \"Stop charging\" answered %s", name, gained, r));
    }

    private void note(String s) { lastAction = s; host.log("door rule: " + s); }

    private static int indexOf(int door) {
        for (int i = 0; i < DOORS.length; i++) if (DOORS[i] == door) return i;
        return -1;
    }

    private static String word(int s) { return s == OPEN ? "open" : s == CLOSED ? "closed" : "unknown"; }

    public static int doorOf(int area) {
        switch (area) {
            case AREA_ROW1_LEFT: return DOOR_DRIVER;
            case AREA_ROW1_RIGHT: return DOOR_PASSENGER;
            case AREA_ROW2_LEFT: return DOOR_REAR_LEFT;
            case AREA_ROW2_RIGHT: return DOOR_REAR_RIGHT;
            case AREA_REAR: return DOOR_BOOT;
            default: return 0;
        }
    }

    public static String name(int door, int area) {
        switch (door) {
            case DOOR_DRIVER: return "driver's door";
            case DOOR_PASSENGER: return "front passenger's door";
            case DOOR_REAR_LEFT: return "rear left door";
            case DOOR_REAR_RIGHT: return "rear right door";
            case DOOR_BOOT: return "boot";
            default: return "door area 0x" + Integer.toHexString(area);
        }
    }

    public float base() { return base; }
    public int stops() { return stops; }
    public String lastAction() { return lastAction; }
    /** The state of one door (DOOR_* bit): OPEN, CLOSED or UNKNOWN. */
    public int state(int door) { int i = indexOf(door); return i < 0 ? UNKNOWN : state[i]; }
    public boolean doorPosInUse() { return doorPosInUse; }
    public int carStateValues() { return carStateValues; }
    public int trunkValues() { return trunkValues; }
    /** "driver's door open, front passenger's door closed, ..." of the doors known so far. */
    public String doorsText() {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < DOORS.length; i++) {
            if (state[i] == UNKNOWN) continue;
            if (b.length() > 0) b.append(", ");
            b.append(name(DOORS[i], 0)).append(' ').append(word(state[i]));
        }
        return b.toString();
    }
}

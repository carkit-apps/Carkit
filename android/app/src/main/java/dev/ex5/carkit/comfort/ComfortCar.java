package dev.ex5.carkit.comfort;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.ex5.carkit.awake.CarWatch;
import dev.ex5.carkit.vhal.Proto;
import dev.ex5.carkit.vhal.Vhal;

/**
 * 0.9.0: what the Comfort rules know of the car, value by value and area by area. No Android in it. A value the car marks
 * unavailable, and every value after the link to the vehicle service went, is UNKNOWN: the rules write nothing on those.
 *
 * The usage mode comes from the vehicle service (Ids.USAGE_MODE, at once) and, while that is not known, from the MCU log
 * (the trip module). The lock (LockSts) and why it locked (LockTrig) are only in the MCU log's PWR lines (CarWatch reads
 * them); every later PWR line repeats the last LockTrig, so a lock counts at the line where it changes.
 */
public final class ComfortCar {
    public static final int UNKNOWN = Integer.MIN_VALUE;
    private static final Pattern LOCK_TRIG = Pattern.compile("LockTrig=(\\d+)");

    private final Map<Long, Integer> ints = new HashMap<>();
    private final Map<Long, Float> floats = new HashMap<>();
    private final CarWatch watch = new CarWatch();
    /** The front passenger's "occupied", which flickers. */
    public final SeatHistory passenger = new SeatHistory();
    private int gearCurrent = UNKNOWN, gearSelected = UNKNOWN;
    private int mcuUsage = UNKNOWN;
    private int locks;

    /**
     * 0.12.3: a lock asked for through Home Assistant. The car reports it as LockTrig 3, the switch inside, also when it was locked
     * already (seen on the car, 0.2 s after the write); whoever asks that way is outside.
     */
    public static final int TRIG_ASKED = 100;
    static final long ASKED_MS = 5_000;
    private static volatile long lockAskedAt = Long.MIN_VALUE;
    private boolean asked;

    /** Carkit has just asked the car to lock. el: the clock feed() is given. */
    public static void lockAsked(long el) { lockAskedAt = el; }

    private static long key(int prop, int area) { return ((long) prop << 32) | (area & 0xFFFFFFFFL); }

    /** Does Comfort read this property? */
    static boolean ours(int prop) {
        switch (prop) {
            case Ids.USAGE_MODE: case Ids.RAPID_COOLING: case Ids.CABIN_TEMP: case Ids.OUTSIDE_TEMP: case Ids.CLIMATE_POWER: case Ids.AC:
            case Ids.MAX_AC: case Ids.RECIRC_ON: case Ids.CLIMATE_AUTO: case Ids.SET_TEMP: case Ids.FAN: case Ids.RECIRC_MODE: case Ids.SEAT_VENT:
            case Ids.SEAT_HEAT: case Ids.WINDOW_POS: case Ids.SEAT_OCCUPIED: case Ids.BELT: case Ids.PARKING_COMFORT: case Ids.NAP_MODE:
            case Ids.MASSAGE_ON: case Ids.MASSAGE_STRENGTH: case Ids.MASSAGE_PROGRAMME: return true;
            default: return false;
        }
    }

    /** One value from the car. now: wall ms, el: a clock that only goes up (ms). True when something Comfort uses changed. */
    public boolean feed(Proto.PropValue v, long now, long el) {
        if (v.prop == Vhal.MCU_LOG) return feedMcu(v.string, el);
        if (v.prop == Vhal.CAR_STATE) {
            if (v.status != 0) return false;
            int was = watch.doors();
            watch.onCarState(v.ints, now);
            return was != watch.doors();
        }
        if (v.prop == Vhal.TRUNK_STATUS) {
            if (v.status != 0 || !v.hasInt()) return false;
            int was = watch.doors();
            watch.onTrunk(v.ints.get(0), now);
            return was != watch.doors();
        }
        if (v.prop == Vhal.CURRENT_GEAR || v.prop == Vhal.GEAR_SELECTION) {
            int x = v.status == 0 && v.hasInt() ? v.ints.get(0) : UNKNOWN;
            int was = gear();
            if (v.prop == Vhal.CURRENT_GEAR) gearCurrent = x; else gearSelected = x;
            return was != gear();
        }
        if (!ours(v.prop)) return false;
        long k = key(v.prop, v.areaId);
        if (Vhal.floatType(v.prop)) {
            float f = v.status == 0 ? v.asFloat() : Float.NaN;
            Float was = Float.isNaN(f) ? floats.remove(k) : floats.put(k, f);
            return was == null ? !Float.isNaN(f) : was != f;
        }
        int x = v.status == 0 && v.hasInt() ? v.ints.get(0) : UNKNOWN;
        Integer was = x == UNKNOWN ? ints.remove(k) : ints.put(k, x);
        if (v.prop == Ids.SEAT_OCCUPIED && v.areaId == Ids.PASSENGER) passenger.on(x, el);
        return was == null ? x != UNKNOWN : was != x;
    }

    private boolean feedMcu(String text, long el) {
        int sts = watch.lockSts(), trig = lockTrig();
        watch.feedMcu(text);
        if (watch.lockSts() != CarWatch.LOCKED || carTrig() != 3) asked = false;
        else if (el >= lockAskedAt && lockAskedAt > el - ASKED_MS) asked = true;
        int s = watch.lockSts(), t = lockTrig();
        if (s == sts && t == trig) return false;
        // seen locking: from a state that was known (the first line after a start only says how it already is)
        if (s == CarWatch.LOCKED && outside(t) && sts != CarWatch.LOCK_UNKNOWN) locks++;
        return true;
    }

    /** The usage mode as the MCU log gives it (raw 0, 1, 2, 11, 13; UNKNOWN), from the trip module. */
    public void onMcuUsage(int raw) { mcuUsage = raw; }

    /** The link to the vehicle service went: nothing is known. */
    public void onDisconnected() {
        ints.clear();
        floats.clear();
        passenger.clear();
        gearCurrent = gearSelected = mcuUsage = UNKNOWN;
        watch.onDisconnected();
        asked = false;
    }

    public int get(int prop, int area) {
        Integer v = ints.get(key(prop, area));
        return v == null ? UNKNOWN : v;
    }

    public float getFloat(int prop, int area) {
        Float v = floats.get(key(prop, area));
        return v == null ? Float.NaN : v;
    }

    /** Raw, as the MCU counts: 0 abandoned, 1 inactive, 2 convenience, 11 active, 13 driving; UNKNOWN. */
    public int usage() {
        switch (get(Ids.USAGE_MODE, 0)) {
            case 1: return 0;
            case 2: return 1;
            case 3: return 2;
            case 4: return 11;
            case 5: return 13;
            default: return mcuUsage;
        }
    }

    public int gear() { return gearCurrent != UNKNOWN ? gearCurrent : gearSelected; }
    public float cabin() { return plausible(getFloat(Ids.CABIN_TEMP, 0)); }
    public float outside() { return plausible(getFloat(Ids.OUTSIDE_TEMP, 0)); }
    public int doors() { return watch.doors(); }
    public String openWhat() { return watch.openWhat(); }
    public int lockSts() { return watch.lockSts(); }
    /** Why it locked: the car's own LockTrig, or TRIG_ASKED. */
    public int lockTrig() { return asked ? TRIG_ASKED : carTrig(); }

    private int carTrig() {
        Matcher m = LOCK_TRIG.matcher(watch.lockLine());
        return m.find() ? Integer.parseInt(m.group(1)) : UNKNOWN;
    }

    /** How often the car was seen locking from outside since the start. */
    public int locks() { return locks; }

    /** A temperature a car can have; the rest (a sensor's error value) is not known. */
    static float plausible(float c) { return c > -50f && c < 100f ? c : Float.NaN; }

    /** LockTrig: locked by somebody who is outside: 1 the key's button, 2 the door handle, 7 the phone, 9 walking away. */
    public static boolean outside(int trig) { return trig == 1 || trig == 2 || trig == 7 || trig == 9 || trig == TRIG_ASKED; }

    public static String trigText(int trig) {
        switch (trig) {
            case UNKNOWN: return "not known";
            case 0: return "0 (none)";
            case 1: return "1 (the key's button)";
            case 2: return "2 (the door handle)";
            case 3: return "3 (the switch inside)";
            case 4: return "4 (by speed)";
            case TRIG_ASKED: return "3 (asked for through Home Assistant)";
            case 5: return "5 (locked again by itself)";
            case 6: return "6 (slammed)";
            case 7: return "7 (the phone)";
            case 8: return "8 (a crash)";
            case 9: return "9 (walking away)";
            case 10: return "10 (outside)";
            case 11: return "11 (inside)";
            default: return trig + " (?)";
        }
    }

    // ------------------------------------------------------------------ what each rule gets

    /** "Somebody is in the passenger's seat", for "Start now": occupied for half of the last 10 s. */
    private static final long SEAT_MS = 10_000, SEAT_LEAST_MS = 3_000;

    public CoolRules.Inputs cool(boolean link, int trip) {
        CoolRules.Inputs in = new CoolRules.Inputs();
        in.connected = link;
        in.usage = usage();
        in.gear = gear();
        in.driverSeat = get(Ids.SEAT_OCCUPIED, Ids.DRIVER);
        in.rapid = get(Ids.RAPID_COOLING, 0);
        in.recirc = get(Ids.RECIRC_MODE, 1);
        in.cabin = cabin();
        in.outside = outside();
        in.trip = trip;
        in.climate = climateText();
        return in;
    }

    /** el: the clock feed() was given (one that only goes up). */
    public LeaveRules.Inputs leave(boolean link, boolean keepAwakeHolds, long el) {
        LeaveRules.Inputs in = new LeaveRules.Inputs();
        in.connected = link;
        in.keepAwakeHolds = keepAwakeHolds;
        in.locks = locks;
        in.usage = usage();
        in.gear = gear();
        in.driverSeat = get(Ids.SEAT_OCCUPIED, Ids.DRIVER);
        in.passengerSeat = get(Ids.SEAT_OCCUPIED, Ids.PASSENGER);
        in.passengerShare = passenger.share(el, LeaveRules.WAIT_MS, LeaveRules.WAIT_MS / 2);
        in.lockSts = lockSts();
        in.lockTrig = lockTrig();
        in.doors = doors();
        in.openWhat = openWhat();
        in.power = get(Ids.CLIMATE_POWER, Ids.AREA_CLIMATE);
        in.parkingComfort = get(Ids.PARKING_COMFORT, 0);
        in.nap = get(Ids.NAP_MODE, 0);
        return in;
    }

    public MassageRules.Inputs massage(boolean link, int trip, long el) {
        MassageRules.Inputs in = new MassageRules.Inputs();
        in.connected = link;
        in.usage = usage();
        in.gear = gear();
        in.trip = trip;
        for (int area : new int[] { Ids.DRIVER, Ids.PASSENGER }) {
            MassageRules.SeatInputs s = in.seat(area);
            s.belt = get(Ids.BELT, area);
            s.massage = get(Ids.MASSAGE_ON, area);
            s.strength = get(Ids.MASSAGE_STRENGTH, area);
            s.programme = get(Ids.MASSAGE_PROGRAMME, area);
        }
        int d = get(Ids.SEAT_OCCUPIED, Ids.DRIVER);
        in.driver.taken = d == Ids.OCCUPIED ? Boolean.TRUE : d == Ids.EMPTY ? Boolean.FALSE : null;
        // the passenger's: buckled in mode 13 says it; else occupied for half of the last 10 s (the signal flickers)
        float share = passenger.share(el, SEAT_MS, SEAT_LEAST_MS);
        in.passenger.taken = in.usage == 13 && in.passenger.belt == 1 ? Boolean.TRUE : Float.isNaN(share) ? null : (Boolean) (share >= 0.5f);
        return in;
    }

    // ------------------------------------------------------------------ for the log

    /** The climate as a whole in one line, for the first drives with rapid cooling. */
    public String climateText() {
        return "power " + n(Ids.CLIMATE_POWER, 5) + ", A/C " + n(Ids.AC, 117) + ", max A/C " + n(Ids.MAX_AC, 117) + ", AUTO " + n(Ids.CLIMATE_AUTO, 1)
                + ", fan " + n(Ids.FAN, 5) + ", set " + f(getFloat(Ids.SET_TEMP, 1)) + ", recirculation mode " + n(Ids.RECIRC_MODE, 1) + " on " + n(Ids.RECIRC_ON, 117)
                + ", seat ventilation " + n(Ids.SEAT_VENT, 1) + "/" + n(Ids.SEAT_VENT, 4) + ", seat heating " + n(Ids.SEAT_HEAT, 1) + "/" + n(Ids.SEAT_HEAT, 4)
                + ", rapid cooling " + n(Ids.RAPID_COOLING, 0) + ", cabin " + f(cabin()) + ", outside " + f(outside()) + ", windows " + windows();
    }

    private String n(int prop, int area) { return num(get(prop, area)); }
    static String num(int v) { return v == UNKNOWN ? "?" : String.valueOf(v); }
    static String f(float v) { return Float.isNaN(v) ? "?" : String.format(Locale.ROOT, "%.1f", v); }

    private String windows() {
        StringBuilder b = new StringBuilder();
        java.util.TreeMap<Integer, Integer> w = new java.util.TreeMap<>();
        for (Map.Entry<Long, Integer> e : ints.entrySet()) if ((int) (e.getKey() >> 32) == Ids.WINDOW_POS) w.put((int) (long) e.getKey(), e.getValue());
        for (Map.Entry<Integer, Integer> e : w.entrySet()) b.append(b.length() == 0 ? "" : " ").append(e.getKey()).append(":").append(e.getValue());
        return b.length() == 0 ? "?" : b.toString();
    }

    static String gearText(int g) {
        switch (g) {
            case Ids.GEAR_N: return "N";
            case Ids.GEAR_R: return "R";
            case Ids.GEAR_P: return "P";
            case Ids.GEAR_D: return "D";
            default: return "?";
        }
    }

    /** Only for the tests of the lists above. */
    static List<Integer> readIds() {
        return java.util.Arrays.asList(Ids.USAGE_MODE, Ids.RAPID_COOLING, Ids.CABIN_TEMP, Ids.OUTSIDE_TEMP, Ids.CLIMATE_POWER, Ids.AC, Ids.MAX_AC, Ids.RECIRC_ON,
                Ids.CLIMATE_AUTO, Ids.SET_TEMP, Ids.FAN, Ids.RECIRC_MODE, Ids.SEAT_VENT, Ids.SEAT_HEAT, Ids.WINDOW_POS, Ids.SEAT_OCCUPIED, Ids.BELT,
                Ids.PARKING_COMFORT, Ids.NAP_MODE, Ids.MASSAGE_ON, Ids.MASSAGE_STRENGTH, Ids.MASSAGE_PROGRAMME);
    }
}

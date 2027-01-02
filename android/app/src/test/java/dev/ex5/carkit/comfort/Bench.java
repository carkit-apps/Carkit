package dev.ex5.carkit.comfort;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;

import dev.ex5.carkit.trip.TripRules;
import dev.ex5.carkit.vhal.Proto;
import dev.ex5.carkit.vhal.Vhal;

/**
 * A pretend EX5 and a pretend clock for the Comfort rules: the values go in as the vehicle service sends them (through
 * ComfortCar), the trips are counted by the real TripRules, the writes pass ComfortWrites as in ComfortModule.write and the
 * car then does (or does not do) what the real one does. Time passes in steps of a second, each with a look of the rules,
 * as the module's tick.
 */
class Bench implements Host {
    static final TimeZone TZ = TimeZone.getTimeZone("UTC");
    static final long START = 1_797_890_400_000L;

    long now = START;
    boolean link = true;
    final List<String> log = new ArrayList<>();
    /** What reached the car: "name@area=value". */
    final List<String> writes = new ArrayList<>();
    /** What was refused: the same. */
    final List<String> refused = new ArrayList<>();
    ComfortCar car = new ComfortCar();
    boolean keepAwake;
    /** The pretend car takes writes. */
    boolean obeys = true;
    /** The MCU log says the usage mode too (the trip rules live on it). */
    boolean mcu = true;
    final List<Object[]> later = new ArrayList<>();        // { at, Runnable }

    // the trip rules, real
    final Map<String, Long> timers = new HashMap<>();
    TripRules.Saved tripSaved = new TripRules.Saved();
    TripRules trip;

    // the rules
    final CoolRules.Config coolConfig = new CoolRules.Config();
    final LeaveRules.Config leaveConfig = new LeaveRules.Config();
    final MassageRules.Config massageConfig = new MassageRules.Config();
    CoolRules.Saved coolSaved = new CoolRules.Saved();
    LeaveRules.Saved leaveSaved = new LeaveRules.Saved();
    MassageRules.Saved driverSaved = new MassageRules.Saved(), passengerSaved = new MassageRules.Saved();
    CoolRules cool;
    LeaveRules leave;
    MassageRules massage;

    Bench() { start(); }

    /** The service starts, with what was saved. */
    void start() {
        timers.clear();
        trip = new TripRules(new TripRules.Host() {
            @Override public void resetCurrentTrip() { }
            @Override public long now() { return now; }
            @Override public void later(String timer, long delayMs) { timers.put(timer, now + delayMs); }
            @Override public void cancel(String timer) { timers.remove(timer); }
            @Override public void log(String line) { }
            @Override public boolean writeOption(int value) { return true; }
            @Override public void askAll() { }
            @Override public void save(TripRules.Saved s) { tripSaved = s; }
        }, new TripRules.Config(), tripSaved);
        trip.start();
        trip.onConnected();
        cool = new CoolRules(this, s -> coolSaved = s, coolSaved);
        leave = new LeaveRules(this, s -> leaveSaved = s, leaveSaved);
        massage = new MassageRules(this, (a, s) -> { if (a == Ids.DRIVER) driverSaved = s; else passengerSaved = s; }, driverSaved, passengerSaved, TZ);
    }

    /** Carkit goes (an update, a crash) and comes back; what the car reads stays as it is and is sent again. */
    void restart(long gapMs) {
        Map<String, Proto.PropValue> values = new HashMap<>(sent);
        trip.stop();
        now += gapMs;
        car = new ComfortCar();
        start();
        for (Proto.PropValue v : values.values()) feed(v);
        if (mcu && lastUsage != ComfortCar.UNKNOWN) { trip.onUsage(lastUsage, "PWR"); car.onMcuUsage(trip.usage()); }
        look();
    }

    /** The link to the vehicle service goes. */
    void lose() {
        link = false;
        car.onDisconnected();
        trip.onDisconnected();
        look();
    }

    /** And comes back: the car sends everything again. */
    void find() {
        link = true;
        trip.onConnected();
        for (Proto.PropValue v : new ArrayList<>(sent.values())) feed(v);
        if (mcu && lastUsage != ComfortCar.UNKNOWN) { trip.onUsage(lastUsage, "PWR"); car.onMcuUsage(trip.usage()); }
        look();
    }

    // ------------------------------------------------------------------ the car

    final Map<String, Proto.PropValue> sent = new HashMap<>();
    int lastUsage = ComfortCar.UNKNOWN;

    private void feed(Proto.PropValue v) { car.feed(v, now, now); }

    void send(Proto.PropValue v) {
        sent.put(v.prop + "/" + v.areaId, v);
        if (link) feed(v);
    }

    static Proto.PropValue value(int prop, int area, int status, Integer i, Float f) {
        Proto.PropValue v = new Proto.PropValue();
        v.prop = prop;
        v.areaId = area;
        v.status = status;
        if (i != null) v.ints.add(i);
        if (f != null) v.floats.add(f);
        return v;
    }

    void set(int prop, int area, int x) { send(value(prop, area, 0, x, null)); look(); }
    void set(int prop, int area, float x) { send(value(prop, area, 0, null, x)); look(); }
    /** The car marks it unavailable. */
    void gone(int prop, int area) { send(value(prop, area, 1, 0, null)); look(); }

    static final int[][] CLIMATE = { { Ids.RAPID_COOLING, 0 }, { Ids.CLIMATE_POWER, 5 }, { Ids.RECIRC_MODE, 1 }, { Ids.MASSAGE_ON, 1 }, { Ids.MASSAGE_ON, 4 } };
    final Map<Integer, Integer> state = new HashMap<>();

    /** The usage mode as the MCU counts (0, 1, 2, 11, 13): to the vehicle service at once, to the MCU log as well. */
    void usage(int raw) {
        boolean was = lastUsage == 2 || lastUsage == 11 || lastUsage == 13, is = raw == 2 || raw == 11 || raw == 13;
        lastUsage = raw;
        int service = raw == 0 ? 1 : raw == 1 ? 2 : raw == 2 ? 3 : raw == 11 ? 4 : 5;
        send(value(Ids.USAGE_MODE, 0, 0, service, null));
        if (mcu) { trip.onUsage(raw, "PWR"); car.onMcuUsage(trip.usage()); }
        // the climate and the seats' massage are unavailable in modes 0 and 1
        if (was && !is) for (int[] p : CLIMATE) send(value(p[0], p[1], 1, 0, null));
        if (is && !was) for (int[] p : CLIMATE) send(value(p[0], p[1], 0, p[0] == Ids.MASSAGE_ON || p[0] == Ids.RAPID_COOLING ? 0 : p[0] == Ids.CLIMATE_POWER ? climateLast : 0, null));
        look();
    }

    /** The climate's last state, which the car brings back when it wakes. */
    int climateLast = 0;

    void climate(int on) { climateLast = on; set(Ids.CLIMATE_POWER, 5, on); }
    void gear(int g) { set(Vhal.CURRENT_GEAR, 0, g); }
    void seat(int area, int v) { set(Ids.SEAT_OCCUPIED, area, v); }
    void belt(int area, int v) { set(Ids.BELT, area, v); }
    void cabin(float c) { set(Ids.CABIN_TEMP, 0, c); }

    void doors(int... six) {
        Proto.PropValue v = value(Vhal.CAR_STATE, 0, 0, null, null);
        for (int x : six) v.ints.add(x);
        send(v);
        look();
    }
    void doorsClosed() { doors(2, 2, 2, 2, 2, 2); }

    int tick = 1000;
    /** A PWR line of the MCU log. */
    void lock(int sts, int trig) {
        Proto.PropValue v = value(Vhal.MCU_LOG, 0, 0, null, null);
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.US);
        f.setTimeZone(TZ);
        v.string = f.format(new java.util.Date(now)) + " " + (tick += 100) + ":PWR:DBG:[InputMsgChange_0]UM=" + lastUsage + ",CM=0,Door=2,LockSts=" + sts + ",LockTrig=" + trig + ",Vstd=1";
        send(v);
        look();
    }

    /** A car as it stands: everything readable, awake (mode 2), in P, unlocked, closed, nobody in it, climate off. */
    Bench parked() {
        for (int[] p : CLIMATE) send(value(p[0], p[1], 0, 0, null));
        send(value(Ids.PARKING_COMFORT, 0, 0, 0, null));
        send(value(Ids.NAP_MODE, 0, 0, 0, null));
        send(value(Vhal.CURRENT_GEAR, 0, 0, Ids.GEAR_P, null));
        for (int a : new int[] { 1, 4 }) {
            send(value(Ids.SEAT_OCCUPIED, a, 0, Ids.EMPTY, null));
            send(value(Ids.BELT, a, 0, 1, null));               // parked, an empty seat reads "buckled"
            send(value(Ids.MASSAGE_STRENGTH, a, 0, 1, null));
            send(value(Ids.MASSAGE_PROGRAMME, a, 0, a == 1 ? 2 : 5, null));
        }
        send(value(Vhal.TRUNK_STATUS, 0, 0, 1, null));
        doorsClosed();
        lock(1, 11);
        usage(2);
        return this;
    }

    /** Getting in and driving off in a gear: the seat, the gear, mode 13 half a second later. */
    void driveOff(int gear) {
        if (lastUsage != 2) usage(2);
        seat(1, Ids.OCCUPIED);
        gear(gear);
        belt(1, 0);
        usage(13);
        belt(4, passengerIn ? 1 : 0);
        belt(1, 1);
    }
    boolean passengerIn;

    /** Parking and getting out: P, mode 2, out of the seat, locked from outside (mode 1). */
    void leaveCar() {
        gear(Ids.GEAR_P);
        usage(2);
        seat(1, Ids.EMPTY);
        lock(3, 9);
        usage(1);
    }

    /** Leaving for long enough that the next drive is a new trip. */
    void newTrip() {
        leaveCar();
        pass(90_000);
        usage(2);
        lock(1, 9);
    }

    // ------------------------------------------------------------------ time

    void look() {
        cool.evaluate(coolConfig, car.cool(link, trip.tripNumber()));
        leave.evaluate(leaveConfig, car.leave(link, keepAwake, now));
        massage.evaluate(massageConfig, car.massage(link, trip.tripNumber(), now));
    }

    void pass(long ms) {
        long end = now + ms;
        while (now < end) {
            now = Math.min(end, now + 1000);
            for (String t : new ArrayList<>(timers.keySet())) if (timers.get(t) <= now) { timers.remove(t); trip.onTimer(t); }
            for (Object[] l : new ArrayList<>(later)) if ((Long) l[0] <= now) { later.remove(l); ((Runnable) l[1]).run(); }
            look();
        }
    }

    // ------------------------------------------------------------------ Host

    @Override public long now() { return now; }
    @Override public void log(String line) { log.add(line); }

    /** As ComfortModule.write, then what the car does. */
    @Override public boolean write(int prop, int area, int value, String why) {
        String what = Ids.name(prop) + (area == 0 ? "" : "@" + area) + "=" + value;
        if (ComfortWrites.refusal(prop, area, value, car.get(prop, area)) != null) { refused.add(what); return false; }
        if (!link) return false;
        writes.add(what);
        if (obeys) later.add(new Object[] { now + 1000, (Runnable) () -> { if (prop == Ids.CLIMATE_POWER) climateLast = value; set(prop, area, value); } });
        return true;
    }

    boolean logged(String part) { for (String l : log) if (l.contains(part)) return true; return false; }
    int count(String write) { int n = 0; for (String w : writes) if (w.equals(write)) n++; return n; }
}

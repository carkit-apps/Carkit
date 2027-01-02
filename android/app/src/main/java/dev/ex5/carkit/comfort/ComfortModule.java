package dev.ex5.carkit.comfort;

import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.SystemClock;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.List;
import java.util.TimeZone;

import dev.ex5.carkit.awake.AwakeModule;
import dev.ex5.carkit.awake.AwakeRules;
import dev.ex5.carkit.awake.CarWatch;
import dev.ex5.carkit.core.AppLog;
import dev.ex5.carkit.core.Module;
import dev.ex5.carkit.profiles.CpState;
import dev.ex5.carkit.profiles.Profiles;
import dev.ex5.carkit.profiles.TripCount;
import dev.ex5.carkit.trip.TripModule;
import dev.ex5.carkit.vhal.Proto;
import dev.ex5.carkit.vhal.VhalClient;

/**
 * 0.9.0, the Comfort page inside the service: rapid cooling when driving off (CoolRules) and seat massage now and then
 * (MassageRules). Both off by default and NOT yet tried on the car.
 *
 * [LEAVE] "Switch the climate off when you have left the car" (LeaveRules) is commented out since 0.9.1: the car does it
 * itself and was never seen not to, so it is left out. To bring it back, uncomment every line
 * marked [LEAVE] (this package, ui\ComfortSection, ui\Tried, core\DebugReceiver, strings.xml) and the tests.
 * It listens to the car's values (ComfortCar), hands them to the rules and sends what ComfortWrites allows; with
 * everything off it only listens. After the trip module in the service's list: it reads the trip's number from it.
 */
public final class ComfortModule implements Module, Host {
    public static final String ACTION_SETTINGS = "dev.ex5.carkit.comfort.SETTINGS";
    /** "Start now" and "Stop" of one seat (EXTRA_SEAT 1 driver, 4 passenger). */
    public static final String ACTION_MASSAGE_START = "dev.ex5.carkit.comfort.MASSAGE_START", ACTION_MASSAGE_STOP = "dev.ex5.carkit.comfort.MASSAGE_STOP";
    public static final String EXTRA_SEAT = "seat";

    private static final String PART = "comfort";
    private static final long TICK_MS = 1_000;
    /** The head unit starts with the car: its first minutes count as the car waking up. */
    private static final long FRESH_MS = 180_000;

    private final Handler handler;
    private final VhalClient vhal;
    private final TripModule trip;
    private final AwakeModule awake;
    private final ComfortSettings settings;
    private final ComfortCar car = new ComfortCar();
    private CoolRules cool;
    // [LEAVE] private LeaveRules leave;
    private MassageRules massage;
    private CoolRules.Config coolConfig = new CoolRules.Config();
    // [LEAVE] private LeaveRules.Config leaveConfig = new LeaveRules.Config();
    private MassageRules.Config massageConfig = new MassageRules.Config();
    private TripCount trips;
    private int profile;
    private boolean running, connected, ticking;
    private String loggedLock = "";
    private volatile float cabin = Float.NaN, outside = Float.NaN;

    public ComfortModule(Context context, Handler handler, VhalClient vhal, TripModule trip, AwakeModule awake) {
        this.handler = handler;
        this.vhal = vhal;
        this.trip = trip;
        this.awake = awake;
        this.settings = new ComfortSettings(context);
    }

    // for the page
    public CoolRules.Status coolStatus() { return cool == null ? new CoolRules.Status() : cool.status(); }
    // [LEAVE] public LeaveRules.Status leaveStatus() { return leave == null ? new LeaveRules.Status() : leave.status(); }
    public MassageRules.SeatStatus massageStatus(int area) { return massage == null ? new MassageRules.SeatStatus() : massage.status(area); }
    public boolean connected() { return connected; }
    public float cabin() { return cabin; }
    public float outside() { return outside; }

    // ------------------------------------------------------------------ Module

    @Override public void start() {
        running = true;
        profile = Profiles.active();
        load();
        cool = new CoolRules(this, settings::save, settings.coolSaved());
        // [LEAVE] leave = new LeaveRules(this, settings::save, settings.leaveSaved());
        massage = new MassageRules(this, settings::save, settings.massageSaved(Ids.DRIVER), settings.massageSaved(Ids.PASSENGER), TimeZone.getDefault());
        log("started: " + describe());
        evaluate();
    }

    @Override public void stop() {
        running = false;
        ticking = false;
        handler.removeCallbacks(tick);
    }

    @Override public void onVhalConnected() { connected = true; evaluate(); }

    @Override public void onVhalDisconnected(String why) {
        connected = false;
        car.onDisconnected();
        loggedLock = "";
        evaluate();
    }

    @Override public void onValues(List<Proto.PropValue> values) {
        boolean any = false;
        long now = System.currentTimeMillis(), el = SystemClock.elapsedRealtime();
        for (Proto.PropValue v : values) any |= car.feed(v, now, el);
        int usage = trip.rules() == null ? ComfortCar.UNKNOWN : trip.rules().usage();
        car.onMcuUsage(usage);
        // [LEAVE] String lock = CarWatch.lockText(car.lockSts()) + ", LockTrig " + ComfortCar.trigText(car.lockTrig());
        // [LEAVE] if (leaveConfig.on && car.lockSts() != CarWatch.LOCK_UNKNOWN && !lock.equals(loggedLock)) {
            // [LEAVE] loggedLock = lock;
            // [LEAVE] log("car: LockSts " + lock + "; climate power " + ComfortCar.num(car.get(Ids.CLIMATE_POWER, Ids.AREA_CLIMATE)));
        // [LEAVE] }
        if (any) evaluate();
    }

    @Override public boolean onCommand(Intent intent) {
        String a = intent.getAction();
        if (ACTION_SETTINGS.equals(a)) {
            String was = describe();
            if (profile != Profiles.active()) {      // another driver: their settings and counts
                profile = Profiles.active();
                trips = null;
                if (massage != null) massage.driver(settings.massageSaved(Ids.DRIVER), settings.massageSaved(Ids.PASSENGER));
                log("driver profile number " + (profile + 1));
            }
            load();
            if (!was.equals(describe())) log("settings: " + describe());
            evaluate();
            return true;
        }
        if (ACTION_MASSAGE_START.equals(a) || ACTION_MASSAGE_STOP.equals(a)) {
            int seat = intent.getIntExtra(EXTRA_SEAT, 0);
            if (massage == null || (seat != Ids.DRIVER && seat != Ids.PASSENGER)) return true;
            if (ACTION_MASSAGE_START.equals(a)) massage.startNow(seat, massageConfig, massageInputs());
            else massage.stopNow(seat, massageConfig, massageInputs());
            evaluate();
            return true;
        }
        return false;
    }

    private void load() {
        coolConfig = settings.cool();
        // [LEAVE] leaveConfig = settings.leave();
        massageConfig = settings.massage();
        // while Custom Profiles massages that seat for this driver, Carkit leaves it alone ("Start now" by hand still works)
        if (Profiles.blocked(CpState.MASSAGE_DRIVER)) massageConfig.driver.on = false;
        if (Profiles.blocked(CpState.MASSAGE_PASSENGER)) massageConfig.passenger.on = false;
    }

    private String describe() {
        CoolRules.Config c = coolConfig;
        MassageRules.Config m = massageConfig;
        return "rapid cooling when driving off " + (c.on ? "ON (from " + c.startC + " °C to " + c.stopC + " °C, at most " + c.maxMin + " min)" : "off") + "; recirculation during rapid cooling " + (c.recirculate ? "ON" : "off")
                // [LEAVE] + "; climate off when left " + (leaveConfig.on ? "ON" : "off")
                + "; massage: driver " + seatText(m.driver) + ", passenger " + seatText(m.passenger)
                + (m.any() ? ", once every " + MassageRules.trips(m.everyTrips) + ", " + (m.perDay >= MassageRules.NO_DAY_LIMIT ? "no limit a day, " : m.perDay + " a day at most, ") + (m.stopInP ? "stops in P" : "goes on in P")
                + (m.stopAfterMin == 0 ? "" : ", for " + m.stopAfterMin + " min") : "");
    }

    private static String seatText(MassageRules.SeatConfig s) {
        return s.on ? "ON (" + MassageRules.STRENGTHS[s.strength] + ", " + MassageRules.PROGRAMMES[s.programme] + (s.belt ? ", belt" : "") + (s.wake ? ", wake-up" : "") + ")" : "off";
    }

    // ------------------------------------------------------------------ the rules

    private int trip() { return trip.rules() == null ? 0 : trip.rules().tripNumber(); }

    private void evaluate() {
        if (!running || cool == null) return;
        cabin = car.cabin();
        outside = car.outside();
        cool.evaluate(coolConfig, car.cool(link(), trip()));
        // [LEAVE] // from keep-awake's first request in a hold it looks after the climate (0.8.7) and this one writes nothing
        // [LEAVE] AwakeRules.Status a = awake == null ? new AwakeRules.Status() : awake.status();
        // [LEAVE] leave.evaluate(leaveConfig, car.leave(link(), LeaveRules.keepAwakeHasIt(a.hold, a.since, a.lastRequest), SystemClock.elapsedRealtime()));
        massage.evaluate(massageConfig, massageInputs());
        boolean want = cool.needsTicks(coolConfig) || /* [LEAVE] leave.needsTicks() || */ massage.needsTicks();
        if (want && !ticking) {
            ticking = true;
            handler.postDelayed(tick, TICK_MS);
        } else if (!want && ticking) {
            ticking = false;
            handler.removeCallbacks(tick);
        }
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            ticking = false;
            if (running) evaluate();
        }
    };

    private boolean link() { return connected && vhal.isConnected(); }

    /** The trip's number is the driver's own (0.10.0), counted once it drives. */
    private MassageRules.Inputs massageInputs() {
        int carTrip = trip();
        if (trips == null) trips = settings.trips(carTrip);
        if (car.usage() == 13 && (car.gear() == Ids.GEAR_D || car.gear() == Ids.GEAR_R) && trips.drives(carTrip)) settings.save(trips);
        MassageRules.Inputs in = car.massage(link(), trips.number(carTrip), SystemClock.elapsedRealtime());
        in.fresh = SystemClock.elapsedRealtime() < FRESH_MS;
        return in;
    }

    // ------------------------------------------------------------------ Host

    @Override public long now() { return System.currentTimeMillis(); }
    @Override public void log(String line) { AppLog.write(PART, line); }

    /** The only way out to the car for the Comfort page. */
    @Override public boolean write(int prop, int area, int value, String why) {
        int before = car.get(prop, area);
        String no = ComfortWrites.refusal(prop, area, value, before);
        String what = Ids.text(prop, area) + " = " + value;
        if (no != null) {
            log("REFUSED: a write of " + what + " (" + no + "); " + why);
            return false;
        }
        boolean ok = link() && vhal.setInt(prop, value, area);
        log("write " + what + ", before: " + before + "; " + why + (ok ? "" : ": NOT handed over (no link to the vehicle service)"));
        return ok;
    }

    // ------------------------------------------------------------------ status

    public JSONObject statusJson() {
        JSONObject o = new JSONObject();
        try {
            long now = System.currentTimeMillis();
            TimeZone tz = TimeZone.getDefault();
            o.put("connected", connected);
            o.put("trip", trip());
            o.put("usage", num(car.usage()));
            o.put("gear", num(car.gear()));
            o.put("cabin", num(car.cabin()));
            o.put("outside", num(car.outside()));
            o.put("lockSts", car.lockSts() == CarWatch.LOCK_UNKNOWN ? JSONObject.NULL : (Object) car.lockSts());
            o.put("lockTrig", num(car.lockTrig()));
            o.put("ticking", ticking);
            CoolRules.Status c = coolStatus();
            CoolRules.Config cc = coolConfig;
            JSONObject j = new JSONObject();
            j.put("on", cc.on);
            j.put("start", cc.startC);
            j.put("stop", cc.stopC);
            j.put("maxMin", cc.maxMin);
            j.put("recirculate", cc.recirculate);
            j.put("state", c.state);
            j.put("why", c.why);
            j.put("line", CoolRules.line(c, now, tz));
            j.put("since", c.since);
            j.put("until", c.until);
            j.put("recircOwed", c.recircOwed);
            j.put("last", c.last);
            j.put("lastAt", c.lastAt);
            o.put("cool", j);
            // [LEAVE] LeaveRules.Status l = leaveStatus();
            // [LEAVE] j = new JSONObject();
            // [LEAVE] j.put("on", leaveConfig.on);
            // [LEAVE] j.put("state", l.state);
            // [LEAVE] j.put("why", l.why);
            // [LEAVE] j.put("line", LeaveRules.line(l, now, tz));
            // [LEAVE] j.put("last", l.last);
            // [LEAVE] j.put("lastAt", l.lastAt);
            // [LEAVE] j.put("times", l.times);
            // [LEAVE] o.put("leave", j);
            JSONObject m = new JSONObject();
            m.put("every", massageConfig.everyTrips);
            m.put("perDay", massageConfig.perDay);
            m.put("stopInP", massageConfig.stopInP);
            m.put("stopAfter", massageConfig.stopAfterMin);
            for (int area : new int[] { Ids.DRIVER, Ids.PASSENGER }) {
                MassageRules.SeatStatus s = massageStatus(area);
                j = new JSONObject();
                j.put("on", massageConfig.seat(area).on);          // (off while Custom Profiles does it)
                j.put("set", settings.massage().seat(area).on);
                j.put("belt", massageConfig.seat(area).belt);
                j.put("wake", massageConfig.seat(area).wake);
                j.put("strength", massageConfig.seat(area).strength);
                j.put("programme", massageConfig.seat(area).programme);
                j.put("run", s.run);
                j.put("massage", num(s.massage));
                j.put("next", s.next);
                j.put("nowBlocked", s.nowBlocked);
                j.put("today", s.today);
                j.put("last", s.last);
                j.put("lastAt", s.lastAt);
                m.put(area == Ids.DRIVER ? "driver" : "passenger", j);
            }
            o.put("massage", m);
        } catch (JSONException ignored) { }
        return o;
    }

    private static Object num(int v) { return v == ComfortCar.UNKNOWN ? JSONObject.NULL : (Object) v; }
    private static Object num(float v) { return Float.isNaN(v) ? JSONObject.NULL : (Object) (Math.round(v * 10) / 10.0); }
}

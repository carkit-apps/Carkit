package dev.ex5.carkit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;

import dev.ex5.carkit.trip.McuUsage;
import dev.ex5.carkit.trip.TripRules;

/**
 * "End a trip when the car turns off" (0.6.9): the rules against a pretend car and a pretend clock. The usage mode as
 * the MCU log gives it (raw UsgModSts: 0 abandoned, 1 inactive, 2 convenience, 13 driving), as on the car.
 * The trips: TRIP_DI_TOTAL_DISTANCE / _DURATION, area 1 the Tripmeter, area 2 the Current Trip. The only write is
 * TRIP_FUNC_AUTO_RESET_OPTION (the flip: 1, then back); what the pretend car does on it is the test's choice: a new
 * Current Trip (at once or some time later, as seen once) or nothing. The Tripmeter is never written.
 */
public class TripRulesTest {
    static final int ABANDONED = 0, INACTIVE = 1, AWAKE = 2, DRIVE = 13;

    long now = 1_767_870_400_000L;
    final Map<String, Long> timers = new HashMap<>();
    final List<String> log = new ArrayList<>();
    final List<int[]> writes = new ArrayList<>();
    TripRules.Saved store = new TripRules.Saved();
    TripRules.Config cfg;
    TripRules r;
    boolean connected = true;
    /** What the pretend car does on the flip (the write of 1): "current" (a new Current Trip), "nothing". */
    String carDoes = "current";
    /** How long after the flip the pretend car starts the new Current Trip. */
    long carDelayMs = 0;
    float cur = 11.7f, trip = 3235.7f;
    int curS = 1800, tripS = 495240;
    int asked;
    boolean tripsAvailable = true;

    final TripRules.Host host = new TripRules.Host() {
        @Override public long now() { return now; }
        @Override public void later(String timer, long delayMs) { timers.put(timer, now + delayMs); }
        @Override public void cancel(String timer) { timers.remove(timer); }
        @Override public void log(String line) { log.add(line); }
        @Override public boolean writeOption(int value) {
            if (!connected) return false;
            writes.add(new int[] { TripRules.TRIP_FUNC_AUTO_RESET_OPTION, value });
            if (value == TripRules.FLIP_VALUE && carDoes.equals("current")) {
                if (carDelayMs == 0) carNewTrip(); else timers.put("car", now + carDelayMs);
            }
            return true;
        }
        @Override public void askAll() { asked++; sendTrips(); }
        @Override public void save(TripRules.Saved s) { store = copy(s); }
    };

    static TripRules.Saved copy(TripRules.Saved s) {
        TripRules.Saved c = new TripRules.Saved();
        c.owed = s.owed; c.owedAt = s.owedAt; c.owedWhy = s.owedWhy; c.lastAlive = s.lastAlive; c.lastDrivingAt = s.lastDrivingAt;
        c.lastNewTripAt = s.lastNewTripAt; c.lastResult = s.lastResult; c.lastResultAt = s.lastResultAt;
        c.flips = s.flips; c.restoreOwed = s.restoreOwed; c.confirmed = s.confirmed; c.notConfirmed = s.notConfirmed; c.skipped = s.skipped;
        c.driveSince = s.driveSince; c.driveKm = s.driveKm; c.driveS = s.driveS; c.driveLastKm = s.driveLastKm; c.driveLastS = s.driveLastS;
        c.drives = s.drives;
        return c;
    }

    @Before public void setUp() {
        cfg = new TripRules.Config();
        cfg.on = true;
        start();
    }

    /** Carkit's service starts with what was saved (a first start: nothing). */
    void start() {
        timers.clear();
        r = new TripRules(host, cfg, copy(store));
        r.start();
        r.onConnected();
    }

    /** The service stops (the head unit goes down) and starts again after a gap. */
    void restartAfter(long gapMs) {
        r.stop();
        r.onDisconnected();
        now += gapMs;
        start();
    }

    void sendTrips() {
        int st = tripsAvailable ? 0 : 1;
        r.onTrip(true, 1, trip, st);
        r.onTrip(true, 2, cur, st);
        r.onTrip(false, 1, tripS, st);
        r.onTrip(false, 2, curS, st);
    }

    void usage(int u) { r.onUsage(u, "PWR"); sendTrips(); }

    /** Time passes; the timers that come due fire, in order. */
    void pass(long ms) {
        long end = now + ms;
        while (true) {
            String next = null;
            long at = Long.MAX_VALUE;
            for (Map.Entry<String, Long> e : timers.entrySet()) if (e.getValue() <= end && e.getValue() < at) { at = e.getValue(); next = e.getKey(); }
            if (next == null) break;
            timers.remove(next);
            now = Math.max(now, at);
            if (next.equals("car")) carNewTrip(); else r.onTimer(next);
        }
        now = end;
    }

    /** Driving: the trips grow. */
    void drive(long ms, float km) {
        usage(DRIVE);
        pass(ms / 2);
        cur += km; trip += km; curS += (int) (ms / 1000); tripS += (int) (ms / 1000);
        sendTrips();
        pass(ms / 2);
    }

    /** A drive's distance and time on both trips. */
    void moved(float km, int s) { cur += km; trip += km; curS += s; tripS += s; sendTrips(); }

    void carNewTrip() { cur = 0f; curS = 0; sendTrips(); }

    /** The flips sent (writes of 1). */
    int flips() { int n = 0; for (int[] w : writes) if (w[1] == TripRules.FLIP_VALUE) n++; return n; }

    /** Every write is the auto-reset option, never TRIP_FUNC_RESET (0x212072A8). */
    void onlyTheOption() { for (int[] w : writes) assertEquals(TripRules.TRIP_FUNC_AUTO_RESET_OPTION, w[0]); }

    boolean logged(String p) { for (String l : log) if (l.contains(p)) return true; return false; }

    // ------------------------------------------------------------------ the tests

    @Test public void off_by_default_and_the_defaults() {
        TripRules.Config d = new TripRules.Config();
        assertFalse(d.on);
        assertEquals(60_000, d.offMinMs);
        assertEquals("put back to \"Reset After Parking\"", 3, d.restoreOption);
        assertEquals(0x214072A9, TripRules.TRIP_FUNC_AUTO_RESET_OPTION);
        // the ids the car has (up to 0.6.9 the hex read 75 for 72: ids the car does not have, every write dropped)
        assertEquals(557871785, TripRules.TRIP_FUNC_AUTO_RESET_OPTION);
        assertEquals(TripRules.TRIP_FUNC_AUTO_RESET_OPTION, dev.ex5.carkit.vhal.Vhal.TRIP_AUTO_RESET_OPTION);
        assertEquals(555774632, dev.ex5.carkit.vhal.Vhal.TRIP_FUNC_RESET);
        assertFalse(TripRules.TRIP_FUNC_AUTO_RESET_OPTION == dev.ex5.carkit.vhal.Vhal.TRIP_FUNC_RESET);
        assertEquals(1, TripRules.FLIP_VALUE);
    }

    @Test public void switched_off_then_next_drive_flips_and_a_new_current_trip_is_confirmed() {
        usage(AWAKE);
        drive(15 * 60_000, 7.5f);
        usage(AWAKE);                   // the driver opens the door: 13 -> 2
        pass(61_000);
        assertTrue(store.owed);
        assertTrue(logged("new drive owed: the car switched off at"));
        pass(20 * 60_000);
        usage(INACTIVE);
        usage(AWAKE);
        pass(30_000);
        assertEquals("nothing at the wake-up", 0, flips());
        usage(DRIVE);
        pass(4_000);
        assertEquals("not before the 5 s settle", 0, flips());
        pass(2_000);
        assertEquals(1, flips());
        assertEquals(1, writes.size());
        assertEquals(1, writes.get(0)[1]);
        assertEquals(3, store.restoreOwed);
        assertFalse(store.owed);
        assertTrue(logged("WRITE 0x214072a9 (TRIP_FUNC_AUTO_RESET_OPTION) = 1"));
        assertEquals("Carkit's own drive starts again", 0f, r.saved().driveKm, 0.001f);
        pass(TripRules.FLIP_BACK_MS);
        assertEquals("put back", 2, writes.size());
        assertEquals(3, writes.get(1)[1]);
        assertEquals(TripRules.UNKNOWN, store.restoreOwed);
        assertTrue(store.lastResult, store.lastResult.startsWith("new Current Trip CONFIRMED"));
        assertEquals(1, store.confirmed);
        assertEquals("the Tripmeter is not touched", 3235.7f + 7.5f, trip, 0.01f);
        onlyTheOption();
        drive(10 * 60_000, 5f);
        assertEquals("one write per drive start", 1, flips());
        assertEquals(5f, r.saved().driveKm, 0.01f);
        assertEquals(600, r.saved().driveS);
    }

    /** 0.9.0: Comfort's trips: the number goes up with a switch-off and stays the same through the whole next drive. */
    @Test public void the_trip_number_goes_up_once_per_switch_off() {
        cfg.on = false;
        usage(AWAKE);
        int a = r.tripNumber();
        drive(10 * 60_000, 5f);
        assertEquals(a, r.tripNumber());
        usage(AWAKE);
        pass(50_000);                           // under a minute out of driving
        usage(DRIVE);
        pass(60_000);
        assertEquals("a short stop is the same trip", a, r.tripNumber());
        usage(INACTIVE);
        pass(61_000);
        assertEquals("a switch-off", a + 1, r.tripNumber());
        usage(AWAKE);
        usage(DRIVE);
        assertEquals("already in the drive's first seconds", a + 1, r.tripNumber());
        pass(60_000);
        assertEquals("and after them", a + 1, r.tripNumber());
        assertFalse(store.owed);
        r.newTripNow("card");
        assertEquals("New trip now in the middle of a drive is no new trip", a + 1, r.tripNumber());
        restartAfter(20_000);
        usage(DRIVE);
        pass(30_000);
        assertEquals("Carkit restarted in the drive", a + 1, r.tripNumber());
        restartAfter(6 * 3_600_000L);
        assertEquals("the head unit was off for hours", a + 2, r.tripNumber());
        usage(DRIVE);
        pass(30_000);
        assertEquals(a + 2, r.tripNumber());
    }

    @Test public void the_trip_number_stays_when_the_flip_could_not_be_sent() {
        drive(10 * 60_000, 5f);
        usage(INACTIVE);
        pass(61_000);
        int n = r.tripNumber();
        connected = false;
        usage(DRIVE);
        pass(10_000);
        assertTrue("still owed", store.owed);
        assertEquals(n, r.tripNumber());
        connected = true;
        r.newTripNow("card");
        assertFalse(store.owed);
        assertEquals("the drive that was owed, begun by hand", n, r.tripNumber());
    }

    @Test public void a_short_stop_is_not_a_switch_off() {
        drive(10 * 60_000, 5f);
        usage(AWAKE);
        pass(40_000);
        usage(DRIVE);
        pass(60_000);
        assertFalse(store.owed);
        assertEquals(0, flips());
        assertTrue(logged("not a switch-off; the same trip goes on"));
    }

    @Test public void park_with_the_driver_in_the_seat_stays_driving() {
        drive(10 * 60_000, 5f);
        r.onGear(TripRules.GEAR_P);     // P, but the MCU still says 13
        pass(10 * 60_000);
        r.onGear(TripRules.GEAR_D);
        pass(60_000);
        assertFalse(store.owed);
        assertEquals(0, flips());
    }

    @Test public void a_long_stop_in_convenience_is_a_switch_off() {
        // 26 minutes at 2 (convenience), never 1: 0.6.7 missed this kind
        drive(10 * 60_000, 5f);
        usage(AWAKE);
        pass(26 * 60_000);
        assertTrue(store.owed);
        usage(DRIVE);
        pass(6_000);
        assertEquals(1, flips());
    }

    @Test public void the_off_time_can_be_set() {
        cfg.offMinMs = 300_000;
        r.setConfig(cfg);
        drive(60_000, 1f);
        usage(AWAKE);
        pass(200_000);
        assertFalse(store.owed);
        pass(101_000);
        assertTrue(store.owed);
    }

    @Test public void head_unit_restart_while_driving_does_not_split() {
        drive(10 * 60_000, 5f);
        restartAfter(95_000);           // about a minute and a half without the head unit
        usage(DRIVE);                   // the MCU still says driving
        pass(60_000);
        assertFalse(store.owed);
        assertEquals(0, flips());
        assertTrue(logged("restarted after"));
    }

    @Test public void carkit_restart_while_driving_does_not_split() {
        drive(10 * 60_000, 5f);
        restartAfter(3_000);
        pass(30_000);                   // the usage mode not known yet: nothing
        usage(DRIVE);
        pass(60_000);
        assertEquals(0, flips());
        assertFalse(store.owed);
    }

    @Test public void head_unit_off_for_long_is_a_switch_off_even_unseen() {
        drive(10 * 60_000, 5f);
        restartAfter(9 * 3_600_000L);
        assertTrue(store.owed);
        assertTrue(logged("the head unit was off from"));
        usage(DRIVE);                   // the head unit started late: the car is already ready
        pass(6_000);
        assertEquals(1, flips());
    }

    @Test public void owed_survives_a_restart_of_the_head_unit() {
        drive(10 * 60_000, 5f);
        usage(AWAKE);
        pass(61_000);
        assertTrue(store.owed);
        restartAfter(30_000);           // e.g. Carkit updated while parked
        assertTrue(store.owed);
        usage(AWAKE);
        usage(DRIVE);
        pass(6_000);
        assertEquals(1, flips());
    }

    @Test public void the_mcu_count_makes_it_owed_after_a_restart() {
        // Carkit starts while the car stands; the first TRIP line says: out of driving for 37 min (Carti - NTT)
        restartAfter(60_000);
        r.onUsage(AWAKE, "TRIP");
        r.onMcuOff(AWAKE, 37 * 60, 327826572L);
        assertTrue(store.owed);
        assertTrue(store.owedWhy, store.owedWhy.contains("the MCU counts 37 min"));
        usage(DRIVE);
        pass(6_000);
        assertEquals(1, flips());
    }

    @Test public void an_mcu_count_of_a_stop_that_has_ended_is_ignored() {
        drive(10 * 60_000, 5f);         // driving now (seen)
        r.onMcuOff(AWAKE, 30 * 60, 1L);  // an old line from before this drive
        assertFalse(store.owed);
        usage(AWAKE);
        r.onMcuOff(AWAKE, 20, 2L);       // a fresh stop, 20 s: too short
        assertFalse(store.owed);
    }

    @Test public void a_switch_off_seen_only_in_the_mcu_window_after_a_restart_counts() {
        drive(10 * 60_000, 5f);
        long driveEnd = now;
        restartAfter(4 * 60_000);       // Carkit down 4 min (less than the head unit's 5): the stop not seen happen
        // the MCU window, read at once: out of driving at the end of the drive, ready again 3 min later
        r.onUsage(DRIVE, "TRIP", driveEnd - 30_000);
        r.onUsage(AWAKE, "PWR", driveEnd + 1_000);
        r.onUsage(DRIVE, "PWR", driveEnd + 181_000);
        sendTrips();
        assertTrue(store.owed);
        assertTrue(store.owedWhy, store.owedWhy.contains("(3 min, in the MCU log)"));
        pass(6_000);
        assertEquals(1, flips());
        assertTrue(logged("in the MCU log"));
    }

    @Test public void an_old_stop_in_the_mcu_window_after_a_restart_does_not_count_again() {
        drive(5 * 60_000, 2f);
        usage(AWAKE);
        long stopAt = now;
        pass(90_000);                   // a switch-off, seen
        drive(60_000, 1f);              // and its drive start: written
        pass(6_000);
        assertEquals(1, flips());
        restartAfter(3_000);
        // the window still holds that stop and the drive since
        r.onUsage(DRIVE, "PWR", stopAt - 60_000);
        r.onUsage(AWAKE, "PWR", stopAt);
        r.onUsage(DRIVE, "PWR", stopAt + 90_000);
        sendTrips();
        pass(30_000);
        assertEquals(1, flips());
        assertFalse(store.owed);
    }

    @Test public void the_current_trip_already_at_zero_is_skipped() {
        drive(10 * 60_000, 5f);
        usage(AWAKE);
        pass(61_000);
        cur = 0f; curS = 0;             // the car's own new trip (after 4 hours parked)
        usage(DRIVE);
        pass(6_000);
        assertEquals(0, writes.size());
        assertFalse(store.owed);
        assertEquals(1, store.skipped);
    }

    @Test public void a_new_current_trip_minutes_later_is_confirmed() {
        // the flip, the new Current Trip 2 min 13 s into the drive
        carDelayMs = 133_000;
        drive(10 * 60_000, 5f);
        usage(AWAKE);
        pass(61_000);
        usage(DRIVE);
        pass(6_000);
        assertEquals("the flip; the put-back 2 s later", 1, writes.size());
        pass(60_000);
        assertEquals(2, writes.size());
        assertTrue(r.checking());
        moved(1.0f, 60);
        pass(80_000);
        assertFalse(r.checking());
        assertEquals(1, store.confirmed);
        assertTrue(store.lastResult, store.lastResult.contains("s after it"));
    }

    @Test public void the_put_back_waits_for_the_connection_and_survives_a_restart() {
        drive(10 * 60_000, 5f);
        usage(AWAKE);
        pass(61_000);
        usage(DRIVE);
        pass(6_000);                    // the flip sent
        assertEquals(1, writes.size());
        connected = false;
        pass(TripRules.FLIP_BACK_MS);   // the put-back cannot be sent
        assertEquals(1, writes.size());
        assertEquals(3, store.restoreOwed);
        assertTrue(logged("NOT SENT: the option back to 3"));
        restartAfter(20_000);           // Carkit restarted meanwhile
        connected = true;
        r.onConnected();
        usage(DRIVE);
        pass(TripRules.FLIP_BACK_MS + 1_000);
        assertEquals(2, writes.size());
        assertEquals(3, writes.get(1)[1]);
        assertEquals(TripRules.UNKNOWN, store.restoreOwed);
        assertEquals("no second flip before the put-back", 1, flips());
    }

    /** 0.7.2 (car: 15 taps in 3 s, 3 lines each, one nested): once per 2 s, each logged once. */
    @Test public void new_trip_now_once_per_two_seconds_logged_once() {
        cfg.on = false;
        start();
        usage(AWAKE);
        log.clear();
        String a = r.newTripNow("the page");
        assertTrue(a, a.contains("nothing written"));
        int lines = log.size();
        for (int i = 0; i < 12; i++) { pass(150); assertEquals(TripRules.IGNORED, r.newTripNow("the page")); }
        assertEquals("the ignored taps log nothing", lines, log.size());
        int said = 0;
        for (String l : log) if (l.startsWith("New trip now (")) said++;
        assertEquals("one result line", 1, said);
        for (String l : log) assertFalse(l, l.contains("New trip now (the page): New trip now"));
        pass(TripRules.NOW_MIN_GAP_MS);
        assertTrue(r.newTripNow("the page").contains("nothing written"));
    }

    /** 0.7.1 (emulator run 23:2x): switched off within the 2 s, then on again: put back at once, not 30 s later. */
    @Test public void the_put_back_held_while_off_goes_out_when_the_car_is_on_again() {
        usage(AWAKE);
        carDelayMs = 30_000;            // the car answers some time later
        String a = r.newTripNow("test");
        assertTrue(a, a.startsWith("sent"));
        assertEquals(1, flips());
        usage(INACTIVE);
        pass(TripRules.FLIP_BACK_MS);   // held: the car is switched off
        assertEquals(1, writes.size());
        assertEquals(3, store.restoreOwed);
        pass(2_000);
        usage(AWAKE);                   // on again: sent now
        assertEquals(2, writes.size());
        assertEquals(3, writes.get(1)[1]);
        assertEquals(TripRules.UNKNOWN, store.restoreOwed);
        pass(TripRules.RESTORE_RETRY_MS);
        assertEquals("sent once", 2, writes.size());
        onlyTheOption();
    }

    @Test public void the_put_back_is_the_cars_own_value_when_it_said_one() {
        r.onOption(0);                  // "4 hours"
        drive(10 * 60_000, 5f);
        usage(AWAKE);
        pass(61_000);
        usage(DRIVE);
        pass(6_000 + TripRules.FLIP_BACK_MS);
        assertEquals(0, writes.get(1)[1]);
    }

    @Test public void no_flip_when_the_car_is_set_to_after_recharge() {
        r.onOption(1);
        cfg.restoreOption = 1;
        r.setConfig(cfg);
        drive(10 * 60_000, 5f);
        usage(AWAKE);
        pass(61_000);
        usage(DRIVE);
        pass(6_000);
        assertEquals(0, writes.size());
        assertTrue(store.lastResult, store.lastResult.contains("nothing to flip"));
    }

    @Test public void no_effect_is_not_confirmed_and_not_repeated_in_that_drive() {
        carDoes = "nothing";
        drive(10 * 60_000, 5f);
        usage(AWAKE);
        pass(61_000);
        usage(DRIVE);
        pass(TripRules.SETTLE_MS + TripRules.CHECK_MS + 1_000);
        assertEquals(1, flips());
        assertEquals("put back all the same", 2, writes.size());
        assertEquals(1, store.notConfirmed);
        assertTrue(store.lastResult, store.lastResult.startsWith("NOT CONFIRMED"));
        assertTrue(asked >= 1);
        drive(10 * 60_000, 5f);
        assertEquals(1, flips());
    }

    @Test public void switched_off_writes_nothing_but_this_drive_starts_again() {
        cfg = new TripRules.Config();   // off
        r.setConfig(cfg);
        drive(10 * 60_000, 5f);
        usage(AWAKE);
        pass(61_000);
        assertTrue("followed for Carkit's own drive", store.owed);
        usage(DRIVE);
        pass(6_000);
        assertEquals(0, flips());
        assertFalse(store.owed);
        assertTrue(store.lastResult, store.lastResult.contains("nothing written"));
        assertTrue(store.driveSince != 0);
        drive(5 * 60_000, 3f);
        assertEquals(3f, r.saved().driveKm, 0.01f);
    }

    @Test public void leaving_drive_before_the_settle_keeps_it_owed() {
        drive(60_000, 1f);
        usage(AWAKE);
        pass(61_000);
        usage(DRIVE);
        pass(2_000);
        usage(AWAKE);
        pass(10_000);
        assertEquals(0, flips());
        assertTrue(store.owed);
        usage(DRIVE);
        pass(6_000);
        assertEquals(1, flips());
    }

    @Test public void lost_connection_forgets_the_usage_mode() {
        drive(60_000, 1f);
        usage(AWAKE);
        pass(30_000);
        r.onDisconnected();
        pass(60_000);
        assertFalse("an off not seen to its end does not count", store.owed);
        r.onConnected();
        usage(DRIVE);
        pass(6_000);
        assertEquals(0, flips());
    }

    @Test public void not_sent_without_connection_stays_owed() {
        drive(60_000, 1f);
        usage(AWAKE);
        pass(61_000);
        connected = false;
        usage(DRIVE);
        pass(6_000);
        assertEquals(0, flips());
        assertTrue(store.owed);
        assertTrue(store.lastResult.startsWith("NOT SENT"));
    }

    @Test public void gear_starts_the_drive_when_the_usage_mode_is_not_known() {
        restartAfter(9 * 3_600_000L);   // owed by the head unit's gap; no MCU line yet
        assertTrue(store.owed);
        r.onGear(TripRules.GEAR_P);
        r.onGear(TripRules.GEAR_D);
        pass(6_000);
        assertEquals(1, flips());
        assertTrue(logged("gear D (usage mode not known)"));
    }

    @Test public void new_trip_now_whenever_the_car_is_on() {
        carDelayMs = 30_000;            // the car answers some time later
        usage(INACTIVE);
        String a = r.newTripNow("test");
        assertTrue(a, a.contains("switched off"));
        assertEquals(0, flips());
        usage(AWAKE);
        String b = r.newTripNow("test");
        assertTrue(b, b.startsWith("sent"));
        assertEquals(1, flips());
        assertEquals("a second tap at once is ignored", TripRules.IGNORED, r.newTripNow("test"));
        pass(TripRules.NOW_MIN_GAP_MS);
        assertTrue(r.newTripNow("test").startsWith("busy"));
        pass(TripRules.CHECK_MS + 1_000);
        assertEquals(1, store.confirmed);
    }

    @Test public void new_trip_now_with_the_usage_mode_not_known_is_sent() {
        carDelayMs = 30_000;            // the car answers some time later
        // "not sent: the car is switched off" with the car on; now it is tried
        restartAfter(3_000);
        assertNull(r.carOn());
        String a = r.newTripNow("test");
        assertTrue(a, a.startsWith("sent"));
        assertEquals(1, flips());
    }

    @Test public void new_trip_now_switched_off_starts_only_this_drive() {
        cfg = new TripRules.Config();
        r.setConfig(cfg);
        drive(10 * 60_000, 4f);
        String a = r.newTripNow("test");
        assertEquals(0, flips());
        assertTrue(a, a.contains("nothing written"));
        assertEquals(0f, r.saved().driveKm, 0.001f);
        assertTrue(store.driveSince != 0);
    }

    @Test public void this_drive_counts_through_the_cars_own_reset() {
        cfg = new TripRules.Config();
        r.setConfig(cfg);
        r.newTripNow("test");           // This drive from here
        drive(10 * 60_000, 2f);
        cur = 0.3f; curS = 40;          // the car's own new Current Trip
        sendTrips();
        cur = 1.0f; curS = 120;
        sendTrips();
        assertEquals(3.0f, r.saved().driveKm, 0.01f);
        assertEquals(600 + 120, r.saved().driveS);
        pass(TripRules.ALIVE_EVERY_MS + 1_000);
        assertEquals("saved with the minute's sign of life", 3.0f, store.driveKm, 0.01f);
    }

    @Test public void unavailable_trip_values_are_unknown() {
        tripsAvailable = false;
        drive(60_000, 1f);
        assertTrue(Float.isNaN(r.tripmeterKm()));
    }

    /**
     * A day with several drives and stops of 4.5 min, 26 min, 2 h 11 min (the head unit off in between) and 63 s. With
     * the rule on: a new drive after each stop; none at the first drive (nothing seen before it).
     */
    @Test public void replay_of_a_day() {
        store = new TripRules.Saved();
        now = at(11, 7, 41);
        start();
        usage(AWAKE);
        to(11, 12, 51); usage(INACTIVE);    // the lock presses
        to(11, 12, 59); usage(AWAKE);
        to(11, 13, 17); usage(DRIVE);
        to(11, 25, 11); moved(4.2f, 714); usage(AWAKE);
        to(11, 29, 43); usage(DRIVE);
        to(11, 30, 0);
        assertEquals("a new drive after the 4.5 min stop", 1, flips());
        to(11, 38, 26); moved(3.1f, 523); usage(AWAKE);
        to(12, 4, 0); usage(DRIVE);
        to(12, 5, 0);
        assertEquals("and after the 26 min stop", 2, flips());
        to(12, 9, 40); moved(1.9f, 340); usage(AWAKE);
        to(12, 39, 45); usage(INACTIVE);
        to(12, 43, 51); usage(ABANDONED);
        restartAfter(at(13, 19, 29) - now);  // the head unit off 35 min
        assertTrue(store.owed);
        to(13, 21, 29); usage(INACTIVE);
        to(14, 15, 14); usage(AWAKE);
        to(14, 21, 15); usage(DRIVE);
        to(14, 22, 0);
        assertEquals("after 2 h 11 min", 3, flips());
        to(14, 27, 28); moved(1.6f, 373); usage(AWAKE);
        to(14, 28, 31); usage(DRIVE);
        to(14, 28, 49); moved(0.1f, 18); usage(AWAKE);
        assertEquals("63 s out of driving is a switch-off", 4, flips());
        to(14, 29, 27); usage(INACTIVE);
        to(14, 30, 0);
        assertEquals(String.join("\n", log), 4, store.confirmed);
        assertEquals("each flip put back", 8, writes.size());
        onlyTheOption();
    }

    // ------------------------------------------------------------------ the MCU log

    @Test public void mcu_lines_give_the_usage_mode_once_each() {
        McuUsage m = new McuUsage();
        String window = "01-08 11:13:16 7037001:GWAVM:DBG:PAS_Byte225=3\n"
                + "01-08 11:13:17 7037183:PWR:DBG:[InputMsgChange_0]UM=13,CM=0,HvBatt=0,Disp=800,DrvrPf=0,Door=2,Chrg=0,ChgStsUB_Tri=0,LockSts=1,LockTrig=9,\n"
                + "01-08 18:14:18 800328:TRIP:DBG:UM2->2,1,Carti1,327848666,NTT327826572,40,NewTrip0->0,Fuel:0->0,0,0,ReChar:0->0,TC:0,0,0,FrS:0,Fb:0,DC:0,CC:228,4,1\n"
                + "01-08 18:08:42 464385:ODO:DBG:OdoPA,Da175,12,0:0,1,1,Da34,140,49:0,1,1,Da200,41,0:0,1,1,Da198,41,0:0,1,1,Btn:0,SPI:0,28,0,24,UM2,Li0,TV0,H0,TC:0,Nti:0,Rful:0,RCh:0,41107\n";
        List<McuUsage.Event> e = m.feed(window);
        assertEquals(3, e.size());
        assertEquals(13, e.get(0).um);
        assertEquals("PWR", e.get(0).source);
        assertEquals(2, e.get(1).um);
        assertEquals("TRIP", e.get(1).source);
        assertEquals((327848666L - 327826572L) / 10, e.get(1).offSec);   // 36 min 49 s
        assertEquals(327826572L, e.get(1).ntt);
        assertEquals(2, e.get(2).um);
        assertEquals(-1, e.get(2).offSec);
        assertEquals("the same window again: nothing new", 0, m.feed(window).size());
        assertEquals(1, m.feed(window + "01-08 18:15:18 860329:TRIP:DBG:UM13->13,1,Carti1,327849275,NTT327826572,40,NewTrip0->0\n").size());
    }

    @Test public void mcu_line_time_stamps() {
        TimeZone utc = TimeZone.getTimeZone("UTC");
        McuUsage m = new McuUsage();
        McuUsage.Event e = m.feed("01-08 11:13:17 7037183:PWR:DBG:[InputMsgChange_0]UM=13,CM=0,\n").get(0);
        long nowT = at(11, 13, 20);
        assertEquals(at(11, 13, 17), e.at(nowT, utc));
        assertEquals("never later than now", at(11, 13, 10), e.at(at(11, 13, 10), utc));
        McuUsage.Event bare = m.feed("PWR:DBG:[InputMsgChange_0]UM=2,CM=0\n").get(0);
        assertEquals(nowT, bare.at(nowT, utc));
    }

    // 8 January 2026 00:00 UTC
    static long at(int h, int m, int s) { return 1_767_830_400_000L + (h * 3600L + m * 60L + s) * 1000L; }
    void to(int h, int m, int s) { pass(at(h, m, s) - now); }
}

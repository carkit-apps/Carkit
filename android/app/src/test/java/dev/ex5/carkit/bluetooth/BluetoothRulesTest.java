package dev.ex5.carkit.bluetooth;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

import dev.ex5.carkit.awake.CarWatch;
import dev.ex5.carkit.comfort.ComfortCar;
import dev.ex5.carkit.comfort.LeaveRules;

/** 0.12.0, "Bluetooth off when you have left the car", against a pretend car and adapter. */
public class BluetoothRulesTest implements BluetoothRules.Host {
    private long now = 1_000;
    private boolean adapter = true, obeys = true, on = true, saved;
    private final List<String> asked = new ArrayList<>();
    private BluetoothRules r = new BluetoothRules(this, false);
    private LeaveRules.Inputs car = inside();

    @Override public long elapsed() { return now; }
    @Override public boolean bluetooth(boolean b) { asked.add(b ? "on" : "off"); if (obeys) adapter = b; return true; }
    @Override public void owed(boolean o) { saved = o; }
    @Override public void log(String line) { }

    /** Parked at home, somebody in the driver's seat, unlocked. */
    private static LeaveRules.Inputs inside() {
        LeaveRules.Inputs in = new LeaveRules.Inputs();
        in.connected = true;
        in.usage = 2;
        in.gear = 4;
        in.driverSeat = 2;
        in.passengerSeat = 1;
        in.passengerShare = 0;
        in.lockSts = 1;
        in.lockTrig = 11;
        in.doors = CarWatch.YES;
        in.parkingComfort = 0;
        in.nap = 0;
        return in;
    }
    private void leave(int trig) { car.driverSeat = 1; car.lockSts = 3; car.lockTrig = trig; }
    private void pass(int seconds) { for (int i = 0; i < seconds; i++) { now += 1_000; r.evaluate(on, adapter, car); } }

    @Test public void off_ten_seconds_after_locking_and_on_at_unlocking() {
        pass(300);
        assertEquals("[]", asked.toString());
        for (int trig : new int[] { 1, 2, 7, 9, 5, 10 }) {
            asked.clear();
            leave(trig);
            pass(9);
            assertEquals("not yet, " + trig, "[]", asked.toString());
            assertTrue(r.needsTicks());
            pass(5);
            assertEquals("[off]", asked.toString());
            assertTrue(saved);
            pass(1_000);
            assertEquals("[off]", asked.toString());
            assertFalse(r.needsTicks());
            car.lockSts = 1;
            pass(1);
            assertEquals("[off, on]", asked.toString());
            pass(100);
            assertFalse(saved);
            assertEquals("[off, on]", asked.toString());
        }
    }

    /** What the car does each time keep-awake renews usage mode 2. */
    @Test public void switched_on_again_by_the_car_it_goes_off_at_once() {
        leave(9);
        pass(100);
        adapter = true;
        pass(1);
        assertEquals("[off, off]", asked.toString());
        pass(1);                            // (the adapter tells of every change, so its going off is seen)
        car.usage = 1;                      // asleep: seat and gear not readable
        car.driverSeat = car.gear = ComfortCar.UNKNOWN;
        adapter = true;
        pass(1);
        assertEquals("[off, off, off]", asked.toString());
    }

    @Test public void every_sign_of_somebody_keeps_it_on_and_brings_it_back() {
        List<Runnable> signs = new ArrayList<>();
        signs.add(() -> car.driverSeat = 2);
        signs.add(() -> car.doors = CarWatch.NO);
        signs.add(() -> car.lockSts = 1);
        signs.add(() -> car.gear = 8);
        signs.add(() -> car.usage = 13);
        for (Runnable sign : signs) {
            r = new BluetoothRules(this, false);
            asked.clear();
            car = inside();
            leave(1);
            sign.run();
            pass(200);
            assertEquals("[]", asked.toString());
            car = inside();
            leave(1);
            pass(70);
            sign.run();
            pass(3);
            assertEquals("[off, on]", asked.toString());
        }
    }

    @Test public void what_can_not_be_told_leaves_it_on() {
        List<Runnable> doubts = new ArrayList<>();
        doubts.add(() -> car.lockTrig = 3);                         // the switch inside
        doubts.add(() -> car.lockTrig = 4);                         // by speed
        doubts.add(() -> car.lockTrig = ComfortCar.UNKNOWN);
        doubts.add(() -> car.lockSts = CarWatch.LOCK_UNKNOWN);
        doubts.add(() -> car.driverSeat = ComfortCar.UNKNOWN);
        doubts.add(() -> car.doors = CarWatch.UNKNOWN);
        doubts.add(() -> car.gear = ComfortCar.UNKNOWN);
        doubts.add(() -> car.passengerShare = 0.8f);
        doubts.add(() -> car.passengerShare = Float.NaN);
        doubts.add(() -> car.parkingComfort = 1);
        doubts.add(() -> car.nap = 1);
        doubts.add(() -> car.connected = false);
        for (Runnable doubt : doubts) {
            r = new BluetoothRules(this, false);
            car = inside();
            leave(1);
            doubt.run();
            pass(300);
            assertEquals("[]", asked.toString());
        }
    }

    @Test public void a_lost_link_changes_nothing_and_a_restart_keeps_the_debt() {
        leave(1);
        pass(70);
        car.connected = false;
        pass(100);
        r = new BluetoothRules(this, saved);
        pass(100);
        assertEquals("[off]", asked.toString());
        car = inside();
        pass(2);
        assertEquals("[off, on]", asked.toString());
        assertFalse(saved);
    }

    @Test public void switching_the_function_off_brings_it_back_and_off_it_does_nothing() {
        leave(1);
        pass(70);
        on = false;
        pass(2);
        assertEquals("[off, on]", asked.toString());
        pass(500);
        assertEquals(2, asked.size());
    }

    @Test public void bluetooth_that_was_off_already_is_never_switched_on() {
        adapter = false;
        leave(1);
        pass(100);
        car = inside();
        pass(100);
        assertEquals("[]", asked.toString());
    }

    @Test public void a_request_not_followed_is_repeated_every_ten_seconds() {
        obeys = false;
        leave(1);
        pass(11);
        assertTrue(r.needsTicks());
        pass(20);
        assertEquals("[off, off, off]", asked.toString());
        obeys = true;
        pass(10);
        assertFalse(adapter);
        obeys = false;
        car.lockSts = 1;
        asked.clear();
        pass(21);
        assertEquals("[on, on, on]", asked.toString());
        assertTrue(r.needsTicks());
    }

    @Test public void a_passenger_who_just_got_out_delays_it_only_until_the_seat_has_been_empty() {
        leave(1);
        car.passengerShare = 0.8f;
        pass(14);
        assertEquals("[]", asked.toString());
        car.passengerShare = 0.4f;
        pass(1);
        assertEquals("[off]", asked.toString());
    }

    @Test public void unlocked_right_after_it_went_off_it_comes_on_at_once() {
        leave(1);
        for (int i = 0; i < 100 && asked.isEmpty(); i++) pass(1);
        car.lockSts = 1;
        pass(1);
        assertEquals("[off, on]", asked.toString());
    }
}

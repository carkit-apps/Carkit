package dev.ex5.carkit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;

import dev.ex5.carkit.rescue.DealerRules;

/** "ADB rescue": the Dealer visit switch and the car's USB socket mode (0 = ADB cable, 1 = USB sticks). */
public class DealerRulesTest {

    static final class Car implements DealerRules.Host {
        long now;
        int mode = DealerRules.USB_STICKS;   // the test car
        boolean obeys = true, reachable = true, owed;
        final List<Integer> writes = new ArrayList<>();
        final List<String> log = new ArrayList<>();
        final TreeMap<String, Long> timers = new TreeMap<>();
        DealerRules rules;

        @Override public boolean write(int m) {
            writes.add(m);
            if (!reachable) return false;
            if (obeys) { mode = m; rules.onMode(m, now); }     // the car reports the new value on the stream
            return true;
        }
        @Override public void saveOwed(boolean back) { owed = back; }
        @Override public void later(String timer, long delayMs) { timers.put(timer, now + delayMs); }
        @Override public void cancel(String timer) { timers.remove(timer); }
        @Override public void log(String line) { log.add(line); }

        void pass(long ms) {
            long end = now + ms;
            for (;;) {
                String next = null;
                for (String t : timers.keySet()) if (timers.get(t) <= end && (next == null || timers.get(t) < timers.get(next))) next = t;
                if (next == null) break;
                now = timers.remove(next);
                rules.onTimer(next, now);
            }
            now = end;
        }

        /** The connection to the car's vehicle service, and its first values. */
        void connect() { rules.onConnected(now); rules.onMode(mode, now); }
        boolean logged(String part) { for (String l : log) if (l.contains(part)) return true; return false; }
    }

    Car car = new Car();

    void start(boolean on, boolean owed) {
        car.owed = owed;
        car.rules = new DealerRules(car, on, owed);
        car.rules.start();
    }

    @Test public void offByDefault_theSocketIsNeverWritten() {
        start(false, false);
        car.connect();
        car.mode = 0;
        car.rules.onMode(0, car.now);
        car.rules.onMode(1, car.now);
        car.pass(60_000);
        assertTrue(car.writes.isEmpty());
        assertEquals(DealerRules.OFF, car.rules.status().state);
        assertTrue("nothing said either", car.log.isEmpty());
    }

    @Test public void switchedOn_writesAdbCable_andTheCarConfirmsIt() {
        start(false, false);
        car.connect();
        car.rules.setOn(true, car.now, "test");
        assertEquals(List.of(0), car.writes);
        assertEquals(DealerRules.CONFIRMED, car.rules.status().state);
        assertEquals(0, car.rules.status().mode);
        assertTrue(car.logged("USB sticks will not work"));
        assertTrue(car.logged("writing the USB socket mode: ADB cable (0) (write 1 of at most 3)"));
        assertTrue(car.logged("confirmed: the car reports the USB socket in ADB cable (0) mode"));
        assertTrue(car.timers.isEmpty());
    }

    @Test public void switchedOff_writesUsbSticks_confirms_andThenLeavesItAlone() {
        start(false, false);
        car.connect();
        car.rules.setOn(true, car.now, "test");
        car.rules.setOn(false, car.now, "test");
        assertEquals(List.of(0, 1), car.writes);
        assertEquals(DealerRules.OFF, car.rules.status().state);
        assertFalse("nothing owed once the car confirmed it", car.owed);
        assertTrue(car.logged("confirmed: the car reports the USB socket back on USB sticks (1)"));
        car.mode = 0;
        car.rules.onMode(0, car.now);       // someone else sets ADB cable later: not Carkit's business any more
        car.pass(60_000);
        assertEquals(List.of(0, 1), car.writes);
    }

    @Test public void alreadyInAdbCableMode_nothingIsWritten() {
        car.mode = 0;
        start(false, false);
        car.connect();
        car.rules.setOn(true, car.now, "test");
        assertTrue(car.writes.isEmpty());
        assertEquals(DealerRules.CONFIRMED, car.rules.status().state);
    }

    @Test public void theCarDoesNotTakeIt_triedThreeTimes_thenNotConfirmed_andLeft() {
        car.obeys = false;
        start(false, false);
        car.connect();
        car.rules.setOn(true, car.now, "test");
        car.pass(10 * DealerRules.CONFIRM_MS);
        assertEquals(List.of(0, 0, 0), car.writes);
        assertEquals(DealerRules.NOT_CONFIRMED, car.rules.status().state);
        assertTrue(car.logged("NOT CONFIRMED within 5 s: the car reports the USB socket as USB sticks (1)"));
        assertTrue(car.logged("NOT CONFIRMED: the USB socket was written 3 times"));
        car.pass(60_000);
        assertEquals(3, car.writes.size());
        assertTrue(car.timers.isEmpty());
    }

    @Test public void switchedOnWithoutTheCar_writtenOnceItIsReachable() {
        start(false, false);
        car.rules.setOn(true, car.now, "test");
        assertTrue(car.writes.isEmpty());
        assertEquals(DealerRules.WAITING, car.rules.status().state);
        assertTrue(car.logged("set once it is reachable"));
        car.connect();
        assertEquals(List.of(0), car.writes);
        assertEquals(DealerRules.CONFIRMED, car.rules.status().state);
    }

    @Test public void theCarSendsNoValue_writtenAnywayAfterAWhile() {
        start(true, false);
        car.rules.onConnected(car.now);       // no value comes
        assertTrue(car.writes.isEmpty());
        car.pass(DealerRules.VALUE_WAIT_MS);
        assertEquals(List.of(0), car.writes);
        assertTrue(car.logged("did not report the USB socket mode"));
    }

    @Test public void onAtTheStartOfTheHeadUnit_theCarWentBackToSticks_setAgain() {
        start(true, false);
        assertTrue(car.logged("Dealer visit is on"));
        car.connect();                          // the car reports 1 after its restart
        assertEquals(List.of(0), car.writes);
        assertEquals(DealerRules.CONFIRMED, car.rules.status().state);
    }

    @Test public void changedBackBySomethingElseWhileOn_setAgain_butNotWithoutEnd() {
        start(false, false);
        car.connect();
        car.rules.setOn(true, car.now, "test");
        for (int i = 0; i < 6; i++) {
            car.mode = 1;
            car.rules.onMode(1, car.now);
            car.pass(DealerRules.CONFIRM_MS);
        }
        assertEquals(3, car.writes.size());
        assertTrue(car.logged("changed to USB sticks (1) by something else while Dealer visit is on"));
        assertEquals(DealerRules.NOT_CONFIRMED, car.rules.status().state);
    }

    @Test public void backToSticksOwed_survivesARestart_andIsDoneWhenTheCarIsReachable() {
        car.obeys = false;
        start(false, false);
        car.connect();
        car.rules.setOn(true, car.now, "test");
        car.obeys = true;
        car.pass(DealerRules.CONFIRM_MS);       // the second write takes
        assertEquals(DealerRules.CONFIRMED, car.rules.status().state);
        car.reachable = false;
        car.rules.onDisconnected();
        car.rules.setOn(false, car.now, "test");
        assertTrue(car.owed);
        // The app restarts before the car is reachable again.
        Car again = new Car();
        again.mode = 0;
        car = again;
        start(false, true);
        assertTrue(car.logged("still owed from before"));
        car.connect();
        assertEquals(List.of(1), car.writes);
        assertFalse(car.owed);
        assertEquals(DealerRules.OFF, car.rules.status().state);
    }

    @Test public void switchingOnAndOffAgain_startsTheCountAnew() {
        car.obeys = false;
        start(false, false);
        car.connect();
        car.rules.setOn(true, car.now, "test");
        car.pass(10 * DealerRules.CONFIRM_MS);
        assertEquals(3, car.writes.size());
        car.rules.setOn(false, car.now, "test");
        car.rules.setOn(true, car.now, "test");
        assertEquals(DealerRules.WRITING, car.rules.status().state);
        assertEquals(1, car.rules.status().writes);
    }
}

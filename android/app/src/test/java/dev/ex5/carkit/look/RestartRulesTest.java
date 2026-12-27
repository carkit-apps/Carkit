package dev.ex5.carkit.look;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

/** 0.8.4: when the 360 view's service may be restarted (P held, the car not ready), the owed restart, the tries. */
public class RestartRulesTest {
    static final int P = 4, R = 2, N = 1, D = 8, UNAVAILABLE = 1;
    RestartRules r;
    long now = 100_000;

    @Before public void setUp() {
        r = new RestartRules();
        r.boot("boot-1");
    }

    void pass(long ms) { now += ms; }
    void current(int g) { r.onGear(true, g, RestartRules.AVAILABLE, now); }
    void selected(int g) { r.onGear(false, g, RestartRules.AVAILABLE, now); }
    void usage(int um) { r.onUsage(um, now); }

    /** The car parked and switched off: CURRENT_GEAR not available, GEAR_SELECTION P, usage mode 2. */
    void parkedOff() {
        r.onGear(true, 0, UNAVAILABLE, now);
        selected(P);
        usage(2);
    }

    @Test public void pButReady_no() {
        current(P);
        usage(13);
        pass(60_000);
        assertEquals("the car is ready to drive", r.whyNot(now));
        assertEquals("the car is ready to drive", r.whyNotOwed(now));
    }

    @Test public void pNotReady_heldTwoSeconds_yes() {
        current(P);
        usage(2);
        pass(1_000);
        assertEquals("in P for less than 2 s", r.whyNot(now));
        pass(1_000);
        assertNull(r.whyNot(now));
    }

    @Test public void carOff_onlyGearSelectionAvailable_yes() {
        parkedOff();
        pass(RestartRules.P_STABLE_MS);
        assertEquals("P", r.gear());
        assertNull(r.whyNot(now));
    }

    @Test public void gearUnknownOrUnavailable_no() {
        usage(2);
        pass(10_000);
        assertEquals("the gear is not known", r.whyNot(now));
        r.onGear(true, P, UNAVAILABLE, now);
        r.onGear(false, P, UNAVAILABLE, now);
        pass(10_000);
        assertEquals("", r.gear());
        assertEquals("the gear is not known", r.whyNot(now));
        r.onGear(true, RestartRules.UNKNOWN, RestartRules.AVAILABLE, now);      // a value with no number
        assertEquals("the gear is not known", r.whyNot(now));
    }

    @Test public void usageUnknown_no() {
        current(P);
        pass(10_000);
        assertTrue(r.whyNot(now).startsWith("it is not known yet whether the car is ready"));
    }

    @Test public void rDN_no() {
        usage(2);
        for (int g : new int[] { R, N, D, 16 }) {
            current(g);
            pass(10_000);
            assertTrue(r.whyNot(now), r.whyNot(now).startsWith("the car is in "));
        }
    }

    @Test public void leavesPBeforeTheStop_no() {
        current(P);
        usage(2);
        pass(5_000);
        assertNull("checked on the service's thread: may", r.whyNot(now));
        current(R);                       // and the worker looks again right before the stop
        assertEquals("the car is in R", r.whyNot(now));
        current(P);                       // back in P: held again from now
        assertEquals("in P for less than 2 s", r.whyNot(now));
    }

    @Test public void currentGearWinsOverSelection_selectionWhenCurrentGoesUnavailable() {
        usage(2);
        current(D);
        selected(P);
        pass(10_000);
        assertEquals("D", r.gear());
        r.onGear(true, D, UNAVAILABLE, now);
        assertEquals("P", r.gear());
        assertEquals("P from now: not yet held", "in P for less than 2 s", r.whyNot(now));
    }

    @Test public void restartOwed_doneAtTheNextMomentTheRulesHold() {
        current(P);
        usage(13);                        // put back while ready: mounted, restart owed
        pass(3_000);
        assertTrue(r.whyNot(now) != null);
        r.setOwed(true);
        pass(60_000);
        assertFalse("ready: never", r.owedDue(now));
        usage(2);                         // the driver switches the car off
        pass(4_000);
        assertFalse("not ready for less than 5 s", r.owedDue(now));
        assertEquals("not ready for less than 5 s", r.whyNotOwed(now));
        pass(1_000);
        assertTrue(r.owedDue(now));
        r.setOwed(false);
        assertFalse(r.owedDue(now));
    }

    @Test public void restartOwed_needsPHeldFiveSeconds_andStaysOwedThroughADrive() {
        parkedOff();
        r.setOwed(true);
        current(D);
        usage(13);
        pass(600_000);
        assertFalse(r.owedDue(now));
        current(P);
        usage(11);                        // in P, not ready: both from now
        pass(3_000);
        assertEquals("in P for less than 5 s", r.whyNotOwed(now));
        pass(2_000);
        assertTrue(r.owedDue(now));
    }

    @Test public void notReadyBetweenModes_isNotReset() {
        current(P);
        usage(2);
        pass(3_000);
        usage(11);                        // 2 -> 11: still not ready, counted on
        pass(2_000);
        assertNull(r.whyNotOwed(now));
    }

    @Test public void retries_cappedAt3_20sApart_resetPerBoot() {
        assertTrue(r.mayTry(now));
        r.failed(now);
        assertFalse("20 s apart", r.mayTry(now + 19_000));
        assertTrue(r.mayTry(now + RestartRules.RETRY_MS));
        pass(RestartRules.RETRY_MS);
        r.failed(now);
        pass(RestartRules.RETRY_MS);
        r.failed(now);
        pass(RestartRules.RETRY_MS);
        assertTrue(r.capped());
        assertFalse(r.mayTry(now + 3_600_000));
        r.setOwed(true);
        current(P);
        usage(2);
        pass(10_000);
        assertFalse("an owed restart is not tried past the cap either", r.owedDue(now));
        r.boot("boot-1");                 // the same start: nothing changes
        assertTrue(r.capped());
        r.boot("boot-2");                 // a new start of the head unit
        assertEquals(0, r.tries());
        assertFalse(r.owed());
        assertTrue(r.mayTry(now));
    }

    @Test public void aSuccess_resetsTheCount() {
        r.failed(now);
        r.failed(now);
        r.succeeded();
        assertEquals(0, r.tries());
        assertTrue(r.mayTry(now));
    }

    @Test public void restoredAfterACarkitRestartInTheSameStart() {
        r.restore(3, true);
        assertTrue(r.capped());
        assertTrue(r.owed());
        r.restore(7, false);
        assertEquals(RestartRules.MAX_TRIES, r.tries());
    }

    @Test public void avmShowing_optional() {
        current(P);
        usage(2);
        pass(10_000);
        r.onAvm(true);
        assertEquals("the 360 view is showing", r.whyNot(now));
        r.onAvm(null);
        assertNull(r.whyNot(now));
    }

    @Test public void forcedTestGear() {
        usage(2);
        current(D);
        r.setForcedGear("P", now);
        pass(2_000);
        assertNull(r.whyNot(now));
        r.setForcedGear("", now);
        assertEquals("the car is in D", r.whyNot(now));
    }
}

package dev.ex5.carkit.awake;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;

/**
 * 0.8.6: the lock (LockSts in the MCU log) and the doors (CAR_STATE, TRUNK_STATUS) that the power-off at the release
 * needs. The MCU lines are as the car wrote them.
 */
public class CarWatchTest {
    static final String LOCKED_0056 = "01-09 00:56:14 1612782:PWR:DBG:[InputMsgChange_0]UM=2,CM=0,HvBatt=0,Disp=910,DrvrPf=0,Door=2,Chrg=1,ChgStsUB_Tri=0,LockSts=3,LockTrig=9,Vstd=0,RV=0,ObdAct=0,StrtIn=0,Amb=0,PowerKey=0,RTC=0,OTAPow=0,OTACmp=0,LpmReq=1,Pnc25=2,SpcNT=";
    static final String UNLOCKED_0057 = "01-09 00:57:02 1660011:PWR:DBG:[InputMsgChange_0]UM=2,CM=0,HvBatt=0,Disp=910,DrvrPf=0,Door=2,Chrg=1,ChgStsUB_Tri=0,LockSts=1,LockTrig=1,Vstd=0,";
    static final String TRIP = "01-09 00:57:10 1668000:TRIP:DBG:UM2->2,1,Carti1,325000000,NTT0,40,NewTrip0->0";
    static final long T = 1_797_800_000_000L;

    final CarWatch w = new CarWatch();

    @Test public void not_known_until_a_power_line_with_lock_sts_comes() {
        assertEquals(CarWatch.LOCK_UNKNOWN, w.lockSts());
        assertFalse(w.feedMcu(TRIP + "\n"));
        assertEquals(CarWatch.LOCK_UNKNOWN, w.lockSts());
    }

    @Test public void locked_from_the_car_s_line() {
        assertTrue(w.feedMcu(TRIP + "\n" + LOCKED_0056 + "\n"));
        assertEquals(3, w.lockSts());
        assertEquals("3 (locked)", CarWatch.lockText(w.lockSts()));
    }

    @Test public void the_newest_line_wins_also_out_of_order() {
        w.feedMcu(UNLOCKED_0057 + "\n" + LOCKED_0056 + "\n");      // the window sends the older one last
        assertEquals("the 00:57 unlock is newer than the 00:56 lock", 1, w.lockSts());
        assertFalse("the same window again changes nothing", w.feedMcu(LOCKED_0056 + "\n" + UNLOCKED_0057 + "\n"));
        assertEquals(1, w.lockSts());
        w.feedMcu("01-09 00:58:30 1748000:PWR:DBG:[InputMsgChange_0]UM=2,CM=0,LockSts=3,LockTrig=9,\n");
        assertEquals(3, w.lockSts());
    }

    @Test public void the_mcu_tick_restarting_does_not_hide_a_newer_line() {
        w.feedMcu("01-08 14:07:51 65571488:PWR:DBG:[InputMsgChange_0]UM=1,CM=0,LockSts=1,LockTrig=9,\n");
        w.feedMcu("01-08 19:26:43 63924:PWR:DBG:[InputMsgChange_0]UM=1,CM=0,LockSts=3,LockTrig=9,\n");
        assertEquals("19:26 is newer although its tick is smaller (the MCU restarted)", 3, w.lockSts());
    }

    @Test public void the_same_second_is_ordered_by_tick() {
        w.feedMcu("01-09 01:00:00 2000500:PWR:DBG:[InputMsgChange_0]UM=2,LockSts=3,\n01-09 01:00:00 2000100:PWR:DBG:[InputMsgChange_0]UM=2,LockSts=1,\n");
        assertEquals(3, w.lockSts());
    }

    @Test public void the_new_year() {
        w.feedMcu("12-31 23:59:58 900:PWR:DBG:[InputMsgChange_0]UM=2,LockSts=1,\n");
        w.feedMcu("01-01 00:00:03 5900:PWR:DBG:[InputMsgChange_0]UM=2,LockSts=3,\n");
        assertEquals(3, w.lockSts());
    }

    @Test public void other_lines_with_lock_sts_do_not_count() {
        w.feedMcu("01-09 01:00:00 2000500:PWR:DBG:[InputMsgChange_1]LockSts=3,\n");
        assertEquals(CarWatch.LOCK_UNKNOWN, w.lockSts());
    }

    @Test public void the_link_going_forgets_the_lock_and_the_window_after_it_tells_again() {
        w.feedMcu(LOCKED_0056 + "\n");
        w.onDisconnected();
        assertEquals(CarWatch.LOCK_UNKNOWN, w.lockSts());
        w.feedMcu(LOCKED_0056 + "\n");
        assertEquals("the same line in the next window counts again", 3, w.lockSts());
    }

    // ------------------------------------------------------------------ the doors

    @Test public void doors_closed_from_car_state_as_on_the_car() {
        assertEquals(AwakeRules.UNKNOWN, w.doors());
        w.onCarState(Arrays.asList(2, 2, 2, 2, 2, 2, 2, 2, 0, 0, 0, 0, 0, 0), T);     // usage mode 2
        assertEquals(AwakeRules.YES, w.doors());
        assertEquals(T, w.watchedFrom());
        assertEquals(0, w.doorOpenedAt());
    }

    @Test public void a_door_open_is_remembered_with_its_time() {
        w.onCarState(Arrays.asList(2, 2, 2, 2, 2, 2, 2, 2), T);
        w.onCarState(Arrays.asList(1, 2, 2, 2, 2, 2, 2, 2), T + 60_000);
        assertEquals(AwakeRules.NO, w.doors());
        assertEquals("driver's door", w.openWhat());
        w.onCarState(Arrays.asList(2, 2, 2, 2, 2, 2, 2, 2), T + 90_000);
        assertEquals(AwakeRules.YES, w.doors());
        assertEquals(T + 60_000, w.doorOpenedAt());
        assertEquals("the watch began at the first reading", T, w.watchedFrom());
    }

    @Test public void the_boot_s_own_signal_open_counts() {
        w.onCarState(Arrays.asList(2, 2, 2, 2, 2, 2, 2, 2), T);
        w.onTrunk(5, T + 1_000);
        assertEquals(AwakeRules.NO, w.doors());
        assertEquals(T + 1_000, w.doorOpenedAt());
        w.onTrunk(1, T + 2_000);
        assertEquals(AwakeRules.YES, w.doors());
    }

    @Test public void a_door_not_known_is_not_closed() {
        w.onCarState(Arrays.asList(2, 2, 0, 2, 2, 2, 2, 2), T);
        assertEquals(AwakeRules.UNKNOWN, w.doors());
        assertEquals("not watched while not known", 0, w.watchedFrom());
    }

    @Test public void the_link_going_starts_the_watch_again() {
        w.onCarState(Arrays.asList(2, 2, 2, 2, 2, 2, 2, 2), T);
        w.onCarState(Arrays.asList(2, 1, 2, 2, 2, 2, 2, 2), T + 1_000);
        w.onDisconnected();
        assertEquals(AwakeRules.UNKNOWN, w.doors());
        assertEquals(0, w.watchedFrom());
        assertEquals("the last open is kept", T + 1_000, w.doorOpenedAt());
        w.onCarState(Arrays.asList(2, 2, 2, 2, 2, 2, 2, 2), T + 600_000);
        assertEquals(T + 600_000, w.watchedFrom());
    }
}

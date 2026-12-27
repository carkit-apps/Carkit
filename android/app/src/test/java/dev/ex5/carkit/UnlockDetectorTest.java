package dev.ex5.carkit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import dev.ex5.carkit.unlock.UnlockDetector;
import dev.ex5.carkit.unlock.UnlockRules;

/**
 * 0.6.1, "Unlock again to stop charging": the detector fed with MCU log windows like the car's,
 * and the rules that decide whether a press is the driver's "stop charging".
 */
public class UnlockDetectorTest {

    final List<String> log = new ArrayList<>();
    final List<UnlockDetector.Press> presses = new ArrayList<>();
    long now = 1_000_000;
    UnlockDetector d;

    final UnlockDetector.Host host = new UnlockDetector.Host() {
        @Override public void log(String line) { log.add(line); }
        @Override public void press(UnlockDetector.Press p) { presses.add(p); }
    };

    @Before public void setUp() { d = new UnlockDetector(host, new UnlockDetector.Config()); }

    static String period(String t, long tick) { return t + " " + tick + ": PWR:DBG:[Period]UM=2,CM=0,PwrMode=2"; }
    static String a(String t, long tick) { return t + " " + tick + ": PWR:DBG:[InputMsgChange_0]UM=2,CM=0,DoorSts=1,LockSts=1,LockTrig=1,KeySts=0"; }
    static String a1(String t, long tick) { return t + " " + tick + ": PWR:DBG:[InputMsgChange_1]Brk=0,Gear=4"; }
    static String b(String t, long tick, int v) { return t + " " + tick + ": GWAVM:DBG:PAS_Byte225=" + v; }

    static String window(String... lines) { return String.join("\n", lines); }

    boolean logged(String part) { for (String l : log) if (l.contains(part)) return true; return false; }

    /** Press 1 of the car's log: each line comes in several overlapping windows. */
    void press1() {
        d.feed(window(period("21:50:10", 2004000), a("21:50:16", 2004518), a1("21:50:16", 2004519)), now);
        now += 300;
        d.feed(window(a("21:50:16", 2004518), a1("21:50:16", 2004519), b("21:50:17", 2004560, 3)), now);
        now += 700;
        d.feed(window(a1("21:50:16", 2004519), b("21:50:17", 2004560, 3), a("21:50:17", 2004620)), now);
        now += 2000;
        d.feed(window(a("21:50:17", 2004620), b("21:50:19", 2004800, 0), period("21:50:20", 2004900)), now);
    }

    @Test public void one_press_from_the_car_log_is_one_event() {
        press1();
        assertEquals(1, presses.size());
        UnlockDetector.Press p = presses.get(0);
        assertEquals(1, p.lockSts);
        assertEquals(1, p.lockTrig);
        assertTrue(p.byMcuClock);
        assertTrue(p.gapMs <= 1000);
        assertTrue("each candidate is logged", logged("candidate A") && logged("candidate B"));
        assertEquals("A, B and the second A, each once despite the repeated windows", 3, d.candidates());
    }

    @Test public void two_presses_33_s_apart_are_two_events() {
        press1();
        now += 30_000;
        d.feed(window(a("21:50:49", 2007800), b("21:50:49", 2007810, 3)), now);
        now += 1000;
        d.feed(window(b("21:50:49", 2007810, 3), a("21:50:50", 2007900)), now);
        now += 1500;
        d.feed(window(b("21:50:51", 2008000, 0)), now);
        assertEquals(2, presses.size());
    }

    @Test public void out_of_order_lines_still_pair() {
        d.feed(window(b("21:50:17", 2004560, 3)), now);
        now += 400;
        d.feed(window(a("21:50:16", 2004518), b("21:50:17", 2004560, 3)), now);
        assertEquals(1, presses.size());
    }

    @Test public void the_period_lines_alone_never_make_a_press() {
        for (int i = 0; i < 200; i++) { d.feed(window(period(String.format("21:%02d:%02d", 10 + i / 6, (i % 6) * 10), 2000000 + i * 1000)), now); now += 10_000; }
        assertEquals(0, presses.size());
        assertEquals(0, d.candidates());
    }

    @Test public void a_alone_or_b_alone_is_no_press() {
        d.feed(window(a("10:00:00", 100000)), now);
        now += 10_000;
        d.feed(window(b("10:00:10", 110000, 3)), now);
        now += 10_000;
        d.feed(window(b("10:00:20", 120000, 0)), now);
        assertEquals(0, presses.size());
    }

    @Test public void lines_more_than_2_s_apart_do_not_pair() {
        d.feed(window(a("10:00:00", 100000)), now);
        now += 500;
        d.feed(window(b("10:00:03", 103000, 3)), now);
        assertEquals("3 s apart by the MCU's clock", 0, presses.size());
    }

    @Test public void without_mcu_times_the_arrival_counts() {
        d.feed("PWR:DBG:[InputMsgChange_0]LockSts=1", now);
        now += 800;
        d.feed("GWAVM:DBG:PAS_Byte225=3", now);
        assertEquals(1, presses.size());
        assertTrue(!presses.get(0).byMcuClock);
    }

    @Test public void debounce_swallows_a_quick_second_pair() {
        d.feed(window(a("10:00:00", 100000), b("10:00:00", 100050, 3)), now);
        now += 1000;
        d.feed(window(a("10:00:01", 101000), b("10:00:01", 101050, 3)), now);
        assertEquals(1, presses.size());
        assertTrue(logged("debounce"));
        now += 2000;
        d.feed(window(a("10:00:03", 103000), b("10:00:03", 103050, 3)), now);
        assertEquals("a press 3 s after the last counts (0.8.0: 1.5 s by the MCU's tick)", 2, presses.size());
    }

    /** 0.8.0: the debounce goes by the MCU's tick, not by arrival: two presses 3.1 s apart that arrive 0.4 s apart both count. */
    @Test public void debounce_by_the_mcu_tick_not_the_arrival() {
        d.feed(window(a("10:00:00", 100000), b("10:00:00", 100050, 3)), now);
        now += 400;
        d.feed(window(a("10:00:03", 103100), b("10:00:03", 103150, 3)), now);
        assertEquals(2, presses.size());
        assertEquals(100050, presses.get(0).mcuTick);
        assertEquals(103150, presses.get(1).mcuTick);
    }

    @Test public void midnight_is_crossed() {
        d.feed(window(a("23:59:59", 100000), b("00:00:00", 100500, 3)), now);
        assertEquals(1, presses.size());
    }

    @Test public void pas_byte_30_is_not_3() {
        d.feed(window(a("10:00:00", 100000), "10:00:00 100050: GWAVM:DBG:PAS_Byte225=30"), now);
        assertEquals(0, presses.size());
    }

    @Test public void markers_can_be_changed_and_a_bad_regex_falls_back() {
        UnlockDetector.Config c = new UnlockDetector.Config();
        c.markerA = "KeyPress=UNLOCK";
        c.markerB = "[unclosed";
        d.setConfig(c);
        assertTrue(logged("not a valid pattern"));
        d.feed(window("10:00:00 100000: X KeyPress=UNLOCK", b("10:00:00", 100050, 3)), now);
        assertEquals(1, presses.size());
    }

    // ------------------------------------------------------------------ the rules (0.8.0: two presses in a row)

    final class Rules implements UnlockRules.Host {
        long t = 5_000_000;
        final List<String> rlog = new ArrayList<>();
        int stops;
        String answer = "sent";
        UnlockRules r;
        @Override public long elapsed() { return t; }
        @Override public void log(String line) { rlog.add(line); }
        @Override public String stopCharging(String who) { stops++; return answer; }
        boolean logged(String p) { for (String l : rlog) if (l.contains(p)) return true; return false; }
        UnlockDetector.Press press(int lockSts) { UnlockDetector.Press p = new UnlockDetector.Press(); p.at = t; p.lockSts = lockSts; p.mcuTick = t; return p; }
        /** A press now, with the LockSts of its own line, then 2 s. */
        void pressAndWait(int lockStsOfTheLine) {
            r.onLockSts(lockStsOfTheLine);
            r.onPress(press(lockStsOfTheLine));
            t += 2_000;
        }
        void doors(int v, long stamp) { for (int area : new int[] { 1, 4, 16, 64 }) r.onDoorLock(area, v, stamp); }
    }

    Rules rules() { Rules h = new Rules(); h.r = new UnlockRules(h, new UnlockRules.Config()); return h; }

    @Test public void two_presses_while_unlocked_stop_charging() {
        Rules h = rules();
        h.r.onLockSts(1);
        h.t += 60_000;
        h.pressAndWait(1);
        assertEquals(0, h.stops);
        assertTrue(h.logged("first press counted"));
        h.t += 3_000;
        h.pressAndWait(1);
        assertEquals(1, h.stops);
        assertTrue(h.logged("second press"));
    }

    @Test public void unlock_from_locked_then_again_stops_charging() {
        Rules h = rules();
        h.r.onLockSts(3);
        h.t += 60_000;
        h.pressAndWait(1);       // the press that unlocks the car counts as the first
        h.t += 4_000;
        h.pressAndWait(1);
        assertEquals(1, h.stops);
    }

    @Test public void one_single_press_does_nothing() {
        Rules h = rules();
        h.r.onLockSts(1);
        h.t += 60_000;
        h.pressAndWait(1);
        h.t += 60_000;
        assertEquals(0, h.stops);
    }

    @Test public void two_presses_15_s_apart_do_nothing() {
        Rules h = rules();
        h.r.onLockSts(1);
        h.t += 60_000;
        h.pressAndWait(1);
        h.t += 13_000;           // 15 s after the first press
        h.pressAndWait(1);
        assertEquals(0, h.stops);
        assertTrue(h.logged("first press again"));
        h.t += 5_000;            // but that one starts a new pair
        h.pressAndWait(1);
        assertEquals(1, h.stops);
    }

    @Test public void lock_then_unlock_does_nothing() {
        Rules h = rules();
        h.r.onLockSts(1);
        h.t += 60_000;
        h.pressAndWait(3);       // a lock press
        assertTrue(h.logged("the car locked (its own LockSts 3); the count starts again"));
        h.t += 3_000;
        h.pressAndWait(1);       // unlock again
        assertEquals(0, h.stops);
    }

    @Test public void unlock_then_lock_does_nothing() {
        Rules h = rules();
        h.r.onLockSts(3);
        h.t += 60_000;
        h.pressAndWait(1);
        h.t += 3_000;
        h.pressAndWait(3);
        assertEquals(0, h.stops);
    }

    @Test public void locked_in_between_by_the_log_starts_the_count_again() {
        Rules h = rules();
        h.r.onLockSts(1);
        h.t += 60_000;
        h.pressAndWait(1);
        h.r.onLockSts(3);        // locked (no press line for it)
        h.t += 2_000;
        h.pressAndWait(1);
        assertEquals(0, h.stops);
    }

    @Test public void a_third_press_does_not_ask_again() {
        Rules h = rules();
        h.r.onLockSts(1);
        h.t += 60_000;
        h.pressAndWait(1);
        h.t += 2_000;
        h.pressAndWait(1);
        h.t += 2_000;
        h.pressAndWait(1);
        assertEquals(1, h.stops);
    }

    @Test public void door_lock_with_timestamp_0_is_ignored() {
        Rules h = rules();
        h.doors(1, 0);           // the EX5's never-sent default: every door "locked"
        assertTrue(h.logged("no time stamp"));
        h.t += 60_000;
        h.pressAndWait(1);
        h.t += 3_000;
        h.pressAndWait(1);
        assertEquals("LockSts says unlocked; the stamp-0 DOOR_LOCK is not believed", 1, h.stops);
    }

    @Test public void a_real_door_lock_reading_locked_starts_the_count_again() {
        Rules h = rules();
        h.doors(0, 123_456_789L);
        h.t += 60_000;
        h.pressAndWait(1);
        h.doors(1, 123_457_789L);        // every door locked
        h.pressAndWait(1);
        assertEquals("the press's own line says unlocked, but it is a first one again", 0, h.stops);
        h.pressAndWait(1);
        assertEquals(1, h.stops);
    }

    @Test public void a_press_line_without_the_lock_uses_what_the_car_said_last() {
        Rules h = rules();
        h.t += 60_000;
        h.r.onPress(h.press(Integer.MIN_VALUE));
        assertTrue(h.logged("the lock state is not known"));
        h.r.onLockSts(1);
        h.r.onPress(h.press(Integer.MIN_VALUE));
        h.t += 2_000;
        h.r.onPress(h.press(Integer.MIN_VALUE));
        assertEquals(1, h.stops);
    }

    @Test public void judged_by_its_own_line_not_by_what_the_car_reads_later() {
        Rules h = rules();
        h.r.onLockSts(1);
        h.t += 60_000;
        h.r.onLockSts(1);                // the log is ahead: the unlock after it has been read already
        h.r.onPress(h.press(3));         // but this line is the lock
        h.t += 1_500;
        h.r.onPress(h.press(1));
        assertEquals("one unlock only", 0, h.stops);
        assertEquals(1, h.r.count());
    }

    @Test public void only_the_keys_button_counts_as_a_press() {
        for (int trig : new int[] { 9, 5, 2, 3, 4, 7, 10, 11, 0 }) {
            Rules h = rules();
            h.r.onLockSts(3);
            h.t += 60_000;
            for (int i = 0; i < 3; i++) {
                UnlockDetector.Press p = h.press(1);
                p.lockTrig = trig;
                h.r.onLockSts(1);
                h.r.onPress(p);
                h.t += 2_000;
            }
            assertEquals("LockTrig " + trig, 0, h.stops);
            assertEquals(0, h.r.count());
            assertTrue(h.logged("unlocked without the key's button (its own LockSts 1, LockTrig " + trig));
        }
    }

    @Test public void coming_back_between_two_presses_does_not_clear_the_count() {
        Rules h = rules();
        h.r.onLockSts(1);
        h.t += 60_000;
        for (int trig : new int[] { 1, 9, 1 }) {
            UnlockDetector.Press p = h.press(1);
            p.lockTrig = trig;
            h.r.onPress(p);
            h.t += 2_000;
        }
        assertEquals("two presses of the button", 1, h.stops);
    }

    /** The car's log: one press of the button, then lock, unlock and lock by trigger 9. */
    @Test public void a_lock_is_no_press_and_one_unlock_is_not_two() {
        final List<UnlockDetector.Press> found = new ArrayList<>();
        final Rules h = rules();
        UnlockDetector det = new UnlockDetector(new UnlockDetector.Host() {
            @Override public void log(String line) { h.rlog.add(line); }
            @Override public void press(UnlockDetector.Press p) { found.add(p); h.r.onPress(p); }
        }, new UnlockDetector.Config());
        String tail = ",Vstd=0,RV=0,ObdAct=0,StrtIn=0,Amb=0,PowerKey=0";
        String pwr = ":PWR:DBG:[InputMsgChange_0]UM=1,CM=0,HvBatt=0,Disp=810,DrvrPf=0,Door=2,Chrg=0,ChgStsUB_Tri=0,LockSts=";
        String[][] arrivals = {
            { "20:00:22.772", "01-08 20:00:22 97926" + pwr + "3,LockTrig=5" + tail },
            { "20:00:23.631", "01-08 20:00:22 98117:GWAVM:DBG:PAS_Byte225=3", "01-08 20:00:23 98928" + pwr + "3,LockTrig=5" + tail },
            { "20:00:37.031", "01-08 20:00:36 112327" + pwr + "1,LockTrig=1" + tail },
            { "20:00:37.783", "01-08 20:00:36 112397:GWAVM:DBG:PAS_Byte225=3" },
            { "20:00:38.393", "01-08 20:00:37 113323" + pwr + "1,LockTrig=1" + tail },
            { "20:01:31.998", "01-08 20:01:31 167077" + pwr + "3,LockTrig=9" + tail },
            { "20:01:32.140", "01-08 20:01:31 167122" + pwr + "3,LockTrig=9" + tail },
            { "20:01:33.415", "01-08 20:01:31 167236:GWAVM:DBG:PAS_Byte225=3", "01-08 20:01:32 168079" + pwr + "3,LockTrig=9" + tail },
            { "20:01:33.932", "01-08 20:01:33 169223" + pwr + "1,LockTrig=9" + tail },
            { "20:01:34.882", "01-08 20:01:33 169279:GWAVM:DBG:PAS_Byte225=3" },
            { "20:01:35.081", "01-08 20:01:34 170222" + pwr + "1,LockTrig=9" + tail },
            { "20:01:45.013", "01-08 20:01:45 180224" + pwr + "3,LockTrig=9" + tail },
            { "20:01:45.170", "01-08 20:01:45 180317:GWAVM:DBG:PAS_Byte225=3" },
        };
        for (String[] w : arrivals) {
            h.t = msOfDay(w[0]);
            det.feed(String.join("\n", java.util.Arrays.copyOfRange(w, 1, w.length)), h.t);
            h.r.onLockSts(det.lastLockSts());
        }
        assertEquals(5, found.size());
        assertEquals("[3/5, 1/1, 3/9, 1/9, 3/9]", found.stream().map(p -> p.lockSts + "/" + p.lockTrig).collect(java.util.stream.Collectors.toList()).toString());
        assertEquals("nothing asked", 0, h.stops);
        assertTrue("the one press of the button counted", h.logged("first press counted (unlocked by its own LockSts 1)"));
        assertTrue(h.logged("not a press of unlock: the car locked (its own LockSts 3, LockTrig 9); the count starts again"));
        assertTrue(h.logged("not counted: the car unlocked without the key's button (its own LockSts 1, LockTrig 9"));
        assertEquals(0, h.r.count());
    }

    /** Lines of the same second: the pair takes the PWR line nearest by the MCU's tick, not the first one of that second. */
    @Test public void the_line_of_the_press_itself_is_paired() {
        final List<UnlockDetector.Press> found = new ArrayList<>();
        UnlockDetector det = new UnlockDetector(new UnlockDetector.Host() {
            @Override public void log(String line) { }
            @Override public void press(UnlockDetector.Press p) { found.add(p); }
        }, new UnlockDetector.Config());
        String pwr = ":PWR:DBG:[InputMsgChange_0]UM=1,CM=0,LockSts=";
        det.feed("01-08 20:01:33 169010" + pwr + "3,LockTrig=9\n01-08 20:01:33 169900" + pwr + "1,LockTrig=1\n01-08 20:01:33 169960:GWAVM:DBG:PAS_Byte225=3", 1_000_000);
        assertEquals(1, found.size());
        assertEquals(1, found.get(0).lockSts);
        assertEquals(1, found.get(0).lockTrig);
    }

    @Test public void switched_off_does_nothing() {
        Rules h = rules();
        UnlockRules.Config c = new UnlockRules.Config();
        c.on = false;
        h.r.setConfig(c);
        h.r.onLockSts(1);
        h.t += 60_000;
        h.pressAndWait(1);
        h.t += 2_000;
        h.pressAndWait(1);
        assertEquals(0, h.stops);
    }

    @Test public void the_answer_is_logged_not_charging_included() {
        Rules h = rules();
        h.answer = "not-charging";
        h.r.onLockSts(1);
        h.t += 60_000;
        h.pressAndWait(1);
        h.t += 2_000;
        h.pressAndWait(1);
        assertTrue(h.logged("answered not-charging"));
    }

    /**
     * The car's log (Carkit 0.7.5's log of the MCU lines, as they arrived): locked
     * (LockSts 3), an unlock press at 10:55:48 (LockSts 1, LockTrig 9), then presses at 10:55:56, 10:56:00 and
     * 10:56:04 (LockTrig 1). 0.7.5 refused all (DOOR_LOCK's stamp-0 default said "locked") and its 5 s debounce
     * swallowed the 10:56:00 one. 0.8.7: the unlock at 10:55:48 has trigger 9, which is not the button: charging stops at the
     * second press after it (10:56:00), and the last one is a first press again.
     */
    @Test public void the_sequence_stops_at_the_second_press_of_the_button() {
        final List<UnlockDetector.Press> found = new ArrayList<>();
        final Rules h = rules();
        final List<Runnable> due = new ArrayList<>();
        UnlockDetector det = new UnlockDetector(new UnlockDetector.Host() {
            @Override public void log(String line) { log.add(line); }
            @Override public void press(UnlockDetector.Press p) { found.add(p); h.r.onPress(p); }
        }, new UnlockDetector.Config());
        h.doors(1, 0);           // as the car sends DOOR_LOCK: 1 with no time stamp
        String pre = "01-08 ";
        String tail = ",Vstd=0,RV=0,ObdAct=0,StrtIn=0,Amb=0,PowerKey=0";
        String[][] arrivals = {
            // arrival (ms of the day, Carkit's clock), the lines in that window
            { "10:50:42.796", pre + "10:50:40 53740232:PWR:DBG:[InputMsgChange_0]UM=1,CM=0,Door=2,Chrg=2,LockSts=3,LockTrig=11" + tail },
            { "10:53:22.237", pre + "10:53:19 53899728:PWR:DBG:[InputMsgChange_0]UM=1,CM=0,Door=2,Chrg=2,LockSts=3,LockTrig=11" + tail },
            { "10:55:50.340", pre + "10:55:47 54047728:PWR:DBG:[InputMsgChange_0]UM=1,CM=0,Door=2,Chrg=2,LockSts=1,LockTrig=9" + tail },
            { "10:55:50.422", pre + "10:55:47 54047782:PWR:DBG:[InputMsgChange_0]UM=1,CM=0,Door=2,Chrg=2,LockSts=1,LockTrig=9" + tail },
            { "10:55:51.627", pre + "10:55:48 54047839:GWAVM:DBG:PAS_Byte225=3", pre + "10:55:48 54048728:PWR:DBG:[InputMsgChange_0]UM=1,CM=0,Door=2,Chrg=2,LockSts=1,LockTrig=9" + tail },
            { "10:55:59.027", pre + "10:55:56 54056428:PWR:DBG:[InputMsgChange_0]UM=1,CM=0,Door=2,Chrg=2,LockSts=1,LockTrig=1" + tail },
            { "10:55:59.987", pre + "10:55:56 54056484:GWAVM:DBG:PAS_Byte225=3", pre + "10:55:57 54057482:PWR:DBG:[InputMsgChange_0]UM=1,CM=0,Door=2,Chrg=2,LockSts=1,LockTrig=1" + tail },
            { "10:56:03.180", pre + "10:56:00 54060628:PWR:DBG:[InputMsgChange_0]UM=1,CM=0,Door=2,Chrg=2,LockSts=1,LockTrig=1" + tail, pre + "10:56:00 54060684:GWAVM:DBG:PAS_Byte225=3" },
            { "10:56:04.628", pre + "10:56:01 54061628:PWR:DBG:[InputMsgChange_0]UM=1,CM=0,Door=2,Chrg=2,LockSts=1,LockTrig=1" + tail, pre + "10:56:02 54062127:PWR:DBG:[InputMsgChange_0]UM=1,CM=0,Door=2,Chrg=2,LockSts=1,LockTrig=1" + tail },
            { "10:56:06.379", pre + "10:56:03 54063782:PWR:DBG:[InputMsgChange_0]UM=1,CM=0,Door=2,Chrg=2,LockSts=1,LockTrig=1" + tail, pre + "10:56:04 54063799:GWAVM:DBG:PAS_Byte225=3" },
            { "10:56:09.919", pre + "10:56:07 54067428:PWR:DBG:[InputMsgChange_0]UM=1,CM=0,Door=2,Chrg=2,LockSts=1,LockTrig=1" + tail },
        };
        int stopsAtThird = -1;
        for (String[] w : arrivals) {
            long at = msOfDay(w[0]);
            h.t = at;
            det.feed(String.join("\n", java.util.Arrays.copyOfRange(w, 1, w.length)), at);
            if (det.lastLockSts() != Integer.MIN_VALUE) h.r.onLockSts(det.lastLockSts());
            if (found.size() == 3 && stopsAtThird < 0) stopsAtThird = h.stops;
        }
        assertEquals("four found (one B line each)", 4, found.size());
        assertEquals("[9, 1, 1, 1]", found.stream().map(p -> p.lockTrig).collect(java.util.stream.Collectors.toList()).toString());
        assertEquals("charging stopped at the second press of the button", 1, stopsAtThird);
        assertEquals(54056484L, found.get(1).mcuTick);
        assertTrue(h.logged("first press counted"));
        assertTrue(h.logged("second press, 4.2 s after the first"));
        assertEquals("the last one is a first press again", 1, h.stops);
        assertEquals(1, h.r.count());
    }

    private static long msOfDay(String hms) {
        String[] p = hms.split("[:.]");
        return ((Long.parseLong(p[0]) * 60 + Long.parseLong(p[1])) * 60 + Long.parseLong(p[2])) * 1000 + Long.parseLong(p[3]);
    }

    // ------------------------------------------------------------------ the car's own log, replayed

    /**
     * The MCU log windows of the capture,
     * as they arrived. Two single presses at 21:50:16 and 21:50:49 (MCU clock) were made on purpose; the same pattern
     * comes once more at 21:55:36 (what that was is to be confirmed on the car: a third press, or something else,
     * such as a door).
     */
    @Test public void the_capture_gives_three_events_one_per_pattern() throws Exception {
        java.io.InputStream in = getClass().getClassLoader().getResourceAsStream("unlock/mcu-two-presses.txt");
        org.junit.Assert.assertNotNull(in);
        java.io.BufferedReader rd = new java.io.BufferedReader(new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8));
        String line;
        while ((line = rd.readLine()) != null) {
            if (line.startsWith("#") || line.isEmpty()) continue;
            int tab = line.indexOf('\t');
            long at = Long.parseLong(line.substring(0, tab));
            String text = line.substring(tab + 1).replace("\\r", "\r").replace("\\n", "\n").replace("\\\\", "\\");
            d.feed(text, at);
        }
        assertEquals(3, presses.size());
        for (UnlockDetector.Press p : presses) {
            assertTrue(p.byMcuClock);
            assertTrue(p.gapMs <= 1000);
            assertEquals(1, p.lockSts);
        }
        assertTrue(presses.get(0).lineA.contains("21:50:16 2004518:PWR:DBG:[InputMsgChange_0]"));
        assertTrue(presses.get(1).lineA.contains("21:50:49 2037418:PWR:DBG:[InputMsgChange_0]"));
        assertTrue(presses.get(2).lineA.contains("21:55:36 2324172:PWR:DBG:[InputMsgChange_0]"));
        long gap1 = presses.get(1).at - presses.get(0).at;
        assertTrue("about 33 s apart by arrival: " + gap1, gap1 > 25_000 && gap1 < 40_000);
    }
}

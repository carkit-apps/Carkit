package dev.ex5.carkit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

import dev.ex5.carkit.adb.AdbKeeper;

/** "Keep ADB open" in the mode "request" (0.5.0): open for the window, closed once at its end, the USB stick left alone. */
public class AdbRequestModeTest {
    AdbKeeperTest.Unit unit;
    AdbKeeper.Config config;
    AdbKeeper.Saved saved;

    @Before public void setUp() {
        unit = new AdbKeeperTest.Unit();
        config = TestHome.adb();
        config.mode = AdbKeeper.REQUEST;
        saved = new AdbKeeper.Saved();
    }

    void start() {
        unit.keeper = new AdbKeeper(unit, config, saved);
        unit.keeper.start();
    }

    AdbKeeper.Config window(long until) {
        AdbKeeper.Config c = TestHome.adb();
        c.mode = AdbKeeper.REQUEST;
        c.windowUntil = until;
        return c;
    }

    @Test public void noWindow_adbOff_nothingWritten() {
        start();
        unit.pass(10 * 60_000);
        assertEquals(0, unit.puts);
        assertEquals(0, unit.keeper.status().windowUntil);
    }

    @Test public void window_opens_thenEnds_closedOnce() {
        start();
        unit.keeper.setConfig(window(unit.wall + 30 * 60_000));
        unit.pass(AdbKeeper.DELAY_MS);
        assertEquals(1, unit.value);
        assertEquals(AdbKeeper.ON, unit.keeper.status().state);
        assertTrue(unit.keeper.status().windowUntil > 0);
        unit.pass(30 * 60_000);
        unit.pass(AdbKeeper.DELAY_MS);
        assertEquals(0, unit.value);
        assertEquals(0, unit.keeper.status().windowUntil);
        assertTrue(unit.logged("the ADB window ended"));
    }

    @Test public void carResets_duringTheWindow_reopened() {
        start();
        unit.keeper.setConfig(window(unit.wall + 60 * 60_000));
        unit.pass(AdbKeeper.DELAY_MS);
        unit.carSets(0);                     // the car switches it off (a restart of a part, standby)
        unit.pass(AdbKeeper.DELAY_MS);
        assertEquals(1, unit.value);
    }

    @Test public void afterTheWindow_theStickOpensAdb_leftAlone() {
        start();
        unit.keeper.setConfig(window(unit.wall + 5 * 60_000));
        unit.pass(AdbKeeper.DELAY_MS);
        unit.pass(5 * 60_000 + AdbKeeper.DELAY_MS);
        assertEquals(0, unit.value);
        unit.keeper.onSettingChanged();
        int puts = unit.puts;
        unit.carSets(1);                     // the USB stick (the rescue)
        unit.pass(30 * 60_000);
        assertEquals(1, unit.value);
        assertEquals(puts, unit.puts);
        assertEquals(AdbKeeper.OUTSIDE, unit.keeper.status().state);
    }

    @Test public void closedFromTheLaptop_closesNow() {
        start();
        unit.keeper.setConfig(window(unit.wall + 60 * 60_000));
        unit.pass(AdbKeeper.DELAY_MS);
        unit.keeper.setConfig(window(0));
        unit.pass(AdbKeeper.DELAY_MS);
        assertEquals(0, unit.value);
    }

    @Test public void windowEndedWhileTheAppWasNotRunning_closedAtTheStart() {
        unit.value = 1;
        config.windowUntil = unit.wall - 60_000;
        start();
        unit.pass(AdbKeeper.DELAY_MS);
        assertEquals(0, unit.value);
    }

    @Test public void startWithNoWindowEver_adbOpenByTheStick_leftAlone() {
        unit.value = 1;
        start();
        unit.pass(10 * 60_000);
        assertEquals(1, unit.value);
        assertEquals(0, unit.puts);
    }
}

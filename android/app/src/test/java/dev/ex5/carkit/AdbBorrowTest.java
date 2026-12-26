package dev.ex5.carkit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

import dev.ex5.carkit.adb.AdbKeeper;

/**
 * 0.6.6: adbd lent to Carkit itself for the Android Auto patch. While lent, "Keep ADB open" / "ADB on request"
 * corrects nothing and logs no RESET; given back, it is what it wants again (and never opens ADB by itself).
 */
public class AdbBorrowTest {
    AdbKeeperTest.Unit unit;
    AdbKeeper.Config config;

    @Before public void setUp() {
        unit = new AdbKeeperTest.Unit();
        config = TestHome.adb();
        config.mode = AdbKeeper.REQUEST;
    }

    void start() {
        unit.keeper = new AdbKeeper(unit, config, new AdbKeeper.Saved());
        unit.keeper.start();
        unit.pass(AdbKeeper.DELAY_MS + 1000);
    }

    @Test public void request_noWindow_lentAndGivenBack_keeperWritesNothing() {
        start();
        assertEquals(0, unit.puts);
        unit.keeper.setBorrowed(true, "test");
        assertTrue(unit.keeper.borrowed());
        unit.carSets(1);                      // the module's own write for the loan
        unit.pass(5 * 60_000);
        assertEquals(AdbKeeper.BORROWED, unit.keeper.status().state);
        unit.carSets(0);                      // the car resets it meanwhile
        unit.pass(5 * 60_000);
        assertEquals("nothing corrected while lent", 0, unit.puts);
        assertFalse(unit.logged("RESET"));
        unit.carSets(1);
        // given back: the module writes what the keeper wants (here: nothing wanted -> it writes 0), then ends the loan
        int want = unit.keeper.wantedNow();
        assertTrue(want == AdbKeeper.NOT_SET || want == 0);
        unit.value = 0;
        unit.keeper.setBorrowed(false, "given back");
        unit.pass(30 * 60_000);
        assertFalse(unit.keeper.borrowed());
        assertFalse("the keeper never opens ADB by itself in request mode", unit.writes.contains("adb_enabled=1"));
        assertEquals(0, unit.value);
    }

    @Test public void always_wantsOn_soTheLoanLeavesItOn() {
        config.mode = AdbKeeper.ALWAYS;
        unit.value = 1;
        start();
        assertEquals(1, unit.keeper.wantedNow());
        unit.keeper.setBorrowed(true, "test");
        unit.keeper.setBorrowed(false, "given back");
        unit.pass(60_000);
        assertEquals(1, unit.value);
        assertEquals(0, unit.puts);
    }

    /**
     * 0.8.4: two loans at once (the Android Auto patch, Car appearance). The keeper is told "borrowed" at the first
     * and "given back" at the last only: in between, a give-back by one part does not hand adbd to the keeper, and a
     * reset by the car meanwhile is not corrected.
     */
    @Test public void twoLoans_theKeeperIsToldOnlyAtTheFirstAndTheLast() {
        start();
        dev.ex5.carkit.adb.AdbLoans loans = new dev.ex5.carkit.adb.AdbLoans();
        dev.ex5.carkit.adb.AdbLoans.Loan a = loans.open("the Android Auto patch", unit.value);
        assertTrue(a.first);
        unit.keeper.setBorrowed(true, a.who);
        unit.carSets(1);
        dev.ex5.carkit.adb.AdbLoans.Loan b = loans.open("Car appearance", unit.value);
        assertFalse("not the first: the keeper is not told again", b.first);
        assertEquals("A gives back while B holds: nothing to write", null, loans.close(a, unit.keeper.wantedNow()));
        assertTrue("still borrowed", unit.keeper.borrowed());
        unit.carSets(0);                 // the car resets it meanwhile
        unit.pass(5 * 60_000);
        assertEquals("nothing corrected while B holds", 0, unit.puts);
        unit.carSets(1);
        Integer target = loans.close(b, unit.keeper.wantedNow());
        assertEquals(Integer.valueOf(0), target);
        unit.value = target;
        unit.keeper.setBorrowed(false, "given back");
        unit.pass(30 * 60_000);
        assertFalse(unit.keeper.borrowed());
        assertEquals(0, unit.value);
        assertFalse(unit.logged("RESET"));
    }

    @Test public void requestWindowOpen_wantsOn() {
        config.windowUntil = unit.wall + 30 * 60_000;
        start();
        assertEquals(1, unit.keeper.wantedNow());
    }
}

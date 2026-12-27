package dev.ex5.carkit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

import dev.ex5.carkit.adb.AdbKeeper;
import dev.ex5.carkit.adb.AdbLoans;

/**
 * 0.8.4: adbd lent to two parts of Carkit at once (the Android Auto patch and Car appearance), counted. On the car,
 * the patch's give-back switched adbd off in the middle of the look's copy.
 */
public class AdbLoansTest {
    AdbKeeperTest.Unit unit;
    AdbKeeper.Config config;
    AdbLoans loans;

    /**
     * What AdbKeepModule.borrowAdb and giveBackAdb do with the loans, against the pretend head unit: write 1 for a
     * loan that needs it, tell "Keep ADB open" only at 0 -> 1 and 1 -> 0 loans, write back only at the last.
     */
    AdbLoans.Loan borrow(String who) {
        AdbLoans.Loan l = loans.open(who, unit.value);
        if (l.first) unit.keeper.setBorrowed(true, who);
        if (l.write1) unit.putAdbEnabled(1);
        return l;
    }

    void giveBack(AdbLoans.Loan l) {
        Integer target = loans.close(l, unit.keeper.wantedNow());
        if (target == null) return;
        if (unit.value != target) unit.putAdbEnabled(target);
        unit.keeper.setBorrowed(false, "given back");
    }

    @Before public void setUp() {
        unit = new AdbKeeperTest.Unit();
        config = TestHome.adb();
        config.mode = AdbKeeper.REQUEST;     // as on the car: "ADB on request", no window
        loans = new AdbLoans();
    }

    void start() {
        unit.keeper = new AdbKeeper(unit, config, new AdbKeeper.Saved());
        unit.keeper.start();
        unit.pass(AdbKeeper.DELAY_MS + 1000);
    }

    // ------------------------------------------------------------------ AdbLoans alone

    @Test public void plain_firstLoanRemembersTheValueBefore_onlyTheLastCloseGivesIt() {
        AdbLoans.Loan a = loans.open("the Android Auto patch", 0);
        assertTrue(a.first);
        assertTrue("adbd was off: write 1", a.write1);
        AdbLoans.Loan b = loans.open("Car appearance", 1);
        assertFalse(b.first);
        assertFalse("adbd is on already: nothing to write", b.write1);
        assertEquals(0, loans.before());
        assertEquals("the Android Auto patch, Car appearance", loans.holdersText());
        assertNull("another loan is open: nothing written", loans.close(a, AdbKeeper.NOT_SET));
        assertEquals("Car appearance", loans.holdersText());
        assertEquals("the last: back to the value from before the first loan", Integer.valueOf(0), loans.close(b, AdbKeeper.NOT_SET));
        assertEquals(0, loans.count());
        assertEquals("nobody", loans.holdersText());
        assertNull("closed twice: nothing", loans.close(b, AdbKeeper.NOT_SET));
    }

    @Test public void plain_wantedNowWins_andNotSetBeforeIsOff() {
        AdbLoans.Loan a = loans.open("x", AdbKeeper.NOT_SET);
        assertEquals(Integer.valueOf(1), loans.close(a, 1));
        a = loans.open("x", 1);
        assertEquals("the keeper wants it off now", Integer.valueOf(0), loans.close(a, 0));
        a = loans.open("x", AdbKeeper.NOT_SET);
        assertEquals("not set before: off, as Android reads it", Integer.valueOf(0), loans.close(a, AdbKeeper.NOT_SET));
        a = loans.open("x", 1);
        assertEquals("on before, no wish: on", Integer.valueOf(1), loans.close(a, AdbKeeper.NOT_SET));
    }

    @Test public void plain_aDroppedLoanWritesNothing() {
        AdbLoans.Loan a = loans.open("a", 0);
        AdbLoans.Loan b = loans.open("b", 0);
        assertFalse("b dropped, a still open", loans.drop(b));
        assertEquals(Integer.valueOf(0), loans.close(a, AdbKeeper.NOT_SET));
        AdbLoans.Loan c = loans.open("c", 0);
        assertTrue(loans.drop(c));
        assertEquals(AdbKeeper.NOT_SET, loans.before());
    }

    // ------------------------------------------------------------------ with "Keep ADB open"

    /** A (the patch) borrows 0 -> 1, B (the look) joins, A gives back: adbd stays 1; B gives back: 0. */
    @Test public void aThenB_aGivesBackFirst_adbdStaysOnUntilB() {
        start();
        assertEquals(0, unit.value);
        AdbLoans.Loan a = borrow("the Android Auto patch");
        assertEquals(1, unit.value);
        assertTrue(unit.keeper.borrowed());
        AdbLoans.Loan b = borrow("Car appearance");
        int puts = unit.puts;
        giveBack(a);
        assertEquals("the look's copy goes on: adbd stays on", 1, unit.value);
        assertEquals("nothing written", puts, unit.puts);
        assertTrue("still borrowed: the keeper corrects nothing", unit.keeper.borrowed());
        unit.pass(5 * 60_000);
        assertEquals(1, unit.value);
        giveBack(b);
        assertEquals("the last loan: off again, as before", 0, unit.value);
        assertFalse(unit.keeper.borrowed());
        unit.pass(30 * 60_000);
        assertEquals(0, unit.value);
        assertFalse(unit.logged("RESET"));
    }

    @Test public void aThenB_bGivesBackFirst() {
        start();
        AdbLoans.Loan a = borrow("the Android Auto patch");
        AdbLoans.Loan b = borrow("Car appearance");
        giveBack(b);
        assertEquals(1, unit.value);
        assertTrue(unit.keeper.borrowed());
        giveBack(a);
        assertEquals(0, unit.value);
        assertFalse(unit.keeper.borrowed());
    }

    @Test public void aWindowOpenedDuringTheLoan_leavesAdbdOn() {
        start();
        AdbLoans.Loan a = borrow("the Android Auto patch");
        AdbLoans.Loan b = borrow("Car appearance");
        AdbKeeper.Config c = TestHome.adb();
        c.mode = AdbKeeper.REQUEST;
        c.windowUntil = unit.wall + 30 * 60_000;     // "ADB on request": a window opened meanwhile
        unit.keeper.setConfig(c);
        giveBack(a);
        giveBack(b);
        assertEquals("the window wants it on", 1, unit.value);
        assertFalse(unit.keeper.borrowed());
        unit.pass(10 * 60_000);
        assertEquals(1, unit.value);
    }

    @Test public void always_staysOn_andNothingIsWritten() {
        config.mode = AdbKeeper.ALWAYS;
        unit.value = 1;
        start();
        int puts = unit.puts;
        AdbLoans.Loan a = borrow("the Android Auto patch");
        AdbLoans.Loan b = borrow("Car appearance");
        assertFalse(a.write1);
        assertFalse(b.write1);
        giveBack(b);
        giveBack(a);
        assertEquals(1, unit.value);
        assertEquals(puts, unit.puts);
        assertFalse(unit.keeper.borrowed());
    }

    /** Up to 0.8.3: one flag and each part's own "before": B saw 1 and took no loan; A's give-back wrote 0 under B. */
    @Test public void theOldWay_wouldHaveSwitchedItOffUnderB() {
        start();
        int beforeA = unit.value;                 // A: 0
        unit.keeper.setBorrowed(true, "A");
        unit.putAdbEnabled(1);
        boolean bBorrowed = unit.value != 1;      // B: adbd answers, so no loan
        assertFalse(bBorrowed);
        unit.putAdbEnabled(beforeA);              // A gives back
        unit.keeper.setBorrowed(false, "A done");
        assertEquals("what happened on the car: off in the middle of B's copy", 0, unit.value);
    }
}

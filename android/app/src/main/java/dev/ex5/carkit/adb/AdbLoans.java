package dev.ex5.carkit.adb;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 0.8.4: adbd lent to several parts of Carkit at once, counted. Plain Java (desk test: AdbLoansTest).
 *
 * Up to 0.8.3 each part (the Android Auto patch, Car appearance) kept its own "value before" and gave adbd back by
 * itself. On the car the patch switched adb_enabled 0 -> 1, Car appearance saw adbd
 * already answering and took no loan, and the patch's give-back wrote 0 in the middle of the look's copy ("adbd
 * closed the connection"). Now:
 *
 *   - every part always takes a loan, also when adbd already answers;
 *   - the value from before is remembered on the first loan only;
 *   - adb_enabled is written back only when the last loan closes: what "Keep ADB open" wants then (a window opened
 *     meanwhile, "always"), else the value from before the first loan;
 *   - "Keep ADB open" is told "borrowed" only when the count goes 0 -> 1 and "given back" only when it goes 1 -> 0.
 */
public final class AdbLoans {

    /** One loan, handed back to close(). */
    public static final class Loan {
        public final int token;
        public final String who;
        /** adb_enabled must be written 1 for this loan (it was not 1 when it was opened). */
        public final boolean write1;
        /** The first loan: "Keep ADB open" is to be told "borrowed". */
        public final boolean first;

        Loan(int token, String who, boolean write1, boolean first) {
            this.token = token; this.who = who; this.write1 = write1; this.first = first;
        }

        @Override public String toString() { return who + " (#" + token + ")"; }
    }

    private final Map<Integer, String> open = new LinkedHashMap<>();
    private int next = 1;
    private int before = AdbKeeper.NOT_SET;

    /**
     * Opens a loan. The value adb_enabled has now is remembered only when no other loan is open.
     *
     * @param adbEnabledNow adb_enabled as read now (1, 0, or AdbKeeper.NOT_SET)
     */
    public synchronized Loan open(String who, int adbEnabledNow) {
        boolean first = open.isEmpty();
        if (first) before = adbEnabledNow;
        Loan l = new Loan(next++, who, adbEnabledNow != 1, first);
        open.put(l.token, who);
        return l;
    }

    /**
     * Closes a loan.
     *
     * @param wantedNow what "Keep ADB open" wants now: 1, 0 or AdbKeeper.NOT_SET (no wish)
     * @return the value adb_enabled is to have now that the last loan is closed (1 or 0), or null while other loans are
     *         still open (or the loan was closed already): then nothing is written
     */
    public synchronized Integer close(Loan loan, int wantedNow) {
        if (loan == null || open.remove(loan.token) == null) return null;
        if (!open.isEmpty()) return null;
        int b = before;
        before = AdbKeeper.NOT_SET;
        if (wantedNow == 1 || wantedNow == 0) return wantedNow;
        return b == 1 ? 1 : 0;    // (not set before: off, as Android reads it)
    }

    /** Drops a loan that could not be had (adbd could not be switched on): nothing is to be written for it. True when it was the last. */
    public synchronized boolean drop(Loan loan) {
        if (loan == null || open.remove(loan.token) == null) return false;
        if (!open.isEmpty()) return false;
        before = AdbKeeper.NOT_SET;
        return true;
    }

    public synchronized int count() { return open.size(); }

    /** Who holds a loan now, in the order they took it. */
    public synchronized List<String> holders() { return new ArrayList<>(open.values()); }

    /** adb_enabled before the first open loan (AdbKeeper.NOT_SET when none is open). */
    public synchronized int before() { return before; }

    public synchronized String holdersText() {
        return open.isEmpty() ? "nobody" : String.join(", ", open.values());
    }
}

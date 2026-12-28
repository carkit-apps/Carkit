package dev.ex5.carkit.comfort;

import java.util.ArrayDeque;

/**
 * 0.9.0: a seat signal that flickers (the front passenger's "occupied" jumps between 1 and 2 with somebody sitting there):
 * how much of the last while it read occupied. No Android in it.
 */
public final class SeatHistory {
    private static final long KEEP_MS = 120_000;

    private static final class Change {
        final long at;
        final int value;
        Change(long at, int value) { this.at = at; this.value = value; }
    }

    private final ArrayDeque<Change> changes = new ArrayDeque<>();

    /** A value (1 empty, 2 occupied, ComfortCar.UNKNOWN) at a time (ms, any clock that only goes up). */
    public void on(int value, long at) {
        Change last = changes.peekLast();
        if (last != null && last.value == value) return;
        changes.addLast(new Change(at, value));
        // the oldest change that still covers the start of KEEP_MS stays
        while (changes.size() > 1) {
            java.util.Iterator<Change> i = changes.iterator();
            i.next();
            if (i.next().at > at - KEEP_MS) break;
            changes.removeFirst();
        }
    }

    public void clear() { changes.clear(); }

    /**
     * The part of the last windowMs it read occupied, 0 to 1; NaN when it was not known for all of that time (or for less
     * than atLeastMs of it, when the readings began within the window).
     */
    public float share(long now, long windowMs, long atLeastMs) {
        long from = now - windowMs, known = 0, taken = 0;
        Change prev = null;
        for (Change c : changes) {
            if (prev != null) {
                long a = Math.max(prev.at, from), b = Math.min(c.at, now);
                if (b > a && prev.value != ComfortCar.UNKNOWN) { known += b - a; if (prev.value == Ids.OCCUPIED) taken += b - a; }
            }
            prev = c;
        }
        if (prev != null) {
            long a = Math.max(prev.at, from);
            if (now > a && prev.value != ComfortCar.UNKNOWN) { known += now - a; if (prev.value == Ids.OCCUPIED) taken += now - a; }
        }
        if (known <= 0 || known < atLeastMs) return Float.NaN;
        return taken / (float) known;
    }
}

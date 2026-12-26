package dev.ex5.carkit.unlock;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * 0.6.1: finds a press of the remote's unlock button in the vehicle MCU's text log, with nothing of Android in it so
 * that it can be tested on a desk (UnlockDetectorTest).
 *
 * The log arrives as VHAL property 0x2110801F, a string. Each update carries a window of the MCU's recent lines, so a
 * line comes several times and lines can come out of order. What a press looks like (seen on the car,
 * two single presses 33 s apart, car on and unlocked, a door open; 20 minutes without presses had neither line):
 *
 *   PWR:DBG:[InputMsgChange_0]UM=2,CM=0,...,LockSts=1,LockTrig=1,...    (then its [InputMsgChange_1] line)
 *   GWAVM:DBG:PAS_Byte225=3                                             within about 0.1 s of the first
 *   PWR:DBG:[InputMsgChange_0]...                                       again about 1 s later
 *   GWAVM:DBG:PAS_Byte225=0                                             about 2 s later
 *
 * So one press = a line matching marker A and a line matching marker B within pairMs of each other (by the MCU's own
 * clock when both lines carry one, else by when they arrived), and then nothing more for debounceMs: by the MCU's tick
 * (milliseconds) when both presses' lines carry one, else by arrival. 0.8.0: 1.5 s (was 5 s, by arrival):
 * four presses in a test, the B lines' ticks 8.6 s, 4.2 s and 3.1 s apart (one B line per press),
 * and the 5 s debounce, by arrival, swallowed the third press. Each line is
 * taken once: by the MCU's tick number after the time (for example "2004518:"), or by its whole text when it has none.
 * Every line that matches a marker is reported to the log ("candidate"), and every pair that is skipped says why.
 */
public final class UnlockDetector {

    public static final String DEFAULT_MARKER_A = "\\[InputMsgChange_0\\]";
    public static final String DEFAULT_MARKER_B = "PAS_Byte225=3(?!\\d)";
    /** The MCU's tick: the first number of 4 or more digits followed by a colon. */
    public static final String DEFAULT_TICK = "(?:^|[\\s\\]:])(\\d{4,}):";
    public static final long DEFAULT_PAIR_MS = 2_000;
    public static final long DEFAULT_DEBOUNCE_MS = 1_500;
    /** Lines remembered for de-duplication. */
    static final int SEEN_MAX = 2_000;
    /** Candidates older than this (arrival) are forgotten. */
    static final long KEEP_MS = 15_000;

    private static final Pattern CLOCK = Pattern.compile("(?<!\\d)(\\d{1,2}):(\\d{2}):(\\d{2})(?:[.,](\\d{1,3}))?(?!\\d)");
    private static final Pattern LOCK_STS = Pattern.compile("LockSts=(-?\\d+)");
    private static final Pattern LOCK_TRIG = Pattern.compile("LockTrig=(-?\\d+)");
    private static final long DAY_MS = 86_400_000L;

    public static final class Config {
        public String markerA = DEFAULT_MARKER_A;
        public String markerB = DEFAULT_MARKER_B;
        public String tick = DEFAULT_TICK;
        public long pairMs = DEFAULT_PAIR_MS;
        public long debounceMs = DEFAULT_DEBOUNCE_MS;
    }

    /** One press found. */
    public static final class Press {
        public long at;              // arrival (the host's clock) of the line that completed the pair
        public String lineA = "", lineB = "";
        public int lockSts = Integer.MIN_VALUE, lockTrig = Integer.MIN_VALUE;   // from line A, when it has them
        public long gapMs;           // between the two lines
        /** 0.8.0: the MCU's tick (ms) of the B line, else of the A line; -1 = neither has one. */
        public long mcuTick = -1;
        public boolean byMcuClock;   // the gap is by the MCU's clock (else by arrival)
    }

    public interface Host {
        void log(String line);
        void press(Press p);
    }

    private static final class Cand {
        final boolean a;
        final long arrival, mcu;     // mcu: ms of the day by the MCU's clock, -1 = none
        final String line;
        boolean used;
        Cand(boolean a, long arrival, long mcu, String line) { this.a = a; this.arrival = arrival; this.mcu = mcu; this.line = line; }
    }

    private final Host host;
    private Pattern a, b, tick;
    private long pairMs, debounceMs;
    private final Map<String, Boolean> seen = new LinkedHashMap<String, Boolean>(256, 0.75f, false) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Boolean> e) { return size() > SEEN_MAX; }
    };
    private final List<Cand> cands = new ArrayList<>();
    private long lastPressAt = Long.MIN_VALUE / 2;
    private long lastPressTick = -1;
    private int lastLockSts = Integer.MIN_VALUE;
    private long lastLockStsAt;
    private long lastLockStsTick = -1;
    private int presses, candidates, lines;

    public UnlockDetector(Host host, Config config) {
        this.host = host;
        setConfig(config);
    }

    /** Takes new markers; a marker that is not a valid regex falls back to its default (logged). */
    public void setConfig(Config c) {
        a = compile(c.markerA, DEFAULT_MARKER_A, "marker A");
        b = compile(c.markerB, DEFAULT_MARKER_B, "marker B");
        tick = compile(c.tick, DEFAULT_TICK, "tick");
        pairMs = c.pairMs > 0 ? c.pairMs : DEFAULT_PAIR_MS;
        debounceMs = c.debounceMs >= 0 ? c.debounceMs : DEFAULT_DEBOUNCE_MS;
    }

    private Pattern compile(String re, String fallback, String what) {
        if (re == null || re.isEmpty()) return Pattern.compile(fallback);
        try {
            return Pattern.compile(re);
        } catch (PatternSyntaxException e) {
            host.log("unlock: " + what + " \"" + re + "\" is not a valid pattern (" + e.getDescription() + "): the default is used");
            return Pattern.compile(fallback);
        }
    }

    /** One update of the MCU log (the whole string), arrived at now (the host's clock, ms). */
    public void feed(String text, long now) {
        if (text == null || text.isEmpty()) return;
        for (Iterator<Cand> it = cands.iterator(); it.hasNext(); ) if (now - it.next().arrival > KEEP_MS) it.remove();
        for (String raw : text.split("[\\r\\n]+")) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            boolean isA = a.matcher(line).find(), isB = !isA && b.matcher(line).find();
            if (!isA && !isB) continue;          // only marker lines are remembered: the rest is never looked at again
            String key = key(line);
            if (seen.containsKey(key)) continue;
            seen.put(key, Boolean.TRUE);
            lines++;
            candidates++;
            long mcu = mcuMs(line);
            if (isA) {
                // the newest LockSts by the MCU's tick (lines can come out of order); by arrival without a tick
                int sts = intOf(LOCK_STS, line);
                long t = tickOf(line);
                if (sts != Integer.MIN_VALUE && (t < 0 || t >= lastLockStsTick)) {
                    lastLockSts = sts;
                    lastLockStsAt = now;
                    if (t >= 0) lastLockStsTick = t;
                }
            }
            host.log("unlock: candidate " + (isA ? "A" : "B") + (mcu >= 0 ? "" : " (no MCU time)") + ": " + shorten(line));
            Cand c = new Cand(isA, now, mcu, line);
            cands.add(c);
            match(c, now);
        }
    }

    private void match(Cand c, long now) {
        Cand best = null;
        long bestGap = Long.MAX_VALUE, bestTicks = Long.MAX_VALUE;
        boolean bestByMcu = false;
        long ct = tickOf(c.line);
        for (Cand o : cands) {
            if (o == c || o.used || o.a == c.a) continue;
            boolean byMcu = c.mcu >= 0 && o.mcu >= 0;
            long gap = byMcu ? clockGap(c.mcu, o.mcu) : Math.abs(c.arrival - o.arrival);
            // 0.8.7: the MCU's clock has whole seconds; between lines of the same second the tick (ms) decides, or a press could
            // get the LockSts of a line from just before it
            long ot = tickOf(o.line), ticks = ct >= 0 && ot >= 0 ? Math.abs(ct - ot) : Long.MAX_VALUE;
            if (gap <= pairMs && (gap < bestGap || (gap == bestGap && ticks < bestTicks))) { best = o; bestGap = gap; bestTicks = ticks; bestByMcu = byMcu; }
        }
        if (best == null) return;
        Cand ca = c.a ? c : best, cb = c.a ? best : c;
        long tick = tickOf(cb.line);
        if (tick < 0) tick = tickOf(ca.line);
        long since = tick >= 0 && lastPressTick >= 0 ? Math.abs(tick - lastPressTick) : now - lastPressAt;
        if (since < debounceMs) {
            ca.used = cb.used = true;
            host.log(String.format(Locale.US, "unlock: pair %d ms apart ignored: %d ms after the last press by the %s (debounce %d ms)", bestGap, since,
                    tick >= 0 && lastPressTick >= 0 ? "MCU's tick" : "arrival", debounceMs));
            return;
        }
        ca.used = cb.used = true;
        // every candidate of this press (the repeated A about 1 s later) is used up as well
        for (Cand o : cands) if (!o.used && Math.abs(o.arrival - now) <= pairMs) o.used = true;
        lastPressAt = now;
        lastPressTick = tick;
        presses++;
        Press p = new Press();
        p.at = now;
        p.lineA = ca.line;
        p.lineB = cb.line;
        p.lockSts = intOf(LOCK_STS, ca.line);
        p.lockTrig = intOf(LOCK_TRIG, ca.line);
        p.gapMs = bestGap;
        p.mcuTick = tick;
        p.byMcuClock = bestByMcu;
        host.log(String.format(Locale.US, "unlock: PRESS found (%d ms apart by the %s; LockSts=%s, LockTrig=%s)", bestGap, bestByMcu ? "MCU's clock" : "arrival",
                p.lockSts == Integer.MIN_VALUE ? "?" : String.valueOf(p.lockSts), p.lockTrig == Integer.MIN_VALUE ? "?" : String.valueOf(p.lockTrig)));
        host.press(p);
    }

    private String key(String line) {
        Matcher m = tick.matcher(line);
        if (m.find()) {
            String t = m.groupCount() >= 1 && m.group(1) != null ? m.group(1) : m.group();
            return "t" + t + "|" + (a.matcher(line).find() ? "A" : "B");
        }
        return "l" + line;
    }

    /** The MCU's tick of a line (ms on the EX5), -1 = none. */
    long tickOf(String line) {
        Matcher m = tick.matcher(line);
        if (!m.find()) return -1;
        try { return Long.parseLong(m.groupCount() >= 1 && m.group(1) != null ? m.group(1) : m.group().replaceAll("\\D", "")); } catch (NumberFormatException e) { return -1; }
    }

    static long mcuMs(String line) {
        Matcher m = CLOCK.matcher(line);
        if (!m.find()) return -1;
        int h = Integer.parseInt(m.group(1)), mi = Integer.parseInt(m.group(2)), s = Integer.parseInt(m.group(3));
        if (h > 23 || mi > 59 || s > 59) return -1;
        int ms = 0;
        if (m.group(4) != null) {
            String f = (m.group(4) + "00").substring(0, 3);
            ms = Integer.parseInt(f);
        }
        return ((h * 60L + mi) * 60L + s) * 1000L + ms;
    }

    /** The gap between two times of the day, across midnight. */
    static long clockGap(long x, long y) {
        long d = Math.abs(x - y) % DAY_MS;
        return Math.min(d, DAY_MS - d);
    }

    static int intOf(Pattern p, String line) {
        Matcher m = p.matcher(line);
        if (!m.find()) return Integer.MIN_VALUE;
        try { return Integer.parseInt(m.group(1)); } catch (NumberFormatException e) { return Integer.MIN_VALUE; }
    }

    private static String shorten(String line) { return line.length() <= 300 ? line : line.substring(0, 300) + "..."; }

    public int presses() { return presses; }
    public int candidates() { return candidates; }
    /** The LockSts of the newest A line, and when it came (the host's clock); MIN_VALUE = none yet. */
    public int lastLockSts() { return lastLockSts; }
    public long lastLockStsAt() { return lastLockStsAt; }
}

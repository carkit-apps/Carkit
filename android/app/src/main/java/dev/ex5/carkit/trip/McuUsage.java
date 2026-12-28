package dev.ex5.carkit.trip;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 0.6.8: the car's usage mode as the vehicle MCU logs it (MCU_LOG, 0x2110801F), with no Android in it. 0.8.7: the vehicle
 * service has the usage mode too, as 0x2140751C; up to 0.8.6 Carkit read 0x2140741C for it, which is the touch sound and
 * always reads 1, and took it for stuck. The MCU log stays the source for now; UsageCheck logs both side by side. Its lines
 * carry the raw usage mode (Volvo/Geely UsgModSts: 0 abandoned, 1 inactive, 2 convenience, 11 active, 13 driving):
 *
 *   01-08 11:13:17 7037183:PWR:DBG:[InputMsgChange_0]UM=13,CM=0,HvBatt=...      at every change of a power input
 *   01-08 18:14:18 800328:TRIP:DBG:UM2->2,1,Carti1,327848666,NTT327826572,40,...   about once a minute, and at a change
 *   01-08 18:08:42 464385:ODO:DBG:OdoPA,...,UM2,Li0,...                             every 10 to 40 s
 *
 * The TRIP line also gives the MCU's own clock (Carti, 0.1 s) and the time the car last left "driving" (NTT, same
 * clock): Carti - NTT is how long the car has been switched off, by the car's own count, across head unit restarts.
 * (Read from the car's logs: NTT moved to the end of each drive, not its start.)
 *
 * Each value of MCU_LOG holds a window of recent lines, so lines repeat; each line is used once, in order.
 */
public final class McuUsage {
    public static final int UNKNOWN = Integer.MIN_VALUE;
    /** Raw usage modes (CAN UsgModSts). */
    public static final int ABANDONED = 0, INACTIVE = 1, CONVENIENCE = 2, ACTIVE = 11, DRIVING = 13;

    public static final class Event {
        /** The usage mode the line reports. */
        public final int um;
        /** The kind of line: "PWR", "TRIP" or "ODO". */
        public final String source;
        /** TRIP lines only: seconds since the car last left driving (MCU clock), else -1. */
        public final long offSec;
        /** TRIP lines only: the MCU time of that (NTT), else -1. */
        public final long ntt;
        public final String line;
        /** The line's own time stamp ("01-08 18:14:18"), as month, day, hour, minute, second; month 0 = none. */
        final int mo, dd, hh, mi, ss;

        Event(int um, String source, long offSec, long ntt, String line) {
            this.um = um; this.source = source; this.offSec = offSec; this.ntt = ntt; this.line = line;
            Matcher t = STAMP.matcher(line);
            if (t.find()) {
                mo = num(t.group(1)); dd = num(t.group(2)); hh = num(t.group(3)); mi = num(t.group(4)); ss = num(t.group(5));
            } else {
                mo = dd = hh = mi = ss = 0;
            }
        }

        /**
         * When the MCU wrote the line, by the local clock (the MCU's clock follows GNSS), but never later than now and
         * never more than a day before it; now when the line has no usable time stamp.
         */
        public long at(long now, java.util.TimeZone zone) {
            if (mo < 1 || mo > 12) return now;
            java.util.Calendar c = java.util.Calendar.getInstance(zone, java.util.Locale.US);
            c.setTimeInMillis(now);
            int year = c.get(java.util.Calendar.YEAR);
            c.clear();
            c.setTimeZone(zone);
            c.set(year, mo - 1, dd, hh, mi, ss);
            long t = c.getTimeInMillis();
            if (t > now + 86_400_000L) { c.set(java.util.Calendar.YEAR, year - 1); t = c.getTimeInMillis(); }
            if (t > now) return now;
            if (now - t > 86_400_000L) return now;
            return t;
        }
    }

    private static final Pattern STAMP = Pattern.compile("(\\d{2})-(\\d{2}) (\\d{2}):(\\d{2}):(\\d{2}) \\d+:");

    private static final Pattern PWR = Pattern.compile("PWR:DBG:\\[InputMsgChange_0\\]UM=(\\d+)");
    private static final Pattern TRIP = Pattern.compile("TRIP:DBG:UM(\\d+)->(\\d+),\\d+,Carti\\d+,(\\d+),NTT(\\d+),");
    private static final Pattern ODO = Pattern.compile("ODO:DBG:OdoPA,.*?,UM(\\d+),");
    private static final int KEEP = 400;

    private final Map<String, Boolean> seen = new LinkedHashMap<String, Boolean>(KEEP * 2, 0.75f, false) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Boolean> e) { return size() > KEEP; }
    };

    /** The lines of one MCU_LOG value that were not seen before and carry a usage mode, oldest first. */
    public List<Event> feed(String text) {
        List<Event> out = new ArrayList<>();
        if (text == null || text.isEmpty()) return out;
        for (String raw : text.split("[\\r\\n]+")) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            Event e = parse(line);
            if (e == null) continue;
            if (seen.containsKey(line)) continue;
            seen.put(line, Boolean.TRUE);
            out.add(e);
        }
        return out;
    }

    public void forget() { seen.clear(); }

    static Event parse(String line) {
        Matcher m = PWR.matcher(line);
        if (m.find()) return new Event(num(m.group(1)), "PWR", -1, -1, line);
        m = TRIP.matcher(line);
        if (m.find()) {
            long carti = lnum(m.group(3)), ntt = lnum(m.group(4));
            long off = carti >= ntt && ntt > 0 ? (carti - ntt) / 10 : -1;
            return new Event(num(m.group(2)), "TRIP", off, ntt, line);
        }
        m = ODO.matcher(line);
        if (m.find()) return new Event(num(m.group(1)), "ODO", -1, -1, line);
        return null;
    }

    private static int num(String s) { try { return Integer.parseInt(s); } catch (NumberFormatException e) { return UNKNOWN; } }
    private static long lnum(String s) { try { return Long.parseLong(s); } catch (NumberFormatException e) { return -1; } }

    public static String text(int um) {
        switch (um) {
            case ABANDONED: return "0 (abandoned)";
            case INACTIVE: return "1 (inactive: switched off)";
            case CONVENIENCE: return "2 (convenience: awake, not ready)";
            case ACTIVE: return "11 (active: on, not ready)";
            case DRIVING: return "13 (driving: ready)";
            case UNKNOWN: return "unknown";
            default: return um + " (?)";
        }
    }
}

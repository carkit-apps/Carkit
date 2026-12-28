package dev.ex5.carkit.charge;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The battery's capacity as the car's own figures give it, and the daily record of it.
 * No Android in it: ChargeLimitModule feeds it, BatteryLog keeps the record in a file.
 *
 * What the figure is. The car sends the energy in the battery (EV_BATTERY_LEVEL, 0x11600309, Wh) and the battery level
 * (0x2160730E, %). Energy / level is what the car counts as a full battery: about 57.1 kWh on a nearly new EX5. The 60.22 kWh that Carkit used before is the pack's figure on the spec sheet, never read from the car;
 * the car's own INFO_EV_BATTERY_CAPACITY (0x11600106) reads a fixed 49,000 Wh and is not used. The car offers no state
 * of health: ecarx.adaptapi names TRIP_FUNC_BATTERY_SOH, but the EX5's adaptapi maps it to no vehicle property.
 *
 * Why only at 90 % or more, while charging. In the car's logs (151 pairs) the energy is not exactly
 * proportional to the level: energy = 0.555 kWh per % x level + about 1.7 kWh. So energy / level falls as the level
 * rises: 58.0 kWh at 75 %, 57.5 at 90 %, 57.0 at 98 %. A reading at 76 % one day and at 98 % the next would show a
 * kWh of "wear" that is not there. Near full the figure moves least, and while charging the car sends the level in
 * tenths (parked it is whole %, which alone is +-0.3 kWh at 90 %). With a charge limit of 98 % the end
 * of most charges gives a reading in the same narrow band. The record keeps the level it was taken at.
 *
 * The rule: while the car is charging and the level is MIN_SOC or more, each new pair of values replaces the
 * candidate; when charging ends (or the connection to the car is lost), the last candidate is recorded, unless the
 * record already has an entry for that day. At most one entry a day; a day without such a charge has none.
 */
public final class BatteryHealth {
    /** Readings are taken only at this battery level or above, while charging. */
    public static final float MIN_SOC = 90f;
    /** Below this level the live figure (energy / level) is not shown or used: the offset makes it too high. */
    public static final float LIVE_MIN_SOC = 20f;
    /** What is used when the car has given nothing yet (a nearly new EX5 at 98 %). */
    public static final float FALLBACK_KWH = 57.0f;
    /** A capacity outside this range is a bad reading (an energy of 0 at a start, a half-sent value), never recorded. */
    public static final float MIN_KWH = 30f, MAX_KWH = 90f;

    /** One day's reading. NaN for what was not known. */
    public static final class Entry {
        /** Local date "yyyy-MM-dd" and time "HH:mm" of the reading. */
        public String date = "", time = "";
        public float soc = Float.NaN, energyKwh = Float.NaN, capacityKwh = Float.NaN, outsideC = Float.NaN, odometerKm = Float.NaN;

        /** One CSV line (no line break). */
        public String csv() {
            return date + "," + time + "," + f(soc, "%.1f") + "," + f(energyKwh, "%.2f") + "," + f(capacityKwh, "%.2f") + ","
                    + f(outsideC, "%.1f") + "," + f(odometerKm, "%.0f");
        }

        /** An entry from a CSV line, or null for the header or a line that is not one. */
        public static Entry parse(String line) {
            if (line == null) return null;
            String[] p = line.trim().split(",", -1);
            if (p.length < 5 || !p[0].matches("\\d{4}-\\d{2}-\\d{2}")) return null;
            Entry e = new Entry();
            e.date = p[0];
            e.time = p[1];
            e.soc = num(p[2]);
            e.energyKwh = num(p[3]);
            e.capacityKwh = num(p[4]);
            if (p.length > 5) e.outsideC = num(p[5]);
            if (p.length > 6) e.odometerKm = num(p[6]);
            if (Float.isNaN(e.capacityKwh)) return null;
            return e;
        }

        @Override public String toString() {
            return String.format(Locale.US, "%s %s: %.2f kWh at %.1f %% (%.2f kWh in the battery)", date, time, capacityKwh, soc, energyKwh)
                    + (Float.isNaN(outsideC) ? "" : String.format(Locale.US, ", outside %.1f °C", outsideC))
                    + (Float.isNaN(odometerKm) ? "" : String.format(Locale.US, ", %.0f km", odometerKm));
        }
    }

    public static final String CSV_HEADER = "date,time,soc_pct,energy_kwh,capacity_kwh,outside_c,odometer_km";

    private String lastDate;
    private Entry candidate;
    private boolean wasCharging;

    /** lastDate: the date of the record's last entry ("" or null = none). */
    public BatteryHealth(String lastDate) { this.lastDate = lastDate == null ? "" : lastDate; }

    /**
     * Called at each renewal of the charge status. Returns the entry to record now, or null.
     *
     * @param date local date "yyyy-MM-dd" of now, time "HH:mm"
     */
    public Entry update(boolean connected, boolean charging, float soc, float wh, float outsideC, float odometerKm, String date, String time) {
        if (connected && charging) {
            wasCharging = true;
            float cap = capacity(soc, wh);
            if (!Float.isNaN(cap) && soc >= MIN_SOC) {
                Entry e = new Entry();
                e.date = date;
                e.time = time;
                e.soc = soc;
                e.energyKwh = wh / 1000f;
                e.capacityKwh = cap;
                e.outsideC = outsideC;
                e.odometerKm = odometerKm;
                candidate = e;
            }
            return null;
        }
        if (!wasCharging) return null;
        wasCharging = false;
        Entry c = candidate;
        candidate = null;
        if (c == null || c.date.equals(lastDate)) return null;
        lastDate = c.date;
        return c;
    }

    /** The reading charging has given so far (null = none yet): for the log and the tests. */
    public Entry candidate() { return candidate; }

    public String lastDate() { return lastDate; }

    /** Energy / level in kWh, or NaN when either is not known, the level is below LIVE_MIN_SOC or the result is not sane. */
    public static float capacity(float soc, float wh) {
        if (Float.isNaN(soc) || Float.isNaN(wh) || soc < LIVE_MIN_SOC || soc > 100.5f || wh <= 0) return Float.NaN;
        float cap = wh / 1000f / (soc / 100f);
        return cap >= MIN_KWH && cap <= MAX_KWH ? cap : Float.NaN;
    }

    // ------------------------------------------------------------------ what the screen and Home Assistant show

    /** Where the figure in use comes from. */
    public static final String FROM_RECORD = "record", FROM_LIVE = "live", FROM_FALLBACK = "fallback";

    /** The figure in use (for the time-to-limit estimate and the screen): the record's last entry, else live, else the fallback. */
    public static final class Figure {
        public float kwh = FALLBACK_KWH;
        public String from = FROM_FALLBACK;
        /** The record's last entry when from = record; the live level when from = live. */
        public Entry entry;
        public float liveSoc = Float.NaN;
    }

    public static Figure figure(Entry last, float liveSoc, float liveWh) {
        Figure f = new Figure();
        if (last != null && !Float.isNaN(last.capacityKwh)) {
            f.kwh = last.capacityKwh;
            f.from = FROM_RECORD;
            f.entry = last;
            return f;
        }
        float live = capacity(liveSoc, liveWh);
        if (!Float.isNaN(live)) {
            f.kwh = live;
            f.from = FROM_LIVE;
            f.liveSoc = liveSoc;
        }
        return f;
    }

    /** The record in short: the first and last entry and the change between them (kWh, last minus first). */
    public static final class Summary {
        public int count;
        public Entry first, last;
        public float changeKwh = Float.NaN;
        /** The last entries, newest first (at most the number asked for). */
        public List<Entry> recent = new ArrayList<>();
    }

    public static Summary summarize(List<Entry> entries, int recent) {
        Summary s = new Summary();
        s.count = entries.size();
        if (s.count == 0) return s;
        s.first = entries.get(0);
        s.last = entries.get(s.count - 1);
        s.changeKwh = s.count > 1 ? s.last.capacityKwh - s.first.capacityKwh : 0f;
        for (int i = s.count - 1; i >= 0 && s.recent.size() < recent; i--) s.recent.add(entries.get(i));
        return s;
    }

    /** "57.14": the figure as Home Assistant gets it (kWh, two decimals), or null without an entry. */
    public static String haValue(Entry last) {
        return last == null || Float.isNaN(last.capacityKwh) ? null : String.format(Locale.US, "%.2f", last.capacityKwh);
    }

    private static String f(float v, String format) { return Float.isNaN(v) ? "" : String.format(Locale.US, format, v); }

    private static float num(String s) {
        if (s == null || s.trim().isEmpty()) return Float.NaN;
        try { return Float.parseFloat(s.trim()); } catch (NumberFormatException e) { return Float.NaN; }
    }
}

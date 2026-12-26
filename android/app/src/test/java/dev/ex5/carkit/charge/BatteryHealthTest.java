package dev.ex5.carkit.charge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;

/** 0.7.2: the daily battery health rule, its record file, and the capacity figure in use. */
public class BatteryHealthTest {
    @Rule public TemporaryFolder tmp = new TemporaryFolder();

    static final String D1 = "2026-01-18", D2 = "2026-01-19";
    static final float T = 12f, ODO = 3247f;

    /** One renewal of the status: connected, charging or not, level and energy (Wh). */
    static BatteryHealth.Entry step(BatteryHealth h, boolean charging, float soc, float wh, String date) {
        return h.update(true, charging, soc, wh, T, ODO, date, "21:14");
    }

    /** A charge from `from` to `to` % at 0.555 kWh per % + 1.7 kWh (the car's own relation), then its end. */
    static BatteryHealth.Entry charge(BatteryHealth h, float from, float to, String date) {
        for (float s = from; s <= to + 1e-3f; s += 0.2f) assertNull("nothing is recorded while charging", step(h, true, s, wh(s), date));
        return step(h, false, to, wh(to), date);
    }

    static float wh(float soc) { return (0.555f * soc + 1.7f) * 1000f; }

    @Test public void theEndOfAChargeToTheLimitIsRecordedWithItsLastReading() {
        BatteryHealth h = new BatteryHealth("");
        BatteryHealth.Entry e = charge(h, 80f, 98f, D1);
        assertNotNull(e);
        assertEquals(D1, e.date);
        assertEquals(98f, e.soc, 0.05f);
        assertEquals(wh(98f) / 1000f, e.energyKwh, 0.01f);
        assertEquals(wh(98f) / 1000f / 0.98f, e.capacityKwh, 0.01f);
        assertEquals(57.23f, e.capacityKwh, 0.05f);
        assertEquals(T, e.outsideC, 0f);
        assertEquals(ODO, e.odometerKm, 0f);
        assertEquals(D1, h.lastDate());
    }

    @Test public void aChargeThatEndsBelow90IsNotRecorded() {
        BatteryHealth h = new BatteryHealth("");
        assertNull(charge(h, 60f, 89.8f, D1));
        assertNull(h.candidate());
        // a later charge the same day that does reach 90 % is
        assertNotNull(charge(h, 85f, 95f, D1));
    }

    @Test public void atMostOneEntryADay() {
        BatteryHealth h = new BatteryHealth("");
        assertNotNull(charge(h, 80f, 98f, D1));
        assertNull("a second charge the same day", charge(h, 95f, 100f, D1));
        assertNotNull("the next day", charge(h, 92f, 98f, D2));
    }

    @Test public void theRecordsLastDateHoldsAcrossARestart() {
        BatteryHealth h = new BatteryHealth(D1);       // the file already has today's entry
        assertNull(charge(h, 80f, 98f, D1));
        assertNotNull(charge(h, 80f, 98f, D2));
    }

    @Test public void losingTheCarWhileChargingStillRecordsTheReadingTaken() {
        BatteryHealth h = new BatteryHealth("");
        for (float s = 88f; s <= 96f; s += 0.2f) step(h, true, s, wh(s), D1);
        BatteryHealth.Entry e = h.update(false, false, Float.NaN, Float.NaN, Float.NaN, Float.NaN, D1, "21:30");
        assertNotNull(e);
        assertEquals(96f, e.soc, 0.11f);
    }

    @Test public void notChargingNeverRecordsAndNothingHappensWithoutACharge() {
        BatteryHealth h = new BatteryHealth("");
        for (int i = 0; i < 50; i++) assertNull(step(h, false, 98f, wh(98f), D1));
        assertNull(h.candidate());
    }

    @Test public void badValuesAreNeverACandidate() {
        BatteryHealth h = new BatteryHealth("");
        step(h, true, 95f, 0f, D1);                       // an energy of 0, as the first value after a start
        step(h, true, Float.NaN, wh(95f), D1);
        step(h, true, 95f, Float.NaN, D1);
        step(h, true, 95f, 95_000f, D1);                  // 100 kWh: not this car
        assertNull(h.candidate());
        assertNull(step(h, false, 95f, wh(95f), D1));
        assertTrue(Float.isNaN(BatteryHealth.capacity(15f, 8_000f)));   // below LIVE_MIN_SOC
        assertEquals(57.63f, BatteryHealth.capacity(76f, 43_800f), 0.01f);   // the car, 
    }

    /** The car's own figures, (Carkit 0.4/0.5 log): a charge from 97.1 % to 99.0 %. */
    @Test public void aRealChargeFromTheCarsLog() {
        float[][] pairs = { { 97.1f, 55.50f }, { 97.2f, 55.50f }, { 97.4f, 55.50f }, { 97.4f, 55.70f }, { 97.6f, 55.70f }, { 97.7f, 55.70f },
                { 97.9f, 55.70f }, { 97.9f, 55.90f }, { 97.9f, 56.10f }, { 99.0f, 56.10f }, { 99.0f, 56.30f } };
        BatteryHealth h = new BatteryHealth("2026-01-14");
        for (float[] p : pairs) assertNull(step(h, true, p[0], p[1] * 1000f, "2026-01-15"));
        BatteryHealth.Entry e = step(h, false, 99.0f, 56_300f, "2026-01-15");
        assertNotNull(e);
        assertEquals(56.87f, e.capacityKwh, 0.01f);
        assertTrue(e.capacityKwh > 56.5f && e.capacityKwh < 57.5f);
    }

    @Test public void csvRoundTripWithUnknownFields() {
        BatteryHealth.Entry e = new BatteryHealth.Entry();
        e.date = D1; e.time = "21:14"; e.soc = 98f; e.energyKwh = 55.9f; e.capacityKwh = 57.04f;
        assertEquals("2026-01-18,21:14,98.0,55.90,57.04,,", e.csv());
        BatteryHealth.Entry b = BatteryHealth.Entry.parse(e.csv());
        assertNotNull(b);
        assertEquals(57.04f, b.capacityKwh, 0.001f);
        assertTrue(Float.isNaN(b.outsideC) && Float.isNaN(b.odometerKm));
        assertNull(BatteryHealth.Entry.parse(BatteryHealth.CSV_HEADER));
        assertNull(BatteryHealth.Entry.parse("garbage"));
        assertNull(BatteryHealth.Entry.parse("2026-01-18,21:14,98.0,55.90,,1,2"));   // no capacity
        assertNull(BatteryHealth.Entry.parse(null));
    }

    @Test public void theRecordFileKeepsEveryEntryWithOneHeader() throws Exception {
        File dir = tmp.newFolder("files");
        BatteryLog log = new BatteryLog(dir);
        assertTrue(log.read().isEmpty());
        BatteryHealth h = new BatteryHealth("");
        log.append(charge(h, 80f, 98f, D1));
        log.append(charge(h, 80f, 100f, D2));
        // a new instance, as after an app update: the same file
        List<BatteryHealth.Entry> all = new BatteryLog(dir).read();
        assertEquals(2, all.size());
        assertEquals(D1, all.get(0).date);
        assertEquals(100f, all.get(1).soc, 0.05f);
        List<String> lines = Files.readAllLines(new File(dir, BatteryLog.NAME).toPath(), StandardCharsets.UTF_8);
        assertEquals(3, lines.size());
        assertEquals(BatteryHealth.CSV_HEADER, lines.get(0));
        // a line damaged by hand is skipped, not fatal
        Files.write(new File(dir, BatteryLog.NAME).toPath(), Arrays.asList(lines.get(0), "oops", lines.get(1), lines.get(2)), StandardCharsets.UTF_8);
        assertEquals(2, new BatteryLog(dir).read().size());
    }

    @Test public void theSummaryGivesTheChangeSinceTheFirstEntryAndTheNewestFirst() {
        BatteryHealth.Summary none = BatteryHealth.summarize(java.util.Collections.emptyList(), 4);
        assertEquals(0, none.count);
        assertNull(none.last);
        List<BatteryHealth.Entry> all = new java.util.ArrayList<>();
        float[] caps = { 57.30f, 57.22f, 57.19f, 57.25f, 57.10f, 57.05f };
        for (int i = 0; i < caps.length; i++) {
            BatteryHealth.Entry e = new BatteryHealth.Entry();
            e.date = "2026-01-1" + i; e.soc = 98f; e.capacityKwh = caps[i];
            all.add(e);
        }
        BatteryHealth.Summary s = BatteryHealth.summarize(all.subList(0, 1), 4);
        assertEquals(1, s.count);
        assertEquals(0f, s.changeKwh, 0f);
        s = BatteryHealth.summarize(all, 4);
        assertEquals(6, s.count);
        assertEquals(-0.25f, s.changeKwh, 0.001f);
        assertEquals(4, s.recent.size());
        assertEquals("2026-01-15", s.recent.get(0).date);
        assertEquals("2026-01-12", s.recent.get(3).date);
        assertEquals("57.05", BatteryHealth.haValue(s.last));
        assertNull(BatteryHealth.haValue(null));
    }

    @Test public void theFigureInUseIsTheRecordThenTheCarNowThenTheFallback() {
        BatteryHealth.Entry e = new BatteryHealth.Entry();
        e.date = D1; e.soc = 98f; e.capacityKwh = 57.04f;
        BatteryHealth.Figure f = BatteryHealth.figure(e, 76f, 43_800f);
        assertEquals(BatteryHealth.FROM_RECORD, f.from);
        assertEquals(57.04f, f.kwh, 0f);
        f = BatteryHealth.figure(null, 76f, 43_800f);
        assertEquals(BatteryHealth.FROM_LIVE, f.from);
        assertEquals(57.63f, f.kwh, 0.01f);
        assertEquals(76f, f.liveSoc, 0f);
        f = BatteryHealth.figure(null, Float.NaN, Float.NaN);
        assertEquals(BatteryHealth.FROM_FALLBACK, f.from);
        assertEquals(BatteryHealth.FALLBACK_KWH, f.kwh, 0f);
        f = BatteryHealth.figure(null, 10f, 5_000f);       // too low a level to say
        assertEquals(BatteryHealth.FROM_FALLBACK, f.from);
        assertFalse(Float.isNaN(f.kwh));
    }
}

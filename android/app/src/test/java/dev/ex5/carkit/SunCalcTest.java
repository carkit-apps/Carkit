package dev.ex5.carkit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.List;

import dev.ex5.carkit.ambient.SunCalc;

/**
 * Sunrise and sunset (same convention as almanacs: the top of the disc, with refraction). The first tests use reference
 * times worked out with a second, independent method (the "sunrise equation"), within 3 minutes; the "published" ones
 * use timeanddate.com's tables for Honolulu, Reykjavik and Amsterdam near both solstices, within 2 minutes.
 */
public class SunCalcTest {
    private static final long TOLERANCE_MS = 3 * 60_000;

    private static long utc(String text) { return ZonedDateTime.parse(text + ":00Z").toInstant().toEpochMilli(); }

    private static long day(String date) { return LocalDate.parse(date).toEpochDay(); }

    private static void near(String what, String expectedUtc, long actual) {
        long want = utc(expectedUtc);
        assertTrue(what + ": expected " + expectedUtc + "Z, got " + java.time.Instant.ofEpochMilli(actual) + " ("
                + ((actual - want) / 1000) + " s off)", Math.abs(actual - want) <= TOLERANCE_MS);
    }

    @Test public void london_summerSolstice() {
        SunCalc.Day d = SunCalc.day(day("2024-06-21"), 51.5074, -0.1278);
        assertEquals(SunCalc.NORMAL, d.kind);
        near("rise", "2024-06-21T03:43", d.rise);    // 04:43 BST
        near("set", "2024-06-21T20:21", d.set);      // 21:21 BST
    }

    @Test public void london_winterSolstice() {
        SunCalc.Day d = SunCalc.day(day("2024-12-21"), 51.5074, -0.1278);
        near("rise", "2024-12-21T08:04", d.rise);
        near("set", "2024-12-21T15:53", d.set);
    }

    @Test public void amsterdam_summerAndWinter() {
        SunCalc.Day s = SunCalc.day(day("2024-06-21"), 52.3676, 4.9041);
        near("rise", "2024-06-21T03:18", s.rise);    // 05:18 CEST
        near("set", "2024-06-21T20:06", s.set);      // 22:06 CEST
        SunCalc.Day w = SunCalc.day(day("2024-12-21"), 52.3676, 4.9041);
        near("rise", "2024-12-21T07:48", w.rise);    // 08:48 CET
        near("set", "2024-12-21T15:29", w.set);      // 16:29 CET
    }

    @Test public void sydney_southernSummer_theSunriseFallsOnTheUtcDayBefore() {
        long d = SunCalc.dayIndex(utc("2024-12-21T02:00"), 151.2093);     // local noon
        assertEquals(day("2024-12-21"), d);
        SunCalc.Day s = SunCalc.day(d, -33.8688, 151.2093);
        near("rise", "2024-12-20T18:41", s.rise);    // 05:41 AEDT on the 21st
        near("set", "2024-12-21T09:05", s.set);      // 20:05 AEDT
    }

    @Test public void equator_equinox() {
        SunCalc.Day d = SunCalc.day(day("2024-03-20"), 0, 0);
        near("rise", "2024-03-20T06:04", d.rise);
        near("set", "2024-03-20T18:10", d.set);
    }

    // ---- Against published times, within 2 minutes: timeanddate.com's sunrise and sunset tables,
    // which give minutes, local time. Near both solstices, for a low latitude (Honolulu, UTC-10), a high one (Reykjavik,
    // UTC+0, sunset after midnight in June) and one between (Amsterdam, CET/CEST).
    private static final long PUBLISHED_MS = 2 * 60_000;

    private static void published(String what, String expectedUtc, long actual) {
        long want = utc(expectedUtc);
        assertTrue(what + ": published " + expectedUtc + "Z, got " + java.time.Instant.ofEpochMilli(actual) + " ("
                + ((actual - want) / 1000) + " s off)", Math.abs(actual - want) <= PUBLISHED_MS);
    }

    @Test public void honolulu_bothSolstices_published() {
        SunCalc.Day s = SunCalc.day(day("2024-06-21"), 21.3069, -157.8583);
        published("rise", "2024-06-21T15:50", s.rise);     // 05:50 HST
        published("set", "2024-06-22T05:16", s.set);       // 19:16 HST on the 21st
        SunCalc.Day w = SunCalc.day(day("2024-12-21"), 21.3069, -157.8583);
        published("rise", "2024-12-21T17:04", w.rise);     // 07:04 HST
        published("set", "2024-12-22T03:55", w.set);       // 17:55 HST on the 21st
    }

    @Test public void reykjavik_bothSolstices_published() {
        SunCalc.Day s = SunCalc.day(day("2024-06-21"), 64.1333, -21.9333);
        assertEquals(SunCalc.NORMAL, s.kind);
        published("rise", "2024-06-21T02:55", s.rise);
        published("set", "2024-06-22T00:03", s.set);      // just after midnight
        SunCalc.Day w = SunCalc.day(day("2024-12-21"), 64.1333, -21.9333);
        published("rise", "2024-12-21T11:22", w.rise);
        published("set", "2024-12-21T15:29", w.set);
    }

    @Test public void amsterdam_bothSolstices_published() {
        SunCalc.Day s = SunCalc.day(day("2024-06-21"), 52.3676, 4.9041);
        published("rise", "2024-06-21T03:18", s.rise);     // 05:18 CEST
        published("set", "2024-06-21T20:06", s.set);       // 22:06 CEST
        SunCalc.Day w = SunCalc.day(day("2024-12-21"), 52.3676, 4.9041);
        published("rise", "2024-12-21T07:48", w.rise);     // 08:48 CET
        published("set", "2024-12-21T15:29", w.set);       // 16:29 CET
    }

    @Test public void shift_movesSunsetEarlierAndSunriseLater_inOrder() {
        List<SunCalc.Event> e = SunCalc.events(utc("2024-12-15T12:00"), 52.3676, 4.9041, 1, 1);
        List<SunCalc.Event> s = SunCalc.shift(e, 30 * 60_000L, 15 * 60_000L);
        assertEquals(e.size(), s.size());
        for (int i = 0; i < e.size(); i++) assertEquals(e.get(i).at + (e.get(i).rise ? 15 : -30) * 60_000L, s.get(i).at);
    }

    @Test public void tromso_polarNightAndMidnightSun() {
        assertEquals(SunCalc.POLAR_NIGHT, SunCalc.day(day("2024-12-21"), 69.6496, 18.9560).kind);
        assertEquals(SunCalc.MIDNIGHT_SUN, SunCalc.day(day("2024-06-21"), 69.6496, 18.9560).kind);
        assertTrue(SunCalc.events(utc("2024-12-21T12:00"), 69.6496, 18.9560, 2, 2).isEmpty());
    }

    @Test public void events_areInOrder_andAlternate() {
        List<SunCalc.Event> e = SunCalc.events(utc("2024-12-15T12:00"), 52.3676, 4.9041, 2, 2);
        assertEquals(10, e.size());
        for (int i = 1; i < e.size(); i++) {
            assertTrue(e.get(i).at > e.get(i - 1).at);
            assertTrue(e.get(i).rise != e.get(i - 1).rise);
        }
    }

    @Test public void dayIndex_followsTheSolarDayNotTheUtcDay() {
        // 23:00 UTC is already the next solar day 150 degrees east, and still the same one 150 degrees west.
        long t = utc("2024-12-21T23:00");
        assertEquals(day("2024-12-22"), SunCalc.dayIndex(t, 150));
        assertEquals(day("2024-12-21"), SunCalc.dayIndex(t, -150));
    }
}

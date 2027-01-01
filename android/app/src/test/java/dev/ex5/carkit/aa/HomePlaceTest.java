package dev.ex5.carkit.aa;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.TimeZone;

import org.junit.Test;

/** Which position may be set as home, and what is said about the stored one (0.8.7). */
public class HomePlaceTest {
    private static final TimeZone UTC = TimeZone.getTimeZone("UTC");
    private static final long NOW = 1_798_000_000_000L;       // UTC
    private static final long DAY = 86_400_000L;

    @Test public void only_a_fresh_position_of_25_m_or_better() {
        assertEquals("", HomePlace.refuse(true, 25, 0));
        assertEquals("", HomePlace.refuse(true, 4.2f, 9_000));
        assertEquals("the position is accurate to 26 m only, and 25 m or better is needed", HomePlace.refuse(true, 25.1f, 0));
        assertEquals("no position from the satellites yet", HomePlace.refuse(false, 5, 0));
        assertEquals("how accurate the position is, is not known", HomePlace.refuse(true, Float.NaN, 0));
        assertEquals("the last position is 60 s old", HomePlace.refuse(true, 5, 60_000));
    }

    @Test public void what_is_said_about_the_stored_one() {
        assertEquals("Learnt on your home Wi-Fi on 21 Dec (2 days ago). Accurate to about 8 m", HomePlace.describe("learnt", NOW - 2 * DAY, 7.4f, NOW, UTC));
        assertEquals("Set by you on 22 Dec (yesterday). Accurate to about 12 m", HomePlace.describe("card", NOW - 5 * 3_600_000, 12, NOW, UTC));
        assertEquals("Set by you on 23 Dec (today). How accurate it is, is not known: look on the map, or set it again", HomePlace.describe("card", NOW, Float.NaN, NOW, UTC));
        assertEquals("Learnt on your home Wi-Fi. Accurate to about 8 m", HomePlace.describe("learnt", 0, 8, NOW, UTC));
    }

    @Test public void a_search_that_finds_one() {
        HomePlace.Search s = new HomePlace.Search(NOW);
        assertEquals(HomePlace.Search.LOOKING, s.state(NOW));
        assertEquals("Looking for satellites… (at most 90 seconds)", s.text(NOW));
        s.fix(52, 4, 60, NOW + 5_000);
        assertEquals(HomePlace.Search.ROUGH, s.state(NOW + 5_000));
        assertEquals("Accurate to 60 m: not good enough yet", s.text(NOW + 5_000));
        s.fix(52, 4, 9.5f, NOW + 8_000);
        assertEquals(HomePlace.Search.GOOD, s.state(NOW + 8_000));
        assertEquals("Accurate to 10 m: good enough", s.text(NOW + 8_000));
        assertEquals("not a position of a while ago", HomePlace.Search.LOOKING, s.state(NOW + 19_000));
        s.fix(52, 4, 40, NOW + 20_000);
        assertEquals("the one now counts, not the best", HomePlace.Search.ROUGH, s.state(NOW + 20_000));
        assertEquals("90 s from the last good one", HomePlace.Search.ROUGH, state(s, NOW + 98_000));
        assertEquals(HomePlace.Search.GAVE_UP, s.state(NOW + 98_001));
    }

    private static int state(HomePlace.Search s, long now) { s.fix(52, 4, 40, now); return s.state(now); }

    @Test public void a_search_that_gives_up() {
        HomePlace.Search s = new HomePlace.Search(NOW);
        assertEquals(HomePlace.Search.LOOKING, s.state(NOW + 90_000));
        assertEquals(HomePlace.Search.GAVE_UP, s.state(NOW + 90_001));
        assertEquals("No accurate position found. A roof or a garage blocks the satellites. Nothing was changed", s.text(NOW + 90_001));
        s = new HomePlace.Search(NOW);
        s.fix(52, 4, 80, NOW + 1_000);
        s.fix(52, 4, 48, NOW + 2_000);
        s.fix(52, 4, 70, NOW + 3_000);
        assertTrue(s.text(NOW + 95_000), s.text(NOW + 95_000).contains("the best was 48 m, and 25 m or better is needed"));
        s = new HomePlace.Search(NOW);
        for (long t = 0; t <= 300_000; t += 5_000) s.fix(52, 4, 5, NOW + t);
        assertEquals("a dialog left open does not keep the satellites busy", HomePlace.Search.GAVE_UP, s.state(NOW + 300_001));
    }

    @Test public void the_accuracy_goes_along() {
        assertEquals(10, HomePlace.moved(8, 18, 0.2, 18), 0.01);
        assertEquals("not known before: by the new position alone", 22, HomePlace.moved(Float.NaN, 6, 0.2, 16), 0.01);
        assertTrue(Float.isNaN(HomePlace.moved(8, Float.NaN, 0.2, 16)));
        assertEquals("a rough old one is improved by a good new one", 9, HomePlace.moved(100, 5, 0.2, 4), 0.01);
    }
}

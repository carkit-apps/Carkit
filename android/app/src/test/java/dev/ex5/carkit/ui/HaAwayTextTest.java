package dev.ex5.carkit.ui;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import dev.ex5.carkit.ha.HaLink;

/** 0.13.0: what the Home Assistant page says about "Also away from home". */
public class HaAwayTextTest {
    private static HaLink.Status status(String away) {
        HaLink.Status s = new HaLink.Status();
        s.away = away;
        s.awaySentAt = 1_800_000_000_000L;
        s.awayRetryAt = 1_800_000_120_000L;
        s.awayError = "the server answered 502";
        return s;
    }
    private static String line(String away) { return HaSection.away(status(away), true, true, true).text; }

    @Test public void the_line_under_the_switch() {
        String sent = ChargeSection.clock(1_800_000_000_000L), again = ChargeSection.clock(1_800_000_120_000L);
        assertEquals("Off: only on your home Wi-Fi", HaSection.away(status("off"), true, false, true).text);
        assertEquals("Fill in the webhook address and Save", HaSection.away(status("no-address"), true, true, false).text);
        assertEquals("Starts when Home Assistant is on", HaSection.away(status("off"), false, true, true).text);
        assertEquals("Last sent " + sent, line("sending"));
        assertEquals("No internet now · Last sent " + sent, line("no-network"));
        assertEquals("Can't send: the server answered 502. Trying again at " + again + " · Last sent " + sent, line("waiting"));
        assertEquals("Not needed now: the car is on your home Wi-Fi", line("home"));
        assertEquals("Connecting…", line("starting"));
        assertEquals("Connecting…", HaSection.away(null, true, true, true).text);
    }

    @Test public void the_line_at_the_top() {
        assertEquals("Away from home · Last sent " + ChargeSection.clock(1_800_000_000_000L), HaSection.awayNow(status("sending")).text);
        assertEquals("Waits for your home Wi-Fi", HaSection.awayNow(status("off")).text);
        assertEquals("Waits for your home Wi-Fi", HaSection.awayNow(status("no-address")).text);
        assertEquals(Kit.WARN, HaSection.awayNow(status("waiting")).tone);
    }
}

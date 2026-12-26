package dev.ex5.carkit.trip;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import dev.ex5.carkit.vhal.Vhal;

/** 0.8.7: the vehicle service's usage mode beside the MCU log's. */
public class UsageCheckTest {
    final List<String> log = new ArrayList<>();
    final UsageCheck c = new UsageCheck(log::add);

    @Test public void the_right_property_and_its_numbers() {
        assertEquals(0x2140751C, Vhal.USAGE_MODE);
        assertEquals("the decimal the comment always had", 557872412, Vhal.USAGE_MODE);
        int[] mcu = { 0, 1, 2, 11, 13 };
        for (int i = 0; i < 5; i++) assertEquals(mcu[i], UsageCheck.toMcu(i + 1));
        assertEquals(UsageCheck.UNKNOWN, UsageCheck.toMcu(0));
        assertEquals(UsageCheck.UNKNOWN, UsageCheck.toMcu(6));
    }

    @Test public void each_change_is_logged_once_beside_the_mcu_value() {
        c.onService(2, 0, 0);
        c.onMcu(1, 10);
        c.onService(2, 0, 20);
        c.onMcu(2, 30);
        c.onService(3, 0, 40);
        assertEquals(2, log.size());
        assertTrue(log.get(0), log.get(0).contains("(0x2140751c) = 2 = 1 (") && log.get(0).endsWith("first value; the MCU log says nothing yet"));
        assertTrue(log.get(1), log.get(1).contains(" = 3 = 2 (") && log.get(1).endsWith("was 2; the MCU log says 2"));
    }

    @Test public void only_a_difference_that_lasts_is_a_warning_once() {
        c.onMcu(1, 0);
        c.onService(3, 0, 0);              // the service is ahead of the log
        c.onMcu(1, 44_000);
        c.onMcu(2, 45_000);
        assertEquals(0, c.warnings());
        c.onService(5, 0, 50_000);
        for (long t = 60_000; t < 300_000; t += 10_000) c.onMcu(2, t);
        assertEquals(1, c.warnings());
        assertTrue(log.toString(), log.get(log.size() - 1).startsWith("WARNING: the usage mode differs for 90 s: the vehicle service says 13, the MCU log 2"));
        c.onMcu(13, 301_000);
        assertEquals("usage mode: both sources say 13 again", log.get(log.size() - 1));
    }

    @Test public void not_available_or_disconnected_is_no_difference() {
        c.onMcu(2, 0);
        c.onService(1, 1, 0);
        c.onMcu(2, 200_000);
        assertEquals(0, c.warnings());
        c.onService(1, 0, 200_000);
        c.onDisconnected();
        c.onMcu(2, 400_000);
        assertEquals(0, c.warnings());
        assertEquals("", c.raw());
    }
}

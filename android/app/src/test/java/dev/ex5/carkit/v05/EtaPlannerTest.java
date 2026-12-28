package dev.ex5.carkit.v05;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import dev.ex5.carkit.charge.EtaPlanner;

/** The charge limit's "eta" wake-up alarm (0.5.0): smoothed, near the limit only, moved only for a real change. */
public class EtaPlannerTest {
    static final long T0 = 1_800_000_000_000L;

    @Test public void average_ofTheLastFiveMinutes() {
        EtaPlanner p = new EtaPlanner();
        for (int i = 0; i < 60; i++) p.sample(T0 + i * 5_000L, i % 2 == 0 ? 7.0f : 3.0f);
        assertEquals(5.0f, p.smoothKw(), 0.1f);
        for (int i = 60; i < 130; i++) p.sample(T0 + i * 5_000L, 7.2f);
        assertEquals(7.2f, p.smoothKw(), 0.001f);         // older samples have left the window
    }

    @Test public void far_noEtaAlarm_theRecheckIsEnough() {
        EtaPlanner p = new EtaPlanner();
        assertEquals(EtaPlanner.KEEP, p.decide(T0, 2 * 3_600_000L, 15f, 0));
    }

    @Test public void near_oneAlarm_beforeTheLimit() {
        EtaPlanner p = new EtaPlanner();
        long at = p.decide(T0, 15 * 60_000L, 2f, 0);
        assertEquals(T0 + 15 * 60_000L - EtaPlanner.MARGIN_MS, at);
        long at2 = p.decide(T0, 30 * 60_000L, 0.8f, 0);  // the last 1 %: near even with a long time left
        assertTrue(at2 > 0);
    }

    @Test public void flippingPower_16Dec_noChurn() {
        // the alarm was set again every ~5 s, between 11:14 and 11:28, as the power flipped
        EtaPlanner p = new EtaPlanner();
        long current = 0;
        int sets = 0;
        double soc = 96.0;
        for (int i = 0; i < 12 * 20 && soc < 98.0; i++) {   // up to 20 minutes, every 5 s
            long now = T0 + i * 5_000L;
            float power = i % 2 == 0 ? 7.2f : 3.6f;
            p.sample(now, power);
            double kwh = (98.0 - soc) / 100.0 * 60.0;
            long raw = (long) (kwh / power * 3_600_000.0);
            long want = p.decide(now, p.smoothEta(raw, power), (float) (98.0 - soc), current);
            if (want > 0) { current = want; sets++; }
            if (current != 0 && now >= current) current = 0;   // it fired
            soc += 5.4 / 60.0 * 100.0 / 720.0;    // 5.4 kW on average into 60 kWh, per 5 s
        }
        assertTrue("set " + sets + " times", sets <= 4);     // was every 5 s (about 160 times)
    }

    @Test public void smallChange_kept_bigChange_moved() {
        EtaPlanner p = new EtaPlanner();
        long cur = p.decide(T0, 15 * 60_000L, 2f, 0);
        assertEquals(EtaPlanner.KEEP, p.decide(T0 + 60_000, 15 * 60_000L, 2f, cur));       // 1 min later
        assertTrue(p.decide(T0 + 60_000, 5 * 60_000L, 0.5f, cur) > 0);                      // much sooner: moved
    }

    @Test public void powerDipsForAMoment_notCancelled_goneForGood_cancelled() {
        EtaPlanner p = new EtaPlanner();
        long cur = p.decide(T0, 15 * 60_000L, 2f, 0);
        assertEquals(EtaPlanner.KEEP, p.decide(T0 + 5_000, -1, 2f, cur));
        assertEquals(EtaPlanner.KEEP, p.decide(T0 + 60_000, -1, 2f, cur));
        assertEquals(0, p.decide(T0 + 5_000 + EtaPlanner.GONE_MS, -1, 2f, cur));
    }

    @Test public void smoothEta_scalesToTheAverage() {
        EtaPlanner p = new EtaPlanner();
        for (int i = 0; i < 10; i++) p.sample(T0 + i * 5_000L, 7.0f);
        assertEquals(1_000_000L, p.smoothEta(2_000_000L, 3.5f), 1_000);   // 3.5 kW now, 7 kW typical: half the time
        assertEquals(-1, p.smoothEta(-1, 3.5f));
    }
}
